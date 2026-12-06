package dev.fugu.mob.koma;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

/** InventoryHolder marker preventing item theft/drag in all Koma Battle 54-slot GUIs. */
public final class KomaGuiHolder implements InventoryHolder {
    public enum ScreenMode {
        SELECTING,
        RESELECTING,
        ANIMATING_BATTLE,
        RESULT
    }

    private final String encounterId;
    private final UUID viewerId;
    private ScreenMode mode;
    private Inventory inventory;

    public KomaGuiHolder(String encounterId, UUID viewerId, ScreenMode mode) {
        this.encounterId = encounterId;
        this.viewerId = viewerId;
        this.mode = mode;
    }

    void attach(Inventory inventory) {
        this.inventory = inventory;
    }

    public String encounterId() {
        return encounterId;
    }

    public UUID viewerId() {
        return viewerId;
    }

    public ScreenMode mode() {
        return mode;
    }

    void setMode(ScreenMode mode) {
        this.mode = mode;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
