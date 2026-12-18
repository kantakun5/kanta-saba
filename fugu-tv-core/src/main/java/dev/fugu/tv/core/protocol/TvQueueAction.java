package dev.fugu.tv.core.protocol;

import dev.fugu.tv.core.media.TvMediaReference;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Queue mutation actions ({@code FTC1} C2S, subscription required). Every
 * operation carries its expected-version tuple; {@code SetPermissionMode}
 * carries exactly {@code expectedSubscriptionGeneration},
 * {@code expectedTimelineGeneration} and {@code expectedStateRevision} on
 * the wire (the DB {@code row_version} CAS column is never a wire field).
 *
 * <p>{@code Enqueue} accepts only structured media ids (never a raw URL):
 * {@code DIRECT_MEDIA} ids match {@code [a-z0-9][a-z0-9._-]{1,63}},
 * {@code YOUTUBE} ids are the 11-char video id and {@code NICO_NICO} ids are
 * {@code (sm|so|nm)[0-9]+} or a legacy numeric id. Approval of a well-formed
 * {@code DIRECT_MEDIA} id (local preset ledger) is the server's decision.</p>
 */
public sealed interface TvQueueAction extends TvClientAction
        permits TvQueueAction.Enqueue, TvQueueAction.RemoveAt, TvQueueAction.Clear,
                TvQueueAction.SetPermissionMode {

    Pattern DIRECT_MEDIA_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{1,63}");
    Pattern YOUTUBE_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    Pattern NICO_ID = Pattern.compile("(sm|so|nm)[0-9]+");
    Pattern NICO_LEGACY_ID = Pattern.compile("[0-9]+");

    String tvId();

    String requestId();

    long expectedSubscriptionGeneration();

    static void validateStructuredMediaId(TvMediaReference.ServiceCandidate serviceCandidate,
            String normalizedId) {
        Objects.requireNonNull(serviceCandidate, "serviceCandidate");
        TvStateAnchorFrame.requireNonBlankWithin(normalizedId, "normalizedId", 64);
        TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(normalizedId, "normalizedId");
        boolean ok = switch (serviceCandidate) {
            case DIRECT_MEDIA -> DIRECT_MEDIA_ID.matcher(normalizedId).matches();
            case YOUTUBE -> YOUTUBE_ID.matcher(normalizedId).matches();
            case NICO_NICO -> NICO_ID.matcher(normalizedId).matches()
                    || NICO_LEGACY_ID.matcher(normalizedId).matches();
            case UNKNOWN -> false;
        };
        if (!ok) {
            throw new IllegalArgumentException(
                    "normalizedId is not a structured " + serviceCandidate + " media id");
        }
    }

    private static void requireExpectedQueueTuple(long expectedSubscriptionGeneration,
            long expectedTimelineGeneration, long expectedStateRevision, long expectedQueueRevision) {
        if (expectedSubscriptionGeneration < 1) {
            throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
        }
        if (expectedTimelineGeneration < 0 || expectedStateRevision < 0 || expectedQueueRevision < 0) {
            throw new IllegalArgumentException("expected generations/revisions must not be negative");
        }
    }

    record Enqueue(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            long expectedTimelineGeneration,
            long expectedStateRevision,
            long expectedQueueRevision,
            TvMediaReference.ServiceCandidate serviceCandidate,
            String normalizedId,
            String titleHintOrEmpty) implements TvQueueAction {
        public Enqueue {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            requireExpectedQueueTuple(expectedSubscriptionGeneration, expectedTimelineGeneration,
                    expectedStateRevision, expectedQueueRevision);
            validateStructuredMediaId(serviceCandidate, normalizedId);
            titleHintOrEmpty = titleHintOrEmpty == null ? "" : titleHintOrEmpty;
            TvStateAnchorFrame.requireUtf8Within(titleHintOrEmpty, "titleHintOrEmpty", 256);
            TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(titleHintOrEmpty, "titleHintOrEmpty");
        }
    }

    record RemoveAt(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            long expectedTimelineGeneration,
            long expectedStateRevision,
            long expectedQueueRevision,
            int queueIndex) implements TvQueueAction {
        public RemoveAt {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            requireExpectedQueueTuple(expectedSubscriptionGeneration, expectedTimelineGeneration,
                    expectedStateRevision, expectedQueueRevision);
            if (queueIndex < 0) {
                throw new IllegalArgumentException("queueIndex must not be negative");
            }
        }
    }

    record Clear(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            long expectedTimelineGeneration,
            long expectedStateRevision,
            long expectedQueueRevision) implements TvQueueAction {
        public Clear {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            requireExpectedQueueTuple(expectedSubscriptionGeneration, expectedTimelineGeneration,
                    expectedStateRevision, expectedQueueRevision);
        }
    }

    record SetPermissionMode(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            long expectedTimelineGeneration,
            long expectedStateRevision,
            TvStateAnchorFrame.PermissionMode permissionMode) implements TvQueueAction {
        public SetPermissionMode {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            if (expectedSubscriptionGeneration < 1) {
                throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
            }
            if (expectedTimelineGeneration < 0 || expectedStateRevision < 0) {
                throw new IllegalArgumentException("expected generations/revisions must not be negative");
            }
            Objects.requireNonNull(permissionMode, "permissionMode");
        }
    }
}
