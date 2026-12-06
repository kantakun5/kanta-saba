package dev.fugu.paper.companion;

import dev.fugu.paper.menu.HudGui;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** /hud money toggle | /hud performance toggle (D-044). */
public final class HudCommand implements CommandExecutor {
    private final CompanionHudPublisher publisher;
    private final HudGui gui;

    public HudCommand(CompanionHudPublisher publisher, HudGui gui) {
        this.publisher = publisher;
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
        if (!player.hasPermission("fugu.hud.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.hud.use)", NamedTextColor.RED));
            return true;
        }
        if (args.length == 0) {
            gui.open(player);
            return true;
        }
        if ("layout".equalsIgnoreCase(args[0]) || "editor".equalsIgnoreCase(args[0])) {
            if (publisher.hasCompanionHud(player)) {
                publisher.sendHudToggle(player, "hud_layout_open");
            } else {
                player.sendMessage(
                        Component.text(
                                "HUD配置・再生バーデザイン編集は専用クライアント導入時に利用できます",
                                NamedTextColor.YELLOW));
            }
            return true;
        }
        if (args.length < 2 || !"toggle".equalsIgnoreCase(args[1])) {
            player.sendMessage(
                    Component.text(
                            "/hud money toggle | /hud stats toggle | /hud performance toggle | /hud layout | /hud editor",
                            NamedTextColor.GRAY));
            return true;
        }
        if ("money".equalsIgnoreCase(args[0])) {
            publisher.sendHudToggle(player, "hud_money_toggle");
            player.sendMessage(Component.text("所持金表示を切り替えました", NamedTextColor.GREEN));
            return true;
        }
        if ("stats".equalsIgnoreCase(args[0])) {
            publisher.sendHudToggle(player, "hud_stats_toggle");
            player.sendMessage(Component.text("ATK/DEF/REG 表示を切り替えました", NamedTextColor.GREEN));
            return true;
        }
        if ("performance".equalsIgnoreCase(args[0])) {
            if (!player.isOp()) {
                player.sendMessage(Component.text("TPS/MSPT表示はOPのみ", NamedTextColor.RED));
                return true;
            }
            publisher.sendHudToggle(player, "hud_perf_toggle");
            player.sendMessage(Component.text("TPS/MSPT表示を切り替えました（Companion）", NamedTextColor.GREEN));
            return true;
        }
        player.sendMessage(
                Component.text(
                        "/hud money toggle | /hud stats toggle | /hud performance toggle | /hud layout | /hud editor",
                        NamedTextColor.GRAY));
        return true;
    }
}
