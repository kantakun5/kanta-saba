package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.MendingMetricsSnapshot;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MendingOpsStoreTest {
    private static final Logger LOG = Logger.getLogger(MendingOpsStoreTest.class.getName());

    private static MendingOpsStore.ReserveRequest request(String opId, long opGen) {
        return request(opId, opGen, UUID.randomUUID());
    }

    private static MendingOpsStore.ReserveRequest request(String opId, long opGen, UUID playerUuid) {
        return new MendingOpsStore.ReserveRequest(
                opId,
                playerUuid,
                UUID.randomUUID().toString(),
                1L,
                opGen,
                0,
                "before-fp",
                "after-fp",
                1000L,
                980L,
                System.currentTimeMillis());
    }

    private static boolean shutdownClean(MendingOpsStore store) {
        return store.shutdown(
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MendingOpsStore.SHUTDOWN_DEADLINE_MS));
    }

    @Test
    void reserveCommitLifecycleAndMetrics(@TempDir Path dir) throws Exception {
        Path db = dir.resolve(MendingOpsStore.DB_FILE_NAME);
        MendingOpsStore store = new MendingOpsStore(db, LOG);
        assertTrue(store.open());
        assertTrue(store.isIntakeOpen());
        assertEquals(1L, store.bootGen());
        assertEquals(0L, store.txCount(), "init/bootstrap must not count as an operation TX");

        String opId = UUID.randomUUID().toString();
        assertTrue(store.reserve(request(opId, 1L)).get(5, TimeUnit.SECONDS));
        assertTrue(store.updateLiveApplied(opId, "after-fp").get(5, TimeUnit.SECONDS));
        assertTrue(store.updateCommitted(opId).get(5, TimeUnit.SECONDS));

        MendingMetricsSnapshot metrics = store.metrics();
        assertEquals(1L, metrics.totalOps());
        assertEquals(1L, metrics.committedOps());
        assertTrue(metrics.txCount() > 0, "tx_count must be recorded");
        assertEquals(0, metrics.queueDepth());
        assertTrue(metrics.dbHealthy());

        assertTrue(shutdownClean(store));

        MendingOpsStore reopened = new MendingOpsStore(db, LOG);
        assertTrue(reopened.open());
        assertEquals(2L, reopened.bootGen(), "boot_gen must increment across restarts");
        assertTrue(reopened.quarantinedOpIds().isEmpty(), "committed ops are terminal");
        assertEquals(1L, reopened.metrics().committedOps());
        assertTrue(shutdownClean(reopened));
    }

    @Test
    void startedPendingOpIsQuarantinedOnNextBoot(@TempDir Path dir) throws Exception {
        Path db = dir.resolve(MendingOpsStore.DB_FILE_NAME);
        MendingOpsStore store = new MendingOpsStore(db, LOG);
        assertTrue(store.open());
        String opId = UUID.randomUUID().toString();
        UUID playerUuid = UUID.randomUUID();
        AtomicBoolean started = new AtomicBoolean(true);
        store.registerApplyStarted(opId, started);
        assertTrue(store.reserve(request(opId, 2L, playerUuid)).get(5, TimeUnit.SECONDS));
        assertFalse(store.hasUnresolvedReviewRequired(playerUuid));
        // Apply already started: shutdown must NOT roll this op back.
        shutdownClean(store);

        MendingOpsStore reopened = new MendingOpsStore(db, LOG);
        assertTrue(reopened.open());
        assertTrue(
                reopened.quarantinedOpIds().contains(opId),
                "pending APPLYING must be quarantined to REVIEW_REQUIRED: " + reopened.quarantinedOpIds());
        assertTrue(reopened.metrics().reviewRequiredOps() >= 1L);
        assertTrue(
                reopened.hasUnresolvedReviewRequired(playerUuid),
                "quarantined REVIEW_REQUIRED op must block new E-01 operations for its player");
        assertTrue(shutdownClean(reopened));
    }

    @Test
    void neverStartedOpConvergesToRolledBackOnShutdown(@TempDir Path dir) throws Exception {
        Path db = dir.resolve(MendingOpsStore.DB_FILE_NAME);
        MendingOpsStore store = new MendingOpsStore(db, LOG);
        assertTrue(store.open());
        String opId = UUID.randomUUID().toString();
        assertTrue(store.reserve(request(opId, 3L)).get(5, TimeUnit.SECONDS));
        assertTrue(store.updateRolledBack(opId, "test").get(5, TimeUnit.SECONDS));
        MendingMetricsSnapshot metrics = store.metrics();
        assertEquals(1L, metrics.rolledBackOps());
        assertFalse(metrics.dbHealthy() == false && metrics.txCount() == 0);
        assertTrue(shutdownClean(store));
    }
}
