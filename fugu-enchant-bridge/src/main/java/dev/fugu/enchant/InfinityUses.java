package dev.fugu.enchant;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Infinity free-use budget on consumable stacks: max = soft × usesPerSoft. Blocks, containers and
 * buckets are never refunded (B-131 L-2).
 */
public final class InfinityUses {
    public static final String PDC_USED = "infinity_uses_used";

    /** What the next tick should do after a consume event. */
    enum Refund {
        /** Do nothing (ambiguous / conflicting / not a consumable). */
        NONE,
        /** Put one item back into the same hand stack. */
        ADD_ONE,
        /** The last item of a stack was consumed: create one fresh item in that hand. */
        CREATE_ONE,
        /** Replace the vanilla bottle remainder with the consumed bottle item. */
        REPLACE_REMAINDER
    }

    private InfinityUses() {}

    /**
     * Free-use applies to consumables only. Buckets (including milk) are deliberately excluded, as
     * are blocks and containers.
     */
    static boolean isConsumable(Material type) {
        if (type == null || EnchantMaterials.isAir(type) || type == Material.MILK_BUCKET) {
            return false;
        }
        if (type == Material.POTION || type == Material.HONEY_BOTTLE) {
            return true;
        }
        try {
            return !type.isBlock() && type.isEdible();
        } catch (RuntimeException | LinkageError ex) {
            // No server registry (unit tests): only the explicit cases above are consumable.
            return false;
        }
    }

    /** Pure classification for tests: caller supplies the registry-backed block/edible flags. */
    static boolean isConsumable(Material type, boolean block, boolean edible) {
        if (EnchantMaterials.isAir(type) || type == Material.MILK_BUCKET) {
            return false;
        }
        if (type == Material.POTION || type == Material.HONEY_BOTTLE) {
            return true;
        }
        return !block && edible;
    }

    /** Consumables that leave a glass bottle in the hand when used. */
    static boolean hasBottleRemainder(Material type) {
        return type == Material.POTION || type == Material.HONEY_BOTTLE;
    }

    /**
     * The vanilla remainder must be exactly one new glass bottle. If the inventory gained none
     * (full/dropped) or more than one, refunding would either mint a free item or hide an ambiguous
     * change, so the safe side refuses.
     */
    static boolean bottleRemainderRefundAllowed(int bottlesBefore, int bottlesAfter) {
        return bottlesAfter == bottlesBefore + 1;
    }

    /** First inventory slot with a positive count; -1 when none. */
    static int firstPositiveSlot(int[] amounts) {
        if (amounts == null) {
            return -1;
        }
        for (int i = 0; i < amounts.length; i++) {
            if (amounts[i] > 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Decide the refund from the <em>actual</em> hand/inventory state one tick after consuming.
     *
     * <p>Refuses whenever the numbers do not prove "exactly one item of this stack was consumed and
     * nothing was moved or split". That keeps a moved/split stack from minting a free copy. Budget
     * is only spent after the refund is actually applied.
     *
     * @param consumedType item type that was consumed
     * @param consumable result of {@link #isConsumable(Material)} from the caller
     * @param beforeAmount amount in the used hand slot when the consume event fired
     * @param nowType item type in that slot now ({@link Material#AIR} when empty)
     * @param nowAmount amount in that slot now (0 when empty)
     * @param totalBefore matching items in the inventory before (including the used stack)
     * @param totalAfter matching items in the inventory after
     * @param stacksBefore matching stacks in the inventory before (including the used stack)
     * @param stacksAfter matching stacks in the inventory after
     */
    static Refund decideRefund(
            Material consumedType,
            boolean consumable,
            int beforeAmount,
            Material nowType,
            int nowAmount,
            int totalBefore,
            int totalAfter,
            int stacksBefore,
            int stacksAfter) {
        if (consumedType == null
                || EnchantMaterials.isAir(consumedType)
                || !consumable
                || beforeAmount <= 0) {
            return Refund.NONE;
        }
        Material present = nowType == null ? Material.AIR : nowType;
        int amount = Math.max(0, nowAmount);
        boolean emptyHand = EnchantMaterials.isAir(present) || amount <= 0;
        boolean exactlyOneGone = totalAfter == totalBefore - 1 && stacksAfter == stacksBefore - 1;

        if (!emptyHand && present == consumedType) {
            // Normal partial consume: the same stack lost exactly one item.
            return amount == beforeAmount - 1 ? Refund.ADD_ONE : Refund.NONE;
        }
        if (emptyHand) {
            // Only the last item of a single stack may create a fresh item. If the stack was moved
            // elsewhere the totals still match the "before" counts and this is refused.
            return beforeAmount == 1 && exactlyOneGone ? Refund.CREATE_ONE : Refund.NONE;
        }
        if (hasBottleRemainder(consumedType)
                && present == Material.GLASS_BOTTLE
                && amount == 1
                && beforeAmount == 1
                && exactlyOneGone) {
            return Refund.REPLACE_REMAINDER;
        }
        return Refund.NONE;
    }

    public static int budget(int soft, int usesPerSoft) {
        if (soft <= 0 || usesPerSoft <= 0) {
            return 0;
        }
        long v = (long) soft * (long) usesPerSoft;
        return (int) Math.min(Integer.MAX_VALUE, v);
    }

    public static int used(ItemStack stack, JavaPlugin plugin) {
        if (stack == null || plugin == null) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        Integer v = meta.getPersistentDataContainer().get(key(plugin), PersistentDataType.INTEGER);
        return v == null ? 0 : Math.max(0, v);
    }

    public static int remaining(ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        return Math.max(0, budget(soft, usesPerSoft) - used(stack, plugin));
    }

    /**
     * Spends one free use if budget remains. Mutates stack PDC. Returns false if no budget (caller
     * should let vanilla consume).
     */
    public static boolean trySpend(ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        int max = budget(soft, usesPerSoft);
        if (max <= 0 || stack == null || plugin == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        int already = used(stack, plugin);
        if (already >= max) {
            return false;
        }
        meta.getPersistentDataContainer().set(key(plugin), PersistentDataType.INTEGER, already + 1);
        stack.setItemMeta(meta);
        return true;
    }

    static NamespacedKey key(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_USED);
    }
}
