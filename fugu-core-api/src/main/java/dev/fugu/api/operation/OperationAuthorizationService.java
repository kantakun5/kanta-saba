package dev.fugu.api.operation;

import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Core-owned authorization entry point (B-238 design §3.1, §3.4.3).
 *
 * <p>Implemented by {@code FuguCorePlugin} against the single {@code CoreOperationControlRegistry}
 * instance. Every method takes a {@link PrincipalHandle} issued by {@link #registerPrincipal}
 * (except the connection-epoch read, which is keyed by player UUID) so no caller-supplied lambda
 * or self-declared plugin name is ever authoritative. New methods are {@code default} so
 * out-of-scope test doubles keep compiling; the unimplemented default throws {@link
 * UnsupportedOperationException} (fail-closed) rather than granting anything.
 */
public interface OperationAuthorizationService {

    /**
     * Verifies a plugin instance (plugin type, {@code PluginManager} registration, enabled state,
     * class loader, and the {@code StackWalker} direct-caller class loader) and issues its {@link
     * PrincipalHandle}. Re-registration of the same instance is rejected; disable revokes the
     * handle immediately.
     */
    default PrincipalHandle registerPrincipal(Object pluginInstance) {
        throw new UnsupportedOperationException("registerPrincipal");
    }

    /**
     * The Core-owned connection epoch for an online player — the single source other plugins must
     * sample. Empty when the player is offline or unknown (callers fail closed).
     */
    default OptionalLong currentConnectionEpoch(UUID playerId) {
        return OptionalLong.empty();
    }

    /**
     * The Core-owned emergency-switch epoch ({@code coreControlEpoch}) — the single source other
     * plugins must sample when binding a {@code CHARGE_NEW_PURCHASE} token. The default {@code 0}
     * matches a freshly booted registry before any switch change.
     */
    default long currentCoreControlEpoch() {
        return 0L;
    }

    /**
     * The Core-owned provider epoch for {@code providerId} (0 for unknown/null providers) — the
     * single source other plugins must sample when binding a charge token to a provider.
     */
    default long currentProviderEpoch(String providerId) {
        return 0L;
    }

    /**
     * Syncs one authoritative NPC registry row into the Core mirror. Restricted to {@code
     * FuguVillagerBridge}; unsynced or deregistered NPCs fail closed at unlock TX begin.
     */
    default void syncNpcAuthority(PrincipalHandle principal, TraderStateService.CoreNpcAuthority authority) {
        throw new UnsupportedOperationException("syncNpcAuthority");
    }

    /**
     * Invalidates one provider in the Core registry (epoch bump + inactive). Restricted to {@code
     * FuguVillagerBridge} acting on catalog reloads; service unregister events reach the same
     * registry directly from {@code FuguCorePlugin}.
     */
    default void invalidateProvider(PrincipalHandle principal, String providerId) {
        throw new UnsupportedOperationException("invalidateProvider");
    }

    /**
     * Mints an HMAC-sealed {@link AuthorizedOperationToken} for {@code scope}. Issuance rules:
     * {@code CHARGE_NEW_PURCHASE} only to {@code FuguVillagerBridge} while purchases are enabled
     * and the provider is active; {@code ABORT_EXISTING_CONTRACT} only to the contract kind's owning
     * plugin against an already fixed contract; {@code LEGACY_MIGRATION_ENTITLEMENT} only to {@code
     * FuguLounge}. The implementation re-checks the principal and scope pairing and throws {@link
     * SecurityException} on any mismatch.
     */
    default AuthorizedOperationToken issueAuthorizedOperationToken(
            PrincipalHandle principal,
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long ttlMillis) {
        throw new UnsupportedOperationException("issueAuthorizedOperationToken");
    }

    /**
     * Issues the 60-second single-use {@link ClaimReservationToken} binding player, entitlement,
     * connection epoch, and core control epoch. The token proves nothing about physical delivery;
     * delivery confirmation requires a {@link ClaimProofToken} from {@link #issueClaimProofToken}.
     */
    default ClaimReservationToken issueClaimReservationToken(
            PrincipalHandle principal,
            PlayerId playerId,
            EntitlementId entitlementId,
            long connectionEpoch,
            ControlContext controlContext) {
        throw new UnsupportedOperationException("issueClaimReservationToken");
    }

    /**
     * Mints a sealed {@link ClaimProofToken} after verifying the request against the {@code
     * PROVEN_PENDING_CORE} journal original and the current restore generation. Core-internal by
     * contract: the implementation throws {@link SecurityException} for any evidence mismatch and
     * never seals caller-invented facts.
     */
    default ClaimProofToken issueClaimProofToken(PrincipalHandle principal, ClaimProofToken.ProofRequest request) {
        throw new UnsupportedOperationException("issueClaimProofToken");
    }
}
