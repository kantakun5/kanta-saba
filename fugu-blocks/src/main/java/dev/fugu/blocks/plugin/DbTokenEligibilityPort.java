package dev.fugu.blocks.plugin;

import dev.fugu.api.blocks.CustomBlockSummary;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSubscriberSession;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockVisibility;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * DB-backed {@link BlockTextureTokenService.TokenEligibilityPort} (B-233b
 * design 5.3): {@code world} grounds are re-evaluated against the current
 * immutable projection plus live chunk subscriptions on every call;
 * {@code draft} eligibility requires owner + valid/unexpired draft + sha in
 * the current version or the effective Undo/Redo history + a
 * {@code STORED}/{@code OPEN} asset with live gateway expiry. Any unknown
 * source (uninitialized projection, unavailable DB) yields empty/unknown,
 * which the token service refuses {@code FORBIDDEN}.
 *
 * <p>Projection freshness is explicit: the studio lane calls
 * {@link #refreshFromDatabase()} immediately after every definition /
 * publication / price / deletion / registration mutation, republishing the
 * immutable snapshot from the DB under a bumped anchor sequence. Until a
 * refresh succeeds after such a mutation the projection is marked stale and
 * {@code world} eligibility answers empty — an unpublished or deleted
 * definition can never be issued a token from a stale startup snapshot.
 */
public final class DbTokenEligibilityPort implements BlockTextureTokenService.TokenEligibilityPort {

    private final Supplier<BlocksDatabase> databaseSupplier;
    private final ImmutableCustomBlockService customBlockService;
    private final ChunkSyncManager chunkSyncManager;
    private final LongSupplier nowEpochSec;
    /** True from construction until the first successful refresh, and after any failed refresh. */
    private volatile boolean projectionStale = true;

    public DbTokenEligibilityPort(
            Supplier<BlocksDatabase> databaseSupplier,
            ImmutableCustomBlockService customBlockService,
            ChunkSyncManager chunkSyncManager,
            LongSupplier nowEpochSec) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.customBlockService = Objects.requireNonNull(customBlockService, "customBlockService");
        this.chunkSyncManager = Objects.requireNonNull(chunkSyncManager, "chunkSyncManager");
        this.nowEpochSec = Objects.requireNonNull(nowEpochSec, "nowEpochSec");
    }

    /** True while the published projection may lag a committed definition mutation. */
    public boolean isProjectionStale() {
        return projectionStale;
    }

    /** Fresh DB-backed projection republish (anchor floor 1). */
    public boolean refreshFromDatabase() {
        return refreshFromDatabase(1L);
    }

    /**
     * Republishes the immutable projection from the current DB contents
     * under a strictly advancing anchor sequence, clearing the stale flag.
     * Called immediately after every definition/publication/price/
     * deletion/registration mutation (and once at writer promotion with the
     * WAL anchor floor). Any failure keeps the projection stale, so world
     * token eligibility stays refused instead of serving the old snapshot.
     *
     * @return true when the fresh projection was published
     */
    public boolean refreshFromDatabase(long anchorSeqFloor) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            projectionStale = true;
            return false;
        }
        try {
            synchronized (database) {
                ImmutableCustomBlockService.Snapshot current = customBlockService.currentSnapshot();
                long next = Math.max(anchorSeqFloor, 1L);
                if (current.initialized()) {
                    next = Math.max(next, current.anchorSeq() + 1L);
                }
                customBlockService.refreshFromDatabase(database.connection(), next);
                projectionStale = false;
                return true;
            }
        } catch (Exception ex) {
            projectionStale = true;
            return false;
        }
    }

    @Override
    public Optional<BlockTextureTokenService.WorldSnapshot> worldSnapshot(String playerUuid, String sha256) {
        if (projectionStale) {
            return Optional.empty();
        }
        ImmutableCustomBlockService.Snapshot snapshot = customBlockService.currentSnapshot();
        if (!snapshot.initialized()) {
            return Optional.empty();
        }
        EnumSet<BlockTextureTokenService.Ground> grounds = EnumSet.noneOf(BlockTextureTokenService.Ground.class);
        for (CustomBlockSummary summary : snapshot.definitionsById().values()) {
            if (!sha256.equals(summary.textureSha256())
                    || summary.lifecycleState() != BlockLifecycleState.ACTIVE) {
                continue;
            }
            if (summary.visibility() == BlockVisibility.PUBLIC) {
                grounds.add(BlockTextureTokenService.Ground.PUBLIC_CATALOG);
            }
            if (playerUuid.equals(summary.creatorUuid())) {
                grounds.add(BlockTextureTokenService.Ground.CREATOR);
            }
        }
        long connectionEpoch = 0L;
        long subscriptionEpoch = 0L;
        boolean subscriberSessionFound = false;
        for (ImmutableCustomBlockService.PlacedEntry entry : snapshot.placedByCell().values()) {
            if (!"ACTIVE".equals(entry.cellState())) {
                continue;
            }
            CustomBlockSummary def = snapshot.definitionsById().get(entry.snapshot().blockDefId());
            if (def == null || !sha256.equals(def.textureSha256())
                    || def.lifecycleState() != BlockLifecycleState.ACTIVE) {
                continue;
            }
            ChunkKey key = new ChunkKey(entry.snapshot().worldKey(),
                    entry.snapshot().chunkX(), entry.snapshot().chunkZ());
            for (ChunkSubscriberSession session : chunkSyncManager.sessionsFor(key)) {
                if (playerUuid.equals(session.viewerUuid())
                        && session.state() == SubscriberSyncState.ACTIVE) {
                    grounds.add(BlockTextureTokenService.Ground.SUBSCRIBER);
                    connectionEpoch = session.connectionEpoch();
                    subscriptionEpoch = session.subscriptionEpoch();
                    subscriberSessionFound = true;
                }
            }
        }
        if (!subscriberSessionFound) {
            // No subscription for this sha: still bind the viewer's real
            // current connection epoch (0 only when the viewer has no live
            // subscription at all) so dispatcher-bound issuance can match it.
            connectionEpoch = latestConnectionEpoch(playerUuid);
        }
        return Optional.of(new BlockTextureTokenService.WorldSnapshot(
                snapshot.anchorSeq(), connectionEpoch, subscriptionEpoch, false, grounds, 0L));
    }

    @Override
    public Optional<BlockTextureTokenService.DraftSnapshot> draftSnapshot(
            String playerUuid, String draftId, String sha256) {
        long projectionGen = customBlockService.currentSnapshot().anchorSeq();
        // Real connection binding (never a constant 0 when the viewer is connected).
        long viewerConnectionEpoch = latestConnectionEpoch(playerUuid);
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            return Optional.empty();
        }
        long nowSec = nowEpochSec.getAsLong();
        try {
            synchronized (database) {
                Connection conn = database.connection();
                DraftFacts draft = readDraft(conn, draftId);
                if (draft == null) {
                    return Optional.of(new BlockTextureTokenService.DraftSnapshot(
                            projectionGen, viewerConnectionEpoch, false, false, false, false, false, 0L));
                }
                boolean owner = playerUuid.equals(draft.ownerUuid());
                boolean valid = !"cancelled".equals(draft.status())
                        && !"expired".equals(draft.status())
                        && draft.expiresEpochSec() > nowSec;
                boolean shaInHistory = sha256.equals(draft.currentSha256())
                        || historyItems(draft.historyJson()).contains(sha256);
                AssetFacts asset = readAsset(conn, draftId, sha256);
                boolean assetOk = asset != null
                        && "STORED".equals(asset.status())
                        && "OPEN".equals(asset.deletePhase())
                        && asset.gatewayExpiresEpochSec() != null
                        && asset.gatewayExpiresEpochSec() > nowSec;
                long gatewayExpires = asset != null && asset.gatewayExpiresEpochSec() != null
                        ? asset.gatewayExpiresEpochSec() : 0L;
                return Optional.of(new BlockTextureTokenService.DraftSnapshot(
                        projectionGen, viewerConnectionEpoch, false, owner, valid, shaInHistory, assetOk, gatewayExpires));
            }
        } catch (SQLException ex) {
            return Optional.empty();
        }
    }

    /** Newest live connection epoch among the viewer's active chunk subscriptions (0 = none). */
    long latestConnectionEpoch(String playerUuid) {
        long latest = 0L;
        for (ChunkSubscriberSession session : chunkSyncManager.sessionsForViewer(playerUuid)) {
            latest = Math.max(latest, session.connectionEpoch());
        }
        return latest;
    }

    private record DraftFacts(String ownerUuid, String status, long expiresEpochSec,
                              String currentSha256, String historyJson) {}

    private record AssetFacts(String status, String deletePhase, Long gatewayExpiresEpochSec) {}

    private static DraftFacts readDraft(Connection conn, String draftId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT owner_uuid, status, expires_epoch_sec, current_sha256, history_json"
                        + " FROM block_drafts WHERE draft_id = ?")) {
            ps.setString(1, draftId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new DraftFacts(rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5));
            }
        }
    }

    private static AssetFacts readAsset(Connection conn, String draftId, String sha256) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT status, delete_phase, gateway_expires_epoch_sec FROM draft_assets"
                        + " WHERE draft_id = ? AND sha256 = ?")) {
            ps.setString(1, draftId);
            ps.setString(2, sha256);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long expires = rs.getLong(3);
                Long boxed = rs.wasNull() ? null : expires;
                return new AssetFacts(rs.getString(1), rs.getString(2), boxed);
            }
        }
    }

    /** Effective Undo/Redo history membership (both stored history shapes). */
    static List<String> historyItems(String historyJson) {
        if (historyJson == null || historyJson.isBlank()) {
            return List.of();
        }
        Object parsed;
        try {
            parsed = BlockWireProtocol.parseStrictJson(historyJson);
        } catch (RuntimeException ex) {
            return List.of();
        }
        List<String> items = new ArrayList<>();
        if (parsed instanceof List<?> list) {
            appendStrings(items, list);
            return List.copyOf(items);
        }
        if (parsed instanceof Map<?, ?> map && map.get("items") instanceof List<?> list) {
            appendStrings(items, list);
            return List.copyOf(items);
        }
        return List.of();
    }

    private static void appendStrings(List<String> items, List<?> list) {
        for (Object item : list) {
            if (item instanceof String s) {
                items.add(s);
            }
        }
    }
}
