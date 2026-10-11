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
            Quote unit, int amount, int enchantLevels, long enchantBonusPerItemMinor, long totalSellMinor) {}

    private final int scale;
    private final int buyBps;
    private final int sellBps;
    private final long fallbackMinor;
    private final int enchantMajorPerLevel;

    public ShopPricing(JavaPlugin plugin) {
        this.scale = Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
        this.buyBps = Math.max(1, plugin.getConfig().getInt("buy-bps", 12_000));
        this.sellBps = Math.max(0, plugin.getConfig().getInt("sell-bps", 8_000));
        this.fallbackMinor = Math.max(1L, plugin.getConfig().getLong("oracle-fallback-minor", 100L));
        this.enchantMajorPerLevel =
                Math.max(0, plugin.getConfig().getInt("enchant-bonus-major-per-level", 20));
    }

    public int enchantMajorPerLevel() {
        return enchantMajorPerLevel;
    }

    public int scale() {
        return scale;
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
        Quote unit = quote(stack.getType());
        int levels = ShopEnchantments.totalLevels(stack);
        long bonus = ShopBuyback.enchantBonusMinor(levels, enchantMajorPerLevel, scale);
        long total = ShopBuyback.totalSellMinor(unit.sellMinor(), amount, bonus);
        return new BuybackQuote(unit, amount, levels, bonus, total);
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
