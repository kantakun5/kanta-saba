package dev.fugu.map.core.party;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.party.PartyPinRulesEngine.PartyPin;
import dev.fugu.map.core.party.PartyPinRulesEngine.PartyPinResult;
import dev.fugu.map.core.party.PartyPinRulesEngine.PartyPinStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PartyPinRulesEngineTest {
    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    private static final UUID PARTY = uuid(900);

    private PartyPin pin(int id, UUID owner, long createdAt) {
        return new PartyPin(uuid(id), PARTY, owner, "world", 1, 64, 2, "pin" + id, "forest_green", createdAt);
    }

    @Test
    void firstThreePinsAccepted() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        UUID owner = uuid(1);
        for (int i = 1; i <= 3; i++) {
            PartyPinResult r = e.addPin(pin(i, owner, i * 10L));
            assertEquals(PartyPinStatus.OK, r.status());
            assertTrue(r.replacedPin().isEmpty());
        }
        assertEquals(3, e.totalCount());
        assertEquals(3, e.countOf(owner));
    }

    @Test
    void fourthPinFifoReplacesOwnersOldest() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        UUID owner = uuid(1);
        UUID other = uuid(2);
        e.addPin(pin(1, owner, 30L));
        e.addPin(pin(2, owner, 10L)); // oldest by createdAt, inserted second
        e.addPin(pin(3, owner, 20L));
        e.addPin(pin(4, other, 40L));
        PartyPinResult r = e.addPin(pin(5, owner, 50L));
        assertEquals(PartyPinStatus.OK, r.status());
        assertEquals(uuid(2), r.replacedPin().orElseThrow().pinId());
        assertEquals(4, e.totalCount());
        assertEquals(3, e.countOf(owner));
        assertTrue(e.pins().stream().noneMatch(p -> p.pinId().equals(uuid(2))));
        assertEquals(1, e.countOf(other), "other owner's pins must be untouched");
    }

    @Test
    void total12RejectsOwnerBelowLimitWithoutDeletingOthers() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        UUID[] owners = { uuid(1), uuid(2), uuid(3), uuid(4) };
        int id = 1;
        for (UUID owner : owners) {
            for (int i = 0; i < 3; i++) {
                assertEquals(PartyPinStatus.OK, e.addPin(pin(id++, owner, id)).status());
            }
        }
        assertEquals(12, e.totalCount());
        // Owner with 2 pins: give one slot back by removing, then refill to 11... then 12 again via owner5x1? simpler:
        // New owner with 0 pins is refused and nothing is deleted.
        PartyPinResult rejected = e.addPin(pin(100, uuid(5), 1000L));
        assertEquals(PartyPinStatus.PARTY_TOTAL_LIMIT_REACHED, rejected.status());
        assertTrue(rejected.pin().isEmpty());
        assertEquals(12, e.totalCount());
        // Owner who holds 2 pins < 3> is also refused at total 12: free one own pin first? That drops total to 11.
        // Instead verify the dedicated below-limit case on a fresh engine below.
    }

    @Test
    void ownerWithTwoPinsAtTotal12IsRejected() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        // Fill: ownerA 2 pins, three other owners 3 each = 11, plus one more = 12.
        e.addPin(pin(1, uuid(1), 1));
        e.addPin(pin(2, uuid(1), 2));
        int id = 3;
        for (int owner = 2; owner <= 4; owner++) {
            for (int i = 0; i < 3; i++) {
                e.addPin(pin(id++, uuid(owner), id));
            }
        }
        e.addPin(pin(12, uuid(5), 12));
        assertEquals(12, e.totalCount());
        assertEquals(2, e.countOf(uuid(1)));
        PartyPinResult r = e.addPin(pin(13, uuid(1), 13));
        assertEquals(PartyPinStatus.PARTY_TOTAL_LIMIT_REACHED, r.status());
        assertEquals(12, e.totalCount());
        assertEquals(2, e.countOf(uuid(1)));
    }

    @Test
    void ownerWithThreeAtTotal12ReplacesOwnPin() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        int id = 1;
        for (int owner = 1; owner <= 4; owner++) {
            for (int i = 0; i < 3; i++) {
                e.addPin(pin(id++, uuid(owner), id));
            }
        }
        assertEquals(12, e.totalCount());
        PartyPinResult r = e.addPin(pin(99, uuid(1), 999L));
        assertEquals(PartyPinStatus.OK, r.status());
        assertTrue(r.replacedPin().isPresent());
        assertEquals(uuid(1), r.replacedPin().orElseThrow().pinId());
        assertEquals(12, e.totalCount());
        assertEquals(3, e.countOf(uuid(1)));
    }

    @Test
    void removingPinFreesSlot() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        int id = 1;
        for (int owner = 1; owner <= 4; owner++) {
            for (int i = 0; i < 3; i++) {
                e.addPin(pin(id++, uuid(owner), id));
            }
        }
        assertTrue(e.removePin(uuid(1)));
        assertEquals(11, e.totalCount());
        assertEquals(PartyPinStatus.OK, e.addPin(pin(50, uuid(5), 50L)).status());
        assertFalse(e.removePin(uuid(12345)));
        assertFalse(e.removePin(uuid(2), uuid(1))); // wrong owner
    }

    @Test
    void pinsNeverExpireAndDisbandClearsAll() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        e.addPin(pin(1, uuid(1), 0L));
        e.addPin(pin(2, uuid(2), 0L));
        // No expiry API exists by design; ancient pins remain until removed/disband.
        assertEquals(2, e.pins().size());
        e.onPartyDisbanded();
        assertEquals(0, e.totalCount());
        assertTrue(e.pins().isEmpty());
        e.addPin(pin(3, uuid(1), 10L));
        e.clearAll();
        assertEquals(0, e.totalCount());
    }

    @Test
    void validationAndOrdering() {
        PartyPinRulesEngine e = new PartyPinRulesEngine(PARTY);
        e.addPin(pin(3, uuid(1), 30L));
        e.addPin(pin(1, uuid(1), 10L));
        e.addPin(pin(2, uuid(1), 20L));
        List<PartyPin> ordered = e.pins();
        assertEquals(uuid(1), ordered.get(0).pinId());
        assertEquals(uuid(2), ordered.get(1).pinId());
        assertEquals(uuid(3), ordered.get(2).pinId());

        assertThrows(IllegalArgumentException.class, () -> new PartyPin(uuid(9), PARTY, uuid(1), "world",
                Double.NaN, 0, 0, "x", "forest_green", 0));
        assertThrows(IllegalArgumentException.class, () -> new PartyPin(uuid(9), PARTY, uuid(1), "world",
                0, 0, 0, "x".repeat(33), "forest_green", 0));
        assertThrows(IllegalArgumentException.class, () -> new PartyPin(uuid(9), PARTY, uuid(1), "world",
                0, 0, 0, "x", "neon", 0));
        PartyPinRulesEngine otherParty = new PartyPinRulesEngine(uuid(901));
        assertThrows(IllegalArgumentException.class, () -> otherParty.addPin(pin(7, uuid(1), 0L)));
        PartyPinResult dup = e.addPin(pin(1, uuid(2), 99L));
        assertEquals(PartyPinStatus.INVALID_ARGUMENT, dup.status());
    }
}
