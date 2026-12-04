package sts1solver.parallel;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gen-3 阶段三核心：子优先隔离 ClassLoader。
 *
 * <p>每个后台 Worker 线程独享一个 {@code IsolatedEngineLoader} 实例，使 {@code com.megacrit.cardcrawl.*}
 * （含 {@code AbstractDungeon.player}、{@code GameActionManager.turn}、13 条 RNG 静态槽）及
 * {@code com.badlogic.gdx.Gdx} / {@code MathUtils} 在各自线程中拥有完全独立的静态副本，实现
 * <b>主线程 0ms 阻塞 + 多核真引擎并发搜索</b>。
 *
 * <p>同时共享父 ClassLoader 的 JDK、LWJGL、OpenGL 纹理/字体、Spine 骨骼及 {@link WorkerExchange}，
 * 避免重复加载纹理或触发原生 OpenGL 上下文冲突；在 ModTheSpire 环境下直接优先读取
 * {@code MTSClassLoader.classes} 内存补丁字节码，完整继承所有 {@code @SpirePatch}。
 */
public final class IsolatedEngineLoader extends ClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** 跨所有 Worker 共享的已补丁字节码缓存（含 ModTheSpire Loader.getClassPool() 输出），避免重复读取。 */
    private static final ConcurrentHashMap<String, byte[]> PATCHED_BYTECODE_CACHE =
            new ConcurrentHashMap<String, byte[]>(1024);
    private static final Object POOL_LOCK = new Object();
    private static volatile Object mtsPatchedClassPath;
    private static volatile Method mtsCpOpenClassfile;
    private static volatile Object mtsClassPool;
    private static volatile Method mtsPoolOpenClassfile;
    private static volatile boolean mtsPoolProbed;
    private static volatile String mtsSourceSummary = "unprobed";

    private final ClassLoader sourceLoader;
    private final Map<String, byte[]> mtsPatchedClasses;
    private final int workerId;

    @SuppressWarnings("unchecked")
    public IsolatedEngineLoader(ClassLoader parent, int workerId) {
        super(parent);
        this.sourceLoader = parent;
        this.workerId = workerId;
        Map<String, byte[]> patched = null;
        try {
            Class<?> cl = parent.getClass();
            while (cl != null && cl != ClassLoader.class && cl != Object.class && patched == null) {
                try {
                    Field f = cl.getDeclaredField("classes");
                    f.setAccessible(true);
                    Object v = f.get(parent);
                    if (v instanceof Map) {
                        patched = (Map<String, byte[]>) v;
                        break;
                    }
                } catch (NoSuchFieldException ignored) {
                }
                cl = cl.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        this.mtsPatchedClasses = patched;
    }

    public int workerId() {
        return workerId;
    }

    /**
     * 判断某个类是否应由父 ClassLoader 共享（不可隔离）。
     * - 纯 JDK / 原生 LWJGL / OpenGL 纹理图形对象 / Spine / 日志 / JSON 库：父共享；
     * - {@code com.badlogic.gdx.Gdx} 与 {@code MathUtils}：必须子优先隔离（各自独立的 delta 代理与 RNG）；
     * - {@code com.megacrit.cardcrawl.*}、{@code sts1solver.*}（除 {@code WorkerExchange}）、Mod 类：子优先隔离。
     */
    public static boolean isParentShared(String name) {
        if (name == null) {
            return true;
        }
        if (name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("sun.") || name.startsWith("com.sun.")
                || name.startsWith("jdk.")) {
            return true;
        }
        if (name.startsWith("sts1solver.parallel.WorkerExchange")) {
            return true;
        }
        // 纯只读本地化字符串表（LocalizedStrings / CardStrings / UIStrings 等）父共享：
        // 避免 4 个 Worker 重复深拷贝数千条本地化词条，同时原生兼容 BaseMod 注入的 Mod 本地化文本。
        if (name.startsWith("com.megacrit.cardcrawl.localization.")) {
            return true;
        }
        if (name.equals("com.badlogic.gdx.Gdx")
                || name.equals("com.badlogic.gdx.math.MathUtils")
                || name.startsWith("com.badlogic.gdx.math.MathUtils$")
                // 关键修复：ModTheSpire 的 SpireReturn.Return(T) 复用单个全局静态可变单例 PLACEHOLDER.value，
                // 绝对不能跨线程/跨 ClassLoader 共享，否则后台 Worker 执行任何 @SpirePrefixPatch 都会覆盖主线程返回值导致 ClassCastException！
                || name.equals("com.evacipated.cardcrawl.modthespire.lib.SpireReturn")) {
            return false;
        }
        if (name.startsWith("com.badlogic.gdx.")
                || name.startsWith("com.evacipated.cardcrawl.modthespire.")
                || name.startsWith("org.lwjgl.")
                || name.startsWith("com.esotericsoftware.")
                || name.startsWith("org.apache.")
                || name.startsWith("com.google.")
                || name.startsWith("org.json.")
                || name.startsWith("org.slf4j.")
                || name.startsWith("javassist.")
                || name.startsWith("org.objectweb.")
                || name.startsWith("net.arikia.")) {
            return true;
        }
        return false;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c != null) {
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
            if (isParentShared(name)) {
                c = super.loadClass(name, false);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
            try {
                c = findClass(name);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            } catch (ClassNotFoundException e) {
                // 资源不在本地类路径时回退父加载器
                c = super.loadClass(name, false);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] bytes = readClassBytes(name);
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        int lastDot = name.lastIndexOf('.');
        if (lastDot > 0) {
            String pkgName = name.substring(0, lastDot);
            if (getPackage(pkgName) == null) {
                try {
                    definePackage(pkgName, null, null, null, null, null, null, null);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return defineClass(name, bytes, 0, bytes.length);
    }

    public static String mtsBytecodeSource() {
        return mtsSourceSummary;
    }

    /** 供离线无头多角色基准器（tools/MultiCharBench）预注册无 GL 补丁字节码。 */
    public static void registerPatchedBytes(String className, byte[] bytes) {
        if (className != null && bytes != null && bytes.length > 0) {
            PATCHED_BYTECODE_CACHE.put(className, bytes);
        }
    }

    private static void probeMtsClassPool(ClassLoader loader) {
        if (mtsPoolProbed) {
            return;
        }
        synchronized (POOL_LOCK) {
            if (mtsPoolProbed) {
                return;
            }
            try {
                Class<?> loaderCls = Class.forName("com.evacipated.cardcrawl.modthespire.Loader", false, loader);
                Method getPool = loaderCls.getMethod("getClassPool");
                Object pool = getPool.invoke(null);
                if (pool != null) {
                    mtsClassPool = pool;
                    // 1. 直接提取 MTSClassPool.classPaths 中的 ByteArrayMapClassPath（包含全部已编译 @SpirePatch 补丁字节码！）
                    try {
                        Field cpsF = null;
                        Class<?> cur = pool.getClass();
                        while (cur != null && cur != Object.class && cpsF == null) {
                            try {
                                cpsF = cur.getDeclaredField("classPaths");
                            } catch (NoSuchFieldException ignored) {
                                cur = cur.getSuperclass();
                            }
                        }
                        if (cpsF != null) {
                            cpsF.setAccessible(true);
                            Object listObj = cpsF.get(pool);
                            if (listObj instanceof java.util.List) {
                                java.util.List<?> cps = (java.util.List<?>) listObj;
                                for (int i = 0; i < cps.size(); i++) {
                                    Object cp = cps.get(i);
                                    if (cp != null && cp.getClass().getName().endsWith("ByteArrayMapClassPath")) {
                                        Method m = cp.getClass().getMethod("openClassfile", String.class);
                                        mtsPatchedClassPath = cp;
                                        mtsCpOpenClassfile = m;
                                        int sz = -1;
                                        try {
                                            Field cf = cp.getClass().getDeclaredField("classes");
                                            cf.setAccessible(true);
                                            Object cm = cf.get(cp);
                                            if (cm instanceof Map) sz = ((Map<?, ?>) cm).size();
                                        } catch (Throwable ignored) {
                                        }
                                        mtsSourceSummary = "MTS ByteArrayMapClassPath (" + sz + " patched classes)";
                                        break;
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    // 2. 同时反射获取 protected ClassPool.openClassfile(String) 作为次级通道
                    try {
                        Class<?> cur = pool.getClass();
                        while (cur != null && cur != Object.class) {
                            try {
                                Method dm = cur.getDeclaredMethod("openClassfile", String.class);
                                dm.setAccessible(true);
                                mtsPoolOpenClassfile = dm;
                                if (mtsPatchedClassPath == null) {
                                    mtsSourceSummary = "MTS ClassPool.openClassfile";
                                }
                                break;
                            } catch (NoSuchMethodException ignored) {
                                cur = cur.getSuperclass();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
                mtsSourceSummary = "classpath-fallback (no MTS Loader)";
            }
            mtsPoolProbed = true;
        }
    }

    private byte[] readClassBytes(String name) {
        byte[] cached = PATCHED_BYTECODE_CACHE.get(name);
        if (cached != null) {
            return cached;
        }
        probeMtsClassPool(sourceLoader);
        // 1. 最高优先级：直接读取 ModTheSpire ByteArrayMapClassPath（100% 携带全部 @SpirePatch 补丁，无锁只读 Map）
        Object cp = mtsPatchedClassPath;
        Method cpOpen = mtsCpOpenClassfile;
        if (cp != null && cpOpen != null) {
            InputStream in = null;
            try {
                in = (InputStream) cpOpen.invoke(cp, name);
                if (in != null) {
                    byte[] bytes = readAll(in);
                    if (bytes != null && bytes.length > 0) {
                        PATCHED_BYTECODE_CACHE.putIfAbsent(name, bytes);
                        return bytes;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Throwable ignored) {}
                }
            }
        }
        // 2. 次级优先级：MTSClassLoader.classes（尚未被主线程加载的补丁类）
        if (mtsPatchedClasses != null) {
            byte[] patched = mtsPatchedClasses.get(name);
            if (patched != null && patched.length > 0) {
                PATCHED_BYTECODE_CACHE.putIfAbsent(name, patched);
                return patched;
            }
        }
        // 3. 第三优先级：protected ClassPool.openClassfile(String)
        Object pool = mtsClassPool;
        Method poolOpen = mtsPoolOpenClassfile;
        if (pool != null && poolOpen != null) {
            InputStream in = null;
            try {
                synchronized (POOL_LOCK) {
                    in = (InputStream) poolOpen.invoke(pool, name);
                }
                if (in != null) {
                    byte[] bytes = readAll(in);
                    if (bytes != null && bytes.length > 0) {
                        PATCHED_BYTECODE_CACHE.putIfAbsent(name, bytes);
                        return bytes;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Throwable ignored) {}
                }
            }
        }
        // 4. 最后回退常规类路径资源读取（未打补丁的原版类或离线测试）
        String resPath = name.replace('.', '/') + ".class";
        InputStream in = sourceLoader.getResourceAsStream(resPath);
        if (in == null) {
            return null;
        }
        try {
            byte[] bytes = readAll(in);
            if (bytes != null && bytes.length > 0) {
                PATCHED_BYTECODE_CACHE.putIfAbsent(name, bytes);
            }
            return bytes;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] readAll(InputStream in) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) >= 0) {
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
