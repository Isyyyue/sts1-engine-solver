package combatsolver.sts1;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 混合双引擎桥接层（阶段一：纯后台极速快搜提案）：
 * - 在主线程 <1ms 抓取只读 Snapshot + DeckOrder（零游戏状态修改）
 * - 在独立后台守护线程运行 RouteSolver（主线程 0ms 占用，全程 60 FPS）
 * - 产出 1~2 条多回合候选动作序列，交给真引擎沙盒（sts1solver.search.HybridSolver）实跑验真
 */
public final class FastProposalBridge {

    public static final int POLICY_SMART = 0;
    public static final int POLICY_FORCE = 1;
    public static final int POLICY_DISABLED = 2;

    private FastProposalBridge() {
    }

    /** 主线程捕获的纯数据战局快照（线程安全只读，不含任何游戏对象引用）。 */
    public static final class CapturedBoard {
        final Snapshot snapshot;
        final DeckOrder deck;
        final Map<Integer, PotionDirective> directives;
        final boolean hasSmartPotion;
        final boolean hasForcedPotion;

        CapturedBoard(Snapshot snapshot, DeckOrder deck, Map<Integer, PotionDirective> directives,
                      boolean hasSmartPotion, boolean hasForcedPotion) {
            this.snapshot = snapshot;
            this.deck = deck;
            this.directives = directives;
            this.hasSmartPotion = hasSmartPotion;
            this.hasForcedPotion = hasForcedPotion;
        }

        public boolean valid() {
            return snapshot != null && deck != null && !snapshot.enemies.isEmpty();
        }
    }

    /** 单个候选动作（与真实游戏对象解耦，由真引擎沙盒按 Legal.actions() 匹配实跑）。 */
    public static final class ProposedStep {
        public final boolean endTurn;
        public final boolean potion;
        public final String id;
        public final int handIndex;
        public final int targetIndex;
        public final int potionSlot;

        private ProposedStep(boolean endTurn, boolean potion, String id,
                             int handIndex, int targetIndex, int potionSlot) {
            this.endTurn = endTurn;
            this.potion = potion;
            this.id = id == null ? "" : id;
            this.handIndex = handIndex;
            this.targetIndex = targetIndex;
            this.potionSlot = potionSlot;
        }

        static ProposedStep endTurn() {
            return new ProposedStep(true, false, "", -1, -1, -1);
        }

        static ProposedStep card(String id, int handIndex, int targetIndex) {
            return new ProposedStep(false, false, id, handIndex, targetIndex, -1);
        }

        static ProposedStep potion(String id, int potionSlot, int targetIndex) {
            return new ProposedStep(false, true, id, -1, targetIndex, potionSlot);
        }
    }

    /** 后台快搜产出的一条完整多回合提案。 */
    public static final class Proposal {
        public final List<ProposedStep> steps;
        public final boolean predictsWin;
        public final int predictedHpLoss;
        public final int predictedTurns;
        public final int explored;
        public final int unknownCount;
        public final String tag;
        public final long elapsedMs;

        Proposal(List<ProposedStep> steps, boolean predictsWin, int predictedHpLoss,
                 int predictedTurns, int explored, int unknownCount, String tag, long elapsedMs) {
            this.steps = steps;
            this.predictsWin = predictsWin;
            this.predictedHpLoss = predictedHpLoss;
            this.predictedTurns = predictedTurns;
            this.explored = explored;
            this.unknownCount = unknownCount;
            this.tag = tag;
            this.elapsedMs = elapsedMs;
        }
    }

    /** 在主线程调用：极速捕获纯数据快照与逐槽药水策略（<1ms，不修改游戏状态）。 */
    public static CapturedBoard captureLive(boolean potionsOffered, int[] slotPolicies) {
        try {
            Snapshot snap = Snapshot.capture();
            DeckOrder deck = DeckOrder.capture();
            if (snap == null || deck == null || snap.enemies.isEmpty()) {
                return null;
            }
            Map<Integer, PotionDirective> dirs = new HashMap<Integer, PotionDirective>();
            boolean hasSmart = false;
            boolean hasForced = false;
            for (int i = 0; i < snap.potions.size(); i++) {
                Snapshot.Potion p = snap.potions.get(i);
                if (p == null || !p.usable) {
                    continue;
                }
                PotionDirective d;
                if (!potionsOffered) {
                    d = PotionDirective.PROTECTED;
                } else {
                    int code = (slotPolicies != null && i < slotPolicies.length)
                            ? slotPolicies[i] : POLICY_SMART;
                    if (code == POLICY_FORCE) {
                        d = PotionDirective.FORCED;
                        hasForced = true;
                    } else if (code == POLICY_DISABLED) {
                        d = PotionDirective.PROTECTED;
                    } else {
                        d = PotionDirective.SMART;
                        hasSmart = true;
                    }
                }
                dirs.put(Integer.valueOf(i), d);
            }
            return new CapturedBoard(snap, deck, dirs, hasSmart, hasForced);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 在独立后台线程调用：零游戏对象访问，快速生成 1~2 条最优候选路线。 */
    public static List<Proposal> searchProposals(CapturedBoard board, long budgetMs) {
        List<Proposal> out = new ArrayList<Proposal>();
        if (board == null || !board.valid()) {
            return out;
        }
        long totalBudget = Math.max(120L, Math.min(800L, budgetMs));
        Set<String> seenSigs = new HashSet<String>();
        try {
            if (board.hasSmartPotion && !board.hasForcedPotion) {
                // 先跑一轮无药水提案，再跑一轮允许智能用药的提案，让真引擎验真择优
                Map<Integer, PotionDirective> noPotionDirs = new HashMap<Integer, PotionDirective>();
                for (Map.Entry<Integer, PotionDirective> e : board.directives.entrySet()) {
                    noPotionDirs.put(e.getKey(), PotionDirective.PROTECTED);
                }
                long t0 = System.currentTimeMillis();
                RouteSolver.Result rNoPot = RouteSolver.solve(
                        board.snapshot, board.deck, 8, 28, Math.max(80L, totalBudget * 45L / 100L), noPotionDirs);
                addIfUnique(out, seenSigs, rNoPot, "fast-no-potion", System.currentTimeMillis() - t0);

                // 如果无药水已预测 0 伤清场，仍补跑极短智能 pass 以防实机偏差，或直接返回节省时间
                boolean alreadyZeroWin = rNoPot != null && rNoPot.best != null
                        && rNoPot.best.enemyDead && !rNoPot.best.playerDead
                        && rNoPot.best.totalDamageTaken <= 0;
                if (!alreadyZeroWin) {
                    long t1 = System.currentTimeMillis();
                    RouteSolver.Result rSmart = RouteSolver.solve(
                            board.snapshot, board.deck, 8, 28, Math.max(100L, totalBudget * 55L / 100L), board.directives);
                    addIfUnique(out, seenSigs, rSmart, "fast-smart-potion", System.currentTimeMillis() - t1);
                }
            } else {
                long t0 = System.currentTimeMillis();
                RouteSolver.Result r = RouteSolver.solve(
                        board.snapshot, board.deck, 8, 28, totalBudget, board.directives);
                addIfUnique(out, seenSigs, r, "fast-default", System.currentTimeMillis() - t0);
            }
        } catch (Throwable ignored) {
            // 任何模型异常静默降级为无提案，直接由真引擎接管
        }
        return out;
    }

    private static void addIfUnique(List<Proposal> out, Set<String> seenSigs,
                                    RouteSolver.Result r, String tag, long elapsedMs) {
        if (r == null || r.isUnsupported() || r.best == null || r.best.steps.isEmpty()) {
            return;
        }
        RouteSolver.Route route = r.best;
        List<ProposedStep> steps = new ArrayList<ProposedStep>();
        StringBuilder sig = new StringBuilder();
        for (int t = 0; t < route.steps.size(); t++) {
            RouteSolver.TurnStep ts = route.steps.get(t);
            if (ts == null) {
                continue;
            }
            for (int a = 0; a < ts.actions.size(); a++) {
                RouteSolver.Action act = ts.actions.get(a);
                if (act == null) {
                    continue;
                }
                if (act.potion) {
                    steps.add(ProposedStep.potion(act.id, act.potionSlot, act.target));
                    sig.append("P:").append(act.potionSlot).append(':').append(act.id)
                            .append('@').append(act.target).append(';');
                } else {
                    steps.add(ProposedStep.card(act.id, act.handIndex, act.target));
                    sig.append("C:").append(act.id).append('#').append(act.handIndex)
                            .append('@').append(act.target).append(';');
                }
            }
            boolean isLast = (t == route.steps.size() - 1);
            if (!ts.lethal && (!isLast || !route.enemyDead)) {
                steps.add(ProposedStep.endTurn());
                sig.append("E;");
            }
        }
        if (steps.isEmpty()) {
            return;
        }
        String key = sig.toString();
        if (!seenSigs.add(key)) {
            return;
        }
        int unknownCount = r.unknownCards + r.unknownPowers.size() + r.unknownRelics.size()
                + r.unknownPotions.size();
        int predLoss = Math.max(0, route.totalDamageTaken);
        int predTurns = route.killTurn > 0 ? route.killTurn : route.steps.size();
        out.add(new Proposal(steps, route.enemyDead && !route.playerDead, predLoss,
                predTurns, r.explored, unknownCount, tag, elapsedMs));
    }
}
