package dev.fugu.tv.core.protocol;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** {@code FTH1} shared home shelf/search page (server-to-client, at most 20 items and 28,672 encoded bytes). */
public record TvHomePageFrame(
        String connectionId,
        String tvId,
        long subscriptionGeneration,
        int pageIndex,
        int totalCount,
        boolean hasMore,
        String shelfId,
        String shelfTitle,
        String queryOrEmpty,
        List<TvSharedMediaView> items) {

    public TvHomePageFrame {
        TvStateAnchorFrame.requireNonBlankWithin(connectionId, "connectionId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
        if (subscriptionGeneration < 0 || pageIndex < 0 || totalCount < 0) {
            throw new IllegalArgumentException("generation/page values must not be negative");
        }
        shelfId = shelfId == null ? "" : shelfId;
        TvStateAnchorFrame.requireUtf8Within(shelfId, "shelfId", 64);
        TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(shelfId, "shelfId");
        shelfTitle = shelfTitle == null ? "" : shelfTitle;
        queryOrEmpty = queryOrEmpty == null ? "" : queryOrEmpty;
        if (queryOrEmpty.length() > 128) {
            throw new IllegalArgumentException("queryOrEmpty must not exceed 128 characters");
        }
        TvPayloadSafetyGuard.rejectAnyUrlSchemeInFreeText(queryOrEmpty, "queryOrEmpty");
        items = items == null ? List.of() : List.copyOf(items);
        if (items.size() > TvProtocolConstants.MAX_HOME_ITEMS_PER_PAGE) {
            throw new IllegalArgumentException("home page exceeds 20 items");
        }
        if (totalCount < items.size()) {
            throw new IllegalArgumentException("totalCount must be at least the page item count");
        }
    }

    public static List<TvHomePageFrame> paginateHomeToFit(String connectionId, String tvId,
            long subscriptionGeneration, String shelfId, String shelfTitle, String queryOrEmpty,
            List<TvSharedMediaView> all) {
        Objects.requireNonNull(all, "all");
        List<TvHomePageFrame> pages = new ArrayList<>();
        if (all.isEmpty()) {
            pages.add(new TvHomePageFrame(connectionId, tvId, subscriptionGeneration, 0, 0, false,
                    shelfId, shelfTitle, queryOrEmpty, List.of()));
            return List.copyOf(pages);
        }
        List<TvSharedMediaView> current = new ArrayList<>();
        int pageIndex = 0;
        for (TvSharedMediaView item : all) {
            Objects.requireNonNull(item, "home item");
            List<TvSharedMediaView> trial = new ArrayList<>(current);
            trial.add(item);
            if (trial.size() > TvProtocolConstants.MAX_HOME_ITEMS_PER_PAGE
                    || !encodesWithinLimit(connectionId, tvId, subscriptionGeneration, pageIndex,
                            all.size(), shelfId, shelfTitle, queryOrEmpty, trial)) {
                if (current.isEmpty()) {
                    throw new IllegalArgumentException(
                            "A single home item does not fit in a 28,672-byte FTH1 frame");
                }
                pages.add(new TvHomePageFrame(connectionId, tvId, subscriptionGeneration, pageIndex++,
                        all.size(), true, shelfId, shelfTitle, queryOrEmpty, List.copyOf(current)));
                current = new ArrayList<>();
                if (!encodesWithinLimit(connectionId, tvId, subscriptionGeneration, pageIndex,
                        all.size(), shelfId, shelfTitle, queryOrEmpty, List.of(item))) {
                    throw new IllegalArgumentException(
                            "A single home item does not fit in a 28,672-byte FTH1 frame");
                }
            }
            current.add(item);
        }
        pages.add(new TvHomePageFrame(connectionId, tvId, subscriptionGeneration, pageIndex,
                all.size(), false, shelfId, shelfTitle, queryOrEmpty, List.copyOf(current)));
        return List.copyOf(pages);
    }

    private static boolean encodesWithinLimit(String connectionId, String tvId, long subscriptionGeneration,
            int pageIndex, int totalCount, String shelfId, String shelfTitle, String queryOrEmpty,
            List<TvSharedMediaView> items) {
        try {
            TvHomePageFrame probe = new TvHomePageFrame(connectionId, tvId, subscriptionGeneration,
                    pageIndex, totalCount, false, shelfId, shelfTitle, queryOrEmpty, items);
            return TvProtocolCodec.encodeHomePage(probe).length <= TvProtocolConstants.MAX_HOME_BYTES;
        } catch (IOException e) {
            return false;
        }
    }
}
