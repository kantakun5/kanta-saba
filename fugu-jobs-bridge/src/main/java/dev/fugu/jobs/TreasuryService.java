package dev.fugu.jobs;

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
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Server treasury visibility and zero-inflation redemption service (B-180, Option 1-C).
 *
 * <p>Invariant: EVERY payout strictly moves existing funds out of {@code treasuryId} via {@link
 * CurrencyService#transferAsync} or burns via {@link CurrencyService#postSinkChargeAsync}. This
 * service NEVER mints new coins.
 */
public final class TreasuryService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(TOKYO);
    private static final long BOOST_NOTICE_COOLDOWN_MS = 45_000L;

    public record OnlineRecipient(UUID uuid, String name) {}

    public record ActionOutcome(boolean ok, String message, long transferredMinor, int count) {}

    interface RuntimePort {
        boolean isEnabled();

        void scheduleSync(Runnable task);

        void scheduleAsync(Runnable task);

        CurrencyService currencyService();

        ControlPlaneService controlPlaneService();

        List<OnlineRecipient> onlinePlayers();

        void sendPlayer(UUID playerId, String message);

        void broadcast(String message);

        Logger logger();
    }

    private final RuntimePort runtime;
    private final CurrencyId currencyId;
    private final JobsTaxSettings taxSettings;
    private final TreasurySettings treasurySettings;
    private final TreasuryStateStore stateStore;
    private final LongSupplier clockMs;
    private final AtomicBoolean payoutInFlight = new AtomicBoolean(false);
    private final AtomicLong runSeq = new AtomicLong();
    private final Map<UUID, Long> lastBoostNoticeMs = new ConcurrentHashMap<>();
    private int autoTaskId = -1;

    public TreasuryService(
            JavaPlugin plugin,
            CurrencyId currencyId,
            JobsTaxSettings taxSettings,
            TreasurySettings treasurySettings,
            TreasuryStateStore stateStore) {
        this(
                new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")),
                currencyId,
                taxSettings,
                treasurySettings,
                stateStore,
                System::currentTimeMillis);
    }

    TreasuryService(
            RuntimePort runtime,
            CurrencyId currencyId,
            JobsTaxSettings taxSettings,
            TreasurySettings treasurySettings,
            TreasuryStateStore stateStore,
            LongSupplier clockMs) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.taxSettings = Objects.requireNonNull(taxSettings, "taxSettings");
        this.treasurySettings = Objects.requireNonNull(treasurySettings, "treasurySettings");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    public TreasurySettings settings() {
        return treasurySettings;
    }

    public TreasuryStateStore stateStore() {
        return stateStore;
    }

    public int scale() {
        return taxSettings.scale();
    }

    public void startAutoTriggerTask(JavaPlugin plugin) {
        if (plugin == null) {
            return;
        }
        autoTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::checkAutoTrigger, 20L * 60, 20L * 60)
                        .getTaskId();
    }

    public void stop() {
        if (autoTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(autoTaskId);
            autoTaskId = -1;
        }
        stateStore.save();
    }

    public Optional<TreasuryStateStore.ActiveBoost> activeBoost() {
        return stateStore.activeBoost(clockMs.getAsLong());
    }

    /** Reads treasury balance off the calling thread (safe for /tax and /treasury). */
    public CompletableFuture<OptionalLong> readBalanceAsync() {
        CompletableFuture<OptionalLong> out = new CompletableFuture<>();
        try {
            runtime.scheduleAsync(() -> out.complete(readBalanceSync()));
        } catch (RuntimeException ex) {
            out.complete(OptionalLong.empty());
        }
        return out;
    }

    /** Blocking read for async workers / unit tests. Never call on the Bukkit main thread. */
    public OptionalLong readBalanceSync() {
        CurrencyService currency = runtime.currencyService();
        Optional<ControlContext> ctx = activeContext();
        if (currency == null || ctx.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            CurrencyService.BalanceResult res =
                    currency.getBalance(
                            new CurrencyService.BalanceRequest(
                                    new PlayerId(taxSettings.treasuryId().toString()),
                                    currencyId,
                                    ctx.get()));
            if (res == null || res.errorCode() != FuguErrorCode.OK || res.balance().isEmpty()) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(Math.max(0L, res.balance().get().amountMinor()));
        } catch (RuntimeException ex) {
            runtime.logger().log(Level.FINE, "treasury balance read failed", ex);
            return OptionalLong.empty();
        }
    }

    public List<String> buildStatusLines(OptionalLong balanceOpt, boolean isAdmin) {
        int scale = scale();
        List<String> lines = new ArrayList<>();
        lines.add("§6=== サーバー国庫（税収プール・ゼロインフレ還元） ===");
        if (balanceOpt != null && balanceOpt.isPresent()) {
            long bal = balanceOpt.getAsLong();
            long goal = treasurySettings.goalMinor();
            String gauge = TreasuryStateStore.formatGauge(bal, goal, 10);
            lines.add(
                    "§e国庫残高: §f"
                            + JobsTaxMessages.coins(bal, scale)
                            + " §7/ 目標 "
                            + JobsTaxMessages.coins(goal, scale)
                            + " ふぐコイン §a"
                            + gauge);
        } else {
            lines.add("§e国庫残高: §7取得中（FuguCore 接続待機）");
        }

        long now = clockMs.getAsLong();
        Optional<TreasuryStateStore.ActiveBoost> boostOpt = stateStore.activeBoost(now);
        if (boostOpt.isPresent()) {
            TreasuryStateStore.ActiveBoost b = boostOpt.get();
            lines.add(
                    "§a★ 国庫ブースト発動中: §fJobs報酬 +"
                            + JobsBracketTax.percent(b.bonusBps())
                            + " §7（残り予算 "
                            + JobsTaxMessages.coins(b.remainingMinor(), scale)
                            + " / 残り "
                            + b.remainingMinutes(now)
                            + "分）");
        } else {
            lines.add("§7国庫ブースト: 現在停止中");
        }

        TreasuryStateStore.AutoTriggerState auto = stateStore.autoState();
        if (auto.enabled()) {
            lines.add(
                    "§b自動還元: §aON§7（残高 "
                            + JobsTaxMessages.coins(auto.thresholdMinor(), scale)
                            + " 到達で "
                            + auto.mode().label()
                            + "）");
        }

        lines.add("§7" + JobsTaxMessages.serverTaxSummaryLine());

        List<TreasuryStateStore.RedemptionRecord> recent = stateStore.recentRedemptions(3);
        if (recent.isEmpty()) {
            lines.add("§7直近の還元履歴: まだありません");
        } else {
            lines.add("§e直近の還元履歴（/treasury history で全件表示）:");
            for (TreasuryStateStore.RedemptionRecord r : recent) {
                lines.add("§7  " + formatHistoryRow(r, scale));
            }
        }
        if (isAdmin) {
            lines.add("§8管理: /treasury dividend <額> | boost [予算] [%] [分] | boost stop | grant <人> <額> [理由] | burn <額> | auto <on|off>");
        }
        return lines;
    }

    public List<String> buildHistoryLines(int limit) {
        int scale = scale();
        List<TreasuryStateStore.RedemptionRecord> list =
                stateStore.recentRedemptions(Math.max(1, Math.min(20, limit)));
        List<String> lines = new ArrayList<>();
        lines.add("§6=== 国庫還元履歴（最新 " + list.size() + " 件） ===");
        if (list.isEmpty()) {
            lines.add("§7還元履歴はまだありません");
            return lines;
        }
        for (TreasuryStateStore.RedemptionRecord r : list) {
            lines.add("§f" + formatHistoryRow(r, scale));
        }
        return lines;
    }

    public static String formatHistoryRow(TreasuryStateStore.RedemptionRecord r, int scale) {
        String when = r.atMs() > 0L ? TIME_FMT.format(Instant.ofEpochMilli(r.atMs())) : "--/-- --:--";
        String modeLabel =
                switch (r.mode()) {
                    case "DIVIDEND" -> "配当";
                    case "BOOST" -> "ブースト";
                    case "EVENT" -> "イベント還元";
                    case "BURN" -> "国庫焼却";
                    default -> r.mode();
                };
        String amt = JobsTaxMessages.coins(r.amountMinor(), scale);
        String suffix = (r.detail() == null || r.detail().isBlank()) ? "" : " — " + r.detail();
        return "[" + when + "] " + modeLabel + " " + amt + " コイン" + suffix;
    }

    /**
     * Mode A: Equal zero-inflation dividend transfer from treasury to all online non-treasury
     * players.
     */
    public CompletableFuture<ActionOutcome> executeDividend(String actorName, long requestedTotalMinor) {
        if (requestedTotalMinor <= 0L) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "配当額は正の金額を指定してください", 0L, 0));
        }
        List<OnlineRecipient> targets =
                runtime.onlinePlayers().stream()
                        .filter(p -> p != null && p.uuid() != null && !p.uuid().equals(taxSettings.treasuryId()))
                        .toList();
        if (targets.isEmpty()) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "オンラインの対象プレイヤーがいません", 0L, 0));
        }
        long perPlayer = requestedTotalMinor / targets.size();
        if (perPlayer <= 0L) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "1人あたりの配当額が 0 になるため実行できません", 0L, 0));
        }
        long effectiveTotal = Math.multiplyExact(perPlayer, targets.size());
        if (!payoutInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "別の国庫還元が実行中です。完了を待ってください", 0L, 0));
        }
        CompletableFuture<ActionOutcome> out = new CompletableFuture<>();
        try {
            runtime.scheduleAsync(
                () -> {
                    try {
                        CurrencyService currency = runtime.currencyService();
                        Optional<ControlContext> ctxOpt = activeContext();
                        if (currency == null || ctxOpt.isEmpty()) {
                            payoutInFlight.set(false);
                            out.complete(new ActionOutcome(false, "FuguCore が ACTIVE ではないため実行できません", 0L, 0));
                            return;
                        }
                        OptionalLong balOpt = readBalanceSync();
                        if (balOpt.isEmpty() || balOpt.getAsLong() < effectiveTotal) {
                            long have = balOpt.orElse(0L);
                            payoutInFlight.set(false);
                            out.complete(
                                    new ActionOutcome(
                                            false,
                                            "国庫残高不足（現在 "
                                                    + JobsTaxMessages.coins(have, scale())
                                                    + " / 必要 "
                                                    + JobsTaxMessages.coins(effectiveTotal, scale())
                                                    + " ふぐコイン）",
                                            0L,
                                            0));
                            return;
                        }
                        ControlContext ctx = ctxOpt.get();
                        String runId = clockMs.getAsLong() + "-" + runSeq.incrementAndGet();
                        List<CompletableFuture<Boolean>> futs = new ArrayList<>(targets.size());
                        for (OnlineRecipient r : targets) {
                            CompletableFuture<Boolean> f =
                                    currency
                                            .transferAsync(
                                                    new CurrencyService.TransferRequest(
                                                            new IdempotencyKey("treasury-div-" + runId + "-" + r.uuid()),
                                                            new PlayerId(taxSettings.treasuryId().toString()),
                                                            new PlayerId(r.uuid().toString()),
                                                            Money.ofMinor(currencyId, perPlayer),
                                                            ctx,
                                                            "treasury_dividend"))
                                            .handle(
                                                    (res, err) -> {
                                                        boolean ok =
                                                                err == null
                                                                        && res != null
                                                                        && res.errorCode() == FuguErrorCode.OK;
                                                        if (ok) {
                                                            runtime.scheduleSync(
                                                                    () ->
                                                                            runtime.sendPlayer(
                                                                                    r.uuid(),
                                                                                    "§6[国庫配当] §a+"
                                                                                            + JobsTaxMessages.coins(perPlayer, scale())
                                                                                            + " ふぐコインを受け取りました！"));
                                                        }
                                                        return ok;
                                                    });
                            futs.add(f);
                        }
                        CompletableFuture.allOf(futs.toArray(new CompletableFuture[0]))
                                .whenComplete(
                                        (v, err) -> {
                                            try {
                                                int okCount = 0;
                                                for (CompletableFuture<Boolean> f : futs) {
                                                    if (Boolean.TRUE.equals(f.getNow(false))) {
                                                        okCount++;
                                                    }
                                                }
                                                long paidTotal = Math.multiplyExact(perPlayer, okCount);
                                                if (okCount <= 0) {
                                                    out.complete(
                                                            new ActionOutcome(false, "国庫配当の送金に失敗しました", 0L, 0));
                                                    return;
                                                }
                                                String detail =
                                                        okCount
                                                                + "名へ各 "
                                                                + JobsTaxMessages.coins(perPlayer, scale())
                                                                + " コイン";
                                                stateStore.recordRedemption(
                                                        clockMs.getAsLong(),
                                                        "DIVIDEND",
                                                        paidTotal,
                                                        detail,
                                                        actorName);
                                                String msg =
                                                        "§6[国庫配当] §eオンライン "
                                                                + okCount
                                                                + " 名へ 1人あたり §a"
                                                                + JobsTaxMessages.coins(perPlayer, scale())
                                                                + " ふぐコイン§eを国庫から還元しました！（総額 "
                                                                + JobsTaxMessages.coins(paidTotal, scale())
                                                                + "）";
                                                runtime.scheduleSync(() -> runtime.broadcast(msg));
                                                out.complete(new ActionOutcome(true, msg, paidTotal, okCount));
                                            } finally {
                                                payoutInFlight.set(false);
                                            }
                                        });
                    } catch (RuntimeException ex) {
                        payoutInFlight.set(false);
                        runtime.logger().log(Level.WARNING, "treasury dividend failed", ex);
                        out.complete(new ActionOutcome(false, "国庫配当処理中にエラーが発生しました", 0L, 0));
                    }
                });
        } catch (RuntimeException ex) {
            payoutInFlight.set(false);
            out.complete(new ActionOutcome(false, "国庫配当処理の起動に失敗しました", 0L, 0));
        }
        return out;
    }

    /**
     * Mode B: Budget-capped Jobs cashback boost funded strictly via {@code transferAsync} from
     * treasury to active workers (zero coin minting).
     */
    public CompletableFuture<ActionOutcome> activateBoost(
            String actorName, long budgetMinor, int bonusBps, int durationMinutes) {
        if (budgetMinor <= 0L) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "予算は正の金額を指定してください", 0L, 0));
        }
        if (bonusBps < 100 || bonusBps > treasurySettings.maxBoostBonusBps()) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(
                            false,
                            "倍率は 1% 〜 " + JobsBracketTax.percent(treasurySettings.maxBoostBonusBps()) + " の範囲で指定してください",
                            0L,
                            0));
        }
        if (durationMinutes < 1 || durationMinutes > treasurySettings.maxBoostDurationMinutes()) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(
                            false,
                            "時間は 1 〜 " + treasurySettings.maxBoostDurationMinutes() + " 分の範囲で指定してください",
                            0L,
                            0));
        }
        CompletableFuture<ActionOutcome> out = new CompletableFuture<>();
        runtime.scheduleAsync(
                () -> {
                    try {
                        if (activeContext().isEmpty() || runtime.currencyService() == null) {
                            out.complete(new ActionOutcome(false, "FuguCore が ACTIVE ではないため開始できません", 0L, 0));
                            return;
                        }
                        OptionalLong balOpt = readBalanceSync();
                        if (balOpt.isEmpty() || balOpt.getAsLong() < budgetMinor) {
                            long have = balOpt.orElse(0L);
                            out.complete(
                                    new ActionOutcome(
                                            false,
                                            "国庫残高不足（現在 "
                                                    + JobsTaxMessages.coins(have, scale())
                                                    + " / 予算 "
                                                    + JobsTaxMessages.coins(budgetMinor, scale())
                                                    + " ふぐコイン）",
                                            0L,
                                            0));
                            return;
                        }
                        long startMs = clockMs.getAsLong();
                        String boostId = "boost-" + startMs + "-" + runSeq.incrementAndGet();
                        Optional<TreasuryStateStore.ActiveBoost> started =
                                stateStore.tryStartBoostIfIdle(
                                        boostId,
                                        bonusBps,
                                        budgetMinor,
                                        startMs,
                                        durationMinutes * 60_000L,
                                        actorName);
                        if (started.isEmpty()) {
                            out.complete(
                                    new ActionOutcome(
                                            false,
                                            "すでに国庫ブースト発動中です（終了するには /treasury boost stop）",
                                            0L,
                                            0));
                            return;
                        }
                        String detail =
                                "Jobs +"
                                        + JobsBracketTax.percent(bonusBps)
                                        + " / "
                                        + durationMinutes
                                        + "分間（上限予算）";
                        stateStore.recordRedemption(startMs, "BOOST", budgetMinor, detail, actorName);
                        String msg =
                                "§6[国庫ブースト] §a"
                                        + durationMinutes
                                        + "分間 Jobs報酬 +"
                                        + JobsBracketTax.percent(bonusBps)
                                        + " 還元発動！§e（国庫予算 "
                                        + JobsTaxMessages.coins(budgetMinor, scale())
                                        + " ふぐコイン / ゼロインフレ還元）";
                        runtime.scheduleSync(() -> runtime.broadcast(msg));
                        out.complete(new ActionOutcome(true, msg, budgetMinor, 1));
                    } catch (RuntimeException ex) {
                        runtime.logger().log(Level.WARNING, "treasury boost start failed", ex);
                        out.complete(new ActionOutcome(false, "国庫ブースト開始に失敗しました", 0L, 0));
                    }
                });
        return out;
    }

    public ActionOutcome stopBoost(String actorName) {
        Optional<TreasuryStateStore.ActiveBoost> prev = stateStore.stopBoost();
        if (prev.isEmpty()) {
            return new ActionOutcome(false, "発動中の国庫ブーストはありません", 0L, 0);
        }
        TreasuryStateStore.ActiveBoost b = prev.get();
        String msg =
                "§6[国庫ブースト] §eブーストを終了しました（還元実績 "
                        + JobsTaxMessages.coins(b.spentMinor(), scale())
                        + " / 予算 "
                        + JobsTaxMessages.coins(b.budgetMinor(), scale())
                        + " ふぐコイン、残額は国庫に保持）";
        runtime.scheduleSync(() -> runtime.broadcast(msg));
        return new ActionOutcome(true, msg, b.spentMinor(), 1);
    }

    /**
     * Called after a player's Jobs payout commits. Transfers cashback bonus directly from treasury
     * to the player up to the active boost budget (strictly zero-inflation).
     */
    public CompletableFuture<Long> tryApplyJobsBoost(
            UUID playerId, String playerName, long grossMinor, ControlContext ctx) {
        if (playerId == null
                || grossMinor <= 0L
                || ctx == null
                || playerId.equals(taxSettings.treasuryId())) {
            return CompletableFuture.completedFuture(0L);
        }
        long now = clockMs.getAsLong();
        Optional<TreasuryStateStore.ActiveBoost> boostOpt = stateStore.activeBoost(now);
        if (boostOpt.isEmpty()) {
            return CompletableFuture.completedFuture(0L);
        }
        CurrencyService currency = runtime.currencyService();
        if (currency == null) {
            return CompletableFuture.completedFuture(0L);
        }
        long want = JobsBracketTax.floorBps(grossMinor, boostOpt.get().bonusBps());
        if (want <= 0L) {
            return CompletableFuture.completedFuture(0L);
        }
        TreasuryStateStore.ReserveResult res = stateStore.reserveBoostBonus(want, now);
        if (res.reservedMinor() <= 0L) {
            return CompletableFuture.completedFuture(0L);
        }
        long award = res.reservedMinor();
        String key =
                "treasury-boost-"
                        + res.boostId()
                        + "-"
                        + playerId
                        + "-"
                        + runSeq.incrementAndGet();
        return currency
                .transferAsync(
                        new CurrencyService.TransferRequest(
                                new IdempotencyKey(key),
                                new PlayerId(taxSettings.treasuryId().toString()),
                                new PlayerId(playerId.toString()),
                                Money.ofMinor(currencyId, award),
                                ctx,
                                "treasury_jobs_boost"))
                .handle(
                        (post, err) -> {
                            boolean ok =
                                    err == null
                                            && post != null
                                            && post.errorCode() == FuguErrorCode.OK;
                            if (!ok) {
                                stateStore.refundBoostBonus(res.boostId(), award);
                                if (post != null
                                        && post.errorCode() == FuguErrorCode.VALIDATION_FAILED) {
                                    if (stateStore.stopBoostIfId(res.boostId()).isPresent()) {
                                        runtime.scheduleSync(
                                                () ->
                                                        runtime.broadcast(
                                                                "§6[国庫ブースト] §e国庫残高を使い切ったため還元ブーストを終了しました"));
                                    }
                                }
                                return 0L;
                            }
                            maybeNotifyBoostedPlayer(playerId, award, res.remainingAfterMinor());
                            if (res.exhaustedNow()) {
                                runtime.scheduleSync(
                                        () ->
                                                runtime.broadcast(
                                                        "§6[国庫ブースト] §a還元予算を全額配布しました！ご利用ありがとうございました"));
                            }
                            return award;
                        });
    }

    private void maybeNotifyBoostedPlayer(UUID playerId, long awardMinor, long remainingAfterMinor) {
        long now = clockMs.getAsLong();
        Long prev = lastBoostNoticeMs.get(playerId);
        if (prev != null && now - prev < BOOST_NOTICE_COOLDOWN_MS) {
            return;
        }
        lastBoostNoticeMs.put(playerId, now);
        String msg =
                "§a[国庫ブースト] §f+"
                        + JobsTaxMessages.coins(awardMinor, scale())
                        + " ふぐコイン還元！§7（残りプール "
                        + JobsTaxMessages.coins(remainingAfterMinor, scale())
                        + "）";
        runtime.scheduleSync(() -> runtime.sendPlayer(playerId, msg));
    }

    /** Mode C1: Zero-inflation treasury transfer for event prize or special allocation. */
    public CompletableFuture<ActionOutcome> executeGrant(
            String actorName, UUID targetId, String targetName, long amountMinor, String note) {
        if (targetId == null || amountMinor <= 0L) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "対象と正の金額を指定してください", 0L, 0));
        }
        if (targetId.equals(taxSettings.treasuryId())) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "国庫口座自身には送金できません", 0L, 0));
        }
        if (!payoutInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "別の国庫還元が実行中です。完了を待ってください", 0L, 0));
        }
        AtomicBoolean released = new AtomicBoolean(false);
        Runnable release =
                () -> {
                    if (released.compareAndSet(false, true)) {
                        payoutInFlight.set(false);
                    }
                };
        String shownName = (targetName == null || targetName.isBlank()) ? targetId.toString() : targetName;
        String cleanNote = (note == null || note.isBlank()) ? "イベント還元" : note.trim();
        CompletableFuture<ActionOutcome> out = new CompletableFuture<>();
        try {
            runtime.scheduleAsync(
                    () -> {
                        boolean handedOff = false;
                        try {
                            CurrencyService currency = runtime.currencyService();
                            Optional<ControlContext> ctxOpt = activeContext();
                            if (currency == null || ctxOpt.isEmpty()) {
                                out.complete(new ActionOutcome(false, "FuguCore が ACTIVE ではないため実行できません", 0L, 0));
                                return;
                            }
                            OptionalLong balOpt = readBalanceSync();
                            if (balOpt.isEmpty() || balOpt.getAsLong() < amountMinor) {
                                long have = balOpt.orElse(0L);
                                out.complete(
                                        new ActionOutcome(
                                                false,
                                                "国庫残高不足（現在 "
                                                        + JobsTaxMessages.coins(have, scale())
                                                        + " / 必要 "
                                                        + JobsTaxMessages.coins(amountMinor, scale())
                                                        + " ふぐコイン）",
                                                0L,
                                                0));
                                return;
                            }
                            String key =
                                    "treasury-grant-"
                                            + clockMs.getAsLong()
                                            + "-"
                                            + runSeq.incrementAndGet();
                            currency
                                    .transferAsync(
                                            new CurrencyService.TransferRequest(
                                                    new IdempotencyKey(key),
                                                    new PlayerId(taxSettings.treasuryId().toString()),
                                                    new PlayerId(targetId.toString()),
                                                    Money.ofMinor(currencyId, amountMinor),
                                                    ctxOpt.get(),
                                                    "treasury_event_grant"))
                                    .whenComplete(
                                            (res, err) -> {
                                                try {
                                                    boolean ok =
                                                            err == null
                                                                    && res != null
                                                                    && res.errorCode() == FuguErrorCode.OK;
                                                    if (!ok) {
                                                        out.complete(new ActionOutcome(false, "国庫からの送金に失敗しました", 0L, 0));
                                                        return;
                                                    }
                                                    stateStore.recordRedemption(
                                                            clockMs.getAsLong(),
                                                            "EVENT",
                                                            amountMinor,
                                                            shownName + "（" + cleanNote + "）",
                                                            actorName);
                                                    String msg =
                                                            "§6[国庫還元] §f"
                                                                    + shownName
                                                                    + " §eへ国庫から §a"
                                                                    + JobsTaxMessages.coins(amountMinor, scale())
                                                                    + " ふぐコイン§eを支給しました（"
                                                                    + cleanNote
                                                                    + "）";
                                                    runtime.scheduleSync(() -> runtime.broadcast(msg));
                                                    out.complete(new ActionOutcome(true, msg, amountMinor, 1));
                                                } finally {
                                                    release.run();
                                                }
                                            });
                            handedOff = true;
                        } catch (RuntimeException ex) {
                            runtime.logger().log(Level.WARNING, "treasury grant failed", ex);
                            out.complete(new ActionOutcome(false, "国庫支給処理中にエラーが発生しました", 0L, 0));
                        } finally {
                            if (!handedOff) {
                                release.run();
                            }
                        }
                    });
        } catch (RuntimeException ex) {
            release.run();
            out.complete(new ActionOutcome(false, "国庫支給処理の起動に失敗しました", 0L, 0));
        }
        return out;
    }

    /** Mode C2: Deflationary treasury sink (burn to system:sink). */
    public CompletableFuture<ActionOutcome> executeBurn(String actorName, long amountMinor, String note) {
        if (amountMinor <= 0L) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "焼却額は正の金額を指定してください", 0L, 0));
        }
        if (!payoutInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "別の国庫還元が実行中です。完了を待ってください", 0L, 0));
        }
        AtomicBoolean released = new AtomicBoolean(false);
        Runnable release =
                () -> {
                    if (released.compareAndSet(false, true)) {
                        payoutInFlight.set(false);
                    }
                };
        String cleanNote = (note == null || note.isBlank()) ? "インフレ調整" : note.trim();
        CompletableFuture<ActionOutcome> out = new CompletableFuture<>();
        try {
            runtime.scheduleAsync(
                    () -> {
                        boolean handedOff = false;
                        try {
                            CurrencyService currency = runtime.currencyService();
                            Optional<ControlContext> ctxOpt = activeContext();
                            if (currency == null || ctxOpt.isEmpty()) {
                                out.complete(new ActionOutcome(false, "FuguCore が ACTIVE ではないため実行できません", 0L, 0));
                                return;
                            }
                            OptionalLong balOpt = readBalanceSync();
                            if (balOpt.isEmpty() || balOpt.getAsLong() < amountMinor) {
                                long have = balOpt.orElse(0L);
                                out.complete(
                                        new ActionOutcome(
                                                false,
                                                "国庫残高不足（現在 "
                                                        + JobsTaxMessages.coins(have, scale())
                                                        + " / 焼却 "
                                                        + JobsTaxMessages.coins(amountMinor, scale())
                                                        + " ふぐコイン）",
                                                0L,
                                                0));
                                return;
                            }
                            String key =
                                    "treasury-burn-"
                                            + clockMs.getAsLong()
                                            + "-"
                                            + runSeq.incrementAndGet();
                            currency
                                    .postSinkChargeAsync(
                                            new CurrencyService.PostingRequest(
                                                    new IdempotencyKey(key),
                                                    new PlayerId(taxSettings.treasuryId().toString()),
                                                    UNUSED_SINK,
                                                    Money.ofMinor(currencyId, amountMinor),
                                                    ctxOpt.get(),
                                                    "treasury_burn"))
                                    .whenComplete(
                                            (res, err) -> {
                                                try {
                                                    boolean ok =
                                                            err == null
                                                                    && res != null
                                                                    && res.errorCode() == FuguErrorCode.OK;
                                                    if (!ok) {
                                                        out.complete(new ActionOutcome(false, "国庫焼却に失敗しました", 0L, 0));
                                                        return;
                                                    }
                                                    stateStore.recordRedemption(
                                                            clockMs.getAsLong(),
                                                            "BURN",
                                                            amountMinor,
                                                            cleanNote,
                                                            actorName);
                                                    String msg =
                                                            "§6[国庫調整] §e国庫から "
                                                                    + JobsTaxMessages.coins(amountMinor, scale())
                                                                    + " ふぐコインを焼却しました（"
                                                                    + cleanNote
                                                                    + "）";
                                                    out.complete(new ActionOutcome(true, msg, amountMinor, 1));
                                                } finally {
                                                    release.run();
                                                }
                                            });
                            handedOff = true;
                        } catch (RuntimeException ex) {
                            runtime.logger().log(Level.WARNING, "treasury burn failed", ex);
                            out.complete(new ActionOutcome(false, "国庫焼却処理中にエラーが発生しました", 0L, 0));
                        } finally {
                            if (!handedOff) {
                                release.run();
                            }
                        }
                    });
        } catch (RuntimeException ex) {
            release.run();
            out.complete(new ActionOutcome(false, "国庫焼却処理の起動に失敗しました", 0L, 0));
        }
        return out;
    }

    /** Optional periodic auto-trigger when treasury reaches configured threshold + cooldown. */
    public void checkAutoTrigger() {
        boolean hasOnlinePlayers = !runtime.onlinePlayers().isEmpty();
        runtime.scheduleAsync(
                () -> {
                    TreasuryStateStore.AutoTriggerState auto = stateStore.autoState();
                    if (!auto.enabled()) {
                        return;
                    }
                    long now = clockMs.getAsLong();
                    long cooldownMs = treasurySettings.autoCooldownMinutes() * 60_000L;
                    if (auto.lastTriggeredAtMs() > 0L && now - auto.lastTriggeredAtMs() < cooldownMs) {
                        return;
                    }
                    if (auto.mode() == TreasurySettings.AutoMode.BOOST
                            && stateStore.activeBoost(now).isPresent()) {
                        return;
                    }
                    if (auto.mode() == TreasurySettings.AutoMode.DIVIDEND && !hasOnlinePlayers) {
                        return;
                    }
                    OptionalLong balOpt = readBalanceSync();
                    if (balOpt.isEmpty() || balOpt.getAsLong() < auto.thresholdMinor()) {
                        return;
                    }
                    long balance = balOpt.getAsLong();
                    TreasuryStateStore.AutoTriggerState latest = stateStore.autoState();
                    long triggerNow = clockMs.getAsLong();
                    if (!latest.enabled()
                            || (latest.lastTriggeredAtMs() > 0L
                                    && triggerNow - latest.lastTriggeredAtMs() < cooldownMs)) {
                        return;
                    }
                    if (latest.mode() == TreasurySettings.AutoMode.DIVIDEND) {
                        stateStore.markAutoTriggered(triggerNow);
                        runtime.scheduleSync(
                                () -> {
                                    if (!runtime.onlinePlayers().isEmpty()) {
                                        executeDividend(
                                                "auto",
                                                Math.min(balance, treasurySettings.defaultDividendMinor()));
                                    }
                                });
                    } else {
                        if (stateStore.activeBoost(triggerNow).isPresent()) {
                            return;
                        }
                        stateStore.markAutoTriggered(triggerNow);
                        activateBoost(
                                "auto",
                                Math.min(balance, treasurySettings.defaultBoostBudgetMinor()),
                                treasurySettings.defaultBoostBonusBps(),
                                treasurySettings.defaultBoostDurationMinutes());
                    }
                });
    }

    private Optional<ControlContext> activeContext() {
        ControlPlaneService control = runtime.controlPlaneService();
        if (control == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = control.status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;

        private BukkitRuntimePort(JavaPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean isEnabled() {
            return plugin.isEnabled();
        }

        @Override
        public void scheduleSync(Runnable task) {
            if (!plugin.isEnabled()) {
                return;
            }
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, task);
            }
        }

        @Override
        public void scheduleAsync(Runnable task) {
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public CurrencyService currencyService() {
            if (Bukkit.getServer() == null) {
                return null;
            }
            RegisteredServiceProvider<CurrencyService> rsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            return rsp == null ? null : rsp.getProvider();
        }

        @Override
        public ControlPlaneService controlPlaneService() {
            if (Bukkit.getServer() == null) {
                return null;
            }
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            return rsp == null ? null : rsp.getProvider();
        }

        @Override
        public List<OnlineRecipient> onlinePlayers() {
            if (Bukkit.getServer() == null) {
                return List.of();
            }
            List<OnlineRecipient> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                out.add(new OnlineRecipient(p.getUniqueId(), p.getName()));
            }
            return out;
        }

        @Override
        public void sendPlayer(UUID playerId, String message) {
            if (Bukkit.getServer() == null || playerId == null || message == null) {
                return;
            }
            Player p = Bukkit.getPlayer(playerId);
            if (p != null && p.isOnline()) {
                p.sendMessage(message);
            }
        }

        @Override
        public void broadcast(String message) {
            if (Bukkit.getServer() == null || message == null) {
                return;
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.sendMessage(message);
            }
            plugin.getLogger().info(message.replaceAll("§.", ""));
        }

        @Override
        public Logger logger() {
            return plugin.getLogger();
        }
    }
}
