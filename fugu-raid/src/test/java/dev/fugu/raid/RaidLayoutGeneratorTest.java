package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class RaidLayoutGeneratorTest {
    private static final int WIDTH = 3;
    private static final int DEPTH = 4;

    @Test
    void generatesTwelveConnectedCells() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 12345L);
        assertEquals(12, layout.cells().size());
        assertEquals(new RaidCell(0, 0), layout.entrance());
        assertEquals(new RaidCell(2, 3), layout.exit());

        Set<RaidCell> reached = new HashSet<>();
        Queue<RaidCell> queue = new ArrayDeque<>();
        queue.add(layout.entrance());
        reached.add(layout.entrance());
        while (!queue.isEmpty()) {
            RaidCell current = queue.poll();
            for (RaidDirection direction : layout.connections(current)) {
                RaidCell next = current.plus(direction);
                if (reached.add(next)) {
                    queue.add(next);
                }
            }
        }
        assertEquals(layout.cells().size(), reached.size());
        assertTrue(reached.contains(layout.exit()));
    }

    @Test
    void connectionsAreSymmetricAndInBounds() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 7L);
        for (RaidCell cell : layout.cells()) {
            for (RaidDirection direction : layout.connections(cell)) {
                RaidCell next = cell.plus(direction);
                assertTrue(next.x() >= 0 && next.x() < WIDTH);
                assertTrue(next.z() >= 0 && next.z() < DEPTH);
                assertTrue(layout.connected(next, direction.opposite()));
            }
        }
    }

    @Test
    void seedIsReproducible() {
        RaidLayout a = RaidLayoutGenerator.generate(WIDTH, DEPTH, 99L);
        RaidLayout b = RaidLayoutGenerator.generate(WIDTH, DEPTH, 99L);
        for (RaidCell cell : a.cells()) {
            assertEquals(a.connections(cell), b.connections(cell));
            assertEquals(a.type(cell), b.type(cell));
        }
    }

    @Test
    void typesMatchDegree() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 3L);
        assertEquals(RaidModuleType.ENTRANCE, layout.type(layout.entrance()));
        assertEquals(RaidModuleType.EXIT, layout.type(layout.exit()));
        for (RaidCell cell : layout.cells()) {
            if (cell.equals(layout.entrance()) || cell.equals(layout.exit())) {
                continue;
            }
            int degree = layout.degree(cell);
            if (degree <= 1) {
                assertEquals(RaidModuleType.LOOT, layout.type(cell));
            } else if (degree == 2) {
                assertFalse(layout.type(cell) == RaidModuleType.LOOT);
            } else {
                assertEquals(RaidModuleType.JUNCTION, layout.type(cell));
            }
        }
    }
}
