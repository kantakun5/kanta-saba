package dev.fugu.tv.furniture;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pre-DB synchronous cell barrier on the main thread. Registered before the
 * tv-db-writer transaction, promoted to TvSpatialLockIndex only after explicit
 * DB commit success, and never released on CAS-unknown outcomes.
 */
public final class PendingCellBarrier {

    private final Map<TvSpatialLockIndex.CellKey, String> opByCell = new HashMap<>();
    private final Map<String, List<TvSpatialLockIndex.CellKey>> cellsByOp = new HashMap<>();

    /** Atomically registers all cells; rolls back its own partial inserts on conflict. */
    public synchronized boolean tryRegister(String opId, Collection<TvSpatialLockIndex.CellKey> cells) {
        List<TvSpatialLockIndex.CellKey> inserted = new ArrayList<>();
        for (TvSpatialLockIndex.CellKey c : cells) {
            String existing = opByCell.get(c);
            if (existing != null && !existing.equals(opId)) {
                for (TvSpatialLockIndex.CellKey rollback : inserted) {
                    opByCell.remove(rollback, opId);
                }
                return false;
            }
            if (existing == null) {
                opByCell.put(c, opId);
                inserted.add(c);
            }
        }
        cellsByOp.computeIfAbsent(opId, k -> new ArrayList<>()).addAll(cells);
        return true;
    }

    /** Promotion after explicit DB commit success: pending entries are handed to the persistent index. */
    public synchronized List<TvSpatialLockIndex.CellKey> promote(String opId) {
        List<TvSpatialLockIndex.CellKey> cells = cellsByOp.remove(opId);
        if (cells == null) {
            return List.of();
        }
        for (TvSpatialLockIndex.CellKey c : cells) {
            opByCell.remove(c, opId);
        }
        return List.copyOf(cells);
    }

    /** Release is allowed only on explicit failure/rollback confirmation, never on unknown CAS. */
    public synchronized void release(String opId) {
        List<TvSpatialLockIndex.CellKey> cells = cellsByOp.remove(opId);
        if (cells != null) {
            for (TvSpatialLockIndex.CellKey c : cells) {
                opByCell.remove(c, opId);
            }
        }
    }

    public synchronized boolean isBlocked(TvSpatialLockIndex.CellKey cell) {
        return opByCell.containsKey(cell);
    }

    public synchronized boolean hasAnyBlocked(Collection<TvSpatialLockIndex.CellKey> cells) {
        for (TvSpatialLockIndex.CellKey c : cells) {
            if (isBlocked(c)) {
                return true;
            }
        }
        return false;
    }

    public synchronized String opFor(TvSpatialLockIndex.CellKey cell) {
        return opByCell.get(cell);
    }

    public synchronized boolean hasOp(String opId) {
        return cellsByOp.containsKey(opId);
    }

    public synchronized int pendingCount() {
        return opByCell.size();
    }
}
