package dev.fugu.villager;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Dedicated InventoryHolder for fixed-trader and vanilla-villager trade GUIs. */
public final class TraderGuiHolder implements InventoryHolder {
    private final UUID playerId;
    private final UUID villagerId;
    private final String traderId;
    private VillagerTradeGui.Tab tab;
    private int page;
    private Inventory inventory;

    public TraderGuiHolder(
            UUID playerId,
            UUID villagerId,
            String traderId,
            VillagerTradeGui.Tab tab,
            int page) {
        this.playerId = playerId;
        this.villagerId = villagerId;
        this.traderId = traderId;
        this.tab = tab == null ? VillagerTradeGui.Tab.BUY : tab;
        this.page = Math.max(0, page);
    }

    public UUID playerId() {
        return playerId;
    }

    public UUID villagerId() {
        return villagerId;
    }

    public String traderId() {
        return traderId;
    }

    public boolean isFixedTrader() {
        return traderId != null;
    }

    public VillagerTradeGui.Tab tab() {
        return tab;
    }

    public void setTab(VillagerTradeGui.Tab tab) {
        this.tab = tab == null ? VillagerTradeGui.Tab.BUY : tab;
    }

    public int page() {
        return page;
    }

    public void setPage(int page) {
        this.page = Math.max(0, page);
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
