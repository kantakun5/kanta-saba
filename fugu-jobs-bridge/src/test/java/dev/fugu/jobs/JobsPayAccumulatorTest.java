package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JobsPayAccumulatorTest {
    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void coalescesPendingThenCreditsOnDrain() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        acc.add(PLAYER, "a", 10L);
        acc.add(PLAYER, "a", 20L);
        List<JobsPayAccumulator.Drain> drained = acc.drainPending();
        assertEquals(1, drained.size());
        assertEquals(30L, drained.get(0).minor());
        assertEquals(0L, acc.remainderAfterBatch(PLAYER, 30L));
        assertTrue(acc.drainPending().isEmpty());
    }

    @Test
    void remainderIsUncreditedBatchOnly() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        acc.add(PLAYER, "a", 10L);
        acc.drainPending();
        assertEquals(90L, acc.remainderAfterBatch(PLAYER, 100L));
        assertEquals(40L, acc.remainderAfterBatch(PLAYER, 40L));
    }

    @Test
    void extraCreditCarriesToNextBatch() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        acc.add(PLAYER, "a", 100L);
        acc.drainPending();
        assertEquals(0L, acc.remainderAfterBatch(PLAYER, 30L));
        assertEquals(0L, acc.remainderAfterBatch(PLAYER, 70L));
        assertEquals(5L, acc.remainderAfterBatch(PLAYER, 5L));
    }

    @Test
    void ignoresNonPositiveAdds() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        acc.add(PLAYER, "a", 0L);
        acc.add(PLAYER, "a", -3L);
        assertTrue(acc.drainPending().isEmpty());
        assertEquals(7L, acc.remainderAfterBatch(PLAYER, 7L));
    }
}
