package dev.fugu.raid;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java monotonic-clock state machine managing run lifecycle
 * ({@code IDLE -> STARTING -> ACTIVE -> FINISHING -> ENDED -> IDLE}),
 * one-shot per-participant settlement ({@code ACTIVE -> SETTLING -> terminal}),
 * and P4 starter queueing.
 */
public final class RaidRunSession {
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    public record FinishingSnapshot(
            String runId,
            long seed,
            RaidRunState previousState,
            List<UUID> activeParticipants,
            List<UUID> pendingStarters) {}

    public record ActiveRunSnapshot(
            RaidRunState state,
            String runId,
            RaidTier tier,
            int participantCount,
            long remainingSeconds,
            long startedAtEpochMs) {}

    private RaidRunState state = RaidRunState.IDLE;
    private String runId;
    private long seed;
    private long generationId;
    private RaidTier tier;
    private long startNanos;
    private long deadlineNanos;
    private int durationSeconds;
    private long startedAtEpochMs;
    private final Map<UUID, RaidParticipantState> participantStates = new LinkedHashMap<>();
    private final Set<UUID> pendingStarters = new LinkedHashSet<>();

    public synchronized RaidRunState state() {
        return state;
    }

    public synchronized boolean isActive() {
        return state == RaidRunState.ACTIVE;
    }

    public synchronized boolean isStarting() {
        return state == RaidRunState.STARTING;
    }

    public synchronized boolean isBusy() {
        return state == RaidRunState.STARTING
                || state == RaidRunState.ACTIVE
                || state == RaidRunState.FINISHING;
    }

    public synchronized String runId() {
        return runId;
    }

    public synchronized long seed() {
        return seed;
    }

    public synchronized long generationId() {
        return generationId;
    }

    public synchronized long startNanos() {
        return startNanos;
    }

    public synchronized long deadlineNanos() {
        return deadlineNanos;
    }

    public synchronized int durationSeconds() {
        return durationSeconds;
    }

    public synchronized RaidTier tier() {
        return tier;
    }

    public synchronized long startedAtEpochMs() {
        return startedAtEpochMs;
    }

    public synchronized ActiveRunSnapshot activeRunSnapshot(long nowNanos) {
        return new ActiveRunSnapshot(
                state,
                runId,
                tier,
                participantCount(),
                remainingSeconds(nowNanos),
                startedAtEpochMs);
    }

    public synchronized boolean beginStarting(String runId, long seed, long generationId) {
        return beginStarting(runId, seed, generationId, null);
    }

    public synchronized boolean beginStarting(
            String runId, long seed, long generationId, RaidTier tier) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        if (state != RaidRunState.IDLE) {
            return false;
        }
        this.state = RaidRunState.STARTING;
        this.runId = runId;
        this.seed = seed;
        this.generationId = generationId;
        this.tier = tier;
        this.startNanos = 0L;
        this.deadlineNanos = 0L;
        this.durationSeconds = 0;
        this.startedAtEpochMs = 0L;
        this.participantStates.clear();
        this.pendingStarters.clear();
        return true;
    }

    public synchronized void updateStartingGeneration(long seed, long generationId) {
        if (state == RaidRunState.STARTING) {
            this.seed = seed;
            this.generationId = generationId;
        }
    }

    public synchronized boolean enqueuePendingStarter(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        if (state != RaidRunState.STARTING) {
            return false;
        }
        return pendingStarters.add(uuid);
    }

    public synchronized boolean isPendingStarter(UUID uuid) {
        return uuid != null && state == RaidRunState.STARTING && pendingStarters.contains(uuid);
    }

    public synchronized boolean removePendingStarter(UUID uuid) {
        return uuid != null && pendingStarters.remove(uuid);
    }

    /** Snapshot of pending starters without draining (B-230 L6 STARTING-leave checks). */
    public synchronized List<UUID> pendingStartersSnapshot() {
        return List.copyOf(pendingStarters);
    }

    public synchronized List<UUID> drainPendingStarters() {
        if (pendingStarters.isEmpty()) {
            return List.of();
        }
        List<UUID> snapshot = List.copyOf(pendingStarters);
        pendingStarters.clear();
        return snapshot;
    }

    public synchronized boolean activate(int durationSeconds) {
        return activate(System.nanoTime(), durationSeconds);
    }

    public synchronized boolean activate(long nowNanos, int durationSeconds) {
        if (state != RaidRunState.STARTING) {
            return false;
        }
        if (durationSeconds < 1) {
            throw new IllegalArgumentException("durationSeconds must be >= 1");
        }
        this.state = RaidRunState.ACTIVE;
        this.startNanos = nowNanos;
        this.durationSeconds = durationSeconds;
        this.deadlineNanos = nowNanos + durationSeconds * NANOS_PER_SECOND;
        this.startedAtEpochMs = Math.max(0L, System.currentTimeMillis());
        return true;
    }

    /**
     * Registers a participant once per runId. Rejects any UUID already seen in this run
     * regardless of state (ACTIVE, SETTLING, or any terminal state).
     */
    public synchronized boolean addParticipant(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        if (state != RaidRunState.ACTIVE) {
            return false;
        }
        if (participantStates.containsKey(uuid)) {
            return false;
        }
        participantStates.put(uuid, RaidParticipantState.ACTIVE);
        return true;
    }

    public synchronized boolean hasParticipated(UUID uuid) {
        return uuid != null && participantStates.containsKey(uuid);
    }

    public synchronized RaidParticipantState participantState(UUID uuid) {
        return uuid == null ? null : participantStates.get(uuid);
    }

    public synchronized boolean rollbackSettlingToActive(UUID uuid) {
        return rollbackSettlingToActive(uuid, this.runId);
    }

    public synchronized boolean rollbackSettlingToActive(UUID uuid, String expectedRunId) {
        if (uuid == null
                || expectedRunId == null
                || !expectedRunId.equals(this.runId)
                || state != RaidRunState.ACTIVE) {
            return false;
        }
        if (participantStates.get(uuid) != RaidParticipantState.SETTLING) {
            return false;
        }
        participantStates.put(uuid, RaidParticipantState.ACTIVE);
        return true;
    }

    public synchronized boolean isParticipant(UUID uuid) {
        return uuid != null
                && state == RaidRunState.ACTIVE
                && participantStates.get(uuid) == RaidParticipantState.ACTIVE;
    }

    public synchronized List<UUID> activeParticipants() {
        if (state != RaidRunState.ACTIVE && state != RaidRunState.FINISHING) {
            return List.of();
        }
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, RaidParticipantState> entry : participantStates.entrySet()) {
            if (entry.getValue() == RaidParticipantState.ACTIVE) {
                out.add(entry.getKey());
            }
        }
        return List.copyOf(out);
    }

    /**
     * Participants currently in SETTLING (B-230 patrol R2: timeout/shutdown retries re-drive
     * exactly these instead of treating them as already settled).
     */
    public synchronized List<UUID> settlingParticipants() {
        if (state != RaidRunState.ACTIVE && state != RaidRunState.FINISHING) {
            return List.of();
        }
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, RaidParticipantState> entry : participantStates.entrySet()) {
            if (entry.getValue() == RaidParticipantState.SETTLING) {
                out.add(entry.getKey());
            }
        }
        return List.copyOf(out);
    }

    public synchronized int participantCount() {
        if (state != RaidRunState.ACTIVE) {
            return 0;
        }
        int count = 0;
        for (RaidParticipantState st : participantStates.values()) {
            if (st == RaidParticipantState.ACTIVE) {
                count++;
            }
        }
        return count;
    }

    public synchronized boolean tryBeginSettlement(UUID uuid) {
        return tryBeginSettlement(uuid, this.runId);
    }

    /** Atomically transitions ACTIVE -> SETTLING once per participant per runId. */
    public synchronized boolean tryBeginSettlement(UUID uuid, String expectedRunId) {
        if (uuid == null
                || expectedRunId == null
                || !expectedRunId.equals(this.runId)
                || (state != RaidRunState.ACTIVE && state != RaidRunState.FINISHING)) {
            return false;
        }
        if (participantStates.get(uuid) != RaidParticipantState.ACTIVE) {
            return false;
        }
        participantStates.put(uuid, RaidParticipantState.SETTLING);
        return true;
    }

    public synchronized void completeSettlement(
            UUID uuid, String expectedRunId, RaidParticipantState terminalState) {
        Objects.requireNonNull(terminalState, "terminalState");
        if (terminalState == RaidParticipantState.ACTIVE
                || terminalState == RaidParticipantState.SETTLING) {
            throw new IllegalArgumentException("terminalState must be terminal: " + terminalState);
        }
        if (uuid != null
                && expectedRunId != null
                && expectedRunId.equals(this.runId)
                && participantStates.get(uuid) == RaidParticipantState.SETTLING) {
            participantStates.put(uuid, terminalState);
        }
    }

    public synchronized FinishingSnapshot tryBeginFinishing() {
        if (state != RaidRunState.STARTING && state != RaidRunState.ACTIVE) {
            return null;
        }
        RaidRunState prev = state;
        List<UUID> active = activeParticipants();
        state = RaidRunState.FINISHING;
        return new FinishingSnapshot(runId, seed, prev, active, drainPendingStarters());
    }

    public synchronized void markEnded() {
        if (state == RaidRunState.FINISHING) {
            state = RaidRunState.ENDED;
        }
    }

    public synchronized void finishToIdle() {
        if (state == RaidRunState.FINISHING) {
            state = RaidRunState.ENDED;
        }
        state = RaidRunState.IDLE;
        runId = null;
        seed = 0L;
        generationId = 0L;
        tier = null;
        startNanos = 0L;
        deadlineNanos = 0L;
        durationSeconds = 0;
        startedAtEpochMs = 0L;
        participantStates.clear();
        pendingStarters.clear();
    }

    public synchronized long remainingSeconds() {
        return remainingSeconds(System.nanoTime());
    }

    public synchronized long remainingSeconds(long nowNanos) {
        if (state != RaidRunState.ACTIVE) {
            return 0L;
        }
        long remainingNanos = deadlineNanos - nowNanos;
        if (remainingNanos <= 0L) {
            return 0L;
        }
        return (remainingNanos + NANOS_PER_SECOND - 1L) / NANOS_PER_SECOND;
    }

    public synchronized boolean isExpired(long nowNanos) {
        return state == RaidRunState.ACTIVE && nowNanos >= deadlineNanos;
    }
}
