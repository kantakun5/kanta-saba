package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.fabric.jukebox.JukeboxOAuthLoopbackServer.CallbackResult;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionClient.HttpTextResponse;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore.ProviderAccount;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore.SavedBookmark;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistTrackItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JukeboxSubscriptionAndSearchClientTest {

    @Test
    void storePersistsAtomicallyRedactsSecretsAndKeepsConfigOnDisconnect(@TempDir Path dir) {
        Path file = dir.resolve("jukebox-subscriptions.json");
        JukeboxSubscriptionStore store = new JukeboxSubscriptionStore(file);

        ProviderAccount sp = ProviderAccount.empty(SubscriptionProvider.SPOTIFY)
                .withClientId("cid-spotify-123")
                .withOAuthTokens("secret-access-token", "secret-refresh-token", 9999999999L, "Mori");
        assertFalse(sp.toString().contains("secret-access-token"));
        assertFalse(sp.toString().contains("secret-refresh-token"));
        assertTrue(sp.isConnected());

        store.updateAccount(sp);
        store.upsertBookmark(new SavedBookmark(
                "bm1",
                SubscriptionProvider.APPLE_MUSIC,
                "Minecraft OST",
                "https://music.apple.com/jp/album/minecraft/424968465",
                "https://is1-ssl.mzstatic.com/image/thumb/a/200x200bb.jpg",
                24,
                1700000000L));

        // Reload in fresh instance
        JukeboxSubscriptionStore reloaded = new JukeboxSubscriptionStore(file);
        reloaded.loadQuietly();
        ProviderAccount loadedSp = reloaded.account(SubscriptionProvider.SPOTIFY);
        assertEquals("cid-spotify-123", loadedSp.clientId());
        assertEquals("secret-access-token", loadedSp.accessToken());
        assertEquals("Mori", loadedSp.displayName());
        assertEquals(1, reloaded.bookmarksFor(SubscriptionProvider.APPLE_MUSIC).size());

        // Disconnect clears tokens but preserves clientId
        reloaded.disconnect(SubscriptionProvider.SPOTIFY);
        ProviderAccount afterDisc = reloaded.account(SubscriptionProvider.SPOTIFY);
        assertFalse(afterDisc.isConnected());
        assertEquals("cid-spotify-123", afterDisc.clientId());
        assertEquals("", afterDisc.accessToken());
    }

    @Test
    void oauthLoopbackServerRejectsForgedStateAndAcceptsMatchingState() throws Exception {
        String state = "valid_state_token_1234567890";
        HttpClient http = HttpClient.newHttpClient();
        try (JukeboxOAuthLoopbackServer srv = JukeboxOAuthLoopbackServer.startOAuthCallback(state, Duration.ofSeconds(15))) {
            // 1. Mismatched state gets HTTP 403 and does not resolve future
            HttpResponse<String> bad = http.send(
                    HttpRequest.newBuilder(URI.create(srv.oauthRedirectUri() + "?code=forged&state=wrong")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, bad.statusCode());
            assertFalse(srv.resultFuture().isDone());

            // 2. Valid state gets HTTP 200 and resolves with code
            HttpResponse<String> ok = http.send(
                    HttpRequest.newBuilder(URI.create(srv.oauthRedirectUri() + "?code=real_code_777&state=" + state)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode());
            CallbackResult res = srv.resultFuture().get(5, TimeUnit.SECONDS);
            assertTrue(res.ok());
            assertEquals("real_code_777", res.code());
        }
    }

    @Test
    void appleMusicKitLoopbackServerValidatesStateAndReturnsUserToken() throws Exception {
        String state = "apple_state_token_abcdef1234";
        String devJwt = "eyJhbGciOiJFUzI1NiJ9.eyJpc3MiOiJURVNUIn0.signature1234567890";
        HttpClient http = HttpClient.newHttpClient();
        try (JukeboxOAuthLoopbackServer srv = JukeboxOAuthLoopbackServer.startAppleMusicKit(devJwt, state, Duration.ofSeconds(15))) {
            HttpResponse<String> page = http.send(
                    HttpRequest.newBuilder(URI.create(srv.appleLoginUrl())).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("musickit.js"));

            HttpResponse<String> forgedPost = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + srv.port() + "/apple-callback"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"bad\",\"musicUserToken\":\"x\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, forgedPost.statusCode());
            assertFalse(srv.resultFuture().isDone());

            HttpResponse<String> okPost = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + srv.port() + "/apple-callback"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"" + state + "\",\"musicUserToken\":\"mut_abc_999\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okPost.statusCode());
            CallbackResult res = srv.resultFuture().get(5, TimeUnit.SECONDS);
            assertTrue(res.ok());
            assertEquals("mut_abc_999", res.musicUserToken());
        }
    }

    @Test
    void subscriptionClientResolvesAppleBookmarkAndSpotifySearchSafely(@TempDir Path dir) throws Exception {
        assertNull(JukeboxSubscriptionClient.validateAllowedApiUri("http://api.spotify.com/v1/me"));
        assertNull(JukeboxSubscriptionClient.validateAllowedApiUri("https://127.0.0.1/v1/me"));
        assertNull(JukeboxSubscriptionClient.validateAllowedApiUri("https://api.spotify.com:8443/v1/me"));
        assertNotNull(JukeboxSubscriptionClient.validateAllowedApiUri("https://itunes.apple.com/lookup?id=123"));

        JukeboxSubscriptionStore store = new JukeboxSubscriptionStore(dir.resolve("subs.json"));
        store.updateAccount(ProviderAccount.empty(SubscriptionProvider.SPOTIFY)
                .withClientId("cid")
                .withOAuthTokens("sp-tok", "sp-ref", (System.currentTimeMillis() / 1000L) + 3600L, "UserA"));

        String itunesAlbumJson = """
                {
                  "resultCount": 2,
                  "results": [
                    {"wrapperType": "collection", "collectionName": "Wild Update EP", "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg"},
                    {"wrapperType": "track", "kind": "song", "trackId": 16210001, "trackName": "Firebugs", "artistName": "Lena Raine", "trackTimeMillis": 312000, "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg"}
                  ]
                }
                """;
        String spSearchJson = "{\"tracks\":{\"items\":[{\"id\":\"t9\",\"name\":\"Sweden\",\"artists\":[{\"name\":\"C418\"}],\"duration_ms\":215000}]}}";

        try (JukeboxSubscriptionClient client = new JukeboxSubscriptionClient(store, (method, uri, headers, body) -> {
            if ("itunes.apple.com".equals(uri.getHost())) {
                return new HttpTextResponse(200, "", itunesAlbumJson);
            }
            if ("api.spotify.com".equals(uri.getHost()) && uri.getPath().equals("/v1/search")) {
                return new HttpTextResponse(200, "", spSearchJson);
            }
            return new HttpTextResponse(404, "", "");
        })) {
            boolean ok = client.addBookmarkFromUrl(
                    SubscriptionProvider.APPLE_MUSIC,
                    "https://music.apple.com/jp/album/minecraft-the-wild-update/16210000").get(5, TimeUnit.SECONDS);
            assertTrue(ok);
            var st = client.state(SubscriptionProvider.APPLE_MUSIC);
            assertEquals(1, st.playlists().size());
            assertEquals("Wild Update EP", st.playlists().get(0).title());

            List<PlaylistTrackItem> tracks = client.openPlaylist(SubscriptionProvider.APPLE_MUSIC, st.playlists().get(0))
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, tracks.size());
            assertEquals("Firebugs", tracks.get(0).title());

            var spState = client.searchSpotifyCatalog("Sweden", 5).get(5, TimeUnit.SECONDS);
            assertEquals("", spState.error());
            assertEquals(1, spState.items().size());
            assertEquals(SearchSource.SPOTIFY, spState.items().get(0).source());
        }
    }

    @Test
    void clientStateHandlesSearchResultsIgnoresStaleAndParsesDiscoverTab() {
        assertEquals(4, JukeboxWireHelpers.parseTab("discover"));
        assertEquals(4, JukeboxWireHelpers.parseTab("search"));
        assertEquals(4, JukeboxWireHelpers.parseTab("sub"));

        JukeboxClientState state = new JukeboxClientState();
        state.markSearchInFlight("req-2", SearchSource.APPLE, "C418");
        assertTrue(state.searchResults().searching());

        // Stale req-1 response must be ignored
        CatalogSearchItem staleItem = new CatalogSearchItem(
                SearchSource.APPLE, "Old", "Artist", "", 1000L, "", "", "apple:1");
        byte[] staleFrame = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_SEARCH_RESULTS,
                Map.of("requestId", "req-1", "source", "APPLE", "query", "Old",
                        "items", List.of(JukeboxProtocol.catalogSearchItemToMap(staleItem))));
        state.handleS2cBytes(staleFrame, 1000L);
        assertTrue(state.searchResults().searching());

        // Matching req-2 response updates state
        CatalogSearchItem freshItem = new CatalogSearchItem(
                SearchSource.APPLE, "Sweden", "C418", "Vol Alpha", 215000L,
                "https://music.apple.com/jp/album/sweden/424968465?i=424968468",
                "https://is1-ssl.mzstatic.com/image/thumb/a/200x200bb.jpg", "apple:424968468");
        byte[] freshFrame = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_SEARCH_RESULTS,
                Map.of("requestId", "req-2", "source", "APPLE", "query", "C418",
                        "items", List.of(JukeboxProtocol.catalogSearchItemToMap(freshItem))));
        state.handleS2cBytes(freshFrame, 2000L);
        assertFalse(state.searchResults().searching());
        assertEquals(1, state.searchResults().items().size());
        assertEquals("Sweden", state.searchResults().items().get(0).title());

        state.onDisconnect();
        assertTrue(state.searchResults().items().isEmpty());
    }

    @Test
    void crossHostAuthRedirectIsBlockedAndSecretsAreMasked(@TempDir Path dir) throws Exception {
        assertFalse(CallbackResult.oauthCode("secret_code_123").toString().contains("secret_code_123"));
        assertFalse(CallbackResult.appleUserToken("secret_mut_456").toString().contains("secret_mut_456"));
        assertThrows(IllegalArgumentException.class, () ->
                JukeboxOAuthLoopbackServer.startOAuthCallback("bad'state;alert(1)", java.time.Duration.ofSeconds(5)));

        JukeboxSubscriptionStore store = new JukeboxSubscriptionStore(dir.resolve("subs.json"));
        try (JukeboxSubscriptionClient client = new JukeboxSubscriptionClient(store, (method, uri, headers, body) -> {
            if ("api.spotify.com".equals(uri.getHost())) {
                return new HttpTextResponse(302, "https://itunes.apple.com/evil", "");
            }
            return new HttpTextResponse(200, "", "leaked");
        })) {
            // Authenticated cross-host redirect must be refused (return null)
            HttpTextResponse blocked = client.sendAllowlisted(
                    "GET", "https://api.spotify.com/v1/me",
                    Map.of("Authorization", "Bearer top_secret_tok"), null);
            assertNull(blocked);

            // Malformed Location header must return null cleanly without throwing
            JukeboxSubscriptionClient badLocClient = new JukeboxSubscriptionClient(store, (m, u, h, b) ->
                    new HttpTextResponse(302, "http://[::1:bad", ""));
            try (badLocClient) {
                assertNull(badLocClient.sendAllowlisted("GET", "https://itunes.apple.com/lookup", Map.of(), null));
            }
        }
    }

    @Test
    void cancelActiveAuthAndCloseOpenedPlaylistDiscardStaleCompletions(@TempDir Path dir) throws Exception {
        JukeboxSubscriptionStore store = new JukeboxSubscriptionStore(dir.resolve("subs.json"));
        store.updateAccount(ProviderAccount.empty(SubscriptionProvider.SPOTIFY).withClientId("cid-test"));
        java.util.concurrent.CountDownLatch releaseTracks = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch startedTracks = new java.util.concurrent.CountDownLatch(1);

        try (JukeboxSubscriptionClient client = new JukeboxSubscriptionClient(store, (m, u, h, b) -> {
            startedTracks.countDown();
            releaseTracks.await(3, TimeUnit.SECONDS);
            return new HttpTextResponse(200, "",
                    "{\"items\":[{\"track\":{\"id\":\"t1\",\"name\":\"Late\",\"artists\":[{\"name\":\"A\"}],\"duration_ms\":1000}}]}");
        })) {
            // 1. Start browser login and cancel immediately
            client.startBrowserLogin(SubscriptionProvider.SPOTIFY, url -> {});
            assertTrue(client.isAuthPending(SubscriptionProvider.SPOTIFY));
            client.cancelActiveAuth(SubscriptionProvider.SPOTIFY);
            assertFalse(client.isAuthPending(SubscriptionProvider.SPOTIFY));
            assertFalse(client.state(SubscriptionProvider.SPOTIFY).loading());

            // 2. Open playlist then close before async response arrives -> stale response must NOT reopen
            var pl = new dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistSummary(
                    "pl1", SubscriptionProvider.SPOTIFY, "MyPL", "", 1, "", false);
            var fut = client.openPlaylist(SubscriptionProvider.SPOTIFY, pl);
            assertTrue(startedTracks.await(3, TimeUnit.SECONDS));
            client.closeOpenedPlaylist(SubscriptionProvider.SPOTIFY);
            assertNull(client.state(SubscriptionProvider.SPOTIFY).openedPlaylist());
            releaseTracks.countDown();
            fut.get(5, TimeUnit.SECONDS);
            assertNull(client.state(SubscriptionProvider.SPOTIFY).openedPlaylist());
        }
    }
}
