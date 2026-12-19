package dev.fugu.gacha;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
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

    static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString("fugu:enchant_true_level");
    static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    static final NamespacedKey PER_ENCHANT_LOTS_KEY =
            NamespacedKey.fromString("fugu:enchant_true_luck_of_the_sea");
    static final NamespacedKey CONSUMED_LOTS_KEY =
            NamespacedKey.fromString("fugu:consumed_luck_of_the_sea");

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
     * Effective LotS: open water required. Main + off + consumed, capped at {@link #LUCK_CAP}.
     */
    public static int effectiveLuck(Player player, boolean openWater) {
        if (player == null || !openWater) {
            return 0;
        }
        int main = soft(level(player.getInventory().getItemInMainHand(), Enchantment.LUCK_OF_THE_SEA));
        int off = soft(level(player.getInventory().getItemInOffHand(), Enchantment.LUCK_OF_THE_SEA));
        int consumed = soft(consumedLuck(player.getPersistentDataContainer()));
        return combineLuck(main, off, consumed);
    }

    static int combineLuck(int main, int off, int consumed) {
        long sum = (long) Math.max(0, main) + Math.max(0, off) + Math.max(0, consumed);
        return (int) Math.min(LUCK_CAP, Math.max(0L, sum));
    }

    static int consumedLuck(PersistentDataContainerView pdc) {
        if (pdc == null || CONSUMED_LOTS_KEY == null) {
            return 0;
        }
        if (!pdc.has(CONSUMED_LOTS_KEY, PersistentDataType.INTEGER)) {
            return 0;
        }
        Integer value = pdc.get(CONSUMED_LOTS_KEY, PersistentDataType.INTEGER);
        return value == null ? 0 : Math.max(0, value);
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
        if (stack == null || isAir(stack.getType()) || enchantment == null || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        boolean hasEnchant = meta.hasEnchant(enchantment);
        int vanillaLevel = hasEnchant ? meta.getEnchantLevel(enchantment) : 0;
        if (hasEnchant && vanillaLevel <= 0) {
            Integer mapLevel = meta.getEnchants().get(enchantment);
            vanillaLevel = mapLevel != null ? mapLevel : 0;
        }
        return resolveAppliedLevel(
                stack.getType(), meta, hasEnchant, vanillaLevel, enchantment.getKey().toString());
    }

    static int resolveAppliedLevel(
            Material type,
            ItemMeta meta,
            boolean hasEnchant,
            int vanillaLevel,
            String enchantKey) {
        if (isAir(type)
                || type == Material.ENCHANTED_BOOK
                || meta == null
                || meta instanceof EnchantmentStorageMeta
                || !hasEnchant) {
            return 0;
        }
        int trueLevel = trueLevel(meta.getPersistentDataContainer(), enchantKey);
        return Math.max(trueLevel, Math.max(0, vanillaLevel));
    }

    static boolean isAir(Material type) {
        return type == null
                || type == Material.AIR
                || type == Material.CAVE_AIR
                || type == Material.VOID_AIR;
    }

    static int trueLevel(PersistentDataContainerView pdc, String enchantKey) {
        if (pdc == null || enchantKey == null || enchantKey.isBlank()) {
            return 0;
        }
        String perName = GachaPrizePool.perEnchantKeyName(enchantKey);
        if (perName != null) {
            NamespacedKey perKey = NamespacedKey.fromString("fugu:" + perName);
            if (perKey != null && pdc.has(perKey, PersistentDataType.INTEGER)) {
                Integer perVal = pdc.get(perKey, PersistentDataType.INTEGER);
                if (perVal != null && perVal > 0) {
                    return perVal;
                }
            }
        }
        if (TRUE_KEY == null || TRUE_LEVEL == null) {
            return 0;
        }
        if (!pdc.has(TRUE_KEY, PersistentDataType.STRING)
                || !pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)) {
            return 0;
        }
        String key = pdc.get(TRUE_KEY, PersistentDataType.STRING);
        Integer value = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
        if (key == null || value == null || value <= 0) {
            return 0;
        }
        if (matchesKey(enchantKey, key)) {
            return value;
        }
        return 0;
    }

    /**
     * B-279 D-4 (EC395): canonical-key exact equality. A bare stored key matches only the
     * {@code minecraft:} enchant of the same path (no cross-namespace tail matching).
     */
    static boolean matchesKey(String enchantKey, String storedKey) {
        String expected = GachaPrizePool.normalizeEnchantKey(enchantKey);
        String stored = GachaPrizePool.normalizeEnchantKey(storedKey);
        return expected != null && expected.equals(stored);
    }
}
