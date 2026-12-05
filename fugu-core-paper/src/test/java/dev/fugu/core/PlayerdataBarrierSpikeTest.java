package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EntitlementStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spike B evidence: missing playerdata save barrier quarantines claim and keeps mailbox AVAILABLE.
 */
class PlayerdataBarrierSpikeTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000b1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("deploy-spike-b");

    @TempDir Path temp;

    @Test
    void missingSaveBarrierQuarantinesWithoutFulfilling() throws Exception {
        Path db = temp.resolve("spike-b.db");
        Path evidenceRoot = Path.of("distribution/spikes/evidence/playerdata");
        Files.createDirectories(evidenceRoot);

        try (FuguCore core = FuguCore.open(db)) {
            ControlContext ctx = activate(core, 1L);

            OperationService.OperationResult reward =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("spike-playerdata-1"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 100L),
                                            "item",
                                            "{\"id\":\"minecraft:diamond\"}",
                                            ctx));
            assertEquals(FuguErrorCode.OK, reward.errorCode());
            EntitlementId entitlementId = new EntitlementId(reward.entitlementId().orElseThrow());

            DeliveryService.ClaimResult started =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.OK, started.errorCode());
            assertEquals(ClaimStatus.CLAIMING, started.claimStatus().orElseThrow());

            DeliveryService.ClaimResult beforeSave =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER,
                                            entitlementId,
                                            started.claimAttemptId().orElseThrow(),
                                            ctx,
                                            true,
                                            false));
            assertEquals(FuguErrorCode.OK, beforeSave.errorCode());
            assertEquals(ClaimStatus.QUARANTINED, beforeSave.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.AVAILABLE, beforeSave.entitlementStatus().orElseThrow());

            Files.writeString(
                    evidenceRoot.resolve("claim-before-save.json"),
                    """
                    {
                      "idempotencyKey": "spike-playerdata-1",
                      "entitlementId": "%s",
                      "claimAttemptId": "%s",
                      "claimStatus": "QUARANTINED",
                      "entitlementStatus": "AVAILABLE",
                      "playerdataSaveObserved": false,
                      "at": "%s"
                    }
                    """
                            .formatted(
                                    entitlementId.value(),
                                    started.claimAttemptId().orElseThrow().value(),
                                    Instant.now()),
                    StandardCharsets.UTF_8);
        }

        try (FuguCore restarted = FuguCore.open(db)) {
            ControlContext ctx = activate(restarted, 1L);
            EntitlementService.MailboxResult mailbox =
                    restarted.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertEquals(FuguErrorCode.OK, mailbox.errorCode());
            long available =
                    mailbox.entries().stream()
                            .filter(e -> e.status() == EntitlementStatus.AVAILABLE)
                            .count();
            assertEquals(1L, available);
            EntitlementId entitlementId = mailbox.entries().getFirst().entitlementId();

            Files.writeString(
                    evidenceRoot.resolve("post-restart-mailbox.json"),
                    """
                    {
                      "availableCount": %d,
                      "entitlementId": "%s",
                      "note": "After barrier-miss QUARANTINED; mailbox remains AVAILABLE but auto-reclaim is blocked (ECO-C10).",
                      "at": "%s"
                    }
                    """
                            .formatted(available, entitlementId.value(), Instant.now()),
                    StandardCharsets.UTF_8);

            DeliveryService.ClaimResult blocked =
                    restarted.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.VALIDATION_FAILED, blocked.errorCode());

            OperationService.OperationResult freshReward =
                    restarted
                            .operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("spike-playerdata-2"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 100L),
                                            "item",
                                            "{\"id\":\"minecraft:diamond\"}",
                                            ctx));
            assertEquals(FuguErrorCode.OK, freshReward.errorCode());
            EntitlementId freshEntitlementId = new EntitlementId(freshReward.entitlementId().orElseThrow());
            DeliveryService.ClaimResult freshStarted =
                    restarted
                            .delivery()
                            .startClaim(new DeliveryService.StartClaimRequest(PLAYER, freshEntitlementId, ctx));
            assertEquals(FuguErrorCode.OK, freshStarted.errorCode());
            DeliveryService.ClaimResult success =
                    restarted
                            .delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER,
                                            freshEntitlementId,
                                            freshStarted.claimAttemptId().orElseThrow(),
                                            ctx,
                                            true,
                                            true));
            assertEquals(FuguErrorCode.OK, success.errorCode());
            assertEquals(ClaimStatus.CLAIMED, success.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, success.entitlementStatus().orElseThrow());

            Files.writeString(
                    evidenceRoot.resolve("successful-claim.json"),
                    """
                    {
                      "claimStatus": "CLAIMED",
                      "entitlementStatus": "FULFILLED",
                      "playerdataSaveObserved": true,
                      "at": "%s"
                    }
                    """
                            .formatted(Instant.now()),
                    StandardCharsets.UTF_8);
            Files.writeString(
                    evidenceRoot.resolve("server.log"),
                    Instant.now()
                            + " barrier_missing->QUARANTINED; reopen AVAILABLE; reclaim_blocked=VALIDATION_FAILED; fresh_barrier_ok->CLAIMED/FULFILLED"
                            + System.lineSeparator(),
                    StandardCharsets.UTF_8);
        }
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane().adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
