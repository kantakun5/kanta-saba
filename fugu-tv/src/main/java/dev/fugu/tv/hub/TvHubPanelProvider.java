package dev.fugu.tv.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.furniture.TvItems;
import dev.fugu.tv.purchase.TvEquipmentProvider;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge.PurchaseReply;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Companion {@code /menu} panel provider for Fugu TV (Wave 2B general sale).
 * Shows the player's TV count, blocks-trader unlock state and the 3 furniture
 * prices, and drives the two-step purchase (quote, then confirm) through
 * {@link TvTraderPurchaseBridge} with surface id {@code tv-menu}. Every
 * missing collaborator fails closed: no quote is offered and no purchase can
 * be submitted.
 */
public final class TvHubPanelProvider implements HubPanelProvider {

    public static final String ENTRY_ID = "fugu_tv";

    private static final String STABLE_KEY_PREFIX = TvEquipmentProvider.STABLE_KEY_PREFIX;
    private static final String SURFACE_ID = "tv-menu";
    private static final String ACTION_QUOTE_PREFIX = "tv:quote:";
    private static final String ACTION_CONFIRM_PREFIX = "tv:confirm:";
    private static final String ACTION_CANCEL = "tv:cancel";

    private final Supplier<TvPluginConfig> configSupplier;
    private final BooleanSupplier verifyCompiledSupplier;
    private final TvTraderPurchaseBridge purchaseBridge;
    private final Predicate<UUID> blocksUnlocked;
    private final ToIntFunction<UUID> activeTvCount;
    private final ConcurrentHashMap<UUID, AtomicLong> quoteSequences = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Pending> pendingByPlayer = new ConcurrentHashMap<>();

    private record Pending(String quoteToken, String skuId, String stableKey,
                           TvFurnitureSpec spec, String stableOrderId) {}

    private record State(String entryId, UUID playerId, TvPluginConfig config, boolean purchaseEnabled,
                         boolean unlocked, int count) {}

    public TvHubPanelProvider(
            Supplier<TvPluginConfig> configSupplier,
            BooleanSupplier verifyCompiledSupplier,
            TvTraderPurchaseBridge purchaseBridge,
            Predicate<UUID> blocksUnlocked,
            ToIntFunction<UUID> activeTvCount) {
        this.configSupplier = configSupplier;
        this.verifyCompiledSupplier = verifyCompiledSupplier;
        this.purchaseBridge = purchaseBridge;
        this.blocksUnlocked = blocksUnlocked;
        this.activeTvCount = activeTvCount;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return Set.of(ENTRY_ID);
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        State state = stateOf(request);
        String notice;
        String noticeTone;
        if (!state.purchaseEnabled()) {
            notice = "一般販売は現在無効です";
            noticeTone = HubPanelView.TONE_WARN;
        } else if (!state.unlocked()) {
            notice = "建築士トビを解放すると購入できます";
            noticeTone = HubPanelView.TONE_WARN;
        } else {
            notice = "";
            noticeTone = HubPanelView.TONE_INFO;
        }
        return CompletableFuture.completedFuture(baseView(state, true, notice, noticeTone, List.of(), false));
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        String actionId = request == null ? "" : request.actionId();
        if (actionId.startsWith(ACTION_QUOTE_PREFIX)) {
            return quote(request, actionId.substring(ACTION_QUOTE_PREFIX.length()));
        }
        if (actionId.startsWith(ACTION_CONFIRM_PREFIX)) {
            return confirm(request, actionId.substring(ACTION_CONFIRM_PREFIX.length()));
        }
        if (ACTION_CANCEL.equals(actionId)) {
            State state = stateOf(request);
            if (state.playerId() != null) {
                pendingByPlayer.remove(state.playerId());
            }
            return CompletableFuture.completedFuture(baseView(state, true, "キャンセルしました",
                    HubPanelView.TONE_INFO, List.of(), false));
        }
        return inspect(request);
    }

    private CompletableFuture<HubPanelView> quote(HubPanelRequest request, String token) {
        State state = stateOf(request);
        if (!state.purchaseEnabled() || !state.unlocked() || purchaseBridge == null
                || state.playerId() == null) {
            return CompletableFuture.completedFuture(
                    baseView(state, true, "購入できません", HubPanelView.TONE_WARN, List.of(), false));
        }
        Optional<TvFurnitureSpec> resolved = resolveToken(token);
        if (resolved.isEmpty()) {
            return CompletableFuture.completedFuture(
                    baseView(state, true, "購入できません", HubPanelView.TONE_WARN, List.of(), false));
        }
        TvFurnitureSpec spec = resolved.get();
        long seq = quoteSequences.computeIfAbsent(state.playerId(), id -> new AtomicLong())
                .incrementAndGet();
        String safeToken = stableKeyToken(spec);
        String quoteToken = "hub:" + safeToken + ":" + seq;
        String stableOrderId = "hub-" + safeToken + "-" + seq;
        long priceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        CompletableFuture<PurchaseReply> future;
        try {
            future = purchaseBridge.requestQuote(state.playerId(), quoteToken, spec.skuId(), 1,
                    TvFurnitureSpec.CURRENCY_ID, TvFurnitureSpec.DEFAULT_CURRENCY_SCALE, priceMinor,
                    SURFACE_ID);
        } catch (RuntimeException e) {
            pendingByPlayer.remove(state.playerId());
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        if (future == null) {
            pendingByPlayer.remove(state.playerId());
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        return future.thenApply(reply -> {
            if (reply == null || !reply.accepted()) {
                pendingByPlayer.remove(state.playerId());
                return rejectedView(state, reply);
            }
            pendingByPlayer.put(state.playerId(), new Pending(quoteToken, spec.skuId(),
                    STABLE_KEY_PREFIX + safeToken, spec, stableOrderId));
            return baseView(state, false, "見積を取得しました（60 秒以内に確定してください）",
                    HubPanelView.TONE_OK,
                    List.of(new HubPanelView.Action(ACTION_CONFIRM_PREFIX + safeToken, "購入を確定",
                                    HubPanelView.STYLE_PRIMARY),
                            new HubPanelView.Action(ACTION_CANCEL, "キャンセル",
                                    HubPanelView.STYLE_SECONDARY)),
                    false);
        }).exceptionally(error -> {
            pendingByPlayer.remove(state.playerId());
            return rejectedView(state, null);
        });
    }

    private CompletableFuture<HubPanelView> confirm(HubPanelRequest request, String token) {
        State state = stateOf(request);
        Pending pending = state.playerId() == null ? null : pendingByPlayer.get(state.playerId());
        if (pending == null || purchaseBridge == null || token == null
                || !stableKeyToken(pending.spec()).equals(token)) {
            return CompletableFuture.completedFuture(baseView(state, true,
                    "見積が見つかりません。もう一度見積を取得してください", HubPanelView.TONE_WARN,
                    List.of(), false));
        }
        TvFurnitureSpec spec = pending.spec();
        long priceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        CompletableFuture<PurchaseReply> future;
        try {
            future = purchaseBridge.submitOrder(state.playerId(), pending.quoteToken(),
                    pending.stableOrderId(), spec.skuId(), 1, TvFurnitureSpec.CURRENCY_ID,
                    TvFurnitureSpec.DEFAULT_CURRENCY_SCALE, priceMinor, SURFACE_ID);
        } catch (RuntimeException e) {
            pendingByPlayer.remove(state.playerId(), pending);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        if (future == null) {
            pendingByPlayer.remove(state.playerId(), pending);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        return future.thenApply(reply -> {
            pendingByPlayer.remove(state.playerId(), pending);
            if (reply == null || !reply.accepted()) {
                return rejectedView(state, reply);
            }
            return baseView(state, true, "購入が完了しました。郵便受けから受け取ってください",
                    HubPanelView.TONE_OK, List.of(), true);
        }).exceptionally(error -> {
            pendingByPlayer.remove(state.playerId(), pending);
            return rejectedView(state, null);
        });
    }

    private HubPanelView rejectedView(State state, PurchaseReply reply) {
        return baseView(state, true, japaneseReason(reply), HubPanelView.TONE_WARN, List.of(), false);
    }

    private static String japaneseReason(PurchaseReply reply) {
        if (reply == null) {
            return "購入できませんでした";
        }
        String haystack = ((reply.detailOrEmpty() == null ? "" : reply.detailOrEmpty()) + " "
                + (reply.outcomeCodeOrNull() == null ? "" : reply.outcomeCodeOrNull()) + " "
                + (reply.rejectionCodeOrNull() == null ? "" : reply.rejectionCodeOrNull().name()))
                .toUpperCase(Locale.ROOT);
        if (haystack.contains("INSUFFICIENT_FUNDS")) {
            return "残高が不足しています";
        }
        if (haystack.contains("TRADER_LOCKED")) {
            return "建築士トビが未解放です";
        }
        if (haystack.contains("PURCHASES_DISABLED")) {
            return "一般販売は現在無効です";
        }
        if (haystack.contains("QUOTE_REQUIRED_OR_EXPIRED")) {
            return "見積の有効期限が切れました";
        }
        return "購入できませんでした";
    }

    private Optional<TvFurnitureSpec> resolveToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        Optional<TvFurnitureSpec> resolved;
        try {
            resolved = TvEquipmentProvider.specForStableKey(STABLE_KEY_PREFIX + token);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (resolved == null || resolved.isEmpty() || !stableKeyToken(resolved.get()).equals(token)) {
            return Optional.empty();
        }
        return resolved;
    }

    private static String stableKeyToken(TvFurnitureSpec spec) {
        String stableKey;
        try {
            stableKey = TvEquipmentProvider.stableKeyFor(spec);
        } catch (RuntimeException e) {
            stableKey = null;
        }
        if (stableKey == null || stableKey.isBlank()) {
            return "";
        }
        if (stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return stableKey.substring(STABLE_KEY_PREFIX.length());
        }
        int separator = stableKey.lastIndexOf(':');
        return separator >= 0 && separator + 1 < stableKey.length()
                ? stableKey.substring(separator + 1) : stableKey;
    }

    private State stateOf(HubPanelRequest request) {
        String entryId = request == null || request.entryId() == null || request.entryId().isBlank()
                ? ENTRY_ID : request.entryId();
        UUID playerId = request == null ? null : request.playerId();
        TvPluginConfig config = null;
        try {
            config = configSupplier == null ? null : configSupplier.get();
        } catch (RuntimeException e) {
            config = null;
        }
        boolean verifyCompiled = false;
        try {
            verifyCompiled = verifyCompiledSupplier != null && verifyCompiledSupplier.getAsBoolean();
        } catch (RuntimeException e) {
            verifyCompiled = false;
        }
        boolean purchaseEnabled = config != null
                && config.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, verifyCompiled);
        boolean unlocked = false;
        try {
            unlocked = playerId != null && blocksUnlocked != null && blocksUnlocked.test(playerId);
        } catch (RuntimeException e) {
            unlocked = false;
        }
        int count = 0;
        try {
            count = playerId != null && activeTvCount != null
                    ? Math.max(0, activeTvCount.applyAsInt(playerId)) : 0;
        } catch (RuntimeException e) {
            count = 0;
        }
        return new State(entryId, playerId, config, purchaseEnabled, unlocked, count);
    }

    private HubPanelView baseView(State state, boolean rowsClickable, String notice, String noticeTone,
            List<HubPanelView.Action> actions, boolean refreshDashboard) {
        boolean open = state.purchaseEnabled() && state.unlocked();
        int maxTvs = state.config() != null ? state.config().playerMaxTvs() : 3;
        List<HubPanelView.Metric> metrics = List.of(
                new HubPanelView.Metric("設置台数", state.count() + "/" + maxTvs, HubPanelView.TONE_INFO),
                new HubPanelView.Metric("トビ解放", state.unlocked() ? "解放済み" : "未解放",
                        state.unlocked() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                new HubPanelView.Metric("一般販売", state.purchaseEnabled() ? "有効" : "無効",
                        state.purchaseEnabled() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        List<HubPanelView.Row> rows = new ArrayList<>(TvFurnitureSpec.values().length);
        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            String actionId = rowsClickable && open ? ACTION_QUOTE_PREFIX + stableKeyToken(spec) : "";
            rows.add(new HubPanelView.Row(
                    TvItems.displayNameFor(spec),
                    String.format(Locale.ROOT, "%,d C", spec.priceMajorCoins()),
                    subtextFor(spec),
                    HubPanelView.TONE_INFO,
                    actionId));
        }
        return new HubPanelView(
                state.entryId(),
                "Fugu TV",
                "3 サイズのテレビ家具",
                open ? "OPEN" : "CLOSED",
                open ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("テレビ家具", rows)),
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                null);
    }

    private static String subtextFor(TvFurnitureSpec spec) {
        return switch (spec) {
            case SMALL_1X1 -> "1×1 卓上";
            case WIDE_3X2 -> "3×2 スタンド・壁掛け";
            case THEATER_4X3 -> "4×3 壁掛け";
        };
    }
}
