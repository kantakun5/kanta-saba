package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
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

    private final JavaPlugin plugin;
    private final JobsTaxSettings settings;

    public JobsTaxHubPanelProvider(JavaPlugin plugin, JobsTaxSettings settings) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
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
                    Player player = Bukkit.getPlayer(request.playerId());
                    if (player == null
                            || !player.isOnline()
                            || !player.hasPermission("fugu.tax.use")) {
                        future.complete(JobsTaxPanelBuilder.permissionDeniedView());
                        return;
                    }

                    RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                            Bukkit.getServicesManager()
                                    .getRegistration(JobsDailyIncomeService.class);
                    if (rsp == null) {
                        future.complete(unavailableView());
                        return;
                    }
                    JobsDailyIncomeService income = rsp.getProvider();
                    String playerKey = request.playerId().toString();
                    if (!plugin.isEnabled()) {
                        future.complete(stoppedView());
                        return;
                    }
                    try {
                        Bukkit.getScheduler()
                                .runTaskAsynchronously(
                                        plugin,
                                        () -> {
                                            try {
                                                Instant now = Instant.now();
                                                String day = income.dayKey(now);
                                                JobsDailyIncomeService.Snapshot snap =
                                                        income.get(playerKey, day);
                                                Instant rollover = income.nextRollover(now);
                                                Duration untilReset =
                                                        Duration.between(now, rollover);
                                                future.complete(
                                                        JobsTaxPanelBuilder.buildView(
                                                                settings, snap, untilReset));
                                            } catch (RuntimeException ex) {
                                                plugin.getLogger()
                                                        .warning(
                                                                "tax panel read failed: "
                                                                        + ex.getClass()
                                                                                .getSimpleName());
                                                future.complete(unavailableView());
                                            }
                                        });
                    } catch (RuntimeException ex) {
                        future.complete(stoppedView());
                    }
                });
        return future;
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, Runnable task) {
        if (!plugin.isEnabled()) {
            future.complete(stoppedView());
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView());
        }
    }

    private static HubPanelView unavailableView() {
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

    private static HubPanelView stoppedView() {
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
}
