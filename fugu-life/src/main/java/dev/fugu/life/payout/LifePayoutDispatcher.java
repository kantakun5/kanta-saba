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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LifeClock;

/**
 * Slice 1 outbox relay for {@code life_payout_outbox} (B-245b): rows in
 * {@code PENDING_SEND} / {@code UNKNOWN_PENDING} are claimed atomically into
 * {@code IN_FLIGHT} (attempt/fence counters advanced in the same transaction),
 * then the net amount is handed to the {@link PayoutGateway} under the outbox
 * {@code idempotency_key}. {@code COMMITTED} confirms the row,
 * {@code RETRYABLE_UNKNOWN} (or a failed/null future) returns it to
 * {@code UNKNOWN_PENDING} for a later same-key re-inquiry, and
 * {@code PERMANENT_REJECTED} quarantines it as {@code UNPROVABLE_QUARANTINED}.
 * Rows with {@code net_minor <= 0} never reach the gateway and are confirmed
 * directly after the {@code IN_FLIGHT} claim. Only {@code net_minor} is sent;
 * {@code treasury_minor} stays recorded on the row (Slice 1 does not remit it).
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
                                                   long netMinor, String payoutKind,
                                                   String businessId);
    }

    private record OutboxRow(String businessId, String idempotencyKey, String playerUuid,
                             long netMinor, String payoutKind, String status) {
    }

    private record Attempt(int attemptNo, int fenceEpoch) {
    }

    private final LifeSingleWriterSqliteEngine engine;
    private final LifeClock clock;
    private final PayoutGateway gateway;
    private final Consumer<String> log;
    private final AtomicBoolean dispatching = new AtomicBoolean(false);

    public LifePayoutDispatcher(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                                PayoutGateway gateway, Consumer<String> log) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.log = log == null ? ignored -> { } : log;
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
                "SELECT business_id, idempotency_key, player_uuid, net_minor, payout_kind, status "
                        + "FROM life_payout_outbox "
                        + "WHERE status IN ('PENDING_SEND','UNKNOWN_PENDING') "
                        + "ORDER BY accepted_at_ms, business_id")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new OutboxRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getLong(4), rs.getString(5), rs.getString(6)));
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
        if (row.netMinor() <= 0L) {
            applyStatus(row.businessId(), attempt, "CONFIRMED", nowMs);
            return;
        }
        CompletableFuture<GatewayReply> future;
        try {
            future = gateway.sendReward(row.idempotencyKey(),
                    UUID.fromString(row.playerUuid()), row.netMinor(), row.payoutKind(),
                    row.businessId());
        } catch (Throwable failure) {
            log.accept("life payout gateway send threw businessId=" + row.businessId()
                    + ": " + describe(failure));
            applyStatus(row.businessId(), attempt, "UNKNOWN_PENDING", nowMs);
            return;
        }
        if (future == null) {
            log.accept("life payout gateway returned null future businessId=" + row.businessId());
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

    /** Applies a terminal/pending status bound to the claimed attempt + fence. */
    private void applyStatus(String businessId, Attempt attempt, String targetStatus, long nowMs) {
        try {
            engine.execute(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_payout_outbox SET status=?, dispatched_at_ms=? "
                                + "WHERE business_id=? AND status='IN_FLIGHT' "
                                + "AND attempt_no=? AND fence_epoch=?")) {
                    ps.setString(1, targetStatus);
                    ps.setLong(2, nowMs);
                    ps.setString(3, businessId);
                    ps.setInt(4, attempt.attemptNo());
                    ps.setInt(5, attempt.fenceEpoch());
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (Throwable failure) {
            log.accept("life payout status apply failed businessId=" + businessId
                    + " target=" + targetStatus + ": " + describe(failure));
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
