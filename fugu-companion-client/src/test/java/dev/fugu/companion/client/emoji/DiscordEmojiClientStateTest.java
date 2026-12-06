package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Entry;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState.InsertResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordEmojiClientStateTest {
    @Test
    void searchUsableFiltersAndOrdersPrefixBeforeSubstring() {
        DiscordEmojiClientState state = new DiscordEmojiClientState();
        state.onCatalog(
                new Catalog(
                        "v1",
                        true,
                        15,
                        32,
                        List.of(
                                new Entry("100000000000000001", "my_blob", "my_blob", false, true),
                                new Entry("100000000000000002", "blob_cat", "blob_cat", true, true),
                                new Entry("100000000000000003", "blob_vip", "blob_vip", false, false))));

        List<Entry> results = state.searchUsable("blob", 6);
        assertEquals(List.of("blob_cat", "my_blob"), results.stream().map(Entry::alias).toList());
        assertEquals(1, state.searchUsable("blob", 1).size());
    }

    @Test
    void extractsShortcodeQueryAndRejectsTimeAndUrls() {
        assertEquals("blo", DiscordEmojiClientState.extractShortcodeQuery("hello :blo", 10));
        assertEquals("", DiscordEmojiClientState.extractShortcodeQuery("hello :", 7));
        assertEquals("a", DiscordEmojiClientState.extractShortcodeQuery("こんにちは:a", 7));

        assertNull(DiscordEmojiClientState.extractShortcodeQuery("12:30", 5));
        assertNull(DiscordEmojiClientState.extractShortcodeQuery("time 12:30", 10));
        assertNull(DiscordEmojiClientState.extractShortcodeQuery("http://example.com", 5));
        assertNull(DiscordEmojiClientState.extractShortcodeQuery("https://example.com/:abc", 24));
        assertNull(DiscordEmojiClientState.extractShortcodeQuery(":blob_cat:", 10));
        assertNull(DiscordEmojiClientState.extractShortcodeQuery("plain text", 10));

        InsertResult replaced = DiscordEmojiClientState.insertShortcode("hi :blo there", 7, "blob_cat");
        assertEquals("hi :blob_cat:  there", replaced.text());
        assertEquals(14, replaced.cursorPos());

        InsertResult direct = DiscordEmojiClientState.insertShortcode("hello ", 6, "wave");
        assertEquals("hello :wave: ", direct.text());
        assertEquals(13, direct.cursorPos());
    }

    @Test
    void persistsAnimationToggleAndBoundedRecentLru(@TempDir Path tempDir) {
        Path props = tempDir.resolve("config").resolve("fugu-companion").resolve("emoji.properties");
        DiscordEmojiClientState state = new DiscordEmojiClientState();
        state.loadFromFile(props);
        assertTrue(state.userAnimated());
        state.toggleUserAnimated();
        assertFalse(state.userAnimated());

        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String id = String.format("1000000000000000%02d", i);
            entries.add(new Entry(id, "e_" + i, "e_" + i, false, true));
            state.recordRecent(id);
        }
        state.recordRecent("100000000000000005");

        DiscordEmojiClientState reloaded = new DiscordEmojiClientState();
        reloaded.loadFromFile(props);
        reloaded.onCatalog(new Catalog("v1", true, 15, 32, entries));
        assertFalse(reloaded.userAnimated());
        assertEquals(DiscordEmojiClientState.MAX_RECENT, reloaded.recentIds().size());
        assertEquals("100000000000000005", reloaded.recentIds().get(0));
        assertFalse(reloaded.recentIds().contains("100000000000000000"));
        assertEquals(DiscordEmojiClientState.MAX_RECENT, reloaded.recentEntries().size());

        reloaded.reset();
        assertTrue(reloaded.catalog().emojis().isEmpty());
        assertFalse(reloaded.userAnimated());
    }
}
