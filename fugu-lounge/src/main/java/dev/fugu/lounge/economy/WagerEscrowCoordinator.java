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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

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

    private final Ledger ledger;
    private final LoungeDatabase db;
    private final Map<UUID, EscrowSession> activeEscrows = new ConcurrentHashMap<>();
    private final Map<UUID, GroupEscrowSession> activeGroupEscrows = new ConcurrentHashMap<>();
    private final Set<UUID> settlingPlayers = ConcurrentHashMap.newKeySet();

    public WagerEscrowCoordinator(Ledger ledger, LoungeDatabase db) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.db = Objects.requireNonNull(db, "db");
    }

    public int activeCount() {
        return activeEscrows.size() + activeGroupEscrows.size();
    }

    public boolean hasActiveEscrow(UUID matchId) {
        return matchId != null && (activeEscrows.containsKey(matchId) || activeGroupEscrows.containsKey(matchId));
    }

    public boolean isSettling(UUID playerUuid) {
        return playerUuid != null && settlingPlayers.contains(playerUuid);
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
        if (settlingPlayers.contains(playerA)) {
            return CompletableFuture.completedFuture(
                    LockResult.failure(playerA, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
        }
        if (settlingPlayers.contains(playerB)) {
            return CompletableFuture.completedFuture(
                    LockResult.failure(playerB, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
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

        CompletableFuture<Boolean> capFuture = withSettlingPlayer(loser, () -> ledger.captureHold(matchId, "cap-loser", loserHoldId)
                .thenApply(cap -> {
                    if (cap.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId, "cap-loser", PendingOpKind.CAPTURE_HOLD, loser, winner, stake, loserHoldId, nowMs);
                    return true;
                }));

        CompletableFuture<Boolean> relFuture = withSettlingPlayer(winner, () -> ledger.releaseHold(matchId, "rel-winner", winnerHoldId)
                .thenApply(rel -> {
                    if (rel.ok()) {
                        return false;
                    }
                    persistPendingOp(
                            matchId, "rel-winner", PendingOpKind.RELEASE_HOLD, winner, loser, stake, winnerHoldId, nowMs);
                    return true;
                }));

        return capFuture.thenCombine(relFuture, (capQueued, relQueued) -> {
            boolean queued = capQueued || relQueued;
            return new SettleResult(!queued, queued);
        });
    }

    public CompletableFuture<LockResult> lockGroup(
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
            if (settlingPlayers.contains(p)) {
                return CompletableFuture.completedFuture(
                        LockResult.failure(p, Pay.bad(FuguErrorCode.PREFLIGHT_FAILED), true));
            }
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
        UUID recipient = players.get((index + 1) % players.size());
        return ledger.holdFunds(matchId, "grp-hold-" + index, player, recipient, stakeMinor)
                .thenCompose(pay -> {
                    if (pay.ok()) {
                        lockedHolds.put(player, pay.operationId());
                        return lockGroupStep(matchId, players, index + 1, stakeMinor, lockedHolds, nowMs);
                    }
                    return rollbackGroupHolds(matchId, players, index, stakeMinor, lockedHolds, nowMs)
                            .thenApply(clean -> LockResult.failure(player, pay, clean));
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
            UUID recipient = players.get((i + 1) % players.size());
            String holdId = lockedHolds.get(player);
            String step = "grp-rb-" + i;
            futures.add(ledger.releaseHold(matchId, step, holdId).thenApply(rel -> {
                if (rel.ok()) {
                    return true;
                }
                persistPendingOp(matchId, step, PendingOpKind.RELEASE_HOLD, player, recipient, stakeMinor, holdId, nowMs);
                return false;
            }));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> {
                    for (CompletableFuture<Boolean> f : futures) {
                        if (!f.join()) {
                            return false;
                        }
                    }
                    return true;
                });
    }

    public CompletableFuture<SettleResult> settleMultiPlayerPayouts(
            UUID matchId, Map<UUID, Long> finalPayoutsMinor, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        Objects.requireNonNull(finalPayoutsMinor, "finalPayoutsMinor");
        GroupEscrowSession session = activeGroupEscrows.get(matchId);
        if (session == null) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        List<UUID> players = session.players();
        long stake = session.stakeMinorPerPlayer();
        if (finalPayoutsMinor.size() != players.size()) {
            throw new IllegalArgumentException("finalPayoutsMinor must cover all escrow players");
        }
        long totalPool = Math.multiplyExact((long) players.size(), stake);
        long payoutSum = 0L;
        for (UUID p : players) {
            Long payout = finalPayoutsMinor.get(p);
            if (payout == null || payout < 0L) {
                throw new IllegalArgumentException("Missing or negative payout for player " + p);
            }
            payoutSum = Math.addExact(payoutSum, payout);
        }
        if (payoutSum != totalPool) {
            throw new IllegalArgumentException(
                    "Zero-sum violation: payout sum " + payoutSum + " != pool " + totalPool);
        }

        activeGroupEscrows.remove(matchId, session);
        if (stake <= 0L) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }

        // Fast path: 2 players, winner-take-all (initial holds already point to the opponent)
        if (players.size() == 2) {
            UUID p0 = players.get(0);
            UUID p1 = players.get(1);
            long pay0 = finalPayoutsMinor.get(p0);
            long pay1 = finalPayoutsMinor.get(p1);
            if ((pay0 == totalPool && pay1 == 0L) || (pay1 == totalPool && pay0 == 0L)) {
                UUID winner = pay0 == totalPool ? p0 : p1;
                UUID loser = pay0 == totalPool ? p1 : p0;
                String winnerHold = session.holdIdsByPlayer().get(winner);
                String loserHold = session.holdIdsByPlayer().get(loser);
                CompletableFuture<Boolean> capFuture = withSettlingPlayer(loser, () -> ledger.captureHold(matchId, "grp-cap-loser", loserHold)
                        .thenApply(cap -> {
                            if (cap.ok()) {
                                return false;
                            }
                            persistPendingOp(matchId, "grp-cap-loser", PendingOpKind.CAPTURE_HOLD,
                                    loser, winner, stake, loserHold, nowMs);
                            return true;
                        }));
                CompletableFuture<Boolean> relFuture = withSettlingPlayer(winner, () -> ledger.releaseHold(matchId, "grp-rel-winner", winnerHold)
                        .thenApply(rel -> {
                            if (rel.ok()) {
                                return false;
                            }
                            persistPendingOp(matchId, "grp-rel-winner", PendingOpKind.RELEASE_HOLD,
                                    winner, loser, stake, winnerHold, nowMs);
                            return true;
                        }));
                return capFuture.thenCombine(relFuture, (cq, rq) -> {
                    boolean queued = cq || rq;
                    return new SettleResult(!queued, queued);
                });
            }
        }

        record GainEntry(UUID player, long remainingGain) {}
        record LoserSettlement(
                UUID loser,
                String loserHold,
                String relStep,
                UUID origTo,
                List<Map.Entry<UUID, Long>> transfers,
                int seqBase) {}

        List<GainEntry> winners = new ArrayList<>();
        for (int i = 0; i < players.size(); i++) {
            UUID p = players.get(i);
            long payout = finalPayoutsMinor.get(p);
            if (payout > stake) {
                winners.add(new GainEntry(p, payout - stake));
            }
        }

        long[] remainingGains = new long[winners.size()];
        for (int w = 0; w < winners.size(); w++) {
            remainingGains[w] = winners.get(w).remainingGain();
        }

        List<LoserSettlement> loserSettlements = new ArrayList<>();
        int transferSeq = 0;
        int winnerCursor = 0;
        for (int i = 0; i < players.size(); i++) {
            UUID loser = players.get(i);
            long payout = finalPayoutsMinor.get(loser);
            if (payout >= stake) {
                continue;
            }
            long netLoss = stake - payout;
            String loserHold = session.holdIdsByPlayer().get(loser);
            String relStep = "grp-rel-l-" + i;
            UUID origTo = players.get((i + 1) % players.size());

            List<Map.Entry<UUID, Long>> transfers = new ArrayList<>();
            long leftToPay = netLoss;
            while (leftToPay > 0L && winnerCursor < winners.size()) {
                long avail = remainingGains[winnerCursor];
                if (avail <= 0L) {
                    winnerCursor++;
                    continue;
                }
                long slice = Math.min(leftToPay, avail);
                transfers.add(Map.entry(winners.get(winnerCursor).player(), slice));
                remainingGains[winnerCursor] -= slice;
                leftToPay -= slice;
                if (remainingGains[winnerCursor] == 0L) {
                    winnerCursor++;
                }
            }

            loserSettlements.add(new LoserSettlement(
                    loser, loserHold, relStep, origTo, List.copyOf(transfers), transferSeq));
            transferSeq += transfers.size();
        }

        // Persist all planned (loser -> winner, amount) transfers durably BEFORE releasing any loser hold
        for (LoserSettlement ls : loserSettlements) {
            for (int idx = 0; idx < ls.transfers().size(); idx++) {
                Map.Entry<UUID, Long> slice = ls.transfers().get(idx);
                String holdStep = "grp-pay-" + (ls.seqBase() + idx);
                persistPendingOp(
                        matchId,
                        holdStep,
                        PendingOpKind.GROUP_TRANSFER,
                        ls.loser(),
                        slice.getKey(),
                        slice.getValue(),
                        "",
                        nowMs);
            }
        }

        List<CompletableFuture<Boolean>> stepFutures = new ArrayList<>();

        // Release all non-losing initial holds (breakeven or net winner)
        for (int i = 0; i < players.size(); i++) {
            UUID p = players.get(i);
            long payout = finalPayoutsMinor.get(p);
            if (payout >= stake) {
                String holdId = session.holdIdsByPlayer().get(p);
                String step = "grp-rel-" + i;
                UUID recipient = players.get((i + 1) % players.size());
                stepFutures.add(withSettlingPlayer(p, () -> ledger.releaseHold(matchId, step, holdId).thenApply(rel -> {
                    if (rel.ok()) {
                        return false;
                    }
                    persistPendingOp(matchId, step, PendingOpKind.RELEASE_HOLD, p, recipient, stake, holdId, nowMs);
                    return true;
                })));
            }
        }

        // For each net loser: release their initial hold, then create & capture exact P2P transfer holds to net winners
        for (LoserSettlement ls : loserSettlements) {
            UUID loser = ls.loser();
            CompletableFuture<Boolean> loserChain = withSettlingPlayer(
                    loser,
                    () -> ledger.releaseHold(matchId, ls.relStep(), ls.loserHold()).thenCompose(rel -> {
                        if (!rel.ok()) {
                            persistPendingOp(
                                    matchId,
                                    ls.relStep(),
                                    PendingOpKind.RELEASE_HOLD,
                                    loser,
                                    ls.origTo(),
                                    stake,
                                    ls.loserHold(),
                                    nowMs);
                            return CompletableFuture.completedFuture(true);
                        }
                        return executeLoserTransfers(
                                matchId, loser, ls.transfers(), ls.seqBase(), 0, false, nowMs);
                    }));
            stepFutures.add(loserChain);
        }

        return CompletableFuture.allOf(stepFutures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> {
                    boolean anyQueued = false;
                    for (CompletableFuture<Boolean> f : stepFutures) {
                        if (f.join()) {
                            anyQueued = true;
                        }
                    }
                    return new SettleResult(!anyQueued, anyQueued);
                });
    }

    private CompletableFuture<Boolean> executeLoserTransfers(
            UUID matchId,
            UUID loser,
            List<Map.Entry<UUID, Long>> transfers,
            int seqBase,
            int idx,
            boolean anyQueued,
            long nowMs) {
        if (idx >= transfers.size()) {
            return CompletableFuture.completedFuture(anyQueued);
        }
        Map.Entry<UUID, Long> slice = transfers.get(idx);
        UUID winner = slice.getKey();
        long amount = slice.getValue();
        int seq = seqBase + idx;
        String holdStep = "grp-pay-" + seq;
        String capStep = "grp-cap-" + seq;
        String transferOpId = matchId + ":" + holdStep;
        return ledger.holdFunds(matchId, holdStep, loser, winner, amount)
                .thenCompose(holdPay -> {
                    if (!holdPay.ok()) {
                        return executeLoserTransfers(matchId, loser, transfers, seqBase, idx + 1, true, nowMs);
                    }
                    String holdId = holdPay.operationId();
                    return ledger.captureHold(matchId, capStep, holdId)
                            .thenCompose(cap -> {
                                boolean nextQueued = anyQueued;
                                if (cap.ok()) {
                                    deletePendingOpQuietly(transferOpId);
                                } else {
                                    boolean persisted = persistPendingOp(
                                            matchId, capStep, PendingOpKind.CAPTURE_HOLD, loser, winner, amount, holdId, nowMs);
                                    if (persisted) {
                                        deletePendingOpQuietly(transferOpId);
                                    }
                                    nextQueued = true;
                                }
                                return executeLoserTransfers(matchId, loser, transfers, seqBase, idx + 1, nextQueued, nowMs);
                            });
                });
    }

    public CompletableFuture<SettleResult> cancelAndReleaseGroup(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        GroupEscrowSession session = activeGroupEscrows.remove(matchId);
        if (session == null || session.stakeMinorPerPlayer() <= 0L) {
            return CompletableFuture.completedFuture(new SettleResult(true, false));
        }
        List<UUID> players = session.players();
        long stake = session.stakeMinorPerPlayer();
        List<CompletableFuture<Boolean>> futures = new ArrayList<>(players.size());
        for (int i = 0; i < players.size(); i++) {
            UUID p = players.get(i);
            UUID recipient = players.get((i + 1) % players.size());
            String holdId = session.holdIdsByPlayer().get(p);
            String step = "grp-cancel-" + i;
            futures.add(ledger.releaseHold(matchId, step, holdId).thenApply(rel -> {
                if (rel.ok()) {
                    return false;
                }
                persistPendingOp(matchId, step, PendingOpKind.RELEASE_HOLD, p, recipient, stake, holdId, nowMs);
                return true;
            }));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> {
                    boolean queued = false;
                    for (CompletableFuture<Boolean> f : futures) {
                        if (f.join()) {
                            queued = true;
                        }
                    }
                    return new SettleResult(!queued, queued);
                });
    }

    public CompletableFuture<SettleResult> cancelAndReleaseBoth(UUID matchId, long nowMs) {
        Objects.requireNonNull(matchId, "matchId");
        EscrowSession session = activeEscrows.remove(matchId);
        if (session == null) {
            return cancelAndReleaseGroup(matchId, nowMs);
        }
        if (session.stakeMinor() <= 0L) {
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
        List<UUID> twoIds = new ArrayList<>(activeEscrows.keySet());
        List<UUID> grpIds = new ArrayList<>(activeGroupEscrows.keySet());
        List<CompletableFuture<?>> futures = new ArrayList<>(twoIds.size() + grpIds.size());
        for (UUID id : twoIds) {
            futures.add(cancelAndReleaseBoth(id, nowMs));
        }
        for (UUID id : grpIds) {
            futures.add(cancelAndReleaseGroup(id, nowMs));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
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
            boolean added = settlingPlayers.add(op.playerUuid());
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
                if (added) {
                    settlingPlayers.remove(op.playerUuid());
                }
            }
        }
        return resolved;
    }

    private <T> CompletableFuture<T> withSettlingPlayer(
            UUID player, Supplier<CompletableFuture<T>> action) {
        boolean added = settlingPlayers.add(player);
        try {
            return action.get().whenComplete((res, err) -> {
                if (added) {
                    settlingPlayers.remove(player);
                }
            });
        } catch (RuntimeException | Error ex) {
            if (added) {
                settlingPlayers.remove(player);
            }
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
