package dev.fugu.discord.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.chat.DiscordEmojiWireCodec;
import dev.fugu.discord.hub.chat.EmojiCatalog;
import dev.fugu.discord.hub.chat.LinkedChatFormatter;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordLinkGate;
import dev.fugu.discord.hub.link.RequiredLinkJoinListener;
import dev.fugu.discord.hub.summary.AbsenceTracker;
import dev.fugu.discord.hub.summary.ChatLog;
import dev.fugu.discord.hub.summary.LifeLog;
import dev.fugu.discord.hub.summary.SummarySent;
import com.destroystokyo.paper.profile.PlayerProfile;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HubWave1IntegrationTest {
    @TempDir Path temp;

    @Test
    void pluginMapChatSnapshotsAndServicesAreVolatile() throws Exception {
        // The async web-chat RPC path reads these fields from non-main threads; the guild
        // supplier must read the volatile snapshot field (this.identityGuildId), never a
        // startup-local capture.
        for (String fieldName :
                List.of(
                        "identityGuildId",
                        "mapChatMutedUuids",
                        "mapChatMutedDiscordIds",
                        "identityLookupService",
                        "emojiBridge",
                        "mapChatBridge")) {
            var field = FuguDiscordHubPlugin.class.getDeclaredField(fieldName);
            assertTrue(
                    java.lang.reflect.Modifier.isVolatile(field.getModifiers()),
                    fieldName + " must be volatile");
        }
    }

    @Test
    void companionChatSoundNoticeEncodesAndDecodes() {
        byte[] encoded = FuguDiscordHubPlugin.encodeCompanionChatSoundNotice();
        NoticeS2C decoded = NoticeS2C.decode(encoded);
        assertEquals("chat_sound", decoded.noticeType());
        assertEquals("chat", decoded.message());
        assertEquals("", decoded.currencyIdOrEmpty());
        assertTrue(decoded.deltaMinor().isEmpty());
    }

    @Test
    void injectedDiscordComponentRendersEmojisAndHidesSnowflakeSender() {
        EmojiCatalog catalog = new EmojiCatalog();
        String blobId = "123456789012345678";
        FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "blobcat", blobId, false);

        Component rendered =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "EmojiBot", "<:" + "blobcat:" + blobId + "> :x: hello", catalog);
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("EmojiBot: :blobcat: \u274C hello", plain);

        TextComponent emojiComp =
                findByInsertion(rendered, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + blobId + ":blobcat");
        assertNotNull(emojiComp);
        assertEquals(":blobcat:", emojiComp.content());
        assertNotNull(emojiComp.hoverEvent());

        Component snowflakeSender =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "606298990576664596", "hi :x:", catalog);
        String safePlain = PlainTextComponentSerializer.plainText().serialize(snowflakeSender);
        assertEquals("Discord: hi \u274C", safePlain);
        assertFalse(safePlain.contains("606298990576664596"));
    }

    @Test
    void injectedDiscordComponentResolvesDuplicateNameAndNormalizesSnowflakeInOnePass() {
        EmojiCatalog catalog = new EmojiCatalog();
        String id1 = "111111111111111111";
        String id2 = "222222222222222222";
        catalog.replace(
                java.util.List.of(
                        new EmojiCatalog.Entry("blob", id1, false),
                        new EmojiCatalog.Entry("blob", id2, false)));

        Component rendered =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "606298990576664596",
                        "<:blob:" + id2 + "> :x: \uD83D\uDC4D\uD83C\uDFFB",
                        catalog);
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("Discord: :blob_2: \u274C :thumbsup:", plain);

        TextComponent emojiComp =
                findByInsertion(rendered, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + id2 + ":blob_2");
        assertNotNull(emojiComp);
        assertEquals(":blob_2:", emojiComp.content());
        assertNotNull(emojiComp.hoverEvent());
    }

    @Test
    void requiredLinkJoinListenerUsesJapaneseLinkKickMessage() {
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        DiscordLinkGate gate = new DiscordLinkGate(true, source);
        RequiredLinkJoinListener listener =
                new RequiredLinkJoinListener(Logger.getLogger("prelogin-test"), gate);

        UUID unlinked = UUID.randomUUID();
        AsyncPlayerPreLoginEvent denied =
                new AsyncPlayerPreLoginEvent(
                        "TestBot",
                        InetAddress.getLoopbackAddress(),
                        InetAddress.getLoopbackAddress(),
                        unlinked,
                        false,
                        profileProxy("TestBot", unlinked));
        listener.onPreLogin(denied);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, denied.getLoginResult());
        assertEquals(
                HubTexts.LINK_KICK,
                PlainTextComponentSerializer.plainText().serialize(denied.kickMessage()));

        UUID linked = UUID.randomUUID();
        source.put(linked, "123456789012345678");
        AsyncPlayerPreLoginEvent allowed =
                new AsyncPlayerPreLoginEvent(
                        "TestBot2",
                        InetAddress.getLoopbackAddress(),
                        InetAddress.getLoopbackAddress(),
                        linked,
                        false,
                        profileProxy("TestBot2", linked));
        listener.onPreLogin(allowed);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, allowed.getLoginResult());
    }

    private static PlayerProfile profileProxy(String name, UUID id) {
        return (PlayerProfile)
                Proxy.newProxyInstance(
                        PlayerProfile.class.getClassLoader(),
                        new Class<?>[] {PlayerProfile.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getId" -> id;
                                    case "getName" -> name;
                                    default -> null;
                                });
    }

    @Test
    void clampEmojiLimitsEnforcesSpecBounds() {
        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFps(0));
        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFps(-5));
        assertEquals(10, FuguDiscordHubPlugin.clampEmojiMaxFps(10));
        assertEquals(15, FuguDiscordHubPlugin.clampEmojiMaxFps(15));
        assertEquals(15, FuguDiscordHubPlugin.clampEmojiMaxFps(60));

        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFrames(0));
        assertEquals(16, FuguDiscordHubPlugin.clampEmojiMaxFrames(16));
        assertEquals(32, FuguDiscordHubPlugin.clampEmojiMaxFrames(32));
        assertEquals(32, FuguDiscordHubPlugin.clampEmojiMaxFrames(128));
    }

    @Test
    void injectEmojiValidatesUpdatesCatalogVersionAndRoundTripsWireCodec() {
        EmojiCatalog catalog = new EmojiCatalog();
        assertEquals(-1, FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "a", "123456789012345678", false));
        assertEquals(-1, FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "ok_name", "123", false));
        assertTrue(catalog.all().isEmpty());

        String initialVersion = catalog.catalogVersion();
        int count1 =
                FuguDiscordHubPlugin.injectEmojiIntoCatalog(
                        catalog, "fugutest", "123456789012345678", false);
        assertEquals(1, count1);
        String v1 = catalog.catalogVersion();
        assertNotEquals(initialVersion, v1);

        // Updating the same ID replaces in place rather than duplicating.
        int count2 =
                FuguDiscordHubPlugin.injectEmojiIntoCatalog(
                        catalog, "fugutest", "123456789012345678", true);
        assertEquals(1, count2);
        assertNotEquals(v1, catalog.catalogVersion());

        DiscordEmojiWireCodec.CatalogPayload payload =
                DiscordEmojiWireCodec.buildPayload(catalog, Set.of(), false, true, 15, 32);
        DiscordEmojiWireCodec.CatalogPayload decoded =
                DiscordEmojiWireCodec.decode(DiscordEmojiWireCodec.encode(payload));
        assertEquals(1, decoded.emojis().size());
        assertEquals("fugutest", decoded.emojis().get(0).alias());
        assertTrue(decoded.emojis().get(0).animated());
        assertTrue(decoded.animatedDefault());
        assertEquals(15, decoded.maxFps());
        assertEquals(32, decoded.maxFrames());
    }

    @Test
    void resolveDiscordUsernamePrefersConfigAndRejectsSnowflakes() {
        UUID playerId = UUID.randomUUID();
        String snowflake = "606298990576664596";
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        source.put(playerId, snowflake);

        Map<String, String> overrides =
                Map.of(
                        "discord-usernames." + playerId, "override_name",
                        "discord-usernames." + snowflake, "by_snowflake");
        assertEquals(
                Optional.of("override_name"),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, overrides::get, id -> Optional.of("jda_user")));

        // Config override containing a snowflake must be ignored in favor of JDA lookup.
        Map<String, String> badOverride = Map.of("discord-usernames." + playerId, snowflake);
        assertEquals(
                Optional.of("jda_user"),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, badOverride::get, id -> Optional.of("jda_user")));

        // JDA returning a snowflake must also be rejected.
        assertEquals(
                Optional.empty(),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, k -> null, id -> Optional.of(snowflake)));
    }

    @Test
    void asyncSummaryLogsAndChatSoundPersistOnFlushAndClose() throws Exception {
        Logger logger = Logger.getLogger("wave1-integration-test");
        UUID playerId = UUID.randomUUID();
        long now = System.currentTimeMillis();

        Path chatPath = temp.resolve("chat-log.tsv");
        Path lifePath = temp.resolve("life-log.tsv");
        Path quitPath = temp.resolve("last-quit.tsv");
        Path sentPath = temp.resolve("summary-sent.tsv");
        Path soundPath = temp.resolve("chatsound-prefs.tsv");

        ChatLog chatLog = new ChatLog(chatPath, 24, 65536, logger, true);
        LifeLog lifeLog = new LifeLog(lifePath, 24, 65536, Set.of(LifeKind.ACHIEVEMENT), logger, true);
        AbsenceTracker absence = new AbsenceTracker(quitPath, logger, true);
        SummarySent sent = new SummarySent(sentPath, logger, true);
        ChatSoundService sound = new ChatSoundService(500L, soundPath, logger);

        chatLog.append("mc", "fugubot1", "hello wave1", now);
        lifeLog.record(playerId, LifeKind.ACHIEVEMENT, "diamond", now);
        absence.markQuit(playerId, now);
        sent.mark(playerId, now);
        assertFalse(sound.toggle(playerId));

        chatLog.flushSync();
        chatLog.close();
        lifeLog.flushSync();
        lifeLog.close();
        absence.flushSync();
        absence.close();
        sent.flushSync();
        sent.close();
        sound.close();

        assertTrue(Files.isRegularFile(chatPath));
        assertTrue(Files.readString(chatPath).contains("hello wave1"));
        assertTrue(Files.isRegularFile(lifePath));
        assertTrue(Files.isRegularFile(quitPath));
        assertTrue(Files.isRegularFile(sentPath));
        assertTrue(Files.isRegularFile(soundPath));

        ChatSoundService reloaded = new ChatSoundService(500L, soundPath, logger);
        reloaded.load();
        assertFalse(reloaded.isEnabled(playerId));
        reloaded.close();
    }

    @Test
    void mediaGatewayEmojiCatalogSyncHandlesMissingPluginAndForwardsSnapshot() throws Exception {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                java.util.List.of(
                        new EmojiCatalog.Entry("blob", "123456789012345678", false),
                        new EmojiCatalog.Entry("dance", "234567890123456789", true)));
        FuguDiscordHubPlugin.GatewayEmojiSnapshot snapshot =
                FuguDiscordHubPlugin.snapshotEmojiCatalogForGateway(catalog);
        assertEquals(catalog.catalogVersion(), snapshot.version());
        assertEquals(
                Map.of("123456789012345678", false, "234567890123456789", true),
                snapshot.idToAnimated());

        assertFalse(
                FuguDiscordHubPlugin.invokeMediaBridgeEmojiSync(
                                null, snapshot.version(), snapshot.idToAnimated())
                        .get(2, TimeUnit.SECONDS));
        assertFalse(
                FuguDiscordHubPlugin.invokeMediaBridgeEmojiSync(
                                new Object(), snapshot.version(), snapshot.idToAnimated())
                        .get(2, TimeUnit.SECONDS));

        Object throwingBridge =
                new Object() {
                    @SuppressWarnings("unused")
                    public CompletableFuture<Boolean> syncEmojiCatalog(
                            String version, Map<String, Boolean> map) {
                        throw new IllegalStateException("boom");
                    }
                };
        assertFalse(
                FuguDiscordHubPlugin.invokeMediaBridgeEmojiSync(
                                throwingBridge, snapshot.version(), snapshot.idToAnimated())
                        .get(2, TimeUnit.SECONDS));

        AtomicReference<String> seenVersion = new AtomicReference<>();
        AtomicReference<Map<String, Boolean>> seenMap = new AtomicReference<>();
        Object workingBridge =
                new Object() {
                    @SuppressWarnings("unused")
                    public CompletableFuture<Boolean> syncEmojiCatalog(
                            String version, Map<String, Boolean> map) {
                        seenVersion.set(version);
                        seenMap.set(map);
                        return CompletableFuture.completedFuture(true);
                    }
                };
        assertTrue(
                FuguDiscordHubPlugin.invokeMediaBridgeEmojiSync(
                                workingBridge, snapshot.version(), snapshot.idToAnimated())
                        .get(2, TimeUnit.SECONDS));
        assertEquals(snapshot.version(), seenVersion.get());
        assertEquals(snapshot.idToAnimated(), seenMap.get());
    }

    @Test
    void gatewayEmojiSyncRetriesOnFailureUnchangedRefreshAndHeartbeat() throws Exception {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                java.util.List.of(
                        new EmojiCatalog.Entry("blob", "123456789012345678", false)));
        FuguDiscordHubPlugin.GatewayEmojiSnapshot snapshot =
                FuguDiscordHubPlugin.snapshotEmojiCatalogForGateway(catalog);

        AtomicReference<String> lastSyncedVersion = new AtomicReference<>("");
        AtomicLong lastSuccessMs = new AtomicLong(0L);
        AtomicLong clock = new AtomicLong(10_000L);

        // (a) Initial sync returning false leaves lastSyncedVersion unchanged so next cycle retries.
        Object failingBridge =
                new Object() {
                    @SuppressWarnings("unused")
                    public CompletableFuture<Boolean> syncEmojiCatalog(
                            String version, Map<String, Boolean> map) {
                        return CompletableFuture.completedFuture(false);
                    }
                };
        assertFalse(
                FuguDiscordHubPlugin.runGatewaySyncAttempt(
                                failingBridge,
                                snapshot,
                                (v, ts) -> {
                                    lastSyncedVersion.set(v);
                                    lastSuccessMs.set(ts);
                                },
                                clock::get)
                        .get(2, TimeUnit.SECONDS));
        assertEquals("", lastSyncedVersion.get());
        assertEquals(0L, lastSuccessMs.get());
        assertTrue(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        true,
                        snapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        clock.get()));

        // (b) changed == false with non-empty catalog still triggers sync; empty unchanged skips.
        assertTrue(FuguDiscordHubPlugin.shouldSyncAfterRefresh(false, true));
        assertTrue(FuguDiscordHubPlugin.shouldSyncAfterRefresh(true, false));
        assertFalse(FuguDiscordHubPlugin.shouldSyncAfterRefresh(false, false));

        // Successful sync marks version and timestamp.
        Object okBridge =
                new Object() {
                    @SuppressWarnings("unused")
                    public CompletableFuture<Boolean> syncEmojiCatalog(
                            String version, Map<String, Boolean> map) {
                        return CompletableFuture.completedFuture(true);
                    }
                };
        assertTrue(
                FuguDiscordHubPlugin.runGatewaySyncAttempt(
                                okBridge,
                                snapshot,
                                (v, ts) -> {
                                    lastSyncedVersion.set(v);
                                    lastSuccessMs.set(ts);
                                },
                                clock::get)
                        .get(2, TimeUnit.SECONDS));
        assertEquals(snapshot.version(), lastSyncedVersion.get());
        assertEquals(10_000L, lastSuccessMs.get());

        // (c) Within 3 minutes, synced version does not re-sync; at 180s heartbeat, it re-syncs.
        assertFalse(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        true,
                        snapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        10_000L + 179_999L));
        assertTrue(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        true,
                        snapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        10_000L + 180_000L));
        assertFalse(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        false,
                        snapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        10_000L + 200_000L));

        // (d) Transitioning from non-empty to empty catalog syncs empty map and retries until acked.
        catalog.replace(java.util.List.of());
        FuguDiscordHubPlugin.GatewayEmojiSnapshot emptySnapshot =
                FuguDiscordHubPlugin.snapshotEmojiCatalogForGateway(catalog);
        assertEquals("empty", emptySnapshot.version());
        assertEquals(Map.of(), emptySnapshot.idToAnimated());
        assertTrue(FuguDiscordHubPlugin.shouldSyncAfterRefresh(true, false));
        assertTrue(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        false,
                        emptySnapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        10_000L + 1_000L));

        AtomicReference<String> emptySeenVersion = new AtomicReference<>();
        AtomicReference<Map<String, Boolean>> emptySeenMap = new AtomicReference<>();
        Object captureBridge =
                new Object() {
                    @SuppressWarnings("unused")
                    public CompletableFuture<Boolean> syncEmojiCatalog(
                            String version, Map<String, Boolean> map) {
                        emptySeenVersion.set(version);
                        emptySeenMap.set(map);
                        return CompletableFuture.completedFuture(true);
                    }
                };
        assertTrue(
                FuguDiscordHubPlugin.runGatewaySyncAttempt(
                                captureBridge,
                                emptySnapshot,
                                (v, ts) -> {
                                    lastSyncedVersion.set(v);
                                    lastSuccessMs.set(ts);
                                },
                                clock::get)
                        .get(2, TimeUnit.SECONDS));
        assertEquals("empty", emptySeenVersion.get());
        assertEquals(Map.of(), emptySeenMap.get());
        assertFalse(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        false,
                        emptySnapshot.version(),
                        lastSyncedVersion.get(),
                        lastSuccessMs.get(),
                        10_000L + 200_000L));
        assertFalse(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        false, emptySnapshot.version(), "", 0L, 10_000L));
        assertTrue(
                FuguDiscordHubPlugin.shouldSyncGatewayCatalog(
                        false, emptySnapshot.version(), "", 0L, 10_000L, true));
    }

    @Test
    void reloadToEmptyCatalogKeepsRetryingAfterInitialSyncFailureUntilAcked() {
        EmojiCatalog catalog = new EmojiCatalog();
        FuguDiscordHubPlugin.EmojiSyncController controller =
                new FuguDiscordHubPlugin.EmojiSyncController(catalog, "111111111111111111");
        var t1 = controller.beginReload("111111111111111111");
        controller.executeRefresh(
                true,
                t1,
                gid -> Optional.of(List.of(new EmojiCatalog.Entry("blob", "123456789012345678", false))),
                count -> {},
                () -> {},
                res -> {});
        String initialVersion = catalog.catalogVersion();
        var sync1 = controller.snapshotForGatewaySync();
        assertTrue(controller.recordGatewaySyncSuccess(sync1, 1_000L));
        assertEquals(initialVersion, controller.lastGatewaySyncedVersion());
        assertFalse(controller.isGatewaySyncPending());

        // Admin reloads into invalid/empty guild (N -> 0) and first empty gateway sync fails.
        var t2 = controller.beginReload("999999999999999999");
        var r2 =
                controller.executeRefresh(
                        true,
                        t2,
                        gid -> Optional.of(List.of()),
                        count -> {},
                        () -> {},
                        res -> {});
        assertTrue(r2.applied());
        assertEquals(0, r2.count());
        assertEquals("empty", catalog.catalogVersion());
        assertTrue(controller.isGatewaySyncPending());
        assertEquals(initialVersion, controller.lastGatewaySyncedVersion());

        // Periodic 60s check must keep triggering retry while initial empty sync failed.
        assertTrue(controller.shouldSyncGateway(61_000L));
        assertTrue(controller.shouldSyncGateway(121_000L));

        // Once empty sync succeeds, pending clears and empty catalog stops retrying.
        var emptySync = controller.snapshotForGatewaySync();
        assertEquals("empty", emptySync.snapshot().version());
        assertTrue(controller.recordGatewaySyncSuccess(emptySync, 122_000L));
        assertEquals("empty", controller.lastGatewaySyncedVersion());
        assertFalse(controller.isGatewaySyncPending());
        assertFalse(controller.shouldSyncGateway(300_000L));

        // Cold-boot empty -> reload empty with failed sync also retries via gatewaySyncPending.
        FuguDiscordHubPlugin.EmojiSyncController cold =
                new FuguDiscordHubPlugin.EmojiSyncController(new EmojiCatalog(), "");
        var tCold = cold.beginReload("");
        cold.executeRefresh(true, tCold, gid -> Optional.of(List.of()), c -> {}, () -> {}, r -> {});
        assertTrue(cold.isGatewaySyncPending());
        assertTrue(cold.shouldSyncGateway(60_000L));
    }

    @Test
    void refreshEpochDiscardsOutOfOrderResultsAndRunsCallbacksOutsideLock() {
        EmojiCatalog catalog = new EmojiCatalog();
        FuguDiscordHubPlugin.EmojiSyncController controller =
                new FuguDiscordHubPlugin.EmojiSyncController(catalog, "111111111111111111");

        // Epoch 1 starts slow refresh for guild A.
        var epoch1 = controller.beginScheduledRefresh();
        // Epoch 2 reloads guild B -> guild A (A -> B -> A) and finishes first.
        var epoch2 = controller.beginReload("222222222222222222");
        var epoch3 = controller.beginReload("111111111111111111");

        AtomicBoolean lockHeldInBroadcast = new AtomicBoolean(true);
        AtomicBoolean lockHeldInGatewaySync = new AtomicBoolean(true);
        AtomicBoolean lockHeldInComplete = new AtomicBoolean(true);
        AtomicInteger broadcasts = new AtomicInteger();
        AtomicInteger gatewaySyncs = new AtomicInteger();

        var r3 =
                controller.executeRefresh(
                        true,
                        epoch3,
                        gid -> Optional.of(List.of(new EmojiCatalog.Entry("fresh", "333333333333333333", false))),
                        c -> {
                            lockHeldInBroadcast.set(Thread.holdsLock(controller.emojiCatalogLock()));
                            broadcasts.incrementAndGet();
                        },
                        () -> {
                            lockHeldInGatewaySync.set(Thread.holdsLock(controller.emojiCatalogLock()));
                            gatewaySyncs.incrementAndGet();
                        },
                        res -> lockHeldInComplete.set(Thread.holdsLock(controller.emojiCatalogLock())));
        assertTrue(r3.applied());
        assertFalse(lockHeldInBroadcast.get());
        assertFalse(lockHeldInGatewaySync.get());
        assertFalse(lockHeldInComplete.get());
        assertEquals(1, broadcasts.get());
        assertEquals(1, gatewaySyncs.get());

        // Stale epoch 1 and epoch 2 (same guild A and intermediate guild B) are discarded.
        var r1 =
                controller.executeRefresh(
                        true,
                        epoch1,
                        gid -> Optional.of(List.of(new EmojiCatalog.Entry("stale", "444444444444444444", false))),
                        c -> broadcasts.incrementAndGet(),
                        gatewaySyncs::incrementAndGet,
                        res -> {});
        assertFalse(r1.applied());
        assertTrue(r1.superseded());
        var r2 =
                controller.executeRefresh(
                        true,
                        epoch2,
                        gid -> Optional.empty(),
                        c -> broadcasts.incrementAndGet(),
                        gatewaySyncs::incrementAndGet,
                        res -> {});
        assertFalse(r2.applied());
        assertTrue(r2.superseded());

        assertEquals(1, catalog.all().size());
        assertEquals("fresh", catalog.all().get(0).name());
        assertEquals(1, broadcasts.get());
        assertEquals(1, gatewaySyncs.get());
    }

    @Test
    void jdaNotReadyReloadRepliesPendingWithoutRebroadcastAndConfigWarningIsSanitized() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(List.of(new EmojiCatalog.Entry("blob", "123456789012345678", false)));
        FuguDiscordHubPlugin.EmojiSyncController controller =
                new FuguDiscordHubPlugin.EmojiSyncController(catalog, "222222222222222222");

        AtomicInteger broadcasts = new AtomicInteger();
        AtomicInteger gatewaySyncs = new AtomicInteger();
        var ticket = controller.beginReload("222222222222222222");
        var res =
                controller.executeRefresh(
                        true,
                        ticket,
                        gid -> Optional.empty(),
                        c -> broadcasts.incrementAndGet(),
                        gatewaySyncs::incrementAndGet,
                        r -> {});
        assertFalse(res.applied());
        assertFalse(res.loadedPresent());
        assertFalse(res.superseded());
        assertEquals(0, broadcasts.get());
        assertEquals(0, gatewaySyncs.get());
        assertEquals(
                "emoji reload pending (Discord JDA not ready yet; pinned=true)",
                FuguDiscordHubPlugin.formatEmojiReloadReply(res, true));
        assertEquals(
                "emoji reload pending (Discord JDA not ready yet; pinned=false)",
                FuguDiscordHubPlugin.formatEmojiReloadReply(res, false));

        String badId = "bad-guild-99999999999999999999";
        Optional<String> warning = FuguDiscordHubPlugin.validateEmojiGuildIdWarning(badId);
        assertTrue(warning.isPresent());
        assertFalse(warning.get().contains(badId));
        assertEquals(
                "emoji-guild-id is malformed; emoji catalog disabled (fail-closed)",
                warning.get());
        assertEquals(Optional.empty(), FuguDiscordHubPlugin.validateEmojiGuildIdWarning(""));
        assertEquals(
                Optional.empty(),
                FuguDiscordHubPlugin.validateEmojiGuildIdWarning("18446744073709551615"));

        Optional<String> identityWarning = FuguDiscordHubPlugin.validateIdentityGuildIdWarning(badId);
        assertTrue(identityWarning.isPresent());
        assertFalse(identityWarning.get().contains(badId));
        assertEquals(
                "identity-guild-id is malformed; identity guild checks will fail-closed (UNAVAILABLE)",
                identityWarning.get());
        assertEquals(Optional.empty(), FuguDiscordHubPlugin.validateIdentityGuildIdWarning(""));
        assertEquals(
                Optional.empty(),
                FuguDiscordHubPlugin.validateIdentityGuildIdWarning("18446744073709551615"));
    }

    @Test
    void outOfOrderGatewaySyncCompletionDoesNotRegressVersionOrClearPending() {
        EmojiCatalog catalog = new EmojiCatalog();
        FuguDiscordHubPlugin.EmojiSyncController controller =
                new FuguDiscordHubPlugin.EmojiSyncController(catalog, "");

        var t1 = controller.beginReload("");
        controller.executeRefresh(
                true,
                t1,
                gid -> Optional.of(List.of(new EmojiCatalog.Entry("one", "111111111111111111", false))),
                c -> {},
                () -> {},
                r -> {});
        String v1 = catalog.catalogVersion();
        var sync1 = controller.snapshotForGatewaySync();

        var t2 = controller.beginReload("");
        controller.executeRefresh(
                true,
                t2,
                gid -> Optional.of(List.of(new EmojiCatalog.Entry("two", "222222222222222222", false))),
                c -> {},
                () -> {},
                r -> {});
        String v2 = catalog.catalogVersion();
        var sync2 = controller.snapshotForGatewaySync();

        // Newer sync2 completes first.
        assertTrue(controller.recordGatewaySyncSuccess(sync2, 20_000L));
        assertEquals(v2, controller.lastGatewaySyncedVersion());
        assertEquals(20_000L, controller.lastGatewaySyncSuccessMs());
        assertFalse(controller.isGatewaySyncPending());

        // Older sync1 completes out-of-order later -> must be ignored.
        assertFalse(controller.recordGatewaySyncSuccess(sync1, 25_000L));
        assertEquals(v2, controller.lastGatewaySyncedVersion());
        assertEquals(20_000L, controller.lastGatewaySyncSuccessMs());

        // Even if catalog switches back v2 -> v1, pre-reload sync1 for v1 must NOT clear pending.
        var t3 = controller.beginReload("");
        controller.executeRefresh(
                true,
                t3,
                gid -> Optional.of(List.of(new EmojiCatalog.Entry("one", "111111111111111111", false))),
                c -> {},
                () -> {},
                r -> {});
        assertTrue(controller.isGatewaySyncPending());
        assertFalse(controller.recordGatewaySyncSuccess(sync1, 30_000L));
        assertTrue(controller.isGatewaySyncPending());
        assertEquals(v2, controller.lastGatewaySyncedVersion());
    }

    @Test
    void emojiWirePayloadNeverCarriesGuildId() {
        String pinnedGuildId = "987654321098765432";
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                java.util.List.of(
                        new EmojiCatalog.Entry("fugu", "123456789012345678", false)));
        DiscordEmojiWireCodec.CatalogPayload payload =
                DiscordEmojiWireCodec.buildPayload(catalog, Set.of(), true, true, 15, 32);
        byte[] encoded = DiscordEmojiWireCodec.encode(payload);
        String rawText = new String(encoded, java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(rawText.contains(pinnedGuildId));
        assertFalse(rawText.contains("guild"));
        DiscordEmojiWireCodec.CatalogPayload decoded = DiscordEmojiWireCodec.decode(encoded);
        assertEquals(1, decoded.emojis().size());
        assertEquals("123456789012345678", decoded.emojis().get(0).id());
    }

    private static TextComponent findByInsertion(Component root, String insertion) {
        if (root instanceof TextComponent text && insertion.equals(text.insertion())) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertion(child, insertion);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
