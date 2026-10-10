package dev.fugu.bags;

import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.bukkit.inventory.ItemStack;

/** Runtime query used by deathkeep / shop (softdepend). */
public interface BagQueryService {
    boolean isBag(ItemStack stack);

    boolean isEmptyBag(ItemStack stack);

    boolean isFilledBag(ItemStack stack);

    String rarityName(ItemStack stack);

    /** New empty instance. Null if rarity is unknown. */
    ItemStack createEmptyBag(String rarity);

    /** Drop the store row after an empty bag is bought back. */
    boolean retireIfEmpty(ItemStack stack);

    UUID instanceId(ItemStack stack);

    void lockEscrow(ItemStack stack);

    void unlockEscrow(ItemStack stack);

    void closeOpenView(UUID instanceId);

    /** Quote each stored prototype at amount 1, then multiply by virtual count. */
    long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit);

    int usedSlots(ItemStack bag);

    int slotCount(ItemStack bag);

    List<BagInstance.PreviewLine> contentsPreview(ItemStack bag, int maxLines);
}
