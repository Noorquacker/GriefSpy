package com.nqind.griefspy.core;

import com.nqind.griefspy.model.Constants;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Per-player state: the player's persistent history counters (all worlds), the recent direct events needed for
 * windows, and recent window scores for smoothing. Not thread-safe; owned by the engine's worker thread.
 */
public final class PlayerTimeline {
    /** One scored window. */
    public record Score(long wend, String world, double pXgb, double pLogreg) {
        public double p(String model) {
            return model.equals("logreg") ? pLogreg : pXgb;
        }
    }

    /** A window ready for scoring. */
    public record Window(String world, long wend, double[] features, List<DirectEvent> events) {}

    public final UUID uuid;
    public final int actorId;
    public String name;

    // ---- persistent history (MODEL_SPEC §3 "History features") ----
    /** First time the server saw the player (unix s), −1 if unknown. */
    public long firstSeen = -1;
    public long totalEvents;
    public long totalBreakOther;
    public final TreeSet<Long> days = new TreeSet<>();
    public long lastTs = Long.MIN_VALUE;
    public long sessionStart;
    /** Set when persistent fields change; cleared by the store after writing. */
    public boolean dirty;
    /** Days added since the last flush. */
    public final List<Long> newDays = new ArrayList<>();

    // ---- in-memory only ----
    final ArrayDeque<DirectEvent> recent = new ArrayDeque<>();
    final ArrayDeque<Score> scores = new ArrayDeque<>();
    /** Whether the player had the bypass permission at their latest action. */
    public boolean permBypass;

    public PlayerTimeline(UUID uuid, int actorId, String name) {
        this.uuid = uuid;
        this.actorId = actorId;
        this.name = name;
    }

    /** Appends a direct event (events arrive in time order). */
    public void add(DirectEvent e, long sessionGapS) {
        if (lastTs == Long.MIN_VALUE || e.ts - lastTs > sessionGapS) sessionStart = e.ts;
        e.sessionStart = sessionStart;
        lastTs = Math.max(lastTs, e.ts);
        if (firstSeen < 0) firstSeen = e.ts;
        totalEvents++;
        if (e.isOtherBreak()) totalBreakOther++;
        if (days.add(Math.floorDiv(e.ts, 86400L))) newDays.add(Math.floorDiv(e.ts, 86400L));
        recent.addLast(e);
        dirty = true;
    }

    /** True if any recent direct event has ts in [from, to). */
    public boolean hasEventIn(long from, long to) {
        for (Iterator<DirectEvent> it = recent.descendingIterator(); it.hasNext(); ) {
            DirectEvent e = it.next();
            if (e.ts < from) return false;
            if (e.ts < to) return true;
        }
        return false;
    }

    /** History as of ws = wend − window_s. Requires every event with ts ≥ ws to still be in {@link #recent}. */
    public FeatureExtractor.History history(long wend, long windowS) {
        long ws = wend - windowS;
        long laterEvents = 0, laterOther = 0, session = sessionStart;
        boolean sessionFound = false;
        for (Iterator<DirectEvent> it = recent.descendingIterator(); it.hasNext(); ) {
            DirectEvent e = it.next();
            if (!sessionFound && e.ts < wend) {
                session = e.sessionStart;
                sessionFound = true;
            }
            if (e.ts < ws) break; // time-ordered: everything further back is prior history
            laterEvents++;
            if (e.isOtherBreak()) laterOther++;
        }
        long priorDays = days.headSet(Math.floorDiv(ws, 86400L)).size();
        return new FeatureExtractor.History(firstSeen, totalEvents - laterEvents, priorDays, totalBreakOther - laterOther, session);
    }

    /**
     * Windows at {@code wend} (MODEL_SPEC §3): one per world with ≥ 1 direct event in [wend − stride, wend) and
     * ≥ min_events direct events in [wend − window, wend).
     */
    public List<Window> windows(long wend, FeatureExtractor fx, Constants c) {
        long ws = wend - c.windowS(), recentFrom = wend - c.strideS();
        Map<String, List<DirectEvent>> byWorld = new LinkedHashMap<>();
        Map<String, Boolean> active = new LinkedHashMap<>();
        for (DirectEvent e : recent) {
            if (e.ts < ws || e.ts >= wend) continue;
            byWorld.computeIfAbsent(e.world, k -> new ArrayList<>()).add(e);
            if (e.ts >= recentFrom) active.put(e.world, true);
        }
        List<Window> out = new ArrayList<>(1);
        FeatureExtractor.History h = null;
        for (var en : byWorld.entrySet()) {
            if (!active.containsKey(en.getKey()) || en.getValue().size() < c.minEvents()) continue;
            if (h == null) h = history(wend, c.windowS());
            out.add(new Window(en.getKey(), wend, fx.compute(en.getValue(), wend, h), en.getValue()));
        }
        return out;
    }

    public void addScore(Score s) {
        scores.addLast(s);
    }

    /** Mean of the raw scores (all worlds) of windows with wend' in (wend − smooth_s, wend]; NaN if none. */
    public double smoothed(long wend, long smoothS, String model) {
        double sum = 0;
        int n = 0;
        for (Score s : scores) {
            if (s.wend() > wend - smoothS && s.wend() <= wend) {
                sum += s.p(model);
                n++;
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    public List<Score> scores() {
        return List.copyOf(scores);
    }

    public List<DirectEvent> recentEvents() {
        return List.copyOf(recent);
    }

    /** Drops events with ts &lt; eventCutoff and scores with wend ≤ scoreCutoff. */
    public void trim(long eventCutoff, long scoreCutoff) {
        while (!recent.isEmpty() && recent.peekFirst().ts < eventCutoff) recent.removeFirst();
        while (!scores.isEmpty() && scores.peekFirst().wend() <= scoreCutoff) scores.removeFirst();
    }

    /** Nothing in memory that is not also on disk. */
    public boolean idle() {
        return recent.isEmpty() && scores.isEmpty() && !dirty;
    }
}
