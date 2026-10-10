package dev.fugu.harness;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Fault-injection helpers for bridge/Core integration rehearsals.
 */
public final class FaultInjection {
    public enum Mode {
        NONE,
        CRASH_BEFORE_COMMIT,
        DUPLICATE_SUBMIT
    }

    private final AtomicBoolean crashBeforeCommit = new AtomicBoolean(false);
    private final AtomicInteger duplicateFanout = new AtomicInteger(1);

    public void armCrashBeforeCommit() {
        crashBeforeCommit.set(true);
    }

    public void armDuplicateSubmit(int times) {
        if (times < 2) {
            throw new IllegalArgumentException("duplicate submit requires times >= 2");
        }
        duplicateFanout.set(times);
    }

    public void reset() {
        crashBeforeCommit.set(false);
        duplicateFanout.set(1);
    }

    public <T> T runSubmit(Supplier<T> submitOnce) {
        Objects.requireNonNull(submitOnce, "submitOnce");
        if (crashBeforeCommit.get()) {
            crashBeforeCommit.set(false);
            throw new SimulatedCrashBeforeCommitException("Injected crash before COMMIT");
        }
        int times = duplicateFanout.getAndSet(1);
        T last = null;
        for (int i = 0; i < times; i++) {
            last = submitOnce.get();
        }
        return last;
    }

    public static final class SimulatedCrashBeforeCommitException extends RuntimeException {
        public SimulatedCrashBeforeCommitException(String message) {
            super(message);
        }
    }
}
