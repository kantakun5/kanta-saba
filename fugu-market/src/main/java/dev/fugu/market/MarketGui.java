package dev.fugu.market;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class MarketGui {
    // Keep slots 0..9 unchanged (FUGU stays at index 2 -> slot 12); EURUSD uses slot 15.
    static final int[] LIST_SLOTS = {10, 11, 12, 13, 14, 19, 20, 21, 22, 23, 15};
    static final int[] SUB_SLOTS = {10, 11, 12, 13, 14, 15, 16};
    static final int[] NEWS_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
    static final int LIST_NEWS = 47;
    static final int LIST_PORTFOLIO = 48;
    static final int LIST_PENDING = 49;
    static final int LIST_HISTORY = 50;
    static final int LIST_NOTIFY = 51;
    static final int NEWS_BACK = 27;
    static final int NEWS_TOGGLE = 35;
    static final int DETAIL_ICON = 4;
    static final int BUY_CUSTOM = 10;
    static final int BUY_100 = 11;
    static final int BUY_1000 = 12;
    static final int SELL_100 = 14;
    static final int SELL_1000 = 15;
    static final int SELL_CUSTOM = 16;
    static final int BACK = 18;
    static final int CONFIRM_INFO = 11;
    static final int CONFIRM_YES = 13;
    static final int CONFIRM_NO = 15;

    private final MarketBroker broker;

    public MarketGui(MarketBroker broker) {
        this.broker = broker;
    }

    public void openList(Player player) {
        broker.refreshExpiredFxHalts();
        Holder holder = new Holder(View.LIST);
        Inventory inventory = Bukkit.createInventory(holder, 54, title(MarketTexts.listTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 54);
        long cap = profitCap(player);
        inventory.setItem(
                4,
                item(Material.BOOK, MarketTexts.listHint(), List.of(MarketTexts.help3(), MarketTexts.profitCapStatus(cap))));
        int i = 0;
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (i >= LIST_SLOTS.length) {
                break;
            }
            inventory.setItem(LIST_SLOTS[i], instrumentIcon(player, def, cap));
            i++;
        }
        List<MarketBook.Pos> positions = broker.book().positionsOf(player.getUniqueId());
        long totalCost = 0L;
        long totalVal = 0L;
        long base = broker.rules().baseUnitMinor();
        for (MarketBook.Pos pos : positions) {
            MarketBook.Inst inst = broker.book().instrument(pos.instrument);
            long val = (inst != null && inst.index > 0)
                    ? MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index)
                    : pos.costMinor;
            totalCost += pos.costMinor;
            totalVal += val;
        }
        List<String> portLore = new ArrayList<>();
        portLore.add("保有銘柄  " + positions.size() + "件");
        if (!positions.isEmpty()) {
            portLore.add(MarketTexts.positionValuation(totalVal, totalVal - totalCost));
        }
        inventory.setItem(LIST_PORTFOLIO, item(Material.CHEST, MarketTexts.portfolioTitle(), portLore));

        boolean notifyOn = broker.isNewsNotifyEnabled(player.getUniqueId());
        List<String> newsLore = new ArrayList<>();
        try {
            List<MarketNews.Entry> latestNews = broker.store().listRecentNews(1);
            if (!latestNews.isEmpty()) {
                newsLore.add("最新: " + latestNews.get(0).headline());
            } else {
                newsLore.add(MarketTexts.newsEmpty());
            }
        } catch (IOException ignored) {
            newsLore.add("市場の動きを確認");
        }
        newsLore.add("相場局面: " + broker.book().regime().label());
        inventory.setItem(LIST_NEWS, item(Material.PAPER, MarketTexts.newsTitle(), newsLore));

        int fxPendingCount = broker.book().openFxPendingForPlayer(player.getUniqueId()).size();
        int limitCount = broker.book().openLimitOrdersForPlayer(player.getUniqueId()).size();
        inventory.setItem(
                LIST_PENDING,
                item(
                        Material.CLOCK,
                        MarketTexts.pendingTitle(),
                        List.of(
                                "為替予約 " + fxPendingCount + "件 / 指値 " + limitCount + "件",
                                "クリックで一覧・取消")));
        inventory.setItem(
                LIST_HISTORY,
                item(Material.WRITABLE_BOOK, MarketTexts.historyTitle(), List.of("直近の約定を確認")));
        inventory.setItem(
                LIST_NOTIFY,
                item(
                        notifyOn ? Material.BELL : Material.GRAY_DYE,
                        MarketTexts.newsNotifyLabel(notifyOn),
                        List.of("クリックで市場NEWS速報を切替", "（既定は OFF）")));
        player.openInventory(inventory);
    }

    public void openDetail(Player player, String instrumentId) {
        broker.refreshExpiredFxHalts();
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        MarketBook.Inst inst = broker.book().instrument(instrumentId);
        if (def == null || inst == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
            return;
        }
        Holder holder = new Holder(View.DETAIL);
        holder.instrumentId = def.id();
        Inventory inventory = Bukkit.createInventory(holder, 27, title(def.name()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        long cap = profitCap(player);
        inventory.setItem(DETAIL_ICON, instrumentIcon(player, def, cap));
        inventory.setItem(BUY_CUSTOM, item(Material.OAK_SIGN, MarketTexts.buyCustom(), List.of("チャットに整数", "cancel で戻る")));
        inventory.setItem(BUY_100, item(Material.LIME_DYE, MarketTexts.buy(10_000L), List.of()));
        inventory.setItem(BUY_1000, item(Material.LIME_DYE, MarketTexts.buy(100_000L), List.of()));
        inventory.setItem(SELL_100, item(Material.RED_DYE, MarketTexts.sell(10_000L), List.of()));
        inventory.setItem(SELL_1000, item(Material.RED_DYE, MarketTexts.sell(100_000L), List.of()));
        inventory.setItem(SELL_CUSTOM, item(Material.OAK_SIGN, MarketTexts.sellCustom(), List.of("チャットに整数", "cancel で戻る")));
        inventory.setItem(BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openConfirm(Player player, String instrumentId, MarketBook.Side side, long coins) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        MarketBook.Inst inst = broker.book().instrument(instrumentId);
        if (def == null || inst == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
            return;
        }
        long amountMinor;
        try {
            amountMinor = MarketMath.coinsToMinor(coins);
        } catch (ArithmeticException ex) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return;
        }
        boolean fxCutoff = broker.book().usesFxCutoff(inst, broker.rules());
        long notional =
                side == MarketBook.Side.BUY
                        ? amountMinor
                        : previewProceeds(player, inst, amountMinor);
        long fee = notional <= 0 ? 0L : MarketMath.feeMinor(notional, broker.rules().feeBps());
        Holder holder = new Holder(View.CONFIRM);
        holder.instrumentId = def.id();
        holder.side = side;
        holder.coins = coins;
        holder.generation = inst.generation;
        Inventory inventory = Bukkit.createInventory(holder, 27, title(MarketTexts.confirmTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        String action =
                side == MarketBook.Side.BUY ? MarketTexts.confirmBuy(amountMinor) : MarketTexts.confirmSell(amountMinor);
        List<String> lore = new ArrayList<>();
        lore.add(MarketTexts.playPrice(MarketMath.unitMinor(broker.rules().baseUnitMinor(), inst.index)));
        lore.add(MarketTexts.feeLine(fee));
        lore.add(MarketTexts.feeDestination());
        if (fxCutoff) {
            long cutoff = FxSchedule.nextCutoffMs(def.kind(), System.currentTimeMillis(), broker.rules());
            lore.add(MarketTexts.fxCutoffNotice(cutoff));
            lore.add("締切前は /kabu cancel で取消可");
        }
        if (side == MarketBook.Side.SELL) {
            lore.add(MarketTexts.profitCapStatus(profitCap(player)));
        }
        inventory.setItem(CONFIRM_INFO, item(Material.PAPER, action, lore));
        String yesLabel = fxCutoff ? MarketTexts.confirmFxReserve() : MarketTexts.confirmYes();
        inventory.setItem(CONFIRM_YES, item(Material.LIME_WOOL, yesLabel, List.of()));
        inventory.setItem(CONFIRM_NO, item(Material.RED_WOOL, MarketTexts.confirmNo(), List.of()));
        player.openInventory(inventory);
    }

    public void openPortfolio(Player player) {
        Holder holder = new Holder(View.PORTFOLIO);
        Inventory inventory = Bukkit.createInventory(holder, 27, title(MarketTexts.portfolioTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        List<MarketBook.Pos> positions = broker.book().positionsOf(player.getUniqueId());
        long base = broker.rules().baseUnitMinor();
        long totalCost = 0L;
        long totalVal = 0L;
        for (int i = 0; i < positions.size() && i < SUB_SLOTS.length; i++) {
            MarketBook.Pos pos = positions.get(i);
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            MarketBook.Inst inst = broker.book().instrument(pos.instrument);
            long val = (inst != null && inst.index > 0)
                    ? MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index)
                    : pos.costMinor;
            long pnl = val - pos.costMinor;
            totalCost += pos.costMinor;
            totalVal += val;
            String name = def == null ? pos.instrument : def.name();
            List<String> lore = new ArrayList<>();
            lore.add(MarketTexts.position(pos.costMinor));
            lore.add(MarketTexts.positionValuation(val, pnl));
            lore.add("クリックで売買画面へ");
            int slot = SUB_SLOTS[i];
            holder.slotInstruments.put(slot, pos.instrument);
            inventory.setItem(slot, item(icon(pos.instrument), name, lore));
        }
        if (positions.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, MarketTexts.portfolioEmpty(), List.of()));
        }
        MarketBook.DividendEstimate est =
                broker.book().estimateDailyDividend(player.getUniqueId(), System.currentTimeMillis(), broker.rules());
        List<String> summaryLore = new ArrayList<>();
        summaryLore.add("合計元本  " + MarketMath.formatMinor(totalCost));
        summaryLore.add(MarketTexts.positionValuation(totalVal, totalVal - totalCost));
        summaryLore.add("見込日次配当  +" + MarketMath.formatMinor(est.totalMinor()) + "（02:00 JST）");
        if (est.pendingHoldCount() > 0) {
            summaryLore.add("保有時間待ち  " + est.pendingHoldCount() + "銘柄");
        }
        inventory.setItem(4, item(Material.CHEST, MarketTexts.portfolioTitle(), summaryLore));
        inventory.setItem(BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openPending(Player player) {
        Holder holder = new Holder(View.PENDING);
        Inventory inventory = Bukkit.createInventory(holder, 27, title(MarketTexts.pendingTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        List<MarketBook.FxPending> fxList = broker.book().openFxPendingForPlayer(player.getUniqueId());
        List<MarketBook.LimitOrder> limitList = broker.book().openLimitOrdersForPlayer(player.getUniqueId());
        long now = System.currentTimeMillis();
        long base = broker.rules().baseUnitMinor();
        int cursor = 0;
        for (MarketBook.FxPending p : fxList) {
            if (cursor >= SUB_SLOTS.length) {
                break;
            }
            MarketCatalog.Def def = MarketCatalog.find(p.instrument);
            String name = def == null ? p.instrument : def.name();
            String sideLabel = p.side == MarketBook.Side.BUY ? "買い予約" : "売り予約";
            List<String> lore = new ArrayList<>();
            lore.add("金額  " + MarketMath.formatMinor(p.amountMinor));
            if (p.feeMinor > 0) {
                lore.add(MarketTexts.feeLine(p.feeMinor));
            }
            lore.add("締切  " + FxSchedule.formatJstShort(p.cutoffAtMs) + " JST");
            lore.add(now < p.cutoffAtMs ? "クリックで取り消し" : "締切済み（次回公表値で約定）");
            int slot = SUB_SLOTS[cursor++];
            holder.slotPendingIds.put(slot, p.id);
            inventory.setItem(slot, item(icon(p.instrument), name + " " + sideLabel, lore));
        }
        for (MarketBook.LimitOrder lo : limitList) {
            if (cursor >= SUB_SLOTS.length) {
                break;
            }
            MarketCatalog.Def def = MarketCatalog.find(lo.instrument);
            String name = def == null ? lo.instrument : def.name();
            long targetUnit = MarketMath.unitMinor(base, lo.targetIndex);
            String cond = lo.type == MarketBook.LimitType.LIMIT_SELL ? " 以上" : " 以下";
            List<String> lore = new ArrayList<>();
            lore.add("金額  " + MarketMath.formatMinor(lo.amountMinor));
            lore.add("目標  " + MarketMath.formatMinor(targetUnit) + cond);
            lore.add("期限  " + FxSchedule.formatJstShort(lo.expiresAtMs) + " JST");
            lore.add("クリックで取り消し");
            int slot = SUB_SLOTS[cursor++];
            holder.slotLimitIds.put(slot, lo.id);
            inventory.setItem(slot, item(icon(lo.instrument), name + " " + MarketTexts.limitTypeLabel(lo.type), lore));
        }
        if (fxList.isEmpty() && limitList.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, MarketTexts.noPendingOrders(), List.of()));
        }
        inventory.setItem(
                4,
                item(
                        Material.CLOCK,
                        MarketTexts.pendingTitle(),
                        List.of("為替予約 " + fxList.size() + "件 / 指値・逆指値 " + limitList.size() + "件")));
        inventory.setItem(BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openHistory(Player player) {
        Holder holder = new Holder(View.HISTORY);
        Inventory inventory = Bukkit.createInventory(holder, 27, title(MarketTexts.historyTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 27);
        List<MarketStore.TradeRecord> trades = List.of();
        try {
            trades = broker.store().listTradesForPlayer(player.getUniqueId(), SUB_SLOTS.length);
        } catch (IOException ignored) {
        }
        for (int i = 0; i < trades.size() && i < SUB_SLOTS.length; i++) {
            MarketStore.TradeRecord t = trades.get(i);
            MarketCatalog.Def def = MarketCatalog.find(t.instrument());
            String name = def == null ? t.instrument() : def.name();
            String sideLabel = t.side() == MarketBook.Side.BUY ? "買い" : "売り";
            Material mat = t.side() == MarketBook.Side.BUY ? Material.LIME_DYE : Material.RED_DYE;
            List<String> lore = new ArrayList<>();
            lore.add("日時  " + FxSchedule.formatJstShort(t.createdAtMs()) + " JST");
            lore.add("金額  " + MarketMath.formatMinor(t.amountMinor()));
            lore.add(MarketTexts.feeLine(t.feeMinor()));
            if (t.side() == MarketBook.Side.SELL && t.profitMinor() > 0) {
                lore.add("利益  " + MarketMath.formatMinor(t.profitMinor()));
            }
            inventory.setItem(SUB_SLOTS[i], item(mat, name + "（" + sideLabel + "）", lore));
        }
        if (trades.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, MarketTexts.historyEmpty(), List.of()));
        }
        inventory.setItem(4, item(Material.WRITABLE_BOOK, MarketTexts.historyTitle(), List.of("最新 " + trades.size() + "件")));
        inventory.setItem(BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openNews(Player player) {
        Holder holder = new Holder(View.NEWS);
        Inventory inventory = Bukkit.createInventory(holder, 36, title(MarketTexts.newsTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 36);
        List<MarketNews.Entry> list = List.of();
        try {
            list = broker.store().listRecentNews(NEWS_SLOTS.length);
        } catch (IOException ignored) {
        }
        for (int i = 0; i < list.size() && i < NEWS_SLOTS.length; i++) {
            MarketNews.Entry entry = list.get(i);
            List<String> lore = new ArrayList<>();
            lore.add(FxSchedule.formatJstShort(entry.createdAtMs()) + " JST / " + entry.category().label());
            if (entry.detail() != null && !entry.detail().isBlank()) {
                lore.add(entry.detail());
            }
            Material mat = switch (entry.category()) {
                case BAND_HALT, FX_HALT -> Material.REDSTONE_TORCH;
                case MOVE -> entry.deltaBps() >= 0 ? Material.LIME_DYE : Material.RED_DYE;
                case FX -> Material.GOLD_INGOT;
                case DIVIDEND -> Material.EMERALD;
                case REGIME -> Material.COMPASS;
                case BULLETIN -> Material.PAPER;
            };
            inventory.setItem(NEWS_SLOTS[i], item(mat, entry.headline(), lore));
        }
        if (list.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, MarketTexts.newsEmpty(), List.of()));
        }
        boolean notifyOn = broker.isNewsNotifyEnabled(player.getUniqueId());
        inventory.setItem(
                4,
                item(
                        Material.PAPER,
                        MarketTexts.newsTitle(),
                        List.of("最新 " + list.size() + "件", "相場局面: " + broker.book().regime().label())));
        inventory.setItem(NEWS_BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        inventory.setItem(
                NEWS_TOGGLE,
                item(
                        notifyOn ? Material.BELL : Material.GRAY_DYE,
                        MarketTexts.newsNotifyLabel(notifyOn),
                        List.of("クリックで速報通知を ON/OFF 切替")));
        player.openInventory(inventory);
    }

    private long previewProceeds(Player player, MarketBook.Inst inst, long amountMinor) {
        MarketBook.Pos pos = broker.book().positions.get(MarketBook.key(player.getUniqueId(), inst.id));
        if (pos == null || pos.costMinor < amountMinor || inst.index <= 0) {
            return 0L;
        }
        long unit = MarketMath.unitMinor(broker.rules().baseUnitMinor(), inst.index);
        try {
            return MarketMath.proceedsMinor(pos.costMinor, pos.unitsScaled, amountMinor, unit);
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private long profitCap(Player player) {
        return broker.profitCapMinor(player.getUniqueId(), System.currentTimeMillis());
    }

    private ItemStack instrumentIcon(Player player, MarketCatalog.Def def, long profitCapMinor) {
        MarketBook.Inst inst = broker.book().instrument(def.id());
        List<String> lore = new ArrayList<>();
        long base = broker.rules().baseUnitMinor();
        long unit = inst == null ? 0L : MarketMath.unitMinor(base, inst.index);
        lore.add(MarketTexts.playPrice(unit));
        if (def.kind() == MarketCatalog.Kind.FICTION) {
            lore.add(MarketTexts.fiction());
            String sr = MarketTexts.sectorAndRegime(def.sector(), broker.book().regime());
            if (!sr.isBlank()) {
                lore.add(sr);
            }
        } else if (inst != null && inst.admin) {
            lore.add(MarketTexts.adminLabel());
            lore.add(MarketTexts.official(inst.officialText));
        } else {
            lore.add(MarketTexts.official(inst == null ? "" : inst.officialText));
            lore.add(def.kind() == MarketCatalog.Kind.FX_BOJ ? MarketTexts.creditBoj() : MarketTexts.creditEcb());
            lore.add(MarketTexts.notRealFx());
            if (inst != null && broker.book().usesFxCutoff(inst, broker.rules())) {
                long cutoff = FxSchedule.nextCutoffMs(def.kind(), System.currentTimeMillis(), broker.rules());
                lore.add(MarketTexts.fxCutoffNotice(cutoff));
            }
        }
        if (inst != null) {
            lore.add(MarketTexts.change(broker.book().changeLabel(inst)));
            lore.add(MarketTexts.chart(Sparkline.of(inst.history)));
            MarketBook.Refuse gate = broker.book().tradable(inst, System.currentTimeMillis(), broker.rules());
            if (gate == MarketBook.Refuse.STALE) {
                lore.add(MarketTexts.waiting());
            } else if (gate == MarketBook.Refuse.BAND) {
                lore.add(MarketTexts.bandHalt(inst.bandHaltUntilMs));
            } else if (gate == MarketBook.Refuse.HALTED) {
                lore.add(MarketTexts.halted());
            }
        } else {
            lore.add(MarketTexts.waiting());
        }
        lore.add(MarketTexts.profitCapStatus(profitCapMinor));
        MarketBook.Pos pos = broker.book().positionOf(player.getUniqueId(), def.id());
        long cost = pos == null ? 0L : pos.costMinor;
        lore.add(MarketTexts.position(cost));
        if (pos != null && pos.costMinor > 0 && pos.unitsScaled > 0 && inst != null && inst.index > 0) {
            long val = MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index);
            lore.add(MarketTexts.positionValuation(val, val - pos.costMinor));
        }
        lore.add(MarketTexts.listHint());
        return item(icon(def.id()), def.name(), lore);
    }

    static Material icon(String id) {
        return switch (id) {
            case "USDJPY" -> Material.GOLD_INGOT;
            case "EURJPY" -> Material.EMERALD;
            case "EURUSD" -> Material.LAPIS_LAZULI;
            case "FUGU" -> Material.COD;
            case "SAKURA" -> Material.MINECART;
            case "NEON" -> Material.REDSTONE;
            case "MOCHI" -> Material.WHEAT;
            case "YAMA" -> Material.IRON_INGOT;
            case "TSUKI" -> Material.POTION;
            case "KAZE" -> Material.FEATHER;
            case "HOSHI" -> Material.SPYGLASS;
            default -> Material.PAPER;
        };
    }

    private static void fillFrame(Inventory inventory, int size) {
        ItemStack pane = item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int slot = 0; slot < size; slot++) {
            inventory.setItem(slot, pane);
        }
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(line(name, NamedTextColor.WHITE));
        List<Component> lines = new ArrayList<>();
        for (String row : lore) {
            lines.add(line(row, NamedTextColor.GRAY));
        }
        meta.lore(lines);
        stack.setItemMeta(meta);
        return stack;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static Component title(String text) {
        return Component.text(text, NamedTextColor.GOLD).decoration(TextDecoration.BOLD, false);
    }

    enum View {
        LIST,
        DETAIL,
        CONFIRM,
        PORTFOLIO,
        PENDING,
        HISTORY,
        NEWS
    }

    static final class Holder implements InventoryHolder {
        final View view;
        String instrumentId;
        MarketBook.Side side;
        long coins;
        long generation;
        final Map<Integer, String> slotInstruments = new LinkedHashMap<>();
        final Map<Integer, UUID> slotPendingIds = new LinkedHashMap<>();
        final Map<Integer, UUID> slotLimitIds = new LinkedHashMap<>();
        Inventory inventory;

        Holder(View view) {
            this.view = view;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
