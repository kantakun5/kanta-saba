package dev.fugu.core.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.FuguCore;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-136 V15 pay_intent persistence: schema, idempotent create, guarded transitions, history. */
class PayIntentStoreTest {
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID CAROL = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String COIN = "fugu_coin";

    private FuguCore core;
    private PayIntentStore store;

    @BeforeEach
    void setUp() {
        core = FuguCore.openInMemory();
        store = core.payIntents();
    }

    @AfterEach
    void tearDown() {
        if (core != null) {
            core.close();
        }
    }

    @Test
    void freshDatabaseAppliesV15WithoutBreakingV14() throws Exception {
        try (Statement st = core.engine().connection().createStatement();
                ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_history")) {
            assertTrue(rs.next());
            assertEquals(15, rs.getInt(1));
        }
        for (String table : List.of("pay_intent", "pay_notification", "player_directory")) {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='"
                                            + table
                                            + "'")) {
                assertTrue(rs.next(), table + " must exist");
            }
        }
        for (String index :
                List.of(
                        "idx_pay_intent_from",
                        "idx_pay_intent_to",
                        "idx_pay_intent_state",
                        "idx_pay_notification_pending")) {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='index' AND name='"
                                            + index
                                            + "'")) {
                assertTrue(rs.next(), index + " must exist");
            }
        }
        assertEquals(0, store.count());
    }

    @Test
    void createStoresPendingWithFixedKeyCurrencyAndThreeSecondWindow() {
        PayIntentStore.CreateOutcome outcome =
                store.createOrReuse(ALICE, BOB, 12_345L, COIN, "player_pay", 1_000L, 4_000L);

        assertEquals(PayIntentStore.CreateStatus.CREATED, outcome.status());
        PayIntent intent = outcome.intent();
        assertEquals(PayIntentState.PENDING, intent.state());
        assertEquals("player-pay-" + intent.intentId(), intent.idempotencyKey());
        assertEquals(intent.operationKey(), intent.idempotencyKey());
        assertEquals(COIN, intent.currencyId());
        assertEquals(12_345L, intent.amountMinor());
        assertEquals(1_000L, intent.createdUtc());
        assertEquals(4_000L, intent.executeAfterUtc());
        assertEquals(null, intent.confirmedUtc());
        assertEquals("player_pay", intent.reason());
    }

    @Test
    void rapidSameRequestReusesOneIntentAndOtherParametersAreLocked() {
        PayIntentStore.CreateOutcome first =
                store.createOrReuse(ALICE, BOB, 500L, COIN, "player_pay", 1_000L, 4_000L);
        PayIntentStore.CreateOutcome again =
                store.createOrReuse(ALICE, BOB, 500L, COIN, "player_pay", 1_050L, 4_050L);
        PayIntentStore.CreateOutcome different =
                store.createOrReuse(ALICE, BOB, 501L, COIN, "player_pay", 1_100L, 4_100L);
        PayIntentStore.CreateOutcome otherRecipient =
                store.createOrReuse(ALICE, CAROL, 500L, COIN, "player_pay", 1_100L, 4_100L);

        assertEquals(PayIntentStore.CreateStatus.CREATED, first.status());
        assertEquals(PayIntentStore.CreateStatus.REUSED, again.status());
        assertEquals(first.intent().intentId(), again.intent().intentId());
        assertEquals(PayIntentStore.CreateStatus.LOCKED, different.status());
        assertEquals(PayIntentStore.CreateStatus.LOCKED, otherRecipient.status());
        assertEquals(1, store.count());
    }

    @Test
    void unknownOrSendingIntentLocksARepeatedRequest() {
        PayIntent created =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();
        assertTrue(store.markAwaitingConfirm(created.intentId(), 4_000L));
        assertTrue(store.claimSending(created.intentId(), 4_200L));
        assertTrue(store.markUnknown(created.intentId(), "COMMIT_UNKNOWN", 4_300L));

        PayIntentStore.CreateOutcome locked =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 5_000L, 8_000L);
        assertEquals(PayIntentStore.CreateStatus.LOCKED, locked.status());
        assertEquals(PayIntentState.UNKNOWN, locked.intent().state());
        assertEquals(1, store.count());
    }

    @Test
    void confirmStateCanOnlyBeClaimedOnce() {
        PayIntent intent =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();

        assertFalse(store.claimSending(intent.intentId(), 2_000L), "PENDING cannot send");
        assertTrue(store.markAwaitingConfirm(intent.intentId(), 4_000L));
        assertFalse(store.markAwaitingConfirm(intent.intentId(), 4_001L), "only once");
        assertTrue(store.claimSending(intent.intentId(), 4_200L));
        assertFalse(store.claimSending(intent.intentId(), 4_201L), "double click must not send");
        assertFalse(store.cancel(intent.intentId(), 4_300L), "SENDING cannot be cancelled");

        PayIntent sending = store.find(intent.intentId()).orElseThrow();
        assertEquals(PayIntentState.SENDING, sending.state());
        assertEquals(4_200L, sending.confirmedUtc());
    }

    @Test
    void commitWinsOverALateFailureAndIsNotDowngraded() {
        PayIntent intent =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();
        store.markAwaitingConfirm(intent.intentId(), 4_000L);
        store.claimSending(intent.intentId(), 4_100L);
        assertTrue(store.markCommitted(intent.intentId(), "op-1", 4_200L));
        assertFalse(store.markFailed(intent.intentId(), "VALIDATION_FAILED", 4_300L));
        assertFalse(store.markUnknown(intent.intentId(), "X", 4_300L));
        assertTrue(store.markCommitted(intent.intentId(), "op-1", 5_000L), "same commit is idempotent");

        PayIntent committed = store.find(intent.intentId()).orElseThrow();
        assertEquals(PayIntentState.COMMITTED, committed.state());
        assertEquals("op-1", committed.operationId());
    }

    @Test
    void cancelAndLogoutExpireOnlyTheWaitingStates() {
        PayIntent pending =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();
        PayIntent second =
                store.createOrReuse(BOB, ALICE, 200L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();

        assertTrue(store.cancel(pending.intentId(), 2_000L));
        assertFalse(store.cancel(pending.intentId(), 2_001L));
        assertEquals(PayIntentState.CANCELLED, store.find(pending.intentId()).orElseThrow().state());

        assertEquals(1, store.expireForSender(BOB, 3_000L));
        assertEquals(PayIntentState.EXPIRED, store.find(second.intentId()).orElseThrow().state());
        assertEquals(0, store.expireForSender(BOB, 3_100L));

        // History is retained with no TTL, but a recipient only sees COMMITTED payments.
        assertEquals(1, store.history(ALICE, 50, 0).size());
        assertEquals(1, store.history(BOB, 50, 0).size());
        assertEquals(2, store.count());
    }

    @Test
    void restartExpiresWaitingIntentsAndLeavesSendingForInquiry() {
        PayIntent pending =
                (store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)).intent();
        PayIntent sending =
                (store.createOrReuse(BOB, ALICE, 200L, COIN, "player_pay", 1_000L, 4_000L)).intent();
        store.markAwaitingConfirm(sending.intentId(), 4_000L);
        store.claimSending(sending.intentId(), 4_100L);

        assertEquals(1, store.expireAllPending(9_000L));
        assertEquals(PayIntentState.EXPIRED, store.find(pending.intentId()).orElseThrow().state());
        assertEquals(PayIntentState.SENDING, store.find(sending.intentId()).orElseThrow().state());
        assertEquals(1, store.findRecoverable().size());
        assertEquals(1, store.findRecoverable(BOB).size());
    }

    @Test
    void recipientHistoryShowsOnlyCommittedPayments() {
        PayIntent draft =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();
        assertEquals(1, store.history(ALICE, 10, 0).size());
        assertEquals(0, store.history(BOB, 10, 0).size(), "PENDING draft is sender-only");

        assertTrue(store.markAwaitingConfirm(draft.intentId(), 4_000L));
        assertTrue(store.claimSending(draft.intentId(), 4_100L));
        assertTrue(store.markCommitted(draft.intentId(), "op-1", 4_200L));
        assertEquals(1, store.history(BOB, 10, 0).size(), "COMMITTED is visible to recipient");

        PayIntent failed =
                store.createOrReuse(ALICE, BOB, 200L, COIN, "player_pay", 5_000L, 8_000L)
                        .intent();
        store.markAwaitingConfirm(failed.intentId(), 8_000L);
        store.claimSending(failed.intentId(), 8_100L);
        store.markFailed(failed.intentId(), "VALIDATION_FAILED", 8_200L);

        assertEquals(2, store.history(ALICE, 10, 0).size(), "sender keeps its own failures");
        assertEquals(1, store.history(BOB, 10, 0).size(), "failed attempt is hidden from recipient");
    }

    @Test
    void committedWithoutReceiptIsFindableForStartupBackfill() {
        PayIntent committed =
                store.createOrReuse(ALICE, BOB, 100L, COIN, "player_pay", 1_000L, 4_000L)
                        .intent();
        store.markAwaitingConfirm(committed.intentId(), 4_000L);
        store.claimSending(committed.intentId(), 4_100L);
        store.markCommitted(committed.intentId(), "op-1", 4_200L);

        List<PayIntent> missing = store.findCommittedMissingReceipt();
        assertEquals(1, missing.size());
        assertEquals(committed.intentId(), missing.get(0).intentId());
    }

    @Test
    void historyIsLimitedToThePlayerAndPaged() {
        for (int i = 0; i < 5; i++) {
            PayIntent intent =
                    store.createOrReuse(
                                    ALICE, BOB, 100L + i, COIN, "player_pay", 1_000L + i, 4_000L + i)
                            .intent();
            assertTrue(store.cancel(intent.intentId(), 2_000L + i));
        }
        assertEquals(5, store.history(ALICE, 10, 0).size());
        assertEquals(0, store.history(BOB, 10, 0).size(), "cancelled drafts are hidden from the recipient");
        assertEquals(0, store.history(CAROL, 10, 0).size());
        assertEquals(2, store.history(ALICE, 2, 0).size());
        assertEquals(2, store.history(ALICE, 2, 2).size());
        assertEquals(1, store.history(ALICE, 2, 4).size());
        assertTrue(store.history(ALICE, 0, 0).size() <= 50);
        assertEquals(0, store.findInFlight(ALICE).size());
    }
}
