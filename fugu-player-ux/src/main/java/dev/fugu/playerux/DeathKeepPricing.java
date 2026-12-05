package dev.fugu.playerux;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Oracle-based item valuation for death keep (D-035, H-32).
 *
 * <p>Covers recursive containers (FuguBags, Shulker/BlockStateMeta, vanilla BundleMeta with depth
 * guard), enchantments (vanilla + stored books + {@code fugu:enchant_true_*} + {@code
 * fugu:gacha_prize}), extreme potions ({@code fugupotions:kind}), gacha tickets ({@code
 * fugu:gacha_ticket_rarity}), safe fallback floor when Oracle is stopped/missing, and saturating
 * {@code long} arithmetic.
 */
public final class DeathKeepPricing {
    public static final long DEFAULT_FALLBACK_ITEM_MINOR = 50_000L;
    static final int MAX_CONTAINER_DEPTH = 8;
    static final int ENCHANT_BASE_MAJOR = 45;
    static final int ENCHANT_CAP_MAJOR = 2_000;
    static final int GACHA_ENCHANT_BASE_MAJOR = 15;
    static final int GACHA_ENCHANT_CAP_MAJOR = 500;

    static final NamespacedKey FUGU_POTION_KIND = NamespacedKey.fromString("fugupotions:kind");
    static final NamespacedKey GACHA_TICKET_RARITY =
            NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    static final NamespacedKey GACHA_PRIZE =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.GACHA_PRIZE_KEY);
    static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);
    static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);

    @FunctionalInterface
    interface OracleLookup {
        Optional<PriceOracleService.Quote> getQuote(String targetId);
    }

    /** Pure representation of an item tree for unit testing without CraftItemFactory. */
    record AppraisalItem(
            String targetId,
            int amount,
            Map<String, Integer> enchants,
            PersistentDataContainerView pdc,
            List<AppraisalItem> children,
            boolean nonEmptyOpaqueContainer) {}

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
    private final OracleLookup defaultOracle;

    public DeathKeepPricing(JavaPlugin plugin) {
        this(plugin.getConfig());
    }

    DeathKeepPricing(FileConfiguration config) {
        this(
                config.getInt("currency-scale", 2),
                resolveFallbackMinor(config),
                config.getDouble("deathkeep-rate", 0.8d),
                DeathKeepPricing::loadOracleQuote);
    }

    DeathKeepPricing(int scale, long fallbackMinor, double keepRate) {
        this(scale, fallbackMinor, keepRate, DeathKeepPricing::loadOracleQuote);
    }

    DeathKeepPricing(int scale, long fallbackMinor, double keepRate, OracleLookup oracleLookup) {
        this.scale = Math.max(0, Math.min(6, scale));
        this.fallbackMinor = Math.max(1L, fallbackMinor);
        double safeRate = Double.isFinite(keepRate) ? keepRate : 0.8d;
        this.keepRate = Math.max(0.0d, Math.min(1.0d, safeRate));
        this.defaultOracle = oracleLookup == null ? DeathKeepPricing::loadOracleQuote : oracleLookup;
    }

    static long resolveFallbackMinor(FileConfiguration config) {
        if (config == null) {
            return DEFAULT_FALLBACK_ITEM_MINOR;
        }
        if (config.isSet("deathkeep-fallback-item-minor")) {
            return Math.max(1L, config.getLong("deathkeep-fallback-item-minor", DEFAULT_FALLBACK_ITEM_MINOR));
        }
        if (config.isSet("fallback-item-minor")) {
            return Math.max(1L, config.getLong("fallback-item-minor", DEFAULT_FALLBACK_ITEM_MINOR));
        }
        long legacy = config.getLong("deathkeep-fallback-minor", DEFAULT_FALLBACK_ITEM_MINOR);
        return Math.max(DEFAULT_FALLBACK_ITEM_MINOR, legacy);
    }

    public ItemQuote quoteItem(ItemStack stack) {
        return quoteItem(stack, defaultOracle, 0);
    }

    ItemQuote quoteItem(ItemStack stack, OracleLookup oracle) {
        return quoteItem(stack, oracle, 0);
    }

    private ItemQuote quoteItem(ItemStack stack, OracleLookup oracle, int depth) {
        if (isEmpty(stack)) {
            return new ItemQuote("minecraft:air", 0L, 0L, 0L, "empty");
        }
        String targetId = stack.getType().getKey().toString();
        OracleLookup lookup = oracle == null ? DeathKeepPricing::loadOracleQuote : oracle;
        BaseQuote base = quoteBaseUnit(targetId, lookup);
        long unit = base.unitMinor();
        StringBuilder source = new StringBuilder(base.source());
        long maxVersion = base.version();

        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta != null) {
            PersistentDataContainerView pdc = meta.getPersistentDataContainer();
            SpecialPdcQuote special = quoteSpecialPdc(pdc, scale);
            if (special.minor() > 0L) {
                unit = Math.max(unit, special.minor());
                source.append('+').append(special.tag());
            }
            long enchantBonus = enchantBonusFromMeta(meta, pdc, scale);
            if (enchantBonus > 0L) {
                unit = saturatingAdd(unit, enchantBonus);
                source.append(isGachaPrize(pdc) ? "+gacha_enchant" : "+enchant");
            }
            long contents = 0L;
            boolean hasBag = BagSoftDep.available() && BagSoftDep.isBag(stack);
            if (depth < MAX_CONTAINER_DEPTH) {
                if (hasBag) {
                    long bagVal =
                            BagSoftDep.contentsValueMinor(
                                    stack, proto -> quoteItem(proto, lookup, depth + 1).totalMinor());
                    if (bagVal > 0L) {
                        contents = saturatingAdd(contents, bagVal);
                        source.append("+bag");
                    }
                }
                ContainerQuote containerQuote = quoteMetaContents(stack, meta, lookup, depth + 1);
                if (containerQuote.totalMinor() > 0L) {
                    contents = saturatingAdd(contents, containerQuote.totalMinor());
                    maxVersion = Math.max(maxVersion, containerQuote.maxVersion());
                    source.append("+").append(containerQuote.tag());
                }
            } else if (hasBag || hasNonEmptyVanillaContainer(stack, meta)) {
                contents = fallbackMinor;
                source.append("+depth_cap");
            }
            unit = saturatingAdd(unit, contents);
        }
        long total = saturatingMultiply(unit, stack.getAmount());
        return new ItemQuote(targetId, unit, total, maxVersion, source.toString());
    }

    /** Pure recursive entry point used by unit tests (no Bukkit CraftItemFactory required). */
    ItemQuote quoteNode(AppraisalItem item, OracleLookup oracle) {
        return quoteNode(item, oracle, 0);
    }

    private ItemQuote quoteNode(AppraisalItem item, OracleLookup oracle, int depth) {
        if (item == null || item.amount() <= 0 || item.targetId() == null || "minecraft:air".equals(item.targetId())) {
            return new ItemQuote("minecraft:air", 0L, 0L, 0L, "empty");
        }
        OracleLookup lookup = oracle == null ? target -> Optional.empty() : oracle;
        BaseQuote base = quoteBaseUnit(item.targetId(), lookup);
        long unit = base.unitMinor();
        StringBuilder source = new StringBuilder(base.source());
        long maxVersion = base.version();

        SpecialPdcQuote special = quoteSpecialPdc(item.pdc(), scale);
        if (special.minor() > 0L) {
            unit = Math.max(unit, special.minor());
            source.append('+').append(special.tag());
        }
        long enchantBonus = enchantBonusMinor(item.enchants(), item.pdc(), scale);
        if (enchantBonus > 0L) {
            unit = saturatingAdd(unit, enchantBonus);
            source.append(isGachaPrize(item.pdc()) ? "+gacha_enchant" : "+enchant");
        }
        List<AppraisalItem> children = item.children();
        boolean hasChildren = children != null && !children.isEmpty();
        if (hasChildren || item.nonEmptyOpaqueContainer()) {
            if (depth < MAX_CONTAINER_DEPTH) {
                long contents = 0L;
                if (hasChildren) {
                    for (AppraisalItem child : children) {
                        ItemQuote childQuote = quoteNode(child, lookup, depth + 1);
                        contents = saturatingAdd(contents, childQuote.totalMinor());
                        maxVersion = Math.max(maxVersion, childQuote.oracleVersion());
                    }
                }
                if (contents > 0L) {
                    unit = saturatingAdd(unit, contents);
                    source.append("+container");
                }
            } else {
                unit = saturatingAdd(unit, fallbackMinor);
                source.append("+depth_cap");
            }
        }
        long total = saturatingMultiply(unit, item.amount());
        return new ItemQuote(item.targetId(), unit, total, maxVersion, source.toString());
    }

    ContainerQuote quoteMetaContents(
            ItemStack stack, ItemMeta meta, OracleLookup oracle, int nextDepth) {
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            return quoteItemCollection(bundle.getItems(), oracle, nextDepth, "bundle");
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            BlockState state = blockMeta.getBlockState();
            ItemStack[] contents = null;
            if (state instanceof Container container) {
                contents = container.getInventory().getContents();
            } else if (state instanceof InventoryHolder holder) {
                contents = holder.getInventory().getContents();
            }
            ContainerQuote q = quoteContainerContents(contents, oracle, nextDepth);
            if (q.totalMinor() > 0L) {
                return q;
            }
        }
        try {
            if (stack != null && stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null && !bundle.contents().isEmpty()) {
                    return quoteItemCollection(bundle.contents(), oracle, nextDepth, "bundle");
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack != null && stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null && !contents.contents().isEmpty()) {
                    return quoteItemCollection(contents.contents(), oracle, nextDepth, "container");
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return new ContainerQuote(0L, 0L, "");
    }

    ContainerQuote quoteContainerContents(
            ItemStack[] contents, OracleLookup oracle, int nextDepth) {
        if (contents == null || contents.length == 0) {
            return new ContainerQuote(0L, 0L, "");
        }
        return quoteItemCollection(Arrays.asList(contents), oracle, nextDepth, "container");
    }

    ContainerQuote quoteItemCollection(
            Iterable<ItemStack> items, OracleLookup oracle, int nextDepth, String tag) {
        return quoteItemCollection(
                items,
                DeathKeepPricing::isEmpty,
                inner -> quoteItem(inner, oracle, nextDepth),
                tag);
    }

    static <T> ContainerQuote quoteItemCollection(
            Iterable<T> items,
            java.util.function.Predicate<T> emptyFn,
            java.util.function.Function<T, ItemQuote> quoteFn,
            String tag) {
        if (items == null) {
            return new ContainerQuote(0L, 0L, "");
        }
        long sum = 0L;
        long maxVer = 0L;
        for (T inner : items) {
            if (inner == null || emptyFn.test(inner)) {
                continue;
            }
            ItemQuote q = quoteFn.apply(inner);
            sum = saturatingAdd(sum, q.totalMinor());
            maxVer = Math.max(maxVer, q.oracleVersion());
        }
        return sum > 0L ? new ContainerQuote(sum, maxVer, tag) : new ContainerQuote(0L, 0L, "");
    }

    private static boolean hasNonEmptyVanillaContainer(ItemStack stack, ItemMeta meta) {
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            return true;
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            BlockState state = blockMeta.getBlockState();
            if (state instanceof InventoryHolder holder) {
                for (ItemStack inner : holder.getInventory().getContents()) {
                    if (!isEmpty(inner)) {
                        return true;
                    }
                }
            }
        }
        try {
            if (stack != null && stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (!isEmpty(inner)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack != null && stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (!isEmpty(inner)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return false;
    }

    private BaseQuote quoteBaseUnit(String targetId, OracleLookup oracle) {
        if (oracle != null && targetId != null) {
            Optional<PriceOracleService.Quote> q = oracle.getQuote(targetId);
            if (q.isPresent()) {
                long minor = majorToMinor(q.get().price(), scale);
                if (minor > 0L) {
                    return new BaseQuote(minor, q.get().version(), "oracle");
                }
            }
        }
        return new BaseQuote(fallbackMinor, 0L, "fallback");
    }

    static SpecialPdcQuote quoteSpecialPdc(PersistentDataContainerView pdc, int scale) {
        if (pdc == null) {
            return new SpecialPdcQuote(0L, "");
        }
        long best = 0L;
        String tag = "";
        if (FUGU_POTION_KIND != null && pdc.has(FUGU_POTION_KIND, PersistentDataType.STRING)) {
            String kind = pdc.get(FUGU_POTION_KIND, PersistentDataType.STRING);
            if (kind != null && !kind.isBlank()) {
                long potionMinor = extremePotionBaselineMinor(kind, scale);
                if (potionMinor > best) {
                    best = potionMinor;
                    tag = "potion";
                }
            }
        }
        if (GACHA_TICKET_RARITY != null && pdc.has(GACHA_TICKET_RARITY, PersistentDataType.STRING)) {
            String rarity = pdc.get(GACHA_TICKET_RARITY, PersistentDataType.STRING);
            if (rarity != null && !rarity.isBlank()) {
                long ticketMinor = gachaTicketBaselineMinor(rarity, scale);
                if (ticketMinor > best) {
                    best = ticketMinor;
                    tag = "ticket";
                }
            }
        }
        return new SpecialPdcQuote(best, tag);
    }

    static long extremePotionBaselineMinor(String kindId, int scale) {
        if (kindId == null || kindId.isBlank()) {
            return 0L;
        }
        long major = switch (kindId.trim().toLowerCase(Locale.ROOT)) {
            case "amplify" -> 600L;
            case "dealt_up" -> 500L;
            case "low_gravity", "shrink", "grow", "food_double" -> 150L;
            case "fov_wide" -> 120L;
            case "high_gravity", "fov_narrow" -> 80L;
            case "taken_up", "food_half" -> 60L;
            case "poop_smell", "poop_slip" -> 50L;
            default -> 150L;
        };
        return saturatingMultiply(major, pow10(scale));
    }

    static long gachaTicketBaselineMinor(String rarity, int scale) {
        if (rarity == null || rarity.isBlank()) {
            return 0L;
        }
        long major = switch (rarity.trim().toUpperCase(Locale.ROOT)) {
            case "DIRT" -> 50L;
            case "POTETO" -> 75L;
            case "COMMON" -> 100L;
            case "UNCOMMON" -> 300L;
            case "RARE" -> 1_000L;
            case "EPIC" -> 3_000L;
            case "ULTIMATE" -> 10_000L;
            case "LEGENDARY" -> 30_000L;
            case "GODLIKE" -> 100_000L;
            case "MORIMORI" -> 300_000L;
            case "GOKUJO" -> 1_000_000L;
            default -> 100L;
        };
        return saturatingMultiply(major, pow10(scale));
    }

    static long enchantBonusFromMeta(ItemMeta meta, PersistentDataContainerView pdc, int scale) {
        if (meta == null) {
            return 0L;
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                if (key != null) {
                    base.merge(key, e.getValue(), Math::max);
                }
            }
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                    if (key != null) {
                        base.merge(key, e.getValue(), Math::max);
                    }
                }
            }
        }
        return enchantBonusMinor(base, pdc, scale);
    }

    static long enchantBonusMinor(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc, int scale) {
        Map<String, Integer> levels = collectEnchantLevels(baseEnchants, pdc);
        if (levels.isEmpty()) {
            return 0L;
        }
        boolean gachaPrize = isGachaPrize(pdc);
        int baseMajor = gachaPrize ? GACHA_ENCHANT_BASE_MAJOR : ENCHANT_BASE_MAJOR;
        int capMajor = gachaPrize ? GACHA_ENCHANT_CAP_MAJOR : ENCHANT_CAP_MAJOR;
        long majorSum = 0L;
        for (int lv : levels.values()) {
            if (lv <= 0) {
                continue;
            }
            long perEnchant = Math.round(baseMajor * Math.sqrt(lv));
            majorSum = saturatingAdd(majorSum, perEnchant);
            if (majorSum >= capMajor) {
                majorSum = capMajor;
                break;
            }
        }
        if (majorSum <= 0L) {
            return 0L;
        }
        return saturatingMultiply(majorSum, pow10(scale));
    }

    static Map<String, Integer> collectEnchantLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchant = extractPerEnchantTrueLevels(pdc);
        String legacyKey = extractLegacyTrueKey(pdc);
        Integer legacyLevel = extractLegacyTrueLevel(pdc);
        Map<String, Integer> levels =
                new LinkedHashMap<>(
                        EnchantBridgeContract.resolveEffectiveEnchants(
                                baseEnchants, perEnchant, legacyKey, legacyLevel));
        if (legacyLevel != null
                && legacyLevel > 0
                && EnchantBridgeContract.normalizeEnchantKey(legacyKey) == null) {
            if (levels.size() == 1) {
                String onlyKey = levels.keySet().iterator().next();
                levels.merge(onlyKey, legacyLevel, Math::max);
            } else {
                levels.merge("_legacy_true_level", legacyLevel, Math::max);
            }
        }
        return levels;
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && GACHA_PRIZE != null && pdc.has(GACHA_PRIZE);
    }

    static boolean hasTrueEnchant(ItemStack stack, String enchantBareKey) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta() || enchantBareKey == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return hasTrueEnchant(meta.getPersistentDataContainer(), enchantBareKey);
    }

    static boolean hasTrueEnchant(PersistentDataContainerView pdc, String enchantBareKey) {
        if (pdc == null || enchantBareKey == null || enchantBareKey.isBlank()) {
            return false;
        }
        return EnchantBridgeContract.hasCurse(collectEnchantLevels(null, pdc), enchantBareKey);
    }

    static Map<String, Integer> extractPerEnchantTrueLevels(PersistentDataContainerView pdc) {
        Map<String, Integer> levels = new LinkedHashMap<>();
        if (pdc != null) {
            applyPerEnchantTrueLevels(pdc, levels);
        }
        return levels;
    }

    static String extractLegacyTrueKey(PersistentDataContainerView pdc) {
        if (pdc == null || TRUE_KEY == null || !pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
            return null;
        }
        return pdc.get(TRUE_KEY, PersistentDataType.STRING);
    }

    static Integer extractLegacyTrueLevel(PersistentDataContainerView pdc) {
        if (pdc == null || TRUE_LEVEL == null || !pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)) {
            return null;
        }
        return pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
    }

    private static void applyPerEnchantTrueLevels(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        for (NamespacedKey key : pdc.getKeys()) {
            if (!EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                continue;
            }
            String enchantName = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
            if (enchantName == null || !pdc.has(key, PersistentDataType.INTEGER)) {
                continue;
            }
            Integer lv = pdc.get(key, PersistentDataType.INTEGER);
            if (lv != null && lv > 0) {
                levels.merge(enchantName, lv, Math::max);
            }
        }
    }

    @SuppressWarnings("unused")
    private static void applyLegacyTrueLevel(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        String legacyKey = extractLegacyTrueKey(pdc);
        Integer trueLevel = extractLegacyTrueLevel(pdc);
        if (trueLevel == null || trueLevel <= 0) {
            return;
        }
        Map<String, Integer> merged =
                EnchantBridgeContract.resolveEffectiveEnchants(levels, null, legacyKey, trueLevel);
        levels.clear();
        levels.putAll(merged);
        if (EnchantBridgeContract.normalizeEnchantKey(legacyKey) == null) {
            if (levels.size() == 1) {
                String onlyKey = levels.keySet().iterator().next();
                levels.merge(onlyKey, trueLevel, Math::max);
            } else {
                levels.merge("_legacy_true_level", trueLevel, Math::max);
            }
        }
    }

    private static Optional<PriceOracleService.Quote> loadOracleQuote(String targetId) {
        if (Bukkit.getServer() == null || targetId == null) {
            return Optional.empty();
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return Optional.empty();
        }
        return oracle.getQuote(targetId);
    }

    public SelectionQuote quoteSelection(List<ItemStack> selected) {
        if (selected == null || selected.isEmpty()) {
            return new SelectionQuote(0L, 0L, 0);
        }
        long totalValue = 0L;
        long maxVersion = 0L;
        int count = 0;
        for (ItemStack stack : selected) {
            if (isEmpty(stack)) {
                continue;
            }
            ItemQuote q = quoteItem(stack);
            totalValue = saturatingAdd(totalValue, q.totalMinor());
            maxVersion = Math.max(maxVersion, q.oracleVersion());
            count++;
        }
        return new SelectionQuote(keepFee(totalValue), maxVersion, count);
    }

    SelectionQuote quoteNodeSelection(List<AppraisalItem> selected, OracleLookup oracle) {
        if (selected == null || selected.isEmpty()) {
            return new SelectionQuote(0L, 0L, 0);
        }
        long totalValue = 0L;
        long maxVersion = 0L;
        int count = 0;
        for (AppraisalItem item : selected) {
            ItemQuote q = quoteNode(item, oracle);
            if (q.totalMinor() <= 0L && "empty".equals(q.source())) {
                continue;
            }
            totalValue = saturatingAdd(totalValue, q.totalMinor());
            maxVersion = Math.max(maxVersion, q.oracleVersion());
            count++;
        }
        return new SelectionQuote(keepFee(totalValue), maxVersion, count);
    }

    public long fallbackMinor() {
        return fallbackMinor;
    }

    public double keepRate() {
        return keepRate;
    }

    public long keepFee(long totalValue) {
        if (totalValue <= 0L || keepRate <= 0.0d) {
            return 0L;
        }
        BigDecimal fee =
                BigDecimal.valueOf(totalValue)
                        .multiply(BigDecimal.valueOf(keepRate))
                        .setScale(0, RoundingMode.CEILING);
        if (fee.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) >= 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, fee.longValue());
    }

    public int keepRatePercent() {
        return (int) Math.round(keepRate * 100.0d);
    }

    public String keepRatePercentLabel() {
        return BigDecimal.valueOf(keepRate * 100.0d).stripTrailingZeros().toPlainString();
    }

    public String formatMinor(long minor) {
        int digits = Math.max(0, Math.min(6, scale));
        return BigDecimal.valueOf(minor, digits).toPlainString();
    }

    static long majorToMinor(double major, int scale) {
        if (!Double.isFinite(major) || major <= 0.0d) {
            return -1L;
        }
        int digits = Math.max(0, Math.min(6, scale));
        BigDecimal minor =
                BigDecimal.valueOf(major).movePointRight(digits).setScale(0, RoundingMode.HALF_UP);
        if (minor.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) >= 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(1L, minor.longValue());
    }

    static long pow10(int n) {
        int digits = Math.max(0, Math.min(12, n));
        long v = 1L;
        for (int i = 0; i < digits; i++) {
            v *= 10L;
        }
        return v;
    }

    static long saturatingAdd(long a, long b) {
        if (a <= 0L && b <= 0L) {
            return Math.max(0L, a) + Math.max(0L, b);
        }
        long safeA = Math.max(0L, a);
        long safeB = Math.max(0L, b);
        try {
            return Math.addExact(safeA, safeB);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    static long saturatingMultiply(long a, long b) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        try {
            return Math.multiplyExact(a, b);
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

    private record BaseQuote(long unitMinor, long version, String source) {}

    record ContainerQuote(long totalMinor, long maxVersion, String tag) {}

    record SpecialPdcQuote(long minor, String tag) {}
}
