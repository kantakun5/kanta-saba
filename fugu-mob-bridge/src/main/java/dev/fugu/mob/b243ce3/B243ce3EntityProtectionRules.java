package dev.fugu.mob.b243ce3;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Boss;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Warden;
import org.bukkit.entity.WaterMob;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Stateless protection rules shared by the StackMob / ClearLaggEnhanced reflective guards.
 * Every check fails closed: an unexpected exception is treated as "protected".
 */
public final class B243ce3EntityProtectionRules {

    private static final Set<String> PROTECTED_TAGS =
            Set.of(
                    "boss",
                    "mythic_mob",
                    "mythicmob",
                    "trader",
                    "npc",
                    "minion",
                    "axminion",
                    "cle_protected");

    private static final Set<String> PROTECTED_PDC_NAMESPACES =
            Set.of(
                    "axminions",
                    "axminion",
                    "mythicmobs",
                    "bettermodel",
                    "citizens",
                    "fancynpcs",
                    "znpcs",
                    "oraxen",
                    "nexo",
                    "myfurniture",
                    "executableitems",
                    "score");

    private static final Set<String> PROTECTED_PDC_KEYS =
            Set.of(
                    "trader_id",
                    "npc_id",
                    "shop_id",
                    "pet_owner",
                    "crazy_mob",
                    "rainbow_mob",
                    "crazy_pack_id",
                    "boss_id",
                    "minion_id",
                    "furniture_id",
                    "custom_boss",
                    "is_custom");

    private static final Set<String> LEVELLED_BOSS_KEYS = Set.of("custom_boss", "boss", "is_custom");

    private static final Set<String> PRECIOUS_MATERIALS =
            Set.of(
                    "SHULKER_BOX",
                    "DIAMOND",
                    "DIAMOND_BLOCK",
                    "EMERALD_BLOCK",
                    "TOTEM_OF_UNDYING",
                    "ELYTRA",
                    "BEACON",
                    "NETHER_STAR",
                    "DRAGON_EGG",
                    "ENCHANTED_GOLDEN_APPLE",
                    "TRIDENT",
                    "MACE",
                    "HEAVY_CORE",
                    "ENCHANTED_BOOK",
                    "ANCIENT_DEBRIS");

    private static final NamespacedKey LEVELLED_LEVEL_KEY = createLevelledLevelKey();

    private B243ce3EntityProtectionRules() {}

    public static boolean isProtectedFuguWorld(String worldName) {
        if (worldName == null) {
            return false;
        }
        String lower = worldName.toLowerCase(Locale.ROOT);
        return lower.equals("fugu_raid")
                || lower.equals("fugu_hunt_arena")
                || lower.equals("fugu_lounge")
                || lower.startsWith("fugu_");
    }

    public static boolean isProtectedFromStacking(Entity entity) {
        try {
            if (entity == null) {
                return true;
            }
            if (isProtectedWorld(entity)) {
                return true;
            }
            if (!(entity instanceof Mob)) {
                return true;
            }
            if (entity instanceof AbstractVillager
                    || entity instanceof Allay
                    || entity instanceof Boss
                    || entity instanceof Warden
                    || entity instanceof ElderGuardian
                    || entity instanceof WaterMob) {
                return true;
            }
            if (entity instanceof Tameable tameable
                    && (tameable.isTamed() || tameable.getOwnerUniqueId() != null)) {
                return true;
            }
            if (entity.isInvulnerable()) {
                return true;
            }
            if (entity instanceof Mob mob && !mob.hasAI()) {
                return true;
            }
            if (entity.isGlowing()) {
                return true;
            }
            if (entity.customName() != null) {
                return true;
            }
            String legacyName = entity.getCustomName();
            if (legacyName != null && !legacyName.isBlank()) {
                return true;
            }
            if (hasProtectedScoreboardTag(entity)) {
                return true;
            }
            return hasProtectedPdc(entity);
        } catch (Throwable ex) {
            return true;
        }
    }

    public static boolean hasCompatibleLevelledMobsLevel(Entity a, Entity b) {
        try {
            if (a == null || b == null) {
                return false;
            }
            String levelA = readLevelledMobsLevel(a);
            String levelB = readLevelledMobsLevel(b);
            if (levelA == null && levelB == null) {
                return true;
            }
            if (levelA == null || levelB == null) {
                return false;
            }
            return levelA.equals(levelB);
        } catch (Throwable ex) {
            return false;
        }
    }

    public static boolean isProtectedFromClearing(Entity entity) {
        try {
            if (entity == null) {
                return true;
            }
            if (entity instanceof Item item) {
                return isProtectedDroppedItem(item);
            }
            if (isProtectedFromStacking(entity)) {
                return true;
            }
            return hasLevelledMobsPdc(entity);
        } catch (Throwable ex) {
            return true;
        }
    }

    public static boolean isProtectedDroppedItem(Item item) {
        try {
            if (item == null) {
                return true;
            }
            if (isProtectedWorld(item)) {
                return true;
            }
            if (item.isInvulnerable()) {
                return true;
            }
            if (hasProtectedScoreboardTag(item)) {
                return true;
            }
            if (hasProtectedPdc(item)) {
                return true;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null) {
                return false;
            }
            if (isPreciousMaterial(stack.getType())) {
                return true;
            }
            ItemMeta meta = readItemMeta(stack);
            if (meta != null) {
                PersistentDataContainer metaPdc = null;
                try {
                    metaPdc = meta.getPersistentDataContainer();
                } catch (Throwable ignored) {
                    metaPdc = null;
                }
                if (metaPdc != null) {
                    Set<NamespacedKey> keys = metaPdc.getKeys();
                    if (keys != null && !keys.isEmpty()) {
                        return true;
                    }
                }
                if (meta.hasDisplayName()
                        || meta.hasLore()
                        || meta.hasCustomModelData()
                        || meta.hasEnchants()) {
                    return true;
                }
                if (meta instanceof EnchantmentStorageMeta storageMeta
                        && storageMeta.hasStoredEnchants()) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ex) {
            return true;
        }
    }

    private static boolean isProtectedWorld(Entity entity) {
        World world = entity.getWorld();
        return world != null && isProtectedFuguWorld(world.getName());
    }

    private static boolean hasProtectedScoreboardTag(Entity entity) {
        Collection<String> tags = entity.getScoreboardTags();
        if (tags == null || tags.isEmpty()) {
            return false;
        }
        for (String tag : tags) {
            if (tag == null) {
                continue;
            }
            String lower = tag.toLowerCase(Locale.ROOT);
            if (lower.startsWith("fugu") || PROTECTED_TAGS.contains(lower)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasProtectedPdc(Entity entity) {
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (isProtectedPdcKey(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProtectedPdcKey(NamespacedKey key) {
        if (key == null) {
            return false;
        }
        String namespace = key.getNamespace().toLowerCase(Locale.ROOT);
        String keyName = key.getKey().toLowerCase(Locale.ROOT);
        if (namespace.startsWith("fugu")) {
            return true;
        }
        if (PROTECTED_PDC_NAMESPACES.contains(namespace)) {
            return true;
        }
        if (PROTECTED_PDC_KEYS.contains(keyName)) {
            return true;
        }
        return "levelledmobs".equals(namespace) && LEVELLED_BOSS_KEYS.contains(keyName);
    }

    private static boolean hasLevelledMobsPdc(Entity entity) {
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        Set<NamespacedKey> keys = pdc.getKeys();
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && "levelledmobs".equals(key.getNamespace().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String readLevelledMobsLevel(Entity entity) {
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return null;
        }
        PersistentDataType<?, ?>[] types =
                new PersistentDataType<?, ?>[] {
                    PersistentDataType.INTEGER,
                    PersistentDataType.LONG,
                    PersistentDataType.SHORT,
                    PersistentDataType.BYTE,
                    PersistentDataType.STRING,
                    PersistentDataType.DOUBLE
                };
        for (PersistentDataType<?, ?> type : types) {
            try {
                Object value = pdc.get(LEVELLED_LEVEL_KEY, type);
                if (value != null) {
                    return normalizeLevel(String.valueOf(value));
                }
            } catch (Throwable ignored) {
                // Wrong stored type: try the next representation.
            }
        }
        return null;
    }

    private static String normalizeLevel(String raw) {
        String trimmed = raw.trim();
        try {
            return Long.toString(Long.parseLong(trimmed));
        } catch (NumberFormatException ignored) {
            // Fall through to floating-point normalization.
        }
        try {
            double number = Double.parseDouble(trimmed);
            if (Double.isFinite(number) && number == Math.rint(number) && Math.abs(number) <= 9.0e15) {
                return Long.toString((long) number);
            }
            return Double.toString(number);
        } catch (NumberFormatException ignored) {
            return trimmed;
        }
    }

    private static ItemMeta readItemMeta(ItemStack stack) {
        try {
            if (stack.hasItemMeta()) {
                return stack.getItemMeta();
            }
        } catch (Throwable ignored) {
            // Fall through to the direct accessor for proxies/subclasses.
        }
        try {
            return stack.getItemMeta();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isPreciousMaterial(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        return name.startsWith("NETHERITE_")
                || name.endsWith("_SHULKER_BOX")
                || PRECIOUS_MATERIALS.contains(name);
    }

    private static NamespacedKey createLevelledLevelKey() {
        NamespacedKey key = NamespacedKey.fromString("levelledmobs:level");
        return key != null ? key : new NamespacedKey("levelledmobs", "level");
    }
}
