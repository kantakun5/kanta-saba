package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Carries ingredient enchantments to single-item crafting results (max-level inheritance) and
 * propagates {@code fugu:gacha_prize} whenever any ingredient carries it (ECO-C02 / P0-1). Also
 * preserves true remaining durability and Binding/Infinity counters on 2x2 craft repairs.
 */
final class CraftEnchantListener implements Listener {
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    CraftEnchantListener(EnchantLoreService lore, EnchantBridgeConfig config) {
        this(lore, config, lore != null ? lore.plugin() : null);
    }

    CraftEnchantListener(EnchantLoreService lore, EnchantBridgeConfig config, JavaPlugin plugin) {
        this.lore = lore;
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPrepare(PrepareItemCraftEvent event) {
        ItemStack result = event.getInventory().getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        ItemStack[] matrix = event.getInventory().getMatrix();
        boolean anyGachaPrize = hasAnyGachaPrize(matrix);
        boolean transferEnchants =
                config.enabled()
                        && CraftEnchantRules.isTransferable(result)
                        && (event.getRecipe() == null
                                || event.getRecipe().getResult().getAmount() == 1);
        Map<String, Integer> merged = new LinkedHashMap<>();
        if (transferEnchants && matrix != null) {
            for (ItemStack ingredient : matrix) {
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
                int current = EnchantLevels.storedOrAppliedLevel(base, enchantment);
                int total = CraftEnchantMath.combineLevel(current, entry.getValue());
                if (total <= 0) {
                    continue;
                }
                int storeLevel = CraftEnchantMath.vanillaStore(total);
                if (meta instanceof EnchantmentStorageMeta storage) {
                    storage.addStoredEnchant(enchantment, storeLevel, true);
                } else {
                    meta.addEnchant(enchantment, storeLevel, true);
                }
                if (total > EnchantTrueLevels.VANILLA_STORE_CAP) {
                    EnchantTrueLevels.write(meta, enchantment, total);
                }
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        result.setItemMeta(meta);
        if (plugin != null && config.enabled()) {
            if (event.isRepair()) {
                applyRepairDurability(matrix, result);
            }
            carryOverCounters(matrix, result);
        }
        if (!merged.isEmpty() && lore != null) {
            lore.refresh(result);
        }
        event.getInventory().setResult(result);
    }

    private void applyRepairDurability(ItemStack[] matrix, ItemStack result) {
        if (matrix == null || !(result.getItemMeta() instanceof Damageable resultDmg)) {
            return;
        }
        List<ItemStack> pair = new ArrayList<>(2);
        for (ItemStack item : matrix) {
            if (item == null || item.getType().isAir()) {
                continue;
            }
            if (item.getType() != result.getType() || !(item.getItemMeta() instanceof Damageable)) {
                return;
            }
            pair.add(item);
        }
        if (pair.size() != 2) {
            return;
        }
        int baseMax = resolveRepairBaseMax(result, pair.get(0), pair.get(1), resultDmg);
        if (baseMax <= 0) {
            return;
        }
        int rem1 = remainingDurability(pair.get(0), baseMax);
        int rem2 = remainingDurability(pair.get(1), baseMax);
        int unbreakingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(result, Enchantment.UNBREAKING),
                        config.softCap(Enchantment.UNBREAKING));
        int targetMax =
                unbreakingSoft > 0 ? UnbreakingDurability.targetMax(baseMax, unbreakingSoft) : baseMax;
        int newRemaining = CraftEnchantMath.repairRemaining(rem1, rem2, baseMax, targetMax);
        int newDamage = Math.max(0, targetMax - newRemaining);
        if (unbreakingSoft > 0) {
            resultDmg.setMaxDamage(targetMax);
            resultDmg.setDamage(newDamage);
            resultDmg
                    .getPersistentDataContainer()
                    .set(UnbreakingDurability.baseKey(plugin), PersistentDataType.INTEGER, baseMax);
        } else {
            int matDefault = UnbreakingDurability.materialDefaultMax(result.getType());
            if (matDefault > 0) {
                resultDmg.setMaxDamage(null);
            } else {
                resultDmg.setMaxDamage(baseMax);
            }
            resultDmg.setDamage(newDamage);
            resultDmg.getPersistentDataContainer().remove(UnbreakingDurability.baseKey(plugin));
        }
        result.setItemMeta(resultDmg);
    }

    private int resolveRepairBaseMax(
            ItemStack result, ItemStack first, ItemStack second, Damageable resultDmg) {
        int matDefault = UnbreakingDurability.materialDefaultMax(result.getType());
        if (matDefault > 0) {
            return matDefault;
        }
        Integer b1 = readStoredBase(first);
        if (b1 != null && b1 > 0) {
            return b1;
        }
        Integer b2 = readStoredBase(second);
        if (b2 != null && b2 > 0) {
            return b2;
        }
        return resultDmg.hasMaxDamage() ? Math.max(0, resultDmg.getMaxDamage()) : 0;
    }

    private Integer readStoredBase(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta m = stack.getItemMeta();
        return m == null
                ? null
                : m.getPersistentDataContainer()
                        .get(UnbreakingDurability.baseKey(plugin), PersistentDataType.INTEGER);
    }

    private static int remainingDurability(ItemStack stack, int baseMax) {
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable dmg)) {
            return baseMax;
        }
        int max = dmg.hasMaxDamage() ? Math.max(1, dmg.getMaxDamage()) : baseMax;
        int used = dmg.hasDamage() ? Math.max(0, dmg.getDamage()) : 0;
        return Math.max(0, max - used);
    }

    static boolean isStorageBookMeta(ItemMeta meta) {
        return meta instanceof EnchantmentStorageMeta;
    }

    private void carryOverCounters(ItemStack[] matrix, ItemStack result) {
        if (result == null || result.getType().isAir()) {
            return;
        }
        if (result.hasItemMeta() && isStorageBookMeta(result.getItemMeta())) {
            BindingDeaths.clearRemaining(result, plugin);
            removeInfinityUsed(result);
            return;
        }
        if (matrix == null) {
            return;
        }
        int resultBindingRaw = EnchantLevels.storedOrAppliedLevel(result, Enchantment.BINDING_CURSE);
        if (resultBindingRaw > 0) {
            int resultSoft =
                    EnchantHands.soft(resultBindingRaw, config.softCap(Enchantment.BINDING_CURSE));
            int resultRequired = BindingDeaths.deathsRequired(resultSoft);
            int maxBoundRem = 0;
            for (ItemStack ing : matrix) {
                if (ing == null || ing.getType().isAir()) {
                    continue;
                }
                int ingRaw = EnchantLevels.storedOrAppliedLevel(ing, Enchantment.BINDING_CURSE);
                if (ingRaw <= 0) {
                    continue;
                }
                int ingSoft = EnchantHands.soft(ingRaw, config.softCap(Enchantment.BINDING_CURSE));
                int ingReq = BindingDeaths.deathsRequired(ingSoft);
                if (ingReq <= 0) {
                    continue;
                }
                ItemMeta ingMeta = ing.getItemMeta();
                Integer stored =
                        ingMeta == null
                                ? null
                                : ingMeta.getPersistentDataContainer()
                                        .get(BindingDeaths.key(plugin), PersistentDataType.INTEGER);
                int ingRem =
                        (stored == null || stored <= 0 || stored > ingReq) ? ingReq : stored;
                maxBoundRem = Math.max(maxBoundRem, ingRem);
            }
            if (maxBoundRem > 0) {
                int clamped =
                        resultRequired > 0
                                ? Math.min(maxBoundRem, resultRequired)
                                : maxBoundRem;
                BindingDeaths.setRemaining(result, clamped, plugin);
            }
        }

        int resultInfRaw = EnchantLevels.storedOrAppliedLevel(result, Enchantment.INFINITY);
        if (resultInfRaw > 0) {
            int totalUsed = 0;
            for (ItemStack ing : matrix) {
                if (ing == null || ing.getType().isAir()) {
                    continue;
                }
                if (EnchantLevels.storedOrAppliedLevel(ing, Enchantment.INFINITY) <= 0) {
                    continue;
                }
                totalUsed =
                        CraftEnchantMath.combineInfinityUsed(
                                totalUsed, InfinityUses.used(ing, plugin));
            }
            if (totalUsed > 0) {
                ItemMeta resMeta = result.getItemMeta();
                if (resMeta != null) {
                    resMeta.getPersistentDataContainer()
                            .set(InfinityUses.key(plugin), PersistentDataType.INTEGER, totalUsed);
                    result.setItemMeta(resMeta);
                }
            }
        }
    }

    private void removeInfinityUsed(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        NamespacedKey key = InfinityUses.key(plugin);
        if (meta.getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) {
            meta.getPersistentDataContainer().remove(key);
            stack.setItemMeta(meta);
        }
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
