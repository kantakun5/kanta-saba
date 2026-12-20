package dev.fugu.bags;

import dev.fugu.api.economy.ItemHoldingsService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Main-thread bag census. Writes go through {@link ItemHoldingsService#report}, which returns immediately. */
final class BagHoldingsReporter {
    static final long FIRST_DELAY_TICKS = 20L * 60L;
    static final long PERIOD_TICKS = 20L * 60L * 10L;
    private static final String KNOWN_FILE_NAME = "known-bag-holdings.txt";

    private final JavaPlugin plugin;
    private final BagStore store;
    private final BagSnapshot.SequencedFileWriter knownWriter;
    private final Map<String, Map<String, Long>> lastReported = new LinkedHashMap<>();
    private final Set<String> persistedKnownIds = new LinkedHashSet<>();
    private boolean loadFailed;
    private boolean initialSyncDone;
    private long knownSeq;

    BagHoldingsReporter(JavaPlugin plugin, BagStore store) {
        this.plugin = plugin;
        this.store = store;
        Path knownPath = plugin.getDataFolder().toPath().resolve(KNOWN_FILE_NAME);
        this.knownWriter = new BagSnapshot.SequencedFileWriter(knownPath);
        try {
            persistedKnownIds.addAll(BagSnapshot.loadLines(knownPath));
        } catch (IOException ex) {
            loadFailed = true;
            plugin.getLogger().log(Level.WARNING, "Failed to load " + KNOWN_FILE_NAME, ex);
        }
    }

    void start() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, FIRST_DELAY_TICKS, PERIOD_TICKS);
    }

    void tick() {
        try {
            publish();
        } catch (LinkageError ignored) {
            return;
        }
    }

    private void publish() {
        // B-271/LB01: never report holdings (incl. startup-purge zeroes) from a partial load.
        // B-271 §8.2: isWriteBlocked now also covers journal-degraded and write-held states, so
        // holdings are likewise never published from an unconfirmed in-memory state.
        if (store.isWriteBlocked()) {
            return;
        }
        ItemHoldingsService svc = Bukkit.getServicesManager().load(ItemHoldingsService.class);
        if (svc == null) {
            return;
        }
        Set<String> tracked;
        try {
            Set<String> raw = svc.trackedIds();
            if (raw == null || raw.isEmpty()) {
                return;
            }
            tracked = Set.copyOf(raw);
        } catch (RuntimeException ex) {
            return;
        }
        Map<String, Map<String, Long>> current = new LinkedHashMap<>();
        Set<String> emptyExisting = new LinkedHashSet<>();
        Set<String> failedIds = new LinkedHashSet<>();
        int failed = 0;
        RuntimeException firstFailure = null;
        for (BagInstance bag : store.snapshot().values()) {
            if (bag == null || bag.id() == null) {
                continue;
            }
            String bagId = bag.id().toString();
            try {
                Map<String, Long> counts = BagHoldingsCount.count(BagHoldingsSlots.read(bag), tracked);
                if (!counts.isEmpty()) {
                    current.put(bagId, counts);
                } else {
                    emptyExisting.add(bagId);
                }
            } catch (RuntimeException ex) {
                failed++;
                failedIds.add(bagId);
                if (firstFailure == null) {
                    firstFailure = ex;
                }
                Map<String, Long> prior = lastReported.get(bagId);
                if (prior != null && !prior.isEmpty()) {
                    current.put(bagId, prior);
                }
            }
        }
        if (firstFailure != null) {
            plugin.getLogger()
                    .warning("bag holdings left " + failed + " bag(s) unchanged: " + firstFailure.getMessage());
        }
        Set<String> purgeCandidates = BagHoldingsCount.excludeIds(persistedKnownIds, failedIds);
        List<BagHoldingsCount.Report> reports = BagHoldingsCount.diffWithStartupPurge(
                lastReported, current, purgeCandidates, emptyExisting, !initialSyncDone);
        try {
            for (BagHoldingsCount.Report report : reports) {
                svc.report(ItemHoldingsService.BAG, report.bagId(), new LinkedHashMap<>(report.counts()));
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("bag holdings report skipped: " + ex.getMessage());
            return;
        }
        lastReported.clear();
        lastReported.putAll(current);
        Set<String> nextKnown = new LinkedHashSet<>(current.keySet());
        for (String failedId : failedIds) {
            if (persistedKnownIds.contains(failedId)) {
                nextKnown.add(failedId);
            }
        }
        boolean knownChanged = !nextKnown.equals(persistedKnownIds);
        persistedKnownIds.clear();
        persistedKnownIds.addAll(nextKnown);
        initialSyncDone = true;
        loadFailed = false;
        if (knownChanged) {
            saveKnownAsync(Set.copyOf(persistedKnownIds));
        }
    }

    void saveKnownSync() {
        // B-271 §8.2: shutdown reporting respects held/degraded/write-blocked states via
        // isWriteBlocked above and never force-writes on disable.
        if (store.isWriteBlocked() || (loadFailed && !initialSyncDone)) {
            return;
        }
        long seq = ++knownSeq;
        String formatted = BagSnapshot.formatLines(Set.copyOf(persistedKnownIds));
        writeKnown(seq, formatted);
    }

    private void saveKnownAsync(Set<String> snapshot) {
        long seq = ++knownSeq;
        String formatted = BagSnapshot.formatLines(snapshot);
        if (!plugin.isEnabled()) {
            writeKnown(seq, formatted);
            return;
        }
        // Dot改訂 §8.1: the delayed queue re-adjudicates at actual execution time — a hold,
        // load block, or journal degradation that landed after queueing must not let this
        // stale holdings write land either (the sequenced writer only guards ordering).
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            if (!store.isWriteBlocked()) {
                                writeKnown(seq, formatted);
                            }
                        });
    }

    private void writeKnown(long seq, String formatted) {
        try {
            knownWriter.writeIfNewer(seq, () -> formatted);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save " + KNOWN_FILE_NAME, ex);
        }
    }
}
