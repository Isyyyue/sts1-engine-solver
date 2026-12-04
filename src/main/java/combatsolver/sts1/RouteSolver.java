package combatsolver.sts1;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 跨回合战斗路线搜索核心（STS1 单人模式）：
 * - 统一能力表（Map<String, Integer>）：玩家与每个敌人各自维护独立能力映射。
 * - 显式触发点：ON_TURN_START / ON_TAKE_DAMAGE / ON_TURN_END / ON_VICTORY。
 * - 逐瓶药水策略（SMART / PROTECTED / FORCED）+ 动作胶囊视觉类型与精确击杀标记。
 * - 耗时保护：支持 deadline 硬上限（如 500ms），超时安全返回当前最优路线并标记 timedOut。
 * - 严格记账：未建模卡牌/药水/能力/遗物全部显式记录到 Result，绝不当 0 蒙混。
 */
final class RouteSolver {

    private RouteSolver() {
    }

    /** 动作胶囊视觉类型（对齐 STS2 SolverActionPill 色条配色）。 */
    enum VisualKind {
        ATTACK,
        SKILL,
        POWER,
        POTION
    }

    /** 搜索态里的药水槽位：保留槽位号与逐瓶策略。 */
    private static final class PotionEntry {
        final int slot;
        final String id;
        final PotionDirective directive;

        PotionEntry(int slot, String id, PotionDirective directive) {
            this.slot = slot;
            this.id = id;
            this.directive = directive != null ? directive : PotionDirective.SMART;
        }
    }

    /** 手牌/牌堆条目：ID + 真实费用 + 升级等级 + 效果（null = 未登记）。 */
    static final class HandEntry {
        final String id;
        final int cost;
        final int upgradeLevel;
        final boolean exhaust;
        final CardEffects.Effect effect;
        /** 实机快照抓到的动态基础伤害/格挡（用于 Genetic Algorithm / Blizzard / Steam / Stack 等），-1 表示未设置。 */
        final int liveBaseDamage;
        final int liveBaseBlock;

        HandEntry(String id, int cost, int upgradeLevel, boolean exhaust, CardEffects.Effect effect) {
            this(id, cost, upgradeLevel, exhaust, effect, -1, -1);
        }

        HandEntry(String id, int cost, int upgradeLevel, boolean exhaust, CardEffects.Effect effect,
                  int liveBaseDamage, int liveBaseBlock) {
            this.id = id;
            this.cost = cost;
            this.upgradeLevel = upgradeLevel;
            this.exhaust = exhaust || (effect != null && effect.exhaust);
            this.effect = effect;
            this.liveBaseDamage = liveBaseDamage;
            this.liveBaseBlock = liveBaseBlock;
        }
    }

    /** 回合内的一个动作：打一张牌，或用一瓶药。 */
    static final class Action {
        final boolean potion;
        final String id;
        final int cost;
        final int target;
        final int handIndex;
        final int potionSlot;
        final boolean forcedPotion;
        final VisualKind visualKind;
        final CardEffects.Effect cardEffect;
        final PotionEffects.Effect potionEffect;
        /** 该动作直接击杀的敌人标签列表（用于胶囊绿色击杀高亮）。 */
        final List<String> kills = new ArrayList<String>();

        private Action(boolean potion, String id, int cost, int target, int handIndex,
                       int potionSlot, boolean forcedPotion, VisualKind visualKind,
                       CardEffects.Effect cardEffect, PotionEffects.Effect potionEffect) {
            this.potion = potion;
            this.id = id;
            this.cost = cost;
            this.target = target;
            this.handIndex = handIndex;
            this.potionSlot = potionSlot;
            this.forcedPotion = forcedPotion;
            this.visualKind = visualKind;
            this.cardEffect = cardEffect;
            this.potionEffect = potionEffect;
        }

        static Action card(String id, int cost, int target, int handIndex, CardEffects.Effect effect) {
            VisualKind kind = VisualKind.SKILL;
            if (effect != null) {
                if (effect.barricade || effect.metallicizeGain > 0
                        || (effect.strengthGain > 0 && !effect.tempStrength)) {
                    kind = VisualKind.POWER;
                } else if (effect.dealsAttackDamage()) {
                    kind = VisualKind.ATTACK;
                }
            }
            return new Action(false, id, cost, target, handIndex, -1, false, kind, effect, null);
        }

        static Action potion(String id, int target, int slot, boolean forced, PotionEffects.Effect effect) {
            return new Action(true, id, 0, target, -1, slot, forced, VisualKind.POTION, null, effect);
        }
    }

    /** 一个回合的结算结果。 */
    static final class TurnStep {
        int turn;
        /** 实机绝对战斗回合数（如第 4 回合、第 5 回合），用于 UI 对齐二代显示。 */
        int combatTurn;
        final List<Action> actions = new ArrayList<Action>();
        String[] enemyLabels;
        String[] enemyIds;
        /** U6：若本回合发生史莱姆分裂，保存分裂后的敌方标签（与 enemyHpAfter 下标对齐）。 */
        String[] enemyLabelsAfter;
        int[] enemyHpAfter;
        int damageDealt;
        int damageTaken;
        int combatHeal;
        int hpAfter;
        /** 玩家本回合行动结束、敌人出手前的格挡值（AUTO_PAUSE 与候选对比用）。 */
        int blockBeforeEnemy;
        /** 敌人出手后残余格挡。 */
        int blockAfter;
        int enemiesAlive;
        boolean lethal;
        boolean estimated;
        /** P6：本回合敌人意图是否确定（首回合实机快照=true；后续全走无外部依赖的图重放=true；表估计/未知/外部依赖=false）。 */
        boolean certain = true;
        /** P6：本回合敌人意图来源（"real" | "graph" | "graph-partial" | "graph-ext" | "table-est" | "unknown"）。 */
        String intentSource = "real";
        /** C4（P8）：本回合由 cardRandomRng 确定性生成的牌 ID 列表（用于 CARDGEN 日志）。 */
        final List<String> generatedCards = new ArrayList<String>();
        int energyLeft;
        /** U1：本回合执行完毕进入下回合初的承诺对账戳（仅对最优路线填充，搜索期零开销）。 */
        ContinuationStamp nextTurnStamp;
        transient State predictedNextState;
        private String cachedLabel;
    }

    /** 一条完整路线。 */
    static final class Route {
        final List<TurnStep> steps = new ArrayList<TurnStep>();
        int totalDamageTaken;
        int totalDamageDealt;
        int combatHeal;
        int postCombatHeal;
        int finalHp;
        boolean enemyDead;
        /** 兼容旧字段，与 deadInHorizon 保持一致。 */
        boolean playerDead;
        /** 缺陷 G：搜索视野内任一回合确实出现 hpAfter <= 0。 */
        boolean deadInHorizon;
        /** 缺陷 G：视野耗尽时玩家仍存活但敌人未清场（超出视野未知）。 */
        boolean unknownBeyond;
        int killTurn;

        /** 本回合（第 1 步）执行完是否真的会死（hpAfter <= 0）。 */
        boolean diesThisTurn() {
            return !steps.isEmpty() && steps.get(0).hpAfter <= 0;
        }
        /** 清场所在的实机绝对回合数（用于面板状态徽章）。 */
        int killCombatTurn;
        int enemyCount;
        int minEnemiesAlive;
        /** 非清场态威胁记账：牌堆塞入状态牌数 / 玩家永久力敏损失 / 敌方净增力量 / 医药箱主动消耗的状态牌数。 */
        int statusCardsAdded;
        int statusCardsExhausted;
        int playerStatLoss;
        int enemyStrGained;

        int score() {
            int netDamageTaken = totalDamageTaken - postCombatHeal - combatHeal;
            int killed = Math.max(0, enemyCount - minEnemiesAlive);
            int forcedUsed = forcedPotionUseCount();
            int optionalUsed = Math.max(0, potionUseCount() - forcedUsed);
            if (killTurn > 0) {
                // 清场路线严格对齐 sts1-engine-solver / STS2 字典序主次：
                // 获胜 > 存活 > 净掉血 + 可选药水三档等价血量(9/14/18 HP) > 击杀回合数(仅同血量决胜)
                int value = netDamageTaken * HP_WEIGHT
                        + optionalPotionHpCost() * HP_WEIGHT
                        - forcedUsed * FORCED_POTION_BONUS
                        + killTurn * KILL_TURN_PENALTY
                        + steps.size()
                        - LETHAL_BONUS;
                return playerDead ? value + DEATH_PENALTY : value;
            }
            int value = netDamageTaken * HP_WEIGHT
                    - totalDamageDealt * DAMAGE_WEIGHT
                    - killed * KILL_ONE_BONUS
                    + steps.size()
                    + optionalUsed * POTION_USE_PENALTY
                    - forcedUsed * FORCED_POTION_BONUS
                    - ongoingValueCount() * ONGOING_VALUE_BONUS
                    - statusCardsExhausted * 12;
            if (!playerDead) {
                // 非清场态的一代专项威胁惩罚：防塞牌污染（哨卫/史莱姆/六火/奴隶贩子）、防吸魂掉力敏、防给大块头/邪教徒/甜圈叠力量
                value += statusCardsAdded * STATUS_POLLUTION_PENALTY;
                value += playerStatLoss * STAT_LOSS_PENALTY;
                value += enemyStrGained * ENEMY_STR_PENALTY;
            }
            return playerDead ? value + DEATH_PENALTY : value;
        }

        /** 路线里打出过多少张"持续收益牌"（能力/力量翻倍/持续格挡等）。 */
        int ongoingValueCount() {
            int count = 0;
            for (TurnStep step : steps) {
                for (Action action : step.actions) {
                    if (!action.potion && action.cardEffect != null
                            && action.cardEffect.grantsOngoingValue()) {
                        count++;
                    }
                }
            }
            return count;
        }

        int potionUseCount() {
            int count = 0;
            for (TurnStep step : steps) {
                for (Action action : step.actions) {
                    if (action.potion) {
                        count++;
                    }
                }
            }
            return count;
        }

        int forcedPotionUseCount() {
            int count = 0;
            for (TurnStep step : steps) {
                for (Action action : step.actions) {
                    if (action.potion && action.forcedPotion) {
                        count++;
                    }
                }
            }
            return count;
        }

        /** 整条路线中所有非强制（可选）药水按三档表（9/14/18 HP）折算的等价血量成本。 */
        int optionalPotionHpCost() {
            int cost = 0;
            for (TurnStep step : steps) {
                for (Action action : step.actions) {
                    if (action.potion && !action.forcedPotion) {
                        cost += PotionEffects.valueHp(action.id);
                    }
                }
            }
            return cost;
        }
    }

    /** 候选路线摘要（用于面板“本回合为什么这么打”与 PLAN 日志）。 */
    static final class CandidateSummary {
        final String firstTurnKey;
        final List<Action> firstTurnActions;
        final String[] enemyLabels;
        final int score;
        final int scoreDelta;
        final int hpAfter;
        final int blockBeforeEnemy;
        final int enemyHpTotalAfter;
        final boolean lethal;
        final boolean deadInHorizon;

        CandidateSummary(String firstTurnKey, List<Action> firstTurnActions, String[] enemyLabels,
                         int score, int scoreDelta, int hpAfter, int blockBeforeEnemy,
                         int enemyHpTotalAfter, boolean lethal, boolean deadInHorizon) {
            this.firstTurnKey = firstTurnKey;
            this.firstTurnActions = firstTurnActions;
            this.enemyLabels = enemyLabels;
            this.score = score;
            this.scoreDelta = scoreDelta;
            this.hpAfter = hpAfter;
            this.blockBeforeEnemy = blockBeforeEnemy;
            this.enemyHpTotalAfter = enemyHpTotalAfter;
            this.lethal = lethal;
            this.deadInHorizon = deadInHorizon;
        }
    }

    static final class Result {
        Route best;
        int explored;
        int requestedTurns;
        int turnsCompleted;
        int beamWidth;
        String playerClass = "IRONCLAD";
        int enemyCount;
        boolean timedOut;
        int potionsConsidered;
        int potionsProtected;
        int potionsForced;
        final List<String> unknownPotions = new ArrayList<String>();
        int unknownCards;
        /** 未建模牌的名称/ID 列表（去重，供告警点名与 DECK_AUDIT 使用）。 */
        final List<String> unknownCardNames = new ArrayList<String>();
        /** 搜索诊断计数：展开节点数 / 终态叶子数（SEARCH_DIAG 用）。 */
        int visitedNodes;
        int leafCount;
        /** 本回合前 3 条不同首步打法的候选路线摘要（面板“为什么这么打”与 PLAN 日志用）。 */
        final List<CandidateSummary> topCandidates = new ArrayList<CandidateSummary>();
        /** 根状态（出牌前）每个敌人的模型单段预期伤害，与游戏展示值同一时点严格对齐；非攻击为 -1。 */
        int[] rootPreActionPerHit;
        int[] rootModelEnemyStr;
        int[] rootModelEnemyWeak;
        int rootModelPlayerVuln;
        int rootModelPlayerWeak;
        int rootModelPlayerFrail;
        int rootModelStance;
        /** 数值精确但机制未完全模拟的牌数（如 Demon Form）：可显示，但按估计值扣可信度。 */
        int approximateCards;
        /** W5：本次求解期间模型消费的 aiRng 次数（与实机 Random.counter 的增量对账）。 */
        int modelRngDraws;
        /** 近似牌的名字（面板告警用）。 */
        final List<String> approximateCardNames = new ArrayList<String>();
        int totalCombatCards;
        int modeledCombatCards;
        int modeledRelics;
        final List<String> unknownRelics = new ArrayList<String>();
        final List<String> unknownPowers = new ArrayList<String>();
        /** C2（缺陷 J）：游戏设计本身随机的已识别项（详情单列“游戏随机(不扣分)”，绝不拉低可信度）。 */
        final List<String> identifiedRandom = new ArrayList<String>();
        /** U3：存在未建模结构性敌方机制时显式拒解原因（非空时 best==null，宁可不出解也不给假解）。 */
        String unsupportedPowerId;
        String unsupportedReason;

        boolean isUnsupported() {
            return unsupportedReason != null && !unsupportedReason.isEmpty();
        }

        /** 诊断用：本次搜索的根状态与上下文（只读引用，供 explain() 复算明细）。 */
        private State rootState;
        private Context ctx;

        /** ROUTE 行的扣分明细：让"为什么不是 100%"一眼可见。 */
    String confidencePenaltyText() {
        StringBuilder sb = new StringBuilder();
        if (totalCombatCards > 0) {
            int deckPct = (modeledCombatCards * 100) / totalCombatCards;
            int d = Math.max(0, (100 - deckPct) / 2);
            if (d > 0) {
                sb.append("deck:-").append(d);
            }
        }
        if (unknownCards > 0) {
            sb.append(sb.length() > 0 ? "," : "").append("cards:-").append(Math.min(30, unknownCards * 10));
        }
        if (approximateCards > 0) {
            sb.append(sb.length() > 0 ? "," : "").append("approx:-").append(Math.min(20, approximateCards * 2));
        }
        if (!unknownPowers.isEmpty()) {
            sb.append(sb.length() > 0 ? "," : "").append("powers:-").append(Math.min(35, unknownPowers.size() * 15));
        }
        if (!unknownRelics.isEmpty()) {
            sb.append(sb.length() > 0 ? "," : "").append("relics:-").append(Math.min(25, unknownRelics.size() * 10));
        }
        int penPots = 0;
        for (String up : unknownPotions) {
            if (!identifiedRandom.contains(up)) {
                penPots++;
            }
        }
        if (penPots > 0) {
            sb.append(sb.length() > 0 ? "," : "").append("potions:-").append(Math.min(15, penPots * 5));
        }
        if (hasEstimate()) {
            sb.append(sb.length() > 0 ? "," : "").append("estimate:-10");
        }
        if (timedOut) {
            sb.append(sb.length() > 0 ? "," : "").append("timeout:-10");
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    int confidencePercent() {
            int score = 100;
            if (totalCombatCards > 0) {
                int deckPct = (modeledCombatCards * 100) / totalCombatCards;
                score -= Math.max(0, (100 - deckPct) / 2);
            }
            score -= Math.min(30, unknownCards * 10);
            score -= Math.min(20, approximateCards * 2);
            score -= Math.min(35, unknownPowers.size() * 15);
            score -= Math.min(25, unknownRelics.size() * 10);
            int penalizingPotions = 0;
            for (String up : unknownPotions) {
                if (!identifiedRandom.contains(up)) {
                    penalizingPotions++;
                }
            }
            score -= Math.min(15, penalizingPotions * 5);
            if (hasEstimate()) {
                score -= 10;
            }
            if (timedOut) {
                score -= 10;
            }
            return Math.max(10, Math.min(100, score));
        }

        boolean hasEstimate() {
            if (best == null) {
                return false;
            }
            for (TurnStep step : best.steps) {
                if (step.estimated) {
                    return true;
                }
            }
            return false;
        }

        boolean hasUnmodeledElements() {
            return unknownCards > 0
                    || !unknownPowers.isEmpty()
                    || !unknownRelics.isEmpty()
                    || !unknownPotions.isEmpty();
        }
    }

    private static final class Context {
        final int playerMaxHp;
        final int energyPerTurn;
        final int ascensionLevel;
        final RelicEffects.ActiveRelics relics;
        final long deadlineNanos;
        boolean timedOut;
        int tickCounter;
        /** 诊断模式：非 null 时把每回合敌人攻击的结算明细写进来（只有 explain() 会打开）。 */
        StringBuilder diag;
        /** 根状态所在回合：第 1 回合的模型值要和游戏展示值核对。 */
        int diagRootTurn = -1;
        /** 诊断：第 1 回合每个敌人的模型单段伤害（-1 = 该敌人本回合没结算攻击）。 */
        int[] diagFirstPerHit;
        /** 整副牌里名字含 "Strike" 的牌数（Perfected Strike 用）。 */
        int strikeCount;
        /** 每个敌人的最大生命值（Corpse Explosion 尸爆结算用）。 */
        int[] enemyMaxHp;
        /** Mode Shift：本回合每个敌人累计受到的伤害、是否已切防御形态、以及敌人 id。 */
        int[] msAccum;
        boolean[] msShifted;
        String[] msEnemyIds;
        /** W5：本次求解期间模型消费的 aiRng 次数（用于与实机 counter 对账）。 */
        int rngDraws;
        /** C4（P8）：三个稀有度池 + 无色池（用于 cardRandomRng 确定性重放）。 */
        CardGenReplay.PoolCard[] commonPool = new CardGenReplay.PoolCard[0];
        CardGenReplay.PoolCard[] uncommonPool = new CardGenReplay.PoolCard[0];
        CardGenReplay.PoolCard[] rarePool = new CardGenReplay.PoolCard[0];
        CardGenReplay.PoolCard[] colorlessPool = new CardGenReplay.PoolCard[0];
        boolean hasCardPools;
        boolean hasCardRng;
        boolean hasMiscRng;

        Context(int playerMaxHp, int energyPerTurn, int ascensionLevel,
                RelicEffects.ActiveRelics relics, long maxMillis) {
            this.playerMaxHp = Math.max(1, playerMaxHp);
            this.energyPerTurn = Math.max(1, energyPerTurn);
            this.ascensionLevel = Math.max(0, ascensionLevel);
            this.relics = relics;
            this.deadlineNanos = maxMillis > 0L ? (System.nanoTime() + maxMillis * 1000000L) : 0L;
        }

        boolean isTimedOut() {
            if (timedOut) {
                return true;
            }
            if (deadlineNanos == 0L) {
                return false;
            }
            if ((++tickCounter & 31) == 0 && System.nanoTime() >= deadlineNanos) {
                timedOut = true;
                return true;
            }
            return false;
        }

        boolean checkDeadlineNow() {
            if (timedOut) {
                return true;
            }
            if (deadlineNanos != 0L && System.nanoTime() >= deadlineNanos) {
                timedOut = true;
                return true;
            }
            return false;
        }
    }

    static final class State {
        int hp;
        int energy;
        int block;
        int nextTurnBonusBlock;
        int combatTurn;
        boolean redSkullActive;
        // 计数型遗物：本场攻击/技能次数与各遗物计数
        int atkCount;
        int skillCount;
        int penNibCount;
        int nunchakuCount;
        int fanCount;
        int kunaiCount;
        int shurikenCount;
        int letterOpenerCount;
        int happyFlowerCount;
        boolean attackedThisTurn;
        /** Rampage 已累积的额外伤害。 */
        int rampageBonus;
        /** Double Tap：本回合剩余双发攻击次数（回合末清零）。 */
        int doubleTapCharges;
        boolean necronomiconUsed;
        int incenseCount;
        int shuffleCount;
        int sundialCount;
        int inkBottleCount;
        boolean centennialUsed;
        /** 故障机器人充能球队列、插入器计数、爪击成长与冰/电生成计数。 */
        ClassMechanics.OrbBelt orbs = new ClassMechanics.OrbBelt(0);
        int inserterCount;
        int clawBonus;
        int frostChanneled;
        int lightningChanneled;
        /** 观者姿态（0=无/1=平静/2=愤怒/3=神格）、累计真言、天人形态递增加费。 */
        int stance;
        int mantraTotal;
        int devaEnergy;
        /** 消耗堆（Exhume 取回用）。 */
        List<HandEntry> exhaustPile = new ArrayList<HandEntry>();
        /** 本场已打出的牌（Headbutt 取回用）。 */
        List<HandEntry> playedSoFar = new ArrayList<HandEntry>();
        Map<String, Integer> playerPowers = new HashMap<String, Integer>();
        List<HandEntry> hand = new ArrayList<HandEntry>();
        List<HandEntry> draw = new ArrayList<HandEntry>();
        /** P0：独立弃牌堆，抽牌堆抽空时按 shuffleRng（若有）洗回 draw。 */
        List<HandEntry> discard = new ArrayList<HandEntry>();
        int drawIndex;
        /** P4/C4/C5：将全局 aiRng / shuffleRng / cardRng / miscRng 纳入搜索节点与去重签名。 */
        AiRngState aiRng = AiRngState.NONE;
        AiRngState shuffleRng = AiRngState.NONE;
        AiRngState cardRng = AiRngState.NONE;
        AiRngState miscRng = AiRngState.NONE;
        String[] enemyLastMove;
        String[] enemyPrevMove;
        String[] enemyGraphNode;
        int[] enemyBaseAttack0;
        int[] enemyHp;
        /** U6：每个敌人的最大血量与稳定唯一 ID（支持史莱姆动态分裂增员与链式分裂）。 */
        int[] enemyMaxHp;
        int[] enemyUid;
        int nextEnemyUid = 1;
        int[] enemyBlock;
        int[] enemyIntentBase;
        int[] enemyIntentHits;
        /** 敌人循环相位（用于乐加维林休眠/苏醒/吸魂周期等确定性模式）。 */
        int[] enemyCycle;
        Map<String, Integer>[] enemyPowers;
        String[] enemyIds;
        String[] enemyLabels;
        List<PotionEntry> potions = new ArrayList<PotionEntry>();
        boolean isDefensiveBaseline;
        boolean intentCertain = true;
        String intentSource = "real";
        /** 回合内真抽牌展开暂存（仅 dfsTurn 内部消费，不进 signatureOf）：动作序列执行后的实时手牌、剩余能量与剩余抽牌数。 */
        List<HandEntry> midTurnHand;
        int midTurnEnergyAfterActions;
        int midTurnDrawRemaining;
        Route route = new Route();
    }
    private static final int HAND_SIZE = 5;

    private static final int HP_WEIGHT = 100;
    private static final int DAMAGE_WEIGHT = 25;
    private static final int KILL_ONE_BONUS = 2000;
    private static final int LETHAL_BONUS = 300000;
    /** 清场回合数仅作为同净战损时的次级决胜项（25 < HP_WEIGHT=100，绝不为了早 1 回合杀而多掉 1 滴血）。 */
    private static final int KILL_TURN_PENALTY = 25;
    private static final int POTION_USE_PENALTY = 200;
    /** 持续收益牌的当回合估值（约等于 10 点伤害）：否则求解器永远不打能力牌。 */
    private static final int ONGOING_VALUE_BONUS = 260;
    private static final int FORCED_POTION_BONUS = 4000;
    private static final int STATUS_POLLUTION_PENALTY = 120;
    private static final int STAT_LOSS_PENALTY = 180;
    private static final int ENEMY_STR_PENALTY = 30;
    private static final int DEATH_PENALTY = 5000000;

    /** 单状态局部 DFS 展开与去重后终态配额（绝不与整个 Beam 共用，杜绝饿死后排手牌或 beam[1..N]）。 */
    private static final int MAX_DFS_PER_STATE_ROOT = 2400;
    private static final int MAX_UNIQUE_PER_STATE_ROOT = 400;
    private static final int MAX_DFS_PER_STATE = 600;
    private static final int MAX_UNIQUE_PER_STATE = 120;
    private static final int MAX_ACTIONS_PER_TURN = 14;

    static Result solve(Snapshot snapshot, DeckOrder deck, int turns, int beamWidth) {
        return solve(snapshot, deck, turns, beamWidth, 0L, null);
    }

    static Result solve(Snapshot snapshot, DeckOrder deck, int turns, int beamWidth, long maxMillis) {
        return solve(snapshot, deck, turns, beamWidth, maxMillis, null);
    }

    static Result solve(Snapshot snapshot, DeckOrder deck, int turns, int beamWidth,
                        long maxMillis, Map<Integer, PotionDirective> potionDirectives) {
        Result result = new Result();
        result.requestedTurns = Math.max(1, turns);
        result.beamWidth = Math.max(1, beamWidth);
        if (snapshot == null || deck == null || snapshot.enemies.isEmpty()) {
            return result;
        }
        result.playerClass = snapshot.playerClass != null ? snapshot.playerClass : "IRONCLAD";

        CardGenReplay.PoolCard[] commonPool = CardGenReplay.toPoolCards(
                snapshot.commonPoolIds, snapshot.commonPoolTypes, snapshot.commonPoolHealing);
        CardGenReplay.PoolCard[] uncommonPool = CardGenReplay.toPoolCards(
                snapshot.uncommonPoolIds, snapshot.uncommonPoolTypes, snapshot.uncommonPoolHealing);
        CardGenReplay.PoolCard[] rarePool = CardGenReplay.toPoolCards(
                snapshot.rarePoolIds, snapshot.rarePoolTypes, snapshot.rarePoolHealing);
        CardGenReplay.PoolCard[] colorlessPool = CardGenReplay.toPoolCards(
                snapshot.colorlessPoolIds, snapshot.colorlessPoolTypes, snapshot.colorlessPoolHealing);
        boolean hasCardPools = commonPool.length + uncommonPool.length + rarePool.length > 0;
        boolean hasCardRngAndPools = snapshot.hasCardRng && hasCardPools;

        int[] modeledRelicsHolder = new int[1];
        RelicEffects.ActiveRelics relics = RelicEffects.ActiveRelics.from(
                snapshot.relics, result.unknownRelics, result.identifiedRandom,
                modeledRelicsHolder, hasCardRngAndPools);
        result.modeledRelics = modeledRelicsHolder[0];

        int maxHp = snapshot.playerMaxHp > 0 ? snapshot.playerMaxHp : Math.max(1, snapshot.playerHp);
        int energyPerTurn = snapshot.energyPerTurn > 0 ? snapshot.energyPerTurn : 3;
        Context ctx = new Context(maxHp, energyPerTurn, snapshot.ascensionLevel, relics, maxMillis);
        ctx.commonPool = commonPool;
        ctx.uncommonPool = uncommonPool;
        ctx.rarePool = rarePool;
        ctx.colorlessPool = colorlessPool;
        ctx.hasCardPools = hasCardPools;
        ctx.hasCardRng = snapshot.hasCardRng;
        ctx.hasMiscRng = snapshot.hasMiscRng;

        State root = new State();
        root.hp = snapshot.playerHp;
        root.energy = snapshot.energy;
        root.block = snapshot.playerBlock;
        root.combatTurn = Math.max(1, snapshot.combatTurn);
        // Lantern 首回合 +1 能量已包含在实机 EnergyPanel 快照里，不在此重复叠加
        root.redSkullActive = relics.redSkull && root.hp <= maxHp / 2;
        root.rampageBonus = 0;
        root.incenseCount = relics.incenseBurnerCounter;
        root.sundialCount = relics.sundialCounter;
        root.inkBottleCount = relics.inkBottleCounter;
        root.centennialUsed = false;
        root.necronomiconUsed = false;
        root.doubleTapCharges = 0;
        root.penNibCount = relics.penNibCounter;
        root.nunchakuCount = relics.nunchakuCounter;
        root.fanCount = relics.fanCounter;
        root.kunaiCount = relics.kunaiCounter;
        root.shurikenCount = relics.shurikenCounter;
        root.letterOpenerCount = relics.letterOpenerCounter;
        root.happyFlowerCount = relics.happyFlowerCounter;
        root.orbs = ClassMechanics.OrbBelt.fromSnapshot(snapshot.maxOrbs, snapshot.orbs);
        root.stance = ClassMechanics.parseStance(snapshot.stance);
        root.inserterCount = relics.inserterCounter;
        root.clawBonus = 0;
        root.frostChanneled = 0;
        root.lightningChanneled = 0;
        root.mantraTotal = 0;
        root.aiRng = snapshot.hasAiRng
                ? new AiRngState(snapshot.aiRngS0, snapshot.aiRngS1, true) : AiRngState.NONE;
        root.shuffleRng = snapshot.hasShuffleRng
                ? new AiRngState(snapshot.shuffleRngS0, snapshot.shuffleRngS1, true) : AiRngState.NONE;
        root.cardRng = snapshot.hasCardRng
                ? new AiRngState(snapshot.cardRngS0, snapshot.cardRngS1, true) : AiRngState.NONE;
        root.miscRng = snapshot.hasMiscRng
                ? new AiRngState(snapshot.miscRngS0, snapshot.miscRngS1, true) : AiRngState.NONE;

        Set<String> unknownPowerSet = new HashSet<String>();
        Map<String, Integer> pPowers = snapshot.effectivePlayerPowers();
        for (Map.Entry<String, Integer> entry : pPowers.entrySet()) {
            String id = PowerIds.normalize(entry.getKey());
            int amt = entry.getValue();
            if (amt == 0) {
                continue;
            }
            root.playerPowers.put(id, amt);
            if (!PowerIds.isModeled(id) && !PowerIds.isCosmetic(id)) {
                unknownPowerSet.add(id);
            }
        }

        root.devaEnergy = power(root.playerPowers, PowerIds.DEVA_FORM);

        for (Snapshot.HandCard card : snapshot.hand) {
            result.totalCombatCards++;
            CardEffects.Effect effect = resolveEffect(card.id, card.upgradeLevel);
            boolean medKitPlayable = relics.medicalKit && effect == null && isKnownUnplayableCard(card.id);
            if (medKitPlayable) {
                effect = CardEffects.MEDICAL_KIT_PLAYABLE;
            }
            int rawCost = card.effectiveCost();
            int cost;
            if (medKitPlayable) {
                cost = 0;
            } else if (rawCost == -2) {
                cost = -2;
            } else if (rawCost == -1 || (effect != null && effect.xCost)) {
                cost = -1;
            } else if (rawCost >= 0) {
                cost = rawCost;
            } else {
                cost = Math.max(0, Snapshot.observedCost(card.id, CardEffects.costOf(card.id, card.upgradeLevel)));
            }
            int liveDmg = card.baseDamage >= 0 ? card.baseDamage : -1;
            int liveBlk = card.baseBlock > 0 ? card.baseBlock : -1;
            root.hand.add(new HandEntry(card.id, cost, card.upgradeLevel, card.exhaust || medKitPlayable, effect, liveDmg, liveBlk));
            if (effect != null || isKnownUnplayableCard(card.id)) {
                result.modeledCombatCards++;
            } else {
                result.unknownCards++;
                String cname = (card.name != null && !card.name.isEmpty()) ? card.name : card.id;
                if (cname != null && !result.unknownCardNames.contains(cname)) {
                    result.unknownCardNames.add(cname);
                }
            }
        }

        // P0：优先使用 DeckOrder.inDrawOrder，若其为空而快照抓到了 drawPileOrder 则直接用快照真实抽牌序
        boolean useSnapDraw = deck.inDrawOrder.isEmpty()
                && snapshot.drawPileOrder != null && snapshot.drawPileOrder.length > 0;
        if (useSnapDraw) {
            for (int i = 0; i < snapshot.drawPileOrder.length; i++) {
                String cardId = snapshot.drawPileOrder[i];
                int upg = (snapshot.drawPileUpgrades != null && i < snapshot.drawPileUpgrades.length)
                        ? snapshot.drawPileUpgrades[i] : 0;
                CardEffects.Effect eff = resolveEffect(cardId, upg);
                int cost = eff != null && eff.xCost ? -1
                        : Math.max(0, Snapshot.observedCost(cardId, CardEffects.costOf(cardId, upg)));
                HandEntry entry = new HandEntry(cardId, cost, upg, eff != null && eff.exhaust, eff);
                root.draw.add(entry);
                result.totalCombatCards++;
                if (entry.effect != null || isKnownUnplayableCard(cardId)) {
                    result.modeledCombatCards++;
                } else if (cardId != null && !result.unknownCardNames.contains(cardId)) {
                    result.unknownCardNames.add(cardId);
                }
            }
        } else {
            for (int i = 0; i < deck.inDrawOrder.size(); i++) {
                String cardId = deck.inDrawOrder.get(i);
                HandEntry entry = drawEntry(cardId, deck.inDrawUpgrade, i);
                root.draw.add(entry);
                result.totalCombatCards++;
                if (entry.effect != null || isKnownUnplayableCard(cardId)) {
                    result.modeledCombatCards++;
                } else if (cardId != null && !result.unknownCardNames.contains(cardId)) {
                    result.unknownCardNames.add(cardId);
                }
            }
        }
        boolean useSnapDiscard = deck.discard.isEmpty()
                && snapshot.discardPileOrder != null && snapshot.discardPileOrder.length > 0;
        if (useSnapDiscard) {
            for (int i = 0; i < snapshot.discardPileOrder.length; i++) {
                String cardId = snapshot.discardPileOrder[i];
                int upg = (snapshot.discardPileUpgrades != null && i < snapshot.discardPileUpgrades.length)
                        ? snapshot.discardPileUpgrades[i] : 0;
                CardEffects.Effect eff = resolveEffect(cardId, upg);
                int cost = eff != null && eff.xCost ? -1
                        : Math.max(0, Snapshot.observedCost(cardId, CardEffects.costOf(cardId, upg)));
                HandEntry entry = new HandEntry(cardId, cost, upg, eff != null && eff.exhaust, eff);
                root.discard.add(entry);
                result.totalCombatCards++;
                if (entry.effect != null || isKnownUnplayableCard(cardId)) {
                    result.modeledCombatCards++;
                } else if (cardId != null && !result.unknownCardNames.contains(cardId)) {
                    result.unknownCardNames.add(cardId);
                }
            }
        } else {
            for (int i = 0; i < deck.discard.size(); i++) {
                String cardId = deck.discard.get(i);
                HandEntry entry = drawEntry(cardId, deck.discardUpgrade, i);
                root.discard.add(entry);
                result.totalCombatCards++;
                if (entry.effect != null || isKnownUnplayableCard(cardId)) {
                    result.modeledCombatCards++;
                } else if (cardId != null && !result.unknownCardNames.contains(cardId)) {
                    result.unknownCardNames.add(cardId);
                }
            }
        }
        if (snapshot.exhaustPileOrder != null) {
            for (int i = 0; i < snapshot.exhaustPileOrder.length; i++) {
                String cardId = snapshot.exhaustPileOrder[i];
                int upg = (snapshot.exhaustPileUpgrades != null && i < snapshot.exhaustPileUpgrades.length)
                        ? snapshot.exhaustPileUpgrades[i] : 0;
                CardEffects.Effect eff = resolveEffect(cardId, upg);
                int cost = eff != null && eff.xCost ? -1
                        : Math.max(0, Snapshot.observedCost(cardId, CardEffects.costOf(cardId, upg)));
                root.exhaustPile.add(new HandEntry(cardId, cost, upg, true, eff));
            }
        }

        int count = snapshot.enemies.size();
        ctx.enemyMaxHp = new int[count];
        root.enemyHp = new int[count];
        root.enemyBlock = new int[count];
        root.enemyIntentBase = new int[count];
        root.enemyIntentHits = new int[count];
        root.enemyCycle = new int[count];
        root.enemyPowers = newPowerArray(count);
        root.enemyIds = new String[count];
        root.enemyLabels = new String[count];
        root.enemyLastMove = new String[count];
        root.enemyPrevMove = new String[count];
        root.enemyGraphNode = new String[count];
        root.enemyBaseAttack0 = new int[count];
        root.enemyMaxHp = new int[count];
        ctx.msAccum = new int[count];
        ctx.msShifted = new boolean[count];
        ctx.msEnemyIds = new String[count];
        root.enemyUid = new int[count];
        root.nextEnemyUid = count + 1;
        for (int i = 0; i < count; i++) {
            Snapshot.Enemy enemy = snapshot.enemies.get(i);
            root.enemyHp[i] = enemy.hp;
            int maxI = Math.max(enemy.hp, enemy.maxHp);
            ctx.enemyMaxHp[i] = maxI;
            if (ctx.msEnemyIds != null && i < ctx.msEnemyIds.length) {
                ctx.msEnemyIds[i] = enemy.id;
                ctx.msShifted[i] = "TheGuardian".equals(enemy.id)
                        && power(root.enemyPowers[i], PowerIds.SHARP_HIDE) > 0;
            }
            root.enemyMaxHp[i] = maxI;
            root.enemyUid[i] = i + 1;
            root.enemyBlock[i] = enemy.block;
            if (enemy.intentBaseDamage > 0 && enemy.intentHits > 0) {
                root.enemyIntentBase[i] = enemy.intentBaseDamage;
                root.enemyIntentHits[i] = enemy.intentHits;
            } else if (enemy.intentDamage > 0) {
                root.enemyIntentBase[i] = enemy.intentDamage;
                root.enemyIntentHits[i] = 1;
            } else {
                root.enemyIntentBase[i] = 0;
                root.enemyIntentHits[i] = 0;
            }
            root.enemyIds[i] = enemy.id;
            root.enemyLabels[i] = enemy.name != null ? enemy.name : String.valueOf(enemy.id);

            Map<String, Integer> ePowers = enemy.effectivePowers();
            for (Map.Entry<String, Integer> entry : ePowers.entrySet()) {
                String id = PowerIds.normalize(entry.getKey());
                int amt = entry.getValue();
                if (amt == 0 && !PowerIds.isZeroMeaningful(id)) {
                    continue;
                }
                root.enemyPowers[i].put(id, amt);
                boolean modeledSplitHere = PowerIds.SPLIT.equals(id) && PowerIds.isModeledSplitEnemy(enemy.id);
                if (!modeledSplitHere && !PowerIds.isModeled(id) && !PowerIds.isCosmetic(id)) {
                    unknownPowerSet.add(id);
                }
                if (enemy.hp > 0 && result.unsupportedPowerId == null
                        && PowerIds.isUnsupportedStructuralEnemyPower(id, enemy.id)) {
                    result.unsupportedPowerId = id;
                    result.unsupportedReason = "本场未支持：敌人机制 " + id + " 未建模（不提供路线，避免误报）";
                }
            }
            root.enemyCycle[i] = EnemyIntentModel.initialCycle(
                    enemy.id, enemy.intent, root.enemyIntentBase[i], root.enemyIntentHits[i],
                    root.combatTurn, root.enemyPowers[i]);
            root.enemyBaseAttack0[i] = enemy.baseAttack0;
            root.enemyGraphNode[i] = "ROOT";
            MonsterAiGraph.Graph g = MonsterAiGraph.of(enemy.id);
            if (g != null) {
                byte lmByte = enemy.lastMoveByte >= 0 ? enemy.lastMoveByte : enemy.nextMoveByte;
                String lm = g.resolveMoveName(lmByte, enemy.intent, root.enemyIntentBase[i]);
                root.enemyLastMove[i] = lm;
                root.enemyPrevMove[i] = g.moveNameForByte(enemy.prevMoveByte);
                boolean firstUnrolled = MonsterIntentSim.isTrulyFirstMove(
                        lm, root.enemyPrevMove[i], root.combatTurn, root.enemyIntentBase[i], root.enemyIntentHits[i]);
                root.enemyGraphNode[i] = firstUnrolled
                        ? "ROOT"
                        : MonsterIntentSim.initialNodeFor(enemy.id, lm, enemy.intent, root.combatTurn, lmByte, root.enemyIntentBase[i]);
            }
        }
        // 同步记录本场观测到的敌人单段最大伤害（供未知意图动态兜底，禁止固定常数）
        result.rootPreActionPerHit = new int[count];
        result.rootModelEnemyStr = new int[count];
        result.rootModelEnemyWeak = new int[count];
        result.rootModelPlayerVuln = power(root.playerPowers, PowerIds.VULNERABLE);
        result.rootModelPlayerWeak = power(root.playerPowers, PowerIds.WEAK);
        result.rootModelPlayerFrail = power(root.playerPowers, PowerIds.FRAIL);
        result.rootModelStance = root.stance;
        for (int i = 0; i < count; i++) {
            if (root.enemyIntentBase[i] > 0 && root.enemyIntentHits[i] > 0) {
                result.rootPreActionPerHit[i] = computeEnemyPerHitDamage(
                        root.enemyIntentBase[i], root.enemyPowers[i], root.playerPowers, root.stance, ctx.relics);
            } else {
                result.rootPreActionPerHit[i] = -1;
            }
            result.rootModelEnemyStr[i] = power(root.enemyPowers[i], PowerIds.STRENGTH);
            result.rootModelEnemyWeak[i] = power(root.enemyPowers[i], PowerIds.WEAK);
        }
        result.unknownPowers.addAll(unknownPowerSet);
        Collections.sort(result.unknownPowers);

        // U3（P0）：存在未建模结构性敌方机制时显式停止，不产出路线（与二代 PredictionUnsupportedException 同语义）
        if (result.isUnsupported()) {
            result.enemyCount = count;
            result.best = null;
            return result;
        }

        root.enemyLabels = distinctLabels(root.enemyLabels);
        result.enemyCount = count;
        root.route.enemyCount = count;
        root.route.minEnemiesAlive = count;

        for (int slot = 0; slot < snapshot.potions.size(); slot++) {
            Snapshot.Potion potion = snapshot.potions.get(slot);
            if (!potion.usable) {
                continue;
            }
            PotionDirective directive = potionDirectives != null && potionDirectives.containsKey(slot)
                    ? potionDirectives.get(slot)
                    : PotionDirective.SMART;
            if (directive == PotionDirective.PROTECTED) {
                result.potionsProtected++;
                continue;
            }
            PotionEffects.Effect pEff = PotionEffects.of(potion.id);
            boolean canModelPotion = pEff != null && (!pEff.requiresCardRng()
                    || (pEff.playTopCards > 0 && snapshot.hasCardRng)
                    || (pEff.discoveryType != null && (hasCardRngAndPools
                            || ("COLORLESS".equals(pEff.discoveryType) && snapshot.hasCardRng && colorlessPool.length > 0))));
            if (canModelPotion) {
                root.potions.add(new PotionEntry(slot, potion.id, directive));
                result.potionsConsidered++;
                if (directive == PotionDirective.FORCED) {
                    result.potionsForced++;
                }
            } else if (PotionEffects.isIdentifiedRandom(potion.id)) {
                String pName = potion.name != null ? potion.name : potion.id;
                if (!result.identifiedRandom.contains(pName)) {
                    result.identifiedRandom.add(pName);
                }
                result.unknownPotions.add(pName);
            } else {
                result.unknownPotions.add(potion.name != null ? potion.name : potion.id);
            }
        }

        for (HandEntry entry : root.hand) {
            if (entry.effect != null && entry.effect.approximate
                    && !("Sword Boomerang".equals(entry.id) && snapshot.hasMiscRng)) {
                result.approximateCards++;
                if (!result.approximateCardNames.contains(entry.id)) {
                    result.approximateCardNames.add(entry.id);
                }
            }
        }
        for (HandEntry entry : root.draw) {
            if (entry.effect != null && entry.effect.approximate
                    && !("Sword Boomerang".equals(entry.id) && snapshot.hasMiscRng)) {
                result.approximateCards++;
                if (!result.approximateCardNames.contains(entry.id)) {
                    result.approximateCardNames.add(entry.id);
                }
            }
        }
        for (HandEntry entry : root.discard) {
            if (entry.effect != null && entry.effect.approximate
                    && !("Sword Boomerang".equals(entry.id) && snapshot.hasMiscRng)) {
                result.approximateCards++;
                if (!result.approximateCardNames.contains(entry.id)) {
                    result.approximateCardNames.add(entry.id);
                }
            }
        }

        int strikes = 0;
        for (HandEntry entry : root.hand) {
            if (entry.id != null && entry.id.contains("Strike")) {
                strikes++;
            }
        }
        for (HandEntry entry : root.draw) {
            if (entry.id != null && entry.id.contains("Strike")) {
                strikes++;
            }
        }
        for (HandEntry entry : root.discard) {
            if (entry.id != null && entry.id.contains("Strike")) {
                strikes++;
            }
        }
        ctx.strikeCount = strikes;

        result.rootState = root;
        result.ctx = ctx;

        List<State> beam = new ArrayList<State>();
        beam.add(root);
        State bestLethal = null;
        List<State> completedLethals = new ArrayList<State>();
        int firstLethalTurn = 0;
        List<State> turn1Candidates = null;
        boolean rootCanCombatHeal = hasPotentialCombatHeal(root);

        for (int turn = 1; turn <= result.requestedTurns && !beam.isEmpty(); turn++) {
            if (turn > 1 && ctx.checkDeadlineNow()) {
                break;
            }
            // 对齐 STS2 / sts1-engine-solver：找到首个清场路线后继续多看最多 3 回合寻找更低战损线；
            // 仅在 0 掉血、0 可选药水且无可继续回血收益时提前收口。
            if (bestLethal != null) {
                int bestOptPotHp = bestLethal.route.optionalPotionHpCost();
                boolean cannotImproveHp = bestLethal.route.totalDamageTaken == 0
                        && bestOptPotHp == 0
                        && (!rootCanCombatHeal || bestLethal.hp >= ctx.playerMaxHp);
                if (cannotImproveHp || turn > firstLethalTurn + 3) {
                    break;
                }
            }
            List<State> next = new ArrayList<State>();
            boolean anyAlive = false;
            for (State state : beam) {
                if (state.hp <= 0) {
                    continue;
                }
                if (allDead(state.enemyHp)) {
                    continue;
                }
                // 剪枝：已有存活清场线时，仅当当前分支无活跃/潜在战斗回血且净掉血与可选药水成本均不优于已知最优清场才跳过
                if (bestLethal != null && !hasPotentialCombatHeal(state)) {
                    int stateNet = state.route.totalDamageTaken - state.route.combatHeal;
                    int bestNet = bestLethal.route.totalDamageTaken - bestLethal.route.combatHeal;
                    if (stateNet >= bestNet
                            && state.route.optionalPotionHpCost() >= bestLethal.route.optionalPotionHpCost()) {
                        continue;
                    }
                }
                if (turn > 1 && ctx.checkDeadlineNow()) {
                    break;
                }
                anyAlive = true;
                expandTurn(state, turn, ctx, result, next);
            }
            if (next.isEmpty()) {
                break;
            }

            Collections.sort(next, new Comparator<State>() {
                @Override
                public int compare(State left, State right) {
                    return Integer.compare(left.route.score(), right.route.score());
                }
            });
            if (turn == 1) {
                turn1Candidates = new ArrayList<State>(next);
            }

            // 将已清场的存活终态单独收口到 bestLethal / completedLethals，不占据后续回合的 Beam 名额，
            // 让 100% 的 Beam 容量服务于尚未清场但可能更低战损的活跃分支。
            List<State> activeNext = new ArrayList<State>(next.size());
            for (State state : next) {
                if (state.hp > 0 && state.route.enemyDead) {
                    if (bestLethal == null || state.route.score() < bestLethal.route.score()) {
                        bestLethal = state;
                    }
                    if (firstLethalTurn == 0) {
                        firstLethalTurn = turn;
                    }
                    if (completedLethals.size() < 24) {
                        completedLethals.add(state);
                    }
                } else {
                    activeNext.add(state);
                }
            }

            beam = new ArrayList<State>();
            Set<String> seen = new HashSet<String>();
            if (!activeNext.isEmpty()) {
                // 缺陷 G#4：无论 beam 多小，强制保留一条存活的“全防御基线”状态（若存在且未进前排）
                State bestSurvivingDefense = null;
                for (State state : activeNext) {
                    if (state.isDefensiveBaseline && state.hp > 0) {
                        bestSurvivingDefense = state;
                        break;
                    }
                }
                // 三车道 Pareto 多样性 Beam（对齐 STS2 balanced / offense / utility 分道思想）：
                // 车道 1（50%）：综合评分最优（保血 & 低战损优先）
                // 车道 2（25%）：减员/集火推进（存活敌人数最少 → 剩余敌方血量最低，保护收割残血哨卫/匕首线）
                // 车道 3（25%）：低污染 & 成长控场（状态污染最少 + 持续收益/力量最高，保护能力启动线）
                int scoreQuota = result.beamWidth >= 6
                        ? Math.max(2, result.beamWidth / 2)
                        : (result.beamWidth >= 4 ? Math.max(2, (result.beamWidth * 2) / 3) : result.beamWidth);
                int aggroQuota = result.beamWidth >= 6
                        ? Math.max(1, (result.beamWidth - scoreQuota + 1) / 2)
                        : Math.max(0, result.beamWidth - scoreQuota);
                for (State state : activeNext) {
                    if (beam.size() >= scoreQuota) {
                        break;
                    }
                    if (!seen.add(signatureOf(state))) {
                        continue;
                    }
                    beam.add(state);
                }
                if (beam.size() < scoreQuota + aggroQuota) {
                    List<State> aggroPool = new ArrayList<State>(activeNext);
                    Collections.sort(aggroPool, new Comparator<State>() {
                        @Override
                        public int compare(State left, State right) {
                            boolean lDead = left.hp <= 0;
                            boolean rDead = right.hp <= 0;
                            if (lDead != rDead) {
                                return lDead ? 1 : -1;
                            }
                            int aliveCmp = Integer.compare(countAlive(left.enemyHp), countAlive(right.enemyHp));
                            if (aliveCmp != 0) {
                                return aliveCmp;
                            }
                            int hpCmp = Integer.compare(totalEnemyHp(left.enemyHp), totalEnemyHp(right.enemyHp));
                            if (hpCmp != 0) {
                                return hpCmp;
                            }
                            return Integer.compare(left.route.score(), right.route.score());
                        }
                    });
                    int targetSize = Math.min(result.beamWidth, scoreQuota + aggroQuota);
                    for (State state : aggroPool) {
                        if (beam.size() >= targetSize) {
                            break;
                        }
                        if (state.hp <= 0) {
                            continue;
                        }
                        if (!seen.add(signatureOf(state))) {
                            continue;
                        }
                        beam.add(state);
                    }
                }
                if (beam.size() < result.beamWidth) {
                    List<State> setupPool = new ArrayList<State>(activeNext);
                    Collections.sort(setupPool, new Comparator<State>() {
                        @Override
                        public int compare(State left, State right) {
                            boolean lDead = left.hp <= 0;
                            boolean rDead = right.hp <= 0;
                            if (lDead != rDead) {
                                return lDead ? 1 : -1;
                            }
                            int lSetup = classSetupScore(left);
                            int rSetup = classSetupScore(right);
                            int setupCmp = Integer.compare(rSetup, lSetup);
                            if (setupCmp != 0) {
                                return setupCmp;
                            }
                            return Integer.compare(left.route.score(), right.route.score());
                        }
                    });
                    for (State state : setupPool) {
                        if (beam.size() >= result.beamWidth) {
                            break;
                        }
                        if (state.hp <= 0) {
                            continue;
                        }
                        if (!seen.add(signatureOf(state))) {
                            continue;
                        }
                        beam.add(state);
                    }
                    for (State state : activeNext) {
                        if (beam.size() >= result.beamWidth) {
                            break;
                        }
                        if (!seen.add(signatureOf(state))) {
                            continue;
                        }
                        beam.add(state);
                    }
                }
                if (bestSurvivingDefense != null) {
                    String defSig = signatureOf(bestSurvivingDefense);
                    if (!seen.contains(defSig)) {
                        if (beam.size() < result.beamWidth) {
                            seen.add(defSig);
                            beam.add(bestSurvivingDefense);
                        } else if (!beam.isEmpty() && beam.get(beam.size() - 1).hp <= 0) {
                            seen.add(defSig);
                            beam.set(beam.size() - 1, bestSurvivingDefense);
                        }
                    }
                }
            }
            result.turnsCompleted = turn;
            if (!anyAlive || ctx.timedOut || beam.isEmpty()) {
                break;
            }
        }

        List<State> finalPool = new ArrayList<State>(beam.size() + completedLethals.size() + 1);
        finalPool.addAll(completedLethals);
        if (bestLethal != null && !finalPool.contains(bestLethal)) {
            finalPool.add(bestLethal);
        }
        finalPool.addAll(beam);

        result.leafCount = finalPool.size();
        State bestState = null;
        for (State state : finalPool) {
            state.route.deadInHorizon = state.route.playerDead;
            state.route.unknownBeyond = !state.route.deadInHorizon && !state.route.enemyDead;
            if (bestState == null || state.route.score() < bestState.route.score()) {
                bestState = state;
            }
        }
        result.best = bestState != null ? bestState.route : null;
        if (result.best != null) {
            // U1：仅为最终胜出路线的各步生成 ContinuationStamp（搜索期间零开销）
            for (TurnStep st : result.best.steps) {
                if (st.predictedNextState != null) {
                    st.nextTurnStamp = ContinuationStamp.fromPredictedState(st.predictedNextState);
                    st.predictedNextState = null;
                }
            }
        }
        if (bestState != null) {
            populateTopCandidates(finalPool, turn1Candidates, bestState, result.topCandidates);
        }
        result.timedOut = ctx.timedOut;
        result.modelRngDraws = ctx.rngDraws;
        return result;
    }

    /** 判断该状态是否仍具有战斗内回血能力（活跃再生/回血药水/吸血牌），避免 bestLethal 剪枝误杀回血线。 */
    private static boolean hasPotentialCombatHeal(State state) {
        if (state == null) {
            return false;
        }
        if (power(state.playerPowers, PowerIds.REGEN) > 0) {
            return true;
        }
        for (PotionEntry p : state.potions) {
            PotionEffects.Effect pe = PotionEffects.of(p.id);
            if (pe != null && (pe.regen > 0 || pe.healFlat > 0 || pe.healPct > 0)) {
                return true;
            }
        }
        for (HandEntry c : state.hand) {
            if (isHealCard(c.effect)) {
                return true;
            }
        }
        for (HandEntry c : state.draw) {
            if (isHealCard(c.effect)) {
                return true;
            }
        }
        for (HandEntry c : state.discard) {
            if (isHealCard(c.effect)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHealCard(CardEffects.Effect e) {
        return e != null && (e.lifesteal
                || e.flag("heal") > 0
                || e.powers.containsKey(PowerIds.REPAIR));
    }

    /**
     * 诊断：复算最佳路线，输出逐回合"敌人攻击结算明细"（ENEMY_ATTACK / ENEMY_ATTACK_HIT /
     * ENEMY_ATTACK_RESULT / NEXT_INTENT）。只写日志，不改搜索、不影响评分与耗时预算。
     */
    static Explanation explain(Result result) {
        Explanation out = new Explanation();
        if (result == null || result.rootState == null || result.ctx == null || result.best == null) {
            return out;
        }
        Context source = result.ctx;
        Context replay = new Context(source.playerMaxHp, source.energyPerTurn, source.ascensionLevel, source.relics, 0L);
        replay.strikeCount = source.strikeCount;
        replay.enemyMaxHp = source.enemyMaxHp;
        replay.commonPool = source.commonPool;
        replay.uncommonPool = source.uncommonPool;
        replay.rarePool = source.rarePool;
        replay.colorlessPool = source.colorlessPool;
        replay.hasCardPools = source.hasCardPools;
        replay.hasCardRng = source.hasCardRng;
        replay.hasMiscRng = source.hasMiscRng;
        State root = result.rootState;
        replay.diagRootTurn = root.combatTurn;
        replay.diagFirstPerHit = new int[root.enemyHp.length];
        for (int i = 0; i < replay.diagFirstPerHit.length; i++) {
            replay.diagFirstPerHit[i] = -1;
        }
        StringBuilder diag = new StringBuilder(2048);
        replay.diag = diag;
        State state = root;
        for (TurnStep step : result.best.steps) {
            if (state == null) {
                break;
            }
            state = resolveTurn(state, step.actions, step.turn, replay);
            if (state != null) {
                out.afterStates.add(new int[] {
                        step.turn,
                        state.hp,
                        state.block,
                        power(state.playerPowers, PowerIds.STRENGTH),
                        state.energy,
                        state.enemyHp != null && state.enemyHp.length > 0 ? state.enemyHp[0] : -1,
                        state.enemyPowers != null && state.enemyPowers.length > 0
                                ? power(state.enemyPowers[0], PowerIds.STRENGTH) : 0
                });
            }
        }
        replay.diag = null;
        for (String line : diag.toString().split("\n")) {
            if (line != null && line.length() > 0) {
                out.lines.add(line);
            }
        }
        out.firstTurnPerHit = replay.diagFirstPerHit;
        return out;
    }

    /** explain() 结果：明细行 + 第 1 回合每个敌人的模型单段伤害。 */
    static final class Explanation {
        final List<String> lines = new ArrayList<String>();
        int[] firstTurnPerHit = new int[0];
        /**
         * 每回合结算后的状态快照：[turn, 玩家HP, 玩家格挡, 玩家力量, 剩余能量, 敌人0HP, 敌人0力量]。
         * 供离线探针精确断言能力牌是否真的生效。
         */
        final List<int[]> afterStates = new ArrayList<int[]>();
    }

    /** 诊断：日志里敌人的标识（id + 面板标签）。 */
    private static String enemyTag(State state, int index) {
        String id = state.enemyIds != null && index < state.enemyIds.length ? state.enemyIds[index] : null;
        String label = state.enemyLabels != null && index < state.enemyLabels.length
                ? state.enemyLabels[index] : null;
        String tag = id != null ? id : "-";
        return label != null && !label.equals(id) ? tag + "/" + label : tag;
    }

    /** 诊断：回合开始时的玩家与全体敌人状态（定位扣血跳变到底来自哪一项）。 */
    private static void appendTurnBeginDiag(StringBuilder diag, State base, int turn) {
        diag.append("  TURN_BEGIN turn=").append(turn)
                .append(" playerHp=").append(base.hp)
                .append(" block=").append(base.block)
                .append(" energy=").append(base.energy)
                .append(" str=").append(power(base.playerPowers, PowerIds.STRENGTH))
                .append(" dex=").append(power(base.playerPowers, PowerIds.DEXTERITY))
                .append(" vuln=").append(power(base.playerPowers, PowerIds.VULNERABLE))
                .append(" weak=").append(power(base.playerPowers, PowerIds.WEAK))
                .append(" frail=").append(power(base.playerPowers, PowerIds.FRAIL))
                .append(" poison=").append(power(base.playerPowers, PowerIds.POISON))
                .append(" thorns=").append(power(base.playerPowers, PowerIds.THORNS))
                .append('\n');
        for (int i = 0; i < base.enemyHp.length; i++) {
            diag.append("    TURN_BEGIN_ENEMY turn=").append(turn)
                    .append(" enemy=").append(enemyTag(base, i))
                    .append(" hp=").append(base.enemyHp[i])
                    .append(" block=").append(base.enemyBlock[i])
                    .append(" intentBase=").append(base.enemyIntentBase[i])
                    .append(" intentHits=").append(base.enemyIntentHits[i])
                    .append(" str=").append(power(base.enemyPowers[i], PowerIds.STRENGTH))
                    .append(" weak=").append(power(base.enemyPowers[i], PowerIds.WEAK))
                    .append(" vuln=").append(power(base.enemyPowers[i], PowerIds.VULNERABLE))
                    .append('\n');
        }
    }

    /** 诊断：敌人单段攻击公式明细 base × 力量 × 虚弱 × 易伤 → perHit。 */
    private static void appendEnemyAttackDiag(StringBuilder diag, State base, int turn, int index,
                                              int baseDmg, int hits, int perHit,
                                              Map<String, Integer> enemyPowers,
                                              Map<String, Integer> playerPowers,
                                              int block, int playerHp,
                                              RelicEffects.ActiveRelics relics) {
        diag.append("    ENEMY_ATTACK turn=").append(turn)
                .append(" enemy=").append(enemyTag(base, index))
                .append(" base=").append(baseDmg)
                .append(" hits=").append(hits)
                .append(" enemyStr=").append(power(enemyPowers, PowerIds.STRENGTH))
                .append(" enemyWeak=").append(power(enemyPowers, PowerIds.WEAK))
                .append(" playerVuln=").append(power(playerPowers, PowerIds.VULNERABLE))
                .append(" paperCrane=").append(relics != null && relics.paperCrane)
                .append(" perHit=").append(perHit)
                .append(" total=").append(perHit * hits)
                .append(" blockBefore=").append(block)
                .append(" playerHpBefore=").append(playerHp)
                .append('\n');
    }

    /** 诊断：每一段攻击的格挡/减伤结算（鸟居、钨合金棍在这里生效）。 */
    private static void appendEnemyAttackHitDiag(StringBuilder diag, State base, int turn, int index,
                                                 int hit, int perHit, int absorbed, int unblocked,
                                                 int hpLoss, int playerHp, int blockLeft) {
        diag.append("      ENEMY_ATTACK_HIT turn=").append(turn)
                .append(" enemy=").append(enemyTag(base, index))
                .append(" hit=").append(hit + 1)
                .append(" perHit=").append(perHit)
                .append(" absorbedByBlock=").append(absorbed)
                .append(" unblocked=").append(unblocked)
                .append(" hpLoss=").append(hpLoss)
                .append(" playerHp=").append(playerHp)
                .append(" blockLeft=").append(blockLeft)
                .append('\n');
    }

    /** 诊断：一个敌人的整段攻击结束后的实际扣血。 */
    private static void appendEnemyAttackResultDiag(StringBuilder diag, State base, int turn, int index,
                                                    int hpLoss, int blockBefore, int blockAfter,
                                                    int playerHp) {
        diag.append("      ENEMY_ATTACK_RESULT turn=").append(turn)
                .append(" enemy=").append(enemyTag(base, index))
                .append(" hpLoss=").append(hpLoss)
                .append(" blockBefore=").append(blockBefore)
                .append(" blockAfter=").append(blockAfter)
                .append(" playerHpAfter=").append(playerHp)
                .append('\n');
    }

    private static CardEffects.Effect resolveEffect(String cardId, int upgradeLevel) {
        return CardEffects.of(cardId, upgradeLevel);
    }

    private static HandEntry drawEntry(String cardId, List<Integer> upgrades, int index) {
        int upgrade = upgrades != null && index >= 0 && index < upgrades.size()
                ? upgrades.get(index) : 0;
        CardEffects.Effect effect = resolveEffect(cardId, upgrade);
        int cost;
        if (effect != null && effect.xCost) {
            cost = -1;
        } else {
            int fallback = CardEffects.costOf(cardId, upgrade);
            cost = Math.max(0, Snapshot.observedCost(cardId, fallback));
        }
        return new HandEntry(cardId, cost, upgrade, effect != null && effect.exhaust, effect);
    }

    private static void expandTurn(State state, int turn, Context ctx, Result result, List<State> out) {
        result.visitedNodes++;
        boolean[] cardUsed = new boolean[state.hand.size()];
        boolean[] potionUsed = new boolean[state.potions.size()];
        boolean enemyOrderSensitive = ClassMechanics.hasOrderSensitiveEnemy(state.enemyHp, state.enemyPowers);
        // 关键修复：每个状态拥有独立的局部配额与回合内去重表，绝不与整个 Beam 共用 out.size() 上限
        Map<String, State> localBest = new java.util.LinkedHashMap<String, State>();
        int[] localBudget = new int[] { turn == 1 ? MAX_DFS_PER_STATE_ROOT : MAX_DFS_PER_STATE };
        int uniqueCap = turn == 1 ? MAX_UNIQUE_PER_STATE_ROOT : MAX_UNIQUE_PER_STATE;
        dfsTurn(state, turn, new ArrayList<Action>(), cardUsed, potionUsed,
                state.energy, enemyOrderSensitive, -1, ctx, localBest, localBudget, uniqueCap, result);
        // 缺陷 G#4：强制构造并评估一条“全防御（只打格挡/退愤怒保命）”基线路线，防窄搜索漏掉生存线
        List<Action> defPlan = buildAllDefensePlan(state, ctx);
        State defOutcome = resolveTurn(state, defPlan, turn, ctx);
        result.explored++;
        if (defOutcome != null) {
            defOutcome.isDefensiveBaseline = true;
            String defSig = signatureOf(defOutcome);
            State existing = localBest.get(defSig);
            if (existing == null || defOutcome.route.score() < existing.route.score()) {
                localBest.put(defSig, defOutcome);
            } else {
                existing.isDefensiveBaseline = true;
            }
        }
        out.addAll(localBest.values());
    }

    /**
     * DFS 动作展开优先级：高杠杆启动/抽牌/产费/能力/易伤牌排在普通打击防御前，
     * 避免大树局面下预算在普通牌的排列里耗尽而漏掉「撕裂→祭品」或「痛击→打击」等核心组合。
     */
    private static int dfsCardPriority(HandEntry entry) {
        CardEffects.Effect e = entry.effect;
        if (e == null) {
            return 0;
        }
        int p = 0;
        if (e.grantsOngoingValue()) {
            p += 60;
        }
        if (e.energyGain > 0) {
            p += 55 + e.energyGain * 10;
        }
        if (e.draw > 0) {
            p += 45 + e.draw * 8;
        }
        if (e.vulnerable > 0) {
            p += 35;
        }
        if (entry.cost == 0) {
            p += 25;
        }
        if (e.weak > 0) {
            p += 15;
        }
        if (e.dealsAttackDamage()) {
            p += 10;
        }
        return p;
    }

    private static void dfsTurn(State base, int turn, List<Action> chosen,
                                boolean[] cardUsed, boolean[] potionUsed,
                                int energyLeft, boolean enemyOrderSensitive,
                                int lastPassivePotionIdx,
                                Context ctx, Map<String, State> localBest,
                                int[] localBudget, int uniqueCap, Result result) {
        if (localBudget[0] <= 0 || localBest.size() >= uniqueCap || ctx.isTimedOut()) {
            return;
        }

        localBudget[0]--;
        State resolved = resolveTurn(base, chosen, turn, ctx);
        result.explored++;
        if (resolved == null) {
            return; // 严格能量校验未通过：剪除非法分支
        }
        String sig = signatureOf(resolved);
        State prevBest = localBest.get(sig);
        if (prevBest == null || resolved.route.score() < prevBest.route.score()) {
            localBest.put(sig, resolved);
        }

        // 所有敌人已被当前动作序列清光后，实机战斗立即结算，不可再继续出牌或喝药
        if (allDead(resolved.enemyHp)) {
            return;
        }
        if (chosen.size() >= MAX_ACTIONS_PER_TURN) {
            return;
        }
        // Conclude / Meditate / Vault 会立即结束本回合，之后不能再出牌或喝药
        Action lastAction = chosen.isEmpty() ? null : chosen.get(chosen.size() - 1);
        if (lastAction != null && !lastAction.potion && lastAction.cardEffect != null
                && (lastAction.cardEffect.hasFlag("conclude") || lastAction.cardEffect.hasFlag("vault"))) {
            return;
        }

        int cardsPlayedInChosen = 0;
        boolean bulletTimeInChosen = false;
        boolean swivelPendingInChosen = power(base.playerPowers, PowerIds.FREE_ATTACK) > 0;
        boolean corruptionInChosen = power(base.playerPowers, PowerIds.CORRUPTION) > 0;
        for (Action a : chosen) {
            if (!a.potion) {
                cardsPlayedInChosen++;
                if (a.cardEffect != null) {
                    if (a.cardEffect.hasFlag("bulletTime")) {
                        bulletTimeInChosen = true;
                    }
                    if (a.cardEffect.hasFlag("swivel")) {
                        swivelPendingInChosen = true;
                    } else if (a.cardEffect.flag("attack") != 0 && swivelPendingInChosen) {
                        swivelPendingInChosen = false;
                    }
                    if (a.cardEffect.powers.containsKey(PowerIds.CORRUPTION)) {
                        corruptionInChosen = true;
                    }
                }
            }
        }
        // Time Eater 12 牌上限（Time Warp）：一旦打满 12 张牌立刻强制结束回合，之后不可再出牌或喝药
        int timeWarpCapLeft = -1;
        for (int ti = 0; ti < base.enemyHp.length; ti++) {
            if (base.enemyHp[ti] > 0 && base.enemyPowers[ti].containsKey(PowerIds.TIME_WARP)) {
                int tw = Math.max(0, power(base.enemyPowers[ti], PowerIds.TIME_WARP));
                timeWarpCapLeft = Math.max(0, 12 - tw);
                break;
            }
        }
        if (timeWarpCapLeft >= 0 && cardsPlayedInChosen >= timeWarpCapLeft) {
            return;
        }
        // 纯回合末被动药水（如再生药水）只放在出牌序列末尾：已选择被动药水后不再继续展开出牌或主动药水，
        // 彻底消除 5x~8x 无意义的喝药插入位置排列爆炸，零损最优性。
        boolean canPlayMoreCards = lastPassivePotionIdx < 0 && (!ctx.relics.velvetChoker || cardsPlayedInChosen < 6);
        // #1 回合内真抽牌展开：直接使用 resolveTurn 实时推进后的 workingHand / 剩余能量 / 剩余抽牌数
        List<HandEntry> workingHand = resolved.midTurnHand != null ? resolved.midTurnHand : base.hand;
        boolean[] nextCardUsed = cardUsed.length >= workingHand.size()
                ? cardUsed : java.util.Arrays.copyOf(cardUsed, workingHand.size());
        int maxHandIdx = Math.min(workingHand.size(), base.hand.size() + 8);
        int liveEnergy = Math.max(0, resolved.midTurnEnergyAfterActions);
        int drawRemaining = Math.max(0, resolved.midTurnDrawRemaining);

        if (canPlayMoreCards) {
            int[] orderedIdx = new int[maxHandIdx];
            int orderedLen = 0;
            for (int i = 0; i < maxHandIdx; i++) {
                if (nextCardUsed[i]) {
                    continue;
                }
                HandEntry entry = workingHand.get(i);
                if (entry.effect == null || entry.cost == -2) {
                    continue;
                }
                orderedIdx[orderedLen++] = i;
            }
            // 按高杠杆优先级做稳定插入排序（小数组通常 <= 10，零对象分配）
            for (int a = 1; a < orderedLen; a++) {
                int keyIdx = orderedIdx[a];
                int keyPrio = dfsCardPriority(workingHand.get(keyIdx));
                int b = a - 1;
                while (b >= 0 && dfsCardPriority(workingHand.get(orderedIdx[b])) < keyPrio) {
                    orderedIdx[b + 1] = orderedIdx[b];
                    b--;
                }
                orderedIdx[b + 1] = keyIdx;
            }

            for (int oi = 0; oi < orderedLen; oi++) {
                int i = orderedIdx[oi];
                HandEntry entry = workingHand.get(i);
                if (hasEarlierIdenticalUnusedCard(workingHand, nextCardUsed, i)) {
                    continue;
                }
                if (entry.effect.flag("allAttacks") != 0 && !allHandCardsAreAttacks(workingHand, nextCardUsed)) {
                    continue;
                }
                if (entry.effect.hasFlag("signatureMove") && !isOnlyAttackInHand(workingHand, nextCardUsed, i)) {
                    continue;
                }
                if (entry.effect.hasFlag("grandFinale") && drawRemaining > 0) {
                    continue;
                }
                // 无损对称剪枝：严格可交换的纯攻击/纯格挡牌只按手牌下标递增顺序搜索
                if (lastAction != null && !lastAction.potion
                        && i < lastAction.handIndex
                        && ClassMechanics.isStrictlyCommutativePair(
                                lastAction.cardEffect, entry.effect, ctx.relics,
                                base.playerPowers, base.stance, enemyOrderSensitive)) {
                    continue;
                }

                int spendCost;
                if (entry.effect.xCost || entry.cost == -1) {
                    if (liveEnergy <= 0 && !ctx.relics.chemicalX) {
                        continue;
                    }
                    spendCost = Math.max(0, liveEnergy);
                } else {
                    spendCost = Math.max(0, entry.cost);
                    if (bulletTimeInChosen) {
                        spendCost = 0;
                    } else if (entry.effect.skill && corruptionInChosen) {
                        spendCost = 0;
                    } else if (entry.effect.flag("attack") != 0 && swivelPendingInChosen) {
                        spendCost = 0;
                    }
                    if (spendCost > liveEnergy) {
                        continue;
                    }
                }

                int relicEnergy = 0;
                if (entry.effect.flag("attack") != 0 && ctx.relics.nunchaku) {
                    int attacksSoFar = 0;
                    for (Action done : chosen) {
                        if (!done.potion && done.cardEffect != null
                                && done.cardEffect.flag("attack") != 0) {
                            attacksSoFar++;
                        }
                    }
                    if ((base.nunchakuCount + attacksSoFar + 1) % 10 == 0) {
                        relicEnergy = 1;
                    }
                }
                if (entry.effect.dealsAttackDamage() && ctx.relics.gremlinHorn) {
                    relicEnergy += 1;
                }
                int classHeadroom = ClassMechanics.dfsEnergyHeadroom(
                        entry.effect, Math.max(0, liveEnergy - spendCost),
                        base.stance, base.orbs, drawRemaining, ctx.relics);
                int nextEnergy = Math.max(0, liveEnergy - spendCost)
                        + entry.effect.energyGain + relicEnergy + classHeadroom;
                for (int target : targetOptions(base, entry.effect.needsSingleTarget())) {
                    nextCardUsed[i] = true;
                    chosen.add(Action.card(entry.id, spendCost, target, i, entry.effect));
                    dfsTurn(base, turn, chosen, nextCardUsed, potionUsed,
                            nextEnergy, enemyOrderSensitive, lastPassivePotionIdx,
                            ctx, localBest, localBudget, uniqueCap, result);
                    chosen.remove(chosen.size() - 1);
                    nextCardUsed[i] = false;
                    if (localBudget[0] <= 0 || localBest.size() >= uniqueCap || ctx.isTimedOut()) {
                        return;
                    }
                }
            }
        }

        for (int p = 0; p < base.potions.size(); p++) {
            if (potionUsed[p]) {
                continue;
            }
            PotionEntry entry = base.potions.get(p);
            if (hasEarlierIdenticalUnusedPotion(base.potions, potionUsed, p)) {
                continue;
            }
            PotionEffects.Effect effect = PotionEffects.of(entry.id);
            if (effect == null) {
                continue;
            }
            boolean isPassive = effect.isEndOfTurnOnly();
            if (lastPassivePotionIdx >= 0 && (!isPassive || p <= lastPassivePotionIdx)) {
                continue;
            }
            int nextPassiveIdx = isPassive ? p : lastPassivePotionIdx;
            int potEnergy = effect.energy + (effect.enterDivinity ? 3 : 0);
            for (int target : targetOptions(base, effect.affectsSingleEnemy())) {
                potionUsed[p] = true;
                chosen.add(Action.potion(entry.id, target, entry.slot,
                        entry.directive == PotionDirective.FORCED, effect));
                dfsTurn(base, turn, chosen, nextCardUsed, potionUsed,
                        liveEnergy + potEnergy, enemyOrderSensitive, nextPassiveIdx,
                        ctx, localBest, localBudget, uniqueCap, result);
                chosen.remove(chosen.size() - 1);
                potionUsed[p] = false;
                if (localBudget[0] <= 0 || localBest.size() >= uniqueCap || ctx.isTimedOut()) {
                    return;
                }
            }
        }
    }

    private static boolean hasEarlierIdenticalUnusedCard(List<HandEntry> hand, boolean[] used, int idx) {
        HandEntry cur = hand.get(idx);
        for (int j = 0; j < idx; j++) {
            if (used[j]) {
                continue;
            }
            HandEntry prev = hand.get(j);
            if (prev.cost == cur.cost
                    && prev.upgradeLevel == cur.upgradeLevel
                    && prev.exhaust == cur.exhaust
                    && prev.id != null && prev.id.equals(cur.id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasEarlierIdenticalUnusedPotion(List<PotionEntry> potions, boolean[] used, int idx) {
        PotionEntry cur = potions.get(idx);
        for (int j = 0; j < idx; j++) {
            if (!used[j]) {
                PotionEntry prev = potions.get(j);
                if (prev.directive == cur.directive && cur.id != null && cur.id.equals(prev.id)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static State resolveTurn(State base, List<Action> chosen, int turn, Context ctx) {
        int playerHp = base.hp;
        int energy = base.energy;
        int block = base.block;
        int nextTurnBonusBlock = 0;
        boolean redSkullActive = base.redSkullActive;
        Map<String, Integer> playerPowers = copyPowers(base.playerPowers);

        int[] hp = base.enemyHp.clone();
        int[] enemyBlock = base.enemyBlock.clone();
        Map<String, Integer>[] enemyPowers = copyPowerArray(base.enemyPowers);

        if (ctx.diag != null) {
            appendTurnBeginDiag(ctx.diag, base, turn);
        }

        TurnStep step = new TurnStep();
        step.turn = turn;
        step.combatTurn = base.combatTurn;
        step.enemyLabels = base.enemyLabels;
        step.enemyIds = base.enemyIds;
        int dealt = 0;
        // Mode Shift：每回合重新累计"本回合受到的伤害"（explain 重放等路径会懒分配）
        if (ctx.msAccum == null || ctx.msAccum.length < hp.length) {
            ctx.msAccum = new int[hp.length];
            ctx.msShifted = new boolean[hp.length];
        }
        java.util.Arrays.fill(ctx.msAccum, 0);
        int taken = 0;
        int combatHeal = 0;
        int extraDraw = 0;
        int midTurnDraw = 0;
        boolean blockMoreDraw = power(playerPowers, PowerIds.NO_DRAW) > 0;
        int atkCount = base.atkCount;
        int skillCount = base.skillCount;
        int penNibCount = base.penNibCount;
        int nunchakuCount = base.nunchakuCount;
        int fanCount = base.fanCount;
        int kunaiCount = base.kunaiCount;
        int shurikenCount = base.shurikenCount;
        int letterOpenerCount = base.letterOpenerCount;
        int happyFlowerCount = base.happyFlowerCount;
        boolean attackedThisTurn = false;
        ClassMechanics.OrbBelt orbs = base.orbs != null ? base.orbs.copy() : new ClassMechanics.OrbBelt(0);
        int[] stanceHolder = new int[] { base.stance };
        int[] mantraTotalHolder = new int[] { base.mantraTotal };
        int[] channeledCounters = new int[] { base.frostChanneled, base.lightningChanneled };
        int inserterCount = base.inserterCount;
        int clawBonus = base.clawBonus;
        int devaEnergy = base.devaEnergy;
        AiRngState.Cursor cardCursor = base.cardRng != null ? base.cardRng.openCursor() : null;
        AiRngState.Cursor miscCursor = base.miscRng != null ? base.miscRng.openCursor() : null;
        List<HandEntry> generatedToDiscard = new ArrayList<HandEntry>();
        int statusExhausted = 0;
        int distilledConsumed = 0;

        // 1. 回合初触发（第 2 回合起）
        if (turn > 1) {
            if (ctx.relics.brimstone) {
                addPower(playerPowers, PowerIds.STRENGTH, 2);
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        addPower(enemyPowers[i], PowerIds.STRENGTH, 1);
                    }
                }
            }
            if (ctx.relics.mercuryHourglass) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, 3);
                    }
                }
            }
            int pPoison = power(playerPowers, PowerIds.POISON);
            if (pPoison > 0 && playerHp > 0 && !allDead(hp)) {
                int loss = pPoison;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && loss > 1) {
                    loss = 1;
                }
                if (ctx.relics.tungstenRod && loss > 0) {
                    loss -= 1;
                }
                int applied = Math.min(playerHp, loss);
                playerHp -= applied;
                taken += applied;
                if (applied > 0) {
                    if (ctx.relics.selfFormingClay) {
                        nextTurnBonusBlock += 3;
                    }
                    if (ctx.relics.redSkull && !redSkullActive && playerHp > 0 && playerHp <= ctx.playerMaxHp / 2) {
                        redSkullActive = true;
                        addPower(playerPowers, PowerIds.STRENGTH, 3);
                    }
                }
                setPower(playerPowers, PowerIds.POISON, pPoison - 1);
            }

            // Demon Form：每回合开始获得力量（回合 1 打出的，从回合 2 起生效）
            int demonForm = power(playerPowers, PowerIds.DEMON_FORM);
            if (demonForm > 0 && playerHp > 0 && !allDead(hp)) {
                addPower(playerPowers, PowerIds.STRENGTH, demonForm);
            }
            // Brutality：每回合开始失去 1 点生命并多抽 1 张
            int brutality = power(playerPowers, PowerIds.BRUTALITY);
            if (brutality > 0 && playerHp > 0 && !allDead(hp)) {
                int loss = brutality;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && loss > 1) {
                    loss = 1;
                }
                if (ctx.relics.tungstenRod && loss > 0) {
                    loss -= 1;
                }
                int applied = Math.min(playerHp, loss);
                playerHp -= applied;
                taken += applied;
                extraDraw += 1;
                if (applied > 0) {
                    int rupture = power(playerPowers, PowerIds.RUPTURE);
                    if (rupture > 0) {
                        addPower(playerPowers, PowerIds.STRENGTH, rupture);
                    }
                }
            }
            // ---- 观者：亵渎（EndTurnDeath）下回合初暴毙；神格退出；下回合愤怒；虔诚/鼓真言 ----
            if (power(playerPowers, PowerIds.END_TURN_DEATH) > 0 && playerHp > 0 && !allDead(hp)) {
                taken += playerHp;
                playerHp = 0;
            }
            if (playerHp > 0 && !allDead(hp)) {
                int[] eH = new int[] { energy };
                int[] bH = new int[] { block };
                int[] dH = new int[] { midTurnDraw };
                if (stanceHolder[0] == ClassMechanics.STANCE_DIVINITY) {
                    dealt += enterStance(ClassMechanics.STANCE_NEUTRAL, stanceHolder, eH, bH, dH,
                            blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                if (power(playerPowers, PowerIds.WRATH_NEXT_TURN) > 0) {
                    setPower(playerPowers, PowerIds.WRATH_NEXT_TURN, 0);
                    dealt += enterStance(ClassMechanics.STANCE_WRATH, stanceHolder, eH, bH, dH,
                            blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                int mantraStart = power(playerPowers, PowerIds.DEVOTION) + (ctx.relics.damaru ? 1 : 0);
                if (mantraStart > 0) {
                    dealt += gainMantra(mantraStart, mantraTotalHolder, stanceHolder, eH, bH, dH,
                            blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                // ---- 静默猎手：毒雾 / 幽魂形态 / 幻影杀手 ----
                int fumes = power(playerPowers, PowerIds.NOXIOUS_FUMES);
                if (fumes > 0) {
                    int pAmt = fumes + (ctx.relics.snakeSkull ? 1 : 0);
                    applyDebuffToTargets(hp, enemyPowers, true, -1, PowerIds.POISON, pAmt);
                }
                int wraith = power(playerPowers, PowerIds.WRAITH_FORM);
                if (wraith > 0) {
                    addPower(playerPowers, PowerIds.DEXTERITY, -wraith);
                }
                int phantasmal = power(playerPowers, PowerIds.PHANTASMAL);
                if (phantasmal > 0) {
                    setPower(playerPowers, PowerIds.DOUBLE_DAMAGE, 1);
                    setPower(playerPowers, PowerIds.PHANTASMAL, phantasmal - 1);
                }
                // ---- 故障机器人：偏差认知 / 插入器 / 循环+镀金线缆 / 等离子球回合初产费 ----
                int bias = power(playerPowers, PowerIds.BIAS);
                if (bias > 0) {
                    addPower(playerPowers, PowerIds.FOCUS, -bias);
                }
                if (ctx.relics.inserter) {
                    inserterCount++;
                    if (inserterCount % 2 == 0) {
                        orbs.addSlots(1);
                    }
                }
                int loopTimes = power(playerPowers, PowerIds.LOOP) + (ctx.relics.cables ? 1 : 0);
                if (loopTimes > 0 && orbs.count > 0) {
                    for (int lt = 0; lt < loopTimes && !allDead(hp); lt++) {
                        boolean[] aliveBeforeOrb = snapshotAlive(hp);
                        dealt += applyOrbPassive(orbs.types[0], 0, orbs, true,
                                hp, enemyBlock, enemyPowers, playerPowers, bH, eH, ctx);
                        dealt += handleEnemyDeaths(aliveBeforeOrb, hp, enemyBlock, enemyPowers, ctx);
                    }
                }
                for (int oi = 0; oi < orbs.count; oi++) {
                    if (orbs.types[oi] == ClassMechanics.ORB_PLASMA) {
                        eH[0] += 1;
                    }
                }
                energy = eH[0];
                block = bH[0];
                midTurnDraw = dH[0];
            }
        }

        // 2. 按顺序执行本回合所有动作（#1 实时维护 turnHand / workingDraw / workingDiscard，抽牌即刻进入本回合手牌）
        int[] selfDmgOut = new int[2];
        List<HandEntry> turnHand = new ArrayList<HandEntry>(base.hand);
        int handLeft = turnHand.size();
        int rampageBonus = base.rampageBonus;
        int doubleTapCharges = base.doubleTapCharges;
        int turnHandCap = Math.max(turnHand.size() + 24, 32);
        boolean[] forcedExhaust = new boolean[turnHandCap];
        boolean[] playedSoFarMask = new boolean[turnHandCap];
        boolean[] sentToPile = new boolean[turnHandCap];
        AiRngState.Cursor shuffleCursor = base.shuffleRng != null ? base.shuffleRng.openCursor() : null;
        int initDrawIdx = Math.max(0, base.drawIndex);
        List<HandEntry> workingDraw;
        int workingDrawIdx;
        if (initDrawIdx > 0 && initDrawIdx <= base.draw.size()) {
            workingDraw = new ArrayList<HandEntry>(base.draw.subList(initDrawIdx, base.draw.size()));
            workingDrawIdx = 0;
        } else {
            workingDraw = new ArrayList<HandEntry>(base.draw);
            workingDrawIdx = initDrawIdx;
        }
        List<HandEntry> workingDiscard = new ArrayList<HandEntry>(base.discard);
        int cardsPlayedThisTurn = 0;
        int addWound = 0;
        int addDazed = 0;
        int addBurn = 0;
        int addSlimed = 0;
        int enemyStrStartTotal = totalEnemyStrength(base.enemyHp, base.enemyPowers);
        int addCopy = 0;
        String lastPlayedId = null;
        int incenseCount = base.incenseCount;
        boolean upgradeOneCard = false;
        boolean upgradeAllCards = false;
        boolean necronomiconUsed = base.necronomiconUsed;
        int shuffleCount = base.shuffleCount;
        int sundialCount = base.sundialCount;
        int inkBottleCount = base.inkBottleCount;
        boolean centennialUsed = base.centennialUsed;
        boolean playedAttackThisTurn = false;
        boolean playedSkillThisTurn = false;
        boolean playedPowerThisTurn = false;
        List<HandEntry> exhaustPile = new ArrayList<HandEntry>(base.exhaustPile);
        List<HandEntry> playedSoFar = new ArrayList<HandEntry>(base.playedSoFar);
        HandEntry pendingRetrieve = null;
        int havocDamage = 0;
        int havocHits = 0;
        int havocBlock = 0;
        int attacksPlayedThisTurn = 0;
        int lastCardKind = 0; // 0=无, 1=攻击, 2=技能, 3=能力
        boolean discardedThisTurn = false;
        boolean bulletTimeActive = false;
        boolean skipEnemyTurn = false;
        int addSmiteHand = 0;
        int addSafetyHand = 0;
        int addInsightDraw = 0;
        int addThroughViolenceDraw = 0;
        int addBetaDraw = 0;
        int addOmegaDraw = 0;
        int addVoidDraw = 0;
        int timeWarpEnemy = -1;
        int timeWarpCount = 0;
        for (int ti = 0; ti < hp.length; ti++) {
            if (hp[ti] > 0 && enemyPowers[ti].containsKey(PowerIds.TIME_WARP)) {
                timeWarpEnemy = ti;
                timeWarpCount = Math.max(0, power(enemyPowers[ti], PowerIds.TIME_WARP));
                break;
            }
        }
        boolean timeWarpTriggered = false;
        // 回合初触发的抽牌（如 Rushdown 进入愤怒）立即抽入本回合手牌
        if (midTurnDraw > 0 && playerHp > 0 && !allDead(hp)) {
            int[] drawState = new int[] { workingDrawIdx, handLeft, block, energy, shuffleCount, sundialCount, dealt };
            drainMidTurnDraw(midTurnDraw, blockMoreDraw, turnHand, workingDraw, workingDiscard,
                    shuffleCursor, playerPowers, hp, enemyBlock, enemyPowers, drawState, ctx);
            workingDrawIdx = drawState[0];
            handLeft = drawState[1];
            block = drawState[2];
            energy = drawState[3];
            shuffleCount = drawState[4];
            sundialCount = drawState[5];
            dealt = drawState[6];
            midTurnDraw = 0;
        }
        for (int actIdx = 0; actIdx < chosen.size(); actIdx++) {
            Action action = chosen.get(actIdx);
            if (playerHp <= 0 || allDead(hp)) {
                break;
            }
            if (timeWarpTriggered) {
                return null; // Time Warp 已强制结束回合，拒绝后续动作
            }
            if (action.potion) {
                PotionEffects.Effect effect = action.potionEffect;
                if (effect == null) {
                    continue;
                }
                int target = effect.affectsSingleEnemy() ? resolveTarget(action.target, hp) : -1;
                Action recorded = Action.potion(action.id, target, action.potionSlot, action.forcedPotion, effect);
                step.actions.add(recorded);
                boolean[] aliveBefore = snapshotAlive(hp);
                energy += effect.energy;
                block += effect.block;
                if (effect.strength != 0) {
                    addPower(playerPowers, PowerIds.STRENGTH, effect.strength);
                }
                if (effect.dexterity != 0) {
                    addPower(playerPowers, PowerIds.DEXTERITY, effect.dexterity);
                }
                if (effect.tempStrength != 0) {
                    addPower(playerPowers, PowerIds.STRENGTH, effect.tempStrength);
                    addPower(playerPowers, PowerIds.LOSE_STRENGTH, effect.tempStrength);
                }
                if (effect.tempDexterity != 0) {
                    addPower(playerPowers, PowerIds.DEXTERITY, effect.tempDexterity);
                    addPower(playerPowers, PowerIds.LOSE_DEXTERITY, effect.tempDexterity);
                }
                if (effect.artifact > 0) {
                    addPower(playerPowers, PowerIds.ARTIFACT, effect.artifact);
                }
                if (effect.thorns > 0) {
                    addPower(playerPowers, PowerIds.THORNS, effect.thorns);
                }
                if (effect.metallicize > 0) {
                    addPower(playerPowers, PowerIds.METALLICIZE, effect.metallicize);
                }
                if (effect.platedArmor > 0) {
                    addPower(playerPowers, PowerIds.PLATED_ARMOR, effect.platedArmor);
                }
                if (effect.intangible > 0) {
                    addPower(playerPowers, PowerIds.INTANGIBLE_PLAYER, effect.intangible);
                }
                if (effect.ritual > 0) {
                    addPower(playerPowers, PowerIds.RITUAL, effect.ritual);
                }
                if (effect.regen > 0) {
                    addPower(playerPowers, PowerIds.REGEN, effect.regen);
                }
                if (effect.healFlat > 0) {
                    int cap = ctx.playerMaxHp + effect.healFlat;
                    int healed = Math.min(effect.healFlat, Math.max(0, cap - playerHp));
                    playerHp += healed;
                    combatHeal += healed;
                }
                if (effect.healPct > 0) {
                    int healAmt = Math.max(1, (ctx.playerMaxHp * effect.healPct) / 100);
                    int healed = Math.min(healAmt, Math.max(0, ctx.playerMaxHp - playerHp));
                    playerHp += healed;
                    combatHeal += healed;
                }
                if (effect.upgradeAllHand) {
                    upgradeAllCards = true;
                }
                if (effect.draw > 0 && !blockMoreDraw) {
                    midTurnDraw += effect.draw;
                }
                if (effect.duplication > 0) {
                    addPower(playerPowers, PowerIds.DUPLICATION, effect.duplication);
                }
                if (effect.damage > 0 && target >= 0 && hp[target] > 0) {
                    dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, target, effect.damage);
                }
                if (effect.damageAll > 0) {
                    for (int i = 0; i < hp.length; i++) {
                        if (hp[i] > 0) {
                            dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, effect.damageAll);
                        }
                    }
                }
                if (effect.vulnerable > 0 && target >= 0 && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.VULNERABLE, effect.vulnerable);
                }
                if (effect.weak > 0 && target >= 0 && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.WEAK, effect.weak);
                }
                if (effect.poison > 0 && target >= 0 && hp[target] > 0) {
                    int pAmt = effect.poison + (ctx.relics.snakeSkull ? 1 : 0);
                    applyDebuff(enemyPowers[target], PowerIds.POISON, pAmt);
                }
                if (effect.focus != 0) {
                    addPower(playerPowers, PowerIds.FOCUS, effect.focus);
                }
                if (effect.orbSlots != 0) {
                    orbs.addSlots(effect.orbSlots);
                }
                if (effect.darkPerSlot > 0 && orbs.maxOrbs > 0) {
                    int[] bH = new int[] { block };
                    int[] eH = new int[] { energy };
                    for (int ds = 0; ds < orbs.maxOrbs * effect.darkPerSlot && !allDead(hp); ds++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_DARK, 6, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    block = bH[0];
                    energy = eH[0];
                }
                if (effect.enterDivinity) {
                    int[] eH = new int[] { energy };
                    int[] bH = new int[] { block };
                    int[] dH = new int[] { midTurnDraw };
                    dealt += enterStance(ClassMechanics.STANCE_DIVINITY, stanceHolder, eH, bH, dH,
                            blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
                    energy = eH[0];
                    block = bH[0];
                    midTurnDraw = dH[0];
                }
                if (effect.upgradedShivs > 0 && playerHp > 0 && !allDead(hp)) {
                    int[] bH = new int[] { block };
                    int[] eH = new int[] { energy };
                    int[] dH = new int[] { midTurnDraw };
                    int[] hpAndTaken = new int[] { playerHp, 0 };
                    boolean[] rsH = new boolean[] { redSkullActive };
                    int[] clayH = new int[] { nextTurnBonusBlock };
                    int[] cnts = new int[] { atkCount, penNibCount, nunchakuCount, fanCount, kunaiCount, shurikenCount, attacksPlayedThisTurn };
                    dealt += fireGeneratedShivs(effect.upgradedShivs, true, -1, hp, enemyBlock, enemyPowers,
                            playerPowers, stanceHolder[0], bH, eH, dH, blockMoreDraw, hpAndTaken, rsH, clayH, cnts, ctx);
                    block = bH[0]; energy = eH[0]; midTurnDraw = dH[0];
                    playerHp = hpAndTaken[0]; taken += hpAndTaken[1];
                    redSkullActive = rsH[0]; nextTurnBonusBlock = clayH[0];
                    atkCount = cnts[0]; penNibCount = cnts[1]; nunchakuCount = cnts[2];
                    fanCount = cnts[3]; kunaiCount = cnts[4]; shurikenCount = cnts[5];
                    attacksPlayedThisTurn = cnts[6];
                    attackedThisTurn = true;
                }
                // C4（P8）：Attack/Skill/Power/Colorless Potion 确定性发现重放（0 费打出最优候选并入弃牌堆）
                if (effect.discoveryType != null && cardCursor != null && playerHp > 0 && !allDead(hp)) {
                    boolean colorless = "COLORLESS".equals(effect.discoveryType);
                    List<String> picks = CardGenReplay.generateDiscoveryChoices(
                            cardCursor, colorless ? null : effect.discoveryType,
                            ctx.commonPool, ctx.uncommonPool, ctx.rarePool, ctx.colorlessPool, colorless);
                    String chosenGen = pickBestGeneratedCard(picks);
                    if (chosenGen != null) {
                        step.generatedCards.add(chosenGen);
                        if (ctx.diag != null) {
                            ctx.diag.append("    CARDGEN src=cardRng certain=true generated=").append(chosenGen).append('\n');
                        }
                        int[] bH = new int[] { block };
                        int[] eH = new int[] { energy };
                        dealt += applyFreeGeneratedCard(chosenGen, hp, enemyBlock, enemyPowers,
                                playerPowers, stanceHolder[0], bH, eH, miscCursor, ctx);
                        block = bH[0];
                        energy = eH[0];
                        CardEffects.Effect ge = resolveEffect(chosenGen, 0);
                        if (ge == null || !ge.exhaust) {
                            generatedToDiscard.add(drawEntry(chosenGen, null, 0));
                        }
                    }
                }
                // C4（P8）：DistilledChaos 自动打出抽牌堆顶 3 张牌（直接从 workingDraw 弹出，空堆时按 shuffleRng 洗牌）
                if (effect.playTopCards > 0 && playerHp > 0 && !allDead(hp)) {
                    for (int dc = 0; dc < effect.playTopCards && !allDead(hp); dc++) {
                        if (workingDrawIdx >= workingDraw.size()) {
                            if (workingDiscard.isEmpty()) {
                                break;
                            }
                            reshuffleWorkingDiscard(workingDraw, workingDiscard, shuffleCursor);
                            workingDrawIdx = 0;
                            shuffleCount++;
                            if (ctx.relics.theAbacus) { block += 6; }
                            if (ctx.relics.sundial) {
                                sundialCount++;
                                if (sundialCount % 3 == 0) { energy += 2; }
                            }
                        }
                        if (workingDrawIdx >= workingDraw.size()) {
                            break;
                        }
                        HandEntry topCard = workingDraw.get(workingDrawIdx++);
                        distilledConsumed++;
                        if (topCard != null && topCard.id != null) {
                            step.generatedCards.add(topCard.id);
                            if (ctx.diag != null) {
                                ctx.diag.append("    CARDGEN src=cardRng certain=true generated=").append(topCard.id).append('\n');
                            }
                            int[] bH = new int[] { block };
                            int[] eH = new int[] { energy };
                            dealt += applyFreeGeneratedCard(topCard.id, hp, enemyBlock, enemyPowers,
                                    playerPowers, stanceHolder[0], bH, eH, cardCursor, ctx);
                            block = bH[0];
                            energy = eH[0];
                            if (!topCard.exhaust) {
                                workingDiscard.add(topCard);
                            } else {
                                exhaustPile.add(topCard);
                            }
                        }
                    }
                }
                dealt += handleEnemyDeaths(aliveBefore, hp, enemyBlock, enemyPowers, ctx);
                recordKills(aliveBefore, hp, base.enemyLabels, recorded.kills);
                // 药水抽牌（如 Swift Potion）立即抽入本回合手牌，后续动作即可打出
                if (midTurnDraw > 0 && playerHp > 0 && !allDead(hp)) {
                    int[] drawState = new int[] { workingDrawIdx, handLeft, block, energy, shuffleCount, sundialCount, dealt };
                    drainMidTurnDraw(midTurnDraw, blockMoreDraw, turnHand, workingDraw, workingDiscard,
                            shuffleCursor, playerPowers, hp, enemyBlock, enemyPowers, drawState, ctx);
                    workingDrawIdx = drawState[0];
                    handLeft = drawState[1];
                    block = drawState[2];
                    energy = drawState[3];
                    shuffleCount = drawState[4];
                    sundialCount = drawState[5];
                    dealt = drawState[6];
                    midTurnDraw = 0;
                }
                continue;
            }

            CardEffects.Effect effect = action.cardEffect;
            if (effect == null) {
                continue;
            }
            if (action.handIndex < 0 || action.handIndex >= turnHand.size()) {
                return null;
            }
            if (action.handIndex < turnHandCap && (forcedExhaust[action.handIndex] || playedSoFarMask[action.handIndex])) {
                return null;
            }
            HandEntry handEntry = turnHand.get(action.handIndex);
            // 严格能量校验（防止 dfsTurn 宽松上界混入非法出牌）
            int actualCost;
            boolean isAttackCard = effect.flag("attack") != 0;
            if (effect.xCost || (handEntry != null && handEntry.cost == -1)) {
                actualCost = Math.max(0, energy);
                if (actualCost <= 0 && !ctx.relics.chemicalX) {
                    return null;
                }
            } else {
                int rawEntryCost = handEntry != null ? Math.max(0, handEntry.cost) : Math.max(0, action.cost);
                if (bulletTimeActive) {
                    actualCost = 0;
                } else if (effect.skill && power(playerPowers, PowerIds.CORRUPTION) > 0) {
                    actualCost = 0;
                } else if (isAttackCard && power(playerPowers, PowerIds.FREE_ATTACK) > 0) {
                    actualCost = 0;
                    decrementPower(playerPowers, PowerIds.FREE_ATTACK);
                } else {
                    actualCost = rawEntryCost;
                }
                if (actualCost > energy) {
                    return null;
                }
            }
            int target = effect.needsSingleTarget() ? resolveTarget(action.target, hp) : -1;
            lastPlayedId = action.id;
            cardsPlayedThisTurn++;
            if (handEntry != null) {
                playedSoFarMask[action.handIndex] = true;
                playedSoFar.add(handEntry);
            }
            // Headbutt：把本场打出过的最强一张放回抽牌堆顶（下回合先抽到）
            if (effect.hasFlag("headbutt")) {
                pendingRetrieve = strongest(playedSoFar);
            }
            // Exhume：取回消耗堆里最强的一张
            if (effect.hasFlag("exhume")) {
                HandEntry fromExhaust = strongest(exhaustPile);
                if (fromExhaust != null) {
                    exhaustPile.remove(fromExhaust);
                    pendingRetrieve = fromExhaust;
                }
            }
            // Havoc：免费打出抽牌堆顶一张（只结算伤害/格挡，不付能量）
            if (effect.hasFlag("havoc") && workingDrawIdx < workingDraw.size()) {
                HandEntry top = workingDraw.get(workingDrawIdx);
                if (top.effect != null) {
                    havocDamage += top.effect.damageEqualsBlock ? 0 : top.effect.damage;
                    havocHits += Math.max(1, top.effect.hits);
                    havocBlock += top.effect.block;
                }
            }
            int spentEnergy = actualCost;
            handLeft = Math.max(0, handLeft - 1);
            int prevCardKind = lastCardKind;
            int curCardKind = isAttackCard ? 1 : (effect.skill ? 2 : 3);
            lastCardKind = curCardKind;
            int attacksBeforeThis = attacksPlayedThisTurn;
            if (isAttackCard) {
                attacksPlayedThisTurn++;
            }
            // 回响形态 / 爆发 / 增幅 / 复制药水 决定本张牌是否触发两次
            int cardRepeats = 1;
            int echoForm = power(playerPowers, PowerIds.ECHO_FORM);
            if (echoForm > 0 && cardsPlayedThisTurn <= echoForm) {
                cardRepeats = 2;
            } else if (effect.skill && power(playerPowers, PowerIds.BURST) > 0) {
                cardRepeats = 2;
                decrementPower(playerPowers, PowerIds.BURST);
            } else if (curCardKind == 3 && power(playerPowers, PowerIds.AMPLIFY) > 0) {
                cardRepeats = 2;
                decrementPower(playerPowers, PowerIds.AMPLIFY);
            } else if (power(playerPowers, PowerIds.DUPLICATION) > 0) {
                cardRepeats = 2;
                decrementPower(playerPowers, PowerIds.DUPLICATION);
            }
            // 余像（After Image）：每打一张牌获得格挡；凌迟（A Thousand Cuts）：每打一张牌全体扣血
            int afterImage = power(playerPowers, PowerIds.AFTER_IMAGE);
            if (afterImage > 0) {
                int[] bH = new int[] { block };
                dealt += onBlockGained(afterImage, bH, hp, enemyBlock, enemyPowers, playerPowers);
                block = bH[0];
            }
            int thousandCuts = power(playerPowers, PowerIds.THOUSAND_CUTS);
            if (thousandCuts > 0) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, thousandCuts);
                    }
                }
            }
            // 勒脖（Choked）：每打一张牌，有该状态的目标直接失血
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    int choked = power(enemyPowers[i], PowerIds.CHOKE);
                    if (choked > 0) {
                        int cDmg = power(enemyPowers[i], PowerIds.INTANGIBLE) > 0 ? 1 : choked;
                        int appliedC = applyEnemyHpLoss(hp, enemyPowers, i, cDmg);
                        dealt += appliedC;
                    }
                }
            }
            // 两仪（Duality / Yang）：每打一张攻击牌获得 1 点临时敏捷
            if (isAttackCard && ctx.relics.duality) {
                addPower(playerPowers, PowerIds.DEXTERITY, 1);
                addPower(playerPowers, PowerIds.LOSE_DEXTERITY, 1);
            }
            // 风暴（Storm）与散热片（Heatsinks）：打出能力牌时触发
            if (curCardKind == 3) {
                int stormAmt = power(playerPowers, PowerIds.STORM);
                if (stormAmt > 0 && orbs.maxOrbs > 0) {
                    int[] bH = new int[] { block };
                    int[] eH = new int[] { energy };
                    for (int si = 0; si < stormAmt && !allDead(hp); si++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_LIGHTNING, 0, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    block = bH[0];
                    energy = eH[0];
                }
                int hsAmt = power(playerPowers, PowerIds.HEATSINK);
                if (hsAmt > 0 && !blockMoreDraw) {
                    midTurnDraw += hsAmt;
                }
            }

            boolean penNibProc = false;

            // Rampage：本次伤害先加上历史累积，然后再涨
            if (effect.flag("rampage") > 0) {
                rampageBonus += effect.flag("rampage");
            }
            // Double Tap：叠加本回合双发次数（基础 +1 / 升级 +2）
            int dtGain = effect.flag("doubleTap");
            if (dtGain > 0) {
                doubleTapCharges += dtGain;
            }
            // Berserk：打出时一次性给自己上易伤（可被人工制品抵消），而非每回合末重复叠加
            int selfVuln = effect.flag("selfVuln");
            if (selfVuln > 0) {
                applyDebuff(playerPowers, PowerIds.VULNERABLE, selfVuln);
            }
            // 塞牌/复制：本回合结束后进抽牌堆
            addWound += effect.flag("addWound");
            addDazed += effect.flag("addDazed");
            addBurn += effect.flag("addBurn");
            addCopy += effect.flag("addCopy");
            if (effect.draw > 0 && !blockMoreDraw) {
                midTurnDraw += effect.draw;
            }
            if (effect.hasFlag("noExtraDraw")) {
                blockMoreDraw = true;
            }
            // Armaments：升级 1 张或全部
            if (effect.hasFlag("upgradeAll")) {
                upgradeAllCards = true;
            } else if (effect.hasFlag("upgradeOne")) {
                upgradeOneCard = true;
            }
            // 消耗手牌里剩余的非攻击牌 / 消耗一张（只计尚未打出且尚未消耗的牌）
            int exhaustedNonAttacksNow = 0;
            if (effect.hasFlag("exhaustNonAttack") || effect.hasFlag("exhaustOne")) {
                int marked = 0;
                for (int i = 0; i < turnHand.size(); i++) {
                    if (i == action.handIndex || playedSoFarMask[i] || forcedExhaust[i]) {
                        continue;
                    }
                    HandEntry other = turnHand.get(i);
                    if (effect.hasFlag("exhaustNonAttack")
                            && other.effect != null && other.effect.flag("attack") != 0) {
                        continue;
                    }
                    forcedExhaust[i] = true;
                    marked++;
                    if ("Sentinel".equals(other.id)) {
                        energy += 2;   // Sentinel：被消耗时获得能量
                    }
                    if (effect.hasFlag("exhaustOne")) {
                        break;
                    }
                }
                exhaustedNonAttacksNow = marked;
                if (marked > 0) {
                    int fop = power(playerPowers, PowerIds.FEEL_NO_PAIN);
                    if (fop > 0) {
                        block += fop * marked;
                    }
                    int de = power(playerPowers, PowerIds.DARK_EMBRACE);
                    if (de > 0 && !blockMoreDraw) {
                        midTurnDraw += de * marked;
                    }
                    if (ctx.relics.charonsAshes) {
                        for (int e = 0; e < hp.length; e++) {
                            if (hp[e] > 0) {
                                dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, e, 3 * marked);
                            }
                        }
                    }
                }
            }
            if (effect.flag("attack") != 0) {
                atkCount++;
                attackedThisTurn = true;
                if (power(playerPowers, PowerIds.PEN_NIB) > 0) {
                    setPower(playerPowers, PowerIds.PEN_NIB, 0);
                    penNibCount = 0;
                    penNibProc = true;
                } else if (ctx.relics.penNib) {
                    penNibCount++;
                    if (penNibCount >= 10) {
                        penNibCount = 0;
                        penNibProc = true;
                    }
                }
                if (ctx.relics.nunchaku) {
                    nunchakuCount++;
                    if (nunchakuCount % 10 == 0) {
                        energy += 1;
                    }
                }
                if (ctx.relics.ornamentalFan) {
                    fanCount++;
                    if (fanCount % 3 == 0) {
                        block += 4;
                    }
                }
                if (ctx.relics.kunai) {
                    kunaiCount++;
                    if (kunaiCount % 3 == 0) {
                        addPower(playerPowers, PowerIds.DEXTERITY, 1);
                    }
                }
                if (ctx.relics.shuriken) {
                    shurikenCount++;
                    if (shurikenCount % 3 == 0) {
                        addPower(playerPowers, PowerIds.STRENGTH, 1);
                    }
                }
            } else if (effect.skill) {
                skillCount++;
                // 地精大块头激怒（Anger）：玩家打出技能牌时，存活的激怒敌人立即获得对应层数力量
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        int enrage = power(enemyPowers[i], PowerIds.ENRAGE);
                        if (enrage > 0) {
                            addPower(enemyPowers[i], PowerIds.STRENGTH, enrage);
                        }
                    }
                }
                if (ctx.relics.letterOpener) {
                    letterOpenerCount++;
                    if (letterOpenerCount % 3 == 0) {
                        for (int i = 0; i < hp.length; i++) {
                            if (hp[i] > 0) {
                                dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, 5);
                            }
                        }
                    }
                }
            }
            Action recorded = Action.card(action.id, spentEnergy, target, action.handIndex, effect);
            step.actions.add(recorded);
            if (ctx.relics.inkBottle) {
                inkBottleCount++;
                if (inkBottleCount >= 10) {
                    inkBottleCount = 0;
                    if (!blockMoreDraw) { midTurnDraw += 1; }
                }
            }
            if (recorded.visualKind == VisualKind.ATTACK) {
                playedAttackThisTurn = true;
            } else if (recorded.visualKind == VisualKind.POWER) {
                playedPowerThisTurn = true;
            } else {
                playedSkillThisTurn = true;
            }
            if (ctx.relics.orangePellets && playedAttackThisTurn && playedSkillThisTurn && playedPowerThisTurn) {
                clearPlayerDebuffs(playerPowers);
            }
            if (ctx.relics.birdFacedUrn && recorded.visualKind == VisualKind.POWER && playerHp > 0) {
                int urnHeal = ctx.relics.magicFlower ? 3 : 2;
                int appliedHeal = Math.min(urnHeal, Math.max(0, ctx.playerMaxHp - playerHp));
                playerHp += appliedHeal;
                combatHeal += appliedHeal;
            }
            boolean[] aliveBefore = snapshotAlive(hp);
            energy -= spentEnergy;
            energy += effect.energyGain;
            int cardHeal = effect.flag("heal");
            if (cardHeal > 0 && playerHp > 0) {
                int effHeal = ctx.relics.magicFlower ? (cardHeal * 3) / 2 : cardHeal;
                int appliedHeal = Math.min(effHeal, Math.max(0, ctx.playerMaxHp - playerHp));
                playerHp += appliedHeal;
                combatHeal += appliedHeal;
            }

            if (effect.selfDamage > 0) {
                int loss = effect.selfDamage;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && loss > 1) {
                    loss = 1;
                }
                if (ctx.relics.tungstenRod && loss > 0) {
                    loss -= 1;
                }
                int applied = Math.min(playerHp, loss);
                playerHp -= applied;
                taken += applied;
                if (applied > 0) {
                    if (ctx.relics.selfFormingClay) {
                        nextTurnBonusBlock += 3;
                    }
                    if (ctx.relics.redSkull && !redSkullActive && playerHp > 0 && playerHp <= ctx.playerMaxHp / 2) {
                        redSkullActive = true;
                        addPower(playerPowers, PowerIds.STRENGTH, 3);
                    }
                }
                if (applied > 0) {
                    int rupture = power(playerPowers, PowerIds.RUPTURE);
                    if (rupture > 0) {
                        addPower(playerPowers, PowerIds.STRENGTH, rupture);
                    }
                    if (ctx.relics.centennialPuzzle && !centennialUsed) {
                        centennialUsed = true;
                        if (!blockMoreDraw) { midTurnDraw += 3; }
                    }
                    if (ctx.relics.runicCube && !blockMoreDraw) {
                        midTurnDraw += 1;   // Runic Cube：失去生命抽 1
                    }
                }
                if (playerHp <= 0) {
                    break;
                }
            }

            int effBaseBlock = effect.block;
            if (handEntry != null && handEntry.liveBaseBlock > 0
                    && ("Genetic Algorithm".equals(action.id) || "Steam".equals(action.id)
                            || "Stack".equals(action.id) || "Perseverance".equals(action.id))) {
                effBaseBlock = handEntry.liveBaseBlock;
            }
            if (effect.hasFlag("stack") && (handEntry == null || handEntry.liveBaseBlock <= 0)) {
                effBaseBlock = effect.block + playedSoFar.size();
            }
            if (effect.hasFlag("spiritShield")) {
                effBaseBlock = effect.flag("spiritShield") * Math.max(0, handLeft);
            }
            boolean autoShieldBlocked = effect.hasFlag("autoShields") && block > 0;
            if (effBaseBlock > 0 && !autoShieldBlocked) {
                int[] bH = new int[] { block };
                if (effect.hasFlag("blockPerNonAttack")) {
                    for (int r = 0; r < cardRepeats; r++) {
                        for (int k = 0; k < exhaustedNonAttacksNow; k++) {
                            dealt += onBlockGained(computeCardBlock(effBaseBlock, playerPowers, ctx.relics),
                                    bH, hp, enemyBlock, enemyPowers, playerPowers);
                        }
                    }
                } else if (effect.hasFlag("reinforcedBody")) {
                    int xTimes = spentEnergy + (ctx.relics.chemicalX ? 2 : 0);
                    for (int r = 0; r < cardRepeats; r++) {
                        for (int k = 0; k < xTimes; k++) {
                            dealt += onBlockGained(computeCardBlock(effBaseBlock, playerPowers, ctx.relics),
                                    bH, hp, enemyBlock, enemyPowers, playerPowers);
                        }
                    }
                } else {
                    for (int r = 0; r < cardRepeats; r++) {
                        dealt += onBlockGained(computeCardBlock(effBaseBlock, playerPowers, ctx.relics),
                                bH, hp, enemyBlock, enemyPowers, playerPowers);
                        if (effect.hasFlag("haltExtra") && stanceHolder[0] == ClassMechanics.STANCE_WRATH) {
                            dealt += onBlockGained(computeCardBlock(effect.flag("haltExtra"), playerPowers, ctx.relics),
                                    bH, hp, enemyBlock, enemyPowers, playerPowers);
                        }
                    }
                }
                block = bH[0];
            }
            if (effect.doubleBlock) {
                block *= 2;
            }
            // Havoc：抽牌堆顶那张牌的伤害/格挡直接结算
            if (havocHits > 0 && havocDamage > 0) {
                int havocPerHit = havocDamage;
                for (int h = 0; h < havocHits; h++) {
                    int havocTarget = -1;
                    for (int i = 0; i < hp.length; i++) {
                        if (hp[i] > 0 && (havocTarget < 0 || hp[i] < hp[havocTarget])) {
                            havocTarget = i;
                        }
                    }
                    if (havocTarget < 0) {
                        break;
                    }
                    dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, havocTarget,
                            havocPerHit);
                }
                havocHits = 0;
            }
            if (havocBlock > 0) {
                block += computeCardBlock(havocBlock, playerPowers, ctx.relics);
                havocBlock = 0;
            }

            // Beat of Death：每打出一张牌失去生命（无视格挡）
            int beatOfDeath = 0;
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    beatOfDeath += power(enemyPowers[i], PowerIds.BEAT_OF_DEATH);
                }
            }
            if (beatOfDeath > 0 && playerHp > 0) {
                int loss = beatOfDeath;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && loss > 1) {
                    loss = 1;
                }
                if (ctx.relics.tungstenRod && loss > 0) {
                    loss -= 1;
                }
                int applied = Math.min(playerHp, loss);
                playerHp -= applied;
                taken += applied;
                if (playerHp <= 0) {
                    break;
                }
            }

            if (effect.strengthGain != 0) {
                addPower(playerPowers, PowerIds.STRENGTH, effect.strengthGain);
                if (effect.tempStrength) {
                    addPower(playerPowers, PowerIds.LOSE_STRENGTH, effect.strengthGain);
                }
            }
            if (effect.metallicizeGain > 0) {
                addPower(playerPowers, PowerIds.METALLICIZE, effect.metallicizeGain);
            }
            if (effect.barricade) {
                setPower(playerPowers, PowerIds.BARRICADE, 1);
            }
            if (effect.flameBarrier > 0) {
                addPower(playerPowers, PowerIds.FLAME_BARRIER, effect.flameBarrier);
            }

            // 能力牌：真正把能力挂到玩家能力表上（回合钩子随后会让它生效）
            if (!effect.powers.isEmpty()) {
                for (Map.Entry<String, Integer> granted : effect.powers.entrySet()) {
                    addPower(playerPowers, PowerIds.normalize(granted.getKey()), granted.getValue());
                }
            }
            // Limit Break：当前力量翻倍
            if (effect.doubleStrength) {
                int cur = power(playerPowers, PowerIds.STRENGTH);
                if (cur > 0) {
                    setPower(playerPowers, PowerIds.STRENGTH, cur * 2);
                }
            }
            // Rage：本回合每次攻击获得格挡（回合末清零）
            if (effect.rageAmount > 0) {
                addPower(playerPowers, PowerIds.RAGE, effect.rageAmount);
            }
            // Spot Weakness：目标有攻击意图时获得力量
            if (effect.spotWeaknessAmount > 0 && target >= 0 && target < hp.length
                    && base.enemyIntentBase[target] > 0) {
                addPower(playerPowers, PowerIds.STRENGTH, effect.spotWeaknessAmount);
            }
            // Dropkick：目标处于易伤时 +1 能量并抽 1 张
            if (effect.dropkick && target >= 0 && target < hp.length && hp[target] > 0
                    && power(enemyPowers[target], PowerIds.VULNERABLE) > 0) {
                energy += 1;
                if (!blockMoreDraw) { midTurnDraw += 1; }
            }
            // Charon's Ashes：每次消耗牌对全体造成 3 点伤害
            if (ctx.relics.charonsAshes && (effect.exhaust
                    || (effect.skill && power(playerPowers, PowerIds.CORRUPTION) > 0))) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, 3);
                    }
                }
            }
            // Feel No Pain：消耗一张牌就获得格挡
            int feelNoPain = power(playerPowers, PowerIds.FEEL_NO_PAIN);
            boolean consumed = effect.exhaust
                    || (effect.skill && power(playerPowers, PowerIds.CORRUPTION) > 0);
            if (feelNoPain > 0 && consumed) {
                block += feelNoPain;
                dealt += juggernautDamage(hp, enemyBlock, enemyPowers, playerPowers);
            }
            // Dark Embrace：每次消耗牌抽 1
            if (consumed && !blockMoreDraw && power(playerPowers, PowerIds.DARK_EMBRACE) > 0) {
                midTurnDraw += power(playerPowers, PowerIds.DARK_EMBRACE);
            }
            // C3（缺陷 K）：Medical Kit 消耗状态/诅咒牌记账
            if (effect.hasFlag("medicalKitStatus")) {
                statusExhausted++;
            }
            // C4（P8）：Infernal Blade 由 cardRandomRng 确定性生成 0 费攻击牌（立即可打并进入牌堆循环）
            if (effect.hasFlag("infernalBlade") && cardCursor != null && ctx.hasCardPools && playerHp > 0 && !allDead(hp)) {
                String genAtk = CardGenReplay.generate(cardCursor, "ATTACK", ctx.commonPool, ctx.uncommonPool, ctx.rarePool);
                if (genAtk != null) {
                    step.generatedCards.add(genAtk);
                    if (ctx.diag != null) {
                        ctx.diag.append("    CARDGEN src=cardRng certain=true generated=").append(genAtk).append('\n');
                    }
                    int[] bH = new int[] { block };
                    int[] eH = new int[] { energy };
                    dealt += applyFreeGeneratedCard(genAtk, hp, enemyBlock, enemyPowers,
                            playerPowers, stanceHolder[0], bH, eH, miscCursor, ctx);
                    block = bH[0];
                    energy = eH[0];
                    CardEffects.Effect ge = resolveEffect(genAtk, 0);
                    if (ge == null || !ge.exhaust) {
                        generatedToDiscard.add(drawEntry(genAtk, null, 0));
                    }
                }
            }
            // C4（P8）：Dead Branch 消耗牌时由 cardRandomRng 确定性生成新牌进入牌堆循环
            if (consumed && ctx.relics.deadBranch && cardCursor != null && ctx.hasCardPools) {
                String dbGen = CardGenReplay.generate(cardCursor, null, ctx.commonPool, ctx.uncommonPool, ctx.rarePool);
                if (dbGen != null) {
                    step.generatedCards.add(dbGen);
                    if (ctx.diag != null) {
                        ctx.diag.append("    CARDGEN src=cardRng certain=true generated=").append(dbGen).append('\n');
                    }
                    generatedToDiscard.add(drawEntry(dbGen, null, 0));
                }
            }

            if (effect.dealsAttackDamage() || effect.hasFlag("blizzard")) {
                int rageBlock = power(playerPowers, PowerIds.RAGE);
                if (rageBlock > 0) {
                    int[] bH = new int[] { block };
                    dealt += onBlockGained(rageBlock, bH, hp, enemyBlock, enemyPowers, playerPowers);
                    block = bH[0];
                }
                int baseDmg = effect.damageEqualsBlock ? block : effect.damage;
                if (handEntry != null && handEntry.liveBaseDamage >= 0
                        && ("Blizzard".equals(action.id) || "Brilliance".equals(action.id)
                                || "WindmillStrike".equals(action.id) || "Expunger".equals(action.id))) {
                    baseDmg = handEntry.liveBaseDamage;
                }
                if (effect.hasFlag("blizzard") && (handEntry == null || handEntry.liveBaseDamage < 0)) {
                    baseDmg = effect.flag("blizzard") * channeledCounters[0];
                }
                if (effect.hasFlag("brilliance") && (handEntry == null || handEntry.liveBaseDamage < 0)) {
                    baseDmg += mantraTotalHolder[0];
                }
                if (effect.flag("claw") > 0) {
                    baseDmg += clawBonus;
                    clawBonus += effect.flag("claw");
                }
                if (effect.flag("rampage") > 0) {
                    baseDmg += rampageBonus - effect.flag("rampage");
                }
                int hits = effect.xCost
                        ? spentEnergy + (ctx.relics.chemicalX ? 2 : 0)
                        : Math.max(1, effect.hits);
                if (effect.hasFlag("hitsFromHand")) {
                    hits = Math.max(1, handLeft);
                }
                if (effect.hasFlag("finisher")) {
                    hits = attacksBeforeThis;
                }
                if (effect.hasFlag("flechettes")) {
                    int skillsInHand = 0;
                    for (int hi = 0; hi < turnHand.size(); hi++) {
                        if (!playedSoFarMask[hi] && !forcedExhaust[hi]) {
                            HandEntry he = turnHand.get(hi);
                            if (he.effect != null && he.effect.skill) {
                                skillsInHand++;
                            }
                        }
                    }
                    hits = skillsInHand;
                }
                if (effect.hasFlag("barrage")) {
                    hits = orbs.count;
                }
                if (effect.hasFlag("bowlingBash")) {
                    hits = countAlive(hp);
                }
                if (effect.hasFlag("thunderStrike")) {
                    hits = Math.max(0, channeledCounters[1]);
                }
                if (effect.hasFlag("bane") && target >= 0 && target < hp.length && hp[target] > 0
                        && power(enemyPowers[target], PowerIds.POISON) > 0) {
                    hits *= 2;
                }
                if (cardRepeats > 1) {
                    hits *= cardRepeats;
                }
                if (doubleTapCharges > 0 && !effect.hasFlag("doubleTap")) {
                    hits *= 2;
                    doubleTapCharges--;
                }
                if (ctx.relics.necronomicon && !necronomiconUsed && spentEnergy >= 2) {
                    hits *= 2;   // 死灵之书：每回合第一张 ≥2 费攻击打两次
                    necronomiconUsed = true;
                }
                // Perfected Strike：整副牌里每张 "Strike" 都加伤害
                if (effect.flag("perStrike") > 0) {
                    baseDmg += effect.flag("perStrike") * ctx.strikeCount;
                }
                // Melter：攻击前移除目标全部格挡
                if (effect.hasFlag("melter") && target >= 0 && target < hp.length && hp[target] > 0) {
                    enemyBlock[target] = 0;
                }
                boolean sunderTargetWasAlive = effect.hasFlag("sunder") && target >= 0 && target < hp.length && hp[target] > 0;
                if (hits > 0 && (baseDmg > 0 || effect.damageEqualsBlock || power(playerPowers, PowerIds.STRENGTH) > 0)) {
                    int[] blockHolder = new int[] { block };
                    boolean[] redSkullHolder = new boolean[] { redSkullActive };
                    int[] clayHolder = new int[] { nextTurnBonusBlock };
                    selfDmgOut[0] = playerHp;
                    selfDmgOut[1] = 0;

                    if (isRandomTargetAttack(action.id) && miscCursor != null) {
                        // C5（P9）：Sword Boomerang 等随机目标攻击改由 miscRng.random(存活敌人下标) 逐段确定性重放
                        for (int h = 0; h < hits && selfDmgOut[0] > 0; h++) {
                            int rTarget = CardGenReplay.pickRandomAliveEnemy(miscCursor, hp);
                            if (rTarget < 0) {
                                break;
                            }
                            int hpLost = applyPlayerAttack(
                                    hp, enemyBlock, enemyPowers, rTarget,
                                    baseDmg, 1, effect, action.id,
                                    playerPowers, stanceHolder[0], spentEnergy,
                                    blockHolder, selfDmgOut,
                                    redSkullHolder, clayHolder, penNibProc, ctx);
                            dealt += hpLost;
                            if (effect.lifesteal && hpLost > 0 && selfDmgOut[0] > 0) {
                                int beforeLs = selfDmgOut[0];
                                selfDmgOut[0] = Math.min(ctx.playerMaxHp, selfDmgOut[0] + hpLost);
                                combatHeal += (selfDmgOut[0] - beforeLs);
                            }
                        }
                    } else if (effect.allEnemies) {
                        for (int i = 0; i < hp.length; i++) {
                            if (hp[i] > 0 && selfDmgOut[0] > 0) {
                                int hpLost = applyPlayerAttack(
                                        hp, enemyBlock, enemyPowers, i,
                                        baseDmg, hits, effect, action.id,
                                        playerPowers, stanceHolder[0], spentEnergy,
                                        blockHolder, selfDmgOut,
                                        redSkullHolder, clayHolder, penNibProc, ctx);
                                dealt += hpLost;
                                if (effect.lifesteal && hpLost > 0 && selfDmgOut[0] > 0) {
                                    int beforeLs = selfDmgOut[0];
                                    selfDmgOut[0] = Math.min(ctx.playerMaxHp, selfDmgOut[0] + hpLost);
                                    combatHeal += (selfDmgOut[0] - beforeLs);
                                }
                            }
                        }
                    } else if (target >= 0 && hp[target] > 0) {
                        int hpLost = applyPlayerAttack(
                                hp, enemyBlock, enemyPowers, target,
                                baseDmg, hits, effect, action.id,
                                playerPowers, stanceHolder[0], spentEnergy,
                                blockHolder, selfDmgOut,
                                redSkullHolder, clayHolder, penNibProc, ctx);
                        dealt += hpLost;
                        if (effect.lifesteal && hpLost > 0 && selfDmgOut[0] > 0) {
                            int beforeLs = selfDmgOut[0];
                            selfDmgOut[0] = Math.min(ctx.playerMaxHp, selfDmgOut[0] + hpLost);
                            combatHeal += (selfDmgOut[0] - beforeLs);
                        }
                        if (effect.hasFlag("wallop") && hpLost > 0) {
                            dealt += onBlockGained(hpLost, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
                        }
                    }

                    block = blockHolder[0];
                    playerHp = selfDmgOut[0];
                    taken += selfDmgOut[1];
                    redSkullActive = redSkullHolder[0];
                    nextTurnBonusBlock = clayHolder[0];
                    if (sunderTargetWasAlive && hp[target] <= 0) {
                        energy += 3;
                    }
                    if (playerHp <= 0) {
                        dealt += handleEnemyDeaths(aliveBefore, hp, enemyBlock, enemyPowers, ctx);
                        recordKills(aliveBefore, hp, base.enemyLabels, recorded.kills);
                        break;
                    }
                }
            }

            if (effect.vulnerable > 0) {
                applyDebuffToTargets(hp, enemyPowers, effect.allEnemies, target,
                        PowerIds.VULNERABLE, effect.vulnerable);
                if (ctx.relics.championBelt) {
                    applyDebuffToTargets(hp, enemyPowers, effect.allEnemies, target,
                            PowerIds.WEAK, 1);
                }
            }
            if (effect.weak > 0) {
                applyDebuffToTargets(hp, enemyPowers, effect.allEnemies, target,
                        PowerIds.WEAK, effect.weak);
            }
            if (effect.enemyStrengthDelta < 0) {
                applyDebuffToTargets(hp, enemyPowers, effect.allEnemies, target,
                        PowerIds.STRENGTH, effect.enemyStrengthDelta);
            }
            if (effect.poison > 0) {
                for (int r = 0; r < cardRepeats; r++) {
                    int pAmt = effect.poison + (ctx.relics.snakeSkull ? 1 : 0);
                    applyDebuffToTargets(hp, enemyPowers, effect.allEnemies, target,
                            PowerIds.POISON, pAmt);
                }
            }
            // ======== 静默猎手 / 故障机器人 / 观者专属卡牌机制结算 ========
            // 1) 静默猎手：催化剂 / 尸爆 / 勒脖 / 模糊 / 翻滚 / 蓄能 / 尖啸 / 萎靡 / 小刀 / 弃牌 / 子弹时间 / 爆发
            int catMult = effect.flag("catalyst");
            if (catMult > 1 && target >= 0 && target < hp.length && hp[target] > 0) {
                for (int r = 0; r < cardRepeats; r++) {
                    int curP = power(enemyPowers[target], PowerIds.POISON);
                    if (curP > 0) {
                        setPower(enemyPowers[target], PowerIds.POISON, curP * catMult);
                    }
                }
            }
            if (effect.hasFlag("corpseExplosion") && target >= 0 && target < hp.length && hp[target] > 0) {
                applyDebuff(enemyPowers[target], PowerIds.CORPSE_EXPLOSION, cardRepeats);
            }
            if (effect.flag("choke") > 0 && target >= 0 && target < hp.length && hp[target] > 0) {
                applyDebuff(enemyPowers[target], PowerIds.CHOKE, effect.flag("choke"));
            }
            if (effect.hasFlag("blur")) {
                addPower(playerPowers, PowerIds.BLUR, cardRepeats);
            }
            if (effect.flag("nextTurnBlock") > 0) {
                int ntb = computeCardBlock(effect.flag("nextTurnBlock"), playerPowers, ctx.relics);
                addPower(playerPowers, PowerIds.NEXT_TURN_BLOCK, ntb * cardRepeats);
            }
            if (effect.flag("nextTurnEnergy") > 0) {
                addPower(playerPowers, PowerIds.ENERGIZED, effect.flag("nextTurnEnergy") * cardRepeats);
            }
            if (effect.flag("nextTurnDraw") > 0) {
                addPower(playerPowers, PowerIds.DRAW_CARD_NEXT_TURN, effect.flag("nextTurnDraw") * cardRepeats);
            }
            if (effect.flag("doppelganger") > 0) {
                int dg = spentEnergy + (ctx.relics.chemicalX ? 2 : 0) + (effect.flag("doppelganger") == 2 ? 1 : 0);
                if (dg > 0) {
                    addPower(playerPowers, PowerIds.ENERGIZED, dg * cardRepeats);
                    addPower(playerPowers, PowerIds.DRAW_CARD_NEXT_TURN, dg * cardRepeats);
                }
            }
            if (effect.hasFlag("phantasmal")) {
                addPower(playerPowers, PowerIds.PHANTASMAL, cardRepeats);
            }
            if (effect.flag("piercingWail") > 0) {
                int pw = effect.flag("piercingWail") * cardRepeats;
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        int artBefore = power(enemyPowers[i], PowerIds.ARTIFACT);
                        applyDebuff(enemyPowers[i], PowerIds.STRENGTH, -pw);
                        if (artBefore <= 0) {
                            addPower(enemyPowers[i], PowerIds.SHACKLED, pw);
                        }
                    }
                }
            }
            if (effect.flag("malaise") > 0 && target >= 0 && target < hp.length && hp[target] > 0) {
                int mv = spentEnergy + (ctx.relics.chemicalX ? 2 : 0) + (effect.flag("malaise") == 2 ? 1 : 0);
                if (mv > 0) {
                    for (int r = 0; r < cardRepeats; r++) {
                        applyDebuff(enemyPowers[target], PowerIds.STRENGTH, -mv);
                        applyDebuff(enemyPowers[target], PowerIds.WEAK, mv);
                    }
                }
            }
            if (effect.hasFlag("heelHook") && target >= 0 && target < hp.length
                    && power(enemyPowers[target], PowerIds.WEAK) > 0) {
                energy += 1;
                if (!blockMoreDraw) { midTurnDraw += 1; }
            }
            if (effect.hasFlag("sneakyStrike") && discardedThisTurn) {
                energy += 2;
            }
            if (effect.hasFlag("bulletTime")) {
                bulletTimeActive = true;
                blockMoreDraw = true;
            }
            if (effect.flag("burst") > 0) {
                addPower(playerPowers, PowerIds.BURST, effect.flag("burst"));
            }
            int discardN = effect.flag("discard");
            if (effect.hasFlag("unload") || effect.hasFlag("stormOfSteel")) {
                int toDiscard = 0;
                for (int hi = 0; hi < turnHand.size(); hi++) {
                    if (!playedSoFarMask[hi] && !forcedExhaust[hi]) {
                        HandEntry he = turnHand.get(hi);
                        if (effect.hasFlag("unload") && he.effect != null && he.effect.flag("attack") != 0) {
                            continue;
                        }
                        playedSoFarMask[hi] = true;
                        toDiscard++;
                    }
                }
                if (toDiscard > 0) {
                    discardedThisTurn = true;
                    handLeft = Math.max(0, handLeft - toDiscard);
                    if (ctx.relics.toughBandages) {
                        int[] bH = new int[] { block };
                        dealt += onBlockGained(3 * toDiscard, bH, hp, enemyBlock, enemyPowers, playerPowers);
                        block = bH[0];
                    }
                    if (ctx.relics.tingsha) {
                        for (int td = 0; td < toDiscard; td++) {
                            int tTgt = lowestHpAlive(hp);
                            if (tTgt >= 0) {
                                dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, tTgt, 3);
                            }
                        }
                    }
                    if (effect.hasFlag("stormOfSteel") && playerHp > 0 && !allDead(hp)) {
                        int[] bH = new int[] { block };
                        int[] eH = new int[] { energy };
                        int[] dH = new int[] { midTurnDraw };
                        int[] hpAndTaken = new int[] { playerHp, 0 };
                        boolean[] rsH = new boolean[] { redSkullActive };
                        int[] clayH = new int[] { nextTurnBonusBlock };
                        int[] cnts = new int[] { atkCount, penNibCount, nunchakuCount, fanCount, kunaiCount, shurikenCount, attacksPlayedThisTurn };
                        dealt += fireGeneratedShivs(toDiscard, effect.flag("stormOfSteel") >= 2, -1,
                                hp, enemyBlock, enemyPowers, playerPowers, stanceHolder[0],
                                bH, eH, dH, blockMoreDraw, hpAndTaken, rsH, clayH, cnts, ctx);
                        block = bH[0]; energy = eH[0]; midTurnDraw = dH[0];
                        playerHp = hpAndTaken[0]; taken += hpAndTaken[1];
                        redSkullActive = rsH[0]; nextTurnBonusBlock = clayH[0];
                        atkCount = cnts[0]; penNibCount = cnts[1]; nunchakuCount = cnts[2];
                        fanCount = cnts[3]; kunaiCount = cnts[4]; shurikenCount = cnts[5];
                        attacksPlayedThisTurn = cnts[6];
                        attackedThisTurn = true;
                    }
                }
            } else if (discardN > 0) {
                int actualDisc = Math.min(discardN, Math.max(0, handLeft));
                if (actualDisc > 0) {
                    discardedThisTurn = true;
                    if (ctx.relics.toughBandages) {
                        int[] bH = new int[] { block };
                        dealt += onBlockGained(3 * actualDisc, bH, hp, enemyBlock, enemyPowers, playerPowers);
                        block = bH[0];
                    }
                    if (ctx.relics.tingsha) {
                        for (int td = 0; td < actualDisc; td++) {
                            int tTgt = lowestHpAlive(hp);
                            if (tTgt >= 0) {
                                dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, tTgt, 3);
                            }
                        }
                    }
                }
            }
            int shivsToAdd = effect.flag("addShivs") * cardRepeats;
            if (shivsToAdd > 0 && playerHp > 0 && !allDead(hp)) {
                int[] bH = new int[] { block };
                int[] eH = new int[] { energy };
                int[] dH = new int[] { midTurnDraw };
                int[] hpAndTaken = new int[] { playerHp, 0 };
                boolean[] rsH = new boolean[] { redSkullActive };
                int[] clayH = new int[] { nextTurnBonusBlock };
                int[] cnts = new int[] { atkCount, penNibCount, nunchakuCount, fanCount, kunaiCount, shurikenCount, attacksPlayedThisTurn };
                dealt += fireGeneratedShivs(shivsToAdd, false, -1, hp, enemyBlock, enemyPowers,
                        playerPowers, stanceHolder[0], bH, eH, dH, blockMoreDraw, hpAndTaken, rsH, clayH, cnts, ctx);
                block = bH[0]; energy = eH[0]; midTurnDraw = dH[0];
                playerHp = hpAndTaken[0]; taken += hpAndTaken[1];
                redSkullActive = rsH[0]; nextTurnBonusBlock = clayH[0];
                atkCount = cnts[0]; penNibCount = cnts[1]; nunchakuCount = cnts[2];
                fanCount = cnts[3]; kunaiCount = cnts[4]; shurikenCount = cnts[5];
                attacksPlayedThisTurn = cnts[6];
                attackedThisTurn = true;
            }

            // 2) 故障机器人：专注 / 球槽 / 生成与激发充能球 / 分裂 / 递归 / 倍能 / 聚合 / 重编程 / 锁定 / 弱点扫描
            if (effect.flag("focus") != 0) {
                addPower(playerPowers, PowerIds.FOCUS, effect.flag("focus") * cardRepeats);
            }
            if (effect.flag("orbSlots") != 0) {
                orbs.addSlots(effect.flag("orbSlots") * cardRepeats);
            }
            if (effect.flag("reprogram") > 0) {
                int rv = effect.flag("reprogram") * cardRepeats;
                addPower(playerPowers, PowerIds.FOCUS, -rv);
                addPower(playerPowers, PowerIds.STRENGTH, rv);
                addPower(playerPowers, PowerIds.DEXTERITY, rv);
            }
            if (effect.flag("amplify") > 0) {
                addPower(playerPowers, PowerIds.AMPLIFY, effect.flag("amplify"));
            }
            if (effect.hasFlag("doubleEnergy")) {
                for (int r = 0; r < cardRepeats; r++) {
                    energy = Math.max(0, energy * 2);
                }
            }
            if (effect.flag("aggregate") > 0) {
                int div = effect.flag("aggregate");
                int drawRem = Math.max(0, workingDraw.size() - workingDrawIdx);
                energy += (drawRem / div) * cardRepeats;
            }
            if (effect.flag("ftl") > 0 && cardsPlayedThisTurn <= effect.flag("ftl") && !blockMoreDraw) {
                midTurnDraw += 1;
            }
            if (effect.flag("lockon") > 0 && target >= 0 && target < hp.length && hp[target] > 0) {
                applyDebuff(enemyPowers[target], PowerIds.LOCK_ON, effect.flag("lockon") * cardRepeats);
            }
            if (effect.flag("goForTheEyes") > 0 && target >= 0 && target < hp.length && hp[target] > 0
                    && base.enemyIntentBase[target] > 0) {
                applyDebuff(enemyPowers[target], PowerIds.WEAK, effect.flag("goForTheEyes") * cardRepeats);
            }
            if (effect.hasFlag("compileDriver") && !blockMoreDraw) {
                midTurnDraw += orbs.uniqueTypes();
            }
            if (effect.hasFlag("addVoid")) {
                addVoidDraw += cardRepeats;
            }
            {
                int[] bH = new int[] { block };
                int[] eH = new int[] { energy };
                for (int r = 0; r < cardRepeats && !allDead(hp); r++) {
                    for (int k = 0; k < effect.flag("channelL") && !allDead(hp); k++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_LIGHTNING, 0, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    for (int k = 0; k < effect.flag("channelF") && !allDead(hp); k++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_FROST, 0, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    for (int k = 0; k < effect.flag("channelD") && !allDead(hp); k++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_DARK, 6, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    if (effect.hasFlag("triggerDarkPassive")) {
                        for (int oi = 0; oi < orbs.count; oi++) {
                            if (orbs.types[oi] == ClassMechanics.ORB_DARK) {
                                orbs.darkValues[oi] += Math.max(0, 6 + power(playerPowers, PowerIds.FOCUS));
                            }
                        }
                    }
                    for (int k = 0; k < effect.flag("channelP") && !allDead(hp); k++) {
                        dealt += channelOrb(orbs, ClassMechanics.ORB_PLASMA, 0, hp, enemyBlock, enemyPowers,
                                playerPowers, bH, eH, channeledCounters, ctx);
                    }
                    if (effect.hasFlag("chill")) {
                        int aliveN = countAlive(hp);
                        for (int k = 0; k < aliveN && !allDead(hp); k++) {
                            dealt += channelOrb(orbs, ClassMechanics.ORB_FROST, 0, hp, enemyBlock, enemyPowers,
                                    playerPowers, bH, eH, channeledCounters, ctx);
                        }
                    }
                    if (effect.flag("tempest") > 0) {
                        int xL = spentEnergy + (ctx.relics.chemicalX ? 2 : 0) + (effect.flag("tempest") == 2 ? 1 : 0);
                        for (int k = 0; k < xL && !allDead(hp); k++) {
                            dealt += channelOrb(orbs, ClassMechanics.ORB_LIGHTNING, 0, hp, enemyBlock, enemyPowers,
                                    playerPowers, bH, eH, channeledCounters, ctx);
                        }
                    }
                    int evTimes = effect.flag("evoke");
                    if (effect.flag("evokeX") > 0) {
                        evTimes = spentEnergy + (ctx.relics.chemicalX ? 2 : 0) + (effect.flag("evokeX") == 2 ? 1 : 0);
                    }
                    if (evTimes > 0 && orbs.count > 0) {
                        int t0 = orbs.types[0];
                        int d0 = orbs.darkValues[0];
                        for (int k = 0; k < evTimes && !allDead(hp); k++) {
                            if (k == evTimes - 1) {
                                int[] popped = new int[2];
                                orbs.popFirst(popped);
                            }
                            dealt += applyOrbEvoke(t0, d0, hp, enemyBlock, enemyPowers, playerPowers, bH, eH, ctx);
                        }
                    }
                    if (effect.hasFlag("recursion") && orbs.count > 0) {
                        int[] popped = new int[2];
                        if (orbs.popFirst(popped)) {
                            dealt += applyOrbEvoke(popped[0], popped[1], hp, enemyBlock, enemyPowers, playerPowers, bH, eH, ctx);
                            if (!allDead(hp)) {
                                orbs.push(popped[0], popped[1]);
                            }
                        }
                    }
                    if (effect.flag("fission") > 0 && orbs.count > 0) {
                        int nOrbs = orbs.count;
                        boolean evokeAll = effect.flag("fission") >= 2;
                        int[] popped = new int[2];
                        while (orbs.popFirst(popped)) {
                            if (evokeAll && !allDead(hp)) {
                                dealt += applyOrbEvoke(popped[0], popped[1], hp, enemyBlock, enemyPowers, playerPowers, bH, eH, ctx);
                            }
                        }
                        eH[0] += nOrbs;
                        if (!blockMoreDraw) {
                            midTurnDraw += nOrbs;
                        }
                    }
                }
                block = bH[0];
                energy = eH[0];
            }

            // 3) 观者：姿态切换 / 真言 / 亵渎 / 断食 / 停手 / 压力点 / 审判 / 预见涅槃 / 条件连招 / 衍生牌 / 腾跃
            {
                int[] eH = new int[] { energy };
                int[] bH = new int[] { block };
                int[] dH = new int[] { midTurnDraw };
                if (effect.flag("fasting") > 0) {
                    int fv = effect.flag("fasting") * cardRepeats;
                    addPower(playerPowers, PowerIds.STRENGTH, fv);
                    addPower(playerPowers, PowerIds.DEXTERITY, fv);
                    addPower(playerPowers, PowerIds.ENERGY_DOWN, cardRepeats);
                }
                if (effect.flag("blockReturn") > 0 && target >= 0 && target < hp.length && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.BLOCK_RETURN, effect.flag("blockReturn"));
                }
                if (effect.flag("crushJoints") > 0 && prevCardKind == 2 && target >= 0 && target < hp.length && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.VULNERABLE, effect.flag("crushJoints"));
                }
                if (effect.flag("sashWhip") > 0 && prevCardKind == 1 && target >= 0 && target < hp.length && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.WEAK, effect.flag("sashWhip"));
                }
                if (effect.hasFlag("followUp") && prevCardKind == 1) {
                    eH[0] += 1;
                }
                if (effect.flag("sanctity") > 0 && prevCardKind == 2 && !blockMoreDraw) {
                    dH[0] += effect.flag("sanctity");
                }
                if (effect.hasFlag("swivel")) {
                    addPower(playerPowers, PowerIds.FREE_ATTACK, cardRepeats);
                }
                if (effect.flag("vigor") > 0) {
                    addPower(playerPowers, PowerIds.VIGOR, effect.flag("vigor") * cardRepeats);
                }
                if (effect.flag("scry") > 0) {
                    int nirvana = power(playerPowers, PowerIds.NIRVANA);
                    if (nirvana > 0) {
                        dealt += onBlockGained(nirvana * effect.flag("scry") * cardRepeats,
                                bH, hp, enemyBlock, enemyPowers, playerPowers);
                    }
                }
                if (effect.hasFlag("scrawl") && !blockMoreDraw) {
                    dH[0] += Math.max(0, 10 - handLeft);
                }
                if (effect.flag("mark") > 0 && target >= 0 && target < hp.length && hp[target] > 0) {
                    for (int r = 0; r < cardRepeats && !allDead(hp); r++) {
                        if (hp[target] > 0) {
                            applyDebuff(enemyPowers[target], PowerIds.MARK, effect.flag("mark"));
                        }
                        for (int mi = 0; mi < hp.length; mi++) {
                            if (hp[mi] > 0) {
                                int mAmt = power(enemyPowers[mi], PowerIds.MARK);
                                if (mAmt > 0) {
                                    int mDmg = power(enemyPowers[mi], PowerIds.INTANGIBLE) > 0 ? 1 : mAmt;
                                    int appliedM = applyEnemyHpLoss(hp, enemyPowers, mi, mDmg);
                                    dealt += appliedM;
                                }
                            }
                        }
                    }
                }
                if (effect.flag("judgement") > 0 && target >= 0 && target < hp.length && hp[target] > 0
                        && hp[target] <= effect.flag("judgement")) {
                    dealt += hp[target];
                    hp[target] = 0;
                }
                int targetStance = effect.flag("stance");
                if (targetStance != 0) {
                    int ns = targetStance < 0 ? ClassMechanics.STANCE_NEUTRAL : targetStance;
                    dealt += enterStance(ns, stanceHolder, eH, bH, dH, blockMoreDraw,
                            hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                if (effect.hasFlag("fearNoEvil") && target >= 0 && target < hp.length && base.enemyIntentBase[target] > 0) {
                    dealt += enterStance(ClassMechanics.STANCE_CALM, stanceHolder, eH, bH, dH, blockMoreDraw,
                            hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                if (effect.flag("innerPeace") > 0) {
                    if (stanceHolder[0] == ClassMechanics.STANCE_CALM) {
                        if (!blockMoreDraw) { dH[0] += effect.flag("innerPeace") * cardRepeats; }
                    } else {
                        dealt += enterStance(ClassMechanics.STANCE_CALM, stanceHolder, eH, bH, dH, blockMoreDraw,
                                hp, enemyBlock, enemyPowers, playerPowers, ctx);
                    }
                }
                if (effect.flag("indignation") > 0) {
                    if (stanceHolder[0] == ClassMechanics.STANCE_WRATH) {
                        applyDebuffToTargets(hp, enemyPowers, true, -1, PowerIds.VULNERABLE,
                                effect.flag("indignation") * cardRepeats);
                    } else {
                        dealt += enterStance(ClassMechanics.STANCE_WRATH, stanceHolder, eH, bH, dH, blockMoreDraw,
                                hp, enemyBlock, enemyPowers, playerPowers, ctx);
                    }
                }
                if (effect.flag("mantra") > 0) {
                    dealt += gainMantra(effect.flag("mantra") * cardRepeats, mantraTotalHolder,
                            stanceHolder, eH, bH, dH, blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
                }
                if (effect.hasFlag("blasphemy")) {
                    dealt += enterStance(ClassMechanics.STANCE_DIVINITY, stanceHolder, eH, bH, dH, blockMoreDraw,
                            hp, enemyBlock, enemyPowers, playerPowers, ctx);
                    setPower(playerPowers, PowerIds.END_TURN_DEATH, 1);
                }
                if (effect.hasFlag("addSmite")) { addSmiteHand += cardRepeats; }
                if (effect.hasFlag("addSafety")) { addSafetyHand += cardRepeats; }
                if (effect.hasFlag("addInsight")) { addInsightDraw += cardRepeats; }
                if (effect.hasFlag("addThroughViolence")) { addThroughViolenceDraw += cardRepeats; }
                if (effect.hasFlag("addBeta")) { addBetaDraw += cardRepeats; }
                if (effect.hasFlag("addOmega")) { addOmegaDraw += cardRepeats; }
                energy = eH[0];
                block = bH[0];
                midTurnDraw = dH[0];
            }
            dealt += handleEnemyDeaths(aliveBefore, hp, enemyBlock, enemyPowers, ctx);
            recordKills(aliveBefore, hp, base.enemyLabels, recorded.kills);
            if (effect.hasFlag("vault")) {
                skipEnemyTurn = true;
                break;
            }
            if (effect.hasFlag("conclude")) {
                break;
            }
            if (ctx.relics.gremlinHorn && !recorded.kills.isEmpty()) {
                energy += recorded.kills.size();
                if (!blockMoreDraw) { midTurnDraw += recorded.kills.size(); }
            }
            // #1 回合内真抽牌展开：在当前牌进弃牌堆前先结算本次抽牌（符合 STS1 牌仍在 limbo 不可自洗规则）
            if (midTurnDraw > 0 && playerHp > 0 && !allDead(hp)) {
                int[] drawState = new int[] { workingDrawIdx, handLeft, block, energy, shuffleCount, sundialCount, dealt };
                drainMidTurnDraw(midTurnDraw, blockMoreDraw, turnHand, workingDraw, workingDiscard,
                        shuffleCursor, playerPowers, hp, enemyBlock, enemyPowers, drawState, ctx);
                workingDrawIdx = drawState[0];
                handLeft = drawState[1];
                block = drawState[2];
                energy = drawState[3];
                shuffleCount = drawState[4];
                sundialCount = drawState[5];
                dealt = drawState[6];
                midTurnDraw = 0;
            }
            // 当前牌结算完毕：进入消耗堆或弃牌堆（能力牌不进弃牌堆；供本回合后续抽牌洗牌时真实可重抽）
            if (handEntry != null && action.handIndex < turnHandCap && !sentToPile[action.handIndex]) {
                boolean cardExhaustsNow = handEntry.exhaust
                        || (effect.skill && power(playerPowers, PowerIds.CORRUPTION) > 0);
                if (cardExhaustsNow) {
                    exhaustPile.add(handEntry);
                } else if (curCardKind != 3) {
                    workingDiscard.add(handEntry);
                }
                sentToPile[action.handIndex] = true;
            }
            // Time Eater 12 牌计数（TimeWarpPower.onAfterUseCard）：满 12 张立刻加 2 力量并强制结束玩家回合
            if (timeWarpEnemy >= 0 && hp[timeWarpEnemy] > 0) {
                timeWarpCount++;
                if (timeWarpCount >= 12) {
                    timeWarpCount = 0;
                    enemyPowers[timeWarpEnemy].put(PowerIds.TIME_WARP, 0);
                    addPower(enemyPowers[timeWarpEnemy], PowerIds.STRENGTH, 2);
                    timeWarpTriggered = true;
                    if (actIdx + 1 < chosen.size()) {
                        return null;
                    }
                    break;
                } else {
                    enemyPowers[timeWarpEnemy].put(PowerIds.TIME_WARP, timeWarpCount);
                }
            }
        }

        int energyAfterActions = energy;
        int drawRemainingAfterActions = Math.max(0, workingDraw.size() - workingDrawIdx);

        boolean[] playedIndices = new boolean[turnHand.size()];
        for (Action action : chosen) {
            if (!action.potion && action.handIndex >= 0 && action.handIndex < playedIndices.length) {
                playedIndices[action.handIndex] = true;
            }
        }
        int remainingHandCount = 0;
        for (int i = 0; i < playedIndices.length; i++) {
            if (!playedIndices[i] && !(i < turnHandCap && forcedExhaust[i])) {
                remainingHandCount++;
            }
        }

        // 3. ON_TURN_END
        if (playerHp > 0 && !allDead(hp)) {
            // 灼伤（Burn）留在手牌中（含本回合中抽到的灼伤）：回合结束造成 2 点（升级 4 点）可格挡伤害
            for (int i = 0; i < turnHand.size(); i++) {
                if (playedIndices[i] || (i < turnHandCap && forcedExhaust[i]) || playerHp <= 0) {
                    continue;
                }
                HandEntry unplayed = turnHand.get(i);
                if ("Burn".equals(unplayed.id)) {
                    int burnDmg = unplayed.upgradeLevel > 0 ? 4 : 2;
                    if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && burnDmg > 1) {
                        burnDmg = 1;
                    }
                    int abs = Math.min(block, burnDmg);
                    block -= abs;
                    int unblk = burnDmg - abs;
                    if (ctx.relics.tungstenRod && unblk > 0) {
                        unblk -= 1;
                    }
                    int applied = Math.min(playerHp, unblk);
                    playerHp -= applied;
                    taken += applied;
                }
            }
            int loseStr = power(playerPowers, PowerIds.LOSE_STRENGTH);
            if (loseStr > 0) {
                addPower(playerPowers, PowerIds.STRENGTH, -loseStr);
                setPower(playerPowers, PowerIds.LOSE_STRENGTH, 0);
            }
            int loseDex = power(playerPowers, PowerIds.LOSE_DEXTERITY);
            if (loseDex > 0) {
                addPower(playerPowers, PowerIds.DEXTERITY, -loseDex);
                setPower(playerPowers, PowerIds.LOSE_DEXTERITY, 0);
            }
            int pRitual = power(playerPowers, PowerIds.RITUAL);
            if (pRitual > 0) {
                addPower(playerPowers, PowerIds.STRENGTH, pRitual);
            }
            int pRegen = power(playerPowers, PowerIds.REGEN);
            if (pRegen > 0 && playerHp > 0) {
                int effRegen = ctx.relics.magicFlower ? (pRegen * 3) / 2 : pRegen;
                int healed = Math.min(effRegen, Math.max(0, ctx.playerMaxHp - playerHp));
                playerHp += healed;
                combatHeal += healed;
                setPower(playerPowers, PowerIds.REGEN, pRegen - 1);
            }
            int constricted = power(playerPowers, PowerIds.CONSTRICTED);
            if (constricted > 0 && playerHp > 0) {
                int cDmg = constricted;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && cDmg > 1) {
                    cDmg = 1;
                }
                int abs = Math.min(block, cDmg);
                block -= abs;
                int unblk = cDmg - abs;
                if (ctx.relics.tungstenRod && unblk > 0) {
                    unblk -= 1;
                }
                if (unblk > 0 && power(playerPowers, PowerIds.BUFFER) > 0) {
                    decrementPower(playerPowers, PowerIds.BUFFER);
                    unblk = 0;
                }
                int applied = Math.min(playerHp, unblk);
                playerHp -= applied;
                taken += applied;
            }
            if (ctx.relics.orichalcum && block == 0) {
                block += 6;
            }
            int pMet = power(playerPowers, PowerIds.METALLICIZE);
            if (pMet > 0) {
                block += pMet;
            }
            int pPlated = power(playerPowers, PowerIds.PLATED_ARMOR);
            if (pPlated > 0) {
                block += pPlated;
            }
            if (ctx.relics.cloakClasp && remainingHandCount > 0) {
                block += remainingHandCount;
            }
            // 观者：如水（Like Water，平静姿态回合末加格挡）与欧米茄（Omega，回合末全体伤害）
            int likeWater = power(playerPowers, PowerIds.LIKE_WATER);
            if (likeWater > 0 && stanceHolder[0] == ClassMechanics.STANCE_CALM) {
                int[] bH = new int[] { block };
                dealt += onBlockGained(likeWater, bH, hp, enemyBlock, enemyPowers, playerPowers);
                block = bH[0];
            }
            int omega = power(playerPowers, PowerIds.OMEGA);
            if (omega > 0 && !allDead(hp)) {
                boolean[] aliveBeforeOm = snapshotAlive(hp);
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, omega);
                    }
                }
                dealt += handleEnemyDeaths(aliveBeforeOm, hp, enemyBlock, enemyPowers, ctx);
            }
            // 故障机器人：冰冻核心（空球槽回合末生成 1 冰球）与全部充能球回合末被动结算
            if (ctx.relics.frozenCore && orbs.count < orbs.maxOrbs) {
                int[] bH = new int[] { block };
                int[] eH = new int[] { energy };
                dealt += channelOrb(orbs, ClassMechanics.ORB_FROST, 0, hp, enemyBlock, enemyPowers,
                        playerPowers, bH, eH, channeledCounters, ctx);
                block = bH[0];
                energy = eH[0];
            }
            if (orbs.count > 0 && !allDead(hp)) {
                int[] bH = new int[] { block };
                int[] eH = new int[] { energy };
                for (int oi = 0; oi < orbs.count && !allDead(hp); oi++) {
                    boolean[] aliveBeforeOrb = snapshotAlive(hp);
                    dealt += applyOrbPassive(orbs.types[oi], oi, orbs, false,
                            hp, enemyBlock, enemyPowers, playerPowers, bH, eH, ctx);
                    dealt += handleEnemyDeaths(aliveBeforeOrb, hp, enemyBlock, enemyPowers, ctx);
                }
                block = bH[0];
                energy = eH[0];
            }
            if (ctx.relics.stoneCalendar && base.combatTurn == 7) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, 52);
                    }
                }
            }
            // Combust：在玩家回合结束、敌人行动前触发（炸死敌人后敌人不再攻击）
            int combust = power(playerPowers, PowerIds.COMBUST);
            if (combust > 0 && playerHp > 0 && !allDead(hp)) {
                int loss = 1;
                if (ctx.relics.tungstenRod && loss > 0) {
                    loss -= 1;
                }
                int applied = Math.min(playerHp, loss);
                playerHp -= applied;
                taken += applied;
                if (applied > 0) {
                    int rupture = power(playerPowers, PowerIds.RUPTURE);
                    if (rupture > 0) {
                        addPower(playerPowers, PowerIds.STRENGTH, rupture);
                    }
                    if (ctx.relics.centennialPuzzle && !centennialUsed) {
                        centennialUsed = true;
                        extraDraw += 3;
                    }
                    if (ctx.relics.runicCube) {
                        extraDraw += 1;
                    }
                }
                if (playerHp > 0) {
                    for (int i = 0; i < hp.length; i++) {
                        if (hp[i] > 0) {
                            dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, combust);
                        }
                    }
                }
            }
        }

        int blockBeforeEnemy = block;

        // 4. 敌人回合（Vault 腾跃跳过敌人回合；否则按格挡清零 → 剧毒 → U6 分裂判定 → 攻击 → 回合末能力结算）
        List<SpawnedEnemy> spawned = null;
        if (!skipEnemyTurn && playerHp > 0 && !allDead(hp)) {
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] <= 0 || playerHp <= 0) {
                    continue;
                }
                if (power(enemyPowers[i], PowerIds.BARRICADE) <= 0) {
                    enemyBlock[i] = 0;
                }
                // CorruptHeart InvinciblePower.atStartOfTurn：敌方回合初重置本轮伤害上限（在毒伤结算前，与实机一致）
                if (enemyPowers[i].containsKey(PowerIds.INVINCIBLE)) {
                    enemyPowers[i].put(PowerIds.INVINCIBLE, ctx.ascensionLevel >= 19 ? 200 : 300);
                }

                int ePoison = power(enemyPowers[i], PowerIds.POISON);
                if (ePoison > 0) {
                    boolean[] aliveBeforeP = snapshotAlive(hp);
                    int pDmg = ePoison;
                    if (power(enemyPowers[i], PowerIds.INTANGIBLE) > 0 && pDmg > 1) {
                        pDmg = 1;
                    }
                    int applied = applyEnemyHpLoss(hp, enemyPowers, i, pDmg);
                    dealt += applied;
                    setPower(enemyPowers[i], PowerIds.POISON, ePoison - 1);
                    if (hp[i] <= 0) {
                        dealt += handleEnemyDeaths(aliveBeforeP, hp, enemyBlock, enemyPowers, ctx);
                        continue;
                    }
                }

                // U6：史莱姆半血分裂（SlimeBoss 140→70+70、Large→2 Medium，支持链式分裂）：
                // 低于等于 50% 最大生命时取消本回合原意图并分裂为两只子体，不造成伤害！
                String splitEId = (base.enemyIds != null && i < base.enemyIds.length) ? base.enemyIds[i] : null;
                int splitMaxHp = (base.enemyMaxHp != null && i < base.enemyMaxHp.length && base.enemyMaxHp[i] > 0)
                        ? base.enemyMaxHp[i]
                        : ((ctx.enemyMaxHp != null && i < ctx.enemyMaxHp.length && ctx.enemyMaxHp[i] > 0)
                                ? ctx.enemyMaxHp[i] : base.enemyHp[i]);
                if (willSplitThisTurn(hp[i], splitMaxHp, splitEId, enemyPowers[i])) {
                    int childHp = hp[i];
                    hp[i] = 0;
                    enemyBlock[i] = 0;
                    if (spawned == null) {
                        spawned = new ArrayList<SpawnedEnemy>(2);
                    }
                    appendSplitChildren(splitEId, childHp, spawned);
                    continue;
                }

                int baseDmg = base.enemyIntentBase[i];
                int hits = base.enemyIntentHits[i];
                if (baseDmg > 0 && hits > 0) {
                    int perHit = computeEnemyPerHitDamage(baseDmg, enemyPowers[i], playerPowers, stanceHolder[0], ctx.relics);
                    if (ctx.diag != null) {
                        appendEnemyAttackDiag(ctx.diag, base, turn, i, baseDmg, hits, perHit,
                                enemyPowers[i], playerPowers, block, playerHp, ctx.relics);
                        if (turn == 1 && ctx.diagFirstPerHit != null
                                && i < ctx.diagFirstPerHit.length) {
                            ctx.diagFirstPerHit[i] = perHit;
                        }
                    }
                    int playerHpBeforeAttack = playerHp;
                    int blockBeforeAttack = block;
                    for (int h = 0; h < hits; h++) {
                        if (hp[i] <= 0 || playerHp <= 0) {
                            break;
                        }
                        int absorbed = Math.min(block, perHit);
                        block -= absorbed;
                        int unblocked = perHit - absorbed;
                        if (ctx.relics.torii && unblocked >= 2 && unblocked <= 5) {
                            unblocked = 1;
                        }
                        if (ctx.relics.tungstenRod && unblocked > 0) {
                            unblocked -= 1;
                        }
                        if (unblocked > 0 && power(playerPowers, PowerIds.BUFFER) > 0) {
                            decrementPower(playerPowers, PowerIds.BUFFER);
                            unblocked = 0;
                        }
                        int hpLoss = Math.min(playerHp, unblocked);
                        playerHp -= hpLoss;
                        taken += hpLoss;
                        if (hpLoss > 0 && power(enemyPowers[i], PowerIds.PAINFUL_STABS) > 0) {
                            addWound += 1;
                        }
                        if (ctx.diag != null) {
                            appendEnemyAttackHitDiag(ctx.diag, base, turn, i, h, perHit, absorbed,
                                    unblocked, hpLoss, playerHp, block);
                        }

                        if (hpLoss > 0) {
                            int pPlated = power(playerPowers, PowerIds.PLATED_ARMOR);
                            if (pPlated > 0) {
                                setPower(playerPowers, PowerIds.PLATED_ARMOR, pPlated - 1);
                            }
                            if (ctx.relics.centennialPuzzle && !centennialUsed) {
                                centennialUsed = true;
                                extraDraw += 3;
                            }
                            if (ctx.relics.selfFormingClay) {
                                nextTurnBonusBlock += 3;
                            }
                            if (ctx.relics.redSkull && !redSkullActive
                                    && playerHp > 0 && playerHp <= ctx.playerMaxHp / 2) {
                                redSkullActive = true;
                                addPower(playerPowers, PowerIds.STRENGTH, 3);
                            }
                            int staticDisc = power(playerPowers, PowerIds.STATIC_DISCHARGE);
                            if (staticDisc > 0 && playerHp > 0 && orbs.maxOrbs > 0) {
                                int[] bH = new int[] { block };
                                int[] eH = new int[] { energy };
                                for (int sd = 0; sd < staticDisc && !allDead(hp); sd++) {
                                    dealt += channelOrb(orbs, ClassMechanics.ORB_LIGHTNING, 0, hp, enemyBlock,
                                            enemyPowers, playerPowers, bH, eH, channeledCounters, ctx);
                                }
                                block = bH[0];
                                energy = eH[0];
                            }
                        }

                        // Bronze Scales 的 3 点荆棘已在实机 playerPowers[THORNS] 里，不重复叠加
                        int playerThorns = power(playerPowers, PowerIds.THORNS)
                                + power(playerPowers, PowerIds.FLAME_BARRIER);
                        if (playerThorns > 0 && hp[i] > 0) {
                            dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, playerThorns);
                        }
                    }
                    if (ctx.diag != null) {
                        appendEnemyAttackResultDiag(ctx.diag, base, turn, i,
                                playerHpBeforeAttack - playerHp, blockBeforeAttack, block, playerHp);
                    }
                }

                if (hp[i] > 0) {
                    String eId = (base.enemyIds != null && i < base.enemyIds.length) ? base.enemyIds[i] : null;
                    int cyc = (base.enemyCycle != null && i < base.enemyCycle.length) ? base.enemyCycle[i] : 0;
                    EnemyIntentModel.TurnEffect fx = null;
                    if (base.aiRng != null && base.aiRng.valid
                            && base.enemyLastMove != null && i < base.enemyLastMove.length
                            && base.enemyLastMove[i] != null) {
                        MonsterAiGraph.Graph gCur = MonsterAiGraph.of(eId);
                        if (gCur != null) {
                            MonsterAiGraph.MoveDef mCur = gCur.moves.get(base.enemyLastMove[i]);
                            if (mCur != null) {
                                fx = MonsterIntentSim.turnEffectOf(mCur, ctx.ascensionLevel);
                            }
                        }
                    }
                    if (fx == null) {
                        fx = EnemyIntentModel.resolveCurrentTurnEffect(
                                eId, cyc, baseDmg, hits, hp[i], base.enemyHp[i], base.combatTurn,
                                ctx.ascensionLevel, enemyPowers[i]);
                    }
                    addWound += fx.addWound;
                    addDazed += fx.addDazed;
                    addBurn += fx.addBurn;
                    addSlimed += fx.addSlimed;
                    if (fx.clearEnemyMetallicize) {
                        setPower(enemyPowers[i], PowerIds.METALLICIZE, 0);
                    }
                    if (fx.enemyBlockGain > 0) {
                        enemyBlock[i] += fx.enemyBlockGain;
                    }
                    if (fx.enemyStrengthGain != 0) {
                        // Donu 的全员加力量作用给全体存活敌人，其余作用给自身
                        if ("Donu".equals(eId)) {
                            for (int ally = 0; ally < hp.length; ally++) {
                                if (hp[ally] > 0) {
                                    addPower(enemyPowers[ally], PowerIds.STRENGTH, fx.enemyStrengthGain);
                                }
                            }
                        } else {
                            addPower(enemyPowers[i], PowerIds.STRENGTH, fx.enemyStrengthGain);
                        }
                    }
                    if (fx.enemyThornsGain > 0) {
                        addPower(enemyPowers[i], PowerIds.THORNS, fx.enemyThornsGain);
                    }
                    if (fx.enemyPlatedGain > 0) {
                        addPower(enemyPowers[i], PowerIds.PLATED_ARMOR, fx.enemyPlatedGain);
                    }
                    if (fx.enemyEnrageGain > 0) {
                        addPower(enemyPowers[i], PowerIds.ENRAGE, fx.enemyEnrageGain);
                    }
                    if (fx.enemyRitualGain > 0) {
                        addPower(enemyPowers[i], PowerIds.RITUAL, fx.enemyRitualGain);
                    }
                    if (fx.playerVuln > 0) {
                        applyDebuff(playerPowers, PowerIds.VULNERABLE, fx.playerVuln);
                    }
                    if (fx.playerWeak > 0 && !ctx.relics.ginger) {
                        applyDebuff(playerPowers, PowerIds.WEAK, fx.playerWeak);
                    }
                    if (fx.playerFrail > 0 && !ctx.relics.turnip) {
                        applyDebuff(playerPowers, PowerIds.FRAIL, fx.playerFrail);
                    }
                    if (fx.playerStrDelta != 0) {
                        applyDebuff(playerPowers, PowerIds.STRENGTH, fx.playerStrDelta);
                    }
                    if (fx.playerDexDelta != 0) {
                        applyDebuff(playerPowers, PowerIds.DEXTERITY, fx.playerDexDelta);
                    }
                    if (fx.playerConstricted > 0) {
                        applyDebuff(playerPowers, PowerIds.CONSTRICTED, fx.playerConstricted);
                    }
                    // Lagavulin 沉睡期间受 HP 伤害立刻苏醒并移除金属化（不再于本回合末叠甲）
                    String curNodeLag = (base.enemyGraphNode != null && i < base.enemyGraphNode.length) ? base.enemyGraphNode[i] : "ROOT";
                    if ("Lagavulin".equals(eId) && "SLEEP".equals(curNodeLag) && hp[i] < base.enemyHp[i]) {
                        setPower(enemyPowers[i], PowerIds.METALLICIZE, 0);
                    }
                    int eMet = power(enemyPowers[i], PowerIds.METALLICIZE);
                    if (eMet > 0) {
                        enemyBlock[i] += eMet;
                    }
                    int ePlated = power(enemyPowers[i], PowerIds.PLATED_ARMOR);
                    if (ePlated > 0) {
                        enemyBlock[i] += ePlated;
                    }
                    int shackled = power(enemyPowers[i], PowerIds.SHACKLED);
                    if (shackled > 0) {
                        addPower(enemyPowers[i], PowerIds.STRENGTH, shackled);
                        setPower(enemyPowers[i], PowerIds.SHACKLED, 0);
                    }
                    int eRitual = power(enemyPowers[i], PowerIds.RITUAL);
                    if (eRitual > 0) {
                        addPower(enemyPowers[i], PowerIds.STRENGTH, eRitual);
                        if (ctx.diag != null) {
                            ctx.diag.append("    ENEMY_RITUAL turn=").append(turn)
                                    .append(" enemy=").append(enemyTag(base, i))
                                    .append(" ritual=").append(eRitual)
                                    .append(" strAfter=").append(power(enemyPowers[i], PowerIds.STRENGTH))
                                    .append('\n');
                        }
                    }
                }
            }
        }

        // 5. 轮末层数衰减（易伤/虚弱/脆弱/无实体衰减，Rage 与火焰屏障清零）
        setPower(playerPowers, PowerIds.RAGE, 0);
        decrementPower(playerPowers, PowerIds.VULNERABLE);
        decrementPower(playerPowers, PowerIds.WEAK);
        decrementPower(playerPowers, PowerIds.FRAIL);
        decrementPower(playerPowers, PowerIds.INTANGIBLE_PLAYER);
        setPower(playerPowers, PowerIds.FLAME_BARRIER, 0);
        setPower(playerPowers, PowerIds.DOUBLE_DAMAGE, 0);
        setPower(playerPowers, PowerIds.WAVE_OF_THE_HAND, 0);
        setPower(playerPowers, PowerIds.BURST, 0);
        setPower(playerPowers, PowerIds.AMPLIFY, 0);
        for (int ci = 0; ci < enemyPowers.length; ci++) {
            setPower(enemyPowers[ci], PowerIds.CHOKE, 0);
        }

        // Incense Burner：在下回合开始时给 1 层无实体（必须在衰减之后赋予，否则当场归零）
        if (ctx.relics.incenseBurner && playerHp > 0 && !allDead(hp)) {
            incenseCount++;
            if (incenseCount % 6 == 0) {
                addPower(playerPowers, PowerIds.INTANGIBLE_PLAYER, 1);
            }
        }

        int[] nextIntentBase = new int[hp.length];
        int[] nextIntentHits = new int[hp.length];
        int[] nextEnemyCycle = new int[hp.length];
        String[] nextEnemyLastMove = new String[hp.length];
        String[] nextEnemyPrevMove = new String[hp.length];
        String[] nextEnemyGraphNode = new String[hp.length];
        AiRngState.Cursor aiCursor = base.aiRng != null ? base.aiRng.openCursor() : null;
        boolean estimated = false;
        boolean nextAllCertain = true;
        String nextIntentSource = "graph";
        int aliveNow = 0;
        int teamMissingHpNow = 0;
        for (int j = 0; j < hp.length; j++) {
            if (hp[j] > 0) {
                aliveNow++;
                int maxJ = (ctx.enemyMaxHp != null && j < ctx.enemyMaxHp.length && ctx.enemyMaxHp[j] > 0)
                        ? ctx.enemyMaxHp[j] : Math.max(hp[j], base.enemyHp[j]);
                teamMissingHpNow += Math.max(0, maxJ - hp[j]);
            }
        }
        for (int i = 0; i < hp.length; i++) {
            decrementPower(enemyPowers[i], PowerIds.VULNERABLE);
            decrementPower(enemyPowers[i], PowerIds.WEAK);
            decrementPower(enemyPowers[i], PowerIds.INTANGIBLE);
            if (hp[i] <= 0) {
                // 死亡敌人不再消费 aiRng（与真实游戏一致）
                nextIntentBase[i] = 0;
                nextIntentHits[i] = 0;
                nextEnemyLastMove[i] = base.enemyLastMove != null && i < base.enemyLastMove.length ? base.enemyLastMove[i] : null;
                nextEnemyPrevMove[i] = base.enemyPrevMove != null && i < base.enemyPrevMove.length ? base.enemyPrevMove[i] : null;
                nextEnemyGraphNode[i] = "ROOT";
                continue;
            }
            int curBase = base.enemyIntentBase[i];
            int curHits = base.enemyIntentHits[i];
            int cyc = (base.enemyCycle != null && i < base.enemyCycle.length) ? base.enemyCycle[i] : 0;
            String eId = (base.enemyIds != null && i < base.enemyIds.length) ? base.enemyIds[i] : null;
            String curNode = (base.enemyGraphNode != null && i < base.enemyGraphNode.length) ? base.enemyGraphNode[i] : "ROOT";
            String curLast = (base.enemyLastMove != null && i < base.enemyLastMove.length) ? base.enemyLastMove[i] : null;
            String curPrev = (base.enemyPrevMove != null && i < base.enemyPrevMove.length) ? base.enemyPrevMove[i] : null;
            int atk0 = (base.enemyBaseAttack0 != null && i < base.enemyBaseAttack0.length) ? base.enemyBaseAttack0[i] : -1;
            int maxI = (base.enemyMaxHp != null && i < base.enemyMaxHp.length && base.enemyMaxHp[i] > 0)
                    ? base.enemyMaxHp[i]
                    : ((ctx.enemyMaxHp != null && i < ctx.enemyMaxHp.length && ctx.enemyMaxHp[i] > 0)
                            ? ctx.enemyMaxHp[i] : Math.max(hp[i], base.enemyHp[i]));
            boolean firstMv = MonsterIntentSim.isTrulyFirstMove(curLast, curPrev, base.combatTurn, curBase, curHits);
            EnemyIntentModel.NextMove nm;
            if ("Lagavulin".equals(eId) && "SLEEP".equals(curNode) && hp[i] < base.enemyHp[i]) {
                // Lagavulin 沉睡受伤苏醒：下回合必眩晕（不消费 aiRng），随后进入 AWAKE 循环（攻击→攻击→吸魂）
                setPower(enemyPowers[i], PowerIds.METALLICIZE, 0);
                nm = new EnemyIntentModel.NextMove(0, 0, 1, "graph", false, true, "STUNNED", "AWAKE");
            } else {
                nm = EnemyIntentModel.predictNextMoveWithGraph(
                        eId, curNode, firstMv, curLast, curPrev, atk0,
                        cyc, curBase, curHits, hp[i], maxI,
                        Math.max(0, aliveNow - 1), teamMissingHpNow,
                        base.combatTurn, playerHp, ctx.ascensionLevel, aiCursor);
            }
            int rawBase = nm.baseDamage;
            int rawHits = nm.hits;
            String intentSource = nm.source;
            nextEnemyCycle[i] = nm.nextCycle;
            nextEnemyPrevMove[i] = curLast;
            nextEnemyLastMove[i] = nm.moveName != null ? nm.moveName : curLast;
            nextEnemyGraphNode[i] = nm.nextNode;
            if (!nm.certain && nm.estimated) {
                estimated = true;
            }
            if (!nm.certain) {
                nextAllCertain = false;
                if ("unknown".equals(intentSource)) {
                    nextIntentSource = "unknown";
                } else if ("table-est".equals(intentSource) && !"unknown".equals(nextIntentSource)) {
                    nextIntentSource = "table-est";
                } else if (("graph".equals(intentSource) || "graph-partial".equals(intentSource))
                        && "graph".equals(nextIntentSource)) {
                    nextIntentSource = "graph-partial";
                }
            }
            // 天罚（Nemesis）每回合交替获得/失去 1 层无实体
            if ("Nemesis".equals(eId) && nm.nextCycle == 1) {
                setPower(enemyPowers[i], PowerIds.INTANGIBLE, 1);
            }
            nextIntentBase[i] = rawBase;
            nextIntentHits[i] = rawHits;
            if (ctx.diag != null) {
                ctx.diag.append("    NEXT_INTENT turn=").append(turn + 1)
                        .append(" enemy=").append(enemyTag(base, i))
                        .append(" base=").append(rawBase)
                        .append(" hits=").append(rawHits)
                        .append(" src=").append(intentSource)
                        .append(" certain=").append(nm.certain);
                if (nm.moveName != null) {
                    ctx.diag.append(" move=").append(nm.moveName);
                }
                ctx.diag.append('\n');
            }
        }
        // U6：若本回合发生动态分裂，构造扩增后的敌人数列（保留存活原怪 + 稳定 UID + 子体独立掷首回合招式）
        int[] nextEnemyMaxHp = base.enemyMaxHp != null ? base.enemyMaxHp.clone() : new int[hp.length];
        int[] nextEnemyUid = base.enemyUid != null ? base.enemyUid.clone() : new int[hp.length];
        int nextEnemyUidGen = Math.max(base.nextEnemyUid, hp.length + 1);
        int[] nextEnemyBaseAttack0 = base.enemyBaseAttack0 != null ? base.enemyBaseAttack0.clone() : new int[hp.length];
        String[] nextEnemyIds = base.enemyIds;
        String[] nextEnemyLabels = base.enemyLabels;
        if (spawned != null && !spawned.isEmpty()) {
            int kept = 0;
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    kept++;
                }
            }
            int totalN = kept + spawned.size();
            int[] nHp = new int[totalN];
            int[] nMaxHp = new int[totalN];
            int[] nUid = new int[totalN];
            int[] nBlk = new int[totalN];
            @SuppressWarnings("unchecked")
            Map<String, Integer>[] nPow = (Map<String, Integer>[]) new Map[totalN];
            int[] nBase = new int[totalN];
            int[] nHits = new int[totalN];
            int[] nCyc = new int[totalN];
            String[] nLast = new String[totalN];
            String[] nPrev = new String[totalN];
            String[] nNode = new String[totalN];
            int[] nAtk0 = new int[totalN];
            String[] nIds = new String[totalN];
            String[] nLbls = new String[totalN];
            int dst = 0;
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] <= 0) {
                    continue;
                }
                nHp[dst] = hp[i];
                nMaxHp[dst] = i < nextEnemyMaxHp.length ? nextEnemyMaxHp[i] : hp[i];
                nUid[dst] = i < nextEnemyUid.length ? nextEnemyUid[i] : (nextEnemyUidGen++);
                nBlk[dst] = enemyBlock[i];
                nPow[dst] = enemyPowers[i];
                nBase[dst] = nextIntentBase[i];
                nHits[dst] = nextIntentHits[i];
                nCyc[dst] = nextEnemyCycle[i];
                nLast[dst] = nextEnemyLastMove[i];
                nPrev[dst] = nextEnemyPrevMove[i];
                nNode[dst] = nextEnemyGraphNode[i];
                nAtk0[dst] = i < nextEnemyBaseAttack0.length ? nextEnemyBaseAttack0[i] : -1;
                nIds[dst] = (base.enemyIds != null && i < base.enemyIds.length) ? base.enemyIds[i] : "";
                nLbls[dst] = (base.enemyLabels != null && i < base.enemyLabels.length) ? base.enemyLabels[i] : nIds[dst];
                dst++;
            }
            for (SpawnedEnemy ch : spawned) {
                nHp[dst] = ch.hp;
                nMaxHp[dst] = ch.maxHp;
                nUid[dst] = nextEnemyUidGen++;
                nBlk[dst] = 0;
                nPow[dst] = ch.powers;
                nAtk0[dst] = -1;
                nIds[dst] = ch.id;
                nLbls[dst] = ch.label;
                EnemyIntentModel.NextMove cnm = EnemyIntentModel.predictNextMoveWithGraph(
                        ch.id, "ROOT", true, null, null, -1,
                        0, 0, 0, ch.hp, ch.maxHp,
                        Math.max(0, totalN - 1), 0,
                        base.combatTurn + 1, playerHp, ctx.ascensionLevel, aiCursor);
                nBase[dst] = cnm.baseDamage;
                nHits[dst] = cnm.hits;
                nCyc[dst] = cnm.nextCycle;
                nLast[dst] = cnm.moveName;
                nPrev[dst] = null;
                nNode[dst] = cnm.nextNode;
                if (!cnm.certain) {
                    nextAllCertain = false;
                    if ("graph-partial".equals(cnm.source) && "graph".equals(nextIntentSource)) {
                        nextIntentSource = "graph-partial";
                    } else if ("table-est".equals(cnm.source) && !"unknown".equals(nextIntentSource)) {
                        nextIntentSource = "table-est";
                    }
                }
                dst++;
            }
            hp = nHp;
            enemyBlock = nBlk;
            enemyPowers = nPow;
            nextIntentBase = nBase;
            nextIntentHits = nHits;
            nextEnemyCycle = nCyc;
            nextEnemyLastMove = nLast;
            nextEnemyPrevMove = nPrev;
            nextEnemyGraphNode = nNode;
            nextEnemyMaxHp = nMaxHp;
            nextEnemyUid = nUid;
            nextEnemyBaseAttack0 = nAtk0;
            nextEnemyIds = nIds;
            nextEnemyLabels = distinctLabels(nLbls);
            aliveNow = countAlive(hp);
        }
        if (aiCursor != null) {
            ctx.rngDraws += aiCursor.drawCount();
        }
        AiRngState nextAiRng = aiCursor != null ? aiCursor.snapshot() : AiRngState.NONE;

        // 6. 胜负与战后回血
        int aliveCount = countAlive(hp);
        boolean lethal = aliveCount == 0;
        int postCombatHeal = 0;
        if (lethal && playerHp > 0) {
            int heal = 0;
            if (ctx.relics.burningBlood) {
                heal += 6;
            }
            if (ctx.relics.blackBlood) {
                heal += 12;
            }
            if (ctx.relics.meatOnTheBone && playerHp <= ctx.playerMaxHp / 2) {
                heal += 12;
            }
            int repair = power(playerPowers, PowerIds.REPAIR);
            if (repair > 0) {
                heal += repair;
            }
            if (heal > 0) {
                postCombatHeal = Math.min(heal, Math.max(0, ctx.playerMaxHp - playerHp));
                playerHp += postCombatHeal;
            }
        }

        // 7. 下回合状态
        State next = new State();
        next.hp = playerHp;
        next.combatTurn = base.combatTurn + 1;
        int happyFlowerBonus = 0;
        if (ctx.relics.happyFlower) {
            happyFlowerCount++;
            if (happyFlowerCount % 3 == 0) {
                happyFlowerBonus = 1;
            }
        }
        int energized = power(playerPowers, PowerIds.ENERGIZED) + power(playerPowers, PowerIds.ENERGIZED_BLUE);
        setPower(playerPowers, PowerIds.ENERGIZED, 0);
        setPower(playerPowers, PowerIds.ENERGIZED_BLUE, 0);
        int devaFormStacks = power(playerPowers, PowerIds.DEVA_FORM);
        int devaGainNow = devaFormStacks > 0 ? Math.max(1, devaEnergy) : 0;
        int nextDevaEnergy = devaFormStacks > 0 ? (devaGainNow + devaFormStacks) : 0;
        int energyDown = power(playerPowers, PowerIds.ENERGY_DOWN);
        next.energy = Math.max(0, ctx.energyPerTurn
                + power(playerPowers, PowerIds.BERSERK)
                + energized
                + devaGainNow
                - energyDown
                + (ctx.relics.iceCream ? Math.max(0, energy) : 0)
                + (ctx.relics.artOfWar && !attackedThisTurn ? 1 : 0)
                + happyFlowerBonus);
        next.happyFlowerCount = happyFlowerCount;
        next.atkCount = atkCount;
        next.skillCount = skillCount;
        next.penNibCount = penNibCount;
        next.nunchakuCount = nunchakuCount;
        // 铁扇 / 苦无 / 手里剑 / 开信刀均为“单回合内每 3 张”计数，回合结束清零
        next.fanCount = 0;
        next.kunaiCount = 0;
        next.shurikenCount = 0;
        next.letterOpenerCount = 0;
        next.redSkullActive = redSkullActive;
        next.playerPowers = playerPowers;

        int carryBlock;
        if (power(playerPowers, PowerIds.BARRICADE) > 0 || power(playerPowers, PowerIds.BLUR) > 0) {
            carryBlock = block;
            if (power(playerPowers, PowerIds.BLUR) > 0) {
                decrementPower(playerPowers, PowerIds.BLUR);
            }
        } else if (ctx.relics.calipers) {
            carryBlock = Math.max(0, block - 15);
        } else {
            carryBlock = 0;
        }
        int ntbPower = power(playerPowers, PowerIds.NEXT_TURN_BLOCK);
        if (ntbPower > 0) {
            carryBlock += ntbPower;
            setPower(playerPowers, PowerIds.NEXT_TURN_BLOCK, 0);
        }
        carryBlock += nextTurnBonusBlock;
        if (!lethal && playerHp > 0) {
            if (ctx.relics.hornCleat && next.combatTurn == 2) {
                carryBlock += 14;
            }
            if (ctx.relics.captainsWheel && next.combatTurn == 3) {
                carryBlock += 18;
            }
        }
        next.block = carryBlock;
        next.enemyHp = hp;
        next.enemyMaxHp = nextEnemyMaxHp;
        next.enemyUid = nextEnemyUid;
        next.nextEnemyUid = nextEnemyUidGen;
        next.enemyBlock = enemyBlock;
        next.enemyPowers = enemyPowers;
        next.enemyIntentBase = nextIntentBase;
        next.enemyIntentHits = nextIntentHits;
        next.enemyCycle = nextEnemyCycle;
        next.enemyLastMove = nextEnemyLastMove;
        next.enemyPrevMove = nextEnemyPrevMove;
        next.enemyGraphNode = nextEnemyGraphNode;
        next.enemyBaseAttack0 = nextEnemyBaseAttack0;
        next.aiRng = nextAiRng;
        next.enemyIds = nextEnemyIds;
        next.enemyLabels = nextEnemyLabels;
        next.potions = new ArrayList<PotionEntry>(base.potions);
        for (Action action : chosen) {
            if (action.potion) {
                for (int idx = 0; idx < next.potions.size(); idx++) {
                    if (next.potions.get(idx).slot == action.potionSlot) {
                        next.potions.remove(idx);
                        break;
                    }
                }
            }
        }

        // P0 & #1：从实时推进后的 workingDraw / workingDiscard 承接牌堆，不再重复推算 midTurnDraw
        if (workingDrawIdx > 0 && workingDrawIdx <= workingDraw.size()) {
            next.draw = new ArrayList<HandEntry>(workingDraw.subList(workingDrawIdx, workingDraw.size()));
            next.drawIndex = 0;
        } else {
            next.draw = new ArrayList<HandEntry>(workingDraw);
            next.drawIndex = workingDrawIdx;
        }
        next.discard = new ArrayList<HandEntry>(workingDiscard);
        next.discard.addAll(generatedToDiscard);
        for (int i = 0; i < turnHand.size(); i++) {
            if (i < turnHandCap && sentToPile[i]) {
                continue;
            }
            HandEntry entry = turnHand.get(i);
            if (i < turnHandCap && forcedExhaust[i]) {
                exhaustPile.add(entry);
                continue;
            }
            if (playedIndices[i]) {
                boolean cardExhausts = entry.exhaust
                        || (entry.effect != null && entry.effect.skill
                                && power(playerPowers, PowerIds.CORRUPTION) > 0);
                if (cardExhausts) {
                    exhaustPile.add(entry);
                } else {
                    next.discard.add(entry);
                }
            } else {
                boolean etherealExhaust = (entry.effect != null && entry.effect.ethereal) || isEtherealUnplayable(entry.id);
                if (etherealExhaust) {
                    exhaustPile.add(entry);
                } else if (!ctx.relics.runicPyramid && power(playerPowers, PowerIds.EQUILIBRIUM) <= 0) {
                    // Runic Pyramid / Equilibrium 保留在手牌里，绝不同时塞进弃牌堆避免凭空复制
                    next.discard.add(entry);
                }
            }
        }
        for (int k = 0; k < addWound; k++) { next.discard.add(drawEntry("Wound", null, 0)); }
        for (int k = 0; k < addDazed; k++) { next.discard.add(drawEntry("Dazed", null, 0)); }
        for (int k = 0; k < addBurn; k++) { next.discard.add(drawEntry("Burn", null, 0)); }
        for (int k = 0; k < addSlimed; k++) { next.discard.add(drawEntry("Slimed", null, 0)); }
        for (int k = 0; k < addCopy; k++) { next.discard.add(drawEntry(lastPlayedId, null, 0)); }
        for (int k = 0; k < addInsightDraw; k++) { next.draw.add(drawEntry("Insight", null, 0)); }
        for (int k = 0; k < addThroughViolenceDraw; k++) { next.draw.add(drawEntry("ThroughViolence", null, 0)); }
        for (int k = 0; k < addBetaDraw; k++) { next.draw.add(drawEntry("Beta", null, 0)); }
        for (int k = 0; k < addOmegaDraw; k++) { next.draw.add(drawEntry("Omega", null, 0)); }
        for (int k = 0; k < addVoidDraw; k++) { next.discard.add(drawEntry("Void", null, 0)); }
        next.orbs = orbs;
        next.stance = stanceHolder[0];
        next.inserterCount = inserterCount;
        next.clawBonus = clawBonus;
        next.frostChanneled = channeledCounters[0];
        next.lightningChanneled = channeledCounters[1];
        next.mantraTotal = mantraTotalHolder[0];
        next.devaEnergy = nextDevaEnergy;
        next.rampageBonus = rampageBonus;
        next.doubleTapCharges = 0;      // Double Tap 仅限本回合
        next.incenseCount = incenseCount;
        next.necronomiconUsed = false;  // 死灵之书每回合重置
        next.exhaustPile = exhaustPile;
        next.playedSoFar = playedSoFar;
        next.midTurnHand = turnHand;
        next.midTurnEnergyAfterActions = energyAfterActions;
        next.midTurnDrawRemaining = drawRemainingAfterActions;
        // next.drawIndex 已在构建 next.draw 时按需压缩对齐

        next.hand = new ArrayList<HandEntry>();
        // Exhume / Headbutt：取回的牌直接进下回合手牌
        if (pendingRetrieve != null) {
            next.hand.add(pendingRetrieve);
        }
        // Runic Pyramid / Equilibrium：未打出且非虚无的手牌（含本回合抽到的牌）保留在手牌里
        boolean retainEq = power(playerPowers, PowerIds.EQUILIBRIUM) > 0;
        if (ctx.relics.runicPyramid || retainEq) {
            for (int i = 0; i < turnHand.size(); i++) {
                HandEntry entry = turnHand.get(i);
                boolean ethereal = (entry.effect != null && entry.effect.ethereal) || isEtherealUnplayable(entry.id);
                if (!playedIndices[i] && !(i < turnHandCap && forcedExhaust[i]) && !ethereal && next.hand.size() < 10) {
                    next.hand.add(entry);
                }
            }
            if (retainEq) {
                decrementPower(playerPowers, PowerIds.EQUILIBRIUM);
            }
        }
        // Infinite Blades / Battle Hymn / CarveReality / DeceiveReality：下回合手牌衍生
        if (!lethal && playerHp > 0) {
            int infBlades = power(playerPowers, PowerIds.INFINITE_BLADES);
            for (int k = 0; k < infBlades && next.hand.size() < 10; k++) {
                next.hand.add(drawEntry("Shiv", null, 0));
            }
            int battleHymn = power(playerPowers, PowerIds.BATTLE_HYMN) + addSmiteHand;
            for (int k = 0; k < battleHymn && next.hand.size() < 10; k++) {
                next.hand.add(drawEntry("Smite", null, 0));
            }
            for (int k = 0; k < addSafetyHand && next.hand.size() < 10; k++) {
                next.hand.add(drawEntry("Safety", null, 0));
            }
        }
        // Pocketwatch：本回合打出 ≤3 张牌时下回合多抽 3 张（必须算在 next.hand 初始化之后）
        int pocketwatchDraw = (ctx.relics.pocketwatch && cardsPlayedThisTurn <= 3) ? 3 : 0;
        int drawRed = power(playerPowers, PowerIds.DRAW_REDUCTION);
        if (drawRed > 0) {
            decrementPower(playerPowers, PowerIds.DRAW_REDUCTION);
        }
        setPower(playerPowers, PowerIds.NO_DRAW, 0);
        int nextTurnDrawPow = power(playerPowers, PowerIds.DRAW_CARD_NEXT_TURN);
        if (nextTurnDrawPow > 0) {
            setPower(playerPowers, PowerIds.DRAW_CARD_NEXT_TURN, 0);
        }
        int drawTarget = Math.max(1, HAND_SIZE - (drawRed > 0 ? 1 : 0) + extraDraw + nextTurnDrawPow
                + pocketwatchDraw + (ctx.relics.sneckoEye ? 2 : 0) + (ctx.relics.ringOfTheSerpent ? 1 : 0));
        int maxHand = Math.min(10, next.hand.size() + drawTarget);
        int statusDrawn = 0;
        while (next.hand.size() < maxHand) {
            if (next.drawIndex >= next.draw.size()) {
                if (next.discard.isEmpty()) {
                    break;
                }
                reshuffleDiscardIntoDraw(next, shuffleCursor);
                shuffleCount++;
                if (ctx.relics.theAbacus) {
                    next.block += 6;
                }
                if (ctx.relics.sundial) {
                    sundialCount++;
                    if (sundialCount % 3 == 0) {
                        next.energy += 2;
                    }
                }
            }
            if (next.drawIndex >= next.draw.size()) {
                break;
            }
            HandEntry drawn = next.draw.get(next.drawIndex++);
            next.hand.add(drawn);
            if (isStatusCard(drawn.id)) {
                statusDrawn++;
            }
        }
        // Evolve：抽到状态/诅咒牌时再抽
        int evolve = power(playerPowers, PowerIds.EVOLVE);
        for (int k = 0; k < statusDrawn * evolve && next.hand.size() < 10; k++) {
            if (next.drawIndex >= next.draw.size()) {
                if (next.discard.isEmpty()) {
                    break;
                }
                reshuffleDiscardIntoDraw(next, shuffleCursor);
                shuffleCount++;
                if (ctx.relics.theAbacus) {
                    next.block += 6;
                }
                if (ctx.relics.sundial) {
                    sundialCount++;
                    if (sundialCount % 3 == 0) {
                        next.energy += 2;
                    }
                }
            }
            if (next.drawIndex < next.draw.size()) {
                next.hand.add(next.draw.get(next.drawIndex++));
            }
        }
        next.shuffleRng = shuffleCursor != null ? shuffleCursor.snapshot() : AiRngState.NONE;
        next.cardRng = cardCursor != null ? cardCursor.snapshot() : AiRngState.NONE;
        next.miscRng = miscCursor != null ? miscCursor.snapshot() : AiRngState.NONE;
        next.shuffleCount = shuffleCount;
        next.sundialCount = sundialCount;
        next.inkBottleCount = inkBottleCount;
        next.centennialUsed = centennialUsed;
        // Fire Breathing：抽到状态/诅咒牌时对全体造成伤害
        int fireBreathing = power(playerPowers, PowerIds.FIRE_BREATHING);
        if (fireBreathing > 0 && statusDrawn > 0) {
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i,
                            fireBreathing * statusDrawn);
                }
            }
        }
        // Armaments / Armaments+：升级 1 张或全部手牌
        if (upgradeOneCard || upgradeAllCards) {
            for (int i = 0; i < next.hand.size(); i++) {
                HandEntry entry = next.hand.get(i);
                if (entry == null || entry.id == null || entry.upgradeLevel >= 1) {
                    continue;
                }
                CardEffects.Effect better = CardEffects.of(entry.id, entry.upgradeLevel + 1);
                if (better == null) {
                    continue;
                }
                next.hand.set(i, new HandEntry(entry.id, better.defaultCost >= 0 ? Math.min(entry.cost, better.defaultCost) : entry.cost,
                        entry.upgradeLevel + 1, better.exhaust, better));
                if (!upgradeAllCards) {
                    break;
                }
            }
        }

        step.damageDealt = dealt;
        step.damageTaken = taken;
        step.combatHeal = combatHeal;
        step.hpAfter = playerHp;
        step.blockBeforeEnemy = blockBeforeEnemy;
        step.blockAfter = block;
        step.energyLeft = Math.max(0, energy);
        step.enemiesAlive = aliveCount;
        step.enemyHpAfter = hp.clone();
        step.enemyLabelsAfter = nextEnemyLabels;
        step.lethal = lethal;
        step.estimated = estimated;
        step.certain = base.intentCertain;
        step.intentSource = base.intentSource != null ? base.intentSource : "real";
        step.predictedNextState = (playerHp > 0 && !lethal) ? next : null;
        next.intentCertain = nextAllCertain;
        next.intentSource = aliveNow == 0 ? "real" : nextIntentSource;

        next.route = new Route();
        next.route.steps.addAll(base.route.steps);
        next.route.steps.add(step);
        next.route.totalDamageDealt = base.route.totalDamageDealt + dealt;
        next.route.totalDamageTaken = base.route.totalDamageTaken + taken;
        next.route.combatHeal = base.route.combatHeal + combatHeal;
        next.route.postCombatHeal = base.route.postCombatHeal + postCombatHeal;
        next.route.finalHp = playerHp;
        next.route.enemyDead = base.route.enemyDead || lethal;
        next.route.deadInHorizon = base.route.deadInHorizon || playerHp <= 0;
        next.route.playerDead = next.route.deadInHorizon;
        next.route.unknownBeyond = !next.route.deadInHorizon && !next.route.enemyDead;
        next.route.killTurn = base.route.killTurn > 0
                ? base.route.killTurn
                : (lethal ? turn : 0);
        next.route.killCombatTurn = base.route.killCombatTurn > 0
                ? base.route.killCombatTurn
                : (lethal ? base.combatTurn : 0);
        next.route.enemyCount = base.route.enemyCount;
        next.route.minEnemiesAlive = Math.min(base.route.minEnemiesAlive, aliveCount);
        next.route.statusCardsAdded = base.route.statusCardsAdded + addWound + addDazed + addBurn + addSlimed;
        next.route.statusCardsExhausted = base.route.statusCardsExhausted + statusExhausted;
        int curStatLoss = Math.max(0, -power(playerPowers, PowerIds.STRENGTH))
                + Math.max(0, -power(playerPowers, PowerIds.DEXTERITY));
        next.route.playerStatLoss = curStatLoss;
        int enemyStrDelta = Math.max(0, totalEnemyStrength(hp, enemyPowers) - enemyStrStartTotal);
        next.route.enemyStrGained = base.route.enemyStrGained + enemyStrDelta;
        return next;
    }

    private static int computeCardBlock(int baseBlock, Map<String, Integer> playerPowers,
                                        RelicEffects.ActiveRelics relics) {
        int dex = power(playerPowers, PowerIds.DEXTERITY);
        float raw = baseBlock + dex;
        if (power(playerPowers, PowerIds.FRAIL) > 0 && (relics == null || !relics.turnip)) {
            raw *= 0.75f;
        }
        return Math.max(0, (int) Math.floor(raw));
    }

    /** Orange Pellets：清除玩家身上的全部负面状态（虚弱/易伤/脆弱/缠绕/负力量/负敏捷等）。 */
    private static void clearPlayerDebuffs(Map<String, Integer> playerPowers) {
        setPower(playerPowers, PowerIds.WEAK, 0);
        setPower(playerPowers, PowerIds.VULNERABLE, 0);
        setPower(playerPowers, PowerIds.FRAIL, 0);
        setPower(playerPowers, PowerIds.CONSTRICTED, 0);
        setPower(playerPowers, PowerIds.NO_DRAW, 0);
        setPower(playerPowers, PowerIds.DRAW_REDUCTION, 0);
        if (power(playerPowers, PowerIds.STRENGTH) < 0) {
            setPower(playerPowers, PowerIds.STRENGTH, 0);
        }
        if (power(playerPowers, PowerIds.DEXTERITY) < 0) {
            setPower(playerPowers, PowerIds.DEXTERITY, 0);
        }
    }

    /** 取"最强"的一张牌（按当回合伤害/格挡估值，用于 Headbutt / Exhume 的确定性选择）。 */
    private static HandEntry strongest(List<HandEntry> entries) {
        HandEntry best = null;
        int bestValue = -1;
        for (HandEntry entry : entries) {
            if (entry == null || entry.effect == null) {
                continue;
            }
            int value = entry.effect.damage * Math.max(1, entry.effect.hits)
                    + entry.effect.block + entry.effect.draw * 4
                    + entry.effect.vulnerable * 3 + entry.effect.strengthGain * 5;
            if (value > bestValue) {
                bestValue = value;
                best = entry;
            }
        }
        return best;
    }

    /** 状态/诅咒牌（Fire Breathing 与 Evolve 的触发条件）。 */
    private static boolean isRandomTargetAttack(String cardId) {
        return "Sword Boomerang".equals(cardId)
                || "Rip and Tear".equals(cardId)
                || "Thunder Strike".equals(cardId);
    }

    private static String pickBestGeneratedCard(List<String> picks) {
        if (picks == null || picks.isEmpty()) {
            return null;
        }
        String best = picks.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (String id : picks) {
            CardEffects.Effect e = resolveEffect(id, 0);
            int s = e == null ? -10 : (e.damage * Math.max(1, e.hits) * 3 + e.block * 2 + e.energyGain * 8 + (e.grantsOngoingValue() ? 20 : 0));
            if (s > bestScore) {
                bestScore = s;
                best = id;
            }
        }
        return best;
    }

    private static int applyFreeGeneratedCard(String cardId, int[] hp, int[] enemyBlock,
                                              Map<String, Integer>[] enemyPowers,
                                              Map<String, Integer> playerPowers, int stance,
                                              int[] blockHolder, int[] energyHolder,
                                              AiRngState.Cursor targetCursor, Context ctx) {
        CardEffects.Effect ge = resolveEffect(cardId, 0);
        if (ge == null || allDead(hp)) {
            return 0;
        }
        int dealt = 0;
        if (ge.block > 0) {
            int gained = computeCardBlock(ge.block, playerPowers, ctx.relics);
            dealt += onBlockGained(gained, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
        }
        if (ge.energyGain > 0) {
            energyHolder[0] += ge.energyGain;
        }
        for (Map.Entry<String, Integer> p : ge.powers.entrySet()) {
            addPower(playerPowers, p.getKey(), p.getValue());
        }
        if (ge.damage > 0) {
            int hits = Math.max(1, ge.hits);
            int[] dummySelf = new int[] { 999, 0 };
            boolean[] dummyRs = new boolean[] { false };
            int[] dummyClay = new int[] { 0 };
            if (ge.allEnemies) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        dealt += applyPlayerAttack(hp, enemyBlock, enemyPowers, i, ge.damage, hits, ge, cardId,
                                playerPowers, stance, 0, blockHolder, dummySelf, dummyRs, dummyClay, false, ctx);
                    }
                }
            } else if (isRandomTargetAttack(cardId) && targetCursor != null) {
                for (int h = 0; h < hits; h++) {
                    int rt = CardGenReplay.pickRandomAliveEnemy(targetCursor, hp);
                    if (rt >= 0) {
                        dealt += applyPlayerAttack(hp, enemyBlock, enemyPowers, rt, ge.damage, 1, ge, cardId,
                                playerPowers, stance, 0, blockHolder, dummySelf, dummyRs, dummyClay, false, ctx);
                    }
                }
            } else {
                int tgt = lowestHpAlive(hp);
                if (tgt >= 0 && hp[tgt] > 0) {
                    dealt += applyPlayerAttack(hp, enemyBlock, enemyPowers, tgt, ge.damage, hits, ge, cardId,
                            playerPowers, stance, 0, blockHolder, dummySelf, dummyRs, dummyClay, false, ctx);
                    if (ge.vulnerable > 0 && hp[tgt] > 0) {
                        applyDebuff(enemyPowers[tgt], PowerIds.VULNERABLE, ge.vulnerable);
                    }
                    if (ge.weak > 0 && hp[tgt] > 0) {
                        applyDebuff(enemyPowers[tgt], PowerIds.WEAK, ge.weak);
                    }
                }
            }
        }
        return dealt;
    }

    /** 状态/诅咒牌（Fire Breathing 与 Evolve 的触发条件）。 */
    private static boolean isStatusCard(String cardId) {
        if (cardId == null) {
            return false;
        }
        return "Wound".equals(cardId) || "Dazed".equals(cardId) || "Burn".equals(cardId)
                || "Slimed".equals(cardId) || "Void".equals(cardId)
                || "AscendersBane".equals(cardId) || "Ascender's Bane".equals(cardId)
                || "CurseOfTheBell".equals(cardId) || "Necronomicurse".equals(cardId)
                || "Regret".equals(cardId) || "Doubt".equals(cardId) || "Shame".equals(cardId)
                || "Decay".equals(cardId) || "Clumsy".equals(cardId)
                || "Injury".equals(cardId) || "Writhe".equals(cardId)
                || "Normality".equals(cardId) || "Pain".equals(cardId)
                || "Parasite".equals(cardId);
    }

    /** 已知的不可打出状态/诅咒牌（不计为未建模牌，避免 A10+ 进阶之灾每场误报）。 */
    private static boolean isKnownUnplayableCard(String cardId) {
        if (cardId == null) {
            return false;
        }
        return "AscendersBane".equals(cardId) || "Ascender's Bane".equals(cardId)
                || "Dazed".equals(cardId) || "Wound".equals(cardId) || "Burn".equals(cardId)
                || "Void".equals(cardId) || "Clumsy".equals(cardId) || "Injury".equals(cardId)
                || "Writhe".equals(cardId) || "Parasite".equals(cardId)
                || "Regret".equals(cardId) || "Doubt".equals(cardId) || "Shame".equals(cardId)
                || "Decay".equals(cardId) || "Pain".equals(cardId) || "Normality".equals(cardId)
                || "CurseOfTheBell".equals(cardId) || "Necronomicurse".equals(cardId);
    }

    /** 回合结束留在手牌中会自动消耗的虚无状态/诅咒牌。 */
    private static boolean isEtherealUnplayable(String cardId) {
        return "AscendersBane".equals(cardId) || "Ascender's Bane".equals(cardId)
                || "Dazed".equals(cardId) || "Void".equals(cardId) || "Clumsy".equals(cardId);
    }

    /** Clash：手牌里还有非攻击牌就不能打。 */
    private static boolean allHandCardsAreAttacks(List<HandEntry> hand, boolean[] used) {
        for (int i = 0; i < hand.size(); i++) {
            if (used != null && i < used.length && used[i]) {
                continue;
            }
            HandEntry entry = hand.get(i);
            if (entry.effect == null) {
                return false;
            }
            if (entry.effect.flag("attack") == 0) {
                return false;
            }
        }
        return true;
    }

    /** Juggernaut：获得格挡时对一个存活敌人造成伤害（取当前血量最低者，保证确定性）。 */
    private static int juggernautDamage(int[] hp, int[] enemyBlock,
                                        Map<String, Integer>[] enemyPowers,
                                        Map<String, Integer> playerPowers) {
        int amount = power(playerPowers, PowerIds.JUGGERNAUT);
        if (amount <= 0) {
            return 0;
        }
        int target = -1;
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0 && (target < 0 || hp[i] < hp[target])) {
                target = i;
            }
        }
        return target < 0 ? 0 : applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, target, amount);
    }

    /**
     * 敌人单段攻击伤害唯一真源（缺陷 B 铁律）：
     * 模拟层、DAMAGE_CHECK 核对、AUTO_PAUSE 均必须走此唯一函数，禁止外部自行 +str 或 ×1.5。
     */
    static int computeEnemyPerHitDamage(int baseDmg,
                                        int enemyStr,
                                        int enemyWeak,
                                        int playerVuln,
                                        int stance,
                                        boolean paperCrane,
                                        boolean oddMushroom,
                                        boolean playerIntangible) {
        if (baseDmg < 0) {
            return -1;
        }
        float dmg = baseDmg + enemyStr;
        if (enemyWeak > 0) {
            dmg *= paperCrane ? 0.6f : 0.75f;
        }
        if (playerVuln > 0) {
            dmg *= oddMushroom ? 1.25f : 1.5f;
        }
        if (stance == ClassMechanics.STANCE_WRATH) {
            dmg *= 2.0f;
        }
        int perHit = Math.max(0, (int) Math.floor(dmg));
        if (playerIntangible && perHit > 1) {
            perHit = 1;
        }
        return perHit;
    }

    /** 从能力表解包后委托唯一真源 computeEnemyPerHitDamage。 */
    static int computeEnemyPerHitDamage(int baseDmg,
                                        Map<String, Integer> enemyPowers,
                                        Map<String, Integer> playerPowers,
                                        int stance,
                                        RelicEffects.ActiveRelics relics) {
        return computeEnemyPerHitDamage(
                baseDmg,
                power(enemyPowers, PowerIds.STRENGTH),
                power(enemyPowers, PowerIds.WEAK),
                power(playerPowers, PowerIds.VULNERABLE),
                stance,
                relics != null && relics.paperCrane,
                relics != null && relics.oddMushroom,
                power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0);
    }

    /** 构造一条贪心“全防御（格挡/无实体/退愤怒/虚弱）”基线动作序列（缺陷 G#4）。 */
    private static List<Action> buildAllDefensePlan(State state, Context ctx) {
        List<Action> plan = new ArrayList<Action>();
        int remEnergy = state.energy;
        boolean[] used = new boolean[state.hand.size()];
        boolean corruption = power(state.playerPowers, PowerIds.CORRUPTION) > 0;
        int curStance = state.stance;
        int limit = ctx.relics.velvetChoker ? 6 : MAX_ACTIONS_PER_TURN;

        for (int pick = 0; pick < limit; pick++) {
            int bestIdx = -1;
            int bestVal = 0;
            int bestCost = 0;
            for (int i = 0; i < state.hand.size(); i++) {
                if (used[i]) {
                    continue;
                }
                HandEntry entry = state.hand.get(i);
                if (entry.effect == null || entry.cost == -2) {
                    continue;
                }
                int c;
                if (entry.effect.xCost || entry.cost == -1) {
                    if (!entry.effect.hasFlag("reinforcedBody") && !entry.effect.hasFlag("malaise")) {
                        continue;
                    }
                    if (remEnergy <= 0 && !ctx.relics.chemicalX) {
                        continue;
                    }
                    c = Math.max(0, remEnergy);
                } else {
                    c = Math.max(0, entry.cost);
                    if (entry.effect.skill && corruption) {
                        c = 0;
                    }
                    if (c > remEnergy) {
                        continue;
                    }
                }
                int val = defensivePriority(entry, curStance, remEnergy, state.block, state.playerPowers, ctx.relics);
                if (val > bestVal) {
                    bestVal = val;
                    bestIdx = i;
                    bestCost = c;
                }
            }
            if (bestIdx < 0) {
                break;
            }
            HandEntry chosen = state.hand.get(bestIdx);
            used[bestIdx] = true;
            int target = chosen.effect.needsSingleTarget() ? firstAlive(state.enemyHp) : -1;
            plan.add(Action.card(chosen.id, bestCost, target, bestIdx, chosen.effect));
            remEnergy = Math.max(0, remEnergy - bestCost) + chosen.effect.energyGain;
            int st = chosen.effect.flag("stance");
            if (st != 0) {
                int ns = st < 0 ? ClassMechanics.STANCE_NEUTRAL : st;
                if (curStance == ClassMechanics.STANCE_CALM && ns != ClassMechanics.STANCE_CALM) {
                    remEnergy += ctx.relics.violetLotus ? 3 : 2;
                }
                curStance = ns;
            }
            if (chosen.effect.hasFlag("conclude") || chosen.effect.hasFlag("vault")) {
                break;
            }
        }
        return plan;
    }

    private static int defensivePriority(HandEntry entry, int curStance, int remEnergy,
                                         int curBlock, Map<String, Integer> playerPowers,
                                         RelicEffects.ActiveRelics relics) {
        CardEffects.Effect e = entry.effect;
        int score = 0;
        if (e.hasFlag("vault")) {
            score += 200;
        }
        if (e.powers.containsKey(PowerIds.INTANGIBLE_PLAYER) || e.powers.containsKey(PowerIds.BUFFER)) {
            score += 180;
        }
        if (curStance == ClassMechanics.STANCE_WRATH) {
            int st = e.flag("stance");
            if (st < 0 || st == ClassMechanics.STANCE_CALM || e.hasFlag("innerPeace") || e.hasFlag("fearNoEvil")) {
                score += 120; // 愤怒状态优先退姿态免吃 2 倍伤
            }
        }
        int blk = entry.liveBaseBlock > 0 ? entry.liveBaseBlock : e.block;
        if (e.hasFlag("reinforcedBody")) {
            blk = e.block * Math.max(1, remEnergy + (relics.chemicalX ? 2 : 0));
        }
        if (e.hasFlag("haltExtra") && curStance == ClassMechanics.STANCE_WRATH) {
            blk += e.flag("haltExtra");
        }
        if (e.hasFlag("autoShields") && curBlock > 0) {
            blk = 0;
        }
        score += blk * 4;
        if (e.doubleBlock && curBlock > 0) {
            score += curBlock * 4;
        }
        score += e.flag("channelF") * 12;
        score += e.flag("piercingWail") * 6;
        score += e.weak * 5;
        if (e.enemyStrengthDelta < 0) {
            score += (-e.enemyStrengthDelta) * 6;
        }
        if (e.energyGain > 0 && e.selfDamage == 0) {
            score += e.energyGain * 8;
        }
        return score;
    }

    private static void populateTopCandidates(List<State> finalBeam, List<State> turn1Pool,
                                              State bestState, List<CandidateSummary> out) {
        out.clear();
        int bestScore = bestState.route.score();
        Set<String> seenKeys = new HashSet<String>();
        List<State> combined = new ArrayList<State>();
        combined.add(bestState);
        if (finalBeam != null) {
            List<State> sortedBeam = new ArrayList<State>(finalBeam);
            Collections.sort(sortedBeam, new Comparator<State>() {
                @Override
                public int compare(State a, State b) {
                    return Integer.compare(a.route.score(), b.route.score());
                }
            });
            combined.addAll(sortedBeam);
        }
        if (turn1Pool != null) {
            combined.addAll(turn1Pool);
        }
        for (State s : combined) {
            if (out.size() >= 3) {
                break;
            }
            if (s == null || s.route == null || s.route.steps.isEmpty()) {
                continue;
            }
            TurnStep first = s.route.steps.get(0);
            String key = firstTurnSignature(first);
            if (!seenKeys.add(key)) {
                continue;
            }
            int sc = s.route.score();
            out.add(new CandidateSummary(
                    key,
                    new ArrayList<Action>(first.actions),
                    first.enemyLabels,
                    sc,
                    sc - bestScore,
                    first.hpAfter,
                    first.blockBeforeEnemy,
                    totalEnemyHp(first.enemyHpAfter),
                    first.lethal || s.route.killTurn > 0,
                    s.route.deadInHorizon));
        }
    }

    private static String firstTurnSignature(TurnStep step) {
        if (step == null || step.actions.isEmpty()) {
            return "(不出牌)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < step.actions.size(); i++) {
            if (i > 0) {
                sb.append("->");
            }
            Action a = step.actions.get(i);
            sb.append(a.potion ? "P:" : "C:").append(a.id);
            if (a.target >= 0) {
                sb.append('@').append(a.target);
            }
        }
        return sb.toString();
    }

    /** 格式化一条候选路线的简明中文摘要（用于面板与 PLAN 日志）。 */
    static String formatCandidateLabel(CandidateSummary cand, Map<String, String> cardNames) {
        if (cand == null || cand.firstTurnActions == null || cand.firstTurnActions.isEmpty()) {
            return "直接结束回合";
        }
        TurnStep pseudo = new TurnStep();
        pseudo.actions.addAll(cand.firstTurnActions);
        pseudo.enemyLabels = cand.enemyLabels;
        return label(pseudo, cardNames);
    }

    private static int applyPlayerAttack(int[] hp, int[] enemyBlock, Map<String, Integer>[] enemyPowers,
                                         int target, int baseDmg, int hits,
                                         CardEffects.Effect effect, String cardId,
                                         Map<String, Integer> playerPowers, int stance, int actualCost,
                                         int[] playerBlockHolder, int[] playerHpAndTaken,
                                         boolean[] redSkullHolder, int[] clayHolder,
                                         boolean penNibProc, Context ctx) {
        if (target < 0 || target >= hp.length || hp[target] <= 0) {
            return 0;
        }
        int str = power(playerPowers, PowerIds.STRENGTH);
        int vigor = power(playerPowers, PowerIds.VIGOR);
        if (vigor > 0) {
            setPower(playerPowers, PowerIds.VIGOR, 0);
        }
        float dmg = baseDmg + vigor + str * effect.strengthMultiplier;
        if (effect.hasFlag("isShiv")) {
            dmg += power(playerPowers, PowerIds.ACCURACY);
        }
        if (ctx.relics.wristBlade && actualCost == 0) {
            dmg += 4.0f;
        }
        if (ctx.relics.strikeDummy && effect.isStrikeCard(cardId)) {
            dmg += 3.0f;
        }
        if (power(playerPowers, PowerIds.WEAK) > 0 && !ctx.relics.ginger) {
            dmg *= 0.75f;
        }
        if (stance == ClassMechanics.STANCE_WRATH) {
            dmg *= 2.0f;
        } else if (stance == ClassMechanics.STANCE_DIVINITY) {
            dmg *= 3.0f;
        }
        if (power(playerPowers, PowerIds.DOUBLE_DAMAGE) > 0) {
            dmg *= 2.0f;
        }
        if (power(enemyPowers[target], PowerIds.VULNERABLE) > 0) {
            dmg *= ctx.relics.paperFrog ? 1.75f : 1.5f;
        }
        int slow = power(enemyPowers[target], PowerIds.SLOW);
        if (slow > 0) {
            dmg *= (1.0f + 0.1f * slow);
        }
        int basePerHit = Math.max(0, (int) Math.floor(dmg));
        if (penNibProc) {
            basePerHit *= 2;   // Pen Nib：第 10 次攻击伤害翻倍
        }

        int dealt = 0;
        for (int hit = 0; hit < hits; hit++) {
            if (hp[target] <= 0 || playerHpAndTaken[0] <= 0) {
                break;
            }
            int perHit = basePerHit;
            int flight = power(enemyPowers[target], PowerIds.FLIGHT);
            if (flight > 0) {
                perHit = perHit / 2;
                setPower(enemyPowers[target], PowerIds.FLIGHT, flight - 1);
            }
            if (power(enemyPowers[target], PowerIds.INTANGIBLE) > 0 && perHit > 1) {
                perHit = 1;
            }
            int blockBeforeHit = enemyBlock[target];
            int absorbed = Math.min(enemyBlock[target], perHit);
            enemyBlock[target] -= absorbed;
            if (ctx.relics.handDrill && blockBeforeHit > 0 && enemyBlock[target] == 0 && hp[target] > 0) {
                applyDebuff(enemyPowers[target], PowerIds.VULNERABLE, 2);
                if (ctx.relics.championBelt) {
                    applyDebuff(enemyPowers[target], PowerIds.WEAK, 1);
                }
            }
            int unblocked = perHit - absorbed;
            if (ctx.relics.boot && unblocked > 0 && unblocked < 5) {
                unblocked = 5;
            }
            int applied = applyEnemyHpLoss(hp, enemyPowers, target, Math.max(0, unblocked));
            dealt += applied;
            // Mode Shift（守护者）：单回合累计受伤达阈值 → 立刻切防御形态（+20 格挡 + Sharp Hide）
            if (applied > 0 && ctx.msAccum != null && ctx.msShifted != null
                    && target < ctx.msAccum.length && !ctx.msShifted[target]) {
                ctx.msAccum[target] += applied;
                int msThreshold = power(enemyPowers[target], PowerIds.MODE_SHIFT);
                if (msThreshold <= 0 && "TheGuardian".equals(ctx.msEnemyIds != null
                        && target < ctx.msEnemyIds.length ? ctx.msEnemyIds[target] : null)) {
                    msThreshold = 30;
                }
                if (msThreshold > 0 && ctx.msAccum[target] >= msThreshold) {
                    ctx.msShifted[target] = true;
                    enemyBlock[target] += 20;
                    int sharpHide = ctx.ascensionLevel >= 19 ? 4 : 3;
                    addPower(enemyPowers[target], PowerIds.SHARP_HIDE, sharpHide);
                    if (ctx.diag != null) {
                        ctx.diag.append("    MODESHIFT target=").append(target)
                                .append(" accum=").append(ctx.msAccum[target])
                                .append(" block=+20 sharpHide=").append(sharpHide)
                                .append('\n');
                    }
                }
            }

            // 观者：停手（BlockReturnPower）每次受攻击命中即赋予玩家格挡
            int blkRet = power(enemyPowers[target], PowerIds.BLOCK_RETURN);
            if (blkRet > 0) {
                dealt += onBlockGained(blkRet, playerBlockHolder, hp, enemyBlock, enemyPowers, playerPowers);
            }

            if (applied > 0) {
                // 静默猎手：涂毒（Envenom）造成未格挡攻击伤害时上毒
                int envenom = power(playerPowers, PowerIds.ENVENOM);
                if (envenom > 0 && hp[target] > 0) {
                    applyDebuff(enemyPowers[target], PowerIds.POISON,
                            envenom + (ctx.relics.snakeSkull ? 1 : 0));
                }
                int ePlated = power(enemyPowers[target], PowerIds.PLATED_ARMOR);
                if (ePlated > 0) {
                    setPower(enemyPowers[target], PowerIds.PLATED_ARMOR, ePlated - 1);
                }
                // Curl Up（虱虫）：第一次受伤获得格挡，随后失效
                int curlUp = power(enemyPowers[target], PowerIds.CURL_UP);
                if (curlUp > 0) {
                    enemyBlock[target] += curlUp;
                    setPower(enemyPowers[target], PowerIds.CURL_UP, 0);
                }
                // Malleable：受伤获得格挡，层数 +1
                int malleable = power(enemyPowers[target], PowerIds.MALLEABLE);
                if (malleable > 0) {
                    enemyBlock[target] += malleable;
                    addPower(enemyPowers[target], PowerIds.MALLEABLE, 1);
                }
                // Angry：受伤获得力量
                int angry = power(enemyPowers[target], PowerIds.ANGRY);
                if (angry > 0) {
                    addPower(enemyPowers[target], PowerIds.STRENGTH, angry);
                }
                // Shifting（过渡体）：本回合受伤降低等量力量
                if (power(enemyPowers[target], PowerIds.SHIFTING) > 0) {
                    addPower(enemyPowers[target], PowerIds.STRENGTH, -applied);
                }
            }
            // 被打死：Spore Cloud 给玩家上易伤
            if (hp[target] <= 0) {
                int spores = power(enemyPowers[target], PowerIds.SPORE_CLOUD);
                if (spores > 0) {
                    addPower(playerPowers, PowerIds.VULNERABLE, spores);
                }
            }

            int enemyThorns = power(enemyPowers[target], PowerIds.THORNS)
                    + power(enemyPowers[target], PowerIds.SHARP_HIDE);
            if (enemyThorns > 0) {
                int thornsDmg = enemyThorns;
                if (power(playerPowers, PowerIds.INTANGIBLE_PLAYER) > 0 && thornsDmg > 1) {
                    thornsDmg = 1;
                }
                int pAbs = Math.min(playerBlockHolder[0], thornsDmg);
                playerBlockHolder[0] -= pAbs;
                int pUnblocked = thornsDmg - pAbs;
                if (ctx.relics.tungstenRod && pUnblocked > 0) {
                    pUnblocked -= 1;
                }
                int pLoss = Math.min(playerHpAndTaken[0], pUnblocked);
                playerHpAndTaken[0] -= pLoss;
                playerHpAndTaken[1] += pLoss;
                if (pLoss > 0) {
                    if (ctx.relics.selfFormingClay) {
                        clayHolder[0] += 3;
                    }
                    if (ctx.relics.redSkull && !redSkullHolder[0]
                            && playerHpAndTaken[0] > 0 && playerHpAndTaken[0] <= ctx.playerMaxHp / 2) {
                        redSkullHolder[0] = true;
                        addPower(playerPowers, PowerIds.STRENGTH, 3);
                    }
                }
            }
        }
        return dealt;
    }

    /** P0：弃牌堆洗回抽牌堆（与 STS1 CardGroup.shuffle(shuffleRng) 逐位一致；无 shuffleRng 时保序）。 */
    private static void reshuffleDiscardIntoDraw(State next, AiRngState.Cursor shuffleCursor) {
        List<HandEntry> pool = new ArrayList<HandEntry>(next.discard);
        next.discard.clear();
        if (shuffleCursor != null) {
            // CardGroup.group 尾部为牌顶，先按 STS1 shuffle，再逆序成“索引 0 = 下一张抽到”
            shuffleCursor.shuffleList(pool);
            Collections.reverse(pool);
        }
        next.draw = pool;
        next.drawIndex = 0;
    }

    /** #1 回合内抽牌堆洗牌（与 reshuffleDiscardIntoDraw 完全同构）。 */
    private static void reshuffleWorkingDiscard(List<HandEntry> workingDraw,
                                                List<HandEntry> workingDiscard,
                                                AiRngState.Cursor shuffleCursor) {
        List<HandEntry> pool = new ArrayList<HandEntry>(workingDiscard);
        workingDiscard.clear();
        if (shuffleCursor != null) {
            shuffleCursor.shuffleList(pool);
            Collections.reverse(pool);
        }
        workingDraw.clear();
        workingDraw.addAll(pool);
    }

    /**
     * #1 回合内真抽牌实时结算：
     * - 从 workingDraw 抽出最多 count 张牌进入 turnHand（受手牌上限 10 约束）；
     * - 抽空时通过 shuffleCursor 真洗牌，立即触发算盘 +6 格挡与日晷 +2 费；
     * - 抽到状态/诅咒牌立即触发火焰吐息（全屏伤害）、进化（追加抽牌）与虚空（-1 费）。
     * drawState = [workingDrawIdx, handLeft, block, energy, shuffleCount, sundialCount, dealt]
     */
    private static void drainMidTurnDraw(int count, boolean blockMoreDraw,
                                         List<HandEntry> turnHand,
                                         List<HandEntry> workingDraw,
                                         List<HandEntry> workingDiscard,
                                         AiRngState.Cursor shuffleCursor,
                                         Map<String, Integer> playerPowers,
                                         int[] hp, int[] enemyBlock,
                                         Map<String, Integer>[] enemyPowers,
                                         int[] drawState, Context ctx) {
        int pending = count;
        int fb = power(playerPowers, PowerIds.FIRE_BREATHING);
        int evolve = power(playerPowers, PowerIds.EVOLVE);
        while (pending > 0 && drawState[1] < 10) {
            if (drawState[0] >= workingDraw.size()) {
                if (workingDiscard.isEmpty()) {
                    break;
                }
                reshuffleWorkingDiscard(workingDraw, workingDiscard, shuffleCursor);
                drawState[0] = 0;
                drawState[4]++; // shuffleCount
                if (ctx.relics.theAbacus) {
                    drawState[2] += 6; // block
                }
                if (ctx.relics.sundial) {
                    drawState[5]++; // sundialCount
                    if (drawState[5] % 3 == 0) {
                        drawState[3] += 2; // energy
                    }
                }
            }
            if (drawState[0] >= workingDraw.size()) {
                break;
            }
            HandEntry drawn = workingDraw.get(drawState[0]++);
            turnHand.add(drawn);
            drawState[1]++; // handLeft
            pending--;
            if (isStatusCard(drawn.id)) {
                if (fb > 0) {
                    for (int i = 0; i < hp.length; i++) {
                        if (hp[i] > 0) {
                            drawState[6] += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, fb);
                        }
                    }
                }
                if (evolve > 0 && !blockMoreDraw) {
                    pending += evolve;
                }
                if ("Void".equals(drawn.id)) {
                    drawState[3] = Math.max(0, drawState[3] - 1);
                }
            }
        }
    }

    private static int classSetupScore(State s) {
        int base = s.route.ongoingValueCount() * 3
                + power(s.playerPowers, PowerIds.STRENGTH)
                + power(s.playerPowers, PowerIds.DEXTERITY)
                + power(s.playerPowers, PowerIds.FOCUS) * 2
                + (s.orbs != null ? s.orbs.count : 0)
                + power(s.playerPowers, PowerIds.AFTER_IMAGE) * 2
                + power(s.playerPowers, PowerIds.NOXIOUS_FUMES)
                + power(s.playerPowers, PowerIds.MENTAL_FORTRESS)
                + power(s.playerPowers, PowerIds.RUSHDOWN) * 2
                + power(s.playerPowers, PowerIds.DEVOTION) * 2
                + (s.stance == ClassMechanics.STANCE_CALM ? 2 : 0);
        return base - s.route.statusCardsAdded - s.route.playerStatLoss;
    }

    private static boolean isOnlyAttackInHand(List<HandEntry> hand, boolean[] used, int selfIdx) {
        for (int i = 0; i < hand.size(); i++) {
            if (i == selfIdx || used[i]) {
                continue;
            }
            HandEntry other = hand.get(i);
            if (other.effect != null && other.effect.flag("attack") != 0) {
                return false;
            }
        }
        return true;
    }

    private static int lowestHpAlive(int[] hp) {
        int best = -1;
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0 && (best < 0 || hp[i] < hp[best])) {
                best = i;
            }
        }
        return best;
    }

    /** 获得格挡时的统一回调：叠加格挡 + 势不可挡（Juggernaut）+ 摆手（Wave of the Hand）。 */
    private static int onBlockGained(int addedBlock, int[] blockHolder,
                                     int[] hp, int[] enemyBlock,
                                     Map<String, Integer>[] enemyPowers,
                                     Map<String, Integer> playerPowers) {
        if (addedBlock <= 0) {
            return 0;
        }
        blockHolder[0] += addedBlock;
        int wave = power(playerPowers, PowerIds.WAVE_OF_THE_HAND);
        if (wave > 0) {
            applyDebuffToTargets(hp, enemyPowers, true, -1, PowerIds.WEAK, wave);
        }
        return juggernautDamage(hp, enemyBlock, enemyPowers, playerPowers);
    }

    /** 敌人死亡连锁：尸爆（CorpseExplosion）全体造成目标最大生命伤害；样本（The Specimen）转移剧毒。 */
    private static int handleEnemyDeaths(boolean[] aliveBefore, int[] hp, int[] enemyBlock,
                                         Map<String, Integer>[] enemyPowers, Context ctx) {
        int totalDealt = 0;
        boolean[] processed = new boolean[hp.length];
        for (int i = 0; i < hp.length; i++) {
            if (!aliveBefore[i]) {
                processed[i] = true;
            }
        }
        boolean progressed = true;
        while (progressed) {
            progressed = false;
            for (int i = 0; i < hp.length; i++) {
                if (!processed[i] && hp[i] <= 0) {
                    processed[i] = true;
                    progressed = true;
                    int ce = power(enemyPowers[i], PowerIds.CORPSE_EXPLOSION);
                    if (ce > 0) {
                        int maxHp = (ctx.enemyMaxHp != null && i < ctx.enemyMaxHp.length) ? ctx.enemyMaxHp[i] : 0;
                        int boom = ce * maxHp;
                        if (boom > 0) {
                            for (int j = 0; j < hp.length; j++) {
                                if (hp[j] > 0) {
                                    totalDealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, j, boom);
                                }
                            }
                        }
                    }
                    if (ctx.relics.theSpecimen) {
                        int deadPoison = power(enemyPowers[i], PowerIds.POISON);
                        if (deadPoison > 0) {
                            int tgt = lowestHpAlive(hp);
                            if (tgt >= 0) {
                                applyDebuff(enemyPowers[tgt], PowerIds.POISON, deadPoison);
                            }
                        }
                    }
                }
            }
        }
        return totalDealt;
    }

    private static int channelOrb(ClassMechanics.OrbBelt orbs, int orbType, int darkInit,
                                  int[] hp, int[] enemyBlock, Map<String, Integer>[] enemyPowers,
                                  Map<String, Integer> playerPowers,
                                  int[] blockHolder, int[] energyHolder,
                                  int[] channeledCounters, Context ctx) {
        if (orbs == null || orbs.maxOrbs <= 0) {
            return 0;
        }
        int dealt = 0;
        if (orbs.count >= orbs.maxOrbs) {
            int[] popped = new int[2];
            if (orbs.popFirst(popped)) {
                dealt += applyOrbEvoke(popped[0], popped[1], hp, enemyBlock, enemyPowers,
                        playerPowers, blockHolder, energyHolder, ctx);
            }
        }
        orbs.push(orbType, darkInit);
        if (orbType == ClassMechanics.ORB_FROST) {
            channeledCounters[0]++;
        } else if (orbType == ClassMechanics.ORB_LIGHTNING) {
            channeledCounters[1]++;
        }
        return dealt;
    }

    private static int applyOrbEvoke(int orbType, int darkVal,
                                     int[] hp, int[] enemyBlock, Map<String, Integer>[] enemyPowers,
                                     Map<String, Integer> playerPowers,
                                     int[] blockHolder, int[] energyHolder, Context ctx) {
        int focus = power(playerPowers, PowerIds.FOCUS);
        if (orbType == ClassMechanics.ORB_LIGHTNING) {
            int base = Math.max(0, 8 + focus);
            return dealOrbDamage(base, power(playerPowers, PowerIds.ELECTRO) > 0, hp, enemyBlock, enemyPowers);
        }
        if (orbType == ClassMechanics.ORB_FROST) {
            int blk = Math.max(0, 5 + focus);
            return onBlockGained(blk, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
        }
        if (orbType == ClassMechanics.ORB_DARK) {
            return dealOrbDamage(Math.max(0, darkVal), false, hp, enemyBlock, enemyPowers);
        }
        if (orbType == ClassMechanics.ORB_PLASMA) {
            energyHolder[0] += 2;
            return 0;
        }
        return 0;
    }

    private static int applyOrbPassive(int orbType, int idx, ClassMechanics.OrbBelt orbs, boolean isStartOfTurn,
                                       int[] hp, int[] enemyBlock, Map<String, Integer>[] enemyPowers,
                                       Map<String, Integer> playerPowers,
                                       int[] blockHolder, int[] energyHolder, Context ctx) {
        int focus = power(playerPowers, PowerIds.FOCUS);
        if (orbType == ClassMechanics.ORB_LIGHTNING) {
            int base = Math.max(0, 3 + focus);
            return dealOrbDamage(base, power(playerPowers, PowerIds.ELECTRO) > 0, hp, enemyBlock, enemyPowers);
        }
        if (orbType == ClassMechanics.ORB_FROST) {
            int blk = Math.max(0, 2 + focus);
            return onBlockGained(blk, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
        }
        if (orbType == ClassMechanics.ORB_DARK) {
            orbs.darkValues[idx] += Math.max(0, 6 + focus);
            return 0;
        }
        if (orbType == ClassMechanics.ORB_PLASMA && isStartOfTurn) {
            energyHolder[0] += 1;
            return 0;
        }
        return 0;
    }

    private static int dealOrbDamage(int baseDmg, boolean allEnemies, int[] hp, int[] enemyBlock,
                                     Map<String, Integer>[] enemyPowers) {
        if (baseDmg <= 0) {
            return 0;
        }
        int dealt = 0;
        if (allEnemies) {
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    int d = power(enemyPowers[i], PowerIds.LOCK_ON) > 0 ? (int) Math.floor(baseDmg * 1.5f) : baseDmg;
                    dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, d);
                }
            }
        } else {
            int tgt = lowestHpAlive(hp);
            if (tgt >= 0) {
                int d = power(enemyPowers[tgt], PowerIds.LOCK_ON) > 0 ? (int) Math.floor(baseDmg * 1.5f) : baseDmg;
                dealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, tgt, d);
            }
        }
        return dealt;
    }

    private static int enterStance(int newStance, int[] stanceHolder,
                                   int[] energyHolder, int[] blockHolder, int[] midTurnDrawHolder,
                                   boolean blockMoreDraw, int[] hp, int[] enemyBlock,
                                   Map<String, Integer>[] enemyPowers,
                                   Map<String, Integer> playerPowers, Context ctx) {
        int prev = stanceHolder[0];
        if (prev == newStance) {
            return 0;
        }
        int dealt = 0;
        if (prev == ClassMechanics.STANCE_CALM) {
            energyHolder[0] += ctx.relics.violetLotus ? 3 : 2;
        }
        int mf = power(playerPowers, PowerIds.MENTAL_FORTRESS);
        if (mf > 0) {
            dealt += onBlockGained(mf, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
        }
        stanceHolder[0] = newStance;
        if (newStance == ClassMechanics.STANCE_WRATH) {
            int rush = power(playerPowers, PowerIds.RUSHDOWN);
            if (rush > 0 && !blockMoreDraw) {
                midTurnDrawHolder[0] += rush;
            }
        } else if (newStance == ClassMechanics.STANCE_DIVINITY) {
            energyHolder[0] += 3;
        }
        return dealt;
    }

    private static int gainMantra(int amount, int[] mantraTotalHolder, int[] stanceHolder,
                                  int[] energyHolder, int[] blockHolder, int[] midTurnDrawHolder,
                                  boolean blockMoreDraw, int[] hp, int[] enemyBlock,
                                  Map<String, Integer>[] enemyPowers,
                                  Map<String, Integer> playerPowers, Context ctx) {
        if (amount <= 0) {
            return 0;
        }
        mantraTotalHolder[0] += amount;
        int cur = power(playerPowers, PowerIds.MANTRA) + amount;
        int dealt = 0;
        while (cur >= 10) {
            cur -= 10;
            dealt += enterStance(ClassMechanics.STANCE_DIVINITY, stanceHolder, energyHolder, blockHolder,
                    midTurnDrawHolder, blockMoreDraw, hp, enemyBlock, enemyPowers, playerPowers, ctx);
        }
        setPower(playerPowers, PowerIds.MANTRA, cur);
        return dealt;
    }

    /** 结算回合中衍生的小刀（Blade Dance / Cloak And Dagger / Storm of Steel / CunningPotion）。 */
    private static int fireGeneratedShivs(int count, boolean upgraded, int preferredTarget,
                                          int[] hp, int[] enemyBlock, Map<String, Integer>[] enemyPowers,
                                          Map<String, Integer> playerPowers, int stance,
                                          int[] blockHolder, int[] energyHolder, int[] midTurnDrawHolder,
                                          boolean blockMoreDraw, int[] playerHpAndTaken,
                                          boolean[] redSkullHolder, int[] clayHolder,
                                          int[] counters, Context ctx) {
        CardEffects.Effect shivEff = CardEffects.of("Shiv", upgraded ? 1 : 0);
        if (shivEff == null || count <= 0) {
            return 0;
        }
        int totalDealt = 0;
        for (int s = 0; s < count && playerHpAndTaken[0] > 0 && !allDead(hp); s++) {
            int tgt = (preferredTarget >= 0 && preferredTarget < hp.length && hp[preferredTarget] > 0)
                    ? preferredTarget : lowestHpAlive(hp);
            if (tgt < 0) {
                break;
            }
            // counters: [0]=atkCount, [1]=penNib, [2]=nunchaku, [3]=fan, [4]=kunai, [5]=shuriken, [6]=attacksPlayedThisTurn
            counters[0]++;
            counters[6]++;
            boolean penNibProc = false;
            if (power(playerPowers, PowerIds.PEN_NIB) > 0) {
                setPower(playerPowers, PowerIds.PEN_NIB, 0);
                counters[1] = 0;
                penNibProc = true;
            } else if (ctx.relics.penNib) {
                counters[1]++;
                if (counters[1] >= 10) {
                    counters[1] = 0;
                    penNibProc = true;
                }
            }
            if (ctx.relics.nunchaku && (++counters[2]) % 10 == 0) { energyHolder[0] += 1; }
            if (ctx.relics.ornamentalFan && (++counters[3]) % 3 == 0) {
                totalDealt += onBlockGained(4, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
            }
            if (ctx.relics.kunai && (++counters[4]) % 3 == 0) { addPower(playerPowers, PowerIds.DEXTERITY, 1); }
            if (ctx.relics.shuriken && (++counters[5]) % 3 == 0) { addPower(playerPowers, PowerIds.STRENGTH, 1); }
            if (ctx.relics.duality) {
                addPower(playerPowers, PowerIds.DEXTERITY, 1);
                addPower(playerPowers, PowerIds.LOSE_DEXTERITY, 1);
            }
            int ai = power(playerPowers, PowerIds.AFTER_IMAGE);
            if (ai > 0) {
                totalDealt += onBlockGained(ai, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
            }
            int tc = power(playerPowers, PowerIds.THOUSAND_CUTS);
            if (tc > 0) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        totalDealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, tc);
                    }
                }
            }
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    int ck = power(enemyPowers[i], PowerIds.CHOKE);
                    if (ck > 0) {
                        int cd = power(enemyPowers[i], PowerIds.INTANGIBLE) > 0 ? 1 : ck;
                        int ap = applyEnemyHpLoss(hp, enemyPowers, i, cd);
                        totalDealt += ap;
                    }
                }
            }
            // 小刀自动消耗：触发 Feel No Pain / Dark Embrace / Charon's Ashes
            int fnp = power(playerPowers, PowerIds.FEEL_NO_PAIN);
            if (fnp > 0) {
                totalDealt += onBlockGained(fnp, blockHolder, hp, enemyBlock, enemyPowers, playerPowers);
            }
            int de = power(playerPowers, PowerIds.DARK_EMBRACE);
            if (de > 0 && !blockMoreDraw) {
                midTurnDrawHolder[0] += de;
            }
            if (ctx.relics.charonsAshes) {
                for (int i = 0; i < hp.length; i++) {
                    if (hp[i] > 0) {
                        totalDealt += applyThornsDamageToEnemy(hp, enemyBlock, enemyPowers, i, 3);
                    }
                }
            }
            if (hp[tgt] > 0 && playerHpAndTaken[0] > 0) {
                boolean[] aliveB = snapshotAlive(hp);
                totalDealt += applyPlayerAttack(hp, enemyBlock, enemyPowers, tgt,
                        shivEff.damage, 1, shivEff, "Shiv",
                        playerPowers, stance, 0,
                        blockHolder, playerHpAndTaken, redSkullHolder, clayHolder, penNibProc, ctx);
                totalDealt += handleEnemyDeaths(aliveB, hp, enemyBlock, enemyPowers, ctx);
            }
        }
        return totalDealt;
    }

    private static int applyThornsDamageToEnemy(int[] hp, int[] enemyBlock,
                                                Map<String, Integer>[] enemyPowers,
                                                int target, int amount) {
        if (target < 0 || target >= hp.length || hp[target] <= 0 || amount <= 0) {
            return 0;
        }
        int dmg = amount;
        if (power(enemyPowers[target], PowerIds.INTANGIBLE) > 0 && dmg > 1) {
            dmg = 1;
        }
        int absorbed = Math.min(enemyBlock[target], dmg);
        enemyBlock[target] -= absorbed;
        int applied = applyEnemyHpLoss(hp, enemyPowers, target, Math.max(0, dmg - absorbed));
        return applied;
    }

    /** 敌人扣血唯一入口：统一应用 CorruptHeart Invincible 每回合伤害上限并递减剩余额度。 */
    private static int applyEnemyHpLoss(int[] hp, Map<String, Integer>[] enemyPowers, int target, int rawHpLoss) {
        if (rawHpLoss <= 0 || target < 0 || target >= hp.length || hp[target] <= 0) {
            return 0;
        }
        int applied = Math.min(hp[target], rawHpLoss);
        Integer inv = enemyPowers[target].get(PowerIds.INVINCIBLE);
        if (inv != null) {
            int left = Math.max(0, inv.intValue());
            if (applied > left) {
                applied = left;
            }
            enemyPowers[target].put(PowerIds.INVINCIBLE, left - applied);
        }
        hp[target] -= applied;
        return applied;
    }

    /** U6：动态分裂产生的子体描述。 */
    private static final class SpawnedEnemy {
        final String id;
        final String label;
        final int hp;
        final int maxHp;
        final Map<String, Integer> powers;

        SpawnedEnemy(String id, String label, int hp, boolean hasSplit) {
            this.id = id;
            this.label = label;
            this.hp = Math.max(1, hp);
            this.maxHp = Math.max(1, hp);
            this.powers = new HashMap<String, Integer>();
            if (hasSplit) {
                this.powers.put(PowerIds.SPLIT, 1);
            }
        }
    }

    /** U6：判断史莱姆家族敌人是否达到 <= 50% 最大生命值的分裂阈值。 */
    private static boolean willSplitThisTurn(int curHp, int maxHp, String enemyId, Map<String, Integer> powers) {
        if (curHp <= 0 || maxHp <= 0 || curHp > maxHp / 2) {
            return false;
        }
        return PowerIds.isModeledSplitEnemy(enemyId);
    }

    /** U6：按 STS1 实机规则生成两只子体（SlimeBoss→Acid_L+Spike_L，Large→2 Medium，支持链式分裂）。 */
    private static void appendSplitChildren(String parentId, int childHp, List<SpawnedEnemy> out) {
        if ("SlimeBoss".equals(parentId)) {
            out.add(new SpawnedEnemy("AcidSlime_L", "大酸液史莱姆", childHp, true));
            out.add(new SpawnedEnemy("SpikeSlime_L", "大尖刺史莱姆", childHp, true));
        } else if ("AcidSlime_L".equals(parentId)) {
            out.add(new SpawnedEnemy("AcidSlime_M", "中酸液史莱姆", childHp, false));
            out.add(new SpawnedEnemy("AcidSlime_M", "中酸液史莱姆", childHp, false));
        } else if ("SpikeSlime_L".equals(parentId)) {
            out.add(new SpawnedEnemy("SpikeSlime_M", "中尖刺史莱姆", childHp, false));
            out.add(new SpawnedEnemy("SpikeSlime_M", "中尖刺史莱姆", childHp, false));
        }
    }

    private static void applyDebuffToTargets(int[] hp, Map<String, Integer>[] enemyPowers,
                                             boolean allEnemies, int target,
                                             String powerId, int delta) {
        if (allEnemies) {
            for (int i = 0; i < hp.length; i++) {
                if (hp[i] > 0) {
                    applyDebuff(enemyPowers[i], powerId, delta);
                }
            }
        } else if (target >= 0 && target < hp.length && hp[target] > 0) {
            applyDebuff(enemyPowers[target], powerId, delta);
        }
    }

    private static void applyDebuff(Map<String, Integer> powers, String powerId, int delta) {
        if (delta == 0) {
            return;
        }
        int artifact = power(powers, PowerIds.ARTIFACT);
        if (artifact > 0) {
            setPower(powers, PowerIds.ARTIFACT, artifact - 1);
            return;
        }
        addPower(powers, powerId, delta);
    }

    private static int power(Map<String, Integer> powers, String id) {
        Integer value = powers.get(id);
        return value != null ? value : 0;
    }

    private static void addPower(Map<String, Integer> powers, String id, int delta) {
        if (delta == 0) {
            return;
        }
        int next = power(powers, id) + delta;
        if (next == 0) {
            powers.remove(id);
        } else {
            powers.put(id, next);
        }
    }

    private static void setPower(Map<String, Integer> powers, String id, int value) {
        if (value == 0) {
            powers.remove(id);
        } else {
            powers.put(id, value);
        }
    }

    private static void decrementPower(Map<String, Integer> powers, String id) {
        int cur = power(powers, id);
        if (cur > 1) {
            powers.put(id, cur - 1);
        } else if (cur == 1) {
            powers.remove(id);
        }
    }

    private static Map<String, Integer> copyPowers(Map<String, Integer> src) {
        return new HashMap<String, Integer>(src);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer>[] newPowerArray(int length) {
        Map<String, Integer>[] arr = (Map<String, Integer>[]) new Map[length];
        for (int i = 0; i < length; i++) {
            arr[i] = new HashMap<String, Integer>();
        }
        return arr;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer>[] copyPowerArray(Map<String, Integer>[] src) {
        Map<String, Integer>[] copy = (Map<String, Integer>[]) new Map[src.length];
        for (int i = 0; i < src.length; i++) {
            copy[i] = new HashMap<String, Integer>(src[i]);
        }
        return copy;
    }

    private static int resolveTarget(int target, int[] hp) {
        if (target >= 0 && target < hp.length && hp[target] > 0) {
            return target;
        }
        return firstAlive(hp);
    }

    private static int firstAlive(int[] hp) {
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0) {
                return i;
            }
        }
        return -1;
    }

    private static boolean[] snapshotAlive(int[] hp) {
        boolean[] alive = new boolean[hp.length];
        for (int i = 0; i < hp.length; i++) {
            alive[i] = hp[i] > 0;
        }
        return alive;
    }

    private static void recordKills(boolean[] aliveBefore, int[] hpAfter, String[] labels, List<String> out) {
        for (int i = 0; i < hpAfter.length; i++) {
            if (aliveBefore[i] && hpAfter[i] <= 0) {
                String name = (labels != null && i < labels.length && labels[i] != null)
                        ? labels[i] : ("#" + (i + 1));
                out.add(name);
            }
        }
    }

    private static boolean allDead(int[] hp) {
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0) {
                return false;
            }
        }
        return true;
    }

    private static int totalEnemyStrength(int[] hp, Map<String, Integer>[] enemyPowers) {
        if (hp == null || enemyPowers == null) {
            return 0;
        }
        int sum = 0;
        for (int i = 0; i < hp.length && i < enemyPowers.length; i++) {
            if (hp[i] > 0) {
                sum += Math.max(0, power(enemyPowers[i], PowerIds.STRENGTH));
            }
        }
        return sum;
    }

    private static int totalEnemyHp(int[] hp) {
        if (hp == null) {
            return 0;
        }
        int sum = 0;
        for (int v : hp) {
            if (v > 0) {
                sum += v;
            }
        }
        return sum;
    }

    private static int countAlive(int[] hp) {
        int alive = 0;
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0) {
                alive++;
            }
        }
        return alive;
    }

    private static List<Integer> targetOptions(State state, boolean needsTarget) {
        List<Integer> options = new ArrayList<Integer>();
        if (!needsTarget) {
            options.add(-1);
            return options;
        }
        Set<String> signatures = new HashSet<String>();
        for (int i = 0; i < state.enemyHp.length; i++) {
            if (state.enemyHp[i] <= 0) {
                continue;
            }
            StringBuilder sig = new StringBuilder(64);
            sig.append(state.enemyHp[i]).append('/')
               .append(state.enemyBlock[i]).append('/')
               .append(state.enemyIntentBase[i]).append('x')
               .append(state.enemyIntentHits[i]).append('/')
               .append(state.enemyIds[i]).append('/');
            appendPowersSignature(sig, state.enemyPowers[i]);
            if (signatures.add(sig.toString())) {
                options.add(i);
            }
        }
        if (options.isEmpty()) {
            options.add(-1);
        }
        return options;
    }

    private static String signatureOf(State state) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(state.hp).append('|').append(state.block).append('|')
          .append(state.energy).append('|').append(state.drawIndex).append('|')
          .append(state.rampageBonus).append('/').append(state.penNibCount).append('/')
          .append(state.nunchakuCount).append('/').append(state.incenseCount).append('/')
          .append(state.happyFlowerCount).append('/').append(state.sundialCount).append('/').append(state.inkBottleCount).append('/')
          .append(state.exhaustPile.size()).append('|')
          .append(state.stance).append('/').append(state.clawBonus).append('/')
          .append(state.devaEnergy).append('/').append(state.inserterCount).append('|');
        if (state.orbs != null) {
            state.orbs.appendSignature(sb);
        }
        // P4/C4/C5：4 条 RNG 状态（aiRng / shuffleRng / cardRng / miscRng）与怪物招式历史全部纳入去重签名
        sb.append('|').append(state.aiRng != null ? state.aiRng.toString() : "NONE")
          .append('|').append(state.shuffleRng != null ? state.shuffleRng.toString() : "NONE")
          .append('|').append(state.cardRng != null ? state.cardRng.toString() : "NONE")
          .append('|').append(state.miscRng != null ? state.miscRng.toString() : "NONE")
          .append('|').append(state.discard.size()).append('|');
        if (state.enemyLastMove != null) {
            for (int i = 0; i < state.enemyLastMove.length; i++) {
                sb.append(state.enemyLastMove[i] != null ? state.enemyLastMove[i] : "-")
                  .append('/')
                  .append(state.enemyPrevMove != null && i < state.enemyPrevMove.length && state.enemyPrevMove[i] != null ? state.enemyPrevMove[i] : "-")
                  .append(',');
            }
        }
        sb.append('|');
        appendPowersSignature(sb, state.playerPowers);
        sb.append('|');
        for (int i = 0; i < state.enemyHp.length; i++) {
            int cyc = (state.enemyCycle != null && i < state.enemyCycle.length) ? state.enemyCycle[i] : 0;
            String eid = (state.enemyIds != null && i < state.enemyIds.length && state.enemyIds[i] != null)
                    ? state.enemyIds[i] : "";
            sb.append(eid).append('#').append(state.enemyHp[i]).append(',').append(state.enemyBlock[i]).append(',')
              .append(state.enemyIntentBase[i]).append('x').append(state.enemyIntentHits[i])
              .append('@').append(cyc).append(':');
            appendPowersSignature(sb, state.enemyPowers[i]);
            sb.append(';');
        }
        sb.append('|');
        for (HandEntry entry : state.hand) {
            sb.append(entry.id).append(':').append(entry.cost).append('+').append(entry.upgradeLevel).append(',');
        }
        sb.append('|');
        for (PotionEntry entry : state.potions) {
            sb.append(entry.id).append(':').append(entry.directive.ordinal()).append(',');
        }
        return sb.toString();
    }

    private static void appendPowersSignature(StringBuilder sb, Map<String, Integer> powers) {
        if (powers.isEmpty()) {
            return;
        }
        if (powers.size() == 1) {
            Map.Entry<String, Integer> only = powers.entrySet().iterator().next();
            sb.append(only.getKey()).append('=').append(only.getValue());
            return;
        }
        TreeMap<String, Integer> sorted = new TreeMap<String, Integer>(powers);
        for (Map.Entry<String, Integer> entry : sorted.entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append(',');
        }
    }

    private static String[] distinctLabels(String[] labels) {
        String[] result = new String[labels.length];
        for (int i = 0; i < labels.length; i++) {
            int duplicate = 0;
            for (int j = 0; j < i; j++) {
                if (labels[i] != null && labels[i].equals(labels[j])) {
                    duplicate++;
                }
            }
            result[i] = duplicate > 0 ? labels[i] + "#" + (duplicate + 1) : labels[i];
        }
        return result;
    }

    static String label(TurnStep step, Map<String, String> cardNames) {
        if (step == null) {
            return "(不出牌)";
        }
        if (step.cachedLabel != null) {
            return step.cachedLabel;
        }
        StringBuilder sb = new StringBuilder();
        for (Action action : step.actions) {
            if (sb.length() > 0) {
                sb.append(" → ");
            }
            if (action.potion) {
                sb.append('[').append(PotionEffects.displayName(action.id)).append(']');
            } else {
                String name = cardNames != null ? cardNames.get(action.id) : null;
                sb.append(name != null ? name : shortId(action.id));
            }
            if (action.target >= 0 && step.enemyLabels != null
                    && step.enemyLabels.length > 1 && action.target < step.enemyLabels.length) {
                sb.append("→").append(step.enemyLabels[action.target]);
            }
        }
        if (sb.length() == 0) {
            sb.append("(不出牌)");
        }
        step.cachedLabel = sb.toString();
        return step.cachedLabel;
    }

    private static String shortId(String cardId) {
        if (cardId == null) {
            return "?";
        }
        return cardId.endsWith("_R") ? cardId.substring(0, cardId.length() - 2) : cardId;
    }
}