package dev.fugu.blocks.world;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Real-event timing tuple (B-233b design 2.4 A): HIGHEST observation, MONITOR observation
 * (observe-only; MONITOR never proves save or vanilla completion), post-event live observation
 * at least one tick later, the save barrier, and the off-thread disk-proof read-back. All
 * ordering is tick/monotonic-nanos based; wall clock is never consulted.
 */
public record EventFlowTimingTuple(
        long highestObservedTick,
        long monitorObservedTick,
        long eventObservedMonotonicNanos,
        long postEventLiveObservedTick,
        long saveBarrierSeq,
        long saveBarrierCompletedMonotonicNanos,
        long diskProofReadMonotonicNanos,
        MonotonicOrder order) implements TimingEvidence {

    public EventFlowTimingTuple {
        Objects.requireNonNull(order, "order");
        if (highestObservedTick < 0 || monitorObservedTick < 0 || postEventLiveObservedTick < 0) {
            throw new IllegalArgumentException("observed ticks must be >= 0");
        }
        if (saveBarrierSeq < 0) {
            throw new IllegalArgumentException("saveBarrierSeq must be >= 0");
        }
        if (highestObservedTick > monitorObservedTick) {
            // P-2 #7: HIGHEST is observed no later than MONITOR (same event flow).
            throw new IllegalArgumentException(
                    "highestObservedTick must be <= monitorObservedTick: highest="
                            + highestObservedTick + " monitor=" + monitorObservedTick);
        }
        if (postEventLiveObservedTick < monitorObservedTick + 1) {
            throw new IllegalArgumentException(
                    "postEventLiveObservedTick must be >= monitorObservedTick + 1: post="
                            + postEventLiveObservedTick + " monitor=" + monitorObservedTick);
        }
        if (diskProofReadMonotonicNanos < saveBarrierCompletedMonotonicNanos) {
            throw new IllegalArgumentException(
                    "diskProofReadMonotonicNanos must be >= saveBarrierCompletedMonotonicNanos");
        }
        if (saveBarrierCompletedMonotonicNanos < eventObservedMonotonicNanos) {
            throw new IllegalArgumentException(
                    "saveBarrierCompletedMonotonicNanos must be >= eventObservedMonotonicNanos");
        }
    }

    @Override
    public String timingKind() {
        return "EVENT_FLOW";
    }

    @Override
    public boolean isValid() {
        return highestObservedTick >= 0
                && highestObservedTick <= monitorObservedTick
                && monitorObservedTick >= 0
                && postEventLiveObservedTick >= monitorObservedTick + 1
                && saveBarrierSeq >= 0
                && saveBarrierCompletedMonotonicNanos >= eventObservedMonotonicNanos
                && diskProofReadMonotonicNanos >= saveBarrierCompletedMonotonicNanos;
    }

    @Override
    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("timingKind", timingKind());
        map.put("highestObservedTick", highestObservedTick);
        map.put("monitorObservedTick", monitorObservedTick);
        map.put("eventObservedMonotonicNanos", eventObservedMonotonicNanos);
        map.put("postEventLiveObservedTick", postEventLiveObservedTick);
        map.put("saveBarrierSeq", saveBarrierSeq);
        map.put("saveBarrierCompletedMonotonicNanos", saveBarrierCompletedMonotonicNanos);
        map.put("diskProofReadMonotonicNanos", diskProofReadMonotonicNanos);
        map.put("order", order.toJsonMap());
        return map;
    }
}
