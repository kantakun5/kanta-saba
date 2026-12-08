package dev.fugu.potions;

import java.util.List;
import org.bukkit.inventory.ItemStack;

/** Shop and brew access to extreme potions. Registered while FuguPotions is enabled. */
public interface PotionItemService {
    /**
     * Same item as {@code /fugupotion give}, or null when the kind is unknown, disabled, or {@code amount}
     * is outside 1..99.
     */
    ItemStack create(String kindId, int amount);

    /** Enabled kind ids, in {@link PotionKind} order. */
    List<String> kinds();

    /**
     * Enabled shop item ids (all potion kinds plus optional placeable items such as {@code alchemy_cauldron}).
     */
    default List<String> shopKinds() {
        return kinds();
    }

    /** Display name for a shop/potion id. */
    default String displayName(String kindId) {
        PotionKind k = PotionKind.byId(kindId);
        return k == null ? (kindId == null ? "" : kindId) : PotionTexts.name(k);
    }

    /** True when the stack carries a Fugu kind id (or custom cauldron item), including a kind turned off in config. */
    boolean isFuguPotion(ItemStack stack);

    /**
     * Shop price in whole fugu coins for an enabled kind that is for sale, otherwise 0.
     * Callers convert to minor units with their own currency scale.
     */
    long price(String kindId);
}
