package dev.fugu.raid;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Lethal-Company-style spanning tree with a few loops. */
public final class RaidLayoutGenerator {
    private static final double LOOP_CHANCE = 0.18;

    private RaidLayoutGenerator() {}

    public static RaidLayout generate(int width, int depth, long seed) {
        if (width < 2 || depth < 2) {
            throw new IllegalArgumentException("width/depth must be >= 2");
        }
        Random random = new Random(seed);
        RaidCell entrance = new RaidCell(0, 0);
        RaidCell exit = new RaidCell(width - 1, depth - 1);
        List<RaidCell> cells = new ArrayList<>(width * depth);
        Map<RaidCell, EnumSet<RaidDirection>> links = new LinkedHashMap<>();
        for (int z = 0; z < depth; z++) {
            for (int x = 0; x < width; x++) {
                RaidCell cell = new RaidCell(x, z);
                cells.add(cell);
                links.put(cell, EnumSet.noneOf(RaidDirection.class));
            }
        }

        Set<RaidCell> visited = new HashSet<>();
        Deque<RaidCell> stack = new ArrayDeque<>();
        stack.push(entrance);
        visited.add(entrance);
        while (!stack.isEmpty()) {
            RaidCell current = stack.peek();
            List<RaidDirection> candidates = new ArrayList<>(4);
            for (RaidDirection direction : RaidDirection.values()) {
                RaidCell next = current.plus(direction);
                if (next.x() >= 0
                        && next.x() < width
                        && next.z() >= 0
                        && next.z() < depth
                        && !visited.contains(next)) {
                    candidates.add(direction);
                }
            }
            if (candidates.isEmpty()) {
                stack.pop();
                continue;
            }
            RaidDirection direction = candidates.get(random.nextInt(candidates.size()));
            RaidCell next = current.plus(direction);
            link(links, current, direction);
            visited.add(next);
            stack.push(next);
        }

        for (RaidCell cell : cells) {
            for (RaidDirection direction : List.of(RaidDirection.EAST, RaidDirection.SOUTH)) {
                RaidCell next = cell.plus(direction);
                if (next.x() < 0 || next.x() >= width || next.z() < 0 || next.z() >= depth) {
                    continue;
                }
                if (links.get(cell).contains(direction)) {
                    continue;
                }
                if (random.nextDouble() < LOOP_CHANCE) {
                    link(links, cell, direction);
                }
            }
        }

        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        for (Map.Entry<RaidCell, EnumSet<RaidDirection>> entry : links.entrySet()) {
            connections.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        Map<RaidCell, RaidModuleType> types = new HashMap<>();
        for (RaidCell cell : cells) {
            RaidModuleType type;
            if (cell.equals(entrance)) {
                type = RaidModuleType.ENTRANCE;
            } else if (cell.equals(exit)) {
                type = RaidModuleType.EXIT;
            } else {
                int degree = connections.get(cell).size();
                if (degree <= 1) {
                    type = RaidModuleType.LOOT;
                } else if (degree == 2) {
                    type = RaidModuleType.CORRIDOR;
                } else {
                    type = RaidModuleType.JUNCTION;
                }
            }
            types.put(cell, type);
        }
        return new RaidLayout(
                width,
                depth,
                seed,
                entrance,
                exit,
                cells,
                connections,
                types);
    }

    private static void link(
            Map<RaidCell, EnumSet<RaidDirection>> links,
            RaidCell cell,
            RaidDirection direction) {
        RaidCell next = cell.plus(direction);
        links.get(cell).add(direction);
        links.get(next).add(direction.opposite());
    }
}
