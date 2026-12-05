package dev.fugu.signshop;

import dev.fugu.api.economy.PriceOracleService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.OptionalLong;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Resolve unit price: MANUAL from shop record, ORACLE from PriceOracleService. */
public final class ShopPricing {
    public record Quote(
            long amountMinor,
            long oracleVersion,
            String source,
            String targetId,
            PricingMode mode) {}

    private final int scale;
    private final long fallbackMinor;
    private final boolean oracleEnabled;

    public ShopPricing(JavaPlugin plugin) {
        this(
                Math.max(0, plugin.getConfig().getInt("currency-scale", 2)),
                Math.max(1L, plugin.getConfig().getLong("oracle-fallback-minor", 100L)),
                plugin.getConfig().getBoolean("oracle-enabled", true));
    }

    ShopPricing(int scale, long fallbackMinor, boolean oracleEnabled) {
        this.scale = scale;
        this.fallbackMinor = fallbackMinor;
        this.oracleEnabled = oracleEnabled;
    }

    public int scale() {
        return scale;
    }

    public Quote quoteFor(ShopRecord shop) {
        if (shop.pricingMode() == PricingMode.ORACLE) {
            if (!oracleEnabled) {
                return new Quote(
                        0L, 0L, "oracle-disabled", targetId(shop.template()), PricingMode.ORACLE);
            }
            return liveOracle(shop.template());
        }
        String id = targetId(shop.template());
        return new Quote(shop.unitPriceMinor(), 0L, "manual", id, PricingMode.MANUAL);
    }

    public Quote liveOracle(ItemStack template) {
        String id = targetId(template);
        PriceOracleService oracle =
                Bukkit.getServer() == null
                        ? null
                        : Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(id);
            if (q.isPresent()) {
                long minor = majorToMinor(q.get().price(), scale);
                if (minor > 0L) {
                    return new Quote(minor, q.get().version(), "oracle", id, PricingMode.ORACLE);
                }
            }
        }
        return new Quote(fallbackMinor, 0L, "oracle-fallback", id, PricingMode.ORACLE);
    }

    public OptionalLong liveOracleQuoteMinor(ItemStack template) {
        if (!oracleEnabled || template == null || Bukkit.getServer() == null) {
            return OptionalLong.empty();
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return OptionalLong.empty();
        }
        Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId(template));
        if (q.isEmpty()) {
            return OptionalLong.empty();
        }
        long minor = majorToMinor(q.get().price(), scale);
        return minor > 0L ? OptionalLong.of(minor) : OptionalLong.empty();
    }

    public String format(Quote quote) {
        String base = ShopPriceParser.formatMinor(quote.amountMinor(), scale);
        if (quote.mode() == PricingMode.ORACLE) {
            return base + " ★";
        }
        return base;
    }

    public String formatPlain(Quote quote) {
        return ShopPriceParser.formatMinor(quote.amountMinor(), scale);
    }

    public static String targetId(ItemStack stack) {
        return stack == null ? "minecraft:air" : stack.getType().getKey().toString();
    }

    static long majorToMinor(double major, int scale) {
        if (!Double.isFinite(major) || major <= 0.0d) {
            return 0L;
        }
        try {
            BigDecimal scaled =
                    BigDecimal.valueOf(major)
                            .movePointRight(Math.max(0, scale))
                            .setScale(0, RoundingMode.HALF_UP);
            if (scaled.signum() <= 0) {
                return 1L;
            }
            if (scaled.compareTo(BigDecimal.valueOf(ShopPriceParser.MAX_PRICE_MINOR)) > 0) {
                return ShopPriceParser.MAX_PRICE_MINOR;
            }
            return scaled.longValueExact();
        } catch (RuntimeException ex) {
            return 0L;
        }
    }
}
