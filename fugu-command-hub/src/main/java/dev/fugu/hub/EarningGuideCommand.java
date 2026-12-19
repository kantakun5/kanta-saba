package dev.fugu.hub;

import dev.fugu.hub.EarningGuideCatalog.Card;
import dev.fugu.hub.EarningGuideCatalog.Tab;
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

/** Opens the in-game earning guide GUI ({@code /kasegi}) or prints a concise text summary. */
public final class EarningGuideCommand implements CommandExecutor, TabCompleter {
    private final EarningGuideGui gui;

    public EarningGuideCommand(EarningGuideGui gui) {
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.guide.use")) {
            sender.sendMessage(Component.text("権限がありません (fugu.guide.use)", NamedTextColor.RED));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sendTextSummary(sender, args.length > 0 ? Tab.parse(args[0]) : Tab.WALK);
            return true;
        }
        HubSecurity.BoundaryDecision boundary =
                HubSecurity.decideBoundary(HubSecurity.worldNameOf(player));
        if (boundary != HubSecurity.BoundaryDecision.ALLOW) {
            player.closeInventory();
            player.sendMessage(
                    Component.text(
                            boundary == HubSecurity.BoundaryDecision.DENY_RAID
                                    ? HubSecurity.GUIDE_RAID_DENIED
                                    : HubSecurity.UNKNOWN_WORLD_DENIED,
                            NamedTextColor.RED));
            return true;
        }
        if (args.length > 0 && "text".equalsIgnoreCase(args[0])) {
            Tab tab = args.length > 1 ? Tab.parse(args[1]) : Tab.WALK;
            sendTextSummary(player, tab);
            return true;
        }
        Tab tab = args.length > 0 ? Tab.parse(args[0]) : Tab.WALK;
        gui.open(player, tab);
        return true;
    }

    private static void sendTextSummary(CommandSender sender, Tab tab) {
        sender.sendMessage(
                Component.text(
                        "=== サーバー総合ガイド（歩き方＆稼ぎ方）：" + tab.label() + " ===",
                        NamedTextColor.GOLD));
        sender.sendMessage(Component.text(tab.subtitle(), NamedTextColor.GRAY));
        for (Card card : EarningGuideCatalog.cardsFor(tab)) {
            String firstLine = card.lines().isEmpty() ? "" : card.lines().get(0);
            String cmdPart = card.command().isBlank() ? "" : " (" + "/" + card.command() + ")";
            sender.sendMessage(
                    Component.text("・" + card.title() + cmdPart + " — " + firstLine, NamedTextColor.AQUA));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            List<String> opts = new ArrayList<>();
            for (Tab t : Tab.values()) {
                opts.add(t.key());
            }
            opts.add("text");
            return opts.stream().filter(s -> s.startsWith(p)).toList();
        }
        if (args.length == 2 && "text".equalsIgnoreCase(args[0])) {
            String p = args[1].toLowerCase(Locale.ROOT);
            List<String> opts = new ArrayList<>();
            for (Tab t : Tab.values()) {
                opts.add(t.key());
            }
            return opts.stream().filter(s -> s.startsWith(p)).toList();
        }
        return List.of();
    }
}
