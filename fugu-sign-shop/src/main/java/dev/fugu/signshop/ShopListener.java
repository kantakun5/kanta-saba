package dev.fugu.signshop;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;

/** Chest + auto-sign interactions; floating ItemDisplay is visual only. */
public final class ShopListener implements Listener {
    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final ShopPurchaseService purchases;

    public ShopListener(
            SignShopPlugin plugin, ShopStore store, ShopPurchaseService purchases) {
        this.plugin = plugin;
        this.store = store;
        this.purchases = purchases;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        purchases.processPendingSettlementsFor(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldSave(WorldSaveEvent event) {
        purchases.onWorldSaved(event.getWorld().getName());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.LEFT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }

        var shopOpt = ShopChestLookup.findByBlock(store, block);
        if (shopOpt.isEmpty()) {
            return;
        }
        ShopRecord shop = shopOpt.get();
        Player player = event.getPlayer();
        boolean owner = player.getUniqueId().equals(shop.ownerId());
        boolean onSign = shop.isSign(block);
        boolean onChest = !onSign;
        ShopPricing.Quote quote = plugin.pricing().quoteFor(shop);

        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            if (owner) {
                player.sendMessage(
                        "店 価格="
                                + plugin.pricing().format(quote)
                                + " ("
                                + quote.source()
                                + ") 商品="
                                + ItemNames.japanese(shop.template())
                                + " — /fugushop change|mode / remove");
                plugin.repaintSign(shop);
                plugin.refreshPriceLabel(shop);
                return;
            }
            purchases.tryTrade(player, shop);
            return;
        }

        // RIGHT_CLICK
        if (onSign) {
            event.setCancelled(true);
            if (!owner) {
                player.sendMessage(
                        "左クリックで取引: "
                                + ItemNames.japanese(shop.template())
                                + " @ "
                                + plugin.pricing().format(quote));
            }
            return;
        }
        if (onChest && !owner && !player.hasPermission("fugu.signshop.admin")) {
            event.setCancelled(true);
            player.sendMessage(
                    "左クリックで取引: "
                            + ItemNames.japanese(shop.template())
                            + " @ "
                            + plugin.pricing().format(quote));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClose(InventoryCloseEvent event) {
        Inventory inv = event.getInventory();
        ShopChestLookup.findByInventory(store, inv)
                .ifPresent(
                        shop -> {
                            plugin.repaintSign(shop);
                            plugin.notifier().refresh(shop);
                        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (ShopChestLookup.findByInventory(store, event.getSource()).isPresent()
                || ShopChestLookup.findByInventory(store, event.getDestination()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChestPlace(BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        Material type = placed.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) {
            return;
        }
        Player player = event.getPlayer();
        for (BlockFace face : new BlockFace[] {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block adj = placed.getRelative(face);
            if (adj.getType() != type) {
                continue;
            }
            var shopOpt = ShopChestLookup.findByChestBlock(store, adj);
            if (shopOpt.isPresent()) {
                ShopRecord shop = shopOpt.get();
                if (!player.getUniqueId().equals(shop.ownerId())
                        && !player.hasPermission("fugu.signshop.admin")) {
                    event.setCancelled(true);
                    player.sendMessage("他人の店チェストの隣にチェストは置けません");
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        var shopOpt = ShopChestLookup.findByBlock(store, block);
        if (shopOpt.isEmpty()) {
            return;
        }
        ShopRecord shop = shopOpt.get();
        Player player = event.getPlayer();
        if (!player.getUniqueId().equals(shop.ownerId())
                && !player.hasPermission("fugu.signshop.admin")) {
            event.setCancelled(true);
            player.sendMessage("店主以外は破壊できません");
            return;
        }
        if (shop.isChest(block) || shop.isSign(block)) {
            plugin.destroyShop(shop);
            player.sendMessage("店を削除しました");
        }
    }
}
