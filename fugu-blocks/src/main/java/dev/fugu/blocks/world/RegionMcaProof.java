package dev.fugu.blocks.world;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One chunk's {@code .mca} disk-image proof (design 2.4 contract I vs contract II).
 *
 * <ul>
 *   <li>{@link ProofKind#SUCCESS_AFTER_IMAGE} (contract I): expected after-image block plus the
 *       new {@code mirror_gen}/{@code intent_id} are on disk (three-point proof).</li>
 *   <li>{@link ProofKind#NO_EFFECT_UNMANAGED} (contract II, chunk with no {@code chunk_sync_meta}
 *       row): expected vanilla block unchanged and every custom PDC marker absent; no managed
 *       index is demanded and {@code intentId} must be absent.</li>
 *   <li>{@link ProofKind#NO_EFFECT_MANAGED} (contract II, managed chunk): previous
 *       {@code mirror_gen}/{@code intent_id} fixed — here {@code intentId} carries the
 *       <em>existing</em> last intent id, never a new one.</li>
 * </ul>
 *
 * <p>Anti-fabrication discipline (B-233b Round 2 N-2): a proof may only be minted from an
 * {@link ObservedProof} — the three observed matches ({@code observedBlockMatches},
 * {@code observedMirrorGenMatches}, {@code observedIntentMatches}) — and every observed flag
 * must be {@code true} before {@code threePointsProved} may be {@code true}. Production code
 * must build the observed proof from a real {@link RegionMcaFileReader} observation
 * ({@link #successAfterImageFromReader} or {@link ObservedProof#fromReaderObservation});
 * passing expected values alone can never mint a proof. DB-only unit tests construct
 * {@code ObservedProof} values explicitly as synthetic evidence fixtures.
 */
public record RegionMcaProof(
        int chunkX,
        int chunkZ,
        long mirrorGen,
        String intentId,
        String blockData,
        boolean threePointsProved,
        boolean observedBlockMatches,
        boolean observedMirrorGenMatches,
        boolean observedIntentMatches,
        ProofKind kind) {

    public enum ProofKind {
        SUCCESS_AFTER_IMAGE,
        NO_EFFECT_UNMANAGED,
        NO_EFFECT_MANAGED
    }

    /**
     * The three observed matches behind a proof. For no-effect unmanaged proofs the mirror
     * and intent matches mean "observed absent exactly as expected".
     */
    public record ObservedProof(
            boolean observedBlockMatches,
            boolean observedMirrorGenMatches,
            boolean observedIntentMatches) {

        public boolean threePointsProved() {
            return observedBlockMatches && observedMirrorGenMatches && observedIntentMatches;
        }

        /** Derives the observed proof from a real reader observation (never from expectations). */
        public static ObservedProof fromReaderObservation(
                RegionMcaFileReader.ChunkObservation observation,
                long expectedMirrorGen,
                String expectedIntentId,
                String expectedBlockData) {
            Objects.requireNonNull(observation, "observation");
            return new ObservedProof(
                    observation.observedBlockMatches(expectedBlockData),
                    observation.observedMirrorGenMatches(expectedMirrorGen),
                    observation.observedIntentMatches(expectedIntentId));
        }

        /** All-matched synthetic observed proof for DB-only evidence fixtures in tests. */
        public static ObservedProof allMatchedForTest() {
            return new ObservedProof(true, true, true);
        }
    }

    public RegionMcaProof {
        Objects.requireNonNull(kind, "kind");
        if (mirrorGen < 0) {
            throw new IllegalArgumentException("mirrorGen must be >= 0");
        }
        if (blockData == null || blockData.isBlank()) {
            throw new IllegalArgumentException("blockData must not be blank");
        }
        if (threePointsProved
                && !(observedBlockMatches && observedMirrorGenMatches && observedIntentMatches)) {
            throw new IllegalArgumentException(
                    "threePointsProved requires observedBlockMatches && observedMirrorGenMatches"
                            + " && observedIntentMatches (no proof from expected values alone)");
        }
        switch (kind) {
            case SUCCESS_AFTER_IMAGE -> {
                if (intentId == null || intentId.isBlank()) {
                    throw new IllegalArgumentException("contract I proof requires the new intentId");
                }
                if (!threePointsProved) {
                    throw new IllegalArgumentException("contract I proof requires threePointsProved");
                }
            }
            case NO_EFFECT_UNMANAGED -> {
                if (intentId != null) {
                    throw new IllegalArgumentException(
                            "unmanaged no-effect proof must not carry a (new) intentId");
                }
                if (!threePointsProved) {
                    throw new IllegalArgumentException("no-effect proof requires threePointsProved");
                }
            }
            case NO_EFFECT_MANAGED -> {
                if (intentId == null || intentId.isBlank()) {
                    throw new IllegalArgumentException(
                            "managed no-effect proof requires the existing intentId fixed");
                }
                if (!threePointsProved) {
                    throw new IllegalArgumentException("no-effect proof requires threePointsProved");
                }
            }
        }
    }

    /**
     * Mints a contract-I proof only from an observed proof whose three matches are all true.
     * There is deliberately no overload taking expected values alone.
     */
    public static RegionMcaProof successAfterImage(
            int chunkX, int chunkZ, long newMirrorGen, String newIntentId, String afterBlockData,
            ObservedProof observed) {
        Objects.requireNonNull(observed, "observed");
        if (!observed.threePointsProved()) {
            throw new IllegalArgumentException(
                    "contract I proof requires observed block/mirror/intent matches, got block="
                            + observed.observedBlockMatches()
                            + " mirror=" + observed.observedMirrorGenMatches()
                            + " intent=" + observed.observedIntentMatches());
        }
        return new RegionMcaProof(chunkX, chunkZ, newMirrorGen, newIntentId, afterBlockData,
                true, observed.observedBlockMatches(), observed.observedMirrorGenMatches(),
                observed.observedIntentMatches(), ProofKind.SUCCESS_AFTER_IMAGE);
    }

    /**
     * Mints a contract-I proof from a real {@link RegionMcaFileReader} observation; throws
     * unless the observed block, mirror generation and intent id all match the expectations.
     */
    public static RegionMcaProof successAfterImageFromReader(
            RegionMcaFileReader.ChunkObservation observation,
            long expectedMirrorGen, String expectedIntentId, String expectedBlockData) {
        Objects.requireNonNull(observation, "observation");
        ObservedProof observed = ObservedProof.fromReaderObservation(
                observation, expectedMirrorGen, expectedIntentId, expectedBlockData);
        if (!observation.threePointsProved(expectedMirrorGen, expectedIntentId, expectedBlockData)) {
            throw new IllegalArgumentException(
                    "reader observation does not prove the expected after-image (block="
                            + observed.observedBlockMatches()
                            + ", mirror=" + observed.observedMirrorGenMatches()
                            + ", intent=" + observed.observedIntentMatches()
                            + ", pdcDecoded=" + observation.pdcDecoded()
                            + ", sectionProved=" + observation.sectionProved()
                            + ", chunkPosMatches=" + observation.chunkPosMatches() + ")");
        }
        return successAfterImage(observation.chunkX(), observation.chunkZ(), expectedMirrorGen,
                expectedIntentId, expectedBlockData, observed);
    }

    public static RegionMcaProof noEffectUnmanaged(
            int chunkX, int chunkZ, String vanillaBlockData, ObservedProof observed) {
        Objects.requireNonNull(observed, "observed");
        if (!observed.threePointsProved()) {
            throw new IllegalArgumentException(
                    "no-effect unmanaged proof requires all three observed matches");
        }
        return new RegionMcaProof(chunkX, chunkZ, 0L, null, vanillaBlockData,
                true, observed.observedBlockMatches(), observed.observedMirrorGenMatches(),
                observed.observedIntentMatches(), ProofKind.NO_EFFECT_UNMANAGED);
    }

    public static RegionMcaProof noEffectManaged(
            int chunkX, int chunkZ, long existingMirrorGen, String existingIntentId,
            String beforeBlockData, ObservedProof observed) {
        Objects.requireNonNull(observed, "observed");
        if (!observed.threePointsProved()) {
            throw new IllegalArgumentException(
                    "no-effect managed proof requires all three observed matches");
        }
        return new RegionMcaProof(chunkX, chunkZ, existingMirrorGen, existingIntentId,
                beforeBlockData, true, observed.observedBlockMatches(),
                observed.observedMirrorGenMatches(), observed.observedIntentMatches(),
                ProofKind.NO_EFFECT_MANAGED);
    }

    public boolean isSuccessAfterImage() {
        return kind == ProofKind.SUCCESS_AFTER_IMAGE;
    }

    public boolean isNoEffect() {
        return kind != ProofKind.SUCCESS_AFTER_IMAGE;
    }

    /** True only when the three observed matches were all present at mint time. */
    public boolean observedThreePointsMatch() {
        return observedBlockMatches && observedMirrorGenMatches && observedIntentMatches;
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("chunkX", (long) chunkX);
        map.put("chunkZ", (long) chunkZ);
        map.put("mirrorGen", mirrorGen);
        map.put("intentId", intentId);
        map.put("blockData", blockData);
        map.put("threePointsProved", threePointsProved);
        map.put("observedBlockMatches", observedBlockMatches);
        map.put("observedMirrorGenMatches", observedMirrorGenMatches);
        map.put("observedIntentMatches", observedIntentMatches);
        map.put("kind", kind.name());
        return map;
    }
}
