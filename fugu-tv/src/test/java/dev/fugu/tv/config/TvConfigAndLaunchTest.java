package dev.fugu.tv.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvConfigAndLaunchTest {

    @TempDir
    Path temp;

    @Test
    void wave2bMatrixGeneralPurchaseAndPublicHistoryVerifyOnlyHarness() {
        TvPluginConfig allOn = TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true)
                .feature(TvPluginConfig.Feature.VERIFY_HARNESS, true)
                .feature(TvPluginConfig.Feature.EXTERNAL_CATALOG, true)
                .feature(TvPluginConfig.Feature.PUBLIC_HISTORY, true)
                .feature(TvPluginConfig.Feature.ADMIN_ISSUE, true)
                .feature(TvPluginConfig.Feature.ADMIN_NO_RETURN, true)
                .feature(TvPluginConfig.Feature.AUTO_REFUND, true)
                .build();
        // General JAR: PURCHASE and PUBLIC_HISTORY follow config; the other five stay OFF.
        assertTrue(allOn.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, false));
        assertTrue(allOn.effectiveEnabled(TvPluginConfig.Feature.PUBLIC_HISTORY, false));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.VERIFY_HARNESS, false));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.EXTERNAL_CATALOG, false));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.ADMIN_ISSUE, false));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.ADMIN_NO_RETURN, false));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.AUTO_REFUND, false));
        assertFalse(allOn.isPhysicallySealedOff(TvPluginConfig.Feature.PURCHASE, false));
        assertTrue(allOn.isPhysicallySealedOff(TvPluginConfig.Feature.AUTO_REFUND, false));
        // Verify JAR: only VERIFY_HARNESS follows config; the other six stay OFF.
        assertTrue(allOn.effectiveEnabled(TvPluginConfig.Feature.VERIFY_HARNESS, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.PUBLIC_HISTORY, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.EXTERNAL_CATALOG, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.ADMIN_ISSUE, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.ADMIN_NO_RETURN, true));
        assertFalse(allOn.effectiveEnabled(TvPluginConfig.Feature.AUTO_REFUND, true));

        // Raw config OFF stays OFF in the JAR that would otherwise follow it.
        TvPluginConfig allOff = TvPluginConfig.builder().build();
        for (TvPluginConfig.Feature f : TvPluginConfig.Feature.values()) {
            assertFalse(allOff.effectiveEnabled(f, false), f.name());
            assertFalse(allOff.effectiveEnabled(f, true), f.name());
            assertTrue(allOff.isPhysicallySealedOff(f, false), f.name());
            assertTrue(allOff.isPhysicallySealedOff(f, true), f.name());
        }
        // Raw accessors are unchanged by the matrix.
        assertTrue(allOn.rawEnabled(TvPluginConfig.Feature.PURCHASE));
        assertTrue(allOn.verifyHarnessConfigEnabled());
        assertFalse(allOff.verifyHarnessConfigEnabled());
    }

    @Test
    void publicHistorySettingsReadAndFallback() {
        TvPluginConfig defaults = TvPluginConfig.builder().build();
        assertEquals(50, defaults.publicHistoryMaxEntries());
        assertEquals(30, defaults.publicHistoryRetentionDays());

        TvPluginConfig custom = TvPluginConfig.builder()
                .publicHistoryMaxEntries(7).publicHistoryRetentionDays(9).build();
        assertEquals(7, custom.publicHistoryMaxEntries());
        assertEquals(9, custom.publicHistoryRetentionDays());

        TvPluginConfig nonPositive = TvPluginConfig.builder()
                .publicHistoryMaxEntries(0).publicHistoryRetentionDays(-3).build();
        assertEquals(50, nonPositive.publicHistoryMaxEntries());
        assertEquals(30, nonPositive.publicHistoryRetentionDays());

        // File read: present values win, missing keys and non-positive values fall back.
        var fromFile = TvPluginConfig.fromFileConfiguration(
                new org.bukkit.configuration.file.YamlConfiguration());
        assertEquals(50, fromFile.publicHistoryMaxEntries());
        assertEquals(30, fromFile.publicHistoryRetentionDays());

        var yaml = new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("public-history.max-entries", 12);
        yaml.set("public-history.retention-days", 0);
        var read = TvPluginConfig.fromFileConfiguration(yaml);
        assertEquals(12, read.publicHistoryMaxEntries());
        assertEquals(30, read.publicHistoryRetentionDays());

        var yamlNegative = new org.bukkit.configuration.file.YamlConfiguration();
        yamlNegative.set("public-history.max-entries", -1);
        yamlNegative.set("public-history.retention-days", 45);
        var readNegative = TvPluginConfig.fromFileConfiguration(yamlNegative);
        assertEquals(50, readNegative.publicHistoryMaxEntries());
        assertEquals(45, readNegative.publicHistoryRetentionDays());
    }

    @Test
    void placementPolicyEmptyProvidersNotProof() {
        TvPluginConfig cfg = TvPluginConfig.builder()
                .worldProtectionPolicies(Map.of(
                        "world", new TvPluginConfig.WorldProtectionPolicy(List.of(), false, ""),
                        "flat", new TvPluginConfig.WorldProtectionPolicy(List.of(), true, "verified flat world"),
                        "guarded", new TvPluginConfig.WorldProtectionPolicy(List.of("RegionGuardX"), false, "")))
                .build();
        assertFalse(cfg.worldApproved("world"));
        assertTrue(cfg.worldApproved("flat"));
        assertTrue(cfg.worldApproved("guarded"));
        assertFalse(cfg.worldApproved("missing_world"));
        assertFalse(cfg.worldApproved("fugu_raid_1"));
        TvPluginConfig wrongSchema = TvPluginConfig.builder().policySchemaVersion(2)
                .worldProtectionPolicies(Map.of("flat",
                        new TvPluginConfig.WorldProtectionPolicy(List.of("X"), false, "")))
                .build();
        assertFalse(wrongSchema.worldApproved("flat"));
    }

    @Test
    void dispatchGateGrantDenyAndWinnerCas() {
        DispatchGate gate = new DispatchGate("boot-1");
        assertEquals(DispatchGate.DispatchDecision.GRANTED, gate.tryAcquireDispatch(true, false));
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, gate.tryAcquireDispatch(false, false));
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, gate.tryAcquireDispatch(true, true));
        gate.invalidateVerifyGate();
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, gate.tryAcquireDispatch(true, false));

        DispatchGate clean = new DispatchGate("boot-2");
        assertTrue(clean.tryBeginCleanCommit());
        assertFalse(clean.tryEmergencyWinner());
        assertTrue(clean.finishCleanDrain());
        assertEquals(ShutdownWinner.CLEAN_DRAIN, clean.shutdownWinner());
        assertFalse(clean.tryBeginCleanCommit());

        DispatchGate emergency = new DispatchGate("boot-3");
        assertTrue(emergency.tryEmergencyWinner());
        assertFalse(emergency.tryBeginCleanCommit());
        assertEquals(ShutdownWinner.EMERGENCY_DISABLE, emergency.shutdownWinner());

        DispatchGate drain = new DispatchGate("boot-4");
        assertTrue(drain.beginDrain());
        assertFalse(drain.beginDrain());
        assertEquals(LifecycleState.DRAINING, drain.lifecycleState());
        assertTrue(drain.mutationsPaused());
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, drain.tryAcquireDispatch(true, false));
    }

    @Test
    void recoverySetsPartitionExactly() {
        assertEquals(Set.of("RESERVED", "CONSUME_INTENT", "CONSUME_CONFIRMED", "ACTIVATED",
                "INTENT_RECORDED", "WORLD_UPDATED", "DELIVERY_SUBMITTED"),
                RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_FURNITURE));
        assertEquals(14, RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_FURNITURE).size()
                + RecoveryClassifier.iClassifiedStates(RecoveryClassifier.TABLE_FURNITURE).size()
                + RecoveryClassifier.tCleanStates(RecoveryClassifier.TABLE_FURNITURE).size());
        assertEquals(13, RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_ORDERS).size()
                + RecoveryClassifier.iClassifiedStates(RecoveryClassifier.TABLE_ORDERS).size()
                + RecoveryClassifier.tCleanStates(RecoveryClassifier.TABLE_ORDERS).size());
        assertEquals(7, RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_FUNDING).size()
                + RecoveryClassifier.iClassifiedStates(RecoveryClassifier.TABLE_FUNDING).size()
                + RecoveryClassifier.tCleanStates(RecoveryClassifier.TABLE_FUNDING).size());
        assertEquals(List.of("tv_furniture_ops", "tv_orders"), RecoveryClassifier.targetTables(false));
        assertEquals(3, RecoveryClassifier.targetTables(true).size());
    }

    @Test
    void readyNormalVsRestartCheckSetsDiffer() {
        List<RecoveryClassifier.TableCounts> withIsolated = List.of(
                new RecoveryClassifier.TableCounts("tv_furniture_ops", 0, 2, 5),
                new RecoveryClassifier.TableCounts("tv_orders", 0, 0, 3));
        assertTrue(RecoveryClassifier.readyNormalEligible(withIsolated, LifecycleState.RUNNING, false));
        assertFalse(RecoveryClassifier.restartCheckPass(withIsolated));
        assertFalse(RecoveryClassifier.readyNormalEligible(withIsolated, LifecycleState.DRAINING, false));
        assertFalse(RecoveryClassifier.readyNormalEligible(withIsolated, LifecycleState.RUNNING, true));
        List<RecoveryClassifier.TableCounts> clean = List.of(
                new RecoveryClassifier.TableCounts("tv_furniture_ops", 0, 0, 5));
        assertTrue(RecoveryClassifier.restartCheckPass(clean));
        List<RecoveryClassifier.TableCounts> old = List.of(
                new RecoveryClassifier.TableCounts("tv_furniture_ops", 1, 0, 5));
        assertFalse(RecoveryClassifier.readyNormalEligible(old, LifecycleState.RUNNING, false));
    }

    @Test
    void reclassificationMappingComplete() {
        assertEquals("ROLLED_BACK", RecoveryClassifier.furnitureReclass("RESERVED", true).targetState());
        assertEquals("CONSUME_UNCONFIRMED", RecoveryClassifier.furnitureReclass("RESERVED", false).targetState());
        assertEquals("CONSUME_UNCONFIRMED", RecoveryClassifier.furnitureReclass("CONSUME_INTENT", false).targetState());
        assertEquals("CRASH_AFTER_CONSUME_CONFIRMED",
                RecoveryClassifier.furnitureReclass("CONSUME_CONFIRMED", false).conflictDetail());
        assertEquals("CRASH_AFTER_ACTIVATED",
                RecoveryClassifier.furnitureReclass("ACTIVATED", false).conflictDetail());
        assertEquals("DELIVERY_NOT_SENT_ISOLATED",
                RecoveryClassifier.furnitureReclass("INTENT_RECORDED", false).targetState());
        assertEquals("INDETERMINATE_EVER",
                RecoveryClassifier.furnitureReclass("DELIVERY_SUBMITTED", false).attemptState());
        assertEquals("REJECTED", RecoveryClassifier.orderReclass("CHARGE_NOT_SUBMITTED").targetState());
        assertEquals("CHARGE_INDETERMINATE_ISOLATED",
                RecoveryClassifier.orderReclass("CHARGE_SUBMITTED").targetState());
        assertEquals("MAIL_NOT_SENT_ISOLATED",
                RecoveryClassifier.orderReclass("CHARGED_DELIVERY_PENDING").targetState());
        assertEquals("MAIL_PENDING_ISOLATED",
                RecoveryClassifier.orderReclass("DELIVERY_SUBMITTED").targetState());
        assertEquals("CONFLICT_ISOLATED", RecoveryClassifier.orderReclass("REFUND_SUBMITTED").targetState());
        assertEquals("FUND_CANCELLED", RecoveryClassifier.fundingReclass("FUND_NOT_SUBMITTED").targetState());
        assertEquals("FUND_INDETERMINATE", RecoveryClassifier.fundingReclass("FUND_SUBMITTED").targetState());
        assertTrue(RecoveryClassifier.reservedPositiveEvidenceOk(true, true, true, true));
        assertFalse(RecoveryClassifier.reservedPositiveEvidenceOk(true, true, true, false));
        assertFalse(RecoveryClassifier.reservedPositiveEvidenceOk(false, true, true, true));
    }

    @Test
    void launchIntentGeneralStandaloneAndHarness() throws Exception {
        Path stage = Files.createDirectories(temp.resolve("stage"));
        Path data = Files.createDirectories(stage.resolve("plugins/FuguTv"));
        var general = TvBuildMetadata.generalDefault();
        var standalone = LaunchIntentResolver.resolve(stage, data, general, false, Map.of());
        assertEquals(DbOpenMode.OPEN_RW_NORMAL, standalone.mode());
        assertEquals("standalone", standalone.launchNonce());
        assertFalse(standalone.harnessEvidence());

        Files.writeString(stage.resolve(".fugu-tv-general-launch-intent.json"),
                "{\"intentKind\":\"general\",\"bootLabel\":\"general-off\",\"outerRunId\":\"run1\","
                        + "\"stage\":\"s\",\"launchNonce\":\"abc123\",\"expectedDeploymentId\":\"dep\"}");
        var harness = LaunchIntentResolver.resolve(stage, data, general, false, Map.of());
        assertEquals(DbOpenMode.OPEN_RW_NORMAL, harness.mode());
        assertEquals("abc123", harness.launchNonce());
        assertEquals(stage.resolve("evidence/general"), harness.evidenceDir());
        assertEquals("general-off", harness.evidenceLabel());
    }

    @Test
    void launchIntentGeneralRejectsVerifySignals() throws Exception {
        Path stage = Files.createDirectories(temp.resolve("stage2"));
        Path data = Files.createDirectories(stage.resolve("plugins/FuguTv"));
        var general = TvBuildMetadata.generalDefault();
        var byEnv = LaunchIntentResolver.resolve(stage, data, general, false,
                Map.of("FUGU_TV_VERIFY_PHASE", "main"));
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN, byEnv.mode());
        Files.writeString(stage.resolve(".verify-launch-intent-main.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"main\",\"launchNonce\":\"n\"}");
        var byFile = LaunchIntentResolver.resolve(stage, data, general, false, Map.of());
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN, byFile.mode());
    }

    @Test
    void launchIntentVerifyMainAndFails() throws Exception {
        Path stage = Files.createDirectories(temp.resolve("stage3"));
        Path data = Files.createDirectories(stage.resolve("plugins/FuguTv"));
        var verify = TvBuildMetadata.verifyDefault();
        var disabled = LaunchIntentResolver.resolve(stage, data, verify, false,
                Map.of("FUGU_TV_VERIFY_PHASE", "main"));
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN, disabled.mode());

        Files.writeString(stage.resolve(".verify-launch-intent-main.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"main\",\"outerRunId\":\"r1\",\"stage\":\"s\","
                        + "\"launchNonce\":\"nonce-main\",\"expectedDeploymentId\":\"dep-1\"}");
        var main = LaunchIntentResolver.resolve(stage, data, verify, true,
                Map.of("FUGU_TV_VERIFY_PHASE", "main"));
        assertEquals(DbOpenMode.OPEN_RW_VERIFY_MAIN, main.mode());
        assertEquals("rw_verify_main", main.dbMode());
        assertEquals(stage.resolve("evidence/main"), main.evidenceDir());

        var mismatch = LaunchIntentResolver.resolve(stage, data, verify, true,
                Map.of("FUGU_TV_VERIFY_PHASE", "restart-check"));
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN, mismatch.mode());
    }

    @Test
    void launchIntentMixedAndUnknownFailClosed() throws Exception {
        var verify = TvBuildMetadata.verifyDefault();
        // main + restart-check together: never resolved by precedence.
        Path mixed = Files.createDirectories(temp.resolve("stage-mixed"));
        Path mixedData = Files.createDirectories(mixed.resolve("plugins/FuguTv"));
        Files.writeString(mixed.resolve(".verify-launch-intent-main.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"main\",\"outerRunId\":\"r1\",\"stage\":\"s\","
                        + "\"launchNonce\":\"nonce-main\",\"expectedDeploymentId\":\"dep-1\"}");
        Files.writeString(mixed.resolve(".verify-launch-intent-restart-check.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"restart-check\",\"outerRunId\":\"r1\",\"stage\":\"s\","
                        + "\"launchNonce\":\"nonce-restart\",\"expectedDeploymentId\":\"dep-1\","
                        + "\"previousBootInstanceId\":\"boot-prev\",\"previousReceiptAPath\":\"a\","
                        + "\"previousReceiptASha256\":\"x\",\"previousReceiptBPath\":\"b\",\"previousReceiptBSha256\":\"y\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(mixed, mixedData, verify, true,
                        Map.of("FUGU_TV_VERIFY_PHASE", "main")).mode());

        // Unknown .verify-launch-intent-*.json fails both JAR types.
        Path unknown = Files.createDirectories(temp.resolve("stage-unknown"));
        Path unknownData = Files.createDirectories(unknown.resolve("plugins/FuguTv"));
        Files.writeString(unknown.resolve(".verify-launch-intent-forged.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"main\",\"launchNonce\":\"n\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(unknown, unknownData, verify, true,
                        Map.of("FUGU_TV_VERIFY_PHASE", "main")).mode());
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(unknown, unknownData, TvBuildMetadata.generalDefault(), false,
                        Map.of()).mode());
    }

    @Test
    void launchIntentStrictFieldsFailClosed() throws Exception {
        var general = TvBuildMetadata.generalDefault();
        // bootLabel outside the closed enum.
        Path stage = Files.createDirectories(temp.resolve("stage-strict"));
        Path data = Files.createDirectories(stage.resolve("plugins/FuguTv"));
        Files.writeString(stage.resolve(".fugu-tv-general-launch-intent.json"),
                "{\"intentKind\":\"general\",\"bootLabel\":\"general-maybe\",\"outerRunId\":\"run1\","
                        + "\"stage\":\"s\",\"launchNonce\":\"abc123\",\"expectedDeploymentId\":\"dep\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(stage, data, general, false, Map.of()).mode());
        // Path separator in launchNonce is forbidden.
        Files.writeString(stage.resolve(".fugu-tv-general-launch-intent.json"),
                "{\"intentKind\":\"general\",\"bootLabel\":\"general-off\",\"outerRunId\":\"run1\","
                        + "\"stage\":\"s\",\"launchNonce\":\"a/b\",\"expectedDeploymentId\":\"dep\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(stage, data, general, false, Map.of()).mode());
        // Missing required outerRunId.
        Files.writeString(stage.resolve(".fugu-tv-general-launch-intent.json"),
                "{\"intentKind\":\"general\",\"bootLabel\":\"general-off\","
                        + "\"stage\":\"s\",\"launchNonce\":\"abc123\",\"expectedDeploymentId\":\"dep\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(stage, data, general, false, Map.of()).mode());
        // phase key remains forbidden for the general intent.
        Files.writeString(stage.resolve(".fugu-tv-general-launch-intent.json"),
                "{\"intentKind\":\"general\",\"bootLabel\":\"general-off\",\"phase\":\"main\",\"outerRunId\":\"run1\","
                        + "\"stage\":\"s\",\"launchNonce\":\"abc123\",\"expectedDeploymentId\":\"dep\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(stage, data, general, false, Map.of()).mode());

        // restart-check without previousBootInstanceId fails before any DB open.
        Path stageR = Files.createDirectories(temp.resolve("stage-restart-strict"));
        Path dataR = Files.createDirectories(stageR.resolve("plugins/FuguTv"));
        Files.writeString(stageR.resolve(".verify-launch-intent-restart-check.json"),
                "{\"intentKind\":\"verify\",\"phase\":\"restart-check\",\"outerRunId\":\"r1\",\"stage\":\"s\","
                        + "\"launchNonce\":\"nonce-restart\",\"expectedDeploymentId\":\"dep-1\","
                        + "\"previousReceiptAPath\":\"a\",\"previousReceiptASha256\":\"x\","
                        + "\"previousReceiptBPath\":\"b\",\"previousReceiptBSha256\":\"y\"}");
        assertEquals(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN,
                LaunchIntentResolver.resolve(stageR, dataR, TvBuildMetadata.verifyDefault(), true,
                        Map.of("FUGU_TV_VERIFY_PHASE", "restart-check")).mode());
    }

    @Test
    void dispatchIntegratedAcquisitionRegistersAtomically() {
        DispatchGate gate = new DispatchGate("boot-integrated");
        var granted = gate.acquireDispatchWithRegistration(true, false, "charge:order-1");
        assertEquals(DispatchGate.DispatchDecision.GRANTED, granted.decision());
        assertTrue(granted.seq() >= 0);
        assertEquals(1, gate.activeOpsRemaining());
        assertEquals(1, gate.unresolvedCoreCallsRemaining());
        assertTrue(gate.removeUnresolvedCoreCall(granted.seq()));
        assertTrue(gate.removeActiveOp(granted.seq()));

        var denied = gate.acquireDispatchWithRegistration(false, false, "charge:order-2");
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, denied.decision());
        assertEquals(-1L, denied.seq());
        assertEquals(0, gate.activeOpsRemaining());
        assertEquals(0, gate.unresolvedCoreCallsRemaining());

        gate.invalidateVerifyGate();
        var afterInvalidate = gate.acquireDispatchWithRegistration(true, false, "charge:order-3");
        assertEquals(DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT, afterInvalidate.decision());
        assertEquals(0, gate.activeOpsRemaining());
    }

    @Test
    void shutdownWinnerFourBranches() {
        // Branch clean: NONE -> COMMITTING_CLEAN -> CLEAN_DRAIN.
        DispatchGate clean = new DispatchGate("boot-clean");
        assertTrue(clean.tryBeginCleanCommit());
        assertTrue(clean.finishCleanDrain());
        assertEquals(ShutdownWinner.CLEAN_DRAIN, clean.shutdownWinner());
        assertFalse(clean.tryEmergencyWinner());

        // Branch drain-failed: COMMITTING_CLEAN -> DRAIN_FAILED_WINNER only.
        DispatchGate failed = new DispatchGate("boot-failed");
        assertTrue(failed.tryBeginCleanCommit());
        assertTrue(failed.finishDrainFailedWinner());
        assertEquals(ShutdownWinner.DRAIN_FAILED_WINNER, failed.shutdownWinner());

        // Direct NONE -> DRAIN_FAILED_WINNER is forbidden (winner stays NONE).
        DispatchGate none = new DispatchGate("boot-none");
        assertFalse(none.finishDrainFailedWinner());
        assertEquals(ShutdownWinner.NONE, none.shutdownWinner());

        // Branch emergency: NONE -> EMERGENCY_DISABLE only.
        DispatchGate emergency = new DispatchGate("boot-emergency");
        assertTrue(emergency.tryEmergencyWinner());
        assertEquals(ShutdownWinner.EMERGENCY_DISABLE, emergency.shutdownWinner());
        assertFalse(emergency.finishDrainFailedWinner());
        assertFalse(emergency.tryBeginCleanCommit());
    }

    @Test
    void executorFactoryShapes() {
        var writer = TvExecutorFactory.createDbWriter();
        assertEquals(1, writer.getMaximumPoolSize());
        assertEquals(256, writer.getQueue().remainingCapacity());
        var core = TvExecutorFactory.createCoreIo();
        assertEquals(2, core.getMaximumPoolSize());
        assertEquals(64, core.getQueue().remainingCapacity());
        var evidence = TvExecutorFactory.createEvidenceIo();
        assertEquals(1, evidence.getMaximumPoolSize());
        assertEquals(8, evidence.getQueue().remainingCapacity());
        Thread t = TvExecutorFactory.newShutdownDrainThread(() -> {});
        assertEquals("tv-shutdown-drain", t.getName());
        assertTrue(t.isDaemon());
        writer.shutdownNow();
        core.shutdownNow();
        evidence.shutdownNow();
    }

    @Test
    void packagedConfigDefaultsEnablePurchaseAndPublicHistoryOnly() throws Exception {
        try (InputStream stream = TvConfigAndLaunchTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(stream, "packaged /config.yml must be on the test classpath");
            var yaml = new org.bukkit.configuration.file.YamlConfiguration();
            yaml.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            TvPluginConfig config = TvPluginConfig.fromFileConfiguration(yaml);

            // General JAR: purchase and public history default ON (B-310).
            assertTrue(config.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, false));
            assertTrue(config.effectiveEnabled(TvPluginConfig.Feature.PUBLIC_HISTORY, false));
            assertFalse(config.effectiveEnabled(TvPluginConfig.Feature.VERIFY_HARNESS, false));
            assertFalse(config.effectiveEnabled(TvPluginConfig.Feature.EXTERNAL_CATALOG, false));
            assertFalse(config.effectiveEnabled(TvPluginConfig.Feature.ADMIN_ISSUE, false));
            assertFalse(config.effectiveEnabled(TvPluginConfig.Feature.ADMIN_NO_RETURN, false));
            assertFalse(config.effectiveEnabled(TvPluginConfig.Feature.AUTO_REFUND, false));

            // Verify JAR: all seven features stay OFF with the packaged config.
            for (TvPluginConfig.Feature feature : TvPluginConfig.Feature.values()) {
                assertFalse(config.effectiveEnabled(feature, true), feature.name());
            }

            // Sealed five features stay OFF in the raw packaged config.
            assertFalse(config.rawEnabled(TvPluginConfig.Feature.VERIFY_HARNESS));
            assertFalse(config.rawEnabled(TvPluginConfig.Feature.EXTERNAL_CATALOG));
            assertFalse(config.rawEnabled(TvPluginConfig.Feature.ADMIN_ISSUE));
            assertFalse(config.rawEnabled(TvPluginConfig.Feature.ADMIN_NO_RETURN));
            assertFalse(config.rawEnabled(TvPluginConfig.Feature.AUTO_REFUND));

            // B-234b-2 numeric values are unchanged.
            assertEquals(3, config.playerMaxTvs());
            assertEquals(50, config.publicHistoryMaxEntries());
            assertEquals(30, config.publicHistoryRetentionDays());
            assertEquals(60_000L, config.quoteTtlMs());
        }
    }
}
