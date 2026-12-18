package dev.fugu.companion.fabric.client.onboarding;

/**
 * Pure stability gate for opening {@code WelcomeGuideScreen} (B-239 §3-4 / §3-7).
 * The welcome offer must wait until no other screen, loading overlay, raid/boss
 * presentation, cut-in, death or passenger state can be interrupted.
 */
public final class OnboardingWelcomeGate {

    public record Inputs(
            boolean playerPresent,
            boolean levelPresent,
            boolean screenOpen,
            boolean overlayPresent,
            boolean raidActive,
            boolean bossPresent,
            boolean cutinHiding,
            boolean deadOrDying,
            boolean passenger,
            boolean spectator,
            boolean combatSynced,
            boolean combatMode) {}

    private OnboardingWelcomeGate() {}

    public static boolean isStable(Inputs inputs) {
        return inputs != null
                && inputs.playerPresent()
                && inputs.levelPresent()
                && !inputs.screenOpen()
                && !inputs.overlayPresent()
                && !inputs.raidActive()
                && !inputs.bossPresent()
                && !inputs.cutinHiding()
                && !inputs.deadOrDying()
                && !inputs.passenger()
                && !inputs.spectator()
                && inputs.combatSynced()
                && !inputs.combatMode();
    }
}
