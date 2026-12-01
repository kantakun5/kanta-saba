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
import java.util.concurrent.atomic.AtomicLong;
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
 * <p>When tax is enabled, each flush records today's gross, mints that gross as {@code jobs_pay},
 * transfers {@code floor(tax * treasuryShare / 10000)} to the treasury player, and burns the rest
 * with {@code postSinkChargeAsync}. The player nets gross minus tax.
 */
public final class JobsPaymentBridgeListener implements Listener {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final int RECENT_LIMIT = 32;
    private static final String REASON_TREASURY = "jobs_tax_treasury";
    private static final String REASON_BURN = "jobs_tax_burn";

    private final JavaPlugin plugin;
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final String reason;
    private final boolean logSuccess;
    private final long reconcileDelayTicks;
    private final JobsTaxSettings taxSettings;
    private final JobsPayAccumulator accumulator = new JobsPayAccumulator();
    private final JobsPendingLedger pendingLedger;
    private final JobsTaxSettlement taxSettlement;
    private final AtomicLong seq = new AtomicLong();
    private final Deque<String> recent = new ArrayDeque<>();
    private final ConcurrentHashMap<UUID, CompletableFuture<Void>> chains = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JobsPendingLedger.PendingTax> inFlightTaxes =
            new ConcurrentHashMap<>();
    private final java.util.Set<String> retryingIds = ConcurrentHashMap.newKeySet();
    private volatile CurrencyService currencyService;
    private volatile ControlPlaneService controlPlaneService;
    private volatile JobsDailyIncomeService incomeService;
    private int flushTaskId = -1;
    private int retryTaskId = -1;

    public JobsPaymentBridgeListener(
            JavaPlugin plugin,
            CurrencyId currencyId,
            int currencyScale,
            String reason,
            boolean logSuccess,
            long reconcileDelayTicks,
            JobsTaxSettings taxSettings) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.logSuccess = logSuccess;
        this.reconcileDelayTicks = Math.max(1L, reconcileDelayTicks);
        this.taxSettings = Objects.requireNonNull(taxSettings, "taxSettings");
        java.io.File dataFolder = plugin.getDataFolder();
        this.pendingLedger =
                new JobsPendingLedger(
                        dataFolder == null ? null : new java.io.File(dataFolder, "jobs-pending.txt"),
                        this.logger);
        this.taxSettlement = new JobsTaxSettlement(this.pendingLedger, this.logger);
        resolveServices();
    }

    public Deque<String> recent() {
        return recent;
    }

    /** Admin/RCON path: one Jobs payout of {@code minor} through the same tax flush. */
    public void grant(UUID playerId, String name, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        String shown = name == null || name.isBlank() ? playerId.toString() : name;
        settle(playerId, shown, minor);
    }

    public void start(long flushIntervalTicks) {
        long interval = Math.max(1L, flushIntervalTicks);
        flushTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::flush, interval, interval)
                        .getTaskId();
        retryTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::retryPending, 20L, 100L)
                        .getTaskId();
    }

    public void stop() {
        if (flushTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(flushTaskId);
            flushTaskId = -1;
        }
        if (retryTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(retryTaskId);
            retryTaskId = -1;
        }
        flush();
        for (JobsPendingLedger.PendingTax tax : inFlightTaxes.values()) {
            pendingLedger.saveTax(tax);
        }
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
            settle(drain.playerId(), drain.name(), drain.minor());
        }
    }

    private void reconcileBatch(UUID uuid, String name, long batchMinor) {
        long remainder = accumulator.remainderAfterBatch(uuid, batchMinor);
        if (remainder > 0L) {
            settle(uuid, name, remainder);
        }
    }

    private void settle(UUID uuid, String name, long minor) {
        settleWithKeys(uuid, name, minor, null, null, null);
    }

    private CompletableFuture<Void> settleWithKeys(
            UUID uuid,
            String name,
            long minor,
            String existingPendingId,
            String existingPayIdem,
            String existingTaxBase) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(null);
        }
        boolean isRetry = existingPendingId != null;
        String opTag =
                existingTaxBase != null
                        ? existingTaxBase
                        : (seq.incrementAndGet() + "-" + UUID.randomUUID());
        String pendingId = isRetry ? existingPendingId : opTag;
        String payIdem =
                existingPayIdem != null
                        ? existingPayIdem
                        : ("jobs_pay:" + uuid + ":" + opTag + ":" + minor);
        if (!taxSettings.enabled()) {
            return fireUntaxed(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
        }
        if (!resolveServices() || incomeService == null) {
            if (currencyService != null && controlPlaneService != null) {
                logger.warning(
                        "jobs_pay queued: JobsDailyIncomeService missing player="
                                + name
                                + " minor="
                                + minor);
                remember("QUEUE missing-income player=" + name + " minor=" + minor);
            } else {
                logger.warning(
                        "jobs_pay queued: CurrencyService/ControlPlaneService missing player="
                                + name
                                + " minor="
                                + minor);
                remember("QUEUE missing-services player=" + name + " minor=" + minor);
            }
            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
            return CompletableFuture.completedFuture(null);
        }
        return chains.compute(
                uuid,
                (id, prev) -> {
                    CompletableFuture<Void> base =
                            prev == null ? CompletableFuture.completedFuture(null) : prev;
                    return base.handle((ok, err) -> null)
                            .thenCompose(
                                    ignored ->
                                            settleOne(
                                                    uuid,
                                                    name,
                                                    minor,
                                                    pendingId,
                                                    payIdem,
                                                    opTag,
                                                    isRetry));
                });
    }

    private void queueFailedPay(
            UUID uuid,
            String name,
            long minor,
            String pendingId,
            String payIdem,
            String opTag,
            boolean isRetry) {
        boolean saved =
                pendingLedger.savePay(
                        new JobsPendingLedger.PendingPay(
                                pendingId, uuid, name, minor, payIdem, opTag));
        if (!saved && !isRetry) {
            accumulator.markFailed(uuid, minor);
        }
    }

    private void retryPending() {
        if (!resolveServices() || controlPlaneService == null) {
            return;
        }
        ControlPlaneService.StatusResult status = controlPlaneService.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        for (JobsPendingLedger.PendingPay pay : pendingLedger.listPays()) {
            String token = "pay:" + pay.id();
            if (!retryingIds.add(token)) {
                continue;
            }
            settleWithKeys(
                            pay.playerId(),
                            pay.name(),
                            pay.minor(),
                            pay.id(),
                            pay.idemKey(),
                            pay.taxBaseKey())
                    .whenComplete((ok, err) -> retryingIds.remove(token));
        }
        for (JobsPendingLedger.PendingTax tax : pendingLedger.listTaxes()) {
            String token = "tax:" + tax.id();
            if (!retryingIds.add(token)) {
                continue;
            }
            inFlightTaxes.put(tax.id(), tax);
            splitTax(ctx, tax).whenComplete((ok, err) -> retryingIds.remove(token));
        }
    }

    private CompletableFuture<Void> settleOne(
            UUID uuid,
            String name,
            long minor,
            String pendingId,
            String payIdem,
            String opTag,
            boolean isRetry) {
        JobsDailyIncomeService income = incomeService;
        ControlPlaneService control = controlPlaneService;
        if (income == null || control == null || currencyService == null) {
            logger.warning("jobs_pay queued: services missing player=" + name + " minor=" + minor);
            remember("QUEUE missing-services player=" + name + " minor=" + minor);
            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
            return CompletableFuture.completedFuture(null);
        }
        ControlPlaneService.StatusResult status = control.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            logger.warning(
                    "jobs_pay queued: core not ACTIVE player="
                            + name
                            + " state="
                            + status.localState());
            remember("QUEUE not-active player=" + name + " minor=" + minor);
            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
            return CompletableFuture.completedFuture(null);
        }
        ControlContext ctx = status.adoptedContext().get();
        String playerId = uuid.toString();
        String day = income.dayKey(Instant.now());
        return income.apply(playerId, day, minor, before -> taxSettings.taxOn(before, minor))
                .thenCompose(
                        applied ->
                                collectAfterRecord(
                                        ctx,
                                        uuid,
                                        name,
                                        playerId,
                                        day,
                                        minor,
                                        pendingId,
                                        payIdem,
                                        opTag,
                                        isRetry,
                                        applied))
                .exceptionally(
                        err -> {
                            logger.log(
                                    Level.WARNING,
                                    "jobs_pay tax failed player=" + name + " minor=" + minor,
                                    err);
                            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
                            return null;
                        });
    }

    private CompletableFuture<Void> collectAfterRecord(
            ControlContext ctx,
            UUID uuid,
            String name,
            String playerId,
            String day,
            long gross,
            String pendingId,
            String payIdem,
            String opTag,
            boolean isRetry,
            JobsDailyIncomeService.Applied applied) {
        long tax = applied.taxDeltaMinor();
        long treasury = taxSettings.treasuryOf(tax);
        long burn = taxSettings.burnOf(tax);
        if (treasury > 0L && uuid.equals(taxSettings.treasuryId())) {
            logger.warning("jobs tax treasury uuid equals player; burning full tax player=" + name);
            burn = tax;
            treasury = 0L;
        }
        long treasuryPay = treasury;
        long burnPay = burn;
        return postJobsPay(ctx, uuid, name, gross, tax, treasuryPay, burnPay, payIdem)
                .thenCompose(
                        paid -> {
                            if (!paid) {
                                queueFailedPay(
                                        uuid, name, gross, pendingId, payIdem, opTag, isRetry);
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
                            if (isRetry && (treasuryPay == 0L && burnPay == 0L)) {
                                pendingLedger.removePay(pendingId);
                            }
                            if (treasuryPay == 0L && burnPay == 0L) {
                                return CompletableFuture.completedFuture(true);
                            }
                            String treasuryKey =
                                    "jobs_tax_treasury:" + uuid + ":" + opTag + ":" + treasuryPay;
                            String burnKey = "jobs_tax_burn:" + uuid + ":" + opTag + ":" + burnPay;
                            JobsPendingLedger.PendingTax pendingTax =
                                    new JobsPendingLedger.PendingTax(
                                            opTag,
                                            uuid,
                                            name,
                                            treasuryPay,
                                            burnPay,
                                            treasuryKey,
                                            burnKey,
                                            treasuryPay <= 0L,
                                            burnPay <= 0L);
                            // BUG-046: the tax row must be durable BEFORE the first tax leg moves
                            // money, in the same atomic replace that drops the gross pay row.
                            boolean taxPersisted =
                                    taxSettlement.beginAfterGross(pendingId, pendingTax);
                            if (!taxPersisted) {
                                logger.warning(
                                        "jobs_tax pending not yet persisted player="
                                                + name
                                                + " tax="
                                                + tax
                                                + " (in-memory, retried on the next leg save)");
                                remember("TAX-PERSIST-RETRY player=" + name + " tax=" + tax);
                            }
                            inFlightTaxes.put(opTag, pendingTax);
                            return taxSettlement
                                    .split(
                                            pendingTax,
                                            () ->
                                                    transferTreasury(
                                                            ctx,
                                                            uuid,
                                                            name,
                                                            treasuryPay,
                                                            treasuryKey),
                                            () -> sinkBurn(ctx, uuid, name, burnPay, burnKey))
                                    .thenApply(
                                            result -> {
                                                inFlightTaxes.remove(pendingTax.id());
                                                String line =
                                                        "TAX player="
                                                                + name
                                                                + " treasury="
                                                                + treasuryPay
                                                                + " treasuryOk="
                                                                + result.treasuryOk()
                                                                + " burn="
                                                                + burnPay
                                                                + " burnOk="
                                                                + result.burnOk();
                                                if (result.allOk()) {
                                                    if (logSuccess) {
                                                        logger.info("jobs_tax " + line);
                                                    } else {
                                                        logger.fine("jobs_tax " + line);
                                                    }
                                                } else {
                                                    logger.warning(
                                                            "jobs_tax "
                                                                    + line
                                                                    + " (queued for retry)");
                                                }
                                                remember(line);
                                                return true;
                                            });
                        })
                .thenAccept(
                        paid -> {
                            if (Boolean.TRUE.equals(paid)) {
                                notifyCrossed(uuid, applied.grossBeforeMinor(), applied.grossAfterMinor());
                            }
                        });
    }

    private CompletableFuture<Void> fireUntaxed(
            UUID uuid,
            String name,
            long minor,
            String pendingId,
            String payIdem,
            String opTag,
            boolean isRetry) {
        if (!resolveServices()) {
            logger.warning(
                    "jobs_pay queued: CurrencyService/ControlPlaneService missing player="
                            + name
                            + " minor="
                            + minor);
            remember("QUEUE missing-services player=" + name + " minor=" + minor);
            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
            return CompletableFuture.completedFuture(null);
        }
        ControlPlaneService.StatusResult status = controlPlaneService.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            logger.warning(
                    "jobs_pay queued: core not ACTIVE player="
                            + name
                            + " state="
                            + status.localState());
            remember("QUEUE not-active player=" + name + " minor=" + minor);
            queueFailedPay(uuid, name, minor, pendingId, payIdem, opTag, isRetry);
            return CompletableFuture.completedFuture(null);
        }
        return postJobsPay(status.adoptedContext().get(), uuid, name, minor, -1L, 0L, 0L, payIdem)
                .thenAccept(
                        paid -> {
                            if (Boolean.TRUE.equals(paid)) {
                                if (isRetry) {
                                    pendingLedger.removePay(pendingId);
                                }
                            } else {
                                queueFailedPay(
                                        uuid, name, minor, pendingId, payIdem, opTag, isRetry);
                            }
                        });
    }

    /**
     * @param tax minor tax, or {@code -1} when tax is disabled and the log stays in the old shape
     */
    private CompletableFuture<Boolean> postJobsPay(
            ControlContext ctx,
            UUID uuid,
            String name,
            long minor,
            long tax,
            long treasury,
            long burn,
            String idemKey) {
        CurrencyService currency = currencyService;
        if (currency == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        IdempotencyKey key = new IdempotencyKey(idemKey);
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

    private CompletableFuture<Boolean> splitTax(
            ControlContext ctx, JobsPendingLedger.PendingTax tax) {
        return taxSettlement
                .split(
                        tax,
                        () ->
                                transferTreasury(
                                        ctx,
                                        tax.playerId(),
                                        tax.name(),
                                        tax.treasuryMinor(),
                                        tax.treasuryIdemKey()),
                        () ->
                                sinkBurn(
                                        ctx,
                                        tax.playerId(),
                                        tax.name(),
                                        tax.burnMinor(),
                                        tax.burnIdemKey()))
                .thenApply(
                        result -> {
                            inFlightTaxes.remove(tax.id());
                            String line =
                                    "TAX player="
                                            + tax.name()
                                            + " treasury="
                                            + tax.treasuryMinor()
                                            + " treasuryOk="
                                            + result.treasuryOk()
                                            + " burn="
                                            + tax.burnMinor()
                                            + " burnOk="
                                            + result.burnOk();
                            if (result.allOk()) {
                                if (logSuccess) {
                                    logger.info("jobs_tax " + line);
                                } else {
                                    logger.fine("jobs_tax " + line);
                                }
                            } else {
                                logger.warning("jobs_tax " + line + " (queued for retry)");
                            }
                            remember(line);
                            return result.allOk();
                        });
    }

    private CompletableFuture<Boolean> transferTreasury(
            ControlContext ctx, UUID player, String name, long amount, String idemKey) {
        CurrencyService currency = currencyService;
        if (currency == null) {
            return CompletableFuture.completedFuture(false);
        }
        IdempotencyKey key = new IdempotencyKey(idemKey);
        return currency
                .transferAsync(
                        new CurrencyService.TransferRequest(
                                key,
                                new PlayerId(player.toString()),
                                new PlayerId(taxSettings.treasuryId().toString()),
                                Money.ofMinor(currencyId, amount),
                                ctx,
                                REASON_TREASURY))
                .handle((result, err) -> posted(result, err, "treasury", name, amount));
    }

    private CompletableFuture<Boolean> sinkBurn(
            ControlContext ctx, UUID player, String name, long amount, String idemKey) {
        CurrencyService currency = currencyService;
        if (currency == null) {
            return CompletableFuture.completedFuture(false);
        }
        IdempotencyKey key = new IdempotencyKey(idemKey);
        return currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                key,
                                new PlayerId(player.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, amount),
                                ctx,
                                REASON_BURN))
                .handle((result, err) -> posted(result, err, "burn", name, amount));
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
