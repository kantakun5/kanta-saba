package dev.fugu.minion;

import dev.fugu.api.life.AttributedActivityRequest;
import dev.fugu.api.life.AttributedActivityResult;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.skill.LifeSkillService;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Minion-action → life XP bridge (B-302 R4-F/R5-F/R8-F/R9-F/R10). Every 5-minute observation runs on
 * a single writer: {@code BASELINE_NO_GRANT}/{@code NO_GRANT} observations are journaled locally
 * (never sent to Life, no XP/quota change); grantable increments are first durably reserved
 * (eventId/operationId/parent/digest fixed), anchored PENDING, then sent via
 * {@code recordAttributedActivity} and confirmed only when {@code LifeActivityAcceptanceQuery}
 * proves the same content under the same attribution day. Unknown outcomes keep the reservation,
 * freeze the cursor and stop that player — never auto-released, never resent on another day or at
 * another size. Main/sub multipliers stay inside Life (never re-applied here).
 */
final class LifeXpService {

    static final String SOURCE_ID = "fugu_minions";
    static final int DAILY_BASE_CAP = 500;
    static final String ROUTE_GRANT = RestoreCoordinator.ROUTE_XP_GRANT;
    static final String ROUTE_NOGRANT = RestoreCoordinator.ROUTE_XP_NOGRANT;
    private static final String STORE = "life-xp-journal";

    record Observation(
            String individualId,
            long generation,
            UUID owner,
            String typeId,
            String actionKey,
            LifeSkillService.LifeJobKey job,
            long actionAmount,
            String dayKey,
            Instant observedAt) {}

    interface Ports {
        Logger logger();

        boolean featureEnabled();

        LifeSkillService lifeService();

        LifeActivityAcceptanceQuery acceptanceQuery();

        RestoreCoordinator.Gate restoreGate();

        long callTimeoutMillis();
    }

    private final Ports ports;
    private final LifeXpJournal journal;
    private final Map<String, LifeXpJournal.Cursor> cursors = new HashMap<>();
    private final Map<String, LifeXpJournal.Reservation> reservations = new HashMap<>();
    private final Set<UUID> stoppedPlayers = new HashSet<>();
    private final Set<String> baselinePendingIndividuals = new HashSet<>();
    private boolean journalBroken = true;
    // Bounded shared executor for blocking Life calls (never per-call executors, never the main thread).
    private final ExecutorService lifeCallExecutor =
            new ThreadPoolExecutor(
                    1,
                    2,
                    30L,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(8),
                    runnable -> {
                        Thread thread = new Thread(runnable, "b302-life-xp-call");
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy());

    LifeXpService(Ports ports, LifeXpJournal journal) {
        this.ports = ports;
        this.journal = journal;
    }

    synchronized void recover() {
        LifeXpJournal.Replay replay = journal.replay();
        cursors.clear();
        reservations.clear();
        stoppedPlayers.clear();
        baselinePendingIndividuals.clear();
        if (!replay.ok()) {
            journalBroken = true;
            ports.logger().warning("life-xp journal corrupt; XP linkage OFF: " + replay.errorOrNull());
            return;
        }
        journalBroken = false;
        cursors.putAll(replay.cursorsByIndividual());
        reservations.putAll(replay.reservationsByEvent());
        // Rebuild stopped set (held/quarantined reservations keep their player stopped).
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.state() == LifeXpJournal.ReservationState.HELD
                    || reservation.state() == LifeXpJournal.ReservationState.QUARANTINED) {
                stoppedPlayers.add(reservation.owner());
            }
        }
        completeConfirmedCursors();
        resolveAnchorOrphans();
        // PENDING reservations are reconciled before any new event (also blocks their individual).
        reconcileAllPending();
    }

    /** Crash-window completion: journal-CONFIRMED reservations whose CURSOR append never landed. */
    private void completeConfirmedCursors() {
        ArrayList<LifeXpJournal.Reservation> confirmed = new ArrayList<>();
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.state() == LifeXpJournal.ReservationState.CONFIRMED) {
                confirmed.add(reservation);
            }
        }
        confirmed.sort(java.util.Comparator.comparingLong(LifeXpJournal.Reservation::toAction));
        for (LifeXpJournal.Reservation reservation : confirmed) {
            LifeXpJournal.Cursor cursor = cursors.get(reservation.individualId());
            if (cursor != null && cursor.lastAction() >= reservation.toAction()) {
                continue;
            }
            LifeXpJournal.Cursor completed =
                    new LifeXpJournal.Cursor(
                            reservation.individualId(),
                            reservation.generation(),
                            reservation.owner(),
                            reservation.typeId(),
                            reservation.actionKey(),
                            reservation.dayKey(),
                            cursor == null ? "" : cursor.runEpoch(),
                            reservation.toAction(),
                            System.currentTimeMillis());
            try {
                journal.appendCursor(completed);
                cursors.put(completed.individualId(), completed);
                baselinePendingIndividuals.add(reservation.individualId());
            } catch (IOException ex) {
                ports.logger().warning("life-xp recovery cursor completion failed event=" + reservation.eventId());
            }
        }
    }

    /**
     * Resolves anchor PENDING orphans only when the journal side proves them durable.
     * NO_GRANT orphans require (a) the exact journal entry to exist and (b) the current journal
     * head to be at or beyond the anchor's confirmed high-water — otherwise the PENDING stays
     * unresolved and the restore gate keeps blocking (rollback evidence preserved).
     */
    private void resolveAnchorOrphans() {
        RestoreAnchor.Snapshot snapshot = ports.restoreGate().snapshot();
        if (snapshot == null || !snapshot.ok()) {
            return;
        }
        ChainedLedger ledger = journal.ledger();
        RestoreAnchor.Head anchorHead = snapshot.storeHeads().get(STORE);
        for (RestoreAnchor.Pending pending : snapshot.unresolvedByKey().values()) {
            if (ROUTE_NOGRANT.equals(pending.route())) {
                String[] parts = pending.opId().split(":");
                if (parts.length != 7) {
                    continue;
                }
                UUID owner;
                long from;
                long to;
                try {
                    owner = UUID.fromString(parts[1]);
                    from = Long.parseLong(parts[3]);
                    to = Long.parseLong(parts[4]);
                } catch (RuntimeException ex) {
                    continue;
                }
                String dayKey = parts[5];
                String type = parts[6];
                if (!journal.containsNoGrantEntry(owner, parts[2], from, to, dayKey, type)) {
                    continue; // Entry absent (crash before journal or rolled-back prefix): stay blocked.
                }
                if (anchorHead != null) {
                    if (ledger.headSeq() < anchorHead.seq()) {
                        continue; // Rolled-back journal: never lower the anchor high-water.
                    }
                    if (ledger.headSeq() == anchorHead.seq()
                            && !ledger.headHash().equals(anchorHead.hash())) {
                        continue;
                    }
                }
                ports.restoreGate()
                        .anchorConfirmed(
                                pending.opId(),
                                ROUTE_NOGRANT,
                                pending.digest(),
                                STORE,
                                ledger.headSeq(),
                                ledger.headHash(),
                                "recovery=orphan-resolved");
            } else if (ROUTE_GRANT.equals(pending.route())) {
                LifeXpJournal.Reservation reservation = reservations.get(pending.opId());
                if (reservation == null) {
                    continue;
                }
                switch (reservation.state()) {
                    case CONFIRMED, HELD, QUARANTINED, RELEASED -> ports.restoreGate()
                            .anchorConfirmed(
                                    pending.opId(),
                                    ROUTE_GRANT,
                                    reservation.evidenceDigest(),
                                    STORE,
                                    ledger.headSeq(),
                                    ledger.headHash(),
                                    "recovery=orphan-resolved;outcome=" + reservation.state());
                    default -> {}
                }
            }
        }
    }

    boolean enabled() {
        return ports.featureEnabled() && !journalBroken;
    }

    synchronized int usedBaseXp(UUID owner, String dayKey) {
        int used = 0;
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.owner().equals(owner)
                    && reservation.dayKey().equals(dayKey)
                    && reservation.state() != LifeXpJournal.ReservationState.RELEASED) {
                used += reservation.count();
            }
        }
        return used;
    }

    /**
     * Manual, authority-proof release of a HELD/QUARANTINED reservation: only when Life proves
     * non-acceptance (query NOT_FOUND) at release time. Frees the day frame, re-baselines the
     * individual and un-stops the player when no other held reservation remains. No auto-release.
     */
    synchronized boolean releaseReservation(String eventId, String reason) {
        LifeXpJournal.Reservation reservation = reservations.get(eventId);
        if (reservation == null
                || (reservation.state() != LifeXpJournal.ReservationState.HELD
                        && reservation.state() != LifeXpJournal.ReservationState.QUARANTINED)) {
            return false;
        }
        LifeActivityAcceptanceQuery.LookupResult lookup = queryAcceptance(reservation);
        if (lookup == null || lookup.status() != LifeActivityAcceptanceQuery.LookupStatus.NOT_FOUND) {
            ports.logger()
                    .warning("life-xp release refused (authority proof missing) event=" + eventId);
            return false;
        }
        try {
            journal.appendReservationState(eventId, LifeXpJournal.ReservationState.RELEASED, reason);
        } catch (IOException ex) {
            ports.logger().warning("life-xp release append failed event=" + eventId);
            return false;
        }
        reservations.put(eventId, withState(reservation, LifeXpJournal.ReservationState.RELEASED));
        markOwnerBaselinePending(reservation.owner());
        ports.restoreGate()
                .anchorConfirmed(
                        eventId,
                        ROUTE_GRANT,
                        reservation.evidenceDigest(),
                        STORE,
                        journal.ledger().headSeq(),
                        journal.ledger().headHash(),
                        "released=" + reason);
        refreshStopped(reservation.owner());
        return true;
    }

    private void refreshStopped(UUID owner) {
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.owner().equals(owner)
                    && (reservation.state() == LifeXpJournal.ReservationState.HELD
                            || reservation.state() == LifeXpJournal.ReservationState.QUARANTINED)) {
                stoppedPlayers.add(owner);
                return;
            }
        }
        stoppedPlayers.remove(owner);
    }

    synchronized boolean playerStopped(UUID owner) {
        return stoppedPlayers.contains(owner);
    }

    synchronized void processBatch(List<Observation> observations, String runEpoch) {
        if (!enabled() || observations == null || runEpoch == null) {
            return;
        }
        reconcileAllPending();
        for (Observation observation : observations) {
            try {
                processOne(observation, runEpoch);
            } catch (RuntimeException ex) {
                ports.logger().log(Level.WARNING, "life-xp observation failed", ex);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Reconciliation of PENDING reservations (same operation/content only)
    // ---------------------------------------------------------------------------------------------

    private void reconcileAllPending() {
        ArrayList<LifeXpJournal.Reservation> pending = new ArrayList<>();
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.state() == LifeXpJournal.ReservationState.PENDING) {
                pending.add(reservation);
            }
        }
        for (LifeXpJournal.Reservation reservation : pending) {
            reconcilePending(reservation);
        }
    }

    private void reconcilePending(LifeXpJournal.Reservation reservation) {
        LifeActivityAcceptanceQuery.LookupResult lookup = queryAcceptance(reservation);
        if (lookup != null && lookup.status() == LifeActivityAcceptanceQuery.LookupStatus.FOUND) {
            if (receiptMatches(reservation, lookup.receipt())) {
                confirmReservation(reservation, reservation.toAction(), true);
            } else {
                holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, "acceptance content mismatch");
            }
            return;
        }
        if (lookup != null && lookup.status() == LifeActivityAcceptanceQuery.LookupStatus.NOT_FOUND) {
            // Authority proves non-acceptance: resend the identical fixed operation once.
            if (ports.restoreGate().blockReasonExcluding(ROUTE_GRANT, reservation.eventId()).isPresent()) {
                stoppedPlayers.add(reservation.owner());
                return;
            }
            ports.restoreGate()
                    .anchorPending(
                            reservation.eventId(),
                            ROUTE_GRANT,
                            reservation.evidenceDigest(),
                            "life,fugu,anchor,restore-generation");
            AttributedActivityResult result = callLife(reservation);
            handleLifeResult(reservation, result, true, reservation.toAction());
            return;
        }
        stoppedPlayers.add(reservation.owner());
    }

    /** Acceptance lookup on the bounded shared executor with timeout (never on the caller thread unbounded). */
    private LifeActivityAcceptanceQuery.LookupResult queryAcceptance(LifeXpJournal.Reservation reservation) {
        LifeActivityAcceptanceQuery query;
        try {
            query = ports.acceptanceQuery();
        } catch (RuntimeException | LinkageError ex) {
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        }
        if (query == null) {
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        }
        Future<LifeActivityAcceptanceQuery.LookupResult> future;
        try {
            future = lifeCallExecutor.submit(() -> query.find(SOURCE_ID, reservation.operationId()));
        } catch (RejectedExecutionException ex) {
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        }
        try {
            var result = future.get(ports.callTimeoutMillis(), TimeUnit.MILLISECONDS);
            return result == null ? LifeActivityAcceptanceQuery.LookupResult.unavailable() : result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(false);
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        } catch (ExecutionException | TimeoutException ex) {
            future.cancel(false);
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        } catch (RuntimeException ex) {
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        }
    }

    /** Marks every cursor individual of {@code owner} for a BASELINE_NO_GRANT first observation. */
    private void markOwnerBaselinePending(UUID owner) {
        for (LifeXpJournal.Cursor cursor : cursors.values()) {
            if (cursor.owner().equals(owner)) {
                baselinePendingIndividuals.add(cursor.individualId());
            }
        }
    }

    /** Ops invocation point for {@link #releaseReservation} on a caller-supplied (off-main) executor. */
    java.util.concurrent.CompletableFuture<Boolean> releaseReservationAsync(
            String eventId, String reason, java.util.concurrent.Executor executor) {
        return java.util.concurrent.CompletableFuture.supplyAsync(
                () -> releaseReservation(eventId, reason), executor);
    }

    synchronized void shutdown() {
        lifeCallExecutor.shutdownNow();
    }

    private boolean receiptMatches(
            LifeXpJournal.Reservation reservation, LifeActivityAcceptanceQuery.AcceptanceReceipt receipt) {
        if (receipt == null
                || !SOURCE_ID.equals(receipt.sourceId())
                || !reservation.operationId().equals(receipt.operationId())
                || !reservation.parentCanonical().equals(receipt.canonicalParentId())
                || !reservation.owner().equals(receipt.playerId())
                || reservation.job() != receipt.job()
                || !reservation.actionKey().equals(receipt.actionKey())
                || receipt.count() != reservation.count()
                || !reservation.evidenceDigest().equals(receipt.evidenceDigest())
                || !reservation.dayKey().equals(receipt.acceptedDayKey())
                || !"ACTIVE".equals(receipt.parentStatus())) {
            return false;
        }
        LifeSkillService.BranchOutcome jobXp =
                receipt.branchOutcomes().get(LifeSkillService.RewardBranch.JOB_XP);
        return jobXp != null && jobXp.state() == LifeSkillService.BranchState.COMPLETED;
    }

    // ---------------------------------------------------------------------------------------------
    // One observation
    // ---------------------------------------------------------------------------------------------

    private void processOne(Observation obs, String runEpoch) {
        if (obs.actionKey() == null || obs.job() == null || obs.individualId() == null || obs.owner() == null) {
            return; // collector/seller/unknown: no XP path at all.
        }
        if (stoppedPlayers.contains(obs.owner())) {
            return; // Frozen: neither cursor nor reservation moves.
        }
        LifeXpJournal.Cursor cursor = cursors.get(obs.individualId());
        if (hasUnresolvedOverlap(obs, cursor)) {
            return; // Frozen by an unresolved reservation on this individual.
        }
        long observedMs = obs.observedAt() == null ? System.currentTimeMillis() : obs.observedAt().toEpochMilli();
        LifeXpJournal.Cursor after =
                new LifeXpJournal.Cursor(
                        obs.individualId(),
                        obs.generation(),
                        obs.owner(),
                        obs.typeId(),
                        obs.actionKey(),
                        obs.dayKey(),
                        runEpoch,
                        obs.actionAmount(),
                        observedMs);
        boolean baseline =
                cursor == null
                        || baselinePendingIndividuals.contains(obs.individualId())
                        || !runEpoch.equals(cursor.runEpoch())
                        || cursor.generation() != obs.generation()
                        || !cursor.owner().equals(obs.owner())
                        || !cursor.typeId().equals(obs.typeId())
                        || !cursor.actionKey().equals(obs.actionKey())
                        || !cursor.dayKey().equals(obs.dayKey())
                        || obs.actionAmount() < cursor.lastAction();
        if (baseline) {
            long from = cursor == null ? obs.actionAmount() : cursor.lastAction();
            if (!appendNoGrantInternal("BASELINE_NO_GRANT", obs, after, from, obs.actionAmount(), null, true)) {
                return;
            }
            baselinePendingIndividuals.remove(obs.individualId());
            return;
        }
        long delta = obs.actionAmount() - cursor.lastAction();
        if (delta == 0L) {
            appendNoGrantInternal("NO_GRANT", obs, after, cursor.lastAction(), obs.actionAmount(), "ZERO_DELTA", false);
            return;
        }
        int remaining = DAILY_BASE_CAP - usedBaseXp(obs.owner(), obs.dayKey());
        if (remaining <= 0) {
            appendNoGrantInternal("NO_GRANT", obs, after, cursor.lastAction(), obs.actionAmount(), "CAP_FULL", true);
            return;
        }
        int count = (int) Math.min(delta, remaining);
        long grantTo = cursor.lastAction() + count;
        if (count < delta) {
            // Excess is discarded first (NO_GRANT), but the cursor does not advance until grant confirms.
            LifeXpJournal.Cursor excessCursor =
                    new LifeXpJournal.Cursor(
                            obs.individualId(),
                            obs.generation(),
                            obs.owner(),
                            obs.typeId(),
                            obs.actionKey(),
                            obs.dayKey(),
                            runEpoch,
                            cursor.lastAction(),
                            observedMs);
            if (!appendNoGrantInternal("NO_GRANT", obs, excessCursor, grantTo, obs.actionAmount(), "CAP_EXCESS", false)) {
                return;
            }
        }
        grant(obs, cursor, after, count, grantTo);
    }

    private boolean hasUnresolvedOverlap(Observation obs, LifeXpJournal.Cursor cursor) {
        long from = cursor == null ? obs.actionAmount() : cursor.lastAction();
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (!reservation.individualId().equals(obs.individualId())) {
                continue;
            }
            if (reservation.state() == LifeXpJournal.ReservationState.PENDING
                    || reservation.state() == LifeXpJournal.ReservationState.HELD
                    || reservation.state() == LifeXpJournal.ReservationState.QUARANTINED) {
                if (reservation.toAction() > from || reservation.fromAction() < obs.actionAmount()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Appends a BASELINE/NO_GRANT entry: restore gate first, then journal (durable truth), then the
     * anchor pair. The in-memory cursor follows the journal; the return value reports anchor success.
     */
    private boolean appendNoGrantInternal(
            String type, Observation obs, LifeXpJournal.Cursor cursorAfter, long from, long to, String reason, boolean advanceCursor) {
        String opId =
                "xp-nogrant:"
                        + obs.owner()
                        + ":"
                        + obs.individualId()
                        + ":"
                        + from
                        + ":"
                        + to
                        + ":"
                        + obs.dayKey()
                        + ":"
                        + type;
        String digest = Hashes.sha256Hex("xp-nogrant|" + opId);
        var blocked = ports.restoreGate().blockReasonExcluding(ROUTE_NOGRANT, opId);
        if (blocked.isPresent()) {
            ports.logger().warning("life-xp " + type + " blocked by restore gate: " + blocked.get());
            return false;
        }
        if (!ports.restoreGate().anchorPending(opId, ROUTE_NOGRANT, digest, "fugu,anchor,restore-generation")) {
            // Anchor unavailable: freeze (no journal write, cursor does not move, same opId retries later).
            ports.logger().warning("life-xp anchor PENDING failed for " + type + " individual=" + obs.individualId());
            stoppedPlayers.add(obs.owner());
            return false;
        }
        try {
            if ("BASELINE_NO_GRANT".equals(type)) {
                journal.appendBaseline(cursorAfter, from, to);
            } else {
                journal.appendNoGrant(
                        advanceCursor ? cursorAfter : cursorWithLast(cursorAfter, Math.max(from, cursorAfter.lastAction())),
                        from,
                        to,
                        advanceCursor ? reason : (reason == null ? "CAP_EXCESS" : reason));
            }
        } catch (IOException ex) {
            ports.logger().warning("life-xp journal append failed for " + type + " individual=" + obs.individualId());
            return false;
        }
        ChainedLedger ledger = journal.ledger();
        boolean anchored =
                ports.restoreGate()
                        .anchorConfirmed(
                                opId,
                                ROUTE_NOGRANT,
                                digest,
                                STORE,
                                ledger.headSeq(),
                                ledger.headHash(),
                                "restoreGen=" + ledger.restoreGenerationId());
        if (!anchored) {
            // Journal entry is durable but the anchor pair did not close: freeze in-memory cursor
            // (recover() resolves the orphan); never advance optimistically past the anchor.
            ports.logger().warning("life-xp anchor CONFIRMED failed for " + type + " individual=" + obs.individualId());
            stoppedPlayers.add(obs.owner());
            return false;
        }
        if (advanceCursor || "BASELINE_NO_GRANT".equals(type)) {
            cursors.put(cursorAfter.individualId(), cursorAfter);
        } else {
            // CAP_EXCESS / ZERO_DELTA: cursor stays (observed timestamp refresh only, lastAction unchanged).
            LifeXpJournal.Cursor previous = cursors.get(cursorAfter.individualId());
            if (previous != null) {
                cursors.put(
                        cursorAfter.individualId(),
                        new LifeXpJournal.Cursor(
                                previous.individualId(),
                                previous.generation(),
                                previous.owner(),
                                previous.typeId(),
                                previous.actionKey(),
                                cursorAfter.dayKey(),
                                cursorAfter.runEpoch(),
                                previous.lastAction(),
                                cursorAfter.lastObservedAtMs()));
            }
        }
        return anchored;
    }

    private LifeXpJournal.Cursor cursorWithLast(LifeXpJournal.Cursor cursor, long lastAction) {
        return new LifeXpJournal.Cursor(
                cursor.individualId(),
                cursor.generation(),
                cursor.owner(),
                cursor.typeId(),
                cursor.actionKey(),
                cursor.dayKey(),
                cursor.runEpoch(),
                lastAction,
                cursor.lastObservedAtMs());
    }

    // ---------------------------------------------------------------------------------------------
    // Grant path
    // ---------------------------------------------------------------------------------------------

    private void grant(
            Observation obs, LifeXpJournal.Cursor cursor, LifeXpJournal.Cursor after, int count, long grantTo) {
        String eventId = eventIdFor(obs, cursor.lastAction(), grantTo, count);
        String operationId = "minion-xp-" + eventId;
        String parentCanonical =
                new LifeSkillService.CanonicalParentId(
                                "minion",
                                "xp",
                                List.of(
                                        obs.owner().toString(),
                                        obs.individualId() + "_" + obs.generation(),
                                        eventId.substring(0, 32)))
                        .canonicalString();
        String digest =
                Hashes.sha256Hex(
                        "minion-xp-evidence:v1|"
                                + obs.owner()
                                + "|"
                                + obs.individualId()
                                + "|"
                                + obs.generation()
                                + "|"
                                + obs.typeId()
                                + "|"
                                + cursor.lastAction()
                                + "|"
                                + grantTo
                                + "|"
                                + count
                                + "|"
                                + obs.dayKey()
                                + "|"
                                + obs.actionKey()
                                + "|"
                                + obs.job().name()
                                + "|1");
        // Restore gate before any new reservation: a rolled-back journal must never mint a
        // different count/parent for an already-confirmed range.
        var blocked = ports.restoreGate().blockReasonExcluding(ROUTE_GRANT, eventId);
        if (blocked.isPresent()) {
            ports.logger().warning("life-xp grant blocked by restore gate: " + blocked.get());
            return;
        }
        LifeXpJournal.Reservation reservation =
                new LifeXpJournal.Reservation(
                        eventId,
                        operationId,
                        parentCanonical,
                        obs.owner(),
                        obs.individualId(),
                        obs.generation(),
                        obs.typeId(),
                        obs.job(),
                        obs.actionKey(),
                        cursor.lastAction(),
                        grantTo,
                        count,
                        digest,
                        obs.dayKey(),
                        LifeXpJournal.ReservationState.PENDING);
        if (reservations.containsKey(eventId)) {
            // Identical fixed operation already durable: reuse it, never create a variant.
            reservation = reservations.get(eventId);
        } else {
            try {
                journal.appendReservation(reservation);
            } catch (IOException ex) {
                ports.logger().warning("life-xp reservation append failed; not sending event=" + eventId);
                stoppedPlayers.add(obs.owner());
                return;
            }
            reservations.put(eventId, reservation);
        }
        if (!ports.restoreGate()
                .anchorPending(eventId, ROUTE_GRANT, digest, "life,fugu,anchor,restore-generation")) {
            holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, "anchor pending failed");
            return;
        }
        AttributedActivityResult result = callLife(reservation);
        handleLifeResult(reservation, result, false, obs.actionAmount());
    }

    static String eventIdFor(Observation obs, long fromAction, long toAction, int count) {
        return Hashes.sha256Hex(
                "minion-xp:v1|"
                        + obs.owner()
                        + "|"
                        + obs.individualId()
                        + "|"
                        + obs.generation()
                        + "|"
                        + obs.typeId()
                        + "|"
                        + fromAction
                        + "|"
                        + toAction
                        + "|"
                        + count
                        + "|"
                        + obs.dayKey()
                        + "|"
                        + obs.actionKey()
                        + "|"
                        + obs.job().name());
    }

    private AttributedActivityRequest attributedRequestOf(LifeXpJournal.Reservation reservation) {
        return new AttributedActivityRequest(
                        SOURCE_ID,
                        reservation.operationId(),
                        parseParent(reservation),
                        reservation.owner(),
                        reservation.job(),
                        reservation.actionKey(),
                        reservation.count(),
                        Instant.now(),
                        1,
                        reservation.evidenceDigest(),
                        reservation.dayKey());
    }

    private LifeSkillService.CanonicalParentId parseParent(LifeXpJournal.Reservation reservation) {
        return new LifeSkillService.CanonicalParentId(
                "minion",
                "xp",
                List.of(
                        reservation.owner().toString(),
                        reservation.individualId() + "_" + reservation.generation(),
                        reservation.eventId().substring(0, 32)));
    }

    /** Blocking Life call on the bounded shared executor with a hard timeout; timeout/exception maps to unknown. */
    private AttributedActivityResult callLife(LifeXpJournal.Reservation reservation) {
        LifeSkillService life = ports.lifeService();
        if (life == null) {
            return null;
        }
        AttributedActivityRequest request = attributedRequestOf(reservation);
        Future<AttributedActivityResult> future;
        try {
            future = lifeCallExecutor.submit(() -> life.recordAttributedActivity(request));
        } catch (RejectedExecutionException ex) {
            return null; // Saturated: outcome unknown, reservation stays PENDING.
        }
        try {
            return future.get(ports.callTimeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(false);
            return null;
        } catch (ExecutionException | TimeoutException ex) {
            future.cancel(false);
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void handleLifeResult(
            LifeXpJournal.Reservation reservation,
            AttributedActivityResult result,
            boolean fromReconcileResend,
            long cursorToAction) {
        if (result == null) {
            stoppedPlayers.add(reservation.owner());
            return;
        }
        switch (result.status()) {
            case CONFIRMED, DUPLICATE, DUPLICATE_CROSS_SOURCE -> {
                if (result.acceptedDayKey() != null && !reservation.dayKey().equals(result.acceptedDayKey())) {
                    holdReservation(reservation, LifeXpJournal.ReservationState.HELD, "DAY_MISMATCH");
                    return;
                }
                LifeActivityAcceptanceQuery.LookupResult lookup = queryAcceptance(reservation);
                if (lookup != null
                        && lookup.status() == LifeActivityAcceptanceQuery.LookupStatus.FOUND
                        && receiptMatches(reservation, lookup.receipt())) {
                    confirmReservation(reservation, cursorToAction, fromReconcileResend);
                } else {
                    // Unverified acceptance is not a confirmation: keep the reservation, freeze.
                    stoppedPlayers.add(reservation.owner());
                    if (lookup != null
                            && lookup.status() == LifeActivityAcceptanceQuery.LookupStatus.FOUND) {
                        holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, "acceptance mismatch");
                    }
                }
            }
            case DAY_MISMATCH -> holdReservation(reservation, LifeXpJournal.ReservationState.HELD, "DAY_MISMATCH");
            case REJECTED, QUARANTINED_CONFLICT, UNKNOWN_QUARANTINED ->
                holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, result.status().name());
            case UNSUPPORTED ->
                // Provider absent/old: unconfirmed, keep the PENDING reservation for later re-query.
                stoppedPlayers.add(reservation.owner());
            default -> stoppedPlayers.add(reservation.owner()); // TEMPORARILY_BLOCKED / PENDING_OUTCOME_UNKNOWN / LOOKUP_UNAVAILABLE
        }
    }

    /**
     * Crash-safe confirm order: RES_STATE (journal) → anchor CONFIRMED → CURSOR. A crash between
     * steps is completed by {@link #recover()} (cursor completion + anchor orphan resolution).
     * {@code unfreezeBaseline} marks the next observation of this individual BASELINE_NO_GRANT.
     */
    private void confirmReservation(
            LifeXpJournal.Reservation reservation, long cursorToAction, boolean unfreezeBaseline) {
        boolean wasStopped = stoppedPlayers.contains(reservation.owner());
        try {
            journal.appendReservationState(reservation.eventId(), LifeXpJournal.ReservationState.CONFIRMED, null);
        } catch (IOException ex) {
            ports.logger().warning("life-xp confirm append failed event=" + reservation.eventId());
            stoppedPlayers.add(reservation.owner());
            return;
        }
        reservations.put(
                reservation.eventId(), withState(reservation, LifeXpJournal.ReservationState.CONFIRMED));
        // cursorToAction may exceed reservation.toAction() when a cap excess was discarded first.
        long effectiveCursorTo = Math.max(cursorToAction, reservation.toAction());
        LifeXpJournal.Cursor cursor =
                new LifeXpJournal.Cursor(
                        reservation.individualId(),
                        reservation.generation(),
                        reservation.owner(),
                        reservation.typeId(),
                        reservation.actionKey(),
                        reservation.dayKey(),
                        cursorRunEpoch(reservation.individualId()),
                        effectiveCursorTo,
                        System.currentTimeMillis());
        ChainedLedger ledger = journal.ledger();
        boolean anchored =
                ports.restoreGate()
                        .anchorConfirmed(
                                reservation.eventId(),
                                ROUTE_GRANT,
                                reservation.evidenceDigest(),
                                STORE,
                                ledger.headSeq(),
                                ledger.headHash(),
                                "restoreGen=" + ledger.restoreGenerationId());
        if (wasStopped || unfreezeBaseline) {
            // Frozen-window increments must never be granted retroactively after unfreeze:
            // every cursor individual of this owner re-baselines (siblings froze too).
            markOwnerBaselinePending(reservation.owner());
        }
        if (!anchored) {
            stoppedPlayers.add(reservation.owner());
            return;
        }
        try {
            journal.appendCursor(cursor);
            cursors.put(cursor.individualId(), cursor);
        } catch (IOException ex) {
            ports.logger().warning("life-xp cursor append failed after confirm event=" + reservation.eventId());
            baselinePendingIndividuals.add(reservation.individualId());
            stoppedPlayers.add(reservation.owner());
            return;
        }
        refreshStopped(reservation.owner());
    }

    private String cursorRunEpoch(String individualId) {
        LifeXpJournal.Cursor cursor = cursors.get(individualId);
        return cursor == null ? "" : cursor.runEpoch();
    }

    private void holdReservation(
            LifeXpJournal.Reservation reservation, LifeXpJournal.ReservationState state, String reason) {
        try {
            journal.appendReservationState(reservation.eventId(), state, reason);
        } catch (IOException ex) {
            ports.logger().warning("life-xp hold append failed event=" + reservation.eventId());
        }
        reservations.put(reservation.eventId(), withState(reservation, state));
        stoppedPlayers.add(reservation.owner());
        // Close the anchor pair for held outcomes so the route gate tracks journal truth, not a
        // permanently unresolved PENDING (crash between journal and here is covered by recover()).
        ports.restoreGate()
                .anchorConfirmed(
                        reservation.eventId(),
                        ROUTE_GRANT,
                        reservation.evidenceDigest(),
                        STORE,
                        journal.ledger().headSeq(),
                        journal.ledger().headHash(),
                        "outcome=" + state + ";reason=" + reason);
    }

    private LifeXpJournal.Reservation withState(
            LifeXpJournal.Reservation reservation, LifeXpJournal.ReservationState state) {
        return new LifeXpJournal.Reservation(
                reservation.eventId(),
                reservation.operationId(),
                reservation.parentCanonical(),
                reservation.owner(),
                reservation.individualId(),
                reservation.generation(),
                reservation.typeId(),
                reservation.job(),
                reservation.actionKey(),
                reservation.fromAction(),
                reservation.toAction(),
                reservation.count(),
                reservation.evidenceDigest(),
                reservation.dayKey(),
                state);
    }

}
