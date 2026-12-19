package dev.fugu.api.protect;

/**
 * B-268: thread-scoped marker for synthetic protection-probe events.
 *
 * <p>Region guards fire a synthetic {@code BlockPlaceEvent} so protection plugins
 * can veto a placement. That event is not a real player placement, so unrelated
 * MONITOR listeners (for example Life rune block-place XP) must ignore it while
 * {@link #isProbing()} is true. Depth-counted so nested probes unwind safely.</p>
 */
public final class RegionProbeContext {
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private RegionProbeContext() {}

    public static boolean isProbing() {
        return DEPTH.get() > 0;
    }

    public static void enter() {
        DEPTH.set(DEPTH.get() + 1);
    }

    public static void exit() {
        int depth = DEPTH.get();
        if (depth <= 1) {
            DEPTH.remove();
        } else {
            DEPTH.set(depth - 1);
        }
    }
}
