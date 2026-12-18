package dev.fugu.media.bridge;

import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Click-to-play voice line (B-261): {@code [ボイス] <author> ▶ <m:ss>}.
 * The click command carries only the asset id; URLs, read tokens and secrets are never shown.
 */
public final class VoiceChat {
    public static final int MAX_DURATION_MS = 30_000;
    /** Gateway voice size cap (B-261 §4.1): 512 KiB per voice asset. */
    public static final int MAX_BYTES = 512 * 1024;
    /** Duration tolerance above the configured max (client 30s / gateway 30.5s alignment). */
    public static final int DURATION_TOLERANCE_MS = 500;
    public static final int DEFAULT_MAX_SECONDS = 30;
    /** Design cap for {@code voice-max-seconds}: never above the fixed 30s client/gateway limit. */
    public static final int MAX_SECONDS_CAP = 30;

    private VoiceChat() {}

    /**
     * Normalizes {@code voice-max-seconds}: non-positive/absurd values fall back to 30, otherwise
     * clamped to 1..30 so the setting can never exceed the fixed client (30s) / gateway (30.5s) caps.
     */
    public static int normalizeMaxSeconds(long raw) {
        if (raw <= 0 || raw > 86_400L) {
            return DEFAULT_MAX_SECONDS;
        }
        return (int) Math.min(MAX_SECONDS_CAP, Math.max(1L, raw));
    }

    /** Effective duration limit in ms: normalized max seconds plus the 500ms tolerance. */
    public static long maxDurationMs(int maxSeconds) {
        return normalizeMaxSeconds(maxSeconds) * 1000L + DURATION_TOLERANCE_MS;
    }

    public static boolean exceedsMaxDuration(int durationMs, int maxSeconds) {
        return durationMs < 0 || durationMs > maxDurationMs(maxSeconds);
    }

    public static boolean exceedsMaxBytes(int bytes) {
        return bytes < 0 || bytes > MAX_BYTES;
    }

    /** Lower-cased mime without parameters; {@code ""} for null/blank input. */
    public static String normalizeMime(String mime) {
        if (mime == null || mime.isBlank()) {
            return "";
        }
        return mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /** Voice assets are {@code audio/ogg} only (B-261); parameters/case are tolerated. */
    public static boolean isOggMime(String mime) {
        return "audio/ogg".equals(normalizeMime(mime));
    }

    public static String author(String raw) {
        return ImageChat.author(raw);
    }

    /** {@code m:ss} in {@code 0:00}..{@code 0:30}; negative clamps to 0, over-max clamps to 30s. */
    public static String formatDurationMs(int durationMs) {
        int clamped = Math.max(0, Math.min(durationMs, MAX_DURATION_MS));
        int totalSeconds = clamped / 1000;
        return (totalSeconds / 60) + ":" + String.format(Locale.ROOT, "%02d", totalSeconds % 60);
    }

    public static String plain(String author, int durationMs) {
        return "[ボイス] " + author(author) + " ▶ " + formatDurationMs(durationMs);
    }

    public static Component component(String author, String assetId, int durationMs) {
        String id = assetId == null ? "" : assetId.trim();
        return Component.text(plain(author, durationMs))
                .color(NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand("media voice show " + id))
                .hoverEvent(
                        HoverEvent.showText(
                                Component.text("クリックで再生（自分のクライアントだけに聞こえます）")));
    }
}
