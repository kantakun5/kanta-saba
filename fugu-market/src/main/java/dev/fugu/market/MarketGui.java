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
    static final int[] PERK_SLOTS = {10, 11, 12, 13, 19, 20, 21, 22};
    static final int[] RANK_CROWN_SLOTS = {28, 29, 30, 31, 37, 38, 39, 40};
    static final int LIST_PERKS = 45;
    static final int LIST_RANK = 46;
    static final int LIST_NEWS = 47;
    static final int LIST_PORTFOLIO = 48;
    static final int LIST_PENDING = 49;
    static final int LIST_HISTORY = 50;
    static final int LIST_NOTIFY = 51;
    static final int LIST_EARNINGS = 52;
    static final int NEWS_BACK = 27;
    static final int NEWS_TOGGLE = 35;
    static final int RANK_BACK = 45;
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
        MarketRanking.Snapshot ranking = broker.rankingSnapshot();
        inventory.setItem(
                4,
                item(Material.BOOK, MarketTexts.listHint(), List.of(MarketTexts.help3(), MarketTexts.profitCapStatus(cap))));
        int i = 0;
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (i >= LIST_SLOTS.length) {
                break;
            }
            inventory.setItem(LIST_SLOTS[i], instrumentIcon(player, def, cap, ranking));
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

        long now = System.currentTimeMillis();
        String dayKey = MarketDay.dayKey(now);
        MarketRules rules = broker.rules();
        java.util.Set<String> claimedToday = java.util.Set.of();
        int totalStamps = 0;
        try {
            claimedToday = broker.store().listPerkClaimsForPlayerOnDay(player.getUniqueId(), dayKey);
            totalStamps = broker.store().countPerkClaimsForPlayer(player.getUniqueId());
        } catch (IOException ignored) {
        }
        int claimableCount = 0;
        for (MarketPerks.PerkDef perk : MarketPerks.all()) {
            MarketPerks.Eligibility ev =
                    MarketPerks.evaluate(
                            player.getUniqueId(),
                            perk.instrumentId(),
                            broker.book(),
                            rules,
                            ranking,
                            claimedToday.contains(perk.instrumentId()),
                            now);
            if (ev.eligible()) {
                claimableCount++;
            }
        }
        inventory.setItem(
                LIST_PERKS,
                item(
                        claimableCount > 0 ? Material.GOLDEN_APPLE : Material.APPLE,
                        "株主優待",
                        List.of(
                                "本日受取可能  " + claimableCount + "社",
                                "累計優待スタンプ  " + totalStamps + "回",
                                "クリックで優待メニューを開く")));

        MarketRanking.InvestorEntry me = ranking.investorOf(player.getUniqueId());
        List<String> rankLore = new ArrayList<>();
        if (me != null) {
            rankLore.add("あなたの順位  #" + me.rank() + " / " + ranking.investors().size() + "名");
            rankLore.add("筆頭株主冠  " + me.topHolderCount() + "社");
        } else {
            rankLore.add("登録投資家  " + ranking.investors().size() + "名");
        }
        rankLore.add("クリックで筆頭株主＆番付を確認");
        inventory.setItem(LIST_RANK, item(Material.GOLDEN_HELMET, MarketTexts.rankingTitle(), rankLore));

        MarketEarnings.State es = broker.book().earningsState();
        List<String> earnLore = new ArrayList<>();
        if (!rules.earningsEnabled()) {
            earnLore.add("定期決算は現在停止中です");
        } else if (es.hasActivePreview()) {
            MarketCatalog.Def pDef = MarketCatalog.find(es.previewInstrument);
            String pName = pDef == null ? es.previewInstrument : pDef.name();
            String oLabel = es.previewOutlook == null ? "堅調観測" : es.previewOutlook.label();
            earnLore.add("★ 決算予告中: " + pName + "（" + oLabel + "）");
            earnLore.add("確定まであと " + es.previewTicksLeft + " tick");
        } else {
            String nextId = MarketEarnings.nextScheduledInstrument(es);
            MarketCatalog.Def nDef = MarketCatalog.find(nextId);
            earnLore.add("次回予定: " + (nDef == null ? nextId : nDef.name()));
            int waitTicks = es.ticksUntilNextPreview < 0 ? MarketEarnings.initialWaitTicks(rules) : es.ticksUntilNextPreview;
            earnLore.add("予告まであと約 " + waitTicks + " tick");
        }
        earnLore.add("クリックで決算実績を確認");
        inventory.setItem(LIST_EARNINGS, item(Material.FILLED_MAP, MarketTexts.earningsTitle(), earnLore));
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
                case EARNINGS -> Material.GOLD_BLOCK;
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

    public void openPerks(Player player) {
        Holder holder = new Holder(View.PERKS);
        Inventory inventory = Bukkit.createInventory(holder, 36, title(MarketTexts.perksTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 36);
        long now = System.currentTimeMillis();
        String dayKey = MarketDay.dayKey(now);
        MarketRules rules = broker.rules();
        MarketRanking.Snapshot ranking = broker.rankingSnapshot();
        java.util.Set<String> claimedToday = java.util.Set.of();
        int totalStamps = 0;
        try {
            claimedToday = broker.store().listPerkClaimsForPlayerOnDay(player.getUniqueId(), dayKey);
            totalStamps = broker.store().countPerkClaimsForPlayer(player.getUniqueId());
        } catch (IOException ignored) {
        }
        List<MarketPerks.PerkDef> defs = MarketPerks.all();
        int claimable = 0;
        for (int i = 0; i < defs.size() && i < PERK_SLOTS.length; i++) {
            MarketPerks.PerkDef perk = defs.get(i);
            boolean claimed = claimedToday.contains(perk.instrumentId());
            MarketPerks.Eligibility ev =
                    MarketPerks.evaluate(player.getUniqueId(), perk.instrumentId(), broker.book(), rules, ranking, claimed, now);
            if (ev.eligible()) {
                claimable++;
            }
            MarketPerks.Tier previewTier =
                    ev.tier() != MarketPerks.Tier.NONE ? ev.tier() : MarketPerks.Tier.STANDARD;
            List<String> lore = new ArrayList<>();
            lore.add(perk.themeNote());
            lore.add("一般株主（" + MarketMath.formatMinor(rules.perkTier1Minor()) + "〜）: " + perk.summarizeEffects(MarketPerks.Tier.STANDARD));
            lore.add("大株主（" + MarketMath.formatMinor(rules.perkTier2Minor()) + "〜 / 筆頭）: " + perk.summarizeEffects(MarketPerks.Tier.MAJOR));
            MarketRanking.TopHolderEntry crown = ranking.topHolderOf(perk.instrumentId());
            if (crown != null) {
                lore.add("👑 筆頭株主: " + broker.playerDisplayName(crown.player()));
            }
            if (ev.eligible()) {
                lore.add("▶ クリックで発動（" + ev.tier().label() + " / " + perk.summarizeEffects(previewTier) + "）");
            } else {
                lore.add("状態: " + MarketTexts.perkRefuse(ev, rules));
            }
            Material mat = ev.eligible() ? icon(perk.instrumentId()) : (claimed ? Material.LIME_DYE : Material.GRAY_DYE);
            String cardTitle = perk.companyName() + "「" + perk.perkTitle() + "」" + (ev.topHolder() ? " [👑筆頭]" : "");
            int slot = PERK_SLOTS[i];
            holder.slotInstruments.put(slot, perk.instrumentId());
            inventory.setItem(slot, item(mat, cardTitle, lore));
        }
        inventory.setItem(
                4,
                item(
                        Material.GOLDEN_APPLE,
                        MarketTexts.perksTitle(),
                        List.of(
                                "本日受取可能: " + claimable + "社 / 累計スタンプ: " + totalStamps + "回",
                                "継続保有 " + rules.perkMinHoldHours() + "時間以上（レイド内不可）",
                                "※ アイテムではなく実用バフを直接付与します")));
        inventory.setItem(NEWS_BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openRanking(Player player) {
        Holder holder = new Holder(View.RANKING);
        Inventory inventory = Bukkit.createInventory(holder, 54, title(MarketTexts.rankingTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 54);
        MarketRanking.Snapshot ranking = broker.rankingSnapshot();
        List<MarketRanking.InvestorEntry> top = ranking.investors();
        for (int i = 0; i < top.size() && i < SUB_SLOTS.length; i++) {
            MarketRanking.InvestorEntry e = top.get(i);
            String pName = broker.playerDisplayName(e.player());
            Material mat = switch (e.rank()) {
                case 1 -> Material.GOLD_BLOCK;
                case 2 -> Material.IRON_BLOCK;
                case 3 -> Material.COPPER_BLOCK;
                default -> Material.EMERALD;
            };
            List<String> lore = new ArrayList<>();
            lore.add("総評価額  " + MarketMath.formatMinor(e.totalValuationMinor()));
            lore.add("総元本  " + MarketMath.formatMinor(e.totalCostMinor()) + "（" + MarketMath.formatSignedMinor(e.totalPnlMinor()) + "）");
            lore.add("保有銘柄  " + e.positionCount() + "銘柄 / 筆頭冠 " + e.topHolderCount() + "社");
            inventory.setItem(SUB_SLOTS[i], item(mat, "#" + e.rank() + " " + pName, lore));
        }
        if (top.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, "まだ保有中の投資家がいません", List.of()));
        }
        List<MarketCatalog.Def> stocks = MarketCatalog.fictionDefs();
        for (int i = 0; i < stocks.size() && i < RANK_CROWN_SLOTS.length; i++) {
            MarketCatalog.Def def = stocks.get(i);
            MarketRanking.TopHolderEntry crown = ranking.topHolderOf(def.id());
            List<String> lore = new ArrayList<>();
            if (crown != null) {
                lore.add("👑 筆頭株主: " + broker.playerDisplayName(crown.player()));
                lore.add("保有評価額  " + MarketMath.formatMinor(crown.valuationMinor()));
                lore.add("優待が自動で Tier 2（上位18分）へ昇格");
            } else {
                lore.add("👑 筆頭株主: まだ空席");
                lore.add("基準額 " + MarketMath.formatMinor(broker.rules().perkTier1Minor()) + " 以上で認定");
            }
            lore.add("クリックでこの銘柄の売買画面へ");
            int slot = RANK_CROWN_SLOTS[i];
            holder.slotInstruments.put(slot, def.id());
            inventory.setItem(slot, item(icon(def.id()), def.name() + " 筆頭株主", lore));
        }
        MarketRanking.InvestorEntry me = ranking.investorOf(player.getUniqueId());
        List<String> myLore = new ArrayList<>();
        if (me != null) {
            myLore.add("あなたの順位  #" + me.rank() + " / " + top.size() + "名");
            myLore.add("総評価額  " + MarketMath.formatMinor(me.totalValuationMinor()) + "（" + MarketMath.formatSignedMinor(me.totalPnlMinor()) + "）");
            myLore.add("筆頭株主冠  " + me.topHolderCount() + "社");
        } else {
            myLore.add("まだ保有銘柄がありません");
        }
        inventory.setItem(4, item(Material.GOLDEN_HELMET, MarketTexts.rankingTitle(), myLore));
        inventory.setItem(RANK_BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
        player.openInventory(inventory);
    }

    public void openEarnings(Player player) {
        Holder holder = new Holder(View.EARNINGS);
        Inventory inventory = Bukkit.createInventory(holder, 36, title(MarketTexts.earningsTitle()));
        holder.inventory = inventory;
        fillFrame(inventory, 36);
        MarketRules rules = broker.rules();
        MarketEarnings.State es = broker.book().earningsState();
        List<String> topLore = new ArrayList<>();
        if (!rules.earningsEnabled()) {
            topLore.add("定期決算は現在停止中です");
        } else if (es.hasActivePreview()) {
            MarketCatalog.Def pDef = MarketCatalog.find(es.previewInstrument);
            String pName = pDef == null ? es.previewInstrument : pDef.name();
            String oLabel = es.previewOutlook == null ? "堅調観測" : es.previewOutlook.label();
            topLore.add("★ 決算予告中: " + pName + "（" + oLabel + "）");
            topLore.add("決算確定まであと " + es.previewTicksLeft + " tick");
            topLore.add("好決算時は特別配当あり（継続保有 " + rules.dividendMinHoldHours() + "時間以上対象）");
        } else {
            String nextId = MarketEarnings.nextScheduledInstrument(es);
            MarketCatalog.Def nDef = MarketCatalog.find(nextId);
            int waitTicks = es.ticksUntilNextPreview < 0 ? MarketEarnings.initialWaitTicks(rules) : es.ticksUntilNextPreview;
            topLore.add("次回決算予定: " + (nDef == null ? nextId : nDef.name()));
            topLore.add("予告発表まであと約 " + waitTicks + " tick（全8社ローテーション）");
        }
        inventory.setItem(4, item(Material.FILLED_MAP, MarketTexts.earningsTitle(), topLore));
        List<MarketEarnings.HistoryRecord> hist = List.of();
        try {
            hist = broker.store().listRecentEarnings(NEWS_SLOTS.length);
        } catch (IOException ignored) {
        }
        for (int i = 0; i < hist.size() && i < NEWS_SLOTS.length; i++) {
            MarketEarnings.HistoryRecord rec = hist.get(i);
            List<String> lore = new ArrayList<>();
            lore.add(FxSchedule.formatJstShort(rec.announcedAtMs()) + " JST / 事前: " + rec.outlook().label());
            lore.add(rec.detail());
            if (rec.specialDividendPlayers() > 0 && rec.specialDividendMinor() > 0L) {
                lore.add("特別配当支給: " + rec.specialDividendPlayers() + "名・計 " + MarketMath.formatMinor(rec.specialDividendMinor()));
            }
            Material mat = switch (rec.grade()) {
                case BEAT_BIG -> Material.GOLD_BLOCK;
                case BEAT -> Material.EMERALD;
                case INLINE -> Material.PAPER;
                case MISS -> Material.REDSTONE;
            };
            inventory.setItem(NEWS_SLOTS[i], item(mat, rec.headline(), lore));
        }
        if (hist.isEmpty()) {
            inventory.setItem(13, item(Material.BARRIER, "まだ決算発表の履歴がありません", List.of()));
        }
        inventory.setItem(NEWS_BACK, item(Material.ARROW, MarketTexts.back(), List.of()));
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
        return instrumentIcon(player, def, profitCapMinor, broker.rankingSnapshot());
    }

    private ItemStack instrumentIcon(
            Player player, MarketCatalog.Def def, long profitCapMinor, MarketRanking.Snapshot ranking) {
        MarketBook.Inst inst = broker.book().instrument(def.id());
        List<String> lore = new ArrayList<>();
        MarketRules rules = broker.rules();
        long base = rules.baseUnitMinor();
        long unit = inst == null ? 0L : MarketMath.unitMinor(base, inst.index);
        lore.add(MarketTexts.playPrice(unit));
        if (def.kind() == MarketCatalog.Kind.FICTION) {
            lore.add(MarketTexts.fiction());
            String sr = MarketTexts.sectorAndRegime(def.sector(), broker.book().regime());
            if (!sr.isBlank()) {
                lore.add(sr);
            }
            MarketRanking.TopHolderEntry crown = ranking == null ? null : ranking.topHolderOf(def.id());
            if (crown != null) {
                lore.add("👑 筆頭株主  " + broker.playerDisplayName(crown.player()));
            }
            MarketEarnings.State es = broker.book().earningsState();
            if (rules.earningsEnabled() && es.hasActivePreview() && def.id().equals(es.previewInstrument)) {
                String oLabel = es.previewOutlook == null ? "堅調観測" : es.previewOutlook.label();
                lore.add("★ 決算予告中（" + oLabel + " / あと" + es.previewTicksLeft + " tick）");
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
        NEWS,
        PERKS,
        RANKING,
        EARNINGS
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
