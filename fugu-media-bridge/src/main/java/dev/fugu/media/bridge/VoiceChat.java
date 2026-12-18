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

    private VoiceChat() {}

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
