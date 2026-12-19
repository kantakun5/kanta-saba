package dev.fugu.raid;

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
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * B-243a section 1.4 row 8: {@code FuguRaid} providers — {@link ProtectedBlockQuerySpi}
 * (whole raid world / placing state) and {@link PlayerActionGuardSpi} (raid action protection
 * and the Q-17 respawn-right pre-check).
 *
 * <p>This bridge is only loaded after a {@code Class.forName} / {@code LinkageError} isolation
 * check in {@link FuguRaidPlugin} (softdepend on FuguCore). When raid is explicitly disabled by
 * config ({@code enabled: false}) the bridge is still registered with
 * {@link #isExplicitlyDisabled()} {@code true}: block/entity queries prove unowned, actions are
 * allowed, and respawn is not overridden, so callers can distinguish a normal non-owner from a
 * not-ready provider.
 *
 * <p>Common contract: when the recovery store is loaded successfully and the target chunk is
 * loaded, a non-raid cell or an entity outside the raid world returns {@code PROVEN_UNOWNED};
 * {@code UNKNOWN} is returned only for a not-loaded store, an unresolvable world/player/entity,
 * or an unloaded target chunk. The respawn pre-check delegates to the side-effect-free local
 * seven-condition {@link RaidRunService#willOverrideRespawn} and maps it onto
 * {@link RespawnRightDecision} ({@code ALLOWED->NOT_OVERRIDDEN}, {@code DENIED->WILL_OVERRIDE}).
 * Queries never force a chunk load and never mutate raid state.
 */
public final class RaidQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    /** Respawn-override seam delegating to the local seven-condition pure read. */
    @FunctionalInterface
    interface RespawnDecider {
        RaidRunService.RespawnOverrideDecision decide(
                UUID playerId, Player player, World respawnWorld, World deathWorld);
    }

    public static final String PROVIDER_ID = "fugu-raid-qol";
    public static final String PLUGIN_NAME = "FuguRaid";

    private final LongSupplier loadGenerationSupplier;
    private final BooleanSupplier recoveryLoadedSupplier;
    private final Predicate<World> raidWorldPredicate;
    private final Predicate<UUID> participantPredicate;
    private final RespawnDecider respawnDecider;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;
    private final Function<UUID, Player> playerResolver;

    public RaidQolQueryBridge(
            RaidWorldService worldService,
            RaidRunService runService,
            boolean explicitlyDisabled,
            long registrationGeneration) {
        this(
                runService == null ? () -> 0L : runService::recoveryLoadGeneration,
                runService == null ? () -> false : runService::isRecoveryStoreLoaded,
                worldService == null ? world -> false : worldService::isRaidWorld,
                runService == null ? id -> false : runService::isActiveParticipant,
                runService == null
                        ? (id, player, respawn, death) ->
                                RaidRunService.RespawnOverrideDecision.UNKNOWN
                        : runService::willOverrideRespawn,
                registrationGeneration,
                explicitlyDisabled,
                RaidQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                RaidQolQueryBridge::resolveEntity,
                RaidQolQueryBridge::resolvePlayer);
    }

    RaidQolQueryBridge(
            LongSupplier loadGenerationSupplier,
            BooleanSupplier recoveryLoadedSupplier,
            Predicate<World> raidWorldPredicate,
            Predicate<UUID> participantPredicate,
            RespawnDecider respawnDecider,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver,
            Function<UUID, Player> playerResolver) {
        this.loadGenerationSupplier = loadGenerationSupplier;
        this.recoveryLoadedSupplier = recoveryLoadedSupplier;
        this.raidWorldPredicate = raidWorldPredicate;
        this.participantPredicate = participantPredicate;
        this.respawnDecider = respawnDecider;
        this.registrationGeneration = Math.max(1L, registrationGeneration);
        this.explicitlyDisabled = explicitlyDisabled;
        this.worldResolver = worldResolver;
        this.chunkLookup = chunkLookup;
        this.entityResolver = entityResolver;
        this.playerResolver = playerResolver;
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

    private static Player resolvePlayer(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        try {
            return Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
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
        if (explicitlyDisabled || loadGenerationSupplier == null) {
            return 0L;
        }
        try {
            return Math.max(0L, loadGenerationSupplier.getAsLong());
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    @Override
    public boolean isReady() {
        if (explicitlyDisabled || recoveryLoadedSupplier == null) {
            return false;
        }
        try {
            return recoveryLoadedSupplier.getAsBoolean() && loadGeneration() > 0;
        } catch (RuntimeException ex) {
            return false;
        }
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
            return BlockOwnershipQueryResult.unknown("raid recovery store not ready");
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
            if (raidWorldPredicate != null && raidWorldPredicate.test(world)) {
                return BlockOwnershipQueryResult.owned(PLUGIN_NAME, "raid world cell");
            }
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("world resolution failed");
        }
        return BlockOwnershipQueryResult.provenUnowned("not a raid world cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("raid recovery store not ready");
        }
        Entity entity;
        try {
            entity = entityResolver.apply(entityId);
            if (entity == null) {
                return BlockOwnershipQueryResult.unknown("entity not loaded");
            }
            Objects.requireNonNull(entity.getUniqueId(), "entity id");
            World entityWorld = entity.getWorld();
            if (worldId != null
                    && entityWorld != null
                    && entityWorld.getUID() != null
                    && !worldId.equals(entityWorld.getUID())) {
                return BlockOwnershipQueryResult.provenUnowned("entity in another world");
            }
            if (entityWorld != null
                    && raidWorldPredicate != null
                    && raidWorldPredicate.test(entityWorld)) {
                return BlockOwnershipQueryResult.owned(PLUGIN_NAME, "entity in raid world");
            }
            if (entityWorld == null) {
                return BlockOwnershipQueryResult.unknown("entity world unresolved");
            }
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        return BlockOwnershipQueryResult.provenUnowned("entity outside raid world");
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
            if (worldId != null) {
                if (worldResolver == null) {
                    return ActionGuardDecision.UNKNOWN;
                }
                World world = worldResolver.apply(worldId);
                if (world == null) {
                    return ActionGuardDecision.UNKNOWN;
                }
                if (raidWorldPredicate != null && raidWorldPredicate.test(world)) {
                    return ActionGuardDecision.DENIED;
                }
            }
            if (participantPredicate != null && participantPredicate.test(playerId)) {
                return ActionGuardDecision.DENIED;
            }
        } catch (RuntimeException ex) {
            return ActionGuardDecision.UNKNOWN;
        }
        return ActionGuardDecision.ALLOWED;
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (explicitlyDisabled) {
            return RespawnRightDecision.NOT_OVERRIDDEN;
        }
        if (playerId == null || context == null || !isReady() || respawnDecider == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        try {
            Player player = playerResolver == null ? null : playerResolver.apply(playerId);
            if (player == null) {
                return RespawnRightDecision.UNKNOWN;
            }
            World respawnWorld = resolveContextWorld(context.respawnWorldId());
            if (context.respawnWorldId() != null && respawnWorld == null) {
                return RespawnRightDecision.UNKNOWN;
            }
            World deathWorld = resolveContextWorld(context.deathWorldId());
            if (context.deathWorldId() != null && deathWorld == null) {
                return RespawnRightDecision.UNKNOWN;
            }
            World effectiveRespawn = respawnWorld != null ? respawnWorld : deathWorld;
            RaidRunService.RespawnOverrideDecision decision =
                    respawnDecider.decide(playerId, player, effectiveRespawn, deathWorld);
            if (decision == null) {
                return RespawnRightDecision.UNKNOWN;
            }
            return switch (decision) {
                case ALLOWED -> RespawnRightDecision.NOT_OVERRIDDEN;
                case DENIED -> RespawnRightDecision.WILL_OVERRIDE;
                case UNKNOWN -> RespawnRightDecision.UNKNOWN;
            };
        } catch (RuntimeException ex) {
            return RespawnRightDecision.UNKNOWN;
        }
    }

    private World resolveContextWorld(UUID worldId) {
        if (worldId == null || worldResolver == null) {
            return null;
        }
        return worldResolver.apply(worldId);
    }

    @Override
    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        if (explicitlyDisabled) {
            return RetaliationExposure.NONE;
        }
        if (entityOrPlayerId == null || !isReady()) {
            return RetaliationExposure.UNKNOWN;
        }
        // Raid protection does not add thorns-like damage-retaliation exposure.
        return RetaliationExposure.NONE;
    }
}
