package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.villager.TraderHaggleStore.HaggleState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderHaggleStoreTest {
    @TempDir Path temp;

    @Test
    void persistsAtomicallyPrunesOldDaysAndResetsCleanly() {
        Path file = temp.resolve("haggle-state.yml");
        TraderHaggleStore store = new TraderHaggleStore(file, Logger.getLogger("StoreTest"));
        UUID player = UUID.randomUUID();

        HaggleState oldState =
                new HaggleState(65, 200, 1, false, "old", "HAPPY", List.of())
                        .appendChat("p", "hi", true)
                        .appendChat("ポッケ", "hello", false);
        store.putAndSave("2026-12-04", player, "general", oldState);
        assertTrue(Files.isRegularFile(file));

        HaggleState newState = HaggleState.initial(2);
        for (int i = 0; i < 8; i++) {
            newState = newState.appendChat("p", "msg-" + i, i % 2 == 0);
        }
        newState = new HaggleState(75, 350, 2, false, "今日もよろしく！", "DEAL", newState.chatLog());
        store.putAndSave("2026-12-05", player, "general", newState);

        assertTrue(Files.isRegularFile(temp.resolve("haggle-state.yml.bak")));
        assertFalse(Files.exists(temp.resolve("haggle-state.yml.tmp")));
        assertEquals(List.of("2026-12-05"), store.storedDayKeys());

        TraderHaggleStore reloaded = new TraderHaggleStore(file, Logger.getLogger("StoreTest"));
        HaggleState loaded = reloaded.getOrDefault("2026-12-05", player, "general", 2);
        assertEquals(75, loaded.mood());
        assertEquals(350, loaded.discountBps());
        assertEquals(2, loaded.turnsUsed());
        assertEquals("DEAL", loaded.lastEmotion());
        assertEquals(TraderHaggleStore.MAX_CHAT_LOG, loaded.chatLog().size());

        reloaded.reset("2026-12-05", player, "general");
        HaggleState afterReset = reloaded.getOrDefault("2026-12-05", player, "general", 2);
        assertEquals(0, afterReset.discountBps());
        assertEquals(0, afterReset.turnsUsed());
        assertEquals(60, afterReset.mood());
    }

    @Test
    void pruneExceptNeverRemovesNewerDaysAndFallsBackToBakOnCorruptYaml() throws Exception {
        Path file = temp.resolve("haggle-state.yml");
        TraderHaggleStore store = new TraderHaggleStore(file, Logger.getLogger("StoreTest"));
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        store.putAndSave("2026-12-05", playerA, "general", new HaggleState(60, 100, 1, false, "d5", "HAPPY", List.of()));
        store.putAndSave("2026-12-06", playerB, "general", new HaggleState(70, 200, 1, false, "d6", "DEAL", List.of()));
        // Even if an older day key is passed to pruneExcept, newer day 2026-12-06 MUST survive.
        assertEquals(0, store.pruneExcept("2026-12-05"));
        assertTrue(store.storedDayKeys().contains("2026-12-06"));
        assertEquals(200, store.getOrDefault("2026-12-06", playerB, "general", 0).discountBps());

        // Save again on 2026-12-06 so .bak has valid 2026-12-06 data, then corrupt primary file.
        store.putAndSave("2026-12-06", playerA, "general", new HaggleState(65, 150, 1, false, "d6a", "HAPPY", List.of()));
        Files.writeString(file, "days: [unclosed_corrupt_yaml");
        TraderHaggleStore recovered = new TraderHaggleStore(file, Logger.getLogger("StoreTest"));
        assertEquals(200, recovered.getOrDefault("2026-12-06", playerB, "general", 0).discountBps());
    }
}
