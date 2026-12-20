package dev.fugu.villager;

import dev.fugu.villager.ShopWireCodec.BuyEntry;
import dev.fugu.villager.ShopWireCodec.ChatLine;
import dev.fugu.villager.ShopWireCodec.DeliveryCard;
import dev.fugu.villager.ShopWireCodec.SellEntry;
import dev.fugu.villager.ShopWireCodec.ShopAction;
import dev.fugu.villager.ShopWireCodec.ShopSnapshot;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.villager.ShopWireCodec.TraderCard;
import dev.fugu.villager.TraderHaggleStore.HaggleState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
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
        /** B-238: bumped on every navigation (hub/trader/search/page); v2 BUYs must present it. */
        long viewEpoch = 0L;
        /** B-238: true once the screen navigated away from a fresh BUY page-0 state. */
        boolean navigatedSinceOpen = false;
        /** Last full BUY list pushed for this session (global trader-slot indices). */
        List<BuyEntry> lastBuyItems = List.of();
        final Map<Integer, SlotExpectation> sellExpectations = new ConcurrentHashMap<>();
        // B-238 quote pre-issuance (Fishing/Cooking bridge pattern): durable quotes are issued
        // asynchronously per (player, itemKey, optionArg, viewEpoch) and cached here; entries
        // render quoteId="" until the quote resolves, then a fresh snapshot is pushed.
        final Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes =
                new ConcurrentHashMap<>();
        final Set<String> pendingEquipmentQuotes = ConcurrentHashMap.newKeySet();
        volatile long equipmentEpoch = -1L;
        /** Async-resolved unlocked set for snapshot cards (epoch-bound; null = unknown). */
        volatile Set<String> unlockedCache;
        volatile long unlockedEpoch = -1L;
        volatile long unlockedPendingEpoch = -1L;
        /** Monotonic openTrader request sequence (stale async unlock verdicts are dropped). */
        volatile long openRequestSeq = 0L;
    }

    /**
     * Pure equipment-entry assembly (B-238 aggregation): one entry per registry offer, bound to
     * its cached durable quote verdict. Used by both the trader shelf and search results so all
     * 21 SKUs share one shape.
     */
    static List<BuyEntry> equipmentBuyEntries(
            List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> offers,
            String traderName,
            int startIndex,
            boolean traderUnlocked,
            long viewEpoch,
            Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes,
            java.util.function.Function<Long, String> majorFormatter) {
        List<BuyEntry> out = new ArrayList<>();
        if (offers == null) {
            return out;
        }
        int index = startIndex;
        for (dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer : offers) {
            String materialName = offer.materialKey() == null ? "PAPER" : offer.materialKey();
            int colon = materialName.indexOf(':');
            if (colon >= 0) {
                materialName = materialName.substring(colon + 1);
            }
            materialName = materialName.toUpperCase(Locale.ROOT);
            String major =
                    majorFormatter == null
                            ? Long.toString(offer.priceMinor())
                            : majorFormatter.apply(offer.priceMinor());
            BuyEntry base =
                    new BuyEntry(
                            index++,
                            offer.stableKey(),
                            TraderEquipmentRegistry.equipmentDisplayName(offer.stableKey()),
                            materialName,
                            1,
                            offer.priceMinor(),
                            offer.priceMinor(),
                            "定価固定 " + major + "（割引なし）",
                            1,
                            1,
                            0,
                            1,
                            false,
                            0,
                            false,
                            true,
                            List.of("設備（郵便受取）"),
                            offer.traderId(),
                            traderName == null ? "" : traderName,
                            traderUnlocked);
            TraderEquipmentService.EquipmentQuoteResult quote =
                    equipmentQuotes == null
                            ? null
                            : equipmentQuotes.get(
                                    equipmentQuoteKey(offer.stableKey(), "", viewEpoch));
            out.add(
                    applyEquipmentQuote(
                            base, offer.stableKey(), "", offer.priceMinor(), viewEpoch,
                            traderUnlocked, quote));
        }
        return out;
    }

    /** Cooking utensils still shown in the legacy cooking section for this trader. */
    List<String> displayedCookingFor(
            TraderDefinition def,
            List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> registryOffers) {
        return TraderEquipmentRegistry.displayedCookingUtensils(
                def.includeFuguCooking(),
                CookingSoftDep.available(),
                CookingSoftDep.available() ? CookingSoftDep.utensilIds() : List.of(),
                registryOffers);
    }

    /**
     * Registry offers not already represented by the legacy potion/cooking sections, so every
     * one of the 21 equipment SKUs appears on the shelf exactly once.
     */
    static List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer>
            unrepresentedRegistryOffers(
                    TraderDefinition def,
                    List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> registryOffers,
                    List<String> displayedCooking,
                    boolean potionKindsIncludeAlchemy) {
        Set<String> represented = new java.util.LinkedHashSet<>();
        if (displayedCooking != null) {
            for (String utensilId : displayedCooking) {
                represented.add(CookingSoftDep.equipmentStableKey(utensilId));
            }
        }
        if (potionKindsIncludeAlchemy) {
            represented.add("EQ:fugu-potions:alchemy_cauldron");
        }
        return TraderEquipmentRegistry.unrepresentedOffers(registryOffers, represented);
    }

    /** Registry offers for one trader (empty when the foundation/registry is unavailable). */
    List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> registryOffersForTrader(
            String traderId) {
        TraderEquipmentRegistry registry = plugin.equipmentRegistry();
        return registry == null ? List.of() : registry.offersForTrader(traderId);
    }

    /** One equipment SKU whose durable quote should be pre-issued for the current view. */
    record EquipmentQuoteTarget(String providerId, String stableKey, String optionArg, String traderId) {}

    static String equipmentQuoteKey(String stableKey, String optionArg, long viewEpoch) {
        return stableKey + "|" + (optionArg == null ? "" : optionArg) + "|" + viewEpoch;
    }

    /** Dedup gate: issue only for unlocked traders with neither a cached nor a pending quote. */
    static boolean shouldIssueEquipmentQuote(boolean unlocked, boolean cached, boolean pending) {
        return unlocked && !cached && !pending;
    }

    /**
     * Equipment quote targets for one trader definition (pure): the five cooking utensils when
     * the cooking shelf is included and the soft-depend is available. The alchemy furnace entry
     * uses the same cache keying via {@link #applyEquipmentQuote} when it is listed.
     */
    static List<EquipmentQuoteTarget> equipmentQuoteTargetsFor(
            TraderDefinition def, boolean cookingAvailable) {
        if (def == null || !def.includeFuguCooking() || !cookingAvailable) {
            return List.of();
        }
        List<EquipmentQuoteTarget> out = new ArrayList<>();
        for (String utensilId : CookingSoftDep.EQUIPMENT_UTENSIL_IDS) {
            out.add(
                    new EquipmentQuoteTarget(
                            "fugu-cooking",
                            CookingSoftDep.equipmentStableKey(utensilId),
                            "",
                            def.id()));
        }
        return List.copyOf(out);
    }

    /**
     * Binds a cached quote verdict onto an equipment entry (pure): purchasable only when the
     * trader is unlocked and the quote resolved OK; rejected verdicts surface their common
     * reject reason; unresolved entries stay non-purchasable with an empty quote id.
     */
    static BuyEntry applyEquipmentQuote(
            BuyEntry entry,
            String stableKey,
            String optionArg,
            long fallbackPriceMinor,
            long viewEpoch,
            boolean traderUnlocked,
            TraderEquipmentService.EquipmentQuoteResult quote) {
        if (!traderUnlocked) {
            return entry.asEquipment(
                    stableKey,
                    optionArg,
                    "",
                    fallbackPriceMinor,
                    0L,
                    0L,
                    viewEpoch,
                    EquipmentRejectReason.TRADER_LOCKED.name(),
                    "");
        }
        if (quote != null && quote.ok()) {
            return entry.asEquipment(
                    stableKey,
                    optionArg,
                    quote.quoteIdOrNull() == null ? "" : quote.quoteIdOrNull(),
                    quote.priceMinor(),
                    quote.catalogGeneration(),
                    quote.providerRegEpoch(),
                    quote.viewEpoch(),
                    "",
                    "");
        }
        if (quote != null && quote.rejectReasonOrNull() != null) {
            return entry.asEquipment(
                    stableKey,
                    optionArg,
                    "",
                    fallbackPriceMinor,
                    quote.catalogGeneration(),
                    quote.providerRegEpoch(),
                    quote.viewEpoch(),
                    quote.rejectReasonOrNull().name(),
                    "");
        }
        return entry.asEquipment(
                stableKey,
                optionArg,
                "",
                fallbackPriceMinor,
                0L,
                0L,
                viewEpoch,
                EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED.name(),
                "");
    }

    /** Variable-shelf traders whose legacy position-only BUYs are always rejected (design §6.2). */
    static final Set<String> VARIABLE_SHELF_TRADERS = Set.of("blocks", "potion", "food", "weapons");

    static boolean isVariableShelfTrader(String traderId) {
        return traderId != null && VARIABLE_SHELF_TRADERS.contains(traderId);
    }

    /**
     * Strict legacy-position allowance (design §6.2): variable-shelf traders never qualify;
     * fixed-shelf traders qualify only with a never-navigated session, an unchanged static
     * catalog hash, and an in-range index.
     */
    static boolean isLegacyPositionBuyAllowed(
            String traderId, boolean navigated, boolean staticHashUnchanged, int index, int itemCount) {
        if (isVariableShelfTrader(traderId)) {
            return false;
        }
        return !navigated && staticHashUnchanged && index >= 0 && index < itemCount;
    }

    private final FuguVillagerBridgePlugin plugin;
    private final TraderHaggleService haggleService;
    private final BooleanSupplier purchaseBlockedSupplier;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    /**
     * Baseline fixed-catalog fingerprint per trader (legacy-position proof input, design §6.2
     * condition ①). Recorded at startup / first snapshot build only — never lazily at BUY time,
     * so a catalog that changed before the first BUY cannot self-certify.
     */
    private final Map<String, String> staticCatalogHashes = new ConcurrentHashMap<>();

    static String staticCatalogHash(TraderDefinition def) {
        StringBuilder sb = new StringBuilder(def.id());
        for (TraderItem item : def.items()) {
            sb.append('|').append(item.key()).append(':').append(item.material()).append(':').append(item.stock());
        }
        return Integer.toHexString(sb.toString().hashCode());
    }

    static boolean staticCatalogHashMatches(String baselineHash, String currentHash) {
        return baselineHash != null && baselineHash.equals(currentHash);
    }

    String recordStaticCatalogBaseline(TraderDefinition def) {
        if (def == null) {
            return null;
        }
        staticCatalogHashes.putIfAbsent(def.id(), staticCatalogHash(def));
        return staticCatalogHashes.get(def.id());
    }

    boolean staticCatalogUnchanged(TraderDefinition def) {
        if (def == null) {
            return false;
        }
        // Fail-closed when no startup/first-snapshot baseline exists (never self-baseline at BUY).
        String previous = staticCatalogHashes.get(def.id());
        return staticCatalogHashMatches(previous, staticCatalogHash(def));
    }

    /**
     * Resolves a strict v2 normal BUY (B-238 Gate-3 P1) to the snapshot row carrying {@code
     * itemKey} for {@code traderId} at {@code viewEpoch}. Matching accepts either the row's
     * {@code itemKey} or its legacy {@code key} (identical after {@code asNormalV2} binding);
     * equipment rows never resolve here. Pure: exercised directly by unit tests including the
     * variable-shelf traders, where legacy position buys remain forbidden.
     */
    static BuyEntry resolveNormalV2BuyEntry(
            List<BuyEntry> items, String traderId, String itemKey, long viewEpoch) {
        return resolveNormalV2BuyEntry(items, traderId, itemKey, viewEpoch, -1);
    }

    /**
     * As {@link #resolveNormalV2BuyEntry(List, String, String, long)}, preferring a row whose
     * trader-slot {@code index} equals {@code preferredIndex} when several rows share a key, so
     * a duplicate-key shelf still buys the exact row the client clicked.
     */
    static BuyEntry resolveNormalV2BuyEntry(
            List<BuyEntry> items, String traderId, String itemKey, long viewEpoch, int preferredIndex) {
        if (items == null || itemKey == null || itemKey.isBlank()) {
            return null;
        }
        BuyEntry firstMatch = null;
        for (BuyEntry entry : items) {
            if (entry == null || entry.equipment()) {
                continue;
            }
            if (traderId != null && !traderId.isBlank() && !traderId.equals(entry.traderId())) {
                continue;
            }
            String entryKey =
                    entry.itemKey() != null && !entry.itemKey().isBlank()
                            ? entry.itemKey()
                            : entry.key();
            if (!itemKey.equals(entryKey) && !itemKey.equals(entry.key())) {
                continue;
            }
            if (entry.viewEpoch() != viewEpoch) {
                continue;
            }
            if (entry.index() == preferredIndex) {
                return entry;
            }
            if (firstMatch == null) {
                firstMatch = entry;
            }
        }
        return firstMatch;
    }

    /**
     * Strict normal-v2 gate (design §6.1 as extended by Gate-3 P1): the request shape, a
     * resolved non-equipment row, and a view epoch equal to both the row's and the session's.
     * Variable-shelf traders are deliberately not excluded — keyed v2 buys are the replacement
     * for their forbidden legacy position buys.
     */
    static boolean isNormalV2BuyAllowed(ShopAction action, BuyEntry entry, long sessionViewEpoch) {
        return action != null
                && action.isStrictNormalV2Request()
                && entry != null
                && !entry.equipment()
                && entry.viewEpoch() == action.viewEpoch()
                && action.viewEpoch() == sessionViewEpoch;
    }

    private static BuyEntry buyEntryAt(SessionState st, int index) {
        if (st == null || st.lastBuyItems == null || index < 0 || index >= st.lastBuyItems.size()) {
            return null;
        }
        return st.lastBuyItems.get(index);
    }

    /**
     * Production constructor (B-309): equipment quote issuance and equipment purchase commits
     * are blocked while {@code plugin == null}, the purchase service is absent, or the live
     * service reports acceptance stopped (the {@code purchases-enabled} emergency stop). Any
     * evaluation failure fails closed.
     */
    public ShopCompanionBridge(
            FuguVillagerBridgePlugin plugin, TraderHaggleService haggleService) {
        this(
                plugin,
                haggleService,
                () -> {
                    try {
                        return plugin == null
                                || plugin.purchaseService() == null
                                || plugin.purchaseService().isAcceptanceStopped();
                    } catch (RuntimeException ex) {
                        return true;
                    }
                });
    }

    /** Test seam: explicit purchase-blocked supplier ({@code null} fails closed). */
    ShopCompanionBridge(
            FuguVillagerBridgePlugin plugin,
            TraderHaggleService haggleService,
            BooleanSupplier purchaseBlockedSupplier) {
        this.plugin = plugin;
        this.haggleService = haggleService;
        this.purchaseBlockedSupplier = purchaseBlockedSupplier;
    }

    /**
     * Instance equipment purchase gate (B-309): delegates to the injected supplier; a {@code
     * null} supplier or a throwing supplier fails closed so an unwired bridge never issues a
     * quote or commits a purchase.
     */
    boolean isEquipmentPurchaseBlocked() {
        BooleanSupplier supplier = purchaseBlockedSupplier;
        if (supplier == null) {
            return true;
        }
        try {
            return supplier.getAsBoolean();
        } catch (RuntimeException ex) {
            return true;
        }
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, ShopWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, ShopWireCodec.C2S_CHANNEL, this);
        // Design §6.2 condition ①: pin the fixed-catalog baselines at startup (first-snapshot
        // builds below cover traders loaded afterwards). BUY-time checks only compare.
        try {
            for (TraderDefinition def : plugin.traders().all()) {
                recordStaticCatalogBaseline(def);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "static catalog baseline capture failed at startup", ex);
        }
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
        st.viewEpoch++;
        st.navigatedSinceOpen = true;
        pushSnapshot(player, st);
    }

    public void openTrader(Player player, TraderDefinition def, String tab, int page) {
        if (player == null || def == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        long openSeq = ++st.openRequestSeq;
        // B-238 §5.3: unlock verdict is read asynchronously (no main-thread Core wait); the
        // screen is applied on the main thread only if this open request is still the latest.
        plugin.traders()
                .isUnlockedAsync(player, def.id())
                .whenComplete(
                        (unlocked, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()
                                                            || sessions.get(player.getUniqueId()) != st
                                                            || st.openRequestSeq != openSeq) {
                                                        return;
                                                    }
                                                    if (error != null
                                                            || !Boolean.TRUE.equals(unlocked)) {
                                                        st.open = true;
                                                        st.view = "HUB";
                                                        st.traderId = "";
                                                        st.page = 0;
                                                        st.notice =
                                                                def.displayName()
                                                                        + " は未解放です。拠点のNPCを訪問してください";
                                                        st.aiThinking = false;
                                                        st.viewEpoch++;
                                                        st.navigatedSinceOpen = true;
                                                        pushSnapshot(player, st);
                                                        return;
                                                    }
                                                    int tier = plugin.traders().tier(player, def.id());
                                                    haggleService.stateOf(
                                                            player.getUniqueId(), def, tier);
                                                    st.open = true;
                                                    boolean freshBuyPage =
                                                            "BUY".equals(normalizeTraderTab(tab))
                                                                    && page == 0
                                                                    && st.searchQuery.isBlank();
                                                    st.viewEpoch++;
                                                    st.navigatedSinceOpen = !freshBuyPage;
                                                    st.view = normalizeTraderTab(tab);
                                                    st.traderId = def.id();
                                                    st.page = Math.max(0, page);
                                                    st.notice = "";
                                                    st.aiThinking = false;
                                                    pushSnapshot(player, st);
                                                }));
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
        st.viewEpoch++;
        st.navigatedSinceOpen = true;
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
        if (!player.hasPermission("fugu.villager.use")) {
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
                st.viewEpoch++;
                st.navigatedSinceOpen = true;
                pushSnapshot(player, st);
            }
            case "CLASSIC" -> {
                classicOptOut.add(id);
                st.open = false;
                pushSnapshot(player, st);
                sessions.remove(id);
                String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
                TraderDefinition def = plugin.traders().get(targetId).orElse(null);
                VillagerTradeGui.Tab guiTab =
                        "SELL".equals(st.view) ? VillagerTradeGui.Tab.SELL : VillagerTradeGui.Tab.BUY;
                int targetPage = st.page;
                if (def != null) {
                    plugin.traders()
                            .isUnlockedAsync(player, def.id())
                            .whenComplete(
                                    (unlocked, error) ->
                                            Bukkit.getScheduler()
                                                    .runTask(
                                                            plugin,
                                                            () -> {
                                                                if (!player.isOnline()) {
                                                                    return;
                                                                }
                                                                if (error == null
                                                                        && Boolean.TRUE.equals(unlocked)) {
                                                                    plugin.tradeGui()
                                                                            .openTrader(
                                                                                    player, def, guiTab,
                                                                                    targetPage);
                                                                } else {
                                                                    plugin.shopHubGui().openHub(player);
                                                                }
                                                            }));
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

    // Gate-3 P1-3 (design §2.2): OP does not bypass general purchase/sell permissions.
    static boolean hasBuyPermission(boolean hasPerm, boolean isOp) {
        return hasPerm;
    }

    static boolean hasSellPermission(boolean hasPerm, boolean isOp) {
        return hasPerm;
    }

    /**
     * B-309 purchase-acceptance gate seam shared by every Companion BUY path in this bridge
     * ({@code handleBuy}, {@code handleEquipmentBuy}, and {@code ensureEquipmentState} quote
     * issuance): see {@link #isEquipmentPurchaseBlocked()}. While it holds, no equipment quote
     * is issued and no equipment purchase is committed from this bridge; ordinary buys are
     * refused by {@code handleBuy} with the same fixed notice before any plugin access.
     */

    /**
     * Fixed generic gate notice for the seam above. The player UUID is deliberately never
     * embedded in the returned text; the player-filtered pending-aware wording comes from
     * {@link #purchaseAcceptanceGateNoticeFor(UUID)} when a live purchase service is available.
     */
    static String equipmentPurchaseGateNotice(UUID playerUuid) {
        return VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
    }

    /**
     * Player-filtered fixed gate notice via the live purchase service (same wording as the
     * {@code tryCompanionBuy} gate), falling back to {@link #equipmentPurchaseGateNotice(UUID)}
     * when no plugin/service is available so the gate still refuses before any plugin access.
     */
    private String purchaseAcceptanceGateNoticeFor(UUID playerUuid) {
        try {
            VillagerPurchaseService service = plugin == null ? null : plugin.purchaseService();
            if (service != null) {
                return service.purchaseAcceptanceStoppedMessageForPlayer(playerUuid);
            }
        } catch (RuntimeException ignored) {
            // Fall through to the fixed generic notice; the refusal stands regardless.
        }
        return equipmentPurchaseGateNotice(playerUuid);
    }

    void handleBuy(Player player, SessionState st, ShopAction action) {
        // B-309 acceptance gate first: every BUY kind (including strict v2 equipment) is
        // refused here with the fixed gate notice before permission/trader/plugin access,
        // so this bridge can never reach a quote issuance or an equipment commit while
        // purchase acceptance is stopped.
        if (isEquipmentPurchaseBlocked()) {
            if (player != null && st != null) {
                st.notice = purchaseAcceptanceGateNoticeFor(player.getUniqueId());
                pushSnapshot(player, st);
            }
            return;
        }
        if (!hasBuyPermission(player.hasPermission("fugu.villager.buy"), player.isOp())) {
            st.notice = "購入権限がありません (fugu.villager.buy)";
            pushSnapshot(player, st);
            return;
        }
        String targetId = action.traderId().isBlank() ? st.traderId : action.traderId();
        TraderDefinition def = plugin.traders().get(targetId).orElse(null);
        if (def == null) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        // B-238 §5.3: unlock verdict resolves asynchronously off the main thread; the purchase
        // body runs on the main thread only for the still-current session (fail-closed).
        plugin.traders()
                .isUnlockedAsync(player, def.id())
                .whenComplete(
                        (unlocked, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()
                                                            || sessions.get(player.getUniqueId()) != st) {
                                                        return;
                                                    }
                                                    if (error != null
                                                            || !Boolean.TRUE.equals(unlocked)) {
                                                        st.notice = "このトレーダーは未解放です";
                                                        pushSnapshot(player, st);
                                                        return;
                                                    }
                                                    proceedBuy(player, st, action, def);
                                                }));
    }

    private void proceedBuy(
            Player player, SessionState st, ShopAction action, TraderDefinition def) {
        // B-238 §6.1/§6.2 strict equipment gate: only contractVersion == 2 with a durable quote
        // may purchase equipment, and legacy position-only BUYs are rejected for variable-shelf
        // traders (and anywhere the fixed-shelf proof cannot be made). All rejections are
        // zero-charge and never reach the purchase service.
        // Gate-3 P1: strict v2 normal (non-equipment) buys on every shelf, including the
        // variable-shelf traders (blocks/potion/food/weapons) whose legacy position buys stay
        // forbidden below. Wire form: contractVersion=2 + itemKey + viewEpoch (no quote), with
        // the snapshot row resolved by itemKey — the resolved row index, never the client's
        // claimed index, reaches the purchase service.
        int buyIndex = action.index();
        if (action.isStrictNormalV2Request()) {
            BuyEntry entry =
                    resolveNormalV2BuyEntry(
                            st.lastBuyItems,
                            def.id(),
                            action.itemKey(),
                            action.viewEpoch(),
                            action.index());
            if (!isNormalV2BuyAllowed(action, entry, st.viewEpoch)) {
                st.notice = "購入できません (PRICE_OR_GENERATION_MISMATCH)";
                pushSnapshot(player, st);
                return;
            }
            buyIndex = entry.index();
        } else if (action.isEquipmentAttempt()) {
            if (!action.isStrictEquipmentRequest()) {
                String reason =
                        !ShopWireCodec.isStrictEquipmentContractVersion(action.contractVersion())
                                ? "CONTRACT_VERSION_MISMATCH"
                                : !ShopWireCodec.hasUsableQuoteId(action.quoteId())
                                        ? "QUOTE_REQUIRED_OR_EXPIRED"
                                        : "PRICE_OR_GENERATION_MISMATCH";
                st.notice = "購入できません (" + reason + ")";
                pushSnapshot(player, st);
                return;
            }
            handleEquipmentBuy(player, st, action);
            return;
        } else if (action.contractVersion() != 0) {
            st.notice = "購入できません (CONTRACT_VERSION_MISMATCH)";
            pushSnapshot(player, st);
            return;
        } else {
            BuyEntry entry = buyEntryAt(st, action.index());
            boolean allowed =
                    (entry == null || !entry.equipment())
                            && isLegacyPositionBuyAllowed(
                                    def.id(),
                                    st.navigatedSinceOpen,
                                    staticCatalogUnchanged(def),
                                    action.index(),
                                    st.lastBuyItems == null ? 0 : st.lastBuyItems.size());
            if (!allowed) {
                st.notice = "購入できません (CONTRACT_VERSION_MISMATCH)";
                pushSnapshot(player, st);
                return;
            }
        }
        plugin.purchaseService()
                .tryCompanionBuy(
                        player,
                        def,
                        buyIndex,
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

    /**
     * V2 equipment BUY defense (B-238 restored, B-309 gate): while purchase acceptance is
     * stopped the instance gate refuses before any coordinator access (and {@link #handleBuy}
     * has already refused the same way). Otherwise the purchase commits through the common
     * {@link TraderEquipmentService} facade; the coordinator re-checks its own stop supplier.
     */
    void handleEquipmentBuy(Player player, SessionState st, ShopAction action) {
        if (isEquipmentPurchaseBlocked()) {
            if (player != null && st != null) {
                st.notice = purchaseAcceptanceGateNoticeFor(player.getUniqueId());
                pushSnapshot(player, st);
            }
            return;
        }
        if (player == null || st == null) {
            return;
        }
        EquipmentOrderCoordinator coordinator = null;
        Optional<dev.fugu.contracts.control.ControlContext> ctxOpt = Optional.empty();
        OptionalLong connectionEpoch = OptionalLong.empty();
        if (plugin != null) {
            coordinator = plugin.equipmentCoordinator();
            ctxOpt = plugin.activeControlContext();
            connectionEpoch = plugin.currentConnectionEpoch(player.getUniqueId());
        }
        if (coordinator == null || ctxOpt.isEmpty() || connectionEpoch.isEmpty()) {
            st.notice = "購入できません (PURCHASES_DISABLED)";
            pushSnapshot(player, st);
            return;
        }
        if (Math.max(1, action.quantity()) != 1) {
            st.notice = "設備は1個ずつ購入してください";
            pushSnapshot(player, st);
            return;
        }
        TraderEquipmentService.EquipmentPurchaseRequest request =
                new TraderEquipmentService.EquipmentPurchaseRequest(
                        player.getUniqueId(),
                        action.quoteId(),
                        action.orderOpId(),
                        action.optionArg(),
                        "shop",
                        action.expectedPriceMinor(),
                        action.catalogGeneration(),
                        action.viewEpoch(),
                        connectionEpoch.getAsLong(),
                        ctxOpt.get());
        coordinator
                .commitEquipmentPurchaseAsync(request)
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()) {
                                                        return;
                                                    }
                                                    SessionState cur =
                                                            sessions.get(player.getUniqueId());
                                                    if (cur == null || !cur.open) {
                                                        return;
                                                    }
                                                    if (error != null || result == null) {
                                                        cur.notice = "購入できません (RECONCILING)";
                                                    } else if (result.ok()) {
                                                        cur.notice =
                                                                "購入完了 "
                                                                        + action.itemKey()
                                                                        + " は郵便で届きます（/fugu claim）";
                                                    } else {
                                                        cur.notice =
                                                                "購入できません ("
                                                                        + result.rejectReasonOrNull()
                                                                        + " / "
                                                                        + result.outcomeCode()
                                                                        + ")";
                                                    }
                                                    // The quote is consumed/fenced either way:
                                                    // evict it so the next push re-issues a fresh one.
                                                    cur.equipmentQuotes
                                                            .keySet()
                                                            .removeIf(
                                                                    key ->
                                                                            key.startsWith(
                                                                                    action.itemKey()
                                                                                            + "|"));
                                                    pushSnapshot(player, cur);
                                                }));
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
        if (def == null) {
            session.notice = "このトレーダーは未解放です";
            pushSnapshot(player, session);
            return;
        }
        plugin.traders()
                .isUnlockedAsync(player, def.id())
                .whenComplete(
                        (unlocked, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()
                                                            || sessions.get(player.getUniqueId())
                                                                    != session) {
                                                        return;
                                                    }
                                                    if (error != null
                                                            || !Boolean.TRUE.equals(unlocked)) {
                                                        session.notice = "このトレーダーは未解放です";
                                                        pushSnapshot(player, session);
                                                        return;
                                                    }
                                                    proceedSell(player, session, action, def);
                                                }));
    }

    private void proceedSell(
            Player player, SessionState session, ShopAction action, TraderDefinition def) {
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
        if (def == null) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        plugin.traders()
                .isUnlockedAsync(player, def.id())
                .whenComplete(
                        (unlocked, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()
                                                            || sessions.get(player.getUniqueId()) != st) {
                                                        return;
                                                    }
                                                    if (error != null
                                                            || !Boolean.TRUE.equals(unlocked)) {
                                                        st.notice = "このトレーダーは未解放です";
                                                        pushSnapshot(player, st);
                                                        return;
                                                    }
                                                    proceedDelivery(player, st, def);
                                                }));
    }

    private void proceedDelivery(Player player, SessionState st, TraderDefinition def) {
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
        if (def == null) {
            st.notice = "このトレーダーは未解放です";
            pushSnapshot(player, st);
            return;
        }
        plugin.traders()
                .isUnlockedAsync(player, def.id())
                .whenComplete(
                        (unlocked, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()
                                                            || sessions.get(player.getUniqueId()) != st) {
                                                        return;
                                                    }
                                                    if (error != null
                                                            || !Boolean.TRUE.equals(unlocked)) {
                                                        st.notice = "このトレーダーは未解放です";
                                                        pushSnapshot(player, st);
                                                        return;
                                                    }
                                                    proceedTalk(player, st, action, def);
                                                }));
    }

    private void proceedTalk(
            Player player, SessionState st, ShopAction action, TraderDefinition def) {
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

    /**
     * Resolves the unlocked-trader cache (async, epoch-bound) and issues durable equipment
     * quotes for the current view (Fishing/Cooking bridge pattern). Runs before each snapshot
     * build on the main thread; quote issuance itself is fully asynchronous (the coordinator
     * worker owns all SQLite), and completions schedule a fresh push so the client converges on
     * entries carrying non-blank {@code quoteId}s. Duplicate issuance for the same
     * (player, itemKey, optionArg, viewEpoch) is suppressed via the pending set. B-309: while
     * purchase acceptance is stopped this returns immediately and issues no new durable
     * equipment quotes from this bridge.
     */
    void ensureEquipmentState(Player player, SessionState st) {
        if (isEquipmentPurchaseBlocked()) {
            return;
        }
        if (plugin == null) {
            return;
        }
        if (player == null || st == null || !st.open) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (st.unlockedCache == null || st.unlockedEpoch != st.viewEpoch) {
            if (st.unlockedPendingEpoch == st.viewEpoch) {
                return;
            }
            st.unlockedPendingEpoch = st.viewEpoch;
            long capturedEpoch = st.viewEpoch;
            plugin.traders()
                    .unlockedTradersAsync(player)
                    .whenComplete(
                            (unlocked, error) -> {
                                if (!plugin.isEnabled()) {
                                    st.unlockedPendingEpoch = -1L;
                                    return;
                                }
                                try {
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        if (st.unlockedPendingEpoch == capturedEpoch) {
                                                            st.unlockedPendingEpoch = -1L;
                                                        }
                                                        if (st.viewEpoch == capturedEpoch) {
                                                            st.unlockedCache =
                                                                    error == null && unlocked != null
                                                                            ? Set.copyOf(unlocked)
                                                                            : Set.of();
                                                            st.unlockedEpoch = capturedEpoch;
                                                        }
                                                        if (st.open
                                                                && sessions.get(playerId) == st
                                                                && player.isOnline()) {
                                                            pushSnapshot(player, st);
                                                        }
                                                    });
                                } catch (RuntimeException ex) {
                                    st.unlockedPendingEpoch = -1L;
                                }
                            });
            return;
        }
        if (st.equipmentEpoch != st.viewEpoch) {
            st.equipmentQuotes.clear();
            st.pendingEquipmentQuotes.clear();
            st.equipmentEpoch = st.viewEpoch;
        }
        EquipmentOrderCoordinator coordinator = plugin.equipmentCoordinator();
        if (coordinator == null) {
            return;
        }
        var ctxOpt = plugin.activeControlContext();
        if (ctxOpt.isEmpty()) {
            return;
        }
        OptionalLong connectionEpoch = plugin.currentConnectionEpoch(playerId);
        if (connectionEpoch.isEmpty()) {
            return;
        }
        for (EquipmentQuoteTarget target : equipmentTargetsForView(st)) {
            boolean unlocked = st.unlockedCache.contains(target.traderId());
            String key =
                    equipmentQuoteKey(target.stableKey(), target.optionArg(), st.viewEpoch);
            if (!shouldIssueEquipmentQuote(
                    unlocked,
                    st.equipmentQuotes.containsKey(key),
                    st.pendingEquipmentQuotes.contains(key))) {
                continue;
            }
            if (!st.pendingEquipmentQuotes.add(key)) {
                continue;
            }
            long viewEpoch = st.viewEpoch;
            TraderEquipmentService.EquipmentQuoteRequest request =
                    new TraderEquipmentService.EquipmentQuoteRequest(
                            playerId,
                            target.providerId(),
                            target.stableKey(),
                            target.optionArg(),
                            "shop",
                            connectionEpoch.getAsLong(),
                            viewEpoch,
                            ctxOpt.get());
            coordinator
                    .createEquipmentQuoteAsync(request)
                    .whenComplete(
                            (result, error) -> {
                                if (!plugin.isEnabled()) {
                                    st.pendingEquipmentQuotes.remove(key);
                                    return;
                                }
                                try {
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        st.pendingEquipmentQuotes.remove(key);
                                                        if (result != null
                                                                && st.viewEpoch == viewEpoch) {
                                                            st.equipmentQuotes.put(key, result);
                                                        }
                                                        if (st.open
                                                                && sessions.get(playerId) == st
                                                                && player.isOnline()) {
                                                            pushSnapshot(player, st);
                                                        }
                                                    });
                                } catch (RuntimeException ex) {
                                    st.pendingEquipmentQuotes.remove(key);
                                }
                            });
        }
    }

    private List<EquipmentQuoteTarget> equipmentTargetsForView(SessionState st) {
        boolean cookingAvailable = CookingSoftDep.available();
        List<EquipmentQuoteTarget> out = new ArrayList<>();
        Set<String> seen = new java.util.LinkedHashSet<>();
        if ("SEARCH".equals(st.view)) {
            for (TraderDefinition def : plugin.traders().all()) {
                addEquipmentTargetsForTrader(out, seen, def, cookingAvailable);
            }
            return out;
        }
        if (st.traderId == null || st.traderId.isBlank()) {
            return List.of();
        }
        plugin.traders()
                .get(st.traderId)
                .ifPresent(def -> addEquipmentTargetsForTrader(out, seen, def, cookingAvailable));
        return out;
    }

    /**
     * All quote targets for one trader: every registry equipment offer (all 21 SKUs across the
     * four equipment traders) plus legacy cooking-shelf targets, deduplicated by quote key.
     */
    private void addEquipmentTargetsForTrader(
            List<EquipmentQuoteTarget> out,
            Set<String> seen,
            TraderDefinition def,
            boolean cookingAvailable) {
        for (dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer :
                registryOffersForTrader(def.id())) {
            EquipmentQuoteTarget target =
                    new EquipmentQuoteTarget(offer.providerId(), offer.stableKey(), "", def.id());
            if (seen.add(target.stableKey() + "|" + target.optionArg())) {
                out.add(target);
            }
        }
        for (EquipmentQuoteTarget target : equipmentQuoteTargetsFor(def, cookingAvailable)) {
            if (seen.add(target.stableKey() + "|" + target.optionArg())) {
                out.add(target);
            }
        }
    }

    private void pushSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(ShopWireCodec.S2C_CHANNEL)) {
            return;
        }
        try {
            ensureEquipmentState(player, st);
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
        // Async-resolved session cache (see ensureEquipmentState): unknown renders as locked
        // until the Core snapshot resolves and a fresh push converges the cards.
        Set<String> unlockedCacheSnapshot = st.unlockedCache;
        Set<String> unlocked = unlockedCacheSnapshot == null ? Set.of() : unlockedCacheSnapshot;
        long balanceMinor = plugin.purchaseService().playerBalanceMinor(player);
        int scale = catalog.scale();

        List<TraderCard> traderCards = new ArrayList<>();
        for (TraderDefinition d : catalog.all()) {
            int tTier = catalog.tier(player, d.id());
            int tRep = catalog.reputation(player, d.id());
            int tNext = catalog.progression().nextTierPoints(tTier);
            int tDisc = catalog.progression().discountBps(tTier);
            int tHaggle = haggleService.haggleDiscountBps(player.getUniqueId(), d.id(), tTier);
            var cardRegistryOffers = registryOffersForTrader(d.id());
            var cardDisplayedCooking = displayedCookingFor(d, cardRegistryOffers);
            int itemCount =
                    d.items().size()
                            + (d.includeFuguPotions() && PotionSoftDep.available()
                                    ? PotionSoftDep.pricedKinds().size()
                                    : 0)
                            + cardDisplayedCooking.size()
                            + unrepresentedRegistryOffers(
                                            d,
                                            cardRegistryOffers,
                                            cardDisplayedCooking,
                                            d.includeFuguPotions()
                                                    && PotionSoftDep.available()
                                                    && PotionSoftDep.pricedKinds()
                                                            .contains(
                                                                    PotionSoftDep
                                                                            .ALCHEMY_CAULDRON_KIND))
                                    .size();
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
                        ? "ようこそ！気になる商人を選んでね"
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
            List<TraderSearch.Result> matches =
                    TraderSearch.search(catalog, plugin.equipmentRegistry(), st.searchQuery);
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
                                unlocked.contains(r.trader().id()),
                                st.viewEpoch,
                                st.equipmentQuotes));
            }
            st.lastBuyItems = List.copyOf(buyItems);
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
                List<BuyEntry> allBuy =
                        buildBuyList(
                                player, catalog, pricing, active, tier, st.viewEpoch, st.equipmentQuotes);
                st.lastBuyItems = List.copyOf(allBuy);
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
            int tier,
            long viewEpoch,
            Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes) {
        List<BuyEntry> out = new ArrayList<>();
        // Design §6.2 condition ①: the first snapshot build pins this trader's baseline hash.
        recordStaticCatalogBaseline(def);
        String period = TraderRestockService.dayKey(Instant.now());
        List<TraderItem> items = def.items();
        for (int idx = 0; idx < items.size(); idx++) {
            TraderItem item = items.get(idx);
            out.add(toBuyEntry(player, catalog, pricing, def, item, idx, tier, period, true, viewEpoch));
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
                                true,
                                viewEpoch,
                                equipmentQuotes));
            }
        }
        List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> registryOffers =
                registryOffersForTrader(def.id());
        List<String> displayedCooking = displayedCookingFor(def, registryOffers);
        int cookingCount = 0;
        for (int c = 0; c < displayedCooking.size(); c++) {
            out.add(
                    toCookingBuyEntry(
                            player,
                            catalog,
                            pricing,
                            def,
                            displayedCooking.get(c),
                            items.size() + potionCount + c,
                            tier,
                            period,
                            true,
                            viewEpoch,
                            equipmentQuotes));
            cookingCount++;
        }
        // B-238 aggregation: every registry offer for this trader (lounge/fishing/market boards
        // for blocks, alchemy furnace for potion, utensils for food, dummy for weapons) joins
        // the shelf exactly once, after the legacy sections.
        boolean potionKindsIncludeAlchemy =
                def.includeFuguPotions()
                        && PotionSoftDep.available()
                        && PotionSoftDep.pricedKinds().contains(PotionSoftDep.ALCHEMY_CAULDRON_KIND);
        List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> unrepresented =
                unrepresentedRegistryOffers(
                        def, registryOffers, displayedCooking, potionKindsIncludeAlchemy);
        if (!unrepresented.isEmpty()) {
            out.addAll(
                    equipmentBuyEntries(
                            unrepresented,
                            def.displayName(),
                            items.size() + potionCount + cookingCount,
                            true,
                            viewEpoch,
                            equipmentQuotes,
                            pricing::formatMajor));
        }
        return out;
    }

    private BuyEntry toSearchBuyEntry(
            Player player,
            TraderCatalog catalog,
            VillagerPricing pricing,
            TraderSearch.Result r,
            boolean traderUnlocked,
            long viewEpoch,
            Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes) {
        TraderDefinition def = r.trader();
        int tier = catalog.tier(player, def.id());
        String period = TraderRestockService.dayKey(Instant.now());
        if (r.isEquipment()) {
            return equipmentBuyEntries(
                            List.of(r.equipmentOffer()),
                            def.displayName(),
                            r.traderSlotIndex(),
                            traderUnlocked,
                            viewEpoch,
                            equipmentQuotes,
                            pricing::formatMajor)
                    .get(0);
        }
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
                    traderUnlocked,
                    viewEpoch,
                    equipmentQuotes);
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
                    traderUnlocked,
                    viewEpoch,
                    equipmentQuotes);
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
                traderUnlocked,
                viewEpoch);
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
            boolean traderUnlocked,
            long viewEpoch) {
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
        // Gate-3 P1: bind the ordinary row to its stable key + session epoch so the client can
        // send a strict v2 normal BUY (contractVersion=2 + itemKey + viewEpoch) for it.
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
                        traderUnlocked)
                .asNormalV2(viewEpoch);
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
            boolean traderUnlocked,
            long viewEpoch,
            Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes) {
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
        BuyEntry entry =
                new BuyEntry(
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
        // B-238: the alchemy furnace is equipment (fugu-potions provider), never a direct potion
        // sale. Its durable quote is pre-issued asynchronously (see ensureEquipmentState).
        if ("alchemy_cauldron".equals(kindId)) {
            String stableKey = "EQ:fugu-potions:alchemy_cauldron";
            TraderEquipmentService.EquipmentQuoteResult quote =
                    equipmentQuotes == null
                            ? null
                            : equipmentQuotes.get(equipmentQuoteKey(stableKey, "", viewEpoch));
            return applyEquipmentQuote(
                    entry, stableKey, "", baseMinor, viewEpoch, traderUnlocked, quote);
        }
        return entry.asNormalV2(viewEpoch);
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
            boolean traderUnlocked,
            long viewEpoch,
            Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes) {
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
        BuyEntry entry =
                new BuyEntry(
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
        // B-238: the five utensils are equipment (fugu-cooking provider). They stay on the
        // Maron shelf (27 entries) as equipment rows priced at the fixed list price, never as
        // direct-charge duplicates; durable quotes are pre-issued asynchronously
        // (see ensureEquipmentState) and bound here by (itemKey, optionArg, viewEpoch).
        if (CookingSoftDep.isEquipmentUtensil(utensilId)) {
            String stableKey = CookingSoftDep.equipmentStableKey(utensilId);
            TraderEquipmentService.EquipmentQuoteResult quote =
                    equipmentQuotes == null
                            ? null
                            : equipmentQuotes.get(equipmentQuoteKey(stableKey, "", viewEpoch));
            return applyEquipmentQuote(
                    entry, stableKey, "", finalMinor, viewEpoch, traderUnlocked, quote);
        }
        return entry.asNormalV2(viewEpoch);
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
