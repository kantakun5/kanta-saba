package dev.fugu.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /menu}: Companion clients get {@code OPEN_MENU}; vanilla clients get the chest GUI.
 *
 * <p>{@code /menu chest} (alias {@code vanilla}) always opens the chest fallback. {@code /menu
 * <categoryId>} opens that tab directly. The {@code fugu_raid} world is rejected fail-closed.
 */
public final class MenuCommand implements CommandExecutor, TabCompleter {
    private static final String USAGE = "使い方: /menu [chest|vanilla|<カテゴリID>]";

    private final HubGui gui;
    private final HubChannelHandler hub;

    public MenuCommand(HubGui gui, HubChannelHandler hub) {
        this.gui = gui;
        this.hub = hub;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーだけが /menu を開けます");
            return true;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            player.sendMessage("権限がありません (fugu.hub.use)");
            return true;
        }
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            player.sendMessage(Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
            return true;
        }
        if (args.length == 0) {
            open(player, HubCatalog.HOME);
            return true;
        }
        String argument = args[0].toLowerCase(Locale.ROOT);
        if ("chest".equals(argument) || "vanilla".equals(argument)) {
            gui.open(player, HubCatalog.HOME);
            return true;
        }
        if (HubCatalog.HOME.equals(argument)) {
            open(player, HubCatalog.HOME);
            return true;
        }
        if (HubCatalog.category(argument).isPresent()) {
            open(player, argument);
            return true;
        }
        player.sendMessage(Component.text(USAGE, NamedTextColor.RED));
        return true;
    }

    private void open(Player player, String tab) {
        if (hub.isHubClient(player.getUniqueId())) {
            hub.sendOpenMenu(player, tab);
        } else {
            gui.open(player, tab);
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length > 1 || !sender.hasPermission("fugu.hub.use")) {
            return List.of();
        }
        String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        List<String> suggestions = new ArrayList<>();
        for (String option : List.of("chest", "vanilla")) {
            if (option.startsWith(prefix)) {
                suggestions.add(option);
            }
        }
        for (HubCategory category : HubCatalog.categories()) {
            if (category.opOnly()
                    && (!(sender instanceof Player p) || !HubGui.hasVisibleOpEntries(p))) {
                continue;
            }
            if (category.id().startsWith(prefix)) {
                suggestions.add(category.id());
            }
        }
        return suggestions;
    }
}
