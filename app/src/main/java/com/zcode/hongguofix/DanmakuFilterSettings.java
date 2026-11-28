package com.zcode.hongguofix;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings storage shared by the module UI and the provider.
 *
 * <p>The UI writes into a normal private SharedPreferences file; {@link DanmakuFilterProvider}
 * exposes the same values to the hooked process. Every save bumps a version counter so the
 * target process can cheaply detect that something changed.
 */
public final class DanmakuFilterSettings {

    static final String PREFS = "danmaku_filter";

    private DanmakuFilterSettings() {
    }

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Keywords are stored one per line. */
    public static List<String> parseKeywords(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String line : raw.split("[\\n\\r]+")) {
            String k = line.trim();
            if (!k.isEmpty() && !out.contains(k)) {
                out.add(k);
            }
        }
        return out;
    }

    public static List<String> keywords(Context ctx) {
        return parseKeywords(prefs(ctx).getString(DanmakuFilterConfig.KEY_KEYWORDS, ""));
    }

    public static void save(Context ctx, boolean enabled, boolean keywordEnabled, String keywordsRaw,
                             boolean floodEnabled, int floodWindowMs, int floodCount, int floodKeep) {
        SharedPreferences p = prefs(ctx);
        int version = p.getInt(DanmakuFilterConfig.KEY_VERSION, 0) + 1;
        p.edit()
                .putInt(DanmakuFilterConfig.KEY_ENABLED, enabled ? 1 : 0)
                .putInt(DanmakuFilterConfig.KEY_KEYWORD_ENABLED, keywordEnabled ? 1 : 0)
                .putString(DanmakuFilterConfig.KEY_KEYWORDS, keywordsRaw == null ? "" : keywordsRaw)
                .putInt(DanmakuFilterConfig.KEY_FLOOD_ENABLED, floodEnabled ? 1 : 0)
                .putInt(DanmakuFilterConfig.KEY_FLOOD_WINDOW_MS, floodWindowMs)
                .putInt(DanmakuFilterConfig.KEY_FLOOD_COUNT, floodCount)
                .putInt(DanmakuFilterConfig.KEY_FLOOD_KEEP, floodKeep)
                .putInt(DanmakuFilterConfig.KEY_VERSION, version)
                .apply();
    }
}
