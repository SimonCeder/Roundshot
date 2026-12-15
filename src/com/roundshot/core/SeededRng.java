package com.roundshot.core;

/**
 * Own seeded generator (xorshift64*) so replays stay stable across JDK versions.
 * Same seed + same command sequence = same game.
 */
public final class SeededRng implements DiceSource {
    private long state;

    public SeededRng(long seed) {
        // Avoid the all-zero fixed point; mix the seed a little.
        this.state = (seed == 0 ? 0x9E3779B97F4A7C15L : seed * 0x2545F4914F6CDD1DL + 1);
        for (int i = 0; i < 4; i++) nextLong();
    }

    private SeededRng(long state, boolean raw) { this.state = state; }

    public SeededRng copy() { return new SeededRng(state, true); }
    public long state() { return state; }

    private long nextLong() {
        long x = state;
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        state = x;
        return x * 0x2545F4914F6CDD1DL;
    }

    private int nextInt(int bound) {
        // Rejection-free modulo is fine for dice; use high bits.
        return (int) ((nextLong() >>> 33) % bound);
    }

    @Override public int rollD6() { return nextInt(6) + 1; }
    @Override public int rollD10() { return nextInt(10); }
}
