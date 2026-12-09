package dev.fugu.crafting;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Pure-Java binary encoder for the {@code fugu:craft_wb_s2c} ({@code FWB1} v1) plugin channel.
 *
 * <p>Wire format (44 bytes total, big-endian):
 * <ul>
 *   <li>{@code byte[4]} magic {@code FWB1}
 *   <li>{@code byte} version ({@code 1})
 *   <li>{@code byte} current craft level ({@code 1..maxLevel})
 *   <li>{@code byte} max craft level ({@code 1..20})
 *   <li>{@code int} cumulative eligible craft count ({@code >= 0})
 *   <li>{@code int} current level threshold ({@code >= 0})
 *   <li>{@code int} next level threshold ({@code >= currentThreshold})
 *   <li>{@code int} crafts remaining to next level ({@code >= 0}, {@code 0} at max level)
 *   <li>{@code byte} rarity count ({@code 5}: COMMON..LEGENDARY)
 *   <li>{@code 5 * (short currentTenths, short nextTenths)} in 0.1% units ({@code 0..1000})
 * </ul>
 */
final class WorkbenchSyncProtocol {
    static final String CHANNEL = "fugu:craft_wb_s2c";
    static final byte[] MAGIC = {'F', 'W', 'B', '1'};
    static final int PROTOCOL_VERSION = 1;
    static final int RARITY_COUNT = Rarity.values().length;
    static final int MAX_S2C_BYTES = 1024;
    static final int MAX_LEVEL_CAP = 20;

    private WorkbenchSyncProtocol() {}

    static int[] oddsTenths(CraftTables tables, int level) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        double[] weights = effective.weightsFor(level);
        double total = 0.0;
        for (double w : weights) {
            if (Double.isFinite(w) && w > 0.0) {
                total += w;
            }
        }
        int[] tenths = new int[RARITY_COUNT];
        if (total <= 0.0) {
            return tenths;
        }
        for (int i = 0; i < RARITY_COUNT && i < weights.length; i++) {
            double w = weights[i];
            if (!Double.isFinite(w) || w <= 0.0) {
                tenths[i] = 0;
            } else {
                long rounded = Math.round((w / total) * 1000.0);
                tenths[i] = (int) Math.max(0L, Math.min(1000L, rounded));
            }
        }
        return tenths;
    }

    static String formatTenths(int tenths) {
        int clamped = Math.max(0, Math.min(1000, tenths));
        return (clamped / 10) + "." + (clamped % 10) + "%";
    }

    static String formatSignedDeltaTenths(int deltaTenths) {
        if (deltaTenths == 0) {
            return "±0.0%";
        }
        int abs = Math.abs(deltaTenths);
        String prefix = deltaTenths > 0 ? "+" : "-";
        return prefix + (abs / 10) + "." + (abs % 10) + "%";
    }

    static byte[] encodeSnapshot(int count, CraftTables tables) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        int[] thresholds = effective.thresholds();
        if (thresholds == null || thresholds.length == 0) {
            thresholds = CraftTables.defaults().thresholds();
        }
        int safeCount = Math.max(0, count);
        int maxLevel = Math.max(1, Math.min(MAX_LEVEL_CAP, thresholds.length));
        int level = Math.max(1, Math.min(maxLevel, CraftLevel.level(safeCount, thresholds)));
        int currentThreshold = Math.max(0, thresholds[level - 1]);
        int nextThreshold =
                level >= maxLevel ? currentThreshold : Math.max(currentThreshold, thresholds[level]);
        int toNext = level >= maxLevel ? 0 : Math.max(0, nextThreshold - safeCount);
        int[] currentTenths = oddsTenths(effective, level);
        int[] nextTenths = level >= maxLevel ? currentTenths : oddsTenths(effective, level + 1);

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(baos);
            out.write(MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeByte(level);
            out.writeByte(maxLevel);
            out.writeInt(safeCount);
            out.writeInt(currentThreshold);
            out.writeInt(nextThreshold);
            out.writeInt(toNext);
            out.writeByte(RARITY_COUNT);
            for (int i = 0; i < RARITY_COUNT; i++) {
                out.writeShort(currentTenths[i]);
                out.writeShort(nextTenths[i]);
            }
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_S2C_BYTES) {
                throw new IllegalStateException("craft_wb_s2c payload too large: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("craft_wb_s2c encode failed", ex);
        }
    }
}
