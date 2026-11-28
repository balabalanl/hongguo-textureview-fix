package com.zcode.hongguofix;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/**
 * Danmaku filter settings as seen from inside the target process.
 *
 * <p>The settings are written by the module's own UI (see {@link DanmakuFilterSettingsActivity})
 * into a plain SharedPreferences file and exposed through {@link DanmakuFilterProvider}. The
 * hooked process reads them via ContentResolver; the provider is the only cross-process channel,
 * so no world-readable file or extra library is needed.
 *
 * <p>Values are cached and reloaded when the provider reports a change (the UI bumps a version
 * counter on every save), so edits take effect without restarting the target app.
 */
public final class DanmakuFilterConfig {

    public static final String AUTHORITY = "com.zcode.hongguofix.danmaku.config";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY);

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_KEYWORD_ENABLED = "keyword_enabled";
    public static final String KEY_KEYWORDS = "keywords";
    public static final String KEY_FLOOD_ENABLED = "flood_enabled";
    public static final String KEY_FLOOD_WINDOW_MS = "flood_window_ms";
    public static final String KEY_FLOOD_COUNT = "flood_count";
    public static final String KEY_FLOOD_KEEP = "flood_keep";
    public static final String KEY_VERSION = "version";

    public static final int DEFAULT_FLOOD_WINDOW_MS = 10_000;
    public static final int DEFAULT_FLOOD_COUNT = 4;
    public static final int DEFAULT_FLOOD_KEEP = 1;

    private static final DanmakuFilterConfig INSTANCE = new DanmakuFilterConfig();

    private volatile boolean enabled = true;
    private volatile boolean keywordEnabled = true;
    private volatile List<String> keywords = new ArrayList<>();
    private volatile boolean floodEnabled = true;
    private volatile int floodWindowMs = DEFAULT_FLOOD_WINDOW_MS;
    private volatile int floodCount = DEFAULT_FLOOD_COUNT;
    private volatile int floodKeep = DEFAULT_FLOOD_KEEP;
    private volatile int version = -1;
    private volatile long lastCheckMs;
    private volatile Context context;

    private DanmakuFilterConfig() {
    }

    public static DanmakuFilterConfig get() {
        return INSTANCE;
    }

    /** Binds the target app's context; called from the first hook callback that has one. */
    public void bind(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            context = app != null ? app : ctx;
        }
    }

    /**
     * Fallback for hooks that never see a Context: ask the running process for its Application.
     * {@code ActivityThread.currentApplication()} is a hidden API but is exempt from the
     * hidden-API restriction inside an LSPosed-injected module.
     */
    public void bindFromActivityThread() {
        if (context != null) {
            return;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                bind((Context) app);
            }
        } catch (Throwable tr) {
            LogUtils.d("ActivityThread.currentApplication failed (" + tr.getClass().getSimpleName() + ")");
        }
    }

    /** True once a Context is available for reading the settings. */
    public boolean isBound() {
        return context != null;
    }

    /** Re-reads if the UI saved something since the last check (throttled to 2 s). */
    public void reload() {
        if (context == null) {
            bindFromActivityThread();
        }
        Context ctx = context;
        if (ctx == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < 2000) {
            return;
        }
        lastCheckMs = now;
        ContentResolver cr = ctx.getContentResolver();
        if (cr == null) {
            return;
        }
        Cursor c = null;
        try {
            c = cr.query(URI, null, null, null, null);
            if (c == null || !c.moveToFirst()) {
                return;
            }
            int v = intCol(c, KEY_VERSION, version);
            if (v == version) {
                return; // nothing changed
            }
            synchronized (this) {
                version = v;
                enabled = intCol(c, KEY_ENABLED, 1) != 0;
                keywordEnabled = intCol(c, KEY_KEYWORD_ENABLED, 1) != 0;
                keywords = DanmakuFilterSettings.parseKeywords(strCol(c, KEY_KEYWORDS, ""));
                floodEnabled = intCol(c, KEY_FLOOD_ENABLED, 1) != 0;
                floodWindowMs = intCol(c, KEY_FLOOD_WINDOW_MS, DEFAULT_FLOOD_WINDOW_MS);
                floodCount = Math.max(2, intCol(c, KEY_FLOOD_COUNT, DEFAULT_FLOOD_COUNT));
                floodKeep = Math.max(1, intCol(c, KEY_FLOOD_KEEP, DEFAULT_FLOOD_KEEP));
            }
            LogUtils.cache("danmaku config reloaded v" + v + " keywords=" + keywords.size()
                    + " flood=" + floodEnabled + " window=" + floodWindowMs + " count=" + floodCount
                    + " keep=" + floodKeep);
        } catch (Throwable tr) {
            LogUtils.d("danmaku config read failed (" + tr.getClass().getSimpleName() + ")");
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                    // nothing to do
                }
            }
        }
    }

    private static int intCol(Cursor c, String name, int def) {
        int i = c.getColumnIndex(name);
        return i >= 0 && !c.isNull(i) ? c.getInt(i) : def;
    }

    private static String strCol(Cursor c, String name, String def) {
        int i = c.getColumnIndex(name);
        return i >= 0 && !c.isNull(i) ? c.getString(i) : def;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean keywordEnabled() {
        return keywordEnabled;
    }

    public List<String> keywords() {
        return keywords;
    }

    public boolean floodEnabled() {
        return floodEnabled;
    }

    public int floodWindowMs() {
        return floodWindowMs;
    }

    public int floodCount() {
        return floodCount;
    }

    public int floodKeep() {
        return floodKeep;
    }

    /** Builds an immutable-rule view for one filtering pass. */
    public DanmakuFilterEngine engine() {
        reload();
        return new DanmakuFilterEngine(this);
    }

    /** One-line summary for logcat. */
    public String describe() {
        return "enabled=" + enabled + " keyword=" + keywordEnabled + "(" + keywords.size() + " words)"
                + " flood=" + floodEnabled + "(window=" + floodWindowMs + "ms count=" + floodCount
                + " keep=" + floodKeep + ")" + (context == null ? " [no context yet]" : " v" + version);
    }
}
