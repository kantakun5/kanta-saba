package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pending-seal write dedupe: {@code retryPendingSeals} runs on every chunk load while
 * {@code sealChunkTx} is fire-and-forget, so a pending seal must have at most one durable
 * write in flight at a time (otherwise burst chunk loads resubmit it O(N^2) times and
 * overflow the DB writer queue). {@code CreeperStore} is final (no counting subclass), so
 * the dedupe primitive used by {@code persistPendingSeal} is verified directly here.
 */
class CreeperRecoverListenerTest {

    @TempDir Path tempDir;

    @Test
    void pendingSealWriteAllowsOnlyOneInFlightPerChunk() throws Exception {
        var db = new QolDatabase(tempDir.resolve("qol.db"));
        db.open();
        try {
            var tracker = new ChunkSealTracker(1);
            var service = new CreeperRecoverService(
                    new CreeperStore(db),
                    CreeperPorts.Ports.failClosed(),
                    QolConfig.defaults(),
                    tracker,
                    new CreeperMetrics());
            var listener = new CreeperRecoverListener(
                    null,
                    service,
                    new CreeperStore(db),
                    () -> QolConfig.defaults(),
                    CreeperPorts.Ports.failClosed(),
                    () -> true,
                    () -> false,
                    () -> true);

            UUID world = UUID.randomUUID();
            var key = new ChunkSealTracker.ChunkKey(world, 218, 193);
            var other = new ChunkSealTracker.ChunkKey(world, 219, 193);

            assertTrue(listener.tryAcquirePendingSealWrite(key));
            assertFalse(
                    listener.tryAcquirePendingSealWrite(key),
                    "second submit while the first is in flight must be deduped");
            assertTrue(
                    listener.tryAcquirePendingSealWrite(other),
                    "a different chunk's seal write is unaffected");

            // Completion releases the slot (success or failure): a later retry may resubmit.
            listener.releasePendingSealWrite(key);
            assertTrue(listener.tryAcquirePendingSealWrite(key));
            listener.releasePendingSealWrite(key);
            listener.releasePendingSealWrite(other);
        } finally {
            db.onDisable(false);
        }
    }
}
