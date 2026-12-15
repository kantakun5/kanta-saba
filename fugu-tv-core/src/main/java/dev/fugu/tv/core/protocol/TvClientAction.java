package dev.fugu.tv.core.protocol;

/**
 * {@code FTC1} client-to-server actions: playback / sync-query / purchase
 * (Wave 2A wire-disabled) / queue / subscription / page-query kinds.
 */
public sealed interface TvClientAction permits TvPlaybackAction, TvSyncQueryAction, TvPurchaseAction,
        TvQueueAction, TvSubscriptionAction, TvPageQueryAction {
}
