package dev.fugu.signshop;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Chest + auto-sign interactions and protection; floating ItemDisplay is visual only. */
public final class ShopListener implements Listener {
    static final long CONFIRM_WINDOW_MS = 5_000L;
    private static final BlockFace[] HORIZONTAL_FACES = {
        BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST
    };

    private record ConfirmKey(UUID playerId, UUID shopId) {}

    private record PendingConfirm(
            long atMs,
            ShopMode mode,
            PricingMode pricingMode,
            long quotedMinor,
            ItemStack template) {}

    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final ShopPurchaseService purchases;
    private final ShopPricing pricing;
    private final LongSupplier clockMs;
    private final Map<ConfirmKey, PendingConfirm> pendingConfirmations = new ConcurrentHashMap<>();

    public ShopListener(
            SignShopPlugin plugin, ShopStore store, ShopPurchaseService purchases) {
        this(plugin, store, purchases, plugin == null ? null : plugin.pricing());
    }

    ShopListener(
            SignShopPlugin plugin,
            ShopStore store,
            ShopPurchaseService purchases,
            ShopPricing pricing) {
        this(plugin, store, purchases, pricing, System::currentTimeMillis);
    }

    ShopListener(
            SignShopPlugin plugin,
            ShopStore store,
            ShopPurchaseService purchases,
            ShopPricing pricing,
            LongSupplier clockMs) {
        this.plugin = plugin;
        this.store = store;
        this.purchases = purchases;
        this.pricing = pricing;
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (purchases != null) {
            purchases.deliverPending(event.getPlayer());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearConfirmationsForPlayer(event.getPlayer().getUniqueId());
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

        Player player = event.getPlayer();
        var shopOpt = store.byBlock(block);
        if (shopOpt.isEmpty()) {
            if (event.getAction() == Action.LEFT_CLICK_BLOCK
                    && player.isSneaking()
                    && plugin != null
                    && plugin.quickCreateGui() != null
                    && !player.isDead()
                    && player.hasPermission("fugu.signshop.use")
                    && ChestStock.isAllowedShopContainer(block.getState())) {
                ItemStack hand = player.getInventory().getItemInMainHand();
                if (shouldTriggerQuickCreate(hand)) {
                    event.setCancelled(true);
                    if (store.readOnly()) {
                        player.sendMessage("店データが読み取り専用のため作成できません");
                        return;
                    }
                    String reject = ShopItemRules.rejectReason(hand);
                    if (reject != null) {
                        player.sendMessage(reject);
                        return;
                    }
                    plugin.quickCreateGui().openCreate(player, block, hand);
                }
            }
            return;
        }
        ShopRecord shop = shopOpt.get();
        boolean owner = player.getUniqueId().equals(shop.ownerId());
        boolean onSign = shop.isSign(block);
        boolean onChest = !onSign;
        ShopPricing.Quote quote = pricing == null ? null : pricing.quoteFor(shop);

        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            if (player.isDead()) {
                player.sendMessage("死亡中は操作できません");
                return;
            }
            if (owner) {
                if (player.isSneaking() && plugin != null && plugin.quickCreateGui() != null) {
                    plugin.quickCreateGui().openManage(player, shop);
                    return;
                }
                String priceLabel = pricing != null && quote != null ? pricing.format(quote) : "";
                String sourceLabel = quote != null ? quote.source() : "";
                player.sendMessage(
                        "店 価格="
                                + priceLabel
                                + " ("
                                + sourceLabel
                                + ") 商品="
                                + ItemNames.japanese(shop.template())
                                + " — Shift+左クリックで管理GUI / /fugushop change|mode|remove");
                if (plugin != null) {
                    plugin.repaintSign(shop);
                    plugin.refreshPriceLabel(shop);
                }
                return;
            }
            if (handleCustomerLeftClick(player, shop, quote, clockMs.getAsLong())
                    && purchases != null) {
                purchases.tryTrade(player, shop);
            }
            return;
        }

        // RIGHT_CLICK
        if (onSign) {
            event.setCancelled(true);
            if (!owner && event.getHand() == EquipmentSlot.HAND) {
                sendInspectionMessage(player, shop, quote);
            }
            return;
        }
        if (onChest && !owner && !player.hasPermission("fugu.signshop.admin")) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                sendInspectionMessage(player, shop, quote);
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
                            ShopVisuals.stockIfLoaded(shop)
                                    .ifPresent(
                                            qty -> store.updateCachedStock(shop.shopId(), qty, true));
                            if (plugin != null) {
                                plugin.repaintSign(shop);
                                plugin.notifier().refresh(shop);
                            }
                        });
    }

    /**
     * Quick-create triggers on Shift+Left-Click of an unregistered chest/barrel while holding a
     * sellable item, skipping plain unenchanted/unnamed axes so players can still break chests
     * normally while sneaking.
     */
    static boolean shouldTriggerQuickCreate(ItemStack hand) {
        if (hand == null || ItemNames.isAir(hand.getType())) {
            return false;
        }
        return !isPlainBreakingAxe(hand);
    }

    static boolean isPlainBreakingAxe(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        Material type = stack.getType();
        boolean isAxe =
                type == Material.WOODEN_AXE
                        || type == Material.STONE_AXE
                        || type == Material.IRON_AXE
                        || type == Material.GOLDEN_AXE
                        || type == Material.DIAMOND_AXE
                        || type == Material.NETHERITE_AXE;
        if (!isAxe) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        var meta = stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        return !meta.hasEnchants() && !meta.hasDisplayName() && !meta.hasLore();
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

    boolean handleCustomerLeftClick(
            Player player, ShopRecord shop, ShopPricing.Quote quote, long nowMs) {
        pruneExpiredConfirmations(nowMs);
        ItemStack currentTemplate = shop.template();
        ConfirmKey key = new ConfirmKey(player.getUniqueId(), shop.shopId());
        PendingConfirm prev = pendingConfirmations.remove(key);
        boolean withinWindow =
                prev != null
                        && nowMs - prev.atMs() >= 0L
                        && nowMs - prev.atMs() <= CONFIRM_WINDOW_MS;
        if (!ItemNames.isHighRisk(currentTemplate)) {
            if (withinWindow) {
                player.sendMessage(
                        Component.text("店の内容または価格が変更されたため、再度確認してください", NamedTextColor.RED));
                return false;
            }
            return true;
        }
        PricingMode currentPricingMode = quote != null ? quote.mode() : shop.pricingMode();
        long currentQuotedMinor = quote != null ? quote.amountMinor() : shop.unitPriceMinor();
        boolean sameTerms =
                prev != null
                        && prev.mode() == shop.mode()
                        && prev.pricingMode() == currentPricingMode
                        && prev.quotedMinor() == currentQuotedMinor
                        && ChestStock.matches(currentTemplate, prev.template())
                        && Objects.equals(currentTemplate, prev.template());
        if (withinWindow && sameTerms) {
            return true;
        }
        if (withinWindow) {
            player.sendMessage(
                    Component.text("店の内容または価格が変更されたため、再度確認してください", NamedTextColor.RED));
        }
        pendingConfirmations.put(
                key,
                new PendingConfirm(
                        nowMs,
                        shop.mode(),
                        currentPricingMode,
                        currentQuotedMinor,
                        currentTemplate));
        String priceText = pricing != null && quote != null ? pricing.format(quote) : "";
        String tag = shop.mode() == ShopMode.BUY ? "[売却確認] " : "[購入確認] ";
        String actionPrompt =
                shop.mode() == ShopMode.BUY
                        ? " — 5秒以内にもう一度左クリックで売却確定"
                        : " — 5秒以内にもう一度左クリックで購入確定";
        player.sendMessage(
                Component.text(tag, NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(ItemNames.itemPreviewComponent(currentTemplate))
                        .append(Component.text(" @ " + priceText, NamedTextColor.WHITE))
                        .append(Component.text(actionPrompt, NamedTextColor.YELLOW)));
        for (Component detail : ItemNames.itemDetailLines(currentTemplate)) {
            player.sendMessage(detail);
        }
        return false;
    }

    void sendInspectionMessage(Player player, ShopRecord shop, ShopPricing.Quote quote) {
        String priceText = pricing != null && quote != null ? pricing.format(quote) : "";
        Component header =
                Component.text("[" + shop.mode().label() + "] ", shop.mode().color())
                        .append(ItemNames.itemPreviewComponent(shop.template()))
                        .append(Component.text(" @ " + priceText, NamedTextColor.WHITE))
                        .append(Component.text(" | 左クリックで取引", NamedTextColor.GRAY));
        if (ItemNames.isHighRisk(shop.template())) {
            header = header.append(Component.text("（要2クリック確認）", NamedTextColor.YELLOW));
        }
        player.sendMessage(header);
        if (ItemNames.isHighRisk(shop.template())) {
            for (Component detail : ItemNames.itemDetailLines(shop.template())) {
                player.sendMessage(detail);
            }
        }
    }

    void clearConfirmationsForPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        pendingConfirmations.keySet().removeIf(k -> playerId.equals(k.playerId()));
    }

    void pruneExpiredConfirmations(long nowMs) {
        pendingConfirmations.entrySet()
                .removeIf(
                        e ->
                                nowMs - e.getValue().atMs() < 0L
                                        || nowMs - e.getValue().atMs() > CONFIRM_WINDOW_MS);
    }

    int pendingConfirmationCountForTest() {
        return pendingConfirmations.size();
    }

    boolean hasPendingConfirmationForTest(UUID playerId, UUID shopId) {
        return pendingConfirmations.containsKey(new ConfirmKey(playerId, shopId));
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
