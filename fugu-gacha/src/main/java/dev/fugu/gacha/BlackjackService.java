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
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * BJ (D-054 thin+): hit/stand/double + insurance when dealer Ace. No split/FSM. Stake GUI is thin.
 * Stake hold player→treasury; insurance = half stake, pays 2:1 on dealer BJ.
 */
public final class BlackjackService {
    private final Plugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final BlackjackSessionStore store;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final int decks;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, BlackjackSessionStore.StoredSession> pendingSettlingSave =
            new ConcurrentHashMap<>();
    private final Set<UUID> dealInFlight = ConcurrentHashMap.newKeySet();
    private final Set<UUID> settleInFlight = ConcurrentHashMap.newKeySet();
    private BukkitTask recoveryTask;

    public BlackjackService(JavaPlugin plugin, CasinoWagerGate dailyWagers) {
        this((Plugin) plugin, dailyWagers);
    }

    BlackjackService(Plugin plugin, CasinoWagerGate dailyWagers) {
        this(plugin, dailyWagers, new BlackjackSessionStore(plugin.getDataFolder(), plugin.getLogger()));
    }

    BlackjackService(Plugin plugin, CasinoWagerGate dailyWagers, BlackjackSessionStore store) {
        this.plugin = plugin;
        this.dailyWagers = dailyWagers;
        this.store = store;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
        this.decks = Math.max(1, plugin.getConfig().getInt("blackjack-decks", 6));
        loadPersistedSessions();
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
        flushPendingSettlingSaves();
        store.save();
    }

    boolean isTrackedHold(OperationId operationId) {
        if (operationId == null) {
            return false;
        }
        String opId = operationId.value();
        if (store.isTrackedHold(opId)) {
            return true;
        }
        for (BlackjackSessionStore.StoredSession s : pendingSettlingSave.values()) {
            if (s.tracksOperationId(opId)) {
                return true;
            }
        }
        return false;
    }

    BlackjackSessionStore store() {
        return store;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("blackjack-enabled", false);
    }

    public Optional<TableView> table(UUID playerId) {
        Session session = sessions.get(playerId);
        if (session == null) {
            return Optional.empty();
        }
        String phase =
                session.awaitingInsurance
                        ? "保険待ち"
                        : session.awaitingPlayer ? "行動待ち" : "精算中";
        String dealer =
                session.awaitingPlayer || session.awaitingInsurance
                        ? session.dealer.get(0).label() + " ??"
                        : BlackjackMath.formatHand(session.dealer);
        return Optional.of(
                new TableView(
                        BlackjackMath.formatHand(session.player),
                        dealer,
                        BlackjackMath.formatMinor(
                                session.doubled ? session.stakeMinor * 2 : session.stakeMinor, scale),
                        phase,
                        session.awaitingInsurance,
                        session.awaitingPlayer));
    }

    public record TableView(
            String playerHand,
            String dealerHand,
            String stakeLabel,
            String phase,
            boolean awaitingInsurance,
            boolean awaitingPlayer) {}

    public void deal(Player player, String amountText) {
        dealInternal(player, amountText, false);
    }

    /** Smoke: force dealer upcard Ace so insurance window always opens. */
    public void dealForceAce(Player player, String amountText) {
        if (!player.isOp() && !player.hasPermission("fugu.casino.admin")) {
            player.sendMessage("smoke-ins は OP / fugu.casino.admin のみ");
            return;
        }
        dealInternal(player, amountText, true);
    }

    private void dealInternal(Player player, String amountText, boolean forceDealerAce) {
        if (!enabled()) {
            player.sendMessage("ブラックジャックは未開放です");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (sessions.containsKey(playerId)) {
            player.sendMessage("進行中のハンドがあります — /blackjack status");
            return;
        }
        if (!dealInFlight.add(playerId)) {
            player.sendMessage("BJ 開始処理中です…");
            return;
        }
        boolean async = false;
        try {
            final long stake;
            try {
                stake = BlackjackMath.majorToMinor(amountText, scale);
            } catch (RuntimeException ex) {
                player.sendMessage("金額が不正: " + amountText);
                return;
            }
            long max = plugin.getConfig().getLong("blackjack-max-stake-minor", 1_000_000L);
            if (stake > max) {
                player.sendMessage("上限超過 最大=" + BlackjackMath.formatMinor(max, scale));
                return;
            }

            ActiveEconomy eco = economy();
            if (eco == null) {
                player.sendMessage("FuguCore が利用できません / 経済が有効ではありません");
                return;
            }
            CasinoWagerGate.Attempt wager = dailyWagers.begin(playerId, stake);
            if (!wager.accepted()) {
                player.sendMessage(wager.message());
                return;
            }
            String idem = uniqueIdemKey("bj-deal", playerId);
            player.sendMessage(
                    "BJ 仮押さえ中… 賭け金="
                            + BlackjackMath.formatMinor(stake, scale)
                            + (forceDealerAce ? " [smoke: dealer A]" : ""));
            async = true;
            eco.currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    new PlayerId(treasury.toString()),
                                    Money.ofMinor(currencyId, stake),
                                    eco.ctx,
                                    "blackjack",
                                    Optional.empty()))
                    .whenComplete(
                            (hold, err) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterDealHold(
                                                                    player,
                                                                    eco,
                                                                    stake,
                                                                    hold,
                                                                    err,
                                                                    forceDealerAce,
                                                                    wager)));
        } finally {
            if (!async) {
                dealInFlight.remove(playerId);
            }
        }
    }

    private void afterDealHold(
            Player player,
            ActiveEconomy eco,
            long stake,
            CurrencyService.PostingResult hold,
            Throwable err,
            boolean forceDealerAce,
            CasinoWagerGate.Attempt wager) {
        dealInFlight.remove(player.getUniqueId());
        if (err != null
                || hold == null
                || hold.errorCode() != FuguErrorCode.OK
                || hold.operationId().isEmpty()) {
            dailyWagers.refund(wager);
            player.sendMessage("BJ開始失敗: 残高不足または仮押さえ失敗");
            return;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            release(eco, hold.operationId().get(), "bj-rel-dup-" + hold.operationId().get().value());
            dailyWagers.refund(wager);
            player.sendMessage("BJ開始失敗: セッション競合");
            return;
        }
        List<BlackjackMath.Card> shoe = BlackjackMath.freshShoe(decks);
        List<BlackjackMath.Card> playerCards = new ArrayList<>();
        List<BlackjackMath.Card> dealerCards = new ArrayList<>();
        playerCards.add(BlackjackMath.draw(shoe));
        dealerCards.add(BlackjackMath.draw(shoe));
        playerCards.add(BlackjackMath.draw(shoe));
        dealerCards.add(BlackjackMath.draw(shoe));
        if (forceDealerAce) {
            forceDealerUpAce(shoe, dealerCards);
        }

        Session session =
                new Session(
                        player.getUniqueId(),
                        stake,
                        hold.operationId().get(),
                        shoe,
                        playerCards,
                        dealerCards,
                        System.currentTimeMillis());
        if (dealerCards.get(0).rank() == 1) {
            session.awaitingInsurance = true;
        } else if (!BlackjackMath.isBlackjack(playerCards) && !BlackjackMath.isBlackjack(dealerCards)) {
            session.awaitingPlayer = true;
        }
        if (!store.put(toStored(session))) {
            release(eco, hold.operationId().get(), "bj-rel-savefail-" + hold.operationId().get().value());
            dailyWagers.refund(wager);
            player.sendMessage("BJ開始失敗: セッション保存に失敗しました");
            return;
        }
        dailyWagers.attach(wager, hold.operationId().get().value());
        sessions.put(player.getUniqueId(), session);

        player.sendMessage(
                "あなた: "
                        + BlackjackMath.formatHand(playerCards)
                        + "  ディーラー: "
                        + dealerCards.get(0).label()
                        + " ??");

        if (session.awaitingInsurance) {
            long half = stake / 2L;
            player.sendMessage("========== 保険タイム ==========");
            player.sendMessage(
                    "ディーラー表が A → 半額 "
                            + BlackjackMath.formatMinor(half, scale)
                            + " で保険可（ディーラーBJなら 2:1）");
            player.sendMessage("/blackjack insurance  …かける");
            player.sendMessage("/blackjack no         …かけない（このあと hit/stand）");
            player.sendMessage("==============================");
            return;
        }

        if (!session.awaitingPlayer) {
            finish(player, eco, session, BlackjackMath.resolve(playerCards, dealerCards));
            return;
        }
        player.sendMessage("/blackjack hit | stand | double");
    }

    /** Put an Ace as dealer upcard; return previous upcard to shoe. */
    static void forceDealerUpAce(
            List<BlackjackMath.Card> shoe, List<BlackjackMath.Card> dealerCards) {
        if (dealerCards.isEmpty()) {
            return;
        }
        if (dealerCards.get(0).rank() == 1) {
            return;
        }
        BlackjackMath.Card old = dealerCards.get(0);
        int aceIdx = -1;
        for (int i = 0; i < shoe.size(); i++) {
            if (shoe.get(i).rank() == 1) {
                aceIdx = i;
                break;
            }
        }
        BlackjackMath.Card ace;
        if (aceIdx >= 0) {
            ace = shoe.remove(aceIdx);
        } else {
            ace = new BlackjackMath.Card(1, BlackjackMath.Suit.S);
        }
        dealerCards.set(0, ace);
        shoe.add(old);
    }

    public void takeInsurance(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage(
                    "保険は「配った直後・ディーラー表が A」のときだけ。"
                            + " まず /blackjack <金額> で開始して、表が A と出た瞬間に /blackjack insurance");
            return;
        }
        if (!session.awaitingInsurance) {
            String up = session.dealer.isEmpty() ? "?" : session.dealer.get(0).label();
            player.sendMessage(
                    "いまは保険タイムではありません（ディーラー表="
                            + up
                            + "）。"
                            + "保険は表が A の配り直後だけ → 出ていなければ /blackjack hit|stand");
            return;
        }
        if (session.insuranceHold != null || session.insuranceInFlight) {
            player.sendMessage("すでに保険を処理中です — 完了をお待ちください");
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        long half = session.stakeMinor / 2L;
        if (half <= 0) {
            player.sendMessage("保険額が小さすぎます");
            return;
        }
        CasinoWagerGate.Attempt wager = dailyWagers.begin(player.getUniqueId(), half);
        if (!wager.accepted()) {
            player.sendMessage(wager.message());
            player.sendMessage("保険は見送りできます — /blackjack no");
            return;
        }
        session.insuranceInFlight = true;
        String idem = uniqueIdemKey("bj-ins", player.getUniqueId());
        player.sendMessage("保険 仮押さえ中… " + BlackjackMath.formatMinor(half, scale));
        eco.currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, half),
                                eco.ctx,
                                "blackjack_insurance",
                                Optional.empty()))
                .whenComplete(
                        (hold, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterInsuranceHold(
                                                                player, eco, session, half, hold, err, wager)));
    }

    private void afterInsuranceHold(
            Player player,
            ActiveEconomy eco,
            Session session,
            long half,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        session.insuranceInFlight = false;
        Session live = sessions.get(player.getUniqueId());
        if (live != session || !session.awaitingInsurance) {
            if (hold != null && hold.operationId().isPresent()) {
                release(eco, hold.operationId().get(), "bj-rel-ins-stale-" + hold.operationId().get().value());
            }
            dailyWagers.refund(wager);
            return;
        }
        if (err != null
                || hold == null
                || hold.errorCode() != FuguErrorCode.OK
                || hold.operationId().isEmpty()) {
            dailyWagers.refund(wager);
            player.sendMessage("保険失敗: 残高不足 — /blackjack no で続行可");
            return;
        }
        session.insuranceHold = hold.operationId().get();
        session.insuranceMinor = half;
        if (!store.put(toStored(session))) {
            session.insuranceHold = null;
            session.insuranceMinor = 0L;
            release(eco, hold.operationId().get(), "bj-rel-ins-savefail-" + hold.operationId().get().value());
            dailyWagers.refund(wager);
            player.sendMessage("保険失敗: 状態保存に失敗しました");
            return;
        }
        dailyWagers.attach(wager, hold.operationId().get().value());
        player.sendMessage("保険 OK");
        resolveAfterInsurance(player, eco, session);
    }

    public void declineInsurance(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("ハンドがありません — /blackjack <金額>");
            return;
        }
        if (!session.awaitingInsurance) {
            player.sendMessage("保険選択中ではありません（もう過ぎたか、表が A でない）");
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        player.sendMessage("保険なし");
        resolveAfterInsurance(player, eco, session);
    }

    private void resolveAfterInsurance(Player player, ActiveEconomy eco, Session session) {
        session.awaitingInsurance = false;
        boolean pBj = BlackjackMath.isBlackjack(session.player);
        boolean dBj = BlackjackMath.isBlackjack(session.dealer);
        if (pBj || dBj) {
            finish(player, eco, session, BlackjackMath.resolve(session.player, session.dealer));
            return;
        }
        session.awaitingPlayer = true;
        store.put(toStored(session));
        player.sendMessage("/blackjack hit | stand | double");
    }

    public void hit(Player player) {
        Session session = requirePlayable(player);
        if (session == null) {
            return;
        }
        if (session.doubled) {
            player.sendMessage("ダブル後はヒットできません");
            return;
        }
        session.player.add(BlackjackMath.draw(session.shoe));
        player.sendMessage("ヒット → " + BlackjackMath.formatHand(session.player));
        if (BlackjackMath.isBust(session.player)) {
            ActiveEconomy eco = economy();
            if (eco == null) {
                store.put(toStored(session));
                player.sendMessage("経済が落ちています — 運営に連絡");
                return;
            }
            session.awaitingPlayer = false;
            finish(player, eco, session, BlackjackMath.Outcome.PLAYER_BUST);
            return;
        }
        store.put(toStored(session));
    }

    public void stand(Player player) {
        Session session = requirePlayable(player);
        if (session == null) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        session.awaitingPlayer = false;
        BlackjackMath.dealerPlay(session.shoe, session.dealer);
        finish(player, eco, session, BlackjackMath.resolve(session.player, session.dealer));
    }

    public void doubleDown(Player player) {
        Session session = requirePlayable(player);
        if (session == null) {
            return;
        }
        if (session.player.size() != 2 || session.doubled || session.doubleInFlight) {
            player.sendMessage("ダブルは最初の2枚のときだけ");
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            player.sendMessage("経済が有効ではありません");
            return;
        }
        CasinoWagerGate.Attempt wager = dailyWagers.begin(player.getUniqueId(), session.stakeMinor);
        if (!wager.accepted()) {
            player.sendMessage(wager.message());
            player.sendMessage("ヒットかスタンドはできます");
            return;
        }
        session.doubleInFlight = true;
        String idem = uniqueIdemKey("bj-dbl", player.getUniqueId());
        player.sendMessage("ダブル 仮押さえ中…");
        eco.currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, session.stakeMinor),
                                eco.ctx,
                                "blackjack_double",
                                Optional.empty()))
                .whenComplete(
                        (hold, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterDoubleHold(
                                                                player, eco, session, hold, err, wager)));
    }

    private void afterDoubleHold(
            Player player,
            ActiveEconomy eco,
            Session session,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        session.doubleInFlight = false;
        Session live = sessions.get(player.getUniqueId());
        if (live != session || !session.awaitingPlayer) {
            if (hold != null && hold.operationId().isPresent()) {
                release(eco, hold.operationId().get(), "bj-rel-stale-" + hold.operationId().get().value());
            }
            dailyWagers.refund(wager);
            player.sendMessage("ダブル失敗: セッション無効");
            return;
        }
        if (err != null
                || hold == null
                || hold.errorCode() != FuguErrorCode.OK
                || hold.operationId().isEmpty()) {
            dailyWagers.refund(wager);
            player.sendMessage("ダブル失敗: 残高不足");
            return;
        }
        session.doubleHold = hold.operationId().get();
        session.doubled = true;
        session.player.add(BlackjackMath.draw(session.shoe));
        session.awaitingPlayer = false;
        if (!store.put(toStored(session))) {
            session.doubleHold = null;
            session.doubled = false;
            session.player.remove(session.player.size() - 1);
            session.awaitingPlayer = true;
            release(eco, hold.operationId().get(), "bj-rel-dbl-savefail-" + hold.operationId().get().value());
            dailyWagers.refund(wager);
            player.sendMessage("ダブル失敗: 状態保存に失敗しました");
            return;
        }
        dailyWagers.attach(wager, hold.operationId().get().value());
        player.sendMessage("ダブル → " + BlackjackMath.formatHand(session.player));
        if (BlackjackMath.isBust(session.player)) {
            finish(player, eco, session, BlackjackMath.Outcome.PLAYER_BUST);
            return;
        }
        BlackjackMath.dealerPlay(session.shoe, session.dealer);
        finish(player, eco, session, BlackjackMath.resolve(session.player, session.dealer));
    }

    public void status(Player player) {
        Optional<TableView> view = table(player.getUniqueId());
        if (view.isEmpty()) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return;
        }
        TableView t = view.get();
        player.sendMessage(
                "あなた: "
                        + t.playerHand()
                        + "  ディーラー: "
                        + t.dealerHand()
                        + " 賭け金="
                        + t.stakeLabel()
                        + " ["
                        + t.phase()
                        + "]");
    }

    private Session requirePlayable(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return null;
        }
        if (session.awaitingInsurance) {
            player.sendMessage("先に保険を決めてください — /blackjack insurance | no");
            return null;
        }
        if (!session.awaitingPlayer || session.settling) {
            player.sendMessage("このハンドは操作できません");
            return null;
        }
        return session;
    }

    void finish(
            Player player, ActiveEconomy eco, Session session, BlackjackMath.Outcome outcome) {
        session.awaitingPlayer = false;
        session.awaitingInsurance = false;
        session.settling = true;
        session.outcome = outcome;
        dailyWagers.commit(session.stakeHold.value());
        if (session.doubleHold != null) {
            dailyWagers.commit(session.doubleHold.value());
        }
        if (session.insuranceHold != null) {
            dailyWagers.commit(session.insuranceHold.value());
        }
        BlackjackSessionStore.StoredSession stored = toStored(session);
        if (!store.put(stored)) {
            pendingSettlingSave.put(session.playerId, stored);
            plugin.getLogger()
                    .severe("blackjack-sessions.yml save failed before settle player=" + session.playerId);
            if (player != null) {
                player.sendMessage(
                        "ディーラー: "
                                + BlackjackMath.formatHand(session.dealer)
                                + " → "
                                + outcomeLabel(outcome)
                                + "（精算保留・保存再試行待ち）");
            }
            return;
        }
        pendingSettlingSave.remove(session.playerId);
        if (player != null) {
            player.sendMessage(
                    "ディーラー: "
                            + BlackjackMath.formatHand(session.dealer)
                            + " → "
                            + outcomeLabel(outcome));
        }
        settleStored(stored, eco, true);
    }

    private void flushPendingSettlingSaves() {
        for (Map.Entry<UUID, BlackjackSessionStore.StoredSession> entry :
                List.copyOf(pendingSettlingSave.entrySet())) {
            if (store.put(entry.getValue())) {
                pendingSettlingSave.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private void recordLegProgress(
            AtomicReference<BlackjackSessionStore.StoredSession> progress,
            BlackjackSessionStore.StoredSession next) {
        if (!store.put(next)) {
            throw new IllegalStateException(
                    "blackjack-sessions.yml save failed after leg player=" + next.playerId());
        }
        progress.set(next);
    }

    void retryPendingSettlements() {
        List<BlackjackSessionStore.StoredSession> all = store.all();
        boolean hasSettling = !pendingSettlingSave.isEmpty();
        if (!hasSettling) {
            for (BlackjackSessionStore.StoredSession s : all) {
                if (s.settling() && s.outcome() != null) {
                    hasSettling = true;
                    break;
                }
            }
        }
        if (!hasSettling) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        retryPendingSettlements(eco.currency, eco.ctx);
    }

    CompletableFuture<Integer> retryPendingSettlements(CurrencyService currency, ControlContext ctx) {
        if (currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        flushPendingSettlingSaves();
        ActiveEconomy eco = new ActiveEconomy(currency, ctx);
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (BlackjackSessionStore.StoredSession s : store.all()) {
            if (pendingSettlingSave.containsKey(s.playerId())) {
                continue;
            }
            if (s.settling() && s.outcome() != null) {
                futures.add(settleStored(s, eco, false));
            }
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(0);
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

    private CompletableFuture<Boolean> settleStored(
            BlackjackSessionStore.StoredSession initial, ActiveEconomy eco, boolean runMessagesOnMain) {
        UUID playerId = initial.playerId();
        if (!settleInFlight.add(playerId)) {
            return CompletableFuture.completedFuture(false);
        }
        BlackjackMath.Outcome outcome = initial.outcome();
        long totalStake = initial.doubled() ? initial.stakeMinor() * 2L : initial.stakeMinor();
        long profit = winTransferMinor(outcome, totalStake);
        boolean playerKeepsStake =
                outcome == BlackjackMath.Outcome.PUSH
                        || outcome == BlackjackMath.Outcome.PLAYER_WIN
                        || outcome == BlackjackMath.Outcome.PLAYER_BJ
                        || outcome == BlackjackMath.Outcome.DEALER_BUST;
        boolean hadInsurance = initial.insuranceHold() != null;
        boolean insuranceWon = hadInsurance && BlackjackMath.isBlackjack(initial.dealerCards());

        AtomicReference<BlackjackSessionStore.StoredSession> progress = new AtomicReference<>(initial);
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);

        if (playerKeepsStake) {
            if (!initial.stakeHoldDone()) {
                OperationId stakeOp = new OperationId(initial.stakeHold());
                chain =
                        chain.thenCompose(
                                ignored ->
                                        releaseAsVoid(eco, stakeOp, "bj-rel-" + stakeOp.value())
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            true,
                                                                            cur.doubleHoldDone(),
                                                                            cur.winTransferDone(),
                                                                            cur.insHoldDone(),
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
            if (initial.doubleHold() != null && !initial.doubleHoldDone()) {
                OperationId dbl = new OperationId(initial.doubleHold());
                chain =
                        chain.thenCompose(
                                ignored ->
                                        releaseAsVoid(eco, dbl, "bj-rel-" + dbl.value())
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            cur.stakeHoldDone(),
                                                                            true,
                                                                            cur.winTransferDone(),
                                                                            cur.insHoldDone(),
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
            if (profit > 0 && !initial.winTransferDone()) {
                String winKey = "bj-win-" + initial.stakeHold();
                chain =
                        chain.thenCompose(
                                ignored ->
                                        eco.currency
                                                .transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(winKey),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, profit),
                                                                eco.ctx,
                                                                "blackjack_win"))
                                                .thenApply(r -> requireOk(r, "transfer"))
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            cur.stakeHoldDone(),
                                                                            cur.doubleHoldDone(),
                                                                            true,
                                                                            cur.insHoldDone(),
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
        } else {
            if (!initial.stakeHoldDone()) {
                OperationId stakeOp = new OperationId(initial.stakeHold());
                chain =
                        chain.thenCompose(
                                ignored ->
                                        captureAsVoid(eco, stakeOp, "bj-cap-" + stakeOp.value())
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            true,
                                                                            cur.doubleHoldDone(),
                                                                            cur.winTransferDone(),
                                                                            cur.insHoldDone(),
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
            if (initial.doubleHold() != null && !initial.doubleHoldDone()) {
                OperationId dbl = new OperationId(initial.doubleHold());
                chain =
                        chain.thenCompose(
                                ignored ->
                                        captureAsVoid(eco, dbl, "bj-cap-" + dbl.value())
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            cur.stakeHoldDone(),
                                                                            true,
                                                                            cur.winTransferDone(),
                                                                            cur.insHoldDone(),
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
        }

        if (hadInsurance) {
            OperationId ins = new OperationId(initial.insuranceHold());
            long insAmt = initial.insuranceMinor();
            if (insuranceWon) {
                if (!initial.insHoldDone()) {
                    chain =
                            chain.thenCompose(
                                    ignored ->
                                            releaseAsVoid(eco, ins, "bj-rel-ins-" + ins.value())
                                                    .thenRun(
                                                            () -> {
                                                                BlackjackSessionStore.StoredSession cur =
                                                                        progress.get();
                                                                BlackjackSessionStore.StoredSession next =
                                                                        withProgress(
                                                                                cur,
                                                                                cur.stakeHoldDone(),
                                                                                cur.doubleHoldDone(),
                                                                                cur.winTransferDone(),
                                                                                true,
                                                                                cur.insWinTransferDone());
                                                                recordLegProgress(progress, next);
                                                            }));
                }
                if (!initial.insWinTransferDone()) {
                    chain =
                            chain.thenCompose(
                                    ignored ->
                                            eco.currency
                                                    .transferAsync(
                                                            new CurrencyService.TransferRequest(
                                                                    new IdempotencyKey(
                                                                            "bj-ins-win-"
                                                                                    + ins.value()),
                                                                    new PlayerId(
                                                                            treasury.toString()),
                                                                    new PlayerId(
                                                                            playerId.toString()),
                                                                    Money.ofMinor(
                                                                            currencyId,
                                                                            insAmt * 2L),
                                                                    eco.ctx,
                                                                    "blackjack_insurance_win"))
                                                    .thenApply(
                                                            r ->
                                                                    requireOk(
                                                                            r,
                                                                            "insurance_transfer"))
                                                    .thenRun(
                                                            () -> {
                                                                BlackjackSessionStore.StoredSession cur =
                                                                        progress.get();
                                                                BlackjackSessionStore.StoredSession next =
                                                                        withProgress(
                                                                                cur,
                                                                                cur.stakeHoldDone(),
                                                                                cur.doubleHoldDone(),
                                                                                cur.winTransferDone(),
                                                                                cur.insHoldDone(),
                                                                                true);
                                                                recordLegProgress(progress, next);
                                                            }));
                }
            } else if (!initial.insHoldDone()) {
                chain =
                        chain.thenCompose(
                                ignored ->
                                        captureAsVoid(eco, ins, "bj-cap-ins-" + ins.value())
                                                .thenRun(
                                                        () -> {
                                                            BlackjackSessionStore.StoredSession cur =
                                                                    progress.get();
                                                            BlackjackSessionStore.StoredSession next =
                                                                    withProgress(
                                                                            cur,
                                                                            cur.stakeHoldDone(),
                                                                            cur.doubleHoldDone(),
                                                                            cur.winTransferDone(),
                                                                            true,
                                                                            cur.insWinTransferDone());
                                                            recordLegProgress(progress, next);
                                                        }));
            }
        }

        return chain.handle(
                (ok, err) -> {
                    Runnable finishUi =
                            () -> {
                                settleInFlight.remove(playerId);
                                Player player = Bukkit.getPlayer(playerId);
                                if (err != null) {
                                    plugin.getLogger()
                                            .warning(
                                                    "blackjack settle failed (will retry) player="
                                                            + playerId
                                                            + " "
                                                            + err.getMessage());
                                    if (player != null && player.isOnline()) {
                                        player.sendMessage(
                                                "精算エラー（自動再試行します）: " + err.getMessage());
                                    }
                                    return;
                                }
                                if (store.remove(playerId)) {
                                    sessions.remove(playerId);
                                }
                                if (player == null || !player.isOnline()) {
                                    return;
                                }
                                if (insuranceWon) {
                                    player.sendMessage(
                                            "保険当たり +"
                                                    + BlackjackMath.formatMinor(
                                                            initial.insuranceMinor() * 2L, scale)
                                                    + "（保険stake返却）");
                                } else if (hadInsurance) {
                                    player.sendMessage(
                                            "保険没収 "
                                                    + BlackjackMath.formatMinor(
                                                            initial.insuranceMinor(), scale));
                                }
                                if (profit > 0) {
                                    player.sendMessage(
                                            "受け取り +"
                                                    + BlackjackMath.formatMinor(profit, scale)
                                                    + "（stake返却済み）");
                                } else if (playerKeepsStake) {
                                    player.sendMessage("賭け金を返却");
                                } else {
                                    player.sendMessage(
                                            "賭け金を没収 "
                                                    + BlackjackMath.formatMinor(totalStake, scale));
                                }
                            };
                    if (runMessagesOnMain) {
                        Bukkit.getScheduler().runTask(plugin, finishUi);
                    } else {
                        finishUi.run();
                    }
                    return err == null;
                });
    }

    private void loadPersistedSessions() {
        for (BlackjackSessionStore.StoredSession stored : store.all()) {
            Session session =
                    new Session(
                            stored.playerId(),
                            stored.stakeMinor(),
                            new OperationId(stored.stakeHold()),
                            new ArrayList<>(stored.shoe()),
                            new ArrayList<>(stored.playerCards()),
                            new ArrayList<>(stored.dealerCards()),
                            stored.createdAtMs());
            session.doubleHold =
                    stored.doubleHold() == null ? null : new OperationId(stored.doubleHold());
            session.insuranceHold =
                    stored.insuranceHold() == null ? null : new OperationId(stored.insuranceHold());
            session.insuranceMinor = stored.insuranceMinor();
            session.doubled = stored.doubled();
            session.awaitingPlayer = stored.awaitingPlayer();
            session.awaitingInsurance = stored.awaitingInsurance();
            session.settling = stored.settling();
            session.outcome = stored.outcome();
            sessions.put(stored.playerId(), session);
        }
    }

    private static BlackjackSessionStore.StoredSession toStored(Session session) {
        return new BlackjackSessionStore.StoredSession(
                session.playerId,
                session.stakeMinor,
                session.stakeHold.value(),
                session.doubleHold == null ? null : session.doubleHold.value(),
                session.insuranceHold == null ? null : session.insuranceHold.value(),
                session.insuranceMinor,
                List.copyOf(session.shoe),
                List.copyOf(session.player),
                List.copyOf(session.dealer),
                session.doubled,
                session.awaitingPlayer,
                session.awaitingInsurance,
                session.settling,
                session.outcome,
                false,
                false,
                false,
                false,
                false,
                session.createdAtMs);
    }

    private static BlackjackSessionStore.StoredSession withProgress(
            BlackjackSessionStore.StoredSession s,
            boolean stakeDone,
            boolean doubleDone,
            boolean winDone,
            boolean insDone,
            boolean insWinDone) {
        return new BlackjackSessionStore.StoredSession(
                s.playerId(),
                s.stakeMinor(),
                s.stakeHold(),
                s.doubleHold(),
                s.insuranceHold(),
                s.insuranceMinor(),
                s.shoe(),
                s.playerCards(),
                s.dealerCards(),
                s.doubled(),
                s.awaitingPlayer(),
                s.awaitingInsurance(),
                s.settling(),
                s.outcome(),
                stakeDone,
                doubleDone,
                winDone,
                insDone,
                insWinDone,
                s.createdAtMs());
    }

    static long winTransferMinor(BlackjackMath.Outcome outcome, long totalStake) {
        return switch (outcome) {
            case PLAYER_BJ -> (totalStake * 3L) / 2L;
            case PLAYER_WIN, DEALER_BUST -> totalStake;
            default -> 0L;
        };
    }

    private static String outcomeLabel(BlackjackMath.Outcome o) {
        return switch (o) {
            case PLAYER_BJ -> "ブラックジャック! 3:2";
            case PLAYER_WIN, DEALER_BUST -> "勝ち 1:1";
            case PUSH -> "引き分け";
            case DEALER_BJ, DEALER_WIN, PLAYER_BUST -> "負け";
        };
    }

    private void release(ActiveEconomy eco, OperationId holdOp, String key) {
        eco.currency.releaseHoldAsync(
                new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx));
    }

    static String uniqueIdemKey(String prefix, UUID playerId) {
        return prefix + "-" + playerId + "-" + UUID.randomUUID();
    }

    static Void requireOk(CurrencyService.PostingResult result, String op) {
        if (result == null || result.errorCode() != FuguErrorCode.OK) {
            String code = result == null ? "NULL" : result.errorCode().name();
            throw new IllegalStateException(op + " failed: " + code);
        }
        return null;
    }

    private CompletableFuture<Void> releaseAsVoid(
            ActiveEconomy eco, OperationId holdOp, String key) {
        return eco.currency
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx))
                .thenApply(r -> requireOk(r, "release"));
    }

    private CompletableFuture<Void> captureAsVoid(
            ActiveEconomy eco, OperationId holdOp, String key) {
        return eco.currency
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(new IdempotencyKey(key), holdOp, eco.ctx))
                .thenApply(r -> requireOk(r, "capture"));
    }

    private ActiveEconomy economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return new ActiveEconomy(currencyRsp.getProvider(), status.adoptedContext().get());
    }

    record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    static final class Session {
        final UUID playerId;
        final long stakeMinor;
        final OperationId stakeHold;
        OperationId doubleHold;
        OperationId insuranceHold;
        long insuranceMinor;
        final List<BlackjackMath.Card> shoe;
        final List<BlackjackMath.Card> player;
        final List<BlackjackMath.Card> dealer;
        final long createdAtMs;
        boolean doubled;
        boolean doubleInFlight;
        boolean insuranceInFlight;
        boolean awaitingPlayer;
        boolean awaitingInsurance;
        boolean settling;
        BlackjackMath.Outcome outcome;

        Session(
                UUID playerId,
                long stakeMinor,
                OperationId stakeHold,
                List<BlackjackMath.Card> shoe,
                List<BlackjackMath.Card> player,
                List<BlackjackMath.Card> dealer,
                long createdAtMs) {
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.stakeHold = stakeHold;
            this.shoe = shoe;
            this.player = player;
            this.dealer = dealer;
            this.createdAtMs = createdAtMs;
        }
    }
}
