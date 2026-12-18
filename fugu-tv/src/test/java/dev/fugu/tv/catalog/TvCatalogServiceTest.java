package dev.fugu.tv.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.sync.TvSyncClock;
import org.junit.jupiter.api.Test;

class TvCatalogServiceTest {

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
}
