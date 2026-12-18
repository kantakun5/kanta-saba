package dev.fugu.api.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins design §3.1 two-axis inspection normalization and the operation-service default surface:
 * non-committed ledgers always report {@code NOT_APPLICABLE} delivery, lookup failures never
 * collapse into absence, and scope-separated tokens expire by wall clock.
 */
class OperationInspectionResultTest {

    @Test
    void nonCommittedLedgerNormalizesDeliveryToNotApplicable() {
        OperationInspectionResult aborted = new OperationInspectionResult(
                OperationInspectionResult.OperationLedgerStatus.ABORTED_FENCED,
                OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN,
                "op-1", null, null, null);
        assertEquals(
                OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, aborted.deliveryStatus());

        OperationInspectionResult absent = new OperationInspectionResult(
                OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE,
                OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE,
                null, null, null, null);
        assertEquals(
                OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, absent.deliveryStatus());
    }

    @Test
    void committedLedgerKeepsDeliveryAxisIntact() {
        OperationInspectionResult proven = new OperationInspectionResult(
                OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM,
                "op-1", "ent-1", "attempt-1", null);
        assertEquals(
                OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM,
                proven.deliveryStatus());
        assertEquals("ent-1", proven.entitlementIdOrNull());
    }

    @Test
    void lookupUnavailableFactoriesHoldInsteadOfGuessing() {
        OperationInspectionResult hold = OperationInspectionResult.lookupUnavailable("queue full");
        assertEquals(OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE, hold.ledgerStatus());
        assertEquals(
                OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, hold.deliveryStatus());

        OperationInspectionResult deliveryHold =
                OperationInspectionResult.deliveryLookupUnavailable("op-1", "ent-1", "journal unreadable");
        assertEquals(
                OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, deliveryHold.ledgerStatus());
        assertEquals(
                OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                deliveryHold.deliveryStatus());
    }

    @Test
    void executionResultFactoriesCarryStableCodes() {
        OperationService.OperationExecutionResult committed =
                OperationService.OperationExecutionResult.committed("op-1", "ent-1", false);
        assertTrue(committed.isCommitted());
        assertTrue(committed.errorCode().isOk());

        OperationService.OperationExecutionResult fenced =
                OperationService.OperationExecutionResult.insufficientFundsFenced("op-2");
        assertTrue(fenced.isFenced());
        assertEquals(
                OperationService.OperationExecutionStatus.INSUFFICIENT_FUNDS_FENCED, fenced.status());
        assertEquals(FuguErrorCode.VALIDATION_FAILED, fenced.errorCode());

        OperationService.OperationExecutionResult stopped =
                OperationService.OperationExecutionResult.stoppedOrStaleBeforeTx();
        assertEquals(
                OperationService.OperationExecutionStatus.STOPPED_OR_STALE_BEFORE_TX, stopped.status());
        assertEquals(null, stopped.operationIdOrNull());
    }

    @Test
    void tokenExpiryAndEpochBinding() {
        AuthorizedOperationToken token = new AuthorizedOperationToken(
                OperationAuthScope.CHARGE_NEW_PURCHASE, "EQUIPMENT_SINK_ENTITLEMENT",
                "eq-ord-123e4567-e89b-12d3-a456-426614174000", "player-1", "a".repeat(64),
                "fugu-lounge", 3L, 7L, 10_000L, "seal");
        assertFalse(token.isExpiredAt(10_000L));
        assertTrue(token.isExpiredAt(10_001L));
        assertTrue(token.epochsMatch(7L, 3L));
        assertFalse(token.epochsMatch(8L, 3L));
        assertFalse(token.epochsMatch(7L, 2L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AuthorizedOperationToken(
                        OperationAuthScope.CHARGE_NEW_PURCHASE, "K", "key", "player-1", "h",
                        null, 0L, 0L, 0L, "seal"));
    }

    @Test
    void operationServiceAsyncDefaultsThrowOnMinimalImplementation() {
        OperationService service = new OperationService() {
            @Override
            public OperationResult executeReward(RewardOperationRequest request) {
                return OperationResult.error(FuguErrorCode.INTERNAL);
            }

            @Override
            public OperationResult getStatus(dev.fugu.contracts.ids.OperationId operationId) {
                return OperationResult.error(FuguErrorCode.NOT_FOUND);
            }
        };
        ExpectedOperationContract contract = ExpectedOperationContract.minionSellSource(
                "minion-sell-123e4567-e89b-12d3-a456-426614174000", "player-1", "fugu_coin", 100L);
        dev.fugu.contracts.control.ControlContext ctx =
                new dev.fugu.contracts.control.ControlContext(
                        new dev.fugu.contracts.ids.DeploymentId("dep-1"), 1L);
        AuthorizedOperationToken token = new AuthorizedOperationToken(
                OperationAuthScope.ABORT_EXISTING_CONTRACT, "MINION_SELL_SOURCE",
                contract.idempotencyKey(), "player-1", contract.expectedPayloadHash(),
                "fugu-minion-bridge", 1L, 1L, 10_000L, "seal");
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.abortUncommittedOperationAsync(
                        new OperationService.AbortOperationRequest(contract, token, ctx)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.inspectOperationByIdempotencyKeyAsync(
                        new OperationService.OperationInspectionRequest(contract, ctx)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.executeSinkEntitlementAsync(
                        new OperationService.SinkEntitlementRequest(
                                contract,
                                dev.fugu.api.entitlement.VerifiedItemPayload.of(
                                        1, "EQ:x", "", "{}", "a".repeat(64), "seal"),
                                token,
                                ctx)));
    }

    @Test
    void authorizationDefaultsFailClosed() {
        OperationAuthorizationService service = new OperationAuthorizationService() {};
        assertThrows(UnsupportedOperationException.class, () -> service.registerPrincipal(new Object()));
        assertTrue(service.currentConnectionEpoch(UUID.randomUUID()).isEmpty());
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.syncNpcAuthority(
                        new PrincipalHandle() {},
                        new dev.fugu.api.trader.TraderStateService.CoreNpcAuthority(
                                "blocks", UUID.randomUUID().toString(), 1L, true)));
    }
}
