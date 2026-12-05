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
}
