package dev.fugu.gacha;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

final class CoinflipMath {
    private CoinflipMath() {}

    static long majorToMinor(double major, int scale) {
        if (scale < 0 || scale > 8) {
            throw new IllegalArgumentException("bad scale");
        }
        BigDecimal m = BigDecimal.valueOf(major);
        if (m.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        return m.movePointRight(scale).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    }

    /** true = challenger wins */
    static boolean challengerWins() {
        return ThreadLocalRandom.current().nextBoolean();
    }

    static UUID winner(UUID challenger, UUID target, boolean challengerWins) {
        return challengerWins ? challenger : target;
    }
}
