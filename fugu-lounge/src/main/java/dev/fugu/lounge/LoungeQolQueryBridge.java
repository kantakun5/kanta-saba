package dev.fugu.lounge;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/**
 * B-243a QoL SPI bridge for FuguLounge (all placed tables including 3D life-game, darts and
 * their support cells, lounge-tagged entities, and seated-game participation guards).
 *
 * <p>Common provider contract: when the DB store loaded successfully and the target chunk is
 * loaded, non-target / unsupported entities return {@code PROVEN_UNOWNED}; {@code UNKNOWN} is
 * returned only when the store is not loaded, the world/chunk is not loaded, or the entity
 * cannot be found in a loaded world. Queries never force a chunk load and never mutate state.
 * Readiness combines {@link LoungeInstallationManager#isDbLoadedSuccessfully()} with {@code
 * loadGeneration() > 0}.
 */
public final class LoungeQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {
    public static final String PROVIDER_ID = "fugu-lounge-qol";
    public static final String PLUGIN_NAME = "FuguLounge";

    private final LoungeInstallationManager installationManager;
    private final LoungeParticipationRegistry participationRegistry;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);

    public LoungeQolQueryBridge(
            LoungeInstallationManager installationManager,
            LoungeParticipationRegistry participationRegistry) {
        this.installationManager = installationManager;
        this.participationRegistry = participationRegistry;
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
        return installationManager == null ? 0L : Math.max(0L, installationManager.loadGeneration());
    }

    @Override
    public boolean isReady() {
        return installationManager != null
                && installationManager.isDbLoadedSuccessfully()
                && installationManager.loadGeneration() > 0L;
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
        boolean owned = installationManager.isProtectedBlock(block);
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "lounge installation cell")
                : BlockOwnershipQueryResult.provenUnowned("not a lounge installation cell");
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
        boolean owned = LoungeInstallationManager.isLoungeTaggedEntity(entity);
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "lounge installation entity")
                : BlockOwnershipQueryResult.provenUnowned("not a lounge entity");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (!isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (participationRegistry != null && participationRegistry.isParticipating(playerId)) {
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
        // A seated/participating player is returned to the lounge flow by the lounge itself;
        // everyone else keeps the vanilla respawn destination.
        if (participationRegistry != null && participationRegistry.isParticipating(playerId)) {
            return RespawnRightDecision.WILL_OVERRIDE;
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
