package dev.fugu.enchant;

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
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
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
        // Only real non-container block items can be refunded by a place. Hoe tilling / axe
        // stripping fire BlockPlaceEvent with a tool, and containers (shulker boxes, chests, etc.)
        // hold nested items that would be duplicated wholesale if refunded.
        if (placed == null
                || placed.getType().isAir()
                || !placed.getType().isBlock()
                || isInfinityPlaceExcluded(placed)) {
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
        Location blockLoc = event.getBlockPlaced().getLocation();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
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

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        EquipmentSlot slot = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack input = getHand(player, slot);
        if (input == null || input.getType().isAir()) {
            return;
        }
        int soft = softInfinity(input);
        if (soft <= 0) {
            return;
        }
        ItemStack keep = input.clone();
        keep.setAmount(1);
        if (!InfinityUses.trySpend(keep, soft, config.infinityUsesPerSoft(), plugin)) {
            return;
        }
        if (loreService != null) {
            loreService.refresh(keep);
        }
        event.setItemStack(keep);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        EquipmentSlot slot = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack input = getHand(player, slot);
        if (input == null || input.getType().isAir()) {
            return;
        }
        int soft = softInfinity(input);
        if (soft <= 0) {
            return;
        }
        if (InfinityUses.remaining(input, soft, config.infinityUsesPerSoft(), plugin) <= 0) {
            return;
        }
        ItemStack template = input.clone();
        template.setAmount(1);
        plugin.getServer()
                .getScheduler()
                .runTask(plugin, () -> refundBucketFill(player, slot, template, soft));
    }

    private void refundBucketFill(
            Player player, EquipmentSlot slot, ItemStack template, int soft) {
        if (player == null || !player.isOnline()) {
            return;
        }
        ItemStack cur = getHand(player, slot);
        if (cur == null || cur.getType().isAir() || cur.getType() == template.getType()) {
            refundAfterUse(player, slot, template, soft);
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            return;
        }
        ItemStack one = template.clone();
        one.setAmount(1);
        if (!InfinityUses.trySpend(one, soft, config.infinityUsesPerSoft(), plugin)) {
            return;
        }
        if (loreService != null) {
            loreService.refresh(one);
        }
        player.getInventory().addItem(one);
    }

    /**
     * Excludes containers and tile-entity blocks carrying nested state from Infinity block-place
     * refunds so placing a filled shulker box or chest cannot duplicate its contents.
     */
    static boolean isInfinityPlaceExcluded(ItemStack stack) {
        if (stack == null) {
            return true;
        }
        if (isContainerBlockMaterial(stack.getType())) {
            return true;
        }
        try {
            return stack.hasItemMeta() && stack.getItemMeta() instanceof BlockStateMeta;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isContainerBlockMaterial(Material type) {
        if (type == null) {
            return true;
        }
        String name = type.name();
        if (name.endsWith("SHULKER_BOX")) {
            return true;
        }
        return switch (type) {
            case CHEST,
                    TRAPPED_CHEST,
                    BARREL,
                    HOPPER,
                    DISPENSER,
                    DROPPER,
                    FURNACE,
                    BLAST_FURNACE,
                    SMOKER,
                    BREWING_STAND,
                    CRAFTER,
                    DECORATED_POT,
                    CHISELED_BOOKSHELF,
                    LECTERN,
                    JUKEBOX,
                    SPAWNER,
                    TRIAL_SPAWNER,
                    VAULT,
                    BEEHIVE,
                    BEE_NEST,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    COMMAND_BLOCK,
                    CHAIN_COMMAND_BLOCK,
                    REPEATING_COMMAND_BLOCK,
                    STRUCTURE_BLOCK,
                    JIGSAW -> true;
            default -> false;
        };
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
        if (cur.getType() != template.getType()) {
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
