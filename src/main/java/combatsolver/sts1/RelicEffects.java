package combatsolver.sts1;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 遗物效果表（ID 均经 javap 核对 desktop-1.0.jar 的 AbstractRelic.ID 常量）。
 *
 * 严格遵循“未建模显式记账、绝不当 0”：
 * 1. MODELED：模拟层已完整实现其战斗触发（回合末/受击/下回合/战后回血/倍率修正）。
 * 2. ALREADY_IN_SNAPSHOT：效果已直接体现在实机快照里（如金刚杵已进力量、锚已进初始格挡、
 *    能量遗物已进 energyPerTurn，或纯非战斗地图/商店遗物），不会导致预测偏差。
 * 3. 其余任何遗物都会被显式计入 RouteSolver.Result.unknownRelics 并在日志与面板提示。
 */
final class RelicEffects {

    // 已在模拟层显式建模的遗物 ID
    static final String BURNING_BLOOD = "Burning Blood";
    static final String BLACK_BLOOD = "Black Blood";
    static final String MEAT_ON_THE_BONE = "Meat on the Bone";
    static final String ORICHALCUM = "Orichalcum";
    static final String CALIPERS = "Calipers";
    static final String PAPER_FROG = "Paper Frog";
    static final String PAPER_CRANE = "Paper Crane";
    static final String TORII = "Torii";
    static final String TUNGSTEN_ROD = "TungstenRod";
    static final String RED_SKULL = "Red Skull";
    static final String SELF_FORMING_CLAY = "Self Forming Clay";
    static final String MERCURY_HOURGLASS = "Mercury Hourglass";
    static final String HORN_CLEAT = "HornCleat";
    static final String CAPTAINS_WHEEL = "CaptainsWheel";
    static final String STRIKE_DUMMY = "StrikeDummy";
    static final String SNAKE_SKULL = "Snake Skull";
    static final String CLOAK_CLASP = "CloakClasp";
    static final String STONE_CALENDAR = "StoneCalendar";
    static final String ICE_CREAM = "Ice Cream";
    static final String LANTERN = "Lantern";
    static final String BRONZE_SCALES = "Bronze Scales";
    static final String CHEMICAL_X = "Chemical X";
    static final String PEN_NIB = "Pen Nib";
    static final String NUNCHAKU = "Nunchaku";
    static final String ORNAMENTAL_FAN = "Ornamental Fan";
    static final String KUNAI = "Kunai";
    static final String SHURIKEN = "Shuriken";
    static final String LETTER_OPENER = "Letter Opener";
    static final String ART_OF_WAR = "Art of War";
    static final String HAPPY_FLOWER = "Happy Flower";
    static final String CHARONS_ASHES = "Charon's Ashes";
    static final String RUNIC_CUBE = "Runic Cube";
    static final String SNECKO_EYE = "Snecko Eye";
    static final String INCENSE_BURNER = "Incense Burner";
    static final String RUNIC_PYRAMID = "Runic Pyramid";
    static final String POCKETWATCH = "Pocketwatch";
    static final String NECRONOMICON = "Necronomicon";
    static final String VELVET_CHOKER = "Velvet Choker";
    static final String SUNDIAL = "Sundial";
    static final String ODD_MUSHROOM = "Odd Mushroom";
    static final String BOOT = "Boot";
    static final String CHAMPION_BELT = "Champion Belt";
    static final String BRIMSTONE = "Brimstone";
    static final String GREMLIN_HORN = "Gremlin Horn";
    static final String MAGIC_FLOWER = "Magic Flower";
    static final String GINGER = "Ginger";
    static final String TURNIP = "Turnip";
    static final String BIRD_FACED_URN = "Bird Faced Urn";
    static final String THE_ABACUS = "TheAbacus";
    static final String CENTENNIAL_PUZZLE = "Centennial Puzzle";
    static final String INK_BOTTLE = "InkBottle";
    static final String HAND_DRILL = "HandDrill";
    static final String ORANGE_PELLETS = "OrangePellets";
    // ---- 静默猎手 / 故障机器人 / 观者专属战斗遗物（ID 均经 javap 核对）----
    static final String WRIST_BLADE = "WristBlade";
    static final String RING_OF_THE_SERPENT = "Ring of the Serpent";
    static final String THE_SPECIMEN = "The Specimen";
    static final String TOUGH_BANDAGES = "Tough Bandages";
    static final String TINGSHA = "Tingsha";
    static final String CABLES = "Cables";
    static final String FROZEN_CORE = "FrozenCore";
    static final String INSERTER = "Inserter";
    static final String VIOLET_LOTUS = "VioletLotus";
    static final String DAMARU = "Damaru";
    static final String DUALITY = "Yang";
    /** C3（缺陷 K）：医药箱，手牌中状态/诅咒牌可 0 费打出并消耗。 */
    static final String MEDICAL_KIT = "Medical Kit";
    /** C4（P8）：枯枝，消耗牌时用 cardRandomRng 确定性生成新牌。 */
    static final String DEAD_BRANCH = "Dead Branch";

    /** C2（缺陷 J）：游戏设计本身随机的遗物（已识别、不扣可信度，详情单列“游戏随机”）。注：Snecko Eye 保持 unknownRelics 兼容 Z13。 */
    private static final Set<String> IDENTIFIED_RANDOM = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    "Mummified Hand",
                    "Nilry's Codex",
                    "Enchiridion",
                    "Toolbox",
                    "Gambling Chip",
                    "PrismaticShard"
            )));

    private static final Set<String> MODELED = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    BURNING_BLOOD,
                    BLACK_BLOOD,
                    MEAT_ON_THE_BONE,
                    ORICHALCUM,
                    CALIPERS,
                    PAPER_FROG,
                    PAPER_CRANE,
                    TORII,
                    TUNGSTEN_ROD,
                    RED_SKULL,
                    SELF_FORMING_CLAY,
                    MERCURY_HOURGLASS,
                    HORN_CLEAT,
                    CAPTAINS_WHEEL,
                    STRIKE_DUMMY,
                    SNAKE_SKULL,
                    CLOAK_CLASP,
                    STONE_CALENDAR,
                    ICE_CREAM,
                    CHEMICAL_X,
                    PEN_NIB,
                    NUNCHAKU,
                    ORNAMENTAL_FAN,
                    KUNAI,
                    SHURIKEN,
                    LETTER_OPENER,
                    ART_OF_WAR,
                    HAPPY_FLOWER,
                    CHARONS_ASHES,
                    RUNIC_CUBE,
                    INCENSE_BURNER,
                    RUNIC_PYRAMID,
                    POCKETWATCH,
                    NECRONOMICON,
                    VELVET_CHOKER,
                    SUNDIAL,
                    ODD_MUSHROOM,
                    BOOT,
                    CHAMPION_BELT,
                    BRIMSTONE,
                    GREMLIN_HORN,
                    MAGIC_FLOWER,
                    GINGER,
                    TURNIP,
                    BIRD_FACED_URN,
                    THE_ABACUS,
                    CENTENNIAL_PUZZLE,
                    INK_BOTTLE,
                    HAND_DRILL,
                    ORANGE_PELLETS,
                    WRIST_BLADE,
                    RING_OF_THE_SERPENT,
                    THE_SPECIMEN,
                    TOUGH_BANDAGES,
                    TINGSHA,
                    CABLES,
                    FROZEN_CORE,
                    INSERTER,
                    VIOLET_LOTUS,
                    DAMARU,
                    DUALITY,
                    MEDICAL_KIT
            )));

    /**
     * 效果已反映在 Snapshot 数值里，或完全属于非战斗（商店/营火/奖励/最大生命）的遗物。
     * 注意：凡是在回合中会动态触发但尚未建模的遗物（如钢笔尖、手里剑、苦无、铁扇、
     * 化石螺旋、天鹅绒项圈、赤牛等）严禁放入此表，必须进入 unknownRelics 显式提示。
     */
    private static final Set<String> ALREADY_ACCOUNTED = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    // 开局已生效且已进入快照属性/能力/能量上限的战斗遗物
                    "Vajra",
                    "Oddly Smooth Stone",
                    "Anchor",
                    "Bronze Scales",
                    "Thread and Needle",
                    "Lantern",
                    "Blood Vial",
                    "Bag of Marbles",
                    "ClockworkSouvenir",
                    "MutagenicStrength",
                    "Cursed Key",
                    "Coffee Dripper",
                    "Fusion Hammer",
                    "Sozu",
                    "Ectoplasm",
                    "Busted Crown",
                    "Mark of Pain",
                    "SlaversCollar",
                    "Philosopher's Stone",
                    "Ring of the Snake",
                    "Cracked Core",
                    "PureWater",
                    // 纯非战斗遗物
                    "Membership Card",
                    "Old Coin",
                    "Golden Idol",
                    "Regal Pillow",
                    "Dream Catcher",
                    "Question Card",
                    "Prayer Wheel",
                    "Matryoshka",
                    "Tiny Chest",
                    "Smiling Mask",
                    "MealTicket",
                    "Juzu Bracelet",
                    "The Courier",
                    "Darkstone Periapt",
                    "MawBank",
                    "Singing Bowl",
                    "White Beast Statue",
                    "Tiny House",
                    "Calling Bell",
                    "Astrolabe",
                    "Empty Cage",
                    "Pandora's Box",
                    "Whetstone",
                    "War Paint",
                    "Strawberry",
                    "Pear",
                    "Mango",
                    "Lee's Waffle",
                    "CeramicFish",
                    "Omamori",
                    "WingedGreaves",
                    "Shovel",
                    "Peace Pipe",
                    "Girya",
                    "Eternal Feather",
                    "Potion Belt",
                    "Toy Ornithopter",
                    "SacredBark",
                    "Cauldron",
                    "Orrery",
                    "DollysMirror",
                    "Nloth's Gift",
                    "PreservedInsect",
                    "Black Star",
                    "NeowsBlessing",
                    // 补齐已由快照体现的开局遗物与纯非战斗遗物（ID 均经 javap 核对）
                    "Ancient Tea Set",
                    "Bag of Preparation",
                    "Red Mask",
                    "Akabeko",
                    "FossilizedHelix",
                    "TwistedFunnel",
                    "Du-Vu Doll",
                    "Toxic Egg 2",
                    "Molten Egg 2",
                    "Frozen Egg 2",
                    "Pantograph",
                    "Bottled Flame",
                    "Bottled Lightning",
                    "Bottled Tornado",
                    "Bloody Idol",
                    "Discerning Monocle",
                    "FaceOfCleric",
                    "CultistMask",
                    "GremlinMask",
                    "NlothsMask",
                    "SsserpentHead",
                    "Spirit Poop",
                    "Mark of the Bloom",
                    "PrismaticShard",
                    "Runic Dome",
                    "Gambling Chip",
                    "Sling",
                    "Frozen Eye",
                    "Circlet",
                    "Red Circlet",
                    // 三职业开局即生效、效果已进入快照的遗物（ID 均经 javap 核对）
                    "DataDisk",
                    "Runic Capacitor",
                    "Symbiotic Virus",
                    "Nuclear Battery",
                    "Ninja Scroll",
                    "HolyWater",
                    "TeardropLocket",
                    "GoldenEye"
            )));

    private RelicEffects() {
    }

    /** 已建模遗物数量（启动横幅自检用）。 */
    static int modeledRelicCount() {
        return MODELED.size();
    }

    static boolean isModeled(String relicId) {
        return relicId != null && MODELED.contains(relicId);
    }

    static boolean isModeledWithCardRng(String relicId, boolean hasCardRngAndPools) {
        if (relicId == null) {
            return false;
        }
        return MODELED.contains(relicId) || (hasCardRngAndPools && DEAD_BRANCH.equals(relicId));
    }

    static boolean isIdentifiedRandom(String relicId) {
        return relicId != null && IDENTIFIED_RANDOM.contains(relicId);
    }

    static boolean isKnownOrAccounted(String relicId) {
        return relicId != null && (MODELED.contains(relicId) || ALREADY_ACCOUNTED.contains(relicId));
    }

    static int modeledCount() {
        return MODELED.size();
    }

    /** 本场战斗激活的遗物快照集合（轻量布尔位，避免在 DFS 热路径反复查 HashSet）。 */
    static final class ActiveRelics {
        final boolean burningBlood;
        final boolean blackBlood;
        final boolean meatOnTheBone;
        final boolean orichalcum;
        final boolean calipers;
        final boolean paperFrog;
        final boolean paperCrane;
        final boolean torii;
        final boolean tungstenRod;
        final boolean redSkull;
        final boolean selfFormingClay;
        final boolean mercuryHourglass;
        final boolean hornCleat;
        final boolean captainsWheel;
        final boolean strikeDummy;
        final boolean snakeSkull;
        final boolean cloakClasp;
        final boolean stoneCalendar;
        final boolean iceCream;
        final boolean lantern;
        final boolean bronzeScales;
        final boolean chemicalX;
        final boolean penNib;
        final boolean nunchaku;
        final boolean ornamentalFan;
        final boolean kunai;
        final boolean shuriken;
        final boolean letterOpener;
        final boolean artOfWar;
        final boolean happyFlower;
        /** 各计数型遗物的当前计数（来自快照 relic.counter）。 */
        int penNibCounter;
        int nunchakuCounter;
        int fanCounter;
        int kunaiCounter;
        int shurikenCounter;
        int letterOpenerCounter;
        int happyFlowerCounter;
        final boolean charonsAshes;
        final boolean runicCube;
        final boolean sneckoEye;
        final boolean incenseBurner;
        int incenseBurnerCounter;
        final boolean runicPyramid;
        final boolean pocketwatch;
        final boolean necronomicon;
        final boolean velvetChoker;
        final boolean sundial;
        int sundialCounter;
        final boolean oddMushroom;
        final boolean boot;
        final boolean championBelt;
        final boolean brimstone;
        final boolean gremlinHorn;
        final boolean magicFlower;
        final boolean ginger;
        final boolean turnip;
        final boolean birdFacedUrn;
        final boolean theAbacus;
        final boolean centennialPuzzle;
        final boolean inkBottle;
        int inkBottleCounter;
        final boolean handDrill;
        final boolean orangePellets;
        final boolean wristBlade;
        final boolean ringOfTheSerpent;
        final boolean theSpecimen;
        final boolean toughBandages;
        final boolean tingsha;
        final boolean cables;
        final boolean frozenCore;
        final boolean inserter;
        int inserterCounter;
        final boolean violetLotus;
        final boolean damaru;
        final boolean duality;
        final boolean medicalKit;
        final boolean deadBranch;

        private ActiveRelics(Set<String> ids) {
            this.burningBlood = ids.contains(BURNING_BLOOD);
            this.blackBlood = ids.contains(BLACK_BLOOD);
            this.meatOnTheBone = ids.contains(MEAT_ON_THE_BONE);
            this.orichalcum = ids.contains(ORICHALCUM);
            this.calipers = ids.contains(CALIPERS);
            this.paperFrog = ids.contains(PAPER_FROG);
            this.paperCrane = ids.contains(PAPER_CRANE);
            this.torii = ids.contains(TORII);
            this.tungstenRod = ids.contains(TUNGSTEN_ROD);
            this.redSkull = ids.contains(RED_SKULL);
            this.selfFormingClay = ids.contains(SELF_FORMING_CLAY);
            this.mercuryHourglass = ids.contains(MERCURY_HOURGLASS);
            this.hornCleat = ids.contains(HORN_CLEAT);
            this.captainsWheel = ids.contains(CAPTAINS_WHEEL);
            this.strikeDummy = ids.contains(STRIKE_DUMMY);
            this.snakeSkull = ids.contains(SNAKE_SKULL);
            this.cloakClasp = ids.contains(CLOAK_CLASP);
            this.stoneCalendar = ids.contains(STONE_CALENDAR);
            this.iceCream = ids.contains(ICE_CREAM);
            this.lantern = ids.contains(LANTERN);
            this.bronzeScales = ids.contains(BRONZE_SCALES);
            this.chemicalX = ids.contains(CHEMICAL_X);
            this.penNib = ids.contains(PEN_NIB);
            this.nunchaku = ids.contains(NUNCHAKU);
            this.ornamentalFan = ids.contains(ORNAMENTAL_FAN);
            this.kunai = ids.contains(KUNAI);
            this.shuriken = ids.contains(SHURIKEN);
            this.letterOpener = ids.contains(LETTER_OPENER);
            this.artOfWar = ids.contains(ART_OF_WAR);
            this.happyFlower = ids.contains(HAPPY_FLOWER);
            this.charonsAshes = ids.contains(CHARONS_ASHES);
            this.runicCube = ids.contains(RUNIC_CUBE);
            // 有意的部分建模：计入确定的 +2 抽牌，但因随机费用不可预测，刻意不加入 MODELED 以显式告警
            this.sneckoEye = ids.contains(SNECKO_EYE);
            this.incenseBurner = ids.contains(INCENSE_BURNER);
            this.runicPyramid = ids.contains(RUNIC_PYRAMID);
            this.pocketwatch = ids.contains(POCKETWATCH);
            this.necronomicon = ids.contains(NECRONOMICON);
            this.velvetChoker = ids.contains(VELVET_CHOKER);
            this.sundial = ids.contains(SUNDIAL);
            this.oddMushroom = ids.contains(ODD_MUSHROOM);
            this.boot = ids.contains(BOOT);
            this.championBelt = ids.contains(CHAMPION_BELT);
            this.brimstone = ids.contains(BRIMSTONE);
            this.gremlinHorn = ids.contains(GREMLIN_HORN);
            this.magicFlower = ids.contains(MAGIC_FLOWER);
            this.ginger = ids.contains(GINGER);
            this.turnip = ids.contains(TURNIP);
            this.birdFacedUrn = ids.contains(BIRD_FACED_URN);
            this.theAbacus = ids.contains(THE_ABACUS);
            this.centennialPuzzle = ids.contains(CENTENNIAL_PUZZLE);
            this.inkBottle = ids.contains(INK_BOTTLE);
            this.handDrill = ids.contains(HAND_DRILL);
            this.orangePellets = ids.contains(ORANGE_PELLETS);
            this.wristBlade = ids.contains(WRIST_BLADE);
            this.ringOfTheSerpent = ids.contains(RING_OF_THE_SERPENT);
            this.theSpecimen = ids.contains(THE_SPECIMEN);
            this.toughBandages = ids.contains(TOUGH_BANDAGES);
            this.tingsha = ids.contains(TINGSHA);
            this.cables = ids.contains(CABLES);
            this.frozenCore = ids.contains(FROZEN_CORE);
            this.inserter = ids.contains(INSERTER);
            this.violetLotus = ids.contains(VIOLET_LOTUS);
            this.damaru = ids.contains(DAMARU);
            this.duality = ids.contains(DUALITY);
            this.medicalKit = ids.contains(MEDICAL_KIT);
            this.deadBranch = ids.contains(DEAD_BRANCH);
        }

        static ActiveRelics from(List<Snapshot.Relic> relics, List<String> unknownOut, int[] modeledOut) {
            return from(relics, unknownOut, null, modeledOut, false);
        }

        static ActiveRelics from(List<Snapshot.Relic> relics, List<String> unknownOut,
                                 List<String> identifiedRandomOut, int[] modeledOut,
                                 boolean hasCardRngAndPools) {
            Set<String> ids = new HashSet<String>();
            int modeled = 0;
            if (relics != null) {
                for (Snapshot.Relic relic : relics) {
                    if (relic == null || relic.id == null) {
                        continue;
                    }
                    ids.add(relic.id);
                    if (isModeledWithCardRng(relic.id, hasCardRngAndPools)) {
                        modeled++;
                    } else if (isIdentifiedRandom(relic.id)) {
                        if (identifiedRandomOut != null) {
                            String nm = relic.name != null ? relic.name : relic.id;
                            if (!identifiedRandomOut.contains(nm)) {
                                identifiedRandomOut.add(nm);
                            }
                        }
                    } else if (!isKnownOrAccounted(relic.id) && unknownOut != null) {
                        unknownOut.add(relic.name != null ? relic.name : relic.id);
                    }
                }
            }
            if (modeledOut != null && modeledOut.length > 0) {
                modeledOut[0] = modeled;
            }
            ActiveRelics active = new ActiveRelics(ids);
            active.penNibCounter = counterOf(relics, PEN_NIB);
            active.nunchakuCounter = counterOf(relics, NUNCHAKU);
            active.fanCounter = counterOf(relics, ORNAMENTAL_FAN);
            active.kunaiCounter = counterOf(relics, KUNAI);
            active.shurikenCounter = counterOf(relics, SHURIKEN);
            active.letterOpenerCounter = counterOf(relics, LETTER_OPENER);
            active.happyFlowerCounter = counterOf(relics, HAPPY_FLOWER);
            active.incenseBurnerCounter = counterOf(relics, INCENSE_BURNER);
            active.sundialCounter = counterOf(relics, SUNDIAL);
            active.inkBottleCounter = counterOf(relics, INK_BOTTLE);
            active.inserterCounter = counterOf(relics, INSERTER);
            return active;
        }

        private static int counterOf(List<Snapshot.Relic> relics, String id) {
            if (relics == null) {
                return 0;
            }
            for (Snapshot.Relic relic : relics) {
                if (relic != null && id.equals(relic.id)) {
                    return Math.max(0, relic.counter);
                }
            }
            return 0;
        }
    }
}