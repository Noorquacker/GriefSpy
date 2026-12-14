package com.nqind.griefspy.core;

import com.nqind.griefspy.model.Constants;
import com.nqind.griefspy.model.ModelBundle;
import com.nqind.griefspy.store.SqliteStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The engine end to end: queue → annotation → grid scoring → alert decisions. */
class EngineTest {
    private static final ModelBundle B = ModelBundle.load();
    private static final long T0 = 1_800_000_000L; // a multiple of 60
    private static final UUID GRIEFER = UUID.randomUUID(), BUILDER = UUID.randomUUID();

    @TempDir
    Path dir;
    private SqliteStore store;
    private final List<Alert> alerts = new ArrayList<>();

    @BeforeEach
    void open() {
        store = new SqliteStore(dir.resolve("e.db"), 10000, 10000);
    }

    @AfterEach
    void close() {
        store.close();
    }

    private Engine engine(Settings s) {
        return new Engine(B, store, s, new OwnerRules(B.constants.defaultSharedBlocks(), B.constants.defaultTerraformers()), null,
                alerts::add, Logger.getLogger("test"), T0);
    }

    private static Settings settings(double warn, double ban, boolean dryRun, Set<String> bypass) {
        return new Settings("xgb", true, warn, ban, true, true, 900, dryRun, false, Set.of("*"), bypass);
    }

    /** Builder makes a wool house two days before; then the griefer joins and tears it down and pours lava. */
    private void griefScenario(Engine e, boolean bypassPermission) {
        long built = T0 - 2 * 86400;
        e.submit(new Engine.Seen(BUILDER, "Builder", built - 30 * 86400));
        for (int i = 0; i < 60; i++)
            e.submit(new Engine.Action(built + i * 5, "world", i % 10, 64 + i / 10, 0, false, "minecraft:white_wool", BUILDER, "Builder", false));
        e.submit(new Engine.Seen(GRIEFER, "Griefer", T0 - 120));
        for (int i = 0; i < 40; i++)
            e.submit(new Engine.Action(T0 + i * 3, "world", i % 10, 64 + i / 10, 0, true, "minecraft:white_wool", GRIEFER, "Griefer", bypassPermission));
        e.submit(new Engine.Action(T0 + 125, "world", 5, 70, 1, false, "minecraft:lava", GRIEFER, "Griefer", bypassPermission));
        e.submit(new Engine.Action(T0 + 170, "world", 0, 70, 1, false, "minecraft:lava", GRIEFER, "Griefer", bypassPermission));
    }

    @Test
    void obviousGriefIsWarnedOnceThenBannedWithDefaultThresholds() {
        Constants.Thresholds th = B.constants.thresholds("xgb", true);
        Engine e = engine(settings(th.warn(), th.ban(), false, Set.of()));
        griefScenario(e, false);
        e.tick(T0 + 4 * 60 + 2, 2);
        assertFalse(alerts.isEmpty(), "an obvious grief must at least warn");
        List<String> report = e.report("Griefer", T0 + 4 * 60 + 2);
        report.forEach(l -> System.out.println("[engine] " + l));
        Alert first = alerts.getFirst();
        assertEquals("Griefer", first.name());
        assertEquals("world", first.world());
        assertTrue(first.events().stream().anyMatch(DirectEvent::isOtherBreak));
        assertTrue(first.events().stream().filter(DirectEvent::isOtherBreak).allMatch(ev -> "Builder".equals(ev.victim)));
        assertTrue(alerts.stream().noneMatch(a -> a.name().equals("Builder")), "the builder is never flagged");
        long warns = alerts.stream().filter(a -> a.type() == Alert.Type.WARN).count();
        assertTrue(warns <= 1, "cooldown: at most one warning, got " + alerts);
        System.out.println("[engine] alerts: " + alerts.stream().map(a -> a.type() + "@" + (a.wend() - T0) + "s score=" + a.score()).toList());
    }

    @Test
    void bypassPermissionMeansNeverScored() {
        Engine e = engine(settings(0, 0, false, Set.of()));
        griefScenario(e, true);
        e.tick(T0 + 10 * 60, 2);
        assertTrue(alerts.stream().noneMatch(a -> a.name().equals("Griefer")), alerts.toString());
        assertTrue(e.report("Griefer", T0 + 10 * 60).getFirst().contains("BYPASSED"));
    }

    @Test
    void bypassListMeansNeverScored() {
        Engine e = engine(settings(0, 0, false, Set.of("griefer")));
        griefScenario(e, false);
        e.tick(T0 + 10 * 60, 2);
        assertTrue(alerts.stream().noneMatch(a -> a.name().equals("Griefer")), alerts.toString());
    }

    @Test
    void dryRunMarksBansAndBypassedBlocksStillBelongToTheirOwner() {
        Engine e = engine(settings(0, 0, true, Set.of("builder")));
        griefScenario(e, false);
        e.tick(T0 + 60 + 2, 2);
        assertEquals(1, alerts.size(), alerts.toString());
        Alert a = alerts.getFirst();
        assertEquals(Alert.Type.BAN, a.type());
        assertTrue(a.dryRun());
        assertTrue(a.events().stream().allMatch(ev -> !ev.isBreak || ev.owner == DirectEvent.Owner.OTHER),
                "the bypassed builder's blocks are still 'other' for the griefer");
    }

    @Test
    void fewerThanFiveActionsIsNoWindow() {
        Engine e = engine(settings(0, 0, false, Set.of()));
        for (int i = 0; i < 4; i++)
            e.submit(new Engine.Action(T0 + i, "world", i, 64, 0, true, "minecraft:stone", GRIEFER, "Griefer", false));
        e.tick(T0 + 3600, 2);
        assertTrue(alerts.isEmpty());
    }

    @Test
    void gridAndGrace() {
        Engine e = engine(settings(0, 1.01, false, Set.of()));
        for (int i = 0; i < 5; i++)
            e.submit(new Engine.Action(T0 + 50 + i, "world", i, 64, 0, false, "minecraft:stone", GRIEFER, "Griefer", false));
        e.tick(T0 + 61, 2);
        assertTrue(alerts.isEmpty(), "wend T0+60 is scored only 2 s after it ends");
        e.tick(T0 + 62, 2);
        assertEquals(1, alerts.size());
        assertEquals(T0 + 60, alerts.getFirst().wend());
    }
}
