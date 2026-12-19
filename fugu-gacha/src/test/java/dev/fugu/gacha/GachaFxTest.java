package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GachaFxTest {
    @Test
    void epicOrAboveThreshold() {
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.RARE));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.EPIC));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.MORIMORI));
    }

    @Test
    void epicOrAboveBoundariesAndNull() {
        assertFalse(GachaFx.isEpicOrAbove(null));
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.DIRT));
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.POTETO));
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.COMMON));
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.UNCOMMON));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.ULTIMATE));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.LEGENDARY));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.GODLIKE));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.GOKUJO));
    }

    // B-290 held-ticket methods are null/offline-safe no-ops; the Bukkit-facing paths are
    // covered by the live scenario, so only the pure threshold contract is pinned here.
    @Test
    void heldTicketFxNoOpsOnNullPlayer() {
        GachaFx.revealHeldTicket(null, null, null);
        GachaFx.heldFakeout(null, true, GachaTicketItems.Rarity.EPIC, null);
        GachaFx.heldFakeout(null, false, null, null);
        GachaFx.tickSpin(null, 3, 44);
        GachaFx.stopReel(null, 1, true);
    }
}
