package com.zcode.hongguofix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * JVM-only checks of the filtering rules. The engine is plain Java, so these tests need neither
 * a device nor Robolectric.
 */
public class DanmakuFilterEngineTest {

    private static final class It implements DanmakuFilterEngine.Item {
        final String id;
        final String text;
        final long time;

        It(String id, String text, long time) {
            this.id = id;
            this.text = text;
            this.time = time;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String text() {
            return text;
        }

        @Override
        public long time() {
            return time;
        }
    }

    private static DanmakuFilterEngine engine(boolean enabled, boolean keyword, List<String> words,
                                             boolean flood, int windowMs, int count, int keep) {
        return new DanmakuFilterEngine(enabled, keyword, words, flood, windowMs, count, keep);
    }

    /** Keywords only (flood rule off). */
    private static DanmakuFilterEngine keywordEngine(String... words) {
        return engine(true, true, Arrays.asList(words), false, 10000, 4, 1);
    }

    /** Flood rule only (keywords off). */
    private static DanmakuFilterEngine floodEngine(int windowMs, int count, int keep) {
        return engine(true, false, Collections.<String>emptyList(), true, windowMs, count, keep);
    }

    private static List<DanmakuFilterEngine.Item> items(It... its) {
        return new ArrayList<>(Arrays.<DanmakuFilterEngine.Item>asList(its));
    }

    @Test
    public void keywordDropsOnlyMatchingComments() {
        Set<String> drop = keywordEngine("广告", "加微信").decide(items(
                new It("1", "这剧不错", 1000),
                new It("2", "这是广告", 2000),
                new It("3", "想看加微信", 3000),
                new It("4", "好看", 4000)));
        assertEquals(2, drop.size());
        assertTrue(drop.contains("2"));
        assertTrue(drop.contains("3"));
        assertFalse(drop.contains("1"));
        assertFalse(drop.contains("4"));
    }

    @Test
    public void keywordIgnoresWhitespaceInsideTheComment() {
        DanmakuFilterEngine e = keywordEngine("加微信");
        assertTrue(e.matchesKeyword("加 微 信"));
        assertTrue(e.matchesKeyword("加\u3000微\u200b信"));
        assertTrue(e.matchesKeyword("前面加微信后面"));
        assertFalse(e.matchesKeyword("完全无关"));
        assertFalse(e.matchesKeyword(null));
        assertFalse(e.matchesKeyword(""));
    }

    @Test
    public void keywordIgnoresFullWidthAndCase() {
        DanmakuFilterEngine e = keywordEngine("abc");
        assertTrue(e.matchesKeyword("xxABCyy"));
        assertTrue(e.matchesKeyword("ＡＢＣ"));
        assertTrue(e.matchesKeyword("ＡｂＣ"));
        assertFalse(e.matchesKeyword("abd"));
    }

    @Test
    public void keywordIsNormalisedToo() {
        // A keyword typed with full-width letters still matches half-width text.
        DanmakuFilterEngine e = keywordEngine(" Ａ Ｂ Ｃ ");
        assertTrue(e.matchesKeyword("xxabcyy"));
    }

    @Test
    public void blankKeywordsAreIgnored() {
        DanmakuFilterEngine e = keywordEngine("", "   ", "\n");
        assertFalse(e.matchesKeyword("任何内容"));
    }

    @Test
    public void floodKeepsOnlyTheFirstCopiesInEachWindow() {
        // window 10 s, threshold 4, keep 1 → of four identical comments in the window keep the first
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "前方高能", 1000),
                new It("b", "前方高能", 2000),
                new It("c", "前方高能", 3000),
                new It("d", "前方高能", 4000),
                new It("e", "不一样", 2500)));
        assertEquals(3, drop.size());
        assertFalse(drop.contains("a"));
        assertFalse(drop.contains("e"));
        assertTrue(drop.containsAll(Arrays.asList("b", "c", "d")));
    }

    @Test
    public void floodBelowThresholdLeavesEverything() {
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "前方高能", 1000),
                new It("b", "前方高能", 2000),
                new It("c", "前方高能", 3000)));
        assertTrue(drop.isEmpty());
    }

    @Test
    public void floodKeepTwo() {
        Set<String> drop = floodEngine(10000, 4, 2).decide(items(
                new It("a", "哈哈哈", 1000),
                new It("b", "哈哈哈", 2000),
                new It("c", "哈哈哈", 3000),
                new It("d", "哈哈哈", 4000),
                new It("e", "哈哈哈", 5000)));
        assertEquals(3, drop.size());
        assertFalse(drop.contains("a"));
        assertFalse(drop.contains("b"));
        assertTrue(drop.containsAll(Arrays.asList("c", "d", "e")));
    }

    @Test
    public void floodWindowIsRolling() {
        // 1 s window: no four copies ever fall inside the same window
        Set<String> drop = floodEngine(1000, 4, 1).decide(items(
                new It("a", "x", 0),
                new It("b", "x", 5000),
                new It("c", "x", 10000),
                new It("d", "x", 15000)));
        assertTrue(drop.isEmpty());
    }

    @Test
    public void floodRestartsAfterTheWindow() {
        // window 10 s, threshold 4, keep 1: two separate bursts each keep their first comment
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "x", 0),
                new It("b", "x", 1000),
                new It("c", "x", 2000),
                new It("d", "x", 3000),
                new It("e", "x", 60000),
                new It("f", "x", 61000),
                new It("g", "x", 62000),
                new It("h", "x", 63000)));
        assertEquals(6, drop.size());
        assertFalse(drop.contains("a"));
        assertFalse(drop.contains("e"));
    }

    @Test
    public void floodWindowSlidesRatherThanRestartingAtFixedEdges() {
        // window 10 s, threshold 4, keep 1. A burst from 8 s to 15 s straddles the fixed edge at
        // 10 s; the first copy (8 s) is kept and the one at 15 s is only 7 s after it, so it is
        // dropped as well. A fixed 0-10 / 10-20 windowing would have kept 15 s as a new start.
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "x", 8000),
                new It("b", "x", 9000),
                new It("c", "x", 11000),
                new It("d", "x", 15000)));
        assertEquals(3, drop.size());
        assertFalse(drop.contains("a"));
        assertTrue(drop.containsAll(Arrays.asList("b", "c", "d")));
    }

    @Test
    public void floodKeepTwoSpacesSurvivorsByHalfAWindow() {
        // window 10 s, keep 2: at most two copies inside any 10 s stretch
        Set<String> drop = floodEngine(10000, 4, 2).decide(items(
                new It("a", "x", 0),
                new It("b", "x", 1000),
                new It("c", "x", 2000),
                new It("d", "x", 3000),
                new It("e", "x", 9000),
                new It("f", "x", 10500)));
        assertEquals(3, drop.size());
        assertFalse(drop.contains("a"));
        assertFalse(drop.contains("b"));
        assertFalse(drop.contains("f")); // a (0 s) has left the window by 10.5 s → room again
        assertTrue(drop.containsAll(Arrays.asList("c", "d", "e")));
    }

    @Test
    public void floodTreatsSpacingVariantsAsTheSameText() {
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "前方高能", 1000),
                new It("b", "前方 高能", 2000),
                new It("c", "前方高能 ", 3000),
                new It("d", "前方高能", 4000)));
        assertEquals(3, drop.size());
        assertFalse(drop.contains("a"));
    }

    @Test
    public void differentTextsDoNotCountTowardsEachOther() {
        Set<String> drop = floodEngine(10000, 4, 1).decide(items(
                new It("a", "好", 1000),
                new It("b", "很好", 1000),
                new It("c", "太好", 1000),
                new It("d", "真好", 1000)));
        assertTrue(drop.isEmpty());
    }

    @Test
    public void resultDoesNotDependOnArrivalOrder() {
        // The repository may rebuild the snapshot with items in any order; sorting by time first
        // makes the decision depend only on the content.
        DanmakuFilterEngine e = floodEngine(10000, 4, 1);
        Set<String> ordered = e.decide(items(
                new It("a", "x", 1000), new It("b", "x", 2000), new It("c", "x", 3000), new It("d", "x", 4000)));
        Set<String> shuffled = e.decide(items(
                new It("d", "x", 4000), new It("b", "x", 2000), new It("a", "x", 1000), new It("c", "x", 3000)));
        assertEquals(ordered, shuffled);
        assertEquals(3, shuffled.size());
        assertFalse(shuffled.contains("a"));
    }

    @Test
    public void disabledEngineDropsNothing() {
        DanmakuFilterEngine e = engine(false, true, Arrays.asList("广告"), true, 10000, 2, 1);
        assertTrue(e.decide(items(new It("a", "广告", 1), new It("b", "广告", 2), new It("c", "广告", 3))).isEmpty());
        assertFalse(e.matchesKeyword("广告"));
    }

    @Test
    public void keywordRuleOffDropsNothingByKeyword() {
        DanmakuFilterEngine e = engine(true, false, Arrays.asList("广告"), false, 10000, 2, 1);
        assertTrue(e.decide(items(new It("a", "广告", 1), new It("b", "广告", 2))).isEmpty());
        assertFalse(e.matchesKeyword("广告"));
    }

    @Test
    public void keywordHitIsDroppedEvenBelowFloodThreshold() {
        DanmakuFilterEngine e = engine(true, true, Arrays.asList("广告"), true, 10000, 4, 1);
        Set<String> drop = e.decide(items(
                new It("a", "广告", 1000),
                new It("b", "广告", 2000)));
        assertEquals(2, drop.size());
    }

    @Test
    public void nullAndEmptyInputAreSafe() {
        DanmakuFilterEngine e = engine(true, true, Arrays.asList("广告"), true, 10000, 2, 1);
        assertTrue(e.decide(null).isEmpty());
        assertTrue(e.decide(Collections.<DanmakuFilterEngine.Item>emptyList()).isEmpty());
        List<DanmakuFilterEngine.Item> withNull = new ArrayList<>();
        withNull.add(null);
        assertTrue(e.decide(withNull).isEmpty());
    }

    @Test
    public void nullIdIsNeverReportedAsDropped() {
        DanmakuFilterEngine e = floodEngine(10000, 2, 1);
        Set<String> drop = e.decide(items(
                new It(null, "x", 1000),
                new It(null, "x", 2000)));
        assertTrue(drop.isEmpty());
    }

    @Test
    public void normaliseExamples() {
        assertEquals("abc", DanmakuFilterEngine.normalise(" Ａ Ｂ Ｃ "));
        assertEquals("加微信", DanmakuFilterEngine.normalise("加\u3000微 信"));
        assertEquals("", DanmakuFilterEngine.normalise(null));
        assertEquals("哈哈哈", DanmakuFilterEngine.normalise("哈哈哈\n"));
        assertEquals("!!!", DanmakuFilterEngine.normalise("！！！"));
    }
}
