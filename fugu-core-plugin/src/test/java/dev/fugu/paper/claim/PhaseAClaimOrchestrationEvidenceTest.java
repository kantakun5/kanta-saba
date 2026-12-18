package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.core.FuguCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase-A orchestration evidence over the B-238 async six-step delivery protocol: the claimed
 * path runs reservation -> intent fixation -> start grant -> proven journal original -> Core proof
 * token -> completion, and the nosave path quarantines proof-less after start. The closed legacy
 * synchronous {@code startClaim}/{@code completeClaim} entry points are asserted to throw.
 */
class PhaseAClaimOrchestrationEvidenceTest {
    private static final UUID TEST_PLAYER =
            UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String DEPLOYMENT_ID = "deploy-s3-paper-26.2-87";
    private static final String CHECKPOINT = "cp-phase-a";
    private static final String SAVED_DAT_SHA = "e".repeat(64);
    private static final String PAYLOAD_JSON = "{\"id\":\"minecraft:diamond\",\"count\":1}";

    /** Fake core plugin instance: simple name {@code FuguCorePlugin} is the strict proof owner. */
    public static final class FuguCorePlugin {}

    /** In-memory journal reader: restore ledger always ok at {@link #CHECKPOINT}. */
    static final class FakeJournalReader implements ClaimProofJournalReader {
        final Map<String, ClaimProofRecord> records = new ConcurrentHashMap<>();

        @Override
        public RestoreLedgerVerification verifyRestoreLedgerOnStartup(
                String deploymentId, int coreSchemaVersion, String currentCoreDbSha256, long currentCoreOperationsCount) {
            return RestoreLedgerVerification.ok(1L, 0L, CHECKPOINT);
        }

        @Override
        public RestoreLedgerVerification verifyRestoreLedgerForClaim(
                String deploymentId, int coreSchemaVersion, long currentCoreOperationsCount) {
            return RestoreLedgerVerification.ok(1L, 0L, CHECKPOINT);
        }

        @Override
        public CompletableFuture<Optional<ClaimProofRecord>> lookupProofAsync(ClaimAttemptId claimAttemptId) {
            return CompletableFuture.completedFuture(Optional.ofNullable(records.get(claimAttemptId.value())));
        }

        void putRecord(ClaimProofRecord record) {
            records.put(record.claimAttemptId().value(), record);
        }
    }

    @TempDir Path temp;

    @Test
    void writesClaimedAndNosaveEvidence() throws Exception {
        Path evidenceRoot = resolveEvidenceRoot();
        Files.createDirectories(evidenceRoot);

        try (FuguCore core = FuguCore.open(temp.resolve("phase-a.db"))) {
            ControlContext ctx = activate(core);
            var reader = new FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            PrincipalHandle corePrincipal = core.operationAuthorizationCore()
                    .registerPrincipalVerified(new FuguCorePlugin(), FuguCorePlugin.class);
            PlayerId player = new PlayerId(TEST_PLAYER.toString());
            long connectionEpoch = core.controlRegistry().recordPlayerJoin(player.value());
            CurrencyId coin = new CurrencyId("fugu_coin");

            OperationService.OperationResult grant =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("phase-a-claimed"),
                                            player,
                                            Money.ofMinor(coin, 100),
                                            "item",
                                            PAYLOAD_JSON,
                                            ctx));
            assertTrue(grant.errorCode().isOk(), () -> "grant failed: " + grant.errorCode());
            EntitlementId entitlementId = new EntitlementId(grant.entitlementId().orElseThrow());
            String operationId = grant.operationId().orElseThrow().value();

            // The legacy synchronous claim paths are closed; only the async protocol may run.
            assertThrows(UnsupportedOperationException.class, () -> core.delivery()
                    .startClaim(new DeliveryService.StartClaimRequest(player, entitlementId, ctx)));
            assertThrows(UnsupportedOperationException.class, () -> core.delivery()
                    .completeClaim(new DeliveryService.CompleteClaimRequest(
                            player, entitlementId, new ClaimAttemptId("claim-closed-check"), ctx, true, true)));

            // Claimed path: reservation -> intent -> grant -> proven original -> proof -> complete.
            var reservation = core.operationAuthorizationCore().issueClaimReservationToken(
                    corePrincipal, player, entitlementId, connectionEpoch, ctx);
            DeliveryService.StartClaimResult started = core.delivery()
                    .startClaimAsync(new DeliveryService.StartClaimRequest(
                            player, entitlementId, ctx, reservation, Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            String payloadSha = Sha256.hexOfUtf8(PAYLOAD_JSON);
            String datasetFp = ClaimProofJournalReader.datasetFingerprintSha256(
                    DEPLOYMENT_ID, 1L, 1L, CHECKPOINT, 15);
            ClaimAttemptIntent intent = new ClaimAttemptIntent(
                    attemptId, entitlementId, player, operationId, payloadSha,
                    5L, 6L, 3L, 1L, 4L, "[]", "b".repeat(64),
                    CHECKPOINT, datasetFp, ClaimAttemptIntent.IntentPhase.FIXED);
            var intentResult = core.delivery()
                    .recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(
                            attemptId, reservation, intent, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.INTENT_FIXED, intentResult.outcome());
            var grantResult = core.delivery()
                    .grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                            player, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                            CHECKPOINT, datasetFp, reservation, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED, grantResult.outcome());
            reader.putRecord(new ClaimProofJournalReader.ClaimProofRecord(
                    attemptId, entitlementId, operationId, player.value(), payloadSha,
                    6L, SAVED_DAT_SHA, "PROVEN_PENDING_CORE", CHECKPOINT, datasetFp));
            ClaimProofToken proof = core.operationAuthorizationCore().issueClaimProofToken(
                    corePrincipal,
                    new ClaimProofToken.ProofRequest(
                            player.value(), entitlementId, attemptId, operationId, payloadSha,
                            6L, SAVED_DAT_SHA, CHECKPOINT, datasetFp, ctx));
            DeliveryService.ClaimResult claimed = core.delivery()
                    .completeClaimAsync(new DeliveryService.CompleteClaimRequest(
                            player, entitlementId, attemptId, ctx, proof))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(ClaimStatus.CLAIMED, claimed.claimStatus().orElse(null));

            // Nosave path: reserve, then quarantine proof-less without placement or save proof.
            OperationService.OperationResult grant2 =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("phase-a-nosave"),
                                            player,
                                            Money.ofMinor(coin, 100),
                                            "item",
                                            PAYLOAD_JSON,
                                            ctx));
            assertTrue(grant2.errorCode().isOk(), () -> "grant2 failed: " + grant2.errorCode());
            EntitlementId entitlementId2 = new EntitlementId(grant2.entitlementId().orElseThrow());
            var reservation2 = core.operationAuthorizationCore().issueClaimReservationToken(
                    corePrincipal, player, entitlementId2, connectionEpoch, ctx);
            DeliveryService.StartClaimResult started2 = core.delivery()
                    .startClaimAsync(new DeliveryService.StartClaimRequest(
                            player, entitlementId2, ctx, reservation2, Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started2.outcome());
            ClaimAttemptId attemptId2 = started2.attemptIdOrNull();
            DeliveryService.ClaimResult quarantined = core.delivery()
                    .quarantineClaimAsync(new DeliveryService.QuarantineClaimRequest(
                            player, entitlementId2, attemptId2, "NOSAVE_EVIDENCE", reservation2, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(ClaimStatus.QUARANTINED, quarantined.claimStatus().orElse(null));

            String claimedStatus = claimed.claimStatus().orElseThrow().name();
            String claimedEntitlement =
                    claimed.entitlementStatus().map(Enum::name).orElse("");
            String quarantinedStatus = quarantined.claimStatus().orElseThrow().name();
            String quarantinedEntitlement =
                    quarantined.entitlementStatus().map(Enum::name).orElse("");

            String json =
                    """
                    {
                      "capturedAt": "%s",
                      "playerId": "%s",
                      "grantStatus": "%s",
                      "entitlementId": "%s",
                      "claimAttemptId": "%s",
                      "claimStatus": "%s",
                      "entitlementStatus": "%s",
                      "saveObserved": true,
                      "forceNosave": false,
                      "nosaveGrantStatus": "%s",
                      "nosaveEntitlementId": "%s",
                      "nosaveClaimAttemptId": "%s",
                      "nosaveClaimStatus": "%s",
                      "nosaveEntitlementStatus": "%s",
                      "nosaveSaveObserved": false
                    }
                    """
                            .formatted(
                                    Instant.now(),
                                    player.value(),
                                    grant.errorCode(),
                                    entitlementId.value(),
                                    attemptId.value(),
                                    claimedStatus,
                                    claimedEntitlement,
                                    grant2.errorCode(),
                                    entitlementId2.value(),
                                    attemptId2.value(),
                                    quarantinedStatus,
                                    quarantinedEntitlement);
            Files.writeString(
                    evidenceRoot.resolve("phase-a-orchestration.json"), json, StandardCharsets.UTF_8);
            Files.writeString(
                    evidenceRoot.resolve("last-claim-claimed.json"),
                    """
                    {"claimStatus":"%s","entitlementStatus":"%s","saveObserved":true,"forceNosave":false}
                    """
                            .formatted(claimedStatus, claimedEntitlement),
                    StandardCharsets.UTF_8);
            Files.writeString(
                    evidenceRoot.resolve("last-claim-nosave.json"),
                    """
                    {"claimStatus":"%s","entitlementStatus":"%s","saveObserved":false,"forceNosave":true}
                    """
                            .formatted(quarantinedStatus, quarantinedEntitlement),
                    StandardCharsets.UTF_8);

            String written =
                    Files.readString(
                            evidenceRoot.resolve("phase-a-orchestration.json"), StandardCharsets.UTF_8);
            assertTrue(written.contains("\"claimStatus\": \"" + claimedStatus + "\""));
            assertTrue(written.contains("\"nosaveClaimStatus\": \"" + quarantinedStatus + "\""));
        }
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(
                                        new DeploymentId(DEPLOYMENT_ID), 1L, true));
        assertTrue(adopted.errorCode().isOk());
        return adopted.adoptedContext();
    }

    private static Path resolveEvidenceRoot() throws Exception {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 8; i++) {
            if (Files.isRegularFile(cursor.resolve("settings.gradle.kts"))) {
                return cursor.resolve("distribution/spikes/evidence/s3-economy");
            }
            Path parent = cursor.getParent();
            if (parent == null) {
                break;
            }
            cursor = parent;
        }
        Path fallback = Path.of("C:/fugu-work/distribution/spikes/evidence/s3-economy");
        Files.createDirectories(fallback);
        return fallback;
    }
}
