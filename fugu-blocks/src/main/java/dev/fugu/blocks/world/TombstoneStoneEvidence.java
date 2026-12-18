package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Family 3: tombstone-stone evidence for the non-event {@code TOMBSTONE_STONE} replacement
 * (design 2.4). {@code deleteAuditActorKind}/{@code deleteAuditBoundaryId} are copied from the
 * durable {@code block_defs.deleted_actor_kind}/{@code deleted_boundary_id} columns written in
 * the definition-deletion commit transaction — the excluded audit log is never consulted, and
 * neither a player nor a piston may be impersonated by this family.
 */
public record TombstoneStoneEvidence(
        String blockDefId,
        long deletedDefRevision,
        String deletedLifecycleState,
        DeleteAuditActorKind deleteAuditActorKind,
        String deleteAuditBoundaryId,
        WorldCell targetCell,
        String placementId,
        long placementGen,
        PreExecutionProof preExecutionProof,
        PostExecutionProof postExecutionProof,
        MonotonicOrder order) implements PhysicalEvidence {

    public enum DeleteAuditActorKind {
        CREATOR,
        ADMIN
    }

    /** Pre-image: live host still present, cell pending, and provably no active pulse. */
    public record PreExecutionProof(
            String liveHostMaterial,
            String liveBlockData,
            long prevChunkMirrorGen,
            String prevCellState,
            int activePulseCount) {

        public PreExecutionProof {
            if (liveHostMaterial == null || liveHostMaterial.isBlank()) {
                throw new IllegalArgumentException("liveHostMaterial must not be blank");
            }
            if (liveBlockData == null || liveBlockData.isBlank()) {
                throw new IllegalArgumentException("liveBlockData must not be blank");
            }
            if (prevChunkMirrorGen < 0) {
                throw new IllegalArgumentException("prevChunkMirrorGen must be >= 0");
            }
            if (!"TOMBSTONE_PENDING".equals(prevCellState)) {
                throw new IllegalArgumentException(
                        "prevCellState must be TOMBSTONE_PENDING: " + prevCellState);
            }
            if (activePulseCount != 0) {
                throw new IllegalArgumentException(
                        "activePulseCount must be 0 for tombstone stone: " + activePulseCount);
            }
        }
    }

    /** Post-image: replaced by vanilla stone, three-point region proof, row removed. */
    public record PostExecutionProof(
            String replacedMaterial,
            long newChunkMirrorGen,
            boolean regionMcaProof3Points,
            boolean removedFromPlacedBlocks) {

        public PostExecutionProof {
            if (!"minecraft:stone".equals(replacedMaterial)) {
                throw new IllegalArgumentException(
                        "replacedMaterial must be minecraft:stone: " + replacedMaterial);
            }
            if (newChunkMirrorGen < 0) {
                throw new IllegalArgumentException("newChunkMirrorGen must be >= 0");
            }
            if (!regionMcaProof3Points) {
                throw new IllegalArgumentException("regionMcaProof3Points must be true");
            }
            if (!removedFromPlacedBlocks) {
                throw new IllegalArgumentException("removedFromPlacedBlocks must be true");
            }
        }
    }

    public TombstoneStoneEvidence {
        Objects.requireNonNull(deleteAuditActorKind, "deleteAuditActorKind");
        Objects.requireNonNull(targetCell, "targetCell");
        Objects.requireNonNull(preExecutionProof, "preExecutionProof");
        Objects.requireNonNull(postExecutionProof, "postExecutionProof");
        Objects.requireNonNull(order, "order");
        if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
            throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
        }
        if (deletedDefRevision < 1) {
            throw new IllegalArgumentException("deletedDefRevision must be >= 1 (content_rev)");
        }
        if (!"DELETED_TOMBSTONE".equals(deletedLifecycleState)) {
            throw new IllegalArgumentException(
                    "deletedLifecycleState must be DELETED_TOMBSTONE: " + deletedLifecycleState);
        }
        if (deleteAuditBoundaryId == null || deleteAuditBoundaryId.isBlank()) {
            throw new IllegalArgumentException("deleteAuditBoundaryId must not be blank");
        }
        if (placementId == null || placementId.isBlank()) {
            throw new IllegalArgumentException("placementId must not be blank");
        }
        if (placementGen < 1) {
            throw new IllegalArgumentException("placementGen must be >= 1");
        }
    }

    @Override
    public String evidenceKind() {
        return "TOMBSTONE_STONE";
    }

    @Override
    public boolean isValid() {
        return "DELETED_TOMBSTONE".equals(deletedLifecycleState)
                && preExecutionProof.activePulseCount() == 0
                && "TOMBSTONE_PENDING".equals(preExecutionProof.prevCellState())
                && postExecutionProof.regionMcaProof3Points()
                && postExecutionProof.removedFromPlacedBlocks();
    }

    @Override
    public String toJson() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("evidenceKind", evidenceKind());
        map.put("blockDefId", blockDefId);
        map.put("deletedDefRevision", deletedDefRevision);
        map.put("deletedLifecycleState", deletedLifecycleState);
        map.put("deleteAuditActorKind", deleteAuditActorKind.name());
        map.put("deleteAuditBoundaryId", deleteAuditBoundaryId);
        map.put("targetCell", PhysicalEvidence.cellToMap(targetCell));
        map.put("placementId", placementId);
        map.put("placementGen", placementGen);
        Map<String, Object> pre = new LinkedHashMap<>();
        pre.put("liveHostMaterial", preExecutionProof.liveHostMaterial());
        pre.put("liveBlockData", preExecutionProof.liveBlockData());
        pre.put("prevChunkMirrorGen", preExecutionProof.prevChunkMirrorGen());
        pre.put("prevCellState", preExecutionProof.prevCellState());
        pre.put("activePulseCount", (long) preExecutionProof.activePulseCount());
        map.put("preExecutionProof", pre);
        Map<String, Object> post = new LinkedHashMap<>();
        post.put("replacedMaterial", postExecutionProof.replacedMaterial());
        post.put("newChunkMirrorGen", postExecutionProof.newChunkMirrorGen());
        post.put("regionMcaProof3Points", postExecutionProof.regionMcaProof3Points());
        post.put("removedFromPlacedBlocks", postExecutionProof.removedFromPlacedBlocks());
        map.put("postExecutionProof", post);
        map.put("order", order.toJsonMap());
        return CanonicalJson.encode(map);
    }
}
