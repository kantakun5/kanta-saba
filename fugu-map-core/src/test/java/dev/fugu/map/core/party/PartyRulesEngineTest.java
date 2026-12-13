package dev.fugu.map.core.party;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.party.PartyRulesEngine.PartyActionResult;
import dev.fugu.map.core.party.PartyRulesEngine.PartyActionStatus;
import dev.fugu.map.core.party.PartyRulesEngine.PartyMember;
import dev.fugu.map.core.party.PartyRulesEngine.PartySnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PartyRulesEngineTest {
    private static UUID uuid(String suffix) {
        return UUID.fromString("00000000-0000-0000-0000-0000000000" + suffix);
    }

    private static final UUID LEADER = uuid("01");
    private static final UUID M2 = uuid("02");
    private static final UUID M3 = uuid("03");
    private static final UUID OUTSIDER = uuid("09");
    private static final UUID PARTY_ID = uuid("aa");

    private PartyRulesEngine engineWith(UUID leader, long now) {
        PartyRulesEngine e = new PartyRulesEngine();
        PartyActionResult r = e.createParty(PARTY_ID, leader, "Leader", now);
        assertEquals(PartyActionStatus.OK, r.status());
        return e;
    }

    private void join(PartyRulesEngine e, UUID leader, UUID member, String name, long now) {
        assertEquals(PartyActionStatus.OK, e.invite(leader, member, now).status());
        assertEquals(PartyActionStatus.OK,
                e.acceptInvite(member, name, Optional.of(leader), now + 1).status());
    }

    @Test
    void createPartyAndAlreadyInParty() {
        PartyRulesEngine e = engineWith(LEADER, 100L);
        var snap = e.findPartyByMember(LEADER).orElseThrow();
        assertEquals(PARTY_ID, snap.partyId());
        assertEquals(LEADER, snap.leaderUuid());
        assertEquals(1, snap.members().size());
        assertEquals(100L, snap.createdAtMs());
        assertEquals(PartyActionStatus.ALREADY_IN_PARTY, e.createParty(LEADER, "Again", 101L).status());
        assertTrue(e.findPartyByMember(OUTSIDER).isEmpty());
        assertEquals(Set.of(), e.memberUuidsOf(OUTSIDER));
    }

    @Test
    void inviteOnlyByLeaderAndNotToMembersOrSelf() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        join(e, LEADER, M2, "M2", 10L);
        assertEquals(PartyActionStatus.NOT_LEADER, e.invite(M2, M3, 20L).status());
        assertEquals(PartyActionStatus.NOT_IN_PARTY, e.invite(OUTSIDER, M3, 20L).status());
        assertEquals(PartyActionStatus.INVALID_ARGUMENT, e.invite(LEADER, LEADER, 20L).status());
        assertEquals(PartyActionStatus.TARGET_ALREADY_IN_PARTY, e.invite(LEADER, M2, 20L).status());
        PartyActionResult ok = e.invite(LEADER, M3, 20L);
        assertEquals(PartyActionStatus.OK, ok.status());
        assertTrue(ok.snapshot().isPresent());
        assertEquals(1, e.invitesFor(M3, 20L).size());
        assertEquals(20L + PartyRulesEngine.INVITE_TTL_MS, e.invitesFor(M3, 20L).get(0).expiresAtMs());
    }

    @Test
    void acceptAndExpiryBoundary() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        assertEquals(PartyActionStatus.OK, e.invite(LEADER, M2, 1_000L).status());
        // 60_999 is still valid (expires at 61_000, exclusive)
        assertEquals(PartyActionStatus.OK, e.acceptInvite(M2, "M2", Optional.empty(), 60_999L).status());
        assertTrue(e.areInSameParty(LEADER, M2));

        PartyRulesEngine e2 = engineWith(LEADER, 0L);
        assertEquals(PartyActionStatus.OK, e2.invite(LEADER, M2, 1_000L).status());
        assertEquals(PartyActionStatus.INVITE_EXPIRED,
                e2.acceptInvite(M2, "M2", Optional.empty(), 61_000L).status());
        // expired invite is consumed: retrying reports NOT_FOUND
        assertEquals(PartyActionStatus.INVITE_NOT_FOUND,
                e2.acceptInvite(M2, "M2", Optional.empty(), 61_001L).status());
        assertEquals(PartyActionStatus.INVITE_NOT_FOUND,
                e2.acceptInvite(M3, "M3", Optional.empty(), 0L).status());
    }

    @Test
    void alreadyInPartyCannotAcceptAnotherInvite() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        UUID otherLeader = uuid("51");
        assertEquals(PartyActionStatus.OK, e.createParty(uuid("bb"), otherLeader, "Other", 0L).status());
        assertEquals(PartyActionStatus.OK, e.invite(otherLeader, M2, 10L).status());
        assertEquals(PartyActionStatus.OK, e.invite(LEADER, M2, 10L).status());
        assertEquals(PartyActionStatus.OK, e.acceptInvite(M2, "M2", Optional.of(LEADER), 11L).status());
        assertEquals(PartyActionStatus.ALREADY_IN_PARTY,
                e.acceptInvite(M2, "M2", Optional.empty(), 12L).status());
    }

    @Test
    void multipleInvitesResolveByFilterOrNewest() {
        // Newest wins without a filter.
        PartyRulesEngine e = new PartyRulesEngine();
        UUID l1 = uuid("61");
        UUID l2 = uuid("62");
        e.createParty(uuid("c1"), l1, "L1", 0L);
        e.createParty(uuid("c2"), l2, "L2", 0L);
        e.invite(l1, M2, 100L);
        e.invite(l2, M2, 200L);
        PartyActionResult r = e.acceptInvite(M2, "M2", Optional.empty(), 300L);
        assertEquals(PartyActionStatus.OK, r.status());
        assertEquals(uuid("c2"), r.snapshot().orElseThrow().partyId());

        // Filter wins even when older.
        PartyRulesEngine e2 = new PartyRulesEngine();
        e2.createParty(uuid("c1"), l1, "L1", 0L);
        e2.createParty(uuid("c2"), l2, "L2", 0L);
        e2.invite(l1, M2, 100L);
        e2.invite(l2, M2, 200L);
        PartyActionResult r2 = e2.acceptInvite(M2, "M2", Optional.of(l1), 300L);
        assertEquals(uuid("c1"), r2.snapshot().orElseThrow().partyId());
        // Unknown filter finds nothing.
        PartyRulesEngine e3 = new PartyRulesEngine();
        e3.createParty(uuid("c1"), l1, "L1", 0L);
        e3.invite(l1, M2, 100L);
        assertEquals(PartyActionStatus.INVITE_NOT_FOUND,
                e3.acceptInvite(M2, "M2", Optional.of(uuid("77")), 200L).status());
    }

    @Test
    void partyFullAtInviteAndAtAccept() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        UUID[] members = new UUID[7];
        for (int i = 0; i < 7; i++) {
            members[i] = uuid(String.format("%02d", 10 + i));
            join(e, LEADER, members[i], "M" + i, 10L + i);
        }
        assertEquals(8, e.findPartyByMember(LEADER).orElseThrow().members().size());
        assertEquals(PartyActionStatus.PARTY_FULL, e.invite(LEADER, OUTSIDER, 100L).status());

        // Invite issued at 7 members, then party fills: accept must be refused as FULL.
        PartyRulesEngine e2 = engineWith(LEADER, 0L);
        for (int i = 0; i < 6; i++) {
            join(e2, LEADER, uuid(String.format("%02d", 10 + i)), "M" + i, 10L);
        }
        assertEquals(PartyActionStatus.OK, e2.invite(LEADER, OUTSIDER, 20L).status());
        join(e2, LEADER, uuid("20"), "Filler", 21L);
        assertEquals(8, e2.findPartyByMember(LEADER).orElseThrow().members().size());
        assertEquals(PartyActionStatus.PARTY_FULL,
                e2.acceptInvite(OUTSIDER, "Out", Optional.empty(), 22L).status());
    }

    @Test
    void leaderLeaveDelegatesToOldestThenUuidOrder() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        join(e, LEADER, uuid("05"), "Late", 100L); // joinedAt 101
        join(e, LEADER, uuid("04"), "EarlyUuid", 50L); // joinedAt 51, older by time
        PartyActionResult r = e.leave(LEADER);
        assertEquals(PartyActionStatus.OK, r.status());
        assertEquals(uuid("04"), r.snapshot().orElseThrow().leaderUuid());

        // Tie on joinedAtMs: smaller UUID wins regardless of insertion order.
        PartyRulesEngine e2 = engineWith(LEADER, 0L);
        join(e2, LEADER, uuid("07"), "High", 100L);
        // second member joins at same effective joinedAt via direct accept time 101 as well
        assertEquals(PartyActionStatus.OK, e2.invite(LEADER, uuid("06"), 100L).status());
        assertEquals(PartyActionStatus.OK,
                e2.acceptInvite(uuid("06"), "Low", Optional.of(LEADER), 101L).status());
        PartyActionResult r2 = e2.leave(LEADER);
        assertEquals(uuid("06"), r2.snapshot().orElseThrow().leaderUuid());
    }

    @Test
    void lastMemberLeaveDisbandsAndClearsInvites() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        assertEquals(PartyActionStatus.OK, e.invite(LEADER, M2, 10L).status());
        PartyActionResult r = e.leave(LEADER);
        assertEquals(PartyActionStatus.OK, r.status());
        assertTrue(r.snapshot().isEmpty());
        assertTrue(e.findPartyById(PARTY_ID).isEmpty());
        assertEquals(0, e.invitesFor(M2, 11L).size());
        assertEquals(PartyActionStatus.NOT_IN_PARTY, e.leave(LEADER).status());
        // Freed leader may create a new party.
        assertEquals(PartyActionStatus.OK, e.createParty(uuid("dd"), LEADER, "Leader", 20L).status());
    }

    @Test
    void nonLeaderLeaveKeepsLeadership() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        join(e, LEADER, M2, "M2", 10L);
        PartyActionResult r = e.leave(M2);
        assertEquals(LEADER, r.snapshot().orElseThrow().leaderUuid());
        assertEquals(1, r.snapshot().orElseThrow().members().size());
    }

    @Test
    void kickRulesIncludingOfflineMember() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        join(e, LEADER, M2, "M2", 10L);
        join(e, LEADER, M3, "M3", 20L);
        assertEquals(PartyActionStatus.NOT_LEADER, e.kick(M2, M3).status());
        assertEquals(PartyActionStatus.INVALID_ARGUMENT, e.kick(LEADER, LEADER).status());
        assertEquals(PartyActionStatus.TARGET_NOT_MEMBER, e.kick(LEADER, OUTSIDER).status());
        assertEquals(PartyActionStatus.NOT_IN_PARTY, e.kick(OUTSIDER, M2).status());

        assertTrue(e.setOnline(M3, false));
        var snap = e.findPartyByMember(LEADER).orElseThrow();
        assertEquals(3, snap.members().size());
        assertFalse(snap.members().stream().filter(m -> m.playerUuid().equals(M3)).findFirst()
                .orElseThrow().online());
        assertEquals(PartyActionStatus.OK, e.kick(LEADER, M3).status());
        assertTrue(e.findPartyByMember(M3).isEmpty());
        assertFalse(e.setOnline(M3, true));
    }

    @Test
    void transferAndDisbandRules() {
        PartyRulesEngine e = engineWith(LEADER, 0L);
        join(e, LEADER, M2, "M2", 10L);
        assertEquals(PartyActionStatus.NOT_LEADER, e.transferLeader(M2, LEADER).status());
        assertEquals(PartyActionStatus.TARGET_NOT_MEMBER, e.transferLeader(LEADER, OUTSIDER).status());
        assertEquals(PartyActionStatus.INVALID_ARGUMENT, e.transferLeader(LEADER, LEADER).status());
        assertEquals(LEADER, e.findPartyByMember(M2).orElseThrow().leaderUuid());
        assertEquals(PartyActionStatus.OK, e.transferLeader(LEADER, M2).status());
        assertEquals(PartyActionStatus.NOT_LEADER, e.disband(LEADER).status());
        assertEquals(PartyActionStatus.NOT_LEADER, e.invite(LEADER, M3, 30L).status());
        assertEquals(PartyActionStatus.OK, e.disband(M2).status());
        assertTrue(e.findPartyByMember(LEADER).isEmpty());
        assertTrue(e.findPartyByMember(M2).isEmpty());
        assertEquals(0, e.invitesFor(M3, 31L).size());
    }

    @Test
    void listenerNotifiedAndPurgeInvites() {
        PartyRulesEngine e = new PartyRulesEngine();
        List<UUID> changedParties = new ArrayList<>();
        List<Set<UUID>> affected = new ArrayList<>();
        e.addListener((partyId, players) -> {
            changedParties.add(partyId);
            affected.add(players);
        });
        e.createParty(PARTY_ID, LEADER, "Leader", 0L);
        assertEquals(1, changedParties.size());
        e.invite(LEADER, M2, 1_000L);
        assertEquals(0, e.purgeExpiredInvites(60_999L));
        assertEquals(1, e.purgeExpiredInvites(61_000L));
        assertEquals(0, e.invitesFor(M2, 61_000L).size());
    }

    @Test
    void duplicatePartyIdIsInvalidArgument() {
        // P1-8 regression: duplicate partyId reports INVALID_ARGUMENT, not PARTY_NOT_FOUND.
        PartyRulesEngine e = engineWith(LEADER, 0L);
        assertEquals(PartyActionStatus.INVALID_ARGUMENT,
                e.createParty(PARTY_ID, uuid("71"), "Other", 1L).status());
    }

    @Test
    void notificationsCoverBeforeAndAfterMembers() {
        // P1-8 regression: accept/leave/kick/transfer notify the union of members
        // before and after the mutation (including new leader and all survivors).
        PartyRulesEngine e = new PartyRulesEngine();
        List<Set<UUID>> notifications = new ArrayList<>();
        e.addListener((partyId, players) -> notifications.add(Set.copyOf(players)));
        e.createParty(PARTY_ID, LEADER, "Leader", 0L);
        notifications.clear();

        join(e, LEADER, M2, "M2", 10L);
        assertEquals(Set.of(LEADER, M2), notifications.get(notifications.size() - 1),
                "acceptInvite notifies union including pre-existing members");

        join(e, LEADER, M3, "M3", 20L);
        notifications.clear();
        e.transferLeader(LEADER, M2);
        assertEquals(Set.of(LEADER, M2, M3), notifications.get(0),
                "transferLeader notifies every member");

        notifications.clear();
        e.kick(M2, M3);
        assertEquals(Set.of(LEADER, M2, M3), notifications.get(0),
                "kick notifies union including the kicked player");

        notifications.clear();
        e.leave(LEADER);
        assertEquals(Set.of(LEADER, M2), notifications.get(0),
                "leave notifies union including the leaver and survivors");

        // Leader leave with delegation: successor was already a member, still in union.
        PartyRulesEngine e2 = new PartyRulesEngine();
        List<Set<UUID>> n2 = new ArrayList<>();
        e2.addListener((pid, players) -> n2.add(Set.copyOf(players)));
        e2.createParty(PARTY_ID, LEADER, "Leader", 0L);
        join(e2, LEADER, M2, "M2", 10L);
        join(e2, LEADER, M3, "M3", 20L);
        n2.clear();
        PartyActionResult r = e2.leave(LEADER);
        assertEquals(M2, r.snapshot().orElseThrow().leaderUuid());
        assertEquals(Set.of(LEADER, M2, M3), n2.get(0),
                "leader-leave delegation notifies leaver, new leader and survivors");
    }

    @Test
    void restorePartyPreservesMembersAndDelegatesToOriginallyOldestOnLeaderLeave() {
        // B-242b U-P0-11: persisted state after a leader transfer (leader joined later
        // than the oldest member, who is offline) must survive a restart verbatim.
        UUID oldest = uuid("02");
        UUID middle = uuid("04");
        UUID transferredLeader = uuid("03");
        PartySnapshot persisted = new PartySnapshot(PARTY_ID, transferredLeader, List.of(
                new PartyMember(transferredLeader, "NewLeader", 500L, true),
                new PartyMember(middle, "Middle", 300L, true),
                new PartyMember(oldest, "Oldest", 100L, false)), 50L);

        PartyRulesEngine e = new PartyRulesEngine();
        List<UUID> notifications = new ArrayList<>();
        e.addListener((partyId, players) -> notifications.add(partyId));
        PartySnapshot restored = e.restoreParty(persisted);
        assertEquals(PARTY_ID, restored.partyId());
        assertEquals(transferredLeader, restored.leaderUuid());
        assertEquals(50L, restored.createdAtMs());
        assertEquals(3, restored.members().size());
        // Snapshots sort by joinedAtMs; persisted fields must be untouched.
        assertEquals(oldest, restored.members().get(0).playerUuid());
        assertEquals(100L, restored.members().get(0).joinedAtMs());
        assertEquals("Oldest", restored.members().get(0).lastKnownName());
        assertFalse(restored.members().get(0).online(), "offline=false persisted flag is preserved");
        assertEquals(transferredLeader, restored.members().get(2).playerUuid());
        assertEquals(500L, restored.members().get(2).joinedAtMs());
        assertTrue(notifications.isEmpty(), "startup restore must not notify listeners");
        assertTrue(e.areInSameParty(oldest, transferredLeader));

        // Leader leaves: delegation goes to the originally oldest member, not the
        // member who merely happens to be first / merely second-oldest.
        PartyActionResult r = e.leave(transferredLeader);
        assertEquals(PartyActionStatus.OK, r.status());
        PartySnapshot after = r.snapshot().orElseThrow();
        assertEquals(oldest, after.leaderUuid());
        assertEquals(2, after.members().size());
        assertFalse(after.members().stream().filter(m -> m.playerUuid().equals(oldest)).findFirst()
                .orElseThrow().online(), "offline flag still preserved after delegation");
        assertEquals(100L, after.members().stream().filter(m -> m.playerUuid().equals(oldest)).findFirst()
                .orElseThrow().joinedAtMs());
    }

    @Test
    void restorePartyRejectsInvalidSnapshots() {
        PartyRulesEngine e = new PartyRulesEngine();
        assertThrows(NullPointerException.class, () -> e.restoreParty(null));
        assertThrows(IllegalArgumentException.class,
                () -> e.restoreParty(new PartySnapshot(PARTY_ID, LEADER, List.of(), 0L)));
        // Leader not among members.
        assertThrows(IllegalArgumentException.class, () -> e.restoreParty(new PartySnapshot(PARTY_ID, LEADER,
                List.of(new PartyMember(M2, "M2", 0L, true)), 0L)));
        // Duplicate member UUID inside the snapshot.
        assertThrows(IllegalArgumentException.class, () -> e.restoreParty(new PartySnapshot(PARTY_ID, LEADER,
                List.of(new PartyMember(LEADER, "Leader", 0L, true),
                        new PartyMember(LEADER, "LeaderAgain", 1L, true)), 0L)));
        // Over the 8-member cap (leader present, all distinct).
        List<PartyMember> nine = new ArrayList<>();
        nine.add(new PartyMember(LEADER, "Leader", 0L, true));
        for (int i = 0; i < 8; i++) {
            nine.add(new PartyMember(uuid(String.format("%02d", 20 + i)), "M" + i, i + 1L, true));
        }
        assertThrows(IllegalArgumentException.class,
                () -> e.restoreParty(new PartySnapshot(PARTY_ID, LEADER, nine, 0L)));
        assertTrue(e.findPartyById(PARTY_ID).isEmpty(), "rejected restores register nothing");

        // Existing partyId and existing member affiliation are both rejected.
        PartySnapshot valid = new PartySnapshot(PARTY_ID, LEADER,
                List.of(new PartyMember(LEADER, "Leader", 0L, true),
                        new PartyMember(M2, "M2", 1L, false)), 0L);
        e.restoreParty(valid);
        assertThrows(IllegalArgumentException.class, () -> e.restoreParty(valid));
        PartySnapshot overlappingMember = new PartySnapshot(uuid("ab"), M2,
                List.of(new PartyMember(M2, "M2", 1L, true)), 0L);
        assertThrows(IllegalArgumentException.class, () -> e.restoreParty(overlappingMember));
        assertTrue(e.findPartyById(uuid("ab")).isEmpty());
    }

    @Test
    void constants() {
        assertEquals(8, PartyRulesEngine.MAX_PARTY_SIZE);
        assertEquals(60_000L, PartyRulesEngine.INVITE_TTL_MS);
    }
}
