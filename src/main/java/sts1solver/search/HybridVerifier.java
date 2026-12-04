package sts1solver.search;

import com.megacrit.cardcrawl.actions.GameActionManager;
import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.ui.panels.EnergyPanel;
import combatsolver.sts1.FastProposalBridge;
import sts1solver.drive.Driver;
import sts1solver.mirror.Digest;
import sts1solver.mirror.PlayTrace;
import sts1solver.mirror.RngStamp;
import sts1solver.mirror.World;
import sts1solver.parallel.WorkerExchange;
import sts1solver.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 混合双引擎阶段二：真引擎沙盒实跑验真器。
 *
 * <p>把独立后台线程（FastProposalBridge / RouteSolver）快速生成的候选路线，放进真实游戏引擎沙盒
 * 逐拍按 {@link Legal#actions()} 匹配执行，并记录每一步真实 {@link Digest} / {@link RngStamp} /
 * {@link PlayTrace}。绝不信任手写模型的伤害或胜负预测：
 * <ul>
 *   <li>任意一步在真引擎下不合法或触发未指定选牌弹窗 → 立即拒绝该提案，无缝回落真引擎深搜；</li>
 *   <li>全部合法且真引擎实测获胜（含 0 伤无药清场）→ 产出 100% 经真实游戏代码验真的 {@link Solver.Result}。</li>
 * </ul>
 */
public final class HybridVerifier {

    private HybridVerifier() {
    }

    /**
     * 快速检测当前手牌是否包含必然弹出选牌窗（HAND/GRID）的卡牌且非 1 血瞬杀局：
     * 避免阶段一快搜白花 300ms 提一条会被选牌窗拦截的路线，直接进真引擎秒起搜。
     */
    public static boolean shouldSkipFastStage() {
        try {
            AbstractPlayer p = AbstractDungeon.player;
            if (p == null || p.hand == null || p.hand.group == null) {
                return false;
            }
            int totalHp = 0;
            if (AbstractDungeon.getMonsters() != null && AbstractDungeon.getMonsters().monsters != null) {
                for (int i = 0; i < AbstractDungeon.getMonsters().monsters.size(); i++) {
                    AbstractMonster m = AbstractDungeon.getMonsters().monsters.get(i);
                    if (m != null && !m.isDeadOrEscaped()) {
                        totalHp += Math.max(0, m.currentHealth);
                    }
                }
            }
            if (totalHp <= 12) {
                return false; // 涅奥哀恸 / 残血瞬杀局，阶段一 5ms 即可秒杀
            }
            for (int i = 0; i < p.hand.group.size(); i++) {
                AbstractCard c = p.hand.group.get(i);
                if (c == null || c.cardID == null) {
                    continue;
                }
                if (isPickerCardId(c.cardID, c.upgraded)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isPickerCardId(String id, boolean upgraded) {
        if ("True Grit".equals(id)) {
            return upgraded; // 仅升级版硬撑弹出手牌选择窗；未升级随机消耗不弹窗
        }
        if ("Armaments".equals(id)) {
            return !upgraded; // 未升级武装弹窗；升级版全升级不弹窗
        }
        return "Warcry".equals(id) || "Burning Pact".equals(id) || "Dual Wield".equals(id)
                || "Headbutt".equals(id) || "Exhume".equals(id) || "Survivor".equals(id)
                || "Prepared".equals(id) || "Acrobatics".equals(id) || "Hologram".equals(id)
                || "Seek".equals(id) || "Recycle".equals(id) || "Purity".equals(id)
                || "Nightmare".equals(id) || "Discovery".equals(id) || "Secret Weapon".equals(id)
                || "Secret Technique".equals(id) || "Forethought".equals(id) || "Setup".equals(id)
                || "Thinking Ahead".equals(id) || "Meditate".equals(id) || "ForeignInfluence".equals(id);
    }

    /** 读取当前真引擎药水策略数组，供主线程捕获 FastProposalBridge 快照使用。 */
    public static int[] readSlotPolicies() {
        try {
            AbstractPlayer p = AbstractDungeon.player;
            if (p == null || p.potions == null) {
                return new int[0];
            }
            int n = p.potions.size();
            int[] out = new int[n];
            for (int i = 0; i < n; i++) {
                AbstractPotion pot = p.potions.get(i);
                String id = pot == null ? "" : pot.ID;
                PotionPolicy.Mode m = PotionPolicy.modeFor(i, id);
                if (m == PotionPolicy.Mode.FORCE) {
                    out[i] = FastProposalBridge.POLICY_FORCE;
                } else if (m == PotionPolicy.Mode.DISABLED) {
                    out[i] = FastProposalBridge.POLICY_DISABLED;
                } else {
                    out[i] = FastProposalBridge.POLICY_SMART;
                }
            }
            return out;
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    /** 复用 sts1-engine-solver 自身的路线比较器，供 Gameplay 择优（并在无胜线时确保存活线严格优于阵亡线）。 */
    public static boolean isBetter(Solver.Result candidate, Solver.Result incumbent) {
        if (candidate == null) {
            return false;
        }
        if (incumbent == null) {
            return true;
        }
        if (!candidate.win && !candidate.escaped && !incumbent.win && !incumbent.escaped) {
            boolean candDead = candidate.startHp > 0 && candidate.hpLoss >= candidate.startHp;
            boolean incDead = incumbent.startHp > 0 && incumbent.hpLoss >= incumbent.startHp;
            if (candDead != incDead) {
                return !candDead;
            }
            if (candidate.hpLoss != incumbent.hpLoss) {
                return candidate.hpLoss < incumbent.hpLoss;
            }
        }
        return Solver.better(candidate, incumbent);
    }

    /**
     * 在主线程短暂（通常 5~15ms）于隔离沙盒内实跑验真一条后台快搜提案。
     * 仅返回真引擎确认合法且可赢（或可撤退）的完整 {@link Solver.Result}；否则返回 null。
     */
    public static Solver.Result verify(World root, FastProposalBridge.Proposal proposal,
                                       int startHp, long totalElapsedMs) {
        if (root == null || proposal == null || proposal.steps == null || proposal.steps.isEmpty()) {
            return null;
        }
        long verifyStart = System.currentTimeMillis();
        List<Solver.Step> steps = new ArrayList<Solver.Step>();
        List<Action> applied = new ArrayList<Action>();

        World fork = root.fork();
        Driver.begin();
        try {
            fork.install();
            try {
                // 若开局本身已弹出选牌窗（如赌博筹码），直接交给真引擎处理
                if (Driver.settleForReplay(4) != Driver.SelectionKind.NONE) {
                    return null;
                }
                int turnZero = Math.max(1, GameActionManager.turn);
                for (int i = 0; i < proposal.steps.size(); i++) {
                    if (Driver.combatOver()) {
                        break;
                    }
                    FastProposalBridge.ProposedStep prop = proposal.steps.get(i);
                    List<Action> legal = Legal.actions();
                    Action matched = matchAction(prop, legal);
                    if (matched == null) {
                        Log.info("hybrid verify (" + proposal.tag + "): step " + i
                                + " unmatched in real engine (" + describeProp(prop) + "); reject");
                        return null;
                    }
                    int turnBefore = GameActionManager.turn;
                    matched.turnBefore = turnBefore;
                    List<String> playedBefore = readCardsPlayedNames();
                    long traceMark = PlayTrace.mark();

                    Legal.applyOrRefuse(matched);
                    Driver.SelectionKind pendingSel = Driver.settleForReplay(12);
                    if (pendingSel != Driver.SelectionKind.NONE) {
                        Log.info("hybrid verify (" + proposal.tag + "): step " + i
                                + " opened selection screen " + pendingSel + "; defer to engine search");
                        return null;
                    }
                    recordAutoPlays(matched, playedBefore, readCardsPlayedNames());
                    matched.turnAfter = Driver.combatOver() ? turnBefore : GameActionManager.turn;
                    fork.trimPresentation();
                    fork.readBack();

                    applied.add(matched);
                    steps.add(new Solver.Step(
                            matched,
                            Digest.ofCurrent(),
                            RngStamp.of(),
                            PlayTrace.describe(traceMark),
                            turnBefore,
                            readHp(),
                            readBlock(),
                            EnergyPanel.totalCount,
                            readMonsterHps(),
                            readMonsterMaxHps(),
                            readMonsterNames()));
                }

                boolean dead = Driver.playerDead();
                boolean escaped = AbstractDungeon.getCurrRoom() != null && AbstractDungeon.getCurrRoom().smoked;
                boolean over = Driver.combatOver();
                boolean win = over && !dead && !escaped;
                if (!win && !escaped) {
                    Log.info("hybrid verify (" + proposal.tag + "): replay finished without combat win (steps="
                            + steps.size() + "); defer to engine search");
                    return null;
                }

                Set<String> mustUse = PotionPolicy.mustUse();
                if (!PotionPolicy.satisfied(mustUse, applied)) {
                    Log.info("hybrid verify (" + proposal.tag + "): forced potion unsatisfied; reject");
                    return null;
                }

                int endHp = readHp();
                int rawHpLoss = Math.max(0, startHp - endHp);
                int postHeal = win ? Math.max(0, PostCombatHealing.bound()) : 0;
                int finalTurn = Math.max(1, GameActionManager.turn);
                int turnsSpan = Math.max(1, finalTurn - turnZero + 1);
                long verifyMs = System.currentTimeMillis() - verifyStart;

                Solver.Result r = new Solver.Result(
                        steps,
                        win,
                        rawHpLoss,
                        turnsSpan,
                        Math.max(1, proposal.explored),
                        Math.max(1, proposal.explored),
                        Math.max(1L, totalElapsedMs + verifyMs),
                        "hybrid-verified",
                        steps.size(),
                        1,
                        new ArrayList<String>(),
                        escaped,
                        steps.size(),
                        0,
                        0,
                        steps.size(),
                        0,
                        false);
                r.startHp = startHp;
                r.postHeal = postHeal;
                r.netHpLoss = Solver.netHpLoss(rawHpLoss, 0, postHeal, r.potionHpSpent);
                r.netHpValue = rawHpLoss - postHeal + r.potionHpSpent;
                r.planVerified = true;
                r.planFailedAt = -1;
                r.planFailedOn = "";
                r.planRequested = steps.size();
                r.lineFinished = true;
                r.forcedUnsatisfied = false;
                r.totalNodes = Math.max(1, proposal.explored);
                r.passNodes = r.totalNodes;
                r.totalExpansions = r.totalNodes;
                r.passExpansions = r.totalNodes;
                r.passes = 1;

                boolean growthPresent = GrowthBook.counting() && hasGrowthCardsInFight();
                boolean provenZeroWin = win && rawHpLoss <= 0 && r.potionsUsed == 0
                        && mustUse.isEmpty() && !growthPresent;
                r.provenOptimal = provenZeroWin;
                r.terminal = provenZeroWin;
                r.frontierExhausted = provenZeroWin;
                r.cutShort = !provenZeroWin;

                Log.info("hybrid verify OK (" + proposal.tag + "): win=" + win + " hpLoss=" + rawHpLoss
                        + " postHeal=" + postHeal + " potions=" + r.potionsUsed + " steps=" + steps.size()
                        + " provenOptimal=" + provenZeroWin + " verifyMs=" + verifyMs);
                return r;
            } finally {
                fork.uninstall();
            }
        } catch (Throwable t) {
            World.forceRestore();
            Log.info("hybrid verify (" + proposal.tag + ") aborted: " + t);
            return null;
        } finally {
            Driver.end();
        }
    }

    /**
     * Gen-3 多核隔离 Worker 提案主沙盒回放验真：
     * 把后台隔离 ClassLoader 搜出的纯数据 {@link WorkerExchange.WorkerOutcome} 动作序列，在主 ClassLoader
     * 隔离沙盒内完整重放（含选牌窗应答、自动出牌记录、真实 Digest / RngStamp / PlayTrace），
     * 产出 100% 经过主引擎审计的 {@link Solver.Result}；若任意一步重放不符则返回 null。
     */
    public static Solver.Result verifyWorkerOutcome(World root, WorkerExchange.WorkerOutcome outcome,
                                                    int startHp, int totalNodesAcrossPool, long totalWallMs) {
        if (root == null || outcome == null || outcome.actions == null || outcome.actions.isEmpty()) {
            return null;
        }
        List<Solver.Step> steps = new ArrayList<Solver.Step>(outcome.actions.size());
        List<Action> applied = new ArrayList<Action>(outcome.actions.size());
        World fork = root.fork();
        Driver.begin();
        try {
            fork.install();
            try {
                int turnZero = Math.max(1, GameActionManager.turn);
                for (int i = 0; i < outcome.actions.size(); i++) {
                    if (Driver.combatOver()) {
                        break;
                    }
                    WorkerExchange.ActionDTO dto = outcome.actions.get(i);
                    Action matched = resolveWorkerAction(dto);
                    if (matched == null) {
                        Log.info("gen3 parallel verify worker-" + outcome.workerId + ": step " + i
                                + " unmatched (" + dto.kind + ":" + dto.cardId + "); reject");
                        return null;
                    }
                    int turnBefore = GameActionManager.turn;
                    matched.turnBefore = turnBefore;
                    List<String> playedBefore = readCardsPlayedNames();
                    long traceMark = PlayTrace.mark();

                    Legal.applyOrRefuse(matched);
                    Solver.answerForReplay(matched);
                    recordAutoPlays(matched, playedBefore, readCardsPlayedNames());
                    matched.turnAfter = Driver.combatOver() ? turnBefore : GameActionManager.turn;
                    fork.trimPresentation();
                    fork.readBack();

                    applied.add(matched);
                    steps.add(new Solver.Step(
                            matched,
                            Digest.ofCurrent(),
                            RngStamp.of(),
                            PlayTrace.describe(traceMark),
                            turnBefore,
                            readHp(),
                            readBlock(),
                            EnergyPanel.totalCount,
                            readMonsterHps(),
                            readMonsterMaxHps(),
                            readMonsterNames()));
                }

                boolean dead = Driver.playerDead();
                boolean escaped = AbstractDungeon.getCurrRoom() != null && AbstractDungeon.getCurrRoom().smoked;
                boolean over = Driver.combatOver();
                boolean win = over && !dead && !escaped;
                if (outcome.win && !win && !escaped) {
                    Log.info("gen3 parallel verify worker-" + outcome.workerId
                            + ": claimed win did not finish combat on replay (steps=" + steps.size() + "); reject");
                    return null;
                }
                Set<String> mustUse = PotionPolicy.mustUse();
                boolean forcedOk = PotionPolicy.satisfied(mustUse, applied);
                int endHp = readHp();
                int rawHpLoss = Math.max(0, startHp - endHp);
                int postHeal = win ? Math.max(0, PostCombatHealing.bound()) : 0;
                int finalTurn = Math.max(1, GameActionManager.turn);
                int turnsSpan = Math.max(1, finalTurn - turnZero + 1);
                int nodes = Math.max(1, Math.max(outcome.nodes, totalNodesAcrossPool));

                Solver.Result r = new Solver.Result(
                        steps,
                        win,
                        rawHpLoss,
                        turnsSpan,
                        nodes,
                        nodes,
                        Math.max(1L, totalWallMs),
                        "gen3-parallel",
                        steps.size(),
                        1,
                        new ArrayList<String>(),
                        escaped,
                        steps.size(),
                        0,
                        0,
                        steps.size(),
                        0,
                        false);
                r.startHp = startHp;
                r.postHeal = postHeal;
                r.netHpLoss = Solver.netHpLoss(rawHpLoss, 0, postHeal, r.potionHpSpent);
                r.netHpValue = rawHpLoss - postHeal + r.potionHpSpent;
                r.planVerified = true;
                r.planFailedAt = -1;
                r.planFailedOn = "";
                r.planRequested = steps.size();
                r.lineFinished = win || escaped || dead;
                r.forcedUnsatisfied = !forcedOk;
                r.totalNodes = nodes;
                r.passNodes = Math.max(1, outcome.nodes);
                r.totalExpansions = nodes;
                r.passExpansions = Math.max(1, outcome.nodes);
                r.passes = 1;
                boolean growthPresent = GrowthBook.counting() && hasGrowthCardsInFight();
                boolean provenZeroWin = win && rawHpLoss <= 0 && r.potionsUsed == 0
                        && mustUse.isEmpty() && !growthPresent;
                r.provenOptimal = provenZeroWin || (outcome.provenOptimal && win && forcedOk);
                r.terminal = win || escaped;
                r.frontierExhausted = r.provenOptimal;
                r.cutShort = !r.provenOptimal;
                return r;
            } finally {
                fork.uninstall();
            }
        } catch (Throwable t) {
            World.forceRestore();
            Log.info("gen3 parallel verify worker-" + outcome.workerId + " aborted: " + t);
            return null;
        } finally {
            Driver.end();
        }
    }

    static Action resolveWorkerAction(WorkerExchange.ActionDTO dto) {
        if (dto == null) {
            return null;
        }
        if ("sel".equals(dto.kind)) {
            Action a = Action.selectionWithMoves(
                    dto.choice, dto.choiceDisplay, dto.choiceUuids, dto.choicePrints,
                    dto.moved, dto.movedUuids, dto.moved, dto.screenKinds);
            a.screenKinds = dto.screenKinds;
            a.screenOffered = dto.screenOffered;
            return a;
        }
        List<Action> legal = Legal.actions();
        Action base = null;
        if ("end".equals(dto.kind)) {
            for (int i = 0; i < legal.size(); i++) {
                Action a = legal.get(i);
                if (a != null && "end".equals(a.kind)) {
                    base = a;
                    break;
                }
            }
        } else if ("potion".equals(dto.kind)) {
            for (int i = 0; i < legal.size(); i++) {
                Action a = legal.get(i);
                if (a != null && "potion".equals(a.kind)
                        && a.potionSlot == dto.potionSlot
                        && (a.targetIndex < 0 || a.targetIndex == dto.targetIndex)) {
                    base = a;
                    break;
                }
            }
        } else if ("card".equals(dto.kind)) {
            Action byIdTarget = null;
            Action byPrintTarget = null;
            for (int i = 0; i < legal.size(); i++) {
                Action a = legal.get(i);
                if (a == null || !"card".equals(a.kind)) {
                    continue;
                }
                boolean targetOk = (a.targetIndex < 0) || (a.targetIndex == dto.targetIndex);
                if (!targetOk) {
                    continue;
                }
                if (!dto.cardUuid.isEmpty() && dto.cardUuid.equals(a.cardUuid)) {
                    base = a;
                    break;
                }
                if (byPrintTarget == null && !dto.cardPrint.isEmpty() && dto.cardPrint.equals(a.cardPrint)) {
                    byPrintTarget = a;
                }
                if (byIdTarget == null && dto.cardId.equals(a.cardId)
                        && (a.handIndex == dto.handIndex || byIdTarget == null)) {
                    byIdTarget = a;
                }
            }
            if (base == null) base = byPrintTarget != null ? byPrintTarget : byIdTarget;
        }
        if (base == null) {
            return null;
        }
        boolean hasChoice = !dto.choice.isEmpty() || !dto.screenKinds.isEmpty();
        if (hasChoice) {
            Action enriched = base.withChoice(
                    dto.choice, dto.choiceDisplay, dto.choiceUuids, dto.choicePrints, dto.screenKinds);
            enriched.moved = dto.moved;
            enriched.movedUuids = dto.movedUuids;
            enriched.screenOffered = dto.screenOffered;
            return enriched;
        }
        return base;
    }

    private static Action matchAction(FastProposalBridge.ProposedStep prop, List<Action> legal) {
        if (prop == null || legal == null || legal.isEmpty()) {
            return null;
        }
        if (prop.endTurn) {
            for (int i = 0; i < legal.size(); i++) {
                Action a = legal.get(i);
                if (a != null && "end".equals(a.kind)) {
                    return a;
                }
            }
            return null;
        }
        if (prop.potion) {
            Action fallback = null;
            for (int i = 0; i < legal.size(); i++) {
                Action a = legal.get(i);
                if (a == null || !"potion".equals(a.kind)) {
                    continue;
                }
                boolean slotOk = a.potionSlot == prop.potionSlot;
                boolean idOk = !prop.id.isEmpty() && prop.id.equals(a.cardId);
                boolean targetOk = (a.targetIndex < 0) || (prop.targetIndex == a.targetIndex);
                if (slotOk && targetOk) {
                    return a;
                }
                if (fallback == null && idOk && targetOk) {
                    fallback = a;
                }
            }
            return fallback;
        }
        // Card match: exact cardId + target + handIndex preferred, then exact cardId + target
        Action firstIdTarget = null;
        for (int i = 0; i < legal.size(); i++) {
            Action a = legal.get(i);
            if (a == null || !"card".equals(a.kind)) {
                continue;
            }
            if (!prop.id.equals(a.cardId)) {
                continue;
            }
            boolean targetOk = (a.targetIndex < 0) || (prop.targetIndex == a.targetIndex);
            if (!targetOk) {
                continue;
            }
            if (a.handIndex == prop.handIndex) {
                return a;
            }
            if (firstIdTarget == null) {
                firstIdTarget = a;
            }
        }
        return firstIdTarget;
    }

    private static boolean hasGrowthCardsInFight() {
        try {
            AbstractPlayer p = AbstractDungeon.player;
            if (p == null) {
                return false;
            }
            return containsGrowthCard(p.hand.group)
                    || containsGrowthCard(p.drawPile.group)
                    || containsGrowthCard(p.discardPile.group);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean containsGrowthCard(List<AbstractCard> cards) {
        if (cards == null) {
            return false;
        }
        for (int i = 0; i < cards.size(); i++) {
            AbstractCard c = cards.get(i);
            if (c == null || c.cardID == null) {
                continue;
            }
            String id = c.cardID;
            if ("Feed".equals(id) || "HandOfGreed".equals(id) || "LessonLearned".equals(id)
                    || "RitualDagger".equals(id) || "Genetic Algorithm".equals(id)
                    || "Alchemize".equals(id) || "Wish".equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static String describeProp(FastProposalBridge.ProposedStep p) {
        if (p.endTurn) {
            return "endTurn";
        }
        if (p.potion) {
            return "potion#" + p.potionSlot + ":" + p.id + "@" + p.targetIndex;
        }
        return "card#" + p.handIndex + ":" + p.id + "@" + p.targetIndex;
    }

    private static List<String> readCardsPlayedNames() {
        List<String> out = new ArrayList<String>();
        try {
            if (AbstractDungeon.actionManager != null
                    && AbstractDungeon.actionManager.cardsPlayedThisTurn != null) {
                List<AbstractCard> played = AbstractDungeon.actionManager.cardsPlayedThisTurn;
                for (int i = 0; i < played.size(); i++) {
                    AbstractCard c = played.get(i);
                    out.add(c == null ? "" : c.name);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void recordAutoPlays(Action action, List<String> before, List<String> after) {
        if (action == null || after == null || after.size() <= before.size()) {
            return;
        }
        boolean skippedSelf = !"card".equals(action.kind);
        for (int i = before.size(); i < after.size(); i++) {
            String name = after.get(i);
            if (!skippedSelf && name != null && name.equals(action.cardName)) {
                skippedSelf = true;
                continue;
            }
            if (name != null && !name.isEmpty()) {
                action.autoPlays.add(name);
            }
        }
    }

    private static int readHp() {
        return AbstractDungeon.player == null ? 0 : Math.max(0, AbstractDungeon.player.currentHealth);
    }

    private static int readBlock() {
        return AbstractDungeon.player == null ? 0 : Math.max(0, AbstractDungeon.player.currentBlock);
    }

    private static int[] readMonsterHps() {
        try {
            List<AbstractMonster> ms = AbstractDungeon.getMonsters().monsters;
            int[] out = new int[ms.size()];
            for (int i = 0; i < ms.size(); i++) {
                out[i] = ms.get(i) == null ? 0 : ms.get(i).currentHealth;
            }
            return out;
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    private static int[] readMonsterMaxHps() {
        try {
            List<AbstractMonster> ms = AbstractDungeon.getMonsters().monsters;
            int[] out = new int[ms.size()];
            for (int i = 0; i < ms.size(); i++) {
                out[i] = ms.get(i) == null ? 0 : ms.get(i).maxHealth;
            }
            return out;
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    private static String[] readMonsterNames() {
        try {
            List<AbstractMonster> ms = AbstractDungeon.getMonsters().monsters;
            List<AbstractMonster> whole = MonsterLabels.battle();
            String[] out = new String[ms.size()];
            for (int i = 0; i < ms.size(); i++) {
                out[i] = ms.get(i) == null ? "" : MonsterLabels.of(ms.get(i), whole);
            }
            return out;
        } catch (Throwable ignored) {
            return new String[0];
        }
    }
}
