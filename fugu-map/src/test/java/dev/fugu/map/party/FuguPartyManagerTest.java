package dev.fugu.map.party;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.db.MapDatabase;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FuguPartyManagerTest {
    private static final long T0 = 1_700_000_100_000L;

    @TempDir
    Path tempDir;

    private Path dbPath() {
        return tempDir.resolve("map.db");
    }

    private static UUID joinViaInvite(
            FuguPartyManager manager, UUID leader, UUID member, String name, long nowMs) {
        var invited = manager.invite(leader, member, nowMs);
        assertEquals(PartyService.PartyActionStatus.OK, invited.status(), invited.message());
        var accepted = manager.acceptInvite(member, name, Optional.of(leader), nowMs);
        assertEquals(PartyService.PartyActionStatus.OK, accepted.status(), accepted.message());
        return accepted.snapshot().orElseThrow().partyId();
    }

    @Test
    void createInviteAcceptAndRestoreAfterRestart() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            var created = manager.createParty(leader, "Leader");
            assertEquals(PartyService.PartyActionStatus.OK, created.status());
            UUID partyId = created.snapshot().orElseThrow().partyId();

            // Join strictly after the party creation time (which the manager stamps with
            // the wall clock): member snapshots are ordered by joinedAtMs ascending.
            joinViaInvite(manager, leader, member, "Member", System.currentTimeMillis() + 1_000L);
            assertTrue(manager.areInSameParty(leader, member));
            assertEquals(Set.of(leader, member), manager.memberUuidsOf(leader));

            FuguPartyManager restored = new FuguPartyManager(db);
            var snapshot = restored.findPartyByMember(member).orElseThrow();
            assertEquals(partyId, snapshot.partyId());
            assertEquals(leader, snapshot.leaderUuid());
            assertEquals(2, snapshot.members().size());
            assertEquals("Leader", snapshot.members().get(0).lastKnownName());
            assertEquals("Member", snapshot.members().get(1).lastKnownName());
        }
    }

    @Test
    void acceptInvitePreservesExistingProfileColumns() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    member, "OldName", "member-discord", "https://example/skin.png", "slim", 1L));
            db.flush();

            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, member, "NewName", T0);
            db.flush();

            var profile = db.findPlayerProfile(member).orElseThrow();
            assertEquals("NewName", profile.mcName());
            assertEquals("member-discord", profile.discordName(),
                    "acceptInvite must not clobber existing profile columns");
            assertEquals("https://example/skin.png", profile.skinUrl());
            assertEquals("slim", profile.skinModel());
        }
    }

    @Test
    void leaderLeaveDelegatesToOldestMemberAndPersists() {
        UUID leader = UUID.randomUUID();
        UUID oldest = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, oldest, "Oldest", T0);
            joinViaInvite(manager, leader, newest, "Newest", T0 + 1_000L);

            var left = manager.leave(leader);
            assertEquals(PartyService.PartyActionStatus.OK, left.status());
            assertEquals(oldest, left.snapshot().orElseThrow().leaderUuid());

            FuguPartyManager restored = new FuguPartyManager(db);
            assertEquals(oldest, restored.findPartyByMember(newest).orElseThrow().leaderUuid());
            assertTrue(restored.findPartyByMember(leader).isEmpty());
        }
    }

    @Test
    void kickWorksForOfflineMemberByUuid() {
        UUID leader = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, offline, "OfflineMember", T0);
            manager.setOnline(offline, false);

            var kicked = manager.kick(leader, offline);
            assertEquals(PartyService.PartyActionStatus.OK, kicked.status(), kicked.message());
            assertEquals(Set.of(leader), manager.memberUuidsOf(leader));

            FuguPartyManager restored = new FuguPartyManager(db);
            assertEquals(Set.of(leader), restored.memberUuidsOf(leader));
        }
    }

    @Test
    void nonLeaderCannotKickInviteOrDisband() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, member, "Member", T0);

            assertEquals(PartyService.PartyActionStatus.NOT_LEADER,
                    manager.kick(member, leader).status());
            assertEquals(PartyService.PartyActionStatus.NOT_LEADER,
                    manager.invite(member, outsider, T0).status());
            assertEquals(PartyService.PartyActionStatus.NOT_LEADER,
                    manager.disband(member).status());
            assertEquals(PartyService.PartyActionStatus.NOT_LEADER,
                    manager.transferLeader(member, leader).status());
        }
    }

    @Test
    void transferLeaderPersistsAcrossRestart() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, member, "Member", T0);

            var transferred = manager.transferLeader(leader, member);
            assertEquals(PartyService.PartyActionStatus.OK, transferred.status());
            assertEquals(member, transferred.snapshot().orElseThrow().leaderUuid());

            FuguPartyManager restored = new FuguPartyManager(db);
            assertEquals(member, restored.findPartyByMember(leader).orElseThrow().leaderUuid());
        }
    }

    @Test
    void disbandRemovesPartyFromDatabase() {
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            var created = manager.createParty(leader, "Leader");
            UUID partyId = created.snapshot().orElseThrow().partyId();
            assertEquals(1, manager.allParties().size());

            var disbanded = manager.disband(leader);
            assertEquals(PartyService.PartyActionStatus.OK, disbanded.status());
            assertTrue(manager.allParties().isEmpty());
            assertTrue(db.loadAllParties().isEmpty());

            FuguPartyManager restored = new FuguPartyManager(db);
            assertTrue(restored.findPartyById(partyId).isEmpty());
            assertFalse(restored.areInSameParty(leader, leader));
        }
    }

    @Test
    void partyIsFullAtEightMembers() {
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            for (int i = 0; i < 7; i++) {
                joinViaInvite(manager, leader, UUID.randomUUID(), "M" + i, T0 + i);
            }
            assertEquals(8, manager.memberUuidsOf(leader).size());
            var ninth = manager.invite(leader, UUID.randomUUID(), T0 + 100L);
            assertEquals(PartyService.PartyActionStatus.PARTY_FULL, ninth.status());
        }
    }

    @Test
    void alreadyInPartyCannotCreateOrJoinAnother() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID otherLeader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, member, "Member", T0);
            assertEquals(PartyService.PartyActionStatus.ALREADY_IN_PARTY,
                    manager.createParty(member, "Member").status());

            manager.createParty(otherLeader, "OtherLeader");
            var invitedAgain = manager.invite(otherLeader, member, T0);
            assertEquals(PartyService.PartyActionStatus.TARGET_ALREADY_IN_PARTY, invitedAgain.status());
        }
    }

    @Test
    void listenersReceiveMembershipChanges() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            var events = new java.util.concurrent.CopyOnWriteArrayList<UUID>();
            PartyService.PartyChangeListener listener = (partyId, affected) -> events.add(partyId);
            manager.addListener(listener);
            manager.createParty(leader, "Leader");
            joinViaInvite(manager, leader, member, "Member", T0);
            assertFalse(events.isEmpty());

            int eventCountAfterJoin = events.size();
            manager.removeListener(listener);
            var extra = UUID.randomUUID();
            joinViaInvite(manager, leader, extra, "Extra", T0 + 1_000L);
            assertEquals(eventCountAfterJoin, events.size(),
                    "removed listener must receive no further notifications");
            assertEquals(Set.of(leader, member, extra), manager.memberUuidsOf(leader));
        }
    }

    @Test
    void transferRestartLeaderLeaveDelegatesToOriginalOldestAndRestoredOffline() {
        UUID leader = UUID.randomUUID();
        UUID oldest = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            long t1 = System.currentTimeMillis() + 1_000L;
            joinViaInvite(manager, leader, oldest, "Oldest", t1);
            joinViaInvite(manager, leader, newest, "Newest", t1 + 1_000L);
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    manager.transferLeader(leader, newest).status());

            // Restart: restoreParty must keep original joinedAtMs order and offline state.
            FuguPartyManager restored = new FuguPartyManager(db);
            var restoredSnapshot = restored.findPartyByMember(oldest).orElseThrow();
            assertEquals(newest, restoredSnapshot.leaderUuid());
            var coreSnapshot = restored.rulesEngine().findPartyByMember(oldest).orElseThrow();
            assertTrue(coreSnapshot.members().stream().allMatch(m -> !m.online()),
                    "restored members must start offline");

            // The transferred leader leaves: delegation goes to the founding member
            // (leader joined at party creation, before oldest at t1).
            var left = restored.leave(newest);
            assertEquals(PartyService.PartyActionStatus.OK, left.status());
            assertEquals(leader, left.snapshot().orElseThrow().leaderUuid());

            // Second stage: the founder leaves too, so delegation moves on to the
            // next-oldest remaining member (oldest, joined at t1).
            var leftAgain = restored.leave(leader);
            assertEquals(PartyService.PartyActionStatus.OK, leftAgain.status());
            assertEquals(oldest, leftAgain.snapshot().orElseThrow().leaderUuid());
        }
    }

    @Test
    void expiredInviteCannotBeAccepted() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            assertEquals(PartyService.PartyActionStatus.OK, manager.invite(leader, member, T0).status());
            var late = manager.acceptInvite(member, "Member", Optional.empty(), T0 + 61_000L);
            assertEquals(PartyService.PartyActionStatus.INVITE_EXPIRED, late.status());
        }
    }
}
