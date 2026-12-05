package dev.fugu.villager;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Dedicated InventoryHolder for /shop hub and cross-trader search results. */
public final class ShopHubHolder implements InventoryHolder {
    public enum View {
        HUB,
        SEARCH
    }

    private final UUID playerId;
    private final View view;
    private final String query;
    private int page;
    private Inventory inventory;

    public ShopHubHolder(UUID playerId, View view, String query, int page) {
        this.playerId = playerId;
        this.view = view == null ? View.HUB : view;
        this.query = query;
        this.page = Math.max(0, page);
    }

    public UUID playerId() {
        return playerId;
    }

    public View view() {
        return view;
    }

    public String query() {
        return query;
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
