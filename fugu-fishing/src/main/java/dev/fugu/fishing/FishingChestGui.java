package dev.fugu.fishing;

import dev.fugu.fishing.FishingWireCodec.FishingSnapshot;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Plan C (/menu-faithful, non-neon, #3F3F3F title) 54-slot Chest GUI for non-Mod
 * and {@code /fish classic} anglers, covering all 6 tabs (DEX, MARKET, SHOP, RECORDS, TOURNEY, TANKS).
 */
public final class FishingChestGui implements Listener {
    public static final int SIZE = 54;
    public static final TextColor TITLE_COLOR = TextColor.color(0x3F3F3F);
    private static final long CLICK_DEBOUNCE_MS = 200L;

    private static final int SLOT_TAB_DEX = 0;
    private static final int SLOT_TAB_MARKET = 1;
    private static final int SLOT_TAB_SHOP = 2;
    private static final int SLOT_TAB_RECORDS = 3;
    private static final int SLOT_TAB_TOURNEY = 4;
    private static final int SLOT_TAB_TANKS = 5;
    private static final int SLOT_MINIGAME_TOGGLE = 6;
    private static final int SLOT_COMPANION_SWITCH = 7;
    private static final int SLOT_CLOSE = 8;

    private static final int BODY_START = 9;
    private static final int BODY_END = 44;
    private static final int DEX_END = 35;

    static final int SLOT_DEX_FILTER = 36;
    // 7 milestone chips (10/20/30/35/45/56/67) occupy slots 38-44 in the control row
    // (36=dex filter, 37=filler); the original six chips at 38-43 are unchanged and
    // the new 67-species chip uses the previously free slot 44, so all chips fit
    // inside the 54-slot GUI without colliding with the filter (36) or the bottom
    // bar starting at slot 45.
    static final int[] MILESTONE_SLOTS = {38, 39, 40, 41, 42, 43, 44};
    static final int[] MILESTONE_COUNTS = {10, 20, 30, 35, 45, 56, 67};

    private static final int SLOT_PREV = 45;
    private static final int SLOT_STATUS = 49;
    private static final int SLOT_PRIMARY_ACTION = 51;
    private static final int SLOT_NEXT = 53;

    private static final String[] FILTERS = {
        FishingSnapshot.FILTER_ALL,
        FishingSnapshot.FILTER_COMMON,
        FishingSnapshot.FILTER_UNCOMMON,
        FishingSnapshot.FILTER_RARE,
        FishingSnapshot.FILTER_EPIC,
        FishingSnapshot.FILTER_LEGENDARY
    };

    private static final class Holder implements InventoryHolder {
        final UUID playerId;
        String tab;
        String filter = FishingSnapshot.FILTER_ALL;
        int page = 0;
        long lastClickMs = 0L;
        Inventory inventory;

        Holder(UUID playerId, String tab) {
            this.playerId = playerId;
            this.tab = FishingSnapshot.normalizeTab(tab);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final FishingDatabase database;
    private final FishingEconomy economy;
    private final FishingGameplayService gameplayService;
    private final FishingTournamentService tourneyService;
    private final FishDisplayManager displayManager;
    private final NamespacedKey actionKindKey;
    private final NamespacedKey actionArgKey;
    private final Map<UUID, Holder> openHolders = new HashMap<>();
    private FishingCompanionBridge companionBridge;

    public FishingChestGui(
            JavaPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingGameplayService gameplayService,
            FishingTournamentService tourneyService,
            FishDisplayManager displayManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.gameplayService = Objects.requireNonNull(gameplayService, "gameplayService");
        this.tourneyService = Objects.requireNonNull(tourneyService, "tourneyService");
        this.displayManager = Objects.requireNonNull(displayManager, "displayManager");
        this.actionKindKey = new NamespacedKey(plugin, "gui_action_kind");
        this.actionArgKey = new NamespacedKey(plugin, "gui_action_arg");
    }

    void setCompanionBridge(FishingCompanionBridge bridge) {
        this.companionBridge = bridge;
    }

    public void open(Player player, String initialTab) {
        if (player == null || !player.isOnline()) {
            return;
        }
        // B-257 acceptance check (fail-closed); clicks re-check at confirm time.
        FishingBoundaryGuard.Verdict verdict = FishingBoundaryGuard.evaluate(player);
        if (!FishingBoundaryGuard.isAllowed(verdict)) {
            player.sendMessage(plain(FishingBoundaryGuard.messageFor(verdict), NamedTextColor.RED));
            return;
        }
        String normTab = FishingSnapshot.normalizeTab(initialTab);
        Holder holder = new Holder(player.getUniqueId(), normTab);
        Inventory inv = Bukkit.createInventory(holder, SIZE, titleFor(normTab));
        holder.inventory = inv;
        fill(player, holder);
        openHolders.put(player.getUniqueId(), holder);
        player.openInventory(inv);
        if (player.getOpenInventory().getTopInventory().getHolder() != holder) {
            openHolders.remove(player.getUniqueId(), holder);
        }
    }

    public void closeAll() {
        for (Holder h : List.copyOf(openHolders.values())) {
            Player p = Bukkit.getPlayer(h.playerId);
            if (p != null && p.getOpenInventory().getTopInventory().getHolder() == h) {
                p.closeInventory();
            }
        }
        openHolders.clear();
    }

    private void reopenOrRefresh(Player player, Holder holder, boolean tabChanged) {
        if (tabChanged) {
            Holder nextHolder = new Holder(holder.playerId, holder.tab);
            nextHolder.filter = holder.filter;
            nextHolder.page = 0;
            nextHolder.lastClickMs = holder.lastClickMs;
            Inventory next = Bukkit.createInventory(nextHolder, SIZE, titleFor(nextHolder.tab));
            nextHolder.inventory = next;
            fill(player, nextHolder);
            openHolders.put(player.getUniqueId(), nextHolder);
            player.openInventory(next);
            if (player.getOpenInventory().getTopInventory().getHolder() != nextHolder) {
                openHolders.remove(player.getUniqueId(), nextHolder);
            }
        } else {
            fill(player, holder);
        }
    }

    private void fill(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        inv.clear();
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, filler());
        }
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, filler());
        }

        inv.setItem(SLOT_TAB_DEX, tabButton(Material.BOOK, "図鑑", FishingSnapshot.TAB_DEX.equals(holder.tab)));
        inv.setItem(SLOT_TAB_MARKET, tabButton(Material.EMERALD, "売却", FishingSnapshot.TAB_MARKET.equals(holder.tab)));
        inv.setItem(SLOT_TAB_SHOP, tabButton(Material.GOLD_INGOT, "お店", FishingSnapshot.TAB_SHOP.equals(holder.tab)));
        inv.setItem(SLOT_TAB_RECORDS, tabButton(Material.FILLED_MAP, "記録", FishingSnapshot.TAB_RECORDS.equals(holder.tab)));
        inv.setItem(SLOT_TAB_TOURNEY, tabButton(Material.CLOCK, "大会", FishingSnapshot.TAB_TOURNEY.equals(holder.tab)));
        inv.setItem(SLOT_TAB_TANKS, tabButton(Material.LIGHT_BLUE_STAINED_GLASS, "水槽", FishingSnapshot.TAB_TANKS.equals(holder.tab)));

        boolean minigame = gameplayService.getPrefs(player.getUniqueId()).minigameEnabled();
        inv.setItem(
                SLOT_MINIGAME_TOGGLE,
                iconItem(
                        minigame ? Material.LIME_DYE : Material.GRAY_DYE,
                        "引き上げミニゲーム: " + (minigame ? "ON" : "OFF"),
                        minigame ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                        List.of(plain("クリックで Rare以上のミニゲームを切替", NamedTextColor.GRAY))));

        if (companionBridge != null && player.getListeningPluginChannels().contains(FishingWireCodec.S2C_CHANNEL)) {
            inv.setItem(
                    SLOT_COMPANION_SWITCH,
                    iconItem(
                            Material.NETHER_STAR,
                            "Companion UI に切替",
                            NamedTextColor.LIGHT_PURPLE,
                            List.of(plain("クリックで石造りCompanion画面を開く", NamedTextColor.GRAY))));
        }
        inv.setItem(
                SLOT_CLOSE,
                iconItem(Material.BARRIER, "閉じる", NamedTextColor.RED, List.of(plain("クリックで閉じる", NamedTextColor.GRAY))));

        int maxPage = switch (holder.tab) {
            case FishingSnapshot.TAB_DEX -> fillDex(player, holder, inv);
            case FishingSnapshot.TAB_MARKET -> fillMarket(player, holder, inv);
            case FishingSnapshot.TAB_SHOP -> fillShop(player, inv);
            case FishingSnapshot.TAB_RECORDS -> fillRecords(holder, inv);
            case FishingSnapshot.TAB_TOURNEY -> fillTourney(player, inv);
            case FishingSnapshot.TAB_TANKS -> fillTanks(player, holder, inv);
            default -> 0;
        };
        for (int i = 36; i <= BODY_END; i++) {
            if (inv.getItem(i) == null) {
                inv.setItem(i, filler());
            }
        }

        if (holder.page > 0) {
            inv.setItem(SLOT_PREV, iconItem(Material.ARROW, "< 前のページ", NamedTextColor.YELLOW, List.of()));
        }
        if (holder.page < maxPage) {
            inv.setItem(SLOT_NEXT, iconItem(Material.ARROW, "次のページ >", NamedTextColor.YELLOW, List.of()));
        }

        inv.setItem(SLOT_STATUS, buildStatusCard(player, holder.page, maxPage));
    }

    private int fillDex(Player player, Holder holder, Inventory inv) {
        Map<String, FishingDatabase.DexEntry> dexMap = Map.of();
        Map<String, FishingDatabase.WorldRecord> records = Map.of();
        Set<Integer> claimed = Set.of();
        int discovered = 0;
        try {
            dexMap = database.getPlayerDex(player.getUniqueId());
            records = database.getAllWorldRecords();
            claimed = database.getClaimedMilestones(player.getUniqueId());
            discovered = dexMap.size();
        } catch (IOException ignored) {
        }

        List<FishSpecies> filtered = new ArrayList<>();
        for (FishSpecies sp : FishCatalog.all()) {
            if (FishingSnapshot.FILTER_ALL.equals(holder.filter) || sp.rarity().name().equals(holder.filter)) {
                filtered.add(sp);
            }
        }
        int perPage = DEX_END - BODY_START + 1; // 27
        int maxPage = Math.max(0, (filtered.size() - 1) / perPage);
        holder.page = Math.max(0, Math.min(holder.page, maxPage));
        int start = holder.page * perPage;
        for (int i = 0; i < perPage && start + i < filtered.size(); i++) {
            FishSpecies sp = filtered.get(start + i);
            FishingDatabase.DexEntry entry = dexMap.get(sp.id());
            FishingDatabase.WorldRecord wr = records.get(sp.id());
            boolean found = entry != null;
            Material mat = found ? sp.material() : Material.GRAY_DYE;
            NamedTextColor col = found ? rarityTextColor(sp.rarity()) : NamedTextColor.DARK_GRAY;
            List<Component> lore = new ArrayList<>();
            lore.add(plain("レア度: " + sp.rarity().jaLabel(), rarityTextColor(sp.rarity())));
            lore.add(plain("生息地: " + sp.habitatSummaryJa(), NamedTextColor.GRAY));
            lore.add(plain("時間/天候: " + sp.timeAndWeatherHintJa(), NamedTextColor.GRAY));
            if (found) {
                lore.add(plain("釣獲数: " + entry.caughtCount() + "匹", NamedTextColor.AQUA));
                lore.add(plain(String.format(Locale.US, "自己ベスト: %.1f cm (%.2f kg)", entry.bestSizeCm(), entry.bestWeightKg()), NamedTextColor.GREEN));
            } else {
                lore.add(plain("未発見の魚種", NamedTextColor.DARK_GRAY));
            }
            if (wr != null) {
                lore.add(plain(String.format(Locale.US, "世界記録: %.1f cm (%s)", wr.sizeCm(), wr.holderName()), NamedTextColor.GOLD));
            }
            ItemStack dexIcon =
                    iconItem(mat, found ? sp.jaName() : "??? (" + sp.rarity().jaLabel() + ")", col, lore);
            if (found) {
                ItemMeta dexMeta = dexIcon.getItemMeta();
                if (dexMeta != null) {
                    FishItems.applyFishItemModel(dexMeta, sp);
                    dexIcon.setItemMeta(dexMeta);
                }
            }
            inv.setItem(BODY_START + i, dexIcon);
        }

        inv.setItem(
                SLOT_DEX_FILTER,
                iconItem(
                        Material.HOPPER,
                        "レア度絞り込み: " + holder.filter,
                        NamedTextColor.AQUA,
                        List.of(plain("クリックで絞り込みを切り替え", NamedTextColor.GRAY))));

        for (int m = 0; m < MILESTONE_SLOTS.length; m++) {
            int cnt = MILESTONE_COUNTS[m];
            long reward = config.milestoneRewardCoins(cnt);
            boolean isClaimed = claimed.contains(cnt);
            boolean claimable = !isClaimed && discovered >= cnt;
            Material mMat = isClaimed ? Material.GRAY_CONCRETE : (claimable ? Material.CHEST_MINECART : Material.MINECART);
            NamedTextColor mCol = isClaimed ? NamedTextColor.DARK_GRAY : (claimable ? NamedTextColor.GREEN : NamedTextColor.YELLOW);
            String stateTxt = isClaimed ? "受取済み" : (claimable ? "クリックで受取!" : "あと " + Math.max(0, cnt - discovered) + " 種");
            List<Component> lore = new ArrayList<>();
            lore.add(plain("報酬: " + FishingRodHelper.formatCoins(reward) + " コイン", NamedTextColor.GOLD));
            if (!config.milestoneTitle(cnt).isEmpty()) {
                lore.add(plain("称号: " + config.milestoneTitle(cnt), NamedTextColor.LIGHT_PURPLE));
            }
            lore.add(plain(stateTxt, mCol));
            ItemStack btn = iconItem(mMat, "図鑑 " + cnt + "種達成報酬", mCol, lore);
            tagAction(btn, "MILESTONE", Integer.toString(cnt));
            inv.setItem(MILESTONE_SLOTS[m], btn);
        }
        return maxPage;
    }

    private int fillMarket(Player player, Holder holder, Inventory inv) {
        List<FishingGameplayService.InventoryFishSlot> slots = gameplayService.listInventoryFish(player);
        int perPage = BODY_END - BODY_START + 1; // 36
        int maxPage = Math.max(0, (slots.size() - 1) / perPage);
        holder.page = Math.max(0, Math.min(holder.page, maxPage));
        int start = holder.page * perPage;
        for (int i = 0; i < perPage && start + i < slots.size(); i++) {
            FishingGameplayService.InventoryFishSlot entry = slots.get(start + i);
            FishSpecies sp = entry.species();
            StoredFish f = entry.fish();
            List<Component> lore = new ArrayList<>();
            lore.add(plain("レア度: " + sp.rarity().jaLabel(), rarityTextColor(sp.rarity())));
            lore.add(plain(String.format(Locale.US, "サイズ: %.1f cm / %.2f kg", f.sizeCm(), f.weightKg()), NamedTextColor.GRAY));
            if (entry.amount() > 1) {
                lore.add(plain("数量: ×" + entry.amount() + " (単価 " + FishingRodHelper.formatCoins(entry.unitSellCoins()) + " コイン)", NamedTextColor.AQUA));
            }
            lore.add(plain("売値: " + FishingRodHelper.formatCoins(entry.sellCoins()) + " コイン", NamedTextColor.GOLD));
            lore.add(plain("クリックで売却", NamedTextColor.GREEN));
            String label = entry.amount() > 1 ? sp.jaName() + " ×" + entry.amount() : sp.jaName();
            ItemStack item = iconItem(sp.material(), label, rarityTextColor(sp.rarity()), lore);
            ItemMeta marketMeta = item.getItemMeta();
            if (marketMeta != null) {
                FishItems.applyFishItemModel(marketMeta, sp);
                item.setItemMeta(marketMeta);
            }
            tagAction(item, "SELL_SLOT", Integer.toString(entry.slot()));
            inv.setItem(BODY_START + i, item);
        }
        ItemStack sellAllBtn =
                iconItem(
                        Material.GOLD_BLOCK,
                        "全魚まとめて売却 (" + slots.size() + "種枠)",
                        NamedTextColor.GOLD,
                        List.of(plain("クリックでインベントリ内のカスタム魚を売却", NamedTextColor.GRAY)));
        tagAction(sellAllBtn, "SELL_ALL", "");
        inv.setItem(SLOT_PRIMARY_ACTION, sellAllBtn);
        return maxPage;
    }

    private int fillShop(Player player, Inventory inv) {
        List<FishingShopCatalog.ShopItem> items = FishingShopCatalog.all();
        int[] cardSlots = {11, 12, 14, 15, 29, 33};
        for (int i = 0; i < items.size() && i < cardSlots.length; i++) {
            FishingShopCatalog.ShopItem s = items.get(i);
            List<Component> lore = new ArrayList<>();
            lore.add(plain(s.description(), NamedTextColor.GRAY));
            lore.add(plain("数量: ×" + s.bundleCount(), NamedTextColor.AQUA));
            lore.add(plain("価格: " + FishingRodHelper.formatCoins(s.priceCoins()) + " コイン", NamedTextColor.GOLD));
            if (s.displayKitKind() != null) {
                lore.add(plain("設備: 建築士『トビ』解放後の共通購入（郵便 /fugu claim で受取）", NamedTextColor.YELLOW));
            }
            lore.add(plain("クリックで購入", NamedTextColor.GREEN));
            ItemStack btn = iconItem(s.material(), s.jaName(), NamedTextColor.AQUA, lore);
            tagAction(btn, "BUY", s.id());
            inv.setItem(cardSlots[i], btn);
        }
        return 0;
    }

    private int fillRecords(Holder holder, Inventory inv) {
        Map<String, FishingDatabase.WorldRecord> records = Map.of();
        try {
            records = database.getAllWorldRecords();
        } catch (IOException ignored) {
        }
        List<FishSpecies> all = FishCatalog.all();
        int perPage = BODY_END - BODY_START + 1;
        int maxPage = Math.max(0, (all.size() - 1) / perPage);
        holder.page = Math.max(0, Math.min(holder.page, maxPage));
        int start = holder.page * perPage;
        for (int i = 0; i < perPage && start + i < all.size(); i++) {
            FishSpecies sp = all.get(start + i);
            FishingDatabase.WorldRecord wr = records.get(sp.id());
            List<Component> lore = new ArrayList<>();
            lore.add(plain("レア度: " + sp.rarity().jaLabel(), rarityTextColor(sp.rarity())));
            if (wr != null) {
                lore.add(plain(String.format(Locale.US, "最大記録: %.1f cm (%.2f kg)", wr.sizeCm(), wr.weightKg()), NamedTextColor.GOLD));
                lore.add(plain("記録保持者: " + wr.holderName(), NamedTextColor.AQUA));
            } else {
                lore.add(plain("まだ記録がありません", NamedTextColor.DARK_GRAY));
            }
            inv.setItem(BODY_START + i, iconItem(sp.material(), sp.jaName(), rarityTextColor(sp.rarity()), lore));
        }
        return maxPage;
    }

    private int fillTourney(Player player, Inventory inv) {
        FishingTournamentService.TourneyStatus st = tourneyService.statusFor(player.getUniqueId());
        List<Component> headerLore = new ArrayList<>();
        if (st.active()) {
            headerLore.add(plain("種目: " + st.modeLabel(), NamedTextColor.AQUA));
            if (!st.targetFishName().isEmpty()) {
                headerLore.add(plain("対象魚: " + st.targetFishName(), NamedTextColor.YELLOW));
            }
            headerLore.add(plain("残り時間: " + FishingTournamentService.formatMmSs(st.remainingSec()), NamedTextColor.GREEN));
            if (st.myRank() > 0) {
                headerLore.add(plain("自分の順位: " + st.myRank() + "位", NamedTextColor.GOLD));
            }
        } else {
            headerLore.add(plain("現在開催待機中", NamedTextColor.GRAY));
            headerLore.add(plain("次の定時開催: あと " + FishingTournamentService.formatMmSs(st.nextAutoSec()), NamedTextColor.AQUA));
            headerLore.add(plain("開始投票: " + st.voteCount() + " / " + st.voteNeeded(), NamedTextColor.YELLOW));
        }
        inv.setItem(13, iconItem(st.active() ? Material.SUNFLOWER : Material.CLOCK, st.active() ? "フィッシング大会 開催中" : "フィッシング大会 待機中", NamedTextColor.GOLD, headerLore));

        inv.setItem(
                11,
                iconItem(
                        Material.PAPER,
                        "賞金案内",
                        NamedTextColor.YELLOW,
                        List.of(
                                plain("1位: " + FishingRodHelper.formatCoins(config.tourneyPrizeFirstCoins()) + "C", NamedTextColor.GOLD),
                                plain("2位: " + FishingRodHelper.formatCoins(config.tourneyPrizeSecondCoins()) + "C", NamedTextColor.WHITE),
                                plain("3位: " + FishingRodHelper.formatCoins(config.tourneyPrizeThirdCoins()) + "C", NamedTextColor.GRAY),
                                plain("参加賞: " + FishingRodHelper.formatCoins(config.tourneyPrizeParticipationCoins()) + "C (1匹以上)", NamedTextColor.GREEN))));

        int[] topSlots = {20, 21, 22, 23, 24};
        List<FishingTournamentService.LeaderboardEntry> top = st.topEntries();
        for (int i = 0; i < topSlots.length; i++) {
            if (i < top.size()) {
                FishingTournamentService.LeaderboardEntry e = top.get(i);
                inv.setItem(
                        topSlots[i],
                        iconItem(
                                Material.PLAYER_HEAD,
                                e.rank() + "位: " + e.playerName(),
                                NamedTextColor.AQUA,
                                List.of(plain("スコア: " + e.scoreText(), NamedTextColor.GOLD), plain("釣獲数: " + e.catches() + "匹", NamedTextColor.GRAY))));
            } else {
                inv.setItem(topSlots[i], iconItem(Material.LIGHT_GRAY_STAINED_GLASS_PANE, (i + 1) + "位: ---", NamedTextColor.DARK_GRAY, List.of()));
            }
        }

        ItemStack voteBtn =
                iconItem(
                        Material.EMERALD,
                        "大会開催に投票 (" + st.voteCount() + "/" + st.voteNeeded() + ")",
                        NamedTextColor.GREEN,
                        List.of(plain("待機中に投票で即開催（CD 30分）", NamedTextColor.GRAY)));
        tagAction(voteBtn, "VOTE_TOURNEY", "");
        inv.setItem(SLOT_PRIMARY_ACTION, voteBtn);
        return 0;
    }

    private int fillTanks(Player player, Holder holder, Inventory inv) {
        List<FishingDatabase.DisplayRecord> list = displayManager.displaysOf(player.getUniqueId());
        int perPage = BODY_END - BODY_START + 1;
        int maxPage = Math.max(0, (list.size() - 1) / perPage);
        holder.page = Math.max(0, Math.min(holder.page, maxPage));
        int start = holder.page * perPage;
        for (int i = 0; i < perPage && start + i < list.size(); i++) {
            FishingDatabase.DisplayRecord rec = list.get(start + i);
            int maxFish = rec.kind() == DisplayKitKind.AQUARIUM ? config.maxFishPerAquarium() : 1;
            List<Component> lore = new ArrayList<>();
            lore.add(plain("種別: " + rec.kind().jaName(), NamedTextColor.AQUA));
            lore.add(plain("場所: " + rec.world() + " (" + rec.x() + ", " + rec.y() + ", " + rec.z() + ")", NamedTextColor.GRAY));
            lore.add(plain("格納魚: " + rec.fishList().size() + " / " + maxFish + " 匹", NamedTextColor.GREEN));
            if (!rec.fishList().isEmpty()) {
                StoredFish big = rec.fishList().get(0);
                for (StoredFish f : rec.fishList()) {
                    if (f.sizeCm() > big.sizeCm()) {
                        big = f;
                    }
                }
                String name = FishCatalog.find(big.fishId()).map(FishSpecies::jaName).orElse(big.fishId());
                lore.add(plain(String.format(Locale.US, "最大魚: %s (%.1f cm)", name, big.sizeCm()), NamedTextColor.GOLD));
            }
            lore.add(plain("Shift+左クリックで安全回収", NamedTextColor.YELLOW));
            ItemStack item = iconItem(rec.kind().material(), rec.kind().jaName() + " [" + rec.id() + "]", NamedTextColor.AQUA, lore);
            tagAction(item, "REMOVE_DISPLAY", rec.id());
            inv.setItem(BODY_START + i, item);
        }
        return maxPage;
    }

    private ItemStack buildStatusCard(Player player, int page, int maxPage) {
        long balance = economy.balanceCoins(player.getUniqueId());
        long soldCoins = 0L;
        int discovered = 0;
        try {
            soldCoins = config.minorToCoins(database.getDailySoldMinor(player.getUniqueId(), FishingDatabase.dayKey(Instant.now())));
            discovered = database.countDiscoveredSpecies(player.getUniqueId());
        } catch (IOException ignored) {
        }
        int displays = displayManager.displaysOf(player.getUniqueId()).size();
        List<Component> lore = List.of(
                plain("所持金: " + FishingRodHelper.formatCoins(balance) + " コイン", NamedTextColor.GOLD),
                plain("図鑑: " + discovered + " / " + FishCatalog.TOTAL_SPECIES + " 種", NamedTextColor.AQUA),
                plain("本日売却: " + FishingRodHelper.formatCoins(soldCoins) + " / " + FishingRodHelper.formatCoins(config.dailySellLimitCoins()) + " C", NamedTextColor.GREEN),
                plain("水槽・魚拓: " + displays + " / " + config.maxDisplaysPerPlayer() + " 台", NamedTextColor.LIGHT_PURPLE),
                plain("ページ: " + (page + 1) + " / " + (maxPage + 1), NamedTextColor.GRAY));
        return iconItem(Material.NAME_TAG, "釣り師ステータス", NamedTextColor.YELLOW, lore);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        ClickType click = event.getClick();
        if (click == ClickType.DOUBLE_CLICK || click == ClickType.MIDDLE || click == ClickType.UNKNOWN) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - holder.lastClickMs < CLICK_DEBOUNCE_MS) {
            return;
        }
        holder.lastClickMs = now;

        int raw = event.getRawSlot();
        switch (raw) {
            case SLOT_TAB_DEX -> switchTab(player, holder, FishingSnapshot.TAB_DEX);
            case SLOT_TAB_MARKET -> switchTab(player, holder, FishingSnapshot.TAB_MARKET);
            case SLOT_TAB_SHOP -> switchTab(player, holder, FishingSnapshot.TAB_SHOP);
            case SLOT_TAB_RECORDS -> switchTab(player, holder, FishingSnapshot.TAB_RECORDS);
            case SLOT_TAB_TOURNEY -> switchTab(player, holder, FishingSnapshot.TAB_TOURNEY);
            case SLOT_TAB_TANKS -> switchTab(player, holder, FishingSnapshot.TAB_TANKS);
            case SLOT_MINIGAME_TOGGLE -> {
                if (isBoundaryDenied(player)) {
                    return;
                }
                boolean next = gameplayService.toggleMinigame(player.getUniqueId(), null);
                player.sendMessage(plain("引き上げミニゲームを " + (next ? "ON" : "OFF") + " にしました", NamedTextColor.AQUA));
                fill(player, holder);
            }
            case SLOT_COMPANION_SWITCH -> {
                if (isBoundaryDenied(player)) {
                    return;
                }
                if (companionBridge != null
                        && player.getListeningPluginChannels().contains(FishingWireCodec.S2C_CHANNEL)) {
                    gameplayService.setClassicUi(player.getUniqueId(), false);
                    player.closeInventory();
                    companionBridge.openTerminal(player, holder.tab, null);
                }
            }
            case SLOT_CLOSE -> player.closeInventory();
            case SLOT_PREV -> {
                if (holder.page > 0) {
                    holder.page--;
                    fill(player, holder);
                }
            }
            case SLOT_NEXT -> {
                holder.page++;
                fill(player, holder);
            }
            default -> handleBodyClick(player, holder, raw, event.getCurrentItem(), click);
        }
    }

    /** Sends the Japanese boundary message and returns true when the action must be denied. */
    private boolean isBoundaryDenied(Player player) {
        FishingBoundaryGuard.Verdict verdict = FishingBoundaryGuard.evaluate(player);
        if (FishingBoundaryGuard.isAllowed(verdict)) {
            return false;
        }
        player.sendMessage(plain(FishingBoundaryGuard.messageFor(verdict), NamedTextColor.RED));
        return true;
    }

    private void switchTab(Player player, Holder holder, String targetTab) {
        if (!targetTab.equals(holder.tab)) {
            holder.tab = targetTab;
            reopenOrRefresh(player, holder, true);
        }
    }

    private void handleBodyClick(Player player, Holder holder, int raw, ItemStack clicked, ClickType click) {
        if (FishingSnapshot.TAB_DEX.equals(holder.tab) && raw == SLOT_DEX_FILTER) {
            int idx = 0;
            for (int i = 0; i < FILTERS.length; i++) {
                if (FILTERS[i].equals(holder.filter)) {
                    idx = (i + 1) % FILTERS.length;
                    break;
                }
            }
            holder.filter = FILTERS[idx];
            holder.page = 0;
            fill(player, holder);
            return;
        }
        if (clicked == null || clicked.getType().isAir() || !clicked.hasItemMeta()) {
            return;
        }
        var pdc = clicked.getItemMeta().getPersistentDataContainer();
        String kind = pdc.get(actionKindKey, PersistentDataType.STRING);
        String arg = pdc.get(actionArgKey, PersistentDataType.STRING);
        if (kind == null) {
            return;
        }
        // B-257 confirm-time re-check: every tagged body action is mutating (sell/buy/claim/
        // vote/remove), so it is judged with the player's current world even if this GUI was
        // opened on the surface and stayed open. The services re-check again before mutating.
        if (isBoundaryDenied(player)) {
            return;
        }
        switch (kind) {
            case "MILESTONE" -> {
                int count = parseIntSafe(arg, -1);
                var res = gameplayService.claimMilestone(player, count);
                player.sendMessage(plain(res.message(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                fill(player, holder);
            }
            case "SELL_SLOT" -> {
                int slot = parseIntSafe(arg, -1);
                var res = gameplayService.sellSlot(player, slot);
                player.sendMessage(plain(res.message(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.RED));
                fill(player, holder);
            }
            case "SELL_ALL" -> {
                var res = gameplayService.sellAll(player);
                player.sendMessage(plain(res.message(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                fill(player, holder);
            }
            case "BUY" -> {
                if (FishingEquipmentProvider.isEquipmentItemId(arg)) {
                    handleEquipmentBuy(player, holder, arg);
                } else {
                    var res = gameplayService.buyShopItem(player, arg);
                    player.sendMessage(plain(res.message(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.RED));
                    fill(player, holder);
                }
            }
            case "VOTE_TOURNEY" -> {
                var res = tourneyService.voteToStart(player);
                player.sendMessage(plain(res.message(), res.accepted() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
                fill(player, holder);
            }
            case "REMOVE_DISPLAY" -> {
                if (click == ClickType.SHIFT_LEFT) {
                    var res = displayManager.removeDisplay(arg, player, player.hasPermission("fugu.fishing.admin"));
                    player.sendMessage(plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                    fill(player, holder);
                } else {
                    player.sendMessage(plain("安全回収するには Shift+左クリック してください", NamedTextColor.YELLOW));
                }
            }
            default -> {}
        }
    }

    /** B-238: equipment kits purchase only via the common facade (Fail-Closed, Core mail). */
    private void handleEquipmentBuy(Player player, Holder holder, String itemId) {
        if (isBoundaryDenied(player)) {
            return;
        }
        if (!player.hasPermission("fugu.villager.buy")) {
            player.sendMessage(plain("設備購入の権限がありません", NamedTextColor.RED));
            return;
        }
        player.sendMessage(plain("購入手続き中...", NamedTextColor.AQUA));
        gameplayService
                .buyEquipmentCommonAsync(player, itemId, 0L)
                .whenComplete(
                        (result, err) -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            try {
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err == null && result != null && result.ok()) {
                                                        player.sendMessage(
                                                                plain(
                                                                        "購入が確定しました。`/fugu claim` で受け取れます",
                                                                        NamedTextColor.GREEN));
                                                        player.playSound(
                                                                player.getLocation(),
                                                                org.bukkit.Sound.ENTITY_VILLAGER_YES,
                                                                0.8f,
                                                                1.15f);
                                                    } else {
                                                        dev.fugu.api.trader.EquipmentRejectReason reason =
                                                                result != null
                                                                                && result
                                                                                        .rejectReasonOrNull()
                                                                                != null
                                                                        ? result.rejectReasonOrNull()
                                                                        : dev.fugu.api.trader
                                                                                .EquipmentRejectReason
                                                                                .SERVER_CONTRACT_UNSUPPORTED;
                                                        player.sendMessage(
                                                                plain(
                                                                        FishingEquipmentProvider
                                                                                .rejectMessage(reason),
                                                                        NamedTextColor.RED));
                                                    }
                                                    fill(player, holder);
                                                });
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .log(
                                                java.util.logging.Level.FINE,
                                                "equipment purchase completion scheduling failed",
                                                ex);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder holder
                && holder.inventory == event.getInventory()) {
            openHolders.remove(holder.playerId, holder);
        }
    }

    private Component titleFor(String tab) {
        String label = switch (tab) {
            case FishingSnapshot.TAB_MARKET -> "魚市場売却";
            case FishingSnapshot.TAB_SHOP -> "釣り具店";
            case FishingSnapshot.TAB_RECORDS -> "世界記録";
            case FishingSnapshot.TAB_TOURNEY -> "釣り大会";
            case FishingSnapshot.TAB_TANKS -> "水槽・魚拓";
            default -> "魚図鑑";
        };
        return Component.text("本格釣り｜" + label, TITLE_COLOR).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack tabButton(Material mat, String label, boolean selected) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plain(label, selected ? NamedTextColor.GOLD : NamedTextColor.GRAY));
        if (selected) {
            meta.setEnchantmentGlintOverride(true);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack iconItem(Material mat, String name, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plain(name, color));
        if (lore != null && !lore.isEmpty()) {
            meta.lore(lore);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private void tagAction(ItemStack item, String kind, String arg) {
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(actionKindKey, PersistentDataType.STRING, kind);
        meta.getPersistentDataContainer().set(actionArgKey, PersistentDataType.STRING, arg == null ? "" : arg);
        item.setItemMeta(meta);
    }

    private static ItemStack filler() {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        meta.displayName(Component.empty());
        pane.setItemMeta(meta);
        return pane;
    }

    private static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static NamedTextColor rarityTextColor(FishRarity rarity) {
        return switch (rarity) {
            case COMMON -> NamedTextColor.WHITE;
            case UNCOMMON -> NamedTextColor.GREEN;
            case RARE -> NamedTextColor.BLUE;
            case EPIC -> NamedTextColor.DARK_PURPLE;
            case LEGENDARY -> NamedTextColor.GOLD;
        };
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ex) {
            return fallback;
        }
    }
}
