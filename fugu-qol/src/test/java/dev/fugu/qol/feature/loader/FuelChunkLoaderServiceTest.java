package dev.fugu.qol.feature.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FuelChunkLoaderServiceTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @TempDir Path tempDir;

    private static final class CapturingHandler extends Handler {
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void publish(LogRecord record) {
            messages.add(record.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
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
        final Set<String> lodestones = new HashSet<>();
        final Set<String> tickets = new HashSet<>();
        final Map<String, ChunkPdc> pdcs = new HashMap<>();

        void markLoaded(UUID world, int cx, int cz) {
            loaded.add(chunkKey(world, cx, cz));
        }

        void placeLodestone(UUID world, int x, int y, int z, String loaderId) {
            lodestones.add(blockKey(world, x, y, z));
            pdcs.put(chunkKey(world, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z)),
                    new ChunkPdc(loaderId, FuelChunkLoaderService.formatPos(x, y, z)));
        }

        void removeLodestone(UUID world, int x, int y, int z) {
            lodestones.remove(blockKey(world, x, y, z));
            pdcs.remove(chunkKey(world, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z)));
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
        final FuelChunkLoaderService service;
        long now = 100_000L;

        Fixture() throws Exception {
            db = new QolDatabase(tempDir.resolve("qol.db"));
            db.open();
            service = new FuelChunkLoaderService(db, QolConfig.defaults(), guard,
                    (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED);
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

        String[] opRow(String opId) throws Exception {
            return await(db.call(
                    conn -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT status, player_dat_state, world_entity_state FROM qol_ops WHERE op_id = ?")) {
                            ps.setString(1, opId);
                            try (ResultSet rs = ps.executeQuery()) {
                                return rs.next()
                                        ? new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}
                                        : null;
                            }
                        }
                    }));
        }

        Integer[] opYRange(String opId) throws Exception {
            return await(db.call(
                    conn -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT world_min_y, world_max_y FROM qol_ops WHERE op_id = ?")) {
                            ps.setString(1, opId);
                            try (ResultSet rs = ps.executeQuery()) {
                                if (!rs.next()) {
                                    return null;
                                }
                                int min = rs.getInt(1);
                                boolean minNull = rs.wasNull();
                                int max = rs.getInt(2);
                                boolean maxNull = rs.wasNull();
                                return new Integer[] {minNull ? null : min, maxNull ? null : max};
                            }
                        }
                    }));
        }

        FuelChunkLoaderService.PlaceReservation placeOutOfFuel(String loaderId, UUID ownerUuid, int x, int y, int z)
                throws Exception {
            FuelChunkLoaderService.PlaceReservation reservation = await(service.reservePlace(
                    loaderId, ownerUuid, "session-1", WORLD, "world", -64, 319, x, y, z, now));
            assertTrue(reservation.reserved(), reservation.reason());
            world.placeLodestone(WORLD, x, y, z, loaderId);
            service.markApplyStarted(loaderId);
            assertTrue(await(service.confirmPlaceApplied(loaderId, reservation.opId(), 1L, now)));
            assertTrue(await(service.verifyPlaceDatAndCommit(loaderId, reservation.opId(), now)));
            return reservation;
        }

        void refuelFully(String loaderId, UUID actor, long fuelMs) throws Exception {
            FuelChunkLoaderService.RefuelReservation reservation =
                    await(service.reserveRefuel(loaderId, actor, fuelMs, now));
            assertTrue(reservation.reserved(), reservation.reason());
            FuelChunkLoaderService.RefuelApplyResult applied = await(service.applyRefuel(
                    loaderId, reservation.opId(), fuelMs, reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq(), reservation.expectedStatus(), false, now));
            assertTrue(applied.applied(), applied.reason());
            assertTrue(await(service.verifyRefuelDatAndCommit(loaderId, reservation.opId(), now)));
        }

        FuelChunkLoaderService.BreakReservation breakToRemoving(
                String loaderId, UUID actor, boolean actorIsOp, String claimId) throws Exception {
            FuelChunkLoaderService.LoaderRow before = row(loaderId);
            FuelChunkLoaderService.BreakReservation reservation =
                    await(service.reserveBreak(loaderId, actor, actorIsOp, claimId, now));
            assertTrue(reservation.reserved(), reservation.reason());
            service.markApplyStarted(loaderId);
            world.removeLodestone(WORLD, before.blockX(), before.blockY(), before.blockZ());
            assertTrue(await(service.applyBreakSavePoint1(loaderId, reservation.opId(), claimId,
                    reservation.expectedStatus(), reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq(), world.gameTime(WORLD), now)));
            return reservation;
        }

        String claimableLoader(String loaderId, UUID ownerUuid, int x, int y, int z, String claimId) throws Exception {
            placeOutOfFuel(loaderId, ownerUuid, x, y, z);
            breakToRemoving(loaderId, ownerUuid, false, claimId);
            assertTrue(await(service.stageAUnlock(loaderId,
                    new FuelChunkLoaderService.StageAObservation(true, false, true, null, null), now)));
            return claimId;
        }
    }

    @Test
    void placeReserveConfirmCommitAndCarriers() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            FuelChunkLoaderService.PlaceReservation reservation = awaitPlaceOnly(fixture, "loader-1", ownerUuid, 3, 64, 5);
            FuelChunkLoaderService.LoaderRow reserved = fixture.row("loader-1");
            assertEquals("RESERVED", reserved.status());
            assertEquals(0L, reserved.remainingMs());
            assertEquals(1L, reserved.runtimeGen());
            assertEquals(0L, reserved.checkpointSeq());
            assertEquals(0, reserved.chunkX());
            String[] op = fixture.opRow(reservation.opId());
            assertEquals("APPLYING", op[0]);
            assertEquals("PENDING", op[1]);
            assertEquals("PENDING", op[2]);

            fixture.world.placeLodestone(WORLD, 3, 64, 5, "loader-1");
            fixture.service.markApplyStarted("loader-1");
            assertTrue(fixture.await(fixture.service.confirmPlaceApplied("loader-1", reservation.opId(), 1L, fixture.now)));
            assertEquals("OUT_OF_FUEL", fixture.row("loader-1").status());
            assertTrue(fixture.await(fixture.service.verifyPlaceDatAndCommit("loader-1", reservation.opId(), fixture.now)));
            op = fixture.opRow(reservation.opId());
            assertEquals("COMMITTED", op[0]);
            assertEquals("VERIFIED", op[1]);
            assertEquals("VERIFIED", op[2]);

            assertEquals("fuguqol:loader_id", FuelChunkLoaderService.LOADER_ID_KEY);
            assertEquals("fuguqol:loader_pos", FuelChunkLoaderService.LOADER_POS_KEY);
            assertEquals("3,64,5", FuelChunkLoaderService.formatPos(3, 64, 5));
            assertEquals(3, FuelChunkLoaderService.parsePos("3,64,5")[0]);
            assertNull(FuelChunkLoaderService.parsePos("3,64"));
            assertNull(FuelChunkLoaderService.parsePos(null));
            assertEquals(-1, FuelChunkLoaderService.chunkCoord(-1));
            assertEquals(-2, FuelChunkLoaderService.chunkCoord(-17));
        }
    }

    private FuelChunkLoaderService.PlaceReservation awaitPlaceOnly(Fixture fixture, String loaderId, UUID ownerUuid, int x, int y, int z)
            throws Exception {
        return fixture.await(fixture.service.reservePlace(
                loaderId, ownerUuid, "session-1", WORLD, "world", -64, 319, x, y, z, fixture.now));
    }

    @Test
    void applyBreakSavePoint1LogsLifecycleLine() throws Exception {
        Logger logger = Logger.getLogger(FuelChunkLoaderService.class.getName());
        var handler = new CapturingHandler();
        handler.setLevel(Level.INFO);
        logger.addHandler(handler);
        UUID ownerUuid = owner(91);
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("loader-lifecycle-1", ownerUuid, 40, 64, 40);
            fixture.breakToRemoving("loader-lifecycle-1", ownerUuid, false, "claim-lifecycle-1");
            assertEquals("REMOVING_PENDING_WORLD", fixture.row("loader-lifecycle-1").status());
        } finally {
            logger.removeHandler(handler);
        }
        assertTrue(
                handler.messages.contains(
                        "[QOL-LIFECYCLE] op=LOADER_BREAK state=REMOVING_PENDING_WORLD op_id=loader-lifecycle-1 player="
                                + ownerUuid),
                handler.messages.toString());
    }

    @Test
    void quotasPerPlayerPerChunkAndTotal24() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner1 = owner(1);
            fixture.placeOutOfFuel("p1-a", owner1, 0, 64, 0);
            fixture.placeOutOfFuel("p1-b", owner1, 16, 64, 0);
            FuelChunkLoaderService.PlaceReservation third =
                    awaitPlaceOnly(fixture, "p1-c", owner1, 32, 64, 0);
            assertFalse(third.reserved());
            assertEquals("PER_PLAYER_CAP", third.reason());
            assertNull(fixture.row("p1-c"));

            UUID owner2 = owner(2);
            FuelChunkLoaderService.PlaceReservation sameChunk =
                    awaitPlaceOnly(fixture, "p2-same-chunk", owner2, 1, 64, 1);
            assertFalse(sameChunk.reserved());
            assertEquals("PER_CHUNK_CAP", sameChunk.reason());

            for (int i = 0; i < 11; i++) {
                UUID each = owner(100 + i);
                fixture.placeOutOfFuel("bulk-" + i + "-a", each, (10 + i * 2) * 16, 64, 0);
                fixture.placeOutOfFuel("bulk-" + i + "-b", each, (11 + i * 2) * 16, 64, 0);
            }
            assertEquals(24L, fixture.await(fixture.service.countActiveLoaders()));
            FuelChunkLoaderService.PlaceReservation twentyFifth =
                    awaitPlaceOnly(fixture, "overflow", owner(999), 500 * 16, 64, 0);
            assertFalse(twentyFifth.reserved());
            assertEquals("TOTAL_CAP", twentyFifth.reason());
        }
    }

    @Test
    void reservedTtlReleasesWhenNeverApplied() throws Exception {
        try (Fixture fixture = new Fixture()) {
            awaitPlaceOnly(fixture, "ttl-1", owner(1), 0, 64, 0);
            fixture.world.markLoaded(WORLD, 0, 0);
            long created = fixture.row("ttl-1").createdMs();
            FuelChunkLoaderService.ReservedSweepResult notDue =
                    fixture.await(fixture.service.sweepExpiredReserved(created + FuelChunkLoaderService.TTL_MS, fixture.world));
            assertTrue(notDue.releasedLoaderIds().isEmpty(), "exactly at TTL boundary is not yet expired");
            FuelChunkLoaderService.ReservedSweepResult swept =
                    fixture.await(fixture.service.sweepExpiredReserved(created + FuelChunkLoaderService.TTL_MS + 1, fixture.world));
            assertEquals(java.util.List.of("ttl-1"), swept.releasedLoaderIds());
            assertEquals("REMOVED", fixture.row("ttl-1").status());
            String[] op = fixture.opRow(fixture.row("ttl-1").lastOpId());
            assertEquals("FAILED_ROLLED_BACK", op[0]);
            assertEquals("NOT_APPLICABLE", op[1]);
            assertEquals("NOT_APPLICABLE", op[2]);

            // Coordinate/chunk quota is freed after REMOVED.
            FuelChunkLoaderService.PlaceReservation again = awaitPlaceOnly(fixture, "ttl-2", owner(1), 0, 64, 0);
            assertTrue(again.reserved(), again.reason());
        }
    }

    @Test
    void reservedTtlQuarantinesWhenApplyStarted() throws Exception {
        try (Fixture fixture = new Fixture()) {
            awaitPlaceOnly(fixture, "ttl-bad", owner(1), 0, 64, 0);
            fixture.world.markLoaded(WORLD, 0, 0);
            fixture.service.markApplyStarted("ttl-bad");
            long created = fixture.row("ttl-bad").createdMs();
            FuelChunkLoaderService.ReservedSweepResult swept =
                    fixture.await(fixture.service.sweepExpiredReserved(created + 20_000L, fixture.world));
            assertEquals(java.util.List.of("ttl-bad"), swept.quarantinedLoaderIds());
            FuelChunkLoaderService.LoaderRow row = fixture.row("ttl-bad");
            assertEquals("REVIEW_REQUIRED", row.status());
            assertEquals(0L, row.remainingMs());
            assertEquals("REVIEW_REQUIRED", fixture.opRow(row.lastOpId())[0]);
        }
    }

    @Test
    void refuelAnyoneTransitionsAndVerifiesDat() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("fuel-1", owner(1), 0, 64, 0);
            UUID stranger = owner(77);
            long coal = QolConfig.FUEL_COAL_MS;
            FuelChunkLoaderService.RefuelReservation reservation =
                    fixture.await(fixture.service.reserveRefuel("fuel-1", stranger, coal, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            assertEquals("OUT_OF_FUEL", reservation.expectedStatus());
            assertEquals("PENDING", fixture.opRow(reservation.opId())[1]);
            assertEquals("NOT_APPLICABLE", fixture.opRow(reservation.opId())[2]);

            FuelChunkLoaderService.RefuelApplyResult applied = fixture.await(fixture.service.applyRefuel(
                    "fuel-1", reservation.opId(), coal, reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq(), reservation.expectedStatus(), false, fixture.now));
            assertTrue(applied.applied(), applied.reason());
            assertEquals("PAUSED_EMPTY", applied.newStatus());
            assertEquals(coal, applied.newRemainingMs());
            assertTrue(fixture.await(fixture.service.verifyRefuelDatAndCommit("fuel-1", reservation.opId(), fixture.now)));
            assertEquals("COMMITTED", fixture.opRow(reservation.opId())[0]);
            assertEquals("VERIFIED", fixture.opRow(reservation.opId())[1]);
        }
    }

    @Test
    void refuelCap72hRejectsWholeItemWithoutConsumption() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("fuel-cap", owner(1), 0, 64, 0);
            for (int i = 0; i < 6; i++) {
                fixture.refuelFully("fuel-cap", owner(2), QolConfig.FUEL_DIAMOND_MS);
            }
            FuelChunkLoaderService.LoaderRow full = fixture.row("fuel-cap");
            assertEquals(FuelChunkLoaderService.MAX_FUEL_MS, full.remainingMs());
            assertEquals(259200000L, full.remainingMs());

            FuelChunkLoaderService.RefuelReservation over = fixture.await(
                    fixture.service.reserveRefuel("fuel-cap", owner(2), QolConfig.FUEL_COAL_MS, fixture.now));
            assertFalse(over.reserved());
            assertEquals("FUEL_CAP_EXCEEDED", over.reason());
            FuelChunkLoaderService.LoaderRow after = fixture.row("fuel-cap");
            assertEquals(full.remainingMs(), after.remainingMs());
            assertEquals(full.checkpointSeq(), after.checkpointSeq(), "rejected refuel must not touch the row");

            FuelChunkLoaderService.RefuelReservation absurd = fixture.await(fixture.service.reserveRefuel(
                    "fuel-cap", owner(2), FuelChunkLoaderService.MAX_FUEL_MS + 1, fixture.now));
            assertFalse(absurd.reserved());
            assertEquals("FUEL_CAP_EXCEEDED", absurd.reason());
        }
    }

    @Test
    void refuelCasMismatchAndCheckpointSerialization() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("cas-1", owner(1), 0, 64, 0);
            fixture.refuelFully("cas-1", owner(1), QolConfig.FUEL_COAL_MS);

            FuelChunkLoaderService.RefuelReservation reservation =
                    fixture.await(fixture.service.reserveRefuel("cas-1", owner(1), QolConfig.FUEL_COAL_MS, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            // Reservation holds the DB-op slot from reserve time: checkpoints/other acquirers defer.
            assertTrue(fixture.service.isDbBusy("cas-1"));
            assertFalse(fixture.service.tryAcquireDbOp("cas-1"), "reservation slot blocks untokened acquirers");
            FuelChunkLoaderService.CheckpointResult deferredCheckpoint = fixture.await(fixture.service.checkpoint(
                    "cas-1", 1000L, reservation.expectedRuntimeGen(), reservation.expectedCheckpointSeq(), fixture.now));
            assertFalse(deferredCheckpoint.applied());
            assertEquals("DB_OP_IN_FLIGHT", deferredCheckpoint.reason());

            FuelChunkLoaderService.RefuelApplyResult stale = fixture.await(fixture.service.applyRefuel(
                    "cas-1", reservation.opId(), QolConfig.FUEL_COAL_MS, reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq() + 99, reservation.expectedStatus(), false, fixture.now));
            assertFalse(stale.applied());
            assertEquals("CAS_MISMATCH", stale.reason());
            assertEquals(reservation.expectedCheckpointSeq(), stale.newCheckpointSeq(), "fresh seq returned for retry");
            assertTrue(fixture.service.isDbBusy("cas-1"), "CAS retry path keeps the reservation slot");

            // Retry with the freshly re-read seq under the same reservation (no re-reservation).
            FuelChunkLoaderService.RefuelApplyResult applied = fixture.await(fixture.service.applyRefuel(
                    "cas-1", reservation.opId(), QolConfig.FUEL_COAL_MS, reservation.expectedRuntimeGen(),
                    stale.newCheckpointSeq(), reservation.expectedStatus(), false, fixture.now));
            assertTrue(applied.applied(), applied.reason());
            assertEquals(2 * QolConfig.FUEL_COAL_MS, applied.newRemainingMs());
            assertFalse(fixture.service.isDbBusy("cas-1"), "successful apply releases the reservation slot");

            FuelChunkLoaderService.LoaderRow row = fixture.row("cas-1");
            FuelChunkLoaderService.CheckpointResult notActive = fixture.await(fixture.service.checkpoint(
                    "cas-1", 1000L, row.runtimeGen(), row.checkpointSeq(), fixture.now));
            assertFalse(notActive.applied());
            assertEquals("NOT_ACTIVE", notActive.reason());
            assertFalse(FuelChunkLoaderService.isCheckpointDue(0L, FuelChunkLoaderService.CHECKPOINT_INTERVAL_MS - 1));
            assertTrue(FuelChunkLoaderService.isCheckpointDue(0L, FuelChunkLoaderService.CHECKPOINT_INTERVAL_MS));
        }
    }

    @Test
    void refuelRevalidationRollbackReleasesSlotAndLeavesNoApplying() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("fuel-rb", owner(1), 0, 64, 0);
            FuelChunkLoaderService.RefuelReservation reservation = fixture.await(
                    fixture.service.reserveRefuel("fuel-rb", owner(1), QolConfig.FUEL_COAL_MS, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            assertTrue(fixture.service.isDbBusy("fuel-rb"));
            assertTrue(fixture.await(fixture.service.rollbackRefuelReservation(
                    "fuel-rb", reservation.opId(), fixture.now)));
            String[] op = fixture.opRow(reservation.opId());
            assertEquals("FAILED_ROLLED_BACK", op[0], "revalidation failure must not leave APPLYING");
            assertEquals("NOT_APPLICABLE", op[1]);
            assertEquals("NOT_APPLICABLE", op[2]);
            assertFalse(fixture.service.isDbBusy("fuel-rb"), "rollback releases the reservation slot");
            FuelChunkLoaderService.LoaderRow row = fixture.row("fuel-rb");
            assertEquals("OUT_OF_FUEL", row.status(), "loader row untouched by rolled-back refuel");
            assertEquals(0L, row.remainingMs());
            assertNull(row.lastOpId(), "rolled-back op link cleared");
            // A fresh refuel can reserve immediately afterwards.
            assertTrue(fixture.await(fixture.service.reserveRefuel(
                    "fuel-rb", owner(1), QolConfig.FUEL_COAL_MS, fixture.now)).reserved());
        }
    }

    @Test
    void listPausedLoadersReadsDbWideAfterRestartShape() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("paused-1", owner(1), 0, 64, 0);
            fixture.refuelFully("paused-1", owner(1), QolConfig.FUEL_COAL_MS);
            fixture.placeOutOfFuel("paused-2", owner(2), 16, 64, 0);
            fixture.refuelFully("paused-2", owner(2), QolConfig.FUEL_COAL_MS);
            // DB-wide listing (what restart / first-join resume must use, index-independent).
            var paused = fixture.await(fixture.service.listPausedLoaders());
            assertEquals(2, paused.size());
            assertTrue(paused.stream().anyMatch(r -> "paused-1".equals(r.loaderId())));
            assertTrue(paused.stream().anyMatch(r -> "paused-2".equals(r.loaderId())));
        }
    }

    @Test
    void resolveApproveRequiresStaticAbsenceOrManualConfirmation() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("resolve-appr", owner(1), 0, 64, 0);
            fixture.refuelFully("resolve-appr", owner(1), QolConfig.FUEL_COAL_MS);
            String claimId = UUID.randomUUID().toString();
            fixture.breakToRemoving("resolve-appr", owner(1), false, claimId);
            assertFalse(fixture.await(fixture.service.stageAUnlock("resolve-appr",
                    new FuelChunkLoaderService.StageAObservation(true, true, true, null, null), fixture.now)));
            FuelChunkLoaderService.LoaderRow review = fixture.row("resolve-appr");
            assertEquals("REVIEW_REQUIRED", review.status());

            // Approve without any proof fails closed and leaves the row quarantined.
            assertFalse(FuelChunkLoaderService.evaluateResolveApprovePrecondition(
                    "REMOVED", "PENDING_CLAIM", null, false, "note"));
            assertFalse(fixture.await(fixture.service.resolveLoaderAfterReview(
                    "resolve-appr", claimId, "REMOVED", "PENDING_CLAIM",
                    review.runtimeGen(), review.checkpointSeq(), "CONSOLE", "approve please", fixture.now)));
            assertEquals("REVIEW_REQUIRED", fixture.row("resolve-appr").status());

            // Manual confirmation without an audit note is also insufficient.
            assertFalse(FuelChunkLoaderService.evaluateResolveApprovePrecondition(
                    "REMOVED", "PENDING_CLAIM", null, true, "  "));

            // Static absence proof (strict AND) approves.
            assertTrue(FuelChunkLoaderService.evaluateResolveApprovePrecondition(
                    "REMOVED", "PENDING_CLAIM",
                    new FuelChunkLoaderService.StageAObservation(true, false, true, null, null), false, ""));
            FuelChunkLoaderService.LoaderRow review2 = fixture.row("resolve-appr");
            assertTrue(fixture.await(fixture.service.resolveLoaderAfterReview(
                    "resolve-appr", claimId, "REMOVED", "PENDING_CLAIM",
                    review2.runtimeGen(), review2.checkpointSeq(), "CONSOLE", "static absence proven",
                    new FuelChunkLoaderService.StageAObservation(true, false, true, null, null), false, fixture.now)));
            assertEquals("REMOVED", fixture.row("resolve-appr").status());
            assertEquals("PENDING_CLAIM", fixture.await(fixture.service.getReturn(claimId)).status());

            // Void destinations never need the approve precondition.
            assertTrue(FuelChunkLoaderService.evaluateResolveApprovePrecondition(
                    "OUT_OF_FUEL", "VOIDED_MANUAL", null, false, null));
        }
    }

    @Test
    void breakReservationFirstSavePoint1AndCoordinateProtection() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            fixture.placeOutOfFuel("break-1", ownerUuid, 3, 64, 5);
            fixture.refuelFully("break-1", ownerUuid, QolConfig.FUEL_COAL_MS);
            FuelChunkLoaderService.LoaderRow before = fixture.row("break-1");

            FuelChunkLoaderService.BreakEntryDecision ownerDecision =
                    FuelChunkLoaderService.evaluateBreakEntry(before, ownerUuid, false, false);
            assertTrue(ownerDecision.cancelEvent());
            assertTrue(ownerDecision.allowed());
            assertFalse(FuelChunkLoaderService.evaluateBreakEntry(before, owner(2), false, false).allowed());
            assertTrue(FuelChunkLoaderService.evaluateBreakEntry(before, owner(2), true, false).allowed());

            String claimId = UUID.randomUUID().toString();
            FuelChunkLoaderService.BreakReservation reservation =
                    fixture.await(fixture.service.reserveBreak("break-1", ownerUuid, false, claimId, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            // Reservation-first: loader row is still untouched, the physical block still exists.
            FuelChunkLoaderService.LoaderRow reservedRow = fixture.row("break-1");
            assertEquals("PAUSED_EMPTY", reservedRow.status());
            assertEquals(QolConfig.FUEL_COAL_MS, reservedRow.remainingMs());
            assertTrue(fixture.world.isBlockLodestone(WORLD, 3, 64, 5));
            String[] op = fixture.opRow(reservation.opId());
            assertEquals("APPLYING", op[0]);
            assertEquals("NOT_APPLICABLE", op[1]);
            assertEquals("PENDING", op[2]);
            FuelChunkLoaderService.ReturnRow pending = fixture.await(fixture.service.getReturn(claimId));
            assertEquals("LOCKED_PENDING_WORLD_SAVE", pending.status());
            assertEquals(1L, pending.claimGen());
            assertEquals(ownerUuid, pending.ownerUuid());
            assertTrue(fixture.service.isDbBusy("break-1"), "exclusive lock held during break reservation");

            fixture.service.markApplyStarted("break-1");
            fixture.world.removeLodestone(WORLD, 3, 64, 5);
            assertTrue(fixture.await(fixture.service.applyBreakSavePoint1("break-1", reservation.opId(), claimId,
                    reservation.expectedStatus(), reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq(), 12345L, fixture.now)));
            FuelChunkLoaderService.LoaderRow removing = fixture.row("break-1");
            assertEquals("REMOVING_PENDING_WORLD", removing.status());
            assertEquals(0L, removing.remainingMs(), "remaining fuel is extinguished at save point 1");
            assertEquals(12345L, removing.breakGameTime());
            assertEquals("LIVE_APPLIED", fixture.opRow(reservation.opId())[0]);
            assertEquals("LOCKED_PENDING_WORLD_SAVE", fixture.await(fixture.service.getReturn(claimId)).status());
            assertFalse(fixture.service.isDbBusy("break-1"));

            assertTrue(FuelChunkLoaderService.isProtectedStatus(removing.status()));
            FuelChunkLoaderService.PlaceEntryDecision protectedPlace = FuelChunkLoaderService.evaluatePlaceEntry(
                    true, (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED, WORLD, 3, 64, 5,
                    removing, removing, 0L, 1L, QolConfig.defaults());
            assertTrue(protectedPlace.cancelEvent());
            assertFalse(protectedPlace.allowed());
            FuelChunkLoaderService.PlaceReservation otherPlace =
                    awaitPlaceOnly(fixture, "break-other", owner(9), 3, 64, 5);
            assertFalse(otherPlace.reserved(), "REMOVING_PENDING_WORLD coordinate/chunk stays exclusive");
        }
    }

    @Test
    void breakRollbackBeforeApplyVoidsReturnAndAllowsRebreak() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            fixture.placeOutOfFuel("break-rb", ownerUuid, 0, 64, 0);
            fixture.refuelFully("break-rb", ownerUuid, QolConfig.FUEL_COAL_MS);
            String claim1 = UUID.randomUUID().toString();
            FuelChunkLoaderService.BreakReservation first =
                    fixture.await(fixture.service.reserveBreak("break-rb", ownerUuid, false, claim1, fixture.now));
            assertTrue(first.reserved(), first.reason());
            assertTrue(fixture.await(fixture.service.rollbackBreakBeforeApply("break-rb", first.opId(), claim1, fixture.now)));
            String[] op = fixture.opRow(first.opId());
            assertEquals("FAILED_ROLLED_BACK", op[0]);
            assertEquals("NOT_APPLICABLE", op[1]);
            assertEquals("NOT_APPLICABLE", op[2]);
            assertEquals("VOIDED_MANUAL", fixture.await(fixture.service.getReturn(claim1)).status());
            FuelChunkLoaderService.LoaderRow row = fixture.row("break-rb");
            assertEquals("PAUSED_EMPTY", row.status());
            assertEquals(QolConfig.FUEL_COAL_MS, row.remainingMs());
            assertFalse(fixture.service.isDbBusy("break-rb"));

            String claim2 = UUID.randomUUID().toString();
            FuelChunkLoaderService.BreakReservation second =
                    fixture.await(fixture.service.reserveBreak("break-rb", ownerUuid, false, claim2, fixture.now));
            assertTrue(second.reserved(), "voided return frees the partial-unique slot: " + second.reason());
        }
    }

    @Test
    void stageAPredicateIsStrictAnd() {
        FuelChunkLoaderService.StageAObservation ok =
                new FuelChunkLoaderService.StageAObservation(true, false, true, null, null);
        assertTrue(FuelChunkLoaderService.stageAAllowsUnlock(ok, "loader-1", 0, 64, 0));
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(
                new FuelChunkLoaderService.StageAObservation(true, true, true, null, null), "loader-1", 0, 64, 0));
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(
                new FuelChunkLoaderService.StageAObservation(true, false, true, "loader-1", null), "loader-1", 0, 64, 0),
                "half-remnant: loader_id only");
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(
                new FuelChunkLoaderService.StageAObservation(true, false, true, null, "0,64,0"), "loader-1", 0, 64, 0),
                "half-remnant: loader_pos only");
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(
                new FuelChunkLoaderService.StageAObservation(false, false, true, null, null), "loader-1", 0, 64, 0));
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(
                new FuelChunkLoaderService.StageAObservation(true, false, false, null, null), "loader-1", 0, 64, 0));
        assertFalse(FuelChunkLoaderService.stageAAllowsUnlock(null, "loader-1", 0, 64, 0));
    }

    @Test
    void stageAUnlockSuccessFreesQuotaAndOpensClaim() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String claimId = UUID.randomUUID().toString();
            fixture.claimableLoader("stage-ok", owner(1), 0, 64, 0, claimId);
            FuelChunkLoaderService.LoaderRow row = fixture.row("stage-ok");
            assertEquals("REMOVED", row.status());
            assertEquals(0L, row.remainingMs());
            FuelChunkLoaderService.ReturnRow pending = fixture.await(fixture.service.getReturn(claimId));
            assertEquals("PENDING_CLAIM", pending.status());
            String[] op = fixture.opRow(pending.claimOpId());
            assertEquals("COMMITTED", op[0]);
            assertEquals("VERIFIED", op[2]);
            assertEquals(0L, fixture.await(fixture.service.countActiveLoaders()));
        }
    }

    @Test
    void stageAUnlockFailureQuarantinesAndKeepsReturnLock() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("stage-bad", owner(1), 0, 64, 0);
            String claimId = UUID.randomUUID().toString();
            FuelChunkLoaderService.BreakReservation reservation =
                    fixture.breakToRemoving("stage-bad", owner(1), false, claimId);
            // Lodestone remnant (world rollback) despite absent PDC: strict AND must fail.
            assertFalse(fixture.await(fixture.service.stageAUnlock("stage-bad",
                    new FuelChunkLoaderService.StageAObservation(true, true, true, null, null), fixture.now)));
            FuelChunkLoaderService.LoaderRow row = fixture.row("stage-bad");
            assertEquals("REVIEW_REQUIRED", row.status());
            assertEquals("REVIEW_REQUIRED", fixture.await(fixture.service.getReturn(claimId)).status());
            assertEquals("REVIEW_REQUIRED", fixture.opRow(reservation.opId())[0]);
            assertTrue(FuelChunkLoaderService.isProtectedStatus(row.status()));
        }
    }

    @Test
    void claimOwnerOnlyRollbackAndComplete() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            String claimId = UUID.randomUUID().toString();
            fixture.claimableLoader("claim-1", ownerUuid, 0, 64, 0, claimId);

            FuelChunkLoaderService.ClaimReservation stolen =
                    fixture.await(fixture.service.reserveClaim(claimId, owner(2), fixture.now));
            assertFalse(stolen.reserved());
            assertEquals("OWNER_ONLY", stolen.reason());
            assertEquals("PENDING_CLAIM", fixture.await(fixture.service.getReturn(claimId)).status());

            FuelChunkLoaderService.ClaimReservation reservation =
                    fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            assertEquals(1L, reservation.claimGenBefore());
            assertEquals(2L, reservation.claimGenAfter());
            assertEquals("CLAIMING", fixture.await(fixture.service.getReturn(claimId)).status());
            FuelChunkLoaderService.ClaimReservation concurrent =
                    fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now));
            assertFalse(concurrent.reserved());

            assertTrue(fixture.await(fixture.service.rollbackClaimBeforeGrant(
                    claimId, reservation.opId(), reservation.claimGenBefore(), fixture.now)));
            FuelChunkLoaderService.ReturnRow rolledBack = fixture.await(fixture.service.getReturn(claimId));
            assertEquals("PENDING_CLAIM", rolledBack.status());
            assertEquals(3L, rolledBack.claimGen());
            String[] op = fixture.opRow(reservation.opId());
            assertEquals("FAILED_ROLLED_BACK", op[0]);
            assertEquals("NOT_APPLICABLE", op[1]);

            FuelChunkLoaderService.ClaimReservation second =
                    fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now));
            assertTrue(second.reserved(), second.reason());
            assertTrue(fixture.await(fixture.service.markClaimLiveApplied(claimId, second.opId(), fixture.now)));
            assertTrue(fixture.await(fixture.service.completeClaim(
                    claimId, second.opId(), second.claimGenBefore(), ownerUuid, fixture.now)));
            assertEquals("CLAIMED", fixture.await(fixture.service.getReturn(claimId)).status());
            op = fixture.opRow(second.opId());
            assertEquals("COMMITTED", op[0]);
            assertEquals("VERIFIED", op[1]);
            assertFalse(fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now)).reserved());
        }
    }

    @Test
    void claimingStartupRecoveryQuarantines() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            String claimId = UUID.randomUUID().toString();
            fixture.claimableLoader("claim-rec", ownerUuid, 0, 64, 0, claimId);
            FuelChunkLoaderService.ClaimReservation reservation =
                    fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            assertEquals(java.util.List.of(claimId),
                    fixture.await(fixture.service.recoverClaimingOnStartup(fixture.now)));
            assertEquals("REVIEW_REQUIRED", fixture.await(fixture.service.getReturn(claimId)).status());
            assertEquals("REVIEW_REQUIRED", fixture.opRow(reservation.opId())[0]);
        }
    }

    @Test
    void manualResolveAfterStageAReviewRenormalisesFuelAndAllowsRebreak() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            fixture.placeOutOfFuel("resolve-1", ownerUuid, 0, 64, 0);
            fixture.refuelFully("resolve-1", ownerUuid, QolConfig.FUEL_COAL_MS);
            String claimId = UUID.randomUUID().toString();
            fixture.breakToRemoving("resolve-1", ownerUuid, false, claimId);
            assertFalse(fixture.await(fixture.service.stageAUnlock("resolve-1",
                    new FuelChunkLoaderService.StageAObservation(true, true, true, null, null), fixture.now)));
            FuelChunkLoaderService.LoaderRow review = fixture.row("resolve-1");
            assertTrue(fixture.await(fixture.service.resolveLoaderAfterReview(
                    "resolve-1", claimId, "OUT_OF_FUEL", "VOIDED_MANUAL",
                    review.runtimeGen(), review.checkpointSeq(), "CONSOLE", "savepoint1 rollback", fixture.now)));
            FuelChunkLoaderService.LoaderRow resolved = fixture.row("resolve-1");
            assertEquals("OUT_OF_FUEL", resolved.status());
            assertEquals(0L, resolved.remainingMs(), "manual resolution re-normalises remaining_ms to 0");
            assertEquals("VOIDED_MANUAL", fixture.await(fixture.service.getReturn(claimId)).status());

            // World rolled back: the lodestone is physically back; a fresh break must be reservable.
            fixture.world.placeLodestone(WORLD, 0, 64, 0, "resolve-1");
            FuelChunkLoaderService.BreakReservation again = fixture.await(fixture.service.reserveBreak(
                    "resolve-1", ownerUuid, false, UUID.randomUUID().toString(), fixture.now));
            assertTrue(again.reserved(), again.reason());
        }
    }

    @Test
    void breakSavePoint1CasFailureKeepsApplyMarksAndQuarantines() throws Exception {
        // P2-5: the physical block is already gone when save point 1 runs, so a CAS failure must
        // keep the apply-started marks (loader + shared registry by op) and quarantine to
        // REVIEW_REQUIRED instead of clearing marks and releasing the slot unconditionally.
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            fixture.placeOutOfFuel("break-fail", ownerUuid, 0, 64, 0);
            fixture.refuelFully("break-fail", ownerUuid, QolConfig.FUEL_COAL_MS);
            String claimId = UUID.randomUUID().toString();
            FuelChunkLoaderService.BreakReservation reservation =
                    fixture.await(fixture.service.reserveBreak("break-fail", ownerUuid, false, claimId, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            fixture.service.markApplyStarted("break-fail", reservation.opId());
            fixture.world.removeLodestone(WORLD, 0, 64, 0);

            assertFalse(fixture.await(fixture.service.applyBreakSavePoint1("break-fail", reservation.opId(), claimId,
                    reservation.expectedStatus(), reservation.expectedRuntimeGen(),
                    reservation.expectedCheckpointSeq() + 99, 12345L, fixture.now)));

            FuelChunkLoaderService.LoaderRow row = fixture.row("break-fail");
            assertEquals("REVIEW_REQUIRED", row.status());
            assertEquals(0L, row.remainingMs());
            assertEquals("REVIEW_REQUIRED", fixture.await(fixture.service.getReturn(claimId)).status());
            assertEquals("REVIEW_REQUIRED", fixture.opRow(reservation.opId())[0]);
            assertTrue(fixture.service.hasApplyStarted("break-fail"), "loader apply mark retained on failure");
            assertTrue(fixture.service.applyStartedRegistry().hasApplyStarted(reservation.opId()),
                    "shared registry op mark retained on failure");
            assertTrue(fixture.service.hasApplyStartedOp(reservation.opId()));
            assertTrue(fixture.service.isDbBusy("break-fail"), "exclusive slot retained on failure (fail-closed)");
        }
    }

    @Test
    void claimCompleteClearsSharedMarkOnlyOnDurableSuccess() throws Exception {
        // Item 4 (service side): the command marks the claim op before the physical grant;
        // completeClaim clears that mark only when the CLAIMED TX lands.
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            String claimId = UUID.randomUUID().toString();
            fixture.claimableLoader("claim-mark", ownerUuid, 0, 64, 0, claimId);
            FuelChunkLoaderService.ClaimReservation reservation =
                    fixture.await(fixture.service.reserveClaim(claimId, ownerUuid, fixture.now));
            assertTrue(reservation.reserved(), reservation.reason());
            fixture.service.applyStartedRegistry().markApplyStarted(reservation.opId());
            assertTrue(fixture.service.applyStartedRegistry().hasApplyStarted(reservation.opId()));
            assertTrue(fixture.await(fixture.service.markClaimLiveApplied(claimId, reservation.opId(), fixture.now)));

            // Wrong generation: completion fails and the mark must remain.
            assertFalse(fixture.await(fixture.service.completeClaim(
                    claimId, reservation.opId(), reservation.claimGenBefore() + 5, ownerUuid, fixture.now)));
            assertTrue(fixture.service.applyStartedRegistry().hasApplyStarted(reservation.opId()),
                    "failed completion keeps the apply-started mark");

            assertTrue(fixture.await(fixture.service.completeClaim(
                    claimId, reservation.opId(), reservation.claimGenBefore(), ownerUuid, fixture.now)));
            assertFalse(fixture.service.applyStartedRegistry().hasApplyStarted(reservation.opId()),
                    "durable CLAIMED clears the apply-started mark");
        }
    }

    @Test
    void entryDecisionsForPlaceAndRefuel() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.placeOutOfFuel("entry-1", owner(1), 0, 64, 0);
            FuelChunkLoaderService.LoaderRow row = fixture.row("entry-1");
            FuelChunkLoaderService.RefuelEntryDecision refuelOk = FuelChunkLoaderService.evaluateRefuelEntry(
                    row, QolConfig.FUEL_COAL_MS, FuelChunkLoaderService.MAX_FUEL_MS, false);
            assertTrue(refuelOk.cancelEvent());
            assertTrue(refuelOk.allowed());
            assertFalse(FuelChunkLoaderService.evaluateRefuelEntry(
                    row, FuelChunkLoaderService.MAX_FUEL_MS + 1, FuelChunkLoaderService.MAX_FUEL_MS, false).allowed());
            assertFalse(FuelChunkLoaderService.evaluateRefuelEntry(row, null, FuelChunkLoaderService.MAX_FUEL_MS, false).allowed());

            LoaderProtectionPort proven = (w, x, y, z) -> LoaderProtectionPort.Verdict.PROVEN_UNOWNED;
            assertEquals("NOT_LOADER_ITEM", FuelChunkLoaderService.evaluatePlaceEntry(
                    false, proven, WORLD, 32, 64, 0, null, null, 0L, 0L, QolConfig.defaults()).reason());
            FuelChunkLoaderService.PlaceEntryDecision unknownProtection = FuelChunkLoaderService.evaluatePlaceEntry(
                    true, null, WORLD, 32, 64, 0, null, null, 0L, 0L, QolConfig.defaults());
            assertEquals("PROTECTION_UNKNOWN", unknownProtection.reason());
            assertTrue(unknownProtection.cancelEvent(), "loader item never falls through to vanilla place");
            assertFalse(unknownProtection.allowed());
            FuelChunkLoaderService.PlaceEntryDecision totalCap = FuelChunkLoaderService.evaluatePlaceEntry(
                    true, proven, WORLD, 32, 64, 0, null, null, 0L, 24L, QolConfig.defaults());
            assertEquals("TOTAL_CAP", totalCap.reason());
            assertTrue(totalCap.cancelEvent(), "cap-reached loader item is cancelled, never vanilla-placed");
            FuelChunkLoaderService.PlaceEntryDecision perPlayerCap = FuelChunkLoaderService.evaluatePlaceEntry(
                    true, proven, WORLD, 32, 64, 0, null, null, 2L, 2L, QolConfig.defaults());
            assertEquals("PER_PLAYER_CAP", perPlayerCap.reason());
            assertTrue(perPlayerCap.cancelEvent());
            FuelChunkLoaderService.PlaceEntryDecision ok = FuelChunkLoaderService.evaluatePlaceEntry(
                    true, proven, WORLD, 32, 64, 0, null, null, 0L, 0L, QolConfig.defaults());
            assertTrue(ok.cancelEvent());
            assertTrue(ok.allowed());
            assertNotNull(ok.reason());
        }
    }

    @Test
    void reserveBreakAndRefuelPersistWorldYRangeOnOpRow() throws Exception {
        // Stage A save point 2 reads the loader region through qol_ops.world_min_y/world_max_y;
        // a NULL range made the break observation unreadable and forced REVIEW_REQUIRED.
        try (Fixture fixture = new Fixture()) {
            UUID ownerUuid = owner(1);
            fixture.placeOutOfFuel("break-yrange", ownerUuid, 0, 64, 0);
            FuelChunkLoaderService.BreakReservation breakReservation = fixture.await(fixture.service.reserveBreak(
                    "break-yrange", ownerUuid, false, "claim-yrange", fixture.now, -64, 320));
            assertTrue(breakReservation.reserved(), breakReservation.reason());
            Integer[] breakY = fixture.opYRange(breakReservation.opId());
            assertNotNull(breakY);
            assertEquals(Integer.valueOf(-64), breakY[0]);
            assertEquals(Integer.valueOf(320), breakY[1]);

            // LOADER_REFUEL op rows carry the same Y range (recorded for Stage A consistency).
            fixture.placeOutOfFuel("refuel-yrange", ownerUuid, 16, 64, 0);
            FuelChunkLoaderService.RefuelReservation refuelReservation = fixture.await(fixture.service.reserveRefuel(
                    "refuel-yrange", ownerUuid, QolConfig.FUEL_COAL_MS, fixture.now, -64, 320));
            assertTrue(refuelReservation.reserved(), refuelReservation.reason());
            Integer[] refuelY = fixture.opYRange(refuelReservation.opId());
            assertNotNull(refuelY);
            assertEquals(Integer.valueOf(-64), refuelY[0]);
            assertEquals(Integer.valueOf(320), refuelY[1]);
        }
    }
}
