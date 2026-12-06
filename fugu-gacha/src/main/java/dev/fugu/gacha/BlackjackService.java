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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * BJ (D-054 thin+): hit/stand/double + insurance when dealer Ace. No split/FSM. Stake GUI is thin.
 * Stake hold player→treasury; insurance = half stake, pays 2:1 on dealer BJ.
 */
public final class BlackjackService {
    static final String HOLD_REASON_STAKE = "blackjack";
    static final String HOLD_REASON_INSURANCE = "blackjack_insurance";
    static final String HOLD_REASON_DOUBLE = "blackjack_double";

    private final JavaPlugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final int decks;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final PurchaseGuard dealGuard = new PurchaseGuard();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<Void>> inFlightSettlements = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastStakeByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, CasinoWireCodec.BlackjackView> lastViews = new ConcurrentHashMap<>();
    private volatile CasinoStatsStore statsStore;
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;

    public BlackjackService(JavaPlugin plugin, CasinoWagerGate dailyWagers) {
        this.plugin = plugin;
        this.dailyWagers = dailyWagers;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
        this.decks = Math.max(1, plugin.getConfig().getInt("blackjack-decks", 6));
    }

    public void setStatsStore(CasinoStatsStore statsStore) {
        this.statsStore = statsStore;
    }

    public void setEventSink(CasinoEventSink sink) {
        this.eventSink = sink == null ? CasinoEventSink.NOOP : sink;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("blackjack-enabled", false);
    }

    public int scale() {
        return scale;
    }

    public long lastStakeMinor(UUID playerId) {
        return playerId == null ? 0L : lastStakeByPlayer.getOrDefault(playerId, 0L);
    }

    public CasinoWireCodec.BlackjackView companionView(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.BlackjackView.IDLE;
        }
        Session session = sessions.get(playerId);
        if (session != null) {
            synchronized (session) {
                boolean hideHole = session.awaitingPlayer || session.awaitingInsurance;
                List<Integer> pCards = new ArrayList<>(session.player.size());
                for (BlackjackMath.Card c : session.player) {
                    pCards.add(CasinoWireCodec.BlackjackView.packCard(c));
                }
                List<Integer> dCards = new ArrayList<>(session.dealer.size());
                for (int i = 0; i < session.dealer.size(); i++) {
                    // Anti-cheat: pack dealer hole card as 0 until player turn ends.
                    dCards.add(hideHole && i > 0 ? 0 : CasinoWireCodec.BlackjackView.packCard(session.dealer.get(i)));
                }
                BlackjackMath.HandValue pv = BlackjackMath.value(session.player);
                int dealerVis =
                        hideHole && !session.dealer.isEmpty()
                                ? session.dealer.get(0).blackjackValue()
                                : BlackjackMath.value(session.dealer).total();
                String phase =
                        session.awaitingInsurance
                                ? "INSURANCE"
                                : session.awaitingPlayer ? "PLAYING" : "SETTLED";
                long stake = session.doubled ? session.stakeMinor * 2L : session.stakeMinor;
                boolean canDouble = session.awaitingPlayer && !session.doubled && session.player.size() == 2;
                boolean canSurrender = session.awaitingPlayer && !session.doubled && session.player.size() == 2;
                return new CasinoWireCodec.BlackjackView(
                        phase,
                        stake,
                        session.doubled,
                        canDouble,
                        canSurrender,
                        List.copyOf(pCards),
                        List.copyOf(dCards),
                        pv.total(),
                        pv.soft(),
                        dealerVis,
                        "");
            }
        }
        return lastViews.getOrDefault(playerId, CasinoWireCodec.BlackjackView.IDLE);
    }

    public void start() {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                recoverOrphanHolds(online);
                            }
                        },
                        40L);
    }

    public void shutdown() {
        for (UUID playerId : List.copyOf(sessions.keySet())) {
            Session session = sessions.remove(playerId);
            if (session == null) {
                continue;
            }
            releaseSessionOnShutdown(session);
        }
        List<CompletableFuture<Void>> pending = List.copyOf(inFlightSettlements);
        if (!pending.isEmpty()) {
            try {
                CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                        .get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "blackjack shutdown settlement await failed", ex);
            }
        }
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        synchronized (session) {
            if (sessions.get(player.getUniqueId()) != session) {
                return;
            }
            if (session.actionInFlight) {
                session.quitRequested = true;
                return;
            }
            settleForQuitLocked(player, session);
        }
    }

    private void settleForQuitLocked(Player player, Session session) {
        ActiveEconomy eco = economy();
        if (eco == null) {
            plugin.getLogger()
                    .warning(
                            "blackjack quit settle deferred to orphan recovery player="
                                    + player.getUniqueId()
                                    + " session="
                                    + session.sessionId);
            sessions.remove(player.getUniqueId(), session);
            return;
        }
        session.awaitingInsurance = false;
        session.awaitingPlayer = false;
        if (!BlackjackMath.isBust(session.player)
                && !BlackjackMath.isBlackjack(session.player)
                && !BlackjackMath.isBlackjack(session.dealer)) {
            BlackjackMath.dealerPlay(session.shoe, session.dealer);
        }
        finish(player, eco, session, BlackjackMath.resolve(session.player, session.dealer));
    }

    private void releaseSessionOnShutdown(Session session) {
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        List<OperationId> holds = new ArrayList<>();
        holds.add(session.stakeHold);
        if (session.doubleHold != null) {
            holds.add(session.doubleHold);
        }
        if (session.insuranceHold != null) {
            holds.add(session.insuranceHold);
        }
        for (OperationId op : holds) {
            try {
                CurrencyService.PostingResult rel =
                        eco.currency
                                .releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                new IdempotencyKey("bj-shutdown-rel-" + op.value()),
                                                op,
                                                eco.ctx))
                                .get(3L, TimeUnit.SECONDS);
                if (isResultOk(rel)) {
                    dailyWagers.voidHold(op.value());
                } else {
                    plugin.getLogger()
                            .warning(
                                    "blackjack shutdown release non-ok op="
                                            + op.value()
                                            + " code="
                                            + (rel == null ? "null" : rel.errorCode()));
                }
            } catch (Exception ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "blackjack shutdown release failed op=" + op.value(),
                                ex);
            }
        }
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
        if (!dealGuard.enter(playerId)) {
            player.sendMessage("§eBJ開始処理中です§r — 少し待ってからもう一度");
            return;
        }
        CasinoWagerGate.Attempt pendingWager = null;
        boolean handedOff = false;
        try {
            DealBlockReason block =
                    checkDealBlock(sessions.containsKey(playerId), orphanScanInFlight.contains(playerId));
            if (block == DealBlockReason.SESSION_ACTIVE) {
                player.sendMessage("進行中のハンドがあります — /blackjack status");
                return;
            }
            if (block == DealBlockReason.ORPHAN_SCAN_ACTIVE) {
                player.sendMessage("§e未精算賭け金の返却処理中です§r — 少し待ってからもう一度");
                return;
            }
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
            pendingWager = wager;
            String idem = "bj-deal-" + playerId + "-" + UUID.randomUUID();
            player.sendMessage(
                    "BJ 仮押さえ中… 賭け金="
                            + BlackjackMath.formatMinor(stake, scale)
                            + (forceDealerAce ? " [smoke: dealer A]" : ""));
            eco.currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    new PlayerId(treasury.toString()),
                                    Money.ofMinor(currencyId, stake),
                                    eco.ctx,
                                    HOLD_REASON_STAKE,
                                    Optional.empty()))
                    .whenComplete(
                            (hold, err) -> {
                                if (!runOnMain(
                                        () ->
                                                afterDealHold(
                                                        player,
                                                        eco,
                                                        stake,
                                                        hold,
                                                        err,
                                                        forceDealerAce,
                                                        wager))) {
                                    dealGuard.leave(playerId);
                                    releaseHoldOnAbort(
                                            eco, hold, err, "bj-rel-shutdown-", wager);
                                }
                            });
            handedOff = true;
        } catch (RuntimeException ex) {
            if (pendingWager != null) {
                dailyWagers.refund(pendingWager);
            }
            plugin.getLogger().log(Level.WARNING, "blackjack deal failed player=" + playerId, ex);
            player.sendMessage("BJ開始失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                dealGuard.leave(playerId);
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
        UUID playerId = player.getUniqueId();
        try {
            if (err != null
                    || !isResultOk(hold)
                    || hold.operationId().isEmpty()) {
                dailyWagers.refund(wager);
                if (player.isOnline()) {
                    player.sendMessage("BJ開始失敗: 残高不足または仮押さえ失敗");
                }
                return;
            }
            OperationId stakeHold = hold.operationId().get();
            if (!plugin.isEnabled() || !player.isOnline() || sessions.containsKey(playerId)) {
                release(eco, stakeHold, "bj-rel-dup-" + stakeHold.value());
                dailyWagers.refund(wager);
                if (player.isOnline()) {
                    player.sendMessage("BJ開始失敗: セッション競合");
                }
                return;
            }
            dailyWagers.attach(wager, stakeHold.value());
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
                        dealerCards);
        sessions.put(player.getUniqueId(), session);
        lastStakeByPlayer.put(player.getUniqueId(), stake);

        player.sendMessage(
                "あなた: "
                        + BlackjackMath.formatHand(playerCards)
                        + "  ディーラー: "
                        + dealerCards.get(0).label()
                        + " ??");

        // Insurance window when Ace up (before peek settle).
        if (dealerCards.get(0).rank() == 1) {
            session.awaitingInsurance = true;
            long half = stake / 2L;
            player.sendMessage("========== 保険タイム ==========");
            player.sendMessage(
                    "ディーラー表が A → 半額 "
                            + BlackjackMath.formatMinor(half, scale)
                            + " で保険可（ディーラーBJなら 2:1）");
            player.sendMessage("/blackjack insurance  …かける");
            player.sendMessage("/blackjack no         …かけない（このあと hit/stand）");
            player.sendMessage("==============================");
            eventSink.onStateChanged(player.getUniqueId(), "ディーラー表 A！ 保険を選びますか？");
            return;
        }

        boolean pBj = BlackjackMath.isBlackjack(playerCards);
        boolean dBj = BlackjackMath.isBlackjack(dealerCards);
        if (pBj || dBj) {
            finish(player, eco, session, BlackjackMath.resolve(playerCards, dealerCards));
            return;
        }
        session.awaitingPlayer = true;
        player.sendMessage("/blackjack hit | stand | double | surrender");
        eventSink.onStateChanged(player.getUniqueId(), "配札完了！ HIT / STAND / DOUBLE / SURRENDER");
        } finally {
            dealGuard.leave(playerId);
        }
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
        boolean handedOff = false;
        synchronized (session) {
            if (session.actionInFlight) {
                player.sendMessage("§e操作処理中です§r — 少し待ってからもう一度");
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
            if (session.insuranceHold != null) {
                player.sendMessage("すでに保険をかけています — /blackjack no は不要、行動待ちへ進みます");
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
            session.actionInFlight = true;
            try {
                String idem = "bj-ins-" + session.sessionId + "-" + UUID.randomUUID();
                player.sendMessage("保険 仮押さえ中… " + BlackjackMath.formatMinor(half, scale));
                eco.currency
                        .holdFundsAsync(
                                new CurrencyService.HoldRequest(
                                        new IdempotencyKey(idem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        new PlayerId(treasury.toString()),
                                        Money.ofMinor(currencyId, half),
                                        eco.ctx,
                                        HOLD_REASON_INSURANCE,
                                        Optional.empty()))
                        .whenComplete(
                                (hold, err) -> {
                                    if (!runOnMain(
                                            () ->
                                                    afterInsuranceHold(
                                                            player, eco, session, half, hold, err, wager))) {
                                        synchronized (session) {
                                            session.actionInFlight = false;
                                        }
                                        releaseHoldOnAbort(
                                                eco, hold, err, "bj-rel-ins-shutdown-", wager);
                                    }
                                });
                handedOff = true;
            } catch (RuntimeException ex) {
                dailyWagers.refund(wager);
                plugin.getLogger().log(Level.WARNING, "blackjack insurance failed", ex);
                player.sendMessage("保険失敗（処理エラー）");
            } finally {
                if (!handedOff) {
                    session.actionInFlight = false;
                }
            }
        }
    }

    private void afterInsuranceHold(
            Player player,
            ActiveEconomy eco,
            Session session,
            long half,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        synchronized (session) {
            try {
                Session live = sessions.get(player.getUniqueId());
                if (live != session || !session.awaitingInsurance) {
                    if (hold != null && hold.operationId().isPresent()) {
                        OperationId staleOp = hold.operationId().get();
                        release(eco, staleOp, "bj-rel-ins-stale-" + staleOp.value());
                    }
                    dailyWagers.refund(wager);
                    return;
                }
                if (err != null
                        || !isResultOk(hold)
                        || hold.operationId().isEmpty()) {
                    dailyWagers.refund(wager);
                    if (player.isOnline()) {
                        player.sendMessage("保険失敗: 残高不足 — /blackjack no で続行可");
                    }
                    if (session.quitRequested || !player.isOnline()) {
                        settleForQuitLocked(player, session);
                    }
                    return;
                }
                OperationId insOp = hold.operationId().get();
                dailyWagers.attach(wager, insOp.value());
                session.insuranceHold = insOp;
                session.insuranceMinor = half;
                if (player.isOnline()) {
                    player.sendMessage("保険 OK");
                }
                if (session.quitRequested || !player.isOnline()) {
                    settleForQuitLocked(player, session);
                    return;
                }
                resolveAfterInsurance(player, eco, session);
            } finally {
                session.actionInFlight = false;
            }
        }
    }

    public void declineInsurance(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("ハンドがありません — /blackjack <金額>");
            return;
        }
        synchronized (session) {
            if (session.actionInFlight) {
                player.sendMessage("§e操作処理中です§r — 少し待ってからもう一度");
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
        player.sendMessage("/blackjack hit | stand | double | surrender");
        eventSink.onStateChanged(player.getUniqueId(), "アクションを選択！");
    }

    public void hit(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return;
        }
        synchronized (session) {
            if (!checkPlayableLocked(player, session)) {
                return;
            }
            if (session.doubled) {
                player.sendMessage("ダブル後はヒットできません");
                return;
            }
            ActiveEconomy eco = economy();
            if (eco == null) {
                player.sendMessage("経済が落ちています — 運営に連絡");
                return;
            }
            session.player.add(BlackjackMath.draw(session.shoe));
            player.sendMessage("ヒット → " + BlackjackMath.formatHand(session.player));
            if (BlackjackMath.isBust(session.player)) {
                session.awaitingPlayer = false;
                finish(player, eco, session, BlackjackMath.Outcome.PLAYER_BUST);
            } else {
                eventSink.onStateChanged(player.getUniqueId(), "ヒット！ 現在合計 " + BlackjackMath.value(session.player).total());
            }
        }
    }

    /** Surrender on initial 2 cards: forfeit half stake and reclaim half. */
    public void surrender(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return;
        }
        synchronized (session) {
            if (!checkPlayableLocked(player, session)) {
                return;
            }
            if (session.player.size() != 2 || session.doubled) {
                player.sendMessage("サレンダーは最初の2枚のときだけ可能です");
                return;
            }
            ActiveEconomy eco = economy();
            if (eco == null) {
                player.sendMessage("経済が有効ではありません");
                return;
            }
            UUID playerId = player.getUniqueId();
            session.awaitingPlayer = false;
            sessions.remove(playerId, session);
            dailyWagers.commit(session.stakeHold.value());
            OperationId insHold = session.insuranceHold;
            long insMinor = session.insuranceMinor;
            if (insHold != null) {
                dailyWagers.commit(insHold.value());
            }
            long refundHalf = session.stakeMinor / 2L;
            saveSettledView(playerId, session, "サレンダー (半額返還)");
            CompletableFuture<Void> chain =
                    captureOk(eco, session.stakeHold, "bj-cap-sur-" + session.stakeHold.value(), "bj-surrender-capture");
            if (insHold != null) {
                chain =
                        chain.thenCompose(
                                ignored ->
                                        captureOk(
                                                eco,
                                                insHold,
                                                "bj-cap-ins-" + insHold.value(),
                                                "bj-ins-capture"));
            }
            if (refundHalf > 0L) {
                long refundAmt = refundHalf;
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                eco.currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey("bj-sur-ref-" + session.sessionId),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, refundAmt),
                                                                eco.ctx,
                                                                "blackjack_surrender_refund")),
                                                "bj-surrender-refund"));
            }
            final long totalWagered = session.stakeMinor + (insHold != null ? insMinor : 0L);
            final CompletableFuture<Void> tracked = chain;
            inFlightSettlements.add(tracked);
            tracked.whenComplete(
                    (ok, err) -> {
                        inFlightSettlements.remove(tracked);
                        if (err == null && statsStore != null) {
                            statsStore.recordRound(playerId, totalWagered, refundHalf, false);
                        }
                        runOnMain(
                                () -> {
                                    Player target = Bukkit.getPlayer(playerId);
                                    if (target != null && target.isOnline()) {
                                        if (err != null) {
                                            target.sendMessage("§cサレンダー精算エラー");
                                        } else {
                                            target.sendMessage(
                                                    "§e[BJ] サレンダー — 半額 "
                                                            + BlackjackMath.formatMinor(refundHalf, scale)
                                                            + " コインを返却しました");
                                            CasinoJuice.playWinFx(
                                                    plugin, target, CasinoJuice.Tier.LOSS, "BLACKJACK", refundHalf, 0L, 0, scale);
                                        }
                                    }
                                    eventSink.onJuiceEvent(
                                            playerId,
                                            CasinoJuice.Tier.LOSS,
                                            "サレンダー",
                                            "半額返還 +" + BlackjackMath.formatMinor(refundHalf, scale),
                                            refundHalf,
                                            -(session.stakeMinor - refundHalf),
                                            0L,
                                            50);
                                    eventSink.onStateChanged(playerId, "サレンダーしました（半額返却）");
                                });
                    });
        }
    }

    public void stand(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return;
        }
        synchronized (session) {
            if (!checkPlayableLocked(player, session)) {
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
    }

    public void doubleDown(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("進行中のハンドなし — /blackjack <金額>");
            return;
        }
        synchronized (session) {
            if (!checkPlayableLocked(player, session)) {
                return;
            }
            if (session.player.size() != 2 || session.doubled) {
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
            boolean handedOff = false;
            session.actionInFlight = true;
            try {
                String idem = "bj-dbl-" + session.sessionId + "-" + UUID.randomUUID();
                player.sendMessage("ダブル 仮押さえ中…");
                eco.currency
                        .holdFundsAsync(
                                new CurrencyService.HoldRequest(
                                        new IdempotencyKey(idem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        new PlayerId(treasury.toString()),
                                        Money.ofMinor(currencyId, session.stakeMinor),
                                        eco.ctx,
                                        HOLD_REASON_DOUBLE,
                                        Optional.empty()))
                        .whenComplete(
                                (hold, err) -> {
                                    if (!runOnMain(
                                            () ->
                                                    afterDoubleHold(
                                                            player, eco, session, hold, err, wager))) {
                                        synchronized (session) {
                                            session.actionInFlight = false;
                                        }
                                        releaseHoldOnAbort(
                                                eco, hold, err, "bj-rel-dbl-shutdown-", wager);
                                    }
                                });
                handedOff = true;
            } catch (RuntimeException ex) {
                dailyWagers.refund(wager);
                plugin.getLogger().log(Level.WARNING, "blackjack double failed", ex);
                player.sendMessage("ダブル失敗（処理エラー）");
            } finally {
                if (!handedOff) {
                    session.actionInFlight = false;
                }
            }
        }
    }

    private void afterDoubleHold(
            Player player,
            ActiveEconomy eco,
            Session session,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        synchronized (session) {
            try {
                Session live = sessions.get(player.getUniqueId());
                if (live != session || !session.awaitingPlayer) {
                    if (hold != null && hold.operationId().isPresent()) {
                        release(eco, hold.operationId().get(), "bj-rel-stale-" + hold.operationId().get().value());
                    }
                    dailyWagers.refund(wager);
                    if (player.isOnline()) {
                        player.sendMessage("ダブル失敗: セッション無効");
                    }
                    return;
                }
                if (err != null
                        || !isResultOk(hold)
                        || hold.operationId().isEmpty()) {
                    dailyWagers.refund(wager);
                    if (player.isOnline()) {
                        player.sendMessage("ダブル失敗: 残高不足");
                    }
                    if (session.quitRequested || !player.isOnline()) {
                        settleForQuitLocked(player, session);
                    }
                    return;
                }
                OperationId dblOp = hold.operationId().get();
                dailyWagers.attach(wager, dblOp.value());
                session.doubleHold = dblOp;
                session.doubled = true;
                session.player.add(BlackjackMath.draw(session.shoe));
                if (player.isOnline()) {
                    player.sendMessage("ダブル → " + BlackjackMath.formatHand(session.player));
                }
                session.awaitingPlayer = false;
                if (BlackjackMath.isBust(session.player)) {
                    finish(player, eco, session, BlackjackMath.Outcome.PLAYER_BUST);
                    return;
                }
                BlackjackMath.dealerPlay(session.shoe, session.dealer);
                finish(player, eco, session, BlackjackMath.resolve(session.player, session.dealer));
            } finally {
                session.actionInFlight = false;
            }
        }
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

    private boolean checkPlayableLocked(Player player, Session session) {
        if (session.actionInFlight) {
            player.sendMessage("§e操作処理中です§r — 少し待ってからもう一度");
            return false;
        }
        if (session.awaitingInsurance) {
            player.sendMessage("先に保険を決めてください — /blackjack insurance | no");
            return false;
        }
        if (!session.awaitingPlayer) {
            player.sendMessage("このハンドは操作できません");
            return false;
        }
        return true;
    }

    private void finish(
            Player player, ActiveEconomy eco, Session session, BlackjackMath.Outcome outcome) {
        UUID playerId = player.getUniqueId();
        sessions.remove(playerId, session);
        dailyWagers.commit(session.stakeHold.value());
        if (session.doubleHold != null) {
            dailyWagers.commit(session.doubleHold.value());
        }
        if (session.insuranceHold != null) {
            dailyWagers.commit(session.insuranceHold.value());
        }
        long totalStake = session.doubled ? session.stakeMinor * 2L : session.stakeMinor;
        long baseProfit = winTransferMinor(outcome, totalStake);
        boolean playerKeepsStake =
                outcome == BlackjackMath.Outcome.PUSH
                        || outcome == BlackjackMath.Outcome.PLAYER_WIN
                        || outcome == BlackjackMath.Outcome.PLAYER_BJ
                        || outcome == BlackjackMath.Outcome.DEALER_BUST;
        boolean isPush = outcome == BlackjackMath.Outcome.PUSH;
        long basePayout = playerKeepsStake ? totalStake + baseProfit : 0L;
        saveSettledView(playerId, session, outcomeLabel(outcome));

        int priorStreak = statsStore == null ? 0 : statsStore.getStats(playerId).currentStreak();
        long miniJp = 0L;
        if (outcome == BlackjackMath.Outcome.PLAYER_BJ
                && (priorStreak + 1) >= CasinoStatsStore.FEVER_STREAK_THRESHOLD
                && statsStore != null) {
            miniJp = statsStore.claimJackpotSlice(playerId, 2500, 10_000L);
        }
        final long jpBonus = miniJp;
        long profit = baseProfit + jpBonus;

        if (player.isOnline()) {
            player.sendMessage(
                    "ディーラー: "
                            + BlackjackMath.formatHand(session.dealer)
                            + " → "
                            + outcomeLabel(outcome));
        }

        CompletableFuture<Void> mainChain;
        if (playerKeepsStake) {
            mainChain =
                    releaseOk(eco, session.stakeHold, "bj-rel-" + session.stakeHold.value(), "bj-release");
            if (session.doubleHold != null) {
                OperationId dbl = session.doubleHold;
                mainChain =
                        mainChain.thenCompose(
                                ignored -> releaseOk(eco, dbl, "bj-rel-" + dbl.value(), "bj-dbl-release"));
            }
            if (profit > 0) {
                long profitFinal = profit;
                mainChain =
                        mainChain.thenCompose(
                                ignored ->
                                        requireOk(
                                                eco.currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(
                                                                        "bj-win-" + session.sessionId),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, profitFinal),
                                                                eco.ctx,
                                                                "blackjack_win")),
                                                "bj-win-transfer"));
            }
        } else {
            mainChain =
                    captureOk(eco, session.stakeHold, "bj-cap-" + session.stakeHold.value(), "bj-capture");
            if (session.doubleHold != null) {
                OperationId dbl = session.doubleHold;
                mainChain =
                        mainChain.thenCompose(
                                ignored -> captureOk(eco, dbl, "bj-cap-" + dbl.value(), "bj-dbl-capture"));
            }
        }

        CompletableFuture<Void> insChain = CompletableFuture.completedFuture(null);
        if (session.insuranceHold != null) {
            OperationId ins = session.insuranceHold;
            long insAmt = session.insuranceMinor;
            if (BlackjackMath.isBlackjack(session.dealer)) {
                insChain =
                        releaseOk(eco, ins, "bj-rel-ins-" + ins.value(), "bj-ins-release")
                                .thenCompose(
                                        ignored ->
                                                requireOk(
                                                        eco.currency.transferAsync(
                                                                new CurrencyService.TransferRequest(
                                                                        new IdempotencyKey(
                                                                                "bj-ins-win-"
                                                                                        + session.sessionId),
                                                                        new PlayerId(treasury.toString()),
                                                                        new PlayerId(playerId.toString()),
                                                                        Money.ofMinor(
                                                                                currencyId,
                                                                                insAmt * 2L),
                                                                        eco.ctx,
                                                                        "blackjack_insurance_win")),
                                                        "bj-ins-transfer"));
            } else {
                insChain = captureOk(eco, ins, "bj-cap-ins-" + ins.value(), "bj-ins-capture");
            }
        }

        java.util.concurrent.atomic.AtomicBoolean mainFailed =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        CompletableFuture<Void> trackedMain =
                mainChain.whenComplete(
                        (ok, mainErr) -> {
                            if (mainErr != null) {
                                mainFailed.set(true);
                            }
                        });
        CompletableFuture<Void> allSettled = CompletableFuture.allOf(trackedMain, insChain);
        final boolean hadInsurance = session.insuranceHold != null;
        final boolean insuranceWon = hadInsurance && BlackjackMath.isBlackjack(session.dealer);
        final long insAmtMsg = session.insuranceMinor;
        final long profitMsg = profit;
        final boolean keepMsg = playerKeepsStake;
        final long totalMsg = totalStake;
        final long basePayoutFinal = basePayout;
        final boolean isPushFinal = isPush;
        final BlackjackMath.Outcome finalOutcome = outcome;
        inFlightSettlements.add(allSettled);
        allSettled.whenComplete(
                (ok, err) -> {
                    inFlightSettlements.remove(allSettled);
                    boolean mainErrNow = mainFailed.get();
                    if (mainErrNow && jpBonus > 0L && statsStore != null) {
                        statsStore.refundJackpotClaim(playerId, jpBonus);
                    }
                    int computedStreak = priorStreak;
                    if (!mainErrNow && statsStore != null) {
                        var upd = statsStore.recordRound(playerId, totalMsg, basePayoutFinal, isPushFinal);
                        computedStreak = upd.stats().currentStreak();
                        if (jpBonus > 0L) {
                            statsStore.recordBestPayout(playerId, basePayoutFinal + jpBonus);
                        }
                    }
                    final int streakNow = computedStreak;
                    settlementCallback(
                                    playerId,
                                    session.sessionId,
                                    hadInsurance,
                                    insuranceWon,
                                    insAmtMsg,
                                    profitMsg,
                                    keepMsg,
                                    totalMsg)
                            .accept(ok, err);
                    runOnMain(
                            () -> {
                                long totalReturn = keepMsg ? (totalMsg + profitMsg) : 0L;
                                int multBps =
                                        finalOutcome == BlackjackMath.Outcome.PLAYER_BJ
                                                ? 250
                                                : (profitMsg > 0L ? 200 : (keepMsg ? 100 : 0));
                                CasinoJuice.Tier tier =
                                        profitMsg > 0L
                                                ? (finalOutcome == BlackjackMath.Outcome.PLAYER_BJ && jpBonus == 0L
                                                        ? CasinoJuice.Tier.BIG_WIN
                                                        : CasinoJuice.classifyWin(multBps, jpBonus))
                                                : (keepMsg ? CasinoJuice.Tier.NONE : CasinoJuice.Tier.LOSS);
                                Player online = Bukkit.getPlayer(playerId);
                                if (!mainErrNow && online != null && online.isOnline()) {
                                    CasinoJuice.playWinFx(
                                            plugin, online, tier, "BLACKJACK", totalReturn, jpBonus, streakNow, scale);
                                }
                                String title = outcomeLabel(finalOutcome);
                                String sub =
                                        profitMsg > 0L
                                                ? "+" + BlackjackMath.formatMinor(totalReturn, scale) + " コイン"
                                                : (keepMsg ? "引き分け返却" : "-" + BlackjackMath.formatMinor(totalMsg, scale) + " コイン");
                                eventSink.onJuiceEvent(
                                        playerId,
                                        tier,
                                        title,
                                        sub,
                                        totalReturn,
                                        keepMsg ? profitMsg : -totalMsg,
                                        jpBonus,
                                        multBps);
                                eventSink.onStateChanged(playerId, title + " " + sub);
                            });
                });
    }

    private void saveSettledView(UUID playerId, Session session, String outcomeLabel) {
        List<Integer> pCards = new ArrayList<>(session.player.size());
        for (BlackjackMath.Card c : session.player) {
            pCards.add(CasinoWireCodec.BlackjackView.packCard(c));
        }
        List<Integer> dCards = new ArrayList<>(session.dealer.size());
        for (BlackjackMath.Card c : session.dealer) {
            dCards.add(CasinoWireCodec.BlackjackView.packCard(c));
        }
        BlackjackMath.HandValue pv = BlackjackMath.value(session.player);
        BlackjackMath.HandValue dv = BlackjackMath.value(session.dealer);
        long stake = session.doubled ? session.stakeMinor * 2L : session.stakeMinor;
        lastViews.put(
                playerId,
                new CasinoWireCodec.BlackjackView(
                        "SETTLED",
                        stake,
                        session.doubled,
                        false,
                        false,
                        List.copyOf(pCards),
                        List.copyOf(dCards),
                        pv.total(),
                        pv.soft(),
                        dv.total(),
                        outcomeLabel));
    }

    private java.util.function.BiConsumer<Void, Throwable> settlementCallback(
            UUID playerId,
            UUID sessionId,
            boolean hadInsurance,
            boolean insuranceWon,
            long insAmtMsg,
            long profitMsg,
            boolean keepMsg,
            long totalMsg) {
        return (ok, err) -> {
            if (err != null) {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "blackjack settle failed player="
                                        + playerId
                                        + " session="
                                        + sessionId,
                                err);
            }
            runOnMain(
                    () -> {
                        Player target = Bukkit.getPlayer(playerId);
                        if (target == null || !target.isOnline()) {
                            return;
                        }
                        if (err != null) {
                            target.sendMessage("§c精算エラー（運営確認）: " + err.getMessage());
                            return;
                        }
                        if (insuranceWon) {
                            target.sendMessage(
                                    "保険当たり +"
                                            + BlackjackMath.formatMinor(insAmtMsg * 2L, scale)
                                            + "（保険stake返却）");
                        } else if (hadInsurance) {
                            target.sendMessage(
                                    "保険没収 " + BlackjackMath.formatMinor(insAmtMsg, scale));
                        }
                        if (profitMsg > 0) {
                            target.sendMessage(
                                    "受け取り +"
                                            + BlackjackMath.formatMinor(profitMsg, scale)
                                            + "（stake返却済み）");
                        } else if (keepMsg) {
                            target.sendMessage("賭け金を返却");
                        } else {
                            target.sendMessage(
                                    "賭け金を没収 " + BlackjackMath.formatMinor(totalMsg, scale));
                        }
                    });
        };
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null || !plugin.isEnabled()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (sessions.containsKey(playerId) || dealGuard.active(playerId)) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null || !orphanScanInFlight.add(playerId)) {
            return;
        }
        try {
            plugin.getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                boolean handedOffToRelease = false;
                                try {
                                    List<CurrencyService.OpenHold> orphans = new ArrayList<>();
                                    try {
                                        for (CurrencyService.OpenHold hold :
                                                eco.currency.listOpenHolds(
                                                        new PlayerId(playerId.toString()),
                                                        eco.ctx)) {
                                            if (isBlackjackHoldReason(hold.reason())) {
                                                orphans.add(hold);
                                            }
                                        }
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .warning(
                                                        "blackjack orphan scan failed: "
                                                                + ex.getMessage());
                                        return;
                                    }
                                    if (orphans.isEmpty()) {
                                        return;
                                    }
                                    handedOffToRelease =
                                            runOnMain(() -> releaseOrphans(player, eco, orphans));
                                } finally {
                                    if (!handedOffToRelease) {
                                        orphanScanInFlight.remove(playerId);
                                    }
                                }
                            });
        } catch (RuntimeException ex) {
            orphanScanInFlight.remove(playerId);
        }
    }

    private void releaseOrphans(
            Player player, ActiveEconomy eco, List<CurrencyService.OpenHold> orphans) {
        UUID playerId = player.getUniqueId();
        if (orphans.isEmpty() || sessions.containsKey(playerId) || dealGuard.active(playerId)) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        releaseOrphanHoldsAsync(
                eco.currency,
                eco.ctx,
                dailyWagers,
                playerId,
                orphans,
                orphanScanInFlight,
                hold ->
                        runOnMain(
                                () -> {
                                    if (player.isOnline()) {
                                        player.sendMessage(
                                                "§eブラックジャックの未精算賭け金 "
                                                        + BlackjackMath.formatMinor(
                                                                hold.amount().amountMinor(), scale)
                                                        + " を返却しました");
                                    }
                                }),
                plugin.getLogger());
    }

    static DealBlockReason checkDealBlock(boolean hasSession, boolean orphanScanning) {
        if (hasSession) {
            return DealBlockReason.SESSION_ACTIVE;
        }
        if (orphanScanning) {
            return DealBlockReason.ORPHAN_SCAN_ACTIVE;
        }
        return DealBlockReason.NONE;
    }

    enum DealBlockReason {
        NONE,
        SESSION_ACTIVE,
        ORPHAN_SCAN_ACTIVE
    }

    static CompletableFuture<Void> releaseOrphanHoldsAsync(
            CurrencyService currency,
            ControlContext ctx,
            CasinoWagerGate dailyWagers,
            UUID playerId,
            List<CurrencyService.OpenHold> orphans,
            Set<UUID> orphanScanInFlight,
            Consumer<CurrencyService.OpenHold> onReleased,
            Logger logger) {
        if (orphans == null || orphans.isEmpty()) {
            orphanScanInFlight.remove(playerId);
            return CompletableFuture.completedFuture(null);
        }
        AtomicInteger remaining = new AtomicInteger(orphans.size());
        List<CompletableFuture<Void>> futures = new ArrayList<>(orphans.size());
        for (CurrencyService.OpenHold hold : orphans) {
            CompletableFuture<Void> single;
            try {
                single =
                        requireOk(
                                        currency.releaseHoldAsync(
                                                new CurrencyService.ReleaseRequest(
                                                        new IdempotencyKey(
                                                                "bj-orphan-rel-"
                                                                        + hold.operationId()
                                                                                .value()),
                                                        hold.operationId(),
                                                        ctx)),
                                        "bj-orphan-release")
                                .handle(
                                        (ok, err) -> {
                                            try {
                                                if (err != null) {
                                                    if (logger != null) {
                                                        logger.warning(
                                                                "blackjack orphan release failed "
                                                                        + hold.operationId()
                                                                                .value()
                                                                        + " "
                                                                        + err.getMessage());
                                                    }
                                                    return (Void) null;
                                                }
                                                dailyWagers.voidHold(hold.operationId().value());
                                                if (logger != null) {
                                                    logger.info(
                                                            "blackjack orphan hold released player="
                                                                    + playerId
                                                                    + " amount="
                                                                    + hold.amount().amountMinor());
                                                }
                                                if (onReleased != null) {
                                                    onReleased.accept(hold);
                                                }
                                            } finally {
                                                if (remaining.decrementAndGet() == 0) {
                                                    orphanScanInFlight.remove(playerId);
                                                }
                                            }
                                            return (Void) null;
                                        });
            } catch (RuntimeException ex) {
                if (logger != null) {
                    logger.warning(
                            "blackjack orphan release dispatch failed "
                                    + hold.operationId().value()
                                    + " "
                                    + ex.getMessage());
                }
                if (remaining.decrementAndGet() == 0) {
                    orphanScanInFlight.remove(playerId);
                }
                single = CompletableFuture.completedFuture(null);
            }
            futures.add(single);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    static boolean isBlackjackHoldReason(String reason) {
        return HOLD_REASON_STAKE.equals(reason)
                || HOLD_REASON_INSURANCE.equals(reason)
                || HOLD_REASON_DOUBLE.equals(reason);
    }

    static boolean isResultOk(CurrencyService.PostingResult result) {
        return result != null && result.errorCode() == FuguErrorCode.OK;
    }

    static CompletableFuture<Void> requireOk(
            CompletableFuture<CurrencyService.PostingResult> future, String what) {
        return future.thenCompose(
                result -> {
                    if (!isResultOk(result)) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        what
                                                + " "
                                                + (result == null ? "null" : result.errorCode().name())));
                    }
                    return CompletableFuture.completedFuture(null);
                });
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
        requireOk(
                        eco.currency.releaseHoldAsync(
                                new CurrencyService.ReleaseRequest(
                                        new IdempotencyKey(key), holdOp, eco.ctx)),
                        "bj-release")
                .whenComplete(
                        (ok, err) -> {
                            if (err != null) {
                                plugin.getLogger()
                                        .warning(
                                                "blackjack release failed op="
                                                        + holdOp.value()
                                                        + " "
                                                        + err.getMessage());
                            }
                        });
    }

    private CompletableFuture<Void> releaseOk(
            ActiveEconomy eco, OperationId holdOp, String key, String what) {
        return requireOk(
                eco.currency.releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx)),
                what);
    }

    private CompletableFuture<Void> captureOk(
            ActiveEconomy eco, OperationId holdOp, String key, String what) {
        return requireOk(
                eco.currency.captureHoldAsync(
                        new CurrencyService.CaptureRequest(new IdempotencyKey(key), holdOp, eco.ctx)),
                what);
    }

    private void releaseHoldOnAbort(
            ActiveEconomy eco,
            CurrencyService.PostingResult hold,
            Throwable err,
            String keyPrefix,
            CasinoWagerGate.Attempt wager) {
        if (err == null && isResultOk(hold) && hold.operationId().isPresent()) {
            OperationId op = hold.operationId().get();
            release(eco, op, keyPrefix + op.value());
        }
        dailyWagers.refund(wager);
    }

    static boolean shouldRunUiOnMain(boolean primaryThread, boolean pluginEnabled) {
        return primaryThread || pluginEnabled;
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!shouldRunUiOnMain(false, plugin.isEnabled())) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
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

    private record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    private static final class Session {
        final UUID sessionId = UUID.randomUUID();
        final UUID playerId;
        final long stakeMinor;
        final OperationId stakeHold;
        OperationId doubleHold;
        OperationId insuranceHold;
        long insuranceMinor;
        final List<BlackjackMath.Card> shoe;
        final List<BlackjackMath.Card> player;
        final List<BlackjackMath.Card> dealer;
        boolean doubled;
        boolean awaitingPlayer;
        boolean awaitingInsurance;
        boolean actionInFlight;
        boolean quitRequested;

        Session(
                UUID playerId,
                long stakeMinor,
                OperationId stakeHold,
                List<BlackjackMath.Card> shoe,
                List<BlackjackMath.Card> player,
                List<BlackjackMath.Card> dealer) {
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.stakeHold = stakeHold;
            this.shoe = shoe;
            this.player = player;
            this.dealer = dealer;
        }
    }
}
