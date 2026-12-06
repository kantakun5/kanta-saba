package dev.fugu.lounge.economy;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure P2P wager escrow coordinator with zero SOURCE issuance.
 * Uses symmetric holds ({@code hold-a}, {@code hold-b}) and settles via
 * {@code captureHold(loser)} + {@code releaseHold(winner)}.
 */
public final class WagerEscrowCoordinator {
    public record EscrowSession(
            UUID matchId,
            UUID playerA,
            UUID playerB,
            long stakeMinor,
            String holdAOpId,
            String holdBOpId) {}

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

    private final Ledger ledger;
    private final LoungeDatabase db;
    private final Map<UUID, EscrowSession> activeEscrows = new ConcurrentHashMap<>();

    public WagerEscrowCoordinator(Ledger ledger, LoungeDatabase db) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.db = Objects.requireNonNull(db, "db");
    }

    public int activeCount() {
        return activeEscrows.size();
    }

    public boolean hasActiveEscrow(UUID matchId) {
        return matchId != null && activeEscrows.containsKey(matchId);
    }

    public CompletableFuture<LockResult> lockBoth(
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
        if (stakeMinor == 0L) {
            activeEscrows.put(matchId, new EscrowSession(matchId, playerA, playerB, 0L, "", ""));
            return CompletableFuture.completedFuture(LockResult.success());
        }

        return ledger.holdFunds(matchId, "hold-a", playerA, playerB, stakeMinor)
                .thenCompose(payA -> {
                    if (!payA.ok()) {
                        return CompletableFuture.completedFuture(LockResult.failure(playerA, payA, true));
                    }
                    String holdA = payA.operationId();
                    return ledger.holdFunds(matchId, "hold-b", playerB, playerA, stakeMinor)
                            .thenCompose(payB -> {
                                if (payB.ok()) {
                                    activeEscrows.put(
                                            matchId,
                                            new EscrowSession(
                                                    matchId, playerA, playerB, stakeMinor, holdA, payB.operationId()));
                                    return CompletableFuture.completedFuture(LockResult.success());
                                }
                                // Second hold failed -> release first hold immediately
                                return ledger.releaseHold(matchId, "rollback-a", holdA)
                                        .thenApply(rel -> {
                                            if (rel.ok()) {
                                                return LockResult.failure(playerB, payB, true);
                                            }
                                            persistPendingOp(
                                                    matchId,
                                                    "rollback-a",
                                                    PendingOpKind.RELEASE_HOLD,
                                                    playerA,
                                                    playerB,
                                                    stakeMinor,
                                                    holdA,
                                                    nowMs);
                                            return LockResult.failure(playerB, payB, false);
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

        boolean winnerIsA = winner.equals(session.playerA());
        boolean loserIsB = loser.equals(session.playerB());
        if (!((winnerIsA && loserIsB) || (winner.equals(session.playerB()) && loser.equals(session.playerA())))) {
            activeEscrows.put(matchId, session);
            throw new IllegalArgumentException("winner/loser do not match escrow participants");
        }

        String winnerHoldId = winnerIsA ? session.holdAOpId() : session.holdBOpId();
        String loserHoldId = winnerIsA ? session.holdBOpId() : session.holdAOpId();
        long stake = session.stakeMinor();

        CompletableFuture<Boolean> capFuture = ledger.captureHold(matchId, "cap-loser", loserHoldId)
                .thenApply(cap -> {
                    if (cap.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId, "cap-loser", PendingOpKind.CAPTURE_HOLD, loser, winner, stake, loserHoldId, nowMs);
                    return true;
                });

        CompletableFuture<Boolean> relFuture = ledger.releaseHold(matchId, "rel-winner", winnerHoldId)
                .thenApply(rel -> {
                    if (rel.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId, "rel-winner", PendingOpKind.RELEASE_HOLD, winner, loser, stake, winnerHoldId, nowMs);
                    return true;
                });

        return capFuture.thenCombine(relFuture, (capQueued, relQueued) -> {
            boolean queued = capQueued || relQueued;
            return new SettleResult(!queued, queued);
        });
    }

    public CompletableFuture<SettleResult> cancelAndReleaseBoth(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        EscrowSession session = activeEscrows.remove(matchId);
        if (session == null || session.stakeMinor() <= 0L) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        long stake = session.stakeMinor();

        CompletableFuture<Boolean> relAFuture = ledger.releaseHold(matchId, "cancel-a", session.holdAOpId())
                .thenApply(rel -> {
                    if (rel.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId,
                            "cancel-a",
                            PendingOpKind.RELEASE_HOLD,
                            session.playerA(),
                            session.playerB(),
                            stake,
                            session.holdAOpId(),
                            nowMs);
                    return true;
                });

        CompletableFuture<Boolean> relBFuture = ledger.releaseHold(matchId, "cancel-b", session.holdBOpId())
                .thenApply(rel -> {
                    if (rel.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId,
                            "cancel-b",
                            PendingOpKind.RELEASE_HOLD,
                            session.playerB(),
                            session.playerA(),
                            stake,
                            session.holdBOpId(),
                            nowMs);
                    return true;
                });

        return relAFuture.thenCombine(relBFuture, (qa, qb) -> {
            boolean queued = qa || qb;
            return new SettleResult(!queued, queued);
        });
    }

    /** Releases all active match escrows (called on plugin disable / server shutdown). */
    public CompletableFuture<Void> cancelAllActive(long nowMs) {
        List<UUID> ids = new ArrayList<>(activeEscrows.keySet());
        List<CompletableFuture<?>> futures = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            futures.add(cancelAndReleaseBoth(id, nowMs));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    /** Retries due persisted COMMIT_UNKNOWN / transient ops with exponential backoff. */
    public int retryPendingOps(long nowMs) throws IOException {
        List<PendingOpRecord> due = db.listDuePendingOps(nowMs);
        int resolved = 0;
        for (PendingOpRecord op : due) {
            String[] parts = op.payload().split("\\|", 2);
            UUID opMatchId = parseUuidOrFallback(parts.length > 0 ? parts[0] : "", op.playerUuid());
            String step = parts.length > 1 && !parts[1].isBlank() ? parts[1] : "retry";

            Pay pay = switch (op.kind()) {
                case CAPTURE_HOLD -> ledger.captureHold(opMatchId, step, op.holdOpId()).join();
                case RELEASE_HOLD -> ledger.releaseHold(opMatchId, step, op.holdOpId()).join();
                case SOURCE_REFUND -> ledger.sourceRefund(opMatchId, step, op.playerUuid(), op.amountMinor()).join();
            };

            if (pay.ok()) {
                db.deletePendingOp(op.opId());
                resolved++;
                continue;
            }

            if (!pay.isRetryableUnknown() && op.kind() != PendingOpKind.SOURCE_REFUND) {
                HoldLookup lookup = ledger.holdStatus(op.holdOpId()).join();
                boolean alreadyDone = (op.kind() == PendingOpKind.RELEASE_HOLD
                                && (lookup == HoldLookup.RELEASED || lookup == HoldLookup.NOT_FOUND))
                        || (op.kind() == PendingOpKind.CAPTURE_HOLD
                                && (lookup == HoldLookup.COMMITTED || lookup == HoldLookup.NOT_FOUND));
                if (alreadyDone) {
                    db.deletePendingOp(op.opId());
                    resolved++;
                    continue;
                }
            }

            int nextAttempts = op.attempts() + 1;
            long backoff = Math.min(300_000L, 1_000L << Math.min(8, nextAttempts));
            db.bumpPendingOpRetry(op.opId(), nextAttempts, nowMs + backoff);
        }
        return resolved;
    }

    private void persistPendingOp(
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
        } catch (IOException ignored) {
        }
    }

    private static UUID parseUuidOrFallback(String raw, UUID fallback) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
