package dev.fugu.paper.reward;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.reward.DailyChallengeProgressService;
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
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Daily challenge assign / track / claim (D-033 MVP). */
public final class DailyChallengeService implements DailyChallengeProgressService {
    public static final long SHARED_COIN_MINOR = 5_000L;
    public static final long PERSONAL_COIN_MINOR = 3_000L;

    private final DailyChallengeCore store;
    private final CurrencyService currency;
    private final RewardGrantService grants;
    private final RewardDefinition sharedCommonTicket;
    private final RewardDefinition bonusUncommonTicket;
    private final ControlContext controlContext;
    private final CurrencyId currencyId;
    private final long sharedCoinMinor;
    private final long personalCoinMinor;
    private final String secret;
    private final Clock clock;
    private final Logger logger;
    /** Fractional walk meters pending flush per player. */
    private final ConcurrentHashMap<UUID, Double> walkCarry = new ConcurrentHashMap<>();
    /** Assignments + progress for the current period, so objective events do not re-read SQLite. */
    private final ConcurrentHashMap<UUID, CachedDay> dayCache = new ConcurrentHashMap<>();
    /** Coalesced progress writes: at most one row per player/slot is flushed per second. */
    private final ConcurrentHashMap<PendingKey, PendingWrite> pendingWrites = new ConcurrentHashMap<>();

    private final Object dayLock = new Object();
    private final Object flushLock = new Object();
    private volatile BukkitTask flushTask;

    private record CachedDay(String periodId, DailyChallengeCore.PlayerDay day) {}

    private record PendingKey(String playerId, String slot) {}

    private record PendingWrite(
            String periodId, String playerId, String slot, int progress, int targetN) {}

    public DailyChallengeService(
            DailyChallengeCore store,
            CurrencyService currency,
            RewardGrantService grants,
            RewardDefinition sharedCommonTicket,
            RewardDefinition bonusUncommonTicket,
            ControlContext controlContext,
            CurrencyId currencyId,
            long sharedCoinMinor,
            long personalCoinMinor,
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
        this.sharedCoinMinor = Math.max(0L, sharedCoinMinor);
        this.personalCoinMinor = Math.max(0L, personalCoinMinor);
        this.secret = Objects.requireNonNull(secret);
        this.clock = Objects.requireNonNull(clock);
        this.logger = Objects.requireNonNull(logger);
    }

    public long sharedCoinMinor() {
        return sharedCoinMinor;
    }

    public long personalCoinMinor() {
        return personalCoinMinor;
    }

    public void ensureFor(PlayerId playerId) {
        dayFor(playerId);
    }

    public Snapshot snapshot(PlayerId playerId) {
        return Snapshot.from(dayFor(playerId));
    }

    /**
     * Returns the cached day, loading (and creating assignments) once per player per period. The
     * cache is cleared by claim/smoke, so persisted claim flags are read back at most once.
     */
    private DailyChallengeCore.PlayerDay dayFor(PlayerId playerId) {
        UUID id = UUID.fromString(playerId.value());
        String periodId = currentPeriodId();
        CachedDay cached = dayCache.get(id);
        if (cached != null && cached.periodId().equals(periodId)) {
            return cached.day();
        }
        synchronized (dayLock) {
            cached = dayCache.get(id);
            if (cached != null && cached.periodId().equals(periodId)) {
                return cached.day();
            }
            store.ensureAssignments(periodId, playerId.value(), secret, Instant.now(clock));
            DailyChallengeCore.PlayerDay loaded =
                    store.loadDay(periodId, playerId.value());
            dayCache.put(id, new CachedDay(periodId, loaded));
            return loaded;
        }
    }

    /** Starts the 1s coalescing flush. Writes run off the main thread. */
    public void startFlush(JavaPlugin plugin) {
        if (flushTask != null) {
            return;
        }
        flushTask =
                Bukkit.getScheduler()
                        .runTaskTimerAsynchronously(
                                plugin, this::flushAll, 20L, 20L);
    }

    public void stopFlush() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        flushAll();
    }

    public void forget(UUID playerId) {
        if (playerId == null) {
            return;
        }
        flushPlayer(playerId.toString());
        walkCarry.remove(playerId);
        dayCache.remove(playerId);
    }

    private void flushAll() {
        for (Map.Entry<PendingKey, PendingWrite> entry : pendingWrites.entrySet()) {
            writePending(entry.getKey(), entry.getValue());
        }
    }

    private void flushPlayer(String playerId) {
        for (Map.Entry<PendingKey, PendingWrite> entry : pendingWrites.entrySet()) {
            if (entry.getKey().playerId().equals(playerId)) {
                writePending(entry.getKey(), entry.getValue());
            }
        }
    }

    private void writePending(PendingKey key, PendingWrite write) {
        synchronized (flushLock) {
            PendingWrite current = pendingWrites.get(key);
            if (current == null || !current.equals(write)) {
                return;
            }
            try {
                store.setProgress(
                        write.periodId(),
                        write.playerId(),
                        write.slot(),
                        write.progress(),
                        write.targetN(),
                        Instant.now(clock));
                pendingWrites.remove(key, write);
            } catch (RuntimeException ex) {
                logger.fine(
                        "daily progress flush failed player="
                                + write.playerId()
                                + " slot="
                                + write.slot());
            }
        }
    }

    public void onObjective(Player player, String objectiveKey, int amount) {
        if (amount <= 0 || !tracks(player)) {
            return;
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        String periodId = currentPeriodId();
        Instant now = Instant.now(clock);
        synchronized (dayLock) {
            DailyChallengeCore.PlayerDay day = dayFor(playerId);
            DailyChallengeCore.PlayerDay next =
                    applyObjective(day, periodId, playerId.value(), objectiveKey, amount, now);
            if (next != day) {
                dayCache.put(player.getUniqueId(), new CachedDay(periodId, next));
            }
        }
    }

    @Override
    public void onObjective(PlayerId playerId, String objectiveKey, int amount) {
        if (playerId == null || amount <= 0) {
            return;
        }
        Player player = Bukkit.getPlayer(UUID.fromString(playerId.value()));
        if (player == null) {
            return;
        }
        onObjective(player, objectiveKey, amount);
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
        flushPlayer(playerId.value());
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
        dayCache.remove(UUID.fromString(playerId.value()));
        return new ClaimBatchResult(results);
    }

    public void smokeComplete(PlayerId playerId, ClaimTarget target) {
        flushPlayer(playerId.value());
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
        dayCache.remove(UUID.fromString(playerId.value()));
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
                DailyChallengeCore.SLOT_SHARED.equals(slot) ? sharedCoinMinor : personalCoinMinor;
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

    private DailyChallengeCore.PlayerDay applyObjective(
            DailyChallengeCore.PlayerDay day,
            String periodId,
            String playerId,
            String objectiveKey,
            int amount,
            Instant now) {
        DailyChallengeCore.PlayerDay next = day;
        next =
                bumpSlot(
                        next,
                        next.shared(),
                        next.progressShared(),
                        DailyChallengeCore.SLOT_SHARED,
                        periodId,
                        playerId,
                        objectiveKey,
                        amount,
                        now);
        next =
                bumpSlot(
                        next,
                        next.personal0(),
                        next.progress0(),
                        DailyChallengeCore.SLOT_PERSONAL0,
                        periodId,
                        playerId,
                        objectiveKey,
                        amount,
                        now);
        next =
                bumpSlot(
                        next,
                        next.personal1(),
                        next.progress1(),
                        DailyChallengeCore.SLOT_PERSONAL1,
                        periodId,
                        playerId,
                        objectiveKey,
                        amount,
                        now);
        return next;
    }

    private DailyChallengeCore.PlayerDay bumpSlot(
            DailyChallengeCore.PlayerDay day,
            DailyChallengeCore.AssignmentRow assign,
            DailyChallengeCore.ProgressRow progress,
            String slot,
            String periodId,
            String playerId,
            String objectiveKey,
            int amount,
            Instant now) {
        if (progress.completed() || amount <= 0 || !assign.objectiveKey().equals(objectiveKey)) {
            return day;
        }
        int nextProgress =
                (int)
                        Math.min(
                                (long) assign.targetN(),
                                Math.max(0L, (long) progress.progress() + (long) amount));
        boolean completed = nextProgress >= assign.targetN();
        pendingWrites.put(
                new PendingKey(playerId, slot),
                new PendingWrite(periodId, playerId, slot, nextProgress, assign.targetN()));
        DailyChallengeCore.ProgressRow updated =
                new DailyChallengeCore.ProgressRow(
                        periodId,
                        playerId,
                        slot,
                        nextProgress,
                        completed ? now.toString() : null);
        return withProgress(day, slot, updated);
    }

    private static DailyChallengeCore.PlayerDay withProgress(
            DailyChallengeCore.PlayerDay day, String slot, DailyChallengeCore.ProgressRow progress) {
        return switch (slot) {
            case DailyChallengeCore.SLOT_SHARED ->
                    new DailyChallengeCore.PlayerDay(
                            day.periodId(),
                            day.playerId(),
                            day.shared(),
                            day.personal0(),
                            day.personal1(),
                            progress,
                            day.progress0(),
                            day.progress1(),
                            day.claimedShared(),
                            day.claimedPersonal0(),
                            day.claimedPersonal1(),
                            day.claimedBonus());
            case DailyChallengeCore.SLOT_PERSONAL0 ->
                    new DailyChallengeCore.PlayerDay(
                            day.periodId(),
                            day.playerId(),
                            day.shared(),
                            day.personal0(),
                            day.personal1(),
                            day.progressShared(),
                            progress,
                            day.progress1(),
                            day.claimedShared(),
                            day.claimedPersonal0(),
                            day.claimedPersonal1(),
                            day.claimedBonus());
            case DailyChallengeCore.SLOT_PERSONAL1 ->
                    new DailyChallengeCore.PlayerDay(
                            day.periodId(),
                            day.playerId(),
                            day.shared(),
                            day.personal0(),
                            day.personal1(),
                            day.progressShared(),
                            day.progress0(),
                            progress,
                            day.claimedShared(),
                            day.claimedPersonal0(),
                            day.claimedPersonal1(),
                            day.claimedBonus());
            default -> throw new IllegalArgumentException(slot);
        };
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
