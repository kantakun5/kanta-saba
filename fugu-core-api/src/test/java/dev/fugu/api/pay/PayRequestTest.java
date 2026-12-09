package dev.fugu.api.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PayRequestTest {
    private static final UUID INTENT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SENDER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID RECIPIENT = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @Test
    void acceptsTheMaximumAmount() {
        PayRequest request = new PayRequest(INTENT, SENDER, RECIPIENT, 100_000_000L);

        assertEquals(INTENT, request.intentId());
        assertEquals(SENDER, request.senderId());
        assertEquals(RECIPIENT, request.recipientId());
        assertEquals(100_000_000L, request.amountMinor());
    }

    @Test
    void rejectsAmountAboveTheMaximum() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PayRequest(INTENT, SENDER, RECIPIENT, 100_000_001L));
    }

    @Test
    void rejectsZeroAndNegativeAmounts() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PayRequest(INTENT, SENDER, RECIPIENT, 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PayRequest(INTENT, SENDER, RECIPIENT, -1L));
    }

    @Test
    void rejectsSelfPayment() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PayRequest(INTENT, SENDER, SENDER, 1L));
    }

    @Test
    void rejectsNullFields() {
        assertThrows(
                NullPointerException.class,
                () -> new PayRequest(null, SENDER, RECIPIENT, 1L));
        assertThrows(
                NullPointerException.class,
                () -> new PayRequest(INTENT, null, RECIPIENT, 1L));
        assertThrows(
                NullPointerException.class,
                () -> new PayRequest(INTENT, SENDER, null, 1L));
    }

    @Test
    void handlesAnOverLargeLongSafely() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PayRequest(INTENT, SENDER, RECIPIENT, Long.MAX_VALUE));
    }

    @Test
    void distinguishesIntentSenderAndRecipient() {
        PayRequest base = new PayRequest(INTENT, SENDER, RECIPIENT, 5L);

        PayRequest differentIntent =
                new PayRequest(UUID.fromString("00000000-0000-0000-0000-000000000099"), SENDER, RECIPIENT, 5L);
        PayRequest differentSender =
                new PayRequest(INTENT, UUID.fromString("00000000-0000-0000-0000-000000000098"), RECIPIENT, 5L);
        PayRequest differentRecipient =
                new PayRequest(INTENT, SENDER, UUID.fromString("00000000-0000-0000-0000-000000000097"), 5L);

        assertNotEquals(base, differentIntent);
        assertNotEquals(base, differentSender);
        assertNotEquals(base, differentRecipient);
        assertEquals(base, new PayRequest(INTENT, SENDER, RECIPIENT, 5L));
    }

    @Test
    void acceptsOneMinor() {
        PayRequest request = new PayRequest(INTENT, SENDER, RECIPIENT, 1L);

        assertEquals(1L, request.amountMinor());
    }

    @Test
    void sameIdsButDifferentAmountAreNotEqual() {
        PayRequest first = new PayRequest(INTENT, SENDER, RECIPIENT, 5L);
        PayRequest second = new PayRequest(INTENT, SENDER, RECIPIENT, 6L);

        assertNotEquals(first, second);
    }

    @Test
    void equalFieldsGiveEqualHashCode() {
        PayRequest first = new PayRequest(INTENT, SENDER, RECIPIENT, 5L);
        PayRequest second = new PayRequest(INTENT, SENDER, RECIPIENT, 5L);

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    void operationKeyUsesIntentId() {
        PayRequest request = new PayRequest(INTENT, SENDER, RECIPIENT, 5L);

        assertEquals("player-pay-" + INTENT, request.operationKey());
    }

    @Test
    void maxAmountConstant() {
        assertEquals(100_000_000L, PayRequest.MAX_AMOUNT_MINOR);
    }
}
