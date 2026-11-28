package com.zcode.hongguofix.hooks;

import android.content.Context;

import com.zcode.hongguofix.LogUtils;
import com.zcode.hongguofix.ReflectUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;

/**
 * Feature 1 — stop the grey-screen by forcing the GPU-composited texture path.
 *
 * <p>Decision chain (verified in 7.4.5.32 and 7.4.7.32; only the obfuscated names differ):
 * <pre>
 * player controller (ib5.y / sc5.y)
 *   └ SurfaceHolderFactory#a(Context context, Boolean forceTextureView)   ← obfuscated: nb5.h / xc5.h
 *       useTexture = VideoViewConfig.enableSurfaceView      ← read via VideoViewConfig.a.a()
 *                    || textureViewOnly || forceTextureView
 *       if (VideoTTPlayerViewConfig.enableTTPlayerView && (!onlySurfaceView || !useTexture))
 *           new PlayerView(ctx, useTexture ? 2 : 1)     // TTPlayerView: 2 = TTTextureView
 *       else if (useTexture)  new TextureVideoView(ctx)  // extends android.view.TextureView
 *       else                  new SurfaceVideoView(ctx)  // extends android.view.SurfaceView
 * </pre>
 * A SurfaceView takes an exclusive DPU video overlay plane; on ColorOS 16 that overlay state
 * machine intermittently produces a grey frame. A TextureView makes the frames go through GPU
 * composition, which is exactly what "disable HW overlays" achieves manually.
 *
 * <p><b>Why this version is stable across app updates.</b> The obfuscated names change on
 * every release — between 7.4.5.32 and 7.4.7.32 the whole package was renamed {@code nb5.* → xc5.*}
 * although the code did not change. This class therefore never names an obfuscated class.
 * Every hook point below is a declaration R8 must keep:
 * <ul>
 *   <li>{@code VideoViewConfig} — Kotlin data class, property names kept;</li>
 *   <li>{@code VideoViewConfig.a.a()} — the single accessor every caller uses to read the config;</li>
 *   <li>{@code TTPlayerView} / {@code TTPlayerViewHelper} — public SDK classes.</li>
 * </ul>
 */
public final class RenderPathHook {

    /** Unobfuscated Kotlin data class holding the player render settings. */
    private static final String CLS_VIEW_CONFIG =
            "com.dragon.read.component.shortvideo.api.config.ssconfig.VideoViewConfig";
    /** Its nested {@code object a}, whose static {@code a()} returns the config singleton. */
    private static final String CLS_VIEW_CONFIG_ACCESSOR = CLS_VIEW_CONFIG + "$a";

    private static final String[] BOOL_FIELDS = {
            "enableSurfaceView",
            "surfacePositionListenerHook", "surfacePositionPostMain", "surfacePositionCheckValid",
            "textureUpdateSurfaceHookAll", "textureUpdateSurfaceHookNull", "fixSetSurfaceTimeout",
    };

    private static final String CLS_HELPER = "com.ss.ttm.player.TTPlayerViewHelper";
    private static final String CLS_VIEW = "com.ss.ttm.player.TTPlayerView";

    private RenderPathHook() {
    }

    public static boolean install(XposedInterface xposed, ClassLoader cl) {
        boolean l0 = installL0(xposed, cl);
        boolean l2 = installL2(xposed, cl);
        boolean any = l0 || l2;
        if (!any) {
            LogUtils.fail("Feature1: no render-path target resolved; feature disabled");
        }
        return any;
    }

    /**
     * L0 — primary defence and the stable one: the config accessor.
     *
     * <p>{@code VideoViewConfig.a.a()} is the only way the app reads {@code VideoViewConfig}
     * (verified: all 12 readers in 7.4.7.32 call it, including the surface-view factory and the
     * SurfaceView subclass itself). We return a copy with {@code enableSurfaceView = true}; the
     * field really means "enable TextureView" (see the factory formula above), so
     * {@code useTexture} is true on every path.
     *
     * <p>The copy is built with the public 7-boolean constructor, preserving every other field as
     * served. Stability: HIGH (no obfuscated name involved).
     */
    private static boolean installL0(XposedInterface xposed, ClassLoader cl) {
        Class<?> accessor = ReflectUtils.findClass(CLS_VIEW_CONFIG_ACCESSOR, cl);
        Class<?> cfg = ReflectUtils.findClass(CLS_VIEW_CONFIG, cl);
        if (accessor == null || cfg == null) {
            return false;
        }
        final Method get = ReflectUtils.findMethod(accessor, "a");
        if (get == null || get.getReturnType() != cfg || (get.getModifiers() & Modifier.STATIC) == 0) {
            LogUtils.d("Feature1 L0 " + CLS_VIEW_CONFIG_ACCESSOR + "#a() not found");
            return false;
        }
        final Field[] fields = new Field[BOOL_FIELDS.length];
        for (int i = 0; i < BOOL_FIELDS.length; i++) {
            fields[i] = ReflectUtils.findField(cfg, BOOL_FIELDS[i]);
            if (fields[i] == null || fields[i].getType() != boolean.class) {
                LogUtils.d("Feature1 L0 field missing: " + BOOL_FIELDS[i]);
                return false;
            }
        }
        // Locate the 7-boolean constructor by shape rather than by name.
        Constructor<?> ctor = null;
        for (Constructor<?> c : cfg.getDeclaredConstructors()) {
            Class<?>[] ps = c.getParameterTypes();
            if (ps.length != fields.length) {
                continue;
            }
            boolean allBool = true;
            for (Class<?> p : ps) {
                allBool &= p == boolean.class;
            }
            if (allBool) {
                ctor = c;
                break;
            }
        }
        if (ctor == null) {
            LogUtils.fail("Feature1 L0 " + CLS_VIEW_CONFIG + " has no (boolean x" + fields.length + ") constructor");
            return false;
        }
        final Constructor<?> ctor7 = ctor;
        try {
            xposed.hook(get).setId("f1-l0").intercept(chain -> {
                Object result = chain.proceed();
                try {
                    return withTextureEnabled(result, ctor7, fields);
                } catch (Throwable tr) {
                    LogUtils.fail("Feature1 L0 rewrite failed", tr);
                    return result;
                }
            });
            LogUtils.resolve("Feature1 L0 " + CLS_VIEW_CONFIG_ACCESSOR + "#a() stability=HIGH");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature1 L0 hook failed", tr);
            return false;
        }
    }

    /** Source config → patched copy. The Lazy hands out one instance, so this stays tiny. */
    private static final java.util.Map<Object, Object> sPatched =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Object>());

    /**
     * Returns a copy of the config with enableSurfaceView = true, or the original on failure.
     * Readers call this accessor often (layout, attach, the view factory), so the copy is made
     * once per distinct source object and reused.
     */
    private static Object withTextureEnabled(Object config, Constructor<?> ctor, Field[] fields) {
        if (config == null) {
            return config;
        }
        Object cached = sPatched.get(config);
        if (cached != null) {
            return cached;
        }
        Object[] args = new Object[fields.length];
        // fields[] is in declaration order, which is the all-args constructor's parameter order.
        for (int i = 0; i < fields.length; i++) {
            try {
                args[i] = i == 0 ? Boolean.TRUE : (Object) Boolean.valueOf(fields[i].getBoolean(config));
            } catch (Throwable tr) {
                return config; // leave the served config untouched rather than guessing
            }
        }
        try {
            Object copy = ctor.newInstance(args);
            if (copy == null) {
                return config;
            }
            sPatched.put(config, copy);
            return copy;
        } catch (Throwable tr) {
            LogUtils.fail("Feature1 L0 construct failed", tr);
            return config;
        }
    }

    /**
     * L2 — safety net for when the server turns TTPlayerView on: force the TTMobilePlayer view
     * itself to a TTTextureView. These are public SDK classes and keep their names.
     * Stability: HIGH.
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
                boolean withCb = cb != null && ps.length == 5 && ps[0] == Context.class
                        && ps[1] == cb && ps[2] == int.class;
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
