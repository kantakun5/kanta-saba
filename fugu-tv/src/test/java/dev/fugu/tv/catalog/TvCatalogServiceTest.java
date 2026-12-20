package dev.fugu.tv.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.sync.TvSyncClock;
import dev.fugu.tv.db.TvDatabase;
import java.nio.file.Path;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvCatalogServiceTest {

    @TempDir
    Path temp;

    private final TvCatalogService catalog = new TvCatalogService();

    @Test
    void approvedFixtureMetadataPinned() {
        var preset = catalog.findApprovedLocal("fixture.b234a.sync-test-10s").orElseThrow();
        assertEquals("b234a-v4", preset.fixtureVersion());
        assertEquals("fugu-tv-sync-test-10s.mp4", preset.expectedMediaFile());
        assertEquals("afc4dc6a3450aaacaca8a4c78d799c59bff89fb61ddd8b4580495a80caa9df3b", preset.expectedMediaSha256());
        assertEquals(10L, preset.durationSec());
        assertFalse(preset.liveHint());

        var c = catalog.classify(TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                "fixture.b234a.sync-test-10s", "");
        assertTrue(c.accepted());
        assertTrue(c.knownDuration());
        assertEquals(TvMediaReference.AccessStatus.VERIFIED_PUBLIC, c.view().accessStatus());
        assertEquals(TvMediaReference.Seekability.SEEKABLE, c.view().seekability());
        assertTrue(TvSyncClock.isKnownDurationSeekableNonLive(c.view()));
    }

    @Test
    void unregisteredLocalIdRejectedUnapproved() {
        var c = catalog.classify(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "some.other-local-1", "");
        assertFalse(c.accepted());
        assertEquals(TvRejectionCode.UNAPPROVED_LOCAL_MEDIA, c.rejection());
        assertNull(c.view());
    }

    @Test
    void unverifiedExternalIdsAreUnknownDuration() {
        var yt = catalog.classify(TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", "hint");
        assertTrue(yt.accepted());
        assertFalse(yt.knownDuration());
        assertEquals(0L, yt.view().durationSec());
        assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, yt.view().accessStatus());
        assertEquals(TvMediaReference.Seekability.UNKNOWN, yt.view().seekability());
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(yt.view()));

        var nico = catalog.classify(TvMediaReference.ServiceCandidate.NICO_NICO, "sm12345", "");
        assertTrue(nico.accepted());
        assertEquals(0L, nico.view().durationSec());
        assertEquals(TvMediaReference.Seekability.UNKNOWN, nico.view().seekability());

        var nicoLegacy = catalog.classify(TvMediaReference.ServiceCandidate.NICO_NICO, "12345", "");
        assertTrue(nicoLegacy.accepted());
    }

    @Test
    void malformedAndRawUrlIdsInvalidFrame() {
        assertEquals(TvRejectionCode.INVALID_FRAME,
                catalog.classify(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "https://example.com/x.mp4", "").rejection());
        assertEquals(TvRejectionCode.INVALID_FRAME,
                catalog.classify(TvMediaReference.ServiceCandidate.YOUTUBE, "short", "").rejection());
        assertEquals(TvRejectionCode.INVALID_FRAME,
                catalog.classify(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "UPPERCASE", "").rejection());
        assertEquals(TvRejectionCode.INVALID_FRAME,
                catalog.classify(TvMediaReference.ServiceCandidate.UNKNOWN, "whatever1", "").rejection());
        assertEquals(TvRejectionCode.INVALID_FRAME,
                catalog.classifyCommandSource("youtube://dQw4w9WgXcQ", "").rejection());
    }

    @Test
    void commandSourcePrefixes() {
        assertTrue(catalog.classifyCommandSource("youtube:dQw4w9WgXcQ", "").accepted());
        assertTrue(catalog.classifyCommandSource("nico:sm999", "").accepted());
        assertTrue(catalog.classifyCommandSource("fixture.b234a.sync-test-10s", "").knownDuration());
        assertEquals(TvRejectionCode.UNAPPROVED_LOCAL_MEDIA,
                catalog.classifyCommandSource("unknown-local-9", "").rejection());
    }

    // ---------- B-275 pasted-URL command sources ----------

    private void assertUrlAccepted(String url, TvMediaReference.ServiceCandidate candidate, String id,
            boolean liveHint) {
        var c = catalog.classifyCommandSource(url, "");
        assertTrue(c.accepted(), url + " rejected: " + c.rejection());
        assertFalse(c.knownDuration(), url);
        assertEquals(candidate, c.view().serviceCandidate(), url);
        assertEquals(id, c.view().normalizedId(), url);
        assertEquals(0L, c.view().durationSec(), url);
        assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, c.view().accessStatus(), url);
        assertEquals(TvMediaReference.Seekability.UNKNOWN, c.view().seekability(), url);
        assertEquals(liveHint, c.view().liveHint(), url);
        assertEquals("", c.view().thumbnailUrlOrEmpty(), url);
        assertFalse(c.view().normalizedId().contains("://"), url);
        assertFalse(c.view().title().contains("://"), url);
    }

    @Test
    void pastedYouTubeWatchUrlAcceptedUnverified() {
        assertUrlAccepted("https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", false);
    }

    @Test
    void pastedYouTubeShortUrlFormsAccepted() {
        assertUrlAccepted("https://youtu.be/dQw4w9WgXcQ",
                TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", false);
        assertUrlAccepted("https://www.youtube.com/shorts/dQw4w9WgXcQ",
                TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", false);
    }

    @Test
    void pastedYouTubeLiveUrlKeepsLiveHint() {
        assertUrlAccepted("https://www.youtube.com/live/dQw4w9WgXcQ",
                TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", true);
    }

    @Test
    void pastedNicoNicoUrlAccepted() {
        assertUrlAccepted("https://www.nicovideo.jp/watch/sm9",
                TvMediaReference.ServiceCandidate.NICO_NICO, "sm9", false);
    }

    @Test
    void pastedUrlQueryDoesNotLeakIntoView() {
        String url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=9";
        var c = catalog.classifyCommandSource(url, "");
        assertTrue(c.accepted(), url);
        assertEquals("dQw4w9WgXcQ", c.view().normalizedId());
        assertEquals("", c.view().title());
        assertEquals("", c.view().thumbnailUrlOrEmpty());
        assertFalse(c.view().normalizedId().contains(url));
        assertFalse(c.view().title().contains(url));
        assertFalse(c.view().thumbnailUrlOrEmpty().contains(url));
    }

    @Test
    void pastedInvalidUrlsRejectedInvalidFrame() {
        String[] rejected = {
                "http://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://evil.example/watch?v=dQw4w9WgXcQ",
                "https://www.youtube.com/watch?v=short",
                "https://www.youtube.com:8443/watch?v=dQw4w9WgXcQ",
                "https://user@www.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://cdn.example.com/clip.mp4",
                "https://cdn.example.com/stream.webm",
                "youtube://dQw4w9WgXcQ",
        };
        for (String url : rejected) {
            var c = catalog.classifyCommandSource(url, "");
            assertFalse(c.accepted(), url);
            assertEquals(TvRejectionCode.INVALID_FRAME, c.rejection(), url);
            assertNull(c.view(), url);
        }
    }

    @Test
    void structuredCommandPrefixesStillAcceptedWithNormalizedIds() {
        var yt = catalog.classifyCommandSource("youtube:dQw4w9WgXcQ", "");
        assertTrue(yt.accepted());
        assertEquals(TvMediaReference.ServiceCandidate.YOUTUBE, yt.view().serviceCandidate());
        assertEquals("dQw4w9WgXcQ", yt.view().normalizedId());
        assertFalse(yt.knownDuration());

        var nico = catalog.classifyCommandSource("nico:sm999", "");
        assertTrue(nico.accepted());
        assertEquals(TvMediaReference.ServiceCandidate.NICO_NICO, nico.view().serviceCandidate());
        assertEquals("sm999", nico.view().normalizedId());
        assertFalse(nico.knownDuration());
    }

    @Test
    void homeViewsOnlyApprovedPresetsAndQueryFilter() {
        assertEquals(1, catalog.homeViews("").size());
        assertEquals(1, catalog.homeViews("fixture").size());
        assertEquals(0, catalog.homeViews("no-such-thing-xyz").size());
    }

    // ---------- B-234b-2 public history (section 2.7) ----------

    private TvSharedMediaView historyView(String id, String title) {
        return new TvSharedMediaView(id, TvMediaReference.ServiceCandidate.YOUTUBE, title, 120L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, false);
    }

    private TvCatalogService catalogWithHistory(TvPublicHistoryStore store, boolean enabled, int maxEntries) {
        // Fixed clock just after the seeded recorded_at_ms values (1_000..3_000).
        return catalogWithHistory(store, enabled, maxEntries, 30, () -> 10_000L);
    }

    private TvCatalogService catalogWithHistory(TvPublicHistoryStore store, boolean enabled, int maxEntries,
            int retentionDays, LongSupplier clockMs) {
        return new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS, store,
                () -> enabled, () -> maxEntries, () -> retentionDays, clockMs);
    }

    private void insertHistoryRow(TvDatabase db, String candidate, String id, int liveHint, String title,
            long durationSec, String accessStatus, String seekability, long recordedAtMs) throws Exception {
        db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                + "VALUES(?,?,?,?,?,?,?,?,?)",
                candidate, id, liveHint, title, durationSec, "", accessStatus, seekability, recordedAtMs);
    }

    private List<String> idsOf(List<TvSharedMediaView> views) {
        return views.stream().map(TvSharedMediaView::normalizedId).toList();
    }

    @Test
    void homeViewsAppendsHistoryAfterPresetsNewestFirst() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-append.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 30);
            store.record(db, historyView("hist-two", "History Two"), 2_000L, 50, 30);
            var views = catalogWithHistory(store, true, 50).homeViews("");
            assertEquals(List.of("fixture.b234a.sync-test-10s", "hist-two", "hist-one"), idsOf(views));
        }
    }

    @Test
    void homeViewsHistoryQueryFilterIsCaseInsensitiveOnIdAndTitle() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-query.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 30);
            store.record(db, historyView("hist-two", "History Two"), 2_000L, 50, 30);
            store.record(db, historyView("abc123", "Plain"), 3_000L, 50, 30);
            var cat = catalogWithHistory(store, true, 50);
            assertEquals(List.of("hist-one"), idsOf(cat.homeViews("HISTORY ONE")));
            assertEquals(List.of("hist-two", "hist-one"), idsOf(cat.homeViews("history")));
            assertEquals(List.of("abc123"), idsOf(cat.homeViews("ABC123")));
            assertEquals(List.of(), idsOf(cat.homeViews("no-such-thing-xyz")));
        }
    }

    @Test
    void homeViewsExcludesHistoryDuplicatingReturnedPreset() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-dup.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("fixture.b234a.sync-test-10s", "Fixture Copy"), 1_000L, 50, 30);
            var views = catalogWithHistory(store, true, 50).homeViews("");
            assertEquals(1, views.size());
            assertEquals("B-234a sync test fixture", views.get(0).title());
        }
    }

    @Test
    void homeViewsUnchangedWhenHistoryOffNullOrUnwired() throws Exception {
        var baseline = idsOf(catalog.homeViews(""));
        try (var db = TvDatabase.openRw(temp.resolve("hist-off.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 30);
            assertEquals(baseline, idsOf(catalogWithHistory(store, false, 50).homeViews("")));
            var nullEnabled = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS,
                    store, null, () -> 50, () -> 30, () -> 10_000L);
            assertEquals(baseline, idsOf(nullEnabled.homeViews("")));
            var nullStore = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS,
                    null, () -> true, () -> 50, () -> 30, () -> 10_000L);
            assertEquals(baseline, idsOf(nullStore.homeViews("")));
        }
    }

    @Test
    void homeViewsFallsBackToPresetsWhenHistoryCacheReadFails() {
        TvPublicHistoryStore failing = new TvPublicHistoryStore() {
            @Override
            public List<TvSharedMediaView> cachedRecent(String queryOrEmpty, int maxEntries,
                    int retentionDays, long nowMs) {
                throw new RuntimeException("history cache boom");
            }
        };
        var cat = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS,
                failing, () -> true, () -> 50, () -> 30, () -> 10_000L);
        assertEquals(List.of("fixture.b234a.sync-test-10s"), idsOf(cat.homeViews("")));
    }

    @Test
    void homeViewsNeverReadsDbRowsUntilCacheWarmed() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-cold-cache.db"), false)) {
            // Row exists in the DB, but bypasses the store: homeViews must not
            // see it until the writer-side refresh warms the snapshot (P1-7).
            insertHistoryRow(db, "YOUTUBE", "direct-row", 0, "Direct Row", 120L,
                    "VERIFIED_PUBLIC", "SEEKABLE", 1_000L);
            var store = new TvPublicHistoryStore();
            var cat = catalogWithHistory(store, true, 50);
            assertEquals(List.of("fixture.b234a.sync-test-10s"), idsOf(cat.homeViews("")));
            store.refreshCache(db, 50);
            assertEquals(List.of("fixture.b234a.sync-test-10s", "direct-row"), idsOf(cat.homeViews("")));
        }
    }

    @Test
    void homeViewsExcludesHistoryBeyondRetentionDays() throws Exception {
        long day = TvPublicHistoryStore.MILLIS_PER_DAY;
        try (var db = TvDatabase.openRw(temp.resolve("hist-retention.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 1_000);
            var within = catalogWithHistory(store, true, 50, 30, () -> 1_000L + 29L * day);
            assertEquals(List.of("fixture.b234a.sync-test-10s", "hist-one"), idsOf(within.homeViews("")));
            var beyond = catalogWithHistory(store, true, 50, 30, () -> 1_000L + 31L * day);
            assertEquals(List.of("fixture.b234a.sync-test-10s"), idsOf(beyond.homeViews("")));
        }
    }

    @Test
    void homeViewsHistoryCappedByMaxEntries() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-cap.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 30);
            store.record(db, historyView("hist-two", "History Two"), 2_000L, 50, 30);
            store.record(db, historyView("hist-three", "History Three"), 3_000L, 50, 30);
            var views = catalogWithHistory(store, true, 2).homeViews("");
            assertEquals(List.of("fixture.b234a.sync-test-10s", "hist-three", "hist-two"), idsOf(views));
        }
    }

    @Test
    void storeRecordDedupsSameIdAndUpdatesRecordedAt() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-store-dedup.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("dup-media", "First Title"), 1_000L, 50, 30);
            store.record(db, historyView("dup-media", "Second Title"), 5_000L, 50, 30);
            assertEquals(1L, db.queryLong("SELECT COUNT(*) FROM tv_public_history"));
            assertEquals(5_000L, db.queryLong(
                    "SELECT recorded_at_ms FROM tv_public_history WHERE normalized_id='dup-media'"));
            var recent = store.recent(db, "", 50);
            assertEquals(1, recent.size());
            assertEquals("Second Title", recent.get(0).title());
            // record() also refreshes the cache snapshot, so the shelf read agrees.
            var cached = store.cachedRecent("", 50, 30, 10_000L);
            assertEquals(1, cached.size());
            assertEquals("Second Title", cached.get(0).title());
        }
    }

    @Test
    void storeRecordSkipsLiveAndUnverifiedViews() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-store-skip.db"), false)) {
            var store = new TvPublicHistoryStore();
            var live = new TvSharedMediaView("live-media", TvMediaReference.ServiceCandidate.YOUTUBE,
                    "Live", 0L, "", TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                    TvMediaReference.Seekability.NON_SEEKABLE_LIVE, true);
            var unverified = new TvSharedMediaView("unverified-media",
                    TvMediaReference.ServiceCandidate.YOUTUBE, "Unverified", 0L, "",
                    TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN, false);
            store.record(db, live, 1_000L, 50, 30);
            store.record(db, unverified, 2_000L, 50, 30);
            assertEquals(0L, db.queryLong("SELECT COUNT(*) FROM tv_public_history"));
            assertTrue(store.cachedRecent("", 50, 30, 10_000L).isEmpty());
        }
    }

    @Test
    void storeRecordPrunesByRetentionDaysAndMaxEntries() throws Exception {
        long base = 1_700_000_000_000L;
        try (var db = TvDatabase.openRw(temp.resolve("hist-store-prune.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("old-media", "Old"), base, 50, 30);
            store.record(db, historyView("new-media", "New"),
                    base + 31L * TvPublicHistoryStore.MILLIS_PER_DAY, 50, 30);
            assertEquals(List.of("new-media"), idsOf(store.recent(db, "", 50)));
        }
        try (var db = TvDatabase.openRw(temp.resolve("hist-store-prune2.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("media-a", "A"), base, 2, 30);
            store.record(db, historyView("media-b", "B"), base + 1_000L, 2, 30);
            store.record(db, historyView("media-c", "C"), base + 2_000L, 2, 30);
            assertEquals(List.of("media-c", "media-b"), idsOf(store.recent(db, "", 50)));
        }
    }

    @Test
    void storeRecentSkipsInvalidEnumRowsAndClampsNegativeDuration() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-store-invalid.db"), false)) {
            db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                    + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                    + "VALUES(?,?,?,?,?,?,?,?,?)",
                    "BOGUS_CANDIDATE", "bad-candidate", 0, "Bad Candidate", 5L, "",
                    "VERIFIED_PUBLIC", "SEEKABLE", 5_000L);
            db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                    + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                    + "VALUES(?,?,?,?,?,?,?,?,?)",
                    "YOUTUBE", "bad-access", 0, "Bad Access", 5L, "",
                    "BOGUS_ACCESS", "SEEKABLE", 4_000L);
            db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                    + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                    + "VALUES(?,?,?,?,?,?,?,?,?)",
                    "YOUTUBE", "bad-seekability", 0, "Bad Seekability", 5L, "",
                    "VERIFIED_PUBLIC", "BOGUS_SEEKABILITY", 3_000L);
            db.execute("INSERT INTO tv_public_history(service_candidate,normalized_id,live_hint,title,"
                    + "duration_sec,thumbnail_url,access_status,seekability,recorded_at_ms) "
                    + "VALUES(?,?,?,?,?,?,?,?,?)",
                    "YOUTUBE", "neg-dur", 0, "Negative", -5L, "", "VERIFIED_PUBLIC", "SEEKABLE", 2_000L);
            var recent = new TvPublicHistoryStore().recent(db, "", 50);
            assertEquals(List.of("neg-dur"), idsOf(recent));
            assertEquals(0L, recent.get(0).durationSec());
        }
    }

    @Test
    void refreshCacheAndCachedRecentFilterEligibilityRetentionCapAndQuery() throws Exception {
        long day = TvPublicHistoryStore.MILLIS_PER_DAY;
        long oldAt = 1_000L;
        long newAt = oldAt + 2L * day;
        try (var db = TvDatabase.openRw(temp.resolve("hist-cache-filter.db"), false)) {
            insertHistoryRow(db, "YOUTUBE", "cache-old", 0, "Cache Old", 120L,
                    "VERIFIED_PUBLIC", "SEEKABLE", oldAt);
            insertHistoryRow(db, "YOUTUBE", "cache-new", 0, "Cache New", 120L,
                    "VERIFIED_PUBLIC", "SEEKABLE", newAt);
            insertHistoryRow(db, "YOUTUBE", "cache-live", 1, "Cache Live", 0L,
                    "VERIFIED_PUBLIC", "NON_SEEKABLE_LIVE", newAt + 1_000L);
            insertHistoryRow(db, "YOUTUBE", "cache-unverified", 0, "Cache Unverified", 0L,
                    "UNVERIFIED", "UNKNOWN", newAt + 2_000L);
            insertHistoryRow(db, "BOGUS_CANDIDATE", "cache-bogus", 0, "Cache Bogus", 120L,
                    "VERIFIED_PUBLIC", "SEEKABLE", newAt + 3_000L);

            var store = new TvPublicHistoryStore();
            // Uninitialized cache: empty, no DB access.
            assertTrue(store.cachedRecent("", 50, 30, newAt + 5_000L).isEmpty());

            store.refreshCache(db, 50);
            assertEquals(List.of("cache-new", "cache-old"),
                    idsOf(store.cachedRecent("", 50, 30, newAt + 5_000L)));
            assertEquals(List.of("cache-new"), idsOf(store.cachedRecent("", 1, 30, newAt + 5_000L)));
            assertEquals(List.of("cache-new"), idsOf(store.cachedRecent("CACHE-NEW", 50, 30, newAt + 5_000L)));
            // Retention cutoff at read time: old (1s) falls out, new (old+2d) stays.
            // retentionDays<=0 falls back to the default 30 (same outcome).
            assertEquals(List.of("cache-new"),
                    idsOf(store.cachedRecent("", 50, 30, oldAt + 31L * day)));
            assertEquals(List.of("cache-new"),
                    idsOf(store.cachedRecent("", 50, 0, oldAt + 31L * day)));
            // The direct DB read path applies the same eligibility filtering.
            assertEquals(List.of("cache-new", "cache-old"), idsOf(store.recent(db, "", 50)));
        }
    }
}
