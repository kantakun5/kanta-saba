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
}
