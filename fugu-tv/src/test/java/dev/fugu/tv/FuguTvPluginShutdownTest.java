package dev.fugu.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.TvExecutorFactory;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.purchase.TvEquipmentProvider;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/**
 * Branch-2 (onDisable DRAIN_TIMEOUT/DRAIN_FAILED) ordering proof:
 * core/evidence stop first, then the bounded JDBC close runs on the
 * still-accepting writer, and only then does the writer itself stop.
 *
 * <p>{@code new FuguTvPlugin()} cannot be used here: Paper's
 * {@code JavaPlugin()} constructor requires a valid plugin classloader and
 * throws {@code IllegalStateException} otherwise (verified against the
 * paper-api bytecode). The instance methods therefore delegate to the
 * package-private static cores exercised here, which are the exact code
 * paths {@code onDisable} branch 2 runs.
 *
 * <p>Wave 2B additions cover the other package-private static cores added for
 * the same reason: the null-safe {@code TraderEquipmentProvider} unregister
 * (registration itself needs a live ServicesManager, so the live
 * register/unregister round-trip is a gate-3 live-test item) and the
 * writer-thread ACTIVE-TV count query behind the {@code /menu} panel.
 */
class FuguTvPluginShutdownTest {

    @TempDir
    Path temp;

    @Test
    void branch2OrderClosesDatabaseOnWriterThenStopsWriter() throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve("branch2.db"), false);
        TvDbWriter writer = new TvDbWriter();
        ThreadPoolExecutor coreIo = TvExecutorFactory.createCoreIo();
        ThreadPoolExecutor evidenceIo = TvExecutorFactory.createEvidenceIo();
        try {
            assertEquals(0L, db.queryLong("SELECT COUNT(*) FROM tv_orders"));
            long deadline = System.nanoTime() + 3_000_000_000L;

            // Step 1: only core/evidence stop; the writer must stay accepting,
            // otherwise the JDBC close below would be rejected and leak.
            FuguTvPlugin.shutdownRemainingQuiet(coreIo, evidenceIo, deadline);
            assertTrue(coreIo.isShutdown());
            assertTrue(evidenceIo.isShutdown());
            assertTrue(writer.isAccepting(),
                    "writer must remain accepting until the bounded JDBC close has run on it");

            // Step 2: bounded JDBC close on the writer, then writer stops.
            boolean closed = FuguTvPlugin.closeDatabaseQuiet(db, writer, true, deadline);
            assertTrue(closed, "bounded JDBC close on the writer must succeed within the deadline");
            assertFalse(writer.isAccepting(), "writer must be stopped after the JDBC close attempt");
            assertThrows(SQLException.class, () -> db.query("SELECT 1"),
                    "database connection must really be closed (post-close query must fail)");
        } finally {
            try {
                db.close();
            } catch (Exception ignored) {
                // already closed by the branch-2 close under test
            }
            writer.close();
            coreIo.shutdownNow();
            evidenceIo.shutdownNow();
        }
    }

    @Test
    void closeDatabaseQuietStillStopsWriterWhenSubmitIsRejected() throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve("branch2-rejected.db"), false);
        TvDbWriter writer = new TvDbWriter();
        try {
            // Writer already stopped: submit is rejected, but the bounded
            // writer shutdown must still be attempted (idempotent) and the
            // outcome must report not-closed rather than throwing.
            assertTrue(writer.shutdownBounded(1_000L));
            assertFalse(writer.isAccepting());
            long deadline = System.nanoTime() + 3_000_000_000L;
            boolean closed = FuguTvPlugin.closeDatabaseQuiet(db, writer, true, deadline);
            assertFalse(closed);
            assertFalse(writer.isAccepting());
        } finally {
            try {
                db.close();
            } catch (Exception ignored) {
                // not closed via the rejected path; clean up the temp DB handle
            }
            writer.close();
        }
    }

    @Test
    void equipmentProviderUnregisterIsNullSafeAndIdempotentWithoutServer() {
        // No Paper server in unit tests: Bukkit.getServicesManager() fails,
        // and the static core must swallow that instead of breaking shutdown.
        FuguTvPlugin.unregisterEquipmentProvider(null);
        var provider = new TvEquipmentProvider(() -> null, () -> false);
        FuguTvPlugin.unregisterEquipmentProvider(provider);
        // Second call (double-unregister path via prepareShutdown + onDisable) stays a no-op.
        FuguTvPlugin.unregisterEquipmentProvider(provider);
        FuguTvPlugin.unregisterEquipmentProvider(null);
    }

    @Test
    void queryActiveTvCountFailsClosedToZero() throws Exception {
        UUID player = UUID.randomUUID();
        assertEquals(0, FuguTvPlugin.queryActiveTvCount(null, player));
        TvDatabase db = TvDatabase.openRw(temp.resolve("active-count.db"), false);
        try {
            assertEquals(0, FuguTvPlugin.queryActiveTvCount(db, null));
            assertEquals(0, FuguTvPlugin.queryActiveTvCount(db, player),
                    "no installations yet: ACTIVE count must be 0");
        } finally {
            db.close();
        }
        // Closed DB: the query failure is swallowed to 0, never thrown to callers.
        assertEquals(0, FuguTvPlugin.queryActiveTvCount(db, player));
    }
}
