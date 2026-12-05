package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

/** Tier thresholds, discounts, daily purchase limits, and sell settings for fixed traders. */
public record TraderProgression(
        List<Integer> tiers,
        List<Integer> discountBps,
        int purchaseLimitBase,
        int purchaseLimitPerTier,
        int basicPurchaseLimitBase,
        int basicPurchaseLimitPerTier,
        String deliverySecret,
        int sellRateBps,
        int sellRepPerSale,
        int sellRepDailyCap) {

    public static final List<Integer> DEFAULT_TIERS = List.of(0, 20, 60, 140, 300);
    public static final List<Integer> DEFAULT_DISCOUNTS = List.of(0, 200, 400, 600, 800);
    public static final int DEFAULT_BASIC_LIMIT_BASE = 5;
    public static final int DEFAULT_BASIC_LIMIT_PER_TIER = 3;
    public static final String DEFAULT_DELIVERY_SECRET = "fugu-trader-delivery-v1";
    public static final int DEFAULT_SELL_RATE_BPS = 8_000;
    public static final int DEFAULT_SELL_REP_PER_SALE = 1;
    public static final int DEFAULT_SELL_REP_DAILY_CAP = 5;

    public TraderProgression(
            List<Integer> tiers,
            List<Integer> discountBps,
            int purchaseLimitBase,
            int purchaseLimitPerTier,
            String deliverySecret,
            int sellRateBps,
            int sellRepPerSale,
            int sellRepDailyCap) {
        this(
                tiers,
                discountBps,
                purchaseLimitBase,
                purchaseLimitPerTier,
                DEFAULT_BASIC_LIMIT_BASE,
                DEFAULT_BASIC_LIMIT_PER_TIER,
                deliverySecret,
                sellRateBps,
                sellRepPerSale,
                sellRepDailyCap);
    }

    public TraderProgression {
        tiers = List.copyOf(tiers);
        discountBps = List.copyOf(discountBps);
        if (tiers.isEmpty() || discountBps.size() != tiers.size()) {
            throw new IllegalArgumentException("tiers and discount-bps must have the same size");
        }
        if (tiers.get(0) != 0) {
            throw new IllegalArgumentException("first tier must be 0");
        }
        for (int i = 1; i < tiers.size(); i++) {
            if (tiers.get(i) <= tiers.get(i - 1)) {
                throw new IllegalArgumentException("tiers must increase");
            }
        }
        for (int bps : discountBps) {
            if (bps < 0 || bps > 10_000) {
                throw new IllegalArgumentException("discount bps must be 0..10000");
            }
        }
        if (purchaseLimitBase < 0 || purchaseLimitPerTier < 0) {
            throw new IllegalArgumentException("purchase limits must be >= 0");
        }
        if (basicPurchaseLimitBase < 0 || basicPurchaseLimitPerTier < 0) {
            throw new IllegalArgumentException("basic purchase limits must be >= 0");
        }
        if (sellRateBps < 0 || sellRateBps > 10_000) {
            throw new IllegalArgumentException("sell rate bps must be 0..10000");
        }
        if (sellRepPerSale < 0 || sellRepDailyCap < 0) {
            throw new IllegalArgumentException("sell reputation must be >= 0");
        }
    }

    public static TraderProgression defaults() {
        return new TraderProgression(
                DEFAULT_TIERS,
                DEFAULT_DISCOUNTS,
                1,
                1,
                DEFAULT_BASIC_LIMIT_BASE,
                DEFAULT_BASIC_LIMIT_PER_TIER,
                DEFAULT_DELIVERY_SECRET,
                DEFAULT_SELL_RATE_BPS,
                DEFAULT_SELL_REP_PER_SALE,
                DEFAULT_SELL_REP_DAILY_CAP);
    }

    public static TraderProgression parse(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        List<Integer> tiers = intList(section.getIntegerList("tiers"), DEFAULT_TIERS);
        List<Integer> discounts =
                intList(section.getIntegerList("discounts-bps"), DEFAULT_DISCOUNTS);
        int base = Math.max(0, section.getInt("purchase-limit-base", 1));
        int perTier = Math.max(0, section.getInt("purchase-limit-per-tier", 1));
        int basicBase =
                Math.max(0, section.getInt("basic-purchase-limit-base", DEFAULT_BASIC_LIMIT_BASE));
        int basicPerTier =
                Math.max(
                        0,
                        section.getInt(
                                "basic-purchase-limit-per-tier", DEFAULT_BASIC_LIMIT_PER_TIER));
        String secret = section.getString("delivery-secret", DEFAULT_DELIVERY_SECRET);
        int sellRate =
                Math.max(
                        0,
                        Math.min(
                                10_000,
                                section.getInt("sell-rate-bps", DEFAULT_SELL_RATE_BPS)));
        int sellRep = Math.max(0, section.getInt("sell-rep-per-sale", DEFAULT_SELL_REP_PER_SALE));
        int sellCap =
                Math.max(
                        0,
                        section.getInt("sell-rep-daily-cap", DEFAULT_SELL_REP_DAILY_CAP));
        return new TraderProgression(
                tiers,
                discounts,
                base,
                perTier,
                basicBase,
                basicPerTier,
                secret,
                sellRate,
                sellRep,
                sellCap);
    }

    private static List<Integer> intList(List<Integer> raw, List<Integer> fallback) {
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        return List.copyOf(new ArrayList<>(raw));
    }

    public int tier(int reputation) {
        int tier = 0;
        for (int i = 0; i < tiers.size(); i++) {
            if (reputation >= tiers.get(i)) {
                tier = i;
            } else {
                break;
            }
        }
        return tier;
    }

    public int discountBps(int tier) {
        int index = Math.max(0, Math.min(tier, discountBps.size() - 1));
        return discountBps.get(index);
    }

    public int purchaseLimit(int tier) {
        return purchaseLimit(tier, false);
    }

    public int purchaseLimit(int tier, boolean basic) {
        int clampedTier = Math.max(0, Math.min(tier, tiers.size() - 1));
        if (basic) {
            return Math.max(0, basicPurchaseLimitBase + basicPurchaseLimitPerTier * clampedTier);
        }
        return Math.max(0, purchaseLimitBase + purchaseLimitPerTier * clampedTier);
    }

    public int nextTierPoints(int tier) {
        int next = Math.min(tier + 1, tiers.size() - 1);
        return tier >= tiers.size() - 1 ? -1 : tiers.get(next);
    }

    public String tierName(int tier) {
        return switch (Math.max(0, Math.min(tier, 4))) {
            case 1 -> "常連";
            case 2 -> "得意先";
            case 3 -> "大口";
            case 4 -> "盟友";
            default -> "顔見知り";
        };
    }

    public String formatDiscount(int tier) {
        int bps = discountBps(tier);
        if (bps % 100 == 0) {
            return (bps / 100) + "%";
        }
        return String.format(Locale.ROOT, "%.2f%%", bps / 100.0);
    }
}
