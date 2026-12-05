package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.Map;
import org.junit.jupiter.api.Test;

class B154CraftAffixGuardTest {
    @Test
    void affixInsertionTagMatchesEnchantBridgeContract() {
        assertEquals(EnchantBridgeContract.LORE_INSERTION_AFFIX, CraftKeys.MARKER);
        assertTrue(EnchantBridgeContract.isAffixLoreInsertion(CraftKeys.MARKER));
    }

    @Test
    void protectedPdcAndOver255GuardBlocksFalseAffixStamps() {
        // Gacha prize item is always protected against new crafting affix stamps.
        assertTrue(
                CraftSnapshotGuard.isProtectedFromNewStampParts(
                        true, Map.of(), null, Map.of()));

        // Lv > 255 true enchant in per-enchant PDC or legacy PDC is protected.
        assertTrue(
                CraftSnapshotGuard.isProtectedFromNewStampParts(
                        false, Map.of("sharpness", 2048), null, Map.of()));
        assertTrue(
                CraftSnapshotGuard.isProtectedFromNewStampParts(
                        false, Map.of(), 2048, Map.of()));
        assertTrue(
                CraftSnapshotGuard.isProtectedFromNewStampParts(
                        false, Map.of(), null, Map.of("minecraft:sharpness", 256)));

        // Non-gacha <= 255 item is not auto-protected by level alone.
        assertFalse(
                CraftSnapshotGuard.isProtectedFromNewStampParts(
                        false, Map.of("sharpness", 255), 255, Map.of("minecraft:sharpness", 5)));
    }

    @Test
    void shouldStampSlotBlocksProtectedAndBridgeRefreshedPreexistingItems() {
        // Pre-existing item whose FuguEnchantBridge stat-lore/sig refreshed in the 1-tick race.
        assertFalse(CraftSnapshotGuard.shouldStampSlot(false, false, true, true));

        // Protected gacha / Lv2048 item is never stamped even across slot moves.
        assertFalse(CraftSnapshotGuard.shouldStampSlot(false, true, false, false));

        // Already stamped item is never re-stamped.
        assertFalse(CraftSnapshotGuard.shouldStampSlot(true, false, false, false));

        // Genuinely newly crafted non-protected item is stamped.
        assertTrue(CraftSnapshotGuard.shouldStampSlot(false, false, false, false));
        assertTrue(CraftSnapshotGuard.shouldStampSlot(false, false, true, false));
    }
}
