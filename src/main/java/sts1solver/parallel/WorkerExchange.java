package sts1solver.parallel;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 父 ClassLoader 共享的纯 JDK 通信契约（零游戏类型依赖），用于在主线程与隔离 Worker ClassLoader 之间
 * 传递搜索配置、实时进度与最优动作序列，彻底避免跨 ClassLoader 反射拆包开销。
 */
public final class WorkerExchange {

    private WorkerExchange() {
    }

    /** 单个动作的纯数据描述（与具体 ClassLoader 中的 Action 类完全解耦）。 */
    public static final class ActionDTO {
        public final String kind;
        public final int handIndex;
        public final int targetIndex;
        public final int energyOnUse;
        public final int potionSlot;
        public final String cardId;
        public final String cardUuid;
        public final String cardPrint;
        public final String choice;
        public final String choiceDisplay;
        public final String choiceUuids;
        public final String choicePrints;
        public final String moved;
        public final String movedUuids;
        public final String screenKinds;
        public final String screenOffered;

        public ActionDTO(String kind, int handIndex, int targetIndex, int energyOnUse, int potionSlot,
                         String cardId, String cardUuid, String cardPrint,
                         String choice, String choiceDisplay, String choiceUuids, String choicePrints,
                         String moved, String movedUuids, String screenKinds, String screenOffered) {
            this.kind = kind == null ? "" : kind;
            this.handIndex = handIndex;
            this.targetIndex = targetIndex;
            this.energyOnUse = energyOnUse;
            this.potionSlot = potionSlot;
            this.cardId = cardId == null ? "" : cardId;
            this.cardUuid = cardUuid == null ? "" : cardUuid;
            this.cardPrint = cardPrint == null ? "" : cardPrint;
            this.choice = choice == null ? "" : choice;
            this.choiceDisplay = choiceDisplay == null ? "" : choiceDisplay;
            this.choiceUuids = choiceUuids == null ? "" : choiceUuids;
            this.choicePrints = choicePrints == null ? "" : choicePrints;
            this.moved = moved == null ? "" : moved;
            this.movedUuids = movedUuids == null ? "" : movedUuids;
            this.screenKinds = screenKinds == null ? "" : screenKinds;
            this.screenOffered = screenOffered == null ? "" : screenOffered;
        }
    }

    /** 单个隔离 Worker 的搜索任务配置。 */
    public static final class TaskSpec {
        public static final int STYLE_BALANCED = 0;
        public static final int STYLE_AGGRO = 1;
        public static final int STYLE_TEMPO_SURVIVAL = 2;

        public final int workerId;
        public final int potionLimit;
        public final int[] beams;
        public final int maxLayers;
        public final long budgetMs;
        public final int maxNodes;
        public final boolean potionsOffered;
        public final String[] slotDirectives;
        public final boolean countGrowth;
        public final String escapeMode;
        public final int style;
        /** 可选棋面摘要键：同一棋面再次点「计算」时，各隔离核直接 resume() 续搜上次停下的搜索树，零重复展开！ */
        public final String boardKey;

        public TaskSpec(int workerId, int potionLimit, int[] beams, int maxLayers,
                        long budgetMs, int maxNodes, boolean potionsOffered,
                        String[] slotDirectives, boolean countGrowth, String escapeMode) {
            this(workerId, potionLimit, beams, maxLayers, budgetMs, maxNodes,
                    potionsOffered, slotDirectives, countGrowth, escapeMode, STYLE_BALANCED, "");
        }

        public TaskSpec(int workerId, int potionLimit, int[] beams, int maxLayers,
                        long budgetMs, int maxNodes, boolean potionsOffered,
                        String[] slotDirectives, boolean countGrowth, String escapeMode, int style) {
            this(workerId, potionLimit, beams, maxLayers, budgetMs, maxNodes,
                    potionsOffered, slotDirectives, countGrowth, escapeMode, style, "");
        }

        public TaskSpec(int workerId, int potionLimit, int[] beams, int maxLayers,
                        long budgetMs, int maxNodes, boolean potionsOffered,
                        String[] slotDirectives, boolean countGrowth, String escapeMode,
                        int style, String boardKey) {
            this.workerId = workerId;
            this.potionLimit = potionLimit;
            this.beams = beams;
            this.maxLayers = maxLayers;
            this.budgetMs = budgetMs;
            this.maxNodes = maxNodes;
            this.potionsOffered = potionsOffered;
            this.slotDirectives = slotDirectives;
            this.countGrowth = countGrowth;
            this.escapeMode = escapeMode;
            this.style = style;
            this.boardKey = boardKey == null ? "" : boardKey;
        }
    }

    /** 共享进度与取消信号（主线程只读无锁，Worker 后台原子更新）。 */
    public static final class SharedControl {
        public final AtomicBoolean cancelled = new AtomicBoolean(false);
        public final AtomicBoolean provenWinFound = new AtomicBoolean(false);
        public final AtomicInteger totalNodes = new AtomicInteger(0);
        public final AtomicInteger activeWorkers = new AtomicInteger(0);
    }

    /** 单个隔离 Worker 返回的搜索结果提案（最终由主线程在真实主沙盒内回放验真）。 */
    public static final class WorkerOutcome {
        public final int workerId;
        public final int potionLimit;
        public final boolean win;
        public final boolean escaped;
        public final boolean provenOptimal;
        public final boolean forcedUnsatisfied;
        public final int hpLoss;
        public final int netHpValue;
        public final int potionsUsed;
        public final int nodes;
        public final long elapsedMs;
        public final String reason;
        public final String error;
        public final List<ActionDTO> actions;
        public final int remainingMonsterHp;

        public WorkerOutcome(int workerId, int potionLimit, boolean win, boolean escaped,
                             boolean provenOptimal, boolean forcedUnsatisfied,
                             int hpLoss, int netHpValue, int potionsUsed,
                             int nodes, long elapsedMs, String reason, String error,
                             List<ActionDTO> actions) {
            this(workerId, potionLimit, win, escaped, provenOptimal, forcedUnsatisfied,
                    hpLoss, netHpValue, potionsUsed, nodes, elapsedMs, reason, error, actions,
                    win ? 0 : 99999);
        }

        public WorkerOutcome(int workerId, int potionLimit, boolean win, boolean escaped,
                             boolean provenOptimal, boolean forcedUnsatisfied,
                             int hpLoss, int netHpValue, int potionsUsed,
                             int nodes, long elapsedMs, String reason, String error,
                             List<ActionDTO> actions, int remainingMonsterHp) {
            this.workerId = workerId;
            this.potionLimit = potionLimit;
            this.win = win;
            this.escaped = escaped;
            this.provenOptimal = provenOptimal;
            this.forcedUnsatisfied = forcedUnsatisfied;
            this.hpLoss = hpLoss;
            this.netHpValue = netHpValue;
            this.potionsUsed = potionsUsed;
            this.nodes = nodes;
            this.elapsedMs = elapsedMs;
            this.reason = reason == null ? "" : reason;
            this.error = error;
            this.actions = actions == null ? new ArrayList<ActionDTO>() : actions;
            this.remainingMonsterHp = remainingMonsterHp;
        }
    }
}
