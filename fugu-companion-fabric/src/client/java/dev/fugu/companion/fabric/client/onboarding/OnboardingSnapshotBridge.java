package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.OnboardingSnapshot;

/**
 * Converts the companion-client onboarding snapshot record into the fabric-side
 * {@link OnboardingSnapshotView}. Field names/order follow the verified C1 contract
 * (B-239 §3-2 flags bit0..bit6, stepsMask, rewardState, pendingToastId).
 */
public final class OnboardingSnapshotBridge {

    private OnboardingSnapshotBridge() {}

    public static OnboardingSnapshotView from(OnboardingSnapshot snapshot) {
        if (snapshot == null) {
            return OnboardingSnapshotView.empty();
        }
        return new OnboardingSnapshotView(
                snapshot.welcomeOfferAuto(),
                snapshot.hudVisible(),
                snapshot.completed(),
                snapshot.hidden(),
                snapshot.tradersAvailable(),
                snapshot.combatAvailable(),
                snapshot.leftAltAvailable(),
                snapshot.stepsMask(),
                snapshot.rewardState(),
                snapshot.pendingToastId());
    }
}
