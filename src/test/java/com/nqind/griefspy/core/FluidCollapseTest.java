package com.nqind.griefspy.core;

import com.nqind.griefspy.model.ModelBundle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FluidCollapseTest {
    private static final ModelBundle B = ModelBundle.load();

    private static boolean ev(FluidCollapse f, long ts, int x, int y, int z, boolean brk, String block) {
        return f.isFlow(ts, "w", x, y, z, brk, block, B.materials.info(block).category());
    }

    @Test
    void firstBucketIsDirectRepeatsNearbyWithin30sAreFlow() {
        FluidCollapse f = new FluidCollapse(B.constants);
        assertFalse(ev(f, 100, 0, 64, 0, false, "minecraft:water"), "the first fluid event is a real bucket");
        assertTrue(ev(f, 110, 3, 64, 3, false, "minecraft:water"), "same cell, 10 s later");
        assertTrue(ev(f, 140, 15, 70, -8, false, "minecraft:lava"), "neighbouring cell (x//8=1, z//8=-1), 30 s after the last");
        assertFalse(ev(f, 171, 0, 64, 0, false, "minecraft:water"), "31 s after the last fluid event");
    }

    @Test
    void cellsAreFloorDividedAndOnlyNeighboursCount() {
        FluidCollapse f = new FluidCollapse(B.constants);
        ev(f, 100, -1, 64, -1, false, "minecraft:water"); // cell (-1, 8, -1), not (0, 8, 0)
        assertTrue(ev(f, 101, 7, 64, 7, false, "minecraft:water"), "cell (0,8,0) touches (-1,8,-1)");
        FluidCollapse g = new FluidCollapse(B.constants);
        ev(g, 100, -9, 64, 0, false, "minecraft:water"); // cell (-2, 8, 0)
        assertFalse(ev(g, 101, 8, 64, 0, false, "minecraft:water"), "cell (1,8,0) is three cells away");
    }

    @Test
    void productsAndWashablesAreCandidatesButDoNotUpdateLast() {
        FluidCollapse f = new FluidCollapse(B.constants);
        assertFalse(ev(f, 100, 0, 64, 0, false, "minecraft:cobblestone"), "no fluid yet: cobblestone is a direct place");
        ev(f, 100, 0, 64, 0, false, "minecraft:lava");
        assertTrue(ev(f, 105, 1, 64, 0, false, "minecraft:cobblestone"), "lava+water product next to the lava");
        assertTrue(ev(f, 105, 1, 64, 0, false, "minecraft:obsidian"));
        assertTrue(ev(f, 106, 2, 64, 0, true, "minecraft:torch"), "torch washed away (light category)");
        assertTrue(ev(f, 106, 2, 64, 0, true, "minecraft:redstone_wire"), "washable redstone");
        assertFalse(ev(f, 106, 2, 64, 0, true, "minecraft:cobblestone"), "breaking cobblestone is not a candidate");
        assertFalse(ev(f, 106, 2, 64, 0, false, "minecraft:torch"), "placing a torch is not a candidate");
        assertFalse(ev(f, 106, 2, 64, 0, true, "minecraft:oak_planks"), "ordinary breaks are never flow");
        // only fluid events refresh last[]: 31 s after the lava a product is direct again even though products came later
        assertFalse(ev(f, 131, 1, 64, 0, false, "minecraft:stone"));
    }

    @Test
    void bucketFillsCountAsFluidEvents() {
        FluidCollapse f = new FluidCollapse(B.constants);
        assertFalse(ev(f, 100, 0, 64, 0, true, "minecraft:water"));
        assertTrue(ev(f, 101, 0, 64, 1, true, "minecraft:water"), "picking water up again right away is flow");
    }

    @Test
    void worldsAreSeparate() {
        FluidCollapse f = new FluidCollapse(B.constants);
        f.isFlow(100, "a", 0, 64, 0, false, "minecraft:water", "fluid");
        assertFalse(f.isFlow(101, "b", 0, 64, 0, false, "minecraft:water", "fluid"));
    }
}
