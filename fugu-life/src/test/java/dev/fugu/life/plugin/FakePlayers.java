package dev.fugu.life.plugin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Minimal Bukkit fakes (dynamic proxies, no server) for plugin tests: players
 * capture chat and plugin messages, worlds expose a UID, and the server proxy
 * resolves {@code getPlayerExact} by name. Only the surface used by the Wave 3
 * bridge/executor is implemented; everything else returns a type default.
 */
final class FakePlayers {

    private FakePlayers() {
    }

    record SentPluginMessage(String channel, byte[] bytes) {
    }

    static final class FakePlayer {
        final String name;
        final UUID id;
        final UUID worldId;
        final int blockX;
        final int blockY;
        final int blockZ;
        final List<String> chat = new ArrayList<>();
        final List<SentPluginMessage> pluginMessages = new ArrayList<>();
        boolean online = true;
        Player player;
        World world;
        final ItemStack[] inventory = new ItemStack[41];
        PlayerInventory inventoryProxy;

        FakePlayer(String name, UUID id, UUID worldId, int blockX, int blockY, int blockZ) {
            this.name = name;
            this.id = id;
            this.worldId = worldId;
            this.blockX = blockX;
            this.blockY = blockY;
            this.blockZ = blockZ;
            this.inventoryProxy = inventoryProxy(this);
        }

        /** Sum of amounts across inventory slots holding the given material name. */
        int inventoryAmountOf(String materialName) {
            int total = 0;
            for (ItemStack stack : inventory) {
                if (stack != null && stack.getType() != null
                        && materialName.equals(stack.getType().name())) {
                    total += stack.getAmount();
                }
            }
            return total;
        }

        List<SentPluginMessage> sentOn(String channel) {
            return pluginMessages.stream().filter(m -> m.channel().equals(channel)).toList();
        }
    }

    static final class Harness {
        final Map<String, FakePlayer> byName = new HashMap<>();
        final Map<UUID, FakePlayer> byId = new HashMap<>();
        Server server;

        FakePlayer add(String name, UUID id, UUID worldId) {
            return add(name, id, worldId, 10, 64, -5);
        }

        FakePlayer add(String name, UUID id, UUID worldId, int x, int y, int z) {
            FakePlayer fake = new FakePlayer(name, id, worldId, x, y, z);
            fake.world = worldProxy(worldId);
            fake.player = playerProxy(fake);
            byName.put(name, fake);
            byId.put(id, fake);
            if (server == null) {
                server = serverProxy();
            }
            return fake;
        }

        private Player playerProxy(FakePlayer fake) {
            InvocationHandler handler = (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "getUniqueId" -> fake.id;
                    case "getName", "getDisplayName" -> fake.name;
                    case "getWorld" -> fake.world;
                    case "getInventory" -> fake.inventoryProxy;
                    case "getLocation" -> new Location(fake.world, fake.blockX, fake.blockY, fake.blockZ);
                    case "isOnline" -> fake.online;
                    case "getServer" -> server;
                    case "sendMessage" -> {
                        captureChat(fake, args);
                        yield null;
                    }
                    case "sendPluginMessage" -> {
                        if (args != null && args.length == 3 && args[1] instanceof String channel
                                && args[2] instanceof byte[] bytes) {
                            fake.pluginMessages.add(new SentPluginMessage(channel, bytes.clone()));
                        }
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(fake);
                    case "toString" -> "FakePlayer(" + fake.name + ")";
                    default -> defaultValue(method.getReturnType());
                };
            };
            return (Player) Proxy.newProxyInstance(
                    FakePlayers.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
        }

        private Server serverProxy() {
            InvocationHandler handler = (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "getPlayerExact" -> args != null && args.length == 1
                            && args[0] instanceof String name && byName.containsKey(name)
                            ? byName.get(name).player : null;
                    case "getPlayer" -> args != null && args.length == 1
                            && args[0] instanceof UUID uuid && byId.containsKey(uuid)
                            ? byId.get(uuid).player : null;
                    case "getName" -> "FakeServer";
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(this);
                    case "toString" -> "FakeServer";
                    default -> defaultValue(method.getReturnType());
                };
            };
            return (Server) Proxy.newProxyInstance(
                    FakePlayers.class.getClassLoader(), new Class<?>[] {Server.class}, handler);
        }
    }

    private static PlayerInventory inventoryProxy(FakePlayer fake) {
        InvocationHandler handler = (proxy, method, args) -> {
            return switch (method.getName()) {
                case "getSize" -> fake.inventory.length;
                case "getItem" -> {
                    int slot = (Integer) args[0];
                    yield slot >= 0 && slot < fake.inventory.length ? fake.inventory[slot] : null;
                }
                case "setItem" -> {
                    int slot = (Integer) args[0];
                    if (slot >= 0 && slot < fake.inventory.length) {
                        fake.inventory[slot] = (ItemStack) args[1];
                    }
                    yield null;
                }
                case "addItem" -> {
                    java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
                    ItemStack[] items = (ItemStack[]) args[0];
                    int next = 0;
                    for (ItemStack item : items) {
                        boolean placed = false;
                        for (int slot = 0; slot < fake.inventory.length; slot++) {
                            if (fake.inventory[slot] == null) {
                                fake.inventory[slot] = item;
                                placed = true;
                                break;
                            }
                        }
                        if (!placed) {
                            leftover.put(next++, item);
                        }
                    }
                    yield leftover;
                }
                case "getContents", "getStorageContents" -> fake.inventory.clone();
                case "clear" -> {
                    Arrays.fill(fake.inventory, null);
                    yield null;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(fake);
                case "toString" -> "FakeInventory(" + fake.name + ")";
                default -> defaultValue(method.getReturnType());
            };
        };
        return (PlayerInventory) Proxy.newProxyInstance(
                FakePlayers.class.getClassLoader(), new Class<?>[] {PlayerInventory.class}, handler);
    }

    private static World worldProxy(UUID worldId) {
        InvocationHandler handler = (proxy, method, args) -> {
            return switch (method.getName()) {
                case "getUID" -> worldId;
                case "getName" -> "fake-world";
                case "equals" -> proxy == args[0];
                case "hashCode" -> worldId.hashCode();
                case "toString" -> "FakeWorld(" + worldId + ")";
                default -> defaultValue(method.getReturnType());
            };
        };
        return (World) Proxy.newProxyInstance(
                FakePlayers.class.getClassLoader(), new Class<?>[] {World.class}, handler);
    }

    private static void captureChat(FakePlayer fake, Object[] args) {
        if (args == null || args.length == 0 || args[0] == null) {
            return;
        }
        if (args[0] instanceof String text) {
            fake.chat.add(text);
        } else if (args[0] instanceof String[] texts) {
            fake.chat.addAll(Arrays.asList(texts));
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            if (List.class.isAssignableFrom(type)) {
                return List.of();
            }
            if (Map.class.isAssignableFrom(type)) {
                return Map.of();
            }
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
