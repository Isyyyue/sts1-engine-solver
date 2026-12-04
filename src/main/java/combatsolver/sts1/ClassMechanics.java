package combatsolver.sts1;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 三职业（静默猎手 / 故障机器人 / 观者）核心机制与搜索剪枝辅助类。
 *
 * 将充能球队列（OrbBelt）、姿态常量（Stance）和回合内动作交换律判定独立封装，
 * 既保持 RouteSolver 热路径简洁高效，又确保所有状态都能精确拷贝并写入 signatureOf。
 */
final class ClassMechanics {

    // ---- 观者姿态 ----
    static final int STANCE_NEUTRAL = 0;
    static final int STANCE_CALM = 1;
    static final int STANCE_WRATH = 2;
    static final int STANCE_DIVINITY = 3;

    // ---- 故障机器人充能球类型 ----
    static final int ORB_LIGHTNING = 1;
    static final int ORB_FROST = 2;
    static final int ORB_DARK = 3;
    static final int ORB_PLASMA = 4;

    static int parseStance(String id) {
        if ("Calm".equals(id)) {
            return STANCE_CALM;
        }
        if ("Wrath".equals(id)) {
            return STANCE_WRATH;
        }
        if ("Divinity".equals(id)) {
            return STANCE_DIVINITY;
        }
        return STANCE_NEUTRAL;
    }

    static int parseOrbType(String id) {
        if ("Lightning".equals(id)) {
            return ORB_LIGHTNING;
        }
        if ("Frost".equals(id)) {
            return ORB_FROST;
        }
        if ("Dark".equals(id)) {
            return ORB_DARK;
        }
        if ("Plasma".equals(id)) {
            return ORB_PLASMA;
        }
        return 0;
    }

    /**
     * 轻量充能球队列（最多 10 个槽位，按从左到右的激发顺序排列）。
     * 采用紧凑数组而非 ArrayList<Orb>，极大减少 DFS 拷贝开销。
     */
    static final class OrbBelt {
        int maxOrbs;
        int count;
        final int[] types = new int[10];
        /** 暗黑球当前激发伤害（基础 6，每回合被动叠加 6 + Focus）。 */
        final int[] darkValues = new int[10];

        OrbBelt(int maxOrbs) {
            this.maxOrbs = Math.max(0, Math.min(10, maxOrbs));
            this.count = 0;
        }

        OrbBelt copy() {
            OrbBelt clone = new OrbBelt(this.maxOrbs);
            clone.count = this.count;
            System.arraycopy(this.types, 0, clone.types, 0, this.count);
            System.arraycopy(this.darkValues, 0, clone.darkValues, 0, this.count);
            return clone;
        }

        static OrbBelt fromSnapshot(int maxOrbs, List<Snapshot.Orb> snapOrbs) {
            int cap = Math.max(0, Math.min(10, maxOrbs));
            if (snapOrbs != null && snapOrbs.size() > cap) {
                cap = Math.min(10, snapOrbs.size());
            }
            OrbBelt belt = new OrbBelt(cap);
            if (snapOrbs != null) {
                for (Snapshot.Orb orb : snapOrbs) {
                    if (orb == null || belt.count >= 10) {
                        continue;
                    }
                    int t = parseOrbType(orb.id);
                    if (t == 0) {
                        continue;
                    }
                    belt.types[belt.count] = t;
                    belt.darkValues[belt.count] = t == ORB_DARK
                            ? Math.max(6, orb.evokeAmount)
                            : 0;
                    belt.count++;
                }
            }
            return belt;
        }

        void addSlots(int delta) {
            maxOrbs = Math.max(0, Math.min(10, maxOrbs + delta));
            if (count > maxOrbs) {
                count = maxOrbs;
            }
        }

        int countType(int orbType) {
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (types[i] == orbType) {
                    n++;
                }
            }
            return n;
        }

        int uniqueTypes() {
            int mask = 0;
            for (int i = 0; i < count; i++) {
                mask |= (1 << types[i]);
            }
            return Integer.bitCount(mask);
        }

        /** 移除首球并返回其类型与暗黑值（通过 out[0]=type, out[1]=darkVal）。 */
        boolean popFirst(int[] out) {
            if (count <= 0) {
                return false;
            }
            out[0] = types[0];
            out[1] = darkValues[0];
            for (int i = 1; i < count; i++) {
                types[i - 1] = types[i];
                darkValues[i - 1] = darkValues[i];
            }
            count--;
            types[count] = 0;
            darkValues[count] = 0;
            return true;
        }

        /** 追加一颗新球（调用前须确保 count < maxOrbs）。 */
        void push(int orbType, int darkInit) {
            if (maxOrbs <= 0 || count >= maxOrbs || count >= 10) {
                return;
            }
            types[count] = orbType;
            darkValues[count] = orbType == ORB_DARK ? Math.max(6, darkInit) : 0;
            count++;
        }

        void appendSignature(StringBuilder sb) {
            sb.append(maxOrbs).append(':');
            for (int i = 0; i < count; i++) {
                sb.append(types[i]);
                if (types[i] == ORB_DARK) {
                    sb.append('(').append(darkValues[i]).append(')');
                }
                sb.append(',');
            }
        }
    }

    /**
     * 判定两张牌在当前玩家能力/遗物下是否严格可交换（顺序互换绝不改变伤害/格挡/状态）。
     * 用于 dfsTurn 对称剪枝：消灭 [打击, 防御, 防御] 的 3! 重复排列，释放 3~5x 搜索预算。
     */
    static boolean hasOrderSensitiveEnemy(int[] enemyHp, Map<String, Integer>[] enemyPowers) {
        if (enemyHp == null || enemyPowers == null) {
            return false;
        }
        for (int i = 0; i < enemyHp.length; i++) {
            if (enemyHp[i] <= 0) {
                continue;
            }
            Map<String, Integer> ep = enemyPowers[i];
            if (powerOf(ep, PowerIds.THORNS) > 0
                    || powerOf(ep, PowerIds.SHARP_HIDE) > 0
                    || powerOf(ep, PowerIds.ENRAGE) > 0
                    || powerOf(ep, PowerIds.BEAT_OF_DEATH) > 0
                    || powerOf(ep, PowerIds.SLOW) > 0
                    || powerOf(ep, PowerIds.CURL_UP) > 0
                    || powerOf(ep, PowerIds.MALLEABLE) > 0
                    || powerOf(ep, PowerIds.ANGRY) > 0
                    || powerOf(ep, PowerIds.FLIGHT) > 0
                    || powerOf(ep, PowerIds.CHOKE) > 0
                    || powerOf(ep, PowerIds.BLOCK_RETURN) > 0
                    || powerOf(ep, PowerIds.SHIFTING) > 0) {
                return true;
            }
        }
        return false;
    }

    static boolean isStrictlyCommutativePair(CardEffects.Effect a, CardEffects.Effect b,
                                             RelicEffects.ActiveRelics relics,
                                             Map<String, Integer> playerPowers,
                                             int stance, boolean enemyOrderSensitive) {
        if (a == null || b == null || enemyOrderSensitive) {
            return false;
        }
        // 只要玩家有顺序敏感的遗物/能力，保守不剪枝
        if (relics.penNib || relics.kunai || relics.shuriken || relics.ornamentalFan
                || relics.letterOpener || relics.necronomicon || relics.inkBottle
                || relics.orangePellets || relics.nunchaku || relics.duality
                || relics.handDrill || relics.gremlinHorn || relics.velvetChoker) {
            return false;
        }
        if (powerOf(playerPowers, PowerIds.VIGOR) > 0
                || powerOf(playerPowers, PowerIds.PEN_NIB) > 0
                || powerOf(playerPowers, PowerIds.RAGE) > 0
                || powerOf(playerPowers, PowerIds.ECHO_FORM) > 0
                || powerOf(playerPowers, PowerIds.BURST) > 0
                || powerOf(playerPowers, PowerIds.AMPLIFY) > 0
                || powerOf(playerPowers, PowerIds.FREE_ATTACK) > 0
                || powerOf(playerPowers, PowerIds.WAVE_OF_THE_HAND) > 0
                || powerOf(playerPowers, PowerIds.DUPLICATION) > 0
                || powerOf(playerPowers, PowerIds.DOUBLE_DAMAGE) > 0
                || powerOf(playerPowers, PowerIds.AFTER_IMAGE) > 0
                || powerOf(playerPowers, PowerIds.THOUSAND_CUTS) > 0) {
            return false;
        }
        return isPureCommutativeCard(a) && isPureCommutativeCard(b);
    }

    /** 一张牌是否属于“纯固定伤害或纯固定格挡、无顺序依赖副作用”的基础牌。 */
    private static boolean isPureCommutativeCard(CardEffects.Effect e) {
        if (e.xCost || e.draw > 0 || e.energyGain != 0 || e.selfDamage > 0
                || e.vulnerable > 0 || e.weak > 0 || e.poison > 0
                || e.enemyStrengthDelta != 0 || e.strengthGain != 0
                || e.metallicizeGain > 0 || e.barricade || e.flameBarrier > 0
                || e.damageEqualsBlock || e.doubleBlock || e.doubleStrength
                || e.rageAmount > 0 || e.spotWeaknessAmount > 0 || e.dropkick
                || e.lifesteal || !e.powers.isEmpty()) {
            return false;
        }
        // 仅允许含 "attack" 标记（或无标记）的纯伤害/纯格挡牌
        for (Map.Entry<String, Integer> entry : e.flags.entrySet()) {
            if (entry.getValue() == null || entry.getValue() == 0) {
                continue;
            }
            String k = entry.getKey();
            if (!"attack".equals(k) && !"isShiv".equals(k)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 估算某张牌在 dfsTurn 中可能带来的额外能量上限（宽松上界，真实能量由 resolveTurn 严格校验）。
     * 用于允许探索“出平静 +2/+3 费”、“激发现等离子 +2 费”、“分裂/倍能/裂解回费”后的追加连招！
     */
    static int dfsEnergyHeadroom(CardEffects.Effect e, int energyLeft, int stance,
                                 OrbBelt orbs, int drawLeft, RelicEffects.ActiveRelics relics) {
        if (e == null) {
            return 0;
        }
        int bonus = 0;
        int targetStance = e.flag("stance");
        if (targetStance != 0) {
            // 退出平静 (+2 / 紫莲花 +3) 或进入神格 (+3)
            if (stance == STANCE_CALM && targetStance != STANCE_CALM) {
                bonus += relics.violetLotus ? 3 : 2;
            }
            if (targetStance == STANCE_DIVINITY) {
                bonus += 3;
            }
        }
        if (e.hasFlag("blasphemy") || e.hasFlag("mantra")) {
            bonus += 3; // 触发神格 +3 费
        }
        if (e.hasFlag("fearNoEvil") || e.hasFlag("innerPeace") || e.hasFlag("indignation")) {
            if (stance == STANCE_CALM) {
                bonus += relics.violetLotus ? 3 : 2;
            }
        }
        if (e.hasFlag("followUp") || e.hasFlag("heelHook") || e.dropkick) {
            bonus += 1;
        }
        if (e.hasFlag("sneakyStrike")) {
            bonus += 2;
        }
        if (e.hasFlag("sunder")) {
            bonus += 3;
        }
        if (e.hasFlag("doubleEnergy")) {
            bonus += Math.max(0, energyLeft);
        }
        if (e.hasFlag("aggregate")) {
            int div = Math.max(1, e.flag("aggregate"));
            bonus += Math.max(1, drawLeft / div);
        }
        if (e.hasFlag("fission") && orbs != null) {
            bonus += orbs.count * 3; // 每球 +1 费，升级激发等离子再 +2
        }
        if ((e.hasFlag("evoke") || e.hasFlag("evokeX") || e.hasFlag("recursion"))
                && orbs != null && orbs.count > 0 && orbs.types[0] == ORB_PLASMA) {
            bonus += 4;
        }
        if ((e.hasFlag("channelL") || e.hasFlag("channelF") || e.hasFlag("channelD") || e.hasFlag("channelP"))
                && orbs != null && orbs.count >= orbs.maxOrbs && orbs.count > 0
                && orbs.types[0] == ORB_PLASMA) {
            bonus += 2;
        }
        if (e.hasFlag("bulletTime")) {
            bonus += 12; // 剩余手牌全部 0 费
        }
        return bonus;
    }

    private static int powerOf(Map<String, Integer> map, String key) {
        if (map == null) {
            return 0;
        }
        Integer v = map.get(key);
        return v != null ? v : 0;
    }

    private ClassMechanics() {
    }
}
