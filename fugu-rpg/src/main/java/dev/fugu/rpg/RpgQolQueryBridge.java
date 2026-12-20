package dev.fugu.rpg;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.rpg.hunt.HuntService;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a QoL SPI bridge for FuguRpg (hunt colosseum world/arena, hunt entities, hunt
 * participation/return guards, and ATK06/ATK07 directional-reach ownership).
 *
 * <p>Common provider contract: when the backing store loaded successfully and the target
 * chunk is loaded, non-target / unsupported entities return {@code PROVEN_UNOWNED}; {@code
 * UNKNOWN} is returned only when the store is not loaded, the world/chunk is not loaded, or
 * the entity cannot be found in a loaded world. {@code HuntService} is used read-only through
 * its existing public API ({@code colosseum().isColosseumWorld(World)}, {@code
 * isProtectedColosseum(Location)}, {@code isHuntEntity(Entity)}, {@code isParticipant(UUID)});
 * it is not modified.
 */
public final class RpgQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {
    public static final String PROVIDER_ID = "fugu-rpg-qol";
    public static final String PLUGIN_NAME = "FuguRpg";

    private final AttackTreeService attackTree;
    private final HuntService hunt;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);

    public RpgQolQueryBridge(AttackTreeService attackTree, HuntService hunt) {
        this.attackTree = attackTree;
        this.hunt = hunt;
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
        return attackTree == null ? 0L : Math.max(0L, attackTree.loadGeneration());
    }

    @Override
    public boolean isReady() {
        return attackTree != null
                && attackTree.isLoadedSuccessfully()
                && attackTree.loadGeneration() > 0L;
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
        boolean owned = false;
        if (hunt != null) {
            if (hunt.colosseum().isColosseumWorld(world)) {
                owned = true;
            } else if (hunt.isProtectedColosseum(new Location(world, x, y, z))) {
                owned = true;
            }
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "hunt colosseum world or arena")
                : BlockOwnershipQueryResult.provenUnowned("not a hunt cell");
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
        boolean owned = hunt != null && hunt.isHuntEntity(entity);
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "hunt entity")
                : BlockOwnershipQueryResult.provenUnowned("not a hunt entity");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (!isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (hunt != null && hunt.isParticipant(playerId)) {
            return ActionGuardDecision.DENIED;
        }
        if (actionKind == ActionKind.ATTACK_THROUGH && attackTree.hasDirectionalReach(playerId)) {
            return ActionGuardDecision.DENIED;
        }
        return ActionGuardDecision.ALLOWED;
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (!isReady()) {
            return RespawnRightDecision.UNKNOWN;
        }
        if (playerId == null || context == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        if (context.deathWorldId() != null && worldById(context.deathWorldId()) == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        if (hunt != null) {
            if (hunt.isParticipant(playerId)) {
                return RespawnRightDecision.WILL_OVERRIDE;
            }
            if (hunt.colosseum().hasReturnLocation(playerId) && diedInColosseum(context)) {
                return RespawnRightDecision.WILL_OVERRIDE;
            }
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

    private boolean diedInColosseum(RespawnContext context) {
        if (context == null || context.deathWorldId() == null || hunt == null) {
            return false;
        }
        World deathWorld = worldById(context.deathWorldId());
        return deathWorld != null && hunt.colosseum().isColosseumWorld(deathWorld);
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
