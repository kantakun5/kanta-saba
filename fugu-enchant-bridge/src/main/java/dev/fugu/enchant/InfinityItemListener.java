package dev.fugu.enchant;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Infinity free-use on consumables only (B-131 L-2). Bow arrows stay in {@link
 * RangedEnchantListener}. Blocks, containers and buckets are never refunded.
 *
 * <p>The refund runs one tick after the consume and only when the inventory proves that exactly one
 * item was consumed from the same hand and no stack was moved or split in between. If the result is
 * ambiguous the item is simply consumed (no duplication, no budget spent).
 */
public final class InfinityItemListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final EnchantLoreService loreService;

    public InfinityItemListener(
            EnchantBridgeConfig config, JavaPlugin plugin, EnchantLoreService loreService) {
        this.config = config;
        this.plugin = plugin;
        this.loreService = loreService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || item.getType().isAir()) {
            return;
        }
        // Free-use applies to consumables only; blocks / containers / buckets never reach this.
        if (!InfinityUses.isConsumable(item.getType())) {
            return;
        }
        int soft = softInfinity(item);
        if (soft <= 0) {
            return;
        }
        if (InfinityUses.remaining(item, soft, config.infinityUsesPerSoft(), plugin) <= 0) {
            return;
        }
        EquipmentSlot hand = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack before = getHand(player, hand);
        int beforeAmount = before == null ? 0 : before.getAmount();
        if (beforeAmount <= 0) {
            return;
        }
        ItemStack template = item.clone();
        template.setAmount(1);
        int totalBefore = countMatching(player, template);
        int stacksBefore = countMatchingStacks(player, template);
        int bottlesBefore = countMaterial(player, Material.GLASS_BOTTLE);
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () ->
                                refundConsumed(
                                        player,
                                        hand,
                                        template,
                                        soft,
                                        beforeAmount,
                                        totalBefore,
                                        stacksBefore,
                                        bottlesBefore));
    }

    /**
     * Applies the free use after vanilla consumed the item. Budget is spent only when the item is
     * actually put back.
     */
    private void refundConsumed(
            Player player,
            EquipmentSlot hand,
            ItemStack template,
            int soft,
            int beforeAmount,
            int totalBefore,
            int stacksBefore,
            int bottlesBefore) {
        if (player == null
                || !player.isOnline()
                || player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        ItemStack now = getHand(player, hand);
        Material nowType = now == null ? Material.AIR : now.getType();
        int nowAmount = now == null ? 0 : now.getAmount();
        InfinityUses.Refund action =
                InfinityUses.decideRefund(
                        template.getType(),
                        InfinityUses.isConsumable(template.getType()),
                        beforeAmount,
                        nowType,
                        nowAmount,
                        totalBefore,
                        countMatching(player, template),
                        stacksBefore,
                        countMatchingStacks(player, template));
        boolean bottleRemainder = InfinityUses.hasBottleRemainder(template.getType());
        int bottlesAfter =
                bottleRemainder ? countMaterial(player, Material.GLASS_BOTTLE) : 0;
        if (bottleRemainder
                && action != InfinityUses.Refund.NONE
                && !InfinityUses.bottleRemainderRefundAllowed(bottlesBefore, bottlesAfter)) {
            // No generated bottle, a dropped bottle, or an unrelated inventory change: refuse
            // rather than create a free item or silently keep an extra bottle.
            return;
        }
        switch (action) {
            case ADD_ONE -> {
                if (now == null || now.getType() != template.getType()) {
                    return;
                }
                if (now.getAmount() >= now.getMaxStackSize()) {
                    return; // no room: do not spend budget for a lost refund
                }
                // The vanilla bottle sits in another slot for a stack consume. Remove it before
                // adding the consumable so honey/potions are 1:1 and glass bottles do not grow.
                int bottleSlot = bottleRemainder ? findGlassBottleSlot(player) : -1;
                if (bottleRemainder && bottleSlot < 0) {
                    return;
                }
                if (!InfinityUses.trySpend(now, soft, config.infinityUsesPerSoft(), plugin)) {
                    return;
                }
                if (bottleRemainder && !removeOneAt(player, bottleSlot)) {
                    return; // budget already spent, but no item was minted (safe side)
                }
                now.setAmount(now.getAmount() + 1);
                setHand(player, hand, now);
                refreshLore(player, hand);
            }
            case CREATE_ONE -> {
                ItemStack one = template.clone();
                one.setAmount(1);
                int bottleSlot = bottleRemainder ? findGlassBottleSlot(player) : -1;
                if (bottleRemainder && bottleSlot < 0) {
                    return;
                }
                if (!InfinityUses.trySpend(one, soft, config.infinityUsesPerSoft(), plugin)) {
                    return;
                }
                if (bottleRemainder && !removeOneAt(player, bottleSlot)) {
                    return;
                }
                setHand(player, hand, one);
                refreshLore(player, hand);
            }
            case REPLACE_REMAINDER -> {
                ItemStack one = template.clone();
                one.setAmount(1);
                if (!InfinityUses.trySpend(one, soft, config.infinityUsesPerSoft(), plugin)) {
                    return;
                }
                // The generated bottle is in the hand and is replaced 1:1 by the consumable.
                setHand(player, hand, one);
                refreshLore(player, hand);
            }
            default -> {
                // Ambiguous / conflicting: let vanilla consume it.
            }
        }
    }

    /** Count a material across the whole player inventory (hand, offhand, storage, armor). */
    static int countMaterial(Player player, Material material) {
        if (player == null || material == null) {
            return 0;
        }
        int count = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && stack.getType() == material) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    /** Index of a glass-bottle stack, using the pure selector for the actual slot. */
    private static int findGlassBottleSlot(Player player) {
        ItemStack[] contents = player.getInventory().getContents();
        int[] counts = new int[contents.length];
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (stack != null && stack.getType() == Material.GLASS_BOTTLE) {
                counts[i] = stack.getAmount();
            }
        }
        return InfinityUses.firstPositiveSlot(counts);
    }

    private static boolean removeOneAt(Player player, int slot) {
        if (slot < 0) {
            return false;
        }
        ItemStack stack = player.getInventory().getItem(slot);
        if (stack == null || stack.getType() != Material.GLASS_BOTTLE) {
            return false;
        }
        if (stack.getAmount() <= 1) {
            player.getInventory().setItem(slot, null);
        } else {
            stack.setAmount(stack.getAmount() - 1);
            player.getInventory().setItem(slot, stack);
        }
        return true;
    }

    private void refreshLore(Player player, EquipmentSlot hand) {
        if (loreService == null) {
            return;
        }
        ItemStack stack = getHand(player, hand);
        if (stack != null && !stack.getType().isAir()) {
            loreService.refresh(stack);
        }
    }

    private int softInfinity(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0;
        }
        int raw = EnchantLevels.level(stack, Enchantment.INFINITY);
        return EnchantHands.soft(raw, config.softCap(Enchantment.INFINITY));
    }

    /** Matching items anywhere in the player inventory (including the used hand). */
    static int countMatching(Player player, ItemStack template) {
        if (player == null || template == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && !stack.getType().isAir() && stack.isSimilar(template)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /** Matching non-empty stacks in the player inventory (including the used hand). */
    static int countMatchingStacks(Player player, ItemStack template) {
        if (player == null || template == null) {
            return 0;
        }
        int stacks = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && !stack.getType().isAir() && stack.isSimilar(template)) {
                stacks++;
            }
        }
        return stacks;
    }

    private static ItemStack getHand(Player player, EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
    }

    private static void setHand(Player player, EquipmentSlot hand, ItemStack stack) {
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(stack);
        } else {
            player.getInventory().setItemInMainHand(stack);
        }
    }
}
