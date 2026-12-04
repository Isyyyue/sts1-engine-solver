package combatsolver.sts1;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;

import java.util.ArrayList;
import java.util.List;

/**
 * 抽牌堆顺序。
 *
 * STS1 的 drawPile.group 是有序的：下一张抽到的牌就是 group 的末尾往前数。
 * 这让我们可以真的预测后续回合，而不是靠期望值瞎猜。
 *
 * 同时记录每张牌的升级等级：升级后的 Strike 是 9 点而不是 6 点，
 * 搜索必须看得到这个差别，否则"这回合能不能斩"会判错。
 */
final class DeckOrder {

    /** 按"N 张后会抽到"的顺序排列：索引 0 = 下一次抽到的第一张。 */
    final List<String> inDrawOrder = new ArrayList<String>();

    /** 与 inDrawOrder 逐项对齐的升级等级。 */
    final List<Integer> inDrawUpgrade = new ArrayList<Integer>();

    /** 弃牌堆（会洗回来，但顺序在洗牌前不可知——先只记录牌名用于计数）。 */
    final List<String> discard = new ArrayList<String>();

    /** 与 discard 逐项对齐的升级等级。 */
    final List<Integer> discardUpgrade = new ArrayList<Integer>();

    static DeckOrder capture() {
        try {
            if (AbstractDungeon.player == null) {
                return null;
            }

            DeckOrder order = new DeckOrder();

            // drawPile.group 的末尾是牌堆顶。
            List<AbstractCard> group = new ArrayList<AbstractCard>(
                    AbstractDungeon.player.drawPile.group);
            for (int i = group.size() - 1; i >= 0; i--) {
                AbstractCard card = group.get(i);
                order.inDrawOrder.add(card.cardID);
                order.inDrawUpgrade.add(card.timesUpgraded);
            }

            for (AbstractCard card : AbstractDungeon.player.discardPile.group) {
                order.discard.add(card.cardID);
                order.discardUpgrade.add(card.timesUpgraded);
            }

            return order;
        } catch (Throwable failure) {
            return null;
        }
    }

    /** 从第 index 张开始的连续 count 张；不够就返回剩下的全部。 */
    List<String> peek(int index, int count) {
        List<String> result = new ArrayList<String>();
        for (int i = index; i < inDrawOrder.size() && result.size() < count; i++) {
            result.add(inDrawOrder.get(i));
        }
        return result;
    }

    /** 第 index 张的升级等级；越界返回 0。 */
    int upgradeAt(int index) {
        return index >= 0 && index < inDrawUpgrade.size() ? inDrawUpgrade.get(index) : 0;
    }
}
