package dev.fugu.jukebox;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.MenuType;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Lightweight headless Paper 26.2 RegistryAccess service for JUnit tests only.
 * Loaded automatically via META-INF/services/io.papermc.paper.registry.RegistryAccess.
 */
public final class TestRegistryAccess implements RegistryAccess {
    private final Map<NamespacedKey, BlockType> blockTypes = new ConcurrentHashMap<>();
    private final Map<NamespacedKey, ItemType> itemTypes = new ConcurrentHashMap<>();
    private final Map<NamespacedKey, MenuType> menuTypes = new ConcurrentHashMap<>();

    private Registry<BlockType> blockRegistry;
    private Registry<ItemType> itemRegistry;
    private Registry<MenuType> menuRegistry;
    private Registry<Keyed> emptyRegistry;

    private synchronized Registry<BlockType> blockRegistry() {
        if (blockRegistry == null) {
            blockRegistry = dynamicRegistry(blockTypes, TestRegistryAccess::createBlockType);
        }
        return blockRegistry;
    }

    private synchronized Registry<ItemType> itemRegistry() {
        if (itemRegistry == null) {
            itemRegistry = dynamicRegistry(itemTypes, TestRegistryAccess::createItemType);
        }
        return itemRegistry;
    }

    private synchronized Registry<MenuType> menuRegistry() {
        if (menuRegistry == null) {
            menuRegistry = dynamicRegistry(menuTypes, TestRegistryAccess::createMenuType);
        }
        return menuRegistry;
    }

    private synchronized Registry<Keyed> emptyRegistry() {
        if (emptyRegistry == null) {
            emptyRegistry = dynamicRegistry(new ConcurrentHashMap<>(), k -> null);
        }
        return emptyRegistry;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes", "removal"})
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        if (type == BlockType.class) return (Registry) blockRegistry();
        if (type == ItemType.class) return (Registry) itemRegistry();
        if (type == MenuType.class) return (Registry) menuRegistry();
        return (Registry) emptyRegistry();
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
        if (registryKey == RegistryKey.BLOCK) return (Registry) blockRegistry();
        if (registryKey == RegistryKey.ITEM) return (Registry) itemRegistry();
        if (registryKey == RegistryKey.MENU) return (Registry) menuRegistry();
        return (Registry) emptyRegistry();
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> dynamicRegistry(Map<NamespacedKey, T> map, Function<NamespacedKey, T> factory) {
        return (Registry<T>) Proxy.newProxyInstance(
                TestRegistryAccess.class.getClassLoader(),
                new Class<?>[]{Registry.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (("get".equals(name) || "getOrThrow".equals(name)) && args != null && args.length == 1 && args[0] instanceof NamespacedKey key) {
                        return map.computeIfAbsent(key, factory);
                    }
                    if ("stream".equals(name)) {
                        return Stream.empty();
                    }
                    if ("iterator".equals(name)) {
                        return Collections.emptyIterator();
                    }
                    if ("size".equals(name)) {
                        return map.size();
                    }
                    return defaultReturn(method.getReturnType());
                }
        );
    }

    private static BlockType createBlockType(NamespacedKey key) {
        String lower = key.getKey().toLowerCase(Locale.ROOT);
        boolean air = "air".equals(lower) || "cave_air".equals(lower) || "void_air".equals(lower);
        return (BlockType) Proxy.newProxyInstance(
                TestRegistryAccess.class.getClassLoader(),
                new Class<?>[]{BlockType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "isAir" -> air;
                    case "equals" -> proxy == args[0] || (args[0] instanceof BlockType bt && key.equals(bt.getKey()));
                    case "hashCode" -> key.hashCode();
                    case "toString" -> "TestBlockType[" + key + "]";
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static ItemType createItemType(NamespacedKey key) {
        String lower = key.getKey().toLowerCase(Locale.ROOT);
        boolean record = lower.startsWith("music_disc_");
        return (ItemType) Proxy.newProxyInstance(
                TestRegistryAccess.class.getClassLoader(),
                new Class<?>[]{ItemType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "isRecord" -> record;
                    case "getMaxStackSize" -> 64;
                    case "equals" -> proxy == args[0] || (args[0] instanceof ItemType it && key.equals(it.getKey()));
                    case "hashCode" -> key.hashCode();
                    case "toString" -> "TestItemType[" + key + "]";
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static MenuType createMenuType(NamespacedKey key) {
        return (MenuType) Proxy.newProxyInstance(
                TestRegistryAccess.class.getClassLoader(),
                new Class<?>[]{MenuType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "equals" -> proxy == args[0] || (args[0] instanceof MenuType mt && key.equals(mt.getKey()));
                    case "hashCode" -> key.hashCode();
                    case "toString" -> "TestMenuType[" + key + "]";
                    default -> defaultReturn(method.getReturnType());
                }
        );
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == short.class) return (short) 0;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        if (rt == Iterator.class) return Collections.emptyIterator();
        return null;
    }
}
