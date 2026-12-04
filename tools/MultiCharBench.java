import com.badlogic.gdx.Application;
import com.badlogic.gdx.Files;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.BitmapFontCache;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import sts1solver.parallel.IsolatedEngineLoader;
import sts1solver.parallel.WorkerExchange;
import sts1solver.reflect.UnsafeAccess;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Layer A: 离线无头多角色真引擎基准测试与参数自动寻优器（Java 8，零窗口、零 OpenGL）。
 *
 * <p>直接在独立 {@link IsolatedEngineLoader} 中运行真实 {@code desktop-1.0.jar} 战斗逻辑与
 * 真实 {@code Solver.Session}，支持同时测试 4 职业（铁甲战士 / 静默猎手 / 故障机器人 / 观者）
 * 的高难精英与 Boss 战局，并支持 {@code --compare}（旧均质保守 4 核 vs 新异构 4 核 A/B 对比）
 * 及 {@code --optimize}（自动搜索最优启发式权重并输出 {@code tools/bench-report.md}）。
 */
public final class MultiCharBench {

    static final class Scenario {
        final String name;
        final String character; // IRONCLAD, THE_SILENT, DEFECT, WATCHER
        final int ascension;
        final int hp;
        final int maxHp;
        final int energyMaster;
        final int maxOrbs;
        final long seed;
        final String[] relics;
        final String[] potions;
        final String[] hand;
        final String[] drawPile;
        final String[] monsterClasses;
        final int[] monsterHps; // <=0 means default
        final boolean bossRoom;
        final boolean eliteRoom;
        final boolean climbMode;
        final int actNum;
        final int floorNum;

        Scenario(String name, String character, int ascension, int hp, int maxHp,
                 int energyMaster, int maxOrbs, long seed,
                 String[] relics, String[] potions, String[] hand, String[] drawPile,
                 String[] monsterClasses, int[] monsterHps, boolean bossRoom) {
            this(name, character, ascension, hp, maxHp, energyMaster, maxOrbs, seed,
                    relics, potions, hand, drawPile, monsterClasses, monsterHps, bossRoom, !bossRoom, false, 1, 8);
        }

        Scenario(String name, String character, int ascension, int hp, int maxHp,
                 int energyMaster, int maxOrbs, long seed,
                 String[] relics, String[] potions, String[] hand, String[] drawPile,
                 String[] monsterClasses, int[] monsterHps, boolean bossRoom, boolean eliteRoom,
                 boolean climbMode, int actNum, int floorNum) {
            this.name = name;
            this.character = character;
            this.ascension = ascension;
            this.hp = hp;
            this.maxHp = maxHp;
            this.energyMaster = energyMaster;
            this.maxOrbs = maxOrbs;
            this.seed = seed;
            this.relics = relics;
            this.potions = potions;
            this.hand = hand;
            this.drawPile = drawPile;
            this.monsterClasses = monsterClasses;
            this.monsterHps = monsterHps;
            this.bossRoom = bossRoom;
            this.eliteRoom = eliteRoom;
            this.climbMode = climbMode;
            this.actNum = actNum;
            this.floorNum = floorNum;
        }
    }

    static final class Profile {
        final String name;
        final boolean heterogeneous;
        final int[] styles; // per worker 0..3
        final int bossRaceOverride; // -1 = use built-in style
        final int energyWOverride;
        final int threat0Override;
        final int enemyStrOverride;
        final int angerStrOverride;

        Profile(String name, boolean heterogeneous, int[] styles,
                int bossRaceOverride, int energyWOverride, int threat0Override,
                int enemyStrOverride, int angerStrOverride) {
            this.name = name;
            this.heterogeneous = heterogeneous;
            this.styles = styles;
            this.bossRaceOverride = bossRaceOverride;
            this.energyWOverride = energyWOverride;
            this.threat0Override = threat0Override;
            this.enemyStrOverride = enemyStrOverride;
            this.angerStrOverride = angerStrOverride;
        }
    }

    static final class FightOutcome {
        final Scenario scenario;
        final boolean win;
        final int hpLoss;
        final int netHp;
        final int potionsUsed;
        final int turns;
        final int totalNodes;
        final long wallMs;
        final int bestWorker;
        final int bestStyle;
        final String err;
        final List<WorkerExchange.ActionDTO> bestActions;

        FightOutcome(Scenario scenario, boolean win, int hpLoss, int netHp, int potionsUsed,
                     int turns, int totalNodes, long wallMs, int bestWorker, int bestStyle, String err) {
            this(scenario, win, hpLoss, netHp, potionsUsed, turns, totalNodes, wallMs, bestWorker, bestStyle, err, null);
        }

        FightOutcome(Scenario scenario, boolean win, int hpLoss, int netHp, int potionsUsed,
                     int turns, int totalNodes, long wallMs, int bestWorker, int bestStyle, String err,
                     List<WorkerExchange.ActionDTO> bestActions) {
            this.scenario = scenario;
            this.win = win;
            this.hpLoss = hpLoss;
            this.netHp = netHp;
            this.potionsUsed = potionsUsed;
            this.turns = turns;
            this.totalNodes = totalNodes;
            this.wallMs = wallMs;
            this.bestWorker = bestWorker;
            this.bestStyle = bestStyle;
            this.err = err;
            this.bestActions = bestActions;
        }
    }

    private static List<Scenario> buildDefaultSuite() {
        List<Scenario> list = new ArrayList<Scenario>();

        // 1. Silent A14 vs Gremlin Nob (reproduces user's 13:20:23 fight with Regen + Power Potion!)
        list.add(new Scenario(
                "Silent-A14-GremlinNob", "THE_SILENT", 14, 66, 66, 3, 0, 14001L,
                new String[]{"Ring of the Snake"},
                new String[]{"Regen Potion", "PowerPotion"},
                new String[]{"Backstab", "Strike_G", "Strike_G", "Defend_G", "Defend_G", "Neutralize", "Blade Dance"},
                new String[]{"Survivor", "Prepared", "Well Laid Plans", "Strike_G", "Strike_G", "Strike_G", "Defend_G", "Defend_G", "Defend_G"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.GremlinNob"},
                new int[]{106}, false));

        // 2. Silent A20 vs 3 Sentries (Act 1 Elite multi-target focus fire)
        list.add(new Scenario(
                "Silent-A20-Sentries", "THE_SILENT", 20, 62, 66, 3, 0, 20002L,
                new String[]{"Ring of the Snake"},
                new String[]{"Fire Potion"},
                new String[]{"Neutralize", "Blade Dance+", "Strike_G", "Defend_G", "Survivor", "Dash", "Footwork"},
                new String[]{"Strike_G", "Strike_G", "Strike_G", "Strike_G", "Defend_G", "Defend_G", "Defend_G", "Defend_G", "Deadly Poison"},
                new String[]{
                        "com.megacrit.cardcrawl.monsters.exordium.Sentry",
                        "com.megacrit.cardcrawl.monsters.exordium.Sentry",
                        "com.megacrit.cardcrawl.monsters.exordium.Sentry"
                },
                new int[]{42, 44, 42}, false));

        // 3. Ironclad A20 vs The Guardian (reproduces 13:31:54 Sharp Hide anti-turtle boss!)
        list.add(new Scenario(
                "Ironclad-A20-Guardian", "IRONCLAD", 20, 68, 68, 3, 0, 20003L,
                new String[]{"Burning Blood"},
                new String[]{"Strength Potion"},
                new String[]{"Bash", "Strike_R+", "Strike_R", "Shrug It Off", "Defend_R+"},
                new String[]{"Offering+", "Shockwave", "Pommel Strike", "Second Wind", "Evolve+", "Inflame+",
                        "Strike_R+", "Strike_R", "Defend_R+", "Defend_R", "Defend_R", "Twin Strike"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.TheGuardian"},
                new int[]{250}, true));

        // 4. Ironclad A20 vs Book of Stabbing (Act 2 scaling Elite!)
        list.add(new Scenario(
                "Ironclad-A20-BookOfStabbing", "IRONCLAD", 20, 58, 75, 4, 0, 20004L,
                new String[]{"Burning Blood", "Coffee Dripper"},
                new String[]{"Dexterity Potion"},
                new String[]{"Bash+", "Flame Barrier", "Inflame+", "Pommel Strike+", "Shrug It Off"},
                new String[]{"Heavy Blade+", "Disarm+", "Impervious", "Body Slam+", "Shockwave", "Feel No Pain+",
                        "Strike_R+", "Strike_R", "Defend_R+", "Defend_R", "Defend_R"},
                new String[]{"com.megacrit.cardcrawl.monsters.city.BookOfStabbing"},
                new int[]{168}, false));

        // 5. Defect A15 vs Jaw Worm / Hexaghost (Core Surge+ + Biased Cognition+ + Hyperbeam+ Focus test!)
        list.add(new Scenario(
                "Defect-A15-Hexaghost", "DEFECT", 15, 70, 75, 3, 3, 15005L,
                new String[]{"Cracked Core"},
                new String[]{"FocusPotion"},
                new String[]{"Biased Cognition+", "Core Surge+", "Hyperbeam+", "Glacier+", "Zap+"},
                new String[]{"Defragment+", "Ball Lightning+", "Coolheaded+", "Loop+", "Dualcast",
                        "Strike_B", "Strike_B", "Defend_B", "Defend_B", "Defend_B", "Self Repair"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.Hexaghost"},
                new int[]{264}, true));

        // 6. Watcher A12 vs Lagavulin (Wrath/Calm stance burst!)
        list.add(new Scenario(
                "Watcher-A12-Lagavulin", "WATCHER", 12, 68, 72, 3, 0, 12006L,
                new String[]{"PureWater"},
                new String[]{"AttackPotion"},
                new String[]{"Eruption+", "Vigilance", "Strike_P", "Strike_P", "Defend_P"},
                new String[]{"InnerPeace", "Tantrum", "FearNoEvil", "EmptyFist", "TalkToTheHand",
                        "Strike_P", "Strike_P", "Defend_P", "Defend_P", "Defend_P"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.Lagavulin"},
                new int[]{114}, false));

        // 7. Watcher A20 vs Gremlin Nob (Wrath stance race vs Anger +3!)
        list.add(new Scenario(
                "Watcher-A20-GremlinNob", "WATCHER", 20, 64, 72, 3, 0, 20007L,
                new String[]{"PureWater"},
                new String[]{"Fire Potion"},
                new String[]{"Eruption+", "Tantrum", "Strike_P", "Strike_P", "Vigilance"},
                new String[]{"EmptyFist+", "Wallop", "BowlingBash", "CrushJoints", "Defend_P", "Defend_P", "Defend_P", "Strike_P"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.GremlinNob"},
                new int[]{110}, false));

        // 8. Defect A20 vs Lagavulin (Focus scaling vs Siphon Soul!)
        list.add(new Scenario(
                "Defect-A20-Lagavulin", "DEFECT", 20, 65, 71, 3, 3, 20008L,
                new String[]{"Cracked Core"},
                new String[]{"PowerPotion"},
                new String[]{"Zap+", "Ball Lightning+", "Cold Snap", "Defend_B", "Dualcast"},
                new String[]{"Defragment+", "Glacier", "Biased Cognition", "Core Surge", "Compile Driver",
                        "Strike_B", "Strike_B", "Strike_B", "Defend_B", "Defend_B"},
                new String[]{"com.megacrit.cardcrawl.monsters.exordium.Lagavulin"},
                new int[]{114}, false));

        return list;
    }

    /** 用 Javassist 预注册无 OpenGL / 无音效 / 无写盘的补丁字节码，使孤立 Worker 无需 ModTheSpire 即可纯 CPU 实跑真引擎！ */
    private static void installHeadlessPatches() throws Exception {
        ClassPool cp = ClassPool.getDefault();
        // 1. ImageMaster.loadImage -> 用 setBody 完整替换（避免 insertBefore 无条件 return 留残余异常表）
        CtClass imCt = cp.get("com.megacrit.cardcrawl.helpers.ImageMaster");
        for (CtMethod m : imCt.getDeclaredMethods()) {
            if ("loadImage".equals(m.getName())) {
                m.setBody("{ return com.megacrit.cardcrawl.helpers.ImageMaster.WHITE_SQUARE_IMG; }");
            }
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.helpers.ImageMaster", imCt.toBytecode());

        // 2. AbstractCreature.loadAnimation -> 走 SandboxArt 无头安全骨骼（零 OpenGL、支持缺省动画名）
        CtClass acCt = cp.get("com.megacrit.cardcrawl.core.AbstractCreature");
        CtMethod loadAnim = acCt.getDeclaredMethod("loadAnimation", new CtClass[]{
                cp.get("java.lang.String"), cp.get("java.lang.String"), CtClass.floatType
        });
        loadAnim.setBody("{ try { "
                + "java.lang.reflect.Method m = sts1solver.mirror.SandboxArt.class.getDeclaredMethod("
                + "\"installHeadlessAnimation\", new Class[]{com.megacrit.cardcrawl.core.AbstractCreature.class, String.class, float.class}); "
                + "m.setAccessible(true); m.invoke(null, new Object[]{this, $2, Float.valueOf($3)}); "
                + "} catch (Throwable t) {} }");
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.core.AbstractCreature", acCt.toBytecode());

        // 3. AbstractCard.initializeTitle / initializeDescription / initializeDescriptionCN -> 空操作（零字体渲染）
        CtClass cardCt = cp.get("com.megacrit.cardcrawl.cards.AbstractCard");
        for (String mn : new String[]{"initializeTitle", "initializeDescription", "initializeDescriptionCN", "loadCardImage"}) {
            try {
                CtMethod cm = cardCt.getDeclaredMethod(mn);
                cm.setBody("{ return; }");
            } catch (Throwable ignored) {
            }
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.cards.AbstractCard", cardCt.toBytecode());

        // 4. Prefs.flush / AsyncSaver.save -> 严禁写盘污染玩家存档
        CtClass prefsCt = cp.get("com.megacrit.cardcrawl.helpers.Prefs");
        prefsCt.getDeclaredMethod("flush").setBody("{ return; }");
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.helpers.Prefs", prefsCt.toBytecode());

        CtClass saverCt = cp.get("com.megacrit.cardcrawl.helpers.AsyncSaver");
        saverCt.getDeclaredMethod("save").setBody("{ return; }");
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.helpers.AsyncSaver", saverCt.toBytecode());

        // 5. FontHelper 文本测量方法 -> 直接返回常量
        CtClass fhCt = cp.get("com.megacrit.cardcrawl.helpers.FontHelper");
        for (CtMethod m : fhCt.getDeclaredMethods()) {
            String n = m.getName();
            if ("getSmartWidth".equals(n) || "getWidth".equals(n)) {
                m.setBody("{ return 100.0f; }");
            } else if ("getSmartHeight".equals(n) || "getHeight".equals(n)) {
                m.setBody("{ return 24.0f; }");
            }
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.helpers.FontHelper", fhCt.toBytecode());

        // 6. Spine AnimationState 已由第 2 步 SandboxArt 无头安全子类兜底，无需重复冻结编辑 AbstractCreature。

        // 7. Watcher.loadEyeAnimation -> 空安全（防止观者构造器直接 new TextureAtlas）
        CtClass wCt = cp.get("com.megacrit.cardcrawl.characters.Watcher");
        try {
            CtMethod eyeM = wCt.getDeclaredMethod("loadEyeAnimation");
            eyeM.setBody("{ "
                    + "com.esotericsoftware.spine.SkeletonData sd = new com.esotericsoftware.spine.SkeletonData(); "
                    + "this.eyeSkeleton = new com.esotericsoftware.spine.Skeleton(sd); "
                    + "this.eyeStateData = new com.esotericsoftware.spine.AnimationStateData(sd); "
                    + "this.eyeState = this.state; "
                    + "this.eyeBone = null; "
                    + "}");
            CtMethod stanceM = wCt.getDeclaredMethod("onStanceChange");
            stanceM.setBody("{ return; }");
            IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.characters.Watcher", wCt.toBytecode());
        } catch (Throwable ignored) {
        }

        // 8. SoundMaster / MusicMaster 静音防 OpenAL
        CtClass smCt = cp.get("com.megacrit.cardcrawl.audio.SoundMaster");
        for (CtMethod m : smCt.getDeclaredMethods()) {
            if ("play".equals(m.getName()) || "playV".equals(m.getName()) || "playA".equals(m.getName())
                    || "playAndLoop".equals(m.getName()) || "playAV".equals(m.getName())) {
                m.setBody("{ return 0L; }");
            } else if ("stop".equals(m.getName()) || "fadeOut".equals(m.getName()) || "update".equals(m.getName())) {
                m.setBody("{ return; }");
            }
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.audio.SoundMaster", smCt.toBytecode());

        // 9. AbstractPlayer.render + TopPanel UI 杂项保护（绝不屏蔽 destroyPotion 等真实逻辑！）
        CtClass apCt = cp.get("com.megacrit.cardcrawl.characters.AbstractPlayer");
        try {
            CtMethod prepM = apCt.getDeclaredMethod("render");
            prepM.setBody("{ return; }");
        } catch (Throwable ignored) {
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.characters.AbstractPlayer", apCt.toBytecode());

        CtClass tpCt = cp.get("com.megacrit.cardcrawl.ui.panels.TopPanel");
        for (String mn : new String[]{"unhoverHitboxes", "flashRed", "panelHealEffect", "update", "render"}) {
            try {
                for (CtMethod m : tpCt.getDeclaredMethods()) {
                    if (mn.equals(m.getName()) && m.getReturnType() == CtClass.voidType) {
                        m.setBody("{ return; }");
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.ui.panels.TopPanel", tpCt.toBytecode());

        // 10. DeathScreen & AbstractMonster Boss 胜利音效/成就 UI 保护（绝不影响战斗判定！）
        try {
            CtClass dsCt = cp.get("com.megacrit.cardcrawl.screens.DeathScreen");
            for (javassist.CtConstructor ctor : dsCt.getDeclaredConstructors()) {
                ctor.setBody("{ super(); }");
            }
            IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.screens.DeathScreen", dsCt.toBytecode());
        } catch (Throwable ignored) {
        }
        try {
            CtClass amCt = cp.get("com.megacrit.cardcrawl.monsters.AbstractMonster");
            for (String mn : new String[]{"playBossStinger", "onBossVictoryLogic", "onFinalBossVictoryLogic"}) {
                try {
                    amCt.getDeclaredMethod(mn).setBody("{ return; }");
                } catch (Throwable ignored) {
                }
            }
            IsolatedEngineLoader.registerPatchedBytes("com.megacrit.cardcrawl.monsters.AbstractMonster", amCt.toBytecode());
        } catch (Throwable ignored) {
        }
    }

    private static Object newDummyPrefs(Class<?> cPrefs) throws Throwable {
        Object p = UnsafeAccess.allocate(cPrefs);
        cPrefs.getField("data").set(p, new HashMap<String, String>());
        return p;
    }

    private static byte[] readResource(String path) throws Exception {
        InputStream in = MultiCharBench.class.getClassLoader().getResourceAsStream(path);
        if (in == null) throw new IllegalStateException("Missing resource: " + path);
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
        in.close();
        return out.toByteArray();
    }

    /** 返回一个直接从 desktop-1.0.jar 读取内部资源的无头 Files 代理（使 LocalizedStrings 与 Spine JSON 100% 真实加载）。 */
    private static Files makeClasspathFiles() {
        final ClassLoader rootCl = MultiCharBench.class.getClassLoader();
        return (Files) Proxy.newProxyInstance(
                Files.class.getClassLoader(),
                new Class<?>[]{Files.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if (method.getReturnType() == FileHandle.class && args != null && args.length >= 1) {
                            final String path = String.valueOf(args[0]).replace('\\', '/');
                            return new FileHandle(path) {
                                @Override
                                public boolean exists() {
                                    return rootCl.getResource(path) != null;
                                }
                                @Override
                                public InputStream read() {
                                    InputStream s = rootCl.getResourceAsStream(path);
                                    if (s == null) throw new com.badlogic.gdx.utils.GdxRuntimeException("Missing: " + path);
                                    return s;
                                }
                                @Override
                                public String readString(String charset) {
                                    try {
                                        InputStream in = read();
                                        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
                                        byte[] b = new byte[4096];
                                        int n;
                                        while ((n = in.read(b)) >= 0) out.write(b, 0, n);
                                        in.close();
                                        return new String(out.toByteArray(), charset == null ? "UTF-8" : charset);
                                    } catch (Exception e) {
                                        throw new RuntimeException(e);
                                    }
                                }
                                @Override
                                public String readString() {
                                    return readString("UTF-8");
                                }
                            };
                        }
                        return null;
                    }
                });
    }

    private static Application makeDummyApp() {
        return (Application) Proxy.newProxyInstance(
                Application.class.getClassLoader(),
                new Class<?>[]{Application.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        Class<?> rt = method.getReturnType();
                        if (rt == int.class) return Integer.valueOf(0);
                        if (rt == boolean.class) return Boolean.FALSE;
                        if (rt == Application.ApplicationType.class) return Application.ApplicationType.Desktop;
                        return null;
                    }
                });
    }

    /** 常驻可复用隔离 Worker 环境（彻底杜绝数百个 IsolatedEngineLoader 反复建/卸导致的 Metaspace 与 Full GC 崩速！）。 */
    private static final class WorkerEnv {
        final IsolatedEngineLoader cl;
        final Class<?> runnerCls;
        final Class<?> cSettings;
        final Class<?> cCCG;
        final Class<?> cCard;
        final Class<?> cCL;
        final Class<?> cDungeon;
        final Class<?> cPlayerClass;
        final Class<?> cPH;

        WorkerEnv(IsolatedEngineLoader cl, Class<?> runnerCls, Class<?> cSettings, Class<?> cCCG,
                  Class<?> cCard, Class<?> cCL, Class<?> cDungeon, Class<?> cPlayerClass, Class<?> cPH) {
            this.cl = cl;
            this.runnerCls = runnerCls;
            this.cSettings = cSettings;
            this.cCCG = cCCG;
            this.cCard = cCard;
            this.cCL = cCL;
            this.cDungeon = cDungeon;
            this.cPlayerClass = cPlayerClass;
            this.cPH = cPH;
        }
    }

    private static final ConcurrentLinkedQueue<WorkerEnv> ENV_POOL = new ConcurrentLinkedQueue<WorkerEnv>();
    private static final AtomicInteger ENV_SEQ = new AtomicInteger(0);

    @SuppressWarnings("unchecked")
    private static WorkerEnv borrowWorkerEnv() throws Throwable {
        WorkerEnv env = ENV_POOL.poll();
        if (env != null) return env;
        int seq = ENV_SEQ.getAndIncrement();
        IsolatedEngineLoader cl = new IsolatedEngineLoader(MultiCharBench.class.getClassLoader(), seq);
        Class<?> runnerCls = cl.loadClass("sts1solver.search.WorkerRunner");
        runnerCls.getMethod("initHeadlessEnv").invoke(null);

        Class<?> cGdx = cl.loadClass("com.badlogic.gdx.Gdx");
        cGdx.getField("files").set(null, makeClasspathFiles());
        cGdx.getField("app").set(null, makeDummyApp());

        Class<?> cSettings = Class.forName("com.megacrit.cardcrawl.core.Settings", true, cl);
        cSettings.getField("scale").setFloat(null, 1.0f);
        cSettings.getField("xScale").setFloat(null, 1.0f);
        cSettings.getField("yScale").setFloat(null, 1.0f);
        cSettings.getField("WIDTH").setInt(null, 1920);
        cSettings.getField("HEIGHT").setInt(null, 1080);
        cSettings.getField("BIG_TEXT_MODE").setBoolean(null, false);
        Class<?> langEnum = cl.loadClass("com.megacrit.cardcrawl.core.Settings$GameLanguage");
        cSettings.getField("language").set(null, Enum.valueOf((Class) langEnum, "ENG"));
        cSettings.getField("usesOrdinal").setBoolean(null, true);

        Class<?> cPrefs = Class.forName("com.megacrit.cardcrawl.helpers.Prefs", true, cl);
        cSettings.getField("gamePref").set(null, newDummyPrefs(cPrefs));
        cSettings.getField("soundPref").set(null, newDummyPrefs(cPrefs));
        cSettings.getField("dailyPref").set(null, newDummyPrefs(cPrefs));

        Class<?> cIM = Class.forName("com.megacrit.cardcrawl.helpers.ImageMaster", true, cl);
        Texture dummyTex = (Texture) UnsafeAccess.allocate(Texture.class);
        Field tdF = Texture.class.getDeclaredField("data");
        tdF.setAccessible(true);
        tdF.set(dummyTex, Proxy.newProxyInstance(
                TextureData.class.getClassLoader(), new Class<?>[]{TextureData.class},
                new InvocationHandler() {
                    @Override public Object invoke(Object p, Method m, Object[] a) {
                        if (m.getReturnType() == int.class) return Integer.valueOf(64);
                        if (m.getReturnType() == boolean.class) return Boolean.FALSE;
                        return null;
                    }
                }));
        final TextureAtlas.AtlasRegion dummyRegion = (TextureAtlas.AtlasRegion) UnsafeAccess.allocate(TextureAtlas.AtlasRegion.class);
        dummyRegion.packedWidth = 64;
        dummyRegion.packedHeight = 64;
        dummyRegion.originalWidth = 64;
        dummyRegion.originalHeight = 64;
        TextureAtlas emptyAtlas = new TextureAtlas() {
            @Override public AtlasRegion findRegion(String name) { return dummyRegion; }
            @Override public AtlasRegion findRegion(String name, int index) { return dummyRegion; }
        };
        for (Field f : cIM.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                if (f.getType() == Texture.class) f.set(null, dummyTex);
                else if (f.getType() == TextureAtlas.AtlasRegion.class) f.set(null, dummyRegion);
                else if (f.getType() == TextureAtlas.class) f.set(null, emptyAtlas);
            }
        }
        Class<?> cFH = Class.forName("com.megacrit.cardcrawl.helpers.FontHelper", true, cl);
        BitmapFont dummyFont = (BitmapFont) UnsafeAccess.allocate(BitmapFont.class);
        Field fdF = BitmapFont.class.getDeclaredField("data"); fdF.setAccessible(true);
        fdF.set(dummyFont, new BitmapFont.BitmapFontData());
        Field fcF = BitmapFont.class.getDeclaredField("cache"); fcF.setAccessible(true);
        BitmapFontCache dummyCache = (BitmapFontCache) UnsafeAccess.allocate(BitmapFontCache.class);
        Field fccF = BitmapFontCache.class.getDeclaredField("color"); fccF.setAccessible(true);
        fccF.set(dummyCache, new Color(1f, 1f, 1f, 1f));
        fcF.set(dummyFont, dummyCache);
        for (Field f : cFH.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == BitmapFont.class) {
                f.setAccessible(true);
                f.set(null, dummyFont);
            }
        }

        com.megacrit.cardcrawl.localization.LocalizedStrings lp = sharedLanguagePack();
        Class<?> cCCG = Class.forName("com.megacrit.cardcrawl.core.CardCrawlGame", true, cl);
        cCCG.getField("languagePack").set(null, lp);
        cCCG.getField("playerPref").set(null, newDummyPrefs(cPrefs));
        cCCG.getField("saveSlotPref").set(null, newDummyPrefs(cPrefs));
        runnerCls.getMethod("installHeadlessStubs").invoke(null);

        Class<?> cUT = Class.forName("com.megacrit.cardcrawl.unlock.UnlockTracker", true, cl);
        for (String pf : new String[]{"achievementPref", "unlockPref", "seenPref", "betaCardPref", "bossSeenPref", "relicSeenPref"}) {
            cUT.getField(pf).set(null, newDummyPrefs(cPrefs));
        }
        Class<?> cTT = Class.forName("com.megacrit.cardcrawl.helpers.TipTracker", true, cl);
        Map<String, Boolean> tips = (Map<String, Boolean>) cTT.getField("tips").get(null);
        for (String k : new String[]{"INTENT_TIP", "BLOCK_TIP", "ENERGY_USE_TIP", "SHUFFLE_TIP", "POWER_TIP", "RELIC_TIP", "COMBAT_TIP", "POTION_TIP"}) {
            tips.put(k, Boolean.TRUE);
        }

        Class<?> cCard = Class.forName("com.megacrit.cardcrawl.cards.AbstractCard", true, cl);
        Class<?> cPower = Class.forName("com.megacrit.cardcrawl.powers.AbstractPower", true, cl);
        for (Field f : cCard.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                if (f.getType() == TextureAtlas.class) f.set(null, emptyAtlas);
                else if (f.getType() == TextureAtlas.AtlasRegion.class) f.set(null, dummyRegion);
            }
        }
        for (Field f : cPower.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                if (f.getType() == TextureAtlas.class) f.set(null, emptyAtlas);
                else if (f.getType() == TextureAtlas.AtlasRegion.class) f.set(null, dummyRegion);
            }
        }

        Class<?> cCL = Class.forName("com.megacrit.cardcrawl.helpers.CardLibrary", true, cl);
        synchronized (MultiCharBench.class) {
            cCL.getMethod("initialize").invoke(null);
            Class<?> cRL = Class.forName("com.megacrit.cardcrawl.helpers.RelicLibrary", true, cl);
            cRL.getMethod("initialize").invoke(null);
            Class.forName("com.megacrit.cardcrawl.dungeons.AbstractDungeon", true, cl);
        }
        Class<?> cDungeon = cl.loadClass("com.megacrit.cardcrawl.dungeons.AbstractDungeon");
        Class<?> cPlayerClass = cl.loadClass("com.megacrit.cardcrawl.characters.AbstractPlayer$PlayerClass");
        Class<?> cPH = Class.forName("com.megacrit.cardcrawl.helpers.PotionHelper", true, cl);
        return new WorkerEnv(cl, runnerCls, cSettings, cCCG, cCard, cCL, cDungeon, cPlayerClass, cPH);
    }

    /** 在可复用隔离 ClassLoader 内用真实 desktop-1.0.jar 类搭建一个完整可战场景，并跑一条指定风格的真引擎搜索！ */
    @SuppressWarnings("unchecked")
    private static WorkerExchange.WorkerOutcome runWorkerOnScenario(
            final Scenario sc, final Profile profile, final int workerId,
            final int potionLimit, final int[] beams, final int maxLayers,
            final long budgetMs, final int style, final WorkerExchange.SharedControl ctrl,
            final List<WorkerExchange.ActionDTO> prefixActions) {
        long t0 = System.currentTimeMillis();
        WorkerEnv env = null;
        try {
            env = borrowWorkerEnv();
            IsolatedEngineLoader cl = env.cl;
            Class<?> runnerCls = env.runnerCls;
            Class<?> cSettings = env.cSettings;
            Class<?> cCCG = env.cCCG;
            Class<?> cCard = env.cCard;
            Class<?> cCL = env.cCL;
            Class<?> cDungeon = env.cDungeon;
            Class<?> cPlayerClass = env.cPlayerClass;
            Class<?> cPH = env.cPH;

            cSettings.getField("seed").set(null, Long.valueOf(sc.seed));
            Object pClassEnum = Enum.valueOf((Class) cPlayerClass, sc.character);
            cPH.getMethod("initialize", cPlayerClass).invoke(null, pClassEnum);

            // 4. 设置 Dungeon 上下文 + 13 条确定性 RNG + 牌池
            cDungeon.getField("ascensionLevel").setInt(null, sc.ascension);
            cDungeon.getField("isAscensionMode").setBoolean(null, sc.ascension > 0);
            cDungeon.getField("actNum").setInt(null, sc.actNum);
            cDungeon.getField("floorNum").setInt(null, sc.floorNum);
            cDungeon.getField("id").set(null, sc.actNum == 1 ? "Exordium" : (sc.actNum == 2 ? "TheCity" : (sc.actNum == 3 ? "TheBeyond" : "TheEnding")));
            cDungeon.getField("bossList").set(null, new ArrayList<String>());
            cDungeon.getField("fadeColor").set(null, new Color(0f, 0f, 0f, 1f));
            cDungeon.getField("sourceFadeColor").set(null, new Color(0f, 0f, 0f, 1f));
            cDungeon.getField("topGradientColor").set(null, new Color(0f, 0f, 0f, 1f));
            cDungeon.getField("botGradientColor").set(null, new Color(0f, 0f, 0f, 1f));
            cDungeon.getField("effectList").set(null, new ArrayList<Object>());
            cDungeon.getField("effectsQueue").set(null, new ArrayList<Object>());
            cDungeon.getField("topLevelEffects").set(null, new ArrayList<Object>());
            cDungeon.getField("topLevelEffectsQueue").set(null, new ArrayList<Object>());
            cDungeon.getField("isScreenUp").setBoolean(null, false);
            Class<?> cCurrScreen = cl.loadClass("com.megacrit.cardcrawl.dungeons.AbstractDungeon$CurrentScreen");
            cDungeon.getField("screen").set(null, Enum.valueOf((Class) cCurrScreen, "NONE"));

            Class<?> cRng = cl.loadClass("com.megacrit.cardcrawl.random.Random");
            Constructor<?> rngCtor = cRng.getConstructor(Long.class);
            String[] rngFields = {
                    "monsterRng", "mapRng", "eventRng", "merchantRng", "cardRng",
                    "treasureRng", "relicRng", "potionRng", "monsterHpRng", "aiRng",
                    "shuffleRng", "cardRandomRng", "miscRng"
            };
            for (int i = 0; i < rngFields.length; i++) {
                cDungeon.getField(rngFields[i]).set(null, rngCtor.newInstance(Long.valueOf(sc.seed + i * 31L)));
            }

            // 填充牌池（供 PowerPotion / AttackPotion / Discovery / CreativeAI 真实抽牌！）
            populateCardPools(cl, cCL, cDungeon, sc.character);

            // 构造 ActionManager + Dungeon 壳 + OverlayMenu + Screens
            Class<?> cGAM = Class.forName("com.megacrit.cardcrawl.actions.GameActionManager", true, cl);
            Object gam = cGAM.newInstance();
            cDungeon.getField("actionManager").set(null, gam);
            cGAM.getField("turn").setInt(null, 1);
            cGAM.getField("totalDiscardedThisTurn").setInt(null, 0);
            cGAM.getField("damageReceivedThisTurn").setInt(null, 0);
            cGAM.getField("damageReceivedThisCombat").setInt(null, 0);

            Object dShell = UnsafeAccess.allocate(cl.loadClass("com.megacrit.cardcrawl.dungeons.Exordium"));
            cCCG.getField("dungeon").set(null, dShell);
            Object sceneShell = UnsafeAccess.allocate(cl.loadClass("com.megacrit.cardcrawl.scenes.TheBottomScene"));
            cDungeon.getField("scene").set(null, sceneShell);

            // 5. 构造真实角色实例（Ironclad / TheSilent / Defect / Watcher）
            Object player = buildPlayer(cl, sc, cCL, cPH, cDungeon);
            cDungeon.getField("player").set(null, player);

            // OverlayMenu + Select Screens（真实构造 OverlayMenu(player)，保证 bottomBgPanel/player/EndTurnButton/CancelButton 零 NPE！）
            Class<?> cOM = cl.loadClass("com.megacrit.cardcrawl.core.OverlayMenu");
            Class<?> cAbsPlayer = cl.loadClass("com.megacrit.cardcrawl.characters.AbstractPlayer");
            Object om = cOM.getConstructor(cAbsPlayer).newInstance(player);
            Class<?> cEP = cl.loadClass("com.megacrit.cardcrawl.ui.panels.EnergyPanel");
            cDungeon.getField("overlayMenu").set(null, om);
            cDungeon.getField("topPanel").set(null, UnsafeAccess.allocate(cl.loadClass("com.megacrit.cardcrawl.ui.panels.TopPanel")));
            cEP.getField("totalCount").setInt(null, sc.energyMaster);

            cDungeon.getField("handCardSelectScreen").set(null, cl.loadClass("com.megacrit.cardcrawl.screens.select.HandCardSelectScreen").newInstance());
            cDungeon.getField("gridSelectScreen").set(null, cl.loadClass("com.megacrit.cardcrawl.screens.select.GridCardSelectScreen").newInstance());
            cDungeon.getField("cardRewardScreen").set(null, cl.loadClass("com.megacrit.cardcrawl.screens.CardRewardScreen").newInstance());

            // 6. 构造真实房间与真实怪物组（MonsterGroup + init + rollMove + usePreBattleAction）
            Class<?> cNode = cl.loadClass("com.megacrit.cardcrawl.map.MapRoomNode");
            Object node = UnsafeAccess.allocate(cNode);
            Class<?> cRoom = cl.loadClass(sc.bossRoom
                    ? "com.megacrit.cardcrawl.rooms.MonsterRoomBoss"
                    : (sc.eliteRoom
                    ? "com.megacrit.cardcrawl.rooms.MonsterRoomElite"
                    : "com.megacrit.cardcrawl.rooms.MonsterRoom"));
            Object room = UnsafeAccess.allocate(cRoom);
            Class<?> cRoomPhase = cl.loadClass("com.megacrit.cardcrawl.rooms.AbstractRoom$RoomPhase");
            cRoom.getField("phase").set(room, Enum.valueOf((Class) cRoomPhase, "COMBAT"));
            cRoom.getField("isBattleOver").setBoolean(room, false);
            cRoom.getField("rewards").set(room, new ArrayList<Object>());
            cRoom.getField("souls").set(room, cl.loadClass("com.megacrit.cardcrawl.cards.SoulGroup").newInstance());
            cNode.getField("room").set(node, room);
            cDungeon.getField("currMapNode").set(null, node);

            Class<?> cMG = cl.loadClass("com.megacrit.cardcrawl.monsters.MonsterGroup");
            Class<?> cMon = cl.loadClass("com.megacrit.cardcrawl.monsters.AbstractMonster");
            Object monArr = java.lang.reflect.Array.newInstance(cMon, sc.monsterClasses.length);
            for (int i = 0; i < sc.monsterClasses.length; i++) {
                float mx = -180f + i * 220f;
                Object m = constructMonster(cl, sc.monsterClasses[i], mx, 0f);
                if (sc.monsterHps != null && i < sc.monsterHps.length && sc.monsterHps[i] > 0) {
                    cMon.getField("currentHealth").setInt(m, sc.monsterHps[i]);
                    cMon.getField("maxHealth").setInt(m, sc.monsterHps[i]);
                }
                java.lang.reflect.Array.set(monArr, i, m);
            }
            Object mg = cMG.getConstructor(monArr.getClass()).newInstance(monArr);
            cRoom.getField("monsters").set(room, mg);
            cDungeon.getField("lastCombatMetricKey").set(null, sc.name);

            // 触发开战初始化（怪物 rollMove / preBattleAction，例如 GremlinNob 的 Anger、Guardian 的 ModeShift！）
            cMG.getMethod("init").invoke(mg);
            cMG.getMethod("usePreBattleAction").invoke(mg);
            if (sc.climbMode) {
                // 整局爬塔模式：按真实卡组洗牌、触发全部遗物开战逻辑（毒蛇戒指/破损核心/净水/金刚杵/锚/灯笼/化石螺旋等）并抽真实 5 张起手！
                Object drawGroupObj = player.getClass().getField("drawPile").get(player);
                List<Object> drawCards = (List<Object>) drawGroupObj.getClass().getField("group").get(drawGroupObj);
                Collections.shuffle(drawCards, new java.util.Random(sc.seed ^ 0x5DEECE66DL));
                // 将固有牌 (isInnate) 移到抽牌堆顶（列表末尾在 STS1 中为牌顶）
                List<Object> innates = new ArrayList<Object>();
                for (int di = drawCards.size() - 1; di >= 0; di--) {
                    Object dc = drawCards.get(di);
                    if (dc != null && dc.getClass().getField("isInnate").getBoolean(dc)) {
                        innates.add(drawCards.remove(di));
                    }
                }
                drawCards.addAll(innates);
                player.getClass().getMethod("applyStartOfCombatPreDrawLogic").invoke(player);
                Class<?> cDrawAct = cl.loadClass("com.megacrit.cardcrawl.actions.common.DrawCardAction");
                Class<?> cAbsCr = cl.loadClass("com.megacrit.cardcrawl.core.AbstractCreature");
                Object drawAct = cDrawAct.getConstructor(cAbsCr, int.class).newInstance(player, Integer.valueOf(5));
                gam.getClass().getMethod("addToBottom", cl.loadClass("com.megacrit.cardcrawl.actions.AbstractGameAction"))
                        .invoke(gam, drawAct);
                player.getClass().getMethod("applyStartOfCombatLogic").invoke(player);
                player.getClass().getMethod("applyStartOfTurnRelics").invoke(player);
                player.getClass().getMethod("applyStartOfTurnPostDrawRelics").invoke(player);
            }
            // 排空开战动作队列（让 Anger / ModeShift / Invincible / 抽牌 / 开局遗物全部生效在 Turn 1 面板上！）
            Class<?> cDriver = cl.loadClass("sts1solver.drive.Driver");
            cDriver.getMethod("begin").invoke(null);
            try {
                cDriver.getMethod("settleForReplay", int.class).invoke(null, Integer.valueOf(sc.climbMode ? 24 : 8));
            } finally {
                cDriver.getMethod("end").invoke(null);
            }
            // 刷新手牌数值
            cCard.getMethod("applyPowers"); // verify exists
            Object handObj = player.getClass().getField("hand").get(player);
            handObj.getClass().getMethod("applyPowers").invoke(handObj);

            // 6.5 多回合续算前序重放（毫秒级还原上一轮已执行回合后的真实残局血量/手牌/怪物/药水！）
            int prefixHpLoss = 0;
            int prefixPotions = 0;
            if (prefixActions != null && !prefixActions.isEmpty()) {
                for (WorkerExchange.ActionDTO a : prefixActions) {
                    if ("potion".equals(a.kind)) prefixPotions++;
                }
                int[] rp = (int[]) runnerCls.getMethod("replayPrefix", List.class).invoke(null, prefixActions);
                prefixHpLoss = sc.hp - rp[0];
                if (rp[1] == 1) {
                    boolean dead = rp[2] == 1;
                    return new WorkerExchange.WorkerOutcome(
                            workerId, potionLimit, !dead, false, !dead, false,
                            Math.max(0, prefixHpLoss), Math.max(0, prefixHpLoss), prefixPotions, 1,
                            System.currentTimeMillis() - t0, dead ? "replay-dead" : "replay-win", null,
                            new ArrayList<WorkerExchange.ActionDTO>());
                }
            }

            // 7. 应用 Profile 调参覆写（用于 A/B 对比和自动寻优）
            Class<?> cSolver = cl.loadClass("sts1solver.search.Solver");
            cSolver.getMethod("resetTuning").invoke(null);
            if (profile.bossRaceOverride >= 0 || profile.energyWOverride >= 0
                    || profile.threat0Override >= 0 || profile.enemyStrOverride >= 0
                    || profile.angerStrOverride >= 0) {
                cSolver.getMethod("setTuningForBench",
                        int.class, int.class, int.class, int.class, int.class, int.class, int.class)
                        .invoke(null,
                                Integer.valueOf(profile.bossRaceOverride),
                                Integer.valueOf(profile.energyWOverride),
                                Integer.valueOf(profile.threat0Override),
                                Integer.valueOf(-1), Integer.valueOf(-1),
                                Integer.valueOf(profile.enemyStrOverride),
                                Integer.valueOf(profile.angerStrOverride));
            }

            // 8. 调用真实 WorkerRunner.runSearch()！
            WorkerExchange.TaskSpec spec = new WorkerExchange.TaskSpec(
                    workerId, potionLimit, beams, maxLayers, budgetMs, 0,
                    sc.potions != null && sc.potions.length > 0,
                    new String[0], false, "off", style);
            Method runM = runnerCls.getMethod("runSearch",
                    WorkerExchange.TaskSpec.class, WorkerExchange.SharedControl.class);
            WorkerExchange.WorkerOutcome raw = (WorkerExchange.WorkerOutcome) runM.invoke(null, spec, ctrl);
            if (prefixActions == null || prefixActions.isEmpty() || raw == null) {
                return raw;
            }
            return new WorkerExchange.WorkerOutcome(
                    raw.workerId, raw.potionLimit, raw.win, raw.escaped, raw.provenOptimal, raw.forcedUnsatisfied,
                    prefixHpLoss + raw.hpLoss, prefixHpLoss + raw.netHpValue,
                    prefixPotions + raw.potionsUsed, raw.nodes, raw.elapsedMs,
                    raw.reason, raw.error, raw.actions, raw.remainingMonsterHp);
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            StackTraceElement[] st = c.getStackTrace();
            String at = (st != null && st.length > 0) ? (" @" + st[0].getClassName() + "." + st[0].getMethodName() + ":" + st[0].getLineNumber()) : "";
            return new WorkerExchange.WorkerOutcome(
                    workerId, potionLimit, false, false, false, false,
                    9999, 9999, 0, 0, System.currentTimeMillis() - t0,
                    "bench-error", c.getClass().getSimpleName() + ": " + c.getMessage() + at, null);
        } finally {
            if (env != null) {
                try {
                    env.cDungeon.getField("player").set(null, null);
                    env.cDungeon.getField("currMapNode").set(null, null);
                    env.cDungeon.getField("actionManager").set(null, null);
                    env.cDungeon.getField("overlayMenu").set(null, null);
                } catch (Throwable ignored) {}
                if (ENV_POOL.size() < 12) {
                    ENV_POOL.offer(env);
                }
            }
        }
    }

    private static volatile com.megacrit.cardcrawl.localization.LocalizedStrings CACHED_LP;

    private static synchronized com.megacrit.cardcrawl.localization.LocalizedStrings sharedLanguagePack() {
        if (CACHED_LP != null) return CACHED_LP;
        Gdx.files = makeClasspathFiles();
        Gdx.app = makeDummyApp();
        com.megacrit.cardcrawl.core.Settings.language = com.megacrit.cardcrawl.core.Settings.GameLanguage.ENG;
        CACHED_LP = new com.megacrit.cardcrawl.localization.LocalizedStrings();
        return CACHED_LP;
    }

    @SuppressWarnings("unchecked")
    private static void populateCardPools(IsolatedEngineLoader cl, Class<?> cCL, Class<?> cDungeon, String character) throws Exception {
        Class<?> cCardGroup = cl.loadClass("com.megacrit.cardcrawl.cards.CardGroup");
        Class<?> cCgt = cl.loadClass("com.megacrit.cardcrawl.cards.CardGroup$CardGroupType");
        Object unspec = Enum.valueOf((Class) cCgt, "UNSPECIFIED");
        Object common = cCardGroup.getConstructor(cCgt).newInstance(unspec);
        Object uncommon = cCardGroup.getConstructor(cCgt).newInstance(unspec);
        Object rare = cCardGroup.getConstructor(cCgt).newInstance(unspec);
        Object colorless = cCardGroup.getConstructor(cCgt).newInstance(unspec);
        Object curse = cCardGroup.getConstructor(cCgt).newInstance(unspec);

        String targetColor = "IRONCLAD".equals(character) ? "RED"
                : ("THE_SILENT".equals(character) ? "GREEN"
                : ("DEFECT".equals(character) ? "BLUE" : "PURPLE"));

        Map<String, Object> cards = (Map<String, Object>) cCL.getField("cards").get(null);
        List<Object> cg = (List<Object>) cCardGroup.getField("group").get(common);
        List<Object> ug = (List<Object>) cCardGroup.getField("group").get(uncommon);
        List<Object> rg = (List<Object>) cCardGroup.getField("group").get(rare);
        List<Object> clg = (List<Object>) cCardGroup.getField("group").get(colorless);
        List<Object> cug = (List<Object>) cCardGroup.getField("group").get(curse);

        for (Object card : cards.values()) {
            if (card == null) continue;
            Object color = card.getClass().getField("color").get(card);
            Object rarity = card.getClass().getField("rarity").get(card);
            if (color == null || rarity == null) continue;
            String cs = color.toString();
            String rs = rarity.toString();
            if ("COLORLESS".equals(cs)) {
                clg.add(card);
            } else if ("CURSE".equals(cs)) {
                cug.add(card);
            } else if (targetColor.equals(cs)) {
                if ("COMMON".equals(rs)) cg.add(card);
                else if ("UNCOMMON".equals(rs)) ug.add(card);
                else if ("RARE".equals(rs)) rg.add(card);
            }
        }
        cDungeon.getField("commonCardPool").set(null, common);
        cDungeon.getField("uncommonCardPool").set(null, uncommon);
        cDungeon.getField("rareCardPool").set(null, rare);
        cDungeon.getField("colorlessCardPool").set(null, colorless);
        cDungeon.getField("curseCardPool").set(null, curse);
        cDungeon.getField("srcCommonCardPool").set(null, common);
        cDungeon.getField("srcUncommonCardPool").set(null, uncommon);
        cDungeon.getField("srcRareCardPool").set(null, rare);
        cDungeon.getField("srcColorlessCardPool").set(null, colorless);
        cDungeon.getField("srcCurseCardPool").set(null, curse);
    }

    @SuppressWarnings("unchecked")
    private static Object buildPlayer(IsolatedEngineLoader cl, Scenario sc, Class<?> cCL, Class<?> cPH, Class<?> cDungeon) throws Exception {
        String playerClsName = "IRONCLAD".equals(sc.character) ? "com.megacrit.cardcrawl.characters.Ironclad"
                : ("THE_SILENT".equals(sc.character) ? "com.megacrit.cardcrawl.characters.TheSilent"
                : ("DEFECT".equals(sc.character) ? "com.megacrit.cardcrawl.characters.Defect"
                : "com.megacrit.cardcrawl.characters.Watcher"));
        Class<?> pCls = cl.loadClass(playerClsName);
        Constructor<?> pCtor = pCls.getDeclaredConstructor(String.class);
        pCtor.setAccessible(true);
        Object p = pCtor.newInstance("Bench");
        cDungeon.getField("player").set(null, p);

        pCls.getField("currentHealth").setInt(p, sc.hp);
        pCls.getField("maxHealth").setInt(p, sc.maxHp);
        pCls.getField("masterMaxOrbs").setInt(p, sc.maxOrbs);
        pCls.getField("maxOrbs").setInt(p, sc.maxOrbs);
        Object energyMgr = cl.loadClass("com.megacrit.cardcrawl.core.EnergyManager")
                .getConstructor(int.class).newInstance(Integer.valueOf(sc.energyMaster));
        energyMgr.getClass().getField("energy").setInt(energyMgr, sc.energyMaster);
        pCls.getField("energy").set(p, energyMgr);
        pCls.getField("stance").set(p, cl.loadClass("com.megacrit.cardcrawl.stances.NeutralStance").newInstance());

        // 初始化充能球槽
        if (sc.maxOrbs > 0) {
            List<Object> orbs = (List<Object>) pCls.getField("orbs").get(p);
            orbs.clear();
            Class<?> cEmptyOrb = cl.loadClass("com.megacrit.cardcrawl.orbs.EmptyOrbSlot");
            for (int i = 0; i < sc.maxOrbs; i++) {
                orbs.add(cEmptyOrb.newInstance());
            }
        }

        // 遗物
        List<Object> relics = (List<Object>) pCls.getField("relics").get(p);
        relics.clear();
        Class<?> cRL = cl.loadClass("com.megacrit.cardcrawl.helpers.RelicLibrary");
        Method getRelic = cRL.getMethod("getRelic", String.class);
        if (sc.relics != null) {
            for (int i = 0; i < sc.relics.length; i++) {
                Object r = getRelic.invoke(null, sc.relics[i]);
                if (r != null) {
                    Object copy = r.getClass().getMethod("makeCopy").invoke(r);
                    relics.add(copy);
                }
            }
        }

        // 药水
        int slots = Math.max(2, sc.potions == null ? 2 : sc.potions.length);
        pCls.getField("potionSlots").setInt(p, slots);
        List<Object> potions = (List<Object>) pCls.getField("potions").get(p);
        potions.clear();
        Class<?> cSlot = cl.loadClass("com.megacrit.cardcrawl.potions.PotionSlot");
        Method getPot = cPH.getMethod("getPotion", String.class);
        for (int i = 0; i < slots; i++) {
            Object pot = (sc.potions != null && i < sc.potions.length) ? getPot.invoke(null, sc.potions[i]) : null;
            if (pot == null) {
                pot = cSlot.getConstructor(int.class).newInstance(Integer.valueOf(i));
            } else {
                pot.getClass().getField("slot").setInt(pot, i);
            }
            potions.add(pot);
        }

        // 手牌与抽牌堆
        Object handGroup = pCls.getField("hand").get(p);
        Object drawGroup = pCls.getField("drawPile").get(p);
        List<Object> handList = (List<Object>) handGroup.getClass().getField("group").get(handGroup);
        List<Object> drawList = (List<Object>) drawGroup.getClass().getField("group").get(drawGroup);
        handList.clear();
        drawList.clear();
        Method getCopy = cCL.getMethod("getCopy", String.class);
        if (sc.hand != null) {
            for (String spec : sc.hand) {
                Object c = makeCard(getCopy, spec);
                if (c != null) handList.add(c);
            }
        }
        if (sc.drawPile != null) {
            for (String spec : sc.drawPile) {
                Object c = makeCard(getCopy, spec);
                if (c != null) drawList.add(c);
            }
        }
        return p;
    }

    private static Object makeCard(Method getCopy, String spec) throws Exception {
        boolean upg = spec.endsWith("+");
        String id = upg ? spec.substring(0, spec.length() - 1) : spec;
        Object card = getCopy.invoke(null, id);
        if (card != null && upg) {
            card.getClass().getMethod("upgrade").invoke(card);
        }
        return card;
    }

    private static Object constructMonster(IsolatedEngineLoader cl, String className, float x, float y) throws Exception {
        Class<?> cls = cl.loadClass(className);
        try {
            return cls.getConstructor(float.class, float.class).newInstance(Float.valueOf(x), Float.valueOf(y));
        } catch (NoSuchMethodException e1) {
            try {
                return cls.getConstructor().newInstance();
            } catch (NoSuchMethodException e2) {
                return cls.getConstructor(boolean.class).newInstance(Boolean.TRUE);
            }
        }
    }

    static FightOutcome runScenario4Core(final Scenario sc, final Profile profile, final long budgetMs) throws Exception {
        return runScenarioWithCores(sc, profile, budgetMs, null, 4);
    }

    static FightOutcome runScenario4Core(final Scenario sc, final Profile profile, final long budgetMs,
                                         final AtomicReference<WorkerExchange.SharedControl> activeCtrlRef) throws Exception {
        return runScenarioWithCores(sc, profile, budgetMs, activeCtrlRef, 4);
    }

    static FightOutcome runScenarioWithCores(final Scenario sc, final Profile profile, final long budgetMs,
                                             final AtomicReference<WorkerExchange.SharedControl> activeCtrlRef,
                                             final int workerCount) throws Exception {
        return runScenarioWithCores(sc, profile, budgetMs, activeCtrlRef, workerCount, null);
    }

    static FightOutcome runScenarioWithCores(final Scenario sc, final Profile profile, final long budgetMs,
                                             final AtomicReference<WorkerExchange.SharedControl> activeCtrlRef,
                                             final int workerCount,
                                             final List<WorkerExchange.ActionDTO> prefixActions) throws Exception {
        long t0 = System.currentTimeMillis();
        final WorkerExchange.SharedControl ctrl = new WorkerExchange.SharedControl();
        if (activeCtrlRef != null) activeCtrlRef.set(ctrl);
        int usablePotions = sc.potions == null ? 0 : sc.potions.length;
        int maxLayers = sc.bossRoom ? 180 : 120;
        int nCores = Math.max(1, Math.min(4, workerCount));

        final int[] limits = new int[]{
                0,
                usablePotions >= 1 ? 1 : 0,
                usablePotions >= 2 ? 2 : (usablePotions == 1 ? 1 : 0),
                usablePotions
        };
        final int[][] beamTable = new int[][]{
                new int[]{10, 24, 48},
                new int[]{12, 28, 56},
                new int[]{10, 24, 48},
                new int[]{8, 16, 36}
        };
        final int[] selectedWorkers;
        if (nCores >= 4) selectedWorkers = new int[]{0, 1, 2, 3};
        else if (nCores == 3) selectedWorkers = new int[]{0, 2, 3};
        else if (nCores == 2) selectedWorkers = new int[]{0, 2};
        else selectedWorkers = new int[]{2};

        ExecutorService exec = Executors.newFixedThreadPool(selectedWorkers.length);
        List<Future<WorkerExchange.WorkerOutcome>> futs = new ArrayList<Future<WorkerExchange.WorkerOutcome>>(selectedWorkers.length);
        for (int idx = 0; idx < selectedWorkers.length; idx++) {
            final int id = selectedWorkers[idx];
            final int lim = (nCores == 2 && id == 2) ? usablePotions : limits[id];
            final int[] bm = beamTable[id];
            final int st = profile.styles[id];
            final int ly = (id >= 2) ? maxLayers + 40 : maxLayers;
            futs.add(exec.submit(new Callable<WorkerExchange.WorkerOutcome>() {
                @Override
                public WorkerExchange.WorkerOutcome call() {
                    return runWorkerOnScenario(sc, profile, id, lim, bm, ly, budgetMs, st, ctrl, prefixActions);
                }
            }));
        }

        WorkerExchange.WorkerOutcome best = null;
        int bestStyle = 0;
        int totalNodes = 0;
        String firstErr = null;
        try {
            for (int idx = 0; idx < selectedWorkers.length; idx++) {
                WorkerExchange.WorkerOutcome o = futs.get(idx).get();
                if (o == null) continue;
                totalNodes += Math.max(0, o.nodes);
                if (o.error != null && firstErr == null) firstErr = o.error;
                if (isBetterOutcome(o, best, sc.hp, sc.maxHp, !sc.bossRoom && !sc.eliteRoom)) {
                    best = o;
                    bestStyle = profile.styles[selectedWorkers[idx]];
                }
            }
        } finally {
            exec.shutdownNow();
        }
        long wallMs = Math.max(1L, System.currentTimeMillis() - t0);
        if (best == null) {
            return new FightOutcome(sc, false, sc.hp, sc.hp, 0, 0, totalNodes, wallMs, -1, 0, firstErr, null);
        }
        int turns = 1;
        if (prefixActions != null) {
            for (WorkerExchange.ActionDTO a : prefixActions) if ("end".equals(a.kind)) turns++;
        }
        if (best.actions != null) {
            for (WorkerExchange.ActionDTO a : best.actions) if ("end".equals(a.kind)) turns++;
        }
        return new FightOutcome(sc, best.win, best.hpLoss, best.netHpValue, best.potionsUsed,
                turns, totalNodes, wallMs, best.workerId, bestStyle, firstErr, best.actions);
    }

    /**
     * 真实多回合续算（与实机 Mod 一致）：若首轮搜索未在限时内斩杀（如长线 Boss/分裂史莱姆/三只异鸟），
     * 自动真实执行前 2 个回合的规划动作并进入下一窗口继续搜索，直到真正分出胜负或达到窗口上限！
     */
    static FightOutcome runCombatMultiWindow(final Scenario sc, final Profile profile, final long budgetMs,
                                             final AtomicReference<WorkerExchange.SharedControl> activeCtrlRef,
                                             final int workerCount, final int maxWindows) throws Exception {
        List<WorkerExchange.ActionDTO> prefix = new ArrayList<WorkerExchange.ActionDTO>();
        int accNodes = 0;
        long accWall = 0L;
        FightOutcome last = null;
        int windows = Math.max(1, maxWindows);
        for (int w = 0; w < windows; w++) {
            long winBudget = (w == 0) ? budgetMs : Math.max(1800L, (budgetMs * 3L) / 4L);
            FightOutcome out = runScenarioWithCores(sc, profile, winBudget, activeCtrlRef, workerCount,
                    prefix.isEmpty() ? null : new ArrayList<WorkerExchange.ActionDTO>(prefix));
            accNodes += out.totalNodes;
            accWall += out.wallMs;
            last = out;
            if (out.win) {
                return new FightOutcome(sc, true, out.hpLoss, out.netHp, out.potionsUsed,
                        out.turns, accNodes, accWall, out.bestWorker, out.bestStyle, out.err, out.bestActions);
            }
            // 若玩家在当前最深线已确认阵亡，或被手动取消，或无任何可执行动作，立刻终止
            WorkerExchange.SharedControl c = activeCtrlRef == null ? null : activeCtrlRef.get();
            if (c != null && c.cancelled.get()) break;
            if (out.bestActions == null || out.bestActions.isEmpty()) break;
            // 截取前 2~3 个完整回合加入 prefix，真实推进战局（大 Boss 续算第 2 窗起每窗推进 3 回合，避免 18 回合拉锯战耗时过长）
            int targetEnds = (sc.bossRoom && w >= 1) ? 3 : 2;
            int cut = 0;
            int ends = 0;
            for (int i = 0; i < out.bestActions.size(); i++) {
                cut = i + 1;
                if ("end".equals(out.bestActions.get(i).kind)) {
                    ends++;
                    if (ends >= targetEnds) break;
                }
            }
            if (cut <= 0) break;
            for (int i = 0; i < cut; i++) {
                prefix.add(out.bestActions.get(i));
            }
        }
        if (last == null) {
            return new FightOutcome(sc, false, sc.hp, sc.hp, 0, 0, accNodes, Math.max(1L, accWall), -1, 0, null, null);
        }
        return new FightOutcome(sc, false, last.hpLoss, last.netHp, last.potionsUsed,
                last.turns, accNodes, Math.max(1L, accWall), last.bestWorker, last.bestStyle, last.err, last.bestActions);
    }

    private static int survivalPenalty(WorkerExchange.WorkerOutcome o, int startHp, int maxHp, boolean isNormalMonster) {
        if (o == null || !o.win || maxHp <= 0) return 0;
        int endHp = Math.max(1, Math.min(maxHp, startHp - Math.max(0, o.hpLoss)));
        int danger = Math.max(20, (maxHp * 40) / 100);
        int pen = 0;
        if (endHp < danger) {
            pen = (danger - endHp + 1) / 2;
            if (endHp < 16) pen += (16 - endHp + 1) / 2;
        }
        if (isNormalMonster && o.potionsUsed > 0) {
            pen += o.potionsUsed * (endHp >= danger ? 12 : 5);
        }
        return pen;
    }

    private static int countActionTurns(WorkerExchange.WorkerOutcome o) {
        if (o == null || o.actions == null || o.actions.isEmpty()) return 0;
        int t = 1;
        for (WorkerExchange.ActionDTO a : o.actions) {
            if ("end".equals(a.kind)) t++;
        }
        return t;
    }

    private static boolean isBetterOutcome(WorkerExchange.WorkerOutcome a, WorkerExchange.WorkerOutcome b,
                                           int startHp, int maxHp, boolean isNormalMonster) {
        if (a == null) return false;
        if (b == null) return true;
        if (a.win != b.win) return a.win;
        if (!a.win) {
            // 双方均未在本窗斩杀时：优先存活且至少推进 >=2 回合，再比“压低敌人剩余血量（真正有效输出进度！）”，
            // 彻底杜绝 0 伤害龟缩 47 回合的史莱姆老大/乐加维林/心脏拉锯死循环！
            boolean aAlive = a.hpLoss < startHp && a.actions != null && !a.actions.isEmpty();
            boolean bAlive = b.hpLoss < startHp && b.actions != null && !b.actions.isEmpty();
            if (aAlive != bAlive) return aAlive;
            int at = countActionTurns(a);
            int bt = countActionTurns(b);
            boolean aDeep = at >= 2;
            boolean bDeep = bt >= 2;
            if (aDeep != bDeep) return aDeep;
            // 若双方都安全存活（扣血不超过当前血量 55%），优先选把敌人血量压得更低的那条线！
            boolean aSafe = a.hpLoss * 100 <= startHp * 55;
            boolean bSafe = b.hpLoss * 100 <= startHp * 55;
            if (aSafe != bSafe) return aSafe;
            if (a.remainingMonsterHp != b.remainingMonsterHp) {
                return a.remainingMonsterHp < b.remainingMonsterHp;
            }
            if (at != bt) return at > bt;
        }
        int ea = a.netHpValue + survivalPenalty(a, startHp, maxHp, isNormalMonster);
        int eb = b.netHpValue + survivalPenalty(b, startHp, maxHp, isNormalMonster);
        if (ea != eb) return ea < eb;
        if (a.hpLoss != b.hpLoss) return a.hpLoss < b.hpLoss;
        return a.potionsUsed < b.potionsUsed;
    }

    static String styleName(int s) {
        if (s == WorkerExchange.TaskSpec.STYLE_AGGRO) return "AGGRO";
        if (s == WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL) return "TEMPO";
        return "BAL";
    }

    static String styleNameZh(int s) {
        if (s == WorkerExchange.TaskSpec.STYLE_AGGRO) return "激进";
        if (s == WorkerExchange.TaskSpec.STYLE_TEMPO_SURVIVAL) return "超深";
        return "稳健";
    }

    public static void main(String[] args) throws Exception {
        boolean compare = false;
        boolean optimize = false;
        int webPort = -1;
        long budgetMs = 4500L;
        for (int i = 0; i < args.length; i++) {
            if ("--compare".equalsIgnoreCase(args[i])) compare = true;
            else if ("--optimize".equalsIgnoreCase(args[i])) { compare = true; optimize = true; }
            else if (args[i].startsWith("--budget=")) budgetMs = Long.parseLong(args[i].substring(9));
            else if (args[i].startsWith("--web=")) webPort = Integer.parseInt(args[i].substring(6));
            else if ("--web".equalsIgnoreCase(args[i])) webPort = 8765;
        }
        if (webPort > 0) {
            startWebServer(webPort);
            return;
        }

        System.out.println("=========================================================================");
        System.out.println("  STS1 Gen-3 Multi-Character Real-Engine Headless Benchmark (Layer A)");
        System.out.println("  Java=" + System.getProperty("java.version") + " | Budget=" + budgetMs + "ms/fight | 4 Isolated Cores");
        System.out.println("=========================================================================");

        installHeadlessPatches();
        List<Scenario> suite = buildDefaultSuite();

        List<Profile> profiles = new ArrayList<Profile>();
        if (compare) {
            // 旧版均质保守 4 核（对照基准）
            profiles.add(new Profile("OLD_Homogeneous_Defensive", false,
                    new int[]{0, 0, 0, 0}, 35, 260, 1200, 0, 0));
        }
        // 新版异构 4 核（当前默认生产配置）
        profiles.add(new Profile("NEW_Heterogeneous_4Core", true,
                new int[]{0, 0, 1, 2}, -1, -1, -1, -1, -1));
        if (optimize) {
            profiles.add(new Profile("TUNE_HighAggro_2Aggro", true,
                    new int[]{0, 1, 1, 2}, -1, -1, -1, 450, 800));
            profiles.add(new Profile("TUNE_UltraTempo_LowEnergy", true,
                    new int[]{0, 2, 1, 2}, -1, 80, -1, 420, 750));
        }

        StringBuilder report = new StringBuilder();
        report.append("# STS1 Gen-3 Multi-Character Benchmark Report\n\n");
        report.append("- **Java**: `").append(System.getProperty("java.version")).append("`\n");
        report.append("- **Budget**: `").append(budgetMs).append("ms` per fight (4 isolated real-engine workers)\n");
        report.append("- **Encounters**: ").append(suite.size()).append(" across all 4 characters (Ironclad, Silent, Defect, Watcher)\n\n");

        Profile winner = null;
        int bestWins = -1;
        double bestAvgNet = 1e9;

        for (Profile prof : profiles) {
            System.out.println("\n>>> Profile: " + prof.name);
            System.out.printf("%-28s %-6s %6s %6s %4s %5s %8s %7s %-6s%n",
                    "Encounter", "Result", "HpLoss", "NetHP", "Pot", "Turns", "Nodes", "Nodes/s", "Style");
            System.out.println("-----------------------------------------------------------------------------------------");

            report.append("## Profile: `").append(prof.name).append("`\n\n");
            report.append("| Encounter | Character | Result | HP Loss | Net HP | Potions | Turns | Nodes | Nodes/s | Winning Core |\n");
            report.append("|---|---|---|---:|---:|---:|---:|---:|---:|---|\n");

            int wins = 0;
            int sumHpLoss = 0;
            int sumNet = 0;
            long sumNodes = 0;
            long sumWall = 0;
            Map<String, int[]> perChar = new HashMap<String, int[]>();

            for (Scenario sc : suite) {
                FightOutcome out = runScenario4Core(sc, prof, budgetMs);
                long nps = out.totalNodes * 1000L / Math.max(1L, out.wallMs);
                System.out.printf("%-28s %-6s %6d %6d %4d %5d %8d %7d %-6s%s%n",
                        sc.name, out.win ? "WIN" : "NO-WIN",
                        out.hpLoss, out.netHp, out.potionsUsed, out.turns,
                        out.totalNodes, nps, "W" + out.bestWorker + "/" + styleName(out.bestStyle),
                        out.err != null ? " [" + out.err + "]" : "");

                report.append(String.format(Locale.US,
                        "| %s | %s | **%s** | %d | %d | %d | %d | %d | %d | W%d (%s) |\n",
                        sc.name, sc.character, out.win ? "WIN" : "NO-WIN",
                        out.hpLoss, out.netHp, out.potionsUsed, out.turns,
                        out.totalNodes, nps, out.bestWorker, styleName(out.bestStyle)));

                if (out.win) {
                    wins++;
                    sumHpLoss += out.hpLoss;
                    sumNet += out.netHp;
                }
                sumNodes += out.totalNodes;
                sumWall += out.wallMs;
                int[] cs = perChar.get(sc.character);
                if (cs == null) { cs = new int[2]; perChar.put(sc.character, cs); }
                cs[1]++;
                if (out.win) cs[0]++;
            }

            double avgLoss = wins > 0 ? (double) sumHpLoss / wins : 999.0;
            double avgNet = wins > 0 ? (double) sumNet / wins : 999.0;
            long avgNps = sumNodes * 1000L / Math.max(1L, sumWall);
            System.out.println("-----------------------------------------------------------------------------------------");
            System.out.printf(Locale.US, "SUMMARY %-24s | WinRate=%d/%d (%.1f%%) | AvgWinHpLoss=%.1f | AvgWinNet=%.1f | AvgSpeed=%d nodes/s%n",
                    prof.name, wins, suite.size(), 100.0 * wins / suite.size(), avgLoss, avgNet, avgNps);

            report.append(String.format(Locale.US,
                    "\n**Summary**: WinRate **%d/%d (%.1f%%)** | Avg Win HP Loss `%.1f` | Avg Win Net HP `%.1f` | Avg Throughput `%d nodes/s`\n\n",
                    wins, suite.size(), 100.0 * wins / suite.size(), avgLoss, avgNet, avgNps));

            if (wins > bestWins || (wins == bestWins && avgNet < bestAvgNet)) {
                bestWins = wins;
                bestAvgNet = avgNet;
                winner = prof;
            }
        }

        if (winner != null) {
            System.out.println("\n=== BEST PROFILE: " + winner.name + " (Wins=" + bestWins + "/" + suite.size()
                    + String.format(Locale.US, ", AvgWinNet=%.1f) ===", bestAvgNet));
            report.append("---\n**Best Profile**: `").append(winner.name).append("` (Wins **")
                    .append(bestWins).append("/").append(suite.size()).append("**, Avg Win Net HP `")
                    .append(String.format(Locale.US, "%.1f", bestAvgNet)).append("`)\n");
        }

        File outReport = new File("bench-report.md");
        OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(outReport), StandardCharsets.UTF_8);
        try {
            w.write(report.toString());
        } finally {
            w.close();
        }
        System.out.println("Report written to: " + outReport.getAbsolutePath());
    }

    // ==================== 内置轻量 Web 控制台（零外部依赖，纯 Java 8 HttpServer） ====================

    static final class FightRow {
        final String name;
        final String character;
        final int ascension;
        volatile String status = "WAIT"; // WAIT, RUNNING, WIN, NO-WIN
        volatile int hpLoss, netHp, potions, turns, nodes, bestWorker = -1;
        volatile long nps, wallMs;
        volatile String styleLabel = "-";
        FightRow(Scenario sc) {
            this.name = sc.name;
            this.character = sc.character;
            this.ascension = sc.ascension;
        }
    }

    static final class HistEntry {
        final String name, params;
        final int wins, total;
        final double winRate, avgWinHp, avgWinNet, avgPotions;
        final long avgNps, totalWallMs;
        HistEntry(String name, String params, int wins, int total, double avgWinHp,
                  double avgWinNet, double avgPotions, long avgNps, long totalWallMs) {
            this.name = name;
            this.params = params;
            this.wins = wins;
            this.total = total;
            this.winRate = total > 0 ? (100.0 * wins / total) : 0.0;
            this.avgWinHp = avgWinHp;
            this.avgWinNet = avgWinNet;
            this.avgPotions = avgPotions;
            this.avgNps = avgNps;
            this.totalWallMs = totalWallMs;
        }
    }

    static final class LogLine {
        final String ts, msg;
        LogLine(String msg) {
            this.ts = new SimpleDateFormat("HH:mm:ss").format(new Date());
            this.msg = msg;
        }
    }

    private static final class WebState {
        volatile boolean running;
        volatile String mode = "idle";
        volatile String modeLabel = "空闲";
        volatile String currentProfile = "--";
        volatile int profileIndex, profileTotal;
        volatile long runStartMs;
        volatile long lastElapsedMs;
        final AtomicBoolean stopReq = new AtomicBoolean(false);
        final AtomicReference<WorkerExchange.SharedControl> activeCtrl = new AtomicReference<WorkerExchange.SharedControl>();
        final List<FightRow> currentFights = Collections.synchronizedList(new ArrayList<FightRow>());
        final List<HistEntry> history = Collections.synchronizedList(new ArrayList<HistEntry>());
        final List<LogLine> logs = Collections.synchronizedList(new ArrayList<LogLine>());

        void log(String msg) {
            logs.add(new LogLine(msg));
            while (logs.size() > 120) logs.remove(0);
        }
    }

    private static String profileParamsSummary(Profile p) {
        StringBuilder sb = new StringBuilder();
        sb.append("cores=[").append(styleName(p.styles[0])).append(',')
          .append(styleName(p.styles[1])).append(',')
          .append(styleName(p.styles[2])).append(',')
          .append(styleName(p.styles[3])).append("]");
        if (p.bossRaceOverride >= 0) sb.append(" race=").append(p.bossRaceOverride);
        if (p.energyWOverride >= 0) sb.append(" energy=").append(p.energyWOverride);
        if (p.threat0Override >= 0) sb.append(" threat0=").append(p.threat0Override);
        if (p.enemyStrOverride >= 0) sb.append(" eStr=").append(p.enemyStrOverride);
        if (p.angerStrOverride >= 0) sb.append(" anger=").append(p.angerStrOverride);
        return sb.toString();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> map = new HashMap<String, String>();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                try {
                    map.put(URLDecoder.decode(pair.substring(0, idx), "UTF-8"),
                            URLDecoder.decode(pair.substring(idx + 1), "UTF-8"));
                } catch (Throwable ignored) {}
            }
        }
        return map;
    }

    private static int parseIntOr(Map<String, String> q, String key, int def) {
        String v = q.get(key);
        if (v == null || v.isEmpty()) return def;
        try { return Integer.parseInt(v.trim()); } catch (Throwable t) { return def; }
    }

    private static String jsonEsc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String buildStateJson(WebState st, int totalSuiteSize) {
        StringBuilder sb = new StringBuilder(4096);
        long elapsed = st.running ? (System.currentTimeMillis() - st.runStartMs) : st.lastElapsedMs;
        sb.append('{');
        sb.append("\"javaVersion\":\"").append(jsonEsc(System.getProperty("java.version"))).append("\",");
        sb.append("\"scenarioCount\":").append(totalSuiteSize).append(',');
        sb.append("\"running\":").append(st.running).append(',');
        sb.append("\"mode\":\"").append(jsonEsc(st.mode)).append("\",");
        sb.append("\"modeLabel\":\"").append(jsonEsc(st.modeLabel)).append("\",");
        sb.append("\"currentProfile\":\"").append(jsonEsc(st.currentProfile)).append("\",");
        sb.append("\"profileIndex\":").append(st.profileIndex).append(',');
        sb.append("\"profileTotal\":").append(st.profileTotal).append(',');
        sb.append("\"elapsedMs\":").append(Math.max(0L, elapsed)).append(',');

        sb.append("\"currentFights\":[");
        synchronized (st.currentFights) {
            for (int i = 0; i < st.currentFights.size(); i++) {
                FightRow f = st.currentFights.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"name\":\"").append(jsonEsc(f.name)).append('"')
                  .append(",\"character\":\"").append(jsonEsc(f.character)).append('"')
                  .append(",\"ascension\":").append(f.ascension)
                  .append(",\"status\":\"").append(jsonEsc(f.status)).append('"')
                  .append(",\"hpLoss\":").append(f.hpLoss)
                  .append(",\"netHp\":").append(f.netHp)
                  .append(",\"potions\":").append(f.potions)
                  .append(",\"turns\":").append(f.turns)
                  .append(",\"nodes\":").append(f.nodes)
                  .append(",\"nps\":").append(f.nps)
                  .append(",\"wallMs\":").append(f.wallMs)
                  .append(",\"bestWorker\":").append(f.bestWorker)
                  .append(",\"styleLabel\":\"").append(jsonEsc(f.styleLabel)).append("\"}");
            }
        }
        sb.append("],\"history\":[");
        synchronized (st.history) {
            for (int i = 0; i < st.history.size(); i++) {
                HistEntry h = st.history.get(i);
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US,
                        "{\"name\":\"%s\",\"params\":\"%s\",\"wins\":%d,\"total\":%d,\"winRate\":%.2f,\"avgWinHp\":%.2f,\"avgWinNet\":%.2f,\"avgPotions\":%.2f,\"avgNps\":%d,\"totalWallMs\":%d}",
                        jsonEsc(h.name), jsonEsc(h.params), h.wins, h.total, h.winRate,
                        h.avgWinHp, h.avgWinNet, h.avgPotions, h.avgNps, h.totalWallMs));
            }
        }
        sb.append("],\"logs\":[");
        synchronized (st.logs) {
            for (int i = 0; i < st.logs.size(); i++) {
                LogLine l = st.logs.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"ts\":\"").append(jsonEsc(l.ts)).append("\",\"msg\":\"").append(jsonEsc(l.msg)).append("\"}");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void sendResp(HttpExchange ex, int code, String contentType, byte[] body) throws java.io.IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, body.length);
        OutputStream os = ex.getResponseBody();
        try { os.write(body); } finally { os.close(); }
    }

    private static void startWebServer(int port) throws Exception {
        installHeadlessPatches();
        final List<Scenario> fullSuite = buildDefaultSuite();
        final WebState st = new WebState();
        for (Scenario sc : fullSuite) st.currentFights.add(new FightRow(sc));
        st.log("无头真引擎初始化完成（Java " + System.getProperty("java.version") + "，已载入 " + fullSuite.size() + " 场 4 职业高压战局）。");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                File html = new File("bench-ui.html");
                if (!html.exists()) html = new File("tools/bench-ui.html");
                if (!html.exists()) {
                    sendResp(ex, 404, "text/plain; charset=UTF-8", "bench-ui.html not found".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                FileInputStream fis = new FileInputStream(html);
                try {
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = fis.read(buf)) >= 0) bos.write(buf, 0, r);
                } finally {
                    fis.close();
                }
                sendResp(ex, 200, "text/html; charset=UTF-8", bos.toByteArray());
            }
        });

        server.createContext("/api/state", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                String json = buildStateJson(st, fullSuite.size());
                sendResp(ex, 200, "application/json; charset=UTF-8", json.getBytes(StandardCharsets.UTF_8));
            }
        });

        server.createContext("/api/stop", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                st.stopReq.set(true);
                WorkerExchange.SharedControl c = st.activeCtrl.get();
                if (c != null) c.cancelled.set(true);
                st.log("收到手动停止指令，正在安全中断当前搜索...");
                sendResp(ex, 200, "application/json; charset=UTF-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            }
        });

        server.createContext("/api/start", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                synchronized (st) {
                    if (st.running) {
                        sendResp(ex, 409, "application/json; charset=UTF-8", "{\"error\":\"already running\"}".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    final Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                    final String mode = q.get("mode") != null ? q.get("mode") : "single";
                    final long budget = Math.max(800L, Math.min(30000L, parseIntOr(q, "budget", 3500)));
                    final Set<String> charSet = new HashSet<String>();
                    String charsParam = q.get("chars");
                    if (charsParam != null && !charsParam.isEmpty()) {
                        for (String c : charsParam.split(",")) charSet.add(c.trim());
                    }
                    final List<Scenario> selected = new ArrayList<Scenario>();
                    for (Scenario sc : fullSuite) {
                        if (charSet.isEmpty() || charSet.contains(sc.character)) selected.add(sc);
                    }
                    if (selected.isEmpty()) selected.addAll(fullSuite);

                    final List<Profile> profiles = new ArrayList<Profile>();
                    if ("compare".equals(mode)) {
                        st.modeLabel = "新旧 A/B 对比";
                        profiles.add(new Profile("OLD_Homogeneous_Defensive", false,
                                new int[]{0, 0, 0, 0}, 35, 260, 1200, 0, 0));
                        profiles.add(new Profile("NEW_Heterogeneous_4Core", true,
                                new int[]{0, 0, 1, 2}, -1, -1, -1, -1, -1));
                    } else if ("optimize".equals(mode)) {
                        st.modeLabel = "多组自动寻优";
                        profiles.add(new Profile("NEW_Heterogeneous_4Core", true,
                                new int[]{0, 0, 1, 2}, -1, -1, -1, -1, -1));
                        profiles.add(new Profile("TUNE_HighAggro_2Aggro", true,
                                new int[]{0, 1, 1, 2}, -1, -1, -1, 450, 800));
                        profiles.add(new Profile("TUNE_UltraTempo_LowEnergy", true,
                                new int[]{0, 2, 1, 2}, -1, 80, -1, 420, 750));
                        profiles.add(new Profile("TUNE_BossBreaker_Race260", true,
                                new int[]{0, 0, 1, 2}, 260, 90, 700, 480, 900));
                        profiles.add(new Profile("TUNE_Balanced_AntiNob900", true,
                                new int[]{0, 0, 1, 2}, -1, 100, -1, 500, 900));
                    } else if ("custom".equals(mode)) {
                        st.modeLabel = "自定义参数实测";
                        int br = parseIntOr(q, "bossRace", -1);
                        int ew = parseIntOr(q, "energyW", -1);
                        int t0 = parseIntOr(q, "threat0", -1);
                        int es = parseIntOr(q, "enemyStr", 380);
                        int as = parseIntOr(q, "angerStr", 650);
                        profiles.add(new Profile("CUSTOM_" + (st.history.size() + 1), true,
                                new int[]{0, 0, 1, 2}, br, ew, t0, es, as));
                    } else {
                        st.modeLabel = "单轮异构4核实测";
                        profiles.add(new Profile("NEW_Heterogeneous_4Core", true,
                                new int[]{0, 0, 1, 2}, -1, -1, -1, -1, -1));
                    }

                    st.running = true;
                    st.mode = mode;
                    st.stopReq.set(false);
                    st.runStartMs = System.currentTimeMillis();
                    st.profileIndex = 0;
                    st.profileTotal = profiles.size();

                    Thread runner = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                st.log("开始任务 [" + st.modeLabel + "]：共 " + profiles.size() + " 组方案 × " + selected.size() + " 场战局，单局限时 " + budget + "ms。");
                                for (int pi = 0; pi < profiles.size(); pi++) {
                                    if (st.stopReq.get()) break;
                                    Profile prof = profiles.get(pi);
                                    st.profileIndex = pi + 1;
                                    st.currentProfile = prof.name;
                                    st.currentFights.clear();
                                    for (Scenario sc : selected) st.currentFights.add(new FightRow(sc));
                                    st.log(">>> 启动方案 (" + (pi + 1) + "/" + profiles.size() + "): " + prof.name + " [" + profileParamsSummary(prof) + "]");

                                    int wins = 0, sumHp = 0, sumNet = 0, sumPot = 0;
                                    long sumNodes = 0, sumWall = 0;
                                    for (int si = 0; si < selected.size(); si++) {
                                        if (st.stopReq.get()) break;
                                        Scenario sc = selected.get(si);
                                        FightRow row = st.currentFights.get(si);
                                        row.status = "RUNNING";
                                        try {
                                            FightOutcome out = runScenario4Core(sc, prof, budget, st.activeCtrl);
                                            long nps = out.totalNodes * 1000L / Math.max(1L, out.wallMs);
                                            row.status = out.win ? "WIN" : "NO-WIN";
                                            row.hpLoss = out.hpLoss;
                                            row.netHp = out.netHp;
                                            row.potions = out.potionsUsed;
                                            row.turns = out.turns;
                                            row.nodes = out.totalNodes;
                                            row.nps = nps;
                                            row.wallMs = out.wallMs;
                                            row.bestWorker = out.bestWorker;
                                            row.styleLabel = "W" + out.bestWorker + " (" + styleName(out.bestStyle) + ")";
                                            if (out.win) {
                                                wins++;
                                                sumHp += out.hpLoss;
                                                sumNet += out.netHp;
                                                sumPot += out.potionsUsed;
                                            }
                                            sumNodes += out.totalNodes;
                                            sumWall += out.wallMs;
                                            st.log(String.format(Locale.US, "  [%s] %s -> %s | 掉血=%d 净扣=%d 药水=%d 回合=%d | %d nodes (%d/s) %.2fs | %s",
                                                    prof.name, sc.name, row.status, out.hpLoss, out.netHp, out.potionsUsed, out.turns,
                                                    out.totalNodes, nps, out.wallMs / 1000.0, row.styleLabel));
                                        } catch (Throwable t) {
                                            row.status = "NO-WIN";
                                            st.log("  [异常] " + sc.name + ": " + t);
                                        }
                                    }
                                    if (!st.stopReq.get()) {
                                        double avgHp = wins > 0 ? (double) sumHp / wins : 999.0;
                                        double avgNet = wins > 0 ? (double) sumNet / wins : 999.0;
                                        double avgPot = wins > 0 ? (double) sumPot / wins : 0.0;
                                        long avgNps = sumNodes * 1000L / Math.max(1L, sumWall);
                                        st.history.add(new HistEntry(prof.name, profileParamsSummary(prof),
                                                wins, selected.size(), avgHp, avgNet, avgPot, avgNps, sumWall));
                                        st.log(String.format(Locale.US, "<<< 完成方案 %s: 胜率=%d/%d (%.1f%%) | 均掉血=%.1f | 均净扣=%.1f | 均速=%d nodes/s",
                                                prof.name, wins, selected.size(), 100.0 * wins / selected.size(), avgHp, avgNet, avgNps));
                                    }
                                }
                            } finally {
                                st.lastElapsedMs = System.currentTimeMillis() - st.runStartMs;
                                st.activeCtrl.set(null);
                                st.running = false;
                                st.log(st.stopReq.get() ? "任务已停止。" : "全部基准测试任务完成！");
                            }
                        }
                    }, "BenchWebRunner");
                    runner.setDaemon(true);
                    runner.start();
                }
                sendResp(ex, 200, "application/json; charset=UTF-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            }
        });

        // ==================== 多角色并发整局爬塔 API (/api/climb/state, /api/climb/run, /api/climb/start, /api/climb/stop) ====================
        SpireClimber.ensureZhLoaded();
        final SpireClimber.MultiClimbState climb = new SpireClimber.MultiClimbState();
        climb.log("多角色并发爬塔引擎已就绪（已载入官方简体中文词典）：可同时勾选多个角色并分别设置连爬局数！");

        server.createContext("/api/climb/state", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                String json = buildMultiClimbJson(climb);
                sendResp(ex, 200, "application/json; charset=UTF-8", json.getBytes(StandardCharsets.UTF_8));
            }
        });

        server.createContext("/api/climb/run", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                String id = q.get("id");
                SpireClimber.ClimbRunSummary found = null;
                synchronized (climb.history) {
                    for (SpireClimber.ClimbRunSummary h : climb.history) {
                        if (h.runId.equals(id)) { found = h; break; }
                    }
                }
                if (found == null) {
                    sendResp(ex, 404, "application/json; charset=UTF-8", "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                sendResp(ex, 200, "application/json; charset=UTF-8", buildRunDetailJson(found).getBytes(StandardCharsets.UTF_8));
            }
        });

        server.createContext("/api/climb/stop", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                climb.cancelAll();
                climb.log("收到手动停止指令，正在安全中断所有并发爬塔角色...");
                sendResp(ex, 200, "application/json; charset=UTF-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            }
        });

        server.createContext("/api/climb/start", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws java.io.IOException {
                synchronized (climb) {
                    if (climb.running || st.running) {
                        sendResp(ex, 409, "application/json; charset=UTF-8", "{\"error\":\"busy\"}".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    final Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                    final int ascension = Math.max(0, Math.min(20, parseIntOr(q, "ascension", 0)));
                    final int targetAct = Math.max(1, Math.min(4, parseIntOr(q, "targetAct", 3)));
                    final long budget = Math.max(1000L, Math.min(20000L, parseIntOr(q, "budget", 3000)));
                    final String seedStr = q.get("seed");
                    long parsedSeed = System.currentTimeMillis() % 10000000L;
                    if (seedStr != null && !seedStr.trim().isEmpty()) {
                        try { parsedSeed = Long.parseLong(seedStr.trim()); } catch (Throwable ignored) {}
                    }
                    final long baseSeed = parsedSeed;
                    final String profileMode = q.get("profile") != null ? q.get("profile") : "new";
                    final Profile prof = "old".equals(profileMode)
                            ? new Profile("OLD_Homogeneous_Defensive", false, new int[]{0, 0, 0, 0}, 35, 260, 1200, 0, 0)
                            : new Profile("NEW_Heterogeneous_4Core", true, new int[]{0, 0, 1, 2}, -1, -1, -1, -1, -1);

                    // 解析 tasks=IRONCLAD:3,THE_SILENT:2,DEFECT:2,WATCHER:1（兼容旧参数 character + runs）
                    final Map<String, Integer> taskMap = new java.util.LinkedHashMap<String, Integer>();
                    String tasksParam = q.get("tasks");
                    if (tasksParam != null && !tasksParam.trim().isEmpty()) {
                        for (String item : tasksParam.split(",")) {
                            String[] kv = item.split(":");
                            if (kv.length >= 1) {
                                String ch = kv[0].trim();
                                int cnt = kv.length >= 2 ? Math.max(1, Math.min(20, parseIntOr(Collections.singletonMap("n", kv[1]), "n", 1))) : 1;
                                if (climb.slots.containsKey(ch)) taskMap.put(ch, Integer.valueOf(cnt));
                            }
                        }
                    } else {
                        String ch = q.get("character") != null ? q.get("character") : "IRONCLAD";
                        int runs = Math.max(1, Math.min(20, parseIntOr(q, "runs", 1)));
                        if (climb.slots.containsKey(ch)) taskMap.put(ch, Integer.valueOf(runs));
                    }
                    if (taskMap.isEmpty()) taskMap.put("IRONCLAD", Integer.valueOf(1));

                    final int activeCount = taskMap.size();
                    final int coresPerChar = activeCount == 1 ? 4 : (activeCount == 2 ? 3 : 2);
                    climb.running = true;
                    climb.stopReq.set(false);
                    climb.batchStartMs = System.currentTimeMillis();
                    climb.activeCharsCount = activeCount;
                    climb.coresPerChar = coresPerChar;

                    for (SpireClimber.ClimbSlotState slot : climb.slots.values()) {
                        slot.activeInBatch = taskMap.containsKey(slot.character);
                        slot.batchWins = 0;
                        slot.batchDone = 0;
                        if (slot.activeInBatch) {
                            slot.running = true;
                            slot.runIndex = 0;
                            slot.runTotal = taskMap.get(slot.character).intValue();
                            slot.phaseText = "准备开爬...";
                        } else {
                            slot.running = false;
                        }
                    }

                    climb.log(String.format(Locale.US, "=== 启动多角色并发爬塔：%d 个角色同时运行（每角色 %d 核）· A%d · 目标第 %d 幕 ===",
                            activeCount, coresPerChar, ascension, targetAct));

                    Thread coord = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            List<Thread> workers = new ArrayList<Thread>();
                            int charIdx = 0;
                            for (final Map.Entry<String, Integer> entry : taskMap.entrySet()) {
                                final String ch = entry.getKey();
                                final int cnt = entry.getValue().intValue();
                                final long charSeedOffset = charIdx * 100003L;
                                charIdx++;
                                final SpireClimber.ClimbSlotState slot = climb.slots.get(ch);
                                Thread wt = new Thread(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            for (int r = 0; r < cnt; r++) {
                                                if (climb.stopReq.get()) break;
                                                SpireClimber.runSingleClimb(climb, slot, ch, ascension, targetAct,
                                                        baseSeed + charSeedOffset + r * 7919L, budget, prof, r + 1, cnt, coresPerChar);
                                            }
                                        } finally {
                                            slot.activeCtrl.set(null);
                                            slot.running = false;
                                        }
                                    }
                                }, "Climb-" + ch);
                                wt.setDaemon(true);
                                wt.start();
                                workers.add(wt);
                            }
                            try {
                                for (Thread wt : workers) {
                                    try { wt.join(); } catch (InterruptedException ignored) {}
                                }
                            } finally {
                                climb.lastBatchElapsedMs = System.currentTimeMillis() - climb.batchStartMs;
                                climb.running = false;
                                climb.log(climb.stopReq.get() ? "多角色并发爬塔已停止。" : "=== 全部角色爬塔任务完成！ ===");
                            }
                        }
                    }, "MultiClimbCoordinator");
                    coord.setDaemon(true);
                    coord.start();
                }
                sendResp(ex, 200, "application/json; charset=UTF-8", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            }
        });

        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println("Web Dashboard listening on http://127.0.0.1:" + port + "/");
        Thread.sleep(Long.MAX_VALUE);
    }

    private static void appendStringArray(StringBuilder sb, List<String> list) {
        sb.append('[');
        synchronized (list) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(jsonEsc(list.get(i))).append('"');
            }
        }
        sb.append(']');
    }

    private static void appendFloorsJson(StringBuilder sb, List<SpireClimber.ClimbFloor> floors) {
        sb.append('[');
        synchronized (floors) {
            for (int i = 0; i < floors.size(); i++) {
                SpireClimber.ClimbFloor f = floors.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"floor\":").append(f.floor)
                  .append(",\"act\":").append(f.act)
                  .append(",\"roomType\":\"").append(jsonEsc(f.roomType)).append('"')
                  .append(",\"encounter\":\"").append(jsonEsc(f.encounter)).append('"')
                  .append(",\"status\":\"").append(jsonEsc(f.status)).append('"')
                  .append(",\"hpBefore\":").append(f.hpBefore)
                  .append(",\"hpAfter\":").append(f.hpAfter)
                  .append(",\"maxHp\":").append(f.maxHp)
                  .append(",\"hpLoss\":").append(f.hpLoss)
                  .append(",\"potionsUsed\":").append(f.potionsUsed)
                  .append(",\"turns\":").append(f.turns)
                  .append(",\"nodes\":").append(f.nodes)
                  .append(",\"nps\":").append(f.nps)
                  .append(",\"wallMs\":").append(f.wallMs)
                  .append(",\"styleLabel\":\"").append(jsonEsc(f.styleLabel)).append('"')
                  .append(",\"rewardNote\":\"").append(jsonEsc(f.rewardNote)).append("\"}");
            }
        }
        sb.append(']');
    }

    private static void appendLogsJson(StringBuilder sb, List<LogLine> logs) {
        sb.append('[');
        synchronized (logs) {
            for (int i = 0; i < logs.size(); i++) {
                LogLine l = logs.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"ts\":\"").append(jsonEsc(l.ts)).append("\",\"msg\":\"").append(jsonEsc(l.msg)).append("\"}");
            }
        }
        sb.append(']');
    }

    private static String buildRunDetailJson(SpireClimber.ClimbRunSummary h) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append("{\"runId\":\"").append(jsonEsc(h.runId)).append('"')
          .append(",\"character\":\"").append(jsonEsc(h.character)).append('"')
          .append(",\"ascension\":").append(h.ascension)
          .append(",\"targetAct\":").append(h.targetAct)
          .append(",\"seed\":").append(h.seed)
          .append(",\"victory\":").append(h.victory)
          .append(",\"reachedFloor\":").append(h.reachedFloor)
          .append(",\"totalFloors\":").append(h.totalFloors)
          .append(",\"endReason\":\"").append(jsonEsc(h.endReason)).append('"')
          .append(",\"finalHp\":").append(h.finalHp)
          .append(",\"maxHp\":").append(h.maxHp)
          .append(",\"combatsWon\":").append(h.combatsWon)
          .append(",\"deckSize\":").append(h.deckSize)
          .append(",\"relicCount\":").append(h.relicCount)
          .append(",\"avgNps\":").append(h.avgNps)
          .append(",\"totalWallMs\":").append(h.totalWallMs)
          .append(",\"deck\":"); appendStringArray(sb, h.finalDeck);
        sb.append(",\"relics\":"); appendStringArray(sb, h.finalRelics);
        sb.append(",\"potions\":"); appendStringArray(sb, h.finalPotions);
        sb.append(",\"floors\":"); appendFloorsJson(sb, h.floorsSnapshot);
        sb.append(",\"logs\":"); appendLogsJson(sb, h.logsSnapshot);
        sb.append('}');
        return sb.toString();
    }

    private static String buildMultiClimbJson(SpireClimber.MultiClimbState m) {
        StringBuilder sb = new StringBuilder(16384);
        long batchElapsed = m.running ? (System.currentTimeMillis() - m.batchStartMs) : m.lastBatchElapsedMs;
        sb.append('{');
        sb.append("\"running\":").append(m.running).append(',');
        sb.append("\"activeCharsCount\":").append(m.activeCharsCount).append(',');
        sb.append("\"coresPerChar\":").append(m.coresPerChar).append(',');
        sb.append("\"elapsedMs\":").append(Math.max(0L, batchElapsed)).append(',');
        sb.append("\"slots\":{");
        int si = 0;
        for (Map.Entry<String, SpireClimber.ClimbSlotState> e : m.slots.entrySet()) {
            if (si++ > 0) sb.append(',');
            SpireClimber.ClimbSlotState c = e.getValue();
            long el = c.running ? (System.currentTimeMillis() - c.startMs) : c.lastElapsedMs;
            sb.append('"').append(jsonEsc(e.getKey())).append("\":{");
            sb.append("\"character\":\"").append(jsonEsc(c.character)).append("\",");
            sb.append("\"running\":").append(c.running).append(',');
            sb.append("\"activeInBatch\":").append(c.activeInBatch).append(',');
            sb.append("\"ascension\":").append(c.ascension).append(',');
            sb.append("\"targetAct\":").append(c.targetAct).append(',');
            sb.append("\"seed\":").append(c.seed).append(',');
            sb.append("\"runIndex\":").append(c.runIndex).append(',');
            sb.append("\"runTotal\":").append(c.runTotal).append(',');
            sb.append("\"batchWins\":").append(c.batchWins).append(',');
            sb.append("\"batchDone\":").append(c.batchDone).append(',');
            sb.append("\"currentFloor\":").append(c.currentFloor).append(',');
            sb.append("\"totalFloors\":").append(c.totalFloors).append(',');
            sb.append("\"currentAct\":").append(c.currentAct).append(',');
            sb.append("\"hp\":").append(c.hp).append(',');
            sb.append("\"maxHp\":").append(c.maxHp).append(',');
            sb.append("\"gold\":").append(c.gold).append(',');
            sb.append("\"energyMaster\":").append(c.energyMaster).append(',');
            sb.append("\"potionSlots\":").append(c.potionSlots).append(',');
            sb.append("\"elapsedMs\":").append(Math.max(0L, el)).append(',');
            sb.append("\"phaseText\":\"").append(jsonEsc(c.phaseText)).append("\",");
            sb.append("\"deck\":"); appendStringArray(sb, c.deck); sb.append(',');
            sb.append("\"relics\":"); appendStringArray(sb, c.relics); sb.append(',');
            sb.append("\"potions\":"); appendStringArray(sb, c.potions); sb.append(',');
            sb.append("\"floors\":"); appendFloorsJson(sb, c.floors); sb.append(',');
            sb.append("\"logs\":"); appendLogsJson(sb, c.logs);
            sb.append('}');
        }
        sb.append("},\"history\":[");
        synchronized (m.history) {
            for (int i = 0; i < m.history.size(); i++) {
                SpireClimber.ClimbRunSummary h = m.history.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"runId\":\"").append(jsonEsc(h.runId)).append('"')
                  .append(",\"character\":\"").append(jsonEsc(h.character)).append('"')
                  .append(",\"ascension\":").append(h.ascension)
                  .append(",\"targetAct\":").append(h.targetAct)
                  .append(",\"seed\":").append(h.seed)
                  .append(",\"victory\":").append(h.victory)
                  .append(",\"reachedFloor\":").append(h.reachedFloor)
                  .append(",\"totalFloors\":").append(h.totalFloors)
                  .append(",\"endReason\":\"").append(jsonEsc(h.endReason)).append('"')
                  .append(",\"finalHp\":").append(h.finalHp)
                  .append(",\"maxHp\":").append(h.maxHp)
                  .append(",\"combatsWon\":").append(h.combatsWon)
                  .append(",\"deckSize\":").append(h.deckSize)
                  .append(",\"relicCount\":").append(h.relicCount)
                  .append(",\"avgNps\":").append(h.avgNps)
                  .append(",\"totalWallMs\":").append(h.totalWallMs).append('}');
            }
        }
        sb.append("],\"cardStats\":");
        appendCardStatsJson(sb, m.history);
        sb.append(",\"globalLogs\":");
        appendLogsJson(sb, m.globalLogs);
        sb.append('}');
        return sb.toString();
    }

    private static final Set<String> STARTER_CARD_ZH = new HashSet<String>(Arrays.asList(
            "打击", "防御", "痛击", "生存者", "中和", "电击", "双重释放", "暴怒", "警惕", "进阶之灾",
            "Strike_R", "Strike_G", "Strike_B", "Strike_P", "Defend_R", "Defend_G", "Defend_B", "Defend_P", "AscendersBane"
    ));

    private static void appendCardStatsJson(StringBuilder sb, List<SpireClimber.ClimbRunSummary> history) {
        Map<String, Integer> charTotals = new HashMap<String, Integer>();
        // key = character + "|" + baseCardName -> [runsWithCard, winsWithCard, sumFloor, totalCopies]
        Map<String, int[]> stats = new HashMap<String, int[]>();
        synchronized (history) {
            for (SpireClimber.ClimbRunSummary h : history) {
                Integer ct = charTotals.get(h.character);
                charTotals.put(h.character, Integer.valueOf(ct == null ? 1 : ct.intValue() + 1));
                if (h.finalDeck == null) continue;
                Map<String, Integer> copiesInRun = new HashMap<String, Integer>();
                for (String c : h.finalDeck) {
                    if (c == null || c.isEmpty()) continue;
                    String base = c.endsWith("+") ? c.substring(0, c.length() - 1) : c;
                    if (STARTER_CARD_ZH.contains(base)) continue;
                    Integer prev = copiesInRun.get(base);
                    copiesInRun.put(base, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                }
                for (Map.Entry<String, Integer> e : copiesInRun.entrySet()) {
                    String key = h.character + "|" + e.getKey();
                    int[] arr = stats.get(key);
                    if (arr == null) { arr = new int[4]; stats.put(key, arr); }
                    arr[0]++;
                    if (h.victory) arr[1]++;
                    arr[2] += h.reachedFloor;
                    arr[3] += e.getValue().intValue();
                }
            }
        }
        sb.append('[');
        int idx = 0;
        for (Map.Entry<String, int[]> e : stats.entrySet()) {
            int sep = e.getKey().indexOf('|');
            String ch = e.getKey().substring(0, sep);
            String card = e.getKey().substring(sep + 1);
            int[] arr = e.getValue();
            int totalCh = charTotals.containsKey(ch) ? charTotals.get(ch).intValue() : 1;
            double pickRate = 100.0 * arr[0] / Math.max(1, totalCh);
            double winRate = 100.0 * arr[1] / Math.max(1, arr[0]);
            double avgFloor = (double) arr[2] / Math.max(1, arr[0]);
            double avgCopies = (double) arr[3] / Math.max(1, arr[0]);
            if (idx++ > 0) sb.append(',');
            sb.append(String.format(Locale.US,
                    "{\"character\":\"%s\",\"card\":\"%s\",\"runs\":%d,\"charRuns\":%d,\"wins\":%d,\"pickRate\":%.1f,\"winRate\":%.1f,\"avgFloor\":%.1f,\"avgCopies\":%.2f}",
                    jsonEsc(ch), jsonEsc(card), arr[0], totalCh, arr[1], pickRate, winRate, avgFloor, avgCopies));
        }
        sb.append(']');
    }
}
