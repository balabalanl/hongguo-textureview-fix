package com.zcode.hongguofix;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure filtering rules for danmaku: keyword blocking and flood (repeat) collapsing.
 *
 * <p>The engine is stateless per call on purpose. The repository hands us the full merged
 * snapshot every time it is rebuilt, so re-deciding from scratch on each call gives a
 * deterministic result that does not depend on the order in which batches arrived.
 *
 * <p>Text is normalised before matching (whitespace removed, full-width → half-width, lowercase)
 * so that "前 前 前" and "前前前" or "ＡＢＣ" and "abc" count as the same comment.
 */
public final class DanmakuFilterEngine {

    /** One danmaku as seen by the filter. */
    public interface Item {
        String id();

        String text();

        long time();
    }

    private static final class Entry {
        final int index;
        final String norm;
        final long time;

        Entry(int index, String norm, long time) {
            this.index = index;
            this.norm = norm;
            this.time = time;
        }
    }

    private final boolean enabled;
    private final boolean keywordEnabled;
    private final List<String> keywords;
    private final boolean floodEnabled;
    private final int floodWindowMs;
    private final int floodCount;
    private final int floodKeep;

    /**
     * @param enabled        master switch
     * @param keywordEnabled apply the keyword rule
     * @param keywords       raw keywords; each is normalised here
     * @param floodEnabled   apply the flood (repeat) rule
     * @param floodWindowMs  length of the sliding window in milliseconds
     * @param floodCount     a text is "flood" when it appears this many times inside the window
     * @param floodKeep      how many of the copies inside the window are still shown
     */
    public DanmakuFilterEngine(boolean enabled, boolean keywordEnabled, List<String> keywords,
                               boolean floodEnabled, int floodWindowMs, int floodCount, int floodKeep) {
        this.enabled = enabled;
        this.keywordEnabled = keywordEnabled;
        this.keywords = normaliseKeywords(keywords);
        this.floodEnabled = floodEnabled;
        this.floodWindowMs = floodWindowMs;
        this.floodCount = Math.max(2, floodCount);
        this.floodKeep = Math.max(1, floodKeep);
    }

    public DanmakuFilterEngine(DanmakuFilterConfig cfg) {
        this(cfg.enabled(), cfg.keywordEnabled(), cfg.keywords(), cfg.floodEnabled(),
                cfg.floodWindowMs(), cfg.floodCount(), cfg.floodKeep());
    }

    private static List<String> normaliseKeywords(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in == null) {
            return out;
        }
        for (int i = 0; i < in.size(); i++) {
            String k = normalise(in.get(i));
            if (!k.isEmpty() && !out.contains(k)) {
                out.add(k);
            }
        }
        return out;
    }

    /** Decides for a whole batch; returns the ids to drop. */
    public Set<String> decide(List<? extends Item> items) {
        Set<String> drop = new HashSet<>();
        if (!enabled || items == null || items.isEmpty()) {
            return drop;
        }
        int n = items.size();
        String[] norm = new String[n];
        long[] time = new long[n];
        boolean[] keywordHit = new boolean[n];
        for (int i = 0; i < n; i++) {
            Item it = items.get(i);
            String t = it == null ? null : it.text();
            norm[i] = normalise(t);
            time[i] = it == null ? 0L : it.time();
            keywordHit[i] = matchesKeyword(t);
        }
        // Flood rule. The rule only arms itself once a text appears floodCount times in the whole
        // snapshot (so a comment repeated twice is left alone). It then walks the copies in time
        // order: a copy is dropped when floodKeep copies of the same text were already KEPT within
        // the preceding floodWindowMs. Because only kept copies are counted, the surviving copies
        // are always spaced at least floodWindowMs / floodKeep apart, whatever the burst pattern.
        if (floodEnabled) {
            Map<String, List<Entry>> byText = new HashMap<>();
            for (int i = 0; i < n; i++) {
                if (keywordHit[i] || norm[i].isEmpty()) {
                    continue;
                }
                List<Entry> l = byText.get(norm[i]);
                if (l == null) {
                    l = new ArrayList<>();
                    byText.put(norm[i], l);
                }
                l.add(new Entry(i, norm[i], time[i]));
            }
            for (List<Entry> l : byText.values()) {
                if (l.size() < floodCount) {
                    continue;
                }
                l.sort((a, b) -> Long.compare(a.time, b.time));
                ArrayDeque<Long> kept = new ArrayDeque<>();
                for (Entry e : l) {
                    long cutoff = e.time - floodWindowMs;
                    while (!kept.isEmpty() && kept.peekFirst() < cutoff) {
                        kept.pollFirst();
                    }
                    if (kept.size() >= floodKeep) {
                        Item it = items.get(e.index);
                        if (it != null && it.id() != null) {
                            drop.add(it.id());
                        }
                    } else {
                        kept.addLast(e.time);
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (keywordHit[i]) {
                Item it = items.get(i);
                if (it != null && it.id() != null) {
                    drop.add(it.id());
                }
            }
        }
        return drop;
    }

    /** True when the text contains any keyword (both sides normalised). */
    public boolean matchesKeyword(String text) {
        if (!enabled || !keywordEnabled || keywords.isEmpty()) {
            return false;
        }
        String t = normalise(text);
        if (t.isEmpty()) {
            return false;
        }
        for (int i = 0; i < keywords.size(); i++) {
            String k = keywords.get(i);
            if (!k.isEmpty() && t.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Removes whitespace, maps full-width ASCII to half-width, lowercases. */
    public static String normalise(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u200b' || c == '\ufeff') {
                continue;
            }
            if (c >= '\uff01' && c <= '\uff5e') {
                c = (char) (c - '\ufee0'); // full-width → half-width
            }
            if (c == '\u3000') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }
}
