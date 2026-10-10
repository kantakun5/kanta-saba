package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

/** One death escrow session (D-035 / D-050). */
public final class DeathEscrow {
    public enum Status {
        OPEN,
        CLOSED
    }

    private final UUID escrowId;
    private final UUID playerId;
    private final String worldName;
    private final double x;
    private final double y;
    private final double z;
    private final long createdAtMs;
    private final long expiresAtMs;
    private final List<ItemStack> items;
    private final Set<Integer> selected = new HashSet<>();
    private Status status;
    private final AtomicBoolean settled = new AtomicBoolean(false);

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
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                this.items.add(null);
            } else {
                this.items.add(stack.clone());
            }
        }
        this.status = status;
        if (status == Status.CLOSED) {
            this.settled.set(true);
        }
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
        return List.copyOf(items);
    }

    public Status status() {
        return status;
    }

    public boolean isOpen() {
        return status == Status.OPEN && System.currentTimeMillis() < expiresAtMs;
    }

    public boolean toggleSelected(int index) {
        if (index < 0 || index >= items.size()) {
            return false;
        }
        if (DeathKeepPricing.isEmpty(items.get(index))) {
            return false;
        }
        if (selected.contains(index)) {
            selected.remove(index);
        } else {
            selected.add(index);
        }
        return true;
    }

    public boolean isSelected(int index) {
        return selected.contains(index);
    }

    public void selectAll() {
        selected.clear();
        for (int i = 0; i < items.size(); i++) {
            if (!DeathKeepPricing.isEmpty(items.get(i))) {
                selected.add(i);
            }
        }
    }

    public void clearSelection() {
        selected.clear();
    }

    public List<ItemStack> selectedItems() {
        List<ItemStack> out = new ArrayList<>();
        for (int i : selected) {
            if (i >= 0 && i < items.size()) {
                ItemStack stack = items.get(i);
                if (!DeathKeepPricing.isEmpty(stack)) {
                    out.add(stack.clone());
                }
            }
        }
        return out;
    }

    public List<ItemStack> unselectedItems() {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (selected.contains(i)) {
                continue;
            }
            ItemStack stack = items.get(i);
            if (!DeathKeepPricing.isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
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
        return settled.compareAndSet(false, true);
    }

    public void markClosed() {
        settled.set(true);
        status = Status.CLOSED;
    }

    public Location toLocation(org.bukkit.World world) {
        return new Location(world, x, y, z);
    }
}
