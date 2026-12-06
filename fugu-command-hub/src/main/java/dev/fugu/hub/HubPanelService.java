package dev.fugu.hub;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Routes Companion inline-panel {@code INSPECT} and {@code PANEL_ACTION} requests to built-in
 * panels ({@code fugu_balance}, {@code bukka}, {@code bottle_exp}) or dynamically registered {@link
 * HubPanelProvider} services.
 */
public final class HubPanelService {
    static final String BALANCE_ENTRY_ID = "fugu_balance";
    static final String BUKKA_ENTRY_ID = "bukka";
    static final String BOTTLE_EXP_ENTRY_ID = "bottle_exp";
    static final String BOTTLE_EXP_PERMISSION = "bottledexp.command.get";
    static final String MATOME_ENTRY_ID = "matome";
    static final long PROVIDER_TIMEOUT_SECONDS = 10L;
    static final long MATOME_ACTION_TIMEOUT_SECONDS = 130L;

    private final JavaPlugin plugin;
    private final int scale;
    private final String currencyId;
    private final Executor asyncExecutor;
    private final Supplier<Collection<HubPanelProvider>> providerSupplier;
    enum AccessState {
        ALLOWED,
        OFFLINE,
        DENIED
    }

    @FunctionalInterface
    interface BuiltinAccess {
        AccessState check(UUID playerId, String entryId);
    }

    record BottleExpState(
            boolean pluginEnabled,
            boolean online,
            boolean raidWorld,
            boolean permitted,
            int level,
            int totalExp,
            int emptyBottles) {}

    interface BottleExpRuntime {
        BottleExpState read(UUID playerId);

        boolean runCommand(UUID playerId, String command);
    }

    private final Supplier<CurrencyService> currencySupplier;
    private final Supplier<ControlPlaneService> controlSupplier;
    private final BuiltinAccess builtinAccess;
    private final BottleExpRuntime bottleExpRuntime;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final PriceBasketHistoryStore historyStore;

    public HubPanelService(JavaPlugin plugin) {
        this(plugin, null);
    }

    public HubPanelService(JavaPlugin plugin, PriceBasketHistoryStore historyStore) {
        this.plugin = plugin;
        this.historyStore = historyStore;
        this.scale =
                plugin == null
                        ? 2
                        : Math.max(0, Math.min(6, plugin.getConfig().getInt("currency-scale", 2)));
        String configured =
                plugin == null ? "fugu_coin" : plugin.getConfig().getString("currency-id", "fugu_coin");
        this.currencyId = (configured == null || configured.isBlank()) ? "fugu_coin" : configured;
        this.asyncExecutor = null;
        this.providerSupplier = HubPanelService::bukkitProviders;
        this.currencySupplier = () -> loadBukkitService(CurrencyService.class);
        this.controlSupplier = () -> loadBukkitService(ControlPlaneService.class);
        this.builtinAccess = HubPanelService::bukkitBuiltinAccess;
        this.bottleExpRuntime = bukkitBottleExpRuntime();
    }

    HubPanelService(
            int scale,
            String currencyId,
            Executor asyncExecutor,
            Supplier<Collection<HubPanelProvider>> providerSupplier,
            Supplier<CurrencyService> currencySupplier,
            Supplier<ControlPlaneService> controlSupplier) {
        this(
                scale,
                currencyId,
                asyncExecutor,
                providerSupplier,
                currencySupplier,
                controlSupplier,
                HubPanelService::bukkitBuiltinAccess,
                bukkitBottleExpRuntime());
    }

    HubPanelService(
            int scale,
            String currencyId,
            Executor asyncExecutor,
            Supplier<Collection<HubPanelProvider>> providerSupplier,
            Supplier<CurrencyService> currencySupplier,
            Supplier<ControlPlaneService> controlSupplier,
            BuiltinAccess builtinAccess) {
        this(
                scale,
                currencyId,
                asyncExecutor,
                providerSupplier,
                currencySupplier,
                controlSupplier,
                builtinAccess,
                bukkitBottleExpRuntime());
    }

    HubPanelService(
            int scale,
            String currencyId,
            Executor asyncExecutor,
            Supplier<Collection<HubPanelProvider>> providerSupplier,
            Supplier<CurrencyService> currencySupplier,
            Supplier<ControlPlaneService> controlSupplier,
            BuiltinAccess builtinAccess,
            BottleExpRuntime bottleExpRuntime) {
        this.plugin = null;
        this.historyStore = null;
        this.scale = Math.max(0, Math.min(6, scale));
        this.currencyId = (currencyId == null || currencyId.isBlank()) ? "fugu_coin" : currencyId;
        this.asyncExecutor = asyncExecutor;
        this.providerSupplier = providerSupplier == null ? List::of : providerSupplier;
        this.currencySupplier = currencySupplier == null ? () -> null : currencySupplier;
        this.controlSupplier = controlSupplier == null ? () -> null : controlSupplier;
        this.builtinAccess =
                builtinAccess == null ? HubPanelService::bukkitBuiltinAccess : builtinAccess;
        this.bottleExpRuntime =
                bottleExpRuntime == null ? bukkitBottleExpRuntime() : bottleExpRuntime;
    }

    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        return dispatch(request, false);
    }

    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        return dispatch(request, true);
    }

    public void shutdown() {
        closed.set(true);
    }

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean action) {
        if (request == null || request.entryId().isBlank()) {
            return CompletableFuture.completedFuture(
                    missingProviderView("", "パネル", "対象が見つかりませんでした"));
        }
        String entryId = request.entryId();
        Optional<HubCatalog.Entry> catalogEntry = HubCatalog.byId(entryId);
        String title = catalogEntry.map(HubCatalog.Entry::title).orElse(entryId);
        String subtitle = catalogEntry.map(HubCatalog.Entry::summary).orElse("");

        if (closed.get()) {
            return CompletableFuture.completedFuture(
                    missingProviderView(entryId, title, subtitle));
        }

        if (BALANCE_ENTRY_ID.equals(entryId)) {
            return inspectBalance(request);
        }
        if (BUKKA_ENTRY_ID.equals(entryId)) {
            return inspectBukka(request);
        }
        if (BOTTLE_EXP_ENTRY_ID.equals(entryId)) {
            return handleBottleExp(request, action);
        }

        HubPanelProvider provider = findProvider(entryId);
        if (provider == null) {
            return CompletableFuture.completedFuture(
                    missingProviderView(entryId, title, subtitle));
        }
        try {
            CompletableFuture<HubPanelView> raw =
                    action ? provider.act(request) : provider.inspect(request);
            if (raw == null) {
                return CompletableFuture.completedFuture(
                        errorView(entryId, title, subtitle, null));
            }
            long timeoutSeconds = timeoutSecondsFor(entryId, request);
            return raw.orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                    .thenApply(view -> view != null ? view : errorView(entryId, title, subtitle, null))
                    .exceptionally(ex -> errorView(entryId, title, subtitle, ex));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(errorView(entryId, title, subtitle, ex));
        }
    }

    static long timeoutSecondsFor(String entryId, HubPanelRequest request) {
        if (MATOME_ENTRY_ID.equals(entryId) && request != null && request.hasAction()) {
            return MATOME_ACTION_TIMEOUT_SECONDS;
        }
        return PROVIDER_TIMEOUT_SECONDS;
    }

    private CompletableFuture<HubPanelView> inspectBalance(HubPanelRequest request) {
        AccessState access = builtinAccess.check(request.playerId(), BALANCE_ENTRY_ID);
        if (access == AccessState.OFFLINE) {
            return CompletableFuture.completedFuture(
                    offlineView(BALANCE_ENTRY_ID, "残高", "所持コイン・保留中の取引"));
        }
        if (access == AccessState.DENIED) {
            return CompletableFuture.completedFuture(
                    HubPanelView.message(
                            BALANCE_ENTRY_ID,
                            "残高",
                            "所持コイン・保留中の取引",
                            "権限なし",
                            HubPanelView.TONE_DANGER,
                            "アクセス権限",
                            "権限不足",
                            "fugu.balance が必要です",
                            "権限がないため残高を表示できません"));
        }
        UUID playerId = request.playerId();
        return supplyAsync(() -> fetchBalanceView(playerId))
                .orTimeout(PROVIDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(ex -> errorView(BALANCE_ENTRY_ID, "残高", "所持コイン・保留中の取引", ex));
    }

    private HubPanelView fetchBalanceView(UUID playerId) {
        CurrencyService currency = currencySupplier.get();
        ControlPlaneService control = controlSupplier.get();
        if (currency == null || control == null) {
            return HubPanelView.message(
                    BALANCE_ENTRY_ID,
                    "残高",
                    "所持コインと保留中の取引",
                    "準備中/停止中",
                    HubPanelView.TONE_WARN,
                    "経済サービス",
                    "通貨サービス未稼働",
                    "取得できません",
                    "FuguCore が有効になるまでお待ちください");
        }
        ControlPlaneService.StatusResult status = control.status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext() == null
                || status.adoptedContext().isEmpty()) {
            String stateLabel = status == null ? "UNKNOWN" : String.valueOf(status.localState());
            return HubPanelView.message(
                    BALANCE_ENTRY_ID,
                    "残高",
                    "所持コインと保留中の取引",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "経済状態",
                    "経済サービス停止中",
                    stateLabel,
                    "コントロールプレーンが有効になると表示できます");
        }
        ControlContext context = status.adoptedContext().get();
        PlayerId pid = new PlayerId(playerId.toString());
        CurrencyId cid = new CurrencyId(currencyId);
        CurrencyService.BalanceResult balanceResult =
                currency.getBalance(new CurrencyService.BalanceRequest(pid, cid, context));
        if (balanceResult == null
                || balanceResult.errorCode() != FuguErrorCode.OK
                || balanceResult.balance() == null
                || balanceResult.balance().isEmpty()) {
            String code =
                    balanceResult == null ? "NULL" : String.valueOf(balanceResult.errorCode());
            return HubPanelView.message(
                    BALANCE_ENTRY_ID,
                    "残高",
                    "所持コインと保留中の取引",
                    "取得エラー",
                    HubPanelView.TONE_DANGER,
                    "残高取得エラー",
                    "残高を読み込めませんでした",
                    code,
                    "少し待ってから再読み込みしてください");
        }
        long availableMinor = balanceResult.balance().get().amountMinor();
        List<CurrencyService.OpenHold> openHolds = List.of();
        boolean holdsUnavailable = false;
        try {
            List<CurrencyService.OpenHold> fetched = currency.listOpenHolds(pid, context);
            if (fetched != null) {
                openHolds = fetched;
            }
        } catch (RuntimeException ex) {
            holdsUnavailable = true;
        }
        return buildBalanceView(availableMinor, openHolds, scale, currencyId, holdsUnavailable);
    }

    static HubPanelView buildBalanceView(
            long availableMinor,
            List<CurrencyService.OpenHold> openHolds,
            int scale,
            String currencyId,
            boolean holdsUnavailable) {
        List<CurrencyService.OpenHold> holds = openHolds == null ? List.of() : openHolds;
        long heldMinor = 0L;
        for (CurrencyService.OpenHold hold : holds) {
            if (hold != null && hold.amount() != null) {
                if (currencyId == null
                        || hold.amount().currencyId() == null
                        || currencyId.equals(hold.amount().currencyId().value())) {
                    heldMinor = saturatingAdd(heldMinor, Math.max(0L, hold.amount().amountMinor()));
                }
            }
        }
        long totalMinor = saturatingAdd(availableMinor, heldMinor);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "所持金",
                                HubDashboardService.formatMinor(totalMinor, scale) + " コイン",
                                HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "利用可能残高",
                                HubDashboardService.formatMinor(availableMinor, scale) + " コイン",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "保留額",
                                HubDashboardService.formatMinor(heldMinor, scale) + " コイン",
                                heldMinor > 0L ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "保留件数",
                                holds.size() + "件",
                                holds.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_WARN));

        List<HubPanelView.Row> holdRows = new ArrayList<>();
        if (holdsUnavailable) {
            holdRows.add(
                    new HubPanelView.Row(
                            "保留情報を取得できません",
                            "-",
                            "通貨サービスが保留一覧に対応していません",
                            HubPanelView.TONE_WARN));
        } else if (holds.isEmpty()) {
            holdRows.add(
                    new HubPanelView.Row(
                            "保留中の取引はありません",
                            "0件",
                            "オークション入札やエスクロー取引があると表示されます",
                            HubPanelView.TONE_INFO));
        } else {
            int limit = Math.min(holds.size(), HubPanelView.MAX_ROWS_PER_SECTION);
            for (int i = 0; i < limit; i++) {
                CurrencyService.OpenHold hold = holds.get(i);
                if (hold == null) {
                    continue;
                }
                String reason =
                        (hold.reason() == null || hold.reason().isBlank())
                                ? "エスクロー保留"
                                : hold.reason().trim();
                String amountText =
                        hold.amount() == null
                                ? "-"
                                : HubDashboardService.formatMinor(hold.amount().amountMinor(), scale)
                                        + " コイン";
                String opShort = shortId(hold.operationId() == null ? "" : hold.operationId().value());
                String sellerShort = shortId(hold.sellerId() == null ? "" : hold.sellerId().value());
                String subtext =
                        "状態: 保留中 (HELD) / 相手: " + sellerShort + " / ID: " + opShort;
                holdRows.add(
                        new HubPanelView.Row(
                                reason, amountText, subtext, HubPanelView.TONE_WARN));
            }
        }

        String badge = holds.isEmpty() ? "正常" : "保留あり (" + holds.size() + "件)";
        String badgeTone = holds.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
        String notice =
                holds.size() > HubPanelView.MAX_ROWS_PER_SECTION
                        ? "保留は先頭 " + HubPanelView.MAX_ROWS_PER_SECTION + " 件を表示しています"
                        : "";
        return new HubPanelView(
                BALANCE_ENTRY_ID,
                "残高",
                "所持コインと保留中の取引",
                badge,
                badgeTone,
                metrics,
                List.of(new HubPanelView.Section("保留中の取引", holdRows)),
                List.of(),
                notice,
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> inspectBukka(HubPanelRequest request) {
        AccessState access = builtinAccess.check(request.playerId(), BUKKA_ENTRY_ID);
        if (access == AccessState.OFFLINE) {
            return CompletableFuture.completedFuture(
                    offlineView(BUKKA_ENTRY_ID, "物価かご", "5品目の物価と時給目安"));
        }
        if (access == AccessState.DENIED) {
            return CompletableFuture.completedFuture(
                    HubPanelView.message(
                            BUKKA_ENTRY_ID,
                            "物価かご",
                            "5品目の物価と時給目安",
                            "権限なし",
                            HubPanelView.TONE_DANGER,
                            "アクセス権限",
                            "権限不足",
                            PriceBasketCommand.PERMISSION + " が必要です",
                            PriceBasketTexts.noPermission()));
        }
        // Read plugin config and ServicesManager quotes on the main thread before async.
        final PriceBasketSettings settings =
                plugin != null
                        ? PriceBasketCommand.loadSettings(plugin).settings()
                        : PriceBasketSettings.defaults();
        final PriceBasketOracle.Quotes quotes = PriceBasketCommand.quotes();
        final PriceBasketHistoryStore store = historyStore;

        return supplyAsync(
                        () -> {
                            PriceBasketReport.StructuredReport report =
                                    PriceBasketCommand.captureStructured(
                                            settings, quotes, store, Instant.now());
                            return buildBukkaView(report);
                        })
                .orTimeout(PROVIDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(ex -> errorView(BUKKA_ENTRY_ID, "物価かご", "5品目の物価と時給目安", ex));
    }

    static HubPanelView buildBukkaView(PriceBasketReport.StructuredReport report) {
        if (report == null) {
            return errorView(BUKKA_ENTRY_ID, "物価かご", "5品目の物価と時給目安", null);
        }
        int s = report.scale();
        String indexValue =
                report.totalMinor() == null
                        ? "計算不可"
                        : PriceBasketTexts.coins(report.totalMinor(), s) + " コイン";
        String yesterdayValue =
                report.yesterdayTotalDeltaMinor() == null
                        ? "記録待ち"
                        : PriceBasketTexts.signed(report.yesterdayTotalDeltaMinor(), s);
        String yesterdayTone =
                report.yesterdayTotalDeltaMinor() == null
                        ? HubPanelView.TONE_INFO
                        : deltaTone(report.yesterdayTotalDeltaMinor());
        String weekValue =
                report.weekTotalDeltaMinor() == null
                        ? "記録待ち"
                        : PriceBasketTexts.signed(report.weekTotalDeltaMinor(), s);
        String weekTone =
                report.weekTotalDeltaMinor() == null
                        ? HubPanelView.TONE_INFO
                        : deltaTone(report.weekTotalDeltaMinor());
        String baseDay = report.businessDay() == null ? "-" : report.businessDay().toString();

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "物価指数",
                                indexValue,
                                report.totalMinor() == null
                                        ? HubPanelView.TONE_WARN
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric("前日比", yesterdayValue, yesterdayTone),
                        new HubPanelView.Metric("基準日", baseDay, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("先週比", weekValue, weekTone));

        List<HubPanelView.Row> itemRows = new ArrayList<>();
        if (report.items() != null) {
            for (PriceBasketReport.ItemEntry item : report.items()) {
                if (itemRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                String label =
                        item.qty() == 1 ? item.label() : item.label() + " ×" + item.qty();
                if (item.unreadable()) {
                    itemRows.add(
                            new HubPanelView.Row(
                                    label,
                                    "読取不可",
                                    "価格を計算できませんでした",
                                    HubPanelView.TONE_DANGER));
                    continue;
                }
                String value = PriceBasketTexts.coins(item.lineMinor(), s) + " コイン";
                String subtext;
                String tone;
                if (item.fallback()) {
                    subtext = "初期値（相場未登録）";
                    tone = HubPanelView.TONE_WARN;
                } else {
                    String clause =
                            PriceBasketTexts.changeClause(
                                    item.yesterdayDeltaMinor(), item.weekDeltaMinor(), s);
                    subtext = clause.isEmpty() ? "前日・先週の履歴なし" : clause;
                    tone =
                            item.yesterdayDeltaMinor() == null
                                    ? HubPanelView.TONE_INFO
                                    : deltaTone(item.yesterdayDeltaMinor());
                }
                itemRows.add(new HubPanelView.Row(label, value, subtext, tone));
            }
        }
        if (itemRows.isEmpty()) {
            itemRows.add(
                    new HubPanelView.Row(
                            PriceBasketTexts.emptyBasket(), "-", "", HubPanelView.TONE_WARN));
        }

        List<HubPanelView.Row> wageRows = new ArrayList<>();
        List<PriceBasketSettings.Wage> wages = report.wages() == null ? List.of() : report.wages();
        if (!wages.isEmpty()) {
            long minWage = Long.MAX_VALUE;
            long maxWage = Long.MIN_VALUE;
            for (PriceBasketSettings.Wage wage : wages) {
                minWage = Math.min(minWage, wage.perHour());
                maxWage = Math.max(maxWage, wage.perHour());
            }
            wageRows.add(
                    new HubPanelView.Row(
                            "最小〜最大目安",
                            "約" + minWage + " 〜 約" + maxWage + " コイン/時",
                            PriceBasketTexts.wageHeader(),
                            HubPanelView.TONE_INFO));
            for (PriceBasketSettings.Wage wage : wages) {
                if (wageRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                wageRows.add(
                        new HubPanelView.Row(
                                wage.name(),
                                "約" + wage.perHour() + " コイン/時",
                                "レベル1・税引前目安",
                                HubPanelView.TONE_INFO));
            }
        } else {
            wageRows.add(
                    new HubPanelView.Row(
                            "時給目安なし", "-", "設定されていません", HubPanelView.TONE_INFO));
        }

        String badge;
        String badgeTone;
        if (!report.oraclePresent()) {
            badge = "初期値表示";
            badgeTone = HubPanelView.TONE_WARN;
        } else if (report.anyUnreadable()) {
            badge = "一部読取不可";
            badgeTone = HubPanelView.TONE_WARN;
        } else if (report.anyFallback()) {
            badge = "一部初期値";
            badgeTone = HubPanelView.TONE_WARN;
        } else {
            badge = "相場連動";
            badgeTone = HubPanelView.TONE_OK;
        }

        String notice;
        String noticeTone;
        if (!report.oraclePresent()) {
            notice = PriceBasketTexts.oracleDown();
            noticeTone = HubPanelView.TONE_WARN;
        } else if (report.anyFallback()) {
            notice = PriceBasketTexts.partialFallback();
            noticeTone = HubPanelView.TONE_WARN;
        } else if (!report.historyHasCompare()) {
            notice = PriceBasketTexts.noHistoryYet();
            noticeTone = HubPanelView.TONE_INFO;
        } else {
            notice = "";
            noticeTone = HubPanelView.TONE_INFO;
        }

        return new HubPanelView(
                BUKKA_ENTRY_ID,
                "物価かご",
                "主要品目の物価推移と職業別時給目安",
                badge,
                badgeTone,
                metrics,
                List.of(
                        new HubPanelView.Section("バスケット構成品目", itemRows),
                        new HubPanelView.Section("職業別 時給目安", wageRows)),
                List.of(),
                notice,
                noticeTone,
                false);
    }

    private static String deltaTone(long deltaMinor) {
        if (deltaMinor > 0L) {
            return HubPanelView.TONE_WARN;
        }
        if (deltaMinor < 0L) {
            return HubPanelView.TONE_OK;
        }
        return HubPanelView.TONE_INFO;
    }

    /** True when {@code entryId} can be rendered inline (built-in panel or registered provider). */
    public boolean hasProvider(String entryId) {
        if (entryId == null || entryId.isBlank()) {
            return false;
        }
        if (BALANCE_ENTRY_ID.equals(entryId)
                || BUKKA_ENTRY_ID.equals(entryId)
                || BOTTLE_EXP_ENTRY_ID.equals(entryId)) {
            return true;
        }
        return findProvider(entryId) != null;
    }

    private HubPanelProvider findProvider(String entryId) {
        Collection<HubPanelProvider> providers;
        try {
            providers = providerSupplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
        if (providers == null) {
            return null;
        }
        for (HubPanelProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            try {
                Set<String> ids = provider.supportedEntryIds();
                if (ids != null && ids.contains(entryId)) {
                    return provider;
                }
            } catch (RuntimeException ex) {
                // Ignore misbehaving provider registrations.
            }
        }
        return null;
    }

    private CompletableFuture<HubPanelView> supplyAsync(Supplier<HubPanelView> supplier) {
        if (asyncExecutor != null) {
            return CompletableFuture.supplyAsync(supplier, asyncExecutor);
        }
        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            CompletableFuture<HubPanelView> future = new CompletableFuture<>();
            try {
                Bukkit.getScheduler()
                        .runTaskAsynchronously(
                                plugin,
                                () -> {
                                    try {
                                        future.complete(supplier.get());
                                    } catch (Throwable ex) {
                                        future.completeExceptionally(ex);
                                    }
                                });
                return future;
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }
        return CompletableFuture.supplyAsync(supplier);
    }

    private static Collection<HubPanelProvider> bukkitProviders() {
        if (Bukkit.getServer() == null) {
            return List.of();
        }
        List<HubPanelProvider> out = new ArrayList<>();
        for (RegisteredServiceProvider<HubPanelProvider> rsp :
                Bukkit.getServicesManager().getRegistrations(HubPanelProvider.class)) {
            if (rsp != null && rsp.getProvider() != null) {
                out.add(rsp.getProvider());
            }
        }
        return out;
    }

    private static <T> T loadBukkitService(Class<T> type) {
        if (Bukkit.getServer() == null) {
            return null;
        }
        RegisteredServiceProvider<T> rsp = Bukkit.getServicesManager().getRegistration(type);
        return rsp == null ? null : rsp.getProvider();
    }

    private static AccessState bukkitBuiltinAccess(UUID playerId, String entryId) {
        if (Bukkit.getServer() == null) {
            return AccessState.ALLOWED;
        }
        Player online = playerId == null ? null : Bukkit.getPlayer(playerId);
        if (online == null || !online.isOnline()) {
            return AccessState.OFFLINE;
        }
        if (BALANCE_ENTRY_ID.equals(entryId)) {
            return hasBalancePermission(online) ? AccessState.ALLOWED : AccessState.DENIED;
        }
        if (BUKKA_ENTRY_ID.equals(entryId)) {
            return online.hasPermission(PriceBasketCommand.PERMISSION)
                    ? AccessState.ALLOWED
                    : AccessState.DENIED;
        }
        if (BOTTLE_EXP_ENTRY_ID.equals(entryId)) {
            return online.hasPermission(BOTTLE_EXP_PERMISSION)
                    ? AccessState.ALLOWED
                    : AccessState.DENIED;
        }
        return AccessState.ALLOWED;
    }

    private CompletableFuture<HubPanelView> handleBottleExp(
            HubPanelRequest request, boolean action) {
        if (Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
            if (plugin == null || !plugin.isEnabled()) {
                return CompletableFuture.completedFuture(
                        missingProviderView(
                                BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存"));
            }
            CompletableFuture<HubPanelView> future = new CompletableFuture<>();
            try {
                Bukkit.getScheduler()
                        .runTask(
                                plugin,
                                () -> {
                                    try {
                                        future.complete(executeBottleExpSync(request, action));
                                    } catch (Throwable ex) {
                                        future.complete(
                                                errorView(
                                                        BOTTLE_EXP_ENTRY_ID,
                                                        "経験値ボトル化",
                                                        "経験値をボトルに保存",
                                                        ex));
                                    }
                                });
                return future.orTimeout(PROVIDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .exceptionally(
                                ex ->
                                        errorView(
                                                BOTTLE_EXP_ENTRY_ID,
                                                "経験値ボトル化",
                                                "経験値をボトルに保存",
                                                ex));
            } catch (RuntimeException ex) {
                return CompletableFuture.completedFuture(
                        errorView(BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存", ex));
            }
        }
        try {
            return CompletableFuture.completedFuture(executeBottleExpSync(request, action));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(
                    errorView(BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存", ex));
        }
    }

    private HubPanelView executeBottleExpSync(HubPanelRequest request, boolean action) {
        AccessState access = builtinAccess.check(request.playerId(), BOTTLE_EXP_ENTRY_ID);
        if (access == AccessState.OFFLINE) {
            return offlineView(BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存");
        }
        if (access == AccessState.DENIED) {
            return bottleExpDeniedView();
        }
        BottleExpState state = bottleExpRuntime.read(request.playerId());
        HubPanelView guard = guardBottleExpState(state);
        if (guard != null) {
            return guard;
        }
        if (!action || !request.hasAction()) {
            return buildBottleExpView(state, "", HubPanelView.TONE_INFO);
        }
        String command =
                switch (request.actionId()) {
                    case "get_1" -> "bottle get 1";
                    case "get_max" -> "bottle get max";
                    case "store_max" -> "bottle store max";
                    default -> null;
                };
        if (command == null) {
            return buildBottleExpView(state, "不明な操作です", HubPanelView.TONE_WARN);
        }
        boolean executed = bottleExpRuntime.runCommand(request.playerId(), command);
        BottleExpState latest = bottleExpRuntime.read(request.playerId());
        HubPanelView latestGuard = guardBottleExpState(latest);
        if (latestGuard != null) {
            return latestGuard;
        }
        String notice =
                executed
                        ? switch (request.actionId()) {
                            case "get_1" -> "1本分の経験値ボトル化を実行しました";
                            case "get_max" -> "最大本数の経験値ボトル化を実行しました";
                            case "store_max" -> "手持ちの経験値ボトルを経験値へ戻しました";
                            default -> "";
                        }
                        : "コマンドを実行できませんでした";
        return buildBottleExpView(
                latest, notice, executed ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN);
    }

    private static HubPanelView guardBottleExpState(BottleExpState state) {
        if (state == null || !state.pluginEnabled()) {
            return missingProviderView(BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存");
        }
        if (!state.online()) {
            return offlineView(BOTTLE_EXP_ENTRY_ID, "経験値ボトル化", "経験値をボトルに保存");
        }
        if (state.raidWorld()) {
            return HubPanelView.message(
                    BOTTLE_EXP_ENTRY_ID,
                    "経験値ボトル化",
                    "経験値をボトルに保存",
                    "利用不可",
                    HubPanelView.TONE_DANGER,
                    "ワールド制限",
                    "レイド中は利用できません",
                    "制限中",
                    HubSecurity.RAID_DENIED);
        }
        if (!state.permitted()) {
            return bottleExpDeniedView();
        }
        return null;
    }

    private static HubPanelView bottleExpDeniedView() {
        return HubPanelView.message(
                BOTTLE_EXP_ENTRY_ID,
                "経験値ボトル化",
                "経験値をボトルに保存",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス権限",
                "権限不足",
                BOTTLE_EXP_PERMISSION + " が必要です",
                "権限がないため経験値ボトル化を利用できません");
    }

    static HubPanelView buildBottleExpView(
            BottleExpState state, String notice, String noticeTone) {
        int level = Math.max(0, state.level());
        int totalExp = Math.max(0, state.totalExp());
        int emptyBottles = Math.max(0, state.emptyBottles());
        String bottleTone = emptyBottles > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("現在レベル", "Lv." + level, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("累計経験値", totalExp + " XP", HubPanelView.TONE_OK),
                        new HubPanelView.Metric("空のガラス瓶", emptyBottles + "本", bottleTone));
        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "現在レベル",
                                "Lv." + level,
                                "現在の経験値レベル",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "累計経験値",
                                totalExp + " XP",
                                "ボトルに詰められる合計経験値",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "空のガラス瓶",
                                emptyBottles + "本",
                                emptyBottles > 0 ? "ボトル化に使用できます" : "ガラス瓶があるとボトルに詰められます",
                                bottleTone),
                        new HubPanelView.Row(
                                "経験値ボトルの戻し方",
                                "すべて戻す",
                                "手持ちのエンチャントの瓶を経験値へ戻せます",
                                HubPanelView.TONE_INFO));
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action("get_1", "1本詰める", HubPanelView.STYLE_PRIMARY, true),
                        new HubPanelView.Action(
                                "get_max", "最大まで詰める", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action(
                                "store_max", "瓶をすべて戻す", HubPanelView.STYLE_SECONDARY, true));
        String badge = totalExp > 0 ? "利用可能" : "経験値なし";
        String badgeTone = totalExp > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
        return new HubPanelView(
                BOTTLE_EXP_ENTRY_ID,
                "経験値ボトル化",
                "経験値をボトルに保存",
                badge,
                badgeTone,
                metrics,
                List.of(new HubPanelView.Section("所持状況・操作", rows)),
                actions,
                notice,
                noticeTone,
                false);
    }

    private static BottleExpRuntime bukkitBottleExpRuntime() {
        return new BottleExpRuntime() {
            @Override
            public BottleExpState read(UUID playerId) {
                if (Bukkit.getServer() == null) {
                    return new BottleExpState(false, false, false, false, 0, 0, 0);
                }
                Plugin bottledExp = Bukkit.getPluginManager().getPlugin("BottledExp");
                boolean pluginEnabled = bottledExp != null && bottledExp.isEnabled();
                Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    return new BottleExpState(pluginEnabled, false, false, false, 0, 0, 0);
                }
                boolean raidWorld = HubSecurity.isRaidWorldName(player.getWorld().getName());
                boolean permitted = player.hasPermission(BOTTLE_EXP_PERMISSION);
                int level = Math.max(0, player.getLevel());
                int totalExp = Math.max(0, player.calculateTotalExperiencePoints());
                int emptyBottles = 0;
                for (ItemStack item : player.getInventory().getContents()) {
                    if (item != null && item.getType() == Material.GLASS_BOTTLE) {
                        emptyBottles += item.getAmount();
                    }
                }
                return new BottleExpState(
                        pluginEnabled, true, raidWorld, permitted, level, totalExp, emptyBottles);
            }

            @Override
            public boolean runCommand(UUID playerId, String command) {
                if (Bukkit.getServer() == null
                        || playerId == null
                        || command == null
                        || command.isBlank()) {
                    return false;
                }
                Plugin bottledExp = Bukkit.getPluginManager().getPlugin("BottledExp");
                if (bottledExp == null || !bottledExp.isEnabled()) {
                    return false;
                }
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    return false;
                }
                if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
                    return false;
                }
                if (!player.hasPermission(BOTTLE_EXP_PERMISSION)) {
                    return false;
                }
                return player.performCommand(command);
            }
        };
    }

    private static boolean hasBalancePermission(Player player) {
        return player.hasPermission("fugu.balance")
                || player.hasPermission("fugu.admin")
                || player.isOp();
    }

    private static HubPanelView offlineView(String entryId, String title, String subtitle) {
        return HubPanelView.message(
                entryId,
                title,
                subtitle,
                "オフライン",
                HubPanelView.TONE_WARN,
                "プレイヤー状態",
                "オフラインです",
                "取得不可",
                "オンライン中に再度お試しください");
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return a >= 0 && b >= 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
    }

    private static String shortId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        String trimmed = raw.trim();
        return trimmed.length() <= 8 ? trimmed : trimmed.substring(0, 8);
    }

    static HubPanelView missingProviderView(String entryId, String title, String subtitle) {
        String safeTitle = (title == null || title.isBlank()) ? "パネル" : title;
        String safeSub = subtitle == null ? "" : subtitle;
        return HubPanelView.message(
                entryId == null ? "" : entryId,
                safeTitle,
                safeSub,
                "準備中/停止中",
                HubPanelView.TONE_WARN,
                "サービス状態",
                "現在利用できません",
                "停止中または準備中",
                "対象プラグインが有効になるまでお待ちください");
    }

    static HubPanelView errorView(
            String entryId, String title, String subtitle, Throwable error) {
        String safeTitle = (title == null || title.isBlank()) ? "パネル" : title;
        String safeSub = subtitle == null ? "" : subtitle;
        Throwable cause = error instanceof CompletionException && error.getCause() != null
                ? error.getCause()
                : error;
        String detail =
                cause == null || cause.getMessage() == null || cause.getMessage().isBlank()
                        ? "少し待ってから再読み込みしてください"
                        : cause.getMessage();
        return HubPanelView.message(
                entryId == null ? "" : entryId,
                safeTitle,
                safeSub,
                "取得エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                "取得に失敗しました",
                "取得エラー",
                detail);
    }
}
