package dev.fugu.gacha;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.MenuType;

/** Minimal headless Paper 26.2 RegistryAccess for unit tests (test classpath only). */
public final class TestRegistryAccess implements RegistryAccess {
    private final Map<Class<?>, Registry<?>> registries = new ConcurrentHashMap<>();

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return (Registry) registries.computeIfAbsent(type, TestRegistryAccess::proxyRegistry);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
        if (registryKey == RegistryKey.BLOCK) {
            return (Registry) getRegistry(BlockType.class);
        }
        if (registryKey == RegistryKey.ITEM) {
            return (Registry) getRegistry(ItemType.class);
        }
        if (registryKey == RegistryKey.MENU) {
            return (Registry) getRegistry(MenuType.class);
        }
        if (registryKey == RegistryKey.SOUND_EVENT) {
            return (Registry) getRegistry(Sound.class);
        }
        return (Registry) registries.computeIfAbsent(Keyed.class, TestRegistryAccess::proxyRegistry);
    }

    private static Registry<?> proxyRegistry(Class<?> elemType) {
        Map<NamespacedKey, Object> cache = new ConcurrentHashMap<>();
        return (Registry<?>) Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (("get".equals(name) || "getOrThrow".equals(name))
                            && args != null
                            && args.length == 1
                            && args[0] instanceof NamespacedKey key) {
                        return cache.computeIfAbsent(key, k -> proxyElement(elemType, k));
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object proxyElement(Class<?> elemType, NamespacedKey key) {
        Class<?> iface = elemType.isInterface() ? elemType : Keyed.class;
        return Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "isAir" -> "air".equals(key.getKey()) || key.getKey().endsWith("_air");
                    case "getMaxStackSize" -> key.getKey().endsWith("_sword") ? 1 : 64;
                    case "toString" -> key.toString();
                    case "hashCode" -> key.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }
}
