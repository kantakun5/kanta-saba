package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class HuntTicketTableTest {
    @Test
    void weightsCoverFullHundred() {
        assertEquals(HuntTicketTable.Ticket.NONE, HuntTicketTable.fromUnitRoll(0));
        assertEquals(HuntTicketTable.Ticket.NONE, HuntTicketTable.fromUnitRoll(34));
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.fromUnitRoll(35));
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.fromUnitRoll(69));
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.fromUnitRoll(70));
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.fromUnitRoll(91));
        assertEquals(HuntTicketTable.Ticket.EPIC, HuntTicketTable.fromUnitRoll(92));
        assertEquals(HuntTicketTable.Ticket.EPIC, HuntTicketTable.fromUnitRoll(98));
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, HuntTicketTable.fromUnitRoll(99));
    }

    @Test
    void bumpStopsAtLegendary() {
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.Ticket.NONE.bump());
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.Ticket.UNCOMMON.bump());
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, HuntTicketTable.Ticket.LEGENDARY.bump());
    }

    @Test
    void coinRangeInclusive() {
        assertEquals(80, HuntTicketTable.coins(0, 80, 150));
        assertEquals(150, HuntTicketTable.coins(70, 80, 150));
        HuntTicketTable.Roll roll = HuntTicketTable.roll(80, 150, 99, new Random(1));
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, roll.ticket());
        assertTrue(roll.coins() >= 80 && roll.coins() <= 150);
    }
}
