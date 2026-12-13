package dev.fugu.paper.companion;

import dev.fugu.companion.bridge.CoordinateShareService;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;

/** Adventure chat lines for coordinate share / death location (D-044). */
public final class CoordinateMessages {
    private CoordinateMessages() {}

    public static String clipboardText(CoordinateShareService.ServerCoordinates coords) {
        return CoordinateShareService.formatChatLine(coords);
    }

    public static Component shareBroadcast(Player sharer, CoordinateShareService.ServerCoordinates coords) {
        String line = clipboardText(coords);
        return Component.text("[座標] ", NamedTextColor.GOLD)
                .append(
                        Component.text(sharer.getName(), NamedTextColor.YELLOW)
                                .decoration(TextDecoration.BOLD, true))
                .append(Component.text(": ", NamedTextColor.GRAY))
                .append(clickableLine(line));
    }

    public static Component deathLocation(CoordinateShareService.ServerCoordinates coords) {
        return Component.text("死亡地点: ", NamedTextColor.RED)
                .append(clickableLine(clipboardText(coords)))
                .append(Component.text(" — /deathcoords で再表示", NamedTextColor.DARK_GRAY));
    }

    public static Component privateReminder(CoordinateShareService.ServerCoordinates coords) {
        return Component.text("最後の死亡地点: ", NamedTextColor.GRAY)
                .append(clickableLine(clipboardText(coords)));
    }

    public static Component clickableLine(String line) {
        return Component.text(line, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.copyToClipboard(line))
                .hoverEvent(
                        HoverEvent.showText(
                                Component.text("クリックでコピー", NamedTextColor.WHITE)));
    }

    public static String tabLine(CoordinateShareService.ServerCoordinates coords) {
        if (Double.isNaN(coords.y())) {
            return String.format(Locale.ROOT, "%.0f %.0f", coords.x(), coords.z());
        }
        return String.format(
                Locale.ROOT,
                "%.0f %.0f %.0f",
                coords.x(),
                coords.y(),
                coords.z());
    }
}
