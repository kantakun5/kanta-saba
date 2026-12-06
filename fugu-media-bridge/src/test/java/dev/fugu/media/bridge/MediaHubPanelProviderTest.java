package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MediaHubPanelProviderTest {
    @Test
    void formatsUpAndPublicDeliveryWithoutSecrets() {
        AssetRegistry registry = new AssetRegistry();
        registry.note("11111111-1111-1111-1111-111111111111", UUID.randomUUID(), "Alice");
        MediaHubPanelProvider provider =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(Optional.of("UP")),
                        registry::size,
                        "https://media.example.com:8443",
                        "https://media.example.com:8443",
                        id -> MediaHubPanelProvider.Access.ALLOWED);
        assertEquals(Set.of("media_status", "op_media"), provider.supportedEntryIds());

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Alice", "media_status")).join();
        assertEquals("UP", view.statusBadge());
        assertEquals(HubPanelView.TONE_OK, view.statusTone());
        assertEquals("Gateway状態", view.metrics().get(0).label());
        assertEquals("UP", view.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(0).tone());
        assertEquals("1件", view.metrics().get(1).value());
        assertEquals("公開中", view.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(2).tone());
        assertEquals("recheck", view.actions().get(0).id());
        assertTrue(
                view.sections().get(0).rows().stream()
                        .anyMatch(r -> r.label().equals("公開Gateway URL") && r.value().equals("https://media.example.com:8443")));
    }

    @Test
    void formatsDownAndBadBodyAndRecheckAction() {
        AtomicReference<Optional<String>> health = new AtomicReference<>(Optional.empty());
        MediaHubPanelProvider provider =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(health.get()),
                        () -> 0,
                        "http://127.0.0.1:8787",
                        "http://127.0.0.1:8787",
                        id -> MediaHubPanelProvider.Access.ALLOWED);

        UUID playerId = UUID.randomUUID();
        HubPanelView down =
                provider.inspect(HubPanelRequest.inspect(playerId, "Bob", "media_status")).join();
        assertEquals("DOWN", down.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_DANGER, down.metrics().get(0).tone());
        assertEquals("ローカル限定", down.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, down.metrics().get(2).tone());

        health.set(Optional.of("BAD_BODY"));
        HubPanelView bad =
                provider.inspect(HubPanelRequest.inspect(playerId, "Bob", "media_status")).join();
        assertEquals("BAD_BODY", bad.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_DANGER, bad.metrics().get(0).tone());

        health.set(Optional.of("UP"));
        HubPanelView rechecked =
                provider.act(HubPanelRequest.action(playerId, "Bob", "media_status", "recheck")).join();
        assertEquals("UP", rechecked.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, rechecked.noticeTone());
        assertTrue(rechecked.notice().contains("UP"));
    }

    @Test
    void deniesUnauthorizedPlayerAndStripsUserinfoUrl() {
        MediaHubPanelProvider provider =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(Optional.of("UP")),
                        () -> 2,
                        "https://secret:token@media.example.com",
                        "",
                        id -> MediaHubPanelProvider.Access.ALLOWED);
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "C", "media_status")).join();
        assertFalse(
                view.sections().get(0).rows().stream()
                        .anyMatch(r -> r.value().contains("secret") || r.value().contains("token")));

        MediaHubPanelProvider denied =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(Optional.of("UP")),
                        () -> 0,
                        "https://media.example.com",
                        "https://media.example.com",
                        id -> MediaHubPanelProvider.Access.DENIED);
        HubPanelView deniedView =
                denied.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "C", "media_status")).join();
        assertEquals("権限なし", deniedView.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, deniedView.statusTone());
    }

    @Test
    void recentAssetsAreClickableAndShowOpMediaConfirmation() {
        AssetRegistry registry = new AssetRegistry();
        String assetId = "11111111-1111-1111-1111-111111111111";
        registry.note(assetId, UUID.randomUUID(), "Alice");
        AtomicReference<String> shownId = new AtomicReference<>();
        MediaHubPanelProvider provider =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(Optional.of("UP")),
                        registry::size,
                        "https://media.example.com",
                        "https://media.example.com",
                        id -> MediaHubPanelProvider.Access.ALLOWED,
                        registry,
                        (playerId, id) -> shownId.set(id));

        UUID caller = UUID.randomUUID();
        HubPanelView statusView =
                provider.inspect(HubPanelRequest.inspect(caller, "Bob", "media_status")).join();
        assertEquals(2, statusView.sections().size());
        assertEquals("show_asset_0", statusView.sections().get(1).rows().get(0).actionId());

        HubPanelView afterClick =
                provider.act(HubPanelRequest.action(caller, "Bob", "media_status", "show_asset_0")).join();
        assertEquals(assetId, shownId.get());
        assertEquals(HubPanelView.TONE_OK, afterClick.noticeTone());

        HubPanelView opView =
                provider.inspect(HubPanelRequest.inspect(caller, "Bob", "op_media")).join();
        assertEquals("op_media", opView.entryId());
        assertTrue(opView.title().contains("OP専用"));
        assertEquals(MediaHubPanelProvider.ACTION_REQ_SESSION, opView.actions().get(1).id());

        HubPanelView confirmView =
                provider.act(HubPanelRequest.action(caller, "Bob", "op_media", "req_session")).join();
        assertEquals(MediaHubPanelProvider.ACTION_CONFIRM_SESSION, confirmView.actions().get(0).id());
        assertEquals(MediaHubPanelProvider.ACTION_CANCEL_OP, confirmView.actions().get(1).id());

        HubPanelView opDenied = MediaHubPanelProvider.opPermissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, opDenied.statusTone());
    }

    @Test
    void inspectActAndAsyncSessionIssuanceRunAllPermissionChecksOnMainThread(@TempDir Path tempDir)
            throws Exception {
        ExecutorService mainExecutor =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "test-media-main"));
        ExecutorService asyncExecutor =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "test-media-async"));
        try {
            AtomicReference<Thread> mainThread = new AtomicReference<>();
            mainExecutor.submit(() -> mainThread.set(Thread.currentThread())).get(5, TimeUnit.SECONDS);

            AssetRegistry registry = new AssetRegistry();
            String assetId = "11111111-1111-1111-1111-111111111111";
            registry.note(assetId, UUID.randomUUID(), "Alice");

            List<String> offMainCalls = new CopyOnWriteArrayList<>();
            AtomicInteger mainRunnerCalls = new AtomicInteger();
            AtomicInteger accessChecks = new AtomicInteger();
            AtomicInteger opAccessChecks = new AtomicInteger();
            AtomicInteger sessionPermChecks = new AtomicInteger();
            AtomicReference<String> shownAsset = new AtomicReference<>();
            CountDownLatch tokenRelease = new CountDownLatch(1);

            MediaHubPanelProvider provider =
                    new MediaHubPanelProvider(
                            () -> CompletableFuture.supplyAsync(() -> Optional.of("UP"), asyncExecutor),
                            registry::size,
                            "https://media.example.com",
                            "https://media.example.com",
                            id -> {
                                if (Thread.currentThread() != mainThread.get()) {
                                    offMainCalls.add("accessCheck:" + Thread.currentThread().getName());
                                } else {
                                    accessChecks.incrementAndGet();
                                }
                                return MediaHubPanelProvider.Access.ALLOWED;
                            },
                            id -> {
                                if (Thread.currentThread() != mainThread.get()) {
                                    offMainCalls.add("opAccessCheck:" + Thread.currentThread().getName());
                                } else {
                                    opAccessChecks.incrementAndGet();
                                }
                                return MediaHubPanelProvider.Access.ALLOWED;
                            },
                            id -> {
                                if (Thread.currentThread() != mainThread.get()) {
                                    offMainCalls.add("sessionPermCheck:" + Thread.currentThread().getName());
                                } else {
                                    sessionPermChecks.incrementAndGet();
                                }
                                return true;
                            },
                            registry,
                            (playerId, id) -> {
                                if (Thread.currentThread() != mainThread.get()) {
                                    offMainCalls.add("previewOpener:" + Thread.currentThread().getName());
                                }
                                shownAsset.set(id);
                            },
                            sub -> {
                                CompletableFuture<Optional<String>> tokenFuture = new CompletableFuture<>();
                                asyncExecutor.execute(
                                        () -> {
                                            try {
                                                tokenRelease.await(5, TimeUnit.SECONDS);
                                            } catch (InterruptedException ignored) {
                                            }
                                            tokenFuture.complete(Optional.of("tok-xyz"));
                                        });
                                return tokenFuture;
                            },
                            tempDir,
                            "http://127.0.0.1:8787",
                            () -> Thread.currentThread() == mainThread.get(),
                            task -> {
                                mainRunnerCalls.incrementAndGet();
                                mainExecutor.execute(task);
                            });

            UUID adminId = UUID.randomUUID();
            HubPanelView statusView =
                    provider.inspect(HubPanelRequest.inspect(adminId, "Admin", "media_status"))
                            .get(5, TimeUnit.SECONDS);
            assertEquals("UP", statusView.statusBadge());
            assertTrue(accessChecks.get() >= 1);
            assertTrue(mainRunnerCalls.get() >= 1);

            HubPanelView previewView =
                    provider.act(HubPanelRequest.action(adminId, "Admin", "media_status", "show_asset_0"))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(HubPanelView.TONE_OK, previewView.noticeTone());
            assertEquals(assetId, shownAsset.get());

            provider.inspect(HubPanelRequest.inspect(adminId, "Admin", "op_media"))
                    .get(5, TimeUnit.SECONDS);
            provider.act(HubPanelRequest.action(adminId, "Admin", "op_media", "req_session"))
                    .get(5, TimeUnit.SECONDS);

            int runnerBeforeConfirm = mainRunnerCalls.get();
            int opAccessBeforeConfirm = opAccessChecks.get();
            int sessionPermBeforeConfirm = sessionPermChecks.get();
            CompletableFuture<HubPanelView> confirmFuture =
                    provider.act(HubPanelRequest.action(adminId, "Admin", "op_media", "confirm_session"));
            mainExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            tokenRelease.countDown();
            HubPanelView confirmed = confirmFuture.get(5, TimeUnit.SECONDS);
            assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());
            assertTrue(confirmed.notice().contains("アップロードセッションを発行しました"));
            assertTrue(
                    mainRunnerCalls.get() >= runnerBeforeConfirm + 2,
                    "confirm_session entry and post-issueTokenAsync fetchAndRenderOp must hop via mainRunner");
            assertTrue(opAccessChecks.get() >= opAccessBeforeConfirm + 2);
            assertTrue(sessionPermChecks.get() >= sessionPermBeforeConfirm + 2);
            assertEquals(List.of(), offMainCalls, "All access/perm checks must run on main thread");
        } finally {
            mainExecutor.shutdownNow();
            asyncExecutor.shutdownNow();
        }
    }

    @Test
    void runOnMainFutureFailureNeverHangsInspectOrAct() throws Exception {
        MediaHubPanelProvider schedulerThrows =
                new MediaHubPanelProvider(
                        () -> CompletableFuture.completedFuture(Optional.of("UP")),
                        () -> 0,
                        "https://media.example.com",
                        "https://media.example.com",
                        id -> MediaHubPanelProvider.Access.ALLOWED,
                        id -> MediaHubPanelProvider.Access.ALLOWED,
                        id -> true,
                        null,
                        null,
                        null,
                        null,
                        "",
                        () -> false,
                        task -> {
                            throw new IllegalStateException("Plugin disabled");
                        });

        UUID playerId = UUID.randomUUID();
        HubPanelView inspectErr =
                schedulerThrows.inspect(HubPanelRequest.inspect(playerId, "Bob", "op_media"))
                        .get(2, TimeUnit.SECONDS);
        assertEquals("エラー", inspectErr.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, inspectErr.statusTone());

        HubPanelView actErr =
                schedulerThrows.act(HubPanelRequest.action(playerId, "Bob", "media_status", "recheck"))
                        .get(2, TimeUnit.SECONDS);
        assertEquals("エラー", actErr.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, actErr.statusTone());
    }
}
