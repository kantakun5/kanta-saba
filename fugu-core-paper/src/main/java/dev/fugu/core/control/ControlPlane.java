package dev.fugu.core.control;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single-writer SQLite control contract state. Publishes {@link Snapshot} atomically only after
 * COMMIT succeeds so readers never observe uncommitted or torn (context, localState, desired)
 * combinations (BUG-135, BUG-136).
 */
public final class ControlPlane implements ControlPlaneService {
    public record Snapshot(
            ControlContext adopted,
            CoreLocalState localState,
            ControllerDesiredState controllerDesired) {}

    private final SingleWriterSqliteEngine engine;
    private final AtomicReference<Snapshot> snapshot =
            new AtomicReference<>(
                    new Snapshot(null, CoreLocalState.MAINTENANCE, ControllerDesiredState.MAINTENANCE));

    public ControlPlane(SingleWriterSqliteEngine engine) {
        this.engine = engine;
        engine.submitAndJoin(() -> {
            loadOrInit();
            return null;
        });
    }

    public Snapshot snapshot() {
        return snapshot.get();
    }

    public void setControllerDesired(ControllerDesiredState desired) {
        Objects.requireNonNull(desired, "desired");
        engine.submitAndJoin(() -> {
            Snapshot cur = snapshot.get();
            engine.afterCommit(() -> snapshot.set(new Snapshot(cur.adopted(), cur.localState(), desired)));
            return null;
        });
    }

    @Override
    public AdoptResult adoptContract(AdoptRequest request) {
        return engine.submitAndJoin(() -> adoptTx(request));
    }

    @Override
    public StatusResult status() {
        Snapshot snap = snapshot.get();
        return new StatusResult(FuguErrorCode.OK, snap.localState(), Optional.ofNullable(snap.adopted()));
    }

    public ControlContext requireAdopted() {
        ControlContext ctx = snapshot.get().adopted();
        if (ctx == null) {
            throw new IllegalStateException("no adopted control contract");
        }
        return ctx;
    }

    public CoreLocalState localState() {
        return snapshot.get().localState();
    }

    public void fenceStaleOrThrow(ControlContext context) throws SQLException {
        ControlContext current = requireAdopted();
        if (!current.matches(context.deploymentId(), context.controlEpoch())) {
            throw new StaleEpochException();
        }
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "SELECT deployment_id, control_epoch FROM control_contract WHERE id = 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("missing control_contract");
                }
                String deploymentId = rs.getString(1);
                long epoch = rs.getLong(2);
                if (!context.deploymentId().value().equals(deploymentId)
                        || context.controlEpoch() != epoch) {
                    throw new StaleEpochException();
                }
            }
        }
    }

    private AdoptResult adoptTx(AdoptRequest request) throws SQLException {
        Snapshot snap = snapshot.get();
        ControlContext current = snap.adopted();
        if (current != null) {
            if (request.controlEpoch() < current.controlEpoch()) {
                return AdoptResult.error(FuguErrorCode.STALE_CONTROL_EPOCH, current, snap.localState());
            }
            if (request.controlEpoch() == current.controlEpoch()
                    && !request.deploymentId().equals(current.deploymentId())) {
                return AdoptResult.error(FuguErrorCode.INVALID_ARGUMENT, current, snap.localState());
            }
        }
        CoreLocalState nextLocal =
                request.desireActive() ? CoreLocalState.ACTIVE : CoreLocalState.MAINTENANCE;
        ControllerDesiredState nextDesired =
                request.desireActive()
                        ? ControllerDesiredState.ACTIVE
                        : ControllerDesiredState.MAINTENANCE;

        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO control_contract(id, deployment_id, control_epoch, core_local_state, updated_at_utc)
                                VALUES (1, ?, ?, ?, ?)
                                ON CONFLICT(id) DO UPDATE SET
                                  deployment_id = excluded.deployment_id,
                                  control_epoch = excluded.control_epoch,
                                  core_local_state = excluded.core_local_state,
                                  updated_at_utc = excluded.updated_at_utc
                                """)) {
            ps.setString(1, request.deploymentId().value());
            ps.setLong(2, request.controlEpoch());
            ps.setString(3, nextLocal.name());
            ps.setString(4, Instant.now().toString());
            ps.executeUpdate();
        }
        ControlContext ctx = new ControlContext(request.deploymentId(), request.controlEpoch());
        Snapshot nextSnap = new Snapshot(ctx, nextLocal, nextDesired);
        engine.afterCommit(() -> snapshot.set(nextSnap));
        return AdoptResult.ok(ctx, nextLocal);
    }

    private void loadOrInit() throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "SELECT deployment_id, control_epoch, core_local_state FROM control_contract WHERE id = 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    ControlContext loaded =
                            new ControlContext(new DeploymentId(rs.getString(1)), rs.getLong(2));
                    try (PreparedStatement upd =
                            engine.connection()
                                    .prepareStatement(
                                            "UPDATE control_contract SET core_local_state = ?, updated_at_utc = ? WHERE id = 1")) {
                        upd.setString(1, CoreLocalState.MAINTENANCE.name());
                        upd.setString(2, Instant.now().toString());
                        upd.executeUpdate();
                    }
                    Snapshot loadedSnap =
                            new Snapshot(
                                    loaded,
                                    CoreLocalState.MAINTENANCE,
                                    ControllerDesiredState.MAINTENANCE);
                    engine.afterCommit(() -> snapshot.set(loadedSnap));
                }
            }
        }
    }

    public static final class StaleEpochException extends RuntimeException {
        public StaleEpochException() {
            super("STALE_CONTROL_EPOCH");
        }
    }
}
