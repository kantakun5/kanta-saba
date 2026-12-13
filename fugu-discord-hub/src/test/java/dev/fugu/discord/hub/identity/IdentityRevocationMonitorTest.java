package dev.fugu.discord.hub.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.FuguIdentityLookupService.IdentityRevocationListener;
import dev.fugu.api.map.FuguIdentityLookupService.IdentityRevocationReason;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.identity.IdentityRegistry;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IdentityRevocationMonitorTest {
    @TempDir Path temp;

    private static final String MAIN_GUILD = "111111111111111111";
    private static final String OTHER_GUILD = "222222222222222222";
    private static final String DISCORD_ID = "606298990576664596";

    private record RevokedEvent(
            Optional<UUID> mcUuid,
            Optional<String> discordId,
            IdentityRevocationReason reason,
            long atMs) {}

    public static final class FakeApi {
        Object subscribed;
        int unsubscribedCount;

        public void subscribe(Object listener) {
            this.subscribed = listener;
        }

        public void unsubscribe(Object listener) {
            if (this.subscribed == listener) {
                this.subscribed = null;
                this.unsubscribedCount++;
            }
        }
    }

    public static final class ThrowingApi {
        public void subscribe(Object listener) {
            throw new LinkageError("simulated subscribe linkage error");
        }
    }

    public static final class FakeJda {
        Object addedListener;
        int addedCount;
        int removedCount;

        public void addEventListener(Object... listeners) {
            this.addedListener = listeners.length == 0 ? null : listeners[0];
            this.addedCount++;
        }

        public void removeEventListener(Object... listeners) {
            if (listeners.length > 0 && this.addedListener == listeners[0]) {
                this.addedListener = null;
                this.removedCount++;
            }
        }
    }

    @Test
    void firesUnlinkGuildLeaveBanDiffKickAndConflictWithListenerIsolation() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("rev-test.db"))) {
            UUID mcUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
            PersonId person = new PersonId("person-rev");
            registry.bind(LinkIdentityAdopter.mcPrincipal(mcUuid), person);
            registry.bind(LinkIdentityAdopter.discordPrincipal(DISCORD_ID), person);
            AllowlistDiscordLinkSource linkSource = new AllowlistDiscordLinkSource();
            linkSource.put(mcUuid, DISCORD_ID);

            Set<UUID> banned = ConcurrentHashMap.newKeySet();
            AtomicLong now = new AtomicLong(10_000L);

            DiscordHubIdentityLookupService lookup =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> linkSource,
                            id -> Optional.of(true),
                            id -> DISCORD_ID.equals(id) ? Optional.of(mcUuid) : Optional.empty(),
                            id -> Optional.of("Tester"),
                            banned::contains,
                            uuid -> Optional.of("TesterMc"),
                            now::get,
                            Logger.getLogger("rev-lookup"));

            List<RevokedEvent> received = new ArrayList<>();
            IdentityRevocationListener throwingListener =
                    (mc, dc, reason, ts) -> {
                        throw new IllegalStateException("boom listener");
                    };
            IdentityRevocationListener recordingListener =
                    (mc, dc, reason, ts) ->
                            received.add(new RevokedEvent(mc, dc, reason, ts));

            // Duplicate registration is ignored and exceptions do not block subsequent listeners.
            lookup.addRevocationListener(throwingListener);
            lookup.addRevocationListener(recordingListener);
            lookup.addRevocationListener(recordingListener);

            IdentityRevocationMonitor monitor =
                    new IdentityRevocationMonitor(
                            lookup,
                            "",
                            () -> Optional.of(MAIN_GUILD),
                            lookup::findMinecraftUuidForRevocation,
                            Logger.getLogger("rev-monitor"));

            // 1. AccountUnlinkedEvent path
            now.set(10_001L);
            monitor.handleAccountUnlinked(mcUuid, DISCORD_ID);
            assertEquals(1, received.size());
            assertEquals(
                    new RevokedEvent(
                            Optional.of(mcUuid),
                            Optional.of(DISCORD_ID),
                            IdentityRevocationReason.UNLINKED,
                            10_001L),
                    received.get(0));

            // 2. GuildMemberRemoveEvent path: ignores other guild, fires on target/main guild
            now.set(10_002L);
            monitor.handleGuildMemberLeave(OTHER_GUILD, DISCORD_ID);
            assertEquals(1, received.size());
            monitor.handleGuildMemberLeave(MAIN_GUILD, DISCORD_ID);
            assertEquals(2, received.size());
            assertEquals(
                    new RevokedEvent(
                            Optional.of(mcUuid),
                            Optional.of(DISCORD_ID),
                            IdentityRevocationReason.GUILD_LEFT,
                            10_002L),
                    received.get(1));

            // 3a. Ban diff polling: initial non-banned -> ban (fires once) -> still banned (no dup) -> unban -> re-ban (fires again)
            now.set(10_003L);
            monitor.pollBanDiff(List.of(mcUuid)); // baseline false
            assertEquals(2, received.size());

            banned.add(mcUuid);
            monitor.pollBanDiff(List.of(mcUuid)); // false -> true: fires once
            assertEquals(3, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(2).reason());
            assertEquals(Optional.of(mcUuid), received.get(2).mcUuid());
            assertEquals(Optional.of(DISCORD_ID), received.get(2).discordId());

            monitor.pollBanDiff(List.of(mcUuid)); // true -> true: no duplicate
            assertEquals(3, received.size());

            banned.remove(mcUuid);
            monitor.pollBanDiff(List.of(mcUuid)); // true -> false: no fire
            assertEquals(3, received.size());

            banned.add(mcUuid);
            monitor.pollBanDiff(List.of(mcUuid)); // false -> true: re-ban detected
            assertEquals(4, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(3).reason());

            // 3b. PlayerKickEvent path when banned
            monitor.handlePlayerKick(mcUuid);
            assertEquals(5, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(4).reason());

            // 3c. Conflict kick notification path
            monitor.notifyConflictKick(mcUuid, null);
            assertEquals(6, received.size());
            assertEquals(IdentityRevocationReason.KICKED_CONFLICT, received.get(5).reason());
            assertEquals(Optional.of(DISCORD_ID), received.get(5).discordId());

            // removeRevocationListener stops delivery
            lookup.removeRevocationListener(recordingListener);
            monitor.notifyConflictKick(mcUuid, DISCORD_ID);
            assertEquals(6, received.size());
        }
    }

    @Test
    void attachesAndCleansUpDiscordSrvAndJdaListenersOnStop() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("rev-lifecycle.db"))) {
            DiscordHubIdentityLookupService lookup =
                    new DiscordHubIdentityLookupService(
                            registry,
                            AllowlistDiscordLinkSource::new,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-lifecycle-lookup"));
            IdentityRevocationMonitor monitor =
                    new IdentityRevocationMonitor(
                            lookup,
                            MAIN_GUILD,
                            Optional::empty,
                            id -> Optional.empty(),
                            Logger.getLogger("rev-lifecycle-monitor"));

            FakeApi api = new FakeApi();
            FakeJda jda = new FakeJda();
            Object fakeUnlinkHook = new Object();
            Object fakeJdaHook = new Object();

            assertTrue(monitor.tryAttachObjects(api, fakeUnlinkHook, jda, fakeJdaHook));
            assertTrue(monitor.isUnlinkHookAttached());
            assertTrue(monitor.isJdaHookAttached());
            assertEquals(fakeUnlinkHook, api.subscribed);
            assertEquals(fakeJdaHook, jda.addedListener);

            // Idempotent re-check on same JDA does not re-attach.
            assertTrue(monitor.tryAttachObjects(api, fakeUnlinkHook, jda, fakeJdaHook));
            assertEquals(1, jda.addedCount);

            // JDA replacement removes listener from old JDA and attaches to new JDA.
            FakeJda jda2 = new FakeJda();
            assertTrue(monitor.tryAttachObjects(api, fakeUnlinkHook, jda2, fakeJdaHook));
            assertEquals(1, jda.removedCount);
            assertEquals(fakeJdaHook, jda2.addedListener);
            assertEquals(1, jda2.addedCount);

            monitor.stop();
            assertTrue(monitor.isStopped());
            assertFalse(monitor.isUnlinkHookAttached());
            assertFalse(monitor.isJdaHookAttached());
            assertEquals(1, api.unsubscribedCount);
            assertEquals(1, jda2.removedCount);
        }
    }

    @Test
    void splitAttachmentIsolatesApiFailureAndSupportsDelayedJda() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("rev-split.db"))) {
            DiscordHubIdentityLookupService lookup =
                    new DiscordHubIdentityLookupService(
                            registry,
                            AllowlistDiscordLinkSource::new,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            uuid -> false,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-split-lookup"));
            IdentityRevocationMonitor monitor =
                    new IdentityRevocationMonitor(
                            lookup,
                            MAIN_GUILD,
                            Optional::empty,
                            id -> Optional.empty(),
                            Logger.getLogger("rev-split-monitor"));

            Object fakeUnlinkHook = new Object();
            Object fakeJdaHook = new Object();
            FakeApi api = new FakeApi();
            FakeJda jda1 = new FakeJda();

            // 1. Throwing API subscribe must not block JDA attachment.
            assertFalse(
                    monitor.tryAttachObjects(
                            new ThrowingApi(), fakeUnlinkHook, jda1, fakeJdaHook));
            assertFalse(monitor.isUnlinkHookAttached());
            assertTrue(monitor.isJdaHookAttached());
            assertEquals(1, jda1.addedCount);
            monitor.stop();

            // 2. API arrives first, JDA arrives later -> both become attached.
            IdentityRevocationMonitor staged =
                    new IdentityRevocationMonitor(
                            lookup,
                            MAIN_GUILD,
                            Optional::empty,
                            id -> Optional.empty(),
                            Logger.getLogger("rev-staged-monitor"));
            assertFalse(staged.tryAttachObjects(api, fakeUnlinkHook, null, null));
            assertTrue(staged.isUnlinkHookAttached());
            assertFalse(staged.isJdaHookAttached());

            assertTrue(staged.tryAttachObjects(null, null, jda1, fakeJdaHook));
            assertTrue(staged.isUnlinkHookAttached());
            assertTrue(staged.isJdaHookAttached());
            staged.stop();
        }
    }

    @Test
    void playerJoinNonBannedKickAndMemberCheckSeedOfflineBanAndAdoptConflictKicks() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("rev-seed.db"))) {
            UUID mcJoined = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mcKicked = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID mcViewer = UUID.fromString("33333333-3333-3333-3333-333333333333");
            UUID mcConflict = UUID.fromString("44444444-4444-4444-4444-444444444444");
            String dcJoined = "606298990576664596";
            String dcKicked = "706298990576664597";
            String dcViewer = "806298990576664598";
            String dcConflict = "906298990576664599";

            AllowlistDiscordLinkSource linkSource = new AllowlistDiscordLinkSource();
            linkSource.put(mcJoined, dcJoined);
            linkSource.put(mcKicked, dcKicked);
            linkSource.put(mcViewer, dcViewer);
            linkSource.put(mcConflict, dcConflict);

            Set<UUID> banned = ConcurrentHashMap.newKeySet();
            DiscordHubIdentityLookupService lookup =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> linkSource,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            banned::contains,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-seed-lookup"));
            IdentityRevocationMonitor monitor =
                    new IdentityRevocationMonitor(
                            lookup,
                            MAIN_GUILD,
                            Optional::empty,
                            lookup::findMinecraftUuidForRevocation,
                            Logger.getLogger("rev-seed-monitor"));
            lookup.setNonBannedObserver(monitor::seedNonBannedIfAbsent);

            List<RevokedEvent> received = new CopyOnWriteArrayList<>();
            lookup.addRevocationListener(
                    (mc, dc, reason, ts) ->
                            received.add(new RevokedEvent(mc, dc, reason, ts)));

            // 1. PlayerJoinEvent seeds player -> offline ban fires BANNED on first pollBanDiff
            monitor.onPlayerJoin(
                    new PlayerJoinEvent(playerProxy(mcJoined, new AtomicBoolean()), Component.empty()));
            assertTrue(lookup.trackedMcUuids().contains(mcJoined));
            banned.add(mcJoined);
            monitor.pollBanDiff(lookup.trackedMcUuids());
            assertEquals(1, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(0).reason());
            assertEquals(Optional.of(mcJoined), received.get(0).mcUuid());

            // 2. Non-banned PlayerKickEvent tracks & seeds player -> subsequent ban fires BANNED
            monitor.onPlayerKick(
                    new PlayerKickEvent(
                            playerProxy(mcKicked, new AtomicBoolean()),
                            Component.empty(),
                            Component.empty()));
            assertTrue(lookup.trackedMcUuids().contains(mcKicked));
            assertEquals(1, received.size());
            banned.add(mcKicked);
            monitor.pollBanDiff(lookup.trackedMcUuids());
            assertEquals(2, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(1).reason());
            assertEquals(Optional.of(mcKicked), received.get(1).mcUuid());

            // 3. Viewer checked only via resolveDiscordByMinecraftUuid + isMinecraftBanned -> subsequent offline ban fires BANNED
            assertEquals(Optional.of(dcViewer), lookup.resolveDiscordByMinecraftUuid(mcViewer));
            assertFalse(lookup.isMinecraftBanned(mcViewer));
            banned.add(mcViewer);
            monitor.pollBanDiff(lookup.trackedMcUuids());
            assertEquals(3, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(2).reason());
            assertEquals(Optional.of(mcViewer), received.get(2).mcUuid());

            // 4. IdentityAdoptJoinListener conflict kick triggers monitor::notifyConflictKick
            registry.bind(LinkIdentityAdopter.mcPrincipal(mcConflict), new PersonId("person-mc"));
            registry.bind(
                    LinkIdentityAdopter.discordPrincipal(dcConflict), new PersonId("person-dc"));
            LinkIdentityAdopter adopter =
                    new LinkIdentityAdopter(registry, Logger.getLogger("rev-adopter"));
            IdentityAdoptJoinListener adoptListener =
                    new IdentityAdoptJoinListener(
                            Logger.getLogger("rev-adopt-listener"),
                            linkSource,
                            adopter,
                            true,
                            monitor::notifyConflictKick);
            AtomicBoolean kicked = new AtomicBoolean(false);
            LinkIdentityAdopter.Result adoptResult =
                    adoptListener.adoptFor(playerProxy(mcConflict, kicked));
            assertEquals(LinkIdentityAdopter.Outcome.CONFLICT, adoptResult.outcome());
            assertTrue(kicked.get());
            assertEquals(4, received.size());
            assertEquals(IdentityRevocationReason.KICKED_CONFLICT, received.get(3).reason());
            assertEquals(Optional.of(mcConflict), received.get(3).mcUuid());
            assertEquals(Optional.of(dcConflict), received.get(3).discordId());
        }
    }

    @Test
    void unbanFollowedByJoinOrCheckWithinPollWindowReseedsFalseForRebanDetection() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("rev-reban-window.db"))) {
            UUID mcJoinPath = UUID.fromString("11111111-1111-1111-1111-111111111111");
            UUID mcCheckPath = UUID.fromString("22222222-2222-2222-2222-222222222222");
            String dcJoin = "606298990576664596";
            String dcCheck = "706298990576664597";

            AllowlistDiscordLinkSource linkSource = new AllowlistDiscordLinkSource();
            linkSource.put(mcJoinPath, dcJoin);
            linkSource.put(mcCheckPath, dcCheck);

            Set<UUID> banned = ConcurrentHashMap.newKeySet();
            DiscordHubIdentityLookupService lookup =
                    new DiscordHubIdentityLookupService(
                            registry,
                            () -> linkSource,
                            id -> Optional.of(true),
                            id -> Optional.empty(),
                            id -> Optional.empty(),
                            banned::contains,
                            uuid -> Optional.empty(),
                            System::currentTimeMillis,
                            Logger.getLogger("rev-reban-window-lookup"));
            IdentityRevocationMonitor monitor =
                    new IdentityRevocationMonitor(
                            lookup,
                            MAIN_GUILD,
                            Optional::empty,
                            lookup::findMinecraftUuidForRevocation,
                            Logger.getLogger("rev-reban-window-monitor"));
            lookup.setNonBannedObserver(monitor::seedNonBannedIfAbsent);

            List<RevokedEvent> received = new CopyOnWriteArrayList<>();
            lookup.addRevocationListener(
                    (mc, dc, reason, ts) ->
                            received.add(new RevokedEvent(mc, dc, reason, ts)));

            // Initial banned state observed by pollBanDiff (lastKnownBanState = TRUE).
            banned.add(mcJoinPath);
            banned.add(mcCheckPath);
            monitor.pollBanDiff(List.of(mcJoinPath, mcCheckPath));
            assertEquals(0, received.size());

            // Unban both, and within the 30s window (before any pollBanDiff) one joins and one is checked.
            banned.remove(mcJoinPath);
            banned.remove(mcCheckPath);
            monitor.onPlayerJoin(
                    new PlayerJoinEvent(playerProxy(mcJoinPath, new AtomicBoolean()), Component.empty()));
            assertFalse(lookup.isMinecraftBanned(mcCheckPath));

            // Both are re-banned offline before the next pollBanDiff.
            banned.add(mcJoinPath);
            banned.add(mcCheckPath);
            monitor.pollBanDiff(List.of(mcJoinPath, mcCheckPath));

            assertEquals(2, received.size());
            assertEquals(IdentityRevocationReason.BANNED, received.get(0).reason());
            assertEquals(Optional.of(mcJoinPath), received.get(0).mcUuid());
            assertEquals(IdentityRevocationReason.BANNED, received.get(1).reason());
            assertEquals(Optional.of(mcCheckPath), received.get(1).mcUuid());
        }
    }

    private static Player playerProxy(UUID uuid, AtomicBoolean kicked) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return uuid;
                            }
                            if ("getName".equals(method.getName())) {
                                return "TestPlayer";
                            }
                            if ("kick".equals(method.getName())) {
                                kicked.set(true);
                                return null;
                            }
                            Class<?> rt = method.getReturnType();
                            if (rt == boolean.class) {
                                return false;
                            }
                            if (rt == int.class) {
                                return 0;
                            }
                            if (rt == long.class) {
                                return 0L;
                            }
                            return null;
                        });
    }
}
