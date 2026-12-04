package combatsolver.sts1;

import java.util.HashMap;
import java.util.Map;

/**
 * 药水效果表：覆盖 STS1 全四职业 29 种确定性、可精确模拟的战斗药水。
 *
 * 原则（宁可少算不可错算）：
 * - 带随机发现/洗牌/选牌交互的药水（如精炼混沌 DistilledChaos、赌徒特酿 GamblersBrew、
 *   液态记忆 LiquidMemories、姿态药水 StancePotion、攻击/技能/能力药水、蛇眼药水 SneckoOil、
 *   熵酿 EntropicBrew 等）仍显式跳过并记入 result.unknownPotions，绝不假装成固定效果。
 * - 所有 POTION_ID 与基础 potency 均通过 javap 核对 desktop-1.0.jar。
 */
final class PotionEffects {

    /** 一瓶药的确定性效果描述（不可变）。 */
    static final class Effect {
        final String id;
        final String name;        // 面板显示用的中文名
        final int damage;         // 单体伤害
        final int damageAll;      // 全体伤害
        final int block;
        final int strength;
        final int dexterity;
        final int energy;
        final int vulnerable;     // 给目标上多少层易伤
        final int weak;           // 给目标上多少层虚弱
        final int poison;         // 给目标上多少层剧毒
        final int artifact;       // 获得人工制品
        final int thorns;         // 获得荆棘
        final int metallicize;    // 获得金属化
        final int platedArmor;    // 获得多层护甲
        final int intangible;     // 获得无实体
        final int ritual;         // 获得仪式（回合末加力量）
        final int regen;          // 获得再生（回合末回血并减 1）
        final int tempStrength;   // 临时力量（Flex Potion，回合末扣回）
        final int tempDexterity;  // 临时敏捷（Speed Potion，回合末扣回）
        final int healFlat;       // 固定回血（Fruit Juice）
        final int healPct;        // 按最大生命百分比回血（BloodPotion = 20）
        final boolean upgradeAllHand; // 升级当前手牌（BlessingOfTheForge）
        final int draw;               // 抽牌（Swift Potion）
        final int duplication;        // 本回合下 1 张牌打出两次（DuplicationPotion）
        // ---- 三职业专属确定性药水字段 ----
        final int focus;              // 机器人：专注药水 FocusPotion (+2)
        final int orbSlots;           // 机器人：扩容药水 PotionOfCapacity (+2)
        final int darkPerSlot;        // 机器人：黑暗精华 EssenceOfDarkness (每个槽位生成 1 暗黑球)
        final int upgradedShivs;      // 静默猎手：诡计药水 CunningPotion (+3 张小刀+ = 6伤×3)
        final boolean enterDivinity;  // 观者：神酿 Ambrosia (进入神格：3倍伤 +3费)
        // ---- C4（P8）：由 cardRandomRng 确定性重放的生成/打出类药水 ----
        final String discoveryType;   // "ATTACK" | "SKILL" | "POWER" | "COLORLESS" | null
        final int playTopCards;       // DistilledChaos：自动打出抽牌堆顶 3 张

        Effect(String id, String name, int damage, int damageAll, int block,
               int strength, int dexterity, int energy, int vulnerable, int weak) {
            this(id, name, damage, damageAll, block, strength, dexterity, energy,
                    vulnerable, weak, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false,
                    0, 0, 0, 0, 0, 0, false, null, 0);
        }

        Effect(String id, String name, int damage, int damageAll, int block,
               int strength, int dexterity, int energy, int vulnerable, int weak,
               int poison, int artifact, int thorns, int metallicize, int platedArmor,
               int intangible, int ritual, int regen, int tempStrength, int tempDexterity,
               int healFlat, int healPct, boolean upgradeAllHand) {
            this(id, name, damage, damageAll, block, strength, dexterity, energy,
                    vulnerable, weak, poison, artifact, thorns, metallicize, platedArmor,
                    intangible, ritual, regen, tempStrength, tempDexterity,
                    healFlat, healPct, upgradeAllHand, 0, 0, 0, 0, 0, 0, false, null, 0);
        }

        Effect(String id, String name, int damage, int damageAll, int block,
               int strength, int dexterity, int energy, int vulnerable, int weak,
               int poison, int artifact, int thorns, int metallicize, int platedArmor,
               int intangible, int ritual, int regen, int tempStrength, int tempDexterity,
               int healFlat, int healPct, boolean upgradeAllHand, int draw, int duplication,
               int focus, int orbSlots, int darkPerSlot, int upgradedShivs, boolean enterDivinity) {
            this(id, name, damage, damageAll, block, strength, dexterity, energy,
                    vulnerable, weak, poison, artifact, thorns, metallicize, platedArmor,
                    intangible, ritual, regen, tempStrength, tempDexterity,
                    healFlat, healPct, upgradeAllHand, draw, duplication,
                    focus, orbSlots, darkPerSlot, upgradedShivs, enterDivinity, null, 0);
        }

        Effect(String id, String name, int damage, int damageAll, int block,
               int strength, int dexterity, int energy, int vulnerable, int weak,
               int poison, int artifact, int thorns, int metallicize, int platedArmor,
               int intangible, int ritual, int regen, int tempStrength, int tempDexterity,
               int healFlat, int healPct, boolean upgradeAllHand, int draw, int duplication,
               int focus, int orbSlots, int darkPerSlot, int upgradedShivs, boolean enterDivinity,
               String discoveryType, int playTopCards) {
            this.id = id;
            this.name = name;
            this.damage = damage;
            this.damageAll = damageAll;
            this.block = block;
            this.strength = strength;
            this.dexterity = dexterity;
            this.energy = energy;
            this.vulnerable = vulnerable;
            this.weak = weak;
            this.poison = poison;
            this.artifact = artifact;
            this.thorns = thorns;
            this.metallicize = metallicize;
            this.platedArmor = platedArmor;
            this.intangible = intangible;
            this.ritual = ritual;
            this.regen = regen;
            this.tempStrength = tempStrength;
            this.tempDexterity = tempDexterity;
            this.healFlat = healFlat;
            this.healPct = healPct;
            this.upgradeAllHand = upgradeAllHand;
            this.draw = draw;
            this.duplication = duplication;
            this.focus = focus;
            this.orbSlots = orbSlots;
            this.darkPerSlot = darkPerSlot;
            this.upgradedShivs = upgradedShivs;
            this.enterDivinity = enterDivinity;
            this.discoveryType = discoveryType;
            this.playTopCards = playTopCards;
        }

        /** 是否需要 cardRandomRng（+ 卡池）才可确定性重放。 */
        boolean requiresCardRng() {
            return discoveryType != null || playTopCards > 0;
        }

        /** 用这瓶药是否必须指定敌人。 */
        boolean needsTarget() {
            return damage > 0 || vulnerable > 0 || weak > 0 || poison > 0;
        }

        /** 这瓶药是否会因为目标数组而需要分支（全体伤害不需要选目标）。 */
        boolean affectsSingleEnemy() {
            return damage > 0 || vulnerable > 0 || weak > 0 || poison > 0;
        }

        /**
         * 是否为纯回合末/敌方回合生效的被动药水（如再生、钢铁之心、钢铁精华、邪教徒、流动铜液）。
         * 这类药水在回合内任意出牌前后喝完全等价，DFS 只需放在动作序列末尾尝试，避免排列爆炸。
         */
        boolean isEndOfTurnOnly() {
            boolean hasPassive = regen > 0 || metallicize > 0 || platedArmor > 0 || ritual > 0 || thorns > 0;
            if (!hasPassive) {
                return false;
            }
            return damage == 0 && damageAll == 0 && block == 0
                    && strength == 0 && dexterity == 0 && energy == 0
                    && vulnerable == 0 && weak == 0 && poison == 0
                    && artifact == 0 && intangible == 0
                    && tempStrength == 0 && tempDexterity == 0
                    && healFlat == 0 && healPct == 0 && !upgradeAllHand
                    && draw == 0 && duplication == 0
                    && focus == 0 && orbSlots == 0 && darkPerSlot == 0
                    && upgradedShivs == 0 && !enterDivinity
                    && discoveryType == null && playTopCards == 0;
        }
    }

    /** 参考 sts1-engine-solver / STS2 PotionBook 三档药水等价血量成本：9 / 14 / 18 HP。 */
    static final int STANDARD_VALUE_HP = 9;
    static final int ELEVATED_VALUE_HP = 14;
    static final int HIGH_VALUE_HP = 18;

    private static final java.util.Set<String> HIGH_VALUE_IDS = buildTierSet(
            "Ambrosia", "CultistPotion", "DuplicationPotion", "EntropicBrew",
            "FairyPotion", "FruitJuice", "GamblersBrew", "GhostInAJar");

    private static final java.util.Set<String> ELEVATED_VALUE_IDS = buildTierSet(
            "AttackPotion", "BlessingOfTheForge", "BottledMiracle", "ColorlessPotion",
            "DistilledChaos", "ElixirPotion", "EssenceOfDarkness", "EssenceOfSteel",
            "FocusPotion", "HeartOfIron", "LiquidMemories", "PoisonPotion",
            "PotionOfCapacity", "PowerPotion", "RegenPotion", "SkillPotion",
            "SneckoOil", "StancePotion");

    private static java.util.Set<String> buildTierSet(String... ids) {
        java.util.Set<String> set = new java.util.HashSet<String>();
        for (String id : ids) {
            set.add(normalizeKey(id));
        }
        return set;
    }

    private static String normalizeKey(String id) {
        if (id == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c != ' ' && c != '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 喝掉这瓶可选药水在清场路线评估中等价于多少点 HP 成本（9 / 14 / 18）。 */
    static int valueHp(String id) {
        String key = normalizeKey(id);
        if (HIGH_VALUE_IDS.contains(key)) {
            return HIGH_VALUE_HP;
        }
        if (ELEVATED_VALUE_IDS.contains(key)) {
            return ELEVATED_VALUE_HP;
        }
        return STANDARD_VALUE_HP;
    }

    private static final Map<String, Effect> TABLE = new HashMap<String, Effect>();

    static {
        // 8 种基础药水
        put(new Effect("Fire Potion", "火焰药水", 20, 0, 0, 0, 0, 0, 0, 0));
        put(new Effect("Block Potion", "格挡药水", 0, 0, 12, 0, 0, 0, 0, 0));
        put(new Effect("Strength Potion", "力量药水", 0, 0, 0, 2, 0, 0, 0, 0));
        put(new Effect("Dexterity Potion", "敏捷药水", 0, 0, 0, 0, 2, 0, 0, 0));
        put(new Effect("Energy Potion", "能量药水", 0, 0, 0, 0, 0, 2, 0, 0));
        put(new Effect("Explosive Potion", "爆炸药水", 0, 10, 0, 0, 0, 0, 0, 0));
        put(new Effect("FearPotion", "恐惧药水", 0, 0, 0, 0, 0, 0, 3, 0));
        put(new Effect("Weak Potion", "虚弱药水", 0, 0, 0, 0, 0, 0, 0, 3));

        // 15 种通用扩展确定性药水
        put(new Effect("Ancient Potion", "先古药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("LiquidBronze", "流动铜液", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("HeartOfIron", "钢铁之心", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("EssenceOfSteel", "钢铁精华", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("SteroidPotion", "肌肉药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 5, 0, 0, 0, false));
        put(new Effect("SpeedPotion", "速度药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 0, 0, false));
        put(new Effect("BloodPotion", "鲜血药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 20, false));
        put(new Effect("Fruit Juice", "果汁", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 0, false));
        put(new Effect("Poison Potion", "毒药水", 0, 0, 0, 0, 0, 0, 0, 0,
                6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("GhostInAJar", "罐装幽灵", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, false));
        put(new Effect("CultistPotion", "邪教徒药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, false));
        put(new Effect("Regen Potion", "再生药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 5, 0, 0, 0, 0, false));
        put(new Effect("BlessingOfTheForge", "锻造祝福", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, true));
        put(new Effect("Swift Potion", "迅捷药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 3, 0, 0, 0, 0, 0, false));
        put(new Effect("DuplicationPotion", "复制药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 1, 0, 0, 0, 0, false));

        // 6 种三职业专属确定性药水（POTION_ID 与 potency 均经 javap 核对 desktop-1.0.jar）
        put(new Effect("CunningPotion", "诡计药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 3, false));
        put(new Effect("FocusPotion", "专注药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 2, 0, 0, 0, false));
        put(new Effect("PotionOfCapacity", "扩容药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 2, 0, 0, false));
        put(new Effect("EssenceOfDarkness", "黑暗精华", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 1, 0, false));
        put(new Effect("Ambrosia", "神酿", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, true));
        put(new Effect("BottledMiracle", "瓶装奇迹", 0, 0, 0, 0, 0, 2, 0, 0));

        // C4（P8）：5 种由 cardRandomRng 确定性重放的药水（POTION_ID 均核对 desktop-1.0.jar）
        put(new Effect("AttackPotion", "攻击药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, "ATTACK", 0));
        put(new Effect("SkillPotion", "技能药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, "SKILL", 0));
        put(new Effect("PowerPotion", "能力药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, "POWER", 0));
        put(new Effect("ColorlessPotion", "无色药水", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, "COLORLESS", 0));
        put(new Effect("DistilledChaos", "精炼混沌", 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, null, 3));

        // 别名兼容
        TABLE.put("Fear Potion", TABLE.get("FearPotion"));
    }

    /** C2（缺陷 J）：游戏设计本身随机/交互类的药水（不扣可信度，详情单列“游戏随机”）。注：保留 "Snecko Oil"(带空格) 兼容旧探针 G2/J3。 */
    private static final java.util.Set<String> IDENTIFIED_RANDOM = new java.util.HashSet<String>(
            java.util.Arrays.asList(
                    "EntropicBrew",
                    "GamblersBrew",
                    "LiquidMemories",
                    "SmokeBomb",
                    "SneckoOil",
                    "ElixirPotion",
                    "StancePotion",
                    "DistilledChaos",
                    "AttackPotion",
                    "SkillPotion",
                    "PowerPotion",
                    "ColorlessPotion"
            ));

    static boolean isIdentifiedRandom(String potionId) {
        return potionId != null && IDENTIFIED_RANDOM.contains(potionId);
    }

    private PotionEffects() {
    }

    private static void put(Effect effect) {
        TABLE.put(effect.id, effect);
    }

    /** 查表；未登记返回 null（调用方必须显式跳过并计数）。 */
    static Effect of(String potionId) {
        return potionId == null ? null : TABLE.get(potionId);
    }

    /** 显示名：未登记的退化回 ID，避免面板出现 null。 */
    static String displayName(String potionId) {
        Effect effect = of(potionId);
        return effect != null ? effect.name : potionId;
    }

    /** 已登记药水的 ID 集合（诊断/日志用）。 */
    static java.util.Set<String> knownIds() {
        return new java.util.HashSet<String>(TABLE.keySet());
    }
}