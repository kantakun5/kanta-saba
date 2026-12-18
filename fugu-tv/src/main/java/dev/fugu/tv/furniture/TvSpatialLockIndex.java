package dev.fugu.tv.furniture;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Main-thread cell index: OCCUPIED is unique per cell; SUPPORT carries a
 * per-TV reference count (multiple TVs may share a support cell).
 */
public final class TvSpatialLockIndex {

    public record CellKey(UUID worldUuid, int x, int y, int z, String kind) {
        public static final String OCCUPIED = "OCCUPIED";
        public static final String SUPPORT = "SUPPORT";

        public CellKey {
            if (worldUuid == null || kind == null) {
                throw new IllegalArgumentException("cell key fields required");
            }
        }

        public static CellKey occupied(UUID world, int x, int y, int z) {
            return new CellKey(world, x, y, z, OCCUPIED);
        }

        public static CellKey support(UUID world, int x, int y, int z) {
            return new CellKey(world, x, y, z, SUPPORT);
        }

        public CellKey withKind(String k) {
            return new CellKey(worldUuid, x, y, z, k);
        }
    }

    private final Map<CellKey, String> occupiedByCell = new HashMap<>();
    private final Map<CellKey, Map<String, Integer>> supportByCell = new HashMap<>();
    private final Map<String, Set<CellKey>> occupiedByTv = new HashMap<>();
    private final Map<String, Set<CellKey>> supportByTv = new HashMap<>();

    public synchronized boolean tryRegister(String tvId, String opId,
            Collection<CellKey> occupiedCells, Collection<CellKey> supportCells) {
        for (CellKey c : occupiedCells) {
            String owner = occupiedByCell.get(c);
            if (owner != null && !owner.equals(tvId)) {
                return false;
            }
        }
        register(tvId, occupiedCells, supportCells);
        return true;
    }

    public synchronized void register(String tvId, Collection<CellKey> occupiedCells,
            Collection<CellKey> supportCells) {
        Set<CellKey> occ = occupiedByTv.computeIfAbsent(tvId, k -> new HashSet<>());
        for (CellKey c : occupiedCells) {
            occupiedByCell.put(c, tvId);
            occ.add(c);
        }
        Set<CellKey> sup = supportByTv.computeIfAbsent(tvId, k -> new HashSet<>());
        for (CellKey c : supportCells) {
            supportByCell.computeIfAbsent(c, k -> new HashMap<>()).merge(tvId, 1, Integer::sum);
            sup.add(c);
        }
    }

    public synchronized void unregister(String tvId) {
        Set<CellKey> occ = occupiedByTv.remove(tvId);
        if (occ != null) {
            for (CellKey c : occ) {
                occupiedByCell.remove(c, tvId);
            }
        }
        Set<CellKey> sup = supportByTv.remove(tvId);
        if (sup != null) {
            for (CellKey c : sup) {
                Map<String, Integer> refs = supportByCell.get(c);
                if (refs != null) {
                    refs.remove(tvId);
                    if (refs.isEmpty()) {
                        supportByCell.remove(c);
                    }
                }
            }
        }
    }

    public synchronized boolean isOccupied(CellKey cell) {
        return occupiedByCell.containsKey(cell);
    }

    public synchronized boolean isSupport(CellKey cell) {
        return supportByCell.containsKey(cell);
    }

    public synchronized boolean isProtected(CellKey cell) {
        return isOccupied(cell.withKind(CellKey.OCCUPIED)) || isSupport(cell.withKind(CellKey.SUPPORT));
    }

    public synchronized boolean hasAnyProtected(Collection<CellKey> cells) {
        for (CellKey c : cells) {
            if (isProtected(c)) {
                return true;
            }
        }
        return false;
    }

    public synchronized String occupyingTv(CellKey cell) {
        return occupiedByCell.get(cell.withKind(CellKey.OCCUPIED));
    }

    public synchronized int supportRefCount(CellKey cell) {
        Map<String, Integer> refs = supportByCell.get(cell.withKind(CellKey.SUPPORT));
        return refs == null ? 0 : refs.size();
    }

    public synchronized Set<CellKey> occupiedCellsOf(String tvId) {
        return Set.copyOf(occupiedByTv.getOrDefault(tvId, Set.of()));
    }

    public synchronized Set<CellKey> supportCellsOf(String tvId) {
        return Set.copyOf(supportByTv.getOrDefault(tvId, Set.of()));
    }

    public synchronized void clear() {
        occupiedByCell.clear();
        supportByCell.clear();
        occupiedByTv.clear();
        supportByTv.clear();
    }

    public synchronized int occupiedCount() {
        return occupiedByCell.size();
    }

    public synchronized int supportCount() {
        return supportByCell.size();
    }
}
