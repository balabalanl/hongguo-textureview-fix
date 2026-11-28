package com.zcode.hongguofix.hooks;

import android.content.Context;

import com.zcode.hongguofix.DanmakuFilterConfig;
import com.zcode.hongguofix.LogUtils;
import com.zcode.hongguofix.ReflectUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

/**
 * Feature 1 — stop the grey-screen by forcing the GPU-composited texture path.
 *
 * <p>Decision chain in com.phoenix.read 7.4.5.32 (verified from decompiled Java and the raw smali,
 * which still carries the parameter names {@code context} / {@code forceTextureView}):
 * <pre>
 * ib5.y.s(FrameLayout)
 *   └ nb5.h.a(Context context, Boolean forceTextureView)   ← the only place a render type is chosen
 *       useTexture = VideoViewConfig.enableSurfaceView      (ssconfig "video_view_config_v613", default false)
 *                    || this.textureViewOnly                 (nb5.h ctor arg)
 *                    || forceTextureView                     (per-video, adapter.e5() → always false)
 *       if (VideoTTPlayerViewConfig.enableTTPlayerView && (!onlySurfaceView || !useTexture))
 *           new nb5.i(ctx, useTexture ? 2 : 1)   // TTPlayerView: 2 = TTTextureView, else TTSurfaceView
 *       else if (useTexture)  new nb5.t(ctx)     // "TextureViewHolder_"  → extends TextureView
 *       else                  new nb5.q(ctx)     // SurfaceView via getHolder()
 * </pre>
 * With the shipped defaults (both flags false) the app never reaches TTPlayerView, which is
 * why hooks on TTPlayerView / isEnableSurfaceView() "install but are never called".
 *
 * <p>A SurfaceView takes an exclusive DPU video overlay plane; on ColorOS 16 that overlay
 * state machine intermittently produces a grey frame. A TextureView makes the frames go
 * through GPU composition, which is exactly what "disable HW overlays" achieves manually.
 *
 * <p>The layers are independent and ordered by stability; a failure in one never blocks the next.
 */
public final class RenderPathHook {

    private static final String CLS_FACTORY = "nb5.h";
    private static final String CLS_SETTINGS_PARSER = "vt4.a";

    private static final String CLS_VIEW_CONFIG =
            "com.dragon.read.component.shortvideo.api.config.ssconfig.VideoViewConfig";

    /** ssconfig key whose JSON field enableSurfaceView really means "enable TextureView". */
    private static final String KEY_VIEW_CONFIG = "video_view_config_v613";

    private static final String CLS_HELPER = "com.ss.ttm.player.TTPlayerViewHelper";
    private static final String CLS_VIEW = "com.ss.ttm.player.TTPlayerView";

    private RenderPathHook() {
    }

    public static boolean install(XposedInterface xposed, ClassLoader cl) {
        boolean l1 = installL1(xposed, cl);
        boolean l0 = installL0(xposed, cl);
        boolean l2 = installL2(xposed, cl);
        boolean any = l1 || l0 || l2;
        if (!any) {
            LogUtils.fail("Feature1: no render-path target resolved; feature disabled");
        }
        return any;
    }

    /**
     * L1 — primary defence: the single decision point.
     * {@code nb5.h#a(Context, Boolean)} → force the second argument to TRUE so
     * {@code useTexture} is true whatever the settings say.
     * Stability: MEDIUM (obfuscated class name, but the signature (Context, Boolean) → nb5.a is
     * unambiguous and it has exactly two callers, both in the player).
     */
    private static boolean installL1(XposedInterface xposed, ClassLoader cl) {
        Class<?> factory = ReflectUtils.findClass(CLS_FACTORY, cl);
        if (factory == null) {
            return false;
        }
        Method target = ReflectUtils.findMethod(factory, "a", Context.class, Boolean.class);
        if (target == null) {
            LogUtils.d("Feature1 L1 " + CLS_FACTORY + "#a(Context,Boolean) not found");
            return false;
        }
        try {
            xposed.hook(target).setId("f1-l1").intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                // The first parameter is the view's Context: hand it to the danmaku filter, whose
                // settings live behind a ContentProvider and need one to be read.
                if (args.length > 0 && args[0] instanceof Context) {
                    DanmakuFilterConfig.get().bind((Context) args[0]);
                }
                // Parameter 1 is the per-video "use texture" request; make it true.
                args[1] = Boolean.TRUE;
                return chain.proceed(args);
            });
            LogUtils.resolve("Feature1 L1 " + CLS_FACTORY + "#a(Context,Boolean) stability=MEDIUM");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature1 L1 hook failed", tr);
            return false;
        }
    }

    /**
     * L0 — settings entry: replace the player view config the moment it is parsed.
     *
     * <p>The parser returns freshly deserialized objects whose fields are {@code final}, so the
     * field values cannot be patched after the fact (that is what the old L3 tried). Instead a
     * corrected instance is built with the public all-args constructor and returned in its place.
     * Only {@code enableSurfaceView} is changed; every other field keeps its served value.
     * Stability: MEDIUM (obfuscated class, stable signature, filtered by settings key).
     */
    private static boolean installL0(XposedInterface xposed, ClassLoader cl) {
        Class<?> parser = ReflectUtils.findClass(CLS_SETTINGS_PARSER, cl);
        if (parser == null) {
            LogUtils.d("Feature1 L0 " + CLS_SETTINGS_PARSER + " not present");
            return false;
        }
        Class<?> viewCfg = ReflectUtils.findClass(CLS_VIEW_CONFIG, cl);
        if (viewCfg == null) {
            LogUtils.d("Feature1 L0 config class missing");
            return false;
        }
        int n = 0;
        // a(Object default, String key, boolean z) → Object
        n += hookParser(xposed, ReflectUtils.findMethod(parser, "a", Object.class, String.class, boolean.class), viewCfg, 0, 1);
        // b(String key, T default, boolean z) → T
        n += hookParser(xposed, ReflectUtils.findMethod(parser, "b", String.class, Object.class, boolean.class), viewCfg, 1, 0);
        if (n == 0) {
            LogUtils.fail("Feature1 L0 " + CLS_SETTINGS_PARSER + " parser methods not found");
            return false;
        }
        LogUtils.resolve("Feature1 L0 " + CLS_SETTINGS_PARSER + "#a/#b hooked=" + n + " stability=MEDIUM");
        return true;
    }

    private static int hookParser(XposedInterface xposed, Method m, Class<?> viewCfg, int objIdx, int keyIdx) {
        if (m == null) {
            return 0;
        }
        try {
            xposed.hook(m).setId("f1-l0-" + m.getName()).intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                Object result = chain.proceed(args);
                try {
                    Object patched = patchViewConfig(args[keyIdx], result == null ? args[objIdx] : result, viewCfg);
                    return patched != null ? patched : result;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature1 L0 rewrite failed", tr);
                    return result;
                }
            });
            return 1;
        } catch (Throwable tr) {
            LogUtils.fail("Feature1 L0 hook " + m.getName() + " failed", tr);
            return 0;
        }
    }

    /** Returns a corrected copy of VideoViewConfig, or null to leave the value alone. */
    private static Object patchViewConfig(Object key, Object value, Class<?> viewCfg) {
        if (!KEY_VIEW_CONFIG.equals(key) || value == null || !viewCfg.isInstance(value)) {
            return null;
        }
        // enableSurfaceView, surfacePositionListenerHook, surfacePositionPostMain,
        // surfacePositionCheckValid, textureUpdateSurfaceHookAll,
        // textureUpdateSurfaceHookNull, fixSetSurfaceTimeout
        return ReflectUtils.newInstance(viewCfg, new Class<?>[]{boolean.class, boolean.class,
                        boolean.class, boolean.class, boolean.class, boolean.class, boolean.class},
                Boolean.TRUE, bool(value, "surfacePositionListenerHook"), bool(value, "surfacePositionPostMain"),
                bool(value, "surfacePositionCheckValid"), bool(value, "textureUpdateSurfaceHookAll"),
                bool(value, "textureUpdateSurfaceHookNull"), bool(value, "fixSetSurfaceTimeout"));
    }

    private static boolean bool(Object o, String field) {
        Object v = ReflectUtils.getFieldValue(o, field);
        return v instanceof Boolean && (Boolean) v;
    }

    /**
     * L2 — safety net for when the server turns TTPlayerView on: force the TTMobilePlayer
     * view itself to a TTTextureView.
     * Stability: HIGH (unobfuscated SDK class names and public signatures).
     */
    private static boolean installL2(XposedInterface xposed, ClassLoader cl) {
        boolean any = false;
        Class<?> helper = ReflectUtils.findClass(CLS_HELPER, cl);
        if (helper != null) {
            Method target = ReflectUtils.findMethod(helper, "isEnableSurfaceView", Context.class);
            if (target != null) {
                try {
                    xposed.hook(target).setId("f1-l2-sv").intercept(chain -> Boolean.FALSE);
                    LogUtils.resolve("Feature1 L2 " + CLS_HELPER + "#isEnableSurfaceView(Context) stability=HIGH");
                    any = true;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature1 L2 isEnableSurfaceView hook failed", tr);
                }
            }
        }
        Class<?> view = ReflectUtils.findClass(CLS_VIEW, cl);
        if (view != null) {
            Class<?> cb = ReflectUtils.findClass("com.ss.ttm.player.TTAVPlayerView$LifeCycleCallback", cl);
            for (Constructor<?> c : view.getDeclaredConstructors()) {
                Class<?>[] ps = c.getParameterTypes();
                // (Context, int viewType, float, int) and (Context, LifeCycleCallback, int viewType, float, int)
                boolean direct = ps.length == 4 && ps[0] == Context.class && ps[1] == int.class;
                boolean withCb = ps.length == 5 && ps[0] == Context.class && ps[1] == cb && ps[2] == int.class;
                if (!direct && !withCb) {
                    continue;
                }
                final int vtIdx = direct ? 1 : 2;
                try {
                    c.setAccessible(true);
                    xposed.hook(c).setId("f1-l2-ctor-" + vtIdx).intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > vtIdx && Integer.valueOf(1).equals(args[vtIdx])) {
                            args[vtIdx] = 2; // 2 = TTTextureView
                            LogUtils.call("L2 TTPlayerView render type 1 -> 2 (TTTextureView)");
                        }
                        return chain.proceed(args);
                    });
                    LogUtils.resolve("Feature1 L2 " + CLS_VIEW + "#<init> viewTypeArg=" + vtIdx + " stability=HIGH");
                    any = true;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature1 L2 constructor hook failed", tr);
                }
            }
        }
        return any;
    }
}
