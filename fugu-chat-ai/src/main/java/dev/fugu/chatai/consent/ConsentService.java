package dev.fugu.chatai.consent;

import dev.fugu.chatai.ChatAiConfig;
import dev.fugu.chatai.store.ChatAiDatabase;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Consent lifecycle (additional-design section 1): single-use 300-second chat-button nonces
 * bound to player, login generation, latest policy hash and selected categories; grant/deny
 * handling; durable revocation that needs only the player's identity (never use permission or
 * a running route) and is never resurrected after restart/reload without authoritative proof.
 */
public final class ConsentService {

    /** One-time challenge. The nonce is redacted from {@link #toString()} and never logged. */
    public record Challenge(
            String nonce,
            ConsentPolicy.Policy policy,
            Set<ConsentPolicy.Category> selectedCategories,
            Instant expiresAt) {
        public Challenge {
            selectedCategories =
                    selectedCategories == null ? Set.of() : Set.copyOf(selectedCategories);
        }

        @Override
        public String toString() {
            return "ConsentChallenge(redacted)";
        }
    }

    public record Status(
            ConsentPolicy.Policy policy,
            String consentId,
            Instant grantedAt,
            Instant expiresAt,
            boolean revoked) {}

    private final ChatAiConfig config;
    private final ConsentPolicy policyFactory;
    private final ChatAiDatabase database;

    public ConsentService(ChatAiConfig config, ConsentPolicy policyFactory, ChatAiDatabase database) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.policyFactory = policyFactory;
        this.database = database;
    }

    /** Issues a fresh single-use nonce for the exact policy and category selection shown. */
    public Challenge issueChallenge(
            UUID playerId,
            long loginGeneration,
            ConsentPolicy.Policy policy,
            Set<ConsentPolicy.Category> selectedCategories,
            Instant now) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Consumes the nonce and durably stores consent. Returns true only after both the single
     * use and the persistence have succeeded for the same player, connection generation,
     * unexpired nonce and latest policy.
     */
    public boolean grant(UUID playerId, long loginGeneration, String nonce, ConsentPolicy.Policy currentPolicy, Instant now) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Records denial and invalidates that guidance nonce. Guidance only, never consent. */
    public boolean deny(UUID playerId, long loginGeneration, String nonce, Instant now) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Durably revokes every consent of this player. Identity-only: no use-permission or
     * route-on requirement. Returns true only after durable persistence; false keeps the
     * fail-closed (revoked/unknown) state and sends no success notice.
     */
    public boolean revokeAll(UUID playerId, Instant now) {
        return false;
    }

    public Optional<Status> currentStatus(UUID playerId, ConsentPolicy.Policy currentPolicy) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** True only for an unexpired, unrevoked consent whose hash matches {@code policy}. */
    public boolean hasValidConsent(UUID playerId, ConsentPolicy.Policy policy, Instant now) {
        return false;
    }

    /** Drops outstanding nonces for a player (re-guidance, disconnect, reload, revoke). */
    public void invalidateChallenges(UUID playerId) {
        // L0 skeleton: no challenges are issued yet.
    }

    public ChatAiConfig config() {
        return config;
    }
}
