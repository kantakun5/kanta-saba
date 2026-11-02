package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Optional;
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
}
