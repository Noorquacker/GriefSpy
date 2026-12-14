package com.nqind.griefspy.core;

import com.nqind.griefspy.core.DirectEvent.Owner;
import com.nqind.griefspy.model.ModelBundle;
import com.nqind.griefspy.store.SqliteStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Per-block annotation (MODEL_SPEC §2) on the real SQLite store. */
class AnnotatorTest {
    private static final ModelBundle B = ModelBundle.load();
    private static final UUID ALICE = UUID.randomUUID(), BOB = UUID.randomUUID(), NOOR = UUID.randomUUID();

    @TempDir
    Path dir;
    private SqliteStore store;
    private Annotator an;
    private int alice, bob, noor;

    @BeforeEach
    void setUp() {
        store = new SqliteStore(dir.resolve("t.db"), 1000, 1000);
        an = new Annotator(B.constants, B.materials, store, new OwnerRules(List.of("minecraft:dirt_path"), List.of("Noorquacker")), null);
        alice = store.actorId(ALICE, "Alice");
        bob = store.actorId(BOB, "Bob");
        noor = store.actorId(NOOR, "Noorquacker");
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    private DirectEvent alice(long ts, int x, int y, int z, boolean brk, String block) {
        return an.playerAction(alice, ALICE, "Alice", ts, "world", x, y, z, brk, block);
    }

    private DirectEvent bob(long ts, int x, int y, int z, boolean brk, String block) {
        return an.playerAction(bob, BOB, "Bob", ts, "world", x, y, z, brk, block);
    }

    private DirectEvent noor(long ts, int x, int y, int z, boolean brk, String block) {
        return an.playerAction(noor, NOOR, "Noorquacker", ts, "world", x, y, z, brk, block);
    }

    @Test
    void ownerNaturalSelfOtherEnvAndAge() {
        DirectEvent nat = alice(100, 0, 64, 0, true, "minecraft:stone");
        assertEquals(Owner.NATURAL, nat.owner);
        assertEquals(-1, nat.ownerAgeS);
        assertNull(nat.victim);

        alice(200, 1, 64, 0, false, "minecraft:oak_planks");
        DirectEvent self = alice(260, 1, 64, 0, true, "minecraft:oak_planks");
        assertEquals(Owner.SELF, self.owner);
        assertEquals(60, self.ownerAgeS);

        bob(300, 2, 64, 0, false, "minecraft:white_wool");
        DirectEvent other = alice(300 + 7200, 2, 64, 0, true, "minecraft:white_wool");
        assertEquals(Owner.OTHER, other.owner);
        assertEquals(7200, other.ownerAgeS);
        assertEquals("Bob", other.victim);

        bob(400, 3, 64, 0, false, "minecraft:oak_planks");
        an.envChange(450, "world", 3, 64, 0); // e.g. water flowed in / fire / explosion
        DirectEvent env = alice(500, 3, 64, 0, true, "minecraft:water");
        assertEquals(Owner.ENV, env.owner);
        assertEquals(50, env.ownerAgeS);
    }

    @Test
    void sharedBlocksOfOthersAreNatural() {
        bob(100, 0, 64, 0, false, "minecraft:dirt_path");
        DirectEvent e = alice(200, 0, 64, 0, true, "minecraft:dirt_path");
        assertEquals(Owner.NATURAL, e.owner);
        assertEquals(-1, e.ownerAgeS);
        assertNull(e.victim);
        alice(300, 1, 64, 0, false, "minecraft:dirt_path");
        assertEquals(Owner.SELF, alice(400, 1, 64, 0, true, "minecraft:dirt_path").owner, "shared-blocks only overrides 'other'");
    }

    @Test
    void terraformerTerrainIsNaturalButTheirBuildsAreNot() {
        noor(100, 0, 64, 0, false, "minecraft:dirt");
        noor(100, 1, 64, 0, false, "minecraft:oak_planks");
        assertEquals(Owner.NATURAL, alice(200, 0, 64, 0, true, "minecraft:dirt").owner, "terrain placed by a terraformer");
        DirectEvent planks = alice(200, 1, 64, 0, true, "minecraft:oak_planks");
        assertEquals(Owner.OTHER, planks.owner);
        assertEquals("Noorquacker", planks.victim);
        noor(300, 2, 64, 0, false, "minecraft:stone");
        assertEquals(Owner.NATURAL, noor(301, 2, 64, 0, true, "minecraft:stone").owner, "applies to the terraformer too");
    }

    @Test
    void othersHereCountsOtherPlayersBuildPlacementsInTheCube() {
        assertEquals(0, alice(100, 5, 70, 5, false, "minecraft:oak_planks").othersHere);
        bob(110, 1, 65, 1, false, "minecraft:oak_planks");
        bob(111, 2, 65, 1, false, "minecraft:white_wool");
        bob(112, 3, 65, 1, true, "minecraft:white_wool"); // breaks are not placements
        noor(113, 4, 65, 1, false, "minecraft:grass_block"); // terraformer terrain is not a build placement
        DirectEvent e = alice(120, 15, 79, 15, true, "minecraft:stone");
        assertEquals(2, e.othersHere, "Bob's two placements in cube (0,4,0); Alice's own and Noorquacker's terrain excluded");
        assertEquals(0, alice(121, 16, 79, 15, false, "minecraft:stone").othersHere, "x=16 is the next cube");
        assertEquals(1, bob(122, 0, 64, 0, false, "minecraft:stone").othersHere, "Alice's planks count for Bob");
        noor(123, 5, 66, 1, false, "minecraft:oak_planks"); // a terraformer's non-terrain placement counts
        assertEquals(4, alice(124, 0, 64, 0, true, "minecraft:stone").othersHere, "Bob's 3 + Noorquacker's planks");
    }

    @Test
    void rebuiltAtIsTheNextChangeIfByTheSamePlayer() {
        bob(100, 0, 64, 0, false, "minecraft:oak_planks");
        bob(100, 1, 64, 0, false, "minecraft:oak_planks");
        bob(100, 2, 64, 0, false, "minecraft:oak_planks");
        DirectEvent putBack = alice(200, 0, 64, 0, true, "minecraft:oak_planks");
        DirectEvent fixedByBob = alice(200, 1, 64, 0, true, "minecraft:oak_planks");
        DirectEvent washed = alice(200, 2, 64, 0, true, "minecraft:oak_planks");
        assertEquals(DirectEvent.NEVER, putBack.rebuiltAt);
        alice(230, 0, 64, 0, false, "minecraft:oak_planks");
        bob(240, 1, 64, 0, false, "minecraft:oak_planks");
        an.envChange(250, "world", 2, 64, 0);
        alice(260, 2, 64, 0, false, "minecraft:oak_planks"); // too late: the env change came first
        assertEquals(230, putBack.rebuiltAt);
        assertEquals(DirectEvent.NEVER, fixedByBob.rebuiltAt);
        assertEquals(DirectEvent.NEVER, washed.rebuiltAt);
    }

    @Test
    void flowEventsAreDroppedButStillChangeTheBlock() {
        assertEquals("fluid", alice(100, 0, 64, 0, false, "minecraft:water").category);
        assertNull(alice(110, 1, 64, 0, false, "minecraft:water"), "second bucket within 30 s nearby is flow");
        assertNull(alice(111, 2, 64, 0, true, "minecraft:torch"), "washed-away torch is flow");
        // the flow place is still Alice's change: Bob breaking that water sees Alice as the owner
        DirectEvent e = bob(120, 1, 64, 0, true, "minecraft:water");
        assertEquals(Owner.OTHER, e.owner);
        assertEquals("Alice", e.victim);
        // and flow places are not build placements for others_here
        assertEquals(1, bob(121, 3, 64, 0, false, "minecraft:oak_planks").othersHere, "only Alice's first (direct) bucket counts");
    }

    @Test
    void preInstallHistoryIsAskedOnlyForUnknownBlocks() {
        an.setFallback(new PreInstallHistory() {
            @Override
            public PastChange lookup(String world, int x, int y, int z, long beforeTs) {
                if (x == 0) return new PastChange("Carol", beforeTs - 3600);
                if (x == 1) return new PastChange(null, beforeTs - 10);
                if (x == 2) return new PastChange("alice", beforeTs - 5);
                return null;
            }

            @Override
            public String name() {
                return "fake";
            }
        });
        DirectEvent carol = alice(1000, 0, 64, 0, true, "minecraft:oak_planks");
        assertEquals(Owner.OTHER, carol.owner);
        assertEquals("Carol", carol.victim);
        assertEquals(3600, carol.ownerAgeS);
        assertEquals(Owner.ENV, alice(1000, 1, 64, 0, true, "minecraft:oak_planks").owner);
        assertEquals(Owner.SELF, alice(1000, 2, 64, 0, true, "minecraft:oak_planks").owner, "names match case-insensitively");
        assertEquals(Owner.NATURAL, alice(1000, 3, 64, 0, true, "minecraft:oak_planks").owner);
        bob(1001, 0, 64, 0, false, "minecraft:stone");
        assertEquals("Bob", alice(1002, 0, 64, 0, true, "minecraft:stone").victim, "own history wins once the block was seen");
    }

    @Test
    void historySurvivesARestart() {
        bob(100, 0, 64, 0, false, "minecraft:oak_planks");
        store.close();
        store = new SqliteStore(dir.resolve("t.db"), 1000, 1000);
        an = new Annotator(B.constants, B.materials, store, new OwnerRules(List.of(), List.of()), null);
        DirectEvent e = alice(500, 0, 64, 0, true, "minecraft:oak_planks");
        assertEquals(Owner.OTHER, e.owner);
        assertEquals("Bob", e.victim);
        assertEquals(400, e.ownerAgeS);
        assertEquals(1, alice(501, 1, 64, 0, false, "minecraft:stone").othersHere);
    }

    @Test
    void tinyCachesEvictWithoutLosingData() {
        store.close();
        store = new SqliteStore(dir.resolve("small.db"), 1, 1);
        an = new Annotator(B.constants, B.materials, store, new OwnerRules(List.of(), List.of()), null);
        int bobId = store.actorId(BOB, "Bob"), aliceId = store.actorId(ALICE, "Alice");
        for (int i = 0; i < 50; i++)
            an.playerAction(bobId, BOB, "Bob", 100 + i, "world", i * 16, 64, 0, false, "minecraft:oak_planks");
        for (int i = 0; i < 50; i++) {
            DirectEvent e = an.playerAction(aliceId, ALICE, "Alice", 1000 + i, "world", i * 16, 64, 0, true, "minecraft:oak_planks");
            assertEquals(Owner.OTHER, e.owner, "block " + i);
            assertEquals(1, e.othersHere, "cube " + i);
        }
    }
}
