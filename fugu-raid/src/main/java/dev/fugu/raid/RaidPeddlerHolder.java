package dev.fugu.raid;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Marker {@link InventoryHolder} for the in-raid Wandering Peddler barter GUI (B-173). */
public final class RaidPeddlerHolder implements InventoryHolder {
    private final UUID viewerId;
    private final String runId;
    private Inventory inventory;

    public RaidPeddlerHolder(UUID viewerId, String runId) {
        this.viewerId = Objects.requireNonNull(viewerId, "viewerId");
        this.runId = Objects.requireNonNull(runId, "runId");
    }

    public UUID viewerId() {
        return viewerId;
    }

    public String runId() {
        return runId;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
