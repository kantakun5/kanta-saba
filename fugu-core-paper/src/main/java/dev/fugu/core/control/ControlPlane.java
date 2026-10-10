package dev.fugu.core.control;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public final class ControlPlane implements ControlPlaneService {
    private final SingleWriterSqliteEngine engine;
    private final AtomicReference<ControlContext> adopted = new AtomicReference<>();
    private final AtomicReference<CoreLocalState> localState =
            new AtomicReference<>(CoreLocalState.MAINTENANCE);

    public ControlPlane(SingleWriterSqliteEngine engine) {
        this.engine = engine;
        engine.submitAndJoin(() -> {
            loadOrInit();
            return null;
        });
    }

    @Override
    public AdoptResult adoptContract(AdoptRequest request) {
        return engine.submitAndJoin(() -> adoptTx(request));
    }

    @Override
    public StatusResult status() {
        ControlContext ctx = adopted.get();
        return new StatusResult(FuguErrorCode.OK, localState.get(), Optional.ofNullable(ctx));
    }

    public ControlContext requireAdopted() {
        ControlContext ctx = adopted.get();
        if (ctx == null) {
            throw new IllegalStateException("no adopted control contract");
        }
        return ctx;
    }

    public CoreLocalState localState() {
        return localState.get();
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
        ControlContext current = adopted.get();
        if (current != null) {
            if (request.controlEpoch() < current.controlEpoch()) {
                return AdoptResult.error(FuguErrorCode.STALE_CONTROL_EPOCH, current, localState.get());
            }
            if (request.controlEpoch() == current.controlEpoch()
                    && !request.deploymentId().equals(current.deploymentId())) {
                return AdoptResult.error(FuguErrorCode.INVALID_ARGUMENT, current, localState.get());
            }
        }
        CoreLocalState nextLocal =
                request.desireActive() ? CoreLocalState.ACTIVE : CoreLocalState.MAINTENANCE;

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
        adopted.set(ctx);
        localState.set(nextLocal);
        return AdoptResult.ok(ctx, nextLocal);
    }

    private void loadOrInit() throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "SELECT deployment_id, control_epoch, core_local_state FROM control_contract WHERE id = 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    adopted.set(new ControlContext(new DeploymentId(rs.getString(1)), rs.getLong(2)));
                    localState.set(CoreLocalState.MAINTENANCE);
                    try (PreparedStatement upd =
                            engine.connection()
                                    .prepareStatement(
                                            "UPDATE control_contract SET core_local_state = ?, updated_at_utc = ? WHERE id = 1")) {
                        upd.setString(1, CoreLocalState.MAINTENANCE.name());
                        upd.setString(2, Instant.now().toString());
                        upd.executeUpdate();
                    }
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
