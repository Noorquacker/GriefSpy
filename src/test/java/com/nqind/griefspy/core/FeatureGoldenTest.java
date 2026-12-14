package com.nqind.griefspy.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nqind.griefspy.Golden;
import com.nqind.griefspy.model.Constants;
import com.nqind.griefspy.model.ModelBundle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance (b): feeding each golden player's annotated events through the plugin's window/feature code reproduces
 * {@code windows_final} (same wends, features within 1e-6). Events are replayed the way the live engine sees them:
 * in time order, scored on the 60 s grid, trimmed after each grid point; {@code lagS} > 0 additionally delivers the
 * events of the first seconds after wend before scoring (the scorer runs a little after the minute).
 */
class FeatureGoldenTest {
    private static final ModelBundle B = ModelBundle.load();
    private static final Constants C = B.constants;
    private static final FeatureExtractor FX = new FeatureExtractor(B);

    static Stream<Object[]> cases() {
        List<Object[]> out = new ArrayList<>();
        for (String p : Golden.PLAYERS) {
            out.add(new Object[]{p, 0L});
            out.add(new Object[]{p, 5L});
        }
        return out.stream();
    }

    @ParameterizedTest(name = "{0} lag={1}s")
    @MethodSource("cases")
    void replayReproducesFinalWindows(String player, long lagS) {
        JsonObject g = Golden.events(player);
        List<DirectEvent> events = new ArrayList<>();
        for (JsonElement e : g.getAsJsonArray("events")) events.add(Golden.event(e.getAsJsonObject()));
        events.sort(Comparator.comparingLong(e -> e.ts));

        PlayerTimeline t = new PlayerTimeline(UUID.randomUUID(), 1, player);
        t.firstSeen = g.get("first_seen").getAsLong();
        TreeSet<Long> wends = new TreeSet<>();
        for (DirectEvent e : events) wends.add(Math.floorDiv(e.ts, C.strideS()) * C.strideS() + C.strideS());

        Map<String, double[]> got = new LinkedHashMap<>();
        int next = 0;
        for (long wend : wends) {
            while (next < events.size() && events.get(next).ts < wend + lagS) t.add(events.get(next++), C.sessionGapS());
            for (PlayerTimeline.Window w : t.windows(wend, FX, C)) got.put(w.world() + "@" + w.wend(), w.features());
            t.trim(wend - C.windowS(), wend - C.smoothS());
        }

        Map<String, JsonObject> expected = new LinkedHashMap<>();
        for (JsonElement e : g.getAsJsonArray("windows_final")) {
            JsonObject o = e.getAsJsonObject();
            expected.put(o.get("world").getAsString() + "@" + o.get("wend").getAsLong(), o);
        }
        assertEquals(expected.keySet(), got.keySet(), "window ends differ for " + player);
        double max = 0;
        String worst = "";
        for (var en : expected.entrySet()) {
            double[] f = got.get(en.getKey());
            for (int i = 0; i < B.features.size(); i++) {
                String name = B.features.get(i);
                double err = Math.abs(f[i] - en.getValue().get(name).getAsDouble());
                if (err > max) {
                    max = err;
                    worst = name + " @ " + en.getKey();
                }
            }
        }
        System.out.printf("[golden features] %-8s lag=%ds: %d events, %d windows, max |dx|=%.3e (%s)%n", player, lagS,
                events.size(), got.size(), max, worst);
        double maxErr = max;
        String w = worst;
        assertTrue(maxErr < 1e-6, () -> player + ": max error " + maxErr + " at " + w);
    }
}
