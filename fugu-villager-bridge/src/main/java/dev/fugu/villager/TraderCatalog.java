package dev.fugu.villager;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.contracts.ids.PlayerId;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

/** Loads the fixed trader line-ups, reputation rules, global stock, and daily deliveries. */
public final class TraderCatalog {
    private final JavaPlugin plugin;
    private final VillagerPricing pricing;
    private final TraderKeys keys;
    private final File file;
    private final Map<String, TraderDefinition> byId = new LinkedHashMap<>();
    private TraderProgression progression = TraderProgression.defaults();
    private TraderStateService stateService;
    private TraderHaggleService haggleService;
    private TraderHaggleRules.HaggleConfig haggleConfig = TraderHaggleRules.HaggleConfig.defaults();

    public TraderCatalog(JavaPlugin plugin, VillagerPricing pricing, TraderKeys keys) {
        this.plugin = plugin;
        this.pricing = pricing;
        this.keys = keys;
        this.file = new File(plugin.getDataFolder(), "traders.yml");
    }

    public void reload() {
        byId.clear();
        if (!file.isFile()) {
            plugin.saveResource("traders.yml", false);
        }
        if (!file.isFile()) {
            plugin.getLogger().warning("traders.yml is missing; fixed traders are disabled");
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        try {
            progression = TraderProgression.parse(yaml.getConfigurationSection("progression"));
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "progression settings invalid; using defaults", ex);
            progression = TraderProgression.defaults();
        }
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        if (root == null) {
            plugin.getLogger().warning("traders.yml has no traders: section");
            return;
        }
        for (TraderDefinition def : parse(root, progression, pricing, plugin.getLogger())) {
            byId.put(def.id(), def);
        }
        if (pricing != null) {
            validateNoArbitrage(
                    byId.values(),
                    progression,
                    mat -> {
                        VillagerPricing.ValueRecv v = pricing.valueOfUnit(mat);
                        return "fallback".equals(v.source()) ? null : v.unitMinor();
                    },
                    enchantBaseMajor(),
                    enchantCapMajor(),
                    scale(),
                    haggleConfig.maxDiscountBps(),
                    haggleConfig.minOracleBuyBps(),
                    haggleConfig.minFixedBuyBps(),
                    haggleConfig.minBasicOracleBuyBps(),
                    plugin.getLogger());
        }
        plugin.getLogger().info("Loaded " + byId.size() + " fixed traders");
    }

    /** Parses a traders section. {@code pricing} may be null in tests. */
    static List<TraderDefinition> parse(
            ConfigurationSection root,
            TraderProgression progression,
            VillagerPricing pricing,
            Logger logger) {
        List<TraderDefinition> out = new ArrayList<>();
        for (String id : root.getKeys(false)) {
            ConfigurationSection sec = root.getConfigurationSection(id);
            if (sec == null) {
                continue;
            }
            try {
                TraderDefinition def = parseTrader(id, sec, pricing, logger);
                out.add(def);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING, "trader " + id + " skipped: " + ex.getMessage(), ex);
            }
        }
        return out;
    }

    public Collection<TraderDefinition> all() {
        return List.copyOf(byId.values());
    }

    public Optional<TraderDefinition> get(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byId.get(id.toLowerCase(Locale.ROOT)));
    }

    public void setHaggleService(TraderHaggleService haggleService) {
        this.haggleService = haggleService;
        if (haggleService != null && haggleService.config() != null) {
            this.haggleConfig = haggleService.config();
        }
    }

    public void setHaggleConfig(TraderHaggleRules.HaggleConfig haggleConfig) {
        this.haggleConfig =
                haggleConfig == null ? TraderHaggleRules.HaggleConfig.defaults() : haggleConfig;
    }

    public TraderHaggleRules.HaggleConfig haggleConfig() {
        return haggleConfig;
    }

    public int haggleDiscountBps(Player player, String traderId) {
        if (haggleService == null || player == null || traderId == null) {
            return 0;
        }
        int tier = tier(player, traderId);
        return haggleService.haggleDiscountBps(player.getUniqueId(), traderId, tier);
    }

    public TraderProgression progression() {
        return progression;
    }

    public int scale() {
        return Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
    }

    public int enchantBaseMajor() {
        return Math.max(0, plugin.getConfig().getInt("enchant-bonus-base", 45));
    }

    public int enchantCapMajor() {
        return Math.max(0, plugin.getConfig().getInt("enchant-bonus-cap-major", 2000));
    }

    static final double DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR;

    static final int DEFAULT_CRAFT_AFFIX_BPS_COMMON =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_BPS_COMMON;
    static final int DEFAULT_CRAFT_AFFIX_BPS_UNCOMMON =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_BPS_UNCOMMON;
    static final int DEFAULT_CRAFT_AFFIX_BPS_RARE =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_BPS_RARE;
    static final int DEFAULT_CRAFT_AFFIX_BPS_EPIC =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_BPS_EPIC;
    static final int DEFAULT_CRAFT_AFFIX_BPS_LEGENDARY =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_BPS_LEGENDARY;

    static final int DEFAULT_CRAFT_AFFIX_CAP_COMMON =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_CAP_COMMON;
    static final int DEFAULT_CRAFT_AFFIX_CAP_UNCOMMON =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_CAP_UNCOMMON;
    static final int DEFAULT_CRAFT_AFFIX_CAP_RARE =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_CAP_RARE;
    static final int DEFAULT_CRAFT_AFFIX_CAP_EPIC =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_CAP_EPIC;
    static final int DEFAULT_CRAFT_AFFIX_CAP_LEGENDARY =
            TraderBuybackMath.DEFAULT_CRAFT_AFFIX_CAP_LEGENDARY;

    public boolean craftAffixBonusEnabled() {
        return craftAffixBonusEnabled(plugin == null ? null : plugin.getConfig());
    }

    static boolean craftAffixBonusEnabled(ConfigurationSection config) {
        return config == null || config.getBoolean("craft-affix-bonus.enabled", true);
    }

    public double craftAffixMinBaseMajor() {
        return craftAffixMinBaseMajor(plugin == null ? null : plugin.getConfig());
    }

    static double craftAffixMinBaseMajor(ConfigurationSection config) {
        if (config == null) {
            return DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR;
        }
        double raw =
                config.getDouble(
                        "craft-affix-bonus.min-base-major", DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR);
        if (!Double.isFinite(raw)) {
            return DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR;
        }
        return Math.max(0.0, raw);
    }

    public long craftAffixMinBaseMinor() {
        return craftAffixMinBaseMinor(plugin == null ? null : plugin.getConfig(), scale());
    }

    static long craftAffixMinBaseMinor(ConfigurationSection config, int scale) {
        return TraderBuybackMath.minBaseMajorToMinor(craftAffixMinBaseMajor(config), scale);
    }

    public int craftAffixBonusBps(String rarity) {
        return craftAffixBonusBps(plugin == null ? null : plugin.getConfig(), rarity);
    }

    static int craftAffixBonusBps(ConfigurationSection config, String rarity) {
        String norm = TraderEnchantments.normalizeCraftAffixRarity(rarity);
        if (norm.isEmpty()) {
            return 0;
        }
        int def = defaultCraftAffixBonusBps(norm);
        int raw =
                config == null
                        ? def
                        : config.getInt(
                                "craft-affix-bonus.bps." + norm,
                                config.getInt(
                                        "craft-affix-bonus.bps." + norm.toLowerCase(Locale.ROOT),
                                        def));
        return Math.max(0, Math.min(10_000, raw));
    }

    public int craftAffixCapMajor(String rarity) {
        return craftAffixCapMajor(plugin == null ? null : plugin.getConfig(), rarity);
    }

    static int craftAffixCapMajor(ConfigurationSection config, String rarity) {
        String norm = TraderEnchantments.normalizeCraftAffixRarity(rarity);
        if (norm.isEmpty()) {
            return 0;
        }
        int def = defaultCraftAffixCapMajor(norm);
        int raw =
                config == null
                        ? def
                        : config.getInt(
                                "craft-affix-bonus.cap-major." + norm,
                                config.getInt(
                                        "craft-affix-bonus.cap-major."
                                                + norm.toLowerCase(Locale.ROOT),
                                        def));
        return Math.max(0, raw);
    }

    private static int defaultCraftAffixBonusBps(String normalizedRarity) {
        return switch (normalizedRarity) {
            case "COMMON" -> DEFAULT_CRAFT_AFFIX_BPS_COMMON;
            case "UNCOMMON" -> DEFAULT_CRAFT_AFFIX_BPS_UNCOMMON;
            case "RARE" -> DEFAULT_CRAFT_AFFIX_BPS_RARE;
            case "EPIC" -> DEFAULT_CRAFT_AFFIX_BPS_EPIC;
            case "LEGENDARY" -> DEFAULT_CRAFT_AFFIX_BPS_LEGENDARY;
            default -> 0;
        };
    }

    private static int defaultCraftAffixCapMajor(String normalizedRarity) {
        return switch (normalizedRarity) {
            case "COMMON" -> DEFAULT_CRAFT_AFFIX_CAP_COMMON;
            case "UNCOMMON" -> DEFAULT_CRAFT_AFFIX_CAP_UNCOMMON;
            case "RARE" -> DEFAULT_CRAFT_AFFIX_CAP_RARE;
            case "EPIC" -> DEFAULT_CRAFT_AFFIX_CAP_EPIC;
            case "LEGENDARY" -> DEFAULT_CRAFT_AFFIX_CAP_LEGENDARY;
            default -> 0;
        };
    }

    public long bagPriceMinor(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return 0L;
        }
        String norm = rarity.trim().toUpperCase(Locale.ROOT);
        for (TraderDefinition def : byId.values()) {
            for (TraderItem item : def.items()) {
                if (item.isBag()
                        && norm.equals(item.normalizedBagRarity())
                        && item.priceMinor() != null
                        && item.priceMinor() > 0L) {
                    return item.priceMinor();
                }
            }
        }
        ConfigurationSection prices = plugin.getConfig().getConfigurationSection("bags.prices");
        if (prices != null) {
            long major = prices.getLong(norm, -1L);
            if (major > 0L) {
                return Math.multiplyExact(major, TraderBuybackMath.pow10(scale()));
            }
        }
        return 0L;
    }

    public Optional<TraderItem> itemFor(AbstractVillager villager, MerchantRecipe recipe) {
        String id = keys.traderId(villager);
        if (id == null) {
            return Optional.empty();
        }
        TraderDefinition def = byId.get(id);
        if (def == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(def.findItem(recipe.getResult()));
    }

    public Optional<TraderDefinition> definition(AbstractVillager villager) {
        String id = keys.traderId(villager);
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    public boolean hasStateService() {
        return state() != null;
    }

    public int reputation(Player player, String traderId) {
        TraderStateService state = state();
        if (state == null || player == null || traderId == null) {
            return 0;
        }
        return state.get(new PlayerId(player.getUniqueId().toString()), traderId).reputation();
    }

    public int tier(Player player, String traderId) {
        return progression.tier(reputation(player, traderId));
    }

    public int purchaseLimit(int tier) {
        return progression.purchaseLimit(tier, false);
    }

    public int purchaseLimit(int tier, boolean basic) {
        return progression.purchaseLimit(tier, basic);
    }

    public int purchased(Player player, String traderId, String itemKey, String periodId) {
        TraderStateService state = state();
        if (state == null) {
            return 0;
        }
        return state.purchased(
                new PlayerId(player.getUniqueId().toString()), traderId, itemKey, periodId);
    }

    public boolean tryRecordPurchase(
            Player player, String traderId, String itemKey, String periodId, int limit) {
        TraderStateService state = state();
        if (state == null) {
            return false;
        }
        return state.tryRecordPurchase(
                new PlayerId(player.getUniqueId().toString()),
                traderId,
                itemKey,
                periodId,
                limit,
                Instant.now());
    }

    public void releasePurchase(Player player, String traderId, String itemKey, String periodId) {
        TraderStateService state = state();
        if (state == null || player == null) {
            return;
        }
        state.releasePurchase(
                new PlayerId(player.getUniqueId().toString()),
                traderId,
                itemKey,
                periodId,
                Instant.now());
    }

    public int globalUsed(String traderId, String itemKey, String periodId) {
        TraderStateService state = state();
        if (state == null) {
            return 0;
        }
        return state.globalUsed(traderId, itemKey, periodId);
    }

    public boolean tryReserveGlobalStock(
            String traderId, String itemKey, String periodId, int maxStock) {
        TraderStateService state = state();
        if (state == null) {
            return false;
        }
        return state.tryReserveGlobalStock(
                traderId, itemKey, periodId, maxStock, Instant.now());
    }

    public void releaseGlobalStock(String traderId, String itemKey, String periodId) {
        TraderStateService state = state();
        if (state == null) {
            return;
        }
        state.releaseGlobalStock(traderId, itemKey, periodId, Instant.now());
    }

    public void resetGlobalStock(String traderId, String periodId) {
        TraderStateService state = state();
        if (state == null) {
            return;
        }
        state.resetGlobalStock(traderId, periodId);
    }

    public boolean isUnlocked(Player player, String traderId) {
        TraderStateService state = state();
        if (state == null || player == null || traderId == null) {
            return false;
        }
        return state.isUnlocked(new PlayerId(player.getUniqueId().toString()), traderId);
    }

    public Set<String> unlockedTraders(Player player) {
        TraderStateService state = state();
        if (state == null || player == null) {
            return Set.of();
        }
        return state.unlockedTraders(new PlayerId(player.getUniqueId().toString()));
    }

    public boolean unlockTrader(Player player, String traderId) {
        return player != null && unlockTrader(player.getUniqueId(), traderId);
    }

    public boolean unlockTrader(UUID playerId, String traderId) {
        TraderStateService state = state();
        if (state == null || playerId == null || traderId == null) {
            return false;
        }
        return state.unlockTrader(
                new PlayerId(playerId.toString()), traderId, Instant.now());
    }

    /**
     * Async unlock read for /shop entry points (B-238 design §5.3): never blocks the main thread
     * on Core when the async API is implemented; older test doubles without it fall back to the
     * synchronous read <em>off the calling thread</em> (same pattern as {@link
     * #unlockedTradersAsync}), never inline on the (usually main) caller. Absent/failing Core
     * fails closed ({@code false}).
     */
    public CompletableFuture<Boolean> isUnlockedAsync(Player player, String traderId) {
        TraderStateService state = state();
        if (state == null || player == null || traderId == null) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        try {
            CompletableFuture<Boolean> future = state.isUnlockedAsync(playerId, traderId);
            if (future == null) {
                return CompletableFuture.completedFuture(Boolean.FALSE);
            }
            return future.exceptionally(ex -> Boolean.FALSE);
        } catch (UnsupportedOperationException ex) {
            return isUnlockedSyncFallbackAsync(state, playerId, traderId);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(Boolean.FALSE);
        }
    }

    /**
     * Off-thread synchronous-read fallback for implementations without the async API (pure
     * delegation point for unit tests): the blocking read runs via {@code supplyAsync} and any
     * failure fails closed to {@code false}.
     */
    static CompletableFuture<Boolean> isUnlockedSyncFallbackAsync(
            TraderStateService state, PlayerId playerId, String traderId) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return state.isUnlocked(playerId, traderId);
                    } catch (RuntimeException ex) {
                        return Boolean.FALSE;
                    }
                });
    }

    /**
     * Async unlocked-trader set for snapshot building (B-238 §5.3): rides the Core shop-view
     * snapshot so the main thread never waits on SQLite. Absent/failing Core fails closed
     * (empty set). Test doubles without the async snapshot fall back to an off-thread sync read.
     */
    public CompletableFuture<Set<String>> unlockedTradersAsync(Player player) {
        TraderStateService state = state();
        if (state == null || player == null) {
            return CompletableFuture.completedFuture(Set.of());
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        try {
            Set<String> traderIds = new java.util.LinkedHashSet<>();
            for (TraderDefinition def : all()) {
                traderIds.add(def.id());
            }
            CompletableFuture<TraderStateService.ShopViewSnapshot> future =
                    state.loadShopViewSnapshotAsync(
                            playerId,
                            TraderRestockService.dayKey(Instant.now()),
                            traderIds,
                            Map.of(),
                            0L,
                            0L);
            if (future == null) {
                return CompletableFuture.completedFuture(Set.of());
            }
            return future
                    .thenApply(
                            snapshot ->
                                    snapshot == null
                                            ? Set.<String>of()
                                            : snapshot.unlockedTraderIds())
                    .exceptionally(ex -> Set.of());
        } catch (UnsupportedOperationException ex) {
            return CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            Set<String> unlocked = state.unlockedTraders(playerId);
                            return unlocked == null ? Set.of() : Set.copyOf(unlocked);
                        } catch (RuntimeException ignored) {
                            return Set.of();
                        }
                    });
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(Set.of());
        }
    }

    public int addReputation(Player player, String traderId, int delta) {
        TraderStateService state = state();
        if (state == null) {
            return 0;
        }
        return state.addReputation(
                new PlayerId(player.getUniqueId().toString()), traderId, delta, Instant.now());
    }

    public int saleRepCount(Player player, String traderId, String periodId) {
        TraderStateService state = state();
        if (state == null) {
            return 0;
        }
        return state.saleRepCount(
                new PlayerId(player.getUniqueId().toString()), traderId, periodId);
    }

    public boolean tryRecordSaleRep(
            Player player, String traderId, String periodId, int limit) {
        TraderStateService state = state();
        if (state == null) {
            return false;
        }
        return state.tryRecordSaleRep(
                new PlayerId(player.getUniqueId().toString()),
                traderId,
                periodId,
                limit,
                Instant.now());
    }

    /** Unit sell quote for one buyback material. Empty when no usable price exists. */    public Optional<SellQuote> sellQuote(
            Player player, TraderDefinition def, TraderBuyback entry) {
        if (entry == null) {
            return Optional.empty();
        }
        long base;
        long version;
        String source;
        if (entry.priceMinor() != null) {
            base = Math.max(1L, entry.priceMinor());
            version = 0L;
            source = "fixed";
        } else {
            if (pricing == null) {
                return Optional.empty();
            }
            VillagerPricing.ValueRecv value = pricing.valueOfUnit(entry.material());
            if ("fallback".equals(value.source())) {
                return Optional.empty();
            }
            base = value.unitMinor();
            version = value.oracleVersion();
            source = value.source();
        }
        long unit = sellMinor(base, progression.sellRateBps());
        if (unit <= 0L) {
            return Optional.empty();
        }
        String period = TraderRestockService.dayKey(Instant.now());
        int repToday = saleRepCount(player, def.id(), period);
        return Optional.of(
                new SellQuote(
                        entry.material(),
                        unit,
                        version,
                        "trader-sell:" + source,
                        repToday,
                        progression.sellRepDailyCap()));
    }

    public boolean matchesSell(
            SellQuote live, long expectedMinor, long expectedVersion, String source) {
        if (live == null || source == null || !live.source().equals(source)) {
            return false;
        }
        if (live.unitMinor() != expectedMinor) {
            return false;
        }
        return !source.contains(":oracle") || live.oracleVersion() == expectedVersion;
    }

    static long sellMinor(long baseMinor, int sellBps) {
        if (baseMinor <= 0L) {
            return 0L;
        }
        int bps = Math.max(0, Math.min(10_000, sellBps));
        return Math.max(0L, baseMinor * bps / 10_000L);
    }

    public record SellQuote(
            Material material,
            long unitMinor,
            long oracleVersion,
            String source,
            int repToday,
            int repCap) {}

    public void reset(Player player, String traderId) {
        TraderStateService state = state();
        if (state != null) {
            state.reset(new PlayerId(player.getUniqueId().toString()), traderId);
        }
    }

    public boolean deliveryCompleted(
            Player player, String traderId, String periodId, String orderKey) {
        TraderStateService state = state();
        if (state == null) {
            return false;
        }
        return state.get(new PlayerId(player.getUniqueId().toString()), traderId)
                .deliveryCompleted(periodId, orderKey);
    }

    public boolean completeDelivery(
            Player player, String traderId, String periodId, String orderKey) {
        TraderStateService state = state();
        if (state == null) {
            return false;
        }
        return state.completeDelivery(
                new PlayerId(player.getUniqueId().toString()),
                traderId,
                periodId,
                orderKey,
                Instant.now());
    }

    public Optional<DeliveryOffer> deliveryFor(Player player, TraderDefinition def) {
        if (def.deliveries().isEmpty()) {
            return Optional.empty();
        }
        String periodId = TraderRestockService.dayKey(Instant.now());
        int index =
                Math.floorMod(
                        Objects.hash(
                                progression.deliverySecret(),
                                periodId,
                                player.getUniqueId().toString(),
                                def.id()),
                        def.deliveries().size());
        TraderDelivery delivery = def.deliveries().get(index);
        int tier = tier(player, def.id());
        TraderDeliveryBonus bonus = delivery.bonusFor(tier);
        long coins = delivery.coinsMinor();
        int rep = delivery.rep();
        TraderItem item = null;
        if (bonus != null) {
            coins = Math.max(1L, coins * bonus.coinsMultiplierBps() / 10_000L);
            rep += bonus.repBonus();
            item = bonus.item();
        }
        boolean completed = deliveryCompleted(player, def.id(), periodId, delivery.key());
        return Optional.of(
                new DeliveryOffer(
                        periodId,
                        delivery,
                        new TraderDeliveryReward(coins, rep, item),
                        completed,
                        tier));
    }

    public record DeliveryOffer(
            String periodId,
            TraderDelivery delivery,
            TraderDeliveryReward reward,
            boolean completed,
            int tier) {}

    public record TraderQuote(
            long amountMinor,
            long baseMinor,
            long oracleVersion,
            String source,
            double factor,
            int tier,
            int discountBps,
            int haggleDiscountBps,
            boolean fixedPrice) {
        public TraderQuote(
                long amountMinor,
                long baseMinor,
                long oracleVersion,
                String source,
                double factor,
                int tier,
                int discountBps,
                boolean fixedPrice) {
            this(
                    amountMinor,
                    baseMinor,
                    oracleVersion,
                    source,
                    factor,
                    tier,
                    discountBps,
                    0,
                    fixedPrice);
        }
    }

    /**
     * Fixed-trader quote independent of a world entity. Fail-closed: returns empty when the item
     * requires Oracle pricing and Oracle has no quote, or when {@code minTier} exceeds the
     * player's tier.
     */
    public Optional<TraderQuote> quoteFixed(
            Player player, TraderDefinition def, TraderItem item) {
        return quoteFixedInternal(player, def, item, true);
    }

    /** Display-only quote that still computes prices for tier-locked items. */
    public Optional<TraderQuote> quoteFixedPreview(
            Player player, TraderDefinition def, TraderItem item) {
        return quoteFixedInternal(player, def, item, false);
    }

    private Optional<TraderQuote> quoteFixedInternal(
            Player player, TraderDefinition def, TraderItem item, boolean enforceTier) {
        if (player == null || def == null || item == null) {
            return Optional.empty();
        }
        int tier = tier(player, def.id());
        if (enforceTier && item.minTier() > tier) {
            return Optional.empty();
        }
        int discountBps = progression.discountBps(tier);
        int haggleBps = haggleDiscountBps(player, def.id());
        String haggleTag = haggleBps == 0 ? "" : "+h" + haggleBps;
        long enchantBonusPerItem =
                itemEnchantBonusMinor(item, enchantBaseMajor(), enchantCapMajor(), scale());
        long enchantBonusBatch =
                VillagerPricing.safeMultiply(enchantBonusPerItem, Math.max(1, item.amount()));
        if (item.priceMinor() != null) {
            long base = Math.max(1L, item.priceMinor());
            long oracleTotal = 0L;
            if (!item.isBag() && pricing != null) {
                VillagerPricing.ValueRecv unit = pricing.valueOfUnit(item.material());
                if (!"fallback".equals(unit.source())) {
                    try {
                        oracleTotal = Math.multiplyExact(unit.unitMinor(), (long) Math.max(1, item.amount()));
                    } catch (ArithmeticException ignored) {
                        oracleTotal = 0L;
                    }
                }
            }
            long amount =
                    applyFixedPriceWithOracleEnchantFloor(
                            base,
                            oracleTotal,
                            enchantBonusBatch,
                            base,
                            discountBps,
                            haggleBps,
                            haggleConfig.minOracleBuyBps(),
                            haggleConfig.minFixedBuyBps(),
                            usesCraftMaterialOracleFloor(item),
                            haggleConfig.minBasicOracleBuyBps());
            return Optional.of(
                    new TraderQuote(
                            amount,
                            base,
                            0L,
                            "trader+t" + tier + haggleTag,
                            1.0,
                            tier,
                            discountBps,
                            haggleBps,
                            true));
        }
        if (item.isBag() || pricing == null) {
            return Optional.empty();
        }
        VillagerPricing.ValueRecv unit = pricing.valueOfUnit(item.material());
        if ("fallback".equals(unit.source())) {
            return Optional.empty();
        }
        long oracleTotal;
        try {
            oracleTotal = Math.multiplyExact(unit.unitMinor(), (long) Math.max(1, item.amount()));
        } catch (ArithmeticException ex) {
            return Optional.empty();
        }
        long oracleFloorBase = VillagerPricing.safeAdd(oracleTotal, enchantBonusBatch);
        long baseBuy = Math.max(1L, (long) Math.ceil(oracleFloorBase * def.priceMultiplier()));
        long amount =
                applyFixedPriceWithOracleEnchantFloor(
                        baseBuy,
                        oracleTotal,
                        enchantBonusBatch,
                        0L,
                        discountBps,
                        haggleBps,
                        haggleConfig.minOracleBuyBps(),
                        haggleConfig.minFixedBuyBps(),
                        usesCraftMaterialOracleFloor(item),
                        haggleConfig.minBasicOracleBuyBps());
        return Optional.of(
                new TraderQuote(
                        amount,
                        oracleFloorBase,
                        unit.oracleVersion(),
                        "trader:" + unit.source() + "+t" + tier + haggleTag,
                        def.priceMultiplier(),
                        tier,
                        discountBps,
                        haggleBps,
                        false));
    }

    /** Quotes a FuguPotions extreme potion with tier + haggle discount and hard floor. */
    public long quoteFuguPotionMinor(Player player, TraderDefinition def, String kindId) {
        if (player == null || def == null || !def.includeFuguPotions() || !PotionSoftDep.available()) {
            return 0L;
        }
        long baseMinor = TraderPotionRules.baseBuyMinor(PotionSoftDep.priceCoins(kindId), scale());
        if (baseMinor < 1L) {
            return 0L;
        }
        int tier = tier(player, def.id());
        int discountBps = progression.discountBps(tier);
        int haggleBps = haggleDiscountBps(player, def.id());
        return TraderHaggleRules.applyFinalBuyPrice(
                baseMinor,
                0L,
                baseMinor,
                discountBps,
                haggleBps,
                haggleConfig.minOracleBuyBps(),
                haggleConfig.minFixedBuyBps());
    }

    /**
     * Quotes a FuguCooking utensil at 100% SINK list price. Unlike potions there is deliberately
     * <b>no tier discount and no AI haggle discount</b> (both 0%): the result is exactly {@code
     * priceCoins * 10^scale}, identical to the {@code /cook} shop price.
     */
    public long quoteFuguCookingMinor(Player player, TraderDefinition def, String utensilId) {
        if (player == null || def == null || !def.includeFuguCooking() || !CookingSoftDep.available()) {
            return 0L;
        }
        return TraderCookingRules.fixedBuyMinor(CookingSoftDep.priceCoins(utensilId), scale());
    }

    /** Pure quote helper for unit tests (fail-closed when Oracle price is missing). */
    static Optional<Long> quoteFixedPure(
            TraderProgression progression,
            TraderDefinition def,
            TraderItem item,
            int playerTier,
            Long oracleUnitMinor) {
        if (progression == null || def == null || item == null || item.minTier() > playerTier) {
            return Optional.empty();
        }
        int discountBps = progression.discountBps(playerTier);
        if (item.priceMinor() != null) {
            return Optional.of(priceMinor(0L, 1.0, item.priceMinor(), discountBps));
        }
        if (item.isBag() || oracleUnitMinor == null || oracleUnitMinor <= 0L) {
            return Optional.empty();
        }
        long oracleTotal = Math.multiplyExact(oracleUnitMinor, (long) Math.max(1, item.amount()));
        return Optional.of(priceMinor(oracleTotal, def.priceMultiplier(), null, discountBps));
    }

    public boolean matchesFixed(
            TraderQuote quote, long expectedMinor, long expectedVersion, String source) {
        if (quote == null || source == null || !quote.source().equals(source)) {
            return false;
        }
        if (quote.amountMinor() != expectedMinor) {
            return false;
        }
        return !source.startsWith("trader:oracle") || quote.oracleVersion() == expectedVersion;
    }

    /**
     * Fixed-trader price for world villager recipes. Fail-closed on missing Oracle quote.
     */
    public Optional<VillagerPricing.Quote> quote(
            AbstractVillager villager, Player player, MerchantRecipe recipe) {
        String id = keys.traderId(villager);
        if (id == null) {
            return Optional.empty();
        }
        TraderDefinition def = byId.get(id);
        if (def == null) {
            return Optional.empty();
        }
        TraderItem item = def.findItem(recipe.getResult());
        if (item == null) {
            return Optional.empty();
        }
        Optional<TraderQuote> quoted = quoteFixed(player, def, item);
        if (quoted.isEmpty()) {
            return Optional.empty();
        }
        TraderQuote q = quoted.get();
        VillagerVanillaAdjust.Snapshot snap =
                VillagerVanillaAdjust.snapshot(villager, player, recipe);
        return Optional.of(
                new VillagerPricing.Quote(
                        q.amountMinor(),
                        q.oracleVersion(),
                        q.source(),
                        item.targetId(),
                        1,
                        1,
                        q.factor(),
                        snap.uses(),
                        snap.maxUses(),
                        snap.soldOut(),
                        snap.specialPrice(),
                        snap.reputationScore()));
    }

    public boolean matches(
            VillagerPricing.Quote quote, long expectedMinor, long expectedVersion, String source) {
        if (!quote.source().equals(source)) {
            return false;
        }
        if (quote.amountMinor() != expectedMinor) {
            return false;
        }
        return !source.startsWith("trader:oracle") || quote.oracleVersion() == expectedVersion;
    }

    /** D-047 round-trip arbitrage guard across all fixed traders and items. */
    public record ArbitrageViolation(
            String traderId,
            String itemKey,
            long minBuyBatchMinor,
            long sellBatchMinor,
            int amount) {}

    public static List<ArbitrageViolation> validateNoArbitrage(
            Collection<TraderDefinition> definitions,
            TraderProgression progression,
            Function<Material, Long> oracleUnitMinorLookup,
            int enchantBaseMajor,
            int enchantCapMajor,
            int currencyScale,
            Logger logger) {
        return validateNoArbitrage(
                definitions,
                progression,
                oracleUnitMinorLookup,
                enchantBaseMajor,
                enchantCapMajor,
                currencyScale,
                TraderHaggleRules.HARD_MAX_DISCOUNT_BPS,
                TraderHaggleRules.HARD_MIN_ORACLE_BUY_BPS,
                TraderHaggleRules.HARD_MIN_FIXED_BUY_BPS,
                TraderHaggleRules.HARD_MIN_BASIC_ORACLE_BUY_BPS,
                logger);
    }

    public static List<ArbitrageViolation> validateNoArbitrage(
            Collection<TraderDefinition> definitions,
            TraderProgression progression,
            Function<Material, Long> oracleUnitMinorLookup,
            int enchantBaseMajor,
            int enchantCapMajor,
            int currencyScale,
            int maxHaggleDiscountBps,
            int minOracleBuyBps,
            int minFixedBuyBps,
            Logger logger) {
        return validateNoArbitrage(
                definitions,
                progression,
                oracleUnitMinorLookup,
                enchantBaseMajor,
                enchantCapMajor,
                currencyScale,
                maxHaggleDiscountBps,
                minOracleBuyBps,
                minFixedBuyBps,
                0,
                logger);
    }

    public static List<ArbitrageViolation> validateNoArbitrage(
            Collection<TraderDefinition> definitions,
            TraderProgression progression,
            Function<Material, Long> oracleUnitMinorLookup,
            int enchantBaseMajor,
            int enchantCapMajor,
            int currencyScale,
            int maxHaggleDiscountBps,
            int minOracleBuyBps,
            int minFixedBuyBps,
            int minBasicOracleBuyBps,
            Logger logger) {
        List<ArbitrageViolation> violations = new ArrayList<>();
        if (definitions == null || progression == null) {
            return violations;
        }
        int maxTierDiscountBps = progression.discountBps(progression.discountBps().size() - 1);
        int safeHaggleMax = Math.max(0, Math.min(TraderHaggleRules.HARD_MAX_DISCOUNT_BPS, maxHaggleDiscountBps));
        for (TraderDefinition def : definitions) {
            for (TraderItem item : def.items()) {
                if (item.isBag()) {
                    if (item.priceMinor() != null) {
                        long fixedBase = Math.max(1L, item.priceMinor());
                        long minBuy =
                                TraderHaggleRules.applyFinalBuyPrice(
                                        fixedBase,
                                        0L,
                                        fixedBase,
                                        maxTierDiscountBps,
                                        safeHaggleMax,
                                        minOracleBuyBps,
                                        minFixedBuyBps);
                        long sell = TraderBuybackMath.listedSellMinor(
                                item.priceMinor(), progression.sellRateBps());
                        if (minBuy <= sell) {
                            ArbitrageViolation v =
                                    new ArbitrageViolation(def.id(), item.key(), minBuy, sell, 1);
                            violations.add(v);
                            if (logger != null) {
                                logger.warning(formatArbitrageWarning(v));
                            }
                        }
                    }
                    continue;
                }
                Long oracleUnit =
                        oracleUnitMinorLookup == null
                                ? null
                                : oracleUnitMinorLookup.apply(item.material());
                if (oracleUnit == null || oracleUnit <= 0L) {
                    continue;
                }
                int amt = Math.max(1, item.amount());
                long oracleTotal = Math.multiplyExact(oracleUnit, (long) amt);
                long enchantBonus =
                        itemEnchantBonusMinor(
                                item, enchantBaseMajor, enchantCapMajor, currencyScale);
                long enchantBonusBatch = VillagerPricing.safeMultiply(enchantBonus, amt);
                long oracleFloorBase = VillagerPricing.safeAdd(oracleTotal, enchantBonusBatch);
                long minBuyBatch;
                boolean materialFloor = minBasicOracleBuyBps > 0 && usesCraftMaterialOracleFloor(item);
                if (item.priceMinor() != null) {
                    long fixedBase = Math.max(1L, item.priceMinor());
                    minBuyBatch =
                            applyFixedPriceWithOracleEnchantFloor(
                                    fixedBase,
                                    oracleTotal,
                                    enchantBonusBatch,
                                    fixedBase,
                                    maxTierDiscountBps,
                                    safeHaggleMax,
                                    minOracleBuyBps,
                                    minFixedBuyBps,
                                    materialFloor,
                                    minBasicOracleBuyBps);
                } else {
                    long baseBuy =
                            Math.max(1L, (long) Math.ceil(oracleFloorBase * def.priceMultiplier()));
                    minBuyBatch =
                            applyFixedPriceWithOracleEnchantFloor(
                                    baseBuy,
                                    oracleTotal,
                                    enchantBonusBatch,
                                    0L,
                                    maxTierDiscountBps,
                                    safeHaggleMax,
                                    minOracleBuyBps,
                                    minFixedBuyBps,
                                    materialFloor,
                                    minBasicOracleBuyBps);
                }
                long unitSell = sellMinor(oracleUnit, progression.sellRateBps());
                long sellBatch = TraderBuybackMath.totalSellMinor(unitSell, amt, enchantBonus);
                if (minBuyBatch <= sellBatch) {
                    ArbitrageViolation v =
                            new ArbitrageViolation(
                                    def.id(), item.key(), minBuyBatch, sellBatch, amt);
                    violations.add(v);
                    if (logger != null) {
                        logger.warning(formatArbitrageWarning(v));
                    }
                }
            }
        }
        return List.copyOf(violations);
    }

    private static final java.util.Set<Material> CRAFT_MATERIAL_FLOOR_MATERIALS =
            java.util.Set.of(
                    Material.DIAMOND,
                    Material.RAW_GOLD,
                    Material.RAW_IRON,
                    Material.RAW_COPPER,
                    Material.GOLD_INGOT,
                    Material.IRON_INGOT,
                    Material.COPPER_INGOT,
                    Material.LEATHER,
                    Material.STRING,
                    Material.NETHERITE_INGOT,
                    Material.NETHERITE_SCRAP,
                    Material.ANCIENT_DEBRIS,
                    Material.TURTLE_SCUTE,
                    Material.BREEZE_ROD,
                    Material.HEAVY_CORE,
                    Material.STICK,
                    Material.COBBLESTONE,
                    Material.COBBLED_DEEPSLATE,
                    Material.BLACKSTONE,
                    Material.OAK_PLANKS,
                    Material.SPRUCE_PLANKS,
                    Material.BIRCH_PLANKS,
                    Material.JUNGLE_PLANKS,
                    Material.ACACIA_PLANKS,
                    Material.DARK_OAK_PLANKS,
                    Material.MANGROVE_PLANKS,
                    Material.CHERRY_PLANKS,
                    Material.BAMBOO_PLANKS,
                    Material.CRIMSON_PLANKS,
                    Material.WARPED_PLANKS);

    /**
     * Returns {@code true} when {@code item} is subject to the anti-craft-arbitrage Oracle buy
     * floor ({@code minBasicOracleBuyBps}, default 1.06x) — covering both {@code basic: true}
     * bulk items and non-basic gear crafting raw materials such as {@code DIAMOND} and {@code
     * RAW_GOLD} without altering daily purchase limits.
     */
    static boolean usesCraftMaterialOracleFloor(TraderItem item) {
        if (item == null || item.isBag() || item.material() == null) {
            return false;
        }
        return item.basic() || CRAFT_MATERIAL_FLOOR_MATERIALS.contains(item.material());
    }

    static long applyFixedPriceWithOracleEnchantFloor(
            long baseBuyMinor,
            long oracleTotalMinor,
            long enchantBonusBatchMinor,
            long fixedBaseMinor,
            int tierDiscountBps,
            int haggleDiscountBps,
            int minOracleBuyBps,
            int minFixedBuyBps) {
        return applyFixedPriceWithOracleEnchantFloor(
                baseBuyMinor,
                oracleTotalMinor,
                enchantBonusBatchMinor,
                fixedBaseMinor,
                tierDiscountBps,
                haggleDiscountBps,
                minOracleBuyBps,
                minFixedBuyBps,
                false,
                TraderHaggleRules.HARD_MIN_BASIC_ORACLE_BUY_BPS);
    }

    static long applyFixedPriceWithOracleEnchantFloor(
            long baseBuyMinor,
            long oracleTotalMinor,
            long enchantBonusBatchMinor,
            long fixedBaseMinor,
            int tierDiscountBps,
            int haggleDiscountBps,
            int minOracleBuyBps,
            int minFixedBuyBps,
            boolean basic,
            int minBasicOracleBuyBps) {
        long baseFloor =
                TraderHaggleRules.applyFinalBuyPrice(
                        baseBuyMinor,
                        0L,
                        fixedBaseMinor,
                        tierDiscountBps,
                        haggleDiscountBps,
                        minOracleBuyBps,
                        minFixedBuyBps);
        if (oracleTotalMinor <= 0L && enchantBonusBatchMinor <= 0L) {
            return baseFloor;
        }
        int safeOracleFloorBps =
                Math.max(
                        TraderHaggleRules.HARD_MIN_ORACLE_BUY_BPS,
                        Math.min(10_000, minOracleBuyBps));
        long oraclePortionFloor =
                oracleTotalMinor > 0L
                        ? (long) Math.ceil(oracleTotalMinor * (safeOracleFloorBps / 10_000.0))
                        : 0L;
        long oracleEnchantFloor =
                VillagerPricing.safeAdd(oraclePortionFloor, Math.max(0L, enchantBonusBatchMinor));
        long result = Math.max(baseFloor, oracleEnchantFloor);
        if (basic && minBasicOracleBuyBps > 0 && oracleTotalMinor > 0L) {
            int safeBasicFloorBps =
                    Math.max(
                            TraderHaggleRules.HARD_MIN_BASIC_ORACLE_BUY_BPS,
                            Math.min(15_000, minBasicOracleBuyBps));
            long basicOraclePortion =
                    (long) Math.ceil(oracleTotalMinor * (safeBasicFloorBps / 10_000.0));
            long basicFloor =
                    Math.min(
                            Math.max(1L, baseBuyMinor),
                            VillagerPricing.safeAdd(
                                    basicOraclePortion, Math.max(0L, enchantBonusBatchMinor)));
            result = Math.max(result, basicFloor);
        }
        return result;
    }

    private static long itemEnchantBonusMinor(
            TraderItem item, int enchantBaseMajor, int enchantCapMajor, int scale) {
        if (item == null
                || item.isBag()
                || item.enchantment() == null
                || EnchantBridgeContract.isCurseKey(item.enchantment())) {
            return 0L;
        }
        return TraderBuybackMath.enchantBonusMinor(
                new int[] {Math.max(1, item.enchantmentLevel())},
                enchantBaseMajor,
                enchantCapMajor,
                scale);
    }

    private static String formatArbitrageWarning(ArbitrageViolation v) {
        return "D-047 arbitrage risk trader="
                + v.traderId()
                + " item="
                + v.itemKey()
                + " minBuyBatch="
                + v.minBuyBatchMinor()
                + " <= sellBatch="
                + v.sellBatchMinor();
    }

    /** Explicit price wins, otherwise ceil(Oracle total × multiplier), then tier discount. */
    static long priceMinor(
            long oracleTotalMinor, double multiplier, Long explicitPrice, int discountBps) {
        long base =
                explicitPrice != null
                        ? Math.max(1L, explicitPrice)
                        : Math.max(1L, (long) Math.ceil(oracleTotalMinor * multiplier));
        int discount = Math.max(0, Math.min(10_000, discountBps));
        return Math.max(1L, (long) Math.ceil(base * (10_000 - discount) / 10_000.0));
    }

    static long priceMinor(long oracleTotalMinor, double multiplier, Long explicitPrice) {
        return priceMinor(oracleTotalMinor, multiplier, explicitPrice, 0);
    }

    private TraderStateService state() {
        if (stateService == null) {
            stateService = Bukkit.getServicesManager().load(TraderStateService.class);
        }
        return stateService;
    }

    private static TraderDefinition parseTrader(
            String id,
            ConfigurationSection sec,
            VillagerPricing pricing,
            Logger logger) {
        String name = sec.getString("name", id);
        String genre = sec.getString("genre", id);
        String profession = sec.getString("profession", "NITWIT");
        String type = sec.getString("type", "PLAINS");
        String model = sec.getString("model", "");
        double multiplier = sec.getDouble("price-multiplier", 1.0);
        if (!Double.isFinite(multiplier) || multiplier <= 0.0) {
            throw new IllegalArgumentException("price-multiplier must be positive");
        }
        boolean buybackAll = sec.getBoolean("buyback-all", false);
        boolean includeFuguPotions = sec.getBoolean("include-fugu-potions", false);
        boolean includeFuguCooking = sec.getBoolean("include-fugu-cooking", false);
        List<Map<?, ?>> rawItems = sec.getMapList("items");
        if (rawItems.isEmpty()) {
            throw new IllegalArgumentException("items is empty");
        }
        List<TraderItem> items = new ArrayList<>();
        for (Map<?, ?> raw : rawItems) {
            TraderItem item = parseItem(id, raw, logger);
            if (item == null) {
                continue;
            }
            if (!item.isBag()
                    && pricing != null
                    && item.priceMinor() == null
                    && "fallback".equals(pricing.valueOfUnit(item.material()).source())) {
                logger.warning(
                        "trader "
                                + id
                                + " item "
                                + item.material()
                                + " has no Oracle quote; add price-minor");
            }
            items.add(item);
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("no valid items");
        }
        List<TraderBuyback> buyback = new ArrayList<>();
        java.util.Set<Material> buybackSeen = new java.util.LinkedHashSet<>();
        for (Map<?, ?> raw : sec.getMapList("buyback")) {
            TraderBuyback entry = parseBuyback(id, raw, logger);
            if (entry == null || !buybackSeen.add(entry.material())) {
                continue;
            }
            if (pricing != null
                    && entry.priceMinor() == null
                    && "fallback".equals(pricing.valueOfUnit(entry.material()).source())) {
                logger.warning(
                        "trader "
                                + id
                                + " buyback "
                                + entry.material()
                                + " has no Oracle quote; add price-minor");
            }
            buyback.add(entry);
        }
        List<TraderDelivery> deliveries = new ArrayList<>();
        List<Map<?, ?>> rawDeliveries = sec.getMapList("deliveries");
        for (int i = 0; i < rawDeliveries.size(); i++) {
            TraderDelivery delivery = parseDelivery(id, i, rawDeliveries.get(i), logger);
            if (delivery != null) {
                deliveries.add(delivery);
            }
        }
        return new TraderDefinition(
                id.toLowerCase(Locale.ROOT),
                name,
                genre,
                profession,
                type,
                model,
                multiplier,
                buybackAll,
                includeFuguPotions,
                includeFuguCooking,
                List.copyOf(items),
                List.copyOf(buyback),
                List.copyOf(deliveries));
    }

    private static TraderItem parseItem(
            String traderId, Map<?, ?> raw, Logger logger) {
        String materialName = string(raw.get("material"));
        if (materialName == null) {
            logger.warning("trader " + traderId + " item without material");
            return null;
        }
        Material material = Material.matchMaterial(materialName.trim());
        if (material == null || material == Material.AIR) {
            logger.warning("trader " + traderId + " has unknown material " + materialName);
            return null;
        }
        int amount = Math.max(1, number(raw.get("amount"), 1));
        int stock = Math.max(1, number(raw.get("stock"), 8));
        Long priceMinor = longOrNull(raw.get("price-minor"));
        if (priceMinor != null && priceMinor <= 0L) {
            logger.warning(
                    "trader "
                            + traderId
                            + " item "
                            + material.name()
                            + " has non-positive price-minor "
                            + priceMinor);
            return null;
        }
        String potionType = string(raw.get("potion-type"));
        if (potionType != null) {
            try {
                PotionType.valueOf(potionType.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                logger.warning(
                        "trader " + traderId + " has unknown potion-type " + potionType);
                potionType = null;
            }
        }
        String enchantment = string(raw.get("enchantment"));
        int level = Math.max(1, number(raw.get("level"), 1));
        int minTier = Math.max(0, number(raw.get("min-tier"), 0));
        boolean basic = bool(raw.get("basic"), false);
        String special = string(raw.get("special"));
        String bagRarity = string(raw.get("bag-rarity"));
        return new TraderItem(
                material,
                amount,
                stock,
                priceMinor,
                potionType,
                enchantment,
                level,
                minTier,
                basic,
                special,
                bagRarity);
    }

    private static TraderBuyback parseBuyback(
            String traderId, Map<?, ?> raw, Logger logger) {
        String materialName = string(raw.get("material"));
        if (materialName == null) {
            logger.warning("trader " + traderId + " buyback without material");
            return null;
        }
        Material material = Material.matchMaterial(materialName.trim());
        if (material == null || material == Material.AIR) {
            logger.warning(
                    "trader " + traderId + " buyback has unknown material " + materialName);
            return null;
        }
        return new TraderBuyback(material, longOrNull(raw.get("price-minor")));
    }

    private static TraderDelivery parseDelivery(
            String traderId, int index, Map<?, ?> raw, Logger logger) {
        String key = string(raw.get("key"));
        if (key == null) {
            key = "delivery-" + index;
        }
        List<Map<?, ?>> rawRequire = mapList(raw.get("require"));
        List<TraderRequirement> require = new ArrayList<>();
        for (Map<?, ?> req : rawRequire) {
            String materialName = string(req.get("material"));
            Material material =
                    materialName == null ? null : Material.matchMaterial(materialName.trim());
            if (material == null || material == Material.AIR) {
                logger.warning(
                        "trader " + traderId + " delivery " + key + " has unknown material");
                continue;
            }
            require.add(new TraderRequirement(material, Math.max(1, number(req.get("amount"), 1))));
        }
        if (require.isEmpty()) {
            return null;
        }
        Long parsedCoins = longOrNull(raw.get("coins-minor"));
        long coins = parsedCoins == null ? 0L : Math.max(0L, parsedCoins);
        int rep = Math.max(0, number(raw.get("rep"), 0));
        List<TraderDeliveryBonus> bonuses = new ArrayList<>();
        for (Map<?, ?> bonusRaw : mapList(raw.get("tier-bonus"))) {
            int minTier = Math.max(0, number(bonusRaw.get("min-tier"), 0));
            int multiplier = Math.max(0, number(bonusRaw.get("coins-multiplier-bps"), 10_000));
            int repBonus = Math.max(0, number(bonusRaw.get("rep-bonus"), 0));
            TraderItem item = null;
            Object itemRaw = bonusRaw.get("item");
            if (itemRaw instanceof Map<?, ?> itemMap) {
                item = parseItem(traderId, itemMap, logger);
            }
            bonuses.add(new TraderDeliveryBonus(minTier, multiplier, repBonus, item));
        }
        return new TraderDelivery(key, require, coins, rep, bonuses);
    }

    private static List<Map<?, ?>> mapList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<?, ?>> out = new ArrayList<>();
        for (Object value : list) {
            if (value instanceof Map<?, ?> map) {
                out.add(map);
            }
        }
        return out;
    }

    private static String string(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value != null) {
            return Boolean.parseBoolean(String.valueOf(value).trim());
        }
        return fallback;
    }

    private static int number(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return fallback;
    }

    private static Long longOrNull(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return null;
    }
}
