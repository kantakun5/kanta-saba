package dev.fugu.crafting;

import java.util.Optional;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Inventory holder tracking the active view, selected slot, and cached balance for /craftlevel GUI. */
final class CraftGuiHolder implements InventoryHolder {
    enum View {
        MAIN,
        CATALOG,
        ODDS
    }

    private View view;
    private int selectedPlayerSlot;
    private Inventory inventory;
    private boolean economyAvailable;
    private Optional<Long> cachedBalanceMinor = Optional.empty();
    private boolean balanceLoaded;

    CraftGuiHolder(View view, int selectedPlayerSlot) {
        this.view = view == null ? View.MAIN : view;
        this.selectedPlayerSlot = Math.max(0, selectedPlayerSlot);
    }

    View view() {
        return view;
    }

    void setView(View view) {
        if (view != null) {
            this.view = view;
        }
    }

    int selectedPlayerSlot() {
        return selectedPlayerSlot;
    }

    void setSelectedPlayerSlot(int selectedPlayerSlot) {
        this.selectedPlayerSlot = Math.max(0, selectedPlayerSlot);
    }

    boolean economyAvailable() {
        return economyAvailable;
    }

    Optional<Long> cachedBalanceMinor() {
        return cachedBalanceMinor;
    }

    boolean balanceLoaded() {
        return balanceLoaded;
    }

    void setBalanceCache(boolean economyAvailable, Optional<Long> cachedBalanceMinor) {
        this.economyAvailable = economyAvailable;
        this.cachedBalanceMinor = cachedBalanceMinor == null ? Optional.empty() : cachedBalanceMinor;
        this.balanceLoaded = true;
    }

    void copyBalanceFrom(CraftGuiHolder other) {
        if (other == null || !other.balanceLoaded) {
            return;
        }
        setBalanceCache(other.economyAvailable, other.cachedBalanceMinor);
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
