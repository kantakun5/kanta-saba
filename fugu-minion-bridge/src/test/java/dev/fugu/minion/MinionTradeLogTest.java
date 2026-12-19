package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class MinionTradeLogTest {

    private record Call(
            String opId, int entryIndex, String targetId, String channel, String direction,
            int quantity, long amountMinor) {}

    private static final class FakeTradeLog implements ItemTradeLogService {
        final ArrayList<Call> calls = new ArrayList<>();
        CompletableFuture<Boolean> next = CompletableFuture.completedFuture(Boolean.TRUE);
        RuntimeException toThrow;

        @Override
        public void record(String targetId, String channel, String direction, int quantity, long amountMinor) {}

        @Override
        public CompletableFuture<Boolean> recordDurableAsync(
                String opId, int entryIndex, String targetId, String channel, String direction,
                int quantity, long amountMinor) {
            calls.add(new Call(opId, entryIndex, targetId, channel, direction, quantity, amountMinor));
            if (toThrow != null) {
                throw toThrow;
            }
            return next;
        }

        @Override
        public List<ItemTradeVolume> volumeBetween(Instant fromInclusive, Instant toExclusive) {
            return List.of();
        }
    }

    private static MinionTradeLog tradeLog(ItemTradeLogService service) {
        return new MinionTradeLog(Logger.getLogger("minion-test"), service);
    }

    @Test
    void durableRecord_delegatesMinionSellArgsAndMapsTrue() throws Exception {
        FakeTradeLog fake = new FakeTradeLog();
        String op = "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        Boolean ok =
                tradeLog(fake)
                        .recordDurableAsync(
                                op, 2, new SellJournal.Sale("minecraft:diamond", 3, 450L))
                        .get();
        assertTrue(ok);
        assertEquals(1, fake.calls.size());
        assertEquals(
                new Call(op, 2, "minecraft:diamond", ItemTradeLogService.MINION, ItemTradeLogService.SELL, 3, 450L),
                fake.calls.get(0));
    }

    @Test
    void durableRecord_falseAndFailurePathsMapToFalse() throws Exception {
        String op = "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        SellJournal.Sale sale = new SellJournal.Sale("minecraft:diamond", 1, 100L);

        FakeTradeLog falseFake = new FakeTradeLog();
        falseFake.next = CompletableFuture.completedFuture(Boolean.FALSE);
        assertFalse(tradeLog(falseFake).recordDurableAsync(op, 0, sale).get());

        FakeTradeLog failingFake = new FakeTradeLog();
        failingFake.next = CompletableFuture.failedFuture(new IllegalStateException("db down"));
        assertFalse(tradeLog(failingFake).recordDurableAsync(op, 0, sale).get());

        FakeTradeLog throwingFake = new FakeTradeLog();
        throwingFake.toThrow = new IllegalStateException("refused");
        assertFalse(tradeLog(throwingFake).recordDurableAsync(op, 0, sale).get());

        FakeTradeLog nullFake = new FakeTradeLog();
        nullFake.next = null;
        assertFalse(tradeLog(nullFake).recordDurableAsync(op, 0, sale).get());
    }

    @Test
    void durableRecord_absentServiceOrInvalidArgs_completeFalseWithoutCalling() throws Exception {
        assertFalse(
                tradeLog(null)
                        .recordDurableAsync(
                                "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                                0,
                                new SellJournal.Sale("minecraft:diamond", 1, 100L))
                        .get());

        FakeTradeLog fake = new FakeTradeLog();
        MinionTradeLog log = tradeLog(fake);
        assertFalse(log.recordDurableAsync("", 0, "minecraft:diamond", 1, 100L).get());
        assertFalse(log.recordDurableAsync("op", -1, "minecraft:diamond", 1, 100L).get());
        assertFalse(log.recordDurableAsync("op", 0, " ", 1, 100L).get());
        assertFalse(log.recordDurableAsync("op", 0, "minecraft:diamond", 0, 100L).get());
        assertFalse(log.recordDurableAsync("op", 0, "minecraft:diamond", 1, -1L).get());
        assertTrue(fake.calls.isEmpty());
    }

    @Test
    void durableRecord_neverThrowsSynchronously() {
        MinionTradeLog log = tradeLog(null);
        CompletableFuture<Boolean> future = log.recordDurableAsync(null, -5, null, 0, -1L);
        assertFalse(future.getNow(Boolean.TRUE));
    }
}
