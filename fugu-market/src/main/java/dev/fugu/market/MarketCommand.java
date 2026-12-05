package dev.fugu.market;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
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

    public MarketCommand(
            MarketBroker broker, MarketGui gui, MarketSettings settings, Runnable tick, Runnable fetchFx) {
        this(broker, gui, settings, tick, fetchFx, null);
    }

    public MarketCommand(
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            Runnable tick,
            Runnable fetchFx,
            BiPredicate<String, FxPrint> adminPublishFx) {
        this.broker = broker;
        this.gui = gui;
        this.settings = settings;
        this.tick = tick;
        this.fetchFx = fetchFx;
        this.adminPublishFx = adminPublishFx;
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
            gui.openList(player);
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
        if (!pendingList.isEmpty()) {
            player.sendMessage("為替の予約注文: " + pendingList.size() + "件（/kabu pending で確認）");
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
        List<MarketBook.FxPending> list = broker.book().openFxPendingForPlayer(player.getUniqueId());
        if (list.isEmpty()) {
            player.sendMessage(MarketTexts.noPendingOrders());
            return true;
        }
        player.sendMessage("=== " + MarketTexts.pendingTitle() + " ===");
        for (MarketBook.FxPending p : list) {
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
        player.sendMessage("締切前なら /kabu cancel <銘柄またはID> で取り消せます");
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
        broker.cancelFxPending(player, args[1]);
        return true;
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
            sender.sendMessage(MarketTexts.adminSet(def.name(), token));
            return true;
        }
        sender.sendMessage(MarketTexts.adminUsage());
        sender.sendMessage(MarketTexts.adminFxPublishUsage());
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
            add(out, args[0], "help", "buy", "sell", "portfolio", "pending", "cancel", "history");
            if (admin) {
                add(out, args[0], "admin", "fx-resume");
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
            addFxIds(out, args[1]);
            return out;
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0]) && admin) {
            add(out, args[1], "fx", "fx-publish", "clear", "tick", "status", "fetch", "resume", "fx-resume", "band");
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
                && ("resume".equalsIgnoreCase(args[1]) || "band".equalsIgnoreCase(args[1]))
                && admin) {
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                if (def.kind() == MarketCatalog.Kind.FICTION) {
                    add(out, args[2], def.id());
                }
            }
        }
        return out;
    }

    private static void addFxIds(List<String> out, String typed) {
        for (MarketCatalog.Def def : MarketCatalog.fxDefs()) {
            add(out, typed, def.id());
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
