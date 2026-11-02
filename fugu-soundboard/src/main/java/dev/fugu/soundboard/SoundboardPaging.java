package dev.fugu.soundboard;

/** Pure paging math for the horn menu. */
final class SoundboardPaging {
    /** Rows 0-4: 45 sounds. Row 5 keeps prev / page / next. */
    static final int MAX_PER_PAGE = 45;

    private SoundboardPaging() {}

    static int perPage(int guiSize) {
        return Math.max(1, Math.min(MAX_PER_PAGE, guiSize - 6));
    }

    static int pageCount(int soundCount, int perPage) {
        if (soundCount <= 0 || perPage <= 0) {
            return 1;
        }
        return Math.max(1, (soundCount + perPage - 1) / perPage);
    }

    static int clampPage(int page, int soundCount, int perPage) {
        int pages = pageCount(soundCount, perPage);
        return Math.max(0, Math.min(pages - 1, page));
    }

    static int from(int page, int perPage) {
        return Math.max(0, page) * Math.max(1, perPage);
    }

    static int to(int page, int perPage, int soundCount) {
        int start = from(page, perPage);
        return Math.min(soundCount, start + Math.max(1, perPage));
    }
}
