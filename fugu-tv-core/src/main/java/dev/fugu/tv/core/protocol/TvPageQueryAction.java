package dev.fugu.tv.core.protocol;

/**
 * Read-only page request actions ({@code FTC1} C2S, subscription required,
 * never change subscription/timeline/playback/queue). Answers travel on the
 * per-page-kind S2C channels ({@code FTQ1} queue / {@code FTH1} home);
 * registration of the answering channel is the server's entry condition.
 */
public sealed interface TvPageQueryAction extends TvClientAction
        permits TvPageQueryAction.QueryQueuePage, TvPageQueryAction.QueryHomePage {

    String tvId();

    String requestId();

    long expectedSubscriptionGeneration();

    record QueryQueuePage(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            int pageIndex) implements TvPageQueryAction {
        public QueryQueuePage {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            if (expectedSubscriptionGeneration < 1) {
                throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
            }
            if (pageIndex < 0) {
                throw new IllegalArgumentException("pageIndex must not be negative");
            }
        }
    }

    record QueryHomePage(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration,
            String shelfId,
            String queryOrEmpty,
            int pageIndex) implements TvPageQueryAction {
        public QueryHomePage {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            if (expectedSubscriptionGeneration < 1) {
                throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
            }
            shelfId = shelfId == null ? "" : shelfId;
            TvStateAnchorFrame.requireUtf8Within(shelfId, "shelfId", 64);
            TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(shelfId, "shelfId");
            queryOrEmpty = queryOrEmpty == null ? "" : queryOrEmpty;
            if (queryOrEmpty.length() > 128) {
                throw new IllegalArgumentException("queryOrEmpty must not exceed 128 characters");
            }
            TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(queryOrEmpty, "queryOrEmpty");
            if (pageIndex < 0) {
                throw new IllegalArgumentException("pageIndex must not be negative");
            }
        }
    }
}
