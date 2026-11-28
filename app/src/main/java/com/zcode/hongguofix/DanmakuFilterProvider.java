package com.zcode.hongguofix;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Process;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Read-only settings channel for the hooked process.
 *
 * <p>Exposes one row with the danmaku filter settings. Access is limited to the target app by a
 * signature-level permission plus an explicit check of the calling package, so no other app can
 * read the user's keyword list.
 */
public final class DanmakuFilterProvider extends ContentProvider {

    private static final String TARGET_PACKAGE = "com.phoenix.read";

    private static final String[] COLUMNS = {
            DanmakuFilterConfig.KEY_ENABLED, DanmakuFilterConfig.KEY_KEYWORD_ENABLED,
            DanmakuFilterConfig.KEY_KEYWORDS, DanmakuFilterConfig.KEY_FLOOD_ENABLED,
            DanmakuFilterConfig.KEY_FLOOD_WINDOW_MS, DanmakuFilterConfig.KEY_FLOOD_COUNT,
            DanmakuFilterConfig.KEY_FLOOD_KEEP, DanmakuFilterConfig.KEY_VERSION,
    };

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                         @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        // Only the target app and the module itself may read the settings.
        String caller = callerPackage(ctx);
        if (caller != null && !TARGET_PACKAGE.equals(caller) && !ctx.getPackageName().equals(caller)) {
            return null;
        }
        SharedPreferences p = DanmakuFilterSettings.prefs(ctx);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : COLUMNS, 1);
        Object[] row = new Object[(projection != null ? projection : COLUMNS).length];
        for (int i = 0; i < row.length; i++) {
            row[i] = value(p, projection != null ? projection[i] : COLUMNS[i]);
        }
        c.addRow(row);
        return c;
    }

    /** Resolves the calling uid to a package name; null when it cannot be resolved. */
    private static String callerPackage(Context ctx) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) {
            return ctx.getPackageName();
        }
        String[] names = ctx.getPackageManager().getPackagesForUid(uid);
        return names != null && names.length > 0 ? names[0] : null;
    }

    private static Object value(SharedPreferences p, String key) {
        switch (key) {
            case DanmakuFilterConfig.KEY_KEYWORDS:
                return p.getString(key, "");
            case DanmakuFilterConfig.KEY_FLOOD_WINDOW_MS:
                return p.getInt(key, DanmakuFilterConfig.DEFAULT_FLOOD_WINDOW_MS);
            case DanmakuFilterConfig.KEY_FLOOD_COUNT:
                return p.getInt(key, DanmakuFilterConfig.DEFAULT_FLOOD_COUNT);
            case DanmakuFilterConfig.KEY_FLOOD_KEEP:
                return p.getInt(key, DanmakuFilterConfig.DEFAULT_FLOOD_KEEP);
            case DanmakuFilterConfig.KEY_VERSION:
                return p.getInt(key, 0);
            case DanmakuFilterConfig.KEY_ENABLED:
            case DanmakuFilterConfig.KEY_KEYWORD_ENABLED:
            case DanmakuFilterConfig.KEY_FLOOD_ENABLED:
            default:
                return p.getInt(key, 1);
        }
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return "vnd.android.cursor.item/vnd." + DanmakuFilterConfig.AUTHORITY;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                      @Nullable String[] selectionArgs) {
        return 0;
    }
}
