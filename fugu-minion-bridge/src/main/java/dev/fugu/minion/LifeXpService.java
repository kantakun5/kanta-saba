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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
        // PENDING reservations are reconciled before any new event (also blocks their individual).
        reconcileAllPending();
    }

    boolean enabled() {
        return ports.featureEnabled() && !journalBroken;
    }

    synchronized int usedBaseXp(UUID owner, String dayKey) {
        int used = 0;
        for (LifeXpJournal.Reservation reservation : reservations.values()) {
            if (reservation.owner().equals(owner) && reservation.dayKey().equals(dayKey)) {
                used += reservation.count();
            }
        }
        return used;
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
                confirmReservation(reservation, reservation.toAction());
            } else {
                holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, "acceptance content mismatch");
            }
            return;
        }
        if (lookup != null && lookup.status() == LifeActivityAcceptanceQuery.LookupStatus.NOT_FOUND) {
            // Authority proves non-acceptance: resend the identical fixed operation once.
            AttributedActivityResult result = callLife(reservation);
            handleLifeResult(reservation, result, true, reservation.toAction());
            return;
        }
        stoppedPlayers.add(reservation.owner());
    }

    private LifeActivityAcceptanceQuery.LookupResult queryAcceptance(LifeXpJournal.Reservation reservation) {
        try {
            LifeActivityAcceptanceQuery query = ports.acceptanceQuery();
            if (query == null) {
                return LifeActivityAcceptanceQuery.LookupResult.unavailable();
            }
            LifeActivityAcceptanceQuery.LookupResult result = query.find(SOURCE_ID, reservation.operationId());
            return result == null ? LifeActivityAcceptanceQuery.LookupResult.unavailable() : result;
        } catch (RuntimeException | LinkageError ex) {
            return LifeActivityAcceptanceQuery.LookupResult.unavailable();
        }
    }

    private boolean receiptMatches(
            LifeXpJournal.Reservation reservation, LifeActivityAcceptanceQuery.AcceptanceReceipt receipt) {
        return receipt != null
                && SOURCE_ID.equals(receipt.sourceId())
                && reservation.operationId().equals(receipt.operationId())
                && reservation.parentCanonical().equals(receipt.canonicalParentId())
                && reservation.owner().equals(receipt.playerId())
                && reservation.job() == receipt.job()
                && reservation.actionKey().equals(receipt.actionKey())
                && receipt.count() == reservation.count()
                && reservation.evidenceDigest().equals(receipt.evidenceDigest())
                && reservation.dayKey().equals(receipt.acceptedDayKey());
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

    /** Appends a BASELINE/NO_GRANT journal entry plus its anchor pair; advances the in-memory cursor only on success. */
    private boolean appendNoGrantInternal(
            String type, Observation obs, LifeXpJournal.Cursor cursorAfter, long from, long to, String reason, boolean advanceCursor) {
        String opId = "xp-nogrant:" + obs.individualId() + ":" + from + ":" + to + ":" + obs.dayKey() + ":" + type;
        String digest = Hashes.sha256Hex(type + "|" + opId + "|" + obs.owner() + "|" + cursorAfter.runEpoch());
        if (!ports.restoreGate().anchorPending(opId, ROUTE_NOGRANT, digest, "fugu")) {
            ports.logger().warning("life-xp anchor PENDING failed for " + type + " individual=" + obs.individualId());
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
        ports.restoreGate()
                .anchorConfirmed(opId, ROUTE_NOGRANT, digest, STORE, ledger.headSeq(), ledger.headHash());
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
        return true;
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
        if (!ports.restoreGate().anchorPending(eventId, ROUTE_GRANT, digest, "life,fugu")) {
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

    /** Blocking Life call on a daemon worker with a hard timeout; timeout/exception maps to unknown. */
    private AttributedActivityResult callLife(LifeXpJournal.Reservation reservation) {
        LifeSkillService life = ports.lifeService();
        if (life == null) {
            return null;
        }
        AttributedActivityRequest request = attributedRequestOf(reservation);
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "b302-life-xp-call");
            t.setDaemon(true);
            return t;
        });
        try {
            Future<AttributedActivityResult> future = worker.submit(() -> life.recordAttributedActivity(request));
            return future.get(ports.callTimeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException ex) {
            return null;
        } catch (RuntimeException ex) {
            return null;
        } finally {
            worker.shutdownNow();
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
                    confirmReservation(reservation, cursorToAction);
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
            case REJECTED, QUARANTINED_CONFLICT, UNKNOWN_QUARANTINED, UNSUPPORTED ->
                holdReservation(reservation, LifeXpJournal.ReservationState.QUARANTINED, result.status().name());
            default -> stoppedPlayers.add(reservation.owner()); // TEMPORARILY_BLOCKED / PENDING_OUTCOME_UNKNOWN / LOOKUP_UNAVAILABLE
        }
    }

    private void confirmReservation(LifeXpJournal.Reservation reservation, long cursorToAction) {
        try {
            journal.appendReservationState(reservation.eventId(), LifeXpJournal.ReservationState.CONFIRMED, null);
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
            // Anchor-confirm before advancing the cursor in memory (R9-B: all stores must agree first).
            ChainedLedger ledger = journal.ledger();
            boolean anchored =
                    ports.restoreGate()
                            .anchorConfirmed(
                                    reservation.eventId(),
                                    ROUTE_GRANT,
                                    reservation.evidenceDigest(),
                                    STORE,
                                    ledger.headSeq(),
                                    ledger.headHash());
            reservations.put(
                    reservation.eventId(),
                    withState(reservation, LifeXpJournal.ReservationState.CONFIRMED));
            stoppedPlayers.remove(reservation.owner());
            if (anchored) {
                try {
                    journal.appendCursor(cursor);
                    cursors.put(cursor.individualId(), cursor);
                } catch (IOException ex) {
                    ports.logger().warning("life-xp cursor append failed after confirm event=" + reservation.eventId());
                    baselinePendingIndividuals.add(reservation.individualId());
                    stoppedPlayers.add(reservation.owner());
                }
            } else {
                baselinePendingIndividuals.add(reservation.individualId());
                stoppedPlayers.add(reservation.owner());
            }
        } catch (IOException ex) {
            ports.logger().warning("life-xp confirm append failed event=" + reservation.eventId());
            stoppedPlayers.add(reservation.owner());
        }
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
