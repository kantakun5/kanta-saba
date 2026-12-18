package dev.fugu.blocks.world;

import dev.fugu.api.blocks.BlockLookupResult;
import dev.fugu.api.blocks.CustomBlockService;
import dev.fugu.api.blocks.CustomBlockSummary;
import dev.fugu.api.blocks.LookupStatus;
import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.api.blocks.PublicCatalogBlockView;
import dev.fugu.api.blocks.TransferEligibility;
import dev.fugu.api.blocks.TransferQuery;
import dev.fugu.contracts.blocks.BlockArchetypeCatalog;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockVisibility;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Immutable-snapshot implementation of the existing {@code dev.fugu.api.blocks.CustomBlockService}
 * SPI (B-233b design 1.3 / 2.4): definitions, placed cells and the public catalog are published
 * as one atomic immutable projection; every lookup reads only that snapshot and never touches
 * SQLite, HTTP or chunk loading on the calling thread.
 *
 * <p>Fail-closed separation is preserved exactly: a published snapshot that lacks an id is a
 * definite {@code NOT_FOUND}; before the first snapshot is published (or while its anchor is
 * unproved) identified lookups return {@code UNLOADED}, never a guessed {@code NOT_FOUND}
 * (registration caps are abolished — cache absence is not a negative answer).
 *
 * <p>The map SPI ({@code CustomBlockMapQuerySpi}) is intentionally <b>not</b> registered in
 * Wave 2: the map side keeps its safe no-op. This class must never become a
 * {@code CustomBlockMapQuerySpi} provider.
 */
public final class ImmutableCustomBlockService implements CustomBlockService {

    /** Wave 2 freezes the map SPI as unregistered (design 1.1 / APR-11). */
    public static final boolean MAP_QUERY_SPI_REGISTERED = false;

    /** Coordinate identity of a placed cell inside the snapshot (placement ids live in the entry). */
    public record PlacedKey(String worldUuid, int x, int y, int z) {
        public PlacedKey {
            Objects.requireNonNull(worldUuid, "worldUuid");
        }

        public static PlacedKey of(PlacedBlockSnapshot placed) {
            Objects.requireNonNull(placed, "placed");
            return new PlacedKey(placed.worldUuid(), placed.x(), placed.y(), placed.z());
        }

        public static PlacedKey of(WorldCell cell) {
            Objects.requireNonNull(cell, "cell");
            return new PlacedKey(cell.worldUuid(), cell.x(), cell.y(), cell.z());
        }
    }

    /**
     * One placed cell in the projection. {@code snapshot.revision()} is the issued physical
     * version ({@code placed_blocks.def_revision} = {@code content_rev}), distinct from the
     * circulation {@code block_defs.revision} exposed on summaries/catalog views.
     */
    public record PlacedEntry(
            PlacedBlockSnapshot snapshot, String placementId, long placementGen, String cellState) {
        public PlacedEntry {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(placementId, "placementId");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
            Objects.requireNonNull(cellState, "cellState");
        }
    }

    /** The immutable projection. {@code initialized=false} means no proved snapshot exists yet. */
    public record Snapshot(
            boolean initialized,
            long anchorSeq,
            Map<String, CustomBlockSummary> definitionsById,
            Map<PlacedKey, PlacedEntry> placedByCell,
            List<PublicCatalogBlockView> publicCatalogSorted) {

        public Snapshot {
            definitionsById = Map.copyOf(Objects.requireNonNull(definitionsById, "definitionsById"));
            placedByCell = Map.copyOf(Objects.requireNonNull(placedByCell, "placedByCell"));
            publicCatalogSorted =
                    List.copyOf(Objects.requireNonNull(publicCatalogSorted, "publicCatalogSorted"));
            if (initialized && anchorSeq < 1) {
                throw new IllegalArgumentException(
                        "initialized snapshot requires proved anchorSeq >= 1 (INIT_EMPTY seals 1)");
            }
            // P-2 #12: the canonical constructor derives the public catalog from the
            // definitions (PUBLIC+ACTIVE only, updated_epoch_sec DESC / block_def_id ASC)
            // and rejects any supplied catalog that does not match that derivation
            // exactly — a hand-assembled or stale catalog can never be published.
            for (Map.Entry<String, CustomBlockSummary> e : definitionsById.entrySet()) {
                if (e.getValue() == null || !e.getKey().equals(e.getValue().blockDefId())) {
                    throw new IllegalArgumentException(
                            "definitionsById key mismatch: key=" + e.getKey()
                                    + " summary=" + (e.getValue() == null ? null : e.getValue().blockDefId()));
                }
            }
            for (Map.Entry<PlacedKey, PlacedEntry> e : placedByCell.entrySet()) {
                if (e.getValue() == null || !e.getKey().equals(PlacedKey.of(e.getValue().snapshot()))) {
                    throw new IllegalArgumentException(
                            "placedByCell key mismatch at " + e.getKey());
                }
            }
            List<PublicCatalogBlockView> derived = derivePublicCatalog(definitionsById.values());
            if (!derived.equals(publicCatalogSorted)) {
                throw new IllegalArgumentException(
                        "public catalog inconsistent with definitions: supplied="
                                + publicCatalogSorted + " derived=" + derived);
            }
        }

        /** The one derivation rule for the public catalog (shared by {@link #proved}). */
        static List<PublicCatalogBlockView> derivePublicCatalog(
                Iterable<CustomBlockSummary> definitions) {
            List<CustomBlockSummary> publicActive = new ArrayList<>();
            for (CustomBlockSummary summary : definitions) {
                if (summary.isPublicActive()) {
                    publicActive.add(summary);
                }
            }
            publicActive.sort(Comparator
                    .comparingLong(CustomBlockSummary::updatedEpochSec).reversed()
                    .thenComparing(CustomBlockSummary::blockDefId));
            List<PublicCatalogBlockView> catalog = new ArrayList<>(publicActive.size());
            for (CustomBlockSummary summary : publicActive) {
                catalog.add(PublicCatalogBlockView.fromSummary(summary));
            }
            return List.copyOf(catalog);
        }

        public static Snapshot uninitialized() {
            return new Snapshot(false, 0L, Map.of(), Map.of(), List.of());
        }

        /**
         * Builds a proved snapshot. The public catalog contains PUBLIC+ACTIVE definitions only,
         * in the frozen stable order {@code (updated_epoch_sec DESC, block_def_id ASC)}.
         */
        public static Snapshot proved(
                long anchorSeq,
                Map<String, CustomBlockSummary> definitionsById,
                Map<PlacedKey, PlacedEntry> placedByCell) {
            Objects.requireNonNull(definitionsById, "definitionsById");
            Objects.requireNonNull(placedByCell, "placedByCell");
            return new Snapshot(true, anchorSeq, definitionsById, placedByCell,
                    derivePublicCatalog(definitionsById.values()));
        }
    }

    private final AtomicReference<Snapshot> current =
            new AtomicReference<>(Snapshot.uninitialized());

    public ImmutableCustomBlockService() {
    }

    public ImmutableCustomBlockService(Snapshot initial) {
        current.set(Objects.requireNonNull(initial, "initial"));
    }

    /** Wave 2 never registers the map SPI; this stays {@code false} by construction. */
    public boolean isMapQuerySpiRegistered() {
        return MAP_QUERY_SPI_REGISTERED;
    }

    public Snapshot currentSnapshot() {
        return current.get();
    }

    public boolean isInitialized() {
        return current.get().initialized();
    }

    /**
     * Atomically publishes a new immutable projection (single reference swap, no I/O).
     * Monotonic only (P-2 #12): publishing an uninitialized snapshot, rolling back to an
     * older {@code anchorSeq}, or re-publishing a <em>different</em> projection at the
     * same anchorSeq is rejected and the current snapshot is left untouched. Re-publishing
     * the identical snapshot at the same anchorSeq is an idempotent no-op.
     */
    public void publish(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.initialized()) {
            throw new IllegalArgumentException(
                    "cannot publish an uninitialized snapshot (no proved anchor projection)");
        }
        current.updateAndGet(cur -> {
            if (cur.initialized()) {
                if (snapshot.anchorSeq() < cur.anchorSeq()) {
                    throw new IllegalArgumentException(
                            "anchorSeq rollback rejected: current=" + cur.anchorSeq()
                                    + " candidate=" + snapshot.anchorSeq());
                }
                if (snapshot.anchorSeq() == cur.anchorSeq() && !snapshot.equals(cur)) {
                    throw new IllegalArgumentException(
                            "anchorSeq must advance monotonically: equal anchorSeq="
                                    + cur.anchorSeq() + " with a different projection");
                }
            }
            return snapshot;
        });
    }

    @Override
    public BlockLookupResult<CustomBlockSummary> lookupByBlockDefId(String blockDefId) {
        Snapshot snapshot = current.get();
        if (!snapshot.initialized()) {
            return BlockLookupResult.unloaded();
        }
        if (blockDefId == null) {
            return BlockLookupResult.notFound();
        }
        CustomBlockSummary summary = snapshot.definitionsById().get(blockDefId);
        if (summary == null) {
            return BlockLookupResult.notFound();
        }
        // FOUND carries tombstone summaries too; the default service logic separates them.
        return BlockLookupResult.found(summary);
    }

    @Override
    public BlockLookupResult<CustomBlockSummary> lookupPlacedBlock(PlacedBlockSnapshot placed) {
        Objects.requireNonNull(placed, "placed");
        Snapshot snapshot = current.get();
        if (!snapshot.initialized()) {
            return BlockLookupResult.unloaded();
        }
        PlacedEntry entry = snapshot.placedByCell().get(PlacedKey.of(placed));
        if (entry == null) {
            return BlockLookupResult.notFound();
        }
        // Twelve-field reconciliation: the input snapshot must equal the projected cell on
        // every field that identity depends on. Any drift is fail-closed UNKNOWN, and a
        // quarantined/tombstone cell state is never reported as a usable FOUND.
        PlacedBlockSnapshot projected = entry.snapshot();
        if (!projected.equals(placed)) {
            return BlockLookupResult.unknown();
        }
        if ("QUARANTINED".equals(entry.cellState())) {
            return BlockLookupResult.unknown();
        }
        if ("TOMBSTONE_PENDING".equals(entry.cellState())) {
            return new BlockLookupResult<>(LookupStatus.DELETED_TOMBSTONE, null);
        }
        CustomBlockSummary summary = snapshot.definitionsById().get(placed.blockDefId());
        if (summary == null) {
            return BlockLookupResult.unknown();
        }
        if (summary.isDeletedTombstone()) {
            return BlockLookupResult.deletedTombstone();
        }
        return BlockLookupResult.found(summary);
    }

    @Override
    public List<PublicCatalogBlockView> listPublicCatalogPage(int page, int pageSize) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0: " + page);
        }
        if (pageSize < 1 || pageSize > MAX_CATALOG_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "pageSize must be in 1.." + MAX_CATALOG_PAGE_SIZE + ": " + pageSize);
        }
        Snapshot snapshot = current.get();
        if (!snapshot.initialized()) {
            // Preparation failure must stop the catalog; an empty page is never a substitute.
            throw new IllegalStateException(
                    "public catalog snapshot not ready (no proved anchor projection)");
        }
        List<PublicCatalogBlockView> catalog = snapshot.publicCatalogSorted();
        long fromLong = (long) page * (long) pageSize;
        if (fromLong >= catalog.size()) {
            return List.of();
        }
        int from = (int) fromLong;
        int to = Math.min(catalog.size(), from + pageSize);
        return List.copyOf(catalog.subList(from, to));
    }

    @Override
    public TransferEligibility evaluateTransferEligibility(TransferQuery query) {
        Objects.requireNonNull(query, "query");
        // Advisory only; the shared default logic enforces recheckRequiredAtCommit == true and
        // the frozen visibility-before-revision / settlement-precedence ordering.
        return evaluateTransferEligibilityDefault(query);
    }

    // ------------------------------------------------------------ DB projection

    /**
     * Loads a proved snapshot from the Blocks DB (caller owns the read snapshot/transaction).
     * Physics is resolved from the frozen archetype catalog by host material key — never by
     * relaxing a stored requirement; a host with no archetype fails the load closed.
     */
    public static Snapshot loadFromDatabase(Connection connection, long anchorSeq)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Map<String, CustomBlockSummary> definitions = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT block_def_id, display_name, creator_uuid, resolution_edge, texture_sha256,"
                        + " host_material_key, visibility, lifecycle_state, public_price_minor,"
                        + " revision, created_epoch_sec, updated_epoch_sec FROM block_defs")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String host = rs.getString(6);
                    Optional<BlockArchetypeCatalog.Archetype> archetype =
                            BlockArchetypeCatalog.findByMaterialKey(host);
                    if (archetype.isEmpty()) {
                        throw new SQLException(
                                "no archetype for host material (fail-closed load): " + host);
                    }
                    BlockPhysicsSpec physics = archetype.get().physics();
                    definitions.put(rs.getString(1), new CustomBlockSummary(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            rs.getString(5),
                            host,
                            BlockResolution.fromEdge(rs.getInt(4)),
                            physics,
                            BlockVisibility.valueOf(rs.getString(7)),
                            BlockLifecycleState.valueOf(rs.getString(8)),
                            rs.getLong(10),
                            rs.getLong(9),
                            rs.getLong(11),
                            rs.getLong(12)));
                }
            }
        }
        Map<String, long[]> chunkMirror = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT world_uuid, chunk_x, chunk_z, mirror_gen FROM chunk_sync_meta")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    chunkMirror.put(rs.getString(1) + ":" + rs.getInt(2) + ":" + rs.getInt(3),
                            new long[] {rs.getLong(4)});
                }
            }
        }
        Map<PlacedKey, PlacedEntry> placed = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT world_uuid, x, y, z, world_key, chunk_x, chunk_z, placement_id,"
                        + " placement_gen, block_def_id, def_revision, host_material_key,"
                        + " state_index, cell_state FROM placed_blocks")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String worldUuid = rs.getString(1);
                    int x = rs.getInt(2);
                    int y = rs.getInt(3);
                    int z = rs.getInt(4);
                    int chunkX = rs.getInt(6);
                    int chunkZ = rs.getInt(7);
                    long[] mirror = chunkMirror.get(worldUuid + ":" + chunkX + ":" + chunkZ);
                    long chunkGen = mirror == null ? 0L : mirror[0];
                    PlacedBlockSnapshot snapshot = new PlacedBlockSnapshot(
                            worldUuid, rs.getString(5), chunkX, chunkZ, chunkGen,
                            x, y, z, rs.getString(10), rs.getLong(11), rs.getString(12),
                            rs.getInt(13));
                    placed.put(PlacedKey.of(snapshot), new PlacedEntry(
                            snapshot, rs.getString(8), rs.getLong(9), rs.getString(14)));
                }
            }
        }
        return Snapshot.proved(anchorSeq, definitions, placed);
    }

    /** Loads and publishes a fresh projection in one step (off-main-thread use by the plugin lane). */
    public Snapshot refreshFromDatabase(Connection connection, long anchorSeq) throws SQLException {
        Snapshot snapshot = loadFromDatabase(connection, anchorSeq);
        publish(snapshot);
        return snapshot;
    }
}
