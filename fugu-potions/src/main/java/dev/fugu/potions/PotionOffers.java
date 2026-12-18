package dev.fugu.potions;

import java.util.List;
import java.util.Locale;

/** Default shop prices (whole coins) and brewing ingredients from B-066 and B-187. */
public final class PotionOffers {
    public record Offer(String kindId, boolean enabled, long shopPrice, String ingredient) {}

    private static final List<Offer> DEFAULTS =
            List.of(
                    offer(PotionKind.AMPLIFY, 600, "amethyst_shard"),
                    offer(PotionKind.LOW_GRAVITY, 150, "feather"),
                    offer(PotionKind.HIGH_GRAVITY, 80, "iron_ingot"),
                    offer(PotionKind.SHRINK, 150, "brown_mushroom"),
                    offer(PotionKind.GROW, 150, "red_mushroom"),
                    offer(PotionKind.DEALT_UP, 500, "flint"),
                    offer(PotionKind.TAKEN_UP, 60, "bone"),
                    offer(PotionKind.FOOD_DOUBLE, 150, "bread"),
                    offer(PotionKind.FOOD_HALF, 60, "rotten_flesh"),
                    offer(PotionKind.POOP_SMELL, 50, "cocoa_beans"),
                    offer(PotionKind.POOP_SLIP, 50, "slime_ball"),
                    offer(PotionKind.FOV_WIDE, 120, "glass_pane"),
                    offer(PotionKind.FOV_NARROW, 80, "spyglass"),
                    offer(PotionKind.MAGNET, 300, ""),
                    offer(PotionKind.ORE_SONAR, 450, ""),
                    offer(PotionKind.MOON_LEAP, 250, ""),
                    offer(PotionKind.DASH_WIND, 400, ""),
                    offer(PotionKind.DECOY_CLONE, 500, ""),
                    offer(PotionKind.RAINBOW_AURA, 200, ""),
                    offer(PotionKind.TITAN_REACH, 350, ""),
                    offer(PotionKind.FEATHER_STEP, 350, ""),
                    offer(PotionKind.DOUBLE_XP, 500, ""),
                    offer(PotionKind.MYSTERY_BREW, 600, ""),
                    // 王殺し霊薬: 店売りなし（shop-price 0）。解禁は boss-potions.enabled が担う。
                    offer(PotionKind.BOSS_SLAYER_GUARD, 0, ""),
                    offer(PotionKind.BOSS_SLAYER_FOCUS, 0, ""),
                    offer(PotionKind.BOSS_SLAYER_PURGE, 0, ""),
                    offer(PotionKind.ABYSS_ELIXIR, 0, ""));

    private PotionOffers() {}

    public static List<Offer> defaults() {
        return DEFAULTS;
    }

    /** Lowercase material key, or null when {@code raw} is not a material id. */
    public static String ingredientKey(String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        if (key.isEmpty() || !key.matches("[a-z0-9_]+")) {
            return null;
        }
        return key;
    }

    private static Offer offer(PotionKind kind, long price, String ingredient) {
        return new Offer(kind.id(), true, price, ingredient);
    }
}
