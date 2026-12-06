package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlaybackManagerModRosterTest {
    private static World stubWorld(UUID uid) {
        NamespacedKey key = NamespacedKey.minecraft("overworld");
        return (World) Proxy.newProxyInstance(
                PlaybackManagerModRosterTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> uid;
                    case "getName" -> "world";
                    case "getKey" -> key;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uid.hashCode();
                    default -> null;
                }
        );
    }

    private static Player stubPlayer(UUID uid, String name, World world, List<String> chatMessages) {
        Location loc = new Location(world, 2.0, 64.0, 2.0);
        return (Player) Proxy.newProxyInstance(
                PlaybackManagerModRosterTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "hasPermission" -> false;
                    case "sendMessage" -> {
                        if (args != null && args.length > 0 && args[0] instanceof Component c) {
                            chatMessages.add(PlainTextComponentSerializer.plainText().serialize(c));
                        }
                        yield null;
                    }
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
    void tabRosterIncludesOnlyHelloPlayersAndNotifiesNonModOncePerSession(@TempDir Path tempDir) throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        ListeningRosterService roster = new ListeningRosterService();
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), roster,
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );
        pm.setPacketSender(new JukeboxPacketSender() {
            @Override public boolean hasCompletedHello(UUID playerUuid) { return pm.isCompanionHelloPlayer(playerUuid); }
            @Override public void sendEnvelope(Player player, String op, Map<String, Object> fields) {}
            @Override public void sendRawFrame(Player player, byte[] rawBytes) {}
            @Override public void sendToast(Player player, String level, String message) {}
            @Override public void sendLibraryPage(Player player, int page) {}
            @Override public void sendSettingsSync(Player player, long ackSeq) {}
            @Override public void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab) {}
            @Override public void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle) {}
        });

        World world = stubWorld(UUID.randomUUID());
        UUID modId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        List<String> modChat = new ArrayList<>();
        List<String> vanillaChat = new ArrayList<>();
        Player modPlayer = stubPlayer(modId, "ModUser", world, modChat);
        Player vanillaPlayer = stubPlayer(vanillaId, "VanillaUser", world, vanillaChat);

        pm.setOnlinePlayersSupplierForTesting(() -> List.of(modPlayer, vanillaPlayer));

        TrackMeta track = new TrackMeta("trk_1", "a".repeat(64), "", "Sky Song", "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        PlaybackSession session = new PlaybackSession(
                "ses_mod_1", UUID.randomUUID(), modId, "ModUser", PlaybackSession.Mode.PLACED,
                world.getUID(), "minecraft:overworld", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, System.currentTimeMillis(), 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        pm.putSessionForTesting(session);

        // Mark ONLY modPlayer as HELLO-completed
        pm.onPlayerHello(modPlayer);

        // Run several 10Hz ticks
        for (int i = 0; i < 10; i++) {
            pm.tick10Hz();
        }

        // TAB roster must ONLY include modPlayer, never vanillaPlayer
        assertTrue(roster.get(modId).isPresent());
        assertTrue(roster.get(vanillaId).isEmpty());
        assertEquals(1, roster.entries().size());

        // Non-MOD player notified ONCE per session (no per-tick spam!)
        assertEquals(1, vanillaChat.size());
        assertEquals(PlaybackManager.NON_MOD_NEARBY_NOTICE, vanillaChat.get(0));
        assertTrue(modChat.isEmpty());

        // On quit, modPlayer is removed from HELLO set and TAB roster
        pm.onPlayerQuit(modId);
        assertFalse(pm.isCompanionHelloPlayer(modId));
        pm.rebuildRoster(System.currentTimeMillis());
        assertTrue(roster.entries().isEmpty());
    }
}
