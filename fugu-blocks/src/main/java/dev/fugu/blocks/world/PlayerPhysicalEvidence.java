package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Family 1: player physical evidence for {@code PLACE} / manned {@code BREAK} only
 * (design 2.4). {@code PLACE} additionally requires slot digests and the {@code .dat} proof;
 * {@code BREAK} records the tool slot used. Timing is either the real
 * {@link EventFlowTimingTuple} or, for withdrawal/abort only, {@link NoEventWithdrawalEvidence}.
 */
public record PlayerPhysicalEvidence(
        String opKind,
        String actorUuid,
        long actorSessionGen,
        Integer handSlot,
        String beforeSlotDigest,
        String untouchedInventoryDigest,
        List<WorldCell> allCells,
        TimingEvidence timing,
        String playerDatProof,
        List<RegionMcaProof> regionMcaProofs,
        ProofContract contract,
        MonotonicOrder order) implements PhysicalEvidence {

    public PlayerPhysicalEvidence {
        Objects.requireNonNull(contract, "contract");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(order, "order");
        if (!"PLACE".equals(opKind) && !"BREAK".equals(opKind)) {
            throw new IllegalArgumentException("PlayerPhysicalEvidence opKind must be PLACE/BREAK: " + opKind);
        }
        if (!CustomBlockContract.isValidCanonicalUuid(actorUuid)) {
            throw new IllegalArgumentException("actorUuid must be canonical lowercase UUID: " + actorUuid);
        }
        if (actorSessionGen < 0) {
            throw new IllegalArgumentException("actorSessionGen must be >= 0");
        }
        // P-2 #13: the used tool slot is mandatory for BREAK as well as PLACE, and a
        // hand/tool slot is a hotbar slot (0..8) — never a bare inventory index or null.
        if (handSlot == null) {
            throw new IllegalArgumentException(opKind + " requires handSlot (used tool slot)");
        }
        if (handSlot < 0 || handSlot > 8) {
            throw new IllegalArgumentException("handSlot must be in 0..8: " + handSlot);
        }
        if ("PLACE".equals(opKind)) {
            if (!CustomBlockContract.isValidSha256(beforeSlotDigest)) {
                throw new IllegalArgumentException("PLACE requires beforeSlotDigest (64 hex)");
            }
            if (!CustomBlockContract.isValidSha256(untouchedInventoryDigest)) {
                throw new IllegalArgumentException(
                        "PLACE requires untouchedInventoryDigest (64 hex)");
            }
            if (playerDatProof == null || playerDatProof.isBlank()) {
                throw new IllegalArgumentException("PLACE requires playerDatProof");
            }
        } else {
            if (beforeSlotDigest != null && !CustomBlockContract.isValidSha256(beforeSlotDigest)) {
                throw new IllegalArgumentException("beforeSlotDigest must be 64 hex when present");
            }
            if (untouchedInventoryDigest != null
                    && !CustomBlockContract.isValidSha256(untouchedInventoryDigest)) {
                throw new IllegalArgumentException("untouchedInventoryDigest must be 64 hex when present");
            }
        }
        // P-2 #7: the outer evidence order must match timing.order on all three axes
        // (serverTick / monotonicNanos / durableSeq) — a divergent outer stamp is a
        // forged or stale evidence bundle, never a valid one.
        if (!order.equals(timing.order())) {
            throw new IllegalArgumentException(
                    "outer order must equal timing.order on all three axes: outer=" + order
                            + " timing=" + timing.order());
        }
        allCells = List.copyOf(Objects.requireNonNull(allCells, "allCells"));
        if (allCells.isEmpty()) {
            throw new IllegalArgumentException("allCells must not be empty");
        }
        regionMcaProofs = List.copyOf(Objects.requireNonNull(regionMcaProofs, "regionMcaProofs"));
        PhysicalEvidence.requireProofContract(regionMcaProofs, contract, "PlayerPhysicalEvidence");
        PhysicalEvidence.requireSuccessTiming(timing, contract, "PlayerPhysicalEvidence");
    }

    @Override
    public String evidenceKind() {
        return "PLAYER_PHYSICAL";
    }

    @Override
    public boolean isValid() {
        return timing.isValid()
                && handSlot != null && handSlot >= 0 && handSlot <= 8
                && order.equals(timing.order())
                && !allCells.isEmpty()
                && regionMcaProofs.stream().allMatch(RegionMcaProof::threePointsProved)
                && (contract != ProofContract.SUCCESS_AFTER_IMAGE
                        || timing instanceof EventFlowTimingTuple);
    }

    @Override
    public String toJson() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("evidenceKind", evidenceKind());
        map.put("opKind", opKind);
        map.put("actorUuid", actorUuid);
        map.put("actorSessionGen", actorSessionGen);
        map.put("handSlot", handSlot == null ? null : (long) handSlot);
        map.put("beforeSlotDigest", beforeSlotDigest);
        map.put("untouchedInventoryDigest", untouchedInventoryDigest);
        map.put("allCells", PhysicalEvidence.cellsToJson(allCells));
        map.put("timing", timing.toJsonMap());
        map.put("playerDatProof", playerDatProof);
        map.put("regionMcaProofs", PhysicalEvidence.proofsToJson(regionMcaProofs));
        map.put("contract", contract.name());
        map.put("order", order.toJsonMap());
        return CanonicalJson.encode(map);
    }
}
