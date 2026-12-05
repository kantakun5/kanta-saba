package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/** Pure selection state, payment lock, and atomic partitioning for {@link DeathEscrow}. */
final class DeathEscrowSelection {
    record IndexPartition(List<Integer> selectedIndices, List<Integer> unselectedIndices) {}

    record Partition<T>(List<T> selected, List<T> unselected) {}

    private final boolean[] occupied;
    private final Set<Integer> selected = new HashSet<>();
    private final AtomicBoolean settled = new AtomicBoolean(false);
    private final AtomicBoolean paying = new AtomicBoolean(false);

    DeathEscrowSelection(boolean[] occupiedSlots, boolean alreadyClosed) {
        this.occupied = occupiedSlots.clone();
        if (alreadyClosed) {
            this.settled.set(true);
        }
    }

    boolean isPaying() {
        return paying.get();
    }

    boolean tryStartPaying(boolean open) {
        if (!open || settled.get()) {
            return false;
        }
        return paying.compareAndSet(false, true);
    }

    void finishPaying() {
        paying.set(false);
    }

    boolean trySettle() {
        return settled.compareAndSet(false, true);
    }

    void markClosed() {
        settled.set(true);
    }

    synchronized boolean toggleSelected(int index, boolean open) {
        if (paying.get() || settled.get() || !open) {
            return false;
        }
        if (index < 0 || index >= occupied.length || !occupied[index]) {
            return false;
        }
        if (selected.contains(index)) {
            selected.remove(index);
        } else {
            selected.add(index);
        }
        return true;
    }

    synchronized boolean isSelected(int index) {
        return selected.contains(index);
    }

    synchronized void selectAll(boolean open) {
        if (paying.get() || settled.get() || !open) {
            return;
        }
        selected.clear();
        for (int i = 0; i < occupied.length; i++) {
            if (occupied[i]) {
                selected.add(i);
            }
        }
    }

    synchronized void clearSelection(boolean open) {
        if (paying.get() || settled.get() || !open) {
            return;
        }
        selected.clear();
    }

    synchronized IndexPartition partitionIndices() {
        List<Integer> sel = new ArrayList<>();
        List<Integer> unsel = new ArrayList<>();
        for (int i = 0; i < occupied.length; i++) {
            if (!occupied[i]) {
                continue;
            }
            if (selected.contains(i)) {
                sel.add(i);
            } else {
                unsel.add(i);
            }
        }
        return new IndexPartition(List.copyOf(sel), List.copyOf(unsel));
    }

    synchronized <T> Partition<T> snapshot(List<T> items, UnaryOperator<T> copy) {
        IndexPartition idx = partitionIndices();
        List<T> sel = new ArrayList<>(idx.selectedIndices().size());
        for (int i : idx.selectedIndices()) {
            sel.add(copy.apply(items.get(i)));
        }
        List<T> unsel = new ArrayList<>(idx.unselectedIndices().size());
        for (int i : idx.unselectedIndices()) {
            unsel.add(copy.apply(items.get(i)));
        }
        return new Partition<>(List.copyOf(sel), List.copyOf(unsel));
    }
}
