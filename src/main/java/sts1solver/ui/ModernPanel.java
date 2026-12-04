package sts1solver.ui;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.megacrit.cardcrawl.actions.GameActionManager;
import com.megacrit.cardcrawl.core.Settings;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.helpers.FontHelper;
import com.megacrit.cardcrawl.helpers.ImageMaster;
import com.megacrit.cardcrawl.helpers.input.InputHelper;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.potions.PotionSlot;
import com.megacrit.cardcrawl.rooms.AbstractRoom;
import sts1solver.reflect.Reflect;
import sts1solver.search.GrowthBook;
import sts1solver.search.Limits;
import sts1solver.search.PlanText;
import sts1solver.search.PotionBook;
import sts1solver.search.PotionPolicy;
import sts1solver.search.Solver;
import sts1solver.util.Log;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 1:1 复刻我们自己的 CombatSolver STS2 风格 UI（SolverPanelUI），
 * 底层直接驱动 sts1-engine-solver 的真引擎镜像搜索与执行器：
 * - 字体与渲染完全一致：FontHelper.tipHeaderFont (0.88f) + FontHelper.tipBodyFont (0.64f–0.78f)
 * - 顶部标题栏：战斗路线求解器 + [求解器：开/关] | [药水(N)] [设置] [－ 收起]（支持拖拽 & Ctrl+F9 隐显）
 * - 双顶卡架构：结论摘要卡（RouteOutcomePanel 38px）+ 状态徽章与摘要卡（SummaryPanel 36px + 详情 ▼ 折叠）
 * - 可滚轮/方向键翻页的路线视口（44px 宽敞回合行 + 28px 彩色圆角动作胶囊，点击胶囊直接执行至该步）
 * - 底部动作栏：[全自动：关/开] [执行本回合] [重新计算] + 右侧「自动开启全自动」38×20 拨动开关 + 状态条 + 预算声明
 * - 浮动 296px「药水策略」侧面板（2×2 预设网格 + 42px 逐槽卡片）+ 290px 内联设置页 + 右下角三斜线宽度缩放手柄
 */
public final class ModernPanel {

    private static final int MAX_SCROLL_ROWS = 4;
    private static final int MAX_POTION_SLOTS = 8;
    private static final float DEFAULT_EXPANDED_W = 760.0f;
    private static final float[] OPACITY_OPTIONS = { 1.0f, 0.85f, 0.70f };

    private static final GlyphLayout TEXT_LAYOUT = new GlyphLayout();

    // 面板几何与持久态（严格对齐我们 SolverPanelUI 默认左上布局与尺寸）
    private static boolean positionInitialized;
    private static float panelX;
    private static float panelTop;
    private static float customExpandedWidth = DEFAULT_EXPANDED_W;
    private static float lastPanelWidth;
    private static float lastPanelHeight;

    // 交互状态
    private static volatile boolean solverEnabled = true;
    private static volatile boolean autoStartFullAuto = false;
    private static volatile boolean collapsed;
    private static volatile boolean detailsVisible;
    private static volatile boolean settingsVisible;
    private static volatile boolean potionPanelVisible;
    private static volatile String status = "";

    private static int scrollRowOffset;
    private static int lastTotalRows;
    private static int lastVisibleRows;
    private static volatile boolean followStep = true;
    private static int lastFollowedStep = -1;

    // 回合自动触发求解状态（必须等开局遗物如涅奥的哀恸 + 首次抽牌动画完全落地、结束回合按钮可用后才捕获根态）
    private static Object lastAutoSolveRoom;
    private static int lastAutoSolveTurn = -1;
    private static boolean lastAutoSolveWasPicker;
    private static int readyStableFrames;
    private static boolean endTurnHiddenLookedUp;
    private static Field endTurnHiddenField;

    private static boolean dragging;
    private static float dragOffsetX;
    private static float dragOffsetY;

    private static boolean resizing;
    private static float resizeStartMouseX;
    private static float resizeStartWidth;

    private static boolean prevLeftDown;
    private static int autoSolveRetries;
    private static boolean ctrlF9WasDown;
    private static int failures;

    private static long layoutBuilds;
    private static long layoutHits;

    // 按钮热区（每帧渲染后更新，确保绘制与命中完全同源）
    private static final class HotRect {
        final float x, y, w, h;
        final String id;
        final int arg;
        final boolean enabled;

        HotRect(float x, float y, float w, float h, String id, int arg, boolean enabled) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.id = id;
            this.arg = arg;
            this.enabled = enabled;
        }

        boolean contains(float mx, float my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private static final List<HotRect> hotButtons = new ArrayList<HotRect>();
    private static final List<HotRect> potionButtons = new ArrayList<HotRect>();
    private static final List<float[]> pillBoxes = new ArrayList<float[]>();
    private static float[] headerDragRect;
    private static float[] resizeGripRect;
    private static float[] viewportRect;
    private static float[] potionPanelRect;
    private static float[] hiddenTabRect;

    private ModernPanel() {
    }

    // ---- 与 Panel.java 兼容的公开方法 ----

    public static void setStatus(String text) {
        status = text == null ? "" : text;
    }

    public static boolean collapsed() {
        return collapsed;
    }

    public static void setCollapsed(boolean value) {
        collapsed = value;
        if (value) {
            settingsVisible = false;
            potionPanelVisible = false;
        }
    }

    public static void clearCaches() {
        scrollRowOffset = 0;
        followStep = true;
        lastFollowedStep = -1;
    }

    public static String layoutStats() {
        return "builds=" + layoutBuilds + " hits=" + layoutHits;
    }

    public static void resetLayoutStats() {
        layoutBuilds = 0L;
        layoutHits = 0L;
    }

    public static long layoutBuilds() {
        return layoutBuilds;
    }

    public static long layoutHits() {
        return layoutHits;
    }

    public static void scrollBy(float dy) {
        if (dy > 1.0f) {
            scrollRows(1);
        } else if (dy < -1.0f) {
            scrollRows(-1);
        }
    }

    public static void scrollRows(int deltaRows) {
        int maxScroll = Math.max(0, lastTotalRows - lastVisibleRows);
        scrollRowOffset = Math.max(0, Math.min(maxScroll, scrollRowOffset + deltaRows));
        followStep = false;
    }

    public static float rowUnit(float scale) {
        return 50.0f * scale;
    }

    public static void scrollToCurrent() {
        followStep = true;
    }

    public static float scrollOffset() {
        return scrollRowOffset * rowUnit(Settings.scale);
    }

    public static boolean following() {
        return followStep;
    }

    public static int pillCount() {
        return pillBoxes.size();
    }

    public static int pillStep(int index) {
        if (index < 0 || index >= pillBoxes.size()) {
            return -1;
        }
        return (int) pillBoxes.get(index)[4];
    }

    public static float[] gripRect() {
        return resizeGripRect == null ? null : new float[]{
                resizeGripRect[0], resizeGripRect[1], resizeGripRect[2], resizeGripRect[3]
        };
    }

    public static boolean draggingGrip() {
        return resizing;
    }

    // =========================================================================
    // 每帧输入处理 + 回合初自动求解
    // =========================================================================

    public static void update() {
        try {
            handleCtrlF9();
            tickAutoSolveOnTurnStart();

            float sc = Settings.scale;
            float mx = InputHelper.mX;
            float my = InputHelper.mY;
            boolean leftDown = Gdx.input.isButtonPressed(Input.Buttons.LEFT);
            boolean leftJustPressed = InputHelper.justClickedLeft || (leftDown && !prevLeftDown);
            prevLeftDown = leftDown;
            boolean shown = Hud.visible();

            if (!shown) {
                dragging = false;
                resizing = false;
                if (leftJustPressed && inside(hiddenTabRect, mx, my)) {
                    InputHelper.justClickedLeft = false;
                    Hud.toggle();
                }
                return;
            }

            // 1. 拖拽移动（直接读 Gdx 原始按键态，跨界面/收起态绝不失效）
            if (dragging) {
                if (leftDown && !InputHelper.justReleasedClickLeft) {
                    panelX = mx - dragOffsetX;
                    panelTop = my + dragOffsetY;
                    clampPosition();
                    return;
                }
                dragging = false;
            }

            // 2. 右下角宽度缩放
            if (resizing) {
                if (leftDown && !InputHelper.justReleasedClickLeft) {
                    float dx = (mx - resizeStartMouseX) / Math.max(0.25f, sc);
                    float maxLogical = Math.max(600.0f, Math.min(1060.0f, (Settings.WIDTH - 24.0f * sc) / Math.max(0.25f, sc)));
                    customExpandedWidth = Math.max(600.0f, Math.min(maxLogical, resizeStartWidth + dx));
                    return;
                }
                resizing = false;
            }

            // 3. 路线视口滚轮翻页
            if (!collapsed && !settingsVisible && inside(viewportRect, mx, my)) {
                if (InputHelper.scrolledUp) {
                    scrollRows(-1);
                    InputHelper.scrolledUp = false;
                } else if (InputHelper.scrolledDown) {
                    scrollRows(1);
                    InputHelper.scrolledDown = false;
                }
            }

            if (!leftJustPressed) {
                return;
            }

            // 4. 浮动「药水策略」侧面板优先命中
            if (potionPanelVisible && inside(potionPanelRect, mx, my)) {
                InputHelper.justClickedLeft = false;
                for (int i = potionButtons.size() - 1; i >= 0; i--) {
                    HotRect hr = potionButtons.get(i);
                    if (hr.contains(mx, my)) {
                        if (hr.enabled) {
                            handleAction(hr.id, hr.arg);
                        }
                        return;
                    }
                }
                return;
            }

            // 5. 主面板按钮命中
            for (int i = hotButtons.size() - 1; i >= 0; i--) {
                HotRect hr = hotButtons.get(i);
                if (hr.contains(mx, my)) {
                    InputHelper.justClickedLeft = false;
                    if (hr.enabled) {
                        handleAction(hr.id, hr.arg);
                    }
                    return;
                }
            }

            // 6. 右下角缩放手柄
            if (!collapsed && inside(resizeGripRect, mx, my)) {
                InputHelper.justClickedLeft = false;
                resizing = true;
                resizeStartMouseX = mx;
                resizeStartWidth = customExpandedWidth;
                return;
            }

            // 7. 标题栏拖拽
            if (inside(headerDragRect, mx, my)) {
                InputHelper.justClickedLeft = false;
                dragging = true;
                dragOffsetX = mx - panelX;
                dragOffsetY = panelTop - my;
                return;
            }

            // 8. 动作胶囊点击（点击任意胶囊直接执行至该步）
            if (!collapsed && !settingsVisible && !demoActive() && !pillBoxes.isEmpty()) {
                for (int i = pillBoxes.size() - 1; i >= 0; i--) {
                    float[] b = pillBoxes.get(i);
                    if (mx >= b[0] && mx <= b[0] + b[2] && my >= b[1] && my <= b[1] + b[3]) {
                        int stepIndex = (int) b[4];
                        InputHelper.justClickedLeft = false;
                        if (stepIndex >= 0) {
                            sts1solver.Gameplay.requestStep(stepIndex);
                        }
                        return;
                    }
                }
            }

            // 9. 点击落在主面板内部：消费事件防穿透牌面
            float panelBottom = panelTop - lastPanelHeight;
            if (mx >= panelX && mx <= panelX + lastPanelWidth
                    && my >= panelBottom && my <= panelTop) {
                InputHelper.justClickedLeft = false;
                return;
            }

            // 10. 点击外部自动收起浮动药水面板
            if (potionPanelVisible) {
                potionPanelVisible = false;
            }
        } catch (Throwable t) {
            if (failures++ == 0) {
                Log.error("ModernPanel update failed", t);
            }
        }
    }

    /**
     * 对齐我们自己的 SolverPanelUI 体验：仅在战斗开局遗物（如涅奥的哀恸）、回合初抽牌与动画
     * 全部结算完毕（EndTurnButton 已启用可见、无飞行卡魂、动作队列全空连续稳定 6 帧）后，
     * 才自动触发真引擎求解，绝不提前抓取空手牌或未扣血的半成品开局快照。
     */
    private static void tickAutoSolveOnTurnStart() {
        if (!solverEnabled) {
            return;
        }
        try {
            AbstractRoom room = AbstractDungeon.getCurrRoom();
            if (room == null || room.phase != AbstractRoom.RoomPhase.COMBAT
                    || AbstractDungeon.player == null
                    || AbstractDungeon.actionManager == null
                    || AbstractDungeon.overlayMenu == null
                    || AbstractDungeon.overlayMenu.endTurnButton == null) {
                lastAutoSolveRoom = null;
                lastAutoSolveTurn = -1;
                readyStableFrames = 0;
                return;
            }
            if (room != lastAutoSolveRoom) {
                lastAutoSolveRoom = room;
                lastAutoSolveTurn = -1;
                lastAutoSolveWasPicker = false;
                readyStableFrames = 0;
                autoSolveRetries = 0;
                potionPanelVisible = false;
                settingsVisible = false;
                scrollRowOffset = 0;
                followStep = true;
            }
            if (room.monsters == null || room.monsters.areMonstersBasicallyDead()
                    || AbstractDungeon.player.isDead || AbstractDungeon.player.isDying) {
                readyStableFrames = 0;
                return;
            }
            boolean endTurnReady = AbstractDungeon.overlayMenu.endTurnButton.enabled
                    && !isEndTurnButtonHidden(AbstractDungeon.overlayMenu.endTurnButton);
            boolean soulsBusy = room.souls != null && room.souls.isActive();
            boolean queueBusy = AbstractDungeon.actionManager.currentAction != null
                    || !AbstractDungeon.actionManager.actions.isEmpty()
                    || !AbstractDungeon.actionManager.cardQueue.isEmpty()
                    || AbstractDungeon.actionManager.turnHasEnded
                    || AbstractDungeon.actionManager.phase != GameActionManager.Phase.WAITING_ON_USER;
            boolean handReady = AbstractDungeon.player.hand != null
                    && (!AbstractDungeon.player.hand.isEmpty() || GameActionManager.turn > 1);
            boolean intentsReady = true;
            for (int i = 0; i < room.monsters.monsters.size(); i++) {
                AbstractMonster m = room.monsters.monsters.get(i);
                if (m != null && !m.isDeadOrEscaped()
                        && (m.intent == null || m.intent == AbstractMonster.Intent.DEBUG)) {
                    intentsReady = false;
                    break;
                }
            }
            // 支持赌博筹码等战斗选牌窗（HAND_SELECT / GRID / CARD_REWARD）：
            // 当选牌窗打开等待玩家选择时，结束回合按钮被游戏置灰且 isScreenUp=true，但 Gameplay.pickerWaiting() 为 true，
            // 求解器原生支持从打开的选牌窗起步求解并由全自动完成勾选与确认！
            boolean pickerOpen = sts1solver.Gameplay.pickerWaiting();
            boolean normalReady = endTurnReady && !soulsBusy && !queueBusy
                    && !AbstractDungeon.isScreenUp && handReady && intentsReady;
            boolean pickerReady = pickerOpen && !soulsBusy && intentsReady;
            if (!normalReady && !pickerReady) {
                readyStableFrames = 0;
                return;
            }
            int turn = GameActionManager.turn;
            if (turn == lastAutoSolveTurn) {
                // 若此前在选牌窗状态触发过求解，但玩家手动点掉了选牌窗（面板已无计划），切回正常出牌阶段时自动补算一次
                if (lastAutoSolveWasPicker && !pickerOpen
                        && !sts1solver.Gameplay.quickSearching()
                        && sts1solver.Gameplay.currentPlan() == null) {
                    lastAutoSolveWasPicker = false;
                    lastAutoSolveTurn = -1;
                    readyStableFrames = 0;
                    return;
                }
                // 若首算期间因开局动画丢弃而面板仍无计划，自动重试一次（最多 2 次）
                if (!sts1solver.Gameplay.quickSearching()
                        && sts1solver.Gameplay.currentPlan() == null
                        && autoSolveRetries < 2) {
                    String st = sts1solver.Gameplay.statusText();
                    if (st != null && st.contains("已丢弃")) {
                        autoSolveRetries++;
                        lastAutoSolveTurn = -1;
                        readyStableFrames = 0;
                    }
                }
                return;
            }
            if (sts1solver.Gameplay.quickSearching() || sts1solver.Gameplay.currentPlan() != null) {
                lastAutoSolveTurn = turn;
                lastAutoSolveWasPicker = pickerOpen;
                readyStableFrames = 0;
                return;
            }
            if (++readyStableFrames < 6) {
                return;
            }
            lastAutoSolveTurn = turn;
            lastAutoSolveWasPicker = pickerOpen;
            readyStableFrames = 0;
            sts1solver.Gameplay.startQuickSolve(autoStartFullAuto);
        } catch (Throwable ignored) {
            readyStableFrames = 0;
        }
    }

    private static boolean isEndTurnButtonHidden(Object btn) {
        if (btn == null) {
            return true;
        }
        try {
            if (!endTurnHiddenLookedUp) {
                endTurnHiddenLookedUp = true;
                endTurnHiddenField = Reflect.find(btn.getClass(), "isHidden");
            }
            if (endTurnHiddenField != null) {
                Object val = Reflect.get(endTurnHiddenField, btn);
                return Boolean.TRUE.equals(val);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void handleCtrlF9() {
        try {
            boolean ctrl = Gdx.input.isKeyPressed(Input.Keys.CONTROL_LEFT)
                    || Gdx.input.isKeyPressed(Input.Keys.CONTROL_RIGHT);
            boolean down = ctrl && Gdx.input.isKeyPressed(Input.Keys.F9);
            if (down && !ctrlF9WasDown) {
                Hud.toggle();
            }
            ctrlF9WasDown = down;
        } catch (Throwable ignored) {
        }
    }

    private static void handleAction(String id, int arg) {
        if ("toggle_solver".equals(id)) {
            solverEnabled = !solverEnabled;
            if (!solverEnabled) {
                if (sts1solver.Gameplay.quickSearching()) {
                    sts1solver.Gameplay.stopQuickSolve();
                }
                if (sts1solver.Gameplay.autopilot()) {
                    sts1solver.Gameplay.toggleAutopilot();
                }
                if (sts1solver.autoclimb.AutoClimbController.isEnabled()) {
                    sts1solver.autoclimb.AutoClimbController.setEnabled(false, "求解器总开关关闭");
                }
            } else {
                lastAutoSolveTurn = -1;
            }
        } else if ("toggle_auto_climb".equals(id)) {
            sts1solver.autoclimb.AutoClimbController.toggle();
        } else if ("toggle_auto".equals(id)) {
            if (!solverEnabled) {
                solverEnabled = true;
            }
            sts1solver.Gameplay.toggleAutopilot();
        } else if ("toggle_auto_start".equals(id)) {
            autoStartFullAuto = !autoStartFullAuto;
        } else if ("execute_turn".equals(id)) {
            executeCurrentTurn();
        } else if ("recompute".equals(id)) {
            if (!solverEnabled) {
                solverEnabled = true;
            }
            if (sts1solver.Gameplay.quickSearching()) {
                sts1solver.Gameplay.stopQuickSolve();
            } else if (sts1solver.Gameplay.canRecompute()) {
                sts1solver.Gameplay.recompute();
            } else {
                sts1solver.Gameplay.startQuickSolve(autoStartFullAuto);
            }
        } else if ("switch_tier".equals(id)) {
            sts1solver.Gameplay.cycleTierView();
        } else if ("skip_tier".equals(id)) {
            sts1solver.Gameplay.skipTier();
        } else if ("potion_toggle".equals(id)) {
            potionPanelVisible = !potionPanelVisible;
        } else if ("potion_close".equals(id)) {
            potionPanelVisible = false;
        } else if ("potion_preset".equals(id)) {
            applyPotionPreset(arg);
        } else if ("potion_slot".equals(id)) {
            cyclePotionSlot(arg);
        } else if ("settings_toggle".equals(id)) {
            settingsVisible = !settingsVisible;
            if (settingsVisible) {
                potionPanelVisible = false;
            }
        } else if ("collapse_toggle".equals(id)) {
            setCollapsed(!collapsed);
        } else if ("details_toggle".equals(id)) {
            detailsVisible = !detailsVisible;
        } else if ("toggle_hybrid".equals(id)) {
            sts1solver.Gameplay.toggleHybridMode();
        } else if ("cycle_seconds".equals(id)) {
            Budget.cycleSeconds();
        } else if ("cycle_nodes".equals(id)) {
            Budget.cycleNodes();
        } else if ("cycle_pace".equals(id)) {
            AutoPace.cycle();
        } else if ("toggle_growth".equals(id)) {
            GrowthBook.toggleCounting();
        } else if ("theme_dark".equals(id)) {
            SolverUiTokens.setLightTheme(false);
        } else if ("theme_light".equals(id)) {
            SolverUiTokens.setLightTheme(true);
        } else if ("opacity".equals(id)) {
            SolverUiTokens.setOpacity(arg / 100.0f);
        } else if ("reset_layout".equals(id)) {
            customExpandedWidth = DEFAULT_EXPANDED_W;
            positionInitialized = false;
            scrollRowOffset = 0;
            followStep = true;
        } else if ("export_report".equals(id)) {
            sts1solver.diag.BugReport.export();
        } else if ("copy_plan".equals(id)) {
            sts1solver.Gameplay.copyPlan();
        }
    }

    /** 点击「执行本回合」：直接执行当前回合路线行中的全部剩余步骤（含本回合结束）。 */
    private static void executeCurrentTurn() {
        List<RouteRow> rows = sts1solver.Gameplay.route();
        int cur = sts1solver.Gameplay.currentStep();
        if (rows != null && !rows.isEmpty()) {
            for (int i = 0; i < rows.size(); i++) {
                RouteRow row = rows.get(i);
                int first = row.firstStepAtOrAfter(cur);
                if (first >= 0 && !row.steps.isEmpty()) {
                    int lastOfRow = row.steps.get(row.steps.size() - 1);
                    if (sts1solver.Gameplay.requestStep(lastOfRow)) {
                        return;
                    }
                }
            }
        }
        sts1solver.Gameplay.executeStep();
    }

    /** 供全自动爬塔开启时自动确保求解器与自动出牌已就绪。 */
    public static void ensureSolverOnForAutoClimb() {
        solverEnabled = true;
        autoStartFullAuto = true;
    }

    private static List<AbstractPotion> currentBelt() {
        try {
            if (AbstractDungeon.player != null && AbstractDungeon.player.potions != null) {
                return AbstractDungeon.player.potions;
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<AbstractPotion>();
    }

    private static void applyPotionPreset(int preset) {
        List<AbstractPotion> belt = currentBelt();
        if (preset == 0) { // 全部智能
            Limits.setPotionsBanned(false);
            for (int i = 0; i < belt.size(); i++) {
                AbstractPotion p = belt.get(i);
                if (p != null && !(p instanceof PotionSlot)) {
                    Limits.setPotionDirective(i, p.ID + ":SMART");
                }
            }
        } else if (preset == 1) { // 全部保护（禁用）
            Limits.setPotionsBanned(false);
            for (int i = 0; i < belt.size(); i++) {
                AbstractPotion p = belt.get(i);
                if (p != null && !(p instanceof PotionSlot)) {
                    Limits.setPotionDirective(i, p.ID + ":DISABLED");
                }
            }
        } else if (preset == 2) { // 全部强制
            Limits.setPotionsBanned(false);
            for (int i = 0; i < belt.size(); i++) {
                AbstractPotion p = belt.get(i);
                if (p != null && !(p instanceof PotionSlot) && PotionBook.usable(p)) {
                    Limits.setPotionDirective(i, p.ID + ":FORCE");
                }
            }
        } else if (preset == 3) { // 仅用已强制（非强制全部保护）
            Limits.setPotionsBanned(false);
            for (int i = 0; i < belt.size(); i++) {
                AbstractPotion p = belt.get(i);
                if (p != null && !(p instanceof PotionSlot)) {
                    PotionPolicy.Mode m = PotionPolicy.modeFor(i, p.ID);
                    if (m != PotionPolicy.Mode.FORCE) {
                        Limits.setPotionDirective(i, p.ID + ":DISABLED");
                    }
                }
            }
        }
        if (sts1solver.Gameplay.canRecompute()) {
            sts1solver.Gameplay.recompute();
        }
    }

    private static void cyclePotionSlot(int slot) {
        List<AbstractPotion> belt = currentBelt();
        if (slot < 0 || slot >= belt.size()) {
            return;
        }
        AbstractPotion p = belt.get(slot);
        if (p == null || p instanceof PotionSlot) {
            return;
        }
        Limits.setPotionsBanned(false);
        PotionPolicy.cycle(slot, p.ID);
        if (sts1solver.Gameplay.canRecompute()) {
            sts1solver.Gameplay.recompute();
        }
    }

    // =========================================================================
    // 隐藏态角标
    // =========================================================================

    public static void renderHidden(SpriteBatch sb) {
        try {
            if (sb == null || FontHelper.tipBodyFont == null) {
                return;
            }
            float sc = Settings.scale;
            boolean wasDrawing = sb.isDrawing();
            Color oldBatch = new Color(sb.getColor());
            if (!wasDrawing) {
                sb.begin();
            }
            try {
                float w = 128.0f * sc;
                float h = 30.0f * sc;
                float x = 20.0f * sc;
                float y = Settings.HEIGHT - 96.0f * sc - h;
                hiddenTabRect = new float[]{x, y, w, h};
                boolean hov = inside(hiddenTabRect, InputHelper.mX, InputHelper.mY);
                SolverUiTokens.drawShadow(sb, x, y, w, h, 6.0f * sc);
                SolverUiTokens.drawRoundedBox(sb, x, y, w, h,
                        hov ? SolverUiTokens.accentHover() : SolverUiTokens.surface(),
                        hov ? SolverUiTokens.accent() : SolverUiTokens.border(), 6);
                drawCentered(sb, FontHelper.tipBodyFont, "显示求解器",
                        x + w * 0.5f, y + h * 0.5f,
                        hov ? SolverUiTokens.textOnFilled() : SolverUiTokens.textPrimary(), 0.76f);
            } finally {
                sb.setColor(oldBatch);
                if (!wasDrawing) {
                    sb.end();
                }
            }
        } catch (Throwable t) {
            if (failures++ == 0) {
                Log.error("ModernPanel renderHidden failed", t);
            }
        }
    }

    // =========================================================================
    // 主面板 1:1 渲染（严格对齐我们 sts1-combatsolver 的 SolverPanelUI）
    // =========================================================================

    public static void render(SpriteBatch sb, List<String> planLines) {
        try {
            if (sb == null || FontHelper.tipBodyFont == null || FontHelper.tipHeaderFont == null) {
                return;
            }
            boolean wasDrawing = sb.isDrawing();
            Color oldBatch = new Color(sb.getColor());

            hotButtons.clear();
            potionButtons.clear();
            pillBoxes.clear();
            viewportRect = null;
            resizeGripRect = null;
            potionPanelRect = null;

            if (!wasDrawing) {
                sb.begin();
            }
            try {
                renderMain(sb, planLines);
            } finally {
                sb.setColor(oldBatch);
                if (!wasDrawing) {
                    sb.end();
                }
            }
        } catch (Throwable t) {
            if (failures++ == 0) {
                Log.error("ModernPanel render failed", t);
            }
        }
    }

    private static void renderMain(SpriteBatch sb, List<String> planLines) {
        float sc = Settings.scale;
        float pad = 14.0f * sc;
        float gap = 8.0f * sc;

        float maxExpandedW = Math.max(600.0f * sc, Math.min(1060.0f * sc, Settings.WIDTH - 24.0f * sc));
        float expandedW = Math.max(600.0f * sc, Math.min(maxExpandedW, customExpandedWidth * sc));
        float panelW = collapsed ? 540.0f * sc : expandedW;
        float innerW = panelW - pad * 2.0f;

        Solver.Result plan = solverEnabled ? sts1solver.Gameplay.currentPlan() : null;
        boolean searching = solverEnabled && sts1solver.Gameplay.quickSearching();
        boolean hasPlanNow = solverEnabled && (plan != null || sts1solver.Gameplay.previewActive());
        List<RouteRow> rows = (!demoActive() && hasPlanNow) ? sts1solver.Gameplay.route() : new ArrayList<RouteRow>();
        List<AbstractPotion> belt = currentBelt();

        int totalRows = rows.size();
        int visibleRows = (!collapsed && !settingsVisible && totalRows > 0)
                ? Math.min(MAX_SCROLL_ROWS, totalRows)
                : 0;
        lastTotalRows = totalRows;
        lastVisibleRows = visibleRows;

        int currentStep = sts1solver.Gameplay.currentStep();
        if (followStep && currentStep != lastFollowedStep && totalRows > 0 && visibleRows > 0) {
            int activeRowIdx = findRowForStep(rows, currentStep);
            if (activeRowIdx >= 0) {
                scrollRowOffset = Math.max(0, Math.min(totalRows - visibleRows, activeRowIdx));
            }
            lastFollowedStep = currentStep;
        }
        int maxScroll = Math.max(0, totalRows - visibleRows);
        if (scrollRowOffset > maxScroll) scrollRowOffset = maxScroll;
        if (scrollRowOffset < 0) scrollRowOffset = 0;

        // ---- 精确区块高度（1:1 对齐我们 SolverPanelUI） ----
        float headerH = 34.0f * sc;
        float dividerH = 1.0f;
        float outcomeH = 38.0f * sc;
        float summaryH = 36.0f * sc;
        float detailsH = 128.0f * sc;
        float rowH = 44.0f * sc;
        float rowGap = 6.0f * sc;
        float viewportH = visibleRows > 0
                ? (visibleRows * rowH + (visibleRows - 1) * rowGap)
                : 0.0f;
        float settingsH = 345.0f * sc;
        float actionRowH = 34.0f * sc;
        float metaRowH = 22.0f * sc;
        float budgetRowH = 16.0f * sc;

        float bodyH;
        if (settingsVisible) {
            bodyH = settingsH;
        } else {
            bodyH = 0.0f;
            if (plan != null) {
                bodyH += outcomeH + gap;
            }
            bodyH += summaryH;
            if (detailsVisible && solverEnabled) {
                bodyH += gap + detailsH;
            }
            if (viewportH > 0.0f) {
                bodyH += gap + viewportH;
            }
        }

        float footerH = settingsVisible
                ? 0.0f
                : (dividerH + gap + actionRowH + (collapsed ? 0.0f : (6.0f * sc + metaRowH + 2.0f * sc + budgetRowH)));

        float panelH = pad + headerH + 6.0f * sc + dividerH + gap + bodyH
                + (footerH > 0.0f ? (gap + footerH) : 0.0f) + pad;

        lastPanelWidth = panelW;
        lastPanelHeight = panelH;

        if (!positionInitialized) {
            panelX = 20.0f * sc;
            panelTop = Settings.HEIGHT - 96.0f * sc;
            positionInitialized = true;
        }
        clampPosition();

        float panelBottom = panelTop - panelH;
        float innerX = panelX + pad;

        // ---- 1. 主面板柔和阴影 + 圆角外框 ----
        SolverUiTokens.drawShadow(sb, panelX, panelBottom, panelW, panelH, 10.0f * sc);
        SolverUiTokens.drawRoundedBox(sb, panelX, panelBottom, panelW, panelH,
                SolverUiTokens.background(), SolverUiTokens.border(), 8);

        float cursorTop = panelTop - pad;

        // ---- 2. 顶部标题栏 ----
        renderHeader(sb, innerX, cursorTop, innerW, headerH, sc, belt);
        cursorTop -= (headerH + 6.0f * sc);

        SolverUiTokens.drawRect(sb, innerX, cursorTop - dividerH, innerW, dividerH, SolverUiTokens.borderSubtle());
        cursorTop -= (dividerH + gap);

        // ---- 3. 中部主体 ----
        if (settingsVisible) {
            renderSettingsPanel(sb, innerX, cursorTop, innerW, settingsH, sc);
        } else {
            if (plan != null) {
                renderOutcomeCard(sb, innerX, cursorTop, innerW, outcomeH, sc, plan, rows);
                cursorTop -= (outcomeH + gap);
            }

            renderSummaryCard(sb, innerX, cursorTop, innerW, summaryH, sc, plan, searching, rows);
            cursorTop -= summaryH;

            if (detailsVisible && solverEnabled) {
                cursorTop -= gap;
                renderDetailsCard(sb, innerX, cursorTop, innerW, detailsH, sc, plan, planLines);
                cursorTop -= detailsH;
            }

            if (viewportH > 0.0f && !rows.isEmpty()) {
                cursorTop -= gap;
                renderRouteViewport(sb, innerX, cursorTop, innerW, viewportH, rowH, rowGap, sc,
                        rows, visibleRows, currentStep);
                cursorTop -= viewportH;
            }

            // ---- 4. 底部分隔线 + 动作栏 + 元信息条 + 预算声明 ----
            cursorTop -= gap;
            SolverUiTokens.drawRect(sb, innerX, cursorTop - dividerH, innerW, dividerH, SolverUiTokens.borderSubtle());
            cursorTop -= (dividerH + gap);

            renderFooterActionBar(sb, innerX, cursorTop, innerW, actionRowH, metaRowH, budgetRowH, sc,
                    plan, searching, rows);
        }

        // ---- 5. 右下角宽度缩放手柄 ----
        if (!collapsed) {
            float gripSize = 16.0f * sc;
            resizeGripRect = new float[]{
                    panelX + panelW - gripSize - 4.0f * sc,
                    panelBottom + 2.0f * sc,
                    gripSize + 4.0f * sc,
                    gripSize + 4.0f * sc
            };
            SolverUiTokens.drawResizeGrip(sb, panelX + panelW, panelBottom, gripSize,
                    resizing || inside(resizeGripRect, InputHelper.mX, InputHelper.mY));
        }

        // ---- 6. 浮动「药水策略」侧面板 ----
        if (potionPanelVisible) {
            renderPotionStrategyPanel(sb, sc, belt);
        }
        layoutHits++;
    }

    private static void renderHeader(SpriteBatch sb, float x, float topY, float w, float h, float sc,
                                     List<AbstractPotion> belt) {
        float cy = topY - h * 0.5f;
        String title = "战斗路线求解器";
        float titleScale = 0.88f;
        drawLeft(sb, FontHelper.tipHeaderFont, title, x, cy, SolverUiTokens.textPrimary(), titleScale);
        float titleW = measureText(FontHelper.tipHeaderFont, title, titleScale);

        // 左侧：[求解器：开/关] 胶囊按钮
        float toggleX = x + titleW + 10.0f * sc;
        float toggleW = 92.0f * sc;
        float toggleH = 24.0f * sc;
        float toggleY = cy - toggleH * 0.5f;
        Color togFill = solverEnabled
                ? SolverUiTokens.withAlpha(SolverUiTokens.positive(), 0.28f)
                : SolverUiTokens.withAlpha(SolverUiTokens.danger(), 0.22f);
        Color togHover = solverEnabled
                ? SolverUiTokens.withAlpha(SolverUiTokens.positiveHover(), 0.42f)
                : SolverUiTokens.withAlpha(SolverUiTokens.danger(), 0.36f);
        Color togBorder = solverEnabled ? SolverUiTokens.success() : SolverUiTokens.danger();
        Color togText = solverEnabled ? SolverUiTokens.success() : SolverUiTokens.danger();
        drawButton(sb, "toggle_solver", 0, true, toggleX, toggleY, toggleW, toggleH,
                solverEnabled ? "求解器：开" : "求解器：关",
                togFill, togHover, togBorder, togText, 0.74f, 4);

        // 紧邻右侧：[自动爬塔：关/开] v2.0 全自动爬塔开关（默认关闭，随时可点击开关）
        boolean climbOn = sts1solver.autoclimb.AutoClimbController.isEnabled();
        float climbX = toggleX + toggleW + 6.0f * sc;
        float climbW = 104.0f * sc;
        Color climbFill = climbOn
                ? SolverUiTokens.withAlpha(SolverUiTokens.warning(), 0.28f)
                : SolverUiTokens.surfaceRaised();
        Color climbHover = climbOn
                ? SolverUiTokens.withAlpha(SolverUiTokens.warning(), 0.44f)
                : SolverUiTokens.surfaceHover();
        Color climbBorder = climbOn ? SolverUiTokens.warning() : SolverUiTokens.border();
        Color climbText = climbOn ? SolverUiTokens.warning() : SolverUiTokens.textSecondary();
        drawButton(sb, "toggle_auto_climb", 0, true, climbX, toggleY, climbW, toggleH,
                climbOn ? "自动爬塔：开" : "自动爬塔：关",
                climbFill, climbHover, climbBorder, climbText, 0.74f, 4);

        // 右侧按钮组（从右到左）：[－ 收起] [设置] [药水(N)]
        float btnH = 26.0f * sc;
        float btnY = cy - btnH * 0.5f;
        float btnGap = 6.0f * sc;
        float rightCursor = x + w;

        // 收起 / 展开
        float collapseW = 72.0f * sc;
        rightCursor -= collapseW;
        drawButton(sb, "collapse_toggle", 0, true, rightCursor, btnY, collapseW, btnH,
                collapsed ? "＋ 展开" : "－ 收起",
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.75f, 4);

        // 设置
        float settingsW = 54.0f * sc;
        rightCursor -= (btnGap + settingsW);
        drawButton(sb, "settings_toggle", 0, true, rightCursor, btnY, settingsW, btnH,
                "设置",
                settingsVisible ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                settingsVisible ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                settingsVisible ? SolverUiTokens.accent() : SolverUiTokens.border(),
                settingsVisible ? SolverUiTokens.textOnFilled() : SolverUiTokens.textSecondary(),
                0.75f, 4);

        // 药水
        int usablePotions = countUsablePotions(belt);
        int customPotions = countNonSmartPotions(belt);
        String potionLabel = usablePotions > 0 ? ("药水(" + usablePotions + ")") : "药水";
        float potionW = (usablePotions > 0 ? 74.0f : 56.0f) * sc;
        rightCursor -= (btnGap + potionW);
        boolean potionAccent = potionPanelVisible || customPotions > 0 || !Limits.potionsOffered();
        drawButton(sb, "potion_toggle", 0, true, rightCursor, btnY, potionW, btnH,
                potionLabel,
                potionPanelVisible ? SolverUiTokens.accent()
                        : (potionAccent ? SolverUiTokens.withAlpha(SolverUiTokens.kindPotion(), 0.22f)
                        : SolverUiTokens.surfaceRaised()),
                potionPanelVisible ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                potionAccent ? SolverUiTokens.kindPotion() : SolverUiTokens.border(),
                potionPanelVisible ? SolverUiTokens.textOnFilled()
                        : (potionAccent ? SolverUiTokens.kindPotion() : SolverUiTokens.textSecondary()),
                0.75f, 4);

        // 整个标题栏皆可拖拽（按钮热区优先命中，点标题文字或空白处即可丝滑拖动面板）
        headerDragRect = new float[]{x, topY - h, w, h};
    }

    private static int resolvedFinalTurn(Solver.Result plan, List<RouteRow> rows) {
        int turns = plan == null ? 1 : Math.max(1, plan.predictedTurns);
        if (rows != null && !rows.isEmpty()) {
            turns = Math.max(turns, rows.size());
        }
        if (plan != null && plan.plan != null && !plan.plan.isEmpty()) {
            Solver.Step lastStep = plan.plan.get(plan.plan.size() - 1);
            if (lastStep != null && lastStep.turn > 0) {
                turns = Math.max(turns, lastStep.turn);
            }
        }
        return turns;
    }

    private static void renderOutcomeCard(SpriteBatch sb, float x, float topY, float w, float h, float sc,
                                          Solver.Result plan, List<RouteRow> rows) {
        float y = topY - h;
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h,
                SolverUiTokens.surface(), SolverUiTokens.borderSubtle(), 6);

        float pad = 12.0f * sc;
        float cy = y + h * 0.5f;
        float rightCursor = x + w - pad;
        float itemGap = 10.0f * sc;

        String healDesc = sts1solver.search.PostCombatHealing.describe();
        if (plan.win && healDesc != null && !healDesc.isEmpty()) {
            String compactHeal = healDesc.length() > 16 ? healDesc.substring(0, 16) : healDesc;
            drawRight(sb, FontHelper.tipBodyFont, compactHeal, rightCursor, cy, SolverUiTokens.success(), 0.74f);
            rightCursor -= (measureText(FontHelper.tipBodyFont, compactHeal, 0.74f) + itemGap);
        }
        if (plan.potionsUsed > 0) {
            String potText = "用" + plan.potionsUsed + "药";
            drawRight(sb, FontHelper.tipBodyFont, potText, rightCursor, cy, SolverUiTokens.warning(), 0.74f);
            rightCursor -= (measureText(FontHelper.tipBodyFont, potText, 0.74f) + itemGap);
        }

        // 单行三段纯结论（对齐我们 C1 主面板文案风格）
        // 锁定路线最后一步真引擎实测的结束血量，避免实机执行扣血后每帧再用「当前实时血量 - plan.hpLoss」重复二次扣减！
        int remainHp = -1;
        if (plan.plan != null && !plan.plan.isEmpty()) {
            Solver.Step lastStep = plan.plan.get(plan.plan.size() - 1);
            if (lastStep != null && lastStep.hp >= 0) {
                remainHp = lastStep.hp;
            }
        }
        if (remainHp < 0) {
            int curHp = AbstractDungeon.player != null ? AbstractDungeon.player.currentHealth : 0;
            remainHp = Math.max(0, curHp - plan.hpLoss);
        }
        String headline;
        Color headColor;
        int endTurn = resolvedFinalTurn(plan, rows);
        if (plan.win) {
            if (plan.hpLoss <= 0) {
                headline = "无伤清场于第 " + endTurn + " 回合 · 剩余 " + remainHp + " HP";
                headColor = SolverUiTokens.success();
            } else {
                headline = "清场于第 " + endTurn + " 回合 · 剩余 " + remainHp + " HP · 预计扣血 " + plan.hpLoss + " HP";
                headColor = SolverUiTokens.textPrimary();
            }
        } else if (plan.escaped) {
            headline = "撤退脱战 · 剩余 " + remainHp + " HP · 预计扣血 " + plan.hpLoss + " HP";
            headColor = SolverUiTokens.warning();
        } else {
            headline = "仅算至第 " + endTurn + " 回合 · 预计扣血 " + plan.hpLoss + " HP";
            headColor = SolverUiTokens.danger();
        }
        float maxHeadlineW = Math.max(80.0f * sc, rightCursor - (x + pad));
        drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, headline, maxHeadlineW, 0.78f),
                x + pad, cy, headColor, 0.78f);
    }

    private static void renderSummaryCard(SpriteBatch sb, float x, float topY, float w, float h, float sc,
                                          Solver.Result plan, boolean searching, List<RouteRow> rows) {
        float y = topY - h;
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h,
                SolverUiTokens.surface(), SolverUiTokens.borderSubtle(), 6);

        float pad = 12.0f * sc;
        float cy = y + h * 0.5f;

        String badgeText;
        Color badgeAccent;
        if (!solverEnabled) {
            badgeText = "求解器已暂停";
            badgeAccent = SolverUiTokens.warning();
        } else if (searching) {
            String phase = sts1solver.Gameplay.hybridPhaseLabel();
            badgeText = (phase != null && !phase.isEmpty()) ? phase : "正在计算…";
            badgeAccent = SolverUiTokens.accent();
        } else if (plan == null) {
            badgeText = "等待战斗状态";
            badgeAccent = SolverUiTokens.textMuted();
        } else if (plan.win) {
            int winTurn = resolvedFinalTurn(plan, rows);
            if (plan.provenOptimal) {
                badgeText = "最优清场";
                badgeAccent = SolverUiTokens.success();
            } else {
                badgeText = (rows != null && rows.size() <= 1 && winTurn <= 1)
                        ? "本回合清场"
                        : ("第 " + winTurn + " 回合清场");
                badgeAccent = SolverUiTokens.success();
            }
        } else if (plan.escaped) {
            badgeText = "已规划撤退";
            badgeAccent = SolverUiTokens.warning();
        } else {
            badgeText = "未找到必胜线";
            badgeAccent = SolverUiTokens.danger();
        }

        float badgeScale = 0.74f;
        float badgeW = measureText(FontHelper.tipBodyFont, badgeText, badgeScale) + 18.0f * sc;
        float badgeH = 22.0f * sc;
        SolverUiTokens.drawRoundedBox(sb, x + pad, cy - badgeH * 0.5f, badgeW, badgeH,
                SolverUiTokens.withAlpha(badgeAccent, 0.18f),
                SolverUiTokens.withAlpha(badgeAccent, 0.75f), 4);
        drawCentered(sb, FontHelper.tipBodyFont, badgeText, x + pad + badgeW * 0.5f, cy, badgeAccent, badgeScale);

        // 右侧：[详情 ▼]
        float detailW = 78.0f * sc;
        float detailH = 22.0f * sc;
        float detailX = x + w - pad - detailW;
        drawButton(sb, "details_toggle", 0, true, detailX, cy - detailH * 0.5f, detailW, detailH,
                detailsVisible ? "详情 ▲" : "详情 ▼",
                detailsVisible ? SolverUiTokens.surfaceHover() : SolverUiTokens.surfaceRaised(),
                SolverUiTokens.surfaceHover(),
                detailsVisible ? SolverUiTokens.accent() : SolverUiTokens.border(),
                SolverUiTokens.textSecondary(), 0.72f, 4);

        // 中间摘要
        String summary;
        if (!solverEnabled) {
            summary = "点击左上角「求解器：关」即可恢复自动求解";
        } else if (searching) {
            String phase = sts1solver.Gameplay.hybridPhaseLabel();
            if ("极速快搜…".equals(phase)) {
                summary = "后台独立线程极速提案中（主线程 0 掉帧）";
            } else if ("真引擎验真…".equals(phase)) {
                summary = "正在真实游戏沙盒内实跑验真候选路线";
            } else if ("多核真引擎…".equals(phase)) {
                int wk = Math.max(1, sts1solver.Gameplay.parallelLiveWorkers());
                int nd = sts1solver.Gameplay.parallelLiveNodes();
                summary = "Gen-3 " + wk + "核真引擎满速并行中（0 掉帧）· 已查 " + nd + " 节点";
            } else {
                summary = "真引擎 8ms 平滑深搜中 · 随时可点「停止计算」采纳当前最优";
            }
        } else if (plan == null) {
            String climbSt = sts1solver.autoclimb.AutoClimbController.statusText();
            if (climbSt != null && !climbSt.isEmpty()) {
                summary = climbSt;
            } else {
                summary = "进入出牌阶段后自动开始求解，或点击顶部「自动爬塔」全程托管";
            }
        } else {
            String scrollCue = (!collapsed && rows.size() > MAX_SCROLL_ROWS) ? "(滚轮翻页)" : "";
            String autoTag = sts1solver.Gameplay.autopilot() ? " · 自动执行中" : "";
            summary = "共 " + rows.size() + " 回合" + scrollCue
                    + " · 已审查 " + plan.nodes + " 节点 · " + plan.millis + "ms" + autoTag;
        }
        float sumX = x + pad + badgeW + 10.0f * sc;
        float sumMaxW = Math.max(40.0f * sc, detailX - 8.0f * sc - sumX);
        drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, summary, sumMaxW, 0.74f),
                sumX, cy, SolverUiTokens.textSecondary(), 0.74f);
    }

    private static void renderDetailsCard(SpriteBatch sb, float x, float topY, float w, float h, float sc,
                                          Solver.Result plan, List<String> planLines) {
        float y = topY - h;
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h,
                SolverUiTokens.surfaceRaised(), SolverUiTokens.borderSubtle(), 6);

        float pad = 12.0f * sc;
        float maxW = w - pad * 2.0f;
        float lineH = 21.0f * sc;
        float cy = topY - 12.0f * sc - lineH * 0.5f;

        String line1 = plan != null
                ? ("引擎判定：" + PlanText.headline(plan))
                : (sts1solver.Gameplay.parallelMode() && sts1solver.Gameplay.hybridMode()
                        ? "引擎模式：" + sts1solver.Gameplay.engineModeLabel() + "（后台多核隔离真引擎 + 主线程验真，0 掉帧）"
                        : (sts1solver.Gameplay.hybridMode()
                                ? "引擎模式：单核混合双引擎（后台快搜提案 + 真引擎沙盒验真/8ms 平滑兜底）"
                                : "引擎模式：纯真引擎镜像（8ms 平滑切片，零手写卡牌/怪物表，自动兼容 Mod）"));
        drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, line1, maxW, 0.70f),
                x + pad, cy, SolverUiTokens.textPrimary(), 0.70f);
        cy -= lineH;

        String line2 = "预算配置：时间 " + formatSecBudget() + " · 节点 " + formatNodeBudget()
                + " · " + AutoPace.label() + " · " + GrowthBook.countingLabel();
        drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, line2, maxW, 0.69f),
                x + pad, cy, SolverUiTokens.textSecondary(), 0.69f);
        cy -= lineH;

        String extra = "";
        if (planLines != null) {
            for (int i = 0; i < planLines.size(); i++) {
                String s = planLines.get(i);
                if (s != null && !s.isEmpty() && !s.startsWith("STS1 Engine Solver")
                        && !s.contains("点「计算」")) {
                    extra = s;
                    break;
                }
            }
        }
        String line3 = extra.isEmpty()
                ? "操作提示：点击任意动作胶囊可直接执行到该步；点「执行本回合」自动打完当前回合"
                : extra;
        drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, line3, maxW, 0.68f),
                x + pad, cy, SolverUiTokens.accent(), 0.68f);

        // 详情卡底行快捷工具按钮（复制计划 / 导出报告 / 切换档位）
        float btnH = 24.0f * sc;
        float btnY = y + 8.0f * sc;
        float bx = x + pad;
        drawButton(sb, "copy_plan", 0, sts1solver.Gameplay.canCopyPlan(), bx, btnY, 82.0f * sc, btnH,
                sts1solver.Gameplay.copyFlashing() ? "已复制" : "复制计划",
                SolverUiTokens.surface(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.70f, 4);
        bx += 88.0f * sc;
        drawButton(sb, "export_report", 0, true, bx, btnY, 82.0f * sc, btnH,
                "导出报告",
                SolverUiTokens.surface(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.70f, 4);
        bx += 88.0f * sc;
        if (sts1solver.Gameplay.hasTierViews()) {
            drawButton(sb, "switch_tier", 0, true, bx, btnY, 86.0f * sc, btnH,
                    sts1solver.Gameplay.tierViewLabel(),
                    SolverUiTokens.surface(), SolverUiTokens.surfaceHover(),
                    SolverUiTokens.accent(), SolverUiTokens.accent(), 0.70f, 4);
            bx += 92.0f * sc;
        }
        if (sts1solver.Gameplay.canSkipTier()) {
            int armed = sts1solver.Gameplay.skipArmedCount();
            drawButton(sb, "skip_tier", 0, true, bx, btnY, 76.0f * sc, btnH,
                    armed > 0 ? ("跳过+" + Math.min(9, armed)) : "跳过本档",
                    SolverUiTokens.surface(), SolverUiTokens.surfaceHover(),
                    SolverUiTokens.warning(), SolverUiTokens.warning(), 0.70f, 4);
        }
    }

    private static void renderRouteViewport(SpriteBatch sb, float x, float topY, float w, float viewportH,
                                            float rowH, float rowGap, float sc,
                                            List<RouteRow> rows, int visibleRows, int currentStep) {
        float viewportBottom = topY - viewportH;
        viewportRect = new float[]{x, viewportBottom, w, viewportH};

        int totalRows = rows.size();
        boolean hasScrollbar = totalRows > visibleRows;
        float scrollbarW = hasScrollbar ? 8.0f * sc : 0.0f;
        float rowW = w - scrollbarW;

        float rowTop = topY;
        for (int i = 0; i < visibleRows; i++) {
            int idx = scrollRowOffset + i;
            if (idx >= totalRows) {
                break;
            }
            RouteRow row = rows.get(idx);
            boolean isCurrentTurn = row.firstStepAtOrAfter(currentStep) >= 0
                    && (idx == 0 || rows.get(idx - 1).firstStepAtOrAfter(currentStep) < 0);
            renderRouteRow(sb, x, rowTop - rowH, rowW, rowH, sc, row, isCurrentTurn, currentStep);
            rowTop -= (rowH + rowGap);
        }

        // 右侧 4px 圆角滚动条（1:1 对齐我们 SolverPanelUI）
        if (hasScrollbar) {
            float trackW = 4.0f * sc;
            float trackX = x + w - trackW;
            SolverUiTokens.drawRoundedBox(sb, trackX, viewportBottom, trackW, viewportH,
                    SolverUiTokens.borderSubtle(), null, 4);
            float thumbRatio = visibleRows / (float) totalRows;
            float thumbH = Math.max(22.0f * sc, viewportH * thumbRatio);
            int maxScroll = Math.max(1, totalRows - visibleRows);
            float scrollFrac = scrollRowOffset / (float) maxScroll;
            float thumbY = (viewportBottom + viewportH - thumbH) - scrollFrac * (viewportH - thumbH);
            SolverUiTokens.drawRoundedBox(sb, trackX, thumbY, trackW, thumbH,
                    SolverUiTokens.accent(), null, 4);
        }
    }

    private static void renderRouteRow(SpriteBatch sb, float x, float y, float w, float h, float sc,
                                       RouteRow row, boolean isCurrentTurn, int currentStep) {
        Color rowBg = isCurrentTurn ? SolverUiTokens.surfaceRaised() : SolverUiTokens.surface();
        Color rowBorder = isCurrentTurn ? SolverUiTokens.accent() : SolverUiTokens.borderSubtle();
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h, rowBg, rowBorder, 6);

        // 当前回合左侧 3px 主题色强调条
        if (isCurrentTurn) {
            SolverUiTokens.drawRect(sb, x + 1.0f, y + 5.0f * sc, 3.0f * sc, h - 10.0f * sc, SolverUiTokens.accent());
        }

        float cy = y + h * 0.5f;
        float padL = 12.0f * sc;
        float padR = 12.0f * sc;

        // 1. 左列：回合号
        float turnColW = 78.0f * sc;
        String turnLabel = row.label != null && !row.label.isEmpty() ? row.label : "本回合";
        drawLeft(sb, FontHelper.tipBodyFont, turnLabel, x + padL, cy,
                isCurrentTurn ? SolverUiTokens.accent() : SolverUiTokens.textSecondary(),
                isCurrentTurn ? 0.78f : 0.75f);

        // 2. 右侧回合统计列（HP / 能量）
        float statsReserve = 0.0f;
        if (row.stats != null && !row.stats.isEmpty()) {
            float statsW = Math.min(180.0f * sc, measureText(FontHelper.tipBodyFont, row.stats, 0.72f));
            drawRight(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, row.stats, statsW + 4.0f * sc, 0.72f),
                    x + w - padR, cy, SolverUiTokens.textSecondary(), 0.72f);
            statsReserve = statsW + 12.0f * sc;
        }

        // 3. 中部 28px 彩色圆角动作胶囊（可点击直接执行至该步）
        float pillsX = x + padL + turnColW + 8.0f * sc;
        float pillsMaxRight = x + w - padR - statsReserve - 6.0f * sc;
        float pillH = 28.0f * sc;
        float pillY = cy - pillH * 0.5f;
        float pillGap = 5.0f * sc;

        int totalActions = Math.min(row.pills.size(), row.steps.size());
        if (totalActions == 0) {
            String emptyText = "直接结束回合";
            float ew = Math.min(pillsMaxRight - pillsX, measureText(FontHelper.tipBodyFont, emptyText, 0.72f) + 18.0f * sc);
            if (ew > 24.0f * sc) {
                SolverUiTokens.drawRoundedBox(sb, pillsX, pillY, ew, pillH,
                        SolverUiTokens.surfaceRaised(), SolverUiTokens.borderSubtle(), 4);
                drawCentered(sb, FontHelper.tipBodyFont, emptyText, pillsX + ew * 0.5f, cy,
                        SolverUiTokens.textMuted(), 0.72f);
            }
            return;
        }

        float cursorX = pillsX;
        float overflowReserve = 40.0f * sc;
        float pillScale = 0.72f;

        for (int i = 0; i < totalActions; i++) {
            String label = row.pills.get(i);
            int step = row.steps.get(i);
            float textW = measureText(FontHelper.tipBodyFont, label, pillScale);
            float pillW = textW + 18.0f * sc;
            float avail = pillsMaxRight - cursorX;

            boolean needOverflowAfter = (i < totalActions - 1) && (pillW + pillGap + overflowReserve > avail);
            if (pillW > avail || needOverflowAfter) {
                if (i == 0 && avail > 44.0f * sc) {
                    float clippedW = avail - (totalActions > 1 ? overflowReserve : 0.0f);
                    if (clippedW >= 44.0f * sc) {
                        drawActionPill(sb, cursorX, pillY, clippedW, pillH, sc,
                                fitText(FontHelper.tipBodyFont, label, clippedW - 16.0f * sc, pillScale),
                                step, currentStep, pillScale);
                        pillBoxes.add(new float[]{cursorX, pillY, clippedW, pillH, step});
                        cursorX += clippedW + pillGap;
                        if (totalActions > 1) {
                            drawOverflowPill(sb, cursorX, pillY, Math.max(30.0f * sc, pillsMaxRight - cursorX),
                                    pillH, totalActions - 1);
                        }
                        break;
                    }
                }
                int remaining = totalActions - i;
                float ovW = Math.min(Math.max(32.0f * sc, pillsMaxRight - cursorX), 42.0f * sc);
                if (ovW >= 24.0f * sc) {
                    drawOverflowPill(sb, cursorX, pillY, ovW, pillH, remaining);
                }
                break;
            }

            drawActionPill(sb, cursorX, pillY, pillW, pillH, sc, label, step, currentStep, pillScale);
            pillBoxes.add(new float[]{cursorX, pillY, pillW, pillH, step});
            cursorX += pillW + pillGap;
        }
    }

    private static void drawActionPill(SpriteBatch sb, float x, float y, float w, float h, float sc,
                                       String text, int step, int currentStep, float scaleMul) {
        boolean done = step < currentStep;
        boolean isCurrent = step == currentStep;
        boolean hov = mouseIn(x, y, w, h);

        Color barColor = SolverUiTokens.pillBarColor(text, isCurrent, done);
        Color pillBg;
        Color pillBorder;
        Color textColor;
        if (isCurrent) {
            pillBg = hov ? SolverUiTokens.accentHover() : SolverUiTokens.withAlpha(SolverUiTokens.accent(), 0.28f);
            pillBorder = SolverUiTokens.accent();
            textColor = SolverUiTokens.textPrimary();
        } else if (done) {
            pillBg = SolverUiTokens.surface();
            pillBorder = SolverUiTokens.borderSubtle();
            textColor = SolverUiTokens.textMuted();
        } else {
            pillBg = hov ? SolverUiTokens.surfaceHover() : SolverUiTokens.surfaceHover();
            pillBorder = hov ? SolverUiTokens.accent() : SolverUiTokens.border();
            textColor = SolverUiTokens.textPrimary();
        }

        SolverUiTokens.drawRoundedBox(sb, x, y, w, h, pillBg, pillBorder, 4);
        SolverUiTokens.drawRect(sb, x + 2.0f * sc, y + 4.0f * sc, 3.0f * sc, h - 8.0f * sc, barColor);
        drawLeft(sb, FontHelper.tipBodyFont, text, x + 9.0f * sc, y + h * 0.5f, textColor, scaleMul);
    }

    private static void drawOverflowPill(SpriteBatch sb, float x, float y, float w, float h, int remaining) {
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h,
                SolverUiTokens.surfaceRaised(), SolverUiTokens.border(), 4);
        drawCentered(sb, FontHelper.tipBodyFont, "+" + remaining, x + w * 0.5f, y + h * 0.5f,
                SolverUiTokens.textSecondary(), 0.72f);
    }

    private static void renderFooterActionBar(SpriteBatch sb, float x, float topY, float w,
                                              float actionRowH, float metaRowH, float budgetRowH, float sc,
                                              Solver.Result plan, boolean searching, List<RouteRow> rows) {
        float btnH = 32.0f * sc;
        float btnY = topY - actionRowH + (actionRowH - btnH) * 0.5f;
        float btnGap = 8.0f * sc;
        float cursorX = x;

        boolean autoPlay = sts1solver.Gameplay.autopilot();
        boolean autoArmed = sts1solver.Gameplay.autoplayArmed();

        // 0: [全自动：关/开]
        float autoW = 128.0f * sc;
        String autoLbl = autoPlay ? "全自动：开" : (autoArmed ? "全自动：待命" : "全自动：关");
        drawButton(sb, "toggle_auto", 0, true, cursorX, btnY, autoW, btnH, autoLbl,
                autoPlay ? SolverUiTokens.positive()
                        : (autoArmed ? SolverUiTokens.warning() : SolverUiTokens.surfaceRaised()),
                autoPlay ? SolverUiTokens.positiveHover() : SolverUiTokens.surfaceHover(),
                autoPlay ? SolverUiTokens.success()
                        : (autoArmed ? SolverUiTokens.warning() : SolverUiTokens.border()),
                (autoPlay || autoArmed) ? SolverUiTokens.textOnFilled() : SolverUiTokens.textPrimary(),
                0.78f, 6);
        cursorX += autoW + btnGap;

        // 1: [执行本回合]（主操作按钮，accent 实心蓝）
        boolean canExec = solverEnabled && !rows.isEmpty();
        float execW = 112.0f * sc;
        drawButton(sb, "execute_turn", 0, canExec, cursorX, btnY, execW, btnH, "执行本回合",
                canExec ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                canExec ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceRaised(),
                canExec ? SolverUiTokens.accent() : SolverUiTokens.borderSubtle(),
                canExec ? SolverUiTokens.textOnFilled() : SolverUiTokens.textMuted(),
                0.78f, 6);
        cursorX += execW + btnGap;

        // 2: [重新计算] / [停止计算]
        float recomputeW = 98.0f * sc;
        drawButton(sb, "recompute", 0, true, cursorX, btnY, recomputeW, btnH,
                searching ? "停止计算" : "重新计算",
                searching ? SolverUiTokens.dangerDark() : SolverUiTokens.surfaceRaised(),
                searching ? SolverUiTokens.danger() : SolverUiTokens.surfaceHover(),
                searching ? SolverUiTokens.danger() : SolverUiTokens.border(),
                searching ? SolverUiTokens.textOnFilled() : SolverUiTokens.textPrimary(),
                0.78f, 6);

        // 右侧：「自动开启全自动」+ 38×20 iOS 拨动开关（1:1 对齐我们 SolverPanelUI）
        if (!collapsed) {
            float switchW = 38.0f * sc;
            float switchH = 20.0f * sc;
            float switchX = x + w - switchW;
            float switchY = btnY + (btnH - switchH) * 0.5f;
            String toggleLabel = "自动开启全自动";
            float labelW = measureText(FontHelper.tipBodyFont, toggleLabel, 0.74f);
            float labelX = switchX - 8.0f * sc - labelW;
            float hitX = labelX - 4.0f * sc;
            float hitW = labelW + 12.0f * sc + switchW;
            boolean togHov = mouseIn(hitX, btnY, hitW, btnH);

            drawLeft(sb, FontHelper.tipBodyFont, toggleLabel, labelX, btnY + btnH * 0.5f,
                    autoStartFullAuto ? SolverUiTokens.textPrimary() : SolverUiTokens.textSecondary(), 0.74f);
            SolverUiTokens.drawToggleSwitch(sb, switchX, switchY, switchW, switchH, autoStartFullAuto, togHov);
            hotButtons.add(new HotRect(hitX, btnY, hitW, btnH, "toggle_auto_start", 0, true));
        }

        // 第二行：薄圆角引擎进度/置信条 + 节点/耗时 + 右侧 Ctrl+F9 隐藏
        if (!collapsed) {
            float metaTop = topY - actionRowH - 6.0f * sc;
            float metaCy = metaTop - metaRowH * 0.5f;

            float barW = 72.0f * sc;
            float barH = 6.0f * sc;
            float barY = metaCy - barH * 0.5f;
            Color barColor = searching ? SolverUiTokens.accent()
                    : (plan != null && plan.win ? SolverUiTokens.success()
                    : (plan != null ? SolverUiTokens.warning() : SolverUiTokens.border()));
            SolverUiTokens.drawRoundedBox(sb, x, barY, barW, barH,
                    SolverUiTokens.surfaceRaised(), SolverUiTokens.borderSubtle(), 4);
            if (plan != null || searching) {
                float fillW = searching ? barW * 0.55f : barW;
                SolverUiTokens.drawRoundedBox(sb, x, barY, fillW, barH, barColor, null, 4);
            }

            String metaText;
            if (plan != null) {
                metaText = "真引擎镜像 100% · " + plan.nodes + " 节点 · "
                        + formatSecBudget() + "/" + formatNodeBudget() + " · " + plan.millis + "ms";
            } else if (searching) {
                metaText = "真引擎镜像求解中 · 预算 " + formatSecBudget() + " / " + formatNodeBudget();
            } else {
                metaText = "真引擎镜像 · 预算 " + formatSecBudget() + " / " + formatNodeBudget() + " · 等待求解";
            }

            String hint = "Ctrl+F9 隐藏";
            float hintW = measureText(FontHelper.tipBodyFont, hint, 0.70f);
            float metaX = x + barW + 10.0f * sc;
            float metaMaxW = Math.max(40.0f * sc, x + w - hintW - 14.0f * sc - metaX);
            drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, metaText, metaMaxW, 0.70f),
                    metaX, metaCy, SolverUiTokens.textMuted(), 0.70f);
            drawRight(sb, FontHelper.tipBodyFont, hint, x + w, metaCy, SolverUiTokens.textMuted(), 0.70f);

            // 底部固定声明
            float budgetCy = metaTop - metaRowH - 2.0f * sc - budgetRowH * 0.5f;
            String budgetLine = Budget.seconds() <= 0
                    ? "真引擎镜像模拟（不限时深搜，可随时点「停止计算」采纳当前最优）"
                    : "预算内最佳路线（真引擎镜像模拟，≤" + Budget.seconds() + " 秒，不承诺全局最优）";
            drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, budgetLine, w, 0.64f),
                    x, budgetCy, SolverUiTokens.textMuted(), 0.64f);
        }
    }

    private static void renderSettingsPanel(SpriteBatch sb, float x, float topY, float w, float h, float sc) {
        float bottomY = topY - h;
        SolverUiTokens.drawRoundedBox(sb, x, bottomY, w, h,
                SolverUiTokens.surface(), SolverUiTokens.borderSubtle(), 6);

        float pad = 14.0f * sc;
        float rowH = 34.0f * sc;
        float rowGap = 5.0f * sc;
        float rowTop = topY - 12.0f * sc;
        float labelX = x + pad;
        float rightX = x + w - pad;
        float btnH = 26.0f * sc;
        float optGap = 6.0f * sc;

        // 0. 求解引擎模式（Gen-3 多核混合 / 单核混合 / 纯真引擎）
        float cy0 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "求解引擎模式", labelX, cy0, SolverUiTokens.textPrimary(), 0.78f);
        boolean hybridOn = sts1solver.Gameplay.hybridMode();
        drawButton(sb, "toggle_hybrid", 0, true, rightX - 182.0f * sc, cy0 - btnH * 0.5f, 182.0f * sc, btnH,
                sts1solver.Gameplay.engineModeLabel(),
                hybridOn ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                hybridOn ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                hybridOn ? SolverUiTokens.accent() : SolverUiTokens.border(),
                hybridOn ? SolverUiTokens.textOnFilled() : SolverUiTokens.textPrimary(), 0.72f, 4);
        rowTop -= (rowH + rowGap);

        // 1. 搜索时间预算
        float cy1 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "搜索时间上限", labelX, cy1, SolverUiTokens.textPrimary(), 0.78f);
        drawButton(sb, "cycle_seconds", 0, true, rightX - 134.0f * sc, cy1 - btnH * 0.5f, 134.0f * sc, btnH,
                formatSecBudget() + "（点击切换）",
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textPrimary(), 0.73f, 4);
        rowTop -= (rowH + rowGap);

        // 2. 搜索节点上限
        float cy2 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "搜索节点上限", labelX, cy2, SolverUiTokens.textPrimary(), 0.78f);
        drawButton(sb, "cycle_nodes", 0, true, rightX - 134.0f * sc, cy2 - btnH * 0.5f, 134.0f * sc, btnH,
                formatNodeBudget() + "（点击切换）",
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textPrimary(), 0.73f, 4);
        rowTop -= (rowH + rowGap);

        // 3. 自动出牌节奏
        float cy3 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "自动出牌节奏", labelX, cy3, SolverUiTokens.textPrimary(), 0.78f);
        drawButton(sb, "cycle_pace", 0, true, rightX - 120.0f * sc, cy3 - btnH * 0.5f, 120.0f * sc, btnH,
                AutoPace.label(),
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textPrimary(), 0.73f, 4);
        rowTop -= (rowH + rowGap);

        // 4. 局外收益评分
        float cy4 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "局外收益评分（金币/上限/升级）", labelX, cy4, SolverUiTokens.textPrimary(), 0.78f);
        boolean growthOn = GrowthBook.countingLabel().contains("计") && !GrowthBook.countingLabel().contains("不计");
        drawButton(sb, "toggle_growth", 0, true, rightX - 120.0f * sc, cy4 - btnH * 0.5f, 120.0f * sc, btnH,
                GrowthBook.countingLabel(),
                growthOn ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                growthOn ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                growthOn ? SolverUiTokens.accent() : SolverUiTokens.border(),
                growthOn ? SolverUiTokens.textOnFilled() : SolverUiTokens.textSecondary(), 0.73f, 4);
        rowTop -= (rowH + rowGap);

        // 5. 界面主题
        float cy5 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "界面主题", labelX, cy5, SolverUiTokens.textPrimary(), 0.78f);
        float themeW = 84.0f * sc;
        boolean isLight = SolverUiTokens.isLightTheme();
        drawButton(sb, "theme_light", 0, true, rightX - themeW, cy5 - btnH * 0.5f, themeW, btnH, "浅色主题",
                isLight ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                isLight ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                isLight ? SolverUiTokens.accent() : SolverUiTokens.border(),
                isLight ? SolverUiTokens.textOnFilled() : SolverUiTokens.textSecondary(), 0.74f, 4);
        drawButton(sb, "theme_dark", 0, true, rightX - themeW * 2.0f - optGap, cy5 - btnH * 0.5f, themeW, btnH, "深色主题",
                !isLight ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                !isLight ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                !isLight ? SolverUiTokens.accent() : SolverUiTokens.border(),
                !isLight ? SolverUiTokens.textOnFilled() : SolverUiTokens.textSecondary(), 0.74f, 4);
        rowTop -= (rowH + rowGap);

        // 6. 面板透明度
        float cy6 = rowTop - rowH * 0.5f;
        drawLeft(sb, FontHelper.tipBodyFont, "面板透明度", labelX, cy6, SolverUiTokens.textPrimary(), 0.78f);
        float optW = 64.0f * sc;
        float cursor = rightX;
        for (int i = OPACITY_OPTIONS.length - 1; i >= 0; i--) {
            cursor -= optW;
            boolean active = Math.abs(SolverUiTokens.getOpacity() - OPACITY_OPTIONS[i]) < 0.04f;
            int pct = Math.round(OPACITY_OPTIONS[i] * 100.0f);
            drawButton(sb, "opacity", pct, true, cursor, cy6 - btnH * 0.5f, optW, btnH, pct + "%",
                    active ? SolverUiTokens.accent() : SolverUiTokens.surfaceRaised(),
                    active ? SolverUiTokens.accentHover() : SolverUiTokens.surfaceHover(),
                    active ? SolverUiTokens.accent() : SolverUiTokens.border(),
                    active ? SolverUiTokens.textOnFilled() : SolverUiTokens.textSecondary(), 0.74f, 4);
            cursor -= optGap;
        }
        rowTop -= (rowH + rowGap + 4.0f * sc);

        // 底部分隔线 + 重置 / 导出报告 / 返回路线
        SolverUiTokens.drawRect(sb, labelX, rowTop, w - pad * 2.0f, 1.0f, SolverUiTokens.borderSubtle());
        float actionBtnH = 30.0f * sc;
        float actionBtnY = bottomY + 12.0f * sc;
        drawButton(sb, "reset_layout", 0, true, labelX, actionBtnY, 134.0f * sc, actionBtnH, "重置位置与大小",
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.76f, 6);
        drawButton(sb, "export_report", 0, true, labelX + 142.0f * sc, actionBtnY, 96.0f * sc, actionBtnH, "导出报告",
                SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.76f, 6);
        drawButton(sb, "settings_toggle", 0, true, rightX - 96.0f * sc, actionBtnY, 96.0f * sc, actionBtnH, "返回路线",
                SolverUiTokens.accent(), SolverUiTokens.accentHover(),
                SolverUiTokens.accent(), SolverUiTokens.textOnFilled(), 0.78f, 6);
    }

    private static void renderPotionStrategyPanel(SpriteBatch sb, float sc, List<AbstractPotion> belt) {
        float sideW = 296.0f * sc;
        float pad = 12.0f * sc;
        float gap = 8.0f * sc;
        float headerH = 28.0f * sc;
        float presetRowH = 26.0f * sc;
        float presetGap = 6.0f * sc;
        float slotH = 42.0f * sc;
        float slotGap = 6.0f * sc;

        int slotCount = Math.min(MAX_POTION_SLOTS, belt.size());
        float slotsH = slotCount > 0 ? (slotCount * slotH + (slotCount - 1) * slotGap) : 38.0f * sc;
        float sideH = pad + headerH + 6.0f * sc + 1.0f + gap
                + presetRowH * 2.0f + presetGap + gap + slotsH + pad;

        float sideX = panelX + lastPanelWidth + 10.0f * sc;
        if (sideX + sideW > Settings.WIDTH - 12.0f * sc) {
            sideX = Math.max(12.0f * sc, panelX - sideW - 10.0f * sc);
        }
        float sideTop = Math.min(Settings.HEIGHT - 12.0f * sc, panelTop);
        float sideBottom = Math.max(12.0f * sc, sideTop - sideH);
        sideTop = sideBottom + sideH;
        potionPanelRect = new float[]{sideX, sideBottom, sideW, sideH};

        SolverUiTokens.drawShadow(sb, sideX, sideBottom, sideW, sideH, 8.0f * sc);
        SolverUiTokens.drawRoundedBox(sb, sideX, sideBottom, sideW, sideH,
                SolverUiTokens.background(), SolverUiTokens.border(), 6);

        float innerX = sideX + pad;
        float innerW = sideW - pad * 2.0f;
        float cursorTop = sideTop - pad;

        // 标题行
        float hCy = cursorTop - headerH * 0.5f;
        drawLeft(sb, FontHelper.tipHeaderFont, "药水策略", innerX, hCy, SolverUiTokens.textPrimary(), 0.80f);
        float closeW = 54.0f * sc;
        float closeH = 22.0f * sc;
        drawPotionButton(sb, "potion_close", 0, true, innerX + innerW - closeW, hCy - closeH * 0.5f, closeW, closeH,
                "收起", SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                SolverUiTokens.border(), SolverUiTokens.textSecondary(), 0.72f, 4);
        cursorTop -= (headerH + 6.0f * sc);

        SolverUiTokens.drawRect(sb, innerX, cursorTop - 1.0f, innerW, 1.0f, SolverUiTokens.borderSubtle());
        cursorTop -= (1.0f + gap);

        // 2×2 预设按钮网格
        float cellW = (innerW - presetGap) * 0.5f;
        String[] presetLabels = { "全部智能", "全部保护", "全部强制", "仅用已强制" };
        for (int i = 0; i < 4; i++) {
            int row = i / 2;
            int col = i % 2;
            float bx = innerX + col * (cellW + presetGap);
            float by = cursorTop - (row + 1) * presetRowH - row * presetGap;
            drawPotionButton(sb, "potion_preset", i, true, bx, by, cellW, presetRowH,
                    presetLabels[i],
                    SolverUiTokens.surfaceRaised(), SolverUiTokens.surfaceHover(),
                    SolverUiTokens.border(), SolverUiTokens.textPrimary(), 0.73f, 4);
        }
        cursorTop -= (presetRowH * 2.0f + presetGap + gap);

        if (slotCount == 0) {
            SolverUiTokens.drawRoundedBox(sb, innerX, cursorTop - 38.0f * sc, innerW, 38.0f * sc,
                    SolverUiTokens.surface(), SolverUiTokens.borderSubtle(), 6);
            drawCentered(sb, FontHelper.tipBodyFont, "当前没有药水槽",
                    innerX + innerW * 0.5f, cursorTop - 19.0f * sc, SolverUiTokens.textMuted(), 0.74f);
            return;
        }

        for (int i = 0; i < slotCount; i++) {
            AbstractPotion p = belt.get(i);
            float sy = cursorTop - slotH;
            SolverUiTokens.drawRoundedBox(sb, innerX, sy, innerW, slotH,
                    SolverUiTokens.surface(), SolverUiTokens.borderSubtle(), 6);

            boolean isEmpty = (p == null || p instanceof PotionSlot);
            boolean usable = !isEmpty && PotionBook.usable(p);
            String name = isEmpty ? "空槽" : (p.name != null && !p.name.isEmpty() ? p.name : p.ID);
            String sub = isEmpty ? "未持有药水"
                    : (!usable ? "本回合不可用" : ("价值 " + PotionBook.valueHp(p) + " HP · 点击切换"));

            float btnW = 94.0f * sc;
            float btnH = 26.0f * sc;
            float btnX = innerX + innerW - 8.0f * sc - btnW;
            float btnY = sy + (slotH - btnH) * 0.5f;
            float textMaxW = Math.max(40.0f * sc, btnX - (innerX + 10.0f * sc) - 6.0f * sc);

            drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, name, textMaxW, 0.74f),
                    innerX + 10.0f * sc, sy + slotH * 0.67f,
                    usable ? SolverUiTokens.textPrimary() : SolverUiTokens.textMuted(), 0.74f);
            drawLeft(sb, FontHelper.tipBodyFont, fitText(FontHelper.tipBodyFont, sub, textMaxW, 0.64f),
                    innerX + 10.0f * sc, sy + slotH * 0.28f, SolverUiTokens.textMuted(), 0.64f);

            if (!isEmpty) {
                PotionPolicy.Mode mode = PotionPolicy.modeFor(i, p.ID);
                Color dFill, dBorder, dText;
                String dLabel;
                if (mode == PotionPolicy.Mode.DISABLED) {
                    dFill = SolverUiTokens.withAlpha(SolverUiTokens.danger(), 0.18f);
                    dBorder = SolverUiTokens.danger();
                    dText = SolverUiTokens.danger();
                    dLabel = "保护禁用";
                } else if (mode == PotionPolicy.Mode.FORCE) {
                    dFill = SolverUiTokens.withAlpha(SolverUiTokens.positive(), 0.24f);
                    dBorder = SolverUiTokens.success();
                    dText = SolverUiTokens.success();
                    dLabel = "强制使用";
                } else {
                    dFill = SolverUiTokens.surfaceRaised();
                    dBorder = SolverUiTokens.border();
                    dText = SolverUiTokens.textSecondary();
                    dLabel = "智能决策";
                }
                drawPotionButton(sb, "potion_slot", i, true, btnX, btnY, btnW, btnH,
                        dLabel, dFill, SolverUiTokens.surfaceHover(), dBorder, dText, 0.70f, 4);
            } else {
                SolverUiTokens.drawRoundedBox(sb, btnX, btnY, btnW, btnH,
                        SolverUiTokens.surfaceRaised(), SolverUiTokens.borderSubtle(), 4);
                drawCentered(sb, FontHelper.tipBodyFont, "空槽",
                        btnX + btnW * 0.5f, btnY + btnH * 0.5f, SolverUiTokens.textMuted(), 0.70f);
            }
            cursorTop -= (slotH + slotGap);
        }
    }

    // =========================================================================
    // 字体测量 / 对齐 / 按钮绘制（完全复刻我们 SolverPanelUI 的实现）
    // =========================================================================

    private static void drawButton(SpriteBatch sb, String id, int arg, boolean enabled,
                                   float x, float y, float w, float h,
                                   String label, Color fill, Color hoverFill, Color border,
                                   Color textColor, float scaleMul, int radius) {
        boolean hov = enabled && mouseIn(x, y, w, h);
        Color bg = hov && hoverFill != null ? hoverFill : fill;
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h, bg, border, radius);
        String fitted = fitText(FontHelper.tipBodyFont, label, w - 10.0f * Settings.scale, scaleMul);
        drawCentered(sb, FontHelper.tipBodyFont, fitted, x + w * 0.5f, y + h * 0.5f, textColor, scaleMul);
        hotButtons.add(new HotRect(x, y, w, h, id, arg, enabled));
    }

    private static void drawPotionButton(SpriteBatch sb, String id, int arg, boolean enabled,
                                         float x, float y, float w, float h,
                                         String label, Color fill, Color hoverFill, Color border,
                                         Color textColor, float scaleMul, int radius) {
        boolean hov = enabled && mouseIn(x, y, w, h);
        Color bg = hov && hoverFill != null ? hoverFill : fill;
        SolverUiTokens.drawRoundedBox(sb, x, y, w, h, bg, border, radius);
        String fitted = fitText(FontHelper.tipBodyFont, label, w - 10.0f * Settings.scale, scaleMul);
        drawCentered(sb, FontHelper.tipBodyFont, fitted, x + w * 0.5f, y + h * 0.5f, textColor, scaleMul);
        potionButtons.add(new HotRect(x, y, w, h, id, arg, enabled));
    }

    private static float measureText(BitmapFont font, String text, float scaleMul) {
        if (font == null || text == null || text.isEmpty()) {
            return 0.0f;
        }
        float prevX = font.getData().scaleX;
        float prevY = font.getData().scaleY;
        try {
            font.getData().setScale(prevX * scaleMul, prevY * scaleMul);
            TEXT_LAYOUT.setText(font, text);
            return TEXT_LAYOUT.width;
        } finally {
            font.getData().setScale(prevX, prevY);
        }
    }

    private static void drawLeft(SpriteBatch sb, BitmapFont font, String text,
                                 float x, float centerY, Color color, float scaleMul) {
        if (font == null || text == null || text.isEmpty()) {
            return;
        }
        float prevX = font.getData().scaleX;
        float prevY = font.getData().scaleY;
        try {
            font.getData().setScale(prevX * scaleMul, prevY * scaleMul);
            FontHelper.renderFontLeft(sb, font, text, x, centerY, color);
        } finally {
            font.getData().setScale(prevX, prevY);
        }
    }

    private static void drawRight(SpriteBatch sb, BitmapFont font, String text,
                                  float rightX, float centerY, Color color, float scaleMul) {
        if (font == null || text == null || text.isEmpty()) {
            return;
        }
        float prevX = font.getData().scaleX;
        float prevY = font.getData().scaleY;
        try {
            font.getData().setScale(prevX * scaleMul, prevY * scaleMul);
            FontHelper.renderFontRightAligned(sb, font, text, rightX, centerY, color);
        } finally {
            font.getData().setScale(prevX, prevY);
        }
    }

    private static void drawCentered(SpriteBatch sb, BitmapFont font, String text,
                                     float centerX, float centerY, Color color, float scaleMul) {
        if (font == null || text == null || text.isEmpty()) {
            return;
        }
        float prevX = font.getData().scaleX;
        float prevY = font.getData().scaleY;
        try {
            font.getData().setScale(prevX * scaleMul, prevY * scaleMul);
            FontHelper.renderFontCentered(sb, font, text, centerX, centerY, color);
        } finally {
            font.getData().setScale(prevX, prevY);
        }
    }

    private static String fitText(BitmapFont font, String text, float maxWidth, float scaleMul) {
        if (text == null || text.isEmpty() || maxWidth <= 8.0f) {
            return "";
        }
        if (measureText(font, text, scaleMul) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (measureText(font, text.substring(0, mid) + ellipsis, scaleMul) <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo > 0 ? text.substring(0, lo) + ellipsis : ellipsis;
    }

    private static String formatSecBudget() {
        int s = Budget.seconds();
        return s <= 0 ? "不限" : (s + " 秒");
    }

    private static String formatNodeBudget() {
        int n = Budget.nodes();
        return n <= 0 ? "不限" : ((n / 1000) + "k 节点");
    }

    private static int findRowForStep(List<RouteRow> rows, int step) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).firstStepAtOrAfter(step) >= 0) {
                return i;
            }
        }
        return 0;
    }

    private static int countUsablePotions(List<AbstractPotion> belt) {
        int c = 0;
        for (int i = 0; i < belt.size(); i++) {
            AbstractPotion p = belt.get(i);
            if (p != null && !(p instanceof PotionSlot) && PotionBook.usable(p)) {
                c++;
            }
        }
        return c;
    }

    private static int countNonSmartPotions(List<AbstractPotion> belt) {
        int c = 0;
        for (int i = 0; i < belt.size(); i++) {
            AbstractPotion p = belt.get(i);
            if (p != null && !(p instanceof PotionSlot)) {
                if (PotionPolicy.modeFor(i, p.ID) != PotionPolicy.Mode.SMART) {
                    c++;
                }
            }
        }
        return c;
    }

    private static void clampPosition() {
        float sc = Settings.scale;
        float margin = 12.0f * sc;
        float maxX = Math.max(margin, Settings.WIDTH - lastPanelWidth - margin);
        if (panelX < margin) panelX = margin;
        if (panelX > maxX) panelX = maxX;
        float minTop = Math.min(Settings.HEIGHT - margin, lastPanelHeight + margin);
        float maxTop = Settings.HEIGHT - margin;
        if (panelTop < minTop) panelTop = minTop;
        if (panelTop > maxTop) panelTop = maxTop;
    }

    private static boolean demoActive() {
        return System.currentTimeMillis() < Hud.demoUntil;
    }

    private static boolean mouseIn(float x, float y, float w, float h) {
        float mx = InputHelper.mX;
        float my = InputHelper.mY;
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private static boolean inside(float[] rect, float mx, float my) {
        return rect != null && mx >= rect[0] && mx <= rect[0] + rect[2]
                && my >= rect[1] && my <= rect[1] + rect[3];
    }

    private static void drawCursorRing(SpriteBatch sb) {
        if (ImageMaster.WHITE_SQUARE_IMG == null) {
            return;
        }
        boolean started = false;
        Color old = new Color(sb.getColor());
        try {
            if (!sb.isDrawing()) {
                sb.begin();
                started = true;
            }
            float scale = Settings.scale;
            float size = 3.0f * scale;
            float gap = 9.0f * scale;
            sb.setColor(1.0f, 0.95f, 0.35f, 0.95f);
            for (int i = 0; i < 8; i++) {
                double a = Math.PI * 2.0 * i / 8.0;
                float px = InputHelper.mX + (float) Math.cos(a) * gap;
                float py = InputHelper.mY + (float) Math.sin(a) * gap;
                sb.draw(ImageMaster.WHITE_SQUARE_IMG, px - size * 0.5f, py - size * 0.5f, size, size);
            }
        } catch (Throwable ignored) {
        } finally {
            sb.setColor(old);
            if (started) {
                sb.end();
            }
        }
    }
}
