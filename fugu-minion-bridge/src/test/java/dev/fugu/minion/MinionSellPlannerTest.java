package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MinionSellPlannerTest {
    @Test
    void partialStack_stopsAtRoom() {
        MinionSellPlanner.Plan plan =
                MinionSellPlanner.plan(
                        List.of(
                                new MinionSellPlanner.Pile("a", "minecraft:oak_log", 80L, 10),
                                new MinionSellPlanner.Pile("b", "minecraft:cobblestone", 30L, 5)),
                        200L);
        assertEquals(2, plan.takes().size());
        assertEquals(2, plan.takes().get(0).count());
        assertEquals(160L, plan.takes().get(0).minor());
        assertEquals(1, plan.takes().get(1).count());
        assertEquals(190L, plan.totalMinor());
        assertTrue(plan.moreThanOneKind());
        assertEquals("minecraft:oak_log", plan.primaryMaterial());
    }

    @Test
    void zeroPrice_andEmptyRoom_sellNothing() {
        assertTrue(
                MinionSellPlanner.plan(
                                List.of(new MinionSellPlanner.Pile("a", "minecraft:bedrock", 0L, 64)), 500L)
                        .empty());
        assertTrue(
                MinionSellPlanner.plan(
                                List.of(new MinionSellPlanner.Pile("a", "minecraft:oak_log", 80L, 4)), 0L)
                        .empty());
    }

    @Test
    void expensivePile_skippedForLaterCheaper() {
        MinionSellPlanner.Plan plan =
                MinionSellPlanner.plan(
                        List.of(
                                new MinionSellPlanner.Pile("diamond", "minecraft:diamond", 500L, 3),
                                new MinionSellPlanner.Pile("cobble", "minecraft:cobblestone", 40L, 2)),
                        100L);
        assertEquals(1, plan.takes().size());
        assertEquals("cobble", plan.takes().get(0).id());
        assertEquals(2, plan.takes().get(0).count());
        assertEquals(80L, plan.totalMinor());
        assertFalse(plan.moreThanOneKind());
    }

    @Test
    void oneItemTooPricey_stays() {
        assertTrue(
                MinionSellPlanner.plan(
                                List.of(new MinionSellPlanner.Pile("a", "minecraft:diamond", 80L, 1)), 79L)
                        .empty());
    }
}
