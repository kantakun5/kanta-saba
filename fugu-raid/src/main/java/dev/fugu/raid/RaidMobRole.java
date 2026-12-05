package dev.fugu.raid;

import java.util.Objects;

/** Tactical combat role assigned to each raid mob archetype. */
public enum RaidMobRole {
    VANGUARD("前衛", 0.45, false, 0L),
    SNIPER("狙撃", 0.0, false, 0L),
    CASTER("術師", 0.15, true, 0L),
    ALARM_SCOUT("警報斥候", 0.0, false, 6_000_000_000L),
    ELITE("精鋭", 0.50, false, 0L);

    private final String jaLabel;
    private final double knockbackResistance;
    private final boolean appliesDebuff;
    private final long alarmDelayNanos;

    RaidMobRole(
            String jaLabel,
            double knockbackResistance,
            boolean appliesDebuff,
            long alarmDelayNanos) {
        this.jaLabel = Objects.requireNonNull(jaLabel, "jaLabel");
        this.knockbackResistance = knockbackResistance;
        this.appliesDebuff = appliesDebuff;
        this.alarmDelayNanos = alarmDelayNanos;
    }

    public String jaLabel() {
        return jaLabel;
    }

    public double knockbackResistance() {
        return knockbackResistance;
    }

    public boolean appliesDebuff() {
        return appliesDebuff;
    }

    public long alarmDelayNanos() {
        return alarmDelayNanos;
    }
}
