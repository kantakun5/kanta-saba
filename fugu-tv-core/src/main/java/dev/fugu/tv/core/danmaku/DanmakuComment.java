package dev.fugu.tv.core.danmaku;

import java.util.Locale;
import java.util.Objects;

/** One sanitized danmaku comment. Text is plain-text only: control characters and section signs are removed. */
public record DanmakuComment(long vposMs, long no, String text, Mode mode) {

    public enum Mode {
        NAKA,
        UE,
        SHITA;

        public static Mode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return NAKA;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "ue", "top" -> UE;
                case "shita", "bottom" -> SHITA;
                case "naka", "normal", "scroll" -> NAKA;
                default -> throw new IllegalArgumentException("Unknown danmaku mode: " + raw);
            };
        }
    }

    public DanmakuComment {
        if (vposMs < 0L) {
            throw new IllegalArgumentException("vposMs must not be negative");
        }
        if (no < 0L) {
            throw new IllegalArgumentException("no must not be negative");
        }
        text = NicoDanmakuParser.sanitizeText(text == null ? "" : text);
        mode = mode == null ? Mode.NAKA : mode;
        Objects.requireNonNull(text, "text");
    }

    public DanmakuComment(long vposMs, long no, String text) {
        this(vposMs, no, text, Mode.NAKA);
    }

    public int textCodePointCount() {
        return text.codePointCount(0, text.length());
    }
}
