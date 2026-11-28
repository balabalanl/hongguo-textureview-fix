package com.zcode.hongguofix.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.zcode.hongguofix.DanmakuFilterEngine;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Pins the two structural rules the module uses to find its hook points without knowing any
 * obfuscated name. The fake classes below reproduce the generic shapes seen in the real engine.
 */
public class DanmakuFilterHookResolveTest {

    /** The engine's data object: String, String, long, double, int, boolean — in that order. */
    static class EngineData {
        String id;
        String text;
        long time;
        double x;
        int y;
        boolean z;

        EngineData(String id, String text, long time) {
            this.id = id;
            this.text = text;
            this.time = time;
        }
    }

    /** The engine item: wraps one data object (plus whatever else). */
    static class EngineItem {
        final EngineData a;
        boolean shown;

        EngineItem(EngineData a) {
            this.a = a;
        }
    }

    /** The result wrapper another engine method returns — must not be mistaken for the item. */
    static class EndInfo {
        final EngineItem item;
        final boolean wasShown;

        EndInfo(EngineItem item, boolean wasShown) {
            this.item = item;
            this.wasShown = wasShown;
        }
    }

    /** Mirrors DDanmakuEngine's member shapes. Method names are irrelevant to the rule. */
    static class EngineLookalike {
        public final List<EngineItem> whateverName(List<? extends EngineItem> in) {
            return new ArrayList<>(in);
        }

        public final List<EndInfo> other(List<? extends EngineItem> in) {
            List<EndInfo> out = new ArrayList<>();
            for (EngineItem i : in) {
                out.add(new EndInfo(i, true));
            }
            return out;
        }

        public final void dispatch(List<EngineItem> in, Long l, boolean b) {
        }

        public final EngineItem find(String id) {
            return null;
        }

        public static List<EngineItem> staticOne(List<EngineItem> in) {
            return in;
        }

        public final List<?> raw(List in) {
            return in;
        }
    }

    @Test
    public void postMethodIsTheOneWhoseListElementDoesNotChange() {
        Method m = DanmakuFilterHook.findPostMethod(EngineLookalike.class);
        assertNotNull(m);
        assertEquals("whateverName", m.getName());
    }

    @Test
    public void noMatchWhenTwoMethodsShareThePostShape() {
        class Two {
            public final List<EngineItem> a(List<? extends EngineItem> in) {
                return new ArrayList<>(in);
            }

            public final List<EngineItem> b(List<? extends EngineItem> in) {
                return new ArrayList<>(in);
            }
        }
        assertNull(DanmakuFilterHook.findPostMethod(Two.class));
    }

    @Test
    public void noMatchWhenOnlyTheWrapperMethodExists() {
        class OnlyWrapper {
            public final List<EndInfo> other(List<? extends EngineItem> in) {
                return new ArrayList<>();
            }
        }
        assertNull(DanmakuFilterHook.findPostMethod(OnlyWrapper.class));
    }

    @Test
    public void dataObjectIsRecognisedByItsSixFieldShape() {
        DanmakuFilterHook.Holder h = DanmakuFilterHook.Holder.byShape(EngineData.class);
        assertNotNull(h);
        EngineData d = new EngineData("id-1", "前方高能", 12345L);
        DanmakuFilterEngine.Item view = h.view(d);
        assertEquals("id-1", view.id());
        assertEquals("前方高能", view.text());
        assertEquals(12345L, view.time());
        assertEquals("前方高能", h.text(d));
    }

    @Test
    public void shapesThatDoNotMatchAreRejected() {
        assertNull(DanmakuFilterHook.Holder.byShape(EngineItem.class)); // 2 fields
        assertNull(DanmakuFilterHook.Holder.byShape(EndInfo.class)); // 2 fields
        assertNull(DanmakuFilterHook.Holder.byShape(String.class));
        assertNull(DanmakuFilterHook.Holder.byShape(null));

        class WrongType {
            String id;
            String text;
            int time; // int instead of long
            double x;
            int y;
            boolean z;
        }
        assertNull(DanmakuFilterHook.Holder.byShape(WrongType.class));

        class Seven {
            String id;
            String text;
            long time;
            double x;
            int y;
            boolean z;
            Object extra;
        }
        assertNull(DanmakuFilterHook.Holder.byShape(Seven.class));
    }

    /**
     * Documented limitation: the shape rule cannot tell which of the two Strings is the id, so it
     * must only be applied to the engine's data object, whose field order is fixed. That is why
     * {@code Holder.of} (VideoDanmaku) never falls back to the shape rule.
     */
    @Test
    public void shapeRuleCannotDistinguishTheTwoStrings() {
        class Swapped {
            String text;
            String id;
            long time;
            double x;
            int y;
            boolean z;
        }
        DanmakuFilterHook.Holder h = DanmakuFilterHook.Holder.byShape(Swapped.class);
        assertNotNull(h); // accepted by shape...
        Swapped s = new Swapped();
        s.id = "the-id";
        s.text = "the-text";
        assertEquals("the-text", h.view(s).id()); // ...and the two Strings come back swapped
    }

    @Test
    public void staticFieldsAreIgnoredWhenCheckingTheShape() {
        class WithStatic {
            static int counter;
            String id;
            String text;
            long time;
            double x;
            int y;
            boolean z;
        }
        assertNotNull(DanmakuFilterHook.Holder.byShape(WithStatic.class));
    }

    @Test
    public void namedLookupNeverGuessesWhenAKotlinNameIsMissing() {
        // No c / d / y → refused outright rather than resolved by shape (see the class comment).
        class Renamed {
            String id;
            String text;
            long time;
            double x;
            int y;
            boolean z;
        }
        assertNull(DanmakuFilterHook.Holder.of(Renamed.class));

        class MissingText {
            String c;
            long y;
        }
        assertNull(DanmakuFilterHook.Holder.of(MissingText.class));

        class WrongTypeForTime {
            String c;
            String d;
            String y; // must be long
        }
        assertNull(DanmakuFilterHook.Holder.of(WrongTypeForTime.class));
        assertNull(DanmakuFilterHook.Holder.of(null));
    }

    @Test
    public void namedLookupPrefersTheKotlinNames() {
        // VideoDanmaku has dozens of fields; only the three Kotlin names matter for the lookup.
        class KotlinNames {
            String c;   // id
            String d;   // text
            long y;     // time
            String other;
            long otherTime;
            boolean flag;

            KotlinNames() {
                c = "the-id";
                d = "the-text";
                y = 7L;
            }
        }
        DanmakuFilterHook.Holder h = DanmakuFilterHook.Holder.of(KotlinNames.class);
        assertNotNull(h);
        assertEquals("name", h.how);
        KotlinNames k = new KotlinNames();
        assertEquals("the-id", h.view(k).id());
        assertEquals("the-text", h.view(k).text());
        assertEquals(7L, h.view(k).time());
    }

    @Test
    public void holderToStringNamesHowItWasResolved() {
        DanmakuFilterHook.Holder h = DanmakuFilterHook.Holder.byShape(EngineData.class);
        assertEquals("shape", h.how);
        org.junit.Assert.assertTrue(h.toString().startsWith("shape:"));
    }

    @Test
    public void readingANullObjectIsSafe() {
        DanmakuFilterHook.Holder h = DanmakuFilterHook.Holder.byShape(EngineData.class);
        assertNull(h.view(null).id());
        assertNull(h.view(null).text());
        assertEquals(0L, h.view(null).time());
        assertNull(h.text(null));
    }

    @Test
    public void fieldOrderIsDeclarationOrder() throws Exception {
        // The rule relies on getDeclaredFields() reporting declaration order for this class shape.
        Field[] f = EngineData.class.getDeclaredFields();
        String[] names = new String[f.length];
        for (int i = 0; i < f.length; i++) {
            names[i] = f[i].getName();
        }
        org.junit.Assert.assertArrayEquals(new String[]{"id", "text", "time", "x", "y", "z"}, names);
    }
}
