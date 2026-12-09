package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabPayEntryTest {
    @Test
    void acceptsDigitsAndOneDotOnly() {
        assertTrue(TabPayEntry.accepts('1', ""));
        assertTrue(TabPayEntry.accepts('.', "1"));
        assertTrue(TabPayEntry.accepts('5', "1."));
        assertFalse(TabPayEntry.accepts('.', ""));
        assertFalse(TabPayEntry.accepts('.', "1.2"));
        assertFalse(TabPayEntry.accepts('-', "1"));
        assertFalse(TabPayEntry.accepts(',', "1000"));
        assertFalse(TabPayEntry.accepts('e', "1"));
        assertFalse(TabPayEntry.accepts(' ', "1"));
    }

    @Test
    void capsAtTenCharacters() {
        String max = "1000000.00";
        assertEquals(10, max.length());
        assertEquals(max, build(max));
        assertFalse(TabPayEntry.accepts('1', max));
    }

    @Test
    void appendAndBackspaceDoNotLoseValidText() {
        String value = "";
        for (char c : "12.50".toCharArray()) {
            value = TabPayEntry.append(value, c);
        }
        assertEquals("12.50", value);
        assertEquals("12.5", TabPayEntry.backspace(value));
        assertEquals("", TabPayEntry.backspace(""));
        // A rejected character leaves the text unchanged.
        assertEquals("12.5", TabPayEntry.append("12.5", 'x'));
    }

    private static String build(String digits) {
        String value = "";
        for (char c : digits.toCharArray()) {
            value = TabPayEntry.append(value, c);
        }
        return value;
    }
}
