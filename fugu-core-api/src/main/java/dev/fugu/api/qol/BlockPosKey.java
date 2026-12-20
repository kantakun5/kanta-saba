package dev.fugu.api.qol;

import java.util.Objects;
import java.util.UUID;

/** Immutable block position key bound to a world id. */
public record BlockPosKey(UUID worldId, int x, int y, int z) {
    public BlockPosKey {
        Objects.requireNonNull(worldId, "worldId");
    }
}
