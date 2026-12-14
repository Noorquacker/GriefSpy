package com.nqind.griefspy.store;

import com.nqind.griefspy.core.PlayerTimeline;

import java.util.UUID;

/**
 * Persistent block and player history, used only from the engine's worker thread.
 * Coordinates are {@link Keys#pos packed}; actors are small ints ({@link Keys#ENV} = non-player).
 */
public interface HistoryStore extends AutoCloseable {
    int worldId(String world);

    /** {@link Keys#change packed} last change at the block, or −1 if none is known. */
    long lastChange(int world, long pos);

    void setLastChange(int world, long pos, long ts, int actor);

    /** Build placements in the 16³ cube by actors other than {@code actor}. */
    int othersInCube(int world, long cube, int actor);

    void addPlacement(int world, long cube, int actor);

    /** Id for a player, created on first sight; updates the stored name. */
    int actorId(UUID uuid, String name);

    String actorName(int actor);

    UUID actorUuid(int actor);

    /** Actor id of a player by (last known) name, case-insensitive, or −1. */
    int actorByName(String name);

    /** Fills the persistent history fields of a fresh timeline. */
    void loadPlayer(PlayerTimeline t);

    /** Marks timeline state to be written at the next {@link #flush()}. */
    void savePlayer(PlayerTimeline t);

    /** Writes everything dirty to disk. */
    void flush();

    /** Short human-readable statistics. */
    String stats();

    @Override
    void close();
}
