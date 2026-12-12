package dev.fugu.lounge.cointoss;

import dev.fugu.lounge.LoungeTexts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Command handler and tab completer for {@code /cointoss} (aliases: {@code /ct}, {@code /toss}, {@code /coinflip}).
 *
 * <ul>
 *   <li>{@code /cointoss} — detects the player standing in front (within 8m) and opens the quick duel setup GUI.</li>
 *   <li>{@code /cointoss <player>} — opens the quick duel setup GUI targeting {@code <player>}.</li>
 *   <li>{@code /cointoss <player> <stake> [表|裏] [1|3]} — immediately sends a challenge without GUI.</li>
 *   <li>{@code /cointoss accept [player]} / {@code decline [player]} / {@code cancel}</li>
 *   <li>{@code /cointoss solo [表|裏]} — free single-player 3D coin flip.</li>
 * </ul>
 */
public final class CoinTossCommand implements CommandExecutor, TabCompleter {
    private final CoinTossManager manager;

    public CoinTossCommand(CoinTossManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return execute(sender, args);
    }

    public boolean execute(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            LoungeTexts.sendWarn(sender, "このコマンドはプレイヤーのみ実行できます。");
            return true;
        }
        if (!player.hasPermission("fugu.lounge.use")) {
            LoungeTexts.sendError(player, "権限がありません。");
            return true;
        }

        if (args == null || args.length == 0) {
            Optional<Player> front = CoinTossTargetFinder.findPlayerInFront(
                    player, CoinTossManager.FRONT_TARGET_MAX_DISTANCE);
            if (front.isEmpty()) {
                sendUsage(player);
                return true;
            }
            manager.openSetupGui(player, front.get());
            return true;
        }

        String sub = args[0].trim().toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help", "?" -> {
                sendUsage(player);
                return true;
            }
            case "accept", "yes", "ok" -> {
                String from = args.length >= 2 ? args[1] : null;
                manager.acceptChallenge(player, from);
                return true;
            }
            case "decline", "deny", "no" -> {
                String from = args.length >= 2 ? args[1] : null;
                manager.declineChallenge(player, from);
                return true;
            }
            case "cancel" -> {
                manager.cancelOutgoingChallenge(player);
                return true;
            }
            case "solo", "flip", "practice" -> {
                CoinSide side = args.length >= 2
                        ? CoinSide.parse(args[1]).orElse(CoinSide.HEADS)
                        : CoinSide.HEADS;
                manager.startSoloToss(player, side);
                return true;
            }
            default -> {
                // Treat args[0] as target player name
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target == null) {
                    target = Bukkit.getPlayer(args[0]);
                }
                if (target == null || !target.isOnline()) {
                    LoungeTexts.sendWarn(player, "プレイヤー「" + args[0] + "」が見つかりません。");
                    return true;
                }
                if (args.length == 1) {
                    manager.openSetupGui(player, target);
                    return true;
                }
                long stakeCoins;
                try {
                    stakeCoins = Long.parseLong(args[1].trim());
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendWarn(player, "賭け金は数値で指定してください (例: /cointoss " + target.getName() + " 1000 表 1)。");
                    return true;
                }
                CoinSide side = CoinSide.HEADS;
                if (args.length >= 3) {
                    Optional<CoinSide> parsedSide = CoinSide.parse(args[2]);
                    if (parsedSide.isEmpty()) {
                        LoungeTexts.sendWarn(player, "面の指定は「表 / 裏」(または heads / tails) を指定してください。");
                        return true;
                    }
                    side = parsedSide.get();
                }
                CoinTossFormat format = CoinTossFormat.BO1;
                if (args.length >= 4) {
                    Optional<CoinTossFormat> parsedFormat = CoinTossFormat.parse(args[3]);
                    if (parsedFormat.isEmpty()) {
                        LoungeTexts.sendWarn(player, "勝負形式は「1 (1本勝負)」または「3 (2勝先取 BO3)」を指定してください。");
                        return true;
                    }
                    format = parsedFormat.get();
                }
                manager.sendChallenge(player, target, stakeCoins, side, format);
                return true;
            }
        }
    }

    private void sendUsage(Player player) {
        LoungeTexts.sendInfo(player, "=== コイントス対戦 (/cointoss, /ct) ===");
        LoungeTexts.sendInfo(player, "/cointoss — 目の前のプレイヤーへ設定GUIで即挑戦");
        LoungeTexts.sendInfo(player, "/cointoss <相手> — 指定相手へ設定GUIで挑戦");
        LoungeTexts.sendInfo(player, "/cointoss <相手> <賭け金 0〜50000> [表|裏] [1|3] — 即座に挑戦状を送信");
        LoungeTexts.sendInfo(player, "/cointoss accept / decline / cancel — 挑戦の受諾・辞退・取消");
        LoungeTexts.sendInfo(player, "/cointoss solo [表|裏] — 1人で無料試し投げ (3D演出)");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender, args);
    }

    public List<String> complete(CommandSender sender, String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String sub : List.of("accept", "decline", "cancel", "solo", "help")) {
                if (sub.startsWith(prefix)) {
                    out.add(sub);
                }
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (sender instanceof Player sp && sp.getUniqueId().equals(p.getUniqueId())) {
                    continue;
                }
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getName());
                }
            }
            return out;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            if (sub.equals("accept") || sub.equals("decline")) {
                if (sender instanceof Player p) {
                    return manager.getIncomingInvites(p.getUniqueId()).stream()
                            .map(CoinTossManager.PendingInvite::challengerName)
                            .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                            .toList();
                }
                return List.of();
            }
            if (sub.equals("solo")) {
                return List.of("表", "裏", "heads", "tails").stream()
                        .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            return CoinTossManager.STAKE_PRESETS_COINS.stream()
                    .map(String::valueOf)
                    .filter(s -> s.startsWith(prefix))
                    .toList();
        }
        if (args.length == 3 && !sub.equals("accept") && !sub.equals("decline") && !sub.equals("cancel") && !sub.equals("solo")) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return List.of("表", "裏", "heads", "tails").stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length == 4 && !sub.equals("accept") && !sub.equals("decline") && !sub.equals("cancel") && !sub.equals("solo")) {
            String prefix = args[3].toLowerCase(Locale.ROOT);
            return List.of("1", "3", "bo1", "bo3").stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }
}
