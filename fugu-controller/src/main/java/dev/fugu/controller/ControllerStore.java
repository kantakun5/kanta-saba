package dev.fugu.controller;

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
import java.util.Optional;

/**
 * External lifecycle controller store. Epoch high-watermark is monotonic and never restored from game backups.
 */
public final class ControllerStore implements AutoCloseable {
    private final Connection connection;

    public ControllerStore(Path dbFile) {
        Objects.requireNonNull(dbFile, "dbFile");
        try {
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
            initSchema();
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to open controller store", ex);
        }
    }

    public static ControllerStore openInMemory() {
        try {
            ControllerStore store =
                    new ControllerStore(DriverManager.getConnection("jdbc:sqlite::memory:"));
            return store;
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ControllerStore(Connection connection) throws SQLException {
        this.connection = connection;
        initSchema();
    }

    private void initSchema() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA foreign_keys=ON");
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS controller_state (
                      id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
                      desired_state TEXT NOT NULL,
                      transition_status TEXT NOT NULL,
                      deployment_id TEXT,
                      epoch_high_watermark INTEGER NOT NULL CHECK (epoch_high_watermark >= 0),
                      updated_at_utc TEXT NOT NULL
                    ) STRICT
                    """);
        }
        try (PreparedStatement ps =
                        connection.prepareStatement("SELECT COUNT(*) FROM controller_state WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            if (rs.getInt(1) == 0) {
                try (PreparedStatement insert =
                        connection.prepareStatement(
                                """
                                INSERT INTO controller_state(
                                  id, desired_state, transition_status, deployment_id,
                                  epoch_high_watermark, updated_at_utc)
                                VALUES (1, ?, ?, NULL, 0, ?)
                                """)) {
                    insert.setString(1, ControllerDesiredState.MAINTENANCE.name());
                    insert.setString(2, ControlTransitionStatus.MAINTENANCE_READY.name());
                    insert.setString(3, Instant.now().toString());
                    insert.executeUpdate();
                }
            }
        }
    }

    public synchronized long nextEpoch() {
        try {
            long current = epochHighWatermark();
            long next = current + 1L;
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            UPDATE controller_state
                            SET epoch_high_watermark = ?, updated_at_utc = ?
                            WHERE id = 1 AND epoch_high_watermark = ?
                            """)) {
                ps.setLong(1, next);
                ps.setString(2, Instant.now().toString());
                ps.setLong(3, current);
                int updated = ps.executeUpdate();
                if (updated != 1) {
                    throw new IllegalStateException("epoch bump raced");
                }
            }
            return next;
        } catch (SQLException ex) {
            throw new IllegalStateException("epoch bump failed", ex);
        }
    }

    public synchronized long epochHighWatermark() {
        try (PreparedStatement ps =
                        connection.prepareStatement(
                                "SELECT epoch_high_watermark FROM controller_state WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public synchronized void setDesiredState(ControllerDesiredState desiredState, DeploymentId deploymentId) {
        Objects.requireNonNull(desiredState, "desiredState");
        try (PreparedStatement ps =
                connection.prepareStatement(
                        """
                        UPDATE controller_state
                        SET desired_state = ?, deployment_id = ?, updated_at_utc = ?
                        WHERE id = 1
                        """)) {
            ps.setString(1, desiredState.name());
            ps.setString(2, deploymentId == null ? null : deploymentId.value());
            ps.setString(3, Instant.now().toString());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public synchronized ControllerDesiredState desiredState() {
        try (PreparedStatement ps =
                        connection.prepareStatement("SELECT desired_state FROM controller_state WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return ControllerDesiredState.parseExact(rs.getString(1));
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public synchronized Optional<DeploymentId> deploymentId() {
        try (PreparedStatement ps =
                        connection.prepareStatement("SELECT deployment_id FROM controller_state WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            String value = rs.getString(1);
            return value == null ? Optional.empty() : Optional.of(new DeploymentId(value));
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * Cold-backup copies of the controller store are recovery evidence only.
     * Live high-watermark must never be overwritten from game restore artifacts.
     */
    public void refuseApplyGameRestoreEvidence() {
        throw new UnsupportedOperationException(
                "refusing to apply controller state from game restore evidence; re-establish epoch above observed high-watermark via audited recovery");
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
