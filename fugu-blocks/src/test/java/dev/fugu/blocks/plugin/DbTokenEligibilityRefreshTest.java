package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.blocks.BlockCapability;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DbTokenEligibilityPort freshness (Fix-3 items 3+10): the projection is
 * stale until {@code refreshFromDatabase} republishes it; publication and
 * unpublication mutations become visible only through a refresh; a failed
 * refresh keeps eligibility refused; draft snapshots bind the viewer's real
 * connection epoch.
 */
class DbTokenEligibilityRefreshTest {
    @TempDir
    Path tempDir;

    @Test
    void refreshPublishesMutationsAndFailureKeepsStale() throws Exception {
        ChunkSyncManager chunks = new ChunkSyncManager();
        ImmutableCustomBlockService custom = new ImmutableCustomBlockService();
        BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir);
        try {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1"); // PRIVATE, creator UUID1
            DbTokenEligibilityPort port = new DbTokenEligibilityPort(
                    () -> db, custom, chunks, () -> 2000L);

            assertTrue(port.isProjectionStale(), "stale until the first successful refresh");
            assertTrue(port.worldSnapshot(BlocksDbTestSupport.UUID2, BlocksDbTestSupport.SHA_A).isEmpty());

            assertTrue(port.refreshFromDatabase(1L));
            assertFalse(port.isProjectionStale());
            var creator = port.worldSnapshot(BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A)
                    .orElseThrow();
            assertEquals(Set.of(BlockTextureTokenService.Ground.CREATOR), creator.grounds());

            // Publication mutation + refresh: the public ground appears.
            BlocksDbTestSupport.exec(c, "UPDATE block_defs SET visibility = 'PUBLIC',"
                    + " public_price_minor = 0 WHERE block_def_id = 'def1'");
            assertTrue(port.refreshFromDatabase());
            var pub = port.worldSnapshot(BlocksDbTestSupport.UUID2, BlocksDbTestSupport.SHA_A)
                    .orElseThrow();
            assertTrue(pub.grounds().contains(BlockTextureTokenService.Ground.PUBLIC_CATALOG));

            // Unpublication mutation + refresh: the ground disappears again.
            BlocksDbTestSupport.exec(c, "UPDATE block_defs SET visibility = 'PRIVATE'"
                    + " WHERE block_def_id = 'def1'");
            assertTrue(port.refreshFromDatabase());
            var priv = port.worldSnapshot(BlocksDbTestSupport.UUID2, BlocksDbTestSupport.SHA_A)
                    .orElseThrow();
            assertFalse(priv.grounds().contains(BlockTextureTokenService.Ground.PUBLIC_CATALOG));

            // Failed refresh (DB closed): stale again, eligibility refused outright.
            db.close();
            assertFalse(port.refreshFromDatabase());
            assertTrue(port.isProjectionStale());
            assertTrue(port.worldSnapshot(BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A).isEmpty());
        } finally {
            db.close();
        }
    }

    @Test
    void draftSnapshotBindsRealConnectionEpoch() throws Exception {
        ChunkSyncManager chunks = new ChunkSyncManager();
        ChunkKey key = new ChunkKey("minecraft:overworld", 0, 0);
        chunks.registerSharedChunk(key, 0L, 0L, 0L, List.of());
        chunks.subscribe(7L, 11L, BlocksDbTestSupport.UUID1, key, Set.of(BlockCapability.V1_BASE));
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertDraft(c, "draft-1", BlocksDbTestSupport.UUID1);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                            + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                            + " VALUES ('draft-1', ?, 10, 999999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                    BlocksDbTestSupport.SHA_A);
            DbTokenEligibilityPort port = new DbTokenEligibilityPort(
                    () -> db, new ImmutableCustomBlockService(), chunks, () -> 150L);
            var snap = port.draftSnapshot(BlocksDbTestSupport.UUID1, "draft-1", BlocksDbTestSupport.SHA_A)
                    .orElseThrow();
            assertEquals(7L, snap.connectionEpoch(),
                    "draft tokens bind the viewer's real connection epoch, never constant 0");
            assertEquals(7L, port.latestConnectionEpoch(BlocksDbTestSupport.UUID1));
            assertEquals(0L, port.latestConnectionEpoch(BlocksDbTestSupport.UUID2));
        }
    }
}
