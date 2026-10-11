package dev.fugu.market;

/** Small persisted generator. The state is saved with the book so a restart does not reshuffle. */
public final class MarketRandom {
    private long state;

    public MarketRandom(long seed) {
        this.state = seed == 0L ? 0x5EEDL : seed;
    }

    /** Inclusive range {@code [-maxAbs, +maxAbs]}. Zero when {@code maxAbs} is not positive. */
    public int nextSigned(int maxAbs) {
        if (maxAbs <= 0) {
            return 0;
        }
        int bound = maxAbs * 2 + 1;
        state = state * 6364136223846793005L + 1442695040888963407L;
        long bits = (state >>> 33) & Long.MAX_VALUE;
        return (int) (bits % bound) - maxAbs;
    }

    public long state() {
        return state;
    }
}
