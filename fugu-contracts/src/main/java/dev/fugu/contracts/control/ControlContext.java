package dev.fugu.contracts.control;

import dev.fugu.contracts.ids.DeploymentId;
import java.util.Objects;

/**
 * Control fence context propagated from provisional admission through commit.
 */
public record ControlContext(DeploymentId deploymentId, long controlEpoch) {
    public ControlContext {
        Objects.requireNonNull(deploymentId, "deploymentId");
        if (controlEpoch < 1L) {
            throw new IllegalArgumentException("controlEpoch must be >= 1");
        }
    }

    public boolean matches(DeploymentId otherDeploymentId, long otherEpoch) {
        return deploymentId.equals(otherDeploymentId) && controlEpoch == otherEpoch;
    }
}
