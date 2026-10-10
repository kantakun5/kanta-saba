package dev.fugu.gacha;

import java.util.List;
import org.bukkit.configuration.file.FileConfiguration;

/** Preset stake cycle for the world machine. */
public final class SlotBets {
    private static final long[] FALLBACK = {100L, 1000L, 10_000L, 100_000L, 1_000_000L};

    private SlotBets() {}

    public static long[] presets(FileConfiguration cfg) {
        if (cfg == null) {
            return FALLBACK.clone();
        }
        List<Long> listed = cfg.getLongList("slot-bet-presets-minor");
        long[] out = listed.stream().mapToLong(Long::longValue).filter(v -> v > 0L).toArray();
        return out.length == 0 ? FALLBACK.clone() : out;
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
