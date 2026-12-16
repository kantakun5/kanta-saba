package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EntitlementStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spike B evidence (B-238 migrated to the async protocol): a barrier miss quarantines the claim and
 * keeps the mailbox AVAILABLE; ECO-C10 then blocks reclaim after restart, while a fresh entitlement
 * with a proven save completes to CLAIMED/FULFILLED. All writes stay under the JUnit {@code @TempDir}
 * (design §10.3) — the test never touches the worktree or a shared evidence directory.
 */
class PlayerdataBarrierSpikeTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000b1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("deploy-spike-b");

    @TempDir Path temp;

    @Test
    void missingSaveBarrierQuarantinesWithoutFulfilling() throws Exception {
        Path db = temp.resolve("spike-b.db");
        Path evidenceRoot = temp.resolve("evidence/playerdata");
        Files.createDirectories(evidenceRoot);

        EntitlementId quarantinedEntitlement;
        ClaimAttemptId quarantinedAttempt;
        try (FuguCore core = FuguCore.open(db)) {
            ControlContext ctx = activate(core, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "spike-playerdata-1");
            quarantinedEntitlement = granted.entitlementId();

            ClaimReservationToken token = B238ClaimTestSupport.reservation(
                    core, principals.villager(), PLAYER, quarantinedEntitlement, ctx);
            var started = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, quarantinedEntitlement, ctx, token, Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
            quarantinedAttempt = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(
                    quarantinedAttempt, quarantinedEntitlement, PLAYER, granted.operationId(),
                    granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(
                            quarantinedAttempt, token, intent, ctx))
                    .get(10, TimeUnit.SECONDS);
            core.delivery().grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                            PLAYER, quarantinedEntitlement, quarantinedAttempt, intent.expectedSlotDeltasSha256(),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);

            // Barrier miss: no proven journal original exists, so the attempt is quarantined proof-less.
            DeliveryService.ClaimResult beforeSave = core.delivery().quarantineClaimAsync(
                            new DeliveryService.QuarantineClaimRequest(
                                    PLAYER, quarantinedEntitlement, quarantinedAttempt, "BARRIER_MISS", token, ctx))
                    .get(10, TimeUnit.SECONDS);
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
                            .formatted(quarantinedEntitlement.value(), quarantinedAttempt.value(), Instant.now()),
                    StandardCharsets.UTF_8);
        }

        try (FuguCore restarted = FuguCore.open(db)) {
            ControlContext ctx = activate(restarted, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            restarted.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(restarted);
            B238ClaimTestSupport.joinPlayer(restarted, PLAYER);

            EntitlementService.MailboxResult mailbox =
                    restarted.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertEquals(FuguErrorCode.OK, mailbox.errorCode());
            long available = mailbox.entries().stream()
                    .filter(e -> e.status() == EntitlementStatus.AVAILABLE)
                    .count();
            assertEquals(1L, available);
            EntitlementId entitlementId = mailbox.entries().getFirst().entitlementId();
            assertEquals(quarantinedEntitlement, entitlementId);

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

            ClaimReservationToken blockedToken = B238ClaimTestSupport.reservation(
                    restarted, principals.villager(), PLAYER, entitlementId, ctx);
            var blocked = restarted.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, blockedToken, Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT, blocked.outcome());

            // Fresh entitlement with a proven save completes normally after restart.
            var fresh = B238ClaimTestSupport.grantReward(restarted, ctx, PLAYER, "spike-playerdata-2");
            DeliveryService.ClaimResult success = B238ClaimTestSupport.completeClaimFully(
                    restarted, ctx, principals, reader, PLAYER, fresh, DEPLOYMENT.value());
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
                            + " barrier_missing->QUARANTINED; reopen AVAILABLE; reclaim_blocked=QUARANTINED_ENTITLEMENT; fresh_barrier_ok->CLAIMED/FULFILLED"
                            + System.lineSeparator(),
                    StandardCharsets.UTF_8);
        }

        // Evidence exists only inside the temp dir.
        assertTrue(Files.exists(evidenceRoot.resolve("claim-before-save.json")));
        assertTrue(Files.exists(evidenceRoot.resolve("successful-claim.json")));
        assertTrue(Files.exists(evidenceRoot.resolve("server.log")));
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane().adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
