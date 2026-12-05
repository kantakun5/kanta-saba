package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

/** One death escrow session (D-035 / D-050). */
public final class DeathEscrow {
    public enum Status {
        OPEN,
        CLOSED
    }

    public record SelectionSnapshot(List<ItemStack> selected, List<ItemStack> unselected) {}

    private final UUID escrowId;
    private final UUID playerId;
    private final String worldName;
    private final double x;
    private final double y;
    private final double z;
    private final long createdAtMs;
    private final long expiresAtMs;
    private final List<ItemStack> items;
    private final DeathEscrowSelection selection;
    private Status status;

    public DeathEscrow(
            UUID escrowId,
            UUID playerId,
            String worldName,
            double x,
            double y,
            double z,
            long createdAtMs,
            long expiresAtMs,
            List<ItemStack> items,
            Status status) {
        this.escrowId = escrowId;
        this.playerId = playerId;
        this.worldName = worldName;
        this.x = x;
        this.y = y;
        this.z = z;
        this.createdAtMs = createdAtMs;
        this.expiresAtMs = expiresAtMs;
        this.items = new ArrayList<>(items.size());
        boolean[] occupied = new boolean[items.size()];
        for (int i = 0; i < items.size(); i++) {
            ItemStack stack = items.get(i);
            if (DeathKeepPricing.isEmpty(stack)) {
                this.items.add(null);
            } else {
                this.items.add(stack.clone());
                occupied[i] = true;
            }
        }
        this.status = status;
        this.selection = new DeathEscrowSelection(occupied, status == Status.CLOSED);
    }

    public UUID escrowId() {
        return escrowId;
    }

    public UUID playerId() {
        return playerId;
    }

    public String worldName() {
        return worldName;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public long createdAtMs() {
        return createdAtMs;
    }

    public long expiresAtMs() {
        return expiresAtMs;
    }

    public List<ItemStack> items() {
        return Collections.unmodifiableList(new ArrayList<>(items));
    }

    public Status status() {
        return status;
    }

    public boolean isOpen() {
        return status == Status.OPEN && System.currentTimeMillis() < expiresAtMs;
    }

    public boolean isPaying() {
        return selection.isPaying();
    }

    public boolean tryStartPaying() {
        return selection.tryStartPaying(isOpen());
    }

    public void finishPaying() {
        selection.finishPaying();
    }

    public boolean toggleSelected(int index) {
        return selection.toggleSelected(index, isOpen());
    }

    public boolean isSelected(int index) {
        return selection.isSelected(index);
    }

    public void selectAll() {
        selection.selectAll(isOpen());
    }

    public void clearSelection() {
        selection.clearSelection(isOpen());
    }

    public SelectionSnapshot snapshotSelection() {
        DeathEscrowSelection.Partition<ItemStack> part = selection.snapshot(items, ItemStack::clone);
        return new SelectionSnapshot(part.selected(), part.unselected());
    }

    public List<ItemStack> selectedItems() {
        return snapshotSelection().selected();
    }

    public List<ItemStack> unselectedItems() {
        return snapshotSelection().unselected();
    }

    public List<ItemStack> allItems() {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : items) {
            if (!DeathKeepPricing.isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
    }

    /** First caller wins. Prevents double-give / double-drop. */
    public boolean trySettle() {
        return selection.trySettle();
    }

    public void markClosed() {
        selection.markClosed();
        status = Status.CLOSED;
    }

    public Location toLocation(org.bukkit.World world) {
        return new Location(world, x, y, z);
    }
}
