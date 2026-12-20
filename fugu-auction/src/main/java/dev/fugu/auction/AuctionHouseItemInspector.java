package dev.fugu.auction;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.trader.EquipmentProtectionPolicy;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Pure-logic + Paper adapter for auction house item classification, exploit/ban validation,
 * effective enchant summary (via {@link EnchantBridgeContract}), craft affix summary, and search.
 */
public final class AuctionHouseItemInspector {
    public enum Category {
        ALL("すべて"),
        WEAPON("武器"),
        ARMOR("防具"),
        TOOL("道具"),
        BOOK("エンチャ本"),
        MATERIAL("素材"),
        OTHER("その他");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Category parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return ALL;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            for (Category c : values()) {
                if (c.name().equals(norm)) {
                    return c;
                }
            }
            return ALL;
        }
    }

    public record InspectedItem(
            String material,
            String displayName,
            Category category,
            int amount,
            String enchantSummary,
            String affixSummary,
            boolean cursed) {}

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static final NamespacedKey TRUE_LEVEL_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);
    private static final NamespacedKey TRUE_KEY_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);

    private static final NamespacedKey RAID_LOOT_KEY = NamespacedKey.fromString("fugu_raid:raid_loot");
    private static final NamespacedKey RAID_RUN_ID_KEY = NamespacedKey.fromString("fugu_raid:raid_run_id");
    private static final NamespacedKey RAID_KEY_TIER_KEY = NamespacedKey.fromString("fugu_raid:raid_key_tier");
    private static final NamespacedKey RAID_SEALED_SKILL_KEY =
            NamespacedKey.fromString("fugu_raid:sealed_skill_tier");
    private static final NamespacedKey GACHA_TICKET_KEY =
            NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    private static final NamespacedKey TRAINING_DUMMY_KEY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    private static final NamespacedKey TRIAL_KIT_KEY =
            NamespacedKey.fromString(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);

    private static final NamespacedKey AFFIX_RARITY_KEY =
            NamespacedKey.fromString("fugucrafting:affix_rarity");
    private static final NamespacedKey AFFIX_BODY_KEY =
            NamespacedKey.fromString("fugucrafting:affix_body");

    private static final int MAX_DISPLAY_NAME_CHARS = 96;
    private static final int MAX_SUMMARY_CHARS = 240;

    private static final Set<String> BOOK_MATERIALS =
            Set.of("ENCHANTED_BOOK", "BOOK", "WRITABLE_BOOK", "WRITTEN_BOOK", "KNOWLEDGE_BOOK");

    private static final Set<String> WEAPON_MATERIALS =
            Set.of(
                    "BOW",
                    "CROSSBOW",
                    "TRIDENT",
                    "MACE",
                    "SHIELD",
                    "ARROW",
                    "SPECTRAL_ARROW",
                    "TIPPED_ARROW");

    private static final Set<String> ARMOR_MATERIALS =
            Set.of("ELYTRA", "TURTLE_HELMET", "WOLF_ARMOR");

    private static final Set<String> TOOL_MATERIALS =
            Set.of(
                    "FISHING_ROD",
                    "FLINT_AND_STEEL",
                    "SHEARS",
                    "BRUSH",
                    "SPYGLASS",
                    "COMPASS",
                    "RECOVERY_COMPASS",
                    "CLOCK",
                    "LEAD",
                    "NAME_TAG",
                    "SADDLE",
                    "CARROT_ON_A_STICK",
                    "WARPED_FUNGUS_ON_A_STICK",
                    "TOTEM_OF_UNDYING");

    private static final Set<String> MATERIAL_EXACT =
            Set.of(
                    "DIAMOND",
                    "EMERALD",
                    "COAL",
                    "CHARCOAL",
                    "REDSTONE",
                    "LAPIS_LAZULI",
                    "QUARTZ",
                    "AMETHYST_SHARD",
                    "NETHERITE_SCRAP",
                    "NETHER_STAR",
                    "ENDER_PEARL",
                    "ENDER_EYE",
                    "BLAZE_ROD",
                    "BLAZE_POWDER",
                    "GHAST_TEAR",
                    "PHANTOM_MEMBRANE",
                    "DRAGON_BREATH",
                    "SHULKER_SHELL",
                    "HEART_OF_THE_SEA",
                    "NAUTILUS_SHELL",
                    "ECHO_SHARD",
                    "HEAVY_CORE",
                    "BREEZE_ROD",
                    "SLIME_BALL",
                    "GUNPOWDER",
                    "STRING",
                    "LEATHER",
                    "FEATHER",
                    "BONE",
                    "INK_SAC",
                    "GLOW_INK_SAC",
                    "PRISMARINE_SHARD",
                    "PRISMARINE_CRYSTALS",
                    "CLAY_BALL",
                    "FLINT",
                    "STICK",
                    "PAPER",
                    "SUGAR_CANE",
                    "WHEAT",
                    "OBSIDIAN",
                    "CRYING_OBSIDIAN",
                    "ANCIENT_DEBRIS",
                    "RAW_IRON",
                    "RAW_GOLD",
                    "RAW_COPPER",
                    "EXPERIENCE_BOTTLE",
                    "GLOWSTONE_DUST",
                    "NETHER_WART",
                    "MAGMA_CREAM",
                    "SPIDER_EYE",
                    "RABBIT_HIDE",
                    "SCUTE",
                    "TURTLE_SCUTE",
                    "ARMADILLO_SCUTE",
                    "HONEYCOMB");

    private static final Map<String, String> RARITY_LABELS_JA =
            Map.of(
                    "common", "コモン",
                    "uncommon", "アンコモン",
                    "rare", "レア",
                    "epic", "エピック",
                    "legendary", "レジェンダリー");

    private static final Map<String, String> AFFIX_LABELS_JA =
            Map.ofEntries(
                    Map.entry("attack", "攻撃"),
                    Map.entry("mining", "採掘"),
                    Map.entry("durability", "耐久"),
                    Map.entry("move", "移動"),
                    Map.entry("fall", "落下耐性"),
                    Map.entry("luck", "幸運"),
                    Map.entry("health", "体力"),
                    Map.entry("defense", "防御"),
                    Map.entry("knockback", "ノックバック耐性"),
                    Map.entry("haste", "攻撃速度"),
                    Map.entry("crit", "会心"),
                    Map.entry("reach", "リーチ"));

    private AuctionHouseItemInspector() {}

    public static Category classifyMaterial(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return Category.OTHER;
        }
        String name = materialName.trim().toUpperCase(Locale.ROOT);
        if (BOOK_MATERIALS.contains(name)) {
            return Category.BOOK;
        }
        if (WEAPON_MATERIALS.contains(name)
                || name.endsWith("_SWORD")
                || name.endsWith("_SPEAR")) {
            return Category.WEAPON;
        }
        if (ARMOR_MATERIALS.contains(name)
                || name.endsWith("_HELMET")
                || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS")
                || name.endsWith("_BOOTS")
                || name.endsWith("_HORSE_ARMOR")
                || name.endsWith("_NAUTILUS_ARMOR")) {
            return Category.ARMOR;
        }
        if (TOOL_MATERIALS.contains(name)
                || name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")) {
            return Category.TOOL;
        }
        if (MATERIAL_EXACT.contains(name)
                || name.endsWith("_INGOT")
                || name.endsWith("_NUGGET")
                || name.endsWith("_ORE")
                || name.endsWith("_BLOCK")
                || name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_PLANKS")
                || name.endsWith("_SHARD")
                || name.endsWith("_CRYSTAL")
                || name.endsWith("_DUST")
                || name.endsWith("_DYE")
                || name.endsWith("_WOOL")
                || name.endsWith("_CONCRETE")
                || name.endsWith("_TERRACOTTA")
                || name.endsWith("_GLASS")
                || name.endsWith("_BRICKS")
                || name.endsWith("_STONE")
                || name.endsWith("_SCRAP")
                || name.endsWith("_SMITHING_TEMPLATE")
                || name.endsWith("_TEMPLATE")) {
            return Category.MATERIAL;
        }
        return Category.OTHER;
    }

    public static String rejectListing(ItemStack stack) {
        if (stack == null || AuctionTexts.isAir(stack.getType()) || stack.getAmount() <= 0) {
            return "手に出品するアイテムがありません";
        }
        // B-304: trial-kit items (direct or nested in a container/bundle) fail closed here.
        // This is the single chokepoint for the new GUI, legacy /auction sell, and Companion.
        if (hasTrialKitItem(stack)) {
            return "練習キット品は出品できません";
        }
        boolean isBag = BagSoftDep.isBag(stack);
        boolean filledBag = isBag && BagSoftDep.isFilledBag(stack);
        boolean containerHasContents = BagSoftDep.containerHasContents(stack);
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        Map<String, Integer> baseEnchants = baseEnchantsFromMeta(meta);
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        return rejectListingParts(
                stack.getType().name(),
                stack.getAmount(),
                isBag,
                filledBag,
                containerHasContents,
                baseEnchants,
                pdc);
    }

    /**
     * Pure validation without Bukkit registry/server calls.
     *
     * @return Japanese rejection message, or {@code null} when allowed.
     */
    public static String rejectListingParts(
            String materialName,
            int amount,
            boolean isBag,
            boolean filledBag,
            boolean containerHasContents,
            Map<String, Integer> baseEnchants,
            PersistentDataContainerView pdc) {
        if (materialName == null || materialName.isBlank() || amount <= 0) {
            return "手に出品するアイテムがありません";
        }
        String upper = materialName.trim().toUpperCase(Locale.ROOT);
        if ("AIR".equals(upper) || "CAVE_AIR".equals(upper) || "VOID_AIR".equals(upper)) {
            return "手に出品するアイテムがありません";
        }
        boolean nestedName = AuctionItemRules.isShulkerOrBundleName(upper) || containerHasContents;
        String containerReject =
                AuctionItemRules.rejectReason(isBag, filledBag, nestedName, containerHasContents);
        if (containerReject != null) {
            return containerReject;
        }
        Map<String, Integer> effective = effectiveEnchants(baseEnchants, pdc);
        if (EnchantBridgeContract.hasCurse(effective, EnchantBridgeContract.BINDING_CURSE_KEY)) {
            return "束縛の呪い付きアイテムは出品できません";
        }
        String blockedPdc = blockedPdcReason(pdc);
        if (blockedPdc != null) {
            return blockedPdc;
        }
        return null;
    }

    public static String blockedPdcReason(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return null;
        }
        if ((RAID_LOOT_KEY != null && pdc.has(RAID_LOOT_KEY))
                || (RAID_RUN_ID_KEY != null && pdc.has(RAID_RUN_ID_KEY))) {
            return "レイド未脱出アイテムは出品できません";
        }
        if (RAID_KEY_TIER_KEY != null && pdc.has(RAID_KEY_TIER_KEY)) {
            return "レイド鍵は出品できません";
        }
        if (RAID_SEALED_SKILL_KEY != null && pdc.has(RAID_SEALED_SKILL_KEY)) {
            return "スキル封印書は出品できません";
        }
        if (GACHA_TICKET_KEY != null && pdc.has(GACHA_TICKET_KEY)) {
            return "ガチャチケットは出品できません";
        }
        if (TRAINING_DUMMY_KEY != null && pdc.has(TRAINING_DUMMY_KEY)) {
            return "トレーニングダミーは出品できません";
        }
        if (TRIAL_KIT_KEY != null && pdc.has(TRIAL_KIT_KEY)) {
            return "練習キット品は出品できません";
        }
        if (hasBossLifePdc(pdc)) {
            return "ボス残滓は出品できません";
        }
        return null;
    }

    /**
     * B-304: true when this stack itself, or any recursively nested stack inside a shulker
     * ({@code BlockStateMeta} -&gt; {@code Container}) / bundle ({@code BundleMeta} / data
     * components), carries {@code fugu:trial_kit_item}. Judgement is type-independent key
     * presence ({@code pdc.has}); a depth cap guards against self-referential wrappers.
     */
    public static boolean hasTrialKitItem(ItemStack stack) {
        return hasTrialKitItem(stack, 0);
    }

    private static boolean hasTrialKitItem(ItemStack stack, int depth) {
        if (stack == null || depth > 10 || AuctionTexts.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        if (pdc != null && TRIAL_KIT_KEY != null && pdc.has(TRIAL_KIT_KEY)) {
            return true;
        }
        if (meta instanceof BundleMeta bundle) {
            try {
                if (bundle.getItems() != null) {
                    for (ItemStack inner : bundle.getItems()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Fall through to the remaining container probes below.
            }
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            var state = blockMeta.getBlockState();
            if (state instanceof org.bukkit.block.Container container) {
                for (ItemStack inner : container.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            } else if (state instanceof InventoryHolder holder) {
                for (ItemStack inner : holder.getInventory().getContents()) {
                    if (hasTrialKitItem(inner, depth + 1)) {
                        return true;
                    }
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (hasTrialKitItem(inner, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return false;
    }

    // B-251: boss residue is unlistable; protect by namespace so refined/future items are covered.
    private static boolean hasBossLifePdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    public static Map<String, Integer> effectiveEnchants(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchantTrue = readPerEnchantTrueLevels(pdc);
        String legacyKey = null;
        Integer legacyLevel = null;
        if (pdc != null && TRUE_LEVEL_KEY != null && TRUE_KEY_KEY != null) {
            try {
                if (pdc.has(TRUE_LEVEL_KEY, PersistentDataType.INTEGER)
                        && pdc.has(TRUE_KEY_KEY, PersistentDataType.STRING)) {
                    legacyLevel = pdc.get(TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
                    legacyKey = pdc.get(TRUE_KEY_KEY, PersistentDataType.STRING);
                }
            } catch (IllegalArgumentException ignored) {
                // ignore mismatched PDC types
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyKey, legacyLevel);
    }

    public static boolean hasAnyCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> effective = effectiveEnchants(baseEnchants, pdc);
        return hasAnyCurse(effective);
    }

    public static boolean hasAnyCurse(Map<String, Integer> resolvedEnchants) {
        return EnchantBridgeContract.hasCurse(
                        resolvedEnchants, EnchantBridgeContract.BINDING_CURSE_KEY)
                || EnchantBridgeContract.hasCurse(
                        resolvedEnchants, EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    public static boolean hasAnyCurse(ItemStack stack) {
        if (stack == null || AuctionTexts.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return hasAnyCurse(baseEnchantsFromMeta(meta), meta.getPersistentDataContainer());
    }

    public static String buildEnchantSummary(Map<String, Integer> resolvedEnchants) {
        if (resolvedEnchants == null || resolvedEnchants.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        appendEnchantSummary(resolvedEnchants, true, parts);
        appendEnchantSummary(resolvedEnchants, false, parts);
        return cap(String.join(", ", parts), MAX_SUMMARY_CHARS);
    }

    private static void appendEnchantSummary(
            Map<String, Integer> resolvedEnchants, boolean cursesOnly, List<String> out) {
        for (Map.Entry<String, Integer> entry : resolvedEnchants.entrySet()) {
            String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            Integer value = entry.getValue();
            if (key == null || value == null || value <= 0) {
                continue;
            }
            if (EnchantBridgeContract.isCurseKey(key) == cursesOnly) {
                out.add(EnchantBridgeContract.formatDisplayNameJa(key) + " Lv" + value);
            }
        }
    }

    public static String buildAffixSummary(PersistentDataContainerView pdc) {
        if (pdc == null || AFFIX_RARITY_KEY == null || AFFIX_BODY_KEY == null) {
            return "";
        }
        String rarityRaw = null;
        String bodyRaw = null;
        try {
            if (pdc.has(AFFIX_RARITY_KEY, PersistentDataType.STRING)) {
                rarityRaw = pdc.get(AFFIX_RARITY_KEY, PersistentDataType.STRING);
            }
            if (pdc.has(AFFIX_BODY_KEY, PersistentDataType.STRING)) {
                bodyRaw = pdc.get(AFFIX_BODY_KEY, PersistentDataType.STRING);
            }
        } catch (IllegalArgumentException ignored) {
            return "";
        }
        return buildAffixSummary(rarityRaw, bodyRaw);
    }

    public static String buildAffixSummary(String rarityRaw, String bodyRaw) {
        String rarityNorm = rarityRaw == null ? "" : rarityRaw.trim().toLowerCase(Locale.ROOT);
        String body = bodyRaw == null ? "" : bodyRaw.trim();
        if (rarityNorm.isEmpty() && body.isEmpty()) {
            return "";
        }
        String rarityLabel = RARITY_LABELS_JA.getOrDefault(rarityNorm, rarityNorm.toUpperCase(Locale.ROOT));
        List<String> entries = new ArrayList<>();
        if (!body.isEmpty()) {
            for (String token : body.split(",")) {
                String t = token.trim();
                int eq = t.indexOf('=');
                if (eq <= 0 || eq >= t.length() - 1) {
                    continue;
                }
                String kind = t.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String val = t.substring(eq + 1).trim();
                String label = AFFIX_LABELS_JA.getOrDefault(kind, kind);
                String sign = val.startsWith("-") || val.startsWith("+") ? "" : "+";
                entries.add(label + sign + val + "%");
            }
        }
        StringBuilder sb = new StringBuilder();
        if (!rarityLabel.isEmpty()) {
            sb.append('[').append(rarityLabel).append(']');
        }
        if (!entries.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(String.join(" / ", entries));
        }
        return cap(sb.toString(), MAX_SUMMARY_CHARS);
    }

    public static InspectedItem inspect(ItemStack stack) {
        if (stack == null || AuctionTexts.isAir(stack.getType())) {
            return new InspectedItem("AIR", "Air", Category.OTHER, 0, "", "", false);
        }
        Material mat = stack.getType();
        String materialName = mat.name();
        int amount = Math.max(1, stack.getAmount());
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        String customName = null;
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            customName = PLAIN.serialize(meta.displayName());
        }
        Map<String, Integer> baseEnchants = baseEnchantsFromMeta(meta);
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        return inspectParts(materialName, customName, amount, baseEnchants, pdc);
    }

    public static InspectedItem inspectParts(
            String materialName,
            String customDisplayName,
            int amount,
            Map<String, Integer> baseEnchants,
            PersistentDataContainerView pdc) {
        String mat = materialName == null || materialName.isBlank() ? "AIR" : materialName.trim().toUpperCase(Locale.ROOT);
        String display = customDisplayName == null ? "" : customDisplayName.trim();
        if (display.isEmpty()) {
            display = formatMaterialName(mat);
        }
        display = cap(display, MAX_DISPLAY_NAME_CHARS);
        Category category = classifyMaterial(mat);
        Map<String, Integer> effective = effectiveEnchants(baseEnchants, pdc);
        String enchantSummary = buildEnchantSummary(effective);
        String affixSummary = buildAffixSummary(pdc);
        boolean cursed = hasAnyCurse(effective);
        return new InspectedItem(
                mat, display, category, Math.max(1, amount), enchantSummary, affixSummary, cursed);
    }

    public static boolean matchesSearch(
            String displayName,
            String material,
            String sellerName,
            String enchantSummary,
            String affixSummary,
            String query) {
        if (query == null || query.isBlank()) {
            return true;
        }
        String haystack =
                (nonNull(displayName)
                                + " "
                                + nonNull(material)
                                + " "
                                + nonNull(sellerName)
                                + " "
                                + nonNull(enchantSummary)
                                + " "
                                + nonNull(affixSummary))
                        .toLowerCase(Locale.ROOT);
        String trimmed = query.trim().toLowerCase(Locale.ROOT);
        if (haystack.contains(trimmed)) {
            return true;
        }
        String[] tokens = trimmed.split("\\s+");
        for (String token : tokens) {
            if (!token.isEmpty() && !haystack.contains(token)) {
                return false;
            }
        }
        return true;
    }

    static Map<String, Integer> baseEnchantsFromMeta(ItemMeta meta) {
        if (meta == null) {
            return Map.of();
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        if (meta.getEnchants() != null) {
            for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
                if (e.getKey() == null || e.getKey().getKey() == null) {
                    continue;
                }
                String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                Integer lv = e.getValue();
                if (key != null && lv != null && lv > 0) {
                    base.merge(key, lv, Math::max);
                }
            }
        }
        if (meta instanceof EnchantmentStorageMeta storage && storage.getStoredEnchants() != null) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                if (e.getKey() == null || e.getKey().getKey() == null) {
                    continue;
                }
                String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                Integer lv = e.getValue();
                if (key != null && lv != null && lv > 0) {
                    base.merge(key, lv, Math::max);
                }
            }
        }
        return base;
    }

    private static Map<String, Integer> readPerEnchantTrueLevels(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return Map.of();
        }
        Map<String, Integer> levels = new LinkedHashMap<>();
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null || keys.isEmpty()) {
            return levels;
        }
        for (NamespacedKey key : keys) {
            if (key == null || !EnchantBridgeContract.PDC_NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
                continue;
            }
            String enchantName = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
            if (enchantName == null) {
                continue;
            }
            try {
                if (pdc.has(key, PersistentDataType.INTEGER)) {
                    Integer lv = pdc.get(key, PersistentDataType.INTEGER);
                    if (lv != null && lv > 0) {
                        levels.merge(enchantName, lv, Math::max);
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // ignore mismatched PDC types
            }
        }
        return levels;
    }

    public static String formatMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return "Item";
        }
        String[] parts = materialName.trim().toLowerCase(Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    private static String cap(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
