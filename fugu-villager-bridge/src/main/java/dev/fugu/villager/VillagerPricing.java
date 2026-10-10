package dev.fugu.villager;

import dev.fugu.api.economy.PriceOracleService;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
// Material used by valueOfUnit
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.java.JavaPlugin;

/** Resolve coin cost for emerald-in merchant recipes, with vanilla demand/reputation factor. */
public final class VillagerPricing {
    public record Quote(
            long amountMinor,
            long oracleVersion,
            String source,
            String targetId,
            int baseEmeralds,
            int adjustedEmeralds,
            double factor,
            int uses,
            int maxUses,
            boolean soldOut,
            int specialPrice,
            int reputationScore) {}

    private final int scale;
    private final long emeraldFallbackMinor;

    public VillagerPricing(JavaPlugin plugin) {
        this.scale = Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
        this.emeraldFallbackMinor =
                Math.max(1L, plugin.getConfig().getLong("emerald-fallback-minor", 100L));
    }

    public static int emeraldCount(MerchantRecipe recipe) {
        int n = 0;
        for (ItemStack ing : recipe.getIngredients()) {
            if (ing != null && ing.getType() == Material.EMERALD) {
                n += ing.getAmount();
            }
        }
        return n;
    }

    public static boolean isEmeraldBuy(MerchantRecipe recipe) {
        if (recipe == null) {
            return false;
        }
        ItemStack result = recipe.getResult();
        if (result == null || result.getType().isAir()) {
            return false;
        }
        return emeraldCount(recipe) > 0;
    }

    public static String targetId(ItemStack result) {
        return result.getType().getKey().toString();
    }

    public record ValueRecv(long totalMinor, long unitMinor, long oracleVersion, String source) {}

    /** Oracle unit price for 1 item; falls back to emerald-fallback-minor. */
    public ValueRecv valueOfUnit(Material material) {
        String id = material.getKey().toString();
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(id);
            if (q.isPresent()) {
                long unit = majorToMinor(q.get().price());
                return new ValueRecv(unit, unit, q.get().version(), "oracle");
            }
        }
        return new ValueRecv(emeraldFallbackMinor, emeraldFallbackMinor, 0L, "fallback");
    }

    public ValueRecv valueOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return new ValueRecv(0L, 0L, 0L, "empty");
        }
        ValueRecv unit = valueOfUnit(stack.getType());
        return new ValueRecv(
                unit.unitMinor() * (long) stack.getAmount(),
                unit.unitMinor(),
                unit.oracleVersion(),
                unit.source());
    }

    public Quote priceOf(AbstractVillager villager, Player player, MerchantRecipe recipe) {
        VillagerVanillaAdjust.Snapshot snap = VillagerVanillaAdjust.snapshot(villager, player, recipe);
        ItemStack result = recipe.getResult();
        String targetId = targetId(result);
        long baseMinor;
        long oracleVersion = 0L;
        String source;
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                baseMinor = majorToMinor(q.get().price());
                oracleVersion = q.get().version();
                source = "oracle";
            } else {
                baseMinor = (long) snap.baseEmeralds() * emeraldFallbackMinor;
                source = "emerald-fallback";
            }
        } else {
            baseMinor = (long) snap.baseEmeralds() * emeraldFallbackMinor;
            source = "emerald-fallback";
        }
        // Vanilla changes emerald COUNT; apply that delta in emerald-coin units, not × whole Oracle price.
        // One punch (+N emeralds) ≈ +N * emerald-fallback-minor coins (vanilla-feel).
        int deltaEmeralds = snap.adjustedEmeralds() - snap.baseEmeralds();
        long amountMinor =
                Math.max(1L, baseMinor + (long) deltaEmeralds * emeraldFallbackMinor);
        double factor = amountMinor / (double) Math.max(1L, baseMinor);
        if (deltaEmeralds < 0) {
            source = source + "+discount";
        } else if (deltaEmeralds > 0) {
            source = source + "+markup";
        }
        return new Quote(
                amountMinor,
                oracleVersion,
                source,
                targetId,
                snap.baseEmeralds(),
                snap.adjustedEmeralds(),
                factor,
                snap.uses(),
                snap.maxUses(),
                snap.soldOut(),
                snap.specialPrice(),
                snap.reputationScore());
    }

    /** No player context (admin quote): base price without reputation adjust. */
    public Quote priceBase(MerchantRecipe recipe) {
        int emeralds = Math.max(1, emeraldCount(recipe));
        ItemStack result = recipe.getResult();
        String targetId = targetId(result);
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                return new Quote(
                        majorToMinor(q.get().price()),
                        q.get().version(),
                        "oracle",
                        targetId,
                        emeralds,
                        emeralds,
                        1.0,
                        recipe.getUses(),
                        recipe.getMaxUses(),
                        recipe.getMaxUses() > 0 && recipe.getUses() >= recipe.getMaxUses(),
                        0,
                        0);
            }
        }
        return new Quote(
                (long) emeralds * emeraldFallbackMinor,
                0L,
                "emerald-fallback",
                targetId,
                emeralds,
                emeralds,
                1.0,
                recipe.getUses(),
                recipe.getMaxUses(),
                recipe.getMaxUses() > 0 && recipe.getUses() >= recipe.getMaxUses(),
                0,
                0);
    }

    public boolean matches(
            AbstractVillager villager,
            Player player,
            MerchantRecipe recipe,
            long expectedMinor,
            long expectedVersion,
            String source) {
        Quote now = priceOf(villager, player, recipe);
        if (!now.source().equals(source)) {
            return false;
        }
        if (now.amountMinor() != expectedMinor) {
            return false;
        }
        if (source.startsWith("oracle") && now.oracleVersion() != expectedVersion) {
            return false;
        }
        return true;
    }

    public String formatMajor(long amountMinor) {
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
