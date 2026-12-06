package dev.fugu.playerux;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** /deathkeep [upgrade] — open escrow GUI or upgrade GUI (I-023, B-133). */
public final class DeathKeepCommand implements TabExecutor {
    private final DeathEscrowStore store;
    private final DeathKeepGui gui;
    private final DeathKeepService service;
    private final DeathKeepUpgradeGui upgradeGui;

    public DeathKeepCommand(DeathEscrowStore store, DeathKeepGui gui) {
        this(store, gui, null, null);
    }

    public DeathKeepCommand(DeathEscrowStore store, DeathKeepGui gui, DeathKeepService service) {
        this(store, gui, service, null);
    }

    public DeathKeepCommand(
            DeathEscrowStore store,
            DeathKeepGui gui,
            DeathKeepService service,
            DeathKeepUpgradeGui upgradeGui) {
        this.store = store;
        this.gui = gui;
        this.service = service;
        this.upgradeGui = upgradeGui;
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
        if (args.length >= 1 && "upgrade".equalsIgnoreCase(args[0])) {
            if (upgradeGui == null) {
                player.sendMessage(Component.text("デスキープ強化は現在利用できません", NamedTextColor.RED));
                return true;
            }
            upgradeGui.open(player, false);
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
            gui.openEmpty(player);
            return true;
        }
        gui.open(player, escrow.get());
        return true;
    }

    @Override
    public List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1 && "upgrade".startsWith(args[0].toLowerCase(java.util.Locale.ROOT))) {
            return List.of("upgrade");
        }
        return List.of();
    }
}
