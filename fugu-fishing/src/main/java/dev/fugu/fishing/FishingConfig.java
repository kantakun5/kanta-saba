package dev.fugu.fishing;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Configuration values for FuguFishing with Wave 1/2 confirmed defaults.
 */
public final class FishingConfig {
    public static final String DEFAULT_CURRENCY = "fugu_coin";
    public static final int DEFAULT_CURRENCY_SCALE = 2;
    public static final long DEFAULT_DAILY_SELL_LIMIT_COINS = 25_000L;
    public static final int DEFAULT_AFK_STREAK_LIMIT = 15;
    public static final int DEFAULT_LUCK_LEVEL_CAP = 2048;
    public static final int DEFAULT_MAX_DISPLAYS_PER_PLAYER = 6;
    public static final int DEFAULT_MAX_FISH_PER_AQUARIUM = 5;
    public static final int DEFAULT_NABURA_DURATION_SEC = 90;
    public static final double DEFAULT_NABURA_RADIUS_BLOCKS = 4.5;
    public static final int DEFAULT_NABURA_MAX_PER_WORLD = 12;
    public static final boolean DEFAULT_MINIGAME_ENABLED = true;
    public static final double DEFAULT_MINIGAME_DURATION_SEC = 6.0;
    public static final int DEFAULT_MINIGAME_HITS_REQUIRED = 3;
    public static final int DEFAULT_TOURNEY_DURATION_SEC = 600;
    public static final int DEFAULT_TOURNEY_MIN_PLAYERS = 2;
    public static final int DEFAULT_TOURNEY_VOTE_COOLDOWN_SEC = 1800;
    public static final long DEFAULT_PRIZE_FIRST_COINS = 5_000L;
    public static final long DEFAULT_PRIZE_SECOND_COINS = 2_500L;
    public static final long DEFAULT_PRIZE_THIRD_COINS = 1_200L;
    public static final long DEFAULT_PRIZE_PARTICIPATION_COINS = 500L;
    public static final String COMPLETE_TITLE_JA = "海神の釣り師";

    private final String currency;
    private final int currencyScale;
    private final long minorPerCoin;
    private final long dailySellLimitCoins;
    private final int afkStreakLimit;
    private final int luckLevelCap;
    private final int maxDisplaysPerPlayer;
    private final int maxFishPerAquarium;
    private final int naburaDurationSec;
    private final double naburaRadiusBlocks;
    private final int naburaMaxPerWorld;
    private final boolean minigameDefaultEnabled;
    private final double minigameDurationSec;
    private final int minigameHitsRequired;
    private final int tourneyDurationSec;
    private final int tourneyMinPlayers;
    private final int tourneyVoteCooldownSec;
    private final long tourneyPrizeFirstCoins;
    private final long tourneyPrizeSecondCoins;
    private final long tourneyPrizeThirdCoins;
    private final long tourneyPrizeParticipationCoins;
    private final Map<Integer, Long> milestones;

    private FishingConfig(
            String currency,
            int currencyScale,
            long dailySellLimitCoins,
            int afkStreakLimit,
            int luckLevelCap,
            int maxDisplaysPerPlayer,
            int maxFishPerAquarium,
            int naburaDurationSec,
            double naburaRadiusBlocks,
            int naburaMaxPerWorld,
            boolean minigameDefaultEnabled,
            double minigameDurationSec,
            int minigameHitsRequired,
            int tourneyDurationSec,
            int tourneyMinPlayers,
            int tourneyVoteCooldownSec,
            long tourneyPrizeFirstCoins,
            long tourneyPrizeSecondCoins,
            long tourneyPrizeThirdCoins,
            long tourneyPrizeParticipationCoins,
            Map<Integer, Long> milestones) {
        this.currency = currency;
        this.currencyScale = currencyScale;
        this.minorPerCoin = pow10(currencyScale);
        this.dailySellLimitCoins = dailySellLimitCoins;
        this.afkStreakLimit = afkStreakLimit;
        this.luckLevelCap = luckLevelCap;
        this.maxDisplaysPerPlayer = maxDisplaysPerPlayer;
        this.maxFishPerAquarium = maxFishPerAquarium;
        this.naburaDurationSec = naburaDurationSec;
        this.naburaRadiusBlocks = naburaRadiusBlocks;
        this.naburaMaxPerWorld = naburaMaxPerWorld;
        this.minigameDefaultEnabled = minigameDefaultEnabled;
        this.minigameDurationSec = minigameDurationSec;
        this.minigameHitsRequired = minigameHitsRequired;
        this.tourneyDurationSec = tourneyDurationSec;
        this.tourneyMinPlayers = tourneyMinPlayers;
        this.tourneyVoteCooldownSec = tourneyVoteCooldownSec;
        this.tourneyPrizeFirstCoins = tourneyPrizeFirstCoins;
        this.tourneyPrizeSecondCoins = tourneyPrizeSecondCoins;
        this.tourneyPrizeThirdCoins = tourneyPrizeThirdCoins;
        this.tourneyPrizeParticipationCoins = tourneyPrizeParticipationCoins;
        this.milestones = Collections.unmodifiableMap(new LinkedHashMap<>(milestones));
    }

    public static FishingConfig defaults() {
        return new FishingConfig(
                DEFAULT_CURRENCY,
                DEFAULT_CURRENCY_SCALE,
                DEFAULT_DAILY_SELL_LIMIT_COINS,
                DEFAULT_AFK_STREAK_LIMIT,
                DEFAULT_LUCK_LEVEL_CAP,
                DEFAULT_MAX_DISPLAYS_PER_PLAYER,
                DEFAULT_MAX_FISH_PER_AQUARIUM,
                DEFAULT_NABURA_DURATION_SEC,
                DEFAULT_NABURA_RADIUS_BLOCKS,
                DEFAULT_NABURA_MAX_PER_WORLD,
                DEFAULT_MINIGAME_ENABLED,
                DEFAULT_MINIGAME_DURATION_SEC,
                DEFAULT_MINIGAME_HITS_REQUIRED,
                DEFAULT_TOURNEY_DURATION_SEC,
                DEFAULT_TOURNEY_MIN_PLAYERS,
                DEFAULT_TOURNEY_VOTE_COOLDOWN_SEC,
                DEFAULT_PRIZE_FIRST_COINS,
                DEFAULT_PRIZE_SECOND_COINS,
                DEFAULT_PRIZE_THIRD_COINS,
                DEFAULT_PRIZE_PARTICIPATION_COINS,
                defaultMilestones());
    }

    public static FishingConfig fromConfig(FileConfiguration cfg) {
        Objects.requireNonNull(cfg, "cfg");
        String rawCurrency = cfg.getString("currency", DEFAULT_CURRENCY);
        String currency =
                rawCurrency == null || rawCurrency.isBlank() ? DEFAULT_CURRENCY : rawCurrency.trim();
        int scale = clampInt(cfg.getInt("currency-scale", DEFAULT_CURRENCY_SCALE), 0, 6, DEFAULT_CURRENCY_SCALE);
        long dailySellLimit =
                clampLong(cfg.getLong("daily-sell-limit-coins", DEFAULT_DAILY_SELL_LIMIT_COINS), 1L, 10_000_000L, DEFAULT_DAILY_SELL_LIMIT_COINS);
        int afkLimit = clampInt(cfg.getInt("afk-streak-limit", DEFAULT_AFK_STREAK_LIMIT), 1, 500, DEFAULT_AFK_STREAK_LIMIT);
        int luckCap = clampInt(cfg.getInt("luck-level-cap", DEFAULT_LUCK_LEVEL_CAP), 0, 10_000, DEFAULT_LUCK_LEVEL_CAP);
        int maxDisplays = clampInt(cfg.getInt("max-displays-per-player", DEFAULT_MAX_DISPLAYS_PER_PLAYER), 1, 50, DEFAULT_MAX_DISPLAYS_PER_PLAYER);
        int maxFishAq = clampInt(cfg.getInt("max-fish-per-aquarium", DEFAULT_MAX_FISH_PER_AQUARIUM), 1, 20, DEFAULT_MAX_FISH_PER_AQUARIUM);
        int naburaDuration = clampInt(cfg.getInt("nabura-duration-sec", DEFAULT_NABURA_DURATION_SEC), 10, 600, DEFAULT_NABURA_DURATION_SEC);
        double naburaRadius = clampDouble(cfg.getDouble("nabura-radius-blocks", DEFAULT_NABURA_RADIUS_BLOCKS), 1.5, 16.0, DEFAULT_NABURA_RADIUS_BLOCKS);
        int naburaMaxPerWorld = clampInt(cfg.getInt("nabura-max-per-world", DEFAULT_NABURA_MAX_PER_WORLD), 1, 100, DEFAULT_NABURA_MAX_PER_WORLD);
        boolean minigameEnabled = cfg.getBoolean("minigame-default-enabled", DEFAULT_MINIGAME_ENABLED);
        double minigameSec = clampDouble(cfg.getDouble("minigame-duration-sec", DEFAULT_MINIGAME_DURATION_SEC), 2.0, 20.0, DEFAULT_MINIGAME_DURATION_SEC);
        int minigameHits = clampInt(cfg.getInt("minigame-hits-required", DEFAULT_MINIGAME_HITS_REQUIRED), 1, 10, DEFAULT_MINIGAME_HITS_REQUIRED);
        int tourneySec = clampInt(cfg.getInt("tourney-duration-sec", DEFAULT_TOURNEY_DURATION_SEC), 60, 3_600, DEFAULT_TOURNEY_DURATION_SEC);
        int tourneyMin = clampInt(cfg.getInt("tourney-min-players", DEFAULT_TOURNEY_MIN_PLAYERS), 1, 100, DEFAULT_TOURNEY_MIN_PLAYERS);
        int voteCd = clampInt(cfg.getInt("tourney-vote-cooldown-sec", DEFAULT_TOURNEY_VOTE_COOLDOWN_SEC), 60, 86_400, DEFAULT_TOURNEY_VOTE_COOLDOWN_SEC);

        long p1 = clampLong(cfg.getLong("tourney-prizes.first", DEFAULT_PRIZE_FIRST_COINS), 0L, 1_000_000L, DEFAULT_PRIZE_FIRST_COINS);
        long p2 = clampLong(cfg.getLong("tourney-prizes.second", DEFAULT_PRIZE_SECOND_COINS), 0L, 1_000_000L, DEFAULT_PRIZE_SECOND_COINS);
        long p3 = clampLong(cfg.getLong("tourney-prizes.third", DEFAULT_PRIZE_THIRD_COINS), 0L, 1_000_000L, DEFAULT_PRIZE_THIRD_COINS);
        long pPart = clampLong(cfg.getLong("tourney-prizes.participation", DEFAULT_PRIZE_PARTICIPATION_COINS), 0L, 1_000_000L, DEFAULT_PRIZE_PARTICIPATION_COINS);

        Map<Integer, Long> milestones = new TreeMap<>(defaultMilestones());
        ConfigurationSection section = cfg.getConfigurationSection("dex-milestones");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int count = Integer.parseInt(key.trim());
                    long reward = section.getLong(key, 0L);
                    if (count > 0 && count <= FishCatalog.TOTAL_SPECIES && reward > 0L) {
                        milestones.put(count, reward);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        milestones = new LinkedHashMap<>(milestones);

        return new FishingConfig(
                currency,
                scale,
                dailySellLimit,
                afkLimit,
                luckCap,
                maxDisplays,
                maxFishAq,
                naburaDuration,
                naburaRadius,
                naburaMaxPerWorld,
                minigameEnabled,
                minigameSec,
                minigameHits,
                tourneySec,
                tourneyMin,
                voteCd,
                p1,
                p2,
                p3,
                pPart,
                milestones);
    }

    public static Map<Integer, Long> defaultMilestones() {
        Map<Integer, Long> map = new LinkedHashMap<>();
        map.put(10, 2_000L);
        map.put(20, 5_000L);
        map.put(30, 12_000L);
        map.put(35, 30_000L);
        map.put(45, 40_000L);
        map.put(56, 60_000L);
        map.put(67, 100_000L);
        return map;
    }

    public String currency() {
        return currency;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public long minorPerCoin() {
        return minorPerCoin;
    }

    public long coinsToMinor(long coins) {
        if (coins < 0L) {
            throw new IllegalArgumentException("coins must be >= 0");
        }
        return Math.multiplyExact(coins, minorPerCoin);
    }

    public long minorToCoins(long minor) {
        return minor / minorPerCoin;
    }

    public long dailySellLimitCoins() {
        return dailySellLimitCoins;
    }

    public long dailySellLimitMinor() {
        return Math.multiplyExact(dailySellLimitCoins, minorPerCoin);
    }

    public int afkStreakLimit() {
        return afkStreakLimit;
    }

    public int luckLevelCap() {
        return luckLevelCap;
    }

    public int maxDisplaysPerPlayer() {
        return maxDisplaysPerPlayer;
    }

    public int maxFishPerAquarium() {
        return maxFishPerAquarium;
    }

    public int naburaDurationSec() {
        return naburaDurationSec;
    }

    public double naburaRadiusBlocks() {
        return naburaRadiusBlocks;
    }

    public int naburaMaxPerWorld() {
        return naburaMaxPerWorld;
    }

    public boolean minigameDefaultEnabled() {
        return minigameDefaultEnabled;
    }

    public double minigameDurationSec() {
        return minigameDurationSec;
    }

    public int minigameHitsRequired() {
        return minigameHitsRequired;
    }

    public int tourneyDurationSec() {
        return tourneyDurationSec;
    }

    public int tourneyMinPlayers() {
        return tourneyMinPlayers;
    }

    public int tourneyVoteCooldownSec() {
        return tourneyVoteCooldownSec;
    }

    public long tourneyPrizeFirstCoins() {
        return tourneyPrizeFirstCoins;
    }

    public long tourneyPrizeSecondCoins() {
        return tourneyPrizeSecondCoins;
    }

    public long tourneyPrizeThirdCoins() {
        return tourneyPrizeThirdCoins;
    }

    public long tourneyPrizeParticipationCoins() {
        return tourneyPrizeParticipationCoins;
    }

    public Map<Integer, Long> milestones() {
        return milestones;
    }

    public long milestoneRewardCoins(int milestoneCount) {
        return milestones.getOrDefault(milestoneCount, 0L);
    }

    public String milestoneTitle(int milestoneCount) {
        return milestoneCount >= FishCatalog.TOTAL_SPECIES ? COMPLETE_TITLE_JA : "";
    }

    private static long pow10(int scale) {
        long result = 1L;
        for (int i = 0; i < scale; i++) {
            result = Math.multiplyExact(result, 10L);
        }
        return result;
    }

    private static int clampInt(int value, int min, int max, int fallback) {
        return value < min || value > max ? fallback : value;
    }

    private static long clampLong(long value, long min, long max, long fallback) {
        return value < min || value > max ? fallback : value;
    }

    private static double clampDouble(double value, double min, double max, double fallback) {
        return Double.isNaN(value) || value < min || value > max ? fallback : value;
    }
}
