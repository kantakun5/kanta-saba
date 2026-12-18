package dev.fugu.core.entitlement;

import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class EntitlementCore implements EntitlementService {
    private final SingleWriterSqliteEngine engine;
    private final ControlPlane controlPlane;

    public EntitlementCore(SingleWriterSqliteEngine engine, ControlPlane controlPlane) {
        this.engine = engine;
        this.controlPlane = controlPlane;
    }

    public EntitlementId createAvailable(
            OperationId operationId, PlayerId playerId, String type, String payloadJson) throws SQLException {
        EntitlementId id = new EntitlementId(UUID.randomUUID().toString());
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO entitlements(
                                  entitlement_id, operation_id, player_id, entitlement_type, payload_json, status, created_at_utc)
                                VALUES (?, ?, ?, ?, ?, ?, ?)
                                """)) {
            ps.setString(1, id.value());
            ps.setString(2, operationId.value());
            ps.setString(3, playerId.value());
            ps.setString(4, type);
            ps.setString(5, payloadJson);
            ps.setString(6, EntitlementStatus.AVAILABLE.name());
            ps.setString(7, Instant.now().toString());
            ps.executeUpdate();
        }
        return id;
    }

    @Override
    public MailboxResult listMailbox(MailboxRequest request) {
        return engine.submitAndJoin(() -> {
            controlPlane.fenceStaleOrThrow(request.controlContext());
            List<MailboxEntry> entries = new ArrayList<>();
            try (PreparedStatement ps =
                    engine.connection()
                            .prepareStatement(
                                    """
                                    SELECT entitlement_id, status, entitlement_type, payload_json
                                    FROM entitlements
                                    WHERE player_id = ? AND status = ?
                                    ORDER BY created_at_utc
                                    """)) {
                ps.setString(1, request.playerId().value());
                ps.setString(2, EntitlementStatus.AVAILABLE.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        entries.add(
                                new MailboxEntry(
                                        new EntitlementId(rs.getString(1)),
                                        EntitlementStatus.parseExact(
                                                EntitlementStatus.NAMESPACE, 1, rs.getString(2)),
                                        rs.getString(3),
                                        rs.getString(4)));
                    }
                }
            }
            return MailboxResult.ok(entries);
        });
    }

    public void markFulfilled(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "UPDATE entitlements SET status = ? WHERE entitlement_id = ? AND status = ?")) {
            ps.setString(1, EntitlementStatus.FULFILLED.name());
            ps.setString(2, entitlementId.value());
            ps.setString(3, EntitlementStatus.AVAILABLE.name());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("entitlement not AVAILABLE: " + entitlementId);
            }
        }
    }

    public EntitlementStatus readStatus(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement("SELECT status FROM entitlements WHERE entitlement_id = ?")) {
            ps.setString(1, entitlementId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("entitlement not found");
                }
                return EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(1));
            }
        }
    }

    /** Full entitlement row as loaded inside the current writer TX (B-238 axis-1 / claim checks). */
    public record LoadedEntitlement(
            String entitlementId,
            String operationId,
            String playerId,
            String entitlementType,
            String payloadJson,
            EntitlementStatus status) {}

    public Optional<LoadedEntitlement> loadById(String entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT entitlement_id, operation_id, player_id, entitlement_type, payload_json, status
                                FROM entitlements WHERE entitlement_id = ?
                                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new LoadedEntitlement(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(6))));
            }
        }
    }

    public List<LoadedEntitlement> listByOperationId(String operationId) throws SQLException {
        List<LoadedEntitlement> out = new ArrayList<>();
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT entitlement_id, operation_id, player_id, entitlement_type, payload_json, status
                                FROM entitlements WHERE operation_id = ?
                                ORDER BY created_at_utc, entitlement_id
                                """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new LoadedEntitlement(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getString(5),
                            EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(6))));
                }
            }
        }
        return out;
    }

    public PlayerId readPlayer(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement("SELECT player_id FROM entitlements WHERE entitlement_id = ?")) {
            ps.setString(1, entitlementId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("entitlement not found");
                }
                return new PlayerId(rs.getString(1));
            }
        }
    }
}
