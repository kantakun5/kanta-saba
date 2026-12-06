package dev.fugu.jukebox.core.ingest;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.OAuthTokenResult;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistSummary;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistTrackItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogSearchModelsTest {
    @Test
    void pkceS256MatchesRfc7636Vector() {
        // RFC 7636 Appendix B test vector
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
        assertEquals(expected, CatalogSearchModels.computeS256Challenge(verifier));
        assertEquals(43, CatalogSearchModels.generateCodeVerifier().length());
        assertEquals(32, CatalogSearchModels.generateStateToken().length());
    }

    @Test
    void thumbnailAllowlistAcceptsKnownCdnsAndRejectsSsrfTargets() {
        assertTrue(CatalogSearchModels.isAllowedThumbUrl("https://is1-ssl.mzstatic.com/image/thumb/Music126/v4/aa/bb/200x200bb.jpg"));
        assertTrue(CatalogSearchModels.isAllowedThumbUrl("https://i.ytimg.com/vi/aBkTkxKDduc/mqdefault.jpg"));
        assertTrue(CatalogSearchModels.isAllowedThumbUrl("https://i.scdn.co/image/ab67616d0000b2731234"));
        assertTrue(CatalogSearchModels.isAllowedThumbUrl("https://image-cdn-ak.spotifycdn.com/image/ab67706c0000da84"));
        assertTrue(CatalogSearchModels.isAllowedThumbUrl("https://yt3.ggpht.com/abc123"));

        assertFalse(CatalogSearchModels.isAllowedThumbUrl("http://i.ytimg.com/vi/aBkTkxKDduc/mqdefault.jpg"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://127.0.0.1/a.png"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://[::1]/a.png"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://localhost/a.png"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://user:pass@i.ytimg.com/a.jpg"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://i.ytimg.com:8443/a.jpg"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://evil.example.com/mzstatic.com/a.jpg"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("https://evilmzstatic.com/a.jpg"));
        assertFalse(CatalogSearchModels.isAllowedThumbUrl("-https://i.ytimg.com/a.jpg"));
    }

    @Test
    void sanitizeSearchQueryStripsControlCharsAndLeadingHyphens() {
        assertEquals("C418 Sweden", CatalogSearchModels.sanitizeSearchQuery("  --  C418\t\"Sweden\"\n"));
        assertEquals("", CatalogSearchModels.sanitizeSearchQuery("---   \r\n"));
        String longInput = "あ".repeat(150);
        assertEquals(100, CatalogSearchModels.sanitizeSearchQuery(longInput).length());
    }

    @Test
    void parseItunesSearchJsonExtractsTracksAndUpgradesArtwork() {
        String json = """
                {
                  "resultCount": 2,
                  "results": [
                    {
                      "wrapperType": "track",
                      "trackId": 424968468,
                      "trackName": "Sweden",
                      "artistName": "C418",
                      "collectionName": "Minecraft - Volume Alpha",
                      "trackTimeMillis": 215613,
                      "trackViewUrl": "https://music.apple.com/jp/album/sweden/424968465?i=424968468",
                      "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/11/22/100x100bb.jpg"
                    },
                    {
                      "wrapperType": "track",
                      "trackId": 424968470,
                      "trackName": "Subwoofer Lullaby",
                      "artistName": "C418",
                      "collectionName": "Minecraft - Volume Alpha",
                      "trackTimeMillis": 208547,
                      "trackViewUrl": "https://music.apple.com/jp/album/subwoofer-lullaby/424968465?i=424968470",
                      "artworkUrl100": "https://evil.invalid/hack.jpg"
                    }
                  ]
                }
                """;
        List<CatalogSearchItem> items = CatalogSearchModels.parseItunesSearchJson(json, 10);
        assertEquals(2, items.size());
        assertEquals(SearchSource.APPLE, items.get(0).source());
        assertEquals("Sweden", items.get(0).title());
        assertEquals("C418", items.get(0).artist());
        assertEquals(215613L, items.get(0).durationMs());
        assertEquals("apple:424968468", items.get(0).sourceKey());
        assertTrue(items.get(0).coverUrl().endsWith("/200x200bb.jpg"));
        assertEquals("", items.get(1).coverUrl());
    }

    @Test
    void parseYouTubeFlatSearchNdjsonFiltersLiveAndOverlong() {
        String ndjson = String.join("\n",
                "{\"id\":\"aBkTkxKDduc\",\"title\":\"C418 - Sweden\",\"uploader\":\"C418\",\"duration\":216,\"is_live\":false,\"thumbnails\":[{\"url\":\"https://i.ytimg.com/vi/aBkTkxKDduc/mqdefault.jpg\"}]}",
                "{\"id\":\"live1234567\",\"title\":\"Live Radio\",\"uploader\":\"Radio\",\"duration\":120,\"is_live\":true}",
                "{\"id\":\"long1234567\",\"title\":\"10 Hours\",\"uploader\":\"Loop\",\"duration\":36000,\"is_live\":false}",
                "{\"id\":\"badid\",\"title\":\"Invalid\",\"duration\":100}",
                "{\"id\":\"_3ngiSxKCHs\",\"title\":\"Subwoofer Lullaby\",\"channel\":\"C418 - Topic\",\"duration\":208}"
        );
        List<CatalogSearchItem> items = CatalogSearchModels.parseYouTubeFlatSearchNdjson(ndjson, 8, 900);
        assertEquals(2, items.size());
        assertEquals("yt:aBkTkxKDduc", items.get(0).sourceKey());
        assertEquals("https://www.youtube.com/watch?v=aBkTkxKDduc", items.get(0).url());
        assertEquals(216_000L, items.get(0).durationMs());
        assertEquals("https://i.ytimg.com/vi/_3ngiSxKCHs/hqdefault.jpg", items.get(1).coverUrl());
    }

    @Test
    void parseSpotifyPlaylistsTracksAndSearch() {
        assertEquals("FuguPlayer", CatalogSearchModels.parseSpotifyMeJson("{\"display_name\":\"FuguPlayer\",\"id\":\"u1\"}"));

        String playlistsJson = """
                {"items":[{"id":"pl123","name":"作業用BGM","images":[{"url":"https://i.scdn.co/image/abc","width":300}],"tracks":{"total":12},"external_urls":{"spotify":"https://open.spotify.com/playlist/pl123"}}]}
                """;
        List<PlaylistSummary> pls = CatalogSearchModels.parseSpotifyPlaylistsJson(playlistsJson, 20);
        assertEquals(1, pls.size());
        assertEquals(SubscriptionProvider.SPOTIFY, pls.get(0).provider());
        assertEquals("作業用BGM", pls.get(0).title());
        assertEquals(12, pls.get(0).trackCount());

        String tracksJson = """
                {"items":[
                  {"track":{"id":"t1","name":"夜に駆ける","artists":[{"name":"YOASOBI"}],"album":{"name":"THE BOOK","images":[{"url":"https://i.scdn.co/image/xyz","width":300}]},"duration_ms":261000,"external_urls":{"spotify":"https://open.spotify.com/track/t1"}}},
                  {"track":{"id":"local1","name":"Local","is_local":true}}
                ]}
                """;
        List<PlaylistTrackItem> tracks = CatalogSearchModels.parseSpotifyTracksJson(tracksJson, 20);
        assertEquals(1, tracks.size());
        assertEquals("夜に駆ける", tracks.get(0).title());
        assertEquals("YOASOBI", tracks.get(0).artist());
        assertEquals("spotify:t1", tracks.get(0).sourceKey());

        String searchJson = "{\"tracks\":" + tracksJson.replace("\"track\":{", "{").replace("},\n                  {", ",{") + "}";
        List<CatalogSearchItem> searchHits = CatalogSearchModels.parseSpotifySearchJson(
                "{\"tracks\":{\"items\":[{\"id\":\"t1\",\"name\":\"夜に駆ける\",\"artists\":[{\"name\":\"YOASOBI\"}],\"duration_ms\":261000}]}}",
                5
        );
        assertEquals(1, searchHits.size());
        assertEquals(SearchSource.SPOTIFY, searchHits.get(0).source());
    }

    @Test
    void parseYouTubeAndAppleMusicKitResponses() {
        assertEquals("MyChannel", CatalogSearchModels.parseYouTubeChannelTitleJson(
                "{\"items\":[{\"snippet\":{\"title\":\"MyChannel\"}}]}"
        ));
        List<PlaylistSummary> ytPls = CatalogSearchModels.parseYouTubePlaylistsJson(
                "{\"items\":[{\"id\":\"PL12345\",\"snippet\":{\"title\":\"お気に入り\",\"thumbnails\":{\"medium\":{\"url\":\"https://i.ytimg.com/vi/aBkTkxKDduc/mqdefault.jpg\"}}},\"contentDetails\":{\"itemCount\":5}}]}",
                10
        );
        assertEquals(1, ytPls.size());
        assertEquals(SubscriptionProvider.YOUTUBE, ytPls.get(0).provider());

        List<PlaylistTrackItem> ytItems = CatalogSearchModels.parseYouTubePlaylistItemsJson(
                "{\"items\":[{\"snippet\":{\"title\":\"Deleted video\",\"resourceId\":{\"videoId\":\"aBkTkxKDduc\"}}},{\"snippet\":{\"title\":\"Firebugs\",\"videoOwnerChannelTitle\":\"Lena Raine\",\"resourceId\":{\"videoId\":\"aBkTkxKDduc\"}}}]}",
                10
        );
        assertEquals(1, ytItems.size());
        assertEquals("Firebugs", ytItems.get(0).title());
        assertEquals("https://www.youtube.com/watch?v=aBkTkxKDduc", ytItems.get(0).url());

        List<PlaylistSummary> applePls = CatalogSearchModels.parseAppleMusicKitPlaylistsJson(
                "{\"data\":[{\"id\":\"p.abc\",\"attributes\":{\"name\":\"マイプレイリスト\",\"artwork\":{\"url\":\"https://is1-ssl.mzstatic.com/image/thumb/a/{w}x{h}bb.jpg\"}}}]}",
                10
        );
        assertEquals(1, applePls.size());
        assertTrue(applePls.get(0).coverUrl().contains("200x200"));

        List<PlaylistTrackItem> appleTracks = CatalogSearchModels.parseAppleMusicKitTracksJson(
                "{\"data\":[{\"id\":\"i.999\",\"attributes\":{\"name\":\"Aerie\",\"artistName\":\"Lena Raine\",\"albumName\":\"Wild Update\",\"durationInMillis\":296000,\"artwork\":{\"url\":\"https://is1-ssl.mzstatic.com/image/thumb/a/{w}x{h}bb.jpg\"}}}]}",
                10
        );
        assertEquals(1, appleTracks.size());
        assertEquals("Aerie", appleTracks.get(0).title());
        assertEquals(296000L, appleTracks.get(0).durationMs());
    }

    @Test
    void oauthTokenParserAndProtocolRoundTripWork() {
        OAuthTokenResult ok = CatalogSearchModels.parseOAuthTokenResponse(
                "{\"access_token\":\"tok1\",\"refresh_token\":\"ref1\",\"expires_in\":3600}"
        );
        assertTrue(ok.ok());
        assertEquals("tok1", ok.accessToken());
        assertEquals("ref1", ok.refreshToken());
        assertEquals(3600L, ok.expiresInSec());
        assertFalse(ok.toString().contains("tok1"));
        assertFalse(ok.toString().contains("ref1"));

        OAuthTokenResult err = CatalogSearchModels.parseOAuthTokenResponse("{\"error\":\"invalid_grant\"}");
        assertFalse(err.ok());

        CatalogSearchItem item = new CatalogSearchItem(
                SearchSource.APPLE,
                "Sweden",
                "C418",
                "Minecraft - Volume Alpha",
                215613L,
                "https://music.apple.com/jp/album/sweden/424968465?i=424968468",
                "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/11/22/200x200bb.jpg",
                "apple:424968468"
        );
        byte[] encoded = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_SEARCH_RESULTS,
                Map.of("requestId", "req1", "source", "APPLE", "items", List.of(JukeboxProtocol.catalogSearchItemToMap(item)))
        );
        JukeboxProtocol.Envelope decoded = JukeboxProtocol.decodeEnvelope(encoded);
        assertEquals(JukeboxProtocol.OP_SEARCH_RESULTS, decoded.op());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawItems = (List<Map<String, Object>>) decoded.payload().get("items");
        CatalogSearchItem roundTripped = JukeboxProtocol.catalogSearchItemFromMap(rawItems.get(0));
        assertEquals(item, roundTripped);
    }

    @Test
    void deeplyNestedOrMalformedJsonReturnsEmptySafely() {
        String deep = "{\"a\":".repeat(40) + "1" + "}".repeat(40);
        assertTrue(CatalogSearchModels.parseItunesSearchJson(deep, 10).isEmpty());
        assertTrue(CatalogSearchModels.parseItunesSearchJson("{broken", 10).isEmpty());
        assertTrue(CatalogSearchModels.parseYouTubeFlatSearchNdjson("not json\n{bad", 10, 600).isEmpty());
    }

    @Test
    void youtubeThumbParserSkipsWebpAndSignedSqpForImageIoCompatibility() {
        String ndjson = "{\"id\":\"aBkTkxKDduc\",\"title\":\"Sweden\",\"channel\":\"C418\",\"duration\":215,"
                + "\"thumbnails\":[{\"url\":\"https://i.ytimg.com/vi/aBkTkxKDduc/hq720.jpg?sqp=-oaymwE2CNAFEJQDSFXyq4qpAygIARUAAIhCGAFwAcABBvABAfgB_gmAAtAFigIMCAAQARg4IGUoHTAP&rs=AOn4CLAG\"},"
                + "{\"url\":\"https://i.ytimg.com/vi_webp/aBkTkxKDduc/maxresdefault.webp\"}]}\n";
        List<CatalogSearchItem> items = CatalogSearchModels.parseYouTubeFlatSearchNdjson(ndjson, 5, 600);
        assertEquals(1, items.size());
        assertEquals("https://i.ytimg.com/vi/aBkTkxKDduc/hqdefault.jpg", items.get(0).coverUrl());
    }
}
