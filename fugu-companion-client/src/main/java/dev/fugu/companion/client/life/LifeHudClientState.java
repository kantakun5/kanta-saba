package dev.fugu.companion.client.life;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pure display-side HUD state for the life HUD overlay. This is an independent client model
 * (own records, no {@code LifeWireCodec} / {@code LifeHudSyncState} dependency): the Fabric
 * receiver owns session/sequence gating and this class only holds the latest display values,
 * cooldown countdowns, the pinned quest, and FIFO floats.
 *
 * <p>Snapshot time-expiry is opt-in: with the default constructor a snapshot never expires by
 * time (only {@link #clear()} / {@link #applyClear} close it). Floats always expire after
 * {@code floatTtlMs} for display purposes.
 */
public final class LifeHudClientState {
    public static final int MAX_MAINS = 2;
    /** Valid life-job ordinal range ({@code LifeJob} {@code 0..6}); keys outside it are dropped. */
    public static final int MIN_JOB_ID = 0;

    public static final int MAX_JOB_ID = 6;
    public static final int MAX_COOLDOWNS = 14;
    public static final int MAX_FLOATS = 8;
    /** Default display lifetime of one floating gain text (UI only, not a game value). */
    public static final long DEFAULT_FLOAT_TTL_MS = 3_000L;

    private final long snapshotTtlMs;
    private final long floatTtlMs;

    private List<MainJobView> mains = List.of();
    private final Map<CooldownKey, CooldownView> cooldowns = new LinkedHashMap<>();
    private PinnedQuestView pinnedQuest;
    private final List<FloatView> floats = new ArrayList<>();
    private boolean snapshotPresent;
    private long snapshotReceivedMonoMs = -1L;
    private ClearReason lastClearReason;

    public LifeHudClientState() {
        this(0L, DEFAULT_FLOAT_TTL_MS);
    }

    /** @param snapshotTtlMs snapshot time-expiry in ms; {@code <= 0} disables time expiry */
    public LifeHudClientState(long snapshotTtlMs, long floatTtlMs) {
        this.snapshotTtlMs = Math.max(0L, snapshotTtlMs);
        this.floatTtlMs = Math.max(1L, floatTtlMs);
    }

    // ---------- own display records ----------

    public record MainJobView(int jobId, int level, long xpInLevel, long xpToNext) {
        public MainJobView {
            level = Math.max(1, Math.min(100, level));
            xpInLevel = Math.max(0L, xpInLevel);
            xpToNext = Math.max(0L, xpToNext);
        }

        public static MainJobView of(int jobId, int level, long xpInLevel, long xpToNext) {
            return new MainJobView(jobId, level, xpInLevel, xpToNext);
        }

        public String jobName() {
            return LifeJob.japaneseNameOf(jobId);
        }

        public boolean isMaxLevel() {
            return level >= 100;
        }

        public double xpFraction() {
            if (isMaxLevel()) {
                return 1.0;
            }
            if (xpToNext <= 0L) {
                return 0.0;
            }
            double v = (double) xpInLevel / (double) xpToNext;
            return Math.max(0.0, Math.min(1.0, v));
        }
    }

    public record CooldownKey(int jobId, int slot) {
        public static CooldownKey of(int jobId, int slot) {
            return new CooldownKey(jobId, Math.max(1, Math.min(2, slot)));
        }
    }

    public record CooldownView(
            int jobId, int slot, int remainingMs, int totalMs, long receivedMonoMs) {
        public CooldownView {
            slot = Math.max(1, Math.min(2, slot));
            totalMs = Math.max(0, totalMs);
            remainingMs = Math.max(0, Math.min(remainingMs, totalMs));
        }

        public static CooldownView of(int jobId, int slot, int remainingMs, int totalMs) {
            return new CooldownView(jobId, slot, remainingMs, totalMs, -1L);
        }

        public static CooldownView at(
                int jobId, int slot, int remainingMs, int totalMs, long receivedMonoMs) {
            return new CooldownView(jobId, slot, remainingMs, totalMs, receivedMonoMs);
        }

        public CooldownKey key() {
            return new CooldownKey(jobId, slot);
        }

        /**
         * Deletion form used by delta updates ({@code remainingMs == 0 && totalMs == 0}). Note
         * the compact constructor clamps {@code remainingMs} to {@code totalMs}, so an input
         * with {@code remainingMs > 0, totalMs == 0} also collapses to this deletion form.
         */
        public boolean isDeletionForm() {
            return remainingMs == 0 && totalMs == 0;
        }

        /** Remaining cooldown at {@code nowMonoMs}, counting down from the receive time. */
        public int remainingAt(long nowMonoMs) {
            long elapsed = receivedMonoMs >= 0L ? Math.max(0L, nowMonoMs - receivedMonoMs) : 0L;
            long left = (long) remainingMs - elapsed;
            return left <= 0L ? 0 : (int) Math.min(Integer.MAX_VALUE, left);
        }

        public boolean isReadyAt(long nowMonoMs) {
            return remainingAt(nowMonoMs) <= 0;
        }

        /** Seconds remaining (ceiling) for display, {@code 0} when ready. */
        public int remainingSecondsAt(long nowMonoMs) {
            int left = remainingAt(nowMonoMs);
            return left <= 0 ? 0 : (left + 999) / 1000;
        }

        public double progressAt(long nowMonoMs) {
            if (totalMs <= 0) {
                return 1.0;
            }
            double v = 1.0 - (double) remainingAt(nowMonoMs) / (double) totalMs;
            return Math.max(0.0, Math.min(1.0, v));
        }
    }

    public record PinnedQuestView(int slot, int progress, int goal, int status) {
        public PinnedQuestView {
            slot = Math.max(0, Math.min(2, slot));
            progress = Math.max(0, progress);
            goal = Math.max(1, goal);
            status = Math.max(0, Math.min(5, status));
        }

        public static PinnedQuestView of(int slot, int progress, int goal, int status) {
            return new PinnedQuestView(slot, progress, goal, status);
        }

        public LifeScreenModel.QuestStatus statusEnum() {
            return LifeScreenModel.QuestStatus.fromWireOrNull(status);
        }

        public boolean isComplete() {
            return progress >= goal;
        }

        public double progressFraction() {
            double v = (double) progress / (double) goal;
            return Math.max(0.0, Math.min(1.0, v));
        }
    }

    /** Floating gain text kind (§3.6 enum {@code 1=COIN_MINOR, 2=JOB_XP, 3=LEVEL_UP}). */
    public enum FloatKind {
        COIN_MINOR(1),
        JOB_XP(2),
        LEVEL_UP(3),
        UNKNOWN(0);

        private final int wire;

        FloatKind(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static FloatKind fromWire(int wire) {
            for (FloatKind kind : values()) {
                if (kind.wire == wire) {
                    return kind;
                }
            }
            return UNKNOWN;
        }
    }

    public record FloatView(int kind, int jobId, long amountMinorOrXp, long receivedMonoMs) {
        public FloatView {
            amountMinorOrXp = Math.max(0L, amountMinorOrXp);
        }

        public static FloatView of(int kind, int jobId, long amountMinorOrXp) {
            return new FloatView(kind, jobId, amountMinorOrXp, -1L);
        }

        public static FloatView at(int kind, int jobId, long amountMinorOrXp, long nowMonoMs) {
            return new FloatView(kind, jobId, amountMinorOrXp, nowMonoMs);
        }

        public FloatKind floatKind() {
            return FloatKind.fromWire(kind);
        }

        /** Amount with the receive time restamped (used when appending at {@code nowMonoMs}). */
        public FloatView receivedAt(long nowMonoMs) {
            return new FloatView(kind, jobId, amountMinorOrXp, nowMonoMs);
        }

        public boolean isExpiredAt(long nowMonoMs, long ttlMs) {
            return receivedMonoMs >= 0L && ttlMs > 0L && nowMonoMs - receivedMonoMs >= ttlMs;
        }
    }

    /** HUD clear reason (§3.6 enum {@code 1=DISCONNECT, 2=WORLD_CHANGE, 3=MODE_COMBAT, 4=EXPIRED}). */
    public enum ClearReason {
        DISCONNECT(1),
        WORLD_CHANGE(2),
        MODE_COMBAT(3),
        EXPIRED(4),
        UNKNOWN(0);

        private final int wire;

        ClearReason(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static ClearReason fromWire(int wire) {
            for (ClearReason reason : values()) {
                if (reason.wire == wire) {
                    return reason;
                }
            }
            return UNKNOWN;
        }
    }

    // ---------- updates ----------

    /** Full replacement (snapshot): mains, cooldowns, pinned quest, and floats together. */
    public synchronized void applySnapshot(
            List<MainJobView> newMains,
            List<CooldownView> newCooldowns,
            PinnedQuestView newPinnedQuest,
            List<FloatView> newFloats,
            long nowMonoMs) {
        mains = sanitizeMains(newMains);
        cooldowns.clear();
        if (newCooldowns != null) {
            for (CooldownView cd : newCooldowns) {
                if (cd != null && !cd.isDeletionForm()) {
                    cooldowns.put(cd.key(), cd.receivedMonoMs() >= 0L ? cd : restamp(cd, nowMonoMs));
                }
            }
            enforceCooldownBounds();
        }
        pinnedQuest = newPinnedQuest;
        floats.clear();
        appendFloatsInternal(newFloats, nowMonoMs);
        snapshotPresent = true;
        snapshotReceivedMonoMs = nowMonoMs;
        lastClearReason = null;
    }

    /**
     * Partial delta update applied as one consistent step: non-{@code null} mains replace the
     * main list, cooldown ops upsert (or delete in the {@code (0,0)} form), the pinned quest is
     * replaced only when {@code updatePinned} is set, and floats append FIFO (max 8). Cooldown
     * keys are bounded exactly as on the snapshot path (valid {@code jobId 0..6 / slot 1..2},
     * at most {@link #MAX_COOLDOWNS} entries).
     */
    public synchronized void applyDelta(
            List<MainJobView> mainsOrNull,
            List<CooldownView> cooldownOps,
            boolean updatePinned,
            PinnedQuestView pinnedOrNull,
            List<FloatView> floatsToAppend,
            long nowMonoMs) {
        if (!snapshotPresent) {
            return;
        }
        if (mainsOrNull != null) {
            mains = sanitizeMains(mainsOrNull);
        }
        if (cooldownOps != null) {
            for (CooldownView cd : cooldownOps) {
                if (cd == null) {
                    continue;
                }
                if (cd.isDeletionForm()) {
                    cooldowns.remove(cd.key());
                } else {
                    cooldowns.put(cd.key(), cd.receivedMonoMs() >= 0L ? cd : restamp(cd, nowMonoMs));
                }
            }
            enforceCooldownBounds();
        }
        if (updatePinned) {
            pinnedQuest = pinnedOrNull;
        }
        appendFloatsInternal(floatsToAppend, nowMonoMs);
        snapshotReceivedMonoMs = nowMonoMs;
    }

    public synchronized void updateMains(List<MainJobView> newMains, long nowMonoMs) {
        applyDelta(newMains, null, false, null, null, nowMonoMs);
    }

    public synchronized void putCooldown(CooldownView cooldown, long nowMonoMs) {
        if (cooldown == null) {
            return;
        }
        applyDelta(
                null,
                List.of(cooldown.receivedMonoMs() >= 0L ? cooldown : restamp(cooldown, nowMonoMs)),
                false,
                null,
                null,
                nowMonoMs);
    }

    public synchronized void removeCooldown(int jobId, int slot) {
        cooldowns.remove(CooldownKey.of(jobId, slot));
    }

    public synchronized void setPinnedQuest(PinnedQuestView pinned) {
        if (!snapshotPresent) {
            return;
        }
        pinnedQuest = pinned;
    }

    public synchronized void appendFloats(List<FloatView> toAppend, long nowMonoMs) {
        if (!snapshotPresent) {
            return;
        }
        appendFloatsInternal(toAppend, nowMonoMs);
    }

    /** Clears all display data; the next snapshot reopens the HUD. */
    public synchronized void clear() {
        clearActiveData();
        snapshotPresent = false;
        snapshotReceivedMonoMs = -1L;
    }

    public synchronized void applyClear(ClearReason reason) {
        clearActiveData();
        snapshotPresent = false;
        snapshotReceivedMonoMs = -1L;
        lastClearReason = reason == null ? ClearReason.UNKNOWN : reason;
    }

    public synchronized void applyClearWire(int clearReasonWire) {
        applyClear(ClearReason.fromWire(clearReasonWire));
    }

    /**
     * Expires the snapshot when its (opt-in) TTL has elapsed and prunes expired floats.
     *
     * @return {@code true} when the snapshot expired at {@code nowMonoMs}
     */
    public synchronized boolean checkTimeout(long nowMonoMs) {
        pruneExpiredFloats(nowMonoMs);
        if (snapshotPresent
                && snapshotTtlMs > 0L
                && snapshotReceivedMonoMs >= 0L
                && nowMonoMs - snapshotReceivedMonoMs >= snapshotTtlMs) {
            applyClear(ClearReason.EXPIRED);
            return true;
        }
        return false;
    }

    // ---------- queries ----------

    /** True while a snapshot is held and (when enabled) not yet time-expired. */
    public synchronized boolean isActive(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return snapshotPresent;
    }

    public synchronized boolean isSnapshotPresent() {
        return snapshotPresent;
    }

    public synchronized List<MainJobView> mains() {
        return mains;
    }

    public synchronized Optional<MainJobView> mainByJob(int jobId) {
        return mains.stream().filter(m -> m.jobId() == jobId).findFirst();
    }

    public synchronized Optional<CooldownView> cooldown(int jobId, int slot) {
        return Optional.ofNullable(cooldowns.get(CooldownKey.of(jobId, slot)));
    }

    public synchronized Map<CooldownKey, CooldownView> cooldowns() {
        return Map.copyOf(cooldowns);
    }

    public synchronized Optional<PinnedQuestView> pinnedQuest() {
        return Optional.ofNullable(pinnedQuest);
    }

    /** Stored floats in FIFO order (not yet time-filtered). */
    public synchronized List<FloatView> floats() {
        return List.copyOf(floats);
    }

    /** Floats still within their display TTL at {@code nowMonoMs}; expired ones are pruned. */
    public synchronized List<FloatView> visibleFloats(long nowMonoMs) {
        pruneExpiredFloats(nowMonoMs);
        return List.copyOf(floats);
    }

    public synchronized long snapshotReceivedMonoMs() {
        return snapshotReceivedMonoMs;
    }

    public synchronized long snapshotTtlMs() {
        return snapshotTtlMs;
    }

    public synchronized long floatTtlMs() {
        return floatTtlMs;
    }

    public synchronized Optional<ClearReason> lastClearReason() {
        return Optional.ofNullable(lastClearReason);
    }

    /** Falls back to the legacy life chip whenever this state is not active. */
    public synchronized boolean shouldShowLegacyChip(long nowMonoMs) {
        return !isActive(nowMonoMs);
    }

    // ---------- internals ----------

    private void clearActiveData() {
        mains = List.of();
        cooldowns.clear();
        pinnedQuest = null;
        floats.clear();
    }

    /**
     * Shared cooldown bound enforcement for the snapshot and delta paths: drops keys outside
     * {@code jobId 0..6 / slot 1..2}, then evicts eldest entries (insertion order) until at most
     * {@link #MAX_COOLDOWNS} remain.
     */
    private void enforceCooldownBounds() {
        cooldowns
                .keySet()
                .removeIf(
                        k ->
                                k.jobId() < MIN_JOB_ID
                                        || k.jobId() > MAX_JOB_ID
                                        || k.slot() < 1
                                        || k.slot() > 2);
        while (cooldowns.size() > MAX_COOLDOWNS) {
            cooldowns.remove(cooldowns.keySet().iterator().next());
        }
    }

    private static List<MainJobView> sanitizeMains(List<MainJobView> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<MainJobView> out = new ArrayList<>(MAX_MAINS);
        for (MainJobView m : raw) {
            if (m != null) {
                out.add(m);
            }
            if (out.size() >= MAX_MAINS) {
                break;
            }
        }
        return List.copyOf(out);
    }

    private void appendFloatsInternal(List<FloatView> toAppend, long nowMonoMs) {
        if (toAppend == null || toAppend.isEmpty()) {
            return;
        }
        for (FloatView f : toAppend) {
            if (f == null) {
                continue;
            }
            floats.add(f.receivedMonoMs() >= 0L ? f : f.receivedAt(nowMonoMs));
            while (floats.size() > MAX_FLOATS) {
                floats.remove(0);
            }
        }
    }

    private void pruneExpiredFloats(long nowMonoMs) {
        floats.removeIf(f -> f.isExpiredAt(nowMonoMs, floatTtlMs));
    }

    private static CooldownView restamp(CooldownView cd, long nowMonoMs) {
        return new CooldownView(cd.jobId(), cd.slot(), cd.remainingMs(), cd.totalMs(), nowMonoMs);
    }
}
