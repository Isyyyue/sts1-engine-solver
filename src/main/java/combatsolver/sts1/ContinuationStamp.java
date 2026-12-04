package combatsolver.sts1;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * U1 连续性对账戳（对齐 STS2 src/Runtime/ContinuationStamp.cs）与 U4 五数恒等对账器（HpAccount）。
 *
 * 职责：
 * - 求解成功后由预测的下一回合 State 构造「承诺戳」（expected）；
 * - 下一回合真正进入 WAITING_ON_USER 时由实机 Snapshot 构造「实机戳」（actual）；
 * - diff(expected, actual) 逐项比对：
 *   手牌 multiset、能量、玩家 HP、敌方数量/种类/HP/意图、4 条 RNG 状态、抽牌堆顶序列；
 * - 全部一致 → 复用锁存计划的下一步，零重算、面板数字绝不乱跳；
 * - 任一字段不一致 → 重算，并明确报告具体差异字段（如「敌方数量 1→2」「敌方HP[0] 40→34」）。
 */
final class ContinuationStamp {

    private static final int DRAW_TOP_LIMIT = 5;

    final int combatTurn;
    final int playerHp;
    final int energy;
    final int playerBlock;
    final Map<String, Integer> handMultiset;
    final int aliveEnemyCount;
    final List<String> enemyIds;
    final int[] enemyHp;
    final int[] enemyIntentBase;
    final int[] enemyIntentHits;
    final AiRngState aiRng;
    final AiRngState shuffleRng;
    final AiRngState cardRng;
    final AiRngState miscRng;
    final List<String> drawTop;

    private ContinuationStamp(int combatTurn, int playerHp, int energy, int playerBlock,
                              Map<String, Integer> handMultiset,
                              int aliveEnemyCount, List<String> enemyIds,
                              int[] enemyHp, int[] enemyIntentBase, int[] enemyIntentHits,
                              AiRngState aiRng, AiRngState shuffleRng,
                              AiRngState cardRng, AiRngState miscRng,
                              List<String> drawTop) {
        this.combatTurn = combatTurn;
        this.playerHp = playerHp;
        this.energy = energy;
        this.playerBlock = playerBlock;
        this.handMultiset = Collections.unmodifiableMap(handMultiset);
        this.aliveEnemyCount = aliveEnemyCount;
        this.enemyIds = Collections.unmodifiableList(enemyIds);
        this.enemyHp = enemyHp;
        this.enemyIntentBase = enemyIntentBase;
        this.enemyIntentHits = enemyIntentHits;
        this.aiRng = aiRng != null ? aiRng : AiRngState.NONE;
        this.shuffleRng = shuffleRng != null ? shuffleRng : AiRngState.NONE;
        this.cardRng = cardRng != null ? cardRng : AiRngState.NONE;
        this.miscRng = miscRng != null ? miscRng : AiRngState.NONE;
        this.drawTop = Collections.unmodifiableList(drawTop);
    }

    /** 从实机快照构造当前回合初的实机对账戳。 */
    static ContinuationStamp fromSnapshot(Snapshot snap) {
        if (snap == null) {
            return null;
        }
        TreeMap<String, Integer> hand = new TreeMap<String, Integer>();
        for (Snapshot.HandCard c : snap.hand) {
            if (c == null || c.id == null) {
                continue;
            }
            String key = handKey(c.id, c.upgradeLevel, c.effectiveCost());
            Integer prev = hand.get(key);
            hand.put(key, prev == null ? 1 : prev + 1);
        }

        List<String> eIds = new ArrayList<String>();
        List<Integer> eHps = new ArrayList<Integer>();
        List<Integer> eBases = new ArrayList<Integer>();
        List<Integer> eHits = new ArrayList<Integer>();
        for (Snapshot.Enemy e : snap.enemies) {
            if (e == null || !e.alive || e.hp <= 0) {
                continue;
            }
            eIds.add(e.id != null ? e.id : "");
            eHps.add(e.hp);
            int baseDmg = e.intentBaseDamage > 0 ? e.intentBaseDamage : Math.max(0, e.intentDamage);
            int hits = baseDmg > 0 ? Math.max(1, e.intentHits > 0 ? e.intentHits : 1) : 0;
            eBases.add(baseDmg);
            eHits.add(hits);
        }
        int n = eIds.size();
        int[] hpArr = new int[n];
        int[] baseArr = new int[n];
        int[] hitsArr = new int[n];
        for (int i = 0; i < n; i++) {
            hpArr[i] = eHps.get(i);
            baseArr[i] = eBases.get(i);
            hitsArr[i] = eHits.get(i);
        }

        List<String> top = new ArrayList<String>();
        if (snap.drawPileOrder != null) {
            int lim = Math.min(DRAW_TOP_LIMIT, snap.drawPileOrder.length);
            for (int i = 0; i < lim; i++) {
                top.add(snap.drawPileOrder[i] != null ? snap.drawPileOrder[i] : "");
            }
        }

        AiRngState ai = snap.hasAiRng ? new AiRngState(snap.aiRngS0, snap.aiRngS1, true) : AiRngState.NONE;
        AiRngState shuf = snap.hasShuffleRng ? new AiRngState(snap.shuffleRngS0, snap.shuffleRngS1, true) : AiRngState.NONE;
        AiRngState card = snap.hasCardRng ? new AiRngState(snap.cardRngS0, snap.cardRngS1, true) : AiRngState.NONE;
        AiRngState misc = snap.hasMiscRng ? new AiRngState(snap.miscRngS0, snap.miscRngS1, true) : AiRngState.NONE;

        return new ContinuationStamp(
                snap.combatTurn, snap.playerHp, snap.energy, snap.playerBlock,
                hand, n, eIds, hpArr, baseArr, hitsArr, ai, shuf, card, misc, top);
    }

    /** 从求解器预测的下回合 State 构造「承诺对账戳」。 */
    static ContinuationStamp fromPredictedState(RouteSolver.State state) {
        if (state == null) {
            return null;
        }
        TreeMap<String, Integer> hand = new TreeMap<String, Integer>();
        if (state.hand != null) {
            for (RouteSolver.HandEntry e : state.hand) {
                if (e == null || e.id == null) {
                    continue;
                }
                String key = handKey(e.id, e.upgradeLevel, e.cost);
                Integer prev = hand.get(key);
                hand.put(key, prev == null ? 1 : prev + 1);
            }
        }

        List<String> eIds = new ArrayList<String>();
        List<Integer> eHps = new ArrayList<Integer>();
        List<Integer> eBases = new ArrayList<Integer>();
        List<Integer> eHits = new ArrayList<Integer>();
        if (state.enemyHp != null) {
            for (int i = 0; i < state.enemyHp.length; i++) {
                if (state.enemyHp[i] <= 0) {
                    continue;
                }
                String id = (state.enemyIds != null && i < state.enemyIds.length && state.enemyIds[i] != null)
                        ? state.enemyIds[i] : "";
                eIds.add(id);
                eHps.add(state.enemyHp[i]);
                int b = (state.enemyIntentBase != null && i < state.enemyIntentBase.length)
                        ? Math.max(0, state.enemyIntentBase[i]) : 0;
                int h = b > 0 && state.enemyIntentHits != null && i < state.enemyIntentHits.length
                        ? Math.max(1, state.enemyIntentHits[i]) : 0;
                eBases.add(b);
                eHits.add(h);
            }
        }
        int n = eIds.size();
        int[] hpArr = new int[n];
        int[] baseArr = new int[n];
        int[] hitsArr = new int[n];
        for (int i = 0; i < n; i++) {
            hpArr[i] = eHps.get(i);
            baseArr[i] = eBases.get(i);
            hitsArr[i] = eHits.get(i);
        }

        List<String> top = new ArrayList<String>();
        if (state.draw != null) {
            int start = Math.max(0, state.drawIndex);
            int end = Math.min(state.draw.size(), start + DRAW_TOP_LIMIT);
            for (int i = start; i < end; i++) {
                RouteSolver.HandEntry d = state.draw.get(i);
                top.add(d != null && d.id != null ? d.id : "");
            }
        }

        return new ContinuationStamp(
                state.combatTurn, state.hp, state.energy, state.block,
                hand, n, eIds, hpArr, baseArr, hitsArr,
                state.aiRng, state.shuffleRng, state.cardRng, state.miscRng, top);
    }

    /** 逐项对比「承诺戳 vs 实机戳」，返回所有差异描述（空列表表示完全一致，可直接复用计划）。 */
    static List<String> diff(ContinuationStamp expected, ContinuationStamp actual) {
        List<String> diffs = new ArrayList<String>();
        if (expected == null || actual == null) {
            diffs.add("缺少对账戳");
            return diffs;
        }
        if (expected.playerHp != actual.playerHp) {
            diffs.add("玩家HP " + expected.playerHp + "→" + actual.playerHp);
        }
        if (expected.energy != actual.energy) {
            diffs.add("能量 " + expected.energy + "→" + actual.energy);
        }
        if (expected.aliveEnemyCount != actual.aliveEnemyCount) {
            diffs.add("敌方数量 " + expected.aliveEnemyCount + "→" + actual.aliveEnemyCount);
        } else {
            for (int i = 0; i < expected.aliveEnemyCount; i++) {
                String eId = expected.enemyIds.get(i);
                String aId = actual.enemyIds.get(i);
                if (!eId.equals(aId)) {
                    diffs.add("敌方种类[" + i + "] " + eId + "→" + aId);
                }
                if (expected.enemyHp[i] != actual.enemyHp[i]) {
                    diffs.add("敌方HP[" + i + "] " + expected.enemyHp[i] + "→" + actual.enemyHp[i]);
                }
                if (expected.enemyIntentBase[i] != actual.enemyIntentBase[i]
                        || expected.enemyIntentHits[i] != actual.enemyIntentHits[i]) {
                    diffs.add("敌方意图[" + i + "] "
                            + formatIntent(expected.enemyIntentBase[i], expected.enemyIntentHits[i])
                            + "→"
                            + formatIntent(actual.enemyIntentBase[i], actual.enemyIntentHits[i]));
                }
            }
        }
        if (!expected.handMultiset.equals(actual.handMultiset)) {
            diffs.add("手牌差异(" + summarizeHandDiff(expected.handMultiset, actual.handMultiset) + ")");
        }
        if (rngMismatch(expected.aiRng, actual.aiRng)) {
            diffs.add("aiRng偏移");
        }
        if (rngMismatch(expected.shuffleRng, actual.shuffleRng)) {
            diffs.add("shuffleRng偏移");
        }
        if (rngMismatch(expected.cardRng, actual.cardRng)) {
            diffs.add("cardRng偏移");
        }
        if (rngMismatch(expected.miscRng, actual.miscRng)) {
            diffs.add("miscRng偏移");
        }
        if (!expected.drawTop.isEmpty() && !actual.drawTop.isEmpty()
                && !expected.drawTop.equals(actual.drawTop)) {
            diffs.add("抽牌堆顶变化");
        }
        return diffs;
    }

    static String joinDiffs(List<String> diffs) {
        if (diffs == null || diffs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int lim = Math.min(3, diffs.size());
        for (int i = 0; i < lim; i++) {
            if (i > 0) sb.append("，");
            sb.append(diffs.get(i));
        }
        if (diffs.size() > lim) {
            sb.append(" 等").append(diffs.size()).append("项");
        }
        return sb.toString();
    }

    private static boolean rngMismatch(AiRngState exp, AiRngState act) {
        return exp != null && act != null && exp.valid && act.valid
                && (exp.s0 != act.s0 || exp.s1 != act.s1);
    }

    private static String handKey(String id, int upg, int cost) {
        return id + (upg > 0 ? ("+" + upg) : "") + "@" + cost;
    }

    private static String formatIntent(int base, int hits) {
        if (base <= 0 || hits <= 0) {
            return "0";
        }
        return hits > 1 ? (base + "x" + hits) : String.valueOf(base);
    }

    private static String summarizeHandDiff(Map<String, Integer> exp, Map<String, Integer> act) {
        int expCount = 0;
        for (Integer v : exp.values()) expCount += v;
        int actCount = 0;
        for (Integer v : act.values()) actCount += v;
        if (expCount != actCount) {
            return expCount + "→" + actCount + "张";
        }
        for (Map.Entry<String, Integer> e : act.entrySet()) {
            Integer ev = exp.get(e.getKey());
            if (ev == null || ev.intValue() != e.getValue().intValue()) {
                return "含" + e.getKey();
            }
        }
        return "组成不同";
    }

    /** U4：五数恒等对账（startHp - lost + healed - routeDamage + routeCombatHeal + postCombatHeal == remaining）。 */
    static final class HpAccount {
        final int start;
        final int now;
        final int lost;
        final int healed;
        final int routeDamage;
        final int routeCombatHeal;
        final int projected;
        final int remaining;
        final int heal; // postCombatHeal
        final int expectedRemaining;
        final boolean identity;

        HpAccount(int start, int now, int lost, int healed,
                  int routeDamage, int routeCombatHeal, int remaining, int postCombatHeal) {
            this.start = start;
            this.now = now;
            this.lost = lost;
            this.healed = healed;
            this.routeDamage = routeDamage;
            this.routeCombatHeal = routeCombatHeal;
            this.projected = Math.max(0, lost + Math.max(0, routeDamage));
            this.remaining = remaining;
            this.heal = postCombatHeal;
            this.expectedRemaining = start - lost + healed - routeDamage + routeCombatHeal + postCombatHeal;
            boolean nowOk = (start - lost + healed) == now;
            this.identity = nowOk && (this.expectedRemaining == remaining);
        }

        static HpAccount compute(int startHp, int nowHp, int lostSoFar, int healedSoFar, RouteSolver.Route best) {
            int rDmg = best != null ? best.totalDamageTaken : 0;
            int rHeal = best != null ? best.combatHeal : 0;
            int rem = best != null ? best.finalHp : nowHp;
            int post = best != null ? best.postCombatHeal : 0;
            return new HpAccount(startHp, nowHp, lostSoFar, healedSoFar, rDmg, rHeal, rem, post);
        }

        String toLogLine(int turn) {
            StringBuilder sb = new StringBuilder();
            sb.append("HP_ACCOUNT turn=").append(turn)
              .append(" start=").append(start)
              .append(" now=").append(now)
              .append(" lost=").append(lost)
              .append(" healed=").append(healed)
              .append(" routeDamage=").append(routeDamage)
              .append(" routeCombatHeal=").append(routeCombatHeal)
              .append(" projected=").append(projected)
              .append(" remaining=").append(remaining)
              .append(" heal=").append(heal)
              .append(" identity=").append(identity);
            if (!identity) {
                sb.append(" expectedRemaining=").append(expectedRemaining)
                  .append(" diff=").append(remaining - expectedRemaining);
            }
            return sb.toString();
        }
    }
}
