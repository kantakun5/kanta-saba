package dev.fugu.blocks.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.BoundaryDomain;
import dev.fugu.blocks.model.BoundaryPhase;
import dev.fugu.blocks.model.BoundaryStep;
import dev.fugu.blocks.model.DatProbeContext;
import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.model.PlayerDatProbeEvaluation;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.model.SubscriberSyncState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Model-state tests live under the compat test boundary owned by Lane B1-A
 * (model classes themselves are in dev.fugu.blocks.model).
 */
class ModelProbeAndHaltStateTest {
    private static final String SHA = "a".repeat(64);
    private static final String UUID1 = "123e4567-e89b-42d3-a456-426614174000";

    @Test
    void playerProbeHasExactlyFiveValuesAndOneGenesisCandidate() {
        assertEquals(5, PlayerDatProbeState.values().length);
        for (PlayerDatProbeState state : PlayerDatProbeState.values()) {
            assertEquals(state == PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                    state.isGenesisCandidate(), state.name());
        }
        assertTrue(PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS.isReadableOwnerMatched());
        assertEquals(false, PlayerDatProbeState.FILE_ABSENT.isReadableOwnerMatched());
    }

    @Test
    void generationZeroEvaluationSeparatesThreeContexts() {
        // Phase 1 / startup: clean is genesis, with-markers is a contradiction.
        assertEquals(PlayerDatProbeEvaluation.Disposition.GENESIS_ACCEPTED,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 0L,
                        DatProbeContext.STARTUP_OR_PHASE1, false));
        assertEquals(PlayerDatProbeEvaluation.Disposition.GENESIS_CONTRADICTION,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                        DatProbeContext.STARTUP_OR_PHASE1, true));
        // Phase 2: with-markers is a candidate only on exact single-SUBMITTED lineage match.
        assertEquals(PlayerDatProbeEvaluation.Disposition.PHASE2_LINEAGE_CANDIDATE,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                        DatProbeContext.RUNNING_PHASE2_AFTER_SUBMIT, true));
        assertEquals(PlayerDatProbeEvaluation.Disposition.GENESIS_CONTRADICTION,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                        DatProbeContext.RUNNING_PHASE2_AFTER_SUBMIT, false));
        assertEquals(PlayerDatProbeEvaluation.Disposition.NOT_GENESIS_REJECT,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 0L,
                        DatProbeContext.RUNNING_PHASE2_AFTER_SUBMIT, true));
        // Never-genesis states reject at generation 0.
        for (PlayerDatProbeState state : new PlayerDatProbeState[] {
                PlayerDatProbeState.FILE_ABSENT, PlayerDatProbeState.OWNER_MISMATCH,
                PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE}) {
            assertEquals(PlayerDatProbeEvaluation.Disposition.NOT_GENESIS_REJECT,
                    PlayerDatProbeEvaluation.evaluate(state, 0L, DatProbeContext.STARTUP_OR_PHASE1, false),
                    state.name());
        }
    }

    @Test
    void committedAndHaltedEvaluations() {
        assertEquals(PlayerDatProbeEvaluation.Disposition.WITH_MARKERS_NORMAL,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 3L,
                        DatProbeContext.STARTUP_OR_PHASE1, false));
        assertEquals(PlayerDatProbeEvaluation.Disposition.ANOMALY_REJECT,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 3L,
                        DatProbeContext.STARTUP_OR_PHASE1, false));
        assertEquals(PlayerDatProbeEvaluation.Disposition.ANOMALY_REJECT,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.FILE_ABSENT, 3L,
                        DatProbeContext.STARTUP_OR_PHASE1, false));
        // HALTED observation: readable states are facts only, never confirmations.
        assertEquals(PlayerDatProbeEvaluation.Disposition.READONLY_OBSERVATION_ONLY,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                        DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY, true));
        assertEquals(PlayerDatProbeEvaluation.Disposition.READONLY_OBSERVATION_ONLY,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 0L,
                        DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY, false));
        assertEquals(PlayerDatProbeEvaluation.Disposition.NOT_GENESIS_REJECT,
                PlayerDatProbeEvaluation.evaluate(
                        PlayerDatProbeState.FILE_ABSENT, 0L,
                        DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY, false));
        assertThrows(IllegalArgumentException.class, () -> PlayerDatProbeEvaluation.evaluate(
                PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, -1L,
                DatProbeContext.STARTUP_OR_PHASE1, false));
    }

    @Test
    void gatewayProbeEvidenceDiscipline() {
        GatewayDiskProbeEvidence absent = GatewayDiskProbeEvidence.absentProved("world/" + SHA + ".png");
        assertEquals(GatewayDiskProbeState.ABSENT_PROVED, absent.state());
        assertTrue(absent.state().allowsNewPutPrecondition());
        assertTrue(absent.state().isAbsentProved());

        GatewayDiskProbeEvidence unreadable =
                GatewayDiskProbeEvidence.unreadableUnknown("draft/d1/" + SHA + ".png");
        assertTrue(unreadable.isClass0Halt());
        assertTrue(unreadable.state().requiresClass0Halt());

        GatewayDiskProbeEvidence world = GatewayDiskProbeEvidence.presentVerifiedWorld(
                "world/" + SHA + ".png", 12_345L, SHA, 192, 32);
        assertTrue(world.state().allowsReuseOrChargeVerification());

        GatewayDiskProbeEvidence draft = GatewayDiskProbeEvidence.presentVerifiedDraft(
                "draft/d1/" + SHA + ".png", 999L, SHA, 96, 16, UUID1, 100L, 200L);
        assertEquals(UUID1, draft.metaOwnerUuid());

        // Verified facts must be complete and strip-shaped.
        assertThrows(IllegalArgumentException.class, () -> GatewayDiskProbeEvidence.presentVerifiedWorld(
                "world/x.png", 10L, SHA, 32, 32));
        assertThrows(IllegalArgumentException.class, () -> GatewayDiskProbeEvidence.presentVerifiedWorld(
                "world/x.png", 65_537L, SHA, 96, 16));
        assertThrows(IllegalArgumentException.class, () -> GatewayDiskProbeEvidence.presentVerifiedWorld(
                "world/x.png", 10L, "not-hex", 96, 16));
        // Absent/unknown must not smuggle file facts.
        assertThrows(IllegalArgumentException.class, () -> new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.ABSENT_PROVED, "world/x.png", 5L, SHA, 96, 16, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.UNREADABLE_UNKNOWN, "world/x.png", 0L, null, 0, 0, UUID1, null, null));
        // Draft meta is all-or-none.
        assertThrows(IllegalArgumentException.class, () -> new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.PRESENT_VERIFIED, "draft/d1/x.png", 10L, SHA, 96, 16, UUID1, null, null));
        assertEquals(4, GatewayDiskProbeState.values().length);
    }

    @Test
    void haltCodeTableAndPriority() {
        assertEquals(11, HaltCode.values().length);
        for (HaltCode code : HaltCode.values()) {
            assertEquals(code, HaltCode.fromHaltCode(code.haltCode()), code.name());
        }
        assertThrows(IllegalArgumentException.class, () -> HaltCode.fromHaltCode("HALT-NOPE"));
        assertEquals("HALT-DB-OR-PRAGMA-UNREADABLE", HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode());
        assertEquals("Step 0", HaltCode.DB_OR_PRAGMA_UNREADABLE.step());
        assertEquals("GATE_INNER_HALT_RESIDUAL", HaltCode.RESIDUAL_UNFINISHED.innerGateCode());
        assertEquals("GATE_OUTER_HALT_RESIDUAL", HaltCode.RESIDUAL_UNFINISHED.outerGateCode());
        assertEquals("GATE_OUTER_EXTERNAL_MISMATCH", HaltCode.PREMATURE_EXTERNAL_ADVANCE.outerGateCode());
        assertEquals("GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED",
                HaltCode.OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED.outerGateCode());
        assertEquals(null, HaltCode.NORMAL_START.innerGateCode());
        // Fixed ascending priority: Step 0 before 1a before 1b before 2a/2b before Step 3.
        assertTrue(HaltCode.DB_OR_PRAGMA_UNREADABLE.priority() < HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH.priority());
        assertTrue(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH.priority() < HaltCode.LOCAL_DB_DIGEST_MISMATCH.priority());
        assertTrue(HaltCode.LOCAL_AHEAD.priority() < HaltCode.EXTERNAL_AHEAD.priority());
        assertTrue(HaltCode.EXTERNAL_AHEAD.priority() < HaltCode.RESIDUAL_UNFINISHED.priority());
        assertTrue(HaltCode.RESIDUAL_UNFINISHED.priority() < HaltCode.INDEPENDENT_SOURCE_UNAVAILABLE.priority());
    }

    @Test
    void startupReportThreeFrameInvariants() {
        StartupClassificationReport normal = StartupClassificationReport.normalStart();
        assertTrue(normal.isNormalStart());
        assertEquals(StartupClassificationReport.StartupAction.PROCEED_TO_WRITER_PROMOTION, normal.action());
        assertThrows(IllegalArgumentException.class, () -> new StartupClassificationReport(
                HaltCode.NORMAL_START, List.of("HALT-LOCAL-AHEAD"), List.of(), List.of()));

        StartupClassificationReport halt = StartupClassificationReport.halt(
                HaltCode.EXTERNAL_AHEAD,
                List.of("HALT-EXTERNAL-AHEAD", "HALT-EXTERNAL-AHEAD"),
                List.of("UNOBSERVABLE_DUE_TO_PREREQUISITE_FAILURE(Step 4)"));
        assertEquals(1, halt.observedReasons().size());
        assertEquals(StartupClassificationReport.StartupAction.HALT_AND_INSPECT_READONLY, halt.action());
        assertTrue(halt.isHaltAndInspectReadonly());
        assertEquals("GATE_INNER_ANCHOR_STATE_3", halt.innerGateCode());
        assertEquals("GATE_OUTER_ANCHOR_STATE_3", halt.outerGateCode());

        assertThrows(IllegalArgumentException.class, () -> StartupClassificationReport.halt(
                HaltCode.LOCAL_AHEAD, List.of("SOME_OTHER_REASON"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> StartupClassificationReport.halt(
                HaltCode.LOCAL_AHEAD, List.of("HALT-LOCAL-AHEAD", " "), List.of()));
    }

    @Test
    void boundaryAndGateEnumsMatchDdl() {
        assertEquals(6, BoundaryPhase.values().length);
        assertEquals(BoundaryPhase.PRE_BOUNDARY, BoundaryPhase.fromWireName("PRE_BOUNDARY"));
        assertThrows(IllegalArgumentException.class, () -> BoundaryPhase.fromWireName("BEGIN"));
        assertTrue(BoundaryPhase.PRE_BOUNDARY.isTwoPhase());
        assertEquals(false, BoundaryPhase.LOCAL_COMMIT.isTwoPhase());

        assertEquals(13, BoundaryDomain.values().length);
        assertEquals(BoundaryDomain.BREAK_SCRIPT, BoundaryDomain.fromWireName("BREAK_SCRIPT"));
        assertEquals(false, BoundaryDomain.BREAK_SCRIPT.allowsLocalCommit());
        assertEquals(false, BoundaryDomain.DROP.allowsLocalCommit());
        assertEquals(true, BoundaryDomain.DRAFT_LIFECYCLE.allowsLocalCommit());
        assertEquals(true, BoundaryDomain.QUOTE_ORDER.allowsLocalCommit());
        assertEquals(true, BoundaryDomain.DEF_LIFECYCLE.allowsLocalCommit());
        assertEquals(true, BoundaryDomain.FENCE_GC.allowsLocalCommit());
        assertEquals(false, BoundaryDomain.WORLD_PHYSICAL.allowsLocalCommit());

        assertEquals(7, BoundaryStep.values().length);
        for (int i = 1; i <= 7; i++) {
            assertEquals(i, BoundaryStep.fromStepNumber(i).stepNumber());
        }
        assertThrows(IllegalArgumentException.class, () -> BoundaryStep.fromStepNumber(8));

        assertEquals(GateState.HALTED, GateState.highestPriority(GateState.DRAINING, GateState.HALTED));
        assertEquals(GateState.DRAINING, GateState.highestPriority(GateState.OPEN, GateState.DRAINING));
        assertEquals(GateState.OPEN, GateState.highestPriority(GateState.OPEN, GateState.OPEN));

        assertEquals(4, SubscriberSyncState.values().length);
        assertEquals(true, SubscriberSyncState.ACTIVE.allowsNormalDeltas());
        assertEquals(false, SubscriberSyncState.AWAITING_RECOVERY_ACK.allowsNormalDeltas());
        assertEquals(true, SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE.isSuspended());
    }

    @Test
    void lineageEncodingAndGenesisFingerprint() throws Exception {
        String expectedGenesis = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("fugu_blocks:asset_gen_v1:genesis|" + UUID1).getBytes(StandardCharsets.UTF_8)));
        assertEquals(expectedGenesis, PlayerAssetLineage.genesisFingerprint(UUID1));
        assertEquals(64, PlayerAssetLineage.genesisFingerprint(UUID1).length());
        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.genesisFingerprint("not-a-uuid"));

        String encoded = PlayerAssetLineage.encodeAssetGenV1(3L, 2L, SHA);
        assertEquals("v1|3|2|" + SHA, encoded);
        assertEquals(new PlayerAssetLineage.AssetGenV1(3L, 2L, SHA), PlayerAssetLineage.parseAssetGenV1(encoded));

        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.parseAssetGenV1("v1|01|0|" + SHA));
        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.parseAssetGenV1("v2|1|0|" + SHA));
        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.parseAssetGenV1("v1|1|1|" + SHA));
        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.encodeAssetGenV1(0L, 0L, SHA));
        assertThrows(IllegalArgumentException.class,
                () -> PlayerAssetLineage.encodeAssetGenV1(1L, 0L, "A".repeat(64)));
    }
}
