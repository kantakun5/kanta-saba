package dev.fugu.market;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * B-238 trader-equipment catalog for the five wall-mounted market boards (trader {@code blocks}).
 *
 * <p>Identity is the pair {@code fugumarket:board_item_size} + {@code
 * fugumarket:board_item_instrument}: the same size with a different instrument is a different
 * contract. The instrument follows the live board semantics — {@code ""} means auto-cycle (the
 * {@code "auto"} alias, any case, normalizes to {@code ""}) and any other value must be a {@link
 * MarketCatalog} id. Prices come only from {@code board-price-*-coins} via {@link
 * MarketSettings#boardPriceMinor}; sizes whose configured price leaves the common {@code
 * 1..MAX_EQUIPMENT_PRICE_MINOR} range are omitted from the catalog (fail-closed display equals
 * purchase eligibility).
 */
public final class MarketEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-market";
    public static final String TRADER_ID = "blocks";
    public static final String STABLE_KEY_PREFIX = "EQ:fugu-market:board_";

    private final Function<MarketBoardSize, Long> priceMinor;
    private final BooleanSupplier boardEnabled;
    private final MarketBoardManager boardManager;

    public MarketEquipmentProvider(MarketSettings settings, MarketBoardManager boardManager) {
        this(
                settings == null ? size -> 0L : settings::boardPriceMinor,
                settings == null ? () -> false : settings::boardEnabled,
                boardManager);
    }

    MarketEquipmentProvider(
            Function<MarketBoardSize, Long> priceMinor,
            BooleanSupplier boardEnabled,
            MarketBoardManager boardManager) {
        this.priceMinor = priceMinor;
        this.boardEnabled = boardEnabled;
        this.boardManager = boardManager;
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
        boolean enabled;
        try {
            enabled = boardEnabled.getAsBoolean();
        } catch (RuntimeException ex) {
            enabled = false;
        }
        return catalogOffersFor(priceMinor, enabled);
    }

    /** Pure catalog builder so unit tests can pin the five SKUs without a Bukkit server. */
    public static List<EquipmentOffer> catalogOffersFor(
            Function<MarketBoardSize, Long> priceMinor, boolean enabled) {
        if (!enabled || priceMinor == null) {
            return List.of();
        }
        List<EquipmentOffer> offers = new ArrayList<>(MarketBoardSize.values().length);
        for (MarketBoardSize size : MarketBoardSize.values()) {
            long price;
            try {
                Long value = priceMinor.apply(size);
                price = value == null ? 0L : value;
            } catch (RuntimeException ex) {
                continue;
            }
            if (price < 1L || price > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
                continue;
            }
            offers.add(
                    new EquipmentOffer(
                            stableKeyFor(size),
                            TRADER_ID,
                            PROVIDER_ID,
                            price,
                            1,
                            1,
                            "minecraft:glow_item_frame",
                            null,
                            true));
        }
        return List.copyOf(offers);
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        if (request == null) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "missing eligibility request");
        }
        java.util.Optional<MarketBoardSize> size = sizeForStableKey(request.stableKey());
        if (size.isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown board size");
        }
        if (normalizeOptionArg(request.optionArg()).isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "unknown board instrument");
        }
        boolean enabled;
        try {
            enabled = boardEnabled.getAsBoolean();
        } catch (RuntimeException ex) {
            enabled = false;
        }
        if (!enabled) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "boards are disabled");
        }
        // Re-evaluate the live price function: a configured price that has drifted out of the
        // common 1..MAX range must reject here exactly as the catalog omits the SKU.
        long price;
        try {
            Long value = priceMinor == null ? null : priceMinor.apply(size.get());
            price = value == null ? 0L : value;
        } catch (RuntimeException ex) {
            price = 0L;
        }
        if (price < 1L || price > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "board price out of range");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        MarketBoardSize size =
                sizeForStableKey(request.stableKey())
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "unknown board stableKey: " + request.stableKey()));
        String optionArg =
                normalizeOptionArg(request.optionArg())
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "unknown board instrument: " + request.optionArg()));
        if (boardManager == null) {
            throw new IllegalStateException("market board manager is not available");
        }
        var item = boardManager.createEquipmentBoardItem(size, optionArg, request.stableKey());
        return item.serializeAsBytes();
    }

    public static String stableKeyFor(MarketBoardSize size) {
        return STABLE_KEY_PREFIX + size.token();
    }

    public static Optional<MarketBoardSize> sizeForStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return Optional.empty();
        }
        return Optional.ofNullable(MarketBoardSize.parse(stableKey.substring(STABLE_KEY_PREFIX.length())));
    }

    /**
     * Normalizes a board instrument option: blank or {@code "auto"} (any case) becomes {@code ""}
     * (auto-cycle); a catalog id becomes its canonical upper-case id; anything else is empty.
     */
    public static Optional<String> normalizeOptionArg(String raw) {
        if (raw == null || raw.isBlank() || "auto".equalsIgnoreCase(raw.trim())) {
            return Optional.of("");
        }
        MarketCatalog.Def def = MarketCatalog.find(raw);
        return def == null ? Optional.empty() : Optional.of(def.id().toUpperCase(Locale.ROOT));
    }
}
