package sts1solver.mirror;

import com.badlogic.gdx.graphics.Color;
import sts1solver.reflect.Instantiator;
import sts1solver.reflect.Reflect;
import sts1solver.reflect.UnsafeAccess;
import sts1solver.util.Log;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deep-copies an object graph without running any constructor.
 *
 * <p>Gen-3 Phase 1 acceleration:
 * <ul>
 *   <li>Pre-sized {@link IdentityHashMap} (1024) avoids ~6 rehashes per combat fork.</li>
 *   <li>Per-class {@link Plan} splits instance fields into flat {@code long[]} Unsafe offset arrays
 *       ({@code int}, {@code float}, {@code boolean}, other primitives, shared refs, deep refs),
 *       eliminating reflective {@code Field.get/set} dispatch, per-field switch branches, and
 *       redundant null writes on freshly zeroed allocations.</li>
 *   <li>Direct zero-reflection fast paths for {@link ArrayList}, {@link Color}, and
 *       {@link java.util.Random} stream-position copying (~10ns vs serialization).</li>
 *   <li>100% semantically identical object graph; automatic fallback to typed {@code Field} access
 *       if {@link UnsafeAccess} is unavailable or {@link #fieldLegacy} is toggled for A/B tests.</li>
 * </ul>
 */
public final class Cloner {

    /**
     * Diagnostic switch (P1-2d-2): true keeps the reflective {@code Array.get/set} array copy.
     */
    public static volatile boolean arrayLegacy = Boolean.getBoolean("sts1solver.clone.legacy");

    /**
     * Every AbstractGameEffect this cloner ever allocated (should remain empty).
     */
    public static final java.util.Set<Object> EFFECT_CLONES =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());

    /** Deeper than any real card/power graph; a guard against a pathological mod, not a design limit. */
    static final int MAX_DEPTH = 24;

    private final IdentityHashMap<Object, Object> map = new IdentityHashMap<Object, Object>(1024);
    private int objects;
    private int shared;
    private int failures;

    /** Field kinds for fallback / other-primitive loop. */
    static final byte OBJ = 0;
    static final byte BOOL = 1;
    static final byte INT = 2;
    static final byte LONG = 3;
    static final byte FLOAT = 4;
    static final byte DOUBLE = 5;
    static final byte SHORT = 6;
    static final byte BYTE = 7;
    static final byte CHAR = 8;

    /**
     * Pre-compiled per-class copy recipe built once via {@link ClassValue}.
     */
    static final class Plan {
        final Field[] fields;
        final boolean[] share;
        final byte[] kind;
        final boolean unsafeReady;
        final boolean isCreature;
        final boolean isEffect;
        final long[] intOffsets;
        final long[] floatOffsets;
        final long[] boolOffsets;
        final long[] otherPrimOffsets;
        final byte[] otherPrimKinds;
        final long[] sharedObjOffsets;
        final long[] deepObjOffsets;

        Plan(Field[] fields, boolean[] share, byte[] kind, boolean unsafeReady,
             boolean isCreature, boolean isEffect,
             long[] intOffsets, long[] floatOffsets, long[] boolOffsets,
             long[] otherPrimOffsets, byte[] otherPrimKinds,
             long[] sharedObjOffsets, long[] deepObjOffsets) {
            this.fields = fields;
            this.share = share;
            this.kind = kind;
            this.unsafeReady = unsafeReady;
            this.isCreature = isCreature;
            this.isEffect = isEffect;
            this.intOffsets = intOffsets;
            this.floatOffsets = floatOffsets;
            this.boolOffsets = boolOffsets;
            this.otherPrimOffsets = otherPrimOffsets;
            this.otherPrimKinds = otherPrimKinds;
            this.sharedObjOffsets = sharedObjOffsets;
            this.deepObjOffsets = deepObjOffsets;
        }
    }

    private static final ClassValue<Plan> PLANS = new ClassValue<Plan>() {
        @Override
        protected Plan computeValue(Class<?> c) {
            List<Field> list = Reflect.instanceFields(c);
            int n = list.size();
            Field[] fields = new Field[n];
            boolean[] share = new boolean[n];
            byte[] kind = new byte[n];

            boolean canUnsafe = UnsafeAccess.available();
            long[] offsets = new long[n];
            int nInt = 0, nFloat = 0, nBool = 0, nOther = 0, nShared = 0, nDeep = 0;

            for (int i = 0; i < n; i++) {
                Field f = list.get(i);
                fields[i] = f;
                share[i] = ClonePolicy.shareField(f);
                byte k = kindOf(f.getType());
                kind[i] = k;
                if (canUnsafe) {
                    long off = UnsafeAccess.objectFieldOffset(f);
                    if (off < 0L) {
                        canUnsafe = false;
                    } else {
                        offsets[i] = off;
                        if (k == INT) {
                            nInt++;
                        } else if (k == FLOAT) {
                            nFloat++;
                        } else if (k == BOOL) {
                            nBool++;
                        } else if (k == OBJ) {
                            if (share[i]) {
                                nShared++;
                            } else {
                                nDeep++;
                            }
                        } else {
                            nOther++;
                        }
                    }
                }
            }

            long[] intOffs = canUnsafe ? new long[nInt] : null;
            long[] floatOffs = canUnsafe ? new long[nFloat] : null;
            long[] boolOffs = canUnsafe ? new long[nBool] : null;
            long[] otherOffs = canUnsafe ? new long[nOther] : null;
            byte[] otherKinds = canUnsafe ? new byte[nOther] : null;
            long[] sharedOffs = canUnsafe ? new long[nShared] : null;
            long[] deepOffs = canUnsafe ? new long[nDeep] : null;

            if (canUnsafe) {
                int iInt = 0, iFloat = 0, iBool = 0, iOther = 0, iShared = 0, iDeep = 0;
                for (int i = 0; i < n; i++) {
                    byte k = kind[i];
                    long off = offsets[i];
                    if (k == INT) {
                        intOffs[iInt++] = off;
                    } else if (k == FLOAT) {
                        floatOffs[iFloat++] = off;
                    } else if (k == BOOL) {
                        boolOffs[iBool++] = off;
                    } else if (k == OBJ) {
                        if (share[i]) {
                            sharedOffs[iShared++] = off;
                        } else {
                            deepOffs[iDeep++] = off;
                        }
                    } else {
                        otherOffs[iOther] = off;
                        otherKinds[iOther] = k;
                        iOther++;
                    }
                }
            }

            boolean isCreature = com.megacrit.cardcrawl.core.AbstractCreature.class.isAssignableFrom(c);
            boolean isEffect = com.megacrit.cardcrawl.vfx.AbstractGameEffect.class.isAssignableFrom(c);
            return new Plan(fields, share, kind, canUnsafe, isCreature, isEffect,
                    intOffs, floatOffs, boolOffs, otherOffs, otherKinds, sharedOffs, deepOffs);
        }
    };

    private static byte kindOf(Class<?> t) {
        if (t == boolean.class) {
            return BOOL;
        }
        if (t == int.class) {
            return INT;
        }
        if (t == long.class) {
            return LONG;
        }
        if (t == float.class) {
            return FLOAT;
        }
        if (t == double.class) {
            return DOUBLE;
        }
        if (t == short.class) {
            return SHORT;
        }
        if (t == byte.class) {
            return BYTE;
        }
        if (t == char.class) {
            return CHAR;
        }
        return OBJ;
    }

    /**
     * Diagnostic switch (P1-2d-2): true restores the pre-optimisation reflective copy loop.
     */
    public static volatile boolean fieldLegacy = Boolean.getBoolean("sts1solver.clone.legacy");

    public int objects() {
        return objects;
    }

    public int shared() {
        return shared;
    }

    public int failures() {
        return failures;
    }

    public IdentityHashMap<Object, Object> identity() {
        return map;
    }

    @SuppressWarnings("unchecked")
    public <T> T copy(T root) {
        return (T) walk(root, 0);
    }

    private Object walk(Object o, int depth) {
        if (o == null) {
            return null;
        }
        Class<?> c = o.getClass();
        if (c.isPrimitive() || ClonePolicy.share(o, c)) {
            shared++;
            return o;
        }
        Object got = map.get(o);
        if (got != null) {
            return got;
        }
        // Fast path 1: Color (every card/creature/relic carries multiple mutable Colors)
        if (!fieldLegacy && c == Color.class) {
            Color src = (Color) o;
            Color dst = new Color(src.r, src.g, src.b, src.a);
            map.put(o, dst);
            objects++;
            return dst;
        }
        // Fast path 2: ArrayList (hundreds per fork; avoids over-capacity elementData reflection)
        if (!fieldLegacy && c == ArrayList.class) {
            if (depth > MAX_DEPTH) {
                failures++;
                return o;
            }
            ArrayList<?> src = (ArrayList<?>) o;
            int n = src.size();
            ArrayList<Object> dst = new ArrayList<Object>(n);
            map.put(o, dst);
            objects++;
            int nextDepth = depth + 1;
            for (int i = 0; i < n; i++) {
                Object elem = src.get(i);
                dst.add(elem == null ? null : walk(elem, nextDepth));
            }
            return dst;
        }
        // Fast path 3: java.util.Random (position-preserving stream copy in ~10ns vs serialization)
        if (c == java.util.Random.class) {
            Object snapshot = fieldLegacy ? null : UnsafeAccess.copyRandomFast((java.util.Random) o);
            if (snapshot == null) {
                snapshot = copyRandomState((java.util.Random) o);
            }
            if (snapshot != null) {
                map.put(o, snapshot);
                objects++;
                return snapshot;
            }
        }
        if (depth > MAX_DEPTH) {
            failures++;
            return o;
        }
        if (c.isArray()) {
            return copyArray(o, c, depth);
        }
        if (ClonePolicy.denyRecurse(c)) {
            shared++;
            return o;
        }

        if (fieldLegacy) {
            return walkLegacy(o, c, depth);
        }

        Plan plan = PLANS.get(c);
        Object copy;
        try {
            copy = plan.unsafeReady ? UnsafeAccess.allocate(c) : Instantiator.allocate(c);
        } catch (Throwable t) {
            failures++;
            if (failures < 20) {
                Log.warn("clone: cannot allocate " + c.getName() + " (" + t.getMessage() + "), sharing");
            }
            return o;
        }
        map.put(o, copy);
        objects++;
        if (plan.isEffect) {
            EFFECT_CLONES.add(copy);
            if (EFFECT_CLONES.size() < 10) {
                Log.warn("clone: an EFFECT was copied (" + c.getName()
                        + "); effects must be shared -- VfxGuard will drop it");
            }
        }

        if (plan.unsafeReady) {
            copyFieldsUnsafe(o, copy, plan, depth + 1);
        } else {
            copyFieldsReflect(o, copy, c, plan, depth + 1);
        }

        if (plan.isCreature) {
            SpineIsolation.isolate((com.megacrit.cardcrawl.core.AbstractCreature) copy);
        }
        return copy;
    }

    private void copyFieldsUnsafe(Object o, Object copy, Plan plan, int nextDepth) {
        try {
            long[] ints = plan.intOffsets;
            for (int i = 0, len = ints.length; i < len; i++) {
                long off = ints[i];
                UnsafeAccess.putInt(copy, off, UnsafeAccess.getInt(o, off));
            }
            long[] floats = plan.floatOffsets;
            for (int i = 0, len = floats.length; i < len; i++) {
                long off = floats[i];
                UnsafeAccess.putFloat(copy, off, UnsafeAccess.getFloat(o, off));
            }
            long[] bools = plan.boolOffsets;
            for (int i = 0, len = bools.length; i < len; i++) {
                long off = bools[i];
                UnsafeAccess.putBoolean(copy, off, UnsafeAccess.getBoolean(o, off));
            }
            long[] others = plan.otherPrimOffsets;
            byte[] otherKinds = plan.otherPrimKinds;
            for (int i = 0, len = others.length; i < len; i++) {
                long off = others[i];
                switch (otherKinds[i]) {
                    case LONG:
                        UnsafeAccess.putLong(copy, off, UnsafeAccess.getLong(o, off));
                        break;
                    case DOUBLE:
                        UnsafeAccess.putDouble(copy, off, UnsafeAccess.getDouble(o, off));
                        break;
                    case SHORT:
                        UnsafeAccess.putShort(copy, off, UnsafeAccess.getShort(o, off));
                        break;
                    case BYTE:
                        UnsafeAccess.putByte(copy, off, UnsafeAccess.getByte(o, off));
                        break;
                    default:
                        UnsafeAccess.putChar(copy, off, UnsafeAccess.getChar(o, off));
                        break;
                }
            }
            long[] sharedOffs = plan.sharedObjOffsets;
            for (int i = 0, len = sharedOffs.length; i < len; i++) {
                long off = sharedOffs[i];
                Object v = UnsafeAccess.getObject(o, off);
                if (v != null) {
                    UnsafeAccess.putObject(copy, off, v);
                }
            }
            long[] deepOffs = plan.deepObjOffsets;
            for (int i = 0, len = deepOffs.length; i < len; i++) {
                long off = deepOffs[i];
                Object v = UnsafeAccess.getObject(o, off);
                if (v != null) {
                    UnsafeAccess.putObject(copy, off, walk(v, nextDepth));
                }
            }
        } catch (Throwable t) {
            failures++;
            if (failures < 20) {
                Log.warn("clone: unsafe copy failed on " + o.getClass().getName() + ": " + t);
            }
            copyFieldsReflect(o, copy, o.getClass(), plan, nextDepth);
        }
    }

    private void copyFieldsReflect(Object o, Object copy, Class<?> c, Plan plan, int nextDepth) {
        Field[] fs = plan.fields;
        for (int i = 0; i < fs.length; i++) {
            Field f = fs[i];
            try {
                switch (plan.kind[i]) {
                    case OBJ: {
                        Object v = f.get(o);
                        if (v != null) {
                            if (plan.share[i]) {
                                f.set(copy, v);
                            } else {
                                f.set(copy, walk(v, nextDepth));
                            }
                        }
                        break;
                    }
                    case BOOL:
                        f.setBoolean(copy, f.getBoolean(o));
                        break;
                    case INT:
                        f.setInt(copy, f.getInt(o));
                        break;
                    case LONG:
                        f.setLong(copy, f.getLong(o));
                        break;
                    case FLOAT:
                        f.setFloat(copy, f.getFloat(o));
                        break;
                    case DOUBLE:
                        f.setDouble(copy, f.getDouble(o));
                        break;
                    case SHORT:
                        f.setShort(copy, f.getShort(o));
                        break;
                    case BYTE:
                        f.setByte(copy, f.getByte(o));
                        break;
                    default:
                        f.setChar(copy, f.getChar(o));
                        break;
                }
            } catch (Throwable t) {
                failures++;
                if (failures < 20) {
                    Log.warn("clone: cannot copy " + c.getName() + "." + f.getName() + ": " + t);
                }
            }
        }
    }

    private Object walkLegacy(Object o, Class<?> c, int depth) {
        Object copy;
        try {
            copy = Instantiator.allocate(c);
        } catch (Throwable t) {
            failures++;
            if (failures < 20) {
                Log.warn("clone: cannot allocate " + c.getName() + " (" + t.getMessage() + "), sharing");
            }
            return o;
        }
        map.put(o, copy);
        objects++;
        if (copy instanceof com.megacrit.cardcrawl.vfx.AbstractGameEffect) {
            EFFECT_CLONES.add(copy);
        }
        List<Field> fields = Reflect.instanceFields(c);
        for (int i = 0; i < fields.size(); i++) {
            Field f = fields.get(i);
            Object v;
            try {
                v = f.get(o);
            } catch (Throwable t) {
                continue;
            }
            if (ClonePolicy.shareField(f)) {
                try {
                    f.set(copy, v);
                } catch (Throwable t) {
                    failures++;
                }
                continue;
            }
            Object cv = walk(v, depth + 1);
            try {
                f.set(copy, cv);
            } catch (Throwable t) {
                failures++;
            }
        }
        if (copy instanceof com.megacrit.cardcrawl.core.AbstractCreature) {
            SpineIsolation.isolate((com.megacrit.cardcrawl.core.AbstractCreature) copy);
        }
        return copy;
    }

    /** A {@link java.util.Random} sitting at the same position in its stream, or null. */
    private static Object copyRandomState(java.util.Random r) {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(256);
            java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes);
            out.writeObject(r);
            out.close();
            java.io.ObjectInputStream in = new java.io.ObjectInputStream(
                    new java.io.ByteArrayInputStream(bytes.toByteArray()));
            Object copy = in.readObject();
            in.close();
            return copy;
        } catch (Throwable t) {
            Log.warnEvery("clone-random", 30000L,
                    "cannot copy a java.util.Random by stream position (" + t + "); "
                            + "sandbox draws will advance the live stream");
            return null;
        }
    }

    private Object copyArray(Object o, Class<?> c, int depth) {
        Class<?> comp = c.getComponentType();
        int len = Array.getLength(o);
        Object copy = Array.newInstance(comp, len);
        map.put(o, copy);
        objects++;
        if (comp.isPrimitive()) {
            System.arraycopy(o, 0, copy, 0, len);
            return copy;
        }
        if (arrayLegacy) {
            for (int i = 0; i < len; i++) {
                Array.set(copy, i, walk(Array.get(o, i), depth + 1));
            }
            return copy;
        }
        Object[] src = (Object[]) o;
        Object[] dst = (Object[]) copy;
        int nextDepth = depth + 1;
        for (int i = 0; i < len; i++) {
            Object e = src[i];
            if (e != null) {
                dst[i] = walk(e, nextDepth);
            }
        }
        return copy;
    }

    /** True when {@code a} and {@code b} are the same object or both null. */
    static boolean same(Object a, Object b) {
        return a == b;
    }

    @SuppressWarnings("unused")
    private static boolean isContainer(Object o) {
        return o instanceof List || o instanceof Map;
    }
}
