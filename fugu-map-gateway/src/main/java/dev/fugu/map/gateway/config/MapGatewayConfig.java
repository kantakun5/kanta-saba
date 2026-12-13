package dev.fugu.map.gateway.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * Configuration for {@code fugu-map-gateway} with Fail-Closed production and loopback checks.
 *
 * <p>Never prints secrets in {@link #toString()} and always returns a defensive copy from
 * {@link #cookieSigningSecret()}.
 */
public final class MapGatewayConfig {
    public static final String DEFAULT_PUBLIC_HOST = "127.0.0.1";
    public static final int DEFAULT_PUBLIC_PORT = 8789;
    public static final String DEFAULT_PAPER_HOST = "127.0.0.1";
    public static final int DEFAULT_PAPER_PORT = 8790;
    public static final String DEFAULT_MEDIA_GATEWAY_BASE_URL = "http://127.0.0.1:8787";
    public static final String DEFAULT_PUBLIC_ORIGIN = "https://knt5.com";
    public static final String DEFAULT_REDIRECT_FROM_HOST = "www.knt5.com";
    public static final String DEFAULT_DEPLOYMENT_ID = "dev";
    public static final String DEFAULT_DISCORD_REDIRECT_URI = "https://knt5.com/map/auth/callback";
    public static final Path DEFAULT_SESSIONS_DB_PATH = Path.of("map-gateway", "sessions.db");
    public static final Path DEFAULT_CACHE_DIR = Path.of("map-gateway", "cache");
    public static final int DEFAULT_MAX_WS_PER_USER = 3;
    public static final int DEFAULT_MAX_WS_GLOBAL = 64;
    public static final int MAX_WS_GLOBAL_LIMIT = 128;
    public static final int DEFAULT_MAX_CHUNK_SUBSCRIBE_RADIUS = 12;
    public static final int MAX_CHUNK_SUBSCRIBE_RADIUS_LIMIT = 12;
    public static final int DEFAULT_MAX_CHUNK_SUBSCRIBE_CHANGES_PER_SEC = 4;
    public static final long DEFAULT_MESH_DISK_CACHE_MAX_BYTES = 2L * 1024L * 1024L * 1024L;
    public static final int DEFAULT_LOGIN_RATE_PER_MIN = 10;
    public static final int DEFAULT_OAUTH_STATE_MAX_ENTRIES = 1024;
    public static final long DEFAULT_OAUTH_STATE_TTL_MS = 5L * 60_000L;
    public static final long DEFAULT_SESSION_TTL_MS = 24L * 3_600_000L;
    public static final long DEFAULT_SESSION_MAX_LIFETIME_MS = 7L * 24L * 3_600_000L;
    public static final long DEFAULT_REVERIFY_INTERVAL_MS = 5L * 60_000L;
    public static final int DEFAULT_JUKEBOX_MAX_CHUNK_BYTES = 512 * 1024;
    public static final int MIN_JUKEBOX_MAX_CHUNK_BYTES = 1024;
    public static final int MAX_JUKEBOX_MAX_CHUNK_BYTES = 1_048_576;

    private final String publicHost;
    private final int publicPort;
    private final String paperHost;
    private final int paperPort;
    private final String mediaGatewayBaseUrl;
    private final String publicOrigin;
    private final String redirectFromHost;
    private final String deploymentId;
    private final boolean production;
    private final boolean allowDevMockAuth;
    private final String devMockToken;
    private final String discordClientId;
    private final String discordRedirectUri;
    private final String mapGatewaySecret;
    private final String discordOauthSecret;
    private final byte[] cookieSigningSecret;
    private final Path sessionsDbPath;
    private final Path cacheDir;
    private final Path minecraftClientJarPath;
    private final int maxWsPerUser;
    private final int maxWsGlobal;
    private final int maxChunkSubscribeRadius;
    private final int maxChunkSubscribeChangesPerSec;
    private final long meshDiskCacheMaxBytes;
    private final int loginRatePerMin;
    private final int oauthStateMaxEntries;
    private final long oauthStateTtlMs;
    private final long sessionTtlMs;
    private final long sessionMaxLifetimeMs;
    private final long reverifyIntervalMs;
    private final int jukeboxMaxChunkBytes;
    private final Set<String> allowedEmojiIds;

    private MapGatewayConfig(Builder b) {
        this.publicHost = nonNullOrEmpty(b.publicHost);
        this.publicPort = b.publicPort;
        this.paperHost = nonNullOrEmpty(b.paperHost);
        this.paperPort = b.paperPort;
        this.mediaGatewayBaseUrl = nonNullOrEmpty(b.mediaGatewayBaseUrl);
        this.publicOrigin = nonNullOrEmpty(b.publicOrigin);
        this.redirectFromHost = nonNullOrEmpty(b.redirectFromHost);
        this.deploymentId = nonNullOrEmpty(b.deploymentId);
        this.production = b.production;
        this.allowDevMockAuth = b.allowDevMockAuth;
        this.devMockToken = nonNullOrEmpty(b.devMockToken);
        this.discordClientId = nonNullOrEmpty(b.discordClientId);
        this.discordRedirectUri = nonNullOrEmpty(b.discordRedirectUri);
        this.mapGatewaySecret = nonNullOrEmpty(b.mapGatewaySecret);
        this.discordOauthSecret = nonNullOrEmpty(b.discordOauthSecret);
        this.cookieSigningSecret = b.cookieSigningSecret == null ? new byte[0] : b.cookieSigningSecret.clone();
        this.sessionsDbPath = Objects.requireNonNull(b.sessionsDbPath, "sessionsDbPath");
        this.cacheDir = Objects.requireNonNull(b.cacheDir, "cacheDir");
        this.minecraftClientJarPath = b.minecraftClientJarPath;
        this.maxWsPerUser = b.maxWsPerUser;
        this.maxWsGlobal = b.maxWsGlobal;
        this.maxChunkSubscribeRadius = b.maxChunkSubscribeRadius;
        this.maxChunkSubscribeChangesPerSec = b.maxChunkSubscribeChangesPerSec;
        this.meshDiskCacheMaxBytes = b.meshDiskCacheMaxBytes;
        this.loginRatePerMin = b.loginRatePerMin;
        this.oauthStateMaxEntries = b.oauthStateMaxEntries;
        this.oauthStateTtlMs = b.oauthStateTtlMs;
        this.sessionTtlMs = b.sessionTtlMs;
        this.sessionMaxLifetimeMs = b.sessionMaxLifetimeMs;
        this.reverifyIntervalMs = b.reverifyIntervalMs;
        this.jukeboxMaxChunkBytes = b.jukeboxMaxChunkBytes;
        this.allowedEmojiIds = Collections.unmodifiableSet(new LinkedHashSet<>(b.allowedEmojiIds));
    }

    public static Builder builder() {
        return new Builder();
    }

    public static MapGatewayConfig defaults() {
        return new Builder().build();
    }

    public Builder toBuilder() {
        return new Builder()
                .publicHost(publicHost)
                .publicPort(publicPort)
                .paperHost(paperHost)
                .paperPort(paperPort)
                .mediaGatewayBaseUrl(mediaGatewayBaseUrl)
                .publicOrigin(publicOrigin)
                .redirectFromHost(redirectFromHost)
                .deploymentId(deploymentId)
                .production(production)
                .allowDevMockAuth(allowDevMockAuth)
                .devMockToken(devMockToken)
                .discordClientId(discordClientId)
                .discordRedirectUri(discordRedirectUri)
                .mapGatewaySecret(mapGatewaySecret)
                .discordOauthSecret(discordOauthSecret)
                .cookieSigningSecret(cookieSigningSecret)
                .sessionsDbPath(sessionsDbPath)
                .cacheDir(cacheDir)
                .minecraftClientJarPath(minecraftClientJarPath)
                .maxWsPerUser(maxWsPerUser)
                .maxWsGlobal(maxWsGlobal)
                .maxChunkSubscribeRadius(maxChunkSubscribeRadius)
                .maxChunkSubscribeChangesPerSec(maxChunkSubscribeChangesPerSec)
                .meshDiskCacheMaxBytes(meshDiskCacheMaxBytes)
                .loginRatePerMin(loginRatePerMin)
                .oauthStateMaxEntries(oauthStateMaxEntries)
                .oauthStateTtlMs(oauthStateTtlMs)
                .sessionTtlMs(sessionTtlMs)
                .sessionMaxLifetimeMs(sessionMaxLifetimeMs)
                .reverifyIntervalMs(reverifyIntervalMs)
                .jukeboxMaxChunkBytes(jukeboxMaxChunkBytes)
                .allowedEmojiIds(allowedEmojiIds);
    }

    public static MapGatewayConfig fromProperties(Properties properties) {
        Objects.requireNonNull(properties, "properties");
        Builder b = new Builder();
        applyKeyValues(b, toStringMap(properties));
        return b.build();
    }

    public static MapGatewayConfig fromArgsAndEnv(String[] args, Map<String, String> env) {
        Map<String, String> normalizedEnv = normalizeEnv(env);
        Map<String, String> cli = parseArgs(args);

        Builder b = new Builder();
        Map<String, String> propMap = Map.of();
        String configFile = firstNonBlank(cli.get("config"), normalizedEnv.get("config"));
        if (configFile != null) {
            Properties props = loadPropertiesFile(Path.of(configFile));
            propMap = toStringMap(props);
            applyKeyValues(b, propMap);
        }
        applyKeyValues(b, normalizedEnv);
        applyKeyValues(b, cli);
        if (!b.production && b.cookieSigningSecret.length == 0) {
            String explicitDataDir = firstNonBlank(
                    cli.get("datadir"),
                    firstNonBlank(normalizedEnv.get("datadir"), propMap.get("datadir")));
            Path dataDir = resolveDevDataDir(explicitDataDir, b.sessionsDbPath, b.cacheDir);
            b.cookieSigningSecret(
                    SecretLoader.loadOrCreateCookieSigningSecret(dataDir.resolve("cookie-signing.secret"), false));
        }
        return b.build();
    }

    public String normalizedPublicOrigin() {
        return normalizeOriginUri(publicOrigin, "publicOrigin");
    }

    public MapGatewayConfig validateOrThrow() {
        if (production && allowDevMockAuth) {
            throw new IllegalStateException("allowDevMockAuth cannot be enabled in production (fail-closed)");
        }
        if (production) {
            if (SecretLoader.isWeakSecretText(mapGatewaySecret)) {
                throw new IllegalStateException(
                        "mapGatewaySecret is missing, placeholder, low-entropy, or shorter than 16 chars in production (fail-closed)");
            }
            if (SecretLoader.isWeakSecretText(discordOauthSecret)) {
                throw new IllegalStateException(
                        "discordOauthSecret is missing, placeholder, low-entropy, or shorter than 16 chars in production (fail-closed)");
            }
            if (SecretLoader.isWeakSecretBytes(cookieSigningSecret)) {
                throw new IllegalStateException(
                        "cookieSigningSecret is missing, placeholder, low-entropy, or shorter than 32 bytes in production (fail-closed)");
            }
            if (discordClientId.isBlank()) {
                throw new IllegalStateException("discordClientId must not be blank in production (fail-closed)");
            }
            if (discordRedirectUri.isBlank()) {
                throw new IllegalStateException("discordRedirectUri must not be blank in production (fail-closed)");
            }
        }

        requireLoopbackHost(publicHost, "publicHost");
        requireLoopbackHost(paperHost, "paperHost");
        URI mediaUri = requireHttpUri(mediaGatewayBaseUrl, "mediaGatewayBaseUrl");
        requireLoopbackHost(mediaUri.getHost(), "mediaGatewayBaseUrl");

        String normalizedOrigin = normalizeOriginUri(publicOrigin, "publicOrigin");
        URI redirectUri = discordRedirectUri.isBlank() ? null : requireHttpUri(discordRedirectUri, "discordRedirectUri");
        if (production) {
            if (!normalizedOrigin.startsWith("https://")) {
                throw new IllegalStateException(
                        "publicOrigin must use https scheme in production (fail-closed): " + publicOrigin);
            }
            if (redirectUri == null || !"https".equalsIgnoreCase(redirectUri.getScheme())) {
                throw new IllegalStateException(
                        "discordRedirectUri must use https scheme in production (fail-closed): " + discordRedirectUri);
            }
        }
        if (deploymentId.isBlank() || deploymentId.length() > 128) {
            throw new IllegalArgumentException("deploymentId length must be 1..128");
        }
        if (publicPort < 0 || publicPort > 65_535) {
            throw new IllegalArgumentException("publicPort out of range 0..65535: " + publicPort);
        }
        if (paperPort < 0 || paperPort > 65_535) {
            throw new IllegalArgumentException("paperPort out of range 0..65535: " + paperPort);
        }
        if (maxWsGlobal < 1 || maxWsGlobal > MAX_WS_GLOBAL_LIMIT) {
            throw new IllegalArgumentException("maxWsGlobal out of range 1..128: " + maxWsGlobal);
        }
        if (maxWsPerUser < 1 || maxWsPerUser > maxWsGlobal) {
            throw new IllegalArgumentException(
                    "maxWsPerUser out of range 1..maxWsGlobal (" + maxWsGlobal + "): " + maxWsPerUser);
        }
        if (maxChunkSubscribeRadius < 1 || maxChunkSubscribeRadius > MAX_CHUNK_SUBSCRIBE_RADIUS_LIMIT) {
            throw new IllegalArgumentException(
                    "maxChunkSubscribeRadius out of range 1..12: " + maxChunkSubscribeRadius);
        }
        if (maxChunkSubscribeChangesPerSec < 1) {
            throw new IllegalArgumentException("maxChunkSubscribeChangesPerSec must be >= 1");
        }
        if (meshDiskCacheMaxBytes < 0) {
            throw new IllegalArgumentException("meshDiskCacheMaxBytes must be >= 0");
        }
        if (loginRatePerMin < 1) {
            throw new IllegalArgumentException("loginRatePerMin must be >= 1");
        }
        if (oauthStateMaxEntries < 1) {
            throw new IllegalArgumentException("oauthStateMaxEntries must be >= 1");
        }
        if (oauthStateTtlMs < 1_000L) {
            throw new IllegalArgumentException("oauthStateTtlMs must be >= 1000");
        }
        if (sessionTtlMs < 1_000L) {
            throw new IllegalArgumentException("sessionTtlMs must be >= 1000");
        }
        if (sessionMaxLifetimeMs < sessionTtlMs) {
            throw new IllegalArgumentException("sessionMaxLifetimeMs must be >= sessionTtlMs");
        }
        if (reverifyIntervalMs < 1_000L) {
            throw new IllegalArgumentException("reverifyIntervalMs must be >= 1000");
        }
        if (jukeboxMaxChunkBytes < MIN_JUKEBOX_MAX_CHUNK_BYTES || jukeboxMaxChunkBytes > MAX_JUKEBOX_MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException(
                    "jukeboxMaxChunkBytes out of range 1024..1048576: " + jukeboxMaxChunkBytes);
        }
        return this;
    }

    // ---- getters ----

    public String publicHost() { return publicHost; }
    public int publicPort() { return publicPort; }
    public String paperHost() { return paperHost; }
    public int paperPort() { return paperPort; }
    public String mediaGatewayBaseUrl() { return mediaGatewayBaseUrl; }
    public String publicOrigin() { return publicOrigin; }
    public String redirectFromHost() { return redirectFromHost; }
    public String deploymentId() { return deploymentId; }
    public boolean production() { return production; }
    public boolean allowDevMockAuth() { return allowDevMockAuth; }
    public String devMockToken() { return devMockToken; }
    public String discordClientId() { return discordClientId; }
    public String discordRedirectUri() { return discordRedirectUri; }
    public String mapGatewaySecret() { return mapGatewaySecret; }
    public String discordOauthSecret() { return discordOauthSecret; }
    public byte[] cookieSigningSecret() { return cookieSigningSecret.clone(); }
    public Path sessionsDbPath() { return sessionsDbPath; }
    public Path cacheDir() { return cacheDir; }
    public Path minecraftClientJarPath() { return minecraftClientJarPath; }
    public int maxWsPerUser() { return maxWsPerUser; }
    public int maxWsGlobal() { return maxWsGlobal; }
    public int maxChunkSubscribeRadius() { return maxChunkSubscribeRadius; }
    public int maxChunkSubscribeChangesPerSec() { return maxChunkSubscribeChangesPerSec; }
    public long meshDiskCacheMaxBytes() { return meshDiskCacheMaxBytes; }
    public int loginRatePerMin() { return loginRatePerMin; }
    public int oauthStateMaxEntries() { return oauthStateMaxEntries; }
    public long oauthStateTtlMs() { return oauthStateTtlMs; }
    public long sessionTtlMs() { return sessionTtlMs; }
    public long sessionMaxLifetimeMs() { return sessionMaxLifetimeMs; }
    public long reverifyIntervalMs() { return reverifyIntervalMs; }
    public int jukeboxMaxChunkBytes() { return jukeboxMaxChunkBytes; }
    public Set<String> allowedEmojiIds() { return allowedEmojiIds; }

    @Override
    public String toString() {
        return "MapGatewayConfig{" +
                "publicHost='" + publicHost + '\'' +
                ", publicPort=" + publicPort +
                ", paperHost='" + paperHost + '\'' +
                ", paperPort=" + paperPort +
                ", mediaGatewayBaseUrl='" + mediaGatewayBaseUrl + '\'' +
                ", publicOrigin='" + publicOrigin + '\'' +
                ", redirectFromHost='" + redirectFromHost + '\'' +
                ", deploymentId='" + deploymentId + '\'' +
                ", production=" + production +
                ", allowDevMockAuth=" + allowDevMockAuth +
                ", devMockToken='[REDACTED]'" +
                ", discordClientId='" + discordClientId + '\'' +
                ", discordRedirectUri='" + discordRedirectUri + '\'' +
                ", mapGatewaySecret='[REDACTED]'" +
                ", discordOauthSecret='[REDACTED]'" +
                ", cookieSigningSecret=[REDACTED]" +
                ", sessionsDbPath=" + sessionsDbPath +
                ", cacheDir=" + cacheDir +
                ", minecraftClientJarPath=" + minecraftClientJarPath +
                ", maxWsPerUser=" + maxWsPerUser +
                ", maxWsGlobal=" + maxWsGlobal +
                ", maxChunkSubscribeRadius=" + maxChunkSubscribeRadius +
                ", maxChunkSubscribeChangesPerSec=" + maxChunkSubscribeChangesPerSec +
                ", meshDiskCacheMaxBytes=" + meshDiskCacheMaxBytes +
                ", loginRatePerMin=" + loginRatePerMin +
                ", oauthStateMaxEntries=" + oauthStateMaxEntries +
                ", oauthStateTtlMs=" + oauthStateTtlMs +
                ", sessionTtlMs=" + sessionTtlMs +
                ", sessionMaxLifetimeMs=" + sessionMaxLifetimeMs +
                ", reverifyIntervalMs=" + reverifyIntervalMs +
                ", jukeboxMaxChunkBytes=" + jukeboxMaxChunkBytes +
                ", allowedEmojiIdsCount=" + allowedEmojiIds.size() +
                '}';
    }

    // ---- internal helpers ----

    private static String nonNullOrEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private static void requireLoopbackHost(String rawHost, String label) {
        if (rawHost == null || rawHost.isBlank()) {
            throw new IllegalArgumentException(label + " host must not be blank");
        }
        String host = rawHost.trim();
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(host);
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException(label + " host cannot be resolved: " + rawHost, ex);
        }
        if (addrs == null || addrs.length == 0) {
            throw new IllegalStateException(label + " resolved to no addresses (fail-closed): " + rawHost);
        }
        for (InetAddress addr : addrs) {
            if (!addr.isLoopbackAddress()) {
                throw new IllegalStateException(
                        label + " must resolve exclusively to loopback addresses (fail-closed): " + rawHost);
            }
        }
    }

    private static URI requireHttpUri(String rawUri, String label) {
        if (rawUri == null || rawUri.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        URI uri = URI.create(rawUri.trim());
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(label + " must use http or https scheme: " + rawUri);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(label + " must include a host: " + rawUri);
        }
        return uri;
    }

    private static String normalizeOriginUri(String rawOrigin, String label) {
        URI uri = requireHttpUri(rawOrigin, label);
        String rawPath = uri.getRawPath();
        if ((rawPath != null && !rawPath.isEmpty() && !"/".equals(rawPath))
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    label + " must not contain path, query, fragment, or userinfo: " + rawOrigin);
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        if (port < 0 || defaultPort) {
            return scheme + "://" + host;
        }
        return scheme + "://" + host + ":" + port;
    }

    private static Path resolveDevDataDir(String explicitDataDir, Path sessionsDbPath, Path cacheDir) {
        if (explicitDataDir != null && !explicitDataDir.isBlank()) {
            return Path.of(explicitDataDir.trim());
        }
        if (sessionsDbPath != null && sessionsDbPath.getParent() != null) {
            return sessionsDbPath.getParent();
        }
        if (cacheDir != null && cacheDir.getParent() != null) {
            return cacheDir.getParent();
        }
        return Path.of("map-gateway");
    }

    private static Properties loadPropertiesFile(Path file) {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
            return props;
        } catch (IOException ex) {
            throw new IllegalStateException("failed to read config properties file: " + file, ex);
        }
    }

    private static Map<String, String> toStringMap(Properties props) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : props.stringPropertyNames()) {
            String canonical = canonicalKey(key);
            out.put(canonical, props.getProperty(key));
        }
        return out;
    }

    private static Map<String, String> normalizeEnv(Map<String, String> env) {
        if (env == null || env.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            String k = entry.getKey();
            if (k == null || entry.getValue() == null || !k.startsWith("FUGU_MAP_")) {
                continue;
            }
            out.put(canonicalKey(k.substring("FUGU_MAP_".length())), entry.getValue());
        }
        return out;
    }

    private static Map<String, String> parseArgs(String[] args) {
        if (args == null || args.length == 0) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || !arg.startsWith("--")) {
                continue;
            }
            String body = arg.substring(2);
            int eq = body.indexOf('=');
            if (eq >= 0) {
                String k = canonicalKey(body.substring(0, eq));
                String v = body.substring(eq + 1);
                out.put(k, v);
            } else {
                String k = canonicalKey(body);
                if (i + 1 < args.length && args[i + 1] != null && !args[i + 1].startsWith("--")) {
                    out.put(k, args[++i]);
                } else {
                    out.put(k, "true");
                }
            }
        }
        return out;
    }

    private static String canonicalKey(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '-' && c != '_' && c != '.') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private static void applyKeyValues(Builder b, Map<String, String> values) {
        if (values.isEmpty()) {
            return;
        }
        if (values.containsKey("publichost")) b.publicHost(values.get("publichost"));
        if (values.containsKey("publicport")) b.publicPort(parseInt("publicPort", values.get("publicport")));
        if (values.containsKey("paperhost")) b.paperHost(values.get("paperhost"));
        if (values.containsKey("paperport")) b.paperPort(parseInt("paperPort", values.get("paperport")));
        if (values.containsKey("mediagatewaybaseurl")) b.mediaGatewayBaseUrl(values.get("mediagatewaybaseurl"));
        if (values.containsKey("publicorigin")) b.publicOrigin(values.get("publicorigin"));
        if (values.containsKey("redirectfromhost")) b.redirectFromHost(values.get("redirectfromhost"));
        if (values.containsKey("deploymentid")) b.deploymentId(values.get("deploymentid"));
        if (values.containsKey("production")) b.production(parseBool("production", values.get("production")));
        if (values.containsKey("allowdevmockauth")) b.allowDevMockAuth(parseBool("allowDevMockAuth", values.get("allowdevmockauth")));
        if (values.containsKey("devmocktoken")) b.devMockToken(values.get("devmocktoken"));
        if (values.containsKey("discordclientid")) b.discordClientId(values.get("discordclientid"));
        if (values.containsKey("discordredirecturi")) b.discordRedirectUri(values.get("discordredirecturi"));

        if (values.containsKey("mapgatewaysecretfile") && !values.get("mapgatewaysecretfile").isBlank()) {
            b.mapGatewaySecret(SecretLoader.loadTextSecret(Path.of(values.get("mapgatewaysecretfile").trim()), "map-gateway.secret"));
        }
        if (values.containsKey("gatewaysecretfile") && !values.get("gatewaysecretfile").isBlank()) {
            b.mapGatewaySecret(SecretLoader.loadTextSecret(Path.of(values.get("gatewaysecretfile").trim()), "map-gateway.secret"));
        }
        if (values.containsKey("mapgatewaysecret")) b.mapGatewaySecret(values.get("mapgatewaysecret"));
        if (values.containsKey("gatewaysecret")) b.mapGatewaySecret(values.get("gatewaysecret"));

        if (values.containsKey("discordoauthsecretfile") && !values.get("discordoauthsecretfile").isBlank()) {
            b.discordOauthSecret(SecretLoader.loadTextSecret(Path.of(values.get("discordoauthsecretfile").trim()), "discord-oauth.secret"));
        }
        if (values.containsKey("discordoauthsecret")) b.discordOauthSecret(values.get("discordoauthsecret"));

        if (values.containsKey("cookiesigningsecretfile") && !values.get("cookiesigningsecretfile").isBlank()) {
            b.cookieSigningSecret(SecretLoader.loadCookieSigningSecret(Path.of(values.get("cookiesigningsecretfile").trim())));
        }
        if (values.containsKey("cookiesigningsecret")) {
            String raw = values.get("cookiesigningsecret");
            b.cookieSigningSecret(raw == null ? new byte[0] : raw.trim().getBytes(StandardCharsets.UTF_8));
        }

        if (values.containsKey("datadir") && !values.get("datadir").isBlank()) {
            Path dataDir = Path.of(values.get("datadir").trim());
            b.sessionsDbPath(dataDir.resolve("sessions.db"));
            b.cacheDir(dataDir.resolve("cache"));
        }
        if (values.containsKey("sessionsdbpath")) b.sessionsDbPath(Path.of(values.get("sessionsdbpath").trim()));
        if (values.containsKey("sessionsdb")) b.sessionsDbPath(Path.of(values.get("sessionsdb").trim()));
        if (values.containsKey("cachedir")) b.cacheDir(Path.of(values.get("cachedir").trim()));
        if (values.containsKey("minecraftclientjarpath")) {
            String p = values.get("minecraftclientjarpath");
            b.minecraftClientJarPath(p == null || p.isBlank() ? null : Path.of(p.trim()));
        }
        if (values.containsKey("minecraftclientjar")) {
            String p = values.get("minecraftclientjar");
            b.minecraftClientJarPath(p == null || p.isBlank() ? null : Path.of(p.trim()));
        }
        if (values.containsKey("maxwsperuser")) b.maxWsPerUser(parseInt("maxWsPerUser", values.get("maxwsperuser")));
        if (values.containsKey("maxwsglobal")) b.maxWsGlobal(parseInt("maxWsGlobal", values.get("maxwsglobal")));
        if (values.containsKey("maxchunksubscriberadius")) {
            b.maxChunkSubscribeRadius(parseInt("maxChunkSubscribeRadius", values.get("maxchunksubscriberadius")));
        }
        if (values.containsKey("maxchunksubscribechangespersec")) {
            b.maxChunkSubscribeChangesPerSec(parseInt("maxChunkSubscribeChangesPerSec", values.get("maxchunksubscribechangespersec")));
        }
        if (values.containsKey("meshdiskcachemaxbytes")) {
            b.meshDiskCacheMaxBytes(parseLong("meshDiskCacheMaxBytes", values.get("meshdiskcachemaxbytes")));
        }
        if (values.containsKey("loginratepermin")) b.loginRatePerMin(parseInt("loginRatePerMin", values.get("loginratepermin")));
        if (values.containsKey("oauthstatemaxentries")) {
            b.oauthStateMaxEntries(parseInt("oauthStateMaxEntries", values.get("oauthstatemaxentries")));
        }
        if (values.containsKey("oauthstatettlms")) b.oauthStateTtlMs(parseLong("oauthStateTtlMs", values.get("oauthstatettlms")));
        if (values.containsKey("sessionttlms")) b.sessionTtlMs(parseLong("sessionTtlMs", values.get("sessionttlms")));
        if (values.containsKey("sessionmaxlifetimems")) {
            b.sessionMaxLifetimeMs(parseLong("sessionMaxLifetimeMs", values.get("sessionmaxlifetimems")));
        }
        if (values.containsKey("reverifyintervalms")) {
            b.reverifyIntervalMs(parseLong("reverifyIntervalMs", values.get("reverifyintervalms")));
        }
        if (values.containsKey("jukeboxmaxchunkbytes")) {
            b.jukeboxMaxChunkBytes(parseInt("jukeboxMaxChunkBytes", values.get("jukeboxmaxchunkbytes")));
        }
        if (values.containsKey("allowedemojiids")) {
            b.allowedEmojiIds(parseCsv(values.get("allowedemojiids")));
        }
    }

    private static int parseInt(String key, String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid integer for " + key + ": " + raw, ex);
        }
    }

    private static long parseLong(String key, String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("invalid long for " + key + ": " + raw, ex);
        }
    }

    private static boolean parseBool(String key, String raw) {
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v)) {
            return true;
        }
        if ("false".equals(v) || "0".equals(v) || "no".equals(v)) {
            return false;
        }
        throw new IllegalArgumentException("invalid boolean for " + key + ": " + raw);
    }

    private static Set<String> parseCsv(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                ids.add(trimmed);
            }
        }
        return ids;
    }

    public static final class Builder {
        private String publicHost = DEFAULT_PUBLIC_HOST;
        private int publicPort = DEFAULT_PUBLIC_PORT;
        private String paperHost = DEFAULT_PAPER_HOST;
        private int paperPort = DEFAULT_PAPER_PORT;
        private String mediaGatewayBaseUrl = DEFAULT_MEDIA_GATEWAY_BASE_URL;
        private String publicOrigin = DEFAULT_PUBLIC_ORIGIN;
        private String redirectFromHost = DEFAULT_REDIRECT_FROM_HOST;
        private String deploymentId = DEFAULT_DEPLOYMENT_ID;
        private boolean production = false;
        private boolean allowDevMockAuth = false;
        private String devMockToken = "";
        private String discordClientId = "";
        private String discordRedirectUri = DEFAULT_DISCORD_REDIRECT_URI;
        private String mapGatewaySecret = "";
        private String discordOauthSecret = "";
        private byte[] cookieSigningSecret = new byte[0];
        private Path sessionsDbPath = DEFAULT_SESSIONS_DB_PATH;
        private Path cacheDir = DEFAULT_CACHE_DIR;
        private Path minecraftClientJarPath = null;
        private int maxWsPerUser = DEFAULT_MAX_WS_PER_USER;
        private int maxWsGlobal = DEFAULT_MAX_WS_GLOBAL;
        private int maxChunkSubscribeRadius = DEFAULT_MAX_CHUNK_SUBSCRIBE_RADIUS;
        private int maxChunkSubscribeChangesPerSec = DEFAULT_MAX_CHUNK_SUBSCRIBE_CHANGES_PER_SEC;
        private long meshDiskCacheMaxBytes = DEFAULT_MESH_DISK_CACHE_MAX_BYTES;
        private int loginRatePerMin = DEFAULT_LOGIN_RATE_PER_MIN;
        private int oauthStateMaxEntries = DEFAULT_OAUTH_STATE_MAX_ENTRIES;
        private long oauthStateTtlMs = DEFAULT_OAUTH_STATE_TTL_MS;
        private long sessionTtlMs = DEFAULT_SESSION_TTL_MS;
        private long sessionMaxLifetimeMs = DEFAULT_SESSION_MAX_LIFETIME_MS;
        private long reverifyIntervalMs = DEFAULT_REVERIFY_INTERVAL_MS;
        private int jukeboxMaxChunkBytes = DEFAULT_JUKEBOX_MAX_CHUNK_BYTES;
        private Set<String> allowedEmojiIds = new LinkedHashSet<>();

        public Builder publicHost(String v) { this.publicHost = v; return this; }
        public Builder publicPort(int v) { this.publicPort = v; return this; }
        public Builder paperHost(String v) { this.paperHost = v; return this; }
        public Builder paperPort(int v) { this.paperPort = v; return this; }
        public Builder mediaGatewayBaseUrl(String v) { this.mediaGatewayBaseUrl = v; return this; }
        public Builder publicOrigin(String v) { this.publicOrigin = v; return this; }
        public Builder redirectFromHost(String v) { this.redirectFromHost = v; return this; }
        public Builder deploymentId(String v) { this.deploymentId = v; return this; }
        public Builder production(boolean v) { this.production = v; return this; }
        public Builder allowDevMockAuth(boolean v) { this.allowDevMockAuth = v; return this; }
        public Builder devMockToken(String v) { this.devMockToken = v; return this; }
        public Builder discordClientId(String v) { this.discordClientId = v; return this; }
        public Builder discordRedirectUri(String v) { this.discordRedirectUri = v; return this; }
        public Builder mapGatewaySecret(String v) { this.mapGatewaySecret = v; return this; }
        public Builder discordOauthSecret(String v) { this.discordOauthSecret = v; return this; }
        public Builder cookieSigningSecret(byte[] v) { this.cookieSigningSecret = v == null ? new byte[0] : v.clone(); return this; }
        public Builder sessionsDbPath(Path v) { this.sessionsDbPath = v; return this; }
        public Builder cacheDir(Path v) { this.cacheDir = v; return this; }
        public Builder minecraftClientJarPath(Path v) { this.minecraftClientJarPath = v; return this; }
        public Builder maxWsPerUser(int v) { this.maxWsPerUser = v; return this; }
        public Builder maxWsGlobal(int v) { this.maxWsGlobal = v; return this; }
        public Builder maxChunkSubscribeRadius(int v) { this.maxChunkSubscribeRadius = v; return this; }
        public Builder maxChunkSubscribeChangesPerSec(int v) { this.maxChunkSubscribeChangesPerSec = v; return this; }
        public Builder meshDiskCacheMaxBytes(long v) { this.meshDiskCacheMaxBytes = v; return this; }
        public Builder loginRatePerMin(int v) { this.loginRatePerMin = v; return this; }
        public Builder oauthStateMaxEntries(int v) { this.oauthStateMaxEntries = v; return this; }
        public Builder oauthStateTtlMs(long v) { this.oauthStateTtlMs = v; return this; }
        public Builder sessionTtlMs(long v) { this.sessionTtlMs = v; return this; }
        public Builder sessionMaxLifetimeMs(long v) { this.sessionMaxLifetimeMs = v; return this; }
        public Builder reverifyIntervalMs(long v) { this.reverifyIntervalMs = v; return this; }
        public Builder jukeboxMaxChunkBytes(int v) { this.jukeboxMaxChunkBytes = v; return this; }
        public Builder allowedEmojiIds(Collection<String> v) {
            this.allowedEmojiIds = v == null ? new LinkedHashSet<>() : new LinkedHashSet<>(v);
            return this;
        }

        public MapGatewayConfig build() {
            return new MapGatewayConfig(this);
        }
    }
}
