package dev.fugu.api.delivery;

import dev.fugu.contracts.codec.Sha256;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Disk read-back verifier for world-chunk container mutations (B-238 design §7.3).
 *
 * <p>Implemented in {@code fugu-core-plugin} ({@code PaperWorldChunkSaveVerifier}): after {@code
 * world.save()}, the implementation re-reads the target chunk's block-entity {@code Items} NBT
 * from the region file {@code region/r.<rx>.<rz>.mca} on a dedicated worker and compares canonical
 * slot fingerprints. A live-inventory match alone never yields a proof; read-back failure or
 * mismatch completes with {@link Optional#empty()} so the caller keeps the operation unpaid and
 * quarantined instead of guessing.
 */
public interface WorldChunkSaveVerifier {

    /**
     * Verifies that the on-disk chunk image already reflects {@code afterSlotFingerprintsBySlot}
     * and, only on an exact read-back match, returns the {@code save_proof_id} binding.
     */
    default CompletableFuture<Optional<SaveProof>> verifyChunkSaveAsync(ChunkSaveRequest request) {
        throw new UnsupportedOperationException("verifyChunkSaveAsync");
    }

    /**
     * Canonical {@code save_proof_id} formula (design §7.3):
     * {@code hex(opId|world|chunkX|chunkZ|chestPos|afterSlotFingerprints|regionFileMtimeMs)}.
     * {@code afterSlotFingerprints} is the caller's canonical string form of the after-image
     * fingerprints, identical to the one persisted in the sell journal.
     */
    static String computeSaveProofId(
            String opId,
            String worldName,
            int chunkX,
            int chunkZ,
            String chestPos,
            String afterSlotFingerprints,
            long regionFileMtimeMs) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(worldName, "worldName");
        Objects.requireNonNull(chestPos, "chestPos");
        Objects.requireNonNull(afterSlotFingerprints, "afterSlotFingerprints");
        return Sha256.hexOfUtf8(
                opId
                        + "|"
                        + worldName
                        + "|"
                        + chunkX
                        + "|"
                        + chunkZ
                        + "|"
                        + chestPos
                        + "|"
                        + afterSlotFingerprints
                        + "|"
                        + regionFileMtimeMs);
    }

    /** One chunk read-back verification request: non-loaded chunks must be rejected by the implementation. */
    record ChunkSaveRequest(
            String opId,
            String worldName,
            int chunkX,
            int chunkZ,
            String chestPos,
            Map<Integer, String> afterSlotFingerprintsBySlot) {

        public ChunkSaveRequest {
            if (opId == null || opId.isBlank()) {
                throw new IllegalArgumentException("opId must not be blank");
            }
            if (worldName == null || worldName.isBlank()) {
                throw new IllegalArgumentException("worldName must not be blank");
            }
            if (chestPos == null || chestPos.isBlank()) {
                throw new IllegalArgumentException("chestPos must not be blank");
            }
            afterSlotFingerprintsBySlot =
                    afterSlotFingerprintsBySlot == null
                            ? Map.of()
                            : Map.copyOf(afterSlotFingerprintsBySlot);
        }
    }

    /** Successful disk read-back proof. {@code saveProofId} is persisted in the sell journal (v2). */
    record SaveProof(
            String saveProofId,
            String opId,
            String worldName,
            int chunkX,
            int chunkZ,
            String chestPos,
            long regionFileMtimeMs,
            String afterSlotFingerprintsSha256) {

        public SaveProof {
            if (saveProofId == null || saveProofId.isBlank()) {
                throw new IllegalArgumentException("saveProofId must not be blank");
            }
            Objects.requireNonNull(opId, "opId");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(chestPos, "chestPos");
            Objects.requireNonNull(afterSlotFingerprintsSha256, "afterSlotFingerprintsSha256");
        }

        public boolean isConfirmed() {
            return !saveProofId.isBlank();
        }
    }
}
