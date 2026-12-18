package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Shared B-238 test wiring: fake plugin principals, an in-memory journal reader, full claim flow. */
public final class B238ClaimTestSupport {
    public static final CurrencyId COIN = new CurrencyId("fugu_coin");
    public static final String CHECKPOINT = "cp-test";
    public static final String SAVED_DAT_SHA = "e".repeat(64);

    // Fake plugin instances whose simple names carry the owner fragments the Core checks.
    public static final class FuguVillagerBridgePlugin {}

    public static final class FuguLoungePlugin {}

    public static final class FuguMinionBridgePlugin {}

    public static final class FuguCorePlugin {}

    public record Principals(
            PrincipalHandle villager, PrincipalHandle lounge, PrincipalHandle minion, PrincipalHandle core) {}

    public record GrantedEntitlement(EntitlementId entitlementId, String operationId, String payloadJson) {}

    public static final class FakeJournalReader implements ClaimProofJournalReader {
        public volatile boolean ok = true;
        public volatile long minOps = 0L;
        public final Map<String, ClaimProofRecord> records = new ConcurrentHashMap<>();

        @Override
        public RestoreLedgerVerification verifyRestoreLedgerOnStartup(
                String deploymentId, int coreSchemaVersion, String currentCoreDbSha256, long currentCoreOperationsCount) {
            return currentCoreOperationsCount < minOps || !ok
                    ? RestoreLedgerVerification.failed("fake-ledger-closed")
                    : RestoreLedgerVerification.ok(1L, minOps, CHECKPOINT);
        }

        @Override
        public RestoreLedgerVerification verifyRestoreLedgerForClaim(
                String deploymentId, int coreSchemaVersion, long currentCoreOperationsCount) {
            return currentCoreOperationsCount < minOps || !ok
                    ? RestoreLedgerVerification.failed("fake-ledger-closed")
                    : RestoreLedgerVerification.ok(1L, minOps, CHECKPOINT);
        }

        @Override
        public CompletableFuture<Optional<ClaimProofRecord>> lookupProofAsync(ClaimAttemptId claimAttemptId) {
            return CompletableFuture.completedFuture(Optional.ofNullable(records.get(claimAttemptId.value())));
        }

        public void putRecord(ClaimProofRecord record) {
            records.put(record.claimAttemptId().value(), record);
        }
    }

    private B238ClaimTestSupport() {}

    public static ControlContext activate(FuguCore core, DeploymentId deployment, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane().adoptContract(new ControlPlaneService.AdoptRequest(deployment, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }

    public static Principals registerPrincipals(FuguCore core) {
        var auth = core.operationAuthorizationCore();
        return new Principals(
                auth.registerPrincipal(new FuguVillagerBridgePlugin()),
                auth.registerPrincipal(new FuguLoungePlugin()),
                auth.registerPrincipal(new FuguMinionBridgePlugin()),
                auth.registerPrincipal(new FuguCorePlugin()));
    }

    public static long joinPlayer(FuguCore core, PlayerId player) {
        return core.controlRegistry().recordPlayerJoin(player.value());
    }

    public static ClaimReservationToken reservation(
            FuguCore core, PrincipalHandle principal, PlayerId player, EntitlementId entitlement, ControlContext ctx) {
        long epoch = core.controlRegistry().currentConnectionEpoch(player.value())
                .orElseGet(() -> joinPlayer(core, player));
        return core.operationAuthorizationCore()
                .issueClaimReservationToken(principal, player, entitlement, epoch, ctx);
    }

    public static GrantedEntitlement grantReward(FuguCore core, ControlContext ctx, PlayerId player, String key) {
        return grantReward(core, ctx, player, key, "{\"id\":\"minecraft:diamond\"}");
    }

    public static GrantedEntitlement grantReward(
            FuguCore core, ControlContext ctx, PlayerId player, String key, String payloadJson) {
        OperationService.OperationResult reward = core.operations().executeReward(
                new OperationService.RewardOperationRequest(
                        new IdempotencyKey(key), player, Money.ofMinor(COIN, 100L), "item", payloadJson, ctx));
        assertEquals(FuguErrorCode.OK, reward.errorCode());
        return new GrantedEntitlement(
                new EntitlementId(reward.entitlementId().orElseThrow()),
                reward.operationId().orElseThrow().value(),
                payloadJson);
    }

    public static String datasetFingerprint(String deploymentId) {
        return ClaimProofJournalReader.datasetFingerprintSha256(deploymentId, 1L, 1L, CHECKPOINT, 15);
    }

    public static ClaimAttemptIntent intent(
            ClaimAttemptId attempt, EntitlementId entitlement, PlayerId player, String operationId,
            String payloadJson, String deploymentId) {
        return new ClaimAttemptIntent(
                attempt, entitlement, player, operationId, Sha256.hexOfUtf8(payloadJson),
                5L, 6L, 3L, 1L, 4L, "[]", "b".repeat(64), CHECKPOINT, datasetFingerprint(deploymentId),
                ClaimAttemptIntent.IntentPhase.FIXED);
    }

    public static ClaimProofJournalReader.ClaimProofRecord provenRecord(
            ClaimAttemptId attempt, EntitlementId entitlement, PlayerId player, String operationId,
            String payloadJson, String deploymentId, String stage) {
        ClaimAttemptIntent intent = intent(attempt, entitlement, player, operationId, payloadJson, deploymentId);
        return new ClaimProofJournalReader.ClaimProofRecord(
                attempt, entitlement, operationId, player.value(), intent.payloadSha256(),
                intent.expectedSaveGen(), SAVED_DAT_SHA, stage,
                CHECKPOINT, intent.datasetFingerprintSha256());
    }

    public static ClaimProofToken issueProof(
            FuguCore core, Principals principals, ControlContext ctx, PlayerId player,
            GrantedEntitlement granted, ClaimAttemptId attempt, String deploymentId) {
        ClaimAttemptIntent intent = intent(
                attempt, granted.entitlementId(), player, granted.operationId(), granted.payloadJson(), deploymentId);
        var request = new ClaimProofToken.ProofRequest(
                player.value(), granted.entitlementId(), attempt, granted.operationId(),
                intent.payloadSha256(), intent.expectedSaveGen(), SAVED_DAT_SHA,
                CHECKPOINT, intent.datasetFingerprintSha256(), ctx);
        return core.operationAuthorizationCore().issueClaimProofToken(principals.core(), request);
    }

    /** Runs start -> intent -> grant -> proven journal -> proof token -> complete, asserting each step. */
    public static DeliveryService.ClaimResult completeClaimFully(
            FuguCore core, ControlContext ctx, Principals principals, FakeJournalReader reader,
            PlayerId player, GrantedEntitlement granted, String deploymentId) throws Exception {
        ClaimReservationToken token = reservation(core, principals.villager(), player, granted.entitlementId(), ctx);
        DeliveryService.StartClaimResult started = core.delivery().startClaimAsync(
                        new DeliveryService.StartClaimRequest(
                                player, granted.entitlementId(), ctx, token, Set.of(), Set.of(), Set.of()))
                .get(10, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
        ClaimAttemptId attempt = started.attemptIdOrNull();
        ClaimAttemptIntent intent = intent(
                attempt, granted.entitlementId(), player, granted.operationId(), granted.payloadJson(), deploymentId);
        var intentResult = core.delivery().recordClaimIntentAsync(
                        new DeliveryService.RecordClaimIntentRequest(attempt, token, intent, ctx))
                .get(10, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.INTENT_FIXED, intentResult.outcome());
        var grantResult = core.delivery().grantClaimStartAsync(
                        new DeliveryService.GrantClaimStartRequest(
                                player, granted.entitlementId(), attempt, intent.expectedSlotDeltasSha256(),
                                CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                .get(10, TimeUnit.SECONDS);
        assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED, grantResult.outcome());
        reader.putRecord(provenRecord(
                attempt, granted.entitlementId(), player, granted.operationId(), granted.payloadJson(),
                deploymentId, "PROVEN_PENDING_CORE"));
        ClaimProofToken proof = issueProof(core, principals, ctx, player, granted, attempt, deploymentId);
        return core.delivery().completeClaimAsync(
                        new DeliveryService.CompleteClaimRequest(
                                player, granted.entitlementId(), attempt, ctx, proof))
                .get(10, TimeUnit.SECONDS);
    }

    public static void assertOk(Object errorCode) {
        assertTrue(errorCode == FuguErrorCode.OK);
    }
}
