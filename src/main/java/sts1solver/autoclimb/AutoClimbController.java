package sts1solver.autoclimb;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.core.CardCrawlGame;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.events.AbstractEvent;
import com.megacrit.cardcrawl.events.RoomEventDialog;
import com.megacrit.cardcrawl.helpers.Hitbox;
import com.megacrit.cardcrawl.map.MapRoomNode;
import com.megacrit.cardcrawl.relics.AbstractRelic;
import com.megacrit.cardcrawl.rewards.RewardItem;
import com.megacrit.cardcrawl.rooms.AbstractRoom;
import com.megacrit.cardcrawl.rooms.CampfireUI;
import com.megacrit.cardcrawl.rooms.MonsterRoomBoss;
import com.megacrit.cardcrawl.rooms.RestRoom;
import com.megacrit.cardcrawl.rooms.ShopRoom;
import com.megacrit.cardcrawl.rooms.TreasureRoom;
import com.megacrit.cardcrawl.rooms.TreasureRoomBoss;
import com.megacrit.cardcrawl.screens.CardRewardScreen;
import com.megacrit.cardcrawl.screens.CombatRewardScreen;
import com.megacrit.cardcrawl.screens.select.BossRelicSelectScreen;
import com.megacrit.cardcrawl.screens.select.GridCardSelectScreen;
import com.megacrit.cardcrawl.shop.ShopScreen;
import com.megacrit.cardcrawl.shop.StorePotion;
import com.megacrit.cardcrawl.shop.StoreRelic;
import com.megacrit.cardcrawl.ui.buttons.LargeDialogOptionButton;
import com.megacrit.cardcrawl.ui.buttons.ProceedButton;
import com.megacrit.cardcrawl.ui.buttons.SingingBowlButton;
import com.megacrit.cardcrawl.ui.buttons.SkipCardButton;
import com.megacrit.cardcrawl.ui.campfire.AbstractCampfireOption;
import sts1solver.Gameplay;
import sts1solver.drive.Driver;
import sts1solver.reflect.Reflect;
import sts1solver.ui.ModernPanel;
import sts1solver.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Gen-3 v2.0 游戏内全自动爬塔状态机（默认关闭，随时可一键开关）。
 *
 * <p>严格遵循以下安全设计：
 * <ul>
 *   <li>未开启时零开销直接返回，完全不干扰手操玩家或纯战斗辅助模式；</li>
 *   <li>战斗中完全交给 Gen-3 四核真引擎求解器 + 自动出牌，绝不抢占战斗操作；</li>
 *   <li>非战斗界面以 ~420ms 柔和节奏推进（地图 DP 选路、战利品、选牌/跳过/歌颂碗、篝火、商店、宝箱、Boss 遗物、Neow 及事件），
 *       用户可随时观看并点击「自动爬塔：关」接管；</li>
 *   <li>内置防卡死看门狗，遇到未知 Mod 界面超时后自动安全暂停并提示。</li>
 * </ul>
 */
public final class AutoClimbController {

    private static final long ACTION_COOLDOWN_MS = 420L;
    private static final long STUCK_RECOVER_MS = 7500L;
    private static final long STUCK_PAUSE_MS = 16000L;

    private static volatile boolean enabled = false;
    private static volatile String statusText = "";
    private static long nextActionAtMs = 0L;
    private static int leftShopFloor = -999;
    private static int lastMapPickFloor = -999;
    private static long lastMapPickAtMs = 0L;
    private static int skippedRewardsFloor = -999;
    private static final Set<RewardItem> skippedCardRewards =
            Collections.newSetFromMap(new IdentityHashMap<RewardItem, Boolean>());
    private static String lastStateSig = "";
    private static long stateSinceMs = 0L;
    private static boolean recoverTried = false;
    private static long combatIdleSinceMs = 0L;

    private AutoClimbController() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static String statusText() {
        return statusText == null ? "" : statusText;
    }

    public static void toggle() {
        setEnabled(!enabled, enabled ? "用户手动关闭" : "用户一键开启");
    }

    public static void setEnabled(boolean on, String reason) {
        if (enabled == on) {
            return;
        }
        enabled = on;
        nextActionAtMs = System.currentTimeMillis() + 300L;
        lastStateSig = "";
        stateSinceMs = System.currentTimeMillis();
        recoverTried = false;
        combatIdleSinceMs = 0L;
        if (on) {
            leftShopFloor = -999;
            lastMapPickFloor = -999;
            lastMapPickAtMs = 0L;
            skippedRewardsFloor = -999;
            skippedCardRewards.clear();
            ModernPanel.ensureSolverOnForAutoClimb();
            statusText = "全自动爬塔已开启（随时可点按钮关闭）";
            Log.info("auto-climb: ON (" + reason + ")");
        } else {
            skippedCardRewards.clear();
            statusText = "";
            Log.info("auto-climb: OFF (" + reason + ")");
        }
    }

    /** 供 Gameplay.beginAutoplay 查询：全自动爬塔开启时，长线 Boss 尽力线直接自动执行并下回合重算，无需人工二次确认。 */
    public static boolean shouldAutoConfirmSurvival() {
        return enabled;
    }

    /** 每帧由 Gameplay.tick() 调用；未开启时单分支返回。 */
    public static void tick() {
        if (!enabled) {
            return;
        }
        try {
            if (CardCrawlGame.mode != CardCrawlGame.GameMode.GAMEPLAY
                    || AbstractDungeon.player == null
                    || AbstractDungeon.getCurrRoom() == null) {
                return;
            }
            if (AbstractDungeon.isFadingIn || AbstractDungeon.isFadingOut) {
                return;
            }
            if (AbstractDungeon.floorNum != skippedRewardsFloor) {
                skippedRewardsFloor = AbstractDungeon.floorNum;
                skippedCardRewards.clear();
            }
            if (hasPendingObtainEffect()) {
                return; // 等待抓牌/遗物入包特效完全落地，严禁切房清空 effectsQueue 导致抓牌丢失！
            }
            AbstractDungeon.CurrentScreen screen = AbstractDungeon.screen;
            if (screen == AbstractDungeon.CurrentScreen.DEATH
                    || screen == AbstractDungeon.CurrentScreen.VICTORY
                    || screen == AbstractDungeon.CurrentScreen.CREDITS
                    || screen == AbstractDungeon.CurrentScreen.UNLOCK
                    || screen == AbstractDungeon.CurrentScreen.DOOR_UNLOCK
                    || screen == AbstractDungeon.CurrentScreen.NEOW_UNLOCK) {
                String endLabel = (screen == AbstractDungeon.CurrentScreen.DEATH)
                        ? ("整局结束（阵亡于第 " + AbstractDungeon.floorNum + " 层）")
                        : ("整局通关（到达第 " + AbstractDungeon.floorNum + " 层）");
                Log.info("auto-climb: run finished -> " + endLabel);
                setEnabled(false, endLabel);
                statusText = endLabel;
                return;
            }
            if (screen == AbstractDungeon.CurrentScreen.SETTINGS
                    || screen == AbstractDungeon.CurrentScreen.INPUT_SETTINGS
                    || screen == AbstractDungeon.CurrentScreen.MASTER_DECK_VIEW
                    || screen == AbstractDungeon.CurrentScreen.GAME_DECK_VIEW
                    || screen == AbstractDungeon.CurrentScreen.DISCARD_VIEW
                    || screen == AbstractDungeon.CurrentScreen.EXHAUST_VIEW) {
                return; // 用户手动查看牌堆/设置时不干扰
            }

            AbstractRoom room = AbstractDungeon.getCurrRoom();
            boolean inLiveCombat = room.phase == AbstractRoom.RoomPhase.COMBAT && !Driver.combatOver();
            if (inLiveCombat) {
                handleCombatHandoff();
                return;
            }

            long now = System.currentTimeMillis();
            if (now < nextActionAtMs) {
                return;
            }

            String sig = AbstractDungeon.actNum + ":" + AbstractDungeon.floorNum + ":"
                    + String.valueOf(screen) + ":" + room.getClass().getSimpleName() + ":" + String.valueOf(room.phase);
            if (!sig.equals(lastStateSig)) {
                lastStateSig = sig;
                stateSinceMs = now;
                recoverTried = false;
            } else if (now - stateSinceMs > STUCK_PAUSE_MS) {
                Log.warn("auto-climb: stuck >16s at " + sig + ", pausing safely for user");
                setEnabled(false, "界面超时暂停(" + sig + ")");
                statusText = "全自动爬塔已暂停：请手动处理当前界面后重新开启";
                return;
            } else if (!recoverTried && now - stateSinceMs > STUCK_RECOVER_MS) {
                recoverTried = true;
                if (tryRecoverStuck(screen, room)) {
                    delay(500L);
                    return;
                }
            }

            // 按当前屏幕状态分发（严格一次动作 + 柔和冷却）
            if (screen == AbstractDungeon.CurrentScreen.CARD_REWARD) {
                handleCardReward();
            } else if (screen == AbstractDungeon.CurrentScreen.BOSS_REWARD) {
                handleBossRelic();
            } else if (screen == AbstractDungeon.CurrentScreen.GRID) {
                handleGridSelect();
            } else if (screen == AbstractDungeon.CurrentScreen.SHOP) {
                handleShopScreen();
            } else if (screen == AbstractDungeon.CurrentScreen.COMBAT_REWARD) {
                handleCombatReward();
            } else if (screen == AbstractDungeon.CurrentScreen.MAP) {
                handleMapScreen();
            } else if (screen == AbstractDungeon.CurrentScreen.NONE) {
                handleRoomNone(room);
            } else if (screen == AbstractDungeon.CurrentScreen.FTUE) {
                AbstractDungeon.closeCurrentScreen();
                delay(350L);
            }
        } catch (Throwable t) {
            StackTraceElement[] st = t.getStackTrace();
            String at = (st != null && st.length > 0) ? (" @" + st[0].getClassName() + "." + st[0].getMethodName() + ":" + st[0].getLineNumber()) : "";
            Log.warn("auto-climb tick error: " + t + at);
            delay(800L);
        }
    }

    // ==================== 战斗无缝托管 ====================

    private static void handleCombatHandoff() {
        lastStateSig = "";
        ModernPanel.ensureSolverOnForAutoClimb();
        if (Gameplay.quickSearching()) {
            combatIdleSinceMs = 0L;
            statusText = "战斗中：Gen-3 四核求解中…";
            return;
        }
        if (Gameplay.autopilot() || Gameplay.autoplayArmed()) {
            combatIdleSinceMs = 0L;
            statusText = "战斗中：全自动执行最优路线";
            return;
        }
        // 若求解已完成（例如尽力线或刚进战斗尚未开启自动出牌），立即接管自动执行
        if (Gameplay.hasPlan()) {
            combatIdleSinceMs = 0L;
            Gameplay.startAutopilotFromAutoClimb();
            statusText = "战斗中：启动自动出牌";
            return;
        }
        // 关键修复：长战斗（如收藏家/觉醒者/心脏）打完 12 回合尽力线后路线会清空并停机等待点「重新计算」！
        // 在全自动爬塔模式下，若战斗仍在继续、场面已静默落地超过 1.5s 且可重算，自动触发下一窗口求解并无缝续打！
        if (Gameplay.canRecompute() && Driver.settled() && !Driver.combatOver()) {
            long now = System.currentTimeMillis();
            if (combatIdleSinceMs <= 0L) {
                combatIdleSinceMs = now;
            } else if (now - combatIdleSinceMs >= 1500L) {
                combatIdleSinceMs = 0L;
                Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: combat route exhausted, auto-triggering next-window recompute");
                statusText = "战斗中：自动触发下一阶段重算…";
                Gameplay.recompute();
                return;
            }
        } else {
            combatIdleSinceMs = 0L;
        }
        statusText = "战斗中：等待开局动画落地自动求解";
    }

    // ==================== 1. 选牌界面 ====================

    private static void handleCardReward() {
        CardRewardScreen crs = AbstractDungeon.cardRewardScreen;
        if (crs == null) return;
        if (crs.rewardGroup == null || crs.rewardGroup.isEmpty()) {
            AbstractDungeon.closeCurrentScreen();
            delay(400L);
            return;
        }
        boolean skippable = readBool(crs, "skippable", true);
        boolean isCodex = readBool(crs, "codex", false);
        boolean isDiscovery = readBool(crs, "discovery", false);
        boolean isChooseOne = readBool(crs, "chooseOne", false);
        SingingBowlButton bowlBtn = (SingingBowlButton) readObj(crs, "bowlButton");
        SkipCardButton skipBtn = (SkipCardButton) readObj(crs, "skipButton");
        RewardItem rItem = (RewardItem) readObj(crs, "rItem");
        boolean hasBowl = bowlBtn != null && !bowlBtn.isHidden() && !isCodex && !isDiscovery && !isChooseOne;

        AutoClimbStrategy.CardDecision dec = AutoClimbStrategy.pickCardReward(
                crs.rewardGroup, skippable && !isChooseOne, hasBowl);
        setStatus(dec.reason);
        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: " + dec.reason);

        if (dec.card != null) {
            // 严格对齐 CardRewardScreen.cardSelectUpdate() 原生四分支（codex / discovery / chooseOne / 常规抓牌）
            if (skipBtn != null) invoke(skipBtn, "hide", new Class<?>[0], new Object[0]);
            if (bowlBtn != null) invoke(bowlBtn, "hide", new Class<?>[0], new Object[0]);
            if (isCodex) {
                setField(crs, "codexCard", dec.card);
                invoke(crs, "takeReward", new Class<?>[0], new Object[0]);
                AbstractDungeon.closeCurrentScreen();
            } else if (isDiscovery) {
                setField(crs, "discoveryCard", dec.card);
                invoke(crs, "takeReward", new Class<?>[0], new Object[0]);
                AbstractDungeon.closeCurrentScreen();
            } else if (isChooseOne) {
                dec.card.onChoseThisOption();
                invoke(crs, "takeReward", new Class<?>[0], new Object[0]);
                AbstractDungeon.closeCurrentScreen();
            } else if (invoke(crs, "acquireCard", new Class<?>[]{AbstractCard.class}, new Object[]{dec.card})) {
                invoke(crs, "takeReward", new Class<?>[0], new Object[0]);
                AbstractDungeon.closeCurrentScreen();
            } else if (dec.card.hb != null) {
                dec.card.hb.hovered = true;
                dec.card.hb.clicked = true;
            }
            delay(650L); // 留足 FastCardObtainEffect (0.25s) 落地入牌组时间
            return;
        }
        if (dec.useSingingBowl && bowlBtn != null) {
            bowlBtn.onClick();
            delay(550L);
            return;
        }
        // 关键修复：跳过选牌时登记 rItem 到 skippedCardRewards，彻底根除「关闭回战利品→又重新点开同一选牌→无限循环跳过」死循环！
        if (rItem != null) {
            skippedCardRewards.add(rItem);
        }
        if (skipBtn != null) invoke(skipBtn, "hide", new Class<?>[0], new Object[0]);
        if (bowlBtn != null) invoke(bowlBtn, "hide", new Class<?>[0], new Object[0]);
        crs.skippedCards();
        AbstractDungeon.closeCurrentScreen();
        delay(480L);
    }

    // ==================== 2. Boss 遗物三选一 ====================

    private static void handleBossRelic() {
        BossRelicSelectScreen brs = AbstractDungeon.bossRelicScreen;
        if (brs == null || brs.relics == null || brs.relics.isEmpty()) return;
        // 若已有遗物触发了 isObtained，等待下一帧 BossRelicSelectScreen.update() 自动完成 relicObtainLogic 并关闭界面
        for (int i = 0; i < brs.relics.size(); i++) {
            AbstractRelic r = brs.relics.get(i);
            if (r != null && r.isObtained) {
                delay(300L);
                return;
            }
        }
        AbstractRelic best = AutoClimbStrategy.pickBossRelic(brs.relics);
        if (best == null) return;
        setStatus("选择 Boss 遗物「" + best.name + "」");
        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: boss relic -> " + best.relicId);
        // 严格对齐原版 AbstractRelic.update()：必须先调 best.bossObtainLogic()（真正 obtain() 并置 isObtained=true），
        // 下一帧 BossRelicSelectScreen.update() 会自动检测到 isObtained=true -> 调用 relicObtainLogic(best) -> 关闭界面！
        best.bossObtainLogic();
        delay(700L);
    }

    // ==================== 3. 网格选牌（升级/删牌/变化/复制） ====================

    private static void handleGridSelect() {
        GridCardSelectScreen g = AbstractDungeon.gridSelectScreen;
        if (g == null) return;
        if (g.confirmScreenUp || g.isJustForConfirming) {
            if (g.confirmButton != null && g.confirmButton.hb != null) {
                g.confirmButton.hb.clicked = true;
                setStatus("确认选牌操作");
                delay(450L);
            }
            return;
        }
        if (g.targetGroup == null || g.targetGroup.group == null || g.targetGroup.group.isEmpty()) {
            if (g.confirmButton != null && g.confirmButton.hb != null && !g.confirmButton.isDisabled) {
                g.confirmButton.hb.clicked = true;
            } else {
                AbstractDungeon.closeCurrentScreen();
            }
            delay(450L);
            return;
        }
        int numCards = readInt(g, "numCards", 1);
        String tipMsg = (String) readObj(g, "tipMsg");
        int need = g.anyNumber ? 1 : Math.max(1, numCards);

        if (g.selectedCards != null && g.selectedCards.size() >= need) {
            if (g.confirmButton != null && g.confirmButton.hb != null) {
                g.confirmButton.hb.clicked = true;
            }
            delay(450L);
            return;
        }

        List<AbstractCard> remaining = new ArrayList<AbstractCard>();
        for (int i = 0; i < g.targetGroup.group.size(); i++) {
            AbstractCard c = g.targetGroup.group.get(i);
            if (c != null && (g.selectedCards == null || !g.selectedCards.contains(c))) {
                remaining.add(c);
            }
        }
        List<AbstractCard> picks = AutoClimbStrategy.pickGridCards(
                remaining, need - (g.selectedCards == null ? 0 : g.selectedCards.size()),
                g.anyNumber, g.forUpgrade, g.forPurge, g.forTransform, tipMsg);
        if (picks.isEmpty()) {
            AbstractDungeon.closeCurrentScreen();
            delay(450L);
            return;
        }
        String verb = g.forUpgrade ? "升级" : (g.forPurge ? "移除" : (g.forTransform ? "变化" : "选择"));
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < picks.size(); i++) {
            AbstractCard c = picks.get(i);
            if (i > 0) names.append("、");
            names.append(c.name);
            if (g.selectedCards != null && !g.selectedCards.contains(c)) {
                g.selectedCards.add(c);
            }
        }
        setStatus(verb + "「" + names + "」");
        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: grid " + verb + " -> " + names);
        // 写入 selectedCards 后直接确认并关闭选牌窗，完全不依赖鼠标位置！
        if (g.confirmButton != null) {
            g.confirmButton.isDisabled = false;
            setField(g.confirmButton, "isHidden", Boolean.FALSE);
            if (g.confirmButton.hb != null) {
                g.confirmButton.hb.clicked = true;
            }
        }
        AbstractDungeon.closeCurrentScreen();
        delay(480L);
    }

    // ==================== 4. 商店界面 ====================

    private static void handleShopScreen() {
        ShopScreen shop = AbstractDungeon.shopScreen;
        if (shop == null) return;
        AutoClimbStrategy.ShopDecision dec = AutoClimbStrategy.decideShopAction(shop);
        setStatus(dec.reason);
        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: shop -> " + dec.reason);

        if (dec.kind == AutoClimbStrategy.ShopDecision.PURGE) {
            invoke(shop, "purchasePurge", new Class<?>[0], new Object[0]);
            delay(500L);
        } else if (dec.kind == AutoClimbStrategy.ShopDecision.RELIC && dec.target instanceof StoreRelic) {
            ((StoreRelic) dec.target).purchaseRelic();
            delay(480L);
        } else if (dec.kind == AutoClimbStrategy.ShopDecision.CARD && dec.target instanceof AbstractCard) {
            invoke(shop, "purchaseCard", new Class<?>[]{AbstractCard.class}, new Object[]{dec.target});
            delay(480L);
        } else if (dec.kind == AutoClimbStrategy.ShopDecision.POTION && dec.target instanceof StorePotion) {
            ((StorePotion) dec.target).purchasePotion();
            delay(480L);
        } else {
            leftShopFloor = AbstractDungeon.floorNum;
            clickCancel();
            delay(500L);
        }
    }

    // ==================== 5. 战利品界面 ====================

    private static void handleCombatReward() {
        CombatRewardScreen crs = AbstractDungeon.combatRewardScreen;
        if (crs == null) return;
        if (crs.rewards != null) {
            for (int i = 0; i < crs.rewards.size(); i++) {
                RewardItem item = crs.rewards.get(i);
                if (item == null || skippedCardRewards.contains(item)) {
                    continue; // 已主动跳过的选牌战利品不再重复点开！
                }
                if (AutoClimbStrategy.shouldTakeReward(item)) {
                    setStatus("拾取战利品：" + (item.text != null ? item.text : String.valueOf(item.type)));
                    if (item.hb != null) {
                        item.hb.clicked = true;
                    } else {
                        item.claimReward();
                    }
                    delay(420L);
                    return;
                }
            }
        }
        setStatus("战利品已拾取完毕，继续前进");
        if (!clickProceed()) {
            AbstractDungeon.closeCurrentScreen();
        }
        delay(500L);
    }

    // ==================== 6. 地图选路 ====================

    private static void handleMapScreen() {
        if (AbstractDungeon.dungeonMapScreen == null || AbstractDungeon.dungeonMapScreen.map == null) {
            return;
        }
        MapRoomNode curr = AbstractDungeon.getCurrMapNode();
        // 注意：跨幕后 curr 会变成新幕的 EmptyRoom(0,-1) 且 firstRoomChosen=false，但 nextRoom 仍残留上一幕 Boss 宝箱 (-1,15)！
        // 因此只有当本幕已选过第 1 层且 nextRoom 是本幕有效坐标(x>=0 && y>=0)且不等于 curr 时，才说明正在切房中。
        if (AbstractDungeon.isFadingOut) {
            return;
        }
        if (AbstractDungeon.firstRoomChosen
                && AbstractDungeon.nextRoom != null
                && AbstractDungeon.nextRoom != curr
                && AbstractDungeon.nextRoom.x >= 0
                && AbstractDungeon.nextRoom.y >= 0) {
            return; // 切房过渡已触发，禁止重复选节点！
        }
        if (AbstractDungeon.getCurrRoom() != null
                && AbstractDungeon.getCurrRoom().phase != AbstractRoom.RoomPhase.COMPLETE) {
            return; // 当前房间尚未完成（如用户手动打开地图查看），不乱点路线！
        }
        if (hasAnimatingMapNode()) {
            return; // 已有节点处于 animWaitTimer 过渡中，等待切房！
        }
        long now = System.currentTimeMillis();
        if (lastMapPickFloor == AbstractDungeon.floorNum && now - lastMapPickAtMs < 2500L) {
            return; // 同层防抖：严禁 2.5 秒内重复触发地图节点！
        }
        boolean atBoss = AbstractDungeon.dungeonMapScreen.map.atBoss
                || (AbstractDungeon.firstRoomChosen && curr != null && AbstractDungeon.map != null
                    && curr.y >= AbstractDungeon.map.size() - 1);
        if (atBoss) {
            setStatus("地图选路 → 进军 Boss 房！");
            Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: entering Boss room");
            lastMapPickFloor = AbstractDungeon.floorNum;
            lastMapPickAtMs = now;
            if (curr != null) {
                curr.taken = true;
            }
            MapRoomNode bossNode = new MapRoomNode(-1, 15);
            bossNode.room = new MonsterRoomBoss();
            AbstractDungeon.nextRoom = bossNode;
            if (AbstractDungeon.pathX != null && !AbstractDungeon.pathX.isEmpty()
                    && AbstractDungeon.pathY != null && !AbstractDungeon.pathY.isEmpty()) {
                AbstractDungeon.pathX.add(AbstractDungeon.pathX.get(AbstractDungeon.pathX.size() - 1));
                AbstractDungeon.pathY.add(Integer.valueOf(AbstractDungeon.pathY.get(AbstractDungeon.pathY.size() - 1).intValue() + 1));
            }
            AbstractDungeon.nextRoomTransitionStart();
            Hitbox bossHb = AbstractDungeon.dungeonMapScreen.map.bossHb;
            if (bossHb != null) {
                bossHb.hovered = false;
            }
            delay(900L);
            return;
        }

        MapRoomNode next = AutoClimbStrategy.pickNextMapNode(
                AbstractDungeon.map, curr, AbstractDungeon.firstRoomChosen);
        if (next == null) {
            return;
        }
        // 检查是否动用了飞翼靴
        AbstractPlayer p = AbstractDungeon.player;
        if (AbstractDungeon.firstRoomChosen && curr != null && curr.y >= 0 && !curr.isConnectedTo(next)
                && p != null && p.hasRelic("WingedGreaves") && p.getRelic("WingedGreaves").counter > 0) {
            p.getRelic("WingedGreaves").counter--;
        }
        String desc = AutoClimbStrategy.describeMapNode(next);
        setStatus("地图选路 → " + desc);
        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: map -> " + desc);
        lastMapPickFloor = AbstractDungeon.floorNum;
        lastMapPickAtMs = now;

        // 关键修复（对齐 MapRoomNode.update() 偏移 776~871 原生点击逻辑）：
        // 1. 绝不设 dungeonMapScreen.clicked=true（避免把用户鼠标悬停节点也误点！）
        // 2. 必须立刻把 AbstractDungeon.firstRoomChosen 置 true，否则打完第 1 层后永远停在 firstRoomChosen=false，导致反复跳回第 1 层 (0,1) 与跨线跳路线！
        AbstractDungeon.dungeonMapScreen.clicked = false;
        AbstractDungeon.dungeonMapScreen.clickTimer = 0.0f;
        AbstractDungeon.dungeonMapScreen.dismissable = true;
        if (!AbstractDungeon.firstRoomChosen) {
            AbstractDungeon.firstRoomChosen = true;
        }
        invoke(next, "playNodeSelectedSound", new Class<?>[0], new Object[0]);
        setField(next, "animWaitTimer", Float.valueOf(0.08f));
        delay(900L);
    }

    private static boolean hasAnimatingMapNode() {
        try {
            if (AbstractDungeon.map == null) return false;
            for (int y = 0; y < AbstractDungeon.map.size(); y++) {
                ArrayList<MapRoomNode> row = AbstractDungeon.map.get(y);
                if (row == null) continue;
                for (int x = 0; x < row.size(); x++) {
                    MapRoomNode n = row.get(x);
                    if (n == null) continue;
                    Object t = readObj(n, "animWaitTimer");
                    if (t instanceof Number && ((Number) t).floatValue() > 0.0f) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hasPendingObtainEffect() {
        try {
            if (AbstractDungeon.effectsQueue != null) {
                for (int i = 0; i < AbstractDungeon.effectsQueue.size(); i++) {
                    Object ef = AbstractDungeon.effectsQueue.get(i);
                    if (ef == null) continue;
                    String cn = ef.getClass().getSimpleName();
                    if ("FastCardObtainEffect".equals(cn) || "ShowCardAndObtainEffect".equals(cn)) {
                        return true;
                    }
                }
            }
            if (AbstractDungeon.effectList != null) {
                for (int i = 0; i < AbstractDungeon.effectList.size(); i++) {
                    Object ef = AbstractDungeon.effectList.get(i);
                    if (ef == null) continue;
                    String cn = ef.getClass().getSimpleName();
                    if ("FastCardObtainEffect".equals(cn) || "ShowCardAndObtainEffect".equals(cn)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ==================== 7. 房间内界面（事件 / Neow / 篝火 / 宝箱 / 商店） ====================

    @SuppressWarnings("unchecked")
    private static void handleRoomNone(AbstractRoom room) {
        // 7A. 事件 / 涅奥祝福对话选项
        if (room.event != null) {
            AbstractEvent ev = room.event;
            List<LargeDialogOptionButton> opts = null;
            if (ev.imageEventText != null && ev.imageEventText.optionList != null && !ev.imageEventText.optionList.isEmpty()) {
                opts = ev.imageEventText.optionList;
            } else if (RoomEventDialog.optionList != null && !RoomEventDialog.optionList.isEmpty()) {
                opts = RoomEventDialog.optionList;
            }
            if (opts != null && !opts.isEmpty()) {
                int idx = AutoClimbStrategy.pickEventOption(ev.getClass().getSimpleName(), opts);
                if (idx >= 0 && idx < opts.size()) {
                    LargeDialogOptionButton btn = opts.get(idx);
                    if (btn != null && !btn.isDisabled) {
                        String shortMsg = btn.msg == null ? ("选项" + (idx + 1)) : btn.msg.replaceAll("#.", "");
                        if (shortMsg.length() > 26) shortMsg = shortMsg.substring(0, 26) + "…";
                        setStatus("事件决策：" + shortMsg);
                        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: event("
                                + ev.getClass().getSimpleName() + ") -> #" + idx + " " + shortMsg);
                        btn.pressed = true;
                        delay(550L);
                        return;
                    }
                }
            }
        }

        // 7B. 篝火房间
        if (room instanceof RestRoom) {
            CampfireUI ui = ((RestRoom) room).campfireUI;
            if (ui != null && !ui.somethingSelected && !CampfireUI.hidden) {
                Object btnsObj = readObj(ui, "buttons");
                if (btnsObj instanceof List) {
                    List<AbstractCampfireOption> btns = (List<AbstractCampfireOption>) btnsObj;
                    AbstractCampfireOption pick = AutoClimbStrategy.pickCampfireOption(btns);
                    if (pick != null && pick.usable) {
                        String lbl = (String) readObj(pick, "label");
                        setStatus("篝火决策：" + (lbl != null ? lbl : pick.getClass().getSimpleName()));
                        Log.info("auto-climb [F" + AbstractDungeon.floorNum + "]: campfire -> " + pick.getClass().getSimpleName());
                        pick.useOption();
                        ui.somethingSelected = true;
                        delay(600L);
                        return;
                    }
                }
            }
        }

        // 7C. 普通宝箱房（注意：原版 AbstractChest.open(false) 不会自动置 isOpen=true，必须先置 true 防反复重开！）
        if (room instanceof TreasureRoom) {
            TreasureRoom tr = (TreasureRoom) room;
            if (tr.chest != null && !tr.chest.isOpen) {
                setStatus("开启宝箱");
                tr.chest.isOpen = true;
                tr.chest.open(false);
                delay(600L);
                return;
            }
        }

        // 7D. Boss 宝箱房（必须先置 isOpen=true 且判断 !trb.choseRelic，防止拿完遗物后反复重新打开 Boss 宝箱！）
        if (room instanceof TreasureRoomBoss) {
            TreasureRoomBoss trb = (TreasureRoomBoss) room;
            if (trb.chest != null && !trb.chest.isOpen && !trb.choseRelic) {
                setStatus("开启 Boss 宝箱");
                trb.chest.isOpen = true;
                trb.chest.open(false);
                delay(700L);
                return;
            }
        }

        // 7E. 商店房（每层只进一次，买完离店后直接点前进）
        if (room instanceof ShopRoom) {
            ShopRoom sr = (ShopRoom) room;
            if (leftShopFloor != AbstractDungeon.floorNum && sr.merchant != null && AbstractDungeon.shopScreen != null) {
                setStatus("进入商人店铺");
                AbstractDungeon.shopScreen.open();
                delay(550L);
                return;
            }
        }

        // 7F. 点击右下角「前进 / 继续」按钮，或房间完成后直接打开地图
        if (clickProceed()) {
            setStatus("点击继续前进");
            delay(500L);
            return;
        }
        // Boss 房与 Boss 宝箱房切幕必须由 ProceedButton 触发，绝不可擅自打开上一幕旧地图！
        if (room instanceof TreasureRoomBoss || room instanceof MonsterRoomBoss) {
            delay(400L);
            return;
        }
        if (room.phase == AbstractRoom.RoomPhase.COMPLETE && AbstractDungeon.dungeonMapScreen != null) {
            setStatus("打开地图选路");
            AbstractDungeon.dungeonMapScreen.open(false);
            delay(550L);
        }
    }

    // ==================== 辅助工具 ====================

    private static boolean tryRecoverStuck(AbstractDungeon.CurrentScreen screen, AbstractRoom room) {
        if (screen == AbstractDungeon.CurrentScreen.MAP) {
            MapRoomNode curr = AbstractDungeon.getCurrMapNode();
            MapRoomNode nr = AbstractDungeon.nextRoom;
            MapRoomNode pick = AutoClimbStrategy.pickNextMapNode(AbstractDungeon.map, curr, AbstractDungeon.firstRoomChosen);
            Log.warn("auto-climb: MAP stuck diag curr=" + (curr == null ? "null" : ("(" + curr.x + "," + curr.y + ")"))
                    + " nextRoom=" + (nr == null ? "null" : ("(" + nr.x + "," + nr.y + ")"))
                    + " sameRef=" + (nr == curr)
                    + " fadingOut=" + AbstractDungeon.isFadingOut
                    + " anim=" + hasAnimatingMapNode()
                    + " first=" + AbstractDungeon.firstRoomChosen
                    + " phase=" + room.phase
                    + " pick=" + (pick == null ? "null" : ("(" + pick.x + "," + pick.y + ")")));
        } else {
            Log.warn("auto-climb: attempting stuck recovery at screen=" + screen + " room=" + room.getClass().getSimpleName());
        }
        if (clickProceed()) return true;
        if (screen != AbstractDungeon.CurrentScreen.NONE && screen != AbstractDungeon.CurrentScreen.MAP) {
            if (clickCancel()) return true;
            AbstractDungeon.closeCurrentScreen();
            return true;
        }
        if (room.phase == AbstractRoom.RoomPhase.COMPLETE && AbstractDungeon.dungeonMapScreen != null) {
            AbstractDungeon.dungeonMapScreen.open(false);
            return true;
        }
        return false;
    }

    private static boolean clickProceed() {
        try {
            if (AbstractDungeon.overlayMenu == null || AbstractDungeon.overlayMenu.proceedButton == null) {
                return false;
            }
            ProceedButton pb = AbstractDungeon.overlayMenu.proceedButton;
            if (readBool(pb, "isHidden", true)) {
                return false;
            }
            Hitbox hb = (Hitbox) readObj(pb, "hb");
            if (hb != null) {
                hb.clicked = true;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean clickCancel() {
        try {
            if (AbstractDungeon.overlayMenu == null || AbstractDungeon.overlayMenu.cancelButton == null) {
                return false;
            }
            Object cb = AbstractDungeon.overlayMenu.cancelButton;
            if (readBool(cb, "isHidden", true)) {
                return false;
            }
            Hitbox hb = (Hitbox) readObj(cb, "hb");
            if (hb != null) {
                hb.clicked = true;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void delay(long ms) {
        nextActionAtMs = System.currentTimeMillis() + ms;
    }

    private static void setStatus(String s) {
        statusText = "全自动爬塔：" + s;
    }

    private static Object readObj(Object target, String field) {
        try {
            Field f = Reflect.find(target.getClass(), field);
            return f == null ? null : f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean readBool(Object target, String field, boolean def) {
        Object o = readObj(target, field);
        return o instanceof Boolean ? ((Boolean) o).booleanValue() : def;
    }

    private static int readInt(Object target, String field, int def) {
        Object o = readObj(target, field);
        return o instanceof Number ? ((Number) o).intValue() : def;
    }

    private static void setField(Object target, String field, Object val) {
        try {
            Field f = Reflect.find(target.getClass(), field);
            if (f != null) f.set(target, val);
        } catch (Throwable ignored) {
        }
    }

    private static boolean invoke(Object target, String name, Class<?>[] types, Object[] args) {
        try {
            Class<?> c = target.getClass();
            while (c != null) {
                try {
                    Method m = c.getDeclaredMethod(name, types);
                    m.setAccessible(true);
                    m.invoke(target, args);
                    return true;
                } catch (NoSuchMethodException ignored) {
                    c = c.getSuperclass();
                }
            }
        } catch (Throwable t) {
            Log.warn("auto-climb invoke " + name + " failed: " + t);
        }
        return false;
    }
}
