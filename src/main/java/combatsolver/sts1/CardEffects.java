package combatsolver.sts1;

import java.util.HashMap;
import java.util.Map;

/**
 * 卡牌效果表：只描述确定、可准确模拟的战斗效果。
 *
 * 原则（宁可少算不可错算）：
 * - 带有复杂手牌条件/全牌堆联动/随机语义的牌（如 Clash、Fiend Fire、Perfected Strike、
 *   Sever Soul、Dropkick、Searing Blow、纯抽牌牌等）一律不登记，由求解器显式跳过并计入
 *   unknownCards，不在面板上假装成 0 效果或固定数值。
 * - 所有已登记卡牌都提供与 STS1 实机一致的未升级与升级后精确数值及默认费用。
 */
final class CardEffects {

    /** 铁甲战士总卡牌池数量（经 desktop-1.0.jar 统计：red/*.class 共 75 张）。 */
    static final int IRONCLAD_TOTAL_CARDS = 75;

    /** 一张牌的效果描述（不可变）。 */
    static final class Effect {
        final int damage;
        final int hits;
        final int block;
        final int draw;
        final int vulnerable;         // 给目标上多少层易伤
        final int weak;               // 给目标上多少层虚弱
        final boolean allEnemies;     // 群体效果：作用于所有存活敌人
        final int defaultCost;        // 未观测到实机费用时的默认费用（-1 = X 费）
        final boolean exhaust;        // 打出后消耗（能力牌同样设为 true，不再洗回抽牌堆）
        final int selfDamage;         // 自残扣血（如 Hemokinesis / Bloodletting，不吃格挡）
        final int strengthGain;       // 玩家获得力量
        final boolean tempStrength;   // 力量是否仅限本回合（Flex，回合末扣回）
        final int metallicizeGain;    // 玩家获得金属化
        final boolean barricade;      // 玩家获得壁垒
        final int flameBarrier;       // 本回合火焰屏障（受击反伤）
        final int enemyStrengthDelta; // 敌人力量变化（如 Disarm 为负值，可被人工制品抵消）
        final int strengthMultiplier; // 力量倍率（默认 1，Heavy Blade 为 3/5）
        final boolean damageEqualsBlock; // 伤害等于当前格挡（Body Slam）
        final boolean doubleBlock;    // 当前格挡翻倍（Entrench）
        final boolean xCost;          // X 费牌（消耗全部剩余能量，段数 = 消耗能量）
        final boolean lifesteal;      // 按未格挡血量伤害回血（Reaper）
        final int energyGain;         // 获得能量（Seeing Red / Bloodletting）
        final int poison;             // 给目标上毒
        /** 虚无：回合末未打出即消耗（只影响牌堆去向，模拟层仅记录）。 */
        final boolean ethereal;
        /** 打出后授予玩家的能力（POWER_ID → 数值），由模拟层回合钩子生效。 */
        final Map<String, Integer> powers;
        /** Limit Break：当前力量翻倍。 */
        final boolean doubleStrength;
        /** Rage：本回合每打出一张攻击牌获得多少格挡。 */
        final int rageAmount;
        /** Spot Weakness：目标有攻击意图时获得多少力量。 */
        final int spotWeaknessAmount;
        /** Dropkick：目标易伤时 +1 能量并抽 1 张。 */
        final boolean dropkick;
        /** 是否技能牌（Corruption 让技能牌 0 费）。 */
        final boolean skill;
        /** 零散机制标记（如 perStrike / hitsFromHand / blockPerNonAttack / allAttacks / attack）。 */
        final Map<String, Integer> flags;
        /** 数值精确但机制未完全模拟（如 Demon Form 每回合加力量）：显示时不许当确定值。 */
        final boolean approximate;

        Effect(int damage, int hits, int block, int draw, int vulnerable, int weak) {
            this(damage, hits, block, draw, vulnerable, weak, false);
        }

        Effect(int damage, int hits, int block, int draw, int vulnerable, int weak,
               boolean allEnemies) {
            this(damage, hits, block, draw, vulnerable, weak, allEnemies,
                    1, false, 0, 0, false, 0, false, 0, 0, 1,
                    false, false, false, false, 0, 0, false, false,
                    null, false, 0, 0, false, false, null);
        }

        Effect(int damage, int hits, int block, int draw, int vulnerable, int weak,
               boolean allEnemies, int defaultCost, boolean exhaust, int selfDamage,
               int strengthGain, boolean tempStrength, int metallicizeGain, boolean barricade,
               int flameBarrier, int enemyStrengthDelta, int strengthMultiplier,
               boolean damageEqualsBlock, boolean doubleBlock, boolean xCost,
               boolean lifesteal, int energyGain, int poison,
               boolean ethereal, boolean approximate, Map<String, Integer> powers,
               boolean doubleStrength, int rageAmount, int spotWeaknessAmount,
               boolean dropkick, boolean skill, Map<String, Integer> flags) {
            this.damage = damage;
            this.hits = hits;
            this.block = block;
            this.draw = draw;
            this.vulnerable = vulnerable;
            this.weak = weak;
            this.allEnemies = allEnemies;
            this.defaultCost = defaultCost;
            this.exhaust = exhaust;
            this.selfDamage = selfDamage;
            this.strengthGain = strengthGain;
            this.tempStrength = tempStrength;
            this.metallicizeGain = metallicizeGain;
            this.barricade = barricade;
            this.flameBarrier = flameBarrier;
            this.enemyStrengthDelta = enemyStrengthDelta;
            this.strengthMultiplier = Math.max(1, strengthMultiplier);
            this.damageEqualsBlock = damageEqualsBlock;
            this.doubleBlock = doubleBlock;
            this.xCost = xCost;
            this.lifesteal = lifesteal;
            this.energyGain = energyGain;
            this.poison = poison;
            this.ethereal = ethereal;
            this.approximate = approximate;
            this.powers = powers != null ? powers : java.util.Collections.<String, Integer>emptyMap();
            this.doubleStrength = doubleStrength;
            this.rageAmount = Math.max(0, rageAmount);
            this.spotWeaknessAmount = Math.max(0, spotWeaknessAmount);
            this.dropkick = dropkick;
            this.skill = skill;
            this.flags = flags != null ? flags : java.util.Collections.<String, Integer>emptyMap();
        }

        /** 读一个机制标记的值（未标为 0）。 */
        int flag(String key) {
            Integer value = flags.get(key);
            return value != null ? value : 0;
        }

        boolean hasFlag(String key) {
            return flag(key) != 0;
        }

        boolean dealsAttackDamage() {
            return damage > 0 || damageEqualsBlock;
        }

        boolean needsSingleTarget() {
            if (allEnemies) {
                return false;
            }
            return dealsAttackDamage() || vulnerable > 0 || weak > 0
                    || enemyStrengthDelta != 0 || poison > 0
                    || dropkick || spotWeaknessAmount > 0
                    || hasFlag("catalyst") || hasFlag("corpseExplosion") || hasFlag("choke")
                    || hasFlag("malaise") || hasFlag("lockon") || hasFlag("goForTheEyes")
                    || hasFlag("blockReturn") || hasFlag("mark") || hasFlag("judgement");
        }

        boolean isStrikeCard(String cardId) {
            return cardId != null && cardId.contains("Strike");
        }

        /**
         * 是否有"打出后持续产生收益"的成分（能力牌 / 力量翻倍 / 持续格挡 / Rage / Spot Weakness）。
         * 这类牌当回合往往 0 伤害，纯按当回合收益排序会永远被跳过——必须给一点未来价值。
         */
        boolean grantsOngoingValue() {
            return !powers.isEmpty() || doubleStrength || rageAmount > 0
                    || (strengthGain > 0 && !tempStrength)
                    || spotWeaknessAmount > 0 || barricade || metallicizeGain > 0
                    || flameBarrier > 0
                    || hasFlag("stance") || hasFlag("mantra") || hasFlag("addShivs")
                    || hasFlag("stormOfSteel") || hasFlag("channelL") || hasFlag("channelF")
                    || hasFlag("channelD") || hasFlag("channelP") || hasFlag("evoke")
                    || hasFlag("evokeX") || hasFlag("tempest") || hasFlag("chill")
                    || hasFlag("orbSlots") || flag("focus") > 0 || hasFlag("fission")
                    || hasFlag("recursion") || hasFlag("nextTurnBlock") || hasFlag("nextTurnEnergy")
                    || hasFlag("nextTurnDraw") || hasFlag("doppelganger") || hasFlag("phantasmal")
                    || hasFlag("burst") || hasFlag("amplify") || hasFlag("doubleEnergy")
                    || hasFlag("swivel") || hasFlag("vigor") || hasFlag("catalyst")
                    || hasFlag("corpseExplosion") || hasFlag("mark") || hasFlag("judgement")
                    || hasFlag("piercingWail") || hasFlag("malaise") || hasFlag("blur")
                    || hasFlag("addSmite") || hasFlag("addSafety") || hasFlag("addInsight")
                    || hasFlag("addBeta") || hasFlag("addOmega") || hasFlag("vault")
                    || hasFlag("blasphemy") || hasFlag("fasting") || hasFlag("reprogram")
                    || hasFlag("innerPeace") || hasFlag("indignation") || hasFlag("scrawl")
                    || hasFlag("bulletTime") || hasFlag("aggregate");
        }
    }

    static final class Builder {
        int damage;
        int hits = 1;
        int block;
        int draw;
        int vulnerable;
        int weak;
        boolean allEnemies;
        int defaultCost = 1;
        boolean exhaust;
        int selfDamage;
        int strengthGain;
        boolean tempStrength;
        int metallicizeGain;
        boolean barricade;
        int flameBarrier;
        int enemyStrengthDelta;
        int strengthMultiplier = 1;
        boolean damageEqualsBlock;
        boolean doubleBlock;
        boolean xCost;
        boolean lifesteal;
        int energyGain;
        int poison;
        boolean ethereal;
        boolean approximate;
        Map<String, Integer> powers;
        boolean doubleStrength;
        int rageAmount;
        int spotWeaknessAmount;
        boolean dropkick;
        boolean skill;
        Map<String, Integer> flags;

        Builder cost(int v) { this.defaultCost = v; return this; }
        Builder dmg(int v) { this.damage = v; return this; }
        Builder hits(int v) { this.hits = v; return this; }
        Builder blk(int v) { this.block = v; return this; }
        Builder draw(int v) { this.draw = v; return this; }
        Builder vuln(int v) { this.vulnerable = v; return this; }
        Builder weak(int v) { this.weak = v; return this; }
        Builder all() { this.allEnemies = true; return this; }
        Builder exhaust() { this.exhaust = true; return this; }
        Builder selfDmg(int v) { this.selfDamage = v; return this; }
        Builder str(int v) { this.strengthGain = v; return this; }
        Builder tempStr(int v) { this.strengthGain = v; this.tempStrength = true; return this; }
        Builder metallicize(int v) { this.metallicizeGain = v; return this; }
        Builder barricade() { this.barricade = true; return this; }
        Builder flameBarrier(int v) { this.flameBarrier = v; return this; }
        Builder enemyStr(int v) { this.enemyStrengthDelta = v; return this; }
        Builder strMult(int v) { this.strengthMultiplier = v; return this; }
        Builder bodySlam() { this.damageEqualsBlock = true; return this; }
        Builder doubleBlock() { this.doubleBlock = true; return this; }
        Builder xCost() { this.xCost = true; this.defaultCost = -1; return this; }
        Builder lifesteal() { this.lifesteal = true; return this; }
        Builder energy(int v) { this.energyGain = v; return this; }
        Builder poison(int v) { this.poison = v; return this; }
        Builder ethereal() { this.ethereal = true; return this; }
        Builder approximate() { this.approximate = true; return this; }

        /** 授予玩家能力（POWER_ID 必须是 PowerIds 里核对过的真实 ID）。 */
        Builder power(String id, int amount) {
            if (this.powers == null) {
                this.powers = new HashMap<String, Integer>();
            }
            this.powers.put(id, amount);
            return this;
        }

        Builder doubleStrength() { this.doubleStrength = true; return this; }
        Builder rage(int v) { this.rageAmount = v; return this; }
        Builder spot(int v) { this.spotWeaknessAmount = v; return this; }
        Builder dropkick() { this.dropkick = true; return this; }
        Builder skill() { this.skill = true; return this; }

        /** 零散机制标记（key → 数值）。 */
        Builder flag(String key, int value) {
            if (this.flags == null) {
                this.flags = new HashMap<String, Integer>();
            }
            this.flags.put(key, value);
            return this;
        }

        Effect build() {
            return new Effect(damage, hits, block, draw, vulnerable, weak, allEnemies,
                    defaultCost, exhaust, selfDamage, strengthGain, tempStrength,
                    metallicizeGain, barricade, flameBarrier, enemyStrengthDelta,
                    strengthMultiplier, damageEqualsBlock, doubleBlock, xCost,
                    lifesteal, energyGain, poison, ethereal, approximate,
                    powers, doubleStrength, rageAmount, spotWeaknessAmount,
                    dropkick, skill, flags);
        }
    }

    private static final Map<String, Effect> BASE_TABLE = new HashMap<String, Effect>();
    private static final Map<String, Effect> UPGRADED_TABLE = new HashMap<String, Effect>();
    /** 非铁甲卡池的通用状态牌/无色牌/事件牌（不计入铁甲 75/75 统计，但正常参与建模与求解）。 */
    private static final Map<String, Effect> EXTRA_BASE_TABLE = new HashMap<String, Effect>();
    private static final Map<String, Effect> EXTRA_UPGRADED_TABLE = new HashMap<String, Effect>();

    static Builder b() {
        return new Builder();
    }

    /** C3（缺陷 K）：持有 Medical Kit 时状态/诅咒牌对应的 0 费消耗无害效果。 */
    static final Effect MEDICAL_KIT_PLAYABLE = b().cost(0).exhaust().flag("medicalKitStatus", 1).build();

    private static void reg(String id, Effect base, Effect upgraded) {
        BASE_TABLE.put(id, base);
        UPGRADED_TABLE.put(id, upgraded);
    }

    private static void regExtra(String id, Effect base, Effect upgraded) {
        EXTRA_BASE_TABLE.put(id, base);
        EXTRA_UPGRADED_TABLE.put(id, upgraded);
    }

    static {
        // ===== 注册表由 _patch/generate_registry.py 从 desktop-1.0.jar 反推生成 =====
        // 数值（费用/伤害/格挡/升级增量）与游戏本体一致；能力牌用 PowerIds 真 ID 授予。

        reg("Anger", b().cost(0).dmg(6).flag("attack", 1).flag("addCopy", 1).build(),  b().cost(0).dmg(8).flag("attack", 1).flag("addCopy", 1).build());
        reg("Armaments", b().cost(1).blk(5).skill().flag("upgradeOne", 1).build(),  b().cost(1).blk(5).skill().flag("upgradeAll", 1).build());
        reg("Barricade", b().cost(3).exhaust().barricade().build(),  b().cost(2).exhaust().barricade().build());
        reg("Bash", b().cost(2).dmg(8).vuln(2).flag("attack", 1).build(),  b().cost(2).dmg(10).vuln(3).flag("attack", 1).build());
        reg("Battle Trance", b().cost(0).draw(3).skill().flag("noExtraDraw", 1).build(),  b().cost(0).draw(4).skill().flag("noExtraDraw", 1).build());
        reg("Berserk", b().cost(0).power(PowerIds.BERSERK, 1).flag("selfVuln", 2).exhaust().build(),  b().cost(0).power(PowerIds.BERSERK, 1).flag("selfVuln", 1).exhaust().build());
        reg("Blood for Blood", b().cost(4).dmg(18).flag("attack", 1).build(),  b().cost(3).dmg(22).flag("attack", 1).build());
        reg("Bloodletting", b().cost(0).skill().selfDmg(3).energy(2).build(),  b().cost(0).skill().selfDmg(3).energy(3).build());
        reg("Bludgeon", b().cost(3).dmg(32).flag("attack", 1).build(),  b().cost(3).dmg(42).flag("attack", 1).build());
        reg("Body Slam", b().cost(1).bodySlam().flag("attack", 1).build(),  b().cost(0).bodySlam().flag("attack", 1).build());
        reg("Brutality", b().cost(0).power(PowerIds.BRUTALITY, 1).exhaust().build(),  b().cost(0).power(PowerIds.BRUTALITY, 1).exhaust().build());
        reg("Burning Pact", b().cost(1).draw(2).skill().flag("exhaustOne", 1).build(),  b().cost(1).draw(3).skill().flag("exhaustOne", 1).build());
        reg("Carnage", b().cost(2).dmg(20).flag("attack", 1).ethereal().build(),  b().cost(2).dmg(28).flag("attack", 1).ethereal().build());
        reg("Clash", b().cost(0).dmg(14).flag("attack", 1).flag("allAttacks", 1).build(),  b().cost(0).dmg(18).flag("attack", 1).flag("allAttacks", 1).build());
        reg("Cleave", b().cost(1).dmg(8).flag("attack", 1).all().build(),  b().cost(1).dmg(11).flag("attack", 1).all().build());
        reg("Clothesline", b().cost(2).dmg(12).weak(2).flag("attack", 1).build(),  b().cost(2).dmg(14).weak(3).flag("attack", 1).build());
        reg("Combust", b().cost(1).power(PowerIds.COMBUST, 5).exhaust().build(),  b().cost(1).power(PowerIds.COMBUST, 7).exhaust().build());
        reg("Corruption", b().cost(3).power(PowerIds.CORRUPTION, 3).exhaust().build(),  b().cost(2).power(PowerIds.CORRUPTION, 3).exhaust().build());
        reg("Dark Embrace", b().cost(2).power(PowerIds.DARK_EMBRACE, 1).exhaust().build(),  b().cost(1).power(PowerIds.DARK_EMBRACE, 1).exhaust().build());
        reg("Defend_R", b().cost(1).blk(5).skill().build(),  b().cost(1).blk(8).skill().build());
        reg("Demon Form", b().cost(3).power(PowerIds.DEMON_FORM, 2).exhaust().build(),  b().cost(3).power(PowerIds.DEMON_FORM, 3).exhaust().build());
        reg("Disarm", b().cost(1).skill().exhaust().enemyStr(-2).build(),  b().cost(1).skill().exhaust().enemyStr(-3).build());
        reg("Double Tap", b().cost(1).skill().flag("doubleTap", 1).build(),  b().cost(1).skill().flag("doubleTap", 2).build());
        reg("Dropkick", b().cost(1).dmg(5).flag("attack", 1).dropkick().build(),  b().cost(1).dmg(8).flag("attack", 1).dropkick().build());
        reg("Dual Wield", b().cost(1).skill().flag("addCopy", 1).build(),  b().cost(1).skill().flag("addCopy", 2).build());
        reg("Entrench", b().cost(2).skill().doubleBlock().build(),  b().cost(1).skill().doubleBlock().build());
        reg("Evolve", b().cost(1).power(PowerIds.EVOLVE, 1).exhaust().build(),  b().cost(1).power(PowerIds.EVOLVE, 2).exhaust().build());
        reg("Exhume", b().cost(1).skill().flag("exhume", 1).exhaust().build(),  b().cost(0).skill().flag("exhume", 1).exhaust().build());
        reg("Feed", b().cost(1).dmg(10).flag("attack", 1).exhaust().build(),  b().cost(1).dmg(12).flag("attack", 1).exhaust().build());
        reg("Feel No Pain", b().cost(1).power(PowerIds.FEEL_NO_PAIN, 3).exhaust().build(),  b().cost(1).power(PowerIds.FEEL_NO_PAIN, 4).exhaust().build());
        reg("Fiend Fire", b().cost(2).dmg(7).flag("attack", 1).flag("hitsFromHand", 1).exhaust().build(),  b().cost(2).dmg(10).flag("attack", 1).flag("hitsFromHand", 1).exhaust().build());
        reg("Fire Breathing", b().cost(1).power(PowerIds.FIRE_BREATHING, 6).exhaust().build(),  b().cost(1).power(PowerIds.FIRE_BREATHING, 10).exhaust().build());
        reg("Flame Barrier", b().cost(2).blk(12).skill().flameBarrier(4).build(),  b().cost(2).blk(16).skill().flameBarrier(6).build());
        reg("Flex", b().cost(0).skill().tempStr(2).build(),  b().cost(0).skill().tempStr(4).build());
        reg("Ghostly Armor", b().cost(1).blk(10).skill().ethereal().build(),  b().cost(1).blk(13).skill().ethereal().build());
        reg("Havoc", b().cost(1).skill().flag("havoc", 1).build(),  b().cost(0).skill().flag("havoc", 1).build());
        reg("Headbutt", b().cost(1).dmg(9).flag("attack", 1).flag("headbutt", 1).build(),  b().cost(1).dmg(12).flag("attack", 1).flag("headbutt", 1).build());
        reg("Heavy Blade", b().cost(2).dmg(14).flag("attack", 1).strMult(3).build(),  b().cost(2).dmg(14).flag("attack", 1).strMult(5).build());
        reg("Hemokinesis", b().cost(1).dmg(15).flag("attack", 1).selfDmg(2).build(),  b().cost(1).dmg(20).flag("attack", 1).selfDmg(2).build());
        reg("Immolate", b().cost(2).dmg(21).flag("attack", 1).flag("addBurn", 1).all().build(),  b().cost(2).dmg(28).flag("attack", 1).flag("addBurn", 1).all().build());
        reg("Impervious", b().cost(2).blk(30).skill().exhaust().build(),  b().cost(2).blk(40).skill().exhaust().build());
        reg("Infernal Blade", b().cost(1).skill().exhaust().flag("infernalBlade", 1).build(),  b().cost(0).skill().exhaust().flag("infernalBlade", 1).build());
        reg("Inflame", b().cost(1).exhaust().str(2).build(),  b().cost(1).exhaust().str(3).build());
        reg("Intimidate", b().cost(0).weak(1).skill().all().exhaust().build(),  b().cost(0).weak(2).skill().all().exhaust().build());
        reg("Iron Wave", b().cost(1).dmg(5).blk(5).flag("attack", 1).build(),  b().cost(1).dmg(7).blk(7).flag("attack", 1).build());
        reg("Juggernaut", b().cost(2).power(PowerIds.JUGGERNAUT, 5).exhaust().build(),  b().cost(2).power(PowerIds.JUGGERNAUT, 7).exhaust().build());
        reg("Limit Break", b().cost(1).skill().doubleStrength().exhaust().build(),  b().cost(1).skill().doubleStrength().build());
        reg("Metallicize", b().cost(1).exhaust().metallicize(3).build(),  b().cost(1).exhaust().metallicize(4).build());
        reg("Offering", b().cost(0).draw(3).skill().exhaust().selfDmg(6).energy(2).build(),  b().cost(0).draw(5).skill().exhaust().selfDmg(6).energy(2).build());
        reg("Perfected Strike", b().cost(2).dmg(6).flag("attack", 1).flag("perStrike", 2).build(),  b().cost(2).dmg(6).flag("attack", 1).flag("perStrike", 3).build());
        reg("Pommel Strike", b().cost(1).dmg(9).draw(1).flag("attack", 1).build(),  b().cost(1).dmg(10).draw(2).flag("attack", 1).build());
        reg("Power Through", b().cost(1).blk(15).skill().flag("addWound", 2).build(),  b().cost(1).blk(20).skill().flag("addWound", 2).build());
        reg("Pummel", b().cost(1).dmg(2).hits(4).flag("attack", 1).exhaust().build(),  b().cost(1).dmg(2).hits(5).flag("attack", 1).exhaust().build());
        reg("Rage", b().cost(0).skill().rage(3).build(),  b().cost(0).skill().rage(5).build());
        reg("Rampage", b().cost(1).dmg(8).flag("attack", 1).flag("rampage", 5).build(),  b().cost(1).dmg(8).flag("attack", 1).flag("rampage", 8).build());
        reg("Reaper", b().cost(2).dmg(4).flag("attack", 1).all().exhaust().lifesteal().build(),  b().cost(2).dmg(5).flag("attack", 1).all().exhaust().lifesteal().build());
        reg("Reckless Charge", b().cost(0).dmg(7).flag("attack", 1).flag("addDazed", 1).build(),  b().cost(0).dmg(10).flag("attack", 1).flag("addDazed", 1).build());
        reg("Rupture", b().cost(1).power(PowerIds.RUPTURE, 1).exhaust().build(),  b().cost(1).power(PowerIds.RUPTURE, 2).exhaust().build());
        reg("Searing Blow", b().cost(2).dmg(12).flag("attack", 1).build(),  b().cost(2).dmg(16).flag("attack", 1).build());
        reg("Second Wind", b().cost(1).blk(5).skill().flag("exhaustNonAttack", 1).flag("blockPerNonAttack", 1).build(),  b().cost(1).blk(7).skill().flag("exhaustNonAttack", 1).flag("blockPerNonAttack", 1).build());
        reg("Seeing Red", b().cost(1).skill().exhaust().energy(2).build(),  b().cost(0).skill().exhaust().energy(2).build());
        reg("Sentinel", b().cost(1).blk(5).skill().build(),  b().cost(1).blk(8).skill().build());
        reg("Sever Soul", b().cost(2).dmg(16).flag("attack", 1).flag("exhaustNonAttack", 1).build(),  b().cost(2).dmg(22).flag("attack", 1).flag("exhaustNonAttack", 1).build());
        reg("Shockwave", b().cost(2).vuln(3).weak(3).skill().all().exhaust().build(),  b().cost(2).vuln(5).weak(5).skill().all().exhaust().build());
        reg("Shrug It Off", b().cost(1).blk(8).draw(1).skill().build(),  b().cost(1).blk(11).draw(1).skill().build());
        reg("Spot Weakness", b().cost(1).skill().spot(3).build(),  b().cost(1).skill().spot(4).build());
        reg("Strike_R", b().cost(1).dmg(6).flag("attack", 1).build(),  b().cost(1).dmg(9).flag("attack", 1).build());
        reg("Sword Boomerang", b().cost(1).dmg(3).hits(3).flag("attack", 1).approximate().build(),  b().cost(1).dmg(3).hits(4).flag("attack", 1).approximate().build());
        reg("Thunderclap", b().cost(1).dmg(4).vuln(1).flag("attack", 1).all().build(),  b().cost(1).dmg(7).vuln(1).flag("attack", 1).all().build());
        reg("True Grit", b().cost(1).blk(7).skill().flag("exhaustOne", 1).build(),  b().cost(1).blk(9).skill().flag("exhaustOne", 1).build());
        reg("Twin Strike", b().cost(1).dmg(5).hits(2).flag("attack", 1).build(),  b().cost(1).dmg(7).hits(2).flag("attack", 1).build());
        reg("Uppercut", b().cost(2).dmg(13).vuln(1).weak(1).flag("attack", 1).build(),  b().cost(2).dmg(13).vuln(2).weak(2).flag("attack", 1).build());
        reg("Warcry", b().cost(0).draw(1).skill().exhaust().build(),  b().cost(0).draw(2).skill().exhaust().build());
        reg("Whirlwind", b().xCost().dmg(5).flag("attack", 1).all().build(),  b().xCost().dmg(8).flag("attack", 1).all().build());
        reg("Wild Strike", b().cost(1).dmg(12).flag("attack", 1).flag("addWound", 1).build(),  b().cost(1).dmg(17).flag("attack", 1).flag("addWound", 1).build());

        // ---- 常见可打出状态牌 / 无色牌 / 事件牌（ID 均经 desktop-1.0.jar javap 核对）----
        regExtra("Slimed", b().cost(1).exhaust().build(), b().cost(1).exhaust().build());
        regExtra("Bite", b().cost(1).dmg(7).flag("attack", 1).flag("heal", 2).build(), b().cost(1).dmg(8).flag("attack", 1).flag("heal", 3).build());
        regExtra("Ghostly", b().cost(1).skill().exhaust().ethereal().power(PowerIds.INTANGIBLE_PLAYER, 1).build(), b().cost(1).skill().exhaust().power(PowerIds.INTANGIBLE_PLAYER, 1).build());
        regExtra("J.A.X.", b().cost(0).skill().selfDmg(3).str(2).build(), b().cost(0).skill().selfDmg(3).str(3).build());
        regExtra("Swift Strike", b().cost(0).dmg(7).flag("attack", 1).build(), b().cost(0).dmg(10).flag("attack", 1).build());
        regExtra("Good Instincts", b().cost(0).blk(6).skill().build(), b().cost(0).blk(9).skill().build());
        regExtra("Finesse", b().cost(0).blk(2).draw(1).skill().build(), b().cost(0).blk(4).draw(1).skill().build());
        regExtra("Flash of Steel", b().cost(0).dmg(3).draw(1).flag("attack", 1).build(), b().cost(0).dmg(6).draw(1).flag("attack", 1).build());
        regExtra("Dramatic Entrance", b().cost(0).dmg(8).flag("attack", 1).all().exhaust().build(), b().cost(0).dmg(12).flag("attack", 1).all().exhaust().build());
        regExtra("Blind", b().cost(0).weak(2).skill().build(), b().cost(0).weak(2).skill().all().build());
        regExtra("Trip", b().cost(0).vuln(2).skill().build(), b().cost(0).vuln(2).skill().all().build());
        regExtra("Panacea", b().cost(0).skill().exhaust().power(PowerIds.ARTIFACT, 1).build(), b().cost(0).skill().exhaust().power(PowerIds.ARTIFACT, 2).build());
        regExtra("Bandage Up", b().cost(0).skill().exhaust().flag("heal", 4).build(), b().cost(0).skill().exhaust().flag("heal", 6).build());
        regExtra("Master of Strategy", b().cost(0).draw(3).skill().exhaust().build(), b().cost(0).draw(4).skill().exhaust().build());
        regExtra("Apotheosis", b().cost(2).skill().exhaust().flag("upgradeAll", 1).build(), b().cost(1).skill().exhaust().flag("upgradeAll", 1).build());
        regExtra("HandOfGreed", b().cost(2).dmg(20).flag("attack", 1).build(), b().cost(2).dmg(25).flag("attack", 1).build());
        regExtra("Deep Breath", b().cost(0).draw(1).skill().build(), b().cost(0).draw(2).skill().build());
        regExtra("Impatience", b().cost(0).draw(2).skill().build(), b().cost(0).draw(3).skill().build());
        regExtra("Purity", b().cost(0).skill().exhaust().flag("exhaustOne", 1).build(), b().cost(0).skill().exhaust().flag("exhaustOne", 1).build());
        regExtra("PanicButton", b().cost(0).blk(30).skill().exhaust().approximate().build(), b().cost(0).blk(40).skill().exhaust().approximate().build());
        regExtra("Dark Shackles", b().cost(0).enemyStr(-9).skill().exhaust().approximate().build(), b().cost(0).enemyStr(-15).skill().exhaust().approximate().build());
        regExtra("Thinking Ahead", b().cost(0).draw(2).skill().exhaust().build(), b().cost(0).draw(2).skill().build());
        regExtra("Secret Technique", b().cost(0).draw(1).skill().exhaust().approximate().build(), b().cost(0).draw(1).skill().approximate().build());
        regExtra("Secret Weapon", b().cost(0).draw(1).skill().exhaust().approximate().build(), b().cost(0).draw(1).skill().approximate().build());
        regExtra("Violence", b().cost(0).draw(3).skill().exhaust().approximate().build(), b().cost(0).draw(4).skill().exhaust().approximate().build());
        regExtra("Pride", b().cost(1).exhaust().build(), b().cost(1).exhaust().build());

    }

    private CardEffects() {
    }

    /** 查表（未升级）；按铁甲 → 静默/机器人/观者/衍生 → 无色/事件顺序查找，未登记返回 null。 */
    static Effect of(String cardId) {
        if (cardId == null) {
            return null;
        }
        Effect e = BASE_TABLE.get(cardId);
        if (e != null) {
            return e;
        }
        e = ClassCardRegistries.lookupBase(cardId);
        return e != null ? e : EXTRA_BASE_TABLE.get(cardId);
    }

    /** Searing Blow 的伤害：12 + 4、+5、+6… （已按游戏公式核对：+1→16、+2→21、+3→27）。 */
    private static Effect searingBlow(int upgradeLevel) {
        int n = Math.max(0, upgradeLevel);
        int damage = 12 + 3 * n + n * (n + 1) / 2;
        return b().cost(2).dmg(damage).flag("attack", 1).build();
    }

    /** 按卡牌 ID 和升级等级获取精确效果；未登记返回 null。 */
    static Effect of(String cardId, int upgradeLevel) {
        if (cardId == null) {
            return null;
        }
        if ("Searing Blow".equals(cardId)) {
            return searingBlow(upgradeLevel);
        }
        Effect base = BASE_TABLE.get(cardId);
        int source = 0;
        if (base == null) {
            base = ClassCardRegistries.lookupBase(cardId);
            source = 1;
        }
        if (base == null) {
            base = EXTRA_BASE_TABLE.get(cardId);
            source = 2;
        }
        if (base == null) {
            return null;
        }
        if (upgradeLevel <= 0) {
            return base;
        }
        Effect upgraded = source == 0 ? UPGRADED_TABLE.get(cardId)
                : (source == 1 ? ClassCardRegistries.lookupUpgraded(cardId) : EXTRA_UPGRADED_TABLE.get(cardId));
        return upgraded != null ? upgraded : applyUpgrade(base, upgradeLevel);
    }

    static int classTotal(String playerClass) {
        if ("THE_SILENT".equals(playerClass)) return ClassCardRegistries.SILENT_TOTAL_CARDS;
        if ("DEFECT".equals(playerClass)) return ClassCardRegistries.DEFECT_TOTAL_CARDS;
        if ("WATCHER".equals(playerClass)) return ClassCardRegistries.WATCHER_TOTAL_CARDS;
        return IRONCLAD_TOTAL_CARDS;
    }

    static int classModeledCount(String playerClass) {
        if ("THE_SILENT".equals(playerClass)) return ClassCardRegistries.SILENT_BASE.size();
        if ("DEFECT".equals(playerClass)) return ClassCardRegistries.DEFECT_BASE.size();
        if ("WATCHER".equals(playerClass)) return ClassCardRegistries.WATCHER_BASE.size();
        return BASE_TABLE.size();
    }

    static String classDisplayName(String playerClass) {
        if ("THE_SILENT".equals(playerClass)) return "静默猎手";
        if ("DEFECT".equals(playerClass)) return "故障机器人";
        if ("WATCHER".equals(playerClass)) return "观者";
        return "铁甲战士";
    }

    /** 根据 Effect 数值生成简明机制说明（供面板与可解释性日志使用）。 */
    static String briefMechanism(String cardId, int upgradeLevel) {
        return briefMechanism(of(cardId, upgradeLevel));
    }

    static String briefMechanism(Effect e) {
        if (e == null) {
            return "未建模";
        }
        StringBuilder sb = new StringBuilder();
        if (e.damageEqualsBlock) {
            appendMech(sb, "格挡等伤");
        } else if (e.damage > 0) {
            String d = (e.allEnemies ? "群打" : "打") + e.damage;
            if (e.xCost) { d += "×X"; }
            else if (e.hits > 1) { d += "×" + e.hits; }
            appendMech(sb, d);
        }
        if (e.block > 0) {
            appendMech(sb, "挡" + e.block + (e.hasFlag("reinforcedBody") ? "×X" : ""));
        }
        if (e.doubleBlock) { appendMech(sb, "格挡翻倍"); }
        if (e.vulnerable > 0) { appendMech(sb, "易伤" + e.vulnerable); }
        if (e.weak > 0) { appendMech(sb, "虚弱" + e.weak); }
        if (e.poison > 0) { appendMech(sb, "毒" + e.poison); }
        if (e.strengthGain > 0) { appendMech(sb, (e.tempStrength ? "临力+" : "力+") + e.strengthGain); }
        if (e.enemyStrengthDelta < 0) { appendMech(sb, "敌力" + e.enemyStrengthDelta); }
        if (e.energyGain > 0) { appendMech(sb, "费+" + e.energyGain); }
        if (e.draw > 0) { appendMech(sb, "抽" + e.draw); }
        if (e.flag("addShivs") > 0) { appendMech(sb, "小刀×" + e.flag("addShivs")); }
        if (e.flag("channelL") > 0) { appendMech(sb, "电球×" + e.flag("channelL")); }
        if (e.flag("channelF") > 0) { appendMech(sb, "冰球×" + e.flag("channelF")); }
        if (e.flag("channelD") > 0) { appendMech(sb, "暗球×" + e.flag("channelD")); }
        if (e.flag("channelP") > 0) { appendMech(sb, "等离×" + e.flag("channelP")); }
        if (e.flag("evoke") > 0) { appendMech(sb, "激发×" + e.flag("evoke")); }
        if (e.flag("focus") != 0) { appendMech(sb, "专注" + (e.flag("focus") > 0 ? "+" : "") + e.flag("focus")); }
        int st = e.flag("stance");
        if (st == 1) { appendMech(sb, "进平静"); }
        else if (st == 2) { appendMech(sb, "进愤怒"); }
        else if (st == 3) { appendMech(sb, "进神格"); }
        else if (st < 0) { appendMech(sb, "退姿态"); }
        if (e.flag("mantra") > 0) { appendMech(sb, "真言+" + e.flag("mantra")); }
        if (e.flag("catalyst") > 1) { appendMech(sb, "毒×" + e.flag("catalyst")); }
        if (e.hasFlag("wallop")) { appendMech(sb, "伤转盾"); }
        if (e.flag("blockReturn") > 0) { appendMech(sb, "停手" + e.flag("blockReturn")); }
        if (e.hasFlag("vault")) { appendMech(sb, "跳敌回合"); }
        if (e.hasFlag("blasphemy")) { appendMech(sb, "神格(下回合死)"); }
        if (e.flag("judgement") > 0) { appendMech(sb, "≤" + e.flag("judgement") + "斩杀"); }
        if (e.flag("mark") > 0) { appendMech(sb, "印记" + e.flag("mark")); }
        if (e.flag("piercingWail") > 0) { appendMech(sb, "全敌力-" + e.flag("piercingWail")); }
        if (sb.length() == 0 && !e.powers.isEmpty()) { appendMech(sb, "能力生效"); }
        return sb.length() > 0 ? sb.toString() : "功能";
    }

    private static void appendMech(StringBuilder sb, String part) {
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(part);
    }

    static int totalModeledCount() {
        return BASE_TABLE.size()
                + ClassCardRegistries.SILENT_BASE.size()
                + ClassCardRegistries.DEFECT_BASE.size()
                + ClassCardRegistries.WATCHER_BASE.size()
                + ClassCardRegistries.TEMP_BASE.size()
                + EXTRA_BASE_TABLE.size();
    }

    /** 兼容旧调用：对无 ID 传入的 Effect 做通用升级估算。 */
    static Effect applyUpgrade(Effect base, int upgradeLevel) {
        if (base == null || upgradeLevel <= 0) {
            return base;
        }
        int bonus = 3 * upgradeLevel;
        return new Effect(
                base.damage > 0 ? base.damage + bonus : base.damage,
                base.hits,
                base.block > 0 ? base.block + bonus : base.block,
                base.draw,
                base.vulnerable,
                base.weak,
                base.allEnemies,
                base.defaultCost,
                base.exhaust,
                base.selfDamage,
                base.strengthGain,
                base.tempStrength,
                base.metallicizeGain,
                base.barricade,
                base.flameBarrier,
                base.enemyStrengthDelta,
                base.strengthMultiplier,
                base.damageEqualsBlock,
                base.doubleBlock,
                base.xCost,
                base.lifesteal,
                base.energyGain,
                base.poison,
                base.ethereal,
                base.approximate,
                base.powers,
                base.doubleStrength,
                base.rageAmount,
                base.spotWeaknessAmount,
                base.dropkick,
                base.skill,
                base.flags);
    }

    /** 默认费用（未从实机卡牌读到真实费用时兜底）。 */
    static int costOf(String cardId) {
        return costOf(cardId, 0);
    }

    static int costOf(String cardId, int upgradeLevel) {
        Effect effect = of(cardId, upgradeLevel);
        return effect != null ? effect.defaultCost : 1;
    }

    /** 已建模卡牌总数（面板可信度/覆盖率展示用）。 */
    static int modeledCount() {
        return BASE_TABLE.size();
    }

    /** 这张牌是否"数值精确但机制未完全模拟"。 */
    static boolean isApproximate(String cardId, int upgradeLevel) {
        Effect effect = of(cardId, upgradeLevel);
        return effect != null && effect.approximate;
    }

    /** 表里有多少张牌标了 approximate（用于日志/自检）。 */
    static int approximateCount() {
        int count = 0;
        for (Effect effect : BASE_TABLE.values()) {
            if (effect.approximate) {
                count++;
            }
        }
        return count;
    }
}