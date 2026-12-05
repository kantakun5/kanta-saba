package dev.fugu.signshop;

import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Chest + auto-sign interactions and protection; floating ItemDisplay is visual only. */
public final class ShopListener implements Listener {
    private static final BlockFace[] HORIZONTAL_FACES = {
        BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST
    };

    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final ShopPurchaseService purchases;
    private final ShopPricing pricing;

    public ShopListener(
            SignShopPlugin plugin, ShopStore store, ShopPurchaseService purchases) {
        this(plugin, store, purchases, plugin == null ? null : plugin.pricing());
    }

    ShopListener(
            SignShopPlugin plugin,
            ShopStore store,
            ShopPurchaseService purchases,
            ShopPricing pricing) {
        this.plugin = plugin;
        this.store = store;
        this.purchases = purchases;
        this.pricing = pricing;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (purchases != null) {
            purchases.deliverPending(event.getPlayer());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (plugin != null && purchases != null) {
            Player player = event.getPlayer();
            plugin.getServer()
                    .getScheduler()
                    .runTask(plugin, () -> purchases.deliverPending(player));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK
                && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (event.getAction() == Action.LEFT_CLICK_BLOCK && event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }

        var shopOpt = store.byBlock(block);
        if (shopOpt.isEmpty()) {
            return;
        }
        ShopRecord shop = shopOpt.get();
        Player player = event.getPlayer();
        boolean owner = player.getUniqueId().equals(shop.ownerId());
        boolean onSign = shop.isSign(block);
        boolean onChest = !onSign;
        ShopPricing.Quote quote = pricing.quoteFor(shop);

        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            if (player.isDead()) {
                player.sendMessage("死亡中は操作できません");
                return;
            }
            if (owner) {
                player.sendMessage(
                        "店 価格="
                                + pricing.format(quote)
                                + " ("
                                + quote.source()
                                + ") 商品="
                                + ItemNames.japanese(shop.template())
                                + " — /fugushop change|mode / remove");
                if (plugin != null) {
                    plugin.repaintSign(shop);
                    plugin.refreshPriceLabel(shop);
                }
                return;
            }
            purchases.tryTrade(player, shop);
            return;
        }

        // RIGHT_CLICK
        if (onSign) {
            event.setCancelled(true);
            if (!owner && event.getHand() == EquipmentSlot.HAND) {
                player.sendMessage(
                        "左クリックで取引: "
                                + ItemNames.japanese(shop.template())
                                + " @ "
                                + pricing.format(quote));
            }
            return;
        }
        if (onChest && !owner && !player.hasPermission("fugu.signshop.admin")) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                player.sendMessage(
                        "左クリックで取引: "
                                + ItemNames.japanese(shop.template())
                                + " @ "
                                + pricing.format(quote));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (store.byInventory(top).isEmpty()) {
            return;
        }
        Inventory clicked = event.getClickedInventory();
        boolean inTop = clicked != null && clicked.equals(top);
        ItemStack incoming = null;
        if (inTop) {
            incoming = event.getCursor();
            if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
                ItemStack hotbar = player.getInventory().getItem(event.getHotbarButton());
                if (ShopItemRules.rejectReason(hotbar) != null) {
                    incoming = hotbar;
                }
            } else if (event.getClick() == ClickType.SWAP_OFFHAND) {
                ItemStack off = player.getInventory().getItemInOffHand();
                if (ShopItemRules.rejectReason(off) != null) {
                    incoming = off;
                }
            }
        } else if (event.isShiftClick()) {
            incoming = event.getCurrentItem();
        }
        String reject = ShopItemRules.rejectReason(incoming);
        if (reject != null) {
            event.setCancelled(true);
            player.sendMessage(reject);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (store.byInventory(top).isEmpty()) {
            return;
        }
        String reject = ShopItemRules.rejectReason(event.getOldCursor());
        if (reject == null) {
            return;
        }
        int topSize = top.getSize();
        for (int slot : event.getRawSlots()) {
            if (slot < topSize) {
                event.setCancelled(true);
                player.sendMessage(reject);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClose(InventoryCloseEvent event) {
        store.byInventory(event.getInventory())
                .ifPresent(
                        shop -> {
                            if (plugin != null) {
                                plugin.repaintSign(shop);
                                plugin.notifier().refresh(shop);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (shouldCancelInventoryMove(event.getSource(), event.getDestination())) {
            event.setCancelled(true);
        }
    }

    boolean shouldCancelInventoryMove(Inventory source, Inventory destination) {
        return store.byInventory(source).isPresent()
                || store.byInventory(destination).isPresent();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        Material type = placed.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("fugu.signshop.admin")) {
            return;
        }
        for (BlockFace face : HORIZONTAL_FACES) {
            Block neighbor = placed.getRelative(face);
            Optional<ShopRecord> adjacentShop = store.byChestBlock(neighbor);
            if (adjacentShop.isPresent()
                    && !adjacentShop.get().ownerId().equals(player.getUniqueId())) {
                event.setCancelled(true);
                player.sendMessage("他人の店のチェストの隣にチェストは置けません");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        var shopOpt = store.byBlock(block);
        if (shopOpt.isPresent()) {
            ShopRecord shop = shopOpt.get();
            Player player = event.getPlayer();
            if (!player.getUniqueId().equals(shop.ownerId())
                    && !player.hasPermission("fugu.signshop.admin")) {
                event.setCancelled(true);
                player.sendMessage("店主以外は破壊できません");
                return;
            }
            if (store.readOnly()) {
                event.setCancelled(true);
                player.sendMessage("店データが読み取り専用のため破壊できません");
                return;
            }
            if (shop.isChest(block) || shop.isSign(block)) {
                if (plugin != null && !plugin.destroyShop(shop)) {
                    event.setCancelled(true);
                    player.sendMessage("店データを削除できませんでした");
                    return;
                }
                player.sendMessage("店を削除しました");
            }
            return;
        }
        Optional<ShopRecord> supported = findSupportedSignShop(block);
        if (supported.isPresent()) {
            ShopRecord shop = supported.get();
            Player player = event.getPlayer();
            if (!player.getUniqueId().equals(shop.ownerId())
                    && !player.hasPermission("fugu.signshop.admin")) {
                event.setCancelled(true);
                player.sendMessage("店主以外は破壊できません");
                return;
            }
            if (store.readOnly()) {
                event.setCancelled(true);
                player.sendMessage("店データが読み取り専用のため破壊できません");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedShopBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedShopBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            if (isProtectedShopBlock(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            if (isProtectedShopBlock(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (isProtectedShopBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    boolean isProtectedShopBlock(Block block) {
        if (block == null) {
            return false;
        }
        return store.byBlock(block).isPresent() || findSupportedSignShop(block).isPresent();
    }

    private Optional<ShopRecord> findSupportedSignShop(Block block) {
        if (block == null || block.getWorld() == null) {
            return Optional.empty();
        }
        String worldName = block.getWorld().getName();
        for (BlockFace face : HORIZONTAL_FACES) {
            Block adj = block.getRelative(face);
            Optional<ShopRecord> signShop =
                    store.bySign(worldName, adj.getX(), adj.getY(), adj.getZ());
            if (signShop.isPresent() && isWallSignAttachedTo(adj, block)) {
                return signShop;
            }
        }
        Block up = block.getRelative(BlockFace.UP);
        Optional<ShopRecord> standingSign =
                store.bySign(worldName, up.getX(), up.getY(), up.getZ());
        if (standingSign.isPresent() && !(up.getBlockData() instanceof WallSign)) {
            return standingSign;
        }
        return Optional.empty();
    }

    private static boolean isWallSignAttachedTo(Block signBlock, Block support) {
        if (!(signBlock.getBlockData() instanceof WallSign wall)) {
            return false;
        }
        Block attached = signBlock.getRelative(wall.getFacing().getOppositeFace());
        return attached.getX() == support.getX()
                && attached.getY() == support.getY()
                && attached.getZ() == support.getZ();
    }
}
