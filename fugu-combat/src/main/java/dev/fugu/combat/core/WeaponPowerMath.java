package dev.fugu.combat.core;

import dev.fugu.combat.CombatEnchantGuard;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Computes effective weapon base power with soft cap [6.0, 28.0]. */
public final class WeaponPowerMath {
    public static final double MIN_POWER = 6.0;
    public static final double MAX_POWER = 28.0;
    private static final double SOFT_THRESHOLD = 18.0;
    private static final NamespacedKey CRAFT_AFFIX_BODY =
            NamespacedKey.fromString("fugucrafting:affix_body");

    private WeaponPowerMath() {}

    public static double weaponBase(Player player) {
        if (player == null) {
            return MIN_POWER;
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        if (isWeapon(main)) {
            return fromItemStack(main);
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (isWeapon(off)) {
            return fromItemStack(off);
        }
        return MIN_POWER;
    }

    public static double fromItemStack(ItemStack stack) {
        if (stack == null || CombatEnchantGuard.isAir(stack.getType())) {
            return MIN_POWER;
        }
        int sharpness = 0;
        int power = 0;
        int piercing = 0;
        int impaling = 0;
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (stack.getType() != Material.ENCHANTED_BOOK
                && meta != null
                && !(meta instanceof EnchantmentStorageMeta)) {
            Map<String, Integer> enchants = CombatEnchantGuard.resolveAppliedEffectiveEnchants(stack);
            sharpness = enchants.getOrDefault("sharpness", 0);
            power = enchants.getOrDefault("power", 0);
            piercing = enchants.getOrDefault("piercing", 0);
            impaling = enchants.getOrDefault("impaling", 0);
        }
        int craftAttack = readCraftingAttackPercent(stack);
        return compute(stack.getType().name(), sharpness, power, piercing, impaling, craftAttack);
    }

    public static boolean isWeapon(ItemStack stack) {
        return stack != null
                && !CombatEnchantGuard.isAir(stack.getType())
                && isWeaponMaterial(stack.getType().name());
    }

    public static boolean isWeaponMaterial(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        String name = materialName.trim().toUpperCase(Locale.ROOT);
        return name.equals("CROSSBOW")
                || name.equals("BOW")
                || name.equals("TRIDENT")
                || name.equals("MACE")
                || name.equals("BLAZE_ROD")
                || name.equals("BREEZE_ROD")
                || name.equals("BOOK")
                || name.equals("ENCHANTED_BOOK")
                || name.endsWith("_SWORD")
                || name.endsWith("_SPEAR")
                || name.endsWith("_AXE")
                || name.endsWith("_HOE");
    }

    public static String weaponIconName(Player player) {
        if (player == null) {
            return "NONE";
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main != null && !CombatEnchantGuard.isAir(main.getType()) && isWeapon(main)) {
            return main.getType().name();
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (off != null && !CombatEnchantGuard.isAir(off.getType()) && isWeapon(off)) {
            return off.getType().name();
        }
        if (main != null && !CombatEnchantGuard.isAir(main.getType())) {
            return main.getType().name();
        }
        return "NONE";
    }

    public static double compute(
            String materialName,
            int sharpnessLevel,
            int powerLevel,
            int piercingLevel,
            int impalingLevel,
            int craftAttackPercent) {
        double base = baseMaterialPower(materialName);
        double enchantBonus = 0.0;
        if (sharpnessLevel > 0) {
            enchantBonus += 0.5 * sharpnessLevel + 0.5;
        }
        if (powerLevel > 0) {
            enchantBonus += 0.5 * ((double) powerLevel + 1.0);
        }
        if (piercingLevel > 0) {
            enchantBonus += 0.5 * piercingLevel;
        }
        if (impalingLevel > 0) {
            enchantBonus += 0.5 * impalingLevel;
        }
        double raw = (base + enchantBonus) * (1.0 + Math.max(0, craftAttackPercent) / 100.0);
        return softCap(raw);
    }

    public static double softCap(double raw) {
        if (raw <= MIN_POWER) {
            return MIN_POWER;
        }
        if (raw <= SOFT_THRESHOLD) {
            return raw;
        }
        double excess = raw - SOFT_THRESHOLD;
        double headroom = MAX_POWER - SOFT_THRESHOLD;
        return Math.min(MAX_POWER, SOFT_THRESHOLD + headroom * (excess / (excess + headroom)));
    }

    public static double baseMaterialPower(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return MIN_POWER;
        }
        return switch (materialName.trim().toUpperCase(Locale.ROOT)) {
            case "NETHERITE_SPEAR" -> 10.5;
            case "NETHERITE_AXE" -> 10.0;
            case "DIAMOND_SPEAR", "DIAMOND_AXE" -> 9.5;
            case "CROSSBOW", "TRIDENT", "MACE", "NETHERITE_SWORD", "STONE_AXE", "IRON_AXE", "NETHERITE_HOE" -> 9.0;
            case "BOW" -> 8.5;
            case "IRON_SPEAR", "DIAMOND_SWORD", "BLAZE_ROD", "BREEZE_ROD", "DIAMOND_HOE" -> 8.0;
            case "COPPER_SPEAR", "BOOK", "ENCHANTED_BOOK" -> 7.5;
            case "GOLDEN_SPEAR", "STONE_SPEAR", "IRON_SWORD", "WOODEN_AXE", "GOLDEN_AXE", "IRON_HOE" -> 7.0;
            case "GOLDEN_HOE" -> 6.5;
            case "WOODEN_SPEAR", "STONE_SWORD", "STONE_HOE" -> 6.0;
            case "GOLDEN_SWORD", "WOODEN_HOE" -> 5.5;
            case "WOODEN_SWORD" -> 5.0;
            default -> MIN_POWER;
        };
    }

    /** Safely reads FuguCrafting affix_body PDC without requiring a compile dependency. */
    public static int readCraftingAttackPercent(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || CRAFT_AFFIX_BODY == null) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        String body = meta.getPersistentDataContainer().get(CRAFT_AFFIX_BODY, PersistentDataType.STRING);
        return parseCraftingAttackPercent(body);
    }

    public static int parseCraftingAttackPercent(String affixBody) {
        if (affixBody == null || affixBody.isBlank()) {
            return 0;
        }
        for (String part : affixBody.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = part.substring(0, eq).trim();
            if (!"attack".equalsIgnoreCase(key)) {
                continue;
            }
            try {
                return Math.max(0, Integer.parseInt(part.substring(eq + 1).trim()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
