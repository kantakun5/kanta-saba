package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.blocks.world.McaTestFixtures;
import dev.fugu.blocks.world.WorldCell;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link InitialEmptyEligibility} (B-233b plan 6.1): happy-path fresh-empty proof
 * over a real Core-shaped inspection copy, existing-history fallback
 * short-circuit, and one-problem-at-a-time failures for the manifest, gateway,
 * external-anchor, world {@code .mca}, player {@code .dat} and Core areas.
 * Eligibility never writes (the absent Blocks DB stays absent).
 */
class InitialEmptyEligibilityTest {

    @TempDir
    Path tempDir;

    private static final String SEALED = "sealed-" + "0123456789abcdef".repeat(2);
    private static final String PROFILE_ID = "cfg-1";
    private static final String RUN_ID = "run-1";
    private static final String DEPLOYMENT = "dep-test";
    private static final long EPOCH = 3L;
    private static final String PLAYER_UUID = "123e4567-e89b-42d3-a456-426614174000";

    private Path manifestPath;
    private Path blocksDbPath;
    private Path externalAnchorDir;
    private Path gatewayRoot;
    private Path worldFolder;
    private Path playersDataDir;
    private Path coreCopyPath;

    @BeforeEach
    void setUp() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("scenario"));
        manifestPath = root.resolve("run-init-manifest.json");
        blocksDbPath = root.resolve("blocks-db").resolve("blocks.db");
        Files.createDirectories(blocksDbPath.getParent());
        externalAnchorDir = root.resolve("external-anchor");
        gatewayRoot = root.resolve("blocks-root");
        Files.createDirectories(gatewayRoot.resolve("world"));
        Files.createDirectories(gatewayRoot.resolve("draft"));
        worldFolder = root.resolve("world");
        Files.createDirectories(worldFolder.resolve("region"));
        playersDataDir = worldFolder.resolve("players").resolve("data");
        Files.createDirectories(playersDataDir);
        coreCopyPath = root.resolve("inspection").resolve("fugu-core.db");
        createCoreDb(coreCopyPath, connection -> {});
        writeManifest(validManifestJson());
    }

    // ------------------------------------------------------------------ inputs

    private InitialEmptyEligibility.Inputs inputs(
            Path manifest, Path blocksDb, Path externalDir, Path gateway,
            List<Path> worlds, Path playersDir, Path coreCopy,
            String coreSetId, String coreProof, String deployment) {
        return new InitialEmptyEligibility.Inputs(
                manifest, blocksDb, externalDir, gateway, worlds, playersDir, coreCopy,
                coreSetId, coreProof, deployment, EPOCH, PROFILE_ID, RUN_ID, SEALED);
    }

    private InitialEmptyEligibility.Inputs baseInputs() {
        return inputs(manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, coreCopyPath,
                "set-c", "gen-c", DEPLOYMENT);
    }

    private static String validManifestJson() {
        return manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID, SEALED, "null", "null", "false");
    }

    private static String manifestJson(
            String profile, String configProfileId, String runExecutionId, String sealed,
            String injectedFault, String injectedFaultKind, String outerGatesBypassed) {
        return "{"
                + "\"schema\":\"b233b-layer2-run-init-manifest/v1\","
                + "\"profile\":\"" + profile + "\","
                + "\"initMode\":\"INIT_EMPTY\","
                + "\"configProfileId\":\"" + configProfileId + "\","
                + "\"runExecutionId\":\"" + runExecutionId + "\","
                + "\"sealedRestoreSetId\":\"" + sealed + "\","
                + "\"injectedFault\":" + injectedFault + ","
                + "\"injectedFaultKind\":" + injectedFaultKind + ","
                + "\"outerGatesBypassed\":" + outerGatesBypassed + ","
                + "\"ports\":{\"paperGame\":38104}"
                + "}";
    }

    private void writeManifest(String json) throws IOException {
        Files.writeString(manifestPath, json, StandardCharsets.UTF_8);
    }

    private static void assertProblem(InitialEmptyEligibility.Result result, String prefix) {
        assertFalse(result.eligible(), result.problems().toString());
        assertFalse(result.fallbackToExistingHistory());
        assertTrue(result.problems().stream().anyMatch(p -> p.startsWith(prefix)),
                "expected problem prefix " + prefix + " in " + result.problems());
    }

    // ------------------------------------------------------------------ happy path

    @Test
    void happyPathIsEligibleAndWritesNothing() throws Exception {
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertTrue(result.eligible(), result.problems().toString());
        assertTrue(result.problems().isEmpty());
        assertFalse(result.fallbackToExistingHistory());
        assertEquals("true", result.facts().get("coreCopyVerified"));
        assertEquals("0", result.facts().get("worldMarkerCount"));
        assertEquals("0", result.facts().get("playerDataFileCount"));
        assertFalse(Files.exists(blocksDbPath), "eligibility must never create the Blocks DB");
        assertFalse(Files.exists(externalAnchorDir.resolve("external-anchor.wal.jsonl")));
    }

    @Test
    void happyPathWithCleanPlayerDatIsEligible() throws Exception {
        writePlayerDat(worldFolder, UUID.fromString(PLAYER_UUID), UUID.fromString(PLAYER_UUID), "vanilla");
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertTrue(result.eligible(), result.problems().toString());
        assertEquals("1", result.facts().get("playerDataFileCount"));
        assertEquals("1", result.facts().get("playerDataCleanCount"));
    }

    @Test
    void absentPlayerDataDirIsEligible() {
        var result = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), null, coreCopyPath, "set-c", "gen-c", DEPLOYMENT));
        assertTrue(result.eligible(), result.problems().toString());
    }

    // ------------------------------------------------------------------ fallback

    @Test
    void existingBlocksDbFallsBackBeforeAnyOtherCheck() throws Exception {
        Files.writeString(blocksDbPath, "existing", StandardCharsets.UTF_8);
        // Even a broken manifest must not matter: fallback markers come first.
        Files.delete(manifestPath);
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertFalse(result.eligible());
        assertTrue(result.fallbackToExistingHistory());
        assertTrue(result.problems().stream()
                .anyMatch(p -> p.contains("blocks-db")), result.problems().toString());
    }

    @Test
    void blocksWalSidecarAloneFallsBack() throws Exception {
        var walBlockDb = blocksDbPath.resolveSibling("blocks.db-wal");
        Files.writeString(walBlockDb, "x", StandardCharsets.UTF_8);
        assertTrue(Files.exists(walBlockDb));
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertFalse(result.eligible());
        assertTrue(result.fallbackToExistingHistory());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("blocks-db-wal")),
                result.problems().toString());
        Files.delete(walBlockDb);
    }

    @Test
    void externalMirrorAloneFallsBack() throws Exception {
        Files.createDirectories(externalAnchorDir);
        Files.writeString(externalAnchorDir.resolve("external-anchor.json"), "{}", StandardCharsets.UTF_8);
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertFalse(result.eligible());
        assertTrue(result.fallbackToExistingHistory());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("external-anchor-mirror")),
                result.problems().toString());
    }

    @Test
    void externalWalAloneFallsBack() throws Exception {
        Files.createDirectories(externalAnchorDir);
        Files.writeString(externalAnchorDir.resolve("external-anchor.wal.jsonl"), "{}\n", StandardCharsets.UTF_8);
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertTrue(result.fallbackToExistingHistory());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("external-anchor-wal")),
                result.problems().toString());
    }

    // ------------------------------------------------------------------ manifest

    @Test
    void manifestProfileMismatchFails() throws Exception {
        writeManifest(manifestJson("P1-PREFLIGHT", PROFILE_ID, RUN_ID, SEALED, "null", "null", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_PROFILE");
    }

    @Test
    void manifestIdMismatchesFail() throws Exception {
        writeManifest(manifestJson("BASELINE-INIT-EMPTY", "cfg-other", RUN_ID, SEALED, "null", "null", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_CONFIG_PROFILE_ID");

        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, "run-other", SEALED, "null", "null", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_RUN_EXECUTION_ID");

        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID,
                "sealed-" + "f".repeat(32), "null", "null", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_SEALED_RESTORE_SET_ID");
    }

    @Test
    void manifestFaultFieldsFailClosed() throws Exception {
        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID, SEALED,
                "{\"gate\":\"O3\"}", "null", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INJECTED_FAULT_NOT_NULL");

        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID, SEALED,
                "null", "\"MULTI_FAULT_REPORT_TEST\"", "false"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INJECTED_FAULT_KIND_NOT_NULL");

        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID, SEALED, "null", "null", "true"));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_OUTER_GATES_BYPASSED_NOT_FALSE");

        writeManifest(manifestJson("BASELINE-INIT-EMPTY", PROFILE_ID, RUN_ID, SEALED,
                "null", "null", "\"false\""));
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_OUTER_GATES_BYPASSED_TYPE");
    }

    @Test
    void manifestMissingFaultKeyAndDuplicateKeysFail() throws Exception {
        String missingFault = "{"
                + "\"schema\":\"b233b-layer2-run-init-manifest/v1\","
                + "\"profile\":\"BASELINE-INIT-EMPTY\",\"initMode\":\"INIT_EMPTY\","
                + "\"configProfileId\":\"" + PROFILE_ID + "\",\"runExecutionId\":\"" + RUN_ID + "\","
                + "\"sealedRestoreSetId\":\"" + SEALED + "\","
                + "\"injectedFaultKind\":null,\"outerGatesBypassed\":false}";
        writeManifest(missingFault);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INJECTED_FAULT_MISSING");

        String duplicate = validManifestJson();
        duplicate = duplicate.substring(0, duplicate.length() - 1) + ",\"profile\":\"BASELINE-INIT-EMPTY\"}";
        writeManifest(duplicate);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INVALID_JSON");

        writeManifest(validManifestJson() + " trailing");
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INVALID_JSON");
    }

    @Test
    void manifestWithUtf8BomIsAcceptedButOtherwiseStrict() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] validBytes = validManifestJson().getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + validBytes.length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(validBytes, 0, withBom, bom.length, validBytes.length);
        Files.write(manifestPath, withBom);
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertTrue(result.eligible(), result.problems().toString());

        // BOM alone does not excuse otherwise-strict JSON problems.
        String duplicate = validManifestJson();
        duplicate = duplicate.substring(0, duplicate.length() - 1) + ",\"profile\":\"BASELINE-INIT-EMPTY\"}";
        byte[] duplicateBytes = duplicate.getBytes(StandardCharsets.UTF_8);
        byte[] duplicateWithBom = new byte[bom.length + duplicateBytes.length];
        System.arraycopy(bom, 0, duplicateWithBom, 0, bom.length);
        System.arraycopy(duplicateBytes, 0, duplicateWithBom, bom.length, duplicateBytes.length);
        Files.write(manifestPath, duplicateWithBom);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_MANIFEST_INVALID_JSON");
    }

    @Test
    void manifestMissingOrSymlinkFails() throws Exception {
        var missing = InitialEmptyEligibility.evaluate(inputs(
                tempDir.resolve("no-such-manifest.json"), blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, coreCopyPath, "set-c", "gen-c", DEPLOYMENT));
        assertProblem(missing, "INIT_EMPTY_MANIFEST_NOT_REGULAR_OR_SYMLINK");

        Path link = manifestPath.resolveSibling("manifest-link.json");
        boolean linked;
        try {
            Files.createSymbolicLink(link, manifestPath);
            linked = true;
        } catch (IOException | RuntimeException ex) {
            linked = false;
        }
        assumeTrue(linked, "symlink creation unavailable in this environment");
        var symlinked = InitialEmptyEligibility.evaluate(inputs(
                link, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, coreCopyPath, "set-c", "gen-c", DEPLOYMENT));
        assertProblem(symlinked, "INIT_EMPTY_MANIFEST_NOT_REGULAR_OR_SYMLINK");
    }

    // ------------------------------------------------------------------ areas

    @Test
    void externalAnchorDirNotEmptyOrNotDirectoryFails() throws Exception {
        Files.createDirectories(externalAnchorDir);
        Files.writeString(externalAnchorDir.resolve("orphan.txt"), "x", StandardCharsets.UTF_8);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()),
                "INIT_EMPTY_EXTERNAL_ANCHOR_DIR_NOT_EMPTY");
    }

    @Test
    void externalAnchorDirAsFileFails() throws Exception {
        Files.writeString(externalAnchorDir, "not a dir", StandardCharsets.UTF_8);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()),
                "INIT_EMPTY_EXTERNAL_ANCHOR_DIR_NOT_DIRECTORY");
    }

    @Test
    void gatewayWithRegularFileFails() throws Exception {
        Path staged = gatewayRoot.resolve("world").resolve("a".repeat(64) + ".png");
        Files.writeString(staged, "png", StandardCharsets.UTF_8);
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_GATEWAY_NOT_EMPTY");
    }

    @Test
    void gatewaySymlinkEntryFails() throws Exception {
        Path target = tempDir.resolve("gateway-link-target.txt");
        Files.writeString(target, "x", StandardCharsets.UTF_8);
        Path link = gatewayRoot.resolve("world").resolve("link.png");
        boolean linked;
        try {
            Files.createSymbolicLink(link, target);
            linked = true;
        } catch (IOException | RuntimeException ex) {
            linked = false;
        }
        assumeTrue(linked, "symlink creation unavailable in this environment");
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_GATEWAY_SYMLINK");
    }

    @Test
    void missingWorldFolderAndNullWorldFolderFail() {
        var missing = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(tempDir.resolve("no-such-world")), playersDataDir, coreCopyPath,
                "set-c", "gen-c", DEPLOYMENT));
        assertProblem(missing, "INIT_EMPTY_WORLD_FOLDER_NOT_DIRECTORY");

        var nullWorld = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                Arrays.asList(worldFolder, null), playersDataDir, coreCopyPath,
                "set-c", "gen-c", DEPLOYMENT));
        assertProblem(nullWorld, "INIT_EMPTY_WORLD_FOLDER_NULL");
    }

    @Test
    void worldWithCustomMarkersFails() throws Exception {
        Path markedWorld = tempDir.resolve("scenario").resolve("marked-world");
        WorldCell cell = new WorldCell(BlocksDbTestSupport.WORLD1, 3, 64, 5);
        McaTestFixtures.writeRegionChunk(markedWorld, cell, "minecraft:stone", 9L, "intent-1");
        var result = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(markedWorld), playersDataDir, coreCopyPath, "set-c", "gen-c", DEPLOYMENT));
        assertProblem(result, "INIT_EMPTY_WORLD_CUSTOM_MARKERS");
        assertEquals("2", result.facts().get("worldMarkerCount"));
    }

    @Test
    void worldWithCorruptRegionFails() throws Exception {
        Path corruptWorld = tempDir.resolve("scenario").resolve("corrupt-world");
        Path regionDir = Files.createDirectories(corruptWorld.resolve("region"));
        Files.writeString(regionDir.resolve("r.0.0.mca"), "garbage", StandardCharsets.UTF_8);
        var result = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(corruptWorld), playersDataDir, coreCopyPath, "set-c", "gen-c", DEPLOYMENT));
        assertProblem(result, "INIT_EMPTY_WORLD_MCA_UNREADABLE");
    }

    @Test
    void playerDatWithMarkersFails() throws Exception {
        writePlayerDat(worldFolder, UUID.fromString(PLAYER_UUID), UUID.fromString(PLAYER_UUID),
                "fugu_blocks:asset_gen_v1 v1|3|2|" + "a".repeat(64));
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertProblem(result, "INIT_EMPTY_PLAYERDATA_NOT_CLEAN");
        assertTrue(result.problems().stream().anyMatch(
                p -> p.contains(PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS.name())));
    }

    @Test
    void playerDatOwnerMismatchFails() throws Exception {
        UUID other = UUID.fromString("123e4567-e89b-42d3-a456-426614174099");
        writePlayerDat(worldFolder, UUID.fromString(PLAYER_UUID), other, "vanilla");
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertProblem(result, "INIT_EMPTY_PLAYERDATA_NOT_CLEAN");
        assertTrue(result.problems().stream().anyMatch(
                p -> p.contains(PlayerDatProbeState.OWNER_MISMATCH.name())));
    }

    @Test
    void corruptPlayerDatFails() throws Exception {
        Files.write(playersDataDir.resolve(PLAYER_UUID + ".dat"),
                "not gzip".getBytes(StandardCharsets.UTF_8));
        var result = InitialEmptyEligibility.evaluate(baseInputs());
        assertProblem(result, "INIT_EMPTY_PLAYERDATA_NOT_CLEAN");
        assertTrue(result.problems().stream().anyMatch(
                p -> p.contains(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE.name())));
    }

    // ------------------------------------------------------------------ core copy

    @Test
    void coreCopyDeploymentMismatchFails() {
        var result = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, coreCopyPath, "set-c", "gen-c", "other-dep"));
        assertProblem(result, "INIT_EMPTY_CORE_VERIFY_FAILED");
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("deployment")),
                result.problems().toString());
    }

    @Test
    void coreCopyMissingOrUnboundFails() {
        var missing = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, tempDir.resolve("no-core-copy.db"),
                "set-c", "gen-c", DEPLOYMENT));
        assertProblem(missing, "INIT_EMPTY_CORE_COPY_NOT_REGULAR_OR_SYMLINK");

        var unbound = InitialEmptyEligibility.evaluate(inputs(
                manifestPath, blocksDbPath, externalAnchorDir, gatewayRoot,
                List.of(worldFolder), playersDataDir, coreCopyPath, " ", "gen-c", DEPLOYMENT));
        assertProblem(unbound, "INIT_EMPTY_CORE_COPY_SET_UNBOUND");
    }

    @Test
    void coreCopySeedDriftFails() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + coreCopyPath);
             Statement st = connection.createStatement()) {
            st.executeUpdate("UPDATE currencies SET scale = 3");
        }
        assertProblem(InitialEmptyEligibility.evaluate(baseInputs()), "INIT_EMPTY_CORE_VERIFY_FAILED");
    }

    // ------------------------------------------------------------------ fixtures

    @FunctionalInterface
    private interface SqlWork {
        void run(Connection connection) throws Exception;
    }

    private static final Set<String> INTEGER_COLUMNS = Set.of(
            "version", "scale", "amount_contract_version", "control_epoch",
            "amount_minor", "balance_minor", "definition_version",
            "cumulative_online_ms", "pending_15", "pending_60", "claimed_15", "claimed_60",
            "target_n", "slot_index", "progress", "cumulative_uptime_ms", "current_day",
            "quantity", "jev_paused_until_epoch_sec", "marked_epoch_sec",
            "reputation", "count", "used", "posting_id", "id");

    /** Minimal real Core-shaped DB (31 tables + INIT_EMPTY seeds), as in CoreSchemaAndStartupGateTest. */
    private static void createCoreDb(Path dbPath, SqlWork customizer) throws Exception {
        Files.createDirectories(dbPath.getParent());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            try (Statement st = connection.createStatement()) {
                for (var entry : CoreSchemaVerifier.EXPECTED_COLUMNS.entrySet()) {
                    StringBuilder ddl = new StringBuilder("CREATE TABLE \"")
                            .append(entry.getKey()).append("\" (");
                    boolean first = true;
                    for (String column : entry.getValue()) {
                        if (!first) {
                            ddl.append(", ");
                        }
                        first = false;
                        ddl.append('"').append(column).append("\" ");
                        if ("price".equals(column)) {
                            ddl.append("REAL");
                        } else if (INTEGER_COLUMNS.contains(column)) {
                            ddl.append("INTEGER");
                        } else {
                            ddl.append("TEXT");
                        }
                    }
                    ddl.append(')');
                    st.execute(ddl.toString());
                }
                for (int version = 1; version <= 14; version++) {
                    st.executeUpdate("INSERT INTO schema_history(version, description, applied_at_utc) "
                            + "VALUES (" + version + ", '"
                            + CoreSchemaVerifier.EXPECTED_SCHEMA_HISTORY.get(version - 1)
                            + "', '2026-01-01T00:00:00Z')");
                }
                st.executeUpdate("INSERT INTO control_contract(id, deployment_id, control_epoch,"
                        + " core_local_state, updated_at_utc) VALUES (1, '" + DEPLOYMENT + "', " + EPOCH
                        + ", 'ACTIVE', '2026-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO currencies(currency_id, scale, amount_contract_version)"
                        + " VALUES ('fugu_coin', 2, 1)");
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('system:source', NULL, 'SOURCE', 'fugu_coin')");
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('system:sink', NULL, 'SINK', 'fugu_coin')");
                st.executeUpdate("INSERT INTO balance_projections(account_id, currency_id, balance_minor)"
                        + " VALUES ('system:source', 'fugu_coin', 0)");
                st.executeUpdate("INSERT INTO balance_projections(account_id, currency_id, balance_minor)"
                        + " VALUES ('system:sink', 'fugu_coin', 0)");
                st.executeUpdate("INSERT INTO server_day_state(id, cumulative_uptime_ms, current_day,"
                        + " updated_at_utc) VALUES (1, 0, 1, '1970-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO price_oracle_control(id, jev_paused_until_epoch_sec)"
                        + " VALUES (1, 0)");
                try (var ps = connection.prepareStatement(
                        "INSERT INTO price_oracle_catalog(target_id, price, version,"
                                + " updated_epoch_sec, last_proposal_id, updated_by)"
                                + " VALUES (?, ?, 0, 100, 'seed', 'core-seed')")) {
                    for (var seed : CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES.entrySet()) {
                        ps.setString(1, seed.getKey());
                        ps.setDouble(2, seed.getValue());
                        ps.executeUpdate();
                    }
                }
            }
            customizer.run(connection);
        }
    }

    /** Writes a gzipped single-compound {@code .dat} (UUID owner tag + one text tag). */
    private static Path writePlayerDat(Path worldFolder, UUID fileUuid, UUID ownerUuid, String text)
            throws Exception {
        byte[] root = tagCompound("",
                tagString("UUID", ownerUuid.toString()),
                tagString("CustomText", text));
        Path dir = worldFolder.resolve("players").resolve("data");
        Files.createDirectories(dir);
        Path file = dir.resolve(fileUuid + ".dat");
        try (var gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(root);
        }
        return file;
    }

    private interface NbtBytes {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] nbt(NbtBytes writer) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            writer.write(out);
        }
        return baos.toByteArray();
    }

    private static byte[] tagString(String name, String value) throws IOException {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    private static byte[] tagCompound(String name, byte[]... entries) throws IOException {
        return nbt(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }
}
