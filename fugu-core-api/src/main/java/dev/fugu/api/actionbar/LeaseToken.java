package dev.fugu.api.actionbar;

import java.util.Objects;
import java.util.UUID;

/**
 * Opaque operation token for one accepted action-bar lease (B-272).
 *
 * <p>The token is bound to the player, login generation, enable generation and owner display
 * name of the lease that minted it. It is an operation credential for {@code renew}/{@code
 * release} only; it is not the human-readable lease ID shown by {@link ActionBarStatus}. {@link
 * #toString()} never exposes the internal token value, and equality is value-based over the full
 * binding so a token minted for another connection or enable cycle never matches.
 */
public final class LeaseToken {
    private final UUID value;
    private final UUID playerId;
    private final long loginGeneration;
    private final long enableGeneration;
    private final String owner;

    LeaseToken(UUID value, UUID playerId, long loginGeneration, long enableGeneration, String owner) {
        this.value = Objects.requireNonNull(value, "value");
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.loginGeneration = loginGeneration;
        this.enableGeneration = enableGeneration;
        this.owner = owner == null ? "unknown" : owner;
    }

    /** Mints a fresh token bound to {@code session} for display owner {@code owner}. */
    static LeaseToken issue(SessionRef session, String owner) {
        Objects.requireNonNull(session, "session");
        return new LeaseToken(
                UUID.randomUUID(),
                session.playerId(),
                session.loginGeneration(),
                session.enableGeneration(),
                owner);
    }

    public UUID playerId() {
        return playerId;
    }

    public long loginGeneration() {
        return loginGeneration;
    }

    public long enableGeneration() {
        return enableGeneration;
    }

    public String owner() {
        return owner;
    }

    /** True when this token was minted for exactly {@code session} (all binding fields). */
    public boolean matchesSession(SessionRef session) {
        return session != null
                && playerId.equals(session.playerId())
                && loginGeneration == session.loginGeneration()
                && enableGeneration == session.enableGeneration();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LeaseToken that)) {
            return false;
        }
        return loginGeneration == that.loginGeneration
                && enableGeneration == that.enableGeneration
                && value.equals(that.value)
                && playerId.equals(that.playerId)
                && owner.equals(that.owner);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value, playerId, loginGeneration, enableGeneration, owner);
    }

    @Override
    public String toString() {
        // Deliberately redacted: the internal token value must never reach logs or chat.
        return "ActionBarLeaseToken(redacted)";
    }
}
