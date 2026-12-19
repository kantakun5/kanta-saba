package dev.fugu.market;

import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a section 1.4 row 5: {@code FuguMarket} {@link ProtectedBlockQuerySpi} provider
 * (market board space cells + backing wall, managed board frames).
 *
 * <p>Common contract: when the board store loaded successfully and the target chunk is loaded,
 * a non-target cell or a non-managed entity returns {@code PROVEN_UNOWNED}; {@code UNKNOWN} is
 * returned only for a not-loaded store, an unresolvable world, an unloaded target chunk, or an
 * unresolvable entity. Queries never force a chunk load and have no side effects.
 */
public final class MarketQolQueryBridge implements ProtectedBlockQuerySpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    public static final String PROVIDER_ID = "fugu-market-protected-block";
    public static final String PLUGIN_NAME = "FuguMarket";

    private final MarketBoardManager boardManager;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;

    public MarketQolQueryBridge(MarketBoardManager boardManager, long registrationGeneration) {
        this(
                boardManager,
                registrationGeneration,
                false,
                MarketQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                MarketQolQueryBridge::resolveEntity);
    }

    MarketQolQueryBridge(
            MarketBoardManager boardManager,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver) {
        this.boardManager = boardManager;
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
        return boardManager == null ? 0L : boardManager.loadGeneration();
    }

    @Override
    public boolean isReady() {
        return !explicitlyDisabled
                && boardManager != null
                && boardManager.isStoreLoadedSuccessfully()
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
            return BlockOwnershipQueryResult.unknown("market board store not ready");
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
            owned = boardManager.isProtectedBlock(world.getName(), x, y, z);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("board lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "market board cell/backing")
                : BlockOwnershipQueryResult.provenUnowned("not a market board cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("market board store not ready");
        }
        Entity entity;
        try {
            entity = entityResolver.apply(entityId);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        if (entity == null) {
            return BlockOwnershipQueryResult.unknown("entity not loaded");
        }
        boolean managed;
        try {
            Objects.requireNonNull(entity.getUniqueId(), "entity id");
            managed = boardManager.isManagedBoardFrame(entity) || boardManager.isManagedBoardFrame(entityId);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        return managed
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "managed market board frame")
                : BlockOwnershipQueryResult.provenUnowned("not a managed board frame");
    }
}
