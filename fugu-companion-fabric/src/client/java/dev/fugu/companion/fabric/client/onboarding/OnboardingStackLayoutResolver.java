package dev.fugu.companion.fabric.client.onboarding;

/**
 * Pure shared layout resolver for the onboarding mini-HUD and first-action toast.
 * The companion-client {@code OnboardingLayoutMath} already stacks them disjointly in
 * the normal case; this resolver is the fabric-side guarantee for every composite
 * state: a live market-toast stack pushes the mini-HUD below it, and the toast is
 * shifted below the mini-HUD whenever the two would intersect (or is reported empty
 * when it cannot fit on screen). Both overlays resolve through this single function,
 * so their rectangles can never land on the same spot independently.
 */
public final class OnboardingStackLayoutResolver {

    public static final int STACK_GAP = 4;

    public record Resolved(OnboardingLayoutBridge.Rect miniHud, OnboardingLayoutBridge.Rect toast) {}

    private OnboardingStackLayoutResolver() {}

    /**
     * @param marketBottom bottom edge of the live market-toast stack, or {@code -1} when
     *     no market toast is showing
     */
    /**
     * B-297 overload: the mini-HUD is pushed below both the market-toast stack and the
     * solver's effective right column (perf line / minimap / dummy / market toasts).
     * The 5-arg form above keeps its exact behaviour for existing callers/tests.
     */
    public static Resolved resolve(
            OnboardingLayoutBridge.Rect miniHud,
            OnboardingLayoutBridge.Rect toast,
            int screenW,
            int screenH,
            int marketBottom,
            int rightColumnBottom) {
        return resolve(miniHud, toast, screenW, screenH, Math.max(marketBottom, rightColumnBottom));
    }

    public static Resolved resolve(
            OnboardingLayoutBridge.Rect miniHud,
            OnboardingLayoutBridge.Rect toast,
            int screenW,
            int screenH,
            int marketBottom) {
        OnboardingLayoutBridge.Rect mini = emptyIfNull(miniHud);
        OnboardingLayoutBridge.Rect resolvedToast = emptyIfNull(toast);
        if (screenW <= 0 || screenH <= 0) {
            return new Resolved(new OnboardingLayoutBridge.Rect(0, 0, 0, 0),
                    new OnboardingLayoutBridge.Rect(0, 0, 0, 0));
        }
        if (!mini.isEmpty() && marketBottom >= 0 && mini.y() < marketBottom + STACK_GAP) {
            int shiftedY = marketBottom + STACK_GAP;
            if (shiftedY + mini.height() <= screenH - STACK_GAP) {
                mini = new OnboardingLayoutBridge.Rect(mini.x(), shiftedY, mini.width(), mini.height());
            }
        }
        if (!mini.isEmpty() && !resolvedToast.isEmpty() && mini.intersects(resolvedToast)) {
            int shiftedY = mini.bottom() + STACK_GAP;
            if (shiftedY + resolvedToast.height() <= screenH - STACK_GAP) {
                resolvedToast =
                        new OnboardingLayoutBridge.Rect(
                                resolvedToast.x(), shiftedY, resolvedToast.width(), resolvedToast.height());
            } else {
                // No room below the mini-HUD: report the toast as not drawable this frame.
                resolvedToast = new OnboardingLayoutBridge.Rect(0, 0, 0, 0);
            }
        }
        return new Resolved(mini, resolvedToast);
    }

    private static OnboardingLayoutBridge.Rect emptyIfNull(OnboardingLayoutBridge.Rect rect) {
        return rect == null ? new OnboardingLayoutBridge.Rect(0, 0, 0, 0) : rect;
    }
}
