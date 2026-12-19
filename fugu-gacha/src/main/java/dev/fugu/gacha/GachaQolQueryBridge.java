package dev.fugu.gacha;

import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * B-243a section 1.4 row 6: {@code FuguGacha} {@link ProtectedBlockQuerySpi} provider
 * (slot cabinet, seat, under-support, 3D screen space above the cabinet, slot entities).
 *
 * <p>Common contract: when the slot-machine store loaded successfully and the target chunk is
 * loaded, a non-target cell or a non-slot entity returns {@code PROVEN_UNOWNED}; {@code UNKNOWN}
 * is returned only for a not-loaded/corrupt store, an unresolvable world, an unloaded target
 * chunk, or an unresolvable entity. Queries never force a chunk load and have no side effects.
 */
public final class GachaQolQueryBridge implements ProtectedBlockQuerySpi {

    /** Chunk-loaded probe seam (tests inject a fake; production delegates to the world). */
    @FunctionalInterface
    interface ChunkLookup {
        boolean isChunkLoaded(World world, int chunkX, int chunkZ);
    }

    public static final String PROVIDER_ID = "fugu-gacha-protected-block";
    public static final String PLUGIN_NAME = "FuguGacha";

    private final SlotMachineManager manager;
    private final SlotMachineStore store;
    private final long registrationGeneration;
    private final boolean explicitlyDisabled;
    private final Function<UUID, World> worldResolver;
    private final ChunkLookup chunkLookup;
    private final Function<UUID, Entity> entityResolver;

    public GachaQolQueryBridge(
            SlotMachineManager manager, SlotMachineStore store, long registrationGeneration) {
        this(
                manager,
                store,
                registrationGeneration,
                false,
                GachaQolQueryBridge::resolveWorld,
                (world, cx, cz) -> world.isChunkLoaded(cx, cz),
                GachaQolQueryBridge::resolveEntity);
    }

    GachaQolQueryBridge(
            SlotMachineManager manager,
            SlotMachineStore store,
            long registrationGeneration,
            boolean explicitlyDisabled,
            Function<UUID, World> worldResolver,
            ChunkLookup chunkLookup,
            Function<UUID, Entity> entityResolver) {
        this.manager = manager;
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
        SlotMachineStore effective = store != null ? store : (manager == null ? null : manager.store());
        return effective == null ? 0L : effective.loadGeneration();
    }

    @Override
    public boolean isReady() {
        if (explicitlyDisabled) {
            return false;
        }
        SlotMachineStore effective = store != null ? store : (manager == null ? null : manager.store());
        return effective != null && effective.loadedSuccessfully() && effective.loadGeneration() > 0;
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
        if (worldId == null || !isReady() || manager == null || worldResolver == null || chunkLookup == null) {
            return BlockOwnershipQueryResult.unknown("slot-machine store not ready");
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
            owned = manager.isProtectedOrSupport(worldId, x, y, z);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("slot lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "slot cabinet/seat/support/screen")
                : BlockOwnershipQueryResult.provenUnowned("not a slot cabinet cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (entityId == null || !isReady() || manager == null || entityResolver == null) {
            return BlockOwnershipQueryResult.unknown("slot-machine store not ready");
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
            owned = manager.isSlotMachineEntity(entity);
        } catch (RuntimeException ex) {
            return BlockOwnershipQueryResult.unknown("entity lookup failed");
        }
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "slot machine entity")
                : BlockOwnershipQueryResult.provenUnowned("not a slot machine entity");
    }
}
