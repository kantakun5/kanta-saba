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
}
