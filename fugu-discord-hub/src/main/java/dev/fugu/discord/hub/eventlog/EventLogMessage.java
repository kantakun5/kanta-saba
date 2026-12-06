package dev.fugu.discord.hub.eventlog;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable, sanitized Discord payload for server lifecycle and player event logs. */
public record EventLogMessage(
        EventKind kind,
        boolean embed,
        int colorRgb,
        String authorName,
        String authorIconUrl,
        String plainContent) {

    public enum EventKind {
        FIRST_JOIN,
        JOIN,
        LEAVE,
        ACHIEVEMENT,
        DEATH,
        SERVER_STARTUP,
        SERVER_SHUTDOWN
    }

    public static final int COLOR_JOIN = 0x00FF00;
    public static final int COLOR_FIRST_JOIN = 0xFFD700;
    public static final int COLOR_LEAVE = 0xFF0000;
    public static final int COLOR_ACHIEVEMENT = 0xFFD700;
    public static final int COLOR_DEATH = 0x2F3136;

    public static final int MAX_EMBED_AUTHOR_LENGTH = 256;
    public static final int MAX_PLAIN_CONTENT_LENGTH = 2000;
    public static final int MAX_URL_LENGTH = 2000;

    private static final Pattern LEGACY_COLOR_CODE = Pattern.compile("\u00A7[0-9A-FK-ORXa-fk-orx]");
    private static final Pattern CONTROL_TO_SPACE = Pattern.compile("[\r\n\t]+");
    private static final Pattern OTHER_CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    private static final Pattern MULTI_SPACE = Pattern.compile(" {2,}");

    public static EventLogMessage firstJoin(String playerName, String avatarUrl) {
        String name = safePlayerName(playerName);
        return embed(
                EventKind.FIRST_JOIN,
                COLOR_FIRST_JOIN,
                name + " さんがサーバーに初参加です",
                avatarUrl);
    }

    public static EventLogMessage join(String playerName, String avatarUrl) {
        String name = safePlayerName(playerName);
        return embed(
                EventKind.JOIN,
                COLOR_JOIN,
                name + " さんがサーバーに参加しました",
                avatarUrl);
    }

    public static EventLogMessage leave(String playerName, String avatarUrl) {
        String name = safePlayerName(playerName);
        return embed(
                EventKind.LEAVE,
                COLOR_LEAVE,
                name + " さんがサーバーから退出しました",
                avatarUrl);
    }

    public static EventLogMessage achievement(
            String playerName, String advancementTitle, String avatarUrl) {
        String name = safePlayerName(playerName);
        String cleanTitle = sanitizeText(advancementTitle, 180);
        String author =
                cleanTitle.isEmpty()
                        ? name + " は進捗を達成した！"
                        : name + " は進捗「" + cleanTitle + "」を達成した！";
        return embed(EventKind.ACHIEVEMENT, COLOR_ACHIEVEMENT, author, avatarUrl);
    }

    public static EventLogMessage death(String deathMessage, String avatarUrl) {
        String clean = sanitizeText(deathMessage, MAX_EMBED_AUTHOR_LENGTH);
        if (clean.isEmpty()) {
            return null;
        }
        return embed(EventKind.DEATH, COLOR_DEATH, clean, avatarUrl);
    }

    public static EventLogMessage serverStartup() {
        return plain(EventKind.SERVER_STARTUP, ":white_check_mark: **サーバーが起動しました**");
    }

    public static EventLogMessage serverShutdown() {
        return plain(EventKind.SERVER_SHUTDOWN, ":octagonal_sign: **サーバーが停止しました**");
    }

    private static EventLogMessage embed(
            EventKind kind, int colorRgb, String rawAuthor, String rawAvatarUrl) {
        Objects.requireNonNull(kind, "kind");
        String author = sanitizeText(rawAuthor, MAX_EMBED_AUTHOR_LENGTH);
        String icon = sanitizeAvatarUrl(rawAvatarUrl);
        return new EventLogMessage(kind, true, colorRgb, author, icon, "");
    }

    private static EventLogMessage plain(EventKind kind, String rawContent) {
        Objects.requireNonNull(kind, "kind");
        String content = sanitizeText(rawContent, MAX_PLAIN_CONTENT_LENGTH);
        return new EventLogMessage(kind, false, 0, "", null, content);
    }

    static String safePlayerName(String playerName) {
        String clean = sanitizeText(playerName, 64);
        return clean.isEmpty() ? "Player" : clean;
    }

    /**
     * Strips Minecraft color codes and control characters, collapses whitespace, and clamps safely
     * to {@code maxChars} without splitting surrogate pairs.
     */
    public static String sanitizeText(String raw, int maxChars) {
        if (raw == null || raw.isEmpty() || maxChars <= 0) {
            return "";
        }
        String cleaned = LEGACY_COLOR_CODE.matcher(raw).replaceAll("");
        cleaned = CONTROL_TO_SPACE.matcher(cleaned).replaceAll(" ");
        cleaned = OTHER_CONTROL.matcher(cleaned).replaceAll("");
        cleaned = MULTI_SPACE.matcher(cleaned).replaceAll(" ").strip();
        if (cleaned.length() <= maxChars) {
            return cleaned;
        }
        if (maxChars == 1) {
            return "\u2026";
        }
        int cut = maxChars - 1;
        if (cut > 0 && Character.isHighSurrogate(cleaned.charAt(cut - 1))) {
            cut--;
        }
        return cleaned.substring(0, Math.max(0, cut)).stripTrailing() + "\u2026";
    }

    /**
     * Validates an Embed author icon URL. Only http/https URLs without whitespace or control chars
     * within JDA's URL length limit are accepted.
     */
    public static String sanitizeAvatarUrl(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int schemeLen;
        if (lower.startsWith("https://")) {
            schemeLen = 8;
        } else if (lower.startsWith("http://")) {
            schemeLen = 7;
        } else {
            return null;
        }
        if (trimmed.length() <= schemeLen || trimmed.charAt(schemeLen) == '/') {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return null;
            }
        }
        return trimmed;
    }
}
