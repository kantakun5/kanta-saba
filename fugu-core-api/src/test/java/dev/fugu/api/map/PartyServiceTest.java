package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.api.party.PartyService.PartyActionResult;
import dev.fugu.api.party.PartyService.PartyActionStatus;
import dev.fugu.api.party.PartyService.PartyChangeListener;
import dev.fugu.api.party.PartyService.PartyInvite;
import dev.fugu.api.party.PartyService.PartyMember;
import dev.fugu.api.party.PartyService.PartySnapshot;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PartyServiceTest {
    private static final UUID PARTY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID MEMBER_B = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static PartyMember member(UUID uuid, long joinedAtMs) {
        return new PartyMember(uuid, "player-" + uuid, joinedAtMs);
    }

    @Test
    void constantsAndStatusEnumShape() {
        assertEquals(8, PartyService.MAX_PARTY_SIZE);
        assertEquals(60_000L, PartyService.INVITE_TTL_MS);
        assertEquals(10, PartyActionStatus.values().length);
        assertEquals(PartyActionStatus.OK, PartyActionStatus.valueOf("OK"));
        assertEquals(PartyActionStatus.INVITE_EXPIRED, PartyActionStatus.valueOf("INVITE_EXPIRED"));
        assertEquals(
                PartyActionStatus.TARGET_ALREADY_IN_PARTY,
                PartyActionStatus.valueOf("TARGET_ALREADY_IN_PARTY"));
    }

    @Test
    void partyMemberValidatesNullsAndJoinedAt() {
        PartyMember ok = member(LEADER, 0L);
        assertEquals(0L, ok.joinedAtMs());
        assertThrows(NullPointerException.class, () -> new PartyMember(null, "x", 0L));
        assertThrows(NullPointerException.class, () -> new PartyMember(LEADER, null, 0L));
        assertThrows(
                IllegalArgumentException.class, () -> new PartyMember(LEADER, "x", -1L));
    }

    @Test
    void partySnapshotDefensivelyCopiesAndValidates() {
        List<PartyMember> source = new ArrayList<>(List.of(member(LEADER, 1L), member(MEMBER_B, 2L)));
        PartySnapshot snapshot = new PartySnapshot(PARTY_ID, LEADER, source, 100L);
        source.clear();

        assertEquals(2, snapshot.members().size());
        assertEquals(PARTY_ID, snapshot.partyId());
        assertEquals(LEADER, snapshot.leaderUuid());
        assertTrue(snapshot.hasMember(MEMBER_B));
        assertFalse(snapshot.hasMember(UUID.randomUUID()));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.members().add(member(UUID.randomUUID(), 3L)));

        assertThrows(
                NullPointerException.class,
                () -> new PartySnapshot(null, LEADER, List.of(), 0L));
        assertThrows(
                NullPointerException.class,
                () -> new PartySnapshot(PARTY_ID, null, List.of(), 0L));
        assertThrows(
                NullPointerException.class,
                () -> new PartySnapshot(PARTY_ID, LEADER, null, 0L));
        assertThrows(
                NullPointerException.class,
                () -> new PartySnapshot(
                        PARTY_ID, LEADER, Arrays.asList(member(LEADER, 1L), null), 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PartySnapshot(PARTY_ID, LEADER, List.of(), -1L));
        // Duplicate member uuids are rejected.
        assertThrows(
                IllegalArgumentException.class,
                () -> new PartySnapshot(
                        PARTY_ID,
                        LEADER,
                        List.of(member(LEADER, 1L), member(LEADER, 2L)),
                        0L));
        // More than MAX_PARTY_SIZE members are rejected.
        List<PartyMember> tooMany = new ArrayList<>();
        for (int i = 0; i < PartyService.MAX_PARTY_SIZE + 1; i++) {
            tooMany.add(member(UUID.randomUUID(), i));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new PartySnapshot(PARTY_ID, LEADER, tooMany, 0L));
    }

    @Test
    void partySnapshotRequiresLeaderMembershipWhenMembersPresent() {
        // Leader outside a non-empty member list is rejected.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new PartySnapshot(
                                PARTY_ID, LEADER, List.of(member(MEMBER_B, 1L)), 0L));
        // An empty member snapshot remains allowed.
        PartySnapshot empty = new PartySnapshot(PARTY_ID, LEADER, List.of(), 0L);
        assertTrue(empty.members().isEmpty());
        // Leader among members is allowed regardless of position.
        PartySnapshot ok =
                new PartySnapshot(
                        PARTY_ID,
                        LEADER,
                        List.of(member(MEMBER_B, 1L), member(LEADER, 2L)),
                        0L);
        assertEquals(2, ok.members().size());
    }

    @Test
    void partyInviteValidatesWindowAndExpiryBoundary() {
        PartyInvite invite = new PartyInvite(PARTY_ID, LEADER, MEMBER_B, 1_000L, 61_000L);
        assertFalse(invite.isExpiredAt(60_999L));
        assertTrue(invite.isExpiredAt(61_000L));
        // expiresAtMs == createdAtMs is the degenerate (already expiring) boundary and is allowed.
        PartyInvite instant = new PartyInvite(PARTY_ID, LEADER, MEMBER_B, 500L, 500L);
        assertTrue(instant.isExpiredAt(500L));

        assertThrows(
                NullPointerException.class,
                () -> new PartyInvite(null, LEADER, MEMBER_B, 0L, 1L));
        assertThrows(
                NullPointerException.class,
                () -> new PartyInvite(PARTY_ID, null, MEMBER_B, 0L, 1L));
        assertThrows(
                NullPointerException.class,
                () -> new PartyInvite(PARTY_ID, LEADER, null, 0L, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PartyInvite(PARTY_ID, LEADER, MEMBER_B, -1L, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PartyInvite(PARTY_ID, LEADER, MEMBER_B, 2L, 1L));
    }

    @Test
    void partyActionResultFactoriesAndNullChecks() {
        PartySnapshot snapshot =
                new PartySnapshot(PARTY_ID, LEADER, List.of(member(LEADER, 1L)), 0L);
        PartyActionResult ok = PartyActionResult.ok(snapshot, "created");
        assertEquals(PartyActionStatus.OK, ok.status());
        assertEquals(Optional.of(snapshot), ok.snapshot());
        assertEquals("created", ok.message());

        PartyActionResult okWithoutSnapshot = PartyActionResult.ok("left");
        assertEquals(Optional.empty(), okWithoutSnapshot.snapshot());

        PartyActionResult fail =
                PartyActionResult.fail(PartyActionStatus.PARTY_FULL, "full");
        assertEquals(PartyActionStatus.PARTY_FULL, fail.status());
        assertEquals(Optional.empty(), fail.snapshot());
        assertThrows(
                IllegalArgumentException.class,
                () -> PartyActionResult.fail(PartyActionStatus.OK, "nope"));
        assertThrows(
                NullPointerException.class,
                () -> new PartyActionResult(null, Optional.empty(), "x"));
        assertThrows(
                NullPointerException.class,
                () -> new PartyActionResult(PartyActionStatus.OK, null, "x"));
        assertThrows(
                NullPointerException.class,
                () -> new PartyActionResult(PartyActionStatus.OK, Optional.empty(), null));
        assertThrows(NullPointerException.class, () -> PartyActionResult.ok(null, "x"));
    }

    @Test
    void listenerLambdaAndServiceStubAreUsable() {
        AtomicReference<UUID> seenParty = new AtomicReference<>();
        AtomicInteger seenCount = new AtomicInteger();
        PartyChangeListener listener =
                (partyId, affectedPlayers) -> {
                    seenParty.set(partyId);
                    seenCount.set(affectedPlayers.size());
                };
        listener.onPartyMembershipChanged(PARTY_ID, Set.of(LEADER, MEMBER_B));
        assertEquals(PARTY_ID, seenParty.get());
        assertEquals(2, seenCount.get());

        PartyService stub =
                new PartyService() {
                    @Override
                    public Optional<PartySnapshot> findPartyByMember(UUID playerUuid) {
                        return Optional.empty();
                    }

                    @Override
                    public Optional<PartySnapshot> findPartyById(UUID partyId) {
                        return Optional.empty();
                    }

                    @Override
                    public boolean areInSameParty(UUID a, UUID b) {
                        return false;
                    }

                    @Override
                    public Set<UUID> memberUuidsOf(UUID playerUuid) {
                        return Set.of();
                    }

                    @Override
                    public PartyActionResult createParty(UUID leaderUuid, String leaderName) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult acceptInvite(
                            UUID targetUuid,
                            String targetName,
                            Optional<UUID> inviterFilter,
                            long nowMs) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult leave(UUID memberUuid) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult kick(UUID leaderUuid, UUID targetUuid) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid) {
                        return fail();
                    }

                    @Override
                    public PartyActionResult disband(UUID leaderUuid) {
                        return fail();
                    }

                    @Override
                    public void addListener(PartyChangeListener listener) {}

                    @Override
                    public void removeListener(PartyChangeListener listener) {}

                    private PartyActionResult fail() {
                        return PartyActionResult.fail(
                                PartyActionStatus.INVALID_ARGUMENT, "stub");
                    }
                };

        assertTrue(stub.findPartyByMember(LEADER).isEmpty());
        assertFalse(stub.areInSameParty(LEADER, MEMBER_B));
        assertTrue(stub.memberUuidsOf(LEADER).isEmpty());
        assertEquals(
                PartyActionStatus.INVALID_ARGUMENT, stub.createParty(LEADER, "x").status());
        stub.addListener(listener);
        stub.removeListener(listener);
    }
}
