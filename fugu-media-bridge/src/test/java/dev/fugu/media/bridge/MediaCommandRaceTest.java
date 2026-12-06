package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class MediaCommandRaceTest {
    @Test
    void discordWaitsForInFlightCompleteAndProceedsOnceNoted() throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();
        UUID playerId = UUID.randomUUID();

        CompletableFuture<Boolean> inFlight = new CompletableFuture<>();
        pending.put(assetId, inFlight);

        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<AssetRegistry.Entry> readyEntry = new AtomicReference<>();
        AtomicBoolean failed = new AtomicBoolean(false);

        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                5,
                TimeUnit.SECONDS,
                Runnable::run,
                () -> true,
                entry -> {
                    readyEntry.set(entry);
                    done.countDown();
                },
                () -> {
                    failed.set(true);
                    done.countDown();
                });

        assertFalse(failed.get());
        assertEquals(null, readyEntry.get());

        assets.note(assetId, playerId, "kantatest");
        MediaCommand.completePending(pending, assetId, inFlight, true);

        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertFalse(failed.get());
        assertNotNull(readyEntry.get());
        assertEquals(assetId, readyEntry.get().assetId());
        assertEquals(playerId, readyEntry.get().playerId());
        assertFalse(pending.containsKey(assetId));
    }

    @Test
    void discordReportsMissingWhenInFlightCompleteFails() throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();

        CompletableFuture<Boolean> inFlight = new CompletableFuture<>();
        pending.put(assetId, inFlight);

        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean ready = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);

        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                5,
                TimeUnit.SECONDS,
                Runnable::run,
                () -> true,
                entry -> {
                    ready.set(true);
                    done.countDown();
                },
                () -> {
                    failed.set(true);
                    done.countDown();
                });

        MediaCommand.completePending(pending, assetId, inFlight, false);

        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertFalse(ready.get());
        assertTrue(failed.get());
        assertFalse(pending.containsKey(assetId));
    }

    @Test
    void discordFailsCleanlyOnTimeoutWithoutMutatingPendingFuture() throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();

        CompletableFuture<Boolean> inFlight = new CompletableFuture<>();
        pending.put(assetId, inFlight);

        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean ready = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);

        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                50,
                TimeUnit.MILLISECONDS,
                Runnable::run,
                () -> true,
                entry -> {
                    ready.set(true);
                    done.countDown();
                },
                () -> {
                    failed.set(true);
                    done.countDown();
                });

        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertFalse(ready.get());
        assertTrue(failed.get());
        assertFalse(inFlight.isDone());
    }

    @Test
    void discordFailsImmediatelyWhenNoPendingCompleteExists() {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();

        AtomicBoolean ready = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);

        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                5,
                TimeUnit.SECONDS,
                Runnable::run,
                () -> true,
                entry -> ready.set(true),
                () -> failed.set(true));

        assertFalse(ready.get());
        assertTrue(failed.get());
    }

    @Test
    void discordSkipsCallbacksWhenPlayerGoesOfflineDuringWait() throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();

        CompletableFuture<Boolean> inFlight = new CompletableFuture<>();
        pending.put(assetId, inFlight);

        CountDownLatch mainDispatched = new CountDownLatch(1);
        AtomicBoolean ready = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);

        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                5,
                TimeUnit.SECONDS,
                r -> {
                    r.run();
                    mainDispatched.countDown();
                },
                () -> false,
                entry -> ready.set(true),
                () -> failed.set(true));

        assets.note(assetId, UUID.randomUUID(), "kantatest");
        MediaCommand.completePending(pending, assetId, inFlight, true);

        assertTrue(mainDispatched.await(3, TimeUnit.SECONDS));
        assertFalse(ready.get());
        assertFalse(failed.get());
    }

    @Test
    void failingDuplicateCompleteDoesNotPoisonOwnerFutureAndDiscordStillProceeds()
            throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();
        UUID ownerId = UUID.randomUUID();

        CompletableFuture<Boolean> ownerFuture = new CompletableFuture<>();
        MediaCommand.registerPendingComplete(pending, assetId, ownerFuture);

        // Duplicate concurrent request (e.g., non-owner) overwrites map entry then fails first.
        CompletableFuture<Boolean> nonOwnerFuture = new CompletableFuture<>();
        MediaCommand.registerPendingComplete(pending, assetId, nonOwnerFuture);

        CountDownLatch ownerDiscordDone = new CountDownLatch(1);
        AtomicReference<AssetRegistry.Entry> ownerDiscordReady = new AtomicReference<>();
        AtomicBoolean ownerDiscordFailed = new AtomicBoolean(false);
        MediaCommand.awaitPendingComplete(
                pending,
                assets,
                assetId,
                5,
                TimeUnit.SECONDS,
                Runnable::run,
                () -> true,
                entry -> {
                    ownerDiscordReady.set(entry);
                    ownerDiscordDone.countDown();
                },
                () -> {
                    ownerDiscordFailed.set(true);
                    ownerDiscordDone.countDown();
                });

        // Non-owner duplicate fails: must NOT poison ownerFuture, and if owner already noted
        // the asset before nonOwnerFuture resolves, waiting discord proceeds cleanly.
        assets.note(assetId, ownerId, "kantatest");
        MediaCommand.completePending(pending, assetId, nonOwnerFuture, false);
        assertFalse(ownerFuture.isDone());

        assertTrue(ownerDiscordDone.await(3, TimeUnit.SECONDS));
        assertFalse(ownerDiscordFailed.get());
        assertNotNull(ownerDiscordReady.get());
        assertEquals(ownerId, ownerDiscordReady.get().playerId());

        MediaCommand.completePending(pending, assetId, ownerFuture, true);
        assertTrue(ownerFuture.getNow(false));
    }

    @Test
    void rapidDuplicateDiscordWaitsAreDeduplicatedUntilCompleteResolves() throws Exception {
        ConcurrentHashMap<String, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
        AssetRegistry assets = new AssetRegistry();
        String assetId = UUID.randomUUID().toString();
        UUID playerId = UUID.randomUUID();
        Set<String> activeWaits = ConcurrentHashMap.newKeySet();
        String waitKey = playerId + ":" + assetId;

        CompletableFuture<Boolean> inFlight = new CompletableFuture<>();
        pending.put(assetId, inFlight);

        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger readyCount = new AtomicInteger(0);
        AtomicInteger duplicateCount = new AtomicInteger(0);

        for (int i = 0; i < 3; i++) {
            MediaCommand.awaitPendingComplete(
                    pending,
                    assets,
                    assetId,
                    5,
                    TimeUnit.SECONDS,
                    Runnable::run,
                    () -> true,
                    activeWaits,
                    waitKey,
                    duplicateCount::incrementAndGet,
                    entry -> {
                        readyCount.incrementAndGet();
                        done.countDown();
                    },
                    done::countDown);
        }
        assertEquals(2, duplicateCount.get());
        assertTrue(activeWaits.contains(waitKey));

        assets.note(assetId, playerId, "kantatest");
        MediaCommand.completePending(pending, assetId, inFlight, true);

        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertEquals(1, readyCount.get());
        assertFalse(activeWaits.contains(waitKey));
    }
}
