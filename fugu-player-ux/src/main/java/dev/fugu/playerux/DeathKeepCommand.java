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

    enum OpenDecision {
        NO_ESCROW,
        OPEN_NORMAL,
        OPEN_READ_ONLY
    }

    /**
     * B-271 UX04: while the escrow ledger is blocked, an existing escrow may still be displayed
     * read-only (explicitly marked as inoperable); it is never opened as fully operable.
     */
    static OpenDecision decideOpen(boolean hasEscrow, boolean writeBlocked) {
        if (!hasEscrow) {
            return OpenDecision.NO_ESCROW;
        }
        return writeBlocked ? OpenDecision.OPEN_READ_ONLY : OpenDecision.OPEN_NORMAL;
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
        boolean writeBlocked = store != null && store.isWriteBlocked();
        switch (decideOpen(escrow.isPresent(), writeBlocked)) {
            case NO_ESCROW -> {
                player.sendMessage(Component.text("未処理の死亡 escrow がありません", NamedTextColor.RED));
                return true;
            }
            case OPEN_READ_ONLY -> {
                String blockedMessage = DeathKeepService.blockedMessageFor(store);
                player.sendMessage(Component.text(
                        blockedMessage + "（表示のみ可能です）", NamedTextColor.RED));
                gui.open(player, escrow.get(), true, blockedMessage);
                return true;
            }
            case OPEN_NORMAL -> gui.open(player, escrow.get(), false);
        }
        return true;
    }
}
