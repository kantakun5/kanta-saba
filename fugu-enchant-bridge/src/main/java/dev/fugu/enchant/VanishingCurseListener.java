package dev.fugu.enchant;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Curse of Vanishing for any item that carries the enchant (including gacha blocks). Removes from
 * drops, keep-list, and inventory on death. Wins over Binding keep. Soft-cap → wipe chance for the
 * rest of the inventory ({@code soft/softCap}, 2048 → 100%).
 */
public final class VanishingCurseListener implements Listener {
    private final EnchantBridgeConfig config;

    public VanishingCurseListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    static boolean hasVanishing(ItemStack stack) {
        return EnchantLevels.level(stack, Enchantment.VANISHING_CURSE) > 0;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getEntity();
        PlayerInventory inv = player.getInventory();
        int maxSoft = maxVanishingSoft(inv);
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
        event.getDrops().removeIf(VanishingCurseListener::hasVanishing);
        event.getItemsToKeep().removeIf(VanishingCurseListener::hasVanishing);
    }

    private int maxVanishingSoft(PlayerInventory inv) {
        int softCap = config.softCap(Enchantment.VANISHING_CURSE);
        int max = 0;
        max = Math.max(max, softOf(inv.getItemInMainHand(), softCap));
        max = Math.max(max, softOf(inv.getItemInOffHand(), softCap));
        max = Math.max(max, softOf(inv.getHelmet(), softCap));
        max = Math.max(max, softOf(inv.getChestplate(), softCap));
        max = Math.max(max, softOf(inv.getLeggings(), softCap));
        max = Math.max(max, softOf(inv.getBoots(), softCap));
        for (ItemStack stack : inv.getContents()) {
            max = Math.max(max, softOf(stack, softCap));
        }
        return max;
    }

    private static int softOf(ItemStack stack, int softCap) {
        return EnchantHands.soft(EnchantLevels.level(stack, Enchantment.VANISHING_CURSE), softCap);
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
        clearIfVanishing(inv.getItemInMainHand(), inv::setItemInMainHand);
        clearIfVanishing(inv.getItemInOffHand(), inv::setItemInOffHand);
        clearIfVanishing(inv.getHelmet(), inv::setHelmet);
        clearIfVanishing(inv.getChestplate(), inv::setChestplate);
        clearIfVanishing(inv.getLeggings(), inv::setLeggings);
        clearIfVanishing(inv.getBoots(), inv::setBoots);
        ItemStack[] contents = inv.getContents();
        boolean changed = false;
        for (int i = 0; i < contents.length; i++) {
            if (hasVanishing(contents[i])) {
                contents[i] = null;
                changed = true;
            }
        }
        if (changed) {
            inv.setContents(contents);
        }
    }

    private static void clearIfVanishing(ItemStack stack, java.util.function.Consumer<ItemStack> clear) {
        if (hasVanishing(stack)) {
            clear.accept(null);
        }
    }
}
