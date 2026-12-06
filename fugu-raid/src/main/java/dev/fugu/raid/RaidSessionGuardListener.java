package dev.fugu.raid;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;

/**
 * Enforces v2 P4 isolation across every item exit, container/GUI/entity path, strict allowlist
 * commands, FuguBags lock-leak-free denial, self-drop protection, and instant extract cancellation.
 */
public final class RaidSessionGuardListener implements Listener {
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidRunService runService;

    public RaidSessionGuardListener(
            RaidConfig config, RaidWorldService worldService, RaidRunService runService) {
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!isGuarded(player)) {
            return;
        }
        if (RaidCommandGuard.shouldBlock(
                event.getMessage(),
                true,
                player.isOp(),
                config.blockCommandsForOp(),
                config.allowedCommands())) {
            event.setCancelled(true);
            player.sendMessage("§cレイド中はそのコマンドを使用できません。");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        boolean inRaidBlock =
                event.getClickedBlock() != null
                        && worldService.isRaidWorld(event.getClickedBlock().getWorld());
        boolean guarded = isGuarded(player);
        if (!inRaidBlock && !guarded) {
            return;
        }
        Action action = event.getAction();
        if (event.getClickedBlock() != null
                && (action == Action.RIGHT_CLICK_BLOCK || action == Action.PHYSICAL)) {
            Material blockType = event.getClickedBlock().getType();
            if (isBlockedInteractiveProp(blockType)) {
                event.setUseInteractedBlock(Event.Result.DENY);
                event.setUseItemInHand(Event.Result.DENY);
                event.setCancelled(true);
                if (action == Action.RIGHT_CLICK_BLOCK
                        && event.getHand() != EquipmentSlot.OFF_HAND) {
                    player.sendMessage("§cレイド中は装飾ブロック・外部ストレージを使用できません。");
                }
                return;
            }
            if (inRaidBlock && blockType == Material.CHEST && activeRunIdOrNull() == null) {
                event.setUseInteractedBlock(Event.Result.DENY);
                event.setUseItemInHand(Event.Result.DENY);
                event.setCancelled(true);
                if (action == Action.RIGHT_CLICK_BLOCK
                        && event.getHand() != EquipmentSlot.OFF_HAND) {
                    player.sendMessage("§c非稼働・テスト時はレイド内のチェストを開けません（/raid start で開始してください）。");
                }
                return;
            }
        }
        if (guarded && (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)) {
            if (RaidBagSoftDep.isBag(event.getItem())) {
                event.setCancelled(true);
                player.sendMessage("§cレイド中はバッグを使用できません。");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory top = event.getInventory();
        if (RaidBagSoftDep.isBagGui(top)) {
            if (isGuarded(player)) {
                event.setCancelled(true);
                try {
                    player.sendMessage("§cレイド中はバッグを開けません。");
                } finally {
                    RaidBagSoftDep.unlockPlayerCarriedBags(player);
                }
            }
            return;
        }
        if (event.isCancelled()) {
            return;
        }
        if (activeRunIdOrNull() == null
                && !isPlayerSelfTop(top)
                && (isRaidInventory(top) || isRaidChestInventory(top))) {
            event.setCancelled(true);
            player.sendMessage("§c非稼働・テスト時はレイド内のチェストを開けません（/raid start で開始してください）。");
            return;
        }
        if (!isGuarded(player)) {
            return;
        }
        if (!isAllowedTopInventory(top)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド中は外部ストレージ・加工GUIを開けません。");
            return;
        }
        if (isTaggingActive(player) && isRaidChestInventory(top)) {
            tagInventoryContents(top, runService.activeRunId());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (activeRunIdOrNull() == null
                && !isPlayerSelfTop(top)
                && (isRaidInventory(top) || isRaidChestInventory(top))) {
            event.setCancelled(true);
            player.sendMessage("§c非稼働・テスト時はレイド内のチェストを操作できません。");
            return;
        }
        if (!isGuarded(player)) {
            return;
        }
        if (RaidBagSoftDep.isBagGui(top)) {
            event.setCancelled(true);
            RaidBagSoftDep.unlockPlayerCarriedBags(player);
            return;
        }
        if (event.getClick() == ClickType.CREATIVE) {
            event.setCancelled(true);
            player.sendMessage("§cレイド中はクリエイティブ操作を使用できません。");
            return;
        }
        if (event.getClick() == ClickType.RIGHT && RaidBagSoftDep.isBag(event.getCurrentItem())) {
            event.setCancelled(true);
            player.sendMessage("§cレイド中はバッグを使用できません。");
            return;
        }
        if (isRaidPeddlerInventory(top)) {
            event.setCancelled(true);
            return;
        }
        if (!isAllowedTopInventory(top)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド中は外部GUIを使用できません。");
            return;
        }

        boolean raidChestTop = isRaidChestInventory(top);
        if (isTaggingActive(player) && raidChestTop) {
            tagInventoryContents(top, runService.activeRunId());
        }

        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        ItemStack hotbar =
                event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0
                        ? player.getInventory().getItem(event.getHotbarButton())
                        : null;
        ItemStack offhand =
                event.getClick() == ClickType.SWAP_OFFHAND
                        ? player.getInventory().getItemInOffHand()
                        : null;

        if (hasLootAndContainerConflict(current, cursor, hotbar, offhand)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド戦利品はバッグやコンテナに収納できません。");
            return;
        }

        if ((event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP)
                && RaidLootTag.isRaidLoot(current)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド戦利品はドロップできません。");
            return;
        }
        if (event.getRawSlot() == -999 && RaidLootTag.isRaidLoot(cursor)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド戦利品はドロップできません。");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (activeRunIdOrNull() == null
                && !isPlayerSelfTop(top)
                && (isRaidInventory(top) || isRaidChestInventory(top))) {
            event.setCancelled(true);
            return;
        }
        if (!isGuarded(player)) {
            return;
        }
        if (RaidBagSoftDep.isBagGui(top)) {
            event.setCancelled(true);
            RaidBagSoftDep.unlockPlayerCarriedBags(player);
            return;
        }
        if (isRaidPeddlerInventory(top)) {
            event.setCancelled(true);
            return;
        }
        if (!isAllowedTopInventory(top)) {
            event.setCancelled(true);
            return;
        }
        if (isTaggingActive(player) && isRaidChestInventory(top)) {
            tagInventoryContents(top, runService.activeRunId());
        }
        boolean anyLoot = RaidLootTag.isRaidLoot(event.getOldCursor());
        if (!anyLoot) {
            for (ItemStack created : event.getNewItems().values()) {
                if (RaidLootTag.isRaidLoot(created)) {
                    anyLoot = true;
                    break;
                }
            }
        }
        if (anyLoot && !isPlayerSelfTop(top) && !isRaidChestInventory(top)) {
            event.setCancelled(true);
            return;
        }
        if (anyLoot) {
            for (int rawSlot : event.getRawSlots()) {
                ItemStack existing = event.getView().getItem(rawSlot);
                if (isRestrictedContainer(existing)) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (isRaidInventory(event.getSource()) || isRaidInventory(event.getDestination())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryPickupItem(InventoryPickupItemEvent event) {
        if (worldService.isRaidWorld(event.getItem().getWorld())
                || isRaidInventory(event.getInventory())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityInteract(EntityInteractEvent event) {
        if (event.getEntity() instanceof Player) {
            return;
        }
        if (event.getBlock() != null && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (event.getBlock() != null && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCraftItem(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !isGuarded(player)) {
            return;
        }
        if (containsRaidLoot(event.getInventory().getMatrix())) {
            event.setCancelled(true);
            player.sendMessage("§cレイド戦利品はクラフトに使用できません。");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (event.getView().getPlayer() instanceof Player player
                && isGuarded(player)
                && containsRaidLoot(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (event.getView().getPlayer() instanceof Player player
                && isGuarded(player)
                && containsRaidLoot(event.getInventory().getContents())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        if (event.getView().getPlayer() instanceof Player player
                && isGuarded(player)
                && containsRaidLoot(event.getInventory().getContents())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        if (event.getView().getPlayer() instanceof Player player
                && isGuarded(player)
                && containsRaidLoot(event.getInventory().getContents())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockBreak(BlockBreakEvent event) {
        if (runService.isBusy() && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (runService.isBusy() && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        Entity target = event.getRightClicked();
        if (!worldService.isRaidWorld(target.getWorld()) || !isGuarded(event.getPlayer())) {
            return;
        }
        if (RaidEncounterService.isOwnedPeddler(target)) {
            return;
        }
        if (target instanceof ItemFrame
                || target instanceof ArmorStand
                || target instanceof InventoryHolder) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cレイド中はエンティティ格納を使用できません。");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (worldService.isRaidWorld(event.getRightClicked().getWorld())
                && isGuarded(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        Item itemEntity = event.getItemDrop();
        ItemStack dropped = itemEntity.getItemStack();
        // Unsettled raid_loot must never be dropped even outside the raid world.
        if (RaidLootTag.isRaidLoot(dropped)) {
            event.setCancelled(true);
            player.sendMessage("§cレイド戦利品はドロップできません。");
            return;
        }
        if (!worldService.isInRaid(player)) {
            return;
        }
        String runId = activeRunIdOrNull();
        if (runId == null) {
            event.setCancelled(true);
            return;
        }
        RaidLootTag.markSelfDrop(itemEntity, player.getUniqueId(), runId);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onItemSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (!worldService.isRaidWorld(item.getWorld())) {
            return;
        }
        String runId = activeRunIdOrNull();
        if (runId == null) {
            // Non-active (/raid test, IDLE, post-run): never create orphan tags and cancel all
            // non-self_drop ground item spawns so zero untagged vanilla loot can leak (P0-06).
            if (!RaidLootTag.isSelfDrop(item)) {
                event.setCancelled(true);
            }
            return;
        }
        if (RaidLootTag.hasCurrentRunSelfDrop(item, runId)) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (RaidLootTag.markActiveRun(stack, runId)) {
            item.setItemStack(stack);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockDropItem(BlockDropItemEvent event) {
        if (!worldService.isRaidWorld(event.getBlock().getWorld())) {
            return;
        }
        String runId = activeRunIdOrNull();
        if (runId == null) {
            event.setCancelled(true);
            return;
        }
        for (Item item : event.getItems()) {
            if (RaidLootTag.hasCurrentRunSelfDrop(item, runId)) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (RaidLootTag.markActiveRun(stack, runId)) {
                item.setItemStack(stack);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        Item itemEntity = event.getItem();
        if (!worldService.isRaidWorld(itemEntity.getWorld())) {
            // Defense in depth: unsettled raid_loot outside the raid world can never be picked up.
            if (RaidLootTag.isRaidLoot(itemEntity.getItemStack())) {
                event.setCancelled(true);
            }
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        String runId = activeRunIdOrNull();
        ItemStack stack = itemEntity.getItemStack();
        if (runId == null) {
            // Non-active (/raid test, building, post-run): never promote null/blank to orphan,
            // and block untagged / raid_loot / foreign self_drop pickups (P0-06).
            // Only the owning player may recover their own surviving non-raid_loot self_drop.
            if (!RaidLootTag.isRaidLoot(stack)
                    && RaidLootTag.isSelfDropOwnedBy(itemEntity, player.getUniqueId())) {
                return;
            }
            event.setCancelled(true);
            return;
        }
        if (!RaidLootTag.isRaidLoot(stack) && RaidLootTag.hasCurrentRunSelfDrop(itemEntity, runId)) {
            if (!RaidLootTag.isSelfDropOwnedBy(itemEntity, player.getUniqueId(), runId)) {
                event.setCancelled(true);
            }
            return;
        }
        if (RaidLootTag.isRaidLoot(stack)) {
            // Do not overwrite foreign/stale raid loot runId with the current active runId (P0-06).
            if (!RaidLootTag.isCurrentRunLoot(stack, runId)) {
                event.setCancelled(true);
            }
            return;
        }
        // Mark BEFORE BagPickupListener (HIGH) so BagSlot.isSimilar() is always false
        if (RaidLootTag.markActiveRun(stack, runId)) {
            itemEntity.setItemStack(stack);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (runService.isExtractionInProgress(player.getUniqueId())) {
            runService.cancelExtractionIfOutside(player, event.getTo());
        }
    }

    /**
     * Blocks guarded raid participants from escaping the raid world via external teleports (Magic
     * Mirror, RTP, /home, /spawn, third-party plugins). Legitimate raid exits go through {@link
     * RaidWorldService#teleportPlayer}.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRaidEscapeTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (!isGuarded(player)) {
            return;
        }
        Location to = event.getTo();
        if (to == null || worldService.isRaidWorld(to.getWorld())) {
            return;
        }
        if (worldService.isInternalTeleportAllowed(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        player.sendMessage("§cレイド中は外部へのテレポートを使用できません（抽出地点から脱出してください）。");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (runService.isExtractionInProgress(player.getUniqueId())) {
            runService.cancelExtraction(player, "移動したため抽出を中断しました");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && event.getFinalDamage() > 0.0) {
            if (runService.isExtractionInProgress(player.getUniqueId())
                    && runService.shouldCancelExtractionOnDamage(player.getUniqueId())) {
                runService.cancelExtraction(player, "ダメージを受けたため抽出を中断しました");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (runService.isExtractionInProgress(player.getUniqueId())) {
            runService.cancelExtraction(player, "ワールド移動により抽出を中断しました");
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerJoin(PlayerJoinEvent event) {
        runService.onPlayerJoin(event.getPlayer());
    }

    private boolean isGuarded(Player player) {
        if (player == null) {
            return false;
        }
        if (runService.isActiveParticipant(player.getUniqueId())) {
            return true;
        }
        return runService.isBusy() && worldService.isInRaid(player);
    }

    private String activeRunIdOrNull() {
        if (!runService.isRunActive()) {
            return null;
        }
        String runId = runService.activeRunId();
        return (runId == null || runId.isBlank()) ? null : runId;
    }

    private boolean isTaggingActive(Player player) {
        return player != null && activeRunIdOrNull() != null && worldService.isInRaid(player);
    }

    private boolean isRaidLocation(Location location) {
        return location != null && worldService.isRaidWorld(location.getWorld());
    }

    private boolean isRaidInventory(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        if (isRaidLocation(inventory.getLocation())) {
            return true;
        }
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof BlockState blockState) {
            return worldService.isRaidWorld(blockState.getWorld());
        }
        if (holder instanceof Entity entity) {
            return worldService.isRaidWorld(entity.getWorld());
        }
        if (holder instanceof DoubleChest doubleChest) {
            return isRaidLocation(doubleChest.getLocation());
        }
        return false;
    }

    private boolean isAllowedTopInventory(Inventory top) {
        return isPlayerSelfTop(top) || isRaidChestInventory(top) || isRaidPeddlerInventory(top);
    }

    private static boolean isRaidPeddlerInventory(Inventory top) {
        return top != null && top.getHolder() instanceof RaidPeddlerHolder;
    }

    private static boolean isPlayerSelfTop(Inventory top) {
        if (top == null) {
            return true;
        }
        InventoryType type = top.getType();
        return type == InventoryType.CRAFTING || type == InventoryType.PLAYER;
    }

    private boolean isRaidChestInventory(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof Chest chest) {
            if (chest.getType() != Material.CHEST) {
                return false;
            }
            return isRaidLocation(inventory.getLocation())
                    || worldService.isRaidWorld(chest.getWorld());
        }
        if (holder instanceof DoubleChest doubleChest) {
            Location loc = doubleChest.getLocation();
            if (loc == null || loc.getBlock().getType() != Material.CHEST) {
                return false;
            }
            return isRaidLocation(loc);
        }
        return false;
    }

    private static void tagInventoryContents(Inventory inventory, String runId) {
        if (runId == null || runId.isBlank()) {
            return;
        }
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (RaidLootTag.markActiveRun(stack, runId)) {
                inventory.setItem(i, stack);
            }
        }
    }

    private static boolean containsRaidLoot(ItemStack[] matrix) {
        if (matrix == null) {
            return false;
        }
        for (ItemStack item : matrix) {
            if (RaidLootTag.isRaidLoot(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLootAndContainerConflict(ItemStack... items) {
        boolean anyLoot = false;
        boolean anyContainer = false;
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) {
                continue;
            }
            if (RaidLootTag.isRaidLoot(item)) {
                anyLoot = true;
            }
            if (isRestrictedContainer(item)) {
                anyContainer = true;
            }
            if (anyLoot && anyContainer) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRestrictedContainer(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (RaidBagSoftDep.isBag(stack)) {
            return true;
        }
        Material type = stack.getType();
        if (isShulkerMaterial(type) || type == Material.BUNDLE || type.name().endsWith("_BUNDLE")) {
            return true;
        }
        return stack.hasItemMeta() && stack.getItemMeta() instanceof BundleMeta;
    }

    /**
     * Returns {@code true} for every interactive decorative prop, external storage, or workstation
     * block that must be denied in {@code fugu_raid} (P0-02). Plain {@link Material#CHEST} (raid
     * loot) and lift pad blocks ({@link Material#POLISHED_BLACKSTONE_BUTTON}, {@link
     * Material#COPPER_BLOCK}) are explicitly allowed.
     */
    static boolean isBlockedInteractiveProp(Material type) {
        if (type == null
                || type == Material.CHEST
                || type == Material.POLISHED_BLACKSTONE_BUTTON
                || type == Material.COPPER_BLOCK) {
            return false;
        }
        String name = type.name();
        if (isShulkerMaterial(type)
                || name.startsWith("POTTED_")
                || name.contains("CANDLE")
                || name.endsWith("_BED")
                || name.contains("ANVIL")
                || name.endsWith("_SHELF")
                || name.endsWith("_CHEST")) {
            return true;
        }
        return switch (type) {
            case BARREL,
                    FURNACE,
                    BLAST_FURNACE,
                    SMOKER,
                    BREWING_STAND,
                    CHISELED_BOOKSHELF,
                    DECORATED_POT,
                    LECTERN,
                    CAULDRON,
                    WATER_CAULDRON,
                    LAVA_CAULDRON,
                    POWDER_SNOW_CAULDRON,
                    COMPOSTER,
                    FLOWER_POT,
                    JUKEBOX,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    HOPPER,
                    DISPENSER,
                    DROPPER,
                    CRAFTER,
                    RESPAWN_ANCHOR,
                    TRAPPED_CHEST,
                    ENDER_CHEST,
                    CRAFTING_TABLE,
                    CARTOGRAPHY_TABLE,
                    FLETCHING_TABLE,
                    SMITHING_TABLE,
                    STONECUTTER,
                    LOOM,
                    GRINDSTONE,
                    ENCHANTING_TABLE,
                    BELL,
                    NOTE_BLOCK,
                    BEACON -> true;
            default -> false;
        };
    }

    private static boolean isShulkerMaterial(Material type) {
        return type != null && type.name().endsWith("SHULKER_BOX");
    }
}
