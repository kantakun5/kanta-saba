package dev.fugu.controller;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControlTransitionStatus;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Objects;

/**
 * External lifecycle controller store. Separate SQLite DB; control_epoch is monotonic and must not
 * be overwritten from a game-restore evidence copy.
 */
public final class LifecycleController implements AutoCloseable {
    private final Object dbLock = new Object();
    private final Connection connection;

    public LifecycleController(Path dbPath) {
        try {
            if (dbPath.toAbsolutePath().getParent() != null) {
                java.nio.file.Files.createDirectories(dbPath.toAbsolutePath().getParent());
            }
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                st.execute("PRAGMA foreign_keys=ON");
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS controller_state (
                          id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
                          desired_state TEXT NOT NULL,
                          deployment_id TEXT NOT NULL,
                          control_epoch INTEGER NOT NULL CHECK (control_epoch >= 1),
                          transition_status TEXT NOT NULL,
                          updated_at_utc TEXT NOT NULL
                        ) STRICT
                        """);
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS controller_epoch_watermark (
                          id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
                          high_watermark INTEGER NOT NULL CHECK (high_watermark >= 1)
                        ) STRICT
                        """);
            }
            ensureSeed();
        } catch (Exception ex) {
            throw new IllegalStateException("controller open failed", ex);
        }
    }

    public record Snapshot(
            ControllerDesiredState desiredState,
            DeploymentId deploymentId,
            long controlEpoch,
            ControlTransitionStatus transitionStatus,
            long highWatermark) {}

    public Snapshot snapshot() {
        synchronized (dbLock) {
            try {
                return readSnapshot();
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    public FuguErrorCode advanceEpoch(DeploymentId deploymentId, ControllerDesiredState desired) {
        Objects.requireNonNull(deploymentId);
        Objects.requireNonNull(desired);
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    Snapshot current = readSnapshot();
                    long nextEpoch = Math.addExact(current.highWatermark(), 1L);
                    try (PreparedStatement wm =
                            connection.prepareStatement(
                                    "UPDATE controller_epoch_watermark SET high_watermark = ? WHERE id = 1 AND high_watermark = ?")) {
                        wm.setLong(1, nextEpoch);
                        wm.setLong(2, current.highWatermark());
                        if (wm.executeUpdate() != 1) {
                            tx.execute("ROLLBACK");
                            return FuguErrorCode.INVARIANT_VIOLATION;
                        }
                    }
                    try (PreparedStatement ps =
                            connection.prepareStatement(
                                    """
                                    UPDATE controller_state
                                    SET desired_state = ?, deployment_id = ?, control_epoch = ?, transition_status = ?, updated_at_utc = ?
                                    WHERE id = 1
                                    """)) {
                        ps.setString(1, desired.name());
                        ps.setString(2, deploymentId.value());
                        ps.setLong(3, nextEpoch);
                        ps.setString(4, ControlTransitionStatus.REQUESTED.name());
                        ps.setString(5, Instant.now().toString());
                        ps.executeUpdate();
                    }
                    tx.execute("COMMIT");
                    return FuguErrorCode.OK;
                } catch (SQLException | RuntimeException ex) {
                    try {
                        tx.execute("ROLLBACK");
                    } catch (SQLException ignored) {
                    }
                    throw ex;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /**
     * Evidence copy from game cold-backup must never lower the live high-watermark.
     */
    public FuguErrorCode rejectGameRestoreOverwrite(long evidenceEpoch, DeploymentId evidenceDeployment) {
        Objects.requireNonNull(evidenceDeployment);
        Snapshot live = snapshot();
        if (evidenceEpoch < live.highWatermark()) {
            return FuguErrorCode.STALE_CONTROL_EPOCH;
        }
        if (evidenceEpoch == live.highWatermark()
                && !evidenceDeployment.equals(live.deploymentId())) {
            return FuguErrorCode.INVALID_ARGUMENT;
        }
        // Equal watermark with same deployment is evidence-only; still do not auto-apply.
        if (evidenceEpoch == live.controlEpoch()) {
            return FuguErrorCode.OK;
        }
        // Higher evidence requires audited operator recovery, not silent overwrite.
        return FuguErrorCode.PERMISSION_DENIED;
    }

    /** Epoch-guarded transition update; stale epochs return STALE_CONTROL_EPOCH (BUG-063). */
    public FuguErrorCode markTransition(long expectedEpoch, ControlTransitionStatus status) {
        Objects.requireNonNull(status);
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            "UPDATE controller_state SET transition_status = ?, updated_at_utc = ? WHERE id = 1 AND control_epoch = ?")) {
                ps.setString(1, status.name());
                ps.setString(2, Instant.now().toString());
                ps.setLong(3, expectedEpoch);
                return ps.executeUpdate() == 1 ? FuguErrorCode.OK : FuguErrorCode.STALE_CONTROL_EPOCH;
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    public FuguErrorCode markTransition(ControlTransitionStatus status) {
        Objects.requireNonNull(status);
        synchronized (dbLock) {
            return markTransition(snapshot().controlEpoch(), status);
        }
    }

    private void ensureSeed() throws SQLException {
        // BUG-066: Idempotently seed both tables inside one atomic BEGIN IMMEDIATE transaction.
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    try (PreparedStatement ps =
                            connection.prepareStatement(
                                    """
                                    INSERT OR IGNORE INTO controller_state(id, desired_state, deployment_id, control_epoch, transition_status, updated_at_utc)
                                    VALUES (1, ?, ?, 1, ?, ?)
                                    """)) {
                        ps.setString(1, ControllerDesiredState.MAINTENANCE.name());
                        ps.setString(2, "bootstrap");
                        ps.setString(3, ControlTransitionStatus.MAINTENANCE_READY.name());
                        ps.setString(4, Instant.now().toString());
                        ps.executeUpdate();
                    }
                    try (PreparedStatement wm =
                            connection.prepareStatement(
                                    "INSERT OR IGNORE INTO controller_epoch_watermark(id, high_watermark) "
                                            + "VALUES (1, COALESCE((SELECT control_epoch FROM controller_state WHERE id = 1), 1))")) {
                        wm.executeUpdate();
                    }
                    tx.execute("COMMIT");
                } catch (SQLException | RuntimeException ex) {
                    try {
                        tx.execute("ROLLBACK");
                    } catch (SQLException ignored) {
                    }
                    throw ex;
                }
            }
        }
    }

    private Snapshot readSnapshot() throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        SELECT s.desired_state, s.deployment_id, s.control_epoch, s.transition_status, w.high_watermark
                        FROM controller_state s
                        JOIN controller_epoch_watermark w ON w.id = 1
                        WHERE s.id = 1
                        """)) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("controller_state missing");
                }
                return new Snapshot(
                        ControllerDesiredState.parseExact(
                                ControllerDesiredState.NAMESPACE, 1, rs.getString(1)),
                        new DeploymentId(rs.getString(2)),
                        rs.getLong(3),
                        ControlTransitionStatus.parseExact(
                                ControlTransitionStatus.NAMESPACE, 1, rs.getString(4)),
                        rs.getLong(5));
            }
        }
    }

    @Override
    public void close() {
        synchronized (dbLock) {
            try {
                connection.close();
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
