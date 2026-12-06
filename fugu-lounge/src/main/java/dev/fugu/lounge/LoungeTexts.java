package dev.fugu.lounge;

import dev.fugu.lounge.core.LoungeConfig;
import java.text.NumberFormat;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.CommandSender;

/**
 * Shared Japanese text formatting, coin display helpers, and Paper GUI title/button styling.
 */
public final class LoungeTexts {
    /** Non-neon dark ink title color required by MINECRAFT-UI-DESIGN-SYSTEM v2. */
    public static final TextColor GUI_TITLE_COLOR = TextColor.color(0x3F3F3F);

    public static final Component PREFIX = Component.text("[Lounge] ", NamedTextColor.GOLD, TextDecoration.BOLD);

    private LoungeTexts() {}

    /** Formats minor units (100 minor = 1 coin) with comma separators, e.g. {@code 15,000 コイン}. */
    public static String formatCoins(long minor) {
        return formatCoinsNumber(minor) + " コイン";
    }

    /** Formats minor units as a comma-separated coin number without unit suffix. */
    public static String formatCoinsNumber(long minor) {
        long whole = minor / LoungeConfig.MINOR_PER_COIN;
        long frac = Math.abs(minor % LoungeConfig.MINOR_PER_COIN);
        NumberFormat fmt = NumberFormat.getIntegerInstance(Locale.US);
        String wholeStr = (minor < 0L && whole == 0L) ? "-0" : fmt.format(whole);
        if (frac == 0L) {
            return wholeStr;
        }
        return wholeStr + "." + String.format(Locale.ROOT, "%02d", frac);
    }

    /** Builds a chest GUI title using {@link #GUI_TITLE_COLOR} (#3F3F3F) without neon colors. */
    public static Component guiTitle(String title) {
        return Component.text(title == null ? "" : title, GUI_TITLE_COLOR);
    }

    public static Component itemName(String text, TextColor color) {
        return Component.text(text == null ? "" : text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static Component itemNameBold(String text, TextColor color) {
        return Component.text(text == null ? "" : text, color, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false);
    }

    public static Component lore(String text, TextColor color) {
        return Component.text(text == null ? "" : text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static Component msg(String text, NamedTextColor color) {
        return PREFIX.append(Component.text(text == null ? "" : text, color));
    }

    public static void send(CommandSender sender, String text, NamedTextColor color) {
        if (sender != null && text != null) {
            sender.sendMessage(msg(text, color));
        }
    }

    public static void sendInfo(CommandSender sender, String text) {
        send(sender, text, NamedTextColor.WHITE);
    }

    public static void sendSuccess(CommandSender sender, String text) {
        send(sender, text, NamedTextColor.GREEN);
    }

    public static void sendWarn(CommandSender sender, String text) {
        send(sender, text, NamedTextColor.YELLOW);
    }

    public static void sendError(CommandSender sender, String text) {
        send(sender, text, NamedTextColor.RED);
    }
}
