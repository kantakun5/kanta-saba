package dev.fugu.core.trader;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Objects;

/** SQLite-backed trader reputation, delivery completion, and daily purchase counters. */
public final class TraderStateCore implements TraderStateService {
    private final SingleWriterSqliteEngine engine;

    public TraderStateCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public State get(PlayerId playerId, String traderId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        return engine.submitAndJoin(() -> getLocked(playerId.value(), traderId));
    }

    @Override
    public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        return engine.submitAndJoin(
                () -> addReputationLocked(playerId.value(), traderId, delta, nowUtc));
    }

    @Override
    public boolean completeDelivery(
            PlayerId playerId,
            String traderId,
            String periodId,
            String orderKey,
            Instant nowUtc) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(orderKey, "orderKey");
        Objects.requireNonNull(nowUtc, "nowUtc");
        return engine.submitAndJoin(
                () ->
                        completeDeliveryLocked(
                                playerId.value(), traderId, periodId, orderKey, nowUtc));
    }

    @Override
    public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        return engine.submitAndJoin(
                () -> purchasedLocked(periodId, playerId.value(), traderId, itemKey));
    }

    @Override
    public boolean tryRecordPurchase(
            PlayerId playerId,
            String traderId,
            String itemKey,
            String periodId,
            int limit,
            Instant nowUtc) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        if (limit <= 0) {
            return false;
        }
        return engine.submitAndJoin(
                () ->
                        tryRecordPurchaseLocked(
                                periodId, playerId.value(), traderId, itemKey, limit, nowUtc));
    }

    @Override
    public void reset(PlayerId playerId, String traderId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        engine.submitAndJoin(
                () -> {
                    resetLocked(playerId.value(), traderId);
                    return null;
                });
    }

    private State getLocked(String playerId, String traderId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT reputation, delivery_period, delivery_key, delivery_completed_at_utc
                        FROM trader_player_state
                        WHERE player_id = ? AND trader_id = ?
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new State(
                            rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4));
                }
            }
        }
        return new State(0, null, null, null);
    }

    private int addReputationLocked(
            String playerId, String traderId, int delta, Instant nowUtc) throws Exception {
        int current = getLocked(playerId, traderId).reputation();
        int next = Math.max(0, current + delta);
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO trader_player_state(
                          player_id, trader_id, reputation, updated_at_utc)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(player_id, trader_id) DO UPDATE SET
                          reputation = excluded.reputation,
                          updated_at_utc = excluded.updated_at_utc
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            ps.setInt(3, next);
            ps.setString(4, nowUtc.toString());
            ps.executeUpdate();
        }
        return next;
    }

    private boolean completeDeliveryLocked(
            String playerId,
            String traderId,
            String periodId,
            String orderKey,
            Instant nowUtc)
            throws Exception {
        State current = getLocked(playerId, traderId);
        if (current.deliveryCompleted(periodId, orderKey)) {
            return false;
        }
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO trader_player_state(
                          player_id, trader_id, reputation,
                          delivery_period, delivery_key, delivery_completed_at_utc,
                          updated_at_utc)
                        VALUES (?, ?, 0, ?, ?, ?, ?)
                        ON CONFLICT(player_id, trader_id) DO UPDATE SET
                          delivery_period = excluded.delivery_period,
                          delivery_key = excluded.delivery_key,
                          delivery_completed_at_utc = excluded.delivery_completed_at_utc,
                          updated_at_utc = excluded.updated_at_utc
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            ps.setString(3, periodId);
            ps.setString(4, orderKey);
            ps.setString(5, nowUtc.toString());
            ps.setString(6, nowUtc.toString());
            ps.executeUpdate();
        }
        return true;
    }

    private int purchasedLocked(
            String periodId, String playerId, String traderId, String itemKey) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT count FROM trader_purchase_count
                        WHERE period_id = ? AND player_id = ? AND trader_id = ? AND item_key = ?
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, traderId);
            ps.setString(4, itemKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private boolean tryRecordPurchaseLocked(
            String periodId,
            String playerId,
            String traderId,
            String itemKey,
            int limit,
            Instant nowUtc)
            throws Exception {
        int current = purchasedLocked(periodId, playerId, traderId, itemKey);
        if (current >= limit) {
            return false;
        }
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO trader_purchase_count(
                          period_id, player_id, trader_id, item_key, count, updated_at_utc)
                        VALUES (?, ?, ?, ?, 1, ?)
                        ON CONFLICT(period_id, player_id, trader_id, item_key) DO UPDATE SET
                          count = trader_purchase_count.count + 1,
                          updated_at_utc = excluded.updated_at_utc
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, traderId);
            ps.setString(4, itemKey);
            ps.setString(5, nowUtc.toString());
            ps.executeUpdate();
        }
        return true;
    }

    private void resetLocked(String playerId, String traderId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "DELETE FROM trader_player_state WHERE player_id = ? AND trader_id = ?")) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps =
                c.prepareStatement(
                        "DELETE FROM trader_purchase_count WHERE player_id = ? AND trader_id = ?")) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            ps.executeUpdate();
        }
    }
}
