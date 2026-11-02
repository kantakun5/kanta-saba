package dev.fugu.servershop;

import dev.fugu.api.economy.PriceOracleService;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Oracle unit price → buy/sell minor with configured spread. */
public final class ShopPricing {
    public record Quote(
            Material material,
            String targetId,
            long oracleMinor,
            long buyMinor,
            long sellMinor,
            long oracleVersion,
            String source) {}

    public record BuybackQuote(
            Quote unit,
            int amount,
            int enchantLevels,
            long enchantBonusPerItemMinor,
            long totalSellMinor,
            boolean priced) {}

    private final int scale;
    private final int buyBps;
    private final int sellBps;
    private final long fallbackMinor;
    private final int enchantBase;
    private final int enchantCapMajor;

    public ShopPricing(JavaPlugin plugin) {
        this.scale = Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
        this.buyBps = Math.max(1, plugin.getConfig().getInt("buy-bps", 12_000));
        this.sellBps = Math.max(0, plugin.getConfig().getInt("sell-bps", 8_000));
        this.fallbackMinor = Math.max(1L, plugin.getConfig().getLong("oracle-fallback-minor", 100L));
        this.enchantBase = Math.max(0, plugin.getConfig().getInt("enchant-bonus-base", 45));
        this.enchantCapMajor = Math.max(0, plugin.getConfig().getInt("enchant-bonus-cap-major", 2000));
    }

    public int enchantBase() {
        return enchantBase;
    }

    public int enchantCapMajor() {
        return enchantCapMajor;
    }

    public int scale() {
        return scale;
    }

    public int buyBps() {
        return buyBps;
    }

    public int sellBps() {
        return sellBps;
    }

    public Quote quote(Material material) {
        String targetId = material.getKey().toString();
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        long oracleMinor = fallbackMinor;
        long version = 0L;
        String source = "fallback";
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                oracleMinor = majorToMinor(q.get().price());
                version = q.get().version();
                source = "oracle";
            }
        }
        long buy = ShopSpread.buyMinor(oracleMinor, buyBps);
        long sell = ShopSpread.sellMinor(oracleMinor, sellBps, buy);
        return new Quote(material, targetId, oracleMinor, buy, sell, version, source);
    }

    public BuybackQuote quoteBuyback(ItemStack stack, int amount) {
        int[] each = ShopEnchantments.levels(stack);
        int levels = 0;
        for (int level : each) {
            levels = Math.addExact(levels, level);
        }
        long bonus = ShopBuyback.enchantBonusMinor(each, enchantBase, enchantCapMajor, scale);
        Quote unit = oracleQuote(stack.getType());
        if (unit == null) {
            String targetId = stack.getType().getKey().toString();
            Quote none = new Quote(stack.getType(), targetId, 0L, 0L, 0L, 0L, "none");
            return new BuybackQuote(none, amount, levels, bonus, 0L, false);
        }
        long total = ShopBuyback.totalSellMinor(unit.sellMinor(), amount, bonus);
        return new BuybackQuote(unit, amount, levels, bonus, total, true);
    }

    /** Null when the oracle has no price. Sell must not use the display fallback. */
    private Quote oracleQuote(Material material) {
        String targetId = material.getKey().toString();
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return null;
        }
        Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
        if (q.isEmpty()) {
            return null;
        }
        long oracleMinor = majorToMinor(q.get().price());
        long buy = ShopSpread.buyMinor(oracleMinor, buyBps);
        long sell = ShopSpread.sellMinor(oracleMinor, sellBps, buy);
        return new Quote(material, targetId, oracleMinor, buy, sell, q.get().version(), "oracle");
    }

    public boolean matches(Material material, long buyMinor, long sellMinor, long version, String source) {
        Quote now = quote(material);
        if (!now.source().equals(source)) {
            return false;
        }
        if (now.buyMinor() != buyMinor || now.sellMinor() != sellMinor) {
            return false;
        }
        if ("oracle".equals(source) && now.oracleVersion() != version) {
            return false;
        }
        return true;
    }

    public String formatMinor(long amountMinor) {
        long div = pow10(scale);
        long whole = amountMinor / div;
        long frac = Math.abs(amountMinor % div);
        if (scale == 0) {
            return Long.toString(whole);
        }
        String fracStr = Long.toString(frac);
        while (fracStr.length() < scale) {
            fracStr = "0" + fracStr;
        }
        return whole + "." + fracStr;
    }

    private long majorToMinor(double major) {
        double mult = pow10(scale);
        return Math.max(1L, Math.round(major * mult));
    }

    private static long pow10(int n) {
        long v = 1L;
        for (int i = 0; i < n; i++) {
            v *= 10L;
        }
        return v;
    }
}
