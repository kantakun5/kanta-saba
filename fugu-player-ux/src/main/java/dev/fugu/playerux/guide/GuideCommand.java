package dev.fugu.playerux.guide;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * B-287「冒険ガイド」コマンド（{@code /guide}、権限 {@code fugu.guide.use} 既定 true）。
 * 引数なし→チェストGUI、{@code ui}→Companion専用画面、{@code status}→チャット進捗、
 * {@code next}/{@code hint}→次の一歩、{@code help}→使い方。
 * {@code /guide} から任意コマンドを実行する機能は持たない。
 */
public final class GuideCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of("status", "ui", "next", "help");
    private static final String USAGE = "/guide [status|ui|next|help]";

    private final GuideService service;
    private final GuideChestGui gui;
    private final GuideCompanionBridge bridge;

    public GuideCommand(GuideService service, GuideChestGui gui, GuideCompanionBridge bridge) {
        this.service = service;
        this.gui = gui;
        this.bridge = bridge;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("[冒険ガイド] プレイヤーのみ /guide を使えます。");
            return true;
        }
        if (service == null) {
            player.sendMessage("[冒険ガイド] 現在利用できません。");
            return true;
        }
        if (args == null || args.length == 0) {
            if (gui != null) {
                gui.open(player);
            }
            return true;
        }
        switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
            case "ui" -> {
                if (bridge != null) {
                    bridge.openUiForPlayer(player);
                }
            }
            case "status" -> sendStatus(player);
            case "next", "hint" -> sendNext(player);
            case "help" -> sendHelp(player);
            default -> player.sendMessage("[冒険ガイド] 使い方: " + USAGE);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        String prefix = args[0] == null ? "" : args[0].toLowerCase(java.util.Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (sub.startsWith(prefix)) {
                out.add(sub);
            }
        }
        return out;
    }

    private void sendStatus(Player player) {
        Set<String> done = service.doneSteps(player.getUniqueId());
        player.sendMessage(
                "[冒険ガイド] 進捗 " + GuideCatalog.doneCount(done) + "/" + GuideCatalog.TOTAL_STEPS);
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            int count = GuideCatalog.doneCountInChapter(done, chapter);
            String mark = count >= chapter.steps().size() ? " ✓" : "";
            String state = count >= chapter.steps().size() ? "完了" : count > 0 ? "進行中" : "未着手";
            player.sendMessage(
                    "第"
                            + chapter.number()
                            + "章 "
                            + chapter.title()
                            + ": "
                            + count
                            + "/"
                            + chapter.steps().size()
                            + "（"
                            + state
                            + "）"
                            + mark);
        }
        sendNextLine(player, done);
    }

    private void sendNext(Player player) {
        sendNextLine(player, service.doneSteps(player.getUniqueId()));
    }

    private void sendNextLine(Player player, Set<String> done) {
        Optional<GuideCatalog.Step> next = GuideCatalog.nextStep(done);
        if (next.isEmpty()) {
            player.sendMessage("[冒険ガイド] 全7章を完了しています！お疲れさまです。");
            return;
        }
        GuideCatalog.Step step = next.get();
        GuideCatalog.Chapter chapter =
                GuideCatalog.chapterById(step.chapterId()).orElse(null);
        String chapterLabel = chapter != null ? chapter.displayTitle() + "「" + step.title() + "」" : step.title();
        player.sendMessage("[冒険ガイド] 次の一歩: " + chapterLabel);
        player.sendMessage("ヒント: " + step.hint());
        player.sendMessage("コマンド: " + step.command());
    }

    private void sendHelp(Player player) {
        player.sendMessage("[冒険ガイド] 使い方");
        player.sendMessage("/guide - 冒険ガイド画面を開く");
        player.sendMessage("/guide status - 7章の進捗と次の一歩をチャットで確認");
        player.sendMessage("/guide next - 次の一歩とヒントを確認");
        player.sendMessage("/guide ui - Companion専用「冒険ガイド」画面を開く");
        player.sendMessage("順番に縛られません。好きな行動から達成できます（ガイドはロックしません）。");
    }
}
