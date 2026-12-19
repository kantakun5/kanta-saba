package dev.fugu.qol.feature.creeper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * Coordinate-unit stack {@code SelfBlockMutationScope(coord, opId, expectedBefore, expectedAfter)}
 * (§4.2 point 3/4/6). The contamination handler exempts a change only when the stack top matches
 * the coordinate AND the exact before/after BlockData strings. Re-entering the same coordinate
 * (nested self-mutation) is an error the caller must quarantine as {@code REVIEW_REQUIRED}.
 */
public final class SelfBlockMutationScope implements AutoCloseable {

    public record Frame(ChunkSealTracker.CellKey coord, String opId, String expectedBefore, String expectedAfter, int depth) {}

    private static final ThreadLocal<Deque<Frame>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private final Frame frame;
    private boolean closed;

    private SelfBlockMutationScope(Frame frame) {
        this.frame = frame;
    }

    public static SelfBlockMutationScope enter(
            ChunkSealTracker.CellKey coord, String opId, String expectedBefore, String expectedAfter) {
        Objects.requireNonNull(coord, "coord");
        Deque<Frame> stack = STACK.get();
        for (Frame f : stack) {
            if (f.coord().equals(coord)) {
                throw new IllegalStateException("nested SelfBlockMutationScope for coord " + coord + " (op=" + opId + ")");
            }
        }
        Frame frame = new Frame(coord, opId, expectedBefore, expectedAfter, stack.size() + 1);
        stack.push(frame);
        return new SelfBlockMutationScope(frame);
    }

    /** True only when the current stack top is a self-mutation for exactly this change. */
    public static boolean isSelfMutation(ChunkSealTracker.CellKey coord, String beforeData, String afterData) {
        Deque<Frame> stack = STACK.get();
        if (stack.isEmpty() || coord == null) {
            return false;
        }
        Frame top = stack.peek();
        return top.coord().equals(coord)
                && Objects.equals(top.expectedBefore(), beforeData)
                && Objects.equals(top.expectedAfter(), afterData);
    }

    public static Frame currentTop() {
        Deque<Frame> stack = STACK.get();
        return stack.isEmpty() ? null : stack.peek();
    }

    public static int depth() {
        return STACK.get().size();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Deque<Frame> stack = STACK.get();
        if (!stack.isEmpty() && stack.peek() == frame) {
            stack.pop();
        } else {
            stack.remove(frame);
        }
        if (stack.isEmpty()) {
            STACK.remove();
        }
    }
}
