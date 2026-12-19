package dev.fugu.companion.fabric.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.tab.TabStatusStyle;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

/**
 * R3 left DND / 離席 / offline unconfirmed in the live client, so these tests run the real server
 * strings through the same parser, style and centering the screen uses.
 */
class TabRowBracketTest {
    private static final int LEFT = 6;
    private static final int RIGHT = 6;
    private static final int INNER = TabStatusStyle.innerWidth(s -> s.length() * 6);

    private static Component row(String statusCell) {
        return Component.literal("[" + statusCell + "] ")
                .append(Component.literal("fugubot1        ").withStyle(ChatFormatting.WHITE))
                .append(Component.literal("[ハンター] [農家 +1] [world 10 64 -20]"));
    }

    private static void assertStatus(String cell, TabStatusStyle.Status expected, String label) {
        TabRowText.Parsed parsed = TabRowText.parse(row(cell));
        assertTrue(parsed.ok(), "status bracket must parse: " + cell);

        TabStatusStyle.Style style = TabStatusStyle.fromLabel(parsed.statusLabel());
        assertEquals(expected, style.status(), cell);
        assertEquals(label, style.label(), cell);
        assertFalse(style.label().equals("UNKNOWN"), cell);
        assertFalse(style.label().equals("UNSUPPORTED"), cell);
        assertFalse(style.label().equals("HIDDEN"), cell);
        // The raw word from the server never reaches the screen unchanged when it is an enum name.
        if (!parsed.statusLabel().equals(label)) {
            assertFalse(
                    style.label().contains("UNKNOWN")
                            || style.label().contains("UNSUPPORTED")
                            || style.label().contains("HIDDEN"),
                    cell);
        }

        // The bracket is fixed: only the label moves, and it stays between the brackets.
        int bracketX = 40;
        int labelX = TabStatusStyle.labelX(bracketX, LEFT, INNER, label.length() * 6);
        assertTrue(labelX >= bracketX + LEFT, cell);
        assertTrue(
                labelX + label.length() * 6
                        <= TabStatusStyle.bracketRightX(bracketX, LEFT, INNER),
                cell);
        assertEquals(
                bracketX + LEFT + INNER,
                TabStatusStyle.bracketRightX(bracketX, LEFT, INNER),
                "bracket width is fixed for every status");
    }

    @Test
    void dndUsesTheFixedBracketAndALabel() {
        assertStatus("DND       ", TabStatusStyle.Status.DND, "DND");
    }

    @Test
    void idleUsesTheJapaneseLabel() {
        assertStatus("離席    ", TabStatusStyle.Status.IDLE, "離席");
    }

    @Test
    void offlineUsesTheLowercaseLabel() {
        assertStatus("offline   ", TabStatusStyle.Status.OFFLINE, "offline");
    }

    @Test
    void hiddenAndUnknownNeverShowRawWords() {
        assertStatus("非表示  ", TabStatusStyle.Status.HIDDEN, "非表示");
        assertStatus("不明    ", TabStatusStyle.Status.UNKNOWN, "不明");
        assertStatus("UNKNOWN   ", TabStatusStyle.Status.UNKNOWN, "不明");
        assertStatus("UNSUPPORTED", TabStatusStyle.Status.UNKNOWN, "不明");
    }

    @Test
    void everyStatusStillSplitsTheRestOfTheRowIdentically() {
        for (String cell : new String[] {"online  ", "離席    ", "DND       ", "offline   "}) {
            TabRowText.Parsed parsed = TabRowText.parse(row(cell));
            StringBuilder rest = new StringBuilder();
            for (TabRowText.Segment segment : parsed.remainder()) {
                rest.append(segment.text());
            }
            assertEquals("fugubot1        [ハンター] [農家 +1] [world 10 64 -20]", rest.toString(), cell);
        }
    }
}
