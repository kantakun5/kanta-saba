package dev.fugu.potions;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionType;

public final class PotionItems {
    private final NamespacedKey kindKey;
    private final PotionTuning tuning;

    public PotionItems(Plugin plugin) {
        this(plugin, PotionTuning.defaults());
    }

    public PotionItems(Plugin plugin, PotionTuning tuning) {
        this.kindKey = new NamespacedKey(plugin, "kind");
        this.tuning = tuning == null ? PotionTuning.defaults() : tuning;
    }

    public ItemStack create(PotionKind kind, int count) {
        ItemStack stack = new ItemStack(Material.POTION, count);
        PotionMeta meta = (PotionMeta) stack.getItemMeta();
        meta.setBasePotionType(PotionType.THICK);
        meta.clearCustomEffects();
        meta.setColor(PotionFeedback.liquid(kind));
        meta.displayName(PotionFeedback.itemName(kind));
        meta.lore(PotionFeedback.lore(kind, tuning));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind.id());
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
        String id = meta.getPersistentDataContainer().get(kindKey, PersistentDataType.STRING);
        return PotionKind.byId(id);
    }
}
