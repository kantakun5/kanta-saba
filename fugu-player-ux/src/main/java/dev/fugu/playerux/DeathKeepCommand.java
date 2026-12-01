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
    private final DeathKeepService service;

    public DeathKeepCommand(DeathEscrowStore store, DeathKeepGui gui) {
        this(store, gui, null);
    }

    public DeathKeepCommand(DeathEscrowStore store, DeathKeepGui gui, DeathKeepService service) {
        this.store = store;
        this.gui = gui;
        this.service = service;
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
        if (service != null && !store.paidFor(player.getUniqueId()).isEmpty()) {
            service.resumePendingDeliveries(player);
        }
        var escrow = store.openFor(player.getUniqueId());
        if (escrow.isEmpty()) {
            if (!store.paidFor(player.getUniqueId()).isEmpty()) {
                player.sendMessage(
                        Component.text(
                                "決済済みアイテムの受け取りが保留中です（インベントリに空きを作って再試行してください）",
                                NamedTextColor.YELLOW));
                return true;
            }
            player.sendMessage(Component.text("未処理の死亡 escrow がありません", NamedTextColor.RED));
            return true;
        }
        gui.open(player, escrow.get());
        return true;
    }
}
