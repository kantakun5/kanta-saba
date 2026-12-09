package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import dev.fugu.core.pay.PayNotification;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-136 UNKNOWN rules: the same intent/key is only ever inquired, a new key is never created, and
 * the per-sender lock stays until the result is settled.
 */
class PayServiceUnknownTest {

    @Test
    void lostReplyMarksUnknownAndInquiryRecoversWithoutResending() {
        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 5_000L);
            PayHarness.CommitThenFailCurrency flaky =
                    new PayHarness.CommitThenFailCurrency(harness.core.currency());
            harness.currency = flaky;
            harness.service = harness.build();

            long operationsBefore = harness.operationCount();
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "2.50");
            harness.advance(intent);

            PayResult unknown = harness.confirm(intent);
            assertEquals(PayResultCode.UNKNOWN, unknown.code());
            assertEquals(PayIntentState.UNKNOWN, harness.state(intent));
            assertEquals(operationsBefore + 1L, harness.operationCount());

            // A new action is locked and a second confirm only inquires.
            assertEquals(
                    PayResultCode.REJECTED_IN_FLIGHT,
                    harness.service.start(PayHarness.ALICE, "Bob", "2.50").code());
            PayResult secondConfirm = harness.confirm(intent);
            assertEquals(
                    PayResultCode.COMMITTED,
                    secondConfirm.code(),
                    "a repeat confirm only inquires and settles the same key");
            assertEquals(1, flaky.calls.get(), "no re-send");
            assertEquals(operationsBefore + 1L, harness.operationCount());

            PayResult recovered = harness.status(intent);
            assertEquals(PayResultCode.COMMITTED, recovered.code());
            assertEquals(PayIntentState.COMMITTED, harness.state(intent));
            assertEquals(operationsBefore + 1L, harness.operationCount());
            assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
            assertEquals(
                    1L,
                    harness.core.payNotifications().list(PayHarness.ALICE, 10).stream()
                            .filter(n -> n.kind() == PayNotification.Kind.SENDER_RESULT)
                            .count());
            assertEquals(4_750L, harness.balance(PayHarness.ALICE));
            assertEquals(250L, harness.balance(PayHarness.BOB));
        } finally {
            harness.close();
        }
    }

    @Test
    void unknownWithoutACommitStaysUnknownAndKeepsTheLock() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness harness = new PayHarness(fake);
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            java.util.concurrent.CompletableFuture<PayResult> pending =
                    harness.service.confirm(PayHarness.ALICE, intent.intentId());
            fake.loseReply();
            PayResult unknown = pending.join();

            assertEquals(PayResultCode.UNKNOWN, unknown.code());
            harness.now.set(harness.reload(intent).confirmedUtc() + 30_000L);
            assertEquals(PayResultCode.UNKNOWN, harness.status(intent).code());
            assertEquals(
                    PayResultCode.REJECTED_IN_FLIGHT,
                    harness.service.start(PayHarness.ALICE, "Bob", "10").code());
            assertEquals(1, fake.requests.size(), "no re-send through status/start");
            assertEquals(0L, harness.operationCount());
            assertEquals(0L, harness.accountCount(PayHarness.BOB), "inquiry created no account");
            assertEquals(1L, harness.core.payIntents().count());
        } finally {
            harness.close();
        }
    }

    @Test
    void sameKeyWithDifferentPayloadIsNeverTreatedAsCommitted() throws Exception {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness harness = new PayHarness(fake);
        try {
            harness.fund(PayHarness.ALICE, 1_000L);
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "100");
            harness.advance(intent);
            java.util.concurrent.CompletableFuture<PayResult> pending =
                    harness.service.confirm(PayHarness.ALICE, intent.intentId());
            fake.loseReply();
            assertEquals(PayResultCode.UNKNOWN, pending.join().code());

            // A different amount is committed under the same key (simulates a collision/conflict).
            CurrencyService.PostingResult conflict =
                    harness
                            .core
                            .currency()
                            .transfer(
                                    new CurrencyService.TransferRequest(
                                            new IdempotencyKey(intent.operationKey()),
                                            new PlayerId(PayHarness.ALICE.toString()),
                                            new PlayerId(PayHarness.BOB.toString()),
                                            Money.ofMinor(PayHarness.COIN, 101L),
                                            harness.ctx,
                                            "player_pay"));
            assertEquals(
                    dev.fugu.contracts.error.FuguErrorCode.OK, conflict.errorCode());

            PayResult status = harness.status(intent);
            assertEquals(PayResultCode.UNKNOWN, status.code());
            assertEquals(PayIntentState.UNKNOWN, harness.state(intent));
            assertEquals("IDEMPOTENCY_CONFLICT", status.errorCode());
            assertEquals(0L, harness.pendingNotifications(PayHarness.BOB));
            assertTrue(
                    harness.core.payNotifications().list(PayHarness.ALICE, 10).stream()
                            .noneMatch(n -> n.kind() == PayNotification.Kind.SENDER_RESULT));
        } finally {
            harness.close();
        }
    }

    @Test
    void restartExpiresWaitingIntentWithoutTransfer() {
        PayHarness harness = new PayHarness();
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.restart();

            Integer settled = harness.service.recoverOnStartup().join();

            assertEquals(0, settled);
            assertEquals(PayIntentState.EXPIRED, harness.state(intent));
            assertEquals(0L, harness.operationCount());
            assertEquals(PayResultCode.EXPIRED, harness.confirm(intent).code());
            assertEquals(
                    PayResultCode.REJECTED_STATE,
                    harness.service.status(PayHarness.ALICE, java.util.UUID.randomUUID()).code());
        } finally {
            harness.close();
        }
    }

    @Test
    void restartRecoversACommittedSendingIntentWithTheSameKey() {
        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 1_000L);
            PayHarness.CommitThenFailCurrency flaky =
                    new PayHarness.CommitThenFailCurrency(harness.core.currency());
            harness.currency = flaky;
            harness.service = harness.build();

            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            assertEquals(PayResultCode.UNKNOWN, harness.confirm(intent).code());
            long operations = harness.operationCount();

            harness.restart();
            Integer settled = harness.service.recoverOnStartup().join();

            assertEquals(1, settled);
            assertEquals(PayIntentState.COMMITTED, harness.state(intent));
            assertEquals(operations, harness.operationCount());
            assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
            assertEquals(1, flaky.calls.get());
        } finally {
            harness.close();
        }
    }

    @Test
    void offlineRecipientNotificationIsDeliveredExactlyOnceAndKeptForever() {
        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 10_000L);
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            assertEquals(PayResultCode.COMMITTED, harness.confirm(intent).code());

            assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
            List<PayNotification> first =
                    harness
                            .core
                            .payNotifications()
                            .claimPending(
                                    PayHarness.BOB, "LOGIN", harness.now.get(), 50);
            assertEquals(1, first.size());
            assertEquals("LOGIN", first.get(0).deliveryChannel());
            assertTrue(
                    harness
                            .core
                            .payNotifications()
                            .claimPending(PayHarness.BOB, "LOGIN", harness.now.get() + 1, 50)
                            .isEmpty(),
                    "a second login must not repeat the notification");

            // No TTL/delete: the row remains in history after delivery.
            assertEquals(1, harness.core.payNotifications().list(PayHarness.BOB, 10).size());
            assertEquals(1L, harness.core.payNotifications().count());
        } finally {
            harness.close();
        }
    }

    @Test
    void onlineCommitPokesTheRecipientOnce() {
        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 10_000L);
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            assertEquals(PayResultCode.COMMITTED, harness.confirm(intent).code());

            assertEquals(1, harness.receiptPokes.size());
            assertEquals(PayHarness.BOB, harness.receiptPokes.get(0));
            // A second confirm is answered from the committed row without another poke/row.
            harness.confirm(intent);
            assertEquals(1, harness.receiptPokes.size());
            assertEquals(1L, harness.core.payNotifications().count());
        } finally {
            harness.close();
        }
    }

    @Test
    void startupFailsAnOrphanSendingWithNoOperationAndAllowsANewIntent() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness harness = new PayHarness(fake);
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
            harness.advance(intent);
            // The process is "killed" while SENDING: the future never completes and no operation exists.
            harness.service.confirm(PayHarness.ALICE, intent.intentId());
            assertEquals(PayIntentState.SENDING, harness.reload(intent).state());

            harness.restart();
            Integer terminal = harness.service.recoverOnStartup().join();

            assertEquals(1, terminal);
            assertEquals(PayIntentState.FAILED, harness.state(intent));
            assertEquals("COMMIT_UNKNOWN", harness.reload(intent).lastError());
            assertEquals(1, fake.requests.size(), "startup must not resend");
            assertEquals(
                    1L,
                    harness.core.payNotifications().list(PayHarness.ALICE, 10).stream()
                            .filter(n -> n.kind() == PayNotification.Kind.SENDER_RESULT)
                            .count(),
                    "the sender gets a next-login result notice");

            PayIntent next = harness.start(PayHarness.ALICE, "Bob", "2");
            assertFalse(next.intentId().equals(intent.intentId()));
            assertFalse(next.operationKey().equals(intent.operationKey()));
            assertEquals(1, fake.requests.size(), "a new intent is a new user action");
        } finally {
            harness.close();
        }
    }

    @Test
    void startupFailsAnOrphanUnknownWithNoOperation() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness harness = new PayHarness(fake);
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
            harness.advance(intent);
            java.util.concurrent.CompletableFuture<PayResult> pending =
                    harness.service.confirm(PayHarness.ALICE, intent.intentId());
            fake.loseReply();
            assertEquals(PayResultCode.UNKNOWN, pending.join().code());
            assertEquals(PayIntentState.UNKNOWN, harness.state(intent));

            harness.restart();
            Integer terminal = harness.service.recoverOnStartup().join();

            assertEquals(1, terminal);
            assertEquals(PayIntentState.FAILED, harness.state(intent));
            assertEquals("COMMIT_UNKNOWN", harness.reload(intent).lastError());
            assertEquals(1, fake.requests.size());
        } finally {
            harness.close();
        }
    }

    @Test
    void startupDoesNotFailWhenTheInquiryItselfIsUnavailable() {
        PayHarness.FakeCurrency fake = new PayHarness.FakeCurrency(false);
        PayHarness harness =
                new PayHarness(fake, null, PayOperationReader.NONE);
        try {
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "1");
            harness.advance(intent);
            java.util.concurrent.CompletableFuture<PayResult> pending =
                    harness.service.confirm(PayHarness.ALICE, intent.intentId());
            fake.loseReply();
            assertEquals(PayResultCode.UNKNOWN, pending.join().code());

            harness.restart();
            Integer terminal = harness.service.recoverOnStartup().join();

            assertEquals(0, terminal, "an unavailable lookup must not declare failure");
            assertEquals(PayIntentState.UNKNOWN, harness.state(intent));
            assertEquals(
                    PayResultCode.REJECTED_IN_FLIGHT,
                    harness.service.start(PayHarness.ALICE, "Bob", "1").code());
        } finally {
            harness.close();
        }
    }

    @Test
    void startupBackfillsAMissingReceiptWithoutTransferringAgain() throws Exception {
        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 10_000L);
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            assertEquals(PayResultCode.COMMITTED, harness.confirm(intent).code());
            long operations = harness.operationCount();
            assertEquals(1, harness.core.payNotifications().list(PayHarness.BOB, 10).size());

            deleteReceipt(harness, intent);
            assertEquals(0, harness.core.payNotifications().list(PayHarness.BOB, 10).size());

            harness.restart();
            Integer terminal = harness.service.recoverOnStartup().join();

            assertEquals(0, terminal, "nothing to settle, only the receipt is missing");
            assertEquals(1, harness.core.payNotifications().list(PayHarness.BOB, 10).size());
            assertEquals(operations, harness.operationCount(), "no second transfer");
            assertEquals(1L, harness.pendingNotifications(PayHarness.BOB));
        } finally {
            harness.close();
        }
    }

    private static void deleteReceipt(PayHarness harness, PayIntent intent) throws Exception {
        try (java.sql.PreparedStatement ps =
                harness.core
                        .engine()
                        .connection()
                        .prepareStatement(
                                "DELETE FROM pay_notification"
                                        + " WHERE intent_id = ? AND kind = 'RECEIPT'")) {
            ps.setString(1, intent.intentId().toString());
            ps.executeUpdate();
        }
    }

    @Test
    void historyIsNotVisibleToUnrelatedPlayersAfterCommit() {        PayHarness harness = new PayHarness();
        try {
            harness.fund(PayHarness.ALICE, 10_000L);
            PayIntent intent = harness.start(PayHarness.ALICE, "Bob", "10");
            harness.advance(intent);
            harness.confirm(intent);

            assertEquals(1, harness.service.history(PayHarness.ALICE, 1, 10).size());
            assertEquals(1, harness.service.history(PayHarness.BOB, 1, 10).size());
            assertTrue(harness.service.history(PayHarness.CAROL, 1, 10).isEmpty());
            assertFalse(harness.core.payIntents().history(PayHarness.CAROL, 10, 0).iterator().hasNext());
        } finally {
            harness.close();
        }
    }
}
