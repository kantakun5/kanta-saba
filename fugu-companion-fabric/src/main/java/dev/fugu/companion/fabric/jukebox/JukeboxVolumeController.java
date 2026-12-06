package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.policy.VolumeSyncModel;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Bidirectional 2-channel Jukebox volume synchronization controller (Requirement 8, JB-10).
 * Coordinates Minecraft Audio Settings sliders, JukeboxSettingsScreen sliders, Vol Up/Down keys,
 * OpenAL gains, and server SETTINGS_SYNC with zero feedback loop, HELLO gate, and 75ms coalescing.
 */
public final class JukeboxVolumeController {
    @FunctionalInterface
    public interface VolumeUpdateSender {
        void sendVolumeUpdate(long seq, double ownVolume, double othersVolume);
    }

    @FunctionalInterface
    public interface VolumeChangeListener {
        void onVolumeChanged(double ownVolume, double othersVolume, boolean fromServer);
    }

    private final VolumeSyncModel model;
    private final List<VolumeChangeListener> listeners = new CopyOnWriteArrayList<>();
    private volatile VolumeUpdateSender sender = (seq, own, others) -> {};
    private final ThreadLocal<Boolean> suppressingLocalCallbacks = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public JukeboxVolumeController() {
        this(new VolumeSyncModel());
    }

    public JukeboxVolumeController(long coalesceWindowMs) {
        this(new VolumeSyncModel(coalesceWindowMs));
    }

    public JukeboxVolumeController(VolumeSyncModel model) {
        this.model = Objects.requireNonNull(model, "model");
    }

    public void setSender(VolumeUpdateSender sender) {
        this.sender = sender == null ? (seq, own, others) -> {} : sender;
    }

    public void addListener(VolumeChangeListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(VolumeChangeListener listener) {
        listeners.remove(listener);
    }

    public void onHelloAck(long epoch, long serverRevision, double own, double others) {
        model.onHelloAck(epoch, serverRevision, own, others);
        notifyListeners(model.ownVolume(), model.othersVolume(), true);
    }

    public boolean onServerSync(long epoch, long revision, long ackSeq, double own, double others) {
        boolean applied = model.onServerSync(epoch, revision, ackSeq, own, others);
        if (applied) {
            notifyListeners(model.ownVolume(), model.othersVolume(), true);
        }
        return applied;
    }

    public void onDisconnect() {
        model.onDisconnect();
    }

    public boolean setLocalOwnVolume(double own, long nowMs) {
        return setLocalVolumes(own, model.othersVolume(), nowMs);
    }

    public boolean setLocalOthersVolume(double others, long nowMs) {
        return setLocalVolumes(model.ownVolume(), others, nowMs);
    }

    public boolean adjustOwnVolume(double delta, long nowMs) {
        return setLocalOwnVolume(VolumeSyncModel.clamp01(model.ownVolume() + delta), nowMs);
    }

    public boolean setLocalVolumes(double own, double others, long nowMs) {
        if (Boolean.TRUE.equals(suppressingLocalCallbacks.get())) {
            return false;
        }
        double clampedOwn = VolumeSyncModel.clamp01(own);
        double clampedOthers = VolumeSyncModel.clamp01(others);
        Optional<VolumeSyncModel.PendingUpdate> emitted = model.onLocalChange(clampedOwn, clampedOthers, nowMs);
        notifyListeners(model.ownVolume(), model.othersVolume(), false);
        emitted.ifPresent(u -> sender.sendVolumeUpdate(u.seq(), u.ownVolume(), u.othersVolume()));
        return true;
    }

    public void tickFlush(long nowMs) {
        Optional<VolumeSyncModel.PendingUpdate> emitted = model.flush(nowMs);
        emitted.ifPresent(u -> sender.sendVolumeUpdate(u.seq(), u.ownVolume(), u.othersVolume()));
    }

    public void forceFlush(long nowMs) {
        Optional<VolumeSyncModel.PendingUpdate> emitted = model.forceFlush(nowMs);
        emitted.ifPresent(u -> sender.sendVolumeUpdate(u.seq(), u.ownVolume(), u.othersVolume()));
    }

    public double ownVolume() {
        return model.ownVolume();
    }

    public double othersVolume() {
        return model.othersVolume();
    }

    public boolean isAwaitingHello() {
        return model.isAwaitingHello();
    }

    public boolean isDirty() {
        return model.isDirty();
    }

    public long connectionEpoch() {
        return model.connectionEpoch();
    }

    public long serverRevision() {
        return model.serverRevision();
    }

    public long pendingSeq() {
        return model.pendingSeq();
    }

    public double computeFinalGain(double mcMasterVol, boolean isOwn, double spatialAtten, double fadeGain) {
        return VolumeSyncModel.computeFinalGain(
                mcMasterVol, isOwn, model.ownVolume(), model.othersVolume(), spatialAtten, fadeGain);
    }

    public double computeFinalGain(
            double mcMasterVol,
            double mcCategoryVol,
            boolean isOwn,
            double spatialAtten,
            double fadeGain) {
        return VolumeSyncModel.computeFinalGain(
                mcMasterVol,
                mcCategoryVol,
                isOwn,
                model.ownVolume(),
                model.othersVolume(),
                spatialAtten,
                fadeGain);
    }

    private void notifyListeners(double own, double others, boolean fromServer) {
        boolean prev = Boolean.TRUE.equals(suppressingLocalCallbacks.get());
        suppressingLocalCallbacks.set(Boolean.TRUE);
        try {
            for (VolumeChangeListener listener : listeners) {
                listener.onVolumeChanged(own, others, fromServer);
            }
        } finally {
            suppressingLocalCallbacks.set(prev);
        }
    }
}
