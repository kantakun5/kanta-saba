package dev.fugu.core.trader;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.economy.ItemTradeLogCore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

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

    @Override
    public boolean isUnlocked(PlayerId playerId, String traderId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        return engine.submitAndJoin(() -> isUnlockedLocked(playerId.value(), traderId));
    }

    @Override
    public Set<String> unlockedTraders(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return engine.submitAndJoin(() -> unlockedTradersLocked(playerId.value()));
    }

    @Override
    public boolean unlockTrader(PlayerId playerId, String traderId, Instant nowUtc) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        return engine.submitAndJoin(
                () -> unlockTraderLocked(playerId.value(), traderId, nowUtc));
    }

    @Override
    public int globalUsed(String traderId, String itemKey, String periodId) {
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        return engine.submitAndJoin(() -> globalUsedLocked(periodId, traderId, itemKey));
    }

    @Override
    public boolean tryReserveGlobalStock(
            String traderId, String itemKey, String periodId, int maxStock, Instant nowUtc) {
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        if (maxStock <= 0) {
            return false;
        }
        return engine.submitAndJoin(
                () ->
                        tryReserveGlobalStockLocked(
                                periodId, traderId, itemKey, maxStock, nowUtc));
    }

    @Override
    public void releaseGlobalStock(
            String traderId, String itemKey, String periodId, Instant nowUtc) {
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        engine.submitAndJoin(
                () -> {
                    releaseGlobalStockLocked(periodId, traderId, itemKey, nowUtc);
                    return null;
                });
    }

    @Override
    public void resetGlobalStock(String traderId, String periodId) {
        Objects.requireNonNull(periodId, "periodId");
        engine.submitAndJoin(
                () -> {
                    resetGlobalStockLocked(traderId, periodId);
                    return null;
                });
    }

    @Override
    public void releasePurchase(
            PlayerId playerId, String traderId, String itemKey, String periodId, Instant nowUtc) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(traderId, "traderId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(nowUtc, "nowUtc");
        engine.submitAndJoin(
                () -> {
                    releasePurchaseLocked(
                            periodId, playerId.value(), traderId, itemKey, nowUtc);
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
        long sum = (long) current + (long) delta;
        int next = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, sum));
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
            ps.setString(4, ItemTradeLogCore.formatUtcMillis(nowUtc));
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
            String timestamp = ItemTradeLogCore.formatUtcMillis(nowUtc);
            ps.setString(5, timestamp);
            ps.setString(6, timestamp);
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
            ps.setString(5, ItemTradeLogCore.formatUtcMillis(nowUtc));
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

    private boolean isUnlockedLocked(String playerId, String traderId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT 1 FROM trader_player_unlock
                        WHERE player_id = ? AND trader_id = ?
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Set<String> unlockedTradersLocked(String playerId) throws Exception {
        Connection c = engine.connection();
        Set<String> unlocked = new LinkedHashSet<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT trader_id FROM trader_player_unlock
                        WHERE player_id = ?
                        ORDER BY trader_id
                        """)) {
            ps.setString(1, playerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    unlocked.add(rs.getString(1));
                }
            }
        }
        return Collections.unmodifiableSet(unlocked);
    }

    private boolean unlockTraderLocked(String playerId, String traderId, Instant nowUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO trader_player_unlock(player_id, trader_id, unlocked_at_utc)
                        VALUES (?, ?, ?)
                        ON CONFLICT(player_id, trader_id) DO NOTHING
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, traderId);
            ps.setString(3, ItemTradeLogCore.formatUtcMillis(nowUtc));
            return ps.executeUpdate() > 0;
        }
    }

    private int globalUsedLocked(String periodId, String traderId, String itemKey)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT used FROM trader_global_stock
                        WHERE period_id = ? AND trader_id = ? AND item_key = ?
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, traderId);
            ps.setString(3, itemKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private boolean tryReserveGlobalStockLocked(
            String periodId, String traderId, String itemKey, int maxStock, Instant nowUtc)
            throws Exception {
        int current = globalUsedLocked(periodId, traderId, itemKey);
        if (current >= maxStock) {
            return false;
        }
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO trader_global_stock(
                          period_id, trader_id, item_key, used, updated_at_utc)
                        VALUES (?, ?, ?, 1, ?)
                        ON CONFLICT(period_id, trader_id, item_key) DO UPDATE SET
                          used = trader_global_stock.used + 1,
                          updated_at_utc = excluded.updated_at_utc
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, traderId);
            ps.setString(3, itemKey);
            ps.setString(4, ItemTradeLogCore.formatUtcMillis(nowUtc));
            ps.executeUpdate();
        }
        return true;
    }

    private void releaseGlobalStockLocked(
            String periodId, String traderId, String itemKey, Instant nowUtc) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        UPDATE trader_global_stock
                        SET used = used - 1, updated_at_utc = ?
                        WHERE period_id = ? AND trader_id = ? AND item_key = ? AND used > 0
                        """)) {
            ps.setString(1, ItemTradeLogCore.formatUtcMillis(nowUtc));
            ps.setString(2, periodId);
            ps.setString(3, traderId);
            ps.setString(4, itemKey);
            ps.executeUpdate();
        }
    }

    private void resetGlobalStockLocked(String traderId, String periodId) throws Exception {
        Connection c = engine.connection();
        if (traderId == null || traderId.isBlank()) {
            try (PreparedStatement ps =
                    c.prepareStatement("DELETE FROM trader_global_stock WHERE period_id = ?")) {
                ps.setString(1, periodId);
                ps.executeUpdate();
            }
            return;
        }
        try (PreparedStatement ps =
                c.prepareStatement(
                        "DELETE FROM trader_global_stock WHERE period_id = ? AND trader_id = ?")) {
            ps.setString(1, periodId);
            ps.setString(2, traderId);
            ps.executeUpdate();
        }
    }

    private void releasePurchaseLocked(
            String periodId, String playerId, String traderId, String itemKey, Instant nowUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        UPDATE trader_purchase_count
                        SET count = count - 1, updated_at_utc = ?
                        WHERE period_id = ? AND player_id = ? AND trader_id = ? AND item_key = ? AND count > 0
                        """)) {
            ps.setString(1, ItemTradeLogCore.formatUtcMillis(nowUtc));
            ps.setString(2, periodId);
            ps.setString(3, playerId);
            ps.setString(4, traderId);
            ps.setString(5, itemKey);
            ps.executeUpdate();
        }
    }
}
