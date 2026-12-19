package dev.fugu.chatai.data;

import java.util.List;
import org.bukkit.entity.Player;

/**
 * Main-thread inventory aggregator: Material catalog names and counts only (main inventory,
 * armor, offhand and ender chest). Custom display names, Lore, book contents and NBT are
 * never read into the aggregate.
 */
public final class InventoryReader {

    public InventoryReader() {}

    public List<PlayerDataSnapshot.MaterialCount> readAggregates(Player player) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
