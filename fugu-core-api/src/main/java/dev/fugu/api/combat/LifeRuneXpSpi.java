package dev.fugu.api.combat;

import java.util.UUID;

/**
 * Pure-Java life-rune XP grant SPI (no Bukkit/Paper types, no nested types).
 *
 * <p>{@link #grantLifeRuneXp} is a fire-and-forget grant: the receiver deduplicates per activity
 * (by {@code operationId} for the player) and grants nothing when unsupported. Callers must use
 * it only for activities not already covered by the rune listener, so life XP is never counted
 * twice. The default {@link #NOOP} grants nothing.
 */
public interface LifeRuneXpSpi {

    /** Default unconfigured provider: grants nothing. */
    LifeRuneXpSpi NOOP = new LifeRuneXpSpi() {};

    /**
     * Grants {@code baseXp} rune XP to {@code playerId} for one deduplicated operation.
     * Implementations must be idempotent for repeated {@code (playerId, operationId)} calls and
     * must not throw for ordinary delivery; the default {@link #NOOP} does nothing.
     */
    default void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey, String operationId) {
        // no-op by default
    }
}
