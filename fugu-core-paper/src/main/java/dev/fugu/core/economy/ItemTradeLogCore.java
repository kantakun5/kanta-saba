package dev.fugu.core.economy;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/** Single-writer append of {@code item_trade_log}. Failures never propagate to the trade. */
public final class ItemTradeLogCore implements ItemTradeLogService {
    private static final Logger LOG = Logger.getLogger(ItemTradeLogCore.class.getName());
    public static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private final SingleWriterSqliteEngine engine;

    public static String formatUtcMillis(Instant instant) {
        return UTC_MILLIS.format(Objects.requireNonNull(instant, "instant"));
    }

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
            String createdAt = formatUtcMillis(Instant.now());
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

    @Override
    public List<ItemTradeVolume> volumeBetween(Instant fromInclusive, Instant toExclusive) {
        Objects.requireNonNull(fromInclusive, "fromInclusive");
        Objects.requireNonNull(toExclusive, "toExclusive");
        if (!fromInclusive.isBefore(toExclusive)) {
            return List.of();
        }
        String from = formatUtcMillis(fromInclusive);
        String to = formatUtcMillis(toExclusive);
        return engine.submitAndJoin(() -> loadVolume(from, to));
    }

    private List<ItemTradeVolume> loadVolume(String fromInclusive, String toExclusive) throws Exception {
        List<ItemTradeVolume> rows = new ArrayList<>();
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT target_id, SUM(amount_minor) AS minor
                        FROM item_trade_log
                        WHERE created_at_utc >= ? AND created_at_utc < ?
                        GROUP BY target_id
                        HAVING minor > 0
                        ORDER BY target_id
                        """)) {
            ps.setString(1, fromInclusive);
            ps.setString(2, toExclusive);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (id == null || id.isBlank()) {
                        continue;
                    }
                    rows.add(new ItemTradeVolume(id, rs.getLong(2)));
                }
            }
        }
        return List.copyOf(rows);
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
        if (!isCatalogTarget(c, targetId)) {
            return;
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

    private static boolean isCatalogTarget(Connection c, String targetId) throws Exception {
        try (PreparedStatement check =
                c.prepareStatement("SELECT 1 FROM price_oracle_catalog WHERE target_id = ? LIMIT 1")) {
            check.setString(1, targetId);
            try (ResultSet rs = check.executeQuery()) {
                return rs.next();
            }
        }
    }
}
