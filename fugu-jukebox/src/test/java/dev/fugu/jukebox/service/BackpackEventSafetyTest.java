package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.JukeboxRegistry.State;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Jukebox;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Event-level regression tests for JB-17 (event cancellation safety), JB-18 (bundle/shulker recursion),
 * JB-19 (fail-closed persistence on IOException), and JB-27 (MONITOR + next-tick disc verification).
 */
class BackpackEventSafetyTest {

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
        return (PersistentDataContainer) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> {
                        backing.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "get" -> backing.get(args[0]);
                    case "has" -> backing.containsKey(args[0]);
                    case "getKeys" -> backing.keySet();
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static StubItemStack createTaggedBackpackItem(Plugin plugin, JukeboxInstance inst) {
        Map<NamespacedKey, Object> pdcMap = new HashMap<>();
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_INSTANCE), inst.instanceId().toString());
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_VERSION), inst.version());
        pdcMap.put(new NamespacedKey(plugin, BackpackService.PDC_NONCE), inst.nonce());
        PersistentDataContainer pdc = stubPdc(pdcMap);
        ItemMeta meta = (ItemMeta) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{ItemMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultReturn(method.getReturnType());
                }
        );
        return new StubItemStack(Material.JUKEBOX, 1, meta);
    }

    private static StubItemStack createBundleWith(List<ItemStack> initialItems) {
        List<ItemStack> items = new ArrayList<>(initialItems);
        BundleMeta meta = (BundleMeta) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{BundleMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getItems" -> List.copyOf(items);
                    case "hasItems" -> !items.isEmpty();
                    case "setItems" -> {
                        items.clear();
                        if (args[0] instanceof List<?> list) {
                            for (Object o : list) {
                                if (o instanceof ItemStack s) items.add(s);
                            }
                        }
                        yield null;
                    }
                    case "getPersistentDataContainer" -> stubPdc(new HashMap<>());
                    default -> defaultReturn(method.getReturnType());
                }
        );
        return new StubItemStack(Material.BUNDLE, 1, meta);
    }

    private static StubItemStack createShulkerWith(ItemStack[] initialContents) {
        ItemStack[] contents = initialContents.clone();
        Inventory inv = (Inventory) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getContents" -> contents.clone();
                    case "setItem" -> {
                        contents[(Integer) args[0]] = (ItemStack) args[1];
                        yield null;
                    }
                    case "getItem" -> contents[(Integer) args[0]];
                    default -> defaultReturn(method.getReturnType());
                }
        );
        ShulkerBox shulker = (ShulkerBox) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{ShulkerBox.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInventory" -> inv;
                    default -> defaultReturn(method.getReturnType());
                }
        );
        BlockStateMeta bsm = (BlockStateMeta) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{BlockStateMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasBlockState" -> true;
                    case "getBlockState" -> shulker;
                    case "setBlockState" -> null;
                    case "getPersistentDataContainer" -> stubPdc(new HashMap<>());
                    default -> defaultReturn(method.getReturnType());
                }
        );
        return new StubItemStack(Material.SHULKER_BOX, 1, bsm);
    }

    private static Plugin stubPlugin() {
        Logger logger = Logger.getLogger("BackpackEventSafetyTest");
        return (Plugin) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "namespace" -> "fugujukebox";
                    case "getLogger" -> logger;
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static World stubWorld(UUID uid, String name, String keyPath) {
        NamespacedKey key = NamespacedKey.minecraft(keyPath);
        AtomicReference<World> worldRef = new AtomicReference<>();
        org.bukkit.entity.ItemDisplay dummyDisplay = (org.bukkit.entity.ItemDisplay) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.ItemDisplay.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isValid" -> true;
                    case "getWorld" -> worldRef.get();
                    case "getPersistentDataContainer" -> stubPdc(new HashMap<>());
                    default -> defaultReturn(m.getReturnType());
                }
        );
        World world = (World) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> uid;
                    case "getName" -> name;
                    case "getKey" -> key;
                    case "spawn" -> dummyDisplay;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uid.hashCode();
                    default -> defaultReturn(method.getReturnType());
                }
        );
        worldRef.set(world);
        return world;
    }

    private static final class BlockHolder {
        Material type;
        ItemStack record;
        Block block;
        final BlockState replacedState;

        BlockHolder(World world, int x, int y, int z, Material initialType, ItemStack initialRecord) {
            this.type = initialType;
            this.record = initialRecord;
            Jukebox jbState = (Jukebox) Proxy.newProxyInstance(
                    BackpackEventSafetyTest.class.getClassLoader(),
                    new Class<?>[]{Jukebox.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hasRecord" -> this.record != null && !this.record.getType().isAir();
                        case "getRecord" -> this.record != null ? this.record : new StubItemStack(Material.AIR, 0, null);
                        case "getBlock" -> this.block;
                        default -> defaultReturn(method.getReturnType());
                    }
            );
            this.replacedState = (BlockState) Proxy.newProxyInstance(
                    BackpackEventSafetyTest.class.getClassLoader(),
                    new Class<?>[]{BlockState.class},
                    (proxy, method, args) -> defaultReturn(method.getReturnType())
            );
            this.block = (Block) Proxy.newProxyInstance(
                    BackpackEventSafetyTest.class.getClassLoader(),
                    new Class<?>[]{Block.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getWorld" -> world;
                        case "getX" -> x;
                        case "getY" -> y;
                        case "getZ" -> z;
                        case "getType" -> this.type;
                        case "setType" -> {
                            this.type = (Material) args[0];
                            yield null;
                        }
                        case "getState" -> this.type == Material.JUKEBOX ? jbState : this.replacedState;
                        case "getLocation" -> new Location(world, x, y, z);
                        default -> defaultReturn(method.getReturnType());
                    }
            );
        }
    }

    private static final class PlayerHolder {
        final UUID uuid;
        final ItemStack[] slots = new ItemStack[41];
        final AtomicReference<ItemStack> cursor = new AtomicReference<>(null);
        final Player player;
        final PlayerInventory inventory;

        PlayerHolder(UUID uuid, World world, boolean isAdmin) {
            this.uuid = uuid;
            this.inventory = (PlayerInventory) Proxy.newProxyInstance(
                    BackpackEventSafetyTest.class.getClassLoader(),
                    new Class<?>[]{PlayerInventory.class},
                    (proxy, method, args) -> switch (method.getName()) {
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
                        case "getType" -> InventoryType.PLAYER;
                        default -> defaultReturn(method.getReturnType());
                    }
            );
            this.player = (Player) Proxy.newProxyInstance(
                    BackpackEventSafetyTest.class.getClassLoader(),
                    new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> uuid;
                        case "getName" -> "Player_" + uuid.toString().substring(0, 4);
                        case "isOnline" -> true;
                        case "isSneaking" -> false;
                        case "getWorld" -> world;
                        case "getLocation" -> new Location(world, 0.5, 64.0, 0.5);
                        case "getInventory" -> inventory;
                        case "getItemOnCursor" -> cursor.get();
                        case "setItemOnCursor" -> {
                            cursor.set((ItemStack) args[0]);
                            yield null;
                        }
                        case "hasPermission" -> "fugujukebox.admin".equals(args[0]) && isAdmin;
                        default -> defaultReturn(method.getReturnType());
                    }
            );
        }
    }

    private static InventoryView stubPlayerInventoryView(Player player, InventoryType topType) {
        Inventory top = (Inventory) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> topType;
                    default -> defaultReturn(method.getReturnType());
                }
        );
        return (InventoryView) Proxy.newProxyInstance(
                BackpackEventSafetyTest.class.getClassLoader(),
                new Class<?>[]{InventoryView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> player.getInventory();
                    case "getPlayer" -> player;
                    case "getType" -> topType;
                    case "getInventory" -> player.getInventory();
                    case "convertSlot" -> args[0];
                    case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                    case "getItem" -> player.getInventory().getItem((Integer) args[0]);
                    default -> defaultReturn(method.getReturnType());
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

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        return null;
    }

    @Test
    void cancelledBlockPlaceAndBlockBreakLeaveRegistryAndPlaybackUnchanged_JB17(@TempDir Path tempDir) throws Exception {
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
        List<Runnable> nextTicks = new ArrayList<>();
        BackpackProtectionListener listener = new BackpackProtectionListener(plugin, reg, bp, pm, disc, holo, nextTicks::add);

        UUID ownerId = UUID.randomUUID();
        UUID intruderId = UUID.randomUUID();
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId, "world", "overworld");
        PlayerHolder owner = new PlayerHolder(ownerId, world, false);
        PlayerHolder intruder = new PlayerHolder(intruderId, world, false);

        // 1. Create CARRIED backpack item
        JukeboxInstance carried = reg.createCarried(ownerId).instance();
        StubItemStack bpItem = createTaggedBackpackItem(plugin, carried);
        owner.slots[0] = bpItem;

        BlockHolder bh = new BlockHolder(world, 10, 64, 10, Material.JUKEBOX, null);
        BlockPlaceEvent placeEvent = new BlockPlaceEvent(
                bh.block, bh.replacedState, bh.block, bpItem, owner.player, true, EquipmentSlot.HAND
        );

        // HIGH handler validates ONLY -> registry MUST STILL BE CARRIED!
        listener.onBlockPlace(placeEvent);
        assertFalse(placeEvent.isCancelled());
        assertEquals(State.CARRIED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertEquals(carried.version(), reg.findById(carried.instanceId()).orElseThrow().version());

        // Protection plugin cancels at HIGHEST -> MONITOR ignores cancelled -> registry STILL CARRIED!
        placeEvent.setCancelled(true);
        listener.onBlockPlaceMonitor(placeEvent);
        assertEquals(State.CARRIED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(reg.findByBlock(new BlockKey(worldId, 10, 64, 10)).isEmpty());

        // Uncancelled placement commits CARRIED -> PLACED at MONITOR
        BlockPlaceEvent okPlace = new BlockPlaceEvent(
                bh.block, bh.replacedState, bh.block, bpItem, owner.player, true, EquipmentSlot.HAND
        );
        listener.onBlockPlace(okPlace);
        listener.onBlockPlaceMonitor(okPlace);
        assertFalse(okPlace.isCancelled());
        assertEquals(State.PLACED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(reg.findByBlock(new BlockKey(worldId, 10, 64, 10)).isPresent());

        // 2. Attach active playback session, then test cancelled BlockBreakEvent
        TrackMeta track = new TrackMeta("trk_1", "a".repeat(64), "", "Song", "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        PlaybackSession session = new PlaybackSession(
                "ses_1", carried.instanceId(), ownerId, "Owner", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", 10.5, 64.5, 10.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, System.currentTimeMillis(), 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        pm.putSessionForTesting(session);

        // Non-owner break cancelled at LOWEST
        BlockBreakEvent intruderBreak = new BlockBreakEvent(bh.block, intruder.player);
        listener.onBlockBreak(intruderBreak);
        assertTrue(intruderBreak.isCancelled());
        assertEquals(State.PLACED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(pm.findByInstance(carried.instanceId()).isPresent());

        // Owner break passes LOWEST without mutating registry or stopping playback
        BlockBreakEvent cancelledOwnerBreak = new BlockBreakEvent(bh.block, owner.player);
        listener.onBlockBreak(cancelledOwnerBreak);
        assertFalse(cancelledOwnerBreak.isCancelled());
        assertEquals(State.PLACED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(pm.findByInstance(carried.instanceId()).isPresent());

        // Protection plugin cancels break at HIGHEST -> MONITOR ignores -> STILL PLACED and STILL PLAYING!
        cancelledOwnerBreak.setCancelled(true);
        listener.onBlockBreakMonitor(cancelledOwnerBreak);
        assertEquals(State.PLACED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(pm.findByInstance(carried.instanceId()).isPresent());

        // Uncancelled owner break commits CONSUMED & stops playback at MONITOR
        BlockBreakEvent realOwnerBreak = new BlockBreakEvent(bh.block, owner.player);
        listener.onBlockBreak(realOwnerBreak);
        listener.onBlockBreakMonitor(realOwnerBreak);
        assertFalse(realOwnerBreak.isCancelled());
        assertEquals(State.CONSUMED, reg.findById(carried.instanceId()).orElseThrow().state());
        assertTrue(pm.findByInstance(carried.instanceId()).isEmpty());
    }

    @Test
    void blocksBundleAndShulkerInsertionAndPreventsDuplicateReissue_JB18(@TempDir Path tempDir) throws Exception {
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
        List<Runnable> nextTicks = new ArrayList<>();
        BackpackProtectionListener listener = new BackpackProtectionListener(plugin, reg, bp, pm, disc, holo, nextTicks::add);

        UUID ownerId = UUID.randomUUID();
        World world = stubWorld(UUID.randomUUID(), "world", "overworld");
        PlayerHolder owner = new PlayerHolder(ownerId, world, false);

        JukeboxInstance carried = reg.createCarried(ownerId).instance();
        StubItemStack bpItem = createTaggedBackpackItem(plugin, carried);
        StubItemStack emptyBundle = createBundleWith(List.of());
        StubItemStack bundleWithBp = createBundleWith(List.of(bpItem));
        StubItemStack shulkerWithBp = createShulkerWith(new ItemStack[]{bpItem});

        // 1. InventoryClickEvent blocks putting backpack cursor into bundle (right-click & left-click)
        owner.slots[0] = emptyBundle;
        owner.cursor.set(bpItem);
        InventoryView view = stubPlayerInventoryView(owner.player, InventoryType.CRAFTING);
        InventoryClickEvent putInBundle = new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, 0, ClickType.RIGHT, InventoryAction.PLACE_ALL
        ) {
            @Override public ItemStack getCurrentItem() { return emptyBundle; }
            @Override public ItemStack getCursor() { return bpItem; }
        };
        listener.onInventoryClick(putInBundle);
        assertTrue(putInBundle.isCancelled());

        // Clicking bundle on cursor onto backpack item slot is also blocked
        InventoryClickEvent bundleOntoBp = new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.SWAP_WITH_CURSOR
        ) {
            @Override public ItemStack getCurrentItem() { return bpItem; }
            @Override public ItemStack getCursor() { return emptyBundle; }
        };
        listener.onInventoryClick(bundleOntoBp);
        assertTrue(bundleOntoBp.isCancelled());

        // Extracting backpack from a bundle is blocked
        InventoryClickEvent extractBundle = new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, 0, ClickType.RIGHT, InventoryAction.PICKUP_HALF
        ) {
            @Override public ItemStack getCurrentItem() { return bundleWithBp; }
            @Override public ItemStack getCursor() { return null; }
        };
        listener.onInventoryClick(extractBundle);
        assertTrue(extractBundle.isCancelled());

        // 2. Recursive detection in BackpackService prevents duplicate re-issue when stored in bundle
        owner.cursor.set(null);
        for (int i = 0; i < owner.slots.length; i++) owner.slots[i] = null;
        owner.slots[1] = bundleWithBp;
        assertTrue(bp.containsBackpackItem(bundleWithBp));
        assertTrue(bp.playerHasValidCarriedItem(owner.player, carried));
        assertEquals(1, bp.countBackpackItems(owner.slots, null, null));

        // Calling /jb backpack MUST NOT re-issue a 2nd item into empty hotbar slot 0!
        assertTrue(bp.toggleBackpackCommand(owner.player));
        assertNull(owner.slots[0]);
        assertEquals(1, bp.countBackpackItems(owner.slots, null, null));

        // 3. Same recursive detection for ShulkerBox (BlockStateMeta -> Container)
        owner.slots[1] = shulkerWithBp;
        assertTrue(bp.containsBackpackItem(shulkerWithBp));
        assertTrue(bp.playerHasValidCarriedItem(owner.player, carried));
        assertTrue(bp.toggleBackpackCommand(owner.player));
        assertNull(owner.slots[0]);
        assertEquals(1, bp.countBackpackItems(owner.slots, null, null));

        // 4. Duplicate copy hidden inside bundle alongside top-level authoritative copy is purged by sanitize
        StubItemStack dupBp = createTaggedBackpackItem(plugin, carried);
        StubItemStack dupBundle = createBundleWith(List.of(dupBp));
        owner.slots[0] = bpItem;
        owner.slots[1] = dupBundle;
        assertEquals(2, bp.countBackpackItems(owner.slots, null, null));
        bp.sanitizePlayerInventory(owner.player);
        assertEquals(1, bp.countBackpackItems(owner.slots, null, null));
        assertNotNull(owner.slots[0]);
        assertFalse(bp.containsBackpackItem(owner.slots[1]));
    }

    @Test
    void failsClosedOnRegistryPersistenceIoExceptionForPlaceAndDeathRecovery_JB19(@TempDir Path tempDir) throws Exception {
        Plugin plugin = stubPlugin();
        JukeboxConfig cfg = testConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        Path regPath = tempDir.resolve("data").resolve("reg-fail.ndjson");
        JukeboxRegistry reg = new JukeboxRegistry(regPath);
        VanillaDiscCoordinator disc = new VanillaDiscCoordinator();
        WorldHologramService holo = new WorldHologramService(plugin, false);
        PlaybackManager pm = new PlaybackManager(
                cfg, store, reg, disc, new ListeningRosterService(), holo, new MobHeadbangService(cfg, store), null
        );
        BackpackService bp = new BackpackService(plugin, reg, pm, disc, holo, null);
        BackpackProtectionListener listener = new BackpackProtectionListener(plugin, reg, bp, pm, disc, holo, r -> {});

        UUID ownerId = UUID.randomUUID();
        World world = stubWorld(UUID.randomUUID(), "world", "overworld");
        PlayerHolder owner = new PlayerHolder(ownerId, world, false);

        // First create a carried backpack while storage is healthy
        JukeboxInstance carried = reg.createCarried(ownerId).instance();
        StubItemStack bpItem = createTaggedBackpackItem(plugin, carried);
        owner.slots[0] = bpItem;
        List<ItemStack> drops = new ArrayList<>();
        drops.add(bpItem);

        // Fault injection: replace regPath with a non-empty directory so atomic move throws IOException
        Files.deleteIfExists(regPath);
        Files.createDirectories(regPath);
        Files.writeString(regPath.resolve("blocker.txt"), "block");

        // 1. Death/quit recovery fails closed: item MUST stay intact in drops & inventory when persistence fails!
        boolean persisted = bp.moveCarriedToRecovery(owner.player, drops);
        assertFalse(persisted);
        assertEquals(1, drops.size());
        assertNotNull(owner.slots[0]);
        assertEquals(State.CARRIED, reg.findById(carried.instanceId()).orElseThrow().state());

        // 2. Normal jukebox place fails closed: event cancelled and block reverted to AIR!
        StubItemStack normalJb = new StubItemStack(Material.JUKEBOX, 1, null);
        BlockHolder bh = new BlockHolder(world, 3, 64, 3, Material.JUKEBOX, null);
        BlockPlaceEvent normalPlace = new BlockPlaceEvent(
                bh.block, bh.replacedState, bh.block, normalJb, owner.player, true, EquipmentSlot.HAND
        );
        listener.onBlockPlace(normalPlace);
        listener.onBlockPlaceMonitor(normalPlace);
        assertTrue(normalPlace.isCancelled());
        assertEquals(Material.AIR, bh.type);

        // 3. Backpack place at MONITOR also fails closed & reverts block to AIR!
        BlockHolder bh2 = new BlockHolder(world, 4, 64, 4, Material.JUKEBOX, null);
        BlockPlaceEvent bpPlace = new BlockPlaceEvent(
                bh2.block, bh2.replacedState, bh2.block, bpItem, owner.player, true, EquipmentSlot.HAND
        );
        listener.onBlockPlace(bpPlace);
        listener.onBlockPlaceMonitor(bpPlace);
        assertTrue(bpPlace.isCancelled());
        assertEquals(Material.AIR, bh2.type);
        assertEquals(State.CARRIED, reg.findById(carried.instanceId()).orElseThrow().state());

        // 4. Heal storage -> death recovery now succeeds, transitions to RECOVERY, and strips items cleanly
        Files.deleteIfExists(regPath.resolve("blocker.txt"));
        Files.deleteIfExists(regPath);
        assertTrue(bp.moveCarriedToRecovery(owner.player, drops));
        assertTrue(drops.isEmpty());
        assertNull(owner.slots[0]);
        assertEquals(State.RECOVERY, reg.findById(carried.instanceId()).orElseThrow().state());
    }

    @Test
    void discTransitionsWaitForMonitorAndNextTickBlockStateVerification_JB27(@TempDir Path tempDir) throws Exception {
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
        List<Runnable> nextTicks = new ArrayList<>();
        BackpackProtectionListener listener = new BackpackProtectionListener(plugin, reg, bp, pm, disc, holo, nextTicks::add);

        UUID ownerId = UUID.randomUUID();
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId, "world", "overworld");
        PlayerHolder owner = new PlayerHolder(ownerId, world, false);
        BlockKey key = new BlockKey(worldId, 8, 64, 8);
        JukeboxInstance placed = reg.registerPlaced(ownerId, key);
        disc.onCustomPlayStart(key, placed.instanceId(), ownerId, "trk_1", "", 0, 5_000L, false);

        StubItemStack pigstep = new StubItemStack(Material.MUSIC_DISC_PIGSTEP, 1, null);
        owner.slots[0] = pigstep;
        BlockHolder bh = new BlockHolder(world, 8, 64, 8, Material.JUKEBOX, null);

        // Interact at HIGH MUST NOT interrupt custom playback before event outcome is final
        PlayerInteractEvent interact = new PlayerInteractEvent(
                owner.player, Action.RIGHT_CLICK_BLOCK, pigstep, bh.block, BlockFace.UP, EquipmentSlot.HAND
        );
        listener.onPlayerInteract(interact);
        assertEquals(VanillaDiscCoordinator.State.CUSTOM_PLAYING, disc.getState(key).orElseThrow().state());
        assertTrue(nextTicks.isEmpty());

        // Cancelled event -> MONITOR does nothing
        interact.setCancelled(true);
        listener.onPlayerInteractMonitor(interact);
        assertTrue(nextTicks.isEmpty());
        assertEquals(VanillaDiscCoordinator.State.CUSTOM_PLAYING, disc.getState(key).orElseThrow().state());

        // Uncancelled event where vanilla transfer did NOT insert the disc -> next-tick check stays CUSTOM_PLAYING
        interact.setCancelled(false);
        listener.onPlayerInteractMonitor(interact);
        assertEquals(1, nextTicks.size());
        nextTicks.remove(0).run();
        assertEquals(VanillaDiscCoordinator.State.CUSTOM_PLAYING, disc.getState(key).orElseThrow().state());

        // Uncancelled event where vanilla ACTUALLY inserted the disc -> next-tick check transitions to DISC_INTERRUPT
        listener.onPlayerInteractMonitor(interact);
        bh.record = pigstep;
        nextTicks.remove(0).run();
        assertEquals(VanillaDiscCoordinator.State.DISC_INTERRUPT, disc.getState(key).orElseThrow().state());

        // Eject attempt where disc is STILL inside block next tick (cancelled/failed eject) -> stays DISC_INTERRUPT
        owner.slots[0] = null;
        PlayerInteractEvent eject = new PlayerInteractEvent(
                owner.player, Action.RIGHT_CLICK_BLOCK, null, bh.block, BlockFace.UP, EquipmentSlot.HAND
        );
        listener.onPlayerInteractMonitor(eject);
        nextTicks.remove(0).run();
        assertEquals(VanillaDiscCoordinator.State.DISC_INTERRUPT, disc.getState(key).orElseThrow().state());

        // Real eject where disc actually leaves block -> resumes CUSTOM_PLAYING
        listener.onPlayerInteractMonitor(eject);
        bh.record = null;
        nextTicks.remove(0).run();
        assertEquals(VanillaDiscCoordinator.State.CUSTOM_PLAYING, disc.getState(key).orElseThrow().state());
    }
}
