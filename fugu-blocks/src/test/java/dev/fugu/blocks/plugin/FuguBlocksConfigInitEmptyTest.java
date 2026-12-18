package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * B-233b BASELINE-INIT-EMPTY config keys: {@code init-mode} defaulting, sealed
 * id / manifest requirements in INIT_EMPTY, optional Blocks inspection copy in
 * INIT_EMPTY (fail-closed accessors), and unchanged strictness elsewhere.
 */
class FuguBlocksConfigInitEmptyTest {

    private static final String SEALED = "sealed-" + "0123456789abcdef".repeat(2);

    private static Map<String, String> validConfig() {
        Map<String, String> flat = new HashMap<>();
        flat.put("deployment-id", "dep-test");
        flat.put("control-epoch", "3");
        flat.put("config-profile-id", "cfg-1");
        flat.put("run-execution-id", "run-1");
        flat.put("upstream-drain-controller.id", "controller-1");
        flat.put("upstream-drain-controller.attestation-path", "C:/tmp/att.json");
        flat.put("preflight-proof-path", "C:/tmp/proof.json");
        flat.put("external-anchor-dir", "C:/tmp/anchor");
        flat.put("blocks-db-path", "C:/tmp/blocks.db");
        flat.put("blocks-db.inspection-copy-set-id", "set-b");
        flat.put("blocks-db.inspection-copy-generation-proof", "gen-b");
        flat.put("blocks-db.inspection-copy-path", "C:/tmp/blocks-copy.db");
        flat.put("core-db.inspection-copy-set-id", "set-c");
        flat.put("core-db.inspection-copy-generation-proof", "gen-c");
        flat.put("core-db.inspection-copy-path", "C:/tmp/core-copy.db");
        flat.put("gateway-blocks-root", "C:/tmp/gw-root");
        flat.put("worker-base-uri", "http://127.0.0.1:8791");
        flat.put("gateway-base-uri", "http://127.0.0.1:8810");
        flat.put("isolated-verification-mode", "true");
        flat.put("texture-token-master-secret", "test-secret-123");
        flat.put("worker-secret", "worker-secret-1");
        flat.put("gateway-media-secret", "gateway-secret-1");
        return flat;
    }

    private static Map<String, String> initEmptyConfig() {
        Map<String, String> flat = validConfig();
        flat.put("init-mode", "INIT_EMPTY");
        flat.put("sealed-restore-set-id", SEALED);
        flat.put("run-init-manifest-path", "C:/tmp/run-init-manifest.json");
        return flat;
    }

    private static void removeBlocksCopy(Map<String, String> flat) {
        flat.remove("blocks-db.inspection-copy-set-id");
        flat.remove("blocks-db.inspection-copy-generation-proof");
        flat.remove("blocks-db.inspection-copy-path");
    }

    @Test
    void absentInitModeDefaultsToExistingHistory() {
        var config = FuguBlocksConfig.load(validConfig());
        assertEquals(FuguBlocksConfig.InitMode.EXISTING_HISTORY, config.initMode());
        assertEquals(Optional.empty(), config.sealedRestoreSetId());
        assertEquals(Optional.empty(), config.runInitManifestPath());
        assertNotNull(config.blocksInspectionCopySet());
    }

    @Test
    void explicitExistingHistoryLoadsUnchanged() {
        var flat = validConfig();
        flat.put("init-mode", "EXISTING_HISTORY");
        var config = FuguBlocksConfig.load(flat);
        assertEquals(FuguBlocksConfig.InitMode.EXISTING_HISTORY, config.initMode());
        assertEquals("set-b", config.blocksInspectionCopySet().inspectionCopySetId());
    }

    @Test
    void initEmptyWithBlocksCopyPresentParsesAsBefore() {
        var config = FuguBlocksConfig.load(initEmptyConfig());
        assertEquals(FuguBlocksConfig.InitMode.INIT_EMPTY, config.initMode());
        assertEquals(Optional.of(SEALED), config.sealedRestoreSetId());
        assertEquals(Optional.of(Path.of("C:/tmp/run-init-manifest.json")), config.runInitManifestPath());
        assertEquals("set-b", config.blocksInspectionCopySet().inspectionCopySetId());
        assertEquals("gen-b", config.blocksInspectionCopySet().sourceGenerationProof());
    }

    @Test
    void initEmptyWithoutBlocksCopyFailsClosedOnAccess() {
        var flat = initEmptyConfig();
        removeBlocksCopy(flat);
        var config = FuguBlocksConfig.load(flat);
        assertEquals(FuguBlocksConfig.InitMode.INIT_EMPTY, config.initMode());
        assertNull(config.blocksInspectionCopySet());

        var access = assertThrows(IllegalStateException.class, config::blocksDbAccess);
        assertTrue(access.getMessage().contains("INIT_EMPTY"), access.getMessage());
        var bound = assertThrows(IOException.class, config::boundBlocksInspectionCopySet);
        assertTrue(bound.getMessage().contains("INIT_EMPTY"), bound.getMessage());
    }

    @Test
    void initEmptyRequiresSealedIdAndManifestPath() {
        var noSealed = initEmptyConfig();
        noSealed.remove("sealed-restore-set-id");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(noSealed));

        var noManifest = initEmptyConfig();
        noManifest.remove("run-init-manifest-path");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(noManifest));

        var blankSealed = initEmptyConfig();
        blankSealed.put("sealed-restore-set-id", " ");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(blankSealed));
    }

    @Test
    void sealedIdFormatIsStrictlyValidated() {
        for (String bad : List.of(
                "rset-deploy-test",
                "sealed-0123456789ABCDEF0123456789abcdef",
                "sealed-0123",
                "sealed-" + "g".repeat(32),
                "sealed-" + "a".repeat(33))) {
            var flat = initEmptyConfig();
            flat.put("sealed-restore-set-id", bad);
            assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(flat), bad);
        }
    }

    @Test
    void initEmptyPartialBlocksCopyTripleFails() {
        var flat = initEmptyConfig();
        flat.remove("blocks-db.inspection-copy-generation-proof");
        flat.remove("blocks-db.inspection-copy-path");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(flat));
    }

    @Test
    void existingHistoryStillRequiresBlocksCopyTriple() {
        var flat = validConfig();
        removeBlocksCopy(flat);
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(flat));
    }

    @Test
    void unknownOrBlankInitModeFails() {
        var unknown = validConfig();
        unknown.put("init-mode", "FRESH");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(unknown));

        var lower = validConfig();
        lower.put("init-mode", "init_empty");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(lower));

        var blank = validConfig();
        blank.put("init-mode", " ");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(blank));
    }

    @Test
    void existingHistoryWithSealedKeysPresentIsValidated() {
        var flat = validConfig();
        flat.put("sealed-restore-set-id", SEALED);
        flat.put("run-init-manifest-path", "C:/tmp/run-init-manifest.json");
        var config = FuguBlocksConfig.load(flat);
        assertEquals(FuguBlocksConfig.InitMode.EXISTING_HISTORY, config.initMode());
        assertEquals(Optional.of(SEALED), config.sealedRestoreSetId());
        assertTrue(config.runInitManifestPath().isPresent());

        var malformed = validConfig();
        malformed.put("sealed-restore-set-id", "not-sealed");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(malformed));
    }
}
