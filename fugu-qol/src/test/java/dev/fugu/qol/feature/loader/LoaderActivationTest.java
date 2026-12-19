package dev.fugu.qol.feature.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoaderActivationTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @TempDir Path tempDir;

    private enum LoadBehavior {
        GENERATED,
        FAIL_UNGENERATED,
        COMPLETE_WITHOUT_LOADING,
        DELAYED_GENERATED
    }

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
        final Set<String> generated = new HashSet<>();
        final Set<String> lodestones = new HashSet<>();
        final Set<String> tickets = new HashSet<>();
        final Map<String, ChunkPdc> pdcs = new HashMap<>();
        final ExecutorService delayedExecutor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-chunk-load");
            thread.setDaemon(true);
            return thread;
        });
        volatile LoadBehavior behavior = LoadBehavior.GENERATED;
        volatile long delayMs = 50L;
        volatile String loadThreadName;
        volatile String ticketThreadName;

        void markGenerated(UUID world, int cx, int cz) {
            generated.add(chunkKey(world, cx, cz));
        }

        void placeLodestone(UUID world, int x, int y, int z, String loaderId) {
            lodestones.add(blockKey(world, x, y, z));
            pdcs.put(chunkKey(world, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z)),
                    new ChunkPdc(loaderId, FuelChunkLoaderService.formatPos(x, y, z)));
        }

        void corruptPdc(UUID world, int cx, int cz) {
            pdcs.put(chunkKey(world, cx, cz), new ChunkPdc("someone-else", "0,64,0"));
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
            return 777L;
        }

        @Override
        public CompletableFuture<Void> loadChunkAsyncNoTicket(UUID worldUuid, int chunkX, int chunkZ) {
            loadThreadName = Thread.currentThread().getName();
            String key = chunkKey(worldUuid, chunkX, chunkZ);
            return switch (behavior) {
                case GENERATED -> {
                    loaded.add(key);
                    yield CompletableFuture.completedFuture(null);
                }
                case FAIL_UNGENERATED -> CompletableFuture.failedFuture(new RuntimeException("chunk not generated"));
                case COMPLETE_WITHOUT_LOADING -> CompletableFuture.completedFuture(null);
                case DELAYED_GENERATED -> CompletableFuture.runAsync(
                        () -> {
                            try {
                                Thread.sleep(delayMs);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                            loaded.add(key);
                        },
                        delayedExecutor);
            };
        }

        @Override
        public void addPluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
            ticketThreadName = Thread.currentThread().getName();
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
        final FuelChunkLoaderService service;
        final ExecutorService mainExecutor;
        long now = 100_000L;

        Fixture() throws Exception {
            this(null);
        }

        Fixture(ExecutorService mainExecutor) throws Exception {
            db = new QolDatabase(tempDir.resolve("qol.db"));
            db.open();
            this.mainExecutor = mainExecutor;
            service = mainExecutor == null
                    ? new FuelChunkLoaderService(db, QolConfig.defaults(), guard,
                            (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED)
                    : new FuelChunkLoaderService(db, QolConfig::defaults, guard,
                            (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED, mainExecutor);
        }

        @Override
        public void close() {
            world.delayedExecutor.shutdownNow();
            if (mainExecutor != null) {
                mainExecutor.shutdownNow();
            }
            db.onDisable(false);
        }

        <T> T await(CompletableFuture<T> future) throws Exception {
            return future.get(10, TimeUnit.SECONDS);
        }

        FuelChunkLoaderService.LoaderRow row(String loaderId) throws Exception {
            return await(service.getLoader(loaderId));
        }

        /** Places an OUT_OF_FUEL loader and refuels it to PAUSED_EMPTY with coal. */
        void pausedLoader(String loaderId, UUID ownerUuid, int x, int y, int z) throws Exception {
            FuelChunkLoaderService.PlaceReservation reservation = await(service.reservePlace(
                    loaderId, ownerUuid, "session-1", WORLD, "world", -64, 319, x, y, z, now));
            assertTrue(reservation.reserved(), reservation.reason());
            world.placeLodestone(WORLD, x, y, z, loaderId);
            world.markGenerated(WORLD, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z));
            assertTrue(await(service.confirmPlaceApplied(loaderId, reservation.opId(), 1L, now)));
            assertTrue(await(service.verifyPlaceDatAndCommit(loaderId, reservation.opId(), now)));
            FuelChunkLoaderService.RefuelReservation refuel =
                    await(service.reserveRefuel(loaderId, ownerUuid, QolConfig.FUEL_COAL_MS, now));
            assertTrue(refuel.reserved(), refuel.reason());
            assertTrue(await(service.applyRefuel(loaderId, refuel.opId(), QolConfig.FUEL_COAL_MS,
                    refuel.expectedRuntimeGen(), refuel.expectedCheckpointSeq(), refuel.expectedStatus(), false, now)).applied());
            assertTrue(await(service.verifyRefuelDatAndCommit(loaderId, refuel.opId(), now)));
            assertEquals("PAUSED_EMPTY", row(loaderId).status());
        }

        FuelChunkLoaderService.ActivationOutcome activate(String loaderId) throws Exception {
            assertTrue(await(service.enqueueResume(loaderId)));
            List<FuelChunkLoaderService.ActivationOutcome> outcomes =
                    await(service.processResumeQueueTick(world, now));
            assertEquals(1, outcomes.size());
            return outcomes.get(0);
        }
    }

    @Test
    void activationWorldCallsRunOnInjectedMainExecutor() throws Exception {
        ExecutorService main = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "fake-main-thread");
            thread.setDaemon(true);
            return thread;
        });
        try (Fixture fixture = new Fixture(main)) {
            fixture.pausedLoader("act-main", owner(1), 0, 64, 0);
            FuelChunkLoaderService.ActivationOutcome outcome = fixture.activate("act-main");
            assertEquals("ACTIVE", outcome.outcome(), outcome.detail());
            assertEquals("fake-main-thread", fixture.world.loadThreadName,
                    "async chunk load must start on the injected main executor, never the DB writer");
            assertEquals("fake-main-thread", fixture.world.ticketThreadName,
                    "plugin ticket issue must run on the injected main executor");
        }
    }

    @Test
    void activationIssuesTicketOnlyAfterAsyncLoadAndReverification() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-1", owner(1), 0, 64, 0);
            assertFalse(fixture.world.isChunkLoaded(WORLD, 0, 0), "chunk starts unloaded");
            FuelChunkLoaderService.ActivationOutcome outcome = fixture.activate("act-1");
            assertEquals("ACTIVE", outcome.outcome(), outcome.detail());
            assertEquals("ACTIVE", fixture.row("act-1").status());
            assertEquals(1, fixture.guard.activeLoaderTickets());
            assertEquals(1, fixture.guard.actualPluginTickets());
            assertEquals(0, fixture.guard.activatingPendingAsyncCount());
            assertTrue(fixture.guard.invariantHolds());
            assertTrue(fixture.world.pluginTicketHeld(WORLD, 0, 0));
            assertEquals(1, fixture.guard.peakActiveLoaderTickets());

            // 30s checkpoint CAS: fresh seq applies, stale seq is rejected without changes.
            FuelChunkLoaderService.LoaderRow active = fixture.row("act-1");
            FuelChunkLoaderService.CheckpointResult stale = fixture.await(fixture.service.checkpoint(
                    "act-1", 60_000L, active.runtimeGen(), active.checkpointSeq() + 5, fixture.now));
            assertFalse(stale.applied());
            assertEquals("CAS_MISMATCH", stale.reason());
            assertEquals(QolConfig.FUEL_COAL_MS, fixture.row("act-1").remainingMs());

            FuelChunkLoaderService.CheckpointResult checkpoint = fixture.await(fixture.service.checkpoint(
                    "act-1", 600_000L, active.runtimeGen(), active.checkpointSeq(), fixture.now));
            assertTrue(checkpoint.applied(), checkpoint.reason());
            assertEquals(QolConfig.FUEL_COAL_MS - 600_000L, checkpoint.newRemainingMs());
            assertEquals(active.checkpointSeq() + 1, checkpoint.newCheckpointSeq());

            // Burning the last millisecond transitions to OUT_OF_FUEL; ticket release drops the ref.
            FuelChunkLoaderService.LoaderRow beforeBurn = fixture.row("act-1");
            FuelChunkLoaderService.CheckpointResult burned = fixture.await(fixture.service.checkpoint(
                    "act-1", beforeBurn.remainingMs(), beforeBurn.runtimeGen(), beforeBurn.checkpointSeq(), fixture.now));
            assertTrue(burned.applied(), burned.reason());
            assertEquals("OUT_OF_FUEL", burned.newStatus());
            assertEquals(0L, burned.newRemainingMs());
            assertTrue(fixture.await(fixture.service.retireTicket("act-1", fixture.world)));
            assertEquals(0, fixture.guard.actualPluginTickets());
            assertFalse(fixture.world.pluginTicketHeld(WORLD, 0, 0));
            assertTrue(fixture.guard.invariantHolds());
        }
    }

    @Test
    void resumeTickActivatesAtMostFourLoaders() throws Exception {
        try (Fixture fixture = new Fixture()) {
            for (int i = 0; i < 5; i++) {
                fixture.pausedLoader("q-" + i, owner(10 + i), i * 16, 64, 0);
                assertTrue(fixture.await(fixture.service.enqueueResume("q-" + i)));
            }
            assertEquals(5, fixture.guard.resumeQueueSize());
            List<FuelChunkLoaderService.ActivationOutcome> first =
                    fixture.await(fixture.service.processResumeQueueTick(fixture.world, fixture.now));
            assertEquals(4, first.size(), "4 chunks/tick rate limit");
            assertTrue(first.stream().allMatch(o -> "ACTIVE".equals(o.outcome())));
            assertEquals(1, fixture.guard.resumeQueueSize());
            assertEquals(4, fixture.guard.actualPluginTickets());

            List<FuelChunkLoaderService.ActivationOutcome> second =
                    fixture.await(fixture.service.processResumeQueueTick(fixture.world, fixture.now));
            assertEquals(1, second.size());
            assertEquals(5, fixture.guard.actualPluginTickets());
            assertTrue(fixture.guard.invariantHolds());
            assertEquals(5, fixture.guard.peakActualPluginTickets());
        }
    }

    @Test
    void activationPdcMismatchQuarantinesWithoutTicket() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-pdc", owner(1), 0, 64, 0);
            fixture.world.corruptPdc(WORLD, 0, 0);
            FuelChunkLoaderService.ActivationOutcome outcome = fixture.activate("act-pdc");
            assertEquals("REVIEW_REQUIRED", outcome.outcome(), outcome.detail());
            assertEquals("REVIEW_REQUIRED", fixture.row("act-pdc").status());
            assertEquals(0, fixture.guard.trackedLoaderCount());
            assertEquals(0, fixture.guard.actualPluginTickets());
            assertTrue(fixture.guard.invariantHolds());
            assertTrue(fixture.world.tickets.isEmpty(), "ticket must never be issued on fingerprint mismatch");
        }
    }

    @Test
    void activationUngeneratedChunkQuarantines() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-ungen", owner(1), 0, 64, 0);
            fixture.world.behavior = LoadBehavior.FAIL_UNGENERATED;
            FuelChunkLoaderService.ActivationOutcome outcome = fixture.activate("act-ungen");
            assertEquals("REVIEW_REQUIRED", outcome.outcome(), outcome.detail());
            assertEquals("REVIEW_REQUIRED", fixture.row("act-ungen").status());
            assertEquals(0, fixture.guard.actualPluginTickets());
            assertTrue(fixture.guard.invariantHolds());
        }
    }

    @Test
    void activationDeadlineExceededQuarantines() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-slow", owner(1), 0, 64, 0);
            fixture.world.behavior = LoadBehavior.DELAYED_GENERATED;
            fixture.world.delayMs = 60L;
            fixture.service.setActivationDeadlineMs(1L);
            assertTrue(fixture.await(fixture.service.enqueueResume("act-slow")));
            FuelChunkLoaderService.ActivationOutcome outcome =
                    fixture.await(fixture.service.beginActivation("act-slow", fixture.world, fixture.now));
            assertEquals("REVIEW_REQUIRED", outcome.outcome(), outcome.detail());
            assertTrue(outcome.detail().contains("deadline"), outcome.detail());
            assertEquals("REVIEW_REQUIRED", fixture.row("act-slow").status());
            assertTrue(fixture.guard.invariantHolds());
        }
    }

    @Test
    void activationUnloadRaceRetriesTwiceThroughPausedEmpty() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-retry", owner(1), 0, 64, 0);
            fixture.world.behavior = LoadBehavior.COMPLETE_WITHOUT_LOADING;
            assertTrue(fixture.await(fixture.service.enqueueResume("act-retry")));
            FuelChunkLoaderService.ActivationOutcome first =
                    fixture.await(fixture.service.beginActivation("act-retry", fixture.world, fixture.now));
            assertEquals("RETRY_PAUSED_EMPTY", first.outcome(), first.detail());
            assertEquals("PAUSED_EMPTY", fixture.row("act-retry").status());
            assertEquals(1, fixture.guard.resumeQueueSize(), "retry re-enqueues the loader");
            assertEquals(0, fixture.guard.activatingPendingAsyncCount());
            assertTrue(fixture.guard.invariantHolds());

            fixture.world.behavior = LoadBehavior.GENERATED;
            List<FuelChunkLoaderService.ActivationOutcome> second =
                    fixture.await(fixture.service.processResumeQueueTick(fixture.world, fixture.now));
            assertEquals("ACTIVE", second.get(0).outcome(), second.get(0).detail());
            assertTrue(fixture.guard.invariantHolds());
        }
    }

    @Test
    void pauseOnFinalExitBumpsRuntimeGenAndReactivationWorks() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.pausedLoader("act-pause", owner(1), 0, 64, 0);
            assertEquals("ACTIVE", fixture.activate("act-pause").outcome());
            long runtimeBefore = fixture.row("act-pause").runtimeGen();

            FuelChunkLoaderService.PauseResult paused = fixture.await(fixture.service.pauseLoader(
                    "act-pause", FuelChunkLoaderService.PauseCause.EMPTY_EXIT,
                    QolConfig.FUEL_COAL_MS - 300_000L, fixture.now));
            assertTrue(paused.applied(), paused.reason());
            assertEquals("PAUSED_EMPTY", paused.newStatus());
            assertEquals(runtimeBefore + 1, paused.newRuntimeGen());
            assertTrue(fixture.await(fixture.service.retireTicket("act-pause", fixture.world)));
            assertEquals(0, fixture.guard.actualPluginTickets());
            assertFalse(fixture.world.pluginTicketHeld(WORLD, 0, 0));

            FuelChunkLoaderService.ActivationOutcome again = fixture.activate("act-pause");
            assertEquals("ACTIVE", again.outcome(), again.detail());
            assertEquals(runtimeBefore + 1, fixture.row("act-pause").runtimeGen());
            assertTrue(fixture.guard.invariantHolds());
        }
    }

    @Test
    void twentyFourConcurrentActivationsHoldInvariantAtCap() throws Exception {
        try (Fixture fixture = new Fixture()) {
            for (int i = 0; i < 24; i++) {
                fixture.pausedLoader("cap-" + i, owner(1000 + i), i * 16, 64, 0);
                assertTrue(fixture.await(fixture.service.enqueueResume("cap-" + i)));
            }
            for (int tick = 0; tick < 6; tick++) {
                List<FuelChunkLoaderService.ActivationOutcome> outcomes =
                        fixture.await(fixture.service.processResumeQueueTick(fixture.world, fixture.now));
                assertEquals(4, outcomes.size(), "tick " + tick);
                assertTrue(outcomes.stream().allMatch(o -> "ACTIVE".equals(o.outcome())));
                assertTrue(fixture.guard.invariantHolds());
            }
            assertEquals(ChunkActivationGuard.MAX_TICKETS, fixture.guard.actualPluginTickets());
            assertEquals(ChunkActivationGuard.MAX_TICKETS, fixture.guard.activeLoaderTickets());
            assertEquals(ChunkActivationGuard.MAX_TICKETS, fixture.guard.peakActualPluginTickets());
            assertEquals(24, fixture.world.tickets.size());
            assertTrue(fixture.guard.invariantHolds());
        }
    }
}
