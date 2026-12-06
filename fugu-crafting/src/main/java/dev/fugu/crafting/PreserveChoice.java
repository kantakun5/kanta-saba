package dev.fugu.crafting;

enum PreserveStation {
    ANVIL,
    SMITHING,
    GRINDSTONE
}

final class PreserveChoice {
    private PreserveChoice() {}

    /** Anvil and smithing keep the primary item only. Grindstone falls back to the lower slot. */
    static AffixRecord kept(PreserveStation station, AffixRecord primary, AffixRecord secondary) {
        if (primary != null) {
            return primary;
        }
        if (station == PreserveStation.GRINDSTONE) {
            return secondary;
        }
        return null;
    }

    static int keptRerolls(
            PreserveStation station,
            AffixRecord primary,
            int primaryRerolls,
            AffixRecord secondary,
            int secondaryRerolls) {
        if (primary != null) {
            return Math.max(0, primaryRerolls);
        }
        if (station == PreserveStation.GRINDSTONE && secondary != null) {
            return Math.max(0, secondaryRerolls);
        }
        return 0;
    }

    /** Crafting-table repair keeps an existing affix without rerolling; higher rarity wins. */
    static AffixRecord bestForRepair(AffixRecord first, AffixRecord second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.rarity().ordinal() >= second.rarity().ordinal() ? first : second;
    }

    static int rerollsForRepair(
            AffixRecord first, int firstRerolls, AffixRecord second, int secondRerolls) {
        if (first != null && second != null) {
            return Math.max(0, Math.max(firstRerolls, secondRerolls));
        }
        if (first != null) {
            return Math.max(0, firstRerolls);
        }
        if (second != null) {
            return Math.max(0, secondRerolls);
        }
        return 0;
    }
}
