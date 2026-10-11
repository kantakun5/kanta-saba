package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.HubTexts;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EmojiTextTest {
    private static final String ID = "123456789012345678";

    @Test
    void customEmojiBecomesColonName() {
        assertEquals(":blob:", EmojiText.toMinecraft("<:blob:" + ID + ">"));
        assertEquals(":blob:", EmojiText.toMinecraft("<a:blob:" + ID + ">"));
    }

    @Test
    void supplementaryEmojiUsesShortcodeOrFallback() {
        assertEquals(":grinning:", EmojiText.toMinecraft(ch(0x1F600)));
        assertEquals(":smile:", EmojiText.toMinecraft(ch(0x1F604) + "\uD83C\uDFFB"));
        assertEquals(HubTexts.EMOJI_FALLBACK, EmojiText.toMinecraft(ch(0x1F916)));
        assertEquals(
                HubTexts.EMOJI_FALLBACK,
                EmojiText.toMinecraft("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"));
    }

    @Test
    void fontSafeSymbolsPassThroughAndShortcodesExpand() {
        assertEquals("\u2764", EmojiText.toMinecraft("\u2764\uFE0F"));
        assertEquals("\u2764", EmojiText.toMinecraft(":heart:"));
        assertEquals(ch(0x2705), EmojiText.toMinecraft(ch(0x2705)));
        assertEquals(":heart:", EmojiText.toMinecraft("<:heart:" + ID + ">"));
    }

    @Test
    void plainTextAndJapaneseStay() {
        assertEquals("こんにちは", EmojiText.toMinecraft("こんにちは"));
        assertEquals("12:30:00", EmojiText.toDiscord("12:30:00", Map.of()));
        assertEquals(":not_an_emoji:", EmojiText.toDiscord(":not_an_emoji:", Map.of()));
    }

    @Test
    void gameToDiscordShortcodesAndGuildNames() {
        EmojiCatalog.Entry blob = new EmojiCatalog.Entry("blob", ID, true);
        Map<String, EmojiCatalog.Entry> catalog = Map.of("blob", blob, "smile", new EmojiCatalog.Entry("smile", ID, false));
        assertEquals(ch(0x1F604), EmojiText.prepareForDiscordSrv(":smile:", Map.of()));
        assertEquals(ch(0x1F44D), EmojiText.prepareForDiscordSrv(":+1:", Map.of()));
        assertEquals(":smile:", EmojiText.prepareForDiscordSrv(":smile:", catalog));
        assertEquals(":blob:", EmojiText.prepareForDiscordSrv(":blob:", catalog));
        assertEquals("<a:blob:" + ID + ">", EmojiText.toDiscord(":blob:", catalog));
        assertEquals("<:smile:" + ID + ">", EmojiText.toDiscord("hi :smile:", catalog).substring(3));
        assertEquals("<:smile:" + ID + ">", EmojiText.prepareForDiscordSrv("<:smile:" + ID + ">", Map.of()));
    }

    @Test
    void duplicateGuildNamesAreNotSubstituted() {
        Map<String, EmojiCatalog.Entry> catalog =
                EmojiCatalog.unique(
                        List.of(
                                new EmojiCatalog.Entry("blob", ID, false),
                                new EmojiCatalog.Entry("blob", "123456789012345679", false)));
        assertTrue(catalog.isEmpty());
        assertEquals(":blob:", EmojiText.toDiscord(":blob:", catalog));
    }

    @Test
    void mentionsAreNotIntroduced() {
        assertEquals("@everyone", EmojiText.toDiscord("@everyone", Map.of()));
        assertEquals("@here stay", EmojiText.prepareForDiscordSrv("@here stay", Map.of()));
        String user = "<@123456789012345678>";
        assertEquals("hi " + user, EmojiText.toDiscord("hi " + user, Map.of()));
        Map<String, EmojiCatalog.Entry> catalog =
                Map.of("everyone", new EmojiCatalog.Entry("everyone", ID, false));
        String mention = EmojiText.toDiscord(":everyone:", catalog);
        assertEquals("<:everyone:" + ID + ">", mention);
        assertEquals(0, EmojiText.mentionSignals(mention));
        assertEquals("hi", EmojiText.guardMentions("hi", "hi @everyone"));
        assertFalse(EmojiText.toDiscord("hello :smile:", Map.of()).contains("<@"));
    }

    private static String ch(int codePoint) {
        return new String(Character.toChars(codePoint));
    }
}
