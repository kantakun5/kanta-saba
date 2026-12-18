package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Family 2: unmanned piston evidence for proven-{@code MOVABLE} {@code PISTON_MOVE} only
 * (design 2.4). There is deliberately no actor UUID, session generation, hand or slot field:
 * unmanned evidence must never require, accept, or forge a player session.
 */
public record UnmannedPistonEvidence(
        String pistonWorldUuid,
        int pistonX,
        int pistonY,
        int pistonZ,
        String pistonDirection,
        ActionKind pistonActionKind,
        long pistonExecGen,
        String boundaryId,
        List<WorldCell> allInputCells,
        List<WorldCell> allOutputCells,
        TimingEvidence timing,
        List<RegionMcaProof> regionMcaProofs,
        ProofContract contract,
        MonotonicOrder order) implements PhysicalEvidence {

    public enum ActionKind {
        EXTEND,
        RETRACT
    }

    public UnmannedPistonEvidence {
        Objects.requireNonNull(pistonActionKind, "pistonActionKind");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(contract, "contract");
        if (!CustomBlockContract.isValidCanonicalUuid(pistonWorldUuid)) {
            throw new IllegalArgumentException(
                    "pistonWorldUuid must be canonical lowercase UUID: " + pistonWorldUuid);
        }
        if (pistonY < -64 || pistonY > 319) {
            throw new IllegalArgumentException("pistonY must be in -64..319: " + pistonY);
        }
        if (pistonDirection == null || pistonDirection.isBlank()) {
            throw new IllegalArgumentException("pistonDirection must not be blank");
        }
        if (pistonExecGen < 1) {
            throw new IllegalArgumentException("pistonExecGen must be >= 1");
        }
        if (boundaryId == null || boundaryId.isBlank()) {
            throw new IllegalArgumentException("boundaryId must not be blank");
        }
        allInputCells = List.copyOf(Objects.requireNonNull(allInputCells, "allInputCells"));
        allOutputCells = List.copyOf(Objects.requireNonNull(allOutputCells, "allOutputCells"));
        if (allInputCells.isEmpty() || allOutputCells.isEmpty()) {
            throw new IllegalArgumentException("allInputCells/allOutputCells must not be empty");
        }
        regionMcaProofs = List.copyOf(Objects.requireNonNull(regionMcaProofs, "regionMcaProofs"));
        PhysicalEvidence.requireProofContract(regionMcaProofs, contract, "UnmannedPistonEvidence");
        PhysicalEvidence.requireSuccessTiming(timing, contract, "UnmannedPistonEvidence");
    }

    public WorldCell pistonCell() {
        return new WorldCell(pistonWorldUuid, pistonX, pistonY, pistonZ);
    }

    @Override
    public String evidenceKind() {
        return "UNMANNED_PISTON";
    }

    @Override
    public boolean isValid() {
        return timing.isValid()
                && !allInputCells.isEmpty()
                && !allOutputCells.isEmpty()
                && regionMcaProofs.stream().allMatch(RegionMcaProof::threePointsProved)
                && (contract != ProofContract.SUCCESS_AFTER_IMAGE
                        || timing instanceof EventFlowTimingTuple);
    }

    @Override
    public String toJson() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("evidenceKind", evidenceKind());
        map.put("pistonWorldUuid", pistonWorldUuid);
        map.put("pistonX", (long) pistonX);
        map.put("pistonY", (long) pistonY);
        map.put("pistonZ", (long) pistonZ);
        map.put("pistonDirection", pistonDirection);
        map.put("pistonActionKind", pistonActionKind.name());
        map.put("pistonExecGen", pistonExecGen);
        map.put("boundaryId", boundaryId);
        map.put("allInputCells", PhysicalEvidence.cellsToJson(allInputCells));
        map.put("allOutputCells", PhysicalEvidence.cellsToJson(allOutputCells));
        map.put("timing", timing.toJsonMap());
        map.put("regionMcaProofs", PhysicalEvidence.proofsToJson(regionMcaProofs));
        map.put("contract", contract.name());
        map.put("order", order.toJsonMap());
        return CanonicalJson.encode(map);
    }
}
