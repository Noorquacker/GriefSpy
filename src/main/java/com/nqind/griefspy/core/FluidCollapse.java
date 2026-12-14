package com.nqind.griefspy.core;

import com.nqind.griefspy.model.Constants;

import java.util.HashMap;
import java.util.Map;

/**
 * Per-player fluid collapse (MODEL_SPEC §1): decides whether a player event is {@code flow} (ignored by all features).
 * Keeps last[cell] = time of the player's most recent fluid event per (world, x//8, y//8, z//8).
 */
public final class FluidCollapse {
    private record Cell(String world, int x, int y, int z) {}

    private final Constants c;
    private final Map<Cell, Long> last = new HashMap<>();

    public FluidCollapse(Constants c) {
        this.c = c;
    }

    /** Classifies one event of this player and records it; call for every player event in time order. */
    public boolean isFlow(long ts, String world, int x, int y, int z, boolean isBreak, String block, String category) {
        boolean fluid = c.fluids().contains(block);
        boolean candidate = fluid
                || (!isBreak && c.fluidProducts().contains(block))
                || (isBreak && c.washableCategories().contains(category));
        if (!candidate) return false;
        int s = c.fluidCellSize();
        int cx = Math.floorDiv(x, s), cy = Math.floorDiv(y, s), cz = Math.floorDiv(z, s);
        boolean flow = false;
        long since = ts - c.fluidWindowS();
        for (int dx = -1; dx <= 1 && !flow; dx++)
            for (int dy = -1; dy <= 1 && !flow; dy++)
                for (int dz = -1; dz <= 1 && !flow; dz++) {
                    Long t = last.get(new Cell(world, cx + dx, cy + dy, cz + dz));
                    if (t != null && t >= since) flow = true;
                }
        if (fluid) last.put(new Cell(world, cx, cy, cz), ts);
        return flow;
    }

    /** Forgets cells older than the collapse window. */
    public void trim(long now) {
        long since = now - c.fluidWindowS();
        last.values().removeIf(t -> t < since);
    }

    public boolean isEmpty() {
        return last.isEmpty();
    }
}
