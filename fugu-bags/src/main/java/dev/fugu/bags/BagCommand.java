package dev.fugu.bags;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public final class BagCommand implements CommandExecutor, TabCompleter {
    private final BagService bags;

    public BagCommand(BagService bags) {
        this.bags = bags;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("プレイヤーだけが開けます");
                return true;
            }
            if (!player.hasPermission("fugu.bag.use")) {
                player.sendMessage("§c権限がありません");
                return true;
            }
            if (BagWriteGuard.refuseIfBlocked(bags.store(), () -> player.sendMessage(BagWriteGuard.messageFor(bags.store())))) {
                return true;
            }
            bags.openHeld(player);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("give".equals(sub)) {
            return give(sender, args);
        }
        if ("audit".equals(sub)) {
            return audit(sender, args);
        }
        sender.sendMessage("§e/bag  §7持っているバッグを開く");
        sender.sendMessage("§e/bag give <player> <rarity>  §7OP配布");
        return true;
    }

    private boolean give(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.bag.give")) {
            sender.sendMessage("§c権限がありません");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§e/bag give <player> <common|uncommon|rare|epic|legendary>");
            return true;
        }
        // B-271/LB01: refuse before creating/registering any bag item or sending success text.
        // B-271 Dot改訂 §8.2: grantBag registers the instance, creates the physical shell, and
        // delivers it into the target inventory inside one journaled operation; it returns the
        // shell only after CONFIRMED (registration + inventory receipt + bags.yml save/read-back
        // reconciled under the same op). A null result (blocked/held/unknown/overflow) shows the
        // matching refusal and never the success messages; no ground-drop fallback is confirmed.
        if (BagWriteGuard.refuseIfBlocked(bags.store(), () -> sender.sendMessage(BagWriteGuard.messageFor(bags.store())))) {
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("§cプレイヤーが見つかりません");
            return true;
        }
        BagRarity rarity = BagRarity.parse(args[2]).orElse(null);
        if (rarity == null) {
            sender.sendMessage("§cレアリティが不正です");
            return true;
        }
        ItemStack bag = bags.grantBag(target, rarity);
        if (bag == null) {
            sender.sendMessage(BagWriteGuard.messageFor(bags.store()));
            return true;
        }
        sender.sendMessage("§a" + target.getName() + " に " + rarity.jaName() + " バッグを渡しました");
        target.sendMessage("§a" + rarity.jaName() + " バックパックを受け取りました — 右クリックで開く");
        return true;
    }

    private boolean audit(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.bag.audit")) {
            sender.sendMessage("§c権限がありません");
            return true;
        }
        UUID id;
        try {
            id = UUID.fromString(args.length >= 2 ? args[1] : "");
        } catch (IllegalArgumentException ex) {
            sender.sendMessage("§e/bag audit <instance-uuid>");
            return true;
        }
        BagInstance instance = bags.store().get(id);
        if (instance == null) {
            sender.sendMessage("§cその instance はありません");
            return true;
        }
        sender.sendMessage("§6bag " + instance.id());
        sender.sendMessage("§7rarity=" + instance.rarity().name()
                + " slots=" + instance.usedSlots() + "/" + instance.slotCount()
                + " gen=" + instance.generation()
                + " rev=" + instance.revision()
                + " lock=" + instance.lock()
                + " empty=" + instance.isEmpty());
        // Read-only audit stays available while blocked, but must not suggest saving is possible.
        // B-271 §8.2: distinguish held (unknown outcome) from load-blocked/journal-degraded.
        if (bags.store().isWriteHeld() && !bags.store().isLoadBlocked() && !bags.store().isOpsDegraded()) {
            sender.sendMessage("§c書込保留中（結果不明の操作あり）");
        } else if (BagWriteGuard.isBlocked(bags.store())) {
            sender.sendMessage("§c書込遮断中（bags.yml 読込不完全）");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(List.of("give", "audit"), args[0]);
        }
        if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        if (args.length == 3 && "give".equalsIgnoreCase(args[0])) {
            return filter(
                    Arrays.stream(BagRarity.values()).map(r -> r.name().toLowerCase(Locale.ROOT)).toList(),
                    args[2]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(p)).toList();
    }
}
