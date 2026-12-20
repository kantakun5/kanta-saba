package dev.fugu.cooking.station;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BossResidueTokens;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages BotW-style drop-in & right-click cauldron cooking over lit campfires,
 * floating 3D {@link ItemDisplay} ingredients, heat-bar minigame, and safe ingredient refunds.
 * Never handles or cancels sneak+right-click to stay compatible with B-187 alchemy cauldrons.
 */
public final class CauldronCookingManager {
    public static final String ENTITY_KIND_POT_ITEM = "pot_item";
    private static final long DROP_TRACK_TTL_MS = 8_000L;

    private record BlockPosKey(String world, int x, int y, int z) {}

    private record TrackedDrop(UUID throwerUuid, long createdAtMs) {}

    private static final class ActivePot {
        final BlockPosKey key;
        final CookingPotState state = new CookingPotState();
        CookingMinigameEngine.CauldronSession minigame;
        boolean instantMode;
        /** B-253: matched cauldron sub-recipe (includes legacy aged cheese), or {@code null}. */
        RecipeMatcher.CauldronSubRecipe subRecipe;
        int rankLevel = 1;
        boolean waitingForAi;
        long cookTickCounter;

        ActivePot(BlockPosKey key) {
            this.key = key;
        }
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final AiRecipeService aiRecipeService;
    private final CookCompletionCallback callback;
    private final Map<BlockPosKey, ActivePot> pots = new HashMap<>();
    private final Map<UUID, TrackedDrop> trackedDrops = new HashMap<>();
    private final Map<UUID, Long> absorbCooldowns = new HashMap<>();
    private final Map<UUID, Long> rejectedDrops = new HashMap<>();
    private BukkitTask tickTask;
    private long serverTickCounter;

    public CauldronCookingManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            AiRecipeService aiRecipeService,
            CookCompletionCallback callback) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.aiRecipeService = Objects.requireNonNull(aiRecipeService, "aiRecipeService");
        this.callback = Objects.requireNonNull(callback, "callback");
    }

    public void start() {
        cleanupOrphanEntitiesInLoadedWorlds();
        if (tickTask == null) {
            tickTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (ActivePot pot : new ArrayList<>(pots.values())) {
            refundAndClearPot(pot, null, true);
        }
        pots.clear();
        trackedDrops.clear();
        absorbCooldowns.clear();
        rejectedDrops.clear();
        cleanupOrphanEntitiesInLoadedWorlds();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class)) {
                if (isPotItemEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    public boolean isCookingCauldron(Block block) {
        if (block == null || block.getType() != Material.WATER_CAULDRON) {
            return false;
        }
        if (!(block.getBlockData() instanceof Levelled levelled) || levelled.getLevel() < 1) {
            return false;
        }
        return StationListener.isLitCampfire(block.getRelative(BlockFace.DOWN));
    }

    public boolean isIdleEmptyPot(Block block) {
        if (!isCookingCauldron(block)) {
            return false;
        }
        ActivePot pot = pots.get(keyOf(block));
        return pot == null || (pot.state.isEmpty() && !pot.state.isCooking());
    }

    /**
     * Pure read (B-243a QoL bridge): the player owns a pot that is cooking, in its minigame,
     * or waiting for AI. Iterates {@code pots} read-only ({@code computeIfAbsent} never used).
     */
    public boolean isPlayerCookingOrMinigaming(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (ActivePot pot : new ArrayList<>(pots.values())) {
            if (playerId.equals(pot.state.ownerUuid())
                    && (pot.minigame != null || pot.state.isCooking() || pot.waitingForAi)) {
                return true;
            }
        }
        return false;
    }

    /** Pure read (B-243a QoL bridge): an active or pending pot exists at this block. */
    public boolean hasActiveOrPendingPotAt(Block block) {
        if (block == null) {
            return false;
        }
        ActivePot pot = pots.get(keyOf(block));
        return pot != null
                && (!pot.state.isEmpty()
                        || pot.state.isCooking()
                        || pot.minigame != null
                        || pot.waitingForAi
                        || pot.state.ownerUuid() != null);
    }

    /**
     * Pure read (B-243a QoL bridge): an active/pending cooking cauldron, a water cauldron
     * directly above a campfire (lit or unlit, either campfire type), or that support campfire
     * itself.
     */
    public boolean isCookingCauldronOrSupport(Block block) {
        if (block == null) {
            return false;
        }
        if (hasActiveOrPendingPotAt(block)) {
            return true;
        }
        if (isWaterCauldronWithContent(block)) {
            return isCampfire(block.getRelative(BlockFace.DOWN));
        }
        return isCampfire(block) && isWaterCauldronWithContent(block.getRelative(BlockFace.UP));
    }

    private static boolean isWaterCauldronWithContent(Block block) {
        if (block == null || block.getType() != Material.WATER_CAULDRON) {
            return false;
        }
        return block.getBlockData() instanceof Levelled levelled && levelled.getLevel() >= 1;
    }

    private static boolean isCampfire(Block block) {
        return block != null
                && (block.getType() == Material.CAMPFIRE || block.getType() == Material.SOUL_CAMPFIRE);
    }

    public boolean canPlayerBreak(Player player, Block cauldronBlock) {
        if (player == null || cauldronBlock == null) {
            return true;
        }
        ActivePot pot = pots.get(keyOf(cauldronBlock));
        if (pot == null || (pot.state.isEmpty() && !pot.state.isCooking())) {
            return true;
        }
        UUID owner = pot.state.ownerUuid();
        if (owner == null || player.getUniqueId().equals(owner)) {
            return true;
        }
        return player.isOp() || player.hasPermission("fugu.cooking.admin");
    }

    public boolean handleRightClick(
            Player player, Block cauldronBlock, ItemStack held, EquipmentSlot hand) {
        if (player == null || cauldronBlock == null || player.isSneaking()) {
            return false;
        }
        if (!isCookingCauldron(cauldronBlock)) {
            return false;
        }

        BlockPosKey posKey = keyOf(cauldronBlock);
        ActivePot pot = pots.get(posKey);
        if (pot == null && ItemTokenResolver.isCauldronFluidTool(held)) {
            return false;
        }
        if (pot != null && pot.state.isEmpty() && !pot.state.isCooking() && ItemTokenResolver.isCauldronFluidTool(held)) {
            cleanupPotIfIdle(posKey, pot);
            return false;
        }
        if (pot == null) {
            pot = pots.computeIfAbsent(posKey, ActivePot::new);
        }
        CookingPotState state = pot.state;
        long nowMs = System.currentTimeMillis();

        if (state.isCooking()) {
            if (player.getUniqueId().equals(state.ownerUuid()) && pot.minigame != null && !pot.instantMode) {
                registerMinigameHit(player, pot);
            } else {
                ActionBarOutbox.show("FuguCooking", player, Component.text("現在調理中です…", NamedTextColor.YELLOW));
            }
            return true;
        }

        if (!state.isEmpty() && state.ownerUuid() != null && !player.getUniqueId().equals(state.ownerUuid())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("他のプレイヤーがこの大釜を使用中です", NamedTextColor.RED));
            return true;
        }

        Optional<ItemTokenResolver.ResolvedItem> resolvedOpt = ItemTokenResolver.resolve(held);
        if (resolvedOpt.isPresent()) {
            ItemTokenResolver.ResolvedItem resolved = resolvedOpt.get();
            // B-251: ゲートOFF時は精錬残滓を投入・消費しない（AI創作への横滑りを防ぐ）。
            if (BossResidueTokens.isBlockedWhenBossDishesDisabled(resolved.token(), config.bossDishesEnabled())) {
                StationListener.sendBossDishGateOffWarning(player, resolved.token().japaneseName());
                cleanupPotIfIdle(posKey, pot);
                return true;
            }
            // B-268: ゲートONでもレベル不足の精錬残滓は投入・消費しない。
            int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
            if (BossResidueTokens.isBlockedForLevel(resolved.token(), config.bossDishesEnabled(), harvesterLevel)) {
                StationListener.sendBossDishLockedWarning(player, resolved.token(), harvesterLevel);
                cleanupPotIfIdle(posKey, pot);
                return true;
            }
            if (CookingPotState.requiresFishGuard(resolved)) {
                if (!state.consumeValidPendingFishConfirm(player.getUniqueId(), resolved.token(), nowMs)) {
                    state.setPendingFishConfirm(
                            player.getUniqueId(),
                            resolved.token(),
                            resolved.token().japaneseName(),
                            held,
                            false,
                            nowMs);
                    StationListener.sendFishConfirmWarning(player, resolved.token().japaneseName());
                    return true;
                }
            }
            if (!state.canAdd(resolved)) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        "大釜がいっぱいです（食材最大" + CookingPotState.MAX_MAIN_INGREDIENTS
                                + "個・調味料最大" + CookingPotState.MAX_SEASONINGS + "個）",
                        NamedTextColor.RED));
                return true;
            }
            boolean refundable = player.getGameMode() != GameMode.CREATIVE;
            ItemStack snapshot = held.clone();
            snapshot.setAmount(1);
            if (refundable) {
                StationListener.consumeOneFromHand(player, hand);
            }
            addIngredientToPot(pot, cauldronBlock, player.getUniqueId(), resolved, snapshot, refundable);
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "投入: " + resolved.token().japaneseName()
                            + " (食材 " + state.mainIngredientCount() + "/" + CookingPotState.MAX_MAIN_INGREDIENTS
                            + ", 調味料 " + state.seasoningCount() + "/" + CookingPotState.MAX_SEASONINGS
                            + ") — 素手右クリックで調理",
                    NamedTextColor.AQUA));
            return true;
        }

        if (state.isEmpty()) {
            boolean opened = callback.onOpenRecipeBook(player, DishStation.CAULDRON);
            if (!opened) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        "食材をポイポイ投げ込むか手持ちで右クリックし、素手右クリックで調理！", NamedTextColor.GOLD));
            }
            cleanupPotIfIdle(posKey, pot);
            return true;
        }
        if (state.mainIngredientCount() == 0) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("メインの食材を1つ以上入れてください", NamedTextColor.RED));
            return true;
        }

        startCooking(player, cauldronBlock, pot);
        return true;
    }

    public boolean handleMinigameAirClick(Player player) {
        if (player == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        for (ActivePot pot : pots.values()) {
            if (pot.state.isCooking()
                    && uuid.equals(pot.state.ownerUuid())
                    && pot.minigame != null
                    && !pot.instantMode) {
                registerMinigameHit(player, pot);
                return true;
            }
        }
        return false;
    }

    public boolean handleShiftLeftClick(Player player, Block cauldronBlock) {
        if (player == null || cauldronBlock == null || !player.isSneaking()) {
            return false;
        }
        BlockPosKey posKey = keyOf(cauldronBlock);
        ActivePot pot = pots.get(posKey);
        if (pot == null || pot.state.isCooking()) {
            return false;
        }
        boolean hadGuard = pot.state.clearPendingFishConfirmFor(player.getUniqueId());
        if (pot.state.isEmpty()) {
            if (hadGuard) {
                ActionBarOutbox.show("FuguCooking", player, Component.text("希少魚の調理をキャンセルしました", NamedTextColor.YELLOW));
                cleanupPotIfIdle(posKey, pot);
                return true;
            }
            return false;
        }
        UUID owner = pot.state.ownerUuid();
        boolean isOwner = owner == null || player.getUniqueId().equals(owner);
        if (!isOwner && !player.isOp() && !player.hasPermission("fugu.cooking.admin")) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("他のプレイヤーが投入した食材は取り出せません", NamedTextColor.RED));
            return true;
        }
        refundAndClearPot(pot, player, false);
        pots.remove(posKey);
        ActionBarOutbox.show("FuguCooking", player, Component.text("大釜の食材をすべて取り出しました", NamedTextColor.YELLOW));
        return true;
    }

    public void onDropItem(PlayerDropItemEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }
        Item item = event.getItemDrop();
        if (DropAbsorptionLogic.hasRejectedTag(item)) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (ItemTokenResolver.resolve(stack).isEmpty()) {
            return;
        }
        trackedDrops.put(item.getUniqueId(), new TrackedDrop(event.getPlayer().getUniqueId(), System.currentTimeMillis()));
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (Entity entity : event.getEntities()) {
            if (!isPotItemEntity(entity)) {
                continue;
            }
            Location loc = entity.getLocation();
            BlockPosKey key = new BlockPosKey(worldName, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
            ActivePot pot = pots.get(key);
            if (pot == null || !pot.state.displayEntityUuids().contains(entity.getUniqueId())) {
                entity.remove();
            }
        }
        for (ActivePot pot : new ArrayList<>(pots.values())) {
            if (worldName.equals(pot.key.world())
                    && (pot.key.x() >> 4) == cx
                    && (pot.key.z() >> 4) == cz
                    && !pot.state.isEmpty()) {
                ensurePotIngredientDisplays(world, pot);
            }
        }
    }

    public void removeOrRefundAt(World world, int x, int y, int z, Player actor) {
        if (world == null) {
            return;
        }
        BlockPosKey key = new BlockPosKey(world.getName(), x, y, z);
        ActivePot pot = pots.remove(key);
        if (pot != null) {
            refundAndClearPot(pot, actor, true);
        }
    }

    public void refundPlayerPots(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        Iterator<Map.Entry<BlockPosKey, ActivePot>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, ActivePot> entry = it.next();
            ActivePot pot = entry.getValue();
            pot.state.clearPendingFishConfirmFor(uuid);
            if (uuid.equals(pot.state.ownerUuid())) {
                refundAndClearPot(pot, player, true);
                it.remove();
            } else if (pot.state.isEmpty()) {
                it.remove();
            }
        }
    }

    public boolean clearPendingFishGuard(Player player) {
        if (player == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        boolean cleared = false;
        Iterator<Map.Entry<BlockPosKey, ActivePot>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, ActivePot> entry = it.next();
            ActivePot pot = entry.getValue();
            if (pot.state.clearPendingFishConfirmFor(uuid)) {
                cleared = true;
            }
            if (!pot.state.isCooking() && pot.state.isEmpty() && pot.state.validPendingFishConfirm(null, System.currentTimeMillis()).isEmpty()) {
                it.remove();
            }
        }
        return cleared;
    }

    private void tick() {
        serverTickCounter++;
        long nowMs = System.currentTimeMillis();
        if (serverTickCounter % 200L == 0L) {
            DropAbsorptionLogic.pruneExpired(absorbCooldowns, nowMs);
            DropAbsorptionLogic.pruneExpired(rejectedDrops, nowMs);
        }
        Set<UUID> handledThisTick = new HashSet<>();
        scanTrackedDrops(nowMs, handledThisTick);
        scanNearbyDroppedItems(nowMs, handledThisTick);

        Iterator<Map.Entry<BlockPosKey, ActivePot>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, ActivePot> entry = it.next();
            BlockPosKey key = entry.getKey();
            ActivePot pot = entry.getValue();
            World world = plugin.getServer().getWorld(key.world());
            if (world == null || !world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
                continue;
            }
            Block block = world.getBlockAt(key.x(), key.y(), key.z());
            if (!isCookingCauldron(block)) {
                refundAndClearPot(pot, null, true);
                it.remove();
                continue;
            }

            animateFloatingIngredients(world, key, pot);
            if (!pot.state.isCooking()) {
                if (pot.state.isEmpty() && pot.state.validPendingFishConfirm(null, nowMs).isEmpty()) {
                    it.remove();
                }
                continue;
            }

            tickActiveCook(world, block, key, pot, nowMs, it);
        }
    }

    private void tickActiveCook(
            World world,
            Block block,
            BlockPosKey key,
            ActivePot pot,
            long nowMs,
            Iterator<Map.Entry<BlockPosKey, ActivePot>> it) {
        pot.cookTickCounter++;
        Location fxLoc = new Location(world, key.x() + 0.5, key.y() + 0.92, key.z() + 0.5);
        if (pot.cookTickCounter % 2 == 0) {
            world.spawnParticle(Particle.BUBBLE_POP, fxLoc, 3, 0.2, 0.05, 0.2, 0.01);
            world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fxLoc.clone().add(0, 0.2, 0), 1, 0.1, 0.08, 0.1, 0.01);
        }
        if (pot.cookTickCounter % 8 == 0) {
            world.playSound(fxLoc, Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 0.45f, 1.15f);
        }

        Player owner = plugin.getServer().getPlayer(pot.state.ownerUuid());
        if (owner == null || !owner.isOnline()) {
            refundAndClearPot(pot, null, true);
            it.remove();
            return;
        }

        long elapsedMs = Math.max(0L, nowMs - pot.state.startedAtMs());
        if (pot.subRecipe != null) {
            String label = "aged_cheese".equals(pot.subRecipe.id())
                    ? "熟成チーズを発酵中…"
                    : pot.subRecipe.output().displayName() + "を仕込み中…";
            ActionBarOutbox.show("FuguCooking", owner, Component.text(label, NamedTextColor.GOLD));
            if (elapsedMs >= pot.subRecipe.simmerMs()) {
                completePotCooking(owner, block, pot);
                it.remove();
            }
            return;
        }

        if (pot.instantMode) {
            if (awaitingAi(owner, pot)) {
                return;
            }
            completePotCooking(owner, block, pot);
            it.remove();
            return;
        }

        pot.minigame.tick(serverTickCounter, elapsedMs);
        if (!pot.minigame.isFinished()) {
            ActionBarOutbox.show("FuguCooking", owner, Component.text(pot.minigame.renderActionBar(), NamedTextColor.GOLD));
            return;
        }

        if (awaitingAi(owner, pot)) {
            return;
        }
        completePotCooking(owner, block, pot);
        it.remove();
    }

    private boolean awaitingAi(Player owner, ActivePot pot) {
        CompletableFuture<AiRecipeRecord> future = pot.state.aiFuture();
        if (future != null && !future.isDone()) {
            pot.waitingForAi = true;
            ActionBarOutbox.show("FuguCooking", owner, Component.text("仕上げ中… AIが料理名と風味を考案中！", NamedTextColor.AQUA));
            return true;
        }
        return false;
    }

    private void registerMinigameHit(Player player, ActivePot pot) {
        CookingMinigameEngine.CauldronHitResult result = pot.minigame.registerClick(serverTickCounter);
        Location fxLoc = player.getLocation();
        if (result.hit()) {
            player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.45f);
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "★ ナイス火加減！ (" + result.hits() + "/" + CookingMinigameEngine.CAULDRON_MAX_HITS + ")",
                    NamedTextColor.GREEN));
        } else {
            player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.55f, 0.8f);
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "火加減が少しズレた！ (" + result.hits() + "/" + CookingMinigameEngine.CAULDRON_MAX_HITS + ")",
                    NamedTextColor.YELLOW));
        }
        if (result.finished()) {
            CompletableFuture<AiRecipeRecord> future = pot.state.aiFuture();
            if (future == null || future.isDone()) {
                World world = plugin.getServer().getWorld(pot.key.world());
                if (world != null) {
                    Block block = world.getBlockAt(pot.key.x(), pot.key.y(), pot.key.z());
                    completePotCooking(player, block, pot);
                    pots.remove(pot.key);
                }
            }
        }
    }

    private void startCooking(Player player, Block cauldronBlock, ActivePot pot) {
        // B-251: ゲートOFF時は精錬残滓を含む状態で調理を開始しない（食材は大釜に残す）。
        if (BossResidueTokens.containsBlockedWhenBossDishesDisabled(pot.state.tokens(), config.bossDishesEnabled())) {
            StationListener.sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(pot.state.tokens())
                            .map(t -> t.japaneseName()).orElse(""));
            return;
        }
        boolean soul = StationListener.isSoulCampfire(cauldronBlock.getRelative(BlockFace.DOWN));
        // B-268: 精錬残滓を含む場合は解禁済みボス料理への一致が必須（AI創作で消費させない）。
        int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
        RecipeMatcher.MatchResult match = RecipeMatcher.match(
                DishStation.CAULDRON, pot.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
        if (BossResidueTokens.isRefinedStartBlocked(
                pot.state.tokens(), config.bossDishesEnabled(), harvesterLevel, match)) {
            StationListener.sendRefinedResidueStartBlockedWarning(
                    player, pot.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
            return;
        }
        FishBonusLogic.FishEvaluation fishEval = FishBonusLogic.evaluate(
                pot.state.fishInputs(), match.dish().orElse(null));
        CompletableFuture<AiRecipeRecord> aiFuture = null;
        if (match.isAiCustom()) {
            AiRecipeRequest req = AiRecipeRequest.from(DishStation.CAULDRON, pot.state.tokens(), fishEval);
            aiFuture = aiRecipeService.getOrGenerateAsync(player.getUniqueId(), player.getName(), req);
        }

        long nowMs = System.currentTimeMillis();
        int rankLevel = 1;
        boolean minigameEnabled = true;
        try {
            CookingDatabase.ProfileRow profile = database.getOrCreateProfile(player.getUniqueId(), nowMs);
            rankLevel = profile.rankLevel();
            minigameEnabled = profile.minigameEnabled();
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load profile for cauldron cook", ex);
        }

        pot.state.beginCooking(
                player.getUniqueId(),
                player.getName(),
                nowMs,
                soul,
                match,
                fishEval,
                aiFuture);
        pot.rankLevel = rankLevel;
        pot.subRecipe = match.cauldronSubRecipe().orElse(null);
        pot.instantMode = !minigameEnabled;
        pot.waitingForAi = false;
        pot.cookTickCounter = 0L;
        pot.minigame = (!pot.instantMode && pot.subRecipe == null)
                ? new CookingMinigameEngine.CauldronSession(soul, serverTickCounter)
                : null;

        Location fxLoc = cauldronBlock.getLocation().add(0.5, 0.9, 0.5);
        cauldronBlock.getWorld().playSound(fxLoc, Sound.ITEM_BUCKET_EMPTY, 0.7f, 1.1f);
        if (pot.instantMode && pot.subRecipe == null && (aiFuture == null || aiFuture.isDone())) {
            completePotCooking(player, cauldronBlock, pot);
            pots.remove(pot.key);
        }
    }

    private void completePotCooking(Player player, Block cauldronBlock, ActivePot pot) {
        // B-304: クリア前に練習素材使用を捕捉する（複数皿・副産物を含む全完成スタックへ伝播）。
        boolean trialIngredientUsed = pot.state.hasTrialIngredient();
        removeDisplayEntities(pot.state);
        pot.state.clearIngredients();

        RecipeMatcher.MatchResult match = pot.state.matchResult();
        FishBonusLogic.FishEvaluation fishEval = pot.state.fishEvaluation();
        CompletableFuture<AiRecipeRecord> aiFuture = pot.state.aiFuture();
        boolean soul = pot.state.isSoulCampfire();
        int successes;
        if (pot.subRecipe != null) {
            successes = 0;
        } else if (pot.instantMode) {
            successes = ThreadLocalRandom.current().nextInt(2);
        } else {
            successes = pot.minigame == null ? 0 : pot.minigame.hits();
        }
        int rankLevel = pot.rankLevel;
        RecipeMatcher.CauldronSubRecipe subRecipe = pot.subRecipe;
        pot.state.resetCookingState();
        pot.minigame = null;
        pot.subRecipe = null;

        Location fxLoc = cauldronBlock.getLocation().add(0.5, 0.95, 0.5);
        if (match != null && match.isCauldronSubRecipe()) {
            // Fall back to the legacy aged-cheese entry if the stored entry is somehow absent.
            RecipeMatcher.CauldronSubRecipe recipe = subRecipe != null
                    ? subRecipe
                    : match.cauldronSubRecipe().orElse(null);
            IngredientId output = recipe != null ? recipe.output() : IngredientId.AGED_CHEESE;
            int outputCount = recipe != null ? recipe.outputCount() : 2;
            boolean agedCheese = recipe == null || "aged_cheese".equals(recipe.id());
            ItemStack result = CookingItems.createIngredient(output, outputCount);
            // B-304: 副レシピ完成品（＋返却バケツを含む全スタック）へ練習タグを伝播する。
            CookingItems.stampTrialKitIfNeeded(result, trialIngredientUsed);
            StationListener.giveOrDrop(player, result);
            boolean bucketReturned = recipe == null || recipe.consumesMilkBucket();
            if (bucketReturned) {
                ItemStack bucket = new ItemStack(Material.BUCKET, 1);
                CookingItems.stampTrialKitIfNeeded(bucket, trialIngredientUsed);
                StationListener.giveOrDrop(player, bucket);
            }
            cauldronBlock.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 10, 0.25, 0.2, 0.25, 0.0);
            cauldronBlock.getWorld().playSound(fxLoc, Sound.BLOCK_BREWING_STAND_BREW, 0.9f, 1.15f);
            String doneLabel = agedCheese
                    ? "★ 熟成チーズ ×2 と空バケツが完成しました！"
                    : "★ " + output.displayName() + " ×" + outputCount + " が完成しました！"
                            + (bucketReturned ? "（空バケツ返却）" : "");
            ActionBarOutbox.show("FuguCooking", player, Component.text(doneLabel, NamedTextColor.GOLD));
            callback.onCookComplete(new CookCompletionCallback.CookOutcome(
                    agedCheese
                            ? CookCompletionCallback.OutcomeKind.AGED_CHEESE
                            : CookCompletionCallback.OutcomeKind.CAULDRON_SUB_RECIPE,
                    player,
                    DishStation.CAULDRON,
                    1,
                    1,
                    result,
                    null,
                    null,
                    fishEval,
                    true,
                    0,
                    match.seasonings(),
                    false));
            return;
        }

        StationListener.completeCookingOutcome(
                plugin,
                config,
                callback,
                player,
                DishStation.CAULDRON,
                fxLoc,
                match,
                fishEval,
                aiFuture,
                successes,
                soul,
                rankLevel,
                trialIngredientUsed);
    }

    private void scanTrackedDrops(long nowMs, Set<UUID> handledThisTick) {
        if (trackedDrops.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, TrackedDrop>> it = new ArrayList<>(trackedDrops.entrySet()).iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TrackedDrop> entry = it.next();
            UUID itemUuid = entry.getKey();
            if (nowMs - entry.getValue().createdAtMs() > DROP_TRACK_TTL_MS) {
                trackedDrops.remove(itemUuid);
                continue;
            }
            Entity entity = plugin.getServer().getEntity(itemUuid);
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                trackedDrops.remove(itemUuid);
                continue;
            }
            if (DropAbsorptionLogic.hasRejectedTag(item) || rejectedDrops.containsKey(itemUuid)) {
                trackedDrops.remove(itemUuid);
                continue;
            }
            Block cauldron = findNearbyCookingCauldron(item.getLocation());
            if (cauldron != null) {
                tryAbsorbDroppedItem(item, entry.getValue().throwerUuid(), cauldron, nowMs, handledThisTick);
                if (!item.isValid() || item.isDead()) {
                    trackedDrops.remove(itemUuid);
                }
            }
        }
    }

    private void scanNearbyDroppedItems(long nowMs, Set<UUID> handledThisTick) {
        if (pots.isEmpty()) {
            return;
        }
        for (ActivePot pot : new ArrayList<>(pots.values())) {
            if (pot.state.isCooking()) {
                continue;
            }
            World world = plugin.getServer().getWorld(pot.key.world());
            if (world == null || !world.isChunkLoaded(pot.key.x() >> 4, pot.key.z() >> 4)) {
                continue;
            }
            Block cauldron = world.getBlockAt(pot.key.x(), pot.key.y(), pot.key.z());
            if (!isCookingCauldron(cauldron)) {
                continue;
            }
            Location center = new Location(world, pot.key.x() + 0.5, pot.key.y() + 0.75, pot.key.z() + 0.5);
            for (Entity entity : world.getNearbyEntities(center, 0.75, 0.85, 0.75)) {
                if (entity instanceof Item item && item.isValid() && !item.isDead()) {
                    UUID thrower = item.getThrower();
                    if (thrower == null) {
                        TrackedDrop tracked = trackedDrops.get(item.getUniqueId());
                        thrower = tracked == null ? pot.state.ownerUuid() : tracked.throwerUuid();
                    }
                    tryAbsorbDroppedItem(item, thrower, cauldron, nowMs, handledThisTick);
                }
            }
        }
    }

    private Block findNearbyCookingCauldron(Location loc) {
        Block at = loc.getBlock();
        if (isCookingCauldron(at) && isWithinCauldronRim(loc, at)) {
            return at;
        }
        Block below = at.getRelative(BlockFace.DOWN);
        if (isCookingCauldron(below) && isWithinCauldronRim(loc, below)) {
            return below;
        }
        return null;
    }

    private static boolean isWithinCauldronRim(Location loc, Block block) {
        double dx = Math.abs(loc.getX() - (block.getX() + 0.5));
        double dz = Math.abs(loc.getZ() - (block.getZ() + 0.5));
        double dy = loc.getY() - block.getY();
        return dx <= 0.65 && dz <= 0.65 && dy >= 0.05 && dy <= 1.25;
    }

    private boolean tryAbsorbDroppedItem(
            Item itemEntity, UUID throwerUuid, Block cauldron, long nowMs, Set<UUID> handledThisTick) {
        if (itemEntity == null || !itemEntity.isValid() || itemEntity.isDead()) {
            return false;
        }
        ItemStack stack = itemEntity.getItemStack();
        UUID itemUuid = itemEntity.getUniqueId();
        if (!DropAbsorptionLogic.canProcessDrop(
                itemUuid,
                itemEntity.isValid(),
                itemEntity.isDead(),
                stack.getAmount(),
                DropAbsorptionLogic.hasRejectedTag(itemEntity),
                handledThisTick,
                rejectedDrops,
                absorbCooldowns,
                nowMs)) {
            return false;
        }
        Optional<ItemTokenResolver.ResolvedItem> resolvedOpt = ItemTokenResolver.resolve(stack);
        if (resolvedOpt.isEmpty()) {
            return false;
        }
        ItemTokenResolver.ResolvedItem resolved = resolvedOpt.get();
        // B-251: ゲートOFF時は精錬残滓ドロップを吸収・消費しない（地面に残す）。
        if (BossResidueTokens.isBlockedWhenBossDishesDisabled(resolved.token(), config.bossDishesEnabled())) {
            absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
            Player gateThrower = throwerUuid == null ? null : plugin.getServer().getPlayer(throwerUuid);
            if (gateThrower != null && gateThrower.isOnline()) {
                StationListener.sendBossDishGateOffWarning(gateThrower, resolved.token().japaneseName());
            }
            return false;
        }
        // B-268: レベル不足の精錬残滓ドロップは吸収・消費せず地面に残す（投げ主/釜所有者で判定）。
        {
            BlockPosKey existingKey = keyOf(cauldron);
            ActivePot existingPot = pots.get(existingKey);
            UUID effectiveUuid = throwerUuid != null ? throwerUuid
                    : (existingPot != null ? existingPot.state.ownerUuid() : null);
            int level = BossDishLevels.harvesterChefLevel(effectiveUuid);
            if (BossResidueTokens.isBlockedForLevel(resolved.token(), config.bossDishesEnabled(), level)) {
                absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
                Player throwerPlayer = throwerUuid == null ? null : plugin.getServer().getPlayer(throwerUuid);
                if (throwerPlayer != null && throwerPlayer.isOnline()) {
                    StationListener.sendBossDishLockedWarning(throwerPlayer, resolved.token(), level);
                }
                return false;
            }
        }
        BlockPosKey key = keyOf(cauldron);
        ActivePot pot = pots.computeIfAbsent(key, ActivePot::new);
        if (pot.state.isCooking()) {
            return false;
        }
        if (!pot.state.isEmpty()
                && pot.state.ownerUuid() != null
                && throwerUuid != null
                && !throwerUuid.equals(pot.state.ownerUuid())) {
            DropAbsorptionLogic.markDropRejected(
                    itemEntity, cauldron.getX(), cauldron.getZ(), rejectedDrops, trackedDrops, nowMs);
            return false;
        }

        Player thrower = throwerUuid == null ? null : plugin.getServer().getPlayer(throwerUuid);
        if (CookingPotState.requiresFishGuard(resolved)) {
            if (thrower != null && thrower.isOnline()) {
                Map<Integer, ItemStack> leftover = thrower.getInventory().addItem(stack.clone());
                if (leftover.isEmpty()) {
                    itemEntity.remove();
                    trackedDrops.remove(itemUuid);
                } else {
                    int remCount = leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
                    if (remCount > 0 && remCount < stack.getAmount()) {
                        ItemStack remaining = stack.clone();
                        remaining.setAmount(remCount);
                        itemEntity.setItemStack(remaining);
                    }
                    DropAbsorptionLogic.markDropRejected(
                            itemEntity, cauldron.getX(), cauldron.getZ(), rejectedDrops, trackedDrops, nowMs);
                }
                pot.state.setPendingFishConfirm(
                        thrower.getUniqueId(),
                        resolved.token(),
                        resolved.token().japaneseName(),
                        stack.clone(),
                        true,
                        nowMs);
                StationListener.sendFishConfirmWarning(thrower, resolved.token().japaneseName());
                return true;
            }
            DropAbsorptionLogic.markDropRejected(
                    itemEntity, cauldron.getX(), cauldron.getZ(), rejectedDrops, trackedDrops, nowMs);
            cleanupPotIfIdle(key, pot);
            return false;
        }

        if (!pot.state.canAdd(resolved)) {
            absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
            if (thrower != null && thrower.isOnline()) {
                ActionBarOutbox.show("FuguCooking", thrower, Component.text("大釜がいっぱいです（食材5個・調味料2個まで）", NamedTextColor.RED));
            }
            return false;
        }

        int currentAmount = stack.getAmount();
        if (currentAmount <= 0) {
            return false;
        }
        ItemStack snapshot = stack.clone();
        snapshot.setAmount(1);
        if (currentAmount > 1) {
            ItemStack remaining = stack.clone();
            remaining.setAmount(currentAmount - 1);
            itemEntity.setItemStack(remaining);
            absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.STACK_ABSORB_COOLDOWN_MS);
        } else {
            itemEntity.remove();
            trackedDrops.remove(itemUuid);
            absorbCooldowns.remove(itemUuid);
        }

        UUID owner = throwerUuid != null ? throwerUuid : pot.state.ownerUuid();
        addIngredientToPot(pot, cauldron, owner, resolved, snapshot, true);
        if (thrower != null && thrower.isOnline()) {
            ActionBarOutbox.show("FuguCooking", thrower, Component.text(
                    "ポイッ！ " + resolved.token().japaneseName()
                            + " (" + pot.state.mainIngredientCount() + "/" + CookingPotState.MAX_MAIN_INGREDIENTS + ")",
                    NamedTextColor.AQUA));
        }
        return true;
    }

    private void addIngredientToPot(
            ActivePot pot,
            Block cauldron,
            UUID ownerUuid,
            ItemTokenResolver.ResolvedItem resolved,
            ItemStack snapshot,
            boolean refundable) {
        if (pot.state.ownerUuid() == null && ownerUuid != null) {
            pot.state.setOwnerUuid(ownerUuid);
        }
        // B-304: 元スタックの PDC がトークン化で消える前に練習タグを捕捉する。
        if (CookingItems.hasTrialKitTag(snapshot)) {
            pot.state.noteTrialIngredientUsed();
        }
        int index = pot.state.totalCount();
        ItemDisplay display = spawnPotIngredientDisplay(cauldron, snapshot, pot.key, index);
        pot.state.addIngredient(resolved, snapshot, refundable, display.getUniqueId());
        Location fxLoc = cauldron.getLocation().add(0.5, 0.85, 0.5);
        World world = cauldron.getWorld();
        world.playSound(fxLoc, Sound.ENTITY_GENERIC_SPLASH, 0.45f, 1.35f);
        world.spawnParticle(Particle.BUBBLE_POP, fxLoc, 6, 0.18, 0.05, 0.18, 0.02);
    }

    private ItemDisplay spawnPotIngredientDisplay(
            Block cauldron, ItemStack snapshot, BlockPosKey key, int index) {
        double angle = index * 1.1;
        double radius = 0.16;
        Location loc = new Location(
                cauldron.getWorld(),
                cauldron.getX() + 0.5 + Math.cos(angle) * radius,
                cauldron.getY() + 0.86,
                cauldron.getZ() + 0.5 + Math.sin(angle) * radius);
        String ref = key.world() + ":" + key.x() + ":" + key.y() + ":" + key.z();
        return cauldron.getWorld().spawn(loc, ItemDisplay.class, d -> {
            d.setItemStack(snapshot.clone());
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setPersistent(false);
            d.setInvulnerable(true);
            d.setViewRange(0.75f);
            d.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f((float) (Math.PI / 2.0), 1f, 0f, 0f),
                    new Vector3f(0.36f, 0.36f, 0.36f),
                    new AxisAngle4f()));
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, ENTITY_KIND_POT_ITEM);
            pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, ref);
        });
    }

    private void animateFloatingIngredients(World world, BlockPosKey key, ActivePot pot) {
        List<CookingPotState.AddedIngredient> items = pot.state.ingredients();
        if (items.isEmpty()) {
            return;
        }
        double speed = pot.state.isCooking() ? 0.14 : 0.06;
        double baseAngle = serverTickCounter * speed;
        for (int i = 0; i < items.size(); i++) {
            UUID id = items.get(i).displayEntityUuid();
            if (id == null) {
                continue;
            }
            Entity entity = plugin.getServer().getEntity(id);
            if (!(entity instanceof ItemDisplay display) || !display.isValid()) {
                continue;
            }
            double orbit = baseAngle + (i * (2.0 * Math.PI / Math.max(1, items.size())));
            double radius = items.size() == 1 ? 0.0 : 0.16;
            double bob = Math.sin(serverTickCounter * 0.25 + i) * 0.035;
            Location nextLoc = new Location(
                    world,
                    key.x() + 0.5 + Math.cos(orbit) * radius,
                    key.y() + 0.85 + bob,
                    key.z() + 0.5 + Math.sin(orbit) * radius);
            nextLoc.setYaw((float) Math.toDegrees(orbit));
            display.teleport(nextLoc);
        }
    }

    private void ensurePotIngredientDisplays(World world, ActivePot pot) {
        Block cauldron = world.getBlockAt(pot.key.x(), pot.key.y(), pot.key.z());
        if (!isCookingCauldron(cauldron)) {
            return;
        }
        List<CookingPotState.AddedIngredient> items = pot.state.ingredients();
        List<CookingPotState.AddedIngredient> rebuilt = null;
        for (int i = 0; i < items.size(); i++) {
            CookingPotState.AddedIngredient ing = items.get(i);
            Entity existing = ing.displayEntityUuid() == null ? null : plugin.getServer().getEntity(ing.displayEntityUuid());
            if (existing instanceof ItemDisplay d && d.isValid()) {
                continue;
            }
            if (rebuilt == null) {
                rebuilt = new ArrayList<>(items);
            }
            ItemStack visualStack = ing.returnSnapshot() != null
                    ? ing.returnSnapshot().clone()
                    : new ItemStack(Material.PAPER, 1);
            ItemDisplay spawned = spawnPotIngredientDisplay(cauldron, visualStack, pot.key, i);
            rebuilt.set(i, new CookingPotState.AddedIngredient(
                    ing.resolved(), ing.returnSnapshot(), ing.refundable(), spawned.getUniqueId()));
        }
        if (rebuilt != null) {
            pot.state.clearIngredients();
            for (CookingPotState.AddedIngredient ing : rebuilt) {
                pot.state.addIngredient(ing.resolved(), ing.returnSnapshot(), ing.refundable(), ing.displayEntityUuid());
            }
        }
    }

    private void refundAndClearPot(ActivePot pot, Player preferredRecipient, boolean allowNaturalDrop) {
        removeDisplayEntities(pot.state);
        List<ItemStack> refunds = pot.state.refundSnapshots();
        Player target = pot.state.ownerUuid() != null
                ? plugin.getServer().getPlayer(pot.state.ownerUuid())
                : preferredRecipient;
        World world = plugin.getServer().getWorld(pot.key.world());
        Location dropLoc = world == null
                ? null
                : new Location(world, pot.key.x() + 0.5, pot.key.y() + 1.0, pot.key.z() + 0.5);
        for (ItemStack item : refunds) {
            if (target != null && target.isOnline()) {
                StationListener.giveOrDrop(target, item);
            } else if (allowNaturalDrop && dropLoc != null && world.isChunkLoaded(pot.key.x() >> 4, pot.key.z() >> 4)) {
                world.dropItemNaturally(dropLoc, item);
            }
        }
        pot.state.clearIngredients();
        pot.state.clearPendingFishConfirm();
        pot.state.resetCookingState();
        pot.minigame = null;
        pot.subRecipe = null;
    }

    private void removeDisplayEntities(CookingPotState state) {
        for (UUID uuid : state.displayEntityUuids()) {
            Entity entity = plugin.getServer().getEntity(uuid);
            if (entity != null) {
                entity.remove();
            }
        }
    }

    private void cleanupPotIfIdle(BlockPosKey key, ActivePot pot) {
        if (!pot.state.isCooking()
                && pot.state.isEmpty()
                && pot.state.validPendingFishConfirm(null, System.currentTimeMillis()).isEmpty()) {
            pots.remove(key);
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class)) {
                if (isPotItemEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    /** Pure read (B-243a QoL bridge): whether this entity is a floating pot ingredient display. */
    public static boolean isPotItemEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_POT_ITEM.equals(kind);
    }

    private static BlockPosKey keyOf(Block block) {
        return new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }
}
