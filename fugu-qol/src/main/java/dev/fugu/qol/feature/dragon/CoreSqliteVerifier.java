package dev.fugu.qol.feature.dragon;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Read-only verification against the real FuguCore SQLite database (§4.4 (2)).
 *
 * <p>Every verification opens one connection via
 * {@code jdbc:sqlite:file:<URI-escaped absolute path>?mode=ro} ({@code immutable=1} is forbidden),
 * pins {@code busy_timeout} and {@code query_only}, and runs all reads inside a single
 * {@code BEGIN DEFERRED} read transaction: {@code control_contract} (id=1), the {@code operations}
 * row for the idempotency key, and the exact two {@code postings} legs
 * ({@code system:source/-amount/SOURCE} and {@code player:<uuid>:fugu_coin/+amount/SINK}).
 * {@code SQLITE_BUSY} is retried with exponential backoff up to 3 attempts; mismatches and read
 * failures are returned as {@code confirmed == false} (never thrown) so callers quarantine to
 * {@code UNKNOWN_NEEDS_REVIEW}.
 */
public final class CoreSqliteVerifier {

    public static final int DEFAULT_BUSY_TIMEOUT_MS = 2000;
    public static final int MAX_ATTEMPTS = 3;

    private final Path dbFile;
    private final int busyTimeoutMs;

    /** Fields of one dragon payout dispatch that Core rows must match exactly. */
    public record Basis(
            String idempotencyKey,
            String payloadHash,
            String deploymentId,
            long controlEpoch,
            UUID playerUuid,
            long amountMinor,
            String expectedOperationId) {}

    public record PaidResult(boolean confirmed, String evidenceHash, String detail) {}

    public record UnpaidVoidResult(
            boolean confirmed, String evidenceHash, String detail, long currentEpoch, long operationsCount) {}

    public CoreSqliteVerifier(Path coreDbFile) {
        this(coreDbFile, DEFAULT_BUSY_TIMEOUT_MS);
    }

    public CoreSqliteVerifier(Path coreDbFile, int busyTimeoutMs) {
        this.dbFile = Objects.requireNonNull(coreDbFile, "coreDbFile").toAbsolutePath().normalize();
        if (busyTimeoutMs <= 0) {
            throw new IllegalArgumentException("busyTimeoutMs must be > 0");
        }
        this.busyTimeoutMs = busyTimeoutMs;
    }

    public Path dbFile() {
        return dbFile;
    }

    /** {@code jdbc:sqlite:file:<absolute URI>?mode=ro}; never contains {@code immutable=1}. */
    public static String readOnlyJdbcUrl(Path file) {
        Objects.requireNonNull(file, "file");
        String asciiUri = file.toAbsolutePath().normalize().toUri().toASCIIString();
        String url = "jdbc:sqlite:" + asciiUri + "?mode=ro";
        if (url.contains("immutable")) {
            throw new IllegalStateException("immutable=1 must never be used for Core verification: " + url);
        }
        return url;
    }

    /** Initial PAID determination: the current deployment must also match (§4.4 (2) check 1). */
    public PaidResult verifyPaid(Basis basis) {
        return verifyPaid(basis, true);
    }

    /**
     * @param requireCurrentDeploymentMatch when false (manual {@code CONFIRMED_PAID} resolution after
     *                                      a deployment switch), the operation/deployment/postings
     *                                      must still match the dispatch record exactly, but the
     *                                      current {@code control_contract.deployment_id} may differ.
     */
    public PaidResult verifyPaid(Basis basis, boolean requireCurrentDeploymentMatch) {
        Objects.requireNonNull(basis, "basis");
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return verifyPaidOnce(basis, requireCurrentDeploymentMatch);
            } catch (SQLException ex) {
                if (isBusy(ex) && attempt < MAX_ATTEMPTS) {
                    backoff(attempt);
                    continue;
                }
                return new PaidResult(false, "", "core read failed: " + message(ex));
            }
        }
        return new PaidResult(false, "", "core read failed after retries");
    }

    private PaidResult verifyPaidOnce(Basis basis, boolean requireCurrentDeploymentMatch) throws SQLException {
        try (Connection conn = openReadOnly()) {
            beginDeferred(conn);
            try {
                ContractRow contract = readContract(conn);
                if (contract == null) {
                    rollbackQuietly(conn);
                    return new PaidResult(false, "", "control_contract id=1 is missing");
                }
                if (requireCurrentDeploymentMatch && !Objects.equals(contract.deploymentId(), basis.deploymentId())) {
                    rollbackQuietly(conn);
                    return new PaidResult(false, "",
                            "deployment mismatch: contract=" + contract.deploymentId() + " dispatch=" + basis.deploymentId());
                }
                List<OperationRow> operations = readOperations(conn, basis.idempotencyKey());
                if (operations.size() != 1) {
                    rollbackQuietly(conn);
                    return new PaidResult(false, "", "operations rows for idempotency_key = " + operations.size() + " (expected 1)");
                }
                OperationRow operation = operations.get(0);
                String mismatch = operationMismatch(basis, operation);
                if (mismatch != null) {
                    rollbackQuietly(conn);
                    return new PaidResult(false, "", mismatch);
                }
                Set<String> expectedPostings = new HashSet<>();
                expectedPostings.add("system:source|fugu_coin|" + (-basis.amountMinor()) + "|SOURCE");
                expectedPostings.add("player:" + basis.playerUuid() + ":fugu_coin|fugu_coin|" + basis.amountMinor() + "|SINK");
                List<String> actualPostingsList = readPostings(conn, operation.operationId());
                Set<String> actualPostings = new HashSet<>(actualPostingsList);
                // Strict two-leg proof (P2-14): a duplicated leg (3 rows collapsing to the same
                // 2-element set, or 2 identical rows) must never pass on Set equality alone.
                if (actualPostingsList.size() != 2 || !expectedPostings.equals(actualPostings)) {
                    rollbackQuietly(conn);
                    return new PaidResult(false, "",
                            "postings mismatch: expected exactly 2 legs " + expectedPostings
                                    + " actualRows=" + actualPostingsList.size() + " actual=" + actualPostingsList);
                }
                String evidence = DragonPayoutPlanner.sha256HexUtf8(String.join(
                        "|",
                        basis.idempotencyKey(),
                        operation.operationId(),
                        basis.deploymentId(),
                        Long.toString(basis.controlEpoch()),
                        String.valueOf(basis.playerUuid()),
                        Long.toString(basis.amountMinor()),
                        basis.payloadHash()));
                commitReadTx(conn);
                return new PaidResult(true, evidence, "operations+postings verified in one read transaction");
            } catch (SQLException ex) {
                rollbackQuietly(conn);
                throw ex;
            }
        }
    }

    /**
     * {@code CONFIRMED_UNPAID_VOID} proof (§4.4 (2)): inside the same {@code BEGIN DEFERRED} read TX,
     * {@code operations} for the idempotency key must be 0 rows and {@code control_contract}
     * deployment must match the dispatch, <em>plus</em> either a JVM-instance change
     * ({@code current pid/start != dispatch pid/start}) or a Core epoch advance
     * ({@code current control_epoch > dispatch epoch}). Zero rows alone — and
     * {@code dispatch_invoked_ms IS NULL} alone — are mechanically rejected.
     */
    public UnpaidVoidResult verifyUnpaidVoid(
            Basis basis, String qolOpId, DragonCorePort.JvmIdentity dispatchJvm, DragonCorePort.JvmIdentity currentJvm) {
        Objects.requireNonNull(basis, "basis");
        Objects.requireNonNull(dispatchJvm, "dispatchJvm");
        Objects.requireNonNull(currentJvm, "currentJvm");
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return verifyUnpaidVoidOnce(basis, qolOpId, dispatchJvm, currentJvm);
            } catch (SQLException ex) {
                if (isBusy(ex) && attempt < MAX_ATTEMPTS) {
                    backoff(attempt);
                    continue;
                }
                return new UnpaidVoidResult(false, "", "core read failed: " + message(ex), -1L, -1L);
            }
        }
        return new UnpaidVoidResult(false, "", "core read failed after retries", -1L, -1L);
    }

    private UnpaidVoidResult verifyUnpaidVoidOnce(
            Basis basis, String qolOpId, DragonCorePort.JvmIdentity dispatchJvm, DragonCorePort.JvmIdentity currentJvm)
            throws SQLException {
        try (Connection conn = openReadOnly()) {
            beginDeferred(conn);
            try {
                ContractRow contract = readContract(conn);
                if (contract == null) {
                    rollbackQuietly(conn);
                    return new UnpaidVoidResult(false, "", "control_contract id=1 is missing", -1L, -1L);
                }
                long operationsCount = readOperations(conn, basis.idempotencyKey()).size();
                if (!Objects.equals(contract.deploymentId(), basis.deploymentId())) {
                    rollbackQuietly(conn);
                    return new UnpaidVoidResult(false, "",
                            "deployment mismatch: contract=" + contract.deploymentId() + " dispatch=" + basis.deploymentId(),
                            contract.controlEpoch(), operationsCount);
                }
                if (operationsCount != 0L) {
                    rollbackQuietly(conn);
                    return new UnpaidVoidResult(false, "", "operations rows = " + operationsCount + " (expected 0)",
                            contract.controlEpoch(), operationsCount);
                }
                boolean jvmChanged = currentJvm.pid() != dispatchJvm.pid() || currentJvm.startMs() != dispatchJvm.startMs();
                boolean epochAdvanced = contract.controlEpoch() > basis.controlEpoch();
                if (!jvmChanged && !epochAdvanced) {
                    rollbackQuietly(conn);
                    return new UnpaidVoidResult(false, "",
                            "no future-commit impossibility proof: same JVM instance and same control_epoch "
                                    + "(zero rows / dispatch_invoked_ms alone are insufficient)",
                            contract.controlEpoch(), operationsCount);
                }
                String evidence = DragonPayoutPlanner.sha256HexUtf8(String.join(
                        "|",
                        String.valueOf(qolOpId),
                        basis.idempotencyKey(),
                        basis.deploymentId(),
                        Long.toString(contract.controlEpoch()),
                        Long.toString(basis.controlEpoch()),
                        Long.toString(currentJvm.pid()),
                        Long.toString(dispatchJvm.pid()),
                        Long.toString(currentJvm.startMs()),
                        Long.toString(dispatchJvm.startMs()),
                        "opsCount=0"));
                commitReadTx(conn);
                String proof = jvmChanged ? "jvm-instance-change" : "core-epoch-advance";
                return new UnpaidVoidResult(true, evidence, "zero operations rows proven with " + proof,
                        contract.controlEpoch(), operationsCount);
            } catch (SQLException ex) {
                rollbackQuietly(conn);
                throw ex;
            }
        }
    }

    // ---- single read transaction plumbing ----

    private Connection openReadOnly() throws SQLException {
        Connection conn = DriverManager.getConnection(readOnlyJdbcUrl(dbFile));
        try {
            // autoCommit stays on: the single read transaction is begun explicitly as
            // BEGIN DEFERRED below (setAutoCommit(false) would make the driver open an implicit
            // transaction first and the explicit BEGIN would fail).
            conn.setAutoCommit(true);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout=" + busyTimeoutMs);
                st.execute("PRAGMA query_only=ON");
            }
            return conn;
        } catch (SQLException ex) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Nothing to salvage; the original failure is the reported one.
            }
            throw ex;
        }
    }

    private static void beginDeferred(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("BEGIN DEFERRED");
        }
    }

    private static void commitReadTx(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("COMMIT");
        }
    }

    private static void rollbackQuietly(Connection conn) {
        try (Statement st = conn.createStatement()) {
            st.execute("ROLLBACK");
        } catch (SQLException ignored) {
            // No active transaction (or connection closing); close discards it anyway.
        }
    }

    private record ContractRow(String deploymentId, long controlEpoch) {}

    private record OperationRow(
            String operationId, String status, String payloadHash, String deploymentId, long controlEpoch, String playerId) {}

    private static ContractRow readContract(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT deployment_id, control_epoch FROM control_contract WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            return rs.next() ? new ContractRow(rs.getString(1), rs.getLong(2)) : null;
        }
    }

    private static List<OperationRow> readOperations(Connection conn, String idempotencyKey) throws SQLException {
        List<OperationRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT operation_id, status, payload_hash, deployment_id, control_epoch, player_id "
                                + "FROM operations WHERE idempotency_key = ?")) {
            ps.setString(1, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new OperationRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6)));
                }
            }
        }
        return rows;
    }

    private static List<String> readPostings(Connection conn, String operationId) throws SQLException {
        // Row list (not a Set): the caller requires exactly 2 rows so duplicated legs cannot hide.
        List<String> postings = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT account_id, currency_id, amount_minor, leg_kind FROM postings WHERE operation_id = ?")) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    postings.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getLong(3) + "|" + rs.getString(4));
                }
            }
        }
        return postings;
    }

    private static String operationMismatch(Basis basis, OperationRow operation) {
        if (!"COMMITTED".equals(operation.status())) {
            return "operations.status = " + operation.status() + " (expected COMMITTED)";
        }
        if (!Objects.equals(operation.payloadHash(), basis.payloadHash())) {
            return "operations.payload_hash mismatch";
        }
        if (!Objects.equals(operation.deploymentId(), basis.deploymentId())) {
            return "operations.deployment_id mismatch: " + operation.deploymentId();
        }
        if (operation.controlEpoch() != basis.controlEpoch()) {
            return "operations.control_epoch mismatch: " + operation.controlEpoch() + " != " + basis.controlEpoch();
        }
        if (!Objects.equals(operation.playerId(), String.valueOf(basis.playerUuid()))) {
            return "operations.player_id mismatch: " + operation.playerId();
        }
        if (basis.expectedOperationId() != null && !basis.expectedOperationId().equals(operation.operationId())) {
            return "operations.operation_id mismatch: " + operation.operationId();
        }
        return null;
    }

    private static boolean isBusy(SQLException ex) {
        String message = message(ex).toLowerCase(Locale.ROOT);
        return message.contains("busy") || message.contains("locked");
    }

    private static String message(SQLException ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static void backoff(int attempt) {
        try {
            TimeUnit.MILLISECONDS.sleep(50L << Math.max(0, attempt - 1));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
