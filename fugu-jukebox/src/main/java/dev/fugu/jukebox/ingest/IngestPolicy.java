package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.security.UrlSafety;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure policy, argument construction, rate limiting, playlist bounds, and log redaction
 * for yt-dlp / ffmpeg ingest (JB-01 / JB-03 / JB-16).
 */
public final class IngestPolicy {
    public static final long RATE_WINDOW_MS = 60_000L;

    public record ValidationOutcome(boolean allowed, String error, UrlSafety.ValidationResult urlResult) {
        public static ValidationOutcome ok(UrlSafety.ValidationResult res) {
            return new ValidationOutcome(true, "", res);
        }

        public static ValidationOutcome fail(String error) {
            return new ValidationOutcome(false, error, null);
        }
    }

    private final int maxDurationSeconds;
    private final int maxPlaylistItems;
    private final int rateLimitPerMinute;
    private final Collection<String> allowedHosts;
    private final UrlSafety.DnsResolver dnsResolver;
    private final Map<UUID, Deque<Long>> userRequestTimestamps = new HashMap<>();

    public IngestPolicy(
            int maxDurationSeconds,
            int maxPlaylistItems,
            int rateLimitPerMinute,
            Collection<String> allowedHosts,
            UrlSafety.DnsResolver dnsResolver
    ) {
        this.maxDurationSeconds = Math.max(1, maxDurationSeconds);
        this.maxPlaylistItems = Math.max(1, Math.min(50, maxPlaylistItems));
        this.rateLimitPerMinute = Math.max(1, rateLimitPerMinute);
        this.allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
        this.dnsResolver = dnsResolver != null ? dnsResolver : UrlSafety.SYSTEM_DNS;
    }

    public static IngestPolicy fromConfig(JukeboxConfig config) {
        return new IngestPolicy(
                config.maxDurationSeconds(),
                config.maxPlaylistItems(),
                config.rateLimitPerMinute(),
                config.allowedHosts(),
                UrlSafety.SYSTEM_DNS
        );
    }

    public ValidationOutcome validateEntryUrl(String url) {
        UrlSafety.ValidationResult res = UrlSafety.validateUrl(url, allowedHosts, dnsResolver);
        if (!res.safe()) {
            return ValidationOutcome.fail(res.error());
        }
        return ValidationOutcome.ok(res);
    }

    public boolean isDurationAllowed(double durationSeconds) {
        if (!Double.isFinite(durationSeconds) || durationSeconds <= 0.0) {
            return false;
        }
        return durationSeconds <= (double) maxDurationSeconds;
    }

    public List<String> enforcePlaylistCap(List<String> entryUrls) {
        if (entryUrls == null || entryUrls.isEmpty()) {
            return List.of();
        }
        int cap = Math.min(entryUrls.size(), maxPlaylistItems);
        List<String> accepted = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            String url = entryUrls.get(i);
            if (validateEntryUrl(url).allowed()) {
                accepted.add(url);
            }
        }
        return accepted;
    }

    public synchronized boolean tryConsumeRateLimit(UUID userId, long nowMs) {
        Objects.requireNonNull(userId, "userId");
        Deque<Long> q = userRequestTimestamps.computeIfAbsent(userId, k -> new ArrayDeque<>());
        long cutoff = nowMs - RATE_WINDOW_MS;
        while (!q.isEmpty() && q.peekFirst() <= cutoff) {
            q.removeFirst();
        }
        if (q.size() >= rateLimitPerMinute) {
            return false;
        }
        q.addLast(nowMs);
        return true;
    }

    public int maxDurationSeconds() { return maxDurationSeconds; }
    public int maxPlaylistItems() { return maxPlaylistItems; }
    public int rateLimitPerMinute() { return rateLimitPerMinute; }

    public static List<String> buildSingleMetadataArgs(String ytDlpPath, String proxyUrl, String url) {
        return List.of(
                ytDlpPath,
                "--ignore-config",
                "--no-exec",
                "--no-cookies",
                "--no-playlist",
                "--proto", "https,http",
                "--proxy", proxyUrl,
                "--dump-json",
                "--",
                url
        );
    }

    public static List<String> buildPlaylistMetadataArgs(
            String ytDlpPath,
            String proxyUrl,
            int maxPlaylistItems,
            String url
    ) {
        int clamped = Math.max(1, Math.min(50, maxPlaylistItems));
        return List.of(
                ytDlpPath,
                "--ignore-config",
                "--no-exec",
                "--no-cookies",
                "--flat-playlist",
                "--playlist-end", Integer.toString(clamped),
                "--proto", "https,http",
                "--proxy", proxyUrl,
                "--dump-json",
                "--",
                url
        );
    }

    public static List<String> buildDownloadAudioArgs(
            String ytDlpPath,
            String proxyUrl,
            long maxJobBytes,
            String outputTemplate,
            String entryUrl
    ) {
        return List.of(
                ytDlpPath,
                "--ignore-config",
                "--no-exec",
                "--no-cookies",
                "--no-playlist",
                "--proto", "https,http",
                "--proxy", proxyUrl,
                "-f", "bestaudio/best",
                "--max-filesize", Long.toString(maxJobBytes),
                "-o", outputTemplate,
                "--",
                entryUrl
        );
    }

    public static List<String> buildFfmpegTranscodeArgs(
            String ffmpegPath,
            Path localInputFile,
            Path localOutputFile,
            String format,
            int bitrateKbps,
            boolean loudnorm
    ) {
        List<String> args = new ArrayList<>();
        args.add(ffmpegPath);
        args.add("-protocol_whitelist");
        args.add("file,pipe");
        args.add("-nostdin");
        args.add("-hide_banner");
        args.add("-loglevel");
        args.add("error");
        args.add("-y");
        args.add("-i");
        args.add(localInputFile.toAbsolutePath().normalize().toString());
        args.add("-vn");
        args.add("-sn");
        args.add("-dn");
        if (loudnorm) {
            args.add("-af");
            args.add("loudnorm=I=-14:TP=-1.5:LRA=11");
        }
        if ("flac".equalsIgnoreCase(format)) {
            args.add("-c:a");
            args.add("flac");
        } else {
            args.add("-c:a");
            args.add("libopus");
            args.add("-b:a");
            args.add(Math.max(64, Math.min(512, bitrateKbps)) + "k");
        }
        args.add("-ar");
        args.add("48000");
        args.add("-ac");
        args.add("2");
        args.add(localOutputFile.toAbsolutePath().normalize().toString());
        return List.copyOf(args);
    }

    public static List<String> buildFfmpegPcmVizArgs(String ffmpegPath, Path localAudioFile) {
        return List.of(
                ffmpegPath,
                "-protocol_whitelist", "file,pipe",
                "-nostdin",
                "-hide_banner",
                "-loglevel", "error",
                "-i", localAudioFile.toAbsolutePath().normalize().toString(),
                "-vn",
                "-ac", "1",
                "-ar", "22050",
                "-f", "s16le",
                "pipe:1"
        );
    }

    public static List<String> buildFfprobeDurationArgs(String ffprobePath, Path localAudioFile) {
        return List.of(
                ffprobePath,
                "-protocol_whitelist", "file,pipe",
                "-v", "error",
                "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1",
                localAudioFile.toAbsolutePath().normalize().toString()
        );
    }

    /**
     * Strips query strings, fragments, and userinfo before any logging (JB-05 / JB-16).
     */
    public static String redactUrlForLog(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "<empty>";
        }
        try {
            URI uri = new URI(rawUrl.trim());
            String scheme = uri.getScheme() != null ? uri.getScheme() : "unknown";
            String host = uri.getHost() != null ? uri.getHost() : "unknown";
            String path = uri.getPath() != null ? uri.getPath() : "";
            if (path.length() > 48) {
                path = path.substring(0, 48) + "...";
            }
            return scheme + "://" + host + path;
        } catch (Exception e) {
            return "<invalid-url>";
        }
    }
}
