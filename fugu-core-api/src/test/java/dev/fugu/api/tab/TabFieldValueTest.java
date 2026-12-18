package dev.fugu.api.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class TabFieldValueTest {
    @Test
    void hiddenHasNoPayloadAndNoAccessors() {
        TabFieldValue hidden = TabFieldValue.hidden(TabFieldKind.CASH_MINOR, 100L);

        assertEquals(TabState.HIDDEN, hidden.state());
        assertFalse(hidden.hasValue());
        assertTrue(hidden.text().isEmpty());
        assertTrue(hidden.number().isEmpty());
    }

    @Test
    void nonVisibleStatesCannotCarryAValue() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new TabFieldValue(
                                TabFieldKind.CASH_MINOR,
                                TabState.HIDDEN,
                                "999",
                                null,
                                100L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new TabFieldValue(
                                TabFieldKind.CASH_MINOR,
                                TabState.UNKNOWN,
                                null,
                                999L,
                                100L));
    }

    @Test
    void visibleNeedsTheMatchingPayloadType() {
        TabFieldValue cash = TabFieldValue.visibleNumber(TabFieldKind.CASH_MINOR, 123L, 100L);
        assertEquals(123L, cash.number().orElseThrow());
        assertTrue(cash.text().isEmpty());

        TabFieldValue job = TabFieldValue.visibleText(TabFieldKind.JOBS_PRIMARY, "鉱夫 Lv12", 100L);
        assertEquals("鉱夫 Lv12", job.text().orElseThrow());
        assertTrue(job.number().isEmpty());

        assertThrows(
                IllegalArgumentException.class,
                () -> TabFieldValue.visibleText(TabFieldKind.CASH_MINOR, "123", 100L));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabFieldValue.visibleNumber(TabFieldKind.JOBS_PRIMARY, 12L, 100L));
    }

    @Test
    void visibleRequiresARealTimestamp() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabFieldValue.visibleText(TabFieldKind.PRESENCE, " ", 100L));
    }

    @Test
    void freshnessComesFromTheTimestamp() {
        TabFieldValue value = TabFieldValue.visibleText(TabFieldKind.AFK, "ACTIVE", 1_000L);

        assertTrue(value.isFresh(1_500L, 500L));
        assertFalse(value.isFresh(1_501L, 500L));
        assertFalse(value.isFresh(999L, 500L));
        assertFalse(TabFieldValue.unknown(TabFieldKind.AFK, 1_000L).isFresh(1_000L, 500L));
        assertThrows(IllegalArgumentException.class, () -> value.isFresh(1_000L, -1L));
    }

    @Test
    void unknownNoneAndUnavailableStayDistinct() {
        TabFieldValue unknown = TabFieldValue.unknown(TabFieldKind.AFK, 100L);
        TabFieldValue none = TabFieldValue.none(TabFieldKind.JOBS_PRIMARY, 100L);
        TabFieldValue unavailable = TabFieldValue.unavailable(TabFieldKind.AFK, 100L);

        assertNotEquals(unknown, none);
        assertNotEquals(none, unavailable);
        assertNotEquals(unknown, unavailable);
        assertFalse(unknown.hasValue());
        assertFalse(none.hasValue());
        assertFalse(unavailable.hasValue());
    }
}
