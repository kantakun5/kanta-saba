package dev.fugu.api.qol;

import java.util.UUID;

/**
 * Death context handed to {@link PlayerActionGuardSpi#evaluateRespawnRight}.
 *
 * @param deathWorldId world where the player died; may be {@code null} when unknown
 * @param respawnWorldId world the player would respawn in under the vanilla/default destination;
 *     may be {@code null} when unknown (for example when no bed/anchor/world spawn is known). This
 *     coexists with {@code deathWorldId}: providers deciding whether they will override the
 *     destination need both the death location and the would-be respawn location.
 */
public record RespawnContext(
        UUID deathWorldId,
        int deathX,
        int deathY,
        int deathZ,
        UUID respawnWorldId,
        boolean bedSpawn,
        boolean anchorSpawn) {

    /** Backwards-compatible constructor without a known respawn world ({@code respawnWorldId == null}). */
    public RespawnContext(
            UUID deathWorldId, int deathX, int deathY, int deathZ, boolean bedSpawn, boolean anchorSpawn) {
        this(deathWorldId, deathX, deathY, deathZ, null, bedSpawn, anchorSpawn);
    }
}
