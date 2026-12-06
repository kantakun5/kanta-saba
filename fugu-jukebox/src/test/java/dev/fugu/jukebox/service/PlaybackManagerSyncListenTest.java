package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.net.ProtocolAuthRouter;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PlaybackManagerSyncListenTest {
    private static final String SECRET = "test-secret-0123456789";
    private static final String DEPLOYMENT = "deploy-test";

    private record SentPacket(UUID playerUuid, String op, Map<String, Object> fields) {
    }

    private static World stubWorld(UUID uid, String name, String keyPath) {
        NamespacedKey key = NamespacedKey.minecraft(keyPath);
        return (World) Proxy.newProxyInstance(
                PlaybackManagerSyncListenTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> uid;
                    case "getName" -> name;
                    case "getKey" -> key;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uid.hashCode();
                    default -> null;
                }
        );
    }

    private static Player stubPlayer(UUID uid, String name, Location[] locHolder) {
        return (Player) Proxy.newProxyInstance(
                PlaybackManagerSyncListenTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getWorld" -> locHolder[0].getWorld();
                    case "getLocation" -> locHolder[0];
                    case "hasPermission" -> false;
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static JukeboxConfig testConfig(Path tempDir) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                SECRET, false, true, false,
                DEPLOYMENT, tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
    }

    private static PlaybackManager createManager(Path tempDir, LibraryStore store, JukeboxRegistry reg, ListeningRosterService roster, List<SentPacket> packets, List<UUID> vizRecipients, List<String> toasts) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                PlaybackManagerSyncListenTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        JukeboxConfig cfg = testConfig(tempDir);
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), roster,
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );
        pm.setPacketSender(new JukeboxPacketSender() {
            @Override public boolean hasCompletedHello(UUID playerUuid) { return pm.isCompanionHelloPlayer(playerUuid); }
            @Override public void sendEnvelope(Player player, String op, Map<String, Object> fields) {
                packets.add(new SentPacket(player.getUniqueId(), op, Map.copyOf(fields)));
            }
            @Override public void sendRawFrame(Player player, byte[] rawBytes) {
                vizRecipients.add(player.getUniqueId());
            }
            @Override public void sendToast(Player player, String level, String message) {
                toasts.add(player.getName() + ":" + level + ":" + message);
            }
            @Override public void sendLibraryPage(Player player, int page) {}
            @Override public void sendSettingsSync(Player player, long ackSeq) {}
            @Override public void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab) {}
            @Override public void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle) {}
        });
        return pm;
    }

    private static void writeSampleViz(LibraryStore store, String audioHash) throws Exception {
        int frameCount = 10;
        byte[] flat = new byte[frameCount * VizFile.BAND_COUNT];
        for (int f = 0; f < frameCount; f++) {
            for (int b = 0; b < VizFile.BAND_COUNT; b++) {
                flat[f * VizFile.BAND_COUNT + b] = (byte) (40 + f + b);
            }
        }
        VizFile viz = new VizFile(120.0f, 50, VizFile.BAND_COUNT, frameCount, new int[]{0, 500}, flat);
        Files.createDirectories(store.vizDir());
        Files.write(store.vizFilePath(audioHash), viz.toBytes());
    }

    @Test
    void syncListenFarAndCrossWorldDeliversSessionTokensVizClockRosterTargetsAndSeamless3d2d(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        List<UUID> vizRecipients = new ArrayList<>();
        List<String> toasts = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, vizRecipients, toasts);

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        World nether = stubWorld(UUID.randomUUID(), "world_nether", "the_nether");

        UUID hostId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Location[] hostLoc = {new Location(overworld, 0.5, 64.5, 0.5)};
        Location[] listenerLoc = {new Location(overworld, 120.5, 64.5, 0.5)}; // > 48m
        Player host = stubPlayer(hostId, "HostAlice", hostLoc);
        Player listener = stubPlayer(listenerId, "SyncBob", listenerLoc);

        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, listener));
        pm.onPlayerHello(host);
        pm.onPlayerHello(listener);

        String audioHash1 = "a".repeat(64);
        String coverHash1 = "b".repeat(64);
        String audioHash2 = "c".repeat(64);
        String coverHash2 = "d".repeat(64);
        writeSampleViz(store, audioHash1);
        writeSampleViz(store, audioHash2);

        TrackMeta t1 = new TrackMeta("trk_1", audioHash1, coverHash1, "Track One", "Artist 1", 60_000L, "yt:1", "opus", "", 1000L);
        TrackMeta t2 = new TrackMeta("trk_2", audioHash2, coverHash2, "Track Two", "Artist 2", 60_000L, "yt:2", "opus", "", 2000L);
        store.addTrack(hostId, t1);
        store.addTrack(hostId, t2);
        var alb = store.createAlbum(hostId, "My Album", List.of("trk_1", "trk_2"));
        var inst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));

        // Also give listener an own session to verify starting sync auto-stops own session!
        TrackMeta listenerOwnTrack = new TrackMeta("trk_own", "e".repeat(64), "", "Own Song", "Me", 60_000L, "yt:o", "opus", "", 3000L);
        store.addTrack(listenerId, listenerOwnTrack);
        var listenerInst = reg.registerPlaced(listenerId, new JukeboxRegistry.BlockKey(overworld.getUID(), 120, 64, 0));
        pm.startPlayback(listener, listenerInst, listenerOwnTrack, "", List.of(listenerOwnTrack), 0, 0L, false);
        assertTrue(pm.findByOwner(listenerId).isPresent());

        // Host starts album playback
        assertEquals("", pm.playAlbum(host, inst.instanceId(), alb.albumId(), 0));
        packets.clear();
        vizRecipients.clear();

        // Listener (>48m away) starts sync listen to HostAlice
        var startRes = pm.startSyncListen(listener, hostId);
        assertTrue(startRes.accepted(), startRes.errorMessage());
        // Own session MUST have been auto-stopped!
        assertTrue(pm.findByOwner(listenerId).isEmpty());
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_STOP".equals(p.op()))); // stopped own session

        // Listener receives SESSION_UPSERT with syncListen=true, valid tokens, and SYNC_STATE(2D) + SYNC_CLOCK
        SentPacket upsert = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && "SESSION_UPSERT".equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, upsert.fields().get("syncListen"));
        assertEquals(hostId.toString(), upsert.fields().get("syncHostUuid"));
        assertEquals("HostAlice", upsert.fields().get("syncHostName"));
        assertTrue(((Number) upsert.fields().get("syncSeq")).longValue() > 0L);
        String token = (String) upsert.fields().get("audioToken");
        assertTrue(JukeboxToken.verifyForSubject(
                SECRET, token, listenerId.toString(), DEPLOYMENT, audioHash1, JukeboxToken.KIND_AUDIO,
                System.currentTimeMillis() / 1000L
        ).valid());

        SentPacket state2d = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, state2d.fields().get("active"));
        assertEquals("2D", state2d.fields().get("spatialMode"));

        // TAB roster includes sync listener with ownSession=false even at >48m!
        ListeningEntry bobRoster = roster.get(listenerId).orElseThrow();
        assertFalse(bobRoster.ownSession());
        assertEquals("Track One", bobRoster.trackTitle());
        assertEquals(coverHash1, bobRoster.coverHash());
        assertTrue(pm.isCoverVisibleToPlayer(listenerId, coverHash1));

        // Run 10 ticks (1s): receives VizBundle + 1Hz SYNC_CLOCK + token-free SYNC_TARGETS
        packets.clear();
        vizRecipients.clear();
        for (int i = 0; i < 10; i++) {
            pm.tick10Hz();
        }
        assertTrue(vizRecipients.contains(listenerId));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_CLOCK.equals(p.op())));
        SentPacket targetsPkt = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_TARGETS.equals(p.op()))
                .findFirst().orElseThrow();
        String targetsJson = StrictJson.stringify(targetsPkt.fields());
        // JB-05: ZERO tokens or signed URLs in SYNC_TARGETS!
        assertFalse(targetsJson.contains("Token"));
        assertFalse(targetsJson.contains("token"));
        assertFalse(targetsJson.contains("Url"));
        assertFalse(targetsJson.contains("url"));
        assertFalse(targetsJson.contains("Bearer"));
        assertTrue(targetsJson.contains("HostAlice"));

        // Move listener within 48m -> SYNC_STATE seamlessly transitions to 3D
        packets.clear();
        listenerLoc[0] = new Location(overworld, 10.5, 64.5, 0.5);
        pm.tick10Hz();
        SentPacket state3d = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals("3D", state3d.fields().get("spatialMode"));

        // Move listener to Nether -> SYNC_STATE transitions back to 2D
        packets.clear();
        listenerLoc[0] = new Location(nether, 0.5, 64.5, 0.5);
        pm.tick10Hz();
        SentPacket stateNether = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals("2D", stateNether.fields().get("spatialMode"));

        // Host advances album queue (NEXT) -> listener stays bound and receives Track Two upsert!
        packets.clear();
        assertEquals("", pm.control(host, inst.instanceId(), "NEXT", 0L));
        assertEquals(hostId, pm.syncListenService().getHost(listenerId).orElseThrow());
        SentPacket nextUpsert = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && "SESSION_UPSERT".equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, nextUpsert.fields().get("syncListen"));
        @SuppressWarnings("unchecked")
        Map<String, Object> trackMap = (Map<String, Object>) nextUpsert.fields().get("track");
        assertEquals("Track Two", trackMap.get("title"));

        // Starting own playback cancels sync listening automatically
        pm.startPlayback(listener, listenerInst, listenerOwnTrack, "", List.of(listenerOwnTrack), 0, 0L, false);
        assertFalse(pm.syncListenService().isSyncing(listenerId));
    }

    @Test
    void hostStopQuitAndAllowFalseImmediatelyCancelSyncListenersAndNotify(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        List<UUID> vizRecipients = new ArrayList<>();
        List<String> toasts = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, vizRecipients, toasts);

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        UUID hostId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Player host = stubPlayer(hostId, "HostAlice", new Location[]{new Location(overworld, 0.5, 64.5, 0.5)});
        Player listener = stubPlayer(listenerId, "SyncBob", new Location[]{new Location(overworld, 200.5, 64.5, 0.5)});

        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, listener));
        pm.onPlayerHello(host);
        pm.onPlayerHello(listener);

        TrackMeta t1 = new TrackMeta("trk_1", "a".repeat(64), "b".repeat(64), "Song", "Artist", 60_000L, "yt:1", "opus", "", 1000L);
        store.addTrack(hostId, t1);
        var inst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));

        // 1. Host STOP immediately cancels sync & sends SESSION_STOP + SYNC_STATE(active=false) + TOAST
        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_1"));
        assertTrue(pm.startSyncListen(listener, hostId).accepted());
        packets.clear();
        toasts.clear();
        pm.stopSession(inst.instanceId());
        assertFalse(pm.syncListenService().isSyncing(listenerId));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_STOP".equals(p.op())));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()) && Boolean.FALSE.equals(p.fields().get("active"))));
        assertTrue(toasts.stream().anyMatch(t -> t.contains("SyncBob") && t.contains("終了")));

        // 2. Host allowSyncListen=false immediately cancels sync & excludes from SYNC_TARGETS
        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_1"));
        assertTrue(pm.startSyncListen(listener, hostId).accepted());
        store.updateSettings(hostId, store.getSettings(hostId).withAllowSyncListen(false));
        packets.clear();
        toasts.clear();
        pm.onAllowSyncListenChanged(hostId, false);
        assertFalse(pm.syncListenService().isSyncing(listenerId));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_STOP".equals(p.op())));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()) && Boolean.FALSE.equals(p.fields().get("active"))));
        assertTrue(toasts.stream().anyMatch(t -> t.contains("SyncBob") && t.contains("オフ")));

        // SYNC_TARGETS excludes hostId when allowSyncListen=false
        @SuppressWarnings("unchecked")
        List<Object> targetsAfterDeny = (List<Object>) pm.buildSyncTargetsPayload(listener, System.currentTimeMillis()).get("entries");
        assertTrue(targetsAfterDeny.isEmpty());

        // Starting sync when allowSyncListen=false is rejected
        var rejected = pm.startSyncListen(listener, hostId);
        assertFalse(rejected.accepted());
        assertTrue(rejected.errorMessage().contains("許可していません"));

        // 3. Host quit (even with PLACED session) immediately cancels sync
        store.updateSettings(hostId, store.getSettings(hostId).withAllowSyncListen(true));
        assertTrue(pm.startSyncListen(listener, hostId).accepted());
        packets.clear();
        toasts.clear();
        pm.onPlayerQuit(hostId);
        assertFalse(pm.syncListenService().isSyncing(listenerId));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_STOP".equals(p.op())));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()) && Boolean.FALSE.equals(p.fields().get("active"))));
        assertTrue(toasts.stream().anyMatch(t -> t.contains("ログアウト")));
    }

    @Test
    void protocolAuthRouterValidatesSyncOps() {
        UUID actor = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        AtomicInteger dispatched = new AtomicInteger(0);
        ProtocolAuthRouter router = new ProtocolAuthRouter(new ProtocolAuthRouter.AuthOracle() {
            @Override public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) { return true; }
            @Override public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) { return true; }
            @Override public boolean canViewCoverHash(UUID actorUuid, String coverHash) { return true; }
            @Override public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) { return true; }
        }, (u, admin, env) -> dispatched.incrementAndGet());

        long t = 1_000L;
        assertEquals(ProtocolAuthRouter.RejectCode.INVALID_ARGS,
                router.route(actor, false, JukeboxProtocol.encodeEnvelope("SYNC_LISTEN", Map.of("hostUuid", "not-a-uuid")), t++).rejectCode());
        assertTrue(router.route(actor, false, JukeboxProtocol.encodeEnvelope("SYNC_LISTEN", Map.of("hostUuid", host.toString())), t++).accepted());
        assertTrue(router.route(actor, false, JukeboxProtocol.encodeEnvelope("SYNC_STOP", Map.of()), t++).accepted());
        assertEquals(ProtocolAuthRouter.RejectCode.INVALID_ARGS,
                router.route(actor, false, JukeboxProtocol.encodeEnvelope("SYNC_ALLOW_TOGGLE", Map.of()), t++).rejectCode());
        assertTrue(router.route(actor, false, JukeboxProtocol.encodeEnvelope("SYNC_ALLOW_TOGGLE", Map.of("allow", false)), t++).accepted());
        assertEquals(3, dispatched.get());
    }

    @Test
    void worldChangeRehydratesSyncUpsertTokensSpatialStateAndClock(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        List<UUID> vizRecipients = new ArrayList<>();
        List<String> toasts = new ArrayList<>();
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                PlaybackManagerSyncListenTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        VanillaDiscCoordinator disc = new VanillaDiscCoordinator();
        WorldHologramService holo = new WorldHologramService(plugin, false);
        JukeboxConfig cfg = testConfig(tempDir);
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, disc, roster, holo, new MobHeadbangService(cfg, store), null
        );
        pm.setPacketSender(new JukeboxPacketSender() {
            @Override public boolean hasCompletedHello(UUID playerUuid) { return pm.isCompanionHelloPlayer(playerUuid); }
            @Override public void sendEnvelope(Player player, String op, Map<String, Object> fields) {
                packets.add(new SentPacket(player.getUniqueId(), op, Map.copyOf(fields)));
            }
            @Override public void sendRawFrame(Player player, byte[] rawBytes) { vizRecipients.add(player.getUniqueId()); }
            @Override public void sendToast(Player player, String level, String message) { toasts.add(player.getName() + ":" + level + ":" + message); }
            @Override public void sendLibraryPage(Player player, int page) {}
            @Override public void sendSettingsSync(Player player, long ackSeq) {}
            @Override public void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab) {}
            @Override public void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle) {}
        });
        BackpackService bp = new BackpackService(plugin, reg, pm, disc, holo, null);
        BackpackProtectionListener protectionListener = new BackpackProtectionListener(plugin, reg, bp, pm, disc, holo, Runnable::run);

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        World nether = stubWorld(UUID.randomUUID(), "world_nether", "the_nether");
        World end = stubWorld(UUID.randomUUID(), "world_the_end", "the_end");

        UUID hostId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Location[] hostLoc = {new Location(overworld, 0.5, 64.5, 0.5)};
        Location[] listenerLoc = {new Location(overworld, 5.5, 64.5, 0.5)}; // within 48m
        Player host = stubPlayer(hostId, "HostAlice", hostLoc);
        Player listener = stubPlayer(listenerId, "SyncBob", listenerLoc);
        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, listener));
        pm.onPlayerHello(host);
        pm.onPlayerHello(listener);

        String audioHash1 = "a".repeat(64);
        String coverHash1 = "b".repeat(64);
        TrackMeta t1 = new TrackMeta("trk_1", audioHash1, coverHash1, "Track One", "Artist 1", 60_000L, "yt:1", "opus", "", 1000L);
        store.addTrack(hostId, t1);
        var inst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));
        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_1"));
        assertTrue(pm.startSyncListen(listener, hostId).accepted());
        String sessionId = pm.findByOwner(hostId).orElseThrow().sessionId();

        // 1. Overworld -> Nether: BackpackProtectionListener triggers forced re-send (UPSERT + SYNC_STATE(2D) + SYNC_CLOCK)
        packets.clear();
        listenerLoc[0] = new Location(nether, 0.5, 64.5, 0.5);
        protectionListener.onPlayerChangedWorld(new PlayerChangedWorldEvent(listener, overworld));

        SentPacket upsertNether = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && "SESSION_UPSERT".equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, upsertNether.fields().get("syncListen"));
        assertEquals(sessionId, upsertNether.fields().get("sessionId"));
        assertTrue(JukeboxToken.verifyForSubject(
                SECRET, (String) upsertNether.fields().get("audioToken"),
                listenerId.toString(), DEPLOYMENT, audioHash1, JukeboxToken.KIND_AUDIO, System.currentTimeMillis() / 1000L
        ).valid());
        SentPacket stateNether = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, stateNether.fields().get("active"));
        assertEquals("2D", stateNether.fields().get("spatialMode"));
        assertEquals(sessionId, stateNether.fields().get("sessionId"));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId)
                && JukeboxProtocol.OP_SYNC_CLOCK.equals(p.op())
                && sessionId.equals(p.fields().get("sessionId"))));

        // 2. Nether -> End (2D -> 2D, unchanged spatialMode!): still forces UPSERT + SYNC_STATE + SYNC_CLOCK
        packets.clear();
        listenerLoc[0] = new Location(end, 0.5, 64.5, 0.5);
        protectionListener.onPlayerChangedWorld(new PlayerChangedWorldEvent(listener, nether));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_UPSERT".equals(p.op()) && Boolean.TRUE.equals(p.fields().get("syncListen"))));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()) && "2D".equals(p.fields().get("spatialMode"))));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_CLOCK.equals(p.op())));

        // 3. End -> Overworld within 48m: forces UPSERT + SYNC_STATE(3D) + SYNC_CLOCK
        packets.clear();
        listenerLoc[0] = new Location(overworld, 5.5, 64.5, 0.5);
        protectionListener.onPlayerChangedWorld(new PlayerChangedWorldEvent(listener, end));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && "SESSION_UPSERT".equals(p.op()) && Boolean.TRUE.equals(p.fields().get("syncListen"))));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()) && "3D".equals(p.fields().get("spatialMode"))));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_CLOCK.equals(p.op())));
    }

    @Test
    void startSyncListenStopsAllOwnedSessionsWhenMultiplePlacedPlaying(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, new ArrayList<>(), new ArrayList<>());

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        UUID hostId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Player host = stubPlayer(hostId, "HostAlice", new Location[]{new Location(overworld, 0.5, 64.5, 0.5)});
        Player listener = stubPlayer(listenerId, "SyncBob", new Location[]{new Location(overworld, 100.5, 64.5, 0.5)});
        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, listener));
        pm.onPlayerHello(host);
        pm.onPlayerHello(listener);

        TrackMeta hostTrack = new TrackMeta("trk_h", "a".repeat(64), "", "Host Song", "A", 60_000L, "yt:h", "opus", "", 1000L);
        TrackMeta ownTrack1 = new TrackMeta("trk_o1", "c".repeat(64), "", "Own 1", "B", 60_000L, "yt:1", "opus", "", 2000L);
        TrackMeta ownTrack2 = new TrackMeta("trk_o2", "d".repeat(64), "", "Own 2", "B", 60_000L, "yt:2", "opus", "", 3000L);
        store.addTrack(hostId, hostTrack);
        store.addTrack(listenerId, ownTrack1);
        store.addTrack(listenerId, ownTrack2);

        var hostInst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));
        var ownInst1 = reg.registerPlaced(listenerId, new JukeboxRegistry.BlockKey(overworld.getUID(), 100, 64, 0));
        var ownInst2 = reg.registerPlaced(listenerId, new JukeboxRegistry.BlockKey(overworld.getUID(), 102, 64, 0));

        assertEquals("", pm.playTrack(host, hostInst.instanceId(), "trk_h"));
        assertEquals("", pm.playTrack(listener, ownInst1.instanceId(), "trk_o1"));
        assertEquals("", pm.playTrack(listener, ownInst2.instanceId(), "trk_o2"));
        String ownSes1 = pm.findByInstance(ownInst1.instanceId()).orElseThrow().sessionId();
        String ownSes2 = pm.findByInstance(ownInst2.instanceId()).orElseThrow().sessionId();
        assertEquals(3, pm.activeSessions().size());

        packets.clear();
        var res = pm.startSyncListen(listener, hostId);
        assertTrue(res.accepted(), res.errorMessage());
        assertTrue(pm.findByOwner(listenerId).isEmpty());
        assertTrue(pm.findByInstance(ownInst1.instanceId()).isEmpty());
        assertTrue(pm.findByInstance(ownInst2.instanceId()).isEmpty());
        assertEquals(1, pm.activeSessions().size());

        List<String> stoppedIds = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && "SESSION_STOP".equals(p.op()))
                .map(p -> (String) p.fields().get("sessionId"))
                .toList();
        assertTrue(stoppedIds.contains(ownSes1));
        assertTrue(stoppedIds.contains(ownSes2));
    }

    @Test
    void directHostSwitchCleansUpPreviousHostListenersMapAndNotifiesImmediately(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, new ArrayList<>(), new ArrayList<>());

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        UUID hostAId = UUID.randomUUID();
        UUID hostBId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Player hostA = stubPlayer(hostAId, "HostA", new Location[]{new Location(overworld, 0.5, 64.5, 0.5)});
        Player hostB = stubPlayer(hostBId, "HostB", new Location[]{new Location(overworld, 200.5, 64.5, 0.5)});
        Player listener = stubPlayer(listenerId, "SyncBob", new Location[]{new Location(overworld, 10.5, 64.5, 0.5)}); // <48m to A, >48m to B
        pm.setOnlinePlayersSupplierForTesting(() -> List.of(hostA, hostB, listener));
        pm.onPlayerHello(hostA);
        pm.onPlayerHello(hostB);
        pm.onPlayerHello(listener);

        store.addTrack(hostAId, new TrackMeta("trk_a", "a".repeat(64), "", "Song A", "A", 60_000L, "yt:a", "opus", "", 1000L));
        store.addTrack(hostBId, new TrackMeta("trk_b", "c".repeat(64), "", "Song B", "B", 60_000L, "yt:b", "opus", "", 2000L));
        var instA = reg.registerPlaced(hostAId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));
        var instB = reg.registerPlaced(hostBId, new JukeboxRegistry.BlockKey(overworld.getUID(), 200, 64, 0));
        assertEquals("", pm.playTrack(hostA, instA.instanceId(), "trk_a"));
        assertEquals("", pm.playTrack(hostB, instB.instanceId(), "trk_b"));
        PlaybackSession sesA = pm.findByInstance(instA.instanceId()).orElseThrow();
        PlaybackSession sesB = pm.findByInstance(instB.instanceId()).orElseThrow();

        // Bind to HostA first
        assertTrue(pm.startSyncListen(listener, hostAId).accepted());
        assertTrue(sesA.listenersMap().containsKey(listenerId));

        // Direct switch A -> B while within 48m of A: sesA removes listenerId immediately & sends SESSION_UPSERT(syncListen=false)
        packets.clear();
        assertTrue(pm.startSyncListen(listener, hostBId).accepted());
        assertFalse(sesA.listenersMap().containsKey(listenerId));
        assertTrue(sesB.listenersMap().containsKey(listenerId));
        assertEquals(hostBId, pm.syncListenService().getHost(listenerId).orElseThrow());

        SentPacket downgradedA = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId)
                        && "SESSION_UPSERT".equals(p.op())
                        && sesA.sessionId().equals(p.fields().get("sessionId")))
                .findFirst().orElseThrow();
        assertEquals(false, downgradedA.fields().get("syncListen"));
        assertFalse(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId)
                && "SESSION_STOP".equals(p.op())
                && sesA.sessionId().equals(p.fields().get("sessionId"))));

        SentPacket upsertB = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId)
                        && "SESSION_UPSERT".equals(p.op())
                        && sesB.sessionId().equals(p.fields().get("sessionId")))
                .findFirst().orElseThrow();
        assertEquals(true, upsertB.fields().get("syncListen"));

        // Direct switch B -> A while >48m from B: sesB removes listenerId immediately & sends SESSION_STOP for B
        packets.clear();
        assertTrue(pm.startSyncListen(listener, hostAId).accepted());
        assertFalse(sesB.listenersMap().containsKey(listenerId));
        assertTrue(sesA.listenersMap().containsKey(listenerId));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId)
                && "SESSION_STOP".equals(p.op())
                && sesB.sessionId().equals(p.fields().get("sessionId"))));
        SentPacket stateA = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(sesA.sessionId(), stateA.fields().get("sessionId"));
        assertEquals("3D", stateA.fields().get("spatialMode"));
    }

    @Test
    void hostPlayTrackUpdatesSyncStateWithNewSessionIdEvenWhenSpatialModeUnchanged(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, new ArrayList<>(), new ArrayList<>());

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        UUID hostId = UUID.randomUUID();
        UUID listenerId = UUID.randomUUID();
        Player host = stubPlayer(hostId, "HostAlice", new Location[]{new Location(overworld, 0.5, 64.5, 0.5)});
        Player listener = stubPlayer(listenerId, "SyncBob", new Location[]{new Location(overworld, 150.5, 64.5, 0.5)}); // >48m -> 2D
        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, listener));
        pm.onPlayerHello(host);
        pm.onPlayerHello(listener);

        store.addTrack(hostId, new TrackMeta("trk_1", "a".repeat(64), "", "Song 1", "A", 60_000L, "yt:1", "opus", "", 1000L));
        store.addTrack(hostId, new TrackMeta("trk_2", "c".repeat(64), "", "Song 2", "A", 60_000L, "yt:2", "opus", "", 2000L));
        var inst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));

        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_1"));
        assertTrue(pm.startSyncListen(listener, hostId).accepted());
        String firstSessionId = pm.findByOwner(hostId).orElseThrow().sessionId();

        // Host switches track via playTrack (new sessionId, spatialMode remains 2D)
        packets.clear();
        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_2"));
        String secondSessionId = pm.findByOwner(hostId).orElseThrow().sessionId();
        assertNotEquals(firstSessionId, secondSessionId);

        SentPacket updatedState = packets.stream()
                .filter(p -> p.playerUuid().equals(listenerId) && JukeboxProtocol.OP_SYNC_STATE.equals(p.op()))
                .findFirst().orElseThrow();
        assertEquals(true, updatedState.fields().get("active"));
        assertEquals(secondSessionId, updatedState.fields().get("sessionId"));
        assertEquals("2D", updatedState.fields().get("spatialMode"));
        assertTrue(packets.stream().anyMatch(p -> p.playerUuid().equals(listenerId)
                && "SESSION_UPSERT".equals(p.op())
                && secondSessionId.equals(p.fields().get("sessionId"))
                && Boolean.TRUE.equals(p.fields().get("syncListen"))));
    }

    @Test
    void nonModPlayerRejectedFromSyncListenWithClearMessageAndZeroStateMutation(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        List<SentPacket> packets = new ArrayList<>();
        PlaybackManager pm = createManager(tempDir, store, reg, roster, packets, new ArrayList<>(), new ArrayList<>());

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        UUID hostId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        Player host = stubPlayer(hostId, "HostAlice", new Location[]{new Location(overworld, 0.5, 64.5, 0.5)});
        Player vanilla = stubPlayer(vanillaId, "VanillaBob", new Location[]{new Location(overworld, 100.5, 64.5, 0.5)});
        pm.setOnlinePlayersSupplierForTesting(() -> List.of(host, vanilla));
        pm.onPlayerHello(host);
        // Intentionally do NOT call onPlayerHello(vanilla)

        store.addTrack(hostId, new TrackMeta("trk_1", "a".repeat(64), "", "Song 1", "A", 60_000L, "yt:1", "opus", "", 1000L));
        var inst = reg.registerPlaced(hostId, new JukeboxRegistry.BlockKey(overworld.getUID(), 0, 64, 0));
        assertEquals("", pm.playTrack(host, inst.instanceId(), "trk_1"));

        packets.clear();
        var res = pm.startSyncListen(vanilla, hostId);
        assertFalse(res.accepted());
        assertEquals("同期聴取には FuguCompanion MOD が必要です", res.errorMessage());
        assertFalse(pm.syncListenService().isSyncing(vanillaId));
        assertTrue(pm.syncListenService().getListenersForHost(hostId).isEmpty());
        assertTrue(packets.stream().noneMatch(p -> p.playerUuid().equals(vanillaId)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> targets = (List<Map<String, Object>>) pm.buildSyncTargetsPayload(host, System.currentTimeMillis()).get("entries");
        assertTrue(targets.isEmpty());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hostViewerTargets = (List<Map<String, Object>>) pm.buildSyncTargetsPayload(vanilla, System.currentTimeMillis()).get("entries");
        assertEquals(1, hostViewerTargets.size());
        assertEquals(0, ((Number) hostViewerTargets.get(0).get("syncedCount")).intValue());
    }
}
