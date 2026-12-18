package dev.fugu.market;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class MarketCommand implements CommandExecutor, TabCompleter {
    private final MarketBroker broker;
    private final MarketGui gui;
    private final MarketSettings settings;
    private final Runnable tick;
    private final Runnable fetchFx;
    private final BiPredicate<String, FxPrint> adminPublishFx;
    private final BiFunction<String, Long, MarketBook.MoveAlert> adminSetPrice;
    private final MarketCompanionBridge companionBridge;
    private final MarketBoardManager boardManager;
    private final Function<String, MarketEarnings.StepOutcome> adminPreviewEarnings;
    private final BiFunction<String, MarketEarnings.Grade, MarketEarnings.StepOutcome> adminAnnounceEarnings;

    public MarketCommand(
            MarketBroker broker, MarketGui gui, MarketSettings settings, Runnable tick, Runnable fetchFx) {
        this(broker, gui, settings, tick, fetchFx, null, null, null, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx) {
        this(broker, gui, settings, tick, fetchFx, adminPublishFx, null, null, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx,
            BiFunction<String, Long, MarketBook.MoveAlert> adminSetPrice) {
        this(broker, gui, settings, tick, fetchFx, adminPublishFx, adminSetPrice, null, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx,
            BiFunction<String, Long, MarketBook.MoveAlert> adminSetPrice,
            MarketCompanionBridge companionBridge) {
        this(broker, gui, settings, tick, fetchFx, adminPublishFx, adminSetPrice, companionBridge, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx,
            BiFunction<String, Long, MarketBook.MoveAlert> adminSetPrice,
            MarketCompanionBridge companionBridge,
            MarketBoardManager boardManager) {
        this(broker, gui, settings, tick, fetchFx, adminPublishFx, adminSetPrice, companionBridge, boardManager, null, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx,
            BiFunction<String, Long, MarketBook.MoveAlert> adminSetPrice,
            MarketCompanionBridge companionBridge,
            MarketBoardManager boardManager,
            Function<String, MarketEarnings.StepOutcome> adminPreviewEarnings,
            BiFunction<String, MarketEarnings.Grade, MarketEarnings.StepOutcome> adminAnnounceEarnings) {
        this.broker = broker;
        this.gui = gui;
        this.settings = settings;
        this.tick = tick;
        this.fetchFx = fetchFx;
        this.adminPublishFx = adminPublishFx;
        this.adminSetPrice = adminSetPrice;
        this.companionBridge = companionBridge;
        this.boardManager = boardManager;
        this.adminPreviewEarnings = adminPreviewEarnings;
        this.adminAnnounceEarnings = adminAnnounceEarnings;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(MarketTexts.playersOnly());
                return true;
            }
            if (!player.hasPermission("fugu.market.use")) {
                player.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
                companionBridge.openTerminal(player, "CHART", null);
            } else {
                gui.openList(player);
            }
            return true;
        }
        String head = args[0].toLowerCase(Locale.ROOT);
        if ("help".equals(head)) {
            sender.sendMessage(MarketTexts.help1());
            sender.sendMessage(MarketTexts.help2());
            sender.sendMessage(MarketTexts.help3());
            sender.sendMessage(MarketTexts.help4());
            sender.sendMessage(MarketTexts.help5());
            sender.sendMessage(MarketTexts.help6());
            sender.sendMessage(MarketTexts.help7());
            sender.sendMessage(MarketTexts.help8());
            sender.sendMessage(MarketTexts.help9());
            return true;
        }
        if ("fx-resume".equals(head)) {
            if (!sender.hasPermission("fugu.market.admin")) {
                sender.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (args.length > 2) {
                sender.sendMessage(MarketTexts.adminFxResumeUsage());
                return true;
            }
            return fxResume(sender, args.length == 2 ? args[1] : null);
        }
        if ("admin".equals(head)) {
            return admin(sender, args);
        }
        if ("portfolio".equals(head) || "pos".equals(head)) {
            return portfolio(sender);
        }
        if ("pending".equals(head)) {
            return pending(sender);
        }
        if ("cancel".equals(head)) {
            return cancel(sender, args);
        }
        if ("history".equals(head)) {
            return history(sender, args);
        }
        if ("news".equals(head)) {
            return news(sender, args);
        }
        if ("notify".equals(head)) {
            return newsNotify(sender, args.length >= 2 ? args[1] : null);
        }
        if ("limit".equals(head)) {
            return limit(sender, args);
        }
        if ("stop".equals(head)) {
            return stop(sender, args);
        }
        if ("dividend".equals(head) || "div".equals(head)) {
            return dividend(sender);
        }
        if ("classic".equals(head)) {
            return classic(sender);
        }
        if ("board".equals(head)) {
            return board(sender, args);
        }
        if ("perk".equals(head) || "perks".equals(head)) {
            return perk(sender, args);
        }
        if ("rank".equals(head) || "ranking".equals(head)) {
            return rank(sender, args);
        }
        if ("earnings".equals(head) || "kessan".equals(head)) {
            return earnings(sender, args);
        }
        if (!"buy".equals(head) && !"sell".equals(head)) {
            sender.sendMessage(MarketTexts.usage());
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length != 3) {
            player.sendMessage(MarketTexts.usage());
            return true;
        }
        Long coins = parseCoins(args[2]);
        if (coins == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return true;
        }
        MarketBook.Side side = "buy".equals(head) ? MarketBook.Side.BUY : MarketBook.Side.SELL;
        broker.trade(player, args[1], side, coins, null);
        return true;
    }

    private boolean portfolio(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        List<MarketBook.Pos> positions = broker.book().positionsOf(player.getUniqueId());
        List<MarketBook.FxPending> pendingList = broker.book().openFxPendingForPlayer(player.getUniqueId());
        if (positions.isEmpty() && pendingList.isEmpty()) {
            player.sendMessage(MarketTexts.portfolioEmpty());
            return true;
        }
        long totalCost = 0L;
        long totalValue = 0L;
        long base = broker.rules().baseUnitMinor();
        player.sendMessage("=== " + MarketTexts.portfolioTitle() + " ===");
        for (MarketBook.Pos pos : positions) {
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            MarketBook.Inst inst = broker.book().instrument(pos.instrument);
            long idx = inst == null ? 0L : inst.index;
            long val = idx > 0 ? MarketMath.positionValueMinor(pos.unitsScaled, base, idx) : pos.costMinor;
            long pnl = val - pos.costMinor;
            totalCost += pos.costMinor;
            totalValue += val;
            String label = def == null ? pos.instrument : def.name() + "(" + def.id() + ")";
            player.sendMessage(
                    label
                            + "  元本 "
                            + MarketMath.formatMinor(pos.costMinor)
                            + " / 評価 "
                            + MarketMath.formatMinor(val)
                            + "（"
                            + MarketMath.formatSignedMinor(pnl)
                            + "）");
        }
        if (!positions.isEmpty()) {
            player.sendMessage(
                    "合計  元本 "
                            + MarketMath.formatMinor(totalCost)
                            + " / 評価 "
                            + MarketMath.formatMinor(totalValue)
                            + "（"
                            + MarketMath.formatSignedMinor(totalValue - totalCost)
                            + "）");
        }
        MarketBook.DividendEstimate est =
                broker.book().estimateDailyDividend(player.getUniqueId(), System.currentTimeMillis(), broker.rules());
        if (est.totalMinor() > 0 || est.pendingHoldCount() > 0) {
            player.sendMessage(
                    "見込日次配当: +"
                            + MarketMath.formatMinor(est.totalMinor())
                            + "（対象 "
                            + est.eligibleCount()
                            + "銘柄 / 保有時間待ち "
                            + est.pendingHoldCount()
                            + "銘柄）");
        }
        List<MarketBook.LimitOrder> limitList = broker.book().openLimitOrdersForPlayer(player.getUniqueId());
        if (!pendingList.isEmpty() || !limitList.isEmpty()) {
            player.sendMessage(
                    "予約・指値注文: 為替 "
                            + pendingList.size()
                            + "件 / 指値・逆指値 "
                            + limitList.size()
                            + "件（/kabu pending で確認）");
        }
        return true;
    }

    private boolean pending(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        List<MarketBook.FxPending> fxList = broker.book().openFxPendingForPlayer(player.getUniqueId());
        List<MarketBook.LimitOrder> limitList = broker.book().openLimitOrdersForPlayer(player.getUniqueId());
        if (fxList.isEmpty() && limitList.isEmpty()) {
            player.sendMessage(MarketTexts.noPendingOrders());
            return true;
        }
        player.sendMessage("=== " + MarketTexts.pendingTitle() + " ===");
        for (MarketBook.FxPending p : fxList) {
            MarketCatalog.Def def = MarketCatalog.find(p.instrument);
            String label = def == null ? p.instrument : def.name() + "(" + def.id() + ")";
            String sideLabel = p.side == MarketBook.Side.BUY ? "買い" : "売り";
            String shortId = p.id.toString().substring(0, 8);
            player.sendMessage(
                    "["
                            + shortId
                            + "] "
                            + label
                            + " "
                            + sideLabel
                            + " "
                            + MarketMath.formatMinor(p.amountMinor)
                            + "（締切 "
                            + FxSchedule.formatJstShort(p.cutoffAtMs)
                            + " JST）");
        }
        long base = broker.rules().baseUnitMinor();
        for (MarketBook.LimitOrder lo : limitList) {
            MarketCatalog.Def def = MarketCatalog.find(lo.instrument);
            String label = def == null ? lo.instrument : def.name() + "(" + def.id() + ")";
            String shortId = lo.id.toString().substring(0, 8);
            long targetUnit = MarketMath.unitMinor(base, lo.targetIndex);
            String cond = lo.type == MarketBook.LimitType.LIMIT_SELL ? "以上" : "以下";
            player.sendMessage(
                    "["
                            + shortId
                            + "] "
                            + label
                            + " "
                            + MarketTexts.limitTypeLabel(lo.type)
                            + " "
                            + MarketMath.formatMinor(lo.amountMinor)
                            + "（目標 "
                            + MarketMath.formatMinor(targetUnit)
                            + " "
                            + cond
                            + " / 期限 "
                            + FxSchedule.formatJstShort(lo.expiresAtMs)
                            + " JST）");
        }
        player.sendMessage("/kabu cancel <銘柄またはID> で取り消せます");
        return true;
    }

    private boolean cancel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length != 2) {
            player.sendMessage("使い方: /kabu cancel <銘柄またはID>");
            return true;
        }
        if (broker.book().findOpenFxPending(player.getUniqueId(), args[1]) != null) {
            broker.cancelFxPending(player, args[1]);
            return true;
        }
        if (broker.book().findOpenLimitOrder(player.getUniqueId(), args[1]) != null) {
            broker.cancelLimitOrder(player, args[1]);
            return true;
        }
        player.sendMessage(MarketTexts.noPendingFound());
        return true;
    }

    private boolean news(CommandSender sender, String[] args) {
        if (args.length >= 2 && "notify".equalsIgnoreCase(args[1])) {
            return newsNotify(sender, args.length >= 3 ? args[2] : null);
        }
        if (sender instanceof Player player) {
            if (!player.hasPermission("fugu.market.use")) {
                player.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (args.length == 1) {
                if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
                    companionBridge.openTerminal(player, "NEWS", null);
                } else {
                    gui.openNews(player);
                }
                return true;
            }
        }
        int limit = 8;
        if (args.length >= 2) {
            String raw = "list".equalsIgnoreCase(args[1]) ? (args.length >= 3 ? args[2] : "8") : args[1];
            try {
                limit = Math.max(1, Math.min(20, Integer.parseInt(raw)));
            } catch (NumberFormatException ignored) {
                limit = 8;
            }
        }
        try {
            List<MarketNews.Entry> entries = broker.store().listRecentNews(limit);
            if (entries.isEmpty()) {
                sender.sendMessage(MarketTexts.newsEmpty());
                return true;
            }
            sender.sendMessage("=== " + MarketTexts.newsTitle() + "（相場: " + broker.book().regime().label() + "） ===");
            for (MarketNews.Entry entry : entries) {
                sender.sendMessage(
                        FxSchedule.formatJstShort(entry.createdAtMs())
                                + " ["
                                + entry.category().label()
                                + "] "
                                + entry.headline());
                if (entry.detail() != null && !entry.detail().isBlank()) {
                    sender.sendMessage("  " + entry.detail());
                }
            }
            if (sender instanceof Player p) {
                sender.sendMessage(MarketTexts.newsNotifyLabel(broker.isNewsNotifyEnabled(p.getUniqueId())) + "（/kabu news notify on|off で切替）");
            }
        } catch (IOException ex) {
            sender.sendMessage(MarketTexts.economy());
        }
        return true;
    }

    private boolean newsNotify(CommandSender sender, String rawState) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        Boolean next;
        if (rawState == null || rawState.isBlank()) {
            next = broker.tryToggleNewsNotify(player.getUniqueId());
        } else if ("on".equalsIgnoreCase(rawState) || "true".equalsIgnoreCase(rawState)) {
            next = broker.setNewsNotifyEnabled(player.getUniqueId(), true) ? Boolean.TRUE : null;
        } else if ("off".equalsIgnoreCase(rawState) || "false".equalsIgnoreCase(rawState)) {
            next = broker.setNewsNotifyEnabled(player.getUniqueId(), false) ? Boolean.FALSE : null;
        } else {
            player.sendMessage("使い方: /kabu news notify [on|off]");
            return true;
        }
        player.sendMessage(next == null ? MarketTexts.economy() : MarketTexts.newsNotifyToggled(next));
        return true;
    }

    private boolean limit(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length == 2 && "list".equalsIgnoreCase(args[1])) {
            return pending(sender);
        }
        if (args.length == 3 && "cancel".equalsIgnoreCase(args[1])) {
            broker.cancelLimitOrder(player, args[2]);
            return true;
        }
        if (args.length != 5) {
            player.sendMessage(MarketTexts.limitUsage());
            return true;
        }
        String sideToken = args[1].toLowerCase(Locale.ROOT);
        MarketBook.LimitType type;
        if ("buy".equals(sideToken)) {
            type = MarketBook.LimitType.LIMIT_BUY;
        } else if ("sell".equals(sideToken)) {
            type = MarketBook.LimitType.LIMIT_SELL;
        } else {
            player.sendMessage(MarketTexts.limitUsage());
            return true;
        }
        Long coins = parseCoins(args[3]);
        if (coins == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return true;
        }
        Long targetIndex = parseTargetIndex(args[4], broker.rules().baseUnitMinor());
        if (targetIndex == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.LIMIT_BAD_TARGET));
            return true;
        }
        broker.placeLimitOrder(player, args[2], type, coins, targetIndex);
        return true;
    }

    private boolean stop(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length != 5 || !"sell".equalsIgnoreCase(args[1])) {
            player.sendMessage(MarketTexts.stopUsage());
            return true;
        }
        Long coins = parseCoins(args[3]);
        if (coins == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return true;
        }
        Long targetIndex = parseTargetIndex(args[4], broker.rules().baseUnitMinor());
        if (targetIndex == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.LIMIT_BAD_TARGET));
            return true;
        }
        broker.placeLimitOrder(player, args[2], MarketBook.LimitType.STOP_SELL, coins, targetIndex);
        return true;
    }

    private boolean classic(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (companionBridge == null) {
            gui.openList(player);
            return true;
        }
        boolean classicOn = companionBridge.toggleClassic(player);
        if (classicOn) {
            player.sendMessage("株と為替の表示をクラシック GUI に切り替えました（再度 /kabu classic で戻せます）");
            gui.openList(player);
        } else {
            player.sendMessage("株と為替の表示を Companion ターミナルに戻しました");
            if (companionBridge.isCompanionCapable(player)) {
                companionBridge.openTerminal(player, "CHART", null);
            }
        }
        return true;
    }

    private boolean dividend(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        long now = System.currentTimeMillis();
        MarketRules rules = broker.rules();
        MarketBook.DividendEstimate est = broker.book().estimateDailyDividend(player.getUniqueId(), now, rules);
        player.sendMessage("=== " + MarketTexts.dividendTitle() + " ===");
        player.sendMessage(
                "基準利回り: "
                        + String.format(Locale.US, "%.2f%%", rules.dividendYieldBps() / 100.0)
                        + "/日（相場: "
                        + broker.book().regime().label()
                        + " / 最低保有 "
                        + rules.dividendMinHoldHours()
                        + "時間 / 個人上限 "
                        + MarketMath.formatMinor(rules.dividendDailyCapMinor())
                        + "）");
        player.sendMessage(
                "次回見込: +"
                        + MarketMath.formatMinor(est.totalMinor())
                        + "（対象 "
                        + est.eligibleCount()
                        + "銘柄 / 保有時間待ち "
                        + est.pendingHoldCount()
                        + "銘柄）");
        try {
            List<MarketBook.DividendPayout> recent = broker.store().listRecentDividendsForPlayer(player.getUniqueId(), 5);
            if (!recent.isEmpty()) {
                player.sendMessage("直近の配当受取:");
                for (MarketBook.DividendPayout dp : recent) {
                    player.sendMessage(
                            "  "
                                    + formatDividendKeyLabel(dp.dayKey)
                                    + " +"
                                    + MarketMath.formatMinor(dp.amountMinor)
                                    + "（"
                                    + dp.instrumentCount
                                    + "銘柄 / "
                                    + dp.status
                                    + "）");
                }
            }
        } catch (IOException ignored) {
        }
        return true;
    }

    static String formatDividendKeyLabel(String dayKey) {
        if (dayKey == null || dayKey.isBlank()) {
            return "-";
        }
        if (MarketEarnings.isEarningsDividendKey(dayKey)) {
            int hash = dayKey.indexOf('#');
            String date = hash > 0 ? dayKey.substring(0, hash) : dayKey;
            int lastDash = dayKey.lastIndexOf('-');
            String instId = lastDash >= 0 && lastDash < dayKey.length() - 1 ? dayKey.substring(lastDash + 1) : "";
            MarketCatalog.Def def = MarketCatalog.find(instId);
            String company = def == null ? instId : def.name();
            return date + " 決算特別配当(" + company + ")";
        }
        return dayKey;
    }

    private boolean history(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length > 2) {
            player.sendMessage("使い方: /kabu history [銘柄]");
            return true;
        }
        MarketCatalog.Def filter = null;
        if (args.length == 2) {
            filter = MarketCatalog.find(args[1]);
            if (filter == null) {
                player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
                return true;
            }
        }
        try {
            List<MarketStore.TradeRecord> trades =
                    filter == null
                            ? broker.store().listTradesForPlayer(player.getUniqueId(), 8)
                            : broker.store().listTradesForPlayerAndInstrument(player.getUniqueId(), filter.id(), 8);
            if (trades.isEmpty()) {
                player.sendMessage(MarketTexts.historyEmpty());
            } else {
                player.sendMessage("=== " + MarketTexts.historyTitle() + " ===");
                for (MarketStore.TradeRecord t : trades) {
                    MarketCatalog.Def def = MarketCatalog.find(t.instrument());
                    String name = def == null ? t.instrument() : def.name();
                    String sideLabel = t.side() == MarketBook.Side.BUY ? "買" : "売";
                    String pnlPart =
                            t.side() == MarketBook.Side.SELL && t.profitMinor() > 0
                                    ? " 利益 " + MarketMath.formatMinor(t.profitMinor())
                                    : "";
                    player.sendMessage(
                            FxSchedule.formatJstShort(t.createdAtMs())
                                    + " "
                                    + sideLabel
                                    + " "
                                    + name
                                    + " "
                                    + MarketMath.formatMinor(t.amountMinor())
                                    + "（手数料 "
                                    + MarketMath.formatMinor(t.feeMinor())
                                    + pnlPart
                                    + "）");
                }
            }
            if (filter != null && MarketCatalog.isFx(filter)) {
                List<MarketStore.FxObservation> obs = broker.store().listRecentFxObservations(filter.id(), 5);
                if (!obs.isEmpty()) {
                    String credit =
                            filter.kind() == MarketCatalog.Kind.FX_BOJ
                                    ? MarketTexts.creditBoj()
                                    : MarketTexts.creditEcb();
                    player.sendMessage("直近の公表値（" + filter.name() + " / " + credit + "）:");
                    for (MarketStore.FxObservation row : obs) {
                        player.sendMessage("  " + row.observationDate() + "  " + row.token());
                    }
                }
            }
        } catch (IOException ex) {
            player.sendMessage(MarketTexts.economy());
        }
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.market.admin")) {
            sender.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length == 2 && "tick".equalsIgnoreCase(args[1])) {
            tick.run();
            sender.sendMessage(MarketTexts.adminTick());
            return true;
        }
        if (args.length == 2 && "fetch".equalsIgnoreCase(args[1])) {
            fetchFx.run();
            sender.sendMessage(MarketTexts.adminFetch());
            return true;
        }
        if (args.length == 2 && "status".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MarketTexts.adminStatus(broker.book().escrowMinor(), broker.book().issuedMinor()));
            boolean dbOk = false;
            try {
                dbOk = broker.store().integrityCheck();
            } catch (IOException ignored) {
            }
            sender.sendMessage(
                    MarketTexts.adminStatusExtra(
                            broker.book().inFlightOrders().size(),
                            broker.book().activeFxPending().size(),
                            broker.stuckOrderCount(),
                            dbOk));
            if (sender instanceof Player player) {
                sender.sendMessage(
                        MarketTexts.profitCapStatus(
                                broker.profitCapMinor(player.getUniqueId(), System.currentTimeMillis())));
            }
            return true;
        }
        if (args.length >= 2 && args.length <= 3 && "fx-resume".equalsIgnoreCase(args[1])) {
            return fxResume(sender, args.length == 3 ? args[2] : null);
        }
        if (args.length >= 4 && args.length <= 5 && "fx-publish".equalsIgnoreCase(args[1])) {
            return adminFxPublish(sender, args);
        }
        if (args.length >= 2 && args.length <= 3 && "dividend".equalsIgnoreCase(args[1])) {
            return adminDividend(sender, args);
        }
        if (args.length == 4 && "price".equalsIgnoreCase(args[1])) {
            return adminPrice(sender, args);
        }
        if (args.length >= 3 && "news".equalsIgnoreCase(args[1])) {
            return adminNews(sender, args);
        }
        if (args.length >= 2 && "board".equalsIgnoreCase(args[1])) {
            return adminBoard(sender, args);
        }
        if (args.length >= 2 && "earnings".equalsIgnoreCase(args[1])) {
            return adminEarnings(sender, args);
        }
        if (args.length >= 2 && "perk".equalsIgnoreCase(args[1])) {
            return adminPerk(sender, args);
        }
        if (args.length == 3 && "resume".equalsIgnoreCase(args[1])) {
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            if (!broker.book().clearBandHalt(def.id(), System.currentTimeMillis())) {
                sender.sendMessage(MarketTexts.notHalted());
                return true;
            }
            broker.save();
            broker.notifyChanged();
            sender.sendMessage(MarketTexts.adminResumed(def.name()));
            return true;
        }
        if (args.length == 3 && "band".equalsIgnoreCase(args[1])) {
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            long now = System.currentTimeMillis();
            broker.book().move(def.id(), 100_000, now, MarketDay.dayKey(now), broker.rules());
            MarketBook.Inst inst = broker.book().instrument(def.id());
            if (inst == null || inst.bandHaltUntilMs <= now) {
                sender.sendMessage(MarketTexts.adminBandMiss());
                return true;
            }
            broker.save();
            broker.notifyChanged();
            sender.sendMessage(MarketTexts.adminBand(def.name()));
            return true;
        }
        if (args.length == 3 && "clear".equalsIgnoreCase(args[1])) {
            if (!settings.allowAdminPrice()) {
                sender.sendMessage(MarketTexts.adminOff());
                return true;
            }
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            if (!broker.book().clearAdmin(def.id(), System.currentTimeMillis(), broker.rules())) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            broker.save();
            broker.notifyChanged();
            sender.sendMessage(MarketTexts.adminClear(def.name()));
            return true;
        }
        if (args.length == 4 && "fx".equalsIgnoreCase(args[1])) {
            if (!settings.allowAdminPrice()) {
                sender.sendMessage(MarketTexts.adminOff());
                return true;
            }
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            String token = args[3];
            try {
                MarketMath.scaleRate(token);
            } catch (RuntimeException ex) {
                sender.sendMessage(MarketTexts.adminUsage());
                return true;
            }
            if (!broker.book().adminFx(def.id(), token, System.currentTimeMillis(), broker.rules())) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            broker.save();
            broker.notifyChanged();
            sender.sendMessage(MarketTexts.adminSet(def.name(), token));
            return true;
        }
        sender.sendMessage(MarketTexts.adminUsage());
        sender.sendMessage(MarketTexts.adminFxPublishUsage());
        sender.sendMessage(MarketTexts.adminPriceUsage());
        sender.sendMessage(MarketTexts.adminNewsUsage());
        sender.sendMessage(MarketTexts.adminBoardUsage());
        sender.sendMessage(MarketTexts.adminEarningsUsage());
        sender.sendMessage(MarketTexts.adminPerkUsage());
        sender.sendMessage(MarketTexts.adminResumeUsage());
        sender.sendMessage(MarketTexts.adminFxResumeUsage());
        sender.sendMessage(MarketTexts.adminBandUsage());
        return true;
    }

    private boolean adminFxPublish(CommandSender sender, String[] args) {
        if (!settings.allowAdminPrice()) {
            sender.sendMessage(MarketTexts.adminOff());
            return true;
        }
        MarketCatalog.Def def = MarketCatalog.find(args[2]);
        if (def == null || !MarketCatalog.isFx(def)) {
            sender.sendMessage(MarketTexts.adminFxOnly());
            return true;
        }
        String token = args[3];
        long scaled;
        try {
            scaled =
                    MarketMath.scaleFxRate(
                            token, MarketCatalog.fxMinScaled(def.id()), MarketCatalog.fxMaxScaled(def.id()));
        } catch (RuntimeException ex) {
            sender.sendMessage(MarketTexts.adminFxPublishUsage());
            return true;
        }
        LocalDate obsDate;
        try {
            obsDate = args.length == 5 ? LocalDate.parse(args[4]) : LocalDate.now(MarketDay.ZONE);
        } catch (RuntimeException ex) {
            sender.sendMessage(MarketTexts.adminFxPublishUsage());
            return true;
        }
        long quotedAtMs =
                def.kind() == MarketCatalog.Kind.FX_BOJ
                        ? BojFx.tokyo1700(
                                obsDate.getYear() * 10_000 + obsDate.getMonthValue() * 100 + obsDate.getDayOfMonth())
                        : EcbFx.berlin1600(obsDate);
        FxPrint print = new FxPrint(token, scaled, quotedAtMs, obsDate.toString());
        boolean ok;
        if (adminPublishFx != null) {
            ok = adminPublishFx.test(def.id(), print);
        } else {
            long now = System.currentTimeMillis();
            MarketBook.FxIngestResult res = broker.book().adminPublishFx(def.id(), print, broker.rules(), now);
            broker.save();
            if (res.latest() != null) {
                broker.settleEligibleFxPending(def.id(), res.latest().observationDate(), res.latest().quotedAtMs(), true);
            }
            ok = res.changed() || res.latest() != null;
        }
        if (!ok) {
            sender.sendMessage(MarketTexts.adminFxOnly());
            return true;
        }
        sender.sendMessage(MarketTexts.adminFxPublished(def.name(), token, obsDate.toString()));
        return true;
    }

    private boolean adminDividend(CommandSender sender, String[] args) {
        if (!settings.allowAdminPrice()) {
            sender.sendMessage(MarketTexts.adminOff());
            return true;
        }
        String dayKey;
        if (args.length == 3) {
            try {
                dayKey = LocalDate.parse(args[2]).toString();
            } catch (RuntimeException ex) {
                sender.sendMessage("使い方: /kabu admin dividend [yyyy-MM-dd]");
                return true;
            }
        } else {
            dayKey = MarketDay.dayKey(System.currentTimeMillis());
        }
        MarketBroker.DividendBatchResult res = broker.distributeDailyDividends(dayKey);
        sender.sendMessage(MarketTexts.adminDividendDone(dayKey, res.players(), res.totalMinor()));
        return true;
    }

    private boolean adminPrice(CommandSender sender, String[] args) {
        if (!settings.allowAdminPrice()) {
            sender.sendMessage(MarketTexts.adminOff());
            return true;
        }
        MarketCatalog.Def def = MarketCatalog.find(args[2]);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            sender.sendMessage(MarketTexts.adminFictionOnly());
            return true;
        }
        Long targetIndex = parseTargetIndex(args[3], broker.rules().baseUnitMinor());
        if (targetIndex == null) {
            sender.sendMessage(MarketTexts.adminPriceUsage());
            return true;
        }
        MarketBook.MoveAlert alert;
        if (adminSetPrice != null) {
            alert = adminSetPrice.apply(def.id(), targetIndex);
        } else {
            long now = System.currentTimeMillis();
            String day = MarketDay.dayKey(now);
            alert = broker.book().adminSetFictionPrice(def.id(), targetIndex, now, day, broker.rules());
            if (alert != null) {
                broker.save();
                if (broker.rules().newsMoveThresholdBps() > 0
                        && Math.abs(alert.deltaBps()) >= broker.rules().newsMoveThresholdBps()) {
                    broker.publishMoveAlert(alert);
                }
                broker.processLimitOrders();
            }
        }
        if (alert == null) {
            sender.sendMessage(MarketTexts.adminPriceUsage());
            return true;
        }
        long unitMinor = MarketMath.unitMinor(broker.rules().baseUnitMinor(), alert.newIndex());
        sender.sendMessage(MarketTexts.adminPriceSet(def.name(), unitMinor));
        return true;
    }

    private boolean adminNews(CommandSender sender, String[] args) {
        StringBuilder raw = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            if (i > 2) {
                raw.append(' ');
            }
            raw.append(args[i]);
        }
        String joined = raw.toString().trim();
        if (joined.isEmpty()) {
            sender.sendMessage(MarketTexts.adminNewsUsage());
            return true;
        }
        String headline;
        String detail;
        int bar = joined.indexOf('|');
        if (bar >= 0) {
            headline = joined.substring(0, bar).trim();
            detail = joined.substring(bar + 1).trim();
        } else {
            headline = joined;
            detail = "";
        }
        if (headline.isEmpty()) {
            sender.sendMessage(MarketTexts.adminNewsUsage());
            return true;
        }
        broker.publishNews(MarketNews.Category.BULLETIN, "", MarketNews.Severity.INFO, headline, detail, 0);
        sender.sendMessage(MarketTexts.adminNewsPublished(headline));
        return true;
    }

    private boolean board(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (boardManager == null) {
            player.sendMessage(MarketTexts.economy());
            return true;
        }
        if (args.length == 1 || "help".equalsIgnoreCase(args[1])) {
            player.sendMessage("=== 壁掛けリアルタイム株価ボード ===");
            player.sendMessage(MarketTexts.boardUsage());
            StringBuilder prices = new StringBuilder("価格（100% SINK）: ");
            MarketBoardSize[] allSizes = MarketBoardSize.values();
            for (int i = 0; i < allSizes.length; i++) {
                if (i > 0) {
                    prices.append(" / ");
                }
                prices.append(allSizes[i].token())
                        .append(" ")
                        .append(MarketMath.formatMinor(settings.boardPriceMinor(allSizes[i])));
            }
            player.sendMessage(prices.toString());
            player.sendMessage(
                    "購入は2段階です: /kabu board buy <サイズ> [銘柄|auto] で見積IDを取得し、/kabu board buy <サイズ> [銘柄] confirm <見積ID> で確定してください（決済後は /fugu claim で受け取り）");
            player.sendMessage("設置上限: " + settings.boardMaxPerPlayer() + "枚（現在 " + boardManager.countBoardsOwnedBy(player.getUniqueId()) + "枚）");
            return true;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        if ("buy".equals(sub)) {
            // B-238 two-step purchase:
            //   /kabu board buy <size> [symbol|auto]                    -> durable quote (Step 1)
            //   /kabu board buy <size> [symbol|auto] confirm <quoteId>  -> commit (Step 2)
            if (args.length < 3 || args.length > 6) {
                player.sendMessage(
                        "使い方: /kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄|auto]（見積発行）/ confirm <見積ID>（購入確定）");
                return true;
            }
            MarketBoardSize size = MarketBoardSize.parse(args[2]);
            if (size == null) {
                player.sendMessage("指定できるサイズ: 1x1 / 2x2 / 4x4 / 6x2 / 2x6");
                return true;
            }
            int confirmIndex = -1;
            for (int i = 3; i < args.length; i++) {
                if ("confirm".equalsIgnoreCase(args[i])) {
                    confirmIndex = i;
                    break;
                }
            }
            if (confirmIndex >= 0) {
                if (confirmIndex != args.length - 2 || confirmIndex < 3 || confirmIndex > 4) {
                    player.sendMessage(
                            "使い方: /kabu board buy <サイズ> [銘柄] confirm <見積ID>");
                    return true;
                }
                String symbol = confirmIndex == 4 ? args[3] : null;
                boardManager.confirmBoardQuoteFromCommand(player, size, args[confirmIndex + 1], symbol);
                return true;
            }
            if (args.length > 4) {
                player.sendMessage(
                        "使い方: /kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄|auto]");
                return true;
            }
            boardManager.requestBoardQuoteFromCommand(
                    player, size, args.length == 4 ? args[3] : null);
            return true;
        }
        if ("list".equals(sub)) {
            List<MarketBoardGeometry.BoardRecord> mine = boardManager.listBoardsForOwner(player.getUniqueId());
            if (mine.isEmpty()) {
                player.sendMessage("設置中の株価ボードはありません（/kabu board buy <サイズ> で購入）");
                return true;
            }
            player.sendMessage("=== 設置中の株価ボード（" + mine.size() + "枚） ===");
            for (MarketBoardGeometry.BoardRecord b : mine) {
                String inst = b.autoCycle() || b.instrument().isBlank() ? "AUTO" : b.instrument();
                player.sendMessage(
                        "["
                                + b.shortId()
                                + "] "
                                + b.size().token()
                                + " "
                                + inst
                                + " ("
                                + b.timeframe()
                                + "/"
                                + b.chartStyle()
                                + ") @ "
                                + b.world()
                                + " "
                                + b.originX()
                                + ","
                                + b.originY()
                                + ","
                                + b.originZ()
                                + " "
                                + b.facing().name());
            }
            return true;
        }
        if ("set".equals(sub)) {
            boolean adminOverride = player.hasPermission("fugu.market.admin");
            if (args.length == 3) {
                boardManager.updateBoardSetting(player, "near", args[2], adminOverride);
                return true;
            }
            if (args.length == 4) {
                boardManager.updateBoardSetting(player, args[2], args[3], adminOverride);
                return true;
            }
            player.sendMessage("使い方: /kabu board set <ID|near> <銘柄|auto|10m|1h|1d|candle|line>");
            return true;
        }
        if ("remove".equals(sub)) {
            boolean adminOverride = player.hasPermission("fugu.market.admin");
            String target = args.length >= 3 ? args[2] : "near";
            boardManager.removeBoardCommand(player, target, adminOverride);
            return true;
        }
        player.sendMessage(MarketTexts.boardUsage());
        return true;
    }

    private boolean adminBoard(CommandSender sender, String[] args) {
        if (boardManager == null) {
            sender.sendMessage(MarketTexts.economy());
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage(MarketTexts.adminBoardUsage());
            return true;
        }
        String sub = args[2].toLowerCase(Locale.ROOT);
        if ("give".equals(sub)) {
            if (args.length < 5 || args.length > 6) {
                sender.sendMessage("使い方: /kabu admin board give <player> <1x1|2x2|4x4|6x2|2x6> [銘柄|auto]");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[3]);
            if (target == null) {
                target = Bukkit.getPlayer(args[3]);
            }
            if (target == null) {
                sender.sendMessage("プレイヤーが見つかりません: " + args[3]);
                return true;
            }
            MarketBoardSize size = MarketBoardSize.parse(args[4]);
            if (size == null) {
                sender.sendMessage("指定できるサイズ: 1x1 / 2x2 / 4x4 / 6x2 / 2x6");
                return true;
            }
            boardManager.giveBoard(sender, target, size, args.length == 6 ? args[5] : null);
            return true;
        }
        if ("list".equals(sub)) {
            List<MarketBoardGeometry.BoardRecord> all = boardManager.listBoards();
            if (all.isEmpty()) {
                sender.sendMessage("設置中の株価ボードは0枚です");
                return true;
            }
            sender.sendMessage("=== 全株価ボード（" + all.size() + "枚） ===");
            for (MarketBoardGeometry.BoardRecord b : all) {
                OfflinePlayer owner = Bukkit.getOfflinePlayer(b.owner());
                String ownerName = owner.getName() != null ? owner.getName() : b.owner().toString().substring(0, 8);
                String inst = b.autoCycle() || b.instrument().isBlank() ? "AUTO" : b.instrument();
                sender.sendMessage(
                        "["
                                + b.shortId()
                                + "] "
                                + b.size().token()
                                + " "
                                + inst
                                + " owner="
                                + ownerName
                                + " @ "
                                + b.world()
                                + " "
                                + b.originX()
                                + ","
                                + b.originY()
                                + ","
                                + b.originZ()
                                + " "
                                + b.facing().name());
            }
            return true;
        }
        if ("remove".equals(sub)) {
            String target = args.length >= 4 ? args[3] : "near";
            boardManager.removeBoardCommand(sender, target, true);
            return true;
        }
        if ("refresh".equals(sub)) {
            int n = boardManager.refreshAllNow();
            sender.sendMessage("株価ボード " + n + "枚の再描画を開始しました");
            return true;
        }
        sender.sendMessage(MarketTexts.adminBoardUsage());
        return true;
    }

    private boolean perk(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length == 1) {
            gui.openPerks(player);
            return true;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        if ("list".equals(sub)) {
            long now = System.currentTimeMillis();
            String dayKey = MarketDay.dayKey(now);
            MarketRules rules = broker.rules();
            MarketRanking.Snapshot ranking = broker.rankingSnapshot();
            Set<String> claimed = Set.of();
            int stamps = 0;
            try {
                claimed = broker.store().listPerkClaimsForPlayerOnDay(player.getUniqueId(), dayKey);
                stamps = broker.store().countPerkClaimsForPlayer(player.getUniqueId());
            } catch (IOException ignored) {
            }
            player.sendMessage("=== " + MarketTexts.perksTitle() + "（累計スタンプ " + stamps + "回） ===");
            for (MarketPerks.PerkDef def : MarketPerks.all()) {
                boolean done = claimed.contains(def.instrumentId());
                MarketPerks.Eligibility ev =
                        MarketPerks.evaluate(player.getUniqueId(), def.instrumentId(), broker.book(), rules, ranking, done, now);
                String status = ev.eligible()
                        ? "[受取可: " + ev.tier().label() + "] "
                                + def.summarizeEffects(ev.tier())
                        : "[" + MarketTexts.perkRefuse(ev, rules) + "]";
                player.sendMessage(def.companyName() + "(" + def.instrumentId() + ") 「" + def.perkTitle() + "」 " + status);
            }
            player.sendMessage("/kabu perk claim <銘柄> で即時発動できます");
            return true;
        }
        if ("claim".equals(sub)) {
            if (args.length != 3) {
                player.sendMessage(MarketTexts.perkUsage());
                return true;
            }
            broker.claimShareholderPerk(player, args[2]);
            return true;
        }
        if (args.length == 2) {
            broker.claimShareholderPerk(player, args[1]);
            return true;
        }
        player.sendMessage(MarketTexts.perkUsage());
        return true;
    }

    private boolean rank(CommandSender sender, String[] args) {
        if (sender instanceof Player player) {
            if (!player.hasPermission("fugu.market.use")) {
                player.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (args.length == 1) {
                gui.openRanking(player);
                return true;
            }
        }
        MarketRanking.Snapshot ranking = broker.rankingSnapshot();
        sender.sendMessage("=== " + MarketTexts.rankingTitle() + " ===");
        if (ranking.investors().isEmpty()) {
            sender.sendMessage("まだ保有中の投資家がいません");
        } else {
            sender.sendMessage("[総資産ランキング Top10]");
            int limit = Math.min(10, ranking.investors().size());
            for (int i = 0; i < limit; i++) {
                MarketRanking.InvestorEntry e = ranking.investors().get(i);
                String crownPart = e.topHolderCount() > 0 ? " [👑" + e.topHolderCount() + "社]" : "";
                sender.sendMessage(
                        "#"
                                + e.rank()
                                + " "
                                + broker.playerDisplayName(e.player())
                                + "  評価 "
                                + MarketMath.formatMinor(e.totalValuationMinor())
                                + "（"
                                + MarketMath.formatSignedMinor(e.totalPnlMinor())
                                + "）"
                                + crownPart);
            }
            if (sender instanceof Player player) {
                MarketRanking.InvestorEntry me = ranking.investorOf(player.getUniqueId());
                if (me != null && me.rank() > 10) {
                    sender.sendMessage(
                            "あなた: #"
                                    + me.rank()
                                    + "  評価 "
                                    + MarketMath.formatMinor(me.totalValuationMinor())
                                    + "（"
                                    + MarketMath.formatSignedMinor(me.totalPnlMinor())
                                    + "）");
                }
            }
        }
        sender.sendMessage("[各社 筆頭株主（基準額 " + MarketMath.formatMinor(broker.rules().perkTier1Minor()) + "〜）]");
        for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
            MarketRanking.TopHolderEntry crown = ranking.topHolderOf(def.id());
            String holder = crown == null
                    ? "空席"
                    : "👑 " + broker.playerDisplayName(crown.player()) + "（" + MarketMath.formatMinor(crown.valuationMinor()) + "）";
            sender.sendMessage("  " + def.name() + "(" + def.id() + "): " + holder);
        }
        return true;
    }

    private boolean earnings(CommandSender sender, String[] args) {
        if (sender instanceof Player player) {
            if (!player.hasPermission("fugu.market.use")) {
                player.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (args.length == 1) {
                gui.openEarnings(player);
                return true;
            }
        }
        MarketRules rules = broker.rules();
        MarketEarnings.State es = broker.book().earningsState();
        sender.sendMessage("=== " + MarketTexts.earningsTitle() + " ===");
        if (!rules.earningsEnabled()) {
            sender.sendMessage("定期決算は現在停止中です");
        } else if (es.hasActivePreview()) {
            MarketCatalog.Def def = MarketCatalog.find(es.previewInstrument);
            String name = def == null ? es.previewInstrument : def.name();
            String outlook = es.previewOutlook == null ? "堅調観測" : es.previewOutlook.label();
            sender.sendMessage("★ 決算予告中: " + name + "（" + outlook + " / 確定まであと " + es.previewTicksLeft + " tick）");
        } else {
            String nextId = MarketEarnings.nextScheduledInstrument(es);
            MarketCatalog.Def def = MarketCatalog.find(nextId);
            int waitTicks = es.ticksUntilNextPreview < 0 ? MarketEarnings.initialWaitTicks(rules) : es.ticksUntilNextPreview;
            sender.sendMessage("次回決算予定: " + (def == null ? nextId : def.name()) + "（予告まであと約 " + waitTicks + " tick）");
        }
        try {
            List<MarketEarnings.HistoryRecord> recent = broker.store().listRecentEarnings(8);
            if (recent.isEmpty()) {
                sender.sendMessage("まだ決算発表の履歴はありません");
            } else {
                sender.sendMessage("直近の決算実績:");
                for (MarketEarnings.HistoryRecord rec : recent) {
                    String divPart = rec.specialDividendPlayers() > 0
                            ? " / 特別配当 " + rec.specialDividendPlayers() + "名・計 " + MarketMath.formatMinor(rec.specialDividendMinor())
                            : "";
                    sender.sendMessage(
                            "  "
                                    + FxSchedule.formatJstShort(rec.announcedAtMs())
                                    + " "
                                    + rec.headline()
                                    + divPart);
                }
            }
        } catch (IOException ex) {
            sender.sendMessage(MarketTexts.economy());
        }
        return true;
    }

    private boolean adminEarnings(CommandSender sender, String[] args) {
        if (!settings.allowAdminPrice()) {
            sender.sendMessage(MarketTexts.adminOff());
            return true;
        }
        if (args.length < 4) {
            sender.sendMessage(MarketTexts.adminEarningsUsage());
            return true;
        }
        String action = args[2].toLowerCase(Locale.ROOT);
        MarketCatalog.Def def = MarketCatalog.find(args[3]);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            sender.sendMessage(MarketTexts.adminFictionOnly());
            return true;
        }
        if ("preview".equals(action) && args.length == 4) {
            MarketEarnings.StepOutcome out;
            if (adminPreviewEarnings != null) {
                out = adminPreviewEarnings.apply(def.id());
            } else {
                out = broker.book().adminStartEarningsPreview(def.id(), broker.rules());
                if (out.kind() != MarketEarnings.OutcomeKind.NONE) {
                    broker.save();
                    broker.handleEarningsOutcome(out, MarketDay.dayKey(System.currentTimeMillis()));
                }
            }
            if (out.kind() == MarketEarnings.OutcomeKind.NONE) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            sender.sendMessage("決算予告を発行した: " + out.headline());
            return true;
        }
        if ("announce".equals(action) && (args.length == 4 || args.length == 5)) {
            MarketEarnings.Grade forced = null;
            if (args.length == 5) {
                forced = MarketEarnings.Grade.parse(args[4]);
                if (forced == null) {
                    sender.sendMessage(MarketTexts.adminEarningsUsage());
                    return true;
                }
            }
            MarketEarnings.StepOutcome out;
            if (adminAnnounceEarnings != null) {
                out = adminAnnounceEarnings.apply(def.id(), forced);
            } else {
                long now = System.currentTimeMillis();
                String day = MarketDay.dayKey(now);
                out = broker.book().adminAnnounceEarnings(def.id(), forced, now, day, broker.rules());
                if (out.kind() != MarketEarnings.OutcomeKind.NONE) {
                    broker.save();
                    broker.handleEarningsOutcome(out, day);
                    broker.processLimitOrders();
                }
            }
            if (out.kind() == MarketEarnings.OutcomeKind.NONE) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            sender.sendMessage("決算発表を実施した: " + out.headline());
            return true;
        }
        sender.sendMessage(MarketTexts.adminEarningsUsage());
        return true;
    }

    private boolean adminPerk(CommandSender sender, String[] args) {
        if (!settings.allowAdminPrice()) {
            sender.sendMessage(MarketTexts.adminOff());
            return true;
        }
        if (args.length != 4 || !"reset".equalsIgnoreCase(args[2])) {
            sender.sendMessage(MarketTexts.adminPerkUsage());
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[3]);
        if (target == null) {
            target = Bukkit.getPlayer(args[3]);
        }
        if (target == null) {
            sender.sendMessage("プレイヤーが見つかりません: " + args[3]);
            return true;
        }
        String dayKey = MarketDay.dayKey(System.currentTimeMillis());
        try {
            int deleted = broker.store().deletePerkClaimsForPlayerOnDay(target.getUniqueId(), dayKey);
            sender.sendMessage(target.getName() + " の当日株主優待受取履歴をリセットしました（" + deleted + "件）");
        } catch (IOException ex) {
            sender.sendMessage(MarketTexts.economy());
        }
        return true;
    }

    private boolean fxResume(CommandSender sender, String rawTarget) {
        long now = System.currentTimeMillis();
        if (rawTarget != null) {
            MarketCatalog.Def def = MarketCatalog.find(rawTarget);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            if (!broker.book().clearFxHalt(def.id(), now, broker.rules())) {
                sender.sendMessage(MarketTexts.notHalted());
                return true;
            }
            broker.save();
            MarketBook.Inst inst = broker.book().instrument(def.id());
            if (inst != null && !inst.admin && inst.lastRealObservationDate != null && !inst.lastRealObservationDate.isBlank()) {
                broker.settleEligibleFxPending(def.id(), inst.lastRealObservationDate, inst.lastRealQuotedAt, false);
            }
            sender.sendMessage(MarketTexts.adminResumed(def.name()));
            return true;
        }
        boolean any = false;
        for (MarketCatalog.Def def : MarketCatalog.fxDefs()) {
            if (broker.book().clearFxHalt(def.id(), now, broker.rules())) {
                any = true;
                sender.sendMessage(MarketTexts.adminResumed(def.name()));
            }
        }
        if (!any) {
            sender.sendMessage(MarketTexts.notHalted());
        } else {
            broker.save();
            for (MarketCatalog.Def def : MarketCatalog.fxDefs()) {
                MarketBook.Inst inst = broker.book().instrument(def.id());
                if (inst != null && !inst.admin && !inst.halted && inst.lastRealObservationDate != null && !inst.lastRealObservationDate.isBlank()) {
                    broker.settleEligibleFxPending(def.id(), inst.lastRealObservationDate, inst.lastRealQuotedAt, false);
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender.hasPermission("fugu.market.admin"), args);
    }

    static List<String> complete(boolean admin, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            add(out, args[0], "help", "buy", "sell", "limit", "stop", "portfolio", "pending", "cancel", "history", "news", "notify", "dividend", "classic", "board", "perk", "rank", "earnings");
            if (admin) {
                add(out, args[0], "admin", "fx-resume");
            }
            return out;
        }
        if ("board".equalsIgnoreCase(args[0])) {
            if (args.length == 2) {
                add(out, args[1], "buy", "list", "set", "remove", "help");
                return out;
            }
            if (args.length == 3 && "buy".equalsIgnoreCase(args[1])) {
                for (String tok : MarketBoardSize.TOKENS) {
                    add(out, args[2], tok);
                }
                return out;
            }
            if (args.length == 4 && "buy".equalsIgnoreCase(args[1])) {
                add(out, args[3], "auto", "confirm");
                for (MarketCatalog.Def def : MarketCatalog.ALL) {
                    add(out, args[3], def.id());
                }
                return out;
            }
            if (args.length == 5 && "buy".equalsIgnoreCase(args[1])) {
                add(out, args[4], "confirm");
                return out;
            }
            if (args.length == 3 && ("set".equalsIgnoreCase(args[1]) || "remove".equalsIgnoreCase(args[1]))) {
                add(out, args[2], "near");
                return out;
            }
            if (args.length == 4 && "set".equalsIgnoreCase(args[1])) {
                add(out, args[3], "auto", "10m", "1h", "1d", "candle", "line");
                for (MarketCatalog.Def def : MarketCatalog.ALL) {
                    add(out, args[3], def.id());
                }
                return out;
            }
            return out;
        }
        if (args.length == 2 && "news".equalsIgnoreCase(args[0])) {
            add(out, args[1], "list", "notify");
            return out;
        }
        if (args.length == 3 && "news".equalsIgnoreCase(args[0]) && "notify".equalsIgnoreCase(args[1])) {
            add(out, args[2], "on", "off");
            return out;
        }
        if (args.length == 2 && "notify".equalsIgnoreCase(args[0])) {
            add(out, args[1], "on", "off");
            return out;
        }
        if (args.length == 2 && "limit".equalsIgnoreCase(args[0])) {
            add(out, args[1], "buy", "sell", "list", "cancel");
            return out;
        }
        if (args.length == 2 && "stop".equalsIgnoreCase(args[0])) {
            add(out, args[1], "sell");
            return out;
        }
        if (args.length == 3
                && ("limit".equalsIgnoreCase(args[0]) || "stop".equalsIgnoreCase(args[0]))
                && ("buy".equalsIgnoreCase(args[1]) || "sell".equalsIgnoreCase(args[1]) || "cancel".equalsIgnoreCase(args[1]))) {
            for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
                add(out, args[2], def.id());
            }
            return out;
        }
        if (args.length == 2 && "fx-resume".equalsIgnoreCase(args[0]) && admin) {
            addFxIds(out, args[1]);
            return out;
        }
        if (args.length == 2
                && ("buy".equalsIgnoreCase(args[0])
                        || "sell".equalsIgnoreCase(args[0])
                        || "history".equalsIgnoreCase(args[0]))) {
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                add(out, args[1], def.id());
            }
            return out;
        }
        if (args.length == 2 && "cancel".equalsIgnoreCase(args[0])) {
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                add(out, args[1], def.id());
            }
            return out;
        }
        if ("perk".equalsIgnoreCase(args[0]) || "perks".equalsIgnoreCase(args[0])) {
            if (args.length == 2) {
                add(out, args[1], "list", "claim");
                for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
                    add(out, args[1], def.id());
                }
                return out;
            }
            if (args.length == 3 && "claim".equalsIgnoreCase(args[1])) {
                for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
                    add(out, args[2], def.id());
                }
                return out;
            }
            return out;
        }
        if (args.length == 2
                && ("rank".equalsIgnoreCase(args[0])
                        || "ranking".equalsIgnoreCase(args[0])
                        || "earnings".equalsIgnoreCase(args[0])
                        || "kessan".equalsIgnoreCase(args[0]))) {
            add(out, args[1], "list");
            return out;
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0]) && admin) {
            add(out, args[1], "fx", "fx-publish", "price", "dividend", "news", "board", "earnings", "perk", "clear", "tick", "status", "fetch", "resume", "fx-resume", "band");
            return out;
        }
        if (admin && "admin".equalsIgnoreCase(args[0]) && "earnings".equalsIgnoreCase(args[1])) {
            if (args.length == 3) {
                add(out, args[2], "preview", "announce");
                return out;
            }
            if (args.length == 4) {
                for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
                    add(out, args[3], def.id());
                }
                return out;
            }
            if (args.length == 5 && "announce".equalsIgnoreCase(args[2])) {
                add(out, args[4], "beat_big", "beat", "inline", "miss");
                return out;
            }
            return out;
        }
        if (admin && "admin".equalsIgnoreCase(args[0]) && "perk".equalsIgnoreCase(args[1])) {
            if (args.length == 3) {
                add(out, args[2], "reset");
            }
            return out;
        }
        if (admin && "admin".equalsIgnoreCase(args[0]) && args.length >= 3 && "board".equalsIgnoreCase(args[1])) {
            if (args.length == 3) {
                add(out, args[2], "give", "list", "remove", "refresh");
                return out;
            }
            if (args.length == 5 && "give".equalsIgnoreCase(args[2])) {
                for (String tok : MarketBoardSize.TOKENS) {
                    add(out, args[4], tok);
                }
                return out;
            }
            if (args.length == 6 && "give".equalsIgnoreCase(args[2])) {
                add(out, args[5], "auto");
                for (MarketCatalog.Def def : MarketCatalog.ALL) {
                    add(out, args[5], def.id());
                }
                return out;
            }
            return out;
        }
        if (args.length == 3
                && "admin".equalsIgnoreCase(args[0])
                && admin
                && ("fx".equalsIgnoreCase(args[1])
                        || "fx-publish".equalsIgnoreCase(args[1])
                        || "clear".equalsIgnoreCase(args[1])
                        || "fx-resume".equalsIgnoreCase(args[1]))) {
            addFxIds(out, args[2]);
        }
        if (args.length == 3
                && "admin".equalsIgnoreCase(args[0])
                && ("resume".equalsIgnoreCase(args[1]) || "band".equalsIgnoreCase(args[1]) || "price".equalsIgnoreCase(args[1]))
                && admin) {
            for (MarketCatalog.Def def : MarketCatalog.fictionDefs()) {
                add(out, args[2], def.id());
            }
        }
        return out;
    }

    private static void addFxIds(List<String> out, String typed) {
        for (MarketCatalog.Def def : MarketCatalog.fxDefs()) {
            add(out, typed, def.id());
        }
    }

    static Long parseTargetIndex(String raw, long baseUnitMinor) {
        if (raw == null || baseUnitMinor <= 0) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.matches("[0-9]+(\\.[0-9]{1,2})?")) {
            return null;
        }
        try {
            BigDecimal coins = new BigDecimal(trimmed);
            if (coins.compareTo(BigDecimal.ZERO) <= 0) {
                return null;
            }
            BigDecimal minor = coins.multiply(BigDecimal.valueOf(MarketMath.MINOR_PER_COIN));
            BigDecimal idx = minor
                    .multiply(BigDecimal.valueOf(MarketMath.INDEX_SCALE))
                    .divide(BigDecimal.valueOf(baseUnitMinor), 0, RoundingMode.HALF_UP);
            long val = idx.longValueExact();
            return val > 0 ? val : null;
        } catch (ArithmeticException | NumberFormatException ex) {
            return null;
        }
    }

    private static Long parseCoins(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]*")) {
            return null;
        }
        try {
            long coins = Long.parseLong(raw);
            return coins > 0 ? coins : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void add(List<String> out, String typed, String... options) {
        String prefix = typed == null ? "" : typed.toLowerCase(Locale.ROOT);
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(option);
            }
        }
    }
}
