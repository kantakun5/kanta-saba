package dev.fugu.raid;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Marker {@link InventoryHolder} for {@link RaidStatsGui}. */
public final class RaidStatsHolder implements InventoryHolder {
    private final UUID viewerId;
    private Inventory inventory;

    public RaidStatsHolder(UUID viewerId) {
        this.viewerId = Objects.requireNonNull(viewerId, "viewerId");
    }

    public UUID viewerId() {
        return viewerId;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
