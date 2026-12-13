package dev.fugu.villager;

import dev.fugu.villager.ShopWireCodec.BuyEntry;
import dev.fugu.villager.ShopWireCodec.ChatLine;
import dev.fugu.villager.ShopWireCodec.DeliveryCard;
import dev.fugu.villager.ShopWireCodec.SellEntry;
import dev.fugu.villager.ShopWireCodec.ShopAction;
import dev.fugu.villager.ShopWireCodec.ShopSnapshot;
import dev.fugu.villager.ShopWireCodec.TraderCard;
import dev.fugu.villager.TraderHaggleStore.HaggleState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion 2-pane shop bridge over {@code fugu:shop_s2c} ({@code FSH1}) and {@code
 * fugu:shop_c2s} ({@code FSA1}).
 *
 * <p>Detects Companion capability via {@code getListeningPluginChannels().contains("fugu:shop_s2c")}
 * unless the player opted into {@code /shop classic}. Non-Companion players and bots keep the
 * existing chest GUI unchanged.
 */
public final class ShopCompanionBridge implements Listener, PluginMessageListener {
    public static final int PAGE_SIZE = 45;
    private static final Set<String> V2_MODELS = Set.of("general", "blackmarket", "potion");

    record SlotExpectation(
            String material, int count, long unitSellMinor, String fingerprint) {}

    static final class SessionState {
        String view = "HUB";
        String traderId = "";
        String searchQuery = "";
        int page = 0;
        String notice = "";
        boolean aiThinking = false;
        boolean open = true;
        final Map<Integer, SlotExpectation> sellExpectations = new ConcurrentHashMap<>();
    }

    private final FuguVillagerBridgePlugin plugin;
    private final TraderHaggleService haggleService;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();

    public ShopCompanionBridge(
            FuguVillagerBridgePlugin plugin, TraderHaggleService haggleService) {
        this.plugin = plugin;
        this.haggleService = haggleService;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, ShopWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, ShopWireCodec.C2S_CHANNEL, this);
    }

    public void stop() {
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, ShopWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, ShopWireCodec.C2S_CHANNEL, this);
        sessions.clear();
    }

    public boolean isClassic(UUID playerId) {
        return playerId != null && classicOptOut.contains(playerId);
    }

    public boolean toggleClassic(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (classicOptOut.remove(id)) {
            return false;
        }
        classicOptOut.add(id);
        sessions.remove(id);
        return true;
    }

    public boolean isCompanionCapable(Player player) {
        return isCompanionCapable(
                player != null && player.isOnline(),
                player != null && player.getListeningPluginChannels().contains(ShopWireCodec.S2C_CHANNEL),
                player != null && classicOptOut.contains(player.getUniqueId()));
    }

    static boolean isCompanionCapable(boolean online, boolean listeningShopS2c, boolean classicOptedOut) {
        return online && listeningShopS2c && !classicOptedOut;
    }

    public void openHub(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.view = "HUB";
        st.traderId = "";
        st.page = 0;
        st.notice = "";
        st.aiThinking = false;
        pushSnapshot(player, st);
    }

    public void openTrader(Player player, TraderDefinition def, String tab, int page) {
        if (player == null || def == null || !player.isOnline()) {
            return;
        }
        if (!plugin.traders().isUnlocked(player, def.id())) {
            SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
            st.open = true;
            st.view = "HUB";
            st.traderId = "";
            st.page = 0;
            st.notice = def.displayName() + " は未解放です。拠点のNPCを訪問してください";
            st.aiThinking = false;
            pushSnapshot(player, st);
            return;
        }
        int tier = plugin.traders().tier(player, def.id());
        haggleService.stateOf(player.getUniqueId(), def, tier);
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.view = normalizeTraderTab(tab);
        st.traderId = def.id();
        st.page = Math.max(0, page);
        st.notice = "";
        st.aiThinking = false;
        pushSnapshot(player, st);
    }

    public void openSearch(Player player, String query, int page) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.view = "SEARCH";
        st.searchQuery = query == null ? "" : query.trim();
        st.page = Math.max(0, page);
        st.notice = "";
        st.aiThinking = false;
        pushSnapshot(player, st);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!plugin.getConfig().getBoolean("enabled", true)) {
            return;
        }
        if (!ShopWireCodec.C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        if (!player.hasPermission("fugu.villager.use") && !player.isOp()) {
            return;
        }
        ShopAction action;
        try {
            action = ShopWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger()
                    .warning("Invalid shop_c2s from " + player.getName() + ": " + ex.getMessage());
            return;
        }
        handleAction(player, action);
    }

    void handleAction(Player player, ShopAction action) {
        if ("SELL".equals(action.type())) {
            handleSell(player, action);
            return;
        }
        UUID id = player.getUniqueId();
        SessionState st = sessions.computeIfAbsent(id, k -> new SessionState());
        switch (action.type()) {
            case "CLOSE" -> {
                st.open = false;
                sessions.remove(id);
            }
            case "OPEN_HUB" -> openHub(player);
            case "OPEN_TRADER" -> {
                TraderDefinition def = plugin.traders().get(action.traderId()).orElse(null);
                if (def == null) {
                    st.view = "HUB";
                    st.notice = "トレーダーが見つかりません";
                    pushSnapshot(player, st);
                    return;
                }
                openTrader(player, def, action.arg().isBlank() ? "BUY" : action.arg(), Math.max(0, action.index()));
            }
            case "TAB" -> {
                String tab = action.arg().trim().toUpperCase(Locale.ROOT);
                if ("HUB".equals(tab)) {
                    openHub(player);
                    return;
                }
                String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
                TraderDefinition def = plugin.traders().get(targetId).orElse(null);
                if (def == null) {
                    openHub(player);
                    return;
                }
                openTrader(player, def, tab, 0);
            }
            case "SEARCH" -> openSearch(player, action.arg(), 0);
            case "PAGE" -> {
                st.open = true;
                st.page = Math.max(0, action.index());
                st.notice = "";
                pushSnapshot(player, st);
            }
            case "CLASSIC" -> {
                classicOptOut.add(id);
                st.open = false;
                pushSnapshot(player, st);
                sessions.remove(id);
                String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
                TraderDefinition def = plugin.traders().get(targetId).orElse(null);
                if (def != null && plugin.traders().isUnlocked(player, def.id())) {
                    VillagerTradeGui.Tab guiTab =
                            "SELL".equals(st.view) ? VillagerTradeGui.Tab.SELL : VillagerTradeGui.Tab.BUY;
                    plugin.tradeGui().openTrader(player, def, guiTab, st.page);
                } else {
                    plugin.shopHubGui().openHub(player);
                }
            }
            case "BUY" -> handleBuy(player, st, action);
            case "DELIVERY" -> handleDelivery(player, st, action);
            case "TALK" -> handleTalk(player, st, action);
            default -> {}
        }
    }

    static boolean hasBuyPermission(boolean hasPerm, boolean isOp) {
        return hasPerm || isOp;
    }

    static boolean hasSellPermission(boolean hasPerm, boolean isOp) {
        return hasPerm || isOp;
    }

    private void handleBuy(Player player, SessionState st, ShopAction action) {
        if (!hasBuyPermission(player.hasPermission("fugu.villager.buy"), player.isOp())) {
            st.notice = "購入権限がありません (fugu.villager.buy)";
            pushSnapshot(player, st);
            return;
        }
        String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
        TraderDefinition def = plugin.traders().get(targetId).orElse(null);
        if (def == null || !plugin.traders().isUnlocked(player, def.id())) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        plugin.purchaseService()
                .tryCompanionBuy(
                        player,
                        def,
                        action.index(),
                        Math.max(1, action.quantity()),
                        result -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            SessionState cur = sessions.get(player.getUniqueId());
                            if (cur == null || !cur.open) {
                                return;
                            }
                            if (result.ok()) {
                                int tier = plugin.traders().tier(player, def.id());
                                TraderPersonality p =
                                        TraderPersonality.forTrader(def.id(), def.name(), def.genre());
                                String line =
                                        p.buyReaction(
                                                result.itemName(),
                                                plugin.purchaseService()
                                                        .pricing()
                                                        .formatMajor(result.priceMinor()));
                                haggleService.recordReaction(
                                        player.getUniqueId(), def, tier, line, "HAPPY");
                            }
                            cur.notice = result.message();
                            pushSnapshot(player, cur);
                        });
    }

    private void handleSell(Player player, ShopAction action) {
        SessionState session = sessions.get(player.getUniqueId());
        if (session == null || !session.open) {
            return;
        }
        if (!hasSellPermission(player.hasPermission("fugu.villager.sell"), player.isOp())) {
            session.notice = "売却権限がありません (fugu.villager.sell)";
            pushSnapshot(player, session);
            return;
        }
        String traderId = action.traderId();
        if (!isValidSellSession(session, traderId)) {
            session.notice = "売却画面を開き直してください";
            pushSnapshot(player, session);
            return;
        }
        TraderDefinition def = plugin.traders().get(traderId).orElse(null);
        if (def == null || !plugin.traders().isUnlocked(player, def.id())) {
            session.notice = "このトレーダーは未解放です";
            pushSnapshot(player, session);
            return;
        }
        int slot = action.index();
        int quantity = Math.max(1, action.quantity());
        if (slot < 0 || slot >= 36) {
            session.notice = "インベントリが変化したため売却を中断しました。一覧を更新しました";
            pushSnapshot(player, session);
            return;
        }
        ItemStack liveStack = player.getInventory().getItem(slot);
        SlotExpectation expected = session.sellExpectations.get(slot);
        if (liveStack == null
                || InventoryFit.isAir(liveStack.getType())
                || liveStack.getAmount() < quantity
                || expected == null) {
            session.notice = "インベントリが変化したため売却を中断しました。一覧を更新しました";
            pushSnapshot(player, session);
            return;
        }
        TraderSellService.SlotAppraisal liveAppraisal =
                plugin.traderSell().appraiseSlot(player, def, liveStack);
        String liveFingerprint = slotFingerprint(liveStack);
        if (!matchesSlotExpectation(
                expected,
                liveStack.getType().name(),
                liveStack.getAmount(),
                quantity,
                liveAppraisal.sellable(),
                liveAppraisal.unitSellMinor(),
                liveFingerprint)) {
            session.notice = "インベントリが変化したため売却を中断しました。一覧を更新しました";
            pushSnapshot(player, session);
            return;
        }
        plugin.traderSell()
                .sellCompanionSlot(
                        player,
                        def,
                        slot,
                        quantity,
                        result -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            SessionState cur = sessions.get(player.getUniqueId());
                            if (cur == null || !cur.open) {
                                return;
                            }
                            if (result.ok()) {
                                int tier = plugin.traders().tier(player, def.id());
                                TraderPersonality p =
                                        TraderPersonality.forTrader(def.id(), def.name(), def.genre());
                                String line =
                                        p.sellReaction(
                                                result.itemName(),
                                                plugin.purchaseService()
                                                        .pricing()
                                                        .formatMajor(result.totalMinor()));
                                haggleService.recordReaction(
                                        player.getUniqueId(), def, tier, line, "HAPPY");
                            }
                            cur.notice = result.message();
                            pushSnapshot(player, cur);
                        });
    }

    private void handleDelivery(Player player, SessionState st, ShopAction action) {
        String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
        TraderDefinition def = plugin.traders().get(targetId).orElse(null);
        if (def == null || !plugin.traders().isUnlocked(player, def.id())) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        plugin.traderDelivery()
                .deliverCompanion(
                        player,
                        def.id(),
                        result -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            SessionState cur = sessions.get(player.getUniqueId());
                            if (cur == null || !cur.open) {
                                return;
                            }
                            if (result.ok()) {
                                int tier = plugin.traders().tier(player, def.id());
                                TraderPersonality p =
                                        TraderPersonality.forTrader(def.id(), def.name(), def.genre());
                                haggleService.recordReaction(
                                        player.getUniqueId(),
                                        def,
                                        tier,
                                        p.deliveryReaction(result.repGain()),
                                        "HAPPY");
                            }
                            cur.notice = result.message();
                            pushSnapshot(player, cur);
                        });
    }

    private void handleTalk(Player player, SessionState st, ShopAction action) {
        String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
        TraderDefinition def = plugin.traders().get(targetId).orElse(null);
        if (def == null || !plugin.traders().isUnlocked(player, def.id())) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        if (haggleService.isInFlight(player.getUniqueId())) {
            st.aiThinking = true;
            st.notice = "相手の返答を待っています…";
            pushSnapshot(player, st);
            return;
        }
        int tier = plugin.traders().tier(player, def.id());
        st.aiThinking = true;
        st.notice = "";
        pushSnapshot(player, st);
        haggleService.submitTalk(
                player,
                def,
                tier,
                action.arg(),
                outcome -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    SessionState cur = sessions.get(player.getUniqueId());
                    if (cur == null) {
                        return;
                    }
                    cur.aiThinking = haggleService.isInFlight(player.getUniqueId());
                    cur.notice = outcome.notice();
                    pushSnapshot(player, cur);
                });
    }

    private void pushSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(ShopWireCodec.S2C_CHANNEL)) {
            return;
        }
        try {
            ShopSnapshot snap = buildSnapshot(player, st);
            byte[] bytes = ShopWireCodec.encodeSnapshotS2C(snap);
            player.sendPluginMessage(plugin, ShopWireCodec.S2C_CHANNEL, bytes);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "shop_s2c send failed player=" + player.getName(), ex);
        }
    }

    ShopSnapshot buildSnapshot(Player player, SessionState st) {
        TraderCatalog catalog = plugin.traders();
        VillagerPricing pricing = plugin.purchaseService().pricing();
        Set<String> unlocked = catalog.unlockedTraders(player);
        long balanceMinor = plugin.purchaseService().playerBalanceMinor(player);
        int scale = catalog.scale();

        List<TraderCard> traderCards = new ArrayList<>();
        for (TraderDefinition d : catalog.all()) {
            int tTier = catalog.tier(player, d.id());
            int tRep = catalog.reputation(player, d.id());
            int tNext = catalog.progression().nextTierPoints(tTier);
            int tDisc = catalog.progression().discountBps(tTier);
            int tHaggle = haggleService.haggleDiscountBps(player.getUniqueId(), d.id(), tTier);
            int itemCount =
                    d.items().size()
                            + (d.includeFuguPotions() && PotionSoftDep.available()
                                    ? PotionSoftDep.pricedKinds().size()
                                    : 0)
                            + (d.includeFuguCooking() && CookingSoftDep.available()
                                    ? CookingSoftDep.utensilIds().size()
                                    : 0);
            String delStatus =
                    catalog.deliveryFor(player, d)
                            .map(o -> o.completed() ? "納品済み" : "納品未")
                            .orElse("納品なし");
            traderCards.add(
                    new TraderCard(
                            d.id(),
                            d.name(),
                            d.genre(),
                            iconMaterialFor(d.id()),
                            unlocked.contains(d.id()),
                            tTier,
                            catalog.progression().tierName(tTier),
                            tRep,
                            tNext,
                            tDisc,
                            tHaggle,
                            itemCount,
                            delStatus,
                            V2_MODELS.contains(d.id())));
        }

        TraderDefinition active =
                st.traderId.isBlank() ? null : catalog.get(st.traderId).orElse(null);
        int tier = active == null ? 0 : catalog.tier(player, active.id());
        int rep = active == null ? 0 : catalog.reputation(player, active.id());
        int nextTier = active == null ? 0 : catalog.progression().nextTierPoints(tier);
        int tierDisc = active == null ? 0 : catalog.progression().discountBps(tier);
        String tierName = catalog.progression().tierName(tier);
        HaggleState haggle =
                active == null
                        ? HaggleState.initial(0)
                        : haggleService.stateOf(player.getUniqueId(), active, tier);

        String emotion = st.aiThinking ? "THINKING" : haggle.lastEmotion();
        String speech =
                active == null
                        ? "ようこそ！気になる商人を選んでね！"
                        : haggle.lastSpeech();
        List<ChatLine> chatLog = new ArrayList<>();
        for (TraderHaggleStore.ChatEntry e : haggle.chatLog()) {
            chatLog.add(new ChatLine(e.speaker(), e.text(), e.fromPlayer()));
        }

        List<BuyEntry> buyItems = new ArrayList<>();
        List<SellEntry> sellItems = new ArrayList<>();
        DeliveryCard deliveryCard = DeliveryCard.EMPTY;
        int totalPages = 1;
        int clampedPage = 0;

        st.sellExpectations.clear();
        if ("SEARCH".equals(st.view)) {
            List<TraderSearch.Result> matches = TraderSearch.search(catalog, st.searchQuery);
            totalPages = Math.max(1, (matches.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            clampedPage = Math.max(0, Math.min(st.page, totalPages - 1));
            int from = clampedPage * PAGE_SIZE;
            for (int i = from; i < matches.size() && i < from + PAGE_SIZE; i++) {
                TraderSearch.Result r = matches.get(i);
                buyItems.add(
                        toSearchBuyEntry(
                                player,
                                catalog,
                                pricing,
                                r,
                                unlocked.contains(r.trader().id())));
            }
        } else if (active != null) {
            deliveryCard = buildDeliveryCard(player, catalog, active);
            if ("SELL".equals(st.view)) {
                ItemStack[] storage = player.getInventory().getStorageContents();
                for (int slot = 0; slot < Math.min(36, storage.length); slot++) {
                    ItemStack stack = storage[slot];
                    if (stack == null || InventoryFit.isAir(stack.getType()) || stack.getAmount() < 1) {
                        continue;
                    }
                    TraderSellService.SlotAppraisal app =
                            plugin.traderSell().appraiseSlot(player, active, stack);
                    st.sellExpectations.put(
                            slot,
                            new SlotExpectation(
                                    stack.getType().name(),
                                    stack.getAmount(),
                                    app.unitSellMinor(),
                                    slotFingerprint(stack)));
                    sellItems.add(
                            toSellEntry(
                                    slot,
                                    displayNameForStack(stack),
                                    stack.getType().name(),
                                    stack.getAmount(),
                                    app,
                                    buildSellSummaryLines(stack),
                                    TraderEnchantments.hasAnyCurse(stack)));
                }
            } else {
                List<BuyEntry> allBuy = buildBuyList(player, catalog, pricing, active, tier);
                totalPages = Math.max(1, (allBuy.size() + PAGE_SIZE - 1) / PAGE_SIZE);
                clampedPage = Math.max(0, Math.min(st.page, totalPages - 1));
                int from = clampedPage * PAGE_SIZE;
                for (int i = from; i < allBuy.size() && i < from + PAGE_SIZE; i++) {
                    buyItems.add(allBuy.get(i));
                }
            }
        }

        return new ShopSnapshot(
                st.open,
                st.view,
                active == null ? "" : active.id(),
                active == null ? "" : active.name(),
                active == null ? "" : active.genre(),
                active == null ? "general" : (active.model().isBlank() ? active.id() : active.model()),
                tier,
                tierName,
                rep,
                nextTier,
                tierDisc,
                active == null ? 0 : haggle.discountBps(),
                haggle.mood(),
                haggle.turnsUsed(),
                haggleService.config().maxTurnsPerDay(),
                haggle.locked(),
                st.aiThinking,
                emotion,
                speech,
                balanceMinor,
                scale,
                st.searchQuery,
                clampedPage,
                totalPages,
                st.notice,
                traderCards,
                buyItems,
                sellItems,
                deliveryCard,
                chatLog);
    }

    private List<BuyEntry> buildBuyList(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderDefinition def,
            int tier) {
        List<BuyEntry> out = new ArrayList<>();
        String period = TraderRestockService.dayKey(Instant.now());
        List<TraderItem> items = def.items();
        for (int idx = 0; idx < items.size(); idx++) {
            TraderItem item = items.get(idx);
            out.add(toBuyEntry(player, catalog, pricing, def, item, idx, tier, period, true));
        }
        int potionCount = 0;
        if (def.includeFuguPotions() && PotionSoftDep.available()) {
            List<String> kinds = PotionSoftDep.pricedKinds();
            potionCount = kinds.size();
            for (int p = 0; p < kinds.size(); p++) {
                out.add(
                        toPotionBuyEntry(
                                player,
                                catalog,
                                pricing,
                                def,
                                kinds.get(p),
                                items.size() + p,
                                tier,
                                period,
                                true));
            }
        }
        if (def.includeFuguCooking() && CookingSoftDep.available()) {
            List<String> utensils = CookingSoftDep.utensilIds();
            for (int c = 0; c < utensils.size(); c++) {
                out.add(
                        toCookingBuyEntry(
                                player,
                                catalog,
                                pricing,
                                def,
                                utensils.get(c),
                                items.size() + potionCount + c,
                                tier,
                                period,
                                true));
            }
        }
        return out;
    }

    private BuyEntry toSearchBuyEntry(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderSearch.Result r,
            boolean traderUnlocked) {
        TraderDefinition def = r.trader();
        int tier = catalog.tier(player, def.id());
        String period = TraderRestockService.dayKey(Instant.now());
        if (r.isCooking()) {
            return toCookingBuyEntry(
                    player,
                    catalog,
                    pricing,
                    def,
                    r.cookingUtensilId(),
                    r.traderSlotIndex(),
                    tier,
                    period,
                    traderUnlocked);
        }
        if (r.isPotion()) {
            return toPotionBuyEntry(
                    player,
                    catalog,
                    pricing,
                    def,
                    r.potionKindId(),
                    r.traderSlotIndex(),
                    tier,
                    period,
                    traderUnlocked);
        }
        return toBuyEntry(
                player,
                catalog,
                pricing,
                def,
                r.item(),
                r.traderSlotIndex(),
                tier,
                period,
                traderUnlocked);
    }

    private BuyEntry toBuyEntry(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderDefinition def,
            TraderItem item,
            int index,
            int tier,
            String period,
            boolean traderUnlocked) {
        boolean lockedByTier = item.minTier() > tier;
        int maxStock = Math.max(1, item.stock());
        int used = catalog.globalUsed(def.id(), item.key(), period);
        int remaining = Math.max(0, maxStock - used);
        int limit = catalog.purchaseLimit(tier, item.basic());
        int bought = catalog.purchased(player, def.id(), item.key(), period);
        long basePrice = 0L;
        long finalPrice = 0L;
        String breakdown;
        Optional<TraderCatalog.TraderQuote> quoted =
                lockedByTier
                        ? catalog.quoteFixedPreview(player, def, item)
                        : catalog.quoteFixed(player, def, item);
        if (quoted.isPresent()) {
            TraderCatalog.TraderQuote q = quoted.get();
            basePrice = preDiscountMinor(q);
            finalPrice = q.amountMinor();
            breakdown =
                    lockedByTier
                            ? "必要ティア: Tier " + item.minTier()
                            : formatDiscountBreakdown(
                                    q.fixedPrice(),
                                    pricing.formatMajor(q.baseMinor()),
                                    q.factor(),
                                    q.discountBps(),
                                    q.haggleDiscountBps());
        } else {
            breakdown = lockedByTier ? "必要ティア: Tier " + item.minTier() : "価格未設定";
        }
        String displayName =
                item.isBag()
                        ? "バックパック [" + item.normalizedBagRarity() + "]"
                        : item.material().name();
        List<String> lore = new ArrayList<>();
        if (item.enchantment() != null) {
            lore.add("エンチャント: " + item.enchantment() + " Lv" + item.enchantmentLevel());
        }
        if (item.potionType() != null) {
            lore.add("ポーション: " + item.potionType());
        }
        if (item.basic()) {
            lore.add("基本資材");
        }
        return new BuyEntry(
                index,
                item.key(),
                displayName,
                item.material().name(),
                Math.max(1, item.amount()),
                basePrice,
                finalPrice,
                breakdown,
                remaining,
                maxStock,
                bought,
                limit,
                item.basic(),
                item.minTier(),
                lockedByTier,
                false,
                lore,
                def.id(),
                def.displayName(),
                traderUnlocked);
    }

    private BuyEntry toPotionBuyEntry(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderDefinition def,
            String kindId,
            int index,
            int tier,
            String period,
            boolean traderUnlocked) {
        String itemKey = TraderPotionRules.itemKey(kindId);
        long baseMinor = TraderPotionRules.baseBuyMinor(PotionSoftDep.priceCoins(kindId), catalog.scale());
        long finalMinor = catalog.quoteFuguPotionMinor(player, def, kindId);
        int maxStock = TraderPotionRules.DEFAULT_STOCK;
        int used = catalog.globalUsed(def.id(), itemKey, period);
        int remaining = Math.max(0, maxStock - used);
        int limit = catalog.purchaseLimit(tier, TraderPotionRules.DEFAULT_BASIC);
        int bought = catalog.purchased(player, def.id(), itemKey, period);
        int tierBps = catalog.progression().discountBps(tier);
        int haggleBps = catalog.haggleDiscountBps(player, def.id());
        String breakdown = formatDiscountBreakdown(true, pricing.formatMajor(baseMinor), 1.0, tierBps, haggleBps);
        ItemStack sample = PotionSoftDep.create(kindId, 1);
        String sampleMatName =
                sample != null && !sample.getType().isAir() ? sample.getType().name() : null;
        String materialName = potionBuyMaterialName(kindId, sampleMatName);
        List<String> notes = potionBuyNotes(kindId);
        return new BuyEntry(
                index,
                itemKey,
                PotionSoftDep.displayName(kindId),
                materialName,
                1,
                baseMinor,
                finalMinor,
                breakdown,
                remaining,
                maxStock,
                bought,
                limit,
                TraderPotionRules.DEFAULT_BASIC,
                TraderPotionRules.MIN_TIER,
                false,
                true,
                notes,
                def.id(),
                def.displayName(),
                traderUnlocked);
    }

    private BuyEntry toCookingBuyEntry(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderDefinition def,
            String utensilId,
            int index,
            int tier,
            String period,
            boolean traderUnlocked) {
        String itemKey = TraderCookingRules.itemKey(utensilId);
        long baseMinor =
                TraderCookingRules.fixedBuyMinor(CookingSoftDep.priceCoins(utensilId), catalog.scale());
        // Fixed list price only: quoteFuguCookingMinor never applies tier/haggle discounts.
        long finalMinor = catalog.quoteFuguCookingMinor(player, def, utensilId);
        int maxStock = TraderCookingRules.DEFAULT_STOCK;
        int used = catalog.globalUsed(def.id(), itemKey, period);
        int remaining = Math.max(0, maxStock - used);
        int limit = catalog.purchaseLimit(tier, TraderCookingRules.DEFAULT_BASIC);
        int bought = catalog.purchased(player, def.id(), itemKey, period);
        String breakdown = cookingBuyBreakdown(pricing.formatMajor(baseMinor));
        ItemStack sample = CookingSoftDep.createUtensil(utensilId);
        String sampleMatName =
                sample != null && !sample.getType().isAir() ? sample.getType().name() : null;
        String materialName = cookingBuyMaterialName(sampleMatName, CookingSoftDep.iconMaterial(utensilId));
        List<String> notes = cookingBuyNotes(utensilId);
        return new BuyEntry(
                index,
                itemKey,
                CookingSoftDep.displayName(utensilId),
                materialName,
                1,
                baseMinor,
                finalMinor,
                breakdown,
                remaining,
                maxStock,
                bought,
                limit,
                TraderCookingRules.DEFAULT_BASIC,
                TraderCookingRules.MIN_TIER,
                false,
                true,
                notes,
                def.id(),
                def.displayName(),
                traderUnlocked);
    }

    static String cookingBuyBreakdown(String baseMajor) {
        return "定価固定 " + baseMajor + "（割引なし）";
    }

    static String cookingBuyMaterialName(String sampleMaterialName, String iconMaterial) {
        if (sampleMaterialName != null
                && !sampleMaterialName.isBlank()
                && !"AIR".equalsIgnoreCase(sampleMaterialName.trim())) {
            return sampleMaterialName.trim();
        }
        if (iconMaterial != null && !iconMaterial.isBlank() && !"AIR".equalsIgnoreCase(iconMaterial.trim())) {
            return iconMaterial.trim();
        }
        return "PAPER";
    }

    static List<String> cookingBuyNotes(String utensilId) {
        List<String> lore = CookingSoftDep.loreLines(utensilId);
        if (lore != null && !lore.isEmpty()) {
            return lore;
        }
        return List.of("設置型調理器具・定価固定・買うだけ");
    }

    static String potionBuyMaterialName(String kindId, String sampleMaterialName) {
        if (sampleMaterialName != null
                && !sampleMaterialName.isBlank()
                && !"AIR".equalsIgnoreCase(sampleMaterialName.trim())) {
            return sampleMaterialName.trim();
        }
        return "alchemy_cauldron".equals(kindId) ? "CAULDRON" : "POTION";
    }

    static List<String> potionBuyNotes(String kindId) {
        return "alchemy_cauldron".equals(kindId)
                ? List.of("2×2専用3Dアトリエ錬金炉・買うだけ")
                : List.of("極端ポーション・買うだけ");
    }

    private DeliveryCard buildDeliveryCard(Player player, TraderCatalog catalog, TraderDefinition def) {
        Optional<TraderCatalog.DeliveryOffer> opt = catalog.deliveryFor(player, def);
        if (opt.isEmpty()) {
            return DeliveryCard.EMPTY;
        }
        TraderCatalog.DeliveryOffer o = opt.get();
        StringBuilder itemNames = new StringBuilder();
        int minReq = 0;
        int minHeld = 0;
        String firstMaterial = o.delivery().require().get(0).material().name();
        for (int i = 0; i < o.delivery().require().size(); i++) {
            TraderRequirement req = o.delivery().require().get(i);
            if (i > 0) itemNames.append(" + ");
            itemNames.append(req.material().name()).append("×").append(req.amount());
            int held = TraderSellService.countPlain(player.getInventory(), req.material());
            if (i == 0 || (held < req.amount() && minHeld >= minReq)) {
                minReq = req.amount();
                minHeld = held;
            }
        }
        String bonusName =
                o.reward().item() != null
                        ? o.reward().item().material().name() + "×" + o.reward().item().amount()
                        : "";
        return new DeliveryCard(
                true,
                o.completed(),
                itemNames.toString(),
                firstMaterial,
                minReq,
                minHeld,
                o.reward().coinsMinor(),
                o.reward().rep(),
                bonusName);
    }

    static long preDiscountMinor(TraderCatalog.TraderQuote q) {
        if (q == null) {
            return 0L;
        }
        if (q.fixedPrice()) {
            return Math.max(1L, q.baseMinor());
        }
        return Math.max(1L, (long) Math.ceil(q.baseMinor() * q.factor()));
    }

    static String formatDiscountBreakdown(
            boolean fixedPrice, String baseMajor, double factor, int tierBps, int haggleBps) {
        int totalBps = tierBps + haggleBps;
        String totalPct = String.format(Locale.ROOT, "%.1f%%", totalBps / 100.0);
        String hagglePart =
                haggleBps == 0
                        ? ""
                        : (haggleBps > 0
                                ? String.format(Locale.ROOT, " (交渉割引 %.1f%%)", haggleBps / 100.0)
                                : String.format(Locale.ROOT, " (割増 +%.1f%%)", -haggleBps / 100.0));
        if (fixedPrice) {
            return "固定 " + baseMajor + " → 割引 " + totalPct + hagglePart;
        }
        return "Oracle " + baseMajor + " ×" + String.format(Locale.ROOT, "%.2f", factor) + " → 割引 " + totalPct + hagglePart;
    }

    static boolean isValidSellSession(SessionState session, String traderId) {
        return session != null
                && isSellSessionMatch(session.open, session.view, session.traderId, traderId);
    }

    static boolean isSellSessionMatch(
            boolean open, String sessionView, String sessionTraderId, String requestTraderId) {
        return open
                && "SELL".equals(sessionView)
                && sessionTraderId != null
                && !sessionTraderId.isBlank()
                && Objects.equals(requestTraderId, sessionTraderId);
    }

    static List<String> buildSellSummaryLines(ItemStack stack) {
        List<String> base = TraderEnchantments.summaryLines(stack, 6);
        String affixLine = TraderEnchantments.craftAffixSummaryLine(stack);
        if (affixLine.isEmpty()) {
            return base;
        }
        List<String> combined = new ArrayList<>(base.size() + 1);
        combined.addAll(base);
        combined.add(affixLine);
        return List.copyOf(combined);
    }

    static String slotFingerprint(ItemStack stack) {
        if (stack == null || InventoryFit.isAir(stack.getType()) || stack.getAmount() < 1) {
            return "";
        }
        return computeSlotFingerprint(
                stack.getType().name(),
                TraderEnchantments.effectiveEnchants(stack),
                TraderEnchantments.isGachaPrize(stack),
                TraderEnchantments.isTraderBought(stack),
                TraderEnchantments.hasAnyCurse(stack),
                TraderEnchantments.raidArtifactValueMinor(stack),
                displayNameForStack(stack),
                TraderEnchantments.bagInstanceId(stack),
                TraderEnchantments.craftAffixRarity(stack),
                TraderEnchantments.craftAffixBody(stack));
    }

    static String computeSlotFingerprint(
            String materialName,
            Map<String, Integer> effectiveEnchants,
            boolean gachaPrize,
            boolean traderBought,
            boolean cursed,
            long raidArtifactValueMinor) {
        return computeSlotFingerprint(
                materialName,
                effectiveEnchants,
                gachaPrize,
                traderBought,
                cursed,
                raidArtifactValueMinor,
                "",
                "",
                "",
                "");
    }

    static String computeSlotFingerprint(
            String materialName,
            Map<String, Integer> effectiveEnchants,
            boolean gachaPrize,
            boolean traderBought,
            boolean cursed,
            long raidArtifactValueMinor,
            String displayName,
            String bagInstanceId) {
        return computeSlotFingerprint(
                materialName,
                effectiveEnchants,
                gachaPrize,
                traderBought,
                cursed,
                raidArtifactValueMinor,
                displayName,
                bagInstanceId,
                "",
                "");
    }

    static String computeSlotFingerprint(
            String materialName,
            Map<String, Integer> effectiveEnchants,
            boolean gachaPrize,
            boolean traderBought,
            boolean cursed,
            long raidArtifactValueMinor,
            String displayName,
            String bagInstanceId,
            String craftAffixRarity,
            String craftAffixBody) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(materialName == null ? "" : materialName).append('|');
        if (effectiveEnchants != null && !effectiveEnchants.isEmpty()) {
            TreeMap<String, Integer> sorted = new TreeMap<>(effectiveEnchants);
            boolean first = true;
            for (Map.Entry<String, Integer> e : sorted.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
        }
        String safeName = displayName == null ? "" : displayName;
        String safeBagId = bagInstanceId == null ? "" : bagInstanceId;
        String safeAffixRarity = craftAffixRarity == null ? "" : craftAffixRarity;
        String safeAffixBody = craftAffixBody == null ? "" : craftAffixBody;
        sb.append('|')
                .append(gachaPrize ? 1 : 0)
                .append('|')
                .append(traderBought ? 1 : 0)
                .append('|')
                .append(cursed ? 1 : 0)
                .append('|')
                .append(raidArtifactValueMinor)
                .append('|')
                .append(safeName.length())
                .append(':')
                .append(safeName)
                .append('|')
                .append(safeBagId.length())
                .append(':')
                .append(safeBagId)
                .append('|')
                .append(safeAffixRarity.length())
                .append(':')
                .append(safeAffixRarity)
                .append('|')
                .append(safeAffixBody.length())
                .append(':')
                .append(safeAffixBody);
        return sb.toString();
    }

    static boolean matchesSlotExpectation(
            SlotExpectation expected,
            String liveMaterial,
            int liveAmount,
            int requestedQty,
            boolean liveSellable,
            long liveUnitSellMinor,
            String liveFingerprint) {
        if (expected == null
                || expected.count() < 1
                || requestedQty < 1
                || liveAmount != expected.count()
                || liveAmount < requestedQty
                || !liveSellable) {
            return false;
        }
        if (!Objects.equals(expected.material(), liveMaterial)) {
            return false;
        }
        if (!Objects.equals(expected.fingerprint(), liveFingerprint)) {
            return false;
        }
        return expected.unitSellMinor() == liveUnitSellMinor && liveUnitSellMinor > 0L;
    }

    static SellEntry toSellEntry(
            int slot,
            String displayName,
            String materialName,
            int count,
            TraderSellService.SlotAppraisal app) {
        return toSellEntry(
                slot, displayName, materialName, count, app, List.of(), false);
    }

    static SellEntry toSellEntry(
            int slot,
            String displayName,
            String materialName,
            int count,
            TraderSellService.SlotAppraisal app,
            List<String> enchantSummary,
            boolean cursed) {
        long totalBonusMinor =
                VillagerPricing.safeAdd(app.enchantBonusMinor(), app.affixBonusMinor());
        return new SellEntry(
                slot,
                displayName,
                materialName,
                count,
                app.unitSellMinor(),
                app.baseMinor(),
                totalBonusMinor,
                app.gachaPrize(),
                app.sellable(),
                app.rejectReason(),
                enchantSummary,
                cursed);
    }

    private static String displayNameForStack(ItemStack stack) {
        if (stack.hasItemMeta() && stack.getItemMeta() != null && stack.getItemMeta().hasDisplayName()) {
            var comp = stack.getItemMeta().displayName();
            if (comp != null) {
                String plain = PlainTextComponentSerializer.plainText().serialize(comp);
                if (!plain.isBlank()) {
                    return plain;
                }
            }
        }
        return stack.getType().name();
    }

    private static String normalizeTraderTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return "BUY";
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return switch (up) {
            case "BUY", "SELL", "DELIVERY" -> up;
            default -> "BUY";
        };
    }

    private static String iconMaterialFor(String traderId) {
        return switch (traderId) {
            case "weapons" -> Material.IRON_SWORD.name();
            case "armor" -> Material.IRON_CHESTPLATE.name();
            case "food" -> Material.BREAD.name();
            case "potion" -> Material.BREWING_STAND.name();
            case "ores" -> Material.DIAMOND.name();
            case "magic" -> Material.ENCHANTED_BOOK.name();
            case "blocks" -> Material.OAK_LOG.name();
            case "blackmarket" -> Material.NETHER_STAR.name();
            case "general" -> Material.BUNDLE.name();
            default -> Material.EMERALD.name();
        };
    }
}
