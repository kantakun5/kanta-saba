package dev.fugu.tv.core.furniture;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Canonical furniture purchase contract for Fugu TV. Prices are authored in major
 * coins (C) and converted to minor units only through {@link #priceMinorForScale(int)},
 * which refuses negative scales and {@code long} overflow instead of rounding or
 * substituting a default scale.
 */
public enum TvFurnitureSpec {
    SMALL_1X1("fugu_tv:tv_small_1x1", 5_000L, 1, 1, Set.of(TvMountType.STAND)),
    WIDE_3X2("fugu_tv:tv_wide_3x2", 15_000L, 3, 2, Set.of(TvMountType.STAND, TvMountType.WALL)),
    THEATER_4X3("fugu_tv:tv_theater_4x3", 30_000L, 4, 3, Set.of(TvMountType.WALL));

    public static final String CURRENCY_ID = "fugu_coin";
    public static final int DEFAULT_CURRENCY_SCALE = 2;
    public static final String ASSIGNED_TRADER_ID = "blocks";
    public static final String PROVIDER_ID = "fugu_tv";
    public static final int MAX_TVS_PER_PLAYER = 3;
    public static final boolean FULL_SINK = true;

    public static final long SMALL_1X1_PRICE_MAJOR_COINS = 5_000L;
    public static final long WIDE_3X2_PRICE_MAJOR_COINS = 15_000L;
    public static final long THEATER_4X3_PRICE_MAJOR_COINS = 30_000L;

    private final String skuId;
    private final long priceMajorCoins;
    private final int widthBlocks;
    private final int heightBlocks;
    private final Set<TvMountType> allowedMounts;

    TvFurnitureSpec(String skuId, long priceMajorCoins, int widthBlocks, int heightBlocks,
            Set<TvMountType> allowedMounts) {
        this.skuId = skuId;
        this.priceMajorCoins = priceMajorCoins;
        this.widthBlocks = widthBlocks;
        this.heightBlocks = heightBlocks;
        this.allowedMounts = Set.copyOf(allowedMounts);
    }

    public String skuId() {
        return skuId;
    }

    public long priceMajorCoins() {
        return priceMajorCoins;
    }

    public long getPriceMajorCoins() {
        return priceMajorCoins;
    }

    public int widthBlocks() {
        return widthBlocks;
    }

    public int heightBlocks() {
        return heightBlocks;
    }

    public Set<TvMountType> allowedMounts() {
        return allowedMounts;
    }

    public boolean supportsMount(TvMountType mount) {
        return mount != null && allowedMounts.contains(mount);
    }

    public TvSizeType sizeType() {
        return switch (this) {
            case SMALL_1X1 -> TvSizeType.SMALL_1X1;
            case WIDE_3X2 -> TvSizeType.WIDE_3X2;
            case THEATER_4X3 -> TvSizeType.THEATER_4X3;
        };
    }

    public String guiItemId() {
        return switch (this) {
            case SMALL_1X1 -> "fugu_tv:tv_small_1x1_item";
            case WIDE_3X2 -> "fugu_tv:tv_wide_3x2_item";
            case THEATER_4X3 -> "fugu_tv:tv_theater_4x3_item";
        };
    }

    /** Exact minor-unit price for this SKU at {@code currencyScale}. */
    public long priceMinorForScale(int currencyScale) {
        return priceMinorForScale(priceMajorCoins, currencyScale);
    }

    public static long priceMinorForScale(long priceMajorCoins, int currencyScale) {
        if (currencyScale < 0) {
            throw new IllegalArgumentException("currencyScale must not be negative");
        }
        if (priceMajorCoins < 0) {
            throw new IllegalArgumentException("priceMajorCoins must not be negative");
        }
        long factor = pow10(currencyScale);
        return Math.multiplyExact(priceMajorCoins, factor);
    }

    public static long priceMinorForScale(TvFurnitureSpec spec, int currencyScale) {
        Objects.requireNonNull(spec, "spec");
        return spec.priceMinorForScale(currencyScale);
    }

    public static long pow10(int currencyScale) {
        if (currencyScale < 0) {
            throw new IllegalArgumentException("currencyScale must not be negative");
        }
        long result = 1L;
        for (int i = 0; i < currencyScale; i++) {
            result = Math.multiplyExact(result, 10L);
        }
        return result;
    }

    /**
     * Returns true only when currency, scale, quantity and quoted unit price all agree
     * with this SKU exactly. Overflow/negative scale is a refusal (false), never a
     * rounded or defaulted price.
     */
    public boolean verifyCurrencyAndPrice(String currencyId, int currencyScale, int quantity,
            long quotedUnitMinor) {
        if (!CURRENCY_ID.equals(currencyId)) {
            return false;
        }
        if (quantity <= 0) {
            return false;
        }
        try {
            return priceMinorForScale(currencyScale) == quotedUnitMinor;
        } catch (IllegalArgumentException | ArithmeticException e) {
            return false;
        }
    }

    public static boolean verifyCurrencyAndPrice(TvFurnitureSpec spec, String currencyId, int currencyScale,
            int quantity, long quotedUnitMinor) {
        return spec != null && spec.verifyCurrencyAndPrice(currencyId, currencyScale, quantity, quotedUnitMinor);
    }

    public boolean isCurrencyAndPriceValid(String currencyId, int currencyScale, int quantity,
            long quotedUnitMinor) {
        return verifyCurrencyAndPrice(currencyId, currencyScale, quantity, quotedUnitMinor);
    }

    /** Throwing variant of {@link #verifyCurrencyAndPrice}; no charge may proceed when this throws. */
    public void requireCurrencyAndPrice(String currencyId, int currencyScale, int quantity,
            long quotedUnitMinor) {
        if (!verifyCurrencyAndPrice(currencyId, currencyScale, quantity, quotedUnitMinor)) {
            throw new IllegalArgumentException("Currency/scale/quantity/unit-price mismatch for " + skuId);
        }
    }

    public static Optional<TvFurnitureSpec> fromSkuId(String skuId) {
        if (skuId == null) {
            return Optional.empty();
        }
        for (TvFurnitureSpec spec : values()) {
            if (spec.skuId.equals(skuId)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    public static Optional<TvFurnitureSpec> bySkuId(String skuId) {
        return fromSkuId(skuId);
    }

    public static Optional<TvFurnitureSpec> fromSizeType(TvSizeType sizeType) {
        return sizeType == null ? Optional.empty() : Optional.of(sizeType.spec());
    }
}
