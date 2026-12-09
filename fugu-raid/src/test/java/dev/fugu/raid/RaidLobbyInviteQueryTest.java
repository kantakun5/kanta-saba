package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidLobbyService.ActionOutcome;
import dev.fugu.raid.RaidLobbyService.PendingInvite;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class RaidLobbyInviteQueryTest {
    @Test
    void incomingInvitesQueryReflectsValidInvitesAndExpiresAtTtl() {
        AtomicLong nowNanos = new AtomicLong(1_000_000_000L);
        RaidLobbyService lobby = new RaidLobbyService(nowNanos::get);
        UUID leader = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
        UUID target = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");

        assertEquals(ActionOutcome.SUCCESS, lobby.createParty(leader));
        assertEquals(ActionOutcome.SUCCESS, lobby.selectTier(leader, RaidTier.TIER_3));
        assertEquals(ActionOutcome.SUCCESS, lobby.invitePlayer(leader, target));
        assertTrue(lobby.isInvited(leader, target));

        List<PendingInvite> invites = lobby.incomingInvitesFor(target);
        assertEquals(1, invites.size());
        PendingInvite inv = invites.get(0);
        assertEquals(leader, inv.leaderId());
        assertEquals(RaidTier.TIER_3, inv.tier());
        assertEquals(1, inv.memberCount());
        assertEquals(RaidParty.MAX_MEMBERS, inv.maxMembers());
        assertEquals(60L, inv.expiresInSeconds());

        nowNanos.addAndGet(25_000_000_000L);
        List<PendingInvite> mid = lobby.incomingInvitesFor(target);
        assertEquals(1, mid.size());
        assertEquals(35L, mid.get(0).expiresInSeconds());
        assertTrue(lobby.isInvited(leader, target));

        nowNanos.addAndGet(36_000_000_000L); // past 60s TTL
        assertFalse(lobby.isInvited(leader, target));
        assertTrue(lobby.incomingInvitesFor(target).isEmpty());
    }

    @Test
    void inviteNotifiesBothLeaderAndTargetAcrossMultipleHooks() {
        AtomicLong nowNanos = new AtomicLong(5_000_000_000L);
        RaidLobbyService lobby = new RaidLobbyService(nowNanos::get);
        List<UUID> primaryRefreshed = new ArrayList<>();
        List<UUID> secondaryRefreshed = new ArrayList<>();
        lobby.bindGuiRefreshHook(primaryRefreshed::add);
        lobby.addGuiRefreshHook(secondaryRefreshed::add);

        UUID leader = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000010");
        UUID target = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000020");
        assertEquals(ActionOutcome.SUCCESS, lobby.createParty(leader));
        primaryRefreshed.clear();
        secondaryRefreshed.clear();

        assertEquals(ActionOutcome.SUCCESS, lobby.invitePlayer(leader, target));
        assertEquals(List.of(leader, target), primaryRefreshed);
        assertEquals(List.of(leader, target), secondaryRefreshed);

        assertEquals(ActionOutcome.SUCCESS, lobby.joinParty(target, leader));
        assertFalse(lobby.isInvited(leader, target));
        assertTrue(lobby.incomingInvitesFor(target).isEmpty());
    }
}
