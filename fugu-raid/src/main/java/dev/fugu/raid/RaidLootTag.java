package dev.fugu.raid;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Single-source PDC tagging utilities separating raid loot from player-owned overworld gear. */
public final class RaidLootTag {
    public static final NamespacedKey RAID_LOOT_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_loot"));
    public static final NamespacedKey RAID_RUN_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_run_id"));
    public static final NamespacedKey DROP_OWNER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_drop_owner"));
    public static final NamespacedKey DROP_RUN_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_drop_run_id"));
    public static final NamespacedKey CLAIMED_RECOVERY_KEYS =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:claimed_recovery_keys"));
    public static final String ORPHAN_RUN_ID = "orphan";
    private static final int MAX_CLAIMED_RECOVERY_ENTRIES = 64;

    private RaidLootTag() {}

    public static boolean isRaidLoot(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        return pdc.has(RAID_LOOT_KEY, PersistentDataType.BYTE)
                || pdc.has(RAID_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static String runId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return meta.getPersistentDataContainer().get(RAID_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static boolean isCurrentRunLoot(ItemStack stack, String activeRunId) {
        if (!isRaidLoot(stack) || activeRunId == null || activeRunId.isBlank()) {
            return false;
        }
        return activeRunId.equals(runId(stack));
    }

    public static ItemStack mark(ItemStack stack, String runId) {
        if (stack == null || stack.getType().isAir() || runId == null || runId.isBlank()) {
            return stack;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(RAID_LOOT_KEY, PersistentDataType.BYTE, (byte) 1);
        pdc.set(RAID_RUN_ID_KEY, PersistentDataType.STRING, runId);
        stack.setItemMeta(meta);
        return stack;
    }

    /**
     * Marks an untagged non-air stack with a non-blank active {@code runId}. Never promotes
     * null/blank to {@link #ORPHAN_RUN_ID} and never overwrites an existing raid tag (P0-06).
     */
    public static boolean markActiveRun(ItemStack stack, String activeRunId) {
        if (stack == null
                || stack.getType().isAir()
                || activeRunId == null
                || activeRunId.isBlank()
                || isRaidLoot(stack)) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(RAID_LOOT_KEY, PersistentDataType.BYTE, (byte) 1);
        pdc.set(RAID_RUN_ID_KEY, PersistentDataType.STRING, activeRunId);
        stack.setItemMeta(meta);
        return true;
    }

    public static boolean clear(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        boolean hadTag = pdc.has(RAID_LOOT_KEY, PersistentDataType.BYTE);
        boolean hadRunId = pdc.has(RAID_RUN_ID_KEY, PersistentDataType.STRING);
        if (!hadTag && !hadRunId) {
            return false;
        }
        pdc.remove(RAID_LOOT_KEY);
        pdc.remove(RAID_RUN_ID_KEY);
        stack.setItemMeta(meta);
        return true;
    }

    /**
     * Removes {@code raid_loot} / {@code raid_run_id} and, if no non-default vanilla or custom
     * metadata remains, resets metadata with {@code stack.setItemMeta(null)} so that
     * {@code stack.isSimilar(new ItemStack(stack.getType())) == true} is guaranteed (P0-01).
     *
     * <p>Custom player gear carrying display name, lore, enchantments, damage, attribute
     * modifiers, custom model data, extra PDC keys, or subtype-specific metadata retains its
     * metadata with only the two raid keys removed.
     */
    public static boolean clearToVanilla(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        boolean hadTag = pdc != null && pdc.has(RAID_LOOT_KEY, PersistentDataType.BYTE);
        boolean hadRunId = pdc != null && pdc.has(RAID_RUN_ID_KEY, PersistentDataType.STRING);
        if (hadTag) {
            pdc.remove(RAID_LOOT_KEY);
        }
        if (hadRunId) {
            pdc.remove(RAID_RUN_ID_KEY);
        }
        if (isCleanVanillaMeta(stack.getType(), meta)) {
            stack.setItemMeta(null);
            return true;
        }
        if (!hadTag && !hadRunId) {
            return false;
        }
        stack.setItemMeta(meta);
        return true;
    }

    private static boolean isCleanVanillaMeta(Material type, ItemMeta meta) {
        if (meta.hasDisplayName()
                || meta.hasCustomName()
                || meta.hasItemName()
                || meta.hasLore()
                || meta.hasEnchants()
                || meta.hasAttributeModifiers()
                || meta.hasCustomModelData()
                || meta.hasCustomModelDataComponent()
                || meta.isUnbreakable()
                || meta.isHideTooltip()
                || meta.hasTooltipStyle()
                || meta.hasItemModel()) {
            return false;
        }
        Set<ItemFlag> flags = meta.getItemFlags();
        if (flags != null && !flags.isEmpty()) {
            return false;
        }
        if (meta instanceof Damageable damageable && damageable.hasDamage()) {
            return false;
        }
        if (meta instanceof Repairable repairable && repairable.hasRepairCost()) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc == null || !pdc.getKeys().isEmpty()) {
            return false;
        }
        if (Bukkit.getServer() != null && Bukkit.getItemFactory() != null) {
            ItemStack cleanRef = new ItemStack(type);
            ItemMeta defaultMeta = cleanRef.getItemMeta();
            if (defaultMeta != null) {
                return Bukkit.getItemFactory().equals(meta, defaultMeta);
            }
        }
        return !meta.hasEnchantmentGlintOverride()
                && !meta.isGlider()
                && !meta.isFireResistant()
                && !meta.hasDamageResistant()
                && !meta.hasMaxStackSize()
                && !meta.hasRarity()
                && !meta.hasUseRemainder()
                && !meta.hasUseCooldown()
                && !meta.hasFood()
                && !meta.hasTool()
                && !meta.hasEquippable()
                && !meta.hasJukeboxPlayable()
                && !meta.hasEnchantable()
                && !meta.hasPlaceableKeys()
                && !meta.hasDestroyableKeys();
    }

    public static void markSelfDrop(Item itemEntity, UUID ownerUuid, String runId) {
        if (itemEntity == null || ownerUuid == null || runId == null || runId.isBlank()) {
            return;
        }
        PersistentDataContainer pdc = itemEntity.getPersistentDataContainer();
        pdc.set(DROP_OWNER_KEY, PersistentDataType.STRING, ownerUuid.toString());
        pdc.set(DROP_RUN_ID_KEY, PersistentDataType.STRING, runId);
    }

    public static String selfDropOwner(Item itemEntity) {
        if (itemEntity == null) {
            return null;
        }
        return itemEntity.getPersistentDataContainer().get(DROP_OWNER_KEY, PersistentDataType.STRING);
    }

    public static String selfDropRunId(Item itemEntity) {
        if (itemEntity == null) {
            return null;
        }
        return itemEntity.getPersistentDataContainer().get(DROP_RUN_ID_KEY, PersistentDataType.STRING);
    }

    /**
     * Returns {@code true} if the ground {@link Item} entity (or its backing stack) carries
     * player self-drop ownership metadata.
     */
    public static boolean isSelfDrop(Item itemEntity) {
        if (itemEntity == null) {
            return false;
        }
        PersistentDataContainer pdc = itemEntity.getPersistentDataContainer();
        if (pdc != null) {
            String owner = pdc.get(DROP_OWNER_KEY, PersistentDataType.STRING);
            String dropRun = pdc.get(DROP_RUN_ID_KEY, PersistentDataType.STRING);
            if ((owner != null && !owner.isBlank()) || (dropRun != null && !dropRun.isBlank())) {
                return true;
            }
        }
        return isSelfDrop(itemEntity.getItemStack());
    }

    /** Returns {@code true} if {@code stack} carries self-drop ownership keys in its ItemMeta PDC. */
    public static boolean isSelfDrop(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String owner = pdc.get(DROP_OWNER_KEY, PersistentDataType.STRING);
        String dropRun = pdc.get(DROP_RUN_ID_KEY, PersistentDataType.STRING);
        return (owner != null && !owner.isBlank()) || (dropRun != null && !dropRun.isBlank());
    }

    public static boolean hasCurrentRunSelfDrop(Item itemEntity, String activeRunId) {
        if (itemEntity == null || activeRunId == null || activeRunId.isBlank()) {
            return false;
        }
        String owner = selfDropOwner(itemEntity);
        String dropRun = selfDropRunId(itemEntity);
        return owner != null && !owner.isBlank() && activeRunId.equals(dropRun);
    }

    public static boolean isSelfDropOwnedBy(Item itemEntity, UUID pickerUuid) {
        if (itemEntity == null || pickerUuid == null) {
            return false;
        }
        String owner = selfDropOwner(itemEntity);
        String dropRun = selfDropRunId(itemEntity);
        return dropRun != null && !dropRun.isBlank() && pickerUuid.toString().equals(owner);
    }

    public static boolean isSelfDropOwnedBy(
            Item itemEntity, UUID pickerUuid, String activeRunId) {
        if (pickerUuid == null || !hasCurrentRunSelfDrop(itemEntity, activeRunId)) {
            return false;
        }
        return pickerUuid.toString().equals(selfDropOwner(itemEntity));
    }

    public static void clearSelfDrop(Item itemEntity) {
        if (itemEntity == null) {
            return;
        }
        PersistentDataContainer pdc = itemEntity.getPersistentDataContainer();
        pdc.remove(DROP_OWNER_KEY);
        pdc.remove(DROP_RUN_ID_KEY);
    }

    public static int getClaimedRecoveryAmount(Player player, String idempotencyKey) {
        if (player == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return 0;
        }
        String raw =
                player.getPersistentDataContainer()
                        .get(CLAIMED_RECOVERY_KEYS, PersistentDataType.STRING);
        Map<String, Integer> entries = parseClaimedLedger(raw);
        Integer amount = entries.get(sanitizeLedgerKey(idempotencyKey));
        return amount == null || amount <= 0 ? 0 : amount;
    }

    public static void recordClaimedRecoveryAmount(
            Player player, String idempotencyKey, int addedAmount) {
        if (player == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || addedAmount <= 0) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String raw = pdc.get(CLAIMED_RECOVERY_KEYS, PersistentDataType.STRING);
        LinkedHashMap<String, Integer> entries = parseClaimedLedger(raw);
        String cleanKey = sanitizeLedgerKey(idempotencyKey);
        // Re-insert so updated key moves to tail of FIFO eviction order
        entries.remove(cleanKey);
        entries.put(cleanKey, addedAmount);
        while (entries.size() > MAX_CLAIMED_RECOVERY_ENTRIES) {
            Iterator<String> it = entries.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        pdc.set(CLAIMED_RECOVERY_KEYS, PersistentDataType.STRING, formatClaimedLedger(entries));
    }

    static LinkedHashMap<String, Integer> parseClaimedLedger(String raw) {
        LinkedHashMap<String, Integer> entries = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return entries;
        }
        String[] lines = raw.split("\n");
        for (String line : lines) {
            String trimmed = line.replace("\r", "").trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.lastIndexOf('=');
            if (eq <= 0 || eq >= trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String valStr = trimmed.substring(eq + 1).trim();
            if (key.isEmpty()) {
                continue;
            }
            try {
                int amount = Integer.parseInt(valStr);
                if (amount > 0) {
                    entries.put(key, amount);
                }
            } catch (NumberFormatException ignored) {
                // Skip malformed entry without dropping valid ledger records
            }
        }
        return entries;
    }

    static String formatClaimedLedger(Map<String, Integer> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> entry : entries.entrySet()) {
            if (entry.getKey() == null
                    || entry.getKey().isBlank()
                    || entry.getValue() == null
                    || entry.getValue() <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    private static String sanitizeLedgerKey(String key) {
        return key.replace("\r", "").replace("\n", "").trim();
    }
}
