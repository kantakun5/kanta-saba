package dev.fugu.qol.feature.dragon;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Strict postings proof (P2-14): exactly two posting rows must exist — a duplicated leg
 * (3 rows collapsing to the same 2-element set, or 2 identical rows) never verifies.
 */
class CoreSqliteVerifierTest {

    @TempDir Path tempDir;

    private static final UUID PLAYER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final long AMOUNT = 123_456L;

    private CoreSqliteVerifier.Basis basis() {
        return new CoreSqliteVerifier.Basis("idem-1", "hash-1", "dep-1", 5L, PLAYER, AMOUNT, "core-op-1");
    }

    private Path createCoreDb(String name, int sinkLegs, int sourceLegs) throws Exception {
        Path dbFile = tempDir.resolve(name);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath())) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE control_contract(id INTEGER PRIMARY KEY, deployment_id TEXT, control_epoch INTEGER)");
                st.execute("CREATE TABLE operations(operation_id TEXT, status TEXT, payload_hash TEXT, deployment_id TEXT,"
                        + " control_epoch INTEGER, player_id TEXT, idempotency_key TEXT)");
                st.execute("CREATE TABLE postings(operation_id TEXT, account_id TEXT, currency_id TEXT, amount_minor INTEGER, leg_kind TEXT)");
                st.execute("INSERT INTO control_contract VALUES (1, 'dep-1', 5)");
                st.execute("INSERT INTO operations VALUES ('core-op-1', 'COMMITTED', 'hash-1', 'dep-1', 5, '"
                        + PLAYER + "', 'idem-1')");
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO postings VALUES (?, ?, 'fugu_coin', ?, ?)")) {
                for (int i = 0; i < sourceLegs; i++) {
                    ps.setString(1, "core-op-1");
                    ps.setString(2, "system:source");
                    ps.setLong(3, -AMOUNT);
                    ps.setString(4, "SOURCE");
                    ps.executeUpdate();
                }
                for (int i = 0; i < sinkLegs; i++) {
                    ps.setString(1, "core-op-1");
                    ps.setString(2, "player:" + PLAYER + ":fugu_coin");
                    ps.setLong(3, AMOUNT);
                    ps.setString(4, "SINK");
                    ps.executeUpdate();
                }
            }
        }
        return dbFile;
    }

    @Test
    void exactlyTwoLegsVerify() throws Exception {
        var verifier = new CoreSqliteVerifier(createCoreDb("core-exact.db", 1, 1));
        var result = verifier.verifyPaid(basis(), false);
        assertTrue(result.confirmed(), result.detail());
    }

    @Test
    void duplicatedSinkLegIsRejectedDespiteSetEquality() throws Exception {
        // 3 rows whose Set still equals the expected 2-element set: must fail on row count.
        var verifier = new CoreSqliteVerifier(createCoreDb("core-dup-sink.db", 2, 1));
        var result = verifier.verifyPaid(basis(), false);
        assertFalse(result.confirmed());
        assertTrue(result.detail().contains("exactly 2"), result.detail());
    }

    @Test
    void duplicatedSourceLegIsRejected() throws Exception {
        var verifier = new CoreSqliteVerifier(createCoreDb("core-dup-source.db", 1, 2));
        assertFalse(verifier.verifyPaid(basis(), false).confirmed());
    }

    @Test
    void twoIdenticalLegsAreRejected() throws Exception {
        var verifier = new CoreSqliteVerifier(createCoreDb("core-two-sink.db", 2, 0));
        assertFalse(verifier.verifyPaid(basis(), false).confirmed());
    }
}
