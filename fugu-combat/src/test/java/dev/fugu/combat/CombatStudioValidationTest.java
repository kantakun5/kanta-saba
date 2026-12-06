package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.CombatStudioService.BlockSample;
import dev.fugu.combat.CombatStudioService.BlockSampler;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class CombatStudioValidationTest {
    @Test
    void canonicalClipsListMatchesB193Spec() {
        List<String> clips = CombatStudioService.canonicalClips();
        assertEquals(108, clips.size());
        assertEquals(
                List.of(
                        "hunter_basic_1",
                        "hunter_basic_2",
                        "hunter_basic_3",
                        "hunter_heavy",
                        "hunter_heavy_combo",
                        "hunter_dodge",
                        "hunter_just_dodge",
                        "hunter_dash_attack",
                        "hunter_plunge",
                        "hunter_rapid",
                        "hunter_trap",
                        "hunter_mark",
                        "hunter_backstep",
                        "hunter_rain",
                        "hunter_net",
                        "hunter_blast",
                        "hunter_ult",
                        "hunter_ult_evolved"),
                clips.subList(0, 18));
        for (String id : clips) {
            assertTrue(CombatStudioService.isValidMotionId(id));
        }
    }

    @Test
    void motionIdAllowsCustomValidIdsAndRejectsTraversalOrInvalidChars() {
        assertTrue(CombatStudioService.isValidMotionId("my_custom-clip_2"));
        assertTrue(CombatStudioService.isValidMotionId("a".repeat(48)));

        assertFalse(CombatStudioService.isValidMotionId(null));
        assertFalse(CombatStudioService.isValidMotionId(""));
        assertFalse(CombatStudioService.isValidMotionId("   "));
        assertFalse(CombatStudioService.isValidMotionId("../hunter_ult"));
        assertFalse(CombatStudioService.isValidMotionId("hunter/ult"));
        assertFalse(CombatStudioService.isValidMotionId("hunter ult"));
        assertFalse(CombatStudioService.isValidMotionId("Hunter_Ult"));
        assertFalse(CombatStudioService.isValidMotionId("a".repeat(49)));
    }

    @Test
    void clampsStudioSpeedAndFrameBounds() {
        assertEquals(0.05f, CombatStudioService.clampStudioSpeed(0.0f));
        assertEquals(0.05f, CombatStudioService.clampStudioSpeed(-1.0f));
        assertEquals(0.25f, CombatStudioService.clampStudioSpeed(0.25f));
        assertEquals(2.0f, CombatStudioService.clampStudioSpeed(2.0f));
        assertEquals(2.0f, CombatStudioService.clampStudioSpeed(5.0f));
        assertEquals(1.0f, CombatStudioService.clampStudioSpeed(Float.NaN));
        assertEquals(1.0f, CombatStudioService.clampStudioSpeed(Float.POSITIVE_INFINITY));

        assertEquals("0.05", CombatStudioService.formatSpeed(0.01f));
        assertEquals("0.25", CombatStudioService.formatSpeed(0.25f));
        assertEquals("0.5", CombatStudioService.formatSpeed(0.5f));
        assertEquals("1.0", CombatStudioService.formatSpeed(1.0f));
        assertEquals("2.0", CombatStudioService.formatSpeed(3.0f));

        assertEquals(0, CombatStudioService.clampFrame(-10));
        assertEquals(0, CombatStudioService.clampFrame(0));
        assertEquals(36, CombatStudioService.clampFrame(36));
        assertEquals(10_000, CombatStudioService.clampFrame(10_000));
        assertEquals(10_000, CombatStudioService.clampFrame(99_999));
    }

    @Test
    void sanitizeTagRejectsUnsafeCharsTrimsTo32AndPreservesValidTag() {
        assertEquals("", CombatStudioService.sanitizeTag(null));
        assertEquals("", CombatStudioService.sanitizeTag(""));
        assertEquals("", CombatStudioService.sanitizeTag("   "));
        assertEquals("", CombatStudioService.sanitizeTag("../evil"));
        assertEquals("", CombatStudioService.sanitizeTag("a/b\\c"));
        assertEquals("", CombatStudioService.sanitizeTag("§cfoo"));
        assertEquals("", CombatStudioService.sanitizeTag("tag with space"));
        assertEquals("", CombatStudioService.sanitizeTag(".."));
        assertEquals("a".repeat(32), CombatStudioService.sanitizeTag("a".repeat(48)));
        assertEquals("peak_01-a", CombatStudioService.sanitizeTag("peak_01-a"));
        assertEquals("peak_01-a", CombatStudioService.sanitizeTag("  peak_01-a  "));
    }

    @Test
    void hazardChecksRejectUnsafeGroundAndSpaceMaterials() {
        assertTrue(CombatStudioService.isHazardousGround(Material.LAVA));
        assertTrue(CombatStudioService.isHazardousGround(Material.MAGMA_BLOCK));
        assertTrue(CombatStudioService.isHazardousGround(Material.FIRE));
        assertTrue(CombatStudioService.isHazardousGround(Material.SOUL_FIRE));
        assertTrue(CombatStudioService.isHazardousGround(Material.CAMPFIRE));
        assertTrue(CombatStudioService.isHazardousGround(Material.SOUL_CAMPFIRE));
        assertTrue(CombatStudioService.isHazardousGround(Material.CACTUS));
        assertTrue(CombatStudioService.isHazardousGround(Material.SWEET_BERRY_BUSH));
        assertFalse(CombatStudioService.isHazardousGround(Material.STONE));

        assertTrue(CombatStudioService.isHazardousSpace(Material.FIRE));
        assertTrue(CombatStudioService.isHazardousSpace(Material.SOUL_FIRE));
        assertTrue(CombatStudioService.isHazardousSpace(Material.LAVA));
        assertTrue(CombatStudioService.isHazardousSpace(Material.NETHER_PORTAL));
        assertTrue(CombatStudioService.isHazardousSpace(Material.END_PORTAL));
        assertFalse(CombatStudioService.isHazardousSpace(Material.AIR));
    }

    @Test
    void computeStudioDummyLocationStepsBackFromHazardsAndFallsBackToPlayer() {
        Map<Long, Material> blocks = new HashMap<>();
        // Facing +Z (yaw = 0.0f) from (0.5, 64.0, 0.5)
        // Distance 3.5 -> z = 4: lava ground, unsafe
        blocks.put(key(0, 63, 4), Material.LAVA);
        blocks.put(key(0, 64, 4), Material.AIR);
        blocks.put(key(0, 65, 4), Material.AIR);
        // Distance 2.5 -> z = 3: magma ground, unsafe
        blocks.put(key(0, 63, 3), Material.MAGMA_BLOCK);
        blocks.put(key(0, 64, 3), Material.AIR);
        blocks.put(key(0, 65, 3), Material.AIR);
        // Distance 1.5 -> z = 2: stone ground + air/air -> safe!
        blocks.put(key(0, 63, 2), Material.STONE);
        blocks.put(key(0, 64, 2), Material.AIR);
        blocks.put(key(0, 65, 2), Material.AIR);

        BlockSampler sampler =
                (x, y, z) -> sampleFor(blocks.getOrDefault(key(x, y, z), Material.STONE));
        Location base = new Location(null, 0.5, 64.0, 0.5, 0.0f, 0.0f);
        Location picked = CombatStudioService.computeStudioDummyLocation(base, -64, 320, sampler);
        assertEquals(2.0, picked.getZ(), 0.0001);
        assertEquals(64.0, picked.getY(), 0.0001);
        assertEquals(180.0f, picked.getYaw(), 0.0001);

        // Make 1.5m unsafe too (fire in body space) -> fallback to player location
        blocks.put(key(0, 64, 2), Material.FIRE);
        Location fallback = CombatStudioService.computeStudioDummyLocation(base, -64, 320, sampler);
        assertEquals(0.5, fallback.getX(), 0.0001);
        assertEquals(64.0, fallback.getY(), 0.0001);
        assertEquals(0.5, fallback.getZ(), 0.0001);
        assertEquals(180.0f, fallback.getYaw(), 0.0001);
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (z & 0x3FFFFF) << 20) | (y & 0xFFFFFL);
    }

    private static BlockSample sampleFor(Material mat) {
        boolean liquid = mat == Material.LAVA || mat == Material.WATER;
        boolean passable =
                mat == Material.AIR
                        || mat == Material.FIRE
                        || mat == Material.SOUL_FIRE
                        || mat == Material.WATER
                        || mat == Material.LAVA;
        boolean solid = mat == Material.STONE || mat == Material.MAGMA_BLOCK;
        return new BlockSample(mat, solid, passable, liquid);
    }
}
