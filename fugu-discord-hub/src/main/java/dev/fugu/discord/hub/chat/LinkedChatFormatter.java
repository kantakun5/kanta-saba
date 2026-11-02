package dev.fugu.discord.hub.chat;

import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/** D-068: linked {@code MC:username(gray):msg}; unlinked sender-only. */
public final class LinkedChatFormatter {
    public static final TextColor DISCORD_ID_COLOR = NamedTextColor.GRAY;

    private LinkedChatFormatter() {}

    public static Component formatLinked(String minecraftName, String discordUsername, String message) {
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

    public static String plainLinked(String minecraftName, String discordUsername, String message) {
        if (isSnowflake(discordUsername)) {
            return plainUnlinked(minecraftName, message);
        }
        return minecraftName + ":" + discordUsername + ":" + message;
    }

    public static String plainUnlinked(String senderOnly, String message) {
        return senderOnly + ":" + message;
    }

    public static Component format(
            String minecraftName, Optional<String> discordUsername, String message, boolean fromMinecraft) {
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
            String minecraftName, Optional<String> discordUsername, String message, boolean fromMinecraft) {
        if (isDisplayable(discordUsername)) {
            return plainLinked(minecraftName, discordUsername.get(), message);
        }
        return plainUnlinked(displayName(discordUsername, minecraftName, fromMinecraft), message);
    }
}
