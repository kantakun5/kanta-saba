package dev.fugu.api.control;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;

public interface ControlPlaneService {
    AdoptResult adoptContract(AdoptRequest request);

    StatusResult status();

    record AdoptRequest(DeploymentId deploymentId, long controlEpoch, boolean desireActive) {}

    record AdoptResult(FuguErrorCode errorCode, ControlContext adoptedContext, CoreLocalState localState) {
        public static AdoptResult ok(ControlContext context, CoreLocalState localState) {
            return new AdoptResult(FuguErrorCode.OK, context, localState);
        }

        public static AdoptResult error(FuguErrorCode code, ControlContext context, CoreLocalState localState) {
            return new AdoptResult(code, context, localState);
        }
    }

    record StatusResult(
            FuguErrorCode errorCode,
            CoreLocalState localState,
            Optional<ControlContext> adoptedContext) {}
}
