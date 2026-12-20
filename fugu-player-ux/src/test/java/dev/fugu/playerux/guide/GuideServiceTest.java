package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuideServiceTest {

    private static final Logger LOG = Logger.getLogger("GuideServiceTest");

    private static final class Recorder implements GuideService.CriteriaAwarder, GuideService.ChatPort {
        final List<String> awards = Collections.synchronizedList(new ArrayList<>());
        final List<String> chats = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void award(UUID playerId, String advancementKey) {
            awards.add(playerId + ":" + advancementKey);
        }

        @Override
        public void say(UUID playerId, String message) {
            chats.add(playerId + ":" + message);
        }

        List<String> awardsFor(UUID playerId) {
            String prefix = playerId + ":";
            synchronized (awards) {
                return awards.stream().filter(a -> a.startsWith(prefix)).toList();
            }
        }

        List<String> chatsFor(UUID playerId) {
            String prefix = playerId + ":";
            synchronized (chats) {
                return chats.stream().filter(c -> c.startsWith(prefix)).toList();
            }
        }
    }

    private static GuideService inlineService(GuideStore store, boolean enabled, Recorder recorder) {
        return new GuideService(store, enabled, Runnable::run, recorder, recorder, LOG);
    }

    /** saveAsync 完了後に criteria が付与される仕様のため、非同期付与をポーリングで待つ。 */
    private static void awaitCondition(java.util.function.BooleanSupplier condition, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(10L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(message + " (interrupted while waiting)");
                return;
            }
        }
        fail(message);
    }

    @Test
    void unknownDisabledAndNullMarksAreNoOps(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        try {
            GuideService service = inlineService(store, true, recorder);
            UUID player = UUID.randomUUID();
            service.markStep(player, "ch9/nope");
            service.markStep(player, null);
            service.markStep(player, " ");
            service.markStep(null, "ch1/menu");
            assertTrue(recorder.awards.isEmpty());
            assertTrue(recorder.chats.isEmpty());
            assertFalse(store.contains(player));

            GuideService disabled = inlineService(store, false, recorder);
            disabled.markStep(player, "ch1/menu");
            assertTrue(recorder.awards.isEmpty());
            assertFalse(store.contains(player));
        } finally {
            store.close();
        }
    }

    @Test
    void marksStepOnceAwardsCriteriaAndPersists(@TempDir Path tempDir) {
        Path path = tempDir.resolve("guide.yml");
        UUID player = UUID.randomUUID();
        Recorder recorder = new Recorder();
        GuideStore store = new GuideStore(path, LOG);
        GuideService service = inlineService(store, true, recorder);
        service.markStep(player, AdventureGuideSteps.CH1_MENU);
        service.markStep(player, AdventureGuideSteps.CH1_MENU); // 既達成は no-op
        awaitCondition(
                () -> recorder.awardsFor(player).size() == 1, "criteria award after save was not delivered");
        assertEquals(
                List.of(player + ":fugu:guide/ch1/menu"), recorder.awardsFor(player));
        assertTrue(recorder.chatsFor(player).isEmpty());
        assertTrue(service.isDone(player, "ch1/menu"));
        store.flushSync();
        store.close();

        Recorder second = new Recorder();
        GuideStore reloaded = new GuideStore(path, LOG);
        try {
            GuideService reloadedService = inlineService(reloaded, true, second);
            assertTrue(reloadedService.isDone(player, "ch1/menu"));
            assertEquals(1, reloadedService.completedSteps(player));
            // 再読込後の再マークも no-op（永続化された達成は1回だけ記録）。
            reloadedService.markStep(player, AdventureGuideSteps.CH1_MENU);
            assertTrue(second.awards.isEmpty());
        } finally {
            reloaded.close();
        }
    }

    @Test
    void concurrentDuplicateMarksAwardExactlyOnce(@TempDir Path tempDir) throws Exception {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        GuideService service = inlineService(store, true, recorder);
        UUID player = UUID.randomUUID();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(
                        () -> {
                            ready.countDown();
                            try {
                                go.await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            service.markStep(player, AdventureGuideSteps.CH3_FISH);
                            return null;
                        });
            }
            assertTrue(ready.await(10L, TimeUnit.SECONDS));
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15L, TimeUnit.SECONDS));
            awaitCondition(
                    () -> recorder.awardsFor(player).size() == 1, "concurrent award was not delivered");
            assertEquals(
                    List.of(player + ":fugu:guide/ch3/fish"), recorder.awardsFor(player));
        } finally {
            pool.shutdownNow();
            store.close();
        }
    }

    @Test
    void chapterCompletionAwardsGoalAndChatsOnce(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        try {
            GuideService service = inlineService(store, true, recorder);
            UUID player = UUID.randomUUID();
            service.markStep(player, AdventureGuideSteps.CH1_MENU);
            service.markStep(player, AdventureGuideSteps.CH1_KASEGI);
            assertTrue(recorder.chatsFor(player).isEmpty());
            service.markStep(player, AdventureGuideSteps.CH1_COMBAT_MODE);
            awaitCondition(
                    () -> recorder.awardsFor(player).size() == 4 && recorder.chatsFor(player).size() == 1,
                    "chapter goal award/chat was not delivered");
            assertEquals(
                    List.of(
                            player + ":fugu:guide/ch1/menu",
                            player + ":fugu:guide/ch1/kasegi",
                            player + ":fugu:guide/ch1/combat_mode",
                            player + ":fugu:guide/ch1/goal"),
                    recorder.awardsFor(player));
            List<String> chats = recorder.chatsFor(player);
            assertEquals(1, chats.size());
            assertTrue(chats.get(0).contains("[冒険ガイド] 第1章「はじめの一歩」を完了"), chats.get(0));
            assertTrue(service.isGoalDone(player, "ch1"));
            // 再実行しても章完了チャット・ゴールを二重付与しない。
            service.markStep(player, AdventureGuideSteps.CH1_MENU);
            assertEquals(1, recorder.chatsFor(player).size());
            assertEquals(4, recorder.awardsFor(player).size());
        } finally {
            store.close();
        }
    }

    @Test
    void allChaptersCompleteChatsOnce(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        try {
            GuideService service = inlineService(store, true, recorder);
            UUID player = UUID.randomUUID();
            for (String stepId : AdventureGuideSteps.ALL_STEPS) {
                service.markStep(player, stepId);
            }
            awaitCondition(
                    () -> recorder.awardsFor(player).size() == 28 && recorder.chatsFor(player).size() == 8,
                    "all-chapters awards/chats were not delivered");
            // ステップ21 + ゴール7 = 28件の criteria、章チャット7回 + 全章チャット1回。
            assertEquals(28, recorder.awardsFor(player).size());
            List<String> chats = recorder.chatsFor(player);
            assertEquals(8, chats.size(), chats.toString());
            assertEquals(1, chats.stream().filter(c -> c.contains("全7章")).count());
            assertTrue(service.nextStep(player).isEmpty());
            // 既達成ステップの再マークでは何も増えない。
            service.markStep(player, AdventureGuideSteps.CH7_PET);
            assertEquals(28, recorder.awardsFor(player).size());
            assertEquals(8, recorder.chatsFor(player).size());
        } finally {
            store.close();
        }
    }

    @Test
    void syncOnJoinOnlyResyncsSavedCriteriaWithoutRetroactiveScan(@TempDir Path tempDir) {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        try {
            GuideService service = inlineService(store, true, recorder);
            UUID fresh = UUID.randomUUID();
            // 未記録プレイヤー: 既存プラグイン状態の走査（遡及）は一切しない。
            service.syncOnJoin(fresh);
            assertTrue(recorder.awards.isEmpty());
            assertTrue(recorder.chats.isEmpty());
            assertFalse(store.contains(fresh));

            UUID player = UUID.randomUUID();
            service.markStep(player, AdventureGuideSteps.CH2_LOGIN);
            service.markStep(player, AdventureGuideSteps.CH2_DAILY);
            service.markStep(player, AdventureGuideSteps.CH2_ACHIEVEMENTS);
            // 非同期の保存後付与が終わってから記録を清空し、syncOnJoin の付与だけを数える。
            awaitCondition(
                    () -> recorder.awardsFor(player).size() == 4, "pre-join-sync awards were not delivered");
            recorder.awards.clear();
            recorder.chats.clear();
            service.syncOnJoin(player);
            assertEquals(
                    List.of(
                            player + ":fugu:guide/ch2/login",
                            player + ":fugu:guide/ch2/daily",
                            player + ":fugu:guide/ch2/achievements",
                            player + ":fugu:guide/ch2/goal"),
                    recorder.awardsFor(player));
            assertTrue(recorder.chats.isEmpty()); // 参加時再同期でチャットは送らない
            service.syncOnJoin(null);
            assertEquals(4, recorder.awardsFor(player).size()); // null は no-op
        } finally {
            store.close();
        }
    }

    @Test
    void criteriaAwardedOnlyAfterPersistenceCompletes(@TempDir Path tempDir) {
        Path path = tempDir.resolve("guide.yml");
        UUID player = UUID.randomUUID();
        GuideStore store = new GuideStore(path, LOG);
        try {
            // criteria 付与時点で guide.yml に達成ステップが永続化済みかどうかを記録する。
            List<Boolean> persistedAtAward = Collections.synchronizedList(new ArrayList<>());
            GuideService service =
                    new GuideService(
                            store,
                            true,
                            Runnable::run,
                            (playerId, key) -> {
                                boolean persisted;
                                try {
                                    persisted =
                                            Files.exists(path)
                                                    && Files.readString(path).contains("ch1/menu");
                                } catch (IOException ex) {
                                    persisted = false;
                                }
                                persistedAtAward.add(persisted);
                            },
                            (playerId, message) -> {},
                            LOG);
            service.markStep(player, AdventureGuideSteps.CH1_MENU);
            awaitCondition(
                    () -> persistedAtAward.size() == 1, "post-persistence award was not delivered");
            assertEquals(List.of(true), persistedAtAward);
        } finally {
            store.close();
        }
    }

    @Test
    void concurrentChapterCompletionAwardsGoalExactlyOnce(@TempDir Path tempDir) throws Exception {
        GuideStore store = new GuideStore(tempDir.resolve("guide.yml"), LOG);
        Recorder recorder = new Recorder();
        GuideService service = inlineService(store, true, recorder);
        UUID player = UUID.randomUUID();
        List<String> chapterSteps =
                List.of(
                        AdventureGuideSteps.CH2_LOGIN,
                        AdventureGuideSteps.CH2_DAILY,
                        AdventureGuideSteps.CH2_ACHIEVEMENTS);
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(
                        () -> {
                            ready.countDown();
                            try {
                                go.await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            for (String stepId : chapterSteps) {
                                service.markStep(player, stepId);
                            }
                            return null;
                        });
            }
            assertTrue(ready.await(10L, TimeUnit.SECONDS));
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15L, TimeUnit.SECONDS));
            awaitCondition(
                    () -> recorder.awardsFor(player).size() == 4 && recorder.chatsFor(player).size() == 1,
                    "concurrent chapter awards/chats were not delivered");
            List<String> awards = recorder.awardsFor(player);
            assertEquals(1, awards.stream().filter(a -> a.endsWith(":fugu:guide/ch2/goal")).count(), awards.toString());
            for (String stepId : chapterSteps) {
                String key = player + ":fugu:guide/" + stepId;
                assertEquals(1, awards.stream().filter(key::equals).count(), awards.toString());
            }
            assertEquals(1, recorder.chatsFor(player).size());
        } finally {
            pool.shutdownNow();
            store.close();
        }
    }
}
