package com.nqind.griefspy.core;

import java.util.List;
import java.util.UUID;

/**
 * A warn or ban decision for one player at one scoring time.
 *
 * @param score     the score the thresholds were applied to (smoothed or raw, per {@code mode})
 * @param raw       highest raw window score of this player at {@code wend}
 * @param smoothed  5-minute mean score at {@code wend}
 * @param events    direct events of the highest-scoring window (for coordinates)
 * @param dryRun    true: a ban was decided but must not be executed
 * @param test      true: produced by {@code /griefspy testwebhook}, not by the model
 */
public record Alert(Type type, UUID player, String name, String world, long wend, String model, String mode, double score,
                    double raw, double smoothed, double threshold, List<DirectEvent> events, boolean dryRun, boolean test) {
    public enum Type { WARN, BAN }
}
