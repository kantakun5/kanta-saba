package dev.fugu.cooking.feast;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.buff.CookingBuffManager;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedFeastRow;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.CookingItems.StoredDishMeta;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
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
 * Manages SQLite-persisted placed feast platters ({@link ItemDisplay} + {@link TextDisplay} + {@link Interaction}),
 * progressive 3D model swaps ({@code full -> mid -> low}), 3-second eat debouncing,
 * gathering bonuses (+120s for 2+ players), chunk resync, and clean shutdown.
 */
public final class FeastDisplayManager {
    public static final String ENTITY_KIND_FEAST = "feast";

    private record BlockPosKey(String world, int x, int y, int z) {}

    private static final class FeastVisuals {
        UUID itemDisplayUuid;
        UUID textDisplayUuid;
        UUID interactionUuid;
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingBuffManager buffManager;
    private final Map<String, PlacedFeastRow> feastsById = new HashMap<>();
    private final Map<BlockPosKey, String> idByPos = new HashMap<>();
    private final Map<String, FeastVisuals> visualsById = new HashMap<>();
    private final Map<UUID, Long> lastEatMsByPlayer = new HashMap<>();
    private final Set<String> inProgressFeasts = new HashSet<>();
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private BukkitTask ambientTask;

    public FeastDisplayManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingBuffManager buffManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.buffManager = Objects.requireNonNull(buffManager, "buffManager");
    }

    public void start() {
        cleanupOrphanEntitiesInLoadedWorlds();
        feastsById.clear();
        idByPos.clear();
        visualsById.clear();
        try {
            for (PlacedFeastRow row : database.listAllFeasts()) {
                if (row.servingsLeft() <= 0) {
                    database.deleteFeast(row.id());
                    continue;
                }
                feastsById.put(row.id(), row);
                idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
            }
            loadedSuccessfully = true;
            loadGeneration++;
        } catch (SQLException ex) {
            loadedSuccessfully = false;
            plugin.getLogger().log(Level.WARNING, "Failed to load placed_feasts from database", ex);
        }

        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            World world = plugin.getServer().getWorld(row.world());
            if (world != null && world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
                syncLoadedFeast(world, row);
            }
        }
        if (ambientTask == null) {
            ambientTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickAmbientEffects, 20L, 20L);
        }
    }

    public void stop() {
        if (ambientTask != null) {
            ambientTask.cancel();
            ambientTask = null;
        }
        for (FeastVisuals visuals : visualsById.values()) {
            removeEntityByUuid(visuals.itemDisplayUuid);
            removeEntityByUuid(visuals.textDisplayUuid);
            removeEntityByUuid(visuals.interactionUuid);
        }
        visualsById.clear();
        cleanupOrphanEntitiesInLoadedWorlds();
        feastsById.clear();
        idByPos.clear();
        lastEatMsByPlayer.clear();
        inProgressFeasts.clear();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
                if (isFeastEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** B-243a QoL bridge pure reads. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public long loadGeneration() {
        return loadGeneration;
    }

    /** Feasts have no minigame session; always {@code false} (pure read). */
    public boolean isPlayerMinigaming(UUID playerId) {
        return false;
    }

    public Optional<PlacedFeastRow> findFeast(String feastId) {
        return feastId == null ? Optional.empty() : Optional.ofNullable(feastsById.get(feastId));
    }

    public Optional<PlacedFeastRow> findFeastAt(World world, int x, int y, int z) {
        if (world == null) {
            return Optional.empty();
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(feastsById.get(id));
    }

    public List<PlacedFeastRow> listFeastsByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return List.of();
        }
        String target = ownerUuid.toString();
        List<PlacedFeastRow> out = new ArrayList<>();
        for (PlacedFeastRow row : feastsById.values()) {
            if (target.equalsIgnoreCase(row.ownerUuid())) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    public Optional<String> resolveFeastId(Entity entity) {
        if (!isFeastEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? Optional.empty() : Optional.of(id);
    }

    public boolean placeFeast(Player player, Block supportBlock, ItemStack handItem, EquipmentSlot hand) {
        if (player == null || supportBlock == null || handItem == null) {
            return false;
        }
        Optional<StoredDishMeta> metaOpt = CookingItems.readDishMeta(handItem);
        if (metaOpt.isEmpty() || !metaOpt.get().feastTable()) {
            return false;
        }
        StoredDishMeta meta = metaOpt.get();
        World world = supportBlock.getWorld();
        if (FeastLogic.isRaidWorld(world.getName())) {
            CookingTexts.sendError(player, "レイドワールドではごちそう大皿を設置できません。");
            return false;
        }
        if (isDisallowedSupportBlock(supportBlock.getType())) {
            CookingTexts.sendWarn(player, "大釜や焚き火の上には大皿を設置できません。");
            return false;
        }
        if (!supportBlock.getType().isSolid()) {
            CookingTexts.sendWarn(player, "固体ブロックの上面に設置してください。");
            return false;
        }
        Block above = supportBlock.getRelative(BlockFace.UP);
        if (!above.getType().isAir()) {
            CookingTexts.sendWarn(player, "設置先の上に空きスペースが必要です。");
            return false;
        }
        if (!CookingRegionGuard.canPlace(player, above, supportBlock, handItem, hand)) {
            CookingTexts.sendWarn(player, "保護領域のため、ここには設置できません。");
            return false;
        }
        BlockPosKey posKey = new BlockPosKey(world.getName(), above.getX(), above.getY(), above.getZ());
        if (idByPos.containsKey(posKey)) {
            CookingTexts.sendWarn(player, "その場所にはすでに料理が置かれています。");
            return false;
        }

        int owned = countOwnedFeasts(player.getUniqueId());
        if (!FeastLogic.canPlaceMore(owned, config.maxFeastsPerPlayer())) {
            CookingTexts.sendWarn(player, "大皿の設置上限（" + config.maxFeastsPerPlayer() + " 皿）に達しています。");
            return false;
        }

        int maxServings = Math.max(1, meta.servings());
        long nowMs = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        float yaw = normalizeYaw(player.getLocation().getYaw() + 180.0f);
        PlacedFeastRow row = new PlacedFeastRow(
                id,
                world.getName(),
                above.getX(),
                above.getY(),
                above.getZ(),
                yaw,
                player.getUniqueId().toString(),
                player.getName(),
                meta.dishId(),
                meta.displayName(),
                meta.stars(),
                maxServings,
                maxServings,
                meta.aiVessel(),
                meta.fishCredit(),
                meta.fishHabitat(),
                meta.aiComboHash(),
                List.of(),
                nowMs,
                meta.buffs(),
                meta.satiety(),
                meta.bizarre(),
                meta.aiComment(),
                CookingItems.resolveVisualKey(handItem));

        try {
            database.insertFeast(row);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert placed feast", ex);
            CookingTexts.sendError(player, "大皿の設置保存に失敗しました。");
            return false;
        }

        feastsById.put(id, row);
        idByPos.put(posKey, id);
        spawnVisuals(world, row);

        if (player.getGameMode() != GameMode.CREATIVE && hand != null) {
            ItemStack used = player.getInventory().getItem(hand);
            if (used != null && used.getAmount() > 0) {
                used.setAmount(used.getAmount() - 1);
                player.getInventory().setItem(hand, used.getAmount() <= 0 ? null : used);
            }
        }

        Location fxLoc = new Location(world, above.getX() + 0.5, above.getY() + 0.35, above.getZ() + 0.5);
        world.playSound(fxLoc, Sound.BLOCK_WOOD_PLACE, 0.8f, 1.15f);
        world.playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.45f, 1.25f);
        world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 6, 0.25, 0.15, 0.25, 0.0);
        CookingTexts.sendSuccess(player, "「" + row.displayName() + "」を設置しました（全" + maxServings + "人前・右クリックで取り分け）");
        return true;
    }

    public boolean eatServing(Player player, String feastId) {
        if (player == null || feastId == null || feastId.isBlank()) {
            return false;
        }
        if (!inProgressFeasts.add(feastId)) {
            return false;
        }
        try {
            PlacedFeastRow row = feastsById.get(feastId);
            if (row == null || row.servingsLeft() <= 0) {
                return false;
            }
            long nowMs = System.currentTimeMillis();
            long lastEat = lastEatMsByPlayer.getOrDefault(player.getUniqueId(), -1L);
            if (!FeastLogic.canEatNow(lastEat, nowMs, FeastLogic.DEFAULT_EAT_DEBOUNCE_MS)) {
                long remMs = FeastLogic.remainingDebounceMs(lastEat, nowMs, FeastLogic.DEFAULT_EAT_DEBOUNCE_MS);
                long remSec = Math.max(1L, (remMs + 999L) / 1000L);
                CookingTexts.actionBar(player, "取り分け待機中（あと " + remSec + " 秒）", NamedTextColor.YELLOW);
                return false;
            }

            int nextServings = row.servingsLeft() - 1;
            FeastLogic.GatheringBonusOutcome gathering = FeastLogic.evaluateGathering(
                    row.eaters(), player.getUniqueId().toString(), config.feastGatheringBonusSeconds());
            try {
                if (nextServings > 0) {
                    database.updateFeastServings(feastId, nextServings, gathering.updatedEaters());
                } else {
                    database.deleteFeast(feastId);
                }
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to update feast servings id=" + feastId, ex);
                return false;
            }

            recordFeastHospitality(row, player.getUniqueId().toString(), nowMs);
            lastEatMsByPlayer.put(player.getUniqueId(), nowMs);
            StoredDishMeta dishMeta = reconstructDishMeta(row);
            CookingBuffManager.ApplyResult applyResult = buffManager.applyDishBuff(player, dishMeta);

            boolean fullRestore = !dishMeta.bizarre()
                    && (row.stars() >= 3
                            || "LEGENDARY".equals(row.fishHabitat())
                            || FishBonusLogic.isBigCatchCredit(row.fishCredit()));
            if (fullRestore) {
                player.setFoodLevel(20);
                player.setSaturation(20.0f);
            } else if (!dishMeta.bizarre()) {
                player.setFoodLevel(Math.min(20, player.getFoodLevel() + 8));
                player.setSaturation(Math.min(20.0f, player.getSaturation() + 8.0f));
            }

            World world = plugin.getServer().getWorld(row.world());
            Location fxLoc = world != null
                    ? new Location(world, row.x() + 0.5, row.y() + 0.45, row.z() + 0.5)
                    : player.getLocation().add(0.0, 1.0, 0.0);

            if (world != null) {
                world.playSound(fxLoc, Sound.ENTITY_PLAYER_BURP, 0.7f, 1.15f);
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 8, 0.25, 0.2, 0.25, 0.0);
            }

            if (gathering.active() && !dishMeta.bizarre() && gathering.bonusSeconds() > 0) {
                boolean extendedSelf = buffManager.extendActiveBuffs(player, gathering.bonusSeconds());
                if (extendedSelf) {
                    if (world != null) {
                        world.playSound(fxLoc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1.25f);
                        world.spawnParticle(Particle.HEART, fxLoc, 6, 0.35, 0.25, 0.35, 0.02);
                    }
                    CookingTexts.sendHighlight(player, "乾杯！団らんボーナス +2分（仲間と食卓を囲みました）");
                } else if (!applyResult.protectedEffects().isEmpty()) {
                    CookingTexts.sendInfo(player, "既存の上位バフ効果を維持しました。");
                }
                if (gathering.newlyActivated()) {
                    notifyAndExtendPriorEaters(row, player, gathering.bonusSeconds());
                }
            } else if (!applyResult.protectedEffects().isEmpty()) {
                CookingTexts.sendInfo(player, "既存の上位バフ効果を維持しました。");
            }

            if (nextServings > 0) {
                PlacedFeastRow updated = new PlacedFeastRow(
                        row.id(),
                        row.world(),
                        row.x(),
                        row.y(),
                        row.z(),
                        row.yaw(),
                        row.ownerUuid(),
                        row.ownerName(),
                        row.dishId(),
                        row.displayName(),
                        row.stars(),
                        nextServings,
                        row.maxServings(),
                        row.vesselKey(),
                        row.fishCredit(),
                        row.fishHabitat(),
                        row.aiComboHash(),
                        gathering.updatedEaters(),
                        row.placedAtMs(),
                        row.buffs(),
                        row.satiety(),
                        row.bizarre(),
                        row.aiComment(),
                        row.visualId());
                feastsById.put(feastId, updated);
                if (world != null && world.isChunkLoaded(updated.x() >> 4, updated.z() >> 4)) {
                    syncVisuals(world, updated);
                }
                CookingTexts.actionBar(
                        player,
                        updated.displayName()
                                + " "
                                + CookingTexts.starsSolid(updated.stars())
                                + " を取り分け（"
                                + FeastLogic.formatServingsLabel(nextServings, updated.maxServings())
                                + "）",
                        NamedTextColor.GOLD);
            } else {
                removeFeastVisualsAndMaps(row);
                if (world != null) {
                    world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxLoc, 10, 0.3, 0.25, 0.3, 0.06);
                    world.playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.35f);
                }
                CookingTexts.sendSuccess(player, "「" + row.displayName() + "」をきれいに平らげました！");
            }
            return true;
        } finally {
            inProgressFeasts.remove(feastId);
        }
    }

    public boolean reclaimFeast(Player player, String feastId) {
        if (player == null || feastId == null || feastId.isBlank()) {
            return false;
        }
        if (!inProgressFeasts.add(feastId)) {
            return false;
        }
        try {
            PlacedFeastRow row = feastsById.get(feastId);
            if (row == null) {
                return false;
            }
            if (!row.ownerUuid().equalsIgnoreCase(player.getUniqueId().toString())) {
                CookingTexts.sendWarn(player, "この大皿の設置者のみ回収できます。");
                return false;
            }
            if (!FeastLogic.canOwnerReclaim(
                    row.ownerUuid(), player.getUniqueId().toString(), row.servingsLeft(), row.maxServings())) {
                CookingTexts.sendWarn(player, "すでに取り分けられた大皿は回収できません。");
                return false;
            }
            try {
                database.deleteFeast(feastId);
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to delete reclaimed feast id=" + feastId, ex);
                return false;
            }
            removeFeastVisualsAndMaps(row);
            ItemStack dishStack = reconstructDishItem(row);
            Map<Integer, ItemStack> overflow = player.getInventory().addItem(dishStack);
            for (ItemStack extra : overflow.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), extra);
            }
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.7f, 1.15f);
            CookingTexts.sendSuccess(player, "未食の「" + row.displayName() + "」を回収しました。");
            return true;
        } finally {
            inProgressFeasts.remove(feastId);
        }
    }

    public int clearAllFeasts() {
        List<PlacedFeastRow> snapshot = new ArrayList<>(feastsById.values());
        int removed = 0;
        for (PlacedFeastRow row : snapshot) {
            try {
                database.deleteFeast(row.id());
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to delete feast id=" + row.id(), ex);
            }
            removeFeastVisualsAndMaps(row);
            removed++;
        }
        cleanupOrphanEntitiesInLoadedWorlds();
        return removed;
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (Entity entity : event.getEntities()) {
            if (!isFeastEntity(entity)) {
                continue;
            }
            Optional<String> optId = resolveFeastId(entity);
            if (optId.isEmpty() || !feastsById.containsKey(optId.get())) {
                entity.remove();
                continue;
            }
            FeastVisuals tracked = visualsById.get(optId.get());
            UUID uuid = entity.getUniqueId();
            if (tracked == null
                    || (!uuid.equals(tracked.itemDisplayUuid)
                            && !uuid.equals(tracked.textDisplayUuid)
                            && !uuid.equals(tracked.interactionUuid))) {
                entity.remove();
            }
        }

        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            if (worldName.equals(row.world()) && (row.x() >> 4) == cx && (row.z() >> 4) == cz) {
                syncLoadedFeast(world, row);
            }
        }
    }

    /**
     * §4.3 FEAST_HOSPITALITY: only a non-owner eating this plate for the first time
     * counts (+1 guest to the owner), notifying the owner of a newly achieved milestone.
     */
    private void recordFeastHospitality(PlacedFeastRow row, String eaterUuid, long nowMs) {
        if (row == null || eaterUuid == null || eaterUuid.equalsIgnoreCase(row.ownerUuid())) {
            return;
        }
        boolean firstOnThisPlate = row.eaters().stream().noneMatch(eaterUuid::equalsIgnoreCase);
        if (!firstOnThisPlate) {
            return;
        }
        UUID ownerUuid;
        try {
            ownerUuid = UUID.fromString(row.ownerUuid());
        } catch (RuntimeException ex) {
            return;
        }
        try {
            CookingDatabase.ProfileRow before = database.getOrCreateProfile(ownerUuid, nowMs);
            int aiDiscoveries = database.countAiDiscoveriesByPlayer(ownerUuid);
            java.util.Set<ChefJournalMilestone> beforeUnlocked = new HashSet<>(ChefJournalMilestone.newlyUnlocked(
                    before.claimedMilestones(),
                    aiDiscoveries,
                    before.threeStarCooks(),
                    before.feastGuestsServed(),
                    before.masteredStations().size()));
            CookingDatabase.ProfileRow after = database.incrementFeastGuestsServed(ownerUuid, nowMs);
            List<ChefJournalMilestone> newly = new ArrayList<>();
            for (ChefJournalMilestone milestone : ChefJournalMilestone.newlyUnlocked(
                    after.claimedMilestones(),
                    aiDiscoveries,
                    after.threeStarCooks(),
                    after.feastGuestsServed(),
                    after.masteredStations().size())) {
                if (milestone.axis() == ChefJournalMilestone.Axis.FEAST_HOSPITALITY
                        && !beforeUnlocked.contains(milestone)) {
                    newly.add(milestone);
                }
            }
            if (!newly.isEmpty()) {
                Player owner = plugin.getServer().getPlayer(ownerUuid);
                if (owner != null && owner.isOnline()) {
                    ChefJournalMilestone milestone = newly.get(0);
                    CookingTexts.sendHighlight(
                            owner,
                            "もてなし達成！シェフ手帳「" + milestone.title() + "」を解放しました。"
                                    + "「/cook rank」で特典を受け取れます！");
                    owner.playSound(owner.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
                }
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to record feast hospitality for feast id=" + row.id(), ex);
        }
    }

    private void notifyAndExtendPriorEaters(PlacedFeastRow row, Player joiner, int bonusSeconds) {
        String joinerId = joiner.getUniqueId().toString();
        for (String prevIdStr : row.eaters()) {
            if (prevIdStr == null || prevIdStr.equalsIgnoreCase(joinerId)) {
                continue;
            }
            try {
                UUID prevUuid = UUID.fromString(prevIdStr);
                Player online = plugin.getServer().getPlayer(prevUuid);
                if (online != null && online.isOnline() && !online.isDead()) {
                    Optional<CookingBuffManager.ActiveCookingBuff> activeOpt = buffManager.getActiveBuff(prevUuid);
                    if (activeOpt.isPresent()
                            && row.dishId().equals(activeOpt.get().dishId())
                            && buffManager.extendActiveBuffs(online, bonusSeconds)) {
                        online.playSound(online.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.25f);
                        online.getWorld().spawnParticle(
                                Particle.HEART, online.getLocation().add(0.0, 1.3, 0.0), 5, 0.3, 0.2, 0.3, 0.02);
                        CookingTexts.sendHighlight(
                                online,
                                "乾杯！団らんボーナス +2分（" + joiner.getName() + " が「" + row.displayName() + "」を囲みました）");
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void tickAmbientEffects() {
        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            World world = plugin.getServer().getWorld(row.world());
            if (world == null || !world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
                continue;
            }
            Location fx = new Location(world, row.x() + 0.5, row.y() + 0.35, row.z() + 0.5);
            world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fx, 1, 0.14, 0.06, 0.14, 0.008);
            if (row.stars() >= 3) {
                world.spawnParticle(Particle.END_ROD, fx.clone().add(0.0, 0.12, 0.0), 1, 0.22, 0.12, 0.22, 0.004);
            }
        }
    }

    private void syncLoadedFeast(World world, PlacedFeastRow row) {
        ensureVisuals(world, row);
    }

    private void ensureVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = visualsById.computeIfAbsent(row.id(), ignored -> new FeastVisuals());
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());

        ItemDisplay itemDisplay = findEntity(visuals.itemDisplayUuid, ItemDisplay.class);
        if (itemDisplay == null || !itemDisplay.isValid()) {
            itemDisplay = spawnItemDisplay(world, row, modelId);
            visuals.itemDisplayUuid = itemDisplay.getUniqueId();
        } else {
            itemDisplay.setItemStack(displayItemFor(row, modelId));
        }

        TextDisplay textDisplay = findEntity(visuals.textDisplayUuid, TextDisplay.class);
        if (textDisplay == null || !textDisplay.isValid()) {
            textDisplay = spawnTextDisplay(world, row);
            visuals.textDisplayUuid = textDisplay.getUniqueId();
        } else {
            textDisplay.text(buildHologramComponent(row));
        }

        Interaction hitbox = findEntity(visuals.interactionUuid, Interaction.class);
        if (hitbox == null || !hitbox.isValid()) {
            hitbox = spawnInteraction(world, row);
            visuals.interactionUuid = hitbox.getUniqueId();
        }
    }

    private void syncVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = visualsById.get(row.id());
        if (visuals == null) {
            ensureVisuals(world, row);
            return;
        }
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());
        ItemDisplay itemDisplay = findEntity(visuals.itemDisplayUuid, ItemDisplay.class);
        if (itemDisplay != null && itemDisplay.isValid()) {
            itemDisplay.setItemStack(displayItemFor(row, modelId));
        } else {
            ensureVisuals(world, row);
        }
        TextDisplay textDisplay = findEntity(visuals.textDisplayUuid, TextDisplay.class);
        if (textDisplay != null && textDisplay.isValid()) {
            textDisplay.text(buildHologramComponent(row));
        } else {
            ensureVisuals(world, row);
        }
    }

    /**
     * B-240: feast display item carrying the persisted {@code visual_id} (and
     * {@code ai_combo_hash} for AI dishes) so the Companion renderer resolves the
     * same visual after restart.
     */
    private static ItemStack displayItemFor(PlacedFeastRow row, String modelId) {
        ItemStack item = CookingItems.createDisplayModelItem(modelId);
        if (row.visualId() != null && !row.visualId().isBlank()) {
            item = CookingItems.withVisualId(item, row.visualId());
        }
        if (row.aiComboHash() != null && !row.aiComboHash().isBlank()) {
            item = CookingItems.withAiComboHash(item, row.aiComboHash());
        }
        return item;
    }

    /**
     * B-240: clears the persisted/displayed {@code visual_id} on every placed feast
     * referencing {@code visualKey} (explicit id match, or the resolved {@code ai:<hash>}).
     * Display entities are refreshed in place. Returns the number of feasts cleared.
     */
    public int clearVisualIdOnPlacedFeasts(String visualKey) {
        String key = visualKey == null ? "" : visualKey.strip();
        if (key.isEmpty()) {
            return 0;
        }
        int cleared = 0;
        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            String resolved = row.visualId() != null && !row.visualId().isBlank()
                    ? row.visualId()
                    : CookingItems.normalizeAiVisualKey(row.aiComboHash());
            if (!key.equals(resolved)) {
                continue;
            }
            PlacedFeastRow updated = new PlacedFeastRow(
                    row.id(), row.world(), row.x(), row.y(), row.z(), row.yaw(),
                    row.ownerUuid(), row.ownerName(), row.dishId(), row.displayName(),
                    row.stars(), row.servingsLeft(), row.maxServings(), row.vesselKey(),
                    row.fishCredit(), row.fishHabitat(), row.aiComboHash(), row.eaters(),
                    row.placedAtMs(), row.buffs(), row.satiety(), row.bizarre(),
                    row.aiComment(), "");
            feastsById.put(row.id(), updated);
            try {
                database.updatePlacedFeastVisualId(row.id(), "");
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Failed to clear placed feast visual_id id=" + row.id(), ex);
            }
            World world = plugin.getServer().getWorld(updated.world());
            if (world != null && world.isChunkLoaded(updated.x() >> 4, updated.z() >> 4)) {
                syncVisuals(world, updated);
            }
            cleared++;
        }
        return cleared;
    }

    private void spawnVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = new FeastVisuals();
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());
        visuals.itemDisplayUuid = spawnItemDisplay(world, row, modelId).getUniqueId();
        visuals.textDisplayUuid = spawnTextDisplay(world, row).getUniqueId();
        visuals.interactionUuid = spawnInteraction(world, row).getUniqueId();
        visualsById.put(row.id(), visuals);
    }

    private ItemDisplay spawnItemDisplay(World world, PlacedFeastRow row, String modelId) {
        // Model [0..16] bottom sits at y=0 while ItemDisplay origin is model center (8,8,8).
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.5, row.z() + 0.5, row.yaw(), 0.0f);
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(displayItemFor(row, modelId));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setShadowRadius(0f);
            display.setShadowStrength(0f);
            display.setViewRange(0.75f);
            tagEntity(display.getPersistentDataContainer(), row.id());
        });
    }

    private TextDisplay spawnTextDisplay(World world, PlacedFeastRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.98, row.z() + 0.5);
        return world.spawn(loc, TextDisplay.class, display -> {
            display.text(buildHologramComponent(row));
            display.setBillboard(Display.Billboard.CENTER);
            display.setAlignment(TextDisplay.TextAlignment.CENTER);
            display.setShadowed(true);
            display.setSeeThrough(false);
            display.setDefaultBackground(false);
            display.setBackgroundColor(Color.fromARGB(130, 26, 26, 28));
            display.setLineWidth(200);
            display.setViewRange(0.45f);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(0f, 0f, 1f, 0f),
                    new Vector3f(0.75f, 0.75f, 0.75f),
                    new AxisAngle4f(0f, 0f, 1f, 0f)));
            tagEntity(display.getPersistentDataContainer(), row.id());
        });
    }

    private Interaction spawnInteraction(World world, PlacedFeastRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y(), row.z() + 0.5);
        return world.spawn(loc, Interaction.class, interaction -> {
            interaction.setInteractionWidth(0.95f);
            interaction.setInteractionHeight(0.65f);
            interaction.setResponsive(true);
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            tagEntity(interaction.getPersistentDataContainer(), row.id());
        });
    }

    private static Component buildHologramComponent(PlacedFeastRow row) {
        NamedTextColor titleColor = row.stars() >= 3
                ? NamedTextColor.GOLD
                : (row.stars() == 2 ? NamedTextColor.YELLOW : NamedTextColor.WHITE);
        Component line1 = Component.text(
                        row.displayName() + " " + CookingTexts.starsSolid(row.stars()), titleColor)
                .decoration(TextDecoration.BOLD, row.stars() >= 3);

        String credit = (row.ownerName().isBlank() ? "名もなき料理人" : row.ownerName()) + " 作";
        if (!row.fishCredit().isBlank()) {
            credit += " / 釣獲: " + row.fishCredit();
        }
        Component line2 = Component.text(credit, NamedTextColor.GRAY);

        String servingsText = FeastLogic.formatServingsLabel(row.servingsLeft(), row.maxServings());
        boolean gatheringActive = FeastLogic.isDandanBonusActive(row.eaters());
        Component line3 = gatheringActive
                ? Component.text(servingsText + " [団らんボーナス中]", NamedTextColor.GREEN)
                : Component.text(servingsText + " (右クリックで取り分け)", NamedTextColor.AQUA);

        return line1.append(Component.newline()).append(line2).append(Component.newline()).append(line3);
    }

    private StoredDishMeta reconstructDishMeta(PlacedFeastRow row) {
        boolean hasPersisted = !row.buffs().isEmpty() || row.satiety() || row.bizarre();
        List<BuffSpec> buffs = !row.buffs().isEmpty()
                ? row.buffs()
                : (hasPersisted ? List.of() : resolveScaledBuffs(row));
        boolean bizarre = hasPersisted ? row.bizarre() : findAiRecord(row).map(AiRecipeRecord::bizarre).orElse(false);
        boolean satiety = !bizarre && (hasPersisted ? row.satiety() : resolveSatiety(row, buffs));
        String comment = !row.aiComment().isBlank()
                ? row.aiComment()
                : findAiRecord(row).map(AiRecipeRecord::comment).orElse("");
        return new StoredDishMeta(
                row.dishId(),
                row.displayName(),
                row.stars(),
                row.maxServings(),
                row.ownerUuid(),
                row.ownerName(),
                true,
                row.aiComboHash(),
                row.vesselKey(),
                comment,
                bizarre,
                row.fishCredit(),
                row.fishHabitat(),
                buffs,
                satiety);
    }

    private ItemStack reconstructDishItem(PlacedFeastRow row) {
        UUID chefUuid = null;
        try {
            if (!row.ownerUuid().isBlank()) {
                chefUuid = UUID.fromString(row.ownerUuid());
            }
        } catch (IllegalArgumentException ignored) {
        }
        StoredDishMeta meta = reconstructDishMeta(row);
        FishBonusLogic.FishEvaluation fishEval = new FishBonusLogic.FishEvaluation(
                0,
                false,
                0,
                List.of(),
                false,
                FishBonusLogic.isBigCatchCredit(row.fishCredit()),
                "LEGENDARY".equals(row.fishHabitat()),
                false,
                row.fishCredit(),
                row.fishHabitat(),
                false,
                "");
        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent()) {
            ItemStack dish = CookingItems.createStandardDish(
                    stdOpt.get(),
                    row.stars(),
                    row.maxServings(),
                    chefUuid,
                    row.ownerName(),
                    fishEval,
                    meta.buffs(),
                    meta.satiety());
            return row.visualId() == null || row.visualId().isBlank()
                    ? dish : CookingItems.withVisualId(dish, row.visualId());
        }
        AiRecipeRecord record = findAiRecord(row).orElseGet(() -> new AiRecipeRecord(
                row.aiComboHash().isBlank() ? row.dishId() : row.aiComboHash(),
                DishStation.CAULDRON,
                List.of(),
                row.displayName(),
                meta.aiComment(),
                3,
                AiVesselType.fromId(row.vesselKey()),
                meta.bizarre(),
                meta.buffs(),
                row.ownerUuid(),
                row.ownerName(),
                1,
                row.placedAtMs(),
                !meta.aiComment().isBlank(),
                false));
        ItemStack dish = CookingItems.createAiDish(
                record, row.stars(), row.maxServings(), chefUuid, row.ownerName(), fishEval, meta.buffs(), meta.satiety());
        return row.visualId() == null || row.visualId().isBlank()
                ? dish : CookingItems.withVisualId(dish, row.visualId());
    }

    private List<BuffSpec> resolveScaledBuffs(PlacedFeastRow row) {
        double mult = row.stars() >= 3 ? 1.5 : (row.stars() == 2 ? 1.25 : 1.0);
        boolean ampUpgrade = row.stars() >= 2;
        List<BuffSpec> raw = new ArrayList<>();

        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent()) {
            for (BuffSpec spec : stdOpt.get().buffs()) {
                if (spec.hasPotionEffect()) {
                    int nextAmp = ampUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                    int nextDur = (int) Math.round(spec.durationSeconds() * mult);
                    CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                            .ifPresent(raw::add);
                }
            }
        } else {
            Optional<AiRecipeRecord> aiOpt = findAiRecord(row);
            if (aiOpt.isPresent()) {
                if (aiOpt.get().bizarre()) {
                    return aiOpt.get().buffs();
                }
                for (BuffSpec spec : aiOpt.get().buffs()) {
                    if (spec.hasPotionEffect()) {
                        int nextAmp = ampUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                        int nextDur = (int) Math.round(spec.durationSeconds() * mult);
                        CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                                .ifPresent(raw::add);
                    }
                }
            }
        }

        if ("NETHER_LAVA".equals(row.fishHabitat())) {
            int dur = (int) Math.round(240 * mult);
            CookingBuffCaps.clamp(BuffSpec.potion("FIRE_RESISTANCE", 0, dur)).ifPresent(raw::add);
        } else if ("END".equals(row.fishHabitat())) {
            int dur = (int) Math.round(240 * mult);
            CookingBuffCaps.clamp(BuffSpec.potion("NIGHT_VISION", 0, dur)).ifPresent(raw::add);
            CookingBuffCaps.clamp(BuffSpec.potion("SLOW_FALLING", 0, dur)).ifPresent(raw::add);
        }
        if (raw.isEmpty()) {
            CookingBuffCaps.clamp(BuffSpec.withSatiety("SPEED", 0, (int) Math.round(240 * mult)))
                    .ifPresent(raw::add);
        }
        return CookingBuffCaps.clampAll(raw);
    }

    private boolean resolveSatiety(PlacedFeastRow row, List<BuffSpec> resolvedBuffs) {
        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent() && stdOpt.get().satiety()) {
            return true;
        }
        Optional<AiRecipeRecord> aiOpt = findAiRecord(row);
        if (aiOpt.isPresent()) {
            if (aiOpt.get().bizarre()) {
                return false;
            }
            if (aiOpt.get().buffs().stream().anyMatch(BuffSpec::satiety)) {
                return true;
            }
        }
        return resolvedBuffs.stream().anyMatch(BuffSpec::satiety);
    }

    private Optional<AiRecipeRecord> findAiRecord(PlacedFeastRow row) {
        String hash = !row.aiComboHash().isBlank() ? row.aiComboHash() : row.dishId();
        if (hash == null || !hash.startsWith("ai:")) {
            return Optional.empty();
        }
        try {
            return database.findAiRecipe(hash);
        } catch (SQLException ex) {
            return Optional.empty();
        }
    }

    private void removeFeastVisualsAndMaps(PlacedFeastRow row) {
        feastsById.remove(row.id());
        idByPos.remove(new BlockPosKey(row.world(), row.x(), row.y(), row.z()));
        FeastVisuals visuals = visualsById.remove(row.id());
        if (visuals != null) {
            removeEntityByUuid(visuals.itemDisplayUuid);
            removeEntityByUuid(visuals.textDisplayUuid);
            removeEntityByUuid(visuals.interactionUuid);
        }
    }

    private int countOwnedFeasts(UUID ownerUuid) {
        try {
            return database.countFeastsByOwner(ownerUuid);
        } catch (SQLException ex) {
            String key = ownerUuid.toString();
            int count = 0;
            for (PlacedFeastRow row : feastsById.values()) {
                if (key.equalsIgnoreCase(row.ownerUuid())) {
                    count++;
                }
            }
            return count;
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
                if (isFeastEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private static void tagEntity(PersistentDataContainer pdc, String feastId) {
        pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, ENTITY_KIND_FEAST);
        pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, feastId);
    }

    private static boolean isFeastEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_FEAST.equals(kind);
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

    private static float normalizeYaw(float rawYaw) {
        float yaw = rawYaw % 360.0f;
        if (yaw < 0.0f) {
            yaw += 360.0f;
        }
        return yaw;
    }

    public static boolean isDisallowedSupportBlock(Material type) {
        return type == Material.WATER_CAULDRON
                || type == Material.CAULDRON
                || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE;
    }
}
