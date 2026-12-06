package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-136 confirmation: 2,999/3,000 ms boundary, single send, cancel, ownership, fixed currency. */
class PayServiceConfirmTest {
    private PayHarness harness;

    @BeforeEach
    void setUp() {
        harness = new PayHarness();
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void confirmationIsBlockedAt2999AndAllowedAt3000() {
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");

        harness.now.set(intent.createdUtc() + 2_999L);
        PayResult early =
                harness.service.advance(PayHarness.ALICE, intent.intentId(), harness.now.get());
        assertEquals(PayResultCode.REJECTED_TOO_EARLY, early.code());
        assertEquals(1L, early.remainingMillis());
        PayResult earlyConfirm =
                harness.service.confirm(PayHarness.ALICE, intent.intentId()).join();
        assertEquals(PayResultCode.REJECTED_TOO_EARLY, earlyConfirm.code());
        assertEquals(PayIntentState.PENDING, harness.state(intent));
        assertEquals(0L, harness.operationCount());

        harness.now.set(intent.createdUtc() + 3_000L);
        PayResult ready =
                harness.service.advance(PayHarness.ALICE, intent.intentId(), harness.now.get());
        assertEquals(PayResultCode.AWAITING_CONFIRM, ready.code());
        assertEquals(PayIntentState.AWAITING_CONFIRM, harness.state(intent));
        assertEquals(0L, harness.operationCount(), "advance must never transfer");
    }

    @Test
    void confirmingOnceMovesTheExactAmountAndNotifiesTheRecipient() {
        harness.fund(PayHarness.ALICE, 5_000L);
        long operationsBefore = harness.operationCount();
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "12.34");

        assertEquals(PayResultCode.AWAITING_CONFIRM, harness.advance(intent).code());
        PayResult committed = harness.confirm(intent);

        assertEquals(PayResultCode.COMMITTED, committed.code());
        assertEquals(PayIntentState.COMMITTED, harness.state(intent));
        assertEquals(5_000L - 1_234L, harness.balance(PayHarness.ALICE));
        assertEquals(1_234L, harness.balance(PayHarness.BOB));
        assertEquals(operationsBefore + 1L, harness.operationCount());
        assertEquals(intent.operationKey(), lastTransferKey());
        assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
        assertTrue(harness.receiptPokes.contains(PayHarness.BOB));
        assertEquals(intent.intentId(), committed.intent().intentId());
        assertTrue(committed.intent().operationId() != null);
    }

    @Test
    void secondConfirmAndDoubleClickDoNotSendAgain() {
        harness.fund(PayHarness.ALICE, 20_000L);
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "100");
        harness.advance(intent);
        long operationsBefore = harness.operationCount();

        CompletableFuture<PayResult> first =
                harness.service.confirm(PayHarness.ALICE, intent.intentId());
        CompletableFuture<PayResult> second =
                harness.service.confirm(PayHarness.ALICE, intent.intentId());
        PayResult a = first.join();
        PayResult b = second.join();
        PayResult third = harness.confirm(intent);

        assertEquals(PayResultCode.COMMITTED, a.code());
        assertTrue(b.code() == PayResultCode.COMMITTED || b.code() == PayResultCode.UNKNOWN);
        assertEquals(PayResultCode.COMMITTED, third.code());
        assertEquals(operationsBefore + 1L, harness.operationCount(), "one operation only");
        assertEquals(10_000L, harness.balance(PayHarness.ALICE));
        assertEquals(10_000L, harness.balance(PayHarness.BOB));
        assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
    }

    @Test
    void insufficientFundsFailsWithoutMovingAnything() {
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "500");

        PayResult result = harness.confirm(intent);

        assertEquals(PayResultCode.FAILED, result.code());
        assertEquals(PayIntentState.FAILED, harness.state(intent));
        assertEquals(0L, harness.balance(PayHarness.ALICE));
        assertEquals(0L, harness.balance(PayHarness.BOB));
        assertEquals(0L, harness.operationCount());
        assertEquals(0L, harness.pendingNotifications(PayHarness.BOB));
    }

    @Test
    void cancelBeforeTheFinalClickPreventsTheTransfer() {
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
        harness.advance(intent);

        PayResult cancelled = harness.service.cancel(PayHarness.ALICE, intent.intentId());
        assertEquals(PayResultCode.CANCELLED, cancelled.code());
        assertEquals(PayIntentState.CANCELLED, harness.state(intent));

        assertEquals(PayResultCode.CANCELLED, harness.confirm(intent).code());
        assertEquals(0L, harness.operationCount());
        assertEquals(0L, harness.balance(PayHarness.BOB));
    }

    @Test
    void sendingCannotBeCancelledAndTheSingleTransferStillCompletes() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness fakeHarness = new PayHarness(fake);
        try {
            PayIntent intent = fakeHarness.start(PayHarness.ALICE, "Bob", "10");
            fakeHarness.advance(intent);

            CompletableFuture<PayResult> inFlight =
                    fakeHarness.service.confirm(PayHarness.ALICE, intent.intentId());
            assertEquals(PayIntentState.SENDING, fakeHarness.state(intent));
            assertEquals(
                    PayResultCode.REJECTED_STATE,
                    fakeHarness.service.cancel(PayHarness.ALICE, intent.intentId()).code());

            fake.commit();
            PayResult result = inFlight.join();
            assertEquals(PayResultCode.COMMITTED, result.code());
            assertEquals(1, fake.requests.size());
        } finally {
            fakeHarness.close();
        }
    }

    @Test
    void sendingStaysProcessingDuringTheThirtySecondGrace() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness fakeHarness = new PayHarness(fake);
        try {
            PayIntent intent = fakeHarness.start(PayHarness.ALICE, "Bob", "1");
            fakeHarness.advance(intent);
            CompletableFuture<PayResult> inFlight =
                    fakeHarness.service.confirm(PayHarness.ALICE, intent.intentId());

            PayIntent sending = fakeHarness.reload(intent);
            assertEquals(PayIntentState.SENDING, sending.state());
            long confirmedAt = sending.confirmedUtc();

            fakeHarness.now.set(confirmedAt + 29_999L);
            assertEquals(PayResultCode.SENDING, fakeHarness.status(intent).code());
            assertEquals(PayIntentState.SENDING, fakeHarness.state(intent));
            assertEquals(
                    PayResultCode.SENDING,
                    fakeHarness.service.confirm(PayHarness.ALICE, intent.intentId()).join().code(),
                    "a second confirm only reports processing");
            assertEquals(1, fake.requests.size());

            fakeHarness.now.set(confirmedAt + 30_000L);
            assertEquals(PayResultCode.UNKNOWN, fakeHarness.status(intent).code());
            assertEquals(PayIntentState.UNKNOWN, fakeHarness.state(intent));

            fake.commit();
            assertEquals(PayResultCode.COMMITTED, inFlight.join().code());
            assertEquals(PayIntentState.COMMITTED, fakeHarness.state(intent));
            assertEquals(1, fake.requests.size());
        } finally {
            fakeHarness.close();
        }
    }

    @Test
    void idempotencyConflictIsUnknownNotFailed() {
        PayHarness.ForcedErrorCurrency conflict =
                new PayHarness.ForcedErrorCurrency(
                        dev.fugu.contracts.error.FuguErrorCode.IDEMPOTENCY_CONFLICT);
        PayHarness harness = new PayHarness(conflict);
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
            harness.advance(intent);

            PayResult result = harness.confirm(intent);

            assertEquals(PayResultCode.UNKNOWN, result.code());
            assertEquals(PayIntentState.UNKNOWN, harness.state(intent));
            assertEquals("IDEMPOTENCY_CONFLICT", result.errorCode());
            assertEquals(
                    PayResultCode.REJECTED_IN_FLIGHT,
                    harness.service.start(PayHarness.ALICE, "Bob", "1").code());
            assertEquals(1, conflict.requests.size());
        } finally {
            harness.close();
        }
    }

    @Test
    void onlyTheOwnerCanConfirmStatusOrCancel() {
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
        harness.advance(intent);

        assertEquals(
                PayResultCode.REJECTED_NOT_OWNER,
                harness.service.confirm(PayHarness.BOB, intent.intentId()).join().code());
        assertEquals(
                PayResultCode.REJECTED_NOT_OWNER,
                harness.service.status(PayHarness.BOB, intent.intentId()).code());
        assertEquals(
                PayResultCode.REJECTED_NOT_OWNER,
                harness.service.cancel(PayHarness.BOB, intent.intentId()).code());
        assertEquals(0L, harness.operationCount());
    }

    @Test
    void logoutExpiresTheWaitingIntentAndCancelAllCountsIt() {
        PayIntent first = harness.start(PayHarness.ALICE, "Bob", "1");
        harness.advance(first);
        assertEquals(1, harness.service.expireForSender(PayHarness.ALICE));
        assertEquals(PayIntentState.EXPIRED, harness.state(first));
        assertEquals(PayResultCode.EXPIRED, harness.confirm(first).code());
        assertEquals(0L, harness.operationCount());

        PayIntent second = harness.start(PayHarness.ALICE, "Bob", "2");
        assertEquals(1, harness.service.cancelAll(PayHarness.ALICE));
        assertEquals(PayIntentState.CANCELLED, harness.state(second));
        assertEquals(0, harness.service.cancelAll(PayHarness.ALICE));
    }

    @Test
    void statusReportsEachState() {
        PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
        assertEquals(PayResultCode.PENDING, harness.status(intent).code());
        harness.advance(intent);
        assertEquals(PayResultCode.AWAITING_CONFIRM, harness.status(intent).code());
        harness.service.cancel(PayHarness.ALICE, intent.intentId());
        assertEquals(PayResultCode.CANCELLED, harness.status(intent).code());
    }

    @Test
    void transferUsesTheCurrencyFixedAtIntentCreation() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(true);
        PayHarness fakeHarness = new PayHarness(fake);
        try {
            PayIntent alt =
                    fakeHarness
                            .core
                            .payIntents()
                            .createOrReuse(
                                    PayHarness.ALICE,
                                    PayHarness.BOB,
                                    500L,
                                    "alt_coin",
                                    "player_pay",
                                    fakeHarness.now.get(),
                                    fakeHarness.now.get() + 3_000L)
                            .intent();

            fakeHarness.now.set(alt.createdUtc() + 3_000L);
            fakeHarness.service.advance(PayHarness.ALICE, alt.intentId(), fakeHarness.now.get());
            PayResult result =
                    fakeHarness.service.confirm(PayHarness.ALICE, alt.intentId()).join();

            assertEquals(PayResultCode.COMMITTED, result.code());
            assertEquals(1, fake.requests.size());
            assertEquals(
                    "alt_coin", fake.requests.get(0).amount().currencyId().value());
            assertEquals("alt_coin", result.intent().currencyId());
            assertEquals(alt.operationKey(), fake.requests.get(0).idempotencyKey().value());
            assertEquals("player_pay", fake.requests.get(0).reason());
        } finally {
            fakeHarness.close();
        }
    }

    private String lastTransferKey() {
        try (PreparedStatement ps =
                harness.core
                        .engine()
                        .connection()
                        .prepareStatement(
                                "SELECT idempotency_key FROM operations"
                                        + " WHERE idempotency_key LIKE 'player-pay-%'"
                                        + " ORDER BY created_at_utc DESC LIMIT 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString(1);
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return null;
    }
}
