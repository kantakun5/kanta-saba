package dev.fugu.companion.fabric.jukebox;

import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore.ProviderAccount;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore.SavedBookmark;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.OAuthTokenResult;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistSummary;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistTrackItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ClassifiedUrl;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedCollection;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedTrackHint;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.SourceKind;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Pure-Java asynchronous client for per-user local music subscriptions (Apple Music free bookmarks
 * + Apple MusicKit / Spotify OAuth PKCE / YouTube OAuth PKCE).
 *
 * <p>SECURITY: All tokens stay strictly inside local memory & {@link JukeboxSubscriptionStore}.
 * Every outbound HTTP request uses HTTPS:443 with an exact host allowlist, {@code Redirect.NEVER}
 * with manual allowlisted redirects (&lt;= 2 hops), and a strict 2 MiB response cap.
 */
public final class JukeboxSubscriptionClient implements AutoCloseable {
    public static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 2;
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(15);
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Set<String> ALLOWED_API_HOSTS = Set.of(
            "accounts.spotify.com",
            "api.spotify.com",
            "open.spotify.com",
            "oauth2.googleapis.com",
            "www.googleapis.com",
            "api.music.apple.com",
            "music.apple.com",
            "itunes.apple.com"
    );

    public record ProviderUiState(
            boolean loading,
            String statusMessage,
            List<PlaylistSummary> playlists,
            PlaylistSummary openedPlaylist,
            List<PlaylistTrackItem> openedTracks,
            boolean loadingTracks) {
        public static final ProviderUiState EMPTY =
                new ProviderUiState(false, "", List.of(), null, List.of(), false);
    }

    public record SpotifySearchState(
            boolean searching,
            String query,
            List<CatalogSearchItem> items,
            String error) {
        public static final SpotifySearchState EMPTY = new SpotifySearchState(false, "", List.of(), "");
    }

    public record HttpTextResponse(int statusCode, String locationHeader, String body) {}

    @FunctionalInterface
    interface HttpTransport {
        HttpTextResponse send(String method, URI uri, Map<String, String> headers, String formBody)
                throws IOException, InterruptedException;
    }

    private final JukeboxSubscriptionStore store;
    private final HttpClient ownedHttpClient;
    private final HttpTransport transport;
    private final ExecutorService executor;
    private final AtomicInteger threadCounter = new AtomicInteger(1);
    private final AtomicReference<JukeboxOAuthLoopbackServer> activeAuthServer = new AtomicReference<>();
    private final AtomicReference<SubscriptionProvider> activeAuthProvider = new AtomicReference<>();
    private final EnumMap<SubscriptionProvider, Object> refreshLocks = new EnumMap<>(SubscriptionProvider.class);
    private final EnumMap<SubscriptionProvider, AtomicLong> playlistsGen = new EnumMap<>(SubscriptionProvider.class);
    private final EnumMap<SubscriptionProvider, AtomicLong> tracksGen = new EnumMap<>(SubscriptionProvider.class);

    private final EnumMap<SubscriptionProvider, ProviderUiState> providerStates =
            new EnumMap<>(SubscriptionProvider.class);
    private final ConcurrentHashMap<String, List<PlaylistTrackItem>> bookmarkTrackCache =
            new ConcurrentHashMap<>();
    private volatile SpotifySearchState spotifySearchState = SpotifySearchState.EMPTY;

    public JukeboxSubscriptionClient(JukeboxSubscriptionStore store) {
        this.store = Objects.requireNonNull(store, "store");
        this.ownedHttpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.transport = this::sendViaHttpClient;
        this.executor = createExecutor();
        initStatesFromStore();
    }

    JukeboxSubscriptionClient(JukeboxSubscriptionStore store, HttpTransport transport) {
        this.store = Objects.requireNonNull(store, "store");
        this.ownedHttpClient = null;
        this.transport = Objects.requireNonNull(transport, "transport");
        this.executor = createExecutor();
        initStatesFromStore();
    }

    private ExecutorService createExecutor() {
        return Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "fugu-jb-subs-" + threadCounter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private void initStatesFromStore() {
        synchronized (providerStates) {
            for (SubscriptionProvider p : SubscriptionProvider.values()) {
                refreshLocks.put(p, new Object());
                playlistsGen.put(p, new AtomicLong(0L));
                tracksGen.put(p, new AtomicLong(0L));
                List<PlaylistSummary> bms = store.bookmarksFor(p).stream().map(SavedBookmark::toSummary).toList();
                providerStates.put(p, new ProviderUiState(false, "", bms, null, List.of(), false));
            }
        }
    }

    public static SubscriptionProvider classifyBookmarkProvider(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        ClassifiedUrl classified = ExternalMusicUrlParser.classify(rawUrl.trim());
        if (!classified.isCollection()) {
            return null;
        }
        return switch (classified.kind()) {
            case SPOTIFY_PLAYLIST, SPOTIFY_ALBUM -> SubscriptionProvider.SPOTIFY;
            case APPLE_PLAYLIST, APPLE_ALBUM -> SubscriptionProvider.APPLE_MUSIC;
            default -> null;
        };
    }

    public boolean isAuthPending(SubscriptionProvider provider) {
        return provider != null && activeAuthServer.get() != null && activeAuthProvider.get() == provider;
    }

    public void cancelActiveAuth(SubscriptionProvider provider) {
        if (provider == null) {
            cancelAllActiveAuth();
            return;
        }
        SubscriptionProvider curProv = activeAuthProvider.get();
        if (curProv == provider) {
            closeActiveAuthServer();
        }
        updateState(provider, s -> new ProviderUiState(
                false, "認証を中止しました", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
    }

    public void cancelAllActiveAuth() {
        SubscriptionProvider prevProv = activeAuthProvider.getAndSet(null);
        JukeboxOAuthLoopbackServer prev = activeAuthServer.getAndSet(null);
        if (prev != null) {
            prev.close();
        }
        if (prevProv != null) {
            updateState(prevProv, s -> new ProviderUiState(
                    false, s.loading() ? "認証を中止しました" : s.statusMessage(),
                    s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        }
    }

    public JukeboxSubscriptionStore store() {
        return store;
    }

    public ProviderUiState state(SubscriptionProvider provider) {
        SubscriptionProvider key = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
        synchronized (providerStates) {
            return providerStates.getOrDefault(key, ProviderUiState.EMPTY);
        }
    }

    public SpotifySearchState spotifySearchState() {
        return spotifySearchState;
    }

    private void updateState(SubscriptionProvider provider, java.util.function.UnaryOperator<ProviderUiState> fn) {
        synchronized (providerStates) {
            ProviderUiState cur = providerStates.getOrDefault(provider, ProviderUiState.EMPTY);
            providerStates.put(provider, fn.apply(cur));
        }
    }

    public void closeOpenedPlaylist(SubscriptionProvider provider) {
        tracksGen.get(provider).incrementAndGet();
        updateState(provider, s -> new ProviderUiState(s.loading(), s.statusMessage(), s.playlists(), null, List.of(), false));
    }

    public void saveProviderConfig(SubscriptionProvider provider, String rawValue) {
        if (activeAuthProvider.get() == provider) {
            closeActiveAuthServer();
        }
        String trimmed = rawValue == null ? "" : rawValue.trim();
        if (trimmed.isEmpty()) {
            updateState(provider, s -> new ProviderUiState(false, "値が空です", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
            return;
        }
        ProviderAccount cur = store.account(provider);
        if (provider == SubscriptionProvider.APPLE_MUSIC) {
            store.updateAccount(cur.withDeveloperToken(trimmed));
            updateState(provider, s -> new ProviderUiState(
                    false, "Apple Developer Token を保存しました（「MusicKit連携」でログイン可能）", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        } else {
            store.updateAccount(cur.withClientId(trimmed));
            updateState(provider, s -> new ProviderUiState(
                    false, provider.displayName() + " Client ID を保存しました（「ブラウザ連携」でログイン可能）", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        }
    }

    public void disconnect(SubscriptionProvider provider) {
        playlistsGen.get(provider).incrementAndGet();
        tracksGen.get(provider).incrementAndGet();
        if (activeAuthProvider.get() == provider) {
            closeActiveAuthServer();
        }
        store.disconnect(provider);
        List<PlaylistSummary> bms = store.bookmarksFor(provider).stream().map(SavedBookmark::toSummary).toList();
        updateState(provider, s -> new ProviderUiState(
                false, provider.displayName() + " の連携を解除しました", bms, null, List.of(), false));
    }

    public void removeBookmark(SubscriptionProvider provider, String bookmarkId) {
        if (store.removeBookmark(bookmarkId)) {
            bookmarkTrackCache.remove(bookmarkId);
            tracksGen.get(provider).incrementAndGet();
            refreshPlaylists(provider);
        }
    }

    // ==================== Browser OAuth PKCE & Apple MusicKit Login ====================

    public void startBrowserLogin(SubscriptionProvider provider, Consumer<String> browserOpener) {
        Objects.requireNonNull(browserOpener, "browserOpener");
        ProviderAccount acc = store.account(provider);
        if (provider == SubscriptionProvider.APPLE_MUSIC) {
            if (acc.developerToken().isBlank()) {
                updateState(provider, s -> new ProviderUiState(
                        false,
                        "無料モードはURL登録で即利用可。非公開連携には「設定」でDeveloper Token入力",
                        s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                return;
            }
            startAppleMusicKitLogin(acc.developerToken(), browserOpener);
            return;
        }
        if (acc.clientId().isBlank()) {
            updateState(provider, s -> new ProviderUiState(
                    false,
                    "「設定」から " + provider.displayName() + " Client ID を入力して保存してください",
                    s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
            return;
        }
        startOAuthPkceLogin(provider, acc.clientId(), browserOpener);
    }

    private void startAppleMusicKitLogin(String developerToken, Consumer<String> browserOpener) {
        cancelAllActiveAuth();
        String state = CatalogSearchModels.generateStateToken();
        JukeboxOAuthLoopbackServer srv = null;
        try {
            srv = JukeboxOAuthLoopbackServer.startAppleMusicKit(
                    developerToken, state, JukeboxOAuthLoopbackServer.DEFAULT_TIMEOUT);
            final JukeboxOAuthLoopbackServer activeSrv = srv;
            activeAuthProvider.set(SubscriptionProvider.APPLE_MUSIC);
            activeAuthServer.set(activeSrv);
            updateState(SubscriptionProvider.APPLE_MUSIC, s -> new ProviderUiState(
                    true, "ブラウザで Apple Music 認証を完了してください...", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
            browserOpener.accept(activeSrv.appleLoginUrl());
            activeSrv.resultFuture().whenCompleteAsync((res, err) -> {
                boolean wasActive = activeAuthServer.compareAndSet(activeSrv, null);
                if (wasActive) {
                    activeAuthProvider.compareAndSet(SubscriptionProvider.APPLE_MUSIC, null);
                }
                activeSrv.close();
                if (!wasActive) {
                    return;
                }
                if (err != null || res == null || !res.ok() || res.musicUserToken().isBlank()) {
                    String msg = (res != null && !res.error().isBlank()) ? res.error() : "Apple Music 認証に失敗しました";
                    updateState(SubscriptionProvider.APPLE_MUSIC, s -> new ProviderUiState(
                            false, msg, s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                    return;
                }
                ProviderAccount cur = store.account(SubscriptionProvider.APPLE_MUSIC);
                store.updateAccount(cur.withAppleMusicUserToken(res.musicUserToken()));
                updateState(SubscriptionProvider.APPLE_MUSIC, s -> new ProviderUiState(
                        false, "Apple Music 連携完了！プレイリストを取得中...", s.playlists(), null, List.of(), false));
                refreshPlaylists(SubscriptionProvider.APPLE_MUSIC);
            }, executor);
        } catch (Throwable ex) {
            if (srv != null) {
                activeAuthServer.compareAndSet(srv, null);
                activeAuthProvider.compareAndSet(SubscriptionProvider.APPLE_MUSIC, null);
                srv.close();
            }
            updateState(SubscriptionProvider.APPLE_MUSIC, s -> new ProviderUiState(
                    false, "ローカル認証サーバーの起動に失敗しました（Token形式を確認してください）", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        }
    }

    private void startOAuthPkceLogin(
            SubscriptionProvider provider, String clientId, Consumer<String> browserOpener) {
        cancelAllActiveAuth();
        String state = CatalogSearchModels.generateStateToken();
        String verifier = CatalogSearchModels.generateCodeVerifier();
        String challenge = CatalogSearchModels.computeS256Challenge(verifier);
        JukeboxOAuthLoopbackServer srv = null;
        try {
            srv = JukeboxOAuthLoopbackServer.startOAuthCallback(
                    state, JukeboxOAuthLoopbackServer.DEFAULT_TIMEOUT);
            final JukeboxOAuthLoopbackServer activeSrv = srv;
            activeAuthProvider.set(provider);
            activeAuthServer.set(activeSrv);
            String redirectUri = activeSrv.oauthRedirectUri();
            String authUrl;
            if (provider == SubscriptionProvider.SPOTIFY) {
                authUrl = "https://accounts.spotify.com/authorize"
                        + "?response_type=code"
                        + "&client_id=" + CatalogSearchModels.urlEncode(clientId)
                        + "&scope=" + CatalogSearchModels.urlEncode("playlist-read-private playlist-read-collaborative user-library-read")
                        + "&redirect_uri=" + CatalogSearchModels.urlEncode(redirectUri)
                        + "&state=" + CatalogSearchModels.urlEncode(state)
                        + "&code_challenge_method=S256"
                        + "&code_challenge=" + CatalogSearchModels.urlEncode(challenge);
            } else {
                authUrl = "https://accounts.google.com/o/oauth2/v2/auth"
                        + "?response_type=code"
                        + "&client_id=" + CatalogSearchModels.urlEncode(clientId)
                        + "&scope=" + CatalogSearchModels.urlEncode("https://www.googleapis.com/auth/youtube.readonly")
                        + "&redirect_uri=" + CatalogSearchModels.urlEncode(redirectUri)
                        + "&state=" + CatalogSearchModels.urlEncode(state)
                        + "&code_challenge_method=S256"
                        + "&code_challenge=" + CatalogSearchModels.urlEncode(challenge)
                        + "&access_type=offline&prompt=consent";
            }
            updateState(provider, s -> new ProviderUiState(
                    true, "ブラウザで " + provider.displayName() + " にログインしてください...", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
            browserOpener.accept(authUrl);

            activeSrv.resultFuture().whenCompleteAsync((res, err) -> {
                boolean wasActive = activeAuthServer.compareAndSet(activeSrv, null);
                if (wasActive) {
                    activeAuthProvider.compareAndSet(provider, null);
                }
                activeSrv.close();
                if (!wasActive) {
                    return;
                }
                if (err != null || res == null || !res.ok() || res.code().isBlank()) {
                    String msg = (res != null && !res.error().isBlank()) ? res.error() : "認証がキャンセルされました";
                    updateState(provider, s -> new ProviderUiState(
                            false, msg, s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                    return;
                }
                exchangeAuthCode(provider, clientId, res.code(), redirectUri, verifier);
            }, executor);
        } catch (Throwable ex) {
            if (srv != null) {
                activeAuthServer.compareAndSet(srv, null);
                activeAuthProvider.compareAndSet(provider, null);
                srv.close();
            }
            updateState(provider, s -> new ProviderUiState(
                    false, "ローカル認証サーバーを起動できませんでした", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        }
    }

    private void exchangeAuthCode(
            SubscriptionProvider provider, String clientId, String code, String redirectUri, String verifier) {
        String tokenUrl = provider == SubscriptionProvider.SPOTIFY
                ? "https://accounts.spotify.com/api/token"
                : "https://oauth2.googleapis.com/token";
        String form = "grant_type=authorization_code"
                + "&client_id=" + CatalogSearchModels.urlEncode(clientId)
                + "&code=" + CatalogSearchModels.urlEncode(code)
                + "&redirect_uri=" + CatalogSearchModels.urlEncode(redirectUri)
                + "&code_verifier=" + CatalogSearchModels.urlEncode(verifier);
        try {
            HttpTextResponse resp = sendAllowlisted("POST", tokenUrl,
                    Map.of("Content-Type", "application/x-www-form-urlencoded"), form);
            if (resp == null) {
                updateState(provider, s -> new ProviderUiState(
                        false, "トークン交換の通信に失敗しました", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                return;
            }
            OAuthTokenResult tok = CatalogSearchModels.parseOAuthTokenResponse(resp.body());
            if (!tok.ok()) {
                updateState(provider, s -> new ProviderUiState(
                        false, "認証トークン取得失敗（Client ID / リダイレクトURI確認）", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                return;
            }
            long expEpoch = (System.currentTimeMillis() / 1000L) + Math.max(60L, tok.expiresInSec());
            String displayName = fetchProfileDisplayName(provider, tok.accessToken());
            ProviderAccount cur = store.account(provider);
            store.updateAccount(cur.withOAuthTokens(tok.accessToken(), tok.refreshToken(), expEpoch, displayName));
            updateState(provider, s -> new ProviderUiState(
                    false, provider.displayName() + " 連携完了！", s.playlists(), null, List.of(), false));
            refreshPlaylists(provider);
        } catch (Exception ex) {
            updateState(provider, s -> new ProviderUiState(
                    false, "トークン交換中にエラーが発生しました", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
        }
    }

    private String fetchProfileDisplayName(SubscriptionProvider provider, String accessToken) {
        try {
            if (provider == SubscriptionProvider.SPOTIFY) {
                HttpTextResponse r = sendAllowlisted("GET", "https://api.spotify.com/v1/me",
                        Map.of("Authorization", "Bearer " + accessToken), null);
                if (r != null && r.statusCode() == 200) {
                    return CatalogSearchModels.parseSpotifyMeJson(r.body());
                }
            } else if (provider == SubscriptionProvider.YOUTUBE) {
                HttpTextResponse r = sendAllowlisted("GET",
                        "https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true",
                        Map.of("Authorization", "Bearer " + accessToken), null);
                if (r != null && r.statusCode() == 200) {
                    return CatalogSearchModels.parseYouTubeChannelTitleJson(r.body());
                }
            }
        } catch (Exception ignored) {
        }
        return provider.displayName();
    }

    private String ensureFreshAccessToken(SubscriptionProvider provider) {
        Object lock = refreshLocks.get(provider);
        synchronized (lock != null ? lock : this) {
            ProviderAccount acc = store.account(provider);
            if (acc.accessToken().isBlank()) {
                return "";
            }
            long nowSec = System.currentTimeMillis() / 1000L;
            if (!acc.isTokenExpiringSoon(nowSec) || acc.refreshToken().isBlank() || acc.clientId().isBlank()) {
                return acc.accessToken();
            }
            String tokenUrl = provider == SubscriptionProvider.SPOTIFY
                    ? "https://accounts.spotify.com/api/token"
                    : "https://oauth2.googleapis.com/token";
            String form = "grant_type=refresh_token"
                    + "&client_id=" + CatalogSearchModels.urlEncode(acc.clientId())
                    + "&refresh_token=" + CatalogSearchModels.urlEncode(acc.refreshToken());
            try {
                HttpTextResponse resp = sendAllowlisted("POST", tokenUrl,
                        Map.of("Content-Type", "application/x-www-form-urlencoded"), form);
                if (resp != null && resp.statusCode() == 200) {
                    OAuthTokenResult tok = CatalogSearchModels.parseOAuthTokenResponse(resp.body());
                    if (tok.ok()) {
                        long exp = (System.currentTimeMillis() / 1000L) + Math.max(60L, tok.expiresInSec());
                        store.updateAccount(acc.withOAuthTokens(tok.accessToken(), tok.refreshToken(), exp, acc.displayName()));
                        return tok.accessToken();
                    }
                }
            } catch (Exception ignored) {
            }
            return acc.accessToken();
        }
    }

    // ==================== Public Bookmark Resolution & Playlist Browsing ====================

    public CompletableFuture<Boolean> addBookmarkFromUrl(SubscriptionProvider uiProvider, String rawUrl) {
        String trimmed = rawUrl == null ? "" : rawUrl.trim();
        ClassifiedUrl classified = ExternalMusicUrlParser.classify(trimmed);
        if (!classified.isCollection()) {
            updateState(uiProvider, s -> new ProviderUiState(
                    false,
                    "Apple Music / Spotify の公開プレイリスト・アルバム URL を貼ってください",
                    s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
            return CompletableFuture.completedFuture(false);
        }
        SubscriptionProvider targetProvider = switch (classified.kind()) {
            case SPOTIFY_PLAYLIST, SPOTIFY_ALBUM -> SubscriptionProvider.SPOTIFY;
            default -> SubscriptionProvider.APPLE_MUSIC;
        };
        updateState(targetProvider, s -> new ProviderUiState(
                true, "プレイリスト情報を取得中...", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));

        return CompletableFuture.supplyAsync(() -> {
            try {
                ResolvedCollection col = resolvePublicCollection(classified);
                if (col == null || col.tracks().isEmpty()) {
                    updateState(targetProvider, s -> new ProviderUiState(
                            false,
                            "公開プレイリスト情報を取得できませんでした（公開設定を確認してください）",
                            s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                    return false;
                }
                String title = !col.collectionTitle().isBlank()
                        ? col.collectionTitle()
                        : (targetProvider.displayName() + " コレクション");
                String cover = !col.coverUrl().isBlank()
                        ? CatalogSearchModels.normalizeArtworkUrl(col.coverUrl())
                        : (!col.tracks().isEmpty() ? CatalogSearchModels.normalizeArtworkUrl(col.tracks().get(0).coverUrl()) : "");
                SavedBookmark saved = store.upsertBookmark(new SavedBookmark(
                        "",
                        targetProvider,
                        title,
                        classified.canonicalUrl(),
                        cover,
                        col.tracks().size(),
                        System.currentTimeMillis() / 1000L));
                List<PlaylistTrackItem> trackItems = toPlaylistTracks(col, classified);
                bookmarkTrackCache.put(saved.id(), trackItems);
                Set<String> validIds = new HashSet<>();
                for (SavedBookmark bm : store.bookmarksFor(null)) {
                    validIds.add(bm.id());
                }
                bookmarkTrackCache.keySet().retainAll(validIds);
                List<PlaylistSummary> merged = mergeWithBookmarks(targetProvider, state(targetProvider).playlists());
                String shortTitle = shortenTitle(title, 22);
                updateState(targetProvider, s -> new ProviderUiState(
                        false,
                        "「" + shortTitle + "」(" + col.tracks().size() + "曲) を登録しました",
                        merged,
                        s.openedPlaylist(),
                        s.openedTracks(),
                        false));
                if (uiProvider != null && uiProvider != targetProvider) {
                    updateState(uiProvider, s -> new ProviderUiState(
                            false,
                            "「" + title + "」を " + targetProvider.displayName() + " タブへ登録しました",
                            s.playlists(),
                            s.openedPlaylist(),
                            s.openedTracks(),
                            false));
                }
                return true;
            } catch (Exception ex) {
                updateState(targetProvider, s -> new ProviderUiState(
                        false, "URL の読み込みに失敗しました", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                if (uiProvider != null && uiProvider != targetProvider) {
                    updateState(uiProvider, s -> new ProviderUiState(
                            false, "URL の読み込みに失敗しました", s.playlists(), s.openedPlaylist(), s.openedTracks(), false));
                }
                return false;
            }
        }, executor);
    }

    public CompletableFuture<Void> refreshPlaylists(SubscriptionProvider provider) {
        long gen = playlistsGen.get(provider).incrementAndGet();
        tracksGen.get(provider).incrementAndGet();
        List<PlaylistSummary> bookmarkList = store.bookmarksFor(provider).stream().map(SavedBookmark::toSummary).toList();
        ProviderAccount acc = store.account(provider);
        if (!acc.isConnected()) {
            updateState(provider, s -> new ProviderUiState(
                    false, s.statusMessage(), bookmarkList, null, List.of(), false));
            return CompletableFuture.completedFuture(null);
        }
        updateState(provider, s -> new ProviderUiState(
                true, provider.displayName() + " プレイリストを更新中...", bookmarkList, null, List.of(), false));

        return CompletableFuture.runAsync(() -> {
            try {
                List<PlaylistSummary> fetched = new ArrayList<>();
                if (provider == SubscriptionProvider.SPOTIFY) {
                    String tok = ensureFreshAccessToken(SubscriptionProvider.SPOTIFY);
                    fetched.add(new PlaylistSummary(
                            "__liked__", SubscriptionProvider.SPOTIFY, "お気に入りの曲 (Liked Songs)", "", 0, "", false));
                    HttpTextResponse r = sendAllowlisted("GET", "https://api.spotify.com/v1/me/playlists?limit=30",
                            Map.of("Authorization", "Bearer " + tok), null);
                    if (r != null && r.statusCode() == 200) {
                        fetched.addAll(CatalogSearchModels.parseSpotifyPlaylistsJson(r.body(), 30));
                    }
                } else if (provider == SubscriptionProvider.YOUTUBE) {
                    String tok = ensureFreshAccessToken(SubscriptionProvider.YOUTUBE);
                    fetched.add(new PlaylistSummary(
                            "LL", SubscriptionProvider.YOUTUBE, "高評価した動画 / 曲", "", 0, "", false));
                    HttpTextResponse r = sendAllowlisted("GET",
                            "https://www.googleapis.com/youtube/v3/playlists?part=snippet,contentDetails&mine=true&maxResults=30",
                            Map.of("Authorization", "Bearer " + tok), null);
                    if (r != null && r.statusCode() == 200) {
                        fetched.addAll(CatalogSearchModels.parseYouTubePlaylistsJson(r.body(), 30));
                    }
                } else if (provider == SubscriptionProvider.APPLE_MUSIC) {
                    ProviderAccount fresh = store.account(SubscriptionProvider.APPLE_MUSIC);
                    HttpTextResponse r = sendAllowlisted("GET",
                            "https://api.music.apple.com/v1/me/library/playlists?limit=30",
                            Map.of(
                                    "Authorization", "Bearer " + fresh.developerToken(),
                                    "Music-User-Token", fresh.musicUserToken()),
                            null);
                    if (r != null && r.statusCode() == 200) {
                        fetched.addAll(CatalogSearchModels.parseAppleMusicKitPlaylistsJson(r.body(), 30));
                    }
                }
                if (gen != playlistsGen.get(provider).get() || !store.account(provider).isConnected()) {
                    return;
                }
                fetched.addAll(store.bookmarksFor(provider).stream().map(SavedBookmark::toSummary).toList());
                String msg = fetched.isEmpty() ? "プレイリストが見つかりませんでした" : (fetched.size() + " 件のプレイリスト");
                updateState(provider, s -> new ProviderUiState(false, msg, List.copyOf(fetched), null, List.of(), false));
            } catch (Exception ex) {
                if (gen != playlistsGen.get(provider).get()) {
                    return;
                }
                List<PlaylistSummary> fallback = store.bookmarksFor(provider).stream().map(SavedBookmark::toSummary).toList();
                updateState(provider, s -> new ProviderUiState(
                        false, "プレイリスト取得に失敗しました", fallback, null, List.of(), false));
            }
        }, executor);
    }

    public CompletableFuture<List<PlaylistTrackItem>> openPlaylist(
            SubscriptionProvider provider, PlaylistSummary playlist) {
        if (playlist == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        long gen = tracksGen.get(provider).incrementAndGet();
        List<PlaylistTrackItem> cached = playlist.bookmark() ? bookmarkTrackCache.get(playlist.id()) : null;
        if (cached != null && !cached.isEmpty()) {
            updateState(provider, s -> new ProviderUiState(
                    false, shortenTitle(playlist.title(), 26) + " (" + cached.size() + "曲)", s.playlists(), playlist, cached, false));
            return CompletableFuture.completedFuture(cached);
        }
        updateState(provider, s -> new ProviderUiState(
                false, "「" + playlist.title() + "」の収録曲を読み込み中...", s.playlists(), playlist, List.of(), true));

        return CompletableFuture.supplyAsync(() -> {
            try {
                List<PlaylistTrackItem> tracks;
                if (playlist.bookmark()) {
                    ClassifiedUrl classified = ExternalMusicUrlParser.classify(playlist.url());
                    ResolvedCollection col = resolvePublicCollection(classified);
                    tracks = toPlaylistTracks(col, classified);
                    if (!tracks.isEmpty()) {
                        bookmarkTrackCache.put(playlist.id(), tracks);
                    }
                } else if (provider == SubscriptionProvider.SPOTIFY) {
                    String tok = ensureFreshAccessToken(SubscriptionProvider.SPOTIFY);
                    String apiUrl = "__liked__".equals(playlist.id())
                            ? "https://api.spotify.com/v1/me/tracks?limit=50"
                            : "https://api.spotify.com/v1/playlists/" + CatalogSearchModels.urlEncode(playlist.id()) + "/tracks?limit=50";
                    HttpTextResponse r = sendAllowlisted("GET", apiUrl, Map.of("Authorization", "Bearer " + tok), null);
                    tracks = (r != null && r.statusCode() == 200)
                            ? CatalogSearchModels.parseSpotifyTracksJson(r.body(), 50)
                            : List.of();
                } else if (provider == SubscriptionProvider.YOUTUBE) {
                    String tok = ensureFreshAccessToken(SubscriptionProvider.YOUTUBE);
                    String apiUrl = "https://www.googleapis.com/youtube/v3/playlistItems?part=snippet&maxResults=50&playlistId="
                            + CatalogSearchModels.urlEncode(playlist.id());
                    HttpTextResponse r = sendAllowlisted("GET", apiUrl, Map.of("Authorization", "Bearer " + tok), null);
                    tracks = (r != null && r.statusCode() == 200)
                            ? CatalogSearchModels.parseYouTubePlaylistItemsJson(r.body(), 50)
                            : List.of();
                } else {
                    ProviderAccount acc = store.account(SubscriptionProvider.APPLE_MUSIC);
                    String apiUrl = "https://api.music.apple.com/v1/me/library/playlists/"
                            + CatalogSearchModels.urlEncode(playlist.id()) + "/tracks?limit=50";
                    HttpTextResponse r = sendAllowlisted("GET", apiUrl,
                            Map.of(
                                    "Authorization", "Bearer " + acc.developerToken(),
                                    "Music-User-Token", acc.musicUserToken()),
                            null);
                    tracks = (r != null && r.statusCode() == 200)
                            ? CatalogSearchModels.parseAppleMusicKitTracksJson(r.body(), 50)
                            : List.of();
                }
                List<PlaylistTrackItem> immutable = List.copyOf(tracks);
                if (gen != tracksGen.get(provider).get()) {
                    return immutable;
                }
                String msg = immutable.isEmpty()
                        ? "収録曲を取得できませんでした"
                        : (shortenTitle(playlist.title(), 26) + " (" + immutable.size() + "曲)");
                updateState(provider, s -> new ProviderUiState(
                        false, msg, s.playlists(), playlist, immutable, false));
                return immutable;
            } catch (Exception ex) {
                if (gen != tracksGen.get(provider).get()) {
                    return List.of();
                }
                updateState(provider, s -> new ProviderUiState(
                        false, "収録曲の取得に失敗しました", s.playlists(), playlist, List.of(), false));
                return List.of();
            }
        }, executor);
    }

    public CompletableFuture<SpotifySearchState> searchSpotifyCatalog(String rawQuery, int limit) {
        String clean = CatalogSearchModels.sanitizeSearchQuery(rawQuery);
        if (clean.isEmpty()) {
            SpotifySearchState s = new SpotifySearchState(false, "", List.of(), "検索キーワードを入力してください");
            spotifySearchState = s;
            return CompletableFuture.completedFuture(s);
        }
        if (!store.account(SubscriptionProvider.SPOTIFY).isConnected()) {
            SpotifySearchState s = new SpotifySearchState(
                    false, clean, List.of(), "Spotify 検索には「サブスク連携」→ Spotify でログインしてください");
            spotifySearchState = s;
            return CompletableFuture.completedFuture(s);
        }
        spotifySearchState = new SpotifySearchState(true, clean, List.of(), "");
        int cap = Math.max(1, Math.min(15, limit <= 0 ? 8 : limit));
        return CompletableFuture.supplyAsync(() -> {
            try {
                String tok = ensureFreshAccessToken(SubscriptionProvider.SPOTIFY);
                String url = "https://api.spotify.com/v1/search?type=track&limit=" + cap
                        + "&q=" + CatalogSearchModels.urlEncode(clean);
                HttpTextResponse r = sendAllowlisted("GET", url, Map.of("Authorization", "Bearer " + tok), null);
                if (r == null || r.statusCode() != 200) {
                    SpotifySearchState fail = new SpotifySearchState(false, clean, List.of(), "Spotify 検索に失敗しました");
                    spotifySearchState = fail;
                    return fail;
                }
                List<CatalogSearchItem> hits = CatalogSearchModels.parseSpotifySearchJson(r.body(), cap);
                SpotifySearchState ok = new SpotifySearchState(false, clean, hits, "");
                spotifySearchState = ok;
                return ok;
            } catch (Exception ex) {
                SpotifySearchState fail = new SpotifySearchState(false, clean, List.of(), "Spotify 検索中にエラーが発生しました");
                spotifySearchState = fail;
                return fail;
            }
        }, executor);
    }

    private ResolvedCollection resolvePublicCollection(ClassifiedUrl classified) throws IOException, InterruptedException {
        if (classified == null || !classified.isExternalMetadata()) {
            return ResolvedCollection.EMPTY;
        }
        String cc = (classified.countryCode() == null || classified.countryCode().isBlank())
                ? "jp"
                : classified.countryCode().toLowerCase(Locale.ROOT);
        int cap = ExternalMusicUrlParser.MAX_ITEMS_CAP;
        return switch (classified.kind()) {
            case APPLE_ALBUM -> {
                HttpTextResponse r = sendAllowlisted("GET",
                        "https://itunes.apple.com/lookup?id=" + classified.id() + "&entity=song&country=" + cc + "&limit=" + (cap + 1),
                        Map.of(), null);
                yield r != null && r.statusCode() == 200
                        ? ExternalMusicUrlParser.parseAppleItunesLookupJson(r.body(), SourceKind.APPLE_ALBUM, cap)
                        : ResolvedCollection.EMPTY;
            }
            case APPLE_PLAYLIST -> {
                HttpTextResponse r = sendAllowlisted("GET",
                        "https://music.apple.com/" + cc + "/playlist/x/" + classified.id(),
                        Map.of("Accept-Language", "ja,en;q=0.9"), null);
                yield r != null && r.statusCode() == 200
                        ? ExternalMusicUrlParser.parseApplePlaylistHtml(r.body(), classified.id(), cap)
                        : ResolvedCollection.EMPTY;
            }
            case SPOTIFY_PLAYLIST -> {
                HttpTextResponse r = sendAllowlisted("GET",
                        "https://open.spotify.com/embed/playlist/" + classified.id(),
                        Map.of("Accept-Language", "ja,en;q=0.9"), null);
                yield r != null && r.statusCode() == 200
                        ? ExternalMusicUrlParser.parseSpotifyEmbedHtml(r.body(), SourceKind.SPOTIFY_PLAYLIST, classified.id(), cap)
                        : ResolvedCollection.EMPTY;
            }
            case SPOTIFY_ALBUM -> {
                HttpTextResponse r = sendAllowlisted("GET",
                        "https://open.spotify.com/embed/album/" + classified.id(),
                        Map.of("Accept-Language", "ja,en;q=0.9"), null);
                yield r != null && r.statusCode() == 200
                        ? ExternalMusicUrlParser.parseSpotifyEmbedHtml(r.body(), SourceKind.SPOTIFY_ALBUM, classified.id(), cap)
                        : ResolvedCollection.EMPTY;
            }
            default -> ResolvedCollection.EMPTY;
        };
    }

    private static List<PlaylistTrackItem> toPlaylistTracks(ResolvedCollection col, ClassifiedUrl classified) {
        if (col == null || col.tracks().isEmpty()) {
            return List.of();
        }
        String fallbackCover = CatalogSearchModels.normalizeArtworkUrl(col.coverUrl());
        List<PlaylistTrackItem> out = new ArrayList<>(col.tracks().size());
        for (ResolvedTrackHint h : col.tracks()) {
            String cov = CatalogSearchModels.normalizeArtworkUrl(h.coverUrl());
            if (cov.isEmpty()) cov = fallbackCover;
            String trackUrl = "";
            if (h.sourceKey().startsWith("spotify:")) {
                trackUrl = "https://open.spotify.com/track/" + h.sourceKey().substring("spotify:".length());
            } else if (h.sourceKey().startsWith("apple:") && classified != null) {
                String cc = classified.countryCode().isBlank() ? "jp" : classified.countryCode();
                trackUrl = "https://music.apple.com/" + cc + "/song/" + h.sourceKey().substring("apple:".length());
            }
            out.add(new PlaylistTrackItem(
                    h.title(), h.artist(), col.collectionTitle(), h.durationMs(), trackUrl, cov, h.sourceKey()));
        }
        return List.copyOf(out);
    }

    private List<PlaylistSummary> mergeWithBookmarks(SubscriptionProvider provider, List<PlaylistSummary> existing) {
        List<PlaylistSummary> out = new ArrayList<>();
        for (PlaylistSummary p : existing) {
            if (!p.bookmark()) {
                out.add(p);
            }
        }
        for (SavedBookmark bm : store.bookmarksFor(provider)) {
            out.add(bm.toSummary());
        }
        return List.copyOf(out);
    }

    // ==================== Allowlisted HTTPS Transport ====================

    HttpTextResponse sendAllowlisted(
            String method, String initialUrl, Map<String, String> headers, String formBody)
            throws IOException, InterruptedException {
        URI initialUri = validateAllowedApiUri(initialUrl);
        if (initialUri == null) {
            return null;
        }
        String initialHost = initialUri.getHost().toLowerCase(Locale.ROOT);
        boolean hasAuthHeader = hasSensitiveAuthHeader(headers);
        String currentUrl = initialUrl;
        Map<String, String> currentHeaders = headers == null ? Map.of() : headers;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URI uri = (hop == 0) ? initialUri : validateAllowedApiUri(currentUrl);
            if (uri == null) {
                return null;
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals(initialHost)) {
                if (hasAuthHeader) {
                    // Never forward bearer/user tokens across redirect hosts.
                    return null;
                }
                currentHeaders = stripSensitiveAuthHeaders(currentHeaders);
            }
            HttpTextResponse resp = transport.send(method, uri, currentHeaders, formBody);
            if (resp == null) {
                return null;
            }
            int code = resp.statusCode();
            if ("GET".equalsIgnoreCase(method) && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                String loc = resp.locationHeader();
                if (loc == null || loc.isBlank()) {
                    return null;
                }
                try {
                    currentUrl = uri.resolve(loc.trim()).toString();
                } catch (IllegalArgumentException badLoc) {
                    return null;
                }
                continue;
            }
            return resp;
        }
        return null;
    }

    private static boolean hasSensitiveAuthHeader(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return false;
        }
        for (String k : headers.keySet()) {
            if (k != null && ("authorization".equalsIgnoreCase(k) || "music-user-token".equalsIgnoreCase(k))) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> stripSensitiveAuthHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey();
            if (k != null && !"authorization".equalsIgnoreCase(k) && !"music-user-token".equalsIgnoreCase(k)) {
                out.put(k, e.getValue());
            }
        }
        return out;
    }

    static URI validateAllowedApiUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(rawUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return null;
            }
            if (uri.getRawUserInfo() != null) {
                return null;
            }
            int port = uri.getPort();
            if (port != -1 && port != 443) {
                return null;
            }
            String host = uri.getHost();
            if (host == null || !ALLOWED_API_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                return null;
            }
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private HttpTextResponse sendViaHttpClient(
            String method, URI uri, Map<String, String> headers, String formBody)
            throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                .timeout(HTTP_TIMEOUT)
                .header("User-Agent", USER_AGENT);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                req.header(e.getKey(), e.getValue());
            }
        }
        if ("POST".equalsIgnoreCase(method)) {
            req.POST(HttpRequest.BodyPublishers.ofString(formBody == null ? "" : formBody, StandardCharsets.UTF_8));
        } else {
            req.GET();
        }
        HttpResponse<InputStream> resp = ownedHttpClient.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
        String loc = resp.headers().firstValue("location").orElse("");
        try (InputStream in = resp.body()) {
            byte[] data = readCapped(in, MAX_BODY_BYTES);
            return new HttpTextResponse(resp.statusCode(), loc, new String(data, StandardCharsets.UTF_8));
        }
    }

    private static byte[] readCapped(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(8192, maxBytes));
        byte[] buf = new byte[8192];
        int total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            total += r;
            if (total > maxBytes) {
                throw new IOException("Response exceeded " + maxBytes + " bytes");
            }
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    private static String shortenTitle(String title, int maxChars) {
        if (title == null) return "";
        String t = title.trim();
        if (t.length() <= maxChars) return t;
        return t.substring(0, Math.max(4, maxChars - 1)).trim() + "…";
    }

    private void closeActiveAuthServer() {
        activeAuthProvider.set(null);
        JukeboxOAuthLoopbackServer prev = activeAuthServer.getAndSet(null);
        if (prev != null) {
            prev.close();
        }
    }

    @Override
    public void close() {
        closeActiveAuthServer();
        executor.shutdownNow();
        if (ownedHttpClient != null) {
            ownedHttpClient.close();
        }
    }
}
