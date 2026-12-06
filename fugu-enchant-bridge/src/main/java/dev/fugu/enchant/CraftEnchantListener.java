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
 * Carries ingredient enchantments to the crafting result. Levels of the same enchantment add;
 * true levels above the vanilla 255 store are kept in PDC by {@link EnchantTrueLevels}. Gacha
 * prizes keep {@code fugu:gacha_prize} on the result so crafting cannot launder the tag.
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
        if (!config.enabled()) {
            return;
        }
        ItemStack result = event.getInventory().getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        ItemStack[] matrix = event.getInventory().getMatrix();
        boolean gachaPrize = matrixHasGachaPrize(matrix);
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (ItemStack ingredient : matrix) {
            if (ingredient == null || ingredient.getType().isAir()) {
                continue;
            }
            for (Map.Entry<Enchantment, Integer> entry : EnchantStatLore.enchantsOf(ingredient).entrySet()) {
                CraftEnchantMath.add(
                        merged, entry.getKey().getKey().toString(), entry.getValue());
            }
        }
        if (merged.isEmpty() && !gachaPrize) {
            return;
        }
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return;
        }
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
            int total = Math.max(0, current) + Math.max(0, entry.getValue());
            meta.addEnchant(enchantment, CraftEnchantMath.vanillaStore(total), true);
            EnchantTrueLevels.write(meta, enchantment, total);
        }
        if (gachaPrize) {
            GachaPrizeTag.mark(meta);
        }
        result.setItemMeta(meta);
        // lore.refresh rewrites item meta; re-apply the tag if the refresh replaced it.
        markAndRefresh(result, gachaPrize, () -> lore.refresh(result));
        event.getInventory().setResult(result);
    }

    /**
     * Applies the gacha tag and runs the lore refresh while guaranteeing the tag survives.
     * Package-private so the craft regression test drives the same sequence as {@link #onPrepare}.
     */
    static void markAndRefresh(ItemStack result, boolean gachaPrize, Runnable refresh) {
        if (result == null) {
            return;
        }
        if (gachaPrize) {
            GachaPrizeTag.mark(result);
        }
        GachaPrizeTag.keepThroughRefresh(result, refresh);
    }

    /** True when any crafting ingredient carries the new or legacy gacha prize marker. */
    static boolean matrixHasGachaPrize(ItemStack[] matrix) {
        if (matrix == null) {
            return false;
        }
        for (ItemStack ingredient : matrix) {
            if (GachaPrizeTag.isGachaPrize(ingredient)) {
                return true;
            }
        }
        return false;
    }
}
