package dev.fugu.market;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import java.io.IOException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMarketPlugin extends JavaPlugin {
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    private MarketBroker broker;
    private MarketSettings settings;
    private final FxHttp http = new FxHttp();
    private final AtomicBoolean ticking = new AtomicBoolean(false);
    private final AtomicBoolean fetching = new AtomicBoolean(false);
    /** Exclusive end of the last sales read, epoch millis. Zero until the first successful read. */
    private volatile long salesWindowEndMs;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings = new MarketSettings(this);
        MarketStore store = new MarketStore(getDataFolder().toPath().resolve("market.book"));
        MarketBook book;
        try {
            book = store.load(MarketDay.dayKey(System.currentTimeMillis()));
        } catch (IOException ex) {
            getLogger().severe("market book unreadable; disabling");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        broker = new MarketBroker(this, book, store, settings, new MarketEconomy(settings));
        MarketGui gui = new MarketGui(broker);
        MarketAmountPrompt prompts = new MarketAmountPrompt(this, broker, gui);
        getServer().getPluginManager().registerEvents(new MarketListener(gui, broker, prompts), this);
        MarketCommand command = new MarketCommand(broker, gui, settings, this::requestTick, this::requestFetch);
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

    @Override
    public void onDisable() {
        if (broker != null) {
            broker.save();
        }
    }

    private void requestTick() {
        if (!isEnabled() || broker == null || !ticking.compareAndSet(false, true)) {
            return;
        }
        long mobs = broker.book().consumeMobs();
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
                                    Map<String, Long> salesCoins = readSales(rules);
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
                                                                return;
                                                            }
                                                            long coins =
                                                                    sample == null
                                                                            ? 0L
                                                                            : broker.book().consumeJobsCoins(day, sample);
                                                            broker.book()
                                                                    .tickFiction(
                                                                            System.currentTimeMillis(),
                                                                            day,
                                                                            mobs,
                                                                            coins,
                                                                            salesCoins,
                                                                            rules);
                                                            broker.save();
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
            ticking.set(false);
        }
    }

    private Map<String, Long> readSales(MarketRules rules) {
        try {
            return sampleSales(rules);
        } catch (RuntimeException ex) {
            getLogger().warning("market sales sample failed");
            return Map.of();
        }
    }

    /**
     * Coin volume since the previous tick. The first read uses one tick window, or 10 minutes when
     * automatic ticks are off. A failed read leaves the watermark so the next tick retries. While
     * the kill switch is off the watermark still advances, so the off period is not applied later.
     */
    private Map<String, Long> sampleSales(MarketRules rules) {
        if (!rules.salesSignalEnabled()) {
            salesWindowEndMs = System.currentTimeMillis();
            return Map.of();
        }
        RegisteredServiceProvider<ItemTradeLogService> rsp =
                Bukkit.getServicesManager().getRegistration(ItemTradeLogService.class);
        if (rsp == null || rsp.getProvider() == null) {
            return Map.of();
        }
        long now = System.currentTimeMillis();
        long windowMs = settings.tickMinutes() > 0 ? settings.tickMinutes() * 60_000L : 600_000L;
        long fromMs = salesWindowEndMs > 0L && salesWindowEndMs < now ? salesWindowEndMs : now - windowMs;
        var rows =
                rsp.getProvider()
                        .volumeBetween(Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(now));
        salesWindowEndMs = now;
        return MarketSales.coinsByInstrument(rows);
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
        String boj = bojUrl();
        String ecb = settings.ecbUrl();
        String fallback = settings.ecbFallbackUrl();
        try {
            getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            this,
                            () -> {
                                boolean scheduledMain = false;
                                try {
                                    FxPrint usd = null;
                                    FxPrint eur = null;
                                    try {
                                        if (boj != null && !boj.isBlank()) {
                                            usd = BojFx.parse(http.get(boj, timeout));
                                        }
                                    } catch (Exception ex) {
                                        getLogger().warning("usd/jpy fetch failed");
                                    }
                                    try {
                                        if (ecb != null && !ecb.isBlank()) {
                                            eur = EcbFx.parseDailyXml(http.get(ecb, timeout));
                                        }
                                    } catch (Exception ex) {
                                        getLogger().warning("eur/jpy fetch failed");
                                    }
                                    if (eur == null && fallback != null && !fallback.isBlank()) {
                                        try {
                                            eur = EcbFx.parseFrankfurter(http.get(fallback, timeout));
                                        } catch (Exception ex) {
                                            getLogger().warning("eur/jpy fallback failed");
                                        }
                                    }
                                    FxPrint usdPrint = usd;
                                    FxPrint eurPrint = eur;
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
                                                            long now = System.currentTimeMillis();
                                                            boolean changed =
                                                                    broker.book().clearExpiredFxHalts(now, broker.rules());
                                                            if (usdPrint != null
                                                                    && broker.book().noteOfficial("USDJPY", usdPrint, broker.rules(), now)) {
                                                                getLogger().info("fx USDJPY " + usdPrint.token() + " " + usdPrint.observationDate());
                                                                changed = true;
                                                            }
                                                            if (eurPrint != null
                                                                    && broker.book().noteOfficial("EURJPY", eurPrint, broker.rules(), now)) {
                                                                getLogger().info("fx EURJPY " + eurPrint.token() + " " + eurPrint.observationDate());
                                                                changed = true;
                                                            }
                                                            if (changed) {
                                                                broker.save();
                                                            }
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

    private String bojUrl() {
        String template = settings.bojUrl();
        if (template == null || !template.contains("%s")) {
            return template;
        }
        YearMonth end = YearMonth.now(MarketDay.ZONE);
        YearMonth start = end.minusMonths(1);
        return String.format(Locale.US, template, start.format(YYYYMM), end.format(YYYYMM));
    }
}
