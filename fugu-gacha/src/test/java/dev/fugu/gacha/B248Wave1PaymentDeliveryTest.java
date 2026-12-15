package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-248 Wave 1: payment classification/refund guard + delivery-entitlement three-partition proof. */
class B248Wave1PaymentDeliveryTest {

    private static Logger log() {
        return Logger.getLogger("b248-wave1-payment-test");
    }

    // ---- CurrencyCore real formulas ----

    @Test
    void chargeAndRefundHashesMatchRealCoreFormulas() {
        String uuid = "00000000-0000-4000-8000-0000000000aa";
        String chargeHash = GachaPaymentPolicy.chargePayloadHash("key-1", uuid, "fugu_coin", 15000L, "gacha_reroll");
        assertEquals(
                SlotFingerprintSpec.sha256Hex("sink|key-1|" + uuid + "|fugu_coin|15000|gacha_reroll"),
                chargeHash);
        String refundHash = GachaPaymentPolicy.refundPayloadHash("key-2", uuid, "fugu_coin", 15000L, "gacha_refund");
        assertEquals(
                SlotFingerprintSpec.sha256Hex("key-2|" + uuid + "|fugu_coin|15000|gacha_refund"),
                refundHash);
        assertFalse(chargeHash.equals(refundHash));
    }

    @Test
    void reasonMappingUsesFourFixedReasons() {
        assertEquals("gacha_common", GachaPaymentPolicy.chargeReason("COIN_CLASSIC"));
        assertEquals("gacha_common", GachaPaymentPolicy.chargeReason("COIN_COMPANION_NEW"));
        assertEquals("gacha_common", GachaPaymentPolicy.chargeReason("COIN_COMPANION_LEGACY"));
        assertEquals("gacha_ticket_shop", GachaPaymentPolicy.chargeReason("TICKET_BUY"));
        assertEquals("gacha_reroll", GachaPaymentPolicy.chargeReason("REROLL_ITEM"));
        assertEquals("gacha_reroll", GachaPaymentPolicy.chargeReason("REROLL_FULL"));
        assertEquals("gacha_refund", GachaPaymentPolicy.refundReason());
        assertThrows(
                IllegalArgumentException.class, () -> GachaPaymentPolicy.chargeReason("NOPE"));
    }

    @Test
    void chargeClassificationStrictThreeWay() {
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_PENDING_FULFILL,
                GachaPaymentPolicy.classifyCharge(false, "OK", false, "COMMITTED", true));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_REJECTED_DEFINITIVE,
                GachaPaymentPolicy.classifyCharge(false, "VALIDATION_FAILED", false, null, false));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_REJECTED_DEFINITIVE,
                GachaPaymentPolicy.classifyCharge(false, "STALE_CONTROL_EPOCH", false, null, false));
        // First-seen replay must freeze, never confirm.
        assertEquals(
                GachaPaymentPolicy.STATE_FROZEN_AWAITING_CORE_RECONCILE,
                GachaPaymentPolicy.classifyCharge(false, "OK", true, "COMMITTED", true));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_UNKNOWN_FROZEN,
                GachaPaymentPolicy.classifyCharge(false, "COMMIT_UNKNOWN", false, null, false));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_UNKNOWN_FROZEN,
                GachaPaymentPolicy.classifyCharge(true, "", false, null, false));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_UNKNOWN_FROZEN,
                GachaPaymentPolicy.classifyCharge(false, "OK", false, "HELD", true));
    }

    @Test
    void refundClassificationDefinitiveRejectReturnsToUnfulfilled() {
        assertEquals(
                GachaPaymentPolicy.STATE_REFUNDED,
                GachaPaymentPolicy.classifyRefund(false, "OK", false, "COMMITTED", true));
        assertEquals(
                GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN,
                GachaPaymentPolicy.classifyRefund(false, "INVALID_ARGUMENT", false, null, false));
        assertEquals(
                GachaPaymentPolicy.STATE_REFUND_UNKNOWN_FROZEN,
                GachaPaymentPolicy.classifyRefund(false, "OK", true, "COMMITTED", true));
        assertEquals(
                GachaPaymentPolicy.STATE_REFUND_UNKNOWN_FROZEN,
                GachaPaymentPolicy.classifyRefund(true, "", false, null, false));
    }

    @Test
    void zeroCostAndBlockingStates() {
        assertTrue(GachaPaymentPolicy.isZeroCost(0L));
        assertFalse(GachaPaymentPolicy.isZeroCost(1L));
        assertEquals(8, GachaPaymentPolicy.BLOCKING_STATES.size());
        assertTrue(GachaPaymentPolicy.isBlockingState("PENDING_CHARGE"));
        assertTrue(GachaPaymentPolicy.isBlockingState("LEDGER_CONTRADICTION_FROZEN"));
        assertFalse(GachaPaymentPolicy.isBlockingState("FULFILLED_ZERO_COST"));
        assertTrue(GachaPaymentPolicy.isFulfillmentProven("REROLL_FULL", "FULFILLED_ZERO_COST"));
        assertFalse(GachaPaymentPolicy.isFulfillmentProven("REROLL_FULL", "CHARGE_CONFIRMED_PENDING_FULFILL"));
    }

    // ---- refund guard negative controls ----

    private GachaLedgerDb.RefundHistoryRow historyRow(long seq) {
        return new GachaLedgerDb.RefundHistoryRow(
                "attempt-1", seq, "refund-key-" + seq, "player-uuid", 10000L, "fugu_coin",
                "gacha_refund", "hash", 3L, "[]", "fp", 1L, 1000L);
    }

    private GachaLedgerDb.RefundEvidenceRow evidenceRow(long seq, String status) {
        return new GachaLedgerDb.RefundEvidenceRow(
                "ev-" + seq, "attempt-1", seq, "RESULT", status, "", null, false, "{}", 1L, 1000L);
    }

    @Test
    void refundGuardBlocksUnknownPreviousAttemptAndConfirmedRefund() {
        // Previous attempt reserved but no RESULT evidence -> blocked, history untouched by caller.
        var blocked = GachaPaymentPolicy.evaluateRefundGuard(
                List.of(historyRow(1)), List.of(), false, "REFUND_PENDING");
        assertFalse(blocked.allowed());

        // Confirmed refund evidence exists -> blocked.
        var confirmed = GachaPaymentPolicy.evaluateRefundGuard(
                List.of(historyRow(1)), List.of(evidenceRow(1, "COMMITTED")), true, "REFUNDED");
        assertFalse(confirmed.allowed());

        // Unknown outcome evidence -> blocked.
        var unknown = GachaPaymentPolicy.evaluateRefundGuard(
                List.of(historyRow(1)), List.of(evidenceRow(1, "UNKNOWN")), false, "REFUND_UNKNOWN_FROZEN");
        assertFalse(unknown.allowed());

        // Projection/evidence mismatch -> blocked.
        var mismatch = GachaPaymentPolicy.evaluateRefundGuard(
                List.of(historyRow(1)),
                List.of(evidenceRow(1, "CHARGE_CONFIRMED_UNFULFILLED_FROZEN")),
                false, "REFUNDED");
        assertFalse(mismatch.allowed());

        // Definitive not-sent evidence matching projection -> allowed.
        var allowed = GachaPaymentPolicy.evaluateRefundGuard(
                List.of(historyRow(1)),
                List.of(evidenceRow(1, "CHARGE_CONFIRMED_UNFULFILLED_FROZEN")),
                false, "CHARGE_CONFIRMED_UNFULFILLED_FROZEN");
        assertTrue(allowed.allowed());

        // No history at all -> allowed.
        assertTrue(GachaPaymentPolicy.evaluateRefundGuard(List.of(), List.of(), false, null).allowed());
    }

    // ---- delivery proof partition ----

    @Test
    void partitionInvariantAndStates() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaDeliveryProof.Partition(3, 1, 1, 0));
        var pending = GachaDeliveryProof.Partition.pending(3);
        assertEquals(GachaDeliveryProof.STATE_PENDING, pending.state());
        assertTrue(GachaDeliveryProof.canDispatch(pending));
        var frozen = new GachaDeliveryProof.Partition(3, 1, 1, 1);
        assertEquals(GachaDeliveryProof.STATE_UNKNOWN_FROZEN, frozen.state());
        assertFalse(GachaDeliveryProof.canDispatch(frozen));
    }

    @Test
    void verifiedFullAndPartial() {
        var before = GachaDeliveryProof.Partition.pending(3);
        var full = GachaDeliveryProof.applyVerification(before, 3, 0, 3, true);
        assertEquals(GachaDeliveryProof.STATE_DELIVERED, full.state());
        assertEquals(3, full.partition().confirmedDelivered());
        assertEquals(0, full.partition().unknown());

        var partial = GachaDeliveryProof.applyVerification(before, 2, 1, 2, true);
        assertEquals(GachaDeliveryProof.STATE_PARTIAL, partial.state());
        assertEquals(2, partial.partition().confirmedDelivered());
        assertEquals(1, partial.partition().confirmedUndelivered());
    }

    @Test
    void postMutationMismatchMovesAddedToUnknownNotUndelivered() {
        var before = GachaDeliveryProof.Partition.pending(3);
        var res = GachaDeliveryProof.applyVerification(before, 2, 1, 0, false);
        assertEquals(GachaDeliveryProof.STATE_UNKNOWN_FROZEN, res.state());
        assertEquals(2, res.partition().unknown());
        assertEquals(1, res.partition().confirmedUndelivered()); // leftover stays confirmed-undelivered
        assertEquals(0, res.partition().confirmedDelivered());
        // Sum invariant preserved.
        assertEquals(
                res.partition().expected(),
                res.partition().confirmedDelivered()
                        + res.partition().confirmedUndelivered()
                        + res.partition().unknown());
    }

    @Test
    void startupResidueMovesWholeDispatchedToUnknown() {
        var verifying = new GachaDeliveryProof.Partition(4, 1, 3, 0);
        var residue = GachaDeliveryProof.startupResidueToUnknown(verifying, 3);
        assertEquals(0, residue.confirmedUndelivered());
        assertEquals(3, residue.unknown());
        assertEquals(1, residue.confirmedDelivered());
        assertEquals(GachaDeliveryProof.STATE_UNKNOWN_FROZEN, residue.state());
        // Rollback (pre-mutation failure) leaves the partition untouched.
        assertEquals(verifying, GachaDeliveryProof.rollbackDispatch(verifying));
    }

    // ---- ledger-backed delivery CAS / recovery ----

    private GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    private GachaLedgerDb.DeliveryEntitlementRow deliveryRow(String id, String state, long gen,
            int expected, int delivered, int undelivered, int unknown) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.DeliveryEntitlementRow(
                id, "idem-" + id, "attempt-1", null, "PLAYER_DELIVERY",
                "00000000-0000-4000-8000-000000000001", false,
                expected, delivered, undelivered, unknown, 0, null, gen,
                null, null, null, null, null, null, null, null, state, "", now, now);
    }

    @Test
    void ledgerDispatchRollbackAndVerifyFreeze(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            db.insertDeliveryEntitlement(deliveryRow("d1", "PENDING_DELIVERY", 0, 2, 0, 2, 0));
            assertTrue(db.casDispatchDelivery("d1", 0, "deliver-x", "deliver-x:deliver", "fp", "/tmp/x.dat", null));
            // Pre-mutation rollback: quantities unchanged, gen bumped, no freeze.
            assertTrue(db.casRollBackDispatch("d1", "deliver-x"));
            var afterRollback = db.getDeliveryEntitlement("d1").orElseThrow();
            assertEquals("PENDING_DELIVERY", afterRollback.state());
            assertEquals(2, afterRollback.confirmedUndeliveredQty());
            assertEquals(0, afterRollback.unknownQty());

            // Re-dispatch then post-mutation mismatch -> frozen with added qty in unknown.
            assertTrue(db.casDispatchDelivery("d1", afterRollback.deliveryGen(), "deliver-y", "deliver-y:deliver", "fp", "/tmp/x.dat", null));
            var part = GachaDeliveryProof.applyVerification(
                    new GachaDeliveryProof.Partition(2, 0, 2, 0), 1, 1, 0, false);
            assertTrue(db.applyDeliveryVerification(
                    "d1", "deliver-y", part.state(), part.partition().confirmedDelivered(),
                    part.partition().confirmedUndelivered(), part.partition().unknown(), 0, null, null));
            var frozen = db.getDeliveryEntitlement("d1").orElseThrow();
            assertEquals("DELIVERY_UNKNOWN_FROZEN", frozen.state());
            assertEquals(1, frozen.unknownQty());
            assertEquals(1, frozen.confirmedUndeliveredQty());
            // reconcile-unknown appends evidence only.
            assertTrue(db.appendDeliveryEvidence("d1", "admin note 1"));
            var afterEvidence = db.getDeliveryEntitlement("d1").orElseThrow();
            assertEquals(frozen.unknownQty(), afterEvidence.unknownQty());
            assertEquals(frozen.state(), afterEvidence.state());
            assertTrue(afterEvidence.channelEvidence().contains("admin note 1"));
        } finally {
            db.close();
        }
    }

    @Test
    void startupRecoveryMovesVerifyingResidueToUnknown(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            // Simulate a crashed dispatch: VERIFYING with dispatched_qty=3 (CAS sets it from
            // confirmed_undelivered at dispatch time; recovery moves dispatched_qty to unknown).
            GachaLedgerDb.DeliveryEntitlementRow crashed =
                    new GachaLedgerDb.DeliveryEntitlementRow(
                            "d9", "idem-d9", "attempt-1", null, "PLAYER_DELIVERY",
                            "00000000-0000-4000-8000-000000000001", false,
                            3, 0, 3, 0, 3, "PENDING_DELIVERY", 1L,
                            "deliver-x", "deliver-x:deliver", "fp", null, null, null, null, null,
                            "DELIVERY_DISPATCHED_VERIFYING", "", System.currentTimeMillis(),
                            System.currentTimeMillis());
            db.insertDeliveryEntitlement(crashed);
            var report = db.runStartupRecovery();
            assertEquals(1, report.deliveryEntitlementsFrozen());
            var row = db.getDeliveryEntitlement("d9").orElseThrow();
            assertEquals("DELIVERY_UNKNOWN_FROZEN", row.state());
            assertEquals(3, row.unknownQty());
            assertEquals(0, row.confirmedUndeliveredQty());
        } finally {
            db.close();
        }
    }
}
