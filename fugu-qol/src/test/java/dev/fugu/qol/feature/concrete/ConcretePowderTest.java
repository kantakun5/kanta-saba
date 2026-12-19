package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class ConcretePowderTest {

    @Test
    void allSixteenPowdersMapToConcrete() {
        String[][] pairs = {
            {"WHITE_CONCRETE_POWDER", "WHITE_CONCRETE"},
            {"ORANGE_CONCRETE_POWDER", "ORANGE_CONCRETE"},
            {"MAGENTA_CONCRETE_POWDER", "MAGENTA_CONCRETE"},
            {"LIGHT_BLUE_CONCRETE_POWDER", "LIGHT_BLUE_CONCRETE"},
            {"YELLOW_CONCRETE_POWDER", "YELLOW_CONCRETE"},
            {"LIME_CONCRETE_POWDER", "LIME_CONCRETE"},
            {"PINK_CONCRETE_POWDER", "PINK_CONCRETE"},
            {"GRAY_CONCRETE_POWDER", "GRAY_CONCRETE"},
            {"LIGHT_GRAY_CONCRETE_POWDER", "LIGHT_GRAY_CONCRETE"},
            {"CYAN_CONCRETE_POWDER", "CYAN_CONCRETE"},
            {"PURPLE_CONCRETE_POWDER", "PURPLE_CONCRETE"},
            {"BLUE_CONCRETE_POWDER", "BLUE_CONCRETE"},
            {"BROWN_CONCRETE_POWDER", "BROWN_CONCRETE"},
            {"GREEN_CONCRETE_POWDER", "GREEN_CONCRETE"},
            {"RED_CONCRETE_POWDER", "RED_CONCRETE"},
            {"BLACK_CONCRETE_POWDER", "BLACK_CONCRETE"}
        };
        assertEquals(16, pairs.length);
        for (String[] p : pairs) {
            assertTrue(ConcretePowder.isConcretePowder(p[0]), p[0]);
            assertEquals(p[1], ConcretePowder.resultMaterialFor(p[0]).orElseThrow());
            assertEquals(p[1], ConcretePowder.resultMaterialFor("minecraft:" + p[0].toLowerCase()).orElseThrow());
        }
        assertFalse(ConcretePowder.isConcretePowder("WHITE_CONCRETE"));
        assertFalse(ConcretePowder.isConcretePowder("SAND"));
        assertFalse(ConcretePowder.isConcretePowder(null));
    }

    @Test
    void consumedIsMin64() {
        assertEquals(0, ConcretePowder.consumedCount(0));
        assertEquals(1, ConcretePowder.consumedCount(1));
        assertEquals(63, ConcretePowder.consumedCount(63));
        assertEquals(64, ConcretePowder.consumedCount(64));
        assertEquals(64, ConcretePowder.consumedCount(1000));
    }

    @Test
    void rightClickDropConservesCounts() {
        var full = ConcretePowder.planRightClickDrop(64, 64);
        assertEquals(new ConcretePowder.DropPlan(64, 64, 0), full);
        var overflow = ConcretePowder.planRightClickDrop(64, 10);
        assertEquals(new ConcretePowder.DropPlan(64, 10, 54), overflow);
        var noSpace = ConcretePowder.planRightClickDrop(20, 0);
        assertEquals(new ConcretePowder.DropPlan(20, 0, 20), noSpace);
        var smallStack = ConcretePowder.planRightClickDrop(5, 64);
        assertEquals(new ConcretePowder.DropPlan(5, 5, 0), smallStack);
        for (int cap : new int[] {0, 1, 7, 63, 64, 100}) {
            var plan = ConcretePowder.planRightClickDrop(64, cap);
            assertEquals(plan.consumed(), plan.invAdded() + plan.dropped(), "conservation cap=" + cap);
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new ConcretePowder.DropPlan(10, 3, 3));
    }

    @Test
    void throwInKeepsRemainderOnSource() {
        assertEquals(new ConcretePowder.ThrowInPlan(64, 36), ConcretePowder.planThrowIn(100));
        assertEquals(new ConcretePowder.ThrowInPlan(64, 0), ConcretePowder.planThrowIn(64));
        assertEquals(new ConcretePowder.ThrowInPlan(3, 0), ConcretePowder.planThrowIn(3));
    }

    @Test
    void waterLevelsParseAndRender() {
        assertEquals(1, ConcretePowder.waterLevelOf("minecraft:water_cauldron[level=1]"));
        assertEquals(2, ConcretePowder.waterLevelOf("WATER_CAULDRON[level=2]"));
        assertEquals(3, ConcretePowder.waterLevelOf("minecraft:water_cauldron[level=3]"));
        assertEquals(0, ConcretePowder.waterLevelOf("minecraft:cauldron"));
        assertEquals(0, ConcretePowder.waterLevelOf("minecraft:lava_cauldron[level=1]"));
        assertEquals(0, ConcretePowder.waterLevelOf(null));
        assertEquals("WATER_CAULDRON[level=2]", ConcretePowder.waterCauldronData(2));
        assertThrows(IllegalArgumentException.class, () -> ConcretePowder.waterCauldronData(0));
        assertThrows(IllegalArgumentException.class, () -> ConcretePowder.waterCauldronData(4));
        assertEquals(Set.of(), Set.of());
    }

    @Test
    void remainingAfterPickup() {
        assertEquals(40, ConcretePowder.remainingAfter(64, 24));
        assertEquals(0, ConcretePowder.remainingAfter(10, 99));
        assertEquals(10, ConcretePowder.remainingAfter(10, 0));
    }
}
