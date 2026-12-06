package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Thin PvP coinflip: challenge → accept → dual hold → write-ahead persist → RNG → capture loser / release winner stake.
 * Fee 0% (D-050).
 */
public final class CoinflipService {
    private final Plugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CoinflipSettlementStore store;
    private final CurrencyId currencyId;
    private final int scale;
    private final Map<UUID, Pending> pendingByTarget = new ConcurrentHashMap<>();
    private final Set<String> settleInFlight = ConcurrentHashMap.newKeySet();
    private BukkitTask recoveryTask;

    public CoinflipService(JavaPlugin plugin, CasinoWagerGate dailyWagers) {
        this((Plugin) plugin, dailyWagers);
    }

    CoinflipService(Plugin plugin, CasinoWagerGate dailyWagers) {
        this(plugin, dailyWagers, new CoinflipSettlementStore(plugin.getDataFolder(), plugin.getLogger()));
    }

    CoinflipService(Plugin plugin, CasinoWagerGate dailyWagers, CoinflipSettlementStore store) {
        this.plugin = plugin;
        this.dailyWagers = dailyWagers;
        this.store = store;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void start() {
        if (recoveryTask != null) {
            return;
        }
        recoveryTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, this::retryPendingSettlements, 40L, 200L);
    }

    public void shutdown() {
        if (recoveryTask != null) {
            recoveryTask.cancel();
            recoveryTask = null;
        }
        store.save();
    }

    boolean isTrackedHold(OperationId operationId) {
        return operationId != null && store.isTrackedHold(operationId.value());
    }

    CoinflipSettlementStore store() {
        return store;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("coinflip-enabled", true);
    }

    public Optional<Incoming> incoming(UUID targetId) {
        Pending pending = pendingByTarget.get(targetId);
        if (pending == null || pending.expired()) {
            return Optional.empty();
        }
        Player challenger = Bukkit.getPlayer(pending.challengerId);
        String name = challenger != null ? challenger.getName() : "?";
        return Optional.of(
                new Incoming(
                        pending.challengerId,
                        name,
                        BlackjackMath.formatMinor(pending.amountMinor, scale)));
    }

    public record Incoming(UUID challengerId, String challengerName, String amountLabel) {}

    public record Outgoing(UUID targetId, String targetName, String amountLabel) {}

    public Optional<Outgoing> outgoing(UUID challengerId) {
        if (challengerId == null) {
            return Optional.empty();
        }
        purgeExpired();
        for (Pending pending : pendingByTarget.values()) {
            if (pending.challengerId.equals(challengerId) && !pending.expired()) {
                Player target = Bukkit.getPlayer(pending.targetId);
                String name = target != null ? target.getName() : "?";
                return Optional.of(
                        new Outgoing(
                                pending.targetId,
                                name,
                                BlackjackMath.formatMinor(pending.amountMinor, scale)));
            }
        }
        return Optional.empty();
    }

    public boolean cancelChallenge(Player challenger) {
        if (challenger == null) {
            return false;
        }
        purgeExpired();
        UUID challengerId = challenger.getUniqueId();
        for (var entry : pendingByTarget.entrySet()) {
            Pending p = entry.getValue();
            if (p.challengerId.equals(challengerId)) {
                if (pendingByTarget.remove(entry.getKey(), p)) {
                    challenger.sendMessage("送信中のコイントス挑戦をキャンセルしました");
                    Player target = Bukkit.getPlayer(p.targetId);
                    if (target != null && target.isOnline()) {
                        target.sendMessage(challenger.getName() + " がコイントス挑戦をキャンセルしました");
                    }
                    return true;
                }
            }
        }
        challenger.sendMessage("キャンセルできる送信中の挑戦がありません");
        return false;
    }

    public void challenge(Player challenger, Player target, String amountText) {
        if (!enabled()) {
            challenger.sendMessage("コイントスは無効です");
            return;
        }
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            challenger.sendMessage("自分自身には挑戦できません");
            return;
        }
        final long minor;
        try {
            minor = CoinflipMath.majorToMinor(Double.parseDouble(amountText), scale);
        } catch (RuntimeException ex) {
            challenger.sendMessage("金額が不正です: " + amountText);
            return;
        }
        long max = plugin.getConfig().getLong("coinflip-max-stake-minor", 1_000_000L);
        if (minor > max) {
            challenger.sendMessage("上限超過 (最大=" + max + ")");
            return;
        }
        Optional<String> over = dailyWagers.rejection(challenger.getUniqueId(), minor);
        if (over.isPresent()) {
            challenger.sendMessage(over.get());
            return;
        }
        purgeExpired();
        if (pendingByTarget.containsKey(target.getUniqueId())) {
            challenger.sendMessage("相手は既に別の挑戦を保留中です");
            return;
        }
        for (Pending p : pendingByTarget.values()) {
            if (p.challengerId.equals(challenger.getUniqueId())) {
                challenger.sendMessage("既に別の挑戦を出しています");
                return;
            }
        }
        int expireSec = plugin.getConfig().getInt("coinflip-expire-seconds", 60);
        Pending pending =
                new Pending(
                        challenger.getUniqueId(),
                        target.getUniqueId(),
                        minor,
                        System.currentTimeMillis() + expireSec * 1000L);
        pendingByTarget.put(target.getUniqueId(), pending);
        challenger.sendMessage(
                "コイントス挑戦を " + target.getName() + " に送信 金額=" + amountText + "（" + expireSec + "秒）");
        target.sendMessage(
                challenger.getName()
                        + " からコイントス挑戦 金額="
                        + amountText
                        + " → /coinflip accept または /coinflip deny");
    }

    public void deny(Player target) {
        Pending removed = pendingByTarget.remove(target.getUniqueId());
        if (removed == null || removed.expired()) {
            target.sendMessage("保留中の挑戦はありません");
            return;
        }
        target.sendMessage("コイントスを拒否しました");
        Player challenger = Bukkit.getPlayer(removed.challengerId);
        if (challenger != null) {
            challenger.sendMessage(target.getName() + " がコイントスを拒否しました");
        }
    }

    public void accept(Player target) {
        if (!enabled()) {
            target.sendMessage("コイントスは無効です");
            return;
        }
        Pending pending = pendingByTarget.remove(target.getUniqueId());
        if (pending == null || pending.expired()) {
            target.sendMessage("保留中の挑戦はありません（期限切れの可能性）");
            return;
        }
        Player challenger = Bukkit.getPlayer(pending.challengerId);
        if (challenger == null) {
            target.sendMessage("挑戦者がオフラインです");
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            target.sendMessage("FuguCore が利用できません");
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            target.sendMessage("経済が有効ではありません");
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        CasinoWagerGate.Attempt challengerUse = dailyWagers.begin(challenger.getUniqueId(), pending.amountMinor);
        if (!challengerUse.accepted()) {
            challenger.sendMessage(challengerUse.message());
            target.sendMessage(challenger.getName() + " の今日の賭け上限を超えたため、成立しません");
            return;
        }
        CasinoWagerGate.Attempt targetUse = dailyWagers.begin(target.getUniqueId(), pending.amountMinor);
        if (!targetUse.accepted()) {
            dailyWagers.refund(challengerUse);
            target.sendMessage(targetUse.message());
            challenger.sendMessage(target.getName() + " の今日の賭け上限を超えたため、成立しません");
            return;
        }
        AtomicBoolean locked = new AtomicBoolean(false);
        Money stake = Money.ofMinor(currencyId, pending.amountMinor);
        String base = "cf-" + pending.challengerId + "-" + pending.targetId + "-" + UUID.randomUUID();

        target.sendMessage("コイントス成立 — 双方仮押さえ中…");
        challenger.sendMessage(target.getName() + " が承認 — 仮押さえ中…");

        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(base + "-c"),
                                new PlayerId(challenger.getUniqueId().toString()),
                                new PlayerId(target.getUniqueId().toString()),
                                stake,
                                ctx,
                                "coinflip",
                                Optional.empty()))
                .thenCompose(
                        holdC -> {
                            if (holdC == null
                                    || holdC.errorCode() != FuguErrorCode.OK
                                    || holdC.operationId().isEmpty()) {
                                return CompletableFuture.completedFuture(Settle.fail("挑戦者の 仮押さえ失敗"));
                            }
                            OperationId cOp = holdC.operationId().get();
                            return currency
                                    .holdFundsAsync(
                                            new CurrencyService.HoldRequest(
                                                    new IdempotencyKey(base + "-t"),
                                                    new PlayerId(target.getUniqueId().toString()),
                                                    new PlayerId(challenger.getUniqueId().toString()),
                                                    stake,
                                                    ctx,
                                                    "coinflip",
                                                    Optional.empty()))
                                    .thenCompose(
                                            holdT -> {
                                                if (holdT == null
                                                        || holdT.errorCode() != FuguErrorCode.OK
                                                        || holdT.operationId().isEmpty()) {
                                                    return currency
                                                            .releaseHoldAsync(
                                                                    new CurrencyService.ReleaseRequest(
                                                                            new IdempotencyKey(
                                                                                    base + "-c-rel"),
                                                                            cOp,
                                                                            ctx))
                                                            .thenApply(
                                                                    ignored ->
                                                                            Settle.fail(
                                                                                    "承認者の 仮押さえ失敗（挑戦者分は返却）"));
                                                }
                                                OperationId tOp = holdT.operationId().get();
                                                boolean challengerWins = CoinflipMath.challengerWins();
                                                CoinflipSettlementStore.PendingCoinflip record =
                                                        new CoinflipSettlementStore.PendingCoinflip(
                                                                base,
                                                                pending.challengerId,
                                                                pending.targetId,
                                                                pending.amountMinor,
                                                                cOp.value(),
                                                                tOp.value(),
                                                                challengerWins,
                                                                base + "-cap",
                                                                base + "-rel",
                                                                false,
                                                                false,
                                                                System.currentTimeMillis());
                                                if (!store.put(record)) {
                                                    CompletableFuture<CurrencyService.PostingResult> relC =
                                                            currency.releaseHoldAsync(
                                                                    new CurrencyService.ReleaseRequest(
                                                                            new IdempotencyKey(
                                                                                    base + "-c-rel"),
                                                                            cOp,
                                                                            ctx));
                                                    CompletableFuture<CurrencyService.PostingResult> relT =
                                                            currency.releaseHoldAsync(
                                                                    new CurrencyService.ReleaseRequest(
                                                                            new IdempotencyKey(
                                                                                    base + "-t-rel"),
                                                                            tOp,
                                                                            ctx));
                                                    return relC.thenCombine(
                                                            relT,
                                                            (a, b) ->
                                                                    Settle.fail(
                                                                            "コイントス状態保存に失敗したため中止しました"));
                                                }
                                                locked.set(true);
                                                dailyWagers.attach(challengerUse, cOp.value());
                                                dailyWagers.attach(targetUse, tOp.value());
                                                dailyWagers.commit(cOp.value());
                                                dailyWagers.commit(tOp.value());
                                                return settleRecord(record, currency, ctx)
                                                        .thenApply(
                                                                ok ->
                                                                        ok
                                                                                ? Settle.ok(
                                                                                        challengerWins)
                                                                                : Settle.fail(
                                                                                        "精算一時失敗（自動再試行します）"));
                                            });
                        })
                .whenComplete(
                        (settle, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if ((err != null || settle == null || !settle.ok)
                                                            && !locked.get()) {
                                                        dailyWagers.refund(challengerUse);
                                                        dailyWagers.refund(targetUse);
                                                    }
                                                    announce(
                                                            challenger,
                                                            target,
                                                            pending.amountMinor,
                                                            settle,
                                                            err);
                                                }));
    }

    void retryPendingSettlements() {
        if (store.all().isEmpty()) {
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return;
        }
        retryPendingSettlements(currencyRsp.getProvider(), status.adoptedContext().get());
    }

    CompletableFuture<Integer> retryPendingSettlements(
            CurrencyService currency, ControlContext ctx) {
        List<CoinflipSettlementStore.PendingCoinflip> entries = store.all();
        if (entries.isEmpty() || currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (CoinflipSettlementStore.PendingCoinflip entry : entries) {
            futures.add(settleRecord(entry, currency, ctx));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(
                        ignored -> {
                            int ok = 0;
                            for (CompletableFuture<Boolean> f : futures) {
                                if (Boolean.TRUE.equals(f.join())) {
                                    ok++;
                                }
                            }
                            return ok;
                        });
    }

    CompletableFuture<Boolean> settleRecord(
            CoinflipSettlementStore.PendingCoinflip entry,
            CurrencyService currency,
            ControlContext ctx) {
        if (!settleInFlight.add(entry.id())) {
            return CompletableFuture.completedFuture(false);
        }
        OperationId loserOp =
                new OperationId(
                        entry.challengerWins() ? entry.targetHoldOp() : entry.challengerHoldOp());
        OperationId winnerOp =
                new OperationId(
                        entry.challengerWins() ? entry.challengerHoldOp() : entry.targetHoldOp());

        AtomicReference<CoinflipSettlementStore.PendingCoinflip> progress =
                new AtomicReference<>(entry);

        CompletableFuture<Boolean> capFuture =
                entry.captureDone()
                        ? CompletableFuture.completedFuture(true)
                        : currency
                                .captureHoldAsync(
                                        new CurrencyService.CaptureRequest(
                                                new IdempotencyKey(entry.captureIdemKey()),
                                                loserOp,
                                                ctx))
                                .handle(
                                        (res, err) -> {
                                            boolean ok =
                                                    err == null
                                                            && res != null
                                                            && res.errorCode() == FuguErrorCode.OK;
                                            if (ok) {
                                                CoinflipSettlementStore.PendingCoinflip cur =
                                                        progress.get();
                                                CoinflipSettlementStore.PendingCoinflip next =
                                                        cur.withProgress(true, cur.releaseDone());
                                                progress.set(next);
                                                store.put(next);
                                            }
                                            return ok;
                                        });

        CompletableFuture<Boolean> relFuture =
                entry.releaseDone()
                        ? CompletableFuture.completedFuture(true)
                        : currency
                                .releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                new IdempotencyKey(entry.releaseIdemKey()),
                                                winnerOp,
                                                ctx))
                                .handle(
                                        (res, err) -> {
                                            boolean ok =
                                                    err == null
                                                            && res != null
                                                            && res.errorCode() == FuguErrorCode.OK;
                                            if (ok) {
                                                CoinflipSettlementStore.PendingCoinflip cur =
                                                        progress.get();
                                                CoinflipSettlementStore.PendingCoinflip next =
                                                        cur.withProgress(cur.captureDone(), true);
                                                progress.set(next);
                                                store.put(next);
                                            }
                                            return ok;
                                        });

        return capFuture.thenCombine(
                relFuture,
                (capOk, relOk) -> {
                    settleInFlight.remove(entry.id());
                    if (capOk && relOk) {
                        store.remove(entry.id());
                        return true;
                    }
                    plugin.getLogger()
                            .warning(
                                    "coinflip settle incomplete (will retry) id="
                                            + entry.id()
                                            + " capOk="
                                            + capOk
                                            + " relOk="
                                            + relOk);
                    return false;
                });
    }

    private void announce(
            Player challenger, Player target, long amountMinor, Settle settle, Throwable err) {
        if (err != null || settle == null || !settle.ok) {
            String msg =
                    "コイントス失敗: "
                            + (err != null
                                    ? err.getMessage()
                                    : settle == null ? "?" : settle.message);
            challenger.sendMessage(msg);
            target.sendMessage(msg);
            return;
        }
        Player winner = settle.challengerWins ? challenger : target;
        Player loser = settle.challengerWins ? target : challenger;
        String line =
                "コイントス結果: "
                        + winner.getName()
                        + " の勝ち（stake minor="
                        + amountMinor
                        + " / fee 0%）";
        challenger.sendMessage(line);
        target.sendMessage(line);
        winner.sendMessage("勝利 — 相手の賭け金を受領、自分の賭け金は返却");
        loser.sendMessage("敗北 — 賭け金は相手へ");
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        pendingByTarget.entrySet().removeIf(e -> e.getValue().expired());
    }

    private record Pending(UUID challengerId, UUID targetId, long amountMinor, long expiresAtMs) {
        boolean expired() {
            return System.currentTimeMillis() > expiresAtMs;
        }
    }

    private record Settle(boolean ok, String message, boolean challengerWins) {
        static Settle ok(boolean challengerWins) {
            return new Settle(true, "ok", challengerWins);
        }

        static Settle fail(String msg) {
            return new Settle(false, msg, false);
        }
    }
}
