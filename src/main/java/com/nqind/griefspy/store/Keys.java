package com.nqind.griefspy.store;

/** Bit packing for block coordinates and "last change" values (stored as single SQLite INTEGERs). */
public final class Keys {
    private Keys() {}

    /** Actor id used for non-player changes (fluid flow, fire, explosions, ...). Player ids start at 1. */
    public static final int ENV = 0;

    /** x and z: 26 bits each (±33.5M, beyond the 30M world border), y: 12 bits (−2048..2047). */
    public static long pos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    public static int posX(long p) { return (int) (p >> 38); }

    public static int posZ(long p) { return (int) (p << 26 >> 38); }

    public static int posY(long p) { return (int) (p << 52 >> 52); }

    private static final int ACTOR_BITS = 29;

    /** ts in unix seconds (34 bits, until year 2514), actor id in 29 bits. Always ≥ 0. */
    public static long change(long ts, int actor) {
        return (ts << ACTOR_BITS) | actor;
    }

    public static long changeTs(long c) { return c >>> ACTOR_BITS; }

    public static int changeActor(long c) { return (int) (c & ((1L << ACTOR_BITS) - 1)); }
}
