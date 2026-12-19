package dev.fugu.api.actionbar;

import java.util.Objects;
import java.util.UUID;

/**
 * Reference to one concrete login connection of a player (B-272).
 *
 * <p>A {@code SessionRef} binds the player UUID, the per-login generation assigned by FuguCore at
 * join time, and the FuguCore enable generation that minted it. Equality covers all three fields,
 * so a delayed quit/clear for an older login generation can never address a newer connection of
 * the same player, and a reference minted by a previous enable cycle never matches the current
 * arbiter.
 */
public record SessionRef(UUID playerId, long loginGeneration, long enableGeneration) {
    public SessionRef {
        Objects.requireNonNull(playerId, "playerId");
    }

    /** Returns a reference to the same login but with the given enable generation. */
    public SessionRef withEnableGeneration(long newEnableGeneration) {
        return new SessionRef(playerId, loginGeneration, newEnableGeneration);
    }
}
