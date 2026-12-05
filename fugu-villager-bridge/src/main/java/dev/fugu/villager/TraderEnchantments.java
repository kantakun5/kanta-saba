package dev.fugu.villager;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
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
 * appraised artifacts while rejecting unextracted raid loot, sealed skill scrolls, and raid keys.
 * Gacha prizes ({@code fugu:gacha_prize}) receive zero bonus.
 */
final class TraderEnchantments {
    static final NamespacedKey TRUE_LEVEL = NamespacedKey.fromString("fugu:enchant_true_level");
    static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");
    private static final String TRUE_PREFIX = "enchant_true_";

    private static final NamespacedKey FUGU_POTION_KIND = NamespacedKey.fromString("fugupotions:kind");
    private static final NamespacedKey FUGU_COMBAT_SKILL = NamespacedKey.fromString("fugucombat:skill_id");
    private static final NamespacedKey FUGU_COMBAT_DUMMY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    private static final NamespacedKey GACHA_TICKET_RARITY =
            NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    private static final NamespacedKey FUGU_BAG_INSTANCE = NamespacedKey.fromString("fugu:bag_instance");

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

    private TraderEnchantments() {}

    static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && GACHA_PRIZE != null && pdc.has(GACHA_PRIZE);
    }

    static boolean hasBlockedCustomPdc(ItemStack stack, boolean bagServiceAvailable) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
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
        if (FUGU_POTION_KIND != null && pdc.has(FUGU_POTION_KIND)) {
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
        return !bagServiceAvailable && FUGU_BAG_INSTANCE != null && pdc.has(FUGU_BAG_INSTANCE);
    }

    static boolean hasAnyRaidArtifactPdc(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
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
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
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
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta() || FUGU_BAG_INSTANCE == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(FUGU_BAG_INSTANCE);
    }

    static int[] levels(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new int[0];
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
            base.merge(bareKey(e.getKey().getKey().getKey()), e.getValue(), Math::max);
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                base.merge(bareKey(e.getKey().getKey().getKey()), e.getValue(), Math::max);
            }
        }
        return extractLevels(base, meta.getPersistentDataContainer());
    }

    static int[] extractLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        if (isGachaPrize(pdc)) {
            return new int[0];
        }
        Map<String, Integer> levels = new LinkedHashMap<>();
        if (baseEnchants != null) {
            for (Map.Entry<String, Integer> entry : baseEnchants.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                    continue;
                }
                String key = bareKey(entry.getKey());
                if (!key.isEmpty()) {
                    levels.merge(key, entry.getValue(), Math::max);
                }
            }
        }
        if (pdc != null) {
            applyPerEnchantTrueLevels(pdc, levels);
            applyLegacyTrueLevel(pdc, levels);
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

    static int totalLevels(ItemStack stack) {
        int sum = 0;
        for (int lv : levels(stack)) {
            sum = Math.addExact(sum, lv);
        }
        return sum;
    }

    static boolean isNonEmptyContainer(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container container) {
                return hasAnyItem(container);
            }
            if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                return hasAnyItem(holder);
            }
        }
        return false;
    }

    private static boolean hasAnyItem(InventoryHolder holder) {
        for (ItemStack inner : holder.getInventory().getContents()) {
            if (inner != null && !inner.getType().isAir() && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }

    private static void applyPerEnchantTrueLevels(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        for (NamespacedKey key : pdc.getKeys()) {
            if (!"fugu".equals(key.getNamespace())) {
                continue;
            }
            String name = key.getKey();
            if (!name.startsWith(TRUE_PREFIX)
                    || "enchant_true_level".equals(name)
                    || "enchant_true_key".equals(name)) {
                continue;
            }
            String enchantName = name.substring(TRUE_PREFIX.length()).toLowerCase(Locale.ROOT);
            if (enchantName.isEmpty()) {
                continue;
            }
            if (!pdc.has(key, PersistentDataType.INTEGER)) {
                continue;
            }
            Integer lv = pdc.get(key, PersistentDataType.INTEGER);
            if (lv != null && lv > 0) {
                levels.merge(enchantName, lv, Math::max);
            }
        }
    }

    private static void applyLegacyTrueLevel(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        if (TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        if (!pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)
                || !pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
            return;
        }
        Integer trueLevel = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
        String storedKey = pdc.get(TRUE_KEY, PersistentDataType.STRING);
        if (trueLevel == null || trueLevel <= 0 || storedKey == null || storedKey.isBlank()) {
            return;
        }
        String name = bareKey(storedKey);
        if (!name.isEmpty()) {
            levels.merge(name, trueLevel, Math::max);
        }
    }

    private static String bareKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        return colon >= 0 ? trimmed.substring(colon + 1) : trimmed;
    }
}
