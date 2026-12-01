package dev.fugu.core.admission;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.ControllerDesiredState;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EffectiveLifecycleState;
import dev.fugu.core.control.ControlPlane;

/**
 * Evaluates admission against a single atomic {@link ControlPlane.Snapshot} so concurrent
 * lifecycle transitions cannot produce torn context/state checks (BUG-136).
 */
public final class AdmissionGate implements AdmissionService {
    private final ControlPlane controlPlane;

    public AdmissionGate(ControlPlane controlPlane) {
        this.controlPlane = controlPlane;
    }

    public void setControllerDesired(ControllerDesiredState desired) {
        controlPlane.setControllerDesired(desired);
    }

    public EffectiveLifecycleState effectiveState() {
        return effectiveOf(controlPlane.snapshot());
    }

    private static EffectiveLifecycleState effectiveOf(ControlPlane.Snapshot snap) {
        if (snap == null || snap.adopted() == null) {
            return EffectiveLifecycleState.MAINTENANCE;
        }
        if (snap.controllerDesired() == ControllerDesiredState.ACTIVE
                && snap.localState() == CoreLocalState.ACTIVE) {
            return EffectiveLifecycleState.ACTIVE;
        }
        return EffectiveLifecycleState.MAINTENANCE;
    }

    @Override
    public AdmissionResult admit(AdmissionRequest request) {
        ControlPlane.Snapshot snap = controlPlane.snapshot();
        ControlContext assigned = snap.adopted();
        if (assigned == null) {
            return AdmissionResult.rejected(
                    FuguErrorCode.ADMISSION_REJECTED,
                    EffectiveLifecycleState.MAINTENANCE,
                    request.proposedContext());
        }
        EffectiveLifecycleState effective = effectiveOf(snap);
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
