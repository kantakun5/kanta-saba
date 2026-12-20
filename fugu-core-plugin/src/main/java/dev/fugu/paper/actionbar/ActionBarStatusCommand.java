package dev.fugu.paper.actionbar;

import dev.fugu.api.actionbar.ActionBarStatus;
import java.util.function.Function;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Handler for {@code /fugu actionbar status [player]} (B-272).
 *
 * <p>Requires {@code fugu.actionbar.status} (default OP). The output reports only
 * server-accepted arbitration state — owner, display lease ID and remaining lease time, or the
 * absence/unavailability of that state — and never claims anything about the client's screen.
 * Lookups are injected so the handler can be unit-tested without a running server; production
 * passes {@code ActionBarOutbox::status} and the plugin's online-player resolver.
 */
public final class ActionBarStatusCommand {
    public static final String PERMISSION = "fugu.actionbar.status";
    public static final String USAGE = "使い方: /fugu actionbar status [player]";

    private ActionBarStatusCommand() {}

    public static boolean handle(
            CommandSender sender,
            String[] args,
            Function<Player, ActionBarStatus> statusLookup,
            Function<String, Player> onlinePlayerLookup) {
        if (sender == null) {
            return true;
        }
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage("権限がありません（" + PERMISSION + " が必要）");
            return true;
        }
        if (args == null
                || args.length < 2
                || !"status".equalsIgnoreCase(args[1])
                || args.length > 3) {
            sender.sendMessage(USAGE);
            return true;
        }
        Player target;
        if (args.length == 3) {
            target = onlinePlayerLookup.apply(args[2]);
            if (target == null) {
                sender.sendMessage("対象プレイヤーがオンラインでない: " + args[2]);
                return true;
            }
        } else if (sender instanceof Player player) {
            target = player;
        } else {
            // Console senders must name the target player.
            sender.sendMessage(USAGE);
            return true;
        }
        ActionBarStatus status;
        try {
            status = statusLookup.apply(target);
        } catch (RuntimeException ex) {
            status = ActionBarStatus.unavailable();
        }
        if (status == null || status.state() == ActionBarStatus.State.UNAVAILABLE) {
            sender.sendMessage("[ActionBar] 仲裁状態を確認できません");
        } else if (status.state() == ActionBarStatus.State.ACTIVE) {
            sender.sendMessage(
                    "[ActionBar] 仲裁所有者: "
                            + status.owner()
                            + " / リース: "
                            + status.leaseId()
                            + " / 残り "
                            + status.remainingMs()
                            + "ms（有効）");
        } else {
            sender.sendMessage("[ActionBar] 仲裁上の所有なし");
        }
        return true;
    }
}
