package dev.fugu.companion.client.forge;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Client-side state holder for Enchant Forge UI snapshots and nearby 3D anvil-hammering actors. */
public final class ForgeClientState {
    private static final ForgeClientState INSTANCE = new ForgeClientState();
    private static final long MOTION_MAX_LIFETIME_MS = 7_500L;
    private static final long FINISH_LINGER_MS = 900L;

    public record ActiveActorMotion(
            UUID actorId,
            int anvilX,
            int anvilY,
            int anvilZ,
            int durationMs,
            int[] strikeTimesMs,
            String outcome,
            long startedAtMs,
            long expiresAtMs) {
        public int[] strikeTimesCopy() {
            return strikeTimesMs == null ? new int[0] : strikeTimesMs.clone();
        }
    }

    private volatile ForgeSnapshot latest;
    private volatile long sequenceStartedAtMs;
    private volatile long lastSequenceAttemptId = -1L;
    private final Map<UUID, ActiveActorMotion> activeMotions = new ConcurrentHashMap<>();

    private ForgeClientState() {}

    public static ForgeClientState get() {
        return INSTANCE;
    }

    public ForgeSnapshot latest() {
        return latest;
    }

    public long sequenceStartedAtMs() {
        return sequenceStartedAtMs;
    }

    public void applySnapshot(ForgeSnapshot snapshot, long nowMs) {
        this.latest = snapshot;
        if (snapshot == null || snapshot.sequence() == null) {
            this.lastSequenceAttemptId = -1L;
            this.sequenceStartedAtMs = 0L;
            return;
        }
        long attemptId = snapshot.sequence().attemptId();
        if (attemptId != this.lastSequenceAttemptId) {
            this.lastSequenceAttemptId = attemptId;
            this.sequenceStartedAtMs = nowMs;
        }
    }

    public void applyMotionPacket(ForgeWorldMotionPacket packet, long nowMs) {
        if (packet == null) {
            return;
        }
        switch (packet.op()) {
            case START -> {
                int dur = Math.max(1000, Math.min(7000, packet.durationMs()));
                long expires = nowMs + Math.min(MOTION_MAX_LIFETIME_MS, dur + FINISH_LINGER_MS);
                activeMotions.put(
                        packet.actorId(),
                        new ActiveActorMotion(
                                packet.actorId(),
                                packet.anvilX(),
                                packet.anvilY(),
                                packet.anvilZ(),
                                dur,
                                packet.strikeTimesCopy(),
                                packet.outcome(),
                                nowMs,
                                expires));
            }
            case FINISH -> {
                ActiveActorMotion prev = activeMotions.get(packet.actorId());
                if (prev != null) {
                    activeMotions.put(
                            packet.actorId(),
                            new ActiveActorMotion(
                                    prev.actorId(),
                                    prev.anvilX(),
                                    prev.anvilY(),
                                    prev.anvilZ(),
                                    prev.durationMs(),
                                    prev.strikeTimesCopy(),
                                    packet.outcome(),
                                    prev.startedAtMs(),
                                    nowMs + FINISH_LINGER_MS));
                }
            }
            case STOP -> activeMotions.remove(packet.actorId());
        }
        pruneExpired(nowMs);
    }

    public Optional<ActiveActorMotion> motionForActor(UUID actorId, long nowMs) {
        if (actorId == null) {
            return Optional.empty();
        }
        ActiveActorMotion m = activeMotions.get(actorId);
        if (m == null) {
            return Optional.empty();
        }
        if (nowMs > m.expiresAtMs()) {
            activeMotions.remove(actorId, m);
            return Optional.empty();
        }
        return Optional.of(m);
    }

    public void pruneExpired(long nowMs) {
        Iterator<Map.Entry<UUID, ActiveActorMotion>> it = activeMotions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, ActiveActorMotion> e = it.next();
            if (nowMs > e.getValue().expiresAtMs()) {
                it.remove();
            }
        }
    }

    public int activeMotionCount(long nowMs) {
        pruneExpired(nowMs);
        return activeMotions.size();
    }

    public void clear() {
        this.latest = null;
        this.lastSequenceAttemptId = -1L;
        this.sequenceStartedAtMs = 0L;
        this.activeMotions.clear();
    }
}
