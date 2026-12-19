package dev.fugu.minion;

import dev.fugu.api.economy.ItemTradeLogService;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Durable minion sale recording (B-238 design §7.3): every row goes through {@link
 * ItemTradeLogService#recordDurableAsync} (V15 {@code item_trade_log_dedup} idempotent insert)
 * keyed by {@code (opId, entryIndex)}.
 *
 * <p>The result is {@code true} only when the fingerprint-bound row exists after COMMIT. Service
 * absence, validation refusals, SQL failures and fingerprint conflicts all complete {@code false}
 * — never an exception the caller could mistake for success — so the caller keeps the batch in
 * {@code PAID_PENDING_CLEANUP} instead of deleting its journal.
 */
final class MinionTradeLog {
    private final Logger logger;
    private final ItemTradeLogService service;

    MinionTradeLog(JavaPlugin plugin, ItemTradeLogService service) {
        this(plugin.getLogger(), service);
    }

    MinionTradeLog(Logger logger, ItemTradeLogService service) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.service = service;
    }

    CompletableFuture<Boolean> recordDurableAsync(String opId, int entryIndex, SellJournal.Sale sale) {
        if (sale == null) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        return recordDurableAsync(opId, entryIndex, sale.targetId(), sale.quantity(), sale.amountMinor());
    }

    CompletableFuture<Boolean> recordDurableAsync(
            String opId, int entryIndex, String targetId, int quantity, long amountMinor) {
        if (service == null
                || opId == null
                || opId.isBlank()
                || entryIndex < 0
                || targetId == null
                || targetId.isBlank()
                || quantity < 1
                || amountMinor < 0L) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        CompletableFuture<Boolean> future;
        try {
            future =
                    service.recordDurableAsync(
                            opId, entryIndex, targetId,
                            ItemTradeLogService.MINION, ItemTradeLogService.SELL, quantity, amountMinor);
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "minion trade log durable record refused op=" + opId, ex);
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        if (future == null) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        return future.handle(
                (ok, error) -> {
                    if (error != null) {
                        logger.log(
                                Level.WARNING,
                                "minion trade log durable record failed op=" + opId,
                                error);
                        return Boolean.FALSE;
                    }
                    return Boolean.TRUE.equals(ok);
                });
    }
}
