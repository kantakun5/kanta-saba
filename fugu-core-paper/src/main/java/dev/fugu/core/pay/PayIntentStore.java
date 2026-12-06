package dev.fugu.core.pay;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * V15 {@code pay_intent} persistence. Every method runs on the single SQLite writer, so the
 * in-flight check and the insert cannot interleave with another {@code /pay}.
 *
 * <p>There is intentionally no delete method: pay history is kept without a TTL. State changes use
 * conditional {@code UPDATE ... WHERE state = ...} so a double confirm click, a GUI reopen or a
 * restart cannot send twice.
 */
public final class PayIntentStore {
    static final String SELECT_COLUMNS =
            "intent_id, idempotency_key, from_uuid, to_uuid, amount_minor, currency_id, reason, state, "
                    + "created_utc, execute_after_utc, confirmed_utc, updated_utc, operation_id, last_error";

    private static final String IN_FLIGHT_STATES =
            "('PENDING','AWAITING_CONFIRM','SENDING','UNKNOWN')";

    private final SingleWriterSqliteEngine engine;

    public PayIntentStore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** Result of the atomic create-or-reuse step. */
    public enum CreateStatus {
        CREATED,
        REUSED,
        LOCKED
    }

    public record CreateOutcome(CreateStatus status, PayIntent intent) {
        public CreateOutcome {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(intent, "intent");
        }

        public static CreateOutcome created(PayIntent intent) {
            return new CreateOutcome(CreateStatus.CREATED, intent);
        }

        public static CreateOutcome reused(PayIntent intent) {
            return new CreateOutcome(CreateStatus.REUSED, intent);
        }

        public static CreateOutcome locked(PayIntent intent) {
            return new CreateOutcome(CreateStatus.LOCKED, intent);
        }
    }

    /**
     * Atomically returns an existing {@code PENDING/AWAITING_CONFIRM} intent with the same
     * from/to/amount/currency, or inserts a new {@code PENDING} intent, or reports the lock held by
     * another in-flight intent of the same sender. Two rapid {@code /pay} calls therefore produce one
     * intent, and an UNKNOWN or SENDING intent blocks a new send instead of being duplicated.
     */
    public CreateOutcome createOrReuse(
            UUID from,
            UUID to,
            long amountMinor,
            String currencyId,
            String reason,
            long now,
            long executeAfter) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(currencyId, "currencyId");
        Objects.requireNonNull(reason, "reason");
        return engine.submitAndJoin(
                () -> createLocked(from, to, amountMinor, currencyId, reason, now, executeAfter));
    }

    public Optional<PayIntent> find(UUID intentId) {
        Objects.requireNonNull(intentId, "intentId");
        return engine.submitAndJoin(() -> findLocked(intentId.toString()));
    }

    public Optional<PayIntent> findByIdempotencyKey(String idempotencyKey) {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent WHERE idempotency_key = ?")) {
                        ps.setString(1, idempotencyKey);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.of(read(rs)) : Optional.empty();
                        }
                    }
                });
    }

    /** In-flight intents of one sender, newest first. */
    public List<PayIntent> findInFlight(UUID from) {
        Objects.requireNonNull(from, "from");
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent WHERE from_uuid = ? AND state IN "
                                            + IN_FLIGHT_STATES
                                            + " ORDER BY created_utc DESC, intent_id ASC")) {
                        ps.setString(1, from.toString());
                        return readAll(ps);
                    }
                });
    }

    public List<PayIntent> findRecoverable() {
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent WHERE state IN ('SENDING','UNKNOWN')"
                                            + " ORDER BY created_utc ASC, intent_id ASC")) {
                        return readAll(ps);
                    }
                });
    }

    /** SENDING/UNKNOWN intents of one sender, used on join. */
    public List<PayIntent> findRecoverable(UUID from) {
        Objects.requireNonNull(from, "from");
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent WHERE from_uuid = ? AND state IN ('SENDING','UNKNOWN')"
                                            + " ORDER BY created_utc ASC, intent_id ASC")) {
                        ps.setString(1, from.toString());
                        return readAll(ps);
                    }
                });
    }

    /**
     * History visible to one player: everything they sent, plus only COMMITTED intents they
     * received. Unfinished drafts, cancellations and failures must not appear for the recipient.
     */
    public List<PayIntent> history(UUID player, int limit, int offset) {
        Objects.requireNonNull(player, "player");
        int capped = Math.max(1, Math.min(limit, 50));
        int skip = Math.max(0, offset);
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent"
                                            + " WHERE from_uuid = ?"
                                            + " OR (to_uuid = ? AND state = 'COMMITTED')"
                                            + " ORDER BY created_utc DESC, intent_id DESC LIMIT ? OFFSET ?")) {
                        ps.setString(1, player.toString());
                        ps.setString(2, player.toString());
                        ps.setInt(3, capped);
                        ps.setInt(4, skip);
                        return readAll(ps);
                    }
                });
    }

    /**
     * COMMITTED intents whose recipient receipt is missing. Used on startup to finish a payment
     * that committed just before the process died, without moving money again.
     */
    public List<PayIntent> findCommittedMissingReceipt() {
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_intent i WHERE i.state = 'COMMITTED'"
                                            + " AND NOT EXISTS (SELECT 1 FROM pay_notification n"
                                            + " WHERE n.intent_id = i.intent_id AND n.kind = 'RECEIPT')"
                                            + " ORDER BY i.created_utc ASC, i.intent_id ASC")) {
                        return readAll(ps);
                    }
                });
    }

    public long count() {
        return engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                                    engine.connection()
                                            .prepareStatement("SELECT COUNT(*) FROM pay_intent");
                            ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getLong(1);
                    }
                });
    }

    /** PENDING -> AWAITING_CONFIRM. False when the intent is no longer PENDING. */
    public boolean markAwaitingConfirm(UUID intentId, long now) {
        return engine.submitAndJoin(
                () ->
                        updateState(
                                intentId,
                                now,
                                "UPDATE pay_intent SET state = 'AWAITING_CONFIRM', updated_utc = ?"
                                        + " WHERE intent_id = ? AND state = 'PENDING'"));
    }

    /**
     * AWAITING_CONFIRM -> SENDING. This single conditional update is the double-click guard: only
     * one caller can win, and {@code confirmed_utc} is written at the same time.
     */
    public boolean claimSending(UUID intentId, long now) {
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'SENDING', confirmed_utc = ?,"
                                            + " updated_utc = ? WHERE intent_id = ?"
                                            + " AND state = 'AWAITING_CONFIRM' AND confirmed_utc IS NULL")) {
                        ps.setLong(1, now);
                        ps.setLong(2, now);
                        ps.setString(3, intentId.toString());
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    /** SENDING/UNKNOWN (or an identical COMMITTED) -> COMMITTED. Never downgrades a commit. */
    public boolean markCommitted(UUID intentId, String operationId, long now) {
        return engine.submitAndJoin(
                () -> {
                    Optional<PayIntent> current = findLocked(intentId.toString());
                    if (current.isEmpty()) {
                        return false;
                    }
                    PayIntent intent = current.orElseThrow();
                    if (intent.state() == PayIntentState.COMMITTED) {
                        return operationId == null
                                || intent.operationId() == null
                                || intent.operationId().equals(operationId);
                    }
                    if (!intent.state().needsInquiry()) {
                        return false;
                    }
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'COMMITTED', operation_id = ?,"
                                            + " updated_utc = ?, last_error = NULL WHERE intent_id = ?")) {
                        ps.setString(1, operationId);
                        ps.setLong(2, now);
                        ps.setString(3, intentId.toString());
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    /** SENDING/UNKNOWN -> FAILED with a code only (never a name or IP). */
    public boolean markFailed(UUID intentId, String errorCode, long now) {
        return engine.submitAndJoin(
                () -> {
                    Optional<PayIntent> current = findLocked(intentId.toString());
                    if (current.isEmpty() || !current.orElseThrow().state().needsInquiry()) {
                        return false;
                    }
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'FAILED', last_error = ?, updated_utc = ?"
                                            + " WHERE intent_id = ? AND state IN ('SENDING','UNKNOWN')")) {
                        ps.setString(1, errorCode);
                        ps.setLong(2, now);
                        ps.setString(3, intentId.toString());
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    /** SENDING -> UNKNOWN. A COMMITTED intent is never moved back. */
    public boolean markUnknown(UUID intentId, String errorCode, long now) {
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'UNKNOWN', last_error = ?, updated_utc = ?"
                                            + " WHERE intent_id = ? AND state = 'SENDING'")) {
                        ps.setString(1, errorCode);
                        ps.setLong(2, now);
                        ps.setString(3, intentId.toString());
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    /** PENDING/AWAITING_CONFIRM -> CANCELLED. */
    public boolean cancel(UUID intentId, long now) {
        return engine.submitAndJoin(
                () ->
                        updateState(
                                intentId,
                                now,
                                "UPDATE pay_intent SET state = 'CANCELLED', updated_utc = ?"
                                        + " WHERE intent_id = ? AND state IN ('PENDING','AWAITING_CONFIRM')"));
    }

    /** PENDING/AWAITING_CONFIRM -> EXPIRED (logout or restart). Never transfers. */
    public boolean expire(UUID intentId, long now) {
        return engine.submitAndJoin(
                () ->
                        updateState(
                                intentId,
                                now,
                                "UPDATE pay_intent SET state = 'EXPIRED', updated_utc = ?"
                                        + " WHERE intent_id = ? AND state IN ('PENDING','AWAITING_CONFIRM')"));
    }

    /** Expires every PENDING/AWAITING_CONFIRM of one sender. Returns the number of rows. */
    public int expireForSender(UUID from, long now) {
        Objects.requireNonNull(from, "from");
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'EXPIRED', updated_utc = ?"
                                            + " WHERE from_uuid = ? AND state IN ('PENDING','AWAITING_CONFIRM')")) {
                        ps.setLong(1, now);
                        ps.setString(2, from.toString());
                        return ps.executeUpdate();
                    }
                });
    }

    /**
     * Restart recovery: every PENDING/AWAITING_CONFIRM becomes EXPIRED, because a confirmation
     * window must not survive a restart. SENDING/UNKNOWN are left for same-key inquiry.
     */
    public int expireAllPending(long now) {
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_intent SET state = 'EXPIRED', updated_utc = ?"
                                            + " WHERE state IN ('PENDING','AWAITING_CONFIRM')")) {
                        ps.setLong(1, now);
                        return ps.executeUpdate();
                    }
                });
    }

    private boolean updateState(UUID intentId, long now, String sql) throws SQLException {
        Objects.requireNonNull(intentId, "intentId");
        Connection c = engine.connection();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, now);
            ps.setString(2, intentId.toString());
            return ps.executeUpdate() == 1;
        }
    }

    private CreateOutcome createLocked(
            UUID from,
            UUID to,
            long amountMinor,
            String currencyId,
            String reason,
            long now,
            long executeAfter)
            throws SQLException {
        if (from.equals(to)) {
            throw new IllegalArgumentException("pay intent cannot target the sender");
        }
        if (amountMinor < 1L) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        Connection c = engine.connection();
        List<PayIntent> inFlight = new ArrayList<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT "
                                + SELECT_COLUMNS
                                + " FROM pay_intent WHERE from_uuid = ? AND state IN "
                                + IN_FLIGHT_STATES
                                + " ORDER BY created_utc DESC, intent_id ASC")) {
            ps.setString(1, from.toString());
            inFlight.addAll(readAll(ps));
        }
        for (PayIntent existing : inFlight) {
            boolean reusable =
                    (existing.state() == PayIntentState.PENDING
                                    || existing.state() == PayIntentState.AWAITING_CONFIRM)
                            && existing.to().equals(to)
                            && existing.amountMinor() == amountMinor
                            && existing.currencyId().equals(currencyId);
            if (reusable) {
                return CreateOutcome.reused(existing);
            }
        }
        if (!inFlight.isEmpty()) {
            return CreateOutcome.locked(inFlight.get(0));
        }

        UUID intentId = UUID.randomUUID();
        String key = "player-pay-" + intentId;
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO pay_intent(intent_id, idempotency_key, from_uuid, to_uuid,"
                                + " amount_minor, currency_id, reason, state, created_utc,"
                                + " execute_after_utc, confirmed_utc, updated_utc, operation_id, last_error)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, NULL, ?, NULL, NULL)")) {
            ps.setString(1, intentId.toString());
            ps.setString(2, key);
            ps.setString(3, from.toString());
            ps.setString(4, to.toString());
            ps.setLong(5, amountMinor);
            ps.setString(6, currencyId);
            ps.setString(7, reason);
            ps.setLong(8, now);
            ps.setLong(9, executeAfter);
            ps.setLong(10, now);
            ps.executeUpdate();
        }
        PayIntent created =
                new PayIntent(
                        intentId,
                        key,
                        from,
                        to,
                        amountMinor,
                        currencyId,
                        reason,
                        PayIntentState.PENDING,
                        now,
                        executeAfter,
                        null,
                        now,
                        null,
                        null);
        return CreateOutcome.created(created);
    }

    private Optional<PayIntent> findLocked(String intentId) throws SQLException {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT " + SELECT_COLUMNS + " FROM pay_intent WHERE intent_id = ?")) {
            ps.setString(1, intentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        }
    }

    private static List<PayIntent> readAll(PreparedStatement ps) throws SQLException {
        List<PayIntent> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(read(rs));
            }
        }
        return List.copyOf(out);
    }

    static PayIntent read(ResultSet rs) throws SQLException {
        long confirmed = rs.getLong("confirmed_utc");
        Long confirmedUtc = rs.wasNull() ? null : confirmed;
        return new PayIntent(
                UUID.fromString(rs.getString("intent_id")),
                rs.getString("idempotency_key"),
                UUID.fromString(rs.getString("from_uuid")),
                UUID.fromString(rs.getString("to_uuid")),
                rs.getLong("amount_minor"),
                rs.getString("currency_id"),
                rs.getString("reason"),
                PayIntentState.valueOf(rs.getString("state")),
                rs.getLong("created_utc"),
                rs.getLong("execute_after_utc"),
                confirmedUtc,
                rs.getLong("updated_utc"),
                rs.getString("operation_id"),
                rs.getString("last_error"));
    }
}
