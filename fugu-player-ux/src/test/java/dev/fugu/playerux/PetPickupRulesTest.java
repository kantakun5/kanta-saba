package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class PetPickupRulesTest {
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
        };
    }

    private static Item fakeItemWithPdc(Map<NamespacedKey, Object> pdcValues) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "get" -> pdcValues.get(a[0]);
                    case "has" -> pdcValues.containsKey(a[0]);
                    default -> null;
                });
        return (Item) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {Item.class},
                (p, m, a) -> "getPersistentDataContainer".equals(m.getName()) ? pdc : null);
    }

    @Test
    void excludesRaidWorldNonSurvivalModesAndOutOfRangeOwners() {
        assertTrue(PetPickupRules.isWorldEligible("world"));
        assertTrue(PetPickupRules.isWorldEligible("world_nether"));
        assertFalse(PetPickupRules.isWorldEligible("fugu_raid"));
        assertFalse(PetPickupRules.isWorldEligible(null));

        assertTrue(PetPickupRules.isEligibleGameMode(GameMode.SURVIVAL));
        assertTrue(PetPickupRules.isEligibleGameMode(GameMode.ADVENTURE));
        assertFalse(PetPickupRules.isEligibleGameMode(GameMode.CREATIVE));
        assertFalse(PetPickupRules.isEligibleGameMode(GameMode.SPECTATOR));

        assertTrue(PetPickupRules.isWithinOwnerRange(48.0d * 48.0d));
        assertFalse(PetPickupRules.isWithinOwnerRange(48.1d * 48.1d));
        assertTrue(PetPickupRules.isWithinPickupRadius(9.0d, 3.0d));
        assertFalse(PetPickupRules.isWithinPickupRadius(9.1d, 3.0d));
    }

    @Test
    void rejectsForeignOwnersPickupDelayEscrowTokenAndRaidLoot() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        assertTrue(PetPickupRules.isOwnerAllowed(owner, null));
        assertTrue(PetPickupRules.isOwnerAllowed(owner, owner));
        assertFalse(PetPickupRules.isOwnerAllowed(owner, stranger));
        assertFalse(PetPickupRules.isOwnerAllowed(null, owner));

        assertTrue(PetPickupRules.isItemEntityCollectible(false, true, 0, false, false));
        assertFalse(PetPickupRules.isItemEntityCollectible(true, true, 0, false, false));
        assertFalse(PetPickupRules.isItemEntityCollectible(false, false, 0, false, false));
        assertFalse(PetPickupRules.isItemEntityCollectible(false, true, 1, false, false));
        assertFalse(PetPickupRules.isItemEntityCollectible(false, true, 0, true, false));
        assertFalse(PetPickupRules.isItemEntityCollectible(false, true, 0, false, true));

        Item escrowItem = fakeItemWithPdc(Map.of(DeathKeepService.ESCROW_DROP_TOKEN_KEY, "e1:0"));
        assertTrue(PetPickupRules.hasEscrowToken(escrowItem, stubStack(Material.DIAMOND, 1)));
        assertFalse(PetPickupRules.hasRaidLootTag(escrowItem, stubStack(Material.DIAMOND, 1)));

        Item raidItem = fakeItemWithPdc(Map.of(PetPickupRules.RAID_LOOT_KEY, (byte) 1));
        assertTrue(PetPickupRules.hasRaidLootTag(raidItem, stubStack(Material.GOLD_INGOT, 1)));
    }

    @Test
    void zeroLossAddOutcomeHandlesEmptyPartialAndFullInventory() {
        // All collected (empty leftover)
        PetPickupRules.AddOutcome allFit = PetPickupRules.computeRemainingAfterAdd(64, Map.of());
        assertEquals(0, allFit.remainingAmount());
        assertTrue(allFit.shouldRemove());
        assertTrue(allFit.anyCollected());

        // Partial fit (20 remaining out of 64)
        Map<Integer, ItemStack> partialLeft = new LinkedHashMap<>();
        partialLeft.put(0, stubStack(Material.COBBLESTONE, 20));
        PetPickupRules.AddOutcome partial = PetPickupRules.computeRemainingAfterAdd(64, partialLeft);
        assertEquals(20, partial.remainingAmount());
        assertFalse(partial.shouldRemove());
        assertTrue(partial.anyCollected());

        // Full inventory (64 remaining out of 64 -> must NOT remove item!)
        Map<Integer, ItemStack> fullLeft = new LinkedHashMap<>();
        fullLeft.put(0, stubStack(Material.COBBLESTONE, 64));
        PetPickupRules.AddOutcome full = PetPickupRules.computeRemainingAfterAdd(64, fullLeft);
        assertEquals(64, full.remainingAmount());
        assertFalse(full.shouldRemove());
        assertFalse(full.anyCollected());
    }

    @Test
    void r2N3PdcReadExceptionsAreFailClosedProtected() {
        Item entityPdcBoom = (Item) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {Item.class},
                (p, m, a) -> {
                    if ("getPersistentDataContainer".equals(m.getName())) {
                        throw new IllegalStateException("entity pdc unavailable");
                    }
                    return null;
                });
        assertTrue(PetPickupRules.hasEscrowToken(entityPdcBoom, stubStack(Material.DIAMOND, 1)));
        assertTrue(PetPickupRules.hasRaidLootTag(entityPdcBoom, stubStack(Material.DIAMOND, 1)));

        PersistentDataContainer throwingPdc = (PersistentDataContainer) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> {
                    throw new IllegalStateException("pdc has/get boom");
                });
        Item entityMethodBoom = (Item) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {Item.class},
                (p, m, a) -> "getPersistentDataContainer".equals(m.getName()) ? throwingPdc : null);
        assertTrue(PetPickupRules.hasEscrowToken(entityMethodBoom, stubStack(Material.DIAMOND, 1)));
        assertTrue(PetPickupRules.hasRaidLootTag(entityMethodBoom, stubStack(Material.DIAMOND, 1)));

        Item cleanEntity = fakeItemWithPdc(Map.of());
        ItemMeta metaWithThrowingPdc = (ItemMeta) Proxy.newProxyInstance(
                PetPickupRulesTest.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (p, m, a) -> "getPersistentDataContainer".equals(m.getName()) ? throwingPdc : null);
        ItemStack throwingStack = new ItemStack() {
            @Override
            public Material getType() {
                return Material.DIAMOND;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return metaWithThrowingPdc;
            }
        };
        assertTrue(PetPickupRules.hasEscrowToken(cleanEntity, throwingStack));
        assertTrue(PetPickupRules.hasRaidLootTag(cleanEntity, throwingStack));
    }
}
