package dev.fugu.life.core;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * FLV1 VFX receiver (spec 3.6.3 item 4): one shared monotone vfxSeq space,
 * per-kind watermarks, unknown-world closure, TTL expiry without watermark reset.
 */
public final class LifeVfxSyncState {
    private long currentSessionGen = 0L;
    private long currentWorldTransitionGen = 0L;
    private UUID activeWorldId = null;
    private long sonarWatermarkSeq = 0L;
    private long wandWatermarkSeq = 0L;

    private List<LifeWireCodec.SonarPoint> sonarPoints = List.of();
    private boolean sonarActive = false;
    private long sonarReceivedMonoMs = -1L;
    private int sonarTtlMs = 0;

    private List<LifeWireCodec.WandCell> wandCells = List.of();
    private boolean wandActive = false;
    private long wandReceivedMonoMs = -1L;
    private int wandTtlMs = 0;

    public void onWorldChanged(long targetSessionGen, UUID newWorldId, long newWorldTransitionGen) {
        if (targetSessionGen < currentSessionGen) {
            return;
        }
        if (targetSessionGen > currentSessionGen) {
            currentSessionGen = targetSessionGen;
            currentWorldTransitionGen = newWorldTransitionGen;
            activeWorldId = newWorldId;
            sonarWatermarkSeq = 0L;
            wandWatermarkSeq = 0L;
            clearSonar();
            clearWand();
            return;
        }
        boolean accepted = newWorldTransitionGen > currentWorldTransitionGen
                || (newWorldTransitionGen == currentWorldTransitionGen && activeWorldId == null);
        if (!accepted) {
            return;
        }
        currentWorldTransitionGen = newWorldTransitionGen;
        activeWorldId = newWorldId;
        clearSonar();
        clearWand();
    }

    public boolean onSonarPoints(LifeWireCodec.SonarPoints message, long nowMonoMs) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            sonarWatermarkSeq = message.vfxSeq();
            return false;
        }
        if (message.vfxSeq() <= sonarWatermarkSeq) {
            return false;
        }
        sonarWatermarkSeq = message.vfxSeq();
        if (activeWorldId == null || !message.worldId().equals(activeWorldId)) {
            clearSonar();
            return false;
        }
        if (message.points().isEmpty()) {
            // Explicit clear (spec 3.6.3 item 4): erase drawing; watermark already updated above.
            clearSonar();
            return true;
        }
        sonarPoints = List.copyOf(message.points());
        sonarActive = true;
        sonarReceivedMonoMs = nowMonoMs;
        sonarTtlMs = message.ttlMs();
        return true;
    }

    public boolean onWandGhost(LifeWireCodec.WandGhost message, long nowMonoMs) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            wandWatermarkSeq = message.vfxSeq();
            return false;
        }
        if (message.vfxSeq() <= wandWatermarkSeq) {
            return false;
        }
        wandWatermarkSeq = message.vfxSeq();
        if (activeWorldId == null || !message.worldId().equals(activeWorldId)) {
            clearWand();
            return false;
        }
        if (message.cells().isEmpty()) {
            // Explicit clear (spec 3.6.3 item 4): erase drawing; watermark already updated above.
            clearWand();
            return true;
        }
        wandCells = List.copyOf(message.cells());
        wandActive = true;
        wandReceivedMonoMs = nowMonoMs;
        wandTtlMs = message.ttlMs();
        return true;
    }

    /** VFX_CLEAR carries no worldId and is always evaluated (per-kind independently). */
    public boolean onVfxClear(LifeWireCodec.VfxClear message, long nowMonoMs) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            if (message.vfxClearKind() == 0) {
                sonarWatermarkSeq = message.vfxSeq();
                wandWatermarkSeq = message.vfxSeq();
            } else if (message.vfxClearKind() == 1) {
                sonarWatermarkSeq = message.vfxSeq();
            } else {
                wandWatermarkSeq = message.vfxSeq();
            }
            clearSonar();
            clearWand();
            return false;
        }
        boolean applied = false;
        if (message.vfxClearKind() == 0) {
            if (message.vfxSeq() > sonarWatermarkSeq) {
                sonarWatermarkSeq = message.vfxSeq();
                clearSonar();
                applied = true;
            }
            if (message.vfxSeq() > wandWatermarkSeq) {
                wandWatermarkSeq = message.vfxSeq();
                clearWand();
                applied = true;
            }
        } else if (message.vfxClearKind() == 1) {
            if (message.vfxSeq() > sonarWatermarkSeq) {
                sonarWatermarkSeq = message.vfxSeq();
                clearSonar();
                applied = true;
            }
        } else {
            if (message.vfxSeq() > wandWatermarkSeq) {
                wandWatermarkSeq = message.vfxSeq();
                clearWand();
                applied = true;
            }
        }
        return applied;
    }

    public boolean onVfxClear(LifeWireCodec.VfxClear message) {
        return onVfxClear(message, 0L);
    }

    /** Expires TTL'd data at {@code nowMonoMs >= received + ttl}; watermarks never reset. */
    public boolean checkTimeout(long nowMonoMs) {
        boolean expired = false;
        if (sonarActive && sonarReceivedMonoMs >= 0L && nowMonoMs >= sonarReceivedMonoMs + (long) sonarTtlMs) {
            clearSonar();
            expired = true;
        }
        if (wandActive && wandReceivedMonoMs >= 0L && nowMonoMs >= wandReceivedMonoMs + (long) wandTtlMs) {
            clearWand();
            expired = true;
        }
        return expired;
    }

    private int generationGate(long sessionGen, long worldTransitionGen) {
        if (sessionGen < currentSessionGen) {
            return -1;
        }
        if (sessionGen > currentSessionGen) {
            currentSessionGen = sessionGen;
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            sonarWatermarkSeq = 0L;
            wandWatermarkSeq = 0L;
            clearSonar();
            clearWand();
            return 1;
        }
        if (worldTransitionGen < currentWorldTransitionGen) {
            return -1;
        }
        if (worldTransitionGen > currentWorldTransitionGen) {
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            clearSonar();
            clearWand();
        }
        return 0;
    }

    private void clearSonar() {
        sonarPoints = List.of();
        sonarActive = false;
        sonarReceivedMonoMs = -1L;
        sonarTtlMs = 0;
    }

    private void clearWand() {
        wandCells = List.of();
        wandActive = false;
        wandReceivedMonoMs = -1L;
        wandTtlMs = 0;
    }

    public boolean isSonarVisible(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return currentSessionGen > 0L && activeWorldId != null && sonarActive;
    }

    public boolean isWandVisible(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return currentSessionGen > 0L && activeWorldId != null && wandActive;
    }

    public long currentSessionGen() { return currentSessionGen; }
    public long currentWorldTransitionGen() { return currentWorldTransitionGen; }
    public UUID activeWorldId() { return activeWorldId; }
    public long sonarWatermarkSeq() { return sonarWatermarkSeq; }
    public long wandWatermarkSeq() { return wandWatermarkSeq; }
    public List<LifeWireCodec.SonarPoint> sonarPoints() { return sonarPoints; }
    public List<LifeWireCodec.WandCell> wandCells() { return wandCells; }
    public boolean sonarActive() { return sonarActive; }
    public boolean wandActive() { return wandActive; }
}
