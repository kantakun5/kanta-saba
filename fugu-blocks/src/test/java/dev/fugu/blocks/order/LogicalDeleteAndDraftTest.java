package dev.fugu.blocks.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Logical-delete six-condition exclusion + draft lifecycle/target-set
 * (design 3.4/5.1): unresolved break-scripts and foreign fences block;
 * a clean delete tombstones in one TX with actor/boundary persisted and
 * ACTIVE placements bulk-flipped to TOMBSTONE_PENDING; draft target sets
 * freeze before DELETE and release only on proved whole-set absence.
 */
class LogicalDeleteAndDraftTest {
    @TempDir
    Path tempDir;

    private static final ScriptPolicyPort SCRIPT_POLICY =
            dev.fugu.blocks.plugin.FuguBlocksRuntime.scriptPolicyPort(
                    new dev.fugu.blocks.vm.BlockScriptPolicyValidator());

    private static String queryString(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void insertPlaced(
            Connection c, String defId, String placementId, int x, String cellState) throws SQLException {
        BlocksDbTestSupport.exec(c,
                "INSERT INTO placed_blocks(world_uuid, x, y, z, world_key, chunk_x, chunk_z,"
                        + " placement_id, placement_gen, block_def_id, def_revision, host_material_key,"
                        + " expected_block_data, state_index, placer_uuid, cell_state, placed_epoch_sec)"
                        + " VALUES (?, ?, 64, ?, 'world', 0, 0, ?, 1, ?, 1, 'minecraft:stone', '{}', 0,"
                        + " ?, ?, 100)",
                BlocksDbTestSupport.WORLD1, x, x + 10, placementId, defId,
                BlocksDbTestSupport.UUID1, cellState);
    }

    private static void insertDraftAsset(Connection c, String draftId, String sha) throws SQLException {
        BlocksDbTestSupport.exec(c,
                "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                        + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                        + " VALUES (?, ?, 10, 999999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                draftId, sha);
    }

    // ------------------------------------------------------------ logical delete

    @Test
    void creatorDeleteTombstonesAndFlipsActivePlacements() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 3L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            insertPlaced(c, "def1", "p1", 1, "ACTIVE");
            insertPlaced(c, "def1", "p2", 2, "ACTIVE");
            insertPlaced(c, "def1", "p3", 3, "QUARANTINED");

            BlockLogicalDeleteService svc = new BlockLogicalDeleteService();
            BlockLogicalDeleteService.DeleteResult result = db.inImmediateTransaction(conn ->
                    svc.delete(conn, new BlockLogicalDeleteService.DeleteCommand(
                            "def1", "del-op-1", "del:def1:0:a1", "fence-del-1",
                            BlockLogicalDeleteService.ActorKind.CREATOR,
                            BlocksDbTestSupport.UUID1, 0L, 0L, 5000L, false)));
            assertTrue(result.deleted());
            assertTrue(result.check().allowed());
            assertEquals(1L, result.revisionAfter());
            assertEquals(2L, result.tombstonePendingCount());
            assertEquals("DELETED_TOMBSTONE",
                    queryString(c, "SELECT lifecycle_state FROM block_defs WHERE block_def_id = 'def1'"));
            assertEquals("CREATOR",
                    queryString(c, "SELECT deleted_actor_kind FROM block_defs WHERE block_def_id = 'def1'"));
            assertEquals("del:def1:0:a1",
                    queryString(c, "SELECT deleted_boundary_id FROM block_defs WHERE block_def_id = 'def1'"));
            assertEquals(2L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM placed_blocks WHERE block_def_id = 'def1'"
                            + " AND cell_state = 'TOMBSTONE_PENDING'"));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM placed_blocks WHERE block_def_id = 'def1'"
                            + " AND cell_state = 'QUARANTINED'"), "QUARANTINED rows are never overwritten");
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-del-1'"));
        }
    }

    @Test
    void unresolvedBreakScriptBlocksDeleteAbortedTerminal() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertIntent(c, "i1", "b1", "BREAK");
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO drop_ledger VALUES ('i1', NULL, 'p1', 1, 'def1', '{}', 'SKIP')");
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO break_script_audit VALUES"
                            + " ('i1', 'brk-close:p1:1:a1', 'p1', 1, 'def1', 1, 'ACTIVE', ?, 0, 0, 0, ?, 'tok',"
                            + " 'OBSERVED', 'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY', 'r', 100)",
                    BlocksDbTestSupport.WORLD1, BlocksDbTestSupport.UUID1);

            BlockLogicalDeleteService svc = new BlockLogicalDeleteService();
            BlockLogicalDeleteService.DeleteResult result = db.inImmediateTransaction(conn ->
                    svc.delete(conn, new BlockLogicalDeleteService.DeleteCommand(
                            "def1", "del-op-1", "del:def1:0:a1", "fence-del-1",
                            BlockLogicalDeleteService.ActorKind.CREATOR,
                            BlocksDbTestSupport.UUID1, 0L, 0L, 5000L, false)));
            assertFalse(result.deleted());
            assertFalse(result.check().condition5NoUnresolvedBreakScripts());
            assertEquals("ACTIVE",
                    queryString(c, "SELECT lifecycle_state FROM block_defs WHERE block_def_id = 'def1'"));
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-del-1'"),
                    "aborted attempt terminates its own fence awaiting-anchor");
        }
    }

    @Test
    void foreignFenceAndWrongCreatorAndAdminPaths() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            ShortFenceGate.acquireShortTerm(c, "foreign-fence", "def:def1", "WORLD_PHYSICAL", "w1", null,
                    "phys:i1:a1", 0L);
            BlockLogicalDeleteService svc = new BlockLogicalDeleteService();
            OrderRejectedException held = assertThrows(OrderRejectedException.class, () ->
                    db.inImmediateTransaction(conn -> svc.delete(conn,
                            new BlockLogicalDeleteService.DeleteCommand(
                                    "def1", "del-op-1", "del:def1:0:a1", "fence-del-1",
                                    BlockLogicalDeleteService.ActorKind.CREATOR,
                                    BlocksDbTestSupport.UUID1, 0L, 0L, 5000L, false))));
            assertEquals(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, held.errorCode());
            assertEquals("DEF_FENCE_HELD", held.detail());
            assertEquals("ACTIVE",
                    queryString(c, "SELECT lifecycle_state FROM block_defs WHERE block_def_id = 'def1'"));

            // Wrong creator is FORBIDDEN before any fence work (fresh def).
            BlocksDbTestSupport.insertBlockDef(c, "def2");
            OrderRejectedException forbidden = assertThrows(OrderRejectedException.class, () ->
                    svc.delete(c, new BlockLogicalDeleteService.DeleteCommand(
                            "def2", "del-op-2", "del:def2:0:a1", "fence-del-2",
                            BlockLogicalDeleteService.ActorKind.CREATOR,
                            BlocksDbTestSupport.UUID2, 0L, 0L, 5000L, false)));
            assertEquals(CustomBlockErrorCode.FORBIDDEN, forbidden.errorCode());

            // Admin tombstone without --expected-rev, actor not the creator.
            BlockLogicalDeleteService.DeleteResult admin = db.inImmediateTransaction(conn ->
                    svc.delete(conn, new BlockLogicalDeleteService.DeleteCommand(
                            "def2", "del-op-3", "del:def2:0:a9", "fence-del-3",
                            BlockLogicalDeleteService.ActorKind.ADMIN,
                            BlocksDbTestSupport.UUID2, null, 0L, 5000L, false)));
            assertTrue(admin.deleted());
            assertEquals("ADMIN",
                    queryString(c, "SELECT deleted_actor_kind FROM block_defs WHERE block_def_id = 'def2'"));
            assertEquals("del:def2:0:a9",
                    queryString(c, "SELECT deleted_boundary_id FROM block_defs WHERE block_def_id = 'def2'"));
        }
    }

    // --------------------------------------------------------------------- drafts

    @Test
    void draftLimitsRateLimitAndGenerationCas() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            DraftLifecycleService.DraftRow d1 = drafts.createDraft(c,
                    new DraftLifecycleService.CreateCommand("draft-1", BlocksDbTestSupport.UUID1,
                            "one", 16L, "{}", 100L));
            assertEquals(100L + 86_400L, d1.expiresEpochSec(), "absolute 24h TTL from creation");
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-2", BlocksDbTestSupport.UUID1, "two", 16L, "{}", 100L));
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-3", BlocksDbTestSupport.UUID1, "three", 16L, "{}", 100L));
            OrderRejectedException limit = assertThrows(OrderRejectedException.class, () ->
                    drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                            "draft-4", BlocksDbTestSupport.UUID1, "four", 16L, "{}", 100L)));
            assertEquals(CustomBlockErrorCode.DRAFT_LIMIT_EXCEEDED, limit.errorCode());

            DraftLifecycleService.GenerationSubmitResult submitted = drafts.submitGeneration(c,
                    new DraftLifecycleService.GenerationSubmitCommand(
                            "req-1", "draft-1", BlocksDbTestSupport.UUID1, "hash-1", 1000L, 100_000L));
            assertEquals(1L, submitted.processingGen());

            // 5,999 ms after the owner's last accepted generation: rejected.
            OrderRejectedException rate = assertThrows(OrderRejectedException.class, () ->
                    drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                            "req-2", "draft-2", BlocksDbTestSupport.UUID1, "hash-2", 1005L, 105_999L)));
            assertEquals(CustomBlockErrorCode.TRIGGER_BUDGET_EXCEEDED, rate.errorCode());
            // Exactly 6,000 ms: allowed (owner-wide, across drafts).
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-2", "draft-2", BlocksDbTestSupport.UUID1, "hash-2", 1006L, 106_000L));

            DraftLifecycleService.GenerationResultOutcome applied = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-1", "draft-1", BlocksDbTestSupport.UUID1, 1L,
                            BlocksDbTestSupport.SHA_D, "{\"faces\":[]}", 1100L));
            assertTrue(applied.applied());
            assertEquals("ready", applied.draft().status());
            assertEquals(BlocksDbTestSupport.SHA_D, applied.draft().currentSha256());
            assertEquals(null, applied.draft().activeRequestId());

            // Late duplicate result is stale-discarded and changes nothing.
            DraftLifecycleService.GenerationResultOutcome late = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-1", "draft-1", BlocksDbTestSupport.UUID1, 1L,
                            BlocksDbTestSupport.SHA_A, null, 1200L));
            assertTrue(late.stale());
            assertEquals(BlocksDbTestSupport.SHA_D, queryString(c,
                    "SELECT current_sha256 FROM block_drafts WHERE draft_id = 'draft-1'"));
        }
    }

    /**
     * P1-2: {@code applyGenerationResult} maintains {@code unique_sha_count}
     * from the stored draft assets (the dispatch port inserts the asset row
     * before applying): first stored asset -> 1, second -> 2; a stale
     * duplicate changes nothing, an apply with no stored assets leaves
     * the count at 0, and more than 32 stored assets clamp to 32 (the
     * schema CHECK bound) instead of failing.
     */
    @Test
    void applyGenerationResultMaintainsUniqueShaCount() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-1", BlocksDbTestSupport.UUID1, "one", 16L, "{}", 100L));
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-2", BlocksDbTestSupport.UUID1, "two", 16L, "{}", 100L));

            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-1", "draft-1", BlocksDbTestSupport.UUID1, "hash-1", 1000L, 100_000L));
            insertDraftAsset(c, "draft-1", BlocksDbTestSupport.SHA_A);
            DraftLifecycleService.GenerationResultOutcome first = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-1", "draft-1", BlocksDbTestSupport.UUID1, 1L,
                            BlocksDbTestSupport.SHA_A, "{\"faces\":[]}", 1100L));
            assertTrue(first.applied());
            assertEquals(1L, first.draft().uniqueShaCount());
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT unique_sha_count FROM block_drafts WHERE draft_id = 'draft-1'"));

            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-2", "draft-1", BlocksDbTestSupport.UUID1, "hash-2", 1106L, 106_000L));
            insertDraftAsset(c, "draft-1", BlocksDbTestSupport.SHA_B);
            DraftLifecycleService.GenerationResultOutcome second = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-2", "draft-1", BlocksDbTestSupport.UUID1, 2L,
                            BlocksDbTestSupport.SHA_B, "{\"faces\":[]}", 1200L));
            assertTrue(second.applied());
            assertEquals(2L, second.draft().uniqueShaCount(),
                    "two stored assets must seal unique_sha_count=2");
            assertEquals(2L, BlocksDbTestSupport.count(c,
                    "SELECT unique_sha_count FROM block_drafts WHERE draft_id = 'draft-1'"));

            // Stale duplicate result: discarded, count and current sha unchanged.
            DraftLifecycleService.GenerationResultOutcome stale = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-2", "draft-1", BlocksDbTestSupport.UUID1, 2L,
                            BlocksDbTestSupport.SHA_A, null, 1300L));
            assertTrue(stale.stale());
            assertEquals(2L, BlocksDbTestSupport.count(c,
                    "SELECT unique_sha_count FROM block_drafts WHERE draft_id = 'draft-1'"));
            assertEquals(BlocksDbTestSupport.SHA_B, queryString(c,
                    "SELECT current_sha256 FROM block_drafts WHERE draft_id = 'draft-1'"));

            // Apply with no stored assets at all: count stays a consistent 0.
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-3", "draft-2", BlocksDbTestSupport.UUID1, "hash-3", 3000L, 200_000L));
            DraftLifecycleService.GenerationResultOutcome noAssets = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-3", "draft-2", BlocksDbTestSupport.UUID1, 1L,
                            BlocksDbTestSupport.SHA_C, "{\"faces\":[]}", 3100L));
            assertTrue(noAssets.applied());
            assertEquals(0L, noAssets.draft().uniqueShaCount());
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT unique_sha_count FROM block_drafts WHERE draft_id = 'draft-2'"));

            // SubQ P2: more than 32 stored assets must clamp to the schema
            // CHECK bound (0..32) instead of violating it. draft-1 already
            // holds 2 stored assets; add 31 distinct ones (33 total), then
            // submit + apply again: it must succeed with unique_sha_count=32.
            for (int i = 100; i < 131; i++) {
                insertDraftAsset(c, "draft-1", String.format("%064d", i));
            }
            assertEquals(33L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(DISTINCT sha256) FROM draft_assets WHERE draft_id = 'draft-1'"
                            + " AND status = 'STORED' AND put_phase = 'FINISHED'"));
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-4", "draft-1", BlocksDbTestSupport.UUID1, "hash-4", 4000L, 300_000L));
            DraftLifecycleService.GenerationResultOutcome clamped = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-4", "draft-1", BlocksDbTestSupport.UUID1, 3L,
                            BlocksDbTestSupport.SHA_A, "{\"faces\":[]}", 4100L));
            assertTrue(clamped.applied(),
                    "apply with 33 stored assets must succeed (clamped), not roll back");
            assertEquals(32L, clamped.draft().uniqueShaCount(),
                    "unique_sha_count must clamp to the CHECK bound of 32");
            assertEquals(32L, BlocksDbTestSupport.count(c,
                    "SELECT unique_sha_count FROM block_drafts WHERE draft_id = 'draft-1'"));
        }
    }

    @Test
    void cancelGenerationLocalPreBoundaryThenStaleResult() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-1", BlocksDbTestSupport.UUID1, "one", 16L, "{}", 100L));
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-1", "draft-1", BlocksDbTestSupport.UUID1, "hash-1", 1000L, 100_000L));

            DraftLifecycleService.CancelGenerationResult cancelled = drafts.cancelGeneration(c,
                    new DraftLifecycleService.CancelGenerationCommand(
                            "draft-1", BlocksDbTestSupport.UUID1, "req-1", 1L,
                            "fence-cancel-1", "draft-cancel:req-1:a1", 0L, 1100L));
            assertEquals(2L, cancelled.newProcessingGen());
            DraftLifecycleService.DraftRow draft = drafts.findDraft(c, "draft-1").orElseThrow();
            assertEquals(2L, draft.processingGen());
            assertEquals(null, draft.activeRequestId());
            assertEquals("created", draft.status());
            assertEquals("CANCELLED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE resource_key = 'gencancel:req-1'"));

            DraftLifecycleService.GenerationResultOutcome late = drafts.applyGenerationResult(c,
                    new DraftLifecycleService.GenerationResultCommand(
                            "req-1", "draft-1", BlocksDbTestSupport.UUID1, 1L,
                            BlocksDbTestSupport.SHA_D, null, 1200L));
            assertTrue(late.stale());
            assertEquals(null, queryString(c,
                    "SELECT current_sha256 FROM block_drafts WHERE draft_id = 'draft-1'"));
        }
    }

    @Test
    void discardClosesAssetsWithoutInventoryRemoval() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-1", BlocksDbTestSupport.UUID1, "one", 16L, "{}", 100L));
            insertDraftAsset(c, "draft-1", BlocksDbTestSupport.SHA_A);
            insertDraftAsset(c, "draft-1", BlocksDbTestSupport.SHA_B);

            DraftLifecycleService.DraftRow discarded = drafts.discardDraft(c,
                    new DraftLifecycleService.DiscardCommand("draft-1", BlocksDbTestSupport.UUID1,
                            null, null, 500L));
            assertEquals("cancelled", discarded.status());
            assertEquals(2L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = 'draft-1'"
                            + " AND delete_phase = 'CLOSED' AND status = 'STORED'"),
                    "physically stored rows stay in the confirmed inventory");
        }
    }

    @Test
    void draftTargetSetFreezePartialRemainsThenProvedRelease() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-t", BlocksDbTestSupport.UUID1, "target", 16L, "{}", 100L));
            insertDraftAsset(c, "draft-t", BlocksDbTestSupport.SHA_C);
            insertDraftAsset(c, "draft-t", BlocksDbTestSupport.SHA_A);
            insertDraftAsset(c, "draft-t", BlocksDbTestSupport.SHA_B);

            List<DraftLifecycleService.DraftAssetRef> fixed = drafts.fixDraftAssetTargetSet(c, "draft-t");
            assertEquals(3, fixed.size());
            assertEquals(BlocksDbTestSupport.SHA_A, fixed.get(0).sha256(), "sorted deterministically");

            List<DraftLifecycleService.DraftAssetRef> submitted = drafts.markTargetSetDeleteSubmitted(c,
                    new DraftLifecycleService.MarkDeleteSubmittedCommand(
                            "draft-t", "ext-ddel:draft-t:a1", "fence-ddel-1", 0L));
            assertEquals(fixed, submitted);
            assertEquals(3L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = 'draft-t'"
                            + " AND delete_phase = 'SUBMITTED' AND status = 'STORED'"),
                    "DELETE PRE must not subtract the physical inventory");

            // Tampered subset is a mismatch, nothing changes.
            DraftLifecycleService.ProofResult mismatch = drafts.proveTargetSetDeleted(c,
                    new DraftLifecycleService.ProveDeleteCommand(
                            "draft-t", List.of(fixed.get(0)),
                            Map.of(BlocksDbTestSupport.SHA_A, GatewayDiskProbeState.ABSENT_PROVED),
                            true, "fence-ddel-1", "ext-ddel:draft-t:a1"));
            assertEquals(DraftLifecycleService.TargetProof.TARGET_SET_MISMATCH, mismatch.proof());

            // One file remains: not proved, inventory intact.
            DraftLifecycleService.ProofResult partial = drafts.proveTargetSetDeleted(c,
                    new DraftLifecycleService.ProveDeleteCommand(
                            "draft-t", submitted,
                            Map.of(BlocksDbTestSupport.SHA_A, GatewayDiskProbeState.ABSENT_PROVED,
                                    BlocksDbTestSupport.SHA_B, GatewayDiskProbeState.PRESENT_VERIFIED,
                                    BlocksDbTestSupport.SHA_C, GatewayDiskProbeState.ABSENT_PROVED),
                            true, "fence-ddel-1", "ext-ddel:draft-t:a1"));
            assertEquals(DraftLifecycleService.TargetProof.NOT_PROVED_PARTIAL_REMAINS, partial.proof());
            assertEquals(3L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = 'draft-t' AND status = 'STORED'"));

            // All files absent but directory remains: still not proved.
            DraftLifecycleService.ProofResult dirRemains = drafts.proveTargetSetDeleted(c,
                    new DraftLifecycleService.ProveDeleteCommand(
                            "draft-t", submitted,
                            Map.of(BlocksDbTestSupport.SHA_A, GatewayDiskProbeState.ABSENT_PROVED,
                                    BlocksDbTestSupport.SHA_B, GatewayDiskProbeState.ABSENT_PROVED,
                                    BlocksDbTestSupport.SHA_C, GatewayDiskProbeState.ABSENT_PROVED),
                            false, "fence-ddel-1", "ext-ddel:draft-t:a1"));
            assertEquals(DraftLifecycleService.TargetProof.NOT_PROVED_DIRECTORY_REMAINS, dirRemains.proof());

            // Whole-set absence proved: one diff releases every row.
            DraftLifecycleService.ProofResult proved = drafts.proveTargetSetDeleted(c,
                    new DraftLifecycleService.ProveDeleteCommand(
                            "draft-t", submitted,
                            Map.of(BlocksDbTestSupport.SHA_A, GatewayDiskProbeState.ABSENT_PROVED,
                                    BlocksDbTestSupport.SHA_B, GatewayDiskProbeState.ABSENT_PROVED,
                                    BlocksDbTestSupport.SHA_C, GatewayDiskProbeState.ABSENT_PROVED),
                            true, "fence-ddel-1", "ext-ddel:draft-t:a1"));
            assertTrue(proved.proved());
            assertEquals(3, proved.assetCount());
            assertEquals(3L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = 'draft-t'"
                            + " AND delete_phase = 'PROVED' AND status = 'RELEASED'"));
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-ddel-1'"));
        }
    }

    // ------------------------------------------------- Fix-3 additions

    @Test
    void proveDeleteRejectsEmptySubmittedTargetSet() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-empty", BlocksDbTestSupport.UUID1, "empty", 16L, "{}", 100L));
            OrderRejectedException rejected = assertThrows(OrderRejectedException.class, () ->
                    drafts.proveTargetSetDeleted(c, new DraftLifecycleService.ProveDeleteCommand(
                            "draft-empty", List.of(), Map.of(), true, "fence-x", "ext-ddel:draft-empty:a1")));
            assertEquals(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, rejected.errorCode());
        }
    }

    @Test
    void failGenerationClosesSubmittedToFailedIdleAndStaleReportConflicts() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-f", BlocksDbTestSupport.UUID1, "failme", 16L, "{}", 100L));
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-f1", "draft-f", BlocksDbTestSupport.UUID1, "hash-f", 1000L, 100_000L));

            // Stale failure report (wrong generation) touches nothing.
            assertThrows(OrderRejectedException.class, () ->
                    drafts.failGeneration(c, new DraftLifecycleService.FailGenerationCommand(
                            "req-f1", "draft-f", BlocksDbTestSupport.UUID1, 99L, 1100L)));
            assertEquals("SUBMITTED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-f1'"));

            DraftLifecycleService.FailGenerationResult failed = drafts.failGeneration(c,
                    new DraftLifecycleService.FailGenerationCommand(
                            "req-f1", "draft-f", BlocksDbTestSupport.UUID1, 1L, 1100L));
            assertEquals(2L, failed.newProcessingGen());
            assertEquals("failed", failed.status());
            assertEquals("FAILED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-f1'"));
            DraftLifecycleService.DraftRow draft = drafts.findDraft(c, "draft-f").orElseThrow();
            assertEquals(null, draft.activeRequestId());
            assertEquals("failed", draft.status());
        }
    }

    @Test
    void updateScriptRejectsValidatorInvalidScript() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-s", BlocksDbTestSupport.UUID1, "scripty", 16L, "{}", 100L));
            String invalidCombo = "{\"scriptVersion\":1,\"nodes\":[{"
                    + "\"trigger\":\"ON_BREAK\",\"condition\":\"ALWAYS\",\"action\":\"PULSE_REDSTONE\","
                    + "\"durationTicks\":20,\"chainDepth\":0}]}";
            OrderRejectedException rejected = assertThrows(OrderRejectedException.class, () ->
                    drafts.updateScript(c, new DraftLifecycleService.UpdateScriptCommand(
                            "draft-s", BlocksDbTestSupport.UUID1, 0L, 0L, invalidCombo, 200L)));
            assertEquals(CustomBlockErrorCode.SCRIPT_INVALID, rejected.errorCode());
        }
    }
}
