package dev.fugu.fishing;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-238 Wave C2b equipment provider for {@code FuguFishing} (trader {@code blocks} / 建築士トビ).
 *
 * <p>Exactly two SKUs are equipment: the glass aquarium kit ({@code AQUARIUM}, 5,000 C) and the
 * gyotaku frame ({@code GYOTAKU}, 1,500 C). The canonical price source is {@link
 * DisplayKitKind#priceCoins()} multiplied by 100 exactly once into minor units. Baits and caught
 * fish are never equipment and stay on their legacy paths.
 *
 * <p>The static service-resolution helpers are the single fail-closed entry point used by the
 * dedicated fishing UIs to reach {@link TraderEquipmentService} through the Bukkit {@code
 * ServicesManager} only (no direct dependency on {@code fugu-villager-bridge}).
 */
public final class FishingEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-fishing";
    public static final String TRADER_ID = "blocks";
    public static final String SURFACE_ID = "fishing";
    public static final String STABLE_KEY_PREFIX = "EQ:fugu-fishing:";
    public static final NamespacedKey KEY_TRADER_EQUIPMENT =
            Objects.requireNonNull(NamespacedKey.fromString("fugu:trader_equipment"));

    public FishingEquipmentProvider() {}

    public static String stableKeyFor(DisplayKitKind kind) {
        Objects.requireNonNull(kind, "kind");
        return STABLE_KEY_PREFIX + kind.id();
    }

    public static String stableKeyForItemId(String itemId) {
        return kindFromItemId(itemId).map(FishingEquipmentProvider::stableKeyFor).orElse("");
    }

    public static Optional<DisplayKitKind> kindFromItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        String norm = itemId.trim().toLowerCase(Locale.ROOT);
        String lowerPrefix = STABLE_KEY_PREFIX.toLowerCase(Locale.ROOT);
        if (norm.startsWith(lowerPrefix)) {
            norm = norm.substring(lowerPrefix.length());
        }
        return DisplayKitKind.fromId(norm);
    }

    public static Optional<DisplayKitKind> kindFromStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return Optional.empty();
        }
        return DisplayKitKind.fromId(stableKey.substring(STABLE_KEY_PREFIX.length()));
    }

    /** True when {@code itemId} (or a stable key) denotes one of the two equipment kits. */
    public static boolean isEquipmentItemId(String itemId) {
        return kindFromItemId(itemId).isPresent();
    }

    public static boolean isEquipmentStableKey(String stableKey) {
        return kindFromStableKey(stableKey).isPresent();
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String traderId() {
        return TRADER_ID;
    }

    @Override
    public List<EquipmentOffer> catalogOffers() {
        List<EquipmentOffer> offers = new ArrayList<>(DisplayKitKind.values().length);
        for (DisplayKitKind kind : DisplayKitKind.values()) {
            long priceMinor;
            try {
                priceMinor = Math.multiplyExact(kind.priceCoins(), 100L);
            } catch (ArithmeticException ex) {
                continue;
            }
            if (priceMinor < 1L || priceMinor > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
                continue;
            }
            offers.add(
                    new EquipmentOffer(
                            stableKeyFor(kind),
                            TRADER_ID,
                            PROVIDER_ID,
                            priceMinor,
                            1,
                            1,
                            "minecraft:" + kind.material().name().toLowerCase(Locale.ROOT),
                            null,
                            false));
        }
        return List.copyOf(offers);
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        Objects.requireNonNull(request, "request");
        if (!PROVIDER_ID.equals(request.providerId())
                || kindFromStableKey(request.stableKey()).isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown fishing equipment sku");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "fishing equipment requires empty optionArg");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        Objects.requireNonNull(request, "request");
        DisplayKitKind kind =
                kindFromStableKey(request.stableKey())
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "unknown fishing equipment stableKey: " + request.stableKey()));
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("fishing equipment requires empty optionArg");
        }
        ItemStack stack = FishItems.createDisplayKitItem(kind, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            throw new IllegalStateException("display kit item has no meta");
        }
        meta.getPersistentDataContainer()
                .set(KEY_TRADER_EQUIPMENT, PersistentDataType.STRING, stableKeyFor(kind));
        stack.setItemMeta(meta);
        return stack.serializeAsBytes();
    }

    // -------------------------------------------------------------------------------------------------
    // Fail-closed common-purchase helpers (design §3.2/§4.2): ServicesManager only, never a
    // direct module dependency on fugu-villager-bridge, and never a legacy direct charge.
    // -------------------------------------------------------------------------------------------------

    public static TraderEquipmentService loadEquipmentService() {
        return loadService(TraderEquipmentService.class);
    }

    public static Optional<ControlContext> loadControlContext() {
        ControlPlaneService control = loadService(ControlPlaneService.class);
        if (control == null) {
            return Optional.empty();
        }
        try {
            ControlPlaneService.StatusResult status = control.status();
            if (status == null || status.errorCode() == null || !status.errorCode().isOk()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    public static OptionalLong loadConnectionEpoch(UUID playerId) {
        if (playerId == null) {
            return OptionalLong.empty();
        }
        OperationAuthorizationService auth = loadService(OperationAuthorizationService.class);
        if (auth == null) {
            return OptionalLong.empty();
        }
        try {
            OptionalLong epoch = auth.currentConnectionEpoch(playerId);
            return epoch == null ? OptionalLong.empty() : epoch;
        } catch (RuntimeException | LinkageError ex) {
            return OptionalLong.empty();
        }
    }

    private static <T> T loadService(Class<T> serviceClass) {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(serviceClass);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static TraderEquipmentService.EquipmentQuoteResult rejectedQuote(
            EquipmentRejectReason reason, long viewEpoch) {
        return TraderEquipmentService.EquipmentQuoteResult.rejected(reason, 0L, 0L, 0L, viewEpoch);
    }

    private static TraderEquipmentService.EquipmentPurchaseResult rejectedPurchase(
            EquipmentRejectReason reason) {
        return TraderEquipmentService.EquipmentPurchaseResult.rejected(reason, reason.name());
    }

    /** Phase A quote through the common facade; fail-closed when any required service is absent. */
    public static CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> createQuoteAsync(
            UUID playerId, String stableKey, long viewEpoch) {
        // B-257: no quote is issued from a raid/protected (or unresolvable) world.
        if (!FishingBoundaryGuard.isAllowed(FishingBoundaryGuard.evaluateById(playerId))) {
            return CompletableFuture.completedFuture(
                    rejectedQuote(EquipmentRejectReason.PURCHASES_DISABLED, viewEpoch));
        }
        TraderEquipmentService service = loadEquipmentService();
        Optional<ControlContext> control = loadControlContext();
        OptionalLong epoch = loadConnectionEpoch(playerId);
        if (service == null || control.isEmpty() || epoch.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejectedQuote(EquipmentRejectReason.PURCHASES_DISABLED, viewEpoch));
        }
        try {
            return service.createEquipmentQuoteAsync(
                    new TraderEquipmentService.EquipmentQuoteRequest(
                            playerId,
                            PROVIDER_ID,
                            stableKey,
                            "",
                            SURFACE_ID,
                            epoch.getAsLong(),
                            viewEpoch,
                            control.get()));
        } catch (RuntimeException | LinkageError ex) {
            return CompletableFuture.completedFuture(
                    rejectedQuote(EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, viewEpoch));
        }
    }

    /** Phase B–D commit of a client-held quote; fail-closed when any required service is absent. */
    public static CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> commitPurchaseAsync(
            UUID playerId,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        // B-257 confirm-time re-check: evaluated at commit invocation with the current world,
        // so a screen opened on the surface cannot commit after moving into a raid.
        if (!FishingBoundaryGuard.isAllowed(FishingBoundaryGuard.evaluateById(playerId))) {
            return CompletableFuture.completedFuture(
                    rejectedPurchase(EquipmentRejectReason.PURCHASES_DISABLED));
        }
        TraderEquipmentService service = loadEquipmentService();
        Optional<ControlContext> control = loadControlContext();
        OptionalLong epoch = loadConnectionEpoch(playerId);
        if (service == null || control.isEmpty() || epoch.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejectedPurchase(EquipmentRejectReason.PURCHASES_DISABLED));
        }
        try {
            return service.commitEquipmentPurchaseAsync(
                    new TraderEquipmentService.EquipmentPurchaseRequest(
                            playerId,
                            quoteId,
                            orderOpId,
                            "",
                            SURFACE_ID,
                            expectedPriceMinor,
                            catalogGeneration,
                            viewEpoch,
                            epoch.getAsLong(),
                            control.get()));
        } catch (RuntimeException | LinkageError ex) {
            return CompletableFuture.completedFuture(
                    rejectedPurchase(EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED));
        }
    }

    /**
     * Single-click common purchase for dedicated UIs that hold no client quote yet: Phase A quote
     * followed by Phase B commit under the quote's own generations. The purchased item arrives by
     * Core mail ({@code /fugu claim}); nothing is charged or handed over directly here.
     */
    public static CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> buyCommonAsync(
            UUID playerId, DisplayKitKind kind, long viewEpoch) {
        Objects.requireNonNull(kind, "kind");
        return createQuoteAsync(playerId, stableKeyFor(kind), viewEpoch)
                .thenCompose(
                        quote -> {
                            if (quote == null || !quote.ok()) {
                                EquipmentRejectReason reason =
                                        quote != null && quote.rejectReasonOrNull() != null
                                                ? quote.rejectReasonOrNull()
                                                : EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
                                return CompletableFuture.completedFuture(rejectedPurchase(reason));
                            }
                            return commitPurchaseAsync(
                                    playerId,
                                    quote.quoteIdOrNull(),
                                    UUID.randomUUID().toString(),
                                    quote.priceMinor(),
                                    quote.catalogGeneration(),
                                    quote.viewEpoch());
                        });
    }

    public static dev.fugu.api.trader.TraderStateService loadTraderStateService() {
        return loadService(dev.fugu.api.trader.TraderStateService.class);
    }

    /**
     * Async trader-unlock probe for snapshot rendering. Fail-closed: an absent service, an absent
     * epoch, or any exception resolves to {@code false} (locked), never to allowed.
     */
    public static CompletableFuture<Boolean> isTraderUnlockedAsync(UUID playerId) {
        dev.fugu.api.trader.TraderStateService state = loadTraderStateService();
        if (state == null || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return state
                    .isUnlockedAsync(new dev.fugu.contracts.ids.PlayerId(playerId.toString()), TRADER_ID)
                    .handle(
                            (unlocked, err) -> err == null && Boolean.TRUE.equals(unlocked));
        } catch (RuntimeException | LinkageError ex) {
            return CompletableFuture.completedFuture(false);
        }
    }

    /** Japanese rendering of a common reject reason for dedicated-UI notices. */
    public static String rejectMessage(EquipmentRejectReason reason) {
        if (reason == null) {
            return "購入処理に失敗しました";
        }
        return switch (reason) {
            case CONTRACT_VERSION_MISMATCH ->
                    "旧形式の購入リクエストは受け付けていません。再接続して最新画面から購入してください";
            case SERVER_CONTRACT_UNSUPPORTED -> "サーバー側の設備購入契約を利用できません（閲覧専用です）";
            case QUOTE_REQUIRED_OR_EXPIRED -> "見積が期限切れです。画面を開き直して再度お試しください";
            case PRICE_OR_GENERATION_MISMATCH -> "価格またはカタログが更新されています。画面を開き直してください";
            case OPTION_ARG_MISMATCH -> "購入条件が一致しません";
            case TRADER_LOCKED -> "建築士『トビ』に話しかけると購入が解放されます";
            case PURCHASES_DISABLED -> "現在、設備購入は停止されています";
            case INELIGIBLE_OWNERSHIP_LIMIT -> "購入条件を満たしていません";
            case INSUFFICIENT_FUNDS -> "コインが不足しています";
            case EXISTING_ORDER_CONFLICT -> "同じ購入が既に進行中です";
        };
    }
}
