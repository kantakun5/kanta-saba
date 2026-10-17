package dev.fugu.core.economy;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.Objects;
import java.util.logging.Logger;

/** Single-writer append of {@code item_trade_log}. Failures never propagate to the trade. */
public final class ItemTradeLogCore implements ItemTradeLogService {
    private static final Logger LOG = Logger.getLogger(ItemTradeLogCore.class.getName());

    private final SingleWriterSqliteEngine engine;

    public ItemTradeLogCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine);
    }

    @Override
    public void record(String targetId, String channel, String direction, int quantity, long amountMinor) {
        try {
            String why = reject(targetId, channel, direction, quantity, amountMinor);
            if (why != null) {
                LOG.warning("item trade log skipped: " + why);
                return;
            }
            String createdAt = Instant.now().toString();
            engine.submit(
                            () -> {
                                insert(targetId, channel, direction, quantity, amountMinor, createdAt);
                                return null;
                            })
                    .whenComplete(
                            (ignored, err) -> {
                                if (err != null) {
                                    LOG.warning("item trade log write failed: " + err);
                                }
                            });
        } catch (RuntimeException ex) {
            LOG.warning("item trade log write failed: " + ex);
        }
    }

    private static String reject(
            String targetId, String channel, String direction, int quantity, long amountMinor) {
        if (targetId == null || targetId.isBlank()) {
            return "blank target";
        }
        if (!SERVER_SHOP.equals(channel)
                && !SIGN_SHOP.equals(channel)
                && !VILLAGER.equals(channel)
                && !MINION.equals(channel)) {
            return "channel";
        }
        if (!BUY.equals(direction) && !SELL.equals(direction)) {
            return "direction";
        }
        if (quantity <= 0) {
            return "quantity";
        }
        if (amountMinor < 0) {
            return "amount";
        }
        return null;
    }

    private void insert(
            String targetId,
            String channel,
            String direction,
            int quantity,
            long amountMinor,
            String createdAt)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO item_trade_log(
                          target_id, channel, direction, quantity, amount_minor, created_at_utc)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
            ps.setString(1, targetId);
            ps.setString(2, channel);
            ps.setString(3, direction);
            ps.setInt(4, quantity);
            ps.setLong(5, amountMinor);
            ps.setString(6, createdAt);
            ps.executeUpdate();
        }
        long marked = Instant.parse(createdAt).getEpochSecond();
        try (PreparedStatement dirty =
                c.prepareStatement(
                        """
                        INSERT INTO price_oracle_dirty(target_id, marked_epoch_sec)
                        VALUES (?, ?)
                        ON CONFLICT(target_id) DO UPDATE SET
                          marked_epoch_sec = excluded.marked_epoch_sec
                        """)) {
            dirty.setString(1, targetId);
            dirty.setLong(2, marked);
            dirty.executeUpdate();
        }
    }
}
