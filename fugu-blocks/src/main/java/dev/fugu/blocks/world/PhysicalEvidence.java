package dev.fugu.blocks.world;

import dev.fugu.contracts.codec.Sha256;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Operation-specific physical evidence, sealed into exactly the five design 2.4 families so
 * one operation's evidence can never be dressed up as another's:
 * <ol>
 *   <li>{@link PlayerPhysicalEvidence} — {@code PLACE} / manned {@code BREAK} only;</li>
 *   <li>{@link UnmannedPistonEvidence} — unmanned {@code MOVABLE} {@code PISTON_MOVE} only
 *       (no actor/session/hand fields exist to forge);</li>
 *   <li>{@link TombstoneStoneEvidence} — non-event {@code TOMBSTONE_STONE} only, referencing the
 *       durable {@code block_defs.deleted_*} columns, never the excluded audit log;</li>
 *   <li>{@link PulsePhysicalEvidence} — non-event {@code PULSE_START}/{@code PULSE_EXTEND}/
 *       {@code PULSE_RESTORE}, live vs disk phases strictly separated;</li>
 *   <li>{@link NoEventWithdrawalEvidence} — no-event withdrawal timing only (contract II).</li>
 * </ol>
 * Every family serialises to canonical {@code evidence_json} via {@link #toJson()} and carries
 * the wall-clock-independent three-axis {@link MonotonicOrder}.
 */
public sealed interface PhysicalEvidence permits
        PlayerPhysicalEvidence,
        UnmannedPistonEvidence,
        TombstoneStoneEvidence,
        PulsePhysicalEvidence,
        NoEventWithdrawalEvidence {

    /**
     * Contract I (success after-image, real saved proof) vs contract II (rejection/withdrawal
     * no-effect pre-image). A {@code COMMITTED} finalize requires contract I evidence; an
     * {@code ABORTED} finalize requires contract II evidence. They are never interchangeable.
     */
    enum ProofContract {
        SUCCESS_AFTER_IMAGE,
        NO_EFFECT_PRE_IMAGE
    }

    String evidenceKind();

    MonotonicOrder order();

    /** Canonical JSON stored in {@code placed_block_intents.evidence_json}. */
    String toJson();

    boolean isValid();

    default void validate() {
        if (!isValid()) {
            throw new IllegalStateException("invalid physical evidence: " + evidenceKind());
        }
    }

    /** SHA-256 (lowercase hex) of {@link #toJson()} — the durable evidence digest. */
    default String sha256() {
        return Sha256.hexOfUtf8(toJson());
    }

    // ----- shared JSON helpers (same-package records) -----

    static Map<String, Object> cellToMap(WorldCell cell) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("worldUuid", cell.worldUuid());
        map.put("x", (long) cell.x());
        map.put("y", (long) cell.y());
        map.put("z", (long) cell.z());
        map.put("chunkX", (long) cell.chunkX());
        map.put("chunkZ", (long) cell.chunkZ());
        return map;
    }

    static List<Object> cellsToJson(List<WorldCell> cells) {
        java.util.ArrayList<Object> out = new java.util.ArrayList<>(cells.size());
        for (WorldCell cell : cells) {
            out.add(cellToMap(cell));
        }
        return out;
    }

    static List<Object> proofsToJson(List<RegionMcaProof> proofs) {
        java.util.ArrayList<Object> out = new java.util.ArrayList<>(proofs.size());
        for (RegionMcaProof proof : proofs) {
            out.add(proof.toJsonMap());
        }
        return out;
    }

    static void requireProofContract(
            List<RegionMcaProof> proofs, ProofContract contract, String family) {
        if (proofs == null || proofs.isEmpty()) {
            throw new IllegalArgumentException(family + " requires at least one RegionMcaProof");
        }
        for (RegionMcaProof proof : proofs) {
            if (!proof.threePointsProved()) {
                throw new IllegalArgumentException(family + " proof is not three-point proved");
            }
            if (contract == ProofContract.SUCCESS_AFTER_IMAGE && !proof.isSuccessAfterImage()) {
                throw new IllegalArgumentException(
                        family + " COMMITTED proof must use SUCCESS_AFTER_IMAGE region proofs");
            }
            if (contract == ProofContract.NO_EFFECT_PRE_IMAGE && proof.isSuccessAfterImage()) {
                throw new IllegalArgumentException(
                        family + " ABORTED proof must use no-effect region proofs");
            }
        }
    }

    static void requireSuccessTiming(TimingEvidence timing, ProofContract contract, String family) {
        if (contract == ProofContract.SUCCESS_AFTER_IMAGE
                && !(timing instanceof EventFlowTimingTuple)) {
            throw new IllegalArgumentException(
                    family + " success requires real EventFlowTimingTuple evidence "
                            + "(NoEventWithdrawalEvidence is withdrawal-only and never a success)");
        }
    }
}
