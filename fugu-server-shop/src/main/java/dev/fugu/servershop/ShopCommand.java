package dev.fugu.servershop;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class ShopCommand implements CommandExecutor, TabCompleter {
    private static final int MAX_QTY = 36 * 64;

    private final ShopGui gui;
    private final ShopPurchaseService purchases;
    private final ShopCatalog catalog;

    public ShopCommand(ShopGui gui, ShopPurchaseService purchases, ShopCatalog catalog) {
        this.gui = gui;
        this.purchases = purchases;
        this.catalog = catalog;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーだけが /shop を使えます");
            return true;
        }
        if (args.length == 0) {
            gui.open(player, ShopGui.Mode.BUY);
            return true;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if ("sell".equals(action) && args.length == 1) {
            gui.open(player, ShopGui.Mode.SELL);
            return true;
        }
        if ("search".equals(action)) {
            String query = join(args, 1);
            if (query.isBlank()) {
                player.sendMessage("使い方: /shop search <語>");
                return true;
            }
            gui.openSearch(player, query, ShopGui.Mode.BUY);
            player.sendMessage("検索: " + query);
            return true;
        }
        if ("buy".equals(action) || "sell".equals(action)) {
            if (args.length < 2) {
                player.sendMessage("使い方: /shop " + action + " <item> [qty]");
                return true;
            }
            Material material = ShopSearch.resolveMaterial(args[1]);
            if (material == null) {
                player.sendMessage("アイテムが見つかりません: " + args[1]);
                player.sendMessage("/shop search <語> で探せます");
                return true;
            }
            int qty = 1;
            if (args.length >= 3) {
                try {
                    qty = Integer.parseInt(args[2]);
                } catch (NumberFormatException ex) {
                    player.sendMessage("数量が不正です: " + args[2]);
                    return true;
                }
            }
            if (qty < 1 || qty > MAX_QTY) {
                player.sendMessage("数量は 1〜" + MAX_QTY + " で指定してください");
                return true;
            }
            if ("buy".equals(action)) {
                purchases.buyByCommand(player, material, qty);
            } else {
                purchases.sellByCommand(player, material, qty);
            }
            return true;
        }
        player.sendMessage("使い方: /shop [buy|sell|search] ...");
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            return List.of("buy", "sell", "search").stream()
                    .filter(s -> s.startsWith(p))
                    .toList();
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String p = args[1].toLowerCase(Locale.ROOT);
            if ("search".equals(action)) {
                return catalog.categories().stream()
                        .map(ShopCatalog.Category::title)
                        .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(p))
                        .limit(20)
                        .toList();
            }
            if ("buy".equals(action) || "sell".equals(action)) {
                return materialNames().stream()
                        .filter(s -> s.startsWith(p))
                        .limit(40)
                        .toList();
            }
        }
        if (args.length == 3 && ("buy".equals(action) || "sell".equals(action))) {
            String p = args[2].toLowerCase(Locale.ROOT);
            return List.of("1", "16", "64").stream().filter(s -> s.startsWith(p)).toList();
        }
        return List.of();
    }

    private List<String> materialNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (ShopCatalog.Category category : catalog.categories()) {
            for (Material material : category.items()) {
                names.add(material.name().toLowerCase(Locale.ROOT));
            }
        }
        List<String> out = new ArrayList<>(names);
        out.sort(String::compareTo);
        return out;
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
