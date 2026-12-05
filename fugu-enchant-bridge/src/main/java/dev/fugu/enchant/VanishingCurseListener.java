package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Curse of Vanishing for any item that carries the enchant (including gacha blocks, stored books,
 * and nested containers). Removes from drops, keep-list, and inventory on death. Wins over Binding
 * keep. Soft-cap → wipe chance for the rest of the inventory ({@code soft/softCap}, 2048 → 100%).
 */
public final class VanishingCurseListener implements Listener {
    static final int MAX_CONTAINER_DEPTH = 4;
    private final EnchantBridgeConfig config;

    public VanishingCurseListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    static int vanishingLevel(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0;
        }
        int level = EnchantLevels.level(stack, Enchantment.VANISHING_CURSE);
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof EnchantmentStorageMeta storage) {
                Integer stored = storage.getStoredEnchants().get(Enchantment.VANISHING_CURSE);
                if (stored != null && stored > level) {
                    level = stored;
                }
            }
        }
        return Math.max(0, level);
    }

    static boolean hasVanishing(ItemStack stack) {
        return vanishingLevel(stack) > 0;
    }

    static int maxVanishingSoftRecursive(ItemStack stack, int softCap, int depth) {
        if (stack == null || stack.getType().isAir() || depth > MAX_CONTAINER_DEPTH) {
            return 0;
        }
        int max = EnchantHands.soft(vanishingLevel(stack), softCap);
        ItemContainerContents containerData = safeContainerContents(stack);
        if (containerData != null) {
            for (ItemStack child : containerData.contents()) {
                max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1));
            }
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BlockStateMeta bsm
                    && bsm.hasBlockState()
                    && bsm.getBlockState() instanceof Container c) {
                for (ItemStack child : c.getInventory().getContents()) {
                    max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1));
                }
            }
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                for (ItemStack child : bundle.getItems()) {
                    max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1));
                }
            }
        }
        return max;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getEntity();
        PlayerInventory inv = player.getInventory();
        int maxSoft = maxVanishingSoft(inv, event.getDrops());
        boolean wipeAll =
                maxSoft > 0
                        && ThreadLocalRandom.current().nextDouble()
                                < config.vanishingInventoryWipeChance(maxSoft);

        if (wipeAll) {
            wipeInventory(inv);
            event.getDrops().clear();
            event.getItemsToKeep().clear();
            return;
        }

        stripInventory(inv);
        stripItemList(event.getDrops());
        stripItemList(event.getItemsToKeep());
    }

    private int maxVanishingSoft(PlayerInventory inv, List<ItemStack> drops) {
        int softCap = config.softCap(Enchantment.VANISHING_CURSE);
        int max = 0;
        max = Math.max(max, maxVanishingSoftRecursive(inv.getItemInMainHand(), softCap, 0));
        max = Math.max(max, maxVanishingSoftRecursive(inv.getItemInOffHand(), softCap, 0));
        max = Math.max(max, maxVanishingSoftRecursive(inv.getHelmet(), softCap, 0));
        max = Math.max(max, maxVanishingSoftRecursive(inv.getChestplate(), softCap, 0));
        max = Math.max(max, maxVanishingSoftRecursive(inv.getLeggings(), softCap, 0));
        max = Math.max(max, maxVanishingSoftRecursive(inv.getBoots(), softCap, 0));
        for (ItemStack stack : inv.getContents()) {
            max = Math.max(max, maxVanishingSoftRecursive(stack, softCap, 0));
        }
        if (drops != null) {
            for (ItemStack drop : drops) {
                max = Math.max(max, maxVanishingSoftRecursive(drop, softCap, 0));
            }
        }
        return max;
    }

    private static void wipeInventory(PlayerInventory inv) {
        inv.clear();
        inv.setItemInMainHand(null);
        inv.setItemInOffHand(null);
        inv.setHelmet(null);
        inv.setChestplate(null);
        inv.setLeggings(null);
        inv.setBoots(null);
    }

    private static void stripInventory(PlayerInventory inv) {
        clearOrStripIfVanishing(inv.getItemInMainHand(), inv::setItemInMainHand);
        clearOrStripIfVanishing(inv.getItemInOffHand(), inv::setItemInOffHand);
        clearOrStripIfVanishing(inv.getHelmet(), inv::setHelmet);
        clearOrStripIfVanishing(inv.getChestplate(), inv::setChestplate);
        clearOrStripIfVanishing(inv.getLeggings(), inv::setLeggings);
        clearOrStripIfVanishing(inv.getBoots(), inv::setBoots);
        ItemStack[] contents = inv.getContents();
        boolean changed = false;
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType().isAir()) {
                continue;
            }
            if (hasVanishing(item)) {
                contents[i] = null;
                changed = true;
            } else if (stripNestedContainers(item, 0)) {
                changed = true;
            }
        }
        if (changed) {
            inv.setContents(contents);
        }
    }

    private static void clearOrStripIfVanishing(
            ItemStack stack, java.util.function.Consumer<ItemStack> setter) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        if (hasVanishing(stack)) {
            setter.accept(null);
        } else if (stripNestedContainers(stack, 0)) {
            setter.accept(stack);
        }
    }

    private static void stripItemList(List<ItemStack> items) {
        if (items == null) {
            return;
        }
        Iterator<ItemStack> it = items.iterator();
        while (it.hasNext()) {
            ItemStack item = it.next();
            if (hasVanishing(item)) {
                it.remove();
            } else if (item != null && !item.getType().isAir()) {
                stripNestedContainers(item, 0);
            }
        }
    }

    static boolean stripNestedContainers(ItemStack stack, int depth) {
        if (stack == null || stack.getType().isAir() || depth > MAX_CONTAINER_DEPTH) {
            return false;
        }
        boolean changed = false;
        ItemContainerContents containerData = safeContainerContents(stack);
        if (containerData != null) {
            List<ItemStack> updated = new ArrayList<>(containerData.contents().size());
            boolean dataChanged = false;
            for (ItemStack child : containerData.contents()) {
                if (hasVanishing(child)) {
                    updated.add(ItemStack.empty());
                    dataChanged = true;
                } else {
                    if (child != null && !child.getType().isAir()) {
                        dataChanged |= stripNestedContainers(child, depth + 1);
                    }
                    updated.add(child == null ? ItemStack.empty() : child);
                }
            }
            if (dataChanged) {
                stack.setData(
                        DataComponentTypes.CONTAINER,
                        ItemContainerContents.containerContents(updated));
                changed = true;
            }
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BlockStateMeta bsm
                    && bsm.hasBlockState()
                    && bsm.getBlockState() instanceof Container c) {
                Inventory cInv = c.getInventory();
                ItemStack[] cContents = cInv.getContents();
                boolean cChanged = false;
                for (int i = 0; i < cContents.length; i++) {
                    ItemStack child = cContents[i];
                    if (hasVanishing(child)) {
                        cContents[i] = null;
                        cChanged = true;
                    } else if (child != null && !child.getType().isAir()) {
                        cChanged |= stripNestedContainers(child, depth + 1);
                    }
                }
                if (cChanged) {
                    cInv.setContents(cContents);
                    bsm.setBlockState((BlockState) c);
                    stack.setItemMeta(bsm);
                    changed = true;
                }
            }
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                List<ItemStack> kept = new ArrayList<>();
                boolean bChanged = false;
                for (ItemStack child : bundle.getItems()) {
                    if (hasVanishing(child)) {
                        bChanged = true;
                    } else {
                        if (child != null && !child.getType().isAir()) {
                            bChanged |= stripNestedContainers(child, depth + 1);
                        }
                        kept.add(child);
                    }
                }
                if (bChanged) {
                    bundle.setItems(kept);
                    stack.setItemMeta(bundle);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static ItemContainerContents safeContainerContents(ItemStack stack) {
        try {
            return stack.getData(DataComponentTypes.CONTAINER);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
