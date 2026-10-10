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
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.UUID;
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
 */
public final class JobsPaymentBridgeListener implements Listener {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final int RECENT_LIMIT = 32;

    private final JavaPlugin plugin;
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final String reason;
    private final boolean logSuccess;
    private final long reconcileDelayTicks;
    private final JobsPayAccumulator accumulator = new JobsPayAccumulator();
    private final AtomicLong seq = new AtomicLong();
    private final Deque<String> recent = new ArrayDeque<>();
    private volatile CurrencyService currencyService;
    private volatile ControlPlaneService controlPlaneService;
    private int flushTaskId = -1;

    public JobsPaymentBridgeListener(
            JavaPlugin plugin,
            CurrencyId currencyId,
            int currencyScale,
            String reason,
            boolean logSuccess,
            long reconcileDelayTicks) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.logSuccess = logSuccess;
        this.reconcileDelayTicks = Math.max(1L, reconcileDelayTicks);
        resolveServices();
    }

    public Deque<String> recent() {
        return recent;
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
            postSource(drain.playerId(), drain.name(), drain.minor());
        }
    }

    private void reconcileBatch(UUID uuid, String name, long batchMinor) {
        long remainder = accumulator.remainderAfterBatch(uuid, batchMinor);
        if (remainder > 0L) {
            postSource(uuid, name, remainder);
        }
    }

    private void postSource(UUID uuid, String name, long minor) {
        if (minor <= 0L) {
            return;
        }
        if (!resolveServices()) {
            logger.warning(
                    "jobs_pay dropped: CurrencyService/ControlPlaneService missing player="
                            + name
                            + " minor="
                            + minor);
            remember("DROP missing-services player=" + name + " minor=" + minor);
            return;
        }

        ControlPlaneService.StatusResult status = controlPlaneService.status();
        if (status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            logger.warning(
                    "jobs_pay dropped: core not ACTIVE player="
                            + name
                            + " state="
                            + status.localState());
            remember("DROP not-active player=" + name + " minor=" + minor);
            return;
        }
        ControlContext ctx = status.adoptedContext().get();

        long n = seq.incrementAndGet();
        IdempotencyKey key =
                new IdempotencyKey(
                        "jobs_pay:" + uuid + ":" + n + ":" + minor + ":" + System.nanoTime());
        CurrencyService.PostingRequest request =
                new CurrencyService.PostingRequest(
                        key,
                        new PlayerId(uuid.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        ctx,
                        reason);

        currencyService
                .postSourceRewardAsync(request)
                .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(
                                        Level.WARNING,
                                        "jobs_pay async failed player=" + name + " minor=" + minor,
                                        error);
                                remember("FAIL player=" + name + " minor=" + minor + " err=" + error);
                                return;
                            }
                            if (result.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "jobs_pay errorCode="
                                                + result.errorCode()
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
                                                + result.errorCode());
                                return;
                            }
                            String line =
                                    "OK player="
                                            + name
                                            + " minor="
                                            + minor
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
                        });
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
        if (currencyService != null && controlPlaneService != null) {
            return true;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return false;
        }
        currencyService = currencyRsp.getProvider();
        controlPlaneService = controlRsp.getProvider();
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
