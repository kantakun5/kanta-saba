package dev.fugu.fishing;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a section 1.4 row 9: {@code FuguFishing} providers — {@link ProtectedBlockQuerySpi}
 * (aquarium/gyotaku occupied cells + support/backing) and {@link PlayerActionGuardSpi}
 * (pull-minigame active player).
 *
 * <p>Common contract: when the display store loaded successfully and the target chunk is
 * loaded, a non-target cell or a non-display entity returns {@code PROVEN_UNOWNED};
 * {@code UNKNOWN} is returned only for a not-loaded store, an unresolvable world, an unloaded
 * chunk, or an unresolvable entity. Guard queries deny only while a pull minigame is active;
 * fishing never overrides respawn and adds no damage retaliation. Queries have no side effects.
 */
public final class FishingQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    public static final String PROVIDER_ID = "fugu-fishing-qol";
    public static final String PLUGIN_NAME = "FuguFishing";

    private final FishDisplayManager displayManager;
    private final Predicate<UUID> pullMinigameActive;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;

    public FishingQolQueryBridge(
            FishDisplayManager displayManager,
            PullMinigameService pullMinigameService,
            long registrationGeneration) {
        this(
                displayManager,
                pullMinigameService == null ? id -> false : pullMinigameService::isActive,
                registrationGeneration,
                false,
                FishingQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                FishingQolQueryBridge::resolveEntity);
    }

    FishingQolQueryBridge(
            FishDisplayManager displayManager,
            Predicate<UUID> pullMinigameActive,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver) {
        this.displayManager = displayManager;
        this.pullMinigameActive = pullMinigameActive;
        this.registrationGeneration = Math.max(1L, registrationGeneration);
        this.explicitlyDisabled = explicitlyDisabled;
        this.worldResolver = worldResolver;
        this.chunkLookup = chunkLookup;
        this.entityResolver = entityResolver;
    }

    private static World resolveWorld(UUID worldId) {
        if (worldId == null) {
            return null;
        }
        try {
            return Bukkit.getServer() == null ? null : Bukkit.getWorld(worldId);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static Entity resolveEntity(UUID entityId) {
        if (entityId == null) {
            return null;
        }
        try {
            return Bukkit.getServer() == null ? null : Bukkit.getEntity(entityId);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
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
        return registrationGeneration;
    }

    @Override
    public long loadGeneration() {
        return displayManager == null ? 0L : displayManager.loadGeneration();
    }

    @Override
    public boolean isReady() {
        return !explicitlyDisabled
                && displayManager != null
                && displayManager.isLoadedSuccessfully()
                && loadGeneration() > 0;
    }

    @Override
    public boolean isExplicitlyDisabled() {
        return explicitlyDisabled;
    }

    @Override
    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (worldId == null || !isReady() || worldResolver == null || chunkLookup == null) {
            return BlockOwnershipQueryResult.unknown("fishing display store not ready");
        }
        World world;
        try {
            world = worldResolver.apply(worldId);
            if (world == null) {
                return BlockOwnershipQueryResult.unknown("world not loaded");
            }
            if (!chunkLookup.isChunkLoaded(world, x >> 4, z >> 4)) {
                return BlockOwnershipQueryResult.unknown("chunk not loaded");
            }
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("world resolution failed");
        }
        boolean owned;
        try {
            String worldName = world.getName();
            owned =
                    displayManager.isProtectedBlock(worldName, x, y, z)
                            || displayManager.isOccupiedCell(worldName, x, y, z);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("display lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "fish display cell/support")
                : BlockOwnershipQueryResult.provenUnowned("not a fish display cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("fishing display store not ready");
        }
        Entity entity;
        try {
            entity = entityResolver.apply(entityId);
            if (entity == null) {
                return BlockOwnershipQueryResult.unknown("entity not loaded");
            }
            Objects.requireNonNull(entity.getUniqueId(), "entity id");
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        boolean owned;
        try {
            owned = FishDisplayManager.isOwnedDisplayEntity(entity);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "fish display entity")
                : BlockOwnershipQueryResult.provenUnowned("not a fish display entity");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (explicitlyDisabled) {
            return ActionGuardDecision.ALLOWED;
        }
        if (playerId == null || !isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        try {
            boolean active = pullMinigameActive != null && pullMinigameActive.test(playerId);
            return active ? ActionGuardDecision.DENIED : ActionGuardDecision.ALLOWED;
        } catch (RuntimeException ex) {
            return ActionGuardDecision.UNKNOWN;
        }
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (explicitlyDisabled) {
            return RespawnRightDecision.NOT_OVERRIDDEN;
        }
        if (playerId == null || context == null || !isReady()) {
            return RespawnRightDecision.UNKNOWN;
        }
        // Fishing never substitutes a respawn destination.
        return RespawnRightDecision.NOT_OVERRIDDEN;
    }

    @Override
    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        if (explicitlyDisabled) {
            return RetaliationExposure.NONE;
        }
        if (entityOrPlayerId == null || !isReady()) {
            return RetaliationExposure.UNKNOWN;
        }
        // Fishing displays/minigames add no damage-retaliation exposure.
        return RetaliationExposure.NONE;
    }
}
