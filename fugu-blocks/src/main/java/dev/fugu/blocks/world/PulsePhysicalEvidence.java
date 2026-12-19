package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Family 4: pulse evidence for non-event {@code PULSE_START}/{@code PULSE_EXTEND}/
 * {@code PULSE_RESTORE} (design 2.4 / 4.3). Live phases ({@code START_LIVE}/{@code EXTEND_LIVE})
 * prove only the live {@code REDSTONE_BLOCK} image: they never promote the world-independent
 * digest and never release cell closure. Only {@code RESTORE_MCA} — original block restored
 * with a fresh mirror generation and a three-point {@code .mca} proof — may release closure.
 */
public record PulsePhysicalEvidence(
        Phase pulsePhase,
        String pulseId,
        long pulseGen,
        String placementId,
        long placementGen,
        String blockDefId,
        WorldCell targetCell,
        String originalBlockData,
        String expectedAfterBlockData,
        String preExecutionProof,
        String postExecutionProof,
        boolean mcaThreePointsProved,
        long newMirrorGen,
        MonotonicOrder order) implements PhysicalEvidence {

    public enum Phase {
        START_LIVE,
        EXTEND_LIVE,
        RESTORE_MCA
    }

    public PulsePhysicalEvidence {
        Objects.requireNonNull(pulsePhase, "pulsePhase");
        Objects.requireNonNull(targetCell, "targetCell");
        Objects.requireNonNull(order, "order");
        if (pulseId == null || pulseId.isBlank()) {
            throw new IllegalArgumentException("pulseId must not be blank");
        }
        if (pulseGen < 1) {
            throw new IllegalArgumentException("pulseGen must be >= 1");
        }
        if (placementId == null || placementId.isBlank()) {
            throw new IllegalArgumentException("placementId must not be blank");
        }
        if (placementGen < 1) {
            throw new IllegalArgumentException("placementGen must be >= 1");
        }
        if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
            throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
        }
        if (originalBlockData == null || originalBlockData.isBlank()) {
            throw new IllegalArgumentException("originalBlockData must not be blank");
        }
        if (expectedAfterBlockData == null || expectedAfterBlockData.isBlank()) {
            throw new IllegalArgumentException("expectedAfterBlockData must not be blank");
        }
        if (preExecutionProof == null || preExecutionProof.isBlank()) {
            throw new IllegalArgumentException("preExecutionProof must not be blank");
        }
        if (postExecutionProof == null || postExecutionProof.isBlank()) {
            throw new IllegalArgumentException("postExecutionProof must not be blank");
        }
        if (newMirrorGen < 0) {
            throw new IllegalArgumentException("newMirrorGen must be >= 0");
        }
        if (pulsePhase == Phase.RESTORE_MCA && newMirrorGen < 1) {
            // P-2 #6: a restore must stamp a fresh mirror generation; 0 (or a stale
            // generation, checked monotonically against chunk_sync_meta at finalize)
            // can never release cell closure.
            throw new IllegalArgumentException(
                    "RESTORE_MCA requires newMirrorGen >= 1 (fresh mirror generation): " + newMirrorGen);
        }
        if (pulsePhase == Phase.RESTORE_MCA && !mcaThreePointsProved) {
            throw new IllegalArgumentException(
                    "RESTORE_MCA requires .mca three-point proof (live image alone never restores)");
        }
        if (pulsePhase != Phase.RESTORE_MCA && mcaThreePointsProved) {
            throw new IllegalArgumentException(
                    pulsePhase + " is a live-only phase and must not claim .mca proof");
        }
    }

    /** True only for the disk-proved restore phase — the sole closure-releasing phase. */
    public boolean closesCellOnSuccess() {
        return pulsePhase == Phase.RESTORE_MCA;
    }

    /** True only for RESTORE_MCA; START/EXTEND never promote the world digest. */
    public boolean promotesWorldDigest() {
        return pulsePhase == Phase.RESTORE_MCA;
    }

    @Override
    public String evidenceKind() {
        return "PULSE_PHYSICAL";
    }

    @Override
    public boolean isValid() {
        if (pulsePhase == Phase.RESTORE_MCA) {
            return mcaThreePointsProved && newMirrorGen >= 1;
        }
        return !mcaThreePointsProved && newMirrorGen >= 0;
    }

    @Override
    public String toJson() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("evidenceKind", evidenceKind());
        map.put("pulsePhase", pulsePhase.name());
        map.put("pulseId", pulseId);
        map.put("pulseGen", pulseGen);
        map.put("placementId", placementId);
        map.put("placementGen", placementGen);
        map.put("blockDefId", blockDefId);
        map.put("targetCell", PhysicalEvidence.cellToMap(targetCell));
        map.put("originalBlockData", originalBlockData);
        map.put("expectedAfterBlockData", expectedAfterBlockData);
        map.put("preExecutionProof", preExecutionProof);
        map.put("postExecutionProof", postExecutionProof);
        map.put("mcaThreePointsProved", mcaThreePointsProved);
        map.put("newMirrorGen", newMirrorGen);
        map.put("closesCellOnSuccess", closesCellOnSuccess());
        map.put("order", order.toJsonMap());
        return CanonicalJson.encode(map);
    }
}
