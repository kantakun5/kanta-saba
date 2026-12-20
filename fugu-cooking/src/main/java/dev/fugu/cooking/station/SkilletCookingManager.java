package dev.fugu.cooking.station;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BossResidueTokens;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.farming.CropLogic;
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
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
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
 * Manages SQLite-persisted 3D iron skillets placed over lit campfires, ingredient displays,
 * upward mouse-pitch flick flambé minigames, parabolic 360-degree airborne flips, and safe recovery.
 */
public final class SkilletCookingManager {
    public static final String ENTITY_KIND_SKILLET = "skillet";
    public static final String ENTITY_KIND_SKILLET_ITEM = "skillet_item";
    private static final long DROP_TRACK_TTL_MS = 8_000L;
    private static final long TOSS_ANIMATION_MS = 600L;
    private static final long PITCH_WINDOW_MS = 220L;

    private record BlockPosKey(String world, int x, int y, int z) {}

    private record TrackedDrop(UUID throwerUuid, long createdAtMs) {}

    private static final class PitchTracker {
        float peakPitch;
        long peakUpdatedMs;

        PitchTracker(float pitch, long nowMs) {
            this.peakPitch = pitch;
            this.peakUpdatedMs = nowMs;
        }
    }

    private static final class SkilletRuntime {
        final PlacedSkilletRow row;
        final CookingPotState state = new CookingPotState();
        UUID displayUuid;
        UUID interactionUuid;
        CookingMinigameEngine.SkilletSession minigame;
        boolean instantMode;
        int rankLevel = 1;
        long tossAnimStartMs = -1L;
        boolean waitingForAi;
        long cookTickCounter;

        SkilletRuntime(PlacedSkilletRow row) {
            this.row = row;
        }
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final AiRecipeService aiRecipeService;
    private final CookCompletionCallback callback;
    private final Map<String, SkilletRuntime> runtimesById = new HashMap<>();
    private final Map<BlockPosKey, String> idByPos = new HashMap<>();
    private final Map<UUID, TrackedDrop> trackedDrops = new HashMap<>();
    private final Map<UUID, Long> absorbCooldowns = new HashMap<>();
    private final Map<UUID, Long> rejectedDrops = new HashMap<>();
    private final Map<UUID, PitchTracker> pitchTrackers = new HashMap<>();
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private BukkitTask tickTask;
    private long serverTickCounter;

    public SkilletCookingManager(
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
        runtimesById.clear();
        idByPos.clear();
        try {
            for (PlacedSkilletRow row : database.listAllSkillets()) {
                runtimesById.put(row.id(), new SkilletRuntime(row));
                idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
            }
            loadedSuccessfully = true;
            loadGeneration++;
        } catch (SQLException ex) {
            loadedSuccessfully = false;
            plugin.getLogger().log(Level.WARNING, "Failed to load placed_skillets from database", ex);
        }

        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            World world = plugin.getServer().getWorld(runtime.row.world());
            if (world != null && world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                syncLoadedSkillet(world, runtime);
            }
        }
        if (tickTask == null) {
            tickTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            refundUnfinishedIngredients(runtime, null, true);
            removeVisualsOnly(runtime);
        }
        cleanupOrphanEntitiesInLoadedWorlds();
        runtimesById.clear();
        idByPos.clear();
        trackedDrops.clear();
        absorbCooldowns.clear();
        rejectedDrops.clear();
        pitchTrackers.clear();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class)) {
                if (isSkilletRelatedEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    public int clearAllSkillets() {
        List<SkilletRuntime> snapshot = new ArrayList<>(runtimesById.values());
        int removed = 0;
        for (SkilletRuntime runtime : snapshot) {
            if (removeSkilletRuntime(runtime, null, false, true)) {
                removed++;
            }
        }
        cleanupOrphanEntitiesInLoadedWorlds();
        return removed;
    }

    /** B-243a QoL bridge pure reads. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public long loadGeneration() {
        return loadGeneration;
    }

    /** Pure read: the player owns a skillet session that is cooking or in its minigame. */
    public boolean isPlayerMinigaming(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (SkilletRuntime runtime : runtimesById.values()) {
            if (playerId.equals(runtime.state.ownerUuid())
                    && (runtime.minigame != null || runtime.state.isCooking())) {
                return true;
            }
        }
        return false;
    }

    public Optional<String> resolveSkilletId(Entity entity) {
        if (!isSkilletRelatedEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? Optional.empty() : Optional.of(id);
    }

    public Optional<PlacedSkilletRow> findSkilletAt(World world, int x, int y, int z) {
        if (world == null) {
            return Optional.empty();
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        if (id == null) {
            return Optional.empty();
        }
        SkilletRuntime runtime = runtimesById.get(id);
        return runtime == null ? Optional.empty() : Optional.of(runtime.row);
    }

    /** B-304: 広場公共設備（システム所有者）のフライパンか。 */
    public static boolean isPlazaOwnedSkillet(PlacedSkilletRow row) {
        return row != null && AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString().equals(row.ownerUuid());
    }

    /**
     * B-304: 広場公共設備シード用の冪等登録。既存ランタイムがあればビジュアルのみ同期し、
     * 無ければ DB 行（呼び出し側で保存確定済み）からランタイム＋フライパン3Dビジュアルを生成する。
     * 同一座標に別 ID のランタイムがある場合は上書きせず {@code false}。
     */
    public boolean registerPublicSkillet(PlacedSkilletRow row, World world) {
        if (row == null || world == null) {
            return false;
        }
        BlockPosKey posKey = new BlockPosKey(row.world(), row.x(), row.y(), row.z());
        String existingId = idByPos.get(posKey);
        if (existingId != null && !existingId.equals(row.id())) {
            return false;
        }
        SkilletRuntime runtime = runtimesById.get(row.id());
        if (runtime == null) {
            runtime = new SkilletRuntime(row);
            runtimesById.put(row.id(), runtime);
            idByPos.put(posKey, row.id());
        }
        ensureVisuals(world, runtime);
        return true;
    }

    public boolean canPlayerBreak(Player player, Block campfireBlock) {
        if (player == null || campfireBlock == null) {
            return true;
        }
        Optional<PlacedSkilletRow> rowOpt = findSkilletAt(
                campfireBlock.getWorld(), campfireBlock.getX(), campfireBlock.getY(), campfireBlock.getZ());
        if (rowOpt.isEmpty()) {
            return true;
        }
        PlacedSkilletRow row = rowOpt.get();
        // B-304: 広場公共設備は一般プレイヤー（OP含む）の破壊・回収対象外。
        if (isPlazaOwnedSkillet(row)) {
            return false;
        }
        if (player.isOp() || player.hasPermission("fugu.cooking.admin")) {
            return true;
        }
        if (!player.getUniqueId().toString().equals(row.ownerUuid())) {
            return false;
        }
        SkilletRuntime runtime = runtimesById.get(row.id());
        if (runtime != null && !runtime.state.isEmpty() && runtime.state.ownerUuid() != null
                && !player.getUniqueId().equals(runtime.state.ownerUuid())) {
            return false;
        }
        return true;
    }

    public boolean placeSkillet(Player player, Block campfireBlock, EquipmentSlot hand) {
        if (player == null || campfireBlock == null) {
            return false;
        }
        World world = campfireBlock.getWorld();
        if (CropLogic.isRaidWorld(world.getName())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("レイドワールドでは鉄フライパンを設置できません", NamedTextColor.RED));
            return false;
        }
        if (!StationListener.isLitCampfire(campfireBlock)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("点火中の焚き火の上にのみ設置できます", NamedTextColor.RED));
            return false;
        }
        if (!campfireBlock.getRelative(BlockFace.UP).getType().isAir()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("焚き火の上が空いていません", NamedTextColor.RED));
            return false;
        }
        ItemStack heldItem = hand == null ? null : player.getInventory().getItem(hand);
        if (!CookingRegionGuard.canPlace(
                player, campfireBlock.getRelative(BlockFace.UP), campfireBlock, heldItem, hand)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("保護領域のため、ここには設置できません", NamedTextColor.RED));
            return false;
        }
        BlockPosKey posKey = keyOf(campfireBlock);
        if (idByPos.containsKey(posKey)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("この焚き火にはすでに鉄フライパンが設置されています", NamedTextColor.RED));
            return false;
        }
        int owned = countOwnedSkillets(player.getUniqueId());
        if (owned >= config.maxSkilletsPerPlayer()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "鉄フライパンの設置上限（" + config.maxSkilletsPerPlayer() + " 台）に達しています",
                    NamedTextColor.RED));
            return false;
        }

        long nowMs = System.currentTimeMillis();
        float snappedYaw = Math.round(player.getLocation().getYaw() / 90.0f) * 90.0f;
        String id = UUID.randomUUID().toString();
        PlacedSkilletRow row = new PlacedSkilletRow(
                id,
                world.getName(),
                campfireBlock.getX(),
                campfireBlock.getY(),
                campfireBlock.getZ(),
                snappedYaw,
                player.getUniqueId().toString(),
                nowMs);
        try {
            database.insertSkillet(row);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert placed skillet", ex);
            return false;
        }

        SkilletRuntime runtime = new SkilletRuntime(row);
        runtimesById.put(id, runtime);
        idByPos.put(posKey, id);
        ensureVisuals(world, runtime);

        if (player.getGameMode() != GameMode.CREATIVE && hand != null) {
            StationListener.consumeOneFromHand(player, hand);
        }
        Location fxLoc = new Location(world, row.x() + 0.5, row.y() + 0.55, row.z() + 0.5);
        world.playSound(fxLoc, Sound.BLOCK_ANVIL_PLACE, 0.45f, 1.4f);
        world.spawnParticle(Particle.SMOKE, fxLoc, 6, 0.18, 0.08, 0.18, 0.01);
        ActionBarOutbox.show("FuguCooking", player, Component.text("鉄フライパンを設置しました！食材を入れて調理しよう", NamedTextColor.GOLD));
        return true;
    }

    public boolean handleInteract(Player player, String skilletId, ItemStack held, EquipmentSlot hand) {
        if (player == null || skilletId == null) {
            return false;
        }
        SkilletRuntime runtime = runtimesById.get(skilletId);
        if (runtime == null) {
            return false;
        }
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world == null) {
            return false;
        }
        Block campfire = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
        if (!StationListener.isLitCampfire(campfire)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("焚き火に火がついていません", NamedTextColor.RED));
            return true;
        }

        long nowMs = System.currentTimeMillis();
        if (runtime.state.isCooking()) {
            if (player.getUniqueId().equals(runtime.state.ownerUuid())
                    && runtime.minigame != null
                    && !runtime.instantMode) {
                long elapsed = Math.max(0L, nowMs - runtime.state.startedAtMs());
                if (runtime.minigame.tryToss(elapsed)) {
                    triggerTossFlips(player, world, runtime, nowMs);
                }
            } else {
                ActionBarOutbox.show("FuguCooking", player, Component.text("現在フライパンで調理中です…", NamedTextColor.YELLOW));
            }
            return true;
        }

        if (!runtime.state.isEmpty()
                && runtime.state.ownerUuid() != null
                && !player.getUniqueId().equals(runtime.state.ownerUuid())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("他のプレイヤーがこのフライパンを使用中です", NamedTextColor.RED));
            return true;
        }

        Optional<ItemTokenResolver.ResolvedItem> resolvedOpt = ItemTokenResolver.resolve(held);
        if (resolvedOpt.isPresent()) {
            ItemTokenResolver.ResolvedItem resolved = resolvedOpt.get();
            // B-251: ゲートOFF時は精錬残滓を投入・消費しない（AI創作への横滑りを防ぐ）。
            if (BossResidueTokens.isBlockedWhenBossDishesDisabled(resolved.token(), config.bossDishesEnabled())) {
                StationListener.sendBossDishGateOffWarning(player, resolved.token().japaneseName());
                return true;
            }
            // B-268: ゲートONでもレベル不足の精錬残滓は投入・消費しない。
            int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
            if (BossResidueTokens.isBlockedForLevel(resolved.token(), config.bossDishesEnabled(), harvesterLevel)) {
                StationListener.sendBossDishLockedWarning(player, resolved.token(), harvesterLevel);
                return true;
            }
            if (CookingPotState.requiresFishGuard(resolved)) {
                if (!runtime.state.consumeValidPendingFishConfirm(player.getUniqueId(), resolved.token(), nowMs)) {
                    runtime.state.setPendingFishConfirm(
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
            if (!runtime.state.canAdd(resolved)) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        "フライパンがいっぱいです（食材最大" + CookingPotState.MAX_MAIN_INGREDIENTS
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
            addIngredientToSkillet(runtime, world, player.getUniqueId(), resolved, snapshot, refundable);
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "投入: " + resolved.token().japaneseName()
                            + " (食材 " + runtime.state.mainIngredientCount() + "/" + CookingPotState.MAX_MAIN_INGREDIENTS
                            + ", 調味料 " + runtime.state.seasoningCount() + "/" + CookingPotState.MAX_SEASONINGS
                            + ") — 素手右クリックで鍋振り開始",
                    NamedTextColor.AQUA));
            return true;
        }

        if (runtime.state.isEmpty()) {
            boolean opened = callback.onOpenRecipeBook(player, DishStation.SKILLET);
            if (!opened) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        "フライパンへ食材を投入してから素手右クリックで調理！", NamedTextColor.GOLD));
            }
            return true;
        }
        if (runtime.state.mainIngredientCount() == 0) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("メインの食材を1つ以上入れてください", NamedTextColor.RED));
            return true;
        }

        startCooking(player, world, campfire, runtime);
        return true;
    }

    public boolean handleMinigameAirClick(Player player) {
        if (player == null) {
            return false;
        }
        long nowMs = System.currentTimeMillis();
        UUID uuid = player.getUniqueId();
        for (SkilletRuntime runtime : runtimesById.values()) {
            if (runtime.state.isCooking()
                    && uuid.equals(runtime.state.ownerUuid())
                    && runtime.minigame != null
                    && !runtime.instantMode) {
                long elapsed = Math.max(0L, nowMs - runtime.state.startedAtMs());
                if (runtime.minigame.tryToss(elapsed)) {
                    World world = plugin.getServer().getWorld(runtime.row.world());
                    if (world != null) {
                        triggerTossFlips(player, world, runtime, nowMs);
                    }
                }
                return true;
            }
        }
        return false;
    }

    public boolean handleShiftLeftClick(Player player, String skilletId) {
        if (player == null || skilletId == null || !player.isSneaking()) {
            return false;
        }
        SkilletRuntime runtime = runtimesById.get(skilletId);
        if (runtime == null || runtime.state.isCooking()) {
            return false;
        }
        // B-304: 広場公共設備は回収できない。
        if (isPlazaOwnedSkillet(runtime.row)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("冒険者広場の公共設備は回収できません", NamedTextColor.RED));
            return true;
        }
        boolean isOwner = player.getUniqueId().toString().equals(runtime.row.ownerUuid());
        if (!isOwner && !player.isOp() && !player.hasPermission("fugu.cooking.admin")) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("このフライパンは設置者本人のみ回収できます", NamedTextColor.RED));
            return true;
        }
        removeSkilletRuntime(runtime, player, true, true);
        ActionBarOutbox.show("FuguCooking", player, Component.text("鉄フライパンと未調理食材を回収しました", NamedTextColor.YELLOW));
        return true;
    }

    public void onPlayerMove(Player player, float prevPitch, float currPitch) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        SkilletRuntime active = findCookingSkilletForPlayer(uuid);
        if (active == null || active.minigame == null || active.instantMode) {
            pitchTrackers.remove(uuid);
            return;
        }
        long nowMs = System.currentTimeMillis();
        PitchTracker tracker = pitchTrackers.get(uuid);
        if (tracker == null || (nowMs - tracker.peakUpdatedMs) > PITCH_WINDOW_MS || prevPitch > tracker.peakPitch) {
            tracker = new PitchTracker(Math.max(prevPitch, currPitch), nowMs);
            pitchTrackers.put(uuid, tracker);
        }
        boolean directFlick = CookingMinigameEngine.isUpwardPitchFlick(prevPitch, currPitch);
        boolean rollingFlick = CookingMinigameEngine.isUpwardPitchFlick(tracker.peakPitch, currPitch);
        if (!directFlick && !rollingFlick) {
            return;
        }

        long elapsed = Math.max(0L, nowMs - active.state.startedAtMs());
        if (active.minigame.tryToss(elapsed)) {
            tracker.peakPitch = currPitch;
            tracker.peakUpdatedMs = nowMs;
            World world = plugin.getServer().getWorld(active.row.world());
            if (world != null) {
                triggerTossFlips(player, world, active, nowMs);
            }
        }
    }

    public void onDropItem(PlayerDropItemEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }
        Item item = event.getItemDrop();
        if (DropAbsorptionLogic.hasRejectedTag(item)) {
            return;
        }
        if (ItemTokenResolver.resolve(item.getItemStack()).isEmpty()) {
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
            if (!isSkilletRelatedEntity(entity)) {
                continue;
            }
            Optional<String> optId = resolveSkilletId(entity);
            if (optId.isEmpty() || !runtimesById.containsKey(optId.get())) {
                entity.remove();
                continue;
            }
            SkilletRuntime runtime = runtimesById.get(optId.get());
            UUID uuid = entity.getUniqueId();
            boolean matchesMain = uuid.equals(runtime.displayUuid) || uuid.equals(runtime.interactionUuid);
            boolean matchesItem = runtime.state.displayEntityUuids().contains(uuid);
            if (!matchesMain && !matchesItem) {
                entity.remove();
            }
        }

        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            if (worldName.equals(runtime.row.world())
                    && (runtime.row.x() >> 4) == cx
                    && (runtime.row.z() >> 4) == cz) {
                syncLoadedSkillet(world, runtime);
            }
        }
    }

    public boolean removeSkilletAt(World world, int x, int y, int z, boolean dropSkillet) {
        if (world == null) {
            return false;
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        if (id == null) {
            return false;
        }
        SkilletRuntime runtime = runtimesById.get(id);
        return runtime != null && removeSkilletRuntime(runtime, null, dropSkillet, true);
    }

    public void refundPlayerSkillets(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        pitchTrackers.remove(uuid);
        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            runtime.state.clearPendingFishConfirmFor(uuid);
            if (uuid.equals(runtime.state.ownerUuid())) {
                refundUnfinishedIngredients(runtime, player, true);
            }
        }
    }

    public boolean clearPendingFishGuard(Player player) {
        if (player == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        boolean cleared = false;
        for (SkilletRuntime runtime : runtimesById.values()) {
            if (runtime.state.clearPendingFishConfirmFor(uuid)) {
                cleared = true;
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

        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            World world = plugin.getServer().getWorld(runtime.row.world());
            if (world == null || !world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                continue;
            }
            Block block = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
            if (!isCampfireBlock(block)) {
                removeSkilletRuntime(runtime, null, true, true);
                continue;
            }
            if (!runtime.state.isCooking()) {
                if (!runtime.state.isEmpty() && runtime.cookTickCounter % 20 == 0 && StationListener.isLitCampfire(block)) {
                    Location sizzleLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.56, runtime.row.z() + 0.5);
                    world.spawnParticle(Particle.SMOKE, sizzleLoc, 1, 0.12, 0.04, 0.12, 0.005);
                }
                runtime.cookTickCounter++;
                continue;
            }

            tickActiveCook(world, block, runtime, nowMs);
        }
    }

    private void tickActiveCook(World world, Block campfire, SkilletRuntime runtime, long nowMs) {
        runtime.cookTickCounter++;
        updateTossAnimation(world, runtime, nowMs);
        if (!StationListener.isLitCampfire(campfire)) {
            refundUnfinishedIngredients(runtime, plugin.getServer().getPlayer(runtime.state.ownerUuid()), true);
            return;
        }
        Player owner = plugin.getServer().getPlayer(runtime.state.ownerUuid());
        if (owner == null || !owner.isOnline()) {
            refundUnfinishedIngredients(runtime, null, true);
            return;
        }

        if (runtime.cookTickCounter % 4 == 0) {
            Location fx = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.58, runtime.row.z() + 0.5);
            world.spawnParticle(Particle.SMOKE, fx, 2, 0.15, 0.05, 0.15, 0.01);
        }
        if (runtime.cookTickCounter % 12 == 0) {
            Location fx = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.58, runtime.row.z() + 0.5);
            world.playSound(fx, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.55f, 1.3f);
        }

        if (runtime.instantMode) {
            if (awaitingAi(owner, runtime)) {
                return;
            }
            completeSkilletCooking(owner, world, runtime);
            return;
        }

        long elapsedMs = Math.max(0L, nowMs - runtime.state.startedAtMs());
        if (!runtime.minigame.isCompleted(elapsedMs)) {
            ActionBarOutbox.show("FuguCooking", owner, Component.text(runtime.minigame.renderActionBar(elapsedMs), NamedTextColor.GOLD));
            return;
        }

        if (awaitingAi(owner, runtime)) {
            return;
        }
        completeSkilletCooking(owner, world, runtime);
    }

    private boolean awaitingAi(Player owner, SkilletRuntime runtime) {
        CompletableFuture<AiRecipeRecord> future = runtime.state.aiFuture();
        if (future != null && !future.isDone()) {
            runtime.waitingForAi = true;
            ActionBarOutbox.show("FuguCooking", owner, Component.text("仕上げ中… AIが料理名と風味を考案中！", NamedTextColor.AQUA));
            return true;
        }
        return false;
    }

    private void triggerTossFlips(Player player, World world, SkilletRuntime runtime, long nowMs) {
        runtime.tossAnimStartMs = nowMs;
        ItemDisplay skilletDisplay = findEntity(runtime.displayUuid, ItemDisplay.class);
        if (skilletDisplay != null && skilletDisplay.isValid()) {
            skilletDisplay.setItemStack(CookingItems.createDisplayModelItem("iron_skillet_toss"));
            skilletDisplay.setInterpolationDelay(0);
            skilletDisplay.setInterpolationDuration(2);
            skilletDisplay.setTransformation(new Transformation(
                    new Vector3f(0f, 0.04f, 0f),
                    new AxisAngle4f((float) Math.toRadians(-10.0), 1f, 0f, 0f),
                    new Vector3f(1f, 1f, 1f),
                    new AxisAngle4f()));
        }
        Location fxLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.6, runtime.row.z() + 0.5);
        world.playSound(fxLoc, Sound.ENTITY_ITEM_PICKUP, 0.65f, 0.85f);
        ActionBarOutbox.show("FuguCooking", player, Component.text("★ ナイス鍋振り！空中一回転！", NamedTextColor.GREEN));
    }

    private void updateTossAnimation(World world, SkilletRuntime runtime, long nowMs) {
        if (runtime.tossAnimStartMs < 0L) {
            return;
        }
        long elapsed = nowMs - runtime.tossAnimStartMs;
        double progress = Math.min(1.0, (double) elapsed / TOSS_ANIMATION_MS);
        CookingMinigameEngine.AirbornePose pose = CookingMinigameEngine.airborneArc(progress);
        List<CookingPotState.AddedIngredient> items = runtime.state.ingredients();
        for (int i = 0; i < items.size(); i++) {
            UUID id = items.get(i).displayEntityUuid();
            if (id == null) {
                continue;
            }
            ItemDisplay itemDisp = findEntity(id, ItemDisplay.class);
            if (itemDisp == null || !itemDisp.isValid()) {
                continue;
            }
            Location pos = ingredientRestLocation(world, runtime.row, i, items.size())
                    .add(0.0, pose.yOffset(), 0.0);
            itemDisp.teleport(pos);
            itemDisp.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f((float) (Math.PI / 2.0 + pose.rotationRad()), 1f, 0f, 0f),
                    new Vector3f(0.34f, 0.34f, 0.34f),
                    new AxisAngle4f()));
        }

        if (progress >= 1.0) {
            runtime.tossAnimStartMs = -1L;
            resetSkilletVisualPose(world, runtime);
            Location flameLoc = new Location(
                    world, runtime.row.x() + 0.5, runtime.row.y() + 0.62, runtime.row.z() + 0.5);
            world.spawnParticle(Particle.FLAME, flameLoc, 10, 0.22, 0.22, 0.22, 0.06);
            if (runtime.state.isSoulCampfire()) {
                world.spawnParticle(Particle.SOUL_FIRE_FLAME, flameLoc, 8, 0.2, 0.22, 0.2, 0.05);
            }
            world.playSound(flameLoc, Sound.ENTITY_BLAZE_SHOOT, 0.7f, 1.35f);
        }
    }

    private void resetSkilletVisualPose(World world, SkilletRuntime runtime) {
        ItemDisplay skilletDisplay = findEntity(runtime.displayUuid, ItemDisplay.class);
        if (skilletDisplay != null && skilletDisplay.isValid()) {
            skilletDisplay.setItemStack(CookingItems.createDisplayModelItem("iron_skillet"));
            skilletDisplay.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(),
                    new Vector3f(1f, 1f, 1f),
                    new AxisAngle4f()));
        }
        List<CookingPotState.AddedIngredient> items = runtime.state.ingredients();
        for (int i = 0; i < items.size(); i++) {
            ItemDisplay itemDisp = findEntity(items.get(i).displayEntityUuid(), ItemDisplay.class);
            if (itemDisp != null && itemDisp.isValid()) {
                itemDisp.teleport(ingredientRestLocation(world, runtime.row, i, items.size()));
                itemDisp.setTransformation(flatPanTransformation());
            }
        }
    }

    private void startCooking(Player player, World world, Block campfire, SkilletRuntime runtime) {
        // B-251: ゲートOFF時は精錬残滓を含む状態で調理を開始しない（食材はフライパンに残す）。
        if (BossResidueTokens.containsBlockedWhenBossDishesDisabled(runtime.state.tokens(), config.bossDishesEnabled())) {
            StationListener.sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(runtime.state.tokens())
                            .map(t -> t.japaneseName()).orElse(""));
            return;
        }
        boolean soul = StationListener.isSoulCampfire(campfire);
        // B-268: 精錬残滓を含む場合は解禁済みボス料理への一致が必須（AI創作で消費させない）。
        int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
        RecipeMatcher.MatchResult match = RecipeMatcher.match(
                DishStation.SKILLET, runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
        if (BossResidueTokens.isRefinedStartBlocked(
                runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel, match)) {
            StationListener.sendRefinedResidueStartBlockedWarning(
                    player, runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
            return;
        }
        FishBonusLogic.FishEvaluation fishEval = FishBonusLogic.evaluate(
                runtime.state.fishInputs(), match.dish().orElse(null));
        CompletableFuture<AiRecipeRecord> aiFuture = null;
        if (match.isAiCustom()) {
            AiRecipeRequest req = AiRecipeRequest.from(DishStation.SKILLET, runtime.state.tokens(), fishEval);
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
            plugin.getLogger().log(Level.WARNING, "Failed to load profile for skillet cook", ex);
        }

        runtime.state.beginCooking(
                player.getUniqueId(),
                player.getName(),
                nowMs,
                soul,
                match,
                fishEval,
                aiFuture);
        runtime.rankLevel = rankLevel;
        runtime.instantMode = !minigameEnabled;
        runtime.tossAnimStartMs = -1L;
        runtime.waitingForAi = false;
        runtime.cookTickCounter = 0L;
        runtime.minigame = minigameEnabled ? new CookingMinigameEngine.SkilletSession(soul) : null;

        Location fxLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.58, runtime.row.z() + 0.5);
        world.playSound(fxLoc, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.9f, 1.25f);
        if (runtime.instantMode && (aiFuture == null || aiFuture.isDone())) {
            completeSkilletCooking(player, world, runtime);
        }
    }

    private void completeSkilletCooking(Player player, World world, SkilletRuntime runtime) {
        // B-304: クリア前に練習素材使用を捕捉する。
        boolean trialIngredientUsed = runtime.state.hasTrialIngredient();
        pitchTrackers.remove(player.getUniqueId());
        removeIngredientDisplays(runtime.state);
        runtime.state.clearIngredients();
        runtime.tossAnimStartMs = -1L;
        resetSkilletVisualPose(world, runtime);

        RecipeMatcher.MatchResult match = runtime.state.matchResult();
        FishBonusLogic.FishEvaluation fishEval = runtime.state.fishEvaluation();
        CompletableFuture<AiRecipeRecord> aiFuture = runtime.state.aiFuture();
        boolean soul = runtime.state.isSoulCampfire();
        int successes = runtime.instantMode
                ? ThreadLocalRandom.current().nextInt(2)
                : (runtime.minigame == null ? 0 : runtime.minigame.successes());
        int rankLevel = runtime.rankLevel;
        runtime.state.resetCookingState();
        runtime.minigame = null;

        Location fxLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.65, runtime.row.z() + 0.5);
        StationListener.completeCookingOutcome(
                plugin,
                config,
                callback,
                player,
                DishStation.SKILLET,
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
            SkilletRuntime target = findNearbySkillet(item.getLocation());
            if (target != null) {
                tryAbsorbDroppedItem(item, entry.getValue().throwerUuid(), target, nowMs, handledThisTick);
                if (!item.isValid() || item.isDead()) {
                    trackedDrops.remove(itemUuid);
                }
            }
        }
    }

    private void scanNearbyDroppedItems(long nowMs, Set<UUID> handledThisTick) {
        if (runtimesById.isEmpty()) {
            return;
        }
        for (SkilletRuntime runtime : new ArrayList<>(runtimesById.values())) {
            if (runtime.state.isCooking()) {
                continue;
            }
            World world = plugin.getServer().getWorld(runtime.row.world());
            if (world == null || !world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                continue;
            }
            Block campfire = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
            if (!StationListener.isLitCampfire(campfire)) {
                continue;
            }
            Location center = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.65, runtime.row.z() + 0.5);
            for (Entity entity : world.getNearbyEntities(center, 0.7, 0.7, 0.7)) {
                if (entity instanceof Item item && item.isValid() && !item.isDead()) {
                    UUID thrower = item.getThrower();
                    if (thrower == null) {
                        TrackedDrop tracked = trackedDrops.get(item.getUniqueId());
                        thrower = tracked == null ? runtime.state.ownerUuid() : tracked.throwerUuid();
                    }
                    tryAbsorbDroppedItem(item, thrower, runtime, nowMs, handledThisTick);
                }
            }
        }
    }

    private SkilletRuntime findNearbySkillet(Location loc) {
        Block b = loc.getBlock();
        for (int dy = 0; dy >= -1; dy--) {
            String id = idByPos.get(new BlockPosKey(b.getWorld().getName(), b.getX(), b.getY() + dy, b.getZ()));
            if (id != null) {
                SkilletRuntime runtime = runtimesById.get(id);
                if (runtime != null) {
                    double dx = Math.abs(loc.getX() - (runtime.row.x() + 0.5));
                    double dz = Math.abs(loc.getZ() - (runtime.row.z() + 0.5));
                    double heightDiff = loc.getY() - runtime.row.y();
                    if (dx <= 0.65 && dz <= 0.65 && heightDiff >= 0.2 && heightDiff <= 1.25) {
                        return runtime;
                    }
                }
            }
        }
        return null;
    }

    private boolean tryAbsorbDroppedItem(
            Item itemEntity, UUID throwerUuid, SkilletRuntime runtime, long nowMs, Set<UUID> handledThisTick) {
        if (itemEntity == null || !itemEntity.isValid() || itemEntity.isDead() || runtime.state.isCooking()) {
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
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world == null || !StationListener.isLitCampfire(world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z()))) {
            return false;
        }
        Optional<ItemTokenResolver.ResolvedItem> resolvedOpt = ItemTokenResolver.resolve(stack);
        if (resolvedOpt.isEmpty()) {
            return false;
        }
        if (!runtime.state.isEmpty()
                && runtime.state.ownerUuid() != null
                && throwerUuid != null
                && !throwerUuid.equals(runtime.state.ownerUuid())) {
            DropAbsorptionLogic.markDropRejected(
                    itemEntity, runtime.row.x(), runtime.row.z(), rejectedDrops, trackedDrops, nowMs);
            return false;
        }

        ItemTokenResolver.ResolvedItem resolved = resolvedOpt.get();
        Player thrower = throwerUuid == null ? null : plugin.getServer().getPlayer(throwerUuid);
        // B-251: ゲートOFF時は精錬残滓ドロップを吸収・消費しない（地面に残す）。
        if (BossResidueTokens.isBlockedWhenBossDishesDisabled(resolved.token(), config.bossDishesEnabled())) {
            absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
            if (thrower != null && thrower.isOnline()) {
                StationListener.sendBossDishGateOffWarning(thrower, resolved.token().japaneseName());
            }
            return false;
        }
        // B-268: レベル不足の精錬残滓ドロップは吸収・消費せず地面に残す（投げ主/所有者で判定）。
        {
            UUID effectiveUuid = throwerUuid != null ? throwerUuid : runtime.state.ownerUuid();
            int level = BossDishLevels.harvesterChefLevel(effectiveUuid);
            if (BossResidueTokens.isBlockedForLevel(resolved.token(), config.bossDishesEnabled(), level)) {
                absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
                if (thrower != null && thrower.isOnline()) {
                    StationListener.sendBossDishLockedWarning(thrower, resolved.token(), level);
                }
                return false;
            }
        }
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
                            itemEntity, runtime.row.x(), runtime.row.z(), rejectedDrops, trackedDrops, nowMs);
                }
                runtime.state.setPendingFishConfirm(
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
                    itemEntity, runtime.row.x(), runtime.row.z(), rejectedDrops, trackedDrops, nowMs);
            return false;
        }

        if (!runtime.state.canAdd(resolved)) {
            absorbCooldowns.put(itemUuid, nowMs + DropAbsorptionLogic.FULL_STATION_COOLDOWN_MS);
            if (thrower != null && thrower.isOnline()) {
                ActionBarOutbox.show("FuguCooking", thrower, Component.text("フライパンがいっぱいです（食材5個・調味料2個まで）", NamedTextColor.RED));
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
        UUID owner = throwerUuid != null ? throwerUuid : runtime.state.ownerUuid();
        addIngredientToSkillet(runtime, world, owner, resolved, snapshot, true);
        if (thrower != null && thrower.isOnline()) {
            ActionBarOutbox.show("FuguCooking", thrower, Component.text(
                    "ジュウッ！ " + resolved.token().japaneseName()
                            + " (" + runtime.state.mainIngredientCount() + "/" + CookingPotState.MAX_MAIN_INGREDIENTS + ")",
                    NamedTextColor.AQUA));
        }
        return true;
    }

    private void addIngredientToSkillet(
            SkilletRuntime runtime,
            World world,
            UUID ownerUuid,
            ItemTokenResolver.ResolvedItem resolved,
            ItemStack snapshot,
            boolean refundable) {
        if (runtime.state.ownerUuid() == null && ownerUuid != null) {
            runtime.state.setOwnerUuid(ownerUuid);
        }
        // B-304: 元スタックの PDC がトークン化で消える前に練習タグを捕捉する。
        if (CookingItems.hasTrialKitTag(snapshot)) {
            runtime.state.noteTrialIngredientUsed();
        }
        int idx = runtime.state.totalCount();
        ItemDisplay itemDisp = spawnSkilletIngredientDisplay(world, runtime.row, snapshot, idx, Math.max(1, idx + 1));
        runtime.state.addIngredient(resolved, snapshot, refundable, itemDisp.getUniqueId());
        repositionIngredientDisplays(world, runtime);
        Location fxLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.58, runtime.row.z() + 0.5);
        world.playSound(fxLoc, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.85f, 1.35f);
        world.spawnParticle(Particle.SMOKE, fxLoc, 4, 0.14, 0.05, 0.14, 0.01);
    }

    private void repositionIngredientDisplays(World world, SkilletRuntime runtime) {
        List<CookingPotState.AddedIngredient> items = runtime.state.ingredients();
        for (int i = 0; i < items.size(); i++) {
            ItemDisplay d = findEntity(items.get(i).displayEntityUuid(), ItemDisplay.class);
            if (d != null && d.isValid()) {
                d.teleport(ingredientRestLocation(world, runtime.row, i, items.size()));
            }
        }
    }

    private boolean removeSkilletRuntime(
            SkilletRuntime runtime, Player recipient, boolean dropSkillet, boolean deleteFromDb) {
        runtimesById.remove(runtime.row.id());
        idByPos.remove(new BlockPosKey(runtime.row.world(), runtime.row.x(), runtime.row.y(), runtime.row.z()));
        refundUnfinishedIngredients(runtime, recipient, true);
        removeVisualsOnly(runtime);
        if (deleteFromDb) {
            try {
                database.deleteSkillet(runtime.row.id());
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to delete placed skillet id=" + runtime.row.id(), ex);
            }
        }
        if (dropSkillet) {
            ItemStack skilletItem = CookingItems.createIronSkillet(1);
            if (recipient != null && recipient.isOnline()) {
                if (recipient.getGameMode() != GameMode.CREATIVE) {
                    StationListener.giveOrDrop(recipient, skilletItem);
                }
            } else {
                World world = plugin.getServer().getWorld(runtime.row.world());
                if (world != null && world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                    Location dropLoc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.65, runtime.row.z() + 0.5);
                    world.dropItemNaturally(dropLoc, skilletItem);
                }
            }
        }
        return true;
    }

    private void refundUnfinishedIngredients(
            SkilletRuntime runtime, Player preferredRecipient, boolean allowNaturalDrop) {
        removeIngredientDisplays(runtime.state);
        List<ItemStack> refunds = runtime.state.refundSnapshots();
        Player target = runtime.state.ownerUuid() != null
                ? plugin.getServer().getPlayer(runtime.state.ownerUuid())
                : preferredRecipient;
        World world = plugin.getServer().getWorld(runtime.row.world());
        Location dropLoc = world == null
                ? null
                : new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 0.75, runtime.row.z() + 0.5);
        for (ItemStack item : refunds) {
            if (target != null && target.isOnline()) {
                StationListener.giveOrDrop(target, item);
            } else if (allowNaturalDrop && dropLoc != null && world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                world.dropItemNaturally(dropLoc, item);
            }
        }
        if (runtime.state.ownerUuid() != null) {
            pitchTrackers.remove(runtime.state.ownerUuid());
        }
        runtime.state.clearIngredients();
        runtime.state.clearPendingFishConfirm();
        runtime.state.resetCookingState();
        runtime.minigame = null;
        runtime.tossAnimStartMs = -1L;
        if (world != null && world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
            resetSkilletVisualPose(world, runtime);
        }
    }

    private void syncLoadedSkillet(World world, SkilletRuntime runtime) {
        Block block = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
        if (!isCampfireBlock(block)) {
            removeSkilletRuntime(runtime, null, false, true);
            return;
        }
        ensureVisuals(world, runtime);
    }

    private void ensureVisuals(World world, SkilletRuntime runtime) {
        ItemDisplay display = findEntity(runtime.displayUuid, ItemDisplay.class);
        if (display == null || !display.isValid()) {
            display = spawnSkilletDisplay(world, runtime.row);
            runtime.displayUuid = display.getUniqueId();
        }
        Interaction hitbox = findEntity(runtime.interactionUuid, Interaction.class);
        if (hitbox == null || !hitbox.isValid()) {
            hitbox = spawnSkilletInteraction(world, runtime.row);
            runtime.interactionUuid = hitbox.getUniqueId();
        }
    }

    private ItemDisplay spawnSkilletDisplay(World world, PlacedSkilletRow row) {
        // Campfire logs top sits at y + 0.4375; ItemDisplay origin is model center (+0.5) -> y + 0.9375.
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.9375, row.z() + 0.5, row.yaw(), 0.0f);
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(CookingItems.createDisplayModelItem("iron_skillet"));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setViewRange(1.0f);
            tagEntity(display.getPersistentDataContainer(), ENTITY_KIND_SKILLET, row.id());
        });
    }

    private Interaction spawnSkilletInteraction(World world, PlacedSkilletRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.4375, row.z() + 0.5);
        return world.spawn(loc, Interaction.class, interaction -> {
            interaction.setInteractionWidth(0.85f);
            interaction.setInteractionHeight(0.45f);
            interaction.setResponsive(true);
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            tagEntity(interaction.getPersistentDataContainer(), ENTITY_KIND_SKILLET, row.id());
        });
    }

    private ItemDisplay spawnSkilletIngredientDisplay(
            World world, PlacedSkilletRow row, ItemStack snapshot, int index, int total) {
        Location loc = ingredientRestLocation(world, row, index, total);
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(snapshot.clone());
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setViewRange(0.75f);
            display.setTransformation(flatPanTransformation());
            tagEntity(display.getPersistentDataContainer(), ENTITY_KIND_SKILLET_ITEM, row.id());
        });
    }

    private static Location ingredientRestLocation(World world, PlacedSkilletRow row, int index, int total) {
        if (total <= 1) {
            return new Location(world, row.x() + 0.5, row.y() + 0.54, row.z() + 0.5);
        }
        double angle = index * (2.0 * Math.PI / total);
        double radius = 0.13;
        return new Location(
                world,
                row.x() + 0.5 + Math.cos(angle) * radius,
                row.y() + 0.54,
                row.z() + 0.5 + Math.sin(angle) * radius);
    }

    private static Transformation flatPanTransformation() {
        return new Transformation(
                new Vector3f(0f, 0f, 0f),
                new AxisAngle4f((float) (Math.PI / 2.0), 1f, 0f, 0f),
                new Vector3f(0.34f, 0.34f, 0.34f),
                new AxisAngle4f());
    }

    private SkilletRuntime findCookingSkilletForPlayer(UUID uuid) {
        for (SkilletRuntime runtime : runtimesById.values()) {
            if (runtime.state.isCooking() && uuid.equals(runtime.state.ownerUuid())) {
                return runtime;
            }
        }
        return null;
    }

    private int countOwnedSkillets(UUID ownerUuid) {
        try {
            return database.countSkilletsByOwner(ownerUuid);
        } catch (SQLException ex) {
            String ownerStr = ownerUuid.toString();
            int count = 0;
            for (SkilletRuntime runtime : runtimesById.values()) {
                if (ownerStr.equals(runtime.row.ownerUuid())) {
                    count++;
                }
            }
            return count;
        }
    }

    private void removeVisualsOnly(SkilletRuntime runtime) {
        removeIngredientDisplays(runtime.state);
        removeEntityByUuid(runtime.displayUuid);
        removeEntityByUuid(runtime.interactionUuid);
        runtime.displayUuid = null;
        runtime.interactionUuid = null;
    }

    private void removeIngredientDisplays(CookingPotState state) {
        for (UUID uuid : state.displayEntityUuids()) {
            removeEntityByUuid(uuid);
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class)) {
                if (isSkilletRelatedEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private <T extends Entity> T findEntity(UUID uuid, Class<T> type) {
        if (uuid == null) {
            return null;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        return type.isInstance(entity) ? type.cast(entity) : null;
    }

    private void removeEntityByUuid(UUID uuid) {
        if (uuid == null) {
            return;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        if (entity != null) {
            entity.remove();
        }
    }

    private static void tagEntity(PersistentDataContainer pdc, String kind, String skilletId) {
        pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, kind);
        pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, skilletId);
    }

    private static boolean isSkilletRelatedEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_SKILLET.equals(kind) || ENTITY_KIND_SKILLET_ITEM.equals(kind);
    }

    private static boolean isCampfireBlock(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }

    private static BlockPosKey keyOf(Block block) {
        return new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }
}
