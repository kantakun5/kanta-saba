package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class LinkedChatFormatterTest {
    @Test
    void plainLinkedMatchesD068() {
        assertEquals("Steve:fugutarou:hello", LinkedChatFormatter.plainLinked("Steve", "fugutarou", "hello"));
    }

    @Test
    void plainUnlinkedSenderOnly() {
        assertEquals("Steve:hello", LinkedChatFormatter.plainUnlinked("Steve", "hello"));
    }

    @Test
    void adventureComponentBuilds() {
        assertNotNull(LinkedChatFormatter.formatLinked("Steve", "fugutarou", "hi"));
        assertNotNull(LinkedChatFormatter.formatUnlinked("Steve", "hi"));
    }

    @Test
    void formatWithEmojisBuildsGrayDiscordNameAndEmojiMetadata() {
        String emojiId = "123456789012345678";
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(List.of(new EmojiCatalog.Entry("blob", emojiId, true)));

        Component rendered =
                LinkedChatFormatter.formatWithEmojis(
                        "Steve", Optional.of("fugutarou"), "hi :blob:!", true, catalog);
        assertEquals(
                "Steve:fugutarou: hi :blob:!",
                PlainTextComponentSerializer.plainText().serialize(rendered));
        assertEquals(NamedTextColor.GRAY, rendered.children().get(1).color());

        TextComponent emojiComp = findByInsertionPrefix(rendered, LinkedChatFormatter.EMOJI_INSERTION_PREFIX);
        assertNotNull(emojiComp);
        assertEquals(":blob:", emojiComp.content());
        assertEquals("fugu_emoji:" + emojiId + ":blob", emojiComp.insertion());
        assertNotNull(emojiComp.hoverEvent());
    }

    @Test
    void formatForDiscordGuardsEmojiExpansionAndRejectsSnowflake() {
        assertEquals(
                "Steve:\u200Bfugutarou: hello",
                LinkedChatFormatter.formatForDiscord("Steve", Optional.of("fugutarou"), "hello"));
        assertEquals(
                "Steve: hello",
                LinkedChatFormatter.formatForDiscord("Steve", Optional.of("606298990576664596"), "hello"));
        assertEquals(
                "Steve: hello",
                LinkedChatFormatter.formatForDiscord("Steve", Optional.empty(), "hello"));
    }

    @Test
    void shouldPrefixDiscordOutboundDetectsWebhookAndExistingPrefixes() {
        assertFalse(LinkedChatFormatter.shouldPrefixDiscordOutbound(true, "hello", "Steve"));
        assertFalse(LinkedChatFormatter.shouldPrefixDiscordOutbound(false, "Steve: hello", "Steve"));
        assertFalse(LinkedChatFormatter.shouldPrefixDiscordOutbound(false, "Steve » hello", "Steve"));
        assertFalse(LinkedChatFormatter.shouldPrefixDiscordOutbound(false, "<Steve> hello", "Steve"));
        assertTrue(LinkedChatFormatter.shouldPrefixDiscordOutbound(false, "hello", "Steve"));
        assertTrue(LinkedChatFormatter.shouldPrefixDiscordOutbound(false, "Steve is here", "Steve"));
    }

    @Test
    void unresolvedDiscordSenderNeverShowsASnowflake() {
        String name = LinkedChatFormatter.displayName(Optional.empty(), null, false);
        assertEquals("Discord", name);
        assertFalse(name.matches("\\d{10,}"));
        assertEquals(
                "Steve",
                LinkedChatFormatter.displayName(Optional.empty(), "Steve", true));
        assertEquals(
                "fugutarou",
                LinkedChatFormatter.displayName(Optional.of("fugutarou"), "Steve", false));
    }

    @Test
    void snowflakeConfigValueIsNeverDisplayed() {
        String snowflake = "606298990576664596";
        assertEquals(
                "Steve",
                LinkedChatFormatter.displayName(Optional.of(snowflake), "Steve", true));
        assertEquals(
                "Discord",
                LinkedChatFormatter.displayName(Optional.of(snowflake), null, false));
        assertEquals(
                "Steve:hello",
                LinkedChatFormatter.plainChatLine("Steve", Optional.of(snowflake), "hello", true));
        assertFalse(
                LinkedChatFormatter.plainChatLine(
                                "Steve", Optional.of(snowflake), "hello", true)
                        .contains(snowflake));
        assertEquals("Discord", LinkedChatFormatter.safeDiscordSender(snowflake));
        assertEquals("Steve:hello", LinkedChatFormatter.plainLinked("Steve", snowflake, "hello"));
    }

    @Test
    void formatWithEmojisLeavesDisallowedAndUnavailableEmojisPlain() {
        String vipId = "123456789012345678";
        String pubId = "123456789012345679";
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("vip", vipId, false, "vip", true, Set.of("role-vip")),
                        new EmojiCatalog.Entry("pub", pubId, false)));

        Component denied =
                LinkedChatFormatter.formatWithEmojis(
                        "Steve",
                        Optional.empty(),
                        ":vip: :pub:",
                        true,
                        catalog,
                        entry -> catalog.canUse(entry, Set.of(), false));
        assertEquals(
                "Steve: :vip: :pub:",
                PlainTextComponentSerializer.plainText().serialize(denied));
        assertEquals(
                null,
                findByInsertionValue(denied, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + vipId + ":vip"));
        assertNotNull(
                findByInsertionValue(denied, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + pubId + ":pub"));
    }

    @Test
    void shouldPrefixDiscordOutboundHandlesRawMessageOnlyAndMarkdownPrefixes() {
        assertTrue(
                LinkedChatFormatter.shouldPrefixDiscordOutbound(
                        false, true, "Steve: テスト", "Steve"));
        assertFalse(
                LinkedChatFormatter.shouldPrefixDiscordOutbound(
                        false, false, "**Admin** Steve » hello", "Steve"));
        assertFalse(
                LinkedChatFormatter.shouldPrefixDiscordOutbound(
                        false, false, "[Admin] **Steve**: hello", "Steve"));
        assertTrue(
                LinkedChatFormatter.shouldPrefixDiscordOutbound(
                        false, false, "[Admin] hello", "Steve"));
        assertTrue(
                LinkedChatFormatter.shouldPrefixDiscordOutbound(
                        false, false, "**Steve** is cool", "Steve"));
    }

    private static TextComponent findByInsertionPrefix(Component root, String prefix) {
        if (root instanceof TextComponent text
                && text.insertion() != null
                && text.insertion().startsWith(prefix)) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertionPrefix(child, prefix);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static TextComponent findByInsertionValue(Component root, String insertion) {
        if (root instanceof TextComponent text && insertion.equals(text.insertion())) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertionValue(child, insertion);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
