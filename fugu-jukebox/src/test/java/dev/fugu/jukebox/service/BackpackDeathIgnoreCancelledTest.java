package dev.fugu.jukebox.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.JukeboxRegistry.State;
import dev.fugu.jukebox.store.LibraryStore;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression test for BUG-068 / P-024 (BackpackProtectionListener.onPlayerDeath ignores cancelled). */
final class BackpackDeathIgnoreCancelledTest {
    @Test
    void onPlayerDeathIgnoresCancelledDeathEvents() throws Exception {
        Method m =
                BackpackProtectionListener.class.getMethod(
                        "onPlayerDeath", PlayerDeathEvent.class);
        EventHandler ann = m.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, ann.priority());
        assertTrue(ann.ignoreCancelled());
    }

    @Test
    void cancelledDeathKeepsCarriedBackpackAndUncancelledDeathMovesItToRecovery(@TempDir Path tempDir)
            throws Exception {
        PluginHarness harness = new PluginHarness(tempDir);
        UUID ownerId = UUID.randomUUID();
        World world = stubWorld(UUID.randomUUID(), "world", "overworld");
        PlayerHolder owner = new PlayerHolder(ownerId, world);

        JukeboxInstance carried = harness.registry.createCarried(ownerId).instance();
        ItemStack bpItem = createTaggedBackpackItem(harness.plugin, carried);
        owner.slots[0] = bpItem;

        List<ItemStack> drops = new ArrayList<>();
        drops.add(bpItem);

        // A death another plugin cancelled must not move the carried jukebox into RECOVERY.
        net.kyori.adventure.text.Component cancelledMessage =
                net.kyori.adventure.text.Component.text("cancelled");
        PlayerDeathEvent cancelled =
                new PlayerDeathEvent(owner.player, null, drops, 0, cancelledMessage, true);
        cancelled.setCancelled(true);
        harness.listener.onPlayerDeath(cancelled);
        assertTrue(cancelled.isCancelled());
        assertEquals(State.CARRIED, harness.registry.findById(carried.instanceId()).orElseThrow().state());
        assertSame(bpItem, owner.slots[0], "item must stay in the inventory");
        assertEquals(1, drops.size(), "drop list must stay untouched");
        assertSame(bpItem, drops.get(0), "drop list must stay untouched");

        // The same event uncancelled (real death) must persist RECOVERY and strip the physical item.
        net.kyori.adventure.text.Component realMessage =
                net.kyori.adventure.text.Component.text("real");
        PlayerDeathEvent real = new PlayerDeathEvent(owner.player, null, drops, 0, realMessage, true);
        harness.listener.onPlayerDeath(real);
        assertEquals(State.RECOVERY, harness.registry.findById(carried.instanceId()).orElseThrow().state());
        assertNull(owner.slots[0], "recovered item must leave the dead inventory");
        assertTrue(drops.isEmpty(), "recovered item must leave the death drops");
    }

    private static final class PluginHarness {
        final org.bukkit.plugin.Plugin plugin;
        final JukeboxRegistry registry;
        final BackpackProtectionListener listener;

        PluginHarness(Path tempDir) throws java.io.IOException {
            this.plugin = stubPlugin();
            JukeboxConfig cfg = testConfig(tempDir);
            LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
            store.load();
            this.registry = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
            VanillaDiscCoordinator disc = new VanillaDiscCoordinator();
            WorldHologramService holo = new WorldHologramService(plugin, false);
            PlaybackManager pm =
                    new PlaybackManager(
                            cfg,
                            store,
                            registry,
                            disc,
                            new ListeningRosterService(),
                            holo,
                            new MobHeadbangService(cfg, store),
                            null);
            BackpackService bp = new BackpackService(plugin, registry, pm, disc, holo, null);
            this.listener =
                    new BackpackProtectionListener(
                            plugin, registry, bp, pm, disc, holo, r -> {});
        }
    }

    private static final class StubItemStack extends ItemStack {
        private final Material material;
        private int amount;
        private ItemMeta meta;

        StubItemStack(Material material, int amount, ItemMeta meta) {
            super();
            this.material = material;
            this.amount = amount;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.meta = itemMeta;
            return true;
        }
    }

    private static PersistentDataContainer stubPdc(Map<NamespacedKey, Object> backing) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "set" -> {
                                        backing.put((NamespacedKey) args[0], args[2]);
                                        yield null;
                                    }
                                    case "get" -> backing.get(args[0]);
                                    case "has" -> backing.containsKey(args[0]);
                                    case "getKeys" -> backing.keySet();
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemStack createTaggedBackpackItem(
            org.bukkit.plugin.Plugin plugin, JukeboxInstance inst) {
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_INSTANCE), inst.instanceId().toString());
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_VERSION), inst.version());
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_NONCE), inst.nonce());
        PersistentDataContainer pdc = stubPdc(pdcMap);
        ItemMeta meta =
                (ItemMeta)
                        Proxy.newProxyInstance(
                                BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                                new Class<?>[] {ItemMeta.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getPersistentDataContainer" -> pdc;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return new StubItemStack(Material.JUKEBOX, 1, meta);
    }

    private static org.bukkit.plugin.Plugin stubPlugin() {
        Logger logger = Logger.getLogger("BackpackDeathIgnoreCancelledTest");
        return (org.bukkit.plugin.Plugin)
                Proxy.newProxyInstance(
                        BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                        new Class<?>[] {org.bukkit.plugin.Plugin.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getName", "namespace" -> "fugujukebox";
                                    case "getLogger" -> logger;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static World stubWorld(UUID uid, String name, String keyPath) {
        NamespacedKey key = NamespacedKey.minecraft(keyPath);
        java.util.concurrent.atomic.AtomicReference<World> worldRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        org.bukkit.entity.ItemDisplay dummyDisplay =
                (org.bukkit.entity.ItemDisplay)
                        Proxy.newProxyInstance(
                                BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                                new Class<?>[] {org.bukkit.entity.ItemDisplay.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isValid" -> true;
                                            case "getWorld" -> worldRef.get();
                                            case "getPersistentDataContainer" -> stubPdc(new HashMap<>());
                                            default -> defaultReturn(m.getReturnType());
                                        });
        World world =
                (World)
                        Proxy.newProxyInstance(
                                BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getUID" -> uid;
                                            case "getName" -> name;
                                            case "getKey" -> key;
                                            case "spawn" -> dummyDisplay;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> uid.hashCode();
                                            default -> defaultReturn(method.getReturnType());
                                        });
        worldRef.set(world);
        return world;
    }

    private static final class PlayerHolder {
        final UUID uuid;
        final ItemStack[] slots = new ItemStack[41];
        final Player player;

        PlayerHolder(UUID uuid, World world) {
            this.uuid = uuid;
            PlayerInventory inventory =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getContents" -> slots.clone();
                                                case "getItem" -> slots[(Integer) args[0]];
                                                case "setItem" -> {
                                                    slots[(Integer) args[0]] = (ItemStack) args[1];
                                                    yield null;
                                                }
                                                case "getItemInMainHand" -> slots[0];
                                                case "getItemInOffHand" -> slots[40];
                                                case "setItemInOffHand" -> {
                                                    slots[40] = (ItemStack) args[0];
                                                    yield null;
                                                }
                                                default -> defaultReturn(method.getReturnType());
                                            });
            this.player =
                    (Player)
                            Proxy.newProxyInstance(
                                    BackpackDeathIgnoreCancelledTest.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> uuid;
                                                case "getName" -> "Player_" + uuid.toString().substring(0, 4);
                                                case "isOnline" -> true;
                                                case "isSneaking" -> false;
                                                case "getWorld" -> world;
                                                case "getLocation" -> new Location(world, 0.5, 64.0, 0.5);
                                                case "getInventory" -> inventory;
                                                case "hasPermission" -> false;
                                                default -> defaultReturn(method.getReturnType());
                                            });
        }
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
                48.0, true, 24.0, 32, 64, false);
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) {
            return false;
        }
        if (rt == int.class) {
            return 0;
        }
        if (rt == long.class) {
            return 0L;
        }
        if (rt == double.class) {
            return 0.0;
        }
        if (rt == float.class) {
            return 0.0f;
        }
        return null;
    }
}
