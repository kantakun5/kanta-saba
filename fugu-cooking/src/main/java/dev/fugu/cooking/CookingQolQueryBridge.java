package dev.fugu.cooking;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.station.SkilletCookingManager;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/**
 * B-243a QoL SPI bridge for FuguCooking (cooking cauldrons and their campfire supports,
 * skillets, kitchen stations, feast displays, custom crops/farmland, and cooking-minigame
 * action guards).
 *
 * <p>Common provider contract: when the backing stores loaded successfully and the target
 * chunk is loaded, non-target / unsupported entities return {@code PROVEN_UNOWNED}; {@code
 * UNKNOWN} is returned only when a store is not loaded, the world/chunk is not loaded, or the
 * entity cannot be found in a loaded world. Queries never force a chunk load and never mutate
 * state (pure reads only; no {@code computeIfAbsent}).
 */
public final class CookingQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {
    public static final String PROVIDER_ID = "fugu-cooking-qol";
    public static final String PLUGIN_NAME = "FuguCooking";

    private final CauldronCookingManager cauldronManager;
    private final SkilletCookingManager skilletManager;
    private final KitchenStationManager kitchenStationManager;
    private final CropManager cropManager;
    private final FeastDisplayManager feastManager;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);

    public CookingQolQueryBridge(
            CauldronCookingManager cauldronManager,
            SkilletCookingManager skilletManager,
            KitchenStationManager kitchenStationManager,
            CropManager cropManager,
            FeastDisplayManager feastManager) {
        this.cauldronManager = cauldronManager;
        this.skilletManager = skilletManager;
        this.kitchenStationManager = kitchenStationManager;
        this.cropManager = cropManager;
        this.feastManager = feastManager;
    }

    /** Called by the plugin on every (re-)registration; generations never decrease. */
    public void markRegistered() {
        registrationGeneration.incrementAndGet();
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String pluginName() {
        return PLUGIN_NAME;
    }

    @Override
    public long registrationGeneration() {
        return registrationGeneration.get();
    }

    @Override
    public long loadGeneration() {
        long gen = 0L;
        if (cropManager != null) {
            gen = Math.max(gen, cropManager.loadGeneration());
        }
        if (feastManager != null) {
            gen = Math.max(gen, feastManager.loadGeneration());
        }
        if (skilletManager != null) {
            gen = Math.max(gen, skilletManager.loadGeneration());
        }
        if (kitchenStationManager != null) {
            gen = Math.max(gen, kitchenStationManager.loadGeneration());
        }
        return Math.max(0L, gen);
    }

    @Override
    public boolean isReady() {
        boolean anyReady = false;
        if (cropManager != null) {
            if (!cropManager.isLoadedSuccessfully() || cropManager.loadGeneration() <= 0L) {
                return false;
            }
            anyReady = true;
        }
        if (feastManager != null) {
            if (!feastManager.isLoadedSuccessfully() || feastManager.loadGeneration() <= 0L) {
                return false;
            }
            anyReady = true;
        }
        if (skilletManager != null) {
            if (!skilletManager.isLoadedSuccessfully() || skilletManager.loadGeneration() <= 0L) {
                return false;
            }
            anyReady = true;
        }
        if (kitchenStationManager != null) {
            if (!kitchenStationManager.isLoadedSuccessfully()
                    || kitchenStationManager.loadGeneration() <= 0L) {
                return false;
            }
            anyReady = true;
        }
        return anyReady;
    }

    @Override
    public boolean isExplicitlyDisabled() {
        return false;
    }

    @Override
    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("store not loaded");
        }
        World world = worldById(worldId);
        if (world == null) {
            return BlockOwnershipQueryResult.unknown("world not loaded");
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        Block block = world.getBlockAt(x, y, z);
        boolean owned =
                (cauldronManager != null && cauldronManager.isCookingCauldronOrSupport(block))
                        || (skilletManager != null
                                && skilletManager.findSkilletAt(world, x, y, z).isPresent())
                        || (kitchenStationManager != null
                                && kitchenStationManager.findStationAt(world, x, y, z).isPresent())
                        || (feastManager != null && feastManager.findFeastAt(world, x, y, z).isPresent())
                        || (cropManager != null && cropManager.findCropAt(world, x, y, z).isPresent());
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "cooking station, feast or crop cell")
                : BlockOwnershipQueryResult.provenUnowned("not a cooking cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("store not loaded");
        }
        if (worldId == null || entityId == null) {
            return BlockOwnershipQueryResult.unknown("world or entity id missing");
        }
        Entity entity = entityById(entityId);
        if (entity == null) {
            return BlockOwnershipQueryResult.unknown("entity not found in loaded world");
        }
        World world = entity.getWorld();
        if (world == null
                || !world.isChunkLoaded(
                        entity.getLocation().getBlockX() >> 4, entity.getLocation().getBlockZ() >> 4)) {
            return BlockOwnershipQueryResult.unknown("entity chunk not loaded");
        }
        boolean owned =
                (cauldronManager != null && cauldronManager.isPotItemEntity(entity))
                        || (skilletManager != null && skilletManager.resolveSkilletId(entity).isPresent())
                        || (kitchenStationManager != null
                                && kitchenStationManager.resolveStationId(entity).isPresent())
                        || (feastManager != null && feastManager.resolveFeastId(entity).isPresent())
                        || (cropManager != null && cropManager.resolveCropId(entity).isPresent());
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "cooking station entity")
                : BlockOwnershipQueryResult.provenUnowned("not a cooking entity");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (!isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        boolean busy =
                (cauldronManager != null && cauldronManager.isPlayerCookingOrMinigaming(playerId))
                        || (skilletManager != null && skilletManager.isPlayerMinigaming(playerId))
                        || (kitchenStationManager != null
                                && kitchenStationManager.isPlayerMinigaming(playerId))
                        || (cropManager != null && cropManager.isPlayerMinigaming(playerId))
                        || (feastManager != null && feastManager.isPlayerMinigaming(playerId));
        return busy ? ActionGuardDecision.DENIED : ActionGuardDecision.ALLOWED;
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (!isReady()) {
            return RespawnRightDecision.UNKNOWN;
        }
        if (playerId == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        return RespawnRightDecision.NOT_OVERRIDDEN;
    }

    @Override
    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        if (!isReady()) {
            return RetaliationExposure.UNKNOWN;
        }
        if (entityOrPlayerId == null) {
            return RetaliationExposure.UNKNOWN;
        }
        return RetaliationExposure.NONE;
    }

    private static World worldById(UUID worldId) {
        if (worldId == null) {
            return null;
        }
        try {
            return Bukkit.getWorld(worldId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Entity entityById(UUID entityId) {
        try {
            return Bukkit.getEntity(entityId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
