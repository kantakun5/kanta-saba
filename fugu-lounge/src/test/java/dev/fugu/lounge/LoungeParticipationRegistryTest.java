package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.Reservation;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoungeParticipationRegistryTest {

    @Test
    void singleReservationAcrossAllGameKinds() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        var first = registry.tryReserve(player, GameKind.BILLIARDS, "tbl-1", null, State.LOBBY_SEATED, 1000L);
        assertTrue(first.isPresent());
        for (GameKind kind : GameKind.values()) {
            assertTrue(registry.tryReserve(player, kind, "other", UUID.randomUUID(), State.ACTIVE_MATCH, 2000L)
                    .isEmpty(), "second reservation must be refused for " + kind);
        }
        assertTrue(registry.tryReserve(other, GameKind.DARTS, "tbl-2", null, State.LOBBY_SEATED, 2000L).isPresent());
        assertEquals(2, registry.reservationCount());
    }

    @Test
    void settlementPendingBlocksOtherTablesAndCannotTransitionBack() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();
        Reservation reservation = registry.tryReserve(
                player, GameKind.CHINCHIRO, "tbl-1", matchId, State.LOBBY_SEATED, 1000L).orElseThrow();

        assertTrue(registry.markLockingHold(player, 1100L));
        assertTrue(registry.markActiveMatch(player, matchId, 1200L));
        assertTrue(registry.markSettlementPending(player, 1300L));
        assertTrue(registry.isSettlementPending(player));
        assertFalse(registry.transition(player, State.ACTIVE_MATCH, 1400L));
        assertFalse(registry.markActiveMatch(player, UUID.randomUUID(), 1400L));
        assertTrue(registry.tryReserve(player, GameKind.LIFE_GAME, "tbl-9", null, State.LOBBY_SEATED, 1400L).isEmpty());

        assertTrue(registry.release(player, reservation.generation()));
        assertFalse(registry.isParticipating(player));
        var next = registry.tryReserve(player, GameKind.LIFE_GAME, "tbl-9", null, State.LOBBY_SEATED, 1500L);
        assertTrue(next.isPresent());
        assertEquals(reservation.generation() + 1, next.orElseThrow().generation());
    }

    @Test
    void staleGenerationReleaseCannotKillNewerReservation() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        Reservation first = registry.tryReserve(player, GameKind.CARDS, "tbl-1", null, State.LOBBY_SEATED, 1000L)
                .orElseThrow();
        assertTrue(registry.release(player, first.generation()));
        Reservation second = registry.tryReserve(player, GameKind.POKER, "tbl-2", null, State.LOBBY_SEATED, 2000L)
                .orElseThrow();
        assertFalse(registry.release(player, first.generation()));
        assertTrue(registry.isParticipating(player));
        assertEquals(second.generation(), registry.reservationOf(player).orElseThrow().generation());
        assertTrue(registry.release(player, second.generation()));
    }

    @Test
    void screenCloseEndsOnlyItsUiGenerationNeverTheReservation() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();
        registry.tryReserve(player, GameKind.ROULETTE, "tbl-1", matchId, State.ACTIVE_MATCH, 1000L);

        var screen1 = registry.subscribeUi(player, GameKind.ROULETTE, "tbl-1");
        assertTrue(registry.hasUiSubscription(player));
        assertTrue(registry.closeUi(player, screen1.generation()));
        assertFalse(registry.hasUiSubscription(player));
        assertTrue(registry.isParticipating(player));
        assertEquals(State.ACTIVE_MATCH, registry.reservationOf(player).orElseThrow().state());

        var screen2 = registry.subscribeUi(player, GameKind.ROULETTE, "tbl-1");
        assertFalse(registry.closeUi(player, screen1.generation()));
        assertTrue(registry.isUiSubscribed(player, screen2.generation()));
        assertTrue(registry.isParticipating(player));

        assertTrue(registry.closeUi(player, screen2.generation()));
        assertTrue(registry.isParticipating(player));
    }

    @Test
    void spectatorsAreSeparateFromParticipation() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID watcher = UUID.randomUUID();
        UUID player = UUID.randomUUID();

        registry.addSpectator(watcher, "tbl-1");
        assertTrue(registry.isSpectating(watcher, "tbl-1"));
        assertEquals(java.util.Set.of(watcher), registry.spectatorsOf("tbl-1"));
        // Spectating does not consume the single reservation slot.
        assertTrue(registry.tryReserve(watcher, GameKind.DARTS, "tbl-2", null, State.LOBBY_SEATED, 1000L).isPresent());

        registry.tryReserve(player, GameKind.BLACKJACK, "tbl-1", null, State.LOBBY_SEATED, 1000L);
        registry.removeSpectator(watcher, "tbl-1");
        assertFalse(registry.isSpectating(watcher, "tbl-1"));
        assertTrue(registry.isParticipating(player));
    }

    @Test
    void reconnectGracePreservesMatchAndGeneration() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();
        Reservation reservation = registry.tryReserve(
                player, GameKind.COINTOSS, "tbl-1", matchId, State.ACTIVE_MATCH, 1000L).orElseThrow();

        assertTrue(registry.markReconnectGrace(player, 2000L));
        Reservation grace = registry.reservationOf(player).orElseThrow();
        assertEquals(State.RECONNECT_GRACE, grace.state());
        assertEquals(matchId, grace.matchId());
        assertEquals(reservation.generation(), grace.generation());

        assertTrue(registry.markActiveMatch(player, matchId, 3000L));
        assertEquals(State.ACTIVE_MATCH, registry.reservationOf(player).orElseThrow().state());
        assertEquals(java.util.Set.of(player), registry.participantsOfMatch(matchId));
    }

    @Test
    void clearPlayerRemovesReservationUiAndSpectator() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        registry.tryReserve(player, GameKind.BILLIARDS, "tbl-1", null, State.LOBBY_SEATED, 1000L);
        registry.subscribeUi(player, GameKind.BILLIARDS, "tbl-1");
        registry.addSpectator(player, "tbl-1");

        registry.clearPlayer(player);
        assertFalse(registry.isParticipating(player));
        assertFalse(registry.hasUiSubscription(player));
        assertFalse(registry.isSpectating(player, "tbl-1"));
        assertEquals(0, registry.reservationCount());
    }

    @Test
    void handlePlayerQuitPreservesActiveAndSettlementReservations() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID lobbyPlayer = UUID.randomUUID();
        UUID activePlayer = UUID.randomUUID();
        UUID settlingPlayer = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();

        registry.tryReserve(lobbyPlayer, GameKind.BILLIARDS, "t1", null, State.LOBBY_SEATED, 1000L);
        registry.tryReserve(activePlayer, GameKind.DARTS, "t2", matchId, State.ACTIVE_MATCH, 1000L);
        registry.tryReserve(settlingPlayer, GameKind.CHINCHIRO, "t3", matchId, State.SETTLEMENT_PENDING, 1000L);
        registry.subscribeUi(activePlayer, GameKind.DARTS, "t2");
        registry.addSpectator(activePlayer, "t2");

        registry.handlePlayerQuit(lobbyPlayer);
        assertFalse(registry.isParticipating(lobbyPlayer));

        registry.handlePlayerQuit(activePlayer);
        assertTrue(registry.isParticipating(activePlayer));
        assertEquals(State.ACTIVE_MATCH, registry.reservationOf(activePlayer).orElseThrow().state());
        assertFalse(registry.hasUiSubscription(activePlayer));
        assertFalse(registry.isSpectating(activePlayer, "t2"));

        registry.handlePlayerQuit(settlingPlayer);
        assertTrue(registry.isParticipating(settlingPlayer));
        assertTrue(registry.isSettlementPending(settlingPlayer));

        // clearPlayer follows the same safe contract; only the forced variant removes active rows.
        registry.clearPlayer(settlingPlayer);
        assertTrue(registry.isParticipating(settlingPlayer));
        registry.forceClearPlayerForTest(settlingPlayer);
        assertFalse(registry.isParticipating(settlingPlayer));
    }
}
