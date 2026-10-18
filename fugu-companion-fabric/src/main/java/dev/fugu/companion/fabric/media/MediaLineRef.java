package dev.fugu.companion.fabric.media;

import java.util.Locale;
import java.util.UUID;

/** Ids on a {@code [画像] … クリックで見る} line. The id is an offer id or an asset UUID. */
public final class MediaLineRef {
    private MediaLineRef() {}

    /** Lowercase offer id ({@code 8} hex) or canonical UUID. Anything else is null. */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || id.indexOf(' ') >= 0) {
            return null;
        }
        if (id.matches("[0-9a-f]{8}")) {
            return id;
        }
        try {
            String canonical = UUID.fromString(id).toString();
            return canonical.equals(id) ? canonical : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static boolean isUuid(String id) {
        String normalized = normalize(id);
        return normalized != null && normalized.indexOf('-') > 0;
    }

    /** Plain chat text, or null when it is not an image line. */
    public static String fromPlain(String text) {
        if (text == null || !text.contains("クリックで見る")) {
            return null;
        }
        int at = text.lastIndexOf("id=");
        if (at < 0 || at + 3 >= text.length()) {
            return null;
        }
        return normalize(text.substring(at + 3));
    }

    /**
     * Click command {@code media show <id>}, with or without a leading slash.
     * Null when the command is something else.
     */
    public static String commandTarget(String command) {
        if (command == null) {
            return null;
        }
        String trimmed = command.trim();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        String prefix = "media show ";
        if (trimmed.length() <= prefix.length() || !trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return null;
        }
        return normalize(trimmed.substring(prefix.length()));
    }

    /** A spacer line is spaces only, so it reserves height without drawing glyphs. */
    public static boolean spacesOnly(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ') {
                return false;
            }
        }
        return true;
    }
}
