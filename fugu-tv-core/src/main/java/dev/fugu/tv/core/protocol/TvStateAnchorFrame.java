package dev.fugu.tv.core.protocol;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * {@code FTV1} server-to-client playback anchor frame (26 fields in protocol
 * version 2). The last two fields correlate an initial-subscribe response:
 * {@code subscribeRequestIdOrEmpty} is the {@code requestId} of the
 * {@code Subscribe} being answered ({@code ""} for ordinary updates) and
 * {@code previousSubscriptionGeneration} is the generation the client
 * declared immediately before this subscription generation.
 */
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
        int viewerCount,
        String subscribeRequestIdOrEmpty,
        long previousSubscriptionGeneration) {

    public enum PermissionMode {
        OWNER_ONLY,
        QUEUE_ONLY,
        EVERYONE
    }

    public enum PlayState {
        IDLE,
        PLAYING,
        PAUSED,
        BUFFERING,
        ERROR
    }

    public TvStateAnchorFrame {
        requireNonBlankWithin(connectionId, "connectionId", 64);
        requireNonBlankWithin(tvId, "tvId", 64);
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
        subscribeRequestIdOrEmpty = subscribeRequestIdOrEmpty == null ? "" : subscribeRequestIdOrEmpty;
        requireUtf8Within(subscribeRequestIdOrEmpty, "subscribeRequestIdOrEmpty", 64);
        if (previousSubscriptionGeneration < 0) {
            throw new IllegalArgumentException("previousSubscriptionGeneration must not be negative");
        }
    }

    static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public static void requireNonBlankWithin(String value, String field, int maxUtf8Bytes) {
        requireNonBlank(value, field);
        requireUtf8Within(value, field, maxUtf8Bytes);
    }

    public static void requireUtf8Within(String value, String field, int maxUtf8Bytes) {
        if (value.getBytes(StandardCharsets.UTF_8).length > maxUtf8Bytes) {
            throw new IllegalArgumentException(
                    field + " must not exceed " + maxUtf8Bytes + " UTF-8 bytes");
        }
    }
}
