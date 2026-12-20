package dev.fugu.potions;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.potions.alchemy.AlchemyCauldronManager;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a QoL SPI bridge for FuguPotions (2x2x3 forbidden alchemy furnaces, temporary ice,
 * decoys, dash-wind and stirring guards).
 *
 * <p>Common provider contract: when the backing store is loaded successfully and the target
 * chunk is loaded, non-target / unsupported entities return {@code PROVEN_UNOWNED}; {@code
 * UNKNOWN} is returned only when the store is not loaded, the world/chunk is not loaded, or the
 * entity cannot be found in a loaded world. Queries never force a chunk load and never mutate
 * state (pure reads only: no {@code getOrCreate}/{@code computeIfAbsent}).
 */
public final class PotionsQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {
    public static final String PROVIDER_ID = "fugu-potions-qol";
    public static final String PLUGIN_NAME = "FuguPotions";

    private final PotionService service;
    private final AlchemyCauldronManager manager;
    private final PotionSpecialEffects specialEffects;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);

    public PotionsQolQueryBridge(PotionService service, AlchemyCauldronManager manager) {
        this.service = service;
        this.manager = manager;
        this.specialEffects = service == null ? null : service.specialEffects();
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
        return manager == null ? 0L : Math.max(0L, manager.loadGeneration());
    }

    @Override
    public boolean isReady() {
        return manager != null && manager.isLoadedSuccessfully() && manager.loadGeneration() > 0L;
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
        boolean owned =
                manager.isAlchemyBlockOrSupport(worldId, x, y, z)
                        || (specialEffects != null && specialEffects.isTempIceBlock(worldId, x, y, z));
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "alchemy furnace or temp ice")
                : BlockOwnershipQueryResult.provenUnowned("not an alchemy furnace cell");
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
        if (world == null || !world.isChunkLoaded(entity.getLocation().getBlockX() >> 4, entity.getLocation().getBlockZ() >> 4)) {
            return BlockOwnershipQueryResult.unknown("entity chunk not loaded");
        }
        boolean owned =
                manager.isProtectedEntity(entity)
                        || (specialEffects != null && specialEffects.isOwnedDecoy(entity));
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "alchemy furnace entity or decoy")
                : BlockOwnershipQueryResult.provenUnowned("not an alchemy entity");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (!isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (manager.isPlayerBrewing(playerId)) {
            return ActionGuardDecision.DENIED;
        }
        if (service != null && service.isDashWindActive(playerId) && isRightClickAction(actionKind)) {
            return ActionGuardDecision.DENIED;
        }
        return ActionGuardDecision.ALLOWED;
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

    private static boolean isRightClickAction(ActionKind kind) {
        return switch (kind) {
            case GENERIC_QOL,
                    CONCRETE_MIX,
                    INVISIBLE_FRAME_TOGGLE,
                    INSPECT_STICK,
                    DOUBLE_DOORS,
                    ATTACK_THROUGH,
                    SNOWBALL_FIGHT,
                    LOADER_INTERACT,
                    ATTOLLO_ELEVATOR -> true;
            default -> false;
        };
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
