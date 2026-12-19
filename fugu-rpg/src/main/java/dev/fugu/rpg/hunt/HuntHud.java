package dev.fugu.rpg.hunt;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;

/** Center-bottom action bar (above hotbar). Flash wins over the status line for 2.5s. */
public final class HuntHud {
    private static final Map<UUID, Long> flashUntil = new ConcurrentHashMap<>();

    private HuntHud() {}

    public static void flash(Player player, String text) {
        if (player == null) {
            return;
        }
        flashUntil.put(player.getUniqueId(), System.currentTimeMillis() + 2_500L);
        ActionBarOutbox.show("FuguRpg", player,
                Component.text(text, NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
    }

    public static void status(Player player, int support, double damage, String hint) {
        if (player == null) {
            return;
        }
        Long until = flashUntil.get(player.getUniqueId());
        if (until != null && until > System.currentTimeMillis()) {
            return;
        }
        String line = "支援 " + support + "   ダメ " + (int) Math.floor(damage);
        if (hint != null && !hint.isBlank()) {
            line += "   " + hint;
        }
        ActionBarOutbox.show("FuguRpg", player, Component.text(line, NamedTextColor.YELLOW));
    }

    public static void clear(Player player) {
        if (player == null) {
            return;
        }
        flashUntil.remove(player.getUniqueId());
    }

    public static void clearAll() {
        flashUntil.clear();
    }
}
