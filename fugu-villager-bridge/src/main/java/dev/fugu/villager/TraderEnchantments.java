package dev.fugu.villager;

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
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Enchant level totals and custom PDC appraisal/guards for blackmarket buyback. Supports vanilla
 * enchants, stored book enchants, per-enchant {@code fugu:enchant_true_<name>} keys, legacy {@code
 * fugu:enchant_true_level}/{@code fugu:enchant_true_key}, and extracted {@code fugu_raid}
 * appraised artifacts while rejecting unextracted raid loot, sealed skill scrolls, raid keys, and
 * boss residue ({@code fugu_bosslife} namespace, B-251).
 * Gacha prizes ({@code fugu:gacha_prize}) and trader-bought items ({@code fugu:trader_bought})
 * receive zero enchant bonus.
 */
final class TraderEnchantments {
    static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);
    static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);
    static final NamespacedKey GACHA_PRIZE =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.GACHA_PRIZE_KEY);
    static final NamespacedKey TRADER_BOUGHT =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.TRADER_BOUGHT_KEY);

    private static final String COOKING_NAMESPACE = "fugu_cooking";
    private static final String BOSS_LIFE_NAMESPACE = BossResidueCatalog.PDC_NAMESPACE;
    private static final NamespacedKey FUGU_POTION_KIND = NamespacedKey.fromString("fugupotions:kind");
    private static final NamespacedKey FUGU_ALCHEMY_CAULDRON =
            NamespacedKey.fromString("fugu_potions:alchemy_cauldron");
    private static final NamespacedKey FUGU_COMBAT_SKILL = NamespacedKey.fromString("fugucombat:skill_id");
    private static final NamespacedKey FUGU_COMBAT_DUMMY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    private static final NamespacedKey GACHA_TICKET_RARITY =
            NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    private static final NamespacedKey FUGU_BAG_INSTANCE =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.BAG_INSTANCE_KEY);

    static final NamespacedKey RAID_LOOT = NamespacedKey.fromString("fugu_raid:raid_loot");
    static final NamespacedKey RAID_RUN_ID = NamespacedKey.fromString("fugu_raid:raid_run_id");
    static final NamespacedKey RAID_SEALED_SKILL_TIER =
            NamespacedKey.fromString("fugu_raid:sealed_skill_tier");
    static final NamespacedKey RAID_KEY_TIER = NamespacedKey.fromString("fugu_raid:raid_key_tier");
    static final NamespacedKey RAID_ARTIFACT_ID =
            NamespacedKey.fromString("fugu_raid:artifact_id");
    static final NamespacedKey RAID_ARTIFACT_VALUE_MINOR =
            NamespacedKey.fromString("fugu_raid:artifact_value_minor");
    static final NamespacedKey RAID_ARTIFACT_TIER =
            NamespacedKey.fromString("fugu_raid:artifact_tier");
    static final int RAID_ARTIFACT_MIN_TIER = 1;
    static final int RAID_ARTIFACT_MAX_TIER = 4;
    static final long MAX_RAID_ARTIFACT_UNIT_MINOR = 1_000_000_000_000L;

    static final NamespacedKey CRAFT_AFFIX_V = NamespacedKey.fromString("fugucrafting:affix_v");
    static final NamespacedKey CRAFT_AFFIX_RARITY =
            NamespacedKey.fromString("fugucrafting:affix_rarity");
    static final NamespacedKey CRAFT_AFFIX_BODY =
            NamespacedKey.fromString("fugucrafting:affix_body");

    private TraderEnchantments() {}

    private static boolean isAir(Material m) {
        return m == null || m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR;
    }

    static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && GACHA_PRIZE != null && pdc.has(GACHA_PRIZE);
    }

    static boolean isTraderBought(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isTraderBought(meta.getPersistentDataContainer());
    }

    static boolean isTraderBought(PersistentDataContainerView pdc) {
        return pdc != null && TRADER_BOUGHT != null && pdc.has(TRADER_BOUGHT);
    }

    static ItemStack stampTraderBought(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || TRADER_BOUGHT == null) {
            return stack;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(TRADER_BOUGHT, PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    static boolean hasBlockedCustomPdc(ItemStack stack, boolean bagServiceAvailable) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null
                && hasBlockedCustomPdc(meta.getPersistentDataContainer(), bagServiceAvailable);
    }

    static boolean hasBlockedCustomPdc(
            PersistentDataContainerView pdc, boolean bagServiceAvailable) {
        if (pdc == null) {
            return false;
        }
        // B-238 §7.1: shared EquipmentProtectionPolicy (Table A equipment identity incl.
        // malformed fail-closed, Table B legacy protected keys) ORs with the incumbent checks.
        if (isEquipmentProtectedPdc(pdc)) {
            return true;
        }
        if (FUGU_POTION_KIND != null && pdc.has(FUGU_POTION_KIND)) {
            return true;
        }
        if (FUGU_ALCHEMY_CAULDRON != null && pdc.has(FUGU_ALCHEMY_CAULDRON)) {
            return true;
        }
        if (FUGU_COMBAT_SKILL != null && pdc.has(FUGU_COMBAT_SKILL)) {
            return true;
        }
        if (FUGU_COMBAT_DUMMY != null && pdc.has(FUGU_COMBAT_DUMMY)) {
            return true;
        }
        if (GACHA_TICKET_RARITY != null && pdc.has(GACHA_TICKET_RARITY)) {
            return true;
        }
        if (RAID_LOOT != null && pdc.has(RAID_LOOT)) {
            return true;
        }
        if (RAID_RUN_ID != null && pdc.has(RAID_RUN_ID)) {
            return true;
        }
        if (RAID_SEALED_SKILL_TIER != null && pdc.has(RAID_SEALED_SKILL_TIER)) {
            return true;
        }
        if (RAID_KEY_TIER != null && pdc.has(RAID_KEY_TIER)) {
            return true;
        }
        if (hasCookingPdc(pdc)) {
            return true;
        }
        if (hasBossLifePdc(pdc)) {
            return true;
        }
        return !bagServiceAvailable && FUGU_BAG_INSTANCE != null && pdc.has(FUGU_BAG_INSTANCE);
    }

    /** EquipmentProtectionPolicy check over a typed PDC snapshot (fail-closed conversion). */
    static boolean isEquipmentProtectedPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Map<String, Object> snapshot = pdcSnapshot(pdc);
        return EquipmentProtectionPolicy.isProtected(snapshot);
    }

    static boolean isEquipmentProtected(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isEquipmentProtectedPdc(meta.getPersistentDataContainer());
    }

    /**
     * Converts a PDC view to the policy's {@code "<namespace>:<key>" -> typed value} snapshot.
     * Type-mismatched reads are tolerated (a wrong-typed equipment key still counts as present,
     * which the policy then treats as malformed/protected).
     */
    static Map<String, Object> pdcSnapshot(PersistentDataContainerView pdc) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (pdc == null) {
            return out;
        }
        Set<NamespacedKey> keys;
        try {
            keys = pdc.getKeys();
        } catch (RuntimeException ex) {
            return out;
        }
        if (keys == null) {
            return out;
        }
        for (NamespacedKey key : keys) {
            if (key == null) {
                continue;
            }
            Object value = readTyped(pdc, key);
            out.put(key.toString(), value);
        }
        return out;
    }

    private static Object readTyped(PersistentDataContainerView pdc, NamespacedKey key) {
        Object value = tryGet(pdc, key, PersistentDataType.STRING);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.BYTE);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.INTEGER);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.LONG);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.DOUBLE);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.FLOAT);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.SHORT);
        if (value != null) {
            return value;
        }
        value = tryGet(pdc, key, PersistentDataType.BOOLEAN);
        return value;
    }

    private static Object tryGet(
            PersistentDataContainerView pdc,
            NamespacedKey key,
            PersistentDataType<?, ?> type) {
        try {
            return pdc.get(key, type);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean hasCookingPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && COOKING_NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasBossLifePdc(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasBossLifePdc(meta.getPersistentDataContainer());
    }

    // B-251: boss residue is unsellable; protect by namespace so refined/future items are covered.
    static boolean hasBossLifePdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && BOSS_LIFE_NAMESPACE.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasAnyRaidArtifactPdc(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasAnyRaidArtifactPdc(meta.getPersistentDataContainer());
    }

    static boolean hasAnyRaidArtifactPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        return (RAID_ARTIFACT_ID != null && pdc.has(RAID_ARTIFACT_ID))
                || (RAID_ARTIFACT_VALUE_MINOR != null && pdc.has(RAID_ARTIFACT_VALUE_MINOR))
                || (RAID_ARTIFACT_TIER != null && pdc.has(RAID_ARTIFACT_TIER));
    }

    static long raidArtifactValueMinor(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return 0L;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? 0L : raidArtifactValueMinor(meta.getPersistentDataContainer());
    }

    /**
     * Extracts the appraised unit value (minor units) of an extracted {@code fugu_raid} artifact,
     * or {@code 0L} if unextracted ({@code fugu_raid:raid_loot}), blocked, malformed, or out of
     * bounds.
     */
    static long raidArtifactValueMinor(PersistentDataContainerView pdc) {
        if (pdc == null || hasBlockedCustomPdc(pdc, false)) {
            return 0L;
        }
        if (RAID_ARTIFACT_ID == null
                || RAID_ARTIFACT_VALUE_MINOR == null
                || RAID_ARTIFACT_TIER == null) {
            return 0L;
        }
        try {
            if (!pdc.has(RAID_ARTIFACT_ID, PersistentDataType.STRING)
                    || !pdc.has(RAID_ARTIFACT_VALUE_MINOR, PersistentDataType.LONG)
                    || !pdc.has(RAID_ARTIFACT_TIER, PersistentDataType.INTEGER)) {
                return 0L;
            }
            String artifactId = pdc.get(RAID_ARTIFACT_ID, PersistentDataType.STRING);
            Integer tier = pdc.get(RAID_ARTIFACT_TIER, PersistentDataType.INTEGER);
            Long valueMinor = pdc.get(RAID_ARTIFACT_VALUE_MINOR, PersistentDataType.LONG);
            if (artifactId == null || artifactId.isBlank()) {
                return 0L;
            }
            if (tier == null || tier < RAID_ARTIFACT_MIN_TIER || tier > RAID_ARTIFACT_MAX_TIER) {
                return 0L;
            }
            if (valueMinor == null
                    || valueMinor <= 0L
                    || valueMinor > MAX_RAID_ARTIFACT_UNIT_MINOR) {
                return 0L;
            }
            return valueMinor;
        } catch (IllegalArgumentException ex) {
            return 0L;
        }
    }

    static boolean hasBagInstancePdc(ItemStack stack) {
        return !bagInstanceId(stack).isEmpty();
    }

    static String bagInstanceId(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta() || FUGU_BAG_INSTANCE == null) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return "";
        }
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        if (!pdc.has(FUGU_BAG_INSTANCE)) {
            return "";
        }
        try {
            if (pdc.has(FUGU_BAG_INSTANCE, PersistentDataType.STRING)) {
                String id = pdc.get(FUGU_BAG_INSTANCE, PersistentDataType.STRING);
                return id == null ? "" : id;
            }
        } catch (IllegalArgumentException ignored) {
            // ignore non-string fallback
        }
        return "present";
    }

    static boolean hasCraftAffix(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasCraftAffix(meta.getPersistentDataContainer());
    }

    static boolean hasCraftAffix(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        if (!craftAffixRarity(pdc).isEmpty() || !craftAffixBody(pdc).isEmpty()) {
            return true;
        }
        if (CRAFT_AFFIX_V != null) {
            try {
                if (pdc.has(CRAFT_AFFIX_V, PersistentDataType.INTEGER)) {
                    Integer v = pdc.get(CRAFT_AFFIX_V, PersistentDataType.INTEGER);
                    return v != null && v > 0;
                }
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        }
        return false;
    }

    static String craftAffixRarity(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? "" : craftAffixRarity(meta.getPersistentDataContainer());
    }

    static String craftAffixRarity(PersistentDataContainerView pdc) {
        if (pdc == null || CRAFT_AFFIX_RARITY == null) {
            return "";
        }
        try {
            if (!pdc.has(CRAFT_AFFIX_RARITY, PersistentDataType.STRING)) {
                return "";
            }
            return normalizeCraftAffixRarity(
                    pdc.get(CRAFT_AFFIX_RARITY, PersistentDataType.STRING));
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    static String normalizeCraftAffixRarity(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY" -> norm;
            default -> "";
        };
    }

    static String craftAffixBody(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? "" : craftAffixBody(meta.getPersistentDataContainer());
    }

    static String craftAffixBody(PersistentDataContainerView pdc) {
        if (pdc == null || CRAFT_AFFIX_BODY == null) {
            return "";
        }
        try {
            if (!pdc.has(CRAFT_AFFIX_BODY, PersistentDataType.STRING)) {
                return "";
            }
            String raw = pdc.get(CRAFT_AFFIX_BODY, PersistentDataType.STRING);
            return raw == null ? "" : raw.trim();
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    static String craftAffixRarityJa(String rarity) {
        return switch (normalizeCraftAffixRarity(rarity)) {
            case "COMMON" -> "コモン";
            case "UNCOMMON" -> "アンコモン";
            case "RARE" -> "レア";
            case "EPIC" -> "エピック";
            case "LEGENDARY" -> "レジェンダリー";
            default -> "";
        };
    }

    static String craftAffixSummaryLine(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? "" : craftAffixSummaryLine(meta.getPersistentDataContainer());
    }

    static String craftAffixSummaryLine(PersistentDataContainerView pdc) {
        String rarity = craftAffixRarity(pdc);
        if (rarity.isEmpty()) {
            return "";
        }
        String rarityJa = craftAffixRarityJa(rarity);
        String formattedBody = formatCraftAffixBody(craftAffixBody(pdc));
        if (formattedBody.isEmpty()) {
            return "付加効果[" + rarityJa + "]";
        }
        return "付加効果[" + rarityJa + "]: " + formattedBody;
    }

    private static String formatCraftAffixBody(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String rawPart : body.split(",")) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(", ");
            }
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) {
                String key = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String val = part.substring(eq + 1).trim();
                String label = craftAffixKindJa(key);
                if (!label.isEmpty() && isSignedInt(val)) {
                    out.append(label).append(val).append('%');
                    continue;
                }
            }
            out.append(part);
        }
        return out.toString();
    }

    private static String craftAffixKindJa(String key) {
        return switch (key) {
            case "attack" -> "攻撃+";
            case "mining" -> "掘削+";
            case "durability" -> "耐久+";
            case "move" -> "移動+";
            case "fall" -> "落下耐性 ";
            case "luck" -> "幸運+";
            case "health" -> "最大体力+";
            case "defense" -> "防御+";
            case "knockback" -> "ノックバック耐性 ";
            case "haste" -> "攻撃速度+";
            case "crit" -> "会心+";
            case "reach" -> "採掘リーチ+";
            default -> "";
        };
    }

    private static boolean isSignedInt(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int start = (text.charAt(0) == '+' || text.charAt(0) == '-') ? 1 : 0;
        if (start >= text.length()) {
            return false;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    static Map<String, Integer> effectiveEnchants(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return Map.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Map.of();
        }
        return effectiveEnchants(baseEnchantsFromMeta(meta), meta.getPersistentDataContainer());
    }

    static Map<String, Integer> effectiveEnchants(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchantTrue = readPerEnchantTrueLevels(pdc);
        String legacyKey = null;
        Integer legacyLevel = null;
        if (pdc != null && TRUE_LEVEL != null && TRUE_KEY != null) {
            try {
                if (pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)
                        && pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
                    legacyLevel = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
                    legacyKey = pdc.get(TRUE_KEY, PersistentDataType.STRING);
                }
            } catch (IllegalArgumentException ignored) {
                // ignore mismatched PDC types
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyKey, legacyLevel);
    }

    static boolean hasBindingCurse(ItemStack stack) {
        return EnchantBridgeContract.hasCurse(
                effectiveEnchants(stack), EnchantBridgeContract.BINDING_CURSE_KEY);
    }

    static boolean hasBindingCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return EnchantBridgeContract.hasCurse(
                effectiveEnchants(baseEnchants, pdc), EnchantBridgeContract.BINDING_CURSE_KEY);
    }

    static boolean hasVanishingCurse(ItemStack stack) {
        return EnchantBridgeContract.hasCurse(
                effectiveEnchants(stack), EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    static boolean hasVanishingCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return EnchantBridgeContract.hasCurse(
                effectiveEnchants(baseEnchants, pdc), EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    static boolean hasAnyCurse(ItemStack stack) {
        return hasAnyCurse(effectiveEnchants(stack));
    }

    static boolean hasAnyCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return hasAnyCurse(effectiveEnchants(baseEnchants, pdc));
    }

    private static boolean hasAnyCurse(Map<String, Integer> resolvedEnchants) {
        return EnchantBridgeContract.hasCurse(
                        resolvedEnchants, EnchantBridgeContract.BINDING_CURSE_KEY)
                || EnchantBridgeContract.hasCurse(
                        resolvedEnchants, EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    static int[] levels(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new int[0];
        }
        return extractLevels(baseEnchantsFromMeta(meta), meta.getPersistentDataContainer());
    }

    static int[] extractLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        if (isGachaPrize(pdc) || isTraderBought(pdc)) {
            return new int[0];
        }
        return toLevelsArray(effectiveEnchants(baseEnchants, pdc));
    }

    static int[] nonCurseLevels(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new int[0];
        }
        return extractNonCurseLevels(baseEnchantsFromMeta(meta), meta.getPersistentDataContainer());
    }

    static int[] extractNonCurseLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        if (isGachaPrize(pdc) || isTraderBought(pdc)) {
            return new int[0];
        }
        return toLevelsArray(
                EnchantBridgeContract.nonCurseEnchants(effectiveEnchants(baseEnchants, pdc)));
    }

    static int[] nonCurseLevelsUnfiltered(ItemStack stack) {
        return toLevelsArray(EnchantBridgeContract.nonCurseEnchants(effectiveEnchants(stack)));
    }

    static List<String> summaryLines(ItemStack stack, int maxLines) {
        return summaryLines(effectiveEnchants(stack), maxLines);
    }

    static List<String> summaryLines(Map<String, Integer> resolvedEnchants, int maxLines) {
        if (resolvedEnchants == null || resolvedEnchants.isEmpty() || maxLines <= 0) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        appendSummaryLines(resolvedEnchants, true, maxLines, lines);
        appendSummaryLines(resolvedEnchants, false, maxLines, lines);
        return List.copyOf(lines);
    }

    private static void appendSummaryLines(
            Map<String, Integer> resolvedEnchants,
            boolean cursesOnly,
            int maxLines,
            List<String> out) {
        for (Map.Entry<String, Integer> entry : resolvedEnchants.entrySet()) {
            if (out.size() >= maxLines) {
                return;
            }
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

    static int totalLevels(ItemStack stack) {
        int sum = 0;
        for (int lv : levels(stack)) {
            sum = Math.addExact(sum, lv);
        }
        return sum;
    }

    static boolean isNonEmptyContainer(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                return true;
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                if (blockMeta.getBlockState() instanceof Container container && hasAnyItem(container)) {
                    return true;
                }
                if (blockMeta.getBlockState() instanceof InventoryHolder holder && hasAnyItem(holder)) {
                    return true;
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        return false;
    }

    private static boolean hasAnyItem(InventoryHolder holder) {
        for (ItemStack inner : holder.getInventory().getContents()) {
            if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Integer> baseEnchantsFromMeta(ItemMeta meta) {
        Map<String, Integer> base = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
            String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
            if (key != null && e.getValue() != null && e.getValue() > 0) {
                base.merge(key, e.getValue(), Math::max);
            }
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                if (key != null && e.getValue() != null && e.getValue() > 0) {
                    base.merge(key, e.getValue(), Math::max);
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
        for (NamespacedKey key : pdc.getKeys()) {
            if (!EnchantBridgeContract.PDC_NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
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

    private static int[] toLevelsArray(Map<String, Integer> levels) {
        if (levels == null || levels.isEmpty()) {
            return new int[0];
        }
        int[] out = new int[levels.size()];
        int n = 0;
        for (int lv : levels.values()) {
            if (lv > 0) {
                out[n++] = lv;
            }
        }
        if (n == out.length) {
            return out;
        }
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }
}
