package net.pryzma.core;

/** Deterministic 32-bit hashes for pack rules, shared by CTM, colormaps, random entities and expressions. */
public final class PrHash {
    private PrHash() {
    }

    /** Thomas Wang's 32-bit integer hash for deterministic pack-rule indexing. */
    public static int intHash(int x) {
        x = x ^ 61 ^ x >> 16;
        x += x << 3;
        x ^= x >> 4;
        x *= 668265261;
        return x ^ x >> 15;
    }

    /** Deterministic per-position and per-face integer hash for random tile selection. */
    public static int random(int x, int y, int z, int face) {
        int r = intHash(face + 37);
        r = intHash(r + x);
        r = intHash(r + z);
        return intHash(r + y);
    }
}
