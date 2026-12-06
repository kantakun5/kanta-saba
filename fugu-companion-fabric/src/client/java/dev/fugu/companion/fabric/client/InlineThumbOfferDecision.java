package dev.fugu.companion.fabric.client;

import java.util.HashMap;
import java.util.Map;

/**
 * Pure Java state machine governing {@link InlineThumbs} offer/timeout race handling:
 * <ul>
 *   <li>P1 #3: an explicit click ({@code job.openViewer == true}) must NOT also schedule an
 *       auto-thumb fetch using the same one-time read token ({@code TOKEN_REPLAY}).</li>
 *   <li>P2 #5: when an auto-thumb job times out, any delayed {@code fugu:media_offer} arriving
 *       within the 20s suppression window with no active inflight job is absorbed instead of
 *       auto-opening {@code ImagePreviewScreen}.</li>
 * </ul>
 */
final class InlineThumbOfferDecision {
    static final long AUTO_TIMEOUT_SUPPRESS_MS = 20_000L;

    record OfferOutcome(
            boolean scheduleThumb, boolean openViewer, boolean suppressedAsLateTimeout) {}

    static boolean shouldClearLoadingPhaseOnOffer(
            boolean hasJob, boolean jobOpenViewer, boolean jobDropped, OfferOutcome outcome) {
        return hasJob
                && jobOpenViewer
                && !jobDropped
                && outcome != null
                && !outcome.scheduleThumb();
    }

    static final class Tracker {
        private final Map<String, Long> timedOutAutoChatIds = new HashMap<>();
        private long lastAutoTimeoutAtMs;
        private long lastAutoTimeoutUntilMs;

        synchronized void onAutoTimeout(String chatId, long nowMs) {
            pruneExpired(nowMs);
            if (chatId != null && !chatId.isBlank()) {
                timedOutAutoChatIds.put(chatId, nowMs + AUTO_TIMEOUT_SUPPRESS_MS);
            }
            lastAutoTimeoutAtMs = nowMs;
            lastAutoTimeoutUntilMs = nowMs + AUTO_TIMEOUT_SUPPRESS_MS;
        }

        synchronized OfferOutcome onOffer(
                boolean hasJob, boolean jobOpenViewer, boolean jobDropped, long nowMs) {
            pruneExpired(nowMs);
            if (hasJob) {
                if (jobDropped) {
                    return new OfferOutcome(false, false, false);
                }
                if (jobOpenViewer) {
                    return new OfferOutcome(false, true, false);
                }
                return new OfferOutcome(true, false, false);
            }
            if (nowMs < lastAutoTimeoutUntilMs) {
                return new OfferOutcome(false, false, true);
            }
            return new OfferOutcome(false, true, false);
        }

        synchronized void clear() {
            timedOutAutoChatIds.clear();
            lastAutoTimeoutAtMs = 0L;
            lastAutoTimeoutUntilMs = 0L;
        }

        synchronized Map<String, Long> timedOutAutoChatIdsSnapshot() {
            return Map.copyOf(timedOutAutoChatIds);
        }

        synchronized long lastAutoTimeoutAtMs() {
            return lastAutoTimeoutAtMs;
        }

        synchronized long lastAutoTimeoutUntilMs() {
            return lastAutoTimeoutUntilMs;
        }

        private void pruneExpired(long nowMs) {
            timedOutAutoChatIds.entrySet().removeIf(entry -> entry.getValue() <= nowMs);
        }
    }
}
