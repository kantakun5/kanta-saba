package dev.fugu.rpg.catchup;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class CatchUpDropFilterTest {
    @Test
    void allowsPlainWhitelistedVanillaDrops() {
        assertTrue(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ROTTEN_FLESH, 2, 64, false, false));
        assertTrue(
                CatchUpListener.isEligibleDropAttributes(
                        Material.BONE, 1, 64, false, false));
        assertTrue(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ENDER_PEARL, 1, 16, false, false));
        assertTrue(
                CatchUpListener.isEligibleDropAttributes(
                        Material.GOLD_NUGGET, 3, 64, false, false));
        assertTrue(
                CatchUpListener.isEligibleDropAttributes(
                        Material.BREEZE_ROD, 1, 64, false, false));
    }

    @Test
    void rejectsValuablesBlocksAndNonWhitelistedMaterials() {
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.NETHERITE_BLOCK, 64, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.DIAMOND_BLOCK, 64, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.DIAMOND, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.EMERALD, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.GOLD_BLOCK, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.IRON_BLOCK, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.NETHERITE_INGOT, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ANCIENT_DEBRIS, 4, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.TOTEM_OF_UNDYING, 1, 1, false, false));
    }

    @Test
    void rejectsUnstackableItemsMetaItemsAndEquippedDrops() {
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.DIAMOND_SWORD, 1, 1, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.SHULKER_BOX, 1, 1, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ROTTEN_FLESH, 1, 64, true, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ROTTEN_FLESH, 4, 64, false, true));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.AIR, 1, 64, false, false));
        assertFalse(
                CatchUpListener.isEligibleDropAttributes(
                        Material.ROTTEN_FLESH, 0, 64, false, false));
        assertFalse(CatchUpListener.isEligibleDrop(null, List.of()));
    }

    @Test
    void rejectsInventoryHoldersHorsesAllaysAndPickedUpMobs() {
        assertTrue(CatchUpListener.isEligibleEntityFlags(false, false, false, false));
        assertFalse(CatchUpListener.isEligibleEntityFlags(true, false, false, false));
        assertFalse(CatchUpListener.isEligibleEntityFlags(false, true, false, false));
        assertFalse(CatchUpListener.isEligibleEntityFlags(false, false, true, false));
        assertFalse(CatchUpListener.isEligibleEntityFlags(false, false, false, true));
        assertFalse(CatchUpListener.isEligibleEntityForDrops(null));

        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        PersistentDataContainer pdc = fakePdc(store);
        assertFalse(CatchUpListener.hasPickedUpMark(pdc));
        CatchUpListener.markPickedUp(pdc);
        assertTrue(CatchUpListener.hasPickedUpMark(pdc));
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
