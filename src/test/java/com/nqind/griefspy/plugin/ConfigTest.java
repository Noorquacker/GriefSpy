package com.nqind.griefspy.plugin;

import com.nqind.griefspy.core.Settings;
import com.nqind.griefspy.model.Constants;
import com.nqind.griefspy.model.ModelBundle;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {
    private static final Constants C = ModelBundle.load().constants;

    private static YamlConfiguration defaults() throws IOException, InvalidConfigurationException {
        try (InputStream in = ConfigTest.class.getResourceAsStream("/config.yml")) {
            YamlConfiguration y = new YamlConfiguration();
            y.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return y;
        }
    }

    @Test
    void defaultConfigUsesConstantsJson() throws Exception {
        YamlConfiguration y = defaults();
        GriefSpyConfig c = GriefSpyConfig.parse(y, C);
        assertTrue(c.warnings().isEmpty(), c.warnings().toString());
        Settings s = c.settings();
        assertEquals("logreg", s.model());
        assertTrue(s.smoothed());
        assertEquals(C.thresholds("logreg", true).warn(), s.warnThreshold());
        assertEquals(C.thresholds("logreg", true).ban(), s.banThreshold());
        assertEquals(C.defaultSharedBlocks(), y.getStringList("shared-blocks"));
        assertEquals(C.defaultTerraformers(), y.getStringList("terraformers"));
        assertTrue(c.rules().isShared("minecraft:dirt_path"));
        assertTrue(c.rules().isTerraformer(null, "noorquacker"));
        assertTrue(s.worldActive("freebuild"));
        assertFalse(s.dryRun());
        assertEquals(15 * 60, s.cooldownS());
        assertEquals("", c.webhookUrl());
    }

    @Test
    void modelAndScoreModeSelectTheirDefaultThresholds() throws Exception {
        YamlConfiguration y = defaults();
        y.set("model", "logreg");
        y.set("score", "raw");
        Settings s = GriefSpyConfig.parse(y, C).settings();
        assertEquals("logreg", s.model());
        assertFalse(s.smoothed());
        assertEquals(C.thresholds("logreg", false).warn(), s.warnThreshold());
        assertEquals(C.thresholds("logreg", false).ban(), s.banThreshold());
    }

    @Test
    void explicitThresholdsAndBadValues() throws Exception {
        YamlConfiguration y = defaults();
        y.set("thresholds.warn", 0.3);
        y.set("thresholds.ban", 7);
        y.set("model", "gpt");
        y.set("webhook.url", "discord.com/api/webhooks/x");
        GriefSpyConfig c = GriefSpyConfig.parse(y, C);
        assertEquals(0.3, c.settings().warnThreshold());
        assertEquals(C.thresholds("logreg", true).ban(), c.settings().banThreshold(), "out of range falls back to the default");
        assertEquals("logreg", c.settings().model());
        assertEquals("", c.webhookUrl());
        assertEquals(3, c.warnings().size(), c.warnings().toString());
    }

    @Test
    void listsAreCaseInsensitive() throws Exception {
        YamlConfiguration y = defaults();
        UUID u = UUID.randomUUID();
        y.set("worlds", java.util.List.of("FreeBuild"));
        y.set("bypass", java.util.List.of("Alice", u.toString()));
        y.set("terraformers", java.util.List.of());
        GriefSpyConfig c = GriefSpyConfig.parse(y, C);
        assertTrue(c.settings().worldActive("freebuild"));
        assertFalse(c.settings().worldActive("world"));
        assertTrue(c.settings().bypassed(UUID.randomUUID(), "alice"));
        assertTrue(c.settings().bypassed(u, "x"));
        assertFalse(c.rules().isTerraformer(null, "Noorquacker"), "an explicit empty list disables the default");
    }

    @Test
    void banCommandPlaceholders() throws Exception {
        GriefSpyConfig c = GriefSpyConfig.parse(defaults(), C);
        assertEquals("ban Griefer GriefSpy: automatic grief detection", c.banCommandFor("Griefer", "u", "w", 0.9, "xgb"));
        YamlConfiguration y = defaults();
        y.set("ban.command", "/tempban {player} 7d grief ({model} {score} in {world}, {uuid})");
        assertEquals("tempban G 7d grief (xgb 0.912 in freebuild, u-1)",
                GriefSpyConfig.parse(y, C).banCommandFor("G", "u-1", "freebuild", 0.91234, "xgb"));
    }
}
