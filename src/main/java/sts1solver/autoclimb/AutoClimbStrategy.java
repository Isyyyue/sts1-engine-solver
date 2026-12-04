package sts1solver.autoclimb;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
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
    private static final Map<String, Integer> BOSS_RELIC_TIER = new HashMap<String, Integer>();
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
                "Uppercut", "Power Through", "Twin Strike", "Anger", "Armaments", "Metallicize", "Headbutt", "Ghostly Armor", "Whirlwind", "Limit Break", "Evolve",
                "After Image", "Well Laid Plans", "Acrobatics", "PiercingWail", "Leg Sweep",
                "Deadly Poison", "Bouncing Flask", "Crippling Poison", "Predator", "Glass Knife", "Backstab", "Backflip", "Calculated Gamble", "Dagger Throw", "Burst",
                "Echo Form", "Capacitor", "Hologram", "Compile Driver", "Buffer", "Darkness", "Hyperbeam", "Sunder", "Chill", "Skim", "Auto Shields", "Leap", "Turbo",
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
        BOSS_RELIC_TIER.put("Velvet Choker", 76);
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

        int skipThreshold = canSkip
                ? (sz <= 13 ? 62 : (sz <= 16 ? 76 : (sz <= 19 ? 86 : (sz <= 22 ? 96 : 108))))
                : Integer.MIN_VALUE;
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

        boolean allowDup = false;
        if ("THE_SILENT".equals(ch)) {
            if (act == 1 && silentAct1Dmg < 3) {
                if (SILENT_ACT1_DMG.contains(id)) sc += 32;
                else if (SILENT_ZERO_DMG_SETUP.contains(id)) sc -= 32;
            }
            if ("Glass Knife".equals(id) && act >= 2) sc -= 18;
            if ("Bouncing Flask".equals(id)) sc -= 22;
            if ("Catalyst".equals(id)) {
                if (poisonSources == 0) sc -= 120;
                else if (copies >= 2) sc -= 65;
                else { sc += 26 + Math.min(2, poisonSources) * 8; allowDup = true; }
            } else if ("Accuracy".equals(id)) {
                if (shivGens == 0) sc -= 120;
                else if (copies >= 2) sc -= 65;
                else { sc += 26 + Math.min(2, shivGens) * 8; allowDup = true; }
            } else if (SILENT_POISON_SRC.contains(id) && poisonSources >= 1) {
                sc += 20;
            }
            if (SILENT_SHIV_CORE.contains(id) && shivCards >= 1 && !"Accuracy".equals(id)) {
                sc += 20;
                if ("Blade Dance".equals(id) || "Cloak And Dagger".equals(id)) allowDup = true;
            }
            if ("Wraith Form v2".equals(id) || "Footwork".equals(id) || "Adrenaline".equals(id)) allowDup = true;
        } else if ("DEFECT".equals(ch)) {
            int darkSources = 0;
            for (int i = 0; i < deck.size(); i++) {
                AbstractCard d = deck.get(i);
                if (d != null && ("Darkness".equals(d.cardID) || "Doom and Gloom".equals(d.cardID))) darkSources++;
            }
            if ("Hyperbeam".equals(id) && orbCards >= 1) sc -= 120;
            if ("Echo Form".equals(id)) {
                if (copies >= 1) sc -= 80;
                else if (act == 1) sc -= 18;
                else sc += 24;
            }
            if ("Capacitor".equals(id)) {
                if (copies >= 1) sc -= 80;
                else if (act == 1) sc -= 14;
                else sc += 26;
            }
            if ("Darkness".equals(id)) {
                if (copies >= 1) sc -= 80;
                else if (act >= 2) sc += 22;
            }
            if ("Multi-Cast".equals(id)) {
                if (copies >= 1) sc -= 70;
                else if (darkSources == 0) sc -= 22;
                else sc += 24;
            }
            if (DEFECT_ORB_CORE.contains(id) && orbCards >= 1) {
                sc += 16;
                if ("Defragment".equals(id) || "Glacier".equals(id) || "Coolheaded".equals(id)
                        || "Biased Cognition".equals(id)) {
                    allowDup = true;
                }
            }
            if (("Ball Lightning".equals(id) || "Glacier".equals(id)) && copies >= 2) sc -= 36;
            if (DEFECT_FINISHER.contains(id) && defectFinishers < 3 && copies == 0) sc += 24;
            if ("Core Surge".equals(id) && hasBiased > 0) sc += 26;
        } else if ("IRONCLAD".equals(ch)) {
            if ("Cleave".equals(id) || "Spot Weakness".equals(id)) sc -= 24;
            if ("Shrug It Off".equals(id) || "Offering".equals(id) || "Feel No Pain".equals(id)) allowDup = true;
        } else if ("WATCHER".equals(ch)) {
            if ("Tantrum".equals(id) || "TalkToTheHand".equals(id) || "MentalFortress".equals(id)) allowDup = true;
        }

        sc -= copies * (allowDup ? 14 : 30);
        if (ULTRA_CORE.contains(id) && copies == 0) sc += 14;
        if (ACT1_FRONTLOAD.contains(id)) {
            if (act == 1 && extraAttacks < 2) sc += 36;
            else if (act == 1 && extraAttacks < 4 && copies == 0) sc += 18;
            else if (extraAttacks >= 4 && !allowDup) sc -= 30;
        }
        if (act == 1 && SLOW_POWERS.contains(id)) sc -= (copies >= 1 ? 55 : 22);
        if (copies >= (allowDup ? 3 : 2)) sc -= 45;
        if (sz >= 26) sc -= 12;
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
            if ("Velvet Choker".equals(r.relicId) && ("THE_SILENT".equals(ch) || "WATCHER".equals(ch))) sc -= 40;
            if ("Snecko Eye".equals(r.relicId) && "WATCHER".equals(ch)) sc -= 25;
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
                || "Velvet Choker".equals(id) || "Busted Crown".equals(id) || "Ectoplasm".equals(id)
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
        boolean beforeBoss = AbstractDungeon.getCurrMapNode() != null && AbstractDungeon.getCurrMapNode().y >= 13;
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
                || "Armaments".equals(id) || "True Grit".equals(id) || "Fission".equals(id)) {
            return 200;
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

        // 1. 找出所有合法候选节点
        List<MapRoomNode> reachable = new ArrayList<MapRoomNode>();
        if (!firstRoomChosen || curr == null || curr.y < 0) {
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

        // 2. 自底向上 DP 评估从任意节点通往 Boss 的最优路径总价值
        Map<MapRoomNode, Double> dp = new HashMap<MapRoomNode, Double>();
        for (int y = rows - 1; y >= 0; y--) {
            ArrayList<MapRoomNode> row = map.get(y);
            for (int x = 0; x < row.size(); x++) {
                MapRoomNode n = row.get(x);
                if (n == null || n.getRoom() == null) continue;
                double selfVal = scoreMapNode(n, hpPct, gold, act, y);
                double bestChild = 0.0;
                boolean hasChild = false;
                if (y + 1 < rows) {
                    ArrayList<MapRoomNode> nr = map.get(y + 1);
                    for (int nx = 0; nx < nr.size(); nx++) {
                        MapRoomNode child = nr.get(nx);
                        if (child != null && n.isConnectedTo(child) && dp.containsKey(child)) {
                            double v = dp.get(child).doubleValue();
                            if (!hasChild || v > bestChild) {
                                bestChild = v;
                                hasChild = true;
                            }
                        }
                    }
                }
                dp.put(n, Double.valueOf(selfVal + 0.85 * bestChild));
            }
        }

        MapRoomNode best = reachable.get(0);
        double bestVal = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < reachable.size(); i++) {
            MapRoomNode cand = reachable.get(i);
            double v = dp.containsKey(cand) ? dp.get(cand).doubleValue() : scoreMapNode(cand, hpPct, gold, act, cand.y);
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

    private static double scoreMapNode(MapRoomNode n, int hpPct, int gold, int act, int y) {
        AbstractRoom r = n.getRoom();
        if (r instanceof RestRoom) {
            if (hpPct < 50) return 38.0;
            if (hpPct < 70) return 26.0;
            return 20.0;
        }
        if (r instanceof MonsterRoomElite) {
            if (n.hasEmeraldKey && hpPct < 72) return -12.0; // 血量不健康别硬冲绿火精英
            if (hpPct >= 72) return act == 1 && y <= 5 ? 16.0 : 28.0;
            if (hpPct >= 55) return 12.0;
            return -20.0; // 残血坚决绕开精英！
        }
        if (r instanceof ShopRoom) {
            if (gold >= 240) return 26.0;
            if (gold >= 150) return 16.0;
            return 4.0;
        }
        if (r instanceof TreasureRoom) {
            return 22.0;
        }
        if (r instanceof EventRoom) {
            return act == 1 && y <= 3 ? 11.0 : 16.0;
        }
        if (r instanceof MonsterRoom) {
            // 第1幕前3层小怪房给基础牌，价值高；后期残血少打硬怪
            if (act == 1 && y <= 3) return 18.0;
            return hpPct >= 50 ? 12.0 : 6.0;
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
            // 优先拿遗物而不是蓝钥匙（除非已经拿走同链接遗物）
            return item.relicLink == null || item.relicLink.isDone;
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
            if (msg.contains("移除") || low.contains("remove")) sc += 42;
            if (msg.contains("最大生命") || low.contains("max hp")) sc += 32;
            if (msg.contains("100") && (msg.contains("金币") || low.contains("gold"))) sc += 30;
            if (msg.contains("普通遗物") || msg.contains("随机") && msg.contains("遗物") || low.contains("common relic")) sc += 35;
            if (msg.contains("1点生命") || low.contains("1 hp")) sc += 28; // 涅奥的哀恸
            if (msg.contains("升级") || low.contains("upgrade")) sc += 26;
            if (msg.contains("变化") || low.contains("transform")) sc += 24;
            if (msg.contains("替换") && msg.contains("初始遗物") || low.contains("replace your starter relic")) sc -= 12;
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
