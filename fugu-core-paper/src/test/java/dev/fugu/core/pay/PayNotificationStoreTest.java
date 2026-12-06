package dev.fugu.core.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.FuguCore;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-136 notifications: one row per intent/kind, at-most-once delivery, no TTL. */
class PayNotificationStoreTest {
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final String COIN = "fugu_coin";

    private FuguCore core;
    private PayIntentStore intents;
    private PayNotificationStore notifications;
    private PayIntent intent;

    @BeforeEach
    void setUp() {
        core = FuguCore.openInMemory();
        intents = core.payIntents();
        notifications = core.payNotifications();
        intent = intents.createOrReuse(ALICE, BOB, 250L, COIN, "player_pay", 1_000L, 4_000L).intent();
    }

    @AfterEach
    void tearDown() {
        if (core != null) {
            core.close();
        }
    }

    @Test
    void receiptIsInsertedOncePerIntent() {
        assertTrue(notifications.recordReceipt(intent, 5_000L));
        assertFalse(notifications.recordReceipt(intent, 5_100L));
        assertEquals(1, notifications.count());
        assertTrue(notifications.hasPending(BOB));
        assertFalse(notifications.hasPending(ALICE));
    }

    @Test
    void deliveryIsClaimedOnceAndRetainedForever() {
        notifications.recordReceipt(intent, 5_000L);

        List<PayNotification> first = notifications.claimPending(BOB, "LOGIN", 6_000L, 10);
        assertEquals(1, first.size());
        assertEquals(PayNotification.Kind.RECEIPT, first.get(0).kind());
        assertEquals(6_000L, first.get(0).deliveredUtc());
        assertEquals("LOGIN", first.get(0).deliveryChannel());

        assertTrue(notifications.claimPending(BOB, "LOGIN", 7_000L, 10).isEmpty());
        assertFalse(notifications.hasPending(BOB));

        // No delete/TTL: the delivered row is still listed for history.
        assertEquals(1, notifications.list(BOB, 10).size());
        assertEquals(1, notifications.count());
    }

    @Test
    void senderResultIsASeparateRowAndOnlyForTheSender() {
        notifications.recordReceipt(intent, 5_000L);
        assertTrue(notifications.recordSenderResult(intent, 5_100L));
        assertFalse(notifications.recordSenderResult(intent, 5_200L));
        assertEquals(2, notifications.count());
        assertEquals(1, notifications.list(BOB, 10).size());
        assertEquals(1, notifications.list(ALICE, 10).size());

        List<PayNotification> claimed = notifications.claimPending(ALICE, "CHAT", 6_000L, 10);
        assertEquals(1, claimed.size());
        assertEquals(PayNotification.Kind.SENDER_RESULT, claimed.get(0).kind());
        assertEquals(1, notifications.claimPending(BOB, "LOGIN", 6_000L, 10).size());
        assertEquals(2, notifications.count());
    }

    @Test
    void claimLimitAndUnknownChannelAreSafe() {
        notifications.recordReceipt(intent, 5_000L);
        List<PayNotification> claimed = notifications.claimPending(BOB, "NOT_A_CHANNEL", 6_000L, 1);
        assertEquals(1, claimed.size());
        assertEquals("NONE", notifications.list(BOB, 10).get(0).deliveryChannel());
        assertTrue(notifications.claimPending(UUID.randomUUID(), "CHAT", 6_000L, 10).isEmpty());
    }

    @Test
    void largeBacklogIsClaimedInBatchesOfFifty() {
        for (int i = 0; i < 51; i++) {
            PayIntent extra =
                    intents.createOrReuse(
                                    ALICE,
                                    BOB,
                                    100L + i,
                                    COIN,
                                    "player_pay",
                                    1_000L + i,
                                    4_000L + i)
                            .intent();
            assertTrue(intents.cancel(extra.intentId(), 2_000L + i));
            assertTrue(notifications.recordReceipt(extra, 5_000L + i));
        }

        assertEquals(50, notifications.claimPending(BOB, "LOGIN", 6_000L, 50).size());
        assertEquals(1, notifications.claimPending(BOB, "LOGIN", 6_001L, 50).size());
        assertTrue(notifications.claimPending(BOB, "LOGIN", 6_002L, 50).isEmpty());
        assertEquals(51, notifications.list(BOB, 100).size(), "delivered rows stay in history");
    }
}
