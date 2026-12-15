package dev.fugu.tv.core.protocol;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** {@code FTQ1} shared queue page (server-to-client, at most 50 items and 28,672 encoded bytes). */
public record TvQueuePageFrame(
        String connectionId,
        String tvId,
        long subscriptionGeneration,
        long queueRevision,
        int pageIndex,
        int totalCount,
        boolean hasMore,
        List<TvSharedMediaView> items) {

    public TvQueuePageFrame {
        TvStateAnchorFrame.requireNonBlankWithin(connectionId, "connectionId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
        if (subscriptionGeneration < 0 || queueRevision < 0) {
            throw new IllegalArgumentException("generations must not be negative");
        }
        if (pageIndex < 0 || totalCount < 0) {
            throw new IllegalArgumentException("pageIndex/totalCount must not be negative");
        }
        items = items == null ? List.of() : List.copyOf(items);
        if (items.size() > TvProtocolConstants.MAX_QUEUE_ITEMS_PER_PAGE) {
            throw new IllegalArgumentException("queue page exceeds 50 items");
        }
        if (totalCount < items.size()) {
            throw new IllegalArgumentException("totalCount must be at least the page item count");
        }
    }

    /** Splits {@code all} into pages that each really encode to at most 28,672 bytes. */
    public static List<TvQueuePageFrame> paginateQueueToFit(String connectionId, String tvId,
            long subscriptionGeneration, long queueRevision, List<TvSharedMediaView> all) {
        Objects.requireNonNull(all, "all");
        List<TvQueuePageFrame> pages = new ArrayList<>();
        if (all.isEmpty()) {
            pages.add(new TvQueuePageFrame(connectionId, tvId, subscriptionGeneration, queueRevision,
                    0, 0, false, List.of()));
            return List.copyOf(pages);
        }
        List<TvSharedMediaView> current = new ArrayList<>();
        int pageIndex = 0;
        for (TvSharedMediaView item : all) {
            Objects.requireNonNull(item, "queue item");
            List<TvSharedMediaView> trial = new ArrayList<>(current);
            trial.add(item);
            if (trial.size() > TvProtocolConstants.MAX_QUEUE_ITEMS_PER_PAGE
                    || !encodesWithinLimit(connectionId, tvId, subscriptionGeneration, queueRevision,
                            pageIndex, all.size(), trial)) {
                if (current.isEmpty()) {
                    throw new IllegalArgumentException(
                            "A single queue item does not fit in a 28,672-byte FTQ1 frame");
                }
                pages.add(new TvQueuePageFrame(connectionId, tvId, subscriptionGeneration, queueRevision,
                        pageIndex++, all.size(), true, List.copyOf(current)));
                current = new ArrayList<>();
                if (!encodesWithinLimit(connectionId, tvId, subscriptionGeneration, queueRevision,
                        pageIndex, all.size(), List.of(item))) {
                    throw new IllegalArgumentException(
                            "A single queue item does not fit in a 28,672-byte FTQ1 frame");
                }
            }
            current.add(item);
        }
        if (!current.isEmpty() || pages.isEmpty()) {
            pages.add(new TvQueuePageFrame(connectionId, tvId, subscriptionGeneration, queueRevision,
                    pageIndex, all.size(), false, List.copyOf(current)));
        } else {
            TvQueuePageFrame last = pages.get(pages.size() - 1);
            pages.set(pages.size() - 1, new TvQueuePageFrame(last.connectionId(), last.tvId(),
                    last.subscriptionGeneration(), last.queueRevision(), last.pageIndex(),
                    last.totalCount(), false, last.items()));
        }
        return List.copyOf(pages);
    }

    private static boolean encodesWithinLimit(String connectionId, String tvId, long subscriptionGeneration,
            long queueRevision, int pageIndex, int totalCount, List<TvSharedMediaView> items) {
        try {
            TvQueuePageFrame probe = new TvQueuePageFrame(connectionId, tvId, subscriptionGeneration,
                    queueRevision, pageIndex, totalCount, false, items);
            return TvProtocolCodec.encodeQueuePage(probe).length <= TvProtocolConstants.MAX_QUEUE_BYTES;
        } catch (IOException e) {
            // The probe only fails on the wire for the encoded-size limit.
            return false;
        }
    }
}
