package dev.fugu.enchant.forge;

import dev.fugu.api.trader.EquipmentProtectionPolicy;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.enchant.EnchantStatLore;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;

/**
 * Eligibility & protection checks for Enchant Forge base gear and donor material items.
 * Protects raid loot, FuguBag instances, and enforces anvil block validation.
 */
public final class ForgeEligibility {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    /** B-304 trial-kit marker key ({@code fugu:trial_kit_item}); presence-only judgement. */
    private static final NamespacedKey TRIAL_KIT_KEY =
            NamespacedKey.fromString(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);

    private ForgeEligibility() {}

    // Enum compare instead of Material#isAir(): the latter is registry-backed and
    // unavailable in offline unit tests. Semantics are the same.
    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    public static boolean isAnvilBlock(Material type) {
        return type == Material.ANVIL
                || type == Material.CHIPPED_ANVIL
                || type == Material.DAMAGED_ANVIL;
    }

    public static boolean isProtectedItem(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        // B-304: trial-kit items (direct or nested) are protected from forge input,
        // for both base gear and donor material (single protection chokepoint).
        if (hasTrialKitItem(stack)) {
            return true;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        for (NamespacedKey key : pdc.getKeys()) {
            String ns = key.getNamespace();
            String k = key.getKey();
            if (ns != null && ns.startsWith("fugu_raid")) {
                return true;
            }
            if (EnchantBridgeContract.BAGS_NAMESPACE.equals(ns)
                    || (EnchantBridgeContract.PDC_NAMESPACE.equals(ns)
                            && EnchantBridgeContract.BAG_INSTANCE_KEY.equals(k))) {
                return true;
            }
            if ("fuguraid".equals(ns)) {
                return true;
            }
        }
        // Protect non-empty containers (Shulker Boxes / Bundles) from being consumed as donor material
        if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
            return true;
        }
        if (meta instanceof BlockStateMeta blockStateMeta
                && blockStateMeta.hasBlockState()
                && blockStateMeta.getBlockState() instanceof Container container
                && !container.getInventory().isEmpty()) {
            return true;
        }
        return false;
    }

    /**
     * B-304: true when this stack itself, or any recursively nested stack inside a shulker
     * ({@code BlockStateMeta} -&gt; {@code Container}) / bundle ({@code BundleMeta} / data
     * components), carries {@code fugu:trial_kit_item}. Judgement is type-independent key
     * presence ({@code pdc.has}); a depth cap guards against self-referential wrappers.
     */
    public static boolean hasTrialKitItem(ItemStack stack) {
        return hasTrialKitItem(stack, 0);
    }

    private static boolean hasTrialKitItem(ItemStack stack, int depth) {
        if (stack == null || depth > 10 || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc != null && TRIAL_KIT_KEY != null && pdc.has(TRIAL_KIT_KEY)) {
            return true;
        }
        if (meta instanceof BundleMeta bundle) {
            try {
                if (bundle.getItems() != null) {
                    for (ItemStack inner : bundle.getItems()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Fall through to the remaining container probes below.
            }
        }
        if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState()) {
            var state = blockStateMeta.getBlockState();
            if (state instanceof Container container) {
                for (ItemStack inner : container.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            } else if (state instanceof InventoryHolder holder) {
                for (ItemStack inner : holder.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundleContents = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundleContents != null) {
                    for (ItemStack inner : bundleContents.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return false;
    }

    /**
     * Base gear must be single-stack equippable weapon/armor/tool (never enchanted books, stacks, bags, or raid loot).
     */
    public static boolean isBaseEligible(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || stack.getAmount() != 1) {
            return false;
        }
        Material type = stack.getType();
        if (type == Material.ENCHANTED_BOOK) {
            return false;
        }
        if (isProtectedItem(stack)) {
            return false;
        }
        try {
            if (type.getMaxStackSize() != 1) {
                return false;
            }
            if (stack.getItemMeta() instanceof Damageable dmg
                    && (dmg.hasMaxDamage() || type.getMaxDurability() > 0)) {
                return true;
            }
        } catch (RuntimeException | LinkageError offlineRegistry) {
            // Material registry values are unavailable in offline unit tests; fall through
            // to the name-based check below. On a live server the registry is present.
        }
        String name = type.name();
        return name.endsWith("_SWORD")
                || name.endsWith("_AXE")
                || name.endsWith("_PICKAXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || name.endsWith("_SPEAR")
                || name.endsWith("_HELMET")
                || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS")
                || name.endsWith("_BOOTS")
                || type == Material.BOW
                || type == Material.CROSSBOW
                || type == Material.TRIDENT
                || type == Material.MACE
                || type == Material.SHIELD
                || type == Material.ELYTRA
                || type == Material.FISHING_ROD
                || type == Material.SHEARS
                || type == Material.FLINT_AND_STEEL
                || type == Material.BRUSH
                || type == Material.CARROT_ON_A_STICK
                || type == Material.WARPED_FUNGUS_ON_A_STICK;
    }

    /**
     * Any non-protected item (including gacha dirt, sticks, blocks, tools, or enchanted books)
     * holding at least one non-curse enchantment can serve as a donor material.
     */
    public static boolean isMaterialEligible(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || isProtectedItem(stack)) {
            return false;
        }
        Map<Enchantment, Integer> enchants = EnchantStatLore.enchantsOf(stack);
        if (enchants.isEmpty()) {
            return false;
        }
        for (Enchantment e : enchants.keySet()) {
            if (e != null && e.getKey() != null && !ForgeMath.isCurseKey(e.getKey().getKey())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasAnyCurse(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        for (Enchantment e : EnchantStatLore.enchantsOf(stack).keySet()) {
            if (e != null && e.getKey() != null && ForgeMath.isCurseKey(e.getKey().getKey())) {
                return true;
            }
        }
        return false;
    }

    public static String displayNameJa(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return "なし";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            String plain = PLAIN.serialize(meta.displayName()).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        return materialNameJa(stack.getType());
    }

    public static String enchantNameJa(String rawKey) {
        String norm = EnchantBridgeContract.normalizeEnchantKey(rawKey);
        if (norm == null) {
            return rawKey == null ? "" : rawKey;
        }
        return EnchantBridgeContract.formatDisplayNameJa(norm);
    }

    public static String materialNameJa(Material mat) {
        if (mat == null) {
            return "不明";
        }
        return switch (mat) {
            case NETHERITE_SWORD -> "ネザライトの剣";
            case DIAMOND_SWORD -> "ダイヤの剣";
            case IRON_SWORD -> "鉄の剣";
            case GOLDEN_SWORD -> "金の剣";
            case STONE_SWORD -> "石の剣";
            case WOODEN_SWORD -> "木の剣";
            case NETHERITE_PICKAXE -> "ネザライトのツルハシ";
            case DIAMOND_PICKAXE -> "ダイヤのツルハシ";
            case IRON_PICKAXE -> "鉄のツルハシ";
            case NETHERITE_AXE -> "ネザライトの斧";
            case DIAMOND_AXE -> "ダイヤの斧";
            case IRON_AXE -> "鉄の斧";
            case NETHERITE_SHOVEL -> "ネザライトのシャベル";
            case DIAMOND_SHOVEL -> "ダイヤのシャベル";
            case NETHERITE_HOE -> "ネザライトのクワ";
            case DIAMOND_HOE -> "ダイヤのクワ";
            case NETHERITE_HELMET -> "ネザライトのヘルメット";
            case NETHERITE_CHESTPLATE -> "ネザライトのチェストプレート";
            case NETHERITE_LEGGINGS -> "ネザライトのレギンス";
            case NETHERITE_BOOTS -> "ネザライトのブーツ";
            case DIAMOND_HELMET -> "ダイヤのヘルメット";
            case DIAMOND_CHESTPLATE -> "ダイヤのチェストプレート";
            case DIAMOND_LEGGINGS -> "ダイヤのレギンス";
            case DIAMOND_BOOTS -> "ダイヤのブーツ";
            case BOW -> "弓";
            case CROSSBOW -> "クロスボウ";
            case TRIDENT -> "トライデント";
            case MACE -> "メイス";
            case SHIELD -> "盾";
            case ELYTRA -> "エリトラ";
            case FISHING_ROD -> "釣竿";
            case ENCHANTED_BOOK -> "エンチャントの本";
            case DIRT -> "土";
            case STICK -> "棒";
            case COBBLESTONE -> "丸石";
            default -> {
                String raw = mat.name().toLowerCase(Locale.ROOT).replace('_', ' ');
                yield raw;
            }
        };
    }
}
