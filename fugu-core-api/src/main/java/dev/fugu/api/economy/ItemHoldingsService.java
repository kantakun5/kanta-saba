package dev.fugu.api.economy;

import java.util.Map;
import java.util.Set;

/** Latest item counts per holder, kept inside Core. Aggregates expose totals only. */
public interface ItemHoldingsService {
    String PLAYER = "player";
    String BAG = "bag";
    String CONTAINER = "container";

    /** Oracle catalog ids. Counters ignore every other item. */
    Set<String> trackedIds();

    /**
     * Replace everything this holder had with {@code counts} (targetId to quantity). An empty map
     * means the holder has none. Returns immediately. A rejected or failed write is logged and does
     * not throw.
     */
    void report(String kind, String key, Map<String, Long> counts);
}
