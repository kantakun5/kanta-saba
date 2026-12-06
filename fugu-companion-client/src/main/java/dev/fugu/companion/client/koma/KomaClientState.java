package dev.fugu.companion.client.koma;

import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;

/**
 * Thread-safe singleton client state for Koma Battle UI, with smooth 60fps battle clock
 * anchoring so redundant S2C snapshots never cause playback stutter.
 */
public final class KomaClientState {
    private static final KomaClientState INSTANCE = new KomaClientState();
    private static final long DRIFT_DEADBAND_NANOS = 250_000_000L;
    private static final long MAX_SYNC_NUDGE_NANOS = 120_000_000L;

    private record BattleKey(String encounterId, String contestedEntryId, long battleSeed) {}

    private final Object lock = new Object();
    private KomaSnapshot snapshot = KomaSnapshot.EMPTY;
    private long receivedAtNanos;
    private BattleKey activeBattleKey;
    private long battleAnchorNanos;

    private KomaClientState() {}

    public static KomaClientState get() {
        return INSTANCE;
    }

    public KomaSnapshot snapshot() {
        synchronized (lock) {
            return snapshot;
        }
    }

    public long receivedAtNanos() {
        synchronized (lock) {
            return receivedAtNanos;
        }
    }

    public KomaSnapshot onSnapshotBytes(byte[] raw) {
        return onSnapshotBytes(raw, System.nanoTime());
    }

    public KomaSnapshot onSnapshotBytes(byte[] raw, long nowNanos) {
        KomaSnapshot decoded = KomaProtocolCodec.decodeSnapshotS2C(raw);
        applySnapshot(decoded, nowNanos);
        return decoded;
    }

    public void setSnapshotForTest(KomaSnapshot snap) {
        setSnapshotForTest(snap, System.nanoTime());
    }

    public void setSnapshotForTest(KomaSnapshot snap, long nowNanos) {
        applySnapshot(snap == null ? KomaSnapshot.EMPTY : snap, nowNanos);
    }

    public float currentBattleElapsedSec() {
        return currentBattleElapsedSec(System.nanoTime());
    }

    public float currentBattleElapsedSec(long nowNanos) {
        synchronized (lock) {
            if (activeBattleKey == null || !snapshot.open() || !snapshot.hasActiveBattle()) {
                return 0.0f;
            }
            long elapsedNanos = Math.max(0L, nowNanos - battleAnchorNanos);
            return (float) (elapsedNanos / 1_000_000_000.0);
        }
    }

    public void reset() {
        synchronized (lock) {
            snapshot = KomaSnapshot.EMPTY;
            receivedAtNanos = 0L;
            activeBattleKey = null;
            battleAnchorNanos = 0L;
        }
    }

    private void applySnapshot(KomaSnapshot decoded, long nowNanos) {
        synchronized (lock) {
            if (!decoded.open()
                    && this.snapshot.open()
                    && !decoded.encounterId().isEmpty()
                    && !decoded.encounterId().equals(this.snapshot.encounterId())) {
                return;
            }
            this.snapshot = decoded;
            this.receivedAtNanos = nowNanos;
            if (!decoded.open() || !decoded.hasActiveBattle()) {
                this.activeBattleKey = null;
                this.battleAnchorNanos = 0L;
                return;
            }
            BattleView bv = decoded.activeBattle();
            BattleKey key = new BattleKey(decoded.encounterId(), bv.contestedEntryId(), bv.battleSeed());
            long clampedElapsedMs = Math.max(0L, bv.elapsedMs());
            long serverAnchorNanos = nowNanos - clampedElapsedMs * 1_000_000L;
            if (!key.equals(this.activeBattleKey)) {
                this.activeBattleKey = key;
                this.battleAnchorNanos = serverAnchorNanos;
                return;
            }
            long anchorDelta = serverAnchorNanos - this.battleAnchorNanos;
            if (Math.abs(anchorDelta) > DRIFT_DEADBAND_NANOS) {
                long nudge = Math.max(-MAX_SYNC_NUDGE_NANOS, Math.min(MAX_SYNC_NUDGE_NANOS, anchorDelta / 2L));
                this.battleAnchorNanos += nudge;
            }
        }
    }
}
