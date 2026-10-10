package dev.fugu.playerux;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** /deathkeep — open escrow GUI (I-023). */
public final class DeathKeepCommand implements CommandExecutor {
    private final DeathEscrowStore store;
    private final DeathKeepGui gui;

    public DeathKeepCommand(DeathEscrowStore store, DeathKeepGui gui) {
        this.store = store;
        this.gui = gui;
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
        if (!player.hasPermission("fugu.deathkeep.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.deathkeep.use)", NamedTextColor.RED));
            return true;
        }
        var escrow = store.openFor(player.getUniqueId());
        if (escrow.isEmpty()) {
            player.sendMessage(Component.text("未処理の死亡 escrow がありません", NamedTextColor.RED));
            return true;
        }
        gui.open(player, escrow.get());
        return true;
    }
}
