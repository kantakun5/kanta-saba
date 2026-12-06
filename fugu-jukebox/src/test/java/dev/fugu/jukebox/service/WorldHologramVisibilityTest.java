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
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for Visual QA R1 P1: WorldHologramService fallback displays
 * use setVisibleByDefault(false) and per-player showEntity/hideEntity so Companion MOD
 * players never see double holograms while non-MOD (vanilla) players do.
 */
class WorldHologramVisibilityTest {

    private static final class PlayerVisibilityRecorder {
        final List<Entity> hiddenCalls = new ArrayList<>();
        final List<Entity> shownCalls = new ArrayList<>();
        final Set<UUID> currentlyHidden = new HashSet<>();

        void reset() {
            hiddenCalls.clear();
            shownCalls.clear();
        }
    }

    private static Plugin stubPlugin() {
        return (Plugin) Proxy.newProxyInstance(
                WorldHologramVisibilityTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getName", "namespace" -> "fugujukebox";
                    case "isEnabled" -> true;
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static PersistentDataContainer stubPdc() {
        Map<NamespacedKey, Object> data = new HashMap<>();
        return (PersistentDataContainer) Proxy.newProxyInstance(
                WorldHologramVisibilityTest.class.getClassLoader(),
                new Class<?>[]{PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "set" -> {
                        data.put((NamespacedKey) a[0], a[2]);
                        yield null;
                    }
                    case "get" -> data.get(a[0]);
                    case "has" -> data.containsKey(a[0]);
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static <T extends Entity> T stubDisplay(
            Class<T> iface,
            World world,
            boolean[] validFlag,
            boolean[] visibleByDefaultFlag
    ) {
        UUID entityId = UUID.randomUUID();
        PersistentDataContainer pdc = stubPdc();
        return iface.cast(Proxy.newProxyInstance(
                WorldHologramVisibilityTest.class.getClassLoader(),
                new Class<?>[]{iface},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> entityId;
                    case "isValid" -> validFlag[0];
                    case "remove" -> {
                        validFlag[0] = false;
                        yield null;
                    }
                    case "getWorld" -> world;
                    case "getPersistentDataContainer" -> pdc;
                    case "setVisibleByDefault" -> {
                        visibleByDefaultFlag[0] = (Boolean) args[0];
                        yield null;
                    }
                    case "isVisibleByDefault" -> visibleByDefaultFlag[0];
                    case "teleport" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> entityId.hashCode();
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        ));
    }

    @SuppressWarnings("unchecked")
    private static World stubWorld(
            UUID uid,
            List<Entity> spawnedEntities,
            Supplier<List<Player>> playersSupplier
    ) {
        NamespacedKey key = NamespacedKey.minecraft("overworld");
        return (World) Proxy.newProxyInstance(
                WorldHologramVisibilityTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> uid;
                    case "getName" -> "world";
                    case "getKey" -> key;
                    case "isChunkLoaded" -> true;
                    case "getPlayers" -> playersSupplier.get();
                    case "spawn" -> {
                        Class<?> clazz = (Class<?>) args[1];
                        boolean[] validFlag = {false};
                        boolean[] visibleByDefaultFlag = {true};
                        Entity spawned;
                        if (ItemDisplay.class.isAssignableFrom(clazz)) {
                            spawned = stubDisplay(ItemDisplay.class, (World) proxy, validFlag, visibleByDefaultFlag);
                        } else if (TextDisplay.class.isAssignableFrom(clazz)) {
                            spawned = stubDisplay(TextDisplay.class, (World) proxy, validFlag, visibleByDefaultFlag);
                        } else {
                            throw new IllegalArgumentException("Unsupported entity class: " + clazz);
                        }
                        if (args.length >= 3 && args[2] instanceof Consumer<?> consumer) {
                            ((Consumer<Entity>) consumer).accept(spawned);
                        }
                        validFlag[0] = true;
                        spawnedEntities.add(spawned);
                        yield spawned;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uid.hashCode();
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static Player stubPlayer(UUID uid, String name, World world, PlayerVisibilityRecorder rec) {
        Location loc = new Location(world, 2.0, 64.0, 2.0);
        return (Player) Proxy.newProxyInstance(
                WorldHologramVisibilityTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "hasPermission" -> false;
                    case "hideEntity" -> {
                        Entity target = (Entity) args[1];
                        rec.hiddenCalls.add(target);
                        rec.currentlyHidden.add(target.getUniqueId());
                        yield null;
                    }
                    case "showEntity" -> {
                        Entity target = (Entity) args[1];
                        rec.shownCalls.add(target);
                        rec.currentlyHidden.remove(target.getUniqueId());
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uid.hashCode();
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static PlaybackSession sampleSession(UUID worldId, UUID ownerId) {
        TrackMeta track = new TrackMeta("trk_1", "a".repeat(64), "", "Sky Song", "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        return new PlaybackSession(
                "ses_holo_1", UUID.randomUUID(), ownerId, "Host", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, System.currentTimeMillis(), 0L, false,
                DefaultEqProfiles.FLAT, 1L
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
    void nonModShownOnceWithoutSpamAndModPlayerNeverShown() {
        Plugin plugin = stubPlugin();
        UUID modId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        Set<UUID> modPlayers = new HashSet<>(Set.of(modId));

        WorldHologramService holo = new WorldHologramService(plugin, true, modPlayers::contains);
        List<Entity> spawned = new ArrayList<>();
        UUID worldId = UUID.randomUUID();
        AtomicReference<List<Player>> worldPlayers = new AtomicReference<>(List.of());
        World world = stubWorld(worldId, spawned, worldPlayers::get);
        holo.setWorldLookupForTesting(id -> worldId.equals(id) ? world : null);

        PlayerVisibilityRecorder modRec = new PlayerVisibilityRecorder();
        PlayerVisibilityRecorder vanillaRec = new PlayerVisibilityRecorder();
        Player modPlayer = stubPlayer(modId, "ModPlayer", world, modRec);
        Player vanillaPlayer = stubPlayer(vanillaId, "VanillaPlayer", world, vanillaRec);
        worldPlayers.set(List.of(modPlayer, vanillaPlayer));

        PlaybackSession session = sampleSession(worldId, modId);

        // Tick 1: spawns ItemDisplay + TextDisplay with visibleByDefault=false
        holo.updateForSession(session);
        assertEquals(2, spawned.size());
        assertInstanceOf(ItemDisplay.class, spawned.get(0));
        assertInstanceOf(TextDisplay.class, spawned.get(1));
        assertFalse(spawned.get(0).isVisibleByDefault());
        assertFalse(spawned.get(1).isVisibleByDefault());

        // (a) Non-MOD player receives showEntity for both ItemDisplay and TextDisplay
        assertEquals(2, vanillaRec.shownCalls.size());
        assertTrue(vanillaRec.shownCalls.containsAll(spawned));
        assertTrue(vanillaRec.hiddenCalls.isEmpty());

        // (b) Companion MOD player does NOT receive showEntity (nor redundant hideEntity)
        assertTrue(modRec.shownCalls.isEmpty());
        assertTrue(modRec.hiddenCalls.isEmpty());

        // (a) Subsequent ticks do NOT repeatedly spam showEntity while already visible
        vanillaRec.reset();
        modRec.reset();
        holo.updateForSession(session);
        holo.updateForSession(session);
        assertTrue(vanillaRec.shownCalls.isEmpty(), "showEntity must not be spammed on subsequent ticks");
        assertTrue(vanillaRec.hiddenCalls.isEmpty());
        assertTrue(modRec.shownCalls.isEmpty());
        assertTrue(modRec.hiddenCalls.isEmpty());
    }

    @Test
    void nonModTransitionToModViaHelloHidesDisplaysAndQuitCleansTracking() {
        Plugin plugin = stubPlugin();
        UUID transitioningId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        Set<UUID> modPlayers = new HashSet<>();

        WorldHologramService holo = new WorldHologramService(plugin, true, modPlayers::contains);
        List<Entity> spawned = new ArrayList<>();
        UUID worldId = UUID.randomUUID();
        AtomicReference<List<Player>> worldPlayers = new AtomicReference<>(List.of());
        World world = stubWorld(worldId, spawned, worldPlayers::get);
        holo.setWorldLookupForTesting(id -> worldId.equals(id) ? world : null);

        PlayerVisibilityRecorder transRec = new PlayerVisibilityRecorder();
        PlayerVisibilityRecorder vanillaRec = new PlayerVisibilityRecorder();
        Player transPlayer = stubPlayer(transitioningId, "LateHelloUser", world, transRec);
        Player vanillaPlayer = stubPlayer(vanillaId, "VanillaUser", world, vanillaRec);
        worldPlayers.set(List.of(transPlayer, vanillaPlayer));

        PlaybackSession session = sampleSession(worldId, vanillaId);

        // Tick 1 before HELLO: transitioning player is treated as non-MOD and shown displays
        holo.updateForSession(session);
        assertEquals(2, transRec.shownCalls.size());
        assertEquals(2, vanillaRec.shownCalls.size());

        // (c) HELLO arrives after join: syncVisibilityForPlayer(player, true) hides both displays
        transRec.reset();
        vanillaRec.reset();
        modPlayers.add(transitioningId);
        holo.syncVisibilityForPlayer(transPlayer, true);
        assertEquals(2, transRec.hiddenCalls.size());
        assertTrue(transRec.hiddenCalls.containsAll(spawned));
        assertTrue(transRec.shownCalls.isEmpty());
        assertTrue(vanillaRec.hiddenCalls.isEmpty());

        // Subsequent ticks do NOT re-show or re-hide
        transRec.reset();
        holo.updateForSession(session);
        assertTrue(transRec.shownCalls.isEmpty());
        assertTrue(transRec.hiddenCalls.isEmpty());

        // (d) onPlayerQuit removes tracked visibility cleanly so rejoining as non-MOD shows again
        vanillaRec.reset();
        holo.onPlayerQuit(vanillaId);
        // Verify syncVisibilityForPlayers(false) immediately shows again (tracking was removed by onPlayerQuit)
        holo.syncVisibilityForPlayers(List.of(transPlayer, vanillaPlayer), modPlayers::contains);
        assertEquals(2, vanillaRec.shownCalls.size());
        assertTrue(vanillaRec.shownCalls.containsAll(spawned));
        assertTrue(transRec.shownCalls.isEmpty());
        assertTrue(transRec.hiddenCalls.isEmpty());
    }

    @Test
    void syncVisibilityForPlayerRespectsWorldAndEntityValidity() {
        Plugin plugin = stubPlugin();
        WorldHologramService holo = new WorldHologramService(plugin, true);
        List<Entity> spawned = new ArrayList<>();
        UUID worldAId = UUID.randomUUID();
        UUID worldBId = UUID.randomUUID();
        World worldA = stubWorld(worldAId, spawned, List::of);
        World worldB = stubWorld(worldBId, new ArrayList<>(), List::of);
        holo.setWorldLookupForTesting(id -> worldAId.equals(id) ? worldA : null);

        PlaybackSession session = sampleSession(worldAId, UUID.randomUUID());
        holo.updateForSession(session);
        assertEquals(2, spawned.size());

        PlayerVisibilityRecorder otherWorldRec = new PlayerVisibilityRecorder();
        Player otherWorldPlayer = stubPlayer(UUID.randomUUID(), "NetherUser", worldB, otherWorldRec);
        holo.syncVisibilityForPlayer(otherWorldPlayer, false);
        assertTrue(otherWorldRec.shownCalls.isEmpty(), "Must not show entities from another world");

        PlayerVisibilityRecorder sameWorldRec = new PlayerVisibilityRecorder();
        Player sameWorldPlayer = stubPlayer(UUID.randomUUID(), "OverworldUser", worldA, sameWorldRec);
        holo.syncVisibilityForPlayer(sameWorldPlayer, false);
        assertEquals(2, sameWorldRec.shownCalls.size());

        // Invalidate entities and ensure syncVisibilityForPlayer(true) does not hide invalid entities
        sameWorldRec.reset();
        spawned.forEach(Entity::remove);
        holo.syncVisibilityForPlayer(sameWorldPlayer, true);
        assertTrue(sameWorldRec.hiddenCalls.isEmpty());
    }

    @Test
    void playbackManagerWiresJoinHelloQuitAndPreservesBackpackDisplays(@TempDir Path tempDir) throws Exception {
        Plugin plugin = stubPlugin();
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        WorldHologramService holo = new WorldHologramService(plugin, true);

        List<Entity> spawned = new ArrayList<>();
        UUID worldId = UUID.randomUUID();
        AtomicReference<List<Player>> worldPlayers = new AtomicReference<>(List.of());
        World world = stubWorld(worldId, spawned, worldPlayers::get);
        holo.setWorldLookupForTesting(id -> worldId.equals(id) ? world : null);

        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                holo, new MobHeadbangService(cfg, store), null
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

        UUID modId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        PlayerVisibilityRecorder modRec = new PlayerVisibilityRecorder();
        PlayerVisibilityRecorder vanillaRec = new PlayerVisibilityRecorder();
        Player modPlayer = stubPlayer(modId, "ModUser", world, modRec);
        Player vanillaPlayer = stubPlayer(vanillaId, "VanillaUser", world, vanillaRec);
        List<Player> bothPlayers = List.of(modPlayer, vanillaPlayer);
        worldPlayers.set(bothPlayers);
        pm.setOnlinePlayersSupplierForTesting(() -> bothPlayers);

        // Unrelated display (e.g. BackpackService back ItemDisplay) must never be hidden by WorldHologramService
        ItemDisplay backpackDisplay = stubDisplay(ItemDisplay.class, world, new boolean[]{true}, new boolean[]{true});

        PlaybackSession session = sampleSession(worldId, modId);
        pm.putSessionForTesting(session);

        // Tick 1 before HELLO: both players are treated as non-MOD until HELLO arrives
        pm.tick10Hz();
        assertEquals(2, spawned.size());
        assertEquals(2, modRec.shownCalls.size());
        assertEquals(2, vanillaRec.shownCalls.size());

        // HELLO arrives for modPlayer: displays hidden immediately
        modRec.reset();
        vanillaRec.reset();
        pm.onPlayerHello(modPlayer);
        assertEquals(2, modRec.hiddenCalls.size());
        assertTrue(modRec.currentlyHidden.containsAll(spawned.stream().map(Entity::getUniqueId).toList()));
        assertFalse(modRec.currentlyHidden.contains(backpackDisplay.getUniqueId()));
        assertTrue(vanillaRec.hiddenCalls.isEmpty());

        // Subsequent 10Hz ticks neither re-show modPlayer nor spam vanillaPlayer
        modRec.reset();
        vanillaRec.reset();
        pm.tick10Hz();
        assertTrue(modRec.shownCalls.isEmpty());
        assertTrue(modRec.hiddenCalls.isEmpty());
        assertTrue(vanillaRec.shownCalls.isEmpty());
        assertTrue(vanillaRec.hiddenCalls.isEmpty());

        // Quit cleans up modPlayer's HELLO + hologram tracking; rejoining starts fresh as non-MOD until HELLO
        pm.onPlayerQuit(modId);
        modRec.reset();
        pm.onPlayerJoin(modPlayer);
        assertEquals(2, modRec.shownCalls.size());
        assertFalse(modRec.currentlyHidden.contains(backpackDisplay.getUniqueId()));
    }

    @Test
    void nullPluginAndNonBukkitEnvironmentAreSafeNoOps() {
        World world = stubWorld(UUID.randomUUID(), new ArrayList<>(), List::of);
        PlayerVisibilityRecorder rec = new PlayerVisibilityRecorder();
        Player player = stubPlayer(UUID.randomUUID(), "Tester", world, rec);
        PlaybackSession session = sampleSession(world.getUID(), player.getUniqueId());

        WorldHologramService nullPluginHolo = new WorldHologramService(null, true);
        assertDoesNotThrow(() -> nullPluginHolo.updateForSession(session));
        assertDoesNotThrow(() -> nullPluginHolo.syncVisibilityForPlayer(player, true));
        assertDoesNotThrow(() -> nullPluginHolo.onPlayerQuit(player.getUniqueId()));
        assertEquals(0, nullPluginHolo.sweepOrphans(Set.of()));
        assertEquals(0, nullPluginHolo.forceCleanupAllTaggedDisplays());
        assertTrue(rec.hiddenCalls.isEmpty());
        assertTrue(rec.shownCalls.isEmpty());

        WorldHologramService noBukkitHolo = new WorldHologramService(stubPlugin(), true);
        assertDoesNotThrow(() -> noBukkitHolo.updateForSession(session));
        assertDoesNotThrow(() -> noBukkitHolo.syncVisibilityForPlayer(player, true));
        assertTrue(noBukkitHolo.activeHologramInstanceIds().isEmpty());
    }
}
