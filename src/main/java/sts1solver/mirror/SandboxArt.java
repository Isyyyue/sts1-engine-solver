package sts1solver.mirror;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Array;
import com.esotericsoftware.spine.Animation;
import com.esotericsoftware.spine.AnimationState;
import com.esotericsoftware.spine.AnimationStateData;
import com.esotericsoftware.spine.Skeleton;
import com.esotericsoftware.spine.SkeletonData;
import com.esotericsoftware.spine.SkeletonJson;
import com.esotericsoftware.spine.Skin;
import com.esotericsoftware.spine.attachments.AttachmentLoader;
import com.esotericsoftware.spine.attachments.BoundingBoxAttachment;
import com.esotericsoftware.spine.attachments.MeshAttachment;
import com.esotericsoftware.spine.attachments.PathAttachment;
import com.esotericsoftware.spine.attachments.RegionAttachment;
import com.evacipated.cardcrawl.modthespire.lib.SpirePatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePostfixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePrefixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireRawPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireReturn;
import com.megacrit.cardcrawl.core.AbstractCreature;
import javassist.CtBehavior;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.concurrent.ConcurrentHashMap;
import sts1solver.reflect.Reflect;
import sts1solver.util.Log;

/**
 * B201 (user m00511): a sandbox window must hand back the textures it uploads.
 *
 * <p>What went wrong (solver.log 2026-11-19 00:06-00:07, SlimeBoss): the boss splits by calling
 * {@code new AcidSlime_L(...)} / {@code new SpikeSlime_L(...)}, whose constructor ends in
 * {@code AbstractCreature.loadAnimation(atlasUrl, jsonUrl, scale)}, which builds a brand new
 * {@code TextureAtlas}. That decodes the PNG and uploads a GL texture -- the sandbox shares the
 * game's GL context, so this is a real 8 MB-class VRAM allocation per atlas, not a heap object
 * that the collector can take back.
 *
 * <p>The sandbox never disposed those atlases. {@link DeathSettle} deliberately skips
 * {@code AbstractCreature.dispose()} for dead monsters because the real fight's monsters can be
 * shared objects; the effect of that rule, applied to monsters the sandbox CREATED, is that every
 * simulated split leaked one atlas per slime and nothing ever gave it back. The player's run was
 * unlimited in time ("已用 1012s（不限）") with 609,170 worlds visited, so the split count ran into
 * the thousands; the 8 GB card filled up, the driver hung (20 watchdog samples in
 * {@code nSwapBuffers}, "no frame for 4141 ms"), and from then on even PNG decoding failed
 * ({@code decoder init failed for stream}, {@code skeleton.atlas (Internal)} not found) because the
 * allocator behind it had nothing left. Nothing in the search had thrown OutOfMemoryError: the
 * crash was the GPU, not the heap and not the search.
 *
 * <p>The fix is a property of the window, not of a monster, card or relic: art loaded while a
 * window is installed was loaded BY that window (the live game's own creatures already exist and
 * never call {@code loadAnimation} during a window), so the window may free it when it uninstalls.
 * Live art is never registered here and is therefore never freed. Nothing is cached or shared: the
 * decode still costs exactly what it cost before, the difference is only that the VRAM goes back
 * at the end of the window instead of at the end of the run.
 *
 * <p>Cost: one {@code Texture.dispose()} per atlas the window created -- at most a couple per
 * window, on the render thread, at the same place the window already restores statics. Memory
 * drops from "one atlas per split per world" to "one atlas per split per live window".
 *
 * <p>Risk: if the engine ever keeps using a creature the sandbox created (it does not: sandbox
 * monsters are thrown away with their world), freeing its atlas would leave a disposed texture
 * behind. The registry is per-window and only ever holds atlases created inside that window, so a
 * stored world that is installed again later simply loads fresh art for anything it constructs
 * then.
 */
public final class SandboxArt {

    private SandboxArt() {
    }

    /** Atlases created while a window was installed, in creation order. */
    private static final IdentityHashMap<TextureAtlas, Boolean> OPEN =
            new IdentityHashMap<TextureAtlas, Boolean>();

    private static long loaded;
    private static long disposed;
    private static Field atlasField;

    private static long windows;
    private static int logged;
    /** Gen-3: true inside headless background worker ClassLoaders (no OpenGL context). */
    private static volatile boolean headlessWorker;
    private static final ConcurrentHashMap<String, SkeletonData> HEADLESS_SKELS =
            new ConcurrentHashMap<String, SkeletonData>();
    private static final AttachmentLoader NOOP_ATTACHMENTS = new AttachmentLoader() {
        @Override
        public RegionAttachment newRegionAttachment(Skin skin, String name, String path) { return null; }
        @Override
        public MeshAttachment newMeshAttachment(Skin skin, String name, String path) { return null; }
        @Override
        public BoundingBoxAttachment newBoundingBoxAttachment(Skin skin, String name) { return null; }
        @Override
        public PathAttachment newPathAttachment(Skin skin, String name) { return null; }
    };
    private static Field skelField;
    private static Field stateDataField;
    private static Field stateField;

    public static void setHeadlessWorker(boolean on) {
        headlessWorker = on;
    }

    private static void installHeadlessAnimation(AbstractCreature c, String skeletonUrl, float scale) {
        try {
            SkeletonData data = skeletonUrl == null ? null : HEADLESS_SKELS.get(skeletonUrl);
            if (data == null && Gdx.files != null && skeletonUrl != null) {
                try {
                    SkeletonJson json = new SkeletonJson(NOOP_ATTACHMENTS);
                    json.setScale(scale > 0f ? 1.0f / scale : 1.0f);
                    data = json.readSkeletonData(Gdx.files.internal(skeletonUrl));
                    if (data != null) {
                        HEADLESS_SKELS.put(skeletonUrl, data);
                    }
                } catch (Throwable ignored) {
                    data = null;
                }
            }
            if (data == null) {
                data = new SkeletonData();
            }
            Skeleton skel = new Skeleton(data);
            AnimationStateData sd = new AnimationStateData(data) {
                @Override
                public void setMix(String fromName, String toName, float duration) {
                    if (getSkeletonData() == null) return;
                    Animation from = getSkeletonData().findAnimation(fromName);
                    Animation to = getSkeletonData().findAnimation(toName);
                    if (from != null && to != null) {
                        super.setMix(from, to, duration);
                    }
                }
                @Override
                public void setMix(Animation from, Animation to, float duration) {
                    if (from != null && to != null) {
                        super.setMix(from, to, duration);
                    }
                }
            };
            // 无头安全 AnimationState：若无头 JSON 解析缺失或某怪物请求了不存在的动画名（如 "idle"），
            // 自动补一条 1.0s 空动画并返回合法非空 TrackEntry，彻底消除 AnimationState.setAnimation:216 的 IllegalArgumentException！
            AnimationState st = new AnimationState(sd) {
                private Animation fallbackAnim(String name) {
                    return new Animation(name == null ? "idle" : name, new Array<Animation.Timeline>(), 1.0f);
                }
                @Override
                public TrackEntry setAnimation(int trackIndex, String animationName, boolean loop) {
                    Animation anim = getData() != null && getData().getSkeletonData() != null
                            ? getData().getSkeletonData().findAnimation(animationName) : null;
                    return super.setAnimation(trackIndex, anim != null ? anim : fallbackAnim(animationName), loop);
                }
                @Override
                public TrackEntry addAnimation(int trackIndex, String animationName, boolean loop, float delay) {
                    Animation anim = getData() != null && getData().getSkeletonData() != null
                            ? getData().getSkeletonData().findAnimation(animationName) : null;
                    return super.addAnimation(trackIndex, anim != null ? anim : fallbackAnim(animationName), loop, delay);
                }
            };
            if (skelField == null) skelField = Reflect.find(AbstractCreature.class, "skeleton");
            if (stateDataField == null) stateDataField = Reflect.find(AbstractCreature.class, "stateData");
            if (stateField == null) stateField = Reflect.find(AbstractCreature.class, "state");
            Field af = atlas();
            if (af != null) af.set(c, null);
            if (skelField != null) skelField.set(c, skel);
            if (stateDataField != null) stateDataField.set(c, sd);
            if (stateField != null) stateField.set(c, st);
        } catch (Throwable ignored) {
        }
    }

    /** 供 @SpireRawPatch 调用的无头安全动画回退（不碰父 SpireReturn，0 线程竞争）。 */
    public static Animation fallbackAnimation(String name) {
        return new Animation(name == null ? "idle" : name, new Array<Animation.Timeline>(), 1.0f);
    }

    /**
     * 供后台 Worker 线程返回的独立无害 TrackEntry，彻底避免改写与主渲染线程共享的实机 Spine AnimationState
     * （例如观者切换姿态时并发调用 eyeState.setAnimation 与主线程 Watcher.renderPlayerImage -> eyeState.apply 竞态导致 NPE！）。
     */
    public static AnimationState.TrackEntry dummyTrackEntry(String name) {
        AnimationState.TrackEntry te = new AnimationState.TrackEntry();
        te.setAnimation(fallbackAnimation(name));
        te.setEndTime(1.0f);
        te.setTimeScale(1.0f);
        return te;
    }

    @SpirePatch(clz = AnimationState.class, method = "setAnimation",
            paramtypez = {int.class, String.class, boolean.class})
    public static final class WorkerSetAnimationPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { "
                    + "return sts1solver.mirror.SandboxArt.dummyTrackEntry($2); }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "setAnimation",
            paramtypez = {int.class, Animation.class, boolean.class})
    public static final class WorkerSetAnimationObjPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { "
                    + "return sts1solver.mirror.SandboxArt.dummyTrackEntry(\"idle\"); }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "addAnimation",
            paramtypez = {int.class, String.class, boolean.class, float.class})
    public static final class WorkerAddAnimationPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { "
                    + "return sts1solver.mirror.SandboxArt.dummyTrackEntry($2); }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "addAnimation",
            paramtypez = {int.class, Animation.class, boolean.class, float.class})
    public static final class WorkerAddAnimationObjPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore(
                    "if (sts1solver.mirror.SandboxText.onWorkerThread()) { "
                    + "return sts1solver.mirror.SandboxArt.dummyTrackEntry(\"idle\"); }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "clearTracks", paramtypez = {})
    public static final class WorkerClearTracksPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "clearTrack", paramtypez = {int.class})
    public static final class WorkerClearTrackPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "update", paramtypez = {float.class})
    public static final class WorkerUpdateAnimPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "apply", paramtypez = {Skeleton.class})
    public static final class WorkerApplyAnimPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationState.class, method = "setTimeScale", paramtypez = {float.class})
    public static final class WorkerSetTimeScalePatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationStateData.class, method = "setMix",
            paramtypez = {String.class, String.class, float.class})
    public static final class WorkerSetMixStrPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = AnimationStateData.class, method = "setMix",
            paramtypez = {Animation.class, Animation.class, float.class})
    public static final class WorkerSetMixObjPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = Skeleton.class, method = "setFlip", paramtypez = {boolean.class, boolean.class})
    public static final class WorkerSkelFlipPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = Skeleton.class, method = "setColor", paramtypez = {com.badlogic.gdx.graphics.Color.class})
    public static final class WorkerSkelColorPatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    @SpirePatch(clz = Skeleton.class, method = "updateWorldTransform", paramtypez = {})
    public static final class WorkerSkelUpdatePatch {
        @SpireRawPatch
        public static void raw(CtBehavior ctMethodToPatch) throws Exception {
            ctMethodToPatch.insertBefore("if (sts1solver.mirror.SandboxText.onWorkerThread()) { return; }");
        }
    }

    /**
     * {@code AbstractCreature.loadAnimation} ends with the atlas already assigned, so a postfix is
     * enough: no engine logic runs between the upload and this hook.
     */
    @SpirePatch(clz = AbstractCreature.class, method = "loadAnimation",
            paramtypez = {String.class, String.class, float.class})
    public static final class LoadPatch {
        @SpirePrefixPatch
        public static SpireReturn<Void> prefix(AbstractCreature __instance, String atlasUrl,
                                               String skeletonUrl, float scale) {
            if (headlessWorker) {
                if (__instance != null) {
                    installHeadlessAnimation(__instance, skeletonUrl, scale);
                }
                return SpireReturn.Return(null);
            }
            return SpireReturn.Continue();
        }

        @SpirePostfixPatch
        public static void postfix(AbstractCreature __instance) {
            try {
                if (__instance == null) {
                    return;
                }
                // {@code atlas} is protected on AbstractCreature (a Spine atlas, not public API), so
                // it is read reflectively; the field is resolved once and cached.
                Field field = atlas();
                if (field == null) {
                    return;
                }
                Object value = Reflect.get(field, __instance);
                // Only a window can be told to free anything; the live game's own art must never
                // enter the registry, because this class has no way to give it back untouched.
                if (!World.anyInstalled()) {
                    return;
                }
                if (!(value instanceof TextureAtlas)) {
                    return;
                }
                if (OPEN.put((TextureAtlas) value, Boolean.TRUE) == null) {
                    loaded++;
                    if (loaded == 1 || loaded % 2000 == 0) {
                        Log.info("sandbox art: " + describe() + " (open=" + OPEN.size() + ")");
                    }
                }
            } catch (Throwable t) {
                if (logged++ < 4) {
                    Log.warn("sandbox art: recording a loaded atlas failed: " + t);
                }
            }
        }
    }

    private static Field atlas() {
        if (atlasField == null) {
            atlasField = Reflect.find(AbstractCreature.class, "atlas");
        }
        return atlasField;
    }

    /**
     * Frees every atlas this window created. Called from {@code World.uninstall()}'s finally, i.e.
     * on every exit of a window including the failure paths, so a window that threw half-way cannot
     * leak art either.
     */
    public static void close() {
        if (OPEN.isEmpty()) {
            return;
        }
        ArrayList<TextureAtlas> all = new ArrayList<TextureAtlas>(OPEN.keySet());
        OPEN.clear();
        int freed = 0;
        for (int i = 0; i < all.size(); i++) {
            try {
                all.get(i).dispose();
                disposed++;
                freed++;
            } catch (Throwable t) {
                if (logged++ < 8) {
                    Log.warn("sandbox art: disposing an atlas failed: " + t);
                }
            }
        }
        if (freed > 0) {
            windows++;
            // One line per window that actually loaded art: rare (splits and the like), so it does
            // not flood the log the way a per-node line would.
            Log.info("sandbox art: closed window " + windows + " (" + freed + " atlas(es)); "
                    + describe());
        }
    }

    public static String describe() {
        return "loaded=" + loaded + " disposed=" + disposed;
    }

    /** True when every atlas a window loaded has been handed back. */
    public static boolean balanced() {
        return loaded == disposed;
    }

    public static long loaded() {
        return loaded;
    }

    public static long disposed() {
        return disposed;
    }
}
