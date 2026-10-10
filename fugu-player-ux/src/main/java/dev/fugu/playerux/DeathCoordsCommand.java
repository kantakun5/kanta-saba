package dev.fugu.playerux;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** /deathcoords — show recent death locations (up to 5) with click-to-copy. */
public final class DeathCoordsCommand implements CommandExecutor {
    private final DeathLocationStore deaths;

    public DeathCoordsCommand(DeathLocationStore deaths) {
        this.deaths = deaths;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("プレイヤー専用コマンドです", NamedTextColor.RED));
            return true;
        }
        List<DeathLocationStore.Entry> recent = deaths.recent(player.getUniqueId());
        if (recent.isEmpty()) {
            player.sendMessage(DeathCoordMessages.emptyHistory());
            return true;
        }
        long now = System.currentTimeMillis();
        player.sendMessage(DeathCoordMessages.recentHeader(recent.size()));
        for (int i = 0; i < recent.size(); i++) {
            player.sendMessage(DeathCoordMessages.recentLine(i + 1, recent.get(i), now));
        }
        player.sendMessage(DeathCoordMessages.tip());
        return true;
    }
}
