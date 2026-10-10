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
        return minecraftName + ":" + discordUsername + ":" + message;
    }

    public static String plainUnlinked(String senderOnly, String message) {
        return senderOnly + ":" + message;
    }

    public static Component format(
            String minecraftName, Optional<String> discordUsername, String message, boolean fromMinecraft) {
        if (discordUsername.isPresent() && !discordUsername.get().isBlank()) {
            String mc = minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName;
            return formatLinked(mc, discordUsername.get(), message);
        }
        String sender = fromMinecraft
                ? (minecraftName == null || minecraftName.isBlank() ? "?" : minecraftName)
                : "?";
        return formatUnlinked(sender, message);
    }
}
