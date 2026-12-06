package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

/** Regression tests for P1-06 (canPlayerPickup + EntityPickupItemEvent) and P2-04 (trackedPets registry). */
final class PetPickupServiceTest {
    @Test
    void respectsCanPlayerPickupEntityPickupItemEventCancellationAndFailClosedExceptions() throws Exception {
        UUID ownerId = UUID.fromString("00000000-0000-0000-0000-000000000701");
        UUID petId = UUID.fromString("00000000-0000-0000-0000-000000000801");
        AtomicBoolean throwOnWorldScan = new AtomicBoolean(true);
        AtomicBoolean cancelPickupEvent = new AtomicBoolean(false);
        AtomicBoolean throwInCallEvent = new AtomicBoolean(false);
        AtomicInteger callEventCount = new AtomicInteger();
        AtomicInteger soundCount = new AtomicInteger();
        AtomicInteger particleCount = new AtomicInteger();
        List<Item> nearbyItems = new ArrayList<>();

        World world = proxy(World.class, (p, m, a) -> switch (m.getName()) {
            case "getName" -> "world";
            case "getEntitiesByClass" -> {
                if (throwOnWorldScan.get()) {
                    throw new AssertionError("tickPickup/tickRegen must NOT scan world entities");
                }
                yield List.of();
            }
            case "playSound" -> {
                soundCount.incrementAndGet();
                yield null;
            }
            case "spawnParticle" -> {
                particleCount.incrementAndGet();
                yield null;
            }
            default -> defaultValue(m.getReturnType());
        });

        ItemStack[] slots = new ItemStack[36];
        Player owner = fakePlayer(ownerId, world, GameMode.SURVIVAL, slots);
        Map<NamespacedKey, Object> petPdc = new LinkedHashMap<>();
        Fox pet = fakeFox(petId, ownerId, world, petPdc, nearbyItems, 10.0d, 20.0d);

        PluginManager pm = proxy(PluginManager.class, (p, m, a) -> {
            if ("callEvent".equals(m.getName()) && a.length == 1 && a[0] instanceof EntityPickupItemEvent ev) {
                callEventCount.incrementAndGet();
                if (throwInCallEvent.get()) {
                    throw new IllegalStateException("plugin listener boom");
                }
                if (cancelPickupEvent.get()) {
                    ev.setCancelled(true);
                }
            }
            return null;
        });
        Map<UUID, Entity> entities = Map.of(petId, pet);
        Map<UUID, Player> players = Map.of(ownerId, owner);
        Server server = proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getPluginManager" -> pm;
            case "getEntity" -> entities.get(a[0]);
            case "getPlayer" -> players.get(a[0]);
            case "getWorlds" -> List.of(world);
            default -> defaultValue(m.getReturnType());
        });
        Server prev = setBukkitServer(server);
        try {
            FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
            var desc = new org.bukkit.plugin.PluginDescriptionFile(
                    "FuguPlayerUx", "0.1.0-UX", "dev.fugu.playerux.FuguPlayerUxPlugin");
            setField(JavaPlugin.class, plugin, "isEnabled", true);
            setField(JavaPlugin.class, plugin, "server", server);
            setField(JavaPlugin.class, plugin, "newConfig", new YamlConfiguration());
            setField(JavaPlugin.class, plugin, "logger", Logger.getLogger("PetPickupServiceTest"));
            setField(JavaPlugin.class, plugin, "description", desc);
            setField(JavaPlugin.class, plugin, "pluginMeta", desc);

            PetUpgradeStore store = new PetUpgradeStore(plugin, PetUpgradeConfig.defaults());
            assertTrue(store.setLevel(pet, PetUpgradeType.PICKUP, 2));
            PetPickupService service = new PetPickupService(plugin, store);
            service.trackPet(pet);
            assertEquals(1, service.trackedPetCount());

            // Case 1: canPlayerPickup() == false -> blocked BEFORE event or addItem
            AtomicBoolean removed1 = new AtomicBoolean(false);
            Item blockedItem = fakeGroundItem(world, stubStack(Material.DIAMOND, 1), () -> false, removed1);
            nearbyItems.add(blockedItem);
            service.tickPickup();
            assertEquals(0, callEventCount.get());
            assertFalse(removed1.get());
            assertNull(slots[0]);

            // Case 2: canPlayerPickup() throws RuntimeException -> fail-closed
            nearbyItems.clear();
            AtomicBoolean removed2 = new AtomicBoolean(false);
            Item throwingItem = fakeGroundItem(world, stubStack(Material.DIAMOND, 1), () -> {
                throw new IllegalStateException("npe in protection");
            }, removed2);
            nearbyItems.add(throwingItem);
            service.tickPickup();
            assertEquals(0, callEventCount.get());
            assertFalse(removed2.get());

            // Case 3: EntityPickupItemEvent cancelled by another plugin -> blocked
            nearbyItems.clear();
            AtomicBoolean removed3 = new AtomicBoolean(false);
            Item protectedItem = fakeGroundItem(world, stubStack(Material.GOLD_INGOT, 3), () -> true, removed3);
            nearbyItems.add(protectedItem);
            cancelPickupEvent.set(true);
            service.tickPickup();
            assertEquals(1, callEventCount.get());
            assertFalse(removed3.get());
            assertNull(slots[0]);

            // Case 4: PluginManager.callEvent throws -> fail-closed
            cancelPickupEvent.set(false);
            throwInCallEvent.set(true);
            service.tickPickup();
            assertEquals(2, callEventCount.get());
            assertFalse(removed3.get());
            assertNull(slots[0]);

            // Case 5: Normal uncancelled EntityPickupItemEvent -> collected & removed with FX
            throwInCallEvent.set(false);
            service.tickPickup();
            assertEquals(3, callEventCount.get());
            assertTrue(removed3.get());
            assertEquals(Material.GOLD_INGOT, slots[0].getType());
            assertEquals(3, slots[0].getAmount());
            assertEquals(1, soundCount.get());
            assertEquals(1, particleCount.get());
        } finally {
            setBukkitServer(prev);
        }
    }

    @Test
    void trackedPetsLifecycleRegistersOnLoadAndRemovesOnDeathOrUnloadAndSkipsWorldScan() throws Exception {
        UUID ownerId = UUID.fromString("00000000-0000-0000-0000-000000000702");
        UUID upgradedPetId = UUID.fromString("00000000-0000-0000-0000-000000000802");
        UUID plainPetId = UUID.fromString("00000000-0000-0000-0000-000000000803");
        AtomicBoolean throwOnWorldScan = new AtomicBoolean(true);
        AtomicInteger worldScanCalls = new AtomicInteger();

        World world = proxy(World.class, (p, m, a) -> {
            if ("getName".equals(m.getName())) return "world";
            if ("getEntitiesByClass".equals(m.getName())) {
                worldScanCalls.incrementAndGet();
                if (throwOnWorldScan.get()) {
                    throw new AssertionError("tick must not enumerate world entities");
                }
                return List.of();
            }
            return defaultValue(m.getReturnType());
        });

        Map<NamespacedKey, Object> upgradedPdc = new LinkedHashMap<>();
        final double[] hp = {10.0d};
        AttributeInstance maxHpAttr = proxy(AttributeInstance.class, (p, m, a) -> "getValue".equals(m.getName()) ? 20.0d : defaultValue(m.getReturnType()));
        Fox upgradedPet = proxy(Fox.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> upgradedPetId;
            case "getType" -> EntityType.FOX;
            case "isDead" -> false;
            case "isValid" -> true;
            case "getWorld" -> world;
            case "getLocation" -> new Location(world, 0, 64, 0);
            case "getPersistentDataContainer" -> mapPdc(upgradedPdc);
            case "getAttribute" -> a[0] != null && a[0].equals(Attribute.MAX_HEALTH) ? maxHpAttr : null;
            case "getHealth" -> hp[0];
            case "setHealth" -> {
                hp[0] = (Double) a[0];
                yield null;
            }
            default -> defaultValue(m.getReturnType());
        });
        Wolf plainWolf = proxy(Wolf.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> plainPetId;
            case "getType" -> EntityType.WOLF;
            case "isDead" -> false;
            case "isValid" -> true;
            case "getPersistentDataContainer" -> mapPdc(new LinkedHashMap<>());
            default -> defaultValue(m.getReturnType());
        });
        Chunk chunk = proxy(Chunk.class, (p, m, a) -> "getEntities".equals(m.getName()) ? new Entity[] {upgradedPet, plainWolf} : null);

        Map<UUID, Entity> entities = Map.of(upgradedPetId, upgradedPet, plainPetId, plainWolf);
        Server server = proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getEntity" -> entities.get(a[0]);
            case "getWorlds" -> List.of(world);
            default -> defaultValue(m.getReturnType());
        });
        Server prev = setBukkitServer(server);
        try {
            FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
            var desc = new org.bukkit.plugin.PluginDescriptionFile(
                    "FuguPlayerUx", "0.1.0-UX", "dev.fugu.playerux.FuguPlayerUxPlugin");
            setField(JavaPlugin.class, plugin, "isEnabled", true);
            setField(JavaPlugin.class, plugin, "server", server);
            setField(JavaPlugin.class, plugin, "newConfig", new YamlConfiguration());
            setField(JavaPlugin.class, plugin, "logger", Logger.getLogger("PetPickupServiceTest2"));
            setField(JavaPlugin.class, plugin, "description", desc);
            setField(JavaPlugin.class, plugin, "pluginMeta", desc);

            PetUpgradeStore store = new PetUpgradeStore(plugin, PetUpgradeConfig.defaults());
            assertTrue(store.setLevel(upgradedPet, PetUpgradeType.REGEN, 4)); // +2.0 HP/cycle

            PetPickupService service = new PetPickupService(plugin, store);
            service.onChunkLoad(new ChunkLoadEvent(chunk, false));
            assertEquals(1, service.trackedPetCount());
            assertTrue(service.trackedPetsSnapshot().contains(upgradedPetId));
            assertFalse(service.trackedPetsSnapshot().contains(plainPetId));

            // Tick regen & pickup with throwOnWorldScan=true -> proves zero full-world scans
            service.tickRegen();
            service.tickPickup();
            assertEquals(12.0d, hp[0], 1e-9);
            assertEquals(0, worldScanCalls.get());

            // Death untracks
            org.bukkit.damage.DamageSource damageSource = proxy(org.bukkit.damage.DamageSource.class, (p, m, a) -> null);
            service.onEntityDeath(new EntityDeathEvent(upgradedPet, damageSource, new ArrayList<>(), 0));
            assertEquals(0, service.trackedPetCount());

            // EntityAdd re-tracks, EntityRemove untracks
            service.onEntityAdd(new EntityAddToWorldEvent(upgradedPet, world));
            assertEquals(1, service.trackedPetCount());
            service.onEntityRemove(new EntityRemoveEvent(upgradedPet, EntityRemoveEvent.Cause.UNLOAD));
            assertEquals(0, service.trackedPetCount());
        } finally {
            setBukkitServer(prev);
        }
    }

    @Test
    void r2N3SkipsGroundItemWhenPdcReadThrowsException() throws Exception {
        UUID ownerId = UUID.fromString("00000000-0000-0000-0000-000000000703");
        UUID petId = UUID.fromString("00000000-0000-0000-0000-000000000804");
        AtomicInteger callEventCount = new AtomicInteger();
        List<Item> nearbyItems = new ArrayList<>();

        World world = proxy(World.class, (p, m, a) -> "getName".equals(m.getName()) ? "world" : defaultValue(m.getReturnType()));
        ItemStack[] slots = new ItemStack[36];
        Player owner = fakePlayer(ownerId, world, GameMode.SURVIVAL, slots);
        Fox pet = fakeFox(petId, ownerId, world, new LinkedHashMap<>(), nearbyItems, 20.0d, 20.0d);
        PluginManager pm = proxy(PluginManager.class, (p, m, a) -> {
            if ("callEvent".equals(m.getName()) && a.length == 1 && a[0] instanceof EntityPickupItemEvent) {
                callEventCount.incrementAndGet();
            }
            return null;
        });
        Map<UUID, Entity> entities = Map.of(petId, pet);
        Map<UUID, Player> players = Map.of(ownerId, owner);
        Server server = proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getPluginManager" -> pm;
            case "getEntity" -> entities.get(a[0]);
            case "getPlayer" -> players.get(a[0]);
            case "getWorlds" -> List.of(world);
            default -> defaultValue(m.getReturnType());
        });
        Server prev = setBukkitServer(server);
        try {
            FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
            var desc = new org.bukkit.plugin.PluginDescriptionFile(
                    "FuguPlayerUx", "0.1.0-UX", "dev.fugu.playerux.FuguPlayerUxPlugin");
            setField(JavaPlugin.class, plugin, "isEnabled", true);
            setField(JavaPlugin.class, plugin, "server", server);
            setField(JavaPlugin.class, plugin, "newConfig", new YamlConfiguration());
            setField(JavaPlugin.class, plugin, "logger", Logger.getLogger("PetPickupServiceTestR2N3"));
            setField(JavaPlugin.class, plugin, "description", desc);
            setField(JavaPlugin.class, plugin, "pluginMeta", desc);

            PetUpgradeStore store = new PetUpgradeStore(plugin, PetUpgradeConfig.defaults());
            assertTrue(store.setLevel(pet, PetUpgradeType.PICKUP, 2));
            PetPickupService service = new PetPickupService(plugin, store);
            service.trackPet(pet);

            AtomicBoolean removed = new AtomicBoolean(false);
            Location loc = new Location(world, 1, 64, 1);
            PersistentDataContainer throwingPdc = proxy(PersistentDataContainer.class, (p, m, a) -> {
                throw new IllegalStateException("corrupted entity pdc");
            });
            ItemStack stack = stubStack(Material.EMERALD, 1);
            Item failingItem = proxy(Item.class, (p, m, a) -> switch (m.getName()) {
                case "getLocation" -> loc;
                case "getItemStack" -> stack;
                case "canPlayerPickup" -> true;
                case "isDead" -> removed.get();
                case "isValid" -> !removed.get();
                case "getPickupDelay" -> 0;
                case "getPersistentDataContainer" -> throwingPdc;
                case "getOwner" -> null;
                case "remove" -> {
                    removed.set(true);
                    yield null;
                }
                default -> defaultValue(m.getReturnType());
            });
            nearbyItems.add(failingItem);

            service.tickPickup();
            assertEquals(0, callEventCount.get(), "failing PDC read must fail closed before pickup event");
            assertFalse(removed.get());
            assertNull(slots[0]);
        } finally {
            setBukkitServer(prev);
        }
    }

    private static PersistentDataContainer mapPdc(Map<NamespacedKey, Object> map) {
        return proxy(PersistentDataContainer.class, (p, m, a) -> switch (m.getName()) {
            case "get" -> map.get(a[0]);
            case "set" -> {
                map.put((NamespacedKey) a[0], a[2]);
                yield null;
            }
            case "remove" -> {
                map.remove(a[0]);
                yield null;
            }
            case "has" -> map.containsKey(a[0]);
            default -> null;
        });
    }

    private static ItemStack stubStack(Material material, int amount) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public boolean hasItemMeta() {
                return false;
            }

            @Override
            public ItemMeta getItemMeta() {
                return null;
            }

            @Override
            public int getMaxStackSize() {
                return 64;
            }

            @Override
            public boolean isSimilar(ItemStack stack) {
                return stack != null && stack.getType() == material;
            }

            @Override
            public ItemStack clone() {
                return stubStack(material, amount);
            }
        };
    }

    @FunctionalInterface
    private interface BoolSupplier {
        boolean get();
    }

    private static Item fakeGroundItem(
            World world, ItemStack stack, BoolSupplier canPlayerPickup, AtomicBoolean removed) {
        Location loc = new Location(world, 1, 64, 1);
        PersistentDataContainer pdc = mapPdc(Map.of());
        return proxy(Item.class, (p, m, a) -> switch (m.getName()) {
            case "getLocation" -> loc;
            case "getItemStack" -> stack;
            case "canPlayerPickup" -> canPlayerPickup.get();
            case "isDead" -> removed.get();
            case "isValid" -> !removed.get();
            case "getPickupDelay" -> 0;
            case "getPersistentDataContainer" -> pdc;
            case "getOwner" -> null;
            case "remove" -> {
                removed.set(true);
                yield null;
            }
            default -> defaultValue(m.getReturnType());
        });
    }

    private static Fox fakeFox(
            UUID petId,
            UUID ownerId,
            World world,
            Map<NamespacedKey, Object> pdcMap,
            List<Item> nearby,
            double hp,
            double maxHp) {
        org.bukkit.entity.AnimalTamer owner = proxy(org.bukkit.entity.AnimalTamer.class, (p, m, a) -> "getUniqueId".equals(m.getName()) ? ownerId : null);
        PersistentDataContainer pdc = mapPdc(pdcMap);
        Location loc = new Location(world, 0, 64, 0);
        return proxy(Fox.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> petId;
            case "getType" -> EntityType.FOX;
            case "isDead" -> false;
            case "isValid" -> true;
            case "getWorld" -> world;
            case "getLocation" -> loc;
            case "getFirstTrustedPlayer" -> owner;
            case "getPersistentDataContainer" -> pdc;
            case "getNearbyEntities" -> new ArrayList<Entity>(nearby);
            case "getHealth" -> hp;
            default -> defaultValue(m.getReturnType());
        });
    }

    private static Player fakePlayer(UUID playerId, World world, GameMode mode, ItemStack[] slots) {
        PlayerInventory inv = proxy(PlayerInventory.class, (p, m, a) -> switch (m.getName()) {
            case "getStorageContents" -> slots;
            case "addItem" -> {
                Map<Integer, ItemStack> leftover = new LinkedHashMap<>();
                if (a.length == 1 && a[0] instanceof ItemStack[] stacks) {
                    for (int i = 0; i < stacks.length; i++) {
                        int empty = -1;
                        for (int j = 0; j < slots.length; j++) {
                            if (slots[j] == null || slots[j].isEmpty()) {
                                empty = j;
                                break;
                            }
                        }
                        if (empty >= 0) {
                            slots[empty] = stacks[i].clone();
                        } else {
                            leftover.put(i, stacks[i]);
                        }
                    }
                }
                yield leftover;
            }
            default -> defaultValue(m.getReturnType());
        });
        Location loc = new Location(world, 2, 64, 2);
        return proxy(Player.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> playerId;
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> world;
            case "getLocation" -> loc;
            case "getGameMode" -> mode;
            case "getInventory" -> inv;
            default -> defaultValue(m.getReturnType());
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(
                PetPickupServiceTest.class.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "Test" + type.getSimpleName();
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        };
                    }
                    Object res = handler.invoke(proxy, method, args == null ? new Object[0] : args);
                    return res != null ? res : defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        Method alloc = unsafeClass.getMethod("allocateInstance", Class.class);
        return (T) alloc.invoke(unsafe, type);
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Server setBukkitServer(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            Server prev = (Server) field.get(null);
            field.set(null, server);
            return prev;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot update Bukkit.server", ex);
        }
    }
}
