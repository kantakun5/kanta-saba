package dev.fugu.cooking.buff;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.core.CookingBuffCaps;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure logic for 1-slot cooking buff replacement, higher potion/beacon protection,
 * deterministic 50% satiety hunger-drain mitigation, and safe {@code HEALTH_BOOST} HP clamping.
 */
public final class BuffProtectionLogic {
    public record ActiveEffect(String effectType, int amplifier, int durationTicks) {
        public ActiveEffect {
            effectType = CookingBuffCaps.normalize(effectType);
            amplifier = Math.max(0, amplifier);
            durationTicks = Math.max(0, durationTicks);
        }
    }

    public record RemovalPlan(
            List<String> effectsToRemove,
            List<BuffSpec> effectsToApply,
            List<String> protectedEffects) {}

    public record SatietyTickResult(int nextCounter, boolean cancelDrain) {}

    public record TrackedEffect(String effectType, int amplifier, int remainingTicks) {
        public TrackedEffect {
            effectType = CookingBuffCaps.normalize(effectType);
            amplifier = Math.max(0, amplifier);
            remainingTicks = Math.max(0, remainingTicks);
        }

        public TrackedEffect advanceTicks(int elapsedTicks) {
            int next = Math.max(0, remainingTicks - Math.max(0, elapsedTicks));
            return new TrackedEffect(effectType, amplifier, next);
        }

        public ActiveEffect toActiveEffect() {
            return new ActiveEffect(effectType, amplifier, remainingTicks);
        }
    }

    public record PersistedBuffState(
            String dishId,
            String displayName,
            int stars,
            int remainingTicks,
            boolean satiety,
            boolean bizarre,
            Map<String, TrackedEffect> trackedEffects) {
        public PersistedBuffState {
            remainingTicks = Math.max(0, remainingTicks);
            trackedEffects = trackedEffects == null ? Map.of() : Map.copyOf(trackedEffects);
        }
    }

    /** Tolerance ticks to absorb client/server tick drift since cooking applied the effect. */
    private static final int COOKING_REFRESH_TOLERANCE_TICKS = 40;

    private BuffProtectionLogic() {}

    /**
     * Protects superior non-cooking buffs (potions/beacons/skills):
     * skips overwriting when an existing non-cooking effect has strictly higher amplifier,
     * or equal amplifier with strictly longer remaining duration.
     */
    public static boolean shouldApplyEffect(
            int existingAmp,
            int existingDurationTicks,
            int newAmp,
            int newDurationTicks,
            boolean wasAppliedByCooking) {
        if (existingAmp < 0) {
            return true;
        }
        if (wasAppliedByCooking) {
            return true;
        }
        if (existingAmp > newAmp) {
            return false;
        }
        if (existingAmp == newAmp && existingDurationTicks > newDurationTicks) {
            return false;
        }
        return true;
    }

    public static boolean isProtectedNonCookingEffect(
            ActiveEffect currentExisting, ActiveEffect previousCooking) {
        if (currentExisting == null) {
            return false;
        }
        if (previousCooking == null) {
            return true;
        }
        if (currentExisting.amplifier() > previousCooking.amplifier()) {
            return true;
        }
        return currentExisting.amplifier() == previousCooking.amplifier()
                && currentExisting.durationTicks() > previousCooking.durationTicks() + COOKING_REFRESH_TOLERANCE_TICKS;
    }

    public static RemovalPlan planReplacement(
            Map<String, ActiveEffect> currentEffects,
            Map<String, ActiveEffect> previousCookingEffects,
            List<BuffSpec> nextBuffs) {
        Map<String, ActiveEffect> current = currentEffects == null ? Map.of() : currentEffects;
        Map<String, ActiveEffect> prevCooking = previousCookingEffects == null ? Map.of() : previousCookingEffects;

        List<String> toRemove = new ArrayList<>();
        Map<String, ActiveEffect> effectiveCurrent = new LinkedHashMap<>();
        for (Map.Entry<String, ActiveEffect> entry : current.entrySet()) {
            String key = CookingBuffCaps.normalize(entry.getKey());
            if (!key.isEmpty() && entry.getValue() != null) {
                effectiveCurrent.put(key, entry.getValue());
            }
        }

        for (Map.Entry<String, ActiveEffect> prevEntry : prevCooking.entrySet()) {
            String key = CookingBuffCaps.normalize(prevEntry.getKey());
            ActiveEffect existing = effectiveCurrent.get(key);
            if (existing != null && !isProtectedNonCookingEffect(existing, prevEntry.getValue())) {
                toRemove.add(key);
                effectiveCurrent.remove(key);
            }
        }

        List<BuffSpec> toApply = new ArrayList<>();
        List<String> protectedList = new ArrayList<>();
        if (nextBuffs != null) {
            for (BuffSpec spec : nextBuffs) {
                if (spec == null || !spec.hasPotionEffect()) {
                    continue;
                }
                String key = CookingBuffCaps.normalize(spec.effectType());
                int newTicks = Math.max(1, spec.durationSeconds()) * 20;
                ActiveEffect existing = effectiveCurrent.get(key);
                if (existing == null || shouldApplyEffect(
                        existing.amplifier(), existing.durationTicks(), spec.amplifier(), newTicks, false)) {
                    toApply.add(spec);
                } else {
                    protectedList.add(key);
                }
            }
        }
        return new RemovalPlan(List.copyOf(toRemove), List.copyOf(toApply), List.copyOf(protectedList));
    }

    /** Deterministic 50% hunger drain mitigation: cancels every 2nd hunger drain event. */
    public static SatietyTickResult stepSatietyDrain(int currentCounter) {
        int next = Math.max(0, currentCounter) + 1;
        boolean cancel = (next % 2) == 0;
        return new SatietyTickResult(next, cancel);
    }

    public static int clampExtendedTicks(int currentTicks, int extraSeconds) {
        int maxTicks = CookingBuffCaps.MAX_DURATION_SECONDS * 20;
        long target = (long) Math.max(0, currentTicks) + (long) Math.max(0, extraSeconds) * 20L;
        return (int) Math.min(maxTicks, target);
    }

    public static double clampHealthAfterBoostRemoval(double currentHealth, double newMaxHealth) {
        double safeMax = Math.max(1.0, Double.isFinite(newMaxHealth) ? newMaxHealth : 20.0);
        double safeCurrent = Double.isFinite(currentHealth) ? currentHealth : safeMax;
        return Math.max(1.0, Math.min(safeCurrent, safeMax));
    }

    public static Map<String, TrackedEffect> advanceTrackedEffects(
            Map<String, TrackedEffect> tracked, int elapsedTicks) {
        if (tracked == null || tracked.isEmpty()) {
            return Map.of();
        }
        Map<String, TrackedEffect> out = new LinkedHashMap<>();
        int delta = Math.max(0, elapsedTicks);
        for (Map.Entry<String, TrackedEffect> entry : tracked.entrySet()) {
            TrackedEffect eff = entry.getValue();
            if (eff == null) {
                continue;
            }
            TrackedEffect next = eff.advanceTicks(delta);
            if (next.remainingTicks() > 0) {
                out.put(entry.getKey(), next);
            }
        }
        return Map.copyOf(out);
    }

    public static PersistedBuffState advancePersistedState(PersistedBuffState state, int elapsedTicks) {
        if (state == null || elapsedTicks <= 0) {
            return state;
        }
        int nextRem = Math.max(0, state.remainingTicks() - elapsedTicks);
        Map<String, TrackedEffect> nextEffects = advanceTrackedEffects(state.trackedEffects(), elapsedTicks);
        return new PersistedBuffState(
                state.dishId(),
                state.displayName(),
                state.stars(),
                nextRem,
                state.satiety(),
                state.bizarre(),
                nextEffects);
    }

    public static Map<String, ActiveEffect> toActiveEffectMap(Map<String, TrackedEffect> tracked) {
        if (tracked == null || tracked.isEmpty()) {
            return Map.of();
        }
        Map<String, ActiveEffect> out = new LinkedHashMap<>();
        for (Map.Entry<String, TrackedEffect> entry : tracked.entrySet()) {
            TrackedEffect eff = entry.getValue();
            if (eff != null && eff.remainingTicks() > 0) {
                out.put(entry.getKey(), eff.toActiveEffect());
            }
        }
        return Map.copyOf(out);
    }

    public static String encodeTrackedEffects(Map<String, TrackedEffect> effects) {
        if (effects == null || effects.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (TrackedEffect eff : effects.values()) {
            if (eff == null || eff.effectType().isEmpty() || eff.remainingTicks() <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(eff.effectType())
                    .append(':').append(eff.amplifier())
                    .append(':').append(eff.remainingTicks());
        }
        return sb.toString();
    }

    public static Map<String, TrackedEffect> decodeTrackedEffects(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, TrackedEffect> out = new LinkedHashMap<>();
        for (String part : raw.split(";")) {
            String[] fields = part.split(":");
            if (fields.length < 3) {
                continue;
            }
            try {
                String key = CookingBuffCaps.normalize(fields[0]);
                int amp = Integer.parseInt(fields[1].strip());
                int remTicks = Integer.parseInt(fields[2].strip());
                if (!key.isEmpty() && remTicks > 0) {
                    out.put(key, new TrackedEffect(key, amp, remTicks));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Map.copyOf(out);
    }

    public static java.util.Optional<PersistedBuffState> restorePersistedState(
            String dishId,
            String displayName,
            Integer starsObj,
            Integer remainingTicksObj,
            Byte satietyByte,
            Byte bizarreByte,
            String encodedEffects) {
        if (dishId == null || dishId.isBlank()) {
            return java.util.Optional.empty();
        }
        int remainingTicks = remainingTicksObj == null ? 0 : remainingTicksObj;
        if (remainingTicks <= 0) {
            return java.util.Optional.empty();
        }
        int stars = starsObj == null ? 1 : Math.max(1, Math.min(3, starsObj));
        boolean satiety = satietyByte != null && satietyByte == 1;
        boolean bizarre = bizarreByte != null && bizarreByte == 1;
        Map<String, TrackedEffect> tracked = decodeTrackedEffects(encodedEffects);
        if (tracked.isEmpty() && !satiety) {
            return java.util.Optional.empty();
        }
        String safeName = (displayName == null || displayName.isBlank()) ? dishId.strip() : displayName.strip();
        return java.util.Optional.of(new PersistedBuffState(
                dishId.strip(), safeName, stars, remainingTicks, satiety, bizarre, tracked));
    }
}
