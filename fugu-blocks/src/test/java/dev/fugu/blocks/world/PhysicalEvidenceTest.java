package dev.fugu.blocks.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.CustomBlockSummary;
import dev.fugu.api.blocks.LookupStatus;
import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.api.blocks.TransferAction;
import dev.fugu.api.blocks.TransferQuery;
import dev.fugu.blocks.compat.CoexistenceGate;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.ProtectionDecision;
import dev.fugu.blocks.compat.ProtectionQuery;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.BlockVisibility;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Evidence families (sealed separation, contract I/II, timing kinds), the immutable
 * CustomBlockService snapshot projection, and the pure LOW/coexistence listener support.
 */
class PhysicalEvidenceTest {

    private static final String ACTOR = "123e4567-e89b-42d3-a456-426614174000";
    private static final String WORLD = "223e4567-e89b-42d3-a456-426614174000";
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String SHA_C = "c".repeat(64);

    private static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    private static NoEventWithdrawalEvidence withdrawal(boolean all) {
        return new NoEventWithdrawalEvidence(9L, "tok-1", all, all, all, all, SHA_B,
                MonotonicOrder.of(9L, 900L, 1L));
    }

    @Test
    void timingTuplesEnforceMonotonicOrderAndWithdrawalCompleteness() {
        assertTrue(eventTiming().isValid());
        // Post-event observation must be at least one tick after MONITOR.
        assertThrows(IllegalArgumentException.class, () -> new EventFlowTimingTuple(
                10L, 11L, 1_000L, 11L, 1L, 1_100L, 1_200L, MonotonicOrder.of(11L, 1_100L, 1L)));
        // Disk read-back must not precede save-barrier completion.
        assertThrows(IllegalArgumentException.class, () -> new EventFlowTimingTuple(
                10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_050L, MonotonicOrder.of(12L, 1_050L, 1L)));

        assertTrue(withdrawal(true).isValid());
        assertEquals(4, withdrawal(true).sealedPointCount());
        NoEventWithdrawalEvidence incomplete = new NoEventWithdrawalEvidence(
                9L, "tok-1", true, true, true, false, SHA_B, MonotonicOrder.of(9L, 900L, 1L));
        assertFalse(incomplete.isValid(), "one missing sealed point blocks ABORTED closure");
        assertEquals(3, incomplete.sealedPointCount());
        assertThrows(IllegalStateException.class, incomplete::validate);
    }

    @Test
    void playerEvidenceContractSeparationAndJson() {
        WorldCell cell = new WorldCell(WORLD, 1, 64, 1);
        PlayerPhysicalEvidence success = new PlayerPhysicalEvidence("PLACE", ACTOR, 1L, 0,
                SHA_B, SHA_C, List.of(cell), eventTiming(), "dat-proof",
                List.of(RegionMcaProof.successAfterImage(0, 0, 7L, "intent-1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, MonotonicOrder.of(12L, 1_200L, 1L));
        assertTrue(success.isValid());
        assertEquals("PLAYER_PHYSICAL", success.evidenceKind());
        assertTrue(success.toJson().contains("\"evidenceKind\":\"PLAYER_PHYSICAL\""));
        assertEquals(64, success.sha256().length());
        // A success can never be dressed in withdrawal timing.
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "PLACE", ACTOR, 1L, 0, SHA_B, SHA_C, List.of(cell), withdrawal(true), "dat-proof",
                List.of(RegionMcaProof.successAfterImage(0, 0, 7L, "intent-1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, MonotonicOrder.of(12L, 1_200L, 1L)));
        // Contract-II evidence cannot carry success region proofs.
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "PLACE", ACTOR, 1L, 0, SHA_B, SHA_C, List.of(cell), eventTiming(), "dat-proof",
                List.of(RegionMcaProof.successAfterImage(0, 0, 7L, "intent-1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE, MonotonicOrder.of(12L, 1_200L, 1L)));
        // PLACE requires slot digests and the .dat proof.
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "PLACE", ACTOR, 1L, null, SHA_B, SHA_C, List.of(cell), eventTiming(), "dat-proof",
                List.of(RegionMcaProof.successAfterImage(0, 0, 7L, "intent-1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, MonotonicOrder.of(12L, 1_200L, 1L)));
    }

    @Test
    void unmannedPistonEvidenceHasNoActorFields() {
        WorldCell from = new WorldCell(WORLD, 1, 64, 1);
        WorldCell to = new WorldCell(WORLD, 2, 64, 1);
        UnmannedPistonEvidence evidence = new UnmannedPistonEvidence(
                WORLD, 0, 64, 1, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 3L, "phys:i1",
                List.of(from), List.of(to), eventTiming(),
                List.of(RegionMcaProof.successAfterImage(0, 0, 4L, "i1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, MonotonicOrder.of(12L, 1_200L, 3L));
        assertEquals("UNMANNED_PISTON", evidence.evidenceKind());
        assertFalse(evidence.toJson().contains("\"actorUuid\""),
                "unmanned evidence must never forge a player identity");
        assertThrows(IllegalArgumentException.class, () -> new UnmannedPistonEvidence(
                WORLD, 0, 64, 1, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 0L, "phys:i1",
                List.of(from), List.of(to), eventTiming(),
                List.of(RegionMcaProof.successAfterImage(0, 0, 4L, "i1", "minecraft:stone",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, MonotonicOrder.of(12L, 1_200L, 3L)));
    }

    @Test
    void tombstoneAndPulseEvidenceInvariants() {
        WorldCell cell = new WorldCell(WORLD, 1, 64, 1);
        assertThrows(IllegalArgumentException.class, () ->
                new TombstoneStoneEvidence.PreExecutionProof(
                        "minecraft:stone", "minecraft:stone", 1L, "TOMBSTONE_PENDING", 1));
        assertThrows(IllegalArgumentException.class, () ->
                new TombstoneStoneEvidence.PostExecutionProof("minecraft:dirt", 1L, true, true));
        TombstoneStoneEvidence tomb = new TombstoneStoneEvidence(
                "def1", 1L, "DELETED_TOMBSTONE",
                TombstoneStoneEvidence.DeleteAuditActorKind.CREATOR, "del-1", cell, "pl-1", 1L,
                new TombstoneStoneEvidence.PreExecutionProof(
                        "minecraft:stone", "minecraft:stone", 2L, "TOMBSTONE_PENDING", 0),
                new TombstoneStoneEvidence.PostExecutionProof("minecraft:stone", 3L, true, true),
                MonotonicOrder.of(5L, 500L, 1L));
        assertTrue(tomb.isValid());
        assertTrue(tomb.toJson().contains("TOMBSTONE_STONE"));

        PulsePhysicalEvidence start = new PulsePhysicalEvidence(
                PulsePhysicalEvidence.Phase.START_LIVE, "pulse-1", 1L, "pl-1", 1L, "def1", cell,
                "minecraft:stone", "minecraft:redstone_block", "pre", "post", false, 0L,
                MonotonicOrder.of(5L, 500L, 1L));
        assertFalse(start.closesCellOnSuccess());
        assertFalse(start.promotesWorldDigest());
        PulsePhysicalEvidence restore = new PulsePhysicalEvidence(
                PulsePhysicalEvidence.Phase.RESTORE_MCA, "pulse-1", 1L, "pl-1", 1L, "def1", cell,
                "minecraft:stone", "minecraft:redstone_block", "pre", "post", true, 9L,
                MonotonicOrder.of(6L, 600L, 9L));
        assertTrue(restore.closesCellOnSuccess());
        assertThrows(IllegalArgumentException.class, () -> new PulsePhysicalEvidence(
                PulsePhysicalEvidence.Phase.RESTORE_MCA, "pulse-1", 1L, "pl-1", 1L, "def1", cell,
                "minecraft:stone", "minecraft:redstone_block", "pre", "post", false, 9L,
                MonotonicOrder.of(6L, 600L, 9L)));
    }

    @Test
    void timingHighestAfterMonitorAndPlayerOrderAndHandSlotInvariants() {
        // P-2 #7: HIGHEST must not be observed after MONITOR.
        assertThrows(IllegalArgumentException.class, () -> new EventFlowTimingTuple(
                12L, 11L, 1_000L, 13L, 1L, 1_100L, 1_200L, MonotonicOrder.of(13L, 1_200L, 1L)));
        // Equal HIGHEST/MONITOR ticks are legal.
        assertTrue(new EventFlowTimingTuple(
                11L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L)).isValid());

        WorldCell cell = new WorldCell(WORLD, 1, 64, 1);
        EventFlowTimingTuple timing = eventTiming();
        var proof = RegionMcaProof.successAfterImage(0, 0, 7L, "intent-1", "minecraft:air",
                RegionMcaProof.ObservedProof.allMatchedForTest());
        // P-2 #7: outer order must equal timing.order on all three axes.
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, 1, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                MonotonicOrder.of(13L, 1_200L, 1L)));
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, 1, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                MonotonicOrder.of(12L, 9_999L, 1L)));
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, 1, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                MonotonicOrder.of(12L, 1_200L, 9L)));
        // P-2 #13: BREAK also requires the used tool slot, in hotbar range 0..8.
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, null, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order()));
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, 9, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order()));
        assertThrows(IllegalArgumentException.class, () -> new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, -1, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order()));
        assertTrue(new PlayerPhysicalEvidence(
                "BREAK", ACTOR, 1L, 8, null, null, List.of(cell), timing, null,
                List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order()).isValid());
        // P-2 #6 (evidence side): RESTORE_MCA needs a fresh mirror generation >= 1.
        assertThrows(IllegalArgumentException.class, () -> new PulsePhysicalEvidence(
                PulsePhysicalEvidence.Phase.RESTORE_MCA, "pulse-1", 1L, "pl-1", 1L, "def1", cell,
                "minecraft:stone", "minecraft:redstone_block", "pre", "post", true, 0L,
                MonotonicOrder.of(6L, 600L, 9L)));
    }

    @Test
    void snapshotCatalogConsistencyAndMonotonicPublish() {
        CustomBlockSummary pub = summary("def-pub", BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, 300L);
        CustomBlockSummary priv = summary("def-priv", BlockVisibility.PRIVATE,
                BlockLifecycleState.ACTIVE, 400L);
        Map<String, CustomBlockSummary> defs = Map.of(pub.blockDefId(), pub, priv.blockDefId(), priv);
        // P-2 #12: a supplied catalog missing the PUBLIC+ACTIVE entry is rejected.
        assertThrows(IllegalArgumentException.class, () ->
                new ImmutableCustomBlockService.Snapshot(true, 1L, defs, Map.of(), List.of()));
        // Map key / summary id mismatch is rejected too.
        assertThrows(IllegalArgumentException.class, () ->
                new ImmutableCustomBlockService.Snapshot(true, 1L,
                        Map.of("def-wrong", pub), Map.of(), List.of()));

        ImmutableCustomBlockService service = new ImmutableCustomBlockService();
        // Uninitialized snapshots can never be published.
        assertThrows(IllegalArgumentException.class,
                () -> service.publish(ImmutableCustomBlockService.Snapshot.uninitialized()));
        service.publish(ImmutableCustomBlockService.Snapshot.proved(2L, defs, Map.of()));
        assertEquals(2L, service.currentSnapshot().anchorSeq());
        // Rollback to an older anchorSeq is rejected and leaves the snapshot untouched.
        assertThrows(IllegalArgumentException.class, () ->
                service.publish(ImmutableCustomBlockService.Snapshot.proved(1L, defs, Map.of())));
        assertEquals(2L, service.currentSnapshot().anchorSeq());
        // A different projection at the same anchorSeq is rejected.
        assertThrows(IllegalArgumentException.class, () ->
                service.publish(ImmutableCustomBlockService.Snapshot.proved(
                        2L, Map.of(pub.blockDefId(), pub), Map.of())));
        assertEquals(2L, service.currentSnapshot().anchorSeq());
        // Re-publishing the identical projection is idempotent; advancing works.
        service.publish(ImmutableCustomBlockService.Snapshot.proved(2L, defs, Map.of()));
        service.publish(ImmutableCustomBlockService.Snapshot.proved(3L, defs, Map.of()));
        assertEquals(3L, service.currentSnapshot().anchorSeq());
    }

    // ------------------------------------------------------------ snapshot service

    private static BlockPhysicsSpec physics() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    private static CustomBlockSummary summary(
            String id, BlockVisibility visibility, BlockLifecycleState lifecycle, long updated) {
        return new CustomBlockSummary(id, "Name-" + id, ACTOR, SHA_A, "minecraft:stone",
                BlockResolution.R16, physics(), visibility, lifecycle, 1L, 20_000L, 100L, updated);
    }

    @Test
    void immutableSnapshotServiceLookupCatalogAndMapSpiNoop() {
        ImmutableCustomBlockService uninitialized = new ImmutableCustomBlockService();
        // Cache absence before any proved snapshot is UNLOADED, never a guessed NOT_FOUND.
        assertEquals(LookupStatus.UNLOADED, uninitialized.lookupByBlockDefId("def1").status());
        assertThrows(IllegalStateException.class, () -> uninitialized.listPublicCatalogPage(0, 24));
        assertFalse(uninitialized.isMapQuerySpiRegistered());

        CustomBlockSummary pubNew = summary("def-pub-new", BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, 300L);
        CustomBlockSummary pubOld = summary("aaa-pub-old", BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, 200L);
        CustomBlockSummary priv = summary("def-priv", BlockVisibility.PRIVATE,
                BlockLifecycleState.ACTIVE, 400L);
        CustomBlockSummary tomb = summary("def-tomb", BlockVisibility.PUBLIC,
                BlockLifecycleState.DELETED_TOMBSTONE, 500L);
        Map<String, CustomBlockSummary> defs = Map.of(
                pubNew.blockDefId(), pubNew, pubOld.blockDefId(), pubOld,
                priv.blockDefId(), priv, tomb.blockDefId(), tomb);

        PlacedBlockSnapshot placedSnap = new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 0, 5L, 1, 64, 1, "def-pub-new", 1L,
                "minecraft:stone", 0);
        var entry = new ImmutableCustomBlockService.PlacedEntry(placedSnap, "pl-1", 1L, "ACTIVE");
        PlacedBlockSnapshot tombSnap = new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 0, 5L, 2, 64, 2, "def-tomb", 1L,
                "minecraft:stone", 0);
        var tombEntry = new ImmutableCustomBlockService.PlacedEntry(
                tombSnap, "pl-2", 1L, "TOMBSTONE_PENDING");

        ImmutableCustomBlockService service = new ImmutableCustomBlockService(
                ImmutableCustomBlockService.Snapshot.proved(1L, defs, Map.of(
                        ImmutableCustomBlockService.PlacedKey.of(placedSnap), entry,
                        ImmutableCustomBlockService.PlacedKey.of(tombSnap), tombEntry)));

        assertEquals(LookupStatus.FOUND, service.lookupByBlockDefId("def-priv").status());
        assertEquals(LookupStatus.NOT_FOUND, service.lookupByBlockDefId("def-missing").status());
        // Public catalog: PUBLIC+ACTIVE only, (updated DESC, id ASC) — priv/tombstone excluded.
        var page = service.listPublicCatalogPage(0, 24);
        assertEquals(2, page.size());
        assertEquals("def-pub-new", page.get(0).blockDefId());
        assertEquals("aaa-pub-old", page.get(1).blockDefId());
        assertThrows(IllegalArgumentException.class, () -> service.listPublicCatalogPage(0, 25));
        assertThrows(IllegalArgumentException.class, () -> service.listPublicCatalogPage(-1, 1));

        assertEquals(LookupStatus.FOUND, service.lookupPlacedBlock(placedSnap).status());
        // Twelve-field drift (revision here) is fail-closed UNKNOWN, never a stale FOUND.
        PlacedBlockSnapshot drifted = new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 0, 5L, 1, 64, 1, "def-pub-new", 2L,
                "minecraft:stone", 0);
        assertEquals(LookupStatus.UNKNOWN, service.lookupPlacedBlock(drifted).status());
        assertEquals(LookupStatus.DELETED_TOMBSTONE, service.lookupPlacedBlock(tombSnap).status());

        // Advisory transfer: always recheck-at-commit; tombstone summary is rejected fail-closed.
        var eligible = service.evaluateTransferEligibility(new TransferQuery(
                "def-pub-new", 1L, ACTOR, "123e4567-e89b-42d3-a456-426614174001", "order-1",
                TransferAction.BUY));
        assertTrue(eligible.advisoryAllowed());
        assertTrue(eligible.recheckRequiredAtCommit());
        var rejected = service.evaluateTransferEligibility(new TransferQuery(
                "def-tomb", 1L, ACTOR, null, null, TransferAction.BUY));
        assertFalse(rejected.advisoryAllowed());
        assertTrue(rejected.recheckRequiredAtCommit());
    }

    // ------------------------------------------------------------ protection support

    @Test
    void worldProtectionLowPreProtectionAndPluginEnableSecondaryWatch() {
        ProtectionQuery query = new ProtectionQuery("world", 1, 64, 1);
        var deny = new WorldProtectionListenerSupport(q -> ProtectionDecision.DENY);
        assertEquals(ProtectionDecision.DENY, deny.evaluateLowPreProtection(query));
        assertTrue(deny.isLowPreProtectionRequired(query));
        assertTrue(deny.shouldCancelBeforeReservation(query));

        var unknown = new WorldProtectionListenerSupport(q -> ProtectionDecision.UNKNOWN);
        assertTrue(unknown.isLowPreProtectionRequired(query), "UNKNOWN is fail-closed like DENY");

        var allow = new WorldProtectionListenerSupport(q -> ProtectionDecision.ALLOW);
        assertFalse(allow.isLowPreProtectionRequired(query));

        var throwingProbe = new WorldProtectionListenerSupport(q -> {
            throw new RuntimeException("adapter broken");
        });
        assertEquals(ProtectionDecision.UNKNOWN, throwingProbe.evaluateLowPreProtection(query));
        assertTrue(throwingProbe.isLowPreProtectionRequired(query));

        var noProbe = WorldProtectionListenerSupport.withoutSignShopProbe();
        assertFalse(noProbe.isLowPreProtectionRequired(query),
                "no sign-shop adapter loaded: no LOW pre-protection owed");

        // Startup rank-4: normally-enabled copresence denies; installed-invalid is rank 3.
        Map<String, OptionalPluginPresence> clean = Map.of(
                "FuguSignShop", OptionalPluginPresence.NOT_INSTALLED,
                "FuguEnchantBridge", OptionalPluginPresence.NOT_INSTALLED,
                "FuguCombat", OptionalPluginPresence.NOT_INSTALLED);
        WorldProtectionListenerSupport support = new WorldProtectionListenerSupport(null);
        assertFalse(support.checkInternalCoexistence(clean).stop());
        assertFalse(support.isCoexistenceStopped());

        // PluginEnable secondary watch: a late-enabled denied plugin latches the stop.
        Map<String, OptionalPluginPresence> lateEnable = Map.of(
                "FuguSignShop", OptionalPluginPresence.NOT_INSTALLED,
                "FuguEnchantBridge", OptionalPluginPresence.NOT_INSTALLED,
                "FuguCombat", OptionalPluginPresence.INSTALLED_ENABLED);
        var late = support.onPluginEnabled("FuguCombat", lateEnable);
        assertTrue(late.stop());
        assertEquals("GATE_INNER_COEXIST_DENY", late.gateCode());
        assertEquals(CoexistenceGate.Decision.DENY_COPRESENCE, late.decision());
        assertTrue(support.isCoexistenceStopped());
        assertTrue(support.isLowPreProtectionRequired(query),
                "latched coexistence stop cancels everything before reservation");
        // Already latched: even an unrelated later enable reports the stop back.
        assertTrue(support.onPluginEnabled("SomeOtherPlugin", clean).stop());

        // Installed-invalid is DEPENDENCY_INVALID (rank 3), never conflated with absence.
        WorldProtectionListenerSupport support2 = new WorldProtectionListenerSupport(null);
        Map<String, OptionalPluginPresence> invalid = Map.of(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_INVALID,
                "FuguEnchantBridge", OptionalPluginPresence.NOT_INSTALLED,
                "FuguCombat", OptionalPluginPresence.NOT_INSTALLED);
        var invalidStop = support2.onPluginEnabled("FuguSignShop", invalid);
        assertTrue(invalidStop.stop());
        assertEquals("GATE_INNER_DEPENDENCY_INVALID", invalidStop.gateCode());
    }
}
