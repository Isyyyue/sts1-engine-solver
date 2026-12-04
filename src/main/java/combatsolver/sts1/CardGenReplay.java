package combatsolver.sts1;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * C4（P8）& C5（P9）：随机生成牌（cardRandomRng）与随机选目标（miscRng）的确定性重放器。
 *
 * 严格对齐 desktop-1.0.jar AbstractDungeon.returnTrulyRandomCardInCombat（B4）：
 * 1) 按 srcCommonCardPool → srcUncommonCardPool → srcRareCardPool 插入顺序过滤
 *    (type == wantedType 且 !hasTag(HEALING))；
 * 2) 从拼接后的列表中调用 cursor.random(list.size() - 1) 仅抽 1 次，不从池中移除；
 * 3) 绝不消费游戏真实 cardRandomRng / miscRng，只在克隆 Cursor 上重放。
 */
final class CardGenReplay {

    static final class PoolCard {
        final String id;
        final String type;     // "ATTACK" | "SKILL" | "POWER" | "STATUS" | "CURSE"
        final boolean healing;

        PoolCard(String id, String type, boolean healing) {
            this.id = id;
            this.type = type != null ? type : "SKILL";
            this.healing = healing;
        }
    }

    /** 带有 CardTags.HEALING 标签的牌（returnTrulyRandomCardInCombat 会排除它们）。 */
    private static final Set<String> HEALING_CARDS = new HashSet<String>(Arrays.asList(
            "Feed", "Reaper", "Alchemize", "Self Repair", "LessonLearned",
            "Bandage Up", "HandOfGreed", "Wish"
    ));

    private CardGenReplay() {
    }

    static boolean isHealingCard(String cardId) {
        return cardId != null && HEALING_CARDS.contains(cardId);
    }

    /** 从三个池的 PoolCard[] 精确过滤并抽 1 张（wantedType==null 表示不限类型，对应 Dead Branch）。 */
    static String generate(AiRngState.Cursor cursor, String wantedType,
                           PoolCard[] common, PoolCard[] uncommon, PoolCard[] rare) {
        if (cursor == null) {
            return null;
        }
        List<String> list = new ArrayList<String>();
        collectMatching(list, common, wantedType);
        collectMatching(list, uncommon, wantedType);
        collectMatching(list, rare, wantedType);
        if (list.isEmpty()) {
            return null;
        }
        return list.get(cursor.random(list.size() - 1));
    }

    /** 便捷重载：直接传三个池的 cardID 数组（自动查 CardEffects 类型与 HEALING 标签，供离线探针与简化构造用）。 */
    static String generate(AiRngState.Cursor cursor, String wantedType,
                           String[] commonIds, String[] uncommonIds, String[] rareIds) {
        if (cursor == null) {
            return null;
        }
        List<String> list = new ArrayList<String>();
        collectMatchingIds(list, commonIds, wantedType);
        collectMatchingIds(list, uncommonIds, wantedType);
        collectMatchingIds(list, rareIds, wantedType);
        if (list.isEmpty()) {
            return null;
        }
        return list.get(cursor.random(list.size() - 1));
    }

    /** 无色池生成（对应 ColorlessPotion / returnTrulyRandomColorlessCardInCombat）。 */
    static String generateColorless(AiRngState.Cursor cursor, PoolCard[] colorlessPool) {
        if (cursor == null || colorlessPool == null || colorlessPool.length == 0) {
            return null;
        }
        List<String> list = new ArrayList<String>();
        collectMatching(list, colorlessPool, null);
        if (list.isEmpty()) {
            return null;
        }
        return list.get(cursor.random(list.size() - 1));
    }

    /** DiscoveryAction 3 选 1 确定性重放（Attack/Skill/Power/Colorless Potion）：连续抽 3 张不重复候选。 */
    static List<String> generateDiscoveryChoices(AiRngState.Cursor cursor, String wantedType,
                                                 PoolCard[] common, PoolCard[] uncommon, PoolCard[] rare,
                                                 PoolCard[] colorlessPool, boolean colorless) {
        List<String> choices = new ArrayList<String>(3);
        if (cursor == null) {
            return choices;
        }
        int guard = 0;
        while (choices.size() < 3 && guard++ < 24) {
            String pick = colorless
                    ? generateColorless(cursor, colorlessPool)
                    : generate(cursor, wantedType, common, uncommon, rare);
            if (pick == null) {
                break;
            }
            if (!choices.contains(pick)) {
                choices.add(pick);
            }
        }
        return choices;
    }

    /** C5（P9）：按存活敌人列表确定性选择随机目标（仅 1 存活时不消耗 RNG，与 MonsterGroup.getRandomMonster 一致）。 */
    static int pickRandomAliveEnemy(AiRngState.Cursor cursor, int[] hp) {
        if (hp == null || hp.length == 0) {
            return -1;
        }
        int[] aliveIdx = new int[hp.length];
        int aliveCount = 0;
        for (int i = 0; i < hp.length; i++) {
            if (hp[i] > 0) {
                aliveIdx[aliveCount++] = i;
            }
        }
        if (aliveCount == 0) {
            return -1;
        }
        if (aliveCount == 1 || cursor == null) {
            return aliveIdx[0];
        }
        return aliveIdx[cursor.random(aliveCount - 1)];
    }

    static PoolCard[] toPoolCards(String[] ids, String[] types, boolean[] healing) {
        if (ids == null || ids.length == 0) {
            return new PoolCard[0];
        }
        PoolCard[] out = new PoolCard[ids.length];
        for (int i = 0; i < ids.length; i++) {
            String id = ids[i];
            String t = (types != null && i < types.length && types[i] != null)
                    ? types[i] : inferCardType(id);
            boolean h = (healing != null && i < healing.length) ? healing[i] : isHealingCard(id);
            out[i] = new PoolCard(id, t, h);
        }
        return out;
    }

    static String inferCardType(String cardId) {
        CardEffects.Effect eff = CardEffects.of(cardId);
        if (eff != null) {
            if (eff.dealsAttackDamage() || eff.flag("attack") != 0) return "ATTACK";
            if (!eff.skill && (!eff.powers.isEmpty() || eff.barricade)) return "POWER";
            return "SKILL";
        }
        return "SKILL";
    }

    private static void collectMatching(List<String> out, PoolCard[] pool, String wantedType) {
        if (pool == null) {
            return;
        }
        for (PoolCard c : pool) {
            if (c == null || c.id == null || c.healing) {
                continue;
            }
            if (wantedType == null || wantedType.equals(c.type)) {
                out.add(c.id);
            }
        }
    }

    private static void collectMatchingIds(List<String> out, String[] ids, String wantedType) {
        if (ids == null) {
            return;
        }
        for (String id : ids) {
            if (id == null || isHealingCard(id)) {
                continue;
            }
            if (wantedType == null || wantedType.equals(inferCardType(id))) {
                out.add(id);
            }
        }
    }
}
