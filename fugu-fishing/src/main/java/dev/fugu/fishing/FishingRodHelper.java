package dev.fugu.fishing;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Pure/Bukkit helpers for reading 2048-level rod enchantments, consuming bait,
 * resolving ecological habitat from a Bukkit location, and delivering items safely.
 */
public final class FishingRodHelper {
    private static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    private static final NamespacedKey PER_ENCHANT_LOTS_KEY =
            NamespacedKey.fromString("fugu:enchant_true_luck_of_the_sea");
    private static final NamespacedKey PER_ENCHANT_LURE_KEY =
            NamespacedKey.fromString("fugu:enchant_true_lure");
    private static final NamespacedKey CONSUMED_LOTS_KEY =
            NamespacedKey.fromString("fugu:consumed_luck_of_the_sea");
    private static final NamespacedKey CONSUMED_LURE_KEY =
            NamespacedKey.fromString("fugu:consumed_lure");

    public record BaitInfo(BaitType type, int totalCount) {}

    private FishingRodHelper() {}

    public static int readLuckOfTheSeaLevel(Player player, int cap) {
        if (player == null) {
            return 0;
        }
        int main = readEnchantLevel(player.getInventory().getItemInMainHand(), Enchantment.LUCK_OF_THE_SEA, PER_ENCHANT_LOTS_KEY);
        int off = readEnchantLevel(player.getInventory().getItemInOffHand(), Enchantment.LUCK_OF_THE_SEA, PER_ENCHANT_LOTS_KEY);
        int consumed = readConsumedInt(player.getPersistentDataContainer(), CONSUMED_LOTS_KEY);
        long sum = (long) Math.max(0, main) + Math.max(0, off) + Math.max(0, consumed);
        return (int) Math.min(Math.max(0, cap), Math.max(0L, sum));
    }

    public static int readLureLevel(Player player, int cap) {
        if (player == null) {
            return 0;
        }
        int main = readEnchantLevel(player.getInventory().getItemInMainHand(), Enchantment.LURE, PER_ENCHANT_LURE_KEY);
        int off = readEnchantLevel(player.getInventory().getItemInOffHand(), Enchantment.LURE, PER_ENCHANT_LURE_KEY);
        int consumed = readConsumedInt(player.getPersistentDataContainer(), CONSUMED_LURE_KEY);
        long sum = (long) Math.max(0, main) + Math.max(0, off) + Math.max(0, consumed);
        return (int) Math.min(Math.max(0, cap), Math.max(0L, sum));
    }

    static int readEnchantLevel(ItemStack stack, Enchantment enchant, NamespacedKey perKey) {
        if (stack == null || stack.getType().isAir() || stack.getType() == Material.ENCHANTED_BOOK || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta instanceof EnchantmentStorageMeta || !meta.hasEnchant(enchant)) {
            return 0;
        }
        int vanilla = Math.max(0, meta.getEnchantLevel(enchant));
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        int trueLv = readTrueEnchantLevel(pdc, enchant.getKey().toString(), perKey);
        return Math.max(vanilla, trueLv);
    }

    private static int readTrueEnchantLevel(
            PersistentDataContainerView pdc, String enchantKey, NamespacedKey perKey) {
        if (pdc == null) {
            return 0;
        }
        if (perKey != null && pdc.has(perKey, PersistentDataType.INTEGER)) {
            Integer v = pdc.get(perKey, PersistentDataType.INTEGER);
            if (v != null && v > 0) {
                return v;
            }
        }
        if (TRUE_KEY != null && TRUE_LEVEL != null
                && pdc.has(TRUE_KEY, PersistentDataType.STRING)
                && pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)) {
            String key = pdc.get(TRUE_KEY, PersistentDataType.STRING);
            Integer lv = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
            if (key != null && lv != null && lv > 0 && matchesEnchantKey(enchantKey, key)) {
                return lv;
            }
        }
        return 0;
    }

    private static int readConsumedInt(PersistentDataContainerView pdc, NamespacedKey key) {
        if (pdc == null || key == null || !pdc.has(key, PersistentDataType.INTEGER)) {
            return 0;
        }
        Integer v = pdc.get(key, PersistentDataType.INTEGER);
        return v == null ? 0 : Math.max(0, v);
    }

    private static boolean matchesEnchantKey(String expectedKey, String storedKey) {
        if (expectedKey.equalsIgnoreCase(storedKey)) {
            return true;
        }
        int colon = expectedKey.indexOf(':');
        String bare = colon >= 0 ? expectedKey.substring(colon + 1) : expectedKey;
        return bare.equalsIgnoreCase(storedKey);
    }

    /**
     * Finds the active bait (offhand prioritized, then inventory slots 0..35) without consuming.
     */
    public static Optional<BaitInfo> inspectActiveBait(Player player) {
        if (player == null) {
            return Optional.empty();
        }
        PlayerInventory inv = player.getInventory();
        BaitType chosen = null;
        Optional<BaitType> off = FishItems.readBait(inv.getItemInOffHand());
        if (off.isPresent()) {
            chosen = off.get();
        } else {
            for (int i = 0; i < 36; i++) {
                Optional<BaitType> slotBait = FishItems.readBait(inv.getItem(i));
                if (slotBait.isPresent()) {
                    chosen = slotBait.get();
                    break;
                }
            }
        }
        if (chosen == null) {
            return Optional.empty();
        }
        int count = countBait(inv, chosen);
        return Optional.of(new BaitInfo(chosen, count));
    }

    /**
     * Consumes 1 unit of the active bait (offhand prioritized, then inventory 0..35).
     */
    public static Optional<BaitType> consumeOneBait(Player player) {
        if (player == null) {
            return Optional.empty();
        }
        PlayerInventory inv = player.getInventory();
        ItemStack offhand = inv.getItemInOffHand();
        Optional<BaitType> off = FishItems.readBait(offhand);
        if (off.isPresent()) {
            decrementSlot(inv, -1, offhand);
            return off;
        }
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            Optional<BaitType> slotBait = FishItems.readBait(stack);
            if (slotBait.isPresent()) {
                decrementSlot(inv, i, stack);
                return slotBait;
            }
        }
        return Optional.empty();
    }

    private static int countBait(PlayerInventory inv, BaitType target) {
        int sum = 0;
        if (FishItems.readBait(inv.getItemInOffHand()).map(b -> b == target).orElse(false)) {
            sum += inv.getItemInOffHand().getAmount();
        }
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (FishItems.readBait(stack).map(b -> b == target).orElse(false)) {
                sum += stack.getAmount();
            }
        }
        return sum;
    }

    private static void decrementSlot(PlayerInventory inv, int slot, ItemStack stack) {
        int next = stack.getAmount() - 1;
        if (next <= 0) {
            if (slot < 0) {
                inv.setItemInOffHand(null);
            } else {
                inv.setItem(slot, null);
            }
        } else {
            stack.setAmount(next);
        }
    }

    public static FishHabitat resolveHabitat(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return FishHabitat.RIVER;
        }
        World world = loc.getWorld();
        Biome biome = loc.getBlock().getBiome();
        String biomeName = biome.getKey().getKey();
        int blockY = loc.getBlockY();
        int skyLight = Byte.toUnsignedInt((byte) loc.getBlock().getLightFromSky());
        return FishHabitat.resolve(world.getEnvironment(), biomeName, blockY, skyLight);
    }

    public static void giveOrDrop(Player player, ItemStack item) {
        if (player == null || item == null || item.getType().isAir()) {
            return;
        }
        var leftovers = player.getInventory().addItem(item);
        if (!leftovers.isEmpty()) {
            Location dropLoc = player.getLocation();
            World world = dropLoc.getWorld();
            if (world != null) {
                for (ItemStack extra : leftovers.values()) {
                    world.dropItemNaturally(dropLoc, extra, dropped -> dropped.setOwner(player.getUniqueId()));
                }
            }
        }
    }

    public static String formatCoins(long coins) {
        return String.format(Locale.US, "%,d", Math.max(0L, coins));
    }
}
