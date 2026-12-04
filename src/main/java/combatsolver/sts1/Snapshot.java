package combatsolver.sts1;

import com.megacrit.cardcrawl.actions.GameActionManager;
import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.monsters.AbstractMonster;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 战斗状态快照：纯数据，不含任何游戏对象引用。
 * 搜索结果只依赖这份快照，模拟过程不碰真实战斗。
 */
final class Snapshot {

    int playerHp;
    int playerMaxHp;
    int playerBlock;
    /** 当前回合剩余可用能量（优先读 EnergyPanel.totalCount）。 */
    int energy;
    /** 每回合基础回复能量（读 player.energy.energy，默认 3）。 */
    int energyPerTurn = 3;
    /** 实机当前战斗回合数（用于船夹板/船长舵轮等回合触发遗物）。 */
    int combatTurn = 1;
    /** 当前进阶等级（A0..A20），用于准确预测精英/Boss 后续回合数值。 */
    int ascensionLevel = 0;
    /** 玩家职业（IRONCLAD / THE_SILENT / DEFECT / WATCHER）。 */
    String playerClass = "IRONCLAD";
    /** 故障机器人充能球上限与当前球列表（按从左到右激发顺序）。 */
    int maxOrbs = 0;
    final List<Orb> orbs = new ArrayList<Orb>();
    /** 观者当前姿态（Neutral / Calm / Wrath / Divinity）。 */
    String stance = "Neutral";
    /** P1：全局 aiRng 内部状态（RandomXS128 s0/s1），绝不消耗原 RNG。 */
    long aiRngS0;
    /** W5：aiRng 的消费计数（Random.counter），用于与模型消费次数对账。 */
    int aiRngCounter;
    long aiRngS1;
    boolean hasAiRng;
    /** P0：洗牌流 shuffleRng 内部状态（用于弃牌堆洗回抽牌堆时的精确重放）。 */
    long shuffleRngS0;
    long shuffleRngS1;
    boolean hasShuffleRng;
    /** C4（P8）：随机生成牌流 cardRandomRng 内部状态（用于 Infernal Blade / Dead Branch / 发现药水确定性重放）。 */
    long cardRngS0;
    long cardRngS1;
    boolean hasCardRng;
    /** C5（P9）：杂项随机流 miscRng 内部状态（用于随机打目标攻击的确定性重放）。 */
    long miscRngS0;
    long miscRngS1;
    boolean hasMiscRng;
    /** C4（P8）：srcCommon/Uncommon/Rare/ColorlessCardPool 按插入顺序的牌 ID、类型与 HEALING 标签。 */
    String[] commonPoolIds = new String[0];
    String[] commonPoolTypes = new String[0];
    boolean[] commonPoolHealing = new boolean[0];
    String[] uncommonPoolIds = new String[0];
    String[] uncommonPoolTypes = new String[0];
    boolean[] uncommonPoolHealing = new boolean[0];
    String[] rarePoolIds = new String[0];
    String[] rarePoolTypes = new String[0];
    boolean[] rarePoolHealing = new boolean[0];
    String[] colorlessPoolIds = new String[0];
    String[] colorlessPoolTypes = new String[0];
    boolean[] colorlessPoolHealing = new boolean[0];
    /** P0：真实抽牌堆（索引 0 = 下一张抽到的牌）、弃牌堆、消耗堆顺序与升级等级。 */
    String[] drawPileOrder = new String[0];
    int[] drawPileUpgrades = new int[0];
    String[] discardPileOrder = new String[0];
    int[] discardPileUpgrades = new int[0];
    String[] exhaustPileOrder = new String[0];
    int[] exhaustPileUpgrades = new int[0];
    int incomingDamage;
    int usablePotions;

    // 便捷能力字段（与 playerPowers 同步，兼容离线测试直接赋值）
    int playerStrength;
    int playerDexterity;
    int playerVulnerable;
    int playerWeak;
    int playerFrail;
    int playerPoison;
    /** 玩家完整能力表（键为 PowerIds 归一化后的 STS1 POWER_ID）。 */
    final Map<String, Integer> playerPowers = new HashMap<String, Integer>();

    final List<Relic> relics = new ArrayList<Relic>();
    final List<HandCard> hand = new ArrayList<HandCard>();
    final List<Enemy> enemies = new ArrayList<Enemy>();
    /** 身上可用药水（保留槽位顺序；不可用的槽位也记录，但 usable=false）。 */
    final List<Potion> potions = new ArrayList<Potion>();

    /** 充能球快照：ID（Lightning/Frost/Dark/Plasma）与暗黑球当前激发值。 */
    static final class Orb {
        String id;
        int evokeAmount;

        Orb() {
        }

        Orb(String id, int evokeAmount) {
            this.id = id;
            this.evokeAmount = evokeAmount;
        }
    }

    /** 遗物快照：只留 ID/名字/计数器，搜索侧不引用游戏对象。 */
    static final class Relic {
        String id;
        String name;
        int counter;
    }

    /** 药水槽快照：只留 ID/名字/是否可用，搜索侧不引用任何游戏对象。 */
    static final class Potion {
        String id;
        String name;
        boolean usable;
    }

    static final class HandCard {
        String id;
        String name;
        int cost;
        /** 本回合实际费用（含蛇眼/免费等修正）；未设置时为 Integer.MIN_VALUE。 */
        int costForTurn = Integer.MIN_VALUE;
        boolean freeToPlayOnce;
        boolean exhaust;
        int upgradeLevel;
        String type;
        int baseDamage = -1;
        int baseBlock = -1;
        int baseMagicNumber;
        int damage;
        int block;
        boolean multiDamage;

        /** 返回本回合实际出牌费用（-1 表示 X 费，-2 表示不可打出）。 */
        int effectiveCost() {
            if (cost == -2) {
                return -2;
            }
            if (freeToPlayOnce) {
                return 0;
            }
            if (cost == -1) {
                return -1;
            }
            if (costForTurn != Integer.MIN_VALUE && costForTurn >= 0) {
                return costForTurn;
            }
            return cost;
        }
    }

    /** 记录观察到的敌人最高基础攻击（单段基础伤害 + 段数），用于后续回合意图估计。 */
    static final class ObservedAttack {
        final int baseDamage;
        final int hits;

        ObservedAttack(int baseDamage, int hits) {
            this.baseDamage = baseDamage;
            this.hits = Math.max(1, hits);
        }

        int total() {
            return baseDamage * hits;
        }
    }

    /** 卡牌 ID → 真实费用（抓快照时记录，搜索时查询）。 */
    private static final Map<String, Integer> OBSERVED_COST =
            new HashMap<String, Integer>();

    static int observedCost(String cardId, int fallback) {
        Integer value = OBSERVED_COST.get(cardId);
        return value != null && value >= 0 ? value : fallback;
    }

    private static final Map<String, ObservedAttack> OBSERVED_ATTACK =
            new HashMap<String, ObservedAttack>();
    private static int combatMaxSingleHit = 0;

    static int observedAttack(String enemyId) {
        ObservedAttack value = OBSERVED_ATTACK.get(enemyId);
        return value != null ? value.total() : 0;
    }

    static ObservedAttack observedAttackDetail(String enemyId) {
        return enemyId == null ? null : OBSERVED_ATTACK.get(enemyId);
    }

    static void recordObservedAttack(String enemyId, int basePerHit, int hits) {
        if (basePerHit <= 0) {
            return;
        }
        if (basePerHit > combatMaxSingleHit) {
            combatMaxSingleHit = basePerHit;
        }
        if (enemyId != null) {
            ObservedAttack candidate = new ObservedAttack(basePerHit, Math.max(1, hits));
            ObservedAttack previous = OBSERVED_ATTACK.get(enemyId);
            if (previous == null || candidate.baseDamage > previous.baseDamage
                    || (candidate.baseDamage == previous.baseDamage && candidate.total() > previous.total())) {
                OBSERVED_ATTACK.put(enemyId, candidate);
            }
        }
    }

    static int combatMaxObservedPerHit() {
        return combatMaxSingleHit;
    }

    static void clearObservedCaches() {
        OBSERVED_COST.clear();
        OBSERVED_ATTACK.clear();
        combatMaxSingleHit = 0;
    }

    static final class Enemy {
        String id;
        String name;
        int hp;
        int maxHp;
        int block;
        String intent;
        /** 兼容字段：总意图伤害（或离线测试直接填写的基础意图伤害）。 */
        int intentDamage;
        /** 单段基础攻击伤害（不含力量/虚弱/易伤）；非攻击意图为 0。 */
        int intentBaseDamage;
        /** 攻击段数；非攻击意图为 0。 */
        int intentHits;
        /** 游戏内展示的单段意图伤害（AbstractMonster.intentDmg，已含力量/虚弱/易伤）；未知为 -1。 */
        int intentDisplayedPerHit = -1;
        /** 意图是否多段（isMultiDmg）与 intentMultiAmt 原始值，只用于日志核对。 */
        boolean isMultiDmg;
        int intentMultiAmt = -1;
        /** 敌人类名，日志核对用。 */
        String className;
        /** P1：敌人出招历史末位/次末位字节与当前 nextMove 字节、回合数、血量比、首段攻击基伤。 */
        byte nextMoveByte = -1;
        byte lastMoveByte = -1;
        byte prevMoveByte = -1;
        String lastMoveId;
        int numTurns;
        float selfHpRatio = 1.0f;
        int baseAttack0 = -1;
        boolean alive;
        // 便捷字段（与 powers 同步）
        int strength;
        int vulnerable;
        int weak;
        int poison;
        int thorns;
        int metallicize;
        /** 敌人完整能力表（键为 PowerIds 归一化后的 STS1 POWER_ID）。 */
        final Map<String, Integer> powers = new HashMap<String, Integer>();

        /** 合并 powers 映射与便捷字段（确保离线测试直接写字段也能被模拟层读到）。 */
        Map<String, Integer> effectivePowers() {
            Map<String, Integer> merged = new HashMap<String, Integer>();
            for (Map.Entry<String, Integer> entry : powers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    String norm = PowerIds.normalize(entry.getKey());
                    if (entry.getValue() != 0 || PowerIds.isZeroMeaningful(norm)) {
                        merged.put(norm, entry.getValue());
                    }
                }
            }
            mergeIfAbsent(merged, PowerIds.STRENGTH, strength);
            mergeIfAbsent(merged, PowerIds.VULNERABLE, vulnerable);
            mergeIfAbsent(merged, PowerIds.WEAK, weak);
            mergeIfAbsent(merged, PowerIds.POISON, poison);
            mergeIfAbsent(merged, PowerIds.THORNS, thorns);
            mergeIfAbsent(merged, PowerIds.METALLICIZE, metallicize);
            return merged;
        }
    }

    /** 合并 playerPowers 与便捷字段。 */
    Map<String, Integer> effectivePlayerPowers() {
        Map<String, Integer> merged = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> entry : playerPowers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() != 0) {
                merged.put(PowerIds.normalize(entry.getKey()), entry.getValue());
            }
        }
        mergeIfAbsent(merged, PowerIds.STRENGTH, playerStrength);
        mergeIfAbsent(merged, PowerIds.DEXTERITY, playerDexterity);
        mergeIfAbsent(merged, PowerIds.VULNERABLE, playerVulnerable);
        mergeIfAbsent(merged, PowerIds.WEAK, playerWeak);
        mergeIfAbsent(merged, PowerIds.FRAIL, playerFrail);
        mergeIfAbsent(merged, PowerIds.POISON, playerPoison);
        return merged;
    }

    private static void mergeIfAbsent(Map<String, Integer> map, String key, int value) {
        if (value != 0 && !map.containsKey(key)) {
            map.put(key, value);
        }
    }

    /** 从实机状态抓一份快照；不可用时返回 null。 */
    static Snapshot capture() {
        try {
            if (!AbstractDungeon.isPlayerInDungeon()
                    || AbstractDungeon.player == null
                    || AbstractDungeon.currMapNode == null
                    || AbstractDungeon.getCurrRoom() == null
                    || AbstractDungeon.getCurrRoom().monsters == null) {
                return null;
            }

            Snapshot snapshot = new Snapshot();
            snapshot.playerHp = AbstractDungeon.player.currentHealth;
            snapshot.playerMaxHp = AbstractDungeon.player.maxHealth;
            snapshot.playerBlock = AbstractDungeon.player.currentBlock;
            snapshot.combatTurn = Math.max(1, GameActionManager.turn);
            snapshot.ascensionLevel = Math.max(0, AbstractDungeon.ascensionLevel);
            snapshot.playerClass = readPlayerClass(AbstractDungeon.player);
            snapshot.maxOrbs = Math.max(0, readInt(AbstractDungeon.player, "maxOrbs", 0));
            captureOrbs(AbstractDungeon.player, snapshot.orbs);
            snapshot.stance = readStanceId(AbstractDungeon.player);
            captureRngStates(snapshot);
            capturePileOrders(AbstractDungeon.player, snapshot);

            // 每回合回复能量 vs 当前回合剩余能量：
            // player.energy.energy 是每回合基础回复上限；EnergyPanel.totalCount 才是当前剩余能量。
            int perTurn = AbstractDungeon.player.energy != null
                    ? AbstractDungeon.player.energy.energy : 3;
            snapshot.energyPerTurn = Math.max(1, perTurn);
            int currentEnergy = readCurrentEnergy(snapshot.energyPerTurn);
            snapshot.energy = Math.max(0, currentEnergy);

            // 反射抓全量玩家能力，同时同步常用便捷字段
            capturePowers(AbstractDungeon.player, snapshot.playerPowers);
            snapshot.playerStrength = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.STRENGTH);
            snapshot.playerDexterity = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.DEXTERITY);
            snapshot.playerVulnerable = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.VULNERABLE);
            snapshot.playerWeak = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.WEAK);
            snapshot.playerFrail = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.FRAIL);
            snapshot.playerPoison = powerFromMapOrReflect(
                    snapshot.playerPowers, AbstractDungeon.player, PowerIds.POISON);

            // 反射抓遗物列表
            captureRelics(AbstractDungeon.player, snapshot.relics);

            // 药水
            try {
                for (com.megacrit.cardcrawl.potions.AbstractPotion potion
                        : AbstractDungeon.player.potions) {
                    if (potion == null) {
                        continue;
                    }
                    String pid = potionIdOf(potion);
                    if ("Potion Slot".equals(pid)) {
                        continue;   // 空药水槽不计入未建模药水
                    }
                    Potion info = new Potion();
                    info.id = pid;
                    info.name = potionNameOf(potion);
                    info.usable = potion.canUse();
                    snapshot.potions.add(info);
                    if (info.usable) {
                        snapshot.usablePotions++;
                    }
                }
            } catch (Throwable ignored) {
                snapshot.usablePotions = 0;
            }

            // 手牌
            for (AbstractCard card : AbstractDungeon.player.hand.group) {
                HandCard info = new HandCard();
                info.id = card.cardID;
                info.name = card.name != null ? card.name : card.cardID;
                info.cost = card.cost;
                info.costForTurn = readInt(card, "costForTurn", card.cost);
                info.freeToPlayOnce = readBool(card, "freeToPlayOnce", false);
                info.exhaust = readBool(card, "exhaust", false);
                info.upgradeLevel = card.timesUpgraded;
                info.type = String.valueOf(card.type);
                info.baseDamage = readInt(card, "baseDamage", -1);
                info.baseBlock = readInt(card, "baseBlock", 0);
                info.baseMagicNumber = readInt(card, "baseMagicNumber", 0);
                info.damage = readInt(card, "damage", -1);
                info.block = readInt(card, "block", 0);
                if (card.cost >= 0) {
                    OBSERVED_COST.put(card.cardID, card.cost);
                }
                info.multiDamage = readBool(card, "isMultiDamage", false);
                snapshot.hand.add(info);
            }

            // 存活敌人
            int incoming = 0;
            for (AbstractMonster monster : AbstractDungeon.getCurrRoom().monsters.monsters) {
                if (monster.isDying || monster.isDeadOrEscaped()) {
                    continue;
                }
                Enemy enemy = new Enemy();
                enemy.id = monster.id;
                enemy.name = monster.name != null ? monster.name : monster.id;
                enemy.hp = monster.currentHealth;
                enemy.maxHp = monster.maxHealth;
                enemy.block = monster.currentBlock;
                enemy.intent = String.valueOf(monster.intent);
                enemy.alive = true;
                enemy.className = monster.getClass().getSimpleName();
                enemy.selfHpRatio = enemy.maxHp > 0 ? ((float) enemy.hp / (float) enemy.maxHp) : 1.0f;
                captureEnemyMoveHistory(monster, enemy);
                enemy.isMultiDmg = readBool(monster, "isMultiDmg", false);
                enemy.intentMultiAmt = readInt(monster, "intentMultiAmt", -1);

                capturePowers(monster, enemy.powers);
                enemy.strength = powerFromMapOrReflect(enemy.powers, monster, PowerIds.STRENGTH);
                enemy.vulnerable = powerFromMapOrReflect(enemy.powers, monster, PowerIds.VULNERABLE);
                enemy.weak = powerFromMapOrReflect(enemy.powers, monster, PowerIds.WEAK);
                enemy.poison = powerFromMapOrReflect(enemy.powers, monster, PowerIds.POISON);
                enemy.thorns = powerFromMapOrReflect(enemy.powers, monster, PowerIds.THORNS);
                enemy.metallicize = powerFromMapOrReflect(enemy.powers, monster, PowerIds.METALLICIZE);

                if (isAttackIntent(enemy.intent)) {
                    int basePerHit = intentBaseDamageOf(monster);
                    int hits = intentHitsOf(monster);
                    int displayedPerHit = intentDisplayedDamageOf(monster);
                    enemy.intentDisplayedPerHit = displayedPerHit;
                    if (basePerHit >= 0) {
                        enemy.intentBaseDamage = basePerHit;
                        enemy.intentHits = hits;
                        enemy.intentDamage = displayedPerHit >= 0
                                ? displayedPerHit * hits
                                : Math.max(0, basePerHit + enemy.strength) * hits;
                    } else if (displayedPerHit > 0) {
                        // 兜底：若读不到 baseDmg，用展示伤害倒推并保留段数
                        enemy.intentBaseDamage = Math.max(0, displayedPerHit - enemy.strength);
                        enemy.intentHits = hits;
                        enemy.intentDamage = displayedPerHit * hits;
                    }
                }

                if (enemy.intentBaseDamage > 0 && enemy.intentHits > 0) {
                    recordObservedAttack(enemy.id, enemy.intentBaseDamage, enemy.intentHits);
                }
                snapshot.enemies.add(enemy);
                incoming += enemy.intentDamage;
            }
            snapshot.incomingDamage = incoming;
            lastCaptureFailure = null;
            return snapshot;
        } catch (Throwable failure) {
            recordCaptureFailure(failure);
            return null;
        }
    }

    /** 最近一次 capture 失败（含堆栈），供 mod 写进日志；null = 上次成功。 */
    static volatile String lastCaptureFailure;
    private static boolean captureFailureRecorded;

    private static void recordCaptureFailure(Throwable failure) {
        if (failure == null || captureFailureRecorded) {
            return;
        }
        captureFailureRecorded = true;
        StringWriter buffer = new StringWriter();
        failure.printStackTrace(new PrintWriter(buffer));
        lastCaptureFailure = buffer.toString();
    }

    /** 是否为攻击类意图（非攻击意图如 BUFF/DEFEND/DEBUFF 不应算作本回合受伤）。 */
    static boolean isAttackIntent(String intent) {
        if (intent == null) {
            return true;
        }
        return "ATTACK".equals(intent)
                || "ATTACK_BUFF".equals(intent)
                || "ATTACK_DEBUFF".equals(intent)
                || "ATTACK_DEFEND".equals(intent);
    }

    /** 读取 EnergyPanel 当前剩余能量（反射避免编译期强耦合）。 */
    private static int readCurrentEnergy(int fallback) {
        try {
            Class<?> panel = Class.forName("com.megacrit.cardcrawl.ui.panels.EnergyPanel");
            try {
                Method getter = panel.getMethod("getCurrentEnergy");
                Object result = getter.invoke(null);
                if (result instanceof Number) {
                    return ((Number) result).intValue();
                }
            } catch (Throwable ignored) {
                // fallback to static field
            }
            Field totalCount = panel.getField("totalCount");
            return totalCount.getInt(null);
        } catch (Throwable failure) {
            return fallback;
        }
    }

    /** 反射抓取生物身上的全部能力（AbstractCreature.powers → Map<POWER_ID, amount>）。 */
    static void capturePowers(Object owner, Map<String, Integer> out) {
        if (owner == null || out == null) {
            return;
        }
        Object raw = readField(owner, "powers");
        if (!(raw instanceof List)) {
            return;
        }
        for (Object power : (List<?>) raw) {
            if (power == null) {
                continue;
            }
            Object idObj = readField(power, "ID");
            if (!(idObj instanceof String) || ((String) idObj).isEmpty()) {
                continue;
            }
            String id = PowerIds.normalize((String) idObj);
            int amount = readInt(power, "amount", 0);
            // 存在型能力（Barricade/Corruption/Electro/EndTurnDeath/No Draw）在 STS1 里 amount 常为 -1；统一记为 1。
            if ((amount == 0 || amount == -1) && PowerIds.isPresenceOnly(id)) {
                amount = 1;
            }
            if (amount != 0 || PowerIds.isZeroMeaningful(id)) {
                out.put(id, amount);
            }
        }
    }

    private static int powerFromMapOrReflect(Map<String, Integer> map, Object owner, String powerId) {
        Integer fromMap = map.get(powerId);
        if (fromMap != null) {
            return fromMap;
        }
        int reflected = powerAmount(owner, powerId);
        if (reflected != 0) {
            map.put(powerId, reflected);
        }
        return reflected;
    }

    /** P1：只读抓取 AbstractDungeon.aiRng 与 shuffleRng 的 RandomXS128 状态（零消耗）。 */
    /** W5：只读读取 Random.counter（消费次数），绝不消费。 */
    private static int readRngCounter(Object rngObj) {
        Object c = readField(rngObj, "counter");
        return c instanceof Number ? ((Number) c).intValue() : -1;
    }

    private static void captureRngStates(Snapshot snapshot) {
        try {
            long[] ai = readRngPair(AbstractDungeon.aiRng);
            if (ai != null) {
                snapshot.aiRngS0 = ai[0];
            snapshot.aiRngCounter = readRngCounter(AbstractDungeon.aiRng);
                snapshot.aiRngS1 = ai[1];
                snapshot.hasAiRng = true;
            }
        } catch (Throwable ignored) {
            snapshot.hasAiRng = false;
        }
        try {
            long[] sh = readRngPair(AbstractDungeon.shuffleRng);
            if (sh != null) {
                snapshot.shuffleRngS0 = sh[0];
                snapshot.shuffleRngS1 = sh[1];
                snapshot.hasShuffleRng = true;
            }
        } catch (Throwable ignored) {
            snapshot.hasShuffleRng = false;
        }
        try {
            long[] cr = readRngPair(AbstractDungeon.cardRandomRng);
            if (cr != null) {
                snapshot.cardRngS0 = cr[0];
                snapshot.cardRngS1 = cr[1];
                snapshot.hasCardRng = true;
            }
        } catch (Throwable ignored) {
            snapshot.hasCardRng = false;
        }
        try {
            long[] mr = readRngPair(AbstractDungeon.miscRng);
            if (mr != null) {
                snapshot.miscRngS0 = mr[0];
                snapshot.miscRngS1 = mr[1];
                snapshot.hasMiscRng = true;
            }
        } catch (Throwable ignored) {
            snapshot.hasMiscRng = false;
        }
        captureCardPools(snapshot);
    }

    /** C4（P8）：只读抓取四个 src*CardPool 的插入顺序、CardType 与 HEALING 标签。 */
    private static void captureCardPools(Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        try {
            Object[] c = readCardPoolMeta(AbstractDungeon.srcCommonCardPool);
            snapshot.commonPoolIds = (String[]) c[0];
            snapshot.commonPoolTypes = (String[]) c[1];
            snapshot.commonPoolHealing = (boolean[]) c[2];
        } catch (Throwable ignored) {
        }
        try {
            Object[] u = readCardPoolMeta(AbstractDungeon.srcUncommonCardPool);
            snapshot.uncommonPoolIds = (String[]) u[0];
            snapshot.uncommonPoolTypes = (String[]) u[1];
            snapshot.uncommonPoolHealing = (boolean[]) u[2];
        } catch (Throwable ignored) {
        }
        try {
            Object[] r = readCardPoolMeta(AbstractDungeon.srcRareCardPool);
            snapshot.rarePoolIds = (String[]) r[0];
            snapshot.rarePoolTypes = (String[]) r[1];
            snapshot.rarePoolHealing = (boolean[]) r[2];
        } catch (Throwable ignored) {
        }
        try {
            Object[] cl = readCardPoolMeta(AbstractDungeon.srcColorlessCardPool);
            snapshot.colorlessPoolIds = (String[]) cl[0];
            snapshot.colorlessPoolTypes = (String[]) cl[1];
            snapshot.colorlessPoolHealing = (boolean[]) cl[2];
        } catch (Throwable ignored) {
        }
    }

    private static Object[] readCardPoolMeta(Object cardGroup) {
        if (cardGroup == null) {
            return new Object[] { new String[0], new String[0], new boolean[0] };
        }
        Object raw = readField(cardGroup, "group");
        if (!(raw instanceof List)) {
            return new Object[] { new String[0], new String[0], new boolean[0] };
        }
        List<?> list = (List<?>) raw;
        int n = list.size();
        String[] ids = new String[n];
        String[] types = new String[n];
        boolean[] healing = new boolean[n];
        for (int i = 0; i < n; i++) {
            Object obj = list.get(i);
            if (obj instanceof AbstractCard) {
                AbstractCard ac = (AbstractCard) obj;
                ids[i] = ac.cardID;
                types[i] = ac.type != null ? ac.type.name() : "SKILL";
                try {
                    healing[i] = ac.hasTag(AbstractCard.CardTags.HEALING);
                } catch (Throwable ignored) {
                    healing[i] = CardGenReplay.isHealingCard(ac.cardID);
                }
            }
        }
        return new Object[] { ids, types, healing };
    }

    private static long[] readRngPair(Object stsRandom) {
        if (stsRandom == null) {
            return null;
        }
        Object xs = readField(stsRandom, "random");
        if (xs == null) {
            return null;
        }
        try {
            Method getState = xs.getClass().getMethod("getState", int.class);
            Object s0 = getState.invoke(xs, 0);
            Object s1 = getState.invoke(xs, 1);
            if (s0 instanceof Number && s1 instanceof Number) {
                return new long[] { ((Number) s0).longValue(), ((Number) s1).longValue() };
            }
        } catch (Throwable ignored) {
            // fallback below
        }
        Object f0 = readField(xs, "seed0");
        Object f1 = readField(xs, "seed1");
        if (f0 instanceof Number && f1 instanceof Number) {
            return new long[] { ((Number) f0).longValue(), ((Number) f1).longValue() };
        }
        return null;
    }

    /** P0：抓取抽牌堆（顶→底，索引 0 为下一张抽到的牌）、弃牌堆、消耗堆真实顺序与升级数。 */
    private static void capturePileOrders(Object player, Snapshot snapshot) {
        if (player == null || snapshot == null) {
            return;
        }
        Object[] drawData = readCardGroupOrder(readField(player, "drawPile"), true);
        snapshot.drawPileOrder = (String[]) drawData[0];
        snapshot.drawPileUpgrades = (int[]) drawData[1];
        Object[] discData = readCardGroupOrder(readField(player, "discardPile"), false);
        snapshot.discardPileOrder = (String[]) discData[0];
        snapshot.discardPileUpgrades = (int[]) discData[1];
        Object[] exhData = readCardGroupOrder(readField(player, "exhaustPile"), false);
        snapshot.exhaustPileOrder = (String[]) exhData[0];
        snapshot.exhaustPileUpgrades = (int[]) exhData[1];
    }

    private static Object[] readCardGroupOrder(Object cardGroup, boolean reverseTopFirst) {
        if (cardGroup == null) {
            return new Object[] { new String[0], new int[0] };
        }
        Object raw = readField(cardGroup, "group");
        if (!(raw instanceof List)) {
            return new Object[] { new String[0], new int[0] };
        }
        List<?> list = (List<?>) raw;
        int n = list.size();
        String[] ids = new String[n];
        int[] upgs = new int[n];
        for (int i = 0; i < n; i++) {
            int srcIdx = reverseTopFirst ? (n - 1 - i) : i;
            Object card = list.get(srcIdx);
            if (card instanceof AbstractCard) {
                AbstractCard ac = (AbstractCard) card;
                ids[i] = ac.cardID;
                upgs[i] = ac.timesUpgraded;
            }
        }
        return new Object[] { ids, upgs };
    }

    /** P1：反射抓取敌人 moveHistory、nextMove、numTurns 与首段基础攻击伤害。 */
    private static void captureEnemyMoveHistory(Object monster, Enemy enemy) {
        if (monster == null || enemy == null) {
            return;
        }
        Object nm = readField(monster, "nextMove");
        if (nm instanceof Number) {
            enemy.nextMoveByte = ((Number) nm).byteValue();
        }
        Object rawHist = readField(monster, "moveHistory");
        if (rawHist instanceof List) {
            List<?> hist = (List<?>) rawHist;
            int sz = hist.size();
            enemy.numTurns = sz;
            if (sz >= 1 && hist.get(sz - 1) instanceof Number) {
                enemy.lastMoveByte = ((Number) hist.get(sz - 1)).byteValue();
                enemy.lastMoveId = "M" + enemy.lastMoveByte;
            }
            if (sz >= 2 && hist.get(sz - 2) instanceof Number) {
                enemy.prevMoveByte = ((Number) hist.get(sz - 2)).byteValue();
            }
        }
        if (enemy.lastMoveByte < 0 && enemy.nextMoveByte >= 0) {
            enemy.lastMoveByte = enemy.nextMoveByte;
            enemy.lastMoveId = "M" + enemy.lastMoveByte;
        }
        int explicitTurns = readInt(monster, "numTurns", -1);
        if (explicitTurns >= 0) {
            enemy.numTurns = explicitTurns;
        }
        Object rawDmg = readField(monster, "damage");
        if (rawDmg instanceof List && !((List<?>) rawDmg).isEmpty()) {
            Object d0 = ((List<?>) rawDmg).get(0);
            int b0 = readInt(d0, "base", -1);
            if (b0 >= 0) {
                enemy.baseAttack0 = b0;
            }
        }
    }

    /** 读取玩家职业名（IRONCLAD / THE_SILENT / DEFECT / WATCHER）。 */
    private static String readPlayerClass(Object player) {
        Object cls = readField(player, "chosenClass");
        if (cls != null) {
            String s = String.valueOf(cls);
            if (!s.isEmpty()) {
                return s;
            }
        }
        return "IRONCLAD";
    }

    /** 反射抓取机器人当前充能球列表（跳过 Empty 空槽）。 */
    private static void captureOrbs(Object player, List<Orb> out) {
        if (player == null || out == null) {
            return;
        }
        Object raw = readField(player, "orbs");
        if (!(raw instanceof List)) {
            return;
        }
        for (Object orb : (List<?>) raw) {
            if (orb == null) {
                continue;
            }
            Object idObj = readField(orb, "ID");
            if (!(idObj instanceof String)) {
                continue;
            }
            String id = (String) idObj;
            if (id.isEmpty() || "Empty".equals(id)) {
                continue;
            }
            int evoke = readInt(orb, "evokeAmount", 0);
            out.add(new Orb(id, evoke));
        }
    }

    /** 读取观者当前姿态 ID（Neutral / Calm / Wrath / Divinity）。 */
    private static String readStanceId(Object player) {
        Object stance = readField(player, "stance");
        if (stance != null) {
            Object idObj = readField(stance, "ID");
            if (idObj instanceof String && !((String) idObj).isEmpty()) {
                return (String) idObj;
            }
        }
        return "Neutral";
    }

    /** 反射抓取玩家身上的遗物列表（AbstractPlayer.relics）。 */
    private static void captureRelics(Object player, List<Relic> out) {
        if (player == null || out == null) {
            return;
        }
        Object raw = readField(player, "relics");
        if (!(raw instanceof List)) {
            return;
        }
        for (Object relic : (List<?>) raw) {
            if (relic == null) {
                continue;
            }
            Object idObj = readField(relic, "relicId");
            if (!(idObj instanceof String) || ((String) idObj).isEmpty()) {
                continue;
            }
            Relic info = new Relic();
            info.id = (String) idObj;
            Object nameObj = readField(relic, "name");
            info.name = (nameObj instanceof String && !((String) nameObj).isEmpty())
                    ? (String) nameObj : info.id;
            info.counter = readInt(relic, "counter", -1);
            out.add(info);
        }
    }

    /** 通用能力读取：反射避免编译期耦合，读不到按 0 处理。 */
    static int powerAmount(Object owner, String powerId) {
        if (owner == null || powerId == null) {
            return 0;
        }
        String canonical = PowerIds.normalize(powerId);
        int amount = rawPowerAmount(owner, canonical);
        if (amount == 0 && !canonical.equals(powerId)) {
            amount = rawPowerAmount(owner, powerId);
        }
        return amount;
    }

    private static int rawPowerAmount(Object owner, String powerId) {
        try {
            Method getPower = owner.getClass().getMethod("getPower", String.class);
            Object power = getPower.invoke(owner, powerId);
            if (power == null) {
                return 0;
            }
            Field amount = power.getClass().getField("amount");
            return amount.getInt(power);
        } catch (Throwable failure) {
            return 0;
        }
    }

    /** 敌人力量层数：反射读取，避免绑定具体 API 造成编译期耦合。 */
    static int strengthOf(Object monster) {
        return powerAmount(monster, PowerIds.STRENGTH);
    }

    /**
     * 读取敌人当前意图单段基础伤害（不含力量/虚弱/易伤修正）。
     * 实机通过 AbstractMonster.getIntentBaseDmg() / intentBaseDmg 字段获取，非攻击意图返回 -1。
     */
    static int intentBaseDamageOf(Object monster) {
        if (monster == null) {
            return -1;
        }
        Object methodVal = invokeNoArg(monster, "getIntentBaseDmg");
        if (methodVal instanceof Number) {
            return ((Number) methodVal).intValue();
        }
        Object fieldVal = readField(monster, "intentBaseDmg");
        if (fieldVal instanceof Number) {
            return ((Number) fieldVal).intValue();
        }
        return -1;
    }

    /** 读取敌人当前意图的展示单段伤害（已含游戏内力量/虚弱/易伤修正）。 */
    static int intentDisplayedDamageOf(Object monster) {
        if (monster == null) {
            return -1;
        }
        Object methodVal = invokeNoArg(monster, "getIntentDmg");
        if (methodVal instanceof Number) {
            return ((Number) methodVal).intValue();
        }
        Object fieldVal = readField(monster, "intentDmg");
        if (fieldVal instanceof Number) {
            return ((Number) fieldVal).intValue();
        }
        return -1;
    }

    /** 读取敌人当前意图的攻击段数（多段返回 intentMultiAmt，否则 1）。 */
    static int intentHitsOf(Object monster) {
        if (monster == null) {
            return 1;
        }
        if (readBool(monster, "isMultiDmg", false)) {
            int multiAmt = readInt(monster, "intentMultiAmt", 1);
            if (multiAmt > 1) {
                return multiAmt;
            }
        }
        return 1;
    }

    /**
     * 意图总伤害读取（优先走实机的 getIntentBaseDmg/getIntentDmg × 段数；
     * 若对象是无意图字段的测试桩，退回遍历 damage 列表/数组以兼容离线探针）。
     */
    static int intentDamageOf(Object monster) {
        if (monster == null) {
            return 0;
        }
        int hits = intentHitsOf(monster);
        int baseDmg = intentBaseDamageOf(monster);
        if (baseDmg >= 0) {
            return Math.max(0, baseDmg * hits);
        }

        Object raw = readField(monster, "damage");
        int total = 0;
        int parts = 0;

        if (raw instanceof List) {
            for (Object part : (List<?>) raw) {
                total += bestDamageValue(part);
                parts++;
            }
        } else if (raw instanceof Object[]) {
            for (Object part : (Object[]) raw) {
                total += bestDamageValue(part);
                parts++;
            }
        } else if (raw != null) {
            total = bestDamageValue(raw);
            parts = 1;
        }

        if (total <= 0) {
            int fallback = intentDisplayedDamageOf(monster);
            if (fallback > 0) {
                total = fallback;
                parts = 1;
            }
        }

        if (total > 0 && parts == 1 && hits > 1) {
            total *= hits;
        }
        return Math.max(0, total);
    }

    private static int bestDamageValue(Object damageInfo) {
        int output = readInt(damageInfo, "output", 0);
        int base = readInt(damageInfo, "base", 0);
        return Math.max(output, base);
    }

    private static String potionIdOf(Object potion) {
        Object value = readField(potion, "ID");
        if (value instanceof String && !((String) value).isEmpty()) {
            return (String) value;
        }
        String simple = potion.getClass().getSimpleName();
        return simple != null && !simple.isEmpty() ? simple : "Unknown Potion";
    }

    private static String potionNameOf(Object potion) {
        Object value = readField(potion, "name");
        if (value instanceof String && !((String) value).isEmpty()) {
            return (String) value;
        }
        return potionIdOf(potion);
    }

    /** 反射 Field 缓存：每帧抓快照时避免反复 getDeclaredField + 抛 NoSuchFieldException。 */
    private static final Map<String, Object> FIELD_CACHE =
            new ConcurrentHashMap<String, Object>();
    private static final Object FIELD_MISSING = new Object();

    private static Field findField(Class<?> type, String name) {
        String key = type.getName() + '#' + name;
        Object cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached == FIELD_MISSING ? null : (Field) cached;
        }
        Field found = null;
        Class<?> scan = type;
        while (scan != null) {
            try {
                found = scan.getDeclaredField(name);
                found.setAccessible(true);
                break;
            } catch (NoSuchFieldException missing) {
                scan = scan.getSuperclass();
            } catch (Throwable failure) {
                break;
            }
        }
        FIELD_CACHE.put(key, found != null ? (Object) found : FIELD_MISSING);
        return found;
    }

    private static Object readField(Object target, String name) {
        if (target == null) {
            return null;
        }
        Field field = findField(target.getClass(), name);
        if (field == null) {
            return null;
        }
        try {
            return field.get(target);
        } catch (Throwable failure) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable failure) {
            return null;
        }
    }

    private static int readInt(Object target, String name, int fallback) {
        Object value = readField(target, name);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static boolean readBool(Object target, String name, boolean fallback) {
        Object value = readField(target, name);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }
}