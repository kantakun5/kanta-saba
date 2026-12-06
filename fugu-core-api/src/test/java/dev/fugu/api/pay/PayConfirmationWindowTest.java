package dev.fugu.api.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class PayConfirmationWindowTest {
    @Test
    void constructorStoresRequestedAt() {
        PayConfirmationWindow window = new PayConfirmationWindow(1_000L);

        assertEquals(1_000L, window.requestedAtEpochMillis());
        assertEquals(4_000L, window.readyAtEpochMillis());
    }

    @Test
    void ofFactoryMatchesConstructor() {
        assertEquals(new PayConfirmationWindow(2_000L), PayConfirmationWindow.of(2_000L));
    }

    @Test
    void rejectsNegativeRequestedAt() {
        assertThrows(IllegalArgumentException.class, () -> new PayConfirmationWindow(-1L));
        assertThrows(IllegalArgumentException.class, () -> PayConfirmationWindow.of(-1L));
    }

    @Test
    void cannotConfirmAt2999Millis() {
        PayConfirmationWindow window = new PayConfirmationWindow(0L);

        assertFalse(window.canConfirm(2_999L));
        assertEquals(1L, window.remainingMillis(2_999L));
    }

    @Test
    void canConfirmAt3000Millis() {
        PayConfirmationWindow window = new PayConfirmationWindow(0L);

        assertTrue(window.canConfirm(3_000L));
        assertEquals(0L, window.remainingMillis(3_000L));
    }

    @Test
    void canConfirmAfter3000Millis() {
        PayConfirmationWindow window = new PayConfirmationWindow(0L);

        assertTrue(window.canConfirm(3_001L));
        assertEquals(0L, window.remainingMillis(3_001L));
    }

    @Test
    void remainingDecreasesToZero() {
        PayConfirmationWindow window = new PayConfirmationWindow(0L);

        assertEquals(3_000L, window.remainingMillis(0L));
        assertEquals(2_000L, window.remainingMillis(1_000L));
        assertEquals(1_000L, window.remainingMillis(2_000L));
        assertEquals(0L, window.remainingMillis(3_000L));
        assertEquals(0L, window.remainingMillis(4_000L));
    }

    @Test
    void reversedClockIsTreatedAsBeforeReady() {
        PayConfirmationWindow window = new PayConfirmationWindow(1_000L);

        assertFalse(window.canConfirm(-1L));
        assertTrue(window.remainingMillis(-1L) >= 0L);
    }

    @Test
    void readyAtNearLongMaxSaturates() {
        PayConfirmationWindow window = new PayConfirmationWindow(Long.MAX_VALUE - 1_000L);

        assertEquals(Long.MAX_VALUE, window.readyAtEpochMillis());
        assertTrue(window.canConfirm(Long.MAX_VALUE));
        assertEquals(0L, window.remainingMillis(Long.MAX_VALUE));
    }

    @Test
    void requestedAtLongMaxSaturates() {
        PayConfirmationWindow window = new PayConfirmationWindow(Long.MAX_VALUE);

        assertEquals(Long.MAX_VALUE, window.readyAtEpochMillis());
        assertTrue(window.canConfirm(Long.MAX_VALUE));
        assertEquals(0L, window.remainingMillis(Long.MAX_VALUE));
    }

    @Test
    void remainingIsSafeForLongMinNow() {
        PayConfirmationWindow window = new PayConfirmationWindow(0L);

        assertTrue(window.remainingMillis(Long.MIN_VALUE) >= 0L);
    }

    @Test
    void equalRequestedAtGiveEqualHashCode() {
        PayConfirmationWindow first = new PayConfirmationWindow(5_000L);
        PayConfirmationWindow second = new PayConfirmationWindow(5_000L);

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    void differentRequestedAtAreNotEqual() {
        PayConfirmationWindow first = new PayConfirmationWindow(5_000L);
        PayConfirmationWindow second = new PayConfirmationWindow(5_001L);

        assertFalse(first.equals(second));
    }

    @Test
    void delayConstantIsThreeSeconds() {
        assertEquals(3_000L, PayConfirmationWindow.CONFIRMATION_DELAY_MILLIS);
    }
}
