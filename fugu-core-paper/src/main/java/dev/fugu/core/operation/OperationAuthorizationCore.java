package dev.fugu.core.operation;

import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.migration.MigrationRunner;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Core implementation of {@link OperationAuthorizationService} (B-238 design §3.1): issues
 * HMAC-sealed authorized-operation / claim-reservation / claim-proof tokens against the shared
 * {@link CoreOperationControlRegistry}. Scope ownership is enforced here (charge ≠ abort ≠
 * migration); the emergency switch and provider epochs are re-verified again by the Core writer at
 * TX begin, so a token issued before a stop can never charge after it.
 */
public final class OperationAuthorizationCore implements OperationAuthorizationService {

    private final CoreOperationControlRegistry registry;
    private final SingleWriterSqliteEngine engine;
    private final ControlPlane controlPlane;
    private volatile ClaimProofJournalReader claimProofJournalReader;

    public OperationAuthorizationCore(CoreOperationControlRegistry registry) {
        this(registry, null, null);
    }

    public OperationAuthorizationCore(CoreOperationControlRegistry registry, SingleWriterSqliteEngine engine) {
        this(registry, engine, null);
    }

    public OperationAuthorizationCore(
            CoreOperationControlRegistry registry,
            SingleWriterSqliteEngine engine,
            ControlPlane controlPlane) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.engine = engine;
        this.controlPlane = controlPlane;
    }

    public CoreOperationControlRegistry registry() {
        return registry;
    }

    public void setClaimProofJournalReader(ClaimProofJournalReader reader) {
        this.claimProofJournalReader = reader;
    }

    public ClaimProofJournalReader claimProofJournalReader() {
        return claimProofJournalReader;
    }

    // -------------------------------------------------------------------------------------------------
    // Principals / connection epochs / NPC mirror / provider invalidation
    // -------------------------------------------------------------------------------------------------

    @Override
    public PrincipalHandle registerPrincipal(Object pluginInstance) {
        return registry.registerPrincipal(pluginInstance);
    }

    /** For a wrapper (FuguCorePlugin service impl) that already captured the external caller class. */
    public PrincipalHandle registerPrincipalVerified(Object pluginInstance, Class<?> directCaller) {
        return registry.registerPrincipalVerified(pluginInstance, directCaller);
    }

    public void revokePrincipal(PrincipalHandle principal) {
        registry.revokePrincipal(principal);
    }

    @Override
    public OptionalLong currentConnectionEpoch(UUID playerId) {
        return registry.currentConnectionEpoch(playerId);
    }

    @Override
    public long currentCoreControlEpoch() {
        return registry.coreControlEpoch();
    }

    @Override
    public long currentProviderEpoch(String providerId) {
        return registry.providerEpoch(providerId);
    }

    @Override
    public void syncNpcAuthority(PrincipalHandle principal, TraderStateService.CoreNpcAuthority authority) {
        requireOwner(principal, "FuguVillagerBridge", "syncNpcAuthority");
        registry.syncNpcAuthority(authority);
    }

    @Override
    public void invalidateProvider(PrincipalHandle principal, String providerId) {
        requireOwner(principal, "FuguVillagerBridge", "invalidateProvider");
        registry.invalidateProvider(providerId);
    }

    // -------------------------------------------------------------------------------------------------
    // Authorized operation tokens (scope separation)
    // -------------------------------------------------------------------------------------------------

    @Override
    public AuthorizedOperationToken issueAuthorizedOperationToken(
            PrincipalHandle principal,
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long ttlMillis) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(contract, "contract");
        switch (scope) {
            case CHARGE_NEW_PURCHASE -> issueCharge(principal, contract, providerIdOrNull,
                    expectedProviderEpoch, expectedCoreControlEpoch, ttlMillis);
            case ABORT_EXISTING_CONTRACT -> requireOwner(
                    principal, ownerForKind(contract.kind()), "issueAuthorizedOperationToken(ABORT)");
            case LEGACY_MIGRATION_ENTITLEMENT -> {
                requireOwner(principal, "FuguLounge", "issueAuthorizedOperationToken(LEGACY_MIGRATION)");
                if (contract.kind() != ExpectedOperationContract.Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT) {
                    throw new SecurityException(
                            "LEGACY_MIGRATION_ENTITLEMENT scope requires a LEGACY_LOUNGE_MIGRATION_ENTITLEMENT contract");
                }
            }
        }
        return registry.issueAuthorizedOperationToken(
                scope, contract, providerIdOrNull, expectedProviderEpoch, expectedCoreControlEpoch, ttlMillis);
    }

    private void issueCharge(
            PrincipalHandle principal,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long ttlMillis) {
        requireOwner(principal, ownerForKind(contract.kind()), "issueAuthorizedOperationToken(CHARGE)");
        if (contract.kind() == ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT) {
            if (!registry.isGlobalEquipmentPurchasesEnabled()) {
                throw new SecurityException("equipment purchases are stopped; CHARGE_NEW_PURCHASE refused");
            }
            if (expectedCoreControlEpoch != registry.coreControlEpoch()) {
                throw new SecurityException("coreControlEpoch mismatch at CHARGE issuance");
            }
            if (providerIdOrNull == null) {
                throw new SecurityException("CHARGE_NEW_PURCHASE for equipment requires a provider binding");
            }
            if (!registry.isProviderActive(providerIdOrNull, expectedProviderEpoch)) {
                throw new SecurityException("provider inactive or epoch mismatch at CHARGE issuance: " + providerIdOrNull);
            }
        }
        if (ttlMillis <= 0L) {
            throw new IllegalArgumentException("ttlMillis must be positive");
        }
    }

    /** Owning plugin (exact {@code plugin.yml} name) per contract kind, per design §3.1 permission table. */
    public static String ownerForKind(ExpectedOperationContract.Kind kind) {
        return switch (kind) {
            case EQUIPMENT_SINK_ENTITLEMENT, TRADER_SELL_SOURCE -> "FuguVillagerBridge";
            case LEGACY_LOUNGE_SINK, LEGACY_SOURCE_REFUND, LEGACY_LOUNGE_MIGRATION_ENTITLEMENT -> "FuguLounge";
            case MINION_SELL_SOURCE -> "FuguMinionBridge";
        };
    }

    private void requireOwner(PrincipalHandle principal, String ownerFragment, String action) {
        registry.requirePrincipal(principal);
        if (!registry.isPrincipalOwner(principal, ownerFragment)) {
            throw new SecurityException(
                    action + " requires the " + ownerFragment + " principal, got "
                            + registry.principalPluginSimpleName(principal));
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Claim reservation tokens (60s TTL, bound to player/entitlement/connection/control epochs)
    // -------------------------------------------------------------------------------------------------

    @Override
    public ClaimReservationToken issueClaimReservationToken(
            PrincipalHandle principal,
            PlayerId playerId,
            EntitlementId entitlementId,
            long connectionEpoch,
            ControlContext controlContext) {
        registry.requirePrincipal(principal);
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        OptionalLong current = registry.currentConnectionEpoch(playerId.value());
        if (current.isEmpty()) {
            throw new SecurityException("player has no Core-owned connection epoch (offline or never joined)");
        }
        if (current.getAsLong() != connectionEpoch) {
            throw new SecurityException("connectionEpoch does not match the Core-owned current epoch");
        }
        return registry.issueClaimReservationToken(playerId, entitlementId, connectionEpoch);
    }

    // -------------------------------------------------------------------------------------------------
    // Claim proof tokens (Core-internal only; journal original + restore generation re-verified)
    // -------------------------------------------------------------------------------------------------

    @Override
    public ClaimProofToken issueClaimProofToken(PrincipalHandle principal, ClaimProofToken.ProofRequest request) {
        Objects.requireNonNull(request, "request");
        registry.requirePrincipal(principal);
        if (!registry.isPrincipalOwner(principal, "FuguCore")) {
            throw new SecurityException("claim proof tokens are Core-internal (FuguCorePlugin principal only)");
        }
        if (engine == null) {
            throw new SecurityException("claim proof issuance requires the Core engine");
        }
        ClaimProofJournalReader reader = claimProofJournalReader;
        if (reader == null) {
            throw new SecurityException("claim proof journal reader is not wired; failing closed");
        }

        // Writer snapshot first (released before any journal wait, per design §3.1 Step 1/2 split).
        ProofSnapshot snapshot =
                engine.submitAndJoin(() -> {
                    if (controlPlane != null) {
                        controlPlane.fenceStaleOrThrow(request.controlContext());
                    }
                    return loadProofSnapshot(request);
                });

        ClaimProofJournalReader.ClaimProofRecord record;
        try {
            Optional<ClaimProofJournalReader.ClaimProofRecord> found =
                    reader.lookupProofAsync(request.claimAttemptId()).get(10, TimeUnit.SECONDS);
            if (found.isEmpty()) {
                throw new SecurityException("no claim-proof journal original for attempt");
            }
            record = found.get();
        } catch (SecurityException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SecurityException("claim-proof journal lookup failed: " + ex.getMessage());
        }
        if (!record.isProvenPendingCore()
                || !record.claimAttemptId().equals(request.claimAttemptId())
                || !record.entitlementId().equals(request.entitlementId())
                || !record.operationId().equals(request.operationId())
                || !record.playerUuid().equals(request.playerUuid())
                || !record.payloadSha256().equals(request.payloadSha256())
                || record.saveGeneration() != request.saveGeneration()
                || !record.savedDatSha256().equals(request.savedDatSha256())
                || !Objects.equals(record.restoreCheckpointIdOrNull(), request.restoreCheckpointId())
                || !Objects.equals(record.datasetFingerprintSha256OrNull(), request.datasetFingerprintSha256())) {
            throw new SecurityException("claim-proof journal original does not match the proof request");
        }

        ClaimProofJournalReader.RestoreLedgerVerification verification;
        try {
            verification = reader.verifyRestoreLedgerForClaim(
                    request.controlContext().deploymentId().value(),
                    MigrationRunner.MAX_SCHEMA_VERSION,
                    snapshot.operationsCount());
        } catch (RuntimeException ex) {
            throw new SecurityException("restore ledger verification failed: " + ex.getMessage());
        }
        if (verification == null || !verification.ok()) {
            throw new SecurityException("restore ledger verification failed closed");
        }
        if (verification.restoreCheckpointIdOrNull() != null
                && !verification.restoreCheckpointIdOrNull().equals(request.restoreCheckpointId())) {
            throw new SecurityException("restore checkpoint mismatch");
        }
        return registry.sealClaimProofToken(request);
    }

    private ProofSnapshot loadProofSnapshot(ClaimProofToken.ProofRequest request) throws SQLException {
        String entitlementId = request.entitlementId().value();
        String playerId = request.playerUuid();
        String operationId;
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        "SELECT operation_id, player_id, status FROM entitlements WHERE entitlement_id = ?")) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SecurityException("entitlement not found for claim proof");
                }
                operationId = rs.getString(1);
                if (!playerId.equals(rs.getString(2))) {
                    throw new SecurityException("entitlement player mismatch for claim proof");
                }
            }
        }
        if (!operationId.equals(request.operationId())) {
            throw new SecurityException("entitlement operation mismatch for claim proof");
        }
        // Intent must be START_GRANTED with exactly the requested bindings.
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        """
                        SELECT player_id, operation_id, payload_sha256, expected_save_gen,
                               restore_checkpoint_id, dataset_fingerprint_sha256, intent_phase
                        FROM claim_attempt_intents WHERE claim_attempt_id = ?
                        """)) {
            ps.setString(1, request.claimAttemptId().value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SecurityException("claim intent not found for claim proof");
                }
                if (!"START_GRANTED".equals(rs.getString(7))
                        || !playerId.equals(rs.getString(1))
                        || !operationId.equals(rs.getString(2))
                        || !request.payloadSha256().equals(rs.getString(3))
                        || rs.getLong(4) != request.saveGeneration()
                        || !request.restoreCheckpointId().equals(rs.getString(5))
                        || !request.datasetFingerprintSha256().equals(rs.getString(6))) {
                    throw new SecurityException("claim intent does not match the proof request (phase/bindings)");
                }
            }
        }
        // Attempt row must still be the same player/entitlement and non-terminal.
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        "SELECT entitlement_id, player_id, status FROM claim_attempts WHERE claim_attempt_id = ?")) {
            ps.setString(1, request.claimAttemptId().value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()
                        || !entitlementId.equals(rs.getString(1))
                        || !playerId.equals(rs.getString(2))
                        || "CLAIMED".equals(rs.getString(3))
                        || "QUARANTINED".equals(rs.getString(3))) {
                    throw new SecurityException("claim attempt missing or terminal for claim proof");
                }
            }
        }
        long opsCount;
        try (ResultSet rs = engine.connection().createStatement()
                .executeQuery("SELECT COUNT(*) FROM operations")) {
            rs.next();
            opsCount = rs.getLong(1);
        }
        return new ProofSnapshot(opsCount);
    }

    private record ProofSnapshot(long operationsCount) {}
}
