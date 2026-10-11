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

    /** True when the stack carries a Fugu kind id, including a kind turned off in config. */
    boolean isFuguPotion(ItemStack stack);

    /**
     * Shop price in whole fugu coins for an enabled kind that is for sale, otherwise 0.
     * Callers convert to minor units with their own currency scale.
     */
    long price(String kindId);
}
