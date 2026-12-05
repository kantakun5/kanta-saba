package dev.fugu.paper.companion;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.EnchantBridgeQuery;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Difficulty;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Player combat readout for Companion HUD / action-bar fallback.
 *
 * <p>ATK = attack-damage attribute × RPG ATK01/02, plus Sharpness bonus when EnchantBridge is up.
 * DEF = Protection flat cut (EnchantBridge) or vanilla armor. REG = HP/s from regen potion +
 * natural/peaceful healing.
 */
public final class CombatStats {
    private CombatStats() {}

    public record Snapshot(double attack, double defense, double regenPerSec) {}

    public static Snapshot snapshot(Player player) {
        double atk = attribute(player, Attribute.ATTACK_DAMAGE, 1.0);
        atk += sharpnessBonus(player);
        atk *= rpgMultiplier(player);

        double def = protectionFlat(player);
        if (def <= 0.0) {
            def = attribute(player, Attribute.ARMOR, 0.0);
        }

        double regen = potionRegenPerSec(player) + naturalRegenPerSec(player);
        return new Snapshot(atk, def, regen);
    }

    public static String formatLine(Snapshot snap) {
        return String.format(
                Locale.ROOT,
                "ATK %s  DEF %s  REG %s/s",
                trim(snap.attack()),
                trim(snap.defense()),
                signed(snap.regenPerSec()));
    }

    static double potionRegenPerSec(Player player) {
        PotionEffect regen = player.getPotionEffect(PotionEffectType.REGENERATION);
        if (regen == null) {
            return 0.0;
        }
        int ticksPerHeal = Math.max(1, 50 >> regen.getAmplifier());
        return 20.0 / ticksPerHeal;
    }

    static double naturalRegenPerSec(Player player) {
        if (player.getWorld().getDifficulty() == Difficulty.PEACEFUL) {
            return 1.0;
        }
        if (player.getFoodLevel() >= 18) {
            return 0.25;
        }
        return 0.0;
    }

    static String trim(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.05) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    static String signed(double value) {
        String body = trim(value);
        if (value > 0) {
            return "+" + body;
        }
        return body;
    }

    private static double attribute(Player player, Attribute attribute, double fallback) {
        AttributeInstance inst = player.getAttribute(attribute);
        return inst == null ? fallback : inst.getValue();
    }

    private static final NamespacedKey TRUE_SHARPNESS_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.trueEnchantPdcKey("sharpness"));
    private static final NamespacedKey LEGACY_TRUE_KEY_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);
    private static final NamespacedKey LEGACY_TRUE_LEVEL_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);

    static double sharpnessBonus(Player player) {
        if (player == null) {
            return 0.0;
        }
        try {
            EnchantBridgeQuery query =
                    player.getServer().getServicesManager().load(EnchantBridgeQuery.class);
            if (query != null) {
                return query.sharpnessBonus(player.getUniqueId());
            }
        } catch (NoClassDefFoundError | RuntimeException ignored) {
            // Fall back to local sharpness resolution below.
        }
        return vanillaSharpnessBonus(player);
    }

    static double vanillaSharpnessBonus(Player player) {
        if (player == null || player.getInventory() == null) {
            return 0.0;
        }
        int main = sharpnessLevel(player.getInventory().getItemInMainHand());
        int off = sharpnessLevel(player.getInventory().getItemInOffHand());
        long total = (long) Math.max(0, main) + (long) Math.max(0, off);
        int sharpness = (int) Math.min(Integer.MAX_VALUE, total);
        if (sharpness <= 0) {
            return 0.0;
        }
        return 0.5 * sharpness + 0.5;
    }

    static int sharpnessLevel(ItemStack stack) {
        if (stack == null
                || isAir(stack.getType())
                || stack.getType() == Material.ENCHANTED_BOOK
                || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta instanceof EnchantmentStorageMeta) {
            return 0;
        }
        int base = 0;
        Map<Enchantment, Integer> enchants = meta.getEnchants();
        if (enchants != null) {
            for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
                Enchantment enchant = entry.getKey();
                Integer level = entry.getValue();
                if (enchant != null
                        && enchant.getKey() != null
                        && level != null
                        && "sharpness".equals(
                                EnchantBridgeContract.normalizeEnchantKey(
                                        enchant.getKey().toString()))) {
                    base = Math.max(base, level);
                }
            }
        }
        return resolveSharpnessLevel(base, meta.getPersistentDataContainer());
    }

    static int resolveSharpnessLevel(int baseLevel, PersistentDataContainer pdc) {
        Integer perEnchantTrue = null;
        String legacyKey = null;
        Integer legacyLevel = null;
        if (pdc != null) {
            if (TRUE_SHARPNESS_KEY != null
                    && pdc.has(TRUE_SHARPNESS_KEY, PersistentDataType.INTEGER)) {
                perEnchantTrue = pdc.get(TRUE_SHARPNESS_KEY, PersistentDataType.INTEGER);
            }
            if (LEGACY_TRUE_KEY_KEY != null
                    && pdc.has(LEGACY_TRUE_KEY_KEY, PersistentDataType.STRING)) {
                legacyKey = pdc.get(LEGACY_TRUE_KEY_KEY, PersistentDataType.STRING);
            }
            if (LEGACY_TRUE_LEVEL_KEY != null
                    && pdc.has(LEGACY_TRUE_LEVEL_KEY, PersistentDataType.INTEGER)) {
                legacyLevel = pdc.get(LEGACY_TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
            }
        }
        return EnchantBridgeContract.resolveLevel(
                "sharpness", baseLevel, perEnchantTrue, legacyKey, legacyLevel);
    }

    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    static double protectionFlat(Player player) {
        if (player == null) {
            return 0.0;
        }
        try {
            EnchantBridgeQuery query =
                    player.getServer().getServicesManager().load(EnchantBridgeQuery.class);
            if (query != null) {
                return query.protectionFlat(player.getUniqueId());
            }
        } catch (NoClassDefFoundError | RuntimeException ignored) {
            // Fall back to 0.0 so snapshot uses vanilla armor.
        }
        return 0.0;
    }

    private static double rpgMultiplier(Player player) {
        try {
            Plugin plugin = player.getServer().getPluginManager().getPlugin("FuguRpg");
            if (!(plugin instanceof dev.fugu.rpg.FuguRpgPlugin rpg) || !rpg.isEnabled()) {
                return 1.0;
            }
            var tree = rpg.attackTree();
            if (tree == null) {
                return 1.0;
            }
            return dev.fugu.rpg.AttackTreeService.damageMultiplierFor(tree.unlocked(player.getUniqueId()));
        } catch (NoClassDefFoundError | RuntimeException ex) {
            return 1.0;
        }
    }
}
