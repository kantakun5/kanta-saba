package dev.fugu.lounge;

import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.blackjack.BlackjackManager;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.chinchiro.ChinchiroManager;
import dev.fugu.lounge.cointoss.CoinTossManager;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.darts.DartSession;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.lifegame.LifeGameCompanionBridge;
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.lifegame.LifeGameTableVisuals;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import dev.fugu.lounge.roulette.RouletteCompanionBridge;
import dev.fugu.lounge.roulette.RouletteManager;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import dev.fugu.api.pack.UnifiedResourcePackService;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Fail-closed block and entity protection, placement, pickup, and active-game input routing.
 */
public final class LoungeProtectionListener implements Listener {
    private final JavaPlugin plugin;
    private final LoungeInstallationManager installationManager;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final CardGameManager cardGameManager;
    private final RouletteManager rouletteManager;
    private final BlackjackManager blackjackManager;
    private final LoungeMenuGui menuGui;
    private final LoungeCompanionBridge companionBridge;
    private volatile RouletteCompanionBridge rouletteCompanionBridge;
    private volatile LifeGameManager lifeGameManager;
    private volatile LifeGameCompanionBridge lifeGameCompanionBridge;
    private volatile CoinTossManager coinTossManager;
    private volatile ChinchiroManager chinchiroManager;
    private volatile WagerEscrowCoordinator escrow;
    private final LoungeResourcePackService resourcePackService;

    public LoungeProtectionListener(
            JavaPlugin plugin,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
            LoungeResourcePackService resourcePackService) {
        this(plugin, installationManager, billiardManager, dartManager, cardGameManager, null, menuGui, companionBridge, resourcePackService);
    }

    public LoungeProtectionListener(
            JavaPlugin plugin,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
            LoungeResourcePackService resourcePackService) {
        this(plugin, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, null, menuGui, companionBridge, resourcePackService);
    }

    public LoungeProtectionListener(
            JavaPlugin plugin,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            BlackjackManager blackjackManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
            LoungeResourcePackService resourcePackService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.cardGameManager = Objects.requireNonNull(cardGameManager, "cardGameManager");
        this.rouletteManager = rouletteManager;
        this.blackjackManager = blackjackManager;
        this.menuGui = Objects.requireNonNull(menuGui, "menuGui");
        this.companionBridge = Objects.requireNonNull(companionBridge, "companionBridge");
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
    }

    public void setRouletteCompanionBridge(RouletteCompanionBridge rouletteCompanionBridge) {
        this.rouletteCompanionBridge = rouletteCompanionBridge;
    }

    public void setLifeGameManager(LifeGameManager lifeGameManager) {
        this.lifeGameManager = lifeGameManager;
    }

    public void setLifeGameCompanionBridge(LifeGameCompanionBridge lifeGameCompanionBridge) {
        this.lifeGameCompanionBridge = lifeGameCompanionBridge;
    }

    public void setCoinTossManager(CoinTossManager coinTossManager) {
        this.coinTossManager = coinTossManager;
    }

    public void setChinchiroManager(ChinchiroManager chinchiroManager) {
        this.chinchiroManager = chinchiroManager;
    }

    public void setEscrow(WagerEscrowCoordinator escrow) {
        this.escrow = escrow;
    }

    // ---- Fail-Closed Block Protection ----

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (installationManager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
            LoungeTexts.sendWarn(event.getPlayer(), "ラウンジ家具が設置されたブロックは破壊できません (先に家具を Shift+左クリック で回収してください)。");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (LoungeItems.parsePlaceableType(event.getItemInHand()).isPresent()) {
            event.setCancelled(true);
            return;
        }
        if (installationManager.isProtectedBlock(event.getBlockPlaced())) {
            event.setCancelled(true);
            LoungeTexts.sendWarn(event.getPlayer(), "ラウンジ家具の空間にはブロックを設置できません。");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
        for (BlockState state : event.getReplacedBlockStates()) {
            if (installationManager.isProtectedBlock(state.getBlock())) {
                event.setCancelled(true);
                LoungeTexts.sendWarn(event.getPlayer(), "ラウンジ家具の空間にはブロックを設置できません。");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (installationManager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        if (installationManager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        if (installationManager.isProtectedBlock(event.getToBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        if (installationManager.isProtectedBlock(event.getBlock().getRelative(dir))
                || touchesProtected(event.getBlocks(), dir)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (touchesProtected(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(installationManager::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(installationManager::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (installationManager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Block target = event.getBlock();
        Block adjacent = event.getBlockClicked().getRelative(event.getBlockFace());
        if (installationManager.isProtectedBlock(target) || installationManager.isProtectedBlock(adjacent)) {
            event.setCancelled(true);
            LoungeTexts.sendWarn(event.getPlayer(), "ラウンジ家具の空間には液体を流せません。");
        }
    }

    private boolean touchesProtected(List<Block> blocks, BlockFace dir) {
        for (Block b : blocks) {
            if (installationManager.isProtectedBlock(b)
                    || installationManager.isProtectedBlock(b.getRelative(dir))) {
                return true;
            }
        }
        return false;
    }

    // ---- Furniture Item Consumption Protection ([G8-M43-03]) ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (shouldBlockCraft(
                containsLoungeItem(event.getInventory().getMatrix()),
                LoungeItems.isLoungeItem(event.getInventory().getResult()))) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCraftItem(CraftItemEvent event) {
        if (shouldBlockCraft(
                containsLoungeItem(event.getInventory().getMatrix()),
                LoungeItems.isLoungeItem(event.getInventory().getResult()))) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.getBlock().getState() instanceof org.bukkit.block.Crafter crafter
                && containsLoungeItem(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFurnaceBurn(FurnaceBurnEvent event) {
        if (shouldBlockFurnaceBurn(LoungeItems.isLoungeItem(event.getFuel()))) {
            event.setCancelled(true);
            event.setBurnTime(0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        boolean topIsFurnace = event.getView().getTopInventory() instanceof FurnaceInventory;
        if (!topIsFurnace) {
            return;
        }
        int topSize = event.getView().getTopInventory().getSize();
        boolean rawSlotInTop = event.getRawSlot() >= 0 && event.getRawSlot() < topSize;
        boolean hotbarSwapIsLounge = false;
        boolean offHandSwapIsLounge = false;
        if (event.getWhoClicked() instanceof Player player) {
            if (event.getClick() == org.bukkit.event.inventory.ClickType.NUMBER_KEY
                    && event.getHotbarButton() >= 0) {
                hotbarSwapIsLounge = LoungeItems.isLoungeItem(player.getInventory().getItem(event.getHotbarButton()));
            }
            if (event.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND) {
                offHandSwapIsLounge = LoungeItems.isLoungeItem(player.getInventory().getItemInOffHand());
            }
        }
        if (shouldBlockFurnaceClick(
                true,
                rawSlotInTop,
                event.isShiftClick(),
                LoungeItems.isLoungeItem(event.getCurrentItem()),
                LoungeItems.isLoungeItem(event.getCursor()),
                hotbarSwapIsLounge,
                offHandSwapIsLounge)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        boolean topIsFurnace = event.getView().getTopInventory() instanceof FurnaceInventory;
        if (!topIsFurnace) {
            return;
        }
        int topSize = event.getView().getTopInventory().getSize();
        boolean touchesTop = event.getRawSlots().stream().anyMatch(slot -> slot >= 0 && slot < topSize);
        if (shouldBlockFurnaceDrag(true, touchesTop, LoungeItems.isLoungeItem(event.getOldCursor()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        // Furniture items must never be auto-moved (hopper -> furnace fuel is the classic loss path).
        if (shouldBlockInventoryMove(LoungeItems.isLoungeItem(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    public static boolean containsLoungeItem(ItemStack[] items) {
        if (items == null) {
            return false;
        }
        for (ItemStack item : items) {
            if (LoungeItems.isLoungeItem(item)) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldBlockCraft(boolean matrixHasLoungeItem, boolean resultIsLoungeItem) {
        return matrixHasLoungeItem || resultIsLoungeItem;
    }

    public static boolean shouldBlockFurnaceBurn(boolean fuelIsLoungeItem) {
        return fuelIsLoungeItem;
    }

    /**
     * Blocks placing a furniture item into any furnace slot (fuel or smelting) and shift-moving
     * one from the player inventory into a furnace. Picking an already-present furniture item
     * back out of a furnace is allowed as a rescue path; {@link FurnaceBurnEvent} still prevents
     * it from burning while present.
     */
    public static boolean shouldBlockFurnaceClick(
            boolean topIsFurnace,
            boolean rawSlotInTop,
            boolean shiftClick,
            boolean currentItemIsLounge,
            boolean cursorIsLounge,
            boolean hotbarSwapIsLounge,
            boolean offHandSwapIsLounge) {
        if (!topIsFurnace) {
            return false;
        }
        if ((cursorIsLounge || hotbarSwapIsLounge || offHandSwapIsLounge) && rawSlotInTop) {
            return true;
        }
        return currentItemIsLounge && shiftClick && !rawSlotInTop;
    }

    public static boolean shouldBlockFurnaceDrag(boolean topIsFurnace, boolean touchesTopSlot, boolean cursorIsLounge) {
        return topIsFurnace && touchesTopSlot && cursorIsLounge;
    }

    public static boolean shouldBlockInventoryMove(boolean itemIsLoungeItem) {
        return itemIsLoungeItem;
    }

    public static boolean shouldBlockOffHandInteract(EquipmentSlot hand, boolean itemIsLoungeItem) {
        return hand == EquipmentSlot.OFF_HAND && itemIsLoungeItem;
    }

    // ---- Entity Protection & Interaction ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamage(EntityDamageEvent event) {
        if (LoungeInstallationManager.isLoungeTaggedEntity(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Entity target = event.getEntity();
        if (!LoungeInstallationManager.isLoungeTaggedEntity(target)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        String installId = LoungeInstallationManager.entityInstallId(target);
        InstallationRecord rec = resolveOrPurgeOrphan(target, installId);
        if (rec == null) {
            return;
        }
        if (player.isSneaking()) {
            boolean admin = player.hasPermission("fugu.lounge.admin");
            if (installationManager.pickup(player, installId, admin)) {
                companionBridge.sendCloseSnapshot(player, installId);
                if (rouletteCompanionBridge != null && rec.type() == LoungeType.ROULETTE_TABLE) {
                    rouletteCompanionBridge.sendCloseSnapshot(player, installId);
                }
                if (lifeGameCompanionBridge != null && rec.type() == LoungeType.LIFE_GAME_TABLE) {
                    lifeGameCompanionBridge.sendCloseSnapshot(player, installId);
                }
            }
            return;
        }
        switch (rec.type()) {
            case BILLIARDS -> billiardManager.handleInteractEntity(player, installId, true);
            case DARTS -> dartManager.handleInteractEntity(player, installId, true);
            case CARD_TABLE, POKER_TABLE -> cardGameManager.handleInteractEntity(player, installId, true);
            case ROULETTE_TABLE -> {
                if (rouletteManager != null) {
                    rouletteManager.handleWorldInteract(player, rec, true);
                } else {
                    LoungeTexts.sendInfo(player, "右クリックでルーレットメニューを開きます (回収は Shift+左クリック)。");
                }
            }
            case BLACKJACK_TABLE -> {
                if (blackjackManager != null) {
                    blackjackManager.handleWorldInteract(player, rec, false);
                }
            }
            case LIFE_GAME_TABLE -> {
                if (lifeGameCompanionBridge != null && lifeGameCompanionBridge.openForPlayer(player, rec)) {
                    return;
                }
                LoungeTexts.sendInfo(player, "右クリックでフグ人生ゲームを開きます (回収は Shift+左クリック / 設定は Shift+右クリック)。");
            }
        }
    }

    /**
     * B-243a QoL input claim with caller-side {@link LinkageError} isolation ({@code softdepend}
     * on FuguCore): records the consumed furniture entity interact and never breaks lounge
     * handling when the claim service is unavailable.
     */
    private void claimFurnitureEntityInteract(PlayerInteractEntityEvent event, Entity target) {
        try {
            if (target == null || event.getPlayer() == null) {
                return;
            }
            HandKind hand =
                    event.getHand() == EquipmentSlot.OFF_HAND ? HandKind.OFF_HAND : HandKind.MAIN_HAND;
            InteractInputClaimService.shared()
                    .claimEntityInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            hand,
                            target.getUniqueId(),
                            "FuguLounge");
        } catch (LinkageError | RuntimeException ignored) {
            // QoL claim service unavailable; lounge behaviour is unchanged.
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        Entity target = event.getRightClicked();
        if (!LoungeInstallationManager.isLoungeTaggedEntity(target)) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        String installId = LoungeInstallationManager.entityInstallId(target);
        InstallationRecord rec = resolveOrPurgeOrphan(target, installId);
        if (rec == null) {
            return;
        }
        // B-243a: furniture entity right-click established -> record the consumed input.
        claimFurnitureEntityInteract(event, target);
        Player player = event.getPlayer();
        if (rec.type() == LoungeType.BILLIARDS) {
            BilliardSession session = billiardManager.sessionForInstall(installId).orElse(null);
            if (session != null && session.state() != BilliardSession.State.LOBBY) {
                billiardManager.handleInteractEntity(player, installId, false);
                return;
            }
            if (companionBridge.shouldUseCompanionUi(player) && companionBridge.openForPlayer(player, rec)) {
                return;
            }
            if (!billiardManager.handleInteractEntity(player, installId, false)) {
                menuGui.openForInstallation(player, rec);
            }
            return;
        }
        if (rec.type() == LoungeType.DARTS) {
            DartSession session = dartManager.sessionForInstall(installId).orElse(null);
            if (session != null && session.state() != DartSession.State.LOBBY) {
                dartManager.handleInteractEntity(player, installId, false);
                return;
            }
            if (companionBridge.shouldUseCompanionUi(player) && companionBridge.openForPlayer(player, rec)) {
                return;
            }
            if (!dartManager.handleInteractEntity(player, installId, false)) {
                menuGui.openForInstallation(player, rec);
            }
            return;
        }
        if (rec.type() == LoungeType.ROULETTE_TABLE) {
            if (!player.isSneaking() && rouletteManager != null) {
                rouletteManager.handleWorldInteract(player, rec, false);
                return;
            }
            menuGui.openForInstallation(player, rec);
            return;
        }
        if (rec.type() == LoungeType.BLACKJACK_TABLE) {
            if (player.isSneaking() || blackjackManager == null) {
                menuGui.openForInstallation(player, rec);
                return;
            }
            blackjackManager.handleWorldInteract(player, rec, true);
            return;
        }
        if (rec.type() == LoungeType.LIFE_GAME_TABLE) {
            String zone = LifeGameTableVisuals.readZone(target);
            if (player.isSneaking() || LifeGameTableVisuals.ZONE_SETTINGS.equals(zone)) {
                menuGui.openForInstallation(player, rec);
                return;
            }
            if (LifeGameTableVisuals.ZONE_SPINNER.equals(zone) && lifeGameManager != null) {
                LifeGameManager.ActionResult res = lifeGameManager.handleSpinnerInteract(player, rec);
                if (!res.ok()) {
                    LoungeTexts.sendWarn(player, res.messageJp());
                    return;
                }
                if ("SPINNING".equals(res.eventKind())) {
                    LoungeTexts.sendSuccess(player, res.messageJp());
                    return;
                }
                if ("JOINED_OPEN_UI".equals(res.eventKind())) {
                    LoungeTexts.sendSuccess(player, res.messageJp());
                }
                if (lifeGameCompanionBridge != null && lifeGameCompanionBridge.openForPlayer(player, rec)) {
                    return;
                }
                if (!"JOINED_OPEN_UI".equals(res.eventKind())) {
                    LoungeTexts.sendInfo(player, "操作: /lounge lifegame <join|ready|start|spin|branch|option|status> (設定は Shift+右クリック)");
                    menuGui.openForInstallation(player, rec);
                }
                return;
            }
            if (lifeGameCompanionBridge != null && lifeGameCompanionBridge.openForPlayer(player, rec)) {
                return;
            }
            LoungeTexts.sendInfo(player, "3D フグ人生ゲーム: /lounge lifegame <join|ready|start|spin|status> で操作できます。");
            menuGui.openForInstallation(player, rec);
            return;
        }
        if (companionBridge.shouldUseCompanionUi(player) && companionBridge.openForPlayer(player, rec)) {
            return;
        }
        if (!cardGameManager.handleInteractEntity(player, installId, false)) {
            menuGui.openForInstallation(player, rec);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() == EquipmentSlot.OFF_HAND) {
            // Furniture items must never be placed from the off hand (vanilla sneak-place path).
            if (shouldBlockOffHandInteract(event.getHand(), LoungeItems.isLoungeItem(event.getItem()))) {
                event.setCancelled(true);
                event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
                LoungeTexts.sendWarn(event.getPlayer(), "家具アイテムはメインハンドで設置してください（サブハンドからは設置できません）。");
            }
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        Action action = event.getAction();

        Optional<LoungeType> placeType = LoungeItems.parsePlaceableType(event.getItem());
        if (placeType.isPresent()) {
            if (action == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
                event.setCancelled(true);
                installationManager.place(
                        player, placeType.get(), event.getClickedBlock(), event.getBlockFace(), event.getHand());
                return;
            }
            if (action == Action.RIGHT_CLICK_AIR) {
                event.setCancelled(true);
            }
        }

        boolean isLeft = action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK;
        boolean isRight = action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK;
        if (!isLeft && !isRight) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (billiardManager.isPlayerInMatch(playerId)) {
            if (billiardManager.handlePlayerClick(player, isLeft)) {
                event.setCancelled(true);
            }
            return;
        }
        if (dartManager.isPlayerInMatch(playerId)) {
            if (dartManager.handlePlayerClick(player, isLeft)) {
                event.setCancelled(true);
            }
        }
    }

    // ---- Player & Chunk / World Lifecycle ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        installationManager.handlePlayerJoin(player);
        WagerEscrowCoordinator escrowRef = escrow;
        if (escrowRef != null) {
            escrowRef.recoverPlayerOnJoin(player.getUniqueId(), System.currentTimeMillis());
        }
        billiardManager.handlePlayerJoin(player);
        dartManager.handlePlayerJoin(player);
        cardGameManager.handlePlayerJoin(player);
        if (rouletteManager != null) {
            rouletteManager.handlePlayerJoin(player);
        }
        if (blackjackManager != null) {
            blackjackManager.handlePlayerJoin(player);
        }
        if (lifeGameManager != null) {
            lifeGameManager.handlePlayerJoin(player);
        }
        companionBridge.handlePlayerJoin(player);
        UnifiedResourcePackService unified = null;
        try { unified = Bukkit.getServicesManager().load(UnifiedResourcePackService.class); } catch (Throwable ignored) {}
        if (unified == null || !unified.isActive()) {
            resourcePackService.sendTo(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        billiardManager.handlePlayerQuit(playerId);
        dartManager.handlePlayerQuit(playerId);
        cardGameManager.handlePlayerQuit(playerId);
        if (rouletteManager != null) {
            rouletteManager.handlePlayerQuit(playerId);
        }
        if (blackjackManager != null) {
            blackjackManager.handlePlayerQuit(playerId);
        }
        if (lifeGameManager != null) {
            lifeGameManager.handlePlayerQuit(playerId, System.currentTimeMillis());
        }
        if (coinTossManager != null) {
            coinTossManager.handlePlayerQuit(playerId);
        }
        if (chinchiroManager != null) {
            chinchiroManager.onPlayerQuit(playerId);
        }
        installationManager.handlePlayerQuit(playerId);
        menuGui.handlePlayerQuit(playerId);
        companionBridge.handlePlayerQuit(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        installationManager.onEntitiesLoad(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        installationManager.onWorldLoad(event);
    }

    private InstallationRecord resolveOrPurgeOrphan(Entity target, String installId) {
        if (installId != null) {
            Optional<InstallationRecord> found = installationManager.get(installId);
            if (found.isPresent()) {
                return found.get();
            }
        }
        if (installationManager.isDbLoadedSuccessfully()) {
            target.remove();
        }
        return null;
    }
}
