package dev.fugu.jukebox.core.ingest;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java classifier and metadata parser for public Spotify & Apple Music URLs.
 * Zero network I/O and bounded parsing for untrusted HTML/JSON payloads.
 */
public final class ExternalMusicUrlParser {
    public static final int MAX_ITEMS_CAP = 50;
    public static final int MAX_SEARCH_QUERY_LEN = 120;

    private static final Pattern SPOTIFY_ID_PATTERN = Pattern.compile("^[A-Za-z0-9]{10,40}$");
    private static final Pattern SPOTIFY_LOCALE_PREFIX = Pattern.compile("(?i)^intl-[a-z]{2}(?:-[a-z0-9]{2,4})?$");
    private static final Pattern APPLE_CC_PATTERN = Pattern.compile("^[a-zA-Z]{2}$");
    private static final Pattern APPLE_NUMERIC_ID = Pattern.compile("^[0-9]{4,20}$");
    private static final Pattern APPLE_PLAYLIST_ID = Pattern.compile("^pl\\.[A-Za-z0-9._-]{4,64}$");
    private static final Pattern ISO_DURATION_PATTERN = Pattern.compile(
            "(?i)^P(?:\\d+D)?T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?$"
    );

    private static final Pattern APPLE_TRACK_URL_ID = Pattern.compile("(?:[?&]i=|/song/(?:[^/]+/)?)([0-9]{4,20})");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    public enum SourceKind {
        DIRECT,
        SPOTIFY_TRACK,
        SPOTIFY_PLAYLIST,
        SPOTIFY_ALBUM,
        APPLE_SONG,
        APPLE_ALBUM,
        APPLE_PLAYLIST
    }

    public record ClassifiedUrl(
            SourceKind kind,
            String id,
            String secondaryId,
            String countryCode,
            String canonicalUrl
    ) {
        public ClassifiedUrl {
            kind = kind == null ? SourceKind.DIRECT : kind;
            id = id == null ? "" : id;
            secondaryId = secondaryId == null ? "" : secondaryId;
            countryCode = countryCode == null ? "" : countryCode;
            canonicalUrl = canonicalUrl == null ? "" : canonicalUrl;
        }

        public boolean isExternalMetadata() {
            return kind != SourceKind.DIRECT;
        }

        public boolean isCollection() {
            return kind == SourceKind.SPOTIFY_PLAYLIST
                    || kind == SourceKind.SPOTIFY_ALBUM
                    || kind == SourceKind.APPLE_ALBUM
                    || kind == SourceKind.APPLE_PLAYLIST;
        }
    }

    public record ResolvedTrackHint(
            String title,
            String artist,
            long durationMs,
            String coverUrl,
            String sourceKey
    ) {
        public ResolvedTrackHint {
            title = title == null ? "" : title;
            artist = artist == null ? "" : artist;
            durationMs = Math.max(0L, durationMs);
            coverUrl = coverUrl == null ? "" : coverUrl;
            sourceKey = sourceKey == null ? "" : sourceKey;
        }
    }

    public record ResolvedCollection(
            String collectionTitle,
            String coverUrl,
            List<ResolvedTrackHint> tracks
    ) {
        public ResolvedCollection {
            collectionTitle = collectionTitle == null ? "" : collectionTitle;
            coverUrl = coverUrl == null ? "" : coverUrl;
            tracks = tracks == null ? List.of() : List.copyOf(tracks);
        }

        public static final ResolvedCollection EMPTY = new ResolvedCollection("", "", List.of());
    }

    private ExternalMusicUrlParser() {
    }

    public static ClassifiedUrl classify(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return direct("");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("-")) {
            return direct(trimmed);
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                return direct(trimmed);
            }
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            return direct(trimmed);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return direct(trimmed);
        }
        if (uri.getRawUserInfo() != null) {
            return direct(trimmed);
        }
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) {
            return direct(trimmed);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return direct(trimmed);
        }
        String lowerHost = stripTrailingDot(host.trim()).toLowerCase(Locale.ROOT);

        if ("open.spotify.com".equals(lowerHost)) {
            return classifySpotify(uri, trimmed);
        }
        if ("music.apple.com".equals(lowerHost)) {
            return classifyApple(uri, trimmed);
        }
        return direct(trimmed);
    }

    private static ClassifiedUrl classifySpotify(URI uri, String rawUrl) {
        List<String> segments = splitPathSegments(uri.getRawPath());
        if (!segments.isEmpty() && SPOTIFY_LOCALE_PREFIX.matcher(segments.get(0)).matches()) {
            segments = segments.subList(1, segments.size());
        }
        if (segments.size() != 2) {
            return direct(rawUrl);
        }
        String type = segments.get(0).toLowerCase(Locale.ROOT);
        String entityId = segments.get(1);
        if (!SPOTIFY_ID_PATTERN.matcher(entityId).matches()) {
            return direct(rawUrl);
        }
        return switch (type) {
            case "track" -> new ClassifiedUrl(
                    SourceKind.SPOTIFY_TRACK, entityId, "", "",
                    "https://open.spotify.com/track/" + entityId
            );
            case "playlist" -> new ClassifiedUrl(
                    SourceKind.SPOTIFY_PLAYLIST, entityId, "", "",
                    "https://open.spotify.com/playlist/" + entityId
            );
            case "album" -> new ClassifiedUrl(
                    SourceKind.SPOTIFY_ALBUM, entityId, "", "",
                    "https://open.spotify.com/album/" + entityId
            );
            default -> direct(rawUrl);
        };
    }

    private static ClassifiedUrl classifyApple(URI uri, String rawUrl) {
        List<String> segments = splitPathSegments(uri.getRawPath());
        if (segments.isEmpty()) {
            return direct(rawUrl);
        }
        String cc = "jp";
        int idx = 0;
        if (APPLE_CC_PATTERN.matcher(segments.get(0)).matches()) {
            cc = segments.get(0).toLowerCase(Locale.ROOT);
            idx = 1;
        }
        List<String> rem = segments.subList(idx, segments.size());
        if (rem.size() != 2 && rem.size() != 3) {
            return direct(rawUrl);
        }
        if (rem.size() == 3) {
            String slug = rem.get(1);
            if (slug.isEmpty() || "..".equals(slug) || ".".equals(slug)) {
                return direct(rawUrl);
            }
        }
        String type = rem.get(0).toLowerCase(Locale.ROOT);
        String entityId = rem.get(rem.size() - 1);
        return switch (type) {
            case "album" -> {
                if (!APPLE_NUMERIC_ID.matcher(entityId).matches()) {
                    yield direct(rawUrl);
                }
                QueryParamResult iParam = findQueryParam(uri.getRawQuery(), "i");
                if (iParam.present()) {
                    if (!APPLE_NUMERIC_ID.matcher(iParam.value()).matches()) {
                        yield direct(rawUrl);
                    }
                    String songId = iParam.value();
                    yield new ClassifiedUrl(
                            SourceKind.APPLE_SONG, songId, entityId, cc,
                            "https://music.apple.com/" + cc + "/album/" + entityId + "?i=" + songId
                    );
                }
                yield new ClassifiedUrl(
                        SourceKind.APPLE_ALBUM, entityId, "", cc,
                        "https://music.apple.com/" + cc + "/album/" + entityId
                );
            }
            case "song" -> {
                if (!APPLE_NUMERIC_ID.matcher(entityId).matches()) {
                    yield direct(rawUrl);
                }
                yield new ClassifiedUrl(
                        SourceKind.APPLE_SONG, entityId, "", cc,
                        "https://music.apple.com/" + cc + "/song/" + entityId
                );
            }
            case "playlist" -> {
                if (!APPLE_PLAYLIST_ID.matcher(entityId).matches() || entityId.contains("..")) {
                    yield direct(rawUrl);
                }
                yield new ClassifiedUrl(
                        SourceKind.APPLE_PLAYLIST, entityId, "", cc,
                        "https://music.apple.com/" + cc + "/playlist/x/" + entityId
                );
            }
            default -> direct(rawUrl);
        };
    }

    public static ResolvedCollection parseSpotifyEmbedHtml(String html, SourceKind kind, String entityId, int maxItems) {
        if (html == null || html.isBlank() || kind == null || maxItems <= 0) {
            return ResolvedCollection.EMPTY;
        }
        int cap = Math.min(MAX_ITEMS_CAP, maxItems);
        String cleanEntityId = entityId == null ? "" : entityId.trim();

        String nextDataJson = extractScriptBodyByAttr(html, "id", "__NEXT_DATA__");
        if (nextDataJson != null && !nextDataJson.isBlank()) {
            try {
                Object parsed = BoundedJson.parse(nextDataJson);
                if (parsed instanceof Map<?, ?> rootObj) {
                    Map<String, Object> root = asStringMap(rootObj);
                    Map<String, Object> entity = findSpotifyEntity(root);
                    if (!entity.isEmpty()) {
                        String entityCover = extractSpotifyCoverUrl(entity);
                        if (kind == SourceKind.SPOTIFY_TRACK) {
                            String title = cleanText(firstNonBlank(
                                    optString(entity, "name"),
                                    optString(entity, "title")
                            ));
                            String artist = extractSpotifyArtists(entity);
                            long durationMs = extractSpotifyDurationMs(entity);
                            if (!title.isEmpty()) {
                                String key = cleanEntityId.isEmpty() ? "" : ("spotify:" + cleanEntityId);
                                return new ResolvedCollection(
                                        title,
                                        entityCover,
                                        List.of(new ResolvedTrackHint(title, artist, durationMs, entityCover, key))
                                );
                            }
                        } else if (kind == SourceKind.SPOTIFY_PLAYLIST || kind == SourceKind.SPOTIFY_ALBUM) {
                            String collectionTitle = cleanText(firstNonBlank(
                                    optString(entity, "name"),
                                    optString(entity, "title")
                            ));
                            List<Object> trackList = optList(entity, "trackList");
                            List<ResolvedTrackHint> tracks = new ArrayList<>();
                            for (Object itemObj : trackList) {
                                if (tracks.size() >= cap) {
                                    break;
                                }
                                if (!(itemObj instanceof Map<?, ?> rawItem)) {
                                    continue;
                                }
                                Map<String, Object> item = asStringMap(rawItem);
                                String title = cleanText(firstNonBlank(
                                        optString(item, "title"),
                                        optString(item, "name")
                                ));
                                if (title.isEmpty()) {
                                    continue;
                                }
                                String artist = extractSpotifyArtists(item);
                                long durationMs = extractSpotifyDurationMs(item);
                                String itemCover = extractSpotifyCoverUrl(item);
                                if (itemCover.isEmpty()) {
                                    itemCover = entityCover;
                                }
                                String sourceKey = extractSpotifyTrackSourceKey(item);
                                tracks.add(new ResolvedTrackHint(title, artist, durationMs, itemCover, sourceKey));
                            }
                            if (!tracks.isEmpty()) {
                                return new ResolvedCollection(collectionTitle, entityCover, tracks);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fall back to OpenGraph tags below
            }
        }

        // OpenGraph fallback
        Map<String, String> meta = extractMetaTags(html);
        String ogTitle = cleanText(meta.getOrDefault("og:title", ""));
        String ogDesc = cleanText(meta.getOrDefault("og:description", ""));
        String ogImage = safeHttpUrlOrEmpty(meta.getOrDefault("og:image", ""));
        if (kind == SourceKind.SPOTIFY_TRACK && !ogTitle.isEmpty()) {
            String parsedTitle = ogTitle;
            String parsedArtist = "";
            // Spotify og:title often looks like "Title - song and lyrics by Artist | Spotify"
            int pipeIdx = ogTitle.lastIndexOf('|');
            if (pipeIdx > 0 && indexOfIgnoreCaseAscii(ogTitle, "spotify", pipeIdx) >= 0) {
                parsedTitle = ogTitle.substring(0, pipeIdx).trim();
            }
            final String byMarker = " - song and lyrics by ";
            int byIdx = indexOfIgnoreCaseAscii(parsedTitle, byMarker, 0);
            if (byIdx > 0) {
                parsedArtist = parsedTitle.substring(byIdx + byMarker.length()).trim();
                parsedTitle = parsedTitle.substring(0, byIdx).trim();
            } else if (!ogDesc.isEmpty()) {
                int dotIdx = ogDesc.indexOf('·');
                if (dotIdx > 0) {
                    String candidate = ogDesc.substring(0, dotIdx).trim();
                    if (!candidate.toLowerCase(Locale.ROOT).startsWith("listen to ")) {
                        parsedArtist = candidate;
                    }
                }
            }
            if (!parsedTitle.isEmpty()) {
                String key = cleanEntityId.isEmpty() ? "" : ("spotify:" + cleanEntityId);
                return new ResolvedCollection(
                        parsedTitle,
                        ogImage,
                        List.of(new ResolvedTrackHint(parsedTitle, parsedArtist, 0L, ogImage, key))
                );
            }
        }
        return ResolvedCollection.EMPTY;
    }

    public static ResolvedCollection parseSpotifyOEmbedJson(String json, String entityId) {
        if (json == null || json.isBlank()) {
            return ResolvedCollection.EMPTY;
        }
        String cleanEntityId = entityId == null ? "" : entityId.trim();
        try {
            Object parsed = BoundedJson.parse(json);
            if (!(parsed instanceof Map<?, ?> rawMap)) {
                return ResolvedCollection.EMPTY;
            }
            Map<String, Object> obj = asStringMap(rawMap);
            String title = cleanText(optString(obj, "title"));
            if (title.isEmpty()) {
                return ResolvedCollection.EMPTY;
            }
            String artist = cleanText(optString(obj, "author_name"));
            String thumb = safeHttpUrlOrEmpty(optString(obj, "thumbnail_url"));
            String key = cleanEntityId.isEmpty() ? "" : ("spotify:" + cleanEntityId);
            return new ResolvedCollection(
                    title,
                    thumb,
                    List.of(new ResolvedTrackHint(title, artist, 0L, thumb, key))
            );
        } catch (Exception ignored) {
            return ResolvedCollection.EMPTY;
        }
    }

    public static ResolvedCollection parseAppleItunesLookupJson(String json, SourceKind kind, int maxItems) {
        if (json == null || json.isBlank() || maxItems <= 0) {
            return ResolvedCollection.EMPTY;
        }
        int cap = Math.min(MAX_ITEMS_CAP, maxItems);
        try {
            Object parsed = BoundedJson.parse(json);
            if (!(parsed instanceof Map<?, ?> rawMap)) {
                return ResolvedCollection.EMPTY;
            }
            Map<String, Object> root = asStringMap(rawMap);
            List<Object> results = optList(root, "results");
            String collectionTitle = "";
            String collectionCover = "";
            List<ResolvedTrackHint> tracks = new ArrayList<>();

            for (Object itemObj : results) {
                if (!(itemObj instanceof Map<?, ?> rawItem)) {
                    continue;
                }
                Map<String, Object> item = asStringMap(rawItem);
                String wrapperType = optString(item, "wrapperType");
                if ("collection".equalsIgnoreCase(wrapperType)) {
                    if (collectionTitle.isEmpty()) {
                        collectionTitle = cleanText(optString(item, "collectionName"));
                    }
                    if (collectionCover.isEmpty()) {
                        collectionCover = upgradeAppleArtworkUrl(optString(item, "artworkUrl100"));
                    }
                    continue;
                }
                if ("track".equalsIgnoreCase(wrapperType) && "song".equalsIgnoreCase(optString(item, "kind"))) {
                    if (tracks.size() >= cap) {
                        continue;
                    }
                    String title = cleanText(optString(item, "trackName"));
                    if (title.isEmpty()) {
                        continue;
                    }
                    String artist = cleanText(optString(item, "artistName"));
                    String itemCollection = cleanText(optString(item, "collectionName"));
                    if (collectionTitle.isEmpty() && !itemCollection.isEmpty()) {
                        collectionTitle = itemCollection;
                    }
                    long durationMs = optLong(item, "trackTimeMillis", 0L);
                    String cover = upgradeAppleArtworkUrl(optString(item, "artworkUrl100"));
                    if (cover.isEmpty()) {
                        cover = collectionCover;
                    } else if (collectionCover.isEmpty()) {
                        collectionCover = cover;
                    }
                    String trackId = optIdString(item, "trackId");
                    String sourceKey = trackId.isEmpty() ? "" : ("apple:" + trackId);
                    tracks.add(new ResolvedTrackHint(title, artist, durationMs, cover, sourceKey));
                }
            }
            if (tracks.isEmpty()) {
                return ResolvedCollection.EMPTY;
            }
            if (kind == SourceKind.APPLE_SONG && collectionTitle.isEmpty()) {
                collectionTitle = tracks.get(0).title();
            }
            return new ResolvedCollection(collectionTitle, collectionCover, tracks);
        } catch (Exception ignored) {
            return ResolvedCollection.EMPTY;
        }
    }

    public static ResolvedCollection parseApplePlaylistHtml(String html, String playlistId, int maxItems) {
        if (html == null || html.isBlank() || maxItems <= 0) {
            return ResolvedCollection.EMPTY;
        }
        int cap = Math.min(MAX_ITEMS_CAP, maxItems);
        List<String> jsonLdBlocks = extractAllScriptBodiesByAttr(html, "type", "application/ld+json");
        for (String block : jsonLdBlocks) {
            if (block.isBlank()) {
                continue;
            }
            try {
                Object parsed = BoundedJson.parse(block);
                Map<String, Object> playlistObj = findMusicPlaylistNode(parsed);
                if (playlistObj != null) {
                    String collectionTitle = cleanText(optString(playlistObj, "name"));
                    String coverUrl = extractJsonLdImageUrl(playlistObj.get("image"));
                    List<Object> rawTracks = extractJsonLdTrackList(playlistObj);
                    List<ResolvedTrackHint> tracks = new ArrayList<>();
                    for (Object rawTrack : rawTracks) {
                        if (tracks.size() >= cap) {
                            break;
                        }
                        if (!(rawTrack instanceof Map<?, ?> rawMap)) {
                            continue;
                        }
                        Map<String, Object> trackMap = unwrapListItem(asStringMap(rawMap));
                        String title = cleanText(optString(trackMap, "name"));
                        if (title.isEmpty()) {
                            continue;
                        }
                        String artist = extractJsonLdArtist(trackMap);
                        long durationMs = parseIso8601DurationMs(optString(trackMap, "duration"));
                        String trackCover = extractJsonLdImageUrl(trackMap.get("image"));
                        if (trackCover.isEmpty()) {
                            trackCover = coverUrl;
                        }
                        String sourceKey = extractAppleTrackSourceKey(trackMap);
                        tracks.add(new ResolvedTrackHint(title, artist, durationMs, trackCover, sourceKey));
                    }
                    if (!tracks.isEmpty()) {
                        return new ResolvedCollection(collectionTitle, coverUrl, tracks);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // OpenGraph fallback
        Map<String, String> meta = extractMetaTags(html);
        List<String> songTags = extractAllMetaValues(html, "music:song");
        if (!songTags.isEmpty()) {
            String collectionTitle = cleanText(meta.getOrDefault("og:title", ""));
            String coverUrl = safeHttpUrlOrEmpty(meta.getOrDefault("og:image", ""));
            List<ResolvedTrackHint> tracks = new ArrayList<>();
            for (String rawSong : songTags) {
                if (tracks.size() >= cap) {
                    break;
                }
                String val = cleanText(rawSong);
                if (val.isEmpty()) {
                    continue;
                }
                if (val.startsWith("http://") || val.startsWith("https://")) {
                    ResolvedTrackHint fromUrl = parseAppleSongMetaUrl(val, coverUrl);
                    if (fromUrl != null) {
                        tracks.add(fromUrl);
                    }
                } else {
                    tracks.add(new ResolvedTrackHint(val, "", 0L, coverUrl, ""));
                }
            }
            if (!tracks.isEmpty()) {
                return new ResolvedCollection(collectionTitle, coverUrl, tracks);
            }
        }
        return ResolvedCollection.EMPTY;
    }

    public static String buildYouTubeSearchQuery(ResolvedTrackHint hint) {
        if (hint == null) {
            return "";
        }
        String cleanTitle = sanitizeQueryPart(hint.title());
        if (cleanTitle.isEmpty()) {
            return "";
        }
        String cleanArtist = sanitizeQueryPart(hint.artist());
        String combined;
        if (cleanArtist.isEmpty()
                || cleanTitle.toLowerCase(Locale.ROOT).contains(cleanArtist.toLowerCase(Locale.ROOT))) {
            combined = cleanTitle;
        } else {
            combined = cleanArtist + " - " + cleanTitle;
        }
        combined = WHITESPACE_PATTERN.matcher(combined).replaceAll(" ").trim();
        while (combined.startsWith("-")) {
            combined = combined.substring(1).trim();
        }
        if (combined.length() > MAX_SEARCH_QUERY_LEN) {
            int cut = MAX_SEARCH_QUERY_LEN;
            if (cut > 0 && Character.isHighSurrogate(combined.charAt(cut - 1))) {
                cut--;
            }
            combined = combined.substring(0, cut).trim();
        }
        while (combined.startsWith("-")) {
            combined = combined.substring(1).trim();
        }
        return combined;
    }

    public static long parseIso8601DurationMs(String iso) {
        if (iso == null || iso.isBlank()) {
            return 0L;
        }
        String trimmed = iso.trim();
        Matcher m = ISO_DURATION_PATTERN.matcher(trimmed);
        if (!m.matches()) {
            return 0L;
        }
        String hStr = m.group(1);
        String mStr = m.group(2);
        String sStr = m.group(3);
        if (hStr == null && mStr == null && sStr == null) {
            return 0L;
        }
        try {
            double totalSec = 0.0;
            if (hStr != null) {
                totalSec += Long.parseLong(hStr) * 3600.0;
            }
            if (mStr != null) {
                totalSec += Long.parseLong(mStr) * 60.0;
            }
            if (sStr != null) {
                totalSec += Double.parseDouble(sStr);
            }
            if (!Double.isFinite(totalSec) || totalSec <= 0.0 || totalSec > 86_400.0 * 7.0) {
                return 0L;
            }
            return Math.max(1L, Math.round(totalSec * 1000.0));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String sanitizeQueryPart(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == '\u00A0') {
                sb.append(' ');
            } else if (Character.isISOControl(c) || c == '"' || c == '\'' || c == '`') {
                // strip C0/DEL/C1 control chars, quotes, and backticks
            } else {
                sb.append(c);
            }
        }
        String collapsed = WHITESPACE_PATTERN.matcher(sb.toString()).replaceAll(" ").trim();
        while (collapsed.startsWith("-")) {
            collapsed = collapsed.substring(1).trim();
        }
        return collapsed;
    }

    private static ClassifiedUrl direct(String canonicalUrl) {
        return new ClassifiedUrl(SourceKind.DIRECT, "", "", "", canonicalUrl);
    }

    private static List<String> splitPathSegments(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return List.of();
        }
        String[] parts = rawPath.split("/");
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return out;
    }

    private record QueryParamResult(boolean present, String value) {
    }

    private static QueryParamResult findQueryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return new QueryParamResult(false, "");
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equals(k)) {
                String v = eq >= 0 ? pair.substring(eq + 1) : "";
                return new QueryParamResult(true, v);
            }
        }
        return new QueryParamResult(false, "");
    }

    private static int indexOfIgnoreCaseAscii(String haystack, String asciiNeedle, int fromIndex) {
        if (haystack == null || asciiNeedle == null) {
            return -1;
        }
        int needleLen = asciiNeedle.length();
        if (needleLen == 0) {
            return Math.max(0, Math.min(fromIndex, haystack.length()));
        }
        int max = haystack.length() - needleLen;
        for (int i = Math.max(0, fromIndex); i <= max; i++) {
            if (haystack.regionMatches(true, i, asciiNeedle, 0, needleLen)) {
                return i;
            }
        }
        return -1;
    }

    private static String stripTrailingDot(String host) {
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    private static Map<String, Object> findSpotifyEntity(Map<String, Object> root) {
        Map<String, Object> props = optMap(root, "props");
        Map<String, Object> pageProps = optMap(props, "pageProps");
        Map<String, Object> state = optMap(pageProps, "state");
        Map<String, Object> data = optMap(state, "data");
        Map<String, Object> entity = optMap(data, "entity");
        if (!entity.isEmpty()) {
            return entity;
        }
        if (!data.isEmpty() && (data.containsKey("name") || data.containsKey("trackList"))) {
            return data;
        }
        return optMap(root, "entity");
    }

    private static String extractSpotifyArtists(Map<String, Object> obj) {
        List<Object> artists = optList(obj, "artists");
        if (!artists.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (Object a : artists) {
                if (a instanceof Map<?, ?> am) {
                    String name = cleanText(optString(asStringMap(am), "name"));
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                } else if (a instanceof String s) {
                    String name = cleanText(s);
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                }
            }
            if (!names.isEmpty()) {
                return String.join(", ", names);
            }
        }
        return cleanText(optString(obj, "subtitle"));
    }

    private static long extractSpotifyDurationMs(Map<String, Object> obj) {
        long d = optLong(obj, "duration", 0L);
        if (d > 0L) {
            return d;
        }
        return optLong(obj, "duration_ms", 0L);
    }

    private static String extractSpotifyCoverUrl(Map<String, Object> entity) {
        Map<String, Object> visualIdentity = optMap(entity, "visualIdentity");
        String fromVisual = pickBestImageUrl(optList(visualIdentity, "image"));
        if (!fromVisual.isEmpty()) {
            return fromVisual;
        }
        Map<String, Object> coverArt = optMap(entity, "coverArt");
        String fromCoverArt = pickBestImageUrl(optList(coverArt, "sources"));
        if (!fromCoverArt.isEmpty()) {
            return fromCoverArt;
        }
        return pickBestImageUrl(optList(entity, "images"));
    }

    private static String pickBestImageUrl(List<Object> candidates) {
        String bestUrl = "";
        int bestWidth = -1;
        for (Object c : candidates) {
            if (!(c instanceof Map<?, ?> cm)) {
                continue;
            }
            Map<String, Object> m = asStringMap(cm);
            String url = safeHttpUrlOrEmpty(optString(m, "url"));
            if (url.isEmpty()) {
                continue;
            }
            int width = (int) Math.max(
                    optLong(m, "maxWidth", 0L),
                    optLong(m, "width", 0L)
            );
            if (bestUrl.isEmpty() || width > bestWidth) {
                bestUrl = url;
                bestWidth = width;
            }
        }
        return bestUrl;
    }

    private static String extractSpotifyTrackSourceKey(Map<String, Object> item) {
        String uri = optString(item, "uri");
        if (uri.startsWith("spotify:track:")) {
            String id = uri.substring("spotify:track:".length()).trim();
            if (SPOTIFY_ID_PATTERN.matcher(id).matches()) {
                return "spotify:" + id;
            }
        }
        String id = optString(item, "id");
        if (SPOTIFY_ID_PATTERN.matcher(id).matches()) {
            return "spotify:" + id;
        }
        return "";
    }

    private static String upgradeAppleArtworkUrl(String raw) {
        String safe = safeHttpUrlOrEmpty(raw);
        if (safe.isEmpty()) {
            return "";
        }
        if (safe.contains("100x100bb")) {
            return safe.replace("100x100bb", "600x600bb");
        }
        return safe.replace("100x100", "600x600");
    }

    private static Map<String, Object> findMusicPlaylistNode(Object parsed) {
        if (parsed instanceof Map<?, ?> rawMap) {
            Map<String, Object> m = asStringMap(rawMap);
            if (isMusicPlaylistType(m.get("@type"))) {
                return m;
            }
            List<Object> graph = optList(m, "@graph");
            for (Object node : graph) {
                Map<String, Object> found = findMusicPlaylistNode(node);
                if (found != null) {
                    return found;
                }
            }
        } else if (parsed instanceof List<?> list) {
            for (Object node : list) {
                Map<String, Object> found = findMusicPlaylistNode(node);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean isMusicPlaylistType(Object typeVal) {
        if (typeVal instanceof String s) {
            return "MusicPlaylist".equalsIgnoreCase(s.trim());
        }
        if (typeVal instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && "MusicPlaylist".equalsIgnoreCase(s.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Object> extractJsonLdTrackList(Map<String, Object> playlistObj) {
        Object trackVal = playlistObj.get("track");
        if (trackVal == null) {
            trackVal = playlistObj.get("tracks");
        }
        if (trackVal == null) {
            trackVal = playlistObj.get("itemListElement");
        }
        if (trackVal instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        if (trackVal instanceof Map<?, ?> single) {
            return List.of(single);
        }
        return List.of();
    }

    private static Map<String, Object> unwrapListItem(Map<String, Object> map) {
        Object nested = map.get("item");
        if (nested instanceof Map<?, ?> nestedMap) {
            return asStringMap(nestedMap);
        }
        return map;
    }

    private static String extractJsonLdArtist(Map<String, Object> trackMap) {
        Object artistVal = trackMap.get("byArtist");
        if (artistVal == null) {
            artistVal = trackMap.get("author");
        }
        if (artistVal instanceof String s) {
            return cleanText(s);
        }
        if (artistVal instanceof Map<?, ?> m) {
            return cleanText(optString(asStringMap(m), "name"));
        }
        if (artistVal instanceof List<?> list) {
            List<String> names = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof String s) {
                    String c = cleanText(s);
                    if (!c.isEmpty()) names.add(c);
                } else if (item instanceof Map<?, ?> m) {
                    String c = cleanText(optString(asStringMap(m), "name"));
                    if (!c.isEmpty()) names.add(c);
                }
            }
            return String.join(", ", names);
        }
        return "";
    }

    private static String extractJsonLdImageUrl(Object imageVal) {
        if (imageVal instanceof String s) {
            return safeHttpUrlOrEmpty(s);
        }
        if (imageVal instanceof Map<?, ?> m) {
            return safeHttpUrlOrEmpty(optString(asStringMap(m), "url"));
        }
        if (imageVal instanceof List<?> list) {
            for (Object item : list) {
                String candidate = extractJsonLdImageUrl(item);
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return "";
    }

    private static String extractAppleTrackSourceKey(Map<String, Object> trackMap) {
        String url = firstNonBlank(optString(trackMap, "url"), optString(trackMap, "@id"));
        if (url.isEmpty()) {
            return "";
        }
        Matcher m = APPLE_TRACK_URL_ID.matcher(url);
        if (m.find()) {
            return "apple:" + m.group(1);
        }
        return "";
    }

    private static ResolvedTrackHint parseAppleSongMetaUrl(String url, String coverUrl) {
        String rawPath;
        String rawQuery = "";
        try {
            URI uri = new URI(url);
            rawPath = uri.getRawPath();
            rawQuery = uri.getRawQuery() == null ? "" : uri.getRawQuery();
        } catch (URISyntaxException e) {
            int schemeIdx = url.indexOf("://");
            if (schemeIdx < 0) {
                return null;
            }
            int pathStart = url.indexOf('/', schemeIdx + 3);
            if (pathStart < 0) {
                return null;
            }
            int fragIdx = url.indexOf('#', pathStart);
            String withoutFrag = fragIdx >= 0 ? url.substring(pathStart, fragIdx) : url.substring(pathStart);
            int queryIdx = withoutFrag.indexOf('?');
            if (queryIdx >= 0) {
                rawPath = withoutFrag.substring(0, queryIdx);
                rawQuery = withoutFrag.substring(queryIdx + 1);
            } else {
                rawPath = withoutFrag;
            }
        }
        List<String> segs = splitPathSegments(rawPath);
        String songId = "";
        QueryParamResult iParam = findQueryParam(rawQuery, "i");
        if (iParam.present() && APPLE_NUMERIC_ID.matcher(iParam.value()).matches()) {
            songId = iParam.value();
        } else if (!segs.isEmpty() && APPLE_NUMERIC_ID.matcher(segs.get(segs.size() - 1)).matches()) {
            songId = segs.get(segs.size() - 1);
        }
        String slug = segs.size() >= 3 ? segs.get(segs.size() - 2) : "";
        String decodedSlug = decodeUrlPathSlug(slug);
        String title = cleanText(decodedSlug.replace('-', ' '));
        if (title.isEmpty()) {
            return null;
        }
        return new ResolvedTrackHint(title, "", 0L, coverUrl, songId.isEmpty() ? "" : ("apple:" + songId));
    }

    private static String decodeUrlPathSlug(String slug) {
        if (slug == null || slug.isEmpty() || slug.indexOf('%') < 0) {
            return slug == null ? "" : slug;
        }
        try {
            return URLDecoder.decode(slug.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return slug;
        }
    }

    @FunctionalInterface
    private interface AttrConsumer {
        void accept(String name, String value);
    }

    private static String extractScriptBodyByAttr(String html, String attrName, String expectedValue) {
        List<String> matches = scanScriptsByAttr(html, attrName, expectedValue, true);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static List<String> extractAllScriptBodiesByAttr(String html, String attrName, String expectedValue) {
        return scanScriptsByAttr(html, attrName, expectedValue, false);
    }

    private static List<String> scanScriptsByAttr(String html, String attrName, String expectedValue, boolean firstOnly) {
        List<String> out = new ArrayList<>();
        if (html == null || html.isEmpty()) {
            return out;
        }
        int len = html.length();
        int pos = 0;
        while (pos < len) {
            int start = indexOfTagStart(html, "<script", pos);
            if (start < 0) {
                break;
            }
            int afterName = start + 7;
            if (afterName >= len) {
                break;
            }
            char boundary = html.charAt(afterName);
            if (!Character.isWhitespace(boundary) && boundary != '>' && boundary != '/') {
                pos = afterName;
                continue;
            }
            int tagClose = findTagClose(html, afterName);
            if (tagClose < 0) {
                break;
            }
            int closeStart = findClosingScriptTag(html, tagClose + 1);
            if (closeStart < 0) {
                break;
            }
            int closeEnd = html.indexOf('>', closeStart + 8);
            if (closeEnd < 0) {
                break;
            }
            if (hasHtmlAttr(html, afterName, tagClose, attrName, expectedValue)) {
                out.add(html.substring(tagClose + 1, closeStart).trim());
                if (firstOnly) {
                    return out;
                }
            }
            pos = closeEnd + 1;
        }
        return out;
    }

    private static boolean hasHtmlAttr(String html, int attrsStart, int attrsEnd, String attrName, String expectedValue) {
        if (attrsStart >= attrsEnd) {
            return false;
        }
        final boolean[] matched = {false};
        parseHtmlAttributes(html, attrsStart, attrsEnd, (name, val) -> {
            if (!matched[0] && attrName.equalsIgnoreCase(name)) {
                String decoded = decodeHtmlEntities(val).trim();
                if (expectedValue.equalsIgnoreCase(decoded)) {
                    matched[0] = true;
                }
            }
        });
        return matched[0];
    }

    private static Map<String, String> extractMetaTags(String html) {
        Map<String, String> out = new LinkedHashMap<>();
        scanMetaTags(html, (key, content) -> out.putIfAbsent(key.toLowerCase(Locale.ROOT), content));
        return out;
    }

    private static List<String> extractAllMetaValues(String html, String targetKey) {
        List<String> out = new ArrayList<>();
        scanMetaTags(html, (key, content) -> {
            if (targetKey.equalsIgnoreCase(key)) {
                out.add(content);
            }
        });
        return out;
    }

    private static void scanMetaTags(String html, AttrConsumer consumer) {
        if (html == null || html.isEmpty()) {
            return;
        }
        int len = html.length();
        int pos = 0;
        while (pos < len) {
            int start = indexOfTagStart(html, "<meta", pos);
            if (start < 0) {
                break;
            }
            int afterName = start + 5;
            if (afterName >= len) {
                break;
            }
            char boundary = html.charAt(afterName);
            if (!Character.isWhitespace(boundary) && boundary != '>' && boundary != '/') {
                pos = afterName;
                continue;
            }
            int tagClose = findTagClose(html, afterName);
            if (tagClose < 0) {
                break;
            }
            final String[] fields = {"", "", ""}; // [0]=property, [1]=name, [2]=content
            parseHtmlAttributes(html, afterName, tagClose, (rawKey, rawVal) -> {
                String k = rawKey.toLowerCase(Locale.ROOT);
                if ("property".equals(k)) {
                    fields[0] = decodeHtmlEntities(rawVal).toLowerCase(Locale.ROOT);
                } else if ("name".equals(k)) {
                    fields[1] = decodeHtmlEntities(rawVal).toLowerCase(Locale.ROOT);
                } else if ("content".equals(k)) {
                    fields[2] = decodeHtmlEntities(rawVal);
                }
            });
            String key = !fields[0].isEmpty() ? fields[0] : fields[1];
            if (!key.isEmpty() && !fields[2].isEmpty()) {
                consumer.accept(key, fields[2]);
            }
            pos = tagClose + 1;
        }
    }

    private static int indexOfTagStart(String html, String lowerPrefix, int fromIndex) {
        int len = html.length();
        int prefixLen = lowerPrefix.length();
        int pos = Math.max(0, fromIndex);
        while (pos <= len - prefixLen) {
            int lt = html.indexOf('<', pos);
            if (lt < 0 || lt > len - prefixLen) {
                return -1;
            }
            if (html.regionMatches(true, lt, lowerPrefix, 0, prefixLen)) {
                return lt;
            }
            pos = lt + 1;
        }
        return -1;
    }

    private static int findTagClose(String html, int fromIndex) {
        int len = html.length();
        char quote = 0;
        for (int i = fromIndex; i < len; i++) {
            char c = html.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static int findClosingScriptTag(String html, int fromIndex) {
        int len = html.length();
        int pos = Math.max(0, fromIndex);
        while (pos <= len - 9) {
            int lt = html.indexOf('<', pos);
            if (lt < 0 || lt > len - 9) {
                return -1;
            }
            if (html.regionMatches(true, lt, "</script", 0, 8)) {
                int after = lt + 8;
                char c = html.charAt(after);
                if (c == '>') {
                    return lt;
                }
                if (Character.isWhitespace(c)) {
                    int p = after + 1;
                    while (p < len && Character.isWhitespace(html.charAt(p))) {
                        p++;
                    }
                    if (p < len && html.charAt(p) == '>') {
                        return lt;
                    }
                }
                pos = after;
                continue;
            }
            pos = lt + 1;
        }
        return -1;
    }

    private static void parseHtmlAttributes(String html, int start, int end, AttrConsumer consumer) {
        int i = start;
        while (i < end) {
            char c = html.charAt(i);
            if (Character.isWhitespace(c) || c == '/' || !isAttrNameChar(c)) {
                i++;
                continue;
            }
            int nameStart = i;
            i++;
            while (i < end && isAttrNameChar(html.charAt(i))) {
                i++;
            }
            int nameEnd = i;
            while (i < end && Character.isWhitespace(html.charAt(i))) {
                i++;
            }
            if (i >= end || html.charAt(i) != '=') {
                continue;
            }
            i++;
            while (i < end && Character.isWhitespace(html.charAt(i))) {
                i++;
            }
            if (i >= end) {
                break;
            }
            char q = html.charAt(i);
            if (q == '"' || q == '\'') {
                i++;
                int valStart = i;
                int closeQ = html.indexOf(q, i);
                if (closeQ < 0 || closeQ >= end) {
                    i = end;
                } else {
                    consumer.accept(html.substring(nameStart, nameEnd), html.substring(valStart, closeQ));
                    i = closeQ + 1;
                }
            } else {
                int valStart = i;
                while (i < end) {
                    char vc = html.charAt(i);
                    if (Character.isWhitespace(vc) || vc == '"' || vc == '\''
                            || vc == '=' || vc == '<' || vc == '>' || vc == '`') {
                        break;
                    }
                    i++;
                }
                if (i > valStart) {
                    consumer.accept(html.substring(nameStart, nameEnd), html.substring(valStart, i));
                }
            }
        }
    }

    private static boolean isAttrNameChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == ':' || c == '-';
    }

    private static String decodeHtmlEntities(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int firstAmp = input.indexOf('&');
        if (firstAmp < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        sb.append(input, 0, firstAmp);
        int i = firstAmp;
        while (i < len) {
            char c = input.charAt(i);
            if (c != '&') {
                int nextAmp = input.indexOf('&', i);
                if (nextAmp < 0) {
                    sb.append(input, i, len);
                    break;
                }
                sb.append(input, i, nextAmp);
                i = nextAmp;
                continue;
            }
            int semi = findEntitySemicolon(input, i + 1, len);
            if (semi > i + 1) {
                String decoded = decodeSingleEntity(input, i + 1, semi);
                if (decoded != null) {
                    sb.append(decoded);
                    i = semi + 1;
                    continue;
                }
            }
            sb.append('&');
            i++;
        }
        return sb.toString();
    }

    private static int findEntitySemicolon(String input, int start, int len) {
        int limit = Math.min(len, start + 16);
        for (int j = start; j < limit; j++) {
            char c = input.charAt(j);
            if (c == ';') {
                return j;
            }
            if (c == '&' || c == '<' || Character.isWhitespace(c)) {
                return -1;
            }
        }
        return -1;
    }

    private static String decodeSingleEntity(String input, int start, int end) {
        int entityLen = end - start;
        if (entityLen <= 0) {
            return null;
        }
        if (input.charAt(start) == '#') {
            if (entityLen == 1) {
                return null;
            }
            boolean hex = input.charAt(start + 1) == 'x' || input.charAt(start + 1) == 'X';
            int numStart = hex ? start + 2 : start + 1;
            if (numStart >= end) {
                return null;
            }
            for (int k = numStart; k < end; k++) {
                char d = input.charAt(k);
                if (hex) {
                    boolean isHex = (d >= '0' && d <= '9') || (d >= 'a' && d <= 'f') || (d >= 'A' && d <= 'F');
                    if (!isHex) {
                        return null;
                    }
                } else if (d < '0' || d > '9') {
                    return null;
                }
            }
            int cp;
            try {
                cp = Integer.parseInt(input, numStart, end, hex ? 16 : 10);
            } catch (NumberFormatException e) {
                return "";
            }
            if (cp >= 0x20
                    && !Character.isISOControl(cp)
                    && !(cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)
                    && Character.isValidCodePoint(cp)) {
                return new String(Character.toChars(cp));
            }
            return "";
        }
        return switch (entityLen) {
            case 2 -> {
                if (input.regionMatches(start, "lt", 0, 2)) yield "<";
                if (input.regionMatches(start, "gt", 0, 2)) yield ">";
                yield null;
            }
            case 3 -> input.regionMatches(start, "amp", 0, 3) ? "&" : null;
            case 4 -> {
                if (input.regionMatches(start, "quot", 0, 4)) yield "\"";
                if (input.regionMatches(start, "apos", 0, 4)) yield "'";
                yield null;
            }
            default -> null;
        };
    }

    private static String cleanText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00A0' || c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return WHITESPACE_PATTERN.matcher(sb.toString()).replaceAll(" ").trim();
    }

    private static String safeHttpUrlOrEmpty(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return trimmed;
        }
        return "";
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b == null ? "" : b;
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringMap(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    private static String optString(Map<String, Object> m, String key) {
        if (m == null) return "";
        Object v = m.get(key);
        return v instanceof String s ? s : "";
    }

    private static String optIdString(Map<String, Object> m, String key) {
        if (m == null) return "";
        Object v = m.get(key);
        if (v instanceof String s) return s.trim();
        if (v instanceof Long l) return Long.toString(l);
        if (v instanceof Integer i) return Integer.toString(i);
        if (v instanceof Number n) return Long.toString(n.longValue());
        return "";
    }

    private static long optLong(Map<String, Object> m, String key, long def) {
        if (m == null) return def;
        Object v = m.get(key);
        if (v instanceof Long l) return l;
        if (v instanceof Integer i) return i.longValue();
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? Math.round(d) : def;
        }
        return def;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> optMap(Map<String, Object> m, String key) {
        if (m == null) return Map.of();
        Object v = m.get(key);
        return v instanceof Map<?, ?> sub ? (Map<String, Object>) sub : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> optList(Map<String, Object> m, String key) {
        if (m == null) return List.of();
        Object v = m.get(key);
        return v instanceof List<?> list ? (List<Object>) list : List.of();
    }

    /**
     * Bounded pure-Java RFC 8259 JSON parser for untrusted external metadata payloads.
     */
    private static final class BoundedJson {
        private static final int MAX_DEPTH = 32;
        private static final int MAX_STRING_LENGTH = 65_536;
        private static final int MAX_ARRAY_SIZE = 4_096;
        private static final int MAX_OBJECT_KEYS = 1_024;
        private static final int MAX_INPUT_CHARS = 2 * 1024 * 1024;

        private final String src;
        private final int len;
        private int pos;

        private BoundedJson(String src) {
            this.src = src;
            this.len = src.length();
        }

        static Object parse(String json) {
            if (json == null || json.length() > MAX_INPUT_CHARS) {
                throw new IllegalArgumentException("JSON input null or exceeds max size");
            }
            BoundedJson p = new BoundedJson(json);
            Object v = p.parseValue(0);
            p.skipWs();
            if (p.pos != p.len) {
                throw new IllegalArgumentException("Trailing data at " + p.pos);
            }
            return v;
        }

        private Object parseValue(int depth) {
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Unexpected EOF");
            }
            char c = src.charAt(pos);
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
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON depth exceeded");
            }
            pos++;
            skipWs();
            Map<String, Object> map = new LinkedHashMap<>();
            if (pos < len && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= len || src.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected key at " + pos);
                }
                String key = parseString();
                skipWs();
                if (pos >= len || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                Object val = parseValue(depth);
                if (map.size() < MAX_OBJECT_KEYS) {
                    map.put(key, val);
                }
                skipWs();
                if (pos >= len) {
                    throw new IllegalArgumentException("Unterminated object");
                }
                char next = src.charAt(pos);
                if (next == '}') {
                    pos++;
                    return map;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' at " + pos);
                }
                pos++;
            }
        }

        private List<Object> parseArray(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON depth exceeded");
            }
            pos++;
            skipWs();
            List<Object> list = new ArrayList<>();
            if (pos < len && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                Object val = parseValue(depth);
                if (list.size() < MAX_ARRAY_SIZE) {
                    list.add(val);
                }
                skipWs();
                if (pos >= len) {
                    throw new IllegalArgumentException("Unterminated array");
                }
                char next = src.charAt(pos);
                if (next == ']') {
                    pos++;
                    return list;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' at " + pos);
                }
                pos++;
            }
        }

        private String parseString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) throw new IllegalArgumentException("Unterminated escape");
                    char esc = src.charAt(pos++);
                    char out = switch (esc) {
                        case '"' -> '"';
                        case '\\' -> '\\';
                        case '/' -> '/';
                        case 'b' -> '\b';
                        case 'f' -> '\f';
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        case 'u' -> parseHex4();
                        default -> throw new IllegalArgumentException("Bad escape");
                    };
                    if (sb.length() < MAX_STRING_LENGTH) {
                        sb.append(out);
                    }
                } else if (sb.length() < MAX_STRING_LENGTH) {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private char parseHex4() {
            if (pos + 4 > len) throw new IllegalArgumentException("Incomplete unicode escape");
            int v = Integer.parseInt(src.substring(pos, pos + 4), 16);
            pos += 4;
            return (char) v;
        }

        private Object parseLiteral(String expected, Object value) {
            if (pos + expected.length() > len || !src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("Invalid literal at " + pos);
            }
            pos += expected.length();
            return value;
        }

        private Number parseNumber() {
            int start = pos;
            if (src.charAt(pos) == '-') pos++;
            while (pos < len && isDigit(src.charAt(pos))) pos++;
            boolean flt = false;
            if (pos < len && src.charAt(pos) == '.') {
                flt = true;
                pos++;
                while (pos < len && isDigit(src.charAt(pos))) pos++;
            }
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                flt = true;
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                while (pos < len && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            if (!flt) {
                try {
                    return Long.parseLong(raw);
                } catch (NumberFormatException ignored) {
                }
            }
            double d = Double.parseDouble(raw);
            if (!Double.isFinite(d)) throw new IllegalArgumentException("Non-finite number");
            return d;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void skipWs() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }
}
