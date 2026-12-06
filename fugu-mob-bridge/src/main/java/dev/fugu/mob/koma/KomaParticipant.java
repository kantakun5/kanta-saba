package dev.fugu.mob.koma;

import java.util.Objects;
import java.util.UUID;

/** Eligible participant in a Koma Battle, with win-weight and optional MVP badge. */
public record KomaParticipant(UUID playerId, String playerName, double weight, String mvpLabel) {
    public KomaParticipant {
        Objects.requireNonNull(playerId, "playerId");
        playerName =
                (playerName == null || playerName.isBlank())
                        ? playerId.toString().substring(0, 8)
                        : playerName;
        weight = Double.isFinite(weight) ? Math.max(0.1, weight) : 0.1;
        if (mvpLabel != null && mvpLabel.isBlank()) {
            mvpLabel = null;
        }
    }
}
