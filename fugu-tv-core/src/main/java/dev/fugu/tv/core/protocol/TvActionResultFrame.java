package dev.fugu.tv.core.protocol;

/**
 * {@code FTC1} server-to-client operation result frame (channel
 * {@code fugu:tv_action_s2c}, direction {@code 0x01}, at most
 * {@link TvProtocolConstants#MAX_ACTION_RESULT_BYTES} encoded bytes, strictly
 * 10 wire keys). This is the direction-separated counterpart of the C2S
 * {@code FTC1} actions: it reuses the existing {@code FTC1} magic (no new
 * magic is introduced) and deliberately carries no purchase-result DTO.
 *
 * <p>{@code rejectionCode} is {@code null} exactly when {@code accepted} is
 * {@code true}; when {@code accepted} is {@code false} it must name one of the
 * 20 {@link TvRejectionCode} constants. {@code tvId} is {@code ""} when the
 * target TV could not be identified. {@code detailOrEmpty} is non-secret
 * diagnostic text (at most 256 UTF-8 bytes, no {@code "://"}).</p>
 */
public record TvActionResultFrame(
        String connectionId,
        String requestId,
        String tvId,
        long activeSubscriptionGeneration,
        long activeTimelineGeneration,
        long activeStateRevision,
        long activeQueueRevision,
        boolean accepted,
        TvRejectionCode rejectionCode,
        String detailOrEmpty) {

    public TvActionResultFrame {
        TvStateAnchorFrame.requireNonBlankWithin(connectionId, "connectionId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        tvId = tvId == null ? "" : tvId;
        TvStateAnchorFrame.requireUtf8Within(tvId, "tvId", 64);
        if (activeSubscriptionGeneration < 0 || activeTimelineGeneration < 0
                || activeStateRevision < 0 || activeQueueRevision < 0) {
            throw new IllegalArgumentException("active generations/revisions must not be negative");
        }
        if (accepted && rejectionCode != null) {
            throw new IllegalArgumentException("rejectionCode must be null when accepted is true");
        }
        if (!accepted && rejectionCode == null) {
            throw new IllegalArgumentException("rejectionCode must name a TvRejectionCode when accepted is false");
        }
        detailOrEmpty = detailOrEmpty == null ? "" : detailOrEmpty;
        TvStateAnchorFrame.requireUtf8Within(detailOrEmpty, "detailOrEmpty", 256);
        TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(detailOrEmpty, "detailOrEmpty");
    }

    public static TvActionResultFrame accepted(String connectionId, String requestId, String tvId,
            long activeSubscriptionGeneration, long activeTimelineGeneration, long activeStateRevision,
            long activeQueueRevision) {
        return new TvActionResultFrame(connectionId, requestId, tvId, activeSubscriptionGeneration,
                activeTimelineGeneration, activeStateRevision, activeQueueRevision, true, null, "");
    }

    public static TvActionResultFrame rejected(String connectionId, String requestId, String tvId,
            long activeSubscriptionGeneration, long activeTimelineGeneration, long activeStateRevision,
            long activeQueueRevision, TvRejectionCode rejectionCode, String detailOrEmpty) {
        return new TvActionResultFrame(connectionId, requestId, tvId, activeSubscriptionGeneration,
                activeTimelineGeneration, activeStateRevision, activeQueueRevision, false, rejectionCode,
                detailOrEmpty);
    }
}
