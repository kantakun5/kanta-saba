package dev.fugu.media.gateway;

import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Allowlisted Discord server emoji proxy with bounded disk LRU cache, safe 64x64 transcoding,
 * ETag / 304 support, and optional non-production fixture directory.
 */
public final class EmojiProxyService {
    public static final int MAX_CATALOG_BYTES = 256 * 1024;
    public static final long DEFAULT_MAX_CACHE_BYTES = 64L * 1024L * 1024L;
    public static final int MAX_FETCH_BYTES = InspectService.DEFAULT_MAX_BYTES;
    public static final int TARGET_EDGE = 64;
    public static final int MAX_FRAMES = 32;
    public static final int MIN_DELAY_MS = 67;
    public static final String CACHE_CONTROL = "private, max-age=86400";

    public record EmojiReply(
            int status, String contentType, byte[] body, String etag, String cacheControl) {
        static EmojiReply json(int status, String json) {
            return new EmojiReply(
                    status,
                    "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8),
                    null,
                    "no-store");
        }

        static EmojiReply ok(String contentType, byte[] body, String etag) {
            return new EmojiReply(200, contentType, body, etag, CACHE_CONTROL);
        }

        static EmojiReply notModified(String etag) {
            return new EmojiReply(304, null, new byte[0], etag, CACHE_CONTROL);
        }
    }

    private static final class CacheEntry {
        final String ext;
        final String contentType;
        final int size;
        String etag;

        CacheEntry(String ext, String contentType, int size, String etag) {
            this.ext = ext;
            this.contentType = contentType;
            this.size = size;
            this.etag = etag;
        }
    }

    private record CachedEmoji(String contentType, byte[] bytes, String etag) {}

    private record DiskSeed(String key, String ext, String contentType, int size, long mtimeMs) {}

    private final EmojiCatalogStore catalog;
    private final Path cacheRoot;
    private final Path fixtureDir;
    private final DiscordCdnFetcher.Transport transport;
    private final InspectService inspect;
    private final long maxCacheBytes;
    private final Object cacheLock = new Object();
    private final Map<String, CacheEntry> cacheIndex = new LinkedHashMap<>(64, 0.75f, true);
    private long totalCacheBytes;

    public EmojiProxyService(EmojiCatalogStore catalog, Path cacheRoot, Path fixtureDir)
            throws IOException {
        this(
                catalog,
                cacheRoot,
                fixtureDir,
                DiscordCdnFetcher.http(3000, 10_000, MAX_FETCH_BYTES),
                DEFAULT_MAX_CACHE_BYTES);
    }

    public EmojiProxyService(
            EmojiCatalogStore catalog,
            Path cacheRoot,
            Path fixtureDir,
            DiscordCdnFetcher.Transport transport,
            long maxCacheBytes)
            throws IOException {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.cacheRoot = Objects.requireNonNull(cacheRoot, "cacheRoot").toAbsolutePath().normalize();
        this.fixtureDir = fixtureDir == null ? null : fixtureDir.toAbsolutePath().normalize();
        this.transport = Objects.requireNonNull(transport, "transport");
        this.inspect = new InspectService(MAX_FETCH_BYTES);
        this.maxCacheBytes = Math.max(1024L, maxCacheBytes);
        Files.createDirectories(this.cacheRoot);
        reloadFromDisk();
    }

    public EmojiReply handleCatalog(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_CATALOG\"}");
        }
        if (raw.length > MAX_CATALOG_BYTES) {
            return EmojiReply.json(413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
        }
        String json;
        try {
            json = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw))
                    .toString();
        } catch (CharacterCodingException ex) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_UTF8\"}");
        }
        Map<String, Object> root;
        try {
            root = new JsonParser(json).parseObjectEnd();
        } catch (IllegalArgumentException ex) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_JSON\"}");
        }
        for (String key : root.keySet()) {
            if (!"version".equals(key) && !"emojis".equals(key)) {
                return EmojiReply.json(400, "{\"ok\":false,\"code\":\"UNEXPECTED_FIELD\"}");
            }
        }
        Object versionObj = root.get("version");
        if (!(versionObj instanceof String version) || version.length() > 128 || hasControlChar(version)) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_CATALOG\"}");
        }
        Object emojisObj = root.get("emojis");
        if (!(emojisObj instanceof List<?> list)) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_CATALOG\"}");
        }
        if (list.size() > EmojiCatalogStore.MAX_ENTRIES) {
            return EmojiReply.json(400, "{\"ok\":false,\"code\":\"TOO_MANY_EMOJIS\"}");
        }
        Map<String, Boolean> parsed = new LinkedHashMap<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_CATALOG\"}");
            }
            for (Object key : map.keySet()) {
                if (!"id".equals(key) && !"animated".equals(key)) {
                    return EmojiReply.json(400, "{\"ok\":false,\"code\":\"UNEXPECTED_FIELD\"}");
                }
            }
            Object idObj = map.get("id");
            Object animObj = map.get("animated");
            if (!(idObj instanceof String id) || !EmojiCatalogStore.isValidId(id)) {
                return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_EMOJI_ID\"}");
            }
            if (!(animObj instanceof Boolean animated)) {
                return EmojiReply.json(400, "{\"ok\":false,\"code\":\"BAD_CATALOG\"}");
            }
            parsed.put(id, animated);
        }
        catalog.replace(version, parsed);
        return EmojiReply.json(
                200,
                "{\"ok\":true,\"count\":"
                        + parsed.size()
                        + ",\"version\":\""
                        + GatewayActions.escape(version)
                        + "\"}");
    }

    public EmojiReply handleGet(String id, Boolean animParam, String accept, String ifNoneMatch) {
        Optional<EmojiCatalogStore.Entry> entryOpt = catalog.get(id);
        if (entryOpt.isEmpty()) {
            return EmojiReply.json(404, "{\"ok\":false,\"code\":\"UNKNOWN_EMOJI\"}");
        }
        EmojiCatalogStore.Entry entry = entryOpt.get();
        boolean wantAnim = animParam != null ? animParam : PreviewEncoder.wantsAnimation(accept);
        boolean effectiveAnim = entry.animated() && wantAnim;
        String cacheKey = id + (effectiveAnim ? "-anim" : "-still");

        CachedEmoji cached = readFromCache(cacheKey);
        if (cached != null) {
            if (matchesIfNoneMatch(ifNoneMatch, cached.etag())) {
                return EmojiReply.notModified(cached.etag());
            }
            return EmojiReply.ok(cached.contentType(), cached.bytes(), cached.etag());
        }

        DiscordCdnFetcher.Download downloaded;
        try {
            downloaded = loadSourceBytes(id, effectiveAnim);
        } catch (DiscordCdnFetcher.CdnRejected ex) {
            return EmojiReply.json(502, "{\"ok\":false,\"code\":\"" + GatewayActions.escape(ex.code()) + "\"}");
        } catch (IOException ex) {
            return EmojiReply.json(502, "{\"ok\":false,\"code\":\"CDN_IO\"}");
        }

        InspectService.Result inspected = inspect.inspect(downloaded.body(), downloaded.contentType());
        if (!inspected.ok()) {
            return EmojiReply.json(415, "{\"ok\":false,\"code\":\"" + GatewayActions.escape(inspected.code()) + "\"}");
        }
        Optional<String> mime = InspectService.detectImageMime(downloaded.body());
        if (mime.isEmpty()) {
            return EmojiReply.json(415, "{\"ok\":false,\"code\":\"BAD_MAGIC\"}");
        }
        PreviewPng.Result transcoded =
                effectiveAnim && "image/gif".equals(mime.get())
                        ? GifPreview.encodeBounded(
                                downloaded.body(), true, TARGET_EDGE, MAX_FRAMES, MIN_DELAY_MS)
                        : PreviewPng.encodeBoundedStill(downloaded.body(), TARGET_EDGE);
        if (!transcoded.ok()) {
            return EmojiReply.json(415, "{\"ok\":false,\"code\":\"" + GatewayActions.escape(transcoded.code()) + "\"}");
        }
        byte[] outBytes = transcoded.png();
        String outType = transcoded.contentType();
        String etag = computeEtag(outBytes);
        writeToCache(cacheKey, outType, outBytes, etag);
        if (matchesIfNoneMatch(ifNoneMatch, etag)) {
            return EmojiReply.notModified(etag);
        }
        return EmojiReply.ok(outType, outBytes, etag);
    }

    long cacheBytes() {
        synchronized (cacheLock) {
            return totalCacheBytes;
        }
    }

    int cacheCount() {
        synchronized (cacheLock) {
            return cacheIndex.size();
        }
    }

    private DiscordCdnFetcher.Download loadSourceBytes(String id, boolean effectiveAnim)
            throws IOException, DiscordCdnFetcher.CdnRejected {
        if (fixtureDir != null) {
            DiscordCdnFetcher.Download fromFixture = loadFromFixture(id, effectiveAnim);
            if (fromFixture != null) {
                return fromFixture;
            }
        }
        if (effectiveAnim) {
            URI gifUri = URI.create("https://cdn.discordapp.com/emojis/" + id + ".gif?size=64&quality=lossless");
            try {
                return DiscordCdnFetcher.follow(
                        gifUri, transport, MAX_FETCH_BYTES, DiscordCdnFetcher.MAX_REDIRECTS);
            } catch (IOException | DiscordCdnFetcher.CdnRejected ex) {
                URI pngUri = URI.create("https://cdn.discordapp.com/emojis/" + id + ".png?size=64");
                return DiscordCdnFetcher.follow(
                        pngUri, transport, MAX_FETCH_BYTES, DiscordCdnFetcher.MAX_REDIRECTS);
            }
        }
        URI pngUri = URI.create("https://cdn.discordapp.com/emojis/" + id + ".png?size=64");
        return DiscordCdnFetcher.follow(
                pngUri, transport, MAX_FETCH_BYTES, DiscordCdnFetcher.MAX_REDIRECTS);
    }

    private DiscordCdnFetcher.Download loadFromFixture(String id, boolean effectiveAnim) throws IOException {
        String[] candidates = effectiveAnim ? new String[] {id + ".gif", id + ".png"} : new String[] {id + ".png", id + ".gif"};
        for (String name : candidates) {
            Path candidate = fixtureDir.resolve(name).normalize();
            if (!candidate.startsWith(fixtureDir) || !Files.isRegularFile(candidate)) {
                continue;
            }
            long size = Files.size(candidate);
            if (size <= 0 || size > MAX_FETCH_BYTES) {
                continue;
            }
            byte[] bytes = Files.readAllBytes(candidate);
            String ctype = name.endsWith(".gif") ? "image/gif" : "image/png";
            return new DiscordCdnFetcher.Download(bytes, ctype);
        }
        return null;
    }

    private CachedEmoji readFromCache(String cacheKey) {
        CacheEntry entry;
        Path file;
        synchronized (cacheLock) {
            entry = cacheIndex.get(cacheKey);
            if (entry == null) {
                return null;
            }
            file = cacheRoot.resolve(cacheKey + entry.ext);
        }
        byte[] bytes;
        try {
            if (!Files.isRegularFile(file)) {
                evictKey(cacheKey);
                return null;
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            evictKey(cacheKey);
            return null;
        }
        String etag = entry.etag;
        if (etag == null) {
            etag = computeEtag(bytes);
            synchronized (cacheLock) {
                CacheEntry current = cacheIndex.get(cacheKey);
                if (current == entry) {
                    current.etag = etag;
                }
            }
        }
        return new CachedEmoji(entry.contentType, bytes, etag);
    }

    private void evictKey(String cacheKey) {
        synchronized (cacheLock) {
            CacheEntry removed = cacheIndex.remove(cacheKey);
            if (removed != null) {
                totalCacheBytes = Math.max(0L, totalCacheBytes - removed.size);
            }
        }
    }

    private void writeToCache(String cacheKey, String contentType, byte[] bytes, String etag) {
        if (bytes.length > maxCacheBytes) {
            return;
        }
        String ext = AnimPng.CONTENT_TYPE.equals(contentType) ? ".fani" : ".png";
        String otherExt = ".fani".equals(ext) ? ".png" : ".fani";
        synchronized (cacheLock) {
            CacheEntry prev = cacheIndex.get(cacheKey);
            long prevSize = prev == null ? 0L : prev.size;
            evictIfNeeded(bytes.length - prevSize, cacheKey);
            try {
                writeAtomic(cacheRoot.resolve(cacheKey + ext), bytes);
            } catch (IOException ignored) {
                // Cache failure is non-fatal; keep existing prev entry intact and serve transcoded bytes.
                return;
            }
            if (prev != null) {
                totalCacheBytes = Math.max(0L, totalCacheBytes - prev.size);
            }
            try {
                Files.deleteIfExists(cacheRoot.resolve(cacheKey + otherExt));
            } catch (IOException ignored) {
                // Best-effort cleanup of alternate extension.
            }
            cacheIndex.put(cacheKey, new CacheEntry(ext, contentType, bytes.length, etag));
            totalCacheBytes += bytes.length;
        }
    }

    private void evictIfNeeded(long deltaBytes, String protectedKey) {
        Iterator<Map.Entry<String, CacheEntry>> it = cacheIndex.entrySet().iterator();
        while (totalCacheBytes + deltaBytes > maxCacheBytes && it.hasNext()) {
            Map.Entry<String, CacheEntry> eldest = it.next();
            if (protectedKey != null && protectedKey.equals(eldest.getKey())) {
                continue;
            }
            Path eldestFile = cacheRoot.resolve(eldest.getKey() + eldest.getValue().ext);
            try {
                Files.deleteIfExists(eldestFile);
                totalCacheBytes = Math.max(0L, totalCacheBytes - eldest.getValue().size);
                it.remove(); // Only deduct and deregister once delete succeeds.
            } catch (IOException ignored) {
                // Windows NTFS may lock a file during concurrent read; skip and try next eldest.
            }
        }
    }

    private void reloadFromDisk() throws IOException {
        List<DiskSeed> seeds = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheRoot)) {
            for (Path file : stream) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String name = file.getFileName().toString();
                if (name.startsWith("emoji-") && name.endsWith(".tmp")) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // Best-effort sweep of leftover temp files.
                    }
                    continue;
                }
                String ext;
                String contentType;
                if (name.endsWith(".png")) {
                    ext = ".png";
                    contentType = "image/png";
                } else if (name.endsWith(".fani")) {
                    ext = ".fani";
                    contentType = AnimPng.CONTENT_TYPE;
                } else {
                    continue;
                }
                String key = name.substring(0, name.length() - ext.length());
                if (!isValidCacheKey(key)) {
                    continue;
                }
                long size = Files.size(file);
                if (size <= 0 || size > maxCacheBytes) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // Best-effort cleanup of invalid/oversized file.
                    }
                    continue;
                }
                long mtime = Files.getLastModifiedTime(file).toMillis();
                seeds.add(new DiskSeed(key, ext, contentType, (int) size, mtime));
            }
        }
        seeds.sort(Comparator.comparingLong(DiskSeed::mtimeMs));
        synchronized (cacheLock) {
            for (DiskSeed seed : seeds) {
                CacheEntry overwritten =
                        cacheIndex.put(
                                seed.key(),
                                new CacheEntry(seed.ext(), seed.contentType(), seed.size(), null));
                if (overwritten != null) {
                    totalCacheBytes = Math.max(0L, totalCacheBytes - overwritten.size);
                    try {
                        Files.deleteIfExists(cacheRoot.resolve(seed.key() + overwritten.ext));
                    } catch (IOException ignored) {
                        // Best-effort cleanup of stale duplicate extension.
                    }
                }
                totalCacheBytes += seed.size();
            }
            evictIfNeeded(0L, null);
        }
    }

    private static boolean isValidCacheKey(String key) {
        int dash = key.indexOf('-');
        if (dash <= 0) {
            return false;
        }
        String id = key.substring(0, dash);
        String suffix = key.substring(dash);
        return EmojiCatalogStore.isValidId(id) && ("-still".equals(suffix) || "-anim".equals(suffix));
    }

    private void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(cacheRoot, "emoji-", ".tmp");
        try {
            Files.write(tmp, bytes);
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    return;
                } catch (AtomicMoveNotSupportedException ex) {
                    break;
                } catch (AccessDeniedException ex) {
                    if (attempt == 2) {
                        break;
                    }
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (AccessDeniedException ex) {
                Files.copy(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String computeEtag(byte[] bytes) {
        return "\"" + Sha256.hex(Sha256.digest(bytes)).substring(0, 16) + "\"";
    }

    private static boolean matchesIfNoneMatch(String header, String etag) {
        if (header == null || header.isBlank() || etag == null) {
            return false;
        }
        String trimmed = header.trim();
        if ("*".equals(trimmed)) {
            return true;
        }
        for (String part : trimmed.split(",")) {
            if (etag.equals(part.trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < 0x20) {
                return true;
            }
        }
        return false;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Map<String, Object> parseObjectEnd() {
            skipWs();
            Map<String, Object> map = parseObject(0);
            skipWs();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
            return map;
        }

        private Object parseValue(int depth) {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object value = parseValue(depth + 1);
                if (map.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("duplicate key: " + key);
                }
                skipWs();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray(int depth) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth + 1));
                skipWs();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control char in JSON string");
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("dangling escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            char unit = parseHexEscape();
                            if (Character.isHighSurrogate(unit)) {
                                if (pos + 6 > src.length()
                                        || src.charAt(pos) != '\\'
                                        || src.charAt(pos + 1) != 'u') {
                                    throw new IllegalArgumentException("unpaired high surrogate");
                                }
                                pos += 2;
                                char low = parseHexEscape();
                                if (!Character.isLowSurrogate(low)) {
                                    throw new IllegalArgumentException("unpaired high surrogate");
                                }
                                out.append(unit).append(low);
                            } else if (Character.isLowSurrogate(unit)) {
                                throw new IllegalArgumentException("unpaired low surrogate");
                            } else {
                                out.append(unit);
                            }
                        }
                        default -> throw new IllegalArgumentException("invalid escape: " + esc);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("invalid null at " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            if (pos < src.length() && src.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
                if (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("leading zero in JSON number");
                }
            } else {
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean decimal = false;
            if (pos < src.length() && src.charAt(pos) == '.') {
                decimal = true;
                pos++;
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction");
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                decimal = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent");
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                return decimal ? Double.parseDouble(raw) : Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("number out of range");
            }
        }

        private char parseHexEscape() {
            if (pos + 4 > src.length()) {
                throw new IllegalArgumentException("short unicode escape");
            }
            String hex = src.substring(pos, pos + 4);
            for (int i = 0; i < 4; i++) {
                char h = hex.charAt(i);
                boolean isHex = (h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F');
                if (!isHex) {
                    throw new IllegalArgumentException("invalid unicode escape");
                }
            }
            pos += 4;
            return (char) Integer.parseInt(hex, 16);
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void skipWs() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            skipWs();
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}
