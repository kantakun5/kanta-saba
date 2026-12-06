package dev.fugu.companion.fabric.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class TabRowTextTest {
    @Test
    void removesOnlyTheFirstStatusBracket() {
        Component display =
                Component.literal("[online] ").append(
                        Component.literal("Demo_Aoi ").withStyle(ChatFormatting.WHITE))
                        .append(Component.literal("[狩] ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal("[農+1] [OW 1 2 3]"));
        TabRowText.Parsed parsed = TabRowText.parse(display);
        assertTrue(parsed.ok());
        assertEquals("online", parsed.statusLabel());
        StringBuilder rest = new StringBuilder();
        for (TabRowText.Segment segment : parsed.remainder()) {
            rest.append(segment.text());
        }
        assertEquals("Demo_Aoi [狩] [農+1] [OW 1 2 3]", rest.toString());
        // The first remainder segment keeps the server's white style.
        assertTrue(parsed.remainder().get(0).component().getStyle().getColor() != null);
    }

    @Test
    void rowsWithoutABracketAreNotGivenAFakeStatus() {
        TabRowText.Parsed parsed = TabRowText.parse(Component.literal("fugubot1"));
        assertFalse(parsed.ok());
        assertEquals(null, parsed.statusLabel());
        assertEquals("fugubot1", parsed.remainder().get(0).text());
    }

    @Test
    void multiSegmentBracketsAreSplitWithoutLosingTheRest() {
        Component display =
                Component.literal("[")
                        .append(Component.literal("DND").withStyle(ChatFormatting.RED))
                        .append(Component.literal("] Demo [職]"));
        TabRowText.Parsed parsed = TabRowText.parse(display);
        assertTrue(parsed.ok());
        assertEquals("DND", parsed.statusLabel());
        StringBuilder rest = new StringBuilder();
        for (TabRowText.Segment segment : parsed.remainder()) {
            rest.append(segment.text());
        }
        assertEquals("Demo [職]", rest.toString());
    }
}
