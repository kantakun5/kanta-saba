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
import dev.fugu.core.reward.DailyChallengeAssignment;
import dev.fugu.core.reward.DailyChallengeCore;
import dev.fugu.core.reward.LoginRewardPeriods;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Daily challenge assign / track / claim (D-033 MVP). */
public final class DailyChallengeService {
    public static final long SHARED_COIN_MINOR = 5_000L;
    public static final long PERSONAL_COIN_MINOR = 3_000L;

    private final DailyChallengeCore store;
    private final CurrencyService currency;
    private final RewardGrantService grants;
    private final RewardDefinition sharedCommonTicket;
    private final RewardDefinition bonusUncommonTicket;
    private final ControlContext controlContext;
    private final CurrencyId currencyId;
    private final String secret;
    private final Clock clock;
    private final Logger logger;
    /** Fractional walk meters pending flush per player. */
    private final ConcurrentHashMap<UUID, Double> walkCarry = new ConcurrentHashMap<>();

    public DailyChallengeService(
            DailyChallengeCore store,
            CurrencyService currency,
            RewardGrantService grants,
            RewardDefinition sharedCommonTicket,
            RewardDefinition bonusUncommonTicket,
            ControlContext controlContext,
            CurrencyId currencyId,
            String secret,
            Clock clock,
            Logger logger) {
        this.store = Objects.requireNonNull(store);
        this.currency = Objects.requireNonNull(currency);
        this.grants = Objects.requireNonNull(grants);
        this.sharedCommonTicket = Objects.requireNonNull(sharedCommonTicket);
        this.bonusUncommonTicket = Objects.requireNonNull(bonusUncommonTicket);
        this.controlContext = Objects.requireNonNull(controlContext);
        this.currencyId = Objects.requireNonNull(currencyId);
        this.secret = Objects.requireNonNull(secret);
        this.clock = Objects.requireNonNull(clock);
        this.logger = Objects.requireNonNull(logger);
    }

    public void ensureFor(PlayerId playerId) {
        String periodId = currentPeriodId();
        store.ensureAssignments(periodId, playerId.value(), secret, Instant.now(clock));
    }

    public Snapshot snapshot(PlayerId playerId) {
        ensureFor(playerId);
        DailyChallengeCore.PlayerDay day = store.loadDay(currentPeriodId(), playerId.value());
        return Snapshot.from(day);
    }

    public void onObjective(Player player, String objectiveKey, int amount) {
        if (amount <= 0 || !tracks(player)) {
            return;
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        ensureFor(playerId);
        String periodId = currentPeriodId();
        DailyChallengeCore.PlayerDay day = store.loadDay(periodId, playerId.value());
        Instant now = Instant.now(clock);
        bumpIfMatch(day.shared(), day.progressShared(), periodId, playerId.value(), objectiveKey, amount, now);
        bumpIfMatch(day.personal0(), day.progress0(), periodId, playerId.value(), objectiveKey, amount, now);
        bumpIfMatch(day.personal1(), day.progress1(), periodId, playerId.value(), objectiveKey, amount, now);
    }

    public void onWalkMeters(Player player, double meters) {
        if (meters <= 0 || !tracks(player)) {
            return;
        }
        UUID id = player.getUniqueId();
        double total = walkCarry.getOrDefault(id, 0.0) + meters;
        int whole = (int) total;
        if (whole <= 0) {
            walkCarry.put(id, total);
            return;
        }
        walkCarry.put(id, total - whole);
        onObjective(player, "walk_meters", whole);
    }

    public ClaimBatchResult claim(PlayerId playerId, ClaimTarget target) {
        ensureFor(playerId);
        List<ClaimResult> results = new ArrayList<>();
        switch (target) {
            case SHARED -> results.add(claimOne(playerId, DailyChallengeCore.SLOT_SHARED));
            case PERSONAL1 -> results.add(claimOne(playerId, DailyChallengeCore.SLOT_PERSONAL0));
            case PERSONAL2 -> results.add(claimOne(playerId, DailyChallengeCore.SLOT_PERSONAL1));
            case BONUS -> results.add(claimBonus(playerId));
            case ALL -> {
                results.add(claimOne(playerId, DailyChallengeCore.SLOT_SHARED));
                results.add(claimOne(playerId, DailyChallengeCore.SLOT_PERSONAL0));
                results.add(claimOne(playerId, DailyChallengeCore.SLOT_PERSONAL1));
                results.add(claimBonus(playerId));
            }
        }
        return new ClaimBatchResult(results);
    }

    public void smokeComplete(PlayerId playerId, ClaimTarget target) {
        ensureFor(playerId);
        String periodId = currentPeriodId();
        DailyChallengeCore.PlayerDay day = store.loadDay(periodId, playerId.value());
        Instant now = Instant.now(clock);
        switch (target) {
            case SHARED -> store.smokeComplete(
                    periodId, playerId.value(), DailyChallengeCore.SLOT_SHARED, day.shared().targetN(), now);
            case PERSONAL1 -> store.smokeComplete(
                    periodId,
                    playerId.value(),
                    DailyChallengeCore.SLOT_PERSONAL0,
                    day.personal0().targetN(),
                    now);
            case PERSONAL2 -> store.smokeComplete(
                    periodId,
                    playerId.value(),
                    DailyChallengeCore.SLOT_PERSONAL1,
                    day.personal1().targetN(),
                    now);
            case BONUS, ALL -> {
                store.smokeComplete(
                        periodId, playerId.value(), DailyChallengeCore.SLOT_SHARED, day.shared().targetN(), now);
                store.smokeComplete(
                        periodId,
                        playerId.value(),
                        DailyChallengeCore.SLOT_PERSONAL0,
                        day.personal0().targetN(),
                        now);
                store.smokeComplete(
                        periodId,
                        playerId.value(),
                        DailyChallengeCore.SLOT_PERSONAL1,
                        day.personal1().targetN(),
                        now);
            }
        }
    }

    private ClaimResult claimOne(PlayerId playerId, String slot) {
        String periodId = currentPeriodId();
        DailyChallengeCore.PlayerDay day = store.loadDay(periodId, playerId.value());
        DailyChallengeCore.AssignmentRow assign = assignmentFor(day, slot);
        DailyChallengeCore.ProgressRow progress = progressFor(day, slot);
        if (!progress.completed()) {
            return ClaimResult.failed(slot, "NOT_COMPLETE");
        }
        if (claimedFor(day, slot)) {
            return ClaimResult.failed(slot, "ALREADY");
        }
        Instant now = Instant.now(clock);
        long coinMinor =
                DailyChallengeCore.SLOT_SHARED.equals(slot) ? SHARED_COIN_MINOR : PERSONAL_COIN_MINOR;
        String claimKey = slot;
        String idem = "daily-" + periodId + "-" + playerId.value() + "-" + claimKey;
        CurrencyService.PostingResult coin =
                currency.postSourceReward(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem + "-coin"),
                                playerId,
                                new AccountId("system:source"),
                                Money.ofMinor(currencyId, coinMinor),
                                controlContext,
                                "daily_challenge_" + claimKey));
        if (coin.errorCode() != FuguErrorCode.OK) {
            logger.warning("daily claim coin failed slot=" + slot + " code=" + coin.errorCode());
            return ClaimResult.failed(slot, coin.errorCode().name());
        }
        boolean ticket = false;
        if (DailyChallengeCore.SLOT_SHARED.equals(slot)) {
            OperationService.OperationResult grant =
                    grants.grant(
                            new IdempotencyKey(idem + "-ticket"),
                            playerId,
                            sharedCommonTicket,
                            controlContext);
            if (!grant.errorCode().isOk()) {
                logger.warning("daily claim ticket failed code=" + grant.errorCode());
                return ClaimResult.failed(slot, grant.errorCode().name());
            }
            ticket = true;
        }
        if (!store.tryRecordClaim(periodId, playerId.value(), claimKey, idem, now)) {
            // Grants are idempotent; treat as already claimed.
            return ClaimResult.failed(slot, "ALREADY");
        }
        return ClaimResult.ok(slot, coinMinor, ticket, false);
    }

    private ClaimResult claimBonus(PlayerId playerId) {
        String periodId = currentPeriodId();
        DailyChallengeCore.PlayerDay day = store.loadDay(periodId, playerId.value());
        if (!day.allCompleted()) {
            return ClaimResult.failed(DailyChallengeCore.CLAIM_BONUS, "NOT_COMPLETE");
        }
        if (day.claimedBonus()) {
            return ClaimResult.failed(DailyChallengeCore.CLAIM_BONUS, "ALREADY");
        }
        Instant now = Instant.now(clock);
        String claimKey = DailyChallengeCore.CLAIM_BONUS;
        String idem = "daily-" + periodId + "-" + playerId.value() + "-" + claimKey;
        OperationService.OperationResult grant =
                grants.grant(
                        new IdempotencyKey(idem + "-ticket"),
                        playerId,
                        bonusUncommonTicket,
                        controlContext);
        if (!grant.errorCode().isOk()) {
            logger.warning("daily bonus ticket failed code=" + grant.errorCode());
            return ClaimResult.failed(claimKey, grant.errorCode().name());
        }
        if (!store.tryRecordClaim(periodId, playerId.value(), claimKey, idem, now)) {
            return ClaimResult.failed(claimKey, "ALREADY");
        }
        return ClaimResult.ok(claimKey, 0L, false, true);
    }

    private void bumpIfMatch(
            DailyChallengeCore.AssignmentRow assign,
            DailyChallengeCore.ProgressRow progress,
            String periodId,
            String playerId,
            String objectiveKey,
            int amount,
            Instant now) {
        if (progress.completed() || !assign.objectiveKey().equals(objectiveKey)) {
            return;
        }
        store.addProgress(periodId, playerId, assign.slot(), amount, assign.targetN(), now);
    }

    private static boolean tracks(Player player) {
        GameMode mode = player.getGameMode();
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private String currentPeriodId() {
        return LoginRewardPeriods.periodId(LoginRewardPeriods.currentPeriod(clock));
    }

    private static DailyChallengeCore.AssignmentRow assignmentFor(
            DailyChallengeCore.PlayerDay day, String slot) {
        return switch (slot) {
            case DailyChallengeCore.SLOT_SHARED -> day.shared();
            case DailyChallengeCore.SLOT_PERSONAL0 -> day.personal0();
            case DailyChallengeCore.SLOT_PERSONAL1 -> day.personal1();
            default -> throw new IllegalArgumentException(slot);
        };
    }

    private static DailyChallengeCore.ProgressRow progressFor(
            DailyChallengeCore.PlayerDay day, String slot) {
        return switch (slot) {
            case DailyChallengeCore.SLOT_SHARED -> day.progressShared();
            case DailyChallengeCore.SLOT_PERSONAL0 -> day.progress0();
            case DailyChallengeCore.SLOT_PERSONAL1 -> day.progress1();
            default -> throw new IllegalArgumentException(slot);
        };
    }

    private static boolean claimedFor(DailyChallengeCore.PlayerDay day, String slot) {
        return switch (slot) {
            case DailyChallengeCore.SLOT_SHARED -> day.claimedShared();
            case DailyChallengeCore.SLOT_PERSONAL0 -> day.claimedPersonal0();
            case DailyChallengeCore.SLOT_PERSONAL1 -> day.claimedPersonal1();
            default -> throw new IllegalArgumentException(slot);
        };
    }

    public static String displayFor(String objectiveKey) {
        if (DailyChallengeAssignment.SHARED.key().equals(objectiveKey)) {
            return DailyChallengeAssignment.SHARED.displayJa();
        }
        for (DailyChallengeAssignment.ObjectiveDef def : DailyChallengeAssignment.PERSONAL_POOL) {
            if (def.key().equals(objectiveKey)) {
                return def.displayJa();
            }
        }
        return objectiveKey;
    }

    public enum ClaimTarget {
        SHARED,
        PERSONAL1,
        PERSONAL2,
        BONUS,
        ALL;

        public static ClaimTarget parse(String raw) {
            String s = raw.toLowerCase(Locale.ROOT);
            return switch (s) {
                case "shared", "共同" -> SHARED;
                case "personal1", "p1", "個人1" -> PERSONAL1;
                case "personal2", "p2", "個人2" -> PERSONAL2;
                case "bonus", "all3" -> BONUS;
                case "all" -> ALL;
                default -> throw new IllegalArgumentException(raw);
            };
        }
    }

    public record Snapshot(
            String periodId,
            SlotView shared,
            SlotView personal0,
            SlotView personal1,
            boolean claimedBonus,
            boolean allCompleted) {
        static Snapshot from(DailyChallengeCore.PlayerDay day) {
            return new Snapshot(
                    day.periodId(),
                    SlotView.from(day.shared(), day.progressShared(), day.claimedShared()),
                    SlotView.from(day.personal0(), day.progress0(), day.claimedPersonal0()),
                    SlotView.from(day.personal1(), day.progress1(), day.claimedPersonal1()),
                    day.claimedBonus(),
                    day.allCompleted());
        }
    }

    public record SlotView(
            String slot,
            String objectiveKey,
            String displayJa,
            int progress,
            int targetN,
            boolean completed,
            boolean claimed) {
        static SlotView from(
                DailyChallengeCore.AssignmentRow a,
                DailyChallengeCore.ProgressRow p,
                boolean claimed) {
            return new SlotView(
                    a.slot(),
                    a.objectiveKey(),
                    displayFor(a.objectiveKey()),
                    p.progress(),
                    a.targetN(),
                    p.completed(),
                    claimed);
        }
    }

    public record ClaimResult(
            boolean ok, String claimKey, long coinMinor, boolean commonTicket, boolean uncommonTicket, String detail) {
        static ClaimResult ok(String key, long coin, boolean common, boolean uncommon) {
            return new ClaimResult(true, key, coin, common, uncommon, null);
        }

        static ClaimResult failed(String key, String detail) {
            return new ClaimResult(false, key, 0L, false, false, detail);
        }
    }

    public record ClaimBatchResult(List<ClaimResult> results) {
        public boolean anyOk() {
            return results.stream().anyMatch(ClaimResult::ok);
        }
    }
}
