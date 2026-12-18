package dev.fugu.blocks.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link BlocksDatabase#initializeFreshSchema}: a fresh empty DB gets the frozen
 * schema plus exactly one {@code schema_meta} row; any non-empty DB is refused
 * fail-closed with no schema damage (existing {@code openFresh} fixtures that
 * apply the DDL directly remain untouched).
 */
class BlocksDatabaseInitEmptyTest {

    @TempDir
    Path tempDir;

    private static final long NOW = 1_700_000_000_123L;

    @Test
    void freshEmptyDatabaseInitializesSchemaMetaAndVerifies() throws Exception {
        Path dbPath = tempDir.resolve("fresh").resolve("blocks.db");
        try (BlocksDatabase db = BlocksDatabase.open(dbPath)) {
            var info = db.initializeFreshSchema(NOW);
            assertEquals(24, info.tableCount());
            db.verifySchema();

            assertEquals(1L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM schema_meta WHERE id = 1 AND version = 1"
                            + " AND schema_sha256 = ? AND applied_at = ?",
                    BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256, NOW));
            assertEquals(0L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM integrity_checkpoints"));
            // A second fresh initialization on the now-populated DB must refuse.
            var refused = assertThrows(SQLException.class, () -> db.initializeFreshSchema(NOW + 1));
            assertTrue(refused.getMessage().contains("not empty"), refused.getMessage());
            db.verifySchema();
        }
    }

    @Test
    void nonemptySchemaDatabaseRefusesWithoutDamage() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("existing"));
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var refused = assertThrows(SQLException.class, () -> db.initializeFreshSchema(NOW));
            assertTrue(refused.getMessage().contains("not empty"), refused.getMessage());
            // No damage: frozen schema still verifies, and no schema_meta row appeared.
            db.verifySchema();
            assertEquals(0L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM schema_meta"));
        }
    }

    @Test
    void databaseWithUnrelatedUserTableRefusesWithoutDamage() throws Exception {
        Path dbPath = tempDir.resolve("partial").resolve("blocks.db");
        try (BlocksDatabase db = BlocksDatabase.open(dbPath)) {
            try (Statement st = db.connection().createStatement()) {
                st.executeUpdate("CREATE TABLE unrelated_user_table (id INTEGER PRIMARY KEY)");
                st.executeUpdate("INSERT INTO unrelated_user_table(id) VALUES (7)");
            }
            assertThrows(SQLException.class, () -> db.initializeFreshSchema(NOW));
            assertEquals(1L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'"
                            + " AND name = 'unrelated_user_table'"));
            assertEquals(7L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT id FROM unrelated_user_table"));
            assertEquals(0L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'"
                            + " AND name = 'schema_meta'"));
        }
    }
}
