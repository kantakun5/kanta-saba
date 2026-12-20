package dev.fugu.bags;

import dev.fugu.core.api.BagCurseSpi;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguBagsPlugin extends JavaPlugin {
    private BagStore store;
    private BagService service;
    private BagHoldingsReporter holdingsReporter;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        // B-271 Dot改訂 §8.1 startup gate: the store is constructed first — canonical +
        // operation-journal reconciliation and any unresolved-op hold are applied inside the
        // BagStore constructor — and only then are services, listeners, the command, and the
        // periodic holdings task registered below. No dependent listener, periodic task, old
        // queue, or user operation can start before the gate has been applied.
        store = new BagStore(this);
        BagGui gui = new BagGui(store);
        service = new BagService(store, gui);
        getServer()
                .getServicesManager()
                .register(BagQueryService.class, service, this, ServicePriority.Normal);
        getServer()
                .getServicesManager()
                .register(BagCurseSpi.class, service, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new BagGuiListener(service), this);
        getServer().getPluginManager().registerEvents(new BagInteractListener(service), this);
        getServer().getPluginManager().registerEvents(new BagProtectListener(service), this);
        getServer().getPluginManager().registerEvents(new BagPickupListener(service), this);
        if (getCommand("bag") != null) {
            BagCommand cmd = new BagCommand(service);
            getCommand("bag").setExecutor(cmd);
            getCommand("bag").setTabCompleter(cmd);
        }
        try {
            holdingsReporter = new BagHoldingsReporter(this, store);
            holdingsReporter.start();
        } catch (LinkageError ignored) {
        }
        getLogger()
                .info(
                        "FuguBags enabled (D-036) rarities="
                                + BagRarity.values().length
                                + " stored="
                                + store.snapshot().size());
    }

    @Override
    public void onDisable() {
        getServer().getScheduler().cancelTasks(this);
        if (service != null) {
            getServer().getServicesManager().unregister(BagQueryService.class, service);
            getServer().getServicesManager().unregister(BagCurseSpi.class, service);
        }
        if (holdingsReporter != null) {
            holdingsReporter.saveKnownSync();
        }
        if (store != null) {
            // B-271 §8.2: shutdown save respects load-blocked, journal-degraded, and write-held
            // states — it never force-saves over an unconfirmed ledger. A refused/failed final
            // save is logged with fixed text only (no ids, names, paths, or item data).
            if (store.isWriteBlocked()) {
                getLogger()
                        .warning(
                                "Skipping final bags.yml save at shutdown: ledger not writable"
                                        + " (load blocked, operation journal degraded, or write held)");
            } else if (!store.saveSyncForOperation()) {
                getLogger()
                        .warning(
                                "Final bags.yml save failed at shutdown; ledger held for manual"
                                        + " reconciliation");
            }
        }
    }

    public BagService bags() {
        return service;
    }
}
