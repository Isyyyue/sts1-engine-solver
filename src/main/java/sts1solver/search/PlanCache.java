package sts1solver.search;

import sts1solver.util.Log;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;

/**
 * In-memory plan cache, modelled on the reference solver's {@code SolvedRouteCache}.
 *
 * <p>The reference keys its cache on the FULL state plus everything that can change the answer: the
 * game and mod versions, the seed, act, floor, <b>ascension</b>, encounter, modifiers, and its whole
 * policy object (theft policy, beam portfolio switches, ...). The point is that "the same position
 * under the same settings" must produce the same plan, so it can be answered instantly the second
 * time -- pressing 计算 twice, replanning after a no-op drift, or reopening the same fight.
 *
 * <p>Ours is deliberately simpler but keeps the same guarantees: the key is the live combat digest
 * (which already covers hand/draw/discard/exhaust, HP/block/energy, powers, relics, monsters and
 * turn/phase) plus ascension, the escape policy, and the content certification. A state that differs
 * in any of those gets a different key and is searched for real.
 *
 * <p>B227 (user m01039): an entry is a whole <b>run</b>, not one answer. A save-scum must get back
 * the tier table the player had -- 智能 (the best of the complete lines) plus every tier's own
 * answer -- and a line only counts as an answer when it walked the battle to its end
 * ({@link Solver.Result#lineFinished} or {@link Solver.Result#win}). The ladder not being finished is
 * not a reason to throw the answers away; that was B226 overshooting.
 */
public final class PlanCache {

    private static final int MAX_ENTRIES = 64;

    /** One search run's answers, kept together so the 切换 table survives a save-scum. */
    public static final class Run {
        /** 智能: the best COMPLETE line of the run (null when only some tiers produced one). */
        public final Solver.Result smart;
        /** Per-tier answer; a null slot means that tier had no complete line. */
        public final Solver.Result[] tiers;
        public final boolean[] done;
        public final boolean[] skipped;
        /**
         * B227: the run was cut short (stopped / skipped / budget) while at least one complete line
         * existed. Such an entry is shown ONCE PER PLAYER OBJECT, then the next 计算 recomputes.
         */
        public final boolean snapshot;
        /**
         * B227 (user m01077): the player object the snapshot was last shown to. A save-scum installs
         * a fresh {@code AbstractPlayer}, so the same entry is shown again after it -- as long as the
         * player did not press 重算 (which removes the entry) or press 计算 a second time on the same
         * board (which is the recompute request).
         */
        public WeakReference<Object> shownFor;
        final long createdAt;

        public Run(Solver.Result smart, Solver.Result[] tiers, boolean[] done, boolean[] skipped,
                   boolean snapshot) {
            this.smart = smart;
            this.tiers = tiers;
            this.done = done;
            this.skipped = skipped;
            this.snapshot = snapshot;
            this.createdAt = System.currentTimeMillis();
        }

        public int tierCount() {
            return tiers == null ? 0 : tiers.length;
        }

        public Solver.Result tier(int i) {
            return tiers == null || i < 0 || i >= tiers.length ? null : tiers[i];
        }

        public boolean done(int i) {
            return done != null && i >= 0 && i < done.length && done[i];
        }

        public boolean skipped(int i) {
            return skipped != null && i >= 0 && i < skipped.length && skipped[i];
        }

        /** True when this run has anything at all to show. */
        public boolean hasAnswer() {
            if (smart != null) {
                return true;
            }
            for (int i = 0; tiers != null && i < tiers.length; i++) {
                if (tiers[i] != null) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Insertion-ordered LRU (oldest first). */
    private static final LinkedHashMap<String, Run> CACHE = new LinkedHashMap<String, Run>(16, 0.75f, false);

    private static int hits;
    private static int misses;

    private PlanCache() {
    }

    /**
     * Key for "this exact position under these exact settings".
     *
     * @param stateDigest live combat digest
     * @param ascension   ascension level (A0 vs A20 are different games)
     * @param policy      escape policy label
     * @param content     content certification line (vanilla vs mod/trusted)
     */
    public static String key(String stateDigest, int ascension, String policy, String content) {
        // B167 (user m18895): the digest carries the action manager's mid-flight fields (ph=/q=/use=/
        // end=), which are not part of the position -- the same board reloaded one frame later
        // differs only there. Keying on the raw digest made the reload a miss and searched the whole
        // plan again. Key on the stable projection instead (Digest.stable is idempotent).
        String stable = stateDigest == null ? "" : sts1solver.mirror.Digest.stable(stateDigest);
        return "s1|" + stable + "|a" + ascension + "|" + policy + "|" + content;
    }

    /** The entry for a key, counting a hit only when it actually holds an answer. */
    public static synchronized Run takeRun(String key) {
        Run run = key == null ? null : CACHE.get(key);
        if (run == null || !run.hasAnswer()) {
            misses++;
            return null;
        }
        hits++;
        Log.info("plan cache: hit (" + key.hashCode() + ") entries=" + CACHE.size()
                + " hits=" + hits + " misses=" + misses + " snapshot=" + run.snapshot
                + " tiers=" + run.tierCount());
        return run;
    }

    /** The entry for a key without counting a hit/miss. */
    public static synchronized Run getRun(String key) {
        Run run = key == null ? null : CACHE.get(key);
        return run == null || !run.hasAnswer() ? null : run;
    }

    /** B227: the 智能 answer of an entry (kept for the call sites that only want the plan). */
    public static synchronized Solver.Result get(String key) {
        Run run = getRun(key);
        return run == null ? null : run.smart;
    }

    /** B223: drop one entry (a snapshot that was already shown is consumed; 重算 drops it too). */
    public static synchronized boolean remove(String key) {
        return key != null && CACHE.remove(key) != null;
    }

    /** Store a whole run. */
    public static synchronized void putRun(String key, Run run) {
        if (key == null || run == null || !run.hasAnswer()) {
            return;
        }
        CACHE.put(key, run);
        while (CACHE.size() > MAX_ENTRIES) {
            String oldest = CACHE.keySet().iterator().next();
            CACHE.remove(oldest);
        }
    }

    /** A single answer (no tier table). */
    public static synchronized void put(String key, Solver.Result result) {
        if (result == null || result.plan.isEmpty()) {
            return;
        }
        putRun(key, new Run(result, new Solver.Result[0], new boolean[0], new boolean[0], false));
    }

    /**
     * m00448 (user m00796): drop every entry that belongs to a DIFFERENT position.
     *
     * <p>The cache is already bounded (64 FIFO), so this is not about unbounded growth; it is about
     * not keeping answers for boards that are gone. Once the position changed, an old plan can never
     * be asked for again -- except after a save-scum or an undo, and both restore the SAME digest,
     * which is exactly what this method keeps (user m00796: "sl 不算").
     *
     * @return how many entries were dropped
     */
    public static synchronized int retain(String stateDigest) {
        String stable = stateDigest == null ? "" : sts1solver.mirror.Digest.stable(stateDigest);
        String marker = "|" + stable + "|";
        int dropped = 0;
        java.util.Iterator<java.util.Map.Entry<String, Run>> it = CACHE.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Run> e = it.next();
            if (!e.getKey().contains(marker)) {
                it.remove();
                ++dropped;
            }
        }
        if (dropped > 0) {
            Log.info("plan cache (m00448): dropped " + dropped
                    + " entries of other positions, kept=" + CACHE.size());
        }
        return dropped;
    }

    public static synchronized void clear() {
        CACHE.clear();
    }

    public static synchronized int size() {
        return CACHE.size();
    }

    public static synchronized int hits() {
        return hits;
    }

    public static synchronized int misses() {
        return misses;
    }

    public static synchronized void resetStats() {
        hits = 0;
        misses = 0;
    }
}
