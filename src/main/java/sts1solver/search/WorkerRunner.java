package sts1solver.search;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import sts1solver.drive.Driver;
import sts1solver.mirror.World;
import sts1solver.parallel.WorkerExchange;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 运行在隔离 {@code IsolatedEngineLoader} 后台线程内部的求解执行器。
 *
 * <p>每个后台 Worker 拥有完全独立的 {@code com.megacrit.cardcrawl.*} 与 {@code sts1solver.*}
 * 静态槽，因此可以直接以 100% CPU 满速运行 {@link Solver.Session}（不受主线程 8ms 帧切片限制），
 * 并通过共享的 {@link WorkerExchange} 契约把进度与最优动作序列安全传回主 ClassLoader。
 */
public final class WorkerRunner {

    private static boolean workerEnvReady;

    private WorkerRunner() {
    }

    /** 初始化隔离 Worker 内部的无头 Graphics 代理、日志静音与安全标志（每 Worker 仅运行一次）。 */
    public static void initHeadlessEnv() {
        if (workerEnvReady) {
            return;
        }
        workerEnvReady = true;
        // 关键：严禁后台隔离 ClassLoader 自行打开或轮转主游戏的 solver.log，并开启无头纹理/骨骼/文本拦截
        sts1solver.util.Log.setSilent(true);
        sts1solver.mirror.SandboxImage.setHeadlessWorker(true);
        sts1solver.mirror.SandboxArt.setHeadlessWorker(true);
        sts1solver.mirror.SandboxText.setHeadlessWorker(true);
        try {
            if (Gdx.graphics == null) {
                final Graphics.DisplayMode dummyMode = new Graphics.DisplayMode(1920, 1080, 60, 32) {
                };
                final Graphics.DisplayMode[] dummyModes = new Graphics.DisplayMode[]{dummyMode};
                Gdx.graphics = (Graphics) Proxy.newProxyInstance(
                        Graphics.class.getClassLoader(),
                        new Class<?>[]{Graphics.class},
                        new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                String n = method.getName();
                                if ("getDeltaTime".equals(n) || "getRawDeltaTime".equals(n)) {
                                    return Float.valueOf(1.0f / 60.0f);
                                }
                                if ("getWidth".equals(n) || "getBackBufferWidth".equals(n)) {
                                    return Integer.valueOf(1920);
                                }
                                if ("getHeight".equals(n) || "getBackBufferHeight".equals(n)) {
                                    return Integer.valueOf(1080);
                                }
                                if ("getFramesPerSecond".equals(n)) {
                                    return Integer.valueOf(60);
                                }
                                if ("getDisplayMode".equals(n)) {
                                    return dummyMode;
                                }
                                if ("getDisplayModes".equals(n)) {
                                    return dummyModes;
                                }
                                Class<?> rt = method.getReturnType();
                                if (rt == boolean.class) return Boolean.FALSE;
                                if (rt == int.class) return Integer.valueOf(0);
                                if (rt == long.class) return Long.valueOf(0L);
                                if (rt == float.class) return Float.valueOf(0.0f);
                                if (rt == double.class) return Double.valueOf(0.0);
                                return null;
                            }
                        });
            }
        } catch (Throwable ignored) {
        }
        installHeadlessStubs();
    }

    /** 安装零 OpenAL/零 Steam 副作用的静态音频与平台桩，确保后台搜索不触发原生音效或成就写入。 */
    public static void installHeadlessStubs() {
        try {
            com.megacrit.cardcrawl.core.Settings.UPLOAD_DATA = false;
            com.megacrit.cardcrawl.core.Settings.SOUND_VOLUME = 0.0f;
            com.megacrit.cardcrawl.core.Settings.MASTER_VOLUME = 0.0f;
            com.megacrit.cardcrawl.core.Settings.MUSIC_VOLUME = 0.0f;
            com.megacrit.cardcrawl.core.Settings.AMBIANCE_ON = false;
            com.megacrit.cardcrawl.core.Settings.isBackgrounded = true;
        } catch (Throwable ignored) {
        }
        try {
            com.megacrit.cardcrawl.core.CardCrawlGame.MUTE_IF_BG = true;
            if (com.megacrit.cardcrawl.core.CardCrawlGame.sound == null) {
                com.megacrit.cardcrawl.audio.SoundMaster sm =
                        (com.megacrit.cardcrawl.audio.SoundMaster) sts1solver.reflect.UnsafeAccess.allocate(
                                com.megacrit.cardcrawl.audio.SoundMaster.class);
                if (sm != null) {
                    java.lang.reflect.Field mapF = sts1solver.reflect.Reflect.find(
                            com.megacrit.cardcrawl.audio.SoundMaster.class, "map");
                    if (mapF != null) mapF.set(sm, new java.util.HashMap<String, Object>());
                    java.lang.reflect.Field fadeF = sts1solver.reflect.Reflect.find(
                            com.megacrit.cardcrawl.audio.SoundMaster.class, "fadeOutList");
                    if (fadeF != null) fadeF.set(sm, new ArrayList<Object>());
                    com.megacrit.cardcrawl.core.CardCrawlGame.sound = sm;
                }
            }
            if (com.megacrit.cardcrawl.core.CardCrawlGame.music == null) {
                com.megacrit.cardcrawl.audio.MusicMaster mm =
                        (com.megacrit.cardcrawl.audio.MusicMaster) sts1solver.reflect.UnsafeAccess.allocate(
                                com.megacrit.cardcrawl.audio.MusicMaster.class);
                if (mm != null) {
                    java.lang.reflect.Field mainF = sts1solver.reflect.Reflect.find(
                            com.megacrit.cardcrawl.audio.MusicMaster.class, "mainTrack");
                    if (mainF != null) mainF.set(mm, new ArrayList<Object>());
                    java.lang.reflect.Field tempF = sts1solver.reflect.Reflect.find(
                            com.megacrit.cardcrawl.audio.MusicMaster.class, "tempTrack");
                    if (tempF != null) tempF.set(mm, new ArrayList<Object>());
                    com.megacrit.cardcrawl.core.CardCrawlGame.music = mm;
                }
            }
            if (com.megacrit.cardcrawl.core.CardCrawlGame.publisherIntegration == null) {
                com.megacrit.cardcrawl.core.CardCrawlGame.publisherIntegration =
                        (com.megacrit.cardcrawl.integrations.PublisherIntegration) Proxy.newProxyInstance(
                                com.megacrit.cardcrawl.integrations.PublisherIntegration.class.getClassLoader(),
                                new Class<?>[]{com.megacrit.cardcrawl.integrations.PublisherIntegration.class},
                                new InvocationHandler() {
                                    @Override
                                    public Object invoke(Object proxy, Method method, Object[] args) {
                                        Class<?> rt = method.getReturnType();
                                        if (rt == boolean.class) return Boolean.FALSE;
                                        if (rt == int.class) return Integer.valueOf(0);
                                        if (rt == long.class) return Long.valueOf(0L);
                                        return null;
                                    }
                                });
            }
            if (com.megacrit.cardcrawl.core.CardCrawlGame.metricData == null) {
                com.megacrit.cardcrawl.core.CardCrawlGame.metricData =
                        new com.megacrit.cardcrawl.metrics.MetricData();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 双保险：在 World.captureLive() 前确保 CardCrawlGame.dungeon 与 fadeColor 绝不为 null。 */
    private static void ensureCombatStaticsSafe() {
        try {
            if (com.megacrit.cardcrawl.core.CardCrawlGame.dungeon == null) {
                Object shell = sts1solver.reflect.UnsafeAccess.allocate(
                        com.megacrit.cardcrawl.dungeons.Exordium.class);
                if (shell instanceof com.megacrit.cardcrawl.dungeons.AbstractDungeon) {
                    com.megacrit.cardcrawl.core.CardCrawlGame.dungeon =
                            (com.megacrit.cardcrawl.dungeons.AbstractDungeon) shell;
                }
            }
            if (com.megacrit.cardcrawl.dungeons.AbstractDungeon.fadeColor == null) {
                com.megacrit.cardcrawl.dungeons.AbstractDungeon.fadeColor =
                        new com.badlogic.gdx.graphics.Color(0.0f, 0.0f, 0.0f, 1.0f);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 供离线多回合续算基准（SpireClimber）使用：在当前隔离 Worker 的真实战斗上依次重放前序动作，
     * 返回 {当前玩家血量, 是否战斗结束(0/1), 是否玩家阵亡(0/1), 成功重放步数}。
     */
    public static int[] replayPrefix(List<WorkerExchange.ActionDTO> prefix) {
        int replayed = 0;
        if (prefix == null || prefix.isEmpty()) {
            int hp = com.megacrit.cardcrawl.dungeons.AbstractDungeon.player == null ? 0
                    : com.megacrit.cardcrawl.dungeons.AbstractDungeon.player.currentHealth;
            return new int[]{hp, 0, hp <= 0 ? 1 : 0, 0};
        }
        sts1solver.drive.Driver.begin();
        try {
            for (int i = 0; i < prefix.size(); i++) {
                if (sts1solver.drive.Driver.combatOver() || sts1solver.drive.Driver.playerDead()
                        || com.megacrit.cardcrawl.dungeons.AbstractDungeon.screen
                        == com.megacrit.cardcrawl.dungeons.AbstractDungeon.CurrentScreen.DEATH) {
                    break;
                }
                WorkerExchange.ActionDTO dto = prefix.get(i);
                Action matched = HybridVerifier.resolveWorkerAction(dto);
                if (matched == null) {
                    break;
                }
                Legal.applyOrRefuse(matched);
                Solver.answerForReplay(matched);
                replayed++;
            }
            boolean dead = sts1solver.drive.Driver.playerDead()
                    || com.megacrit.cardcrawl.dungeons.AbstractDungeon.screen
                    == com.megacrit.cardcrawl.dungeons.AbstractDungeon.CurrentScreen.DEATH;
            boolean over = dead || sts1solver.drive.Driver.combatOver();
            int hp = com.megacrit.cardcrawl.dungeons.AbstractDungeon.player == null ? 0
                    : com.megacrit.cardcrawl.dungeons.AbstractDungeon.player.currentHealth;
            return new int[]{hp, over ? 1 : 0, dead ? 1 : 0, replayed};
        } catch (Throwable ignored) {
            int hp = com.megacrit.cardcrawl.dungeons.AbstractDungeon.player == null ? 0
                    : com.megacrit.cardcrawl.dungeons.AbstractDungeon.player.currentHealth;
            return new int[]{hp, 0, hp <= 0 ? 1 : 0, replayed};
        } finally {
            sts1solver.drive.Driver.end();
        }
    }

    // 同一棋面续搜缓存（每个隔离 Worker ClassLoader 独享一份，切局面立即释放，零内存泄漏）
    private static Solver.Session cachedSession;
    private static String cachedBoardKey = "";
    private static int cachedPotionLimit = -1;
    private static int cachedStyle = -1;

    public static void clearCachedSession() {
        cachedSession = null;
        cachedBoardKey = "";
        cachedPotionLimit = -1;
        cachedStyle = -1;
    }

    /** 在隔离 Worker 内部执行一条完整的真引擎搜索任务，支持同一棋面无缝 {@code resume()} 续搜。 */
    public static WorkerExchange.WorkerOutcome runSearch(WorkerExchange.TaskSpec spec,
                                                         WorkerExchange.SharedControl ctrl) {
        long start = System.currentTimeMillis();
        ctrl.activeWorkers.incrementAndGet();
        int reportedNodes = 0;
        boolean resumed = false;
        try {
            initHeadlessEnv();
            applyPolicies(spec);
            ensureCombatStaticsSafe();
            Solver.clearExpandFailures();

            long budgetMs = Math.max(400L, spec.budgetMs);
            Solver.Session session = null;
            if (spec.boardKey != null && !spec.boardKey.isEmpty()
                    && spec.boardKey.equals(cachedBoardKey)
                    && cachedSession != null && cachedSession.paused()
                    && cachedPotionLimit == spec.potionLimit
                    && cachedStyle == spec.style) {
                if (cachedSession.resume(budgetMs)) {
                    session = cachedSession;
                    reportedNodes = session.nodes();
                    resumed = true;
                }
            }
            if (session == null) {
                clearCachedSession();
                World root = World.captureLive();
                int[] beams = (spec.beams == null || spec.beams.length == 0)
                        ? new int[]{10, 28, 64, 128} : spec.beams;
                int maxLayers = Math.max(24, spec.maxLayers);
                long[] deadlines = Solver.rungDeadlines(beams.length, budgetMs);
                int[] widen = beams.length <= 1 ? null : Arrays.copyOfRange(beams, 1, beams.length);
                session = new Solver.Session(root, beams[0], maxLayers, budgetMs, spec.maxNodes, 0);
                session.planWidening(widen, deadlines, null);
                session.limitPotionUses(spec.potionLimit);
                if (spec.potionLimit < Integer.MAX_VALUE) {
                    session.deferPotionCost(true);
                    session.markTiered();
                }
            }

            boolean done = false;
            while (!done) {
                if (ctrl.cancelled.get() || ctrl.provenWinFound.get()) {
                    session.requestStop();
                }
                done = session.advance(45L);
                int nowNodes = session.nodes();
                if (nowNodes > reportedNodes) {
                    ctrl.totalNodes.addAndGet(nowNodes - reportedNodes);
                    reportedNodes = nowNodes;
                }
                if (!done && session.paused()) {
                    break;
                }
            }

            Solver.Result r = session.result();
            if (r == null) {
                r = session.liveSnapshot();
            }
            World.forceRestore();
            // 若预算截断且仍可续搜，保留本核活跃搜索树与 Deferred 候补栈供同一棋面再次点「计算」时续搜！
            if (session.paused() && spec.boardKey != null && !spec.boardKey.isEmpty()
                    && (r == null || !r.provenOptimal)) {
                cachedSession = session;
                cachedBoardKey = spec.boardKey;
                cachedPotionLimit = spec.potionLimit;
                cachedStyle = spec.style;
            } else {
                clearCachedSession();
            }
            if (r == null) {
                return new WorkerExchange.WorkerOutcome(
                        spec.workerId, spec.potionLimit, false, false, false, false,
                        9999, 9999, 0, reportedNodes, System.currentTimeMillis() - start,
                        resumed ? "empty+resumed" : "empty", null, null);
            }
            if (r.win && r.provenOptimal && !r.forcedUnsatisfied) {
                ctrl.provenWinFound.set(true);
            }
            List<WorkerExchange.ActionDTO> dtos = toDtos(r.plan);
            int netVal = Solver.netOf(r);
            String expandErr = Solver.expandFailures();
            if (expandErr != null && expandErr.isEmpty()) {
                expandErr = null;
            }
            int remMhp = r.win ? 0 : lastStepMonsterHpSum(r);
            String reasonTag = resumed ? (r.reason + "+resumed") : r.reason;
            return new WorkerExchange.WorkerOutcome(
                    spec.workerId, spec.potionLimit, r.win, r.escaped,
                    r.provenOptimal, r.forcedUnsatisfied,
                    r.hpLoss, netVal, r.potionsUsed,
                    Math.max(reportedNodes, r.totalNodes),
                    System.currentTimeMillis() - start,
                    reasonTag, expandErr, dtos, remMhp);
        } catch (Throwable t) {
            try {
                World.forceRestore();
            } catch (Throwable ignored) {
            }
            return new WorkerExchange.WorkerOutcome(
                    spec.workerId, spec.potionLimit, false, false, false, false,
                    9999, 9999, 0, reportedNodes, System.currentTimeMillis() - start,
                    "error", t.getClass().getSimpleName() + ": " + t.getMessage(), null);
        } finally {
            try {
                Driver.verifyReleased("worker-" + spec.workerId);
            } catch (Throwable ignored) {
            }
            try {
                sts1solver.mirror.AnimationMute.clearCache();
            } catch (Throwable ignored) {
            }
            ctrl.activeWorkers.decrementAndGet();
        }
    }

    private static void applyPolicies(WorkerExchange.TaskSpec spec) {
        try {
            Limits.forcePotionsForTest(Boolean.valueOf(spec.potionsOffered));
        } catch (Throwable ignored) {
        }
        try {
            Limits.setWorkerPotionDirectives(spec.slotDirectives);
        } catch (Throwable ignored) {
        }
        try {
            Solver.setSearchStyle(spec.style);
        } catch (Throwable ignored) {
        }
    }

    private static int lastStepMonsterHpSum(Solver.Result r) {
        if (r == null || r.plan == null || r.plan.isEmpty()) {
            return 99999;
        }
        Solver.Step last = r.plan.get(r.plan.size() - 1);
        if (last == null || last.monsterHp == null || last.monsterHp.length == 0) {
            return 99999;
        }
        int sum = 0;
        for (int i = 0; i < last.monsterHp.length; i++) {
            if (last.monsterHp[i] > 0) {
                sum += last.monsterHp[i];
            }
        }
        return (!r.win && sum == 0) ? 99999 : sum;
    }

    private static List<WorkerExchange.ActionDTO> toDtos(List<Solver.Step> steps) {
        List<WorkerExchange.ActionDTO> out = new ArrayList<WorkerExchange.ActionDTO>();
        if (steps == null) {
            return out;
        }
        for (int i = 0; i < steps.size(); i++) {
            Solver.Step st = steps.get(i);
            if (st == null || st.action == null) {
                continue;
            }
            Action a = st.action;
            out.add(new WorkerExchange.ActionDTO(
                    a.kind, a.handIndex, a.targetIndex, a.energyOnUse, a.potionSlot,
                    a.cardId, a.cardUuid, a.cardPrint,
                    a.choice, a.choiceDisplay, a.choiceUuids, a.choicePrints,
                    a.moved, a.movedUuids, a.screenKinds, a.screenOffered));
        }
        return out;
    }
}
