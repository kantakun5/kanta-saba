package dev.fugu.playerux;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

final class DeathCoordMessages {
    private DeathCoordMessages() {}

    static Component deathNotice(String worldName, double x, double y, double z) {
        String line = formatLine(worldName, x, y, z);
        return Component.text("死亡地点: ", NamedTextColor.RED)
                .append(clickable(line))
                .append(Component.text(" — /deathcoords で直近5件", NamedTextColor.DARK_GRAY));
    }

    static Component mapNavDeathLine(String worldName, double x, double y, double z) {
        String line = formatLine(worldName, x, y, z);
        return Component.text("死亡地点: ", NamedTextColor.RED)
                .append(
                        Component.text(line + " — マップで案内", NamedTextColor.AQUA)
                                .clickEvent(ClickEvent.runCommand("/map nav death"))
                                .hoverEvent(
                                        HoverEvent.showText(
                                                Component.text(
                                                        "クリックでマップ案内を開始", NamedTextColor.WHITE))));
    }

    static Component reminder(String worldName, double x, double y, double z) {
        return Component.text("最後の死亡地点: ", NamedTextColor.GRAY).append(clickable(formatLine(worldName, x, y, z)));
    }

    static Component recentHeader(int count) {
        return Component.text("直近の死亡地点 (", NamedTextColor.GOLD)
                .append(Component.text(String.valueOf(count), NamedTextColor.YELLOW))
                .append(Component.text("/5)", NamedTextColor.GOLD))
                .append(Component.text(" — クリックでコピー", NamedTextColor.DARK_GRAY));
    }

    static Component recentLine(int index, DeathLocationStore.Entry entry, long nowMs) {
        String line = formatLine(entry.displayName(), entry.x(), entry.y(), entry.z());
        String ago = relativeAgo(nowMs - entry.diedAtMs());
        return Component.text("#" + index + " ", NamedTextColor.YELLOW)
                .append(clickable(line))
                .append(Component.text("  " + ago, NamedTextColor.DARK_GRAY));
    }

    static Component clickable(String line) {
        return Component.text(line, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.copyToClipboard(line))
                .hoverEvent(HoverEvent.showText(Component.text("クリックでコピー", NamedTextColor.WHITE)));
    }

    static String formatLine(String worldName, double x, double y, double z) {
        return String.format(Locale.ROOT, "%s %.1f %.1f %.1f", worldName, x, y, z);
    }

    static String relativeAgo(long ageMs) {
        if (ageMs < 0L) {
            ageMs = 0L;
        }
        long minutes = TimeUnit.MILLISECONDS.toMinutes(ageMs);
        if (minutes < 1L) {
            return "たった今";
        }
        if (minutes < 60L) {
            return minutes + "分前";
        }
        long hours = TimeUnit.MILLISECONDS.toHours(ageMs);
        if (hours < 48L) {
            return hours + "時間前";
        }
        long days = TimeUnit.MILLISECONDS.toDays(ageMs);
        return days + "日前";
    }

    static String worldDisplayName(org.bukkit.World world) {
        return switch (world.getEnvironment()) {
            case NORMAL -> "Overworld";
            case NETHER -> "Nether";
            case THE_END -> "The End";
            default -> world.getName();
        };
    }

    static Component emptyHistory() {
        return Component.text("記録された死亡地点がありません", NamedTextColor.RED);
    }

    static Component tip() {
        return Component.text("ヒント: /deathkeep で死亡時アイテムの買い戻しもできます", NamedTextColor.DARK_GRAY)
                .decoration(TextDecoration.ITALIC, true);
    }
}
