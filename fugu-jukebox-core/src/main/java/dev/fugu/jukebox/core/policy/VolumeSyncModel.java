package dev.fugu.jukebox.core.policy;

import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;

import java.util.Optional;

/**
 * Pure state machine managing bidirectional 2-channel jukebox volume synchronization
 * (HELLO gate, 75ms coalescing, revision/epoch ordering, echo suppression, and unified final gain) (JB-10).
 */
public final class VolumeSyncModel {
    public static final long DEFAULT_COALESCE_WINDOW_MS = 75L;

    public record PendingUpdate(long seq, double ownVolume, double othersVolume) {
    }

    private final long coalesceWindowMs;
    private long connectionEpoch;
    private long serverRevision;
    private long pendingSeq;
    private long inFlightSeq;
    private boolean awaitingHello;
    private double ownVolume;
    private double othersVolume;
    private boolean dirty;
    private long lastSendMs;

    public VolumeSyncModel() {
        this(DEFAULT_COALESCE_WINDOW_MS);
    }

    public VolumeSyncModel(long coalesceWindowMs) {
        if (coalesceWindowMs < 0L) {
            throw new IllegalArgumentException("coalesceWindowMs must be >= 0");
        }
        this.coalesceWindowMs = coalesceWindowMs;
        this.connectionEpoch = 0L;
        this.serverRevision = 0L;
        this.pendingSeq = 0L;
        this.inFlightSeq = 0L;
        this.awaitingHello = true;
        this.ownVolume = PlayerJukeboxSettings.DEFAULT_OWN_VOLUME;
        this.othersVolume = PlayerJukeboxSettings.DEFAULT_OTHERS_VOLUME;
        this.dirty = false;
        this.lastSendMs = Long.MIN_VALUE;
    }

    public synchronized void onHelloAck(long epoch, long serverRevision, double own, double others) {
        if (epoch < this.connectionEpoch) {
            return;
        }
        this.connectionEpoch = epoch;
        this.serverRevision = Math.max(0L, serverRevision);
        this.ownVolume = clamp01(own);
        this.othersVolume = clamp01(others);
        this.awaitingHello = false;
        this.dirty = false;
        this.inFlightSeq = 0L;
        this.lastSendMs = Long.MIN_VALUE;
    }

    /**
     * Resets session transport state on disconnect so pre-HELLO UI callbacks cannot send stale edits.
     */
    public synchronized void onDisconnect() {
        this.awaitingHello = true;
        this.dirty = false;
        this.inFlightSeq = 0L;
        this.lastSendMs = Long.MIN_VALUE;
    }

    /**
     * Applies a local volume change immediately and coalesces outgoing network sends over the 75ms window.
     */
    public synchronized Optional<PendingUpdate> onLocalChange(double own, double others, long nowMs) {
        double clampedOwn = clamp01(own);
        double clampedOthers = clamp01(others);
        this.ownVolume = clampedOwn;
        this.othersVolume = clampedOthers;
        if (this.awaitingHello) {
            return Optional.empty();
        }
        this.dirty = true;
        if (this.lastSendMs == Long.MIN_VALUE || (nowMs - this.lastSendMs) >= this.coalesceWindowMs) {
            return Optional.of(emitPending(nowMs));
        }
        return Optional.empty();
    }

    /**
     * Flushes any coalesced local edit once the coalesce window has elapsed.
     */
    public synchronized Optional<PendingUpdate> flush(long nowMs) {
        if (this.awaitingHello || !this.dirty) {
            return Optional.empty();
        }
        if (this.lastSendMs == Long.MIN_VALUE || (nowMs - this.lastSendMs) >= this.coalesceWindowMs) {
            return Optional.of(emitPending(nowMs));
        }
        return Optional.empty();
    }

    /**
     * Forces immediate flush of any coalesced local edit (e.g. when closing the settings screen).
     */
    public synchronized Optional<PendingUpdate> forceFlush(long nowMs) {
        if (this.awaitingHello || !this.dirty) {
            return Optional.empty();
        }
        return Optional.of(emitPending(nowMs));
    }

    /**
     * Applies a server SETTINGS_SYNC volume update.
     * Drops wrong epochs and stale revisions, and suppresses echo overwrite while newer local edits are in flight.
     *
     * @return true if local volume values were updated/confirmed from the server message, false if dropped/suppressed.
     */
    public synchronized boolean onServerSync(
            long epoch,
            long revision,
            long ackSeq,
            double own,
            double others
    ) {
        if (this.awaitingHello) {
            return false;
        }
        if (epoch != this.connectionEpoch) {
            return false;
        }
        if (revision < this.serverRevision) {
            return false;
        }
        if (ackSeq > this.pendingSeq) {
            return false;
        }
        this.serverRevision = revision;

        if (ackSeq > 0L) {
            if (ackSeq < this.inFlightSeq) {
                // Older ACK arrived while a newer local edit is already in flight -> suppress echo
                return false;
            }
            if (ackSeq == this.inFlightSeq) {
                this.inFlightSeq = 0L;
            }
        }

        if (this.inFlightSeq > 0L || this.dirty) {
            // Newer local edit is still pending or unacknowledged -> do not clobber local state
            return false;
        }

        this.ownVolume = clamp01(own);
        this.othersVolume = clamp01(others);
        return true;
    }

    private PendingUpdate emitPending(long nowMs) {
        this.pendingSeq++;
        this.inFlightSeq = this.pendingSeq;
        this.dirty = false;
        this.lastSendMs = nowMs;
        return new PendingUpdate(this.pendingSeq, this.ownVolume, this.othersVolume);
    }

    public synchronized long connectionEpoch() {
        return connectionEpoch;
    }

    public synchronized long serverRevision() {
        return serverRevision;
    }

    public synchronized long pendingSeq() {
        return pendingSeq;
    }

    public synchronized boolean isAwaitingHello() {
        return awaitingHello;
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized double ownVolume() {
        return ownVolume;
    }

    public synchronized double othersVolume() {
        return othersVolume;
    }

    /**
     * Single authoritative final gain calculation across all playback paths.
     * Guarantees exact silence (0.0) whenever mcMasterVol <= 0 or non-finite.
     */
    public static double computeFinalGain(
            double mcMasterVol,
            boolean isOwn,
            double ownVol,
            double othersVol,
            double spatialAtten,
            double fadeGain
    ) {
        double master = clamp01(mcMasterVol);
        if (master <= 0.0) {
            return 0.0;
        }
        double channel = clamp01(isOwn ? ownVol : othersVol);
        double spatial = clamp01(spatialAtten);
        double fade = clamp01(fadeGain);
        return master * channel * spatial * fade;
    }

    /**
     * Overload incorporating Minecraft's RECORDS/category volume multiplier when applicable.
     */
    public static double computeFinalGain(
            double mcMasterVol,
            double mcCategoryVol,
            boolean isOwn,
            double ownVol,
            double othersVol,
            double spatialAtten,
            double fadeGain
    ) {
        double category = clamp01(mcCategoryVol);
        if (category <= 0.0) {
            return 0.0;
        }
        return category * computeFinalGain(mcMasterVol, isOwn, ownVol, othersVol, spatialAtten, fadeGain);
    }

    public static double clamp01(double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return 0.0;
        }
        if (value >= 1.0) {
            return 1.0;
        }
        return value;
    }
}
