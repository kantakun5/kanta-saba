package dev.fugu.core.economy;

import dev.fugu.api.economy.ItemHoldingsService;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/** Single-writer replacement of {@code item_holdings}. Failures never propagate to the counter. */
public final class ItemHoldingsCore implements ItemHoldingsService {
    private static final Logger LOG = Logger.getLogger(ItemHoldingsCore.class.getName());
    static final int MAX_HOLDER_KEY_LENGTH = 256;
    private static final long TRACKED_REFRESH_MS = 60_000L;

    private final SingleWriterSqliteEngine engine;
    private final AtomicReference<Set<String>> trackedIds = new AtomicReference<>(Set.of());
    private final AtomicLong trackedRefreshAtMs = new AtomicLong(0L);

    public ItemHoldingsCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine);
    }

    public void warmTrackedIds() {
        trackedRefreshAtMs.set(System.currentTimeMillis());
        engine.submitAndJoin(this::reloadTracked);
    }

    @Override
    public Set<String> trackedIds() {
        scheduleRefreshIfStale();
        return trackedIds.get();
    }

    @Override
    public void report(String kind, String key, Map<String, Long> counts) {
        try {
            String why = reject(kind, key, counts);
            if (why != null) {
                LOG.warning("item holdings skipped: " + why);
                return;
            }
            Map<String, Long> kept = keepPositive(counts);
            String updatedAt = ItemTradeLogCore.formatUtcMillis(Instant.now());
            engine.submit(
                            () -> {
                                replace(kind, key, kept, updatedAt);
                                return null;
                            })
                    .whenComplete(
                            (ignored, err) -> {
                                if (err != null) {
                                    LOG.warning("item holdings write failed: " + err);
                                }
                            });
        } catch (RuntimeException ex) {
            LOG.warning("item holdings write failed: " + ex);
        }
    }

    private void scheduleRefreshIfStale() {
        long now = System.currentTimeMillis();
        long started = trackedRefreshAtMs.get();
        if (now - started < TRACKED_REFRESH_MS) {
            return;
        }
        if (!trackedRefreshAtMs.compareAndSet(started, now)) {
            return;
        }
        try {
            engine.submit(this::reloadTracked)
                    .whenComplete(
                            (ignored, err) -> {
                                if (err != null) {
                                    LOG.warning("item holdings catalog refresh failed: " + err);
                                }
                            });
        } catch (RuntimeException ex) {
            trackedRefreshAtMs.compareAndSet(now, started);
            LOG.warning("item holdings catalog refresh failed: " + ex);
        }
    }

    private Void reloadTracked() throws Exception {
        Connection c = engine.connection();
        List<String> ids = new ArrayList<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT target_id FROM price_oracle_catalog
                                ORDER BY target_id
                                """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        trackedIds.set(Set.copyOf(ids));
        return null;
    }

    private static String reject(String kind, String key, Map<String, Long> counts) {
        if (!PLAYER.equals(kind) && !BAG.equals(kind) && !CONTAINER.equals(kind)) {
            return "kind";
        }
        if (key == null || key.isBlank() || key.length() > MAX_HOLDER_KEY_LENGTH) {
            return "key";
        }
        if (counts == null) {
            return "counts";
        }
        for (var e : counts.entrySet()) {
            String targetId = e.getKey();
            if (targetId == null || targetId.isBlank()) {
                return "target";
            }
        }
        return null;
    }

    private static Map<String, Long> keepPositive(Map<String, Long> counts) {
        Map<String, Long> kept = new LinkedHashMap<>();
        for (var e : counts.entrySet()) {
            Long qty = e.getValue();
            if (qty != null && qty > 0L) {
                kept.put(e.getKey(), qty);
            }
        }
        return Map.copyOf(kept);
    }

    private void replace(String kind, String key, Map<String, Long> kept, String updatedAt) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "DELETE FROM item_holdings WHERE holder_kind = ? AND holder_key = ?")) {
            ps.setString(1, kind);
            ps.setString(2, key);
            ps.executeUpdate();
        }
        if (kept.isEmpty()) {
            return;
        }
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO item_holdings(
                          holder_kind, holder_key, target_id, quantity, updated_at_utc)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
            for (var e : kept.entrySet()) {
                ps.setString(1, kind);
                ps.setString(2, key);
                ps.setString(3, e.getKey());
                ps.setLong(4, e.getValue());
                ps.setString(5, updatedAt);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
