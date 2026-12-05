package sts1solver.parallel;

import com.badlogic.gdx.graphics.Color;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.potions.PotionSlot;
import sts1solver.mirror.World;
import sts1solver.reflect.UnsafeAccess;
import sts1solver.search.Limits;
import sts1solver.search.PotionBook;
import sts1solver.search.PotionPolicy;
import sts1solver.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gen-3 阶段三：进程内多核隔离 ClassLoader 真引擎求解池。
 *
 * <p>在独立后台守护线程中维护 N 个 {@link IsolatedEngineLoader}（每个 Worker 独享完整隔离的
 * {@code AbstractDungeon} 静态槽），使真引擎搜索完全脱离主渲染线程（主线程 0ms 阻塞），同时利用
 * 多核并行探索多个药水档位与 Beam 宽度组合。所有 Worker 产出的候选动作序列最终均由主 ClassLoader
 * 通过 {@code Solver.replay} 实跑验真后再采纳，并内置断路器：遇到极端 Mod 兼容性问题自动降级回单核 Gen-3。
 */
public final class ParallelEnginePool {

    private static volatile boolean enabled = true;
    private static volatile String disabledReason = null;
    private static volatile int consecutiveFailures = 0;

    private static final int WORKER_COUNT = Math.max(2,
            Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));

    /** 串行化首次冷启动的基础静态水合与 AbstractDungeon.<clinit>，避免 4 线程并发触发 DisplayConfig/UI 初始化竞态。 */
    private static final Object BASE_INIT_LOCK = new Object();

    private static final WorkerSlot[] SLOTS = new WorkerSlot[WORKER_COUNT];
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(WORKER_COUNT, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "sts1-gen3-engine-worker-" + THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        }
    });

    private static final class WorkerSlot {
        final int id;
        IsolatedEngineLoader loader;
        CrossLoaderBridge bridge;
        Method runSearchMethod;
        boolean baseHydrated;
        /** 防卡死隔离标记：若某核在硬超时后仍滞留在引擎调用内，在退出前禁止被后续任务复用。 */
        final AtomicBoolean busy = new AtomicBoolean(false);
        volatile long busySinceMs = 0L;

        WorkerSlot(int id) {
            this.id = id;
        }

        synchronized void ensureInitialized() throws Exception {
            if (loader != null && runSearchMethod != null) {
                return;
            }
            ClassLoader parent = ParallelEnginePool.class.getClassLoader();
            loader = new IsolatedEngineLoader(parent, id);
            bridge = new CrossLoaderBridge(loader);
            Class<?> runnerCls = loader.loadClass("sts1solver.search.WorkerRunner");
            runSearchMethod = runnerCls.getMethod("runSearch",
                    WorkerExchange.TaskSpec.class, WorkerExchange.SharedControl.class);
            // 先初始化无头 Gdx.graphics 代理，避免后续类静态初始化访问 Gdx.graphics 空指针
            Method initEnv = runnerCls.getMethod("initHeadlessEnv");
            initEnv.invoke(null);
            // 复制 Gdx.app / files / input / gl / audio（绝不覆盖 worker 私有 Gdx.graphics）
            copyGdxBindings();
        }

        private void copyGdxBindings() {
            try {
                Class<?> srcGdx = com.badlogic.gdx.Gdx.class;
                Class<?> dstGdx = loader.loadClass("com.badlogic.gdx.Gdx");
                String[] fields = {"app", "files", "input", "gl", "gl20", "gl30", "audio", "net"};
                for (int i = 0; i < fields.length; i++) {
                    try {
                        Field sf = srcGdx.getField(fields[i]);
                        Field df = dstGdx.getField(fields[i]);
                        df.set(null, sf.get(null));
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        synchronized void hydrateStaticBaseOnce() {
            if (baseHydrated) {
                return;
            }
            synchronized (BASE_INIT_LOCK) {
                if (baseHydrated) {
                    return;
                }
                long t0 = System.currentTimeMillis();
                IdentityHashMap<Object, Object> seen = new IdentityHashMap<Object, Object>(2048);
                // 严格遵守 STS1 <clinit> 依赖拓扑序：
                // 1. Settings（零依赖叶类，先写入 scale / language / BIG_TEXT_MODE 等全局配置）
                copyClassStaticsSafe("com.megacrit.cardcrawl.core.Settings", true, seen);
                // 2. CardCrawlGame.languagePack 必须在任何 Card/Monster/Dungeon/GameDictionary 初始化前写入！
                String[] ccgSafeFields = {
                        "languagePack", "VERSION_NUM", "TRUE_VERSION_NUM", "mode",
                        "chosenCharacter", "loadingSave", "saveSlot", "playerName", "alias",
                        "monstersSlain", "elites1Slain", "elites2Slain", "elites3Slain",
                        "elitesModdedSlain", "champion", "perfect", "overkill", "combo",
                        "goldGained", "cardsPurged", "potionsBought", "mysteryMachine",
                        "playtime", "stopClock", "trial", "displayVersion", "preferenceDir"
                };
                for (int i = 0; i < ccgSafeFields.length; i++) {
                    bridge.copyStaticField(com.megacrit.cardcrawl.core.CardCrawlGame.class, ccgSafeFields[i], seen);
                }
                // 3. 共享纹理/字体只读引用 + UnlockTracker（AbstractDungeon.<clinit> -> OptionsPanel 会读 achievementPref！）
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.ImageMaster", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.FontHelper", false, seen);
                // 隔离每个 Worker 的 FontHelper.layout 与 newMsg，严禁与主渲染线程共用同一个 GlyphLayout / StringBuilder！
                try {
                    Class<?> dstFh = loader.loadClass("com.megacrit.cardcrawl.helpers.FontHelper");
                    Field layF = findField(dstFh, "layout");
                    if (layF != null) {
                        layF.setAccessible(true);
                        layF.set(null, new com.badlogic.gdx.graphics.g2d.GlyphLayout());
                    }
                    Field msgF = findField(dstFh, "newMsg");
                    if (msgF != null) {
                        msgF.setAccessible(true);
                        msgF.set(null, new StringBuilder(64));
                    }
                } catch (Throwable ignored) {
                }
                copyClassStaticsSafe("com.megacrit.cardcrawl.unlock.UnlockTracker", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.TipTracker", false, seen);
                // 4. 此时 Settings + languagePack + ImageMaster + FontHelper 全部就绪，安全初始化词典、图鉴与卡牌/能力静态图集
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.GameDictionary", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.cards.AbstractCard", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.powers.AbstractPower", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.CardLibrary", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.RelicLibrary", false, seen);
                copyClassStaticsSafe("com.megacrit.cardcrawl.helpers.PotionHelper", false, seen);
                // 5. 强制安装无头静音音频桩与只读安全参数（覆盖 Settings 中复制过来的真实音量）
                try {
                    Class<?> runnerCls = loader.loadClass("sts1solver.search.WorkerRunner");
                    Method stubs = runnerCls.getMethod("installHeadlessStubs");
                    stubs.invoke(null);
                } catch (Throwable ignored) {
                }
                // 5.5 初始化隔离 basemod.BaseMod 的静态订阅列表与容器（BaseMod.<clinit> 不创建列表，
                //     未初始化会导致 BaseMod.publishOnCardUse / publishPostDraw 等补丁钩子全抛 NPE！）
                initBaseModStaticsSafe();
                // 6. 在 BASE_INIT_LOCK 保护下一次性触发 AbstractDungeon.<clinit>，避免后续多核并发进 <clinit>
                try {
                    Class.forName("com.megacrit.cardcrawl.dungeons.AbstractDungeon", true, loader);
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    Log.warn("gen3 parallel worker-" + id + ": AbstractDungeon.<clinit> failed: "
                            + cause.getClass().getSimpleName() + ": " + cause.getMessage());
                }
                baseHydrated = true;
                Log.info("gen3 parallel worker-" + id + ": hydrated base statics in "
                        + (System.currentTimeMillis() - t0) + "ms | bytecode="
                        + IsolatedEngineLoader.mtsBytecodeSource());
            }
        }

        synchronized void hydrateCombat(List<Object[]> snapshotEntries) {
            IdentityHashMap<Object, Object> seen = new IdentityHashMap<Object, Object>(2048);
            // 同步当前局的牌池/遗物池/进阶/层数等只读静态上下文
            String[] dungeonRunFields = {
                    "ascensionLevel", "isAscensionMode", "actNum", "floorNum",
                    "id", "name", "bossKey", "lastCombatMetricKey", "rs",
                    "fadeColor", "sourceFadeColor", "topGradientColor", "botGradientColor",
                    "srcCommonCardPool", "srcUncommonCardPool", "srcRareCardPool",
                    "srcColorlessCardPool", "srcCurseCardPool",
                    "commonCardPool", "uncommonCardPool", "rareCardPool",
                    "colorlessCardPool", "curseCardPool",
                    "commonRelicPool", "uncommonRelicPool", "rareRelicPool",
                    "shopRelicPool", "bossRelicPool"
            };
            for (int i = 0; i < dungeonRunFields.length; i++) {
                bridge.copyStaticField(AbstractDungeon.class, dungeonRunFields[i], seen);
            }
            // 写入本次战斗捕获的 453 个镜像静态槽
            for (int i = 0; i < snapshotEntries.size(); i++) {
                Object[] entry = snapshotEntries.get(i);
                Class<?> owner = (Class<?>) entry[0];
                String fieldName = (String) entry[1];
                Object value = entry[2];
                boolean isColor = Boolean.TRUE.equals(entry[3]);
                writeSnapshotEntry(owner, fieldName, value, isColor, seen);
            }
            // 关键修复：必须在 snapshotEntries 写完之后再兜底恢复 AbstractDungeon.fadeColor/scene 与 CardCrawlGame.dungeon！
            // 否则 Statics.specs() 中把 CardCrawlGame.dungeon 当作 shell 静态槽写入 null，会直接把刚分配的 dungeon 壳覆盖掉，
            // 导致 ExhaustSpecificCardAction.update:34 / ExhaustAction.update:95,104 调用 checkForPactAchievement() 抛 NPE！
            try {
                Class<?> dstDungeon = loader.loadClass("com.megacrit.cardcrawl.dungeons.AbstractDungeon");
                String[] colorNames = {"fadeColor", "sourceFadeColor", "topGradientColor", "botGradientColor"};
                for (int i = 0; i < colorNames.length; i++) {
                    Field cf = findField(dstDungeon, colorNames[i]);
                    if (cf != null) {
                        cf.setAccessible(true);
                        if (cf.get(null) == null) {
                            cf.set(null, new Color(0.0f, 0.0f, 0.0f, 1.0f));
                        }
                    }
                }
                Object srcScene = AbstractDungeon.scene;
                if (srcScene != null) {
                    Field scF = findField(dstDungeon, "scene");
                    if (scF != null) {
                        scF.setAccessible(true);
                        Class<?> dstSceneCls = bridge.mapClass(srcScene.getClass());
                        Object curSc = scF.get(null);
                        if (curSc == null || curSc.getClass() != dstSceneCls) {
                            scF.set(null, UnsafeAccess.allocate(dstSceneCls));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object srcDungeon = com.megacrit.cardcrawl.core.CardCrawlGame.dungeon;
                Class<?> dstCcg = loader.loadClass("com.megacrit.cardcrawl.core.CardCrawlGame");
                Field dgF = findField(dstCcg, "dungeon");
                if (dgF != null) {
                    dgF.setAccessible(true);
                    Class<?> dstDgCls = srcDungeon != null
                            ? bridge.mapClass(srcDungeon.getClass())
                            : loader.loadClass("com.megacrit.cardcrawl.dungeons.Exordium");
                    Object existing = dgF.get(null);
                    if (existing == null || existing.getClass() != dstDgCls) {
                        dgF.set(null, UnsafeAccess.allocate(dstDgCls));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private void writeSnapshotEntry(Class<?> srcOwner, String fieldName, Object value,
                                        boolean isColor, IdentityHashMap<Object, Object> seen) {
            try {
                Class<?> dstOwner = bridge.mapClass(srcOwner);
                Field df = findField(dstOwner, fieldName);
                if (df == null) {
                    return;
                }
                df.setAccessible(true);
                if (isColor) {
                    if (value instanceof float[]) {
                        Object existing = df.get(null);
                        float[] rgba = (float[]) value;
                        if (existing instanceof Color && rgba.length >= 4) {
                            ((Color) existing).set(rgba[0], rgba[1], rgba[2], rgba[3]);
                        }
                    }
                    return;
                }
                Object mapped = bridge.translateWithMap(value, seen);
                Object base = UnsafeAccess.staticFieldBase(df);
                long off = base != null ? UnsafeAccess.staticFieldOffset(df) : -1L;
                Class<?> t = df.getType();
                if (base != null && off >= 0L) {
                    if (t == int.class) {
                        if (mapped instanceof Number) UnsafeAccess.putInt(base, off, ((Number) mapped).intValue());
                    } else if (t == boolean.class) {
                        if (mapped instanceof Boolean) UnsafeAccess.putBoolean(base, off, ((Boolean) mapped).booleanValue());
                    } else if (t == float.class) {
                        if (mapped instanceof Number) UnsafeAccess.putFloat(base, off, ((Number) mapped).floatValue());
                    } else if (t == long.class) {
                        if (mapped instanceof Number) UnsafeAccess.putLong(base, off, ((Number) mapped).longValue());
                    } else if (t == double.class) {
                        if (mapped instanceof Number) UnsafeAccess.putDouble(base, off, ((Number) mapped).doubleValue());
                    } else if (t == short.class) {
                        if (mapped instanceof Number) UnsafeAccess.putShort(base, off, ((Number) mapped).shortValue());
                    } else if (t == byte.class) {
                        if (mapped instanceof Number) UnsafeAccess.putByte(base, off, ((Number) mapped).byteValue());
                    } else if (t == char.class) {
                        if (mapped instanceof Character) UnsafeAccess.putChar(base, off, ((Character) mapped).charValue());
                    } else {
                        if (mapped == null || t.isInstance(mapped)) {
                            UnsafeAccess.putObject(base, off, mapped);
                        }
                    }
                } else {
                    df.set(null, mapped);
                }
            } catch (Throwable ignored) {
            }
        }

        private void initBaseModStaticsSafe() {
            try {
                Class<?> srcBm = Class.forName("basemod.BaseMod", false, ParallelEnginePool.class.getClassLoader());
                Class<?> dstBm = loader.loadClass("basemod.BaseMod");
                Field[] dfs = dstBm.getDeclaredFields();
                for (int i = 0; i < dfs.length; i++) {
                    Field df = dfs[i];
                    int mod = df.getModifiers();
                    if (!java.lang.reflect.Modifier.isStatic(mod)) {
                        continue;
                    }
                    df.setAccessible(true);
                    Class<?> t = df.getType();
                    try {
                        if (t.isPrimitive()) {
                            Field sf = findField(srcBm, df.getName());
                            if (sf != null) {
                                sf.setAccessible(true);
                                Object base = UnsafeAccess.staticFieldBase(df);
                                long off = base != null ? UnsafeAccess.staticFieldOffset(df) : -1L;
                                if (base != null && off >= 0L) {
                                    if (t == int.class) UnsafeAccess.putInt(base, off, sf.getInt(null));
                                    else if (t == boolean.class) UnsafeAccess.putBoolean(base, off, sf.getBoolean(null));
                                    else if (t == float.class) UnsafeAccess.putFloat(base, off, sf.getFloat(null));
                                    else if (t == long.class) UnsafeAccess.putLong(base, off, sf.getLong(null));
                                    else if (t == double.class) UnsafeAccess.putDouble(base, off, sf.getDouble(null));
                                } else if (!java.lang.reflect.Modifier.isFinal(mod)) {
                                    df.set(null, sf.get(null));
                                }
                            }
                        } else if (df.get(null) == null && !java.lang.reflect.Modifier.isFinal(mod)) {
                            if (t == java.util.ArrayList.class || t == java.util.List.class) {
                                df.set(null, new java.util.ArrayList<Object>());
                            } else if (t == java.util.HashMap.class || t == java.util.Map.class) {
                                df.set(null, new java.util.HashMap<Object, Object>());
                            } else if (t == java.util.HashSet.class || t == java.util.Set.class) {
                                df.set(null, new java.util.HashSet<Object>());
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private void copyClassStaticsSafe(String className, boolean includeFinal,
                                          IdentityHashMap<Object, Object> seen) {
            try {
                // 关键修复：先触发隔离目标类的 <clinit>（initialize=true），再覆盖水合其静态字段！
                // 否则 Unsafe.putObject 在 <clinit> 前写入 CardLibrary.cards / RelicLibrary / PotionHelper 后，
                // 首次调用 CardLibrary.getCard("Parasite") 时 JVM 会跑 <clinit> 把 cards 清空成 new HashMap()，导致蠕动之块 NPE！
                try {
                    Class.forName(className, true, loader);
                } catch (Throwable ignored) {
                }
                Class<?> src = Class.forName(className, false, ParallelEnginePool.class.getClassLoader());
                bridge.copyAllStaticFields(src, includeFinal, seen);
            } catch (Throwable ignored) {
            }
        }
    }

    private static Field findField(Class<?> c, String name) {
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

    static {
        for (int i = 0; i < WORKER_COUNT; i++) {
            SLOTS[i] = new WorkerSlot(i);
        }
    }

    private ParallelEnginePool() {
    }

    public static boolean available() {
        return enabled && disabledReason == null && UnsafeAccess.available();
    }

    public static int workerCount() {
        return WORKER_COUNT;
    }

    public static String disabledReason() {
        return disabledReason;
    }

    public static void setEnabled(boolean on) {
        enabled = on;
        if (on) {
            disabledReason = null;
            consecutiveFailures = 0;
        }
    }

    public static void noteFailure(String why) {
        if (++consecutiveFailures >= 2) {
            disabledReason = why;
            Log.warn("gen3 parallel pool disabled for this session (falling back to single-core Gen-3): " + why);
        }
    }

    public static void noteSuccess() {
        consecutiveFailures = 0;
    }

    /** 一个正在后台并发运行的 Gen-3 多核搜索作业句柄（支持单核流式提前验真与非阻塞硬超时退出）。 */
    public static final class RunningJob {
        public final WorkerExchange.SharedControl control;
        public final List<Future<WorkerExchange.WorkerOutcome>> futures;
        public final long startedAt;
        public final long budgetMs;
        public final int workerCount;
        private final boolean[] polledFlags;
        private final WorkerExchange.WorkerOutcome[] polledOutcomes;

        RunningJob(WorkerExchange.SharedControl control,
                   List<Future<WorkerExchange.WorkerOutcome>> futures,
                   long startedAt, long budgetMs, int workerCount) {
            this.control = control;
            this.futures = futures;
            this.startedAt = startedAt;
            this.budgetMs = budgetMs;
            this.workerCount = workerCount;
            this.polledFlags = new boolean[futures.size()];
            this.polledOutcomes = new WorkerExchange.WorkerOutcome[futures.size()];
        }

        public boolean allDone() {
            for (int i = 0; i < futures.size(); i++) {
                if (!futures.get(i).isDone()) {
                    return false;
                }
            }
            return true;
        }

        public int runningCount() {
            int n = 0;
            for (int i = 0; i < futures.size(); i++) {
                if (!futures.get(i).isDone()) {
                    n++;
                }
            }
            return n;
        }

        public void cancel() {
            control.cancelled.set(true);
        }

        public int totalNodes() {
            return control.totalNodes.get();
        }

        /** 非阻塞轮询单个 Worker：若已完成则立即返回其提案，否则返回 null（绝不阻塞主线程）。 */
        public WorkerExchange.WorkerOutcome pollDone(int index) {
            if (index < 0 || index >= futures.size()) {
                return null;
            }
            if (polledFlags[index]) {
                return polledOutcomes[index];
            }
            Future<WorkerExchange.WorkerOutcome> f = futures.get(index);
            if (!f.isDone()) {
                return null;
            }
            polledFlags[index] = true;
            try {
                polledOutcomes[index] = f.get();
            } catch (Throwable ignored) {
                polledOutcomes[index] = null;
            }
            return polledOutcomes[index];
        }

        /** 仅收集已完成的 Worker 结果（非阻塞，配合硬超时前台退出，绝不因卡死 Worker 挂死主线程）。 */
        public List<WorkerExchange.WorkerOutcome> collectDoneOutcomes() {
            List<WorkerExchange.WorkerOutcome> out = new ArrayList<WorkerExchange.WorkerOutcome>(futures.size());
            for (int i = 0; i < futures.size(); i++) {
                WorkerExchange.WorkerOutcome o = pollDone(i);
                if (o != null) {
                    out.add(o);
                }
            }
            return out;
        }

        public List<WorkerExchange.WorkerOutcome> collectOutcomes() {
            return collectDoneOutcomes();
        }
    }

    /**
     * 在后台多核隔离 ClassLoader 上提交一次并发真引擎搜索（主线程仅 <1ms 导出快照列表）。
     */
    public static RunningJob submit(World liveRoot, long budgetMs, int maxNodes, boolean expensive) {
        return submit(liveRoot, budgetMs, maxNodes, expensive, "");
    }

    public static RunningJob submit(World liveRoot, long budgetMs, int maxNodes, boolean expensive, String boardKey) {
        final List<Object[]> snapshotEntries = liveRoot.exportSnapshotEntries();
        final boolean potionsOffered = Limits.potionsOffered();
        final String[] slotDirectives = captureSlotDirectives();
        final int usablePotions = countUsablePotions(potionsOffered);
        final boolean countGrowth = sts1solver.search.GrowthBook.counting();
        final String escapeMode = sts1solver.search.EscapePolicy.mode().label;
        final int maxLayers = expensive ? 180 : 100;
        final String safeBoardKey = boardKey == null ? "" : boardKey;

        List<WorkerExchange.TaskSpec> tasks = buildTaskSpecs(
                usablePotions, budgetMs, maxNodes, maxLayers, expensive,
                potionsOffered, slotDirectives, countGrowth, escapeMode, safeBoardKey);

        final WorkerExchange.SharedControl ctrl = new WorkerExchange.SharedControl();
        List<Future<WorkerExchange.WorkerOutcome>> futures =
                new ArrayList<Future<WorkerExchange.WorkerOutcome>>(tasks.size());

        int quarantined = 0;
        for (int i = 0; i < tasks.size(); i++) {
            final WorkerSlot slot = SLOTS[i % WORKER_COUNT];
            if (!slot.busy.compareAndSet(false, true)) {
                quarantined++;
                long heldMs = Math.max(0L, System.currentTimeMillis() - slot.busySinceMs);
                Log.warn("gen3 parallel: worker-" + slot.id + " is still quarantined (" + heldMs + "ms); skipping reuse");
                continue;
            }
            slot.busySinceMs = System.currentTimeMillis();
            final WorkerExchange.TaskSpec spec = tasks.get(i);
            futures.add(POOL.submit(new Callable<WorkerExchange.WorkerOutcome>() {
                @Override
                public WorkerExchange.WorkerOutcome call() {
                    try {
                        if (ctrl.cancelled.get() || ctrl.provenWinFound.get()) {
                            return null;
                        }
                        slot.ensureInitialized();
                        slot.hydrateStaticBaseOnce();
                        if (ctrl.cancelled.get() || ctrl.provenWinFound.get()) {
                            return null;
                        }
                        slot.hydrateCombat(snapshotEntries);
                        return (WorkerExchange.WorkerOutcome) slot.runSearchMethod.invoke(null, spec, ctrl);
                    } catch (Throwable t) {
                        Throwable cause = t.getCause() != null ? t.getCause() : t;
                        return new WorkerExchange.WorkerOutcome(
                                spec.workerId, spec.potionLimit, false, false, false, false,
                                9999, 9999, 0, 0, 0L, "worker-exception",
                                cause.getClass().getSimpleName() + ": " + cause.getMessage(), null);
                    } finally {
                        slot.busy.set(false);
                    }
                }
            }));
        }
        if (futures.isEmpty()) {
            throw new IllegalStateException("all " + quarantined + " parallel worker(s) currently quarantined");
        }
        return new RunningJob(ctrl, futures, System.currentTimeMillis(), budgetMs, futures.size());
    }

    private static List<WorkerExchange.TaskSpec> buildTaskSpecs(
            int usablePotions, long budgetMs, int maxNodes, int maxLayers, boolean expensive,
            boolean potionsOffered, String[] slotDirectives, boolean countGrowth, String escapeMode, String boardKey) {
        List<WorkerExchange.TaskSpec> specs = new ArrayList<WorkerExchange.TaskSpec>(WORKER_COUNT);
        int forcedCount = 0;
        if (potionsOffered && slotDirectives != null) {
            for (int i = 0; i < slotDirectives.length; i++) {
                String d = slotDirectives[i];
                if (d != null && d.toUpperCase(java.util.Locale.ROOT).endsWith(":FORCE")) {
                    forcedCount++;
                }
            }
        }
        if (usablePotions > 0 && potionsOffered) {
            // 异构 4 核战略分工 [BAL, TEMPO, AGGRO, TEMPO]（由 30 条跨角色实测规律提炼）：
            // W0 (0药·稳健) / W1 (1药·中速节奏) / W2 (激进抢血斩杀核·专克强攻/奴隶贩子/盾矛) / W3 (全药水超深保底节奏核)
            int[] b0 = expensive ? new int[]{10, 24, 48} : new int[]{10, 28, 64};
            int[] b1 = expensive ? new int[]{12, 28, 56} : new int[]{12, 32, 72};
            int lim0 = Math.min(usablePotions, forcedCount);
            int lim1 = Math.min(usablePotions, Math.max(1, forcedCount));
            specs.add(new WorkerExchange.TaskSpec(0, lim0, b0, maxLayers,
                    budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                    WorkerExchange.TaskSpec.STYLE_BALANCED, boardKey));
            specs.add(new WorkerExchange.TaskSpec(1, lim1, b1, maxLayers,
                    budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                    WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL, boardKey));
            if (WORKER_COUNT >= 3) {
                int lim2 = Math.min(usablePotions, Math.max(usablePotions >= 2 ? 2 : 1, forcedCount));
                int[] b2 = expensive ? new int[]{10, 24, 48} : new int[]{12, 30, 64};
                specs.add(new WorkerExchange.TaskSpec(2, lim2, b2, maxLayers + 40,
                        budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                        WorkerExchange.TaskSpec.STYLE_AGGRO, boardKey));
            }
            if (WORKER_COUNT >= 4) {
                int lim3 = usablePotions;
                int[] b3 = new int[]{8, 16, 36};
                specs.add(new WorkerExchange.TaskSpec(3, lim3, b3, maxLayers + 50,
                        budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                        WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL, boardKey));
            }
        } else {
            // 无可用药水：异构 4 核互补 [BAL, TEMPO, AGGRO, TEMPO]（稳健深搜 / 宽波束中速节奏 / 激进抢血速杀 / 超深节奏生存）
            specs.add(new WorkerExchange.TaskSpec(0, 0,
                    expensive ? new int[]{10, 24, 52} : new int[]{10, 28, 64, 96}, maxLayers,
                    budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                    WorkerExchange.TaskSpec.STYLE_BALANCED, boardKey));
            specs.add(new WorkerExchange.TaskSpec(1, 0,
                    expensive ? new int[]{16, 36, 72} : new int[]{24, 60, 112}, maxLayers,
                    budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                    WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL, boardKey));
            if (WORKER_COUNT >= 3) {
                specs.add(new WorkerExchange.TaskSpec(2, 0,
                        new int[]{10, 22, 44}, maxLayers + 50,
                        budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                        WorkerExchange.TaskSpec.STYLE_AGGRO, boardKey));
            }
            if (WORKER_COUNT >= 4) {
                specs.add(new WorkerExchange.TaskSpec(3, 0,
                        new int[]{8, 16, 32}, maxLayers + 50,
                        budgetMs, maxNodes, potionsOffered, slotDirectives, countGrowth, escapeMode,
                        WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL, boardKey));
            }
        }
        return specs;
    }

    private static String[] captureSlotDirectives() {
        try {
            if (AbstractDungeon.player == null || AbstractDungeon.player.potions == null) {
                return new String[0];
            }
            int n = AbstractDungeon.player.potions.size();
            String[] out = new String[n];
            for (int i = 0; i < n; i++) {
                out[i] = Limits.potionDirective(i);
            }
            return out;
        } catch (Throwable ignored) {
            return new String[0];
        }
    }

    private static int countUsablePotions(boolean potionsOffered) {
        if (!potionsOffered) {
            return 0;
        }
        int c = 0;
        try {
            if (AbstractDungeon.player == null || AbstractDungeon.player.potions == null) {
                return 0;
            }
            for (int i = 0; i < AbstractDungeon.player.potions.size(); i++) {
                AbstractPotion p = AbstractDungeon.player.potions.get(i);
                if (p != null && !(p instanceof PotionSlot)
                        && PotionBook.usable(p) && PotionPolicy.allowsUse(i, p.ID)) {
                    c++;
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }
}
