package dev.fugu.tv.core.sync;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.Objects;

/**
 * Typed content-identity key of a state anchor (replaces the old
 * delimiter-joined fingerprint string). The compared field set is exactly
 * {@code (playState, currentMedia[normalizedId, serviceCandidate, title,
 * durationSec, thumbnailUrlOrEmpty, accessStatus, seekability, liveHint] or
 * null, anchorVideoPosMs, anchorServerEpochMs, playbackRate,
 * explicitSeekSeq, permissionMode)}; {@code viewerCount} and
 * {@code queueLength} are tracked independently and are not compared.
 */
public record TvStateContentKey(
        TvStateAnchorFrame.PlayState playState,
        MediaKey currentMedia,
        long anchorVideoPosMs,
        long anchorServerEpochMs,
        double playbackRate,
        long explicitSeekSeq,
        TvStateAnchorFrame.PermissionMode permissionMode) {

    /** Typed media sub-key; every field of {@link TvSharedMediaView} participates. */
    public record MediaKey(
            String normalizedId,
            TvMediaReference.ServiceCandidate serviceCandidate,
            String title,
            long durationSec,
            String thumbnailUrlOrEmpty,
            TvMediaReference.AccessStatus accessStatus,
            TvMediaReference.Seekability seekability,
            boolean liveHint) {

        public MediaKey {
            Objects.requireNonNull(normalizedId, "normalizedId");
            Objects.requireNonNull(serviceCandidate, "serviceCandidate");
            title = title == null ? "" : title;
            thumbnailUrlOrEmpty = thumbnailUrlOrEmpty == null ? "" : thumbnailUrlOrEmpty;
            Objects.requireNonNull(accessStatus, "accessStatus");
            Objects.requireNonNull(seekability, "seekability");
        }

        public static MediaKey fromMedia(TvSharedMediaView media) {
            if (media == null) {
                return null;
            }
            return new MediaKey(media.normalizedId(), media.serviceCandidate(), media.title(),
                    media.durationSec(), media.thumbnailUrlOrEmpty(), media.accessStatus(),
                    media.seekability(), media.liveHint());
        }

        /** Rebuilds the shared view this key was derived from, or {@code null} for a null key. */
        public TvSharedMediaView toMediaView() {
            return new TvSharedMediaView(normalizedId, serviceCandidate, title, durationSec,
                    thumbnailUrlOrEmpty, accessStatus, seekability, liveHint);
        }
    }

    public TvStateContentKey {
        Objects.requireNonNull(playState, "playState");
        Objects.requireNonNull(permissionMode, "permissionMode");
        if (!Double.isFinite(playbackRate)) {
            throw new IllegalArgumentException("playbackRate must be finite");
        }
    }

    public static TvStateContentKey fromAnchor(TvStateAnchorFrame anchor) {
        Objects.requireNonNull(anchor, "anchor");
        return new TvStateContentKey(anchor.playState(), MediaKey.fromMedia(anchor.currentMedia()),
                anchor.anchorVideoPosMs(), anchor.anchorServerEpochMs(), anchor.playbackRate(),
                anchor.explicitSeekSeq(), anchor.permissionMode());
    }
}
