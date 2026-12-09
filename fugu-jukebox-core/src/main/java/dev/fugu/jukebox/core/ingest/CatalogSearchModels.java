package dev.fugu.jukebox.core.ingest;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java immutable models, bounded JSON/NDJSON parsers, PKCE helpers, and strict thumbnail
 * URL allowlist validation for B-203 in-game catalog search and per-user subscription integration.
 * Zero network I/O.
 */
public final class CatalogSearchModels {
    public static final int MAX_SEARCH_QUERY_LEN = 100;
    public static final int MAX_SEARCH_RESULTS = 20;
    public static final int MAX_PLAYLIST_ITEMS = 50;
    public static final int MAX_JSON_INPUT_CHARS = 2 * 1024 * 1024;
    private static final int MAX_JSON_DEPTH = 24;
    private static final int MAX_JSON_NODES = 200_000;
    private static final int MAX_URL_LENGTH = 1024;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Pattern YOUTUBE_VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern IPV4_PATTERN = Pattern.compile("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern MZSTATIC_SIZE = Pattern.compile("/[0-9]{2,4}x[0-9]{2,4}(bb|bf|cc|sr)?\\.(jpg|jpeg|png|webp)$", Pattern.CASE_INSENSITIVE);

    private static final Set<String> EXACT_THUMB_HOSTS = Set.of(
            "i.ytimg.com",
            "i1.ytimg.com",
            "i2.ytimg.com",
            "i3.ytimg.com",
            "i4.ytimg.com",
            "yt3.ggpht.com",
            "lh3.googleusercontent.com",
            "i.scdn.co",
            "mosaic.scdn.co",
            "lineup-images.scdn.co",
            "seeded-session-images.scdn.co",
            "wrapped-images.spotifycdn.com"
    );

    public enum SearchSource {
        APPLE("Apple カタログ"),
        YOUTUBE("YouTube 検索"),
        SPOTIFY("Spotify 検索");

        private final String displayName;

        SearchSource(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public static SearchSource parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return APPLE;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "YOUTUBE", "YT" -> YOUTUBE;
                case "SPOTIFY", "SP" -> SPOTIFY;
                default -> APPLE;
            };
        }
    }

    public enum SubscriptionProvider {
        APPLE_MUSIC("Apple Music"),
        SPOTIFY("Spotify"),
        YOUTUBE("YouTube");

        private final String displayName;

        SubscriptionProvider(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public static SubscriptionProvider parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return APPLE_MUSIC;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "SPOTIFY", "SP" -> SPOTIFY;
                case "YOUTUBE", "YT", "YOUTUBE_MUSIC", "YTM" -> YOUTUBE;
                default -> APPLE_MUSIC;
            };
        }
    }

    public record CatalogSearchItem(
            SearchSource source,
            String title,
            String artist,
            String album,
            long durationMs,
            String url,
            String coverUrl,
            String sourceKey
    ) {
        public CatalogSearchItem {
            source = source == null ? SearchSource.APPLE : source;
            title = clampField(title, 200);
            artist = clampField(artist, 200);
            album = clampField(album, 200);
            durationMs = Math.max(0L, durationMs);
            url = clampField(url, MAX_URL_LENGTH);
            coverUrl = isAllowedThumbUrl(coverUrl) ? coverUrl.trim() : "";
            sourceKey = clampField(sourceKey, 128);
        }
    }

    public record PlaylistSummary(
            String id,
            SubscriptionProvider provider,
            String title,
            String coverUrl,
            int trackCount,
            String url,
            boolean bookmark
    ) {
        public PlaylistSummary {
            id = clampField(id, 128);
            provider = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
            title = clampField(title, 200);
            coverUrl = isAllowedThumbUrl(coverUrl) ? coverUrl.trim() : "";
            trackCount = Math.max(0, trackCount);
            url = clampField(url, MAX_URL_LENGTH);
        }
    }

    public record PlaylistTrackItem(
            String title,
            String artist,
            String album,
            long durationMs,
            String url,
            String coverUrl,
            String sourceKey
    ) {
        public PlaylistTrackItem {
            title = clampField(title, 200);
            artist = clampField(artist, 200);
            album = clampField(album, 200);
            durationMs = Math.max(0L, durationMs);
            url = clampField(url, MAX_URL_LENGTH);
            coverUrl = isAllowedThumbUrl(coverUrl) ? coverUrl.trim() : "";
            sourceKey = clampField(sourceKey, 128);
        }

        public CatalogSearchItem toSearchItem(SearchSource source) {
            return new CatalogSearchItem(source, title, artist, album, durationMs, url, coverUrl, sourceKey);
        }
    }

    public record OAuthTokenResult(
            String accessToken,
            String refreshToken,
            long expiresInSec,
            String error
    ) {
        public OAuthTokenResult {
            accessToken = accessToken == null ? "" : accessToken.trim();
            refreshToken = refreshToken == null ? "" : refreshToken.trim();
            expiresInSec = Math.max(0L, expiresInSec);
            error = error == null ? "" : error.trim();
        }

        public boolean ok() {
            return !accessToken.isEmpty() && error.isEmpty();
        }

        @Override
        public String toString() {
            return "OAuthTokenResult[ok=" + ok()
                    + ", hasAccess=" + !accessToken.isEmpty()
                    + ", hasRefresh=" + !refreshToken.isEmpty()
                    + ", expiresInSec=" + expiresInSec
                    + ", error=" + error + "]";
        }
    }

    private CatalogSearchModels() {
    }

    // ==================== Query, PKCE, and URL helpers ====================

    /**
     * Sanitizes a user search query: removes control characters, collapses whitespace, strips
     * leading hyphens (preventing CLI option ambiguity), and truncates safely within {@link #MAX_SEARCH_QUERY_LEN}.
     */
    public static String sanitizeSearchQuery(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_SEARCH_QUERY_LEN + 16));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c <= 0x1F || c == 0x7F || (c >= 0x80 && c <= 0x9F) || c == '`' || c == '"') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String collapsed = WHITESPACE.matcher(sb.toString()).replaceAll(" ").trim();
        while (collapsed.startsWith("-")) {
            collapsed = collapsed.substring(1).trim();
        }
        if (collapsed.length() > MAX_SEARCH_QUERY_LEN) {
            int cut = MAX_SEARCH_QUERY_LEN;
            if (Character.isHighSurrogate(collapsed.charAt(cut - 1))) {
                cut--;
            }
            collapsed = collapsed.substring(0, cut).trim();
        }
        return collapsed;
    }

    public static String urlEncode(String raw) {
        if (raw == null) {
            return "";
        }
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Generates a 43-character RFC 7636 PKCE code_verifier from SecureRandom. */
    public static String generateCodeVerifier() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Computes the RFC 7636 S256 code_challenge for a verifier. */
    public static String computeS256Challenge(String codeVerifier) {
        if (codeVerifier == null || codeVerifier.isEmpty()) {
            throw new IllegalArgumentException("codeVerifier must not be empty");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Generates a 32-character unguessable CSRF OAuth state token. */
    public static String generateStateToken() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Strict HTTPS:443 thumbnail URL allowlist for remote cover previews in Jukebox Tab 5.
     * Rejects non-HTTPS, custom ports, userinfo, IP literals, localhost, and unknown hosts.
     */
    public static boolean isAllowedThumbUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > MAX_URL_LENGTH || trimmed.startsWith("-")) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                return false;
            }
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getRawUserInfo() != null) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if (h.isEmpty()
                || "localhost".equals(h)
                || h.endsWith(".local")
                || h.endsWith(".internal")
                || h.contains(":")
                || h.contains("[")
                || IPV4_PATTERN.matcher(h).matches()) {
            return false;
        }
        if (EXACT_THUMB_HOSTS.contains(h)) {
            return true;
        }
        return h.endsWith(".mzstatic.com") || h.endsWith(".spotifycdn.com");
    }

    /** Upgrades Apple mzstatic thumbnail sizes (or replaces MusicKit {w}x{h}) to 200x200. */
    public static String normalizeArtworkUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String s = rawUrl.trim();
        if (s.contains("{w}") || s.contains("{h}")) {
            s = s.replace("{w}", "200").replace("{h}", "200");
        }
        if (s.startsWith("http://")) {
            s = "https://" + s.substring("http://".length());
        }
        if (!isAllowedThumbUrl(s)) {
            return "";
        }
        if (s.contains(".mzstatic.com/")) {
            s = MZSTATIC_SIZE.matcher(s).replaceFirst("/200x200bb.jpg");
        }
        return isAllowedThumbUrl(s) ? s : "";
    }

    // ==================== Catalog Search Parsers ====================

    public static List<CatalogSearchItem> parseItunesSearchJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_SEARCH_RESULTS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> results = asList(root.get("results"));
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        List<CatalogSearchItem> out = new ArrayList<>(Math.min(cap, results.size()));
        for (Object itemObj : results) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(itemObj);
            if (m == null) {
                continue;
            }
            String title = getString(m, "trackName");
            if (title.isBlank()) {
                continue;
            }
            String artist = getString(m, "artistName");
            String album = getString(m, "collectionName");
            long durationMs = Math.max(0L, getLong(m, "trackTimeMillis", 0L));
            String trackId = getIdString(m, "trackId");
            String url = getString(m, "trackViewUrl");
            String cover = normalizeArtworkUrl(getString(m, "artworkUrl100"));
            if (cover.isEmpty()) {
                cover = normalizeArtworkUrl(getString(m, "artworkUrl60"));
            }
            String sourceKey = trackId.isEmpty() ? "" : ("apple:" + trackId);
            out.add(new CatalogSearchItem(
                    SearchSource.APPLE,
                    title,
                    artist,
                    album,
                    durationMs,
                    url,
                    cover,
                    sourceKey
            ));
        }
        return List.copyOf(out);
    }

    public static List<CatalogSearchItem> parseYouTubeFlatSearchNdjson(
            String ndjson,
            int limit,
            int maxDurationSeconds
    ) {
        int cap = clampLimit(limit, MAX_SEARCH_RESULTS);
        if (ndjson == null || ndjson.isBlank()) {
            return List.of();
        }
        long maxDurMs = maxDurationSeconds > 0 ? maxDurationSeconds * 1000L : Long.MAX_VALUE;
        List<CatalogSearchItem> out = new ArrayList<>(cap);
        String[] lines = ndjson.split("\r?\n");
        for (String line : lines) {
            if (out.size() >= cap) {
                break;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            Map<String, Object> m = parseJsonObjectSafe(trimmed);
            if (m == null) {
                continue;
            }
            if (Boolean.TRUE.equals(m.get("is_live"))) {
                continue;
            }
            String liveStatus = getString(m, "live_status");
            if ("is_live".equalsIgnoreCase(liveStatus) || "is_upcoming".equalsIgnoreCase(liveStatus)) {
                continue;
            }
            String id = getString(m, "id");
            if (!YOUTUBE_VIDEO_ID.matcher(id).matches()) {
                continue;
            }
            String title = getString(m, "title");
            if (title.isBlank()) {
                continue;
            }
            double durSec = getDouble(m, "duration", 0.0);
            long durMs = durSec > 0.0 ? Math.round(durSec * 1000.0) : 0L;
            if (durMs <= 0L || durMs > maxDurMs) {
                continue;
            }
            String artist = firstNonBlank(getString(m, "channel"), getString(m, "uploader"));
            String cover = extractYouTubeThumb(m, id);
            String watchUrl = "https://www.youtube.com/watch?v=" + id;
            out.add(new CatalogSearchItem(
                    SearchSource.YOUTUBE,
                    title,
                    artist,
                    "",
                    durMs,
                    watchUrl,
                    cover,
                    "yt:" + id
            ));
        }
        return List.copyOf(out);
    }

    private static String extractYouTubeThumb(Map<String, Object> m, String videoId) {
        List<Object> thumbs = asList(m.get("thumbnails"));
        if (thumbs != null) {
            for (int i = thumbs.size() - 1; i >= 0; i--) {
                Map<String, Object> t = asMap(thumbs.get(i));
                if (t == null) continue;
                String candidate = normalizeArtworkUrl(getString(t, "url"));
                if (!candidate.isEmpty() && !isWebpThumbUrl(candidate)) {
                    return candidate;
                }
            }
        }
        String single = normalizeArtworkUrl(getString(m, "thumbnail"));
        if (!single.isEmpty() && !isWebpThumbUrl(single)) {
            return single;
        }
        return "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
    }

    private static boolean isWebpThumbUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String pathPart = q >= 0 ? lower.substring(0, q) : lower;
        String queryPart = q >= 0 ? lower.substring(q + 1) : "";
        // YouTube signed ?sqp=... URLs frequently return Content-Type: image/webp even with a .jpg path.
        boolean ytSignedSqp = lower.contains("ytimg.com/") && (queryPart.startsWith("sqp=") || queryPart.contains("&sqp="));
        return pathPart.endsWith(".webp") || pathPart.contains("/vi_webp/") || ytSignedSqp;
    }

    // ==================== OAuth & Subscription Parsers ====================

    public static OAuthTokenResult parseOAuthTokenResponse(String json) {
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return new OAuthTokenResult("", "", 0L, "invalid_json");
        }
        String err = getString(root, "error");
        String errDesc = getString(root, "error_description");
        if (!err.isBlank()) {
            return new OAuthTokenResult("", "", 0L, errDesc.isBlank() ? err : (err + ": " + errDesc));
        }
        String access = getString(root, "access_token");
        String refresh = getString(root, "refresh_token");
        long expiresIn = Math.max(0L, getLong(root, "expires_in", 3600L));
        if (access.isBlank()) {
            return new OAuthTokenResult("", "", 0L, "missing_access_token");
        }
        return new OAuthTokenResult(access, refresh, expiresIn, "");
    }

    public static String parseSpotifyMeJson(String json) {
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return "";
        }
        return firstNonBlank(getString(root, "display_name"), getString(root, "id"));
    }

    public static List<PlaylistSummary> parseSpotifyPlaylistsJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> items = asList(root.get("items"));
        if (items == null) {
            return List.of();
        }
        List<PlaylistSummary> out = new ArrayList<>(Math.min(cap, items.size()));
        for (Object obj : items) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(obj);
            if (m == null) continue;
            String id = getString(m, "id");
            String name = getString(m, "name");
            if (id.isBlank() || name.isBlank()) continue;
            String cover = extractFirstSpotifyImage(m.get("images"));
            int count = 0;
            Map<String, Object> tracksObj = asMap(m.get("tracks"));
            if (tracksObj != null) {
                count = (int) Math.max(0L, getLong(tracksObj, "total", 0L));
            }
            String url = "";
            Map<String, Object> ext = asMap(m.get("external_urls"));
            if (ext != null) {
                url = getString(ext, "spotify");
            }
            if (url.isBlank()) {
                url = "https://open.spotify.com/playlist/" + id;
            }
            out.add(new PlaylistSummary(id, SubscriptionProvider.SPOTIFY, name, cover, count, url, false));
        }
        return List.copyOf(out);
    }

    public static List<PlaylistTrackItem> parseSpotifyTracksJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> items = asList(root.get("items"));
        if (items == null) {
            return List.of();
        }
        List<PlaylistTrackItem> out = new ArrayList<>(Math.min(cap, items.size()));
        for (Object obj : items) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> entry = asMap(obj);
            if (entry == null) continue;
            Map<String, Object> track = asMap(entry.get("track"));
            if (track == null) {
                track = entry;
            }
            PlaylistTrackItem parsed = parseSpotifyTrackObject(track);
            if (parsed != null) {
                out.add(parsed);
            }
        }
        return List.copyOf(out);
    }

    public static List<CatalogSearchItem> parseSpotifySearchJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_SEARCH_RESULTS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        Map<String, Object> tracksObj = asMap(root.get("tracks"));
        List<Object> items = tracksObj == null ? null : asList(tracksObj.get("items"));
        if (items == null) {
            return List.of();
        }
        List<CatalogSearchItem> out = new ArrayList<>(Math.min(cap, items.size()));
        for (Object obj : items) {
            if (out.size() >= cap) {
                break;
            }
            PlaylistTrackItem t = parseSpotifyTrackObject(asMap(obj));
            if (t != null) {
                out.add(t.toSearchItem(SearchSource.SPOTIFY));
            }
        }
        return List.copyOf(out);
    }

    private static PlaylistTrackItem parseSpotifyTrackObject(Map<String, Object> track) {
        if (track == null || Boolean.TRUE.equals(track.get("is_local"))) {
            return null;
        }
        String title = getString(track, "name");
        if (title.isBlank()) {
            return null;
        }
        String id = getString(track, "id");
        String artist = joinArtistNames(track.get("artists"));
        String albumName = "";
        String cover = "";
        Map<String, Object> albumObj = asMap(track.get("album"));
        if (albumObj != null) {
            albumName = getString(albumObj, "name");
            cover = extractFirstSpotifyImage(albumObj.get("images"));
        }
        long durationMs = Math.max(0L, getLong(track, "duration_ms", 0L));
        String url = "";
        Map<String, Object> ext = asMap(track.get("external_urls"));
        if (ext != null) {
            url = getString(ext, "spotify");
        }
        if (url.isBlank() && !id.isBlank()) {
            url = "https://open.spotify.com/track/" + id;
        }
        String sourceKey = id.isBlank() ? "" : ("spotify:" + id);
        return new PlaylistTrackItem(title, artist, albumName, durationMs, url, cover, sourceKey);
    }

    private static String extractFirstSpotifyImage(Object imagesObj) {
        List<Object> images = asList(imagesObj);
        if (images == null || images.isEmpty()) {
            return "";
        }
        String fallback = "";
        for (Object imgObj : images) {
            Map<String, Object> m = asMap(imgObj);
            if (m == null) continue;
            String url = normalizeArtworkUrl(getString(m, "url"));
            if (url.isEmpty()) continue;
            if (fallback.isEmpty()) {
                fallback = url;
            }
            long w = getLong(m, "width", 0L);
            if (w >= 120L && w <= 400L) {
                return url;
            }
        }
        return fallback;
    }

    private static String joinArtistNames(Object artistsObj) {
        List<Object> list = asList(artistsObj);
        if (list == null || list.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            if (m == null) continue;
            String name = getString(m, "name");
            if (name.isBlank()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(name);
            if (sb.length() > 160) break;
        }
        return sb.toString();
    }

    public static String parseYouTubeChannelTitleJson(String json) {
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) return "";
        List<Object> items = asList(root.get("items"));
        if (items == null || items.isEmpty()) return "";
        Map<String, Object> first = asMap(items.get(0));
        if (first == null) return "";
        Map<String, Object> snippet = asMap(first.get("snippet"));
        return snippet == null ? "" : getString(snippet, "title");
    }

    public static List<PlaylistSummary> parseYouTubePlaylistsJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> items = asList(root.get("items"));
        if (items == null) {
            return List.of();
        }
        List<PlaylistSummary> out = new ArrayList<>(Math.min(cap, items.size()));
        for (Object obj : items) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(obj);
            if (m == null) continue;
            String id = getString(m, "id");
            Map<String, Object> snippet = asMap(m.get("snippet"));
            if (id.isBlank() || snippet == null) continue;
            String title = getString(snippet, "title");
            if (title.isBlank()) continue;
            String cover = extractYouTubeSnippetThumb(snippet);
            int count = 0;
            Map<String, Object> details = asMap(m.get("contentDetails"));
            if (details != null) {
                count = (int) Math.max(0L, getLong(details, "itemCount", 0L));
            }
            String url = "https://www.youtube.com/playlist?list=" + id;
            out.add(new PlaylistSummary(id, SubscriptionProvider.YOUTUBE, title, cover, count, url, false));
        }
        return List.copyOf(out);
    }

    public static List<PlaylistTrackItem> parseYouTubePlaylistItemsJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> items = asList(root.get("items"));
        if (items == null) {
            return List.of();
        }
        List<PlaylistTrackItem> out = new ArrayList<>(Math.min(cap, items.size()));
        for (Object obj : items) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(obj);
            if (m == null) continue;
            Map<String, Object> snippet = asMap(m.get("snippet"));
            if (snippet == null) continue;
            String title = getString(snippet, "title");
            if (title.isBlank()
                    || "Deleted video".equalsIgnoreCase(title)
                    || "Private video".equalsIgnoreCase(title)) {
                continue;
            }
            Map<String, Object> resId = asMap(snippet.get("resourceId"));
            String videoId = resId == null ? "" : getString(resId, "videoId");
            if (!YOUTUBE_VIDEO_ID.matcher(videoId).matches()) {
                continue;
            }
            String artist = firstNonBlank(
                    getString(snippet, "videoOwnerChannelTitle"),
                    getString(snippet, "channelTitle")
            );
            String cover = extractYouTubeSnippetThumb(snippet);
            if (cover.isEmpty()) {
                cover = "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg";
            }
            String url = "https://www.youtube.com/watch?v=" + videoId;
            out.add(new PlaylistTrackItem(title, artist, "", 0L, url, cover, "yt:" + videoId));
        }
        return List.copyOf(out);
    }

    private static String extractYouTubeSnippetThumb(Map<String, Object> snippet) {
        Map<String, Object> thumbs = asMap(snippet.get("thumbnails"));
        if (thumbs == null) return "";
        for (String key : new String[]{"medium", "high", "default", "standard"}) {
            Map<String, Object> t = asMap(thumbs.get(key));
            if (t == null) continue;
            String url = normalizeArtworkUrl(getString(t, "url"));
            if (!url.isEmpty()) return url;
        }
        return "";
    }

    public static List<PlaylistSummary> parseAppleMusicKitPlaylistsJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> data = asList(root.get("data"));
        if (data == null) {
            return List.of();
        }
        List<PlaylistSummary> out = new ArrayList<>(Math.min(cap, data.size()));
        for (Object obj : data) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(obj);
            if (m == null) continue;
            String id = getString(m, "id");
            Map<String, Object> attr = asMap(m.get("attributes"));
            if (id.isBlank() || attr == null) continue;
            String title = getString(attr, "name");
            if (title.isBlank()) continue;
            String cover = "";
            Map<String, Object> artwork = asMap(attr.get("artwork"));
            if (artwork != null) {
                cover = normalizeArtworkUrl(getString(artwork, "url"));
            }
            out.add(new PlaylistSummary(id, SubscriptionProvider.APPLE_MUSIC, title, cover, 0, "apple-library:" + id, false));
        }
        return List.copyOf(out);
    }

    public static List<PlaylistTrackItem> parseAppleMusicKitTracksJson(String json, int limit) {
        int cap = clampLimit(limit, MAX_PLAYLIST_ITEMS);
        Map<String, Object> root = parseJsonObjectSafe(json);
        if (root == null) {
            return List.of();
        }
        List<Object> data = asList(root.get("data"));
        if (data == null) {
            return List.of();
        }
        List<PlaylistTrackItem> out = new ArrayList<>(Math.min(cap, data.size()));
        for (Object obj : data) {
            if (out.size() >= cap) {
                break;
            }
            Map<String, Object> m = asMap(obj);
            if (m == null) continue;
            String id = getString(m, "id");
            Map<String, Object> attr = asMap(m.get("attributes"));
            if (attr == null) continue;
            String title = getString(attr, "name");
            if (title.isBlank()) continue;
            String artist = getString(attr, "artistName");
            String album = getString(attr, "albumName");
            long durationMs = Math.max(0L, getLong(attr, "durationInMillis", 0L));
            String cover = "";
            Map<String, Object> artwork = asMap(attr.get("artwork"));
            if (artwork != null) {
                cover = normalizeArtworkUrl(getString(artwork, "url"));
            }
            String url = getString(attr, "url");
            String sourceKey = id.isBlank() ? "" : ("apple-lib:" + id);
            out.add(new PlaylistTrackItem(title, artist, album, durationMs, url, cover, sourceKey));
        }
        return List.copyOf(out);
    }

    // ==================== Bounded Tolerant JSON Parser ====================

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseJsonObjectSafe(String json) {
        if (json == null || json.isBlank() || json.length() > MAX_JSON_INPUT_CHARS) {
            return null;
        }
        try {
            Object parsed = new BoundedParser(json).parseRoot();
            if (parsed instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static final class BoundedParser {
        private final String s;
        private final int len;
        private int pos;
        private int nodes;

        BoundedParser(String s) {
            this.s = s;
            this.len = s.length();
        }

        Object parseRoot() {
            skipWs();
            Object v = parseValue(0);
            return v;
        }

        private void countNode() {
            if (++nodes > MAX_JSON_NODES) {
                throw new IllegalArgumentException("JSON node limit exceeded");
            }
        }

        private Object parseValue(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw new IllegalArgumentException("JSON depth limit exceeded");
            }
            countNode();
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Unexpected EOF");
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++; // '{'
            skipWs();
            Map<String, Object> map = new LinkedHashMap<>();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < len) {
                skipWs();
                if (pos >= len || s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected key string");
                }
                String key = parseString();
                skipWs();
                if (pos >= len || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':'");
                }
                pos++;
                Object val = parseValue(depth);
                map.put(key, val);
                skipWs();
                if (pos < len && s.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < len && s.charAt(pos) == '}') {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("Expected ',' or '}'");
            }
            throw new IllegalArgumentException("Unterminated object");
        }

        private List<Object> parseArray(int depth) {
            pos++; // '['
            skipWs();
            List<Object> list = new ArrayList<>();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < len) {
                list.add(parseValue(depth));
                skipWs();
                if (pos < len && s.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < len && s.charAt(pos) == ']') {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("Expected ',' or ']'");
            }
            throw new IllegalArgumentException("Unterminated array");
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new IllegalArgumentException("Unterminated escape");
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > len) {
                                throw new IllegalArgumentException("Truncated unicode escape");
                            }
                            int code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            pos += 4;
                            sb.append((char) code);
                        }
                        default -> throw new IllegalArgumentException("Bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Object parseLiteral(String lit, Object value) {
            if (s.regionMatches(pos, lit, 0, lit.length())) {
                pos += lit.length();
                return value;
            }
            throw new IllegalArgumentException("Bad literal");
        }

        private Number parseNumber() {
            int start = pos;
            boolean isFloat = false;
            if (pos < len && s.charAt(pos) == '-') pos++;
            while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            if (pos < len && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            String token = s.substring(start, pos);
            if (!isFloat) {
                try {
                    return Long.parseLong(token);
                } catch (NumberFormatException ignored) {
                }
            }
            double d = Double.parseDouble(token);
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Non-finite number");
            }
            return d;
        }

        private void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }

    // ==================== Field extraction utilities ====================

    private static int clampLimit(int limit, int max) {
        if (limit <= 0) {
            return Math.min(10, max);
        }
        return Math.min(limit, max);
    }

    private static String clampField(String s, int maxLen) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        String trimmed = s.trim();
        if (trimmed.length() <= maxLen) {
            return trimmed;
        }
        int cut = maxLen;
        if (Character.isHighSurrogate(trimmed.charAt(cut - 1))) {
            cut--;
        }
        return trimmed.substring(0, cut);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object obj) {
        return obj instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object obj) {
        return obj instanceof List<?> l ? (List<Object>) l : null;
    }

    private static String getString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof String s ? s.trim() : "";
    }

    private static String getIdString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof String s) return s.trim();
        if (v instanceof Number n) return Long.toString(n.longValue());
        return "";
    }

    private static long getLong(Map<String, Object> m, String key, long def) {
        Object v = m.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        return def;
    }

    private static double getDouble(Map<String, Object> m, String key, double def) {
        Object v = m.get(key);
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : def;
        }
        return def;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return "";
    }
}
