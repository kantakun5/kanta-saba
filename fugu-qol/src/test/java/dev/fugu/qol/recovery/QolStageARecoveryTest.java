package dev.fugu.qol.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.dragon.CoreSqliteVerifier;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.dragon.DragonPayoutPlanner;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Stage A recovery against a real {@link QolDatabase}: strict-AND loader unlock, CORRUPT /
 * NOT_GENERATED quarantine, half-remnant PDC quarantine, superseded chain head-first
 * terminalisation, CLAIMING isolation (§4.1: .dat evidence is note-only, always quarantined),
 * DRAGON_PAYOUT DISPATCHING isolation (§4.1: Core proof is note-only, always
 * UNKNOWN_NEEDS_REVIEW), worlds-loaded quarantine (incl. CLAIMING returns), and the
 * Step 2c shutdown convergence TX.
 */
class QolStageARecoveryTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final long NOW = 200_000L;

    @TempDir Path tempDir;

    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    private final class Fixture implements AutoCloseable {
        final QolDatabase db;
        final Path worldContainer;
        final Path worldFolder;
        final PlayerDatVerifier datVerifier = new PlayerDatVerifier();
        QolStageARecovery recovery;

        Fixture() throws Exception {
            db = new QolDatabase(tempDir.resolve("qol.db"));
            db.open();
            worldContainer = tempDir.resolve("worlds");
            worldFolder = worldContainer.resolve("world");
            Files.createDirectories(worldFolder);
            recovery = new QolStageARecovery(
                    db, worldContainer, datVerifier, null, () -> true,
                    () -> new DragonCorePort.JvmIdentity(999L, 333L), null);
        }

        @Override
        public void close() {
            db.onDisable(false);
        }

        void insertOp(
                String opId, String opType, String actor, String owner, String targetKey,
                String datState, String worldState, String status, String supersededBy,
                String liveAfter, long opGen, long createdMs) throws Exception {
            await(db.submit(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO qol_ops(op_id, op_type, actor_uuid, owner_uuid, session_id, target_key,"
                                + " world_folder_relpath, world_min_y, world_max_y, coord_op_gen, superseded_by_op_id,"
                                + " op_gen, boot_gen, before_snapshot, expected_after_snapshot, live_after_snapshot,"
                                + " observed_external_after_snapshot, player_dat_state, world_entity_state, status, note,"
                                + " created_ms, updated_ms)"
                                + " VALUES (?, ?, ?, ?, NULL, ?, 'world', -64, 320, 1, ?, ?, ?, NULL, NULL, ?, NULL, ?, ?, ?, NULL, ?, ?)")) {
                    ps.setString(1, opId);
                    ps.setString(2, opType);
                    ps.setString(3, actor);
                    ps.setString(4, owner);
                    ps.setString(5, targetKey);
                    ps.setString(6, supersededBy);
                    ps.setLong(7, opGen);
                    ps.setLong(8, 1L);
                    ps.setString(9, liveAfter);
                    ps.setString(10, datState);
                    ps.setString(11, worldState);
                    ps.setString(12, status);
                    ps.setLong(13, createdMs);
                    ps.setLong(14, createdMs);
                    ps.executeUpdate();
                }
            }));
        }

        void insertLoader(
                String loaderId, UUID owner, int x, int y, int z, String status,
                long remainingMs, long runtimeGen, long checkpointSeq, String lastOpId, long createdMs) throws Exception {
            await(db.submit(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO chunk_loaders(loader_id, owner_uuid, world_uuid, world_folder_relpath, chunk_x,"
                                + " chunk_z, block_x, block_y, block_z, status, remaining_ms, runtime_gen, checkpoint_seq,"
                                + " break_game_time, last_op_id, created_ms, updated_ms)"
                                + " VALUES (?, ?, ?, 'world', ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?)")) {
                    ps.setString(1, loaderId);
                    ps.setString(2, owner.toString());
                    ps.setString(3, WORLD.toString());
                    ps.setInt(4, FuelChunkLoaderService.chunkCoord(x));
                    ps.setInt(5, FuelChunkLoaderService.chunkCoord(z));
                    ps.setInt(6, x);
                    ps.setInt(7, y);
                    ps.setInt(8, z);
                    ps.setString(9, status);
                    ps.setLong(10, remainingMs);
                    ps.setLong(11, runtimeGen);
                    ps.setLong(12, checkpointSeq);
                    ps.setString(13, lastOpId);
                    ps.setLong(14, createdMs);
                    ps.setLong(15, createdMs);
                    ps.executeUpdate();
                }
            }));
        }

        void insertReturn(String claimId, String loaderId, UUID owner, String status, long claimGen, String claimOpId) throws Exception {
            await(db.submit(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO pending_loader_returns(claim_id, loader_id, owner_uuid, status, claim_gen, claim_op_id, created_ms, updated_ms)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, claimId);
                    ps.setString(2, loaderId);
                    ps.setString(3, owner.toString());
                    ps.setString(4, status);
                    ps.setLong(5, claimGen);
                    ps.setString(6, claimOpId);
                    ps.setLong(7, NOW);
                    ps.setLong(8, NOW);
                    ps.executeUpdate();
                }
            }));
        }

        String[] opRow(String opId) throws Exception {
            return await(db.call(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status, player_dat_state, world_entity_state FROM qol_ops WHERE op_id=?")) {
                    ps.setString(1, opId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? new String[] {rs.getString(1), rs.getString(2), rs.getString(3)} : null;
                    }
                }
            }));
        }

        String[] loaderRow(String loaderId) throws Exception {
            return await(db.call(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status, remaining_ms, runtime_gen, checkpoint_seq FROM chunk_loaders WHERE loader_id=?")) {
                    ps.setString(1, loaderId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next()
                                ? new String[] {rs.getString(1), String.valueOf(rs.getLong(2)), String.valueOf(rs.getLong(3)), String.valueOf(rs.getLong(4))}
                                : null;
                    }
                }
            }));
        }

        String[] returnRow(String claimId) throws Exception {
            return await(db.call(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT status, claim_gen, claim_op_id FROM pending_loader_returns WHERE claim_id=?")) {
                    ps.setString(1, claimId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? new String[] {rs.getString(1), String.valueOf(rs.getLong(2)), rs.getString(3)} : null;
                    }
                }
            }));
        }

        String opNote(String opId) throws Exception {
            return await(db.call(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT note FROM qol_ops WHERE op_id=?")) {
                    ps.setString(1, opId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            }));
        }

        String payoutStatus(String payoutId) throws Exception {
            return await(db.call(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT status FROM dragon_payouts WHERE payout_id=?")) {
                    ps.setString(1, payoutId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            }));
        }

        void writeAllAirRegion(int cx, int cz, Map<String, Object> chunkPdcOrNull) throws Exception {
            byte[] nbt = StageATestFixtures.regionChunkNbt(
                    cx, cz, "minecraft:full", 4,
                    List.of(new StageATestFixtures.Palette("minecraft:air")), -1, 0, chunkPdcOrNull);
            StageATestFixtures.writeRegionFile(worldFolder.resolve("region"), cx, cz, nbt);
        }

        void writePlayerDat(UUID player, List<StageATestFixtures.ItemSpec> items, String stampOpId, Long stampGen) throws Exception {
            StageATestFixtures.writePlayerDat(worldFolder, player, StageATestFixtures.playerDatBytes(items, stampOpId, stampGen));
        }
    }

    private static <T> T await(java.util.concurrent.CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private void seedRemovingLoader(Fixture fixture, String loaderId, UUID owner, int x, int y, int z, String claimId, String opId) throws Exception {
        fixture.insertLoader(loaderId, owner, x, y, z, "REMOVING_PENDING_WORLD", 0L, 3L, 7L, opId, NOW - 1_000L);
        fixture.insertReturn(claimId, loaderId, owner, "LOCKED_PENDING_WORLD_SAVE", 1L, opId);
        fixture.insertOp(opId, "LOADER_BREAK", owner.toString(), owner.toString(), "chunk_loader:" + loaderId,
                "NOT_APPLICABLE", "PENDING", "LIVE_APPLIED", null, null, 1L, NOW - 900L);
    }

    @Test
    void loaderBreakStrictAndUnlocksAtStageA() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner = uuid(1);
            String claimId = UUID.randomUUID().toString();
            seedRemovingLoader(fixture, "loader-ok", owner, 1, 64, 2, claimId, "op-break-ok");
            fixture.writeAllAirRegion(0, 0, null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("REMOVED", fixture.loaderRow("loader-ok")[0]);
            assertEquals("0", fixture.loaderRow("loader-ok")[1]);
            assertEquals("PENDING_CLAIM", fixture.returnRow(claimId)[0]);
            String[] op = fixture.opRow("op-break-ok");
            assertEquals("COMMITTED", op[0]);
            assertEquals("VERIFIED", op[2]);
            assertEquals(1, report.loadersRemoved());
            assertEquals(1, report.committed());
            assertFalse(report.staticVerificationSkipped());
        }
    }

    @Test
    void loaderBreakCorruptAndNotGeneratedQuarantine() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner = uuid(1);
            String corruptClaim = UUID.randomUUID().toString();
            String missingClaim = UUID.randomUUID().toString();
            seedRemovingLoader(fixture, "loader-corrupt", owner, 17, 64, 2, corruptClaim, "op-break-corrupt");
            seedRemovingLoader(fixture, "loader-missing", owner, 33, 64, 2, missingClaim, "op-break-missing");
            // Chunk (1,0): Status != full -> CORRUPT. Chunk (2,0): no sector written -> NOT_GENERATED.
            byte[] corruptNbt = StageATestFixtures.regionChunkNbt(
                    1, 0, "minecraft:incremental", 4,
                    List.of(new StageATestFixtures.Palette("minecraft:air")), -1, 0, null);
            StageATestFixtures.writeRegionFile(worldFolderRegion(fixture), 1, 0, corruptNbt);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("REVIEW_REQUIRED", fixture.loaderRow("loader-corrupt")[0]);
            assertEquals("REVIEW_REQUIRED", fixture.returnRow(corruptClaim)[0], "claim slot stays occupied (no duplicate claim)");
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-break-corrupt")[0]);
            assertEquals("REVIEW_REQUIRED", fixture.loaderRow("loader-missing")[0]);
            assertEquals("REVIEW_REQUIRED", fixture.returnRow(missingClaim)[0]);
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-break-missing")[0]);
            assertEquals(2, report.reviewRequired());
            assertEquals(2, report.loadersReviewRequired());
        }
    }

    private Path worldFolderRegion(Fixture fixture) {
        return fixture.worldFolder.resolve("region");
    }

    @Test
    void loaderBreakHalfRemnantPdcQuarantines() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner = uuid(1);
            String claimId = UUID.randomUUID().toString();
            seedRemovingLoader(fixture, "loader-half", owner, 1, 64, 2, claimId, "op-break-half");
            // Air block but loader_id trace remains (loader_pos gone): strict AND must fail.
            fixture.writeAllAirRegion(0, 0, Map.of("fuguqol:loader_id", "loader-half"));

            fixture.recovery.runStageA(NOW);

            assertEquals("REVIEW_REQUIRED", fixture.loaderRow("loader-half")[0]);
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-break-half")[0]);
        }
    }

    @Test
    void supersededChainResolvesHeadFirstAndOrphanQuarantines() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID actor = uuid(7);
            // Newer anvil op (head): LIVE_APPLIED + dat VERIFIED, static snapshot matches.
            fixture.insertOp("op-anvil-new", "ANVIL_REPAIR", actor.toString(), actor.toString(),
                    "anvil:" + WORLD + ":3,64,3", "VERIFIED", "PENDING", "LIVE_APPLIED", null,
                    "minecraft:chipped_anvil[facing=north]", 7L, NOW - 500L);
            // Older op superseded by the head.
            fixture.insertOp("op-anvil-old", "ANVIL_REPAIR", actor.toString(), actor.toString(),
                    "anvil:" + WORLD + ":3,64,3", "VERIFIED", "VERIFIED", "SUPERSEDED_BY_NEWER_OP", "op-anvil-new",
                    "minecraft:chipped_anvil[facing=north]", 6L, NOW - 900L);
            // Orphan chain: superseded_by points at a missing head.
            fixture.insertOp("op-orphan", "ANVIL_REPAIR", actor.toString(), actor.toString(),
                    "anvil:" + WORLD + ":20,64,3", "VERIFIED", "VERIFIED", "SUPERSEDED_BY_NEWER_OP", "op-missing-head",
                    "minecraft:anvil", 5L, NOW - 950L);
            fixture.writePlayerDat(actor, List.of(new StageATestFixtures.ItemSpec(0, "minecraft:iron_ingot", 4)), "op-anvil-new", 7L);
            // Static chunk (0,0): palette air + chipped_anvil[facing=north] at local (3,0,3) of section Y=4.
            byte[] nbt = StageATestFixtures.regionChunkNbt(
                    0, 0, "minecraft:full", 4,
                    List.of(new StageATestFixtures.Palette("minecraft:air"),
                            new StageATestFixtures.Palette("minecraft:chipped_anvil", Map.of("facing", "north"))),
                    StageATestFixtures.blockIndex(3, 0, 3), 1, null);
            StageATestFixtures.writeRegionFile(worldFolderRegion(fixture), 0, 0, nbt);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("COMMITTED", fixture.opRow("op-anvil-new")[0], "head evaluated first and committed from static facts");
            String[] old = fixture.opRow("op-anvil-old");
            assertEquals("COMMITTED", old[0], "predecessor terminalises from the committed head");
            assertEquals("VERIFIED", old[2]);
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-orphan")[0], "orphan chain head missing -> quarantine");
            assertEquals(2, report.supersededTerminalized());
        }
    }

    @Test
    void claimingDatRecoveryAlwaysIsolatesAuxEvidenceOnly() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID ownerA = uuid(11);
            UUID ownerB = uuid(12);
            UUID ownerC = uuid(13);
            String claimA = UUID.randomUUID().toString();
            String claimB = UUID.randomUUID().toString();
            String claimC = UUID.randomUUID().toString();
            // A: LIVE_APPLIED claim, dat has stamp + lodestone -> CLAIMED.
            fixture.insertLoader("loader-claim-a", ownerA, 48, 64, 0, "REMOVED", 0L, 2L, 4L, null, NOW - 2_000L);
            fixture.insertReturn(claimA, "loader-claim-a", ownerA, "CLAIMING", 2L, "op-claim-a");
            fixture.insertOp("op-claim-a", "LOADER_CLAIM", ownerA.toString(), ownerA.toString(), "loader_return:" + claimA,
                    "PENDING", "NOT_APPLICABLE", "LIVE_APPLIED", null, null, 3L, NOW - 1_900L);
            fixture.writePlayerDat(ownerA, List.of(new StageATestFixtures.ItemSpec(5, "minecraft:lodestone", 1)), "op-claim-a", 3L);
            // B: APPLYING claim (grant never started), dat readable without stamp/lodestone -> PENDING_CLAIM.
            fixture.insertLoader("loader-claim-b", ownerB, 64, 64, 0, "REMOVED", 0L, 2L, 4L, null, NOW - 2_100L);
            fixture.insertReturn(claimB, "loader-claim-b", ownerB, "CLAIMING", 2L, "op-claim-b");
            fixture.insertOp("op-claim-b", "LOADER_CLAIM", ownerB.toString(), ownerB.toString(), "loader_return:" + claimB,
                    "PENDING", "NOT_APPLICABLE", "APPLYING", null, null, 4L, NOW - 1_950L);
            fixture.writePlayerDat(ownerB, List.of(new StageATestFixtures.ItemSpec(0, "minecraft:dirt", 3)), null, null);
            // C: LIVE_APPLIED claim but dat is corrupt -> REVIEW_REQUIRED.
            fixture.insertLoader("loader-claim-c", ownerC, 80, 64, 0, "REMOVED", 0L, 2L, 4L, null, NOW - 2_200L);
            fixture.insertReturn(claimC, "loader-claim-c", ownerC, "CLAIMING", 2L, "op-claim-c");
            fixture.insertOp("op-claim-c", "LOADER_CLAIM", ownerC.toString(), ownerC.toString(), "loader_return:" + claimC,
                    "PENDING", "NOT_APPLICABLE", "LIVE_APPLIED", null, null, 5L, NOW - 1_980L);
            Path datC = fixture.worldFolder.resolve("players").resolve("data").resolve(ownerC + ".dat");
            Files.createDirectories(datC.getParent());
            Files.writeString(datC, "not-a-gzip-nbt");

            var report = fixture.recovery.runStageA(NOW);

            // §4.1 isolation: even perfect .dat evidence never auto-promotes CLAIMING.
            assertEquals("REVIEW_REQUIRED", fixture.returnRow(claimA)[0]);
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-claim-a")[0]);
            assertTrue(fixture.opNote("op-claim-a").contains("wouldBeClaimed=true"),
                    fixture.opNote("op-claim-a"));
            String[] isolatedB = fixture.returnRow(claimB);
            assertEquals("REVIEW_REQUIRED", isolatedB[0]);
            assertEquals("2", isolatedB[1], "claim_gen unchanged under isolation (no restore)");
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-claim-b")[0]);
            assertTrue(fixture.opNote("op-claim-b").contains("wouldBeRestoredPendingClaim=true"),
                    fixture.opNote("op-claim-b"));
            assertEquals("REVIEW_REQUIRED", fixture.returnRow(claimC)[0]);
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-claim-c")[0]);
            assertEquals(0, report.claimsClaimed());
            assertEquals(0, report.claimsRestoredPendingClaim());
            assertEquals(3, report.claimsReviewRequired());
        }
    }

    @Test
    void dragonPayoutDispatchingAlwaysIsolatesWithAuxCoreEvidence() throws Exception {
        // --- UNKNOWN: no Core rows at all -> quarantine, never re-send ---
        try (Fixture fixture = new Fixture()) {
            seedDispatchingPayout(fixture, "payout-unknown", "op-payout-unknown", uuid(21), 300_000L, 1, "enc-unknown");
            fixture.recovery = new QolStageARecovery(
                    fixture.db, fixture.worldContainer, fixture.datVerifier,
                    new CoreSqliteVerifier(tempDir.resolve("missing-core.db")), () -> true,
                    () -> new DragonCorePort.JvmIdentity(999L, 333L), null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("UNKNOWN_NEEDS_REVIEW", fixture.payoutStatus("payout-unknown"));
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-payout-unknown")[0]);
            assertEquals(1, report.payoutsUnknown());
        }
        // --- Core rows prove payment, but §4.1 still isolates (aux note evidence only) ---
        try (Fixture fixture = new Fixture()) {
            UUID player = uuid(22);
            String idempotency = DragonPayoutPlanner.idempotencyKey("enc-paid", 1, player);
            String reason = DragonPayoutPlanner.reasonForRank(1);
            String payloadHash = DragonPayoutPlanner.payloadHash(idempotency, player, 300_000L, reason);
            seedDispatchingPayout(fixture, "payout-paid", "op-payout-paid", player, 300_000L, 1, "enc-paid", payloadHash, idempotency);
            Path coreDb = tempDir.resolve("core-paid.db");
            createCoreDb(coreDb, "dep-1", 5L, "core-op-1", payloadHash, player, 300_000L);
            fixture.recovery = new QolStageARecovery(
                    fixture.db, fixture.worldContainer, fixture.datVerifier,
                    new CoreSqliteVerifier(coreDb), () -> true,
                    () -> new DragonCorePort.JvmIdentity(999L, 333L), null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("UNKNOWN_NEEDS_REVIEW", fixture.payoutStatus("payout-paid"),
                    "Stage A never auto-promotes DISPATCHING to PAID");
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-payout-paid")[0]);
            assertTrue(fixture.opNote("op-payout-paid").contains("corePaidConfirmed=true"),
                    fixture.opNote("op-payout-paid"));
            assertEquals(0, report.payoutsPaid());
            assertEquals(1, report.payoutsUnknown());
        }
    }

    private void seedDispatchingPayout(
            Fixture fixture, String payoutId, String opId, UUID player, long amountMinor, int rank, String encounterId) throws Exception {
        String idempotency = DragonPayoutPlanner.idempotencyKey(encounterId, rank, player);
        String payloadHash = DragonPayoutPlanner.payloadHash(idempotency, player, amountMinor, DragonPayoutPlanner.reasonForRank(rank));
        seedDispatchingPayout(fixture, payoutId, opId, player, amountMinor, rank, encounterId, payloadHash, idempotency);
    }

    private void seedDispatchingPayout(
            Fixture fixture, String payoutId, String opId, UUID player, long amountMinor, int rank, String encounterId,
            String payloadHash, String idempotency) throws Exception {
        await(fixture.db.submit(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO dragon_encounters(encounter_id, dragon_uuid, world_uuid, boot_gen, origin_verified, initial_hp,"
                            + " final_hp, status, started_ms, updated_ms) VALUES (?, ?, ?, 1, 1, 200.0, 0.0, 'FROZEN', ?, ?)")) {
                ps.setString(1, encounterId);
                ps.setString(2, UUID.nameUUIDFromBytes(encounterId.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
                ps.setString(3, WORLD.toString());
                ps.setLong(4, NOW - 5_000L);
                ps.setLong(5, NOW - 5_000L);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO qol_ops(op_id, op_type, actor_uuid, owner_uuid, target_key, coord_op_gen, op_gen, boot_gen,"
                            + " player_dat_state, world_entity_state, status, created_ms, updated_ms)"
                            + " VALUES (?, 'DRAGON_PAYOUT', 'SYSTEM', ?, ?, 1, 1, 1, 'NOT_APPLICABLE', 'NOT_APPLICABLE', 'APPLYING', ?, ?)")) {
                ps.setString(1, opId);
                ps.setString(2, player.toString());
                ps.setString(3, "dragon_payout:" + payoutId);
                ps.setLong(4, NOW - 4_000L);
                ps.setLong(5, NOW - 4_000L);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO dragon_payouts(payout_id, qol_op_id, encounter_id, rank, player_uuid, currency_id, sink_account_id,"
                            + " amount_minor, idempotency_key, reason, payload_hash, dispatch_attempt_id, dispatch_jvm_pid,"
                            + " dispatch_jvm_start_ms, dispatch_invoked_ms, core_deployment_id, core_control_epoch,"
                            + " core_operation_id, status, created_ms, updated_ms)"
                            + " VALUES (?, ?, ?, ?, ?, 'fugu_coin', ?, ?, ?, ?, ?, ?, 111, 222, NULL, 'dep-1', 5, NULL, 'DISPATCHING', ?, ?)")) {
                ps.setString(1, payoutId);
                ps.setString(2, opId);
                ps.setString(3, encounterId);
                ps.setInt(4, rank);
                ps.setString(5, player.toString());
                ps.setString(6, "player:" + player + ":fugu_coin");
                ps.setLong(7, amountMinor);
                ps.setString(8, idempotency);
                ps.setString(9, DragonPayoutPlanner.reasonForRank(rank));
                ps.setString(10, payloadHash);
                ps.setString(11, UUID.randomUUID().toString());
                ps.setLong(12, NOW - 4_000L);
                ps.setLong(13, NOW - 4_000L);
                ps.executeUpdate();
            }
        }));
    }

    private static void createCoreDb(Path coreDb, String deployment, long epoch, String operationId, String payloadHash, UUID player, long amount) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + coreDb.toAbsolutePath())) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE control_contract(id INTEGER PRIMARY KEY, deployment_id TEXT, control_epoch INTEGER)");
                st.execute("CREATE TABLE operations(operation_id TEXT, status TEXT, payload_hash TEXT, deployment_id TEXT,"
                        + " control_epoch INTEGER, player_id TEXT, idempotency_key TEXT)");
                st.execute("CREATE TABLE postings(operation_id TEXT, account_id TEXT, currency_id TEXT, amount_minor INTEGER, leg_kind TEXT)");
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO control_contract VALUES (1, ?, ?)")) {
                ps.setString(1, deployment);
                ps.setLong(2, epoch);
                ps.executeUpdate();
            }
            String idempotency = DragonPayoutPlanner.idempotencyKey("enc-paid", 1, player);
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO operations VALUES (?, 'COMMITTED', ?, ?, ?, ?, ?)")) {
                ps.setString(1, operationId);
                ps.setString(2, payloadHash);
                ps.setString(3, deployment);
                ps.setLong(4, epoch);
                ps.setString(5, player.toString());
                ps.setString(6, idempotency);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO postings VALUES (?, ?, 'fugu_coin', ?, ?)")) {
                ps.setString(1, operationId);
                ps.setString(2, "system:source");
                ps.setLong(3, -amount);
                ps.setString(4, "SOURCE");
                ps.executeUpdate();
                ps.setString(1, operationId);
                ps.setString(2, "player:" + player + ":fugu_coin");
                ps.setLong(3, amount);
                ps.setString(4, "SINK");
                ps.executeUpdate();
            }
        }
    }

    @Test
    void worldsAlreadyLoadedQuarantinesWithoutStaticReads() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID actor = uuid(31);
            fixture.insertOp("op-live", "ANVIL_REPAIR", actor.toString(), actor.toString(),
                    "anvil:" + WORLD + ":3,64,3", "VERIFIED", "PENDING", "LIVE_APPLIED", null,
                    "minecraft:chipped_anvil[facing=north]", 1L, NOW - 100L);
            fixture.recovery = new QolStageARecovery(
                    fixture.db, fixture.worldContainer, fixture.datVerifier, null, () -> false, null, null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-live")[0]);
            assertTrue(report.staticVerificationSkipped());
            assertFalse(report.worldsEmpty());
        }
    }

    @Test
    void worldsAlreadyLoadedAlsoQuarantinesClaimingReturns() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner = uuid(32);
            String claimId = UUID.randomUUID().toString();
            fixture.insertLoader("loader-claim-live", owner, 48, 64, 0, "REMOVED", 0L, 2L, 4L, null, NOW - 2_000L);
            fixture.insertReturn(claimId, "loader-claim-live", owner, "CLAIMING", 2L, "op-claim-live");
            fixture.insertOp("op-claim-live", "LOADER_CLAIM", owner.toString(), owner.toString(),
                    "loader_return:" + claimId, "PENDING", "NOT_APPLICABLE", "LIVE_APPLIED", null, null, 3L, NOW - 1_900L);
            fixture.recovery = new QolStageARecovery(
                    fixture.db, fixture.worldContainer, fixture.datVerifier, null, () -> false, null, null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("REVIEW_REQUIRED", fixture.returnRow(claimId)[0],
                    "CLAIMING returns join the quarantine set even on the worlds-loaded bypass");
            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-claim-live")[0]);
            assertEquals(1, report.claimsReviewRequired());
            assertTrue(report.staticVerificationSkipped());
        }
    }

    @Test
    void worldsLoadedBypassIsolatesDispatchingPayoutChildWithParentHead() throws Exception {
        // Re-Patrol 4 P2-9: quarantining a DRAGON_PAYOUT head on the worlds-loaded bypass must
        // isolate the DISPATCHING child to UNKNOWN_NEEDS_REVIEW in the same TX, otherwise
        // /qol ops resolve can never resolve the pair and the clean barrier blocks forever.
        try (Fixture fixture = new Fixture()) {
            seedDispatchingPayout(fixture, "payout-bypass", "op-payout-bypass", uuid(33), 300_000L, 1, "enc-bypass");
            fixture.recovery = new QolStageARecovery(
                    fixture.db, fixture.worldContainer, fixture.datVerifier, null, () -> false, null, null);

            var report = fixture.recovery.runStageA(NOW);

            assertEquals("REVIEW_REQUIRED", fixture.opRow("op-payout-bypass")[0]);
            assertEquals("UNKNOWN_NEEDS_REVIEW", fixture.payoutStatus("payout-bypass"),
                    "child payout must be isolated together with its parent head");
            assertTrue(report.staticVerificationSkipped());
            assertFalse(report.worldsEmpty());
            assertEquals(1, report.payoutsUnknown());
        }
    }

    @Test
    void convergeOnShutdownPausesRunningAndRollsBackUnstartedOnly() throws Exception {
        try (Fixture fixture = new Fixture()) {
            UUID owner = uuid(41);
            fixture.insertLoader("loader-active", owner, 0, 64, 0, "ACTIVE", 60_000L, 5L, 9L, null, NOW - 1_000L);
            fixture.insertLoader("loader-activating", owner, 16, 64, 0, "ACTIVATING", 30_000L, 5L, 9L, null, NOW - 900L);
            fixture.insertLoader("loader-paused", owner, 32, 64, 0, "PAUSED_EMPTY", 10_000L, 5L, 9L, null, NOW - 800L);
            fixture.insertLoader("loader-empty", owner, 48, 64, 0, "OUT_OF_FUEL", 0L, 5L, 9L, null, NOW - 700L);
            fixture.insertLoader("loader-removing", owner, 64, 64, 0, "REMOVING_PENDING_WORLD", 0L, 5L, 9L, "op-started-break", NOW - 600L);
            fixture.insertLoader("loader-reserved", owner, 80, 64, 0, "RESERVED", 0L, 1L, 0L, "op-unstarted-place", NOW - 500L);
            fixture.insertReturn("claim-started", "loader-removing", owner, "LOCKED_PENDING_WORLD_SAVE", 1L, "op-started-break");
            // Unstarted APPLYING (rolls back) vs apply-started break + payout DISPATCHING (excluded).
            fixture.insertOp("op-unstarted-refuel", "LOADER_REFUEL", owner.toString(), owner.toString(), "chunk_loader:loader-active",
                    "PENDING", "NOT_APPLICABLE", "APPLYING", null, null, 1L, NOW - 400L);
            fixture.insertOp("op-unstarted-place", "LOADER_PLACE", owner.toString(), owner.toString(), "chunk_loader:loader-reserved",
                    "PENDING", "PENDING", "APPLYING", null, null, 1L, NOW - 300L);
            fixture.insertOp("op-started-break", "LOADER_BREAK", owner.toString(), owner.toString(), "chunk_loader:loader-removing",
                    "NOT_APPLICABLE", "PENDING", "APPLYING", null, null, 1L, NOW - 200L);
            fixture.insertOp("op-payout", "DRAGON_PAYOUT", "SYSTEM", owner.toString(), "dragon_payout:p1",
                    "NOT_APPLICABLE", "NOT_APPLICABLE", "APPLYING", null, null, 1L, NOW - 100L);

            var report = fixture.recovery
                    .convergeOnShutdown(NOW, Set.of("op-started-break"), Map.of("loader-active", 5_000L, "loader-activating", 0L))
                    .get(10, TimeUnit.SECONDS);

            String[] active = fixture.loaderRow("loader-active");
            assertEquals("PAUSED_SHUTDOWN", active[0]);
            assertEquals("5000", active[1]);
            assertEquals("6", active[2], "runtime_gen incremented");
            String[] activating = fixture.loaderRow("loader-activating");
            assertEquals("OUT_OF_FUEL", activating[0], "zero remaining after elapsed deduction");
            assertEquals("0", activating[1]);
            assertEquals("PAUSED_SHUTDOWN", fixture.loaderRow("loader-paused")[0]);
            assertEquals("10000", fixture.loaderRow("loader-paused")[1]);
            assertEquals("OUT_OF_FUEL", fixture.loaderRow("loader-empty")[0], "untouched");
            assertEquals("REMOVING_PENDING_WORLD", fixture.loaderRow("loader-removing")[0], "untouched");
            assertEquals("REMOVED", fixture.loaderRow("loader-reserved")[0], "unstarted RESERVED place rolls back to REMOVED");
            assertEquals("FAILED_ROLLED_BACK", fixture.opRow("op-unstarted-refuel")[0]);
            assertEquals("NOT_APPLICABLE", fixture.opRow("op-unstarted-refuel")[1]);
            assertEquals("NOT_APPLICABLE", fixture.opRow("op-unstarted-refuel")[2]);
            assertEquals("FAILED_ROLLED_BACK", fixture.opRow("op-unstarted-place")[0]);
            assertEquals("APPLYING", fixture.opRow("op-started-break")[0], "apply-started op excluded");
            assertEquals("LOCKED_PENDING_WORLD_SAVE", fixture.returnRow("claim-started")[0]);
            assertEquals("APPLYING", fixture.opRow("op-payout")[0], "DRAGON_PAYOUT DISPATCHING excluded");
            assertEquals(2, report.loadersPausedShutdown());
            assertEquals(1, report.loadersOutOfFuel());
            assertEquals(2, report.applyingRolledBack());
        }
    }
}
