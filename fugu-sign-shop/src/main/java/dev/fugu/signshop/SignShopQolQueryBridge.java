package dev.fugu.signshop;

import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a section 1.4 row 4: {@code FuguSignShop} {@link ProtectedBlockQuerySpi} provider
 * (sign / chest / double-chest partner / wall-sign support block).
 *
 * <p>Common contract: when the store is healthy ({@link ShopStore#isReady()}) and the target
 * chunk is loaded, a non-target cell or a non-shop entity returns {@code PROVEN_UNOWNED};
 * {@code UNKNOWN} is returned only for a not-ready store, an unresolvable world, an unloaded
 * target chunk, or an unresolvable entity. Queries never force a chunk load and have no side
 * effects.
 */
public final class SignShopQolQueryBridge implements ProtectedBlockQuerySpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    public static final String PROVIDER_ID = "fugu-sign-shop-protected-block";
    public static final String PLUGIN_NAME = "FuguSignShop";

    private final ShopStore store;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;

    public SignShopQolQueryBridge(ShopStore store, long registrationGeneration) {
        this(
                store,
                registrationGeneration,
                false,
                SignShopQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                SignShopQolQueryBridge::resolveEntity);
    }

    SignShopQolQueryBridge(
            ShopStore store,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver) {
        this.store = store;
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
        return store == null ? 0L : store.loadGeneration();
    }

    @Override
    public boolean isReady() {
        return !explicitlyDisabled && store != null && store.isReady() && loadGeneration() > 0;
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
            return BlockOwnershipQueryResult.unknown("sign-shop store not ready");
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
        ShopStore.CoordProtection protection = store.isProtectedCoord(world, x, y, z);
        return switch (protection) {
            case OWNED -> BlockOwnershipQueryResult.owned(PLUGIN_NAME, "sign-shop sign/chest cell");
            case UNOWNED -> BlockOwnershipQueryResult.provenUnowned("not a sign-shop cell");
            case UNKNOWN -> BlockOwnershipQueryResult.unknown("derived cell unresolved");
        };
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("sign-shop store not ready");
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
        UUID resolvedId = entityId;
        try {
            resolvedId = Objects.requireNonNull(entity.getUniqueId(), "entity id");
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        return store.isShopEntity(resolvedId)
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "sign-shop floating entity")
                : BlockOwnershipQueryResult.provenUnowned("not a sign-shop entity");
    }
}
