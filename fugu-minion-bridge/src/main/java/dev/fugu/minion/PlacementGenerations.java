package dev.fugu.minion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Durable per-location placement generations (B-302 §3.1.1/R4-A): {@code PreMinionPlaceEvent}
 * (MONITOR) bumps the generation of the target coordinate and the bump is appended to a hash-chained
 * ledger before it is trusted. Generations are monotonic and never reused; a broken ledger fails
 * closed ({@link #ok()} false) so upgrades/XP for unknown generations never start.
 */
final class PlacementGenerations {

    private final ChainedLedger ledger;
    private final Map<String, Long> generations = new ConcurrentHashMap<>();
    private volatile boolean broken;

    PlacementGenerations(Path ledgerFile, String restoreGenerationId) {
        this.ledger = new ChainedLedger(ledgerFile, restoreGenerationId);
    }

    ChainedLedger ledger() {
        return ledger;
    }

    synchronized void load() {
        ChainedLedger.LoadResult loaded = ledger.reload();
        if (!loaded.ok()) {
            broken = true;
            generations.clear();
            return;
        }
        generations.clear();
        for (ChainedLedger.Entry entry : loaded.entries()) {
            String loc = JsonMini.extractString(entry.payloadJson(), "loc");
            Long gen = JsonMini.extractLong(entry.payloadJson(), "gen");
            if (loc != null && gen != null) {
                generations.merge(loc, gen, Math::max);
            }
        }
        broken = false;
    }

    boolean ok() {
        return !broken;
    }

    long current(String locKey) {
        Long gen = generations.get(locKey);
        return gen == null ? 0L : gen;
    }

    /** Durably bumps the generation for {@code locKey}; returns the new generation or -1 when the write failed. */
    synchronized long bump(String locKey) {
        if (broken) {
            return -1L;
        }
        long next = current(locKey) + 1L;
        String payload =
                new JsonMini.Obj()
                        .put("type", "PLACE")
                        .put("loc", locKey)
                        .putLong("gen", next)
                        .putLong("at", System.currentTimeMillis())
                        .build();
        try {
            ledger.append(payload);
        } catch (IOException ex) {
            broken = true;
            return -1L;
        }
        generations.put(locKey, next);
        return next;
    }

    static String locKey(String worldName, int x, int y, int z) {
        return (worldName == null ? "?" : worldName) + "," + x + "," + y + "," + z;
    }
}
