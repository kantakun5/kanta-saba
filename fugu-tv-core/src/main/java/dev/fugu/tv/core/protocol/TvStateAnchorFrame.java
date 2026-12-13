package dev.fugu.tv.core.protocol;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import java.util.Objects;

/** {@code FTV1} server-to-client playback anchor frame. */
public record TvStateAnchorFrame(
        String connectionId,
        String tvId,
        long subscriptionGeneration,
        long stateRevision,
        long timelineGeneration,
        long queueRevision,
        long explicitSeekSeq,
        String world,
        double x,
        double y,
        double z,
        TvFacing facing,
        TvSizeType sizeType,
        TvMountType mountType,
        String ownerUuid,
        String ownerName,
        PermissionMode permissionMode,
        PlayState playState,
        TvSharedMediaView currentMedia,
        long anchorVideoPosMs,
        long anchorServerEpochMs,
        double playbackRate,
        int queueLength,
        int viewerCount) {

    public enum PermissionMode {
        OWNER_ONLY,
        APPROVED_VIEWERS,
        PUBLIC
    }

    public enum PlayState {
        IDLE,
        PLAYING,
        PAUSED,
        BUFFERING,
        ERROR
    }

    public TvStateAnchorFrame {
        requireNonBlank(connectionId, "connectionId");
        requireNonBlank(tvId, "tvId");
        if (subscriptionGeneration < 0 || stateRevision < 0 || timelineGeneration < 0
                || queueRevision < 0 || explicitSeekSeq < 0) {
            throw new IllegalArgumentException("generations/revisions must not be negative");
        }
        requireNonBlank(world, "world");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("position must be finite");
        }
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(sizeType, "sizeType");
        Objects.requireNonNull(mountType, "mountType");
        requireNonBlank(ownerUuid, "ownerUuid");
        ownerName = ownerName == null ? "" : ownerName;
        Objects.requireNonNull(permissionMode, "permissionMode");
        Objects.requireNonNull(playState, "playState");
        if (anchorVideoPosMs < 0 || anchorServerEpochMs < 0) {
            throw new IllegalArgumentException("anchor times must not be negative");
        }
        if (!Double.isFinite(playbackRate) || playbackRate <= 0.0d || playbackRate > 10.0d) {
            throw new IllegalArgumentException("playbackRate must be finite and in (0, 10]");
        }
        if (queueLength < 0 || viewerCount < 0) {
            throw new IllegalArgumentException("queueLength/viewerCount must not be negative");
        }
    }

    static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
