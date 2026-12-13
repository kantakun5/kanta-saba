package dev.fugu.cooking.feast;

import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.core.CookingBuffCaps;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure business logic for placed feast platters: placement limits, raid-world blocking,
 * 3-second eat debouncing, progressive 3D model resolution (full/mid/low),
 * gathering bonus (2+ distinct players -> +120s capped at 600s), and untouched owner reclaim.
 */
public final class FeastLogic {
    public static final int DEFAULT_MAX_FEASTS_PER_PLAYER = 4;
    public static final long DEFAULT_EAT_DEBOUNCE_MS = 3_000L;
    public static final int DEFAULT_GATHERING_BONUS_SECONDS = 120;
    public static final int MAX_BUFF_DURATION_SECONDS = CookingBuffCaps.MAX_DURATION_SECONDS;

    public record GatheringBonusOutcome(
            List<String> updatedEaters, boolean active, boolean newlyActivated, int bonusSeconds) {}

    private FeastLogic() {}

    public static boolean isRaidWorld(String worldName) {
        return worldName != null && worldName.strip().toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public static boolean canPlaceMore(int currentOwnedCount, int maxAllowed) {
        return currentOwnedCount < Math.max(1, maxAllowed);
    }

    /**
     * Checks whether a player can eat another serving given their last eat timestamp.
     * A negative {@code lastEatMs} indicates the player has not eaten yet.
     */
    public static boolean canEatNow(long lastEatMs, long nowMs, long debounceMs) {
        if (lastEatMs < 0L) {
            return true;
        }
        if (nowMs < lastEatMs) {
            return false;
        }
        return (nowMs - lastEatMs) >= Math.max(0L, debounceMs);
    }

    public static long remainingDebounceMs(long lastEatMs, long nowMs, long debounceMs) {
        if (lastEatMs < 0L) {
            return 0L;
        }
        long required = Math.max(0L, debounceMs);
        long elapsed = nowMs - lastEatMs;
        if (elapsed < 0L) {
            return required;
        }
        return Math.max(0L, required - elapsed);
    }

    /**
     * Resolves the 3D display model ID for a placed feast:
     * <ul>
     *   <li>Standard 6 feast platters -> {@code feast_<id>_<full|mid|low>}</li>
     *   <li>AI {@code platter} -> {@code vessel_platter} / {@code vessel_platter_mid} / {@code vessel_platter_low}</li>
     *   <li>Other ★3 standard dishes -> {@code dish_<id>}</li>
     *   <li>Other ★3 AI dishes -> {@code vessel_<type>}</li>
     * </ul>
     */
    public static String resolveFeastModelId(
            String dishId, String vesselKey, int servingsLeft, int maxServings) {
        Optional<DishDefinition> standardOpt = DishCatalog.byId(dishId);
        if (standardOpt.isPresent()) {
            DishDefinition def = standardOpt.get();
            if (def.isFeastPlatter()) {
                return def.feastModelId(servingsLeft, maxServings);
            }
            return def.itemModelId();
        }
        if (vesselKey != null && !vesselKey.isBlank()) {
            String normVessel = vesselKey.strip().toLowerCase(Locale.ROOT);
            if (normVessel.startsWith("vessel_")) {
                normVessel = normVessel.substring("vessel_".length());
            }
            AiVesselType vessel = AiVesselType.fromId(normVessel);
            return vessel.feastModelId(servingsLeft, maxServings);
        }
        if (dishId != null && !dishId.isBlank() && !dishId.strip().toLowerCase(Locale.ROOT).startsWith("ai:")) {
            return "dish_" + dishId.strip().toLowerCase(Locale.ROOT);
        }
        return AiVesselType.PLATTER.feastModelId(servingsLeft, maxServings);
    }

    public static int distinctEaterCount(Collection<String> eaters) {
        if (eaters == null || eaters.isEmpty()) {
            return 0;
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String eater : eaters) {
            if (eater != null && !eater.isBlank()) {
                unique.add(eater.strip().toLowerCase(Locale.ROOT));
            }
        }
        return unique.size();
    }

    public static boolean isDandanBonusActive(Collection<String> eaters) {
        return distinctEaterCount(eaters) >= 2;
    }

    public static List<String> addDistinctEater(List<String> currentEaters, String eaterUuid) {
        Set<String> ordered = new LinkedHashSet<>();
        if (currentEaters != null) {
            for (String e : currentEaters) {
                if (e != null && !e.isBlank()) {
                    ordered.add(e.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (eaterUuid != null && !eaterUuid.isBlank()) {
            ordered.add(eaterUuid.strip().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(new ArrayList<>(ordered));
    }

    public static GatheringBonusOutcome evaluateGathering(
            List<String> currentEaters, String newEaterUuid, int bonusSeconds) {
        boolean wasActive = isDandanBonusActive(currentEaters);
        List<String> updated = addDistinctEater(currentEaters, newEaterUuid);
        boolean nowActive = isDandanBonusActive(updated);
        boolean newlyActivated = !wasActive && nowActive;
        int effectiveBonus = nowActive ? Math.max(0, bonusSeconds) : 0;
        return new GatheringBonusOutcome(updated, nowActive, newlyActivated, effectiveBonus);
    }

    public static int clampBonusDurationSeconds(int currentRemainingSeconds, int bonusSeconds) {
        long sum = (long) Math.max(0, currentRemainingSeconds) + (long) Math.max(0, bonusSeconds);
        return (int) Math.min(MAX_BUFF_DURATION_SECONDS, sum);
    }

    public static boolean canOwnerReclaim(
            UUID ownerUuid, UUID actorUuid, int servingsLeft, int maxServings) {
        if (ownerUuid == null || actorUuid == null) {
            return false;
        }
        return canOwnerReclaim(ownerUuid.toString(), actorUuid.toString(), servingsLeft, maxServings);
    }

    public static boolean canOwnerReclaim(
            String ownerUuid, String actorUuid, int servingsLeft, int maxServings) {
        if (ownerUuid == null || ownerUuid.isBlank() || actorUuid == null || actorUuid.isBlank()) {
            return false;
        }
        if (maxServings <= 0 || servingsLeft != maxServings) {
            return false;
        }
        return ownerUuid.strip().equalsIgnoreCase(actorUuid.strip());
    }

    public static String formatServingsLabel(int servingsLeft, int maxServings) {
        return "残り " + Math.max(0, servingsLeft) + "/" + Math.max(1, maxServings) + " 人前";
    }
}
