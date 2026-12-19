package dev.fugu.blocks.world;

import java.util.Map;

/**
 * Timing evidence attached to physical evidence (B-233b design 2.4). Exactly two kinds exist
 * and they must never be fabricated into one another:
 * <ul>
 *   <li>{@link EventFlowTimingTuple} — a real Paper event flowed (HIGHEST/MONITOR/post-event);</li>
 *   <li>{@link NoEventWithdrawalEvidence} — no continuation event ever fired and a withdrawal
 *       won; claiming HIGHEST/MONITOR ticks for it is forbidden.</li>
 * </ul>
 */
public sealed interface TimingEvidence permits EventFlowTimingTuple, NoEventWithdrawalEvidence {

    String timingKind();

    MonotonicOrder order();

    Map<String, Object> toJsonMap();

    boolean isValid();

    default void validate() {
        if (!isValid()) {
            throw new IllegalStateException("invalid timing evidence: " + timingKind());
        }
    }
}
