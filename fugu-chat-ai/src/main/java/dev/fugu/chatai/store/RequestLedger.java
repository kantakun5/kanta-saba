package dev.fugu.chatai.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Request ledger ({@code chat_requests}; additional-design section 3): acceptance-time fixed
 * values, the durable {@code ACCEPTED -> SENT} step before any send, the single-transaction
 * success commit, and fail-closed failure/restart reconciliation. A request is settled
 * exactly once; an already {@code COMMITTED} request is read back, never re-executed.
 *
 * <p>Boolean results are definite outcomes of the transaction: {@code false} means nothing
 * was committed for this call (identity/generation/consent mismatch or an already terminal
 * request). Database faults and unknown COMMIT outcomes complete the future exceptionally
 * instead, so callers can keep the request closed and reconcile from the durable row.
 */
public final class RequestLedger {

    public enum Status {
        ACCEPTED,
        SENT,
        COMMITTED,
        FAILED,
        CANCELLED,
        UNKNOWN
    }

    /** Acceptance-fixed identity/generations; {@code dayKey} is never recomputed later. */
    public record AcceptedRequest(
            String requestId,
            UUID playerId,
            String dayKey,
            long loginGeneration,
            long historyGeneration,
            String configGeneration,
            String provider,
            String consentId,
            String policyHash,
            Status status,
            long createdAtMs,
            long updatedAtMs) {}

    /** Parameters of the atomic success commit (one serial DB transaction). */
    public record CommitSuccess(
            AcceptedRequest accepted,
            String userText,
            String assistantText,
            boolean saveHistory) {}

    /**
     * Thrown (inside the reserve transaction, so nothing is inserted) when the durable
     * per-player daily count — committed successes plus unresolved accepted slots for the
     * acceptance day — already reaches the caller's limit. Callers detect it through the
     * future's cause chain.
     */
    public static final class DailyLimitExceededException extends RuntimeException {
        public DailyLimitExceededException() {
            super("daily limit exceeded");
        }

        public DailyLimitExceededException(String message) {
            super(message);
        }
    }

    static final int MAX_COMPLETE_TURNS = 100;

    private final ChatAiDatabase database;

    public RequestLedger(ChatAiDatabase database) {
        this.database = database;
    }

    /** Durably reserves the request row without a durable daily-limit check (unlimited). */
    public CompletableFuture<AcceptedRequest> reserveAsync(AcceptedRequest accepted) {
        return reserveAsync(accepted, Integer.MAX_VALUE);
    }

    /**
     * Durably reserves the request row in the serial transaction, additionally enforcing the
     * per-player daily limit from durable state (additional-design section 3.3): committed
     * successes ({@code chat_usage} for the acceptance day) plus unresolved accepted slots
     * ({@code ACCEPTED}/{@code SENT}/{@code UNKNOWN} rows for the same player/day) must be
     * below the effective limit ({@code dailyLimit <= 0} counts as 1;
     * {@code Integer.MAX_VALUE} skips the check). An already-known request id is read back
     * after identity verification without re-checking the limit. On rejection nothing is
     * inserted and the future fails with {@link DailyLimitExceededException} in its cause chain.
     */
    public CompletableFuture<AcceptedRequest> reserveAsync(AcceptedRequest accepted, int dailyLimit) {
        if (accepted == null || isBlank(accepted.requestId()) || accepted.playerId() == null) {
            return failedFuture(new IllegalArgumentException("accepted request is incomplete"));
        }
        int effectiveLimit = dailyLimit <= 0 ? 1 : dailyLimit;
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<AcceptedRequest> existing = load(conn, accepted);
                                    if (existing.isPresent()) {
                                        if (!sameIdentity(existing.get(), accepted)) {
                                            throw new IllegalStateException(
                                                    "request_id already reserved with different fixed values");
                                        }
                                        return existing.get();
                                    }
                                    if (effectiveLimit != Integer.MAX_VALUE) {
                                        enforceDailyLimit(conn, accepted, effectiveLimit);
                                    }
                                    long nowMs =
                                            accepted.createdAtMs() > 0
                                                    ? accepted.createdAtMs()
                                                    : System.currentTimeMillis();
                                    String sql =
                                            "INSERT INTO chat_requests(request_id, player_uuid, day_key,"
                                                    + " login_generation, history_generation, config_generation,"
                                                    + " provider, consent_id, policy_hash, status,"
                                                    + " created_at_ms, updated_at_ms)"
                                                    + " VALUES(?,?,?,?,?,?,?,?,?,'ACCEPTED',?,?)";
                                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                        ps.setString(1, accepted.requestId());
                                        ps.setString(2, accepted.playerId().toString());
                                        ps.setString(3, nullToEmpty(accepted.dayKey()));
                                        ps.setLong(4, accepted.loginGeneration());
                                        ps.setLong(5, accepted.historyGeneration());
                                        ps.setString(6, nullToEmpty(accepted.configGeneration()));
                                        ps.setString(7, nullToEmpty(accepted.provider()));
                                        ps.setString(8, nullToEmpty(accepted.consentId()));
                                        ps.setString(9, nullToEmpty(accepted.policyHash()));
                                        ps.setLong(10, nowMs);
                                        ps.setLong(11, nowMs);
                                        ps.executeUpdate();
                                    }
                                    return withStatus(accepted, Status.ACCEPTED, nowMs, nowMs);
                                }));
    }

    /**
     * Durable daily-slot accounting for one acceptance: committed successes from
     * {@code chat_usage} plus this player's unresolved rows for the same day. COMMITTED rows
     * are counted only through {@code chat_usage} (never double-counted here), and terminal
     * FAILED/CANCELLED rows hold no slot.
     */
    private static void enforceDailyLimit(Connection conn, AcceptedRequest accepted, int effectiveLimit)
            throws SQLException {
        String playerUuid = accepted.playerId().toString();
        String dayKey = nullToEmpty(accepted.dayKey());
        long usageCount = 0L;
        String usageSql = "SELECT count FROM chat_usage WHERE player_uuid=? AND day_key=?";
        try (PreparedStatement ps = conn.prepareStatement(usageSql)) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    usageCount = rs.getLong(1);
                }
            }
        }
        long pendingCount = 0L;
        String pendingSql =
                "SELECT COUNT(*) FROM chat_requests WHERE player_uuid=? AND day_key=?"
                        + " AND status IN ('ACCEPTED','SENT','UNKNOWN')";
        try (PreparedStatement ps = conn.prepareStatement(pendingSql)) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    pendingCount = rs.getLong(1);
                }
            }
        }
        if (usageCount + pendingCount >= effectiveLimit) {
            throw new DailyLimitExceededException();
        }
    }

    /**
     * Persists {@code SENT} before the irreversible handoff. {@code SENT} alone does not prove
     * a send happened; unknown send state is reconciled, never resent.
     */
    public CompletableFuture<Boolean> markSentAsync(String requestId, UUID playerId) {
        if (isBlank(requestId) || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<AcceptedRequest> loaded = loadById(conn, requestId, playerId);
                                    if (loaded.isEmpty()) {
                                        return false;
                                    }
                                    Status status = loaded.get().status();
                                    if (status == Status.SENT) {
                                        return true;
                                    }
                                    if (status != Status.ACCEPTED) {
                                        return false;
                                    }
                                    String sql =
                                            "UPDATE chat_requests SET status='SENT', updated_at_ms=?"
                                                    + " WHERE request_id=? AND player_uuid=? AND status='ACCEPTED'";
                                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                        ps.setLong(1, System.currentTimeMillis());
                                        ps.setString(2, requestId);
                                        ps.setString(3, playerId.toString());
                                        return ps.executeUpdate() == 1;
                                    }
                                }));
    }

    /**
     * One TX: verify the still-valid unsettled {@code SENT} request, mark {@code COMMITTED},
     * optionally insert the user+assistant pair, prune beyond 100 complete turns, and increment
     * the acceptance-day usage count. (Budget confirmation is a separate step; see below.)
     *
     * <p>The budget reservation is deliberately not confirmed here: this record carries no
     * provider-verified usage, and success must not be coupled to cost release. The caller
     * confirms verifiable actuals through {@code BudgetLedger.confirmAsync} afterwards;
     * until then the reservation stays held (fail-closed). An already {@code COMMITTED}
     * request with a matching identity reads back {@code true} without re-inserting,
     * re-counting or re-billing.
     */
    public CompletableFuture<Boolean> commitSuccessAsync(CommitSuccess commit) {
        if (commit == null || commit.accepted() == null) {
            return CompletableFuture.completedFuture(false);
        }
        AcceptedRequest accepted = commit.accepted();
        if (isBlank(accepted.requestId()) || accepted.playerId() == null) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> commitSuccessInTransaction(conn, commit, accepted)));
    }

    private Boolean commitSuccessInTransaction(Connection conn, CommitSuccess commit, AcceptedRequest accepted)
            throws Exception {
        Optional<AcceptedRequest> loaded = loadById(conn, accepted.requestId(), accepted.playerId());
        if (loaded.isEmpty() || !sameIdentity(loaded.get(), accepted)) {
            return false;
        }
        Status storedStatus = loaded.get().status();
        if (storedStatus == Status.COMMITTED) {
            return true;
        }
        if (storedStatus != Status.SENT) {
            return false;
        }
        long nowMs = System.currentTimeMillis();
        long currentHistoryGeneration =
                ChatAiDatabase.readHistoryGeneration(conn, accepted.playerId());
        if (currentHistoryGeneration != accepted.historyGeneration()) {
            return false;
        }
        if (!consentStillValid(conn, accepted, nowMs)) {
            return false;
        }
        String update =
                "UPDATE chat_requests SET status='COMMITTED', updated_at_ms=?"
                        + " WHERE request_id=? AND player_uuid=? AND status='SENT'";
        try (PreparedStatement ps = conn.prepareStatement(update)) {
            ps.setLong(1, nowMs);
            ps.setString(2, accepted.requestId());
            ps.setString(3, accepted.playerId().toString());
            if (ps.executeUpdate() != 1) {
                return false;
            }
        }
        if (commit.saveHistory()) {
            insertPair(
                    conn,
                    accepted.playerId(),
                    accepted.requestId(),
                    accepted.dayKey(),
                    commit.userText(),
                    commit.assistantText(),
                    nowMs);
            ChatAiDatabase.pruneCompleteTurns(conn, accepted.playerId(), MAX_COMPLETE_TURNS);
        }
        String usage =
                "INSERT INTO chat_usage(player_uuid, day_key, count) VALUES(?,?,1)"
                        + " ON CONFLICT(player_uuid, day_key) DO UPDATE SET count=count+1";
        try (PreparedStatement ps = conn.prepareStatement(usage)) {
            ps.setString(1, accepted.playerId().toString());
            ps.setString(2, nullToEmpty(accepted.dayKey()));
            ps.executeUpdate();
        }
        return true;
    }

    private static boolean consentStillValid(Connection conn, AcceptedRequest accepted, long nowMs)
            throws SQLException {
        if (isBlank(accepted.consentId()) || isBlank(accepted.policyHash())) {
            return false;
        }
        String sql =
                "SELECT policy_hash, expires_at_ms FROM chat_consents"
                        + " WHERE player_uuid=? AND consent_id=? AND revoked_at_ms IS NULL";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accepted.playerId().toString());
            ps.setString(2, accepted.consentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                return accepted.policyHash().equals(rs.getString(1)) && rs.getLong(2) > nowMs;
            }
        }
    }

    static void insertPair(
            Connection conn,
            UUID playerId,
            String requestId,
            String dayKey,
            String userText,
            String assistantText,
            long createdAtMs)
            throws SQLException {
        String sql =
                "INSERT INTO chat_messages(player_uuid, request_id, role, content, day_key, created_at_ms)"
                        + " VALUES(?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerId.toString());
            ps.setString(2, requestId);
            ps.setString(3, StoredMessage.Role.USER.dbValue());
            ps.setString(4, userText == null ? "" : userText);
            ps.setString(5, nullToEmpty(dayKey));
            ps.setLong(6, createdAtMs);
            ps.executeUpdate();
            ps.setString(3, StoredMessage.Role.ASSISTANT.dbValue());
            ps.setString(4, assistantText == null ? "" : assistantText);
            ps.executeUpdate();
        }
    }

    /**
     * {@code billingProvenNone=true} settles as {@code FAILED} (budget released); otherwise
     * {@code UNKNOWN} (budget held as {@code UNKNOWN_PENDING}). Neither writes history or a
     * success count.
     */
    public CompletableFuture<Boolean> failAsync(String requestId, UUID playerId, boolean billingProvenNone) {
        if (isBlank(requestId) || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<AcceptedRequest> loaded = loadById(conn, requestId, playerId);
                                    if (loaded.isEmpty()) {
                                        return false;
                                    }
                                    Status status = loaded.get().status();
                                    if (isTerminal(status)) {
                                        return false;
                                    }
                                    long nowMs = System.currentTimeMillis();
                                    String target = billingProvenNone ? "FAILED" : "UNKNOWN";
                                    String sql =
                                            "UPDATE chat_requests SET status=?, updated_at_ms=?"
                                                    + " WHERE request_id=? AND player_uuid=?"
                                                    + " AND status IN ('ACCEPTED','SENT')";
                                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                        ps.setString(1, target);
                                        ps.setLong(2, nowMs);
                                        ps.setString(3, requestId);
                                        ps.setString(4, playerId.toString());
                                        if (ps.executeUpdate() != 1) {
                                            return false;
                                        }
                                    }
                                    settleBudgetForFailure(conn, requestId, billingProvenNone, nowMs);
                                    return true;
                                }));
    }

    /** Cancels only requests proven not sent; anything else stays {@code UNKNOWN}. */
    public CompletableFuture<Boolean> cancelNotSentAsync(String requestId, UUID playerId) {
        if (isBlank(requestId) || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<AcceptedRequest> loaded = loadById(conn, requestId, playerId);
                                    if (loaded.isEmpty()) {
                                        return false;
                                    }
                                    if (loaded.get().status() == Status.CANCELLED) {
                                        return true;
                                    }
                                    if (loaded.get().status() != Status.ACCEPTED) {
                                        return false;
                                    }
                                    long nowMs = System.currentTimeMillis();
                                    String sql =
                                            "UPDATE chat_requests SET status='CANCELLED', updated_at_ms=?"
                                                    + " WHERE request_id=? AND player_uuid=? AND status='ACCEPTED'";
                                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                        ps.setLong(1, nowMs);
                                        ps.setString(2, requestId);
                                        ps.setString(3, playerId.toString());
                                        if (ps.executeUpdate() != 1) {
                                            return false;
                                        }
                                    }
                                    settleBudgetForFailure(conn, requestId, true, nowMs);
                                    return true;
                                }));
    }

    public CompletableFuture<Optional<AcceptedRequest>> findAsync(String requestId, UUID playerId) {
        if (isBlank(requestId) || playerId == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return database.callSerial(() -> loadById(database.connection(), requestId, playerId));
    }

    /** Startup reconciliation: proven-not-sent to {@code CANCELLED}, unknown sends stay closed. */
    public CompletableFuture<Void> reconcileOnStartupAsync() {
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    long nowMs = System.currentTimeMillis();
                                    List<AcceptedRequest> accepted = loadByStatus(conn, Status.ACCEPTED);
                                    List<AcceptedRequest> sent = loadByStatus(conn, Status.SENT);
                                    Set<String> scopes = new HashSet<>();
                                    for (AcceptedRequest request : accepted) {
                                        cancelAccepted(conn, request, nowMs, scopes);
                                    }
                                    for (AcceptedRequest request : sent) {
                                        markUnknown(conn, request, nowMs, scopes);
                                    }
                                    for (String scopeKey : scopes) {
                                        String[] parts = scopeKey.split("\\|", 2);
                                        BudgetLedger.recomputeLedger(conn, parts[0], parts[1]);
                                    }
                                    return null;
                                }));
    }

    private void cancelAccepted(
            Connection conn, AcceptedRequest request, long nowMs, Set<String> scopes) throws SQLException {
        String sql =
                "UPDATE chat_requests SET status='CANCELLED', updated_at_ms=?"
                        + " WHERE request_id=? AND status='ACCEPTED'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            ps.setString(2, request.requestId());
            if (ps.executeUpdate() == 1) {
                settleBudgetForFailure(conn, request.requestId(), true, nowMs, scopes);
            }
        }
    }

    private void markUnknown(
            Connection conn, AcceptedRequest request, long nowMs, Set<String> scopes) throws SQLException {
        String sql =
                "UPDATE chat_requests SET status='UNKNOWN', updated_at_ms=?"
                        + " WHERE request_id=? AND status='SENT'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            ps.setString(2, request.requestId());
            if (ps.executeUpdate() == 1) {
                settleBudgetForFailure(conn, request.requestId(), false, nowMs, scopes);
            }
        }
    }

    private void settleBudgetForFailure(
            Connection conn, String requestId, boolean billingProvenNone, long nowMs) throws SQLException {
        settleBudgetForFailure(conn, requestId, billingProvenNone, nowMs, null);
    }

    private void settleBudgetForFailure(
            Connection conn,
            String requestId,
            boolean billingProvenNone,
            long nowMs,
            Set<String> scopes)
            throws SQLException {
        Optional<BudgetLedger.Reservation> reservation =
                BudgetLedger.loadReservation(conn, requestId);
        if (reservation.isEmpty()) {
            return;
        }
        BudgetLedger.Reservation loaded = reservation.get();
        if (billingProvenNone) {
            if (loaded.status() == BudgetLedger.Status.RESERVED
                    || loaded.status() == BudgetLedger.Status.UNKNOWN_PENDING) {
                BudgetLedger.updateReservationStatus(
                        conn, requestId, BudgetLedger.Status.RELEASED, nowMs);
            }
        } else if (loaded.status() == BudgetLedger.Status.RESERVED) {
            BudgetLedger.updateReservationStatus(
                    conn, requestId, BudgetLedger.Status.UNKNOWN_PENDING, nowMs);
        }
        if (scopes != null) {
            scopes.add(loaded.dayKey() + "|" + loaded.budgetScope());
        } else {
            BudgetLedger.recomputeLedger(conn, loaded.dayKey(), loaded.budgetScope());
        }
    }

    public ChatAiDatabase database() {
        return database;
    }

    // ------------------------------------------------------------------
    // Row helpers.
    // ------------------------------------------------------------------

    static boolean isTerminal(Status status) {
        return status == Status.COMMITTED
                || status == Status.FAILED
                || status == Status.CANCELLED
                || status == Status.UNKNOWN;
    }

    static boolean sameIdentity(AcceptedRequest stored, AcceptedRequest candidate) {
        return stored.requestId().equals(candidate.requestId())
                && stored.playerId().equals(candidate.playerId())
                && nullToEmpty(stored.dayKey()).equals(nullToEmpty(candidate.dayKey()))
                && stored.loginGeneration() == candidate.loginGeneration()
                && stored.historyGeneration() == candidate.historyGeneration()
                && nullToEmpty(stored.configGeneration()).equals(nullToEmpty(candidate.configGeneration()))
                && nullToEmpty(stored.provider()).equals(nullToEmpty(candidate.provider()))
                && nullToEmpty(stored.consentId()).equals(nullToEmpty(candidate.consentId()))
                && nullToEmpty(stored.policyHash()).equals(nullToEmpty(candidate.policyHash()));
    }

    private static AcceptedRequest withStatus(
            AcceptedRequest accepted, Status status, long createdAtMs, long updatedAtMs) {
        return new AcceptedRequest(
                accepted.requestId(),
                accepted.playerId(),
                accepted.dayKey(),
                accepted.loginGeneration(),
                accepted.historyGeneration(),
                accepted.configGeneration(),
                accepted.provider(),
                accepted.consentId(),
                accepted.policyHash(),
                status,
                createdAtMs,
                updatedAtMs);
    }

    private static Optional<AcceptedRequest> load(Connection conn, AcceptedRequest accepted)
            throws SQLException {
        return loadById(conn, accepted.requestId(), accepted.playerId());
    }

    static Optional<AcceptedRequest> loadById(Connection conn, String requestId, UUID playerId)
            throws SQLException {
        String sql =
                "SELECT request_id, player_uuid, day_key, login_generation, history_generation,"
                        + " config_generation, provider, consent_id, policy_hash, status,"
                        + " created_at_ms, updated_at_ms FROM chat_requests"
                        + " WHERE request_id=? AND player_uuid=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, requestId);
            ps.setString(2, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        }
    }

    private static List<AcceptedRequest> loadByStatus(Connection conn, Status status) throws SQLException {
        String sql =
                "SELECT request_id, player_uuid, day_key, login_generation, history_generation,"
                        + " config_generation, provider, consent_id, policy_hash, status,"
                        + " created_at_ms, updated_at_ms FROM chat_requests WHERE status=?";
        List<AcceptedRequest> requests = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    requests.add(map(rs));
                }
            }
        }
        return requests;
    }

    private static AcceptedRequest map(ResultSet rs) throws SQLException {
        return new AcceptedRequest(
                rs.getString("request_id"),
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("day_key"),
                rs.getLong("login_generation"),
                rs.getLong("history_generation"),
                rs.getString("config_generation"),
                rs.getString("provider"),
                rs.getString("consent_id"),
                rs.getString("policy_hash"),
                Status.valueOf(rs.getString("status")),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable failure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(failure);
        return future;
    }
}
