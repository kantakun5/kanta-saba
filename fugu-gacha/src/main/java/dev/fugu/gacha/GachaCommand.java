package dev.fugu.gacha;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class GachaCommand implements CommandExecutor, TabCompleter {
    private final GachaPullService pullService;
    private final GachaResourcePackService resourcePackService;
    private final GachaMenuGui menuGui;
    private final GachaCompanionBridge gachaBridge;

    public GachaCommand(
            GachaPullService pullService,
            GachaResourcePackService resourcePackService,
            GachaMenuGui menuGui) {
        this(pullService, resourcePackService, menuGui, null);
    }

    public GachaCommand(
            GachaPullService pullService,
            GachaResourcePackService resourcePackService,
            GachaMenuGui menuGui,
            GachaCompanionBridge gachaBridge) {
        this.pullService = pullService;
        this.resourcePackService = resourcePackService;
        this.menuGui = menuGui;
        this.gachaBridge = gachaBridge;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                if (gachaBridge != null && gachaBridge.isCompanionListening(player)) {
                    gachaBridge.open(player);
                } else {
                    menuGui.open(player);
                }
            } else {
                sender.sendMessage(
                        "/gacha pull|open10|classic|odds|buy|claim|resume|ticket|pity|gokujo|resourcepack");
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "classic" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                if (gachaBridge != null) {
                    gachaBridge.close(player);
                }
                menuGui.open(player);
                yield true;
            }
            case "open10", "multi" -> open10(sender, args);
            case "pull" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.pullCommon(player);
                yield true;
            }
            case "odds" -> {
                for (String line : pullService.oddsLines()) {
                    sender.sendMessage(line);
                }
                yield true;
            }
            case "dumpitems" -> {
                if (!sender.hasPermission("fugu.gacha.admin")) {
                    sender.sendMessage("§cpermission denied");
                    yield true;
                }
                JavaPlugin plugin = (JavaPlugin) Bukkit.getPluginManager().getPlugin("FuguGacha");
                if (plugin == null) {
                    sender.sendMessage("§cFuguGacha plugin not found");
                    yield true;
                }
                Path out = plugin.getDataFolder().toPath().resolve("item-pool.txt");
                try {
                    Files.write(out, pullService.itemIds(), StandardCharsets.UTF_8);
                    sender.sendMessage("§a wrote " + out + " (" + pullService.itemIds().size() + ")");
                } catch (IOException ex) {
                    sender.sendMessage("§c write failed: " + ex.getClass().getSimpleName());
                }
                yield true;
            }
            case "buy" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                int amount = 1;
                if (args.length >= 2) {
                    try {
                        amount = Integer.parseInt(args[1]);
                    } catch (NumberFormatException ex) {
                        player.sendMessage("/gacha buy [1-5]");
                        yield true;
                    }
                }
                pullService.buyCommonTicket(player, amount);
                yield true;
            }
            case "claim" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.claimPending(player);
                yield true;
            }
            case "resume" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.resume(player);
                yield true;
            }
            case "pity" -> pity(sender, args);
            case "ticket" -> ticket(sender, args);
            case "gokujo", "極上" -> gokujo(sender, args);
            case "resourcepack", "pack" -> resourcePack(sender, args);
            default -> {
                sender.sendMessage(
                        "/gacha pull|open10|classic|odds|buy|claim|resume|ticket|pity|gokujo|resourcepack");
                yield true;
            }
        };
    }

    private boolean open10(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        GachaTicketItems.Rarity target;
        if (args.length >= 2) {
            Optional<GachaTicketItems.Rarity> parsed = GachaPullService.parseRarity(args[1]);
            if (parsed.isEmpty()) {
                player.sendMessage("§c不明なチケットレア: " + args[1]);
                return true;
            }
            target = parsed.get();
            if (target == GachaTicketItems.Rarity.GOKUJO) {
                player.sendMessage("§c極上チケットはまとめて開封できません（1枚ずつ開封してください）");
                return true;
            }
        } else {
            Optional<GachaTicketItems.Rarity> best = pullService.pickBestAutoOpenRarity(player);
            if (best.isEmpty()) {
                player.sendMessage("§eまとめて開封できるチケットを持っていません（極上チケットは1枚ずつ右クリックで開封）");
                return true;
            }
            target = best.get();
        }
        pullService.openTicketBatch(player, target, GachaPullService.MAX_MULTI_OPEN, null);
        return true;
    }

    private boolean gokujo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("/gacha gokujo list|fulfill <claimId> [メモ]");
            return true;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        if ("list".equals(sub) || "ls".equals(sub)) {
            if (!sender.hasPermission("fugu.gacha.admin") && !sender.isOp()) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            boolean all = args.length >= 3 && "all".equalsIgnoreCase(args[2]);
            for (String line : pullService.gokujoListLines(!all)) {
                sender.sendMessage(line);
            }
            return true;
        }
        if ("fulfill".equals(sub) || "done".equals(sub)) {
            if (!sender.hasPermission("fugu.gacha.admin") && !sender.isOp()) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage("/gacha gokujo fulfill <claimId> [メモ]");
                return true;
            }
            String claimId = args[2];
            String note = args.length >= 4 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)) : "";
            if (!pullService.gokujoWins().get(claimId).isPresent()) {
                sender.sendMessage("不明な claimId: " + claimId);
                return true;
            }
            if (pullService.gokujoWins().get(claimId).get().fulfilled()) {
                sender.sendMessage("すでに発送済: " + claimId);
                return true;
            }
            if (!pullService.fulfillGokujo(claimId, sender.getName(), note)) {
                sender.sendMessage("§c発送記録に失敗しました（保存エラー）: " + claimId);
                return true;
            }
            sender.sendMessage("§a極上 claim §f" + claimId + " §aを発送済にしました");
            return true;
        }
        if ("odds".equals(sub)) {
            for (String line : pullService.gokujoPrizes().oddsLines()) {
                sender.sendMessage(line);
            }
            return true;
        }
        sender.sendMessage("/gacha gokujo list|fulfill <claimId> [メモ]|odds");
        return true;
    }

    private boolean resourcePack(CommandSender sender, String[] args) {
        if (args.length >= 2 && "resend".equalsIgnoreCase(args[1])) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§cプレイヤーのみ実行できます");
                return true;
            }
            resourcePackService.sendTo(player);
            player.sendMessage("§aガチャリソースパックを再送しました");
            return true;
        }
        if (args.length >= 2 && "reload".equalsIgnoreCase(args[1])) {
            if (!sender.hasPermission("fugu.gacha.admin")) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            resourcePackService.stop();
            resourcePackService.start();
            sender.sendMessage(
                    resourcePackService.enabled()
                            ? "§aリソースパック再読込: " + resourcePackService.downloadUrl()
                            : "§cリソースパック無効（zip または port を確認）");
            return true;
        }
        if (resourcePackService.enabled()) {
            sender.sendMessage("§eガチャリソースパック§r: " + resourcePackService.downloadUrl());
            sender.sendMessage("§7SHA1: " + resourcePackService.sha1Hex());
            sender.sendMessage("§7/gacha resourcepack resend — 自分へ再送");
        } else {
            sender.sendMessage("§cガチャリソースパックは無効（config / zip / port を確認）");
        }
        return true;
    }

    private boolean pity(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        if (args.length >= 2 && "set".equalsIgnoreCase(args[1])) {
            if (!sender.hasPermission("fugu.gacha.admin")) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            if (args.length < 4) {
                sender.sendMessage("/gacha pity set <レア> <回数>");
                return true;
            }
            Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(args[2]);
            if (rarity.isEmpty()) {
                sender.sendMessage("不明なレア: " + args[2]);
                return true;
            }
            int count;
            try {
                count = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                sender.sendMessage("回数は整数");
                return true;
            }
            pullService.pity().set(player.getUniqueId(), rarity.get(), count);
            sender.sendMessage(
                    "天井 "
                            + GachaJaNames.ticketRarity(rarity.get())
                            + "="
                            + pullService.pity().get(player.getUniqueId(), rarity.get())
                            + " / "
                            + pullService.pity().threshold());
            return true;
        }
        sender.sendMessage(
                "§e天井カウンター§r 上限=" + pullService.pity().threshold() + "（レア別・非共有）");
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                continue;
            }
            int n = pullService.pity().get(player.getUniqueId(), rarity);
            sender.sendMessage(
                    "  " + GachaJaNames.ticketRarity(rarity) + ": " + n + "/" + pullService.pity().threshold());
        }
        return true;
    }

    private boolean ticket(CommandSender sender, String[] args) {
        if (args.length < 2 || !"give".equalsIgnoreCase(args[1])) {
            sender.sendMessage("/gacha ticket give <レア> [枚数] [プレイヤー]");
            return true;
        }
        if (!sender.hasPermission("fugu.gacha.admin")) {
            sender.sendMessage("権限がありません (fugu.gacha.admin)");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("/gacha ticket give <レア> [枚数] [プレイヤー]");
            return true;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(args[2]);
        if (rarity.isEmpty()) {
            sender.sendMessage("不明なレア: " + args[2]);
            return true;
        }
        int amount = 1;
        String targetName = null;
        if (args.length >= 4) {
            try {
                amount = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                targetName = args[3];
            }
        }
        if (args.length >= 5) {
            targetName = args[4];
        }
        if (amount < 1 || amount > 64) {
            sender.sendMessage("枚数は 1..64");
            return true;
        }
        Player target;
        if (targetName == null) {
            if (!(sender instanceof Player self)) {
                sender.sendMessage("コンソールはプレイヤー指定が必要");
                return true;
            }
            target = self;
        } else {
            target = Bukkit.getPlayerExact(targetName);
            if (target == null) {
                sender.sendMessage("オンラインでない: " + targetName);
                return true;
            }
        }
        pullService.deliverTicket(target, rarity.get(), amount);
        sender.sendMessage(
                "§a"
                        + GachaJaNames.ticketRarity(rarity.get())
                        + "§r×"
                        + amount
                        + " を "
                        + target.getName()
                        + " に付与");
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            return filter(
                    List.of(
                            "pull",
                            "open10",
                            "classic",
                            "odds",
                            "buy",
                            "claim",
                            "resume",
                            "ticket",
                            "pity",
                            "gokujo",
                            "resourcepack"),
                    args[0]);
        }
        if (args.length == 2
                && ("open10".equalsIgnoreCase(args[0]) || "multi".equalsIgnoreCase(args[0]))) {
            return filter(
                    GachaPullService.RARITY_LADDER.stream()
                            .filter(r -> r != GachaTicketItems.Rarity.GOKUJO)
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[1]);
        }
        if (args.length == 2 && "gokujo".equalsIgnoreCase(args[0])) {
            return filter(List.of("list", "fulfill", "odds"), args[1]);
        }
        if (args.length == 3 && "gokujo".equalsIgnoreCase(args[0]) && "list".equalsIgnoreCase(args[1])) {
            return filter(List.of("all"), args[2]);
        }
        if (args.length == 2 && ("resourcepack".equalsIgnoreCase(args[0]) || "pack".equalsIgnoreCase(args[0]))) {
            return filter(List.of("resend", "reload"), args[1]);
        }
        if (args.length == 2 && "ticket".equalsIgnoreCase(args[0])) {
            return filter(List.of("give"), args[1]);
        }
        if (args.length == 2 && "pity".equalsIgnoreCase(args[0])) {
            return filter(List.of("set"), args[1]);
        }
        if (args.length == 3 && "ticket".equalsIgnoreCase(args[0]) && "give".equalsIgnoreCase(args[1])) {
            return filter(
                    Arrays.stream(GachaTicketItems.Rarity.values())
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[2]);
        }
        if (args.length == 3 && "pity".equalsIgnoreCase(args[0]) && "set".equalsIgnoreCase(args[1])) {
            return filter(
                    Arrays.stream(GachaTicketItems.Rarity.values())
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[2]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(p)).toList();
    }
}
