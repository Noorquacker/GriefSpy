package com.nqind.griefspy.core;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Engine-relevant settings resolved from config.yml (thresholds already defaulted from constants.json).
 *
 * @param worlds lower-case world names, or "*" for all worlds
 * @param bypass lower-case player names and UUID strings that are never scored
 */
public record Settings(
        String model,
        boolean smoothed,
        double warnThreshold,
        double banThreshold,
        boolean warnEnabled,
        boolean banEnabled,
        long cooldownS,
        boolean dryRun,
        boolean debug,
        Set<String> worlds,
        Set<String> bypass) {

    public boolean worldActive(String world) {
        return worlds.contains("*") || worlds.contains(world.toLowerCase(Locale.ROOT));
    }

    /** Config bypass list only; the {@code griefspy.bypass} permission is checked when actions are captured. */
    public boolean bypassed(UUID uuid, String name) {
        return (uuid != null && bypass.contains(uuid.toString())) || (name != null && bypass.contains(name.toLowerCase(Locale.ROOT)));
    }

    public String scoreMode() {
        return smoothed ? "smoothed" : "raw";
    }
}
