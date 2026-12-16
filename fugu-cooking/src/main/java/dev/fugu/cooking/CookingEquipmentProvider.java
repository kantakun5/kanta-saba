package dev.fugu.cooking;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.items.CookingItems;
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
 * B-238 Wave C2b equipment provider for {@code FuguCooking} (trader {@code food} / 食料品マロン).
 *
 * <p>Exactly five utensils are equipment (iron skillet 500 C, cutting board 500 C, stone oven
 * 800 C, cafe counter 400 C, smoker hearth 600 C by default). The canonical price source is {@link
 * CookingConfig#utensilPriceCoins(UtensilType)} ({@code shop.*-coins}) multiplied by 100 exactly
 * once into minor units; every unit is {@code PAPER} with ItemModel {@code fugu_cooking:<id>} and
 * PDC {@code fugu_cooking:utensil_id}. Seasonings remain non-equipment legacy purchases.
 *
 * <p>The static service-resolution helpers are the single fail-closed entry point used by {@code
 * CookingGui} and {@code CookingCompanionBridge} to reach {@link TraderEquipmentService} through
 * the Bukkit {@code ServicesManager} only (no direct dependency on {@code fugu-villager-bridge},
 * and no legacy direct utensil charge for equipment).
 */
public final class CookingEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-cooking";
    public static final String TRADER_ID = "food";
    public static final String SURFACE_ID = "cooking";
    public static final String STABLE_KEY_PREFIX = "EQ:fugu-cooking:";
    public static final NamespacedKey KEY_TRADER_EQUIPMENT =
            Objects.requireNonNull(NamespacedKey.fromString("fugu:trader_equipment"));

    private final CookingConfig config;

    public CookingEquipmentProvider(CookingConfig config) {
        this.config = config == null ? CookingConfig.defaults() : config;
    }

    /** Price in minor units: canonical {@code shop.*-coins} converted exactly once (x100). */
    public long priceMinorFor(UtensilType type) {
        Objects.requireNonNull(type, "type");
        try {
            return Math.multiplyExact(config.utensilPriceCoins(type), 100L);
        } catch (ArithmeticException ex) {
            return -1L;
        }
    }

    public static String stableKeyFor(UtensilType type) {
        Objects.requireNonNull(type, "type");
        return STABLE_KEY_PREFIX + type.id();
    }

    public static Optional<UtensilType> utensilFromStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return Optional.empty();
        }
        return UtensilType.byId(stableKey.substring(STABLE_KEY_PREFIX.length()));
    }

    public static boolean isEquipmentStableKey(String stableKey) {
        return utensilFromStableKey(stableKey).isPresent();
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
        List<EquipmentOffer> offers = new ArrayList<>(UtensilType.values().length);
        for (UtensilType type : UtensilType.values()) {
            long priceMinor = priceMinorFor(type);
            if (priceMinor < 1L || priceMinor > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
                continue;
            }
            offers.add(
                    new EquipmentOffer(
                            stableKeyFor(type),
                            TRADER_ID,
                            PROVIDER_ID,
                            priceMinor,
                            1,
                            1,
                            "minecraft:paper",
                            "fugu_cooking:" + type.idleModelId(),
                            false));
        }
        return List.copyOf(offers);
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        Objects.requireNonNull(request, "request");
        Optional<UtensilType> type = utensilFromStableKey(request.stableKey());
        if (!PROVIDER_ID.equals(request.providerId()) || type.isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown cooking equipment sku");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "cooking equipment requires empty optionArg");
        }
        long priceMinor = priceMinorFor(type.get());
        if (priceMinor < 1L || priceMinor > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "cooking equipment price out of range");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        Objects.requireNonNull(request, "request");
        UtensilType type =
                utensilFromStableKey(request.stableKey())
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "unknown cooking equipment stableKey: " + request.stableKey()));
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("cooking equipment requires empty optionArg");
        }
        ItemStack stack = CookingItems.createUtensil(type, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            throw new IllegalStateException("utensil item has no meta");
        }
        meta.getPersistentDataContainer()
                .set(KEY_TRADER_EQUIPMENT, PersistentDataType.STRING, stableKeyFor(type));
        stack.setItemMeta(meta);
        return stack.serializeAsBytes();
    }

    // -------------------------------------------------------------------------------------------------
    // Fail-closed common-purchase helpers (design §3.2/§4.2): ServicesManager only.
    // -------------------------------------------------------------------------------------------------

    public static TraderEquipmentService loadEquipmentService() {
        return loadService(TraderEquipmentService.class);
    }

    public static dev.fugu.api.trader.TraderStateService loadTraderStateService() {
        return loadService(dev.fugu.api.trader.TraderStateService.class);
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

    /**
     * Async food-trader unlock probe for snapshot rendering. Fail-closed: an absent service or any
     * exception resolves to {@code false} (locked), never to allowed.
     */
    public static CompletableFuture<Boolean> isFoodTraderUnlockedAsync(UUID playerId) {
        dev.fugu.api.trader.TraderStateService state = loadTraderStateService();
        if (state == null || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return state
                    .isUnlockedAsync(
                            new dev.fugu.contracts.ids.PlayerId(playerId.toString()), TRADER_ID)
                    .handle((unlocked, err) -> err == null && Boolean.TRUE.equals(unlocked));
        } catch (RuntimeException | LinkageError ex) {
            return CompletableFuture.completedFuture(false);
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
            UUID playerId, String stableKey, String surfaceId, long viewEpoch) {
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
                            surfaceId == null || surfaceId.isBlank() ? SURFACE_ID : surfaceId,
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
            long viewEpoch,
            String surfaceId) {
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
                            surfaceId == null || surfaceId.isBlank() ? SURFACE_ID : surfaceId,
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
            UUID playerId, UtensilType type, String surfaceId, long viewEpoch) {
        Objects.requireNonNull(type, "type");
        return createQuoteAsync(playerId, stableKeyFor(type), surfaceId, viewEpoch)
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
                                    quote.viewEpoch(),
                                    surfaceId);
                        });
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
            case TRADER_LOCKED ->
                    "調理器具は、初期スポーンの街にいる食料品商『マロン』に話しかけると購入が解放されます！";
            case PURCHASES_DISABLED -> "現在、設備購入は停止されています";
            case INELIGIBLE_OWNERSHIP_LIMIT -> "購入条件を満たしていません";
            case INSUFFICIENT_FUNDS -> "コインが不足しています";
            case EXISTING_ORDER_CONFLICT -> "同じ購入が既に進行中です";
        };
    }

    /** Lowercase-normalized utensil id lookup used by shop routing (stable keys accepted). */
    public static Optional<UtensilType> utensilFromItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        String norm = itemId.trim().toLowerCase(Locale.ROOT);
        String lowerPrefix = STABLE_KEY_PREFIX.toLowerCase(Locale.ROOT);
        if (norm.startsWith(lowerPrefix)) {
            norm = norm.substring(lowerPrefix.length());
        }
        return UtensilType.byId(norm);
    }
}
