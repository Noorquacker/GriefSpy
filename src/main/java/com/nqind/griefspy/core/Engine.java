package com.nqind.griefspy.core;

import com.nqind.griefspy.model.Constants;
import com.nqind.griefspy.model.Model;
import com.nqind.griefspy.model.ModelBundle;
import com.nqind.griefspy.store.HistoryStore;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * The detector. Any thread may {@link #submit} inputs (the main thread does, from event listeners); everything else
 * runs on one worker thread: {@link #drain()} annotates inputs in arrival order, {@link #tick} scores every
 * player on the 60 s grid and hands warn/ban decisions to the alert sink.
 */
public final class Engine {
    /** Something that happened in the world, captured cheaply on the main thread. */
    public sealed interface Input permits Action, Indirect, Env, Seen {}

    /** A direct place/break by a player (MODEL_SPEC §1). {@code bypass}: player had {@code griefspy.bypass}. */
    public record Action(long ts, String world, int x, int y, int z, boolean isBreak, String block, UUID player, String name,
                         boolean bypass) implements Input {}

    /** A block change caused by a player that is not a direct action (other half of a bed, bone-mealed tree...). */
    public record Indirect(long ts, String world, int x, int y, int z, UUID player, String name) implements Input {}

    /** A non-player block change. */
    public record Env(long ts, String world, int x, int y, int z) implements Input {}

    /** A player joined; {@code firstPlayed} in unix seconds (≤ 0 if the server does not know). */
    public record Seen(UUID player, String name, long firstPlayed) implements Input {}

    private final ModelBundle bundle;
    private final Constants c;
    private final FeatureExtractor fx;
    private final HistoryStore store;
    private final Annotator annotator;
    private final AlertPolicy policy = new AlertPolicy();
    private final Consumer<Alert> sink;
    private final Logger log;
    private final ConcurrentLinkedQueue<Input> queue = new ConcurrentLinkedQueue<>();
    private final Map<UUID, PlayerTimeline> timelines = new HashMap<>();
    private volatile Settings settings;
    private volatile long lastScored;
    private long lastScoredWallClock;
    private long scoredWindows;

    public Engine(ModelBundle bundle, HistoryStore store, Settings settings, OwnerRules rules, PreInstallHistory fallback,
                  Consumer<Alert> sink, Logger log, long now) {
        this.bundle = bundle;
        this.c = bundle.constants;
        this.fx = new FeatureExtractor(bundle);
        this.store = store;
        this.settings = settings;
        this.annotator = new Annotator(c, bundle.materials, store, rules, fallback);
        this.sink = sink;
        this.log = log;
        this.lastScored = Math.floorDiv(now, c.strideS()) * c.strideS();
        publishStatus();
    }

    // ------------------------------------------------------------------ any thread

    public void submit(Input in) {
        queue.add(in);
    }

    public int queued() {
        return queue.size();
    }

    public Settings settings() {
        return settings;
    }

    // ------------------------------------------------------------------ worker thread

    public void configure(Settings s, OwnerRules rules, PreInstallHistory fallback) {
        this.settings = s;
        annotator.setRules(rules);
        annotator.setFallback(fallback);
    }

    /** Annotates everything submitted so far. */
    public void drain() {
        Input in;
        while ((in = queue.poll()) != null) process(in);
    }

    private void process(Input in) {
        switch (in) {
            case Action a -> {
                PlayerTimeline t = timeline(a.player(), a.name());
                t.permBypass = a.bypass();
                DirectEvent e = annotator.playerAction(t.actorId, a.player(), a.name(), a.ts(), a.world(), a.x(), a.y(), a.z(),
                        a.isBreak(), a.block());
                if (e != null) {
                    t.add(e, c.sessionGapS());
                    store.savePlayer(t);
                }
            }
            case Indirect i -> annotator.playerIndirect(store.actorId(i.player(), i.name()), i.ts(), i.world(), i.x(), i.y(), i.z());
            case Env e -> annotator.envChange(e.ts(), e.world(), e.x(), e.y(), e.z());
            case Seen s -> {
                PlayerTimeline t = timeline(s.player(), s.name());
                if (s.firstPlayed() > 0 && (t.firstSeen < 0 || s.firstPlayed() < t.firstSeen)) {
                    t.firstSeen = s.firstPlayed();
                    t.dirty = true;
                    store.savePlayer(t);
                }
            }
        }
    }

    private PlayerTimeline timeline(UUID uuid, String name) {
        PlayerTimeline t = timelines.get(uuid);
        if (t == null) {
            t = new PlayerTimeline(uuid, store.actorId(uuid, name), name);
            store.loadPlayer(t);
            timelines.put(uuid, t);
        } else if (!t.name.equals(name)) {
            store.actorId(uuid, name);
            t.name = name;
            t.dirty = true;
            store.savePlayer(t);
        }
        return t;
    }

    /**
     * Drains the queue and scores every grid point wend ≤ now − graceS not scored yet. The grace period lets actions
     * that happened just before wend reach the queue.
     */
    public void tick(long now, long graceS) {
        drain();
        long target = Math.floorDiv(now - graceS, c.strideS()) * c.strideS();
        for (long wend = lastScored + c.strideS(); wend <= target; wend += c.strideS()) score(wend);
        if (target > lastScored) {
            lastScored = target;
            lastScoredWallClock = now;
            publishStatus();
        }
    }

    /** Scores all players at one grid point and emits alerts. Exposed for tests; {@link #tick} calls it. */
    public void score(long wend) {
        Settings s = settings;
        Model model = bundle.model(s.model());
        for (PlayerTimeline t : timelines.values()) {
            if (!t.hasEventIn(wend - c.strideS(), wend)) continue;
            if (t.permBypass || s.bypassed(t.uuid, t.name)) continue;
            List<PlayerTimeline.Window> windows = t.windows(wend, fx, c);
            if (windows.isEmpty()) continue;
            PlayerTimeline.Window best = null;
            double bestRaw = -1;
            for (PlayerTimeline.Window w : windows) {
                double px = bundle.xgb.predict(w.features()), pl = bundle.logreg.predict(w.features());
                t.addScore(new PlayerTimeline.Score(wend, w.world(), px, pl));
                scoredWindows++;
                double raw = model == bundle.xgb ? px : pl;
                if (raw > bestRaw) {
                    bestRaw = raw;
                    best = w;
                }
                if (s.debug())
                    log.info(String.format(Locale.ROOT, "[debug] %s %s wend=%s n=%d xgb=%.4f logreg=%.4f", t.name, w.world(),
                            clock(wend), w.events().size(), px, pl));
            }
            double smooth = t.smoothed(wend, c.smoothS(), s.model());
            double score = s.smoothed() ? smooth : bestRaw;
            AlertPolicy.Decision d = policy.decide(t.uuid, score, wend, s);
            if (s.debug())
                log.info(String.format(Locale.ROOT, "[debug] %s %s raw=%.4f smoothed=%.4f -> %s", t.name, s.model(), bestRaw, smooth, d));
            if (d == AlertPolicy.Decision.NONE) continue;
            boolean ban = d == AlertPolicy.Decision.BAN;
            sink.accept(new Alert(ban ? Alert.Type.BAN : Alert.Type.WARN, t.uuid, t.name, best.world(), wend, s.model(),
                    s.scoreMode(), score, bestRaw, smooth, ban ? s.banThreshold() : s.warnThreshold(),
                    List.copyOf(best.events()), ban && s.dryRun(), false));
        }
        housekeeping(wend, s);
    }

    private void housekeeping(long wend, Settings s) {
        long eventCutoff = wend - c.windowS(), scoreCutoff = wend - c.smoothS();
        timelines.values().removeIf(t -> {
            t.trim(eventCutoff, scoreCutoff);
            if (t.dirty) store.savePlayer(t);
            if (t.idle()) {
                views.remove(t.name.toLowerCase(Locale.ROOT));
                return true;
            }
            views.put(t.name.toLowerCase(Locale.ROOT), view(t, wend, s));
            return false;
        });
        annotator.trim(eventCutoff, wend);
        policy.trim(wend, s.cooldownS());
    }

    /** Writes buffered history to disk. */
    public void flush() {
        store.flush();
        publishStatus();
    }

    // ------------------------------------------------------------------ reports (any thread)

    /** Immutable per-player summary, republished at every grid minute so commands never wait for the worker. */
    public record PlayerView(UUID uuid, String name, long totalEvents, int days, long firstSeen, boolean bypassed, long asOf,
                             int recentActions, long lastWend, List<PlayerTimeline.Score> lastScores, double smoothXgb,
                             double smoothLogreg) {}

    private final Map<String, PlayerView> views = new ConcurrentHashMap<>();
    private volatile String status = "starting";

    private PlayerView view(PlayerTimeline t, long wend, Settings s) {
        int recent = 0;
        for (DirectEvent e : t.recent) if (e.ts >= wend - c.windowS() && e.ts < wend) recent++;
        long lastWend = Long.MIN_VALUE;
        for (PlayerTimeline.Score sc : t.scores) lastWend = Math.max(lastWend, sc.wend());
        List<PlayerTimeline.Score> last = new ArrayList<>(1);
        for (PlayerTimeline.Score sc : t.scores) if (sc.wend() == lastWend) last.add(sc);
        return new PlayerView(t.uuid, t.name, t.totalEvents, t.days.size(), t.firstSeen, t.permBypass || s.bypassed(t.uuid, t.name),
                wend, recent, lastWend, List.copyOf(last), t.smoothed(lastWend, c.smoothS(), "xgb"),
                t.smoothed(lastWend, c.smoothS(), "logreg"));
    }

    /** Human-readable score report for {@code /griefspy score}; safe to call from any thread. */
    public List<String> report(String name, long now) {
        Settings s = settings;
        List<String> out = new ArrayList<>();
        PlayerView v = views.get(name.toLowerCase(Locale.ROOT));
        if (v == null) {
            out.add("GriefSpy has no recent data for " + name + " (no block actions in tracked worlds in the last few minutes).");
            out.add(thresholdLine(s));
            return out;
        }
        boolean bypassed = v.bypassed() || s.bypassed(v.uuid(), v.name());
        out.add(String.format(Locale.ROOT, "%s (%s): %d direct actions on %d days, first seen %s%s", v.name(), v.uuid(),
                v.totalEvents(), v.days(), v.firstSeen() < 0 ? "?" : clock(v.firstSeen()),
                bypassed ? " [BYPASSED: never scored]" : ""));
        out.add(String.format(Locale.ROOT, "As of %s: %d direct actions in the previous %d min (a window needs >= %d in one world"
                + " and >= 1 in the last minute). Next scoring in %ds.", clock(v.asOf()), v.recentActions(), c.windowS() / 60,
                c.minEvents(), Math.max(0, lastScored + c.strideS() + 2 - now)));
        if (v.lastScores().isEmpty()) {
            out.add("No scored windows in the last " + c.smoothS() / 60 + " min.");
        } else {
            double maxX = 0, maxL = 0;
            for (PlayerTimeline.Score sc : v.lastScores()) {
                out.add(String.format(Locale.ROOT, "Last window ending %s (%ds ago) in %s: raw xgb=%.4f logreg=%.4f",
                        clock(sc.wend()), now - sc.wend(), sc.world(), sc.pXgb(), sc.pLogreg()));
                maxX = Math.max(maxX, sc.pXgb());
                maxL = Math.max(maxL, sc.pLogreg());
            }
            out.add(String.format(Locale.ROOT, "Smoothed (5-min mean): xgb=%.4f logreg=%.4f", v.smoothXgb(), v.smoothLogreg()));
            boolean xgb = s.model().equals("xgb");
            double used = s.smoothed() ? (xgb ? v.smoothXgb() : v.smoothLogreg()) : (xgb ? maxX : maxL);
            String crossed = used >= s.banThreshold() ? "crosses BAN" : used >= s.warnThreshold() ? "crosses WARN" : "below warn";
            out.add(String.format(Locale.ROOT, "Alert score (%s %s) = %.4f -> %s", s.model(), s.scoreMode(), used, crossed));
        }
        out.add(thresholdLine(s));
        return out;
    }

    private String thresholdLine(Settings s) {
        Constants.Thresholds def = c.thresholds(s.model(), s.smoothed());
        return String.format(Locale.ROOT, "Thresholds (%s, %s): warn %.4f%s, ban %.4f%s (constants.json: %.4f / %.4f)%s",
                s.model(), s.scoreMode(), s.warnThreshold(), s.warnEnabled() ? "" : " (off)", s.banThreshold(),
                s.banEnabled() ? "" : " (off)", def.warn(), def.ban(), s.dryRun() ? " [dry-run: never bans]" : "");
    }

    private void publishStatus() {
        status = String.format(Locale.ROOT, "queue=%d trackedPlayers=%d scoredWindows=%d lastScored=%s pre-install history: %s"
                        + " (%d lookups) %s",
                queue.size(), timelines.size(), scoredWindows, lastScoredWallClock == 0 ? "never" : clock(lastScored),
                annotator.fallback() == null ? "none" : annotator.fallback().name(), annotator.fallbackLookups(), store.stats());
    }

    /** Last published engine status line; safe to call from any thread. */
    public String status() {
        return status;
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT)
            .withZone(ZoneId.systemDefault());

    public static String clock(long unixS) {
        return CLOCK.format(Instant.ofEpochSecond(unixS));
    }
}
