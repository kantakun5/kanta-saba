package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuideStoreTest {

    private static final Logger LOG = Logger.getLogger("GuideStoreTest");

    @Test
    void savesAndReloadsAtomically(@TempDir Path tempDir) throws Exception {
        // 親ディレクトリが無いパスでも保存時に作成されること。
        Path path = tempDir.resolve("nested/deeper/guide.yml");
        UUID player = UUID.randomUUID();
        GuideStore store = new GuideStore(path, LOG);
        GuideState state = store.getOrCreate(player);
        assertTrue(state.markDone("ch1/menu"));
        assertTrue(state.markDone("ch2/daily"));
        assertTrue(state.markGoalAnnounced("ch9") == false); // 未知章は立てられない
        assertTrue(state.markGoalAnnounced("ch1"));
        assertTrue(state.markAllAnnounced());
        store.saveSync();
        store.close();

        assertTrue(Files.exists(path));
        String yaml = Files.readString(path);
        assertTrue(yaml.contains("schema-version: 1"), yaml);
        assertFalse(Files.exists(path.resolveSibling("guide.yml.tmp")));

        GuideStore reloaded = new GuideStore(path, LOG);
        try {
            GuideState restored = reloaded.get(player).orElseThrow();
            assertEquals(java.util.Set.of("ch1/menu", "ch2/daily"), restored.doneStepsCopy());
            assertTrue(restored.isGoalAnnounced("ch1"));
            assertTrue(restored.allAnnounced());
        } finally {
            reloaded.close();
        }
    }

    @Test
    void unknownIdsOnLoadAreDroppedAndCompletedGoalsStayAnnounced(@TempDir Path tempDir)
            throws Exception {
        Path path = tempDir.resolve("guide.yml");
        UUID player = UUID.randomUUID();
        Files.writeString(
                path,
                "schema-version: 1\n"
                        + "players:\n"
                        + "  "
                        + player
                        + ":\n"
                        + "    done-steps: [ch1/menu, ch1/kasegi, ch1/combat_mode, ch9/bogus]\n"
                        + "    announced-goals: [ch9]\n"
                        + "    all-announced: false\n");
        GuideStore store = new GuideStore(path, LOG);
        try {
            GuideState restored = store.get(player).orElseThrow();
            assertEquals(3, restored.doneCount());
            assertFalse(restored.isDone("ch9/bogus"));
            // 章完了済みなのに announced-goals が欠けた入力でも二重通知しない側へ倒す。
            assertTrue(restored.isGoalAnnounced("ch1"));
            assertFalse(restored.allAnnounced());
        } finally {
            store.close();
        }
    }

    @Test
    void corruptFileIsBackedUpAndStoreStartsEmpty(@TempDir Path tempDir) throws Exception {
        Path corrupt = tempDir.resolve("guide.yml");
        Files.writeString(corrupt, "players:\n  bad: [unclosed");
        GuideStore store = new GuideStore(corrupt, LOG);
        try {
            assertTrue(store.states().isEmpty());
        } finally {
            store.close();
        }
        try (var stream = Files.list(tempDir)) {
            assertTrue(
                    stream.anyMatch(p -> p.getFileName().toString().startsWith("guide.yml.corrupt-")));
        }
    }

    @Test
    void unsupportedSchemaVersionIsBackedUpAndReinitialized(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("guide.yml");
        UUID player = UUID.randomUUID();
        Files.writeString(
                path,
                "schema-version: 99\nplayers:\n  " + player + ":\n    done-steps: [ch1/menu]\n");
        GuideStore store = new GuideStore(path, LOG);
        try {
            assertTrue(store.states().isEmpty());
            assertFalse(store.contains(player));
        } finally {
            store.close();
        }
        try (var stream = Files.list(tempDir)) {
            assertTrue(
                    stream.anyMatch(p -> p.getFileName().toString().startsWith("guide.yml.corrupt-")));
        }
        assertFalse(GuideStore.hasSupportedSchema(99, true));
        assertFalse(GuideStore.hasSupportedSchema(1, false));
        assertTrue(GuideStore.hasSupportedSchema(1, true));
    }

    @Test
    void newerSnapshotWinsAfterConcurrentAsyncSaves(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("guide.yml");
        UUID player = UUID.randomUUID();
        GuideStore store = new GuideStore(path, LOG);
        GuideState state = store.getOrCreate(player);
        for (int i = 0; i < 20; i++) {
            store.saveAsync();
        }
        state.markDone("ch7/pet");
        store.flushSync();
        assertTrue(store.awaitIdle(5_000L));
        store.close();

        GuideStore reloaded = new GuideStore(path, LOG);
        try {
            assertTrue(reloaded.get(player).orElseThrow().isDone("ch7/pet"));
        } finally {
            reloaded.close();
        }
    }
}
