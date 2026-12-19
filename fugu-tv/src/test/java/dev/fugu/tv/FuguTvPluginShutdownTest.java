package dev.fugu.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.catalog.TvPublicHistoryStore;
import dev.fugu.tv.config.DbOpenMode;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.LaunchIntentResolver;
import dev.fugu.tv.config.StartupRecoveryPhase;
import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.config.TvExecutorFactory;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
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
 * register/unregister round-trip is a gate-3 live-test item), the writer-thread
 * ACTIVE-TV count query behind the {@code /menu} panel, the purchase
 * operational gate, the verify-compiled fail-closed flag and the
 * public-history cache warm-up used at startup.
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
        var provider = new TvEquipmentProvider(() -> null, () -> false, () -> false);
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

    private static LaunchIntentResolver.Resolution resolution(DbOpenMode mode) {
        return new LaunchIntentResolver.Resolution(mode, null, "test", "nonce", "", "", null, false);
    }

    @Test
    void purchaseOperationalGateRequiresEveryCondition() throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve("operational-gate.db"), false);
        try {
            var ready = StartupRecoveryPhase.READY_NORMAL;
            var rw = resolution(DbOpenMode.OPEN_RW_NORMAL);
            // All conditions hold.
            assertTrue(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("gate-ok"), rw, db));
            assertTrue(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("gate-ok2"),
                    resolution(DbOpenMode.OPEN_RW_VERIFY_MAIN), db));
            // Startup phase not READY_NORMAL (incl. read-only restart-check terminal).
            assertFalse(FuguTvPlugin.isPurchaseOperational(StartupRecoveryPhase.BOOTING_LOCKED,
                    new DispatchGate("g"), rw, db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(StartupRecoveryPhase.RECOVERY_RECLASSIFYING,
                    new DispatchGate("g"), rw, db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(StartupRecoveryPhase.READY_READONLY,
                    new DispatchGate("g"), rw, db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(StartupRecoveryPhase.FAILED_CLOSED,
                    new DispatchGate("g"), rw, db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(null, new DispatchGate("g"), rw, db));
            // Dispatch gate states.
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, null, rw, db));
            var paused = new DispatchGate("gate-paused");
            paused.setMutationsPaused(true);
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, paused, rw, db));
            var draining = new DispatchGate("gate-draining");
            assertTrue(draining.beginDrain());
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, draining, rw, db));
            var emergency = new DispatchGate("gate-emergency");
            emergency.triggerEmergencyDisable();
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, emergency, rw, db));
            // Launch resolution modes.
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("g"), null, db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("g"),
                    resolution(null), db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("g"),
                    resolution(DbOpenMode.OPEN_RO_IMMUTABLE_RESTART_CHECK), db));
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("g"),
                    resolution(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN), db));
            // Database not opened yet.
            assertFalse(FuguTvPlugin.isPurchaseOperational(ready, new DispatchGate("g"), rw, null));
        } finally {
            db.close();
        }
    }

    @Test
    void verifyCompiledOrFailClosedTreatsUnknownMetadataAsVerifyCompiled() {
        assertTrue(FuguTvPlugin.verifyCompiledOrFailClosed(null),
                "unknown verify state must fail closed (treated as verify-compiled), never as general JAR");
        assertFalse(FuguTvPlugin.verifyCompiledOrFailClosed(
                new TvBuildMetadata(false, TvBuildMetadata.CHANNEL_GENERAL, "test")));
        assertTrue(FuguTvPlugin.verifyCompiledOrFailClosed(
                new TvBuildMetadata(true, TvBuildMetadata.CHANNEL_VERIFY, "test")));
    }

    @Test
    void warmPublicHistoryCacheIsNullSafeAndLoadsExistingRows() throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve("warm-history.db"), false);
        try {
            var seed = new TvPublicHistoryStore();
            var view = new TvSharedMediaView("warm-media", TvMediaReference.ServiceCandidate.YOUTUBE,
                    "Warm Media", 120L, "", TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                    TvMediaReference.Seekability.SEEKABLE, false);
            seed.record(db, view, 1_000L, 50, 30);
            // A fresh store starts cold: the shelf must not see the row yet.
            var fresh = new TvPublicHistoryStore();
            assertTrue(fresh.cachedRecent("", 50, 30, 10_000L).isEmpty());
            FuguTvPlugin.warmPublicHistoryCache(fresh, db, 50);
            var cached = fresh.cachedRecent("", 50, 30, 10_000L);
            assertEquals(1, cached.size());
            assertEquals("warm-media", cached.get(0).normalizedId());
            // Null-safety: never throws.
            FuguTvPlugin.warmPublicHistoryCache(null, db, 50);
            FuguTvPlugin.warmPublicHistoryCache(fresh, null, 50);
        } finally {
            db.close();
        }
        // Closed DB: failure is swallowed, previous snapshot stays intact.
        var store = new TvPublicHistoryStore();
        FuguTvPlugin.warmPublicHistoryCache(store, db, 50);
        assertTrue(store.cachedRecent("", 50, 30, 10_000L).isEmpty());
    }
}
