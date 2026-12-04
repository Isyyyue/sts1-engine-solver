package combatsolver.sts1;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * STS1 能力 ID 常量与建模覆盖集合（全四职业：铁甲 / 静默猎手 / 故障机器人 / 观者）。
 *
 * 所有字符串均通过 javap 核对 desktop-1.0.jar 的 {@code POWER_ID} 常量：
 * 特别注意：
 * - 虚弱的真实 ID 是 {@code "Weakened"}（不是 {@code "Weak"}）
 * - 精神堡垒 MentalFortress 的真实 ID 是 {@code "Controlled"}
 * - 狂奔 Rushdown 的真实 ID 是 {@code "Adaptation"}
 * - 压力点 Mark 的真实 ID 是 {@code "PathToVictoryPower"}
 */
final class PowerIds {

    static final String STRENGTH = "Strength";
    static final String DEXTERITY = "Dexterity";
    static final String VULNERABLE = "Vulnerable";
    static final String WEAK = "Weakened";
    static final String FRAIL = "Frail";
    static final String POISON = "Poison";
    static final String THORNS = "Thorns";
    static final String METALLICIZE = "Metallicize";
    static final String FLAME_BARRIER = "Flame Barrier";
    static final String PLATED_ARMOR = "Plated Armor";
    static final String ARTIFACT = "Artifact";
    static final String RITUAL = "Ritual";
    static final String BARRICADE = "Barricade";
    static final String INTANGIBLE = "Intangible";
    static final String INTANGIBLE_PLAYER = "IntangiblePlayer";
    /** Flex 回合末掉力量的能力 ID（LoseStrengthPower.POWER_ID = "Flex"）。 */
    static final String LOSE_STRENGTH = "Flex";
    /** 速度药水回合末掉敏捷（LoseDexterityPower.POWER_ID = "DexLoss"）。 */
    static final String LOSE_DEXTERITY = "DexLoss";
    /** 再生（RegenPower.POWER_ID = "Regeneration"）：回合末回血并减 1 层。 */
    static final String REGEN = "Regeneration";
    // ---- 铁甲能力 ----
    static final String DEMON_FORM = "Demon Form";
    static final String BERSERK = "Berserk";
    static final String BRUTALITY = "Brutality";
    static final String COMBUST = "Combust";
    static final String FEEL_NO_PAIN = "Feel No Pain";
    static final String JUGGERNAUT = "Juggernaut";
    static final String RUPTURE = "Rupture";
    static final String CORRUPTION = "Corruption";
    static final String RAGE = "Rage";
    static final String EVOLVE = "Evolve";
    static final String DARK_EMBRACE = "Dark Embrace";
    static final String FIRE_BREATHING = "Fire Breathing";
    // ---- 敌人侧能力 ----
    static final String CURL_UP = "Curl Up";
    static final String MALLEABLE = "Malleable";
    static final String ANGRY = "Angry";
    /** 地精大块头激怒（AngerPower.POWER_ID = "Anger"）：玩家每打出一张技能牌获得力量。 */
    static final String ENRAGE = "Anger";
    static final String SHARP_HIDE = "Sharp Hide";
    static final String SPORE_CLOUD = "Spore Cloud";
    static final String BEAT_OF_DEATH = "BeatOfDeath";
    /** 时间吞噬者 12 牌强制结束回合（TimeWarpPower.POWER_ID = "Time Warp"）。 */
    static final String TIME_WARP = "Time Warp";
    /** 腐化之心每回合伤害上限（InvinciblePower.POWER_ID = "Invincible"）。 */
    static final String INVINCIBLE = "Invincible";
    // ---- 通用/敌人扩展能力 ----
    static final String BUFFER = "Buffer";
    static final String VIGOR = "Vigor";
    static final String BLUR = "Blur";
    static final String SPLIT = "Split";
    static final String MODE_SHIFT = "Mode Shift";
    static final String LIFE_LINK = "Life Link";
    static final String UNAWAKENED = "Unawakened";
    static final String REACTIVE = "Reactive";
    static final String CURIOSITY = "Curiosity";
    static final String FLIGHT = "Flight";
    static final String CONSTRICTED = "Constricted";
    static final String PAINFUL_STABS = "Painful Stabs";
    static final String SHIFTING = "Shifting";
    static final String NO_DRAW = "No Draw";
    static final String DRAW_REDUCTION = "Draw Reduction";
    static final String SLOW = "Slow";
    /** 钢笔尖就绪状态能力（PenNibPower.POWER_ID = "Pen Nib"）：下一张攻击牌双倍伤害。 */
    static final String PEN_NIB = "Pen Nib";
    /** 敌人临时减力后在敌人回合末回加力量（GainStrengthPower.POWER_ID = "Shackled"）。 */
    static final String SHACKLED = "Shackled";
    static final String DUPLICATION = "DuplicationPower";
    static final String DRAW_CARD_NEXT_TURN = "Draw Card";
    static final String ENERGIZED = "Energized";
    static final String ENERGIZED_BLUE = "EnergizedBlue";

    // ---- 静默猎手（Silent）能力（javap 核对 desktop-1.0.jar）----
    static final String ACCURACY = "Accuracy";
    static final String AFTER_IMAGE = "After Image";
    static final String BURST = "Burst";
    static final String CHOKE = "Choked";
    static final String CORPSE_EXPLOSION = "CorpseExplosionPower";
    static final String DOUBLE_DAMAGE = "Double Damage";
    static final String ENVENOM = "Envenom";
    static final String INFINITE_BLADES = "Infinite Blades";
    static final String NEXT_TURN_BLOCK = "Next Turn Block";
    static final String NOXIOUS_FUMES = "Noxious Fumes";
    static final String PHANTASMAL = "Phantasmal";
    static final String THOUSAND_CUTS = "Thousand Cuts";
    static final String WRAITH_FORM = "Wraith Form v2";

    // ---- 故障机器人（Defect）能力（javap 核对 desktop-1.0.jar）----
    static final String FOCUS = "Focus";
    static final String BIAS = "Bias";
    static final String ECHO_FORM = "Echo Form";
    static final String ELECTRO = "Electro";
    static final String EQUILIBRIUM = "Equilibrium";
    static final String HEATSINK = "Heatsink";
    static final String LOCK_ON = "Lockon";
    static final String LOOP = "Loop";
    static final String REPAIR = "Repair";
    static final String STATIC_DISCHARGE = "StaticDischarge";
    static final String STORM = "Storm";
    static final String AMPLIFY = "Amplify";

    // ---- 观者（Watcher）能力（javap 核对 desktop-1.0.jar）----
    static final String BATTLE_HYMN = "BattleHymn";
    static final String BLOCK_RETURN = "BlockReturnPower";
    static final String DEVA_FORM = "DevaForm";
    static final String DEVOTION = "DevotionPower";
    static final String END_TURN_DEATH = "EndTurnDeath";
    static final String ENERGY_DOWN = "EnergyDownPower";
    static final String FREE_ATTACK = "FreeAttackPower";
    static final String LIKE_WATER = "LikeWaterPower";
    static final String MANTRA = "Mantra";
    static final String MARK = "PathToVictoryPower";
    static final String MENTAL_FORTRESS = "Controlled";
    static final String OMEGA = "OmegaPower";
    static final String RUSHDOWN = "Adaptation";
    static final String WAVE_OF_THE_HAND = "WaveOfTheHandPower";
    static final String WRATH_NEXT_TURN = "WrathNextTurnPower";
    static final String NIRVANA = "Nirvana";

    private static final Set<String> MODELED = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    STRENGTH,
                    DEXTERITY,
                    VULNERABLE,
                    WEAK,
                    FRAIL,
                    POISON,
                    THORNS,
                    METALLICIZE,
                    FLAME_BARRIER,
                    PLATED_ARMOR,
                    ARTIFACT,
                    RITUAL,
                    BARRICADE,
                    INTANGIBLE,
                    INTANGIBLE_PLAYER,
                    LOSE_STRENGTH,
                    LOSE_DEXTERITY,
                    REGEN,
                    DEMON_FORM,
                    BERSERK,
                    BRUTALITY,
                    COMBUST,
                    FEEL_NO_PAIN,
                    JUGGERNAUT,
                    RUPTURE,
                    CORRUPTION,
                    RAGE,
                    EVOLVE,
                    DARK_EMBRACE,
                    FIRE_BREATHING,
                    CURL_UP,
                    MALLEABLE,
                    ANGRY,
                    ENRAGE,
                    SHARP_HIDE,
                    SPORE_CLOUD,
                    BEAT_OF_DEATH,
                    TIME_WARP,
                    INVINCIBLE,
                    BUFFER,
                    VIGOR,
                    BLUR,
                    // SPLIT 暂不进 MODELED：尚未动态拆分敌人数列，宁可显式告警绝不假装建模
                    FLIGHT,
                    CONSTRICTED,
                    PAINFUL_STABS,
                    SHIFTING,
                    NO_DRAW,
                    DRAW_REDUCTION,
                    SLOW,
                    PEN_NIB,
                    SHACKLED,
                    DUPLICATION,
                    DRAW_CARD_NEXT_TURN,
                    ENERGIZED,
                    ENERGIZED_BLUE,
                    // 静默猎手
                    ACCURACY,
                    AFTER_IMAGE,
                    BURST,
                    CHOKE,
                    CORPSE_EXPLOSION,
                    DOUBLE_DAMAGE,
                    ENVENOM,
                    INFINITE_BLADES,
                    NEXT_TURN_BLOCK,
                    NOXIOUS_FUMES,
                    PHANTASMAL,
                    THOUSAND_CUTS,
                    WRAITH_FORM,
                    // 故障机器人
                    FOCUS,
                    BIAS,
                    ECHO_FORM,
                    ELECTRO,
                    EQUILIBRIUM,
                    HEATSINK,
                    LOCK_ON,
                    LOOP,
                    REPAIR,
                    STATIC_DISCHARGE,
                    STORM,
                    AMPLIFY,
                    // 观者
                    BATTLE_HYMN,
                    BLOCK_RETURN,
                    DEVA_FORM,
                    DEVOTION,
                    END_TURN_DEATH,
                    ENERGY_DOWN,
                    FREE_ATTACK,
                    LIKE_WATER,
                    MANTRA,
                    MARK,
                    MENTAL_FORTRESS,
                    OMEGA,
                    RUSHDOWN,
                    WAVE_OF_THE_HAND,
                    WRATH_NEXT_TURN,
                    NIRVANA
            )));

    /** 仅作展示或被动标记、不影响单场伤害/格挡结算的常见能力（避免无意义告警）。 */
    private static final Set<String> COSMETIC = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    "Minion",
                    "Stasis",
                    "Thievery"
            )));

    /** U3：未建模的结构性敌方机制能力（存在时显式拒解，宁可不出路线也不给假解）。 */
    private static final Set<String> UNSUPPORTED_STRUCTURAL = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    LIFE_LINK,
                    UNAWAKENED,
                    REACTIVE,
                    CURIOSITY
            )));

    private PowerIds() {
    }

    /** 将外部/历史别名归一化为游戏内真实 POWER_ID（如 "Weak" → "Weakened"）。 */
    static String normalize(String id) {
        if ("Weak".equals(id)) {
            return WEAK;
        }
        return id;
    }

    /** 已建模能力数量（启动横幅自检用）。 */
    static int modeledPowerCount() {
        return MODELED.size();
    }

    static boolean isModeled(String id) {
        return id != null && MODELED.contains(normalize(id));
    }

    /** U6：已完整实现动态敌人数列分裂建模的史莱姆家族。 */
    static boolean isModeledSplitEnemy(String enemyId) {
        return "SlimeBoss".equals(enemyId)
                || "AcidSlime_L".equals(enemyId)
                || "SpikeSlime_L".equals(enemyId);
    }

    /** U3：判断敌方某个能力是否属于“尚未建模的结构性机制”（需前置阻断并显式提示）。 */
    static boolean isUnsupportedStructuralEnemyPower(String powerId, String enemyId) {
        if (powerId == null) {
            return false;
        }
        String norm = normalize(powerId);
        if (SPLIT.equals(norm)) {
            return !isModeledSplitEnemy(enemyId);
        }
        return UNSUPPORTED_STRUCTURAL.contains(norm);
    }

    /** amount==0 仍具语义的能力（Time Warp 0/12 计数、Invincible 本回合已打满 0 额度）。 */
    static boolean isZeroMeaningful(String id) {
        if (id == null) {
            return false;
        }
        String norm = normalize(id);
        return TIME_WARP.equals(norm) || INVINCIBLE.equals(norm);
    }

    static boolean isCosmetic(String id) {
        return id != null && COSMETIC.contains(id);
    }

    /** 在 STS1 中 amount 常为 -1 的存在型能力（只要存在即表示生效）。 */
    static boolean isPresenceOnly(String id) {
        return BARRICADE.equals(id)
                || CORRUPTION.equals(id)
                || ELECTRO.equals(id)
                || END_TURN_DEATH.equals(id)
                || NO_DRAW.equals(id);
    }
}