package sts1solver.autoclimb;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.core.Settings;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.map.MapRoomNode;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.potions.PotionSlot;
import com.megacrit.cardcrawl.relics.AbstractRelic;
import com.megacrit.cardcrawl.rewards.RewardItem;
import com.megacrit.cardcrawl.rooms.AbstractRoom;
import com.megacrit.cardcrawl.rooms.EventRoom;
import com.megacrit.cardcrawl.rooms.MonsterRoom;
import com.megacrit.cardcrawl.rooms.MonsterRoomElite;
import com.megacrit.cardcrawl.rooms.RestRoom;
import com.megacrit.cardcrawl.rooms.ShopRoom;
import com.megacrit.cardcrawl.rooms.TreasureRoom;
import com.megacrit.cardcrawl.shop.ShopScreen;
import com.megacrit.cardcrawl.shop.StorePotion;
import com.megacrit.cardcrawl.shop.StoreRelic;
import com.megacrit.cardcrawl.ui.buttons.LargeDialogOptionButton;
import com.megacrit.cardcrawl.ui.campfire.AbstractCampfireOption;
import com.megacrit.cardcrawl.ui.campfire.DigOption;
import com.megacrit.cardcrawl.ui.campfire.LiftOption;
import com.megacrit.cardcrawl.ui.campfire.RecallOption;
import com.megacrit.cardcrawl.ui.campfire.RestOption;
import com.megacrit.cardcrawl.ui.campfire.SmithOption;
import com.megacrit.cardcrawl.ui.campfire.TokeOption;
import sts1solver.reflect.Reflect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gen-3 v2.0 游戏内全自动爬塔：局外宏观决策引擎。
 *
 * <p>基于 200+ 局真实 A20 爬塔统计与卡牌胜率差打磨，覆盖：
 * <ul>
 *   <li>抓牌与跳过（流派协同 + 精简卡组阈值 + 第1幕前置输出保障 + 兼容任意 Mod 卡牌）</li>
 *   <li>动态规划（DP）全图路线规划（权衡血量/金币/精英/篝火/商店/事件，支持飞翼靴）</li>
 *   <li>篝火（回血/锻造/挖宝/举重/删牌/红钥匙）</li>
 *   <li>Boss 遗物上下文评估、商店消费优先级、网格选牌、Neow 及全幕事件双语安全评估</li>
 * </ul>
 */
public final class AutoClimbStrategy {

    private AutoClimbStrategy() {
    }

    public static final class CardDecision {
        public final AbstractCard card; // null = skip or singing bowl
        public final boolean useSingingBowl;
        public final int score;
        public final String reason;

        public CardDecision(AbstractCard card, boolean useSingingBowl, int score, String reason) {
            this.card = card;
            this.useSingingBowl = useSingingBowl;
            this.score = score;
            this.reason = reason;
        }
    }

    public static final class ShopDecision {
        public static final int LEAVE = 0;
        public static final int PURGE = 1;
        public static final int RELIC = 2;
        public static final int CARD = 3;
        public static final int POTION = 4;

        public final int kind;
        public final Object target;
        public final String reason;

        public ShopDecision(int kind, Object target, String reason) {
            this.kind = kind;
            this.target = target;
            this.reason = reason;
        }
    }

    // ==================== 基于 200+ 局 A20 胜率统计的卡牌基准分 ====================
    private static final Map<String, Integer> CARD_TIER = new HashMap<String, Integer>();
    private static final Set<String> ACT1_FRONTLOAD = new HashSet<String>(Arrays.asList(
            "Carnage", "Hemokinesis", "Bludgeon", "Pommel Strike", "Twin Strike", "Anger", "Uppercut",
            "Immobilize", "Immolate", "Whirlwind", "Fiend Fire", "Perfected Strike",
            "Blade Dance", "Dash", "Predator", "Cloak And Dagger", "Noxious Fumes", "Deadly Poison",
            "Bouncing Flask", "Corpse Explosion", "Skewer", "Die Die Die", "All Out Attack", "Eviscerate",
            "Ball Lightning", "Cold Snap", "Doom and Gloom", "Compile Driver", "Electrodynamics",
            "Streamline", "Sunder", "Rip and Tear", "Core Surge",
            "Tantrum", "Wallop", "EmptyFist", "WheelKick", "CutThroughFate", "CrushJoints",
            "Conclude", "CarveReality", "ReachHeaven", "FearNoEvil"
    ));
    private static final Set<String> SILENT_ACT1_DMG = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Dash", "Predator", "Cloak And Dagger", "Noxious Fumes", "Deadly Poison",
            "Bouncing Flask", "Corpse Explosion", "Accuracy", "Glass Knife", "Phantasmal Killer",
            "Die Die Die", "All Out Attack", "Skewer", "Eviscerate", "Dagger Spray", "Terror"
    ));
    private static final Set<String> SILENT_ZERO_DMG_SETUP = new HashSet<String>(Arrays.asList(
            "Acrobatics", "Well Laid Plans", "After Image", "Footwork", "Backflip",
            "Prepared", "Calculated Gamble", "Blur", "Dodge and Roll", "Escape Plan"
    ));
    private static final Set<String> SLOW_POWERS = new HashSet<String>(Arrays.asList(
            "Demon Form", "Corruption", "Dark Embrace", "Barricade", "Echo Form",
            "Capacitor", "Creative AI", "Wraith Form v2", "Juggernaut", "Brutality"
    ));
    private static final Set<String> ULTRA_CORE = new HashSet<String>(Arrays.asList(
            "Offering", "Impervious", "Corruption", "Feel No Pain", "Dark Embrace", "Shockwave",
            "Disarm", "Battle Trance", "Shrug It Off", "Inflame", "Reaper", "Second Wind", "Flame Barrier",
            "Immolate", "Fiend Fire", "Feed",
            "Adrenaline", "Wraith Form v2", "Footwork", "Malaise", "Blade Dance", "Accuracy", "Cloak And Dagger",
            "Phantasmal Killer", "Noxious Fumes", "Catalyst", "Corpse Explosion", "PiercingWail",
            "Biased Cognition", "Core Surge", "Defragment", "Glacier", "Seek", "Electrodynamics",
            "Coolheaded", "Loop", "Conserve Battery", "Ball Lightning", "Doom and Gloom", "Multi-Cast", "Fission", "Capacitor", "Echo Form", "Darkness",
            "Adaptation", "MentalFortress", "TalkToTheHand", "Vault", "Scrawl", "Tantrum",
            "InnerPeace", "FearNoEvil", "EmptyMind", "Apotheosis", "Master of Strategy", "PanicButton"
    ));
    private static final Set<String> SILENT_POISON_SRC = new HashSet<String>(Arrays.asList(
            "Deadly Poison", "Noxious Fumes", "Bouncing Flask", "Crippling Poison", "Corpse Explosion", "Envenom"
    ));
    private static final Set<String> SILENT_SHIV_GEN = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Cloak And Dagger", "Infinite Blades", "Storm of Steel"
    ));
    private static final Set<String> SILENT_SHIV_CORE = new HashSet<String>(Arrays.asList(
            "Blade Dance", "Accuracy", "Cloak And Dagger", "After Image", "A Thousand Cuts", "Phantasmal Killer", "Terror"
    ));
    private static final Set<String> DEFECT_ORB_CORE = new HashSet<String>(Arrays.asList(
            "Defragment", "Biased Cognition", "Capacitor", "Echo Form", "Darkness", "Loop", "Glacier", "Cold Snap", "Coolheaded",
            "Doom and Gloom", "Electrodynamics", "Multi-Cast", "Ball Lightning", "Conserve Battery", "Fission"
    ));
    private static final Set<String> DEFECT_FINISHER = new HashSet<String>(Arrays.asList(
            "Ball Lightning", "Doom and Gloom", "Electrodynamics", "Multi-Cast", "Darkness", "Sunder", "Fission"
    ));
    private static final Set<String> QUALITY_BLOCK = new HashSet<String>(Arrays.asList(
            "Shrug It Off", "Flame Barrier", "Impervious", "Power Through", "Second Wind", "True Grit",
            "Feel No Pain", "Barricade", "Entrench", "Metallicize", "Ghostly Armor",
            "Leg Sweep", "Backflip", "Blur", "Footwork", "Cloak And Dagger", "Dash", "After Image",
            "PiercingWail", "Wraith Form v2", "Malaise", "Dodge and Roll",
            "Glacier", "Cold Snap", "Coolheaded", "Conserve Battery", "Leap", "Auto Shields",
            "Genetic Algorithm", "Undo", "Buffer", "Reinforced Body", "Chill"
    ));
    private static final Set<String> DRAW_CYCLE = new HashSet<String>(Arrays.asList(
            "Battle Trance", "Offering", "Dark Embrace", "Burning Pact", "Pommel Strike", "Shrug It Off", "Evolve",
            "Acrobatics", "Backflip", "Prepared", "Calculated Gamble", "Adrenaline", "Dagger Throw",
            "Predator", "Tools of the Trade", "Well Laid Plans",
            "Coolheaded", "Compile Driver", "Skim", "Seek", "Fission", "Hologram", "Turbo"
    ));
    private static final Set<String> SCALING_CARDS = new HashSet<String>(Arrays.asList(
            "Inflame", "Demon Form", "Limit Break", "Corruption", "Feel No Pain", "Dark Embrace",
            "Barricade", "Entrench", "Feed", "Reaper",
            "Deadly Poison", "Noxious Fumes", "Catalyst", "Crippling Poison", "Corpse Explosion",
            "Accuracy", "Phantasmal Killer", "Terror", "Footwork", "A Thousand Cuts",
            "Defragment", "Biased Cognition", "Capacitor", "Echo Form", "Loop", "Darkness",
            "Doom and Gloom", "Electrodynamics", "Creative AI"
    ));
    private static final Set<String> AOE_CARDS = new HashSet<String>(Arrays.asList(
            "Whirlwind", "Immolate", "Shockwave", "Reaper", "Cleave",
            "Corpse Explosion", "Die Die Die", "Crippling Poison", "Noxious Fumes", "Dagger Spray",
            "Electrodynamics", "Doom and Gloom", "Sweeping Beam"
    ));
    private static final Set<String> UNIVERSAL_GLUE = new HashSet<String>(Arrays.asList(
            "Disarm", "Shockwave", "Impervious", "Offering", "Reaper", "Feel No Pain",
            "Malaise", "PiercingWail", "Wraith Form v2", "Adrenaline", "Venomology", "Well Laid Plans", "Footwork",
            "Self Repair", "Genetic Algorithm", "Buffer", "Fission", "Seek", "Core Surge", "Undo",
            "Apotheosis", "Master of Strategy", "PanicButton", "Dark Shackles"
    ));
    private static final Map<String, Integer> BOSS_RELIC_TIER = new HashMap<String, Integer>();
    private static final Set<String> WEAK_CHEST_RELICS = new HashSet<String>(Arrays.asList(
            "Boot", "CeramicFish", "Darkstone Periapt", "Dream Catcher", "Juzu Bracelet",
            "Tiny Chest", "Blue Candle", "Bottled Flame", "Regal Pillow", "The Specimen",
            "StrikeDummy", "Smiling Mask", "MawBank", "Whetstone", "War Paint", "Matryoshka",
            "Periapt", "StoneCalendar", "Omamori"
    ));
    private static final Set<String> TOP_SHOP_RELICS = new HashSet<String>(Arrays.asList(
            "Membership Card", "The Courier", "Bag of Preparation", "ClockworkSouvenir", "OrangePellets",
            "Incense Burner", "FossilizedHelix", "Torii", "TungstenRod", "Kunai", "Shuriken",
            "Ornamental Fan", "Mummified Hand", "Dead Branch", "Corruption", "Meat on the Bone",
            "Thread and Needle", "HornCleat", "CaptainsWheel", "Anchor", "Lantern", "Vajra",
            "Oddly Smooth Stone", "Pen Nib", "Akabeko", "Bag of Marbles", "Bronze Scales",
            "Medical Kit", "Chemical X", "Brimstone", "Paper Frog", "Paper Crane", "Gold-Plated Cables",
            "DataDisk", "Emotion Chip", "TeardropLocket", "Damaru", "CloakClasp", "VioletLotus",
            "Pantograph", "Waffle", "Lee's Waffle", "MealTicket", "Toy Ornithopter", "Potion Belt",
            "Gambling Chip", "Pocketwatch", "Ice Cream", "PreservedInsect", "Sling"
    ));

    static {
        String[] sTier = {
                // Ironclad
                "Offering", "Impervious", "Corruption", "Feel No Pain", "Dark Embrace", "Shrug It Off",
                "Battle Trance", "Shockwave", "Disarm", "Inflame", "Demon Form", "Pommel Strike",
                "Carnage", "Hemokinesis", "Bludgeon", "Reaper", "Second Wind", "Flame Barrier",
                "Immolate", "Fiend Fire", "Feed", "Burning Pact", "True Grit",
                // Silent
                "Wraith Form v2", "Adrenaline", "Blade Dance", "Accuracy", "Cloak And Dagger",
                "Noxious Fumes", "Catalyst", "Phantasmal Killer", "Malaise", "Corpse Explosion",
                "Dash", "Footwork", "Die Die Die", "Terror", "Alchemize", "Venomology",
                // Defect
                "Biased Cognition", "Core Surge", "Defragment", "Glacier", "Seek", "Echo Form", "Capacitor",
                "Electrodynamics", "Coolheaded", "Ball Lightning", "Self Repair", "Loop",
                "Cold Snap", "Doom and Gloom", "Conserve Battery", "Undo", "Multi-Cast", "Darkness", "Fission", "Genetic Algorithm",
                // Watcher
                "Tantrum", "Adaptation", "MentalFortress", "TalkToTheHand", "Vault", "Scrawl",
                "InnerPeace", "FearNoEvil", "EmptyMind", "Wallop", "CutThroughFate", "Eruption",
                "LessonLearned", "Omniscience", "Conclude", "ClearTheMind", "Crescendo",
                // Colorless
                "Apotheosis", "Master of Strategy", "HandOfGreed", "PanicButton", "Dark Shackles", "Finesse", "Flash of Steel"
        };
        for (String id : sTier) CARD_TIER.put(id, Integer.valueOf(95));

        String[] aTier = {
                "Uppercut", "Power Through", "Twin Strike", "Anger", "Armaments", "Metallicize", "Headbutt", "Ghostly Armor", "Whirlwind", "Limit Break", "Evolve", "Entrench",
                "After Image", "Well Laid Plans", "Acrobatics", "PiercingWail", "Leg Sweep", "Tools of the Trade",
                "Deadly Poison", "Bouncing Flask", "Crippling Poison", "Predator", "Glass Knife", "Backstab", "Backflip", "Calculated Gamble", "Dagger Throw", "Burst",
                "Hologram", "Compile Driver", "Buffer", "Hyperbeam", "Sunder", "Chill", "Skim", "Auto Shields", "Leap", "Turbo", "Reinforced Body", "Static Discharge",
                "EmptyFist", "EmptyBody", "WheelKick", "ThirdEye", "Halt", "CrushJoints", "Sanctity", "Wireheading", "DeceiveReality", "FlurryOfBlows", "Protect", "CarveReality", "ReachHeaven",
                "Good Instincts", "Deep Breath", "Thinking Ahead", "Discovery", "Secret Technique", "Secret Weapon"
        };
        for (String id : aTier) CARD_TIER.put(id, Integer.valueOf(78));

        String[] cTier = {
                "Clash", "Wild Strike", "Reckless Charge", "Searing Blow", "Berserk", "Rupture", "Cleave", "Spot Weakness", "Flex",
                "Distraction", "Setup", "Riddle With Holes", "Outmaneuver", "Heel Hook", "Tactician", "Reflex", "Grand Finale", "Concentrate",
                "Reprogram", "Claw", "Scrape", "Hello World", "Blizzard", "Thunder Strike", "Amplify", "Meteor Strike", "Stack",
                "Alpha", "Pressure Points", "PathToVictory", "Study", "Fasting2", "ConjureBlade", "ForeignInfluence", "BowlingBash"
        };
        for (String id : cTier) CARD_TIER.put(id, Integer.valueOf(42));

        // Boss Relics
        BOSS_RELIC_TIER.put("Runic Pyramid", 98);
        BOSS_RELIC_TIER.put("Snecko Eye", 92);
        BOSS_RELIC_TIER.put("Coffee Dripper", 90);
        BOSS_RELIC_TIER.put("Cursed Key", 88);
        BOSS_RELIC_TIER.put("Fusion Hammer", 86);
        BOSS_RELIC_TIER.put("SlaversCollar", 85);
        BOSS_RELIC_TIER.put("Philosopher's Stone", 82);
        BOSS_RELIC_TIER.put("Sozu", 80);
        BOSS_RELIC_TIER.put("Velvet Choker", 32);
        BOSS_RELIC_TIER.put("Astrolabe", 82);
        BOSS_RELIC_TIER.put("Pandora's Box", 84);
        BOSS_RELIC_TIER.put("Empty Cage", 78);
        BOSS_RELIC_TIER.put("Black Star", 72);
        BOSS_RELIC_TIER.put("SacredBark", 70);
        BOSS_RELIC_TIER.put("Calling Bell", 68);
        BOSS_RELIC_TIER.put("Tiny House", 55);
        BOSS_RELIC_TIER.put("Busted Crown", 45);
        BOSS_RELIC_TIER.put("Ectoplasm", 48);
        BOSS_RELIC_TIER.put("Runic Dome", 40);
        BOSS_RELIC_TIER.put("Mark of Pain", 74);
        BOSS_RELIC_TIER.put("Black Blood", 78);
        BOSS_RELIC_TIER.put("Runic Cube", 76);
        BOSS_RELIC_TIER.put("Ring of the Serpent", 76);
        BOSS_RELIC_TIER.put("WristBlade", 78);
        BOSS_RELIC_TIER.put("HoveringKite", 74);
        BOSS_RELIC_TIER.put("FrozenCore", 78);
        BOSS_RELIC_TIER.put("Inserter", 80);
        BOSS_RELIC_TIER.put("Nuclear Battery", 82);
        BOSS_RELIC_TIER.put("HolyWater", 84);
        BOSS_RELIC_TIER.put("VioletLotus", 112);
        BOSS_RELIC_TIER.put("VioletLotus", 90);
    }

    // ==================== 1. 选牌与跳过评估 ====================

    public static CardDecision pickCardReward(List<AbstractCard> offered, boolean canSkip, boolean hasSingingBowl) {
        if (offered == null || offered.isEmpty()) {
            return new CardDecision(null, hasSingingBowl, 0, hasSingingBowl ? "歌颂碗 +2 最大生命" : "跳过选牌");
        }
        AbstractPlayer p = AbstractDungeon.player;
        String ch = p != null && p.chosenClass != null ? p.chosenClass.name() : "IRONCLAD";
        int act = Math.max(1, AbstractDungeon.actNum);
        List<AbstractCard> deck = (p != null && p.masterDeck != null) ? p.masterDeck.group : Collections.<AbstractCard>emptyList();
        int sz = deck.size();

        int skipThreshold;
        if (!canSkip) {
            skipThreshold = Integer.MIN_VALUE;
        } else if ("WATCHER".equals(ch)) {
            skipThreshold = sz <= 11 ? 76 : (sz <= 13 ? 88 : (sz <= 15 ? 102 : 116));
        } else {
            boolean coreReady = isDeckCoreReady(ch, deck);
            if (coreReady) {
                skipThreshold = sz <= 16 ? 78 : (sz <= 21 ? 90 : (sz <= 26 ? 100 : 110));
            } else {
                // 核心尚未凑齐时走 22~32 张攻防抽长均衡中大卡组，不盲目硬跳过！
                skipThreshold = sz <= 15 ? 62 : (sz <= 21 ? 74 : (sz <= 27 ? 82 : (sz <= 33 ? 90 : 102)));
            }
        }
        if (hasSingingBowl && canSkip) {
            skipThreshold += 8; // 有歌颂碗时稍提高抓牌门槛，换 +2 最大生命
        }

        AbstractCard best = null;
        int bestScore = skipThreshold;
        for (int i = 0; i < offered.size(); i++) {
            AbstractCard c = offered.get(i);
            if (c == null) continue;
            int sc = scoreCardForDeck(c, ch, act, deck);
            if (sc > bestScore) {
                bestScore = sc;
                best = c;
            }
        }
        if (best != null) {
            return new CardDecision(best, false, bestScore, "抓牌「" + best.name + "」(" + bestScore + "分)");
        }
        if (hasSingingBowl && canSkip) {
            return new CardDecision(null, true, skipThreshold, "使用歌颂碗 (+2 最大生命)");
        }
        return new CardDecision(null, false, skipThreshold, "跳过选牌(保持牌组精简 " + sz + " 张)");
    }

    private static boolean isDeckCoreReady(String ch, List<AbstractCard> deck) {
        if (deck == null || deck.isEmpty()) return false;
        int sz = deck.size();
        int qBlock = 0, draw = 0, scale = 0, ironEx = 0, focus = 0, frost = 0, dark = 0, poison = 0, shivGen = 0;
        boolean hasCorr = false, hasCat = false, hasAcc = false;
        for (int i = 0; i < deck.size(); i++) {
            AbstractCard d = deck.get(i);
            if (d == null || d.cardID == null) continue;
            String id = d.cardID;
            if (QUALITY_BLOCK.contains(id)) qBlock++;
            if (DRAW_CYCLE.contains(id)) draw++;
            if (SCALING_CARDS.contains(id)) scale++;
            if ("Corruption".equals(id)) { hasCorr = true; ironEx++; }
            else if ("Feel No Pain".equals(id) || "Dark Embrace".equals(id)) ironEx++;
            if ("Defragment".equals(id) || "Biased Cognition".equals(id)) focus++;
            if ("Glacier".equals(id) || "Cold Snap".equals(id) || "Coolheaded".equals(id) || "Chill".equals(id)) frost++;
            if ("Darkness".equals(id) || "Doom and Gloom".equals(id)) dark++;
            if (SILENT_POISON_SRC.contains(id)) poison++;
            if (SILENT_SHIV_GEN.contains(id)) shivGen++;
            if ("Catalyst".equals(id)) hasCat = true;
            if ("Accuracy".equals(id)) hasAcc = true;
        }
        if ("IRONCLAD".equals(ch)) {
            return (hasCorr && ironEx >= 2) || (scale >= 3 && qBlock >= 5 && draw >= 3 && sz >= 18);
        }
        if ("DEFECT".equals(ch)) {
            return focus >= 2 && frost >= 3 && draw >= 3 && (scale >= 3 || dark >= 1);
        }
        if ("THE_SILENT".equals(ch)) {
            return ((poison >= 2 && hasCat) || (shivGen >= 2 && hasAcc)) && qBlock >= 5 && draw >= 4;
        }
        return false;
    }

    public static int scoreCardForDeck(AbstractCard c, String ch, int act, List<AbstractCard> deck) {
        if (c == null || c.cardID == null) return 0;
        String id = c.cardID;
        int sz = deck.size();
        Integer tier = CARD_TIER.get(id);
        int sc;
        if (tier != null) {
            sc = tier.intValue();
        } else {
            // 未知卡 / Mod 卡兜底评分：按稀有度给合理基准分，保证兼容任意 Mod
            if (c.rarity == AbstractCard.CardRarity.RARE) sc = 78;
            else if (c.rarity == AbstractCard.CardRarity.UNCOMMON) sc = 66;
            else if (c.rarity == AbstractCard.CardRarity.COMMON) sc = 56;
            else sc = 30;
        }
        if (c.upgraded) sc += 12;
        if (c.type == AbstractCard.CardType.CURSE || c.type == AbstractCard.CardType.STATUS) return -500;

        int copies = 0;
        int extraAttacks = 0;
        int silentAct1Dmg = 0;
        int poisonSources = 0;
        int shivGens = 0;
        int shivCards = 0;
        int orbCards = 0;
        int defectFinishers = 0;
        int hasBiased = 0;
        for (int i = 0; i < deck.size(); i++) {
            AbstractCard d = deck.get(i);
            if (d == null || d.cardID == null) continue;
            if (id.equals(d.cardID)) copies++;
            if (ACT1_FRONTLOAD.contains(d.cardID)) extraAttacks++;
            if (SILENT_ACT1_DMG.contains(d.cardID)) silentAct1Dmg++;
            if (SILENT_POISON_SRC.contains(d.cardID)) poisonSources++;
            if (SILENT_SHIV_GEN.contains(d.cardID)) shivGens++;
            if (SILENT_SHIV_CORE.contains(d.cardID)) shivCards++;
            if (DEFECT_ORB_CORE.contains(d.cardID)) orbCards++;
            if (DEFECT_FINISHER.contains(d.cardID)) defectFinishers++;
            if ("Biased Cognition".equals(d.cardID)) hasBiased++;
        }

        boolean needAct1Dmg = !"WATCHER".equals(ch) && act == 1
                && ("THE_SILENT".equals(ch) ? silentAct1Dmg < 3 : extraAttacks < 2);
        boolean allowDup = false;
        if ("THE_SILENT".equals(ch)) {
            int bladeDanceCnt = 0;
            for (int i = 0; i < deck.size(); i++) {
                AbstractCard d = deck.get(i);
                if (d != null && "Blade Dance".equals(d.cardID)) bladeDanceCnt++;
            }
            boolean poisonLean = poisonSources >= 2 && bladeDanceCnt == 0;
            boolean shivLean = bladeDanceCnt >= 1 || shivGens >= 2;
            if (act == 1 && silentAct1Dmg < 3) {
                if (SILENT_ACT1_DMG.contains(id)) sc += 56;
                else if (SILENT_ZERO_DMG_SETUP.contains(id)) sc -= 36;
            }
            if ("Glass Knife".equals(id) && act >= 2) sc -= 22;
            if ("Backstab".equals(id) && act >= 2) sc -= 22;
            if ("Dagger Throw".equals(id) && act >= 2) sc -= 24;
            if ("Bouncing Flask".equals(id)) sc -= 35;
            if ("A Thousand Cuts".equals(id)) sc -= 32;
            if ("Prepared".equals(id) && !c.upgraded) sc -= 28;
            if ("Catalyst".equals(id)) {
                if (poisonSources == 0) sc -= 120;
                else if (copies >= 2) sc -= 65;
                else { sc += 38 + Math.min(2, poisonSources) * 8; allowDup = true; }
            } else if ("Accuracy".equals(id)) {
                if (bladeDanceCnt == 0 && shivGens < 2) sc -= 120;
                else if (poisonLean) sc -= 65;
                else if (copies >= 2) sc -= 65;
                else { sc += 32 + Math.min(2, bladeDanceCnt + shivGens) * 6; allowDup = true; }
            } else if ("Terror".equals(id)) {
                if (copies >= 1) sc -= 80;
                else if (shivLean || act <= 2) sc += 34;
            } else if ("Burst".equals(id)) {
                if (copies >= 1) sc -= 65;
                else if (act >= 2) sc += 26;
            } else if ("Venomology".equals(id)) {
                if (copies >= 1) sc -= 55;
                else sc += 24;
            } else if ("Well Laid Plans".equals(id) || "Malaise".equals(id)) {
                if (copies >= 1) sc -= 60;
                else sc += 24;
            } else if ("Wraith Form v2".equals(id) || "Footwork".equals(id) || "Adrenaline".equals(id)) {
                if (copies >= 2) sc -= 55;
                else { sc += (act >= 2 ? 24 : 10); allowDup = true; }
            } else if ("PiercingWail".equals(id) || "Acrobatics".equals(id) || "Backflip".equals(id)) {
                if (copies >= 2) sc -= 45;
                else allowDup = true;
            } else if (SILENT_POISON_SRC.contains(id)) {
                if (shivLean && !"Corpse Explosion".equals(id)) sc -= 24;
                else if (poisonSources >= 1) sc += 22;
            }
            if (SILENT_SHIV_CORE.contains(id) && !"Accuracy".equals(id) && !"A Thousand Cuts".equals(id)) {
                if (poisonLean) sc -= 18;
                else if (shivLean || shivCards >= 1) {
                    sc += 22;
                    if ("Blade Dance".equals(id)) allowDup = true;
                }
            }
        } else if ("DEFECT".equals(ch)) {
            int darkSources = 0;
            for (int i = 0; i < deck.size(); i++) {
                AbstractCard d = deck.get(i);
                if (d != null && ("Darkness".equals(d.cardID) || "Doom and Gloom".equals(d.cardID))) darkSources++;
            }
            if ("Hyperbeam".equals(id) && orbCards >= 1) sc -= 120;
            if ("Self Repair".equals(id)) {
                if (copies >= 1) sc -= 45; else sc += 28;
            }
            if ("Genetic Algorithm".equals(id)) {
                if (copies >= 1) sc -= 45; else if (act <= 2) sc += 32; else sc += 10;
            }
            if ("Buffer".equals(id) || "Fission".equals(id) || "Seek".equals(id)) {
                if (copies >= 1) sc -= 55; else sc += (act >= 2 ? 24 : 14);
            }
            if ("Echo Form".equals(id)) {
                if (copies >= 1) sc -= 90; else if (act == 1) sc -= 22; else sc += 36;
            }
            if ("Capacitor".equals(id)) {
                if (copies >= 1) sc -= 80; else if (act == 1) sc -= 16; else sc += 40;
            }
            if ("Darkness".equals(id)) {
                if (copies >= 2) sc -= 85; else if (act == 1) sc -= 16; else sc += (darkSources == 0 ? 44 : 12);
            }
            if ("Doom and Gloom".equals(id)) {
                if (copies >= 2) sc -= 55; else if (darkSources == 0) sc += (act >= 2 ? 40 : 28); else allowDup = true;
            }
            if ("Multi-Cast".equals(id)) {
                if (copies >= 1) sc -= 90; else if (act >= 2 && darkSources >= 1) sc += 34; else sc -= 45;
            }
            if ("Loop".equals(id)) {
                if (copies >= 2) sc -= 65; else if (act >= 2) sc += (copies == 0 ? 28 : 8);
            }
            if ("Static Discharge".equals(id)) {
                if (copies >= 1) sc -= 65; else if (act >= 2) sc += 28;
            }
            if (DEFECT_ORB_CORE.contains(id) && orbCards >= 1) {
                sc += 10;
                if ("Defragment".equals(id) || "Glacier".equals(id) || "Coolheaded".equals(id)
                        || "Biased Cognition".equals(id) || "Conserve Battery".equals(id)) {
                    allowDup = true;
                }
            }
            if (("Ball Lightning".equals(id) || "Glacier".equals(id)) && copies >= 2) sc -= 28;
            if (DEFECT_FINISHER.contains(id) && defectFinishers < 3 && copies == 0) sc += 22;
            if ("Core Surge".equals(id) && hasBiased > 0) sc += 34;
        } else if ("IRONCLAD".equals(ch)) {
            int ironStrSrc = 0;
            for (int i = 0; i < deck.size(); i++) {
                AbstractCard d = deck.get(i);
                if (d != null && ("Inflame".equals(d.cardID) || "Demon Form".equals(d.cardID) || "Spot Weakness".equals(d.cardID))) ironStrSrc++;
            }
            if ("Cleave".equals(id)) sc -= 22;
            if ("Corruption".equals(id)) {
                if (copies >= 1) sc -= 120; else if (act == 1) sc -= 20; else sc += 20;
            }
            if ("Spot Weakness".equals(id) && copies == 0) sc += (ironStrSrc == 0 ? 22 : 6);
            if ("Limit Break".equals(id)) {
                if (ironStrSrc == 0) sc -= 60; else if (copies == 0) sc += 26;
            }
            if ("Shrug It Off".equals(id) || "Offering".equals(id) || "Feel No Pain".equals(id)
                    || "Disarm".equals(id) || "True Grit".equals(id) || "Pommel Strike".equals(id)) {
                if (copies < 2) allowDup = true;
            }
        } else if ("WATCHER".equals(ch)) {
            int wCalm1 = 0, wCoreDmg = 0, wDraw = 0;
            for (int i = 0; i < deck.size(); i++) {
                AbstractCard d = deck.get(i);
                if (d == null || d.cardID == null) continue;
                String did = d.cardID;
                if ("InnerPeace".equals(did) || "FearNoEvil".equals(did)) wCalm1++;
                if ("Tantrum".equals(did) || "Wallop".equals(did) || "CutThroughFate".equals(did)
                        || "EmptyFist".equals(did) || "BowlingBash".equals(did) || "WheelKick".equals(did)
                        || "Conclude".equals(did) || "ReachHeaven".equals(did) || "CarveReality".equals(did)
                        || "SandsOfTime".equals(did) || "Ragnarok".equals(did) || "FlurryOfBlows".equals(did)) {
                    wCoreDmg++;
                }
                if ("Adaptation".equals(did) || "EmptyMind".equals(did) || "Scrawl".equals(did)
                        || "CutThroughFate".equals(did) || "WheelKick".equals(did) || "Sanctity".equals(did)) {
                    wDraw++;
                }
            }
            if ("Adaptation".equals(id)) {
                if (copies >= 2) sc -= 80; else { sc += 52; allowDup = true; }
            } else if ("MentalFortress".equals(id)) {
                if (copies >= 2) sc -= 75; else { sc += 46; allowDup = true; }
            } else if ("TalkToTheHand".equals(id)) {
                if (copies >= 2) sc -= 75; else { sc += 42; allowDup = true; }
            } else if ("InnerPeace".equals(id) || "FearNoEvil".equals(id)) {
                if (wCalm1 >= 2) sc -= 55; else { sc += (wCalm1 == 0 ? 52 : 38); allowDup = true; }
            } else if ("Tantrum".equals(id)) {
                if (copies >= 2) sc -= 70; else { sc += (copies == 0 ? 48 : 14); allowDup = true; }
            } else if ("Scrawl".equals(id)) {
                if (copies >= 1) sc -= 75; else sc += 44;
            } else if ("Vault".equals(id)) {
                if (copies >= 1) sc -= 75; else sc += 38;
            } else if ("EmptyMind".equals(id)) {
                if (copies >= 2) sc -= 65; else { sc += 34; allowDup = true; }
            } else if ("Halt".equals(id)) {
                if (copies >= 1) sc -= 60; else sc += 22;
            } else if ("Wallop".equals(id) || "CutThroughFate".equals(id) || "EmptyFist".equals(id) || "BowlingBash".equals(id)) {
                // 关键修复：全幕保底至少 1~2 张真正输出/过牌打击（不再限第 1 幕！防止只带暴怒+2打击裸打第 2 幕 Boss）
                if (wCoreDmg < 2 && copies == 0) sc += 36;
                else if ("CutThroughFate".equals(id) && wDraw < 2 && copies == 0) sc += 24;
                else sc -= 36;
            } else if ("WheelKick".equals(id) || "Conclude".equals(id) || "ReachHeaven".equals(id)
                    || "CarveReality".equals(id) || "FlurryOfBlows".equals(id) || "SandsOfTime".equals(id)) {
                if (wCoreDmg == 0 && copies == 0) sc += 28;
                else if (wCoreDmg < 2 && act == 1 && copies == 0) sc += 16;
                else sc -= 48;
            } else if ("ClearTheMind".equals(id) || "Meditate".equals(id)) {
                // 缺 1 费平静时允许拿 1 张宁静/冥想过渡，避免全牌库只有 2 费警惕卡死节奏
                if (wCalm1 == 0 && copies == 0) sc += 18;
                else sc -= 55;
            } else if ("Sanctity".equals(id)) {
                if (wDraw < 2 && copies == 0) sc += 16;
                else sc -= 45;
            } else if ("Protect".equals(id) || "ThirdEye".equals(id)
                    || "Crescendo".equals(id) || "Wireheading".equals(id)
                    || "DeceiveReality".equals(id)
                    || "LessonLearned".equals(id) || "Omniscience".equals(id) || "Ragnarok".equals(id)
                    || "Blasphemy".equals(id) || "CrushJoints".equals(id) || "EmptyBody".equals(id)) {
                sc -= 55;
            }
        }

        // 6 维均衡缺口补强（第 1 幕缺前置输出时先保命拿攻击，满足后再按 6 维均衡补齐大卡组！）
        if (!"WATCHER".equals(ch)) {
            if (needAct1Dmg) {
                boolean isAct1Hit = "THE_SILENT".equals(ch) ? SILENT_ACT1_DMG.contains(id) : ACT1_FRONTLOAD.contains(id);
                if (isAct1Hit) sc += 56;
                else sc -= 24;
            } else {
                int qBlock = 0, draw = 0, scale = 0, aoe = 0;
                for (int i = 0; i < deck.size(); i++) {
                    AbstractCard d = deck.get(i);
                    if (d == null || d.cardID == null) continue;
                    if (QUALITY_BLOCK.contains(d.cardID)) qBlock++;
                    if (DRAW_CYCLE.contains(d.cardID)) draw++;
                    if (SCALING_CARDS.contains(d.cardID)) scale++;
                    if (AOE_CARDS.contains(d.cardID)) aoe++;
                }
                if (QUALITY_BLOCK.contains(id) && qBlock < Math.max(3, sz / 4)) sc += 22;
                if (DRAW_CYCLE.contains(id) && draw < Math.max(2, sz / 5)) sc += (sz >= 20 ? 26 : 20);
                if (SCALING_CARDS.contains(id) && scale < (act == 1 ? 1 : (act == 2 ? 3 : 4)) && copies == 0) sc += 22;
                if (AOE_CARDS.contains(id) && aoe == 0 && act <= 2) sc += 22;
                if (UNIVERSAL_GLUE.contains(id) && copies < (allowDup ? 2 : 1)) sc += 14;
            }
        }

        sc -= copies * (allowDup ? 16 : 34);
        if (ULTRA_CORE.contains(id) && copies == 0 && !needAct1Dmg) sc += 12;
        if (!"WATCHER".equals(ch) && !needAct1Dmg && ACT1_FRONTLOAD.contains(id)) {
            if (act == 1 && extraAttacks < 4 && copies == 0) sc += 16;
            else if (extraAttacks >= 4 && !allowDup && !QUALITY_BLOCK.contains(id) && !DRAW_CYCLE.contains(id)
                    && !"Doom and Gloom".equals(id) && !"Immolate".equals(id) && !"Fiend Fire".equals(id)) sc -= 28;
        }
        if (act == 1 && SLOW_POWERS.contains(id)) sc -= (copies >= 1 ? 65 : 26);
        if (copies >= (allowDup ? 3 : 2)) sc -= 50;
        return sc;
    }

    // ==================== 2. Boss 遗物决策 ====================

    public static AbstractRelic pickBossRelic(List<AbstractRelic> relics) {
        if (relics == null || relics.isEmpty()) return null;
        AbstractPlayer p = AbstractDungeon.player;
        String ch = p != null && p.chosenClass != null ? p.chosenClass.name() : "IRONCLAD";
        int curEnergy = p != null && p.energy != null ? p.energy.energyMaster : 3;
        boolean hasSustain = p != null && (p.hasRelic("Burning Blood") || p.hasRelic("Black Blood")
                || p.hasRelic("Meat on the Bone") || p.hasRelic("MealTicket") || p.hasRelic("Eternal Feather"));

        AbstractRelic best = relics.get(0);
        int bestSc = Integer.MIN_VALUE;
        for (int i = 0; i < relics.size(); i++) {
            AbstractRelic r = relics.get(i);
            if (r == null) continue;
            int sc = BOSS_RELIC_TIER.containsKey(r.relicId) ? BOSS_RELIC_TIER.get(r.relicId).intValue() : 65;
            if (curEnergy <= 3 && isEnergyBossRelic(r.relicId)) sc += 18;
            if ("Coffee Dripper".equals(r.relicId) && !hasSustain) sc -= 22;
            // 天鹅绒项圈把每回合锁死在 6 张牌以内，直接卡死后期消耗/过牌/小刀/姿态体系，全职业强力避开！
            if ("Velvet Choker".equals(r.relicId)) {
                if ("THE_SILENT".equals(ch) || "WATCHER".equals(ch)) sc -= 40;
                else if ("DEFECT".equals(ch)) sc -= 28;
                else sc -= 22;
            }
            if ("Snecko Eye".equals(r.relicId) && "WATCHER".equals(ch)) sc -= 25;
            if ("WATCHER".equals(ch)) {
                if ("VioletLotus".equals(r.relicId)) sc += 12; // 紫莲花是观者退出平静+3费无限核心，绝对第一顺位！
                if ("Empty Cage".equals(r.relicId)) sc += 16;  // 观者精简删 2 废牌价值极高
                if ("Pandora's Box".equals(r.relicId)) sc += 8;
                if ("Cursed Key".equals(r.relicId)) sc -= 16;  // 观者薄牌库极怕诅咒污染循环
            }
            if ("Snecko Eye".equals(r.relicId) && p != null && p.hasRelic("Runic Pyramid")) sc -= 80;
            if ("Runic Pyramid".equals(r.relicId) && p != null && p.hasRelic("Snecko Eye")) sc -= 80;
            if ("Sozu".equals(r.relicId) && p != null && p.hasRelic("White Beast Statue")) sc -= 25;
            if ("Busted Crown".equals(r.relicId) && AbstractDungeon.actNum == 1) sc -= 20;
            if (sc > bestSc) {
                bestSc = sc;
                best = r;
            }
        }
        return best;
    }

    private static boolean isEnergyBossRelic(String id) {
        return "Coffee Dripper".equals(id) || "Cursed Key".equals(id) || "Fusion Hammer".equals(id)
                || "SlaversCollar".equals(id) || "Philosopher's Stone".equals(id) || "Sozu".equals(id)
                || "Busted Crown".equals(id) || "Ectoplasm".equals(id)
                || "Runic Dome".equals(id) || "Mark of Pain".equals(id) || "HoveringKite".equals(id)
                || "Nuclear Battery".equals(id);
    }

    // ==================== 3. 篝火决策 ====================

    public static AbstractCampfireOption pickCampfireOption(List<AbstractCampfireOption> options) {
        if (options == null || options.isEmpty()) return null;
        AbstractPlayer p = AbstractDungeon.player;
        int hp = p != null ? p.currentHealth : 50;
        int maxHp = p != null ? Math.max(1, p.maxHealth) : 70;
        int pct = (hp * 100) / maxHp;
        MapRoomNode currNode = AbstractDungeon.getCurrMapNode();
        int act = Math.max(1, AbstractDungeon.actNum);
        int currY = currNode != null ? currNode.y : -1;
        boolean beforeBoss = currNode != null && currY >= 13;
        int restLine = beforeBoss ? 68 : 55;
        if (p != null && p.hasRelic("Meat on the Bone") && pct >= 42 && !beforeBoss) {
            restLine = 42;
        }

        AbstractCampfireOption rest = null, smith = null, lift = null, dig = null, toke = null, recall = null, anyUsable = null;
        for (int i = 0; i < options.size(); i++) {
            AbstractCampfireOption o = options.get(i);
            if (o == null || !o.usable) continue;
            if (anyUsable == null) anyUsable = o;
            if (o instanceof RestOption) rest = o;
            else if (o instanceof SmithOption) smith = o;
            else if (o instanceof LiftOption) lift = o;
            else if (o instanceof DigOption) dig = o;
            else if (o instanceof TokeOption) toke = o;
            else if (o instanceof RecallOption) recall = o;
        }

        // 三色钥匙规划（红宝石）：开启终幕且未拿红钥匙时，第 3 幕保底必拿！
        boolean needRuby = Settings.isFinalActAvailable && !Settings.hasRubyKey && recall != null;
        if (needRuby && act == 3) {
            boolean hasLaterRest = hasFutureRestRoom(AbstractDungeon.map, currNode);
            // 若已是第 3 幕最后篝火（y>=13 或后路再无篝火），除非极限垂危(<25%HP 且后路还有火)，必须拿红钥匙见心脏！
            if (beforeBoss || !hasLaterRest) {
                if (!(rest != null && pct < 25 && hasLaterRest)) {
                    return recall;
                }
            }
            // 第 3 幕中后段血量健康且不急着回血时，可提前把红钥匙拿掉，把 Boss 前最后篝火留给敲牌/回血
            if (currY >= 9 && pct >= 76 && lift == null && smith == null) {
                return recall;
            }
        }

        if (rest != null && pct < restLine) {
            return rest;
        }
        if (lift != null && pct >= 60) {
            return lift;
        }
        if (smith != null) {
            return smith;
        }
        if (dig != null) {
            return dig;
        }
        if (toke != null) {
            return toke;
        }
        if (rest != null && hp < maxHp) {
            return rest;
        }
        if (recall != null) {
            return recall;
        }
        return anyUsable;
    }

    private static boolean hasFutureRestRoom(ArrayList<ArrayList<MapRoomNode>> map, MapRoomNode curr) {
        if (map == null || curr == null || curr.y < 0 || curr.y + 1 >= map.size()) {
            return false;
        }
        Set<MapRoomNode> frontier = new HashSet<MapRoomNode>();
        frontier.add(curr);
        for (int y = curr.y; y < map.size() - 1 && !frontier.isEmpty(); y++) {
            ArrayList<MapRoomNode> nextRow = map.get(y + 1);
            Set<MapRoomNode> nextFrontier = new HashSet<MapRoomNode>();
            for (MapRoomNode u : frontier) {
                for (int x = 0; x < nextRow.size(); x++) {
                    MapRoomNode v = nextRow.get(x);
                    if (v != null && v.getRoom() != null && u.isConnectedTo(v)) {
                        if (v.getRoom() instanceof RestRoom) {
                            return true;
                        }
                        nextFrontier.add(v);
                    }
                }
            }
            frontier = nextFrontier;
        }
        return false;
    }

    // ==================== 4. 网格选牌（升级/删牌/变化/复制） ====================

    public static List<AbstractCard> pickGridCards(List<AbstractCard> pool, int count, boolean anyNumber,
                                                   boolean forUpgrade, boolean forPurge, boolean forTransform,
                                                   String tipMsg) {
        List<AbstractCard> out = new ArrayList<AbstractCard>();
        if (pool == null || pool.isEmpty()) return out;
        AbstractPlayer p = AbstractDungeon.player;
        String ch = p != null && p.chosenClass != null ? p.chosenClass.name() : "IRONCLAD";
        int act = Math.max(1, AbstractDungeon.actNum);
        List<AbstractCard> deck = (p != null && p.masterDeck != null) ? p.masterDeck.group : pool;

        boolean wantBest = forUpgrade || isDuplicateTip(tipMsg);
        boolean wantWorst = forPurge || forTransform;
        if (!wantBest && !wantWorst) {
            wantBest = true;
        }

        final boolean keepStrikesAct1 = "THE_SILENT".equals(ch) && act == 1 && countSilentAct1Dmg(deck) < 3;
        List<AbstractCard> sorted = new ArrayList<AbstractCard>(pool);
        final boolean pickBest = wantBest;
        Collections.sort(sorted, new Comparator<AbstractCard>() {
            @Override
            public int compare(AbstractCard a, AbstractCard b) {
                int sa = pickBest ? upgradePriority(a) : removalPriority(a, keepStrikesAct1);
                int sb = pickBest ? upgradePriority(b) : removalPriority(b, keepStrikesAct1);
                return Integer.compare(sb, sa);
            }
        });

        int take = anyNumber ? Math.min(1, sorted.size()) : Math.min(Math.max(1, count), sorted.size());
        for (int i = 0; i < take; i++) {
            out.add(sorted.get(i));
        }
        return out;
    }

    private static boolean isDuplicateTip(String tip) {
        if (tip == null) return false;
        String t = tip.toLowerCase();
        return t.contains("duplicate") || t.contains("copy") || tip.contains("复制");
    }

    private static int upgradePriority(AbstractCard c) {
        if (c == null || c.cardID == null) return -999;
        if (c.type == AbstractCard.CardType.CURSE) return -500;
        String id = c.cardID;
        if ("Apotheosis".equals(id) || "Eruption".equals(id) || "Offering".equals(id)
                || "Biased Cognition".equals(id) || "Defragment".equals(id) || "Seek".equals(id)
                || "Wraith Form v2".equals(id) || "Catalyst".equals(id) || "Blade Dance".equals(id)
                || "Armaments".equals(id) || "True Grit".equals(id) || "Fission".equals(id)
                || "Adaptation".equals(id) || "Corruption".equals(id)) {
            return 200;
        }
        if ("Shockwave".equals(id) || "Feel No Pain".equals(id) || "Dark Embrace".equals(id)
                || "Disarm".equals(id) || "Well Laid Plans".equals(id) || "Footwork".equals(id)
                || "Accuracy".equals(id) || "Neutralize".equals(id) || "Calculated Gamble".equals(id)
                || "Venomology".equals(id) || "Zap".equals(id) || "Coolheaded".equals(id)
                || "Hologram".equals(id) || "Self Repair".equals(id) || "Tantrum".equals(id)
                || "MentalFortress".equals(id) || "TalkToTheHand".equals(id) || "Scrawl".equals(id)
                || "Vault".equals(id)) {
            return 170;
        }
        if (id.startsWith("Strike_") || id.startsWith("Defend_")) return 10;
        Integer t = CARD_TIER.get(id);
        int base = t != null ? t.intValue() : (c.rarity == AbstractCard.CardRarity.RARE ? 85 : 65);
        if (c.type == AbstractCard.CardType.POWER) base += 10;
        return base;
    }

    private static int removalPriority(AbstractCard c, boolean keepStrikesAct1) {
        if (c == null || c.cardID == null) return -999;
        if (c.type == AbstractCard.CardType.CURSE && !"Necronomicurse".equals(c.cardID) && !"AscendersBane".equals(c.cardID)) {
            return 300; // 优先删可删诅咒（腐朽/疼痛/羞耻/怀疑等）
        }
        String id = c.cardID;
        if (id.startsWith("Strike_")) {
            return keepStrikesAct1 ? 150 : (c.upgraded ? 180 : 220);
        }
        if (id.startsWith("Defend_")) {
            return keepStrikesAct1 ? (c.upgraded ? 185 : 225) : (c.upgraded ? 140 : 175);
        }
        Integer t = CARD_TIER.get(id);
        int tier = t != null ? t.intValue() : 60;
        return 120 - tier - (c.upgraded ? 15 : 0);
    }

    private static int countSilentAct1Dmg(List<AbstractCard> deck) {
        int n = 0;
        for (int i = 0; i < deck.size(); i++) {
            AbstractCard d = deck.get(i);
            if (d != null && d.cardID != null && SILENT_ACT1_DMG.contains(d.cardID)) n++;
        }
        return n;
    }

    // ==================== 5. 商店决策 ====================

    @SuppressWarnings("unchecked")
    public static ShopDecision decideShopAction(ShopScreen shop) {
        AbstractPlayer p = AbstractDungeon.player;
        if (shop == null || p == null) {
            return new ShopDecision(ShopDecision.LEAVE, null, "离开商店");
        }
        int gold = p.gold;
        List<AbstractCard> deck = p.masterDeck != null ? p.masterDeck.group : Collections.<AbstractCard>emptyList();
        String ch = p.chosenClass != null ? p.chosenClass.name() : "IRONCLAD";
        int act = Math.max(1, AbstractDungeon.actNum);

        // 1. 优先删诅咒或基础打击/防御
        boolean hasRemovableJunk = false;
        for (int i = 0; i < deck.size(); i++) {
            AbstractCard c = deck.get(i);
            if (c == null || c.cardID == null) continue;
            if ((c.type == AbstractCard.CardType.CURSE && !"AscendersBane".equals(c.cardID) && !"Necronomicurse".equals(c.cardID))
                    || c.cardID.startsWith("Strike_") || (deck.size() > 14 && c.cardID.startsWith("Defend_"))) {
                hasRemovableJunk = true;
                break;
            }
        }
        if (shop.purgeAvailable && hasRemovableJunk && gold >= ShopScreen.actualPurgeCost && ShopScreen.actualPurgeCost <= 150) {
            return new ShopDecision(ShopDecision.PURGE, null, "商店删牌 (" + ShopScreen.actualPurgeCost + "G)");
        }

        // 2. 买高价值遗物
        List<StoreRelic> relics = readShopRelics(shop);
        StoreRelic bestRelic = null;
        int bestRelicScore = 0;
        for (int i = 0; i < relics.size(); i++) {
            StoreRelic sr = relics.get(i);
            if (sr == null || sr.isPurchased || sr.relic == null || sr.price > gold) continue;
            int rSc = TOP_SHOP_RELICS.contains(sr.relic.relicId) ? 100 : (sr.price <= 165 ? 72 : 50);
            if ("Membership Card".equals(sr.relic.relicId)) rSc = 150;
            if ("ClockworkSouvenir".equals(sr.relic.relicId) || "OrangePellets".equals(sr.relic.relicId)) rSc = 120;
            if (rSc >= 72 && rSc > bestRelicScore) {
                bestRelicScore = rSc;
                bestRelic = sr;
            }
        }
        if (bestRelic != null) {
            return new ShopDecision(ShopDecision.RELIC, bestRelic,
                    "买遗物「" + bestRelic.relic.name + "」(" + bestRelic.price + "G)");
        }

        // 3. 卡组精简时买 S 级核心牌
        if (deck.size() <= 21) {
            List<AbstractCard> shopCards = new ArrayList<AbstractCard>();
            if (shop.coloredCards != null) shopCards.addAll(shop.coloredCards);
            if (shop.colorlessCards != null) shopCards.addAll(shop.colorlessCards);
            AbstractCard bestCard = null;
            int bestCardScore = 96; // 商店花钱买牌门槛更高，只买真核！
            for (int i = 0; i < shopCards.size(); i++) {
                AbstractCard c = shopCards.get(i);
                if (c == null || c.price <= 0 || c.price > gold) continue;
                int sc = scoreCardForDeck(c, ch, act, deck);
                if (sc > bestCardScore) {
                    bestCardScore = sc;
                    bestCard = c;
                }
            }
            if (bestCard != null) {
                return new ShopDecision(ShopDecision.CARD, bestCard,
                        "买牌「" + bestCard.name + "」(" + bestCard.price + "G)");
            }
        }

        // 4. 有空药水格且第2幕起（或低血/高金币）补优质药水
        if (hasEmptyPotionSlot(p) && !p.hasRelic("Sozu")) {
            List<StorePotion> potions = readShopPotions(shop);
            StorePotion bestPot = null;
            int bestPotSc = 0;
            for (int i = 0; i < potions.size(); i++) {
                StorePotion sp = potions.get(i);
                if (sp == null || sp.isPurchased || sp.potion == null || sp.price > gold) continue;
                if (sp.price > 85 && gold < 160) continue;
                int pSc = scorePotion(sp.potion);
                if (pSc >= 75 && pSc > bestPotSc) {
                    bestPotSc = pSc;
                    bestPot = sp;
                }
            }
            if (bestPot != null) {
                return new ShopDecision(ShopDecision.POTION, bestPot,
                        "买药水「" + bestPot.potion.name + "」(" + bestPot.price + "G)");
            }
        }

        return new ShopDecision(ShopDecision.LEAVE, null, "离开商店 (余 " + gold + "G)");
    }

    @SuppressWarnings("unchecked")
    private static List<StoreRelic> readShopRelics(ShopScreen shop) {
        try {
            Object o = Reflect.get(Reflect.find(ShopScreen.class, "relics"), shop);
            if (o instanceof List) return (List<StoreRelic>) o;
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<StorePotion> readShopPotions(ShopScreen shop) {
        try {
            Object o = Reflect.get(Reflect.find(ShopScreen.class, "potions"), shop);
            if (o instanceof List) return (List<StorePotion>) o;
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    public static boolean hasEmptyPotionSlot(AbstractPlayer p) {
        if (p == null || p.potions == null) return false;
        for (int i = 0; i < p.potions.size(); i++) {
            if (p.potions.get(i) instanceof PotionSlot) return true;
        }
        return false;
    }

    private static int scorePotion(AbstractPotion pot) {
        if (pot == null || pot.ID == null) return 0;
        String id = pot.ID;
        if ("FairyPotion".equals(id) || "GhostInAJar".equals(id) || "DuplicationPotion".equals(id)
                || "CultistPotion".equals(id) || "FocusPotion".equals(id) || "Regen Potion".equals(id)
                || "PowerPotion".equals(id) || "LiquidMemories".equals(id) || "Ambrosia".equals(id)
                || "EntropicBrew".equals(id) || "Ancient Potion".equals(id) || "Strength Potion".equals(id)
                || "Dexterity Potion".equals(id) || "Fire Potion".equals(id) || "Swift Potion".equals(id)) {
            return 90;
        }
        if ("Block Potion".equals(id) || "Energy Potion".equals(id) || "Explosive Potion".equals(id)
                || "FearPotion".equals(id) || "Weak Potion".equals(id) || "LiquidBronze".equals(id)
                || "AttackPotion".equals(id) || "SkillPotion".equals(id) || "SpeedPotion".equals(id)
                || "SteroidPotion".equals(id) || "BlessingOfTheForge".equals(id)) {
            return 78;
        }
        return 55;
    }

    // ==================== 6. 动态规划 (DP) 全图路径规划 ====================

    public static MapRoomNode pickNextMapNode(ArrayList<ArrayList<MapRoomNode>> map,
                                              MapRoomNode curr, boolean firstRoomChosen) {
        if (map == null || map.isEmpty()) return null;
        int rows = map.size();
        AbstractPlayer p = AbstractDungeon.player;
        int hpPct = p != null && p.maxHealth > 0 ? (p.currentHealth * 100) / p.maxHealth : 80;
        int gold = p != null ? p.gold : 99;
        int act = Math.max(1, AbstractDungeon.actNum);
        boolean canWinged = p != null && p.hasRelic("WingedGreaves")
                && p.getRelic("WingedGreaves").counter > 0;

        // 1. 找出所有合法候选节点：
        // - 第 1 幕开局 curr=(-1,-1)，第 2/3/4 幕开局 curr 残留为上一幕 Boss 宝箱 (-1,15) 且 firstRoomChosen=false；
        // - 一旦选过本幕第 1 层（curr.x>=0 && 0<=curr.y<rows），强制严格沿 curr.y + 1 连通边前进，绝不跳线！
        List<MapRoomNode> reachable = new ArrayList<MapRoomNode>();
        boolean atStart = (curr == null || curr.y < 0
                || (!firstRoomChosen && (curr.x < 0 || curr.y >= rows)));
        if (atStart) {
            ArrayList<MapRoomNode> row0 = map.get(0);
            for (int x = 0; x < row0.size(); x++) {
                MapRoomNode n = row0.get(x);
                if (n != null && n.hasEdges()) {
                    reachable.add(n);
                }
            }
        } else {
            int nextY = curr.y + 1;
            if (nextY >= rows) {
                return null; // 已到第 15 层（Boss 门前），由 Controller 点击 Boss 图标！
            }
            ArrayList<MapRoomNode> nextRow = map.get(nextY);
            for (int x = 0; x < nextRow.size(); x++) {
                MapRoomNode n = nextRow.get(x);
                if (n == null || n.getRoom() == null) continue;
                if (curr.isConnectedTo(n) || (canWinged && curr.wingedIsConnectedTo(n))) {
                    reachable.add(n);
                }
            }
        }
        if (reachable.isEmpty()) return null;
        if (reachable.size() == 1) return reachable.get(0);

        // 2. 二维自底向上 DP：dp[node][e] 表示从 node 走到 Boss、恰好再打 e(0..3) 个精英时的最优路线总分。
        // 严格落实“每幕至少打 2 个精英”保底战力规划（持有昆虫标本/黑星时目标 3 精英），避免开局误入 0~1 精英贫瘠路线！
        boolean eliteRelicBoost = p != null && (p.hasRelic("PreservedInsect") || p.hasRelic("Black Star"));
        int elitesDone = countTakenElitesThisAct(map, curr);
        int targetElites = eliteRelicBoost ? 3 : 2;
        int elitesNeeded = Math.max(0, targetElites - elitesDone);
        final int MAX_E = 3;

        Map<MapRoomNode, double[]> dp = new HashMap<MapRoomNode, double[]>();
        for (int y = rows - 1; y >= 0; y--) {
            ArrayList<MapRoomNode> row = map.get(y);
            for (int x = 0; x < row.size(); x++) {
                MapRoomNode n = row.get(x);
                if (n == null || n.getRoom() == null) continue;
                boolean isElite = (n.getRoom() instanceof MonsterRoomElite);
                double selfVal = scoreMapNode(n, hpPct, gold, act, y, eliteRelicBoost, elitesNeeded);
                double[] cur = new double[MAX_E + 1];
                Arrays.fill(cur, Double.NEGATIVE_INFINITY);

                boolean hasChild = false;
                if (y + 1 < rows) {
                    ArrayList<MapRoomNode> nr = map.get(y + 1);
                    for (int nx = 0; nx < nr.size(); nx++) {
                        MapRoomNode child = nr.get(nx);
                        if (child != null && n.isConnectedTo(child) && dp.containsKey(child)) {
                            hasChild = true;
                            double[] cd = dp.get(child);
                            for (int ce = 0; ce <= MAX_E; ce++) {
                                if (cd[ce] == Double.NEGATIVE_INFINITY) continue;
                                int ne = Math.min(MAX_E, ce + (isElite ? 1 : 0));
                                double candVal = selfVal + 0.90 * cd[ce];
                                if (candVal > cur[ne]) {
                                    cur[ne] = candVal;
                                }
                            }
                        }
                    }
                }
                if (!hasChild) {
                    int ne = isElite ? 1 : 0;
                    cur[ne] = selfVal;
                }
                dp.put(n, cur);
            }
        }

        MapRoomNode best = reachable.get(0);
        double bestVal = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < reachable.size(); i++) {
            MapRoomNode cand = reachable.get(i);
            double v;
            double[] arr = dp.get(cand);
            if (arr != null) {
                v = Double.NEGATIVE_INFINITY;
                for (int e = 0; e <= MAX_E; e++) {
                    if (arr[e] == Double.NEGATIVE_INFINITY) continue;
                    double total = arr[e] + eliteQuotaBonus(e, elitesNeeded, hpPct, eliteRelicBoost);
                    if (total > v) {
                        v = total;
                    }
                }
            } else {
                v = scoreMapNode(cand, hpPct, gold, act, cand.y, eliteRelicBoost, elitesNeeded);
            }
            // 仅在“下一步立刻撞精英且当前极限残血”时临时避险，绝不影响远期走火+精英的整体规划！
            if (cand.getRoom() instanceof MonsterRoomElite) {
                boolean dangerousBurning = cand.hasEmeraldKey && act <= 2 && hpPct < 58;
                if (hpPct < 42 || dangerousBurning) {
                    v -= 120.0;
                } else if (hpPct < 52 && !eliteRelicBoost) {
                    v -= 45.0;
                }
            }
            // 尽量不浪费飞翼靴次数，仅在明显更优时使用
            if (firstRoomChosen && curr != null && !curr.isConnectedTo(cand)) {
                v -= 18.0;
            }
            if (v > bestVal) {
                bestVal = v;
                best = cand;
            }
        }
        return best;
    }

    private static int countTakenElitesThisAct(ArrayList<ArrayList<MapRoomNode>> map, MapRoomNode curr) {
        int count = 0;
        if (map == null) return 0;
        for (int y = 0; y < map.size(); y++) {
            ArrayList<MapRoomNode> row = map.get(y);
            if (row == null) continue;
            for (int x = 0; x < row.size(); x++) {
                MapRoomNode n = row.get(x);
                if (n != null && (n.taken || n == curr) && n.getRoom() instanceof MonsterRoomElite) {
                    count++;
                }
            }
        }
        return count;
    }

    private static double eliteQuotaBonus(int futureElites, int elitesNeeded, int hpPct, boolean eliteRelicBoost) {
        int met = Math.min(futureElites, elitesNeeded);
        double bonus = 0.0;
        // 每幕保底前 2 个精英给予强硬达标奖励，确保开局就选进 ≥2 精英的线路！
        if (met >= 1) bonus += 115.0;
        if (met >= 2) bonus += 105.0;
        if (met >= 3) bonus += 70.0; // 昆虫标本 / 黑星第 3 精英额外冲刺奖
        int extra = futureElites - met;
        if (extra > 0 && (hpPct >= 68 || eliteRelicBoost)) {
            bonus += extra * (eliteRelicBoost ? 45.0 : 28.0);
        }
        return bonus;
    }

    private static double scoreMapNode(MapRoomNode n, int hpPct, int gold, int act, int y,
                                       boolean eliteRelicBoost, int elitesNeeded) {
        AbstractRoom r = n.getRoom();
        boolean needEmerald = Settings.isFinalActAvailable && !Settings.hasEmeraldKey;
        boolean needRuby = Settings.isFinalActAvailable && !Settings.hasRubyKey;
        if (r instanceof RestRoom) {
            double rubyBonus = (act == 3 && needRuby) ? 12.0 : 0.0;
            if (act == 1) {
                if (hpPct < 55) return 40.0;
                if (hpPct < 75) return 28.0;
                return 24.0; // 第1幕敲牌价值极高
            }
            if (hpPct < 58) return 42.0 + rubyBonus;
            if (hpPct < 75) return 28.0 + rubyBonus;
            return 23.0 + rubyBonus;
        }
        if (r instanceof MonsterRoomElite) {
            // 三色钥匙规划（绿宝石）：第 3 幕未拿绿钥匙时，火精英给予超高权重确保路线必过！
            if (n.hasEmeraldKey && needEmerald) {
                if (act == 3) {
                    return 360.0;
                }
                if (act == 2) {
                    if (hpPct >= 72 && y >= 5) return 50.0;
                    if (hpPct >= 62) return 26.0;
                    return -12.0;
                }
                // 第 1 幕火精英风险极高，仅后期满血或有昆虫标本时打，其余避开
                return (y >= 8 && (hpPct >= 84 || (eliteRelicBoost && hpPct >= 70))) ? 26.0 : -18.0;
            }
            double relicBoost = eliteRelicBoost ? 16.0 : 0.0;
            double quotaPush = elitesNeeded > 0 ? 10.0 : 0.0;
            if (act == 1) {
                if (y <= 5) {
                    // 第 1 幕 6 层前允许高血量或昆虫标本开冲，但鼓励前 3 层先打小怪
                    if (hpPct >= 72 || eliteRelicBoost) return 28.0 + relicBoost;
                    return hpPct >= 58 ? 16.0 + relicBoost : -12.0;
                }
                if (hpPct >= 68 || eliteRelicBoost) return 38.0 + relicBoost + quotaPush;
                if (hpPct >= 52) return 24.0 + relicBoost + quotaPush;
                return -10.0 + quotaPush;
            }
            if (act == 2) {
                if (hpPct >= 68 || eliteRelicBoost) return 36.0 + relicBoost + quotaPush;
                if (hpPct >= 52) return 20.0 + relicBoost + quotaPush;
                return -12.0 + quotaPush;
            }
            // 第 3 幕正常精英
            if (hpPct >= 66 || eliteRelicBoost) return 34.0 + relicBoost + quotaPush;
            if (hpPct >= 50) return 18.0 + relicBoost + quotaPush;
            return -12.0 + quotaPush;
        }
        if (r instanceof ShopRoom) {
            // 金币充裕时商店高优（删基础牌 + 买核心遗物/药水），穷时不白跑
            if (gold >= 240) return 32.0;
            if (gold >= 140) return 20.0;
            if (gold >= 90) return 10.0;
            return 2.0;
        }
        if (r instanceof TreasureRoom) {
            return (act == 3 && Settings.isFinalActAvailable && !Settings.hasSapphireKey) ? 30.0 : 22.0;
        }
        if (r instanceof EventRoom) {
            // 第 1 幕少钻无收益问号房，把楼层留给小怪抓牌与精英；第 2 幕事件质量高（吸血鬼/幽灵/删牌/升级）
            if (act == 1) return y <= 2 ? 10.0 : 11.0;
            if (act == 2) return 19.0;
            return 16.0;
        }
        if (r instanceof MonsterRoom) {
            // 第 1 幕前 3 层简单池小怪抓齐核心输出牌是高胜率根基！
            if (act == 1 && y <= 2) return 26.0;
            if (act == 1) return hpPct >= 55 ? 17.0 : 9.0;
            if (act == 2) return hpPct >= 68 ? 14.0 : 7.0;
            return hpPct >= 65 ? 15.0 : 8.0;
        }
        return 8.0;
    }

    public static String describeMapNode(MapRoomNode n) {
        if (n == null || n.getRoom() == null) return "Boss房";
        AbstractRoom r = n.getRoom();
        String type = (r instanceof MonsterRoomElite) ? (n.hasEmeraldKey ? "火精英" : "精英")
                : (r instanceof RestRoom) ? "篝火"
                : (r instanceof ShopRoom) ? "商店"
                : (r instanceof TreasureRoom) ? "宝箱"
                : (r instanceof EventRoom) ? "事件"
                : "战斗";
        return type + "(" + n.x + "," + (n.y + 1) + ")";
    }

    // ==================== 7. 战利品界面判定 ====================

    public static boolean shouldTakeReward(RewardItem item) {
        if (item == null || item.isDone || item.ignoreReward) return false;
        if (item.type == RewardItem.RewardType.GOLD || item.type == RewardItem.RewardType.STOLEN_GOLD) {
            return true;
        }
        if (item.type == RewardItem.RewardType.RELIC) {
            // 三色钥匙规划（蓝宝石）：若此遗物与蓝钥匙互斥，且决定优先拿蓝钥匙，则跳过此遗物让循环点蓝钥匙！
            if (item.relicLink != null
                    && item.relicLink.type == RewardItem.RewardType.SAPPHIRE_KEY
                    && !item.relicLink.isDone
                    && shouldPreferSapphireKey(item)) {
                return false;
            }
            return true;
        }
        if (item.type == RewardItem.RewardType.CARD) {
            return true;
        }
        if (item.type == RewardItem.RewardType.POTION) {
            return hasEmptyPotionSlot(AbstractDungeon.player);
        }
        if (item.type == RewardItem.RewardType.EMERALD_KEY) {
            return true;
        }
        if (item.type == RewardItem.RewardType.SAPPHIRE_KEY) {
            return item.relicLink == null || item.relicLink.isDone || shouldPreferSapphireKey(item.relicLink);
        }
        return false;
    }

    private static boolean shouldPreferSapphireKey(RewardItem linkedRelicItem) {
        if (!Settings.isFinalActAvailable || Settings.hasSapphireKey) {
            return false;
        }
        int act = Math.max(1, AbstractDungeon.actNum);
        // 第 3 幕中段宝箱是进心脏前最后保底机会，无条件优先拿蓝钥匙！
        if (act >= 3) {
            return true;
        }
        // 第 1 / 2 幕若箱子开出低价值弱遗物，提前顺手换掉蓝钥匙，把第 3 幕宝箱留给强遗物！
        if (linkedRelicItem == null || linkedRelicItem.relic == null) {
            return false;
        }
        String rid = linkedRelicItem.relic.relicId;
        if (WEAK_CHEST_RELICS.contains(rid)) {
            return true;
        }
        if ("Unceasing Top".equals(rid)
                && (AbstractDungeon.player == null || AbstractDungeon.player.chosenClass != AbstractPlayer.PlayerClass.WATCHER)) {
            return true;
        }
        return false;
    }

    // ==================== 8. Neow & 全事件双语安全评估 ====================

    public static int pickEventOption(String eventClassName, List<LargeDialogOptionButton> options) {
        if (options == null || options.isEmpty()) return -1;
        AbstractPlayer p = AbstractDungeon.player;
        int hpPct = p != null && p.maxHealth > 0 ? (p.currentHealth * 100) / p.maxHealth : 80;
        int gold = p != null ? p.gold : 0;

        int bestIdx = -1;
        int bestSc = Integer.MIN_VALUE;
        for (int i = 0; i < options.size(); i++) {
            LargeDialogOptionButton btn = options.get(i);
            if (btn == null || btn.isDisabled) continue;
            String raw = btn.msg == null ? "" : btn.msg;
            String clean = stripTags(raw);
            int sc = scoreEventOption(eventClassName, clean, hpPct, gold, i, options.size());
            if (sc > bestSc) {
                bestSc = sc;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static int scoreEventOption(String cls, String msg, int hpPct, int gold, int idx, int total) {
        String low = msg.toLowerCase();
        int sc = 40;

        // 离开 / 继续 / 跳过类选项：作为安全保底分
        if (low.contains("leave") || low.contains("proceed") || low.contains("continue")
                || low.contains("ignore") || low.contains("skip") || low.contains("pass")
                || msg.contains("离开") || msg.contains("继续") || msg.contains("无视") || msg.contains("离开这里")) {
            return 48;
        }

        // Neow 开局祝福专项加权
        if (cls != null && cls.contains("Neow")) {
            // 关键修复：替换初始遗物（换 Boss 遗物）绝不能被下面“随机+遗物(+35)”和通用“遗物(+30)”叠加误判为最高分！
            // 铁甲/猎手/故障换掉燃烧之血/蛇戒/裂开核心极易摇出天鹅绒项圈/符文圆顶/破损皇冠直接崩盘！
            if ((msg.contains("替换") && msg.contains("初始遗物")) || low.contains("replace your starter relic")) {
                boolean isWatcher = AbstractDungeon.player != null
                        && AbstractDungeon.player.chosenClass == AbstractPlayer.PlayerClass.WATCHER;
                return isWatcher ? 46 : 36;
            }
            if (msg.contains("移除") || low.contains("remove")) sc += 42;
            if (msg.contains("最大生命") || low.contains("max hp")) sc += 32;
            if (msg.contains("100") && (msg.contains("金币") || low.contains("gold"))) sc += 30;
            if (msg.contains("普通遗物") || (msg.contains("随机") && msg.contains("遗物")) || low.contains("common relic")) sc += 35;
            if (msg.contains("1点生命") || low.contains("1 hp")) sc += 28; // 涅奥的哀恸
            if (msg.contains("升级") || low.contains("upgrade")) sc += 26;
            if (msg.contains("变化") || low.contains("transform")) sc += 24;
        }

        // 正面收益关键词
        if (msg.contains("遗物") || low.contains("relic")) sc += 30;
        if (msg.contains("升级") || low.contains("upgrade")) sc += 26;
        if (msg.contains("移除") || low.contains("remove")) sc += 28;
        if (msg.contains("复制") || low.contains("duplicate")) sc += 24;
        if (msg.contains("回复") || msg.contains("恢复") || low.contains("heal")) {
            sc += (hpPct < 65 ? 45 : 15);
        }
        if (msg.contains("最大生命") || low.contains("max hp")) sc += 22;
        if (msg.contains("金币") || low.contains("gold")) sc += 18;
        if (msg.contains("药水") || low.contains("potion")) sc += 12;

        // 负面风险关键词（严格规避诅咒与低血卖血！）
        if (msg.contains("诅咒") || low.contains("curse") || msg.contains("疼痛") || msg.contains("疑虑")
                || msg.contains("懊悔") || msg.contains("腐朽") || msg.contains("羞耻") || msg.contains("寄生")
                || low.contains("doubt") || low.contains("regret") || low.contains("normality")
                || low.contains("pain") || low.contains("decay") || low.contains("shame")) {
            sc -= 75;
        }
        if (msg.contains("失去") && (msg.contains("生命") || msg.contains("血"))
                || low.contains("lose") && low.contains("hp")
                || msg.contains("受到") && msg.contains("伤害")
                || low.contains("take") && low.contains("damage")) {
            if (hpPct < 55) sc -= 65;
            else if (hpPct < 75) sc -= 22;
            else sc -= 8;
        }
        if (msg.contains("失去所有金币") || low.contains("lose all gold")) {
            sc -= (gold > 120 ? 50 : 15);
        }
        if (msg.contains("战斗") || low.contains("fight")) {
            sc += (hpPct >= 70 ? 8 : -40);
        }
        return sc;
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '#' && i + 1 < s.length()) {
                i++; // skip STS color code like #r #g #y #b
                continue;
            }
            if (ch == '[' || ch == ']') continue;
            sb.append(ch);
        }
        return sb.toString();
    }
}
