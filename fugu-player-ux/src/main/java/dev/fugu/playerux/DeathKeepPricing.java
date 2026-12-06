package dev.fugu.playerux;

import dev.fugu.api.economy.PriceOracleService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToLongFunction;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Oracle-based item valuation for death keep (D-035, B-133). */
public final class DeathKeepPricing {
    public static final long DEFAULT_FALLBACK_MINOR = 10_000L;
    public static final int DEFAULT_ENCHANT_BONUS_BASE_MAJOR = 45;
    public static final int DEFAULT_ENCHANT_BONUS_CAP_MAJOR = 2000;
    public static final Map<String, Integer> DEFAULT_AFFIX_BONUS_MAJOR =
            Map.of(
                    "common", 50,
                    "uncommon", 150,
                    "rare", 400,
                    "epic", 1200,
                    "legendary", 3000);

    static final NamespacedKey TRUE_LEVEL_KEY = NamespacedKey.fromString("fugu:enchant_true_level");
    static final NamespacedKey TRUE_KEY_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    static final NamespacedKey AFFIX_RARITY_KEY = NamespacedKey.fromString("fugucrafting:affix_rarity");
    private static final String ENCHANT_TRUE_PREFIX = "enchant_true_";

    public record ItemQuote(
            String targetId,
            long unitMinor,
            long totalMinor,
            long oracleVersion,
            String source,
            boolean valid) {
        public ItemQuote(
                String targetId,
                long unitMinor,
                long totalMinor,
                long oracleVersion,
                String source) {
            this(targetId, unitMinor, totalMinor, oracleVersion, source, totalMinor > 0L);
        }
    }

    public record SelectionQuote(
            long totalMinor,
            long oracleVersion,
            int itemCount,
            int freeCoveredCount,
            boolean allCoveredByFreeSlots,
            boolean valuationValid) {
        public SelectionQuote(long totalMinor, long oracleVersion, int itemCount) {
            this(totalMinor, oracleVersion, itemCount, 0, false, totalMinor > 0L || itemCount == 0);
        }

        public SelectionQuote(
                long totalMinor,
                long oracleVersion,
                int itemCount,
                int freeCoveredCount,
                boolean allCoveredByFreeSlots) {
            this(totalMinor, oracleVersion, itemCount, freeCoveredCount, allCoveredByFreeSlots, true);
        }
    }

    interface BagPort {
        boolean isBag(ItemStack stack);

        long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit);
    }

    private static final BagPort DEFAULT_BAG_PORT = new BagPort() {
        @Override
        public boolean isBag(ItemStack stack) {
            return BagSoftDep.available() && BagSoftDep.isBag(stack);
        }

        @Override
        public long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) {
            return BagSoftDep.contentsValueMinor(bag, quoteUnit);
        }
    };

    private final int scale;
    private final long fallbackMinor;
    private final double keepRate;
    private final int enchantBonusBaseMajor;
    private final int enchantBonusCapMajor;
    private final Map<String, Integer> affixBonusMajor;
    private final DeathKeepUpgradeConfig upgradeConfig;
    private final BagPort bagPort;

    public DeathKeepPricing(JavaPlugin plugin) {
        this(plugin, DeathKeepUpgradeConfig.from(plugin.getConfig().getConfigurationSection("deathkeep-upgrades")));
    }

    public DeathKeepPricing(JavaPlugin plugin, DeathKeepUpgradeConfig upgradeConfig) {
        this(
                plugin.getConfig().getInt("currency-scale", 2),
                plugin.getConfig().getLong("deathkeep-fallback-minor", DEFAULT_FALLBACK_MINOR),
                plugin.getConfig().getDouble("deathkeep-rate", 0.8d),
                plugin.getConfig().getInt("deathkeep-enchant-bonus-base", DEFAULT_ENCHANT_BONUS_BASE_MAJOR),
                plugin.getConfig().getInt("deathkeep-enchant-bonus-cap-major", DEFAULT_ENCHANT_BONUS_CAP_MAJOR),
                readAffixBonuses(plugin.getConfig().getConfigurationSection("deathkeep-affix-bonus-major")),
                upgradeConfig);
    }

    DeathKeepPricing(int scale, long fallbackMinor, double keepRate) {
        this(
                scale,
                fallbackMinor,
                keepRate,
                DEFAULT_ENCHANT_BONUS_BASE_MAJOR,
                DEFAULT_ENCHANT_BONUS_CAP_MAJOR,
                DEFAULT_AFFIX_BONUS_MAJOR,
                DeathKeepUpgradeConfig.defaults());
    }

    DeathKeepPricing(
            int scale,
            long fallbackMinor,
            double keepRate,
            int enchantBonusBaseMajor,
            int enchantBonusCapMajor,
            Map<String, Integer> affixBonusMajor,
            DeathKeepUpgradeConfig upgradeConfig) {
        this(scale, fallbackMinor, keepRate, enchantBonusBaseMajor, enchantBonusCapMajor, affixBonusMajor, upgradeConfig, null);
    }

    DeathKeepPricing(
            int scale,
            long fallbackMinor,
            double keepRate,
            int enchantBonusBaseMajor,
            int enchantBonusCapMajor,
            Map<String, Integer> affixBonusMajor,
            DeathKeepUpgradeConfig upgradeConfig,
            BagPort bagPort) {
        this.scale = Math.max(0, scale);
        this.fallbackMinor = Math.max(1L, fallbackMinor);
        this.keepRate = Double.isFinite(keepRate) ? Math.max(0.0d, Math.min(1.0d, keepRate)) : 0.8d;
        this.enchantBonusBaseMajor = Math.max(0, enchantBonusBaseMajor);
        this.enchantBonusCapMajor = enchantBonusCapMajor;
        this.affixBonusMajor = normalizeAffixMap(affixBonusMajor);
        this.upgradeConfig = upgradeConfig == null ? DeathKeepUpgradeConfig.defaults() : upgradeConfig;
        this.bagPort = bagPort == null ? DEFAULT_BAG_PORT : bagPort;
    }

    private static Map<String, Integer> readAffixBonuses(ConfigurationSection section) {
        if (section == null) {
            return DEFAULT_AFFIX_BONUS_MAJOR;
        }
        Map<String, Integer> map = new LinkedHashMap<>(DEFAULT_AFFIX_BONUS_MAJOR);
        for (String key : section.getKeys(false)) {
            map.put(key.trim().toLowerCase(Locale.ROOT), Math.max(0, section.getInt(key, map.getOrDefault(key, 0))));
        }
        return Map.copyOf(map);
    }

    private static Map<String, Integer> normalizeAffixMap(Map<String, Integer> input) {
        if (input == null || input.isEmpty()) {
            return DEFAULT_AFFIX_BONUS_MAJOR;
        }
        Map<String, Integer> map = new LinkedHashMap<>(DEFAULT_AFFIX_BONUS_MAJOR);
        for (var e : input.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                map.put(e.getKey().trim().toLowerCase(Locale.ROOT), Math.max(0, e.getValue()));
            }
        }
        return Map.copyOf(map);
    }

    public ItemQuote quoteItem(ItemStack stack) {
        if (isEmpty(stack)) {
            return new ItemQuote("minecraft:air", 0L, 0L, 0L, "empty", true);
        }
        String targetId = stack.getType().getKey().toString();
        long baseUnit = fallbackMinor;
        String source = "fallback";
        long version = 0L;
        boolean oracleInvalid = false;
        PriceOracleService oracle = loadOracle();
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                double oraclePrice = q.get().price();
                if (!Double.isFinite(oraclePrice) || oraclePrice <= 0.0d) {
                    oracleInvalid = true;
                    baseUnit = 0L;
                } else {
                    baseUnit = majorToMinor(oraclePrice);
                }
                source = "oracle";
                version = q.get().version();
            }
        }
        long bonusUnit = saturatingAdd(enchantBonusMinor(stack), affixBonusMinor(stack));
        long unit = saturatingAdd(baseUnit, bonusUnit);
        long total = safeMultiply(unit, stack.getAmount());
        if (bagPort.isBag(stack)) {
            AtomicBoolean bagContentInvalid = new AtomicBoolean(false);
            long contents = bagPort.contentsValueMinor(stack, proto -> quoteUnitForBag(proto, bagContentInvalid));
            if (bagContentInvalid.get()) {
                oracleInvalid = true;
            }
            total = saturatingAdd(total, contents);
            if (!"oracle".equals(source)) {
                source = "bag+fallback";
            } else {
                source = "oracle+bag";
            }
        }
        boolean valid = !oracleInvalid && total > 0L;
        return new ItemQuote(targetId, unit, total, version, source, valid);
    }

    private long quoteUnitForBag(ItemStack stack, AtomicBoolean invalidFlag) {
        if (isEmpty(stack)) {
            return 0L;
        }
        String targetId = stack.getType().getKey().toString();
        long baseUnit = fallbackMinor;
        boolean oracleInvalid = false;
        PriceOracleService oracle = loadOracle();
        if (oracle != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                double oraclePrice = q.get().price();
                if (!Double.isFinite(oraclePrice) || oraclePrice <= 0.0d) {
                    oracleInvalid = true;
                    baseUnit = 0L;
                } else {
                    baseUnit = majorToMinor(oraclePrice);
                }
            }
        }
        long bonusUnit = saturatingAdd(enchantBonusMinor(stack), affixBonusMinor(stack));
        long unit = saturatingAdd(baseUnit, bonusUnit);
        if ((oracleInvalid || unit <= 0L) && invalidFlag != null) {
            invalidFlag.set(true);
        }
        return unit;
    }

    private static PriceOracleService loadOracle() {
        var server = Bukkit.getServer();
        if (server == null || server.getServicesManager() == null) {
            return null;
        }
        return server.getServicesManager().load(PriceOracleService.class);
    }

    long enchantBonusMinor(ItemStack stack) {
        if (enchantBonusBaseMajor <= 0 || isEmpty(stack)) {
            return 0L;
        }
        Map<String, Integer> levels = extractEnchantLevels(stack);
        if (levels.isEmpty()) {
            return 0L;
        }
        long major = 0L;
        for (int lv : levels.values()) {
            if (lv <= 0) {
                continue;
            }
            long perEnchant = Math.round(enchantBonusBaseMajor * Math.sqrt(lv));
            major = saturatingAdd(major, perEnchant);
        }
        if (enchantBonusCapMajor >= 0 && major > enchantBonusCapMajor) {
            major = enchantBonusCapMajor;
        }
        if (major <= 0L) {
            return 0L;
        }
        return safeMultiply(major, pow10(scale));
    }

    long affixBonusMinor(ItemStack stack) {
        if (isEmpty(stack) || AFFIX_RARITY_KEY == null) {
            return 0L;
        }
        try {
            if (!stack.hasItemMeta()) {
                return 0L;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return 0L;
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc == null) {
                return 0L;
            }
            String rarity = pdc.get(AFFIX_RARITY_KEY, PersistentDataType.STRING);
            if (rarity == null || rarity.isBlank()) {
                return 0L;
            }
            int major = affixBonusMajor.getOrDefault(rarity.trim().toLowerCase(Locale.ROOT), 0);
            if (major <= 0) {
                return 0L;
            }
            return safeMultiply(major, pow10(scale));
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    static Map<String, Integer> extractEnchantLevels(ItemStack stack) {
        Map<String, Integer> levels = new LinkedHashMap<>();
        if (stack == null || stack.getType().isAir()) {
            return levels;
        }
        try {
            Map<Enchantment, Integer> direct = stack.getEnchantments();
            if (direct != null) {
                for (var entry : direct.entrySet()) {
                    mergeEnchant(levels, entry.getKey(), entry.getValue());
                }
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (!stack.hasItemMeta()) {
                return levels;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return levels;
            }
            Map<Enchantment, Integer> metaEnchants = meta.getEnchants();
            if (metaEnchants != null) {
                for (var entry : metaEnchants.entrySet()) {
                    mergeEnchant(levels, entry.getKey(), entry.getValue());
                }
            }
            if (meta instanceof EnchantmentStorageMeta storage) {
                Map<Enchantment, Integer> stored = storage.getStoredEnchants();
                if (stored != null) {
                    for (var entry : stored.entrySet()) {
                        mergeEnchant(levels, entry.getKey(), entry.getValue());
                    }
                }
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc != null) {
                for (NamespacedKey key : pdc.getKeys()) {
                    if (key == null || !"fugu".equals(key.getNamespace())) {
                        continue;
                    }
                    String k = key.getKey();
                    if (!k.startsWith(ENCHANT_TRUE_PREFIX)
                            || "enchant_true_level".equals(k)
                            || "enchant_true_key".equals(k)) {
                        continue;
                    }
                    Integer lv = pdc.get(key, PersistentDataType.INTEGER);
                    if (lv != null && lv > 0) {
                        String canonical = k.substring(ENCHANT_TRUE_PREFIX.length()).toLowerCase(Locale.ROOT);
                        if (!canonical.isBlank()) {
                            levels.merge(canonical, lv, Math::max);
                        }
                    }
                }
                if (TRUE_LEVEL_KEY != null && TRUE_KEY_KEY != null) {
                    Integer legacyLevel = pdc.get(TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
                    String legacyKey = pdc.get(TRUE_KEY_KEY, PersistentDataType.STRING);
                    if (legacyLevel != null && legacyLevel > 0 && legacyKey != null && !legacyKey.isBlank()) {
                        String canonical = normalizeEnchantKey(legacyKey);
                        if (!canonical.isBlank()) {
                            levels.merge(canonical, legacyLevel, Math::max);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return levels;
    }

    private static void mergeEnchant(Map<String, Integer> levels, Enchantment enchantment, Integer level) {
        if (enchantment == null || level == null || level <= 0) {
            return;
        }
        NamespacedKey key = enchantment.getKey();
        if (key == null) {
            return;
        }
        String canonical = normalizeEnchantKey(key.getKey());
        if (!canonical.isBlank()) {
            levels.merge(canonical, level, Math::max);
        }
    }

    static String normalizeEnchantKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        if (colon >= 0) {
            String ns = trimmed.substring(0, colon);
            String path = trimmed.substring(colon + 1);
            trimmed = "minecraft".equals(ns) ? path : ns + ":" + path;
        }
        return trimmed;
    }

    public SelectionQuote quoteSelection(List<ItemStack> selected) {
        return quoteSelection(selected, DeathKeepUpgradeProfile.EMPTY);
    }

    public SelectionQuote quoteSelection(List<ItemStack> selected, DeathKeepUpgradeProfile profile) {
        if (selected == null || selected.isEmpty()) {
            return new SelectionQuote(0L, 0L, 0, 0, false, true);
        }
        List<Long> itemValues = new ArrayList<>();
        long maxVersion = 0L;
        boolean valuationValid = true;
        for (ItemStack stack : selected) {
            if (isEmpty(stack)) {
                continue;
            }
            ItemQuote q = quoteItem(stack);
            if (!q.valid() || q.totalMinor() <= 0L) {
                valuationValid = false;
            }
            itemValues.add(q.totalMinor());
            maxVersion = Math.max(maxVersion, q.oracleVersion());
        }
        int count = itemValues.size();
        if (count == 0) {
            return new SelectionQuote(0L, 0L, 0, 0, false, true);
        }
        DeathKeepUpgradeProfile safeProfile = profile == null ? DeathKeepUpgradeProfile.EMPTY : profile;
        int freeSlots = upgradeConfig.freeSlotCount(safeProfile.freeSlotsLevel());
        int freeCovered = Math.min(freeSlots, count);
        boolean allCovered = valuationValid && freeCovered >= count;
        if (allCovered) {
            return new SelectionQuote(0L, maxVersion, count, freeCovered, true, true);
        }
        itemValues.sort(Comparator.reverseOrder());
        long chargeableTotal = 0L;
        for (int i = freeCovered; i < count; i++) {
            chargeableTotal = saturatingAdd(chargeableTotal, itemValues.get(i));
        }
        double effectiveRate = effectiveKeepRate(safeProfile);
        return new SelectionQuote(
                keepFee(chargeableTotal, effectiveRate),
                maxVersion,
                count,
                freeCovered,
                false,
                valuationValid);
    }

    /** Returns the indices (within {@code items}) covered by the player's free-slot upgrade. */
    public Set<Integer> freeCoveredIndices(
            List<ItemStack> items, Set<Integer> selectedIndices, DeathKeepUpgradeProfile profile) {
        if (items == null || selectedIndices == null || selectedIndices.isEmpty() || profile == null) {
            return Set.of();
        }
        int freeSlots = upgradeConfig.freeSlotCount(profile.freeSlotsLevel());
        if (freeSlots <= 0) {
            return Set.of();
        }
        record Candidate(int index, long totalMinor) {}
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (!selectedIndices.contains(i)) {
                continue;
            }
            ItemStack stack = items.get(i);
            if (isEmpty(stack)) {
                continue;
            }
            candidates.add(new Candidate(i, quoteItem(stack).totalMinor()));
        }
        candidates.sort(Comparator.comparingLong(Candidate::totalMinor).reversed().thenComparingInt(Candidate::index));
        Set<Integer> covered = new LinkedHashSet<>();
        int limit = Math.min(freeSlots, candidates.size());
        for (int i = 0; i < limit; i++) {
            covered.add(candidates.get(i).index());
        }
        return Set.copyOf(covered);
    }

    public double keepRate() {
        return keepRate;
    }

    public double effectiveKeepRate(DeathKeepUpgradeProfile profile) {
        DeathKeepUpgradeProfile safe = profile == null ? DeathKeepUpgradeProfile.EMPTY : profile;
        return upgradeConfig.effectiveKeepRate(keepRate, safe.discountLevel());
    }

    public long keepFee(long totalValue) {
        return keepFee(totalValue, keepRate);
    }

    public long keepFee(long totalValue, DeathKeepUpgradeProfile profile) {
        return keepFee(totalValue, effectiveKeepRate(profile));
    }

    public long keepFee(long totalValue, double rate) {
        double clampedRate = Double.isFinite(rate) ? Math.max(0.0d, Math.min(1.0d, rate)) : keepRate;
        return (long) Math.ceil(Math.max(0L, totalValue) * clampedRate);
    }

    public int keepRatePercent() {
        return (int) Math.round(keepRate * 100.0d);
    }

    public String keepRatePercentLabel() {
        return ratePercentLabel(keepRate);
    }

    public String effectiveKeepRatePercentLabel(DeathKeepUpgradeProfile profile) {
        return ratePercentLabel(effectiveKeepRate(profile));
    }

    private static String ratePercentLabel(double rate) {
        return BigDecimal.valueOf(rate * 100.0d)
                .stripTrailingZeros()
                .toPlainString();
    }

    public String formatMinor(long minor) {
        int digits = Math.max(0, Math.min(6, scale));
        double divisor = Math.pow(10, digits);
        return String.format(Locale.ROOT, "%." + digits + "f", minor / divisor);
    }

    private long majorToMinor(double major) {
        if (!Double.isFinite(major) || major <= 0.0d) {
            return 0L;
        }
        long div = pow10(scale);
        double scaled = major * div;
        if (!Double.isFinite(scaled) || scaled >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, Math.round(scaled));
    }

    private static long pow10(int n) {
        long v = 1L;
        for (int i = 0; i < n; i++) {
            v *= 10L;
        }
        return v;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static long safeMultiply(long unit, long amount) {
        if (unit <= 0L || amount <= 0L) {
            return 0L;
        }
        try {
            return Math.multiplyExact(unit, amount);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    public static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() <= 0;
    }

    public static Material displayMaterial(ItemStack stack) {
        return isEmpty(stack) ? Material.BARRIER : stack.getType();
    }
}
