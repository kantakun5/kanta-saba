package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DiscordSoundImporterTest {
    @Test
    void acceptsPastedTokenShapes() {
        assertEquals("abc", DiscordSoundImporter.normalizeToken(" abc \r\n"));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("\"abc\""));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("'abc'"));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("Bot abc"));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("BotToken: abc"));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("BotToken: \"abc\""));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("token: 'abc'"));
        assertEquals("abc", DiscordSoundImporter.normalizeToken("\uFEFF\"Bot abc\"\n"));
        assertEquals("", DiscordSoundImporter.normalizeToken(null));
    }

    @Test
    void tokenShapeDoesNotExposeTheToken() {
        assertEquals("length=5 dots=1 whitespace=false", DiscordSoundImporter.tokenShape("a.bcd"));
        assertEquals("length=3 dots=0 whitespace=true", DiscordSoundImporter.tokenShape("a b"));
    }
}
