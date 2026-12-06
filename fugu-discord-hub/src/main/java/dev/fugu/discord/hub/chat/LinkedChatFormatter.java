package dev.fugu.discord.hub.chat;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/** D-068: linked {@code MC:username(gray):msg}; unlinked sender-only. */
public final class LinkedChatFormatter {
    public static final TextColor DISCORD_ID_COLOR = NamedTextColor.GRAY;
    public static final String EMOJI_INSERTION_PREFIX = "fugu_emoji:";

    private LinkedChatFormatter() {}

    public static Component formatLinked(
            String minecraftName, String discordUsername, String message) {
        Objects.requireNonNull(minecraftName, "minecraftName");
        Objects.requireNonNull(discordUsername, "discordUsername");
        Objects.requireNonNull(message, "message");
        if (isSnowflake(discordUsername)) {
            return formatUnlinked(minecraftName, message);
        }
        return Component.text()
                .append(Component.text(minecraftName, NamedTextColor.WHITE))
                .append(Component.text(":", DISCORD_ID_COLOR))
                .append(Component.text(discordUsername, DISCORD_ID_COLOR))
                .append(Component.text(":", DISCORD_ID_COLOR))
                .append(Component.text(message, NamedTextColor.WHITE))
                .build();
    }

    public static Component formatUnlinked(String senderOnly, String message) {
        Objects.requireNonNull(senderOnly, "senderOnly");
        Objects.requireNonNull(message, "message");
        return Component.text()
                .append(Component.text(senderOnly, NamedTextColor.WHITE))
                .append(Component.text(":", NamedTextColor.WHITE))
                .append(Component.text(message, NamedTextColor.WHITE))
                .build();
    }

    public static Component formatMessageWithEmojis(String message, EmojiCatalog catalog) {
        return formatMessageWithEmojis(message, catalog, entry -> true);
    }

    public static Component formatMessageWithEmojis(
            String message, EmojiCatalog catalog, Predicate<EmojiCatalog.Entry> allowed) {
        String safe = message == null ? "" : message;
        List<EmojiText.Segment> segments = EmojiText.parseCustomEmojis(safe, catalog, allowed);
        if (segments.isEmpty()) {
            return Component.text("", NamedTextColor.WHITE);
        }
        TextComponent.Builder builder = Component.text();
        for (EmojiText.Segment segment : segments) {
            if (segment instanceof EmojiText.TextSegment textSeg) {
                builder.append(Component.text(textSeg.text(), NamedTextColor.WHITE));
            } else if (segment instanceof EmojiText.CustomEmojiSegment emojiSeg) {
                String colonAlias = ":" + emojiSeg.alias() + ":";
                builder.append(
                        Component.text(colonAlias, NamedTextColor.WHITE)
                                .insertion(EMOJI_INSERTION_PREFIX + emojiSeg.id() + ":" + emojiSeg.alias())
                                .hoverEvent(HoverEvent.showText(Component.text(colonAlias))));
            }
        }
        return builder.build();
    }

    public static Component formatWithEmojis(
            String minecraftName,
            Optional<String> discordUsername,
            String message,
            boolean fromMinecraft,
            EmojiCatalog catalog) {
        return formatWithEmojis(
                minecraftName, discordUsername, message, fromMinecraft, catalog, entry -> true);
    }

    public static Component formatWithEmojis(
            String minecraftName,
            Optional<String> discordUsername,
            String message,
            boolean fromMinecraft,
            EmojiCatalog catalog,
            Predicate<EmojiCatalog.Entry> allowed) {
        Component body = formatMessageWithEmojis(message, catalog, allowed);
        if (isDisplayable(discordUsername)) {
            String mc = minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName;
            String dc = discordUsername.get().strip();
            return Component.text()
                    .append(Component.text(mc, NamedTextColor.WHITE))
                    .append(Component.text(":" + dc + ":", DISCORD_ID_COLOR))
                    .append(Component.text(" ", NamedTextColor.WHITE))
                    .append(body)
                    .build();
        }
        String display = displayName(discordUsername, minecraftName, fromMinecraft);
        return Component.text()
                .append(Component.text(display, NamedTextColor.WHITE))
                .append(Component.text(": ", NamedTextColor.WHITE))
                .append(body)
                .build();
    }

    public static String formatForDiscord(
            String minecraftName, Optional<String> discordUsername, String message) {
        String mc = minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName;
        String body = message == null ? "" : message;
        if (isDisplayable(discordUsername)) {
            return mc + ":\u200B" + discordUsername.get().strip() + ": " + body;
        }
        return mc + ": " + body;
    }

    public static boolean shouldPrefixDiscordOutbound(
            boolean webhookMode, String processedMessage, String playerName) {
        return shouldPrefixDiscordOutbound(webhookMode, false, processedMessage, playerName);
    }

    public static boolean shouldPrefixDiscordOutbound(
            boolean webhookMode,
            boolean rawMessageOnlyFormat,
            String processedMessage,
            String playerName) {
        if (webhookMode || processedMessage == null || processedMessage.isBlank()) {
            return false;
        }
        if (rawMessageOnlyFormat) {
            return true;
        }
        if (playerName == null || playerName.isBlank()) {
            return true;
        }
        String rest = processedMessage.stripLeading();
        if (startsWithPlayerPrefix(rest, playerName)) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            String stripped = stripLeadingGroupToken(rest);
            if (stripped == null) {
                break;
            }
            rest = stripped;
            if (startsWithPlayerPrefix(rest, playerName)) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithPlayerPrefix(String text, String playerName) {
        if (text.startsWith("<" + playerName + ">")
                || text.startsWith("[" + playerName + "]")) {
            return true;
        }
        String unstyled = stripLeadingMarkdownMarkers(text);
        if (!unstyled.startsWith(playerName)) {
            return false;
        }
        String after = stripLeadingMarkdownMarkers(unstyled.substring(playerName.length()));
        int idx = 0;
        while (idx < after.length() && after.charAt(idx) == ' ') {
            idx++;
        }
        if (idx >= after.length()) {
            return false;
        }
        char sep = after.charAt(idx);
        return sep == ':' || sep == '\u00BB' || sep == '>';
    }

    private static String stripLeadingMarkdownMarkers(String text) {
        int i = 0;
        while (i < text.length()) {
            if (text.startsWith("**", i)
                    || text.startsWith("__", i)
                    || text.startsWith("~~", i)) {
                i += 2;
            } else {
                char c = text.charAt(i);
                if (c == '*' || c == '_' || c == '`') {
                    i++;
                } else {
                    break;
                }
            }
        }
        return text.substring(i);
    }

    private static String stripLeadingGroupToken(String text) {
        String[][] pairs = {
            {"[", "]"},
            {"(", ")"},
            {"**", "**"},
            {"__", "__"},
            {"~~", "~~"},
            {"*", "*"},
            {"`", "`"}
        };
        for (String[] pair : pairs) {
            String open = pair[0];
            String close = pair[1];
            if (text.startsWith(open)) {
                int closeIdx = text.indexOf(close, open.length());
                if (closeIdx > open.length()) {
                    int after = closeIdx + close.length();
                    if (after < text.length() && Character.isWhitespace(text.charAt(after))) {
                        String remainder = text.substring(after).stripLeading();
                        if (!remainder.isEmpty()) {
                            return remainder;
                        }
                    }
                }
            }
        }
        return null;
    }

    public static String plainLinked(
            String minecraftName, String discordUsername, String message) {
        if (isSnowflake(discordUsername)) {
            return plainUnlinked(minecraftName, message);
        }
        return minecraftName + ":" + discordUsername + ":" + message;
    }

    public static String plainUnlinked(String senderOnly, String message) {
        return senderOnly + ":" + message;
    }

    public static Component format(
            String minecraftName,
            Optional<String> discordUsername,
            String message,
            boolean fromMinecraft) {
        String display = displayName(discordUsername, minecraftName, fromMinecraft);
        if (isDisplayable(discordUsername)) {
            String mc = minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName;
            return formatLinked(mc, display, message);
        }
        return formatUnlinked(display, message);
    }

    /**
     * Never expose a numeric Discord snowflake. Unresolved Discord senders get a generic label.
     */
    public static String displayName(
            Optional<String> discordUsername, String minecraftName, boolean fromMinecraft) {
        if (isDisplayable(discordUsername)) {
            return discordUsername.get();
        }
        if (fromMinecraft) {
            return minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName;
        }
        return "Discord";
    }

    public static boolean isSnowflake(String value) {
        return value != null && value.strip().matches("\\d{17,20}");
    }

    public static String safeDiscordSender(String sender) {
        if (sender == null || sender.isBlank() || isSnowflake(sender)) {
            return "Discord";
        }
        return sender.strip();
    }

    public static boolean isDisplayable(Optional<String> discordUsername) {
        return discordUsername != null
                && discordUsername.isPresent()
                && !discordUsername.get().isBlank()
                && !isSnowflake(discordUsername.get());
    }

    /** Safe plain line for the legacy AsyncPlayerChatEvent body. */
    public static String plainChatLine(
            String minecraftName,
            Optional<String> discordUsername,
            String message,
            boolean fromMinecraft) {
        if (isDisplayable(discordUsername)) {
            return plainLinked(minecraftName, discordUsername.get(), message);
        }
        return plainUnlinked(displayName(discordUsername, minecraftName, fromMinecraft), message);
    }
}
