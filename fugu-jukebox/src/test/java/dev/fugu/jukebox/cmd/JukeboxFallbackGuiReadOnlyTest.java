package dev.fugu.jukebox.cmd;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.service.ListeningRosterService;
import dev.fugu.jukebox.service.MobHeadbangService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.VanillaDiscCoordinator;
import dev.fugu.jukebox.service.WorldHologramService;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JukeboxFallbackGuiReadOnlyTest {
    private static final class StubItemStack extends ItemStack {
        final Material material;
        final ItemMeta meta;

        StubItemStack(Material material, String title) {
            super();
            this.material = material;
            this.meta = (ItemMeta) Proxy.newProxyInstance(
                    JukeboxFallbackGuiReadOnlyTest.class.getClassLoader(),
                    new Class<?>[]{ItemMeta.class},
                    (p, m, a) -> switch (m.getName()) {
                        case "displayName" -> Component.text(title);
                        default -> null;
                    }
            );
        }

        @Override public Material getType() { return material; }
        @Override public ItemMeta getItemMeta() { return meta; }
    }

    private static JukeboxFallbackGui.UiToolkit stubToolkit(Map<Integer, String> slotTitlesOut) {
        return new JukeboxFallbackGui.UiToolkit() {
            @Override
            public Inventory createInventory(InventoryHolder holder, int size, Component title) {
                return (Inventory) Proxy.newProxyInstance(
                        JukeboxFallbackGuiReadOnlyTest.class.getClassLoader(),
                        new Class<?>[]{Inventory.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getHolder" -> holder;
                            case "getSize" -> size;
                            case "getType" -> InventoryType.CHEST;
                            case "setItem" -> {
                                if (args.length >= 2 && args[0] instanceof Integer idx && args[1] instanceof StubItemStack st) {
                                    slotTitlesOut.put(idx, PlainTextComponentSerializer.plainText().serialize(st.meta.displayName()));
                                }
                                yield null;
                            }
                            default -> defaultReturn(method.getReturnType());
                        }
                );
            }

            @Override
            public ItemStack createButton(Material mat, String title, List<String> loreLines, NamedTextColor color) {
                return new StubItemStack(mat, title);
            }
        };
    }

    private static InventoryView stubView(Inventory top, Player player) {
        return (InventoryView) Proxy.newProxyInstance(
                JukeboxFallbackGuiReadOnlyTest.class.getClassLoader(),
                new Class<?>[]{InventoryView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> top;
                    case "getInventory" -> top;
                    case "getPlayer" -> player;
                    case "getType" -> InventoryType.CHEST;
                    case "convertSlot" -> args[0];
                    case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        return null;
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
    void guestNonOwnerOpeningOtherJukeboxNeverTriggersOwnBackpackFallback(@TempDir Path tempDir) throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );
        JukeboxFallbackGui gui = new JukeboxFallbackGui(store, pm, reg);

        UUID worldId = UUID.randomUUID();
        NamespacedKey key = NamespacedKey.minecraft("overworld");
        World world = (World) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{World.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "world";
                    case "getKey" -> key;
                    default -> null;
                }
        );

        UUID ownerId = UUID.randomUUID();
        JukeboxInstance ownerInst = reg.registerPlaced(ownerId, new BlockKey(worldId, 5, 64, 5));

        // Guest ALSO carries their own backpack jukebox AND owns tracks/albums in their library!
        UUID guestId = UUID.randomUUID();
        reg.createCarried(guestId);
        TrackMeta guestTrack = new TrackMeta("trk_guest", "a".repeat(64), "", "Guest Song", "Artist", 120_000L, "yt:g", "opus", "", 1000L);
        store.addTrack(guestId, guestTrack);
        Album guestAlbum = store.createAlbum(guestId, "Guest Album", List.of("trk_guest"));
        assertNotNull(guestAlbum);

        List<String> messages = new ArrayList<>();
        Location guestLoc = new Location(world, 6.0, 64.0, 5.0);
        Player guest = (Player) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> guestId;
                    case "getName" -> "Guest";
                    case "getWorld" -> world;
                    case "getLocation" -> guestLoc;
                    case "hasPermission" -> false;
                    case "sendMessage" -> {
                        if (a != null && a.length > 0 && a[0] instanceof Component c) {
                            messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                        }
                        yield null;
                    }
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );

        // 1. Open TRACKS page for owner's instance as guest
        Map<Integer, String> trackSlots = new HashMap<>();
        JukeboxFallbackGui.GuiHolder trackHolder =
                gui.buildPage(guest, JukeboxFallbackGui.Page.TRACKS, ownerInst.instanceId(), stubToolkit(trackSlots));
        assertFalse(trackHolder.owner);
        assertTrue(trackHolder.title.contains("聴取専用"));
        assertEquals("聴取専用", trackSlots.get(49));

        // Click slot 0 (guest's own track) -> MUST NOT play on guest's backpack!
        gui.onInventoryClick(new InventoryClickEvent(
                stubView(trackHolder.getInventory(), guest),
                InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL
        ));
        assertTrue(pm.activeSessions().isEmpty(), "Guest must never start playback on own JB from foreign GUI");
        assertTrue(messages.stream().anyMatch(s -> s.contains(JukeboxFallbackGui.READ_ONLY_MESSAGE)));

        // 2. Open ALBUMS page for owner's instance as guest and click slot 0
        messages.clear();
        Map<Integer, String> albumSlots = new HashMap<>();
        JukeboxFallbackGui.GuiHolder albumHolder =
                gui.buildPage(guest, JukeboxFallbackGui.Page.ALBUMS, ownerInst.instanceId(), stubToolkit(albumSlots));
        assertFalse(albumHolder.owner);
        assertTrue(albumHolder.title.contains("聴取専用"));
        gui.onInventoryClick(new InventoryClickEvent(
                stubView(albumHolder.getInventory(), guest),
                InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL
        ));
        assertTrue(pm.activeSessions().isEmpty(), "Guest must never start album playback on own JB from foreign GUI");
        assertTrue(messages.stream().anyMatch(s -> s.contains(JukeboxFallbackGui.READ_ONLY_MESSAGE)));

        // 3. Direct PlaybackManager.playTrack with foreign instanceId also refuses without fallback
        String err = pm.playTrack(guest, ownerInst.instanceId(), "trk_guest");
        assertFalse(err.isEmpty());
        assertTrue(pm.activeSessions().isEmpty());
    }

    @Test
    void fallbackGuiSupportsOver45PagingAndVolumeAndControlButtons(@TempDir Path tempDir) throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );
        JukeboxFallbackGui gui = new JukeboxFallbackGui(store, pm, reg);

        UUID ownerId = UUID.randomUUID();
        List<String> trackIds = new ArrayList<>();
        for (int i = 0; i < 46; i++) {
            String tid = "trk_" + i;
            trackIds.add(tid);
            store.addTrack(ownerId, new TrackMeta(tid, "a".repeat(64), "", "Song " + i, "Art", 60_000L, "yt:" + i, "opus", "", 1000L));
            store.createAlbum(ownerId, "Album " + i, List.of(tid));
        }
        assertEquals(46, trackIds.size());

        Player owner = (Player) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> ownerId;
                    case "getName" -> "Owner";
                    case "hasPermission" -> true;
                    default -> m.getReturnType() == boolean.class ? false : null;
                }
        );

        Map<Integer, String> page0Slots = new HashMap<>();
        JukeboxFallbackGui.GuiHolder page0 = gui.buildPage(owner, JukeboxFallbackGui.Page.TRACKS, null, 0, stubToolkit(page0Slots));
        assertTrue(page0.owner);
        assertEquals("Song 0", page0Slots.get(0));
        assertEquals("Song 35", page0Slots.get(35));
        assertEquals("前の曲", page0Slots.get(37));
        assertEquals("次の曲", page0Slots.get(38));
        assertTrue(page0Slots.get(39).contains("自分音量 -10%"));
        assertTrue(page0Slots.get(40).contains("自分音量 +10%"));
        assertTrue(page0Slots.get(41).contains("他人音量 -10%"));
        assertTrue(page0Slots.get(42).contains("他人音量 +10%"));
        assertEquals("背負いモード切替", page0Slots.get(43));
        assertEquals("次のページ", page0Slots.get(44));

        // Click own volume -10% (slot 39) and verify settings updated
        double initialOwn = store.getSettings(ownerId).ownVolume();
        gui.onInventoryClick(new InventoryClickEvent(
                stubView(page0.getInventory(), owner),
                InventoryType.SlotType.CONTAINER, 39, ClickType.LEFT, InventoryAction.PICKUP_ALL
        ));
        assertEquals(Math.max(0.0, initialOwn - 0.10), store.getSettings(ownerId).ownVolume(), 0.001);

        // Page 1 shows remaining 10 tracks (36..45) and prev page button
        Map<Integer, String> page1Slots = new HashMap<>();
        gui.buildPage(owner, JukeboxFallbackGui.Page.TRACKS, null, 1, stubToolkit(page1Slots));
        assertEquals("Song 36", page1Slots.get(0));
        assertEquals("Song 45", page1Slots.get(9));
        assertEquals("前のページ", page1Slots.get(36));

        // Albums paging (>45)
        Map<Integer, String> albumPage1Slots = new HashMap<>();
        gui.buildPage(owner, JukeboxFallbackGui.Page.ALBUMS, null, 1, stubToolkit(albumPage1Slots));
        assertEquals("前のページ", albumPage1Slots.get(36));
        assertTrue(albumPage1Slots.containsKey(9));
    }
}
