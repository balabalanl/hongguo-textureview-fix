package com.zcode.hongguofix.hooks;

import com.zcode.hongguofix.DanmakuFilterConfig;
import com.zcode.hongguofix.DanmakuFilterEngine;
import com.zcode.hongguofix.LogUtils;
import com.zcode.hongguofix.ReflectUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/**
 * Feature 2 — danmaku filter: drop keyword matches and repeated flood comments.
 *
 * <p>Data flow in com.phoenix.read 7.4.5.32 (verified by decompilation):
 * <pre>
 * DanmakuRequestHelper.b(timeMs, from, cursor, cb)          ← network, time-window paging
 *   └ DanmakuDataRepository.e(start, end, List&lt;VideoDanmaku&gt;)   onNewDanmakuDataArrived
 *       └ p(Long, Long, List)        reported-ids → dedupe by id → segments + full snapshot
 *           └ v(List)                rebuild the full snapshot this.f106631q   ← HOOK
 * DanmakuDataRepository.f(long)      snapshot → items due at the playhead
 *   └ engine.s1.c(long)              → DDanmakuEngine.p(List)                 ← HOOK (safety net)
 * </pre>
 * {@code v(List)} is the single place the full snapshot is rebuilt and every entry path into the
 * repository goes through it (p / r / b / x / release), so filtering there keeps the on-screen
 * layer, the danmaku list page and the engine in agreement.
 *
 * <p>VideoDanmaku fields used: c = id, d = text, y = time (ms) — names as in the DEX.
 */
public final class DanmakuFilterHook {

    private static final String CLS_REPOSITORY =
            "com.dragon.community.kmp_video_danmaku.repository.DanmakuDataRepository";
    private static final String CLS_VIDEO_DANMAKU =
            "com.dragon.community.kmp_video_danmaku.model.VideoDanmaku";
    private static final String CLS_ENGINE = "com.bytedance.kmp.danmaku.engine.core.DDanmakuEngine";
    private static final String CLS_ENGINE_ITEM = "gx0.b";
    private static final String CLS_ENGINE_DATA = "gx0.a";

    /**
     * Field names of VideoDanmaku as they are in the DEX. JADX renames colliding short names to
     * "f106280c"-style aliases; those do not exist at runtime. The mapping was confirmed from
     * the raw smali (VideoDanmaku.update() copies the fields in declaration order).
     */
    private static final String F_ID = "c";
    private static final String F_TEXT = "d";
    private static final String F_TIME = "y";

    /** gx0.b.a → gx0.a { a = id, b = text, c = time } */
    private static final String EF_DATA = "a";
    private static final String EF_ID = "a";
    private static final String EF_TEXT = "b";
    private static final String EF_TIME = "c";

    private static volatile Field sId;
    private static volatile Field sText;
    private static volatile Field sTime;

    private static volatile Field sEngineData;
    private static volatile Field sEngineId;
    private static volatile Field sEngineText;
    private static volatile Field sEngineTime;

    private DanmakuFilterHook() {
    }

    public static boolean install(XposedInterface xposed, ClassLoader cl) {
        // reload() is a no-op until a Context is bound by the Application.attach hook; the
        // hooks read the live config on every call, so the order does not matter.
        DanmakuFilterConfig.get().reload();
        boolean l1 = installL1(xposed, cl);
        boolean l2 = installL2(xposed, cl);
        boolean any = l1 || l2;
        if (!any) {
            LogUtils.fail("Feature2: no danmaku target resolved; feature disabled");
        } else {
            LogUtils.init("Feature2 config: " + DanmakuFilterConfig.get().describe());
        }
        return any;
    }

    /**
     * L1 — primary: the repository's snapshot rebuild.
     * {@code DanmakuDataRepository#v(List)} receives the merged full list; we hand it a filtered copy.
     * Stability: MEDIUM (obfuscated method name, but it is the only (List) → void member of the
     * repository and it is called from every entry path).
     */
    private static boolean installL1(XposedInterface xposed, ClassLoader cl) {
        Class<?> repo = ReflectUtils.findClass(CLS_REPOSITORY, cl);
        Class<?> item = ReflectUtils.findClass(CLS_VIDEO_DANMAKU, cl);
        if (repo == null || item == null) {
            return false;
        }
        Field id = ReflectUtils.findField(item, F_ID);
        Field text = ReflectUtils.findField(item, F_TEXT);
        Field time = ReflectUtils.findField(item, F_TIME);
        if (id == null || text == null || time == null) {
            LogUtils.fail("Feature2 L1 VideoDanmaku fields not found (id=" + (id != null)
                    + " text=" + (text != null) + " time=" + (time != null) + ")");
            return false;
        }
        Method target = ReflectUtils.findMethod(repo, "v", List.class);
        if (target == null) {
            LogUtils.d("Feature2 L1 " + CLS_REPOSITORY + "#v(List) not found");
            return false;
        }
        sId = id;
        sText = text;
        sTime = time;
        try {
            xposed.hook(target).setId("f2-l1").intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                Object filtered = filterRepositoryList(args[0]);
                if (filtered != args[0]) {
                    args[0] = filtered;
                }
                return chain.proceed(args);
            });
            LogUtils.resolve("Feature2 L1 " + CLS_REPOSITORY + "#v(List) stability=MEDIUM");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature2 L1 hook failed", tr);
            return false;
        }
    }

    /**
     * L2 — safety net: the engine's post entry.
     * {@code DDanmakuEngine#p(List)} returns the accepted items; we remove ours from that list so
     * they are never laid out. Covers any path that bypasses the repository snapshot.
     * Stability: MEDIUM.
     */
    private static boolean installL2(XposedInterface xposed, ClassLoader cl) {
        Class<?> engine = ReflectUtils.findClass(CLS_ENGINE, cl);
        Class<?> item = ReflectUtils.findClass(CLS_ENGINE_ITEM, cl);
        Class<?> data = ReflectUtils.findClass(CLS_ENGINE_DATA, cl);
        if (engine == null || item == null || data == null) {
            return false;
        }
        Field eData = findUp(item, EF_DATA);
        Field eId = ReflectUtils.findField(data, EF_ID);
        Field eText = ReflectUtils.findField(data, EF_TEXT);
        Field eTime = ReflectUtils.findField(data, EF_TIME);
        if (eData == null || eId == null || eText == null || eTime == null) {
            LogUtils.fail("Feature2 L2 engine item fields not found");
            return false;
        }
        Method target = ReflectUtils.findMethod(engine, "p", List.class);
        if (target == null) {
            LogUtils.d("Feature2 L2 " + CLS_ENGINE + "#p(List) not found");
            return false;
        }
        sEngineData = eData;
        sEngineId = eId;
        sEngineText = eText;
        sEngineTime = eTime;
        try {
            xposed.hook(target).setId("f2-l2").intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object filtered = filterEngineList(result);
                    return filtered != result ? filtered : result;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature2 L2 filter failed", tr);
                    return result;
                }
            });
            LogUtils.resolve("Feature2 L2 " + CLS_ENGINE + "#p(List) stability=MEDIUM");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature2 L2 hook failed", tr);
            return false;
        }
    }

    // ------------------------------------------------------------------ filtering

    /** Returns the list to use (the original object when nothing is dropped). */
    private static Object filterRepositoryList(Object listObj) {
        if (!(listObj instanceof List)) {
            return listObj;
        }
        final List<?> in = (List<?>) listObj;
        DanmakuFilterConfig cfg = DanmakuFilterConfig.get();
        if (!cfg.enabled()) {
            return listObj;
        }
        // The repository hands us the full snapshot; decide on it as a whole so the flood
        // rule can see every copy of a repeated comment, whatever batch it arrived in.
        List<DanmakuFilterEngine.Item> items = new ArrayList<>(in.size());
        for (final Object o : in) {
            items.add(new DanmakuFilterEngine.Item() {
                @Override
                public String id() {
                    return readString(sId, o);
                }

                @Override
                public String text() {
                    return readString(sText, o);
                }

                @Override
                public long time() {
                    return readLong(sTime, o);
                }
            });
        }
        Set<String> drop = cfg.engine().decide(items);
        if (drop.isEmpty()) {
            return listObj;
        }
        List<Object> keep = new ArrayList<>(in.size());
        for (int i = 0; i < in.size(); i++) {
            String id = items.get(i).id();
            if (id == null || !drop.contains(id)) {
                keep.add(in.get(i));
            }
        }
        LogUtils.call("L1 snapshot " + in.size() + " -> " + keep.size());
        return keep;
    }

    /** Returns the list to use (the original object when nothing is dropped). Keyword rule only:
     *  the engine post is a per-tick batch without the full history the flood rule needs. */
    private static Object filterEngineList(Object result) {
        if (!(result instanceof List) || sEngineData == null) {
            return result;
        }
        List<?> in = (List<?>) result;
        DanmakuFilterConfig cfg = DanmakuFilterConfig.get();
        if (!cfg.enabled()) {
            return result;
        }
        DanmakuFilterEngine engine = cfg.engine();
        List<Object> keep = null;
        for (int i = 0; i < in.size(); i++) {
            Object o = in.get(i);
            Object d = readObject(sEngineData, o);
            boolean drop = d != null && engine.matchesKeyword(readString(sEngineText, d));
            if (drop) {
                if (keep == null) {
                    keep = new ArrayList<>(in.size());
                    for (int j = 0; j < i; j++) {
                        keep.add(in.get(j));
                    }
                }
            } else if (keep != null) {
                keep.add(o);
            }
        }
        if (keep == null) {
            return result;
        }
        LogUtils.call("L2 engine post " + in.size() + " -> " + keep.size());
        return keep;
    }

    private static Field findUp(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // keep walking
            } catch (Throwable tr) {
                return null;
            }
        }
        return null;
    }

    private static String readString(Field f, Object o) {
        if (f == null || o == null) {
            return null;
        }
        try {
            Object v = f.get(o);
            return v instanceof String ? (String) v : null;
        } catch (Throwable tr) {
            return null;
        }
    }

    private static long readLong(Field f, Object o) {
        if (f == null || o == null) {
            return 0L;
        }
        try {
            return f.getLong(o);
        } catch (Throwable tr) {
            return 0L;
        }
    }

    private static Object readObject(Field f, Object o) {
        if (f == null || o == null) {
            return null;
        }
        try {
            return f.get(o);
        } catch (Throwable tr) {
            return null;
        }
    }
}
