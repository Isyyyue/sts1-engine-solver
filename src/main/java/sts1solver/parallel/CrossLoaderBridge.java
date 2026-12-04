package sts1solver.parallel;

import com.badlogic.gdx.graphics.Color;
import sts1solver.mirror.ClonePolicy;
import sts1solver.reflect.Reflect;
import sts1solver.reflect.UnsafeAccess;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gen-3 跨 ClassLoader 零构造器对象图搬运器：
 *
 * <p>把主 ClassLoader 中已经脱离实机的 {@code World} 快照（或静态只读字典如 {@code CardLibrary}）
 * 无损映射到目标 {@link IsolatedEngineLoader} 中对应的隔离类实例：
 * <ul>
 *   <li>父共享类（String / Number / OpenGL Texture / Spine 等）直接透传共享；</li>
 *   <li>{@code Color} 直接创建独立副本；{@code java.util.Random} 通过 {@link UnsafeAccess#copyRandomFast} 精确复制流位置；</li>
 *   <li>隔离枚举按 {@code Enum.valueOf(targetEnum, name())} 精准映射；</li>
 *   <li>隔离普通类按 {@code UnsafeAccess.allocate(targetClass)} 零构造器分配，并按缓存的
 *       {@code (srcOffset, dstOffset)} 字段对批量搬运（完全不触发 OpenGL 或音效初始化）；</li>
 *   <li>单次搬运共用 {@link IdentityHashMap} 保持循环引用与共享对象身份 100% 一致。</li>
 * </ul>
 */
public final class CrossLoaderBridge {

    private static final int MAX_DEPTH = 28;

    private final IsolatedEngineLoader targetLoader;
    private final ConcurrentHashMap<Class<?>, Class<?>> classCache = new ConcurrentHashMap<Class<?>, Class<?>>();
    private final ConcurrentHashMap<Class<?>, FieldMap> fieldMapCache = new ConcurrentHashMap<Class<?>, FieldMap>();

    private static final class FieldMap {
        final Class<?> dstClass;
        final long[] srcIntOffs, dstIntOffs;
        final long[] srcFloatOffs, dstFloatOffs;
        final long[] srcBoolOffs, dstBoolOffs;
        final long[] srcOtherOffs, dstOtherOffs;
        final byte[] otherKinds;
        final long[] srcObjOffs, dstObjOffs;
        final Class<?>[] dstObjTypes;
        final boolean[] objShared;

        FieldMap(Class<?> dstClass,
                 long[] srcIntOffs, long[] dstIntOffs,
                 long[] srcFloatOffs, long[] dstFloatOffs,
                 long[] srcBoolOffs, long[] dstBoolOffs,
                 long[] srcOtherOffs, long[] dstOtherOffs, byte[] otherKinds,
                 long[] srcObjOffs, long[] dstObjOffs, Class<?>[] dstObjTypes, boolean[] objShared) {
            this.dstClass = dstClass;
            this.srcIntOffs = srcIntOffs;
            this.dstIntOffs = dstIntOffs;
            this.srcFloatOffs = srcFloatOffs;
            this.dstFloatOffs = dstFloatOffs;
            this.srcBoolOffs = srcBoolOffs;
            this.dstBoolOffs = dstBoolOffs;
            this.srcOtherOffs = srcOtherOffs;
            this.dstOtherOffs = dstOtherOffs;
            this.otherKinds = otherKinds;
            this.srcObjOffs = srcObjOffs;
            this.dstObjOffs = dstObjOffs;
            this.dstObjTypes = dstObjTypes;
            this.objShared = objShared;
        }
    }

    public CrossLoaderBridge(IsolatedEngineLoader targetLoader) {
        this.targetLoader = targetLoader;
    }

    public Object translate(Object root) {
        IdentityHashMap<Object, Object> seen = new IdentityHashMap<Object, Object>(1024);
        return walk(root, seen, 0);
    }

    public Object translateWithMap(Object root, IdentityHashMap<Object, Object> seen) {
        return walk(root, seen, 0);
    }

    public Class<?> mapClass(Class<?> srcClass) throws ClassNotFoundException {
        if (srcClass == null) {
            return null;
        }
        if (srcClass.isPrimitive()) {
            return srcClass;
        }
        Class<?> cached = classCache.get(srcClass);
        if (cached != null) {
            return cached;
        }
        Class<?> resolved;
        if (srcClass.isArray()) {
            Class<?> comp = mapClass(srcClass.getComponentType());
            resolved = (comp == srcClass.getComponentType())
                    ? srcClass
                    : Array.newInstance(comp, 0).getClass();
        } else if (IsolatedEngineLoader.isParentShared(srcClass.getName())) {
            resolved = srcClass;
        } else {
            resolved = targetLoader.loadClass(srcClass.getName());
        }
        classCache.put(srcClass, resolved);
        return resolved;
    }

    /** 把源类的指定静态字段值搬运并写入隔离 ClassLoader 中同名类的静态字段。 */
    public void copyStaticField(Class<?> srcOwner, String fieldName, IdentityHashMap<Object, Object> seen) {
        try {
            Field srcF = Reflect.find(srcOwner, fieldName);
            if (srcF == null) {
                return;
            }
            Class<?> dstOwner = mapClass(srcOwner);
            Field dstF = findDeclaredOrSuper(dstOwner, fieldName);
            if (dstF == null) {
                return;
            }
            dstF.setAccessible(true);
            Object val = srcF.get(null);
            Object mapped = walk(val, seen, 0);
            Class<?> dstType = dstF.getType();
            if (!dstType.isPrimitive() && mapped != null && !dstType.isInstance(mapped)) {
                return;
            }
            Object base = UnsafeAccess.staticFieldBase(dstF);
            long off = base != null ? UnsafeAccess.staticFieldOffset(dstF) : -1L;
            if (base != null && off >= 0L && !dstType.isPrimitive()) {
                UnsafeAccess.putObject(base, off, mapped);
            } else {
                dstF.set(null, mapped);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把源类的所有静态字段（可按需跳过 final 基础常量）批量搬运到目标隔离类。 */
    public void copyAllStaticFields(Class<?> srcOwner, boolean includeFinal, IdentityHashMap<Object, Object> seen) {
        try {
            Class<?> dstOwner = mapClass(srcOwner);
            Field[] srcFields = srcOwner.getDeclaredFields();
            for (int i = 0; i < srcFields.length; i++) {
                Field sf = srcFields[i];
                int mod = sf.getModifiers();
                if (!Modifier.isStatic(mod)) {
                    continue;
                }
                if (!includeFinal && Modifier.isFinal(mod) && sf.getType().isPrimitive()) {
                    continue;
                }
                if (sf.getType().getName().startsWith("org.apache.logging.")) {
                    continue;
                }
                Field df = findDeclaredOrSuper(dstOwner, sf.getName());
                if (df == null) {
                    continue;
                }
                sf.setAccessible(true);
                df.setAccessible(true);
                try {
                    Object base = UnsafeAccess.staticFieldBase(df);
                    long off = base != null ? UnsafeAccess.staticFieldOffset(df) : -1L;
                    Class<?> t = sf.getType();
                    if (t == int.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putInt(base, off, sf.getInt(null));
                        else df.setInt(null, sf.getInt(null));
                    } else if (t == boolean.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putBoolean(base, off, sf.getBoolean(null));
                        else df.setBoolean(null, sf.getBoolean(null));
                    } else if (t == float.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putFloat(base, off, sf.getFloat(null));
                        else df.setFloat(null, sf.getFloat(null));
                    } else if (t == long.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putLong(base, off, sf.getLong(null));
                        else df.setLong(null, sf.getLong(null));
                    } else if (t == double.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putDouble(base, off, sf.getDouble(null));
                        else df.setDouble(null, sf.getDouble(null));
                    } else if (t == short.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putShort(base, off, sf.getShort(null));
                        else df.setShort(null, sf.getShort(null));
                    } else if (t == byte.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putByte(base, off, sf.getByte(null));
                        else df.setByte(null, sf.getByte(null));
                    } else if (t == char.class) {
                        if (base != null && off >= 0L) UnsafeAccess.putChar(base, off, sf.getChar(null));
                        else df.setChar(null, sf.getChar(null));
                    } else {
                        Object val = sf.get(null);
                        Object mapped = walk(val, seen, 0);
                        if (mapped != null && !df.getType().isInstance(mapped)) {
                            continue;
                        }
                        if (base != null && off >= 0L) UnsafeAccess.putObject(base, off, mapped);
                        else df.set(null, mapped);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Object walk(Object o, IdentityHashMap<Object, Object> seen, int depth) {
        if (o == null) {
            return null;
        }
        Class<?> c = o.getClass();
        // 枚举：如果属于隔离类，按枚举名映射到目标 ClassLoader 的枚举常量
        if (c.isEnum() || (c.getSuperclass() != null && c.getSuperclass().isEnum())) {
            Class<?> enumCls = c.isEnum() ? c : c.getSuperclass();
            if (IsolatedEngineLoader.isParentShared(enumCls.getName())) {
                return o;
            }
            try {
                Class<?> dstEnum = mapClass(enumCls);
                return Enum.valueOf((Class<Enum>) dstEnum, ((Enum<?>) o).name());
            } catch (Throwable t) {
                return null;
            }
        }
        // Class<?> 引用映射
        if (c == Class.class) {
            try {
                return mapClass((Class<?>) o);
            } catch (Throwable t) {
                return o;
            }
        }
        // Color 独立值拷贝
        if (c == Color.class) {
            Object got = seen.get(o);
            if (got != null) return got;
            Color src = (Color) o;
            Color dst = new Color(src.r, src.g, src.b, src.a);
            seen.put(o, dst);
            return dst;
        }
        // java.util.Random 精确流位置拷贝
        if (c == java.util.Random.class) {
            Object got = seen.get(o);
            if (got != null) return got;
            Object copy = UnsafeAccess.copyRandomFast((java.util.Random) o);
            if (copy == null) copy = o;
            seen.put(o, copy);
            return copy;
        }
        // 纯只读本地化表父共享直通（0ms 零拷贝）
        if (c.getName().startsWith("com.megacrit.cardcrawl.localization.")) {
            return o;
        }
        // 可直接共享的父 ClassLoader 不可变对象 / OpenGL 资源 / Spine / Logger 等
        if (IsolatedEngineLoader.isParentShared(c.getName()) && ClonePolicy.share(o, c)) {
            return o;
        }
        // 已经翻译过的对象（保环 & 保共享身份）
        Object got = seen.get(o);
        if (got != null) {
            return got;
        }
        if (depth > MAX_DEPTH) {
            return IsolatedEngineLoader.isParentShared(c.getName()) ? o : null;
        }
        // 数组
        if (c.isArray()) {
            return copyArray(o, c, seen, depth);
        }
        // ArrayList 快路径（java.util.ArrayList 属于父共享容器，但内部元素可能属于隔离类！）
        if (c == ArrayList.class) {
            ArrayList<?> src = (ArrayList<?>) o;
            int n = src.size();
            ArrayList<Object> dst = new ArrayList<Object>(n);
            seen.put(o, dst);
            int nd = depth + 1;
            for (int i = 0; i < n; i++) {
                dst.add(walk(src.get(i), seen, nd));
            }
            return dst;
        }
        // HashMap / LinkedHashMap 快路径（确保键与值都完成跨 Loader 映射）
        if (c == HashMap.class || c == java.util.LinkedHashMap.class) {
            Map<?, ?> src = (Map<?, ?>) o;
            Map<Object, Object> dst = (c == java.util.LinkedHashMap.class)
                    ? new java.util.LinkedHashMap<Object, Object>(Math.max(16, src.size() * 2))
                    : new HashMap<Object, Object>(Math.max(16, src.size() * 2));
            seen.put(o, dst);
            int nd = depth + 1;
            for (Map.Entry<?, ?> e : src.entrySet()) {
                dst.put(walk(e.getKey(), seen, nd), walk(e.getValue(), seen, nd));
            }
            return dst;
        }
        // HashSet / LinkedHashSet 快路径
        if (c == java.util.HashSet.class || c == java.util.LinkedHashSet.class) {
            java.util.Set<?> src = (java.util.Set<?>) o;
            java.util.Set<Object> dst = (c == java.util.LinkedHashSet.class)
                    ? new java.util.LinkedHashSet<Object>(Math.max(16, src.size() * 2))
                    : new java.util.HashSet<Object>(Math.max(16, src.size() * 2));
            seen.put(o, dst);
            int nd = depth + 1;
            for (Object e : src) {
                dst.add(walk(e, seen, nd));
            }
            return dst;
        }
        // 禁止递归的框架/引擎重对象
        if (ClonePolicy.denyRecurse(c)) {
            return IsolatedEngineLoader.isParentShared(c.getName()) ? o : null;
        }
        // 普通隔离对象或可变父容器（如 libGDX Array / com.megacrit.cardcrawl.*）
        FieldMap fm = fieldMapFor(c);
        if (fm == null || fm.dstClass == null) {
            return IsolatedEngineLoader.isParentShared(c.getName()) ? o : null;
        }
        Object dst;
        try {
            dst = UnsafeAccess.allocate(fm.dstClass);
        } catch (Throwable t) {
            return null;
        }
        seen.put(o, dst);
        int nd = depth + 1;
        try {
            for (int i = 0; i < fm.srcIntOffs.length; i++) {
                UnsafeAccess.putInt(dst, fm.dstIntOffs[i], UnsafeAccess.getInt(o, fm.srcIntOffs[i]));
            }
            for (int i = 0; i < fm.srcFloatOffs.length; i++) {
                UnsafeAccess.putFloat(dst, fm.dstFloatOffs[i], UnsafeAccess.getFloat(o, fm.srcFloatOffs[i]));
            }
            for (int i = 0; i < fm.srcBoolOffs.length; i++) {
                UnsafeAccess.putBoolean(dst, fm.dstBoolOffs[i], UnsafeAccess.getBoolean(o, fm.srcBoolOffs[i]));
            }
            for (int i = 0; i < fm.srcOtherOffs.length; i++) {
                switch (fm.otherKinds[i]) {
                    case 3: UnsafeAccess.putLong(dst, fm.dstOtherOffs[i], UnsafeAccess.getLong(o, fm.srcOtherOffs[i])); break;
                    case 5: UnsafeAccess.putDouble(dst, fm.dstOtherOffs[i], UnsafeAccess.getDouble(o, fm.srcOtherOffs[i])); break;
                    case 6: UnsafeAccess.putShort(dst, fm.dstOtherOffs[i], UnsafeAccess.getShort(o, fm.srcOtherOffs[i])); break;
                    case 7: UnsafeAccess.putByte(dst, fm.dstOtherOffs[i], UnsafeAccess.getByte(o, fm.srcOtherOffs[i])); break;
                    default: UnsafeAccess.putChar(dst, fm.dstOtherOffs[i], UnsafeAccess.getChar(o, fm.srcOtherOffs[i])); break;
                }
            }
            for (int i = 0; i < fm.srcObjOffs.length; i++) {
                Object v = UnsafeAccess.getObject(o, fm.srcObjOffs[i]);
                if (v == null) {
                    continue;
                }
                Object mapped;
                if (fm.objShared[i] && IsolatedEngineLoader.isParentShared(v.getClass().getName())) {
                    mapped = v;
                } else {
                    mapped = walk(v, seen, nd);
                }
                if (mapped != null && fm.dstObjTypes[i].isInstance(mapped)) {
                    UnsafeAccess.putObject(dst, fm.dstObjOffs[i], mapped);
                }
            }
        } catch (Throwable ignored) {
        }
        return dst;
    }

    private Object copyArray(Object o, Class<?> c, IdentityHashMap<Object, Object> seen, int depth) {
        Class<?> comp = c.getComponentType();
        int len = Array.getLength(o);
        if (comp.isPrimitive()) {
            Object copy = Array.newInstance(comp, len);
            seen.put(o, copy);
            System.arraycopy(o, 0, copy, 0, len);
            return copy;
        }
        try {
            Class<?> dstComp = mapClass(comp);
            Object[] src = (Object[]) o;
            Object[] dst = (Object[]) Array.newInstance(dstComp, len);
            seen.put(o, dst);
            int nd = depth + 1;
            for (int i = 0; i < len; i++) {
                Object e = src[i];
                if (e != null) {
                    dst[i] = walk(e, seen, nd);
                }
            }
            return dst;
        } catch (Throwable t) {
            return null;
        }
    }

    private FieldMap fieldMapFor(Class<?> srcClass) {
        FieldMap cached = fieldMapCache.get(srcClass);
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> dstClass = mapClass(srcClass);
            if (dstClass == null) {
                return null;
            }
            List<Field> srcFields = Reflect.instanceFields(srcClass);
            List<Field> dstFields = collectInstanceFields(dstClass);
            // 按 (declaringClassName + "#" + fieldName) 精确配对，彻底防子类同名遮蔽字段错位
            Map<String, Field> dstByKey = new HashMap<String, Field>(dstFields.size() * 2);
            for (int i = 0; i < dstFields.size(); i++) {
                Field df = dstFields.get(i);
                dstByKey.put(df.getDeclaringClass().getName() + "#" + df.getName(), df);
            }

            List<Long> sInt = new ArrayList<Long>(), dInt = new ArrayList<Long>();
            List<Long> sFloat = new ArrayList<Long>(), dFloat = new ArrayList<Long>();
            List<Long> sBool = new ArrayList<Long>(), dBool = new ArrayList<Long>();
            List<Long> sOther = new ArrayList<Long>(), dOther = new ArrayList<Long>();
            List<Byte> oKinds = new ArrayList<Byte>();
            List<Long> sObj = new ArrayList<Long>(), dObj = new ArrayList<Long>();
            List<Class<?>> dObjTypes = new ArrayList<Class<?>>();
            List<Boolean> objSh = new ArrayList<Boolean>();

            for (int i = 0; i < srcFields.size(); i++) {
                Field sf = srcFields.get(i);
                Field df = dstByKey.get(sf.getDeclaringClass().getName() + "#" + sf.getName());
                if (df == null) {
                    continue;
                }
                long so = UnsafeAccess.objectFieldOffset(sf);
                long dof = UnsafeAccess.objectFieldOffset(df);
                if (so < 0L || dof < 0L) {
                    continue;
                }
                Class<?> t = sf.getType();
                if (t == int.class) {
                    sInt.add(so); dInt.add(dof);
                } else if (t == float.class) {
                    sFloat.add(so); dFloat.add(dof);
                } else if (t == boolean.class) {
                    sBool.add(so); dBool.add(dof);
                } else if (t == long.class) {
                    sOther.add(so); dOther.add(dof); oKinds.add((byte) 3);
                } else if (t == double.class) {
                    sOther.add(so); dOther.add(dof); oKinds.add((byte) 5);
                } else if (t == short.class) {
                    sOther.add(so); dOther.add(dof); oKinds.add((byte) 6);
                } else if (t == byte.class) {
                    sOther.add(so); dOther.add(dof); oKinds.add((byte) 7);
                } else if (t == char.class) {
                    sOther.add(so); dOther.add(dof); oKinds.add((byte) 8);
                } else {
                    // 跳过 MapRoomNode.parents/edges/fEffects 等禁止拷贝的图字段
                    if (ClonePolicy.shareField(sf) && !IsolatedEngineLoader.isParentShared(t.getName())) {
                        continue;
                    }
                    sObj.add(so);
                    dObj.add(dof);
                    dObjTypes.add(df.getType());
                    objSh.add(Boolean.valueOf(ClonePolicy.shareField(sf)));
                }
            }
            FieldMap fm = new FieldMap(dstClass,
                    toLongs(sInt), toLongs(dInt),
                    toLongs(sFloat), toLongs(dFloat),
                    toLongs(sBool), toLongs(dBool),
                    toLongs(sOther), toLongs(dOther), toBytes(oKinds),
                    toLongs(sObj), toLongs(dObj),
                    dObjTypes.toArray(new Class<?>[dObjTypes.size()]),
                    toBooleans(objSh));
            fieldMapCache.put(srcClass, fm);
            return fm;
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<Field> collectInstanceFields(Class<?> c) {
        List<Field> out = new ArrayList<Field>();
        Class<?> cur = c;
        while (cur != null && cur != Object.class) {
            Field[] fs = cur.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                if (!Modifier.isStatic(fs[i].getModifiers())) {
                    out.add(fs[i]);
                }
            }
            cur = cur.getSuperclass();
        }
        return out;
    }

    private static Field findDeclaredOrSuper(Class<?> c, String name) {
        Class<?> cur = c;
        while (cur != null && cur != Object.class) {
            try {
                return cur.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    private static long[] toLongs(List<Long> l) {
        long[] a = new long[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i).longValue();
        return a;
    }

    private static byte[] toBytes(List<Byte> l) {
        byte[] a = new byte[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i).byteValue();
        return a;
    }

    private static boolean[] toBooleans(List<Boolean> l) {
        boolean[] a = new boolean[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i).booleanValue();
        return a;
    }
}
