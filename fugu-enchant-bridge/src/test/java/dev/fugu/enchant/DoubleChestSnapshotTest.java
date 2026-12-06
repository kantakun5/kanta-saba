package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

/**
 * B-131 P1-C: a double chest's restored item must copy only its own half. Bukkit's
 * {@code Chest#getInventory()} is the combined DoubleChestInventory; {@code getBlockInventory()}
 * is the half. This test uses interface proxies so it needs no running server.
 */
final class DoubleChestSnapshotTest {
    @Test
    void chestUsesBlockInventoryNotCombinedInventory() {
        Inventory blockHalf = inventoryProxy("block-half");
        Inventory combined = inventoryProxy("combined");
        Chest chest =
                proxy(
                        Chest.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getBlockInventory" -> blockHalf;
                                    case "getInventory" -> combined;
                                    default -> defaultValue(method.getReturnType());
                                });
        assertSame(blockHalf, PlacedEnchantSnapshotListener.inventoryForSnapshot(chest));
    }

    @Test
    void otherContainersKeepTheirSingleInventory() {
        Inventory own = inventoryProxy("barrel");
        Container barrel =
                proxy(
                        Container.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getInventory" -> own;
                                    default -> defaultValue(method.getReturnType());
                                });
        assertSame(own, PlacedEnchantSnapshotListener.inventoryForSnapshot(barrel));
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Inventory inventoryProxy(String name) {
        return proxy(
                Inventory.class,
                (proxy, method, args) -> {
                    if (method.getName().equals("toString")) {
                        return name;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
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
