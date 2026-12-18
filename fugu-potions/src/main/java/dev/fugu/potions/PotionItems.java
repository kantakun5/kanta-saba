package dev.fugu.potions;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionType;

public final class PotionItems {
    public static final NamespacedKey CONCENTRATED_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:concentrated"));
    public static final NamespacedKey ALCHEMY_CAULDRON_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:alchemy_cauldron"));
    public static final NamespacedKey FURNACE_ITEM_MODEL =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:alchemy_furnace_item"));

    private final NamespacedKey kindKey;
    private final PotionTuning tuning;

    public PotionItems(Plugin plugin) {
        this(plugin, PotionTuning.defaults());
    }

    public PotionItems(Plugin plugin, PotionTuning tuning) {
        this.kindKey = plugin == null
                ? new NamespacedKey("fugu_potions", "kind")
                : new NamespacedKey(plugin, "kind");
        this.tuning = tuning == null ? PotionTuning.defaults() : tuning;
    }

    public ItemStack create(PotionKind kind, int count) {
        return create(kind, count, false);
    }

    public ItemStack create(PotionKind kind, int count, boolean concentrated) {
        ItemStack stack = new ItemStack(Material.POTION, count);
        PotionMeta meta = (PotionMeta) stack.getItemMeta();
        meta.setBasePotionType(PotionType.THICK);
        meta.clearCustomEffects();
        meta.setColor(PotionFeedback.liquid(kind));
        meta.displayName(PotionFeedback.itemName(kind, concentrated));
        meta.lore(PotionFeedback.lore(kind, tuning, concentrated));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind.id());
        if (concentrated) {
            meta.getPersistentDataContainer().set(CONCENTRATED_KEY, PersistentDataType.BYTE, (byte) 1);
        }
        BossPotionSpecs.stampBossPrepMarker(kind, meta.getPersistentDataContainer());
        stack.setItemMeta(meta);
        return stack;
    }

    public PotionKind kindOf(ItemStack stack) {
        if (stack == null || stack.getType() != Material.POTION || !stack.hasItemMeta()) {
            return null;
        }
        if (!(stack.getItemMeta() instanceof PotionMeta meta)) {
            return null;
        }
        return kindOfPdc(meta.getPersistentDataContainer());
    }

    public PotionKind kindOfPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return null;
        }
        String id = pdc.get(kindKey, PersistentDataType.STRING);
        return PotionKind.byId(id);
    }

    public boolean isConcentrated(ItemStack stack) {
        if (stack == null || stack.getType() != Material.POTION || !stack.hasItemMeta()) {
            return false;
        }
        if (!(stack.getItemMeta() instanceof PotionMeta meta)) {
            return false;
        }
        Byte flag = meta.getPersistentDataContainer().get(CONCENTRATED_KEY, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public ItemStack createCauldronItem(int count) {
        ItemStack stack = new ItemStack(Material.CAULDRON, Math.max(1, count));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(FURNACE_ITEM_MODEL);
            meta.displayName(PotionFeedback.cauldronName());
            meta.lore(PotionFeedback.cauldronLore());
            meta.getPersistentDataContainer().set(ALCHEMY_CAULDRON_KEY, PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public boolean isCauldronItem(ItemStack stack) {
        if (stack == null || stack.getType() != Material.CAULDRON || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isCauldronPdc(meta.getPersistentDataContainer());
    }

    public boolean isAlchemyCauldronItem(ItemStack stack) {
        return isCauldronItem(stack);
    }

    public boolean isCauldronPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        Byte flag = pdc.get(ALCHEMY_CAULDRON_KEY, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public boolean isFuguItem(Material type, PersistentDataContainerView pdc) {
        if (type == Material.POTION) {
            return kindOfPdc(pdc) != null;
        }
        if (type == Material.CAULDRON) {
            return isCauldronPdc(pdc);
        }
        return false;
    }
}
