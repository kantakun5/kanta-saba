package dev.fugu.tv.purchase;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.config.TvPluginConfig.Feature;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.furniture.TvItems;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-238 equipment catalog provider for {@code FuguTv} (trader {@code blocks}, B-234b-2 §2.2).
 *
 * <p>The three canonical TV furniture SKUs are sold at 100% SINK through the common
 * quote/order coordinator; this provider only publishes the catalog, re-checks eligibility
 * synchronously, and stamps the frozen unit item. Prices come from the single canonical source
 * {@link TvFurnitureSpec#priceMinorForScale(int)} at scale {@code 2}
 * (500_000 / 1_500_000 / 3_000_000 minor).
 *
 * <p>The purchased item carries an order-bound placement token (案A): the coordinator supplies
 * {@code originIdOrEmpty = "order:" + reservedOrderId} and the token is derived deterministically
 * by {@link #placementTokenForOrder(String)}, so the item can be consumed at first installation
 * without a TV-side mirror ledger. Empty or non-order origins are rejected fail-closed.
 *
 * <p>No purchase-time ownership limit is applied here (never returns {@code
 * INELIGIBLE_OWNERSHIP_LIMIT}); the per-player cap of 3 TVs is an installation-time rule.
 * Trader unlock is likewise the coordinator's authority, not this provider's.
 *
 * <p>Every entry point is additionally fail-closed on the operational gate: a null gate, a
 * throwing gate, or a {@code false} gate means catalog empty / {@code PURCHASES_DISABLED} /
 * {@code IllegalStateException}. Likewise a null or throwing {@code verifyCompiledSupplier}
 * is treated as purchase-invalid (never as the general JAR), and a created item whose {@code
 * ItemMeta} cannot be stamped fails closed instead of silently returning unstamped bytes.
 */
public final class TvEquipmentProvider implements TraderEquipmentProvider {

    public static final String PROVIDER_ID = "fugu-tv";
    public static final String TRADER_ID = "blocks";
    public static final String STABLE_KEY_PREFIX = "EQ:fugu-tv:";
    public static final NamespacedKey TRADER_EQUIPMENT_KEY =
            new NamespacedKey("fugu", "trader_equipment");

    private static final String MATERIAL_KEY = "minecraft:polished_blackstone_slab";
    private static final String ORDER_ORIGIN_PREFIX = "order:";

    private final Supplier<TvPluginConfig> configSupplier;
    // Nullable by design: null means "verify-compiled unknown" and is treated fail-closed
    // (purchase-invalid), never as the general JAR.
    private final BooleanSupplier verifyCompiledSupplier;
    // Nullable by design: null means non-operational and fails closed on every entry point.
    private final BooleanSupplier operationalGateSupplier;
    private final TvItems tvItems = new TvItems();

    public TvEquipmentProvider(
            Supplier<TvPluginConfig> configSupplier,
            BooleanSupplier verifyCompiledSupplier,
            BooleanSupplier operationalGateSupplier) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.verifyCompiledSupplier = verifyCompiledSupplier;
        this.operationalGateSupplier = operationalGateSupplier;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String traderId() {
        return TRADER_ID;
    }

    /** Stable key for one SKU: {@code fugu_tv:tv_small_1x1} → {@code EQ:fugu-tv:tv_small_1x1}. */
    public static String stableKeyFor(TvFurnitureSpec spec) {
        Objects.requireNonNull(spec, "spec");
        String skuId = spec.skuId();
        int separator = skuId.indexOf(':');
        String token = separator >= 0 ? skuId.substring(separator + 1) : skuId;
        return STABLE_KEY_PREFIX + token;
    }

    /** Resolves one of the three canonical stable keys; unknown keys (incl. null) are empty. */
    public static Optional<TvFurnitureSpec> specForStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return Optional.empty();
        }
        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            if (stableKeyFor(spec).equals(stableKey)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    /** Deterministic placement token bound to one B-238 order id (B-234b-2 §2.2, 案A). */
    public static String placementTokenForOrder(String orderId) {
        Objects.requireNonNull(orderId, "orderId");
        return UUID.nameUUIDFromBytes(("fugu-tv:order:" + orderId).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    private TvPluginConfig currentConfigOrNull() {
        try {
            return configSupplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Operational gate: null supplier, supplier exception, and {@code false} are all non-operational. */
    private boolean isOperational() {
        if (operationalGateSupplier == null) {
            return false;
        }
        try {
            return operationalGateSupplier.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean purchaseEffectivelyEnabled(TvPluginConfig config) {
        if (config == null || verifyCompiledSupplier == null) {
            // Unknown verify-built state must never fail open as the general JAR.
            return false;
        }
        try {
            return config.effectiveEnabled(Feature.PURCHASE, verifyCompiledSupplier.getAsBoolean());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean currencyMatchesCanonical(TvPluginConfig config) {
        return config != null
                && TvFurnitureSpec.CURRENCY_ID.equals(config.currencyId())
                && config.currencyScale() == TvFurnitureSpec.DEFAULT_CURRENCY_SCALE;
    }

    private static boolean priceInRange(long priceMinor) {
        return priceMinor >= 1L && priceMinor <= TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR;
    }

    /** One canonical offer; {@code priceMinor} must already be in range. */
    public static EquipmentOffer offerFor(TvFurnitureSpec spec, long priceMinor) {
        Objects.requireNonNull(spec, "spec");
        return new EquipmentOffer(
                stableKeyFor(spec),
                TRADER_ID,
                PROVIDER_ID,
                priceMinor,
                1,
                1,
                MATERIAL_KEY,
                spec.skuId(),
                false);
    }

    @Override
    public List<EquipmentOffer> catalogOffers() {
        // Fail-closed and display/purchase consistent: while PURCHASE is effectively OFF, the
        // config is unavailable, or the currency setting diverges from the canonical contract,
        // the catalog itself is empty (never display what cannot be bought).
        TvPluginConfig config = currentConfigOrNull();
        if (!isOperational()
                || !purchaseEffectivelyEnabled(config)
                || !currencyMatchesCanonical(config)) {
            return List.of();
        }
        List<EquipmentOffer> offers = new ArrayList<>(TvFurnitureSpec.values().length);
        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            long priceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
            if (!priceInRange(priceMinor)) {
                continue;
            }
            offers.add(offerFor(spec, priceMinor));
        }
        return List.copyOf(offers);
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        Objects.requireNonNull(request, "request");
        if (!isOperational()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "TV provider is not operational");
        }
        if (!PROVIDER_ID.equals(request.providerId())) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown TV equipment provider");
        }
        Optional<TvFurnitureSpec> specOpt = specForStableKey(request.stableKey());
        if (specOpt.isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown TV equipment SKU");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "TV equipment has no option argument");
        }
        TvPluginConfig config = currentConfigOrNull();
        if (!purchaseEffectivelyEnabled(config) || !currencyMatchesCanonical(config)) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "TV purchases are disabled");
        }
        TvFurnitureSpec spec = specOpt.get();
        long expectedPriceMinor = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
        EquipmentOffer offer = catalogOffers().stream()
                .filter(o -> o.stableKey().equals(request.stableKey()))
                .findFirst()
                .orElse(null);
        if (!priceInRange(expectedPriceMinor)
                || offer == null
                || offer.priceMinor() != expectedPriceMinor) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "TV equipment price mismatch");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        Objects.requireNonNull(request, "request");
        if (!isOperational()) {
            throw new IllegalStateException("TV provider is not operational");
        }
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("optionArg must be empty for " + request.stableKey());
        }
        TvFurnitureSpec spec = specForStableKey(request.stableKey())
                .orElseThrow(() -> new IllegalArgumentException(
                        "unknown TV equipment SKU: " + request.stableKey()));
        String originId = request.originIdOrEmpty();
        if (originId == null || !originId.startsWith(ORDER_ORIGIN_PREFIX)) {
            throw new IllegalArgumentException(
                    "originIdOrEmpty must be 'order:<orderId>' for TV equipment");
        }
        String orderId = originId.substring(ORDER_ORIGIN_PREFIX.length());
        if (orderId.isBlank()) {
            throw new IllegalArgumentException(
                    "originIdOrEmpty must carry a non-blank order id for TV equipment");
        }
        String placementToken = placementTokenForOrder(orderId);
        ItemStack stack = tvItems.create(spec, placementToken);
        stack.setAmount(1);
        // Fail closed when the created stack carries no meta to stamp (including the case
        // where TvItems.create itself could not set its meta): never return unstamped bytes.
        if (!stack.hasItemMeta()) {
            throw new IllegalStateException("TV equipment item has no ItemMeta to stamp");
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            throw new IllegalStateException("TV equipment item has no ItemMeta to stamp");
        }
        meta.getPersistentDataContainer().set(
                TRADER_EQUIPMENT_KEY, PersistentDataType.STRING, stableKeyFor(spec));
        stack.setItemMeta(meta);
        return stack.serializeAsBytes();
    }
}
