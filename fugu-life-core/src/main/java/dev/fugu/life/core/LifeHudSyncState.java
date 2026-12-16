package dev.fugu.life.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * FLH1 HUD receiver (spec 3.6.3 item 3): unknown-world closure, single monotone
 * watermarkSeq, and the non-retractable requiredSnapshotMinSeq raised by gaps.
 */
public final class LifeHudSyncState {
    public enum HudSyncState {
        AWAITING_SNAPSHOT,
        SYNCED,
        RESYNC_REQUIRED
    }

    public record CooldownKey(int jobId, int slot) {
        public static CooldownKey of(LifeWireCodec.CooldownEntry entry) {
            return new CooldownKey(entry.jobId(), entry.slot());
        }
    }

    private long currentSessionGen = 0L;
    private long currentWorldTransitionGen = 0L;
    private UUID activeWorldId = null;
    private long watermarkSeq = 0L;
    private long requiredSnapshotMinSeq = 0L;
    private boolean activeSnapshotPresent = false;
    private HudSyncState syncState = HudSyncState.AWAITING_SNAPSHOT;

    private List<LifeWireCodec.MainJobEntry> mains = List.of();
    private final Map<CooldownKey, LifeWireCodec.CooldownEntry> cooldowns = new LinkedHashMap<>();
    private LifeWireCodec.PinnedQuest pinnedQuest = null;
    private final List<LifeWireCodec.FloatEntry> floats = new ArrayList<>();

    public void onWorldChanged(long targetSessionGen, UUID newWorldId, long newWorldTransitionGen) {
        if (targetSessionGen < currentSessionGen) {
            return;
        }
        if (targetSessionGen > currentSessionGen) {
            currentSessionGen = targetSessionGen;
            currentWorldTransitionGen = newWorldTransitionGen;
            activeWorldId = newWorldId;
            watermarkSeq = 0L;
            requiredSnapshotMinSeq = 0L;
            activeSnapshotPresent = false;
            syncState = HudSyncState.AWAITING_SNAPSHOT;
            clearActiveData();
            return;
        }
        boolean accepted = newWorldTransitionGen > currentWorldTransitionGen
                || (newWorldTransitionGen == currentWorldTransitionGen && activeWorldId == null);
        if (!accepted) {
            return;
        }
        currentWorldTransitionGen = newWorldTransitionGen;
        activeWorldId = newWorldId;
        activeSnapshotPresent = false;
        clearActiveData();
        syncState = requiredSnapshotMinSeq > 0L ? HudSyncState.RESYNC_REQUIRED : HudSyncState.AWAITING_SNAPSHOT;
    }

    public boolean onHudSnapshot(LifeWireCodec.HudSnapshot message) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            // New session: lower bound only, display stays closed.
            watermarkSeq = 0L;
            requiredSnapshotMinSeq = message.seq();
            activeSnapshotPresent = false;
            syncState = HudSyncState.RESYNC_REQUIRED;
            return false;
        }
        // Same session (a leading new-world frame has activeWorldId == null here).
        if (activeWorldId == null) {
            if (message.seq() > watermarkSeq) {
                requiredSnapshotMinSeq = Math.max(requiredSnapshotMinSeq, message.seq());
                syncState = HudSyncState.RESYNC_REQUIRED;
            }
            activeSnapshotPresent = false;
            return false;
        }
        if (message.seq() > watermarkSeq && message.seq() >= requiredSnapshotMinSeq) {
            mains = List.copyOf(message.mains());
            cooldowns.clear();
            for (LifeWireCodec.CooldownEntry cd : message.cooldowns()) {
                cooldowns.put(CooldownKey.of(cd), cd);
            }
            pinnedQuest = message.hasPinnedQuest() ? message.pinnedQuest() : null;
            floats.clear();
            floats.addAll(message.floats());
            watermarkSeq = message.seq();
            requiredSnapshotMinSeq = message.seq();
            activeSnapshotPresent = true;
            syncState = HudSyncState.SYNCED;
            return true;
        }
        return false;
    }

    public boolean onHudDelta(LifeWireCodec.HudDelta message) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            watermarkSeq = 0L;
            requiredSnapshotMinSeq = message.seq();
            activeSnapshotPresent = false;
            syncState = HudSyncState.RESYNC_REQUIRED;
            return false;
        }
        if (message.seq() <= watermarkSeq) {
            return false;
        }
        boolean applicable = activeWorldId != null
                && syncState == HudSyncState.SYNCED
                && activeSnapshotPresent
                && message.baseSeq() == watermarkSeq
                && message.seq() == watermarkSeq + 1L;
        if (!applicable) {
            requiredSnapshotMinSeq = Math.max(requiredSnapshotMinSeq, message.seq());
            activeSnapshotPresent = false;
            clearActiveData();
            syncState = HudSyncState.RESYNC_REQUIRED;
            return false;
        }
        if ((message.deltaMask() & 0x01) != 0) {
            mains = List.copyOf(message.mains());
        }
        if ((message.deltaMask() & 0x02) != 0) {
            for (LifeWireCodec.CooldownEntry cd : message.cooldownOps()) {
                CooldownKey key = CooldownKey.of(cd);
                if (cd.remainingMs() == 0 && cd.totalMs() == 0) {
                    cooldowns.remove(key);
                } else {
                    cooldowns.put(key, cd);
                }
            }
        }
        if ((message.deltaMask() & 0x04) != 0) {
            pinnedQuest = Boolean.TRUE.equals(message.hasPinnedQuest()) ? message.pinnedQuest() : null;
        }
        if ((message.deltaMask() & 0x08) != 0) {
            floats.addAll(message.floats());
            while (floats.size() > 8) {
                floats.remove(0);
            }
        }
        watermarkSeq = message.seq();
        requiredSnapshotMinSeq = Math.max(requiredSnapshotMinSeq, message.seq());
        return true;
    }

    public boolean onHudClear(LifeWireCodec.HudClear message) {
        Objects.requireNonNull(message, "message");
        int gate = generationGate(message.sessionGen(), message.worldTransitionGen());
        if (gate < 0) {
            return false;
        }
        if (gate == 1) {
            watermarkSeq = message.seq();
            requiredSnapshotMinSeq = message.seq();
            activeSnapshotPresent = false;
            clearActiveData();
            syncState = HudSyncState.AWAITING_SNAPSHOT;
            return false;
        }
        if (message.seq() > watermarkSeq && message.seq() >= requiredSnapshotMinSeq) {
            watermarkSeq = message.seq();
            requiredSnapshotMinSeq = message.seq();
            activeSnapshotPresent = false;
            clearActiveData();
            syncState = HudSyncState.AWAITING_SNAPSHOT;
            return true;
        }
        return false;
    }

    /**
     * Common generation gate. Returns -1 dropped, 0 same session, 1 new session
     * (state already reset to session/world with activeWorldId forced null).
     * A same-session leading new-world frame advances the world generation and
     * closes the display, then falls through to same-session handling.
     */
    private int generationGate(long sessionGen, long worldTransitionGen) {
        if (sessionGen < currentSessionGen) {
            return -1;
        }
        if (sessionGen > currentSessionGen) {
            currentSessionGen = sessionGen;
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            activeSnapshotPresent = false;
            clearActiveData();
            return 1;
        }
        if (worldTransitionGen < currentWorldTransitionGen) {
            return -1;
        }
        if (worldTransitionGen > currentWorldTransitionGen) {
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            activeSnapshotPresent = false;
            clearActiveData();
        }
        return 0;
    }

    private void clearActiveData() {
        mains = List.of();
        cooldowns.clear();
        pinnedQuest = null;
        floats.clear();
    }

    public boolean isHudOpen() {
        return currentSessionGen > 0L && activeWorldId != null
                && syncState == HudSyncState.SYNCED && activeSnapshotPresent;
    }

    public long currentSessionGen() { return currentSessionGen; }
    public long currentWorldTransitionGen() { return currentWorldTransitionGen; }
    public UUID activeWorldId() { return activeWorldId; }
    public long watermarkSeq() { return watermarkSeq; }
    public long requiredSnapshotMinSeq() { return requiredSnapshotMinSeq; }
    public boolean activeSnapshotPresent() { return activeSnapshotPresent; }
    public HudSyncState syncState() { return syncState; }
    public List<LifeWireCodec.MainJobEntry> mains() { return mains; }
    public Map<CooldownKey, LifeWireCodec.CooldownEntry> cooldowns() { return Map.copyOf(cooldowns); }
    public LifeWireCodec.PinnedQuest pinnedQuest() { return pinnedQuest; }
    public List<LifeWireCodec.FloatEntry> floats() { return List.copyOf(floats); }
}
