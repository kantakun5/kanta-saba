package dev.fugu.paper.reward;

import dev.fugu.paper.menu.AchievementGui;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** /achievements — vanilla advancement rewards and completion status. */
public final class AchievementRewardCommand implements CommandExecutor, TabCompleter {
    private static final List<String> CATEGORIES =
            List.of("story", "adventure", "nether", "end", "husbandry", "guide");

    private final AchievementRewardService service;
    private final int currencyScale;
    private final AchievementGui gui;

    public AchievementRewardCommand(
            AchievementRewardService service, int currencyScale, AchievementGui gui) {
        this.service = Objects.requireNonNull(service, "service");
        this.currencyScale = currencyScale;
        this.gui = Objects.requireNonNull(gui, "gui");
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        if (!player.hasPermission("fugu.rewards.use")) {
            player.sendMessage("権限がありません (fugu.rewards.use)。");
            return true;
        }

        String sub = args.length == 0 ? "gui" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("gui") || sub.equals("open")) {
            gui.open(player);
            return true;
        }
        if (sub.equals("help")) {
            player.sendMessage("§6実績報酬§7 — Minecraftの実績を達成するとふぐコインとガチャ券がもらえます。");
            player.sendMessage("§7/achievements §f— カテゴリ別の達成状況");
            player.sendMessage("§7/achievements list [story|adventure|nether|end|husbandry|guide]");
            player.sendMessage("§7ガチャ券は §f/fugu mailbox §7→ §f/fugu claim §7で受取");
            return true;
        }
        if (sub.equals("list")) {
            String category = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : null;
            showList(player, category);
            return true;
        }
        if (!sub.equals("status")) {
            player.sendMessage("使い方: /achievements [status|list|help]");
            return true;
        }
        showSummary(player);
        return true;
    }

    private void showSummary(Player player) {
        List<AchievementRewardService.Entry> entries = service.snapshot(player);
        if (entries.isEmpty()) {
            player.sendMessage("§7実績報酬は設定されていません。");
            return;
        }
        Map<String, int[]> byCat = new LinkedHashMap<>();
        int done = 0;
        long earnedMinor = 0L;
        int earnedTickets = 0;
        for (AchievementRewardService.Entry entry : entries) {
            int[] counts = byCat.computeIfAbsent(entry.category(), k -> new int[2]);
            counts[1]++;
            if (entry.completed()) {
                counts[0]++;
                done++;
                earnedMinor += entry.coinMinor();
                if (entry.hasTicket()) {
                    earnedTickets += entry.ticketCount();
                }
            }
        }
        player.sendMessage("§6━━ 実績報酬（バニラ全体） ━━");
        for (String category : orderedCategories(byCat.keySet())) {
            int[] counts = byCat.get(category);
            player.sendMessage(
                    "§7"
                            + AchievementRewardService.categoryLabel(category)
                            + " §f"
                            + counts[0]
                            + "/"
                            + counts[1]);
        }
        String summary =
                "§7合計 "
                        + done
                        + "/"
                        + entries.size()
                        + " ・ 獲得済 "
                        + formatCoin(earnedMinor)
                        + " コイン";
        if (earnedTickets > 0) {
            summary += " ・ 券 " + earnedTickets + "枚";
        }
        player.sendMessage(summary);
        player.sendMessage("§8詳細: /achievements list [カテゴリ]");
    }

    private void showList(Player player, String category) {
        List<AchievementRewardService.Entry> entries = service.snapshot(player, category);
        if (entries.isEmpty()) {
            player.sendMessage("§7該当する実績がありません。");
            return;
        }
        String title =
                category == null
                        ? "§6━━ 実績一覧 ━━"
                        : "§6━━ " + AchievementRewardService.categoryLabel(category) + " ━━";
        player.sendMessage(title);
        int shown = 0;
        for (AchievementRewardService.Entry entry : entries) {
            if (shown >= 40) {
                player.sendMessage("§8…残り " + (entries.size() - shown) + " 件。カテゴリ指定で絞れます。");
                break;
            }
            String amount = formatCoin(entry.coinMinor());
            String name = AchievementRewardService.displayName(entry.advancementKey());
            String ticketPart =
                    entry.hasTicket()
                            ? " §7+ " + entry.ticketRarity().rarityLabel() + "×" + entry.ticketCount()
                            : "";
            if (entry.completed()) {
                player.sendMessage(
                        "§a✔ §f" + name + " §7— §e" + amount + " コイン" + ticketPart + " §8(受取済)");
            } else {
                player.sendMessage("§7○ §f" + name + " §7— §e" + amount + " コイン" + ticketPart);
            }
            shown++;
        }
    }

    private List<String> orderedCategories(Iterable<String> present) {
        List<String> ordered = new ArrayList<>();
        for (String category : CATEGORIES) {
            for (String p : present) {
                if (category.equals(p) && !ordered.contains(p)) {
                    ordered.add(p);
                }
            }
        }
        for (String p : present) {
            if (!ordered.contains(p)) {
                ordered.add(p);
            }
        }
        return ordered;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            return List.of("gui", "status", "list", "help").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && "list".equalsIgnoreCase(args[0])) {
            return CATEGORIES.stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }

    private String formatCoin(long coinMinor) {
        BigDecimal major = VaultAmountConverter.toMajorExact(coinMinor, currencyScale);
        return major.stripTrailingZeros().toPlainString();
    }
}
