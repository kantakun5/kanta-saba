package dev.fugu.bags;

import dev.fugu.api.economy.ItemHoldingsService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Main-thread bag census. Writes go through {@link ItemHoldingsService#report}, which returns immediately. */
final class BagHoldingsReporter {
    static final long FIRST_DELAY_TICKS = 20L * 60L;
    static final long PERIOD_TICKS = 20L * 60L * 10L;

    private final JavaPlugin plugin;
    private final BagStore store;
    private final Map<String, Map<String, Long>> lastReported = new LinkedHashMap<>();

    BagHoldingsReporter(JavaPlugin plugin, BagStore store) {
        this.plugin = plugin;
        this.store = store;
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
                }
            } catch (RuntimeException ex) {
                failed++;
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
        List<BagHoldingsCount.Report> reports = BagHoldingsCount.diff(lastReported, current);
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
    }
}
