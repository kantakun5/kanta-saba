package dev.fugu.lounge;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single participation reservation across all lounge games (B-228a §1.5).
 *
 * <p>Each player holds at most one reservation (lobby seat through settlement). Spectators and
 * UI subscribers are tracked separately and never create, block, or release a reservation —
 * closing a screen ({@code removed()} / {@code onClose()}) only ends that screen generation's
 * subscription. Reservation generations are monotonic per player so a stale UI token from a
 * previous session can never release a newer reservation.
 */
public final class LoungeParticipationRegistry {
    public enum GameKind {
        BILLIARDS,
        DARTS,
        CARDS,
        POKER,
        ROULETTE,
        BLACKJACK,
        COINTOSS,
        CHINCHIRO,
        LIFE_GAME
    }

    public enum State {
        LOBBY_SEATED,
        LOCKING_HOLD,
        ACTIVE_MATCH,
        RECONNECT_GRACE,
        SETTLEMENT_PENDING
    }

    public record Reservation(
            UUID playerUuid,
            GameKind gameKind,
            String installId,
            UUID matchId,
            long generation,
            State state,
            long updatedAtMs) {
        public Reservation {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(gameKind, "gameKind");
            Objects.requireNonNull(state, "state");
            installId = installId == null ? "" : installId;
        }

        public Reservation withState(State newState, long nowMs) {
            return new Reservation(playerUuid, gameKind, installId, matchId, generation, newState, nowMs);
        }

        public Reservation withMatch(UUID newMatchId, State newState, long nowMs) {
            return new Reservation(playerUuid, gameKind, installId, newMatchId, generation, newState, nowMs);
        }
    }

    public record UiSubscription(UUID playerUuid, GameKind gameKind, String installId, long generation) {
        public UiSubscription {
            Objects.requireNonNull(playerUuid, "playerUuid");
            installId = installId == null ? "" : installId;
        }
    }

    private final Map<UUID, Reservation> reservations = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> reservationGenerations = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> uiGenerations = new ConcurrentHashMap<>();
    private final Map<UUID, UiSubscription> uiSubscriptions = new ConcurrentHashMap<>();
    private final Map<String, Set<UUID>> spectatorsByInstall = new ConcurrentHashMap<>();

    /** Reserves the player's single participation slot; empty when any reservation already exists. */
    public synchronized Optional<Reservation> tryReserve(
            UUID playerUuid, GameKind gameKind, String installId, UUID matchId, State state, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(gameKind, "gameKind");
        Objects.requireNonNull(state, "state");
        if (reservations.containsKey(playerUuid)) {
            return Optional.empty();
        }
        long generation = reservationGenerations
                .computeIfAbsent(playerUuid, ignored -> new AtomicLong(0L))
                .incrementAndGet();
        Reservation reservation = new Reservation(
                playerUuid, gameKind, installId == null ? "" : installId, matchId, generation, state, nowMs);
        reservations.put(playerUuid, reservation);
        return Optional.of(reservation);
    }

    public Optional<Reservation> tryReserveLobbySeat(
            UUID playerUuid, GameKind gameKind, String installId, long nowMs) {
        return tryReserve(playerUuid, gameKind, installId, null, State.LOBBY_SEATED, nowMs);
    }

    public Optional<Reservation> reservationOf(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(reservations.get(playerUuid));
    }

    public boolean isParticipating(UUID playerUuid) {
        return playerUuid != null && reservations.containsKey(playerUuid);
    }

    public boolean isSettlementPending(UUID playerUuid) {
        return reservationOf(playerUuid)
                .map(reservation -> reservation.state() == State.SETTLEMENT_PENDING)
                .orElse(false);
    }

    public Optional<Reservation> reservationForMatch(UUID matchId) {
        if (matchId == null) {
            return Optional.empty();
        }
        return reservations.values().stream()
                .filter(reservation -> matchId.equals(reservation.matchId()))
                .findFirst();
    }

    public Set<UUID> participantsOfMatch(UUID matchId) {
        if (matchId == null) {
            return Set.of();
        }
        Set<UUID> out = new HashSet<>();
        for (Reservation reservation : reservations.values()) {
            if (matchId.equals(reservation.matchId())) {
                out.add(reservation.playerUuid());
            }
        }
        return Set.copyOf(out);
    }

    public Set<UUID> participantsOfInstall(String installId) {
        if (installId == null) {
            return Set.of();
        }
        Set<UUID> out = new HashSet<>();
        for (Reservation reservation : reservations.values()) {
            if (installId.equals(reservation.installId())) {
                out.add(reservation.playerUuid());
            }
        }
        return Set.copyOf(out);
    }

    /** The player's latest reservation generation (0 when never reserved); survives release. */
    public long currentGeneration(UUID playerUuid) {
        if (playerUuid == null) {
            return 0L;
        }
        Reservation current = reservations.get(playerUuid);
        if (current != null) {
            return current.generation();
        }
        AtomicLong counter = reservationGenerations.get(playerUuid);
        return counter == null ? 0L : counter.get();
    }

    /**
     * Applies a state transition. {@code SETTLEMENT_PENDING} is terminal for transitions: it can
     * only be released, never moved back to play or sideways into another table.
     */
    public synchronized boolean transition(UUID playerUuid, long generation, State newState, long nowMs) {
        Objects.requireNonNull(newState, "newState");
        Reservation current = reservations.get(playerUuid);
        if (current == null || current.generation() != generation) {
            return false;
        }
        if (current.state() == State.SETTLEMENT_PENDING && newState != State.SETTLEMENT_PENDING) {
            return false;
        }
        reservations.put(playerUuid, current.withState(newState, nowMs));
        return true;
    }

    public boolean transition(UUID playerUuid, State newState, long nowMs) {
        Reservation current = reservations.get(playerUuid);
        if (current == null) {
            return false;
        }
        return transition(playerUuid, current.generation(), newState, nowMs);
    }

    public boolean markLockingHold(UUID playerUuid, long nowMs) {
        return transition(playerUuid, State.LOCKING_HOLD, nowMs);
    }

    public synchronized boolean markActiveMatch(UUID playerUuid, UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Reservation current = reservations.get(playerUuid);
        if (current == null || current.state() == State.SETTLEMENT_PENDING) {
            return false;
        }
        reservations.put(playerUuid, current.withMatch(matchId, State.ACTIVE_MATCH, nowMs));
        return true;
    }

    public boolean markReconnectGrace(UUID playerUuid, long nowMs) {
        return transition(playerUuid, State.RECONNECT_GRACE, nowMs);
    }

    public boolean markSettlementPending(UUID playerUuid, long nowMs) {
        return transition(playerUuid, State.SETTLEMENT_PENDING, nowMs);
    }

    /** Releases only when the caller's generation is still current; stale UI closes are no-ops. */
    public synchronized boolean release(UUID playerUuid, long generation) {
        Reservation current = reservations.get(playerUuid);
        if (current == null || current.generation() != generation) {
            return false;
        }
        reservations.remove(playerUuid);
        return true;
    }

    /** Releases a player's reservation after settlement/disconnect handling decided it is over. */
    public synchronized boolean release(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        return reservations.remove(playerUuid) != null;
    }

    /**
     * Disconnect handling: always drops UI subscription and spectator entries, and releases the
     * reservation only when the player is merely {@code LOBBY_SEATED}. {@code LOCKING_HOLD} /
     * {@code ACTIVE_MATCH} / {@code RECONNECT_GRACE} / {@code SETTLEMENT_PENDING} reservations are
     * preserved so a reconnecting player cannot abandon a match or duplicate participation.
     */
    public synchronized void handlePlayerQuit(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        uiSubscriptions.remove(playerUuid);
        for (Set<UUID> spectators : spectatorsByInstall.values()) {
            spectators.remove(playerUuid);
        }
        Reservation current = reservations.get(playerUuid);
        if (current != null && current.state() == State.LOBBY_SEATED) {
            reservations.remove(playerUuid);
        }
        // Generation counters intentionally survive: tokens must stay monotonic across quit/rejoin
        // so a stale screen token from a previous session can never match a newer reservation.
    }

    /** Safe quit cleanup (same contract as {@link #handlePlayerQuit}); never drops active reservations. */
    public synchronized void clearPlayer(UUID playerUuid) {
        handlePlayerQuit(playerUuid);
    }

    /** Admin/test-only unconditional cleanup, including active reservations. */
    public synchronized void forceClearPlayerForTest(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        reservations.remove(playerUuid);
        uiSubscriptions.remove(playerUuid);
        for (Set<UUID> spectators : spectatorsByInstall.values()) {
            spectators.remove(playerUuid);
        }
    }

    public int reservationCount() {
        return reservations.size();
    }

    // ---- UI subscriptions (screen generations; never participation) ----

    /** Opens a screen generation. Re-subscribing supersedes the previous token for this player screen. */
    public synchronized UiSubscription subscribeUi(UUID playerUuid, GameKind gameKind, String installId) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        long generation = uiGenerations
                .computeIfAbsent(playerUuid, ignored -> new AtomicLong(0L))
                .incrementAndGet();
        UiSubscription subscription = new UiSubscription(
                playerUuid, gameKind, installId == null ? "" : installId, generation);
        uiSubscriptions.put(playerUuid, subscription);
        return subscription;
    }

    public Optional<UiSubscription> uiSubscriptionOf(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(uiSubscriptions.get(playerUuid));
    }

    public boolean isUiSubscribed(UUID playerUuid, long generation) {
        return uiSubscriptionOf(playerUuid)
                .map(subscription -> subscription.generation() == generation)
                .orElse(false);
    }

    /**
     * Screen-close hook ({@code removed()} / {@code onClose()}): ends only the matching UI
     * generation. It never touches the participation reservation, seat, or settlement.
     */
    public synchronized boolean closeUi(UUID playerUuid, long generation) {
        UiSubscription current = uiSubscriptions.get(playerUuid);
        if (current == null || current.generation() != generation) {
            return false;
        }
        uiSubscriptions.remove(playerUuid);
        return true;
    }

    public boolean hasUiSubscription(UUID playerUuid) {
        return playerUuid != null && uiSubscriptions.containsKey(playerUuid);
    }

    // ---- Spectators (separate from participation) ----

    public void addSpectator(UUID playerUuid, String installId) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (installId == null) {
            return;
        }
        spectatorsByInstall
                .computeIfAbsent(installId, ignored -> ConcurrentHashMap.newKeySet())
                .add(playerUuid);
    }

    public void removeSpectator(UUID playerUuid, String installId) {
        if (playerUuid == null || installId == null) {
            return;
        }
        Set<UUID> spectators = spectatorsByInstall.get(installId);
        if (spectators != null) {
            spectators.remove(playerUuid);
        }
    }

    public boolean isSpectating(UUID playerUuid, String installId) {
        if (playerUuid == null || installId == null) {
            return false;
        }
        Set<UUID> spectators = spectatorsByInstall.get(installId);
        return spectators != null && spectators.contains(playerUuid);
    }

    public Set<UUID> spectatorsOf(String installId) {
        if (installId == null) {
            return Set.of();
        }
        Set<UUID> spectators = spectatorsByInstall.get(installId);
        return spectators == null ? Set.of() : Set.copyOf(spectators);
    }
}
