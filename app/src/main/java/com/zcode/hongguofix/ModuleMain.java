package com.zcode.hongguofix;

import androidx.annotation.NonNull;

import com.zcode.hongguofix.hooks.DanmakuFilterHook;
import com.zcode.hongguofix.hooks.RenderPathHook;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Entry point for the 红果短剧 (com.phoenix.read) fix module.
 *
 * <p>Two independent features:
 * <ol>
 *   <li>Render-path fix (grey screen) — force the GPU-composited texture path.</li>
 *   <li>Danmaku filter — drop keyword matches and repeated flood comments.</li>
 * </ol>
 *
 * <p>Every feature is isolated by FeatureGuard: one failing feature never
 * prevents the others from installing, and never crashes the target app.
 */
public class ModuleMain extends XposedModule {

    private static final String TARGET = "com.phoenix.read";

    /** 模块版本，与 build.gradle.kts 保持一致，便于日志核对。 */
    public static final String MODULE_VERSION = "2.1.1";

    private volatile boolean mInstalled;
    private volatile String mProcessName = "unknown";

    public ModuleMain() {
        super();
    }

    @Override
    public void onModuleLoaded(@NonNull XposedModuleInterface.ModuleLoadedParam param) {
        LogUtils.bind(this);
        try {
            mProcessName = param.getProcessName();
        } catch (Throwable ignored) {
        }
        LogUtils.init("HongguoTexFix v" + MODULE_VERSION + " loaded process=" + mProcessName
                + " systemServer=" + param.isSystemServer()
                + " framework=" + safeFrameworkName()
                + " api=" + safeApiVersion());
    }

    @Override
    public void onPackageReady(@NonNull XposedModuleInterface.PackageReadyParam param) {
        LogUtils.bind(this);
        try {
            handlePackageReady(param);
        } catch (Throwable tr) {
            LogUtils.fail("onPackageReady crashed: " + tr.getClass().getName() + ": " + tr.getMessage(), tr);
        }
    }

    private void handlePackageReady(XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        LogUtils.process("package=" + pkg + " process=" + mProcessName);

        if (!ProcessRouter.isTargetPackage(pkg)) {
            LogUtils.d("[PROCESS] not the target package, skipping");
            return;
        }
        if (!ProcessRouter.isMainProcess(mProcessName, pkg)) {
            LogUtils.d("[PROCESS] satellite process, skipping hook install");
            return;
        }
        if (mInstalled) {
            LogUtils.d("[PROCESS] already installed, skipping duplicate");
            return;
        }

        ClassLoader cl = param.getClassLoader();
        if (cl == null) {
            LogUtils.fail("classloader is null; cannot resolve targets");
            return;
        }

        // Always print the target version: a mismatch between the APK that was analysed and the
        // build on the device is the first thing to rule out when hooks do not resolve.
        LogUtils.init("target " + targetVersion(cl, pkg)
                + " android=" + android.os.Build.VERSION.SDK_INT
                + " brand=" + android.os.Build.BRAND
                + " hardware=" + android.os.Build.HARDWARE
                + " abi=" + (android.os.Build.SUPPORTED_ABIS.length > 0
                        ? android.os.Build.SUPPORTED_ABIS[0] : "unknown"));

        // ---- Feature 1: render path (grey screen) ----
        FeatureGuard.install("Feature1.renderPath", () -> RenderPathHook.install(this, cl));

        // ---- Feature 2: danmaku filter (keywords + flood collapsing) ----
        FeatureGuard.install("Feature2.danmakuFilter", () -> DanmakuFilterHook.install(this, cl));

        mInstalled = true;
        LogUtils.init("all features processed");
    }

    /**
     * "versionName=… versionCode=…" of the target, read through the app's own Application as soon
     * as one exists. {@code param.getApplicationInfo()} is the target's info but its versionName
     * field is not populated at this stage, which is why this goes through PackageManager.
     */
    private static String targetVersion(ClassLoader cl, String pkg) {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread", false, cl);
            android.app.Application app = (android.app.Application) at.getMethod("currentApplication").invoke(null);
            if (app == null) {
                return "versionName=unknown(no Application yet)";
            }
            android.content.pm.PackageInfo info = app.getPackageManager().getPackageInfo(pkg, 0);
            // longVersionCode exists from API 28; versionCode is the low 32 bits and is enough here.
            return "versionName=" + info.versionName + " versionCode=" + info.versionCode;
        } catch (Throwable tr) {
            return "versionName=unknown(" + tr.getClass().getSimpleName() + ")";
        }
    }

    private String safeFrameworkName() {
        try {
            return getFrameworkName() + "/" + getFrameworkVersion();
        } catch (Throwable tr) {
            return "unknown";
        }
    }

    private int safeApiVersion() {
        try {
            return getApiVersion();
        } catch (Throwable tr) {
            return -1;
        }
    }
}
