package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class HuntTicketTableTest {
    @Test
    void weightsCoverFullHundredWithoutMiss() {
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.fromUnitRoll(0));
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.fromUnitRoll(44));
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.fromUnitRoll(45));
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.fromUnitRoll(79));
        assertEquals(HuntTicketTable.Ticket.EPIC, HuntTicketTable.fromUnitRoll(80));
        assertEquals(HuntTicketTable.Ticket.EPIC, HuntTicketTable.fromUnitRoll(94));
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, HuntTicketTable.fromUnitRoll(95));
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, HuntTicketTable.fromUnitRoll(99));

        int[] counts = new int[HuntTicketTable.Ticket.values().length];
        for (int i = 0; i < 100; i++) {
            HuntTicketTable.Ticket t = HuntTicketTable.fromUnitRoll(i);
            counts[t.ordinal()]++;
        }
        assertEquals(0, counts[HuntTicketTable.Ticket.NONE.ordinal()]);
        assertEquals(45, counts[HuntTicketTable.Ticket.UNCOMMON.ordinal()]);
        assertEquals(35, counts[HuntTicketTable.Ticket.RARE.ordinal()]);
        assertEquals(15, counts[HuntTicketTable.Ticket.EPIC.ordinal()]);
        assertEquals(5, counts[HuntTicketTable.Ticket.LEGENDARY.ordinal()]);
    }

    @Test
    void bumpStopsAtLegendary() {
        assertEquals(HuntTicketTable.Ticket.UNCOMMON, HuntTicketTable.Ticket.NONE.bump());
        assertEquals(HuntTicketTable.Ticket.RARE, HuntTicketTable.Ticket.UNCOMMON.bump());
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, HuntTicketTable.Ticket.LEGENDARY.bump());
    }

    @Test
    void coinRangeInclusive() {
        assertEquals(300, HuntTicketTable.coins(0, 300, 500));
        assertEquals(500, HuntTicketTable.coins(200, 300, 500));
        HuntTicketTable.Roll roll = HuntTicketTable.roll(300, 500, 99, new Random(1));
        assertEquals(HuntTicketTable.Ticket.LEGENDARY, roll.ticket());
        assertTrue(roll.coins() >= 300 && roll.coins() <= 500);
    }
}
