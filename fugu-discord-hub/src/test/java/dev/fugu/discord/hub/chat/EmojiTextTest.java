package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.HubTexts;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EmojiTextTest {
    private static final String ID = "123456789012345678";
    private static final String ID_2 = "123456789012345679";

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
    void xShortcodeConvertsBidirectionally() {
        assertEquals("\u274C", EmojiText.toMinecraft(":x:"));
        assertEquals("\u274C", EmojiText.toMinecraft("\u274C"));
        assertEquals("\u274C", EmojiText.toDiscord(":x:", Map.of()));
        assertEquals("\u274C", EmojiText.prepareForDiscordSrv(":x:", Map.of()));
        assertEquals("\u274C", EmojiText.prepareForDiscordSrv(":x:", new EmojiCatalog(), Set.of(), false));
    }

    @Test
    void expandedUnicodeTableWorks() {
        assertEquals(ch(0x1F680), EmojiText.toDiscord(":rocket:", Map.of()));
        assertEquals("\u2728", EmojiText.toMinecraft(":sparkles:"));
        assertEquals(":rocket:", EmojiText.toMinecraft(ch(0x1F680)));
        assertEquals("\u2615", EmojiText.toMinecraft(":coffee:"));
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
    void roleGuardedAndCollisionSafeOutboundFormatting() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blob", ID, false),
                        new EmojiCatalog.Entry("blob", ID_2, true),
                        new EmojiCatalog.Entry("vip", "123456789012345680", false, "vip", true, Set.of("r1")),
                        new EmojiCatalog.Entry("wave_custom", "123456789012345681", false)));

        // Unusable role-locked emoji gets zero-width space guard.
        assertEquals(
                ":\u200Bvip:",
                EmojiText.prepareForDiscordSrv(":vip:", catalog, Set.of(), false));
        assertEquals(
                ":vip:",
                EmojiText.prepareForDiscordSrv(":vip:", catalog, Set.of("r1"), true));

        // Unique usable emoji stays :name: for DiscordSRV translateEmotes.
        assertEquals(
                ":wave_custom:",
                EmojiText.prepareForDiscordSrv(":wave_custom:", catalog, Set.of(), false));

        // Colliding first entry uses safe e_<last6> tag to avoid translateEmotes double expansion.
        assertEquals(
                "<:e_345678:" + ID + ">",
                EmojiText.prepareForDiscordSrv(":blob:", catalog, Set.of(), false));
        // Colliding second entry uses its collision alias blob_2 directly.
        assertEquals(
                "<a:blob_2:" + ID_2 + ">",
                EmojiText.prepareForDiscordSrv(":blob_2:", catalog, Set.of(), false));

        // When forceExplicitTags=true (pinned guild), all usable custom emojis expand to explicit
        // non-colliding <a?:e_<last6>:<id>> tags while role restrictions remain guarded.
        assertEquals(
                ":\u200Bvip:",
                EmojiText.prepareForDiscordSrv(":vip:", catalog, Set.of(), false, true));
        assertEquals(
                "<:e_345680:123456789012345680>",
                EmojiText.prepareForDiscordSrv(":vip:", catalog, Set.of("r1"), true, true));
        assertEquals(
                "<:e_345681:123456789012345681>",
                EmojiText.prepareForDiscordSrv(":wave_custom:", catalog, Set.of(), false, true));
        assertEquals(
                "<:e_345678:" + ID + "> <a:e_345679:" + ID_2 + "> \uD83D\uDE04",
                EmojiText.prepareForDiscordSrv(":blob: :blob_2: :smile:", catalog, Set.of(), false, true));
    }

    @Test
    void parseCustomEmojisSplitsSafelyWithoutTimeOrUrlFalsePositives() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blob", ID, false),
                        new EmojiCatalog.Entry("blob", ID_2, true)));
        List<EmojiText.Segment> segments =
                EmojiText.parseCustomEmojis(
                        "12:30:00 :blob_2: <a:other:" + ID + "> :unknown: https://a.b", catalog);
        assertEquals(5, segments.size());
        assertEquals(new EmojiText.TextSegment("12:30:00 "), segments.get(0));
        assertEquals(new EmojiText.CustomEmojiSegment(ID_2, "blob", "blob_2", true), segments.get(1));
        assertEquals(new EmojiText.TextSegment(" "), segments.get(2));
        assertEquals(new EmojiText.CustomEmojiSegment(ID, "blob", "blob", true), segments.get(3));
        assertEquals(new EmojiText.TextSegment(" :unknown: https://a.b"), segments.get(4));
    }

    @Test
    void duplicateGuildNamesAreNotSubstituted() {
        Map<String, EmojiCatalog.Entry> catalog =
                EmojiCatalog.unique(
                        List.of(
                                new EmojiCatalog.Entry("blob", ID, false),
                                new EmojiCatalog.Entry("blob", ID_2, false)));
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

    @Test
    void allRegisteredShortcodesMatchRegexAndVShortcodeRoundTrips() {
        for (String key : EmojiText.registeredShortcodes()) {
            assertTrue(
                    EmojiText.matchesShortcode(":" + key + ":"),
                    () -> "SHORTCODE did not match registered key: " + key);
        }
        assertEquals("\u270C", EmojiText.toDiscord(":v:", Map.of()));
        assertEquals("\u270C", EmojiText.prepareForDiscordSrv(":v:", new EmojiCatalog(), Set.of(), false));
        assertEquals("\u270C", EmojiText.toMinecraft(":v:"));
        assertEquals("\u270C", EmojiText.toMinecraft("\u270C\uD83C\uDFFB"));
        assertEquals(":grinning:", EmojiText.toMinecraft(":grinning:"));
    }

    @Test
    void parseCustomEmojisHonorsAllowedPredicate() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("pub", ID, false),
                        new EmojiCatalog.Entry("vip", ID_2, false, "vip", true, Set.of("r1"))));
        List<EmojiText.Segment> segments =
                EmojiText.parseCustomEmojis(
                        ":pub: :vip: <:vip:" + ID_2 + ">",
                        catalog,
                        entry -> catalog.canUse(entry, Set.of(), false));
        assertEquals(2, segments.size());
        assertEquals(new EmojiText.CustomEmojiSegment(ID, "pub", "pub", false), segments.get(0));
        assertEquals(new EmojiText.TextSegment(" :vip: <:vip:" + ID_2 + ">"), segments.get(1));
    }

    private static String ch(int codePoint) {
        return new String(Character.toChars(codePoint));
    }
}
