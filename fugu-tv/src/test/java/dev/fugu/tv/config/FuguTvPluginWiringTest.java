package dev.fugu.tv.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.catalog.TvPublicHistoryStore;
import dev.fugu.tv.hub.TvHubPanelProvider;
import dev.fugu.tv.net.TvSubscriptionManager;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.purchase.TvEquipmentProvider;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * Minimal Stage-2 final-wiring checks for {@code FuguTvPlugin}: the Lane
 * B3-Code getters exist with the expected types, the plugin bytecode carries
 * no direct (slashed internal-name) reference to any verify-package class,
 * and the source uses the reflective verify binding plus the playback
 * manager's normal-restart reset instead of ad-hoc IDLE SQL.
 *
 * <p>Wave 2B additions verify the static wiring surface that can be checked
 * without a Paper classloader (a real {@code FuguTvPlugin} instance cannot be
 * constructed in unit tests): equipment provider registration/unregistration,
 * the FTC1 purchase bridge hand-off to the subscription manager, the real
 * hub panel constructor, the public-history store wiring and the purchase
 * operational gate fed to provider/bridge/hub. Live ServicesManager
 * registration on enable/disable is covered by the static unregister core in
 * {@code FuguTvPluginShutdownTest} plus gate-3 live tests.
 */
class FuguTvPluginWiringTest {

    @Test
    void exposesLaneB3ComponentGetters() throws Exception {
        Class<?> plugin = Class.forName("dev.fugu.tv.FuguTvPlugin", false,
                FuguTvPluginWiringTest.class.getClassLoader());
        assertEquals(TvPlaybackManager.class, plugin.getMethod("playbackManager").getReturnType());
        assertEquals(TvSubscriptionManager.class, plugin.getMethod("subscriptionManager").getReturnType());
        assertEquals(TvCatalogService.class, plugin.getMethod("catalogService").getReturnType());
        assertEquals(TvActorSessionRegistry.class, plugin.getMethod("actorSessionRegistry").getReturnType());
        assertEquals(TvActorSessionRegistry.class, plugin.getMethod("actorRegistry").getReturnType());
        assertNotNull(plugin.getMethod("channelHandler"));
        assertNotNull(plugin.getMethod("tvCommand"));
        assertNotNull(plugin.getMethod("resourcePackBridge"));
    }

    @Test
    void exposesWave2BEquipmentPurchaseAndHistoryGetters() throws Exception {
        Class<?> plugin = Class.forName("dev.fugu.tv.FuguTvPlugin", false,
                FuguTvPluginWiringTest.class.getClassLoader());
        assertEquals(TvEquipmentProvider.class, plugin.getMethod("equipmentProvider").getReturnType());
        assertEquals(boolean.class, plugin.getMethod("equipmentProviderRegistered").getReturnType());
        assertEquals(TvTraderPurchaseBridge.class, plugin.getMethod("traderPurchaseBridge").getReturnType());
        assertEquals(TvPublicHistoryStore.class, plugin.getMethod("publicHistoryStore").getReturnType());
        assertEquals(TvHubPanelProvider.class, plugin.getMethod("hubPanelProvider").getReturnType());
        assertEquals("fugu-tv", TvEquipmentProvider.PROVIDER_ID);
        assertEquals("blocks", TvEquipmentProvider.TRADER_ID);
    }

    @Test
    void bytecodeHasNoDirectVerifyClassReference() throws Exception {
        try (var in = FuguTvPluginWiringTest.class.getResourceAsStream("/dev/fugu/tv/FuguTvPlugin.class")) {
            assertNotNull(in, "FuguTvPlugin.class missing from test classpath");
            String bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            // A direct type reference would store the slashed internal name in the
            // constant pool; the reflective Class.forName dotted strings must not
            // be accompanied by any such entry in the general-JAR class.
            assertFalse(bytes.contains("dev/fugu/tv/verify/"),
                    "FuguTvPlugin bytecode references a verify-package class directly");
        }
    }

    @Test
    void sourceWiringUsesReflectiveBindingAndPlaybackReset() throws Exception {
        Path source = Path.of("src/main/java/dev/fugu/tv/FuguTvPlugin.java");
        if (!Files.isRegularFile(source)) {
            source = Path.of("fugu-tv/src/main/java/dev/fugu/tv/FuguTvPlugin.java");
        }
        assertTrue(Files.isRegularFile(source), "plugin source not reachable from test working dir");
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(text.contains("import dev.fugu.tv.verify."),
                "FuguTvPlugin must not import a verify-package type");
        assertTrue(text.contains("resetActiveForNormalRestart"), "normal-restart IDLE reset must go through playbackManager");
        assertFalse(text.contains("SET play_state='IDLE'"), "ad-hoc IDLE SQL must be replaced by resetActiveForNormalRestart");
        assertTrue(text.contains("setInvalidationSink(playbackManager)"));
        assertTrue(text.contains("setLeaseInvalidator"));
        assertTrue(text.contains("registerChannels()"));
        assertTrue(text.contains("unregisterChannels()"));
        assertTrue(text.contains("tickAutoAdvance"));
        assertTrue(text.contains("setVerifyDelegate"));
        assertTrue(text.contains("Class.forName("), "verify components must be reached reflectively");
        assertTrue(text.contains("bindGate"), "verify extension gate must be bound reflectively");
        // Wave 2B (B-234b-2 §2.2/§2.5/§2.6/§2.7): B-238 provider registration,
        // purchase-bridge hand-off, real hub panel and public-history wiring.
        assertTrue(text.contains("new TvEquipmentProvider("));
        assertTrue(text.contains("register(TraderEquipmentProvider.class, provider, this, ServicePriority.Normal)"));
        assertTrue(text.contains("unregister(TraderEquipmentProvider.class, provider)"));
        assertTrue(text.contains("shutdownEquipmentProviderRegistration()"));
        assertTrue(text.contains("new TvTraderPurchaseBridge("));
        assertTrue(text.contains("economyBridge::adoptedContextIfActive"));
        assertTrue(text.contains("service(TraderEquipmentService.class)"));
        assertTrue(text.contains("service(OperationAuthorizationService.class)"));
        assertTrue(text.contains("subscriptionManager.setTraderPurchaseBridge(traderPurchaseBridge)"));
        assertTrue(text.contains("subscriptionManager.setTraderPurchaseBridge(null)"));
        assertTrue(text.contains("new TvHubPanelProvider("));
        assertFalse(text.contains("new TvHubPanelProvider()"),
                "sealed no-arg hub provider must be replaced by the real-view constructor");
        assertTrue(text.contains("traderBridge::isBlocksUnlockedAsync"));
        assertTrue(text.contains("this::activeTvCount"));
        assertTrue(text.contains(
                "SELECT COUNT(DISTINCT tv_id) FROM tv_installations WHERE owner_uuid=? AND state='ACTIVE'"));
        assertTrue(text.contains("new TvPublicHistoryStore()"));
        assertTrue(text.contains("TvCatalogService.APPROVED_LOCAL_PRESETS"));
        assertFalse(text.contains("new TvCatalogService()"),
                "plugin must use the public-history-aware catalog constructor");
        assertTrue(text.contains("config.publicHistoryRetentionDays()"));
        assertTrue(text.contains("setPublicHistory(publicHistoryStore"));
        assertTrue(text.contains("setPublicHistory(null, null, null)"));
        // Patrol follow-up: operational gate fed to provider, bridge and hub,
        // with every fail-closed condition spelled out in the static core.
        long gateRefs = text.split("this::purchaseOperationalGate", -1).length - 1L;
        assertEquals(3L, gateRefs, "operational gate supplier must feed provider, bridge and hub");
        assertTrue(text.contains("StartupRecoveryPhase.READY_NORMAL"));
        assertTrue(text.contains("LifecycleState.RUNNING"));
        assertTrue(text.contains("!gate.mutationsPaused()"));
        assertTrue(text.contains("!gate.isEmergencyDisableTriggered()"));
        assertTrue(text.contains("DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN"));
        assertTrue(text.contains("mode.isReadOnly()"));
        assertTrue(text.contains("this::verifyHarnessCompiledFailClosed"));
        // Quit cleanup: hub pending state plus ACTIVE-count caches.
        assertTrue(text.contains("setQuitCleanup(this::clearPlayerCachesOnQuit)"));
        assertTrue(text.contains("hubPanelProvider.clearPlayer(playerId)"));
        assertTrue(text.contains("activeTvCountCache.remove(playerId)"));
        assertTrue(text.contains("activeTvCountRefreshInFlight.remove(playerId)"));
        assertTrue(text.contains("subscriptionManager.setQuitCleanup(null)"));
        // Public-history snapshot warm-up on the writer after DB open.
        assertTrue(text.contains("refreshPublicHistoryCacheAsync()"));
        assertTrue(text.contains("store.refreshCache(db, maxEntries)"));
        // Patrol D P0/P1: purchase surfaces must publish only from
        // finishStartup's main-thread READY_NORMAL branch, after the phase
        // update (so the operational gate passes). Publishing during
        // onEnable (BOOTING_LOCKED) would freeze an empty catalog snapshot
        // in the trader registry, and publishing on the READY_READONLY /
        // FAILED_CLOSED exits would leak registered surfaces.
        int finishIdx = text.indexOf("private void finishStartup(");
        assertTrue(finishIdx > 0, "finishStartup must be present");
        int phaseSetIdx = text.indexOf("startupPhase.set(terminal);", finishIdx);
        assertTrue(phaseSetIdx > finishIdx,
                "finishStartup main task must update the startup phase first");
        int readyGateIdx = text.indexOf(
                "terminal == StartupRecoveryPhase.READY_NORMAL && purchaseOperationalGate()", finishIdx);
        assertTrue(readyGateIdx > phaseSetIdx,
                "operational gate must be evaluated after the phase update");
        int registerIdx = text.indexOf("registerEquipmentProvider();", finishIdx);
        int bridgeIdx = text.indexOf(
                "subscriptionManager.setTraderPurchaseBridge(traderPurchaseBridge)", finishIdx);
        int hubIdx = text.indexOf("TvHubPanelBridge.register(this, hubPanelProvider)", finishIdx);
        assertTrue(registerIdx > readyGateIdx,
                "equipment provider must register only in the READY_NORMAL branch");
        assertTrue(bridgeIdx > readyGateIdx,
                "purchase bridge must attach only in the READY_NORMAL branch");
        assertTrue(hubIdx > readyGateIdx,
                "hub panel must register only in the READY_NORMAL branch");
        assertTrue(text.contains("hubPanelProvider != null && hubUnregister == null"),
                "hub registration must stay idempotent");
        int respawnIdx = text.indexOf("furnitureManager.respawnMissing();", finishIdx);
        assertTrue(respawnIdx > hubIdx,
                "publication calls must sit inside the READY_NORMAL branch before the respawn step");
        long registerCalls = text.split("registerEquipmentProvider\\(\\);", -1).length - 1L;
        assertEquals(1L, registerCalls,
                "exactly one equipment-provider registration call site (in finishStartup) must remain");
        // No early publication remains anywhere in onEnable.
        int onEnableStart = text.indexOf("public void onEnable()");
        int onEnableEnd = text.indexOf("private TvEconomyBridge.Services coreServices()");
        assertTrue(onEnableStart > 0 && onEnableEnd > onEnableStart);
        String onEnableText = text.substring(onEnableStart, onEnableEnd);
        assertFalse(onEnableText.contains("registerEquipmentProvider();"),
                "onEnable must not register the equipment provider early");
        assertFalse(onEnableText.contains("subscriptionManager.setTraderPurchaseBridge(traderPurchaseBridge)"),
                "onEnable must not attach the purchase bridge early");
        assertFalse(onEnableText.contains("TvHubPanelBridge.register(this, hubPanelProvider)"),
                "onEnable must not register the hub panel early");
        // The internal public-history warm-up stays after the DB opens.
        int dbOpenIdx = text.indexOf("TvDatabase.openRw(dbFile");
        assertTrue(dbOpenIdx > 0, "DB open site must be present");
        assertTrue(text.indexOf("\n        refreshPublicHistoryCacheAsync();") > dbOpenIdx,
                "public-history warm-up must run only after DB open");
    }

    @Test
    void hubProviderUsesRealViewConstructorAndIsNotSealed() {
        var config = TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true)
                .build();
        // Same constructor shape FuguTvPlugin uses (operational gate third,
        // async unlock check fifth); null bridge fails closed only for quote
        // actions, the inspect view itself stays real.
        var provider = new TvHubPanelProvider(() -> config, () -> false, () -> true, null,
                id -> CompletableFuture.completedFuture(true), id -> 2);
        var view = provider.inspect(
                HubPanelRequest.inspect(UUID.randomUUID(), "Tester", TvHubPanelProvider.ENTRY_ID)).join();
        assertEquals("OPEN", view.statusBadge());
        assertEquals("2/3", view.metrics().get(0).value());
        assertEquals(3, view.sections().get(0).rows().size());
        assertFalse(view.notice().contains("封止"), "Wave 2B hub view must not show the sealed notice");
        // Quit cleanup entry point: drops pending state, null-safe.
        provider.clearPlayer(null);
        provider.clearPlayer(UUID.randomUUID());
    }

    @Test
    void subscriptionManagerAcceptsAndClearsTraderPurchaseBridge() throws Exception {
        var subs = new TvSubscriptionManager(null, new TvActorSessionRegistry(), null,
                (player, channel, payload) -> {}, uuid -> null, (uuid, message) -> {},
                System::currentTimeMillis, Runnable::run);
        var ctx = new ControlContext(new DeploymentId("dep-wiring"), 1L);
        var bridge = new TvTraderPurchaseBridge(() -> null, () -> false, () -> true,
                () -> Optional.of(ctx), () -> null, () -> null, System::currentTimeMillis);
        Field field = TvSubscriptionManager.class.getDeclaredField("traderPurchaseBridge");
        field.setAccessible(true);
        assertNull(field.get(subs));
        subs.setTraderPurchaseBridge(bridge);
        assertSame(bridge, field.get(subs));
        subs.setTraderPurchaseBridge(null);
        assertNull(field.get(subs), "shutdown detaches the bridge so S3 falls back to the sealed reply");
    }

    @Test
    void subscriptionManagerQuitCleanupRunsOnQuit() {
        var subs = new TvSubscriptionManager(null, new TvActorSessionRegistry(), null,
                (player, channel, payload) -> {}, uuid -> null, (uuid, message) -> {},
                System::currentTimeMillis, Runnable::run);
        List<UUID> cleaned = new ArrayList<>();
        subs.setQuitCleanup(cleaned::add);
        UUID player = UUID.randomUUID();
        assertTrue(subs.onQuit(player));
        assertEquals(List.of(player), cleaned);
        assertFalse(subs.onQuit(null));
        assertEquals(List.of(player), cleaned, "null quit must not invoke the cleanup hook");
        // Null resets to a no-op (the plugin's shutdown detach path).
        subs.setQuitCleanup(null);
        assertTrue(subs.onQuit(player));
        assertEquals(List.of(player), cleaned);
    }

    @Test
    void catalogServiceWiresPublicHistoryStoreCacheOnly() {
        var catalog = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS,
                new TvPublicHistoryStore(), () -> false, () -> 50, () -> 30, System::currentTimeMillis);
        // History disabled: preset-only shelf, exactly as pre-2B.
        assertEquals(1, catalog.homeViews("").size());
        assertEquals(TvCatalogService.APPROVED_LOCAL_PRESETS.size(), catalog.approvedPresets().size());
        // Enabled but the writer-side snapshot was never warmed: still
        // preset-only (the catalog never reads the DB on the calling thread).
        var warm = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS,
                new TvPublicHistoryStore(), () -> true, () -> 50, () -> 30, System::currentTimeMillis);
        assertEquals(1, warm.homeViews("").size());
    }

    @Test
    void playbackManagerExposesPublicHistoryWiringPoint() throws Exception {
        var method = TvPlaybackManager.class.getMethod("setPublicHistory",
                TvPublicHistoryStore.class, java.util.function.Supplier.class,
                java.util.function.BooleanSupplier.class);
        assertNotNull(method);
        assertEquals(void.class, method.getReturnType());
    }
}
