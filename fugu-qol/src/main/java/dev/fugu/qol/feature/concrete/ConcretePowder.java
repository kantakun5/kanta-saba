package dev.fugu.qol.feature.concrete;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Pure concrete-powder mapping and drop accounting (B-243a §3.1 Q-10). No Bukkit calls. */
public final class ConcretePowder {

    public static final int MAX_CONSUMED = 64;
    public static final String WATER_CAULDRON_1 = "WATER_CAULDRON[level=1]";
    public static final String WATER_CAULDRON_2 = "WATER_CAULDRON[level=2]";
    public static final String WATER_CAULDRON_3 = "WATER_CAULDRON[level=3]";

    private static final Map<String, String> POWDER_TO_CONCRETE =
            Map.ofEntries(
                    Map.entry("WHITE_CONCRETE_POWDER", "WHITE_CONCRETE"),
                    Map.entry("ORANGE_CONCRETE_POWDER", "ORANGE_CONCRETE"),
                    Map.entry("MAGENTA_CONCRETE_POWDER", "MAGENTA_CONCRETE"),
                    Map.entry("LIGHT_BLUE_CONCRETE_POWDER", "LIGHT_BLUE_CONCRETE"),
                    Map.entry("YELLOW_CONCRETE_POWDER", "YELLOW_CONCRETE"),
                    Map.entry("LIME_CONCRETE_POWDER", "LIME_CONCRETE"),
                    Map.entry("PINK_CONCRETE_POWDER", "PINK_CONCRETE"),
                    Map.entry("GRAY_CONCRETE_POWDER", "GRAY_CONCRETE"),
                    Map.entry("LIGHT_GRAY_CONCRETE_POWDER", "LIGHT_GRAY_CONCRETE"),
                    Map.entry("CYAN_CONCRETE_POWDER", "CYAN_CONCRETE"),
                    Map.entry("PURPLE_CONCRETE_POWDER", "PURPLE_CONCRETE"),
                    Map.entry("BLUE_CONCRETE_POWDER", "BLUE_CONCRETE"),
                    Map.entry("BROWN_CONCRETE_POWDER", "BROWN_CONCRETE"),
                    Map.entry("GREEN_CONCRETE_POWDER", "GREEN_CONCRETE"),
                    Map.entry("RED_CONCRETE_POWDER", "RED_CONCRETE"),
                    Map.entry("BLACK_CONCRETE_POWDER", "BLACK_CONCRETE"));

    private ConcretePowder() {}

    /** Normalizes {@code minecraft:white_concrete_powder} / {@code WHITE_CONCRETE_POWDER} to the bare name. */
    public static String bareMaterial(String material) {
        if (material == null) {
            return "";
        }
        String s = material.trim().toUpperCase(Locale.ROOT);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < s.length()) {
            s = s.substring(colon + 1);
        }
        int bracket = s.indexOf('[');
        if (bracket >= 0) {
            s = s.substring(0, bracket);
        }
        return s;
    }

    public static boolean isConcretePowder(String material) {
        return POWDER_TO_CONCRETE.containsKey(bareMaterial(material));
    }

    public static Optional<String> resultMaterialFor(String powderMaterial) {
        return Optional.ofNullable(POWDER_TO_CONCRETE.get(bareMaterial(powderMaterial)));
    }

    /** Water level 1..3 for a water-cauldron BlockData string; 0 when not a water cauldron. */
    public static int waterLevelOf(String blockData) {
        if (blockData == null) {
            return 0;
        }
        if (!"WATER_CAULDRON".equals(bareMaterial(blockData))) {
            return 0;
        }
        String s = blockData.trim().toUpperCase(Locale.ROOT);
        if (s.contains("LEVEL=1")) {
            return 1;
        }
        if (s.contains("LEVEL=2")) {
            return 2;
        }
        if (s.contains("LEVEL=3")) {
            return 3;
        }
        return 0;
    }

    public static String waterCauldronData(int level) {
        return switch (level) {
            case 1 -> WATER_CAULDRON_1;
            case 2 -> WATER_CAULDRON_2;
            case 3 -> WATER_CAULDRON_3;
            default -> throw new IllegalArgumentException("water level must be 1..3: " + level);
        };
    }

    /** consumed = min(64, sourceBefore). */
    public static int consumedCount(int sourceBeforeCount) {
        if (sourceBeforeCount <= 0) {
            return 0;
        }
        return Math.min(MAX_CONSUMED, sourceBeforeCount);
    }

    /**
     * Right-click drop plan: hardened concrete goes to inventory up to the amount the inventory can
     * hold; the overflow is dropped at the player's feet. {@code invAdded + dropped == consumed}
     * always (no duplication, no loss).
     */
    public record DropPlan(int consumed, int invAdded, int dropped) {
        public DropPlan {
            if (consumed < 0 || invAdded < 0 || dropped < 0 || invAdded + dropped != consumed) {
                throw new IllegalArgumentException("drop plan must conserve count");
            }
        }
    }

    public static DropPlan planRightClickDrop(int sourceBeforeCount, int inventoryCapacityForResult) {
        int consumed = consumedCount(sourceBeforeCount);
        int invAdded = Math.min(consumed, Math.max(0, inventoryCapacityForResult));
        return new DropPlan(consumed, invAdded, consumed - invAdded);
    }

    /** Throw-in plan: consumed units become held concrete; the remainder stays on the source entity. */
    public record ThrowInPlan(int consumed, int remainingOnSourceEntity) {}

    public static ThrowInPlan planThrowIn(int sourceBeforeCount) {
        int consumed = consumedCount(sourceBeforeCount);
        return new ThrowInPlan(consumed, Math.max(0, sourceBeforeCount) - consumed);
    }

    /** Remaining world count after pickup events have removed {@code deltaSum} units. */
    public static int remainingAfter(int droppedOrRemaining, int deltaSum) {
        return Math.max(0, droppedOrRemaining - Math.max(0, deltaSum));
    }
}
