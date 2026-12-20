package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * {@code /hub}（別名 {@code plaza}/{@code tutorial}）コマンドと
 * {@link PlayerCommandSendEvent} によるルート公開制御（B-304 §3.3）。
 *
 * <p>広場が実効無効のとき {@code /hub} は {@code fugu.hub.use} 確認のうえ
 * 従来の {@code /menu} コマンドへ100%委譲し、{@code /plaza}・{@code /tutorial} は
 * 休止案内のみ返す。実効有効時は権限検査のうえ移動詠唱・帰還・キット・状態表示を行う。
 */
public final class PlazaCommand implements CommandExecutor, TabCompleter, Listener {

    /** 実効無効時にクライアント送信コマンド一覧から除去する名前空間付きルート群。 */
    public static final List<String> HIDDEN_COMMANDS = List.of(
            "plaza", "tutorial",
            "fuguplayerux:plaza", "fuguplayerux:tutorial", "fuguplayerux:hub");

    private final JavaPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaTeleportService teleportService;
    private final PlazaTrialKit trialKit;
    private final Supplier<String> seedStatusSupplier;

    public PlazaCommand(JavaPlugin plugin, PlazaWorldService worldService,
            PlazaTeleportService teleportService, PlazaTrialKit trialKit,
            Supplier<String> seedStatusSupplier) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.teleportService = teleportService;
        this.trialKit = trialKit;
        this.seedStatusSupplier = seedStatusSupplier;
    }

    // ------------------------------------------------------------------ pure helpers

    /** 実行ラベルを小文字化し {@code plugin:} 接頭辞を取り除く（純判定）。 */
    static String normalizeLabel(String label) {
        if (label == null) {
            return "";
        }
        String lower = label.trim().toLowerCase(Locale.ROOT);
        int colon = lower.lastIndexOf(':');
        return colon >= 0 ? lower.substring(colon + 1) : lower;
    }

    /** 広場OFF時の {@code /hub}→{@code /menu} フォールバック分岐（純判定）。 */
    static boolean shouldFallbackHubToMenu(boolean plazaAvailable, String label) {
        return !plazaAvailable && "hub".equals(normalizeLabel(label));
    }

    /** 広場OFF時に休止案内を返すルートか（純判定）。 */
    static boolean isUnavailableRouteLabel(String label) {
        String normalized = normalizeLabel(label);
        return "plaza".equals(normalized) || "tutorial".equals(normalized);
    }

    // ------------------------------------------------------------------ command

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
            @NotNull String label, @NotNull String[] args) {
        if (!worldService.isPlazaAvailable()) {
            return onUnavailable(sender, label, args);
        }
        if (!(sender instanceof Player player)) {
            if (args.length >= 2 && "admin".equalsIgnoreCase(args[0])
                    && "status".equalsIgnoreCase(args[1])) {
                sendStatus(sender);
                return true;
            }
            sender.sendMessage("このコマンドはプレイヤー専用です。");
            return true;
        }
        if (!player.hasPermission(AdventurePlazaConstants.PERM_USE)) {
            player.sendMessage("§c冒険者広場を利用する権限がありません");
            return true;
        }
        if (args.length == 0) {
            teleportService.startCast(player);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "back" -> teleportService.returnBack(player);
            case "kit" -> {
                if (args.length >= 2 && "clear".equalsIgnoreCase(args[1])) {
                    trialKit.clearTrialItems(player);
                } else {
                    trialKit.claim(player);
                }
            }
            case "admin" -> {
                if (args.length >= 2 && "status".equalsIgnoreCase(args[1])) {
                    if (!player.hasPermission(AdventurePlazaConstants.PERM_ADMIN)) {
                        player.sendMessage("§c管理者権限（fugu.plaza.admin）が必要です");
                    } else {
                        sendStatus(player);
                    }
                } else {
                    sendUsage(player);
                }
            }
            default -> sendUsage(player);
        }
        return true;
    }

    private boolean onUnavailable(CommandSender sender, String label, String[] args) {
        if (shouldFallbackHubToMenu(false, label)) {
            if (!sender.hasPermission("fugu.hub.use")) {
                sender.sendMessage("§cメニューを開く権限がありません");
                return true;
            }
            PluginCommand menuCmd = Bukkit.getPluginCommand("menu");
            if (menuCmd == null) {
                sender.sendMessage("§cメニューは現在利用できません");
                return true;
            }
            try {
                menuCmd.execute(sender, "menu", args);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "B-304 /hub -> /menu delegation failed", ex);
                sender.sendMessage("§cメニューを開けませんでした");
            }
            return true;
        }
        // plaza / tutorial は休止案内のみ（移動は行わない）。
        sender.sendMessage("§c冒険者広場は現在無効です（/menu をご利用ください）。");
        return true;
    }

    private void sendStatus(CommandSender sender) {
        var ownership = worldService.ownershipStore();
        sender.sendMessage("§e冒険者広場の状態");
        sender.sendMessage("§7実効可用性: " + (worldService.isPlazaAvailable() ? "有効" : "無効"));
        sender.sendMessage("§7ワールド: " + worldService.worldName() + " / UID: "
                + worldService.activeWorldUid().map(Object::toString).orElse("未確認"));
        sender.sendMessage("§7ストア健全性: " + (worldService.plazaStore().isHealthy()
                ? "健全" : "不健全（停止中）"));
        sender.sendMessage("§7所有確認: " + (ownership.isVerifiedOwned() ? "確認済み" : "未確認")
                + " / 停止ラッチ: " + (ownership.isHalted() ? "あり" : "なし"));
        String seed = seedStatusSupplier == null ? "未初期化" : seedStatusSupplier.get();
        sender.sendMessage("§7シード状態: " + seed);
    }

    private void sendUsage(Player player) {
        player.sendMessage("§e/hub の使い方");
        player.sendMessage("§7/hub - 広場へ移動（3秒詠唱） / /hub back - 広場内で帰還"
                + " / /hub kit - 練習キット受取 / /hub kit clear - キット品を削除");
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
            @NotNull String alias, @NotNull String[] args) {
        if (!worldService.isPlazaAvailable()) {
            return List.of();
        }
        List<String> candidates = new ArrayList<>();
        if (args.length == 1) {
            candidates.add("back");
            candidates.add("kit");
            if (sender.hasPermission(AdventurePlazaConstants.PERM_ADMIN)) {
                candidates.add("admin");
            }
        } else if (args.length == 2 && "kit".equalsIgnoreCase(args[0])) {
            candidates.add("clear");
        } else if (args.length == 2 && "admin".equalsIgnoreCase(args[0])
                && sender.hasPermission(AdventurePlazaConstants.PERM_ADMIN)) {
            candidates.add("status");
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.startsWith(prefix)) {
                result.add(candidate);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ command send visibility

    /**
     * プレイヤーごとに広場ルートの公開を切り替える。これにより Companion の
     * {@code AdventureGuideScreen} が {@code getChild("plaza") != null} で
     * 実効可用性を正確に判定できる。
     */
    @EventHandler
    public void onPlayerCommandSend(PlayerCommandSendEvent event) {
        Player player = event.getPlayer();
        if (player == null
                || !worldService.isPlazaAvailableFor(player.getUniqueId())) {
            event.getCommands().removeAll(HIDDEN_COMMANDS);
        }
    }
}
