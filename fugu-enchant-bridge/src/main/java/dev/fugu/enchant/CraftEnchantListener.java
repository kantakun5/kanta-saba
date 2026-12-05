package dev.fugu.enchant;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Carries ingredient enchantments to single-item crafting results (max-level inheritance) and
 * propagates {@code fugu:gacha_prize} whenever any ingredient carries it (ECO-C02 / P0-1).
 */
final class CraftEnchantListener implements Listener {
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;

    CraftEnchantListener(EnchantLoreService lore, EnchantBridgeConfig config) {
        this.lore = lore;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPrepare(PrepareItemCraftEvent event) {
        ItemStack result = event.getInventory().getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        boolean anyGachaPrize = hasAnyGachaPrize(event.getInventory().getMatrix());
        boolean transferEnchants =
                config.enabled()
                        && CraftEnchantRules.isTransferable(result)
                        && (event.getRecipe() == null
                                || event.getRecipe().getResult().getAmount() == 1);
        Map<String, Integer> merged = new LinkedHashMap<>();
        if (transferEnchants) {
            for (ItemStack ingredient : event.getInventory().getMatrix()) {
                if (ingredient == null || ingredient.getType().isAir()) {
                    continue;
                }
                for (Map.Entry<Enchantment, Integer> entry :
                        EnchantStatLore.enchantsOf(ingredient).entrySet()) {
                    CraftEnchantMath.mergeMax(
                            merged, entry.getKey().getKey().toString(), entry.getValue());
                }
            }
        }
        if (merged.isEmpty() && !anyGachaPrize) {
            return;
        }
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return;
        }
        boolean changed = false;
        if (anyGachaPrize) {
            changed |= EnchantTrueLevels.markGachaPrize(meta);
        }
        if (!merged.isEmpty()) {
            ItemStack base = event.getRecipe() == null ? result : event.getRecipe().getResult();
            for (Map.Entry<String, Integer> entry : merged.entrySet()) {
                NamespacedKey key = NamespacedKey.fromString(entry.getKey());
                if (key == null) {
                    continue;
                }
                Enchantment enchantment = Registry.ENCHANTMENT.get(key);
                if (enchantment == null) {
                    continue;
                }
                int current = EnchantLevels.level(base, enchantment);
                int total = CraftEnchantMath.combineLevel(current, entry.getValue());
                if (total <= 0) {
                    continue;
                }
                meta.addEnchant(enchantment, CraftEnchantMath.vanillaStore(total), true);
                EnchantTrueLevels.write(meta, enchantment, total);
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        result.setItemMeta(meta);
        if (!merged.isEmpty() && lore != null) {
            lore.refresh(result);
        }
        event.getInventory().setResult(result);
    }

    static boolean hasAnyGachaPrize(ItemStack[] matrix) {
        if (matrix == null) {
            return false;
        }
        for (ItemStack ingredient : matrix) {
            if (EnchantTrueLevels.hasGachaPrize(ingredient)) {
                return true;
            }
        }
        return false;
    }
}
