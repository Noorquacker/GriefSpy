package com.nqind.griefspy.core;

import com.nqind.griefspy.core.DirectEvent.Owner;
import com.nqind.griefspy.model.Constants;
import com.nqind.griefspy.model.Materials;
import com.nqind.griefspy.store.HistoryStore;
import com.nqind.griefspy.store.Keys;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Turns the live stream of block changes into annotated direct events (MODEL_SPEC §1–2). Every change must be fed in
 * the order it happened, player and non-player alike, because each one becomes the "last change" of its block.
 * Single-threaded (engine worker).
 */
public final class Annotator {
    private record Pos(int world, long pos) {}

    private record Pending(DirectEvent event, int actor) {}

    private final Constants c;
    private final Materials materials;
    private final HistoryStore store;
    private PreInstallHistory fallback;
    private OwnerRules rules;
    private final Map<Integer, FluidCollapse> fluid = new HashMap<>();
    /** Direct breaks still waiting for the next change at their block (to fill {@link DirectEvent#rebuiltAt}). */
    private final Map<Pos, List<Pending>> pending = new HashMap<>();
    private long fallbackLookups;

    public Annotator(Constants c, Materials materials, HistoryStore store, OwnerRules rules, PreInstallHistory fallback) {
        this.c = c;
        this.materials = materials;
        this.store = store;
        this.rules = rules;
        this.fallback = fallback;
    }

    public void setRules(OwnerRules rules) {
        this.rules = rules;
    }

    public void setFallback(PreInstallHistory fallback) {
        this.fallback = fallback;
    }

    public PreInstallHistory fallback() {
        return fallback;
    }

    public long fallbackLookups() {
        return fallbackLookups;
    }

    /**
     * A place or break performed directly by a player.
     *
     * @return the annotated event, or null if it is {@code flow} (MODEL_SPEC §1); either way it is recorded as the
     *         player's change of that block
     */
    public DirectEvent playerAction(int actor, UUID uuid, String name, long ts, String world, int x, int y, int z,
                                    boolean isBreak, String block) {
        Materials.Info info = materials.info(block);
        int w = store.worldId(world);
        long pos = Keys.pos(x, y, z);
        FluidCollapse fc = fluid.computeIfAbsent(actor, a -> new FluidCollapse(c));
        if (fc.isFlow(ts, world, x, y, z, isBreak, block, info.category())) {
            recordChange(w, pos, ts, actor);
            return null;
        }

        Owner owner = Owner.NATURAL;
        long age = -1;
        String victim = null;
        if (isBreak) {
            long prev = store.lastChange(w, pos);
            boolean known = false, env = false;
            int prevActor = -1;
            String prevName = null;
            UUID prevUuid = null;
            long prevTs = 0;
            if (prev >= 0) {
                known = true;
                prevTs = Keys.changeTs(prev);
                prevActor = Keys.changeActor(prev);
                env = prevActor == Keys.ENV;
                if (!env) {
                    prevName = store.actorName(prevActor);
                    prevUuid = store.actorUuid(prevActor);
                }
            } else if (fallback != null) {
                fallbackLookups++;
                PreInstallHistory.PastChange pc = fallback.lookup(world, x, y, z, ts);
                if (pc != null) {
                    known = true;
                    prevTs = pc.ts();
                    env = pc.player() == null;
                    prevName = pc.player();
                    if (prevName != null && prevName.equalsIgnoreCase(name)) prevActor = actor;
                }
            }
            if (known) {
                age = ts - prevTs;
                if (env) owner = Owner.ENV;
                else if (prevActor == actor) owner = Owner.SELF;
                else {
                    owner = Owner.OTHER;
                    victim = prevName;
                }
                if (owner == Owner.OTHER && rules.isShared(block)) owner = Owner.NATURAL;
                if (!env && info.category().equals("terrain")
                        && (prevActor == actor ? rules.isTerraformer(uuid, name) : rules.isTerraformer(prevUuid, prevName)))
                    owner = Owner.NATURAL;
                if (owner == Owner.NATURAL) {
                    age = -1;
                    victim = null;
                }
            }
        }

        long cube = Keys.pos(Math.floorDiv(x, c.cell()), Math.floorDiv(y, c.cell()), Math.floorDiv(z, c.cell()));
        int others = store.othersInCube(w, cube, actor);
        DirectEvent e = new DirectEvent(ts, world, x, y, z, isBreak, block, info.category(), info.flammable(), owner, age,
                victim, others);
        if (!isBreak && !(info.category().equals("terrain") && rules.isTerraformer(uuid, name)))
            store.addPlacement(w, cube, actor);
        recordChange(w, pos, ts, actor);
        if (isBreak) pending.computeIfAbsent(new Pos(w, pos), k -> new ArrayList<>(1)).add(new Pending(e, actor));
        return e;
    }

    /** A block change made by a player that is not a direct action (other half of a door/bed, bone-mealed tree, ...). */
    public void playerIndirect(int actor, long ts, String world, int x, int y, int z) {
        recordChange(store.worldId(world), Keys.pos(x, y, z), ts, actor);
    }

    /** A non-player change: fluid flow, fire, explosion, piston, leaf decay, falling block, ... */
    public void envChange(long ts, String world, int x, int y, int z) {
        recordChange(store.worldId(world), Keys.pos(x, y, z), ts, Keys.ENV);
    }

    private void recordChange(int w, long pos, long ts, int actor) {
        if (!pending.isEmpty()) {
            List<Pending> waiting = pending.remove(new Pos(w, pos));
            if (waiting != null)
                for (Pending p : waiting) if (p.actor == actor) p.event.rebuiltAt = ts;
        }
        store.setLastChange(w, pos, ts, actor);
    }

    /** Forgets pending rebuild checks of events older than {@code cutoff} and stale fluid cells. */
    public void trim(long cutoff, long now) {
        pending.values().removeIf(list -> {
            list.removeIf(p -> p.event.ts < cutoff);
            return list.isEmpty();
        });
        fluid.values().removeIf(f -> {
            f.trim(now);
            return f.isEmpty();
        });
    }
}
