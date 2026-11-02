package dev.fugu.playerux;

import dev.fugu.api.economy.PriceOracleService;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Oracle-based item valuation for death keep (D-035). */
public final class DeathKeepPricing {
    public record ItemQuote(
            String targetId,
            long unitMinor,
            long totalMinor,
            long oracleVersion,
            String source) {}

    public record SelectionQuote(long totalMinor, long oracleVersion, int itemCount) {}

    private final int scale;
    private final long fallbackMinor;
    private final double keepRate;

    public DeathKeepPricing(JavaPlugin plugin) {
        this(
                plugin.getConfig().getInt("currency-scale", 2),
                plugin.getConfig().getLong("deathkeep-fallback-minor", 100L),
                plugin.getConfig().getDouble("deathkeep-rate", 0.8d));
    }

    DeathKeepPricing(int scale, long fallbackMinor, double keepRate) {
        this.scale = Math.max(0, scale);
        this.fallbackMinor = Math.max(1L, fallbackMinor);
        this.keepRate = Math.max(0.0d, Math.min(1.0d, keepRate));
    }

    public ItemQuote quoteItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return new ItemQuote("minecraft:air", 0L, 0L, 0L, "empty");
        }
        String targetId = stack.getType().getKey().toString();
        long unit = fallbackMinor;
        long total = safeMultiply(unit, stack.getAmount());
        String source = "fallback";
        long version = 0L;
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                unit = majorToMinor(q.get().price());
                total = safeMultiply(unit, stack.getAmount());
                source = "oracle";
                version = q.get().version();
            }
        }
        if (BagSoftDep.available() && BagSoftDep.isBag(stack)) {
            long contents = BagSoftDep.contentsValueMinor(stack, proto -> quoteUnitMinor(proto));
            total = saturatingAdd(total, contents);
            if (!"oracle".equals(source)) {
                source = "bag+fallback";
            } else {
                source = "oracle+bag";
            }
        }
        return new ItemQuote(targetId, unit, total, version, source);
    }

    private long quoteUnitMinor(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0L;
        }
        String targetId = stack.getType().getKey().toString();
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                return majorToMinor(q.get().price());
            }
        }
        return fallbackMinor;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    public SelectionQuote quoteSelection(java.util.List<ItemStack> selected) {
        long totalValue = 0L;
        long maxVersion = 0L;
        int count = 0;
        for (ItemStack stack : selected) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            ItemQuote q = quoteItem(stack);
            totalValue += q.totalMinor();
            maxVersion = Math.max(maxVersion, q.oracleVersion());
            count++;
        }
        return new SelectionQuote(keepFee(totalValue), maxVersion, count);
    }

    public double keepRate() {
        return keepRate;
    }

    public long keepFee(long totalValue) {
        return (long) Math.ceil(Math.max(0L, totalValue) * keepRate);
    }

    public int keepRatePercent() {
        return (int) Math.round(keepRate * 100.0d);
    }

    public String keepRatePercentLabel() {
        return java.math.BigDecimal.valueOf(keepRate * 100.0d)
                .stripTrailingZeros()
                .toPlainString();
    }

    public String formatMinor(long minor) {
        int digits = Math.max(0, Math.min(6, scale));
        double divisor = Math.pow(10, digits);
        return String.format(java.util.Locale.ROOT, "%." + digits + "f", minor / divisor);
    }

    private long majorToMinor(double major) {
        int div = (int) Math.pow(10, scale);
        return Math.max(0L, Math.round(major * div));
    }

    private static long safeMultiply(long unit, int amount) {
        if (amount <= 0) {
            return 0L;
        }
        return unit * amount;
    }

    public static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() <= 0;
    }

    public static Material displayMaterial(ItemStack stack) {
        return isEmpty(stack) ? Material.BARRIER : stack.getType();
    }
}
