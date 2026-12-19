package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

/**
 * Pure-logic tests for {@link InventoryReader}: constructing Bukkit {@code ItemStack}s
 * without a server is not reliable in this environment, so merge/sort/validation rules
 * are verified through {@code aggregate} with fake stack observations.
 */
final class InventoryReaderTest {

    private static InventoryReader.StackAmount stack(String material, long amount) {
        return new InventoryReader.StackAmount(material, amount);
    }

    @Test
    void aggregatesDuplicatesAcrossSourcesSortedByAmountThenName() {
        List<PlayerDataSnapshot.MaterialCount> result = InventoryReader.aggregate(List.of(
                stack("DIAMOND", 3),
                stack("IRON_INGOT", 10),
                stack("DIAMOND", 2),
                stack("APPLE", 5),
                stack("BREAD", 5)));

        // Amount descending, then material name ascending for ties.
        assertEquals(List.of(
                new PlayerDataSnapshot.MaterialCount("IRON_INGOT", 10),
                new PlayerDataSnapshot.MaterialCount("APPLE", 5),
                new PlayerDataSnapshot.MaterialCount("BREAD", 5),
                new PlayerDataSnapshot.MaterialCount("DIAMOND", 5)), result);
    }

    @Test
    void skipsAirBlankFreeFormAndNonPositiveAmounts() {
        List<PlayerDataSnapshot.MaterialCount> result = InventoryReader.aggregate(List.of(
                stack("AIR", 5),
                stack("AIR", 0),
                stack("STONE", -3),
                stack("STONE", 0),
                stack(null, 4),
                stack("", 4),
                stack("Diamond Sword", 1),
                stack("diamond", 1),
                stack("1STONE", 1),
                stack("STONE", 7)));

        assertEquals(
                List.of(new PlayerDataSnapshot.MaterialCount("STONE", 7)), result);
    }

    @Test
    void catalogNameValidation() {
        assertTrue(InventoryReader.isCatalogMaterialName("DIAMOND"));
        assertTrue(InventoryReader.isCatalogMaterialName("IRON_INGOT"));
        assertTrue(InventoryReader.isCatalogMaterialName("A"));
        assertFalse(InventoryReader.isCatalogMaterialName(null));
        assertFalse(InventoryReader.isCatalogMaterialName(""));
        assertFalse(InventoryReader.isCatalogMaterialName("diamond"));
        assertFalse(InventoryReader.isCatalogMaterialName("DIAMOND SWORD"));
        assertFalse(InventoryReader.isCatalogMaterialName("9LIVES"));
        assertFalse(InventoryReader.isCatalogMaterialName("X".repeat(65)));
    }

    @Test
    void aggregateToleratesNullAndResultIsUnmodifiable() {
        assertTrue(InventoryReader.aggregate(null).isEmpty());
        assertTrue(InventoryReader.aggregate(List.of()).isEmpty());
        List<PlayerDataSnapshot.MaterialCount> result = InventoryReader.aggregate(List.of(stack("STONE", 1)));
        assertThrows(UnsupportedOperationException.class,
                () -> result.add(new PlayerDataSnapshot.MaterialCount("DIRT", 1)));
    }

    @Test
    void readAggregatesOfNullPlayerReturnsNull() {
        // Patrol C-5: null means unavailable, never a definite empty-inventory success.
        assertNull(new InventoryReader().readAggregates(null));
    }

    @Test
    void readAggregatesReturnsNullWhenInventoryAccessFails() {
        // Whole-read failure injection (patrol C-5): getInventory() throws.
        Player failing = (Player) Proxy.newProxyInstance(
                InventoryReaderTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    throw new IllegalStateException("injected failure");
                });
        assertNull(new InventoryReader().readAggregates(failing));
    }

    @Test
    void readAggregatesReturnsNullWhenEnderAccessFailsMidRead() {
        // Inventory itself reads fine (empty), then ender-chest access throws: the
        // failure is whole-read, so the result must be null rather than a partial
        // (here: empty) aggregate presented as success.
        PlayerInventory emptyInventory = (PlayerInventory) Proxy.newProxyInstance(
                InventoryReaderTest.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getStorageContents", "getArmorContents" -> new ItemStack[0];
                    case "getItemInOffHand" -> null;
                    default -> throw new IllegalStateException("unexpected call: " + method.getName());
                });
        Player player = (Player) Proxy.newProxyInstance(
                InventoryReaderTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInventory" -> emptyInventory;
                    case "getEnderChest" ->
                            throw new IllegalStateException("injected ender failure");
                    default -> throw new IllegalStateException("unexpected call: " + method.getName());
                });
        assertNull(new InventoryReader().readAggregates(player));
    }
}
