package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

class TabTextFieldTest {
    private static final ToIntFunction<String> WIDTH = String::length;
    private static final String UUID = "9f4b269b-1fef-3dec-9f0b-99a52202cefc";

    @Test
    void keepsTheCaretVisibleAtTheEndOfA36CharacterUuid() {
        TabTextField.View view = TabTextField.view(UUID, UUID.length(), 18, WIDTH);
        assertTrue(view.display().endsWith("_"));
        assertTrue(view.clippedLeft());
        assertFalse(view.clippedRight());
        assertTrue(view.display().length() <= 18);
        assertFalse(view.display().contains(UUID), "only a window may be shown");
    }

    @Test
    void keepsTheCaretVisibleAtTheStartAndMiddle() {
        TabTextField.View start = TabTextField.view(UUID, 0, 12, WIDTH);
        assertTrue(start.display().startsWith("_"));
        assertFalse(start.clippedLeft());
        assertTrue(start.clippedRight());

        int middle = UUID.length() / 2;
        TabTextField.View mid = TabTextField.view(UUID, middle, 20, WIDTH);
        assertTrue(mid.display().contains("_"));
        assertTrue(mid.display().length() <= 20);
        assertTrue(mid.clippedLeft());
        assertTrue(mid.clippedRight());
    }

    @Test
    void shortTextIsNotClipped() {
        TabTextField.View view = TabTextField.view("fugubot2", 8, 80, WIDTH);
        assertEquals("fugubot2_", view.display());
        assertFalse(view.clippedLeft());
        assertFalse(view.clippedRight());
    }

    @Test
    void insertSupportsPasteAndKeepsTheLimit() {
        StringBuilder text = new StringBuilder("ab");
        int caret = TabTextField.insert(text, 1, "-CD_", 64);
        assertEquals("a-CD_b", text.toString());
        assertEquals(5, caret);

        StringBuilder longText = new StringBuilder();
        TabTextField.insert(longText, 0, UUID + UUID, 40);
        assertEquals(40, longText.length());
        assertTrue(longText.toString().startsWith("9f4b269b"));
    }

    @Test
    void insertDropsCharactersThatCannotBeAPlayerNameOrUuid() {
        StringBuilder text = new StringBuilder();
        TabTextField.insert(text, 0, "a b!c/d%", 64);
        assertEquals("abcd", text.toString());
    }
}
