package dev.fugu.paper.reward;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.reward.LoginRewardClaimCore;
import dev.fugu.core.reward.LoginRewardPeriods;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Login reward claims (D-032 / D-050 / D-030).
 * Always grants Common ticket ×1; independently 10% Uncommon ×1. No auto-grant on join.
 */
public final class LoginRewardService {
    public static final int MILESTONE_RARE_DAYS = 7;
    public static final int MILESTONE_EPIC_DAYS = 30;

    private final RewardGrantService grantService;
    private final LoginRewardClaimCore claims;
    private final RewardDefinition commonTicket;
    private final RewardDefinition uncommonTicket;
    private final RewardDefinition rareMilestoneTicket;
    private final RewardDefinition epicMilestoneTicket;
    private final ControlContext controlContext;
    private final Clock clock;
    private final int backlogCapDays;
    private final int uncommonChancePercent;

    public LoginRewardService(
            RewardGrantService grantService,
            LoginRewardClaimCore claims,
            RewardDefinition commonTicket,
            RewardDefinition uncommonTicket,
            RewardDefinition rareMilestoneTicket,
            RewardDefinition epicMilestoneTicket,
            ControlContext controlContext,
            Clock clock,
            int backlogCapDays,
            int uncommonChancePercent) {
        this.grantService = Objects.requireNonNull(grantService, "grantService");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.commonTicket = Objects.requireNonNull(commonTicket, "commonTicket");
        this.uncommonTicket = Objects.requireNonNull(uncommonTicket, "uncommonTicket");
        this.rareMilestoneTicket = Objects.requireNonNull(rareMilestoneTicket, "rareMilestoneTicket");
        this.epicMilestoneTicket = Objects.requireNonNull(epicMilestoneTicket, "epicMilestoneTicket");
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (backlogCapDays < 1) {
            throw new IllegalArgumentException("backlogCapDays must be >= 1");
        }
        if (uncommonChancePercent < 0 || uncommonChancePercent > 100) {
            throw new IllegalArgumentException("uncommonChancePercent must be 0..100");
        }
        this.backlogCapDays = backlogCapDays;
        this.uncommonChancePercent = uncommonChancePercent;
    }

    public LocalDate currentPeriod() {
        return LoginRewardPeriods.currentPeriod(clock);
    }

    public List<LocalDate> unclaimedPeriods(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        LocalDate current = currentPeriod();
        List<LocalDate> window = LoginRewardPeriods.backlogWindow(current, backlogCapDays);
        List<String> ids = window.stream().map(LoginRewardPeriods::periodId).toList();
        Set<String> eligible = claims.eligiblePeriodIds(playerId.value(), ids);
        Set<String> claimed = claims.claimedPeriodIds(playerId.value(), ids);
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d : window) {
            String id = LoginRewardPeriods.periodId(d);
            if (eligible.contains(id) && !claimed.contains(id)) {
                out.add(d);
            }
        }
        return List.copyOf(out);
    }

    /** Opens the current Tokyo period for this player (call on join). */
    public boolean openCurrentPeriod(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        LocalDate current = currentPeriod();
        return claims.openPeriod(
                playerId.value(), LoginRewardPeriods.periodId(current), Instant.now(clock));
    }

    public int uncommonChancePercent() {
        return uncommonChancePercent;
    }

    public Status status(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        LocalDate current = currentPeriod();
        List<LocalDate> unclaimed = unclaimedPeriods(playerId);
        List<LocalDate> newest =
                claims.claimedDatesNewestFirst(playerId.value(), backlogCapDays + 5);
        int consecutive = effectiveConsecutive(newest, current);
        long cumulative = claims.cumulativeClaimCount(playerId.value());
        boolean rareDone = claims.hasMilestone(playerId.value(), MILESTONE_RARE_DAYS);
        boolean epicDone = claims.hasMilestone(playerId.value(), MILESTONE_EPIC_DAYS);
        return new Status(current, unclaimed, consecutive, cumulative, rareDone, epicDone);
    }

    /**
     * Computes consecutive login streak with 1-period grace, resetting to 0 when the gap between
     * the latest claim and {@code currentPeriod} exceeds 2 days.
     */
    static int effectiveConsecutive(List<LocalDate> claimedNewestFirst, LocalDate currentPeriod) {
        if (claimedNewestFirst == null || claimedNewestFirst.isEmpty() || currentPeriod == null) {
            return 0;
        }
        long gapFromCurrent = currentPeriod.toEpochDay() - claimedNewestFirst.get(0).toEpochDay();
        if (gapFromCurrent > 2L) {
            return 0;
        }
        return LoginRewardPeriods.consecutiveWithGrace(claimedNewestFirst);
    }

    /**
     * OP smoke: insert past claim rows until cumulative >= targetCount (skips current period).
     * Does not grant tickets for seeded days.
     */
    public int smokeSeedClaims(PlayerId playerId, int targetCount) {
        Objects.requireNonNull(playerId, "playerId");
        if (targetCount < 0 || targetCount > 400) {
            throw new IllegalArgumentException("targetCount must be 0..400");
        }
        LocalDate current = currentPeriod();
        Instant now = Instant.now(clock);
        int inserted = 0;
        long have = claims.cumulativeClaimCount(playerId.value());
        for (int i = 1; have < targetCount && i < 500; i++) {
            LocalDate day = current.minusDays(i);
            String periodId = LoginRewardPeriods.periodId(day);
            if (claims.isClaimed(playerId.value(), periodId)) {
                continue;
            }
            claims.openPeriod(playerId.value(), periodId, now);
            boolean ok =
                    claims.recordClaim(
                            LoginRewardClaimCore.ClaimRow.of(
                                    playerId.value(),
                                    periodId,
                                    "loginreward-smoke-seed-" + playerId.value() + "-" + periodId,
                                    0L,
                                    "smoke_seed",
                                    1,
                                    now));
            if (ok) {
                have++;
                inserted++;
            }
        }
        return inserted;
    }

    /**
     * OP smoke: seed claims to threshold, then run milestone grants (real tryMilestone path).
     */
    public MilestoneSmokeResult smokeMilestone(PlayerId playerId, int days) {
        Objects.requireNonNull(playerId, "playerId");
        if (days != MILESTONE_RARE_DAYS && days != MILESTONE_EPIC_DAYS) {
            throw new IllegalArgumentException("days must be 7 or 30");
        }
        if (claims.hasMilestone(playerId.value(), days)) {
            return new MilestoneSmokeResult(days, 0, true, 0, 0);
        }
        int seeded = smokeSeedClaims(playerId, days);
        String periodId = LoginRewardPeriods.periodId(currentPeriod());
        long cumulative = claims.cumulativeClaimCount(playerId.value());
        int rare =
                tryMilestone(playerId, periodId, MILESTONE_RARE_DAYS, cumulative, rareMilestoneTicket);
        int epic =
                tryMilestone(playerId, periodId, MILESTONE_EPIC_DAYS, cumulative, epicMilestoneTicket);
        return new MilestoneSmokeResult(days, seeded, false, rare, epic);
    }

    public record MilestoneSmokeResult(
            int targetDays, int seededClaims, boolean alreadyHad, int rareGranted, int epicGranted) {}

    public record Status(
            LocalDate currentPeriod,
            List<LocalDate> unclaimed,
            int consecutiveStreak,
            long cumulativeDays,
            boolean rareMilestoneDone,
            boolean epicMilestoneDone) {}

    public ClaimOutcome claimOldest(PlayerId playerId) {
        return claimOldest(playerId, false);
    }

    public ClaimOutcome claimOldest(PlayerId playerId, boolean forceUncommon) {
        openCurrentPeriod(playerId);
        List<LocalDate> unclaimed = unclaimedPeriods(playerId);
        if (unclaimed.isEmpty()) {
            return ClaimOutcome.none(currentPeriod());
        }
        return claimPeriod(playerId, unclaimed.get(0), forceUncommon);
    }

    /** Claims every unclaimed period (oldest first). Stops on first hard failure or iteration cap. */
    public List<ClaimOutcome> claimAll(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        List<ClaimOutcome> outcomes = new ArrayList<>();
        int maxIterations = Math.max(1, backlogCapDays + 2);
        for (int i = 0; i < maxIterations; i++) {
            ClaimOutcome one = claimOldest(playerId, false);
            if (one.kind() == ClaimOutcome.Kind.NONE) {
                break;
            }
            outcomes.add(one);
            if (one.kind() == ClaimOutcome.Kind.FAILED) {
                break;
            }
        }
        if (outcomes.size() >= maxIterations
                && outcomes.get(outcomes.size() - 1).kind() != ClaimOutcome.Kind.FAILED) {
            outcomes.add(ClaimOutcome.failed(currentPeriod(), "MAX_ITERATIONS"));
        }
        return List.copyOf(outcomes);
    }

    public ClaimOutcome claimPeriod(PlayerId playerId, LocalDate period) {
        return claimPeriod(playerId, period, false);
    }

    public ClaimOutcome claimPeriod(PlayerId playerId, LocalDate period, boolean forceUncommon) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(period, "period");
        LocalDate current = currentPeriod();
        LocalDate oldest = current.minusDays(backlogCapDays - 1L);
        if (period.isBefore(oldest) || period.isAfter(current)) {
            return ClaimOutcome.failed(period, "OUT_OF_WINDOW");
        }
        String periodId = LoginRewardPeriods.periodId(period);
        Set<String> eligible =
                claims.eligiblePeriodIds(playerId.value(), List.of(periodId));
        if (!eligible.contains(periodId)) {
            return ClaimOutcome.failed(period, "NOT_OPENED");
        }
        if (claims.isClaimed(playerId.value(), periodId)) {
            return ClaimOutcome.already(period);
        }

        IdempotencyKey commonKey =
                new IdempotencyKey("loginreward-" + playerId.value() + "-" + periodId + "-common");
        OperationService.OperationResult commonGrant =
                grantService.grant(commonKey, playerId, commonTicket, controlContext);
        if (!commonGrant.errorCode().isOk()) {
            return ClaimOutcome.failed(period, commonGrant.errorCode().name());
        }

        boolean uncommon =
                forceUncommon || rollsUncommonBonus(playerId.value(), periodId, uncommonChancePercent);
        boolean uncommonReplay = false;
        if (uncommon) {
            IdempotencyKey uncommonKey =
                    new IdempotencyKey(
                            "loginreward-" + playerId.value() + "-" + periodId + "-uncommon");
            OperationService.OperationResult uncommonGrant =
                    grantService.grant(uncommonKey, playerId, uncommonTicket, controlContext);
            if (!uncommonGrant.errorCode().isOk()) {
                return ClaimOutcome.failed(period, uncommonGrant.errorCode().name());
            }
            uncommonReplay = uncommonGrant.replay();
        }

        String ledgerKey = "loginreward-" + playerId.value() + "-" + periodId;
        boolean inserted =
                claims.recordClaim(
                        LoginRewardClaimCore.ClaimRow.of(
                                playerId.value(),
                                periodId,
                                ledgerKey,
                                0L,
                                commonTicket.definitionId(),
                                commonTicket.definitionVersion(),
                                Instant.now(clock)));
        if (!inserted && !commonGrant.replay()) {
            if (!claims.isClaimed(playerId.value(), periodId)) {
                return ClaimOutcome.failed(period, "LEDGER_WRITE");
            }
        }

        long cumulative = claims.cumulativeClaimCount(playerId.value());
        int rare = tryMilestone(playerId, periodId, MILESTONE_RARE_DAYS, cumulative, rareMilestoneTicket);
        int epic = tryMilestone(playerId, periodId, MILESTONE_EPIC_DAYS, cumulative, epicMilestoneTicket);

        return ClaimOutcome.ok(
                period,
                commonGrant.replay() && (!uncommon || uncommonReplay),
                1,
                uncommon ? 1 : 0,
                rare,
                epic);
    }

    private int tryMilestone(
            PlayerId playerId,
            String periodId,
            int days,
            long cumulative,
            RewardDefinition definition) {
        if (cumulative < days || claims.hasMilestone(playerId.value(), days)) {
            return 0;
        }
        String keyValue = "loginreward-" + playerId.value() + "-milestone-" + days;
        IdempotencyKey key = new IdempotencyKey(keyValue);
        OperationService.OperationResult grant =
                grantService.grant(key, playerId, definition, controlContext);
        if (!grant.errorCode().isOk()) {
            return 0;
        }
        claims.recordMilestone(playerId.value(), days, periodId, keyValue, Instant.now(clock));
        return grant.replay() ? 0 : 1;
    }

    /** Deterministic independent roll for Uncommon bonus (D-030). Stable across replays. */
    public static boolean rollsUncommonBonus(String playerId, String periodId, int chancePercent) {
        if (chancePercent <= 0) {
            return false;
        }
        if (chancePercent >= 100) {
            return true;
        }
        int bucket = Math.floorMod(Objects.hash(playerId, periodId, "login-uncommon-v1"), 100);
        return bucket < chancePercent;
    }

    public record ClaimOutcome(
            Kind kind,
            LocalDate period,
            boolean replay,
            int commonTickets,
            int uncommonTickets,
            int rareTickets,
            int epicTickets,
            String detail) {
        public enum Kind {
            OK,
            ALREADY,
            NONE,
            FAILED
        }

        static ClaimOutcome ok(
                LocalDate period,
                boolean replay,
                int commonTickets,
                int uncommonTickets,
                int rareTickets,
                int epicTickets) {
            return new ClaimOutcome(
                    Kind.OK, period, replay, commonTickets, uncommonTickets, rareTickets, epicTickets, null);
        }

        static ClaimOutcome already(LocalDate period) {
            return new ClaimOutcome(Kind.ALREADY, period, false, 0, 0, 0, 0, null);
        }

        static ClaimOutcome none(LocalDate current) {
            return new ClaimOutcome(Kind.NONE, current, false, 0, 0, 0, 0, null);
        }

        static ClaimOutcome failed(LocalDate period, String detail) {
            return new ClaimOutcome(Kind.FAILED, period, false, 0, 0, 0, 0, detail);
        }

        /** @deprecated use ticket fields; kept for callers that only care about money */
        @Deprecated
        public long amountMinor() {
            return 0L;
        }

        public String ticketSummary() {
            StringBuilder sb = new StringBuilder();
            appendTicket(sb, GachaTicketRarity.COMMON, commonTickets);
            appendTicket(sb, GachaTicketRarity.UNCOMMON, uncommonTickets);
            appendTicket(sb, GachaTicketRarity.RARE, rareTickets);
            appendTicket(sb, GachaTicketRarity.EPIC, epicTickets);
            if (sb.isEmpty()) {
                return "ticketなし";
            }
            return sb.toString();
        }

        private static void appendTicket(StringBuilder sb, GachaTicketRarity rarity, int count) {
            if (count <= 0) {
                return;
            }
            if (!sb.isEmpty()) {
                sb.append(" + ");
            }
            sb.append(rarity.rarityLabel()).append('×').append(count);
        }
    }
}
