package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

/**
 * B-131 X2: after a container's live contents are captured into the restored item, the block
 * inventory must be emptied before the block goes to air, otherwise vanilla spills the same
 * contents again. A double chest must only empty its own half.
 */
final class RestoredContentsClearTest {
    @Test
    void chestHalfIsClearedButCombinedInventoryIsNot() {
        AtomicInteger halfClears = new AtomicInteger();
        AtomicInteger combinedClears = new AtomicInteger();
        Inventory half = inventoryProxy(halfClears);
        Inventory combined = inventoryProxy(combinedClears);
        Chest chest =
                proxy(
                        Chest.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getBlockInventory" -> half;
                                    case "getInventory" -> combined;
                                    default -> defaultValue(method.getReturnType());
                                });
        Block block =
                proxy(
                        Block.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getState" -> chest;
                                    default -> defaultValue(method.getReturnType());
                                });

        PlacedEnchantSnapshotListener.clearRestoredContents(block);

        assertEquals(1, halfClears.get(), "the restored half must be emptied");
        assertEquals(0, combinedClears.get(), "the other half must keep its contents");
    }

    @Test
    void otherContainerIsCleared() {
        AtomicInteger clears = new AtomicInteger();
        Inventory own = inventoryProxy(clears);
        Container barrel =
                proxy(
                        Container.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getInventory" -> own;
                                    default -> defaultValue(method.getReturnType());
                                });
        Block block =
                proxy(
                        Block.class,
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getState" -> barrel;
                                    default -> defaultValue(method.getReturnType());
                                });

        PlacedEnchantSnapshotListener.clearRestoredContents(block);

        assertEquals(1, clears.get());
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Inventory inventoryProxy(AtomicInteger clears) {
        return proxy(
                Inventory.class,
                (proxy, method, args) -> {
                    if (method.getName().equals("clear")) {
                        clears.incrementAndGet();
                        return null;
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
