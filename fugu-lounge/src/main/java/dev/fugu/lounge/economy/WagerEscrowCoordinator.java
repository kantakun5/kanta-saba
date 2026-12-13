package dev.fugu.lounge.economy;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegState;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxState;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldInfo;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.LoungeEconomy.PayOutcome;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Wager escrow coordinator with a durable Write-Ahead state machine (B-228a §1.1–1.3).
 *
 * <p>Every hold intent and every settlement decision (with its legs) is committed to SQLite
 * ({@code synchronous=FULL}) <em>before</em> the matching financial API call. Group settlement
 * captures each loser's full hold into the escrow system account first and only then — after that
 * same capture is confirmed — issues the loser's surplus refund and winner slices from captured
 * funds ({@code paidOut <= capturedConfirmed} per match, never the account's total balance).
 * {@link #shutdown()} closes new acceptance and leaves recorded decisions for resumption instead
 * of blanket-refunding decided or partially distributed matches.
 */
public final class WagerEscrowCoordinator {
    public record EscrowSession(
            UUID matchId,
            UUID playerA,
            UUID playerB,
            long stakeMinor,
            String holdAOpId,
            String holdBOpId) {}

    public record GroupEscrowSession(
            UUID matchId,
            List<UUID> players,
            long stakeMinorPerPlayer,
            Map<UUID, String> holdIdsByPlayer) {}

    public record LockResult(
            boolean ok,
            UUID failedPlayer,
            boolean nsf,
            boolean rolledBackCleanly,
            FuguErrorCode errorCode) {
        public static LockResult success() {
            return new LockResult(true, null, false, true, FuguErrorCode.OK);
        }

        public static LockResult failure(UUID failedPlayer, Pay pay, boolean rolledBackCleanly) {
            return new LockResult(false, failedPlayer, pay.nsf(), rolledBackCleanly, pay.errorCode());
        }
    }

    public record SettleResult(boolean ok, boolean queuedRetry) {}

    /** Outcome of one player's open-hold recovery pass. */
    public record RecoveryReport(
            UUID playerUuid,
            boolean confirmed,
            int released,
            int quarantined,
            int settlementsResumed,
            int pending,
            List<UUID> resumedMatchIds,
            String reason) {
        public RecoveryReport {
            resumedMatchIds = resumedMatchIds == null ? List.of() : List.copyOf(resumedMatchIds);
            reason = reason == null ? "" : reason;
        }
    }

    /** Aggregate outcome of startup recorded-state recovery. */
    public record StartupRecoveryReport(
            int playersScanned,
            int released,
            int quarantined,
            int settlementsResumed,
            int pending,
            boolean financialGateOpened) {}

    public static final UUID DEFAULT_ESCROW_ACCOUNT =
            UUID.fromString("00000000-0000-0000-0000-000000000002");
    public static final UUID SYSTEM_ESCROW_ACCOUNT = DEFAULT_ESCROW_ACCOUNT;

    private final Ledger ledger;
    private final LoungeDatabase db;
    private final UUID escrowAccount;
    private final Map<UUID, EscrowSession> activeEscrows = new ConcurrentHashMap<>();
    private final Map<UUID, GroupEscrowSession> activeGroupEscrows = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Integer> settlingPlayers = new ConcurrentHashMap<>();
    private final Set<UUID> decidedMatches = ConcurrentHashMap.newKeySet();
    private final Set<UUID> executingSettlements = ConcurrentHashMap.newKeySet();
    private final Set<UUID> lockingMatches = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingRetryMatches = ConcurrentHashMap.newKeySet();
    private final Set<UUID> recoveringIntentMatches = ConcurrentHashMap.newKeySet();
    private final CopyOnWriteArrayList<Consumer<UUID>> matchResolvedListeners = new CopyOnWriteArrayList<>();
    private volatile boolean shutdown;

    public WagerEscrowCoordinator(Ledger ledger, LoungeDatabase db) {
        this(ledger, db, DEFAULT_ESCROW_ACCOUNT);
    }

    public WagerEscrowCoordinator(Ledger ledger, LoungeDatabase db, UUID escrowAccount) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.db = Objects.requireNonNull(db, "db");
        this.escrowAccount = escrowAccount == null ? DEFAULT_ESCROW_ACCOUNT : escrowAccount;
    }

    public WagerEscrowCoordinator(Ledger ledger, LoungeDatabase db, LoungeConfig config) {
        this(ledger, db, config == null ? DEFAULT_ESCROW_ACCOUNT : config.wagerEscrowUuid());
    }

    public UUID escrowAccountUuid() {
        return escrowAccount;
    }

    public UUID escrowAccount() {
        return escrowAccount;
    }

    public boolean isShutdown() {
        return shutdown;
    }

    /** New financial acceptance requires both this coordinator open and the DB gate open. */
    public boolean isAcceptingFinancialOps() {
        return acceptingNow();
    }

    private boolean acceptingNow() {
        return !shutdown && db.isAcceptingFinancialOps();
    }

    private static LockResult gateFailure(UUID player, boolean rolledBackCleanly) {
        return LockResult.failure(player, Pay.serviceUnavailable(), rolledBackCleanly);
    }

    /**
     * Closes new acceptance and the DB financial gate. Recorded decisions and in-flight
     * distributions keep their durable state for restart resumption; nothing is blanket-refunded.
     */
    public void shutdown() {
        shutdown = true;
        db.closeFinancialGate();
        activeEscrows.clear();
        activeGroupEscrows.clear();
    }

    public void shutdown(long nowMs) {
        shutdown();
    }

    public int activeCount() {
        return activeEscrows.size() + activeGroupEscrows.size();
    }

    public boolean hasActiveEscrow(UUID matchId) {
        return matchId != null && (activeEscrows.containsKey(matchId) || activeGroupEscrows.containsKey(matchId));
    }

    private boolean hasActiveEscrowForPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        for (EscrowSession session : activeEscrows.values()) {
            if (playerUuid.equals(session.playerA()) || playerUuid.equals(session.playerB())) {
                return true;
            }
        }
        for (GroupEscrowSession session : activeGroupEscrows.values()) {
            if (session.players() != null && session.players().contains(playerUuid)) {
                return true;
            }
        }
        return false;
    }

    public boolean isSettling(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        Integer count = settlingPlayers.get(playerUuid);
        return count != null && count > 0;
    }

    /** True while a lockBoth/lockGroup call for this match is still in flight. */
    public boolean isLocking(UUID matchId) {
        return matchId != null && lockingMatches.contains(matchId);
    }

    /** Registers a listener notified off-main-thread when a pending retry/rollback match fully resolves. */
    public void addMatchResolvedListener(Consumer<UUID> listener) {
        if (listener != null) {
            matchResolvedListeners.add(listener);
        }
    }

    /** Unregisters a previously registered match-resolved listener. */
    public void removeMatchResolvedListener(Consumer<UUID> listener) {
        if (listener != null) {
            matchResolvedListeners.remove(listener);
        }
    }

    /** True while this match has an unresolved retry or incomplete rollback tracked by this coordinator. */
    public boolean isMatchPendingRetry(UUID matchId) {
        return matchId != null && pendingRetryMatches.contains(matchId);
    }

    private String currency() {
        String currencyId = ledger.currencyId();
        return currencyId == null || currencyId.isBlank() ? "fugu_coin" : currencyId.trim();
    }

    /**
     * Synchronously increments the settling refcount for every distinct player, at a settlement
     * entry point. Paired exactly once with {@link #releaseSettling(Set)} via the returned
     * future's {@code whenComplete} (or the catch path on synchronous failure).
     */
    private Set<UUID> acquireSettling(Collection<UUID> players) {
        Set<UUID> acquired = new LinkedHashSet<>();
        if (players == null) {
            return acquired;
        }
        for (UUID player : players) {
            if (player != null && acquired.add(player)) {
                settlingPlayers.merge(player, 1, Integer::sum);
            }
        }
        return acquired;
    }

    private void releaseSettling(Set<UUID> acquired) {
        if (acquired == null) {
            return;
        }
        for (UUID player : acquired) {
            releaseOneSettling(player);
        }
    }

    private void releaseOneSettling(UUID player) {
        settlingPlayers.computeIfPresent(player, (key, value) -> value <= 1 ? null : value - 1);
    }

    public CompletableFuture<LockResult> lockBoth(
            UUID matchId, UUID playerA, UUID playerB, long stakeMinor, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        lockingMatches.add(matchId);
        try {
            return lockBothInternal(matchId, playerA, playerB, stakeMinor, nowMs)
                    .whenComplete((result, ex) -> lockingMatches.remove(matchId));
        } catch (RuntimeException ex) {
            lockingMatches.remove(matchId);
            throw ex;
        }
    }

    private CompletableFuture<LockResult> lockBothInternal(
            UUID matchId, UUID playerA, UUID playerB, long stakeMinor, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(playerA, "playerA");
        Objects.requireNonNull(playerB, "playerB");
        if (playerA.equals(playerB)) {
            throw new IllegalArgumentException("wager requires two distinct players");
        }
        if (stakeMinor < 0L) {
            throw new IllegalArgumentException("stakeMinor must be >= 0");
        }
        if (isSettling(playerA)) {
            return CompletableFuture.completedFuture(
                    LockResult.failure(playerA, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
        }
        if (isSettling(playerB)) {
            return CompletableFuture.completedFuture(
                    LockResult.failure(playerB, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
        }
        if (!acceptingNow()) {
            return CompletableFuture.completedFuture(gateFailure(playerA, true));
        }
        if (stakeMinor == 0L) {
            activeEscrows.put(matchId, new EscrowSession(matchId, playerA, playerB, 0L, "", ""));
            return CompletableFuture.completedFuture(LockResult.success());
        }

        // Write-Ahead: INTENT for hold-a is durable (async DB lane) before any financial call.
        String txA = matchId + ":hold-a";
        WagerTxRecord recA = holdTx(matchId, "a", playerA, playerB, "hold-a", stakeMinor, nowMs);
        return db.callAsync(() -> db.insertWagerTxIfAbsent(recA))
                .exceptionally(ex -> null)
                .thenCompose(insertedA -> {
                    if (!Boolean.TRUE.equals(insertedA)) {
                        return CompletableFuture.completedFuture(
                                LockResult.failure(playerA, Pay.bad(FuguErrorCode.INTERNAL), false));
                    }
                    return ledger.holdFunds(matchId, "hold-a", playerA, playerB, stakeMinor)
                            .thenCompose(payA -> {
                                if (!payA.ok()) {
                                    boolean clean = payA.outcome() == PayOutcome.REJECTED_DEFINITE;
                                    if (!clean) {
                                        return CompletableFuture.completedFuture(
                                                LockResult.failure(playerA, payA, false));
                                    }
                                    return txTransitionAsync(txA, WagerTxState.RELEASED, "", nowMs)
                                            .thenApply(ignored -> LockResult.failure(playerA, payA, true));
                                }
                                String holdA = payA.operationId();
                                return txTransitionAsync(txA, WagerTxState.HELD, holdA, nowMs)
                                        .thenCompose(heldA -> {
                                            if (!heldA) {
                                                // Hold exists in the ledger but HELD could not be recorded:
                                                // return the funds via the rollback step (INTENT is durable).
                                                return ledger.releaseHold(matchId, "rollback-a", holdA)
                                                        .thenApply(rel -> LockResult.failure(playerA,
                                                                Pay.bad(FuguErrorCode.INTERNAL), rel.ok()));
                                            }
                                            String txB = matchId + ":hold-b";
                                            WagerTxRecord recB = holdTx(
                                                    matchId, "b", playerB, playerA, "hold-b", stakeMinor, nowMs);
                                            return db.callAsync(() -> db.insertWagerTxIfAbsent(recB))
                                                    .exceptionally(ex -> null)
                                                    .thenCompose(insertedB -> {
                                                        if (!Boolean.TRUE.equals(insertedB)) {
                                                            return releaseHoldTx(matchId, "rollback-a", txA, holdA, nowMs)
                                                                    .thenApply(relOk -> LockResult.failure(playerB,
                                                                            Pay.bad(FuguErrorCode.INTERNAL), relOk));
                                                        }
                                                        return ledger.holdFunds(matchId, "hold-b", playerB, playerA, stakeMinor)
                                                                .thenCompose(payB -> {
                                                                    if (payB.ok()) {
                                                                        String holdB = payB.operationId();
                                                                        return txTransitionAsync(
                                                                                txB, WagerTxState.HELD, holdB, nowMs)
                                                                                .thenCompose(heldB -> {
                                                                                    if (heldB) {
                                                                                        activeEscrows.put(matchId,
                                                                                                new EscrowSession(matchId, playerA, playerB,
                                                                                                        stakeMinor, holdA, holdB));
                                                                                        return CompletableFuture.completedFuture(
                                                                                                LockResult.success());
                                                                                    }
                                                                                    // HELD recording failed for hold-b: roll back BOTH holds.
                                                                                    return releaseHoldTx(matchId, "rollback-b", txB, holdB, nowMs)
                                                                                            .thenCompose(relB -> releaseHoldTx(
                                                                                                            matchId, "rollback-a", txA, holdA, nowMs)
                                                                                                    .thenApply(relA -> LockResult.failure(
                                                                                                            playerB, Pay.bad(FuguErrorCode.INTERNAL), relB && relA)));
                                                                                });
                                                                    }
                                                                    boolean bClean =
                                                                            payB.outcome() == PayOutcome.REJECTED_DEFINITE;
                                                                    CompletableFuture<Boolean> markB = bClean
                                                                            ? txTransitionAsync(txB, WagerTxState.RELEASED, "", nowMs)
                                                                            : CompletableFuture.completedFuture(true);
                                                                    return markB.thenCompose(ignored ->
                                                                            releaseHoldTx(matchId, "rollback-a", txA, holdA, nowMs)
                                                                                    .thenApply(relOk -> LockResult.failure(
                                                                                            playerB, payB, relOk && bClean)));
                                                                });
                                                    });
                                        });
                            });
                });
    }

    public CompletableFuture<SettleResult> settleWinner(
            UUID matchId, UUID winner, UUID loser, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(winner, "winner");
        Objects.requireNonNull(loser, "loser");
        EscrowSession session = activeEscrows.remove(matchId);
        if (session == null || session.stakeMinor() <= 0L) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        // Synchronous entry acquire: closes the window before the async DB lane starts work.
        Set<UUID> acquired = acquireSettling(
                new LinkedHashSet<>(List.of(session.playerA(), session.playerB(), winner, loser)));
        try {
            boolean winnerIsA = winner.equals(session.playerA());
            boolean loserIsB = loser.equals(session.playerB());
            if (!((winnerIsA && loserIsB) || (winner.equals(session.playerB()) && loser.equals(session.playerA())))) {
                activeEscrows.put(matchId, session);
                throw new IllegalArgumentException("winner/loser do not match escrow participants");
            }
            return settleWinnerPlan(session, winner, loser, "", nowMs)
                    .whenComplete((result, ex) -> releaseSettling(acquired));
        } catch (RuntimeException ex) {
            releaseSettling(acquired);
            throw ex;
        }
    }

    /** Durable 1v1 settlement plan: direct loser capture to the winner plus winner release, no escrow transfers. */
    private CompletableFuture<SettleResult> settleWinnerPlan(
            EscrowSession session, UUID winner, UUID loser, String decisionPayload, long nowMs) {
        UUID matchId = session.matchId();
        boolean winnerIsA = winner.equals(session.playerA());
        String winnerHoldId = winnerIsA ? session.holdAOpId() : session.holdBOpId();
        String loserHoldId = winnerIsA ? session.holdBOpId() : session.holdAOpId();
        long stake = session.stakeMinor();
        String settlementTxId = matchId + ":settlement";
        String payload = "winner=" + winner + "|loser=" + loser + "|stake=" + stake
                + (decisionPayload == null || decisionPayload.isBlank()
                        ? "" : "|decision=" + sanitizePayload(decisionPayload));
        WagerTxRecord settlementTx = new WagerTxRecord(
                settlementTxId, matchId, winner, loser, "SETTLEMENT", currency(), stake,
                "", "", "lng-" + matchId + "-settlement", WagerTxState.SETTLEMENT_DECIDED,
                payload, 0, nowMs, nowMs, nowMs);
        List<WagerLegRecord> legs = List.of(
                newLeg(matchId, settlementTxId, "cap-loser", loser, winner, "CAPTURE_HOLD", stake,
                        loserHoldId, loserHoldId, "", "cap-loser", nowMs),
                newLeg(matchId, settlementTxId, "rel-winner", winner, loser, "RELEASE_HOLD", stake,
                        winnerHoldId, "", "", "rel-winner", nowMs));
        return db.callAsync(() -> db.saveWagerSettlementPlan(settlementTx, legs))
                .thenCompose(inserted -> {
                    decidedMatches.add(matchId);
                    return db.callAsync(() -> db.listWagerLegsByTx(settlementTxId))
                            .thenCompose(persisted -> executeLegs(
                                    matchId, persisted.isEmpty() ? legs : persisted, nowMs));
                })
                .thenCompose(result -> result.queuedRetry()
                        ? mirrorLegacyPendingOps(matchId, settlementTxId, winner, loser,
                                loserHoldId, winnerHoldId, stake, nowMs).thenApply(ignored -> result)
                        : CompletableFuture.completedFuture(result))
                .exceptionally(ex -> {
                    activeEscrows.putIfAbsent(matchId, session);
                    return new SettleResult(false, true);
                });
    }

    /** Durable 1v1 draw plan: both holds released, nothing captured. */
    private CompletableFuture<SettleResult> settleDrawPlan(
            EscrowSession session, String decisionPayload, long nowMs) {
        UUID matchId = session.matchId();
        long stake = session.stakeMinor();
        String settlementTxId = matchId + ":settlement";
        String payload = "draw=true|stake=" + stake
                + (decisionPayload == null || decisionPayload.isBlank()
                        ? "" : "|decision=" + sanitizePayload(decisionPayload));
        WagerTxRecord settlementTx = new WagerTxRecord(
                settlementTxId, matchId, session.playerA(), session.playerB(), "SETTLEMENT", currency(), stake,
                "", "", "lng-" + matchId + "-settlement", WagerTxState.SETTLEMENT_DECIDED,
                payload, 0, nowMs, nowMs, nowMs);
        List<WagerLegRecord> legs = List.of(
                newLeg(matchId, settlementTxId, "rel-a", session.playerA(), session.playerB(), "RELEASE_HOLD",
                        stake, session.holdAOpId(), "", "", "rel-a", nowMs),
                newLeg(matchId, settlementTxId, "rel-b", session.playerB(), session.playerA(), "RELEASE_HOLD",
                        stake, session.holdBOpId(), "", "", "rel-b", nowMs));
        return db.callAsync(() -> db.saveWagerSettlementPlan(settlementTx, legs))
                .thenCompose(inserted -> {
                    decidedMatches.add(matchId);
                    return db.callAsync(() -> db.listWagerLegsByTx(settlementTxId))
                            .thenCompose(persisted -> executeLegs(
                                    matchId, persisted.isEmpty() ? legs : persisted, nowMs));
                })
                .exceptionally(ex -> {
                    activeEscrows.putIfAbsent(matchId, session);
                    return new SettleResult(false, true);
                });
    }

    /** Legacy pending-op mirror for the 1v1 path, written on the DB lane (retryPendingOps compatibility). */
    private CompletableFuture<Void> mirrorLegacyPendingOps(
            UUID matchId, String settlementTxId, UUID winner, UUID loser,
            String loserHoldId, String winnerHoldId, long stake, long nowMs) {
        return db.<Void>callAsync(() -> {
            for (WagerLegRecord leg : db.listWagerLegsByTx(settlementTxId)) {
                if ("CAPTURE_HOLD".equals(leg.legKind()) && leg.state() != WagerLegState.CAPTURED) {
                    persistPendingOp(matchId, "cap-loser", PendingOpKind.CAPTURE_HOLD,
                            loser, winner, stake, loserHoldId, nowMs);
                }
                if ("RELEASE_HOLD".equals(leg.legKind()) && leg.state() != WagerLegState.RELEASED) {
                    persistPendingOp(matchId, "rel-winner", PendingOpKind.RELEASE_HOLD,
                            winner, loser, stake, winnerHoldId, nowMs);
                }
            }
            return null;
        }).exceptionally(ex -> (Void) null);
    }

    public CompletableFuture<LockResult> lockGroup(
            UUID matchId, List<UUID> players, long stakeMinorPerPlayer, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        lockingMatches.add(matchId);
        try {
            return lockGroupInternal(matchId, players, stakeMinorPerPlayer, nowMs)
                    .whenComplete((result, ex) -> {
                        if (ex != null || (result != null && !result.ok() && !result.rolledBackCleanly())) {
                            pendingRetryMatches.add(matchId);
                        }
                        lockingMatches.remove(matchId);
                    });
        } catch (RuntimeException ex) {
            lockingMatches.remove(matchId);
            throw ex;
        }
    }

    private CompletableFuture<LockResult> lockGroupInternal(
            UUID matchId, List<UUID> players, long stakeMinorPerPlayer, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(players, "players");
        if (players.size() < 2) {
            throw new IllegalArgumentException("group wager requires at least 2 players");
        }
        Set<UUID> unique = new LinkedHashSet<>(players.size());
        for (UUID p : players) {
            Objects.requireNonNull(p, "player");
            if (!unique.add(p)) {
                throw new IllegalArgumentException("group wager players must be distinct");
            }
        }
        if (stakeMinorPerPlayer < 0L) {
            throw new IllegalArgumentException("stakeMinorPerPlayer must be >= 0");
        }
        List<UUID> ordered = List.copyOf(players);
        for (UUID p : ordered) {
            if (isSettling(p)) {
                return CompletableFuture.completedFuture(
                        LockResult.failure(p, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
            }
        }
        if (!acceptingNow()) {
            return CompletableFuture.completedFuture(gateFailure(ordered.get(0), true));
        }
        if (stakeMinorPerPlayer == 0L) {
            activeGroupEscrows.put(matchId, new GroupEscrowSession(matchId, ordered, 0L, Map.of()));
            return CompletableFuture.completedFuture(LockResult.success());
        }
        Map<UUID, String> lockedHolds = new LinkedHashMap<>(ordered.size());
        return lockGroupStep(matchId, ordered, 0, stakeMinorPerPlayer, lockedHolds, nowMs);
    }

    private CompletableFuture<LockResult> lockGroupStep(
            UUID matchId,
            List<UUID> players,
            int index,
            long stakeMinor,
            Map<UUID, String> lockedHolds,
            long nowMs) {
        if (index >= players.size()) {
            activeGroupEscrows.put(
                    matchId, new GroupEscrowSession(matchId, players, stakeMinor, Map.copyOf(lockedHolds)));
            return CompletableFuture.completedFuture(LockResult.success());
        }
        UUID player = players.get(index);
        // Group holds are escrowed to the system escrow account so a loser's hold can be captured
        // there in full; the recipient is never another player (no release-then-rehold TOCTOU).
        String step = "grp-hold-" + index;
        String txId = matchId + ":grp-hold-" + index;
        WagerTxRecord rec = new WagerTxRecord(
                txId, matchId, player, escrowAccount, "HOLD", currency(), stakeMinor,
                "", step, "lng-" + matchId + "-" + step, WagerTxState.INTENT,
                "index=" + index, 0, nowMs, nowMs, nowMs);
        return db.callAsync(() -> db.insertWagerTxIfAbsent(rec))
                .exceptionally(ex -> null)
                .thenCompose(inserted -> {
                    if (!Boolean.TRUE.equals(inserted)) {
                        return rollbackGroupHolds(matchId, players, index, stakeMinor, lockedHolds, nowMs)
                                .thenApply(clean -> LockResult.failure(
                                        player, Pay.bad(FuguErrorCode.INTERNAL), clean));
                    }
                    return ledger.holdFunds(matchId, step, player, escrowAccount, stakeMinor)
                            .thenCompose(pay -> {
                                if (pay.ok()) {
                                    String holdId = pay.operationId();
                                    lockedHolds.put(player, holdId);
                                    return txTransitionAsync(txId, WagerTxState.HELD, holdId, nowMs)
                                            .thenCompose(held -> {
                                                if (!held) {
                                                    return rollbackGroupHolds(matchId, players, index + 1,
                                                                    stakeMinor, lockedHolds, nowMs)
                                                            .thenApply(clean -> LockResult.failure(player,
                                                                    Pay.bad(FuguErrorCode.INTERNAL), clean));
                                                }
                                                return lockGroupStep(matchId, players, index + 1,
                                                        stakeMinor, lockedHolds, nowMs);
                                            });
                                }
                                boolean clean = pay.outcome() == PayOutcome.REJECTED_DEFINITE;
                                CompletableFuture<Boolean> mark = clean
                                        ? txTransitionAsync(txId, WagerTxState.RELEASED, "", nowMs)
                                        : CompletableFuture.completedFuture(true);
                                return mark.thenCompose(ignored ->
                                        rollbackGroupHolds(matchId, players, index, stakeMinor, lockedHolds, nowMs)
                                                .thenApply(rolledBack ->
                                                        LockResult.failure(player, pay, rolledBack && clean)));
                            });
                });
    }

    private CompletableFuture<Boolean> rollbackGroupHolds(
            UUID matchId,
            List<UUID> players,
            int count,
            long stakeMinor,
            Map<UUID, String> lockedHolds,
            long nowMs) {
        if (count <= 0) {
            return CompletableFuture.completedFuture(true);
        }
        List<CompletableFuture<Boolean>> futures = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID player = players.get(i);
            String holdId = lockedHolds.get(player);
            String step = "grp-rb-" + i;
            futures.add(releaseHoldTx(matchId, step, matchId + ":grp-hold-" + i, holdId, nowMs)
                    .thenCompose(relOk -> {
                        if (relOk) {
                            return CompletableFuture.completedFuture(true);
                        }
                        return persistPendingOpAsync(matchId, step, PendingOpKind.RELEASE_HOLD,
                                        player, escrowAccount, stakeMinor, holdId, nowMs)
                                .thenApply(persisted -> false);
                    }));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> {
                    boolean allClean = futures.stream().allMatch(future -> {
                        try {
                            return Boolean.TRUE.equals(future.join());
                        } catch (RuntimeException ex) {
                            return false;
                        }
                    });
                    if (!allClean) {
                        pendingRetryMatches.add(matchId);
                    }
                    return allClean;
                });
    }

    private CompletableFuture<Boolean> persistPendingOpAsync(
            UUID matchId, String step, PendingOpKind kind, UUID playerUuid, UUID opponentUuid,
            long amountMinor, String holdOpId, long nowMs) {
        return db.callAsync(() -> persistPendingOp(
                        matchId, step, kind, playerUuid, opponentUuid, amountMinor, holdOpId, nowMs))
                .exceptionally(ex -> false);
    }

    public CompletableFuture<SettleResult> settleMultiPlayerPayouts(
            UUID matchId, Map<UUID, Long> finalPayoutsMinor, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(finalPayoutsMinor, "finalPayoutsMinor");
        GroupEscrowSession session = activeGroupEscrows.get(matchId);
        if (session == null) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        // Synchronous entry acquire for every participant before any async work starts.
        Set<UUID> acquired = acquireSettling(new LinkedHashSet<>(session.players()));
        try {
            validateGroupPayouts(session, finalPayoutsMinor);
        } catch (RuntimeException ex) {
            releaseSettling(acquired);
            throw ex;
        }
        activeGroupEscrows.remove(matchId, session);
        if (session.stakeMinorPerPlayer() <= 0L) {
            releaseSettling(acquired);
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        try {
            return settleRecordedGroup(session, finalPayoutsMinor, "", nowMs)
                    .whenComplete((result, ex) -> releaseSettling(acquired));
        } catch (RuntimeException ex) {
            releaseSettling(acquired);
            throw ex;
        }
    }

    public CompletableFuture<SettleResult> recordDecisionAndSettle(
            UUID matchId, Map<UUID, Long> payoutsMinor, long nowMs) {
        return recordDecisionAndSettle(matchId, payoutsMinor, "", nowMs);
    }

    /**
     * Records a settlement decision durably, then settles it. Group matches settle from captured
     * escrow funds; 1v1 {@code lockBoth} matches branch to a direct capture/release plan (or a
     * release-only draw) and never touch the escrow account. An already-recorded decision is
     * resumed as-is — a different payout map can never append legs or double-pay.
     */
    public CompletableFuture<SettleResult> recordDecisionAndSettle(
            UUID matchId, Map<UUID, Long> payoutsMinor, String decisionPayload, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(payoutsMinor, "payoutsMinor");
        String settlementTxId = matchId + ":settlement";
        // Synchronous entry acquire over every payout participant before any async work starts.
        Set<UUID> acquired = acquireSettling(payoutsMinor.keySet());
        try {
        return db.callAsync(() -> db.findWagerTx(settlementTxId))
                .thenCompose(existing -> {
                    if (existing.isPresent()) {
                        return resumeRecordedSettlement(matchId, nowMs);
                    }
                    GroupEscrowSession group = activeGroupEscrows.get(matchId);
                    if (group != null) {
                        validateGroupPayouts(group, payoutsMinor);
                        activeGroupEscrows.remove(matchId, group);
                        if (group.stakeMinorPerPlayer() <= 0L) {
                            return CompletableFuture.completedFuture(new SettleResult(true, false));
                        }
                        return settleRecordedGroup(group, payoutsMinor, decisionPayload, nowMs);
                    }
                    EscrowSession escrow = activeEscrows.get(matchId);
                    if (escrow != null) {
                        // Peek only: settleOneVersusOneFromPayouts removes the session after
                        // validation/decision, so a refused partial split keeps the match live.
                        return settleOneVersusOneFromPayouts(escrow, payoutsMinor, decisionPayload, nowMs);
                    }
                    return reconstructGroupSessionAsync(matchId)
                            .thenCompose(groupOpt -> {
                                if (groupOpt.isPresent()) {
                                    GroupEscrowSession reconstructed = groupOpt.get();
                                    validateGroupPayouts(reconstructed, payoutsMinor);
                                    if (reconstructed.stakeMinorPerPlayer() <= 0L) {
                                        return CompletableFuture.completedFuture(
                                                new SettleResult(true, false));
                                    }
                                    return settleRecordedGroup(
                                            reconstructed, payoutsMinor, decisionPayload, nowMs);
                                }
                                return reconstructOneVersusOneSessionAsync(matchId)
                                        .thenCompose(escOpt -> escOpt.isPresent()
                                                ? settleOneVersusOneFromPayouts(
                                                        escOpt.get(), payoutsMinor, decisionPayload, nowMs)
                                                : CompletableFuture.completedFuture(
                                                        new SettleResult(false, true)));
                            });
                })
                .exceptionally(ex -> new SettleResult(false, true))
                .whenComplete((result, ex) -> releaseSettling(acquired));
        } catch (RuntimeException ex) {
            releaseSettling(acquired);
            throw ex;
        }
    }

    /**
     * Settles a 1v1 {@code lockBoth} session from a payout map without any escrow-account transfer:
     * winner-take-all uses the direct capture/release plan, an exact draw releases both holds, and
     * any partial split is refused (queued) because full-amount capture cannot express it safely.
     */
    private CompletableFuture<SettleResult> settleOneVersusOneFromPayouts(
            EscrowSession session, Map<UUID, Long> payoutsMinor, String decisionPayload, long nowMs) {
        if (payoutsMinor.size() != 2
                || !payoutsMinor.containsKey(session.playerA())
                || !payoutsMinor.containsKey(session.playerB())) {
            throw new IllegalArgumentException("1v1 payouts must cover both escrow players");
        }
        long stake = session.stakeMinor();
        long payA = payoutsMinor.get(session.playerA());
        long payB = payoutsMinor.get(session.playerB());
        if (payA < 0L || payB < 0L || Math.addExact(payA, payB) != Math.multiplyExact(2L, stake)) {
            throw new IllegalArgumentException("1v1 payout sum must equal the two-stake pool");
        }
        if (stake <= 0L) {
            // Zero-stake 1v1: no holds exist, so no legs may be recorded. Drop the session only.
            activeEscrows.remove(session.matchId(), session);
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        if (payA == stake && payB == stake) {
            activeEscrows.remove(session.matchId(), session);
            return settleDrawPlan(session, decisionPayload, nowMs);
        }
        if (payA == Math.multiplyExact(2L, stake) && payB == 0L) {
            activeEscrows.remove(session.matchId(), session);
            return settleWinnerPlan(session, session.playerA(), session.playerB(), decisionPayload, nowMs);
        }
        if (payB == Math.multiplyExact(2L, stake) && payA == 0L) {
            activeEscrows.remove(session.matchId(), session);
            return settleWinnerPlan(session, session.playerB(), session.playerA(), decisionPayload, nowMs);
        }
        // Partial split refused BEFORE any session removal: the live match stays intact for
        // recoverPlayerOnJoin protection and a later settleWinner call.
        return CompletableFuture.completedFuture(new SettleResult(false, true));
    }

    private static void validateGroupPayouts(GroupEscrowSession session, Map<UUID, Long> payoutsMinor) {
        List<UUID> players = session.players();
        long stake = session.stakeMinorPerPlayer();
        if (payoutsMinor.size() != players.size()) {
            throw new IllegalArgumentException("finalPayoutsMinor must cover all escrow players");
        }
        long totalPool = Math.multiplyExact((long) players.size(), stake);
        long payoutSum = 0L;
        for (UUID p : players) {
            Long payout = payoutsMinor.get(p);
            if (payout == null || payout < 0L) {
                throw new IllegalArgumentException("Missing or negative payout for player " + p);
            }
            payoutSum = Math.addExact(payoutSum, payout);
        }
        if (payoutSum != totalPool) {
            throw new IllegalArgumentException(
                    "Zero-sum violation: payout sum " + payoutSum + " != pool " + totalPool);
        }
    }

    private record GroupPlan(WagerTxRecord tx, List<WagerLegRecord> legs) {}

    private CompletableFuture<SettleResult> settleRecordedGroup(
            GroupEscrowSession session, Map<UUID, Long> payoutsMinor, String decisionPayload, long nowMs) {
        UUID matchId = session.matchId();
        String settlementTxId = matchId + ":settlement";
        GroupPlan plan = buildGroupPlan(session, payoutsMinor, decisionPayload, nowMs);
        AtomicBoolean planRecorded = new AtomicBoolean(false);
        return db.callAsync(() -> db.findWagerTx(settlementTxId))
                .thenCompose(existing -> {
                    if (existing.isPresent()) {
                        planRecorded.set(true);
                        return resumeRecordedSettlement(matchId, nowMs);
                    }
                    return db.callAsync(() -> db.saveWagerSettlementPlan(plan.tx(), plan.legs()))
                            .thenCompose(inserted -> {
                                planRecorded.set(true);
                                decidedMatches.add(matchId);
                                return db.callAsync(() -> db.listWagerLegsByTx(plan.tx().txId()))
                                        .thenCompose(persisted -> executeLegs(matchId,
                                                persisted.isEmpty() ? plan.legs() : persisted, nowMs));
                            });
                })
                .exceptionally(ex -> {
                    if (!planRecorded.get()) {
                        // No (new) financial call was made by this attempt; restore the in-memory
                        // session when the plan was never recorded, for a later retry.
                        decidedMatches.remove(matchId);
                        activeGroupEscrows.putIfAbsent(matchId, session);
                    }
                    return new SettleResult(false, true);
                })
                .whenComplete((result, ex) -> {
                    if (planRecorded.get() && (ex != null || result == null || !result.ok())) {
                        pendingRetryMatches.add(matchId);
                    }
                });
    }

    private GroupPlan buildGroupPlan(
            GroupEscrowSession session, Map<UUID, Long> payoutsMinor, String decisionPayload, long nowMs) {
        UUID matchId = session.matchId();
        List<UUID> players = session.players();
        long stake = session.stakeMinorPerPlayer();
        long pool = Math.multiplyExact((long) players.size(), stake);
        String txId = matchId + ":settlement";
        StringBuilder payload = new StringBuilder("payouts=");
        for (UUID p : players) {
            payload.append(p).append(':').append(payoutsMinor.get(p)).append(';');
        }
        if (decisionPayload != null && !decisionPayload.isBlank()) {
            payload.append("|decision=").append(sanitizePayload(decisionPayload));
        }
        WagerTxRecord tx = new WagerTxRecord(
                txId, matchId, players.get(0), escrowAccount, "SETTLEMENT", currency(), pool,
                "", "", "lng-" + matchId + "-settlement", WagerTxState.SETTLEMENT_DECIDED,
                payload.toString(), 0, nowMs, nowMs, nowMs);

        // Winner gain allocation (deterministic order, each loser's slices sum to that loser's net loss).
        List<UUID> winnerPlayers = new ArrayList<>();
        List<Long> winnerGains = new ArrayList<>();
        for (UUID p : players) {
            long payout = payoutsMinor.get(p);
            if (payout > stake) {
                winnerPlayers.add(p);
                winnerGains.add(payout - stake);
            }
        }
        long[] remainingGains = winnerGains.stream().mapToLong(Long::longValue).toArray();

        List<WagerLegRecord> legs = new ArrayList<>();
        int winnerCursor = 0;
        int sliceSeq = 0;
        for (int i = 0; i < players.size(); i++) {
            UUID player = players.get(i);
            long payout = payoutsMinor.get(player);
            String holdId = session.holdIdsByPlayer().get(player);
            if (payout >= stake) {
                legs.add(newLeg(matchId, txId, player + ":release", player, escrowAccount,
                        "RELEASE_HOLD", stake, holdId, "", "", "grp-rel-" + i, nowMs));
                continue;
            }
            String captureLegId = matchId + ":" + player + ":capture";
            legs.add(newLeg(matchId, txId, player + ":capture", player, escrowAccount,
                    "CAPTURE_HOLD", stake, holdId, holdId, "", "grp-cap-l-" + i, nowMs));
            if (payout > 0L) {
                legs.add(newLeg(matchId, txId, player + ":surplus", player, escrowAccount,
                        "TRANSFER_OUT", payout, "", holdId, captureLegId, "grp-surplus-" + i, nowMs));
            }
            long leftToPay = stake - payout;
            while (leftToPay > 0L && winnerCursor < winnerPlayers.size()) {
                long avail = remainingGains[winnerCursor];
                if (avail <= 0L) {
                    winnerCursor++;
                    continue;
                }
                long slice = Math.min(leftToPay, avail);
                UUID winner = winnerPlayers.get(winnerCursor);
                legs.add(newLeg(matchId, txId, player + ":win-" + sliceSeq, winner, escrowAccount,
                        "TRANSFER_OUT", slice, "", holdId, captureLegId, "grp-winpay-" + sliceSeq, nowMs));
                sliceSeq++;
                remainingGains[winnerCursor] -= slice;
                leftToPay -= slice;
                if (remainingGains[winnerCursor] == 0L) {
                    winnerCursor++;
                }
            }
        }
        return new GroupPlan(tx, List.copyOf(legs));
    }

    /** Executes recorded legs: captures first per loser, transfers only after that capture confirms. */
    private CompletableFuture<SettleResult> executeLegs(UUID matchId, List<WagerLegRecord> legs, long nowMs) {
        if (!executingSettlements.add(matchId)) {
            return CompletableFuture.completedFuture(new SettleResult(false, true));
        }
        try {
        Map<String, WagerLegRecord> byLegId = new HashMap<>();
        for (WagerLegRecord leg : legs) {
            byLegId.put(leg.legId(), leg);
        }
        Map<String, List<WagerLegRecord>> transfersByCapture = new LinkedHashMap<>();
        Set<String> capturedAlready = new HashSet<>();
        for (WagerLegRecord leg : legs) {
            if ("CAPTURE_HOLD".equals(leg.legKind()) && leg.state() == WagerLegState.CAPTURED) {
                capturedAlready.add(leg.legId());
            }
            if ("TRANSFER_OUT".equals(leg.legKind()) && leg.state() != WagerLegState.SETTLED) {
                transfersByCapture.computeIfAbsent(leg.dependsOnLegId(), ignored -> new ArrayList<>()).add(leg);
            }
        }
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (WagerLegRecord leg : legs) {
            if ("RELEASE_HOLD".equals(leg.legKind()) && leg.state() != WagerLegState.RELEASED) {
                futures.add(withSettlingPlayer(leg.playerUuid(), () -> executeReleaseLeg(leg, nowMs)));
            }
        }
        for (WagerLegRecord leg : legs) {
            if (!"CAPTURE_HOLD".equals(leg.legKind()) || leg.state() == WagerLegState.CAPTURED) {
                continue;
            }
            List<WagerLegRecord> dependentTransfers =
                    transfersByCapture.getOrDefault(leg.legId(), List.of());
            futures.add(withSettlingPlayer(leg.playerUuid(), () -> confirmCaptureLeg(leg, nowMs)
                    .thenCompose(confirmed -> confirmed
                            ? executeTransferLegs(matchId, dependentTransfers, 0, false, nowMs)
                            : CompletableFuture.completedFuture(true))));
        }
        for (Map.Entry<String, List<WagerLegRecord>> entry : transfersByCapture.entrySet()) {
            if (capturedAlready.contains(entry.getKey())) {
                for (WagerLegRecord leg : entry.getValue()) {
                    futures.add(withSettlingPlayer(leg.playerUuid(),
                            () -> executeTransferLegs(matchId, List.of(leg), 0, false, nowMs)));
                }
            } else if (!byLegId.containsKey(entry.getKey())) {
                // Dependency leg is missing from the recorded plan: never pay out.
                futures.add(CompletableFuture.completedFuture(true));
            }
        }
        String settlementTxId = matchId + ":settlement";
        CompletableFuture<SettleResult> resultFuture =
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                        .thenCompose(ignored -> db.callAsync(() -> db.listWagerLegsByTx(settlementTxId))
                                .thenCompose(current -> {
                                    boolean queued = false;
                                    for (CompletableFuture<Boolean> future : futures) {
                                        try {
                                            if (Boolean.TRUE.equals(future.join())) {
                                                queued = true;
                                            }
                                        } catch (RuntimeException ex) {
                                            queued = true;
                                        }
                                    }
                                    boolean allTerminal = !current.isEmpty()
                                            && current.stream().allMatch(leg -> leg.state().isTerminal());
                                    if (allTerminal) {
                                        return markAllHoldsTerminalAsync(current, nowMs)
                                                .thenCompose(marked -> txTransitionAsync(
                                                        settlementTxId, WagerTxState.SETTLED, "", nowMs))
                                                .thenCompose(ignored2 -> {
                                                    decidedMatches.remove(matchId);
                                                    return maybeNotifyResolvedPendingMatchAsync(matchId)
                                                            .thenApply(ignored3 -> new SettleResult(true, false));
                                                });
                                    }
                                    if (!current.isEmpty()) {
                                        queued = true;
                                    }
                                    boolean finalQueued = queued;
                                    return CompletableFuture.completedFuture(
                                            new SettleResult(!finalQueued, finalQueued));
                                })
                                .exceptionally(ex -> new SettleResult(false, true)));
        return resultFuture.whenComplete((result, ex) -> executingSettlements.remove(matchId));
        } catch (RuntimeException | Error ex) {
            executingSettlements.remove(matchId);
            throw ex;
        }
    }

    private CompletableFuture<Boolean> executeReleaseLeg(WagerLegRecord leg, long nowMs) {
        // Durable RELEASE_PENDING first; a failed transition aborts the financial call.
        return legTransitionAsync(leg.legId(), WagerLegState.RELEASE_PENDING, nowMs)
                .thenCompose(ok -> {
                    if (!ok) {
                        return CompletableFuture.completedFuture(true);
                    }
                    return ledger.releaseHold(leg.matchId(), leg.step(), leg.holdOpId())
                            .thenCompose(rel -> {
                                if (rel.ok()) {
                                    return completeReleaseLeg(leg, nowMs);
                                }
                                if (rel.outcome() == PayOutcome.REJECTED_DEFINITE) {
                                    return ledger.holdStatus(leg.holdOpId())
                                            .thenCompose(lookup -> lookup == HoldLookup.RELEASED
                                                    || lookup == HoldLookup.NOT_FOUND
                                                    ? completeReleaseLeg(leg, nowMs)
                                                    : bumpLegAsync(leg, nowMs).thenApply(bumped -> true));
                                }
                                return bumpLegAsync(leg, nowMs).thenApply(bumped -> true);
                            });
                });
    }

    private CompletableFuture<Boolean> completeReleaseLeg(WagerLegRecord leg, long nowMs) {
        return legTransitionAsync(leg.legId(), WagerLegState.RELEASED, nowMs)
                .thenCompose(marked -> markHoldTerminalAsync(leg, nowMs))
                .thenApply(done -> false);
    }

    /** Returns true only when this capture is confirmed (OK reply or COMMITTED ledger status). */
    private CompletableFuture<Boolean> confirmCaptureLeg(WagerLegRecord leg, long nowMs) {
        return ledger.holdStatus(leg.holdOpId()).thenCompose(status -> {
            if (status == HoldLookup.COMMITTED) {
                return completeCaptureLeg(leg, nowMs);
            }
            if (status == HoldLookup.RELEASED || status == HoldLookup.NOT_FOUND) {
                return bumpLegAsync(leg, nowMs).thenApply(bumped -> false);
            }
            return ledger.captureHold(leg.matchId(), leg.step(), leg.holdOpId())
                    .thenCompose(cap -> {
                        if (cap.ok()) {
                            return completeCaptureLeg(leg, nowMs);
                        }
                        if (!cap.isRetryableUnknown()
                                && cap.outcome() == PayOutcome.REJECTED_DEFINITE) {
                            return ledger.holdStatus(leg.holdOpId())
                                    .thenCompose(lookup -> lookup == HoldLookup.COMMITTED
                                            ? completeCaptureLeg(leg, nowMs)
                                            : bumpLegAsync(leg, nowMs).thenApply(bumped -> false));
                        }
                        return bumpLegAsync(leg, nowMs).thenApply(bumped -> false);
                    });
        });
    }

    private CompletableFuture<Boolean> completeCaptureLeg(WagerLegRecord leg, long nowMs) {
        return legTransitionAsync(leg.legId(), WagerLegState.CAPTURED, nowMs)
                .thenCompose(marked -> markHoldTerminalAsync(leg, nowMs))
                .thenApply(done -> true);
    }

    private CompletableFuture<Boolean> executeTransferLegs(
            UUID matchId, List<WagerLegRecord> legs, int index, boolean queued, long nowMs) {
        if (index >= legs.size()) {
            return CompletableFuture.completedFuture(queued);
        }
        WagerLegRecord leg = legs.get(index);
        if (leg.state() == WagerLegState.SETTLED) {
            return executeTransferLegs(matchId, legs, index + 1, queued, nowMs);
        }
        // Durable PAYOUT_PENDING first; a failed transition aborts this transfer.
        return legTransitionAsync(leg.legId(), WagerLegState.PAYOUT_PENDING, nowMs)
                .thenCompose(ok -> {
                    if (!ok) {
                        return executeTransferLegs(matchId, legs, index + 1, true, nowMs);
                    }
                    // The beneficiary is settling-protected for the duration of the transfer.
                    return withSettlingPlayer(leg.playerUuid(), () -> ledger.transfer(
                                    matchId, leg.step(), escrowAccount, leg.playerUuid(),
                                    leg.amountMinor(), "lounge_wager_settlement")
                            .thenCompose(pay -> {
                                if (pay.ok()) {
                                    return legTransitionAsync(leg.legId(), WagerLegState.SETTLED, nowMs)
                                            .thenCompose(marked -> executeTransferLegs(
                                                    matchId, legs, index + 1, queued, nowMs));
                                }
                                return bumpLegAsync(leg, nowMs)
                                        .thenCompose(bumped -> executeTransferLegs(
                                                matchId, legs, index + 1, true, nowMs));
                            }));
                });
    }

    /** Marks the original HOLD tx terminal (SETTLED after capture, RELEASED after release). */
    private CompletableFuture<Boolean> markHoldTerminalAsync(WagerLegRecord leg, long nowMs) {
        WagerTxState target = "CAPTURE_HOLD".equals(leg.legKind())
                ? WagerTxState.SETTLED
                : "RELEASE_HOLD".equals(leg.legKind()) ? WagerTxState.RELEASED : null;
        if (target == null || leg.holdOpId() == null || leg.holdOpId().isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        return db.callAsync(() -> db.findWagerTxByHoldOpId(leg.holdOpId()))
                .thenCompose(found -> found
                        .map(tx -> txTransitionAsync(tx.txId(), target, "", nowMs))
                        .orElseGet(() -> CompletableFuture.completedFuture(false)))
                .exceptionally(ex -> false);
    }

    private CompletableFuture<Boolean> markAllHoldsTerminalAsync(List<WagerLegRecord> legs, long nowMs) {
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (WagerLegRecord leg : legs) {
            if ("CAPTURE_HOLD".equals(leg.legKind()) || "RELEASE_HOLD".equals(leg.legKind())) {
                futures.add(markHoldTerminalAsync(leg, nowMs));
            }
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(true);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> true)
                .exceptionally(ex -> false);
    }

    private CompletableFuture<Boolean> bumpLegAsync(WagerLegRecord leg, long nowMs) {
        int attempts = leg.attempts() + 1;
        return db.callAsync(() -> db.bumpWagerLegRetry(
                        leg.legId(), attempts, nowMs + legBackoffMs(attempts), nowMs))
                .exceptionally(ex -> false);
    }

    private CompletableFuture<Boolean> bumpTxAsync(WagerTxRecord tx, long nowMs) {
        int attempts = tx.attempts() + 1;
        return db.callAsync(() -> db.bumpWagerTxRetry(
                        tx.txId(), attempts, nowMs + legBackoffMs(attempts), nowMs))
                .exceptionally(ex -> false);
    }

    /** Resumes a recorded decision after restart/login; never invents a new decision. */
    public CompletableFuture<SettleResult> resumeRecordedSettlement(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        String txId = matchId + ":settlement";
        return db.callAsync(() -> db.findWagerTx(txId))
                .thenCompose(txOpt -> {
                    if (txOpt.isEmpty()) {
                        return CompletableFuture.completedFuture(new SettleResult(false, true));
                    }
                    WagerTxState state = txOpt.get().state();
                    if (state == WagerTxState.SETTLED) {
                        decidedMatches.remove(matchId);
                        return maybeNotifyResolvedPendingMatchAsync(matchId)
                                .thenApply(ignored -> new SettleResult(true, false));
                    }
                    if (state != WagerTxState.SETTLEMENT_DECIDED
                            && state != WagerTxState.CAPTURED
                            && state != WagerTxState.PAYOUT_PENDING) {
                        return CompletableFuture.completedFuture(new SettleResult(false, true));
                    }
                    decidedMatches.add(matchId);
                    return db.callAsync(() -> db.listWagerLegsByTx(txId))
                            .thenCompose(legs -> {
                                if (!legs.isEmpty()
                                        && legs.stream().allMatch(leg -> leg.state().isTerminal())) {
                                    return markAllHoldsTerminalAsync(legs, nowMs)
                                            .thenCompose(marked -> txTransitionAsync(
                                                    txId, WagerTxState.SETTLED, "", nowMs))
                                            .thenCompose(ignored -> {
                                                decidedMatches.remove(matchId);
                                                return maybeNotifyResolvedPendingMatchAsync(matchId)
                                                        .thenApply(ignored2 -> new SettleResult(true, false));
                                            });
                                }
                                Set<UUID> legPlayers = new LinkedHashSet<>();
                                for (WagerLegRecord leg : legs) {
                                    legPlayers.add(leg.playerUuid());
                                }
                                Set<UUID> acquired = acquireSettling(legPlayers);
                                try {
                                    return executeLegs(matchId, legs, nowMs)
                                            .whenComplete((result, ex) -> releaseSettling(acquired));
                                } catch (RuntimeException ex) {
                                    releaseSettling(acquired);
                                    throw ex;
                                }
                            });
                })
                .exceptionally(ex -> new SettleResult(false, true));
    }

    /**
     * Startup/login recovery for one player. Unconfirmed queries decide nothing; only holds whose
     * ownership the DB ledger proves are released, and only when no settlement was decided and the
     * match is neither active nor still locking. Unknown-ownership holds are quarantined, never
     * bulk-released by reason-name matching.
     */
    public CompletableFuture<RecoveryReport> recoverOpenHolds(UUID playerUuid, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return ledger.queryOpenHolds(playerUuid, "lounge")
                .thenCompose(result -> {
                    if (result instanceof OpenHoldsQueryResult.Unavailable unavailable) {
                        return CompletableFuture.completedFuture(new RecoveryReport(
                                playerUuid, false, 0, 0, 0, 0, List.of(),
                                "unavailable:" + unavailable.reason()));
                    }
                    if (result instanceof OpenHoldsQueryResult.Error error) {
                        return CompletableFuture.completedFuture(new RecoveryReport(
                                playerUuid, false, 0, 0, 0, 0, List.of(), "error:" + error.reason()));
                    }
                    OpenHoldsQueryResult.Confirmed confirmed = (OpenHoldsQueryResult.Confirmed) result;
                    return processRecoveredHolds(
                            playerUuid, confirmed.holds(), 0, new RecoveryAcc(), nowMs);
                })
                .exceptionally(ex -> new RecoveryReport(playerUuid, false, 0, 0, 0, 1, List.of(),
                        "error:" + rootClassName(ex)));
    }

    private static final class RecoveryAcc {
        int released;
        int quarantined;
        int pending;
        int resumed;
        int resumePending;
        final Set<UUID> settlementMatches = new LinkedHashSet<>();
        final List<UUID> resumedIds = new ArrayList<>();
    }

    private CompletableFuture<RecoveryReport> processRecoveredHolds(
            UUID playerUuid, List<OpenHoldInfo> holds, int index, RecoveryAcc acc, long nowMs) {
        if (index >= holds.size()) {
            CompletableFuture<Void> cleanup = holds.isEmpty()
                    ? cleanupOrphanIntentHolds(playerUuid, acc, nowMs)
                    : CompletableFuture.completedFuture(null);
            return cleanup.thenCompose(ignored ->
                    resumeRecoveredSettlements(playerUuid, new ArrayList<>(acc.settlementMatches), 0, acc, nowMs));
        }
        OpenHoldInfo hold = holds.get(index);
        return db.callAsync(() -> db.findWagerTxByHoldOpId(hold.operationId()))
                .exceptionally(ex -> null)
                .thenCompose(txOpt -> {
                    if (txOpt == null) {
                        // DB read failed for this hold: decide nothing for it.
                        acc.pending++;
                        return CompletableFuture.completedFuture(null);
                    }
                    if (txOpt.isEmpty() && (!lockingMatches.isEmpty()
                            || !activeEscrows.isEmpty() || !activeGroupEscrows.isEmpty())) {
                        // A lock may be in flight whose HELD transition has not landed yet:
                        // defer this hold instead of quarantining a live match's stake.
                        acc.pending++;
                        return CompletableFuture.completedFuture(null);
                    }
                    if (txOpt.isEmpty() || !playerUuid.equals(txOpt.get().playerUuid())
                            || hold.buyer() == null || !hold.buyer().equals(txOpt.get().playerUuid())) {
                        return quarantineHoldAsync(hold, nowMs)
                                .thenApply(done -> {
                                    acc.quarantined++;
                                    return null;
                                });
                    }
                    WagerTxRecord tx = txOpt.get();
                    if (hasActiveEscrow(tx.matchId()) || lockingMatches.contains(tx.matchId())) {
                        // Live match (or lock still in flight): never release its holds here.
                        acc.pending++;
                        return CompletableFuture.completedFuture(null);
                    }
                    return switch (tx.state()) {
                        case SETTLEMENT_DECIDED, CAPTURED, PAYOUT_PENDING -> {
                            acc.settlementMatches.add(tx.matchId());
                            yield CompletableFuture.completedFuture(null);
                        }
                        case HELD, INTENT, RELEASE_PENDING -> recoverUndecidedHold(tx, hold, acc, nowMs);
                        case QUARANTINED -> {
                            acc.quarantined++;
                            yield CompletableFuture.completedFuture(null);
                        }
                        default -> CompletableFuture.completedFuture(null);
                    };
                })
                .thenCompose(ignored -> processRecoveredHolds(playerUuid, holds, index + 1, acc, nowMs));
    }

    private CompletableFuture<Void> recoverUndecidedHold(
            WagerTxRecord tx, OpenHoldInfo hold, RecoveryAcc acc, long nowMs) {
        return hasRecordedDecisionAsync(tx.matchId())
                .thenCompose(decided -> {
                    if (decided) {
                        acc.settlementMatches.add(tx.matchId());
                        return CompletableFuture.completedFuture(null);
                    }
                    CompletableFuture<Boolean> pendingMark = tx.state() == WagerTxState.RELEASE_PENDING
                            ? CompletableFuture.completedFuture(true)
                            : txTransitionAsync(tx.txId(), WagerTxState.RELEASE_PENDING, "", nowMs);
                    return pendingMark.thenCompose(marked -> {
                        if (!marked) {
                            acc.pending++;
                            return CompletableFuture.completedFuture(null);
                        }
                        String step = "recover-rel-"
                                + (tx.holdStep().isBlank() ? tx.txId() : tx.holdStep());
                        return ledger.releaseHold(tx.matchId(), step, hold.operationId())
                                .thenCompose(pay -> {
                                    if (pay.ok()) {
                                        return txTransitionAsync(tx.txId(), WagerTxState.RELEASED,
                                                hold.operationId(), nowMs)
                                                .thenApply(done -> {
                                                    acc.released++;
                                                    return null;
                                                });
                                    }
                                    if (pay.outcome() == PayOutcome.REJECTED_DEFINITE) {
                                        return ledger.holdStatus(hold.operationId())
                                                .thenCompose(lookup -> lookup == HoldLookup.RELEASED
                                                        || lookup == HoldLookup.NOT_FOUND
                                                        ? txTransitionAsync(tx.txId(), WagerTxState.RELEASED,
                                                                        hold.operationId(), nowMs)
                                                                .thenApply(done -> {
                                                                    acc.released++;
                                                                    return null;
                                                                })
                                                        : bumpTxAsync(tx, nowMs).thenApply(bumped -> {
                                                            acc.pending++;
                                                            return null;
                                                        }));
                                    }
                                    return bumpTxAsync(tx, nowMs).thenApply(bumped -> {
                                        acc.pending++;
                                        return null;
                                    });
                                });
                    });
                });
    }

    /** Confirmed-empty query: terminally clean proven-absent INTENT rows (no hold id, not live). */
    private CompletableFuture<Void> cleanupOrphanIntentHolds(UUID playerUuid, RecoveryAcc acc, long nowMs) {
        return db.callAsync(() -> db.listWagerTxByPlayer(playerUuid))
                .thenCompose(txs -> {
                    List<CompletableFuture<Boolean>> futures = new ArrayList<>();
                    for (WagerTxRecord tx : txs) {
                        if (tx.state() == WagerTxState.INTENT
                                && tx.holdOpId().isBlank()
                                && !hasActiveEscrow(tx.matchId())
                                && !lockingMatches.contains(tx.matchId())) {
                            futures.add(txTransitionAsync(tx.txId(), WagerTxState.RELEASED, "", nowMs));
                        }
                    }
                    if (futures.isEmpty()) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                            .thenApply(ignored -> {
                                for (CompletableFuture<Boolean> future : futures) {
                                    try {
                                        if (Boolean.TRUE.equals(future.join())) {
                                            acc.released++;
                                        }
                                    } catch (RuntimeException ignored2) {
                                    }
                                }
                                return (Void) null;
                            });
                })
                .exceptionally(ex -> (Void) null);
    }

    private CompletableFuture<RecoveryReport> resumeRecoveredSettlements(
            UUID playerUuid, List<UUID> matches, int index, RecoveryAcc acc, long nowMs) {
        if (index >= matches.size()) {
            return CompletableFuture.completedFuture(new RecoveryReport(
                    playerUuid, true, acc.released, acc.quarantined, acc.resumed,
                    acc.pending + acc.resumePending, acc.resumedIds, "confirmed"));
        }
        UUID matchId = matches.get(index);
        return resumeRecordedSettlement(matchId, nowMs)
                .thenCompose(settle -> {
                    if (settle.ok()) {
                        acc.resumed++;
                        acc.resumedIds.add(matchId);
                    } else {
                        acc.resumePending++;
                    }
                    return resumeRecoveredSettlements(playerUuid, matches, index + 1, acc, nowMs);
                })
                .exceptionallyCompose(ex -> {
                    acc.resumePending++;
                    return resumeRecoveredSettlements(playerUuid, matches, index + 1, acc, nowMs);
                });
    }

    /**
     * Login-time recovery: open-hold reconciliation plus resumption of this player's unfinished
     * settlement legs / transactions (covers captures whose holds are no longer open).
     */
    public CompletableFuture<RecoveryReport> recoverPlayerOnJoin(UUID playerUuid, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return recoverOpenHolds(playerUuid, nowMs)
                .thenCompose(report -> resumePlayerOpenMatches(playerUuid, nowMs, report)
                        .thenApply(merged -> merged));
    }

    private record PlayerResumeOutcome(List<UUID> resumedIds, int pending) {}

    private CompletableFuture<RecoveryReport> resumePlayerOpenMatches(
            UUID playerUuid, long nowMs, RecoveryReport base) {
        return db.callAsync(() -> {
                    Set<UUID> matches = new LinkedHashSet<>();
                    for (WagerLegRecord leg : db.listWagerLegsByPlayer(playerUuid)) {
                        if (!leg.state().isTerminal()) {
                            matches.add(leg.matchId());
                        }
                    }
                    for (WagerTxRecord tx : db.listWagerTxByPlayer(playerUuid)) {
                        if (tx.state() == WagerTxState.SETTLEMENT_DECIDED
                                || tx.state() == WagerTxState.CAPTURED
                                || tx.state() == WagerTxState.PAYOUT_PENDING) {
                            matches.add(tx.matchId());
                        }
                    }
                    return matches;
                })
                .thenCompose(matches -> resumeMatchList(matches, base.resumedMatchIds(), nowMs, 0,
                        new ArrayList<>(), 0))
                .thenApply(outcome -> new RecoveryReport(
                        playerUuid, base.confirmed(), base.released(), base.quarantined(),
                        base.settlementsResumed() + outcome.resumedIds().size(),
                        base.pending() + outcome.pending(),
                        mergeIds(base.resumedMatchIds(), outcome.resumedIds()), base.reason()))
                .exceptionally(ex -> base);
    }

    private CompletableFuture<PlayerResumeOutcome> resumeMatchList(
            Set<UUID> matches, List<UUID> alreadyResumed, long nowMs, int index,
            List<UUID> done, int pending) {
        List<UUID> ordered = new ArrayList<>(matches);
        if (index >= ordered.size()) {
            return CompletableFuture.completedFuture(new PlayerResumeOutcome(done, pending));
        }
        UUID matchId = ordered.get(index);
        if (alreadyResumed.contains(matchId)) {
            return resumeMatchList(matches, alreadyResumed, nowMs, index + 1, done, pending);
        }
        return resumeRecordedSettlement(matchId, nowMs)
                .thenCompose(settle -> {
                    if (settle.ok()) {
                        done.add(matchId);
                    }
                    return resumeMatchList(matches, alreadyResumed, nowMs, index + 1, done,
                            pending + (settle.ok() ? 0 : 1));
                })
                .exceptionallyCompose(ex -> resumeMatchList(
                        matches, alreadyResumed, nowMs, index + 1, done, pending + 1));
    }

    private static List<UUID> mergeIds(List<UUID> first, List<UUID> second) {
        Set<UUID> merged = new LinkedHashSet<>(first);
        merged.addAll(second);
        return List.copyOf(merged);
    }

    private CompletableFuture<Boolean> quarantineHoldAsync(OpenHoldInfo hold, long nowMs) {
        String opId = hold.operationId() == null ? "" : hold.operationId();
        UUID buyer = hold.buyer() == null ? new UUID(0L, 0L) : hold.buyer();
        UUID seller = hold.seller() == null ? new UUID(0L, 0L) : hold.seller();
        WagerTxRecord quarantined = new WagerTxRecord(
                "quarantine:" + opId, new UUID(0L, 0L), buyer, seller, "QUARANTINE", currency(),
                Math.max(0L, hold.amountMinor()), opId, "", "quarantine:" + opId,
                WagerTxState.QUARANTINED,
                "UNKNOWN_OWNERSHIP|reason=" + sanitizePayload(hold.reason() == null ? "" : hold.reason()),
                0, nowMs, nowMs, nowMs);
        return db.callAsync(() -> {
                    db.upsertWagerTx(quarantined);
                    return true;
                })
                .exceptionally(ex -> false);
    }

    /**
     * Startup recovery over all recorded open states. The DB financial gate opens only when the
     * initial scan had no DB error and every scanned player's open-hold query was confirmed;
     * otherwise it stays closed ({@code financialGateOpened=false}) for a later retry.
     * Quarantined rows stay quarantined; decided settlements resume, never refund.
     */
    public StartupRecoveryReport recoverAllRecordedStates(long nowMs) {
        int released = 0;
        int quarantined = 0;
        int resumed = 0;
        int pending = 0;
        Set<UUID> players = new LinkedHashSet<>();
        Set<UUID> settlementMatches = new LinkedHashSet<>();
        try {
            for (WagerTxRecord tx : db.listOpenWagerTx()) {
                if (tx.state() == WagerTxState.QUARANTINED) {
                    continue;
                }
                if ("SETTLEMENT".equals(tx.kind())
                        && (tx.state() == WagerTxState.SETTLEMENT_DECIDED
                        || tx.state() == WagerTxState.CAPTURED
                        || tx.state() == WagerTxState.PAYOUT_PENDING)) {
                    settlementMatches.add(tx.matchId());
                } else if ("HOLD".equals(tx.kind())) {
                    players.add(tx.playerUuid());
                }
            }
        } catch (IOException ex) {
            return new StartupRecoveryReport(0, 0, 0, 0, 1, false);
        }
        boolean allConfirmed = true;
        Set<UUID> resumedIds = new HashSet<>();
        for (UUID player : players) {
            RecoveryReport report;
            try {
                report = recoverOpenHolds(player, nowMs).join();
            } catch (RuntimeException ex) {
                allConfirmed = false;
                pending++;
                continue;
            }
            if (!report.confirmed()) {
                allConfirmed = false;
            }
            released += report.released();
            quarantined += report.quarantined();
            resumed += report.settlementsResumed();
            pending += report.pending();
            resumedIds.addAll(report.resumedMatchIds());
        }
        for (UUID matchId : settlementMatches) {
            if (resumedIds.contains(matchId)) {
                continue;
            }
            try {
                SettleResult settle = resumeRecordedSettlement(matchId, nowMs).join();
                if (settle.ok()) {
                    resumed++;
                } else {
                    pending++;
                }
            } catch (RuntimeException ex) {
                pending++;
            }
        }
        if (allConfirmed) {
            db.completeStartupRecovery();
        }
        checkAndNotifyResolvedPendingMatches();
        return new StartupRecoveryReport(
                players.size(), released, quarantined, resumed, pending, db.isAcceptingFinancialOps());
    }

    /**
     * Fail-closed decision check: SETTLED counts as decided, and any DB read failure answers
     * {@code true} (after marking the DB failed) so callers never release a decided match.
     */
    private CompletableFuture<Boolean> hasRecordedDecisionAsync(UUID matchId) {
        if (decidedMatches.contains(matchId)) {
            return CompletableFuture.completedFuture(true);
        }
        return db.callAsync(() -> db.findWagerTx(matchId + ":settlement"))
                .thenApply(tx -> tx.map(t -> t.state() == WagerTxState.SETTLEMENT_DECIDED
                                || t.state() == WagerTxState.CAPTURED
                                || t.state() == WagerTxState.PAYOUT_PENDING
                                || t.state() == WagerTxState.SETTLED)
                        .orElse(false))
                .exceptionally(ex -> {
                    db.markDbFailure("decision-check:" + rootClassName(ex));
                    return true;
                });
    }

    /** Group reconstruction requires every hold to be escrowed to the escrow account. */
    private CompletableFuture<Optional<GroupEscrowSession>> reconstructGroupSessionAsync(UUID matchId) {
        return db.<Optional<GroupEscrowSession>>callAsync(() -> {
            List<WagerTxRecord> holds = new ArrayList<>();
            for (WagerTxRecord tx : db.listWagerTxByMatch(matchId)) {
                if ("HOLD".equals(tx.kind()) && !tx.holdOpId().isBlank()
                        && escrowAccount.equals(tx.opponentUuid())
                        && (tx.state() == WagerTxState.HELD || tx.state() == WagerTxState.INTENT
                        || tx.state() == WagerTxState.SETTLEMENT_DECIDED
                        || tx.state() == WagerTxState.CAPTURED
                        || tx.state() == WagerTxState.PAYOUT_PENDING)) {
                    holds.add(tx);
                }
            }
            if (holds.size() < 2) {
                return Optional.<GroupEscrowSession>empty();
            }
            holds.sort((left, right) -> {
                int byIndex = Integer.compare(
                        parsePayloadIndex(left.payload()), parsePayloadIndex(right.payload()));
                return byIndex != 0 ? byIndex : left.txId().compareTo(right.txId());
            });
            long stake = holds.get(0).amountMinor();
            List<UUID> players = new ArrayList<>(holds.size());
            Map<UUID, String> holdIds = new LinkedHashMap<>();
            for (WagerTxRecord tx : holds) {
                if (tx.amountMinor() != stake) {
                    return Optional.<GroupEscrowSession>empty();
                }
                players.add(tx.playerUuid());
                holdIds.put(tx.playerUuid(), tx.holdOpId());
            }
            return Optional.of(new GroupEscrowSession(
                    matchId, List.copyOf(players), stake, Map.copyOf(holdIds)));
        }).exceptionally(ex -> Optional.<GroupEscrowSession>empty());
    }

    /** 1v1 reconstruction: exactly two mutual holds whose opponent is the other player, never escrow. */
    private CompletableFuture<Optional<EscrowSession>> reconstructOneVersusOneSessionAsync(UUID matchId) {
        return db.<Optional<EscrowSession>>callAsync(() -> {
            List<WagerTxRecord> holds = new ArrayList<>();
            for (WagerTxRecord tx : db.listWagerTxByMatch(matchId)) {
                if ("HOLD".equals(tx.kind()) && !tx.holdOpId().isBlank()
                        && !escrowAccount.equals(tx.opponentUuid())
                        && (tx.state() == WagerTxState.HELD || tx.state() == WagerTxState.INTENT)) {
                    holds.add(tx);
                }
            }
            if (holds.size() != 2) {
                return Optional.<EscrowSession>empty();
            }
            holds.sort((left, right) -> {
                int byIndex = Integer.compare(
                        parsePayloadIndex(left.payload()), parsePayloadIndex(right.payload()));
                return byIndex != 0 ? byIndex : left.txId().compareTo(right.txId());
            });
            WagerTxRecord first = holds.get(0);
            WagerTxRecord second = holds.get(1);
            if (!second.playerUuid().equals(first.opponentUuid())
                    || !first.playerUuid().equals(second.opponentUuid())
                    || first.amountMinor() != second.amountMinor()) {
                return Optional.<EscrowSession>empty();
            }
            return Optional.of(new EscrowSession(
                    matchId, first.playerUuid(), second.playerUuid(), first.amountMinor(),
                    first.holdOpId(), second.holdOpId()));
        }).exceptionally(ex -> Optional.<EscrowSession>empty());
    }

    private WagerTxRecord holdTx(
            UUID matchId, String suffix, UUID player, UUID opponent, String step, long stakeMinor, long nowMs) {
        return new WagerTxRecord(
                matchId + ":hold-" + suffix, matchId, player, opponent, "HOLD", currency(), stakeMinor,
                "", step, "lng-" + matchId + "-" + step, WagerTxState.INTENT,
                "index=" + ("a".equals(suffix) ? 0 : 1), 0, nowMs, nowMs, nowMs);
    }

    private WagerLegRecord newLeg(
            UUID matchId, String txId, String suffix, UUID player, UUID opponent, String legKind,
            long amountMinor, String holdOpId, String dependsOnHoldOpId, String dependsOnLegId,
            String step, long nowMs) {
        return new WagerLegRecord(
                matchId + ":" + suffix, txId, matchId, player, opponent, legKind, amountMinor,
                holdOpId == null ? "" : holdOpId,
                dependsOnHoldOpId == null ? "" : dependsOnHoldOpId,
                dependsOnLegId == null ? "" : dependsOnLegId,
                "lng-" + matchId + "-" + step, step, WagerLegState.INTENT, "", 0, nowMs, nowMs, nowMs);
    }

    private CompletableFuture<Boolean> txTransitionAsync(
            String txId, WagerTxState state, String holdOpId, long nowMs) {
        return db.callAsync(() -> db.transitionWagerTxState(txId, state, holdOpId, nowMs))
                .exceptionally(ex -> false);
    }

    private CompletableFuture<Boolean> legTransitionAsync(String legId, WagerLegState state, long nowMs) {
        return db.callAsync(() -> db.transitionWagerLegState(legId, state, nowMs))
                .exceptionally(ex -> false);
    }

    static long legBackoffMs(int attempts) {
        int shift = Math.min(6, Math.max(0, attempts));
        return Math.min(60_000L, 1_000L << shift);
    }

    /**
     * Durable RELEASE_PENDING transition first (a failed transition aborts the financial call),
     * then the release; true when the hold is gone.
     */
    private CompletableFuture<Boolean> releaseHoldTx(
            UUID matchId, String step, String txId, String holdOpId, long nowMs) {
        return txTransitionAsync(txId, WagerTxState.RELEASE_PENDING, "", nowMs)
                .thenCompose(marked -> {
                    if (!marked) {
                        return CompletableFuture.completedFuture(false);
                    }
                    return ledger.releaseHold(matchId, step, holdOpId)
                            .thenCompose(rel -> {
                                if (rel.ok()) {
                                    return txTransitionAsync(txId, WagerTxState.RELEASED, holdOpId, nowMs)
                                            .thenApply(done -> true);
                                }
                                if (rel.outcome() == PayOutcome.REJECTED_DEFINITE) {
                                    return ledger.holdStatus(holdOpId)
                                            .thenCompose(lookup -> lookup == HoldLookup.RELEASED
                                                    || lookup == HoldLookup.NOT_FOUND
                                                    ? txTransitionAsync(txId, WagerTxState.RELEASED,
                                                                    holdOpId, nowMs)
                                                            .thenApply(done -> true)
                                                    : CompletableFuture.completedFuture(false));
                                }
                                return CompletableFuture.completedFuture(false);
                            });
                });
    }

    private static int parsePayloadIndex(String payload) {
        if (payload == null) {
            return Integer.MAX_VALUE;
        }
        int at = payload.indexOf("index=");
        if (at < 0) {
            return Integer.MAX_VALUE;
        }
        int start = at + "index=".length();
        int end = start;
        while (end < payload.length() && Character.isDigit(payload.charAt(end))) {
            end++;
        }
        try {
            return end > start ? Integer.parseInt(payload.substring(start, end)) : Integer.MAX_VALUE;
        } catch (NumberFormatException ex) {
            return Integer.MAX_VALUE;
        }
    }

    private static String sanitizePayload(String raw) {
        return raw == null ? "" : raw.replace('|', '_').replace(';', '_').replace('=', '_').replace('\n', '_');
    }

    private static String rootClassName(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor.getClass().getSimpleName();
    }

    public CompletableFuture<SettleResult> cancelAndReleaseGroup(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        return hasRecordedDecisionAsync(matchId)
                .thenCompose(decided -> {
                    if (decided) {
                        // Decided / partially distributed: never blanket-refund. Resume instead.
                        return CompletableFuture.completedFuture(new SettleResult(false, true));
                    }
                    GroupEscrowSession session = activeGroupEscrows.remove(matchId);
                    if (session == null || session.stakeMinorPerPlayer() <= 0L) {
                        return CompletableFuture.completedFuture(new SettleResult(true, false));
                    }
                    List<UUID> players = session.players();
                    long stake = session.stakeMinorPerPlayer();
                    List<CompletableFuture<Boolean>> futures = new ArrayList<>(players.size());
                    for (int i = 0; i < players.size(); i++) {
                        UUID p = players.get(i);
                        String holdId = session.holdIdsByPlayer().get(p);
                        String step = "grp-cancel-" + i;
                        futures.add(releaseHoldTx(matchId, step, matchId + ":grp-hold-" + i, holdId, nowMs)
                                .thenCompose(relOk -> relOk
                                        ? CompletableFuture.completedFuture(false)
                                        : persistPendingOpAsync(matchId, step, PendingOpKind.RELEASE_HOLD,
                                                        p, escrowAccount, stake, holdId, nowMs)
                                                .thenApply(persisted -> true)));
                    }
                    return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                            .thenApply(ignored -> {
                                boolean queued = futures.stream().anyMatch(future -> {
                                    try {
                                        return Boolean.TRUE.equals(future.join());
                                    } catch (RuntimeException ex) {
                                        return true;
                                    }
                                });
                                return new SettleResult(!queued, queued);
                            });
                })
                .whenComplete((result, ex) -> {
                    if (ex != null || result == null || !result.ok()) {
                        pendingRetryMatches.add(matchId);
                    }
                });
    }

    public CompletableFuture<SettleResult> cancelAndReleaseBoth(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        return hasRecordedDecisionAsync(matchId)
                .thenCompose(decided -> {
                    if (decided) {
                        return CompletableFuture.completedFuture(new SettleResult(false, true));
                    }
                    EscrowSession session = activeEscrows.remove(matchId);
                    if (session == null) {
                        return cancelAndReleaseGroup(matchId, nowMs);
                    }
                    if (session.stakeMinor() <= 0L) {
                        return CompletableFuture.completedFuture(new SettleResult(true, false));
                    }
                    long stake = session.stakeMinor();
                    CompletableFuture<Boolean> relAFuture = releaseHoldTx(
                                    matchId, "cancel-a", matchId + ":hold-a", session.holdAOpId(), nowMs)
                            .thenCompose(relOk -> relOk
                                    ? CompletableFuture.completedFuture(false)
                                    : persistPendingOpAsync(matchId, "cancel-a", PendingOpKind.RELEASE_HOLD,
                                                    session.playerA(), session.playerB(), stake,
                                                    session.holdAOpId(), nowMs)
                                            .thenApply(persisted -> true));
                    CompletableFuture<Boolean> relBFuture = releaseHoldTx(
                                    matchId, "cancel-b", matchId + ":hold-b", session.holdBOpId(), nowMs)
                            .thenCompose(relOk -> relOk
                                    ? CompletableFuture.completedFuture(false)
                                    : persistPendingOpAsync(matchId, "cancel-b", PendingOpKind.RELEASE_HOLD,
                                                    session.playerB(), session.playerA(), stake,
                                                    session.holdBOpId(), nowMs)
                                            .thenApply(persisted -> true));
                    return relAFuture.thenCombine(relBFuture, (qa, qb) -> {
                        boolean queued = qa || qb;
                        return new SettleResult(!queued, queued);
                    });
                });
    }

    /**
     * Releases all <em>undecided</em> active match escrows. Decided matches are skipped (their
     * durable legs resume after restart); plugin shutdown should prefer {@link #shutdown()}.
     */
    public CompletableFuture<Void> cancelAllActive(long nowMs) {
        List<UUID> twoIds = new ArrayList<>(activeEscrows.keySet());
        List<CompletableFuture<SettleResult>> futures = new ArrayList<>(twoIds.size());
        for (UUID id : twoIds) {
            futures.add(cancelAndReleaseBoth(id, nowMs));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenCompose(ignored -> {
                    List<UUID> grpIds = new ArrayList<>(activeGroupEscrows.keySet());
                    List<CompletableFuture<SettleResult>> groupFutures = new ArrayList<>(grpIds.size());
                    for (UUID id : grpIds) {
                        groupFutures.add(cancelAndReleaseGroup(id, nowMs));
                    }
                    return CompletableFuture.allOf(groupFutures.toArray(CompletableFuture[]::new));
                })
                .thenApply(ignored -> null);
    }

    /**
     * Retries due durable wager legs/transactions: resumes settlements whose legs are due and
     * re-drives undecided RELEASE_PENDING hold rows. Integrated into {@link #retryPendingOps}.
     * Synchronous driver: invoked from the plugin's async retry task, never the main thread.
     */
    public int retryDueWagerSettlements(long nowMs) {
        int resolved = 0;
        Set<UUID> matches = new LinkedHashSet<>();
        try {
            for (WagerLegRecord leg : db.listOpenWagerLegs()) {
                if (leg.nextRetryMs() <= nowMs) {
                    matches.add(leg.matchId());
                }
            }
            for (WagerTxRecord tx : db.listOpenWagerTx()) {
                if (tx.state() == WagerTxState.RELEASE_PENDING && tx.nextRetryMs() <= nowMs) {
                    matches.add(tx.matchId());
                }
                if ("SETTLEMENT".equals(tx.kind()) && tx.nextRetryMs() <= nowMs) {
                    // All legs may already be terminal while only the SETTLED transition lagged.
                    matches.add(tx.matchId());
                }
            }
        } catch (IOException ex) {
            return resolved;
        }
        for (UUID matchId : matches) {
            try {
                if (resumeRecordedSettlement(matchId, nowMs).join().ok()) {
                    resolved++;
                }
            } catch (RuntimeException ignored) {
            }
        }
        try {
            for (WagerTxRecord tx : db.listOpenWagerTx()) {
                if (tx.state() != WagerTxState.RELEASE_PENDING || tx.nextRetryMs() > nowMs) {
                    continue;
                }
                if (matches.contains(tx.matchId()) && hasRecordedDecisionSync(tx.matchId())) {
                    continue;
                }
                if (tx.holdOpId().isBlank()) {
                    continue;
                }
                if (hasRecordedDecisionAsync(tx.matchId()).join()) {
                    continue;
                }
                String step = "recover-rel-"
                        + (tx.holdStep().isBlank() ? tx.txId() : tx.holdStep());
                boolean gone;
                try {
                    gone = Boolean.TRUE.equals(
                            releaseHoldTx(tx.matchId(), step, tx.txId(), tx.holdOpId(), nowMs).join());
                } catch (RuntimeException ex) {
                    gone = false;
                }
                if (gone) {
                    resolved++;
                } else {
                    try {
                        int attempts = tx.attempts() + 1;
                        db.bumpWagerTxRetry(tx.txId(), attempts, nowMs + legBackoffMs(attempts), nowMs);
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException ex) {
            checkAndNotifyResolvedPendingMatches();
            return resolved;
        }
        resolved += recoverPendingIntentHoldTxs(nowMs);
        checkAndNotifyResolvedPendingMatches();
        return resolved;
    }

    private int recoverPendingIntentHoldTxs(long nowMs) {
        if (pendingRetryMatches.isEmpty()) {
            return 0;
        }
        int resolved = 0;
        Map<UUID, List<WagerTxRecord>> intentsByMatch = new LinkedHashMap<>();
        try {
            for (WagerTxRecord tx : db.listOpenWagerTx()) {
                if (!"HOLD".equals(tx.kind()) || tx.state() != WagerTxState.INTENT || tx.nextRetryMs() > nowMs) {
                    continue;
                }
                UUID matchId = tx.matchId();
                if (!pendingRetryMatches.contains(matchId)
                        || lockingMatches.contains(matchId)
                        || hasActiveEscrow(matchId)
                        || executingSettlements.contains(matchId)
                        || hasRecordedDecisionSync(matchId)) {
                    continue;
                }
                intentsByMatch.computeIfAbsent(matchId, ignored -> new ArrayList<>()).add(tx);
            }
        } catch (IOException ex) {
            return 0;
        }
        for (Map.Entry<UUID, List<WagerTxRecord>> entry : intentsByMatch.entrySet()) {
            UUID matchId = entry.getKey();
            if (!recoveringIntentMatches.add(matchId)) {
                continue;
            }
            try {
                if (lockingMatches.contains(matchId)
                        || hasActiveEscrow(matchId)
                        || executingSettlements.contains(matchId)
                        || hasRecordedDecisionAsync(matchId).join()) {
                    continue;
                }
                for (WagerTxRecord tx : entry.getValue()) {
                    if (recoverSingleIntentHoldTx(tx, nowMs)) {
                        resolved++;
                    }
                }
            } finally {
                recoveringIntentMatches.remove(matchId);
            }
        }
        return resolved;
    }

    private boolean recoverSingleIntentHoldTx(WagerTxRecord tx, long nowMs) {
        String step = "recover-intent-" + (tx.holdStep().isBlank() ? tx.txId() : tx.holdStep());
        if (!tx.holdOpId().isBlank()) {
            try {
                HoldLookup lookup = ledger.holdStatus(tx.holdOpId()).join();
                if (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND) {
                    return db.transitionWagerTxState(tx.txId(), WagerTxState.RELEASED, tx.holdOpId(), nowMs);
                }
                if (lookup == HoldLookup.HELD) {
                    if (Boolean.TRUE.equals(releaseHoldTx(tx.matchId(), step, tx.txId(), tx.holdOpId(), nowMs).join())) {
                        return true;
                    }
                }
            } catch (RuntimeException | IOException ignored) {
            }
            bumpTxSyncQuietly(tx, nowMs);
            return false;
        }
        if (!lockingMatches.isEmpty()
                || hasActiveEscrowForPlayer(tx.playerUuid())
                || isSettling(tx.playerUuid())) {
            bumpTxSyncQuietly(tx, nowMs);
            return false;
        }
        try {
            OpenHoldsQueryResult query = ledger.queryOpenHolds(tx.playerUuid(), "lounge").join();
            if (!(query instanceof OpenHoldsQueryResult.Confirmed confirmed)) {
                bumpTxSyncQuietly(tx, nowMs);
                return false;
            }
            List<OpenHoldInfo> matches = new ArrayList<>();
            for (OpenHoldInfo hold : confirmed.holds()) {
                if (hold == null || hold.operationId() == null || hold.operationId().isBlank()) {
                    continue;
                }
                if (!tx.playerUuid().equals(hold.buyer())
                        || !tx.opponentUuid().equals(hold.seller())
                        || tx.amountMinor() != hold.amountMinor()) {
                    continue;
                }
                if (db.findWagerTxByHoldOpId(hold.operationId()).isEmpty()) {
                    matches.add(hold);
                }
            }
            if (!lockingMatches.isEmpty()
                    || hasActiveEscrowForPlayer(tx.playerUuid())
                    || isSettling(tx.playerUuid())
                    || matches.size() > 1) {
                bumpTxSyncQuietly(tx, nowMs);
                return false;
            }
            if (matches.isEmpty()) {
                return db.transitionWagerTxState(tx.txId(), WagerTxState.RELEASED, "", nowMs);
            }
            String holdId = matches.get(0).operationId();
            if (!db.transitionWagerTxState(tx.txId(), WagerTxState.RELEASE_PENDING, holdId, nowMs)) {
                return false;
            }
            if (Boolean.TRUE.equals(releaseHoldTx(tx.matchId(), step, tx.txId(), holdId, nowMs).join())) {
                return true;
            }
        } catch (RuntimeException | IOException ignored) {
        }
        bumpTxSyncQuietly(tx, nowMs);
        return false;
    }

    private void bumpTxSyncQuietly(WagerTxRecord tx, long nowMs) {
        try {
            int attempts = tx.attempts() + 1;
            db.bumpWagerTxRetry(tx.txId(), attempts, nowMs + legBackoffMs(attempts), nowMs);
        } catch (IOException ignored) {
        }
    }

    private boolean hasRecordedDecisionSync(UUID matchId) {
        return decidedMatches.contains(matchId);
    }

    /** Marks wager legs + HOLD txs terminal when a legacy pending op completes in retryPendingOps. */
    private void markLegForLegacyOp(PendingOpRecord op, long nowMs) {
        try {
            UUID matchId = parseOpMatchId(op);
            if (op.kind() == PendingOpKind.RELEASE_HOLD) {
                markReleasedHoldTxsSync(op, matchId, nowMs);
            }
            String settlementTxId = matchId + ":settlement";
            if (db.findWagerTx(settlementTxId).isEmpty()) {
                return;
            }
            String step = parseOpStep(op);
            for (WagerLegRecord leg : db.listWagerLegsByTx(settlementTxId)) {
                if (!leg.step().equals(step)) {
                    continue;
                }
                if (op.kind() == PendingOpKind.CAPTURE_HOLD) {
                    db.transitionWagerLegState(leg.legId(), WagerLegState.CAPTURED, nowMs);
                    markHoldTxSync(leg, WagerTxState.SETTLED, nowMs);
                } else if (op.kind() == PendingOpKind.RELEASE_HOLD) {
                    db.transitionWagerLegState(leg.legId(), WagerLegState.RELEASED, nowMs);
                    markHoldTxSync(leg, WagerTxState.RELEASED, nowMs);
                }
            }
            List<WagerLegRecord> legs = db.listWagerLegsByTx(settlementTxId);
            if (!legs.isEmpty() && legs.stream().allMatch(leg -> leg.state().isTerminal())) {
                db.transitionWagerTxState(settlementTxId, WagerTxState.SETTLED, "", nowMs);
                decidedMatches.remove(matchId);
            }
        } catch (IOException ignored) {
        }
    }

    private void markReleasedHoldTxsSync(PendingOpRecord op, UUID matchId, long nowMs) throws IOException {
        if (op.holdOpId() != null && !op.holdOpId().isBlank()) {
            Optional<WagerTxRecord> byHold = db.findWagerTxByHoldOpId(op.holdOpId());
            if (byHold.isPresent()) {
                WagerTxRecord tx = byHold.get();
                if (matchId.equals(tx.matchId())
                        && "HOLD".equals(tx.kind()) && !tx.state().isTerminal()
                        && (tx.state() == WagerTxState.HELD
                                || tx.state() == WagerTxState.RELEASE_PENDING
                                || tx.state() == WagerTxState.INTENT)) {
                    db.transitionWagerTxState(tx.txId(), WagerTxState.RELEASED, op.holdOpId(), nowMs);
                }
            }
        }
        for (WagerTxRecord tx : db.listWagerTxByMatch(matchId)) {
            if (!"HOLD".equals(tx.kind()) || !op.playerUuid().equals(tx.playerUuid())) {
                continue;
            }
            if (tx.state() != WagerTxState.HELD
                    && tx.state() != WagerTxState.RELEASE_PENDING
                    && tx.state() != WagerTxState.INTENT) {
                continue;
            }
            if (op.holdOpId().isBlank() || tx.holdOpId().isBlank() || op.holdOpId().equals(tx.holdOpId())) {
                db.transitionWagerTxState(tx.txId(), WagerTxState.RELEASED, op.holdOpId(), nowMs);
            }
        }
    }

    private void markHoldTxSync(WagerLegRecord leg, WagerTxState target, long nowMs) {
        if (leg.holdOpId() == null || leg.holdOpId().isBlank()) {
            return;
        }
        try {
            db.findWagerTxByHoldOpId(leg.holdOpId()).ifPresent(tx -> {
                try {
                    db.transitionWagerTxState(tx.txId(), target, "", nowMs);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** Retries due persisted COMMIT_UNKNOWN / transient ops with exponential backoff. */
    public int retryPendingOps(long nowMs) throws IOException {
        record MatchPlayerKey(UUID matchId, UUID playerUuid) {}

        Map<MatchPlayerKey, Set<String>> unresolvedReleases = new HashMap<>();
        for (PendingOpRecord op : db.listAllPendingOps()) {
            if (op.kind() == PendingOpKind.RELEASE_HOLD) {
                UUID opMatchId = parseOpMatchId(op);
                unresolvedReleases
                        .computeIfAbsent(new MatchPlayerKey(opMatchId, op.playerUuid()), k -> new HashSet<>())
                        .add(op.opId());
            }
        }

        List<PendingOpRecord> due = db.listDuePendingOps(nowMs);
        List<PendingOpRecord> firstPass = new ArrayList<>(due.size());
        List<PendingOpRecord> groupTransfers = new ArrayList<>();
        for (PendingOpRecord op : due) {
            if (op.kind() == PendingOpKind.GROUP_TRANSFER) {
                groupTransfers.add(op);
            } else {
                firstPass.add(op);
            }
        }

        int resolved = 0;
        for (PendingOpRecord op : firstPass) {
            UUID opMatchId = parseOpMatchId(op);
            String step = parseOpStep(op);

            Pay pay = switch (op.kind()) {
                case CAPTURE_HOLD -> ledger.captureHold(opMatchId, step, op.holdOpId()).join();
                case RELEASE_HOLD -> ledger.releaseHold(opMatchId, step, op.holdOpId()).join();
                case SOURCE_REFUND -> ledger.sourceRefund(opMatchId, step, op.playerUuid(), op.amountMinor()).join();
                case TREASURY_PAYOUT -> ledger.transfer(
                        opMatchId,
                        step,
                        op.opponentUuid(),
                        op.playerUuid(),
                        op.amountMinor(),
                        parseReason(op.payload(), "lounge_roulette_win"))
                        .join();
                case ROULETTE_PARTIAL_SETTLE -> retryRoulettePartialSettle(op, opMatchId, step);
                case BLACKJACK_PARTIAL_SETTLE -> retryBlackjackPartialSettle(op, opMatchId, step);
                case GROUP_TRANSFER -> Pay.bad(false);
            };

            boolean done = pay.ok();
            if (!done
                    && !pay.isRetryableUnknown()
                    && (op.kind() == PendingOpKind.RELEASE_HOLD || op.kind() == PendingOpKind.CAPTURE_HOLD)) {
                HoldLookup lookup = ledger.holdStatus(op.holdOpId()).join();
                done = (op.kind() == PendingOpKind.RELEASE_HOLD
                                && (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND))
                        || (op.kind() == PendingOpKind.CAPTURE_HOLD
                                && (lookup == HoldLookup.COMMITTED || lookup == HoldLookup.NOT_FOUND));
            }

            if (done) {
                db.deletePendingOp(op.opId());
                markLegForLegacyOp(op, nowMs);
                resolved++;
                if (op.kind() == PendingOpKind.RELEASE_HOLD) {
                    MatchPlayerKey key = new MatchPlayerKey(opMatchId, op.playerUuid());
                    Set<String> pendingIds = unresolvedReleases.get(key);
                    if (pendingIds != null) {
                        pendingIds.remove(op.opId());
                        if (pendingIds.isEmpty()) {
                            unresolvedReleases.remove(key);
                        }
                    }
                }
                continue;
            }

            bumpRetry(op, nowMs);
        }

        for (PendingOpRecord op : groupTransfers) {
            UUID opMatchId = parseOpMatchId(op);
            if (unresolvedReleases.containsKey(new MatchPlayerKey(opMatchId, op.playerUuid()))) {
                // Wait until the loser's initial hold release completes before creating transfer holds
                continue;
            }
            String holdStep = parseOpStep(op);
            String capStep = resolveGroupTransferCapStep(holdStep);
            Set<UUID> acquired = acquireSettling(List.of(op.playerUuid()));
            try {
                Pay holdPay = ledger.holdFunds(
                                opMatchId, holdStep, op.playerUuid(), op.opponentUuid(), op.amountMinor())
                        .join();
                if (!holdPay.ok()) {
                    bumpRetry(op, nowMs);
                    continue;
                }
                String holdId = holdPay.operationId();
                Pay cap = ledger.captureHold(opMatchId, capStep, holdId).join();
                if (cap.ok()) {
                    db.deletePendingOp(op.opId());
                    resolved++;
                    continue;
                }
                if (!cap.isRetryableUnknown()) {
                    HoldLookup lookup = ledger.holdStatus(holdId).join();
                    if (lookup == HoldLookup.COMMITTED) {
                        db.deletePendingOp(op.opId());
                        resolved++;
                        continue;
                    }
                }
                boolean persisted = persistPendingOp(
                        opMatchId,
                        capStep,
                        PendingOpKind.CAPTURE_HOLD,
                        op.playerUuid(),
                        op.opponentUuid(),
                        op.amountMinor(),
                        holdId,
                        nowMs);
                if (persisted) {
                    db.deletePendingOp(op.opId());
                } else {
                    bumpRetry(op, nowMs);
                }
            } finally {
                releaseSettling(acquired);
            }
        }
        resolved += retryDueWagerSettlements(nowMs);
        checkAndNotifyResolvedPendingMatches();
        return resolved;
    }

    private CompletableFuture<Void> maybeNotifyResolvedPendingMatchAsync(UUID matchId) {
        if (matchId == null || !pendingRetryMatches.contains(matchId)) {
            return CompletableFuture.completedFuture(null);
        }
        return db.<Void>callAsync(() -> {
            if (isMatchFullyResolvedInDb(matchId)) {
                if (pendingRetryMatches.remove(matchId)) {
                    notifyMatchResolved(matchId);
                }
            }
            return null;
        }).exceptionally(ex -> null);
    }

    private void checkAndNotifyResolvedPendingMatches() {
        if (pendingRetryMatches.isEmpty()) {
            return;
        }
        List<UUID> snapshot = new ArrayList<>(pendingRetryMatches);
        Set<UUID> matchesWithPendingOps;
        try {
            matchesWithPendingOps = new HashSet<>();
            for (PendingOpRecord op : db.listAllPendingOps()) {
                matchesWithPendingOps.add(parseOpMatchId(op));
            }
        } catch (IOException ex) {
            return;
        }
        for (UUID matchId : snapshot) {
            if (matchesWithPendingOps.contains(matchId)) {
                continue;
            }
            if (isMatchFullyResolvedInDbWithoutPendingOps(matchId)) {
                if (pendingRetryMatches.remove(matchId)) {
                    notifyMatchResolved(matchId);
                }
            }
        }
    }

    private boolean isMatchFullyResolvedInDb(UUID matchId) {
        try {
            for (PendingOpRecord op : db.listAllPendingOps()) {
                if (matchId.equals(parseOpMatchId(op))) {
                    return false;
                }
            }
        } catch (IOException ex) {
            return false;
        }
        return isMatchFullyResolvedInDbWithoutPendingOps(matchId);
    }

    private boolean isMatchFullyResolvedInDbWithoutPendingOps(UUID matchId) {
        if (matchId == null
                || hasActiveEscrow(matchId)
                || lockingMatches.contains(matchId)
                || executingSettlements.contains(matchId)) {
            return false;
        }
        try {
            for (WagerTxRecord tx : db.listWagerTxByMatch(matchId)) {
                if (!tx.state().isTerminal()) {
                    return false;
                }
            }
            for (WagerLegRecord leg : db.listWagerLegsByMatch(matchId)) {
                if (!leg.state().isTerminal()) {
                    return false;
                }
            }
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    private void notifyMatchResolved(UUID matchId) {
        for (Consumer<UUID> listener : matchResolvedListeners) {
            try {
                listener.accept(matchId);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private <T> CompletableFuture<T> withSettlingPlayer(
            UUID player, Supplier<CompletableFuture<T>> action) {
        settlingPlayers.merge(player, 1, Integer::sum);
        try {
            return action.get().whenComplete((res, err) -> releaseOneSettling(player));
        } catch (RuntimeException | Error ex) {
            releaseOneSettling(player);
            throw ex;
        }
    }

    private void bumpRetry(PendingOpRecord op, long nowMs) throws IOException {
        int nextAttempts = op.attempts() + 1;
        long backoff = Math.min(300_000L, 1_000L << Math.min(8, nextAttempts));
        db.bumpPendingOpRetry(op.opId(), nextAttempts, nowMs + backoff);
    }

    private boolean persistPendingOp(
            UUID matchId,
            String step,
            PendingOpKind kind,
            UUID playerUuid,
            UUID opponentUuid,
            long amountMinor,
            String holdOpId,
            long nowMs) {
        PendingOpRecord rec = new PendingOpRecord(
                matchId + ":" + step,
                kind,
                playerUuid,
                opponentUuid,
                amountMinor,
                holdOpId,
                matchId + "|" + step,
                1,
                nowMs + 2_000L,
                nowMs);
        try {
            db.upsertPendingOp(rec);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private void deletePendingOpQuietly(String opId) {
        try {
            db.deletePendingOp(opId);
        } catch (IOException ignored) {
        }
    }

    private static UUID parseOpMatchId(PendingOpRecord op) {
        String[] parts = op.payload().split("\\|", 2);
        return parseUuidOrFallback(parts.length > 0 ? parts[0] : "", op.playerUuid());
    }

    private Pay retryRoulettePartialSettle(PendingOpRecord op, UUID opUuid, String step) {
        HoldLookup lookup = ledger.holdStatus(op.holdOpId()).join();
        if (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND) {
            return Pay.good();
        }
        if (lookup == HoldLookup.HELD) {
            Pay cap = ledger.captureHold(opUuid, step, op.holdOpId()).join();
            if (cap.ok()) {
                lookup = HoldLookup.COMMITTED;
            } else if (!cap.isRetryableUnknown()) {
                lookup = ledger.holdStatus(op.holdOpId()).join();
                if (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND) {
                    return Pay.good();
                }
            }
        }
        if (lookup == HoldLookup.COMMITTED) {
            long payoutMinor = parsePayoutMinor(op.payload());
            if (payoutMinor <= 0L) {
                return Pay.good();
            }
            return ledger.transfer(
                    opUuid, "rl-ppay", op.opponentUuid(), op.playerUuid(), payoutMinor, "lounge_roulette_partial")
                    .join();
        }
        return Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
    }

    private Pay retryBlackjackPartialSettle(PendingOpRecord op, UUID baseOpUuid, String fallbackStep) {
        record HoldSpec(UUID opUuid, String step, String holdOpId, long stakeMinor) {}
        List<HoldSpec> specs = new ArrayList<>();
        String holdsRaw = parsePayloadField(op.payload(), "holds=");
        if (holdsRaw != null && !holdsRaw.isBlank()) {
            for (String entry : holdsRaw.split(";")) {
                String trimmed = entry.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] f = trimmed.split(",", -1);
                if (f.length >= 4 && !f[2].isBlank()) {
                    UUID hOpUuid = parseUuidOrFallback(f[0].trim(), baseOpUuid);
                    String hStep = f[1].trim().isEmpty() ? fallbackStep : f[1].trim();
                    String hId = f[2].trim();
                    long hStake = 0L;
                    try {
                        hStake = Math.max(0L, Long.parseLong(f[3].trim()));
                    } catch (NumberFormatException ignored) {
                    }
                    specs.add(new HoldSpec(hOpUuid, hStep, hId, hStake));
                }
            }
        } else if (!op.holdOpId().isBlank()) {
            specs.add(new HoldSpec(baseOpUuid, fallbackStep, op.holdOpId(), Math.max(0L, op.amountMinor())));
        }

        if (specs.isEmpty()) {
            return Pay.good();
        }

        long capturedMinor = 0L;
        long specTotalStake = 0L;
        boolean anyPending = false;
        for (HoldSpec hs : specs) {
            specTotalStake = Math.addExact(specTotalStake, hs.stakeMinor());
            HoldLookup lookup = ledger.holdStatus(hs.holdOpId()).join();
            if (lookup == HoldLookup.HELD) {
                Pay cap = ledger.captureHold(hs.opUuid(), hs.step(), hs.holdOpId()).join();
                if (cap.ok()) {
                    lookup = HoldLookup.COMMITTED;
                } else if (!cap.isRetryableUnknown()) {
                    lookup = ledger.holdStatus(hs.holdOpId()).join();
                } else {
                    lookup = HoldLookup.UNKNOWN;
                }
            }
            if (lookup == HoldLookup.COMMITTED) {
                capturedMinor = Math.addExact(capturedMinor, hs.stakeMinor());
            } else if (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND) {
                // Terminal unrecovered hold; do not credit unrecovered funds from treasury.
            } else {
                anyPending = true;
            }
        }

        if (anyPending) {
            return Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        }

        long payoutMinor = parsePayoutMinor(op.payload());
        long totalStakeMinor = parseLongField(op.payload(), "stake=", Math.max(op.amountMinor(), specTotalStake));
        long netLossMinor = Math.max(0L, totalStakeMinor - payoutMinor);
        long safePayoutMinor = Math.max(0L, capturedMinor - netLossMinor);
        if (safePayoutMinor <= 0L) {
            return Pay.good();
        }
        String reason = parseReason(op.payload(), "lounge_blackjack_partial");
        String payStep = parsePayloadField(op.payload(), "paystep=");
        if (payStep == null || payStep.isBlank()) {
            payStep = "bj-ppay";
        }
        return ledger.transfer(
                baseOpUuid, payStep, op.opponentUuid(), op.playerUuid(), safePayoutMinor, reason)
                .join();
    }

    public static String parseReason(String payload, String defaultReason) {
        String val = parsePayloadField(payload, "reason=");
        return (val == null || val.isBlank()) ? defaultReason : val;
    }

    public static List<String> parseTrackedHoldIds(PendingOpRecord op) {
        List<String> ids = new ArrayList<>();
        if (op == null) {
            return ids;
        }
        if (op.holdOpId() != null && !op.holdOpId().isBlank()) {
            ids.add(op.holdOpId());
        }
        String holdsRaw = parsePayloadField(op.payload(), "holds=");
        if (holdsRaw != null && !holdsRaw.isBlank()) {
            for (String entry : holdsRaw.split(";")) {
                String[] f = entry.trim().split(",", -1);
                if (f.length >= 3 && !f[2].isBlank()) {
                    ids.add(f[2].trim());
                }
            }
        }
        return ids;
    }

    private static String parsePayloadField(String payload, String prefix) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        for (String part : payload.split("\\|")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static long parseLongField(String payload, String prefix, long fallback) {
        String raw = parsePayloadField(payload, prefix);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0L, Long.parseLong(raw));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public static long parsePayoutMinor(String payload) {
        if (payload == null || payload.isBlank()) {
            return 0L;
        }
        for (String part : payload.split("\\|")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("payout=")) {
                try {
                    return Math.max(0L, Long.parseLong(trimmed.substring("payout=".length()).trim()));
                } catch (NumberFormatException ex) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    private static String parseOpStep(PendingOpRecord op) {
        String[] parts = op.payload().split("\\|");
        return parts.length > 1 && !parts[1].isBlank() && !parts[1].startsWith("payout=") ? parts[1] : "retry";
    }

    private static String resolveGroupTransferCapStep(String holdStep) {
        if (holdStep.startsWith("grp-pay-")) {
            return "grp-cap-" + holdStep.substring("grp-pay-".length());
        }
        return holdStep + "-cap";
    }

    private static UUID parseUuidOrFallback(String raw, UUID fallback) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
