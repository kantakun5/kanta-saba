package dev.fugu.core.delivery;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.support.Ids;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;

public final class DeliveryCore implements DeliveryService {
    private final SingleWriterSqliteEngine engine;
    private final AdmissionService admission;

    public DeliveryCore(SingleWriterSqliteEngine engine, AdmissionService admission) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.admission = Objects.requireNonNull(admission, "admission");
    }

    @Override
    public ClaimResult startClaim(StartClaimRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionService.AdmissionResult admitted =
                admission.admit(new AdmissionService.AdmissionRequest("delivery.startClaim", request.controlContext()));
        if (!admitted.errorCode().isOk()) {
            return ClaimResult.error(admitted.errorCode());
        }
        ControlContext effectiveContext =
                admitted.assignedContext() != null ? admitted.assignedContext() : request.controlContext();
        if (effectiveContext == null) {
            return ClaimResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        try {
            return engine.submitAndJoin(() -> startClaimLocked(engine.connection(), request, effectiveContext));
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return ClaimResult.error(FuguErrorCode.QUEUE_FULL);
        }
    }

    @Override
    public ClaimResult completeClaim(CompleteClaimRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionService.AdmissionResult admitted =
                admission.admit(
                        new AdmissionService.AdmissionRequest("delivery.completeClaim", request.controlContext()));
        if (!admitted.errorCode().isOk()) {
            return ClaimResult.error(admitted.errorCode());
        }
        ControlContext effectiveContext =
                admitted.assignedContext() != null ? admitted.assignedContext() : request.controlContext();
        if (effectiveContext == null) {
            return ClaimResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        try {
            return engine.submitAndJoin(() -> completeClaimLocked(engine.connection(), request));
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return ClaimResult.error(FuguErrorCode.QUEUE_FULL);
        }
    }

    private ClaimResult startClaimLocked(
            Connection connection, StartClaimRequest request, ControlContext context) throws SQLException {
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        if (entitlement == null) {
            return ClaimResult.error(FuguErrorCode.NOT_FOUND);
        }
        if (!entitlement.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(FuguErrorCode.PERMISSION_DENIED);
        }
        if (entitlement.status() != EntitlementStatus.AVAILABLE) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        // Block auto-reclaim once any attempt on this entitlement has been quarantined (ECO-C10).
        if (hasQuarantinedClaim(connection, request.entitlementId().value())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        ClaimRow active = loadActiveClaim(connection, request.entitlementId().value());
        if (active != null) {
            if (!active.playerId().equals(request.playerId().value())) {
                return ClaimResult.error(FuguErrorCode.PERMISSION_DENIED);
            }
            // Resume in-flight attempt (crash mid-delivery left CLAIMING + AVAILABLE).
            return ClaimResult.ok(
                    new ClaimAttemptId(active.claimAttemptId()), active.status(), EntitlementStatus.AVAILABLE);
        }

        String claimAttemptId = Ids.newId("claim");
        String now = Instant.now().toString();
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        INSERT INTO claim_attempts(
                          claim_attempt_id, entitlement_id, player_id, status,
                          deployment_id, control_epoch, created_at_utc, updated_at_utc)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
            ps.setString(1, claimAttemptId);
            ps.setString(2, request.entitlementId().value());
            ps.setString(3, request.playerId().value());
            ps.setString(4, ClaimStatus.CLAIMING.name());
            ps.setString(5, context.deploymentId().value());
            ps.setLong(6, context.controlEpoch());
            ps.setString(7, now);
            ps.setString(8, now);
            ps.executeUpdate();
        }

        return ClaimResult.ok(new ClaimAttemptId(claimAttemptId), ClaimStatus.CLAIMING, EntitlementStatus.AVAILABLE);
    }

    private ClaimResult completeClaimLocked(Connection connection, CompleteClaimRequest request) throws SQLException {
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        if (entitlement == null) {
            return ClaimResult.error(FuguErrorCode.NOT_FOUND);
        }
        if (!entitlement.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(FuguErrorCode.PERMISSION_DENIED);
        }

        ClaimRow claim = loadClaim(connection, request.claimAttemptId().value());
        if (claim == null) {
            return ClaimResult.error(FuguErrorCode.NOT_FOUND);
        }
        if (!claim.entitlementId().equals(request.entitlementId().value())
                || !claim.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        if (claim.status() == ClaimStatus.CLAIMED
                && entitlement.status() == EntitlementStatus.FULFILLED) {
            return ClaimResult.ok(request.claimAttemptId(), ClaimStatus.CLAIMED, EntitlementStatus.FULFILLED);
        }
        if (claim.status() != ClaimStatus.CLAIMING
                && claim.status() != ClaimStatus.PENDING_RETRY
                && claim.status() != ClaimStatus.DELIVERED) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        // Spike B / D-009: without observed playerdata save barrier, never treat as success.
        // Quarantine the attempt and keep entitlement AVAILABLE for manual review / later resume.
        if (!request.inventoryAccepted() || !request.playerdataSaveObserved()) {
            String now = Instant.now().toString();
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            UPDATE claim_attempts
                            SET status = ?, updated_at_utc = ?
                            WHERE claim_attempt_id = ?
                            """)) {
                ps.setString(1, ClaimStatus.QUARANTINED.name());
                ps.setString(2, now);
                ps.setString(3, request.claimAttemptId().value());
                ps.executeUpdate();
            }
            return ClaimResult.ok(
                    request.claimAttemptId(), ClaimStatus.QUARANTINED, EntitlementStatus.AVAILABLE);
        }

        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        UPDATE entitlements SET status = ? WHERE entitlement_id = ? AND status = 'AVAILABLE'
                        """)) {
            ps.setString(1, EntitlementStatus.FULFILLED.name());
            ps.setString(2, request.entitlementId().value());
            if (ps.executeUpdate() != 1) {
                return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
        }
        String now = Instant.now().toString();
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        UPDATE claim_attempts
                        SET status = ?, updated_at_utc = ?
                        WHERE claim_attempt_id = ?
                        """)) {
            ps.setString(1, ClaimStatus.CLAIMED.name());
            ps.setString(2, now);
            ps.setString(3, request.claimAttemptId().value());
            ps.executeUpdate();
        }

        return ClaimResult.ok(request.claimAttemptId(), ClaimStatus.CLAIMED, EntitlementStatus.FULFILLED);
    }

    private static boolean hasQuarantinedClaim(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        SELECT 1 FROM claim_attempts
                        WHERE entitlement_id = ? AND status = ?
                        LIMIT 1
                        """)) {
            ps.setString(1, entitlementId);
            ps.setString(2, ClaimStatus.QUARANTINED.name());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static ClaimRow loadActiveClaim(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        SELECT claim_attempt_id, entitlement_id, player_id, status
                        FROM claim_attempts
                        WHERE entitlement_id = ?
                          AND status IN ('CLAIMING', 'PENDING_RETRY', 'DELIVERED')
                        ORDER BY created_at_utc DESC
                        LIMIT 1
                        """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClaimRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        ClaimStatus.parseExact(rs.getString(4)));
            }
        }
    }

    private static EntitlementRow loadEntitlement(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        SELECT player_id, status FROM entitlements WHERE entitlement_id = ?
                        """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new EntitlementRow(rs.getString(1), EntitlementStatus.parseExact(rs.getString(2)));
            }
        }
    }

    private static ClaimRow loadClaim(Connection connection, String claimAttemptId) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        SELECT claim_attempt_id, entitlement_id, player_id, status
                        FROM claim_attempts WHERE claim_attempt_id = ?
                        """)) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClaimRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        ClaimStatus.parseExact(rs.getString(4)));
            }
        }
    }

    private record EntitlementRow(String playerId, EntitlementStatus status) {}

    private record ClaimRow(
            String claimAttemptId, String entitlementId, String playerId, ClaimStatus status) {}
}
