package dev.fugu.enchant;

import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Preserves >255 {@code fugu:enchant_true_*} levels, {@code fugu:gacha_prize}, durability pools,
 * Binding/Infinity counters, and relaxes repair cost across anvil operations, plus updates {@code
 * unbreaking_base_max} on smithing upgrades.
 */
final class AnvilEnchantListener implements Listener {
    private final EnchantLoreService loreService;
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    AnvilEnchantListener(
            EnchantLoreService loreService, EnchantBridgeConfig config, JavaPlugin plugin) {
        this.loreService = loreService;
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnvilOpen(InventoryOpenEvent event) {
        if (config != null && !config.enabled()) {
            return;
        }
        if (event.getView() instanceof AnvilView anvilView) {
            anvilView.setMaximumRepairCost(Integer.MAX_VALUE);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (config != null && !config.enabled()) {
            return;
        }
        AnvilInventory inventory = event.getInventory();
        ItemStack first = inventory.getFirstItem();
        ItemStack second = inventory.getSecondItem();
        AnvilView view = event.getView();
        boolean hasHighEnchant =
                EnchantTrueLevels.hasOverVanillaOrTruePdc(first)
                        || EnchantTrueLevels.hasOverVanillaOrTruePdc(second);
        if (!hasHighEnchant) {
            ItemStack vanillaResult = event.getResult();
            boolean hasSecond = second != null && !second.getType().isAir();
            boolean resultPresent = vanillaResult != null && !vanillaResult.getType().isAir();
            boolean renamed = hasDisplayNameChanged(first, vanillaResult);
            VanillaCapAction baseAction =
                    evaluateVanillaCap(
                            false,
                            view.getRepairCost(),
                            view.getPlayer().getGameMode(),
                            hasSecond,
                            resultPresent,
                            renamed);
            VanillaCapAction action =
                    evaluateVanillaCapWithUnlocker(
                            false,
                            view.getRepairCost(),
                            view.getPlayer().getGameMode(),
                            hasSecond,
                            resultPresent,
                            renamed,
                            config,
                            plugin,
                            first,
                            second,
                            vanillaResult);
            if (action == VanillaCapAction.CAP_RENAME_TO_39) {
                view.setRepairCost(AnvilEnchantMath.MAX_REPAIR_COST);
            } else if (action == VanillaCapAction.REJECT_TOO_EXPENSIVE) {
                event.setResult(null);
            } else if (baseAction == VanillaCapAction.REJECT_TOO_EXPENSIVE) {
                // E-02 unlocker allowed this normal item: lift the vanilla cost ceiling.
                view.setMaximumRepairCost(Integer.MAX_VALUE);
            }
            return;
        }
        view.setMaximumRepairCost(Integer.MAX_VALUE);

        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        ItemMeta resultMeta = result.getItemMeta();
        if (resultMeta == null) {
            return;
        }

        for (Map.Entry<Enchantment, Integer> entry : Map.copyOf(resultMeta.getEnchants()).entrySet()) {
            Enchantment ench = entry.getKey();
            int vanillaResultLv = entry.getValue();
            int firstTrueLv = EnchantTrueLevels.inputTrueLevel(first, ench);
            int secondTrueLv = EnchantTrueLevels.inputTrueLevel(second, ench);
            int trueLevel = AnvilEnchantMath.mergeAnvilLevel(vanillaResultLv, firstTrueLv, secondTrueLv);
            if (trueLevel > vanillaResultLv) {
                resultMeta.addEnchant(ench, EnchantTrueLevels.clampForVanillaStore(trueLevel), true);
            }
            if (trueLevel > EnchantTrueLevels.VANILLA_STORE_CAP) {
                EnchantTrueLevels.write(resultMeta, ench, trueLevel);
            }
        }

        if (resultMeta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> entry :
                    Map.copyOf(storage.getStoredEnchants()).entrySet()) {
                Enchantment ench = entry.getKey();
                int vanillaResultLv = entry.getValue();
                int firstTrueLv = EnchantTrueLevels.inputTrueLevel(first, ench);
                int secondTrueLv = EnchantTrueLevels.inputTrueLevel(second, ench);
                int trueLevel =
                        AnvilEnchantMath.mergeAnvilLevel(vanillaResultLv, firstTrueLv, secondTrueLv);
                if (trueLevel > vanillaResultLv) {
                    storage.addStoredEnchant(
                            ench, EnchantTrueLevels.clampForVanillaStore(trueLevel), true);
                }
                if (trueLevel > EnchantTrueLevels.VANILLA_STORE_CAP) {
                    EnchantTrueLevels.write(resultMeta, ench, trueLevel);
                }
            }
        }

        EnchantTrueLevels.pruneRemovedEnchants(resultMeta);

        if (EnchantTrueLevels.hasGachaPrize(first) || EnchantTrueLevels.hasGachaPrize(second)) {
            EnchantTrueLevels.markGachaPrize(resultMeta);
        }
        result.setItemMeta(resultMeta);

        if (plugin != null && config != null) {
            if (isStorageBook(result)) {
                BindingDeaths.clearRemaining(result, plugin);
                removeInfinityUsed(result);
            } else {
                int unbreakingSoft =
                        EnchantHands.soft(
                                EnchantLevels.level(result, Enchantment.UNBREAKING),
                                config.softCap(Enchantment.UNBREAKING));
                if (unbreakingSoft > 0) {
                    UnbreakingDurability.apply(result, unbreakingSoft, plugin);
                } else {
                    UnbreakingDurability.resetToBase(result, plugin);
                }

                preserveBindingDeaths(first, second, result);
                preserveInfinityUses(first, second, result);
            }
        }

        int cost = view.getRepairCost();
        if (cost > 0) {
            int relaxed = AnvilEnchantMath.relaxedRepairCost(cost);
            if (relaxed != cost) {
                view.setRepairCost(relaxed);
            }
        }

        if (loreService != null) {
            loreService.refresh(result);
        }
        event.setResult(result);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        if ((config != null && !config.enabled()) || plugin == null) {
            return;
        }
        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        ItemMeta meta = result.getItemMeta();
        if (!(meta instanceof Damageable)) {
            return;
        }
        int newDefault = UnbreakingDurability.materialDefaultMax(result.getType());
        if (newDefault <= 0) {
            return;
        }
        int unbreakingSoft =
                config == null
                        ? 0
                        : EnchantHands.soft(
                                EnchantLevels.level(result, Enchantment.UNBREAKING),
                                config.softCap(Enchantment.UNBREAKING));
        Integer storedBase =
                meta.getPersistentDataContainer()
                        .get(UnbreakingDurability.baseKey(plugin), PersistentDataType.INTEGER);
        boolean changed = false;
        if (unbreakingSoft > 0) {
            if (storedBase != null && storedBase != newDefault) {
                meta.getPersistentDataContainer()
                        .set(UnbreakingDurability.baseKey(plugin), PersistentDataType.INTEGER, newDefault);
                result.setItemMeta(meta);
                changed = true;
            }
            changed |= UnbreakingDurability.apply(result, unbreakingSoft, plugin);
        } else if (storedBase != null) {
            changed |= UnbreakingDurability.resetToBase(result, plugin);
        }
        boolean loreChanged = loreService != null && loreService.refresh(result);
        if (changed || loreChanged) {
            event.setResult(result);
        }
    }

    enum VanillaCapAction {
        ALLOW,
        CAP_RENAME_TO_39,
        REJECT_TOO_EXPENSIVE
    }

    /**
     * B-243a E-02 wrapper: the existing 6-arg {@link #evaluateVanillaCap} stays untouched. Pure
     * renames keep {@code CAP_RENAME_TO_39} priority; otherwise a normal item pair within {@code
     * anvil-unlocker.max-repair-cost} is allowed only when the unlocker is enabled, additional
     * features are allowed, and all three slots pass PDC integrity validation.
     */
    static VanillaCapAction evaluateVanillaCapWithUnlocker(
            boolean hasHighEnchant,
            int repairCost,
            GameMode gameMode,
            boolean hasSecondItem,
            boolean resultPresent,
            boolean displayNameChanged,
            EnchantBridgeConfig config,
            JavaPlugin plugin,
            ItemStack first,
            ItemStack second,
            ItemStack result) {
        VanillaCapAction base =
                evaluateVanillaCap(
                        hasHighEnchant, repairCost, gameMode, hasSecondItem, resultPresent, displayNameChanged);
        if (base == VanillaCapAction.ALLOW || base == VanillaCapAction.CAP_RENAME_TO_39) {
            return base;
        }
        if (config == null
                || plugin == null
                || !config.anvilUnlockerEnabled()
                || !config.additionalFeaturesAllowed()
                || config.anvilUnlockerMaxRepairCost() <= 0
                || repairCost <= 0
                || repairCost > config.anvilUnlockerMaxRepairCost()
                || !resultPresent) {
            return base;
        }
        if (!slotIntegrityOk(first, config, plugin)
                || !slotIntegrityOk(second, config, plugin)
                || !slotIntegrityOk(result, config, plugin)) {
            return base;
        }
        return VanillaCapAction.ALLOW;
    }

    private static boolean slotIntegrityOk(ItemStack stack, EnchantBridgeConfig config, JavaPlugin plugin) {
        if (stack == null || stack.getType().isAir()) {
            return true; // empty slots have no PDC to violate
        }
        int unbreakingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(stack, Enchantment.UNBREAKING),
                        config.softCap(Enchantment.UNBREAKING));
        int bindingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(stack, Enchantment.BINDING_CURSE),
                        config.softCap(Enchantment.BINDING_CURSE));
        int infinitySoft =
                EnchantHands.soft(
                        EnchantLevels.level(stack, Enchantment.INFINITY),
                        config.softCap(Enchantment.INFINITY));
        return EnchantPdcIntegrityValidator.validate(
                        stack, plugin, unbreakingSoft, bindingSoft, infinitySoft)
                .ok();
    }

    /**
     * Evaluates vanilla anvil cap behavior when neither input has Bridge high enchants: pure
     * rename-only operations keep vanilla's 39Lv cap instead of rejecting as Too Expensive.
     */
    static VanillaCapAction evaluateVanillaCap(
            boolean hasHighEnchant,
            int repairCost,
            GameMode gameMode,
            boolean hasSecondItem,
            boolean resultPresent,
            boolean displayNameChanged) {
        if (hasHighEnchant
                || repairCost < AnvilEnchantMath.VANILLA_TOO_EXPENSIVE
                || gameMode == GameMode.CREATIVE) {
            return VanillaCapAction.ALLOW;
        }
        if (!hasSecondItem && resultPresent && displayNameChanged) {
            return VanillaCapAction.CAP_RENAME_TO_39;
        }
        return VanillaCapAction.REJECT_TOO_EXPENSIVE;
    }

    private static boolean hasDisplayNameChanged(ItemStack first, ItemStack result) {
        if (first == null || result == null || first.getType().isAir() || result.getType().isAir()) {
            return false;
        }
        ItemMeta firstMeta = first.hasItemMeta() ? first.getItemMeta() : null;
        ItemMeta resultMeta = result.hasItemMeta() ? result.getItemMeta() : null;
        return hasDisplayNameChanged(firstMeta, resultMeta);
    }

    static boolean hasDisplayNameChanged(ItemMeta firstMeta, ItemMeta resultMeta) {
        Component firstName =
                firstMeta != null && firstMeta.hasDisplayName() ? firstMeta.displayName() : null;
        Component resultName =
                resultMeta != null && resultMeta.hasDisplayName() ? resultMeta.displayName() : null;
        return !Objects.equals(firstName, resultName);
    }

    static boolean isStorageBook(ItemStack stack) {
        return stack != null && stack.hasItemMeta() && isStorageBookMeta(stack.getItemMeta());
    }

    static boolean isStorageBookMeta(ItemMeta meta) {
        return meta instanceof EnchantmentStorageMeta;
    }

    private void preserveBindingDeaths(ItemStack first, ItemStack second, ItemStack result) {
        if (isStorageBook(result)) {
            BindingDeaths.clearRemaining(result, plugin);
            return;
        }
        int resultRaw = EnchantLevels.storedOrAppliedLevel(result, Enchantment.BINDING_CURSE);
        if (resultRaw <= 0) {
            BindingDeaths.clearRemaining(result, plugin);
            return;
        }
        int resultSoft = EnchantHands.soft(resultRaw, config.softCap(Enchantment.BINDING_CURSE));
        int required = BindingDeaths.deathsRequired(resultSoft);
        int firstRem = readBindingRemaining(first);
        int secondRem = readBindingRemaining(second);
        int combined = AnvilEnchantMath.combineBindingRemaining(firstRem, secondRem, required);
        if (combined > 0) {
            BindingDeaths.setRemaining(result, combined, plugin);
        }
    }

    private int readBindingRemaining(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0;
        }
        int raw = EnchantLevels.storedOrAppliedLevel(stack, Enchantment.BINDING_CURSE);
        if (raw <= 0) {
            return 0;
        }
        int soft = EnchantHands.soft(raw, config.softCap(Enchantment.BINDING_CURSE));
        int required = BindingDeaths.deathsRequired(soft);
        if (required <= 0) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return required;
        }
        Integer v =
                meta.getPersistentDataContainer()
                        .get(BindingDeaths.key(plugin), PersistentDataType.INTEGER);
        if (v == null || v <= 0 || v > required) {
            return required;
        }
        return v;
    }

    private void preserveInfinityUses(ItemStack first, ItemStack second, ItemStack result) {
        if (isStorageBook(result)) {
            removeInfinityUsed(result);
            return;
        }
        int resultInf = EnchantLevels.storedOrAppliedLevel(result, Enchantment.INFINITY);
        if (resultInf <= 0) {
            removeInfinityUsed(result);
            return;
        }
        int maxUsed =
                AnvilEnchantMath.combineInfinityUsed(
                        InfinityUses.used(first, plugin), InfinityUses.used(second, plugin));
        if (maxUsed > 0) {
            ItemMeta meta = result.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer()
                        .set(InfinityUses.key(plugin), PersistentDataType.INTEGER, maxUsed);
                result.setItemMeta(meta);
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
        var key = InfinityUses.key(plugin);
        if (meta.getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) {
            meta.getPersistentDataContainer().remove(key);
            stack.setItemMeta(meta);
        }
    }
}
