package dev.fugu.jukebox.core.cover;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoverArtMatcherTest {

    @Test
    void stripsNoiseTagsAndSplitsArtistAndTitle() {
        CoverArtMatcher.NormalizedQuery q1 = CoverArtMatcher.normalizeQuery(
                "YOASOBI - アイドル [MV] (Official Video) 【歌詞付き】 4K",
                "Ayase / YOASOBI"
        );
        assertEquals("YOASOBI", q1.artist());
        assertEquals("アイドル", q1.title());

        CoverArtMatcher.NormalizedQuery q2 = CoverArtMatcher.normalizeQuery(
                "米津玄師「Lemon」 (Official Music Video) [HD]",
                "Kenshi Yonezu Official"
        );
        assertEquals("米津玄師", q2.artist());
        assertEquals("Lemon", q2.title());

        CoverArtMatcher.NormalizedQuery q3 = CoverArtMatcher.normalizeQuery(
                "Blinding Lights (Official Audio) Lyric Video",
                "The Weeknd - Topic"
        );
        assertEquals("The Weeknd", q3.artist());
        assertEquals("Blinding Lights", q3.title());
    }

    @Test
    void detectsUnofficialVersionsWithoutFalsePositivesOnOfficialWords() {
        assertTrue(CoverArtMatcher.isUnofficialVersion("アイドル 歌ってみた", "うたいて"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Lemon (Piano Cover)", "Pianist"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Song Name [Remix]", "DJ"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Track - Nightcore", "Channel"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("OST Arranged Version", "Arranger"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("【MAD】アニメ曲", "Creator"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("作業用BGM 1時間耐久", "BGM"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("名曲 ピアノ 弾いてみた", "User"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Track (Acoustic Ver.)", "Singer"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Hit Song (Sped Up)", "Channel"));
        assertTrue(CoverArtMatcher.isUnofficialVersion("Hit Song Slowed + Reverb", "Channel"));

        // Official releases must NOT false-positive on substrings like 'mad' in Madeon or 'cover' in Discovery
        assertFalse(CoverArtMatcher.isUnofficialVersion("YOASOBI - アイドル (Official Music Video)", "YOASOBI"));
        assertFalse(CoverArtMatcher.isUnofficialVersion("Madeon - Discovery (Official Audio)", "Madeon - Topic"));
        assertFalse(CoverArtMatcher.isUnofficialVersion("Nomad", "Official Artist"));
    }

    @Test
    void candidateScoringEnforcesDuration8sGateAndSimilarityThreshold() {
        CoverArtMatcher.NormalizedQuery query = CoverArtMatcher.normalizeQuery(
                "YOASOBI - アイドル [MV]",
                "YOASOBI"
        );

        CoverArtMatcher.CoverCandidate exact = new CoverArtMatcher.CoverCandidate(
                "YOASOBI", "アイドル", 213_000L, "https://example.com/cover.jpg"
        );
        CoverArtMatcher.MatchScore good = CoverArtMatcher.scoreCandidate(query, 215_000L, exact);
        assertTrue(good.accepted());
        assertTrue(good.similarity() >= 0.99);
        assertEquals(2000L, good.durationDiffMs());

        // Duration diff > 8000ms must reject even if title/artist match 100%
        CoverArtMatcher.MatchScore tooLongDiff = CoverArtMatcher.scoreCandidate(query, 221_001L, exact);
        assertFalse(tooLongDiff.accepted());
        assertEquals(8001L, tooLongDiff.durationDiffMs());

        // Boundary exactly 8000ms accepted
        CoverArtMatcher.MatchScore boundaryDiff = CoverArtMatcher.scoreCandidate(query, 221_000L, exact);
        assertTrue(boundaryDiff.accepted());

        // Unrelated title/artist rejected (< 0.55)
        CoverArtMatcher.CoverCandidate unrelated = new CoverArtMatcher.CoverCandidate(
                "Totally Other Band", "Completely Different Song", 213_000L, "https://example.com/other.jpg"
        );
        CoverArtMatcher.MatchScore badSim = CoverArtMatcher.scoreCandidate(query, 213_000L, unrelated);
        assertFalse(badSim.accepted());
        assertTrue(badSim.similarity() < CoverArtMatcher.MIN_SIMILARITY);
    }

    @Test
    void officialSquareThumbnailCheck() {
        assertTrue(CoverArtMatcher.isOfficialSquareThumbnail(500, 500));
        assertTrue(CoverArtMatcher.isOfficialSquareThumbnail(600, 570)); // 30/600 = 0.05 exactly
        assertTrue(CoverArtMatcher.isOfficialSquareThumbnail(300, 300));

        assertFalse(CoverArtMatcher.isOfficialSquareThumbnail(299, 299)); // < 300px
        assertFalse(CoverArtMatcher.isOfficialSquareThumbnail(600, 569)); // > 0.05 aspect diff
        assertFalse(CoverArtMatcher.isOfficialSquareThumbnail(1280, 720)); // 16:9 video thumb
        assertFalse(CoverArtMatcher.isOfficialSquareThumbnail(0, 500));
        assertFalse(CoverArtMatcher.isOfficialSquareThumbnail(-500, 500));
    }
}
