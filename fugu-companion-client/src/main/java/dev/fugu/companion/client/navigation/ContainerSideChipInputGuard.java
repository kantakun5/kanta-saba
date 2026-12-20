package dev.fugu.companion.client.navigation;

/**
 * Pure-Java input guard that keeps side-chip mouse interactions from leaking into the vanilla
 * container screen.
 *
 * <p>Tracks mouse buttons {@code 0..7} by press origin. Once a press starts on the chip, its
 * drag and matching release are consumed even if the chip collapses, moves or hides in between,
 * so a cursor-held item is never dropped outside the container ({@code slot -999}).
 */
public final class ContainerSideChipInputGuard {
    public enum ClickDecision {
        PASS_TO_CONTAINER,
        PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
        CONSUME_AND_LATCH_RELEASE
    }

    private int latchedButtonsMask;

    public ContainerSideChipInputGuard() {}

    public synchronized ClickDecision onMouseDown(
            VanillaStationChipLayout.Plan plan, double mx, double my, int button) {
        if (!isTrackable(button)) {
            return ClickDecision.PASS_TO_CONTAINER;
        }
        if (plan == null || plan.mode() == VanillaStationChipLayout.Mode.HIDDEN) {
            clearButton(button);
            return ClickDecision.PASS_TO_CONTAINER;
        }
        boolean onToggle = contains(plan.toggleRect(), mx, my);
        boolean expanded = plan.mode() == VanillaStationChipLayout.Mode.EXPANDED;
        boolean onCta = expanded && contains(plan.ctaRect(), mx, my);
        boolean onPanel = expanded && contains(plan.panelRect(), mx, my);
        if (!onToggle && !onCta && !onPanel) {
            clearButton(button);
            return ClickDecision.PASS_TO_CONTAINER;
        }
        latchButton(button);
        if (button == 0 && (onToggle || onCta)) {
            return ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE;
        }
        return ClickDecision.CONSUME_AND_LATCH_RELEASE;
    }

    public synchronized boolean shouldConsumeMouseDrag(int button) {
        return isTrackable(button) && isLatched(button);
    }

    /**
     * Returns {@code true} (and unlatches) for a chip-owned press. This stays true even after the
     * chip has collapsed, moved or hidden so the vanilla {@code slot -999} drop never fires.
     */
    public synchronized boolean shouldConsumeMouseRelease(int button) {
        if (!isTrackable(button) || !isLatched(button)) {
            return false;
        }
        clearButton(button);
        return true;
    }

    public synchronized void reset() {
        latchedButtonsMask = 0;
    }

    private boolean isLatched(int button) {
        return (latchedButtonsMask & (1 << button)) != 0;
    }

    private void latchButton(int button) {
        latchedButtonsMask |= 1 << button;
    }

    private void clearButton(int button) {
        latchedButtonsMask &= ~(1 << button);
    }

    private static boolean isTrackable(int button) {
        return button >= 0 && button <= 7;
    }

    private static boolean contains(VanillaStationChipLayout.Rect rect, double mx, double my) {
        return rect != null && rect.contains(mx, my);
    }
}
