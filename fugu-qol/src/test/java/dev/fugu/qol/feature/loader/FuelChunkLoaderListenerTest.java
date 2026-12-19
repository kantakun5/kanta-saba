package dev.fugu.qol.feature.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Final-exit pause retry queue (Re-Patrol 3 P1-2 / Re-Patrol 4 P1-3): a pause that loses the
 * DB-op slot race ({@code DB_OP_IN_FLIGHT}) must keep the plugin ticket and retry while nobody
 * is online; a returning player cancels the retry instead of applying it.
 */
class FuelChunkLoaderListenerTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @TempDir Path tempDir;

    private static UUID owner(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    private static String chunkKey(UUID world, int cx, int cz) {
        return world + "|" + cx + "|" + cz;
    }

    private static String blockKey(UUID world, int x, int y, int z) {
        return world + "|" + x + "," + y + "," + z;
    }

    static final class FakeWorld implements LoaderWorldPort {
        final Set<String> loaded = new HashSet<>();
        final Set<String> lodestones = new HashSet<>();
        final Set<String> tickets = new HashSet<>();
        final Map<String, ChunkPdc> pdcs = new HashMap<>();

        void placeLodestone(UUID world, int x, int y, int z, String loaderId) {
            lodestones.add(blockKey(world, x, y, z));
            pdcs.put(chunkKey(world, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z)),
                    new ChunkPdc(loaderId, FuelChunkLoaderService.formatPos(x, y, z)));
        }

        @Override
        public boolean isChunkLoaded(UUID worldUuid, int chunkX, int chunkZ) {
            return loaded.contains(chunkKey(worldUuid, chunkX, chunkZ));
        }

        @Override
        public boolean isBlockLodestone(UUID worldUuid, int blockX, int blockY, int blockZ) {
            return lodestones.contains(blockKey(worldUuid, blockX, blockY, blockZ));
        }

        @Override
        public ChunkPdc readChunkPdc(UUID worldUuid, int chunkX, int chunkZ) {
            return pdcs.getOrDefault(chunkKey(worldUuid, chunkX, chunkZ), ChunkPdc.empty());
        }

        @Override
        public long gameTime(UUID worldUuid) {
            return 12345L;
        }

        @Override
        public CompletableFuture<Void> loadChunkAsyncNoTicket(UUID worldUuid, int chunkX, int chunkZ) {
            loaded.add(chunkKey(worldUuid, chunkX, chunkZ));
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void addPluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
            tickets.add(chunkKey(worldUuid, chunkX, chunkZ));
        }

        @Override
        public void removePluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
            tickets.remove(chunkKey(worldUuid, chunkX, chunkZ));
        }

        @Override
        public boolean pluginTicketHeld(UUID worldUuid, int chunkX, int chunkZ) {
            return tickets.contains(chunkKey(worldUuid, chunkX, chunkZ));
        }
    }

    private final class Fixture implements AutoCloseable {
        final QolDatabase db;
        final ChunkActivationGuard guard = new ChunkActivationGuard();
        final FakeWorld world = new FakeWorld();
        final ApplyStartedRegistry registry = new ApplyStartedRegistry();
        final FuelChunkLoaderService service;
        final AtomicInteger online = new AtomicInteger(1);
        final FuelChunkLoaderListener listener;
        long now = 100_000L;

        Fixture() throws Exception {
            db = new QolDatabase(tempDir.resolve("qol.db"));
            db.open();
            service = new FuelChunkLoaderService(db, QolConfig::defaults, guard,
                    (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED, Runnable::run, registry);
            listener = new FuelChunkLoaderListener(null, service, world,
                    (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED,
                    QolConfig::defaults, () -> true, () -> false, null, Runnable::run,
                    online::get, registry);
        }

        @Override
        public void close() {
            db.onDisable(false);
        }

        <T> T await(CompletableFuture<T> future) throws Exception {
            return future.get(10, TimeUnit.SECONDS);
        }

        FuelChunkLoaderService.LoaderRow row(String loaderId) throws Exception {
            return await(service.getLoader(loaderId));
        }

        /** Places, refuels (PAUSED_EMPTY) and activates a loader; the plugin ticket is held. */
        String activeLoader(String loaderId, UUID ownerUuid) throws Exception {
            var place = await(service.reservePlace(
                    loaderId, ownerUuid, "session-1", WORLD, "world", -64, 319, 0, 64, 0, now));
            assertTrue(place.reserved(), place.reason());
            world.placeLodestone(WORLD, 0, 64, 0, loaderId);
            service.markApplyStarted(loaderId, place.opId());
            assertTrue(registry.hasApplyStarted(place.opId()), "place mark recorded by op id");
            assertTrue(await(service.confirmPlaceApplied(loaderId, place.opId(), 1L, now)));
            assertFalse(registry.hasApplyStarted(place.opId()), "place success clears the op mark");
            assertTrue(await(service.verifyPlaceDatAndCommit(loaderId, place.opId(), now)));
            var refuel = await(service.reserveRefuel(loaderId, ownerUuid, QolConfig.FUEL_COAL_MS, now));
            assertTrue(refuel.reserved(), refuel.reason());
            service.markApplyStarted(loaderId, refuel.opId());
            assertTrue(await(service.applyRefuel(loaderId, refuel.opId(), QolConfig.FUEL_COAL_MS,
                    refuel.expectedRuntimeGen(), refuel.expectedCheckpointSeq(), refuel.expectedStatus(), false, now)).applied());
            assertFalse(registry.hasApplyStarted(refuel.opId()),
                    "refuel success must clear the apply-started mark (was forgotten)");
            assertFalse(service.hasApplyStarted(loaderId), "refuel success clears the loader mark");
            assertTrue(await(service.verifyRefuelDatAndCommit(loaderId, refuel.opId(), now)));
            assertTrue(await(service.enqueueResume(loaderId)));
            var outcomes = await(service.processResumeQueueTick(world, now));
            assertEquals("ACTIVE", outcomes.get(0).outcome(), outcomes.get(0).detail());
            assertTrue(world.pluginTicketHeld(WORLD, 0, 0));
            return loaderId;
        }
    }

    @Test
    void pauseRetryKeepsTicketUnderDbOpInFlightThenPausesAfterSlotFrees() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String loaderId = fixture.activeLoader("pause-retry", owner(1));
            fixture.online.set(0);

            // Simulate a tokened op (refuel/checkpoint reservation) holding the DB-op slot.
            assertTrue(fixture.service.tryAcquireDbOp(loaderId, "inflight-op"));
            fixture.await(fixture.listener.pauseAllRunningLoadersOnEmpty(fixture.now));

            assertEquals("ACTIVE", fixture.row(loaderId).status(), "pause did not land while the slot was busy");
            assertTrue(fixture.world.pluginTicketHeld(WORLD, 0, 0), "ticket must be kept while pause is pending");
            assertEquals(1, fixture.guard.actualPluginTickets());
            assertTrue(fixture.listener.hasPendingPauseRetry(loaderId));
            assertEquals(1, fixture.listener.pendingPauseRetryCount());

            // Immediate drain is throttled by the backoff; after the slot frees + backoff, it lands.
            fixture.service.releaseDbOp(loaderId, "inflight-op");
            fixture.await(fixture.listener.drainPendingPauseRetries(fixture.now));
            assertEquals("ACTIVE", fixture.row(loaderId).status(), "backoff not yet elapsed");

            fixture.await(fixture.listener.drainPendingPauseRetries(fixture.now + 2_000L));
            assertEquals("PAUSED_EMPTY", fixture.row(loaderId).status());
            assertFalse(fixture.world.pluginTicketHeld(WORLD, 0, 0), "ticket retired only after the pause landed");
            assertEquals(0, fixture.guard.actualPluginTickets());
            assertEquals(0, fixture.listener.pendingPauseRetryCount());
        }
    }

    @Test
    void pendingPauseRetryIsCancelledWhenPlayerReturns() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String loaderId = fixture.activeLoader("pause-cancel", owner(2));
            fixture.online.set(0);

            assertTrue(fixture.service.tryAcquireDbOp(loaderId, "inflight-op"));
            fixture.await(fixture.listener.pauseAllRunningLoadersOnEmpty(fixture.now));
            assertTrue(fixture.listener.hasPendingPauseRetry(loaderId));
            fixture.service.releaseDbOp(loaderId, "inflight-op");

            fixture.online.set(1);
            fixture.await(fixture.listener.tickResumePump(fixture.now + 5_000L));

            assertEquals(0, fixture.listener.pendingPauseRetryCount(), "returning player cancels the retry");
            assertEquals("ACTIVE", fixture.row(loaderId).status(), "loader stays running for the returned player");
            assertTrue(fixture.world.pluginTicketHeld(WORLD, 0, 0));
        }
    }

    @Test
    void sharedRegistryIsTheSameInstanceAcrossServiceAndListener() throws Exception {
        try (Fixture fixture = new Fixture()) {
            assertTrue(fixture.service.applyStartedRegistry() == fixture.registry);
            assertTrue(fixture.listener.applyStartedRegistry() == fixture.registry);
            assertTrue(FuelChunkLoaderListener.isPauseRetireEligibleStatus("PAUSED_EMPTY"));
            assertTrue(FuelChunkLoaderListener.isPauseRetireEligibleStatus("OUT_OF_FUEL"));
            assertTrue(FuelChunkLoaderListener.isPauseRetireEligibleStatus("REMOVED"));
            assertFalse(FuelChunkLoaderListener.isPauseRetireEligibleStatus("ACTIVE"));
            assertFalse(FuelChunkLoaderListener.isPauseRetireEligibleStatus("ACTIVATING"));
            assertFalse(FuelChunkLoaderListener.isPauseRetireEligibleStatus(null));
        }
    }

    @Test
    void primeAllNonRemovedLoadersIndexesOutOfFuelAndReviewRequiredRows() throws Exception {
        try (Fixture fixture = new Fixture()) {
            var outOfFuel = fixture.await(fixture.service.reservePlace(
                    "prime-oof", owner(2), "session-1", WORLD, "world", -64, 319, 32, 64, 0, fixture.now));
            assertTrue(outOfFuel.reserved(), outOfFuel.reason());
            var review = fixture.await(fixture.service.reservePlace(
                    "prime-review", owner(3), "session-1", WORLD, "world", -64, 319, 48, 64, 0, fixture.now));
            assertTrue(review.reserved(), review.reason());
            fixture.await(fixture.db.call(
                    conn -> {
                        try (var ps = conn.prepareStatement(
                                "UPDATE chunk_loaders SET status = 'OUT_OF_FUEL' WHERE loader_id = 'prime-oof'")) {
                            ps.executeUpdate();
                        }
                        try (var ps = conn.prepareStatement(
                                "UPDATE chunk_loaders SET status = 'REVIEW_REQUIRED' WHERE loader_id = 'prime-review'")) {
                            ps.executeUpdate();
                        }
                        return null;
                    }));

            // The synchronous index starts empty (fresh listener): priming must DB-index both
            // non-paused, non-REMOVED rows before any own-SPI ready marking.
            assertTrue(fixture.listener.indexedLoaders().isEmpty());
            fixture.await(fixture.listener.primeAllNonRemovedLoaders());

            Map<String, FuelChunkLoaderService.LoaderRow> indexed = new HashMap<>();
            for (var row : fixture.listener.indexedLoaders()) {
                indexed.put(row.loaderId(), row);
            }
            assertEquals("OUT_OF_FUEL", indexed.get("prime-oof").status());
            assertEquals("REVIEW_REQUIRED", indexed.get("prime-review").status());

            var ownSpi = new dev.fugu.qol.spi.QolOwnProtectionSpi(
                    fixture.listener::indexedLoaders,
                    (world, cx, cz) -> true,
                    (world, entity) -> new int[] {32, 64, 0});
            ownSpi.markReady();
            assertEquals(
                    dev.fugu.api.qol.OwnershipKind.OWNED,
                    ownSpi.queryBlock(WORLD, 32, 64, 0).kind());
            assertEquals(
                    dev.fugu.api.qol.OwnershipKind.OWNED,
                    ownSpi.queryBlock(WORLD, 48, 64, 0).kind());
        }
    }

    @Test
    void ownLoaderIdentityRecheckAcceptsIndexOrPdcMatchAndRejectsOthers() {
        String id = "loader-1";
        String pos = FuelChunkLoaderService.formatPos(10, 64, -5);
        String otherPos = FuelChunkLoaderService.formatPos(11, 64, -5);

        // Indexed identity: matching id with a protected (non-REMOVED) status.
        assertTrue(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, id, "OUT_OF_FUEL", null, null, 10, 64, -5));
        assertTrue(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, id, "ACTIVE", null, null, 10, 64, -5));
        // Chunk-PDC identity (index not primed): matching id stamped at exactly this block.
        assertTrue(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, null, null, id, pos, 10, 64, -5));

        // A different loader's row/PDC never matches this reservation.
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, "other-loader", "ACTIVE", "other-loader", pos, 10, 64, -5));
        // A REMOVED indexed row is not a live loader body.
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, id, "REMOVED", null, null, 10, 64, -5));
        // PDC id matches but the stamp points at a different block in the chunk.
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, null, null, id, otherPos, 10, 64, -5));
        // Missing identity and null/blank expected ids fail closed.
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, null, null, null, null, 10, 64, -5));
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                null, id, "ACTIVE", id, pos, 10, 64, -5));
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                "", id, "ACTIVE", id, pos, 10, 64, -5));
        assertFalse(FuelChunkLoaderListener.isOwnLoaderIdentityForRecheck(
                id, id, null, null, null, 10, 64, -5));
    }
}
