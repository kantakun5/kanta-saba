package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

/** One death escrow session (D-035 / D-050). */
public final class DeathEscrow {
    public enum Status {
        OPEN,
        PAID,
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
    private final Set<Integer> paidIndices = new TreeSet<>();
    private final Set<Integer> deliveredIndices = new LinkedHashSet<>();
    private boolean unselectedDropped;
    private UUID pendingAttemptId;
    private long pendingAttemptMinor;
    private final Set<Integer> pendingAttemptIndices = new TreeSet<>();
    private Status status;
    private final AtomicBoolean settled = new AtomicBoolean(false);
    private final AtomicBoolean paying = new AtomicBoolean(false);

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
        this(
                escrowId,
                playerId,
                worldName,
                x,
                y,
                z,
                createdAtMs,
                expiresAtMs,
                items,
                status,
                Set.of(),
                Set.of(),
                false);
    }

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
            Status status,
            Set<Integer> paidIndices,
            Set<Integer> deliveredIndices,
            boolean unselectedDropped) {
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
        if (paidIndices != null) {
            for (Integer idx : paidIndices) {
                if (idx != null && idx >= 0 && idx < this.items.size()) {
                    this.paidIndices.add(idx);
                }
            }
        }
        if (deliveredIndices != null) {
            for (Integer idx : deliveredIndices) {
                if (idx != null && idx >= 0 && idx < this.items.size()) {
                    this.deliveredIndices.add(idx);
                }
            }
        }
        this.unselectedDropped = unselectedDropped;
        this.status = status;
        if (status == Status.PAID || status == Status.CLOSED) {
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

    public boolean isPaying() {
        return paying.get();
    }

    public void setPaying(boolean value) {
        paying.set(value);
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

    public Set<Integer> selectedIndicesSnapshot() {
        return Set.copyOf(selected);
    }

    public List<ItemStack> selectedItems() {
        return itemsAt(selected);
    }

    public List<ItemStack> itemsAt(Set<Integer> indices) {
        List<ItemStack> out = new ArrayList<>();
        if (indices == null || indices.isEmpty()) {
            return out;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!indices.contains(i)) {
                continue;
            }
            ItemStack stack = items.get(i);
            if (!DeathKeepPricing.isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
    }

    public List<ItemStack> unselectedItems() {
        return unselectedItems(selected);
    }

    public record IndexedItem(int index, ItemStack item) {}

    public List<ItemStack> unselectedItems(Set<Integer> excludedIndices) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (excludedIndices != null && excludedIndices.contains(i)) {
                continue;
            }
            ItemStack stack = items.get(i);
            if (!DeathKeepPricing.isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
    }

    public List<IndexedItem> unselectedIndexedItems(Set<Integer> excludedIndices) {
        List<IndexedItem> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (excludedIndices != null && excludedIndices.contains(i)) {
                continue;
            }
            ItemStack stack = items.get(i);
            if (!DeathKeepPricing.isEmpty(stack)) {
                out.add(new IndexedItem(i, stack.clone()));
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

    public boolean isSettled() {
        return settled.get();
    }

    public boolean isPaid() {
        return status == Status.PAID;
    }

    public String deliveryToken(int index) {
        return escrowId + ":" + index;
    }

    public synchronized Set<Integer> paidIndicesSnapshot() {
        return Set.copyOf(paidIndices);
    }

    public synchronized Set<Integer> deliveredIndicesSnapshot() {
        return Set.copyOf(deliveredIndices);
    }

    public synchronized boolean isUnselectedDropped() {
        return unselectedDropped;
    }

    synchronized void markPaid(Set<Integer> indices) {
        settled.set(true);
        status = Status.PAID;
        paidIndices.clear();
        if (indices != null) {
            for (Integer idx : indices) {
                if (idx != null
                        && idx >= 0
                        && idx < items.size()
                        && !DeathKeepPricing.isEmpty(items.get(idx))) {
                    paidIndices.add(idx);
                }
            }
        }
        deliveredIndices.clear();
        unselectedDropped = false;
    }

    synchronized void revertPaidToOpenKeepSettled() {
        status = Status.OPEN;
        paidIndices.clear();
        deliveredIndices.clear();
        unselectedDropped = false;
    }

    /** Clears {@code settled} ONLY when pre-delivery zero-coin persistence failed with zero charge. */
    void resetSettledOnPrePersistFailure() {
        settled.set(false);
    }

    synchronized void revertClosedToPaid() {
        settled.set(true);
        status = Status.PAID;
    }

    public synchronized boolean isItemDelivered(int index) {
        return deliveredIndices.contains(index);
    }

    public synchronized boolean markItemDelivered(int index) {
        return deliveredIndices.add(index);
    }

    public synchronized boolean markUnselectedDropped() {
        if (unselectedDropped) {
            return false;
        }
        unselectedDropped = true;
        return true;
    }

    synchronized void revertUnselectedDropped() {
        unselectedDropped = false;
    }

    public synchronized boolean hasPendingAttempt() {
        return pendingAttemptId != null;
    }

    public synchronized UUID pendingAttemptId() {
        return pendingAttemptId;
    }

    public synchronized long pendingAttemptMinor() {
        return pendingAttemptMinor;
    }

    public synchronized Set<Integer> pendingAttemptIndicesSnapshot() {
        return Set.copyOf(pendingAttemptIndices);
    }

    public synchronized String pendingAttemptIdem() {
        return pendingAttemptId == null ? null : "deathkeep-" + escrowId + "-" + pendingAttemptId;
    }

    synchronized void setPendingAttempt(UUID attemptId, long minor, Set<Integer> indices) {
        this.pendingAttemptId = attemptId;
        this.pendingAttemptMinor = Math.max(0L, minor);
        this.pendingAttemptIndices.clear();
        if (indices != null) {
            for (Integer idx : indices) {
                if (idx != null && idx >= 0 && idx < items.size()) {
                    this.pendingAttemptIndices.add(idx);
                }
            }
        }
    }

    synchronized void clearPendingAttempt() {
        this.pendingAttemptId = null;
        this.pendingAttemptMinor = 0L;
        this.pendingAttemptIndices.clear();
    }

    public synchronized boolean isAllPaidDelivered() {
        for (Integer idx : paidIndices) {
            if (idx != null
                    && idx >= 0
                    && idx < items.size()
                    && !DeathKeepPricing.isEmpty(items.get(idx))
                    && !deliveredIndices.contains(idx)) {
                return false;
            }
        }
        return true;
    }

    public synchronized boolean isReadyToClose() {
        return status == Status.PAID && unselectedDropped && isAllPaidDelivered();
    }

    public void markClosed() {
        settled.set(true);
        status = Status.CLOSED;
    }

    /**
     * Reverts {@link Status#CLOSED} back to {@link Status#OPEN} when synchronous persistence fails,
     * while keeping {@code settled=true} to block in-process re-settlement.
     */
    void revertClosedKeepSettled() {
        status = Status.OPEN;
    }

    public Location toLocation(org.bukkit.World world) {
        return new Location(world, x, y, z);
    }
}
