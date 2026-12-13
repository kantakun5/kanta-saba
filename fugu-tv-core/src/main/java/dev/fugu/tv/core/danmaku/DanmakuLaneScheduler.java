package dev.fugu.tv.core.danmaku;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic lane assignment for danmaku playback.
 *
 * <p>Scrolling ({@code naka}) comments use {@value #DEFAULT_NAKA_LANES} lanes. A lane is
 * only reused immediately when the new comment's head cannot overlap the previous
 * comment's tail at entry and cannot catch up to it before it leaves the screen.
 * Otherwise the comment is delayed to the earliest feasible lane start. Fixed
 * ({@code ue}/{@code shita}) comments stack in their own lanes from the top/bottom.</p>
 */
public final class DanmakuLaneScheduler {
    public static final int DEFAULT_NAKA_LANES = 12;
    public static final int DEFAULT_STACK_LANES = 3;
    public static final long NAKA_TRAVEL_MS = 8_000L;
    public static final long FIXED_DISPLAY_MS = 3_000L;

    /** Virtual screen width in abstract units. */
    private static final double SCREEN_WIDTH = 1_000.0d;
    private static final double ENTRY_SAFETY_MS = 150.0d;

    public record Assignment(DanmakuComment comment, DanmakuComment.Mode mode, int laneIndex,
            long startVposMs, long endVposMs, boolean delayed) {
    }

    private static final class LaneState {
        private DanmakuComment last;
        private long lastStartMs;
        private long lastDurationMs;
        private double lastWidth;
        private double lastSpeed;
        private long availableFromMs = Long.MIN_VALUE;
    }

    private final int nakaLanes;
    private final int stackLanesPerMode;
    private final List<LaneState> nakaLaneStates;
    private final List<LaneState> ueLaneStates;
    private final List<LaneState> shitaLaneStates;

    public DanmakuLaneScheduler() {
        this(DEFAULT_NAKA_LANES, DEFAULT_STACK_LANES);
    }

    public DanmakuLaneScheduler(int nakaLanes, int stackLanesPerMode) {
        if (nakaLanes <= 0 || nakaLanes > DEFAULT_NAKA_LANES) {
            throw new IllegalArgumentException("nakaLanes must be in 1..12");
        }
        if (stackLanesPerMode <= 0 || stackLanesPerMode > 6) {
            throw new IllegalArgumentException("stackLanesPerMode must be in 1..6");
        }
        this.nakaLanes = nakaLanes;
        this.stackLanesPerMode = stackLanesPerMode;
        this.nakaLaneStates = newStates(nakaLanes);
        this.ueLaneStates = newStates(stackLanesPerMode);
        this.shitaLaneStates = newStates(stackLanesPerMode);
    }

    private static List<LaneState> newStates(int count) {
        List<LaneState> states = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            states.add(new LaneState());
        }
        return states;
    }

    public int nakaLaneCount() {
        return nakaLanes;
    }

    public int stackLaneCountPerMode() {
        return stackLanesPerMode;
    }

    public Assignment assign(DanmakuComment comment) {
        if (comment == null) {
            throw new IllegalArgumentException("comment must not be null");
        }
        return switch (comment.mode()) {
            case NAKA -> assignNaka(comment);
            case UE -> assignFixed(comment, ueLaneStates);
            case SHITA -> assignFixed(comment, shitaLaneStates);
        };
    }

    public int laneFor(DanmakuComment comment) {
        return assign(comment).laneIndex();
    }

    public List<Assignment> assignAll(List<DanmakuComment> comments) {
        if (comments == null) {
            throw new IllegalArgumentException("comments must not be null");
        }
        List<DanmakuComment> sorted = new ArrayList<>(comments);
        sorted.sort((a, b) -> {
            int byVpos = Long.compare(a.vposMs(), b.vposMs());
            return byVpos != 0 ? byVpos : Long.compare(a.no(), b.no());
        });
        List<Assignment> assignments = new ArrayList<>(sorted.size());
        for (DanmakuComment comment : sorted) {
            assignments.add(assign(comment));
        }
        return List.copyOf(assignments);
    }

    private Assignment assignNaka(DanmakuComment comment) {
        double width = widthOf(comment);
        double speed = (SCREEN_WIDTH + width) / (double) NAKA_TRAVEL_MS;
        for (int lane = 0; lane < nakaLaneStates.size(); lane++) {
            LaneState state = nakaLaneStates.get(lane);
            if (state.last == null || canEnterImmediately(state, comment.vposMs(), speed)) {
                occupyNaka(state, comment, comment.vposMs(), width, speed);
                return new Assignment(comment, comment.mode(), lane, comment.vposMs(),
                        comment.vposMs() + NAKA_TRAVEL_MS, false);
            }
        }
        // No lane is free at the comment time: delay into the lane that frees earliest.
        int bestLane = -1;
        long bestStart = Long.MAX_VALUE;
        for (int lane = 0; lane < nakaLaneStates.size(); lane++) {
            long candidateStart = earliestFeasibleStartNaka(nakaLaneStates.get(lane), comment.vposMs(), speed);
            if (candidateStart < bestStart) {
                bestStart = candidateStart;
                bestLane = lane;
            }
        }
        long start = Math.max(bestStart, comment.vposMs());
        occupyNaka(nakaLaneStates.get(bestLane), comment, start, width, speed);
        return new Assignment(comment, comment.mode(), bestLane, start, start + NAKA_TRAVEL_MS, start > comment.vposMs());
    }

    private Assignment assignFixed(DanmakuComment comment, List<LaneState> lanes) {
        int bestLane = -1;
        long bestStart = Long.MAX_VALUE;
        for (int lane = 0; lane < lanes.size(); lane++) {
            long start = Math.max(comment.vposMs(), lanes.get(lane).availableFromMs);
            if (start < bestStart) {
                bestStart = start;
                bestLane = lane;
            }
        }
        LaneState state = lanes.get(bestLane);
        state.last = comment;
        state.lastStartMs = bestStart;
        state.lastDurationMs = FIXED_DISPLAY_MS;
        state.availableFromMs = bestStart + FIXED_DISPLAY_MS;
        return new Assignment(comment, comment.mode(), bestLane, bestStart,
                bestStart + FIXED_DISPLAY_MS, bestStart > comment.vposMs());
    }

    private boolean canEnterImmediately(LaneState state, long startMs, double newSpeed) {
        if (state.last == null) {
            return true;
        }
        double gapMs = (double) (startMs - state.lastStartMs);
        if (gapMs < 0.0d) {
            return false;
        }
        // Entry: the previous tail must have reached the right edge.
        double requiredGap = state.lastWidth / state.lastSpeed + ENTRY_SAFETY_MS;
        if (gapMs < requiredGap) {
            return false;
        }
        // Catch-up: a faster comment must not reach the previous tail before it exits.
        if (newSpeed > state.lastSpeed) {
            double catchTime = (newSpeed * (double) startMs - state.lastSpeed * (double) state.lastStartMs
                    - state.lastWidth) / (newSpeed - state.lastSpeed);
            double prevExitTime = (double) state.lastStartMs
                    + (SCREEN_WIDTH + state.lastWidth) / state.lastSpeed;
            if (catchTime < prevExitTime) {
                return false;
            }
        }
        return true;
    }

    private long earliestFeasibleStartNaka(LaneState state, long notBeforeMs, double newSpeed) {
        if (state.last == null) {
            return notBeforeMs;
        }
        // Search forward in 50ms steps up to the previous exit plus its travel time; the
        // entry condition alone guarantees feasibility once the previous tail has entered,
        // and delaying also removes any catch-up because the previous comment moves left.
        long start = notBeforeMs;
        long limit = state.lastStartMs + state.lastDurationMs + NAKA_TRAVEL_MS;
        while (start <= limit) {
            if (canEnterImmediately(state, start, newSpeed)) {
                return start;
            }
            start += 50L;
        }
        return limit;
    }

    private void occupyNaka(LaneState state, DanmakuComment comment, long startMs, double width, double speed) {
        state.last = comment;
        state.lastStartMs = startMs;
        state.lastDurationMs = NAKA_TRAVEL_MS;
        state.lastWidth = width;
        state.lastSpeed = speed;
        state.availableFromMs = startMs + NAKA_TRAVEL_MS;
    }

    static double widthOf(DanmakuComment comment) {
        return Math.max(50.0d, comment.textCodePointCount() * 10.0d);
    }

    public static double estimatedWidth(DanmakuComment comment) {
        return widthOf(comment);
    }
}
