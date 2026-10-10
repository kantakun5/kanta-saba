package dev.fugu.harness;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Deterministic fault injection helpers for claim / playerdata barrier tests. */
public final class FaultHelpers {
    private final AtomicBoolean skipPlayerdataSave = new AtomicBoolean(false);
    private final AtomicBoolean crashBeforeCommit = new AtomicBoolean(false);

    public void injectSkipPlayerdataSave(boolean enabled) {
        skipPlayerdataSave.set(enabled);
    }

    public void injectCrashBeforeCommit(boolean enabled) {
        crashBeforeCommit.set(enabled);
    }

    public boolean playerdataSaveObserved() {
        return !skipPlayerdataSave.get();
    }

    public void beforeCommitCheckpoint(String label) {
        Objects.requireNonNull(label, "label");
        if (crashBeforeCommit.get()) {
            throw new SimulatedCrashException("simulated crash before commit: " + label);
        }
    }

    public static final class SimulatedCrashException extends RuntimeException {
        public SimulatedCrashException(String message) {
            super(message);
        }
    }
}
