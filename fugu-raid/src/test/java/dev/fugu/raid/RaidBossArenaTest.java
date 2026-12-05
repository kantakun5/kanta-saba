package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** Unit tests for {@code BOSS_ARENA} placement, 3 theme templates, height-9 synthesis, and {@link RaidBossSpawn}. */
final class RaidBossArenaTest {
    @Test
    void multiFloorLayoutsDeterministicallyPlaceOneBossArenaOnTopFloorPreservingLoot() {
        long[] seeds = {1L, 2L, 7L, 42L, 99L, 12345L};
        for (int floors : new int[] {2, 3, 4}) {
            for (long seed : seeds) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(3, 4, floors, 8, 25, 256, seed);
                RaidLayout repeat =
                        RaidLayoutGenerator.generate(3, 4, floors, 8, 25, 256, seed);
                assertEquals(layout, repeat);

                List<RaidCell> arenas =
                        layout.cells().stream()
                                .filter(c -> layout.type(c) == RaidModuleType.BOSS_ARENA)
                                .toList();
                assertEquals(1, arenas.size(), "must place exactly 1 BOSS_ARENA: floors=" + floors);
                RaidCell arena = arenas.get(0);
                assertEquals(arena, layout.bossArenaCell());
                assertEquals(floors - 1, arena.floor(), "BOSS_ARENA must be on top floor");
                assertNotEquals(layout.exit(), arena);
                assertNotEquals(layout.entrance(), arena);
                assertFalse(layout.elevatorCells().contains(arena));
                assertNotEquals(layout.secondaryExit(), arena);

                // Must keep at least 1 LOOT room across all floors.
                long lootCount =
                        layout.cells().stream()
                                .filter(c -> layout.type(c) == RaidModuleType.LOOT)
                                .count();
                assertTrue(lootCount >= 1, "must preserve >= 1 LOOT room");

                // Room size in 20..25 when min=8, max=25.
                RaidRoomSize size = layout.roomSize(arena);
                assertTrue(size.width() >= 20 && size.width() <= 25, "width=" + size.width());
                assertTrue(size.depth() >= 20 && size.depth() <= 25, "depth=" + size.depth());

                // Verify Manhattan distance to EXIT is minimal among eligible top-floor non-special cells.
                int arenaDist =
                        Math.abs(arena.x() - layout.exit().x())
                                + Math.abs(arena.z() - layout.exit().z());
                for (RaidCell topCell : layout.cellsOnFloor(floors - 1)) {
                    RaidModuleType t = layout.type(topCell);
                    if (t == RaidModuleType.EXIT
                            || t == RaidModuleType.ELEVATOR
                            || t == RaidModuleType.SECONDARY_EXIT
                            || t == RaidModuleType.ENTRANCE
                            || t == RaidModuleType.BOSS_ARENA) {
                        continue;
                    }
                    int dist =
                            Math.abs(topCell.x() - layout.exit().x())
                                    + Math.abs(topCell.z() - layout.exit().z());
                    assertTrue(
                            arenaDist <= dist,
                            "BOSS_ARENA should prioritize cells closest to EXIT");
                }
            }
        }
    }

    @Test
    void legacySingleFloorHasNoBossArena() {
        RaidBuildPlan legacy = RaidModuleSynthesizer.synthesize(3, 4, 16, 63, 4, 42L, null, 2);
        assertNull(legacy.bossArenaCell());
        assertNull(legacy.bossSpawn());
        assertNull(legacy.layout().bossArenaCell());
    }

    @Test
    void bossArenaSynthesisBuildsHeightNineCornerPillarsOpenCenterAndBossSpawn() {
        int floorY = 63;
        RaidBuildPlan single =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, floorY, 6, 42L, null, 12, 1);
        RaidBuildPlan quad =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, floorY, 6, 42L, null, 12, 4);

        assertNotNull(single.bossArenaCell());
        assertNotNull(single.bossSpawn());
        assertEquals(single.bossArenaCell(), quad.bossArenaCell());
        assertEquals(single.bossSpawn(), quad.bossSpawn());

        RaidLayout layout = single.layout();
        RaidCell arena = single.bossArenaCell();
        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        int expectedX = RaidCoordinates.detectorX(arena, stride, sepX);
        int expectedY = RaidCoordinates.detectorY(floorY);
        int expectedZ = RaidCoordinates.detectorZ(arena, stride);
        assertEquals(expectedX, single.bossSpawn().x());
        assertEquals(expectedY, single.bossSpawn().y());
        assertEquals(expectedZ, single.bossSpawn().z());
        assertEquals(arena.floor(), single.bossSpawn().floor());
        assertEquals(arena, single.bossSpawn().cell());

        Map<String, Material> blocks = new HashMap<>(single.edits().size() * 2);
        for (RaidBlockEdit edit : single.edits()) {
            blocks.put(edit.x() + "," + edit.y() + "," + edit.z(), edit.material());
        }

        // Height 9 interior: floor at floorY, AIR at ly=1..7 around center, ceiling at floorY+10.
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int wx = expectedX + dx;
                int wz = expectedZ + dz;
                Material floor = blocks.get(wx + "," + floorY + "," + wz);
                assertTrue(floor != null && floor != Material.AIR, "arena floor must be solid");
                for (int ly = 1; ly <= 7; ly++) {
                    assertEquals(
                            Material.AIR,
                            blocks.get(wx + "," + (floorY + ly) + "," + wz),
                            "arena central battle plaza must be obstacle-free");
                }
                Material ceil = blocks.get(wx + "," + (floorY + 10) + "," + wz);
                assertTrue(ceil != null && ceil != Material.AIR, "arena ceiling at height 9");
            }
        }

        // All 3 theme BOSS_ARENA templates exist in catalog.
        assertNotNull(RaidRoomCatalog.byId("FACILITY_BOSS_ARENA"));
        assertNotNull(RaidRoomCatalog.byId("ARCHIVE_BOSS_ARENA"));
        assertNotNull(RaidRoomCatalog.byId("VAULT_FORGE_BOSS_ARENA"));

        // Verify 20x20x9 BOSS_ARENA pillars include y=2 and y=6 lamps and central ceiling ring lamps.
        RaidRoomTemplate forgeArena = RaidRoomCatalog.requireById("VAULT_FORGE_BOSS_ARENA");
        RaidRoomTemplate.SynthesisResult arena20 =
                forgeArena.synthesize(
                        new RaidCell(1, 1, 1, RaidFloorTheme.VAULT_FORGE, "VAULT_FORGE_BOSS_ARENA"),
                        25,
                        20,
                        20,
                        256,
                        floorY,
                        0,
                        9,
                        java.util.Set.of(RaidDirection.NORTH),
                        42L);
        Map<String, Material> arenaBlocks = new HashMap<>(arena20.edits().size() * 2);
        for (RaidBlockEdit edit : arena20.edits()) {
            arenaBlocks.put(edit.x() + "," + edit.y() + "," + edit.z(), edit.material());
        }
        int rx0 = (25 - 20) / 2;
        int rx1 = rx0 + 19;
        int rz0 = (25 - 20) / 2;
        int rz1 = rz0 + 19;
        int mid = 25 / 2;
        int[][] pillarCoords = {{rx0 + 2, rz0 + 2}, {rx1 - 2, rz0 + 2}, {rx0 + 2, rz1 - 2}, {rx1 - 2, rz1 - 2}};
        for (int[] pc : pillarCoords) {
            assertEquals(
                    Material.SHROOMLIGHT,
                    arenaBlocks.get((256 + pc[0]) + "," + (floorY + 2) + "," + pc[1]),
                    "pillar lamp at y=2");
            assertEquals(
                    Material.SHROOMLIGHT,
                    arenaBlocks.get((256 + pc[0]) + "," + (floorY + 6) + "," + pc[1]),
                    "pillar lamp at y=6");
        }
        assertEquals(
                Material.SHROOMLIGHT,
                arenaBlocks.get((256 + mid) + "," + (floorY + 10) + "," + mid),
                "central ceiling ring lamp");
    }
}
