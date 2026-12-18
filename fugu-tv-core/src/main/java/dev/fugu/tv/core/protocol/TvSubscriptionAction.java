package dev.fugu.tv.core.protocol;

/**
 * Subscription lifecycle actions ({@code FTC1} C2S). {@code Subscribe}
 * ({@code kind = "subscribe"}) carries no {@code connectionId} (the server
 * binds its session-ledger connection id and answers with a correlated
 * initial {@code FTV1}); {@code Unsubscribe} ({@code kind = "unsubscribe"})
 * names the subscription generation it expects to end. An empty {@code tvId}
 * is refused at the wire entry point.
 */
public sealed interface TvSubscriptionAction extends TvClientAction
        permits TvSubscriptionAction.Subscribe, TvSubscriptionAction.Unsubscribe {

    String tvId();

    String requestId();

    record Subscribe(
            String tvId,
            String requestId,
            long previousSubscriptionGeneration,
            boolean watchAlong) implements TvSubscriptionAction {
        public Subscribe {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            if (previousSubscriptionGeneration < 0) {
                throw new IllegalArgumentException("previousSubscriptionGeneration must not be negative");
            }
        }
    }

    record Unsubscribe(
            String tvId,
            String requestId,
            long expectedSubscriptionGeneration) implements TvSubscriptionAction {
        public Unsubscribe {
            TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
            TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
            if (expectedSubscriptionGeneration < 1) {
                throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
            }
        }
    }
}
