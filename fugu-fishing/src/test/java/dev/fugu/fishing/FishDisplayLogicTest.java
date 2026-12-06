package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FishDisplayLogicTest {
    @Test
    void forbiddenWorldsAndCapacityRulesAreEnforced() {
        assertTrue(FishDisplayLogic.isForbiddenWorld("fugu_raid"));
        assertTrue(FishDisplayLogic.isForbiddenWorld("FUGU_RAID_tier2"));
        assertTrue(FishDisplayLogic.isForbiddenWorld(""));
        assertFalse(FishDisplayLogic.isForbiddenWorld("world"));
        assertFalse(FishDisplayLogic.isForbiddenWorld("world_nether"));
        assertFalse(FishDisplayLogic.isForbiddenWorld("world_the_end"));

        UUID u = UUID.randomUUID();
        StoredFish f = new StoredFish("funa", FishRarity.COMMON, 20.0, 0.2, u, "A", 1L, false);
        assertTrue(FishDisplayLogic.canAddFish(DisplayKitKind.GYOTAKU, List.of(), 5));
        assertFalse(FishDisplayLogic.canAddFish(DisplayKitKind.GYOTAKU, List.of(f), 5));
        assertTrue(FishDisplayLogic.canAddFish(DisplayKitKind.AQUARIUM, List.of(f, f, f, f), 5));
        assertFalse(FishDisplayLogic.canAddFish(DisplayKitKind.AQUARIUM, List.of(f, f, f, f, f), 5));
    }

    @Test
    void gyotakuScaleAndAquariumOrbitMathAreBoundedAndFinite() {
        assertEquals(0.45f, FishDisplayLogic.gyotakuScale(0.0), 1e-4f);
        assertEquals(1.45f, FishDisplayLogic.gyotakuScale(450.0), 1e-4f);
        assertEquals(1.45f, FishDisplayLogic.gyotakuScale(900.0), 1e-4f);
        assertTrue(FishDisplayLogic.gyotakuScale(225.0) > 0.90f && FishDisplayLogic.gyotakuScale(225.0) < 1.00f);
        assertEquals(0.62, FishDisplayLogic.gyotakuPlaqueYOffset(0f), 1e-6);
        assertTrue(FishDisplayLogic.gyotakuPlaqueYOffset(FishDisplayLogic.GYOTAKU_MAX_SCALE) > FishDisplayLogic.GYOTAKU_MAX_SCALE * 0.5 + 0.15);

        for (int i = 0; i < 5; i++) {
            for (long step = 0; step < 30; step++) {
                FishDisplayLogic.OrbitPose pose = FishDisplayLogic.aquariumOrbitPose(i, 5, step, 120.0);
                assertTrue(Float.isFinite(pose.offsetX()) && Math.abs(pose.offsetX()) <= 0.6f);
                assertTrue(Float.isFinite(pose.offsetY()) && Math.abs(pose.offsetY()) <= 0.4f);
                assertTrue(Float.isFinite(pose.offsetZ()) && Math.abs(pose.offsetZ()) <= 0.4f);
                assertTrue(Float.isFinite(pose.yawRad()));
                assertTrue(pose.scale() >= 0.28f && pose.scale() <= 0.56f);
            }
        }
    }

    @Test
    void backingBlockAndRayAabbIntersectionWorkForAllDirections() {
        UUID u = UUID.randomUUID();
        FishingDatabase.DisplayRecord aq =
                new FishingDatabase.DisplayRecord("d1", u, "A", DisplayKitKind.AQUARIUM, "world", 10, 65, 20, "SOUTH", List.of(), 1L);
        assertEquals(new FishDisplayLogic.BlockPos("world", 10, 64, 20), FishDisplayLogic.backingBlockPos(aq));

        FishingDatabase.DisplayRecord gNorth =
                new FishingDatabase.DisplayRecord("d2", u, "A", DisplayKitKind.GYOTAKU, "world", 10, 65, 20, "NORTH", List.of(), 1L);
        assertEquals(new FishDisplayLogic.BlockPos("world", 10, 65, 21), FishDisplayLogic.backingBlockPos(gNorth));

        FishingDatabase.DisplayRecord gEast =
                new FishingDatabase.DisplayRecord("d3", u, "A", DisplayKitKind.GYOTAKU, "world", 10, 65, 20, "EAST", List.of(), 1L);
        assertEquals(new FishDisplayLogic.BlockPos("world", 9, 65, 20), FishDisplayLogic.backingBlockPos(gEast));

        double hit = FishDisplayLogic.rayIntersectsAabb(10.5, 65.5, 23.0, 0.0, 0.0, -1.0, 10.0, 65.0, 20.0, 11.0, 66.0, 21.0, 5.0);
        assertTrue(Double.isFinite(hit) && hit > 1.5 && hit < 2.5);

        double miss = FishDisplayLogic.rayIntersectsAabb(10.5, 65.5, 23.0, 0.0, 1.0, 0.0, 10.0, 65.0, 20.0, 11.0, 66.0, 21.0, 5.0);
        assertTrue(Double.isInfinite(miss));
    }

    @Test
    void sharedBackingWallStaysProtectedWhenOneOfTwoGyotakuIsRemoved() {
        UUID owner = UUID.randomUUID();
        FishDisplayLogic.ProtectionIndex index = new FishDisplayLogic.ProtectionIndex();
        FishDisplayLogic.BlockPos sharedWall = new FishDisplayLogic.BlockPos("world", 10, 65, 19);
        FishDisplayLogic.BlockPos southCell = new FishDisplayLogic.BlockPos("world", 10, 65, 20);
        FishDisplayLogic.BlockPos northCell = new FishDisplayLogic.BlockPos("world", 10, 65, 18);

        FishingDatabase.DisplayRecord southFrame =
                new FishingDatabase.DisplayRecord(
                        "g-south", owner, "AnglerA", DisplayKitKind.GYOTAKU, "world", 10, 65, 20, "SOUTH", List.of(), 1L);
        FishingDatabase.DisplayRecord northFrame =
                new FishingDatabase.DisplayRecord(
                        "g-north", owner, "AnglerB", DisplayKitKind.GYOTAKU, "world", 10, 65, 18, "NORTH", List.of(), 2L);

        index.index(southFrame);
        index.index(northFrame);

        assertEquals("g-south", index.displayIdAtCell(southCell));
        assertEquals("g-north", index.displayIdAtCell(northCell));
        assertFalse(index.isOccupiedCell(sharedWall));
        assertTrue(index.isProtectedBlock(sharedWall));
        assertEquals(java.util.Set.of("g-south", "g-north"), index.protectingDisplayIds(sharedWall));

        // Removing north frame must NOT unprotect shared wall for south frame
        index.unindex(northFrame);
        assertFalse(index.isOccupiedCell(northCell));
        assertFalse(index.isProtectedBlock(northCell));
        assertTrue(index.isOccupiedCell(southCell));
        assertTrue(index.isProtectedBlock(sharedWall));
        assertEquals(java.util.Set.of("g-south"), index.protectingDisplayIds(sharedWall));

        // Removing remaining south frame unprotects shared wall cleanly
        index.unindex(southFrame);
        assertFalse(index.isOccupiedCell(southCell));
        assertFalse(index.isProtectedBlock(sharedWall));
        assertTrue(index.protectingDisplayIds(sharedWall).isEmpty());
    }
}
