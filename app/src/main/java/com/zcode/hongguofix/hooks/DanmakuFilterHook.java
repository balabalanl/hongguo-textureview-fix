package com.zcode.hongguofix.hooks;

import com.zcode.hongguofix.DanmakuFilterConfig;
import com.zcode.hongguofix.DanmakuFilterEngine;
import com.zcode.hongguofix.LogUtils;
import com.zcode.hongguofix.ReflectUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/**
 * Feature 2 — danmaku filter: drop keyword matches and repeated flood comments.
 *
 * <p>Data flow (verified in 7.4.5.32 and 7.4.7.32; the obfuscated names differ, the flow does not):
 * <pre>
 * DanmakuRequestHelper.b(timeMs, from, cursor, cb)          ← network, time-window paging
 *   └ DanmakuDataRepository.h(old, new, start, end)          onNewDanmakuDataArrived
 *       └ merge → dedupe by id → full snapshot
 * KmpVideoDanmakuController.c(playheadMs)
 *   └ DanmakuDataRepository.f(long)      ← HOOK (L1): snapshot → items due at the playhead
 *       └ for each: DDanmakuEngine.p(listOf(item))   ← HOOK (L2): keyword safety net
 *           └ DDanmakuRLScrollLayer → Compose
 * </pre>
 *
 * <p><b>Stability.</b> No obfuscated package or class name appears in this file:
 * <ul>
 *   <li>{@code DanmakuDataRepository} keeps its name and {@code f(long)} overrides an interface
 *       method ({@code repository.a0#f}), so R8 cannot rename it;</li>
 *   <li>{@code VideoDanmaku} keeps its name; its id/text/time fields are resolved by name first
 *       and by shape as a fallback (see {@link Holder});</li>
 *   <li>{@code DDanmakuEngine} keeps its name; its post method is the one whose generic return
 *       type is {@code List<X>} for a single List parameter, which tells it apart from the
 *       end-reason list method;</li>
 *   <li>the engine's data object is recognised by its fixed 6-field shape.</li>
 * </ul>
 */
public final class DanmakuFilterHook {

    private static final String CLS_REPOSITORY =
            "com.dragon.community.kmp_video_danmaku.repository.DanmakuDataRepository";
    private static final String CLS_VIDEO_DANMAKU =
            "com.dragon.community.kmp_video_danmaku.model.VideoDanmaku";
    private static final String CLS_ENGINE = "com.bytedance.kmp.danmaku.engine.core.DDanmakuEngine";

    private DanmakuFilterHook() {
    }

    public static boolean install(XposedInterface xposed, ClassLoader cl) {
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
     * L1 — primary: the repository query the feed loop calls to get the items due at the playhead.
     * It returns a fresh list, so filtering here never touches the repository's own snapshot and a
     * dropped item can never reach the engine. The full "due by now" list arrives on every tick,
     * which is what the flood rule needs to see every copy of a repeated comment.
     * Stability: HIGH (interface override, unobfuscatable name).
     */
    private static boolean installL1(XposedInterface xposed, ClassLoader cl) {
        Class<?> repo = ReflectUtils.findClass(CLS_REPOSITORY, cl);
        Class<?> item = ReflectUtils.findClass(CLS_VIDEO_DANMAKU, cl);
        if (repo == null || item == null) {
            return false;
        }
        Method target = ReflectUtils.findMethod(repo, "f", long.class);
        if (target == null || target.getReturnType() != List.class) {
            LogUtils.fail("Feature2 L1 " + CLS_REPOSITORY + "#f(long) not found");
            return false;
        }
        final Holder holder = Holder.of(item);
        if (holder == null) {
            LogUtils.fail("Feature2 L1 VideoDanmaku id/text/time fields not resolved");
            return false;
        }
        try {
            xposed.hook(target).setId("f2-l1").intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object filtered = filterDueList(result, holder);
                    return filtered != result ? filtered : result;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature2 L1 filter failed", tr);
                    return result;
                }
            });
            LogUtils.resolve("Feature2 L1 " + CLS_REPOSITORY + "#f(long) stability=HIGH"
                    + " [" + holder + "]");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature2 L1 hook failed", tr);
            return false;
        }
    }

    /**
     * L2 — safety net at the engine's post entry.
     * The feed loop posts one item at a time, so only the keyword rule applies here; the flood rule
     * needs the whole history and lives in L1.
     *
     * <p>The post method is identified by its generic shape: it takes a {@code List<? extends T>}
     * and returns a {@code List<T>} of the <em>same</em> element type. The engine has exactly one
     * other {@code (List) → List} method, which takes items and returns a different wrapper type,
     * so it is excluded (verified in 7.4.5.32 and 7.4.7.32).
     * Stability: MEDIUM (class name kept, member located by generic signature).
     */
    private static boolean installL2(XposedInterface xposed, ClassLoader cl) {
        Class<?> engine = ReflectUtils.findClass(CLS_ENGINE, cl);
        if (engine == null) {
            return false;
        }
        Method post = findPostMethod(engine);
        if (post == null) {
            LogUtils.d("Feature2 L2 " + CLS_ENGINE + " post method not unique");
            return false;
        }
        Class<?> itemType = listElement(post.getGenericReturnType());
        return hookPost(xposed, post, itemType);
    }

    /**
     * The engine's post method: the single non-static {@code (List<? extends T>) → List<T>}.
     * Package-private so the JVM tests can pin the selection rule against look-alike methods.
     *
     * @return the method, or null when there is not exactly one match.
     */
    static Method findPostMethod(Class<?> engine) {
        Method found = null;
        int n = 0;
        for (Method m : engine.getDeclaredMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != List.class || m.getReturnType() != List.class
                    || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?> in = listElement(m.getGenericParameterTypes()[0]);
            Class<?> out = listElement(m.getGenericReturnType());
            if (in == null || out == null || in != out || List.class.isAssignableFrom(in)) {
                continue; // keep only (List<? extends T>) → List<T>
            }
            n++;
            found = m;
        }
        return n == 1 ? found : null;
    }

    private static boolean hookPost(XposedInterface xposed, Method post, Class<?> itemType) {
        // The item wraps the data object; the data object has the fixed 6-field shape.
        Field dataField = null;
        Holder dataHolder = null;
        for (Field f : itemType.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                continue;
            }
            Holder h = Holder.byShape(f.getType());
            if (h != null) {
                dataField = f;
                dataHolder = h;
                break;
            }
        }
        if (dataField == null) {
            LogUtils.fail("Feature2 L2 engine item data field not found on " + itemType.getName());
            return false;
        }
        dataField.setAccessible(true);
        final Field fData = dataField;
        final Holder fHolder = dataHolder;
        try {
            xposed.hook(post).setId("f2-l2").intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object filtered = filterEngineList(result, fData, fHolder);
                    return filtered != result ? filtered : result;
                } catch (Throwable tr) {
                    LogUtils.fail("Feature2 L2 filter failed", tr);
                    return result;
                }
            });
            LogUtils.resolve("Feature2 L2 " + CLS_ENGINE + "#" + post.getName() + "(List) stability=MEDIUM"
                    + " [" + fHolder + "]");
            return true;
        } catch (Throwable tr) {
            LogUtils.fail("Feature2 L2 hook failed", tr);
            return false;
        }
    }

    /** Element type of a {@code List<X>} or {@code List<? extends X>} type, or null. */
    private static Class<?> listElement(Type t) {
        if (!(t instanceof ParameterizedType)) {
            return null;
        }
        Type[] args = ((ParameterizedType) t).getActualTypeArguments();
        if (args.length != 1) {
            return null;
        }
        Type a = args[0];
        if (a instanceof WildcardType) { // List<? extends X>
            Type[] upper = ((WildcardType) a).getUpperBounds();
            if (upper.length != 1) {
                return null;
            }
            a = upper[0];
        }
        if (a instanceof ParameterizedType) {
            a = ((ParameterizedType) a).getRawType();
        }
        return a instanceof Class ? (Class<?>) a : null;
    }

    // ------------------------------------------------------------------ filtering

    /** Returns the list to use (the original object when nothing is dropped). */
    private static Object filterDueList(Object result, Holder h) {
        if (!(result instanceof List)) {
            return result;
        }
        List<?> in = (List<?>) result;
        DanmakuFilterConfig cfg = DanmakuFilterConfig.get();
        if (!cfg.enabled() || in.isEmpty()) {
            return result;
        }
        List<DanmakuFilterEngine.Item> items = new ArrayList<>(in.size());
        for (final Object o : in) {
            items.add(h.view(o));
        }
        Set<String> drop = cfg.engine().decide(items);
        if (drop.isEmpty()) {
            return result;
        }
        List<Object> keep = new ArrayList<>(in.size());
        for (int i = 0; i < in.size(); i++) {
            String id = items.get(i).id();
            if (id == null || !drop.contains(id)) {
                keep.add(in.get(i));
            }
        }
        LogUtils.call("L1 due list " + in.size() + " -> " + keep.size());
        return keep;
    }

    /** Returns the list to use (the original object when nothing is dropped). Keyword rule only. */
    private static Object filterEngineList(Object result, Field dataField, Holder h) {
        if (!(result instanceof List)) {
            return result;
        }
        List<?> in = (List<?>) result;
        DanmakuFilterConfig cfg = DanmakuFilterConfig.get();
        if (!cfg.enabled() || in.isEmpty()) {
            return result;
        }
        DanmakuFilterEngine engine = cfg.engine();
        List<Object> keep = null;
        for (int i = 0; i < in.size(); i++) {
            Object o = in.get(i);
            boolean drop = false;
            try {
                Object d = dataField.get(o);
                drop = d != null && engine.matchesKeyword(h.text(d));
            } catch (Throwable tr) {
                // unreadable item: keep it rather than guessing
            }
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

    // ------------------------------------------------------------------ field resolution

    /**
     * The id / text / time fields of a danmaku holder.
     *
     * <p>Two different lookups, used on two different classes:
     * <ul>
     *   <li>{@link #of(Class)} for {@code VideoDanmaku}: by the names the Kotlin compiler gives
     *       the fields ({@code c}, {@code d}, {@code y} — the same in 7.4.5.32 and 7.4.7.32).
     *       There is deliberately <em>no</em> shape fallback here: id and text are both Strings,
     *       so a shape rule cannot tell them apart, and mixing them up would silently disable
     *       keyword filtering or collapse every same-text comment. A missing name is reported
     *       and the hook is skipped instead.</li>
     *   <li>{@link #byShape(Class)} for the engine's small data object: a class with exactly the
     *       instance fields {@code String, String, long, double, int, boolean}, in that order,
     *       into which the app copies {@code id, text, time}. Six fields with that type sequence
     *       is specific enough inside the engine item, which has only one such field.</li>
     * </ul>
     */
    static final class Holder {
        final Field id;
        final Field text;
        final Field time;
        final String how;

        private Holder(Field id, Field text, Field time, String how) {
            this.id = id;
            this.text = text;
            this.time = time;
            this.how = how;
            for (Field f : new Field[]{id, text, time}) {
                f.setAccessible(true);
            }
        }

        /** By Kotlin field names only; null when any of them is missing (never guesses). */
        static Holder of(Class<?> videoDanmaku) {
            if (videoDanmaku == null) {
                return null;
            }
            Field id = field(videoDanmaku, String.class, "c");
            Field text = field(videoDanmaku, String.class, "d");
            Field time = field(videoDanmaku, long.class, "y");
            if (id == null || text == null || time == null) {
                return null;
            }
            return new Holder(id, text, time, "name");
        }

        /** A class with exactly String, String, long, double, int, boolean instance fields, in order. */
        static Holder byShape(Class<?> cls) {
            if (cls == null) {
                return null;
            }
            List<Field> instance = new ArrayList<>();
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                    continue;
                }
                instance.add(f);
            }
            Class<?>[] shape = {String.class, String.class, long.class, double.class, int.class, boolean.class};
            if (instance.size() != shape.length) {
                return null;
            }
            for (int i = 0; i < shape.length; i++) {
                if (instance.get(i).getType() != shape[i]) {
                    return null;
                }
            }
            return new Holder(instance.get(0), instance.get(1), instance.get(2), "shape");
        }

        private static Field field(Class<?> cls, Class<?> type, String name) {
            try {
                Field f = cls.getDeclaredField(name);
                return f.getType() == type ? f : null;
            } catch (NoSuchFieldException e) {
                return null;
            }
        }

        DanmakuFilterEngine.Item view(final Object o) {
            return new DanmakuFilterEngine.Item() {
                @Override
                public String id() {
                    return Holder.this.string(Holder.this.id, o);
                }

                @Override
                public String text() {
                    return Holder.this.string(Holder.this.text, o);
                }

                @Override
                public long time() {
                    return Holder.this.time(Holder.this.time, o);
                }
            };
        }

        String text(Object o) {
            return string(text, o);
        }

        private static String string(Field f, Object o) {
            if (o == null) {
                return null;
            }
            try {
                Object v = f.get(o);
                return v instanceof String ? (String) v : null;
            } catch (Throwable tr) {
                return null;
            }
        }

        private static long time(Field f, Object o) {
            if (o == null) {
                return 0L;
            }
            try {
                return f.getLong(o);
            } catch (Throwable tr) {
                return 0L;
            }
        }

        @Override
        public String toString() {
            return how + ":" + id.getDeclaringClass().getSimpleName() + "." + id.getName()
                    + "/" + text.getName() + "/" + time.getName();
        }
    }
}
