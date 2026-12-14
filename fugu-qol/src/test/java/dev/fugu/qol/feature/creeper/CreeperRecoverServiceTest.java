package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CreeperRecoverServiceTest {

    @TempDir Path tempDir;

    private static ChunkSealTracker.CellKey cell(UUID w, int x, int y, int z) {
        return new ChunkSealTracker.CellKey(w, x, y, z);
    }

    private static CreeperPorts.Ports allowingPorts() {
        return new CreeperPorts.Ports(
                (world, x, y, z) -> CreeperPorts.ProtectionVerdict.PROVEN_UNOWNED,
                (world, name) -> true,
                (world, x, y, z) -> false);
    }

    private record Fixture(QolDatabase db, CreeperStore store, ChunkSealTracker tracker, CreeperRecoverService service, UUID world) {}

    private Fixture openFixture(String name, CreeperPorts.Ports ports) throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve(name));
        db.open();
        var store = new CreeperStore(db);
        var tracker = new ChunkSealTracker(1);
        var service = new CreeperRecoverService(store, ports, QolConfig.defaults(), tracker, new CreeperMetrics());
        return new Fixture(db, store, tracker, service, UUID.randomUUID());
    }

    private void sealChunk(Fixture f, int cx, int cz, Map<ChunkSealTracker.CellKey, String> map) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                f.tracker().onChunkLoad(f.world(), cx + dx, cz + dz, true);
            }
        }
        f.tracker().recordFirstShot(f.world(), cx, cz, map, 100);
        assertTrue(f.tracker().trySeal(f.world(), cx, cz, map, 101));
        assertFalse(f.tracker().isSealed(f.world(), cx, cz), "pending until durable confirm");
        assertTrue(f.tracker().confirmSealDurable(f.world(), cx, cz));
        assertTrue(f.tracker().isSealed(f.world(), cx, cz));
    }

    @Test
    void failClosedPortsNeverReserve() throws Exception {
        var f = openFixture("fc.db", CreeperPorts.Ports.failClosed());
        try {
            var coord = cell(f.world(), 0, 64, 0);
            sealChunk(f, 0, 0, Map.of(coord, "minecraft:stone"));
            var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
            var res =
                    f.service()
                            .reservePoint1(
                                    "op-x", f.world(), "world", java.util.List.of(candidate),
                                    Map.of(coord, "minecraft:stone"), f.tracker().sealedMap(f.world(), 0, 0),
                                    0, 1, f.tracker().sessionSeq(f.world(), 0, 0), true, 0, 100,
                                    true, false, true);
            assertTrue(res.isEmpty(), "vanilla-world fail-closed must reject capture");
        } finally {
            f.db().onDisable(false);
        }
    }

    @Test
    void fullChainReservePersistRemoveRestoreReinitialize() throws Exception {
        var f = openFixture("full.db", allowingPorts());
        try {
            var coord = cell(f.world(), 0, 64, 0);
            var neighbor = cell(f.world(), 1, 64, 0);
            // seal chunk (0,0) with the candidate + all six face neighbors (pass-1 requires a
            // sealed value for every plain neighbor)
            Map<ChunkSealTracker.CellKey, String> sealed = new HashMap<>();
            sealed.put(coord, "minecraft:stone");
            for (var n : CreeperRecoverService.neighbors6(coord)) {
                sealed.put(n, "minecraft:dirt");
            }
            sealChunk(f, 0, 0, sealed);

            var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
            Map<ChunkSealTracker.CellKey, String> current = new HashMap<>(sealed);
            current.put(coord, "minecraft:stone");

            var reservation =
                    f.service()
                            .reservePoint1(
                                    "op-full", f.world(), "world", java.util.List.of(candidate),
                                    current, sealed, 0, 1, f.tracker().sessionSeq(f.world(), 0, 0), true, 0, 100,
                                    true, false, true);
            assertTrue(reservation.isPresent());
            assertEquals(200, reservation.get().expireTick());

            Boolean persisted =
                    f.service()
                            .persistPoint2(reservation.get(), java.util.List.of(), "creeper:op-full", "world", 0,
                                    f.tracker().sessionSeq(f.world(), 0, 0), 10_000, 1000)
                            .get(5, TimeUnit.SECONDS);
            assertTrue(persisted);
            assertFalse(reservation.get().expiredAt(10_000), "backed reservations never TTL-expire");

            // pass 1 clean
            assertTrue(
                    f.service()
                            .pass1AllClean(
                                    java.util.List.of(candidate), Set.of(), current, sealed,
                                    true, false, true, 0, 0,
                                    f.tracker().sessionSeq(f.world(), 0, 0), f.tracker().sessionSeq(f.world(), 0, 0)));

            // pass1 fails on a neighbor mismatch
            var badCurrent = new HashMap<>(current);
            badCurrent.put(neighbor, "minecraft:air");
            assertFalse(
                    f.service()
                            .pass1AllClean(
                                    java.util.List.of(candidate), Set.of(), badCurrent, sealed,
                                    true, false, true, 0, 0,
                                    f.tracker().sessionSeq(f.world(), 0, 0), f.tracker().sessionSeq(f.world(), 0, 0)));

            // point 4: self removal through a fake world map
            Map<ChunkSealTracker.CellKey, String> world = new ConcurrentHashMap<>(current);
            Boolean removed =
                    f.service()
                            .applySelfRemoval(
                                    "op-full",
                                    java.util.List.of(candidate),
                                    c -> {
                                        world.put(c, "minecraft:air");
                                        return "minecraft:air";
                                    },
                                    2000)
                            .get(5, TimeUnit.SECONDS);
            assertTrue(removed);
            assertEquals(1, f.tracker().cellState(coord).cellGen());
            assertFalse(f.tracker().cellState(coord).tainted());

            var cells = f.store().loadCellsOfOp("op-full").get(5, TimeUnit.SECONDS);
            var restoreCell = cells.get(0);
            assertEquals("SELF_REMOVED", restoreCell.status());

            // point 5 gate: entity conflict waits, clean proceeds
            var neighborData = new HashMap<ChunkSealTracker.CellKey, String>();
            for (var n : CreeperRecoverService.neighbors6(coord)) {
                neighborData.put(n, world.getOrDefault(n, current.get(n)));
            }
            neighborData.put(neighbor, "minecraft:dirt");
            var origins = Map.of(coord, "minecraft:stone");
            assertEquals(
                    CreeperRecoverService.RestoreDecision.WAIT_CONFLICT,
                    f.service()
                            .preRestoreGate(
                                    restoreCell, "minecraft:air", neighborData, sealed, Set.of(), origins,
                                    0, true, true, false, true, true, 0));
            assertEquals(
                    CreeperRecoverService.RestoreDecision.SKIP_CONFLICT,
                    f.service()
                            .preRestoreGate(
                                    restoreCell, "minecraft:air", neighborData, sealed, Set.of(), origins,
                                    0, true, true, false, true, true, 5));
            assertEquals(
                    CreeperRecoverService.RestoreDecision.PROCEED,
                    f.service()
                            .preRestoreGate(
                                    restoreCell, "minecraft:air", neighborData, sealed, Set.of(), origins,
                                    0, true, true, false, true, false, 0));

            // mark RESTORING then point 6 restore
            assertEquals(1, f.store().markRestoringTx(restoreCell.cellOpId(), 3000).get(5, TimeUnit.SECONDS));
            Boolean restored =
                    f.service()
                            .applyRestore(
                                    restoreCell,
                                    "op-full",
                                    c -> {
                                        world.put(c, "minecraft:stone");
                                        return "minecraft:stone";
                                    },
                                    "minecraft:stone",
                                    4000)
                            .get(5, TimeUnit.SECONDS);
            assertTrue(restored);
            // memory reinitialized: capture-eligible again
            assertEquals(0, f.tracker().cellState(coord).cellGen());
            assertFalse(f.tracker().cellState(coord).tainted());
            assertTrue(f.tracker().isCleanForCapture(coord));
            var after = f.store().loadCellsOfOp("op-full").get(5, TimeUnit.SECONDS);
            assertEquals("RESTORED", after.get(0).status());
            assertEquals(2, after.get(0).restoredCellGen());
        } finally {
            f.db().onDisable(false);
        }
    }

    private CreeperRecoverService registryService(Fixture f, ApplyStartedRegistry registry) {
        return new CreeperRecoverService(
                f.store(), allowingPorts(), () -> QolConfig.defaults(), f.tracker(), new CreeperMetrics(), registry);
    }

    /** Drives one cell RESERVED -> SELF_REMOVED -> RESTORING on the given service. */
    private CreeperStore.RestoreCell driveToRestoring(Fixture f, CreeperRecoverService service, String opId)
            throws Exception {
        var coord = cell(f.world(), 0, 64, 0);
        Map<ChunkSealTracker.CellKey, String> sealed = new HashMap<>();
        sealed.put(coord, "minecraft:stone");
        for (var n : CreeperRecoverService.neighbors6(coord)) {
            sealed.put(n, "minecraft:dirt");
        }
        sealChunk(f, 0, 0, sealed);
        var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
        Map<ChunkSealTracker.CellKey, String> current = new HashMap<>(sealed);
        var reservation =
                service.reservePoint1(
                        opId, f.world(), "world", java.util.List.of(candidate),
                        current, sealed, 0, 1, f.tracker().sessionSeq(f.world(), 0, 0), true, 0, 100,
                        true, false, true);
        assertTrue(reservation.isPresent());
        assertTrue(
                service.persistPoint2(reservation.get(), java.util.List.of(), "creeper:" + opId, "world", 0,
                                f.tracker().sessionSeq(f.world(), 0, 0), 10_000, 1000)
                        .get(5, TimeUnit.SECONDS));
        assertTrue(
                service.applySelfRemoval(opId, java.util.List.of(candidate), c -> "minecraft:air", 2000)
                        .get(5, TimeUnit.SECONDS));
        var restoreCell = f.store().loadCellsOfOp(opId).get(5, TimeUnit.SECONDS).get(0);
        assertEquals(1, f.store().markRestoringTx(restoreCell.cellOpId(), 3000).get(5, TimeUnit.SECONDS));
        return restoreCell;
    }

    @Test
    void preloadWorldEpochsLoadsDbEpochsIntoCache() throws Exception {
        var f = openFixture("epoch.db", allowingPorts());
        try {
            assertFalse(f.service().isWorldEpochLoaded(f.world()), "not loaded before preload");
            assertTrue(f.service().cachedWorldEpoch(f.world()).isEmpty());
            f.store().incrementWorldEpochsTx(java.util.List.of(f.world()), 1000).get(5, TimeUnit.SECONDS);
            f.store().incrementWorldEpochsTx(java.util.List.of(f.world()), 2000).get(5, TimeUnit.SECONDS);
            var loaded = f.service().preloadWorldEpochs(java.util.List.of(f.world())).get(5, TimeUnit.SECONDS);
            assertEquals(2L, loaded.get(f.world()));
            assertTrue(f.service().isWorldEpochLoaded(f.world()));
            assertEquals(Optional.of(2L), f.service().cachedWorldEpoch(f.world()));
            assertEquals(2L, f.service().currentWorldEpochCached(f.world()));
            assertFalse(f.service().isWorldEpochLoaded(UUID.randomUUID()), "unknown world stays unloaded");
        } finally {
            f.db().onDisable(false);
        }
    }

    @Test
    void selfRemovalClearsMarkOnDurableSuccessAndKeepsMarkOnFailure() throws Exception {
        // Success: SELF_REMOVED + LIVE_APPLIED durable -> mark cleared.
        var ok = openFixture("reg-ok.db", allowingPorts());
        try {
            var registry = new ApplyStartedRegistry();
            var service = registryService(ok, registry);
            var coord = cell(ok.world(), 0, 64, 0);
            Map<ChunkSealTracker.CellKey, String> sealed = new HashMap<>(Map.of(coord, "minecraft:stone"));
            sealChunk(ok, 0, 0, sealed);
            var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
            var reservation =
                    service.reservePoint1(
                            "op-reg-ok", ok.world(), "world", java.util.List.of(candidate),
                            sealed, sealed, 0, 1, ok.tracker().sessionSeq(ok.world(), 0, 0), true, 0, 100,
                            true, false, true);
            assertTrue(reservation.isPresent());
            assertTrue(
                    service.persistPoint2(reservation.get(), java.util.List.of(), "creeper:op-reg-ok", "world", 0,
                                    ok.tracker().sessionSeq(ok.world(), 0, 0), 10_000, 1000)
                            .get(5, TimeUnit.SECONDS));
            assertTrue(
                    service.applySelfRemoval("op-reg-ok", java.util.List.of(candidate), c -> "minecraft:air", 2000)
                            .get(5, TimeUnit.SECONDS));
            assertFalse(registry.hasApplyStarted("op-reg-ok"), "durable SELF_REMOVED must clear the mark");
        } finally {
            ok.db().onDisable(false);
        }

        // Failure: remover never produces AIR -> batch fails; the mark must remain (no clear).
        var bad = openFixture("reg-bad.db", allowingPorts());
        try {
            var registry = new ApplyStartedRegistry();
            var service = registryService(bad, registry);
            var coord = cell(bad.world(), 0, 64, 0);
            Map<ChunkSealTracker.CellKey, String> sealed = new HashMap<>(Map.of(coord, "minecraft:stone"));
            sealChunk(bad, 0, 0, sealed);
            var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
            var reservation =
                    service.reservePoint1(
                            "op-reg-bad", bad.world(), "world", java.util.List.of(candidate),
                            sealed, sealed, 0, 1, bad.tracker().sessionSeq(bad.world(), 0, 0), true, 0, 100,
                            true, false, true);
            assertTrue(reservation.isPresent());
            assertTrue(
                    service.persistPoint2(reservation.get(), java.util.List.of(), "creeper:op-reg-bad", "world", 0,
                                    bad.tracker().sessionSeq(bad.world(), 0, 0), 10_000, 1000)
                            .get(5, TimeUnit.SECONDS));
            assertFalse(
                    service.applySelfRemoval("op-reg-bad", java.util.List.of(candidate), c -> "minecraft:stone", 2000)
                            .get(5, TimeUnit.SECONDS));
            assertTrue(registry.hasApplyStarted("op-reg-bad"), "failed apply must keep its mark");
        } finally {
            bad.db().onDisable(false);
        }
    }

    @Test
    void restoreClearsMarkOnSuccessAndNullSealIsolatesWithoutReinit() throws Exception {
        // Success path: RESTORED durable -> mark cleared, memory reinitialized to cell_gen=0.
        var ok = openFixture("restore-ok.db", allowingPorts());
        try {
            var registry = new ApplyStartedRegistry();
            var service = registryService(ok, registry);
            var restoreCell = driveToRestoring(ok, service, "op-restore-ok");
            var coord = cell(ok.world(), 0, 64, 0);
            assertTrue(
                    service.applyRestore(restoreCell, "op-restore-ok", c -> "minecraft:stone", "minecraft:stone", 4000)
                            .get(5, TimeUnit.SECONDS));
            assertFalse(registry.hasApplyStarted(restoreCell.cellOpId()), "durable RESTORED must clear the mark");
            assertEquals(0, ok.tracker().cellState(coord).cellGen());
            assertTrue(ok.tracker().isCleanForCapture(coord));
        } finally {
            ok.db().onDisable(false);
        }

        // Null seal: cell isolated to REVIEW_REQUIRED, memory NOT reinitialized, mark remains.
        var bad = openFixture("restore-null.db", allowingPorts());
        try {
            var registry = new ApplyStartedRegistry();
            var service = registryService(bad, registry);
            var restoreCell = driveToRestoring(bad, service, "op-restore-null");
            var coord = cell(bad.world(), 0, 64, 0);
            assertFalse(
                    service.applyRestore(restoreCell, "op-restore-null", c -> "minecraft:stone", null, 4000)
                            .get(5, TimeUnit.SECONDS));
            assertEquals(2, bad.tracker().cellState(coord).cellGen(),
                    "null seal must never reinitialize memory to cell_gen=0");
            assertTrue(registry.hasApplyStarted(restoreCell.cellOpId()), "failed restore keeps its mark");
            var cells = bad.store().loadCellsOfOp("op-restore-null").get(5, TimeUnit.SECONDS);
            assertEquals("REVIEW_REQUIRED", cells.get(0).status());
        } finally {
            bad.db().onDisable(false);
        }
    }

    @Test
    void orphanReservationExpiresAt100Ticks() throws Exception {
        var f = openFixture("orphan.db", allowingPorts());
        try {
            var coord = cell(f.world(), 0, 64, 0);
            sealChunk(f, 0, 0, Map.of(coord, "minecraft:stone"));
            var candidate = new CreeperRestorePlanner.Candidate(coord, "minecraft:stone", true, true);
            var reservation =
                    f.service()
                            .reservePoint1(
                                    "op-orphan", f.world(), "world", java.util.List.of(candidate),
                                    Map.of(coord, "minecraft:stone"), f.tracker().sealedMap(f.world(), 0, 0),
                                    0, 1, f.tracker().sessionSeq(f.world(), 0, 0), true, 0, 100,
                                    true, false, true);
            assertTrue(reservation.isPresent());
            assertTrue(f.service().pruneExpiredReservations(200).isEmpty());
            assertEquals(1, f.service().pruneExpiredReservations(201).size());
        } finally {
            f.db().onDisable(false);
        }
    }
}
