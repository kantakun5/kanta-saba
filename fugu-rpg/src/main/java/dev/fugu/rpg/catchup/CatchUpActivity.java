package dev.fugu.rpg.catchup;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Recent move / swing / dig. Idle players stay on the curve but do not receive the bonus. */
public final class CatchUpActivity {
    private final long afkMillis;
    private final Map<UUID, Long> last = new HashMap<>();

    public CatchUpActivity(long afkSeconds) {
        if (afkSeconds < 0) {
            afkSeconds = CatchUpSettings.DEFAULT_AFK_SECONDS;
        }
        this.afkMillis = afkSeconds == 0L ? 0L : Math.multiplyExact(afkSeconds, 1000L);
    }

    public void mark(UUID id, long nowMillis) {
        last.put(id, nowMillis);
    }

    public void forget(UUID id) {
        last.remove(id);
    }

    public boolean active(UUID id, long nowMillis) {
        if (afkMillis <= 0L) {
            return true;
        }
        Long at = last.get(id);
        if (at == null) {
            return false;
        }
        return nowMillis - at <= afkMillis;
    }

    /** Head-only turns stay under {@code minBlocks} and do not count. */
    public static boolean movedEnough(double dx, double dy, double dz, double minBlocks) {
        double dist2 = dx * dx + dy * dy + dz * dz;
        if (minBlocks <= 0d) {
            return dist2 > 0d;
        }
        return dist2 >= minBlocks * minBlocks;
    }
}
