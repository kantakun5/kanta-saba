package dev.fugu.villager;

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

public final class ShopCommand implements CommandExecutor, TabCompleter {
    private final FuguVillagerBridgePlugin plugin;

    public ShopCommand(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(
            CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーだけが /shop を使えます");
            return true;
        }
        boolean companion =
                plugin != null
                        && plugin.shopBridge() != null
                        && plugin.shopBridge().isCompanionCapable(player);
        if (args.length == 0) {
            if (companion) {
                plugin.shopBridge().openHub(player);
            } else {
                plugin.shopHubGui().openHub(player);
            }
            return true;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if ("classic".equals(action) && args.length == 1) {
            if (plugin.shopBridge() == null) {
                player.sendMessage("現在クラシックモードのみ利用可能です");
                return true;
            }
            boolean nowClassic = plugin.shopBridge().toggleClassic(player);
            player.sendMessage(
                    Component.text(
                            nowClassic
                                    ? "ショップUIをクラシック（チェストGUI）に切り替えました。再度 /shop classic で Companion UI に戻せます。"
                                    : "ショップUIを Fugu Companion 専用画面に戻しました。",
                            nowClassic ? NamedTextColor.YELLOW : NamedTextColor.GREEN));
            return true;
        }
        if ("sell".equals(action) && args.length == 1) {
            TraderDefinition bm = plugin.traders().get("blackmarket").orElse(null);
            if (bm == null) {
                player.sendMessage("闇市トレーダーが見つかりません");
                return true;
            }
            // B-238 §5.3: /shop sell reads unlock state asynchronously (no main-thread Core wait);
            // the GUI opens only on the main thread after the verdict, failing closed on error.
            plugin.traders()
                    .isUnlockedAsync(player, bm.id())
                    .whenComplete(
                            (unlocked, error) ->
                                    org.bukkit.Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        if (!player.isOnline()) {
                                                            return;
                                                        }
                                                        if (error != null
                                                                || !Boolean.TRUE.equals(unlocked)) {
                                                            if (companion) {
                                                                plugin.shopBridge().openHub(player);
                                                            } else {
                                                                plugin.shopHubGui().openHub(player);
                                                            }
                                                            player.sendMessage(
                                                                    Component.text(
                                                                            bm.displayName()
                                                                                    + " は未解放です。拠点の闇市NPCを訪問してください",
                                                                            NamedTextColor.RED));
                                                            return;
                                                        }
                                                        if (companion) {
                                                            plugin.shopBridge()
                                                                    .openTrader(player, bm, "SELL", 0);
                                                        } else {
                                                            plugin.tradeGui()
                                                                    .openTrader(
                                                                            player,
                                                                            bm,
                                                                            VillagerTradeGui.Tab.SELL,
                                                                            0);
                                                        }
                                                    }));
            return true;
        }
        if ("claim".equals(action) && args.length == 1) {
            // B-309: 本人の保留受取（保管商品／確定済み返却材料）。メインスレッド専用の
            // claimPendingForPlayer が空き枠検証→全量付与→saveData→ジャーナル確定までを行う。
            if (plugin == null || plugin.purchaseService() == null) {
                player.sendMessage("現在購入台帳が利用できないため受け取れません");
                return true;
            }
            VillagerPurchaseService.ClaimSummary summary =
                    plugin.purchaseService().claimPendingForPlayer(player);
            player.sendMessage(summary.message());
            return true;
        }
        if ("search".equals(action)) {
            String query = join(args, 1);
            if (query.isBlank()) {
                player.sendMessage("使い方: /shop search <語>");
                return true;
            }
            if (companion) {
                plugin.shopBridge().openSearch(player, query, 0);
            } else {
                plugin.shopHubGui().openSearch(player, query, 0);
            }
            return true;
        }
        player.sendMessage("使い方: /shop [search <語>|sell|classic|claim]");
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            return List.of("search", "sell", "classic", "claim").stream()
                    .filter(s -> s.startsWith(p))
                    .toList();
        }
        if (args.length == 2 && "search".equalsIgnoreCase(args[0])) {
            String p = args[1].toLowerCase(Locale.ROOT);
            List<String> hints = new ArrayList<>();
            for (TraderDefinition def : plugin.traders().all()) {
                hints.add(def.genre());
            }
            hints.addAll(
                    List.of(
                            "ダイヤ", "鉄", "石炭", "パン", "ポーション", "バックパック", "効果2倍",
                            "低重力", "修繕", "丸石", "ネザーウォート"));
            return hints.stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(p))
                    .distinct()
                    .limit(20)
                    .toList();
        }
        return List.of();
    }

    private static String join(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString().trim();
    }
}
