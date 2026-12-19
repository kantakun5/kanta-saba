package dev.fugu.cooking.farming;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlantedCropRow;
import dev.fugu.cooking.items.CookingItems;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Manages SQLite-persisted 3D crops ({@link ItemDisplay} + {@link Interaction} hitboxes,
 * {@code setPersistent(false)}, chunk resync, growth ticks, and cleanup).
 */
public final class CropManager {
    public static final String ENTITY_KIND_CROP = "crop";

    private record BlockPosKey(String world, int x, int y, int z) {}

    private static final class CropVisuals {
        UUID displayUuid;
        UUID interactionUuid;
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final Map<String, PlantedCropRow> cropsById = new HashMap<>();
    private final Map<BlockPosKey, String> idByPos = new HashMap<>();
    private final Map<String, CropVisuals> visualsById = new HashMap<>();
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private BukkitTask growthTask;

    public CropManager(Plugin plugin, CookingConfig config, CookingDatabase database) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
    }

    public void start() {
        cleanupOrphanEntitiesInLoadedWorlds();
        cropsById.clear();
        idByPos.clear();
        visualsById.clear();
        try {
            for (PlantedCropRow row : database.listAllCrops()) {
                cropsById.put(row.id(), row);
                idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
            }
            loadedSuccessfully = true;
            loadGeneration++;
        } catch (SQLException ex) {
            loadedSuccessfully = false;
            plugin.getLogger().log(Level.WARNING, "Failed to load planted_crops from database", ex);
        }

        for (PlantedCropRow row : new ArrayList<>(cropsById.values())) {
            World world = plugin.getServer().getWorld(row.world());
            if (world != null && world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
                syncLoadedCrop(world, row);
            }
        }
        if (growthTask == null) {
            growthTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickGrowth, 100L, 100L);
        }
    }

    public void stop() {
        if (growthTask != null) {
            growthTask.cancel();
            growthTask = null;
        }
        for (CropVisuals visuals : visualsById.values()) {
            removeEntityByUuid(visuals.displayUuid);
            removeEntityByUuid(visuals.interactionUuid);
        }
        visualsById.clear();
        cleanupOrphanEntitiesInLoadedWorlds();
        cropsById.clear();
        idByPos.clear();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class)) {
                if (isCropEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    public int clearAllCrops() {
        List<PlantedCropRow> snapshot = new ArrayList<>(cropsById.values());
        int removed = 0;
        for (PlantedCropRow row : snapshot) {
            if (removeCropRow(row, false, null)) {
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

    /** Crops have no minigame session; always {@code false} (pure read). */
    public boolean isPlayerMinigaming(UUID playerId) {
        return false;
    }

    public Optional<PlantedCropRow> findCropById(String cropId) {
        if (cropId == null || cropId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(cropsById.get(cropId));
    }

    public Optional<PlantedCropRow> findCropAt(World world, int x, int y, int z) {
        if (world == null) {
            return Optional.empty();
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(cropsById.get(id));
    }

    public Optional<String> resolveCropId(Entity entity) {
        if (!isCropEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? Optional.empty() : Optional.of(id);
    }

    public boolean plantCrop(Player player, Block farmlandBlock, CropType cropType, EquipmentSlot hand) {
        if (player == null || farmlandBlock == null || cropType == null) {
            return false;
        }
        World world = farmlandBlock.getWorld();
        if (CropLogic.isRaidWorld(world.getName())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("レイドワールドでは作物を植えられません", NamedTextColor.RED));
            return false;
        }
        if (farmlandBlock.getType() != Material.FARMLAND) {
            return false;
        }
        Block above = farmlandBlock.getRelative(BlockFace.UP);
        if (!above.getType().isAir()) {
            return false;
        }
        ItemStack heldItem = hand == null ? null : player.getInventory().getItem(hand);
        if (!CookingRegionGuard.canPlace(player, above, farmlandBlock, heldItem, hand)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("保護領域のため、ここには植えられません", NamedTextColor.RED));
            return false;
        }
        BlockPosKey posKey = new BlockPosKey(world.getName(), above.getX(), above.getY(), above.getZ());
        if (idByPos.containsKey(posKey)) {
            return false;
        }

        int owned = countOwnedCrops(player.getUniqueId());
        if (!CropLogic.canPlantMore(owned, config.maxCropsPerPlayer())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "作物の設置上限（" + config.maxCropsPerPlayer() + " 株）に達しています", NamedTextColor.RED));
            return false;
        }

        long nowMs = System.currentTimeMillis();
        long nextGrowAt = CropLogic.nextGrowAtMs(nowMs, 0, config.cropStageSeconds());
        String id = UUID.randomUUID().toString();
        PlantedCropRow row = new PlantedCropRow(
                id,
                world.getName(),
                above.getX(),
                above.getY(),
                above.getZ(),
                cropType.id(),
                0,
                player.getUniqueId().toString(),
                nowMs,
                nextGrowAt);
        try {
            database.insertCrop(row);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert planted crop", ex);
            return false;
        }
        cropsById.put(id, row);
        idByPos.put(posKey, id);
        spawnVisuals(world, row, cropType);

        if (player.getGameMode() != GameMode.CREATIVE && hand != null) {
            ItemStack used = player.getInventory().getItem(hand);
            if (used != null && used.getAmount() > 0) {
                used.setAmount(used.getAmount() - 1);
                player.getInventory().setItem(hand, used.getAmount() <= 0 ? null : used);
            }
        }
        Location fxLoc = new Location(world, above.getX() + 0.5, above.getY() + 0.2, above.getZ() + 0.5);
        world.playSound(fxLoc, Sound.ITEM_CROP_PLANT, 0.8f, 1.05f);
        world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 4, 0.2, 0.1, 0.2, 0.0);
        return true;
    }

    public boolean applyBoneMeal(Player player, String cropId, EquipmentSlot hand) {
        PlantedCropRow row = cropsById.get(cropId);
        if (row == null || CropLogic.isMature(row.stage())) {
            return false;
        }
        Optional<CropType> optCrop = CropType.byId(row.cropType());
        if (optCrop.isEmpty()) {
            return false;
        }
        World world = plugin.getServer().getWorld(row.world());
        if (world == null) {
            return false;
        }

        int steps = CropLogic.boneMealSteps(ThreadLocalRandom.current());
        int nextStage = CropLogic.advanceStage(row.stage(), steps);
        long nowMs = System.currentTimeMillis();
        long nextGrowAt = CropLogic.nextGrowAtMs(nowMs, nextStage, config.cropStageSeconds());
        if (!updateStage(row, optCrop.get(), nextStage, nextGrowAt, world)) {
            return false;
        }

        if (player != null && player.getGameMode() != GameMode.CREATIVE && hand != null) {
            ItemStack used = player.getInventory().getItem(hand);
            if (used != null && used.getType() == Material.BONE_MEAL && used.getAmount() > 0) {
                used.setAmount(used.getAmount() - 1);
                player.getInventory().setItem(hand, used.getAmount() <= 0 ? null : used);
            }
        }
        Location fxLoc = new Location(world, row.x() + 0.5, row.y() + 0.35, row.z() + 0.5);
        world.playSound(fxLoc, Sound.ITEM_BONE_MEAL_USE, 0.8f, 1.0f);
        world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 8, 0.25, 0.2, 0.25, 0.0);
        return true;
    }

    public boolean harvestOrBreak(Player player, String cropId, boolean dropItems) {
        PlantedCropRow row = cropsById.get(cropId);
        if (row == null) {
            return false;
        }
        return removeCropRow(row, dropItems, player);
    }

    public boolean removeCropAt(World world, int x, int y, int z, boolean dropItems) {
        if (world == null) {
            return false;
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        if (id == null) {
            return false;
        }
        PlantedCropRow row = cropsById.get(id);
        return row != null && removeCropRow(row, dropItems, null);
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (Entity entity : event.getEntities()) {
            if (!isCropEntity(entity)) {
                continue;
            }
            Optional<String> optId = resolveCropId(entity);
            if (optId.isEmpty() || !cropsById.containsKey(optId.get())) {
                entity.remove();
                continue;
            }
            CropVisuals tracked = visualsById.get(optId.get());
            UUID uuid = entity.getUniqueId();
            if (tracked == null || (!uuid.equals(tracked.displayUuid) && !uuid.equals(tracked.interactionUuid))) {
                entity.remove();
            }
        }

        for (PlantedCropRow row : new ArrayList<>(cropsById.values())) {
            if (worldName.equals(row.world()) && (row.x() >> 4) == cx && (row.z() >> 4) == cz) {
                syncLoadedCrop(world, row);
            }
        }
    }

    public void notifyInspect(Player player, String cropId) {
        if (player == null) {
            return;
        }
        PlantedCropRow row = cropsById.get(cropId);
        if (row == null) {
            return;
        }
        String name = CropType.byId(row.cropType()).map(CropType::displayName).orElse(row.cropType());
        if (CropLogic.isMature(row.stage())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(name + "（収穫可能！クリックで収穫）", NamedTextColor.GREEN));
        } else {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    name + "（成長段階 " + row.stage() + "/" + CropLogic.MAX_STAGE + "・骨粉で促進可）",
                    NamedTextColor.YELLOW));
        }
    }

    private void tickGrowth() {
        long nowMs = System.currentTimeMillis();
        for (PlantedCropRow row : new ArrayList<>(cropsById.values())) {
            if (CropLogic.isMature(row.stage()) || nowMs < row.nextGrowAtMs()) {
                continue;
            }
            Optional<CropType> optCrop = CropType.byId(row.cropType());
            if (optCrop.isEmpty()) {
                continue;
            }
            int steps = CropLogic.catchUpStages(row.stage(), row.nextGrowAtMs(), nowMs, config.cropStageSeconds());
            if (steps <= 0) {
                continue;
            }
            int nextStage = CropLogic.advanceStage(row.stage(), steps);
            long nextGrowAt = CropLogic.nextGrowAtMs(nowMs, nextStage, config.cropStageSeconds());
            World world = plugin.getServer().getWorld(row.world());
            updateStage(row, optCrop.get(), nextStage, nextGrowAt, world);
        }
    }

    private boolean updateStage(
            PlantedCropRow row, CropType cropType, int nextStage, long nextGrowAt, World world) {
        try {
            database.updateCropStage(row.id(), nextStage, nextGrowAt);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to update crop stage id=" + row.id(), ex);
            return false;
        }
        PlantedCropRow updated = new PlantedCropRow(
                row.id(),
                row.world(),
                row.x(),
                row.y(),
                row.z(),
                row.cropType(),
                nextStage,
                row.ownerUuid(),
                row.plantedAtMs(),
                nextGrowAt);
        cropsById.put(row.id(), updated);
        if (world != null && world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
            syncDisplayModel(world, updated, cropType);
            if (CropLogic.isMature(nextStage)) {
                Location fxLoc = new Location(world, row.x() + 0.5, row.y() + 0.4, row.z() + 0.5);
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 4, 0.2, 0.15, 0.2, 0.0);
            }
        }
        return true;
    }

    private boolean removeCropRow(PlantedCropRow row, boolean dropItems, Player actor) {
        cropsById.remove(row.id());
        idByPos.remove(new BlockPosKey(row.world(), row.x(), row.y(), row.z()));
        CropVisuals visuals = visualsById.remove(row.id());
        if (visuals != null) {
            removeEntityByUuid(visuals.displayUuid);
            removeEntityByUuid(visuals.interactionUuid);
        }
        try {
            database.deleteCrop(row.id());
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to delete crop id=" + row.id(), ex);
        }

        World world = plugin.getServer().getWorld(row.world());
        if (world != null && world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
            Location dropLoc = new Location(world, row.x() + 0.5, row.y() + 0.35, row.z() + 0.5);
            world.playSound(dropLoc, Sound.BLOCK_CROP_BREAK, 0.8f, 1.0f);
            boolean shouldDrop = dropItems && (actor == null || actor.getGameMode() != GameMode.CREATIVE);
            if (shouldDrop) {
                CropType.byId(row.cropType()).ifPresent(cropType -> {
                    ThreadLocalRandom rng = ThreadLocalRandom.current();
                    if (CropLogic.isMature(row.stage())) {
                        int ingCount = CropLogic.harvestIngredientCount(rng);
                        int seedCount = CropLogic.harvestSeedCount(rng);
                        world.dropItemNaturally(
                                dropLoc, CookingItems.createIngredient(cropType.harvestIngredient(), ingCount));
                        world.dropItemNaturally(dropLoc, CookingItems.createSeed(cropType, seedCount));
                        world.spawnParticle(Particle.HAPPY_VILLAGER, dropLoc, 6, 0.25, 0.2, 0.25, 0.0);
                    } else {
                        world.dropItemNaturally(dropLoc, CookingItems.createSeed(cropType, 1));
                    }
                });
            }
        }
        return true;
    }

    private void syncLoadedCrop(World world, PlantedCropRow row) {
        Block farmland = world.getBlockAt(row.x(), row.y() - 1, row.z());
        Block current = world.getBlockAt(row.x(), row.y(), row.z());
        if (farmland.getType() != Material.FARMLAND || !current.getType().isAir()) {
            removeCropRow(row, false, null);
            return;
        }
        CropType.byId(row.cropType()).ifPresent(cropType -> ensureVisuals(world, row, cropType));
    }

    private void ensureVisuals(World world, PlantedCropRow row, CropType cropType) {
        CropVisuals visuals = visualsById.computeIfAbsent(row.id(), ignored -> new CropVisuals());
        ItemDisplay display = findEntity(visuals.displayUuid, ItemDisplay.class);
        if (display == null || !display.isValid()) {
            display = spawnDisplay(world, row, cropType);
            visuals.displayUuid = display.getUniqueId();
        } else {
            display.setItemStack(CookingItems.createDisplayModelItem(cropType.stageModelId(row.stage())));
        }

        Interaction hitbox = findEntity(visuals.interactionUuid, Interaction.class);
        if (hitbox == null || !hitbox.isValid()) {
            hitbox = spawnInteraction(world, row);
            visuals.interactionUuid = hitbox.getUniqueId();
        }
    }

    private void syncDisplayModel(World world, PlantedCropRow row, CropType cropType) {
        CropVisuals visuals = visualsById.get(row.id());
        if (visuals == null) {
            ensureVisuals(world, row, cropType);
            return;
        }
        ItemDisplay display = findEntity(visuals.displayUuid, ItemDisplay.class);
        if (display != null && display.isValid()) {
            display.setItemStack(CookingItems.createDisplayModelItem(cropType.stageModelId(row.stage())));
        } else {
            ensureVisuals(world, row, cropType);
        }
    }

    private void spawnVisuals(World world, PlantedCropRow row, CropType cropType) {
        CropVisuals visuals = new CropVisuals();
        visuals.displayUuid = spawnDisplay(world, row, cropType).getUniqueId();
        visuals.interactionUuid = spawnInteraction(world, row).getUniqueId();
        visualsById.put(row.id(), visuals);
    }

    private ItemDisplay spawnDisplay(World world, PlantedCropRow row, CropType cropType) {
        // Model [0..16] bottom sits at y=0 while ItemDisplay origin is model center (8,8,8),
        // and farmland top surface is at (row.y - 0.0625).
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.4375, row.z() + 0.5);
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(CookingItems.createDisplayModelItem(cropType.stageModelId(row.stage())));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setViewRange(0.75f);
            tagEntity(display.getPersistentDataContainer(), row.id());
        });
    }

    private Interaction spawnInteraction(World world, PlantedCropRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y() - 0.0625, row.z() + 0.5);
        return world.spawn(loc, Interaction.class, interaction -> {
            interaction.setInteractionWidth(0.85f);
            interaction.setInteractionHeight(0.85f);
            interaction.setResponsive(true);
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            tagEntity(interaction.getPersistentDataContainer(), row.id());
        });
    }

    private static void tagEntity(PersistentDataContainer pdc, String cropId) {
        pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, ENTITY_KIND_CROP);
        pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, cropId);
    }

    private static boolean isCropEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_CROP.equals(kind);
    }

    private int countOwnedCrops(UUID ownerUuid) {
        try {
            return database.countCropsByOwner(ownerUuid);
        } catch (SQLException ex) {
            String key = ownerUuid.toString();
            int count = 0;
            for (PlantedCropRow row : cropsById.values()) {
                if (key.equals(row.ownerUuid())) {
                    count++;
                }
            }
            return count;
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class)) {
                if (isCropEntity(entity)) {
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
}
