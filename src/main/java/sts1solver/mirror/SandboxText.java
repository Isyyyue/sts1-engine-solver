package sts1solver.mirror;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.evacipated.cardcrawl.modthespire.lib.SpirePatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePrefixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireRawPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireReturn;
import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.helpers.FontHelper;
import javassist.CtBehavior;

/**
 * Gen-3 无头后台 Worker 文本与字体全局防竞态拦截：
 *
 * <p>在主渲染线程中所有方法原样透传零影响；
 * 在后台多核隔离 Worker 线程（{@code headlessWorker == true} 或线程名以 {@code sts1-gen3-engine-worker-} 开头）中，
 * 拦截所有与战斗规则完全无关的文本测量、卡牌标题/描述重排、{@code GlyphLayout.setText} 与 {@code BitmapFontData.setScale}，
 * 彻底杜绝后台线程与主渲染线程并发访问 libGDX 非线程安全 {@code Pools / GlyphRun / FloatArray / BitmapFontData} 导致的崩溃。
 */
public final class SandboxText {

    private static final String WORKER_THREAD_PREFIX = "sts1-gen3-engine-worker-";
    private static volatile boolean headlessWorker;

    private SandboxText() {
    }

    public static void setHeadlessWorker(boolean on) {
        headlessWorker = on;
    }

    public static boolean isHeadlessWorker() {
        return headlessWorker;
    }

    public static boolean onWorkerThread() {
        String name = Thread.currentThread().getName();
        return name != null && name.startsWith(WORKER_THREAD_PREFIX);
    }

    @SpirePatch(clz = FontHelper.class, method = "getSmartWidth",
            paramtypez = {BitmapFont.class, String.class, float.class, float.class})
    public static final class SmartWidth4Patch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font, String msg, float lineWidth, float lineSpacing) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(100.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = FontHelper.class, method = "getSmartWidth",
            paramtypez = {BitmapFont.class, String.class, float.class, float.class, float.class})
    public static final class SmartWidth5Patch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font, String msg, float lineWidth, float lineSpacing, float scale) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(100.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = FontHelper.class, method = "getSmartHeight",
            paramtypez = {BitmapFont.class, String.class, float.class, float.class})
    public static final class SmartHeightPatch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font, String msg, float lineWidth, float lineSpacing) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(24.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = FontHelper.class, method = "getWidth",
            paramtypez = {BitmapFont.class, String.class, float.class})
    public static final class FontWidthPatch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font, String msg, float scale) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(100.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = FontHelper.class, method = "getHeight",
            paramtypez = {BitmapFont.class, String.class, float.class})
    public static final class FontHeight3Patch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font, String msg, float scale) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(24.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = FontHelper.class, method = "getHeight",
            paramtypez = {BitmapFont.class})
    public static final class FontHeight1Patch {
        @SpirePrefixPatch
        public static SpireReturn<Float> prefix(BitmapFont font) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(Float.valueOf(24.0f));
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = AbstractCard.class, method = "initializeTitle", paramtypez = {})
    public static final class CardTitlePatch {
        @SpirePrefixPatch
        public static SpireReturn<Void> prefix(AbstractCard __instance) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(null);
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = AbstractCard.class, method = "initializeDescription", paramtypez = {})
    public static final class CardDescPatch {
        @SpirePrefixPatch
        public static SpireReturn<Void> prefix(AbstractCard __instance) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(null);
            }
            return SpireReturn.Continue();
        }
    }

    @SpirePatch(clz = AbstractCard.class, method = "initializeDescriptionCN", paramtypez = {})
    public static final class CardDescCnPatch {
        @SpirePrefixPatch
        public static SpireReturn<Void> prefix(AbstractCard __instance) {
            if (headlessWorker || onWorkerThread()) {
                return SpireReturn.Return(null);
            }
            return SpireReturn.Continue();
        }
    }

    /**
     * 终极安全网：兜底拦截任何原版或 Mod 代码在后台 Worker 线程上调用 GlyphLayout.setText（防止并发破坏 Pools/GlyphRun）。
     * 使用 @SpireRawPatch 直接插入早退，完全不碰父 ClassLoader 的 SpireReturn.PLACEHOLDER 全局可变单例！
     */
    @SpirePatch(clz = GlyphLayout.class, method = "setText",
            paramtypez = {BitmapFont.class, CharSequence.class, int.class, int.class,
                    Color.class, float.class, int.class, boolean.class, String.class})
    public static final class GlyphLayoutSetTextPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { "
                    + "$0.width = 100.0f; $0.height = 24.0f; return; }");
        }
    }

    /**
     * 终极安全网：防止任何原版或 Mod 代码在后台 Worker 线程上篡改共享 BitmapFontData 的字号缩放。
     * 使用 @SpireRawPatch 直接早退，零 SpireReturn 竞争。
     */
    @SpirePatch(clz = BitmapFont.BitmapFontData.class, method = "setScale",
            paramtypez = {float.class, float.class})
    public static final class FontDataSetScalePatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = BitmapFont.BitmapFontData.class, method = "scale",
            paramtypez = {float.class})
    public static final class FontDataScalePatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }
}
