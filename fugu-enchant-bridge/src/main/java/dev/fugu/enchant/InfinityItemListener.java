package dev.fugu.enchant;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Infinity on placeable/consumable stacks: soft×N free uses without consuming the item. Bow arrow
 * infinity stays in {@link RangedEnchantListener}.
 */
public final class InfinityItemListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final PlacedEnchantSnapshotListener placedSnapshots;
    private final EnchantLoreService loreService;

    public InfinityItemListener(
            EnchantBridgeConfig config,
            JavaPlugin plugin,
            PlacedEnchantSnapshotListener placedSnapshots,
            EnchantLoreService loreService) {
        this.config = config;
        this.plugin = plugin;
        this.placedSnapshots = placedSnapshots;
        this.loreService = loreService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        EquipmentSlot hand = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack placed = event.getItemInHand();
        // Only safe common building blocks without TileEntity/BlockStateMeta may be refunded.
        if (placed == null || placed.getType().isAir() || !placed.getType().isBlock()) {
            return;
        }
        if (!InfinityPlacementRules.isSafeBuildingBlock(placed.getType(), placed)) {
            return;
        }
        int soft = softInfinity(placed);
        if (soft <= 0) {
            return;
        }
        if (InfinityUses.remaining(placed, soft, config.infinityUsesPerSoft(), plugin) <= 0) {
            return;
        }
        ItemStack template = placed.clone();
        template.setAmount(1);
        org.bukkit.Material placedType = event.getBlockPlaced().getType();
        Location blockLoc = event.getBlockPlaced().getLocation();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (blockLoc.getWorld() == null
                                    || blockLoc.getBlock().getType() != placedType) {
                                return;
                            }
                            if (refundAfterUse(player, hand, template, soft)) {
                                if (placedSnapshots != null) {
                                    placedSnapshots.clearSnapshot(blockLoc);
                                }
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        ItemStack item = event.getItem();
        int soft = softInfinity(item);
        if (soft <= 0) {
            return;
        }
        ItemStack keep = item.clone();
        keep.setAmount(1);
        if (!InfinityUses.trySpend(keep, soft, config.infinityUsesPerSoft(), plugin)) {
            return;
        }
        if (loreService != null) {
            loreService.refresh(keep);
        }
        event.setItem(keep);
        try {
            event.getClass().getMethod("setReplacement", ItemStack.class).invoke(event, keep);
        } catch (ReflectiveOperationException ignored) {
            EquipmentSlot hand =
                    similarHand(player, item) == EquipmentSlot.OFF_HAND
                            ? EquipmentSlot.OFF_HAND
                            : EquipmentSlot.HAND;
            plugin.getServer()
                    .getScheduler()
                    .runTask(plugin, () -> setHand(player, hand, keep));
        }
        EquipmentSlot slot = similarHand(player, item);
        refreshLore(player, slot);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        scheduleBucketRefund(event.getPlayer(), event.getItemStack(), event.getHand());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        scheduleBucketRefund(event.getPlayer(), event.getItemStack(), event.getHand());
    }

    private void scheduleBucketRefund(Player player, ItemStack bucket, EquipmentSlot hand) {
        if (!config.enabled() || player == null || bucket == null || bucket.getType().isAir()) {
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        int soft = softInfinity(bucket);
        if (soft <= 0) {
            return;
        }
        if (InfinityUses.remaining(bucket, soft, config.infinityUsesPerSoft(), plugin) <= 0) {
            return;
        }
        ItemStack template = bucket.clone();
        template.setAmount(1);
        EquipmentSlot slot = hand == null ? EquipmentSlot.HAND : hand;
        plugin.getServer()
                .getScheduler()
                .runTask(plugin, () -> refundAfterUse(player, slot, template, soft));
    }

    /** @return true when a free Infinity use was spent and the stack was refunded */
    private boolean refundAfterUse(Player player, EquipmentSlot hand, ItemStack template, int soft) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        ItemStack cur = getHand(player, hand);
        if (cur == null || cur.getType().isAir()) {
            ItemStack one = template.clone();
            one.setAmount(1);
            if (!InfinityUses.trySpend(one, soft, config.infinityUsesPerSoft(), plugin)) {
                return false;
            }
            setHand(player, hand, one);
            refreshLore(player, hand);
            return true;
        }
        if (!isRefundTargetMatch(cur, template)) {
            return false;
        }
        if (!InfinityUses.trySpend(cur, soft, config.infinityUsesPerSoft(), plugin)) {
            return false;
        }
        cur.setAmount(Math.min(cur.getMaxStackSize(), cur.getAmount() + 1));
        setHand(player, hand, cur);
        refreshLore(player, hand);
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

    private static EquipmentSlot similarHand(Player player, ItemStack item) {
        ItemStack off = player.getInventory().getItemInOffHand();
        if (off != null && off.isSimilar(item)) {
            return EquipmentSlot.OFF_HAND;
        }
        return EquipmentSlot.HAND;
    }

    static boolean isRefundTargetMatch(ItemStack current, ItemStack template) {
        return current != null && template != null && current.isSimilar(template);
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
