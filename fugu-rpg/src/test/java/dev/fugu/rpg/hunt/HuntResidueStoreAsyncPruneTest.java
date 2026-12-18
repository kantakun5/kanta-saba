package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-251 パトロール P1-1/P1-2 対応テスト:
 * 冪等キーの剪定（当日＋前日・上限200件）、デバウンス非同期書込と同期flush、
 * 破損退避失敗時の書込中止（P2-4）、精算フック例外時の後始末継続（P1-2）、
 * 配布成功分だけの日次枠消費（P2-2）。
 */
class HuntResidueStoreAsyncPruneTest {
    private static final Logger LOGGER = Logger.getLogger(HuntResidueStoreAsyncPruneTest.class.getName());

    static final class FakeHandle implements HuntResidueStore.TaskHandle {
        private boolean cancelled;

        @Override
        public void cancel() {
            cancelled = true;
        }
    }

    static final class FakeScheduler implements HuntResidueStore.DelayedScheduler {
        private final List<Runnable> tasks = new ArrayList<>();
        private final List<Long> delays = new ArrayList<>();
        private final List<FakeHandle> handles = new ArrayList<>();

        @Override
        public HuntResidueStore.TaskHandle schedule(Runnable task, long delayMillis) {
            tasks.add(task);
            delays.add(delayMillis);
            FakeHandle handle = new FakeHandle();
            handles.add(handle);
            return handle;
        }
    }

    // P1-1: 剪定（当日＋前日のみ）
    @Test
    void awardedPrunedToTodayAndYesterdayOnly(@TempDir Path dir) {
        HuntResidueStore store = new HuntResidueStore(dir.resolve("hunt-residue.yml"), LOGGER);
        UUID player = UUID.randomUUID();
        assertTrue(store.markAwarded(player, "enc-13", "2026-12-13"));
        assertTrue(store.markAwarded(player, "enc-14", "2026-12-14"));
        assertTrue(store.markAwarded(player, "enc-15", "2026-12-15"));
        assertFalse(store.hasAwarded(player, "enc-13"));
        assertTrue(store.hasAwarded(player, "enc-14"));
        assertTrue(store.hasAwarded(player, "enc-15"));

        // ensureDay 経由の日跨ぎでも2日より古い分が消える。
        UUID other = UUID.randomUUID();
        assertTrue(store.markAwarded(other, "enc-old", "2026-12-13"));
        assertEquals(0, store.grantedToday(other, "nikillum", "2026-12-15"));
        assertFalse(store.hasAwarded(other, "enc-old"));
    }

    // P1-1: 上限200件（古い順に削除）
    @Test
    void awardedCappedAt200OldestFirst(@TempDir Path dir) {
        HuntResidueStore store = new HuntResidueStore(dir.resolve("hunt-residue.yml"), LOGGER);
        UUID player = UUID.randomUUID();
        for (int i = 0; i < 205; i++) {
            assertTrue(store.markAwarded(player, String.format("enc-%03d", i), "2026-12-15"));
        }
        assertEquals(HuntResidueStore.MAX_AWARDED_PER_PLAYER, store.awardedCount(player));
        assertFalse(store.hasAwarded(player, "enc-000"));
        assertFalse(store.hasAwarded(player, "enc-004"));
        assertTrue(store.hasAwarded(player, "enc-005"));
        assertTrue(store.hasAwarded(player, "enc-204"));

        // 前日分が上限超過の対象（古い順）になること。
        UUID other = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertTrue(store.markAwarded(other, "prev-" + i, "2026-12-14"));
        }
        for (int i = 0; i < 199; i++) {
            assertTrue(store.markAwarded(other, String.format("cur-%03d", i), "2026-12-15"));
        }
        assertEquals(200, store.awardedCount(other));
        assertFalse(store.hasAwarded(other, "prev-0"));
        assertFalse(store.hasAwarded(other, "prev-1"));
        assertTrue(store.hasAwarded(other, "prev-2"));
        assertTrue(store.hasAwarded(other, "cur-198"));
    }

    // P1-1: 旧形式（平坦リスト）からの移行
    @Test
    void legacyFlatAwardedListIsMigratedToDayBucket(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("hunt-residue.yml");
        UUID player = UUID.randomUUID();
        Files.writeString(
                file,
                "version: 1\n"
                        + "players:\n"
                        + "  \""
                        + player
                        + "\":\n"
                        + "    day: \"2026-12-14\"\n"
                        + "    awarded_encounters:\n"
                        + "      - \"enc-old\"\n");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        assertTrue(store.hasAwarded(player, "enc-old"));
        // 翌日付与で前日バケットとして保持され、2日経過で剪定される。
        assertTrue(store.markAwarded(player, "enc-new", "2026-12-15"));
        assertTrue(store.hasAwarded(player, "enc-old"));
        assertTrue(store.save());
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertTrue(reloaded.hasAwarded(player, "enc-old"));
        assertTrue(reloaded.hasAwarded(player, "enc-new"));
        assertTrue(reloaded.markAwarded(player, "enc-day17", "2026-12-17"));
        assertFalse(reloaded.hasAwarded(player, "enc-old"));
        assertFalse(reloaded.hasAwarded(player, "enc-new"));
    }

    // P1-1: デバウンス（2秒）＋非同期flushで coalesce し、内容一致する
    @Test
    void saveAsyncDebouncesAndWritesLatestSnapshot(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeScheduler scheduler = new FakeScheduler();
        store.setDelayedScheduler(scheduler);
        UUID player = UUID.randomUUID();

        store.addPending(player, "one");
        store.saveAsync();
        store.addPending(player, "two");
        store.saveAsync();

        assertEquals(List.of(2000L, 2000L), scheduler.delays);
        assertEquals(HuntResidueStore.DEBOUNCE_MS, scheduler.delays.get(0));
        assertTrue(scheduler.handles.get(0).cancelled, "前回の予約はキャンセルされる");
        assertFalse(scheduler.handles.get(1).cancelled);
        assertFalse(Files.exists(file), "デバウンス中はまだ書かれない");

        scheduler.tasks.get(1).run();
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertEquals(List.of("one", "two"), reloaded.pendingEncoded(player));

        // キャンセル済みの古いタスクを後から実行しても新しい内容を上書きしない（世代ガード）。
        scheduler.tasks.get(0).run();
        HuntResidueStore again = new HuntResidueStore(file, LOGGER);
        assertEquals(List.of("one", "two"), again.pendingEncoded(player));
    }

    // P1-1: スナップショット不変性＋onDisable flush の取りこぼしなし
    @Test
    void snapshotIsImmutableAndFlushWritesLatest(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeScheduler scheduler = new FakeScheduler();
        store.setDelayedScheduler(scheduler);
        UUID player = UUID.randomUUID();

        store.addPending(player, "snap-1");
        HuntResidueStore.Snapshot snapshot = store.snapshot();
        store.addPending(player, "snap-2");
        assertTrue(store.writeSnapshot(snapshot));
        assertEquals(
                List.of("snap-1"), new HuntResidueStore(file, LOGGER).pendingEncoded(player));

        // 非同期予約が未実行のまま flush（onDisable相当）しても最新が書かれる。
        assertTrue(store.flush());
        assertEquals(
                List.of("snap-1", "snap-2"),
                new HuntResidueStore(file, LOGGER).pendingEncoded(player));

        store.addPending(player, "snap-3");
        store.saveAsync();
        assertTrue(store.flush());
        assertEquals(
                List.of("snap-1", "snap-2", "snap-3"),
                new HuntResidueStore(file, LOGGER).pendingEncoded(player));
        // flush後に残ったタスクを実行しても内容は一致したまま（世代ガード）。
        scheduler.tasks.get(scheduler.tasks.size() - 1).run();
        assertEquals(
                List.of("snap-1", "snap-2", "snap-3"),
                new HuntResidueStore(file, LOGGER).pendingEncoded(player));
    }

    // P2-4: 破損退避に失敗したら元ファイルを保持し書込しない
    @Test
    void corruptBackupFailurePreservesOriginalFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("hunt-residue.yml");
        String original = "players:\n\t- tab-indented-corrupt\n";
        Files.writeString(file, original);
        HuntResidueStore store =
                new HuntResidueStore(
                        file,
                        LOGGER,
                        (source, target) -> {
                            throw new IOException("simulated backup failure");
                        });
        UUID player = UUID.randomUUID();
        assertEquals(List.of(), store.pendingEncoded(player));
        store.addPending(player, "must-not-overwrite");
        assertFalse(store.save());
        assertFalse(store.flush());
        assertEquals(original, Files.readString(file));
        try (var stream = Files.list(dir)) {
            assertTrue(stream.noneMatch(p -> p.getFileName().toString().contains(".corrupt-")));
        }
    }

    // P1-2: フック例外でも呼び出し側の後始末が継続する（精算tail相当のシミュレーション）
    @Test
    void residueHookFailureDoesNotBlockSettleCleanup() {
        AtomicReference<String> active = new AtomicReference<>("enc-1");
        AtomicBoolean gateCleared = new AtomicBoolean(false);
        AtomicBoolean barCleared = new AtomicBoolean(false);
        List<String> errors = new ArrayList<>();

        boolean ok =
                HuntService.runResidueHookSafely(
                        () -> {
                            throw new IllegalStateException("boom");
                        },
                        ex -> errors.add(String.valueOf(ex.getMessage())));
        // settleAndFinish の後始末tail（activeクリア・ゲート解除・BossBar掃除）に相当する継続処理。
        active.set(null);
        gateCleared.set(true);
        barCleared.set(true);

        assertFalse(ok);
        assertEquals(List.of("boom"), errors);
        assertNull(active.get());
        assertTrue(gateCleared.get());
        assertTrue(barCleared.get());

        // 成功時は true で記録側は呼ばれない。
        AtomicBoolean errorCalled = new AtomicBoolean(false);
        boolean ok2 =
                HuntService.runResidueHookSafely(
                        () -> {}, ex -> errorCalled.set(true));
        assertTrue(ok2);
        assertFalse(errorCalled.get());
    }

    // P2-2: 1人の例外で後続参加者の付与が止まらない（プレイヤー単位隔離）
    @Test
    void grantForEligibleIsolatedContinuesAfterOnePlayerFails() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<UUID> granted = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int succeeded =
                HuntResidueService.grantForEligibleIsolated(
                        java.util.Arrays.asList(a, null, b, c),
                        playerId -> {
                            if (playerId.equals(b)) {
                                throw new IllegalStateException("boom-b");
                            }
                            granted.add(playerId);
                        },
                        (playerId, ex) -> {
                            errors.add(playerId + ":" + ex.getMessage());
                            // 記録側が投げても後続参加者を止めない。
                            throw new RuntimeException("logger boom");
                        });
        assertEquals(2, succeeded);
        assertEquals(List.of(a, c), granted);
        assertEquals(List.of(b + ":boom-b"), errors);
    }

    // P2-3: shutdown前段が例外でも flush が必ず実行され、例外は伝播する
    @Test
    void shutdownFlushRunsInFinallyEvenWhenCleanupThrows() {
        List<String> order = new ArrayList<>();
        IllegalStateException thrown =
                org.junit.jupiter.api.Assertions.assertThrows(
                        IllegalStateException.class,
                        () ->
                                HuntService.runShutdownWithFlush(
                                        () -> {
                                            order.add("cleanup");
                                            throw new IllegalStateException("kit shutdown boom");
                                        },
                                        () -> order.add("flush")));
        assertEquals("kit shutdown boom", thrown.getMessage());
        assertEquals(List.of("cleanup", "flush"), order);

        order.clear();
        HuntService.runShutdownWithFlush(
                () -> order.add("cleanup"), () -> order.add("flush"));
        assertEquals(List.of("cleanup", "flush"), order);
    }

    // P2-4: 世代ガード直接検証（新しい書込の後に古いスナップショットを書いても上書きしない）
    @Test
    void staleSnapshotDoesNotOverwriteNewerWrite(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID player = UUID.randomUUID();

        store.addPending(player, "gen-old");
        HuntResidueStore.Snapshot stale = store.snapshot();
        store.addPending(player, "gen-new");
        assertTrue(store.flush());
        assertEquals(
                List.of("gen-old", "gen-new"),
                new HuntResidueStore(file, LOGGER).pendingEncoded(player));

        // 古いスナップショットを後から書いても、ファイルは新しい内容のまま。
        assertTrue(store.writeSnapshot(stale));
        assertEquals(
                List.of("gen-old", "gen-new"),
                new HuntResidueStore(file, LOGGER).pendingEncoded(player));
    }

    // P2-2: 配布成功分だけを数える（生成失敗時は日次枠を消費しない側に倒れる）
    @Test
    void deliverPlannedItemsCountsOnlySuccesses() {
        assertEquals(0, HuntResidueService.deliverPlannedItems(0, i -> true));
        assertEquals(2, HuntResidueService.deliverPlannedItems(2, i -> true));
        assertEquals(0, HuntResidueService.deliverPlannedItems(2, i -> false));
        // 1件目だけ生成失敗 → 成功1件だけが返る（サービス側はこの件数で addGranted する）。
        assertEquals(1, HuntResidueService.deliverPlannedItems(2, i -> i == 1));
        assertEquals(0, HuntResidueService.deliverPlannedItems(2, null));
    }
}
