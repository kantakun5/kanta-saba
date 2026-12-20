package dev.fugu.cooking.station;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.qol.BlockPosKey;
import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.InteractActionKind;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.ai.FallbackRecipeGenerator;
import dev.fugu.cooking.catalog.BossDishUnlock;
import dev.fugu.cooking.catalog.BossResidueTokens;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.QualityLogic;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.BossCookXpRecorder;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Unified listener routing cauldron/skillet interactions, drops, upward mouse-pitch flicks,
 * 10-second Epic/Legendary fish confirmation guards, and block-break/explosion/piston protection.
 */
public final class StationListener implements Listener {
    private final CauldronCookingManager cauldronManager;
    private final SkilletCookingManager skilletManager;
    private final KitchenStationManager kitchenStationManager;

    public StationListener(
            CauldronCookingManager cauldronManager,
            SkilletCookingManager skilletManager,
            KitchenStationManager kitchenStationManager) {
        this.cauldronManager = Objects.requireNonNull(cauldronManager, "cauldronManager");
        this.skilletManager = Objects.requireNonNull(skilletManager, "skilletManager");
        this.kitchenStationManager = kitchenStationManager;
    }

    /** Backwards-compatible constructor without the unified kitchen stations (null-safe). */
    public StationListener(
            CauldronCookingManager cauldronManager, SkilletCookingManager skilletManager) {
        this(cauldronManager, skilletManager, null);
    }

    // ---- B-243a QoL input-consumption claims (caller-side LinkageError isolation) ----
    // Every right-click branch below that cancels the event records its consumption through
    // InteractInputClaimService.shared() so other consumers can defer in the same tick.

    private void claimAirInput(PlayerInteractEvent event) {
        try {
            if (event.getPlayer() == null) {
                return;
            }
            InteractActionKind kind =
                    event.getAction() == Action.LEFT_CLICK_AIR
                            ? InteractActionKind.LEFT_CLICK_AIR
                            : InteractActionKind.RIGHT_CLICK_AIR;
            InteractInputClaimService.shared()
                    .claimAirInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            kind,
                            "FuguCooking");
        } catch (LinkageError | RuntimeException ignored) {
        }
    }

    private void claimBlockInput(PlayerInteractEvent event) {
        try {
            Block clicked = event.getClickedBlock();
            if (clicked == null || clicked.getWorld() == null || event.getPlayer() == null) {
                claimAirInput(event);
                return;
            }
            InteractActionKind kind =
                    event.getAction() == Action.LEFT_CLICK_BLOCK
                            ? InteractActionKind.LEFT_CLICK_BLOCK
                            : InteractActionKind.RIGHT_CLICK_BLOCK;
            InteractInputClaimService.shared()
                    .claimBlockInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            kind,
                            new BlockPosKey(
                                    clicked.getWorld().getUID(), clicked.getX(), clicked.getY(), clicked.getZ()),
                            "FuguCooking");
        } catch (LinkageError | RuntimeException ignored) {
        }
    }

    private void claimEntityInput(PlayerInteractEntityEvent event) {
        try {
            if (event.getRightClicked() == null || event.getPlayer() == null) {
                return;
            }
            InteractInputClaimService.shared()
                    .claimEntityInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            event.getRightClicked().getUniqueId(),
                            "FuguCooking");
        } catch (LinkageError | RuntimeException ignored) {
        }
    }

    private static HandKind handKind(EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND ? HandKind.OFF_HAND : HandKind.MAIN_HAND;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onRightClickAir(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (cauldronManager.handleMinigameAirClick(player)) {
            event.setCancelled(true);
            claimAirInput(event);
            return;
        }
        if (skilletManager.handleMinigameAirClick(player)) {
            event.setCancelled(true);
            claimAirInput(event);
            return;
        }
        if (kitchenStationManager != null && kitchenStationManager.handleMinigameAirClick(player)) {
            event.setCancelled(true);
            claimAirInput(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onLeftClickAir(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_AIR || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (kitchenStationManager != null
                && kitchenStationManager.handleMinigameAirClickLeft(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        Player player = event.getPlayer();
        EquipmentSlot hand = event.getHand();
        if (hand == null) {
            return;
        }

        if (action == Action.LEFT_CLICK_BLOCK) {
            if (kitchenStationManager != null) {
                var kitchenRow = kitchenStationManager.findStationAt(
                        clicked.getWorld(), clicked.getX(), clicked.getY(), clicked.getZ());
                if (kitchenRow.isPresent()) {
                    if (player.isSneaking()) {
                        if (kitchenStationManager.handleShiftLeftClick(player, kitchenRow.get().id())) {
                            event.setCancelled(true);
                        }
                        return;
                    }
                    if (kitchenStationManager.isMinigameCooking(kitchenRow.get().id())
                            && kitchenStationManager.handleMinigameAirClickLeft(player)) {
                        event.setCancelled(true);
                    }
                    return;
                }
            }
            if (!player.isSneaking()) {
                return;
            }
            if (clicked.getType() == Material.WATER_CAULDRON) {
                if (cauldronManager.handleShiftLeftClick(player, clicked)) {
                    event.setCancelled(true);
                }
                return;
            }
            if (isCampfireType(clicked.getType())) {
                Optional<PlacedSkilletRow> skillet = skilletManager.findSkilletAt(
                        clicked.getWorld(), clicked.getX(), clicked.getY(), clicked.getZ());
                if (skillet.isPresent() && skilletManager.handleShiftLeftClick(player, skillet.get().id())) {
                    event.setCancelled(true);
                }
            }
            return;
        }

        if (action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        // B-185 v2: new-4 utensil placement on solid block tops (IRON_SKILLET keeps campfire path below).
        if (kitchenStationManager != null && hand == EquipmentSlot.HAND) {
            ItemStack mainHand = player.getInventory().getItemInMainHand();
            ItemStack offHand = player.getInventory().getItemInOffHand();
            var utensilOpt = CookingItems.readUtensilType(mainHand);
            EquipmentSlot utensilHand = EquipmentSlot.HAND;
            if (utensilOpt.isEmpty() && mainHand.getType().isAir()) {
                utensilOpt = CookingItems.readUtensilType(offHand);
                utensilHand = EquipmentSlot.OFF_HAND;
            }
            if (utensilOpt.isPresent() && utensilOpt.get() != UtensilType.IRON_SKILLET) {
                event.setCancelled(true);
                claimBlockInput(event);
                kitchenStationManager.placeStation(player, clicked, utensilOpt.get(), utensilHand);
                return;
            }
        }

        // B-185 v2: existing kitchen station on this support block.
        if (kitchenStationManager != null) {
            var kitchenRow = kitchenStationManager.findStationAt(
                    clicked.getWorld(), clicked.getX(), clicked.getY(), clicked.getZ());
            if (kitchenRow.isPresent()) {
                if (hand != EquipmentSlot.HAND) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                    return;
                }
                boolean smoker = kitchenStationManager.hasSmokerJob(kitchenRow.get().id());
                if (!player.isSneaking() || smoker) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                    ItemStack main = player.getInventory().getItemInMainHand();
                    ItemStack off = player.getInventory().getItemInOffHand();
                    if (!main.getType().isAir()) {
                        kitchenStationManager.handleInteract(player, kitchenRow.get().id(), main, EquipmentSlot.HAND);
                    } else if (!off.getType().isAir() && ItemTokenResolver.resolve(off).isPresent()) {
                        kitchenStationManager.handleInteract(player, kitchenRow.get().id(), off, EquipmentSlot.OFF_HAND);
                    } else {
                        kitchenStationManager.handleInteract(player, kitchenRow.get().id(), main, EquipmentSlot.HAND);
                    }
                }
                return;
            }
        }

        // CRITICAL (B-187 alchemy cauldron compatibility): never touch or cancel sneak+right-click on cauldrons.
        if (clicked.getType() == Material.WATER_CAULDRON) {
            if (player.isSneaking()) {
                return;
            }
            if (hand != EquipmentSlot.HAND) {
                if (cauldronManager.isCookingCauldron(clicked)
                        && !(cauldronManager.isIdleEmptyPot(clicked) && ItemTokenResolver.isCauldronFluidTool(event.getItem()))) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                }
                return;
            }
            ItemStack main = player.getInventory().getItemInMainHand();
            ItemStack off = player.getInventory().getItemInOffHand();
            if (main.getType().isAir()
                    && cauldronManager.isIdleEmptyPot(clicked)
                    && ItemTokenResolver.isCauldronFluidTool(off)) {
                return;
            }
            ItemStack effectiveItem = main;
            EquipmentSlot effectiveHand = EquipmentSlot.HAND;
            if (main.getType().isAir()
                    && !off.getType().isAir()
                    && ItemTokenResolver.resolve(off).isPresent()) {
                effectiveItem = off;
                effectiveHand = EquipmentSlot.OFF_HAND;
            }
            if (cauldronManager.handleRightClick(player, clicked, effectiveItem, effectiveHand)) {
                event.setCancelled(true);
                claimBlockInput(event);
            }
            return;
        }

        if (isCampfireType(clicked.getType())) {
            Optional<PlacedSkilletRow> skillet = skilletManager.findSkilletAt(
                    clicked.getWorld(), clicked.getX(), clicked.getY(), clicked.getZ());
            if (hand != EquipmentSlot.HAND) {
                if (skillet.isPresent() || CookingItems.isIronSkillet(event.getItem())) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                }
                return;
            }
            ItemStack main = player.getInventory().getItemInMainHand();
            ItemStack off = player.getInventory().getItemInOffHand();
            if (skillet.isEmpty()) {
                if (CookingItems.isIronSkillet(main)) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                    skilletManager.placeSkillet(player, clicked, EquipmentSlot.HAND);
                    return;
                }
                if (main.getType().isAir() && CookingItems.isIronSkillet(off)) {
                    event.setCancelled(true);
                    claimBlockInput(event);
                    skilletManager.placeSkillet(player, clicked, EquipmentSlot.OFF_HAND);
                    return;
                }
                return;
            }
            if (!player.isSneaking()) {
                event.setCancelled(true);
                claimBlockInput(event);
                if (!main.getType().isAir()) {
                    skilletManager.handleInteract(player, skillet.get().id(), main, EquipmentSlot.HAND);
                } else if (!off.getType().isAir() && ItemTokenResolver.resolve(off).isPresent()) {
                    skilletManager.handleInteract(player, skillet.get().id(), off, EquipmentSlot.OFF_HAND);
                } else {
                    skilletManager.handleInteract(player, skillet.get().id(), main, EquipmentSlot.HAND);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Optional<String> skilletIdOpt = skilletManager.resolveSkilletId(event.getRightClicked());
        if (skilletIdOpt.isEmpty()) {
            if (kitchenStationManager != null) {
                Optional<String> stationIdOpt = kitchenStationManager.resolveStationId(event.getRightClicked());
                if (stationIdOpt.isPresent()) {
                    event.setCancelled(true);
                    claimEntityInput(event);
                    if (event.getHand() != EquipmentSlot.HAND) {
                        return;
                    }
                    Player player = event.getPlayer();
                    if (player.isSneaking() && !kitchenStationManager.hasSmokerJob(stationIdOpt.get())) {
                        return;
                    }
                    ItemStack main = player.getInventory().getItemInMainHand();
                    if (!main.getType().isAir()) {
                        kitchenStationManager.handleInteract(player, stationIdOpt.get(), main, EquipmentSlot.HAND);
                        return;
                    }
                    ItemStack off = player.getInventory().getItemInOffHand();
                    if (!off.getType().isAir() && ItemTokenResolver.resolve(off).isPresent()) {
                        kitchenStationManager.handleInteract(player, stationIdOpt.get(), off, EquipmentSlot.OFF_HAND);
                        return;
                    }
                    kitchenStationManager.handleInteract(player, stationIdOpt.get(), main, EquipmentSlot.HAND);
                }
            }
            return;
        }
        event.setCancelled(true);
        claimEntityInput(event);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (player.isSneaking()) {
            return;
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        if (!main.getType().isAir()) {
            skilletManager.handleInteract(player, skilletIdOpt.get(), main, EquipmentSlot.HAND);
            return;
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (!off.getType().isAir() && ItemTokenResolver.resolve(off).isPresent()) {
            skilletManager.handleInteract(player, skilletIdOpt.get(), off, EquipmentSlot.OFF_HAND);
            return;
        }
        skilletManager.handleInteract(player, skilletIdOpt.get(), main, EquipmentSlot.HAND);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamageEntity(EntityDamageByEntityEvent event) {
        Optional<String> skilletIdOpt = skilletManager.resolveSkilletId(event.getEntity());
        if (skilletIdOpt.isEmpty()) {
            if (kitchenStationManager != null) {
                Optional<String> stationIdOpt = kitchenStationManager.resolveStationId(event.getEntity());
                if (stationIdOpt.isPresent()) {
                    event.setCancelled(true);
                    if (event.getDamager() instanceof Player player) {
                        if (player.isSneaking()) {
                            kitchenStationManager.handleShiftLeftClick(player, stationIdOpt.get());
                        } else {
                            // Cutting-board empty-swing chopping via entity left-click.
                            kitchenStationManager.handleMinigameAirClickLeft(player);
                        }
                    }
                }
            }
            return;
        }
        event.setCancelled(true);
        if (event.getDamager() instanceof Player player && player.isSneaking()) {
            skilletManager.handleShiftLeftClick(player, skilletIdOpt.get());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDropItem(PlayerDropItemEvent event) {
        cauldronManager.onDropItem(event);
        skilletManager.onDropItem(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        float prevPitch = event.getFrom().getPitch();
        float currPitch = event.getTo().getPitch();
        if (prevPitch != currPitch) {
            skilletManager.onPlayerMove(event.getPlayer(), prevPitch, currPitch);
            if (kitchenStationManager != null) {
                kitchenStationManager.onPlayerMove(event.getPlayer(), prevPitch, currPitch);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        Player player = event.getPlayer();
        boolean clearedCauldron = cauldronManager.clearPendingFishGuard(player);
        boolean clearedSkillet = skilletManager.clearPendingFishGuard(player);
        boolean clearedKitchen = kitchenStationManager != null
                && kitchenStationManager.clearPendingFishGuard(player);
        if (clearedCauldron || clearedSkillet || clearedKitchen) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("希少魚の調理をキャンセルしました", NamedTextColor.YELLOW));
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        cauldronManager.refundPlayerPots(player);
        skilletManager.refundPlayerSkillets(player);
        if (kitchenStationManager != null) {
            kitchenStationManager.refundPlayerStations(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCustomItemBlockPlace(BlockPlaceEvent event) {
        if (CookingRegionGuard.isProbing()) {
            return;
        }
        ItemStack inHand = event.getItemInHand();
        if (CookingItems.readIngredientId(inHand).isPresent()
                || CookingItems.readSeedCrop(inHand).isPresent()
                || CookingItems.readSeasoningType(inHand).isPresent()
                || CookingItems.readUtensilType(inHand).isPresent()
                || CookingItems.isDish(inHand)) {
            event.setCancelled(true);
            return;
        }
        Block placed = event.getBlockPlaced();
        Block below = placed.getRelative(BlockFace.DOWN);
        if (isCampfireType(below.getType())
                && skilletManager.findSkilletAt(below.getWorld(), below.getX(), below.getY(), below.getZ()).isPresent()) {
            event.setCancelled(true);
            return;
        }
        if (kitchenStationManager != null
                && kitchenStationManager.findStationAt(below.getWorld(), below.getX(), below.getY(), below.getZ()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreakProtect(BlockBreakEvent event) {
        Block block = event.getBlock();
        Player player = event.getPlayer();
        if (block.getType() == Material.WATER_CAULDRON) {
            if (!cauldronManager.canPlayerBreak(player, block)) {
                event.setCancelled(true);
                ActionBarOutbox.show("FuguCooking", player, Component.text("他プレイヤーが調理中の大釜は破壊できません", NamedTextColor.RED));
            }
            return;
        }
        if (kitchenStationManager != null
                && kitchenStationManager.findStationAt(block.getWorld(), block.getX(), block.getY(), block.getZ()).isPresent()
                && !kitchenStationManager.canPlayerBreak(player, block)) {
            event.setCancelled(true);
            ActionBarOutbox.show("FuguCooking", player, Component.text("他プレイヤーの調理器具が乗ったブロックは破壊できません", NamedTextColor.RED));
            return;
        }
        if (isCampfireType(block.getType())) {
            if (!skilletManager.canPlayerBreak(player, block)) {
                event.setCancelled(true);
                ActionBarOutbox.show("FuguCooking", player, Component.text("他プレイヤーの鉄フライパンが乗った焚き火は破壊できません", NamedTextColor.RED));
                return;
            }
            Block above = block.getRelative(BlockFace.UP);
            if (above.getType() == Material.WATER_CAULDRON && !cauldronManager.canPlayerBreak(player, above)) {
                event.setCancelled(true);
                ActionBarOutbox.show("FuguCooking", player, Component.text("他プレイヤーが調理中の大釜下の焚き火は破壊できません", NamedTextColor.RED));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        handleBlockLoss(event.getBlock(), event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        handleBlockLoss(event.getBlock(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            handleBlockLoss(block, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            handleBlockLoss(block, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            handleBlockLoss(block, null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            handleBlockLoss(block, null);
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        cauldronManager.onEntitiesLoad(event);
        skilletManager.onEntitiesLoad(event);
        if (kitchenStationManager != null) {
            kitchenStationManager.onEntitiesLoad(event);
        }
    }

    private void handleBlockLoss(Block block, Player actor) {
        World world = block.getWorld();
        if (block.getType() == Material.WATER_CAULDRON) {
            cauldronManager.removeOrRefundAt(world, block.getX(), block.getY(), block.getZ(), actor);
            return;
        }
        if (isCampfireType(block.getType())) {
            Block above = block.getRelative(BlockFace.UP);
            if (above.getType() == Material.WATER_CAULDRON) {
                cauldronManager.removeOrRefundAt(world, above.getX(), above.getY(), above.getZ(), actor);
            }
            skilletManager.removeSkilletAt(world, block.getX(), block.getY(), block.getZ(), true);
        }
        if (kitchenStationManager != null) {
            kitchenStationManager.removeStationAt(world, block.getX(), block.getY(), block.getZ(), true);
        }
    }

    static boolean isCampfireType(Material type) {
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }

    static boolean isLitCampfire(Block block) {
        if (block == null || !isCampfireType(block.getType())) {
            return false;
        }
        return block.getBlockData() instanceof Campfire campfire && campfire.isLit();
    }

    static boolean isSoulCampfire(Block block) {
        return block != null && block.getType() == Material.SOUL_CAMPFIRE && isLitCampfire(block);
    }

    static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        if (player == null || hand == null) {
            return;
        }
        ItemStack current = player.getInventory().getItem(hand);
        if (current != null && current.getAmount() > 0) {
            current.setAmount(current.getAmount() - 1);
            player.getInventory().setItem(hand, current.getAmount() <= 0 ? null : current);
        }
    }

    static void giveOrDrop(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return;
        }
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
        if (!leftover.isEmpty()) {
            Location dropLoc = player.getLocation();
            World world = player.getWorld();
            for (ItemStack extra : leftover.values()) {
                if (extra != null && !extra.getType().isAir()) {
                    world.dropItemNaturally(dropLoc, extra);
                }
            }
        }
    }

    /**
     * B-251: {@code boss-dishes.enabled=false} のとき精錬残滓の投入・調理開始を拒否する
     * フィードバック。文言は {@code CookingCommand} のゲートOFF時メッセージを再利用する。
     */
    static void sendBossDishGateOffWarning(Player player, String ingredientName) {
        if (player == null) {
            return;
        }
        ActionBarOutbox.show("FuguCooking", player, Component.text(
                "ボス料理は現在無効です（boss-dishes.enabled: false）: " + ingredientName,
                NamedTextColor.RED));
    }

    /**
     * B-268: レベル不足で精錬残滓の投入/調理を拒否するフィードバック。
     * 例:「精錬・灰燼の残滓 は農林料理師 Lv30 で解禁」。
     */
    static void sendBossDishLockedWarning(Player player, IngredientToken token, int harvesterLevel) {
        if (player == null || token == null) {
            return;
        }
        int required = BossDishUnlock.requiredLevelForToken(token);
        String message = BossDishUnlock.lockedMessage(required);
        ActionBarOutbox.show("FuguCooking", player, Component.text(
                token.japaneseName() + " は" + (message.isEmpty() ? "現在解禁されていません" : message),
                NamedTextColor.RED));
    }

    /**
     * B-268: 調理開始/燻製開始・回収の拒否フィードバック。
     * ゲートOFFは既存文言、レベル不足は解禁文言、それ以外（素材違い/器具違いで
     * 解禁済みボス料理に一致しない）は「素材は保持されます」を明示する。
     */
    static void sendRefinedResidueStartBlockedWarning(
            Player player,
            Collection<? extends IngredientToken> tokens,
            boolean bossDishesEnabled,
            int harvesterLevel) {
        if (player == null) {
            return;
        }
        if (!bossDishesEnabled) {
            sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(tokens)
                            .map(IngredientToken::japaneseName).orElse(""));
            return;
        }
        Optional<IngredientToken> blocked = BossResidueTokens.firstBlockedForLevel(
                tokens, bossDishesEnabled, harvesterLevel);
        if (blocked.isPresent()) {
            sendBossDishLockedWarning(player, blocked.get(), harvesterLevel);
            return;
        }
        ActionBarOutbox.show("FuguCooking", player, Component.text(
                "精錬残滓は解禁済みのボス料理に一致するときだけ使えます"
                        + "（必要素材と器具を確認してください。素材は保持されます）",
                NamedTextColor.RED));
    }

    static void sendFishConfirmWarning(Player player, String fishName) {
        if (player == null) {
            return;
        }
        player.sendMessage(Component.text(
                "⚠ 希少魚（" + fishName + "）を調理しようとしています！ 10秒以内にもう一度右クリックで確定 / スニークで中止",
                NamedTextColor.GOLD));
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.4f);
    }

    static void completeCookingOutcome(
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel) {
        completeCookingOutcome(null,
                config, callback, player, station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel);
    }

    /** B-268: plugin-aware overload（完成確定時のボス料理XP非同期記録用）。 */
    static void completeCookingOutcome(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel) {
        completeCookingOutcome(plugin, config, callback, player, station, fxLoc, match, fishEval,
                aiFuture, minigameSuccesses, soulCampfire, rankLevel, false);
    }

    /** B-304: 練習キット素材使用時は完成品へ trial マーカーを伝播する。 */
    static void completeCookingOutcome(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean trialIngredientUsed) {
        deliverCookedResult(plugin,
                config, callback, player, station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, false, trialIngredientUsed);
    }

    /**
     * B-268: 完成が確定したボス料理について料理人（{@code effectiveChefUuid}）へ
     * 40 XP/品（count=1）を非同期記録する。対象外・例外時は調理結果を壊さない。
     */
    private static void recordBossCookXp(
            Plugin plugin, boolean bossDishesEnabled, CookedDish dish,
            UUID chefUuid, Player collector, Location fxLoc) {
        try {
            if (dish == null || dish.standardDish() == null) {
                return;
            }
            UUID effectiveChefUuid = chefUuid != null ? chefUuid
                    : (collector != null ? collector.getUniqueId() : null);
            if (effectiveChefUuid == null) {
                return;
            }
            String worldId = fxLoc != null && fxLoc.getWorld() != null
                    ? fxLoc.getWorld().getName()
                    : (collector != null && collector.getWorld() != null
                            ? collector.getWorld().getName() : "world");
            BossCookXpRecorder.recordAsync(
                    plugin,
                    plugin != null ? plugin.getLogger() : null,
                    dish.standardDish(),
                    bossDishesEnabled,
                    effectiveChefUuid,
                    worldId);
        } catch (Throwable ignored) {
            // XP記録失敗は調理結果を壊さない（recordAsync内でも握る）。
        }
    }

    /**
     * A fully built cooked dish, before any handover. The item's chef metadata
     * always names the chef (R2-P2-1); the collector only receives the item
     * (directly, or through the durable outbox in the smoker claim route).
     * {@code resultItem} may be null for attribution-only builds (server-free
     * unit tests); {@link #toOutcome} then returns null instead of an outcome.
     */
    public record CookedDish(
            ItemStack resultItem,
            CookCompletionCallback.OutcomeKind kind,
            DishStation station,
            int stars,
            int servings,
            DishDefinition standardDish,
            AiRecipeRecord aiRecord,
            FishBonusLogic.FishEvaluation fishEvaluation,
            boolean preferredStationMatched,
            int minigameSuccesses,
            List<SeasoningType> seasonings,
            boolean bizarre) {

        /** @return the outcome for {@code outcomePlayer}, or null for attribution-only dishes with no built item. */
        public CookCompletionCallback.CookOutcome toOutcome(Player outcomePlayer) {
            if (resultItem == null) {
                return null;
            }
            return new CookCompletionCallback.CookOutcome(
                    kind, outcomePlayer, station, stars, servings, resultItem,
                    standardDish, aiRecord, fishEvaluation, preferredStationMatched,
                    minigameSuccesses, seasonings, bizarre);
        }
    }

    /**
     * Callback that also receives the chef/collector separation (R2-P2-1):
     * XP/Dex/journal/title attribution always targets {@code chefUuid}, while
     * {@code collector} is the player who physically received the dish.
     */
    public interface ChefAttributionCallback extends CookCompletionCallback {
        void onCookCompleteWithChef(
                CookCompletionCallback.CookOutcome outcome, UUID chefUuid, String chefName, Player collector);

        @Override
        default void onCookComplete(CookCompletionCallback.CookOutcome outcome) {
            onCookCompleteWithChef(
                    outcome,
                    outcome.player().getUniqueId(),
                    outcome.player().getName(),
                    outcome.player());
        }
    }

    /**
     * Builds the finished dish item (chef metadata = chefUuid/chefName) without
     * handing anything over, so callers can commit it to the durable outbox
     * first (R2-P1-2). B-185 v2 delivery shared by cauldron/skillet/kitchen
     * stations; {@code forceThreeStarsFromStation} (smoker STAGE_3_MASTER) feeds
     * {@link QualityLogic.QualityInput} arg 8. {@code collector} is only used
     * for the paid-overflow notice.
     */
    public static CookedDish buildCookedResult(
            CookingConfig config,
            UUID chefUuid,
            String chefName,
            DishStation station,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation,
            Player collector) {
        return buildCookedResult(config, chefUuid, chefName, station, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation, false, collector);
    }

    /** B-304: 練習キット素材を使った調理では完成品へ trial マーカーを伝播する。 */
    public static CookedDish buildCookedResult(
            CookingConfig config,
            UUID chefUuid,
            String chefName,
            DishStation station,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation,
            boolean trialIngredientUsed,
            Player collector) {
        Objects.requireNonNull(match, "match");
        UUID effectiveChefUuid = chefUuid != null ? chefUuid
                : (collector != null ? collector.getUniqueId() : UUID.randomUUID());
        String effectiveChefName = chefName != null && !chefName.isBlank() ? chefName
                : (collector != null ? collector.getName() : "料理人");
        FishBonusLogic.FishEvaluation safeFish = fishEval == null ? FishBonusLogic.FishEvaluation.NONE : fishEval;
        QualityLogic.QualityResult quality = QualityLogic.evaluate(new QualityLogic.QualityInput(
                station,
                minigameSuccesses,
                soulCampfire,
                match.preferredStationMatched(),
                rankLevel,
                match.seasonings(),
                safeFish,
                forceThreeStarsFromStation));
        int servings = QualityLogic.computeFeastServings(
                config.feastBaseServings(), config.feastMaxServings(), rankLevel, safeFish);

        CookCompletionCallback.OutcomeKind kind;
        ItemStack resultItem;
        DishDefinition standardDish = null;
        AiRecipeRecord aiRecord = null;
        boolean bizarre = false;

        if (match.isStandardDish() && match.dish().isPresent()) {
            standardDish = match.dish().get();
            kind = CookCompletionCallback.OutcomeKind.STANDARD_DISH;
            List<BuffSpec> finalBuffs = quality.applyToBuffs(standardDish.buffs(), safeFish.bonusBuffs());
            boolean hasSatiety = standardDish.satiety() || finalBuffs.stream().anyMatch(BuffSpec::satiety);
            resultItem = CookingItems.createStandardDish(
                    standardDish,
                    quality.stars(),
                    servings,
                    effectiveChefUuid,
                    effectiveChefName,
                    safeFish,
                    finalBuffs,
                    hasSatiety);
        } else {
            kind = CookCompletionCallback.OutcomeKind.AI_CUSTOM;
            if (aiFuture != null) {
                try {
                    aiRecord = aiFuture.getNow(null);
                } catch (RuntimeException ignored) {
                    aiRecord = null;
                }
            }
            if (aiRecord == null) {
                AiRecipeRequest fallbackReq = AiRecipeRequest.from(station, match.mainIngredients(), safeFish);
                CookingAiClient.GeneratedDraft draft = FallbackRecipeGenerator.generateRecipe(fallbackReq);
                boolean draftBizarre = fallbackReq.bizarreDetected() || draft.bizarre();
                AiVesselType vessel = draftBizarre ? AiVesselType.BIZARRE : draft.vessel();
                int synergy = draftBizarre ? 1 : draft.synergy();
                aiRecord = new AiRecipeRecord(
                        fallbackReq.comboHash(),
                        station,
                        fallbackReq.ingredients().stream().map(t -> t.canonical()).toList(),
                        draft.displayName(),
                        draft.comment(),
                        synergy,
                        vessel,
                        draftBizarre,
                        AiRecipeService.computeDeterministicBuffs(fallbackReq, synergy, draftBizarre),
                        effectiveChefUuid.toString(),
                        effectiveChefName,
                        1,
                        System.currentTimeMillis(),
                        false,
                        false);
            }
            bizarre = aiRecord.bizarre();
            if (aiRecord.paidOverflow() && collector != null) {
                long paidCoins = aiRecord.paidCoins() > 0L ? aiRecord.paidCoins() : config.aiOverflowCostCoins();
                collector.sendMessage(Component.text(
                        "AI創作の超過利用料として " + paidCoins + "C を消費しました（本日の無料枠を超えたAI生成です）。",
                        NamedTextColor.GOLD));
            }
            int effectiveStars = bizarre ? 1 : quality.stars();
            List<BuffSpec> finalBuffs = bizarre
                    ? aiRecord.buffs()
                    : quality.applyToBuffs(aiRecord.buffs(), safeFish.bonusBuffs());
            boolean hasSatiety = !bizarre && finalBuffs.stream().anyMatch(BuffSpec::satiety);
            resultItem = CookingItems.createAiDish(
                    aiRecord,
                    effectiveStars,
                    servings,
                    effectiveChefUuid,
                    effectiveChefName,
                    safeFish,
                    finalBuffs,
                    hasSatiety);
        }

        // B-304: 練習キット素材由来の完成品にはロンダリング防止タグを必ず伝播する。
        CookingItems.stampTrialKitIfNeeded(resultItem, trialIngredientUsed);

        int stars = bizarre ? 1 : quality.stars();
        return new CookedDish(
                resultItem, kind, station, stars, servings, standardDish, aiRecord, safeFish,
                match.preferredStationMatched(), minigameSuccesses, match.seasonings(), bizarre);
    }

    /** Fires the completion callback with chef attribution separated from the collector (R2-P2-1). */
    public static void fireCookComplete(
            CookCompletionCallback callback,
            CookedDish dish,
            UUID chefUuid,
            String chefName,
            Player collector) {
        if (callback == null || dish == null || collector == null) {
            return;
        }
        UUID effectiveChefUuid = chefUuid != null ? chefUuid : collector.getUniqueId();
        String effectiveChefName = chefName != null && !chefName.isBlank() ? chefName : collector.getName();
        CookCompletionCallback.CookOutcome outcome = dish.toOutcome(collector);
        if (callback instanceof ChefAttributionCallback chefCallback) {
            // Outcome may be null for attribution-only dishes (no built item);
            // chef-aware callbacks null-guard it (production builds always carry an item).
            chefCallback.onCookCompleteWithChef(outcome, effectiveChefUuid, effectiveChefName, collector);
        } else if (outcome != null) {
            callback.onCookComplete(outcome);
        }
    }

    private static void playCompletionFeedback(Location fxLoc, CookedDish dish, Player collector) {
        if (fxLoc != null) {
            World world = fxLoc.getWorld();
            if (world != null) {
                if (dish.bizarre()) {
                    world.spawnParticle(Particle.SMOKE, fxLoc, 12, 0.25, 0.25, 0.25, 0.03);
                    world.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.85f, 0.6f);
                } else if (dish.stars() >= 3) {
                    world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 16, 0.3, 0.3, 0.3, 0.02);
                    world.spawnParticle(Particle.FLAME, fxLoc, 8, 0.2, 0.2, 0.2, 0.03);
                    world.playSound(fxLoc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.3f);
                } else {
                    world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 8, 0.25, 0.2, 0.25, 0.01);
                    world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.65f, 1.4f);
                }
            }
        }
        if (collector != null) {
            String name = dish.standardDish() != null ? dish.standardDish().displayName() : dish.aiRecord().displayName();
            String starGlyphs = "★".repeat(dish.stars());
            ActionBarOutbox.show("FuguCooking", collector, Component.text(
                    "完成！ " + name + " [" + starGlyphs + "]",
                    dish.stars() >= 3 ? NamedTextColor.GOLD : (dish.bizarre() ? NamedTextColor.DARK_PURPLE : NamedTextColor.GREEN)));
        }
    }

    /**
     * Outbox-first delivery (R2-P1-2): the item is committed to the durable
     * outbox via {@code outboxCommit} BEFORE any memory clear, feedback or
     * callback. On failure nothing is handed over and {@code false} is returned.
     */
    public static boolean deliverCookedResultWithOutbox(
            CookedDish dish,
            CookCompletionCallback callback,
            UUID chefUuid,
            String chefName,
            Player collector,
            Location fxLoc,
            Function<CookedDish, Boolean> outboxCommit,
            Runnable afterCommit) {
        return deliverCookedResultWithOutbox(null, null,
                dish, callback, chefUuid, chefName, collector, fxLoc, outboxCommit, afterCommit);
    }

    /** B-268: plugin/config-aware overload（燻製の完成確定時のみボス料理XPを記録する）。 */
    public static boolean deliverCookedResultWithOutbox(
            Plugin plugin,
            CookingConfig config,
            CookedDish dish,
            CookCompletionCallback callback,
            UUID chefUuid,
            String chefName,
            Player collector,
            Location fxLoc,
            Function<CookedDish, Boolean> outboxCommit,
            Runnable afterCommit) {
        if (dish == null || outboxCommit == null) {
            return false;
        }
        boolean committed;
        try {
            committed = Boolean.TRUE.equals(outboxCommit.apply(dish));
        } catch (RuntimeException ex) {
            committed = false;
        }
        if (!committed) {
            if (collector != null) {
                ActionBarOutbox.show("FuguCooking", collector, Component.text(
                        "回収の保存処理に失敗しました。燻製は保持されています（もう一度お試しください）", NamedTextColor.RED));
            }
            return false;
        }
        if (afterCommit != null) {
            try {
                afterCommit.run();
            } catch (RuntimeException ignored) {
            }
        }
        playCompletionFeedback(fxLoc, dish, collector);
        fireCookComplete(callback, dish, chefUuid, chefName, collector);
        recordBossCookXp(plugin, config != null && config.bossDishesEnabled(),
                dish, chefUuid, collector, fxLoc);
        return true;
    }

    /** Backwards-compatible overload: the player is both chef and collector. */
    static void deliverCookedResult(
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation) {
        deliverCookedResult(null,
                config, callback, player, station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation);
    }

    /** B-268: plugin-aware overload (player is both chef and collector). */
    static void deliverCookedResult(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation) {
        deliverCookedResult(plugin,
                config, callback,
                player == null ? null : player.getUniqueId(),
                player == null ? null : player.getName(),
                player, station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation);
    }

    /** B-304: plugin-aware・プレイヤー兼務版へ trial フラグを通す。 */
    static void deliverCookedResult(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            Player player,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation,
            boolean trialIngredientUsed) {
        deliverCookedResult(plugin,
                config, callback,
                player == null ? null : player.getUniqueId(),
                player == null ? null : player.getName(),
                player, station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation,
                trialIngredientUsed);
    }

    /** Chef/collector-separated overload (R2-P2-1): item metadata and callback attribution name the chef. */
    static void deliverCookedResult(
            CookingConfig config,
            CookCompletionCallback callback,
            UUID chefUuid,
            String chefName,
            Player collector,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation) {
        deliverCookedResult(null,
                config, callback, chefUuid, chefName, collector,
                station, fxLoc, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation);
    }

    /** B-268: plugin-aware chef/collector-separated overload。 */
    static void deliverCookedResult(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            UUID chefUuid,
            String chefName,
            Player collector,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation) {
        deliverCookedResult(plugin, config, callback, chefUuid, chefName, collector, station, fxLoc,
                match, fishEval, aiFuture, minigameSuccesses, soulCampfire, rankLevel,
                forceThreeStarsFromStation, false);
    }

    /** B-304: 練習キット素材使用時は完成品へ trial マーカーを伝播する。 */
    static void deliverCookedResult(
            Plugin plugin,
            CookingConfig config,
            CookCompletionCallback callback,
            UUID chefUuid,
            String chefName,
            Player collector,
            DishStation station,
            Location fxLoc,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int minigameSuccesses,
            boolean soulCampfire,
            int rankLevel,
            boolean forceThreeStarsFromStation,
            boolean trialIngredientUsed) {
        if (match == null || collector == null) {
            return;
        }
        CookedDish dish = buildCookedResult(
                config, chefUuid, chefName, station, match, fishEval, aiFuture,
                minigameSuccesses, soulCampfire, rankLevel, forceThreeStarsFromStation,
                trialIngredientUsed, collector);
        giveOrDrop(collector, dish.resultItem());
        playCompletionFeedback(fxLoc, dish, collector);
        fireCookComplete(callback, dish, chefUuid, chefName, collector);
        recordBossCookXp(plugin, config != null && config.bossDishesEnabled(),
                dish, chefUuid, collector, fxLoc);
    }
}
