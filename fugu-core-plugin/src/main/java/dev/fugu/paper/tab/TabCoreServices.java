package dev.fugu.paper.tab;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabDirectory;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.player.PlayerDirectoryCore;
import dev.fugu.paper.companion.CoordinateShareBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Wires Core's TAB pieces (B-134-A): the main-thread snapshot, the provider registry, the cash /
 * coordinate providers, the privacy store and the offline directory service.
 *
 * <p>Providers register with {@code Bukkit Services} as {@link TabDataSource}. Other modules plug in
 * the same way; this class never imports them. The {@link TabDirectory} service is the read-only
 * offline index used by TAB search and by B-136.
 */
public final class TabCoreServices {
    private final JavaPlugin plugin;
    private final TabPreferences preferences;
    private final TabSnapshotService snapshots;
    private final TabProviderRegistry providers;
    private final TabCashCache cashCache;
    private final ExecutorService cashExecutor;
    private final TabCashSource cashSource;
    private final TabCoordinatesSource coordinatesSource;
    private final TabCoopSource coopSource;
    private final TabAggregationService aggregation;
    private final TabDirectory directory;
    private final PlayerDirectoryCore directoryWriter;
    // PlaceholderAPI expansion handle, created lazily by ExpansionHolder only when PAPI is
    // present. Typed as Object so this class never forces FuguTabExpansion (and its PAPI
    // superclass) to load on a server without PlaceholderAPI.
    private Object expansion;
    private final VanishVisibilityService vanishVisibility;
    private final List<TabDataSource> registeredSources = new ArrayList<>();
    private volatile boolean active = true;
    private boolean expansionRegistered;
    private boolean directoryRegistered;

    private TabCoreServices(
            JavaPlugin plugin,
            TabPreferences preferences,
            TabSnapshotService snapshots,
            TabProviderRegistry providers,
            TabCashCache cashCache,
            ExecutorService cashExecutor,
            TabCashSource cashSource,
            TabCoordinatesSource coordinatesSource,
            TabCoopSource coopSource,
            TabAggregationService aggregation,
            TabDirectory directory,
            PlayerDirectoryCore directoryWriter,
            VanishVisibilityService vanishVisibility) {
        this.plugin = plugin;
        this.preferences = preferences;
        this.snapshots = snapshots;
        this.providers = providers;
        this.cashCache = cashCache;
        this.cashExecutor = cashExecutor;
        this.cashSource = cashSource;
        this.coordinatesSource = coordinatesSource;
        this.coopSource = coopSource;
        this.aggregation = aggregation;
        this.directory = directory;
        this.directoryWriter = directoryWriter;
        this.vanishVisibility = vanishVisibility;
    }

    /**
     * The only place that touches {@code FuguTabExpansion}. This nested class is loaded only when
     * {@link #registerExpansion()} has already confirmed PlaceholderAPI is present, so a missing
     * PAPI can never surface as a {@code NoClassDefFoundError} during install.
     */
    private static final class ExpansionHolder {
        private ExpansionHolder() {}

        static Object create(TabAggregationService aggregation, TabSnapshotView snapshots) {
            return new FuguTabExpansion(aggregation, snapshots);
        }

        static boolean register(Object expansion) {
            return ((FuguTabExpansion) expansion).register();
        }

        static void unregister(Object expansion) {
            ((FuguTabExpansion) expansion).unregister();
        }
    }

    /**
     * Builds and starts Core TAB services. Call on the main thread while enabling, after the
     * coordinate bridge exists and the currency service is registered.
     */
    public static TabCoreServices install(
            JavaPlugin plugin,
            FuguCore core,
            CoordinateShareBridge coordinates,
            CurrencyService currency,
            ControlContext controlContext,
            CurrencyId currencyId,
            int currencyScale) {
        TabPreferences preferences =
                new TabPreferences(plugin.getDataFolder().toPath(), plugin.getLogger());

        long ttlMs = Math.max(1L, plugin.getConfig().getLong("tab-snapshot-ttl-ms", 5_000L));
        long intervalTicks =
                Math.max(1L, plugin.getConfig().getLong("tab-snapshot-interval-ticks", 20L));
        List<String> visibleWorlds = plugin.getConfig().getStringList("coords-visible-worlds");
        TabSnapshotService snapshots =
                new TabSnapshotService(
                        plugin, coordinates, visibleWorlds, intervalTicks, ttlMs);
        // World names are resolved on the main thread before anyone can read the snapshot.
        snapshots.validateWorlds();

        long cashCacheMs = Math.max(1_000L, plugin.getConfig().getLong("tab-cash-cache-ms", 5_000L));
        // A dedicated single thread: cash reads must not share the common ForkJoinPool with other
        // plugins' async work, where a blocked task could starve every TAB cash refresh (R7).
        ExecutorService cashExecutor =
                Executors.newSingleThreadExecutor(
                        runnable -> {
                            Thread thread = new Thread(runnable, "fugu-tab-cash");
                            thread.setDaemon(true);
                            return thread;
                        });
        TabCashCache cashCache =
                new TabCashCache(
                        (UUID id) -> readBalance(currency, controlContext, currencyId, id),
                        cashCacheMs,
                        Math.max(1_000L, cashCacheMs),
                        System::currentTimeMillis,
                        cashExecutor);

        PlayerDirectoryCore directoryWriter = core.playerDirectory();
        TabProviderRegistry providers =
                new TabProviderRegistry(
                        () ->
                                Bukkit.getServicesManager()
                                        .getRegistrations(TabDataSource.class)
                                        .stream()
                                        .map(
                                                registration ->
                                                        (TabDataSource)
                                                                registration.getProvider())
                                        .toList());

        TabCashSource cashSource =
                new TabCashSource(snapshots, preferences, cashCache);
        TabCoordinatesSource coordinatesSource =
                new TabCoordinatesSource(snapshots, ttlMs);
        TabCoopSource coopSource = new TabCoopSource(snapshots, ttlMs);
        TabAggregationService aggregation =
                new TabAggregationService(
                        providers,
                        snapshots,
                        directoryWriter,
                        currencyScale,
                        TabCoreServices::canSeeVanished);
        boolean hideVanished = plugin.getConfig().getBoolean("tab-hide-vanished", true);
        long hideIntervalTicks =
                Math.max(
                        1L,
                        plugin.getConfig().getLong("tab-hide-vanished-interval-ticks", intervalTicks));
        VanishVisibilityService vanishVisibility =
                new VanishVisibilityService(plugin, hideVanished, hideIntervalTicks);

        TabCoreServices services =
                new TabCoreServices(
                        plugin,
                        preferences,
                        snapshots,
                        providers,
                        cashCache,
                        cashExecutor,
                        cashSource,
                        coordinatesSource,
                        coopSource,
                        aggregation,
                        directoryWriter,
                        directoryWriter,
                        vanishVisibility);

        try {
            services.register(cashSource);
            services.register(coordinatesSource);
            services.register(coopSource);
            services.registerDirectory(directoryWriter);
            // Publish the provider list before the first placeholder evaluation can run.
            providers.refresh();
            installCommitInvalidation(services, currency, plugin, cashCache);
            snapshots.start(providers::refresh);
            vanishVisibility.start();
        } catch (RuntimeException | LinkageError ex) {
            // One rollback for the whole wiring: no half-registered sources, tasks or executor.
            try {
                services.stop();
            } catch (RuntimeException | LinkageError stopEx) {
                plugin.getLogger().log(Level.WARNING, "TAB Core services rollback failed", stopEx);
            }
            throw ex;
        }
        plugin.getLogger()
                .info(
                        "TAB Core services registered providers="
                                + providers.size()
                                + " cashPublicByDefault=true"
                                + " hideVanished="
                                + hideVanished);
        return services;
    }

    private static void installCommitInvalidation(
            TabCoreServices services,
            CurrencyService currency,
            JavaPlugin plugin,
            TabCashCache cashCache) {
        if (!(currency instanceof CurrencyCore currencyCore)) {
            return;
        }
        currencyCore.addCommitListener(
                playerId -> {
                    if (!services.active) {
                        return;
                    }
                    UUID id;
                    try {
                        id = UUID.fromString(playerId.value());
                    } catch (IllegalArgumentException ex) {
                        return;
                    }
                    try {
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            if (services.active) {
                                                // Keep the previous amount visible while the new
                                                // balance is read (no UNKNOWN blip after a pay).
                                                cashCache.refresh(id);
                                            }
                                        });
                    } catch (RuntimeException | LinkageError ex) {
                        plugin.getLogger()
                                .log(Level.FINE, "TAB cash invalidate skipped", ex);
                    }
                });
    }

    private static OptionalLong readBalance(
            CurrencyService currency,
            ControlContext controlContext,
            CurrencyId currencyId,
            UUID playerId) {
        try {
            CurrencyService.BalanceResult result =
                    currency.getBalance(
                            new CurrencyService.BalanceRequest(
                                    new PlayerId(playerId.toString()), currencyId, controlContext));
            if (result == null || result.balance().isEmpty()) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(result.balance().orElseThrow().amountMinor());
        } catch (RuntimeException | LinkageError ex) {
            return OptionalLong.empty();
        }
    }

    private void register(TabDataSource source) {
        Bukkit.getServicesManager()
                .register(TabDataSource.class, source, plugin, ServicePriority.Normal);
        registeredSources.add(source);
    }

    private void registerDirectory(PlayerDirectoryCore directory) {
        Bukkit.getServicesManager()
                .register(TabDirectory.class, directory, plugin, ServicePriority.Normal);
        directoryRegistered = true;
    }

    /**
     * Registers {@code fugutab} with PlaceholderAPI when it is installed. The expansion class is
     * only touched after PAPI presence is confirmed here, so calling this on a PAPI-less server
     * is a safe no-op returning {@code false}.
     */
    public boolean registerExpansion() {
        if (!active || expansionRegistered) {
            return false;
        }
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) {
            return false;
        }
        Object created = ExpansionHolder.create(aggregation, snapshots);
        boolean registered = ExpansionHolder.register(created);
        if (registered) {
            expansion = created;
            expansionRegistered = true;
        }
        return registered;
    }

    public void stop() {
        active = false;
        // Restore our own hides first: Bukkit keeps per-plugin hide state when a plugin disables.
        stopQuietly("vanish visibility", vanishVisibility::stop);
        if (expansionRegistered && expansion != null) {
            Object handle = expansion;
            expansion = null;
            expansionRegistered = false;
            stopQuietly("PlaceholderAPI expansion", () -> ExpansionHolder.unregister(handle));
        }
        for (TabDataSource source : registeredSources) {
            TabDataSource registered = source;
            stopQuietly(
                    "provider unregister",
                    () -> Bukkit.getServicesManager().unregister(TabDataSource.class, registered));
        }
        registeredSources.clear();
        if (directoryRegistered) {
            directoryRegistered = false;
            stopQuietly(
                    "directory unregister",
                    () -> Bukkit.getServicesManager().unregister(TabDirectory.class, directory));
        }
        stopQuietly("snapshot service", snapshots::stop);
        stopQuietly("cash cache", cashCache::clear);
        stopQuietly("cash executor", cashExecutor::shutdownNow);
    }

    /** Best-effort stop step: one failing subsystem must not strand the remaining teardown. */
    private void stopQuietly(String what, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(Level.WARNING, "TAB Core services stop step failed: " + what, ex);
        }
    }

    public boolean active() {
        return active;
    }

    public TabPreferences preferences() {
        return preferences;
    }

    public TabSnapshotService snapshots() {
        return snapshots;
    }

    public TabProviderRegistry providers() {
        return providers;
    }

    public TabCashCache cashCache() {
        return cashCache;
    }

    public TabCashSource cashSource() {
        return cashSource;
    }

    public TabCoordinatesSource coordinatesSource() {
        return coordinatesSource;
    }

    public TabCoopSource coopSource() {
        return coopSource;
    }

    public TabAggregationService aggregation() {
        return aggregation;
    }

    public TabDirectory directory() {
        return directory;
    }

    public PlayerDirectoryCore directoryWriter() {
        return directoryWriter;
    }

    public VanishVisibilityService vanishVisibility() {
        return vanishVisibility;
    }

    private static boolean canSeeVanished(UUID viewerId) {
        if (viewerId == null) {
            return false;
        }
        try {
            Player viewer = Bukkit.getPlayer(viewerId);
            return viewer != null
                    && viewer.isOnline()
                    && viewer.hasPermission(VanishVisibilityService.SEE_VANISHED_PERMISSION);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }
}
