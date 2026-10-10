package dev.fugu.paper.control;

import dev.fugu.controller.DesiredStateSnapshot;
import java.nio.file.Path;
import java.util.Objects;

/** Resolves controller desired-state.json relative to the Paper server root. */
public final class ControllerBootGate {
    public record Decision(boolean allowActive, DesiredStateSnapshot.Snapshot snapshot, String reason) {}

    private ControllerBootGate() {}

    public static Decision evaluate(Path serverRoot, Path configuredPath) {
        Objects.requireNonNull(serverRoot, "serverRoot");
        Path file =
                configuredPath != null
                        ? (configuredPath.isAbsolute()
                                ? configuredPath
                                : serverRoot.resolve(configuredPath))
                        : serverRoot.resolve("controller").resolve("desired-state.json");
        DesiredStateSnapshot.LoadResult loaded = DesiredStateSnapshot.load(file);
        if (!loaded.ok()) {
            return new Decision(false, null, loaded.message());
        }
        DesiredStateSnapshot.Snapshot snap = loaded.snapshot().orElseThrow();
        if (snap.desiredState() != dev.fugu.contracts.state.ControllerDesiredState.ACTIVE) {
            return new Decision(
                    false, snap, "desiredState=" + snap.desiredState() + " (ACTIVE required)");
        }
        return new Decision(true, snap, "controller snapshot ACTIVE");
    }
}
