package dev.fugu.life.core;

import java.util.Objects;

/** The seven life jobs. Declaration order is the wire ordinal (0..6). */
public enum LifeJobId {
    MINER("採掘師"),
    HARVESTER_CHEF("農林料理師"),
    ANGLER("漁師"),
    BLACKSMITH("鍛冶職人"),
    ALCHEMIST("錬金術師"),
    ARCHITECT("建築士"),
    EXPLORER("探検家");

    private final String japaneseName;

    LifeJobId(String japaneseName) {
        this.japaneseName = japaneseName;
    }

    public String japaneseName() {
        return japaneseName;
    }

    /** Wire ordinal {@code u8} value, identical to {@link #ordinal()}. */
    public int wireOrdinal() {
        return ordinal();
    }

    public static LifeJobId fromOrdinal(int ordinal) {
        LifeJobId[] values = values();
        if (ordinal < 0 || ordinal >= values.length) {
            throw new IllegalArgumentException("job ordinal out of range: " + ordinal);
        }
        return values[ordinal];
    }

    public static boolean isValidOrdinal(int ordinal) {
        return ordinal >= 0 && ordinal < values().length;
    }

    static LifeJobId requireOrdinal(int ordinal) {
        return fromOrdinal(ordinal);
    }

    static int requireNonNullOrdinal(LifeJobId jobId) {
        return Objects.requireNonNull(jobId, "jobId").ordinal();
    }
}
