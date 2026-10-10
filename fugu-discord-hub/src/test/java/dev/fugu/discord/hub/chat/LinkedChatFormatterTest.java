package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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
}
