package dev.fugu.tv.core.protocol;

/** {@code FTC1} client-to-server actions, split into playback / sync-query / purchase kinds. */
public sealed interface TvClientAction permits TvPlaybackAction, TvSyncQueryAction, TvPurchaseAction {
}
