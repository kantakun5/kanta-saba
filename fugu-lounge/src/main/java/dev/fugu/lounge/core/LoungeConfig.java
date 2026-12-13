package dev.fugu.lounge.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Parsed, clamped FuguLounge configuration.
 * FuguCore currency uses scale=2 (1 coin = 100 minor units).
 */
public record LoungeConfig(
        String currency,
        long billiardsPriceMinor,
        long dartsPriceMinor,
        long cardTablePriceMinor,
        long pokerTablePriceMinor,
        long rouletteTablePriceMinor,
        long blackjackTablePriceMinor,
        long lifeGameTablePriceMinor,
        int billiardsLimit,
        int dartsLimit,
        int cardTableLimit,
        int pokerTableLimit,
        int rouletteTableLimit,
        int blackjackTableLimit,
        int lifeGameTableLimit,
        List<Long> wagerStakesCoins,
        long maxWagerMinor,
        int reconnectGraceSeconds,
        ResourcePackConfig resourcePack,
        List<String> disallowedWorldPrefixes,
        long rouletteMaxSpinWagerMinor,
        long rouletteDailyWagerLimitMinor,
        long roulettePracticeStartingChips,
        UUID rouletteTreasuryUuid,
        int rouletteCountdownSeconds,
        int rouletteSpinDurationTicks,
        long blackjackMaxRoundWagerMinor,
        long blackjackDailyWagerLimitMinor,
        long blackjackPracticeStartingChips,
        UUID blackjackTreasuryUuid,
        int blackjackCountdownSeconds,
        UUID wagerEscrowUuid,
        boolean lifeGamePublicPurchaseEnabled) {

    public static final long MINOR_PER_COIN = 100L;
    public static final String DEFAULT_CURRENCY = "fugu_coin";
    public static final long DEFAULT_CARD_TABLE_PRICE_MINOR = 8_000L * MINOR_PER_COIN;
    public static final long DEFAULT_POKER_TABLE_PRICE_MINOR = 20_000L * MINOR_PER_COIN;
    public static final long DEFAULT_ROULETTE_TABLE_PRICE_MINOR = 20_000L * MINOR_PER_COIN;
    public static final long DEFAULT_BLACKJACK_TABLE_PRICE_MINOR = 20_000L * MINOR_PER_COIN;
    public static final long DEFAULT_LIFE_GAME_TABLE_PRICE_MINOR = 20_000L * MINOR_PER_COIN;
    public static final int DEFAULT_MAX_CARD_TABLES_PER_PLAYER = 3;
    public static final int DEFAULT_MAX_POKER_TABLES_PER_PLAYER = 2;
    public static final int DEFAULT_MAX_ROULETTE_TABLES_PER_PLAYER = 2;
    public static final int DEFAULT_MAX_BLACKJACK_TABLES_PER_PLAYER = 2;
    public static final int DEFAULT_MAX_LIFE_GAME_TABLES_PER_PLAYER = 2;
    public static final boolean DEFAULT_LIFE_GAME_PUBLIC_PURCHASE_ENABLED = false;
    public static final long DEFAULT_ROULETTE_MAX_SPIN_WAGER_MINOR = 50_000L * MINOR_PER_COIN;
    public static final long DEFAULT_ROULETTE_DAILY_WAGER_LIMIT_MINOR = 500_000L * MINOR_PER_COIN;
    public static final long DEFAULT_ROULETTE_PRACTICE_STARTING_CHIPS = 50_000L;
    public static final UUID DEFAULT_ROULETTE_TREASURY_UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final int DEFAULT_ROULETTE_COUNTDOWN_SECONDS = 15;
    public static final int DEFAULT_ROULETTE_SPIN_DURATION_TICKS = 70;
    public static final long DEFAULT_BLACKJACK_MAX_ROUND_WAGER_MINOR = 50_000L * MINOR_PER_COIN;
    public static final long DEFAULT_BLACKJACK_DAILY_WAGER_LIMIT_MINOR = 500_000L * MINOR_PER_COIN;
    public static final long DEFAULT_BLACKJACK_PRACTICE_STARTING_CHIPS = 50_000L;
    public static final UUID DEFAULT_BLACKJACK_TREASURY_UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final int DEFAULT_BLACKJACK_COUNTDOWN_SECONDS = 15;
    /** Default wager escrow (預かり先) system account; configurable via {@code wager.escrow-uuid}. */
    public static final UUID DEFAULT_WAGER_ESCROW_UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000002");
    public static final UUID SYSTEM_MARKET_ESCROW_UUID = DEFAULT_WAGER_ESCROW_UUID;

    public record ResourcePackConfig(
            boolean enabled,
            String file,
            int httpPort,
            String publicBaseUrl,
            String httpPath,
            String prompt,
            boolean required,
            boolean sendOnEnable) {
        public ResourcePackConfig {
            file = file == null || file.isBlank() ? "resourcepacks/FuguLounge3D.zip" : file.trim();
            httpPort = Math.max(0, Math.min(65535, httpPort));
            publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.trim();
            httpPath = httpPath == null || httpPath.isBlank() ? "/FuguLounge3D.zip" : httpPath.trim();
            prompt = prompt == null || prompt.isBlank() ? "Fugu Lounge 3D ビリヤード＆ダーツ＆カード＆ルーレット" : prompt;
        }
    }

    public LoungeConfig {
        currency = currency == null || currency.isBlank() ? DEFAULT_CURRENCY : currency.trim();
        billiardsPriceMinor = Math.max(0L, billiardsPriceMinor);
        dartsPriceMinor = Math.max(0L, dartsPriceMinor);
        cardTablePriceMinor = Math.max(0L, cardTablePriceMinor);
        pokerTablePriceMinor = Math.max(0L, pokerTablePriceMinor);
        rouletteTablePriceMinor = Math.max(0L, rouletteTablePriceMinor);
        blackjackTablePriceMinor = Math.max(0L, blackjackTablePriceMinor);
        lifeGameTablePriceMinor = Math.max(0L, lifeGameTablePriceMinor);
        billiardsLimit = clampInt(billiardsLimit, 1, 50);
        dartsLimit = clampInt(dartsLimit, 1, 50);
        cardTableLimit = clampInt(cardTableLimit, 1, 50);
        pokerTableLimit = clampInt(pokerTableLimit, 1, 50);
        rouletteTableLimit = clampInt(rouletteTableLimit, 1, 50);
        blackjackTableLimit = clampInt(blackjackTableLimit, 1, 50);
        lifeGameTableLimit = clampInt(lifeGameTableLimit, 1, 50);
        wagerStakesCoins = wagerStakesCoins == null ? List.of(0L, 100L, 500L, 1000L, 5000L) : List.copyOf(wagerStakesCoins);
        maxWagerMinor = Math.max(0L, maxWagerMinor);
        reconnectGraceSeconds = clampInt(reconnectGraceSeconds, 5, 300);
        resourcePack = Objects.requireNonNull(resourcePack, "resourcePack");
        disallowedWorldPrefixes = disallowedWorldPrefixes == null ? List.of("fugu_raid") : List.copyOf(disallowedWorldPrefixes);
        rouletteMaxSpinWagerMinor = Math.max(MINOR_PER_COIN, rouletteMaxSpinWagerMinor);
        rouletteDailyWagerLimitMinor = Math.max(rouletteMaxSpinWagerMinor, rouletteDailyWagerLimitMinor);
        roulettePracticeStartingChips = Math.max(100L, roulettePracticeStartingChips);
        rouletteTreasuryUuid = rouletteTreasuryUuid == null ? DEFAULT_ROULETTE_TREASURY_UUID : rouletteTreasuryUuid;
        rouletteCountdownSeconds = clampInt(rouletteCountdownSeconds, 3, 60);
        rouletteSpinDurationTicks = clampInt(rouletteSpinDurationTicks, 20, 200);
        blackjackMaxRoundWagerMinor = Math.max(MINOR_PER_COIN, blackjackMaxRoundWagerMinor);
        blackjackDailyWagerLimitMinor = Math.max(blackjackMaxRoundWagerMinor, blackjackDailyWagerLimitMinor);
        blackjackPracticeStartingChips = Math.max(100L, blackjackPracticeStartingChips);
        blackjackTreasuryUuid = blackjackTreasuryUuid == null ? DEFAULT_BLACKJACK_TREASURY_UUID : blackjackTreasuryUuid;
        blackjackCountdownSeconds = clampInt(blackjackCountdownSeconds, 3, 60);
        wagerEscrowUuid = wagerEscrowUuid == null ? DEFAULT_WAGER_ESCROW_UUID : wagerEscrowUuid;
    }

    /** Escrow (預かり先) account for group wager captures; never proof of per-match funds by itself. */
    public UUID escrowAccountUuid() {
        return wagerEscrowUuid;
    }

    public LoungeConfig(
            String currency,
            long billiardsPriceMinor,
            long dartsPriceMinor,
            long cardTablePriceMinor,
            long pokerTablePriceMinor,
            long rouletteTablePriceMinor,
            long blackjackTablePriceMinor,
            int billiardsLimit,
            int dartsLimit,
            int cardTableLimit,
            int pokerTableLimit,
            int rouletteTableLimit,
            int blackjackTableLimit,
            List<Long> wagerStakesCoins,
            long maxWagerMinor,
            int reconnectGraceSeconds,
            ResourcePackConfig resourcePack,
            List<String> disallowedWorldPrefixes,
            long rouletteMaxSpinWagerMinor,
            long rouletteDailyWagerLimitMinor,
            long roulettePracticeStartingChips,
            UUID rouletteTreasuryUuid,
            int rouletteCountdownSeconds,
            int rouletteSpinDurationTicks,
            long blackjackMaxRoundWagerMinor,
            long blackjackDailyWagerLimitMinor,
            long blackjackPracticeStartingChips,
            UUID blackjackTreasuryUuid,
            int blackjackCountdownSeconds,
            UUID wagerEscrowUuid) {
        this(
                currency,
                billiardsPriceMinor,
                dartsPriceMinor,
                cardTablePriceMinor,
                pokerTablePriceMinor,
                rouletteTablePriceMinor,
                blackjackTablePriceMinor,
                DEFAULT_LIFE_GAME_TABLE_PRICE_MINOR,
                billiardsLimit,
                dartsLimit,
                cardTableLimit,
                pokerTableLimit,
                rouletteTableLimit,
                blackjackTableLimit,
                DEFAULT_MAX_LIFE_GAME_TABLES_PER_PLAYER,
                wagerStakesCoins,
                maxWagerMinor,
                reconnectGraceSeconds,
                resourcePack,
                disallowedWorldPrefixes,
                rouletteMaxSpinWagerMinor,
                rouletteDailyWagerLimitMinor,
                roulettePracticeStartingChips,
                rouletteTreasuryUuid,
                rouletteCountdownSeconds,
                rouletteSpinDurationTicks,
                blackjackMaxRoundWagerMinor,
                blackjackDailyWagerLimitMinor,
                blackjackPracticeStartingChips,
                blackjackTreasuryUuid,
                blackjackCountdownSeconds,
                wagerEscrowUuid,
                DEFAULT_LIFE_GAME_PUBLIC_PURCHASE_ENABLED);
    }

    public LoungeConfig(
            String currency,
            long billiardsPriceMinor,
            long dartsPriceMinor,
            long cardTablePriceMinor,
            long pokerTablePriceMinor,
            long rouletteTablePriceMinor,
            int billiardsLimit,
            int dartsLimit,
            int cardTableLimit,
            int pokerTableLimit,
            int rouletteTableLimit,
            List<Long> wagerStakesCoins,
            long maxWagerMinor,
            int reconnectGraceSeconds,
            ResourcePackConfig resourcePack,
            List<String> disallowedWorldPrefixes,
            long rouletteMaxSpinWagerMinor,
            long rouletteDailyWagerLimitMinor,
            long roulettePracticeStartingChips,
            UUID rouletteTreasuryUuid,
            int rouletteCountdownSeconds,
            int rouletteSpinDurationTicks) {
        this(
                currency,
                billiardsPriceMinor,
                dartsPriceMinor,
                cardTablePriceMinor,
                pokerTablePriceMinor,
                rouletteTablePriceMinor,
                DEFAULT_BLACKJACK_TABLE_PRICE_MINOR,
                billiardsLimit,
                dartsLimit,
                cardTableLimit,
                pokerTableLimit,
                rouletteTableLimit,
                DEFAULT_MAX_BLACKJACK_TABLES_PER_PLAYER,
                wagerStakesCoins,
                maxWagerMinor,
                reconnectGraceSeconds,
                resourcePack,
                disallowedWorldPrefixes,
                rouletteMaxSpinWagerMinor,
                rouletteDailyWagerLimitMinor,
                roulettePracticeStartingChips,
                rouletteTreasuryUuid,
                rouletteCountdownSeconds,
                rouletteSpinDurationTicks,
                DEFAULT_BLACKJACK_MAX_ROUND_WAGER_MINOR,
                DEFAULT_BLACKJACK_DAILY_WAGER_LIMIT_MINOR,
                DEFAULT_BLACKJACK_PRACTICE_STARTING_CHIPS,
                DEFAULT_BLACKJACK_TREASURY_UUID,
                DEFAULT_BLACKJACK_COUNTDOWN_SECONDS,
                DEFAULT_WAGER_ESCROW_UUID);
    }

    public LoungeConfig(
            String currency,
            long billiardsPriceMinor,
            long dartsPriceMinor,
            long cardTablePriceMinor,
            long pokerTablePriceMinor,
            int billiardsLimit,
            int dartsLimit,
            int cardTableLimit,
            int pokerTableLimit,
            List<Long> wagerStakesCoins,
            long maxWagerMinor,
            int reconnectGraceSeconds,
            ResourcePackConfig resourcePack,
            List<String> disallowedWorldPrefixes) {
        this(
                currency,
                billiardsPriceMinor,
                dartsPriceMinor,
                cardTablePriceMinor,
                pokerTablePriceMinor,
                DEFAULT_ROULETTE_TABLE_PRICE_MINOR,
                billiardsLimit,
                dartsLimit,
                cardTableLimit,
                pokerTableLimit,
                DEFAULT_MAX_ROULETTE_TABLES_PER_PLAYER,
                wagerStakesCoins,
                maxWagerMinor,
                reconnectGraceSeconds,
                resourcePack,
                disallowedWorldPrefixes,
                DEFAULT_ROULETTE_MAX_SPIN_WAGER_MINOR,
                DEFAULT_ROULETTE_DAILY_WAGER_LIMIT_MINOR,
                DEFAULT_ROULETTE_PRACTICE_STARTING_CHIPS,
                DEFAULT_ROULETTE_TREASURY_UUID,
                DEFAULT_ROULETTE_COUNTDOWN_SECONDS,
                DEFAULT_ROULETTE_SPIN_DURATION_TICKS);
    }

    public LoungeConfig(
            String currency,
            long billiardsPriceMinor,
            long dartsPriceMinor,
            int billiardsLimit,
            int dartsLimit,
            List<Long> wagerStakesCoins,
            long maxWagerMinor,
            int reconnectGraceSeconds,
            ResourcePackConfig resourcePack,
            List<String> disallowedWorldPrefixes) {
        this(
                currency,
                billiardsPriceMinor,
                dartsPriceMinor,
                DEFAULT_CARD_TABLE_PRICE_MINOR,
                DEFAULT_POKER_TABLE_PRICE_MINOR,
                DEFAULT_ROULETTE_TABLE_PRICE_MINOR,
                billiardsLimit,
                dartsLimit,
                DEFAULT_MAX_CARD_TABLES_PER_PLAYER,
                DEFAULT_MAX_POKER_TABLES_PER_PLAYER,
                DEFAULT_MAX_ROULETTE_TABLES_PER_PLAYER,
                wagerStakesCoins,
                maxWagerMinor,
                reconnectGraceSeconds,
                resourcePack,
                disallowedWorldPrefixes,
                DEFAULT_ROULETTE_MAX_SPIN_WAGER_MINOR,
                DEFAULT_ROULETTE_DAILY_WAGER_LIMIT_MINOR,
                DEFAULT_ROULETTE_PRACTICE_STARTING_CHIPS,
                DEFAULT_ROULETTE_TREASURY_UUID,
                DEFAULT_ROULETTE_COUNTDOWN_SECONDS,
                DEFAULT_ROULETTE_SPIN_DURATION_TICKS);
    }

    public static LoungeConfig defaults() {
        return new LoungeConfig(
                DEFAULT_CURRENCY,
                15_000L * MINOR_PER_COIN,
                5_000L * MINOR_PER_COIN,
                DEFAULT_CARD_TABLE_PRICE_MINOR,
                DEFAULT_POKER_TABLE_PRICE_MINOR,
                DEFAULT_ROULETTE_TABLE_PRICE_MINOR,
                2,
                4,
                DEFAULT_MAX_CARD_TABLES_PER_PLAYER,
                DEFAULT_MAX_POKER_TABLES_PER_PLAYER,
                DEFAULT_MAX_ROULETTE_TABLES_PER_PLAYER,
                List.of(0L, 100L, 500L, 1_000L, 5_000L),
                50_000L * MINOR_PER_COIN,
                30,
                new ResourcePackConfig(
                        true,
                        "resourcepacks/FuguLounge3D.zip",
                        0,
                        "",
                        "/FuguLounge3D.zip",
                        "Fugu Lounge 3D ビリヤード＆ダーツ＆カード＆ルーレット",
                        false,
                        true),
                List.of("fugu_raid"),
                DEFAULT_ROULETTE_MAX_SPIN_WAGER_MINOR,
                DEFAULT_ROULETTE_DAILY_WAGER_LIMIT_MINOR,
                DEFAULT_ROULETTE_PRACTICE_STARTING_CHIPS,
                DEFAULT_ROULETTE_TREASURY_UUID,
                DEFAULT_ROULETTE_COUNTDOWN_SECONDS,
                DEFAULT_ROULETTE_SPIN_DURATION_TICKS);
    }

    public static LoungeConfig from(FileConfiguration cfg) {
        LoungeConfig d = defaults();
        if (cfg == null) {
            return d;
        }
        String currency = cfg.getString("currency", d.currency());
        long billiardsCoins = clampLong(cfg.getLong("prices.billiards-coins", 15_000L), 1L, 10_000_000L, 15_000L);
        long dartsCoins = clampLong(cfg.getLong("prices.darts-coins", 5_000L), 1L, 10_000_000L, 5_000L);
        long cardTableCoins = clampLong(cfg.getLong("prices.card-table-coins", 8_000L), 1L, 10_000_000L, 8_000L);
        long pokerTableCoins = clampLong(cfg.getLong("prices.poker-table-coins", 20_000L), 1L, 10_000_000L, 20_000L);
        long rouletteTableCoins = clampLong(cfg.getLong("prices.roulette-table-coins", 20_000L), 1L, 10_000_000L, 20_000L);
        long blackjackTableCoins = clampLong(cfg.getLong("prices.blackjack-table-coins", 20_000L), 1L, 10_000_000L, 20_000L);
        long lifeGameTableCoins = clampLong(cfg.getLong("prices.life-game-table-coins", 20_000L), 1L, 10_000_000L, 20_000L);
        int billiardsLimit = clampInt(cfg.getInt("placement-limits.billiards", d.billiardsLimit()), 1, 50);
        int dartsLimit = clampInt(cfg.getInt("placement-limits.darts", d.dartsLimit()), 1, 50);
        int cardTableLimit = clampInt(cfg.getInt("placement-limits.card-table", d.cardTableLimit()), 1, 50);
        int pokerTableLimit = clampInt(cfg.getInt("placement-limits.poker-table", d.pokerTableLimit()), 1, 50);
        int rouletteTableLimit = clampInt(cfg.getInt("placement-limits.roulette-table", d.rouletteTableLimit()), 1, 50);
        int blackjackTableLimit = clampInt(cfg.getInt("placement-limits.blackjack-table", d.blackjackTableLimit()), 1, 50);
        int lifeGameTableLimit = clampInt(cfg.getInt("placement-limits.life-game-table", d.lifeGameTableLimit()), 1, 50);
        boolean lifeGamePublicPurchaseEnabled = cfg.getBoolean("lifegame.public-purchase-enabled", d.lifeGamePublicPurchaseEnabled());
        long maxWagerCoins = clampLong(cfg.getLong("wager.max-wager-coins", 50_000L), 0L, 100_000_000L, 50_000L);
        int reconnectGrace = clampInt(cfg.getInt("wager.reconnect-grace-seconds", d.reconnectGraceSeconds()), 5, 300);

        long rouletteMaxSpinCoins = clampLong(cfg.getLong("roulette.max-spin-wager-coins", 50_000L), 100L, 100_000_000L, 50_000L);
        long rouletteDailyCoins = clampLong(cfg.getLong("roulette.daily-wager-limit-coins", 500_000L), 100L, 1_000_000_000L, 500_000L);
        long roulettePracticeChips = clampLong(cfg.getLong("roulette.practice-starting-chips", 50_000L), 100L, 100_000_000L, 50_000L);
        UUID rouletteTreasury = parseUuidOrFallback(cfg.getString("roulette.treasury-uuid"), d.rouletteTreasuryUuid());
        int rouletteCountdown = clampInt(cfg.getInt("roulette.countdown-seconds", d.rouletteCountdownSeconds()), 3, 60);
        int rouletteSpinTicks = clampInt(cfg.getInt("roulette.spin-duration-ticks", d.rouletteSpinDurationTicks()), 20, 200);

        long blackjackMaxRoundCoins = clampLong(cfg.getLong("blackjack.max-round-wager-coins", 50_000L), 100L, 100_000_000L, 50_000L);
        long blackjackDailyCoins = clampLong(cfg.getLong("blackjack.daily-wager-limit-coins", 500_000L), 100L, 1_000_000_000L, 500_000L);
        long blackjackPracticeChips = clampLong(cfg.getLong("blackjack.practice-starting-chips", 50_000L), 100L, 100_000_000L, 50_000L);
        UUID blackjackTreasury = parseUuidOrFallback(cfg.getString("blackjack.treasury-uuid"), d.blackjackTreasuryUuid());
        int blackjackCountdown = clampInt(cfg.getInt("blackjack.countdown-seconds", d.blackjackCountdownSeconds()), 3, 60);
        UUID wagerEscrow = parseUuidOrFallback(cfg.getString("wager.escrow-uuid"), d.wagerEscrowUuid());

        List<Long> stakes = parseStakes(cfg.getLongList("wager.stakes-coins"), maxWagerCoins, d.wagerStakesCoins());

        ResourcePackConfig pack = new ResourcePackConfig(
                cfg.getBoolean("resource-pack.enabled", true),
                cfg.getString("resource-pack.file", d.resourcePack().file()),
                cfg.getInt("resource-pack.http-port", d.resourcePack().httpPort()),
                cfg.getString("resource-pack.public-base-url", d.resourcePack().publicBaseUrl()),
                cfg.getString("resource-pack.http-path", d.resourcePack().httpPath()),
                cfg.getString("resource-pack.prompt", d.resourcePack().prompt()),
                cfg.getBoolean("resource-pack.required", d.resourcePack().required()),
                cfg.getBoolean("resource-pack.send-on-enable", d.resourcePack().sendOnEnable()));

        List<String> rawPrefixes = cfg.getStringList("disallowed-world-prefixes");
        List<String> prefixes = new ArrayList<>();
        for (String p : rawPrefixes) {
            if (p != null && !p.isBlank()) {
                prefixes.add(p.trim().toLowerCase(Locale.ROOT));
            }
        }
        if (prefixes.isEmpty() && !cfg.contains("disallowed-world-prefixes")) {
            prefixes = d.disallowedWorldPrefixes();
        }

        return new LoungeConfig(
                currency,
                Math.multiplyExact(billiardsCoins, MINOR_PER_COIN),
                Math.multiplyExact(dartsCoins, MINOR_PER_COIN),
                Math.multiplyExact(cardTableCoins, MINOR_PER_COIN),
                Math.multiplyExact(pokerTableCoins, MINOR_PER_COIN),
                Math.multiplyExact(rouletteTableCoins, MINOR_PER_COIN),
                Math.multiplyExact(blackjackTableCoins, MINOR_PER_COIN),
                Math.multiplyExact(lifeGameTableCoins, MINOR_PER_COIN),
                billiardsLimit,
                dartsLimit,
                cardTableLimit,
                pokerTableLimit,
                rouletteTableLimit,
                blackjackTableLimit,
                lifeGameTableLimit,
                stakes,
                Math.multiplyExact(maxWagerCoins, MINOR_PER_COIN),
                reconnectGrace,
                pack,
                prefixes,
                Math.multiplyExact(rouletteMaxSpinCoins, MINOR_PER_COIN),
                Math.multiplyExact(rouletteDailyCoins, MINOR_PER_COIN),
                roulettePracticeChips,
                rouletteTreasury,
                rouletteCountdown,
                rouletteSpinTicks,
                Math.multiplyExact(blackjackMaxRoundCoins, MINOR_PER_COIN),
                Math.multiplyExact(blackjackDailyCoins, MINOR_PER_COIN),
                blackjackPracticeChips,
                blackjackTreasury,
                blackjackCountdown,
                wagerEscrow,
                lifeGamePublicPurchaseEnabled);
    }

    public int maxCardTablesPerPlayer() {
        return cardTableLimit;
    }

    public int maxPokerTablesPerPlayer() {
        return pokerTableLimit;
    }

    public int maxRouletteTablesPerPlayer() {
        return rouletteTableLimit;
    }

    public int maxBlackjackTablesPerPlayer() {
        return blackjackTableLimit;
    }

    public int maxLifeGameTablesPerPlayer() {
        return lifeGameTableLimit;
    }

    public long priceMinorFor(LoungeType type) {
        return priceMinor(type);
    }

    public long priceFor(LoungeType type) {
        return priceMinor(type);
    }

    public int maxPerPlayerFor(LoungeType type) {
        return placementLimit(type);
    }

    public int limitFor(LoungeType type) {
        return placementLimit(type);
    }

    public long priceMinor(LoungeType type) {
        return switch (Objects.requireNonNull(type, "type")) {
            case BILLIARDS -> billiardsPriceMinor;
            case DARTS -> dartsPriceMinor;
            case CARD_TABLE -> cardTablePriceMinor;
            case POKER_TABLE -> pokerTablePriceMinor;
            case ROULETTE_TABLE -> rouletteTablePriceMinor;
            case BLACKJACK_TABLE -> blackjackTablePriceMinor;
            case LIFE_GAME_TABLE -> lifeGameTablePriceMinor;
        };
    }

    public int placementLimit(LoungeType type) {
        return switch (Objects.requireNonNull(type, "type")) {
            case BILLIARDS -> billiardsLimit;
            case DARTS -> dartsLimit;
            case CARD_TABLE -> cardTableLimit;
            case POKER_TABLE -> pokerTableLimit;
            case ROULETTE_TABLE -> rouletteTableLimit;
            case BLACKJACK_TABLE -> blackjackTableLimit;
            case LIFE_GAME_TABLE -> lifeGameTableLimit;
        };
    }

    public boolean isDisallowedWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String lower = worldName.trim().toLowerCase(Locale.ROOT);
        for (String prefix : disallowedWorldPrefixes) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public static long coinsToMinor(long coins) {
        if (coins < 0L) {
            throw new IllegalArgumentException("coins must be >= 0");
        }
        return Math.multiplyExact(coins, MINOR_PER_COIN);
    }

    public static String formatCoins(long minor) {
        long whole = minor / MINOR_PER_COIN;
        long frac = Math.abs(minor % MINOR_PER_COIN);
        if (frac == 0L) {
            return Long.toString(whole);
        }
        return whole + "." + String.format(Locale.ROOT, "%02d", frac);
    }

    private static List<Long> parseStakes(List<Long> configured, long maxWagerCoins, List<Long> fallback) {
        if (configured == null || configured.isEmpty()) {
            return fallback;
        }
        List<Long> valid = new ArrayList<>();
        for (Long stake : configured) {
            if (stake != null && stake >= 0L && stake <= maxWagerCoins && !valid.contains(stake)) {
                valid.add(stake);
            }
        }
        return valid.isEmpty() ? fallback : valid;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clampLong(long value, long min, long max, long fallback) {
        if (value < min || value > max) {
            return fallback;
        }
        return value;
    }

    private static UUID parseUuidOrFallback(String raw, UUID fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
