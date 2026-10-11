package dev.fugu.playerux;

import dev.fugu.api.economy.CashTopService;
import java.util.List;

/** Process-local copy of the last cash ranking. Fresh while age is strictly under the ttl. */
final class MoneyTopCache {
    record Entry(List<CashTopService.Row> rows, long storedAtMs) {}

    private volatile Entry entry;

    List<CashTopService.Row> fresh(long nowMs, long ttlMs) {
        Entry current = entry;
        if (current == null || ttlMs <= 0L || nowMs - current.storedAtMs >= ttlMs) {
            return null;
        }
        return current.rows;
    }

    void put(List<CashTopService.Row> rows, long nowMs) {
        entry = new Entry(rows == null ? List.of() : List.copyOf(rows), nowMs);
    }
}
