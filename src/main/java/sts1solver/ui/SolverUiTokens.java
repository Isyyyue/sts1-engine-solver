package sts1solver.ui;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.NinePatch;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.megacrit.cardcrawl.helpers.ImageMaster;

/**
 * CombatSolver STS2 风格视觉系统（用于 STS1 真引擎镜像求解器 UI）：
 * - 深色 / 浅色双主题色板 + 透明度控制
 * - Pixmap SDF 抗锯齿圆角 NinePatch（Radius 8/6/4/2 + 柔和外阴影 + 开关滑块）
 * - 右下角三斜线缩放手柄与动作胶囊语义色条
 */
public final class SolverUiTokens {

    private static boolean lightTheme = false;
    private static float panelOpacity = 0.98f;

    private static boolean texturesReady;
    private static NinePatch fillR2;
    private static NinePatch fillR4;
    private static NinePatch borderR4;
    private static NinePatch fillR6;
    private static NinePatch borderR6;
    private static NinePatch fillR8;
    private static NinePatch borderR8;
    private static Texture circleTex;
    private static NinePatch shadowPatch;

    private SolverUiTokens() {
    }

    public static boolean isLightTheme() {
        return lightTheme;
    }

    public static void setLightTheme(boolean light) {
        lightTheme = light;
    }

    public static float getOpacity() {
        return panelOpacity;
    }

    public static void setOpacity(float opacity) {
        panelOpacity = Math.max(0.45f, Math.min(1.0f, opacity));
    }

    // ---- 动态主题色板（对齐 STS2 CombatSolver Palette） ----

    static Color background()    { return pick(0x101216, 0.96f, 0xF3F3F3, 0.97f); }
    static Color surface()       { return pick(0x191C22, 0.98f, 0xFFFFFF, 0.99f); }
    static Color surfaceRaised() { return pick(0x23272F, 0.98f, 0xF7F9FB, 0.99f); }
    static Color surfaceHover()  { return pick(0x2B3039, 1.00f, 0xEAECEF, 1.00f); }
    static Color border()        { return pick(0x3A404A, 0.92f, 0xD0D5DD, 0.96f); }
    static Color borderSubtle()  { return pick(0x2A2F38, 0.85f, 0xE5E7EB, 0.92f); }

    static Color accent()        { return pick(0x5C9FC7, 1.00f, 0x0078D4, 1.00f); }
    static Color accentDark()    { return pick(0x3B6E8C, 0.95f, 0x005A9E, 0.95f); }
    static Color accentHover()   { return pick(0x73B4D8, 1.00f, 0x106EBE, 1.00f); }
    static Color positive()      { return pick(0x34764F, 1.00f, 0x107C10, 1.00f); }
    static Color positiveHover() { return pick(0x428D60, 1.00f, 0x0E6E0E, 1.00f); }
    static Color warning()       { return pick(0xD6A34C, 1.00f, 0x9D5D00, 1.00f); }
    static Color warningBg()     { return pick(0x292216, 0.96f, 0xFFF4CE, 0.98f); }
    static Color danger()        { return pick(0xE26666, 1.00f, 0xC42B1C, 1.00f); }
    static Color dangerDark()    { return pick(0x9E3A3A, 0.96f, 0xA4262C, 0.96f); }
    static Color success()       { return pick(0x69B77D, 1.00f, 0x0F7B0F, 1.00f); }

    static Color textPrimary()   { return pick(0xEEF1F6, 1.00f, 0x1B1B1B, 1.00f); }
    static Color textSecondary() { return pick(0xB8C0CC, 1.00f, 0x525866, 1.00f); }
    static Color textMuted()     { return pick(0x858F9F, 1.00f, 0x7A818E, 1.00f); }
    static Color textOnFilled()  { return new Color(1.0f, 1.0f, 1.0f, panelOpacity); }

    static Color kindAttack()    { return pick(0xD96363, 1.00f, 0xC42B1C, 1.00f); }
    static Color kindSkill()     { return pick(0x5B91D1, 1.00f, 0x0067C0, 1.00f); }
    static Color kindPower()     { return pick(0xD7A84F, 1.00f, 0x9D5D00, 1.00f); }
    static Color kindPotion()    { return pick(0x55B9A5, 1.00f, 0x00786C, 1.00f); }

    static Color shadowColor() {
        return new Color(0.0f, 0.0f, 0.0f, (lightTheme ? 0.14f : 0.42f) * panelOpacity);
    }

    static Color withAlpha(Color c, float alphaMult) {
        return new Color(c.r, c.g, c.b, c.a * alphaMult);
    }

    private static Color pick(int darkRgb, float darkA, int lightRgb, float lightA) {
        int rgb = lightTheme ? lightRgb : darkRgb;
        float a = (lightTheme ? lightA : darkA) * panelOpacity;
        return new Color(
                ((rgb >> 16) & 0xFF) / 255.0f,
                ((rgb >> 8) & 0xFF) / 255.0f,
                (rgb & 0xFF) / 255.0f,
                a);
    }

    /** 根据动作胶囊文案推导左侧色条语义色（药水青 / 结束灰 / 选牌金 / 攻击红 / 技能蓝）。 */
    static Color pillBarColor(String label, boolean isCurrent, boolean done) {
        if (isCurrent) {
            return warning();
        }
        if (done) {
            return border();
        }
        if (label == null || label.isEmpty()) {
            return kindSkill();
        }
        if (label.contains("结束回合")) {
            return textMuted();
        }
        if (label.startsWith("[") || label.contains("药水") || label.contains("特酿")
                || label.contains("精华") || label.contains("之油") || label.contains("铜液")
                || label.contains("果汁") || label.contains("幽灵") || label.contains("神酿")
                || label.contains("祝福") || label.contains("混沌")) {
            return kindPotion();
        }
        if (label.contains("选") || label.contains("形态") || label.contains("能力")
                || label.contains("撕裂") || label.contains("燃烧") || label.contains("壁垒")
                || label.contains("腐化") || label.contains("无惧") || label.contains("金属化")) {
            return kindPower();
        }
        if (label.contains("→") || label.contains("->") || label.contains("打击")
                || label.contains("痛击") || label.contains("斩") || label.contains("击")) {
            return kindAttack();
        }
        return kindSkill();
    }

    // ---- 抗锯齿圆角 NinePatch 纹理生成与绘制 ----

    private static void ensureTextures() {
        if (texturesReady) {
            return;
        }
        texturesReady = true;
        try {
            fillR2 = makeRoundedPatch(2, false);
            fillR4 = makeRoundedPatch(4, false);
            borderR4 = makeRoundedPatch(4, true);
            fillR6 = makeRoundedPatch(6, false);
            borderR6 = makeRoundedPatch(6, true);
            fillR8 = makeRoundedPatch(8, false);
            borderR8 = makeRoundedPatch(8, true);
            circleTex = makeCircleTexture(32);
            shadowPatch = makeShadowPatch(12);
        } catch (Throwable ignored) {
            // 离线无 GL 上下文时静默回退到纯矩形
        }
    }

    private static NinePatch makeRoundedPatch(int radius, boolean borderOnly) {
        int r = Math.max(2, radius);
        int size = r * 2 + 5;
        Pixmap pm = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        pm.setBlending(Pixmap.Blending.None);
        float half = (size - 1) / 2.0f;
        float boxHalf = half - r;
        for (int py = 0; py < size; py++) {
            for (int px = 0; px < size; px++) {
                float dx = Math.max(0.0f, Math.abs(px - half) - boxHalf);
                float dy = Math.max(0.0f, Math.abs(py - half) - boxHalf);
                float dist = (float) Math.sqrt(dx * dx + dy * dy) - r;
                float alpha;
                if (!borderOnly) {
                    alpha = clamp01(0.5f - dist);
                } else {
                    float outer = clamp01(0.5f - dist);
                    float inner = clamp01(-0.85f - dist);
                    alpha = Math.max(0.0f, outer - inner);
                }
                if (alpha > 0.004f) {
                    pm.setColor(1.0f, 1.0f, 1.0f, alpha);
                    pm.drawPixel(px, py);
                }
            }
        }
        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pm.dispose();
        int split = r + 1;
        return new NinePatch(tex, split, split, split, split);
    }

    private static NinePatch makeShadowPatch(int spread) {
        int size = spread * 2 + 5;
        Pixmap pm = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        pm.setBlending(Pixmap.Blending.None);
        float half = (size - 1) / 2.0f;
        float core = 2.0f;
        for (int py = 0; py < size; py++) {
            for (int px = 0; px < size; px++) {
                float dx = Math.max(0.0f, Math.abs(px - half) - core);
                float dy = Math.max(0.0f, Math.abs(py - half) - core);
                float dist = (float) Math.sqrt(dx * dx + dy * dy);
                float t = clamp01(1.0f - dist / spread);
                float alpha = t * t * 0.85f;
                if (alpha > 0.004f) {
                    pm.setColor(1.0f, 1.0f, 1.0f, alpha);
                    pm.drawPixel(px, py);
                }
            }
        }
        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pm.dispose();
        int split = spread + 1;
        return new NinePatch(tex, split, split, split, split);
    }

    private static Texture makeCircleTexture(int diameter) {
        Pixmap pm = new Pixmap(diameter, diameter, Pixmap.Format.RGBA8888);
        pm.setBlending(Pixmap.Blending.None);
        float center = (diameter - 1) * 0.5f;
        float r = center - 0.75f;
        for (int py = 0; py < diameter; py++) {
            for (int px = 0; px < diameter; px++) {
                float dx = px - center;
                float dy = py - center;
                float dist = (float) Math.sqrt(dx * dx + dy * dy) - r;
                float alpha = clamp01(0.5f - dist);
                if (alpha > 0.004f) {
                    pm.setColor(1.0f, 1.0f, 1.0f, alpha);
                    pm.drawPixel(px, py);
                }
            }
        }
        Texture tex = new Texture(pm);
        tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pm.dispose();
        return tex;
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }

    private static boolean patchFits(NinePatch patch, float w, float h) {
        return patch != null
                && w >= (patch.getLeftWidth() + patch.getRightWidth())
                && h >= (patch.getTopHeight() + patch.getBottomHeight());
    }

    static void drawShadow(SpriteBatch sb, float x, float y, float w, float h, float spread) {
        ensureTextures();
        if (shadowPatch == null) {
            return;
        }
        sb.setColor(shadowColor());
        shadowPatch.draw(sb, x - spread, y - spread - spread * 0.25f,
                w + spread * 2.0f, h + spread * 2.0f);
        sb.setColor(Color.WHITE);
    }

    static void drawRoundedBox(SpriteBatch sb, float x, float y, float w, float h,
                               Color fill, Color border, int radius) {
        ensureTextures();
        NinePatch fp;
        NinePatch bp;
        if (radius >= 8 && patchFits(fillR8, w, h)) {
            fp = fillR8;
            bp = borderR8;
        } else if (radius >= 6 && patchFits(fillR6, w, h)) {
            fp = fillR6;
            bp = borderR6;
        } else if (patchFits(fillR4, w, h)) {
            fp = fillR4;
            bp = borderR4;
        } else if (border == null && patchFits(fillR2, w, h)) {
            fp = fillR2;
            bp = null;
        } else {
            drawBox(sb, x, y, w, h, fill, border, 1.0f);
            return;
        }
        if (fill != null) {
            sb.setColor(fill);
            fp.draw(sb, x, y, w, h);
        }
        if (border != null && bp != null) {
            sb.setColor(border);
            bp.draw(sb, x, y, w, h);
        }
        sb.setColor(Color.WHITE);
    }

    static void drawToggleSwitch(SpriteBatch sb, float x, float y, float w, float h,
                                 boolean on, boolean hovered) {
        ensureTextures();
        Color track = on
                ? (hovered ? accentHover() : accent())
                : (hovered ? surfaceHover() : border());
        drawRoundedBox(sb, x, y, w, h, track, null, 8);
        float pad = Math.max(2.0f, h * 0.12f);
        float knob = Math.max(4.0f, h - pad * 2.0f);
        float kx = on ? (x + w - knob - pad) : (x + pad);
        float ky = y + pad;
        sb.setColor(Color.WHITE);
        if (circleTex != null) {
            sb.draw(circleTex, kx, ky, knob, knob);
        } else {
            drawRoundedBox(sb, kx, ky, knob, knob, Color.WHITE, null, 4);
        }
        sb.setColor(Color.WHITE);
    }

    static void drawResizeGrip(SpriteBatch sb, float rightX, float bottomY, float size, boolean hovered) {
        if (ImageMaster.WHITE_SQUARE_IMG == null) {
            return;
        }
        Color c = hovered ? accent() : withAlpha(textMuted(), 0.75f);
        sb.setColor(c);
        float step = size * 0.28f;
        for (int line = 0; line < 3; line++) {
            float span = (line + 1) * step;
            int dots = Math.max(3, (int) (span / 2.2f));
            for (int d = 0; d <= dots; d++) {
                float t = d / (float) dots;
                float px = rightX - 4.0f - span * (1.0f - t);
                float py = bottomY + 4.0f + span * t;
                sb.draw(ImageMaster.WHITE_SQUARE_IMG, px, py, 2.0f, 2.0f);
            }
        }
        sb.setColor(Color.WHITE);
    }

    static void drawBox(SpriteBatch sb, float x, float y, float w, float h,
                        Color fill, Color border, float borderPx) {
        if (ImageMaster.WHITE_SQUARE_IMG == null) {
            return;
        }
        if (fill != null) {
            sb.setColor(fill);
            sb.draw(ImageMaster.WHITE_SQUARE_IMG, x, y, w, h);
        }
        if (border != null && borderPx > 0.0f) {
            sb.setColor(border);
            sb.draw(ImageMaster.WHITE_SQUARE_IMG, x, y, w, borderPx);
            sb.draw(ImageMaster.WHITE_SQUARE_IMG, x, y + h - borderPx, w, borderPx);
            sb.draw(ImageMaster.WHITE_SQUARE_IMG, x, y, borderPx, h);
            sb.draw(ImageMaster.WHITE_SQUARE_IMG, x + w - borderPx, y, borderPx, h);
        }
        sb.setColor(Color.WHITE);
    }

    static void drawRect(SpriteBatch sb, float x, float y, float w, float h, Color color) {
        if (ImageMaster.WHITE_SQUARE_IMG == null || color == null) {
            return;
        }
        sb.setColor(color);
        sb.draw(ImageMaster.WHITE_SQUARE_IMG, x, y, w, h);
        sb.setColor(Color.WHITE);
    }
}
