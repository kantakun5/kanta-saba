package dev.fugu.raid;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable output of the module layout generator. */
public record RaidLayout(
        int width,
        int depth,
        long seed,
        RaidCell entrance,
        RaidCell exit,
        List<RaidCell> cells,
        Map<RaidCell, Set<RaidDirection>> connections,
        Map<RaidCell, RaidModuleType> types) {

    public RaidLayout {
        cells = List.copyOf(cells);
        connections = Map.copyOf(connections);
        types = Map.copyOf(types);
    }

    public Set<RaidDirection> connections(RaidCell cell) {
        return connections.getOrDefault(cell, Set.of());
    }

    public RaidModuleType type(RaidCell cell) {
        return types.getOrDefault(cell, RaidModuleType.CORRIDOR);
    }

    public boolean connected(RaidCell cell, RaidDirection direction) {
        return connections(cell).contains(direction);
    }

    public int degree(RaidCell cell) {
        return connections(cell).size();
    }
}
