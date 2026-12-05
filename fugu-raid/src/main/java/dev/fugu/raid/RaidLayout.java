package dev.fugu.raid;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable output of the multi-floor module layout generator. */
public record RaidLayout(
        int width,
        int depth,
        int floorCount,
        int minRoomSize,
        int maxRoomSize,
        int floorSeparationX,
        long seed,
        RaidCell entrance,
        RaidCell exit,
        List<RaidCell> cells,
        Map<RaidCell, Set<RaidDirection>> connections,
        Map<RaidCell, RaidModuleType> types,
        Map<RaidCell, RaidRoomSize> roomSizes,
        List<RaidCell> elevatorCells) {

    public RaidLayout {
        Objects.requireNonNull(entrance, "entrance");
        Objects.requireNonNull(exit, "exit");
        cells = List.copyOf(cells);
        Map<RaidCell, Set<RaidDirection>> copiedConnections = new LinkedHashMap<>();
        for (Map.Entry<RaidCell, Set<RaidDirection>> entry : connections.entrySet()) {
            copiedConnections.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        connections = Map.copyOf(copiedConnections);
        types = Map.copyOf(types);
        roomSizes = roomSizes == null ? Map.of() : Map.copyOf(roomSizes);
        elevatorCells = elevatorCells == null ? List.of() : List.copyOf(elevatorCells);
    }

    /** Legacy single-floor constructor for P2 compatibility. */
    public RaidLayout(
            int width,
            int depth,
            long seed,
            RaidCell entrance,
            RaidCell exit,
            List<RaidCell> cells,
            Map<RaidCell, Set<RaidDirection>> connections,
            Map<RaidCell, RaidModuleType> types) {
        this(
                width,
                depth,
                1,
                16,
                16,
                Math.max(128, width * 16 + 32),
                seed,
                entrance,
                exit,
                cells,
                connections,
                types,
                defaultRoomSizes(cells, 16),
                List.of());
    }

    private static Map<RaidCell, RaidRoomSize> defaultRoomSizes(List<RaidCell> cells, int size) {
        if (cells == null || cells.isEmpty()) {
            return Map.of();
        }
        RaidRoomSize fixed = new RaidRoomSize(size, size);
        Map<RaidCell, RaidRoomSize> map = new LinkedHashMap<>(cells.size());
        for (RaidCell cell : cells) {
            map.put(cell, fixed);
        }
        return map;
    }

    public Set<RaidDirection> connections(RaidCell cell) {
        return connections.getOrDefault(cell, Set.of());
    }

    public RaidModuleType type(RaidCell cell) {
        return types.getOrDefault(cell, RaidModuleType.CORRIDOR);
    }

    public RaidRoomSize roomSize(RaidCell cell) {
        RaidRoomSize size = roomSizes.get(cell);
        if (size != null) {
            return size;
        }
        int fallback = Math.max(RaidRoomSize.MIN_SIZE, Math.min(RaidRoomSize.MAX_SIZE, maxRoomSize));
        return new RaidRoomSize(fallback, fallback);
    }

    public boolean connected(RaidCell cell, RaidDirection direction) {
        return connections(cell).contains(direction);
    }

    public int degree(RaidCell cell) {
        return connections(cell).size();
    }

    public List<RaidCell> cellsOnFloor(int floor) {
        return cells.stream().filter(cell -> cell.floor() == floor).toList();
    }

    public RaidCell cellAt(int floor, int x, int z) {
        for (RaidCell cell : cells) {
            if (cell.floor() == floor && cell.x() == x && cell.z() == z) {
                return cell;
            }
        }
        return null;
    }

    public int floorOriginX(int floor) {
        return RaidCoordinates.floorOriginX(floor, floorSeparationX);
    }

    public int cellStride() {
        return maxRoomSize;
    }

    public RaidCell secondaryExit() {
        for (RaidCell cell : cells) {
            if (types.get(cell) == RaidModuleType.SECONDARY_EXIT) {
                return cell;
            }
        }
        return null;
    }

    public List<RaidCell> secondaryExits() {
        return cells.stream()
                .filter(cell -> types.get(cell) == RaidModuleType.SECONDARY_EXIT)
                .toList();
    }

    public RaidCell bossArenaCell() {
        for (RaidCell cell : cells) {
            if (types.get(cell) == RaidModuleType.BOSS_ARENA) {
                return cell;
            }
        }
        return null;
    }
}
