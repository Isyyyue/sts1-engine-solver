package sts1solver.reflect;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Gen-3 极速内存字段读写桥（基于 {@code sun.misc.Unsafe} + {@code static final MethodHandle}）：
 *
 * <p>与 {@link Instantiator} 相同，采用运行时绑定 {@code MethodHandle} 保持 {@code --release 8} 兼容；
 * HotSpot C2 JIT 会将 {@code static final MethodHandle.invokeExact} 常量折叠为直接内存指令，
 * 消除热路径中每字段的反射权限校验与装箱开销。不可用时 {@link #available()} 返回 false，
 * 调用方自动回退到标准 {@code Field} 路径。
 */
public final class UnsafeAccess {

    private static final boolean AVAILABLE;
    private static final MethodHandle ALLOCATE;
    private static final MethodHandle FIELD_OFFSET;
    private static final MethodHandle STATIC_FIELD_BASE;
    private static final MethodHandle STATIC_FIELD_OFFSET;
    private static final MethodHandle GET_OBJ;
    private static final MethodHandle PUT_OBJ;
    private static final MethodHandle GET_BOOL;
    private static final MethodHandle PUT_BOOL;
    private static final MethodHandle GET_INT;
    private static final MethodHandle PUT_INT;
    private static final MethodHandle GET_LONG;
    private static final MethodHandle PUT_LONG;
    private static final MethodHandle GET_FLOAT;
    private static final MethodHandle PUT_FLOAT;
    private static final MethodHandle GET_DOUBLE;
    private static final MethodHandle PUT_DOUBLE;
    private static final MethodHandle GET_SHORT;
    private static final MethodHandle PUT_SHORT;
    private static final MethodHandle GET_BYTE;
    private static final MethodHandle PUT_BYTE;
    private static final MethodHandle GET_CHAR;
    private static final MethodHandle PUT_CHAR;

    // Fast java.util.Random position copy offsets (replaces slow ObjectOutputStream serialization)
    private static final boolean RANDOM_FAST_OK;
    private static final long RANDOM_SEED_OFF;
    private static final long RANDOM_HAVE_GAUSS_OFF;
    private static final long RANDOM_NEXT_GAUSS_OFF;
    private static final long ATOMIC_LONG_VAL_OFF;

    static {
        boolean ok = false;
        MethodHandle alloc = null, fOff = null, sBase = null, sOff = null;
        MethodHandle gObj = null, pObj = null;
        MethodHandle gBool = null, pBool = null;
        MethodHandle gInt = null, pInt = null;
        MethodHandle gLong = null, pLong = null;
        MethodHandle gFloat = null, pFloat = null;
        MethodHandle gDouble = null, pDouble = null;
        MethodHandle gShort = null, pShort = null;
        MethodHandle gByte = null, pByte = null;
        MethodHandle gChar = null, pChar = null;
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object u = f.get(null);
            MethodHandles.Lookup lk = MethodHandles.lookup();
            alloc = bind(lk, uc, u, "allocateInstance", Class.class);
            fOff = bind(lk, uc, u, "objectFieldOffset", Field.class);
            sBase = bind(lk, uc, u, "staticFieldBase", Field.class);
            sOff = bind(lk, uc, u, "staticFieldOffset", Field.class);
            gObj = bind(lk, uc, u, "getObject", Object.class, long.class);
            pObj = bind(lk, uc, u, "putObject", Object.class, long.class, Object.class);
            gBool = bind(lk, uc, u, "getBoolean", Object.class, long.class);
            pBool = bind(lk, uc, u, "putBoolean", Object.class, long.class, boolean.class);
            gInt = bind(lk, uc, u, "getInt", Object.class, long.class);
            pInt = bind(lk, uc, u, "putInt", Object.class, long.class, int.class);
            gLong = bind(lk, uc, u, "getLong", Object.class, long.class);
            pLong = bind(lk, uc, u, "putLong", Object.class, long.class, long.class);
            gFloat = bind(lk, uc, u, "getFloat", Object.class, long.class);
            pFloat = bind(lk, uc, u, "putFloat", Object.class, long.class, float.class);
            gDouble = bind(lk, uc, u, "getDouble", Object.class, long.class);
            pDouble = bind(lk, uc, u, "putDouble", Object.class, long.class, double.class);
            gShort = bind(lk, uc, u, "getShort", Object.class, long.class);
            pShort = bind(lk, uc, u, "putShort", Object.class, long.class, short.class);
            gByte = bind(lk, uc, u, "getByte", Object.class, long.class);
            pByte = bind(lk, uc, u, "putByte", Object.class, long.class, byte.class);
            gChar = bind(lk, uc, u, "getChar", Object.class, long.class);
            pChar = bind(lk, uc, u, "putChar", Object.class, long.class, char.class);
            ok = true;
        } catch (Throwable ignored) {
            ok = false;
        }
        AVAILABLE = ok;
        ALLOCATE = alloc;
        FIELD_OFFSET = fOff;
        STATIC_FIELD_BASE = sBase;
        STATIC_FIELD_OFFSET = sOff;
        GET_OBJ = gObj;
        PUT_OBJ = pObj;
        GET_BOOL = gBool;
        PUT_BOOL = pBool;
        GET_INT = gInt;
        PUT_INT = pInt;
        GET_LONG = gLong;
        PUT_LONG = pLong;
        GET_FLOAT = gFloat;
        PUT_FLOAT = pFloat;
        GET_DOUBLE = gDouble;
        PUT_DOUBLE = pDouble;
        GET_SHORT = gShort;
        PUT_SHORT = pShort;
        GET_BYTE = gByte;
        PUT_BYTE = pByte;
        GET_CHAR = gChar;
        PUT_CHAR = pChar;

        boolean rOk = false;
        long rSeed = -1L, rHaveG = -1L, rNextG = -1L, aVal = -1L;
        if (ok) {
            try {
                Field seedF = java.util.Random.class.getDeclaredField("seed");
                Field haveGF = java.util.Random.class.getDeclaredField("haveNextNextGaussian");
                Field nextGF = java.util.Random.class.getDeclaredField("nextNextGaussian");
                Field valF = java.util.concurrent.atomic.AtomicLong.class.getDeclaredField("value");
                rSeed = (long) fOff.invokeExact(seedF);
                rHaveG = (long) fOff.invokeExact(haveGF);
                rNextG = (long) fOff.invokeExact(nextGF);
                aVal = (long) fOff.invokeExact(valF);
                // Quick self-check that copying preserves the exact nextInt() sequence
                java.util.Random probe = new java.util.Random(1234567L);
                probe.nextInt();
                Object seedObj = gObj.invokeExact((Object) probe, rSeed);
                long raw = (long) gLong.invokeExact(seedObj, aVal);
                java.util.Random copy = new java.util.Random(0L);
                Object copySeedObj = gObj.invokeExact((Object) copy, rSeed);
                pLong.invokeExact(copySeedObj, aVal, raw);
                rOk = (probe.nextInt() == copy.nextInt());
            } catch (Throwable ignored) {
                rOk = false;
            }
        }
        RANDOM_FAST_OK = rOk;
        RANDOM_SEED_OFF = rSeed;
        RANDOM_HAVE_GAUSS_OFF = rHaveG;
        RANDOM_NEXT_GAUSS_OFF = rNextG;
        ATOMIC_LONG_VAL_OFF = aVal;
    }

    private static MethodHandle bind(MethodHandles.Lookup lk, Class<?> uc, Object u,
                                     String name, Class<?>... params) throws Exception {
        Method m = uc.getMethod(name, params);
        return lk.unreflect(m).bindTo(u);
    }

    private UnsafeAccess() {
    }

    public static boolean available() {
        return AVAILABLE;
    }

    public static Object allocate(Class<?> c) throws Throwable {
        return ALLOCATE.invokeExact(c);
    }

    public static long objectFieldOffset(Field f) {
        try {
            return (long) FIELD_OFFSET.invokeExact(f);
        } catch (Throwable t) {
            return -1L;
        }
    }

    public static Object staticFieldBase(Field f) {
        if (!AVAILABLE || f == null) {
            return null;
        }
        try {
            return STATIC_FIELD_BASE.invokeExact(f);
        } catch (Throwable t) {
            return null;
        }
    }

    public static long staticFieldOffset(Field f) {
        if (!AVAILABLE || f == null) {
            return -1L;
        }
        try {
            return (long) STATIC_FIELD_OFFSET.invokeExact(f);
        } catch (Throwable t) {
            return -1L;
        }
    }

    public static Object getObject(Object o, long offset) throws Throwable {
        return GET_OBJ.invokeExact(o, offset);
    }

    public static void putObject(Object o, long offset, Object v) throws Throwable {
        PUT_OBJ.invokeExact(o, offset, v);
    }

    public static boolean getBoolean(Object o, long offset) throws Throwable {
        return (boolean) GET_BOOL.invokeExact(o, offset);
    }

    public static void putBoolean(Object o, long offset, boolean v) throws Throwable {
        PUT_BOOL.invokeExact(o, offset, v);
    }

    public static int getInt(Object o, long offset) throws Throwable {
        return (int) GET_INT.invokeExact(o, offset);
    }

    public static void putInt(Object o, long offset, int v) throws Throwable {
        PUT_INT.invokeExact(o, offset, v);
    }

    public static long getLong(Object o, long offset) throws Throwable {
        return (long) GET_LONG.invokeExact(o, offset);
    }

    public static void putLong(Object o, long offset, long v) throws Throwable {
        PUT_LONG.invokeExact(o, offset, v);
    }

    public static float getFloat(Object o, long offset) throws Throwable {
        return (float) GET_FLOAT.invokeExact(o, offset);
    }

    public static void putFloat(Object o, long offset, float v) throws Throwable {
        PUT_FLOAT.invokeExact(o, offset, v);
    }

    public static double getDouble(Object o, long offset) throws Throwable {
        return (double) GET_DOUBLE.invokeExact(o, offset);
    }

    public static void putDouble(Object o, long offset, double v) throws Throwable {
        PUT_DOUBLE.invokeExact(o, offset, v);
    }

    public static short getShort(Object o, long offset) throws Throwable {
        return (short) GET_SHORT.invokeExact(o, offset);
    }

    public static void putShort(Object o, long offset, short v) throws Throwable {
        PUT_SHORT.invokeExact(o, offset, v);
    }

    public static byte getByte(Object o, long offset) throws Throwable {
        return (byte) GET_BYTE.invokeExact(o, offset);
    }

    public static void putByte(Object o, long offset, byte v) throws Throwable {
        PUT_BYTE.invokeExact(o, offset, v);
    }

    public static char getChar(Object o, long offset) throws Throwable {
        return (char) GET_CHAR.invokeExact(o, offset);
    }

    public static void putChar(Object o, long offset, char v) throws Throwable {
        PUT_CHAR.invokeExact(o, offset, v);
    }

    /** ~10ns exact-stream-position copy of java.util.Random (replaces slow serialization). */
    public static java.util.Random copyRandomFast(java.util.Random src) {
        if (!RANDOM_FAST_OK || src == null) {
            return null;
        }
        try {
            Object seedObj = GET_OBJ.invokeExact((Object) src, RANDOM_SEED_OFF);
            long rawSeed = (long) GET_LONG.invokeExact(seedObj, ATOMIC_LONG_VAL_OFF);
            boolean haveG = (boolean) GET_BOOL.invokeExact((Object) src, RANDOM_HAVE_GAUSS_OFF);
            double nextG = haveG ? (double) GET_DOUBLE.invokeExact((Object) src, RANDOM_NEXT_GAUSS_OFF) : 0.0;

            java.util.Random dst = new java.util.Random(0L);
            Object dstSeedObj = GET_OBJ.invokeExact((Object) dst, RANDOM_SEED_OFF);
            PUT_LONG.invokeExact(dstSeedObj, ATOMIC_LONG_VAL_OFF, rawSeed);
            if (haveG) {
                PUT_BOOL.invokeExact((Object) dst, RANDOM_HAVE_GAUSS_OFF, true);
                PUT_DOUBLE.invokeExact((Object) dst, RANDOM_NEXT_GAUSS_OFF, nextG);
            }
            return dst;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
