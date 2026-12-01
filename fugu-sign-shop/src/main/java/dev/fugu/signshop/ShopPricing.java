package dev.fugu.signshop;

import dev.fugu.api.economy.PriceOracleService;
import java.util.Optional;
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
        this.scale = Math.max(0, scale);
        this.fallbackMinor = Math.max(1L, fallbackMinor);
        this.oracleEnabled = oracleEnabled;
    }

    public int scale() {
        return scale;
    }

    public Quote quoteFor(ShopRecord shop) {
        if (shop.pricingMode() == PricingMode.ORACLE && oracleEnabled) {
            return liveOracle(shop.template());
        }
        String id = targetId(shop.template());
        return new Quote(shop.unitPriceMinor(), 0L, "manual", id, PricingMode.MANUAL);
    }

    public Quote liveOracle(ItemStack template) {
        String id = targetId(template);
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(id);
            if (q.isPresent()) {
                return new Quote(
                        majorToMinor(q.get().price()),
                        q.get().version(),
                        "oracle",
                        id,
                        PricingMode.ORACLE);
            }
        }
        return new Quote(fallbackMinor, 0L, "oracle-fallback", id, PricingMode.ORACLE);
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
        return stack.getType().getKey().toString();
    }

    private long majorToMinor(double major) {
        double mult = 1.0;
        for (int i = 0; i < scale; i++) {
            mult *= 10.0;
        }
        return Math.max(1L, Math.round(major * mult));
    }
}
