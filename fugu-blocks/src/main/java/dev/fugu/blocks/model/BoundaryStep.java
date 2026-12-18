package dev.fugu.blocks.model;

/**
 * The unified seven-step boundary protocol (B-233b design 2.2.3): every two-phase
 * boundary walks steps 1-7 in order; pure-local operations use the single
 * {@code LOCAL_COMMIT} record instead (see {@link BoundaryPhase#isLocalCommit()}).
 */
public enum BoundaryStep {
    BEGIN_BOUNDARY(1),
    ANCHOR_PRE_SYNC(2),
    EXECUTE_EFFECT(3),
    VERIFY_FACTS(4),
    FINALIZE_LOCAL(5),
    ANCHOR_COMMIT_SYNC(6),
    RELEASE_SCOPE(7);

    private final int stepNumber;

    BoundaryStep(int stepNumber) {
        this.stepNumber = stepNumber;
    }

    public int stepNumber() {
        return stepNumber;
    }

    public static BoundaryStep fromStepNumber(int stepNumber) {
        for (BoundaryStep step : values()) {
            if (step.stepNumber == stepNumber) {
                return step;
            }
        }
        throw new IllegalArgumentException("unknown boundary step number: " + stepNumber);
    }
}
