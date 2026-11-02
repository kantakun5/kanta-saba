package dev.fugu.villager;

import dev.fugu.api.trader.TraderStateService;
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

/** Loads the fixed trader line-ups, reputation rules, and daily deliveries. */
public final class TraderCatalog {
    private final JavaPlugin plugin;
    private final VillagerPricing pricing;
    private final TraderKeys keys;
    private final File file;
    private final Map<String, TraderDefinition> byId = new LinkedHashMap<>();
    private TraderProgression progression = TraderProgression.defaults();
    private TraderStateService stateService;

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
        return Optional.ofNullable(byId.get(id.toLowerCase(Locale.ROOT)));
    }

    public TraderProgression progression() {
        return progression;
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

    public int reputation(Player player, String traderId) {
        TraderStateService state = state();
        if (state == null) {
            return 0;
        }
        return state.get(new PlayerId(player.getUniqueId().toString()), traderId).reputation();
    }

    public int tier(Player player, String traderId) {
        return progression.tier(reputation(player, traderId));
    }

    public int purchaseLimit(int tier) {
        return progression.purchaseLimit(tier);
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

    /** Unit sell quote for one buyback material. Empty when no usable price exists. */
    public Optional<SellQuote> sellQuote(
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

    /**
     * Fixed-trader price. Explicit {@code price-minor} wins; otherwise Oracle total × multiplier.
     * Applies the reputation discount and hides items above the player's tier.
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
        int tier = tier(player, id);
        if (item.minTier() > tier) {
            return Optional.empty();
        }
        int discountBps = progression.discountBps(tier);
        VillagerVanillaAdjust.Snapshot snap =
                VillagerVanillaAdjust.snapshot(villager, player, recipe);
        long amount;
        long version;
        String source;
        double factor;
        if (item.priceMinor() != null) {
            amount = priceMinor(0L, 1.0, item.priceMinor(), discountBps);
            version = 0L;
            source = "trader+t" + tier;
            factor = 1.0;
        } else {
            VillagerPricing.ValueRecv base = pricing.valueOf(recipe.getResult());
            if ("fallback".equals(base.source())) {
                return Optional.empty();
            }
            amount = priceMinor(base.totalMinor(), def.priceMultiplier(), null, discountBps);
            version = base.oracleVersion();
            source = "trader:" + base.source() + "+t" + tier;
            factor = def.priceMultiplier();
        }
        return Optional.of(
                new VillagerPricing.Quote(
                        amount,
                        version,
                        source,
                        item.targetId(),
                        1,
                        1,
                        factor,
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
            if (pricing != null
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
        return new TraderItem(
                material, amount, stock, priceMinor, potionType, enchantment, level, minTier);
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
        long coins = Math.max(0L, longOrNull(raw.get("coins-minor")) == null
                ? 0L
                : longOrNull(raw.get("coins-minor")));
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
