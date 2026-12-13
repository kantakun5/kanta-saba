package dev.fugu.paper.companion;

import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.paper.menu.CoordsGui;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /coords [public] | /coords visibility <mode> (I-020). */
public final class CoordsCommand implements CommandExecutor, TabCompleter {
    static final List<String> VISIBILITY_MODES = List.of("public", "approximate", "party", "hidden");
    static final String VISIBILITY_HELP = "モード: public / approximate / party / hidden";

    private final CoordinateShareBridge bridge;
    private final CoordsGui gui;

    static List<String> visibilityCompletions(String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return VISIBILITY_MODES.stream().filter(m -> m.startsWith(p)).toList();
    }

    public CoordsCommand(CoordinateShareBridge bridge, CoordsGui gui) {
        this.bridge = bridge;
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
        if (args.length >= 1 && ("gui".equalsIgnoreCase(args[0]) || "menu".equalsIgnoreCase(args[0]))) {
            gui.open(player);
            return true;
        }
        if (args.length >= 1 && "visibility".equalsIgnoreCase(args[0])) {
            if (args.length < 2) {
                gui.open(player);
                return true;
            }
            CoordinateShareService.parseVisibility(args[1])
                    .ifPresentOrElse(
                            v -> bridge.setVisibility(player, v),
                            () -> player.sendMessage(Component.text(
                                    VISIBILITY_HELP,
                                    NamedTextColor.RED)));
            return true;
        }
        if (args.length >= 1 && !"public".equalsIgnoreCase(args[0])) {
            player.sendMessage(Component.text(
                    "/coords — 座標をチャット共有 | /coords visibility <mode>", NamedTextColor.GRAY));
            return true;
        }
        bridge.shareFromCommand(player);
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>();
            if ("gui".startsWith(args[0].toLowerCase(Locale.ROOT))) {
                out.add("gui");
            }
            if ("visibility".startsWith(args[0].toLowerCase(Locale.ROOT))) {
                out.add("visibility");
            }
            if ("public".startsWith(args[0].toLowerCase(Locale.ROOT))) {
                out.add("public");
            }
            return out;
        }
        if (args.length == 2 && "visibility".equalsIgnoreCase(args[0])) {
            return visibilityCompletions(args[1]);
        }
        return List.of();
    }
}
