package dev.fugu.auction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class AuctionCommand implements CommandExecutor, TabCompleter {
    private static final List<String> ROOT_SUBS =
            List.of(
                    "post",
                    "sell",
                    "bid",
                    "buy",
                    "search",
                    "mine",
                    "history",
                    "claim",
                    "live",
                    "join",
                    "cancel",
                    "info",
                    "classic");

    private final AuctionService service;
    private final AuctionHouseService house;
    private final AuctionHouseGui gui;
    private final AuctionCompanionBridge bridge;

    AuctionCommand(AuctionService service) {
        this(service, null, null, null);
    }

    AuctionCommand(
            AuctionService service,
            AuctionHouseService house,
            AuctionHouseGui gui,
            AuctionCompanionBridge bridge) {
        this.service = service;
        this.house = house;
        this.gui = gui;
        this.bridge = bridge;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(AuctionTexts.consoleOnly());
            return true;
        }
        if (!player.hasPermission("fugu.auction.use")) {
            player.sendMessage(AuctionTexts.noPermission());
            return true;
        }
        if (args.length == 0) {
            if (house != null && house.isEnabled()) {
                openDefaultUi(player, AuctionHouseGui.TAB_BROWSE, "");
            } else {
                service.status(player);
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "sell" -> {
                if (args.length < 2) {
                    player.sendMessage(AuctionTexts.usageSell());
                    return true;
                }
                // Exactly 2 args MUST keep calling timed live chat auction for 100% auction.mjs compat.
                if (args.length == 2) {
                    service.sell(player, args[1]);
                    return true;
                }
                handleHousePost(player, args);
                return true;
            }
            case "post" -> {
                if (args.length < 2) {
                    player.sendMessage(AuctionTexts.personalText("使い方: /auction post <開始額> [即決額] [時間h]"));
                    return true;
                }
                handleHousePost(player, args);
                return true;
            }
            case "live" -> {
                if (args.length < 2) {
                    player.sendMessage(AuctionTexts.personalText("使い方: /auction live <開始額>"));
                    return true;
                }
                service.sell(player, args[1]);
                return true;
            }
            case "bid" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                if (args.length < 3) {
                    player.sendMessage(AuctionTexts.personalText("使い方: /auction bid <ID> <入札額>"));
                    return true;
                }
                Long bidMinor = parsePriceMinor(player, args[2], "入札額");
                if (bidMinor == null) {
                    return true;
                }
                house.placeBid(player, args[1], bidMinor);
                return true;
            }
            case "buy" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(AuctionTexts.personalText("使い方: /auction buy <ID>"));
                    return true;
                }
                house.buyNow(player, args[1]);
                return true;
            }
            case "search" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(AuctionTexts.personalText("使い方: /auction search <キーワード>"));
                    return true;
                }
                String query = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
                openDefaultUi(player, AuctionHouseGui.TAB_BROWSE, query);
                return true;
            }
            case "mine" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                openDefaultUi(player, AuctionHouseGui.TAB_MINE, "");
                return true;
            }
            case "history" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                openDefaultUi(player, AuctionHouseGui.TAB_HISTORY, "");
                return true;
            }
            case "claim" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                house.claimPending(player);
                return true;
            }
            case "classic" -> {
                if (!requireHouse(player)) {
                    return true;
                }
                if (bridge != null
                        && player.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL)) {
                    boolean nowClassic = bridge.toggleClassic(player);
                    if (nowClassic) {
                        player.sendMessage(
                                AuctionTexts.personalText(
                                        "クラシックGUIモードに切り替えました（/auction classic で戻せます）。"));
                        if (gui != null) {
                            gui.openBrowse(player);
                        }
                    } else {
                        player.sendMessage(AuctionTexts.personalText("Companion UIモードに戻しました。"));
                        bridge.open(player, AuctionHouseGui.TAB_BROWSE, "");
                    }
                } else if (gui != null) {
                    gui.openBrowse(player);
                }
                return true;
            }
            case "join" -> {
                service.join(player);
                return true;
            }
            case "cancel" -> {
                if (args.length == 1) {
                    if (service.isLiveActive() || house == null || !house.isEnabled()) {
                        service.cancel(player);
                    } else {
                        player.sendMessage(
                                AuctionTexts.personalText(
                                        "オークションハウスの出品取消は /auction cancel <ID> を使用してください（/auction mine でID確認）。"));
                    }
                    return true;
                }
                if (!requireHouse(player)) {
                    return true;
                }
                house.cancelListing(player, args[1]);
                return true;
            }
            case "info" -> {
                if (args.length == 1) {
                    service.info(player);
                    return true;
                }
                if (!requireHouse(player)) {
                    return true;
                }
                house.infoListing(player, args[1]);
                return true;
            }
            default -> {
                player.sendMessage(
                        AuctionTexts.personalText(
                                "使い方: /auction [post|sell|bid|buy|search|mine|history|claim|live|join|cancel|info|classic]"));
                return true;
            }
        }
    }

    private void openDefaultUi(Player player, String tab, String query) {
        if (bridge != null && bridge.isCompanionCapable(player)) {
            bridge.open(player, tab, query);
            return;
        }
        if (gui != null) {
            gui.open(
                    player,
                    tab,
                    AuctionHouseItemInspector.Category.ALL,
                    AuctionHouseStore.SortOrder.NEWEST,
                    query,
                    0);
            return;
        }
        service.status(player);
    }

    private boolean requireHouse(Player player) {
        if (house == null || !house.isEnabled()) {
            player.sendMessage(AuctionTexts.personalText("オークションハウスは現在停止中です。"));
            return false;
        }
        return true;
    }

    private void handleHousePost(Player player, String[] args) {
        if (!requireHouse(player)) {
            return;
        }
        Long startMinor = parsePriceMinor(player, args[1], "開始額");
        if (startMinor == null) {
            return;
        }
        long buyoutMinor = 0L;
        if (args.length >= 3) {
            String rawBuyout = args[2].trim();
            if (!"0".equals(rawBuyout)
                    && !"-".equals(rawBuyout)
                    && !"none".equalsIgnoreCase(rawBuyout)) {
                Long parsed = parsePriceMinor(player, rawBuyout, "即決額");
                if (parsed == null) {
                    return;
                }
                buyoutMinor = parsed;
            }
        }
        int durationHours = house.config().defaultDurationHours();
        if (args.length >= 4) {
            Long parsedHours = parseDurationHours(args[3]);
            if (parsedHours == null || parsedHours > Integer.MAX_VALUE) {
                player.sendMessage(
                        AuctionTexts.personalText(
                                "出品時間は "
                                        + house.config().minDurationHours()
                                        + "〜"
                                        + house.config().maxDurationHours()
                                        + " の整数（例: 24 または 24h）で指定してください。"));
                return;
            }
            durationHours = parsedHours.intValue();
        }
        house.postListing(player, startMinor, buyoutMinor, durationHours);
    }

    static Long parseDurationHours(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.endsWith("時間")) {
            s = s.substring(0, s.length() - 2).trim();
        } else if (s.endsWith("h") || s.endsWith("H")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return null;
        }
        return AuctionLogic.parseMajor(s);
    }

    private Long parsePriceMinor(Player player, String raw, String fieldLabel) {
        if (AuctionLogic.parseMajor(raw) == null) {
            player.sendMessage(AuctionTexts.personalText(fieldLabel + "は正の半角整数で指定してください（例 100）。"));
            return null;
        }
        Long minor =
                AuctionLogic.parseBidMinor(
                        raw, house.config().scale(), house.config().maxPriceMinor());
        if (minor == null) {
            player.sendMessage(
                    AuctionTexts.overMax(
                            AuctionLogic.formatBidCoins(
                                    house.config().maxPriceMinor(), house.config().scale())));
            return null;
        }
        return minor;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String option : ROOT_SUBS) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (house == null || !house.isEnabled() || !(sender instanceof Player player)) {
            return out;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            if ("bid".equals(sub) || "buy".equals(sub) || "info".equals(sub)) {
                try {
                    for (String id : house.store().listActiveIdsByPrefix(prefix, 20)) {
                        out.add(AuctionHouseStore.shortIdOf(id));
                    }
                } catch (IOException ignored) {
                }
            } else if ("cancel".equals(sub)) {
                try {
                    java.util.UUID sellerFilter =
                            player.hasPermission("fugu.auction.admin") ? null : player.getUniqueId();
                    for (String id : house.store().listCancellableIdsByPrefix(sellerFilter, prefix, 20)) {
                        out.add(AuctionHouseStore.shortIdOf(id));
                    }
                } catch (IOException ignored) {
                }
            } else if ("post".equals(sub) || "live".equals(sub)) {
                for (String hint : List.of("100", "500", "1000")) {
                    if (hint.startsWith(prefix)) out.add(hint);
                }
            }
        } else if (args.length == 3 && ("post".equals(sub) || "sell".equals(sub))) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            for (String hint : List.of("0", "500", "1000", "5000")) {
                if (hint.startsWith(prefix)) out.add(hint);
            }
        } else if (args.length == 4 && ("post".equals(sub) || "sell".equals(sub))) {
            String prefix = args[3].toLowerCase(Locale.ROOT);
            for (String hint : List.of("6", "12", "24", "48", "72")) {
                if (hint.startsWith(prefix)) out.add(hint);
            }
        }
        return out;
    }
}
