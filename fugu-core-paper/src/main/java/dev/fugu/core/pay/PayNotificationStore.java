package dev.fugu.core.pay;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * V16 {@code pay_notification} persistence.
 *
 * <p>Delivery is at-most-once: {@link #claimPending} stamps {@code delivered_utc} and the channel in
 * the same writer transaction as the read, and only the winning rows are returned. A lost chat
 * message is preferred over a duplicated one; the history row still explains what happened.
 *
 * <p>There is no delete, TTL or retention sweep. Notifications are kept forever.
 */
public final class PayNotificationStore {
    private static final String SELECT_COLUMNS =
            "notification_id, intent_id, kind, recipient_uuid, from_uuid, amount_minor, currency_id,"
                    + " created_utc, delivered_utc, delivery_channel";

    private final SingleWriterSqliteEngine engine;

    public PayNotificationStore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** Inserts the recipient receipt once per intent. Returns true when a new row was written. */
    public boolean recordReceipt(PayIntent intent, long now) {
        return record(intent, PayNotification.Kind.RECEIPT, intent.to(), intent.from(), now);
    }

    /**
     * Inserts the sender result notice once per intent (used for later recovery only).
     * {@code from_uuid} holds the counterpart (the recipient) so the message can name them.
     */
    public boolean recordSenderResult(PayIntent intent, long now) {
        return record(intent, PayNotification.Kind.SENDER_RESULT, intent.from(), intent.to(), now);
    }

    public boolean hasPending(UUID recipient) {
        Objects.requireNonNull(recipient, "recipient");
        return engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                                    engine.connection()
                                            .prepareStatement(
                                                    "SELECT 1 FROM pay_notification"
                                                            + " WHERE recipient_uuid = ? AND delivered_utc IS NULL LIMIT 1")) {
                        ps.setString(1, recipient.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next();
                        }
                    }
                });
    }

    /**
     * Claims up to {@code limit} undelivered rows for a player and marks them delivered with the
     * given channel. Called once on join and once right after an online commit.
     */
    public List<PayNotification> claimPending(UUID recipient, String channel, long now, int limit) {
        Objects.requireNonNull(recipient, "recipient");
        String safeChannel = normalizeChannel(channel);
        int capped = Math.max(1, Math.min(limit, 100));
        return engine.submitAndJoin(
                () -> {
                    Connection c = engine.connection();
                    List<PayNotification> rows = new ArrayList<>();
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "SELECT "
                                            + SELECT_COLUMNS
                                            + " FROM pay_notification WHERE recipient_uuid = ?"
                                            + " AND delivered_utc IS NULL ORDER BY created_utc ASC,"
                                            + " notification_id ASC LIMIT ?")) {
                        ps.setString(1, recipient.toString());
                        ps.setInt(2, capped);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                rows.add(read(rs));
                            }
                        }
                    }
                    List<PayNotification> claimed = new ArrayList<>(rows.size());
                    try (PreparedStatement ps =
                            c.prepareStatement(
                                    "UPDATE pay_notification SET delivered_utc = ?, delivery_channel = ?"
                                            + " WHERE notification_id = ? AND delivered_utc IS NULL")) {
                        for (PayNotification row : rows) {
                            ps.setLong(1, now);
                            ps.setString(2, safeChannel);
                            ps.setString(3, row.notificationId());
                            if (ps.executeUpdate() == 1) {
                                claimed.add(
                                        new PayNotification(
                                                row.notificationId(),
                                                row.intentId(),
                                                row.kind(),
                                                row.recipient(),
                                                row.from(),
                                                row.amountMinor(),
                                                row.currencyId(),
                                                row.createdUtc(),
                                                now,
                                                safeChannel));
                            }
                        }
                    }
                    return List.copyOf(claimed);
                });
    }

    /** All notifications for one player (history), newest first. Never exposed to other players. */
    public List<PayNotification> list(UUID recipient, int limit) {
        Objects.requireNonNull(recipient, "recipient");
        int capped = Math.max(1, Math.min(limit, 100));
        return engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                            engine.connection()
                                    .prepareStatement(
                                            "SELECT "
                                                    + SELECT_COLUMNS
                                                    + " FROM pay_notification WHERE recipient_uuid = ?"
                                                    + " ORDER BY created_utc DESC, notification_id DESC LIMIT ?")) {
                        ps.setString(1, recipient.toString());
                        ps.setInt(2, capped);
                        List<PayNotification> out = new ArrayList<>();
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(read(rs));
                            }
                        }
                        return List.copyOf(out);
                    }
                });
    }

    public long count() {
        return engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                                    engine.connection()
                                            .prepareStatement(
                                                    "SELECT COUNT(*) FROM pay_notification");
                            ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getLong(1);
                    }
                });
    }

    private boolean record(
            PayIntent intent, PayNotification.Kind kind, UUID recipient, UUID counterpart, long now) {
        Objects.requireNonNull(intent, "intent");
        String id = intent.intentId() + ":" + kind.name();
        return engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                            engine.connection()
                                    .prepareStatement(
                                            "INSERT INTO pay_notification(notification_id, intent_id, kind,"
                                                    + " recipient_uuid, from_uuid, amount_minor, currency_id,"
                                                    + " created_utc, delivered_utc, delivery_channel)"
                                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL)"
                                                    + " ON CONFLICT(notification_id) DO NOTHING")) {
                        ps.setString(1, id);
                        ps.setString(2, intent.intentId().toString());
                        ps.setString(3, kind.name());
                        ps.setString(4, recipient.toString());
                        ps.setString(5, counterpart.toString());
                        ps.setLong(6, intent.amountMinor());
                        ps.setString(7, intent.currencyId());
                        ps.setLong(8, now);
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    private static String normalizeChannel(String channel) {
        if ("CHAT".equals(channel) || "LOGIN".equals(channel) || "NONE".equals(channel)) {
            return channel;
        }
        return "NONE";
    }

    private static PayNotification read(ResultSet rs) throws SQLException {
        long delivered = rs.getLong("delivered_utc");
        Long deliveredUtc = rs.wasNull() ? null : delivered;
        return new PayNotification(
                rs.getString("notification_id"),
                UUID.fromString(rs.getString("intent_id")),
                PayNotification.Kind.valueOf(rs.getString("kind")),
                UUID.fromString(rs.getString("recipient_uuid")),
                UUID.fromString(rs.getString("from_uuid")),
                rs.getLong("amount_minor"),
                rs.getString("currency_id"),
                rs.getLong("created_utc"),
                deliveredUtc,
                rs.getString("delivery_channel"));
    }
}
