package dev.fugu.playerux;

import dev.fugu.api.economy.CashTopService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Inline companion panel provider for {@code baltop}. */
public final class BaltopHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_ID = "baltop";
    static final int TOP_LIMIT = 15;

    private static final String TITLE = "所持金ランキング";
    private static final String SUBTITLE = "トップ15（ふぐコイン）";
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        boolean hasAccess(UUID playerId);

        int currencyScale();

        long cacheTtlMs();

        String currencyId();

        CashTopService loadCashTopService();

        String resolvePlayerName(String playerId);

        void warn(String message);
    }

    private final RuntimePort runtime;
    private final MoneyTopCache cache;
    private final Set<String> excludePlayerIds;

    public BaltopHubPanelProvider(
            JavaPlugin plugin, MoneyTopCache cache, Set<String> excludePlayerIds) {
        this(new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")), cache, excludePlayerIds);
    }

    BaltopHubPanelProvider(
            RuntimePort runtime, MoneyTopCache cache, Set<String> excludePlayerIds) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.excludePlayerIds =
                excludePlayerIds == null ? Set.of() : Set.copyOf(excludePlayerIds);
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, () -> inspectOnMain(request, future));
        return future;
    }

    private void inspectOnMain(HubPanelRequest request, CompletableFuture<HubPanelView> future) {
        if (!runtime.hasAccess(request.playerId())) {
            future.complete(permissionDeniedView());
            return;
        }

        int rawScale = runtime.currencyScale();
        int scale = rawScale < 0 ? 2 : rawScale;
        String viewerId = request.playerId().toString();
        boolean excluded = excludePlayerIds.contains(viewerId);
        long ttlMs = runtime.cacheTtlMs();
        List<CashTopService.Row> cached = cache.fresh(System.currentTimeMillis(), ttlMs);
        if (cached != null) {
            future.complete(
                    buildView(
                            request.playerId(),
                            excluded,
                            cached,
                            scale,
                            runtime::resolvePlayerName));
            return;
        }

        CashTopService service = runtime.loadCashTopService();
        if (service == null) {
            future.complete(unavailableView());
            return;
        }

        String currencyId = runtime.currencyId();
        CompletableFuture<List<CashTopService.Row>> listFuture;
        try {
            listFuture = service.list(currencyId, excludePlayerIds);
        } catch (Throwable ex) {
            runtime.warn("baltop panel read failed: " + ex.getClass().getSimpleName());
            future.complete(readFailedView());
            return;
        }
        if (listFuture == null) {
            future.complete(readFailedView());
            return;
        }
        listFuture.whenComplete(
                (rows, error) ->
                        runOnMain(
                                future,
                                () -> {
                                    if (error != null || rows == null) {
                                        Throwable cause = error;
                                        if (cause instanceof CompletionException
                                                && cause.getCause() != null) {
                                            cause = cause.getCause();
                                        }
                                        if (cause != null) {
                                            runtime.warn(
                                                    "baltop panel read failed: "
                                                            + cause.getClass().getSimpleName());
                                        }
                                        future.complete(readFailedView());
                                        return;
                                    }
                                    cache.put(rows, System.currentTimeMillis());
                                    future.complete(
                                            buildView(
                                                    request.playerId(),
                                                    excluded,
                                                    rows,
                                                    scale,
                                                    runtime::resolvePlayerName));
                                }));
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
                                    "baltop panel task failed: " + t.getClass().getSimpleName());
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

    private static HubPanelView unavailableView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "準備中",
                HubPanelView.TONE_WARN,
                "所持金ランキング",
                "状態",
                "利用不可",
                "所持金ランキングサービスがまだ利用できません");
    }

    private static HubPanelView readFailedView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "読取失敗",
                HubPanelView.TONE_DANGER,
                "所持金ランキング",
                "エラー",
                "取得失敗",
                "所持金ランキングを読み取れませんでした");
    }

    static HubPanelView stoppedView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "停止中",
                HubPanelView.TONE_WARN,
                "所持金ランキング",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    static HubPanelView buildView(
            UUID viewerId,
            boolean viewerExcluded,
            List<CashTopService.Row> ordered,
            int scale,
            Function<String, String> nameResolver) {
        List<CashTopService.Row> rows = ordered == null ? List.of() : ordered;
        String viewerKey = viewerId == null ? null : viewerId.toString();

        int viewerRank = -1;
        CashTopService.Row viewerRow = null;
        if (viewerKey != null && !viewerExcluded) {
            for (int i = 0; i < rows.size(); i++) {
                CashTopService.Row row = rows.get(i);
                if (viewerKey.equals(row.playerId())) {
                    viewerRank = i + 1;
                    viewerRow = row;
                    break;
                }
            }
        }

        String rankValue;
        String rankTone;
        String balanceValue;
        String balanceTone;
        if (viewerExcluded) {
            rankValue = "対象外";
            rankTone = HubPanelView.TONE_WARN;
            balanceValue = "—";
            balanceTone = HubPanelView.TONE_INFO;
        } else if (viewerRow != null) {
            rankValue = viewerRank + "位";
            rankTone = viewerRank <= TOP_LIMIT ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
            balanceValue = formatCoins(viewerRow.balanceMinor(), scale);
            balanceTone = HubPanelView.TONE_OK;
        } else {
            rankValue = "未記録";
            rankTone = HubPanelView.TONE_WARN;
            balanceValue = "0 " + MoneyTopTexts.CURRENCY;
            balanceTone = HubPanelView.TONE_INFO;
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("自分の順位", rankValue, rankTone),
                        new HubPanelView.Metric("自分の所持金", balanceValue, balanceTone),
                        new HubPanelView.Metric(
                                "集計対象人数", rows.size() + "人", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rankRows = new ArrayList<>();
        if (rows.isEmpty()) {
            rankRows.add(
                    new HubPanelView.Row(
                            "ランキング", "データなし", MoneyTopTexts.EMPTY, HubPanelView.TONE_INFO));
        } else {
            int limit = Math.min(TOP_LIMIT, rows.size());
            for (int i = 0; i < limit; i++) {
                CashTopService.Row row = rows.get(i);
                boolean isViewer = viewerKey != null && viewerKey.equals(row.playerId());
                String name = resolveName(row.playerId(), nameResolver);
                rankRows.add(
                        new HubPanelView.Row(
                                "#" + (i + 1) + " " + name,
                                formatCoins(row.balanceMinor(), scale),
                                isViewer ? "あなた" : "",
                                isViewer ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
            }
        }

        String statusBadge;
        String statusTone;
        if (viewerExcluded) {
            statusBadge = "ランキング対象外";
            statusTone = HubPanelView.TONE_WARN;
        } else if (viewerRank > 0) {
            statusBadge = "現在 " + viewerRank + "位";
            statusTone = viewerRank <= TOP_LIMIT ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
        } else {
            statusBadge = rows.size() + "人集計";
            statusTone = HubPanelView.TONE_INFO;
        }

        return new HubPanelView(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                statusBadge,
                statusTone,
                metrics,
                List.of(new HubPanelView.Section("所持金ランキング Top 15", List.copyOf(rankRows))),
                List.of(),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.baltop.use",
                "所持金ランキングを閲覧する権限がありません");
    }

    private static String formatCoins(long minor, int scale) {
        return MoneyTopTexts.formatAmount(minor, scale) + " " + MoneyTopTexts.CURRENCY;
    }

    private static String resolveName(String playerId, Function<String, String> nameResolver) {
        if (nameResolver != null) {
            String resolved = nameResolver.apply(playerId);
            if (resolved != null && !resolved.isBlank()) {
                return resolved;
            }
        }
        return playerId == null ? "" : playerId;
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
        public boolean hasAccess(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission("fugu.baltop.use");
        }

        @Override
        public int currencyScale() {
            return plugin.getConfig().getInt("currency-scale", 2);
        }

        @Override
        public long cacheTtlMs() {
            return MoneyTopSettings.cacheSeconds(
                            plugin.getConfig()
                                    .getInt(
                                            "money-top-cache-seconds",
                                            MoneyTopSettings.DEFAULT_CACHE_SECONDS))
                    * 1000L;
        }

        @Override
        public String currencyId() {
            return plugin.getConfig().getString("currency-id", "fugu_coin");
        }

        @Override
        public CashTopService loadCashTopService() {
            return Bukkit.getServicesManager().load(CashTopService.class);
        }

        @Override
        public String resolvePlayerName(String playerId) {
            return MoneyTopCommand.nameOf(playerId);
        }

        @Override
        public void warn(String message) {
            plugin.getLogger().warning(message);
        }
    }
}
