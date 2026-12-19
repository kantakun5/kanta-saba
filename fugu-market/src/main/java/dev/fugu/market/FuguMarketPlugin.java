package dev.fugu.market;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.trader.TraderEquipmentProvider;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMarketPlugin extends JavaPlugin {
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final int FX_BOOTSTRAP_THRESHOLD = 30;

    private MarketBroker broker;
    private MarketStore store;
    private MarketSettings settings;
    private MarketCompanionBridge companionBridge;
    private MarketBoardManager boardManager;
    private MarketQolQueryBridge qolBridge;
    private long qolRegistrationGeneration;
    private final FxHttp http = new FxHttp();
    private final AtomicBoolean ticking = new AtomicBoolean(false);
    private final AtomicBoolean fetching = new AtomicBoolean(false);
    /** Exclusive end of the last sales read, epoch millis. Zero until the first successful read. */
    private volatile long salesWindowEndMs;
    private volatile String lastCandlePruneDay = "";

    private record SalesSample(Map<String, Long> byInstrument, long totalCoins) {
        static final SalesSample EMPTY = new SalesSample(Map.of(), 0L);
    }

    public MarketBroker broker() {
        return broker;
    }

    public void addNewsListener(MarketNews.Listener listener) {
        if (broker != null) {
            broker.addNewsListener(listener);
        }
    }

    public void removeNewsListener(MarketNews.Listener listener) {
        if (broker != null) {
            broker.removeNewsListener(listener);
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings = new MarketSettings(this);
        Path dataDir = getDataFolder().toPath();
        store = new MarketStore(dataDir.resolve("market.db"), dataDir.resolve("market.book"));
        MarketBook book;
        try {
            book = store.load(MarketDay.dayKey(System.currentTimeMillis()));
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "market db unreadable; disabling", ex);
            try {
                store.close();
            } catch (IOException closeEx) {
                getLogger().log(Level.WARNING, "market db close failed after load error", closeEx);
            }
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        MarketEconomy economy = new MarketEconomy(settings);
        broker = new MarketBroker(this, book, store, settings, economy);
        MarketGui gui = new MarketGui(broker);
        companionBridge = new MarketCompanionBridge(this, broker, gui, economy);
        companionBridge.start();
        boardManager = new MarketBoardManager(this, broker, gui, settings, companionBridge);
        boardManager.start();
        registerQolSpi();
        companionBridge.setBoardManager(boardManager);
        companionBridge.setBoardSettings(settings);
        getServer()
                .getServicesManager()
                .register(
                        TraderEquipmentProvider.class,
                        new MarketEquipmentProvider(settings, boardManager),
                        this,
                        ServicePriority.Normal);
        MarketAmountPrompt prompts = new MarketAmountPrompt(this, broker, gui);
        getServer().getPluginManager().registerEvents(new MarketListener(gui, broker, prompts), this);
        getServer().getPluginManager().registerEvents(companionBridge, this);
        getServer().getPluginManager().registerEvents(boardManager, this);
        MarketCommand command =
                new MarketCommand(
                        broker,
                        gui,
                        settings,
                        this::requestTick,
                        this::requestFetch,
                        this::publishAdminFx,
                        this::adminSetFictionPrice,
                        companionBridge,
                        boardManager,
                        this::adminPreviewEarnings,
                        this::adminAnnounceEarnings);
        if (getCommand("kabu") != null) {
            getCommand("kabu").setExecutor(command);
            getCommand("kabu").setTabCompleter(command);
        }
        int tickMinutes = settings.tickMinutes();
        if (tickMinutes > 0) {
            long period = tickMinutes * 60L * 20L;
            getServer().getScheduler().runTaskTimer(this, this::requestTick, period, period);
        }
        int fxMinutes = settings.fxCheckMinutes();
        if (fxMinutes > 0) {
            long period = fxMinutes * 60L * 20L;
            getServer().getScheduler().runTaskTimer(this, this::requestFetch, 20L * 20L, period);
        }
        getServer().getScheduler().runTaskTimer(this, () -> broker.resumeIfIdle(), 40L, 200L);
        broker.save();
    }

    private void registerQolSpi() {
        unregisterQolSpi();
        if (boardManager == null) {
            return;
        }
        try {
            qolBridge = new MarketQolQueryBridge(boardManager, ++qolRegistrationGeneration);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
        } catch (LinkageError ex) {
            qolBridge = null;
            getLogger().warning("QoL SPI registration unavailable: " + ex.getMessage());
        }
    }

    private void unregisterQolSpi() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; nothing left to unregister.
        } finally {
            qolBridge = null;
        }
    }

    @Override
    public void onDisable() {
        unregisterQolSpi();
        if (boardManager != null) {
            boardManager.stop();
            boardManager = null;
        }
        if (companionBridge != null) {
            companionBridge.stop();
            companionBridge = null;
        }
        if (broker != null) {
            broker.save();
        }
        if (store != null) {
            try {
                store.close();
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "market db close failed", ex);
            }
        }
    }

    private boolean publishAdminFx(String instrumentId, FxPrint print) {
        if (broker == null || store == null || print == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        MarketBook.FxIngestResult res = broker.book().adminPublishFx(instrumentId, print, broker.rules(), now);
        if (!res.changed() && res.latest() == null) {
            return false;
        }
        try {
            store.insertFxObservationsBatch(instrumentId, List.of(print), now);
            MarketBook.Inst inst = broker.book().instrument(instrumentId);
            if (inst != null && inst.anchorRateScaled > 0L) {
                store.recordFxCandles(instrumentId, List.of(print), inst.anchorRateScaled);
            }
        } catch (IOException ex) {
            getLogger().log(Level.WARNING, "market admin fx observation write failed", ex);
        }
        broker.save();
        if (res.latest() != null) {
            publishFxNews(instrumentId, res.latest(), broker.book().instrument(instrumentId));
            broker.settleEligibleFxPending(instrumentId, res.latest().observationDate(), res.latest().quotedAtMs(), true);
        }
        if (companionBridge != null) {
            companionBridge.refreshOpenTerminals();
        }
        if (boardManager != null) {
            boardManager.markAllDirty();
        }
        return true;
    }

    private MarketBook.MoveAlert adminSetFictionPrice(String instrumentId, long targetIndex) {
        if (broker == null || store == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        String day = MarketDay.dayKey(now);
        MarketRules rules = broker.rules();
        MarketBook.MoveAlert alert = broker.book().adminSetFictionPrice(instrumentId, targetIndex, now, day, rules);
        if (alert == null) {
            return null;
        }
        broker.save();
        recordTickCandles(now, day);
        if (rules.newsMoveThresholdBps() > 0 && Math.abs(alert.deltaBps()) >= rules.newsMoveThresholdBps()) {
            broker.publishMoveAlert(alert);
        }
        broker.processLimitOrders();
        if (companionBridge != null) {
            companionBridge.refreshOpenTerminals();
        }
        if (boardManager != null) {
            boardManager.markAllDirty();
        }
        return alert;
    }

    private MarketEarnings.StepOutcome adminPreviewEarnings(String instrumentId) {
        if (broker == null || store == null) {
            return MarketEarnings.StepOutcome.NONE;
        }
        long now = System.currentTimeMillis();
        String day = MarketDay.dayKey(now);
        MarketEarnings.StepOutcome out = broker.book().adminStartEarningsPreview(instrumentId, broker.rules());
        if (out.kind() == MarketEarnings.OutcomeKind.NONE) {
            return out;
        }
        broker.save();
        broker.handleEarningsOutcome(out, day);
        if (companionBridge != null) {
            companionBridge.refreshOpenTerminals();
        }
        if (boardManager != null) {
            boardManager.markAllDirty();
        }
        return out;
    }

    private MarketEarnings.StepOutcome adminAnnounceEarnings(String instrumentId, MarketEarnings.Grade forcedGrade) {
        if (broker == null || store == null) {
            return MarketEarnings.StepOutcome.NONE;
        }
        long now = System.currentTimeMillis();
        String day = MarketDay.dayKey(now);
        MarketEarnings.StepOutcome out =
                broker.book().adminAnnounceEarnings(instrumentId, forcedGrade, now, day, broker.rules());
        if (out.kind() == MarketEarnings.OutcomeKind.NONE) {
            return out;
        }
        broker.save();
        recordTickCandles(now, day);
        broker.handleEarningsOutcome(out, day);
        broker.processLimitOrders();
        if (companionBridge != null) {
            companionBridge.refreshOpenTerminals();
        }
        if (boardManager != null) {
            boardManager.markAllDirty();
        }
        return out;
    }

    private void publishFxNews(String id, FxPrint latest, MarketBook.Inst inst) {
        if (broker == null || latest == null) {
            return;
        }
        MarketCatalog.Def def = MarketCatalog.find(id);
        String name = def == null ? id : def.name();
        String credit =
                def != null && def.kind() == MarketCatalog.Kind.FX_BOJ
                        ? MarketTexts.creditBoj()
                        : MarketTexts.creditEcb();
        if (inst != null && inst.halted) {
            broker.publishNews(
                    MarketNews.Category.FX_HALT,
                    id,
                    MarketNews.Severity.HIGH,
                    name + "が急変により一時停止（公表 " + latest.token() + "）",
                    "観測日 " + latest.observationDate() + " / " + credit,
                    0);
        } else {
            broker.publishNews(
                    MarketNews.Category.FX,
                    id,
                    MarketNews.Severity.INFO,
                    name + "の新規公表値を反映（" + latest.token() + "）",
                    "観測日 " + latest.observationDate() + " / " + credit,
                    0);
        }
    }

    private void requestTick() {
        if (!isEnabled() || broker == null || !ticking.compareAndSet(false, true)) {
            return;
        }
        long mobs = broker.book().consumeMobs();
        long transit = broker.book().consumeTransit();
        long arcane = broker.book().consumeArcane();
        var players = broker.book().knownPlayerIds();
        String day = MarketDay.dayKey(System.currentTimeMillis());
        MarketRules rules = broker.rules();
        try {
            getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            this,
                            () -> {
                                boolean scheduledMain = false;
                                try {
                                    Long sample = sampleJobs(players, day);
                                    SalesSample salesSample = readSales(rules);
                                    if (!isEnabled()) {
                                        return;
                                    }
                                    getServer()
                                            .getScheduler()
                                            .runTask(
                                                    this,
                                                    () -> {
                                                        try {
                                                            if (!isEnabled()) {
                                                                broker.book().addMobs(mobs);
                                                                broker.book().addTransit(transit);
                                                                broker.book().addArcane(arcane);
                                                                return;
                                                            }
                                                            long now = System.currentTimeMillis();
                                                            long coins =
                                                                    sample == null
                                                                            ? 0L
                                                                            : broker.book().consumeJobsCoins(day, sample);
                                                            MarketBook.TickSummary summary =
                                                                    broker.book()
                                                                            .tickFiction(
                                                                                    now,
                                                                                    day,
                                                                                    mobs,
                                                                                    coins,
                                                                                    salesSample.byInstrument(),
                                                                                    transit,
                                                                                    salesSample.totalCoins(),
                                                                                    arcane,
                                                                                    rules);
                                                            broker.save();
                                                            recordTickCandles(now, day);
                                                            if (settings.tickMinutes() > 0
                                                                    && rules.dividendEnabled()
                                                                    && !day.equals(broker.book().lastDividendDay())) {
                                                                broker.distributeDailyDividends(day);
                                                            }
                                                            broker.handleTickSummary(summary);
                                                            broker.processLimitOrders();
                                                            if (companionBridge != null) {
                                                                companionBridge.refreshOpenTerminals();
                                                            }
                                                            if (boardManager != null) {
                                                                boardManager.markAllDirty();
                                                            }
                                                        } finally {
                                                            ticking.set(false);
                                                        }
                                                    });
                                    scheduledMain = true;
                                } catch (Throwable ex) {
                                    getLogger().log(Level.WARNING, "market tick task failed", ex);
                                } finally {
                                    if (!scheduledMain) {
                                        ticking.set(false);
                                    }
                                }
                            });
        } catch (RuntimeException ex) {
            broker.book().addMobs(mobs);
            broker.book().addTransit(transit);
            broker.book().addArcane(arcane);
            ticking.set(false);
        }
    }

    private void recordTickCandles(long now, String day) {
        if (store == null || broker == null) {
            return;
        }
        try {
            store.recordFictionTickCandles(broker.book(), now, day);
            if (!day.equals(lastCandlePruneDay)) {
                store.pruneOldCandles(now);
                store.pruneOldNews(now);
                store.pruneOldEarnings();
                lastCandlePruneDay = day;
            }
        } catch (IOException ex) {
            getLogger().log(Level.WARNING, "market candle write failed", ex);
        }
    }

    private SalesSample readSales(MarketRules rules) {
        try {
            return sampleSales(rules);
        } catch (RuntimeException ex) {
            getLogger().warning("market sales sample failed");
            return SalesSample.EMPTY;
        }
    }

    /**
     * Coin volume since the previous tick. The first read uses one tick window, or 10 minutes when
     * automatic ticks are off. A failed read leaves the watermark so the next tick retries. While
     * the kill switch is off the watermark still advances, so the off period is not applied later.
     */
    private SalesSample sampleSales(MarketRules rules) {
        if (!rules.salesSignalEnabled()) {
            salesWindowEndMs = System.currentTimeMillis();
            return SalesSample.EMPTY;
        }
        RegisteredServiceProvider<ItemTradeLogService> rsp =
                Bukkit.getServicesManager().getRegistration(ItemTradeLogService.class);
        if (rsp == null || rsp.getProvider() == null) {
            return SalesSample.EMPTY;
        }
        long now = System.currentTimeMillis();
        long windowMs = settings.tickMinutes() > 0 ? settings.tickMinutes() * 60_000L : 600_000L;
        long fromMs = salesWindowEndMs > 0L && salesWindowEndMs < now ? salesWindowEndMs : now - windowMs;
        var rows =
                rsp.getProvider()
                        .volumeBetween(Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(now));
        salesWindowEndMs = now;
        return new SalesSample(MarketSales.coinsByInstrument(rows), MarketSales.totalCoins(rows));
    }

    private Long sampleJobs(java.util.List<String> players, String day) {
        try {
            RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                    Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
            if (rsp == null) {
                return null;
            }
            long total = 0L;
            for (String id : players) {
                total += rsp.getProvider().get(id, day).grossMinor();
            }
            return total;
        } catch (RuntimeException ex) {
            getLogger().warning("market jobs sample failed");
            return null;
        }
    }

    private void requestFetch() {
        if (!isEnabled() || broker == null || !fetching.compareAndSet(false, true)) {
            return;
        }
        int timeout = settings.fxTimeoutSeconds();
        int historyMonths = settings.fxHistoryMonths();
        String ecbHist = settings.ecbHistoryUrl();
        String ecbDaily = settings.ecbUrl();
        String fallback = settings.ecbFallbackUrl();
        try {
            getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            this,
                            () -> {
                                boolean scheduledMain = false;
                                try {
                                    int months = 1;
                                    try {
                                        if (store != null && store.countFxObservations("USDJPY") < FX_BOOTSTRAP_THRESHOLD) {
                                            months = historyMonths;
                                        }
                                    } catch (IOException ex) {
                                        months = historyMonths;
                                    }
                                    String boj = bojUrl(months);
                                    List<FxPrint> usdSeries = List.of();
                                    List<FxPrint> eurJpySeries = List.of();
                                    List<FxPrint> eurUsdSeries = List.of();
                                    try {
                                        if (boj != null && !boj.isBlank()) {
                                            usdSeries = BojFx.parseSeries(http.get(boj, timeout));
                                        }
                                    } catch (Exception ex) {
                                        getLogger().warning("usd/jpy fetch failed");
                                    }
                                    String ecbXml = null;
                                    if (ecbHist != null && !ecbHist.isBlank()) {
                                        try {
                                            ecbXml = http.get(ecbHist, timeout);
                                        } catch (Exception ex) {
                                            getLogger().warning("ecb 90d history fetch failed; falling back to daily xml");
                                        }
                                    }
                                    if (ecbXml == null && ecbDaily != null && !ecbDaily.isBlank()) {
                                        try {
                                            ecbXml = http.get(ecbDaily, timeout);
                                        } catch (Exception ex) {
                                            getLogger().warning("ecb daily xml fetch failed");
                                        }
                                    }
                                    if (ecbXml != null) {
                                        eurJpySeries = EcbFx.parseHistoryXml(ecbXml, "JPY");
                                        eurUsdSeries = EcbFx.parseHistoryXml(ecbXml, "USD");
                                    }
                                    if ((eurJpySeries.isEmpty() || eurUsdSeries.isEmpty())
                                            && fallback != null
                                            && !fallback.isBlank()) {
                                        try {
                                            String url = fallback;
                                            if (eurUsdSeries.isEmpty()
                                                    && url.contains("to=JPY")
                                                    && !url.contains("USD")) {
                                                url = url.replace("to=JPY", "to=JPY,USD");
                                            }
                                            String json = http.get(url, timeout);
                                            if (eurJpySeries.isEmpty()) {
                                                FxPrint jpy = EcbFx.parseFrankfurter(json, "JPY");
                                                if (jpy != null) {
                                                    eurJpySeries = List.of(jpy);
                                                }
                                            }
                                            if (eurUsdSeries.isEmpty()) {
                                                FxPrint usd = EcbFx.parseFrankfurter(json, "USD");
                                                if (usd != null) {
                                                    eurUsdSeries = List.of(usd);
                                                }
                                            }
                                        } catch (Exception ex) {
                                            getLogger().warning("ecb frankfurter fallback failed");
                                        }
                                    }
                                    List<FxPrint> finalUsd = usdSeries;
                                    List<FxPrint> finalEurJpy = eurJpySeries;
                                    List<FxPrint> finalEurUsd = eurUsdSeries;
                                    if (!isEnabled()) {
                                        return;
                                    }
                                    getServer()
                                            .getScheduler()
                                            .runTask(
                                                    this,
                                                    () -> {
                                                        try {
                                                            if (!isEnabled()) {
                                                                return;
                                                            }
                                                            applyFetchedSeries(finalUsd, finalEurJpy, finalEurUsd);
                                                        } finally {
                                                            fetching.set(false);
                                                        }
                                                    });
                                    scheduledMain = true;
                                } catch (Throwable ex) {
                                    getLogger().log(Level.WARNING, "market fx fetch task failed", ex);
                                } finally {
                                    if (!scheduledMain) {
                                        fetching.set(false);
                                    }
                                }
                            });
        } catch (RuntimeException ex) {
            fetching.set(false);
        }
    }

    private void applyFetchedSeries(
            List<FxPrint> usdSeries, List<FxPrint> eurJpySeries, List<FxPrint> eurUsdSeries) {
        long now = System.currentTimeMillis();
        boolean changed = broker.book().clearExpiredFxHalts(now, broker.rules());
        Map<String, FxPrint> toSettle = new LinkedHashMap<>();
        changed |= ingestOneFx("USDJPY", usdSeries, now, toSettle);
        changed |= ingestOneFx("EURJPY", eurJpySeries, now, toSettle);
        changed |= ingestOneFx("EURUSD", eurUsdSeries, now, toSettle);
        if (changed) {
            broker.save();
        }
        for (Map.Entry<String, FxPrint> entry : toSettle.entrySet()) {
            FxPrint latest = entry.getValue();
            broker.settleEligibleFxPending(entry.getKey(), latest.observationDate(), latest.quotedAtMs(), false);
        }
        if (changed && companionBridge != null) {
            companionBridge.refreshOpenTerminals();
        }
        if (changed && boardManager != null) {
            boardManager.markAllDirty();
        }
    }

    private boolean ingestOneFx(
            String id, List<FxPrint> series, long now, Map<String, FxPrint> toSettle) {
        if (series == null || series.isEmpty()) {
            return false;
        }
        try {
            if (store != null) {
                store.insertFxObservationsBatch(id, series, now);
            }
        } catch (IOException ex) {
            getLogger().log(Level.WARNING, "market fx observation write failed for " + id, ex);
        }
        MarketBook.FxIngestResult res = broker.book().noteOfficialSeries(id, series, broker.rules(), now);
        MarketBook.Inst inst = broker.book().instrument(id);
        if (store != null && inst != null && inst.anchorRateScaled > 0L) {
            try {
                store.recordFxCandles(id, series, inst.anchorRateScaled);
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "market fx candle write failed for " + id, ex);
            }
        }
        if (res.changed() && res.latest() != null) {
            getLogger().info("fx " + id + " " + res.latest().token() + " " + res.latest().observationDate()
                    + " (points=" + series.size() + ")");
        }
        if (res.newOfficialPublished() && res.latest() != null) {
            toSettle.put(id, res.latest());
            publishFxNews(id, res.latest(), inst);
        } else if (res.changed() && inst != null && inst.halted && res.latest() != null) {
            publishFxNews(id, res.latest(), inst);
        }
        return res.changed();
    }

    private String bojUrl(int lookbackMonths) {
        String template = settings.bojUrl();
        if (template == null || !template.contains("%s")) {
            return template;
        }
        YearMonth end = YearMonth.now(MarketDay.ZONE);
        YearMonth start = end.minusMonths(Math.max(1, lookbackMonths));
        return String.format(Locale.US, template, start.format(YYYYMM), end.format(YYYYMM));
    }
}
