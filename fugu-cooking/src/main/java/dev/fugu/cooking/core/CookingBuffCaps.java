package dev.fugu.cooking.core;

import dev.fugu.cooking.catalog.BuffSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Server-authoritative hard caps and clamping for all cooking potion buffs.
 * Prevents combat-breaking potency or excessive duration.
 */
public final class CookingBuffCaps {
    public static final int MIN_DURATION_SECONDS = 30;
    public static final int MAX_DURATION_SECONDS = 600;
    public static final int MAX_BIZARRE_DURATION_SECONDS = 15;

    private static final Map<String, Integer> POSITIVE_MAX_AMP;
    private static final Map<String, Integer> BIZARRE_SAFE_MAX_AMP;

    static {
        Map<String, Integer> pos = new LinkedHashMap<>();
        pos.put("STRENGTH", 0);
        pos.put("RESISTANCE", 0);
        pos.put("HASTE", 1);
        pos.put("SPEED", 1);
        pos.put("LUCK", 1);
        pos.put("HEALTH_BOOST", 0);
        pos.put("ABSORPTION", 0);
        pos.put("REGENERATION", 0);
        pos.put("JUMP_BOOST", 1);
        pos.put("FIRE_RESISTANCE", 0);
        pos.put("WATER_BREATHING", 0);
        pos.put("NIGHT_VISION", 0);
        pos.put("SLOW_FALLING", 0);
        POSITIVE_MAX_AMP = Collections.unmodifiableMap(pos);

        Map<String, Integer> biz = new LinkedHashMap<>();
        biz.put("NAUSEA", 0);
        biz.put("HUNGER", 0);
        biz.put("SLOWNESS", 0);
        biz.put("GLOWING", 0);
        biz.put("BLINDNESS", 0);
        biz.put("WEAKNESS", 0);
        BIZARRE_SAFE_MAX_AMP = Collections.unmodifiableMap(biz);
    }

    private CookingBuffCaps() {}

    public static boolean isAllowedPositive(String effectType) {
        String norm = normalize(effectType);
        return POSITIVE_MAX_AMP.containsKey(norm);
    }

    public static boolean isAllowedBizarre(String effectType) {
        String norm = normalize(effectType);
        return BIZARRE_SAFE_MAX_AMP.containsKey(norm);
    }

    public static int maxAmplifier(String effectType) {
        return POSITIVE_MAX_AMP.getOrDefault(normalize(effectType), -1);
    }

    public static int clampDuration(int durationSeconds) {
        return Math.max(MIN_DURATION_SECONDS, Math.min(MAX_DURATION_SECONDS, durationSeconds));
    }

    public static int clampBizarreDuration(int durationSeconds) {
        return Math.max(3, Math.min(MAX_BIZARRE_DURATION_SECONDS, durationSeconds));
    }

    public static Optional<BuffSpec> clamp(BuffSpec raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String norm = normalize(raw.effectType());
        Integer maxAmp = POSITIVE_MAX_AMP.get(norm);
        if (maxAmp == null) {
            return Optional.empty();
        }
        int amp = Math.max(0, Math.min(maxAmp, raw.amplifier()));
        int duration = clampDuration(raw.durationSeconds());
        return Optional.of(new BuffSpec(norm, amp, duration, raw.satiety()));
    }

    public static Optional<BuffSpec> clampBizarre(BuffSpec raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String norm = normalize(raw.effectType());
        Integer maxAmp = BIZARRE_SAFE_MAX_AMP.get(norm);
        if (maxAmp == null) {
            return Optional.empty();
        }
        int amp = Math.max(0, Math.min(maxAmp, raw.amplifier()));
        int duration = clampBizarreDuration(raw.durationSeconds());
        return Optional.of(new BuffSpec(norm, amp, duration, false));
    }

    public static List<BuffSpec> clampAll(List<BuffSpec> rawList) {
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }
        Map<String, BuffSpec> merged = new LinkedHashMap<>();
        for (BuffSpec raw : rawList) {
            Optional<BuffSpec> clampedOpt = clamp(raw);
            if (clampedOpt.isEmpty()) {
                continue;
            }
            BuffSpec clamped = clampedOpt.get();
            BuffSpec prev = merged.get(clamped.effectType());
            if (prev == null) {
                merged.put(clamped.effectType(), clamped);
            } else {
                merged.put(
                        clamped.effectType(),
                        new BuffSpec(
                                clamped.effectType(),
                                Math.max(prev.amplifier(), clamped.amplifier()),
                                Math.max(prev.durationSeconds(), clamped.durationSeconds()),
                                prev.satiety() || clamped.satiety()));
            }
        }
        return List.copyOf(merged.values());
    }

    public static String normalize(String effectType) {
        if (effectType == null) {
            return "";
        }
        String s = effectType.strip().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "INCREASE_DAMAGE" -> "STRENGTH";
            case "DAMAGE_RESISTANCE" -> "RESISTANCE";
            case "FAST_DIGGING" -> "HASTE";
            case "JUMP" -> "JUMP_BOOST";
            case "CONFUSION" -> "NAUSEA";
            case "SLOW" -> "SLOWNESS";
            default -> s;
        };
    }
}
