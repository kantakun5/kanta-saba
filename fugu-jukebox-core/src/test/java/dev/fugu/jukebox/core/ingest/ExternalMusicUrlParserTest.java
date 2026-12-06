package dev.fugu.jukebox.core.ingest;

import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ClassifiedUrl;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedCollection;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedTrackHint;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.SourceKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExternalMusicUrlParserTest {

    @Test
    void classifiesSpotifyAndAppleAndDirectUrls() {
        ClassifiedUrl spTrack = ExternalMusicUrlParser.classify(
                "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=share123"
        );
        assertEquals(SourceKind.SPOTIFY_TRACK, spTrack.kind());
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", spTrack.id());
        assertEquals("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC", spTrack.canonicalUrl());
        assertTrue(spTrack.isExternalMetadata());
        assertFalse(spTrack.isCollection());

        ClassifiedUrl spIntlPlaylist = ExternalMusicUrlParser.classify(
                "https://OPEN.SPOTIFY.COM/intl-ja/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"
        );
        assertEquals(SourceKind.SPOTIFY_PLAYLIST, spIntlPlaylist.kind());
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", spIntlPlaylist.id());
        assertTrue(spIntlPlaylist.isCollection());

        ClassifiedUrl spAlbum = ExternalMusicUrlParser.classify(
                "https://open.spotify.com/intl-en/album/1DFixLWuPkv3KT3TnV35m3/"
        );
        assertEquals(SourceKind.SPOTIFY_ALBUM, spAlbum.kind());
        assertEquals("1DFixLWuPkv3KT3TnV35m3", spAlbum.id());
        assertTrue(spAlbum.isCollection());

        ClassifiedUrl appleAlbumSong = ExternalMusicUrlParser.classify(
                "https://music.apple.com/jp/album/example-album/1440857781?i=1440857789&l=en"
        );
        assertEquals(SourceKind.APPLE_SONG, appleAlbumSong.kind());
        assertEquals("1440857789", appleAlbumSong.id());
        assertEquals("1440857781", appleAlbumSong.secondaryId());
        assertEquals("jp", appleAlbumSong.countryCode());
        assertFalse(appleAlbumSong.isCollection());

        ClassifiedUrl appleSongDirect = ExternalMusicUrlParser.classify(
                "https://music.apple.com/US/song/my-song/987654321"
        );
        assertEquals(SourceKind.APPLE_SONG, appleSongDirect.kind());
        assertEquals("987654321", appleSongDirect.id());
        assertEquals("us", appleSongDirect.countryCode());
        assertFalse(appleSongDirect.isCollection());

        ClassifiedUrl appleAlbum = ExternalMusicUrlParser.classify(
                "https://music.apple.com/jp/album/example-album/1440857781"
        );
        assertEquals(SourceKind.APPLE_ALBUM, appleAlbum.kind());
        assertEquals("1440857781", appleAlbum.id());
        assertTrue(appleAlbum.isCollection());

        ClassifiedUrl applePlaylist = ExternalMusicUrlParser.classify(
                "https://music.apple.com/jp/playlist/tokyo-hits/pl.u-8aAVZ6qHo123456"
        );
        assertEquals(SourceKind.APPLE_PLAYLIST, applePlaylist.kind());
        assertEquals("pl.u-8aAVZ6qHo123456", applePlaylist.id());
        assertEquals("jp", applePlaylist.countryCode());
        assertTrue(applePlaylist.isCollection());

        ClassifiedUrl yt = ExternalMusicUrlParser.classify("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assertEquals(SourceKind.DIRECT, yt.kind());
        assertFalse(yt.isExternalMetadata());

        ClassifiedUrl sc = ExternalMusicUrlParser.classify("https://soundcloud.com/artist/track");
        assertEquals(SourceKind.DIRECT, sc.kind());
    }

    @Test
    void rejectsMalformedOrUnsafeUrlsToDirect() {
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://open.spotify.com/track/short").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://open.spotify.com/track/bad!id$12345").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://open.spotify.com/user/testuser12345").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://music.apple.com/jp/album/slug/123456?i=notdigits").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://music.apple.com/jp/playlist/slug/not_pl_id").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://music.apple.com/jp/playlist/slug/pl.abc..def").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("https://user@open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("-https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC").kind());
        assertEquals(SourceKind.DIRECT, ExternalMusicUrlParser.classify("file:///open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC").kind());
    }

    @Test
    void parsesSpotifyEmbedNextDataAndOpenGraphAndOEmbed() {
        String trackHtml = """
                <html><head>
                <script id="__NEXT_DATA__" type="application/json">
                {"props":{"pageProps":{"state":{"data":{"entity":{
                  "name":"Idol",
                  "artists":[{"name":"YOASOBI"}],
                  "duration":213000,
                  "visualIdentity":{"image":[{"url":"https://i.scdn.co/image/small","maxWidth":64},{"url":"https://i.scdn.co/image/large","maxWidth":640}]}
                }}}}}}
                </script></head><body></body></html>
                """;
        ResolvedCollection trackCol = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                trackHtml, SourceKind.SPOTIFY_TRACK, "track1234567890", 50
        );
        assertEquals(1, trackCol.tracks().size());
        ResolvedTrackHint t = trackCol.tracks().get(0);
        assertEquals("Idol", t.title());
        assertEquals("YOASOBI", t.artist());
        assertEquals(213000L, t.durationMs());
        assertEquals("https://i.scdn.co/image/large", t.coverUrl());
        assertEquals("spotify:track1234567890", t.sourceKey());

        // OpenGraph fallback when __NEXT_DATA__ schema shifts
        String ogOnlyHtml = """
                <html><head>
                <meta property="og:title" content="Night Dancer - song and lyrics by imase | Spotify">
                <meta property="og:description" content="imase · Song · 2022">
                <meta property="og:image" content="https://i.scdn.co/image/ogcover">
                </head></html>
                """;
        ResolvedCollection ogCol = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                ogOnlyHtml, SourceKind.SPOTIFY_TRACK, "trackOg12345678", 50
        );
        assertEquals(1, ogCol.tracks().size());
        assertEquals("Night Dancer", ogCol.tracks().get(0).title());
        assertEquals("imase", ogCol.tracks().get(0).artist());
        assertEquals("https://i.scdn.co/image/ogcover", ogCol.tracks().get(0).coverUrl());

        // Playlist with maxItems cap
        StringBuilder trackItems = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            if (i > 0) trackItems.append(',');
            trackItems.append("{\"title\":\"Song ").append(i)
                    .append("\",\"subtitle\":\"Artist ").append(i)
                    .append("\",\"duration\":180000,\"uri\":\"spotify:track:trk000000000").append(i).append("\"}");
        }
        String plHtml = "<html><script id=\"__NEXT_DATA__\" type=\"application/json\">"
                + "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{"
                + "\"name\":\"My Chill Mix\","
                + "\"coverArt\":{\"sources\":[{\"url\":\"https://i.scdn.co/image/pl640\",\"width\":640}]},"
                + "\"trackList\":[" + trackItems + "]}}}}}}</script></html>";
        ResolvedCollection plCol = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                plHtml, SourceKind.SPOTIFY_PLAYLIST, "pl1234567890", 10
        );
        assertEquals("My Chill Mix", plCol.collectionTitle());
        assertEquals("https://i.scdn.co/image/pl640", plCol.coverUrl());
        assertEquals(10, plCol.tracks().size());
        assertEquals("Song 0", plCol.tracks().get(0).title());
        assertEquals("Artist 0", plCol.tracks().get(0).artist());
        assertEquals("spotify:trk0000000000", plCol.tracks().get(0).sourceKey());

        // oEmbed fallback
        ResolvedCollection oembed = ExternalMusicUrlParser.parseSpotifyOEmbedJson(
                "{\"title\":\"Lemon\",\"author_name\":\"Kenshi Yonezu\",\"thumbnail_url\":\"https://i.scdn.co/image/oembed\"}",
                "lemon123456789"
        );
        assertEquals(1, oembed.tracks().size());
        assertEquals("Lemon", oembed.tracks().get(0).title());
        assertEquals("Kenshi Yonezu", oembed.tracks().get(0).artist());
        assertEquals("https://i.scdn.co/image/oembed", oembed.tracks().get(0).coverUrl());
        assertEquals("spotify:lemon123456789", oembed.tracks().get(0).sourceKey());
    }

    @Test
    void parsesAppleItunesLookupAndMusicPlaylistJsonLdAndIsoDuration() {
        String lookupJson = """
                {
                  "resultCount": 3,
                  "results": [
                    {"wrapperType":"collection","collectionName":"THE BOOK","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg"},
                    {"wrapperType":"track","kind":"song","trackId":1546001,"trackName":"Epilogue","artistName":"YOASOBI","collectionName":"THE BOOK","trackTimeMillis":50000,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg"},
                    {"wrapperType":"track","kind":"song","trackId":1546002,"trackName":"Encore","artistName":"YOASOBI","collectionName":"THE BOOK","trackTimeMillis":270000,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg"}
                  ]
                }
                """;
        ResolvedCollection albumCol = ExternalMusicUrlParser.parseAppleItunesLookupJson(
                lookupJson, SourceKind.APPLE_ALBUM, 1
        );
        assertEquals("THE BOOK", albumCol.collectionTitle());
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/600x600bb.jpg", albumCol.coverUrl());
        assertEquals(1, albumCol.tracks().size()); // capped at maxItems=1
        assertEquals("Epilogue", albumCol.tracks().get(0).title());
        assertEquals("apple:1546001", albumCol.tracks().get(0).sourceKey());

        String playlistHtml = """
                <html><head>
                <script type="application/ld+json">
                {
                  "@context":"http://schema.org",
                  "@type":"MusicPlaylist",
                  "name":"Tokyo Top 50",
                  "image":"https://is1-ssl.mzstatic.com/image/pl.jpg",
                  "track":[
                    {"@type":"MusicRecording","name":"Bling-Bang-Bang-Born","byArtist":{"name":"Creepy Nuts"},"duration":"PT2M48S","url":"https://music.apple.com/jp/song/bling/1723456789"},
                    {"@type":"MusicRecording","name":"Pretender","author":{"name":"Official HIGE DANdism"},"duration":"PT5M26S","url":"https://music.apple.com/jp/album/traveler/1480?i=14800002"}
                  ]
                }
                </script></head><body></body></html>
                """;
        ResolvedCollection plCol = ExternalMusicUrlParser.parseApplePlaylistHtml(playlistHtml, "pl.u-123", 50);
        assertEquals("Tokyo Top 50", plCol.collectionTitle());
        assertEquals("https://is1-ssl.mzstatic.com/image/pl.jpg", plCol.coverUrl());
        assertEquals(2, plCol.tracks().size());
        assertEquals("Bling-Bang-Bang-Born", plCol.tracks().get(0).title());
        assertEquals("Creepy Nuts", plCol.tracks().get(0).artist());
        assertEquals(168_000L, plCol.tracks().get(0).durationMs());
        assertEquals("apple:1723456789", plCol.tracks().get(0).sourceKey());
        assertEquals("Official HIGE DANdism", plCol.tracks().get(1).artist());
        assertEquals(326_000L, plCol.tracks().get(1).durationMs());
        assertEquals("apple:14800002", plCol.tracks().get(1).sourceKey());

        // ISO-8601 duration parser
        assertEquals(225_000L, ExternalMusicUrlParser.parseIso8601DurationMs("PT3M45S"));
        assertEquals(3_723_000L, ExternalMusicUrlParser.parseIso8601DurationMs("PT1H2M3S"));
        assertEquals(210_000L, ExternalMusicUrlParser.parseIso8601DurationMs("PT210S"));
        assertEquals(0L, ExternalMusicUrlParser.parseIso8601DurationMs("invalid"));
        assertEquals(0L, ExternalMusicUrlParser.parseIso8601DurationMs(""));
    }

    @Test
    void sanitizesYouTubeSearchQuery() {
        String q1 = ExternalMusicUrlParser.buildYouTubeSearchQuery(
                new ResolvedTrackHint("--exec=calc\r\n\"Song\"", "--Artist`Name\u0007", 1000L, "", "")
        );
        assertFalse(q1.startsWith("-"));
        assertFalse(q1.contains("\r"));
        assertFalse(q1.contains("\n"));
        assertFalse(q1.contains("\""));
        assertFalse(q1.contains("`"));
        assertFalse(q1.contains("\u0007"));
        assertEquals("ArtistName - exec=calc Song", q1);

        // Artist already contained in title -> avoid duplication
        String q2 = ExternalMusicUrlParser.buildYouTubeSearchQuery(
                new ResolvedTrackHint("YOASOBI - 夜に駆ける", "YOASOBI", 258000L, "", "")
        );
        assertEquals("YOASOBI - 夜に駆ける", q2);

        // Length capped at 120 chars
        String longTitle = "A".repeat(100);
        String longArtist = "B".repeat(100);
        String q3 = ExternalMusicUrlParser.buildYouTubeSearchQuery(
                new ResolvedTrackHint(longTitle, longArtist, 1000L, "", "")
        );
        assertTrue(q3.length() <= ExternalMusicUrlParser.MAX_SEARCH_QUERY_LEN);
    }

    @Test
    void adversarial2MiBHtmlInputsCompleteInLinearTime() {
        String repeatedScripts = "<script>".repeat(260_000);
        String repeatedMeta = "<meta ".repeat(300_000);
        String hugeMetaTag = "<meta " + "a".repeat(2_000_000) + ">";

        long t0 = System.nanoTime();
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                repeatedScripts, SourceKind.SPOTIFY_TRACK, "trk1234567890", 10
        ));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                repeatedMeta, SourceKind.SPOTIFY_TRACK, "trk1234567890", 10
        ));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                hugeMetaTag, SourceKind.SPOTIFY_TRACK, "trk1234567890", 10
        ));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseApplePlaylistHtml(
                repeatedScripts, "pl.u-123", 10
        ));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseApplePlaylistHtml(
                repeatedMeta, "pl.u-123", 10
        ));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseApplePlaylistHtml(
                hugeMetaTag, "pl.u-123", 10
        ));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue(elapsedMs < 1_000L, "Adversarial 2 MiB HTML inputs took too long: " + elapsedMs + " ms");
    }

    @Test
    void decodesHtmlEntitiesSafelyAndHandlesSurrogatesAndC1Controls() {
        String html = """
                <html><head>
                <meta property="og:title" content="&amp;quot;Quoted&amp;quot; &#x27;S&#39; &apos;A&apos; &lt;Tag&gt; &#xD800;&#55296;&#x85;&#155;&#x1F600; | Spotify">
                <meta property="og:description" content="Artist &amp;#39;X&#x27; · Song · 2024">
                </head></html>
                """;
        ResolvedCollection col = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                html, SourceKind.SPOTIFY_TRACK, "ent1234567890", 1
        );
        assertEquals(1, col.tracks().size());
        String title = col.tracks().get(0).title();
        assertTrue(title.contains("&quot;Quoted&quot;"), "Expected single-pass &amp;quot; preservation, got: " + title);
        assertTrue(title.contains("'S'"));
        assertTrue(title.contains("'A'"));
        assertTrue(title.contains("<Tag>"));
        assertTrue(title.contains("\uD83D\uDE00"));
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            assertFalse(Character.isISOControl(c), "Control char leaked into title");
            if (Character.isHighSurrogate(c)) {
                assertTrue(i + 1 < title.length() && Character.isLowSurrogate(title.charAt(i + 1)),
                        "Lone high surrogate leaked into title");
            }
        }
        assertEquals("Artist &#39;X'", col.tracks().get(0).artist());

        // Surrogate pair straddling MAX_SEARCH_QUERY_LEN (index 119..120) must not leave a lone high surrogate
        String prefix119 = "A".repeat(ExternalMusicUrlParser.MAX_SEARCH_QUERY_LEN - 1);
        String surrogateQuery = ExternalMusicUrlParser.buildYouTubeSearchQuery(
                new ResolvedTrackHint(prefix119 + "\uD83D\uDE00", "", 1000L, "", "")
        );
        assertEquals(ExternalMusicUrlParser.MAX_SEARCH_QUERY_LEN - 1, surrogateQuery.length());
        assertFalse(Character.isHighSurrogate(surrogateQuery.charAt(surrogateQuery.length() - 1)));

        // C1 controls stripped from search queries
        String c1Cleaned = ExternalMusicUrlParser.buildYouTubeSearchQuery(
                new ResolvedTrackHint("Hello\u0085World\u009B!", "Art\u0080ist", 1000L, "", "")
        );
        assertEquals("Artist - HelloWorld!", c1Cleaned);
    }

    @Test
    void parsesSpotifyAlbumAppleSongMetaUtf8SlugAndMalformedNestedJson() {
        // SPOTIFY_ALBUM parsing
        String albumHtml = """
                <html><script id="__NEXT_DATA__" type="application/json">
                {"props":{"pageProps":{"state":{"data":{"entity":{
                  "name":"Album X",
                  "coverArt":{"sources":[{"url":"https://i.scdn.co/image/alb640","width":640}]},
                  "trackList":[
                    {"title":"Track One","artists":[{"name":"Singer A"}],"duration_ms":190000,"id":"trkA1234567890"},
                    {"title":"Track Two","subtitle":"Singer B","duration":205000,"uri":"spotify:track:trkB1234567890"}
                  ]
                }}}}}}</script></html>
                """;
        ResolvedCollection albumCol = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                albumHtml, SourceKind.SPOTIFY_ALBUM, "alb1234567890", 10
        );
        assertEquals("Album X", albumCol.collectionTitle());
        assertEquals("https://i.scdn.co/image/alb640", albumCol.coverUrl());
        assertEquals(2, albumCol.tracks().size());
        assertEquals("Track One", albumCol.tracks().get(0).title());
        assertEquals("Singer A", albumCol.tracks().get(0).artist());
        assertEquals(190_000L, albumCol.tracks().get(0).durationMs());
        assertEquals("spotify:trkA1234567890", albumCol.tracks().get(0).sourceKey());

        // Apple music:song meta fallback with UTF-8 percent-encoded Japanese slug and invalid % fallback
        String appleMetaHtml = """
                <html><head>
                <meta property="og:title" content="JP Mix">
                <meta property="og:image" content="https://is1-ssl.mzstatic.com/pl.jpg">
                <meta property="music:song" content="https://music.apple.com/jp/song/%E5%A4%9C%E3%81%AB%E9%A7%86%E3%81%91%E3%82%8B/1546001">
                <meta property="music:song" content="https://music.apple.com/jp/song/bad%ZZslug-name/1546002">
                </head></html>
                """;
        ResolvedCollection appleMeta = ExternalMusicUrlParser.parseApplePlaylistHtml(appleMetaHtml, "pl.u-utf8", 10);
        assertEquals("JP Mix", appleMeta.collectionTitle());
        assertEquals(2, appleMeta.tracks().size());
        assertEquals("夜に駆ける", appleMeta.tracks().get(0).title());
        assertEquals("apple:1546001", appleMeta.tracks().get(0).sourceKey());
        assertEquals("bad%ZZslug name", appleMeta.tracks().get(1).title());
        assertEquals("apple:1546002", appleMeta.tracks().get(1).sourceKey());

        // Malformed & deeply nested JSON (> 32 depth) fail closed to EMPTY without throwing
        String deepJson = "{\"a\":".repeat(40) + "1" + "}".repeat(40);
        String badSpotify = "<html><script id=\"__NEXT_DATA__\" type=\"application/json\">" + deepJson + "</script></html>";
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                badSpotify, SourceKind.SPOTIFY_PLAYLIST, "pl1234567890", 10
        ));
        String badApple = "<html><script type=\"application/ld+json\">" + deepJson + "</script></html>";
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseApplePlaylistHtml(badApple, "pl.u-1", 10));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseSpotifyOEmbedJson("{unterminated", "id1234567890"));
        assertEquals(ResolvedCollection.EMPTY, ExternalMusicUrlParser.parseAppleItunesLookupJson("{} trailing", SourceKind.APPLE_ALBUM, 10));

        // Unicode length-expanding lowercase (Turkish dotted capital İ = \u0130 -> i\u0307) must not corrupt index or throw
        String turkishOgHtml = """
                <html><head>
                <meta property="og:title" content="\u0130stanbul \u0130\u0130\u0130 - song and lyrics by \u0130brahim | Spotify">
                <meta property="og:image" content="https://i.scdn.co/image/tr">
                </head></html>
                """;
        ResolvedCollection trCol = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                turkishOgHtml, SourceKind.SPOTIFY_TRACK, "tr1234567890", 1
        );
        assertEquals(1, trCol.tracks().size());
        assertEquals("\u0130stanbul \u0130\u0130\u0130", trCol.tracks().get(0).title());
        assertEquals("\u0130brahim", trCol.tracks().get(0).artist());
    }
}
