package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AttackTreeGuiLayoutTest {
    @Test
    void everyNodeHasUniqueChestSlot() {
        Set<Integer> slots = new HashSet<>();
        for (AttackTreeService.Node node : AttackTreeService.NODES) {
            int slot = AttackTreeGuiLayout.slot(node.id());
            assertTrue(slot >= 0 && slot < 54, node.id());
            assertTrue(slots.add(slot), "duplicate " + node.id());
        }
        assertEquals(AttackTreeService.NODES.size(), AttackTreeGuiLayout.nodeIds().size());
        assertTrue(slots.add(AttackTreeGuiLayout.INFO));
        assertTrue(slots.add(AttackTreeGuiLayout.CLOSE));
    }
}
