package dev.fugu.chatai.store;

import dev.fugu.chatai.ChatAiConfig;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Durable budget ledger (additional-design section 4): whole-server daily caps, per-request
 * reservations fixed at acceptance (scope, rate revision, currency and cost unit are never
 * recomputed from later config), and settle-only-on-verifiable-usage semantics. Unreadable or
 * unwritable ledger state fails closed: the route stays off.
 *
 * <p>Cap accounting counts, per acceptance day and scope, confirmed actuals plus the reserved
 * amounts of {@code RESERVED}/{@code UNKNOWN_PENDING} reservations; {@code RELEASED} counts
 * zero. The aggregate {@code chat_budget_ledger} row is recomputed from the reservation rows
 * inside the same transaction as every transition.
 *
 * <p>Cost expectations are recomputed at confirm time from the rates stored on the reservation
 * row itself, never from current config. Config carries no currency code, so the stored
 * currency/unit pair is the fixed unit system {@code MICROS}/{@code micros}; scopes and rate
 * revisions keep different billings apart and are never mixed.
 */
public final class BudgetLedger {

    public enum Status {
        RESERVED,
        CONFIRMED,
        RELEASED,
        UNKNOWN_PENDING
    }

    public record Reservation(
            String requestId,
            String dayKey,
            String provider,
            String budgetScope,
            String rateRevisionId,
            String currencyCode,
            String costUnit,
            long reservedRequests,
            long reservedInputTokens,
            long reservedOutputTokens,
            long reservedCostMicros,
            Long actualInputTokens,
            Long actualOutputTokens,
            Long actualCostMicros,
            Status status,
            long createdAtMs,
            long updatedAtMs) {}

    /** Upper-bound estimate over ALL messages, framing and the maximum completion. */
    public record Estimate(long inputTokensUpperBound, long outputTokensUpperBound, long costMicrosUpperBound) {}

    static final String CURRENCY_CODE = "MICROS";
    static final String COST_UNIT = "micros";
    private static final long MICROS_PER_MTOK = 1_000_000L;

    private final ChatAiDatabase database;
    private volatile ChatAiConfig config;

    public BudgetLedger(ChatAiDatabase database) {
        this(database, ChatAiConfig.defaults());
    }

    /**
     * Creates a ledger bound to {@code config} for cap/rate decisions. The L0 single-argument
     * constructor binds the (disabled) defaults instead, so reservations fail closed until the
     * running config is wired in here or via {@link #updateConfig(ChatAiConfig)}.
     */
    public BudgetLedger(ChatAiDatabase database, ChatAiConfig config) {
        this.database = database;
        this.config = config == null ? ChatAiConfig.defaults() : config;
    }

    public ChatAiDatabase database() {
        return database;
    }

    /** The config currently used for cap/rate decisions at reservation time. */
    public ChatAiConfig config() {
        return config;
    }

    /** Rebinds cap/rate decisions (reload). Stored reservations keep their fixed rates. */
    public void updateConfig(ChatAiConfig newConfig) {
        this.config = newConfig == null ? ChatAiConfig.defaults() : newConfig;
    }

    /** Route gate: budget enabled and, for external, a positive cost cap and both rates. */
    public static boolean externalBudgetReady(ChatAiConfig config) {
        if (config == null || config.budget() == null || config.sarashina() == null) {
            return false;
        }
        ChatAiConfig.Budget budget = config.budget();
        return budget.enabled()
                && config.sarashina().externalEnabled()
                && capsConfigured(budget)
                && budget.maxCostMicrosPerDay() > 0
                && budget.inputCostMicrosPerMtok() > 0
                && budget.outputCostMicrosPerMtok() > 0;
    }

    /** Route gate for the verified-local path (cost treated as zero, still ledgered). */
    public static boolean localBudgetReady(ChatAiConfig config) {
        if (config == null || config.budget() == null || config.local() == null) {
            return false;
        }
        ChatAiConfig.Budget budget = config.budget();
        return budget.enabled() && config.local().allowVerifiedLocal() && capsConfigured(budget);
    }

    private static boolean capsConfigured(ChatAiConfig.Budget budget) {
        return budget.maxRequestsPerDay() > 0
                && budget.maxInputTokensPerDay() > 0
                && budget.maxOutputTokensPerDay() > 0;
    }

    /**
     * Computes the grounded upper bound for one request. Input tokens are bounded by the total
     * UTF-8 byte count of every message text (each token consumes at least one byte in a
     * byte-level stream) plus a fixed framing allowance per message and priming. Output is
     * the configured maximum completion. External cost applies the configured per-Mtok rates
     * with ceiling rounding. Uncomputable inputs (unknown provider, negative rates, overflow)
     * throw {@link IllegalArgumentException} so the caller fails closed.
     */
    public Estimate estimate(ChatAiConfig config, String provider, List<String> messageTexts) {
        if (config == null) {
            throw new IllegalArgumentException("budget estimate requires a config");
        }
        String normalizedProvider = normalizeProvider(provider);
        if (normalizedProvider == null) {
            throw new IllegalArgumentException("unknown budget provider");
        }
        if (messageTexts == null || messageTexts.isEmpty()) {
            throw new IllegalArgumentException("budget estimate requires at least one message");
        }
        if (config.request() == null) {
            throw new IllegalArgumentException("budget estimate requires request config");
        }
        long outputUpperBound = config.request().maxCompletionTokens();
        if (outputUpperBound <= 0) {
            throw new IllegalArgumentException("max completion tokens must be positive");
        }
        long inputBytes = 0L;
        try {
            for (String text : messageTexts) {
                if (text == null) {
                    throw new IllegalArgumentException("message text must not be null");
                }
                inputBytes = Math.addExact(inputBytes, text.getBytes(StandardCharsets.UTF_8).length);
            }
            long inputUpperBound =
                    Math.addExact(
                            Math.addExact(inputBytes, 16L),
                            Math.multiplyExact(8L, (long) messageTexts.size()));
            long costUpperBound = 0L;
            if ("sarashina".equals(normalizedProvider)) {
                if (config.budget() == null) {
                    throw new IllegalArgumentException("external estimate requires budget config");
                }
                long inputRate = config.budget().inputCostMicrosPerMtok();
                long outputRate = config.budget().outputCostMicrosPerMtok();
                if (inputRate < 0 || outputRate < 0) {
                    throw new IllegalArgumentException("budget rates must not be negative");
                }
                costUpperBound =
                        expectedCostMicros(inputUpperBound, outputUpperBound, inputRate, outputRate);
            }
            return new Estimate(inputUpperBound, outputUpperBound, costUpperBound);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("budget estimate overflow", overflow);
        }
    }

    /** Durably reserves request/token/cost units for the acceptance day, or returns empty. */
    public CompletableFuture<Optional<Reservation>> reserveAsync(
            RequestLedger.AcceptedRequest accepted, Estimate estimate) {
        if (accepted == null
                || estimate == null
                || isBlank(accepted.requestId())
                || isBlank(accepted.dayKey())
                || isBlank(accepted.provider())
                || estimate.inputTokensUpperBound() < 0
                || estimate.outputTokensUpperBound() < 0
                || estimate.costMicrosUpperBound() < 0) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String provider = normalizeProvider(accepted.provider());
        String scope = scopeFor(provider);
        if (provider == null || scope == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        ChatAiConfig snapshot = config;
        if ("sarashina".equals(provider) && !externalBudgetReady(snapshot)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if ("local".equals(provider) && !localBudgetReady(snapshot)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn ->
                                        reserveInTransaction(
                                                conn, accepted, estimate, provider, scope, snapshot)));
    }

    private Optional<Reservation> reserveInTransaction(
            Connection conn,
            RequestLedger.AcceptedRequest accepted,
            Estimate estimate,
            String provider,
            String scope,
            ChatAiConfig snapshot)
            throws Exception {
        ChatAiConfig.Budget budget = snapshot.budget();
        long inputRate =
                "sarashina".equals(provider) ? budget.inputCostMicrosPerMtok() : 0L;
        long outputRate =
                "sarashina".equals(provider) ? budget.outputCostMicrosPerMtok() : 0L;
        String rateRevisionId =
                rateRevisionId(provider, scope, inputRate, outputRate, budget.maxCostMicrosPerDay());

        Optional<Reservation> existing = loadReservation(conn, accepted.requestId());
        if (existing.isPresent()) {
            Reservation reservation = existing.get();
            boolean sameIdentity =
                    accepted.dayKey().equals(reservation.dayKey())
                            && provider.equals(reservation.provider())
                            && scope.equals(reservation.budgetScope());
            if (!sameIdentity || reservation.status() == Status.RELEASED) {
                return Optional.empty();
            }
            return existing;
        }

        long[] used = effectiveSums(conn, accepted.dayKey(), scope);
        boolean withinCaps;
        try {
            withinCaps =
                    Math.addExact(used[0], 1L) <= budget.maxRequestsPerDay()
                            && Math.addExact(used[1], estimate.inputTokensUpperBound())
                                    <= budget.maxInputTokensPerDay()
                            && Math.addExact(used[2], estimate.outputTokensUpperBound())
                                    <= budget.maxOutputTokensPerDay()
                            && Math.addExact(used[3], estimate.costMicrosUpperBound())
                                    <= budget.maxCostMicrosPerDay();
        } catch (ArithmeticException overflow) {
            withinCaps = false;
        }
        if (!withinCaps) {
            return Optional.empty();
        }

        long nowMs = System.currentTimeMillis();
        long reservedCost = "local".equals(provider) ? 0L : estimate.costMicrosUpperBound();
        String sql =
                "INSERT INTO chat_budget_reservations(request_id, day_key, provider, budget_scope,"
                        + " rate_revision_id, currency_code, cost_unit, rate_input_micros_per_mtok,"
                        + " rate_output_micros_per_mtok, reserved_requests, reserved_input_tokens,"
                        + " reserved_output_tokens, reserved_cost_micros, actual_input_tokens,"
                        + " actual_output_tokens, actual_cost_micros, status, created_at_ms, updated_at_ms)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,NULL,NULL,NULL,'RESERVED',?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accepted.requestId());
            ps.setString(2, accepted.dayKey());
            ps.setString(3, provider);
            ps.setString(4, scope);
            ps.setString(5, rateRevisionId);
            ps.setString(6, CURRENCY_CODE);
            ps.setString(7, COST_UNIT);
            ps.setLong(8, inputRate);
            ps.setLong(9, outputRate);
            ps.setLong(10, 1L);
            ps.setLong(11, estimate.inputTokensUpperBound());
            ps.setLong(12, estimate.outputTokensUpperBound());
            ps.setLong(13, reservedCost);
            ps.setLong(14, nowMs);
            ps.setLong(15, nowMs);
            ps.executeUpdate();
        }
        recomputeLedger(conn, accepted.dayKey(), scope);
        return loadReservation(conn, accepted.requestId());
    }

    /** Confirms only provider-verified actuals; missing/over-reservation goes UNKNOWN_PENDING. */
    public CompletableFuture<Boolean> confirmAsync(
            String requestId, long actualInputTokens, long actualOutputTokens, long actualCostMicros) {
        if (isBlank(requestId) || actualInputTokens < 0 || actualOutputTokens < 0 || actualCostMicros < 0) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn ->
                                        confirmInTransaction(
                                                conn, requestId, actualInputTokens, actualOutputTokens,
                                                actualCostMicros)));
    }

    private Boolean confirmInTransaction(
            Connection conn,
            String requestId,
            long actualInputTokens,
            long actualOutputTokens,
            long actualCostMicros)
            throws Exception {
        Optional<Reservation> loaded = loadReservation(conn, requestId);
        if (loaded.isEmpty()) {
            return false;
        }
        Reservation reservation = loaded.get();
        if (reservation.status() == Status.CONFIRMED) {
            boolean sameActuals =
                    reservation.actualInputTokens() != null
                            && reservation.actualInputTokens() == actualInputTokens
                            && reservation.actualOutputTokens() != null
                            && reservation.actualOutputTokens() == actualOutputTokens
                            && reservation.actualCostMicros() != null
                            && reservation.actualCostMicros() == actualCostMicros;
            return sameActuals;
        }
        if (reservation.status() == Status.RELEASED) {
            return false;
        }
        long nowMs = System.currentTimeMillis();
        StoredRates rates = loadStoredRates(conn, requestId);
        boolean verifiable =
                actualInputTokens <= reservation.reservedInputTokens()
                        && actualOutputTokens <= reservation.reservedOutputTokens();
        long expectedCost = -1L;
        if (verifiable) {
            try {
                expectedCost =
                        expectedCostMicros(
                                actualInputTokens, actualOutputTokens, rates.inputRate(), rates.outputRate());
            } catch (ArithmeticException overflow) {
                verifiable = false;
            }
        }
        if (!verifiable || expectedCost != actualCostMicros) {
            // Hold the reservation for reconciliation; never round actuals up to the reservation.
            updateReservationStatus(conn, requestId, Status.UNKNOWN_PENDING, nowMs);
            recomputeLedger(conn, reservation.dayKey(), reservation.budgetScope());
            return false;
        }
        String sql =
                "UPDATE chat_budget_reservations SET status='CONFIRMED', actual_input_tokens=?,"
                        + " actual_output_tokens=?, actual_cost_micros=?, updated_at_ms=?"
                        + " WHERE request_id=? AND status IN ('RESERVED','UNKNOWN_PENDING')";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, actualInputTokens);
            ps.setLong(2, actualOutputTokens);
            ps.setLong(3, actualCostMicros);
            ps.setLong(4, nowMs);
            ps.setString(5, requestId);
            if (ps.executeUpdate() != 1) {
                return false;
            }
        }
        recomputeLedger(conn, reservation.dayKey(), reservation.budgetScope());
        return true;
    }

    /** Releases only when zero billing is proven; otherwise the reservation is held. */
    public CompletableFuture<Boolean> releaseAsync(String requestId) {
        if (isBlank(requestId)) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<Reservation> loaded = loadReservation(conn, requestId);
                                    if (loaded.isEmpty()) {
                                        return false;
                                    }
                                    Reservation reservation = loaded.get();
                                    if (reservation.status() == Status.RELEASED) {
                                        return true;
                                    }
                                    if (reservation.status() != Status.RESERVED) {
                                        return false;
                                    }
                                    updateReservationStatus(
                                            conn, requestId, Status.RELEASED, System.currentTimeMillis());
                                    recomputeLedger(conn, reservation.dayKey(), reservation.budgetScope());
                                    return true;
                                }));
    }

    public CompletableFuture<Boolean> markUnknownPendingAsync(String requestId) {
        if (isBlank(requestId)) {
            return CompletableFuture.completedFuture(false);
        }
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    Optional<Reservation> loaded = loadReservation(conn, requestId);
                                    if (loaded.isEmpty()) {
                                        return false;
                                    }
                                    Reservation reservation = loaded.get();
                                    if (reservation.status() == Status.UNKNOWN_PENDING) {
                                        return true;
                                    }
                                    if (reservation.status() != Status.RESERVED) {
                                        return false;
                                    }
                                    updateReservationStatus(
                                            conn, requestId, Status.UNKNOWN_PENDING,
                                            System.currentTimeMillis());
                                    recomputeLedger(conn, reservation.dayKey(), reservation.budgetScope());
                                    return true;
                                }));
    }

    // ------------------------------------------------------------------
    // Shared helpers (also used by RequestLedger transitions, same package).
    // ------------------------------------------------------------------

    static String normalizeProvider(String provider) {
        if (provider == null) {
            return null;
        }
        String normalized = provider.trim().toLowerCase(Locale.ROOT);
        return "local".equals(normalized) || "sarashina".equals(normalized) ? normalized : null;
    }

    static String scopeFor(String normalizedProvider) {
        if ("local".equals(normalizedProvider)) {
            return "local_all";
        }
        if ("sarashina".equals(normalizedProvider)) {
            return "external_all";
        }
        return null;
    }

    static long expectedCostMicros(
            long inputTokens, long outputTokens, long inputRate, long outputRate) {
        BigInteger inputCost = ceilingMicros(inputTokens, inputRate);
        BigInteger outputCost = ceilingMicros(outputTokens, outputRate);
        return inputCost.add(outputCost).longValueExact();
    }

    private static BigInteger ceilingMicros(long tokens, long ratePerMtok) {
        BigInteger product =
                BigInteger.valueOf(tokens).multiply(BigInteger.valueOf(ratePerMtok));
        BigInteger divisor = BigInteger.valueOf(MICROS_PER_MTOK);
        BigInteger[] quotientAndRemainder = product.divideAndRemainder(divisor);
        return quotientAndRemainder[1].signum() == 0
                ? quotientAndRemainder[0]
                : quotientAndRemainder[0].add(BigInteger.ONE);
    }

    private static String rateRevisionId(
            String provider, String scope, long inputRate, long outputRate, long maxCostMicrosPerDay) {
        String material =
                provider + "|" + scope + "|" + inputRate + "|" + outputRate + "|" + maxCostMicrosPerDay;
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return "rev-" + HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private record StoredRates(long inputRate, long outputRate) {}

    private static StoredRates loadStoredRates(Connection conn, String requestId) throws SQLException {
        String sql =
                "SELECT rate_input_micros_per_mtok, rate_output_micros_per_mtok"
                        + " FROM chat_budget_reservations WHERE request_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("budget reservation vanished during confirm");
                }
                return new StoredRates(rs.getLong(1), rs.getLong(2));
            }
        }
    }

    static Optional<Reservation> loadReservation(Connection conn, String requestId) throws SQLException {
        String sql =
                "SELECT request_id, day_key, provider, budget_scope, rate_revision_id,"
                        + " currency_code, cost_unit, reserved_requests, reserved_input_tokens,"
                        + " reserved_output_tokens, reserved_cost_micros, actual_input_tokens,"
                        + " actual_output_tokens, actual_cost_micros, status, created_at_ms, updated_at_ms"
                        + " FROM chat_budget_reservations WHERE request_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long actualInput = rs.getLong("actual_input_tokens");
                Long actualInputTokens = rs.wasNull() ? null : actualInput;
                long actualOutput = rs.getLong("actual_output_tokens");
                Long actualOutputTokens = rs.wasNull() ? null : actualOutput;
                long actualCost = rs.getLong("actual_cost_micros");
                Long actualCostMicros = rs.wasNull() ? null : actualCost;
                return Optional.of(
                        new Reservation(
                                rs.getString("request_id"),
                                rs.getString("day_key"),
                                rs.getString("provider"),
                                rs.getString("budget_scope"),
                                rs.getString("rate_revision_id"),
                                rs.getString("currency_code"),
                                rs.getString("cost_unit"),
                                rs.getLong("reserved_requests"),
                                rs.getLong("reserved_input_tokens"),
                                rs.getLong("reserved_output_tokens"),
                                rs.getLong("reserved_cost_micros"),
                                actualInputTokens,
                                actualOutputTokens,
                                actualCostMicros,
                                Status.valueOf(rs.getString("status")),
                                rs.getLong("created_at_ms"),
                                rs.getLong("updated_at_ms")));
            }
        }
    }

    static void updateReservationStatus(Connection conn, String requestId, Status status, long updatedAtMs)
            throws SQLException {
        String sql = "UPDATE chat_budget_reservations SET status=?, updated_at_ms=? WHERE request_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status.name());
            ps.setLong(2, updatedAtMs);
            ps.setString(3, requestId);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("budget reservation vanished during status update");
            }
        }
    }

    /**
     * Effective consumption for one day/scope: confirmed actuals plus held reservations at
     * their reserved amounts; released reservations count zero.
     *
     * @return {@code [requests, inputTokens, outputTokens, costMicros]}
     */
    static long[] effectiveSums(Connection conn, String dayKey, String budgetScope) throws SQLException {
        String sql =
                "SELECT"
                        + " COALESCE(SUM(CASE WHEN status='RELEASED' THEN 0 ELSE 1 END),0),"
                        + " COALESCE(SUM(CASE WHEN status='CONFIRMED' THEN COALESCE(actual_input_tokens,0)"
                        + " WHEN status IN ('RESERVED','UNKNOWN_PENDING')"
                        + " THEN reserved_input_tokens ELSE 0 END),0),"
                        + " COALESCE(SUM(CASE WHEN status='CONFIRMED' THEN COALESCE(actual_output_tokens,0)"
                        + " WHEN status IN ('RESERVED','UNKNOWN_PENDING')"
                        + " THEN reserved_output_tokens ELSE 0 END),0),"
                        + " COALESCE(SUM(CASE WHEN status='CONFIRMED' THEN COALESCE(actual_cost_micros,0)"
                        + " WHEN status IN ('RESERVED','UNKNOWN_PENDING')"
                        + " THEN reserved_cost_micros ELSE 0 END),0)"
                        + " FROM chat_budget_reservations WHERE day_key=? AND budget_scope=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setString(2, budgetScope);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)};
            }
        }
    }

    /** Recomputes the aggregate ledger row for one day/scope from the reservation rows. */
    static void recomputeLedger(Connection conn, String dayKey, String budgetScope) throws SQLException {
        long[] sums = effectiveSums(conn, dayKey, budgetScope);
        String sql =
                "INSERT INTO chat_budget_ledger(day_key, budget_scope, request_count,"
                        + " input_tokens, output_tokens, cost_micros) VALUES(?,?,?,?,?,?)"
                        + " ON CONFLICT(day_key, budget_scope) DO UPDATE SET"
                        + " request_count=excluded.request_count, input_tokens=excluded.input_tokens,"
                        + " output_tokens=excluded.output_tokens, cost_micros=excluded.cost_micros";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setString(2, budgetScope);
            ps.setLong(3, sums[0]);
            ps.setLong(4, sums[1]);
            ps.setLong(5, sums[2]);
            ps.setLong(6, sums[3]);
            ps.executeUpdate();
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
