package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LifeNotesTest {
    @Test
    void rarePullsStartAtRare() {
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.COMMON));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.UNCOMMON));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.DIRT));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.POTETO));
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.RARE));
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.EPIC));
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.LEGENDARY));
        assertFalse(LifeNotes.rareTicket(null));
    }

    @Test
    void upsideClassificationPromotesUncommonOnly() {
        // B-279 D-7 (PL235): UNCOMMON upside lands in the RARE tier (classifyOutcomeTier rule).
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.UNCOMMON, true));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.UNCOMMON, false));
        // Lower upsides stay below RARE; base rarities are unaffected by the flag.
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.COMMON, true));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.POTETO, true));
        assertFalse(LifeNotes.rareTicket(GachaTicketItems.Rarity.DIRT, true));
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.RARE, false));
        assertTrue(LifeNotes.rareTicket(GachaTicketItems.Rarity.RARE, true));
        assertFalse(LifeNotes.rareTicket(null, true));
    }
}
