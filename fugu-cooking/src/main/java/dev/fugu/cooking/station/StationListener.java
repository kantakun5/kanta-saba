package dev.fugu.cooking.station;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.ai.FallbackRecipeGenerator;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.QualityLogic;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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

/**
 * Unified listener routing cauldron/skillet interactions, drops, upward mouse-pitch flicks,
 * 10-second Epic/Legendary fish confirmation guards, and block-break/explosion/piston protection.
 */
public final class StationListener implements Listener {
    private final CauldronCookingManager cauldronManager;
    private final SkilletCookingManager skilletManager;

    public StationListener(
            CauldronCookingManager cauldronManager, SkilletCookingManager skilletManager) {
        this.cauldronManager = Objects.requireNonNull(cauldronManager, "cauldronManager");
        this.skilletManager = Objects.requireNonNull(skilletManager, "skilletManager");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onRightClickAir(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (cauldronManager.handleMinigameAirClick(player)) {
            event.setCancelled(true);
            return;
        }
        if (skilletManager.handleMinigameAirClick(player)) {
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

        // CRITICAL (B-187 alchemy cauldron compatibility): never touch or cancel sneak+right-click on cauldrons.
        if (clicked.getType() == Material.WATER_CAULDRON) {
            if (player.isSneaking()) {
                return;
            }
            if (hand != EquipmentSlot.HAND) {
                if (cauldronManager.isCookingCauldron(clicked)
                        && !(cauldronManager.isIdleEmptyPot(clicked) && ItemTokenResolver.isCauldronFluidTool(event.getItem()))) {
                    event.setCancelled(true);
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
            }
            return;
        }

        if (isCampfireType(clicked.getType())) {
            Optional<PlacedSkilletRow> skillet = skilletManager.findSkilletAt(
                    clicked.getWorld(), clicked.getX(), clicked.getY(), clicked.getZ());
            if (hand != EquipmentSlot.HAND) {
                if (skillet.isPresent() || CookingItems.isIronSkillet(event.getItem())) {
                    event.setCancelled(true);
                }
                return;
            }
            ItemStack main = player.getInventory().getItemInMainHand();
            ItemStack off = player.getInventory().getItemInOffHand();
            if (skillet.isEmpty()) {
                if (CookingItems.isIronSkillet(main)) {
                    event.setCancelled(true);
                    skilletManager.placeSkillet(player, clicked, EquipmentSlot.HAND);
                    return;
                }
                if (main.getType().isAir() && CookingItems.isIronSkillet(off)) {
                    event.setCancelled(true);
                    skilletManager.placeSkillet(player, clicked, EquipmentSlot.OFF_HAND);
                    return;
                }
                return;
            }
            if (!player.isSneaking()) {
                event.setCancelled(true);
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
            return;
        }
        event.setCancelled(true);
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
        if (clearedCauldron || clearedSkillet) {
            player.sendActionBar(Component.text("希少魚の調理をキャンセルしました", NamedTextColor.YELLOW));
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        cauldronManager.refundPlayerPots(player);
        skilletManager.refundPlayerSkillets(player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCustomItemBlockPlace(BlockPlaceEvent event) {
        ItemStack inHand = event.getItemInHand();
        if (CookingItems.readIngredientId(inHand).isPresent()
                || CookingItems.readSeedCrop(inHand).isPresent()
                || CookingItems.readSeasoningType(inHand).isPresent()
                || CookingItems.isIronSkillet(inHand)
                || CookingItems.isDish(inHand)) {
            event.setCancelled(true);
            return;
        }
        Block placed = event.getBlockPlaced();
        Block below = placed.getRelative(BlockFace.DOWN);
        if (isCampfireType(below.getType())
                && skilletManager.findSkilletAt(below.getWorld(), below.getX(), below.getY(), below.getZ()).isPresent()) {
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
                player.sendActionBar(Component.text("他プレイヤーが調理中の大釜は破壊できません", NamedTextColor.RED));
            }
            return;
        }
        if (isCampfireType(block.getType())) {
            if (!skilletManager.canPlayerBreak(player, block)) {
                event.setCancelled(true);
                player.sendActionBar(Component.text("他プレイヤーの鉄フライパンが乗った焚き火は破壊できません", NamedTextColor.RED));
                return;
            }
            Block above = block.getRelative(BlockFace.UP);
            if (above.getType() == Material.WATER_CAULDRON && !cauldronManager.canPlayerBreak(player, above)) {
                event.setCancelled(true);
                player.sendActionBar(Component.text("他プレイヤーが調理中の大釜下の焚き火は破壊できません", NamedTextColor.RED));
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
        if (match == null) {
            return;
        }
        FishBonusLogic.FishEvaluation safeFish = fishEval == null ? FishBonusLogic.FishEvaluation.NONE : fishEval;
        QualityLogic.QualityResult quality = QualityLogic.evaluate(new QualityLogic.QualityInput(
                station,
                minigameSuccesses,
                soulCampfire,
                match.preferredStationMatched(),
                rankLevel,
                match.seasonings(),
                safeFish));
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
                    player.getUniqueId(),
                    player.getName(),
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
                        player.getUniqueId().toString(),
                        player.getName(),
                        1,
                        System.currentTimeMillis(),
                        false,
                        false);
            }
            bizarre = aiRecord.bizarre();
            int effectiveStars = bizarre ? 1 : quality.stars();
            List<BuffSpec> finalBuffs = bizarre
                    ? aiRecord.buffs()
                    : quality.applyToBuffs(aiRecord.buffs(), safeFish.bonusBuffs());
            boolean hasSatiety = !bizarre && finalBuffs.stream().anyMatch(BuffSpec::satiety);
            resultItem = CookingItems.createAiDish(
                    aiRecord,
                    effectiveStars,
                    servings,
                    player.getUniqueId(),
                    player.getName(),
                    safeFish,
                    finalBuffs,
                    hasSatiety);
        }

        giveOrDrop(player, resultItem);
        World world = fxLoc.getWorld();
        if (world != null) {
            if (bizarre) {
                world.spawnParticle(Particle.SMOKE, fxLoc, 12, 0.25, 0.25, 0.25, 0.03);
                world.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.85f, 0.6f);
            } else if (quality.stars() >= 3) {
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 16, 0.3, 0.3, 0.3, 0.02);
                world.spawnParticle(Particle.FLAME, fxLoc, 8, 0.2, 0.2, 0.2, 0.03);
                world.playSound(fxLoc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.3f);
            } else {
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 8, 0.25, 0.2, 0.25, 0.01);
                world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.65f, 1.4f);
            }
        }

        int stars = bizarre ? 1 : quality.stars();
        String starGlyphs = "★".repeat(stars);
        String name = standardDish != null ? standardDish.displayName() : aiRecord.displayName();
        player.sendActionBar(Component.text(
                "完成！ " + name + " [" + starGlyphs + "]",
                stars >= 3 ? NamedTextColor.GOLD : (bizarre ? NamedTextColor.DARK_PURPLE : NamedTextColor.GREEN)));

        callback.onCookComplete(new CookCompletionCallback.CookOutcome(
                kind,
                player,
                station,
                stars,
                servings,
                resultItem,
                standardDish,
                aiRecord,
                safeFish,
                match.preferredStationMatched(),
                minigameSuccesses,
                match.seasonings(),
                bizarre));
    }
}
