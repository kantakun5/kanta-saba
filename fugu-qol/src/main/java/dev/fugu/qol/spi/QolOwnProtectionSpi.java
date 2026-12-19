package dev.fugu.qol.spi;

import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * {@code FuguQoL} own {@link ProtectedBlockQuerySpi} provider (B-243a section 1.4/1.6): every
 * non-{@code REMOVED} {@code FuelChunkLoader} coordinate (Q-22) and its 6-face support cells are
 * {@code OWNED} by {@code FuguQoL}; every other cell in a loaded chunk is
 * {@code PROVEN_UNOWNED}. The loader owns no entities, so entity queries are
 * {@code PROVEN_UNOWNED} whenever the entity cell (and its 6-face neighbourhood chunks) are
 * loaded. Until the loader index has been primed at Stage B ({@link #markReady()}), every query
 * is {@code UNKNOWN} (fail-closed) and no chunk load is ever forced.
 *
 * <p>This class lives in the lazy SPI adapter package: it is only loaded when
 * {@code FuguCore} is present (see {@link QolSpiInstaller}).
 */
public final class QolOwnProtectionSpi implements ProtectedBlockQuerySpi {

    /** Chunk-loaded probe seam (production delegates to the live world; tests inject a fake). */
    @FunctionalInterface
    public interface ChunkProbe {
        boolean isChunkLoaded(UUID worldId, int chunkX, int chunkZ);
    }

    /** Entity block-cell resolver seam returning {@code {x, y, z}} or {@code null} when unresolved. */
    @FunctionalInterface
    public interface EntityCellLookup {
        int[] entityCell(UUID worldId, UUID entityId);
    }

    public static final String PROVIDER_ID = "fuguqol-protected-block";
    public static final String PLUGIN_NAME = "FuguQoL";

    private static final int[][] FACES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private final Supplier<List<FuelChunkLoaderService.LoaderRow>> rowsSupplier;
    private final ChunkProbe chunkProbe;
    private final EntityCellLookup entityCellLookup;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);
    private final AtomicLong loadGeneration = new AtomicLong(0L);
    private volatile boolean ready;

    /** Production form: rows from the loader listener index, chunk/entity probes from the live world. */
    public QolOwnProtectionSpi(Supplier<List<FuelChunkLoaderService.LoaderRow>> rowsSupplier) {
        this(rowsSupplier, QolOwnProtectionSpi::defaultChunkLoaded, QolOwnProtectionSpi::defaultEntityCell);
    }

    public QolOwnProtectionSpi(
            Supplier<List<FuelChunkLoaderService.LoaderRow>> rowsSupplier,
            ChunkProbe chunkProbe,
            EntityCellLookup entityCellLookup) {
        this.rowsSupplier = rowsSupplier;
        this.chunkProbe = chunkProbe;
        this.entityCellLookup = entityCellLookup;
    }

    static boolean defaultChunkLoaded(UUID worldId, int chunkX, int chunkZ) {
        try {
            if (worldId == null) {
                return false;
            }
            World world = Bukkit.getWorld(worldId);
            return world != null && world.isChunkLoaded(chunkX, chunkZ);
        } catch (Throwable ex) {
            return false;
        }
    }

    static int[] defaultEntityCell(UUID worldId, UUID entityId) {
        try {
            if (entityId == null) {
                return null;
            }
            Entity entity = Bukkit.getEntity(entityId);
            if (entity == null || entity.getLocation() == null || entity.getLocation().getWorld() == null) {
                return null;
            }
            if (worldId != null && !worldId.equals(entity.getLocation().getWorld().getUID())) {
                return null;
            }
            var loc = entity.getLocation();
            return new int[] {loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()};
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Monotonic re-registration bump (called before every ServicesManager registration). */
    public void bumpRegistrationGeneration() {
        registrationGeneration.incrementAndGet();
    }

    /** Stage B loader-index priming completed: load generation becomes positive and the provider is ready. */
    public void markReady() {
        loadGeneration.updateAndGet(gen -> gen <= 0L ? 1L : gen + 1L);
        ready = true;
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
        return loadGeneration.get();
    }

    @Override
    public boolean isReady() {
        return ready && loadGeneration.get() > 0L;
    }

    @Override
    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("fuguqol loader index not ready");
        }
        if (worldId == null || chunkProbe == null) {
            return BlockOwnershipQueryResult.unknown("world not loaded");
        }
        if (!allNeighbourChunksLoaded(worldId, x, y, z)) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        List<FuelChunkLoaderService.LoaderRow> rows;
        try {
            rows = rowsSupplier == null ? null : rowsSupplier.get();
        } catch (Throwable ex) {
            return BlockOwnershipQueryResult.unknown("loader index unreadable");
        }
        if (rows == null) {
            return BlockOwnershipQueryResult.unknown("loader index unavailable");
        }
        for (FuelChunkLoaderService.LoaderRow row : rows) {
            if (row == null || !worldId.equals(row.worldUuid())) {
                continue;
            }
            if (!FuelChunkLoaderService.isProtectedStatus(row.status())) {
                continue;
            }
            int manhattan =
                    Math.abs(x - row.blockX()) + Math.abs(y - row.blockY()) + Math.abs(z - row.blockZ());
            if (manhattan <= 1) {
                return BlockOwnershipQueryResult.owned(PLUGIN_NAME, "fuel chunk loader cell or 6-face support");
            }
        }
        return BlockOwnershipQueryResult.provenUnowned("not a fuel chunk loader cell");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("fuguqol loader index not ready");
        }
        if (entityId == null || entityCellLookup == null) {
            return BlockOwnershipQueryResult.unknown("entity not loaded");
        }
        int[] cell;
        try {
            cell = entityCellLookup.entityCell(worldId, entityId);
        } catch (Throwable ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        if (cell == null || cell.length < 3 || worldId == null || chunkProbe == null) {
            return BlockOwnershipQueryResult.unknown("entity not loaded");
        }
        if (!allNeighbourChunksLoaded(worldId, cell[0], cell[1], cell[2])) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        return BlockOwnershipQueryResult.provenUnowned("fuel chunk loaders own no entities");
    }

    /** Target cell plus its 6-face neighbours: every distinct chunk must already be loaded (never forced). */
    private boolean allNeighbourChunksLoaded(UUID worldId, int x, int y, int z) {
        Set<Long> seenChunks = new LinkedHashSet<>();
        if (!chunkLoadedOnce(worldId, x, z, seenChunks)) {
            return false;
        }
        for (int[] face : FACES) {
            if (!chunkLoadedOnce(worldId, x + face[0], z + face[2], seenChunks)) {
                return false;
            }
        }
        return true;
    }

    private boolean chunkLoadedOnce(UUID worldId, int blockX, int blockZ, Set<Long> seenChunks) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        long key = ((long) cx << 32) | (cz & 0xffffffffL);
        if (!seenChunks.add(key)) {
            return true;
        }
        try {
            return chunkProbe.isChunkLoaded(worldId, cx, cz);
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Pure cell/support predicate (unit-test seam, no world access). */
    public static boolean isLoaderCellOrSupport(
            FuelChunkLoaderService.LoaderRow row, UUID worldId, int x, int y, int z) {
        if (row == null || worldId == null || !Objects.equals(worldId, row.worldUuid())) {
            return false;
        }
        if (!FuelChunkLoaderService.isProtectedStatus(row.status())) {
            return false;
        }
        int manhattan = Math.abs(x - row.blockX()) + Math.abs(y - row.blockY()) + Math.abs(z - row.blockZ());
        return manhattan <= 1;
    }
}
