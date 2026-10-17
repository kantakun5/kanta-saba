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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * BJ (D-054 thin+): hit/stand/double + insurance when dealer Ace. No split/FSM. Stake GUI is thin.
 * Stake hold player→treasury; insurance = half stake, pays 2:1 on dealer BJ.
 */
public final class BlackjackService {
    private final JavaPlugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final int decks;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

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
        if (sessions.containsKey(player.getUniqueId())) {
            player.sendMessage("進行中のハンドがあります — /blackjack status");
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
        CasinoWagerGate.Attempt wager = dailyWagers.begin(player.getUniqueId(), stake);
        if (!wager.accepted()) {
            player.sendMessage(wager.message());
            return;
        }
        String idem = "bj-deal-" + player.getUniqueId() + "-" + System.currentTimeMillis();
        player.sendMessage(
                "BJ 仮押さえ中… 賭け金="
                        + BlackjackMath.formatMinor(stake, scale)
                        + (forceDealerAce ? " [smoke: dealer A]" : ""));
        eco.currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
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
    }

    private void afterDealHold(
            Player player,
            ActiveEconomy eco,
            long stake,
            CurrencyService.PostingResult hold,
            Throwable err,
            boolean forceDealerAce,
            CasinoWagerGate.Attempt wager) {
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
                        dealerCards);
        sessions.put(player.getUniqueId(), session);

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
            return;
        }

        boolean pBj = BlackjackMath.isBlackjack(playerCards);
        boolean dBj = BlackjackMath.isBlackjack(dealerCards);
        if (pBj || dBj) {
            finish(player, eco, session, BlackjackMath.resolve(playerCards, dealerCards));
            return;
        }
        session.awaitingPlayer = true;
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
        String idem = "bj-ins-" + player.getUniqueId() + "-" + System.currentTimeMillis();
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
        Session live = sessions.get(player.getUniqueId());
        if (live != session || !session.awaitingInsurance) {
            if (hold != null && hold.operationId().isPresent()) {
                release(eco, hold.operationId().get(), "bj-rel-ins-stale");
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
                player.sendMessage("経済が落ちています — 運営に連絡");
                return;
            }
            session.awaitingPlayer = false;
            finish(player, eco, session, BlackjackMath.Outcome.PLAYER_BUST);
        }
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
        String idem = "bj-dbl-" + player.getUniqueId() + "-" + System.currentTimeMillis();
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
        player.sendMessage("ダブル → " + BlackjackMath.formatHand(session.player));
        session.awaitingPlayer = false;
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
        if (!session.awaitingPlayer) {
            player.sendMessage("このハンドは操作できません");
            return null;
        }
        return session;
    }

    private void finish(
            Player player, ActiveEconomy eco, Session session, BlackjackMath.Outcome outcome) {
        sessions.remove(player.getUniqueId());
        long totalStake = session.doubled ? session.stakeMinor * 2L : session.stakeMinor;
        long profit = winTransferMinor(outcome, totalStake);
        boolean playerKeepsStake =
                outcome == BlackjackMath.Outcome.PUSH
                        || outcome == BlackjackMath.Outcome.PLAYER_WIN
                        || outcome == BlackjackMath.Outcome.PLAYER_BJ
                        || outcome == BlackjackMath.Outcome.DEALER_BUST;

        player.sendMessage(
                "ディーラー: "
                        + BlackjackMath.formatHand(session.dealer)
                        + " → "
                        + outcomeLabel(outcome));

        CompletableFuture<Void> chain;
        if (playerKeepsStake) {
            chain = releaseAsVoid(eco, session.stakeHold, "bj-rel-" + session.stakeHold.value());
            if (session.doubleHold != null) {
                OperationId dbl = session.doubleHold;
                chain = chain.thenCompose(ignored -> releaseAsVoid(eco, dbl, "bj-rel-" + dbl.value()));
            }
            if (profit > 0) {
                long profitFinal = profit;
                chain =
                        chain.thenCompose(
                                ignored ->
                                        eco.currency
                                                .transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(
                                                                        "bj-win-"
                                                                                + player.getUniqueId()
                                                                                + "-"
                                                                                + System
                                                                                        .currentTimeMillis()),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(
                                                                        player.getUniqueId()
                                                                                .toString()),
                                                                Money.ofMinor(currencyId, profitFinal),
                                                                eco.ctx,
                                                                "blackjack_win"))
                                                .thenApply(r -> null));
            }
        } else {
            chain = captureAsVoid(eco, session.stakeHold, "bj-cap-" + session.stakeHold.value());
            if (session.doubleHold != null) {
                OperationId dbl = session.doubleHold;
                chain = chain.thenCompose(ignored -> captureAsVoid(eco, dbl, "bj-cap-" + dbl.value()));
            }
        }

        // Insurance settle: dealer BJ → release + 2:1 profit; else capture.
        if (session.insuranceHold != null) {
            OperationId ins = session.insuranceHold;
            long insAmt = session.insuranceMinor;
            if (BlackjackMath.isBlackjack(session.dealer)) {
                chain =
                        chain.thenCompose(ignored -> releaseAsVoid(eco, ins, "bj-rel-ins-" + ins.value()))
                                .thenCompose(
                                        ignored ->
                                                eco.currency
                                                        .transferAsync(
                                                                new CurrencyService.TransferRequest(
                                                                        new IdempotencyKey(
                                                                                "bj-ins-win-"
                                                                                        + player
                                                                                                .getUniqueId()
                                                                                        + "-"
                                                                                        + System
                                                                                                .currentTimeMillis()),
                                                                        new PlayerId(
                                                                                treasury.toString()),
                                                                        new PlayerId(
                                                                                player.getUniqueId()
                                                                                        .toString()),
                                                                        Money.ofMinor(
                                                                                currencyId,
                                                                                insAmt * 2L),
                                                                        eco.ctx,
                                                                        "blackjack_insurance_win"))
                                                        .thenApply(r -> null));
            } else {
                chain =
                        chain.thenCompose(
                                ignored -> captureAsVoid(eco, ins, "bj-cap-ins-" + ins.value()));
            }
        }

        final boolean hadInsurance = session.insuranceHold != null;
        final boolean insuranceWon = hadInsurance && BlackjackMath.isBlackjack(session.dealer);
        final long insAmtMsg = session.insuranceMinor;
        final long profitMsg = profit;
        final boolean keepMsg = playerKeepsStake;
        final long totalMsg = totalStake;
        chain.whenComplete(
                (ok, err) ->
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            if (err != null) {
                                                player.sendMessage(
                                                        "精算エラー（運営確認）: "
                                                                + err.getMessage());
                                                return;
                                            }
                                            if (insuranceWon) {
                                                player.sendMessage(
                                                        "保険当たり +"
                                                                + BlackjackMath.formatMinor(
                                                                        insAmtMsg * 2L, scale)
                                                                + "（保険stake返却）");
                                            } else if (hadInsurance) {
                                                player.sendMessage(
                                                        "保険没収 "
                                                                + BlackjackMath.formatMinor(
                                                                        insAmtMsg, scale));
                                            }
                                            if (profitMsg > 0) {
                                                player.sendMessage(
                                                        "受け取り +"
                                                                + BlackjackMath.formatMinor(
                                                                        profitMsg, scale)
                                                                + "（stake返却済み）");
                                            } else if (keepMsg) {
                                                player.sendMessage("賭け金を返却");
                                            } else {
                                                player.sendMessage(
                                                        "賭け金を没収 "
                                                                + BlackjackMath.formatMinor(
                                                                        totalMsg, scale));
                                            }
                                        }));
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

    private CompletableFuture<Void> releaseAsVoid(
            ActiveEconomy eco, OperationId holdOp, String key) {
        return eco.currency
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx))
                .thenApply(r -> null);
    }

    private CompletableFuture<Void> captureAsVoid(
            ActiveEconomy eco, OperationId holdOp, String key) {
        return eco.currency
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(new IdempotencyKey(key), holdOp, eco.ctx))
                .thenApply(r -> null);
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
