package dev.fugu.companion.client.voice;

/**
 * Duration label formatting for voice messages ({@code m:ss}).
 */
public final class VoiceTime {

    private VoiceTime() {
    }

    /**
     * Formats milliseconds as {@code m:ss} (e.g. {@code 0:07}, {@code 0:30}).
     * Negative values are treated as 0 ({@code 0:00}); values over 30 seconds
     * are shown as-is ({@code mm} grows beyond 59 for long input).
     */
    public static String format(long ms) {
        if (ms <= 0) {
            return "0:00";
        }
        long totalSeconds = ms / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
    }
}
