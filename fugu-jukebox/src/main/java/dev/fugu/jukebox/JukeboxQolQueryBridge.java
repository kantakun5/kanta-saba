package dev.fugu.jukebox;

import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.jukebox.store.JukeboxRegistry;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a section 1.4 row 10: {@code FuguJukebox} {@link ProtectedBlockQuerySpi} provider
 * (placed jukebox body + under-support cell). Only loaded after the plugin's
 * {@code Class.forName}/{@code LinkageError} isolation check (softdepend on FuguCore).
 *
 * <p>Common contract: when the registry loaded successfully and the target chunk is loaded, a
 * non-target cell or a non-jukebox entity returns {@code PROVEN_UNOWNED}; {@code UNKNOWN} is
 * returned only for a not-loaded registry, an unresolvable world, an unloaded target chunk, or
 * an unresolvable entity. Queries never force a chunk load and have no side effects.
 */
public final class JukeboxQolQueryBridge implements ProtectedBlockQuerySpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    public static final String PROVIDER_ID = "fugu-jukebox-protected-block";
    public static final String PLUGIN_NAME = "FuguJukebox";

    private final JukeboxRegistry registry;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;

    public JukeboxQolQueryBridge(JukeboxRegistry registry, long registrationGeneration) {
        this(
                registry,
                registrationGeneration,
                false,
                JukeboxQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                JukeboxQolQueryBridge::resolveEntity);
    }

    JukeboxQolQueryBridge(
            JukeboxRegistry registry,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver) {
        this.registry = registry;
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
        return registry == null ? 0L : registry.loadGeneration();
    }

    @Override
    public boolean isReady() {
        return !explicitlyDisabled
                && registry != null
                && registry.isLoadedSuccessfully()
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
            return BlockOwnershipQueryResult.unknown("jukebox registry not ready");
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
            owned = registry.isProtectedBlock(worldId, x, y, z);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("registry lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "placed jukebox body/support")
                : BlockOwnershipQueryResult.provenUnowned("not a placed jukebox cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("jukebox registry not ready");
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
        // Jukebox ownership is block-based; no entity type is a jukebox-owned entity.
        return BlockOwnershipQueryResult.provenUnowned("not a jukebox-owned entity");
    }
}
