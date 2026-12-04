package combatsolver.sts1;

import java.util.List;

/**
 * 手牌选择界面的"选谁"决策（纯函数，便于离线断言）。
 *
 * - 消耗/弃牌类（True Grit+ / Burning Pact / Survivor）：优先选最弱（状态/诅咒 → 未建模 → 低价值）。
 * - 升级/复制类（Armaments / Dual Wield）：优先选最强（高伤害/高格挡/能力牌）。
 */
final class CardPicker {

    private CardPicker() {
    }

    /** 根据界面的 forUpgrade 标志与提示文案判断是"选最强"还是"选最弱"。 */
    static boolean shouldPickStrongest(boolean forUpgrade, String selectionReason) {
        if (forUpgrade) {
            return true;
        }
        if (selectionReason == null) {
            return false;
        }
        String lower = selectionReason.toLowerCase();
        return lower.contains("upgrade") || lower.contains("升级")
                || lower.contains("copy") || lower.contains("duplicate") || lower.contains("复制")
                || lower.contains("retain") || lower.contains("保留");
    }

    /** 返回"最该被消耗/弃置的那张牌"的下标；没有可选牌返回 -1。 */
    static int pickWeakest(List<String> cardIds, List<Integer> upgradeLevels) {
        if (cardIds == null || cardIds.isEmpty()) {
            return -1;
        }
        int bestIndex = -1;
        int bestValue = Integer.MAX_VALUE;
        for (int i = 0; i < cardIds.size(); i++) {
            int level = upgradeLevels != null && i < upgradeLevels.size()
                    && upgradeLevels.get(i) != null ? upgradeLevels.get(i) : 0;
            int value = valueOf(cardIds.get(i), level);
            if (value < bestValue) {
                bestValue = value;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    /** 返回"最值得升级/复制的那张牌"的下标；skipUpgraded=true 时优先挑未升级牌。 */
    static int pickStrongest(List<String> cardIds, List<Integer> upgradeLevels, boolean skipUpgraded) {
        if (cardIds == null || cardIds.isEmpty()) {
            return -1;
        }
        int bestIndex = -1;
        int bestValue = Integer.MIN_VALUE;
        for (int i = 0; i < cardIds.size(); i++) {
            int level = upgradeLevels != null && i < upgradeLevels.size()
                    && upgradeLevels.get(i) != null ? upgradeLevels.get(i) : 0;
            if (skipUpgraded && level > 0 && !"Searing Blow".equals(cardIds.get(i))) {
                continue;
            }
            int value = valueOf(cardIds.get(i), level);
            if (value > bestValue) {
                bestValue = value;
                bestIndex = i;
            }
        }
        if (bestIndex < 0 && skipUpgraded) {
            return pickStrongest(cardIds, upgradeLevels, false);
        }
        return bestIndex;
    }

    /** 单张牌的粗略价值（越小越该被消耗，越大越值得升级/复制）。 */
    static int valueOf(String cardId, int upgradeLevel) {
        CardEffects.Effect effect = CardEffects.of(cardId, upgradeLevel);
        if (effect == null) {
            return 0;
        }
        return effect.damage * Math.max(1, effect.hits)
                + effect.block
                + effect.draw * 4
                + effect.vulnerable * 3
                + effect.weak * 2
                + effect.strengthGain * 5
                + effect.metallicizeGain * 5
                + effect.flameBarrier * 2
                + (effect.barricade ? 40 : 0)
                + (!effect.powers.isEmpty() ? 40 : 0);
    }
}