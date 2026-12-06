package dev.fugu.jukebox.net;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.service.BackpackService;
import dev.fugu.jukebox.service.ListeningRosterService;
import dev.fugu.jukebox.service.MobHeadbangService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.VanillaDiscCoordinator;
import dev.fugu.jukebox.service.WorldHologramService;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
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

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JukeboxChannelHandlerToastTest {
    private static Plugin stubPlugin() {
        return (Plugin) Proxy.newProxyInstance(
                JukeboxChannelHandlerToastTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "namespace" -> "fugujukebox";
                    case "isEnabled" -> true;
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static World stubWorldWithJukebox(UUID worldId, int x, int y, int z) {
        NamespacedKey key = NamespacedKey.minecraft("overworld");
        Block block = (Block) Proxy.newProxyInstance(
                JukeboxChannelHandlerToastTest.class.getClassLoader(),
                new Class<?>[]{Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> Material.JUKEBOX;
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    default -> null;
                }
        );
        return (World) Proxy.newProxyInstance(
                JukeboxChannelHandlerToastTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "world";
                    case "getKey" -> key;
                    case "getBlockAt" -> block;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> worldId.hashCode();
                    default -> null;
                }
        );
    }

    private static Player stubPlayer(UUID uid, String name, World world, List<String> s2cJsonOut) {
        Location loc = new Location(world, 0.5, 64.5, 0.5);
        return (Player) Proxy.newProxyInstance(
                JukeboxChannelHandlerToastTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "hasPermission" -> false;
                    case "sendPluginMessage" -> {
                        if (args.length >= 3 && JukeboxProtocol.CHANNEL_S2C.equals(args[1]) && args[2] instanceof byte[] bytes) {
                            JukeboxProtocol.Envelope env = JukeboxProtocol.decodeEnvelope(bytes);
                            if ("TOAST".equals(env.op())) {
                                s2cJsonOut.add(String.valueOf(env.payload().get("message")));
                            }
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
    void unauthorizedControlAndInteractSendJapaneseToastInsteadOfSilentDrop(@TempDir Path tempDir) throws Exception {
        Plugin plugin = stubPlugin();
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        VanillaDiscCoordinator disc = new VanillaDiscCoordinator();
        WorldHologramService holo = new WorldHologramService(plugin, false);
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, disc, new ListeningRosterService(), holo, new MobHeadbangService(cfg, store), null
        );
        BackpackService bp = new BackpackService(plugin, reg, pm, disc, holo, null);
        CoverArtService cover = new CoverArtService(store, null);
        try (YtDlpIngestService ingest = new YtDlpIngestService(
                cfg, store, new QuotaManager(10_000_000L, 50_000_000L, 100_000_000L),
                cover, tempDir.resolve("tmp"), null, (u, j, s, m, t) -> {}, (u, tr, a) -> {})) {
            JukeboxChannelHandler handler = new JukeboxChannelHandler(
                    plugin, cfg, store, reg, pm, bp, ingest, cover, () -> 0, null
            );

            UUID worldId = UUID.randomUUID();
            World world = stubWorldWithJukebox(worldId, 1, 64, 1);
            UUID ownerId = UUID.randomUUID();
            JukeboxInstance ownerJb = reg.registerPlaced(ownerId, new BlockKey(worldId, 1, 64, 1));

            UUID guestId = UUID.randomUUID();
            List<String> toasts = new ArrayList<>();
            Player guest = stubPlayer(guestId, "Guest", world, toasts);
            handler.setPlayerLookupForTesting(id -> guestId.equals(id) ? guest : null);

            // 1. Guest completes HELLO so TOAST frames can be sent
            handler.handleInbound(guestId, false, JukeboxProtocol.encodeEnvelope("HELLO", Map.of("clientVersion", "1")), 1000L);
            assertTrue(handler.hasCompletedHello(guestId));

            // 2. Guest tries to STOP owner's jukebox -> UNAUTHORIZED toast
            byte[] controlStop = JukeboxProtocol.encodeEnvelope("CONTROL", Map.of(
                    "action", "STOP",
                    "positionMs", 0,
                    "instanceId", ownerJb.instanceId().toString()
            ));
            handler.handleInbound(guestId, false, controlStop, 1010L);
            assertEquals(1, toasts.size());
            assertTrue(toasts.get(0).contains("聴取専用"));

            // 3. Guest tries Ctrl+Shift+Left-Click (TOGGLE_BACKPACK) on owner's block -> UNAUTHORIZED toast
            byte[] toggleBp = JukeboxProtocol.encodeEnvelope("INTERACT_JUKEBOX", Map.of(
                    "action", "TOGGLE_BACKPACK",
                    "world", "minecraft:overworld",
                    "x", 1,
                    "y", 64,
                    "z", 1
            ));
            handler.handleInbound(guestId, false, toggleBp, 1020L);
            assertEquals(2, toasts.size());
            assertTrue(toasts.get(1).contains("聴取専用"));

            // 4. Cover visibility denial does NOT spam user with toast
            assertTrue(JukeboxChannelHandler.rejectionToastFor(
                    ProtocolAuthRouter.RouteResult.reject(ProtocolAuthRouter.RejectCode.UNAUTHORIZED, "cover_not_visible")
            ).isEmpty());
        }
    }

    @Test
    void missingUsePermissionSendsDirectJapaneseNoticeEvenBeforeHelloWithTwoSecondRateLimit(@TempDir Path tempDir)
            throws Exception {
        Plugin plugin = stubPlugin();
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        VanillaDiscCoordinator disc = new VanillaDiscCoordinator();
        WorldHologramService holo = new WorldHologramService(plugin, false);
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, disc, new ListeningRosterService(), holo, new MobHeadbangService(cfg, store), null
        );
        BackpackService bp = new BackpackService(plugin, reg, pm, disc, holo, null);
        CoverArtService cover = new CoverArtService(store, null);
        try (YtDlpIngestService ingest = new YtDlpIngestService(
                cfg, store, new QuotaManager(10_000_000L, 50_000_000L, 100_000_000L),
                cover, tempDir.resolve("tmp"), null, (u, j, s, m, t) -> {}, (u, tr, a) -> {})) {
            JukeboxChannelHandler handler = new JukeboxChannelHandler(
                    plugin, cfg, store, reg, pm, bp, ingest, cover, () -> 0, null
            );

            UUID worldId = UUID.randomUUID();
            World world = stubWorldWithJukebox(worldId, 1, 64, 1);
            UUID noPermId = UUID.randomUUID();
            List<String> chatMessages = new ArrayList<>();
            Location loc = new Location(world, 0.5, 64.5, 0.5);
            Player noPermPlayer = (Player) Proxy.newProxyInstance(
                    JukeboxChannelHandlerToastTest.class.getClassLoader(),
                    new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> noPermId;
                        case "getName" -> "NoPerm";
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

            assertFalse(handler.hasCompletedHello(noPermId));
            byte[] keyAction = JukeboxProtocol.encodeEnvelope("KEY_ACTION", Map.of("action", "PLAY_PAUSE"));
            handler.onPluginMessageReceived(JukeboxProtocol.CHANNEL_C2S, noPermPlayer, keyAction);
            assertFalse(handler.hasCompletedHello(noPermId));
            assertEquals(1, chatMessages.size());
            assertEquals(JukeboxChannelHandler.NO_PERMISSION_MESSAGE, chatMessages.get(0));
            assertEquals("ジュークボックスの操作権限がありません（fugujukebox.use）", chatMessages.get(0));

            // Immediate repeat via onPluginMessageReceived is suppressed by 2-second rate limit
            handler.onPluginMessageReceived(JukeboxProtocol.CHANNEL_C2S, noPermPlayer, keyAction);
            assertEquals(1, chatMessages.size());

            // Deterministic 2s rate-limit verification
            UUID timedId = UUID.randomUUID();
            List<String> timedMessages = new ArrayList<>();
            Player timedPlayer = (Player) Proxy.newProxyInstance(
                    JukeboxChannelHandlerToastTest.class.getClassLoader(),
                    new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> timedId;
                        case "isOnline" -> true;
                        case "hasPermission" -> false;
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof Component c) {
                                timedMessages.add(PlainTextComponentSerializer.plainText().serialize(c));
                            }
                            yield null;
                        }
                        default -> method.getReturnType() == boolean.class ? false : null;
                    }
            );
            assertTrue(handler.notifyNoPermission(timedPlayer, 10_000L));
            assertFalse(handler.notifyNoPermission(timedPlayer, 11_999L));
            assertTrue(handler.notifyNoPermission(timedPlayer, 12_000L));
            assertEquals(2, timedMessages.size());

            handler.onPlayerDisconnect(timedId);
            assertTrue(handler.notifyNoPermission(timedPlayer, 12_100L));
            assertEquals(3, timedMessages.size());
        }
    }
}
