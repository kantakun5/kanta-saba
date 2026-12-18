package dev.fugu.life.payout;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.quest.QuestBonusReconciler;

/**
 * Outbox relay for {@code life_payout_outbox} (B-245b): rows in
 * {@code PENDING_SEND} / {@code UNKNOWN_PENDING} are claimed atomically into
 * {@code IN_FLIGHT} (attempt/fence counters advanced in the same transaction),
 * then the net and treasury amounts are handed to the {@link PayoutGateway}
 * (Slice 2A two-leg delivery) under the outbox {@code idempotency_key}.
 * {@code COMMITTED} confirms the row, {@code RETRYABLE_UNKNOWN} (or a
 * failed/null/timed-out future) returns it to {@code UNKNOWN_PENDING} for a
 * later same-key re-inquiry, and {@code PERMANENT_REJECTED} quarantines it as
 * {@code UNPROVABLE_QUARANTINED}. Rows with both amounts non-positive never
 * reach the gateway and are confirmed directly after the {@code IN_FLIGHT}
 * claim. Gateway futures time out after {@code timeoutMillis} (default 10s)
 * into the same {@code UNKNOWN_PENDING} path; {@link #recoverInFlight()}
 * returns rows stranded in {@code IN_FLIGHT} by a stop/crash to
 * {@code UNKNOWN_PENDING} at startup. When a row settles to {@code CONFIRMED}
 * or {@code UNPROVABLE_QUARANTINED} inside its status transaction, the
 * completion-bonus reservations are re-evaluated in that same transaction so
 * the one-time {@code LIFE_QUEST_BONUS} outbox is enqueued atomically. A
 * settled {@code LIFE_QUEST} row additionally moves its quest slot
 * {@code CLAIMING} → {@code CLAIMED} (or {@code QUARANTINED} when quarantined)
 * in that same transaction (spec §3.2.4). Slice 2B: when that slot transition
 * actually lands, the settled player is reported to the quest-settled
 * notifier exactly once, only after the status transaction commits, so the
 * plugin layer can push the refreshed state page / HUD immediately
 * ({@code CLAIMED} immediate reflection without reopening {@code /life}).
 * All DB writes go through {@link LifeSingleWriterSqliteEngine} transactions;
 * gateway completion is applied from the future callback (already-completed
 * futures apply synchronously), failures are logged and never escape.
 */
public final class LifePayoutDispatcher {

    public enum GatewayOutcome { COMMITTED, RETRYABLE_UNKNOWN, PERMANENT_REJECTED }

    /** Gateway verdict; {@code operationId} may be {@code null}. */
    public record GatewayReply(GatewayOutcome outcome, String operationId) {
    }

    /** Async reward sender supplied by the plugin layer (Slice 1: Core currency). */
    public interface PayoutGateway {
        boolean isReady();

        CompletableFuture<GatewayReply> sendReward(String idempotencyKey, UUID playerId,
                                                   long netMinor, long treasuryMinor,
                                                   String payoutKind, String businessId);
    }

    private record OutboxRow(String businessId, String idempotencyKey, String playerUuid,
                             long netMinor, long treasuryMinor, String payoutKind,
                             String status) {
    }

    private record Attempt(int attemptNo, int fenceEpoch) {
    }

    private static final long DEFAULT_TIMEOUT_MILLIS = 10_000L;

    private final LifeSingleWriterSqliteEngine engine;
    private final LifeClock clock;
    private final PayoutGateway gateway;
    private final Consumer<String> log;
    private final long timeoutMillis;
    private final Consumer<UUID> questSettledNotifier;
    private final AtomicBoolean dispatching = new AtomicBoolean(false);

    public LifePayoutDispatcher(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                                PayoutGateway gateway, Consumer<String> log) {
        this(engine, clock, gateway, log, DEFAULT_TIMEOUT_MILLIS,
                (Consumer<UUID>) null);
    }

    /**
     * Slice 2B constructor with a quest-settled notifier (default timeout).
     * The notifier fires only after a committed settle transaction moved a
     * {@code LIFE_QUEST} slot to CLAIMED/QUARANTINED; {@code null} is a no-op.
     */
    public LifePayoutDispatcher(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                                PayoutGateway gateway, Consumer<String> log,
                                Consumer<UUID> questSettledNotifier) {
        this(engine, clock, gateway, log, DEFAULT_TIMEOUT_MILLIS, questSettledNotifier);
    }

    /**
     * @param timeoutMillis gateway completion timeout; values below 1 clamp to 1
     */
    public LifePayoutDispatcher(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                                PayoutGateway gateway, Consumer<String> log,
                                long timeoutMillis) {
        this(engine, clock, gateway, log, timeoutMillis, (Consumer<UUID>) null);
    }

    /**
     * Full constructor.
     *
     * @param timeoutMillis gateway completion timeout; values below 1 clamp to 1
     * @param questSettledNotifier invoked once per settled quest slot after
     *                             the status transaction commits; {@code null}
     *                             is normalised to a no-op
     */
    public LifePayoutDispatcher(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                                PayoutGateway gateway, Consumer<String> log,
                                long timeoutMillis,
                                Consumer<UUID> questSettledNotifier) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.log = log == null ? ignored -> { } : log;
        this.timeoutMillis = Math.max(1L, timeoutMillis);
        this.questSettledNotifier = questSettledNotifier == null
                ? ignored -> { } : questSettledNotifier;
    }

    /**
     * Startup recovery (Slice 2A): returns every row stranded in
     * {@code IN_FLIGHT} (stop/crash between claim and outcome apply) to
     * {@code UNKNOWN_PENDING} in one transaction, leaving the
     * attempt/fence counters and the in-flight timestamp untouched so the
     * next dispatch re-inquires under the same idempotency key and counters.
     *
     * @return number of rows recovered; 0 on failure (never throws)
     */
    public int recoverInFlight() {
        try {
            Integer recovered = engine.execute(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_payout_outbox SET status='UNKNOWN_PENDING' "
                                + "WHERE status='IN_FLIGHT'")) {
                    return ps.executeUpdate();
                }
            });
            int count = recovered == null ? 0 : recovered;
            if (count > 0) {
                log.accept("life payout recovered IN_FLIGHT rows=" + count);
            }
            return count;
        } catch (Throwable failure) {
            log.accept("life payout IN_FLIGHT recovery failed: " + describe(failure));
            return 0;
        }
    }

    /**
     * Processes every currently pending row once, in
     * {@code accepted_at_ms, business_id} order. Re-entrant/concurrent calls are
     * ignored while a dispatch is running; when the gateway is not ready the
     * rows are left untouched. Never throws into the server tick thread.
     */
    public void dispatchPending() {
        if (!dispatching.compareAndSet(false, true)) {
            return;
        }
        try {
            boolean ready;
            try {
                ready = gateway.isReady();
            } catch (Throwable failure) {
                log.accept("life payout gateway isReady failed: " + describe(failure));
                return;
            }
            if (!ready) {
                return;
            }
            List<OutboxRow> rows;
            try {
                rows = engine.read(conn -> loadPendingRows(conn)).get();
            } catch (Throwable failure) {
                log.accept("life payout dispatch load failed: " + describe(failure));
                return;
            }
            for (OutboxRow row : rows) {
                try {
                    dispatchRow(row);
                } catch (Throwable failure) {
                    log.accept("life payout dispatch row failed businessId=" + row.businessId()
                            + ": " + describe(failure));
                }
            }
        } catch (Throwable failure) {
            log.accept("life payout dispatch failed: " + describe(failure));
        } finally {
            dispatching.set(false);
        }
    }

    private static List<OutboxRow> loadPendingRows(Connection conn) throws SQLException {
        List<OutboxRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT business_id, idempotency_key, player_uuid, net_minor, treasury_minor, "
                        + "payout_kind, status "
                        + "FROM life_payout_outbox "
                        + "WHERE status IN ('PENDING_SEND','UNKNOWN_PENDING') "
                        + "ORDER BY accepted_at_ms, business_id")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new OutboxRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getLong(4), rs.getLong(5), rs.getString(6), rs.getString(7)));
                }
            }
        }
        return List.copyOf(rows);
    }

    private void dispatchRow(OutboxRow row) {
        long nowMs = clock.now().toEpochMilli();
        Attempt attempt;
        try {
            attempt = engine.execute(conn -> claimInFlight(conn, row, nowMs));
        } catch (Throwable failure) {
            log.accept("life payout IN_FLIGHT claim failed businessId=" + row.businessId()
                    + ": " + describe(failure));
            return;
        }
        if (attempt == null) {
            // Lost the CAS (row moved concurrently): leave it to the next dispatch.
            return;
        }
        if (row.netMinor() <= 0L && row.treasuryMinor() <= 0L) {
            applyStatus(row.businessId(), attempt, "CONFIRMED", nowMs);
            return;
        }
        CompletableFuture<GatewayReply> future;
        try {
            CompletableFuture<GatewayReply> sent = gateway.sendReward(row.idempotencyKey(),
                    UUID.fromString(row.playerUuid()), row.netMinor(), row.treasuryMinor(),
                    row.payoutKind(), row.businessId());
            if (sent == null) {
                log.accept("life payout gateway returned null future businessId="
                        + row.businessId());
                applyStatus(row.businessId(), attempt, "UNKNOWN_PENDING", nowMs);
                return;
            }
            future = sent.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (Throwable failure) {
            log.accept("life payout gateway send threw businessId=" + row.businessId()
                    + ": " + describe(failure));
            applyStatus(row.businessId(), attempt, "UNKNOWN_PENDING", nowMs);
            return;
        }
        future.whenComplete((reply, failure) -> {
            if (failure != null) {
                log.accept("life payout gateway future failed businessId=" + row.businessId()
                        + ": " + describe(failure));
                applyStatus(row.businessId(), attempt, "UNKNOWN_PENDING", nowMs);
                return;
            }
            GatewayOutcome outcome = reply == null ? null : reply.outcome();
            String target = switch (outcome == null ? GatewayOutcome.RETRYABLE_UNKNOWN : outcome) {
                case COMMITTED -> "CONFIRMED";
                case RETRYABLE_UNKNOWN -> "UNKNOWN_PENDING";
                case PERMANENT_REJECTED -> "UNPROVABLE_QUARANTINED";
            };
            if (outcome == GatewayOutcome.PERMANENT_REJECTED) {
                log.accept("life payout permanently rejected businessId=" + row.businessId()
                        + " operationId=" + (reply == null ? null : reply.operationId()));
            }
            applyStatus(row.businessId(), attempt, target, nowMs);
        });
    }

    /**
     * Atomically claims the row into {@code IN_FLIGHT} inside the caller's
     * transaction: {@code PENDING_SEND} becomes attempt/fence 1, an
     * {@code UNKNOWN_PENDING} row increments both counters. Returns the new
     * attempt binding, or {@code null} when the status CAS lost.
     */
    private static Attempt claimInFlight(Connection conn, OutboxRow row, long nowMs)
            throws SQLException {
        int update;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_payout_outbox SET status='IN_FLIGHT', "
                        + "attempt_no=?, attempt_count=?, fence_epoch=?, "
                        + "in_flight_recorded_at_ms=?, dispatched_at_ms=? "
                        + "WHERE business_id=? AND status=?")) {
            if ("PENDING_SEND".equals(row.status())) {
                ps.setInt(1, 1);
                ps.setInt(2, 1);
                ps.setInt(3, 1);
            } else {
                // Read the live counters inside the same IMMEDIATE transaction so the
                // returned binding always matches the row the gateway result applies to.
                int[] counters = readCounters(conn, row.businessId());
                if (counters == null) {
                    return null;
                }
                ps.setInt(1, counters[0] + 1);
                ps.setInt(2, counters[1] + 1);
                ps.setInt(3, counters[2] + 1);
            }
            ps.setLong(4, nowMs);
            ps.setLong(5, nowMs);
            ps.setString(6, row.businessId());
            ps.setString(7, row.status());
            update = ps.executeUpdate();
        }
        if (update != 1) {
            return null;
        }
        int[] counters = readCounters(conn, row.businessId());
        if (counters == null) {
            throw new SQLException("life payout row vanished after IN_FLIGHT claim: "
                    + row.businessId());
        }
        return new Attempt(counters[0], counters[2]);
    }

    private static int[] readCounters(Connection conn, String businessId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT attempt_no, attempt_count, fence_epoch FROM life_payout_outbox "
                        + "WHERE business_id=?")) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new int[] {rs.getInt(1), rs.getInt(2), rs.getInt(3)};
            }
        }
    }

    /**
     * Applies a terminal/pending status bound to the claimed attempt + fence.
     * A successful settle ({@code CONFIRMED} / {@code UNPROVABLE_QUARANTINED})
     * re-evaluates the completion-bonus reservations inside the same
     * transaction (Slice 2A); any other outcome or a lost CAS skips it. A settled
     * {@code LIFE_QUEST} row also moves its quest slot in the same transaction:
     * {@code CLAIMING} (2) → {@code CLAIMED} (3) on confirm or {@code QUARANTINED}
     * (5) on quarantine, bumping {@code quest_slot_version} and the profile
     * {@code state_version} exactly once (spec §3.2.4). Slots already settled
     * (status != 2) and rows without a claim acceptance are left untouched.
     * Slice 2B: when the slot transition actually landed, the settled player
     * is handed to {@code questSettledNotifier} only after this transaction
     * commits; a notifier failure is logged and swallowed so it can never
     * undo or block the committed settle.
     */
    private void applyStatus(String businessId, Attempt attempt, String targetStatus, long nowMs) {
        try {
            UUID settledPlayer = engine.execute(conn -> {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_payout_outbox SET status=?, dispatched_at_ms=? "
                                + "WHERE business_id=? AND status='IN_FLIGHT' "
                                + "AND attempt_no=? AND fence_epoch=?")) {
                    ps.setString(1, targetStatus);
                    ps.setLong(2, nowMs);
                    ps.setString(3, businessId);
                    ps.setInt(4, attempt.attemptNo());
                    ps.setInt(5, attempt.fenceEpoch());
                    updated = ps.executeUpdate();
                }
                UUID settled = null;
                if (updated == 1 && ("CONFIRMED".equals(targetStatus)
                        || "UNPROVABLE_QUARANTINED".equals(targetStatus))) {
                    settled = applyLifeQuestSlotTransition(conn, businessId, targetStatus, nowMs);
                    QuestBonusReconciler.reconcileAllWaitingInTx(conn, true, nowMs);
                }
                return settled;
            });
            if (settledPlayer != null) {
                try {
                    questSettledNotifier.accept(settledPlayer);
                } catch (RuntimeException ex) {
                    log.accept("life payout quest settled notify failed businessId="
                            + businessId + " player=" + settledPlayer + ": " + describe(ex));
                }
            }
        } catch (Throwable failure) {
            log.accept("life payout status apply failed businessId=" + businessId
                    + " target=" + targetStatus + ": " + describe(failure));
        }
    }

    /**
     * Settles the quest slot bound to a just-settled {@code LIFE_QUEST} outbox
     * row (spec §3.2.4), inside the caller's status transaction: the slot found
     * through its immutable claim acceptance moves {@code CLAIMING} (2) →
     * {@code CLAIMED} (3) on {@code CONFIRMED} or {@code QUARANTINED} (5) on
     * {@code UNPROVABLE_QUARANTINED}, with {@code quest_slot_version} +1 and —
     * only when that update landed — the profile {@code state_version} +1 /
     * {@code updated_at_ms} refresh. Other payout kinds, rows without an
     * acceptance, and slots no longer CLAIMING are left untouched (idempotent).
     *
     * @return the settled {@code player_uuid} when the slot update landed
     *         exactly one row (Slice 2B, for the post-commit notifier), or
     *         {@code null} otherwise / for an unparseable stored UUID
     */
    private static UUID applyLifeQuestSlotTransition(Connection conn, String businessId,
                                                     String targetStatus, long nowMs)
            throws SQLException {
        String payoutKind;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT payout_kind FROM life_payout_outbox WHERE business_id=?")) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                payoutKind = rs.getString(1);
            }
        }
        if (!"LIFE_QUEST".equals(payoutKind)) {
            return null;
        }
        String playerUuid;
        String dayKey;
        int slot;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_uuid, day_key, slot FROM life_quest_claim_acceptances "
                        + "WHERE payout_business_id=? LIMIT 1")) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                playerUuid = rs.getString(1);
                dayKey = rs.getString(2);
                slot = rs.getInt(3);
            }
        }
        int questStatus = "CONFIRMED".equals(targetStatus) ? 3 : 5;
        int updatedQuest;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_daily_quests SET status=?, quest_slot_version=quest_slot_version+1 "
                        + "WHERE player_uuid=? AND day_key=? AND slot=? AND status=2")) {
            ps.setInt(1, questStatus);
            ps.setString(2, playerUuid);
            ps.setString(3, dayKey);
            ps.setInt(4, slot);
            updatedQuest = ps.executeUpdate();
        }
        if (updatedQuest != 1) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_profiles SET state_version=state_version+1, updated_at_ms=? "
                        + "WHERE player_uuid=?")) {
            ps.setLong(1, nowMs);
            ps.setString(2, playerUuid);
            ps.executeUpdate();
        }
        try {
            return UUID.fromString(playerUuid);
        } catch (RuntimeException unparseable) {
            return null;
        }
    }

    private static String describe(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
