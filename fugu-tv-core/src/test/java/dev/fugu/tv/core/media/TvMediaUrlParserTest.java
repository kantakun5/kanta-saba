package dev.fugu.tv.core.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TvMediaUrlParserTest {
    @Test
    void parsesYouTubeWatchShortsLiveAndShortUrlsAsUnverified() {
        TvMediaReference watch = TvMediaUrlParser.parseOrThrow(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s");
        assertEquals("dQw4w9WgXcQ", watch.normalizedId());
        assertEquals(TvMediaReference.ServiceCandidate.YOUTUBE, watch.serviceCandidate());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", watch.canonicalUrl());
        assertFalse(watch.liveHint());
        assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, watch.accessStatus());
        assertEquals(TvMediaReference.Seekability.UNKNOWN, watch.seekability());
        assertFalse(watch.isEligibleForPublicHistory());

        TvMediaReference shorts = TvMediaUrlParser.parseOrThrow(
                "https://www.youtube.com/shorts/dQw4w9WgXcQ?feature=share");
        assertEquals("https://www.youtube.com/shorts/dQw4w9WgXcQ", shorts.canonicalUrl());
        assertFalse(shorts.liveHint());

        TvMediaReference live = TvMediaUrlParser.parseOrThrow("https://youtube.com/live/dQw4w9WgXcQ");
        assertTrue(live.liveHint());
        assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, live.accessStatus());
        assertEquals(TvMediaReference.Seekability.UNKNOWN, live.seekability());

        TvMediaReference shortUrl = TvMediaUrlParser.parseOrThrow("https://youtu.be/dQw4w9WgXcQ?t=9");
        assertEquals("dQw4w9WgXcQ", shortUrl.normalizedId());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", shortUrl.canonicalUrl());
    }

    @Test
    void parsesNicoSmSoNmAndLegacyWatchIds() {
        for (String id : new String[] {"sm9", "so12345", "nm987654"}) {
            TvMediaReference ref = TvMediaUrlParser.parseOrThrow("https://www.nicovideo.jp/watch/" + id + "?from=top");
            assertEquals(id, ref.normalizedId());
            assertEquals(TvMediaReference.ServiceCandidate.NICO_NICO, ref.serviceCandidate());
            assertEquals("https://www.nicovideo.jp/watch/" + id, ref.canonicalUrl());
            assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, ref.accessStatus());
            assertEquals(TvMediaReference.Seekability.UNKNOWN, ref.seekability());
        }
        TvMediaReference legacy = TvMediaUrlParser.parseOrThrow("https://www.nicovideo.jp/watch/1234567");
        assertEquals("1234567", legacy.normalizedId());
    }

    @Test
    void parsesDirectMediaCandidatesWithoutGrantingSeekability() {
        TvMediaReference mp4 = TvMediaUrlParser.parseOrThrow("https://cdn.example.com/media/clip.MP4?x=1#frag");
        assertEquals(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, mp4.serviceCandidate());
        assertEquals("https://cdn.example.com/media/clip.MP4", mp4.canonicalUrl());
        assertEquals(mp4.canonicalUrl(), mp4.normalizedId());
        assertEquals(TvMediaReference.Seekability.UNKNOWN, mp4.seekability());

        TvMediaReference webm = TvMediaUrlParser.parseOrThrow("https://cdn.example.com/live/stream.webm");
        assertTrue(webm.liveHint());
        assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, webm.accessStatus());
    }

    @Test
    void rejectsUnsupportedShapes() {
        for (String url : new String[] {
                null, "", " ", "-https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "http://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://www.youtube.com/watch?v=short",
                "https://www.youtube.com/feed",
                "https://www.nicovideo.jp/watch/ab123",
                "https://example.com/page.html",
                "https://example.com/movie.mov",
                "https://user@example.com/clip.mp4",
                "https://example.com/clip.mp4?x=a b"}) {
            assertTrue(TvMediaUrlParser.parse(url).isEmpty(), String.valueOf(url));
        }
    }

    @Test
    void rejectsNon443PortsForEveryServiceAndAllowsExplicit443() {
        assertTrue(TvMediaUrlParser.parse("https://www.youtube.com:8443/watch?v=dQw4w9WgXcQ").isEmpty());
        assertTrue(TvMediaUrlParser.parse("https://www.nicovideo.jp:8000/watch/sm9").isEmpty());
        assertTrue(TvMediaUrlParser.parse("https://cdn.example.com:8080/clip.mp4").isEmpty());
        assertTrue(TvMediaUrlParser.parse("https://youtu.be:8443/dQw4w9WgXcQ").isEmpty());
        assertTrue(TvMediaUrlParser.parse("https://www.youtube.com:443/watch?v=dQw4w9WgXcQ").isPresent());
        assertTrue(TvMediaUrlParser.parse("https://cdn.example.com:443/clip.mp4").isPresent());
    }

    @Test
    void directMediaIpv6HostIsNotDoubleBracketed() {
        TvMediaReference ref = TvMediaUrlParser.parseOrThrow(
                "https://[2606:2800:220:1:248:1893:25c8:1946]/clip.mp4");
        assertEquals(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, ref.serviceCandidate());
        assertEquals("https://[2606:2800:220:1:248:1893:25c8:1946]/clip.mp4", ref.canonicalUrl());
        assertFalse(ref.canonicalUrl().contains("[["));
    }

    @Test
    void publicHistoryRequiresVerifiedPublicAndNotLive() {
        TvMediaReference parsed = TvMediaUrlParser.parseOrThrow("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assertFalse(TvPublicHistoryPolicy.isEligibleForPublicHistory(parsed));
        assertFalse(TvPublicHistoryPolicy.isEligibleForPublicHistory(
                parsed.withAccessStatusAndSeekability(
                        TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.SEEKABLE)));
        assertFalse(TvPublicHistoryPolicy.isEligibleForPublicHistory(null));

        TvMediaReference verified = parsed.verifiedPublic(TvMediaReference.Seekability.SEEKABLE);
        assertTrue(TvPublicHistoryPolicy.isEligibleForPublicHistory(verified));
        assertTrue(verified.isEligibleForPublicHistory());

        TvMediaReference liveVerified = TvMediaUrlParser.parseOrThrow(
                "https://www.youtube.com/live/dQw4w9WgXcQ")
                .verifiedPublic(TvMediaReference.Seekability.NON_SEEKABLE_LIVE);
        assertFalse(TvPublicHistoryPolicy.isEligibleForPublicHistory(liveVerified));
    }

    @Test
    void directContentTypePolicyIsAuxiliaryOnly() {
        assertTrue(TvPublicHistoryPolicy.isAllowedDirectMediaContentType("video/mp4"));
        assertTrue(TvPublicHistoryPolicy.isAllowedDirectMediaContentType("video/webm;codecs=vp9"));
        assertFalse(TvPublicHistoryPolicy.isAllowedDirectMediaContentType("video/mp4x"));
        assertFalse(TvPublicHistoryPolicy.isAllowedDirectMediaContentType(null));
    }
}
