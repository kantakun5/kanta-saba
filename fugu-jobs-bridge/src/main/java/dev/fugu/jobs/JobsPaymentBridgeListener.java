package dev.fugu.jobs;

import com.gamingmesh.jobs.Jobs;
import com.gamingmesh.jobs.api.JobsInstancePaymentEvent;
import com.gamingmesh.jobs.api.JobsPaymentEvent;
import com.gamingmesh.jobs.api.JobsPrePaymentEvent;
import com.gamingmesh.jobs.container.ActionInfo;
import com.gamingmesh.jobs.container.CurrencyType;
import com.gamingmesh.jobs.container.FastPayment;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Posts Jobs money to Core on the per-action path (instance + FastPayment replay), coalesced every
 * flush interval. {@link JobsPaymentEvent} still zeros MONEY (D-017) and posts only the uncredited
 * remainder so Vault never deposits and FastPayment misses are not lost.
 *
 * <p>When tax is enabled, each flush records today's gross and cumulative differential tax,
 * mints only the net amount ({@code gross - tax}) to the player as {@code jobs_pay}, directly
 * mints the cumulative differential treasury share to the treasury player as
 * {@code jobs_tax_treasury}, and does not mint the burn portion.
 */
public final class JobsPaymentBridgeListener implements Listener {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final int RECENT_LIMIT = 32;
    private static final long STOP_TIMEOUT_MS = 5_000L;
    private static final String REASON_TREASURY = "jobs_tax_treasury";

    private final JavaPlugin plugin;
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final String reason;
    private final boolean logSuccess;
    private final long reconcileDelayTicks;
    private final JobsTaxSettings taxSettings;
    private final TreasuryService treasuryService;
    private final JobsPayAccumulator accumulator = new JobsPayAccumulator();
    private final AtomicLong seq = new AtomicLong();
    private final Deque<String> recent = new ArrayDeque<>();
    private final ConcurrentHashMap<UUID, CompletableFuture<Void>> chains = new ConcurrentHashMap<>();
    private volatile CurrencyService currencyService;
    private volatile ControlPlaneService controlPlaneService;
    private volatile JobsDailyIncomeService incomeService;
    private int flushTaskId = -1;

    public JobsPaymentBridgeListener(
            JavaPlugin plugin,
            CurrencyId currencyId,
            int currencyScale,
            String reason,
            boolean logSuccess,
            long reconcileDelayTicks,
            JobsTaxSettings taxSettings) {
        this(plugin, currencyId, currencyScale, reason, logSuccess, reconcileDelayTicks, taxSettings, null);
    }

    public JobsPaymentBridgeListener(
            JavaPlugin plugin,
            CurrencyId currencyId,
            int currencyScale,
            String reason,
            boolean logSuccess,
            long reconcileDelayTicks,
            JobsTaxSettings taxSettings,
            TreasuryService treasuryService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.logSuccess = logSuccess;
        this.reconcileDelayTicks = Math.max(1L, reconcileDelayTicks);
        this.taxSettings = Objects.requireNonNull(taxSettings, "taxSettings");
        this.treasuryService = treasuryService;
        resolveServices();
    }

    public Deque<String> recent() {
        return recent;
    }

    /** Admin/RCON path: one Jobs payout of {@code minor} through the same tax flush. */
    public void grant(UUID playerId, String name, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        String shown = name == null || name.isBlank() ? playerId.toString() : name;
        settle(playerId, shown, minor, false);
    }

    public void start(long flushIntervalTicks) {
        long interval = Math.max(1L, flushIntervalTicks);
        flushTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::flush, interval, interval)
                        .getTaskId();
    }

    public void stop() {
        if (flushTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(flushTaskId);
            flushTaskId = -1;
        }
        flush();
        awaitPendingChains(STOP_TIMEOUT_MS);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInstancePay(JobsInstancePaymentEvent event) {
        enqueue(event.getPlayer(), event.get(CurrencyType.MONEY));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPrePay(JobsPrePaymentEvent event) {
        if (!isFastPaymentReplay(event)) {
            return;
        }
        enqueue(event.getPlayer(), event.getAmount());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPay(JobsPaymentEvent event) {
        double money = event.get(CurrencyType.MONEY);
        long batchMinor = JobsMoneyConverter.toMinorHalfEven(money, currencyScale);
        if (batchMinor <= 0L) {
            return;
        }

        // Prevent Vault sync deposit of Jobs MONEY (D-017 refuse path); keep EXP/POINTS.
        event.set(CurrencyType.MONEY, 0.0d);

        OfflinePlayer offline = event.getPlayer();
        if (offline == null || offline.getUniqueId() == null) {
            logger.warning("jobs_pay skipped: missing player uuid moneyWas=" + money);
            return;
        }
        UUID uuid = offline.getUniqueId();
        String name = offline.getName() != null ? offline.getName() : uuid.toString();
        Bukkit.getScheduler()
                .runTaskLater(plugin, () -> reconcileBatch(uuid, name, batchMinor), reconcileDelayTicks);
    }

    private void enqueue(OfflinePlayer offline, double money) {
        long minor = JobsMoneyConverter.toMinorHalfEven(money, currencyScale);
        if (minor <= 0L || offline == null || offline.getUniqueId() == null) {
            return;
        }
        String name = offline.getName() != null ? offline.getName() : offline.getUniqueId().toString();
        accumulator.add(offline.getUniqueId(), name, minor);
    }

    private void flush() {
        for (JobsPayAccumulator.Drain drain : accumulator.drainPending()) {
            settle(drain.playerId(), drain.name(), drain.minor(), true);
        }
    }

    private void reconcileBatch(UUID uuid, String name, long batchMinor) {
        long remainder = accumulator.remainderAfterBatch(uuid, batchMinor);
        if (remainder > 0L) {
            settle(uuid, name, remainder, false);
        }
    }

    private void settle(UUID uuid, String name, long minor, boolean fromAccumulator) {
        if (minor <= 0L) {
            return;
        }
        if (!taxSettings.enabled()) {
            fireUntaxed(uuid, name, minor, fromAccumulator);
            return;
        }
        if (!resolveServices() || incomeService == null) {
            if (currencyService != null && controlPlaneService != null) {
                logger.warning(
                        "jobs_pay dropped: JobsDailyIncomeService missing player="
                                + name
                                + " minor="
                                + minor);
                remember("DROP missing-income player=" + name + " minor=" + minor);
            } else {
                logger.warning(
                        "jobs_pay dropped: CurrencyService/ControlPlaneService missing player="
                                + name
                                + " minor="
                                + minor);
                remember("DROP missing-services player=" + name + " minor=" + minor);
            }
            if (fromAccumulator) {
                accumulator.uncredit(uuid, minor);
            }
            return;
        }
        enqueueChain(uuid, () -> settleOne(uuid, name, minor, fromAccumulator));
    }

    private void enqueueChain(UUID uuid, Supplier<CompletableFuture<Void>> task) {
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<Void> current =
                chains.compute(
                        uuid,
                        (id, prev) -> {
                            CompletableFuture<Void> base =
                                    prev == null ? CompletableFuture.completedFuture(null) : prev;
                            return base.handle((ok, err) -> null)
                                    .thenCompose(ignored -> gate.thenCompose(v -> task.get()));
                        });
        current.whenComplete((ok, err) -> chains.remove(uuid, current));
        gate.complete(null);
    }

    private void awaitPendingChains(long timeoutMs) {
        CompletableFuture<?>[] pending = chains.values().toArray(new CompletableFuture[0]);
        if (pending.length == 0) {
            return;
        }
        try {
            CompletableFuture.allOf(pending).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logger.log(Level.WARNING, "jobs_pay stop interrupted while waiting for pending chains", ex);
        } catch (TimeoutException ex) {
            logger.warning(
                    "jobs_pay stop timed out after "
                            + timeoutMs
                            + "ms with "
                            + chains.size()
                            + " pending chain(s)");
        } catch (ExecutionException ex) {
            logger.log(Level.WARNING, "jobs_pay pending chain failed during stop", ex.getCause());
        }
    }

    private CompletableFuture<Void> settleOne(
            UUID uuid, String name, long minor, boolean fromAccumulator) {
        try {
            JobsDailyIncomeService income = incomeService;
            ControlPlaneService control = controlPlaneService;
            if (income == null || control == null || currencyService == null) {
                logger.warning(
                        "jobs_pay dropped: services missing player=" + name + " minor=" + minor);
                remember("DROP missing-services player=" + name + " minor=" + minor);
                if (fromAccumulator) {
                    accumulator.uncredit(uuid, minor);
                }
                return CompletableFuture.completedFuture(null);
            }
            ControlPlaneService.StatusResult status = control.status();
            if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
                logger.warning(
                        "jobs_pay dropped: core not ACTIVE player="
                                + name
                                + " state="
                                + status.localState());
                remember("DROP not-active player=" + name + " minor=" + minor);
                if (fromAccumulator) {
                    accumulator.uncredit(uuid, minor);
                }
                return CompletableFuture.completedFuture(null);
            }
            ControlContext ctx = status.adoptedContext().get();
            String playerId = uuid.toString();
            String day = income.dayKey(Instant.now());
            return income.apply(playerId, day, minor, before -> taxSettings.taxOn(before, minor))
                    .thenCompose(
                            applied ->
                                    collectAfterRecord(ctx, uuid, name, playerId, day, minor, applied))
                    .handle(
                            (settled, err) -> {
                                if (err != null) {
                                    logger.log(
                                            Level.WARNING,
                                            "jobs_pay tax failed player=" + name + " minor=" + minor,
                                            err);
                                }
                                if ((err != null || !Boolean.TRUE.equals(settled))
                                        && fromAccumulator) {
                                    accumulator.uncredit(uuid, minor);
                                }
                                return null;
                            });
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "jobs_pay tax failed player=" + name + " minor=" + minor, ex);
            remember("FAIL player=" + name + " minor=" + minor + " err=" + ex);
            if (fromAccumulator) {
                accumulator.uncredit(uuid, minor);
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private CompletableFuture<Boolean> collectAfterRecord(
            ControlContext ctx,
            UUID uuid,
            String name,
            String playerId,
            String day,
            long gross,
            JobsDailyIncomeService.Applied applied) {
        long tax = applied.taxDeltaMinor();
        long net = gross - tax;
        long treasury = taxSettings.treasuryOnDelta(applied.taxBeforeMinor(), tax);
        long burn = tax - treasury;
        if (treasury > 0L && uuid.equals(taxSettings.treasuryId())) {
            logger.warning("jobs tax treasury uuid equals player; burning full tax player=" + name);
            burn = tax;
            treasury = 0L;
        }
        long treasuryPay = treasury;
        long burnPay = burn;
        String baseKey = buildIdempotencyKey(uuid, seq.incrementAndGet(), net, System.nanoTime());
        CompletableFuture<Boolean> playerPay =
                net > 0L
                        ? postJobsPay(ctx, uuid, name, baseKey, net, tax, treasuryPay, burnPay)
                        : CompletableFuture.completedFuture(true);
        return playerPay.thenCompose(
                paid -> {
                    if (!paid) {
                        JobsDailyIncomeService income = incomeService;
                        if (income == null) {
                            logger.warning(
                                    "jobs tax revert skipped: service missing player=" + name);
                            return CompletableFuture.completedFuture(false);
                        }
                        return income.revert(playerId, day, gross, tax)
                                .handle(
                                        (snap, err) -> {
                                            if (err != null) {
                                                logger.log(
                                                        Level.WARNING,
                                                        "jobs tax revert failed player="
                                                                + name
                                                                + " gross="
                                                                + gross,
                                                        err);
                                            }
                                            return false;
                                        });
                    }
                    CompletableFuture<Void> treasuryStep =
                            (treasuryPay == 0L && burnPay == 0L)
                                    ? CompletableFuture.completedFuture(null)
                                    : issueTreasury(ctx, name, baseKey, treasuryPay, burnPay);
                    CompletableFuture<Void> boostStep =
                            treasuryService == null
                                    ? CompletableFuture.completedFuture(null)
                                    : treasuryService
                                            .tryApplyJobsBoost(uuid, name, gross, ctx)
                                            .handle((award, err) -> null);
                    return CompletableFuture.allOf(treasuryStep, boostStep)
                            .thenApply(
                                    ignored -> {
                                        notifyCrossed(
                                                uuid,
                                                applied.grossBeforeMinor(),
                                                applied.grossAfterMinor());
                                        return true;
                                    });
                });
    }

    private void fireUntaxed(UUID uuid, String name, long minor, boolean fromAccumulator) {
        if (!resolveServices()) {
            logger.warning(
                    "jobs_pay dropped: CurrencyService/ControlPlaneService missing player="
                            + name
                            + " minor="
                            + minor);
            remember("DROP missing-services player=" + name + " minor=" + minor);
            if (fromAccumulator) {
                accumulator.uncredit(uuid, minor);
            }
            return;
        }
        ControlPlaneService.StatusResult status = controlPlaneService.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            logger.warning(
                    "jobs_pay dropped: core not ACTIVE player="
                            + name
                            + " state="
                            + status.localState());
            remember("DROP not-active player=" + name + " minor=" + minor);
            if (fromAccumulator) {
                accumulator.uncredit(uuid, minor);
            }
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        enqueueChain(
                uuid,
                () -> {
                    String key = buildIdempotencyKey(uuid, seq.incrementAndGet(), minor, System.nanoTime());
                    return postJobsPay(ctx, uuid, name, key, minor, -1L, 0L, 0L)
                            .handle(
                                    (paid, err) -> {
                                        if (err != null) {
                                            logger.log(
                                                    Level.WARNING,
                                                    "jobs_pay untaxed failed player="
                                                            + name
                                                            + " minor="
                                                            + minor,
                                                    err);
                                        }
                                        if ((err != null || !Boolean.TRUE.equals(paid))
                                                && fromAccumulator) {
                                            accumulator.uncredit(uuid, minor);
                                        }
                                        return Boolean.TRUE.equals(paid);
                                    })
                            .thenCompose(
                                    paid -> {
                                        if (!Boolean.TRUE.equals(paid) || treasuryService == null) {
                                            return CompletableFuture.completedFuture(null);
                                        }
                                        return treasuryService
                                                .tryApplyJobsBoost(uuid, name, minor, ctx)
                                                .handle((award, err) -> null);
                                    });
                });
    }

    private static String buildIdempotencyKey(UUID uuid, long n, long minor, long nano) {
        return "jobs_pay:" + uuid + ":" + n + ":" + minor + ":" + nano;
    }

    /**
     * @param tax minor tax, or {@code -1} when tax is disabled and the log stays in the old shape
     */
    private CompletableFuture<Boolean> postJobsPay(
            ControlContext ctx,
            UUID uuid,
            String name,
            String idempotencyKey,
            long minor,
            long tax,
            long treasury,
            long burn) {
        CurrencyService currency = currencyService;
        if (currency == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        IdempotencyKey key = new IdempotencyKey(idempotencyKey);
        CurrencyService.PostingRequest request =
                new CurrencyService.PostingRequest(
                        key,
                        new PlayerId(uuid.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        ctx,
                        reason);
        return currency
                .postSourceRewardAsync(request)
                .handle(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(
                                        Level.WARNING,
                                        "jobs_pay async failed player=" + name + " minor=" + minor,
                                        error);
                                remember("FAIL player=" + name + " minor=" + minor + " err=" + error);
                                return false;
                            }
                            if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                FuguErrorCode code = result == null ? null : result.errorCode();
                                logger.warning(
                                        "jobs_pay errorCode="
                                                + code
                                                + " player="
                                                + name
                                                + " minor="
                                                + minor);
                                remember(
                                        "FAIL player="
                                                + name
                                                + " minor="
                                                + minor
                                                + " code="
                                                + code);
                                return false;
                            }
                            String taxPart =
                                    tax < 0L
                                            ? ""
                                            : " tax=" + tax + " treasury=" + treasury + " burn=" + burn;
                            String line =
                                    "OK player="
                                            + name
                                            + " minor="
                                            + minor
                                            + taxPart
                                            + " replay="
                                            + result.replay()
                                            + " operation="
                                            + result.operationId().map(Object::toString).orElse("none");
                            if (logSuccess) {
                                logger.info("jobs_pay " + line);
                            } else {
                                logger.fine("jobs_pay " + line);
                            }
                            remember(line);
                            return true;
                        });
    }

    private CompletableFuture<Void> issueTreasury(
            ControlContext ctx, String name, String baseKey, long treasury, long burn) {
        CompletableFuture<Boolean> treasuryFut =
                treasury > 0L
                        ? postTreasuryReward(ctx, name, baseKey + "-treasury", treasury)
                        : CompletableFuture.completedFuture(true);
        return treasuryFut.thenAccept(
                treasuryOk -> {
                    String line =
                            "TAX player="
                                    + name
                                    + " treasury="
                                    + treasury
                                    + " treasuryOk="
                                    + treasuryOk
                                    + " burn="
                                    + burn
                                    + " burnOk=true";
                    if (treasuryOk) {
                        if (logSuccess) {
                            logger.info("jobs_tax " + line);
                        } else {
                            logger.fine("jobs_tax " + line);
                        }
                    } else {
                        logger.warning("jobs_tax " + line);
                    }
                    remember(line);
                });
    }

    private CompletableFuture<Boolean> postTreasuryReward(
            ControlContext ctx, String name, String idempotencyKey, long amount) {
        CurrencyService currency = currencyService;
        if (currency == null || amount <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        IdempotencyKey key = new IdempotencyKey(idempotencyKey);
        return currency
                .postSourceRewardAsync(
                        new CurrencyService.PostingRequest(
                                key,
                                new PlayerId(taxSettings.treasuryId().toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, amount),
                                ctx,
                                REASON_TREASURY))
                .handle((result, err) -> posted(result, err, "treasury", name, amount));
    }

    private boolean posted(
            CurrencyService.PostingResult result, Throwable err, String what, String name, long amount) {
        if (err != null || result == null || result.errorCode() != FuguErrorCode.OK) {
            String message =
                    "jobs_tax "
                            + what
                            + " failed player="
                            + name
                            + " minor="
                            + amount
                            + " code="
                            + (result == null ? "null" : result.errorCode());
            if (err != null) {
                logger.log(Level.WARNING, message, err);
            } else {
                logger.warning(message);
            }
            return false;
        }
        return true;
    }

    private void notifyCrossed(UUID uuid, long before, long after) {
        List<Long> crossed = JobsBracketTax.crossed(before, after, taxSettings.noticeThresholds());
        if (crossed.isEmpty()) {
            return;
        }
        List<String> lines = new ArrayList<>();
        for (long threshold : crossed) {
            int rate = JobsBracketTax.rateAfter(threshold, taxSettings.brackets());
            lines.add(
                    JobsTaxMessages.notice(
                            JobsTaxMessages.coins(threshold, taxSettings.scale()),
                            JobsBracketTax.percent(rate)));
        }
        try {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                var player = Bukkit.getPlayer(uuid);
                                if (player == null) {
                                    return;
                                }
                                for (String line : lines) {
                                    player.sendMessage(line);
                                }
                            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "jobs tax notice not scheduled", ex);
        }
    }

    private static boolean isFastPaymentReplay(JobsPrePaymentEvent event) {
        OfflinePlayer player = event.getPlayer();
        if (player == null || player.getUniqueId() == null) {
            return false;
        }
        FastPayment cached = Jobs.FASTPAYMENT.get(player.getUniqueId());
        if (cached == null || cached.getTime() == null) {
            return false;
        }
        if (cached.getTime() <= System.currentTimeMillis()) {
            return false;
        }
        ActionInfo current = event.getActionInfo();
        ActionInfo previous = cached.getInfo();
        if (current == null || previous == null) {
            return false;
        }
        return previous.getName().equalsIgnoreCase(current.getName())
                || previous.getNameWithSub().equalsIgnoreCase(current.getNameWithSub());
    }

    private boolean resolveServices() {
        if (currencyService == null || controlPlaneService == null) {
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                return false;
            }
            currencyService = currencyRsp.getProvider();
            controlPlaneService = controlRsp.getProvider();
        }
        if (taxSettings.enabled() && incomeService == null) {
            RegisteredServiceProvider<JobsDailyIncomeService> incomeRsp =
                    Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
            if (incomeRsp == null) {
                return false;
            }
            incomeService = incomeRsp.getProvider();
        }
        return true;
    }

    private void remember(String line) {
        synchronized (recent) {
            recent.addLast(line);
            while (recent.size() > RECENT_LIMIT) {
                recent.removeFirst();
            }
        }
    }
}
