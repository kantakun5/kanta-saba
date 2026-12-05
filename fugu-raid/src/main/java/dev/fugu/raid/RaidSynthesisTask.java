package dev.fugu.raid;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Pure-Java cancellable handle owning both the root {@link RaidBuildPlan} future and all child cell
 * synthesis futures (including P5 themed templates, BlockData specs, and mob spawns).
 */
public record RaidSynthesisTask(CompletableFuture<RaidBuildPlan> planFuture, Runnable cancelAction) {
    public RaidSynthesisTask {
        Objects.requireNonNull(planFuture, "planFuture");
        Objects.requireNonNull(cancelAction, "cancelAction");
    }

    public void cancel() {
        cancelAction.run();
    }

    /** Returns whether the root plan future has finished (normally, exceptionally, or cancelled). */
    public boolean isDone() {
        return planFuture.isDone();
    }

    /** Returns whether the root plan future was cancelled. */
    public boolean isCancelled() {
        return planFuture.isCancelled();
    }
}
