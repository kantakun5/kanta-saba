package dev.fugu.companion.fabric.client.onboarding;

/**
 * Pure suppression gate for first-action toasts (B-239 §3-5 / §3-7).
 * A suppressed offer must be answered with {@code TOAST_SUPPRESSED} and must not
 * consume the server-side lifetime bit.
 */
public final class OnboardingToastGate {

    public enum Decision {
        SHOW,
        /** Same toast id is already showing (or was shown): re-answer TOAST_SHOWN, never re-display. */
        RESEND_SHOWN,
        SUPPRESS_OTHER_TOAST,
        SUPPRESS_MARKET,
        SUPPRESS_RAID,
        SUPPRESS_BOSS,
        SUPPRESS_CUTIN,
        SUPPRESS_SCREEN,
        SUPPRESS_HUD_HIDDEN
    }

    public record Inputs(
            boolean raidActive,
            boolean bossPresent,
            boolean cutinHiding,
            boolean screenOpen,
            boolean hudHidden,
            boolean toastShowing,
            boolean sameToastShowing,
            boolean marketToastActive) {}

    private OnboardingToastGate() {}

    public static Decision decide(Inputs inputs) {
        if (inputs == null) {
            return Decision.SUPPRESS_SCREEN;
        }
        if (inputs.sameToastShowing()) {
            return Decision.RESEND_SHOWN;
        }
        if (inputs.toastShowing()) {
            return Decision.SUPPRESS_OTHER_TOAST;
        }
        if (inputs.marketToastActive()) {
            return Decision.SUPPRESS_MARKET;
        }
        if (inputs.raidActive()) {
            return Decision.SUPPRESS_RAID;
        }
        if (inputs.bossPresent()) {
            return Decision.SUPPRESS_BOSS;
        }
        if (inputs.cutinHiding()) {
            return Decision.SUPPRESS_CUTIN;
        }
        if (inputs.screenOpen()) {
            return Decision.SUPPRESS_SCREEN;
        }
        if (inputs.hudHidden()) {
            return Decision.SUPPRESS_HUD_HIDDEN;
        }
        return Decision.SHOW;
    }

    public static boolean isShow(Decision decision) {
        return decision == Decision.SHOW;
    }

    public static boolean isResendShown(Decision decision) {
        return decision == Decision.RESEND_SHOWN;
    }
}
