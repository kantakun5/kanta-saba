package dev.fugu.gacha;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Fishing ticket odds: base 1/50 gate. Luck of the Sea scales the gate up to {@link
 * #GATE_MULTIPLIER_AT_MAX}× at {@link #LUCK_CAP} (10× → 20% absolute gate).
 */
public final class GachaFishingOdds {
    static final double BASE_CHANCE = 1.0 / 50.0;
    /** Gate multiplier at {@link #LUCK_CAP} (base × this). */
    static final double GATE_MULTIPLIER_AT_MAX = 10.0;
    static final int LUCK_CAP = 2048;

    private static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");

    private GachaFishingOdds() {}

    /** Absolute ticket gate chance in {@code [0, 1]} after Luck of the Sea. */
    public static double ticketChance(int luckLevel) {
        int luck = Math.max(0, Math.min(LUCK_CAP, luckLevel));
        double t = luck / (double) LUCK_CAP;
        // 1× at luck0 → GATE_MULTIPLIER_AT_MAX at luck2048
        double mult = 1.0 + (GATE_MULTIPLIER_AT_MAX - 1.0) * t;
        return Math.min(1.0, BASE_CHANCE * mult);
    }

    /** Absolute chance for one rarity = gate × that rarity's weight share. */
    public static double rarityAbsoluteChance(
            int luckLevel, boolean endLike, GachaTicketItems.Rarity rarity) {
        double sum = weightSum(endLike);
        if (sum <= 0.0 || rarity == null) {
            return 0.0;
        }
        double weight = GachaChestListener.chance(rarity, endLike);
        return ticketChance(luckLevel) * (weight / sum);
    }

    /** Absolute Dirt chance = gate × Dirt weight share. */
    public static double dirtAbsoluteChance(int luckLevel, boolean endLike) {
        return rarityAbsoluteChance(luckLevel, endLike, GachaTicketItems.Rarity.DIRT);
    }

    /**
     * Effective LotS: open water required. Main × off when both have it, then capped at {@link
     * #LUCK_CAP}.
     */
    public static int effectiveLuck(Player player, boolean openWater) {
        if (player == null || !openWater) {
            return 0;
        }
        int main = soft(level(player.getInventory().getItemInMainHand(), Enchantment.LUCK_OF_THE_SEA));
        int off = soft(level(player.getInventory().getItemInOffHand(), Enchantment.LUCK_OF_THE_SEA));
        if (main > 0 && off > 0) {
            long prod = (long) main * (long) off;
            return (int) Math.min(LUCK_CAP, prod);
        }
        return Math.max(main, off);
    }

    /** Weighted single rarity using the chest D-030 table as weights. */
    public static GachaTicketItems.Rarity rollRarity(boolean endLike) {
        double total = weightSum(endLike);
        double roll = ThreadLocalRandom.current().nextDouble() * total;
        GachaTicketItems.Rarity last = GachaTicketItems.Rarity.DIRT;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            last = rarity;
            roll -= GachaChestListener.chance(rarity, endLike);
            if (roll < 0.0) {
                return rarity;
            }
        }
        return last;
    }

    static double weightSum(boolean endLike) {
        double total = 0.0;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            total += GachaChestListener.chance(rarity, endLike);
        }
        return total;
    }

    static int soft(int level) {
        if (level <= 0) {
            return 0;
        }
        return Math.min(LUCK_CAP, level);
    }

    static int level(ItemStack stack, Enchantment enchantment) {
        if (stack == null || stack.getType().isAir() || enchantment == null) {
            return 0;
        }
        int trueLevel = trueLevel(stack, enchantment);
        if (trueLevel > 0) {
            return trueLevel;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            Integer stored = meta.getEnchants().get(enchantment);
            if (stored != null && stored > 0) {
                return stored;
            }
        }
        return stack.getEnchantmentLevel(enchantment);
    }

    private static int trueLevel(ItemStack stack, Enchantment enchantment) {
        if (!stack.hasItemMeta() || TRUE_LEVEL == null || TRUE_KEY == null) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        String key = meta.getPersistentDataContainer().get(TRUE_KEY, PersistentDataType.STRING);
        Integer value = meta.getPersistentDataContainer().get(TRUE_LEVEL, PersistentDataType.INTEGER);
        if (key == null || value == null || value <= 0) {
            return 0;
        }
        String full = enchantment.getKey().toString();
        if (full.equalsIgnoreCase(key) || enchantment.getKey().getKey().equalsIgnoreCase(key)) {
            return value;
        }
        return 0;
    }
}
