package dev.fugu.signshop;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.signshop.SignShopWireCodec.Action;
import dev.fugu.signshop.SignShopWireCodec.DraftView;
import dev.fugu.signshop.SignShopWireCodec.SaleRowView;
import dev.fugu.signshop.SignShopWireCodec.ShopEntryView;
import dev.fugu.signshop.SignShopWireCodec.Snapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * Server-side Companion bridge for {@code FuguSignShop} over {@code fugu:signshop_s2c} ({@code
 * FSS1}) and {@code fugu:signshop_c2s} ({@code FSA1}). Enforces 150ms rate limit, bait-and-switch
 * terms validation, server-authoritative high-risk 2-step arming (300ms..5s), and automatic
 * classic chest GUI fallback.
 */
final class SignShopCompanionBridge implements Listener, PluginMessageListener {
    static final long RATE_LIMIT_MS = 150L;
    static final long HIGH_RISK_ARM_MIN_MS = 300L;
    static final long HIGH_RISK_ARM_MAX_MS = 5_000L;
    static final int PAGE_SIZE = 20;

    static final class SessionState {
        volatile String tab = SignShopWireCodec.TAB_BROWSE;
        volatile ShopBrowser.FilterMode filter = ShopBrowser.FilterMode.ALL;
        volatile ShopBrowser.SortMode sort = ShopBrowser.SortMode.DEFAULT;
        volatile String query = "";
        volatile int page = 0;
        volatile String selectedShopId = "";
        volatile String notice = "";
        volatile boolean noticeError = false;
        volatile boolean open = true;
        volatile ShopQuickCreateGui.SessionState draft;
        volatile PendingHighRisk pendingHighRisk;
        final AtomicLong snapshotSeq = new AtomicLong();
    }

    record PendingHighRisk(long armedAtMs, String shopId, String termsToken) {}

    interface BalancePort {
        long readPlayerBalanceMinor(UUID playerId);
    }

    interface ActionDelegate {
        boolean createShop(Player player, ShopQuickCreateGui.SessionState state);

        boolean updateShop(Player player, ShopQuickCreateGui.SessionState state);

        boolean deleteShop(Player player, UUID shopId);

        void executeRemoteTrade(Player player, ShopRecord shop, int qty, Runnable onSettled);

        void openClassicBrowser(
                Player player,
                ShopBrowser.FilterMode filter,
                ShopBrowser.SortMode sort,
                String query,
                int page);

        void openClassicCreateOrManage(Player player, ShopQuickCreateGui.SessionState draft);

        void sendLocateMessage(Player viewer, ShopRecord shop, int stock);

        void sendPacket(Player player, byte[] payload);
    }

    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final ShopPricing pricing;
    private final ShopSalesLedger salesLedger;
    private final int currencyScale;
    private final int taxPercent;
    private final Logger logger;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final BalancePort balancePort;
    private final ActionDelegate delegate;
    private final LongSupplier clockMs;

    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionMs = new ConcurrentHashMap<>();

    SignShopCompanionBridge(
            SignShopPlugin plugin,
            ShopStore store,
            ShopPricing pricing,
            ShopSalesLedger salesLedger,
            CurrencyId currencyId,
            ShopBrowserGui browserGui,
            ShopQuickCreateGui quickCreateGui) {
        this(
                plugin,
                store,
                pricing,
                salesLedger,
                plugin.currencyScale(),
                plugin.taxPercent(),
                plugin.getLogger(),
                task -> {
                    if (plugin.isEnabled()) {
                        plugin.getServer().getScheduler().runTask(plugin, task);
                    }
                },
                task -> {
                    if (plugin.isEnabled()) {
                        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
                    }
                },
                playerId -> fetchBalanceSync(playerId, currencyId),
                new PluginActionDelegate(plugin, browserGui, quickCreateGui),
                System::currentTimeMillis);
    }

    SignShopCompanionBridge(
            SignShopPlugin plugin,
            ShopStore store,
            ShopPricing pricing,
            ShopSalesLedger salesLedger,
            int currencyScale,
            int taxPercent,
            Logger logger,
            Executor mainExecutor,
            Executor asyncExecutor,
            BalancePort balancePort,
            ActionDelegate delegate,
            LongSupplier clockMs) {
        this.plugin = plugin;
        this.store = store;
        this.pricing = pricing;
        this.salesLedger = salesLedger;
        this.currencyScale = Math.max(0, currencyScale);
        this.taxPercent = ShopTax.clampPercent(taxPercent);
        this.logger = logger != null ? logger : Logger.getLogger("SignShopCompanionBridge");
        this.mainExecutor = mainExecutor != null ? mainExecutor : Runnable::run;
        this.asyncExecutor = asyncExecutor != null ? asyncExecutor : Runnable::run;
        this.balancePort = balancePort != null ? balancePort : (id -> 0L);
        this.delegate = delegate;
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    void start() {
        if (plugin == null || plugin.getServer() == null) {
            return;
        }
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, SignShopWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, SignShopWireCodec.C2S_CHANNEL, this);
    }

    void stop() {
        if (plugin != null && plugin.getServer() != null) {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(plugin, SignShopWireCodec.S2C_CHANNEL);
            plugin.getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(plugin, SignShopWireCodec.C2S_CHANNEL, this);
        }
        sessions.clear();
        lastActionMs.clear();
        classicOptOut.clear();
    }

    boolean isClassic(UUID playerId) {
        return playerId != null && classicOptOut.contains(playerId);
    }

    boolean toggleClassic(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (classicOptOut.remove(id)) {
            return false;
        }
        classicOptOut.add(id);
        SessionState st = sessions.remove(id);
        if (st != null) {
            st.open = false;
            st.snapshotSeq.incrementAndGet();
            sendClosedSnapshot(player, st);
        }
        return true;
    }

    boolean isCompanionCapable(Player player) {
        return player != null
                && player.isOnline()
                && !classicOptOut.contains(player.getUniqueId())
                && player.getListeningPluginChannels().contains(SignShopWireCodec.S2C_CHANNEL);
    }

    void openBrowse(
            Player player,
            ShopBrowser.FilterMode filter,
            ShopBrowser.SortMode sort,
            String query,
            int page) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = SignShopWireCodec.TAB_BROWSE;
        st.filter = filter == null ? ShopBrowser.FilterMode.ALL : filter;
        st.sort = sort == null ? ShopBrowser.SortMode.DEFAULT : sort;
        st.query = query == null ? "" : query.trim();
        st.page = Math.max(0, page);
        st.notice = "";
        st.noticeError = false;
        st.pendingHighRisk = null;
        pushSnapshot(player, st);
    }

    void openManage(Player player, ShopRecord focusShop) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = SignShopWireCodec.TAB_MANAGE;
        st.notice = "";
        st.noticeError = false;
        st.pendingHighRisk = null;
        if (focusShop != null) {
            st.selectedShopId = focusShop.shopId().toString();
            st.draft = buildManageDraft(focusShop);
        } else {
            List<ShopRecord> owned = store.byOwner(player.getUniqueId());
            if (!owned.isEmpty()) {
                ShopRecord first = owned.get(0);
                st.selectedShopId = first.shopId().toString();
                st.draft = buildManageDraft(first);
            } else {
                st.selectedShopId = "";
                st.draft = null;
            }
        }
        pushSnapshot(player, st);
    }

    void openQuickCreate(Player player, Block chestBlock, ItemStack handItem) {
        if (player == null || chestBlock == null || handItem == null) {
            return;
        }
        ItemStack template = handItem.clone();
        template.setAmount(1);
        OptionalLong oracleOpt =
                pricing != null ? pricing.liveOracleQuoteMinor(template) : OptionalLong.empty();
        PricingMode initialPricing = oracleOpt.isPresent() ? PricingMode.ORACLE : PricingMode.MANUAL;
        long initialManual =
                oracleOpt.isPresent()
                        ? oracleOpt.getAsLong()
                        : 100L * ShopQuickCreateGui.SessionState.unitMinor(currencyScale);
        ShopQuickCreateGui.SessionState draft =
                new ShopQuickCreateGui.SessionState(
                        ShopQuickCreateGui.GuiMode.CREATE,
                        null,
                        chestBlock.getWorld().getName(),
                        chestBlock.getX(),
                        chestBlock.getY(),
                        chestBlock.getZ(),
                        currencyScale,
                        template,
                        ShopMode.SELL,
                        initialPricing,
                        initialManual);
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = SignShopWireCodec.TAB_CREATE;
        st.draft = draft;
        st.notice = "";
        st.noticeError = false;
        st.pendingHighRisk = null;
        pushSnapshot(player, st);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID id = event.getPlayer().getUniqueId();
            SessionState removed = sessions.remove(id);
            if (removed != null) {
                removed.open = false;
                removed.snapshotSeq.incrementAndGet();
            }
            lastActionMs.remove(id);
            classicOptOut.remove(id);
        }
    }

    @Override
    public void onPluginMessageReceived(
            @NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!SignShopWireCodec.C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        Action action;
        try {
            action = SignShopWireCodec.decodeActionC2S(message);
        } catch (IOException ex) {
            logger.log(Level.FINE, "Rejected invalid signshop_c2s packet from " + player.getName(), ex);
            return;
        }
        handleAction(player, action);
    }

    void handleAction(Player player, Action action) {
        if (player == null || action == null || !action.isValid()) {
            return;
        }
        UUID pid = player.getUniqueId();
        if (SignShopWireCodec.ACT_CLOSE.equals(action.action())) {
            SessionState removed = sessions.remove(pid);
            if (removed != null) {
                removed.open = false;
                removed.snapshotSeq.incrementAndGet();
            }
            return;
        }
        if (!player.isOnline()
                || classicOptOut.contains(pid)
                || !player.hasPermission("fugu.signshop.use")) {
            return;
        }
        long now = clockMs.getAsLong();
        Long prev = lastActionMs.get(pid);
        if (prev != null && now - prev >= 0L && now - prev < RATE_LIMIT_MS) {
            return;
        }
        lastActionMs.put(pid, now);
        SessionState st = sessions.computeIfAbsent(pid, k -> new SessionState());
        st.open = true;
        switch (action.action()) {
            case SignShopWireCodec.ACT_OPEN_TAB -> handleOpenTab(player, st, action);
            case SignShopWireCodec.ACT_QUERY_UPDATE -> handleQueryUpdate(player, st, action);
            case SignShopWireCodec.ACT_LOCATE_SHOP -> handleLocateShop(player, st, action);
            case SignShopWireCodec.ACT_TRADE_REMOTE -> handleTradeRemote(player, st, action, now);
            case SignShopWireCodec.ACT_MANAGE_SELECT -> handleManageSelect(player, st, action);
            case SignShopWireCodec.ACT_MANAGE_SWAP_HAND -> handleManageSwapHand(player, st, action);
            case SignShopWireCodec.ACT_MANAGE_SAVE -> handleManageSave(player, st, action);
            case SignShopWireCodec.ACT_MANAGE_DELETE -> handleManageDelete(player, st, action);
            case SignShopWireCodec.ACT_CREATE_CONFIRM -> handleCreateConfirm(player, st, action);
            case SignShopWireCodec.ACT_OPEN_CLASSIC -> handleOpenClassic(player, st);
            default -> {}
        }
    }

    private void handleOpenTab(Player player, SessionState st, Action action) {
        st.pendingHighRisk = null;
        st.notice = "";
        st.noticeError = false;
        if (SignShopWireCodec.TAB_MANAGE.equalsIgnoreCase(action.tab())) {
            st.tab = SignShopWireCodec.TAB_MANAGE;
            ensureManageDraftSelected(player, st);
        } else if (SignShopWireCodec.TAB_CREATE.equalsIgnoreCase(action.tab())
                && st.draft != null
                && st.draft.guiMode == ShopQuickCreateGui.GuiMode.CREATE) {
            st.tab = SignShopWireCodec.TAB_CREATE;
        } else {
            st.tab = SignShopWireCodec.TAB_BROWSE;
        }
        pushSnapshot(player, st);
    }

    private void handleQueryUpdate(Player player, SessionState st, Action action) {
        st.tab = SignShopWireCodec.TAB_BROWSE;
        st.filter = parseFilter(action.filterMode());
        st.sort = parseSort(action.sortMode());
        st.query = action.query() == null ? "" : action.query().trim();
        st.page = Math.max(0, action.page());
        st.pendingHighRisk = null;
        st.notice = "";
        st.noticeError = false;
        pushSnapshot(player, st);
    }

    private void handleLocateShop(Player player, SessionState st, Action action) {
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            setNotice(st, "この看板店はすでに削除されています", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord shop = shopOpt.get();
        int stock = safeStock(shop);
        if (delegate != null) {
            delegate.sendLocateMessage(player, shop, stock);
        }
        st.selectedShopId = shop.shopId().toString();
        setNotice(st, "座標をチャットに表示しました", false);
        pushSnapshot(player, st);
    }

    private void handleTradeRemote(Player player, SessionState st, Action action, long now) {
        if (player.isDead()) {
            setNotice(st, "死亡中は取引できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (store.readOnly()) {
            setNotice(st, "店データが読み取り専用のため取引できません", true);
            pushSnapshot(player, st);
            return;
        }
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            st.pendingHighRisk = null;
            setNotice(st, "この看板店はすでに削除されています", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord live = shopOpt.get();
        st.selectedShopId = live.shopId().toString();
        if (player.getUniqueId().equals(live.ownerId())) {
            st.pendingHighRisk = null;
            st.tab = SignShopWireCodec.TAB_MANAGE;
            st.draft = buildManageDraft(live);
            setNotice(st, "自分の店舗のため管理タブを開きました", false);
            pushSnapshot(player, st);
            return;
        }
        ShopPricing.Quote liveQuote = pricing != null ? pricing.quoteFor(live) : null;
        String liveTerms = computeTermsToken(live, liveQuote);
        if (action.expectedTermsToken().isEmpty() || !liveTerms.equals(action.expectedTermsToken())) {
            st.pendingHighRisk = null;
            setNotice(st, "価格または商品内容が更新されたため取引を中止しました", true);
            pushSnapshot(player, st);
            return;
        }
        boolean highRisk = ItemNames.isHighRisk(live.template());
        if (highRisk) {
            PendingHighRisk prev = st.pendingHighRisk;
            boolean validArmed =
                    prev != null
                            && prev.shopId().equals(live.shopId().toString())
                            && prev.termsToken().equals(liveTerms)
                            && (now - prev.armedAtMs()) >= 0L
                            && (now - prev.armedAtMs()) <= HIGH_RISK_ARM_MAX_MS;
            if (!validArmed) {
                st.pendingHighRisk = new PendingHighRisk(now, live.shopId().toString(), liveTerms);
                setNotice(st, "⚠ 特殊・エンチャント商品のため5秒以内にもう一度押して確定", false);
                pushSnapshot(player, st);
                return;
            }
            if (!action.confirmed()) {
                setNotice(st, "⚠ 特殊・エンチャント商品のため5秒以内にもう一度押して確定", false);
                pushSnapshot(player, st);
                return;
            }
            if ((now - prev.armedAtMs()) < HIGH_RISK_ARM_MIN_MS) {
                return;
            }
            st.pendingHighRisk = null;
        } else {
            st.pendingHighRisk = null;
        }
        int qty = highRisk ? 1 : Math.max(1, Math.min(ShopPurchaseService.MAX_BULK_QUANTITY, action.quantity()));
        if (delegate != null) {
            delegate.executeRemoteTrade(
                    player,
                    live,
                    qty,
                    () ->
                            mainExecutor.execute(
                                    () -> {
                                        UUID pid = player.getUniqueId();
                                        SessionState cur = sessions.get(pid);
                                        if (cur == st
                                                && cur.open
                                                && player.isOnline()
                                                && !classicOptOut.contains(pid)) {
                                            if (cur.pendingHighRisk == null) {
                                                cur.notice = "";
                                                cur.noticeError = false;
                                            }
                                            pushSnapshot(player, cur);
                                        }
                                    }));
        }
    }

    private void handleManageSelect(Player player, SessionState st, Action action) {
        st.pendingHighRisk = null;
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            setNotice(st, "対象の看板店が見つかりません", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord shop = shopOpt.get();
        if (!canManage(player, shop)) {
            setNotice(st, "自分の店だけ管理できます", true);
            pushSnapshot(player, st);
            return;
        }
        st.tab = SignShopWireCodec.TAB_MANAGE;
        st.selectedShopId = shop.shopId().toString();
        st.draft = buildManageDraft(shop);
        setNotice(st, "", false);
        pushSnapshot(player, st);
    }

    private void handleManageSwapHand(Player player, SessionState st, Action action) {
        if (player.isDead()) {
            setNotice(st, "死亡中は操作できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (store.readOnly()) {
            setNotice(st, "店データが読み取り専用のため変更できません", true);
            pushSnapshot(player, st);
            return;
        }
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            setNotice(st, "対象の看板店が見つかりません", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord shop = shopOpt.get();
        if (!canManage(player, shop)) {
            setNotice(st, "自分の店だけ変更できます", true);
            pushSnapshot(player, st);
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || ItemNames.isAir(hand.getType())) {
            setNotice(st, "変更先のアイテムをメインハンドに持ってください", true);
            pushSnapshot(player, st);
            return;
        }
        String reject = ShopItemRules.rejectReason(hand);
        if (reject != null) {
            setNotice(st, reject, true);
            pushSnapshot(player, st);
            return;
        }
        if (st.draft == null
                || st.draft.guiMode != ShopQuickCreateGui.GuiMode.MANAGE
                || !shop.shopId().equals(st.draft.existingShopId)) {
            st.draft = buildManageDraft(shop);
        }
        st.tab = SignShopWireCodec.TAB_MANAGE;
        st.selectedShopId = shop.shopId().toString();
        ItemStack next = hand.clone();
        next.setAmount(1);
        st.draft.template = next;
        setNotice(st, "手持ちアイテムへ仮変更しました（「保存」で確定）", false);
        pushSnapshot(player, st);
    }

    private void handleManageSave(Player player, SessionState st, Action action) {
        if (player.isDead()) {
            setNotice(st, "死亡中は操作できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (store.readOnly()) {
            setNotice(st, "店データが読み取り専用のため保存できません", true);
            pushSnapshot(player, st);
            return;
        }
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            setNotice(st, "対象の看板店が見つかりません", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord shop = shopOpt.get();
        if (!canManage(player, shop)) {
            setNotice(st, "自分の店だけ変更できます", true);
            pushSnapshot(player, st);
            return;
        }
        ShopMode mode = "BUY".equalsIgnoreCase(action.shopMode()) ? ShopMode.BUY : ShopMode.SELL;
        PricingMode pMode =
                "ORACLE".equalsIgnoreCase(action.pricingMode()) ? PricingMode.ORACLE : PricingMode.MANUAL;
        long priceMinor = action.priceMinor();
        if (pMode == PricingMode.MANUAL
                && (priceMinor <= 0L || priceMinor > ShopPriceParser.MAX_PRICE_MINOR)) {
            setNotice(st, "価格が不正です（1以上の正の数を指定してください）", true);
            pushSnapshot(player, st);
            return;
        }
        ShopQuickCreateGui.SessionState draft =
                (st.draft != null
                                && st.draft.guiMode == ShopQuickCreateGui.GuiMode.MANAGE
                                && shop.shopId().equals(st.draft.existingShopId))
                        ? st.draft
                        : buildManageDraft(shop);
        ShopMode prevMode = draft.shopMode;
        PricingMode prevPricing = draft.pricingMode;
        long prevPrice = draft.manualPriceMinor;
        draft.shopMode = mode;
        draft.pricingMode = pMode;
        if (pMode == PricingMode.MANUAL) {
            draft.manualPriceMinor = priceMinor;
        }
        boolean ok = delegate != null && delegate.updateShop(player, draft);
        if (ok) {
            store.byId(shop.shopId()).ifPresent(updated -> st.draft = buildManageDraft(updated));
            setNotice(st, "看板店の設定を保存しました", false);
        } else {
            draft.shopMode = prevMode;
            draft.pricingMode = prevPricing;
            draft.manualPriceMinor = prevPrice;
            setNotice(st, "保存できませんでした（チャットを確認してください）", true);
        }
        pushSnapshot(player, st);
    }

    private void handleManageDelete(Player player, SessionState st, Action action) {
        if (player.isDead()) {
            setNotice(st, "死亡中は操作できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (store.readOnly()) {
            setNotice(st, "店データが読み取り専用のため削除できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (!action.confirmed()) {
            setNotice(st, "削除は2クリック確認が必要です", true);
            pushSnapshot(player, st);
            return;
        }
        Optional<ShopRecord> shopOpt = findShopById(action.shopId());
        if (shopOpt.isEmpty()) {
            setNotice(st, "対象の看板店が見つかりません", true);
            pushSnapshot(player, st);
            return;
        }
        ShopRecord shop = shopOpt.get();
        if (!canManage(player, shop)) {
            setNotice(st, "自分の店だけ削除できます", true);
            pushSnapshot(player, st);
            return;
        }
        boolean ok = delegate != null && delegate.deleteShop(player, shop.shopId());
        if (ok) {
            st.draft = null;
            st.selectedShopId = "";
            ensureManageDraftSelected(player, st);
            setNotice(st, "看板店を削除しました（チェスト中身は残ります）", false);
        } else {
            setNotice(st, "削除できませんでした", true);
        }
        pushSnapshot(player, st);
    }

    private void handleCreateConfirm(Player player, SessionState st, Action action) {
        if (player.isDead()) {
            setNotice(st, "死亡中は操作できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (store.readOnly()) {
            setNotice(st, "店データが読み取り専用のため作成できません", true);
            pushSnapshot(player, st);
            return;
        }
        if (st.draft == null || st.draft.guiMode != ShopQuickCreateGui.GuiMode.CREATE) {
            setNotice(st, "出店セッションが無効です。チェストを Shift+左クリックしてください", true);
            pushSnapshot(player, st);
            return;
        }
        if (!st.draft.worldName.equals(action.worldName())
                || st.draft.chestX != action.chestX()
                || st.draft.chestY != action.chestY()
                || st.draft.chestZ != action.chestZ()) {
            setNotice(st, "対象チェストの座標が一致しません", true);
            pushSnapshot(player, st);
            return;
        }
        ShopMode mode = "BUY".equalsIgnoreCase(action.shopMode()) ? ShopMode.BUY : ShopMode.SELL;
        PricingMode pMode =
                "ORACLE".equalsIgnoreCase(action.pricingMode()) ? PricingMode.ORACLE : PricingMode.MANUAL;
        long priceMinor = action.priceMinor();
        if (pMode == PricingMode.MANUAL
                && (priceMinor <= 0L || priceMinor > ShopPriceParser.MAX_PRICE_MINOR)) {
            setNotice(st, "価格が不正です（1以上の正の数を指定してください）", true);
            pushSnapshot(player, st);
            return;
        }
        ShopMode prevMode = st.draft.shopMode;
        PricingMode prevPricing = st.draft.pricingMode;
        long prevPrice = st.draft.manualPriceMinor;
        st.draft.shopMode = mode;
        st.draft.pricingMode = pMode;
        if (pMode == PricingMode.MANUAL) {
            st.draft.manualPriceMinor = priceMinor;
        }
        boolean ok = delegate != null && delegate.createShop(player, st.draft);
        if (ok) {
            ShopRecord created =
                    store.byChest(
                                    st.draft.worldName,
                                    st.draft.chestX,
                                    st.draft.chestY,
                                    st.draft.chestZ)
                            .orElse(null);
            st.tab = SignShopWireCodec.TAB_MANAGE;
            if (created != null) {
                st.selectedShopId = created.shopId().toString();
                st.draft = buildManageDraft(created);
            } else {
                st.draft = null;
                ensureManageDraftSelected(player, st);
            }
            setNotice(st, "看板店を作成しました！", false);
        } else {
            st.draft.shopMode = prevMode;
            st.draft.pricingMode = prevPricing;
            st.draft.manualPriceMinor = prevPrice;
            setNotice(st, "出店できませんでした（チャットを確認してください）", true);
        }
        pushSnapshot(player, st);
    }

    private void handleOpenClassic(Player player, SessionState st) {
        st.open = false;
        st.snapshotSeq.incrementAndGet();
        sessions.remove(player.getUniqueId());
        sendClosedSnapshot(player, st);
        if (delegate == null) {
            return;
        }
        if (SignShopWireCodec.TAB_CREATE.equals(st.tab)
                && st.draft != null
                && st.draft.guiMode == ShopQuickCreateGui.GuiMode.CREATE) {
            delegate.openClassicCreateOrManage(player, st.draft);
        } else if (SignShopWireCodec.TAB_MANAGE.equals(st.tab)
                && st.draft != null
                && st.draft.existingShopId != null
                && store.byId(st.draft.existingShopId)
                        .map(s -> canManage(player, s))
                        .orElse(false)) {
            delegate.openClassicCreateOrManage(player, st.draft);
        } else {
            delegate.openClassicBrowser(player, st.filter, st.sort, st.query, st.page);
        }
    }

    private void ensureManageDraftSelected(Player player, SessionState st) {
        if (st.draft != null
                && st.draft.guiMode == ShopQuickCreateGui.GuiMode.MANAGE
                && st.draft.existingShopId != null
                && store.byId(st.draft.existingShopId)
                        .map(s -> canManage(player, s))
                        .orElse(false)) {
            return;
        }
        List<ShopRecord> owned = store.byOwner(player.getUniqueId());
        if (owned.isEmpty()) {
            st.draft = null;
            st.selectedShopId = "";
            return;
        }
        ShopRecord first = owned.get(0);
        st.selectedShopId = first.shopId().toString();
        st.draft = buildManageDraft(first);
    }

    private ShopQuickCreateGui.SessionState buildManageDraft(ShopRecord shop) {
        OptionalLong oracleOpt =
                pricing != null ? pricing.liveOracleQuoteMinor(shop.template()) : OptionalLong.empty();
        long manualBase =
                shop.unitPriceMinor() > 0L
                        ? shop.unitPriceMinor()
                        : oracleOpt.orElse(100L * ShopQuickCreateGui.SessionState.unitMinor(currencyScale));
        return new ShopQuickCreateGui.SessionState(
                ShopQuickCreateGui.GuiMode.MANAGE,
                shop.shopId(),
                shop.worldName(),
                shop.chestX(),
                shop.chestY(),
                shop.chestZ(),
                currencyScale,
                shop.template(),
                shop.mode(),
                shop.pricingMode(),
                manualBase);
    }

    void pushSnapshot(Player player, SessionState st) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID viewerId = player.getUniqueId();
        boolean isAdmin = player.hasPermission("fugu.signshop.admin");
        boolean readOnly = store.readOnly();
        String tab = st.tab;
        ShopBrowser.FilterMode filter = st.filter;
        ShopBrowser.SortMode sort = st.sort;
        String query = st.query;
        int reqPage = st.page;
        String selectedShopId = st.selectedShopId;
        String notice = st.notice;
        boolean noticeError = st.noticeError;
        long now = clockMs.getAsLong();
        String armedId = "";
        PendingHighRisk phr = st.pendingHighRisk;
        if (phr != null && (now - phr.armedAtMs()) >= 0L && (now - phr.armedAtMs()) <= HIGH_RISK_ARM_MAX_MS) {
            armedId = phr.shopId();
        } else {
            st.pendingHighRisk = null;
        }

        // Snapshot all Bukkit/ShopStore data on the main thread
        List<ShopBrowser.Entry> allEntries = ShopBrowser.browse(store, this::safeStock);
        List<ShopBrowser.Entry> filtered =
                ShopBrowser.filterAndSort(
                        allEntries,
                        filter,
                        sort,
                        query,
                        shop -> pricing != null ? pricing.quoteFor(shop).amountMinor() : shop.unitPriceMinor());
        int totalMatches = filtered.size();
        int totalPages = Math.max(1, (totalMatches + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(reqPage, totalPages - 1));
        st.page = page;
        int from = page * PAGE_SIZE;
        int to = Math.min(totalMatches, from + PAGE_SIZE);
        List<ShopEntryView> browseViews = new ArrayList<>(Math.max(0, to - from));
        for (int i = from; i < to; i++) {
            ShopBrowser.Entry e = filtered.get(i);
            browseViews.add(toEntryView(e.shop(), e.stock(), viewerId));
        }

        List<ShopRecord> ownedRecords = store.byOwner(viewerId);
        int ownedCap = Math.min(60, ownedRecords.size());
        List<ShopEntryView> myViews = new ArrayList<>(ownedCap);
        for (int i = 0; i < ownedCap; i++) {
            ShopRecord r = ownedRecords.get(i);
            myViews.add(toEntryView(r, safeStock(r), viewerId));
        }

        DraftView draftView = toDraftView(st.draft);
        ShopSalesLedger.OwnerTotals totals =
                salesLedger != null
                        ? salesLedger.totalsForOwner(viewerId)
                        : ShopSalesLedger.OwnerTotals.EMPTY;
        List<ShopSalesLedger.SaleRecord> recent =
                salesLedger != null ? salesLedger.recentForOwner(viewerId, 25) : List.of();
        List<SaleRowView> saleViews = new ArrayList<>(recent.size());
        for (ShopSalesLedger.SaleRecord r : recent) {
            saleViews.add(
                    new SaleRowView(
                            r.timestampMs(),
                            r.mode().name(),
                            r.itemNameJa(),
                            r.quantity(),
                            r.grossMinor(),
                            r.netMinor(),
                            r.taxMinor(),
                            r.actorName()));
        }

        final String finalArmedId = armedId;
        final long seq = st.snapshotSeq.incrementAndGet();
        asyncExecutor.execute(
                () -> {
                    long balance = 0L;
                    try {
                        balance = Math.max(0L, balancePort.readPlayerBalanceMinor(viewerId));
                    } catch (RuntimeException ex) {
                        logger.log(Level.FINE, "SignShop balance lookup failed", ex);
                    }
                    Snapshot snapshot =
                            new Snapshot(
                                    true,
                                    isAdmin,
                                    readOnly,
                                    tab,
                                    filter.name(),
                                    sort.name(),
                                    query,
                                    page,
                                    totalPages,
                                    totalMatches,
                                    balance,
                                    currencyScale,
                                    taxPercent,
                                    notice,
                                    noticeError,
                                    selectedShopId,
                                    finalArmedId,
                                    browseViews,
                                    myViews,
                                    draftView,
                                    totals.sellCount(),
                                    totals.sellNetMinor(),
                                    totals.buyCount(),
                                    totals.buyGrossMinor(),
                                    saleViews);
                    try {
                        byte[] encoded = SignShopWireCodec.encodeSnapshotS2C(snapshot);
                        mainExecutor.execute(
                                () -> {
                                    if ((plugin == null || plugin.isEnabled())
                                            && player.isOnline()
                                            && delegate != null
                                            && sessions.get(viewerId) == st
                                            && st.open
                                            && !classicOptOut.contains(viewerId)
                                            && st.snapshotSeq.get() == seq) {
                                        delegate.sendPacket(player, encoded);
                                    }
                                });
                    } catch (IOException ex) {
                        logger.log(Level.WARNING, "Failed to encode SignShop S2C snapshot", ex);
                    }
                });
    }

    private void sendClosedSnapshot(Player player, SessionState st) {
        if (player == null || !player.isOnline() || delegate == null) {
            return;
        }
        Snapshot closed =
                new Snapshot(
                        false,
                        false,
                        false,
                        st != null ? st.tab : SignShopWireCodec.TAB_BROWSE,
                        "ALL",
                        "DEFAULT",
                        "",
                        0,
                        1,
                        0,
                        0L,
                        currencyScale,
                        taxPercent,
                        "",
                        false,
                        "",
                        "",
                        List.of(),
                        List.of(),
                        null,
                        0,
                        0L,
                        0,
                        0L,
                        List.of());
        try {
            delegate.sendPacket(player, SignShopWireCodec.encodeSnapshotS2C(closed));
        } catch (IOException ex) {
            logger.log(Level.FINE, "Failed to send closed SignShop snapshot", ex);
        }
    }

    private ShopEntryView toEntryView(ShopRecord shop, int stock, UUID viewerId) {
        ItemStack template = shop.template();
        ShopPricing.Quote quote = pricing != null ? pricing.quoteFor(shop) : null;
        long unitMinor = quote != null ? quote.amountMinor() : shop.unitPriceMinor();
        long oracleMinor =
                pricing != null ? pricing.liveOracleQuoteMinor(template).orElse(0L) : 0L;
        String source = quote != null ? quote.source() : (shop.pricingMode() == PricingMode.ORACLE ? "相場" : "手動");
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        boolean highRisk = ItemNames.isHighRisk(template);
        boolean hasCustomMeta = template != null && template.hasItemMeta();
        return new ShopEntryView(
                shop.shopId().toString(),
                shop.ownerName(),
                viewerId != null && viewerId.equals(shop.ownerId()),
                shop.mode().name(),
                shop.pricingMode().name(),
                materialKey(template),
                ItemNames.japanese(template),
                summarizeMeta(template),
                highRisk,
                hasCustomMeta,
                unitMinor,
                oracleMinor,
                source,
                stock,
                shop.worldName(),
                x,
                y,
                z,
                computeTermsToken(shop, quote));
    }

    private DraftView toDraftView(ShopQuickCreateGui.SessionState draft) {
        if (draft == null) {
            return null;
        }
        ItemStack template = draft.template;
        long oracleMinor =
                pricing != null ? pricing.liveOracleQuoteMinor(template).orElse(0L) : 0L;
        int stock = 0;
        if (draft.existingShopId != null) {
            stock = store.byId(draft.existingShopId).map(this::safeStock).orElse(0);
        }
        return new DraftView(
                draft.guiMode == ShopQuickCreateGui.GuiMode.CREATE,
                draft.existingShopId == null ? "" : draft.existingShopId.toString(),
                draft.worldName,
                draft.chestX,
                draft.chestY,
                draft.chestZ,
                materialKey(template),
                ItemNames.japanese(template),
                summarizeMeta(template),
                ItemNames.isHighRisk(template),
                draft.shopMode.name(),
                draft.pricingMode.name(),
                draft.manualPriceMinor,
                oracleMinor,
                stock);
    }

    static String computeTermsToken(ShopRecord shop, ShopPricing.Quote quote) {
        long unitMinor = quote != null ? quote.amountMinor() : shop.unitPriceMinor();
        String hash = templateFingerprint(shop.template());
        return shop.mode().name() + "|" + shop.pricingMode().name() + "|" + unitMinor + "|" + hash;
    }

    private static String templateFingerprint(ItemStack stack) {
        if (stack == null) {
            return "air";
        }
        try {
            byte[] serialized = stack.serializeAsBytes();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(serialized);
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            // Pure-Java / mock fallback when Paper serialization is unavailable
            String raw = stack.getType().name() + ":" + stack.getAmount() + ":" + stack.hashCode();
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(16);
                for (int i = 0; i < 8; i++) {
                    sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
                }
                return sb.toString();
            } catch (Exception ex) {
                return Integer.toHexString(raw.hashCode());
            }
        }
    }

    private static String materialKey(ItemStack stack) {
        if (stack == null || stack.getType() == null) {
            return "minecraft:chest";
        }
        return "minecraft:" + stack.getType().name().toLowerCase(Locale.ROOT);
    }

    private static String summarizeMeta(ItemStack stack) {
        if (stack == null || ItemNames.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        Map<String, Integer> ench = ItemNames.inspectTrueEnchants(stack);
        int shown = 0;
        for (Map.Entry<String, Integer> e : ench.entrySet()) {
            if (shown >= 3) {
                parts.add("他" + (ench.size() - shown) + "種");
                break;
            }
            parts.add(e.getKey() + " Lv" + e.getValue());
            shown++;
        }
        String dur = ItemNames.durabilityText(stack);
        if (dur != null) {
            parts.add("耐久 " + dur);
        }
        if (ItemNames.hasGachaPrize(stack)) {
            parts.add("ガチャ景品");
        }
        return String.join(" / ", parts);
    }

    private int safeStock(ShopRecord shop) {
        try {
            return ShopVisuals.stockForSign(shop);
        } catch (Throwable ignored) {
            return Math.max(0, shop.cachedStock());
        }
    }

    private Optional<ShopRecord> findShopById(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return Optional.empty();
        }
        try {
            return store.byId(UUID.fromString(rawId.trim()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static boolean canManage(Player player, ShopRecord shop) {
        return shop.ownerId().equals(player.getUniqueId())
                || player.hasPermission("fugu.signshop.admin");
    }

    private static void setNotice(SessionState st, String msg, boolean error) {
        st.notice = msg == null ? "" : msg;
        st.noticeError = error;
    }

    private static ShopBrowser.FilterMode parseFilter(String raw) {
        if ("SELL".equalsIgnoreCase(raw)) {
            return ShopBrowser.FilterMode.SELL;
        }
        if ("BUY".equalsIgnoreCase(raw)) {
            return ShopBrowser.FilterMode.BUY;
        }
        if ("IN_STOCK".equalsIgnoreCase(raw)) {
            return ShopBrowser.FilterMode.IN_STOCK;
        }
        return ShopBrowser.FilterMode.ALL;
    }

    private static ShopBrowser.SortMode parseSort(String raw) {
        if ("PRICE_ASC".equalsIgnoreCase(raw)) {
            return ShopBrowser.SortMode.PRICE_ASC;
        }
        if ("PRICE_DESC".equalsIgnoreCase(raw)) {
            return ShopBrowser.SortMode.PRICE_DESC;
        }
        return ShopBrowser.SortMode.DEFAULT;
    }

    private static long fetchBalanceSync(UUID playerId, CurrencyId currencyId) {
        if (playerId == null || currencyId == null || Bukkit.getServer() == null) {
            return 0L;
        }
        RegisteredServiceProvider<CurrencyService> curRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> ctlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (curRsp == null || ctlRsp == null) {
            return 0L;
        }
        ControlPlaneService.StatusResult status = ctlRsp.getProvider().status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return 0L;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService.BalanceResult bal =
                curRsp.getProvider()
                        .getBalance(
                                new CurrencyService.BalanceRequest(
                                        new PlayerId(playerId.toString()), currencyId, ctx));
        if (bal == null || bal.errorCode() != FuguErrorCode.OK || bal.balance().isEmpty()) {
            return 0L;
        }
        return Math.max(0L, bal.balance().get().amountMinor());
    }

    private static final class PluginActionDelegate implements ActionDelegate {
        private final SignShopPlugin plugin;
        private final ShopBrowserGui browserGui;
        private final ShopQuickCreateGui quickCreateGui;

        private PluginActionDelegate(
                SignShopPlugin plugin, ShopBrowserGui browserGui, ShopQuickCreateGui quickCreateGui) {
            this.plugin = plugin;
            this.browserGui = browserGui;
            this.quickCreateGui = quickCreateGui;
        }

        @Override
        public boolean createShop(Player player, ShopQuickCreateGui.SessionState state) {
            return plugin.createShopFromGui(player, state);
        }

        @Override
        public boolean updateShop(Player player, ShopQuickCreateGui.SessionState state) {
            return plugin.updateShopFromGui(player, state);
        }

        @Override
        public boolean deleteShop(Player player, UUID shopId) {
            return plugin.deleteShopFromGui(player, shopId);
        }

        @Override
        public void executeRemoteTrade(
                Player player, ShopRecord shop, int qty, Runnable onSettled) {
            if (plugin.purchases() != null) {
                plugin.purchases().tryTradeRemote(player, shop, qty, onSettled);
            }
        }

        @Override
        public void openClassicBrowser(
                Player player,
                ShopBrowser.FilterMode filter,
                ShopBrowser.SortMode sort,
                String query,
                int page) {
            if (browserGui != null) {
                browserGui.open(player, filter, sort, query, page);
            }
        }

        @Override
        public void openClassicCreateOrManage(Player player, ShopQuickCreateGui.SessionState draft) {
            if (quickCreateGui != null && draft != null) {
                quickCreateGui.openState(player, draft);
            }
        }

        @Override
        public void sendLocateMessage(Player viewer, ShopRecord shop, int stock) {
            if (browserGui != null && viewer != null) {
                viewer.sendMessage(browserGui.formatShopClickMessage(shop, stock, viewer));
            }
        }

        @Override
        public void sendPacket(Player player, byte[] payload) {
            player.sendPluginMessage(plugin, SignShopWireCodec.S2C_CHANNEL, payload);
        }
    }
}
