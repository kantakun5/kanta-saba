package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable main-thread playback state for a single active jukebox instance
 * (PLACED, BACKPACK, or VANILLA_DISC interrupt).
 */
public final class PlaybackSession {
    public enum Mode {
        PLACED,
        BACKPACK,
        VANILLA_DISC
    }

    private final String sessionId;
    private final UUID instanceId;
    private final UUID ownerUuid;
    private volatile String ownerName;
    private volatile Mode mode;

    private volatile UUID worldUuid;
    private volatile String worldName;
    private volatile String bukkitWorldName;
    private volatile double x;
    private volatile double y;
    private volatile double z;
    private UUID lastBroadcastWorldUuid;
    private double lastBroadcastX;
    private double lastBroadcastY;
    private double lastBroadcastZ;
    private final double maxRange;

    private volatile TrackMeta track;
    private String albumId;
    private List<TrackMeta> queue;
    private int queueIndex;

    private volatile String discSoundId;
    private volatile String discDisplayTitle;
    private long interruptEpoch;

    private volatile long startedAtServerMs;
    private volatile long positionMs;
    private volatile boolean paused;

    private EqProfile emitterEq;
    private long emitterEqRevision;
    private long syncSeq = 1L;

    // Active listeners in range -> last token mint epoch millis
    private final Map<UUID, Long> listeners = new HashMap<>();

    public record Snapshot(
            String sessionId,
            Mode mode,
            String bukkitWorldName,
            double x,
            double y,
            double z,
            UUID ownerUuid,
            String ownerName,
            double maxRange,
            TrackMeta track,
            String discSoundId,
            String discDisplayTitle,
            long positionMs,
            boolean paused
    ) {
    }

    public PlaybackSession(
            String sessionId,
            UUID instanceId,
            UUID ownerUuid,
            String ownerName,
            Mode mode,
            UUID worldUuid,
            String worldName,
            double x,
            double y,
            double z,
            double maxRange,
            TrackMeta track,
            String albumId,
            List<TrackMeta> queue,
            int queueIndex,
            String discSoundId,
            String discDisplayTitle,
            long interruptEpoch,
            long nowMs,
            long initialPositionMs,
            boolean paused,
            EqProfile emitterEq,
            long emitterEqRevision
    ) {
        this(
                sessionId,
                instanceId,
                ownerUuid,
                ownerName,
                mode,
                worldUuid,
                worldName,
                "",
                x,
                y,
                z,
                maxRange,
                track,
                albumId,
                queue,
                queueIndex,
                discSoundId,
                discDisplayTitle,
                interruptEpoch,
                nowMs,
                initialPositionMs,
                paused,
                emitterEq,
                emitterEqRevision
        );
    }

    public PlaybackSession(
            String sessionId,
            UUID instanceId,
            UUID ownerUuid,
            String ownerName,
            Mode mode,
            UUID worldUuid,
            String worldName,
            String bukkitWorldName,
            double x,
            double y,
            double z,
            double maxRange,
            TrackMeta track,
            String albumId,
            List<TrackMeta> queue,
            int queueIndex,
            String discSoundId,
            String discDisplayTitle,
            long interruptEpoch,
            long nowMs,
            long initialPositionMs,
            boolean paused,
            EqProfile emitterEq,
            long emitterEqRevision
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        this.ownerUuid = Objects.requireNonNull(ownerUuid, "ownerUuid");
        this.ownerName = ownerName == null ? "" : ownerName;
        this.mode = Objects.requireNonNull(mode, "mode");
        this.worldUuid = Objects.requireNonNull(worldUuid, "worldUuid");
        this.worldName = worldName == null ? "" : worldName;
        this.bukkitWorldName = bukkitWorldName == null ? "" : bukkitWorldName;
        this.x = x;
        this.y = y;
        this.z = z;
        this.lastBroadcastWorldUuid = this.worldUuid;
        this.lastBroadcastX = x;
        this.lastBroadcastY = y;
        this.lastBroadcastZ = z;
        this.maxRange = maxRange;
        this.track = track;
        this.albumId = albumId == null ? "" : albumId;
        this.queue = queue == null ? List.of() : new ArrayList<>(queue);
        this.queueIndex = Math.max(0, queueIndex);
        this.discSoundId = discSoundId == null ? "" : discSoundId;
        this.discDisplayTitle = discDisplayTitle == null ? "" : discDisplayTitle;
        this.interruptEpoch = interruptEpoch;
        this.positionMs = Math.max(0L, initialPositionMs);
        this.paused = paused;
        this.startedAtServerMs = nowMs - this.positionMs;
        this.emitterEq = Objects.requireNonNull(emitterEq, "emitterEq");
        this.emitterEqRevision = emitterEqRevision;
    }

    public synchronized long currentPositionMs(long nowMs) {
        if (paused) {
            return positionMs;
        }
        return Math.max(0L, nowMs - startedAtServerMs);
    }

    public synchronized void setPaused(boolean nextPaused, long nowMs) {
        if (this.paused == nextPaused) {
            return;
        }
        if (nextPaused) {
            this.positionMs = currentPositionMs(nowMs);
            this.paused = true;
        } else {
            this.startedAtServerMs = nowMs - this.positionMs;
            this.paused = false;
        }
    }

    public synchronized void seekTo(long targetPosMs, long nowMs) {
        long clamped = Math.max(0L, targetPosMs);
        if (track != null && track.durationMs() > 0L) {
            clamped = Math.min(clamped, track.durationMs());
        }
        this.positionMs = clamped;
        this.startedAtServerMs = nowMs - clamped;
    }

    public synchronized void switchTrack(TrackMeta nextTrack, int nextQueueIndex, long nowMs) {
        this.track = nextTrack;
        this.queueIndex = Math.max(0, nextQueueIndex);
        this.positionMs = 0L;
        this.paused = false;
        this.startedAtServerMs = nowMs;
    }

    public synchronized Snapshot captureSnapshot(long nowMs) {
        return new Snapshot(
                sessionId,
                mode,
                bukkitWorldName,
                x,
                y,
                z,
                ownerUuid,
                ownerName,
                maxRange,
                track,
                discSoundId,
                discDisplayTitle,
                currentPositionMs(nowMs),
                paused
        );
    }

    public synchronized void updateLocation(UUID worldUuid, String worldName, double x, double y, double z) {
        updateLocation(worldUuid, worldName, this.bukkitWorldName, x, y, z);
    }

    public synchronized void updateLocation(
            UUID worldUuid,
            String worldName,
            String bukkitWorldName,
            double x,
            double y,
            double z
    ) {
        this.worldUuid = Objects.requireNonNull(worldUuid, "worldUuid");
        this.worldName = worldName == null ? "" : worldName;
        this.bukkitWorldName = bukkitWorldName == null ? "" : bukkitWorldName;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public synchronized void transitionModeAndLocation(
            Mode mode,
            UUID worldUuid,
            String worldName,
            String bukkitWorldName,
            double x,
            double y,
            double z
    ) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.worldUuid = Objects.requireNonNull(worldUuid, "worldUuid");
        this.worldName = worldName == null ? "" : worldName;
        this.bukkitWorldName = bukkitWorldName == null ? "" : bukkitWorldName;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public boolean movedSignificantlySinceBroadcast(double thresholdSq) {
        if (!Objects.equals(worldUuid, lastBroadcastWorldUuid)) {
            return true;
        }
        double dx = x - lastBroadcastX;
        double dy = y - lastBroadcastY;
        double dz = z - lastBroadcastZ;
        return (dx * dx + dy * dy + dz * dz) >= thresholdSq;
    }

    public void markLocationBroadcasted() {
        this.lastBroadcastWorldUuid = this.worldUuid;
        this.lastBroadcastX = this.x;
        this.lastBroadcastY = this.y;
        this.lastBroadcastZ = this.z;
    }

    public BlockKey blockKey() {
        return new BlockKey(worldUuid, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    }

    public String displayTitle() {
        if (mode == Mode.VANILLA_DISC) {
            return discDisplayTitle.isEmpty() ? "Music Disc" : discDisplayTitle;
        }
        return track != null ? track.title() : "";
    }

    public String displayArtist() {
        if (mode == Mode.VANILLA_DISC) {
            return "Minecraft";
        }
        return track != null ? track.artist() : "";
    }

    public String audioHash() {
        return (mode != Mode.VANILLA_DISC && track != null) ? track.audioHash() : "";
    }

    public String coverHash() {
        return (mode != Mode.VANILLA_DISC && track != null) ? track.coverHash() : "";
    }

    public String sessionId() { return sessionId; }
    public UUID instanceId() { return instanceId; }
    public UUID ownerUuid() { return ownerUuid; }
    public String ownerName() { return ownerName; }
    public synchronized void setOwnerName(String name) { if (name != null) this.ownerName = name; }
    public Mode mode() { return mode; }
    public synchronized void setMode(Mode mode) { this.mode = Objects.requireNonNull(mode); }
    public UUID worldUuid() { return worldUuid; }
    public String worldName() { return worldName; }
    public String bukkitWorldName() { return bukkitWorldName; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public double maxRange() { return maxRange; }
    public TrackMeta track() { return track; }
    public synchronized void setTrack(TrackMeta track) { this.track = track; }
    public String albumId() { return albumId; }
    public List<TrackMeta> queue() { return Collections.unmodifiableList(queue); }
    public int queueIndex() { return queueIndex; }
    public String discSoundId() { return discSoundId; }
    public synchronized void setDiscSoundId(String id) { this.discSoundId = id == null ? "" : id; }
    public String discDisplayTitle() { return discDisplayTitle; }
    public synchronized void setDiscDisplayTitle(String t) { this.discDisplayTitle = t == null ? "" : t; }
    public long interruptEpoch() { return interruptEpoch; }
    public synchronized void setInterruptEpoch(long epoch) { this.interruptEpoch = epoch; }
    public long startedAtServerMs() { return startedAtServerMs; }
    public boolean paused() { return paused; }
    public EqProfile emitterEq() { return emitterEq; }
    public long emitterEqRevision() { return emitterEqRevision; }
    public synchronized void updateEmitterEq(EqProfile eq, long rev) {
        this.emitterEq = Objects.requireNonNull(eq);
        this.emitterEqRevision = rev;
    }
    public long syncSeq() { return syncSeq; }
    public synchronized void setSyncSeq(long syncSeq) { this.syncSeq = Math.max(1L, syncSeq); }
    public Map<UUID, Long> listenersMap() { return listeners; }
    public Set<UUID> listenerUuids() { return Collections.unmodifiableSet(listeners.keySet()); }
}
