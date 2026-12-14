package com.nqind.griefspy.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Threshold + per-player cooldown logic. A score ≥ the ban threshold bans (and counts as a warning for the cooldown);
 * otherwise a score ≥ the warn threshold warns. Each action fires at most once per cooldown per player, so a warning
 * does not suppress a later ban.
 */
public final class AlertPolicy {
    public enum Decision { NONE, WARN, BAN }

    private record LastAlerts(long warn, long ban) {}

    private final Map<UUID, LastAlerts> last = new HashMap<>();

    public Decision decide(UUID player, double score, long now, Settings s) {
        if (Double.isNaN(score)) return Decision.NONE;
        LastAlerts l = last.getOrDefault(player, new LastAlerts(Long.MIN_VALUE / 2, Long.MIN_VALUE / 2));
        if (s.banEnabled() && score >= s.banThreshold()) {
            if (now - l.ban >= s.cooldownS()) {
                last.put(player, new LastAlerts(now, now));
                return Decision.BAN;
            }
            return Decision.NONE;
        }
        if (s.warnEnabled() && score >= s.warnThreshold() && now - l.warn >= s.cooldownS()) {
            last.put(player, new LastAlerts(now, l.ban));
            return Decision.WARN;
        }
        return Decision.NONE;
    }

    /** Forgets players whose cooldowns have all expired. */
    public void trim(long now, long cooldownS) {
        last.values().removeIf(l -> now - Math.max(l.warn, l.ban) >= cooldownS);
    }
}
