package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import dev.fugu.core.FuguCore;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** B-238 ItemTradeLogCore.recordDurableAsync: V15 dedup idempotency (design §7.3.4). */
class ItemTradeLogDurableTest {
    @Test
    void firstInsertReplayAndFingerprintConflict() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var log = core.itemTradeLog();
            assertTrue(log.recordDurableAsync("minion-sell-op1", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 3, 300L).get(10, TimeUnit.SECONDS));
            assertEquals(1, countRows(core));

            // Idempotent replay: true again, still exactly one log row.
            assertTrue(log.recordDurableAsync("minion-sell-op1", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 3, 300L).get(10, TimeUnit.SECONDS));
            assertEquals(1, countRows(core));

            // Same (op, index) with a different fingerprint: fail-closed false, no second row.
            assertFalse(log.recordDurableAsync("minion-sell-op1", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 3, 999L).get(10, TimeUnit.SECONDS));
            assertEquals(1, countRows(core));
            assertFalse(log.recordDurableAsync("minion-sell-op1", 0, "minecraft:stone",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 3, 300L).get(10, TimeUnit.SECONDS));
            assertEquals(1, countRows(core));

            // A different entry index is a new durable row.
            assertTrue(log.recordDurableAsync("minion-sell-op1", 1, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 1, 100L).get(10, TimeUnit.SECONDS));
            assertEquals(2, countRows(core));

            Instant from = Instant.now().minusSeconds(60);
            Instant to = Instant.now().plusSeconds(60);
            assertEquals(List.of(new ItemTradeVolume("minecraft:bread", 400L)), log.volumeBetween(from, to));
        }
    }

    @Test
    void invalidDurableInputsCompleteFalseWithoutRows() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var log = core.itemTradeLog();
            assertFalse(log.recordDurableAsync("", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 1, 1L).get(10, TimeUnit.SECONDS));
            assertFalse(log.recordDurableAsync("op", -1, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 1, 1L).get(10, TimeUnit.SECONDS));
            assertFalse(log.recordDurableAsync("op", 0, " ",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 1, 1L).get(10, TimeUnit.SECONDS));
            assertFalse(log.recordDurableAsync("op", 0, "minecraft:bread",
                    "auction", ItemTradeLogService.SELL, 1, 1L).get(10, TimeUnit.SECONDS));
            assertFalse(log.recordDurableAsync("op", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 0, 1L).get(10, TimeUnit.SECONDS));
            assertFalse(log.recordDurableAsync("op", 0, "minecraft:bread",
                    ItemTradeLogService.MINION, ItemTradeLogService.SELL, 1, -1L).get(10, TimeUnit.SECONDS));
            assertEquals(0, countRows(core));
        }
    }

    private static int countRows(FuguCore core) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    var rs = st.executeQuery("SELECT COUNT(*) FROM item_trade_log")) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        });
    }
}
