package dev.fugu.lounge.chinchiro;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Command handler for {@code /chinchiro} (aliases {@code /chin}, {@code /ccr}, plus {@code /lounge chinchiro}).
 */
public final class ChinchiroCommand implements CommandExecutor, TabCompleter {
    private static final Component PREFIX = Component.text("[Lounge] ", NamedTextColor.GOLD, TextDecoration.BOLD);

    private final ChinchiroManager manager;

    public ChinchiroCommand(ChinchiroManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PREFIX.append(Component.text("このコマンドはプレイヤー専用です。", NamedTextColor.RED)));
            return true;
        }
        handle(player, args);
        return true;
    }

    public void handle(Player player, String[] args) {
        if (args == null || args.length == 0) {
            manager.openQuickSetupAuto(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help", "?" -> sendHelp(player);
            case "solo", "practice" -> manager.startSoloRoll(player);
            case "accept", "ok", "yes" -> manager.acceptChallenge(player, args.length >= 2 ? args[1] : null);
            case "decline", "deny", "no" -> manager.declineChallenge(player, args.length >= 2 ? args[1] : null);
            case "cancel" -> manager.cancelChallenge(player);
            default -> handleChallengeArgs(player, args);
        }
    }

    private void handleChallengeArgs(Player player, String[] args) {
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            player.sendMessage(PREFIX.append(Component.text("プレイヤー「" + args[0] + "」が見つかりません。", NamedTextColor.RED)));
            return;
        }
        if (args.length == 1) {
            manager.openQuickSetupForTarget(player, target);
            return;
        }
        long stake;
        try {
            stake = Long.parseLong(args[1].replace(",", ""));
        } catch (NumberFormatException ex) {
            player.sendMessage(PREFIX.append(Component.text("掛け金は 0 〜 50,000 の整数で指定してください。", NamedTextColor.RED)));
            return;
        }
        manager.sendChallenge(player, target, stake);
    }

    private void sendHelp(Player player) {
        player.sendMessage(PREFIX.append(Component.text("3Dチンチロリン対戦 コマンド一覧", NamedTextColor.GOLD, TextDecoration.BOLD)));
        player.sendMessage(Component.text("  /chinchiro", NamedTextColor.YELLOW)
                .append(Component.text(" - 目の前の相手(8m以内)に対戦設定GUIを開く", NamedTextColor.WHITE)));
        player.sendMessage(Component.text("  /chinchiro <相手> [掛け金]", NamedTextColor.YELLOW)
                .append(Component.text(" - 指定相手へ設定GUIまたは即挑戦 (0〜50,000)", NamedTextColor.WHITE)));
        player.sendMessage(Component.text("  /chinchiro accept / decline / cancel", NamedTextColor.YELLOW)
                .append(Component.text(" - 挑戦状の承諾・辞退・取消", NamedTextColor.WHITE)));
        player.sendMessage(Component.text("  /chinchiro solo", NamedTextColor.YELLOW)
                .append(Component.text(" - 1人用の無料3Dチンチロ練習", NamedTextColor.WHITE)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender, args);
    }

    public List<String> complete(CommandSender sender, String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("solo", "accept", "decline", "cancel", "help")) {
                if (s.startsWith(last)) {
                    out.add(s);
                }
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (sender instanceof Player sp && sp.getUniqueId().equals(p.getUniqueId())) {
                    continue;
                }
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(last)) {
                    out.add(p.getName());
                }
            }
            return out;
        }
        if (args.length == 2) {
            String first = args[0].toLowerCase(Locale.ROOT);
            if (first.equals("accept") || first.equals("decline")) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.getName().toLowerCase(Locale.ROOT).startsWith(last)) {
                        out.add(p.getName());
                    }
                }
                return out;
            }
            if (!first.equals("solo") && !first.equals("cancel") && !first.equals("help")) {
                for (long preset : ChinchiroManager.STAKE_PRESETS) {
                    String s = Long.toString(preset);
                    if (s.startsWith(last)) {
                        out.add(s);
                    }
                }
            }
        }
        return out;
    }
}
