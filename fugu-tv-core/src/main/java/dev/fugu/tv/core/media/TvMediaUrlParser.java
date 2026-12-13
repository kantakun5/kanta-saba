package dev.fugu.tv.core.media;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure URL-shape parser for Fugu TV media candidates. It performs no DNS or network
 * access and always returns {@code UNVERIFIED}/{@code UNKNOWN}; public/seekable
 * classification must be established by a later verification step.
 */
public final class TvMediaUrlParser {
    private static final Pattern YOUTUBE_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern NICO_ID = Pattern.compile("(sm|so|nm)[0-9]+");
    private static final Pattern NICO_LEGACY_ID = Pattern.compile("[0-9]+");
    private static final Set<String> YOUTUBE_HOSTS = Set.of(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
            "youtube-nocookie.com", "www.youtube-nocookie.com");

    private TvMediaUrlParser() {
    }

    public static Optional<TvMediaReference> parse(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.startsWith("-")) {
            return Optional.empty();
        }
        for (int i = 0; i < rawUrl.length(); i++) {
            char c = rawUrl.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\\') {
                return Optional.empty();
            }
        }
        URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (Exception e) {
            return Optional.empty();
        }
        String scheme = uri.getScheme();
        if (scheme == null || !scheme.equalsIgnoreCase("https") || uri.getUserInfo() != null) {
            return Optional.empty();
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return Optional.empty();
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return Optional.empty();
        }
        host = host.toLowerCase(Locale.ROOT);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        boolean liveHint = hasLiveSegment(path);

        Optional<TvMediaReference> youtube = parseYouTube(host, path, uri, liveHint);
        if (youtube.isPresent()) {
            return youtube;
        }
        Optional<TvMediaReference> nico = parseNico(host, path, liveHint);
        if (nico.isPresent()) {
            return nico;
        }
        return parseDirectMedia(host, path, uri, liveHint);
    }

    public static Optional<TvMediaReference> tryParse(String rawUrl) {
        return parse(rawUrl);
    }

    public static TvMediaReference parseOrThrow(String rawUrl) {
        return parse(rawUrl).orElseThrow(() -> new IllegalArgumentException("Unsupported or invalid media URL"));
    }

    public static TvMediaReference parseRequired(String rawUrl) {
        return parseOrThrow(rawUrl);
    }

    private static Optional<TvMediaReference> parseYouTube(String host, String path, URI uri, boolean liveHint) {
        if (host.equals("youtu.be")) {
            String id = firstSegment(path);
            if (YOUTUBE_ID.matcher(id).matches()) {
                return Optional.of(reference(id, "https://www.youtube.com/watch?v=" + id,
                        TvMediaReference.ServiceCandidate.YOUTUBE, false));
            }
            return Optional.empty();
        }
        if (!YOUTUBE_HOSTS.contains(host)) {
            return Optional.empty();
        }
        if (path.equals("/watch")) {
            String id = queryParam(uri.getRawQuery(), "v");
            if (id != null && YOUTUBE_ID.matcher(id).matches()) {
                return Optional.of(reference(id, "https://www.youtube.com/watch?v=" + id,
                        TvMediaReference.ServiceCandidate.YOUTUBE, liveHint));
            }
            return Optional.empty();
        }
        if (path.startsWith("/shorts/")) {
            String id = firstSegment(path.substring("/shorts/".length()));
            if (YOUTUBE_ID.matcher(id).matches()) {
                return Optional.of(reference(id, "https://www.youtube.com/shorts/" + id,
                        TvMediaReference.ServiceCandidate.YOUTUBE, false));
            }
            return Optional.empty();
        }
        if (path.startsWith("/live/")) {
            String id = firstSegment(path.substring("/live/".length()));
            if (YOUTUBE_ID.matcher(id).matches()) {
                return Optional.of(reference(id, "https://www.youtube.com/live/" + id,
                        TvMediaReference.ServiceCandidate.YOUTUBE, true));
            }
            return Optional.empty();
        }
        if (path.startsWith("/embed/") || path.startsWith("/v/")) {
            String rest = path.startsWith("/embed/") ? path.substring("/embed/".length()) : path.substring(3);
            String id = firstSegment(rest);
            if (YOUTUBE_ID.matcher(id).matches()) {
                return Optional.of(reference(id, "https://www.youtube.com/watch?v=" + id,
                        TvMediaReference.ServiceCandidate.YOUTUBE, false));
            }
        }
        return Optional.empty();
    }

    private static Optional<TvMediaReference> parseNico(String host, String path, boolean liveHint) {
        if (!(host.equals("nicovideo.jp") || host.equals("www.nicovideo.jp")
                || host.equals("sp.nicovideo.jp") || host.endsWith(".nicovideo.jp")
                || host.equals("nicovideo.com") || host.equals("www.nicovideo.com"))) {
            return Optional.empty();
        }
        if (!path.startsWith("/watch/")) {
            return Optional.empty();
        }
        String id = firstSegment(path.substring("/watch/".length()));
        if (NICO_ID.matcher(id).matches() || NICO_LEGACY_ID.matcher(id).matches()) {
            return Optional.of(reference(id, "https://www.nicovideo.jp/watch/" + id,
                    TvMediaReference.ServiceCandidate.NICO_NICO, liveHint));
        }
        return Optional.empty();
    }

    private static Optional<TvMediaReference> parseDirectMedia(String host, String path, URI uri, boolean liveHint) {
        String lowerPath = path.toLowerCase(Locale.ROOT);
        if (!(lowerPath.endsWith(".mp4") || lowerPath.endsWith(".webm"))) {
            return Optional.empty();
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return Optional.empty();
        }
        String authority = host.startsWith("[") ? host
                : (host.contains(":") ? "[" + host + "]" : host);
        String canonical = "https://" + authority + path;
        return Optional.of(reference(canonical, canonical,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, liveHint));
    }

    private static TvMediaReference reference(String normalizedId, String canonicalUrl,
            TvMediaReference.ServiceCandidate candidate, boolean liveHint) {
        return new TvMediaReference(normalizedId, canonicalUrl, candidate, liveHint,
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
    }

    private static boolean hasLiveSegment(String path) {
        for (String segment : path.split("/")) {
            if (segment.equalsIgnoreCase("live")) {
                return true;
            }
        }
        return false;
    }

    private static String firstSegment(String path) {
        if (path == null) {
            return "";
        }
        String rest = path;
        while (rest.startsWith("/")) {
            rest = rest.substring(1);
        }
        int slash = rest.indexOf('/');
        return slash >= 0 ? rest.substring(0, slash) : rest;
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }
}
