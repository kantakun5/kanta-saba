package dev.fugu.core.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EffectiveLifecycleState;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class DeliveryCoreTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000d1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-delivery-test");

    @Test
    void quarantinedEntitlementCannotBeClaimedAgain() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            EntitlementId entitlementId = grantItem(core, ctx, "dc-quarantine-1");

            DeliveryService.ClaimResult firstStart =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.OK, firstStart.errorCode());
            ClaimAttemptId attemptId = firstStart.claimAttemptId().orElseThrow();

            // D-009 / B-111 contract: barrier miss returns QUARANTINED + AVAILABLE
            DeliveryService.ClaimResult quarantined =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, entitlementId, attemptId, ctx, true, false));
            assertEquals(FuguErrorCode.OK, quarantined.errorCode());
            assertEquals(ClaimStatus.QUARANTINED, quarantined.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.AVAILABLE, quarantined.entitlementStatus().orElseThrow());

            // ECO-C10: subsequent startClaim must be rejected to prevent duplicate delivery
            DeliveryService.ClaimResult secondStart =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.VALIDATION_FAILED, secondStart.errorCode());
            assertTrue(secondStart.claimAttemptId().isEmpty());

            int attemptCount =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (PreparedStatement ps =
                                                core.engine()
                                                        .connection()
                                                        .prepareStatement(
                                                                "SELECT COUNT(*) FROM claim_attempts WHERE entitlement_id = ?")) {
                                            ps.setString(1, entitlementId.value());
                                            try (ResultSet rs = ps.executeQuery()) {
                                                return rs.next() ? rs.getInt(1) : -1;
                                            }
                                        }
                                    });
            assertEquals(1, attemptCount);
        }
    }

    @Test
    void claimingAndCompleteClaimFulfilsEntitlement() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            EntitlementId entitlementId = grantItem(core, ctx, "dc-ok-1");

            DeliveryService.ClaimResult started =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.OK, started.errorCode());
            assertEquals(ClaimStatus.CLAIMING, started.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.AVAILABLE, started.entitlementStatus().orElseThrow());

            ClaimAttemptId attemptId = started.claimAttemptId().orElseThrow();
            DeliveryService.ClaimResult completed =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, entitlementId, attemptId, ctx, true, true));
            assertEquals(FuguErrorCode.OK, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, completed.entitlementStatus().orElseThrow());

            // Idempotent replay of completeClaim returns CLAIMED / FULFILLED
            DeliveryService.ClaimResult replay =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, entitlementId, attemptId, ctx, true, true));
            assertEquals(FuguErrorCode.OK, replay.errorCode());
            assertEquals(ClaimStatus.CLAIMED, replay.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, replay.entitlementStatus().orElseThrow());

            EntitlementService.MailboxResult mailbox =
                    core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertTrue(mailbox.entries().isEmpty());
        }
    }

    @Test
    void completeClaimEnforcesAvailableEntitlementGuard() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            EntitlementId entitlementId = grantItem(core, ctx, "dc-guard-1");

            DeliveryService.ClaimResult started =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.OK, started.errorCode());
            ClaimAttemptId attemptId = started.claimAttemptId().orElseThrow();

            // Simulate entitlement no longer AVAILABLE while attempt is CLAIMING
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (PreparedStatement ps =
                                        core.engine()
                                                .connection()
                                                .prepareStatement(
                                                        "UPDATE entitlements SET status = 'FULFILLED' WHERE entitlement_id = ?")) {
                                    ps.setString(1, entitlementId.value());
                                    ps.executeUpdate();
                                }
                                return null;
                            });

            DeliveryService.ClaimResult completed =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, entitlementId, attemptId, ctx, true, true));
            assertEquals(FuguErrorCode.VALIDATION_FAILED, completed.errorCode());

            String attemptStatus =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (PreparedStatement ps =
                                                core.engine()
                                                        .connection()
                                                        .prepareStatement(
                                                                "SELECT status FROM claim_attempts WHERE claim_attempt_id = ?")) {
                                            ps.setString(1, attemptId.value());
                                            try (ResultSet rs = ps.executeQuery()) {
                                                return rs.next() ? rs.getString(1) : null;
                                            }
                                        }
                                    });
            assertEquals(ClaimStatus.CLAIMING.name(), attemptStatus);
        }
    }

    @Test
    void nullControlContextUsesAssignedContextAndHandlesFallbackWithoutNpe() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            EntitlementId entitlementId = grantItem(core, ctx, "dc-nullctx-1");

            DeliveryService.ClaimResult started =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, null));
            assertEquals(FuguErrorCode.OK, started.errorCode());
            assertEquals(ClaimStatus.CLAIMING, started.claimStatus().orElseThrow());

            ClaimAttemptId attemptId = started.claimAttemptId().orElseThrow();
            DeliveryService.ClaimResult completed =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, entitlementId, attemptId, null, true, true));
            assertEquals(FuguErrorCode.OK, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, completed.entitlementStatus().orElseThrow());
        }

        // When AdmissionService returns assignedContext == null, fallback to request.controlContext() or return INVALID_ARGUMENT
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            EntitlementId entWithCtx = grantItem(core, ctx, "dc-nullctx-2");
            EntitlementId entBothNull = grantItem(core, ctx, "dc-nullctx-3");

            AdmissionService nullAssignedAdmission =
                    req -> AdmissionService.AdmissionResult.allowed(EffectiveLifecycleState.ACTIVE, null);
            DeliveryCore delivery = new DeliveryCore(core.engine(), nullAssignedAdmission);

            DeliveryService.ClaimResult bothNull =
                    delivery.startClaim(new DeliveryService.StartClaimRequest(PLAYER, entBothNull, null));
            assertEquals(FuguErrorCode.INVALID_ARGUMENT, bothNull.errorCode());

            DeliveryService.ClaimResult fallback =
                    delivery.startClaim(new DeliveryService.StartClaimRequest(PLAYER, entWithCtx, ctx));
            assertEquals(FuguErrorCode.OK, fallback.errorCode());
            DeliveryService.ClaimResult completed =
                    delivery.completeClaim(
                            new DeliveryService.CompleteClaimRequest(
                                    PLAYER, entWithCtx, fallback.claimAttemptId().orElseThrow(), ctx, true, true));
            assertEquals(FuguErrorCode.OK, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
        }
    }

    private static EntitlementId grantItem(FuguCore core, ControlContext ctx, String key) {
        OperationService.OperationResult reward =
                core.operations()
                        .executeReward(
                                new OperationService.RewardOperationRequest(
                                        new IdempotencyKey(key),
                                        PLAYER,
                                        Money.ofMinor(COIN, 100L),
                                        "item",
                                        "{\"id\":\"minecraft:diamond\"}",
                                        ctx));
        assertEquals(FuguErrorCode.OK, reward.errorCode());
        return new EntitlementId(reward.entitlementId().orElseThrow());
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane().adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
