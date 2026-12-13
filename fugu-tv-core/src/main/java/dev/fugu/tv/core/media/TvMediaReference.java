package dev.fugu.tv.core.media;

import java.util.Objects;

/**
 * A parsed media reference. Parsing only classifies a URL-shaped candidate; it never
 * verifies that the media is public or seekable (see {@link AccessStatus#UNVERIFIED}).
 */
public record TvMediaReference(
        String normalizedId,
        String canonicalUrl,
        ServiceCandidate serviceCandidate,
        boolean liveHint,
        AccessStatus accessStatus,
        Seekability seekability) {

    public enum ServiceCandidate {
        YOUTUBE,
        NICO_NICO,
        DIRECT_MEDIA,
        UNKNOWN
    }

    public enum AccessStatus {
        UNVERIFIED,
        VERIFIED_PUBLIC,
        RESTRICTED
    }

    public enum Seekability {
        UNKNOWN,
        SEEKABLE,
        NON_SEEKABLE_LIVE
    }

    public TvMediaReference {
        Objects.requireNonNull(normalizedId, "normalizedId");
        Objects.requireNonNull(canonicalUrl, "canonicalUrl");
        Objects.requireNonNull(serviceCandidate, "serviceCandidate");
        Objects.requireNonNull(accessStatus, "accessStatus");
        Objects.requireNonNull(seekability, "seekability");
    }

    public boolean isEligibleForPublicHistory() {
        return TvPublicHistoryPolicy.isEligibleForPublicHistory(this);
    }

    /** Returns a copy with an externally verified access/seekability classification. */
    public TvMediaReference withAccessStatusAndSeekability(AccessStatus newAccessStatus, Seekability newSeekability) {
        return new TvMediaReference(normalizedId, canonicalUrl, serviceCandidate, liveHint,
                Objects.requireNonNull(newAccessStatus, "newAccessStatus"),
                Objects.requireNonNull(newSeekability, "newSeekability"));
    }

    public TvMediaReference verifiedPublic(Seekability newSeekability) {
        return withAccessStatusAndSeekability(AccessStatus.VERIFIED_PUBLIC, newSeekability);
    }
}
