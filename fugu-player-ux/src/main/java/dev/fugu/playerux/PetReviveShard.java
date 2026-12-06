package dev.fugu.playerux;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Factory, strict PDC validator, inventory helpers, and boss/elite drop classifier for 「魂の結晶」. */
public final class PetReviveShard {
    public static final String DISPLAY_NAME = "魂の結晶";

    private PetReviveShard() {}

    public static ItemStack create(NamespacedKey key, int amount) {
        ItemStack stack = new ItemStack(Material.ECHO_SHARD, Math.max(1, amount));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(DISPLAY_NAME, NamedTextColor.AQUA, TextDecoration.BOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            PetGearTexts.plain("魂の控えにいるペットを蘇生する特別な結晶", NamedTextColor.GRAY),
                            PetGearTexts.plain("/pet の「魂の控え」から 1 個消費して蘇生", NamedTextColor.DARK_AQUA)));
            meta.setEnchantmentGlintOverride(true);
            if (key != null) {
                meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static boolean isShard(ItemStack stack, NamespacedKey key) {
        if (stack == null || stack.isEmpty() || key == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return isShard(stack.getType(), meta.getPersistentDataContainer(), key);
    }

    public static boolean isShard(
            Material material, PersistentDataContainerView pdc, NamespacedKey key) {
        if (material != Material.ECHO_SHARD || pdc == null || key == null) {
            return false;
        }
        Byte flag = pdc.get(key, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public static int countInInventory(Inventory inventory, NamespacedKey key) {
        if (inventory == null || key == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack item : inventory.getContents()) {
            if (isShard(item, key)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    public static boolean consumeOne(Inventory inventory, NamespacedKey key) {
        return consumeMultiple(inventory, key, 1);
    }

    /** All-or-nothing consumption of {@code count} valid PDC 「魂の結晶」 items. */
    public static boolean consumeMultiple(Inventory inventory, NamespacedKey key, int count) {
        if (inventory == null || key == null || count <= 0) {
            return false;
        }
        ItemStack[] contents = inventory.getContents();
        if (contents == null || contents.length == 0) {
            return false;
        }
        int[] takePlan = new int[contents.length];
        int remaining = count;
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (!isShard(item, key)) {
                continue;
            }
            int take = Math.min(item.getAmount(), remaining);
            if (take > 0) {
                takePlan[i] = take;
                remaining -= take;
            }
        }
        if (remaining > 0) {
            return false;
        }
        ItemStack[] updated = contents.clone();
        for (int i = 0; i < updated.length; i++) {
            int take = takePlan[i];
            if (take <= 0) {
                continue;
            }
            ItemStack orig = updated[i];
            int left = orig.getAmount() - take;
            if (left <= 0) {
                updated[i] = null;
            } else {
                ItemStack copy = orig.clone();
                copy.setAmount(left);
                updated[i] = copy;
            }
        }
        inventory.setContents(updated);
        return true;
    }

    public static boolean isGuaranteedDropEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        List<String> pdcKeyNames = new ArrayList<>();
        for (NamespacedKey k : entity.getPersistentDataContainer().getKeys()) {
            pdcKeyNames.add(k.toString());
        }
        return isGuaranteedDrop(entity.getType(), entity.getScoreboardTags(), pdcKeyNames);
    }

    public static boolean isGuaranteedDrop(
            EntityType type, Collection<String> scoreboardTags, Collection<String> pdcKeys) {
        if (type != null) {
            switch (type) {
                case WITHER, ENDER_DRAGON, WARDEN, ELDER_GUARDIAN, EVOKER, RAVAGER -> {
                    return true;
                }
                default -> {}
            }
        }
        if (containsSpecialMarker(scoreboardTags)) {
            return true;
        }
        return containsSpecialMarker(pdcKeys);
    }

    public static boolean shouldDrop(
            boolean guaranteed, int lootingLevel, PetRpgSettings settings, double roll01) {
        if (guaranteed) {
            return true;
        }
        if (settings == null || !Double.isFinite(roll01) || roll01 < 0.0d) {
            return false;
        }
        double chance =
                PetRpgMath.shardDropChance(
                        false,
                        lootingLevel,
                        settings.shardDropChance(),
                        settings.shardLootingBonusPerLevel(),
                        settings.shardDropMaxChance());
        return roll01 < chance;
    }

    private static boolean containsSpecialMarker(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String raw : values) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String norm = raw.toLowerCase(Locale.ROOT);
            if (norm.contains("fugu_raid_boss_pillar")) {
                continue;
            }
            int colon = norm.indexOf(':');
            String local = colon >= 0 ? norm.substring(colon + 1) : norm;
            if (norm.contains("fugu_crazy")
                    || norm.contains("fugu_combat_crazy_elite")
                    || norm.contains("fugu_mob_tier")
                    || "fugu_raid_boss".equals(local)) {
                return true;
            }
        }
        return false;
    }
}
