package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.contracts.control.ControlContext;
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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PhaseAClaimOrchestrationEvidenceTest {
    private static final UUID TEST_PLAYER =
            UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @TempDir Path temp;

    @Test
    void writesClaimedAndNosaveEvidence() throws Exception {
        Path evidenceRoot = resolveEvidenceRoot();
        Files.createDirectories(evidenceRoot);

        try (FuguCore core = FuguCore.open(temp.resolve("phase-a.db"))) {
            ControlContext ctx = activate(core);
            PlayerId player = new PlayerId(TEST_PLAYER.toString());
            CurrencyId coin = new CurrencyId("fugu_coin");

            OperationService.OperationResult grant =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("phase-a-claimed"),
                                            player,
                                            Money.ofMinor(coin, 100),
                                            "item",
                                            "{\"id\":\"minecraft:diamond\",\"count\":1}",
                                            ctx));
            assertTrue(grant.errorCode().isOk(), () -> "grant failed: " + grant.errorCode());
            EntitlementId entitlementId = new EntitlementId(grant.entitlementId().orElseThrow());

            DeliveryService.ClaimResult started =
                    core.delivery()
                            .startClaim(
                                    new DeliveryService.StartClaimRequest(player, entitlementId, ctx));
            DeliveryService.ClaimResult claimed =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            player,
                                            entitlementId,
                                            started.claimAttemptId().orElseThrow(),
                                            ctx,
                                            true,
                                            true));
            assertEquals(ClaimStatus.CLAIMED, claimed.claimStatus().orElse(null));

            OperationService.OperationResult grant2 =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("phase-a-nosave"),
                                            player,
                                            Money.ofMinor(coin, 100),
                                            "item",
                                            "{\"id\":\"minecraft:diamond\",\"count\":1}",
                                            ctx));
            assertTrue(grant2.errorCode().isOk(), () -> "grant2 failed: " + grant2.errorCode());
            EntitlementId entitlementId2 = new EntitlementId(grant2.entitlementId().orElseThrow());
            DeliveryService.ClaimResult started2 =
                    core.delivery()
                            .startClaim(
                                    new DeliveryService.StartClaimRequest(
                                            player, entitlementId2, ctx));
            DeliveryService.ClaimResult quarantined =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            player,
                                            entitlementId2,
                                            started2.claimAttemptId().orElseThrow(),
                                            ctx,
                                            false,
                                            false));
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
                                    started.claimAttemptId().orElseThrow().value(),
                                    claimedStatus,
                                    claimedEntitlement,
                                    grant2.errorCode(),
                                    entitlementId2.value(),
                                    started2.claimAttemptId().orElseThrow().value(),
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
                                        new DeploymentId("deploy-s3-paper-26.2-87"), 1L, true));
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
