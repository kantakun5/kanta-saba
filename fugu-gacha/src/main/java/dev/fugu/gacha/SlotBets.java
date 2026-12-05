package dev.fugu.gacha;

import java.util.Arrays;
import java.util.List;
import org.bukkit.configuration.file.FileConfiguration;

/** Preset stake cycle for the world machine. */
public final class SlotBets {
    static final long DEFAULT_MIN_STAKE_MINOR = 10_000L;
    private static final long[] FALLBACK = {10_000L, 100_000L, 1_000_000L};

    private SlotBets() {}

    public static long[] presets(FileConfiguration cfg) {
        if (cfg == null) {
            return FALLBACK.clone();
        }
        long min = Math.max(1L, cfg.getLong("slot-min-stake-minor", DEFAULT_MIN_STAKE_MINOR));
        List<Long> listed = cfg.getLongList("slot-bet-presets-minor");
        if (listed.isEmpty()) {
            return filterMin(FALLBACK, min);
        }
        long[] out = listed.stream().mapToLong(Long::longValue).filter(v -> v >= min).toArray();
        return out.length == 0 ? new long[] {min} : out;
    }

    private static long[] filterMin(long[] raw, long min) {
        long[] out = Arrays.stream(raw).filter(v -> v >= min).toArray();
        return out.length == 0 ? new long[] {min} : out;
    }

    public static int cycle(int index, int delta, int size) {
        if (size <= 0) {
            return 0;
        }
        int next = index + delta;
        next %= size;
        if (next < 0) {
            next += size;
        }
        return next;
    }

    public static int indexOf(long[] presets, long stakeMinor) {
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == stakeMinor) {
                return i;
            }
        }
        return 0;
    }
}
