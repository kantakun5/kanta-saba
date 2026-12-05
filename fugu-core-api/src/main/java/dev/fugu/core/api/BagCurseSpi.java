package dev.fugu.core.api;

import java.util.UUID;

/** Curse inspection & cleanup SPI registered in Bukkit ServicesManager by FuguBags. */
public interface BagCurseSpi {
    /** Max effective VANISHING_CURSE level (vanilla/stored/PDC) among items inside bagId, or 0. */
    int maxVanishingLevelInBag(UUID bagId);

    /** True if bagId contains any item with VANISHING_CURSE (vanilla/stored/PDC). */
    boolean bagHasVanishingContents(UUID bagId);

    /** Removes all items with VANISHING_CURSE from bagId; returns number of slots cleared. */
    int stripVanishingItemsInBag(UUID bagId);

    /** Closes any open view and permanently deletes/retires bagId from bags storage. */
    boolean deleteBagInstance(UUID bagId);
}
