package dev.fugu.companion.bridge;

import java.util.Objects;

/** Read-only HUD projection pushed to Companion clients. */
public record HudModel(String playerId, String balanceMajorExact, double tps, long controlEpoch) {
    public HudModel {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(balanceMajorExact, "balanceMajorExact");
        if (controlEpoch < 1L) {
            throw new IllegalArgumentException("controlEpoch must be >= 1");
        }
    }
}
