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
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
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
        this.coinMinorPer15 = coinMinorPer15;
        this.clock = Objects.requireNonNull(clock);
        this.logger = Objects.requireNonNull(logger);
    }

    public void onJoin(Player player) {
        UUID id = player.getUniqueId();
        sessions.put(id, new Session(clock.millis(), 0L, 0, isEligiblePlayer(player)));
    }

    public void onQuit(Player player) {
        UUID id = player.getUniqueId();
        credit(id, isEligiblePlayer(player));
        Session session = sessions.remove(id);
        if (session == null || session.eligibleMs() <= 0L) {
            return;
        }
        OnlineBonusCore.PlayerState state = store.load(id.toString()).addCumulative(session.eligibleMs());
        store.save(state);
    }

    /** Periodic tick for online players. */
    public void tick(Player player) {
        credit(player.getUniqueId(), isEligiblePlayer(player));
    }

    public Snapshot snapshot(PlayerId playerId) {
        UUID uuid = UUID.fromString(playerId.value());
        credit(uuid, null);
        OnlineBonusCore.PlayerState state = store.load(playerId.value());
        String periodId = LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
        OnlineBonusCore.DayState day = store.loadDay(playerId.value(), periodId);
        int tier = state.upgradeTier();
        int cap15 = OnlineBonusCore.cap15(tier);
        int cap60 = OnlineBonusCore.cap60(tier);
        Session session = sessions.get(uuid);
        long sessionMs = session == null ? 0L : session.eligibleMs();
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
        credit(UUID.fromString(playerId.value()), null);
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

        long perSlotCoin = Math.max(0L, coinMinorPer15);
        int coinsGranted = 0;
        int ticketsGranted = 0;
        if (perSlotCoin > 0L) {
            for (int i = 0; i < grant15; i++) {
                int slotIndex = day.claimed15() + i + 1;
                CurrencyService.PostingResult coin =
                        currency.postSourceReward(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey(
                                                coinIdempotencyKey(playerId.value(), periodId, slotIndex)),
                                        playerId,
                                        new AccountId("system:source"),
                                        Money.ofMinor(currencyId, perSlotCoin),
                                        controlContext,
                                        "online_bonus_15"));
                if (coin.errorCode() != FuguErrorCode.OK) {
                    persistClaimedProgress(
                            playerId, periodId, state, day, take15, take60, coinsGranted, ticketsGranted);
                    return ClaimResult.failed(coin.errorCode().name());
                }
                coinsGranted++;
            }
        } else {
            coinsGranted = grant15;
        }
        for (int i = 0; i < grant60; i++) {
            int claimIndex = day.claimed60() + i + 1;
            IdempotencyKey key =
                    new IdempotencyKey(
                            ticketIdempotencyKey(playerId.value(), periodId, claimIndex));
            OperationService.OperationResult grant =
                    grants.grant(key, playerId, commonTicket, controlContext);
            if (!grant.errorCode().isOk()) {
                persistClaimedProgress(
                        playerId, periodId, state, day, take15, take60, coinsGranted, ticketsGranted);
                return ClaimResult.failed(grant.errorCode().name());
            }
            ticketsGranted++;
        }

        persistClaimedProgress(
                playerId, periodId, state, day, take15, take60, coinsGranted, ticketsGranted);
        return ClaimResult.ok(coinsGranted, ticketsGranted, coinsGranted * perSlotCoin);
    }

    private void persistClaimedProgress(
            PlayerId playerId,
            String periodId,
            OnlineBonusCore.PlayerState state,
            OnlineBonusCore.DayState day,
            int take15,
            int take60,
            int coinsGranted,
            int ticketsGranted) {
        if (coinsGranted <= 0 && ticketsGranted <= 0) {
            return;
        }
        store.save(
                state.withPending(
                        Math.max(0, take15 - coinsGranted),
                        Math.max(0, take60 - ticketsGranted)));
        store.saveDay(
                new OnlineBonusCore.DayState(
                        playerId.value(),
                        periodId,
                        day.claimed15() + coinsGranted,
                        day.claimed60() + ticketsGranted));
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

    static String coinIdempotencyKey(String playerId, String periodId, int slotIndex) {
        return "online-bonus-coin-" + playerId + "-" + periodId + "-" + slotIndex;
    }

    static String ticketIdempotencyKey(String playerId, String periodId, int slotIndex) {
        return "onlinebonus-ticket-" + playerId + "-" + periodId + "-" + slotIndex;
    }

    static boolean isEligibleGameMode(GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private static boolean isEligiblePlayer(Player player) {
        return player != null && isEligibleGameMode(player.getGameMode());
    }

    private synchronized void credit(UUID uuid, Boolean knownEligible) {
        Session session = sessions.get(uuid);
        if (session == null) {
            return;
        }
        Boolean effective = knownEligible;
        if (effective == null && Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayer(uuid);
            if (online != null) {
                effective = isEligiblePlayer(online);
            }
        }
        boolean eligible = effective != null ? effective : session.lastEligible();
        long now = clock.millis();
        long delta = Math.max(0L, now - session.lastUpdatedMs());
        long nextEligibleMs = eligible ? session.eligibleMs() + delta : session.eligibleMs();
        int milestone = (int) (nextEligibleMs / INTERVAL_15_MS);
        if (!eligible || milestone <= session.lastCreditedMilestones()) {
            sessions.put(
                    uuid,
                    new Session(now, nextEligibleMs, session.lastCreditedMilestones(), eligible));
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
        sessions.put(uuid, new Session(now, nextEligibleMs, milestone, eligible));
        if (p15 != state.pending15() || p60 != state.pending60()) {
            logger.info(
                    "online-bonus credit player="
                            + uuid
                            + " pending15="
                            + p15
                            + " pending60="
                            + p60
                            + " sessionMin="
                            + (nextEligibleMs / 60_000L));
        }
    }

    private record Session(
            long lastUpdatedMs, long eligibleMs, int lastCreditedMilestones, boolean lastEligible) {}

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
