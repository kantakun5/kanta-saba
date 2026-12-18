package dev.fugu.companion.fabric.client.onboarding;

/**
 * Fabric-side immutable view of the onboarding {@code SNAPSHOT} flags (B-239 §3-2).
 * The conversion from the companion-client {@code OnboardingSnapshot} record lives in
 * {@link OnboardingSnapshotBridge} so this type stays pure Java and unit-testable.
 *
 * <p>{@code stepsMask} bits: 0 = menu shown, 1 = trader unlocked, 2 = combat mode tried.
 * {@code pendingToastId} uses {@code -1} for "none".</p>
 */
public record OnboardingSnapshotView(
        boolean welcomeOfferAuto,
        boolean hudVisible,
        boolean completed,
        boolean hidden,
        boolean tradersAvailable,
        boolean combatAvailable,
        boolean leftAltAvailable,
        int stepsMask,
        int rewardState,
        int pendingToastId) {

    public static final int STEP_MENU = 0;
    public static final int STEP_TRADER = 1;
    public static final int STEP_COMBAT = 2;
    public static final int ALL_STEPS_MASK = 0b111;
    public static final int NO_PENDING_TOAST = -1;

    public OnboardingSnapshotView {
        stepsMask &= ALL_STEPS_MASK;
        if (pendingToastId < 0 || pendingToastId > 5) {
            pendingToastId = NO_PENDING_TOAST;
        }
    }

    public static OnboardingSnapshotView empty() {
        return new OnboardingSnapshotView(false, false, false, false, false, false, false, 0, 0, -1);
    }

    public boolean stepDone(int step) {
        return step >= 0 && step <= 2 && (stepsMask & (1 << step)) != 0;
    }

    public boolean allStepsDone() {
        return (stepsMask & ALL_STEPS_MASK) == ALL_STEPS_MASK;
    }

    /** Both joined capabilities must be present before the rewarded course may progress. */
    public boolean capabilitiesNormal() {
        return tradersAvailable && combatAvailable;
    }

    /** Mini HUD shows only for a visible, unhidden, incomplete course with normal capabilities. */
    public boolean isMiniHudVisible() {
        return hudVisible && !hidden && !completed && capabilitiesNormal();
    }

    public boolean hasPendingToast() {
        return pendingToastId != NO_PENDING_TOAST;
    }
}
