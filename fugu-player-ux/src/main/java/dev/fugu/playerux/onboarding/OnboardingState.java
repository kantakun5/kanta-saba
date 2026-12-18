package dev.fugu.playerux.onboarding;

import java.util.UUID;

/**
 * Per-player onboarding state persisted in {@code plugins/FuguPlayerUx/onboarding.yml}
 * (schema-version 1). All mutators are synchronized on the state instance; the store snapshot
 * copies under the same lock so a background writer never observes a half-applied transition.
 */
public final class OnboardingState {

    public enum WelcomeState {
        OFFER_PENDING,
        SHOWN,
        SKIPPED_EXISTING
    }

    public enum RewardState {
        NONE,
        PENDING,
        ISSUED,
        FAILED_STOP
    }

    /** Immutable copy used for persistence snapshots and unit-test assertions. */
    public record Snapshot(
            UUID playerId,
            WelcomeState welcomeState,
            boolean stepMenu,
            boolean stepTrader,
            boolean stepCombat,
            boolean hudHidden,
            RewardState rewardState,
            String rewardIdemKey,
            String rewardPayload,
            long rewardUpdatedAt,
            int toastMask,
            int pendingToast,
            long pendingToastAt,
            boolean celebrateSent,
            boolean celebrateChatSent,
            boolean rewardAnnounced,
            String rewardCurrencyId,
            long lastQuitAt,
            long welcomeShownAt,
            long completedAt) {}

    private final UUID playerId;
    private WelcomeState welcomeState;
    private boolean stepMenu;
    private boolean stepTrader;
    private boolean stepCombat;
    private boolean hudHidden;
    private RewardState rewardState = RewardState.NONE;
    private String rewardIdemKey = "";
    private String rewardPayload = "";
    private String rewardCurrencyId = "";
    private long rewardUpdatedAt;
    private int toastMask;
    private int pendingToast = -1;
    private long pendingToastAt;
    /** CELEBRATE S2C delivered flag. */
    private boolean celebrateSent;
    /** Celebration chat delivered flag (split from the S2C flag for partial delivery). */
    private boolean celebrateChatSent;
    private boolean rewardAnnounced;
    private long lastQuitAt;
    private long welcomeShownAt;
    private long completedAt;

    public OnboardingState(UUID playerId, WelcomeState welcomeState) {
        this.playerId = playerId;
        this.welcomeState = welcomeState == null ? WelcomeState.OFFER_PENDING : welcomeState;
    }

    private OnboardingState(Snapshot s) {
        this.playerId = s.playerId();
        this.welcomeState = s.welcomeState();
        this.stepMenu = s.stepMenu();
        this.stepTrader = s.stepTrader();
        this.stepCombat = s.stepCombat();
        this.hudHidden = s.hudHidden();
        this.rewardState = s.rewardState();
        this.rewardIdemKey = s.rewardIdemKey();
        this.rewardPayload = s.rewardPayload();
        this.rewardCurrencyId = s.rewardCurrencyId();
        this.rewardUpdatedAt = s.rewardUpdatedAt();
        this.toastMask = s.toastMask();
        this.pendingToast = s.pendingToast();
        this.pendingToastAt = s.pendingToastAt();
        this.celebrateSent = s.celebrateSent();
        this.celebrateChatSent = s.celebrateChatSent();
        this.rewardAnnounced = s.rewardAnnounced();
        this.lastQuitAt = s.lastQuitAt();
        this.welcomeShownAt = s.welcomeShownAt();
        this.completedAt = s.completedAt();
    }

    static OnboardingState fromSnapshot(Snapshot s) {
        return new OnboardingState(s);
    }

    public UUID playerId() {
        return playerId;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                playerId,
                welcomeState,
                stepMenu,
                stepTrader,
                stepCombat,
                hudHidden,
                rewardState,
                rewardIdemKey,
                rewardPayload,
                rewardUpdatedAt,
                toastMask,
                pendingToast,
                pendingToastAt,
                celebrateSent,
                celebrateChatSent,
                rewardAnnounced,
                rewardCurrencyId,
                lastQuitAt,
                welcomeShownAt,
                completedAt);
    }

    public synchronized WelcomeState welcomeState() {
        return welcomeState;
    }

    public synchronized boolean stepMenu() {
        return stepMenu;
    }

    public synchronized boolean stepTrader() {
        return stepTrader;
    }

    public synchronized boolean stepCombat() {
        return stepCombat;
    }

    public synchronized boolean hudHidden() {
        return hudHidden;
    }

    public synchronized RewardState rewardState() {
        return rewardState;
    }

    public synchronized String rewardIdemKey() {
        return rewardIdemKey;
    }

    public synchronized String rewardPayload() {
        return rewardPayload;
    }

    public synchronized String rewardCurrencyId() {
        return rewardCurrencyId;
    }

    public synchronized long rewardUpdatedAt() {
        return rewardUpdatedAt;
    }

    public synchronized int toastMask() {
        return toastMask;
    }

    public synchronized int pendingToast() {
        return pendingToast;
    }

    public synchronized long pendingToastAt() {
        return pendingToastAt;
    }

    public synchronized boolean celebrateSent() {
        return celebrateSent;
    }

    public synchronized boolean celebrateChatSent() {
        return celebrateChatSent;
    }

    public synchronized boolean rewardAnnounced() {
        return rewardAnnounced;
    }

    public synchronized long lastQuitAt() {
        return lastQuitAt;
    }

    public synchronized long welcomeShownAt() {
        return welcomeShownAt;
    }

    public synchronized long completedAt() {
        return completedAt;
    }

    public synchronized boolean allStepsDone() {
        return stepMenu && stepTrader && stepCombat;
    }

    /** stepsMask bit0=menu, bit1=trader, bit2=combat (wire contract). */
    public synchronized int stepsMask() {
        return (stepMenu ? 0x01 : 0) | (stepTrader ? 0x02 : 0) | (stepCombat ? 0x04 : 0);
    }

    public synchronized boolean toastConfirmed(int toastId) {
        return toastId >= 0 && toastId < 6 && (toastMask & (1 << toastId)) != 0;
    }

    synchronized boolean setStepMenu() {
        if (stepMenu) {
            return false;
        }
        stepMenu = true;
        return true;
    }

    synchronized boolean setStepTrader() {
        if (stepTrader) {
            return false;
        }
        stepTrader = true;
        return true;
    }

    synchronized boolean setStepCombat() {
        if (stepCombat) {
            return false;
        }
        stepCombat = true;
        return true;
    }

    synchronized boolean setWelcomeShown(long nowMs) {
        if (welcomeState != WelcomeState.OFFER_PENDING) {
            return false;
        }
        welcomeState = WelcomeState.SHOWN;
        welcomeShownAt = nowMs;
        return true;
    }

    synchronized boolean setHudHidden(boolean hidden) {
        if (hudHidden == hidden) {
            return false;
        }
        hudHidden = hidden;
        return true;
    }

    synchronized void setLastQuitAt(long nowMs) {
        lastQuitAt = nowMs;
    }

    synchronized boolean markCompletedAt(long nowMs) {
        if (completedAt != 0L || !allStepsDone()) {
            return false;
        }
        completedAt = nowMs;
        return true;
    }

    /**
     * NONE -&gt; PENDING の原子遷移。既に PENDING/ISSUED/FAILED_STOP の場合は false
     * （生涯 1 回・同一キーの再送のみ許可）。
     */
    synchronized boolean tryBeginReward(String idemKey, String payload, String currencyId, long nowMs) {
        if (rewardState != RewardState.NONE) {
            return false;
        }
        rewardState = RewardState.PENDING;
        rewardIdemKey = idemKey;
        rewardPayload = payload;
        rewardCurrencyId = currencyId == null ? "" : currencyId;
        rewardUpdatedAt = nowMs;
        return true;
    }

    /** PENDING -&gt; next の原子遷移。PENDING でなければ false。 */
    synchronized boolean transitionReward(RewardState next, long nowMs) {
        if (rewardState != RewardState.PENDING || next == RewardState.PENDING || next == RewardState.NONE) {
            return false;
        }
        rewardState = next;
        rewardUpdatedAt = nowMs;
        return true;
    }

    /** Idempotent mark used after a confirmed S2C delivery; returns whether anything changed. */
    synchronized boolean markCelebrateSent() {
        if (celebrateSent) {
            return false;
        }
        celebrateSent = true;
        return true;
    }

    /** Idempotent mark used after a confirmed celebration-chat delivery. */
    synchronized boolean markCelebrateChatSent() {
        if (celebrateChatSent) {
            return false;
        }
        celebrateChatSent = true;
        return true;
    }

    synchronized boolean markRewardAnnounced() {
        if (rewardAnnounced) {
            return false;
        }
        rewardAnnounced = true;
        return true;
    }

    synchronized void setPendingToast(int toastId, long atMs) {
        pendingToast = toastId;
        pendingToastAt = toastId < 0 ? 0L : atMs;
    }

    /** TOAST_SHOWN: pending が一致したときのみビット確定＋pending 解除。 */
    synchronized boolean confirmToastShown(int toastId) {
        if (toastId < 0 || toastId >= 6 || pendingToast != toastId) {
            return false;
        }
        toastMask |= (1 << toastId);
        pendingToast = -1;
        pendingToastAt = 0L;
        return true;
    }

    /** TOAST_SUPPRESSED: pending 解除のみ（ビットは確定しない＝次回再提案可能）。 */
    synchronized boolean clearPendingToast(int toastId) {
        if (pendingToast != toastId) {
            return false;
        }
        pendingToast = -1;
        pendingToastAt = 0L;
        return true;
    }
}
