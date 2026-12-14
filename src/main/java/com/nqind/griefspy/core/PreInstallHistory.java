package com.nqind.griefspy.core;

/**
 * Optional source for block history the plugin did not see itself (e.g. CoreProtect's database, which usually
 * reaches back before GriefSpy was installed). Called from the worker thread only.
 */
public interface PreInstallHistory {
    /** @param player player name, or null for a non-player change */
    record PastChange(String player, long ts) {}

    /** Latest block change at the coordinate strictly before {@code beforeTs}, or null if none is known. */
    PastChange lookup(String world, int x, int y, int z, long beforeTs);

    String name();
}
