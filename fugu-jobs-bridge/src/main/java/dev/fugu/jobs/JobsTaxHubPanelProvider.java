package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Inline companion panel provider for {@code tax}. Offloads blocking SQLite reads off main thread. */
public final class JobsTaxHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_ID = JobsTaxPanelBuilder.ENTRY_ID;

    private static final String TITLE = JobsTaxPanelBuilder.TITLE;
    private static final String SUBTITLE = JobsTaxPanelBuilder.SUBTITLE;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        void scheduleAsync(Runnable task);

        boolean hasAccess(UUID playerId);

        JobsDailyIncomeService incomeService();

        void warn(String message);
    }

    private final RuntimePort runtime;
    private final JobsTaxSettings settings;
    private final TreasuryService treasuryService;

    public JobsTaxHubPanelProvider(JavaPlugin plugin, JobsTaxSettings settings) {
        this(plugin, settings, null);
    }

    public JobsTaxHubPanelProvider(
            JavaPlugin plugin, JobsTaxSettings settings, TreasuryService treasuryService) {
        this(
                new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")),
                settings,
                treasuryService);
    }

    JobsTaxHubPanelProvider(RuntimePort runtime, JobsTaxSettings settings) {
        this(runtime, settings, null);
    }

    JobsTaxHubPanelProvider(
            RuntimePort runtime, JobsTaxSettings settings, TreasuryService treasuryService) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.treasuryService = treasuryService;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(
                future,
                () -> {
                    if (!runtime.hasAccess(request.playerId())) {
                        future.complete(JobsTaxPanelBuilder.permissionDeniedView());
                        return;
                    }

                    JobsDailyIncomeService income = runtime.incomeService();
                    if (income == null) {
                        future.complete(unavailableView());
                        return;
                    }
                    String playerKey = request.playerId().toString();
                    if (!runtime.isEnabled()) {
                        future.complete(stoppedView());
                        return;
                    }
                    try {
                        runtime.scheduleAsync(
                                () -> {
                                    try {
                                        Instant now = Instant.now();
                                        String day = income.dayKey(now);
                                        JobsDailyIncomeService.Snapshot snap =
                                                income.get(playerKey, day);
                                        Instant rollover = income.nextRollover(now);
                                        Duration untilReset = Duration.between(now, rollover);
                                        java.util.OptionalLong treasuryBal =
                                                treasuryService != null
                                                        ? treasuryService.readBalanceSync()
                                                        : java.util.OptionalLong.empty();
                                        long goalMinor =
                                                treasuryService != null
                                                        ? treasuryService.settings().goalMinor()
                                                        : TreasurySettings.defaults(settings.scale())
                                                                .goalMinor();
                                        java.util.Optional<TreasuryStateStore.ActiveBoost> boost =
                                                treasuryService != null
                                                        ? treasuryService.activeBoost()
                                                        : java.util.Optional.empty();
                                        future.complete(
                                                JobsTaxPanelBuilder.buildView(
                                                        settings,
                                                        snap,
                                                        untilReset,
                                                        treasuryBal,
                                                        goalMinor,
                                                        boost,
                                                        now.toEpochMilli()));
                                    } catch (Throwable ex) {
                                        runtime.warn(
                                                "tax panel read failed: "
                                                        + ex.getClass().getSimpleName());
                                        future.complete(unavailableView());
                                    }
                                });
                    } catch (Throwable ex) {
                        future.complete(stoppedView());
                    }
                });
        return future;
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, Runnable task) {
        try {
            if (!runtime.isEnabled()) {
                future.complete(stoppedView());
                return;
            }
            Runnable guarded =
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable t) {
                            runtime.warn(
                                    "tax panel task failed: " + t.getClass().getSimpleName());
                            future.complete(stoppedView());
                        }
                    };
            if (runtime.isPrimaryThread()) {
                guarded.run();
                return;
            }
            runtime.scheduleSync(guarded);
        } catch (Throwable t) {
            future.complete(stoppedView());
        }
    }

    static HubPanelView unavailableView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "読取不可",
                HubPanelView.TONE_WARN,
                "職業税情報",
                "状態",
                "利用不可",
                JobsTaxMessages.unavailable());
    }

    static HubPanelView stoppedView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "停止中",
                HubPanelView.TONE_WARN,
                "職業税情報",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;

        private BukkitRuntimePort(JavaPlugin plugin) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
        }

        @Override
        public boolean isEnabled() {
            return plugin.isEnabled();
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public void scheduleSync(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public void scheduleAsync(Runnable task) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public boolean hasAccess(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission("fugu.tax.use");
        }

        @Override
        public JobsDailyIncomeService incomeService() {
            if (Bukkit.getServer() == null) {
                return null;
            }
            RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                    Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
            return rsp == null ? null : rsp.getProvider();
        }

        @Override
        public void warn(String message) {
            plugin.getLogger().warning(message);
        }
    }
}
