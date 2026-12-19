package dev.fugu.playerux.onboarding;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.error.FuguErrorCode;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Onboarding progression + lifetime-one reward state machine (B-239 design §3-4).
 *
 * <p>Step 1 (menu) advances only on the client's HUB_SHOWN ack (actual HubMenuScreen display).
 * Step 2 (trader) is checked asynchronously via {@link OnboardingPorts.TraderProbe}; step 3
 * (combat) is polled on the main thread via {@link OnboardingPorts.CombatProbe} fail-closed.
 * When either capability is missing, steps 2/3 and the reward are never started — guidance only.
 *
 * <p>Reward: on completing all three steps, {@code reward-state=PENDING} with the fixed
 * idempotency key {@code onboarding-v1-<uuid>} and payload
 * {@code {"id":"fugu:gacha_ticket_common","count":3}} is persisted first; only after that write
 * is flushed does the async task call Core {@code executeReward}. OK/replay -&gt; ISSUED (one
 * completion chat), IDEMPOTENCY_CONFLICT/other permanent codes -&gt; FAILED_STOP (no retry),
 * temporary codes (QUEUE_FULL etc.) and Core-not-ACTIVE keep PENDING with 10s-&gt;60s backoff.
 * Restarts and rejoins resume PENDING with the identical key and payload.
 */
public final class OnboardingService {

    public static final String REWARD_PAYLOAD = "{\"id\":\"fugu:gacha_ticket_common\",\"count\":3}";
    public static final String REWARD_CURRENCY_ID = "fugu_coin";
    public static final String REWARD_IDEM_PREFIX = "onboarding-v1-";
    /** A pending toast with no ack for this long expires and frees the pending slot. */
    public static final long PENDING_TOAST_EXPIRY_MS = 15_000L;
    public static final String CELEBRATE_CHAT =
            "🎉 最初の一歩を達成しました！入門報酬は郵便に届きます（/fugu claim）";
    public static final String REWARD_ISSUED_CHAT =
            "入門報酬（ガチャチケット Common×3）を郵便に送りました。/fugu claim で受け取れます";
    public static final long TOAST_INTERVAL_MS = 3_000L;

    private static final Set<FuguErrorCode> TRANSIENT_CODES =
            Set.of(
                    FuguErrorCode.QUEUE_FULL,
                    FuguErrorCode.CORE_BACKPRESSURE,
                    FuguErrorCode.COMMIT_UNKNOWN,
                    FuguErrorCode.MAINTENANCE_REQUIRED,
                    FuguErrorCode.STALE_CONTROL_EPOCH,
                    FuguErrorCode.ADMISSION_REJECTED,
                    FuguErrorCode.INTERNAL);

    public record Capabilities(boolean tradersAvailable, boolean combatAvailable) {
        public boolean bothAvailable() {
            return tradersAvailable && combatAvailable;
        }

        /** B-215 (left Alt) is not integrated in B-239: always false. */
        public boolean leftAltAvailable() {
            return false;
        }
    }

    private final OnboardingStore store;
    private final OnboardingPorts.TraderProbe traderProbe;
    private final OnboardingPorts.CombatProbe combatProbe;
    private final OnboardingPorts.RewardGateway rewardGateway;
    private final OnboardingPorts.Effects effects;
    private final OnboardingPorts.TaskPort tasks;
    private final LongSupplier clockMs;
    private final Logger logger;
    private final boolean enabled;
    private final long returnDigestOfflineMs;

    private final Map<UUID, Long> lastToastOfferAtMs = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> rewardRetryAttempts = new ConcurrentHashMap<>();
    private final Set<UUID> rewardInFlight = ConcurrentHashMap.newKeySet();
    /** Per-player in-flight guard so the 5s async trader tick never stacks 9-trader queries. */
    private final Set<UUID> traderChecksInFlight = ConcurrentHashMap.newKeySet();
    /**
     * Per-player announcement locks: the celebration/completion delivery (check + send + mark)
     * runs atomically under the player's lock, so the async grant thread and the join thread
     * can never both send the same one-time chat. Locks are intentionally never removed
     * (removing one mid-flight could split the lock); one small object per known player.
     */
    private final Map<UUID, Object> announcementLocks = new ConcurrentHashMap<>();
    /**
     * Capabilities snapshot sampled on the main thread ({@link #refreshCapabilities()}). The
     * combat probe is main-thread-only, so async callers read this cache instead of probing.
     */
    private volatile Capabilities capabilitiesCache = new Capabilities(false, false);

    public OnboardingService(
            OnboardingStore store,
            OnboardingPorts.TraderProbe traderProbe,
            OnboardingPorts.CombatProbe combatProbe,
            OnboardingPorts.RewardGateway rewardGateway,
            OnboardingPorts.Effects effects,
            OnboardingPorts.TaskPort tasks,
            LongSupplier clockMs,
            Logger logger,
            boolean enabled,
            long returnDigestOfflineHours) {
        this.store = store;
        this.traderProbe = traderProbe;
        this.combatProbe = combatProbe;
        this.rewardGateway = rewardGateway;
        this.effects = effects;
        this.tasks = tasks;
        this.clockMs = clockMs;
        this.logger = logger;
        this.enabled = enabled;
        this.returnDigestOfflineMs =
                Duration.ofHours(Math.max(0L, returnDigestOfflineHours)).toMillis();
    }

    public boolean enabled() {
        return enabled;
    }

    public OnboardingStore store() {
        return store;
    }

    /**
     * Cached capabilities read. Safe from any thread: this never calls the main-thread-only
     * combat probe. Call {@link #refreshCapabilities()} on the main thread to resample.
     */
    public Capabilities capabilities() {
        return capabilitiesCache;
    }

    /**
     * Samples both probes and stores the result as the cache. MAIN THREAD ONLY (the combat
     * probe contract). Called from the 1s main-thread poll, step application and snapshots.
     */
    public Capabilities refreshCapabilities() {
        boolean traders = false;
        boolean combat = false;
        try {
            traders = traderProbe != null && traderProbe.available();
        } catch (RuntimeException ex) {
            traders = false;
        }
        try {
            combat = combatProbe != null && combatProbe.available();
        } catch (RuntimeException ex) {
            combat = false;
        }
        Capabilities sampled = new Capabilities(traders, combat);
        capabilitiesCache = sampled;
        return sampled;
    }

    /**
     * Join-time entry creation. 新規は OFFER_PENDING、既存者は SKIPPED_EXISTING (welcome 強制なし)。
     * A persisted PENDING reward resumes with the same key/payload even across restarts.
     */
    public Optional<OnboardingState> ensurePlayer(UUID playerId, boolean hasPlayedBefore) {
        if (!enabled || playerId == null) {
            return store.get(playerId);
        }
        boolean existed = store.contains(playerId);
        OnboardingState state = store.getOrCreate(playerId, hasPlayedBefore);
        if (!existed) {
            store.saveAsync();
        }
        if (state.rewardState() == OnboardingState.RewardState.PENDING) {
            scheduleRewardAttempt(playerId);
        }
        return Optional.of(state);
    }

    /** Startup resume for every persisted PENDING reward. Main thread (called from start()). */
    public void resumePendingRewards() {
        if (!enabled) {
            return;
        }
        refreshCapabilities();
        for (OnboardingState state : store.states()) {
            if (state.rewardState() == OnboardingState.RewardState.PENDING) {
                scheduleRewardAttempt(state.playerId());
            } else if (state.rewardState() == OnboardingState.RewardState.NONE
                    && state.allStepsDone()) {
                // Steps completed while a capability was missing: retry starting the reward.
                maybeStartReward(state);
            }
        }
    }

    /** Re-checks reward start for a completed course (capabilities may have recovered). */
    public void nudgeRewardStart(UUID playerId) {
        if (!enabled || playerId == null) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.rewardState() == OnboardingState.RewardState.NONE) {
                                maybeStartReward(state);
                            }
                        });
    }

    // ------------------------------------------------------------------ step 1: menu ack

    public void onHubShown(UUID playerId) {
        if (!enabled) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.setStepMenu()) {
                                afterStepsChanged(state);
                            }
                        });
    }

    // ------------------------------------------------------------------ step 2: trader (async)

    /**
     * Async entry point (5s periodic task on a worker thread). Fail-closed when unavailable.
     * Reads only the main-thread-sampled capabilities cache (never the combat probe) and is
     * single-flight per player: while a 9-trader query is running, later ticks are skipped.
     */
    public void checkTraderAsync(UUID playerId) {
        if (!enabled || playerId == null) {
            return;
        }
        Optional<OnboardingState> state = store.get(playerId);
        if (state.isEmpty()) {
            return;
        }
        if (state.get().stepTrader()) {
            nudgeRewardStart(playerId);
            return;
        }
        if (!capabilities().bothAvailable()) {
            // §3-4: either capability missing -> no step 2/3 progress is recorded at all.
            return;
        }
        if (!traderChecksInFlight.add(playerId)) {
            return; // a query for this player is already running; skip this tick
        }
        try {
            java.util.concurrent.CompletableFuture<Boolean> future =
                    traderProbe.anyUnlocked(playerId);
            if (future == null) {
                traderChecksInFlight.remove(playerId);
                return;
            }
            future.whenComplete(
                    (unlocked, err) -> {
                        try {
                            if (err == null && Boolean.TRUE.equals(unlocked)) {
                                tasks.sync(() -> applyTraderStep(playerId));
                            }
                        } finally {
                            traderChecksInFlight.remove(playerId);
                        }
                    });
        } catch (RuntimeException ex) {
            traderChecksInFlight.remove(playerId);
            logger.log(Level.FINE, "Trader unlock check failed player=" + playerId, ex);
        }
    }

    /** Main-thread step application (delivered via {@link OnboardingPorts.TaskPort#sync}). */
    public void applyTraderStep(UUID playerId) {
        if (!enabled) {
            return;
        }
        Capabilities caps = refreshCapabilities();
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (caps.bothAvailable() && state.setStepTrader()) {
                                afterStepsChanged(state);
                            }
                        });
    }

    // ------------------------------------------------------------------ step 3: combat (main-thread poll)

    /** Must be called on the main thread (the combat probe is main-thread-only). */
    public void pollCombat(UUID playerId) {
        if (!enabled || playerId == null) {
            return;
        }
        Optional<OnboardingState> found = store.get(playerId);
        if (found.isEmpty()) {
            return;
        }
        OnboardingState state = found.get();
        if (state.stepCombat()) {
            nudgeRewardStart(playerId);
            return;
        }
        Capabilities caps = refreshCapabilities();
        if (!caps.bothAvailable()) {
            // §3-4: either capability missing -> no step 2/3 progress is recorded at all.
            return;
        }
        boolean selected = safely(() -> combatProbe.hasSelectedClass(playerId));
        boolean combatMode = safely(() -> combatProbe.isCombatMode(playerId));
        if (selected && combatMode && state.setStepCombat()) {
            afterStepsChanged(state);
        }
    }

    private boolean safely(java.util.function.Supplier<Boolean> call) {
        try {
            return Boolean.TRUE.equals(call.get());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ welcome / hud

    public void onWelcomeShown(UUID playerId) {
        if (!enabled) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.setWelcomeShown(clockMs.getAsLong())) {
                                store.saveAsync();
                            }
                        });
    }

    public void setHudHidden(UUID playerId, boolean hidden) {
        if (!enabled) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.setHudHidden(hidden)) {
                                store.saveAsync();
                                effects.sendSnapshot(playerId);
                            }
                        });
    }

    // ------------------------------------------------------------------ toasts

    /**
     * Offers a first-action toast when its生涯 bit is not yet confirmed and at least 3s passed
     * since the previous offer. A different toast already occupying {@code pending-toast} is
     * never overwritten; once that pending offer has been unanswered for
     * {@link #PENDING_TOAST_EXPIRY_MS} it expires and the slot frees up. The same toast id may
     * be re-offered after the 3s interval. Sets {@code pending-toast} durably before sending.
     */
    public boolean tryOfferToast(UUID playerId, int toastId) {
        if (!enabled || playerId == null || toastId < 0 || toastId > 5) {
            return false;
        }
        Optional<OnboardingState> found = store.get(playerId);
        if (found.isEmpty()) {
            return false;
        }
        OnboardingState state = found.get();
        if (state.toastConfirmed(toastId)) {
            return false;
        }
        long now = clockMs.getAsLong();
        int pending = state.pendingToast();
        if (pending >= 0 && pending != toastId) {
            if (!isPendingExpired(state.pendingToastAt(), now)) {
                return false;
            }
            state.setPendingToast(-1, 0L); // expired pending: clear before offering the new one
        }
        Long last = lastToastOfferAtMs.get(playerId);
        long lastOfferAt = last == null ? 0L : last.longValue();
        if (pending >= 0) {
            lastOfferAt = Math.max(lastOfferAt, state.pendingToastAt());
        }
        if (lastOfferAt > 0L && now - lastOfferAt < TOAST_INTERVAL_MS) {
            return false;
        }
        state.setPendingToast(toastId, now);
        lastToastOfferAtMs.put(playerId, now);
        store.saveAsync();
        effects.sendToastOffer(playerId, toastId);
        return true;
    }

    /** An unanswered pending toast expires after {@link #PENDING_TOAST_EXPIRY_MS} (15s). */
    static boolean isPendingExpired(long pendingToastAtMs, long nowMs) {
        return pendingToastAtMs <= 0L || nowMs - pendingToastAtMs >= PENDING_TOAST_EXPIRY_MS;
    }

    /** Join/channel resend of a persisted pending toast (cleared only by ack/suppression). */
    public boolean resendPendingToast(UUID playerId) {
        if (!enabled || playerId == null) {
            return false;
        }
        Optional<OnboardingState> found = store.get(playerId);
        if (found.isEmpty()) {
            return false;
        }
        OnboardingState state = found.get();
        int pending = state.pendingToast();
        if (pending < 0 || pending > 5 || state.toastConfirmed(pending)) {
            return false;
        }
        long now = clockMs.getAsLong();
        state.setPendingToast(pending, now);
        lastToastOfferAtMs.put(playerId, now);
        store.saveAsync();
        effects.sendToastOffer(playerId, pending);
        return true;
    }

    public void onToastShown(UUID playerId, int toastId) {
        if (!enabled) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.confirmToastShown(toastId)) {
                                store.saveAsync();
                                effects.sendSnapshot(playerId);
                            }
                        });
    }

    public void onToastSuppressed(UUID playerId, int toastId) {
        if (!enabled) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            if (state.clearPendingToast(toastId)) {
                                store.saveAsync();
                            }
                        });
    }

    // ------------------------------------------------------------------ quit / digest gate

    /** PlayerQuitEvent and onDisable only — never updated on join. */
    public void markLastQuit(UUID playerId, long nowMs) {
        if (!enabled || playerId == null) {
            return;
        }
        store.get(playerId)
                .ifPresent(
                        state -> {
                            state.setLastQuitAt(nowMs);
                            store.saveAsync();
                        });
    }

    /** JoinDigestGate semantics: enabled && absence &gt;= configured hours (synchronous read). */
    public boolean suppressesLegacyJoinDelivery(UUID playerId) {
        if (!enabled || playerId == null) {
            return false;
        }
        Optional<OnboardingState> state = store.get(playerId);
        if (state.isEmpty()) {
            return false;
        }
        long lastQuit = state.get().lastQuitAt();
        if (lastQuit <= 0L) {
            return false;
        }
        return clockMs.getAsLong() - lastQuit >= returnDigestOfflineMs;
    }

    public long returnDigestOfflineMs() {
        return returnDigestOfflineMs;
    }

    // ------------------------------------------------------------------ snapshot for the wire

    /** Main-thread snapshot builder; resamples capabilities before reading them. */
    public OnboardingWireCodec.Snapshot snapshotData(UUID playerId) {
        Optional<OnboardingState> found = store.get(playerId);
        Capabilities caps = refreshCapabilities();
        if (found.isEmpty()) {
            return new OnboardingWireCodec.Snapshot(
                    false,
                    false,
                    false,
                    false,
                    caps.tradersAvailable(),
                    caps.combatAvailable(),
                    false,
                    0,
                    OnboardingState.RewardState.NONE,
                    -1);
        }
        OnboardingState state = found.get();
        boolean completed = state.allStepsDone();
        return new OnboardingWireCodec.Snapshot(
                state.welcomeState() == OnboardingState.WelcomeState.OFFER_PENDING,
                !completed,
                completed,
                state.hudHidden(),
                caps.tradersAvailable(),
                caps.combatAvailable(),
                false,
                state.stepsMask(),
                state.rewardState(),
                state.pendingToast());
    }

    // ------------------------------------------------------------------ reward machine

    private void afterStepsChanged(OnboardingState state) {
        state.markCompletedAt(clockMs.getAsLong());
        store.saveAsync();
        effects.sendSnapshot(state.playerId());
        maybeStartReward(state);
    }

    private void maybeStartReward(OnboardingState state) {
        if (!state.allStepsDone()) {
            return;
        }
        Capabilities caps = capabilities();
        if (!caps.bothAvailable()) {
            // 機能が揃わない環境では案内のみ。達成/失敗/報酬は記録しない。
            return;
        }
        String idem = REWARD_IDEM_PREFIX + state.playerId();
        if (!state.tryBeginReward(idem, REWARD_PAYLOAD, REWARD_CURRENCY_ID, clockMs.getAsLong())) {
            return;
        }
        store.saveAsync();
        effects.sendSnapshot(state.playerId());
        // Each announcement half has its own flag and is only consumed after confirmed
        // delivery; whatever could not be delivered now is retried by the common delivery
        // entry point (join / channel registration / initial sync).
        deliverPendingAnnouncements(state.playerId());
        scheduleRewardAttempt(state.playerId());
    }

    private Object announcementLock(UUID playerId) {
        return announcementLocks.computeIfAbsent(playerId, k -> new Object());
    }

    /**
     * Common one-time announcement delivery (patrol A2 P1-1/P2-1). The celebration S2C and
     * the celebration chat have separate persisted flags, and the ISSUED completion chat has
     * its own; each half is sent at most once across all call sites:
     *
     * <ul>
     *   <li>CELEBRATE S2C — only when the onboarding channel is registered
     *       ({@code celebrate-sent}).
     *   <li>Celebration chat — whenever the player is online, even before channel
     *       registration ({@code celebrate-chat-sent}).
     *   <li>ISSUED completion chat — whenever the player is online ({@code reward-announced}).
     * </ul>
     *
     * <p>Check + send + mark run atomically under the per-player announcement lock, so the
     * async grant thread and the join/channel threads can never double-send. Safe to call
     * from any thread and any number of times; undelivered halves simply stay pending.
     */
    public void deliverPendingAnnouncements(UUID playerId) {
        if (!enabled || playerId == null) {
            return;
        }
        synchronized (announcementLock(playerId)) {
            Optional<OnboardingState> found = store.get(playerId);
            if (found.isEmpty()) {
                return;
            }
            OnboardingState state = found.get();
            boolean changed = false;
            if (state.rewardState() == OnboardingState.RewardState.NONE) {
                return;
            }
            if (!state.celebrateSent() && effects.canSendCelebrate(playerId)) {
                if (effects.sendCelebrate(playerId, false)) {
                    changed |= state.markCelebrateSent();
                }
            }
            if (!state.celebrateChatSent()) {
                if (effects.say(playerId, CELEBRATE_CHAT)) {
                    changed |= state.markCelebrateChatSent();
                }
            }
            if (state.rewardState() == OnboardingState.RewardState.ISSUED
                    && !state.rewardAnnounced()) {
                if (effects.say(playerId, REWARD_ISSUED_CHAT)) {
                    changed |= state.markRewardAnnounced();
                }
            }
            if (changed) {
                store.saveAsync();
            }
        }
    }

    /**
     * Join-time announcement recovery. Delegates to {@link #deliverPendingAnnouncements(UUID)}
     * so the chat half lands immediately while the S2C half waits for channel registration.
     */
    public void onPlayerOnline(UUID playerId) {
        deliverPendingAnnouncements(playerId);
    }

    private void scheduleRewardAttempt(UUID playerId) {
        tasks.async(
                () -> {
                    // PENDING(and celebrate-sent) must be durable before the Core call.
                    store.flushSync();
                    executeRewardAttempt(playerId);
                });
    }

    /** Async reward execution; also directly callable from tests. Single-flight per player. */
    public void executeRewardAttempt(UUID playerId) {
        if (!enabled || playerId == null || !rewardInFlight.add(playerId)) {
            return;
        }
        try {
            Optional<OnboardingState> found = store.get(playerId);
            if (found.isEmpty()) {
                return;
            }
            OnboardingState state = found.get();
            if (state.rewardState() != OnboardingState.RewardState.PENDING) {
                return;
            }
            String idem = state.rewardIdemKey();
            if (idem == null || idem.isBlank()) {
                idem = REWARD_IDEM_PREFIX + playerId;
            }
            String payload = state.rewardPayload();
            if (payload == null || payload.isBlank()) {
                payload = REWARD_PAYLOAD;
            }
            String currencyId = state.rewardCurrencyId();
            if (currencyId == null || currencyId.isBlank()) {
                currencyId = REWARD_CURRENCY_ID;
            }
            OperationService.OperationResult result = null;
            boolean transientFailure = false;
            try {
                result = rewardGateway.grant(playerId, idem, payload, currencyId);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Onboarding reward grant threw player=" + playerId, ex);
                transientFailure = true;
            }
            if (!transientFailure && result != null && result.errorCode() == FuguErrorCode.OK) {
                if (state.transitionReward(
                        OnboardingState.RewardState.ISSUED, clockMs.getAsLong())) {
                    rewardRetryAttempts.remove(playerId);
                    store.saveAsync();
                    effects.sendSnapshot(playerId);
                    // Atomic one-time completion announcement (per-player lock): an offline
                    // grant keeps every flag unset and the next join/channel-ready call
                    // delivers each pending half exactly once.
                    deliverPendingAnnouncements(playerId);
                }
                return;
            }
            if (!transientFailure
                    && result != null
                    && result.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
                stopReward(state, result.errorCode());
                return;
            }
            if (!transientFailure && result != null && !isTransient(result.errorCode())) {
                stopReward(state, result.errorCode());
                return;
            }
            // Temporary: Core not ACTIVE (null), QUEUE_FULL 等, or gateway exception.
            scheduleRetry(playerId);
        } finally {
            rewardInFlight.remove(playerId);
        }
    }

    private void stopReward(OnboardingState state, FuguErrorCode code) {
        if (state.transitionReward(OnboardingState.RewardState.FAILED_STOP, clockMs.getAsLong())) {
            rewardRetryAttempts.remove(state.playerId());
            store.saveAsync();
            logger.warning(
                    "Onboarding reward stopped (FAILED_STOP) player="
                            + state.playerId()
                            + " code="
                            + code
                            + " idem="
                            + state.rewardIdemKey());
            effects.sendSnapshot(state.playerId());
        }
    }

    private void scheduleRetry(UUID playerId) {
        int attempt = rewardRetryAttempts.getOrDefault(playerId, 0);
        rewardRetryAttempts.put(playerId, attempt + 1);
        tasks.laterAsync(
                () -> executeRewardAttempt(playerId), backoffMs(attempt));
    }

    static boolean isTransient(FuguErrorCode code) {
        return code != null && TRANSIENT_CODES.contains(code);
    }

    /** 10s -&gt; 20s -&gt; 40s -&gt; 60s (cap), deterministic for tests. */
    static long backoffMs(int attempt) {
        int clamped = Math.max(0, Math.min(attempt, 3));
        return Math.min(10_000L << clamped, 60_000L);
    }

    /** Drops volatile per-session rate state on quit (persisted state is untouched). */
    public void forgetSessionRates(UUID playerId) {
        if (playerId != null) {
            lastToastOfferAtMs.remove(playerId);
        }
    }

    /** Test/diagnostic visibility for the single-flight guard. */
    boolean rewardInFlight(UUID playerId) {
        return rewardInFlight.contains(playerId);
    }
}
