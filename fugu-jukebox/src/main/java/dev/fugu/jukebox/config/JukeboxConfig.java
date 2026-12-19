package dev.fugu.jukebox.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Strongly-typed configuration holder for FuguJukebox.
 * Never logs shared secrets.
 */
public final class JukeboxConfig {
    public static final String DEV_SECRET = "dev-only-change-me";
    public static final int MIN_PROD_SECRET_LEN = 16;
    private static final int MAX_SECRET_FILE_BYTES = 4096;
    public static final int CURRENT_CONFIG_VERSION = 2;
    private static final Set<String> LEGACY_V1_DEFAULT_ALLOWED_HOSTS = Set.of(
            "youtube.com", "youtu.be", "music.youtube.com",
            "soundcloud.com", "nicovideo.jp", "bandcamp.com"
    );
    private static final double DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD = 0.62;
    private static final int DEFAULT_MOB_HEADBANG_PHASE_SPREAD_MS = 90;
    private static final List<String> MOB_HEADBANG_GROUP_KEYS = List.of(
            "quad", "humanoid", "arthropod", "small", "slime", "floating", "heavy", "default"
    );

    public enum MediaMode {
        GATEWAY,
        STANDALONE
    }

    private final String ytDlpPath;
    private final String ffmpegPath;
    private final String ffprobePath;

    private final String audioFormat;
    private final int audioBitrateKbps;
    private final boolean loudnorm;

    private final int maxDurationSeconds;
    private final int maxPlaylistItems;
    private final int maxConcurrentJobs;
    private final int maxQueuedJobs;
    private final int rateLimitPerMinute;
    private final int singleTimeoutSeconds;
    private final int playlistTimeoutSeconds;
    private final int queueWaitTimeoutSeconds;
    private final long maxJobBytes;
    private final long maxUserBytes;
    private final long maxTotalBytes;
    private final Set<String> allowedHosts;

    private final MediaMode mediaMode;
    private final String gatewayBaseUrl;
    private final String gatewayLocalUrl;
    private final String sharedSecret;
    private final boolean production;
    private final boolean allowDevSecret;
    private final boolean allowInsecureRemoteHttp;
    private final String deploymentId;
    private final Path mediaRoot;
    private final String standaloneBindHost;
    private final int standaloneHttpPort;
    private final String standalonePublicUrl;
    private final long tokenTtlSeconds;
    private final long tokenRefreshSeconds;

    private final double maxRangeMeters;
    private final boolean mobHeadbangDefault;
    private final double mobHeadbangRadius;
    private final int mobHeadbangMaxPerSession;
    private final int mobHeadbangGlobalTickCap;
    private final boolean hologramEnabled;
    private final boolean mobHeadbangAllowTamedPets;
    private final boolean mobHeadbangAllowNamedVillagers;
    private final double mobHeadbangHypeThreshold;
    private final int mobHeadbangPhaseSpreadMs;
    private final Map<String, Boolean> mobHeadbangGroups;

    public JukeboxConfig(
            String ytDlpPath,
            String ffmpegPath,
            String ffprobePath,
            String audioFormat,
            int audioBitrateKbps,
            boolean loudnorm,
            int maxDurationSeconds,
            int maxPlaylistItems,
            int maxConcurrentJobs,
            int maxQueuedJobs,
            int rateLimitPerMinute,
            int singleTimeoutSeconds,
            int playlistTimeoutSeconds,
            int queueWaitTimeoutSeconds,
            long maxJobBytes,
            long maxUserBytes,
            long maxTotalBytes,
            Set<String> allowedHosts,
            MediaMode mediaMode,
            String gatewayBaseUrl,
            String gatewayLocalUrl,
            String sharedSecret,
            boolean production,
            boolean allowDevSecret,
            String deploymentId,
            Path mediaRoot,
            String standaloneBindHost,
            int standaloneHttpPort,
            String standalonePublicUrl,
            long tokenTtlSeconds,
            long tokenRefreshSeconds,
            double maxRangeMeters,
            boolean mobHeadbangDefault,
            double mobHeadbangRadius,
            int mobHeadbangMaxPerSession,
            int mobHeadbangGlobalTickCap,
            boolean hologramEnabled
    ) {
        this(
                ytDlpPath, ffmpegPath, ffprobePath,
                audioFormat, audioBitrateKbps, loudnorm,
                maxDurationSeconds, maxPlaylistItems, maxConcurrentJobs, maxQueuedJobs, rateLimitPerMinute,
                singleTimeoutSeconds, playlistTimeoutSeconds, queueWaitTimeoutSeconds,
                maxJobBytes, maxUserBytes, maxTotalBytes, allowedHosts,
                mediaMode, gatewayBaseUrl, gatewayLocalUrl, sharedSecret, production, allowDevSecret, false,
                deploymentId, mediaRoot, standaloneBindHost, standaloneHttpPort, standalonePublicUrl,
                tokenTtlSeconds, tokenRefreshSeconds,
                maxRangeMeters, mobHeadbangDefault, mobHeadbangRadius, mobHeadbangMaxPerSession,
                mobHeadbangGlobalTickCap, hologramEnabled,
                true, true, DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD, DEFAULT_MOB_HEADBANG_PHASE_SPREAD_MS, null
        );
    }

    /** Legacy long-form constructor kept for source compatibility; delegates to the master with §4.3 defaults. */
    public JukeboxConfig(
            String ytDlpPath,
            String ffmpegPath,
            String ffprobePath,
            String audioFormat,
            int audioBitrateKbps,
            boolean loudnorm,
            int maxDurationSeconds,
            int maxPlaylistItems,
            int maxConcurrentJobs,
            int maxQueuedJobs,
            int rateLimitPerMinute,
            int singleTimeoutSeconds,
            int playlistTimeoutSeconds,
            int queueWaitTimeoutSeconds,
            long maxJobBytes,
            long maxUserBytes,
            long maxTotalBytes,
            Set<String> allowedHosts,
            MediaMode mediaMode,
            String gatewayBaseUrl,
            String gatewayLocalUrl,
            String sharedSecret,
            boolean production,
            boolean allowDevSecret,
            boolean allowInsecureRemoteHttp,
            String deploymentId,
            Path mediaRoot,
            String standaloneBindHost,
            int standaloneHttpPort,
            String standalonePublicUrl,
            long tokenTtlSeconds,
            long tokenRefreshSeconds,
            double maxRangeMeters,
            boolean mobHeadbangDefault,
            double mobHeadbangRadius,
            int mobHeadbangMaxPerSession,
            int mobHeadbangGlobalTickCap,
            boolean hologramEnabled
    ) {
        this(
                ytDlpPath, ffmpegPath, ffprobePath,
                audioFormat, audioBitrateKbps, loudnorm,
                maxDurationSeconds, maxPlaylistItems, maxConcurrentJobs, maxQueuedJobs, rateLimitPerMinute,
                singleTimeoutSeconds, playlistTimeoutSeconds, queueWaitTimeoutSeconds,
                maxJobBytes, maxUserBytes, maxTotalBytes, allowedHosts,
                mediaMode, gatewayBaseUrl, gatewayLocalUrl, sharedSecret, production, allowDevSecret, allowInsecureRemoteHttp,
                deploymentId, mediaRoot, standaloneBindHost, standaloneHttpPort, standalonePublicUrl,
                tokenTtlSeconds, tokenRefreshSeconds,
                maxRangeMeters, mobHeadbangDefault, mobHeadbangRadius, mobHeadbangMaxPerSession,
                mobHeadbangGlobalTickCap, hologramEnabled,
                true, true, DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD, DEFAULT_MOB_HEADBANG_PHASE_SPREAD_MS, null
        );
    }

    public JukeboxConfig(
            String ytDlpPath,
            String ffmpegPath,
            String ffprobePath,
            String audioFormat,
            int audioBitrateKbps,
            boolean loudnorm,
            int maxDurationSeconds,
            int maxPlaylistItems,
            int maxConcurrentJobs,
            int maxQueuedJobs,
            int rateLimitPerMinute,
            int singleTimeoutSeconds,
            int playlistTimeoutSeconds,
            int queueWaitTimeoutSeconds,
            long maxJobBytes,
            long maxUserBytes,
            long maxTotalBytes,
            Set<String> allowedHosts,
            MediaMode mediaMode,
            String gatewayBaseUrl,
            String gatewayLocalUrl,
            String sharedSecret,
            boolean production,
            boolean allowDevSecret,
            boolean allowInsecureRemoteHttp,
            String deploymentId,
            Path mediaRoot,
            String standaloneBindHost,
            int standaloneHttpPort,
            String standalonePublicUrl,
            long tokenTtlSeconds,
            long tokenRefreshSeconds,
            double maxRangeMeters,
            boolean mobHeadbangDefault,
            double mobHeadbangRadius,
            int mobHeadbangMaxPerSession,
            int mobHeadbangGlobalTickCap,
            boolean hologramEnabled,
            boolean allowTamedPets,
            boolean allowNamedVillagers,
            double hypeThreshold,
            int phaseSpreadMs,
            Map<String, Boolean> groups
    ) {
        this.ytDlpPath = ytDlpPath == null ? "yt-dlp" : ytDlpPath.trim();
        this.ffmpegPath = ffmpegPath == null ? "ffmpeg" : ffmpegPath.trim();
        this.ffprobePath = ffprobePath == null ? "ffprobe" : ffprobePath.trim();
        String fmt = audioFormat == null ? "opus" : audioFormat.trim().toLowerCase(Locale.ROOT);
        this.audioFormat = "flac".equals(fmt) ? "flac" : "opus";
        this.audioBitrateKbps = clampInt(audioBitrateKbps, 64, 512);
        this.loudnorm = loudnorm;

        this.maxDurationSeconds = clampInt(maxDurationSeconds, 30, 7200);
        this.maxPlaylistItems = clampInt(maxPlaylistItems, 1, 50);
        this.maxConcurrentJobs = clampInt(maxConcurrentJobs, 1, 8);
        this.maxQueuedJobs = clampInt(maxQueuedJobs, 1, 64);
        this.rateLimitPerMinute = clampInt(rateLimitPerMinute, 1, 30);
        this.singleTimeoutSeconds = clampInt(singleTimeoutSeconds, 15, 600);
        this.playlistTimeoutSeconds = clampInt(playlistTimeoutSeconds, 60, 1800);
        this.queueWaitTimeoutSeconds = clampInt(queueWaitTimeoutSeconds, 15, 1800);
        this.maxJobBytes = Math.max(1024L * 1024L, maxJobBytes);
        this.maxUserBytes = Math.max(this.maxJobBytes, maxUserBytes);
        this.maxTotalBytes = Math.max(this.maxUserBytes, maxTotalBytes);
        this.allowedHosts = allowedHosts == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(allowedHosts));

        this.mediaMode = mediaMode == null ? MediaMode.GATEWAY : mediaMode;
        this.gatewayBaseUrl = normalizeOrigin(gatewayBaseUrl, "");
        this.gatewayLocalUrl = normalizeOrigin(gatewayLocalUrl, "http://127.0.0.1:8787");
        this.sharedSecret = Objects.requireNonNull(sharedSecret, "sharedSecret");
        this.production = production;
        this.allowDevSecret = allowDevSecret;
        this.allowInsecureRemoteHttp = allowInsecureRemoteHttp;
        this.deploymentId = (deploymentId == null || deploymentId.isBlank())
                ? "deploy-s3-paper-26.2-87"
                : deploymentId.trim();
        this.mediaRoot = Objects.requireNonNull(mediaRoot, "mediaRoot").toAbsolutePath().normalize();
        this.standaloneBindHost = (standaloneBindHost == null || standaloneBindHost.isBlank())
                ? "127.0.0.1"
                : standaloneBindHost.trim();
        this.standaloneHttpPort = clampInt(standaloneHttpPort, 0, 65535);
        this.standalonePublicUrl = standalonePublicUrl == null ? "" : normalizeOrigin(standalonePublicUrl, "");
        this.tokenTtlSeconds = Math.max(60L, Math.min(3600L, tokenTtlSeconds));
        this.tokenRefreshSeconds = Math.max(30L, Math.min(this.tokenTtlSeconds - 30L, tokenRefreshSeconds));

        this.maxRangeMeters = clampDouble(maxRangeMeters, 4.0, 128.0);
        this.mobHeadbangDefault = mobHeadbangDefault;
        this.mobHeadbangRadius = clampDouble(mobHeadbangRadius, 2.0, 64.0);
        this.mobHeadbangMaxPerSession = clampInt(mobHeadbangMaxPerSession, 1, 64);
        this.mobHeadbangGlobalTickCap = clampInt(mobHeadbangGlobalTickCap, 1, 128);
        this.hologramEnabled = hologramEnabled;
        this.mobHeadbangAllowTamedPets = allowTamedPets;
        this.mobHeadbangAllowNamedVillagers = allowNamedVillagers;
        this.mobHeadbangHypeThreshold = normalizeMobHeadbangHypeThreshold(hypeThreshold);
        this.mobHeadbangPhaseSpreadMs = clampInt(phaseSpreadMs, 0, 250);
        this.mobHeadbangGroups = normalizeMobHeadbangGroups(groups);
    }

    public static JukeboxConfig fromBukkit(FileConfiguration cfg, Path dataFolder) {
        Path normalizedData = dataFolder.toAbsolutePath().normalize();
        Path pluginsDir = normalizedData.getParent();

        String ytDlp = cfg.getString("tools.yt-dlp", "C:/fugu-work/tools/yt-dlp.exe");
        String ffmpeg = cfg.getString("tools.ffmpeg", "C:/fugu-work/tools/ffmpeg/bin/ffmpeg.exe");
        String ffprobe = cfg.getString("tools.ffprobe", "C:/fugu-work/tools/ffmpeg/bin/ffprobe.exe");

        String format = cfg.getString("audio.format", "opus");
        int bitrate = cfg.getInt("audio.bitrate-kbps", 192);
        boolean loudnorm = cfg.getBoolean("audio.loudnorm", false);

        int maxDuration = cfg.getInt("ingest.max-duration-seconds", 1800);
        int maxPlaylist = cfg.getInt("ingest.max-playlist-items", 50);
        int maxConcurrent = cfg.getInt("ingest.max-concurrent-jobs", 2);
        int maxQueued = cfg.getInt("ingest.max-queued-jobs", 16);
        int ratePerMin = cfg.getInt("ingest.rate-limit-per-minute", 3);
        int singleTimeout = cfg.getInt("ingest.single-timeout-seconds", 180);
        int playlistTimeout = cfg.getInt("ingest.playlist-timeout-seconds", 600);
        int queueWaitTimeout = cfg.getInt("ingest.queue-wait-timeout-seconds", 300);
        long maxJobBytes = cfg.getLong("ingest.max-job-bytes", 104_857_600L);
        long maxUserBytes = cfg.getLong("ingest.max-user-bytes", 536_870_912L);
        long maxTotalBytes = cfg.getLong("ingest.max-total-bytes", 4_294_967_296L);

        List<String> hostList = cfg.getStringList("ingest.allowed-hosts");
        if (hostList == null || hostList.isEmpty()) {
            hostList = List.of(
                    "youtube.com", "youtu.be", "music.youtube.com",
                    "soundcloud.com", "nicovideo.jp", "bandcamp.com",
                    "open.spotify.com", "music.apple.com"
            );
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String h : hostList) {
            if (h != null && !h.isBlank()) {
                hosts.add(h.trim().toLowerCase(Locale.ROOT));
            }
        }
        // Safe v1 -> v2 upgrade: append public Spotify/Apple Music hosts ONLY when the existing config
        // has no config-version >= 2 and still matches the unmodified legacy 6-host default list.
        int configVersion = cfg.getInt("config-version", 1);
        if (configVersion < CURRENT_CONFIG_VERSION && hosts.equals(LEGACY_V1_DEFAULT_ALLOWED_HOSTS)) {
            hosts.add("open.spotify.com");
            hosts.add("music.apple.com");
        }

        String rawMode = cfg.getString("media.mode", "gateway");
        MediaMode mode = "standalone".equalsIgnoreCase(rawMode) ? MediaMode.STANDALONE : MediaMode.GATEWAY;
        boolean production = cfg.getBoolean("media.production", false);
        boolean allowDevSecret = cfg.getBoolean("media.allow-dev-secret", true);
        boolean allowInsecureRemoteHttp = cfg.getBoolean("media.allow-insecure-remote-http", false);
        String depId = cfg.getString("media.deployment-id", "deploy-s3-paper-26.2-87");

        String gatewayUrl = cfg.getString("media.gateway-base-url", "");
        String gatewayLocalUrl = cfg.getString("media.gateway-local-url", "http://127.0.0.1:8787");
        String secretFile = cfg.getString("media.gateway-shared-secret-file", "");
        String inlineSecret = cfg.getString("media.gateway-shared-secret", "");

        // Optional auto-discovery from sibling FuguMediaBridge config if blank
        if (pluginsDir != null) {
            Path bridgeDir = pluginsDir.resolve("FuguMediaBridge");
            Path bridgeCfgPath = bridgeDir.resolve("config.yml");
            if (Files.isRegularFile(bridgeCfgPath)) {
                try {
                    YamlConfiguration bridgeCfg = YamlConfiguration.loadConfiguration(bridgeCfgPath.toFile());
                    if (gatewayUrl == null || gatewayUrl.isBlank()) {
                        String pub = bridgeCfg.getString("public-gateway-url", "");
                        String legacy = bridgeCfg.getString("gateway-base-url", "");
                        gatewayUrl = (pub != null && !pub.isBlank()) ? pub : legacy;
                    }
                    if ((secretFile == null || secretFile.isBlank()) && (inlineSecret == null || inlineSecret.isBlank())) {
                        String bridgeSecretFile = bridgeCfg.getString("shared-secret-file", "");
                        if (bridgeSecretFile != null && !bridgeSecretFile.isBlank()) {
                            Path resolved = resolvePath(bridgeSecretFile, bridgeDir);
                            if (resolved != null && Files.isRegularFile(resolved)) {
                                secretFile = resolved.toString();
                            }
                        }
                        if (secretFile == null || secretFile.isBlank()) {
                            String bridgeInline = bridgeCfg.getString("shared-secret", "");
                            if (bridgeInline != null && !bridgeInline.isBlank()) {
                                inlineSecret = bridgeInline;
                            }
                        }
                    }
                    if (depId == null || depId.isBlank()) {
                        depId = bridgeCfg.getString("deployment-id", "deploy-s3-paper-26.2-87");
                    }
                } catch (Exception ignored) {
                    // Fall back to local config values
                }
            }
        }

        String resolvedSecret = resolveSecret(production, allowDevSecret, inlineSecret, secretFile, normalizedData);
        String rawMediaRoot = cfg.getString("media.media-root", "media");
        Path mediaRoot = resolvePath(rawMediaRoot, normalizedData);
        if (mediaRoot == null) {
            mediaRoot = normalizedData.resolve("media");
        }

        String standaloneBind = cfg.getString("media.standalone-bind-host", "127.0.0.1");
        int standalonePort = cfg.getInt("media.standalone-http-port", 28765);
        String standalonePublic = cfg.getString("media.standalone-public-url", "");
        long tokenTtl = cfg.getLong("media.token-ttl-seconds", 900L);
        long tokenRefresh = cfg.getLong("media.token-refresh-seconds", 600L);

        double maxRange = cfg.getDouble("playback.max-range-meters", 48.0);
        boolean headbangDefault = cfg.getBoolean("playback.mob-headbang-default", true);
        double headbangRadius = cfg.getDouble("playback.mob-headbang-radius", 24.0);
        int headbangPerSession = cfg.getInt("playback.mob-headbang-max-per-session", 32);
        int headbangGlobalCap = cfg.getInt("playback.mob-headbang-global-tick-cap", 64);
        boolean hologramEnabled = cfg.getBoolean("playback.hologram-enabled", true);
        boolean headbangAllowTamedPets = readMobHeadbangBoolean(
                cfg, "playback.mob-headbang-allow-tamed-pets", true);
        boolean headbangAllowNamedVillagers = readMobHeadbangBoolean(
                cfg, "playback.mob-headbang-allow-named-villagers", true);
        double headbangHypeThreshold = readMobHeadbangHypeThreshold(cfg);
        String phaseSpreadPath = "playback.mob-headbang-phase-spread-ms";
        int headbangPhaseSpreadMs = (cfg.contains(phaseSpreadPath) && cfg.isInt(phaseSpreadPath))
                ? cfg.getInt(phaseSpreadPath)
                : DEFAULT_MOB_HEADBANG_PHASE_SPREAD_MS;
        Map<String, Boolean> headbangGroups = readMobHeadbangGroups(cfg);

        return new JukeboxConfig(
                ytDlp, ffmpeg, ffprobe,
                format, bitrate, loudnorm,
                maxDuration, maxPlaylist, maxConcurrent, maxQueued, ratePerMin,
                singleTimeout, playlistTimeout, queueWaitTimeout,
                maxJobBytes, maxUserBytes, maxTotalBytes, hosts,
                mode, gatewayUrl, gatewayLocalUrl, resolvedSecret, production, allowDevSecret, allowInsecureRemoteHttp,
                depId, mediaRoot, standaloneBind, standalonePort, standalonePublic,
                tokenTtl, tokenRefresh,
                maxRange, headbangDefault, headbangRadius, headbangPerSession, headbangGlobalCap, hologramEnabled,
                headbangAllowTamedPets, headbangAllowNamedVillagers,
                headbangHypeThreshold, headbangPhaseSpreadMs, headbangGroups
        );
    }

    public static String resolveSecret(
            boolean production,
            boolean allowDevSecret,
            String inlineSecret,
            String secretFile,
            Path dataFolder
    ) {
        String candidate = null;
        if (secretFile != null && !secretFile.isBlank()) {
            Path p = resolvePath(secretFile.trim(), dataFolder);
            if (p != null && Files.isRegularFile(p)) {
                try {
                    if (Files.size(p) <= MAX_SECRET_FILE_BYTES) {
                        String content = Files.readString(p, StandardCharsets.UTF_8);
                        candidate = firstLine(content);
                    }
                } catch (IOException ignored) {
                }
            }
        }
        if ((candidate == null || candidate.isBlank()) && inlineSecret != null && !inlineSecret.isBlank()) {
            candidate = inlineSecret.trim();
        }
        if (candidate == null || candidate.isBlank()) {
            if (!production && allowDevSecret) {
                return DEV_SECRET;
            }
            throw new IllegalStateException("Missing jukebox shared secret");
        }
        if (DEV_SECRET.equals(candidate)) {
            if (production || !allowDevSecret) {
                throw new IllegalStateException("Dev shared secret refused in production");
            }
            return DEV_SECRET;
        }
        if (production && candidate.length() < MIN_PROD_SECRET_LEN) {
            throw new IllegalStateException("Shared secret too short for production");
        }
        return candidate;
    }

    /**
     * Resolves the media base origin for a client (JB-36).
     * Loopback HTTP (127.0.0.1) is ONLY returned when {@code clientIsLoopback == true}.
     * When {@code production == true && !allowInsecureRemoteHttp}, remote origins MUST be {@code https://}
     * (failing closed to empty string rather than leaking Bearer tokens over plain HTTP or returning 127.0.0.1).
     */
    public String resolveMediaBaseUrlForClient(boolean clientIsLoopback, int actualStandalonePort) {
        if (mediaMode == MediaMode.STANDALONE) {
            if (clientIsLoopback) {
                int port = actualStandalonePort > 0 ? actualStandalonePort : standaloneHttpPort;
                return "http://127.0.0.1:" + port;
            }
            return filterRemoteOrigin(standalonePublicUrl);
        }
        if (clientIsLoopback) {
            return !gatewayLocalUrl.isEmpty() ? gatewayLocalUrl : "http://127.0.0.1:8787";
        }
        return filterRemoteOrigin(gatewayBaseUrl);
    }

    private String filterRemoteOrigin(String candidate) {
        if (candidate == null || candidate.isEmpty()) {
            return "";
        }
        if (isLoopbackOrigin(candidate)) {
            return "";
        }
        if (production && !allowInsecureRemoteHttp && !isHttpsOrigin(candidate)) {
            return "";
        }
        return candidate;
    }

    public static boolean isHttpsOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI(origin.trim());
            return "https".equalsIgnoreCase(uri.getScheme());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public static boolean isLoopbackOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI(origin.trim());
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String lower = host.trim().toLowerCase(Locale.ROOT);
            return "localhost".equals(lower)
                    || "127.0.0.1".equals(lower)
                    || lower.startsWith("127.")
                    || "::1".equals(lower)
                    || "[::1]".equals(lower)
                    || "0.0.0.0".equals(lower);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public static String normalizeOrigin(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                return fallback;
            }
            if (uri.getUserInfo() != null || uri.getHost() == null || uri.getHost().isBlank()) {
                return fallback;
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return fallback;
            }
            String out = trimmed;
            while (out.endsWith("/")) {
                out = out.substring(0, out.length() - 1);
            }
            return out;
        } catch (URISyntaxException e) {
            return fallback;
        }
    }

    private static Path resolvePath(String setting, Path baseDir) {
        if (setting == null || setting.isBlank()) {
            return null;
        }
        Path p = Path.of(setting.trim());
        if (p.isAbsolute()) {
            return p.normalize();
        }
        if (baseDir == null) {
            return null;
        }
        return baseDir.toAbsolutePath().normalize().resolve(p).normalize();
    }

    private static String firstLine(String text) {
        if (text == null) return "";
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        int cut = text.length();
        int r = text.indexOf('\r');
        int n = text.indexOf('\n');
        if (r >= 0) cut = Math.min(cut, r);
        if (n >= 0) cut = Math.min(cut, n);
        return text.substring(0, cut).trim();
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        if (!Double.isFinite(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    private static double normalizeMobHeadbangHypeThreshold(double v) {
        // Non-finite must fall back to the default, never to 0.0 (clampDouble would do that).
        if (!Double.isFinite(v)) return DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD;
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static Map<String, Boolean> normalizeMobHeadbangGroups(Map<String, Boolean> groups) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String key : MOB_HEADBANG_GROUP_KEYS) {
            Boolean value = groups == null ? null : groups.get(key);
            out.put(key, value == null ? Boolean.TRUE : value);
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, Boolean> mobHeadbangGroupsAll(boolean value) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String key : MOB_HEADBANG_GROUP_KEYS) {
            out.put(key, value);
        }
        return out;
    }

    private static boolean readMobHeadbangBoolean(FileConfiguration cfg, String path, boolean missingDefault) {
        if (!cfg.contains(path)) return missingDefault;
        return cfg.isBoolean(path) && cfg.getBoolean(path);
    }

    private static double readMobHeadbangHypeThreshold(FileConfiguration cfg) {
        String path = "playback.mob-headbang-hype-threshold";
        if (!cfg.contains(path)) return DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD;
        Object raw = cfg.get(path);
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (Double.isFinite(value)) {
                return Math.max(0.0, Math.min(1.0, value));
            }
        }
        return DEFAULT_MOB_HEADBANG_HYPE_THRESHOLD;
    }

    private static Map<String, Boolean> readMobHeadbangGroups(FileConfiguration cfg) {
        String parent = "playback.mob-headbang-groups";
        if (!cfg.contains(parent)) return mobHeadbangGroupsAll(true);
        if (!cfg.isConfigurationSection(parent)) return mobHeadbangGroupsAll(false);
        Map<String, Boolean> groups = new LinkedHashMap<>();
        for (String key : MOB_HEADBANG_GROUP_KEYS) {
            groups.put(key, readMobHeadbangBoolean(cfg, parent + "." + key, true));
        }
        return groups;
    }

    public String ytDlpPath() { return ytDlpPath; }
    public String ffmpegPath() { return ffmpegPath; }
    public String ffprobePath() { return ffprobePath; }
    public String audioFormat() { return audioFormat; }
    public int audioBitrateKbps() { return audioBitrateKbps; }
    public boolean loudnorm() { return loudnorm; }
    public int maxDurationSeconds() { return maxDurationSeconds; }
    public int maxPlaylistItems() { return maxPlaylistItems; }
    public int maxConcurrentJobs() { return maxConcurrentJobs; }
    public int maxQueuedJobs() { return maxQueuedJobs; }
    public int rateLimitPerMinute() { return rateLimitPerMinute; }
    public int singleTimeoutSeconds() { return singleTimeoutSeconds; }
    public int playlistTimeoutSeconds() { return playlistTimeoutSeconds; }
    public int queueWaitTimeoutSeconds() { return queueWaitTimeoutSeconds; }
    public long maxJobBytes() { return maxJobBytes; }
    public long maxUserBytes() { return maxUserBytes; }
    public long maxTotalBytes() { return maxTotalBytes; }
    public Set<String> allowedHosts() { return allowedHosts; }
    public List<String> allowedHostsList() { return new ArrayList<>(allowedHosts); }
    public MediaMode mediaMode() { return mediaMode; }
    public String gatewayBaseUrl() { return gatewayBaseUrl; }
    public String gatewayLocalUrl() { return gatewayLocalUrl; }
    public String sharedSecret() { return sharedSecret; }
    public boolean production() { return production; }
    public boolean allowDevSecret() { return allowDevSecret; }
    public boolean allowInsecureRemoteHttp() { return allowInsecureRemoteHttp; }
    public String deploymentId() { return deploymentId; }
    public Path mediaRoot() { return mediaRoot; }
    public String standaloneBindHost() { return standaloneBindHost; }
    public int standaloneHttpPort() { return standaloneHttpPort; }
    public String standalonePublicUrl() { return standalonePublicUrl; }
    public long tokenTtlSeconds() { return tokenTtlSeconds; }
    public long tokenRefreshSeconds() { return tokenRefreshSeconds; }
    public double maxRangeMeters() { return maxRangeMeters; }
    public boolean mobHeadbangDefault() { return mobHeadbangDefault; }
    public double mobHeadbangRadius() { return mobHeadbangRadius; }
    public int mobHeadbangMaxPerSession() { return mobHeadbangMaxPerSession; }
    public int mobHeadbangGlobalTickCap() { return mobHeadbangGlobalTickCap; }
    public boolean hologramEnabled() { return hologramEnabled; }
    public boolean mobHeadbangAllowTamedPets() { return mobHeadbangAllowTamedPets; }
    public boolean mobHeadbangAllowNamedVillagers() { return mobHeadbangAllowNamedVillagers; }
    public double mobHeadbangHypeThreshold() { return mobHeadbangHypeThreshold; }
    public int mobHeadbangPhaseSpreadMs() { return mobHeadbangPhaseSpreadMs; }
    public Map<String, Boolean> mobHeadbangGroups() { return mobHeadbangGroups; }
}
