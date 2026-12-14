package com.nqind.griefspy.core;

/**
 * One annotated direct action of a player (MODEL_SPEC §1–2). Flow events never become a DirectEvent.
 * All fields are final except {@link #rebuiltAt}, which is filled in when the next change at the same block arrives.
 */
public final class DirectEvent {
    public enum Owner { NATURAL, ENV, SELF, OTHER }

    /** "+∞" for {@link #rebuiltAt}. */
    public static final long NEVER = Long.MAX_VALUE;

    public final long ts;
    public final String world;
    public final int x, y, z;
    public final boolean isBreak;
    /** Namespaced block id: the new block for places, the old block for breaks. */
    public final String block;
    public final String category;
    public final boolean flammable;
    /** Meaningful for breaks only. */
    public final Owner owner;
    /** ts − time of the last change at this block, −1 if natural/unknown. */
    public final long ownerAgeS;
    /** Name of the other player who made the last change (owner = OTHER only), else null. */
    public final String victim;
    /** Build placements by other players in this 16³ cube at or before ts. */
    public final int othersHere;
    /** Time P put something back at this block (the next change there was by P), else {@link #NEVER}. */
    public long rebuiltAt = NEVER;
    /** Start of P's session (runs of direct events with gaps ≤ session_gap_s) this event belongs to; set by {@link PlayerTimeline}. */
    long sessionStart;

    public DirectEvent(long ts, String world, int x, int y, int z, boolean isBreak, String block, String category,
                       boolean flammable, Owner owner, long ownerAgeS, String victim, int othersHere) {
        this.ts = ts;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.isBreak = isBreak;
        this.block = block;
        this.category = category;
        this.flammable = flammable;
        this.owner = owner;
        this.ownerAgeS = ownerAgeS;
        this.victim = victim;
        this.othersHere = othersHere;
    }

    public boolean isOtherBreak() {
        return isBreak && owner == Owner.OTHER;
    }

    @Override
    public String toString() {
        return (isBreak ? "break " : "place ") + block + " @ " + world + " " + x + " " + y + " " + z + " t=" + ts
                + (isBreak ? " owner=" + owner.name().toLowerCase() + (victim != null ? "(" + victim + ")" : "") : "");
    }
}
