package dev.fugu.map.pin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.db.MapDatabase;
import dev.fugu.map.party.FuguPartyManager;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapPinServiceTest {
    private static final long T0 = 1_700_000_300_000L;

    @TempDir
    Path tempDir;

    private MapDatabase newDb() {
        return new MapDatabase(tempDir.resolve("map.db"));
    }

    private static MapPinService newService(MapDatabase db, FuguPartyManager party) {
        return new MapPinService(db, party, FuguMapConfig.defaults());
    }

    private static UUID createPartyWithMembers(
            FuguPartyManager party, UUID leader, String leaderName, UUID... members) {
        var created = party.createParty(leader, leaderName);
        UUID partyId = created.snapshot().orElseThrow().partyId();
        long now = T0;
        for (UUID member : members) {
            assertEquals(PartyService.PartyActionStatus.OK, party.invite(leader, member, now).status());
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    party.acceptInvite(member, "M-" + member, Optional.of(leader), now).status());
        }
        return partyId;
    }

    @Test
    void quickPinAutoNumbersAndUsesDefaults() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var first = pins.createQuickPersonalPin(owner, "world", 1, 64, 2, T0);
            assertTrue(first.ok(), first.message());
            var second = pins.createQuickPersonalPin(owner, "world", 3, 64, 4, T0 + 1);
            assertTrue(second.ok(), second.message());

            var listed = pins.listPersonalPins(owner);
            assertEquals(2, listed.size());
            assertEquals("ピン #1", listed.get(0).name());
            assertEquals("ピン #2", listed.get(1).name());
            assertEquals("forest_green", listed.get(0).dyeColorId());
            assertEquals("pin", listed.get(0).icon());
            assertEquals(first.pinId(), listed.get(0).pinId());
        }
    }

    @Test
    void personalPinLimitIsFifty() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            for (int i = 0; i < 50; i++) {
                var created = pins.createPersonalPin(
                    owner, "world", i, 64, i, "p" + i, "pin", "forest_green", T0 + i);
                assertTrue(created.ok(), "pin " + i + ": " + created.message());
            }
            var fiftyFirst = pins.createPersonalPin(
                    owner, "world", 99, 64, 99, "overflow", "pin", "forest_green", T0 + 100);
            assertFalse(fiftyFirst.ok());
            assertEquals(MapPinService.ERROR_PIN_LIMIT_EXCEEDED, fiftyFirst.errorCode());
            assertEquals(50, pins.listPersonalPins(owner).size());
            // Quick create is subject to the same limit.
            assertFalse(pins.createQuickPersonalPin(owner, "world", 0, 64, 0, T0 + 101).ok());
        }
    }

    @Test
    void nameSanitizationStripsControlCharsAndTruncatesTo32() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var created = pins.createPersonalPin(
                    owner, "world", 1, 64, 1, "ab\ncd\u0001ef\tgh", "pin", "forest_green", T0);
            assertTrue(created.ok(), created.message());
            assertEquals("abcdefgh", pins.listPersonalPins(owner).get(0).name());

            String longName = "あ".repeat(40);
            var truncated = pins.createPersonalPin(
                    owner, "world", 2, 64, 2, longName, "pin", "forest_green", T0 + 1);
            assertTrue(truncated.ok(), truncated.message());
            var names = pins.listPersonalPins(owner).stream().map(MapDatabase.PersonalPinRow::name).toList();
            assertEquals("あ".repeat(32), names.get(1));

            var blank = pins.createPersonalPin(
                    owner, "world", 3, 64, 3, " \n\u0001 ", "pin", "forest_green", T0 + 2);
            assertFalse(blank.ok());
            assertEquals(MapPinService.ERROR_INVALID_NAME, blank.errorCode());
        }
    }

    @Test
    void dyeColorValidationRejectsUnknownIdsAndDefaultsBlank() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var bad = pins.createPersonalPin(
                    owner, "world", 1, 64, 1, "x", "pin", "neon_pink", T0);
            assertFalse(bad.ok());
            assertEquals(MapPinService.ERROR_INVALID_DYE_COLOR, bad.errorCode());

            var defaulted = pins.createPersonalPin(owner, "world", 1, 64, 1, "x", "pin", null, T0);
            assertTrue(defaulted.ok(), defaulted.message());
            assertEquals("forest_green", pins.listPersonalPins(owner).get(0).dyeColorId());
        }
    }

    @Test
    void unmappedWorldRejectedForPersonalPartyAndSharedPins() {
        UUID owner = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            createPartyWithMembers(party, leader, "Leader");

            assertEquals(MapPinService.ERROR_UNMAPPED_WORLD,
                    pins.createPersonalPin(owner, "fugu_raid", 1, 64, 1, "x", "pin", "forest_green", T0)
                            .errorCode());
            assertEquals(MapPinService.ERROR_UNMAPPED_WORLD,
                    pins.createQuickPersonalPin(owner, "fugu_hunt_arena", 1, 64, 1, T0).errorCode());
            assertEquals(MapPinService.ERROR_UNMAPPED_WORLD,
                    pins.placePartyPin(leader, "fugu_raid", 1, 64, 1, "x", "forest_green", T0).errorCode());
            assertTrue(pins.recordSharedCoord(owner, "Owner", "fugu_raid", 1, 64, 1, T0).isEmpty());
        }
    }

    @Test
    void personalPinUpdateAndDeleteEnforceOwnership() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var created = pins.createPersonalPin(owner, "world", 1, 64, 1, "mine", "pin", "steel_blue", T0);
            assertTrue(created.ok(), created.message());

            assertFalse(pins.updatePersonalPin(stranger, created.pinId(), "hacked", "pin", "steel_blue", T0 + 1).ok());
            assertTrue(pins.updatePersonalPin(owner, created.pinId(), "renamed", "star", "crimson_red", T0 + 1).ok());
            assertFalse(pins.deletePersonalPin(stranger, created.pinId()).ok());
            assertTrue(pins.deletePersonalPin(owner, created.pinId()).ok());
            assertTrue(pins.listPersonalPins(owner).isEmpty());
        }
    }

    @Test
    void partyPinsFollowThreePerPlayerFifoRule() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            UUID partyId = createPartyWithMembers(party, leader, "Leader", member);

            UUID firstPin = null;
            for (int i = 0; i < 3; i++) {
                var placed = pins.placePartyPin(leader, "world", i, 64, i, "L" + i, "forest_green", T0 + i);
                assertTrue(placed.ok(), placed.message());
                if (i == 0) {
                    firstPin = placed.pinId();
                }
            }
            assertEquals(3, pins.listPartyPins(partyId).size());

            var fourth = pins.placePartyPin(leader, "world", 9, 64, 9, "L3", "forest_green", T0 + 3);
            assertTrue(fourth.ok(), fourth.message());
            var after = pins.listPartyPins(partyId);
            assertEquals(3, after.size());
            final UUID evictedPinId = firstPin;
            assertTrue(after.stream().noneMatch(p -> p.pinId().equals(evictedPinId)),
                    "oldest own pin must be FIFO-replaced");
            assertTrue(after.stream().anyMatch(p -> p.pinId().equals(fourth.pinId())));
        }
    }

    @Test
    void partyPinTotalLimitRefusesWhenActorHoldsFewerThanThree() {
        UUID leader = UUID.randomUUID();
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        UUID m3 = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            UUID partyId = createPartyWithMembers(party, leader, "Leader", m1, m2, m3);

            // 4 members x 3 pins = 12 total.
            for (UUID owner : new UUID[] {leader, m1, m2, m3}) {
                for (int i = 0; i < 3; i++) {
                    var placed = pins.placePartyPin(owner, "world", i, 64, i, "p", "forest_green", T0 + i);
                    assertTrue(placed.ok(), placed.message());
                }
            }
            assertEquals(12, pins.listPartyPins(partyId).size());

            // A 5th member holding 0 pins is refused without deleting anyone else's pin.
            UUID m4 = UUID.randomUUID();
            assertEquals(PartyService.PartyActionStatus.OK, party.invite(leader, m4, T0 + 10_000L).status());
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    party.acceptInvite(m4, "M4", Optional.of(leader), T0 + 10_000L).status());
            var refused = pins.placePartyPin(m4, "world", 0, 64, 0, "x", "forest_green", T0 + 11_000L);
            assertFalse(refused.ok());
            assertEquals(MapPinService.ERROR_PARTY_PIN_LIMIT, refused.errorCode());
            assertEquals(12, pins.listPartyPins(partyId).size());

            // But a member already holding 3 may FIFO-replace their own oldest pin.
            var replaced = pins.placePartyPin(leader, "world", 5, 64, 5, "y", "forest_green", T0 + 12_000L);
            assertTrue(replaced.ok(), replaced.message());
            assertEquals(12, pins.listPartyPins(partyId).size());
        }
    }

    @Test
    void partyPinRemovalRulesOwnerOrLeaderOnly() {
        UUID leader = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID otherMember = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            UUID partyId = createPartyWithMembers(party, leader, "Leader", owner, otherMember);

            var placed = pins.placePartyPin(owner, "world", 1, 64, 1, "mine", "forest_green", T0);
            assertTrue(placed.ok(), placed.message());

            var forbidden = pins.removePartyPin(otherMember, placed.pinId());
            assertFalse(forbidden.ok());
            assertEquals(MapPinService.ERROR_NOT_OWNER, forbidden.errorCode());
            assertEquals(1, pins.listPartyPins(partyId).size());

            // Leader may remove a member's pin.
            assertTrue(pins.removePartyPin(leader, placed.pinId()).ok());
            assertTrue(pins.listPartyPins(partyId).isEmpty());

            // Owner may remove their own pin.
            var placed2 = pins.placePartyPin(owner, "world", 2, 64, 2, "mine2", "forest_green", T0 + 1);
            assertTrue(placed2.ok(), placed2.message());
            assertTrue(pins.removePartyPin(owner, placed2.pinId()).ok());
        }
    }

    @Test
    void partyPinPlacementRequiresPartyMembership() {
        UUID solo = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var result = pins.placePartyPin(solo, "world", 1, 64, 1, "x", "forest_green", T0);
            assertFalse(result.ok());
            assertEquals(MapPinService.ERROR_NOT_IN_PARTY, result.errorCode());
        }
    }

    @Test
    void disbandClearsAllPartyPinsIncludingAfterRestart() {
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            UUID partyId = createPartyWithMembers(party, leader, "Leader");
            assertTrue(pins.placePartyPin(leader, "world", 1, 64, 1, "x", "forest_green", T0).ok());
            assertEquals(1, pins.listPartyPins(partyId).size());

            // A fresh service restores the persisted pin rule state.
            MapPinService restored = newService(db, new FuguPartyManager(db));
            assertEquals(1, restored.listPartyPins(partyId).size());

            restored.onPartyDisbanded(partyId);
            assertTrue(restored.listPartyPins(partyId).isEmpty());
            assertTrue(db.loadAllPartyPins().isEmpty());
        }
    }

    @Test
    void sharedCoordPinExpiresAfterTtl() {
        UUID sharer = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var pin = pins.recordSharedCoord(sharer, "Sharer", "world", 10, 64, 20, T0).orElseThrow();
            assertEquals(T0 + 180_000L, pin.expiresAtMs());
            assertEquals(1, pins.activeSharedCoordPins(T0).size());
            assertEquals(1, pins.activeSharedCoordPins(T0 + 179_999L).size());
            assertTrue(pins.activeSharedCoordPins(T0 + 180_000L).isEmpty());
        }
    }

    @Test
    void sanitizeStripsLegacyAnsiAndFormatCodes() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            // Section-sign code, legacy & code, ANSI CSI, zero-width space (FORMAT),
            // BiDi embedding (FORMAT) and a soft hyphen (FORMAT) must all be removed.
            String dirty = "§a赤&lb\u001B[31m色\u200B\u202E緑\u00AD!";
            var created = pins.createPersonalPin(owner, "world", 1, 64, 1, dirty, "pin", "forest_green", T0);
            assertTrue(created.ok(), created.message());
            assertEquals("赤b色緑!", pins.listPersonalPins(owner).get(0).name());
            assertEquals("a b c", MapPinService.sanitize("a   b  c", 32));
            // Tab/newline are CONTROL characters and are removed outright (not collapsed).
            assertEquals("ab", MapPinService.sanitize("a\t\nb", 32));
        }
    }

    @Test
    void partyDisbandListenerAutomaticallyClearsPins() {
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            FuguPartyManager party = new FuguPartyManager(db);
            MapPinService pins = newService(db, party);
            UUID partyId = createPartyWithMembers(party, leader, "Leader");
            assertTrue(pins.placePartyPin(leader, "world", 1, 64, 1, "x", "forest_green", T0).ok());
            assertEquals(1, pins.listPartyPins(partyId).size());

            // No explicit onPartyDisbanded call: the constructor-registered party listener
            // must clear the pin state when the manager disbands the party.
            assertEquals(
                    PartyService.PartyActionStatus.OK, party.disband(leader).status());
            assertTrue(pins.listPartyPins(partyId).isEmpty());
            assertTrue(db.loadAllPartyPins().isEmpty());
        }
    }

    @Test
    void sharedCoordSharerNameIsSanitized() {
        UUID sharer = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            var pin = pins.recordSharedCoord(sharer, "§aBob\u200B", "world", 1, 64, 1, T0).orElseThrow();
            assertEquals("Bob", pin.sharerName());
        }
    }

    @Test
    void nonFiniteCoordinatesRejected() {
        UUID owner = UUID.randomUUID();
        try (MapDatabase db = newDb()) {
            MapPinService pins = newService(db, new FuguPartyManager(db));
            assertFalse(pins.createPersonalPin(
                    owner, "world", Double.NaN, 64, 0, "x", "pin", "forest_green", T0).ok());
            assertFalse(pins.createQuickPersonalPin(
                    owner, "world", 0, Double.POSITIVE_INFINITY, 0, T0).ok());
            assertTrue(pins.recordSharedCoord(owner, "O", "world", Double.NaN, 0, 0, T0).isEmpty());
        }
    }
}
