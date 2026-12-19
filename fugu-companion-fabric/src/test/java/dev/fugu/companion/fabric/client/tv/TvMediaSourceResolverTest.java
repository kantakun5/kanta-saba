package dev.fugu.companion.fabric.client.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import org.junit.jupiter.api.Test;

class TvMediaSourceResolverTest {

    @Test
    void youtubeIdBecomesCanonicalWatchUrl() {
        assertEquals(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                TvMediaSourceResolver.resolve(TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ"));
    }

    @Test
    void nicoIdBecomesCanonicalWatchUrl() {
        assertEquals(
                "https://www.nicovideo.jp/watch/sm12345",
                TvMediaSourceResolver.resolve(TvMediaReference.ServiceCandidate.NICO_NICO, "sm12345"));
        assertEquals(
                "https://www.nicovideo.jp/watch/1234567",
                TvMediaSourceResolver.resolve(TvMediaReference.ServiceCandidate.NICO_NICO, "1234567"));
    }

    @Test
    void unsupportedCandidatesResolveToNull() {
        assertNull(TvMediaSourceResolver.resolve(TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "abc123"));
        assertNull(TvMediaSourceResolver.resolve(TvMediaReference.ServiceCandidate.UNKNOWN, "abc123"));
        assertNull(TvMediaSourceResolver.resolve((TvMediaReference.ServiceCandidate) null, "abc123"));
    }

    @Test
    void invalidIdsResolveToNull() {
        var youtube = TvMediaReference.ServiceCandidate.YOUTUBE;
        assertNull(TvMediaSourceResolver.resolve(youtube, null));
        assertNull(TvMediaSourceResolver.resolve(youtube, ""));
        assertNull(TvMediaSourceResolver.resolve(youtube, "   "));
        assertNull(TvMediaSourceResolver.resolve(youtube, "has space"));
        assertNull(TvMediaSourceResolver.resolve(youtube, "a/b"));
        assertNull(TvMediaSourceResolver.resolve(youtube, "a.b"));
        assertNull(TvMediaSourceResolver.resolve(youtube, "a?b=1"));
        assertNull(TvMediaSourceResolver.resolve(youtube, "日本語"));
        assertNull(TvMediaSourceResolver.resolve(youtube, "a".repeat(65)));
    }

    @Test
    void boundaryAndMixedCaseIdsAreAccepted() {
        var youtube = TvMediaReference.ServiceCandidate.YOUTUBE;
        String oneChar = "a";
        assertEquals(
                "https://www.youtube.com/watch?v=" + oneChar,
                TvMediaSourceResolver.resolve(youtube, oneChar));
        String sixtyFour = "A".repeat(63) + "_";
        assertEquals(
                "https://www.youtube.com/watch?v=" + sixtyFour,
                TvMediaSourceResolver.resolve(youtube, sixtyFour));
        assertEquals(
                "https://www.youtube.com/watch?v=AbC_09-x",
                TvMediaSourceResolver.resolve(youtube, "AbC_09-x"));
    }

    @Test
    void sharedMediaViewResolvesThroughItsCandidateAndId() {
        TvSharedMediaView view = new TvSharedMediaView(
                "dQw4w9WgXcQ",
                TvMediaReference.ServiceCandidate.YOUTUBE,
                "title",
                212L,
                "",
                TvMediaReference.AccessStatus.UNVERIFIED,
                TvMediaReference.Seekability.UNKNOWN,
                false);
        assertEquals(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                TvMediaSourceResolver.resolve(view));
        assertNull(TvMediaSourceResolver.resolve((TvSharedMediaView) null));
    }
}
