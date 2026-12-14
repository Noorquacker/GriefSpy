package com.nqind.griefspy.core;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static com.nqind.griefspy.core.AlertPolicy.Decision.BAN;
import static com.nqind.griefspy.core.AlertPolicy.Decision.NONE;
import static com.nqind.griefspy.core.AlertPolicy.Decision.WARN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Smoothing, thresholds, cooldown, bypass and world settings. */
class PolicyTest {
    static Settings settings(double warn, double ban, long cooldownS) {
        return new Settings("xgb", true, warn, ban, true, true, cooldownS, false, false, Set.of("*"), Set.of());
    }

    @Test
    void smoothedIsTheMeanOverTheLastFiveMinutesAcrossWorlds() {
        PlayerTimeline t = new PlayerTimeline(UUID.randomUUID(), 1, "p");
        for (long w = 60; w <= 600; w += 60) t.addScore(new PlayerTimeline.Score(w, "a", w / 600.0, 1 - w / 600.0));
        t.addScore(new PlayerTimeline.Score(600, "b", 0.0, 0.0));
        // wend in (300, 600]: 360, 420, 480, 540, 600 in world a plus 600 in world b
        assertEquals((0.6 + 0.7 + 0.8 + 0.9 + 1.0 + 0.0) / 6, t.smoothed(600, 300, "xgb"), 1e-12);
        assertEquals((0.4 + 0.3 + 0.2 + 0.1 + 0.0 + 0.0) / 6, t.smoothed(600, 300, "logreg"), 1e-12);
        assertEquals(0.1, t.smoothed(60, 300, "xgb"), 1e-12, "only one window so far");
        assertTrue(Double.isNaN(t.smoothed(1000, 300, "xgb")), "no windows in (700, 1000]");
        t.trim(0, 600 - 300); // what Engine.housekeeping does at wend 600
        assertEquals((0.6 + 0.7 + 0.8 + 0.9 + 1.0 + 0.0) / 6, t.smoothed(600, 300, "xgb"), 1e-12, "trim keeps what smoothing needs");
    }

    @Test
    void thresholdsAndCooldown() {
        AlertPolicy p = new AlertPolicy();
        Settings s = settings(0.2, 0.5, 900);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertEquals(NONE, p.decide(a, 0.19, 0, s));
        assertEquals(WARN, p.decide(a, 0.2, 60, s), "threshold is inclusive");
        assertEquals(NONE, p.decide(a, 0.4, 120, s), "warn cooldown");
        assertEquals(WARN, p.decide(b, 0.3, 120, s), "cooldown is per player");
        assertEquals(BAN, p.decide(a, 0.5, 180, s), "a warning does not hold back a ban");
        assertEquals(NONE, p.decide(a, 0.9, 240, s), "ban cooldown");
        assertEquals(NONE, p.decide(a, 0.3, 240, s), "a ban also counts as a warning");
        assertEquals(WARN, p.decide(a, 0.3, 180 + 900, s), "cooldown over");
        assertEquals(NONE, p.decide(a, Double.NaN, 5000, s));
    }

    @Test
    void disabledActions() {
        AlertPolicy p = new AlertPolicy();
        UUID a = UUID.randomUUID();
        Settings noBan = new Settings("xgb", true, 0.2, 0.5, true, false, 0, false, false, Set.of("*"), Set.of());
        assertEquals(WARN, p.decide(a, 0.99, 0, noBan), "ban disabled: a high score still warns");
        Settings noWarn = new Settings("xgb", true, 0.2, 0.5, false, true, 0, false, false, Set.of("*"), Set.of());
        assertEquals(NONE, p.decide(a, 0.3, 60, noWarn));
        assertEquals(BAN, p.decide(a, 0.6, 120, noWarn));
    }

    @Test
    void worldsAndBypassList() {
        UUID u = UUID.fromString("11111111-2222-3333-4444-555555555555");
        Settings s = new Settings("xgb", true, 0.2, 0.5, true, true, 0, false, false, Set.of("freebuild", "publicworld"),
                Set.of("trustedbuilder", u.toString()));
        assertTrue(s.worldActive("PublicWorld"), "world names are case-insensitive");
        assertFalse(s.worldActive("world_nether"));
        assertTrue(settings(0, 1, 0).worldActive("anything"), "* = all worlds");
        assertTrue(s.bypassed(UUID.randomUUID(), "TrustedBuilder"));
        assertTrue(s.bypassed(u, "renamed"));
        assertFalse(s.bypassed(UUID.randomUUID(), "Griefer"));
    }
}
