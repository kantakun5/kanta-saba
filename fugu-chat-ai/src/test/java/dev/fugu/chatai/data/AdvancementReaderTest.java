package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * Pure-logic tests for {@link AdvancementReader}: the Bukkit-facing {@code read(Player)}
 * loop needs a live server (no MockBukkit in this project), so counting, recipe exclusion
 * and title capping are verified through {@code summarize}/{@code isRecipeKey} fakes.
 */
final class AdvancementReaderTest {

    @Test
    void summarizeCountsOnlyDoneNonRecipeAndCollectsTitles() {
        List<AdvancementReader.Candidate> candidates = List.of(
                new AdvancementReader.Candidate(true, false, "石器時代"),
                new AdvancementReader.Candidate(false, false, "未達成は数えない"),
                new AdvancementReader.Candidate(true, true, "レシピ進捗は数えない"),
                new AdvancementReader.Candidate(true, false, null),
                new AdvancementReader.Candidate(true, false, "  "),
                new AdvancementReader.Candidate(true, false, "ダイヤモンド！"));

        PlayerDataSnapshot.AdvancementSummary summary = AdvancementReader.summarize(candidates);

        assertEquals(4, summary.doneCount());
        assertEquals(List.of("石器時代", "ダイヤモンド！"), summary.titleCatalogNames());
    }

    @Test
    void summarizeCapsTitlesAndTruncatesLongTitles() {
        List<AdvancementReader.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            candidates.add(new AdvancementReader.Candidate(true, false, "タイトル" + i));
        }
        candidates.add(new AdvancementReader.Candidate(true, false, "あ".repeat(150)));

        PlayerDataSnapshot.AdvancementSummary summary = AdvancementReader.summarize(candidates);

        assertEquals(26, summary.doneCount());
        assertEquals(AdvancementReader.MAX_TITLES, summary.titleCatalogNames().size());
        assertEquals("タイトル0", summary.titleCatalogNames().get(0));
    }

    @Test
    void summarizeTruncatesTitleBeyondCap() {
        List<AdvancementReader.Candidate> candidates = List.of(
                new AdvancementReader.Candidate(true, false, "あ".repeat(150)));
        PlayerDataSnapshot.AdvancementSummary summary = AdvancementReader.summarize(candidates);
        assertEquals(1, summary.titleCatalogNames().size());
        assertEquals(AdvancementReader.MAX_TITLE_CHARS, summary.titleCatalogNames().get(0).length());
    }

    @Test
    void recipeKeyDetection() {
        assertTrue(AdvancementReader.isRecipeKey("minecraft:recipes/tools/iron_pickaxe"));
        assertTrue(AdvancementReader.isRecipeKey("recipes/decorations/torch"));
        assertFalse(AdvancementReader.isRecipeKey("minecraft:story/root"));
        assertFalse(AdvancementReader.isRecipeKey("minecraft:adventure/trade"));
        assertTrue(AdvancementReader.isRecipeKey(null));
        assertTrue(AdvancementReader.isRecipeKey("  "));
    }

    @Test
    void summarizeToleratesNullAndEmpty() {
        assertEquals(0, AdvancementReader.summarize(null).doneCount());
        assertTrue(AdvancementReader.summarize(null).titleCatalogNames().isEmpty());
        assertEquals(0, AdvancementReader.summarize(List.of()).doneCount());
    }

    @Test
    void readOfNullPlayerReturnsNull() {
        // Patrol C-5: null means unavailable, never a definite "(0, [])" success.
        assertNull(new AdvancementReader().read(null));
    }

    @Test
    void readWithFailingPlayerReturnsNull() {
        // Whole-read failure injection (patrol C-5): a Player whose every call throws.
        // In this server-less test environment Bukkit.advancementIterator() itself also
        // fails; either way the whole read must report unavailable (null), not zero.
        Player failing = (Player) Proxy.newProxyInstance(
                AdvancementReaderTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    throw new IllegalStateException("injected failure");
                });
        assertNull(new AdvancementReader().read(failing));
    }
}
