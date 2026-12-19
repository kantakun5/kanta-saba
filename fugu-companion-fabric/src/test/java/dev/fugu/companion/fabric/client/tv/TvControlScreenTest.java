package dev.fugu.companion.fabric.client.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame.PlayState;
import org.junit.jupiter.api.Test;

/** Pure URL-validation and label logic of {@link TvControlScreen} (B-280). */
class TvControlScreenTest {
    @Test
    void acceptsHttpsWatchUrl() {
        TvControlScreen.UrlValidation v =
                TvControlScreen.validatePlayUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assertTrue(v.ok());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", v.url());
    }

    @Test
    void trimsSurroundingWhitespace() {
        TvControlScreen.UrlValidation v =
                TvControlScreen.validatePlayUrl("  https://youtu.be/dQw4w9WgXcQ  ");
        assertTrue(v.ok());
        assertEquals("https://youtu.be/dQw4w9WgXcQ", v.url());
    }

    @Test
    void rejectsEmptyInput() {
        assertFalse(TvControlScreen.validatePlayUrl("").ok());
        assertFalse(TvControlScreen.validatePlayUrl(null).ok());
        assertFalse(TvControlScreen.validatePlayUrl("   ").ok());
        assertEquals(
                "URLを貼り付けてください", TvControlScreen.validatePlayUrl("").message());
    }

    @Test
    void rejectsWhitespaceAndControlChars() {
        // A space would split the "/tv play <url>" command into extra arguments.
        assertFalse(TvControlScreen.validatePlayUrl("https://example.com/a b").ok());
        assertFalse(TvControlScreen.validatePlayUrl("https://example.com/a\nb").ok());
        assertFalse(TvControlScreen.validatePlayUrl("https://example.com/a\tb").ok());
    }

    @Test
    void rejectsNonHttpsAndCommandLikeInput() {
        assertFalse(TvControlScreen.validatePlayUrl("http://www.youtube.com/watch?v=x").ok());
        assertFalse(TvControlScreen.validatePlayUrl("/tv play https://example.com").ok());
        assertFalse(TvControlScreen.validatePlayUrl("www.youtube.com/watch?v=x").ok());
        assertFalse(TvControlScreen.validatePlayUrl("https://").ok());
        assertFalse(TvControlScreen.validatePlayUrl("https:///watch?v=x").ok());
    }

    @Test
    void rejectsOverlongInput() {
        String longUrl = "https://example.com/" + "a".repeat(600);
        assertFalse(TvControlScreen.validatePlayUrl(longUrl).ok());
    }

    @Test
    void sizeAndPlayStateLabels() {
        assertEquals("シアター (4×3)", TvControlScreen.sizeLabel(TvSizeType.THEATER_4X3));
        assertEquals("ワイド (3×2)", TvControlScreen.sizeLabel(TvSizeType.WIDE_3X2));
        assertEquals("スモール (1×1)", TvControlScreen.sizeLabel(TvSizeType.SMALL_1X1));
        assertEquals("再生中", TvControlScreen.playStateLabel(PlayState.PLAYING));
        assertEquals("待機中", TvControlScreen.playStateLabel(PlayState.IDLE));
    }
}
