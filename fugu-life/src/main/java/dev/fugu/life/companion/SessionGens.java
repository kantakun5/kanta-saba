package dev.fugu.life.companion;

import java.util.Objects;
import java.util.UUID;

/**
 * Server-side session/world generations for one player (spec 3.6.1/3.6.3):
 * {@code sessionGen} starts at 1 and only increases on an explicit session
 * reset; {@code worldTransitionGen} starts at 1 and only increases when the
 * player's world actually changes (same-world notifications keep it).
 */
public record SessionGens(UUID playerId, UUID worldId, long sessionGen, long worldTransitionGen) {

    public SessionGens {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        if (sessionGen < 1L || worldTransitionGen < 1L) {
            throw new IllegalArgumentException("generations must be >= 1");
        }
    }
}
