package dev.fugu.paper.companion;

import java.util.Locale;
import org.bukkit.Difficulty;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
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

    private static double sharpnessBonus(Player player) {
        try {
            Plugin plugin = player.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
            if (!(plugin instanceof dev.fugu.enchant.FuguEnchantBridgePlugin enchant)
                    || !enchant.isEnabled()) {
                return vanillaSharpnessBonus(player);
            }
            var cfg = enchant.bridgeConfig();
            if (cfg == null || !cfg.enabled()) {
                return vanillaSharpnessBonus(player);
            }
            int sharpness =
                    dev.fugu.enchant.EnchantHands.mainOffProduct(
                            player, Enchantment.SHARPNESS, cfg.softCap(Enchantment.SHARPNESS));
            if (sharpness <= 0) {
                return 0.0;
            }
            return 0.5 * sharpness + 0.5;
        } catch (NoClassDefFoundError | RuntimeException ex) {
            return vanillaSharpnessBonus(player);
        }
    }

    private static double vanillaSharpnessBonus(Player player) {
        int level = 0;
        ItemStack main = player.getInventory().getItemInMainHand();
        ItemStack off = player.getInventory().getItemInOffHand();
        if (main != null) {
            level = Math.max(level, main.getEnchantmentLevel(Enchantment.SHARPNESS));
        }
        if (off != null) {
            level = Math.max(level, off.getEnchantmentLevel(Enchantment.SHARPNESS));
        }
        if (level <= 0) {
            return 0.0;
        }
        return 0.5 * level + 0.5;
    }

    private static double protectionFlat(Player player) {
        try {
            Plugin plugin = player.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
            if (!(plugin instanceof dev.fugu.enchant.FuguEnchantBridgePlugin enchant)
                    || !enchant.isEnabled()) {
                return 0.0;
            }
            var cfg = enchant.bridgeConfig();
            if (cfg == null || !cfg.enabled()) {
                return 0.0;
            }
            int cap = cfg.softCap(Enchantment.PROTECTION);
            double flat = 0.0;
            ItemStack[] armor = player.getInventory().getArmorContents();
            if (armor != null) {
                for (ItemStack piece : armor) {
                    int prot =
                            dev.fugu.enchant.EnchantHands.effectSoft(
                                    piece, Enchantment.PROTECTION, cap, true);
                    if (prot > 0) {
                        flat += cfg.protectionPerLevel() * prot;
                    }
                }
            }
            int hands = dev.fugu.enchant.EnchantHands.mainOffSum(player, Enchantment.PROTECTION, cap);
            if (hands > 0) {
                flat += cfg.protectionPerLevel() * hands;
            }
            return cfg.clampFlatProtection(flat);
        } catch (NoClassDefFoundError | RuntimeException ex) {
            return 0.0;
        }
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
