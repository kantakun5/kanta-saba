package dev.fugu.companion.fabric.client.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class TvYtDlpParserTest {

    private static final String MERGED_JSON = """
            {
              "id": "dQw4w9WgXcQ",
              "title": "Rick Astley - Never Gonna Give You Up",
              "duration": 212.9,
              "requested_formats": [
                {"format_id": "140", "vcodec": "none", "acodec": "mp4a.40.2",
                 "url": "https://rr.example.com/audio?itag=140"},
                {"format_id": "134", "vcodec": "avc1.4d401e", "acodec": "none",
                 "url": "https://rr.example.com/video?itag=134"}
              ]
            }
            """;

    @Test
    void picksVideoAndAudioUrlsFromRequestedFormats() {
        TvMediaPlayer.StreamUrls urls = TvMediaPlayer.parseYtDlpJson(MERGED_JSON);
        assertEquals("https://rr.example.com/video?itag=134", urls.videoUrl());
        assertEquals("https://rr.example.com/audio?itag=140", urls.audioUrl());
        assertEquals("Rick Astley - Never Gonna Give You Up", urls.title());
        assertEquals(213L, urls.durationSec());
    }

    @Test
    void fallsBackToTopLevelUrlForBothSides() {
        String json = """
                {"title": "single", "duration": 42,
                 "url": "https://rr.example.com/single?itag=18"}
                """;
        TvMediaPlayer.StreamUrls urls = TvMediaPlayer.parseYtDlpJson(json);
        assertEquals("https://rr.example.com/single?itag=18", urls.videoUrl());
        assertEquals("https://rr.example.com/single?itag=18", urls.audioUrl());
        assertEquals(42L, urls.durationSec());
    }

    @Test
    void audioSideFallsBackToTopUrlWhenOnlyVideoFormatListed() {
        String json = """
                {"url": "https://rr.example.com/top",
                 "requested_formats": [
                   {"vcodec": "avc1", "acodec": "none", "url": "https://rr.example.com/v"}
                 ]}
                """;
        TvMediaPlayer.StreamUrls urls = TvMediaPlayer.parseYtDlpJson(json);
        assertEquals("https://rr.example.com/v", urls.videoUrl());
        assertEquals("https://rr.example.com/top", urls.audioUrl());
    }

    @Test
    void firstUsableFormatWinsAndNoneCodecsAreSkipped() {
        String json = """
                {"requested_formats": [
                   {"vcodec": "none", "acodec": "none", "url": "https://rr.example.com/skip"},
                   {"vcodec": "avc1", "acodec": "none", "url": "https://rr.example.com/first-v"},
                   {"vcodec": "avc1", "acodec": "none", "url": "https://rr.example.com/second-v"}
                 ]}
                """;
        TvMediaPlayer.StreamUrls urls = TvMediaPlayer.parseYtDlpJson(json);
        assertEquals("https://rr.example.com/first-v", urls.videoUrl());
        assertNull(urls.audioUrl());
        assertEquals("", urls.title());
        assertEquals(0L, urls.durationSec());
    }

    @Test
    void invalidInputsReturnNull() {
        assertNull(TvMediaPlayer.parseYtDlpJson(null));
        assertNull(TvMediaPlayer.parseYtDlpJson(""));
        assertNull(TvMediaPlayer.parseYtDlpJson("  "));
        assertNull(TvMediaPlayer.parseYtDlpJson("not json"));
        assertNull(TvMediaPlayer.parseYtDlpJson("[1,2,3]"));
        assertNull(TvMediaPlayer.parseYtDlpJson("{\"title\":\"no url at all\"}"));
        assertNull(TvMediaPlayer.parseYtDlpJson(
                "{\"requested_formats\":[{\"vcodec\":\"avc1\",\"url\":\"ftp://x/y\"}]}"));
    }

    @Test
    void ytDlpArgsUseSplitArgumentsAndMergedFormatSelector() {
        List<String> args = TvMediaPlayer.buildYtDlpArgs(
                Path.of("yt-dlp.exe"), "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assertEquals("yt-dlp.exe", args.get(0));
        assertTrue(args.contains("--no-playlist"));
        assertTrue(args.contains("--dump-single-json"));
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", args.get(args.size() - 1));
        String format = args.get(args.indexOf("-f") + 1);
        assertTrue(format.contains("bestvideo[height<=360]"), format);
        assertTrue(format.endsWith("/best"), format);
    }

    @Test
    void videoFfmpegArgsSeekOnlyFromHalfASecond() {
        Path ffmpeg = Path.of("ffmpeg.exe");
        List<String> noSeek = TvMediaPlayer.buildVideoFfmpegArgs(ffmpeg, "https://example.com/v", 0L, 1.0d);
        assertTrue(noSeek.contains("-re"));
        assertTrue(!noSeek.contains("-ss"));
        assertEquals("pipe:1", noSeek.get(noSeek.size() - 1));
        assertEquals(
                "fps=12,scale=320:180:force_original_aspect_ratio=decrease,pad=320:180:(ow-iw)/2:(oh-ih)/2:black",
                noSeek.get(noSeek.indexOf("-vf") + 1));

        List<String> seek = TvMediaPlayer.buildVideoFfmpegArgs(ffmpeg, "https://example.com/v", 61_500L, 1.0d);
        int ssIndex = seek.indexOf("-ss");
        assertTrue(ssIndex >= 0);
        assertEquals("61.500", seek.get(ssIndex + 1));
        // Input seeking: -ss must come before -i.
        assertTrue(ssIndex < seek.indexOf("-i"));
    }

    @Test
    void audioFfmpegArgsUse48kStereoPcm() {
        List<String> args = TvMediaPlayer.buildAudioFfmpegArgs(
                Path.of("ffmpeg.exe"), "https://example.com/a", 499L, 1.0d);
        assertTrue(!args.contains("-ss"));
        assertEquals("2", args.get(args.indexOf("-ac") + 1));
        assertEquals("48000", args.get(args.indexOf("-ar") + 1));
        assertEquals("s16le", args.get(args.indexOf("-f") + 1));
        assertEquals("pipe:1", args.get(args.size() - 1));

        List<String> fast = TvMediaPlayer.buildAudioFfmpegArgs(
                Path.of("ffmpeg.exe"), "https://example.com/a", 1_000L, 1.5d);
        assertEquals("atempo=1.5", fast.get(fast.indexOf("-af") + 1));
    }
}
