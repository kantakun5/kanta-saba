package dev.fugu.crafting;

/** Reroll mode for crafted affix items. */
public enum RerollMode {
    /** Re-rolls both rarity and affixes using the player's current workbench level weights. */
    FULL,
    /** Keeps current rarity and slot count, re-rolling only affix kinds. */
    KEEP_RARITY
}
