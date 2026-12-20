package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaLoungeSeeder.TableKind;
import dev.fugu.api.plaza.PlazaLoungeSeeder.TableSpec;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-304 PlazaLoungeSeederImpl 安全契約テスト（MockBukkit無し）。
 * シーダ分岐は内部ポートのフェイクで検証し、実 LoungeInstallationManager の
 * ensurePublicInstallation は一時DBで直接検証する（createForTest経由）。
 */
class PlazaLoungeSeederImplTest {

    private static final String WORLD = "fugu_hub";
    private static final UUID PLAZA_OWNER = AdventurePlazaConstants.PLAZA_SYSTEM_OWNER;

    // ---- フェイク ----

    static final class FakeWorldHandle implements PlazaLoungeSeederImpl.WorldHandle {
        boolean allChunksLoaded = true;
        boolean spaceValid = true;
        List<BlockPos> lastCheckedFootprint = List.of();

        @Override
        public boolean areAllChunksLoaded(List<BlockPos> positions) {
            lastCheckedFootprint = positions;
            return allChunksLoaded;
        }

        @Override
        public boolean isSpaceValid(LoungeType type, BlockPos origin, Facing facing) {
            return spaceValid;
        }
    }

    static final class FakeWorldPort implements PlazaLoungeSeederImpl.WorldPort {
        UUID expectedUid;
        String expectedName = WORLD;
        final FakeWorldHandle handle = new FakeWorldHandle();

        @Override
        public Optional<PlazaLoungeSeederImpl.WorldHandle> resolve(UUID worldUid, String worldName) {
            if (worldUid == null || expectedUid == null || !worldUid.equals(expectedUid)) {
                return Optional.empty();
            }
            if (!worldName.equals(expectedName)) {
                return Optional.empty();
            }
            return Optional.of(handle);
        }
    }

    /** 実マネージャ ensure と同じ意味論（完全一致・部分重複・所有者照合）のフェイク。 */
    static final class FakeInstallations implements PlazaLoungeSeederImpl.InstallationPort {
        final Map<String, InstallationRecord> byExactKey = new HashMap<>();
        int insertCalls;
        int ensureCalls;
        int existingSyncCalls;

        static String key(LoungeType type, String world, BlockPos origin, Facing facing) {
            return type.name() + "|" + world + "|" + origin.x() + "," + origin.y() + "," + origin.z()
                    + "|" + facing.name();
        }

        InstallationRecord seedExisting(UUID owner, LoungeType type, BlockPos origin, Facing facing) {
            InstallationRecord rec = new InstallationRecord(
                    UUID.randomUUID().toString(), type, owner, WORLD,
                    origin.x(), origin.y(), origin.z(), facing, null, true, 1L, 1L);
            byExactKey.put(key(type, WORLD, origin, facing), rec);
            return rec;
        }

        @Override
        public Optional<InstallationRecord> findExact(
                LoungeType type, String world, BlockPos origin, Facing facing) {
            return Optional.ofNullable(byExactKey.get(key(type, world, origin, facing)));
        }

        @Override
        public boolean ensurePublicInstallation(
                LoungeType type, UUID owner, String world, BlockPos origin, Facing facing) {
            ensureCalls++;
            Optional<InstallationRecord> exact = findExact(type, world, origin, facing);
            if (exact.isPresent()) {
                if (!owner.equals(exact.get().owner())) {
                    return false;
                }
                existingSyncCalls++;
                return true;
            }
            Set<BlockPos> candidate = new HashSet<>(
                    LoungeInstallationManager.indexedBlockPositions(type, origin, facing));
            for (InstallationRecord rec : byExactKey.values()) {
                if (!rec.world().equals(world)) {
                    continue;
                }
                for (BlockPos bp : LoungeInstallationManager.indexedBlockPositions(
                        rec.type(), rec.origin(), rec.facing())) {
                    if (candidate.contains(bp)) {
                        return false;
                    }
                }
            }
            insertCalls++;
            InstallationRecord rec = new InstallationRecord(
                    UUID.randomUUID().toString(), type, owner, world,
                    origin.x(), origin.y(), origin.z(), facing, null, true,
                    System.currentTimeMillis(), System.currentTimeMillis());
            byExactKey.put(key(type, world, origin, facing), rec);
            return true;
        }
    }

    private static final class Harness {
        final FakeWorldPort worlds = new FakeWorldPort();
        final FakeInstallations installations = new FakeInstallations();
        final PlazaLoungeSeederImpl seeder;
        final UUID worldUid = UUID.randomUUID();

        Harness() {
            worlds.expectedUid = worldUid;
            seeder = new PlazaLoungeSeederImpl(worlds, installations, null);
        }

        TableSpec spec(TableKind kind, int x, int y, int z, String facing) {
            return new TableSpec(kind, WORLD, worldUid,
                    AdventurePlazaConstants.BLUEPRINT_GENERATION, x, y, z, facing);
        }
    }

    // ---- マッピング / facing ----

    @Test
    void mapsAllSevenTableKindsToInternalTypes() {
        assertEquals(7, TableKind.values().length);
        assertEquals(LoungeType.ROULETTE_TABLE, PlazaLoungeSeederImpl.mapKind(TableKind.ROULETTE_TABLE));
        assertEquals(LoungeType.BLACKJACK_TABLE, PlazaLoungeSeederImpl.mapKind(TableKind.BLACKJACK_TABLE));
        assertEquals(LoungeType.CARD_TABLE, PlazaLoungeSeederImpl.mapKind(TableKind.CARD_TABLE));
        assertEquals(LoungeType.POKER_TABLE, PlazaLoungeSeederImpl.mapKind(TableKind.POKER_TABLE));
        assertEquals(LoungeType.BILLIARDS, PlazaLoungeSeederImpl.mapKind(TableKind.BILLIARDS));
        assertEquals(LoungeType.DARTS, PlazaLoungeSeederImpl.mapKind(TableKind.DARTS));
        assertEquals(LoungeType.LIFE_GAME_TABLE, PlazaLoungeSeederImpl.mapKind(TableKind.LIFE_GAME_TABLE));
    }

    @Test
    void resolvesFacingCaseInsensitivelyAndRejectsUnknown() {
        assertEquals(Facing.NORTH, PlazaLoungeSeederImpl.resolveFacing("NORTH"));
        assertEquals(Facing.SOUTH, PlazaLoungeSeederImpl.resolveFacing("south"));
        assertEquals(Facing.EAST, PlazaLoungeSeederImpl.resolveFacing(" East "));
        assertEquals(Facing.WEST, PlazaLoungeSeederImpl.resolveFacing("WEST"));
        assertNull(PlazaLoungeSeederImpl.resolveFacing("UP"));
        assertNull(PlazaLoungeSeederImpl.resolveFacing(null));
        assertNull(PlazaLoungeSeederImpl.resolveFacing(""));
    }

    @Test
    void unknownFacingSkipsWithoutInsert() {
        Harness h = new Harness();
        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.BILLIARDS, 0, 64, 0, "DIAGONAL")));
        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
        assertEquals(0, h.installations.ensureCalls);
    }

    @Test
    void footprintPositionsFollowPlaceConvention() {
        BlockPos origin = new BlockPos(10, 64, 20);
        assertEquals(18, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.BILLIARDS, origin, Facing.NORTH).size());
        assertEquals(18, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.POKER_TABLE, origin, Facing.SOUTH).size());
        assertEquals(18, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.ROULETTE_TABLE, origin, Facing.EAST).size());
        assertEquals(18, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.BLACKJACK_TABLE, origin, Facing.WEST).size());
        assertEquals(18, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.LIFE_GAME_TABLE, origin, Facing.NORTH).size());
        assertEquals(12, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.CARD_TABLE, origin, Facing.NORTH).size());
        assertEquals(5, PlazaLoungeSeederImpl.footprintPositions(
                LoungeType.DARTS, origin, Facing.NORTH).size());
    }

    // ---- シーダ分岐 ----

    @Test
    void insertsNewPlazaOwnedTableForAllSevenKinds() {
        Harness h = new Harness();
        List<TableSpec> specs = new ArrayList<>();
        int i = 0;
        for (TableKind kind : TableKind.values()) {
            specs.add(h.spec(kind, i * 100, 64, 0, "NORTH"));
            i++;
        }

        int ensured = h.seeder.ensurePublicTables(specs);

        assertEquals(7, ensured);
        assertEquals(7, h.installations.insertCalls);
        assertEquals(7, h.installations.byExactKey.size());
        for (InstallationRecord rec : h.installations.byExactKey.values()) {
            assertEquals(PLAZA_OWNER, rec.owner());
            assertEquals(WORLD, rec.world());
        }
        // 全7種が内部型として登録され、フットプリント照合に使われたこと。
        for (TableKind kind : TableKind.values()) {
            LoungeType type = PlazaLoungeSeederImpl.mapKind(kind);
            assertTrue(h.installations.byExactKey.values().stream().anyMatch(r -> r.type() == type),
                    "missing type " + type);
        }
    }

    @Test
    void existingPlazaTableReseedIsIdempotent() {
        Harness h = new Harness();
        BlockPos origin = new BlockPos(10, 64, 20);
        h.installations.seedExisting(PLAZA_OWNER, LoungeType.BILLIARDS, origin, Facing.NORTH);

        int first = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.BILLIARDS, 10, 64, 20, "NORTH")));
        int second = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.BILLIARDS, 10, 64, 20, "NORTH")));

        assertEquals(1, first);
        assertEquals(1, second);
        assertEquals(0, h.installations.insertCalls, "重複DB行を作らない");
        assertEquals(2, h.installations.existingSyncCalls, "blockIndex/ビジュアル再同期が2回");
        assertEquals(1, h.installations.byExactKey.size());
    }

    @Test
    void otherOwnerExactConflictIsNotOverwritten() {
        Harness h = new Harness();
        UUID other = UUID.randomUUID();
        BlockPos origin = new BlockPos(10, 64, 20);
        InstallationRecord existing =
                h.installations.seedExisting(other, LoungeType.CARD_TABLE, origin, Facing.SOUTH);

        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.CARD_TABLE, 10, 64, 20, "SOUTH")));

        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
        assertEquals(0, h.installations.ensureCalls);
        assertEquals(1, h.installations.byExactKey.size());
        assertEquals(other, existing.owner(), "既存卓は不変");
        assertEquals(other, h.installations.byExactKey.values().iterator().next().owner());
    }

    @Test
    void partialOverlapWithOtherOwnerIsNotOverwritten() {
        Harness h = new Harness();
        UUID other = UUID.randomUUID();
        // 隣接原点でフットプリントが部分重複する他オーナー卓。
        h.installations.seedExisting(other, LoungeType.BILLIARDS, new BlockPos(11, 64, 20), Facing.NORTH);

        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.BILLIARDS, 10, 64, 20, "NORTH")));

        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
        assertEquals(1, h.installations.byExactKey.size());
    }

    @Test
    void worldUidMismatchIsRejected() {
        Harness h = new Harness();
        h.worlds.expectedUid = UUID.randomUUID(); // ワールド側UIDが仕様と不一致

        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.DARTS, 0, 64, 0, "EAST")));

        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
        assertEquals(0, h.installations.ensureCalls);
    }

    @Test
    void worldNameMismatchIsRejected() {
        Harness h = new Harness();
        h.worlds.expectedName = "world";
        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.DARTS, 0, 64, 0, "EAST")));
        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
    }

    @Test
    void footprintChunkNotLoadedSkips() {
        Harness h = new Harness();
        h.worlds.handle.allChunksLoaded = false;

        int ensured = h.seeder.ensurePublicTables(List.of(h.spec(TableKind.ROULETTE_TABLE, 0, 64, 0, "WEST")));

        assertEquals(0, ensured);
        assertEquals(0, h.installations.insertCalls);
        assertEquals(18, h.worlds.handle.lastCheckedFootprint.size(),
                "専有フットプリント全体でチャンク確認する");
    }

    @Test
    void invalidSpaceSkipsNewInstallButExistingPlazaStillSyncs() {
        Harness h = new Harness();
        h.worlds.handle.spaceValid = false;
        assertEquals(0, h.seeder.ensurePublicTables(List.of(h.spec(TableKind.POKER_TABLE, 0, 64, 0, "NORTH"))));
        assertEquals(0, h.installations.insertCalls);

        // 既存公共卓は空間検証に依存せず冪等同期される。
        h.installations.seedExisting(PLAZA_OWNER, LoungeType.POKER_TABLE, new BlockPos(0, 64, 0), Facing.NORTH);
        assertEquals(1, h.seeder.ensurePublicTables(List.of(h.spec(TableKind.POKER_TABLE, 0, 64, 0, "NORTH"))));
        assertEquals(0, h.installations.insertCalls);
    }

    @Test
    void nullListAndNullElementFailImmediately() {
        Harness h = new Harness();
        assertThrows(NullPointerException.class, () -> h.seeder.ensurePublicTables(null));
        List<TableSpec> withNull = new ArrayList<>();
        withNull.add(null);
        assertThrows(NullPointerException.class, () -> h.seeder.ensurePublicTables(withNull));
        assertEquals(0, h.installations.insertCalls);
    }

    // ---- 実マネージャ ensurePublicInstallation（一時DB） ----

    private static final class StubLedger implements Ledger {
        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(0L);
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }
    }

    @Test
    void realManagerEnsurePersistsPlazaTableIdempotently(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("plaza-lounge.db"), 0)) {
            db.completeStartupRecovery();
            LoungeInstallationManager mgr =
                    LoungeInstallationManager.createForTest(LoungeConfig.defaults(), db, new StubLedger());
            BlockPos origin = new BlockPos(10, 64, 20);

            assertTrue(mgr.ensurePublicInstallation(LoungeType.BILLIARDS, PLAZA_OWNER, WORLD, origin, Facing.NORTH));
            assertTrue(mgr.ensurePublicInstallation(LoungeType.BILLIARDS, PLAZA_OWNER, WORLD, origin, Facing.NORTH),
                    "再シードは冪等");

            assertEquals(1, db.listInstallations().size());
            assertEquals(1, mgr.countByOwnerAndType(PLAZA_OWNER, LoungeType.BILLIARDS));
            InstallationRecord stored = db.listInstallations().get(0);
            assertEquals(PLAZA_OWNER, stored.owner());
            assertEquals(WORLD, stored.world());
            assertTrue(mgr.findExactInstallation(LoungeType.BILLIARDS, WORLD, origin, Facing.NORTH).isPresent());
            assertEquals(1, mgr.listAll().size());
        }
    }

    @Test
    void realManagerEnsureRejectsForeignOwnerAndOverlap(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("plaza-lounge-conflict.db"), 0)) {
            db.completeStartupRecovery();
            LoungeInstallationManager mgr =
                    LoungeInstallationManager.createForTest(LoungeConfig.defaults(), db, new StubLedger());
            UUID other = UUID.randomUUID();
            BlockPos origin = new BlockPos(10, 64, 20);
            assertTrue(mgr.ensurePublicInstallation(LoungeType.DARTS, other, WORLD, origin, Facing.EAST));

            // 同一footprintへの公共上書きは拒否され、既存行は不変。
            assertFalse(mgr.ensurePublicInstallation(LoungeType.DARTS, PLAZA_OWNER, WORLD, origin, Facing.EAST));
            assertEquals(1, db.listInstallations().size());
            assertEquals(other, db.listInstallations().get(0).owner());

            // 部分重複する別種の公共卓も拒否される。
            assertFalse(mgr.ensurePublicInstallation(
                    LoungeType.BILLIARDS, PLAZA_OWNER, WORLD, new BlockPos(9, 64, 20), Facing.EAST));
            assertEquals(1, db.listInstallations().size());
        }
    }
}
