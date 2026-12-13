package dev.fugu.cooking.catalog;

import java.util.Objects;

/**
 * Single potion buff specification (plus optional cooking satiety flag).
 */
public record BuffSpec(String effectType, int amplifier, int durationSeconds, boolean satiety) {
    public BuffSpec {
        effectType = Objects.requireNonNullElse(effectType, "").strip();
        amplifier = Math.max(0, amplifier);
        durationSeconds = Math.max(1, durationSeconds);
    }

    public BuffSpec(String effectType, int amplifier, int durationSeconds) {
        this(effectType, amplifier, durationSeconds, false);
    }

    public static BuffSpec potion(String effectType, int amplifier, int durationSeconds) {
        return new BuffSpec(effectType, amplifier, durationSeconds, false);
    }

    public static BuffSpec withSatiety(String effectType, int amplifier, int durationSeconds) {
        return new BuffSpec(effectType, amplifier, durationSeconds, true);
    }

    public static BuffSpec satietyOnly(int durationSeconds) {
        return new BuffSpec("", 0, durationSeconds, true);
    }

    public boolean hasPotionEffect() {
        return !effectType.isEmpty();
    }
}
