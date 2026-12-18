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
import java.sql.SQLException;
import java.util.List;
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

    private TvCatalogService catalogWithHistory(TvDatabase db, boolean enabled, int maxEntries) {
        return new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS, () -> db,
                new TvPublicHistoryStore(), () -> enabled, () -> maxEntries);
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
            var views = catalogWithHistory(db, true, 50).homeViews("");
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
            var cat = catalogWithHistory(db, true, 50);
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
            var views = catalogWithHistory(db, true, 50).homeViews("");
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
            assertEquals(baseline, idsOf(catalogWithHistory(db, false, 50).homeViews("")));
            var nullEnabled = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS, () -> db,
                    store, null, () -> 50);
            assertEquals(baseline, idsOf(nullEnabled.homeViews("")));
            var nullStore = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS, () -> db,
                    null, () -> true, () -> 50);
            assertEquals(baseline, idsOf(nullStore.homeViews("")));
        }
    }

    @Test
    void homeViewsFallsBackToPresetsWhenHistoryReadFails() throws Exception {
        TvPublicHistoryStore failing = new TvPublicHistoryStore() {
            @Override
            public List<TvSharedMediaView> recent(TvDatabase db, String queryOrEmpty, int maxEntries)
                    throws SQLException {
                throw new SQLException("history read boom");
            }
        };
        try (var db = TvDatabase.openRw(temp.resolve("hist-fail.db"), false)) {
            var cat = new TvCatalogService(TvCatalogService.APPROVED_LOCAL_PRESETS, () -> db,
                    failing, () -> true, () -> 50);
            assertEquals(List.of("fixture.b234a.sync-test-10s"), idsOf(cat.homeViews("")));
        }
    }

    @Test
    void homeViewsHistoryCappedByMaxEntries() throws Exception {
        try (var db = TvDatabase.openRw(temp.resolve("hist-cap.db"), false)) {
            var store = new TvPublicHistoryStore();
            store.record(db, historyView("hist-one", "History One"), 1_000L, 50, 30);
            store.record(db, historyView("hist-two", "History Two"), 2_000L, 50, 30);
            store.record(db, historyView("hist-three", "History Three"), 3_000L, 50, 30);
            var views = catalogWithHistory(db, true, 2).homeViews("");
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
}
