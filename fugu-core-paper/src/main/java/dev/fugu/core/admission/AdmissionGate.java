package dev.fugu.core.admission;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.ControllerDesiredState;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EffectiveLifecycleState;
import dev.fugu.core.control.ControlPlane;

public final class AdmissionGate implements AdmissionService {
    private final ControlPlane controlPlane;
    private volatile ControllerDesiredState controllerDesired = ControllerDesiredState.MAINTENANCE;

    public AdmissionGate(ControlPlane controlPlane) {
        this.controlPlane = controlPlane;
    }

    public void setControllerDesired(ControllerDesiredState desired) {
        this.controllerDesired = desired;
    }

    public EffectiveLifecycleState effectiveState() {
        ControlContext adopted;
        try {
            adopted = controlPlane.requireAdopted();
        } catch (IllegalStateException ex) {
            return EffectiveLifecycleState.MAINTENANCE;
        }
        CoreLocalState local = controlPlane.localState();
        if (controllerDesired == ControllerDesiredState.ACTIVE
                && local == CoreLocalState.ACTIVE) {
            return EffectiveLifecycleState.ACTIVE;
        }
        return EffectiveLifecycleState.MAINTENANCE;
    }

    @Override
    public AdmissionResult admit(AdmissionRequest request) {
        EffectiveLifecycleState effective = effectiveState();
        ControlContext assigned;
        try {
            assigned = controlPlane.requireAdopted();
        } catch (IllegalStateException ex) {
            return AdmissionResult.rejected(
                    FuguErrorCode.ADMISSION_REJECTED,
                    EffectiveLifecycleState.MAINTENANCE,
                    request.proposedContext());
        }
        if (request.proposedContext() != null
                && !assigned.matches(
                        request.proposedContext().deploymentId(),
                        request.proposedContext().controlEpoch())) {
            return AdmissionResult.rejected(FuguErrorCode.STALE_CONTROL_EPOCH, effective, assigned);
        }
        if (effective != EffectiveLifecycleState.ACTIVE && !"lifecycle".equals(request.scope())) {
            return AdmissionResult.rejected(FuguErrorCode.ADMISSION_REJECTED, effective, assigned);
        }
        return AdmissionResult.allowed(effective, assigned);
    }
}
