package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Ticket-rarity → enchant level bands (D-028 / D-030).
 * Main 90 / upside 10; uniform within band; pity forces upside.
 */
public final class GachaLevelBands {
    public static final int DEFAULT_MAIN_WEIGHT = 90;
    public static final int DEFAULT_UPSIDE_WEIGHT = 10;
    public static final int DEFAULT_ENCHANT_MAX = 2048;
    public static final int DEFAULT_PITY_THRESHOLD = 50;

    private final int mainWeight;
    private final int upsideWeight;
    private final int enchantMaxLevel;

    public GachaLevelBands(int mainWeight, int upsideWeight, int enchantMaxLevel) {
        // B-279 D-8 (EC396): both buckets must be positive (a 0 side makes the 90/10 split lie).
        if (mainWeight <= 0 || upsideWeight <= 0) {
            throw new IllegalArgumentException(
                    "level-band weights must both be > 0: main=" + mainWeight + " upside=" + upsideWeight);
        }
        // B-279 Fix-1 (A-08): rollUpsideBucket() draws nextInt(mainWeight + upsideWeight) as an
        // int; reject sums that would overflow at startup instead of failing on every roll.
        if ((long) mainWeight + upsideWeight > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "level-band weights sum must be <= "
                            + Integer.MAX_VALUE
                            + ": main="
                            + mainWeight
                            + " upside="
                            + upsideWeight);
        }
        if (enchantMaxLevel < 1) {
            throw new IllegalArgumentException("enchantMaxLevel must be >= 1");
        }
        this.mainWeight = mainWeight;
        this.upsideWeight = upsideWeight;
        this.enchantMaxLevel = enchantMaxLevel;
    }

    public static GachaLevelBands fromConfig(org.bukkit.configuration.ConfigurationSection config) {
        Objects.requireNonNull(config, "config");
        return new GachaLevelBands(
                weightFromConfig(config, "level-band-main-weight", DEFAULT_MAIN_WEIGHT),
                weightFromConfig(config, "level-band-upside-weight", DEFAULT_UPSIDE_WEIGHT),
                config.getInt("enchant-max-level", DEFAULT_ENCHANT_MAX));
    }

    /** B-279 D-8: present-but-non-integer weights are rejected instead of silently defaulting. */
    private static int weightFromConfig(
            org.bukkit.configuration.ConfigurationSection config, String path, int defaultValue) {
        Object raw = config.get(path);
        if (raw == null) {
            return defaultValue;
        }
        if (!(raw instanceof Number number)) {
            throw new IllegalArgumentException(path + " must be a positive integer: " + raw);
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.floor(value)
                || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(path + " must be a positive integer: " + raw);
        }
        return number.intValue();
    }

    public int enchantMaxLevel() {
        return enchantMaxLevel;
    }

    public int mainWeight() {
        return mainWeight;
    }

    public int upsideWeight() {
        return upsideWeight;
    }

    /**
     * Level bands (D-028): Dirt/Poteto/Common are tight low caps; Uncommon+ follow a J-curve
     * (slow climb, then steep toward {@code enchantMaxLevel}). Upside max of Integer.MAX_VALUE
     * clamps to enchantMaxLevel.
     */
    public BandSpec spec(GachaTicketItems.Rarity rarity) {
        Objects.requireNonNull(rarity, "rarity");
        return switch (rarity) {
            // User anchors: Dirt 1–5 / Poteto 1–7 / Common 1–10 (主帯90 + 上振れ10).
            case DIRT -> new BandSpec(1, 4, 5, 5);
            case POTETO -> new BandSpec(1, 6, 7, 7);
            case COMMON -> new BandSpec(1, 9, 10, 10);
            // J-curve from Uncommon (ceilings ~45 → 95 → 280 → 700 → 1550 → 1900 → 2048).
            case UNCOMMON -> new BandSpec(12, 30, 31, 45);
            case RARE -> new BandSpec(28, 58, 59, 95);
            case EPIC -> new BandSpec(70, 150, 151, 280);
            case ULTIMATE -> new BandSpec(200, 420, 421, 700);
            case LEGENDARY -> new BandSpec(500, 1000, 1001, 1550);
            case GODLIKE -> new BandSpec(1000, 1550, 1551, 1900);
            case MORIMORI -> new BandSpec(1500, 1850, 1851, Integer.MAX_VALUE);
            case GOKUJO -> new BandSpec(1, 1, 2, 2); // unused — real-prize path
        };
    }

    public List<Integer> mainLevels(GachaTicketItems.Rarity rarity) {
        return clampRange(spec(rarity).mainMin(), spec(rarity).mainMax());
    }

    public List<Integer> upsideLevels(GachaTicketItems.Rarity rarity) {
        BandSpec s = spec(rarity);
        List<Integer> levels = clampRange(s.upsideMin(), s.upsideMax());
        if (levels.isEmpty()) {
            // D-028: if upside collapses under enchant max, clamp to max
            return List.of(enchantMaxLevel);
        }
        return levels;
    }

    public LevelRoll roll(GachaTicketItems.Rarity rarity, boolean forceUpside) {
        Objects.requireNonNull(rarity, "rarity");
        boolean upside = forceUpside || rollUpsideBucket();
        List<Integer> pool = upside ? upsideLevels(rarity) : mainLevels(rarity);
        if (pool.isEmpty()) {
            pool = List.of(Math.min(1, enchantMaxLevel));
        }
        int level = pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
        return new LevelRoll(level, upside);
    }

    /** Deterministic pick for tests: index into chosen band. */
    public LevelRoll rollFixed(GachaTicketItems.Rarity rarity, boolean upside, int indexInBand) {
        List<Integer> pool = upside ? upsideLevels(rarity) : mainLevels(rarity);
        int level = pool.get(Math.floorMod(indexInBand, pool.size()));
        return new LevelRoll(level, upside);
    }

    public List<String> oddsLines() {
        return oddsLines(DEFAULT_PITY_THRESHOLD);
    }

    public List<String> oddsLines(int pityThreshold) {
        List<String> lines = new ArrayList<>();
        lines.add(
                "§e/gacha odds§r — レベル帯（主帯"
                        + mainWeight
                        + " / 上振れ"
                        + upsideWeight
                        + "、帯内均等）");
        lines.add(
                "§7天井: 同一チケットレアで上振れ以外が連続"
                        + Math.max(0, pityThreshold - 1)
                        + "回の次（"
                        + pityThreshold
                        + "回目）は上振れ保証（レア非共有）");
        lines.add("§7エンチャ上限=" + enchantMaxLevel + "  通貨ガチャ=コモン帯");
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                // B-279 D-2 (EC84): gokujo is a real-prize draw with no level band.
                // Its explanation lives only in GokujoPrizePool.oddsLines().
                continue;
            }
            lines.add(
                    "§f"
                            + rarity.rarityLabel()
                            + "§r 主帯 "
                            + formatBand(mainLevels(rarity))
                            + " / 上振れ "
                            + formatBand(upsideLevels(rarity)));
        }
        return lines;
    }

    private boolean rollUpsideBucket() {
        int total = mainWeight + upsideWeight;
        int roll = ThreadLocalRandom.current().nextInt(total);
        return roll >= mainWeight;
    }

    private List<Integer> clampRange(int min, int max) {
        int lo = Math.max(1, Math.min(min, enchantMaxLevel));
        int hi = Math.min(max, enchantMaxLevel);
        if (lo > hi) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(hi - lo + 1);
        for (int i = lo; i <= hi; i++) {
            out.add(i);
        }
        return List.copyOf(out);
    }

    private static String formatBand(List<Integer> levels) {
        if (levels.isEmpty()) {
            return "(なし)";
        }
        if (levels.size() == 1) {
            return String.valueOf(levels.get(0));
        }
        return levels.get(0) + "-" + levels.get(levels.size() - 1);
    }

    public record BandSpec(int mainMin, int mainMax, int upsideMin, int upsideMax) {}

    public record LevelRoll(int level, boolean upside) {
        public String bandLabelJa() {
            return upside ? "上振れ" : "主帯";
        }

        public String formatChat() {
            return "Lv" + level + "（" + bandLabelJa() + "）";
        }
    }
}
