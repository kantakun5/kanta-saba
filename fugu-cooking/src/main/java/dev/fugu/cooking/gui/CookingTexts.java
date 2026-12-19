package dev.fugu.cooking.gui; 

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.items.CookingItems;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Shared Japanese message formatting and non-neon Minecraft UI text helpers for FuguCooking.
 * All glyphs are strictly BMP ({@code ★☆▶◀●}) to ensure zero tofu rendering in vanilla fonts.
 */
public final class CookingTexts {
    public static final String PREFIX_RAW = "[料理] ";
    public static final TextColor GUI_TITLE_COLOR = TextColor.color(0x3F3F3F);
    public static final TextColor PREFIX_ACCENT = TextColor.color(0xD4961C);
    public static final TextColor TEXT_MUTED = NamedTextColor.GRAY;

    private CookingTexts() {}

    public static Component prefix() {
        return Component.text(PREFIX_RAW, PREFIX_ACCENT);
    }

    public static Component info(String message) {
        return prefix().append(Component.text(safe(message), NamedTextColor.WHITE));
    }

    public static Component success(String message) {
        return prefix().append(Component.text(safe(message), NamedTextColor.GREEN));
    }

    public static Component warn(String message) {
        return prefix().append(Component.text(safe(message), NamedTextColor.YELLOW));
    }

    public static Component error(String message) {
        return prefix().append(Component.text(safe(message), NamedTextColor.RED));
    }

    public static Component highlight(String message) {
        return prefix().append(Component.text(safe(message), NamedTextColor.GOLD));
    }

    public static void sendInfo(CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(info(message));
        }
    }

    public static void sendSuccess(CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(success(message));
        }
    }

    public static void sendWarn(CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(warn(message));
        }
    }

    public static void sendError(CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(error(message));
        }
    }

    public static void sendHighlight(CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(highlight(message));
        }
    }

    public static void actionBar(Player player, String message, NamedTextColor color) {
        if (player != null && player.isOnline()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(safe(message), color == null ? NamedTextColor.GOLD : color));
        }
    }

    public static String stars(int count) {
        int clamped = Math.max(0, Math.min(3, count));
        return "★".repeat(clamped) + "☆".repeat(3 - clamped);
    }

    public static String starsSolid(int count) {
        int clamped = Math.max(1, Math.min(3, count));
        return "★".repeat(clamped);
    }

    public static String synergyStars(int synergy) {
        int clamped = Math.max(1, Math.min(5, synergy));
        return "★".repeat(clamped) + "☆".repeat(5 - clamped);
    }

    public static String formatCoins(long coins) {
        return String.format(Locale.US, "%,d コイン", Math.max(0L, coins));
    }

    /** BMP-safe progress bar using only {@code ●} / {@code ○} glyphs (e.g. {@code ●●○○}). */
    public static String progressBar(int current, int required, int segments) {
        int safeSegments = Math.max(1, segments);
        int safeRequired = Math.max(1, required);
        int filled = (int) Math.round(Math.max(0.0, Math.min(1.0, (double) Math.max(0, current) / safeRequired)) * safeSegments);
        filled = Math.max(0, Math.min(safeSegments, filled));
        return "●".repeat(filled) + "○".repeat(safeSegments - filled);
    }

    public static String formatBuffsSummary(List<BuffSpec> buffs, boolean satiety) {
        List<String> parts = new ArrayList<>();
        if (buffs != null) {
            for (BuffSpec spec : buffs) {
                if (spec != null && spec.hasPotionEffect()) {
                    parts.add(CookingItems.formatBuffLine(spec));
                }
            }
        }
        if (satiety) {
            parts.add("腹持ち(空腹軽減)");
        }
        return parts.isEmpty() ? "満腹回復" : String.join(" / ", parts);
    }

    public static String formatIngredients(List<IngredientToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return "なし";
        }
        List<String> names = new ArrayList<>(tokens.size());
        for (IngredientToken token : tokens) {
            if (token != null) {
                names.add(token.japaneseName());
            }
        }
        return names.isEmpty() ? "なし" : String.join(" / ", names);
    }

    private static String safe(String raw) {
        return raw == null ? "" : raw;
    }
}
