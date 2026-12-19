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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Companion {@code /menu} panel provider for Fugu TV (Wave 2B general sale).
 * Shows the player's TV count, blocks-trader unlock state and the 3 furniture
 * prices, and drives the two-step purchase (quote, then confirm) through
 * {@link TvTraderPurchaseBridge} with surface id {@code tv-menu}.
 *
 * <p>Every collaborator fails closed: the sale is exposed only when the
 * operational gate positively reports {@code true}, the verify-compiled
 * supplier positively reports {@code false} (general JAR), the config enables
 * {@code PURCHASE} with the canonical currency, and the (asynchronous)
 * blocks-unlock check returns
 * {@code true}. Action ids use the hub wire token form
 * {@code [a-z0-9_]{1,32}} ({@code quote_<token>} / {@code confirm_<token>} /
 * {@code tv_cancel}).
 */
public final class TvHubPanelProvider implements HubPanelProvider {

    public static final String ENTRY_ID = "fugu_tv";

    private static final String STABLE_KEY_PREFIX = TvEquipmentProvider.STABLE_KEY_PREFIX;
    private static final String SURFACE_ID = "tv-menu";
    private static final String ACTION_QUOTE_PREFIX = "quote_";
    private static final String ACTION_CONFIRM_PREFIX = "confirm_";
    private static final String ACTION_CANCEL = "tv_cancel";

    private final Supplier<TvPluginConfig> configSupplier;
    private final BooleanSupplier verifyCompiledSupplier;
    private final BooleanSupplier operationalGateSupplier;
    private final TvTraderPurchaseBridge purchaseBridge;
    private final Function<UUID, CompletableFuture<Boolean>> blocksUnlockedAsync;
    private final ToIntFunction<UUID> activeTvCount;
    private final ConcurrentHashMap<UUID, AtomicLong> quoteSequences = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Pending> pendingByPlayer = new ConcurrentHashMap<>();

    /** One live quote per player; identity equality is used for value-matched removes. */
    private static final class Pending {
        final String quoteToken;
        final String skuId;
        final String stableKey;
        final TvFurnitureSpec spec;
        final String stableOrderId;
        final long seq;
        final AtomicBoolean confirmInFlight = new AtomicBoolean(false);

        Pending(String quoteToken, String skuId, String stableKey, TvFurnitureSpec spec,
                String stableOrderId, long seq) {
            this.quoteToken = quoteToken;
            this.skuId = skuId;
            this.stableKey = stableKey;
            this.spec = spec;
            this.stableOrderId = stableOrderId;
            this.seq = seq;
        }
    }

    private record State(String entryId, UUID playerId, TvPluginConfig config, boolean purchaseEnabled,
                         boolean unlocked, int count) {}

    public TvHubPanelProvider(
            Supplier<TvPluginConfig> configSupplier,
            BooleanSupplier verifyCompiledSupplier,
            BooleanSupplier operationalGateSupplier,
            TvTraderPurchaseBridge purchaseBridge,
            Function<UUID, CompletableFuture<Boolean>> blocksUnlockedAsync,
            ToIntFunction<UUID> activeTvCount) {
        this.configSupplier = configSupplier;
        this.verifyCompiledSupplier = verifyCompiledSupplier;
        this.operationalGateSupplier = operationalGateSupplier;
        this.purchaseBridge = purchaseBridge;
        this.blocksUnlockedAsync = blocksUnlockedAsync;
        this.activeTvCount = activeTvCount;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return Set.of(ENTRY_ID);
    }

    /**
     * Drops the player's pending quote (called on quit/disconnect). The quote
     * sequence is intentionally kept (monotonic per player, like the bridge's
     * view epoch) so a post-relogin quote can never reuse a pre-quit token.
     */
    public void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        pendingByPlayer.remove(playerId);
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        return stateOfAsync(request).thenApply(state -> {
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
            return baseView(state, true, notice, noticeTone, List.of(), false);
        });
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        String actionId = request == null ? "" : request.actionId();
        if (actionId.startsWith(ACTION_QUOTE_PREFIX)) {
            String token = actionId.substring(ACTION_QUOTE_PREFIX.length());
            return stateOfAsync(request).thenCompose(state -> quote(state, token));
        }
        if (actionId.startsWith(ACTION_CONFIRM_PREFIX)) {
            String token = actionId.substring(ACTION_CONFIRM_PREFIX.length());
            return stateOfAsync(request).thenCompose(state -> confirm(state, token));
        }
        if (ACTION_CANCEL.equals(actionId)) {
            return stateOfAsync(request).thenApply(state -> {
                if (state.playerId() != null) {
                    pendingByPlayer.remove(state.playerId());
                }
                return baseView(state, true, "キャンセルしました", HubPanelView.TONE_INFO, List.of(), false);
            });
        }
        return inspect(request);
    }

    private CompletableFuture<HubPanelView> quote(State state, String token) {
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
        long seq = quoteSequences.computeIfAbsent(state.playerId(), id -> new AtomicLong()).incrementAndGet();
        String safeToken = stableKeyToken(spec);
        String quoteToken = "hub:" + safeToken + ":" + seq;
        // Fixed once per pending quote: retries/resends reuse the same stable order id,
        // and the random UUID keeps it unique across restarts.
        String stableOrderId = "hub-" + UUID.randomUUID();
        Pending pending = new Pending(quoteToken, spec.skuId(), STABLE_KEY_PREFIX + safeToken, spec,
                stableOrderId, seq);
        long priceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        CompletableFuture<PurchaseReply> future;
        try {
            future = purchaseBridge.requestQuote(state.playerId(), quoteToken, spec.skuId(), 1,
                    TvFurnitureSpec.CURRENCY_ID, TvFurnitureSpec.DEFAULT_CURRENCY_SCALE, priceMinor,
                    SURFACE_ID);
        } catch (RuntimeException e) {
            pendingByPlayer.remove(state.playerId(), pending);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        if (future == null) {
            pendingByPlayer.remove(state.playerId(), pending);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        return future.thenApply(reply -> {
            if (reply == null || !reply.accepted()) {
                pendingByPlayer.remove(state.playerId(), pending);
                return rejectedView(state, reply);
            }
            // Install only when no newer quote has already won the slot for this player.
            Pending installed = pendingByPlayer.compute(state.playerId(), (id, existing) ->
                    existing == null || existing.seq <= seq ? pending : existing);
            if (installed != pending) {
                return rejectedView(state, null);
            }
            return quotePromptView(state, safeToken,
                    "見積を取得しました（60 秒以内に確定してください）", HubPanelView.TONE_OK);
        }).exceptionally(error -> {
            pendingByPlayer.remove(state.playerId(), pending);
            return rejectedView(state, null);
        });
    }

    private CompletableFuture<HubPanelView> confirm(State state, String token) {
        Pending pending = state.playerId() == null ? null : pendingByPlayer.get(state.playerId());
        if (pending == null || purchaseBridge == null || token == null
                || !stableKeyToken(pending.spec).equals(token)) {
            return CompletableFuture.completedFuture(baseView(state, true,
                    "見積が見つかりません。もう一度見積を取得してください", HubPanelView.TONE_WARN,
                    List.of(), false));
        }
        if (!pending.confirmInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(quotePromptView(state, token,
                    "処理中です。しばらくお待ちください", HubPanelView.TONE_INFO));
        }
        TvFurnitureSpec spec = pending.spec;
        long priceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        CompletableFuture<PurchaseReply> future;
        try {
            future = purchaseBridge.submitOrder(state.playerId(), pending.quoteToken,
                    pending.stableOrderId, spec.skuId(), 1, TvFurnitureSpec.CURRENCY_ID,
                    TvFurnitureSpec.DEFAULT_CURRENCY_SCALE, priceMinor, SURFACE_ID);
        } catch (RuntimeException e) {
            pending.confirmInFlight.set(false);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        if (future == null) {
            pending.confirmInFlight.set(false);
            return CompletableFuture.completedFuture(rejectedView(state, null));
        }
        return future.thenApply(reply -> {
            if (reply != null && reply.accepted()) {
                pendingByPlayer.remove(state.playerId(), pending);
                return baseView(state, true, "購入が完了しました。郵便受けから受け取ってください",
                        HubPanelView.TONE_OK, List.of(), true);
            }
            // Keep the pending quote so the player can retry with the same stable order id.
            pending.confirmInFlight.set(false);
            return rejectedView(state, reply);
        }).exceptionally(error -> {
            pending.confirmInFlight.set(false);
            return rejectedView(state, null);
        });
    }

    private HubPanelView rejectedView(State state, PurchaseReply reply) {
        return baseView(state, true, japaneseReason(reply), HubPanelView.TONE_WARN, List.of(), false);
    }

    private HubPanelView quotePromptView(State state, String token, String notice, String noticeTone) {
        return baseView(state, false, notice, noticeTone,
                List.of(new HubPanelView.Action(ACTION_CONFIRM_PREFIX + token, "購入を確定",
                                HubPanelView.STYLE_PRIMARY),
                        new HubPanelView.Action(ACTION_CANCEL, "キャンセル",
                                HubPanelView.STYLE_SECONDARY)),
                false);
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
        if (haystack.contains("PURCHASES_DISABLED") || haystack.contains("PURCHASE_DISABLED")) {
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

    /**
     * Builds the panel state without blocking the caller thread on the unlock
     * check: config/gate/verify/count are read synchronously (all fail-closed on
     * any anomaly), while the unlock result arrives asynchronously and is
     * normalized to {@code false} on null/exceptional completion.
     */
    private CompletableFuture<State> stateOfAsync(HubPanelRequest request) {
        String entryId = request == null || request.entryId() == null || request.entryId().isBlank()
                ? ENTRY_ID : request.entryId();
        UUID playerId = request == null ? null : request.playerId();
        TvPluginConfig config = safeConfig();
        boolean purchaseEnabled = operationalGateConfirmed() && verifyCompiledConfirmedFalse()
                && config != null
                && TvFurnitureSpec.CURRENCY_ID.equals(config.currencyId())
                && config.currencyScale() == TvFurnitureSpec.DEFAULT_CURRENCY_SCALE
                && config.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, false);
        int count = safeCount(playerId);
        return unlockedFutureOf(playerId).handle((unlocked, error) -> new State(
                entryId, playerId, config, purchaseEnabled,
                error == null && Boolean.TRUE.equals(unlocked), count));
    }

    private CompletableFuture<Boolean> unlockedFutureOf(UUID playerId) {
        if (playerId == null || blocksUnlockedAsync == null) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> future;
        try {
            future = blocksUnlockedAsync.apply(playerId);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(false);
        }
        return future == null ? CompletableFuture.completedFuture(false) : future;
    }

    private TvPluginConfig safeConfig() {
        try {
            return configSupplier == null ? null : configSupplier.get();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean operationalGateConfirmed() {
        if (operationalGateSupplier == null) {
            return false;
        }
        try {
            return operationalGateSupplier.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** True only when the supplier exists, does not throw, and reports {@code false} (general JAR). */
    private boolean verifyCompiledConfirmedFalse() {
        if (verifyCompiledSupplier == null) {
            return false;
        }
        try {
            return !verifyCompiledSupplier.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private int safeCount(UUID playerId) {
        try {
            return playerId != null && activeTvCount != null
                    ? Math.max(0, activeTvCount.applyAsInt(playerId)) : 0;
        } catch (RuntimeException e) {
            return 0;
        }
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
