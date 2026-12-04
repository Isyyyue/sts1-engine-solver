import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import sts1solver.parallel.WorkerExchange;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 离线无头多角色并发整局爬塔模拟器（Act 1 -> Act 3，可选含 Act 4 腐化之心）。
 *
 * <p>直接读取 {@code desktop-1.0.jar} 官方简体中文（{@code localization/zhs/*.json}）词典，
 * 支持同时勾选多个角色并各自设置连爬局数，多角色并发实时运行并独立展示进度与血量曲线。
 */
public final class SpireClimber {

    public static final String[] ALL_CHARS = {"IRONCLAD", "THE_SILENT", "DEFECT", "WATCHER"};

    // ==================== 官方简体中文词典（直接解析 desktop-1.0.jar/localization/zhs） ====================
    private static final Map<String, String> ZH_CARDS = new HashMap<String, String>();
    private static final Map<String, String> ZH_RELICS = new HashMap<String, String>();
    private static final Map<String, String> ZH_POTIONS = new HashMap<String, String>();
    private static final Map<String, String> ZH_MONSTERS = new HashMap<String, String>();
    private static volatile boolean zhLoaded;

    public static synchronized void ensureZhLoaded() {
        if (zhLoaded) return;
        loadZhMap("localization/zhs/cards.json", ZH_CARDS);
        loadZhMap("localization/zhs/relics.json", ZH_RELICS);
        loadZhMap("localization/zhs/potions.json", ZH_POTIONS);
        loadZhMap("localization/zhs/monsters.json", ZH_MONSTERS);
        zhLoaded = true;
    }

    private static void loadZhMap(String resPath, Map<String, String> dst) {
        try {
            InputStream in = SpireClimber.class.getClassLoader().getResourceAsStream(resPath);
            if (in == null) return;
            InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8);
            try {
                JsonElement root = new JsonParser().parse(reader);
                if (root != null && root.isJsonObject()) {
                    JsonObject obj = root.getAsJsonObject();
                    for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                        if (e.getValue() != null && e.getValue().isJsonObject()) {
                            JsonElement nameEl = e.getValue().getAsJsonObject().get("NAME");
                            if (nameEl != null && !nameEl.isJsonNull()) {
                                dst.put(e.getKey(), nameEl.getAsString());
                            }
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String zhCard(String spec) {
        if (spec == null) return "";
        ensureZhLoaded();
        boolean upg = spec.endsWith("+");
        String id = upg ? spec.substring(0, spec.length() - 1) : spec;
        String zh = ZH_CARDS.get(id);
        if (zh == null || zh.isEmpty()) zh = id;
        return upg ? (zh + "+") : zh;
    }

    public static String zhRelic(String id) {
        if (id == null) return "";
        ensureZhLoaded();
        String zh = ZH_RELICS.get(id);
        return (zh != null && !zh.isEmpty()) ? zh : id;
    }

    public static String zhPotion(String id) {
        if (id == null) return "";
        ensureZhLoaded();
        String zh = ZH_POTIONS.get(id);
        return (zh != null && !zh.isEmpty()) ? zh : id;
    }

    public static String zhChar(String ch) {
        if ("IRONCLAD".equals(ch)) return "铁甲战士";
        if ("THE_SILENT".equals(ch)) return "静默猎手";
        if ("DEFECT".equals(ch)) return "故障机器人";
        if ("WATCHER".equals(ch)) return "观者";
        return ch;
    }

    public static final class ClimbFloor {
        public final int floor;
        public final int act;
        public final String roomType; // MONSTER, ELITE, BOSS, REST, SHOP, TREASURE
        public final String encounter;
        public volatile String status = "RUNNING"; // RUNNING, WIN, DEAD, REST, SHOP, RELIC
        public volatile int hpBefore, hpAfter, maxHp;
        public volatile int hpLoss, potionsUsed, turns, nodes, bestWorker = -1;
        public volatile long nps, wallMs;
        public volatile String styleLabel = "-";
        public volatile String rewardNote = "";

        ClimbFloor(int floor, int act, String roomType, String encounter, int hpBefore, int maxHp) {
            this.floor = floor;
            this.act = act;
            this.roomType = roomType;
            this.encounter = encounter;
            this.hpBefore = hpBefore;
            this.hpAfter = hpBefore;
            this.maxHp = maxHp;
        }
    }

    public static final class ClimbRunSummary {
        public final String runId;
        public final String character;
        public final int ascension;
        public final int targetAct;
        public final long seed;
        public final boolean victory;
        public final int reachedFloor;
        public final int totalFloors;
        public final String endReason;
        public final int finalHp;
        public final int maxHp;
        public final int combatsWon;
        public final int deckSize;
        public final int relicCount;
        public final long avgNps;
        public final long totalWallMs;
        public final List<String> finalDeck;
        public final List<String> finalRelics;
        public final List<String> finalPotions;
        public final List<ClimbFloor> floorsSnapshot;
        public final List<MultiCharBench.LogLine> logsSnapshot;

        ClimbRunSummary(String runId, String character, int ascension, int targetAct, long seed,
                        boolean victory, int reachedFloor, int totalFloors, String endReason,
                        int finalHp, int maxHp, int combatsWon, int deckSize, int relicCount,
                        long avgNps, long totalWallMs,
                        List<String> finalDeck, List<String> finalRelics, List<String> finalPotions,
                        List<ClimbFloor> floorsSnapshot, List<MultiCharBench.LogLine> logsSnapshot) {
            this.runId = runId;
            this.character = character;
            this.ascension = ascension;
            this.targetAct = targetAct;
            this.seed = seed;
            this.victory = victory;
            this.reachedFloor = reachedFloor;
            this.totalFloors = totalFloors;
            this.endReason = endReason;
            this.finalHp = finalHp;
            this.maxHp = maxHp;
            this.combatsWon = combatsWon;
            this.deckSize = deckSize;
            this.relicCount = relicCount;
            this.avgNps = avgNps;
            this.totalWallMs = totalWallMs;
            this.finalDeck = finalDeck;
            this.finalRelics = finalRelics;
            this.finalPotions = finalPotions;
            this.floorsSnapshot = floorsSnapshot;
            this.logsSnapshot = logsSnapshot;
        }
    }

    /** 单个角色通道的实时状态（4 个职业各自独立一条通道，可同时并发运行与观测！） */
    public static final class ClimbSlotState {
        public final String character;
        public volatile boolean running;
        public volatile boolean activeInBatch;
        public volatile int ascension = 0;
        public volatile int targetAct = 3;
        public volatile long seed = 0L;
        public volatile int runIndex, runTotal;
        public volatile int batchWins, batchDone;
        public volatile int currentFloor, totalFloors, currentAct;
        public volatile int hp, maxHp, gold, energyMaster, potionSlots;
        public volatile long startMs, lastElapsedMs;
        public volatile String phaseText = "待命中";
        public final List<String> deck = Collections.synchronizedList(new ArrayList<String>());       // 已转官方中文名
        public final List<String> relics = Collections.synchronizedList(new ArrayList<String>());     // 已转官方中文名
        public final List<String> potions = Collections.synchronizedList(new ArrayList<String>());    // 已转官方中文名
        public final List<ClimbFloor> floors = Collections.synchronizedList(new ArrayList<ClimbFloor>());
        public final List<MultiCharBench.LogLine> logs = Collections.synchronizedList(new ArrayList<MultiCharBench.LogLine>());
        public final AtomicReference<WorkerExchange.SharedControl> activeCtrl =
                new AtomicReference<WorkerExchange.SharedControl>();

        public ClimbSlotState(String character) {
            this.character = character;
        }

        public void log(String msg) {
            logs.add(new MultiCharBench.LogLine(msg));
            while (logs.size() > 140) logs.remove(0);
        }
    }

    /** 多角色并发爬塔总控状态。 */
    public static final class MultiClimbState {
        public volatile boolean running;
        public volatile long batchStartMs, lastBatchElapsedMs;
        public volatile int activeCharsCount;
        public volatile int coresPerChar = 4;
        public final AtomicBoolean stopReq = new AtomicBoolean(false);
        public final Map<String, ClimbSlotState> slots = new LinkedHashMap<String, ClimbSlotState>();
        public final List<ClimbRunSummary> history = Collections.synchronizedList(new ArrayList<ClimbRunSummary>());
        public final List<MultiCharBench.LogLine> globalLogs = Collections.synchronizedList(new ArrayList<MultiCharBench.LogLine>());

        public MultiClimbState() {
            for (String ch : ALL_CHARS) {
                slots.put(ch, new ClimbSlotState(ch));
            }
        }

        public void log(String msg) {
            globalLogs.add(new MultiCharBench.LogLine(msg));
            while (globalLogs.size() > 180) globalLogs.remove(0);
        }

        public void cancelAll() {
            stopReq.set(true);
            for (ClimbSlotState s : slots.values()) {
                WorkerExchange.SharedControl c = s.activeCtrl.get();
                if (c != null) c.cancelled.set(true);
            }
        }
    }

    private static final class EncounterDef {
        final String label;
        final String[] monsterClasses;
        EncounterDef(String label, String... monsterClasses) {
            this.label = label;
            this.monsterClasses = monsterClasses;
        }
    }

    // ==================== Act 1 ~ 4 真实怪物遭遇池（100% 官方中文名） ====================
    private static final EncounterDef[] ACT1_EASY = {
            new EncounterDef("邪教徒", "com.megacrit.cardcrawl.monsters.exordium.Cultist"),
            new EncounterDef("大颚虫", "com.megacrit.cardcrawl.monsters.exordium.JawWorm"),
            new EncounterDef("双虱虫", "com.megacrit.cardcrawl.monsters.exordium.LouseNormal",
                    "com.megacrit.cardcrawl.monsters.exordium.LouseDefensive"),
            new EncounterDef("双史莱姆", "com.megacrit.cardcrawl.monsters.exordium.AcidSlime_M",
                    "com.megacrit.cardcrawl.monsters.exordium.SpikeSlime_M")
    };
    private static final EncounterDef[] ACT1_HARD = {
            new EncounterDef("蓝奴隶贩子", "com.megacrit.cardcrawl.monsters.exordium.SlaverBlue"),
            new EncounterDef("红奴隶贩子", "com.megacrit.cardcrawl.monsters.exordium.SlaverRed"),
            new EncounterDef("双真菌兽", "com.megacrit.cardcrawl.monsters.exordium.FungiBeast",
                    "com.megacrit.cardcrawl.monsters.exordium.FungiBeast"),
            new EncounterDef("抢劫者", "com.megacrit.cardcrawl.monsters.exordium.Looter"),
            new EncounterDef("酸液史莱姆（大）", "com.megacrit.cardcrawl.monsters.exordium.AcidSlime_L"),
            new EncounterDef("塔底恶徒组", "com.megacrit.cardcrawl.monsters.exordium.LouseNormal",
                    "com.megacrit.cardcrawl.monsters.exordium.SlaverBlue")
    };
    private static final EncounterDef[] ACT1_ELITE = {
            new EncounterDef("地精大块头", "com.megacrit.cardcrawl.monsters.exordium.GremlinNob"),
            new EncounterDef("乐加维林", "com.megacrit.cardcrawl.monsters.exordium.Lagavulin"),
            new EncounterDef("三哨卫", "com.megacrit.cardcrawl.monsters.exordium.Sentry",
                    "com.megacrit.cardcrawl.monsters.exordium.Sentry",
                    "com.megacrit.cardcrawl.monsters.exordium.Sentry")
    };
    private static final EncounterDef[] ACT1_BOSS = {
            new EncounterDef("守护者", "com.megacrit.cardcrawl.monsters.exordium.TheGuardian"),
            new EncounterDef("六火亡魂", "com.megacrit.cardcrawl.monsters.exordium.Hexaghost"),
            new EncounterDef("史莱姆老大", "com.megacrit.cardcrawl.monsters.exordium.SlimeBoss")
    };

    private static final EncounterDef[] ACT2_EASY = {
            new EncounterDef("球形防卫者", "com.megacrit.cardcrawl.monsters.city.SphericGuardian"),
            new EncounterDef("被选中者", "com.megacrit.cardcrawl.monsters.city.Chosen"),
            new EncounterDef("带壳寄生怪", "com.megacrit.cardcrawl.monsters.city.ShelledParasite"),
            new EncounterDef("三只异鸟", "com.megacrit.cardcrawl.monsters.city.Byrd",
                    "com.megacrit.cardcrawl.monsters.city.Byrd",
                    "com.megacrit.cardcrawl.monsters.city.Byrd")
    };
    private static final EncounterDef[] ACT2_HARD = {
            new EncounterDef("蛇花", "com.megacrit.cardcrawl.monsters.city.SnakePlant"),
            new EncounterDef("异蛇", "com.megacrit.cardcrawl.monsters.city.Snecko"),
            new EncounterDef("百夫长与神秘学家", "com.megacrit.cardcrawl.monsters.city.Centurion",
                    "com.megacrit.cardcrawl.monsters.city.Healer"),
            new EncounterDef("被选中者与异鸟", "com.megacrit.cardcrawl.monsters.city.Chosen",
                    "com.megacrit.cardcrawl.monsters.city.Byrd"),
            new EncounterDef("邪教徒与被选中者", "com.megacrit.cardcrawl.monsters.exordium.Cultist",
                    "com.megacrit.cardcrawl.monsters.city.Chosen")
    };
    private static final EncounterDef[] ACT2_ELITE = {
            new EncounterDef("扎人的书", "com.megacrit.cardcrawl.monsters.city.BookOfStabbing"),
            new EncounterDef("地精首领",
                    "com.megacrit.cardcrawl.monsters.exordium.GremlinFat",
                    "com.megacrit.cardcrawl.monsters.exordium.GremlinWarrior",
                    "com.megacrit.cardcrawl.monsters.city.GremlinLeader"),
            new EncounterDef("奴隶贩子三人组", "com.megacrit.cardcrawl.monsters.exordium.SlaverBlue",
                    "com.megacrit.cardcrawl.monsters.city.Taskmaster",
                    "com.megacrit.cardcrawl.monsters.exordium.SlaverRed")
    };
    private static final EncounterDef[] ACT2_BOSS = {
            new EncounterDef("铜制机械人偶", "com.megacrit.cardcrawl.monsters.city.BronzeAutomaton"),
            new EncounterDef("收藏家", "com.megacrit.cardcrawl.monsters.city.TheCollector"),
            new EncounterDef("第一勇士", "com.megacrit.cardcrawl.monsters.city.Champ")
    };

    private static final EncounterDef[] ACT3_EASY = {
            new EncounterDef("圆球行者", "com.megacrit.cardcrawl.monsters.beyond.OrbWalker"),
            new EncounterDef("三只小黑", "com.megacrit.cardcrawl.monsters.beyond.Darkling",
                    "com.megacrit.cardcrawl.monsters.beyond.Darkling",
                    "com.megacrit.cardcrawl.monsters.beyond.Darkling"),
            new EncounterDef("三几何体", "com.megacrit.cardcrawl.monsters.beyond.Spiker",
                    "com.megacrit.cardcrawl.monsters.beyond.Repulsor",
                    "com.megacrit.cardcrawl.monsters.beyond.Exploder")
    };
    private static final EncounterDef[] ACT3_HARD = {
            new EncounterDef("尖塔生长物", "com.megacrit.cardcrawl.monsters.beyond.SpireGrowth"),
            new EncounterDef("大嘴", "com.megacrit.cardcrawl.monsters.beyond.Maw"),
            new EncounterDef("瞬息万变", "com.megacrit.cardcrawl.monsters.beyond.WrithingMass"),
            new EncounterDef("双圆球行者", "com.megacrit.cardcrawl.monsters.beyond.OrbWalker",
                    "com.megacrit.cardcrawl.monsters.beyond.OrbWalker"),
            new EncounterDef("四几何体", "com.megacrit.cardcrawl.monsters.beyond.Spiker",
                    "com.megacrit.cardcrawl.monsters.beyond.Exploder",
                    "com.megacrit.cardcrawl.monsters.beyond.Repulsor",
                    "com.megacrit.cardcrawl.monsters.beyond.Spiker")
    };
    private static final EncounterDef[] ACT3_ELITE = {
            new EncounterDef("巨型头颅", "com.megacrit.cardcrawl.monsters.beyond.GiantHead"),
            new EncounterDef("天罚", "com.megacrit.cardcrawl.monsters.beyond.Nemesis"),
            new EncounterDef("拜蛇术士", "com.megacrit.cardcrawl.monsters.beyond.Reptomancer")
    };
    private static final EncounterDef[] ACT3_BOSS = {
            new EncounterDef("觉醒者", "com.megacrit.cardcrawl.monsters.beyond.AwakenedOne"),
            new EncounterDef("时间吞噬者", "com.megacrit.cardcrawl.monsters.beyond.TimeEater"),
            new EncounterDef("八体与甜圈", "com.megacrit.cardcrawl.monsters.beyond.Deca",
                    "com.megacrit.cardcrawl.monsters.beyond.Donu")
    };

    private static final EncounterDef ACT4_ELITE = new EncounterDef("尖塔之盾与矛",
            "com.megacrit.cardcrawl.monsters.ending.SpireShield",
            "com.megacrit.cardcrawl.monsters.ending.SpireSpear");
    private static final EncounterDef ACT4_BOSS = new EncounterDef("腐化之心",
            "com.megacrit.cardcrawl.monsters.ending.CorruptHeart");

    // ==================== 职业选牌评分池（真实 STS1 Card ID，展示时自动查官方中文词典） ====================
    private static final Map<String, String[]> CARD_POOL = new HashMap<String, String[]>();
    private static final Map<String, Integer> CARD_TIER = new HashMap<String, Integer>();
    private static final String[] COMMON_RELICS = {
            "Vajra", "Anchor", "Bag of Preparation", "Lantern", "Orichalcum",
            "Oddly Smooth Stone", "Pen Nib", "Akabeko", "Bag of Marbles", "Bronze Scales"
    };
    private static final String[] RARE_RELICS = {
            "HornCleat", "Meat on the Bone", "Thread and Needle", "Kunai", "Shuriken",
            "Ornamental Fan", "Incense Burner", "FossilizedHelix", "Torii", "TungstenRod"
    };
    private static final String[] BOSS_ENERGY_RELICS = {
            "Coffee Dripper", "Cursed Key", "Fusion Hammer", "SlaversCollar", "Sozu", "Philosopher's Stone"
    };
    private static final String[] POTION_POOL = {
            "Fire Potion", "Strength Potion", "Dexterity Potion", "Block Potion", "Swift Potion",
            "Weak Potion", "FearPotion", "Energy Potion", "Regen Potion", "PowerPotion",
            "AttackPotion", "SkillPotion", "Explosive Potion", "LiquidBronze", "Ancient Potion"
    };

    static {
        putPool("IRONCLAD", new String[]{
                "Shrug It Off", "Pommel Strike", "Twin Strike", "Anger", "Cleave", "Armaments",
                "Battle Trance", "Flame Barrier", "Shockwave", "Uppercut", "Disarm", "Inflame",
                "Feel No Pain", "Dark Embrace", "Metallicize", "Power Through", "Second Wind",
                "Burning Pact", "Spot Weakness", "Heavy Blade", "Whirlwind", "Body Slam",
                "Carnage", "Hemokinesis",
                "Offering", "Impervious", "Demon Form", "Corruption", "Limit Break", "Reaper", "Feed", "Bludgeon"
        });
        putPool("THE_SILENT", new String[]{
                "Blade Dance", "Acrobatics", "Backflip", "Dagger Throw", "Deadly Poison", "PiercingWail",
                "Cloak And Dagger", "Prepared", "Dash", "Footwork", "Leg Sweep", "Accuracy",
                "Well Laid Plans", "Noxious Fumes", "Catalyst", "Bouncing Flask", "Crippling Poison",
                "Backstab", "Calculated Gamble", "Blur", "Phantasmal Killer", "Predator", "Burst",
                "Adrenaline", "After Image", "Wraith Form v2", "Malaise", "Corpse Explosion", "Glass Knife", "A Thousand Cuts"
        });
        putPool("DEFECT", new String[]{
                "Ball Lightning", "Cold Snap", "Coolheaded", "Compile Driver", "Conserve Battery", "Leap",
                "Hologram", "Redo", "Beam Cell", "Glacier", "Defragment", "Capacitor", "Loop",
                "Self Repair", "Doom and Gloom", "Auto Shields", "Chill", "Darkness", "Skim",
                "Genetic Algorithm", "Undo", "Biased Cognition", "Core Surge", "Echo Form",
                "Seek", "Electrodynamics", "Multi-Cast", "Buffer", "Fission", "Creative AI"
        });
        putPool("WATCHER", new String[]{
                "CutThroughFate", "EmptyFist", "EmptyBody", "BowlingBash", "CrushJoints", "FlurryOfBlows",
                "Halt", "Protect", "ThirdEye", "ClearTheMind", "Crescendo", "Tantrum",
                "FearNoEvil", "InnerPeace", "EmptyMind", "TalkToTheHand", "MentalFortress", "Wallop",
                "Adaptation", "Wireheading", "WheelKick", "ReachHeaven", "DeceiveReality", "Sanctity",
                "Vault", "Scrawl", "LessonLearned", "Omniscience", "Ragnarok", "Blasphemy"
        });

        String[] sTier = {
                "Offering", "Impervious", "Corruption", "Feel No Pain", "Dark Embrace", "Shrug It Off",
                "Battle Trance", "Shockwave", "Disarm", "Inflame", "Demon Form", "Pommel Strike",
                "Carnage", "Hemokinesis", "Bludgeon", "Reaper", "Second Wind", "Flame Barrier",
                "Wraith Form v2", "Adrenaline", "Blade Dance", "Accuracy", "Cloak And Dagger",
                "Noxious Fumes", "Catalyst", "Phantasmal Killer", "Malaise", "Corpse Explosion",
                "Dash", "Footwork",
                "Biased Cognition", "Core Surge", "Defragment", "Glacier", "Seek",
                "Electrodynamics", "Coolheaded", "Ball Lightning", "Self Repair", "Loop",
                "Cold Snap", "Doom and Gloom", "Conserve Battery", "Undo", "Multi-Cast",
                "Tantrum", "Adaptation", "MentalFortress", "TalkToTheHand", "Vault", "Scrawl",
                "InnerPeace", "FearNoEvil", "EmptyMind", "Wallop", "CutThroughFate", "Eruption"
        };
        for (String id : sTier) CARD_TIER.put(id, Integer.valueOf(95));
        String[] aTier = {
                "Uppercut", "Power Through", "Feed", "Twin Strike", "Anger",
                "After Image", "Well Laid Plans", "Acrobatics", "PiercingWail", "Leg Sweep",
                "Deadly Poison", "Bouncing Flask", "Predator", "Glass Knife", "Backstab", "Backflip", "Venomology",
                "Echo Form", "Capacitor", "Hologram", "Compile Driver", "Buffer", "Darkness", "Hyperbeam",
                "EmptyFist", "WheelKick", "ThirdEye", "Halt", "CrushJoints", "Sanctity", "Wireheading"
        };
        for (String id : aTier) CARD_TIER.put(id, Integer.valueOf(78));
    }

    private static void putPool(String ch, String[] ids) {
        CARD_POOL.put(ch, ids);
    }

    private static int cardScore(String spec, int deckSize) {
        String id = spec.endsWith("+") ? spec.substring(0, spec.length() - 1) : spec;
        Integer s = CARD_TIER.get(id);
        int base = s != null ? s.intValue() : 58;
        if (spec.endsWith("+")) base += 12;
        if (deckSize >= 24) base -= 15;
        if (deckSize >= 30) base -= 25;
        return base;
    }

    private static List<String> starterDeck(String character, int ascension) {
        List<String> d = new ArrayList<String>();
        if ("IRONCLAD".equals(character)) {
            for (int i = 0; i < 5; i++) d.add("Strike_R");
            for (int i = 0; i < 4; i++) d.add("Defend_R");
            d.add("Bash");
        } else if ("THE_SILENT".equals(character)) {
            for (int i = 0; i < 5; i++) d.add("Strike_G");
            for (int i = 0; i < 5; i++) d.add("Defend_G");
            d.add("Survivor");
            d.add("Neutralize");
        } else if ("DEFECT".equals(character)) {
            for (int i = 0; i < 4; i++) d.add("Strike_B");
            for (int i = 0; i < 4; i++) d.add("Defend_B");
            d.add("Zap");
            d.add("Dualcast");
        } else {
            for (int i = 0; i < 4; i++) d.add("Strike_P");
            for (int i = 0; i < 4; i++) d.add("Defend_P");
            d.add("Eruption");
            d.add("Vigilance");
        }
        if (ascension >= 10) d.add("AscendersBane");
        return d;
    }

    private static int starterMaxHp(String character, int ascension) {
        int base = "IRONCLAD".equals(character) ? 80
                : ("THE_SILENT".equals(character) ? 70
                : ("DEFECT".equals(character) ? 75 : 72));
        if (ascension >= 14) base -= ("IRONCLAD".equals(character) ? 5 : 4);
        return base;
    }

    private static String starterRelic(String character) {
        if ("IRONCLAD".equals(character)) return "Burning Blood";
        if ("THE_SILENT".equals(character)) return "Ring of the Snake";
        if ("DEFECT".equals(character)) return "Cracked Core";
        return "PureWater";
    }

    private static List<String[]> buildActPlan(int act, int ascension, Random rng) {
        List<String[]> plan = new ArrayList<String[]>();
        if (act == 4) {
            plan.add(new String[]{"REST", "REST"});
            plan.add(new String[]{"SHOP", "SHOP"});
            plan.add(new String[]{"ELITE", "ACT4_ELITE"});
            plan.add(new String[]{"BOSS", "ACT4_BOSS"});
            return plan;
        }
        plan.add(new String[]{"MONSTER", "EASY"});
        plan.add(new String[]{"MONSTER", "EASY"});
        plan.add(new String[]{"MONSTER", "EASY"});
        plan.add(new String[]{"SHOP", "SHOP"});
        plan.add(new String[]{"MONSTER", "HARD"});
        plan.add(new String[]{"ELITE", "ELITE"});
        plan.add(new String[]{"REST", "REST"});
        plan.add(new String[]{"MONSTER", "HARD"});
        plan.add(new String[]{"TREASURE", "TREASURE"});
        plan.add(new String[]{"MONSTER", "HARD"});
        plan.add(new String[]{"ELITE", "ELITE"});
        plan.add(new String[]{"REST", "REST"});
        plan.add(new String[]{ascension >= 1 && rng.nextBoolean() ? "ELITE" : "MONSTER",
                ascension >= 1 ? "ELITE" : "HARD"});
        plan.add(new String[]{"SHOP", "SHOP"});
        plan.add(new String[]{"REST", "REST"});
        plan.add(new String[]{"BOSS", "BOSS"});
        if (act == 3 && ascension >= 20) plan.add(new String[]{"BOSS", "BOSS2"});
        return plan;
    }

    private static EncounterDef pickEncounter(int act, String tag, Random rng, Set<String> usedBosses) {
        if (act == 4) return "ACT4_ELITE".equals(tag) ? ACT4_ELITE : ACT4_BOSS;
        EncounterDef[] pool;
        if (act == 1) {
            pool = "EASY".equals(tag) ? ACT1_EASY : ("HARD".equals(tag) ? ACT1_HARD : ("ELITE".equals(tag) ? ACT1_ELITE : ACT1_BOSS));
        } else if (act == 2) {
            pool = "EASY".equals(tag) ? ACT2_EASY : ("HARD".equals(tag) ? ACT2_HARD : ("ELITE".equals(tag) ? ACT2_ELITE : ACT2_BOSS));
        } else {
            pool = "EASY".equals(tag) ? ACT3_EASY : ("HARD".equals(tag) ? ACT3_HARD : ("ELITE".equals(tag) ? ACT3_ELITE : ACT3_BOSS));
        }
        if ("BOSS".equals(tag) || "BOSS2".equals(tag)) {
            List<EncounterDef> cands = new ArrayList<EncounterDef>();
            for (EncounterDef e : pool) if (!usedBosses.contains(e.label)) cands.add(e);
            if (cands.isEmpty()) cands.addAll(Arrays.asList(pool));
            EncounterDef pick = cands.get(rng.nextInt(cands.size()));
            usedBosses.add(pick.label);
            return pick;
        }
        return pool[rng.nextInt(pool.length)];
    }

    private static String pickUniqueRelic(String[] pool, List<String> owned, Random rng) {
        List<String> cands = new ArrayList<String>();
        for (String r : pool) if (!owned.contains(r)) cands.add(r);
        return cands.isEmpty() ? null : cands.get(rng.nextInt(cands.size()));
    }

    private static String pickRandomPotion(String character, Random rng) {
        if ("DEFECT".equals(character) && rng.nextInt(5) == 0) return "FocusPotion";
        return POTION_POOL[rng.nextInt(POTION_POOL.length)];
    }

    private static boolean hasRelic(List<String> relics, String id) {
        return relics.contains(id);
    }

    private static int countEnergyRelics(List<String> relics) {
        int extra = 0;
        for (String r : BOSS_ENERGY_RELICS) {
            if (relics.contains(r) && !"SlaversCollar".equals(r)) extra++;
        }
        return extra;
    }

    private static final Set<String> ACT1_FRONTLOAD = new HashSet<String>(Arrays.asList(
            "Carnage", "Hemokinesis", "Bludgeon", "Pommel Strike", "Twin Strike", "Anger", "Uppercut",
            "Blade Dance", "Dash", "Predator", "Cloak And Dagger", "Noxious Fumes", "Deadly Poison", "Bouncing Flask", "Corpse Explosion",
            "Ball Lightning", "Cold Snap", "Doom and Gloom", "Compile Driver", "Electrodynamics",
            "Tantrum", "Wallop", "EmptyFist", "WheelKick", "CutThroughFate", "CrushJoints"
    ));
    private static final Set<String> SILENT_ACT1_DMG = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Dash", "Predator", "Cloak And Dagger", "Noxious Fumes", "Deadly Poison",
            "Bouncing Flask", "Corpse Explosion", "Accuracy", "Glass Knife", "Phantasmal Killer"
    ));
    private static final Set<String> SILENT_ZERO_DMG_SETUP = new HashSet<String>(Arrays.asList(
            "Acrobatics", "Well Laid Plans", "After Image", "Footwork", "Backflip", "Prepared", "Calculated Gamble", "Blur"
    ));
    private static final Set<String> SLOW_POWERS = new HashSet<String>(Arrays.asList(
            "Demon Form", "Corruption", "Dark Embrace", "Barricade", "Echo Form", "Capacitor", "Creative AI", "Wraith Form v2"
    ));
    /** 真正决定 A20 后半程通关的核心卡（基于 120 局 A20 真实卡牌胜率差精选，其余一律严格按阈值跳过保精简！） */
    private static final Set<String> ULTRA_CORE = new HashSet<String>(Arrays.asList(
            "Offering", "Impervious", "Corruption", "Feel No Pain", "Dark Embrace", "Shockwave", "Disarm",
            "Battle Trance", "Shrug It Off", "Inflame", "Reaper", "Second Wind", "Flame Barrier",
            "Adrenaline", "Wraith Form v2", "Malaise", "Blade Dance", "Accuracy", "Cloak And Dagger",
            "Phantasmal Killer", "Noxious Fumes", "Catalyst", "Corpse Explosion",
            "Biased Cognition", "Core Surge", "Defragment", "Glacier", "Seek", "Electrodynamics",
            "Coolheaded", "Loop", "Conserve Battery", "Ball Lightning", "Doom and Gloom", "Multi-Cast",
            "Adaptation", "MentalFortress", "TalkToTheHand", "Vault", "Scrawl", "Tantrum", "InnerPeace", "FearNoEvil", "EmptyMind"
    ));
    private static final Set<String> SILENT_POISON_SRC = new HashSet<String>(Arrays.asList(
            "Deadly Poison", "Noxious Fumes", "Bouncing Flask", "Crippling Poison", "Corpse Explosion"
    ));
    private static final Set<String> SILENT_SHIV_CORE = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Accuracy", "Cloak And Dagger", "After Image", "A Thousand Cuts", "Phantasmal Killer"
    ));
    private static final Set<String> DEFECT_ORB_CORE = new HashSet<String>(Arrays.asList(
            "Defragment", "Biased Cognition", "Loop", "Glacier", "Cold Snap", "Coolheaded",
            "Doom and Gloom", "Electrodynamics", "Multi-Cast", "Ball Lightning", "Conserve Battery"
    ));

    private static final Set<String> SILENT_SHIV_GEN = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Cloak And Dagger"
    ));
    private static final Set<String> DEFECT_FINISHER = new HashSet<String>(Arrays.asList(
            "Ball Lightning", "Doom and Gloom", "Electrodynamics", "Multi-Cast"
    ));

    private static int countDeckMatches(List<String> deck, Set<String> set) {
        int n = 0;
        for (String c : deck) {
            String cid = c.endsWith("+") ? c.substring(0, c.length() - 1) : c;
            if (set.contains(cid)) n++;
        }
        return n;
    }

    private static String pickRewardCard(String character, int act, boolean bossReward, List<String> deck, Random rng) {
        String[] pool = CARD_POOL.get(character);
        if (pool == null || pool.length == 0) return "跳过";
        int sz = deck.size();
        int extraAttacks = countDeckMatches(deck, ACT1_FRONTLOAD);
        int silentAct1Dmg = "THE_SILENT".equals(character) ? countDeckMatches(deck, SILENT_ACT1_DMG) : 0;
        int poisonSources = "THE_SILENT".equals(character) ? countDeckMatches(deck, SILENT_POISON_SRC) : 0;
        int shivGens = "THE_SILENT".equals(character) ? countDeckMatches(deck, SILENT_SHIV_GEN) : 0;
        int shivCards = "THE_SILENT".equals(character) ? countDeckMatches(deck, SILENT_SHIV_CORE) : 0;
        int orbCards = "DEFECT".equals(character) ? countDeckMatches(deck, DEFECT_ORB_CORE) : 0;
        int defectFinishers = "DEFECT".equals(character) ? countDeckMatches(deck, DEFECT_FINISHER) : 0;

        // 精简抓牌门槛：目标卡组控制在 16~20 张精炼体系构筑！
        int skipThreshold = sz <= 13 ? 65 : (sz <= 16 ? 78 : (sz <= 19 ? 88 : (sz <= 21 ? 96 : 108)));
        int upgChance = act == 1 ? 10 : (act == 2 ? 30 : 50);
        String best = null;
        int bestScore = skipThreshold;
        for (int i = 0; i < 3; i++) {
            String id = pool[rng.nextInt(pool.length)];
            int copies = 0;
            for (String c : deck) if (c.equals(id) || c.equals(id + "+")) copies++;
            boolean upg = bossReward || rng.nextInt(100) < upgChance;
            String spec = upg ? (id + "+") : id;
            int sc = cardScore(spec, Math.min(sz, 18));

            // 流派协同引擎（基于 120 局 A20 卡牌胜率差调优：补猎手前期可持续输出、控机器人慢速启动、剔除低胜率陷阱）
            boolean allowDuplicate = false;
            if ("THE_SILENT".equals(character)) {
                if (act == 1 && silentAct1Dmg < 3) {
                    if (SILENT_ACT1_DMG.contains(id)) sc += 32;
                    else if (SILENT_ZERO_DMG_SETUP.contains(id)) sc -= 32;
                }
                if ("Glass Knife".equals(id) && act >= 2) sc -= 18;
                if ("Catalyst".equals(id)) {
                    if (poisonSources == 0) sc -= 120;
                    else { sc += 30 + Math.min(2, poisonSources) * 10; allowDuplicate = true; }
                } else if ("Accuracy".equals(id)) {
                    if (shivGens == 0) sc -= 120; // 严禁无刀刃之舞/斗篷与匕首时白抓精准！
                    else { sc += 30 + Math.min(2, shivGens) * 10; allowDuplicate = true; }
                } else if (SILENT_POISON_SRC.contains(id) && poisonSources >= 1) {
                    sc += 20;
                }
                if (SILENT_SHIV_CORE.contains(id) && shivCards >= 1 && !"Accuracy".equals(id)) {
                    sc += 20;
                    if ("Blade Dance".equals(id) || "Cloak And Dagger".equals(id)) allowDuplicate = true;
                }
                if ("Wraith Form v2".equals(id) || "Footwork".equals(id) || "Adrenaline".equals(id)) {
                    allowDuplicate = true;
                }
            } else if ("DEFECT".equals(character)) {
                if ("Hyperbeam".equals(id) && orbCards >= 1) sc -= 120;
                if ("Echo Form".equals(id) && (act == 1 || copies >= 1)) sc -= 35;
                if ("Capacitor".equals(id) && (act == 1 || orbCards < 3 || copies >= 1)) sc -= 28;
                if ("Darkness".equals(id) && copies >= 1) sc -= 35;
                if (DEFECT_ORB_CORE.contains(id) && orbCards >= 1) {
                    sc += 16;
                    if ("Defragment".equals(id) || "Glacier".equals(id) || "Coolheaded".equals(id)
                            || "Biased Cognition".equals(id) || "Ball Lightning".equals(id)) {
                        allowDuplicate = true;
                    }
                }
                // 机器人至少保证 3 张以上高效输出球/电动力学/愁云惨淡/球状闪电/多重释放，杜绝打巨型头颅 12 回合拖死！
                if (DEFECT_FINISHER.contains(id) && defectFinishers < 3) {
                    sc += 28;
                }
                if ("Core Surge".equals(id) && countDeckMatches(deck, Collections.singleton("Biased Cognition")) > 0) {
                    sc += 26;
                }
            } else if ("IRONCLAD".equals(character)) {
                if ("Cleave".equals(id) || "Spot Weakness".equals(id)) sc -= 24;
            }

            sc -= copies * (allowDuplicate ? 14 : 30);
            if (ULTRA_CORE.contains(id) && copies == 0) sc += 14;

            // 第 1 幕打 6F 精英前如果连 2 张优质输出都没有，强力补前置输出，避免纯辅助牌撞死乐加维林/三哨卫！
            if (ACT1_FRONTLOAD.contains(id)) {
                if (act == 1 && extraAttacks < 2) sc += 36;
                else if (act == 1 && extraAttacks < 4 && copies == 0) sc += 18;
                else if (extraAttacks >= 4 && !allowDuplicate) sc -= 34;
            }
            if (act == 1 && SLOW_POWERS.contains(id)) sc -= (copies >= 1 ? 55 : 24);
            if (copies >= (allowDuplicate ? 3 : 2)) sc -= 45;
            if (sc > bestScore) { bestScore = sc; best = spec; }
        }
        if (best != null) {
            deck.add(best);
            return "抓牌「" + zhCard(best) + "」";
        }
        return "跳过选牌(保持精简)";
    }

    private static String handleCampfire(ClimbSlotState st, List<String> deck, List<String> relics) {
        boolean canRest = !hasRelic(relics, "Coffee Dripper");
        boolean canSmith = !hasRelic(relics, "Fusion Hammer");
        if (canRest && st.hp * 100 < st.maxHp * 58) {
            int heal = Math.max(1, (int) (st.maxHp * 0.30));
            int before = st.hp;
            st.hp = Math.min(st.maxHp, st.hp + heal);
            return "休息回血 +" + (st.hp - before) + " HP";
        }
        if (canSmith) {
            int bestIdx = -1, bestSc = -999;
            for (int i = 0; i < deck.size(); i++) {
                String c = deck.get(i);
                if (c.endsWith("+") || "AscendersBane".equals(c)) continue;
                int sc = cardScore(c, 15);
                if (c.startsWith("Strike_") || c.startsWith("Defend_")) sc -= 35;
                if (sc > bestSc) { bestSc = sc; bestIdx = i; }
            }
            if (bestIdx >= 0) {
                String oldC = deck.get(bestIdx);
                String upgC = oldC + "+";
                deck.set(bestIdx, upgC);
                return "锻造升级「" + zhCard(upgC) + "」";
            }
        }
        if (canRest) {
            int heal = Math.max(1, (int) (st.maxHp * 0.30));
            int before = st.hp;
            st.hp = Math.min(st.maxHp, st.hp + heal);
            return "休息回血 +" + (st.hp - before) + " HP";
        }
        return "跳过篝火";
    }

    private static String handleShop(ClimbSlotState st, String character, int act, List<String> deck,
                                     List<String> relics, List<String> potions, Random rng) {
        List<String> bought = new ArrayList<String>();
        // 1. 优先删牌（静默猎手第1幕输出不足3张时先删防御保伤害，其余先删打击再删防御，严格精简卡组！）
        if (st.gold >= 75) {
            boolean keepStrikesAct1 = "THE_SILENT".equals(character) && act == 1
                    && countDeckMatches(deck, SILENT_ACT1_DMG) < 3;
            String firstPref = keepStrikesAct1 ? "Defend_" : "Strike_";
            String secondPref = keepStrikesAct1 ? "Strike_" : "Defend_";
            int rmIdx = -1;
            for (int i = 0; i < deck.size(); i++) {
                if (deck.get(i).startsWith(firstPref)) { rmIdx = i; break; }
            }
            if (rmIdx < 0 && deck.size() > 14) {
                for (int i = 0; i < deck.size(); i++) {
                    if (deck.get(i).startsWith(secondPref)) { rmIdx = i; break; }
                }
            }
            if (rmIdx >= 0) {
                String rm = deck.remove(rmIdx);
                st.gold -= 75;
                bought.add("删牌「" + zhCard(rm) + "」");
            }
        }
        if (st.gold >= 160) {
            String rel = pickUniqueRelic(act >= 2 ? RARE_RELICS : COMMON_RELICS, relics, rng);
            if (rel != null) {
                relics.add(rel);
                st.gold -= 160;
                bought.add("买遗物「" + zhRelic(rel) + "」");
            }
        }
        // 仅当卡组精简（<=17张）时才在商店花钱买高分单卡，避免买杂牌稀释卡组！
        if (st.gold >= 85 && deck.size() <= 17) {
            String note = pickRewardCard(character, act, false, deck, rng);
            if (note.startsWith("抓牌")) {
                st.gold -= 85;
                bought.add("买牌" + note.substring(2));
            }
        }
        if (st.gold >= 55 && !hasRelic(relics, "Sozu") && potions.size() < st.potionSlots) {
            String pot = pickRandomPotion(character, rng);
            potions.add(pot);
            st.gold -= 55;
            bought.add("买药「" + zhPotion(pot) + "」");
        }
        return bought.isEmpty() ? "金币不足离开商店" : joinList(bought, " / ");
    }

    private static String joinList(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    /** 执行一局完整爬塔并写入对应角色通道 {@link ClimbSlotState} 与全局战绩 {@link MultiClimbState}。 */
    public static ClimbRunSummary runSingleClimb(MultiClimbState master, ClimbSlotState st,
                                                 String character, int ascension, int targetAct,
                                                 long seed, long baseBudgetMs, MultiCharBench.Profile profile,
                                                 int runIndex, int runTotal, int workerCount) {
        ensureZhLoaded();
        long tRun0 = System.currentTimeMillis();
        Random rng = new Random(seed);
        int maxHp = starterMaxHp(character, ascension);
        int hp = ascension >= 6 ? Math.max(1, (int) Math.ceil(maxHp * 0.90)) : maxHp;
        int potionSlots = ascension >= 11 ? 2 : 3;
        List<String> deck = starterDeck(character, ascension);
        List<String> relics = new ArrayList<String>();
        relics.add(starterRelic(character));
        List<String> potions = new ArrayList<String>();

        List<int[]> actFloorMeta = new ArrayList<int[]>();
        List<String[]> fullPlan = new ArrayList<String[]>();
        for (int act = 1; act <= targetAct; act++) {
            List<String[]> ap = buildActPlan(act, ascension, rng);
            for (String[] step : ap) {
                actFloorMeta.add(new int[]{act});
                fullPlan.add(step);
            }
        }

        st.ascension = ascension;
        st.targetAct = targetAct;
        st.seed = seed;
        st.runIndex = runIndex;
        st.runTotal = runTotal;
        st.currentFloor = 0;
        st.totalFloors = fullPlan.size();
        st.currentAct = 1;
        st.hp = hp;
        st.maxHp = maxHp;
        st.gold = 99;
        st.energyMaster = 3;
        st.potionSlots = potionSlots;
        st.startMs = tRun0;
        st.floors.clear();
        st.logs.clear();
        syncListsZh(st, deck, relics, potions);

        String startMsg = String.format(Locale.US, "[%s 第%d/%d局] 开爬 A%d · 目标第 %d 幕 (%d层) · 种子=%d (%d核)",
                zhChar(character), runIndex, runTotal, ascension, targetAct, fullPlan.size(), seed, workerCount);
        st.log(startMsg);
        master.log(startMsg);

        Set<String> usedBosses = new HashSet<String>();
        int combatsWon = 0;
        long sumNodes = 0L, sumCombatWall = 0L;
        boolean victory = true;
        String endReason = "通关第 " + targetAct + " 幕" + (targetAct == 4 ? "（碎心胜利！）" : "！");
        int reachedFloor = 0;

        for (int idx = 0; idx < fullPlan.size(); idx++) {
            if (master.stopReq.get()) {
                victory = false;
                endReason = "手动中断于 " + reachedFloor + " 层";
                break;
            }
            int floorNum = idx + 1;
            int act = actFloorMeta.get(idx)[0];
            String roomType = fullPlan.get(idx)[0];
            String poolTag = fullPlan.get(idx)[1];
            st.currentFloor = floorNum;
            st.currentAct = act;
            reachedFloor = floorNum;

            if (idx > 0 && act > actFloorMeta.get(idx - 1)[0]) {
                int heal = ascension >= 5 ? (int) Math.round((st.maxHp - st.hp) * 0.75) : (st.maxHp - st.hp);
                if (heal > 0) {
                    st.hp = Math.min(st.maxHp, st.hp + heal);
                    st.log("  [过幕休整] 进入第 " + act + " 幕，回复 +" + heal + " HP → " + st.hp + "/" + st.maxHp);
                }
            }

            if ("REST".equals(roomType)) {
                st.phaseText = String.format("第%d幕 · %d层 篝火休整", act, floorNum);
                ClimbFloor row = new ClimbFloor(floorNum, act, "REST", "篝火休息处", st.hp, st.maxHp);
                st.floors.add(row);
                String note = handleCampfire(st, deck, relics);
                row.hpAfter = st.hp;
                row.status = "REST";
                row.rewardNote = note;
                syncListsZh(st, deck, relics, potions);
                st.log(String.format("  [%d层 篝火] %s (HP %d/%d)", floorNum, note, st.hp, st.maxHp));
                continue;
            }
            if ("SHOP".equals(roomType)) {
                st.phaseText = String.format("第%d幕 · %d层 商人购物", act, floorNum);
                ClimbFloor row = new ClimbFloor(floorNum, act, "SHOP", "商人店铺", st.hp, st.maxHp);
                st.floors.add(row);
                String note = handleShop(st, character, act, deck, relics, potions, rng);
                row.hpAfter = st.hp;
                row.status = "SHOP";
                row.rewardNote = note;
                syncListsZh(st, deck, relics, potions);
                st.log(String.format("  [%d层 商店] %s (余 %d 金币)", floorNum, note, st.gold));
                continue;
            }
            if ("TREASURE".equals(roomType)) {
                st.phaseText = String.format("第%d幕 · %d层 开启宝箱", act, floorNum);
                ClimbFloor row = new ClimbFloor(floorNum, act, "TREASURE", "宝箱房间", st.hp, st.maxHp);
                st.floors.add(row);
                String rel = pickUniqueRelic(act >= 2 ? RARE_RELICS : COMMON_RELICS, relics, rng);
                int goldGain = 25 + rng.nextInt(35);
                st.gold += goldGain;
                if (rel != null) relics.add(rel);
                row.hpAfter = st.hp;
                row.status = "RELIC";
                row.rewardNote = (rel != null ? ("遗物「" + zhRelic(rel) + "」 + ") : "") + goldGain + " 金币";
                syncListsZh(st, deck, relics, potions);
                st.log(String.format("  [%d层 宝箱] %s", floorNum, row.rewardNote));
                continue;
            }

            EncounterDef enc = pickEncounter(act, poolTag, rng, usedBosses);
            boolean isBoss = "BOSS".equals(roomType);
            boolean isElite = "ELITE".equals(roomType);
            int energy = 3 + countEnergyRelics(relics) + ((isBoss || isElite) && hasRelic(relics, "SlaversCollar") ? 1 : 0);
            st.energyMaster = energy;
            st.phaseText = String.format("第%d幕 · %d层 激战「%s」", act, floorNum, enc.label);

            ClimbFloor row = new ClimbFloor(floorNum, act, roomType, enc.label, st.hp, st.maxHp);
            st.floors.add(row);

            int maxOrbs = "DEFECT".equals(character) ? 3 : 0;
            long fightBudget = isBoss ? Math.max(baseBudgetMs * 2L, 6000L)
                    : (isElite ? Math.max((baseBudgetMs * 3L) / 2L, 4200L) : baseBudgetMs);
            if (act == 4 && isBoss) fightBudget = Math.max(baseBudgetMs * 3L, 8500L);

            MultiCharBench.Scenario sc = new MultiCharBench.Scenario(
                    String.format("F%d-%s", floorNum, enc.label),
                    character, ascension, st.hp, st.maxHp, energy, maxOrbs,
                    seed + floorNum * 997L,
                    relics.toArray(new String[0]),
                    potions.toArray(new String[0]),
                    new String[0],
                    deck.toArray(new String[0]),
                    enc.monsterClasses,
                    null, isBoss, isElite, true, act, floorNum);

            try {
                // 真实多回合续算：与实机 Mod 完全一致；Boss 战给予充足续算窗口（第一勇士/时间吞噬者/腐化之心可达 18~28 回合），绝不半路误杀！
                int maxWin = (act == 4 && isBoss) ? 18 : (isBoss ? 14 : (isElite ? 8 : 6));
                MultiCharBench.FightOutcome out = MultiCharBench.runCombatMultiWindow(
                        sc, profile, fightBudget, st.activeCtrl, workerCount, maxWin);
                long nps = out.totalNodes * 1000L / Math.max(1L, out.wallMs);
                sumNodes += out.totalNodes;
                sumCombatWall += out.wallMs;

                row.hpLoss = out.hpLoss;
                row.potionsUsed = out.potionsUsed;
                row.turns = out.turns;
                row.nodes = out.totalNodes;
                row.nps = nps;
                row.wallMs = out.wallMs;
                row.bestWorker = out.bestWorker;
                row.styleLabel = "W" + out.bestWorker + " (" + MultiCharBench.styleNameZh(out.bestStyle) + ")";

                if (out.win) {
                    combatsWon++;
                    int postHeal = 0;
                    if (hasRelic(relics, "Burning Blood")) postHeal += 6;
                    if (hasRelic(relics, "Black Blood")) postHeal += 12;
                    int afterDmgHp = Math.max(1, st.hp - Math.max(0, out.hpLoss));
                    if (hasRelic(relics, "Meat on the Bone") && afterDmgHp * 2 <= st.maxHp) postHeal += 12;
                    st.hp = Math.min(st.maxHp, afterDmgHp + postHeal);

                    int removePots = Math.min(out.potionsUsed, potions.size());
                    for (int k = 0; k < removePots; k++) potions.remove(0);

                    int goldGain = isBoss ? (95 + rng.nextInt(15)) : (isElite ? (25 + rng.nextInt(15)) : (12 + rng.nextInt(10)));
                    st.gold += goldGain;
                    List<String> notes = new ArrayList<String>();
                    notes.add("+" + goldGain + "G");
                    if (postHeal > 0) notes.add("回" + postHeal + "血");
                    notes.add(pickRewardCard(character, act, isBoss, deck, rng));

                    if (!hasRelic(relics, "Sozu") && potions.size() < st.potionSlots && rng.nextInt(100) < (isElite ? 60 : 40)) {
                        String pot = pickRandomPotion(character, rng);
                        potions.add(pot);
                        notes.add("得药「" + zhPotion(pot) + "」");
                    }
                    if (isElite) {
                        String rel = pickUniqueRelic(act >= 2 ? RARE_RELICS : COMMON_RELICS, relics, rng);
                        if (rel != null) {
                            relics.add(rel);
                            notes.add("遗物「" + zhRelic(rel) + "」");
                        }
                    } else if (isBoss && act < 3) {
                        String bossRel = pickUniqueRelic(BOSS_ENERGY_RELICS, relics, rng);
                        if (bossRel != null) {
                            relics.add(bossRel);
                            st.energyMaster = 3 + countEnergyRelics(relics);
                            notes.add("Boss遗物「" + zhRelic(bossRel) + "」");
                        }
                    }

                    row.hpAfter = st.hp;
                    row.status = "WIN";
                    row.rewardNote = joinList(notes, " · ");
                    syncListsZh(st, deck, relics, potions);
                    st.log(String.format(Locale.US, "  [%d层 胜] %s | HP %d→%d (-%d) %d回合 %d节点(%d/s) %s | %s",
                            floorNum, enc.label, row.hpBefore, row.hpAfter, out.hpLoss, out.turns,
                            out.totalNodes, nps, row.styleLabel, row.rewardNote));
                } else {
                    st.hp = 0;
                    row.hpAfter = 0;
                    row.status = "DEAD";
                    row.rewardNote = out.err != null ? ("异常: " + out.err) : ("未找到生存路线（止步第 " + out.turns + " 回合）");
                    victory = false;
                    endReason = String.format("阵亡于第%d幕 %d层（%s）", act, floorNum, enc.label);
                    st.log(String.format(Locale.US, "  [%d层 阵亡] 💀 %s | %d节点(%d/s) | %s",
                            floorNum, enc.label, out.totalNodes, nps, row.rewardNote));
                    break;
                }
            } catch (Throwable t) {
                st.hp = 0;
                row.hpAfter = 0;
                row.status = "DEAD";
                row.rewardNote = "运行异常: " + t.getMessage();
                victory = false;
                endReason = String.format("异常终止于 %d层（%s）", floorNum, enc.label);
                st.log("  [异常] " + floorNum + "层 " + enc.label + ": " + t);
                break;
            }
        }

        long totalWall = Math.max(1L, System.currentTimeMillis() - tRun0);
        st.lastElapsedMs = totalWall;
        long avgNps = sumNodes * 1000L / Math.max(1L, sumCombatWall);
        String runId;
        synchronized (master.history) {
            runId = "R" + (master.history.size() + 1) + "-" + zhChar(character).substring(0, 2) + "-A" + ascension;
            st.phaseText = victory ? ("🏆 " + endReason) : ("💀 " + endReason);
            String endMsg = String.format(Locale.US, "[%s 第%d/%d局结束] %s | %d/%d层 | 胜%d战 | %.1fs | %d 节点/秒",
                    zhChar(character), runIndex, runTotal, endReason, reachedFloor, fullPlan.size(),
                    combatsWon, totalWall / 1000.0, avgNps);
            st.log(endMsg);
            master.log(endMsg);
            List<String> snapDeck; synchronized (st.deck) { snapDeck = new ArrayList<String>(st.deck); }
            List<String> snapRelics; synchronized (st.relics) { snapRelics = new ArrayList<String>(st.relics); }
            List<String> snapPotions; synchronized (st.potions) { snapPotions = new ArrayList<String>(st.potions); }
            List<ClimbFloor> snapFloors; synchronized (st.floors) { snapFloors = new ArrayList<ClimbFloor>(st.floors); }
            List<MultiCharBench.LogLine> snapLogs; synchronized (st.logs) { snapLogs = new ArrayList<MultiCharBench.LogLine>(st.logs); }
            ClimbRunSummary sum = new ClimbRunSummary(
                    runId, character, ascension, targetAct, seed, victory,
                    reachedFloor, fullPlan.size(), endReason, st.hp, st.maxHp,
                    combatsWon, deck.size(), relics.size(), avgNps, totalWall,
                    snapDeck, snapRelics, snapPotions, snapFloors, snapLogs);
            master.history.add(sum);
            st.batchDone++;
            if (victory) st.batchWins++;
            return sum;
        }
    }

    private static void syncListsZh(ClimbSlotState st, List<String> deck, List<String> relics, List<String> potions) {
        synchronized (st.deck) {
            st.deck.clear();
            for (String c : deck) st.deck.add(zhCard(c));
        }
        synchronized (st.relics) {
            st.relics.clear();
            for (String r : relics) st.relics.add(zhRelic(r));
        }
        synchronized (st.potions) {
            st.potions.clear();
            for (String p : potions) st.potions.add(zhPotion(p));
        }
    }
}
