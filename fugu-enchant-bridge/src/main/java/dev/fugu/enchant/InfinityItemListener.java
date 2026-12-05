package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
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
        if (placed == null || placed.getType().isAir()) {
            return;
        }
        if (isPowderSnowBucketPlace(placed.getType(), event.getBlockPlaced().getType())) {
            handlePowderSnowBucketPlace(event, player, hand, placed);
            return;
        }
        // Only safe common building blocks without TileEntity/BlockStateMeta may be refunded.
        if (!placed.getType().isBlock()) {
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
        final int heldSlot =
                hand == EquipmentSlot.HAND ? player.getInventory().getHeldItemSlot() : -1;
        final int expectedAfterPlace = Math.max(0, placed.getAmount() - 1);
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
                            if (refundAfterUse(
                                    player, hand, heldSlot, expectedAfterPlace, template, soft)) {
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
        keep.setAmount(Math.max(1, item.getAmount()));
        if (!InfinityUses.trySpend(keep, soft, config.infinityUsesPerSoft(), plugin)) {
            return;
        }
        if (loreService != null) {
            loreService.refresh(keep);
        }
        ItemStack consumeCopy = keep.clone();
        consumeCopy.setAmount(1);
        consumeCopy.unsetData(DataComponentTypes.USE_REMAINDER);
        event.setItem(consumeCopy);
        event.setReplacement(keep);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        EquipmentSlot hand = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack held = player.getInventory().getItem(hand);
        if (held == null || !isRefundableFluidBucket(held.getType(), held.getAmount())) {
            return;
        }
        int soft = softInfinity(held);
        if (soft <= 0) {
            return;
        }
        ItemStack keep = held.clone();
        keep.setAmount(1);
        if (!InfinityUses.trySpend(keep, soft, config.infinityUsesPerSoft(), plugin)) {
            return;
        }
        if (loreService != null) {
            loreService.refresh(keep);
        }
        event.setItemStack(keep);
    }

    static boolean isRefundableFluidBucket(Material type, int amount) {
        return amount == 1
                && (type == Material.WATER_BUCKET || type == Material.LAVA_BUCKET);
    }

    private void handlePowderSnowBucketPlace(
            BlockPlaceEvent event, Player player, EquipmentSlot hand, ItemStack placed) {
        if (placed.getAmount() != 1) {
            return;
        }
        int soft = softInfinity(placed);
        if (soft <= 0) {
            return;
        }
        if (InfinityUses.remaining(placed, soft, config.infinityUsesPerSoft(), plugin) <= 0) {
            return;
        }
        final int heldSlot =
                hand == EquipmentSlot.HAND ? player.getInventory().getHeldItemSlot() : -1;
        ItemStack template = placed.clone();
        template.setAmount(1);
        Location blockLoc = event.getBlockPlaced().getLocation();
        if (placedSnapshots != null) {
            placedSnapshots.clearSnapshot(blockLoc);
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()
                                    || blockLoc.getWorld() == null
                                    || blockLoc.getBlock().getType() != Material.POWDER_SNOW) {
                                return;
                            }
                            ItemStack cur = getSlotItem(player, hand, heldSlot);
                            if (!isPlainEmptyBucketReplacement(cur)) {
                                return;
                            }
                            ItemStack keep = template.clone();
                            keep.setAmount(1);
                            if (!InfinityUses.trySpend(
                                    keep, soft, config.infinityUsesPerSoft(), plugin)) {
                                return;
                            }
                            if (loreService != null) {
                                loreService.refresh(keep);
                            }
                            setSlotItem(player, hand, heldSlot, keep);
                            if (placedSnapshots != null) {
                                placedSnapshots.clearSnapshot(blockLoc);
                            }
                        });
    }

    static boolean isPowderSnowBucketPlace(Material itemType, Material placedBlockType) {
        return itemType == Material.POWDER_SNOW_BUCKET
                && placedBlockType == Material.POWDER_SNOW;
    }

    static boolean isPlainEmptyBucketReplacement(ItemStack cur) {
        if (cur == null || cur.getType() != Material.BUCKET || cur.getAmount() != 1) {
            return false;
        }
        return !EnchantLevels.hasAny(cur) && cur.getEnchantments().isEmpty();
    }

    static boolean matchesPostPlaceCount(
            boolean currentEmpty, int currentAmount, int expectedAfterPlace) {
        if (expectedAfterPlace < 0) {
            return true;
        }
        if (currentEmpty) {
            return expectedAfterPlace == 0;
        }
        return expectedAfterPlace > 0 && currentAmount == expectedAfterPlace;
    }

    /** @return true when a free Infinity use was spent and the stack was refunded */
    private boolean refundAfterUse(
            Player player,
            EquipmentSlot hand,
            int heldSlot,
            int expectedAfterPlace,
            ItemStack template,
            int soft) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        ItemStack cur = getSlotItem(player, hand, heldSlot);
        if (cur == null || cur.getType().isAir()) {
            if (!matchesPostPlaceCount(true, 0, expectedAfterPlace)) {
                return false;
            }
            ItemStack one = template.clone();
            one.setAmount(1);
            if (!InfinityUses.trySpend(one, soft, config.infinityUsesPerSoft(), plugin)) {
                return false;
            }
            if (loreService != null) {
                loreService.refresh(one);
            }
            setSlotItem(player, hand, heldSlot, one);
            return true;
        }
        if (!isRefundTargetMatch(cur, template)
                || !matchesPostPlaceCount(false, cur.getAmount(), expectedAfterPlace)) {
            return false;
        }
        if (!InfinityUses.trySpend(cur, soft, config.infinityUsesPerSoft(), plugin)) {
            return false;
        }
        cur.setAmount(Math.min(cur.getMaxStackSize(), cur.getAmount() + 1));
        if (loreService != null) {
            loreService.refresh(cur);
        }
        setSlotItem(player, hand, heldSlot, cur);
        return true;
    }

    private int softInfinity(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0;
        }
        int raw = EnchantLevels.level(stack, Enchantment.INFINITY);
        return EnchantHands.soft(raw, config.softCap(Enchantment.INFINITY));
    }

    static boolean isRefundTargetMatch(ItemStack current, ItemStack template) {
        return current != null && template != null && current.isSimilar(template);
    }

    private static ItemStack getSlotItem(Player player, EquipmentSlot hand, int heldSlot) {
        if (hand == EquipmentSlot.OFF_HAND) {
            return player.getInventory().getItemInOffHand();
        }
        if (heldSlot >= 0 && heldSlot < 9) {
            return player.getInventory().getItem(heldSlot);
        }
        return player.getInventory().getItemInMainHand();
    }

    private static void setSlotItem(
            Player player, EquipmentSlot hand, int heldSlot, ItemStack stack) {
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(stack);
        } else if (heldSlot >= 0 && heldSlot < 9) {
            player.getInventory().setItem(heldSlot, stack);
        } else {
            player.getInventory().setItemInMainHand(stack);
        }
    }
}
