package dev.fugu.paper.reward;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.reward.LoginRewardPeriods;
import dev.fugu.core.reward.OnlineBonusCore;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.entity.Player;

/** Online connection bonus sessions + claim (D-025 / D-056). */
public final class OnlineBonusService {
    public static final long INTERVAL_15_MS = 15L * 60L * 1000L;
    public static final long INTERVAL_60_MS = 60L * 60L * 1000L;

    private final OnlineBonusCore store;
    private final CurrencyService currency;
    private final RewardGrantService grants;
    private final RewardDefinition commonTicket;
    private final ControlContext controlContext;
    private final CurrencyId currencyId;
    private final long coinMinorPer15;
    private final Clock clock;
    private final Logger logger;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public OnlineBonusService(
            OnlineBonusCore store,
            CurrencyService currency,
            RewardGrantService grants,
            RewardDefinition commonTicket,
            ControlContext controlContext,
            CurrencyId currencyId,
            long coinMinorPer15,
            Clock clock,
            Logger logger) {
        this.store = Objects.requireNonNull(store);
        this.currency = Objects.requireNonNull(currency);
        this.grants = Objects.requireNonNull(grants);
        this.commonTicket = Objects.requireNonNull(commonTicket);
        this.controlContext = Objects.requireNonNull(controlContext);
        this.currencyId = Objects.requireNonNull(currencyId);
        if (coinMinorPer15 < 0L) {
            throw new IllegalArgumentException("coinMinorPer15 must be >= 0: " + coinMinorPer15);
        }
        this.coinMinorPer15 = coinMinorPer15;
        this.clock = Objects.requireNonNull(clock);
        this.logger = Objects.requireNonNull(logger);
    }

    public void onJoin(Player player) {
        UUID id = player.getUniqueId();
        sessions.put(id, new Session(clock.millis(), 0));
        credit(player.getUniqueId());
    }

    public void onQuit(Player player) {
        UUID id = player.getUniqueId();
        credit(id);
        Session session = sessions.remove(id);
        if (session == null) {
            return;
        }
        long elapsed = Math.max(0L, clock.millis() - session.startedAtMs());
        OnlineBonusCore.PlayerState state = store.load(id.toString()).addCumulative(elapsed);
        store.save(state);
    }

    /** Periodic tick for online players. */
    public void tick(Player player) {
        credit(player.getUniqueId());
    }

    public Snapshot snapshot(PlayerId playerId) {
        credit(UUID.fromString(playerId.value()));
        OnlineBonusCore.PlayerState state = store.load(playerId.value());
        String periodId = LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
        OnlineBonusCore.DayState day = store.loadDay(playerId.value(), periodId);
        int tier = state.upgradeTier();
        int cap15 = OnlineBonusCore.cap15(tier);
        int cap60 = OnlineBonusCore.cap60(tier);
        Session session = sessions.get(UUID.fromString(playerId.value()));
        long sessionMs = session == null ? 0L : Math.max(0L, clock.millis() - session.startedAtMs());
        long next15InMs =
                session == null
                        ? INTERVAL_15_MS
                        : INTERVAL_15_MS - (sessionMs % INTERVAL_15_MS);
        return new Snapshot(
                periodId,
                state.pending15(),
                state.pending60(),
                day.claimed15(),
                day.claimed60(),
                cap15,
                cap60,
                tier,
                state.cumulativeOnlineMs(),
                sessionMs,
                next15InMs,
                coinMinorPer15);
    }

    public ClaimResult claim(PlayerId playerId) {
        credit(UUID.fromString(playerId.value()));
        OnlineBonusCore.PlayerState state = store.load(playerId.value());
        int take15 = state.pending15();
        int take60 = state.pending60();
        if (take15 <= 0 && take60 <= 0) {
            return ClaimResult.none();
        }
        String periodId = LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
        OnlineBonusCore.DayState day = store.loadDay(playerId.value(), periodId);
        int tier = state.upgradeTier();
        int room15 = Math.max(0, OnlineBonusCore.cap15(tier) - day.claimed15());
        int room60 = Math.max(0, OnlineBonusCore.cap60(tier) - day.claimed60());
        int grant15 = Math.min(take15, room15);
        int grant60 = Math.min(take60, room60);
        if (grant15 <= 0 && grant60 <= 0) {
            return ClaimResult.failed("DAILY_CAP");
        }

        long coinMinor;
        try {
            coinMinor = Math.multiplyExact((long) grant15, coinMinorPer15);
        } catch (ArithmeticException ex) {
            return ClaimResult.failed("OVERFLOW");
        }
        if (coinMinor > 0) {
            CurrencyService.PostingResult coin =
                    currency.postSourceReward(
                                    new CurrencyService.PostingRequest(
                                    new IdempotencyKey(
                                            "onlinebonus-coin-"
                                                    + playerId.value()
                                                    + "-"
                                                    + periodId
                                                    + "-"
                                                    + (day.claimed15() + grant15)),
                                    playerId,
                                    new AccountId("system:source"),
                                    Money.ofMinor(currencyId, coinMinor),
                                    controlContext,
                                    "online_bonus_15"));
            if (coin.errorCode() != FuguErrorCode.OK) {
                return ClaimResult.failed(coin.errorCode().name());
            }
        }
        for (int i = 0; i < grant60; i++) {
            int claimIndex = day.claimed60() + i + 1;
            IdempotencyKey key =
                    new IdempotencyKey(
                            "onlinebonus-ticket-"
                                    + playerId.value()
                                    + "-"
                                    + periodId
                                    + "-"
                                    + claimIndex);
            OperationService.OperationResult grant =
                    grants.grant(key, playerId, commonTicket, controlContext);
            if (!grant.errorCode().isOk()) {
                return ClaimResult.failed(grant.errorCode().name());
            }
        }

        store.save(
                state.withPending(
                        take15 - grant15, take60 - grant60));
        store.saveDay(
                new OnlineBonusCore.DayState(
                        playerId.value(),
                        periodId,
                        day.claimed15() + grant15,
                        day.claimed60() + grant60));
        return ClaimResult.ok(grant15, grant60, coinMinor);
    }

    /** OP smoke: credit one pending 15 + one pending 60 without waiting. */
    public void smokeCredit(PlayerId playerId) {
        OnlineBonusCore.PlayerState state = store.load(playerId.value());
        String periodId = LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
        OnlineBonusCore.DayState day = store.loadDay(playerId.value(), periodId);
        int tier = state.upgradeTier();
        int p15 = state.pending15();
        int p60 = state.pending60();
        if (day.claimed15() + p15 < OnlineBonusCore.cap15(tier)) {
            p15++;
        }
        if (day.claimed60() + p60 < OnlineBonusCore.cap60(tier)) {
            p60++;
        }
        store.save(state.withPending(p15, p60));
    }

    private void credit(UUID uuid) {
        Session session = sessions.get(uuid);
        if (session == null) {
            return;
        }
        long now = clock.millis();
        long elapsed = Math.max(0L, now - session.startedAtMs());
        int milestone = (int) (elapsed / INTERVAL_15_MS);
        if (milestone <= session.lastCreditedMilestones()) {
            return;
        }
        OnlineBonusCore.PlayerState state = store.load(uuid.toString());
        String periodId = LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
        OnlineBonusCore.DayState day = store.loadDay(uuid.toString(), periodId);
        int tier = state.upgradeTier();
        int cap15 = OnlineBonusCore.cap15(tier);
        int cap60 = OnlineBonusCore.cap60(tier);
        int p15 = state.pending15();
        int p60 = state.pending60();
        for (int m = session.lastCreditedMilestones() + 1; m <= milestone; m++) {
            if (day.claimed15() + p15 < cap15) {
                p15++;
            }
            if (m % 4 == 0 && day.claimed60() + p60 < cap60) {
                // every 4×15min = 60min
                p60++;
            }
        }
        store.save(state.withPending(p15, p60));
        sessions.put(uuid, new Session(session.startedAtMs(), milestone));
        if (p15 != state.pending15() || p60 != state.pending60()) {
            logger.info(
                    "online-bonus credit player="
                            + uuid
                            + " pending15="
                            + p15
                            + " pending60="
                            + p60
                            + " sessionMin="
                            + (elapsed / 60_000L));
        }
    }

    private record Session(long startedAtMs, int lastCreditedMilestones) {}

    public record Snapshot(
            String periodId,
            int pending15,
            int pending60,
            int claimed15,
            int claimed60,
            int cap15,
            int cap60,
            int upgradeTier,
            long cumulativeOnlineMs,
            long sessionMs,
            long next15InMs,
            long coinMinorPer15) {}

    public record ClaimResult(boolean ok, int granted15, int granted60, long coinMinor, String detail) {
        static ClaimResult ok(int g15, int g60, long coin) {
            return new ClaimResult(true, g15, g60, coin, null);
        }

        static ClaimResult none() {
            return new ClaimResult(false, 0, 0, 0L, "NONE");
        }

        static ClaimResult failed(String detail) {
            return new ClaimResult(false, 0, 0, 0L, detail);
        }
    }
}
