/*
 * P7 / B188 (user m00001, 2026-11-16): the potion-tiered portfolio.
 */
package sts1solver.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import sts1solver.mirror.World;
import sts1solver.util.Log;

/**
 * P7 / B188: run the portfolio once per "potion tier".
 *
 * <p>The problem this solves: the beam ranks nodes by {@link Solver#score}, which charges the full
 * strategic price of a potion the moment it is drunk (9 HP of a dexterity potion is 18000 points).
 * A line that holds the potion therefore sits 18000 points above every line that drank it, and the
 * "drink first, then play Ghostly Armor" line is squeezed out of the beam long before its +2 block
 * per turn has paid that price back. The live evidence is in docs/PLAN-P7.md section 1: the plan
 * drank the dexterity potion at step 11, one step after the attack it should have cushioned.
 *
 * <p>What this class does instead:
 * <ul>
 *   <li>tier {@code i} may drink at most {@code i} potions (tier 0 is the untouched, potion-free
 *       baseline); inside a tier the potion price is left out of the node score
 *       ({@link Solver.Session#deferPotionCost}), so a drink is no longer a cliff;</li>
 *   <li>every tier is a fresh {@link Solver.Session} over the same root, so the tiers do not share
 *       a frontier and a wide tier cannot inherit the narrow one's potion-free pruning;</li>
 *   <li>the tiers are merged with {@link Solver#better}, i.e. on the same net-HP ruler the panel
 *       prints, which does charge the potion price exactly once; ties go to the line that drank
 *       fewer potions;</li>
 *   <li>budget: tier 0 gets 40% of the job, the remaining 60% is split geometrically over the
 *       higher tiers (2^(K-i) normalised), so "one potion" gets more room than "all potions";</li>
 *   <li>a higher tier also runs a wider beam (default +25% per tier, {@code search.potionBeamStep})
 *       and a proportionally larger parked list / promotion quota, because every potion adds a
 *       drink/keep fork at every node.</li>
 * </ul>
 *
 * <p>P7b (user m00331, PLAN-P7 section 12): the execution unit is a CELL = (beam rung, potion tier).
 * The default order is rung-major -- the narrow beam first runs 0, 1, ... K potions, then the next
 * beam does the same -- because a beam profile is the strongest lever on the answer, so the player
 * should see the narrow, cheap profiles' whole potion story before the expensive wide beams start.
 * Each cell is one fresh session with a single beam (no in-place widening), its own potion ceiling
 * and its own slice of the budget ({@code rungShare * potionShare}). {@code search.potionOrder=tier}
 * restores the pre-P7b layout (one session per tier, the whole beam ladder inside it).
 *
 * <p>Rollback: {@code search.potionTiers=off} in settings.txt makes this class a thin wrapper around
 * a single untiered session (limit = every potion, price charged on every node), which is the
 * pre-P7 behaviour.
 */
public final class PotionTieredSession {
    /**
     * P7c (user m00172): what the game actually reports for this run -- drinkable potions in the
     * belt and the belt's slot capacity. Kept for the log/hint; the tier ceiling itself is computed
     * by {@link #tierCount(int, int, long, int)}.
     */
    private final int usablePotions;
    private final int beltSlots;

    private final World root;
    /** Beams narrow -> wide, the same ladder the untiered portfolio runs. */
    private final int[] ladder;
    private final int layers;
    /** m00448: not final -- resume() hands the job a whole new round of budget. */
    private long budgetMs;
    private final int maxNodes;
    /** Potion-use ceiling per tier; a single MAX_VALUE entry means "untiered / all potions". */
    private final int[] limits;
    /** Fraction of the job budget per potion tier. */
    private final double[] shares;
    /** P7b: fraction of the job budget per beam rung, normalised over {@link #ladder}. */
    private final double[] rungShares;
    /** P7b: one session per (rung, tier) cell instead of one session per tier. */
    private final boolean cellMode;

    private long startedAt = System.currentTimeMillis();
    private Solver.Session current;
    private Solver.Result best;
    /** Tier 0's answer: the potion-free baseline the ticket's counterfactual used to replay for. */
    private Solver.Result baseline;
    private int tier;
    /** P7b: beam rung of the running cell (0 outside cell mode). */
    private int rung;
    private int bestTier = -1;
    private int bestRung = -1;
    private int nodesDone;
    private int expansionsDone;
    private boolean finished;
    /**
     * P9 (user m00711): why the ladder stopped for good -- "tiers" / "cells" / "proven" / "skipped",
     * "" while it still runs. Gameplay.finishQuick() reads it to tell a real answer from a job that a
     * 停止 (or a 跳过 of the last tier) cut short; only real answers may enter PlanCache.
     */
    private String endWhy = "";
    /** B230: the ladder stopped at "proven" -- later tiers were never searched. */
    private boolean provenStop;
    private volatile boolean stopRequested;
    /**
     * m00448 (user m00448 #1): the job was stopped / its budget ran out with cells left. Everything
     * (the running Solver.Session included) stays alive so the next press resumes; the best COMPLETE
     * line is still returned as a pause snapshot, exactly as it used to be handed out on stop.
     */
    private boolean paused;
    private long pausedAt;
    private int tiersRan;
    /** P7b: the running cell's own time budget / node cap (0 = uncapped), for the log and hint. */
    private long cellBudgetMs;
    private int cellNodesCap;

    /**
     * P9 (user m00005): one answer per potion tier, for the panel's 切换 button. Index = tier = the
     * potion ceiling of that tier ({@link #limits}), so 第 i 档 is always "a line that drank exactly
     * i potions" -- see {@link #mergeTier} for the exact-count rule the user chose (m00273 #1).
     */
    private final Solver.Result[] tierResult;
    /** P9: that tier's search converged; the view may say "done" instead of "current best". */
    private final boolean[] tierConverged;
    /** P9: tiers the player skipped with 跳过 (0-based), for the log and the status line. */
    private final java.util.TreeSet<Integer> skipped = new java.util.TreeSet<Integer>();
    /**
     * B230 (user m01999 #2): nodes each tier spent (a cell's nodes are added when the cell ends, the
     * running one is added live by {@link #tierExplored}). The panel needs it to tell "已跳过，一点没算"
     * apart from "算了很多，只是没有恰好 N 瓶的线".
     */
    private final int[] tierExplored;

    public PotionTieredSession(World world, int[] ladder, int layers, long budgetMs, int maxNodes) {
        this.root = world;
        this.ladder = ladder == null || ladder.length == 0 ? new int[]{10} : ladder.clone();
        this.layers = layers;
        this.budgetMs = Math.max(300L, budgetMs);
        this.maxNodes = maxNodes;
        if (!Limits.potionTiers()) {
            // Rollback: one tier, no potion ceiling, the price still charged on every node.
            this.limits = new int[]{Integer.MAX_VALUE};
            this.shares = new double[]{1.0};
            this.usablePotions = 0;
            this.beltSlots = 0;
        } else {
            // P7c: the ceiling comes from the game, never from a fixed number of tiers.
            int usable = Solver.potionCountUsable(world);
            int slots = Solver.potionSlots(world);
            int k = tierCount(usable, slots, this.budgetMs, this.ladder.length);
            this.usablePotions = usable;
            this.beltSlots = slots;
            this.limits = new int[k + 1];
            for (int i = 0; i <= k; i++) {
                this.limits[i] = i;
            }
            this.shares = shares(k);
            Log.info("potion tiers: usable=" + usable + " slots=" + slots
                    + " K=" + k + " tiers=" + this.limits.length);
        }
        this.tierResult = new Solver.Result[this.limits.length];
        this.tierConverged = new boolean[this.limits.length];
        this.tierExplored = new int[this.limits.length];
        this.rungShares = rungShares(this.ladder.length);
        this.cellMode = this.limits.length > 1 && Limits.potionOrderBeam();
    }

    /** Tier 0 = 40%, the rest = 60% split as 2^(K-i) normalised (tier 1 gets the most). */
    private static double[] shares(int k) {
        if (k <= 0) {
            return new double[]{1.0};
        }
        double[] out = new double[k + 1];
        out[0] = 0.40;
        double sum = 0.0;
        for (int i = 1; i <= k; i++) {
            out[i] = Math.pow(2.0, k - i);
            sum += out[i];
        }
        for (int i = 1; i <= k; i++) {
            out[i] = 0.60 * out[i] / sum;
        }
        return out;
    }

    /**
     * P7c (user m00172): how many potion tiers this run needs, read from the GAME instead of a
     * constant. The belt is not always three slots -- Potion Belt and mods change
     * {@code AbstractPlayer.potionSlots} -- and a fight can put new potions in it (Entropic Brew,
     * Alchemize, mod potions), so the ceiling is this run's slot capacity, not today's potion count.
     * With nothing drinkable at the root there is nothing to tier: the job keeps the single
     * potion-free path (no cell, no log, no hint), exactly as before.
     *
     * <p>The one remaining bound is arithmetic, not a taste: every cell has to keep the 300 ms floor
     * the cell scheduler uses, otherwise the extra tiers would be empty shells.
     */
    /** 只有战斗中真的有炼制药水/混沌药水等产药手段时，才额外开放高于当前可用药水数的药水档位。 */
    private static boolean hasPotionGeneratorInCombat() {
        try {
            com.megacrit.cardcrawl.characters.AbstractPlayer p =
                    com.megacrit.cardcrawl.dungeons.AbstractDungeon.player;
            if (p == null) return false;
            if (p.potions != null) {
                for (int i = 0; i < p.potions.size(); i++) {
                    com.megacrit.cardcrawl.potions.AbstractPotion pot = p.potions.get(i);
                    if (pot != null && "EntropicBrew".equals(pot.ID)) return true;
                }
            }
            com.megacrit.cardcrawl.cards.CardGroup[] gs = {p.hand, p.drawPile, p.discardPile};
            for (int g = 0; g < gs.length; g++) {
                if (gs[g] == null || gs[g].group == null) continue;
                for (int i = 0; i < gs[g].group.size(); i++) {
                    com.megacrit.cardcrawl.cards.AbstractCard c = gs[g].group.get(i);
                    if (c != null && ("Venomology".equals(c.cardID) || "White Noise".equals(c.cardID)
                            || "Nilry's Codex".equals(c.cardID) || "Dead Branch".equals(c.cardID))) {
                        return true;
                    }
                }
            }
            return p.hasRelic("Dead Branch") || p.hasRelic("White Beast Statue");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int tierCount(int usablePotions, int potionSlots, long budgetMs, int rungs) {
        if (usablePotions <= 0) {
            return 0;
        }
        int cap = usablePotions;
        if (potionSlots > usablePotions && hasPotionGeneratorInCombat()) {
            cap = potionSlots;
        }
        long floorCells = Math.max(1L, budgetMs / 300L);
        int byBudget = (int)Math.max(1L, floorCells / Math.max(1, rungs)) - 1;
        return Math.max(0, Math.min(cap, byBudget));
    }

    /**
     * P7b: the historical 35/25/25/15 split of the beam ladder, normalised over the ladders actually
     * given. A four-rung ladder therefore keeps its exact old numbers; a shorter one (the quick
     * session's deduped ladder) still spends the whole budget instead of leaving a slice unused.
     */
    private static double[] rungShares(int rungs) {
        int n = Math.max(1, rungs);
        double[] out = new double[n];
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            out[i] = Solver.PORTFOLIO_SHARES[Math.min(i, Solver.PORTFOLIO_SHARES.length - 1)];
            sum += out[i];
        }
        for (int i = 0; i < n; i++) {
            out[i] = out[i] / sum;
        }
        return out;
    }

    /** P7 3.3: base + ceil(base * step * tier / 100), never above the configured top beam. */
    static int tierBeam(int base, int tier) {
        if (tier <= 0 || !Limits.potionBeam()) {
            return base;
        }
        long scaled = base + (long)Math.ceil(base * (double)Limits.potionBeamStep() * tier / 100.0);
        int top = Limits.beam();
        if (top > 0 && scaled > top) {
            scaled = top;
        }
        return (int)Math.max(base, scaled);
    }

    private int limitFor(int i) {
        return this.limits[i];
    }

    private String limitText(int i) {
        return this.limits[i] == Integer.MAX_VALUE ? "all" : String.valueOf(this.limits[i]);
    }

    private int tierNodes() {
        if (this.maxNodes <= 0) {
            return 0;
        }
        return Math.max(200, (int)(this.maxNodes * this.shares[this.tier]));
    }

    /** P7b: cells this job will run (rungs x tiers); 1 in the untiered rollback. */
    int totalCells() {
        return this.limits.length * this.ladder.length;
    }

    /** P7b: flat index of the running cell (rung-major). */
    private int cellIndex() {
        return this.rung * this.limits.length + this.tier;
    }

    /** P7b: step to the next cell, rung-major; false when the ladder is exhausted. */
    private boolean nextCell() {
        this.tier++;
        if (this.tier < this.limits.length) {
            return true;
        }
        this.tier = 0;
        this.rung++;
        return this.rung < this.ladder.length;
    }

    /**
     * B230 (user m01999 #2): the line the session found for a tier's EXACT potion count.
     *
     * <p>{@link Solver.Session#resultForPotions} builds it from the per-count table (a replay, so this
     * is a cold path: tier end, skip, pause, 切换). Falls back to the session's own answer, which
     * {@link #mergeTier} then rejects if it drinks the wrong number of bottles -- the strict rule the
     * user chose (m01989) must not be softened by this helper.
     */
    private static Solver.Result exactOf(Solver.Session s, int limit) {
        if (s == null) {
            return null;
        }
        Solver.Result r = s.resultForPotions(limit);
        if (r != null) {
            return r;
        }
        return s.result();
    }

    /**
     * P9 (user m00273 #1): a tier's answer is only an answer for THAT tier when the line drank exactly
     * {@code limits[i]} potions. A line that used fewer bottles belongs to a lower tier and is already
     * shown there; showing it here again would make "第 2 档" look like a 0-potion plan.
     */
    private void mergeTier(int i, Solver.Result r) {
        if (r == null || i < 0 || i >= this.tierResult.length) {
            return;
        }
        if (this.limits[i] != Integer.MAX_VALUE && r.potionsUsed != this.limits[i]) {
            return;
        }
        Solver.Result old = this.tierResult[i];
        if (old == null || better(r, old)) {
            this.tierResult[i] = r;
        }
    }

    /**
     * P9 (user m00005): jump ahead with the 跳过 button, keeping what the current tier already found.
     *
     * <p>This is NOT {@link #requestStop()}: that one means "the player is done with this job" and
     * pauses the whole ladder (m00448). Here the job keeps going -- only the running tier's remaining
     * budget is abandoned (user m00199 #1: "省下的是本档还没花完的时间"), and the next tier starts in
     * the same call.
     *
     * @return true when the job finished because there was no tier left to jump to.
     */
    public boolean skipTier() {
        return this.skipTier(false);
    }

    /**
     * m01680 (user m01680 #1): 跳过 on a PAUSED tree -- jump one tier and stay paused.
     *
     * <p>The panel keeps the parked tree; throwing it away to "queue" the press lost every tier
     * answer it already held (user m01591). Here the ladder advances IN PLACE: the skipped tier's
     * remaining budget is abandoned, the next tier is built, and the job is paused again before a
     * single node runs -- so the next 计算 resumes exactly there, and 切换 still shows the answers
     * the earlier tiers produced.
     */
    public boolean skipTierHolding() {
        return this.skipTier(true);
    }

    private boolean skipTier(boolean hold) {
        if (this.finished) {
            return false;
        }
        if (this.limits.length <= 1) {
            return false;
        }
        if (this.paused) {
            // m00500 (user m00500 #1): skipping a paused job CONTINUES it. The paused tier is about
            // to be dropped anyway, so nothing has to be resumed -- only the idle span has to be
            // handed back, or the next tier's budget would be eaten by the time spent paused.
            long idle = Math.max(0L, System.currentTimeMillis() - this.pausedAt);
            this.paused = false;
            this.pausedAt = 0L;
            this.startedAt += idle;
            Log.info("potion skip: unpause (m00500) idle=" + idle + "ms");
        }
        // A skip supersedes a pending stop: the player just asked to keep going.
        this.stopRequested = false;
        int from = this.tier;
        Solver.Session dropped = this.current;
        if (dropped != null) {
            Solver.Result partial = dropped.result();
            if (partial == null) {
                // B230 (user m01999 #2): the session has not ended, so result() is still null. The old
                // code merged null here and the line the tier had already found was LOST on 跳过 --
                // the tree was then thrown away. Ask the live tree instead.
                partial = dropped.liveSnapshot();
            }
            // The tier's OWN answer: exactly its bottle count. result()/liveSnapshot() are the
            // session's global best, which may drink fewer bottles and must not be shown as this tier.
            Solver.Result exact = exactOf(dropped, this.limits[from]);
            this.mergeTier(from, exact == null ? partial : exact);
            this.merge(partial);
            // The frontier is thrown away, so its work has to be folded into the totals here:
            // nodes() only adds current.nodes() while current is non-null.
            this.nodesDone += dropped.nodes();
            this.tierExplored[from] += dropped.nodes();
            this.expansionsDone += dropped.expansions();
            this.current = null;
        }
        this.skipped.add(from);
        if (this.cellMode) {
            // m00273 #2: 跳过 in cell mode goes to the next RUNG's tier 0, not to the next tier of
            // this rung -- the player asked for "the next potion tier", not "the next beam cell".
            this.tier = 0;
            this.rung++;
            if (this.rung >= this.ladder.length) {
                this.finishAll("skipped");
                Log.info("potion cell: skip tier=" + from + " (ladder exhausted) skipped=" + this.skipped);
                return true;
            }
            Log.info("potion cell: skip tier=" + from + " -> rung=" + (this.rung + 1) + "/" + this.ladder.length
                    + " tier=1/" + this.limits.length + " skipped=" + this.skipped);
            if (hold) {
                // m01680: build the next cell so the paused job still has a tier to show and to skip
                // again, then stop it before any slice runs.
                this.startCell();
                this.pause("hold");
            }
            return false;
        }
        this.tier = from + 1;
        if (this.tier >= this.limits.length) {
            this.finishAll("skipped");
            Log.info("potion tier: skip tier=" + from + " (ladder exhausted) skipped=" + this.skipped);
            return true;
        }
        this.startTier();
        Log.info("potion tier: skip from=" + from + " to=" + this.tier
                + " skipped=" + this.skipped
                + " left=" + Math.max(0L, this.budgetMs - (System.currentTimeMillis() - this.startedAt)) + "ms");
        if (hold) {
            // m01680: the new tier exists but has not run; park it again (pause() ignores an
            // already-paused job, e.g. when startTier() ran out of budget and paused on its own).
            this.pause("hold");
        }
        return false;
    }

    /**
     * P9: is there a tier left to jump to right now? The same guards as {@link #skipTier()}, plus a
     * running tier (between tiers the job is momentarily about to start the next one).
     */
    public boolean canSkipTier() {
        // m00500 (user m00500 #1): a paused tier is still a tier -- the player pressed 跳过 to get
        // PAST it, not to be told there is nothing to skip. Only a finished job, or the moment
        // between two tiers (no cell running yet), has nothing to jump from.
        return !this.finished && this.limits.length > 1 && this.current != null;
    }

    /** P9: how many potion tiers this job has (1 = no tiering, so 跳过/切换 have nothing to do). */
    public int tiers() {
        return this.limits.length;
    }

    public int tierIndex() {
        return this.tier;
    }

    public boolean tierRunning(int i) {
        return this.current != null && !this.finished && !this.paused && this.tier == i;
    }

    public Solver.Result tierResult(int i) {
        if (i < 0 || i >= this.tierResult.length) {
            return null;
        }
        Solver.Result done = this.tierResult[i];
        if (done != null) {
            return done;
        }
        // m00500 #2 / B230 (user m01999 #2): a running tier has not merged its answer yet, so on-demand
        // ask the session for a line that drinks EXACTLY this tier's bottles. The old code returned
        // the session's global best, which mergeTier would have rejected -- i.e. 切换 showed a
        // lower tier's line under this tier's name, and after the merge it showed nothing at all.
        //
        // This path RUNS A REPLAY (Solver.buildResult), so it is called on a 切换 press only, never
        // per frame: Gameplay.captureTierViews uses tierMergedResult() instead.
        if (this.current != null && this.tier == i) {
            return exactOf(this.current, this.limits[i]);
        }
        return null;
    }

    /** B230: the merged answer of tier {@code i} (cheap, no replay); null while it has none. */
    public Solver.Result tierMergedResult(int i) {
        if (i < 0 || i >= this.tierResult.length) {
            return null;
        }
        return this.tierResult[i];
    }

    /** B230: nodes tier {@code i} spent so far, the running tier included. */
    public int tierExplored(int i) {
        if (i < 0 || i >= this.tierExplored.length) {
            return 0;
        }
        int n = this.tierExplored[i];
        if (this.current != null && this.tier == i) {
            n += this.current.nodes();
        }
        return n;
    }

    /** B230: did the ladder stop before tier i because an earlier tier already won for free? */
    public boolean tierNotRun(int i) {
        return this.provenStop && !this.cellMode && i > this.tier;
    }

    /** B230: is tier i the paused tier? (a paused job keeps its tree; "paused" is not "finished"). */
    public boolean tierPaused(int i) {
        return this.paused && this.current != null && this.tier == i;
    }

    /** B230: does the running tier already hold a line with EXACTLY its potion count? Cheap. */
    public boolean tierHasExact(int i) {
        return i >= 0 && i < this.limits.length && this.current != null && this.tier == i
                && this.current.hasLineForPotions(this.limits[i]);
    }

    /** B230: is that exact-count line a win? Cheap; false when there is none. */
    public boolean tierExactWin(int i) {
        return tierHasExact(i) && this.current.lineWinForPotions(this.limits[i]);
    }

    /** B230: that exact-count line's net HP loss; 0 when there is none. Cheap. */
    public int tierExactNet(int i) {
        return tierHasExact(i) ? this.current.lineNetForPotions(this.limits[i]) : 0;
    }

    public boolean tierConverged(int i) {
        return i >= 0 && i < this.tierConverged.length && this.tierConverged[i];
    }

    public boolean tierSkipped(int i) {
        return this.skipped.contains(i);
    }

    /** P9: the panel's running line, e.g. "药水档 2/3（1 瓶）· 已跳过 1 档". */
    public String tierText() {
        if (this.limits.length <= 1) {
            return "";
        }
        StringBuilder sb = new StringBuilder("药水档 ")
                .append(this.tier + 1).append('/').append(this.limits.length)
                .append("（").append(this.limitText(this.tier)).append(" 瓶）");
        if (!this.skipped.isEmpty()) {
            sb.append(" · 已跳过 ").append(this.skipped.size()).append(" 档");
        }
        return sb.toString();
    }

    private void startTier() {
        long elapsed = System.currentTimeMillis() - this.startedAt;
        long left = Math.max(300L, this.budgetMs - elapsed);
        // B228 (user m01470): "unlimited" is the sentinel 1e9; slicing it by the tier share turned it
        // into 4e8, so Solver.widenToNextRung() no longer saw the job as unlimited and put the B171
        // 2 * narrow node cap on the LAST rung -- the ladder then paused there instead of moving on to
        // the next tier, and the panel showed no plan for tiers 1/2. Pass the sentinel through.
        long b = sts1solver.ui.DeepBudget.unlimited(this.budgetMs)
                ? sts1solver.ui.DeepBudget.UNLIMITED
                : Math.max(300L, Math.min((long)(this.shares[this.tier] * this.budgetMs), left));
        int[] beams = new int[this.ladder.length];
        for (int i = 0; i < beams.length; i++) {
            beams[i] = tierBeam(this.ladder[i], this.tier);
        }
        int tierNodes = tierNodes();
        int[] caps = null;
        int firstNodes = 0;
        if (tierNodes > 0) {
            caps = new int[Math.max(0, beams.length - 1)];
            for (int i = 1; i < beams.length; i++) {
                caps[i - 1] = Math.max(200,
                        tierNodes * Solver.PORTFOLIO_SHARES[Math.min(i, Solver.PORTFOLIO_SHARES.length - 1)] / 100);
            }
            firstNodes = Math.max(200, tierNodes * Solver.PORTFOLIO_SHARES[0] / 100);
        }
        long[] deadlines = Solver.rungDeadlines(beams.length, b);
        int[] widen = beams.length <= 1 ? null : Arrays.copyOfRange(beams, 1, beams.length);
        Solver.Session session = new Solver.Session(this.root, beams[0], this.layers, b, firstNodes, 0);
        session.planWidening(widen, deadlines, caps);
        session.limitPotionUses(this.limitFor(this.tier));
        // A single-tier run (no potions in the belt, or the rollback switch) keeps the old ranking
        // exactly: there is nothing to defer and no tier to merge against.
        session.deferPotionCost(this.limits.length > 1);
        int parked = 0;
        int promotions = 0;
        if (this.tier > 0) {
            parked = Math.max(2000, 32 * beams[0]);
            promotions = Math.max(60, beams[0] / 2);
            session.setCaps(parked, promotions);
        }
        // Only a real tier run suppresses the B174 plan-vs-potion-free replay; a single-tier run
        // (no potions, or search.potionTiers=off) keeps the old post-run probe.
        if (this.limits.length > 1) {
            session.markTiered();
        }
        this.current = session;
        this.cellBudgetMs = b;
        this.cellNodesCap = firstNodes;
        this.tiersRan = this.tier + 1;
        Log.info("potion tier: start tier=" + this.tier + "/" + (this.limits.length - 1)
                + " limit=" + this.limitText(this.tier)
                + " beams=" + Arrays.toString(beams)
                + " budgetMs=" + b
                + " firstNodes=" + firstNodes
                + (this.tier > 0 ? " deferredCap=" + parked + " promotions=" + promotions : ""));
    }

    /**
     * P7b: start one (rung, tier) cell. One fresh session, ONE beam (no in-place widening: the
     * point of the cell order is that the next beam is a separate, comparable run), its own potion
     * ceiling, its own budget slice and its own node slice.
     */
    private boolean startCell() {
        long elapsed = System.currentTimeMillis() - this.startedAt;
        long left = this.budgetMs - elapsed;
        if (left <= 300L) {
            // m00448: out of budget is a pause, not an ending -- the cells already run keep their
            // results and the next press continues from the next cell.
            this.pause("time");
            return false;
        }
        int beam = tierBeam(this.ladder[this.rung], this.tier);
        long wanted = (long)(this.budgetMs * this.rungShares[this.rung] * this.shares[this.tier]);
        // B228: same rule as startTier -- a cell of an unlimited job stays unlimited.
        long b = sts1solver.ui.DeepBudget.unlimited(this.budgetMs)
                ? sts1solver.ui.DeepBudget.UNLIMITED
                : Math.max(300L, Math.min(wanted, left));
        int cellNodes = 0;
        if (this.maxNodes > 0) {
            cellNodes = Math.max(200,
                    (int)(this.maxNodes * this.rungShares[this.rung] * this.shares[this.tier]));
        }
        Solver.Session session = new Solver.Session(this.root, beam, this.layers, b, cellNodes, 0);
        // A cell is one beam: no widening ladder inside it.
        session.planWidening(null);
        session.limitPotionUses(this.limitFor(this.tier));
        session.deferPotionCost(true);
        session.markTiered();
        int parked = 0;
        int promotions = 0;
        if (this.tier > 0) {
            parked = Math.max(2000, 32 * beam);
            promotions = Math.max(60, beam / 2);
            session.setCaps(parked, promotions);
        }
        this.current = session;
        this.cellBudgetMs = b;
        this.cellNodesCap = cellNodes;
        this.tiersRan = cellIndex() + 1;
        Log.info("potion cell: start rung=" + (this.rung + 1) + "/" + this.ladder.length
                + " tier=" + (this.tier + 1) + "/" + this.limits.length
                + " limit=" + this.limitText(this.tier)
                + " beam=" + beam
                + " budgetMs=" + b
                + " nodes=" + cellNodes
                + (this.tier > 0 ? " deferredCap=" + parked + " promotions=" + promotions : ""));
        return true;
    }

    private void logTier(Solver.Result r) {
        if (r == null) {
            Log.info("potion tier: done tier=" + this.tier + " no result");
            return;
        }
        Log.info("potion tier: done tier=" + this.tier + "/" + (this.limits.length - 1)
                + " limit=" + this.limitText(this.tier)
                + " win=" + r.win
                + " hp=" + r.hpLoss
                + " net=" + Solver.netOf(r)
                + " potions=" + r.potionsUsed
                + " nodes=" + r.totalNodes
                + " ms=" + r.millis
                + " reason=" + r.reason
                + " proven=" + r.provenOptimal);
        if (this.tier == 0) {
            Log.info("potion tier: baseline tier=0 loss=" + Solver.netOf(r)
                    + " potions=" + r.potionsUsed + " win=" + r.win);
        }
    }

    private void logCell(Solver.Result r) {
        String at = " rung=" + (this.rung + 1) + "/" + this.ladder.length
                + " tier=" + (this.tier + 1) + "/" + this.limits.length
                + " limit=" + this.limitText(this.tier);
        if (r == null) {
            Log.info("potion cell: done" + at + " no result");
            return;
        }
        Log.info("potion cell: done" + at
                + " win=" + r.win
                + " net=" + Solver.netOf(r)
                + " potions=" + r.potionsUsed
                + " nodes=" + r.totalNodes
                + " ms=" + r.millis
                + " reason=" + r.reason
                + " proven=" + r.provenOptimal);
    }

    private void merge(Solver.Result r) {
        if (r == null) {
            return;
        }
        if (this.best == null || better(r, this.best)) {
            this.best = r;
            this.bestTier = this.tier;
            this.bestRung = this.rung;
        }
    }

    /**
     * Net HP first (the panel's ruler); on an exact tie, the line that drank fewer potions wins.
     *
     * <p>B222 (user m01003): a line that satisfies the FORCE directive outranks one that does not,
     * whatever the net. Tiers are searched separately, so tier 0 (no potion) always produces the best
     * net while never drinking a forced bottle; merging by net alone therefore threw the compliant
     * tier-1 answer away and the job reported "no solution under the current policy" even though a
     * valid line existed.
     */
    private static boolean better(Solver.Result a, Solver.Result b) {
        if (a.forcedUnsatisfied != b.forcedUnsatisfied) {
            return !a.forcedUnsatisfied;
        }
        if (Solver.better(a, b)) {
            return true;
        }
        if (Solver.better(b, a)) {
            return false;
        }
        return a.potionsUsed < b.potionsUsed;
    }

    /**
     * m00448: stop with the tree intact. Rows that already finished keep their results; the running
     * cell keeps its own frontier and is resumed with {@link #resume(long)}.
     */
    private void pause(String why) {
        if (this.finished || this.paused) {
            return;
        }
        // No node accounting here: the running cell stays alive and resume() continues it, so its
        // nodes are still counted through nodes() (nodesDone + current.nodes()). Adding them now would
        // count the same work twice after the second pause.
        if (this.current != null) {
            Solver.Result snap = this.current.result();
            if (snap == null) {
                // B230: pausing a RUNNING tier used to merge null, so the答案 the tree already held was
                // not visible through 切换 until the job resumed and ended. Take the live tree's best.
                snap = this.current.liveSnapshot();
            }
            this.merge(snap);
            Solver.Result exact = exactOf(this.current, this.limits[this.tier]);
            this.mergeTier(this.tier, exact == null ? snap : exact);
        }
        this.paused = true;
        this.pausedAt = System.currentTimeMillis();
        Log.info("potion job paused (m00448): why=" + why
                + " cell=" + (this.current == null ? "-" : (cellIndex() + 1) + "/" + totalCells())
                + " best=" + (this.best == null ? "none" : ("net=" + Solver.netOf(this.best)
                        + " potions=" + this.best.potionsUsed + " win=" + this.best.win)));
    }

    /** m00448: true while the job waits for {@link #resume(long)}. */
    public boolean paused() {
        return this.paused;
    }

    /**
     * m00448 (user m00448 #1): continue with a fresh budget. The idle span is handed back and the
     * running cell gets the whole extra round (the cell's own deadline is what stops it, so the extra
     * milliseconds have to reach it, not just the outer job).
     */
    public boolean resume(long extraMs) {
        if (this.finished || !this.paused) {
            return false;
        }
        long now = System.currentTimeMillis();
        long idle = Math.max(0L, now - this.pausedAt);
        this.paused = false;
        // The job's own stop flag must be cleared too: advance() forwards it to the running cell on
        // every slice, so leaving it set would stop the resumed cell again on its first slice.
        this.stopRequested = false;
        this.startedAt += idle;
        if (extraMs > 0L) {
            this.budgetMs += extraMs;
        }
        if (this.current != null) {
            this.current.resume(extraMs);
        }
        Log.info("potion job resume (m00448): +" + extraMs + "ms cell="
                + (this.current == null ? "-" : (cellIndex() + 1) + "/" + totalCells()));
        return true;
    }

    private void finishAll(String why) {
        if (this.finished) {
            return;
        }
        // P9 (user m00711): remember WHY, and mark the answer final only when the ladder itself ran
        // out of work. "skipped" means the player jumped over the remaining tiers, so the line is the
        // best of what WAS searched, not a converged answer for this fight -- it must not be cached.
        this.endWhy = why;
        // B230: "proven" means the ladder stopped because an earlier tier already won for free; the
        // later tiers were never searched, and the panel must say that instead of "还没开始算".
        this.provenStop = "proven".equals(why);
        if (this.best != null) {
            this.best.totalNodes = this.nodesDone;
            this.best.totalExpansions = this.expansionsDone;
            this.best.passes = Math.max(1, this.tiersRan);
            this.best.terminal = !"skipped".equals(why);
        }
        if (this.cellMode) {
            Log.info("potion tiers: cells=" + totalCells() + " ran=" + this.tiersRan
                    + " bestCell=" + (this.best == null ? "-1/-1" : (this.bestRung + 1) + "/" + (this.bestTier + 1))
                    + " why=" + why
                    + " baselineNet=" + (this.baseline == null ? -1 : Solver.netOf(this.baseline))
                    + " bestNet=" + (this.best == null ? -1 : Solver.netOf(this.best))
                    + " bestPotions=" + (this.best == null ? -1 : this.best.potionsUsed)
                    + " skipped=" + this.skipped);
        } else if (this.limits.length > 1) {
            Log.info("potion tiers: tiers=" + this.limits.length + " ran=" + (this.tier + 1)
                    + " bestTier=" + this.bestTier + " why=" + why
                    + " baselineNet=" + (this.baseline == null ? -1 : Solver.netOf(this.baseline))
                    + " bestNet=" + (this.best == null ? -1 : Solver.netOf(this.best))
                    + " bestPotions=" + (this.best == null ? -1 : this.best.potionsUsed)
                    + " skipped=" + this.skipped);
        }
        this.finished = true;
    }

    private void tierDone(Solver.Result r) {
        Solver.Session done = this.current;
        if (this.tier == 0) {
            this.baseline = r;
        }
        this.merge(r);
        // B230 (user m01999 #2): hand mergeTier the line that drinks EXACTLY this tier's bottles. r is
        // the session's global best, which usually drank fewer, so mergeTier dropped it and the tier
        // ended with converged=true and no answer at all.
        this.mergeTier(this.tier, exactOf(done, this.limits[this.tier]));
        this.tierExplored[this.tier] += done == null ? 0 : done.nodes();
        this.tierConverged[this.tier] = true;
        this.logTier(r);
        this.current = null;
        if (this.stopRequested) {
            // m00448: the cell that just finished is complete, so it is kept (merged above); the job
            // itself is paused so 继续 runs the remaining tiers instead of starting over.
            this.pause("stopped");
            return;
        }
        // A proven-optimal win, or a win that costs nothing on the shared ruler, cannot be improved
        // by drinking more potions; the later tiers would only re-search the same fight.
        // B222 (user m01003): only a line that actually obeys the FORCE directive may stop the ladder --
        // "wins for free without the forced potion" is exactly the answer the policy forbids.
        if (r != null && r.win && !r.forcedUnsatisfied
                && (r.provenOptimal || Solver.netOf(r) <= 0)) {
            this.finishAll("proven");
            return;
        }
        if (this.tier + 1 >= this.limits.length) {
            this.finishAll("tiers");
            return;
        }
        this.tier++;
    }

    private void cellDone(Solver.Result r) {
        if (r != null && this.tier == 0
                && (this.baseline == null || Solver.better(r, this.baseline))) {
            this.baseline = r;
            Log.info("potion tier: baseline tier=0 loss=" + Solver.netOf(this.baseline)
                    + " potions=" + this.baseline.potionsUsed + " win=" + this.baseline.win
                    + " cells=" + (cellIndex() + 1) + "/" + totalCells());
        }
        Solver.Session done = this.current;
        this.merge(r);
        // B230: same rule as tierDone -- the cell's OWN exact-count line, not its global best.
        this.mergeTier(this.tier, exactOf(done, this.limits[this.tier]));
        this.tierExplored[this.tier] += done == null ? 0 : done.nodes();
        this.tierConverged[this.tier] = true;
        this.logCell(r);
        this.current = null;
        if (this.stopRequested) {
            this.pause("stopped");
            return;
        }
        if (r != null && r.win && !r.forcedUnsatisfied
                && (r.provenOptimal || Solver.netOf(r) <= 0)) {
            this.finishAll("proven");
            return;
        }
        if (!this.nextCell()) {
            this.finishAll("cells");
        }
    }

    public boolean advance(long sliceMs) {
        if (this.finished) {
            return true;
        }
        if (this.paused) {
            return false;
        }
        if (this.current == null) {
            if (this.stopRequested) {
                // m00448: pausing with no cell running (between cells) keeps the finished cells.
                this.pause("stopped");
                return false;
            }
            if (this.cellMode) {
                if (!this.startCell()) {
                    return this.finished;
                }
            } else {
                long left = this.budgetMs - (System.currentTimeMillis() - this.startedAt);
                if (this.tier > 0 && left <= 250L) {
                    this.pause("time");
                    return false;
                }
                this.startTier();
            }
        }
        if (this.stopRequested) {
            this.current.requestStop();
        }
        if (!this.current.advance(Math.max(4L, sliceMs))) {
            // m00448 + Gen-3 budget fix: when a single tier hits its own time slice (e.g. tier 0
            // used 3.2s of an 8s budget) and the user did NOT click Stop, advance to the remaining
            // potion tiers (1-potion / 2-potion) instead of pausing the entire job with 4.8s unused!
            if (this.current != null && this.current.paused()) {
                long leftMs = this.budgetMs - (System.currentTimeMillis() - this.startedAt);
                boolean hasMoreTiers = this.cellMode
                        ? (this.rung < this.ladder.length && leftMs > 400L)
                        : (this.tier + 1 < this.limits.length && leftMs > 400L);
                if (!this.stopRequested && hasMoreTiers) {
                    Solver.Result snap = this.current.result();
                    if (snap == null) {
                        snap = this.current.liveSnapshot();
                    }
                    this.nodesDone += this.current.nodes();
                    this.expansionsDone += this.current.expansions();
                    if (this.cellMode) {
                        this.cellDone(snap);
                    } else {
                        this.tierDone(snap);
                    }
                    return this.finished;
                }
                this.pause("cell");
            }
            return false;
        }
        Solver.Result r = this.current.result();
        this.nodesDone += this.current.nodes();
        this.expansionsDone += this.current.expansions();
        if (this.cellMode) {
            this.cellDone(r);
        } else {
            this.tierDone(r);
        }
        return this.finished;
    }

    public boolean finished() {
        return this.finished;
    }

    /** P9 (user m00711): why the ladder ended ("" while it still runs). */
    public String endWhy() {
        return this.endWhy;
    }

    public Solver.Result result() {
        return this.best;
    }

    public void requestStop() {
        this.stopRequested = true;
        Solver.Session s = this.current;
        if (s != null) {
            s.requestStop();
        }
    }

    /** Total nodes of every tier finished so far plus the running one (panel total). */
    public int nodes() {
        if (this.finished) {
            return this.nodesDone;
        }
        return this.nodesDone + (this.current == null ? 0 : this.current.nodes());
    }

    public int passNodes() {
        return this.current == null ? 0 : this.current.passNodes();
    }

    public int expansions() {
        if (this.finished) {
            return this.expansionsDone;
        }
        return this.expansionsDone + (this.current == null ? 0 : this.current.expansions());
    }

    /** Cells started so far (1-based while running); 1 while the untiered rollback runs. */
    public int passes() {
        return Math.max(1, this.tiersRan);
    }

    public int rung() {
        if (this.cellMode) {
            return this.rung;
        }
        return this.current == null ? -1 : this.current.rung();
    }

    public int rungs() {
        if (this.cellMode) {
            return this.ladder.length;
        }
        return this.current == null ? 0 : this.current.rungs();
    }

    public int beamWidth() {
        return this.current == null ? -1 : this.current.beamWidth();
    }

    public int layersRun() {
        return this.current == null ? 0 : this.current.layersRun();
    }

    public int bestActions() {
        if (this.finished) {
            return this.best == null ? 0 : this.best.plan.size();
        }
        if (this.current != null) {
            return this.current.bestActions();
        }
        return this.best == null ? 0 : this.best.plan.size();
    }

    public List<Action> bestPath() {
        if (this.finished) {
            return null;
        }
        return this.current == null ? null : this.current.bestPath();
    }

    public boolean bestIsWin() {
        if (this.finished) {
            return this.best != null && this.best.win;
        }
        if (this.current != null) {
            return this.current.bestIsWin();
        }
        return this.best != null && this.best.win;
    }

    public int bestHpLoss() {
        if (this.finished) {
            return this.best == null ? -1 : this.best.hpLoss;
        }
        if (this.current != null) {
            int running = this.current.bestHpLoss();
            if (running >= 0) {
                return running;
            }
        }
        return this.best == null ? -1 : this.best.hpLoss;
    }

    public int bestNetHpLoss() {
        if (this.finished) {
            return this.best == null ? -1 : Solver.netOf(this.best);
        }
        if (this.current != null) {
            int running = this.current.bestNetHpLoss();
            if (running >= 0) {
                return running;
            }
        }
        return this.best == null ? -1 : Solver.netOf(this.best);
    }

    /** B115: the line the panel should preview right now. */
    public List<Action> previewPath() {
        List<Action> running = bestPath();
        if (running != null) {
            return running;
        }
        if (this.best == null || this.best.plan == null || this.best.plan.isEmpty()) {
            return null;
        }
        ArrayList<Action> out = new ArrayList<Action>(this.best.plan.size());
        for (Solver.Step step : this.best.plan) {
            out.add(step.action);
        }
        return out;
    }

    public boolean previewWin() {
        return bestIsWin();
    }

    public int previewHpLoss() {
        return bestHpLoss();
    }

    public int previewNetHpLoss() {
        return bestNetHpLoss();
    }

    public void compensatePause(long ms) {
        if (ms > 0L) {
            this.startedAt += ms;
            if (this.current != null) {
                this.current.compensatePause(ms);
            }
        }
    }

    public String phase() {
        if (this.finished) {
            return "done";
        }
        if (this.current == null) {
            return "准备中";
        }
        String h = hint();
        String body;
        if (this.cellMode) {
            body = "beam=" + this.current.beamWidth() + " layers=" + this.current.layersRun();
        } else if (this.current.rung() > 0) {
            body = "加宽搜 beam=" + this.current.beamWidth() + "（第 "
                    + (this.current.rung() + 1) + "/" + this.current.rungs() + " 档）";
        } else {
            body = "窄搜 beam=" + this.current.beamWidth() + " layers=" + this.current.layersRun();
        }
        return h.isEmpty() ? body : h + " \u00b7 " + body;
    }

    /**
     * P7b (user m00331): the one-line potion-worldline hint the panel and the status line show, e.g.
     * {@code 药水 ≤1 瓶（2/3，槽 3）· beam 28（2/4 档）· 0 瓶基线 净损 15}. Empty outside cell mode, so
     * the untiered run and the tier-order rollback print exactly what they printed before. The
     * {@code 槽 N} part (P7c) is the belt capacity the game reported, which is why the tier ceiling
     * can exceed the vanilla three.
     */
    public String hint() {
        // P7d: the hint is shown for the tier layout too -- with the tier order as the default, the
        // "which potion worldline is running" line would otherwise disappear from the panel. Only
        // the untiered run (one limit: no potions in the belt / search.potionTiers=off) stays silent.
        if (this.limits.length <= 1) {
            return "";
        }
        int t = Math.max(0, Math.min(this.tier, this.limits.length - 1));
        int r = Math.max(0, Math.min(this.rung, this.ladder.length - 1));
        StringBuilder b = new StringBuilder();
        b.append("药水 \u2264").append(this.limitText(t)).append(" 瓶（")
                .append(t + 1).append("/").append(this.limits.length);
        if (this.beltSlots > 0) {
            b.append("，槽 ").append(this.beltSlots);
        }
        b.append("）");
        int beam = this.current != null ? this.current.beamWidth() : tierBeam(this.ladder[r], t);
        b.append(" \u00b7 beam ").append(beam);
        if (this.cellMode) {
            b.append("（").append(r + 1).append("/").append(this.ladder.length).append(" 档）");
        } else if (this.current != null && this.current.rungs() > 1) {
            b.append("（加宽 ").append(this.current.rung() + 1)
                    .append("/").append(this.current.rungs()).append(" 档）");
        }
        if (this.baseline != null) {
            b.append(" \u00b7 0 瓶基线 净损 ").append(Solver.netOf(this.baseline));
        }
        return b.toString();
    }

    /** P7c test hook: the drinkable potions / belt slots the game reported when the job was built. */
    public int usablePotionsForTest() {
        return this.usablePotions;
    }

    /** P7c test hook: belt capacity the game reported (0 = not read / rollback). */
    public int slotsForTest() {
        return this.beltSlots;
    }

    /** P7b test hook: the job runs one session per (rung, tier) cell. */
    public boolean cellMode() {
        return this.cellMode;
    }

    /** P7b: cells this job will run (the untiered rollback reports 1). */
    public int cellsForTest() {
        return this.cellMode ? totalCells() : 1;
    }

    /** P7b: the running cell's potion ceiling (or the running tier's in tier order). */
    public int curLimit() {
        return this.limitFor(Math.max(0, Math.min(this.tier, this.limits.length - 1)));
    }

    /** P7b: the running cell's budget in milliseconds. */
    public long cellBudgetMs() {
        return this.cellBudgetMs;
    }

    /** P7 test hook: how many tiers this job will run (1 = untiered / no potions). */
    public int tiersForTest() {
        return this.limits.length;
    }

    /** P7 test hook: the tier that produced {@link #result()}, or -1 while none finished. */
    public int bestTierForTest() {
        return this.bestTier;
    }

    /** P7b test hook: the rung that produced {@link #result()}, or -1 while none finished. */
    public int bestRungForTest() {
        return this.bestRung;
    }
}
