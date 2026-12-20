package dev.fugu.qol.feature.loader;

import java.util.UUID;

/**
 * Minimal protection port for Q-22 (§4.3). The production adapter delegates to
 * {@code ProtectedBlockQuerySpi} (and treats anything other than a proven-unowned verdict as a
 * denial). The fail-closed default denies everything, so placing/refuelling/breaking never
 * proceeds on an unknown protection state.
 */
public interface LoaderProtectionPort {

    enum Verdict {
        PROVEN_UNOWNED,
        DENIED_OR_UNKNOWN
    }

    Verdict queryBlock(UUID worldUuid, int blockX, int blockY, int blockZ);

    default boolean isProvenUnowned(UUID worldUuid, int blockX, int blockY, int blockZ) {
        return worldUuid != null && queryBlock(worldUuid, blockX, blockY, blockZ) == Verdict.PROVEN_UNOWNED;
    }

    /** Fail-closed default: every query is {@code DENIED_OR_UNKNOWN}. */
    static LoaderProtectionPort failClosed() {
        return (worldUuid, blockX, blockY, blockZ) -> Verdict.DENIED_OR_UNKNOWN;
    }
}
