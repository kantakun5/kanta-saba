package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests JB-30 (remote & cross-world GRAB_TRACK denial even with explicit sessionId/ownerUuid)
 * and cross-module wire world-key emission in SESSION_UPSERT (world.getKey().asString()).
 */
class PlaybackManagerWireAndAuthTest {

    private static World stubWorld(UUID uid, String name, String keyPath) {
        NamespacedKey key = NamespacedKey.minecraft(keyPath);
        return (World) Proxy.newProxyInstance(
                PlaybackManagerWireAndAuthTest.class.getClassLoader(),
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

    private static Player stubPlayer(UUID uid, String name, World world, double x, double y, double z) {
        Location loc = new Location(world, x, y, z);
        return (Player) Proxy.newProxyInstance(
                PlaybackManagerWireAndAuthTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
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
                "test-secret-0123456789", false, true, false,
                "deploy-test", tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
    }

    @Test
    void grabFromSessionDeniesOutOfRangeAndCrossWorldEvenWithExplicitSessionIdOrOwner_JB30(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        org.bukkit.plugin.Plugin plugin = (org.bukkit.plugin.Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{org.bukkit.plugin.Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );

        UUID overworldId = UUID.randomUUID();
        UUID netherId = UUID.randomUUID();
        World overworld = stubWorld(overworldId, "world", "overworld");
        World nether = stubWorld(netherId, "world_nether", "the_nether");

        UUID ownerId = UUID.randomUUID();
        TrackMeta track = new TrackMeta("trk_1", "a".repeat(64), "b".repeat(64), "Secret Song", "Artist", 180_000L, "yt:1", "opus", "itunes-JP", 1000L);
        PlaybackSession session = new PlaybackSession(
                "ses_target1", UUID.randomUUID(), ownerId, "Alice", PlaybackSession.Mode.PLACED,
                overworldId, PlaybackManager.worldKeyString(overworld), 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, System.currentTimeMillis(), 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        pm.putSessionForTesting(session);

        // 1. Out-of-range player (100 blocks away > 48 maxRange) with explicit sessionId -> DENIED
        UUID farId = UUID.randomUUID();
        Player farPlayer = stubPlayer(farId, "FarBob", overworld, 100.5, 64.5, 0.5);
        assertFalse(pm.canPlayerGrab(farPlayer, "ses_target1", null));
        assertFalse(pm.canPlayerGrab(farPlayer, "", ownerId));
        assertFalse(pm.grabFromSession(farPlayer, "ses_target1", null, false).isEmpty());
        assertFalse(pm.grabFromSession(farPlayer, "", ownerId, false).isEmpty());
        assertTrue(store.listTracks(farId).isEmpty());

        // 2. Cross-world player at exact same coordinates (0.5, 64.5, 0.5) in the_nether -> DENIED
        UUID netherPlayerId = UUID.randomUUID();
        Player netherPlayer = stubPlayer(netherPlayerId, "NetherEve", nether, 0.5, 64.5, 0.5);
        assertFalse(pm.canPlayerGrab(netherPlayer, "ses_target1", null));
        assertFalse(pm.canPlayerGrab(netherPlayer, "", ownerId));
        assertFalse(pm.grabFromSession(netherPlayer, "ses_target1", null, false).isEmpty());
        assertFalse(pm.grabFromSession(netherPlayer, "", ownerId, false).isEmpty());
        assertTrue(store.listTracks(netherPlayerId).isEmpty());

        // 3. Same-world in-range player (20 blocks away <= 48 maxRange) -> ALLOWED
        UUID nearId = UUID.randomUUID();
        Player nearPlayer = stubPlayer(nearId, "NearCharlie", overworld, 20.5, 64.5, 0.5);
        assertTrue(pm.canPlayerGrab(nearPlayer, "ses_target1", null));
        assertEquals("", pm.grabFromSession(nearPlayer, "ses_target1", null, false));
        assertEquals(1, store.listTracks(nearId).size());
        assertEquals("Secret Song", store.listTracks(nearId).get(0).title());
    }

    @Test
    void sessionUpsertEmitsCanonicalWorldNamespacedKey(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        org.bukkit.plugin.Plugin plugin = (org.bukkit.plugin.Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{org.bukkit.plugin.Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );

        Map<String, Object> lastUpsert = new LinkedHashMap<>();
        pm.setPacketSender(new JukeboxPacketSender() {
            @Override public boolean hasCompletedHello(UUID playerUuid) { return true; }
            @Override public void sendEnvelope(Player player, String op, Map<String, Object> fields) {
                if ("SESSION_UPSERT".equals(op)) {
                    lastUpsert.clear();
                    lastUpsert.putAll(fields);
                }
            }
            @Override public void sendRawFrame(Player player, byte[] rawBytes) {}
            @Override public void sendToast(Player player, String level, String message) {}
            @Override public void sendSettingsSync(Player player, long ackSeq) {}
            @Override public void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab) {}
            @Override public void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle) {}
            @Override public void sendLibraryPage(Player player, int page) {}
        });

        World overworld = stubWorld(UUID.randomUUID(), "world", "overworld");
        World nether = stubWorld(UUID.randomUUID(), "world_nether", "the_nether");
        assertEquals("minecraft:overworld", PlaybackManager.worldKeyString(overworld));
        assertEquals("minecraft:the_nether", PlaybackManager.worldKeyString(nether));

        Player listener = stubPlayer(UUID.randomUUID(), "Listener", overworld, 0.5, 64.5, 0.5);
        TrackMeta track = new TrackMeta("trk_w", "c".repeat(64), "", "Overworld Song", "A", 120_000L, "yt:w", "opus", "", 1000L);
        PlaybackSession s = new PlaybackSession(
                "ses_ow", UUID.randomUUID(), UUID.randomUUID(), "Alice", PlaybackSession.Mode.PLACED,
                overworld.getUID(), PlaybackManager.worldKeyString(overworld), 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, System.currentTimeMillis(), 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        pm.sendSessionUpsert(listener, s, System.currentTimeMillis());
        assertEquals("minecraft:overworld", lastUpsert.get("world"));
    }
}
