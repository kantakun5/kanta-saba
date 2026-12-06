package dev.fugu.villager;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.util.RayTraceResult;

/** Inline companion panel provider for {@code villager_prices} and {@code op_villager}. */
public final class VillagerHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "villager_prices";
    public static final String OP_ENTRY_ID = "op_villager";
    public static final String ACTION_VIEW_ALL = "view_all";
    public static final String ACTION_VIEW_TARGET = "view_target";
    public static final String ACTION_VIEW_REP = "view_rep";
    public static final String ACTION_QUOTE_ITEM = "quote_item";

    public static final String ACTION_REQ_SPAWN = "req_spawn";
    public static final String ACTION_CONFIRM_SPAWN = "confirm_spawn";
    public static final String ACTION_REQ_RESTOCK = "req_restock";
    public static final String ACTION_CONFIRM_RESTOCK = "confirm_restock";
    public static final String ACTION_REQ_RELOAD = "req_reload";
    public static final String ACTION_CONFIRM_RELOAD = "confirm_reload";
    public static final String ACTION_REQ_REMOVE = "req_remove";
    public static final String ACTION_CONFIRM_REMOVE = "confirm_remove";
    public static final String ACTION_CANCEL_OP = "cancel_op";
    public static final String ACTION_REP_ADD = "rep_add";

    static final double RAYTRACE_RANGE = 5.0;
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final int MAX_SELECTABLE_TRADERS = 12;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID, OP_ENTRY_ID);

    enum ViewMode {
        TARGET,
        ALL,
        REP
    }

    enum PendingOpAction {
        SPAWN,
        RESTOCK,
        RELOAD,
        REMOVE
    }

    record PendingOpConfirm(PendingOpAction action, String traderId) {}

    record QuotePreview(String query, String itemId, String priceText, String sourceText) {}

    record TradeOfferEntry(
            String itemName, String priceText, String detail, boolean soldOut, boolean locked) {}

    record TargetVillagerInfo(
            String name,
            String professionLabel,
            int level,
            boolean fixedTrader,
            int tier,
            String tierName,
            List<TradeOfferEntry> offers) {}

    record TraderCatalogEntry(
            String id,
            String displayName,
            String profession,
            int itemCount,
            double multiplier,
            boolean buybackAll,
            int buybackCount,
            int tier,
            String tierName,
            String discountText,
            List<String> sampleItems,
            int reputation,
            int nextTierPoints,
            int purchaseLimit,
            String deliveryStatus,
            int saleRepToday,
            int saleRepCap) {
        TraderCatalogEntry(
                String id,
                String displayName,
                String profession,
                int itemCount,
                double multiplier,
                boolean buybackAll,
                int buybackCount,
                int tier,
                String tierName,
                String discountText,
                List<String> sampleItems) {
            this(
                    id,
                    displayName,
                    profession,
                    itemCount,
                    multiplier,
                    buybackAll,
                    buybackCount,
                    tier,
                    tierName,
                    discountText,
                    sampleItems,
                    0,
                    20,
                    1,
                    "納品なし",
                    0,
                    5);
        }
    }

    private final FuguVillagerBridgePlugin plugin;
    private final Map<UUID, ViewMode> modeByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, QuotePreview> quoteByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> selectedTraderByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, PendingOpConfirm> pendingOpByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> repInputByPlayer = new ConcurrentHashMap<>();

    public VillagerHubPanelProvider(FuguVillagerBridgePlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(request.entryId(), future, () -> future.complete(handleOnMain(request, false)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(request.entryId(), future, () -> future.complete(handleOnMain(request, true)));
        return future;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        modeByPlayer.remove(id);
        quoteByPlayer.remove(id);
        selectedTraderByPlayer.remove(id);
        pendingOpByPlayer.remove(id);
        repInputByPlayer.remove(id);
    }

    public void clearState() {
        modeByPlayer.clear();
        quoteByPlayer.clear();
        selectedTraderByPlayer.clear();
        pendingOpByPlayer.clear();
        repInputByPlayer.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (OP_ENTRY_ID.equals(entryId)) {
            return handleOpOnMain(request, isAction);
        }
        if (!ENTRY_ID.equals(entryId)) {
            return stoppedView(entryId);
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission("fugu.villager.use")) {
            return permissionDeniedView();
        }

        UUID playerId = player.getUniqueId();
        VillagerPricing pricing =
                plugin.purchaseService() != null
                        ? plugin.purchaseService().pricing()
                        : new VillagerPricing(plugin);
        VillagerBarter barter =
                plugin.purchaseService() != null
                        ? plugin.purchaseService().barter()
                        : new VillagerBarter(pricing);
        TraderCatalog catalog = plugin.traders();

        ViewMode requestedMode = null;
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction) {
            switch (request.actionId()) {
                case ACTION_VIEW_ALL -> requestedMode = ViewMode.ALL;
                case ACTION_VIEW_TARGET -> requestedMode = ViewMode.TARGET;
                case ACTION_VIEW_REP -> requestedMode = ViewMode.REP;
                case ACTION_QUOTE_ITEM -> {
                    QuoteOutcome outcome = evaluateQuote(request.input(), pricing);
                    if (outcome.preview() != null) {
                        putBounded(quoteByPlayer, playerId, outcome.preview());
                    }
                    notice = outcome.notice();
                    noticeTone = outcome.tone();
                }
                default -> {
                    // Keep current mode.
                }
            }
        }

        ViewMode mode = resolveMode(playerId, requestedMode);
        AbstractVillager looked = lookAtVillager(player);
        TargetVillagerInfo targetInfo =
                looked == null ? null : readTargetInfo(player, looked, catalog, pricing, barter);
        List<TraderCatalogEntry> catalogEntries = readCatalogEntries(player, catalog);
        if (notice.isEmpty() && requestedMode == ViewMode.TARGET && targetInfo == null) {
            notice = "視線先に村人が見つかりません（5m以内）";
            noticeTone = HubPanelView.TONE_WARN;
        }
        QuotePreview quote = quoteByPlayer.get(playerId);
        return buildView(mode, targetInfo, catalogEntries, quote, notice, noticeTone);
    }

    private record QuoteOutcome(QuotePreview preview, String notice, String tone) {}

    private static QuoteOutcome evaluateQuote(String rawInput, VillagerPricing pricing) {
        String trimmed = rawInput == null ? "" : rawInput.trim();
        if (trimmed.isEmpty()) {
            return new QuoteOutcome(
                    null, "アイテムIDを入力してください（例: DIAMOND）", HubPanelView.TONE_WARN);
        }
        String key = trimmed;
        int colon = key.indexOf(':');
        if (colon >= 0) {
            key = key.substring(colon + 1);
        }
        Material mat = Material.matchMaterial(key);
        if (mat == null || mat.isAir() || !mat.isItem()) {
            return new QuoteOutcome(
                    null, "不明なアイテムIDです: " + trimmed, HubPanelView.TONE_WARN);
        }
        VillagerPricing.ValueRecv v = pricing.valueOfUnit(mat);
        String priceText = pricing.formatMajor(v.unitMinor()) + " ふぐコイン";
        String sourceText =
                v.source() + (v.oracleVersion() > 0 ? " v" + v.oracleVersion() : "");
        QuotePreview preview =
                new QuotePreview(trimmed, mat.getKey().toString(), priceText, sourceText);
        return new QuoteOutcome(
                preview,
                "見積: " + preview.itemId() + " = " + priceText + " (" + sourceText + ")",
                HubPanelView.TONE_OK);
    }

    private HubPanelView handleOpOnMain(HubPanelRequest request, boolean isAction) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null
                || !player.isOnline()
                || (!player.hasPermission("fugu.villager.admin") && !player.isOp())) {
            return opPermissionDeniedView();
        }
        UUID adminId = player.getUniqueId();
        TraderCatalog catalog = plugin.traders();
        List<TraderDefinition> traders =
                catalog == null ? List.of() : List.copyOf(catalog.all());
        String selectedId = resolveSelectedTrader(adminId, traders);

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        if (isAction) {
            String actionId = request.actionId();
            if (actionId.startsWith("select_tr_")) {
                int idx = parseIndexSuffix(actionId, "select_tr_");
                if (idx >= 0 && idx < Math.min(traders.size(), MAX_SELECTABLE_TRADERS)) {
                    selectedId = traders.get(idx).id();
                    putBounded(selectedTraderByPlayer, adminId, selectedId);
                    pendingOpByPlayer.remove(adminId);
                    notice = "トレーダーを選択しました: " + traders.get(idx).displayName();
                    noticeTone = HubPanelView.TONE_INFO;
                }
            } else {
                switch (actionId) {
                    case ACTION_REQ_SPAWN -> {
                        if (selectedId == null) {
                            notice = "召喚するトレーダーを選択してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            putBounded(
                                    pendingOpByPlayer,
                                    adminId,
                                    new PendingOpConfirm(PendingOpAction.SPAWN, selectedId));
                            notice = "確認: 選択トレーダー (" + selectedId + ") を現在地に召喚しますか？";
                            noticeTone = HubPanelView.TONE_WARN;
                        }
                    }
                    case ACTION_CONFIRM_SPAWN -> {
                        PendingOpConfirm pending = pendingOpByPlayer.remove(adminId);
                        String targetId = pending != null && pending.action() == PendingOpAction.SPAWN
                                ? pending.traderId()
                                : null;
                        if (targetId == null) {
                            notice = "確認期限が切れました。もう一度操作してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            try {
                                Villager spawned = plugin.traderSpawn().spawn(player, targetId);
                                notice = "召喚しました: " + targetId + " (" + spawned.getUniqueId() + ")";
                                noticeTone = HubPanelView.TONE_OK;
                                refreshDashboard = true;
                            } catch (RuntimeException ex) {
                                notice = "召喚に失敗しました: " + ex.getMessage();
                                noticeTone = HubPanelView.TONE_DANGER;
                            }
                        }
                    }
                    case ACTION_REQ_RESTOCK -> {
                        putBounded(
                                pendingOpByPlayer,
                                adminId,
                                new PendingOpConfirm(PendingOpAction.RESTOCK, selectedId));
                        notice = "確認: 全固有トレーダーの在庫を強制補充しますか？";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                    case ACTION_CONFIRM_RESTOCK -> {
                        PendingOpConfirm pending = pendingOpByPlayer.remove(adminId);
                        if (pending == null || pending.action() != PendingOpAction.RESTOCK) {
                            notice = "確認期限が切れました";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            int changed = plugin.traderRestock().restockAll(true);
                            notice = "全固有トレーダーの在庫を補充しました: " + changed + "人";
                            noticeTone = HubPanelView.TONE_OK;
                        }
                    }
                    case ACTION_REQ_RELOAD -> {
                        putBounded(
                                pendingOpByPlayer,
                                adminId,
                                new PendingOpConfirm(PendingOpAction.RELOAD, selectedId));
                        notice = "確認: traders.yml を再読込し全トレーダーを再構築しますか？";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                    case ACTION_CONFIRM_RELOAD -> {
                        PendingOpConfirm pending = pendingOpByPlayer.remove(adminId);
                        if (pending == null || pending.action() != PendingOpAction.RELOAD) {
                            notice = "確認期限が切れました";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            plugin.traders().reload();
                            plugin.traderSpawn().rebuildAll();
                            traders = List.copyOf(plugin.traders().all());
                            selectedId = resolveSelectedTrader(adminId, traders);
                            notice = "traders.yml を再読込しました: " + traders.size() + "人";
                            noticeTone = HubPanelView.TONE_OK;
                        }
                    }
                    case ACTION_REQ_REMOVE -> {
                        putBounded(
                                pendingOpByPlayer,
                                adminId,
                                new PendingOpConfirm(PendingOpAction.REMOVE, selectedId));
                        notice = "確認: 視線先の固有トレーダーを削除しますか？";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                    case ACTION_CONFIRM_REMOVE -> {
                        PendingOpConfirm pending = pendingOpByPlayer.remove(adminId);
                        if (pending == null || pending.action() != PendingOpAction.REMOVE) {
                            notice = "確認期限が切れました";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            boolean removed = plugin.traderSpawn().removeLookedAt(player);
                            notice = removed ? "視線先の固有トレーダーを削除しました" : "視線先に固有トレーダーが見つかりません";
                            noticeTone = removed ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                        }
                    }
                    case ACTION_CANCEL_OP -> {
                        pendingOpByPlayer.remove(adminId);
                        notice = "操作をキャンセルしました";
                        noticeTone = HubPanelView.TONE_INFO;
                    }
                    case ACTION_REP_ADD -> {
                        pendingOpByPlayer.remove(adminId);
                        String raw = request.input() == null ? "" : request.input().trim();
                        putBounded(repInputByPlayer, adminId, raw);
                        RepAdjustOutcome out = applyRepAdjust(catalog, selectedId, raw);
                        notice = out.notice();
                        noticeTone = out.tone();
                    }
                    default -> {
                        // Ignore unknown action.
                    }
                }
            }
        }

        BetterModelHook bm = plugin.betterModel();
        boolean bmAvailable = bm != null && bm.available();
        Set<String> bmKeys = bm != null ? bm.keys() : Set.of();
        PendingOpConfirm pending = pendingOpByPlayer.get(adminId);
        String repInput = repInputByPlayer.getOrDefault(adminId, "");
        return buildOpView(
                        bmAvailable,
                        bmKeys,
                        traders,
                        selectedId,
                        pending,
                        repInput)
                .withNotice(notice, noticeTone, refreshDashboard);
    }

    private record RepAdjustOutcome(String notice, String tone) {}

    static RepAdjustOutcome applyRepAdjust(TraderCatalog catalog, String traderId, String raw) {
        if (catalog == null || traderId == null || traderId.isBlank()) {
            return new RepAdjustOutcome("トレーダーを選択してください", HubPanelView.TONE_WARN);
        }
        Optional<TraderDefinition> def = catalog.get(traderId);
        if (def.isEmpty()) {
            return new RepAdjustOutcome("トレーダーが見つかりません: " + traderId, HubPanelView.TONE_WARN);
        }
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return new RepAdjustOutcome(
                    "入力例: Steve 10（プレイヤー名 増減値）", HubPanelView.TONE_WARN);
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length != 2) {
            return new RepAdjustOutcome(
                    "形式が不正です。例: Steve 10", HubPanelView.TONE_WARN);
        }
        Player target = Bukkit.getServer() == null ? null : Bukkit.getPlayerExact(parts[0]);
        if (target == null) {
            return new RepAdjustOutcome(
                    "オンラインプレイヤーが見つかりません: " + parts[0], HubPanelView.TONE_WARN);
        }
        int delta;
        try {
            delta = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            return new RepAdjustOutcome("増減値が整数ではありません: " + parts[1], HubPanelView.TONE_WARN);
        }
        int updated = catalog.addReputation(target, def.get().id(), delta);
        return new RepAdjustOutcome(
                target.getName()
                        + " の "
                        + def.get().displayName()
                        + " なじみ度を "
                        + (delta >= 0 ? "+" + delta : delta)
                        + " 変更しました（現在 " + updated + " pt）",
                HubPanelView.TONE_OK);
    }

    private String resolveSelectedTrader(UUID adminId, List<TraderDefinition> traders) {
        String current = selectedTraderByPlayer.get(adminId);
        if (current != null && traders.stream().anyMatch(t -> t.id().equals(current))) {
            return current;
        }
        if (traders.isEmpty()) {
            selectedTraderByPlayer.remove(adminId);
            return null;
        }
        String first = traders.get(0).id();
        putBounded(selectedTraderByPlayer, adminId, first);
        return first;
    }

    private static int parseIndexSuffix(String actionId, String prefix) {
        if (actionId == null || !actionId.startsWith(prefix)) {
            return -1;
        }
        try {
            return Integer.parseInt(actionId.substring(prefix.length()));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID key, V value) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
        map.put(key, value);
    }

    private ViewMode resolveMode(UUID playerId, ViewMode requestedMode) {
        if (modeByPlayer.size() > MAX_TRACKED_PLAYERS && !modeByPlayer.containsKey(playerId)) {
            modeByPlayer.clear();
        }
        if (requestedMode != null) {
            if (requestedMode == ViewMode.TARGET) {
                modeByPlayer.remove(playerId);
            } else {
                modeByPlayer.put(playerId, requestedMode);
            }
            return requestedMode;
        }
        return modeByPlayer.getOrDefault(playerId, ViewMode.TARGET);
    }

    private TargetVillagerInfo readTargetInfo(
            Player player,
            AbstractVillager villager,
            TraderCatalog catalog,
            VillagerPricing pricing,
            VillagerBarter barter) {
        Optional<TraderDefinition> fixedDef =
                catalog == null ? Optional.empty() : catalog.definition(villager);
        String name;
        String professionLabel;
        int level;
        boolean fixedTrader = fixedDef.isPresent();
        int tier = 0;
        String tierName = "";
        if (fixedDef.isPresent()) {
            TraderDefinition def = fixedDef.get();
            name = def.displayName();
            professionLabel = def.genre();
            level = 5;
            tier = catalog.tier(player, def.id());
            tierName = catalog.progression().tierName(tier);
        } else if (villager instanceof Villager v) {
            name = customNameOr(villager, "村人");
            professionLabel = v.getProfession().key().value().toUpperCase(Locale.ROOT);
            level = v.getVillagerLevel();
        } else {
            name = customNameOr(villager, "行商人");
            professionLabel = "WANDERING_TRADER";
            level = 1;
        }

        List<TradeOfferEntry> offers = new ArrayList<>();
        List<MerchantRecipe> recipes = villager.getRecipes();
        for (MerchantRecipe recipe : recipes) {
            if (VillagerBarter.isBarter(recipe)) {
                VillagerBarter.Quote q = barter.priceOf(villager, player, recipe);
                String itemLabel = itemLabel(recipe.getResult());
                String priceText =
                        VillagerBarter.formatGive(q.give())
                                + (q.coinMinor() > 0L
                                        ? " + " + pricing.formatMajor(q.coinMinor()) + " コイン"
                                        : "");
                String detail =
                        "物々交換 / 回数 "
                                + q.uses()
                                + "/"
                                + q.maxUses()
                                + (q.soldOut() ? " (売り切れ)" : "");
                offers.add(new TradeOfferEntry(itemLabel, priceText, detail, q.soldOut(), false));
            } else if (VillagerPricing.isEmeraldBuy(recipe)) {
                if (fixedDef.isPresent() && catalog != null) {
                    Optional<VillagerPricing.Quote> traderQuote =
                            catalog.quote(villager, player, recipe);
                    if (traderQuote.isPresent()) {
                        VillagerPricing.Quote q = traderQuote.get();
                        offers.add(
                                new TradeOfferEntry(
                                        itemLabel(recipe.getResult()),
                                        pricing.formatMajor(q.amountMinor()) + " ふぐコイン",
                                        "回数 " + q.uses() + "/" + q.maxUses() + (q.soldOut() ? " (売り切れ)" : ""),
                                        q.soldOut(),
                                        false));
                    } else {
                        Optional<TraderItem> item = catalog.itemFor(villager, recipe);
                        if (item.isPresent() && item.get().minTier() > tier) {
                            offers.add(
                                    new TradeOfferEntry(
                                            itemLabel(recipe.getResult()),
                                            "未解放 (Tier " + item.get().minTier() + ")",
                                            "なじみ度を上げると解放されます",
                                            false,
                                            true));
                        }
                    }
                } else {
                    VillagerPricing.Quote q = pricing.priceOf(villager, player, recipe);
                    String mult = String.format(Locale.ROOT, "×%.2f", q.factor());
                    String detail =
                            "回数 "
                                    + q.uses()
                                    + "/"
                                    + q.maxUses()
                                    + " ("
                                    + q.source()
                                    + " "
                                    + mult
                                    + ")"
                                    + (q.soldOut() ? " 売り切れ" : "");
                    offers.add(
                            new TradeOfferEntry(
                                    itemLabel(recipe.getResult()),
                                    pricing.formatMajor(q.amountMinor()) + " ふぐコイン",
                                    detail,
                                    q.soldOut(),
                                    false));
                }
            }
        }
        return new TargetVillagerInfo(
                name, professionLabel, level, fixedTrader, tier, tierName, List.copyOf(offers));
    }

    private static List<TraderCatalogEntry> readCatalogEntries(
            Player player, TraderCatalog catalog) {
        if (catalog == null) {
            return List.of();
        }
        Collection<TraderDefinition> defs = catalog.all();
        List<TraderCatalogEntry> out = new ArrayList<>(defs.size());
        String period = TraderRestockService.dayKey(Instant.now());
        int saleRepCap = catalog.progression().sellRepDailyCap();
        for (TraderDefinition def : defs) {
            int rep = catalog.reputation(player, def.id());
            int tier = catalog.tier(player, def.id());
            int next = catalog.progression().nextTierPoints(tier);
            int limit = catalog.purchaseLimit(tier);
            String tierName = catalog.progression().tierName(tier);
            String discount = catalog.progression().formatDiscount(tier);
            String deliveryStatus =
                    catalog.deliveryFor(player, def)
                            .map(
                                    offer ->
                                            offer.completed()
                                                    ? "納品済み"
                                                    : "未納品 ("
                                                            + formatDeliveryRequirements(offer.delivery().require())
                                                            + ")")
                            .orElse("納品なし");
            int saleRepToday = catalog.saleRepCount(player, def.id(), period);
            List<String> samples = new ArrayList<>();
            int sampleLimit = Math.min(3, def.items().size());
            for (int i = 0; i < sampleLimit; i++) {
                samples.add(def.items().get(i).material().name());
            }
            out.add(
                    new TraderCatalogEntry(
                            def.id(),
                            def.displayName(),
                            def.profession(),
                            def.items().size(),
                            def.priceMultiplier(),
                            def.buybackAll(),
                            def.buyback().size(),
                            tier,
                            tierName,
                            discount,
                            List.copyOf(samples),
                            rep,
                            next,
                            limit,
                            deliveryStatus,
                            saleRepToday,
                            saleRepCap));
        }
        return List.copyOf(out);
    }

    private static AbstractVillager lookAtVillager(Player player) {
        RayTraceResult hit =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection(),
                                RAYTRACE_RANGE,
                                e -> e instanceof AbstractVillager && e != player);
        if (hit == null) {
            return null;
        }
        Entity entity = hit.getHitEntity();
        return entity instanceof AbstractVillager villager ? villager : null;
    }

    private static String customNameOr(AbstractVillager villager, String fallback) {
        if (villager.customName() != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(villager.customName());
            if (!plain.isBlank()) {
                return plain;
            }
        }
        return fallback;
    }

    private static String formatDeliveryRequirements(List<TraderRequirement> reqs) {
        if (reqs == null || reqs.isEmpty()) {
            return "-";
        }
        List<String> parts = new ArrayList<>(reqs.size());
        for (TraderRequirement req : reqs) {
            parts.add(req.material().name() + " ×" + req.amount());
        }
        return String.join(", ", parts);
    }

    private static String itemLabel(ItemStack result) {
        if (result == null) {
            return "?";
        }
        String name = result.getType().name();
        return result.getAmount() > 1 ? name + " ×" + result.getAmount() : name;
    }

    private void runOnMain(String entryId, CompletableFuture<HubPanelView> future, Runnable task) {
        if (!plugin.isEnabled()) {
            future.complete(stoppedView(entryId));
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            try {
                task.run();
            } catch (RuntimeException ex) {
                future.complete(stoppedView(entryId));
            }
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(entryId));
        }
    }

    private static HubPanelView stoppedView(String entryId) {
        if (OP_ENTRY_ID.equals(entryId)) {
            return HubPanelView.message(
                    OP_ENTRY_ID,
                    "【OP専用】固有村人・トレーダー管理",
                    "召喚・在庫補充・設定再読込・なじみ度操作",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "村人管理",
                    "状態",
                    "停止中",
                    "プラグインが停止しているため操作できません");
        }
        return HubPanelView.message(
                ENTRY_ID,
                "村人・行商人価格",
                "村人取引見積＆ユニーク行商人",
                "停止中",
                HubPanelView.TONE_WARN,
                "村人価格",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "村人・行商人価格",
                "村人取引見積＆ユニーク行商人",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.villager.use",
                "村人価格情報を閲覧する権限がありません");
    }

    static HubPanelView opPermissionDeniedView() {
        return HubPanelView.message(
                OP_ENTRY_ID,
                "【OP専用】固有村人・トレーダー管理",
                "召喚・在庫補充・設定再読込・なじみ度操作",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.villager.admin",
                "固有トレーダー管理には OP / fugu.villager.admin が必要です");
    }

    static HubPanelView buildView(
            ViewMode mode,
            TargetVillagerInfo target,
            List<TraderCatalogEntry> catalog,
            String notice) {
        return buildView(mode, target, catalog, null, notice, HubPanelView.TONE_WARN);
    }

    static HubPanelView buildView(
            ViewMode mode,
            TargetVillagerInfo target,
            List<TraderCatalogEntry> catalog,
            QuotePreview quote,
            String notice,
            String noticeTone) {
        List<TraderCatalogEntry> traders = catalog == null ? List.of() : catalog;
        boolean showingTarget = mode == ViewMode.TARGET && target != null;
        boolean showingRep = mode == ViewMode.REP;

        List<HubPanelView.Metric> metrics = new ArrayList<>();
        if (showingTarget) {
            metrics.add(new HubPanelView.Metric("対象村人", target.name(), HubPanelView.TONE_OK));
            metrics.add(
                    new HubPanelView.Metric(
                            target.fixedTrader() ? "なじみ度" : "職業 / Lv",
                            target.fixedTrader()
                                    ? target.tierName()
                                    : target.professionLabel() + " Lv." + target.level(),
                            HubPanelView.TONE_INFO));
            metrics.add(
                    new HubPanelView.Metric(
                            "取引枠数", target.offers().size() + "件", HubPanelView.TONE_INFO));
            metrics.add(
                    new HubPanelView.Metric(
                            "行商人カタログ", traders.size() + "名", HubPanelView.TONE_INFO));
        } else {
            metrics.add(
                    new HubPanelView.Metric(
                            "視線先の村人",
                            target == null ? "未検出" : target.name(),
                            target == null ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK));
            metrics.add(
                    new HubPanelView.Metric(
                            "ユニーク行商人", traders.size() + "名", HubPanelView.TONE_INFO));
            if (showingRep) {
                long delivered = traders.stream().filter(t -> "納品済み".equals(t.deliveryStatus())).count();
                metrics.add(
                        new HubPanelView.Metric(
                                "本日納品", delivered + "/" + traders.size(), HubPanelView.TONE_OK));
            } else {
                int totalOffers = traders.stream().mapToInt(TraderCatalogEntry::itemCount).sum();
                metrics.add(
                        new HubPanelView.Metric(
                                "総取扱品目", totalOffers + "品", HubPanelView.TONE_INFO));
            }
        }

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (quote != null) {
            sections.add(
                    new HubPanelView.Section(
                            "アイテム価格見積",
                            List.of(
                                    new HubPanelView.Row(
                                            quote.itemId(),
                                            quote.priceText(),
                                            "ソース: " + quote.sourceText(),
                                            HubPanelView.TONE_OK))));
        }
        if (showingTarget) {
            List<HubPanelView.Row> offerRows = new ArrayList<>();
            if (target.offers().isEmpty()) {
                offerRows.add(
                        new HubPanelView.Row(
                                "対象取引なし",
                                "—",
                                "コイン購入または物々交換対象のレシピがありません",
                                HubPanelView.TONE_INFO));
            } else {
                int max = Math.min(HubPanelView.MAX_ROWS_PER_SECTION, target.offers().size());
                boolean truncated = target.offers().size() > HubPanelView.MAX_ROWS_PER_SECTION;
                int count = truncated ? HubPanelView.MAX_ROWS_PER_SECTION - 1 : max;
                for (int i = 0; i < count; i++) {
                    TradeOfferEntry offer = target.offers().get(i);
                    String tone =
                            offer.locked()
                                    ? HubPanelView.TONE_INFO
                                    : (offer.soldOut()
                                            ? HubPanelView.TONE_WARN
                                            : HubPanelView.TONE_OK);
                    offerRows.add(
                            new HubPanelView.Row(
                                    offer.itemName(), offer.priceText(), offer.detail(), tone));
                }
                if (truncated) {
                    int omitted = target.offers().size() - count;
                    offerRows.add(
                            new HubPanelView.Row(
                                    "他 " + omitted + " 件",
                                    "…",
                                    "村人を右クリックして全取引を確認できます",
                                    HubPanelView.TONE_INFO));
                }
            }
            sections.add(new HubPanelView.Section("視線先の取引価格 (" + target.name() + ")", offerRows));
            sections.add(new HubPanelView.Section("ユニーク行商人サマリー", buildCatalogRows(traders)));
        } else if (showingRep) {
            sections.add(new HubPanelView.Section("なじみ度・本日納品・購入上限", buildRepRows(traders)));
        } else {
            sections.add(
                    new HubPanelView.Section(
                            "ご案内",
                            List.of(
                                    new HubPanelView.Row(
                                            "村人価格の確認",
                                            target == null ? "視線未検出" : "表示切替可能",
                                            "村人に視線を合わせて再読込すると個別取引価格も確認できます",
                                            HubPanelView.TONE_INFO))));
            sections.add(new HubPanelView.Section("ユニーク行商人カタログ", buildCatalogRows(traders)));
        }

        String statusBadge =
                showingTarget
                        ? (target.fixedTrader() ? target.name() : "村人取引表示")
                        : (showingRep ? "なじみ度・納品状況" : "ユニーク行商人カタログ");
        String statusTone = showingTarget ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_VIEW_TARGET,
                                "視線先の村人",
                                HubPanelView.STYLE_PRIMARY,
                                true),
                        new HubPanelView.Action(
                                ACTION_VIEW_ALL,
                                "ユニーク行商人カタログ",
                                HubPanelView.STYLE_SECONDARY,
                                mode != ViewMode.ALL),
                        new HubPanelView.Action(
                                ACTION_VIEW_REP,
                                "なじみ度・納品",
                                HubPanelView.STYLE_SECONDARY,
                                mode != ViewMode.REP),
                        new HubPanelView.Action(
                                ACTION_QUOTE_ITEM,
                                "アイテム見積",
                                HubPanelView.STYLE_SECONDARY,
                                true));

        String safeNotice = notice == null ? "" : notice;
        String safeNoticeTone =
                safeNotice.isEmpty()
                        ? HubPanelView.TONE_INFO
                        : (noticeTone == null ? HubPanelView.TONE_WARN : noticeTone);
        HubPanelView.Input input =
                new HubPanelView.Input(
                        "アイテムID見積（例: DIAMOND）",
                        quote == null ? "" : quote.query(),
                        HubPanelView.Input.MODE_TEXT,
                        48);
        return new HubPanelView(
                ENTRY_ID,
                "村人価格・行商人カタログ",
                "視線先のライブ見積と固有トレーダー情報",
                statusBadge,
                statusTone,
                metrics,
                sections,
                actions,
                safeNotice,
                safeNoticeTone,
                false,
                input);
    }

    static HubPanelView buildOpView(
            boolean betterModelAvailable,
            Set<String> modelKeys,
            List<TraderDefinition> traders,
            String selectedId,
            PendingOpConfirm pending,
            String repInput) {
        List<TraderDefinition> list = traders == null ? List.of() : traders;
        Set<String> keys = modelKeys == null ? Set.of() : modelKeys;
        TraderDefinition selected =
                selectedId == null
                        ? null
                        : list.stream().filter(t -> t.id().equals(selectedId)).findFirst().orElse(null);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "BetterModel",
                                betterModelAvailable ? "有効 (" + keys.size() + "鍵)" : "未導入",
                                betterModelAvailable ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "登録トレーダー",
                                list.size() + "人",
                                list.isEmpty() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "選択中",
                                selected == null ? "未選択" : selected.displayName(),
                                selected == null ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> traderRows = new ArrayList<>();
        if (list.isEmpty()) {
            traderRows.add(
                    new HubPanelView.Row(
                            "トレーダーなし", "0人", "traders.yml を確認してください", HubPanelView.TONE_WARN));
        } else {
            int limit = Math.min(list.size(), MAX_SELECTABLE_TRADERS);
            for (int i = 0; i < limit; i++) {
                TraderDefinition def = list.get(i);
                boolean isSelected = selected != null && def.id().equals(selected.id());
                String subtext =
                        "ID: " + def.id()
                                + " / モデル: " + (def.model().isBlank() ? "バニラ" : def.model())
                                + " / " + def.items().size() + "品";
                traderRows.add(
                        new HubPanelView.Row(
                                (isSelected ? "▶ " : "") + def.displayName(),
                                isSelected ? "選択中" : "クリックで選択",
                                subtext,
                                isSelected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                "select_tr_" + i));
            }
        }

        List<HubPanelView.Row> envRows =
                List.of(
                        new HubPanelView.Row(
                                "BetterModel 状態",
                                betterModelAvailable ? "接続済み" : "未接続（バニラ見た目）",
                                keys.isEmpty() ? "モデル鍵なし" : "鍵: " + String.join(", ", keys),
                                betterModelAvailable ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Row(
                                "なじみ度直接調整",
                                selected == null ? "トレーダー未選択" : selected.id(),
                                "入力欄に『プレイヤー名 増減値』を入れて『なじみ度増減』を押してください",
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (pending != null) {
            String confirmActionId =
                    switch (pending.action()) {
                        case SPAWN -> ACTION_CONFIRM_SPAWN;
                        case RESTOCK -> ACTION_CONFIRM_RESTOCK;
                        case RELOAD -> ACTION_CONFIRM_RELOAD;
                        case REMOVE -> ACTION_CONFIRM_REMOVE;
                    };
            String confirmLabel =
                    switch (pending.action()) {
                        case SPAWN -> "確定: 現在地へ召喚";
                        case RESTOCK -> "確定: 全在庫補充";
                        case RELOAD -> "確定: 設定再読込";
                        case REMOVE -> "確定: 視線先削除";
                    };
            actions.add(
                    new HubPanelView.Action(
                            confirmActionId, confirmLabel, HubPanelView.STYLE_DANGER, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CANCEL_OP, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_SPAWN,
                            "選択トレーダー召喚",
                            HubPanelView.STYLE_PRIMARY,
                            selected != null));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_RESTOCK, "全在庫補充", HubPanelView.STYLE_SECONDARY, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_RELOAD, "設定再読込", HubPanelView.STYLE_SECONDARY, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_REMOVE, "視線先削除", HubPanelView.STYLE_DANGER, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REP_ADD,
                            "なじみ度増減",
                            HubPanelView.STYLE_PRIMARY,
                            selected != null));
        }

        return new HubPanelView(
                OP_ENTRY_ID,
                "【OP専用】固有村人・トレーダー管理",
                "召喚・在庫補充・設定再読込・なじみ度操作",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(
                        new HubPanelView.Section("登録トレーダー一覧（クリック選択）", traderRows),
                        new HubPanelView.Section("環境・操作ガイド", envRows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "プレイヤー名 増減値（例: Steve 10）",
                        repInput == null ? "" : repInput,
                        HubPanelView.Input.MODE_TEXT,
                        48));
    }

    private static List<HubPanelView.Row> buildCatalogRows(List<TraderCatalogEntry> traders) {
        if (traders.isEmpty()) {
            return List.of(
                    new HubPanelView.Row(
                            "トレーダーなし", "0名", "固有トレーダーが読み込まれていません", HubPanelView.TONE_INFO));
        }
        List<HubPanelView.Row> rows = new ArrayList<>();
        int limit = Math.min(HubPanelView.MAX_ROWS_PER_SECTION, traders.size());
        for (int i = 0; i < limit; i++) {
            TraderCatalogEntry t = traders.get(i);
            String buybackText = t.buybackAll() ? "全品買取" : "買取 " + t.buybackCount() + "種";
            String samples = t.sampleItems().isEmpty() ? "" : " / 例: " + String.join(", ", t.sampleItems());
            String subtext =
                    "倍率 ×"
                            + String.format(Locale.ROOT, "%.2f", t.multiplier())
                            + " / "
                            + buybackText
                            + " / "
                            + t.tierName()
                            + " (割引 "
                            + t.discountText()
                            + ")"
                            + samples;
            rows.add(
                    new HubPanelView.Row(
                            t.displayName(), t.itemCount() + "品", subtext, HubPanelView.TONE_INFO));
        }
        return List.copyOf(rows);
    }

    private static List<HubPanelView.Row> buildRepRows(List<TraderCatalogEntry> traders) {
        if (traders.isEmpty()) {
            return List.of(
                    new HubPanelView.Row(
                            "トレーダーなし", "0名", "固有トレーダーが読み込まれていません", HubPanelView.TONE_INFO));
        }
        List<HubPanelView.Row> rows = new ArrayList<>();
        int limit = Math.min(HubPanelView.MAX_ROWS_PER_SECTION, traders.size());
        for (int i = 0; i < limit; i++) {
            TraderCatalogEntry t = traders.get(i);
            String nextText = t.nextTierPoints() > 0 ? t.reputation() + "/" + t.nextTierPoints() + " pt" : t.reputation() + " pt (MAX)";
            String valueText = t.tierName() + " (" + nextText + ")";
            String subtext =
                    "割引 " + t.discountText()
                            + " / 本日購入上限 " + t.purchaseLimit() + "回"
                            + " / " + t.deliveryStatus()
                            + " / 売却評価 " + t.saleRepToday() + "/" + t.saleRepCap();
            String tone = "納品済み".equals(t.deliveryStatus()) ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
            rows.add(new HubPanelView.Row(t.displayName(), valueText, subtext, tone));
        }
        return List.copyOf(rows);
    }
}
