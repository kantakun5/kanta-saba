package dev.fugu.core.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.delivery.ClaimAttemptIntent;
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
import dev.fugu.contracts.state.EffectiveLifecycleState;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * B-238 async delivery protocol (design §3.4): sync paths closed, reservation/intent/grant/cancel/
 * complete/quarantine, ECO-C10, partial-restore live-evidence guards, disconnected-token rules.
 * Pre-B-238 sync scenarios are migrated to the async equivalents; the ECO-C10 contract
 * ({@code quarantinedEntitlementCannotBeClaimedAgain}) is preserved.
 */
@SuppressWarnings("deprecation")
class DeliveryCoreTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000d1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-delivery-test");

    @Test
    void syncClaimPathsAreClosed() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-sync-closed");
            assertThrows(UnsupportedOperationException.class,
                    () -> core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, granted.entitlementId(), ctx)));
            assertThrows(UnsupportedOperationException.class,
                    () -> core.delivery().completeClaim(new DeliveryService.CompleteClaimRequest(
                            PLAYER, granted.entitlementId(), new ClaimAttemptId("attempt-x"), ctx, true, true)));
            assertThrows(UnsupportedOperationException.class,
                    () -> core.delivery().claim(new DeliveryService.ClaimRequest(
                            PLAYER, granted.entitlementId(), ctx, true, true)));
        }
    }

    @Test
    void quarantinedEntitlementCannotBeClaimedAgain() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-quarantine-1");
            EntitlementId entitlementId = granted.entitlementId();

            // Start + intent + grant, then proof-less quarantine (the async analogue of a barrier miss).
            ClaimReservationToken token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            assertEquals(DeliveryService.DeliveryClaimOutcome.INTENT_FIXED,
                    core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx))
                            .get(10, TimeUnit.SECONDS).outcome());
            assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED,
                    grantRequest(token, entitlementId, attemptId, intent, ctx, core).outcome());
            var quarantined = core.delivery().quarantineClaimAsync(
                            new DeliveryService.QuarantineClaimRequest(PLAYER, entitlementId, attemptId, "BARRIER_MISS", token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, quarantined.errorCode());
            assertEquals(ClaimStatus.QUARANTINED, quarantined.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.AVAILABLE, quarantined.entitlementStatus().orElseThrow());

            // ECO-C10: a fresh reservation must be rejected as QUARANTINED_ENTITLEMENT, no new row.
            ClaimReservationToken token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var secondStart = core.delivery().startClaimAsync(startRequest(token2, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT, secondStart.outcome());
            assertEquals(null, secondStart.attemptIdOrNull());
            assertEquals(1, attemptCount(core, entitlementId));
        }
    }

    @Test
    void claimingAndCompleteClaimFulfilsEntitlement() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-ok-1");

            DeliveryService.ClaimResult completed = B238ClaimTestSupport.completeClaimFully(
                    core, ctx, principals, reader, PLAYER, granted, DEPLOYMENT.value());
            assertEquals(FuguErrorCode.OK, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, completed.entitlementStatus().orElseThrow());

            EntitlementService.MailboxResult mailbox =
                    core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertTrue(mailbox.entries().isEmpty());
        }
    }

    @Test
    void completeClaimEnforcesAvailableEntitlementGuard() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-guard-1");
            EntitlementId entitlementId = granted.entitlementId();

            ClaimReservationToken token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);
            grantRequest(token, entitlementId, attemptId, intent, ctx, core);
            reader.putRecord(B238ClaimTestSupport.provenRecord(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value(), "PROVEN_PENDING_CORE"));
            var proof = B238ClaimTestSupport.issueProof(core, principals, ctx, PLAYER, granted, attemptId, DEPLOYMENT.value());

            // Simulate entitlement no longer AVAILABLE while attempt is CLAIMING.
            core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection()
                        .prepareStatement("UPDATE entitlements SET status = 'FULFILLED' WHERE entitlement_id = ?")) {
                    ps.setString(1, entitlementId.value());
                    ps.executeUpdate();
                }
                return null;
            });

            var completed = core.delivery().completeClaimAsync(
                            new DeliveryService.CompleteClaimRequest(PLAYER, entitlementId, attemptId, ctx, proof))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMING.name(), attemptStatus(core, attemptId));
        }
    }

    @Test
    void nullControlContextUsesAssignedContext() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-nullctx-1");

            // Async start with a null proposed context: the admission-assigned context is used.
            ClaimReservationToken token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, granted.entitlementId(), ctx);
            var started = core.delivery().startClaimAsync(
                            new DeliveryService.StartClaimRequest(PLAYER, granted.entitlementId(), null, token, Set.of(), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());

            // And with no adopted context at all (fresh core, manual admission returning null assigned + null proposed),
            // the delivery core fails closed with a validation outcome instead of NPE.
            try (FuguCore core2 = FuguCore.openInMemory()) {
                ControlContext ctx2 = B238ClaimTestSupport.activate(core2, DEPLOYMENT, 1L);
                var granted2 = B238ClaimTestSupport.grantReward(core2, ctx2, PLAYER, "dc-nullctx-2");
                AdmissionService nullAssignedAdmission =
                        req -> AdmissionService.AdmissionResult.allowed(EffectiveLifecycleState.ACTIVE, null);
                B238ClaimTestSupport.FakeJournalReader reader2 = new B238ClaimTestSupport.FakeJournalReader();
                DeliveryCore delivery = new DeliveryCore(core2.engine(), nullAssignedAdmission, null, core2.controlRegistry());
                delivery.setClaimProofJournalReader(reader2);
                var principals2 = B238ClaimTestSupport.registerPrincipals(core2);
                B238ClaimTestSupport.joinPlayer(core2, PLAYER);
                ClaimReservationToken token2 = B238ClaimTestSupport.reservation(core2, principals2.villager(), PLAYER, granted2.entitlementId(), ctx2);
                var bothNull = delivery.startClaimAsync(
                                new DeliveryService.StartClaimRequest(PLAYER, granted2.entitlementId(), null, token2, Set.of(), Set.of(), Set.of()))
                        .get(10, TimeUnit.SECONDS);
                assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, bothNull.outcome());
                var fallback = delivery.startClaimAsync(
                                new DeliveryService.StartClaimRequest(PLAYER, granted2.entitlementId(), ctx2, token2, Set.of(), Set.of(), Set.of()))
                        .get(10, TimeUnit.SECONDS);
                assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, fallback.outcome());
            }
        }
    }

    @Test
    void partialRestoreLiveEvidenceIsRejectedWithoutRow() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            core.setClaimProofJournalReader(new B238ClaimTestSupport.FakeJournalReader());
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-partial-1");
            EntitlementId entitlementId = granted.entitlementId();

            // Live receipt already contains this entitlement.
            var token1 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var r1 = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token1, Set.of(entitlementId.value()), Set.of(), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, r1.outcome());

            // Unknown live receipt attempt id.
            var token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var r2 = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token2, Set.of(), Set.of("unknown-attempt"), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, r2.outcome());

            // Unknown in-inventory claim attempt id (pruned physical item after a DB-only rollback).
            var token3 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var r3 = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token3, Set.of(), Set.of(), Set.of("ghost-attempt")))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, r3.outcome());

            // Over the 256-entry bound.
            Set<String> many = IntStream.range(0, 257).mapToObj(i -> "attempt-" + i).collect(Collectors.toSet());
            var token4 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var r4 = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token4, Set.of(), many, Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, r4.outcome());

            assertEquals(0, attemptCount(core, entitlementId));
        }
    }

    @Test
    void resumeExistingAttemptReturnsIntent() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            core.setClaimProofJournalReader(new B238ClaimTestSupport.FakeJournalReader());
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-resume-1");
            EntitlementId entitlementId = granted.entitlementId();

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);

            var token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var resumed = core.delivery().startClaimAsync(startRequest(token2, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.RESUMED_EXISTING, resumed.outcome());
            assertTrue(resumed.resumedExisting());
            assertEquals(attemptId, resumed.attemptIdOrNull());
            assertEquals(ClaimAttemptIntent.IntentPhase.FIXED, resumed.existingIntentOrNull().intentPhase());
            assertEquals(1, attemptCount(core, entitlementId));
        }
    }

    @Test
    void resumePathStillEnforcesRestoreAndLiveEvidenceGuards() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-resume-guards-1");
            EntitlementId entitlementId = granted.entitlementId();

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.STARTED, started.outcome());

            // Ledger closed after the first start: resume must fail closed, not replay the attempt.
            reader.ok = false;
            var token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var closedResume = core.delivery().startClaimAsync(startRequest(token2, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, closedResume.outcome());
            reader.ok = true;

            // Over-bound live evidence on the resume request is a partial-restore suspicion.
            Set<String> many = IntStream.range(0, 257).mapToObj(i -> "attempt-" + i).collect(Collectors.toSet());
            var token3 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var overBound = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token3, Set.of(), many, Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, overBound.outcome());

            // Unknown live attempt ids likewise block the resume within the same TX.
            var token4 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var ghostResume = core.delivery().startClaimAsync(new DeliveryService.StartClaimRequest(
                            PLAYER, entitlementId, ctx, token4, Set.of(), Set.of("ghost-attempt"), Set.of()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, ghostResume.outcome());
            assertEquals(1, attemptCount(core, entitlementId));
        }
    }

    @Test
    void cancelUnstartedAttemptDeletesRowAndKeepsAvailableThenAllowsRetry() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-cancel-1");
            EntitlementId entitlementId = granted.entitlementId();

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);

            var cancelled = core.delivery().cancelUnstartedAttemptAsync(new DeliveryService.CancelUnstartedAttemptRequest(
                            PLAYER, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START, cancelled.outcome());
            assertEquals(0, attemptCount(core, entitlementId));
            assertEquals(EntitlementStatus.AVAILABLE, entitlementStatus(core, entitlementId));
            assertEquals("CANCELLED_PRE_START", intentPhase(core, attemptId));

            // The consumed reservation token cannot be reused.
            var reused = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, reused.outcome());

            // A fresh reservation may claim the still-AVAILABLE entitlement to completion.
            var completed = B238ClaimTestSupport.completeClaimFully(core, ctx, principals, reader, PLAYER, granted, DEPLOYMENT.value());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
        }
    }

    @Test
    void grantAfterGrantCannotCancelAndDisconnectedCancelStillWorks() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            core.setClaimProofJournalReader(new B238ClaimTestSupport.FakeJournalReader());
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-grant-cancel-1");
            EntitlementId entitlementId = granted.entitlementId();

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);

            // Wrong slot-deltas hash: no grant, phase stays FIXED.
            var wrongGrant = core.delivery().grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                            PLAYER, entitlementId, attemptId, "0".repeat(64),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.CONFLICT, wrongGrant.outcome());
            assertEquals("FIXED", intentPhase(core, attemptId));

            // Correct grant, then cancel is refused (0-row CAS) and the phase stays START_GRANTED.
            assertEquals(DeliveryService.DeliveryClaimOutcome.START_GRANTED,
                    grantRequest(token, entitlementId, attemptId, intent, ctx, core).outcome());
            var cancelAfterGrant = core.delivery().cancelUnstartedAttemptAsync(new DeliveryService.CancelUnstartedAttemptRequest(
                            PLAYER, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.CONFLICT, cancelAfterGrant.outcome());
            assertEquals("START_GRANTED", intentPhase(core, attemptId));
            assertEquals(1, attemptCount(core, entitlementId));
        }

        // Disconnected token: grant refused, cancel still accepted within TTL.
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            core.setClaimProofJournalReader(new B238ClaimTestSupport.FakeJournalReader());
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-disconnect-1");
            EntitlementId entitlementId = granted.entitlementId();
            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);

            core.controlRegistry().recordPlayerQuit(PLAYER.value());
            assertTrue(core.controlRegistry().isClaimReservationDisconnected(token));

            var grantAfterQuit = core.delivery().grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                            PLAYER, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, grantAfterQuit.outcome());

            var cancelAfterQuit = core.delivery().cancelUnstartedAttemptAsync(new DeliveryService.CancelUnstartedAttemptRequest(
                            PLAYER, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                            B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START, cancelAfterQuit.outcome());
        }
    }

    @Test
    void completeRequiresProofTokenAndProofIsSingleUse() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-proof-1");
            EntitlementId entitlementId = granted.entitlementId();

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, entitlementId, ctx)).get(10, TimeUnit.SECONDS);
            ClaimAttemptId attemptId = started.attemptIdOrNull();
            var intent = B238ClaimTestSupport.intent(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value());
            core.delivery().recordClaimIntentAsync(new DeliveryService.RecordClaimIntentRequest(attemptId, token, intent, ctx)).get(10, TimeUnit.SECONDS);

            // Proof issuance before the start grant must fail closed.
            reader.putRecord(B238ClaimTestSupport.provenRecord(attemptId, entitlementId, PLAYER, granted.operationId(), granted.payloadJson(), DEPLOYMENT.value(), "PROVEN_PENDING_CORE"));
            assertThrows(SecurityException.class,
                    () -> B238ClaimTestSupport.issueProof(core, principals, ctx, PLAYER, granted, attemptId, DEPLOYMENT.value()));

            grantRequest(token, entitlementId, attemptId, intent, ctx, core);
            var proof = B238ClaimTestSupport.issueProof(core, principals, ctx, PLAYER, granted, attemptId, DEPLOYMENT.value());

            // Null proof (legacy boolean form) can never complete.
            var noProof = core.delivery().completeClaimAsync(new DeliveryService.CompleteClaimRequest(
                            PLAYER, entitlementId, attemptId, ctx, true, true))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, noProof.errorCode());

            var completed = core.delivery().completeClaimAsync(
                            new DeliveryService.CompleteClaimRequest(PLAYER, entitlementId, attemptId, ctx, proof))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());

            // Same proof token a second time: single-use refusal, state untouched.
            var replay = core.delivery().completeClaimAsync(
                            new DeliveryService.CompleteClaimRequest(PLAYER, entitlementId, attemptId, ctx, proof))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, replay.errorCode());
            assertEquals(ClaimStatus.CLAIMED.name(), attemptStatus(core, attemptId));

            // Quarantine can never overwrite a CLAIMED terminal row.
            var token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, entitlementId, ctx);
            var overwrite = core.delivery().quarantineClaimAsync(
                            new DeliveryService.QuarantineClaimRequest(PLAYER, entitlementId, attemptId, "STATE_C", token2, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, overwrite.errorCode());
            assertEquals(ClaimStatus.CLAIMED.name(), attemptStatus(core, attemptId));
        }
    }

    @Test
    void restoreLedgerFailureBlocksForwardSteps() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            reader.ok = false;
            core.setClaimProofJournalReader(reader);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            var granted = B238ClaimTestSupport.grantReward(core, ctx, PLAYER, "dc-restore-1");

            var token = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, granted.entitlementId(), ctx);
            var started = core.delivery().startClaimAsync(startRequest(token, granted.entitlementId(), ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, started.outcome());
            assertEquals(0, attemptCount(core, granted.entitlementId()));

            // Ops-count floor: ledger demands more operations than Core currently has.
            reader.ok = true;
            reader.minOps = 999_999L;
            var token2 = B238ClaimTestSupport.reservation(core, principals.villager(), PLAYER, granted.entitlementId(), ctx);
            var started2 = core.delivery().startClaimAsync(startRequest(token2, granted.entitlementId(), ctx)).get(10, TimeUnit.SECONDS);
            assertEquals(DeliveryService.DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, started2.outcome());
            assertEquals(0, attemptCount(core, granted.entitlementId()));
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------------------

    private static DeliveryService.StartClaimRequest startRequest(
            ClaimReservationToken token, EntitlementId entitlementId, ControlContext ctx) {
        return new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx, token, Set.of(), Set.of(), Set.of());
    }

    private static DeliveryService.ClaimStartGrantResult grantRequest(
            ClaimReservationToken token, EntitlementId entitlementId, ClaimAttemptId attemptId,
            ClaimAttemptIntent intent, ControlContext ctx, FuguCore core) throws Exception {
        return core.delivery().grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                        PLAYER, entitlementId, attemptId, intent.expectedSlotDeltasSha256(),
                        B238ClaimTestSupport.CHECKPOINT, intent.datasetFingerprintSha256(), token, ctx))
                .get(10, TimeUnit.SECONDS);
    }

    private static int attemptCount(FuguCore core, EntitlementId entitlementId) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT COUNT(*) FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entitlementId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }
        });
    }

    private static String attemptStatus(FuguCore core, ClaimAttemptId attemptId) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT status FROM claim_attempts WHERE claim_attempt_id = ?")) {
                ps.setString(1, attemptId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static String intentPhase(FuguCore core, ClaimAttemptId attemptId) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT intent_phase FROM claim_attempt_intents WHERE claim_attempt_id = ?")) {
                ps.setString(1, attemptId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static EntitlementStatus entitlementStatus(FuguCore core, EntitlementId entitlementId) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT status FROM entitlements WHERE entitlement_id = ?")) {
                ps.setString(1, entitlementId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? EntitlementStatus.parseExact(rs.getString(1)) : null;
                }
            }
        });
    }
}
