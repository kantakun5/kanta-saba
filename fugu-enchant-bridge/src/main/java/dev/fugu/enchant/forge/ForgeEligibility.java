package dev.fugu.enchant.forge;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.enchant.EnchantStatLore;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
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

    private ForgeEligibility() {}

    public static boolean isAnvilBlock(Material type) {
        return type == Material.ANVIL
                || type == Material.CHIPPED_ANVIL
                || type == Material.DAMAGED_ANVIL;
    }

    public static boolean isProtectedItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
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
     * Base gear must be single-stack equippable weapon/armor/tool (never enchanted books, stacks, bags, or raid loot).
     */
    public static boolean isBaseEligible(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() != 1) {
            return false;
        }
        Material type = stack.getType();
        if (type == Material.ENCHANTED_BOOK || type.getMaxStackSize() != 1) {
            return false;
        }
        if (isProtectedItem(stack)) {
            return false;
        }
        if (stack.getItemMeta() instanceof Damageable dmg
                && (dmg.hasMaxDamage() || type.getMaxDurability() > 0)) {
            return true;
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
        if (stack == null || stack.getType().isAir() || isProtectedItem(stack)) {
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
        if (stack == null || stack.getType().isAir()) {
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
        if (stack == null || stack.getType().isAir()) {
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
