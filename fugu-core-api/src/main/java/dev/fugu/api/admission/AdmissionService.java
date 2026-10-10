package dev.fugu.api.admission;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.EffectiveLifecycleState;

public interface AdmissionService {
    AdmissionResult admit(AdmissionRequest request);

    record AdmissionRequest(String scope, ControlContext proposedContext) {}

    record AdmissionResult(
            FuguErrorCode errorCode,
            EffectiveLifecycleState effectiveState,
            ControlContext assignedContext) {
        public static AdmissionResult allowed(EffectiveLifecycleState state, ControlContext context) {
            return new AdmissionResult(FuguErrorCode.OK, state, context);
        }

        public static AdmissionResult rejected(FuguErrorCode code, EffectiveLifecycleState state, ControlContext context) {
            return new AdmissionResult(code, state, context);
        }
    }
}
