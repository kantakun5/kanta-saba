package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.playerux.plaza.PlazaBlueprint.Aabb;
import dev.fugu.playerux.plaza.PlazaBlueprint.BlockSpec;
import dev.fugu.playerux.plaza.PlazaBlueprint.KioskSpec;
import dev.fugu.playerux.plaza.PlazaBlueprint.RanchSlotSpec;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** B-304 Lane C1: pure-Java plaza blueprint invariants (no server needed). */
class PlazaBlueprintTest {

    private record NamedBox(String label, Aabb box) {}

    private static Map<String, BlockSpec> blockMap() {
        Map<String, BlockSpec> map = new HashMap<>();
        for (BlockSpec block : PlazaBlueprint.buildBlocks()) {
            BlockSpec previous = map.put(block.x() + "," + block.y() + "," + block.z(), block);
            assertNull(previous, "duplicate block coordinate in buildBlocks(): " + block);
        }
        return map;
    }

    private static BlockSpec at(Map<String, BlockSpec> map, int x, int y, int z) {
        return map.get(x + "," + y + "," + z);
    }

    private static void assertSolid(Map<String, BlockSpec> map, int x, int y, int z) {
        BlockSpec block = at(map, x, y, z);
        assertNotNull(block, "expected solid block at " + x + "," + y + "," + z);
        assertNotEquals("AIR", block.material());
        assertNotEquals("WATER", block.material());
    }

    private static void assertAir(Map<String, BlockSpec> map, int x, int y, int z) {
        BlockSpec block = at(map, x, y, z);
        assertTrue(block == null || block.material().equals("AIR"),
                "expected air at " + x + "," + y + "," + z + " but found " + block);
    }

    private static List<NamedBox> allFacilityBoxes() {
        List<NamedBox> boxes = new ArrayList<>();
        PlazaBlueprint.traderStalls().forEach(s -> boxes.add(new NamedBox("trader:" + s.traderId(), s.footprint())));
        PlazaBlueprint.cookingStations().forEach(s -> boxes.add(new NamedBox("cooking:" + s.kind(), s.footprint())));
        var alchemy = PlazaBlueprint.alchemyFurnace();
        boxes.add(new NamedBox("alchemy", alchemy.footprint()));
        PlazaBlueprint.loungeTables().forEach(s -> boxes.add(new NamedBox("lounge:" + s.kind(), s.footprint())));
        PlazaBlueprint.kiosks().forEach(s -> boxes.add(new NamedBox("kiosk:" + s.id(), s.footprint())));
        PlazaBlueprint.dummies().forEach(s -> boxes.add(new NamedBox("dummy:" + s.id(), s.footprint())));
        boxes.add(new NamedBox("pond", PlazaBlueprint.fishingPond()));
        Set<String> seenEnclosures = new HashSet<>();
        for (RanchSlotSpec slot : PlazaBlueprint.ranchSlots()) {
            if (seenEnclosures.add(slot.enclosureId())) {
                boxes.add(new NamedBox("ranch:" + slot.enclosureId(), slot.structure()));
            }
        }
        // Vanilla workshop row (east wall): exactly one interactable block per material.
        Map<String, List<BlockSpec>> byMaterial = new HashMap<>();
        for (BlockSpec block : PlazaBlueprint.buildBlocks()) {
            byMaterial.computeIfAbsent(block.material(), k -> new ArrayList<>()).add(block);
        }
        for (String material : List.of("CRAFTING_TABLE", "FURNACE", "SMOKER",
                "BREWING_STAND", "ANVIL", "SMITHING_TABLE")) {
            List<BlockSpec> found = byMaterial.getOrDefault(material, List.of());
            assertEquals(1, found.size(), "expected exactly one " + material + " block");
            BlockSpec b = found.get(0);
            boxes.add(new NamedBox("vanilla:" + material,
                    new Aabb(b.x(), b.y(), b.z(), b.x(), b.y(), b.z())));
        }
        return boxes;
    }

    @Test
    void constantsAndSpawn() {
        assertEquals("fugu_hub", PlazaBlueprint.WORLD_NAME);
        assertEquals(1, PlazaBlueprint.BLUEPRINT_GENERATION);
        assertEquals(64, PlazaBlueprint.FLOOR_Y);
        assertEquals(0.5, PlazaBlueprint.SPAWN_X);
        assertEquals(65.0, PlazaBlueprint.SPAWN_Y);
        assertEquals(0.5, PlazaBlueprint.SPAWN_Z);
        assertEquals(180.0f, PlazaBlueprint.SPAWN_YAW);
        assertEquals(0.0f, PlazaBlueprint.SPAWN_PITCH);
        assertEquals(56, PlazaBlueprint.BOUNDARY_RADIUS);
        assertEquals(-4, PlazaBlueprint.MIN_CHUNK);
        assertEquals(4, PlazaBlueprint.MAX_CHUNK);
    }

    @Test
    void aabbNormalizationIntersectsContainsAndDistance() {
        Aabb box = new Aabb(5, 9, -3, 1, 7, -8);
        assertEquals(new Aabb(1, 7, -8, 5, 9, -3), box);
        assertTrue(box.contains(1, 7, -8));
        assertTrue(box.contains(5, 9, -3));
        assertFalse(box.contains(6, 9, -3));
        assertFalse(box.contains(5, 10, -3));
        assertTrue(box.intersects(new Aabb(5, 9, -3, 9, 12, 0)));
        assertFalse(box.intersects(new Aabb(6, 7, -8, 9, 9, -3)));
        assertEquals(1.0, box.horizontalDistanceTo(new Aabb(6, 7, -8, 9, 9, -3)), 1e-9);
        assertEquals(0.0, box.horizontalDistanceTo(new Aabb(5, 99, -3, 9, 120, 0)), 1e-9);
    }

    @Test
    void facilityCountsAndIdentities() {
        assertEquals(Set.of("weapons", "armor", "food", "potion", "ores", "magic",
                "blocks", "blackmarket", "general"),
                new HashSet<>(PlazaBlueprint.traderStalls().stream()
                        .map(s -> s.traderId()).toList()));
        assertEquals(9, PlazaBlueprint.traderStalls().size());
        assertEquals(Set.of("CUTTING_BOARD", "STONE_OVEN", "CAFE_COUNTER", "SMOKER_HEARTH",
                "IRON_SKILLET", "CAULDRON"),
                new HashSet<>(PlazaBlueprint.cookingStations().stream()
                        .map(s -> s.kind()).toList()));
        assertEquals(Set.of("ROULETTE_TABLE", "BLACKJACK_TABLE", "CARD_TABLE", "POKER_TABLE",
                "BILLIARDS", "DARTS", "LIFE_GAME_TABLE"),
                new HashSet<>(PlazaBlueprint.loungeTables().stream()
                        .map(s -> s.kind()).toList()));
        assertEquals(19, PlazaBlueprint.kiosks().size());
        assertEquals(EnumSet.allOf(PlazaBlueprint.KioskAction.class),
                EnumSet.copyOf(PlazaBlueprint.kiosks().stream()
                        .map(KioskSpec::action).toList()));
        assertEquals(3, PlazaBlueprint.dummies().size());
        assertEquals(4, PlazaBlueprint.ranchSlots().size());
        assertEquals(3, PlazaBlueprint.ranchStructures().size());
    }

    @Test
    void allFacilityFootprintsArePairwiseDisjoint() {
        List<NamedBox> boxes = allFacilityBoxes();
        for (int i = 0; i < boxes.size(); i++) {
            for (int j = i + 1; j < boxes.size(); j++) {
                assertFalse(boxes.get(i).box().intersects(boxes.get(j).box()),
                        boxes.get(i).label() + " intersects " + boxes.get(j).label()
                                + ": " + boxes.get(i).box() + " vs " + boxes.get(j).box());
            }
        }
    }

    @Test
    void allFacilitiesFitInsideBarrierAndChunkRange() {
        for (NamedBox named : allFacilityBoxes()) {
            Aabb b = named.box();
            assertTrue(b.minX() >= -55 && b.maxX() <= 55, named.label() + " X out of [-55,55]: " + b);
            assertTrue(b.minZ() >= -55 && b.maxZ() <= 55, named.label() + " Z out of [-55,55]: " + b);
            for (int x : new int[] {b.minX(), b.maxX()}) {
                int cx = Math.floorDiv(x, 16);
                assertTrue(cx >= PlazaBlueprint.MIN_CHUNK && cx <= PlazaBlueprint.MAX_CHUNK,
                        named.label() + " chunkX " + cx + " out of range");
            }
            for (int z : new int[] {b.minZ(), b.maxZ()}) {
                int cz = Math.floorDiv(z, 16);
                assertTrue(cz >= PlazaBlueprint.MIN_CHUNK && cz <= PlazaBlueprint.MAX_CHUNK,
                        named.label() + " chunkZ " + cz + " out of range");
            }
        }
    }

    @Test
    void cookingStationsAreAtLeastFourBlocksApart() {
        var stations = PlazaBlueprint.cookingStations();
        for (int i = 0; i < stations.size(); i++) {
            for (int j = i + 1; j < stations.size(); j++) {
                var a = stations.get(i);
                var b = stations.get(j);
                double distance = Math.hypot(a.supportX() - b.supportX(), a.supportZ() - b.supportZ());
                assertTrue(distance >= 4.0 - 1e-9,
                        a.kind() + " <-> " + b.kind() + " distance " + distance + " < 4.0");
            }
        }
    }

    @Test
    void loungeOriginsMatchManagerFootprintConvention() {
        for (var table : PlazaBlueprint.loungeTables()) {
            assertEquals("SOUTH", table.facing());
            assertEquals(65, table.originY(), table.kind());
            Aabb fp = table.footprint();
            if (table.kind().equals("DARTS")) {
                // origin is the backing wall block (centre of the wall row).
                assertEquals(table.originX(), (fp.minX() + fp.maxX()) / 2);
                assertEquals(table.originY(), fp.minY());
                assertEquals(table.originZ(), fp.minZ());
                assertEquals(3, fp.maxX() - fp.minX() + 1);
                assertEquals(2, fp.maxY() - fp.minY() + 1);
                assertEquals(2, fp.maxZ() - fp.minZ() + 1);
            } else if (table.kind().equals("CARD_TABLE")) {
                assertEquals(2, fp.maxX() - fp.minX() + 1, table.kind());
                assertEquals(2, fp.maxZ() - fp.minZ() + 1, table.kind());
                assertEquals(table.originX(), fp.minX());
                assertEquals(table.originZ(), fp.minZ());
                assertEquals(64, fp.minY());
                assertEquals(66, fp.maxY());
            } else {
                assertEquals(3, fp.maxX() - fp.minX() + 1, table.kind());
                assertEquals(2, fp.maxZ() - fp.minZ() + 1, table.kind());
                assertEquals(table.originX(), fp.minX());
                assertEquals(table.originZ(), fp.minZ());
                assertEquals(64, fp.minY());
                assertEquals(66, fp.maxY());
            }
        }
        var alchemy = PlazaBlueprint.alchemyFurnace();
        assertEquals(65, alchemy.originY());
        assertEquals(alchemy.originX(), alchemy.footprint().minX());
        assertEquals(alchemy.originZ(), alchemy.footprint().minZ());
        assertEquals(2, alchemy.footprint().maxX() - alchemy.footprint().minX() + 1);
        assertEquals(2, alchemy.footprint().maxZ() - alchemy.footprint().minZ() + 1);
    }

    @Test
    void ranchSlotsLiveInThreeSeparatedEnclosures() {
        Map<String, RanchSlotSpec> bySlot = new HashMap<>();
        PlazaBlueprint.ranchSlots().forEach(s -> bySlot.put(s.slotId(), s));
        assertEquals("allay_pen", bySlot.get("allay_1").enclosureId());
        assertEquals("allay_pen", bySlot.get("allay_2").enclosureId());
        assertEquals("axolotl_pool", bySlot.get("axolotl_1").enclosureId());
        assertEquals("tropical_tank", bySlot.get("tropical_1").enclosureId());
        for (RanchSlotSpec slot : PlazaBlueprint.ranchSlots()) {
            assertTrue(slot.interior().minX() >= slot.structure().minX()
                    && slot.interior().maxX() <= slot.structure().maxX(), slot.slotId());
            assertTrue(slot.interior().minZ() >= slot.structure().minZ()
                    && slot.interior().maxZ() <= slot.structure().maxZ(), slot.slotId());
            int sx = (int) Math.floor(slot.spawnX());
            int sy = (int) Math.floor(slot.spawnY());
            int sz = (int) Math.floor(slot.spawnZ());
            assertTrue(slot.interior().contains(sx, sy, sz),
                    slot.slotId() + " spawn block outside its interior");
        }
        List<Aabb> structures = PlazaBlueprint.ranchStructures();
        for (int i = 0; i < structures.size(); i++) {
            for (int j = i + 1; j < structures.size(); j++) {
                assertFalse(structures.get(i).intersects(structures.get(j)),
                        "ranch structures " + i + " and " + j + " intersect");
            }
        }
    }

    @Test
    void regenSpotsAre22AndOutsideFacilityFootprints() {
        var spots = PlazaBlueprint.regenResources();
        assertEquals(22, spots.size());
        Map<String, Integer> counts = new HashMap<>();
        spots.forEach(s -> counts.merge(s.material(), 1, Integer::sum));
        assertEquals(4, counts.get("STONE"));
        assertEquals(2, counts.get("COAL_ORE"));
        assertEquals(4, counts.get("OAK_LOG"));
        assertEquals(4, counts.get("WHEAT"));
        assertEquals(4, counts.get("CARROTS"));
        assertEquals(4, counts.get("POTATOES"));
        Set<String> positions = new HashSet<>();
        List<NamedBox> boxes = allFacilityBoxes();
        for (var spot : spots) {
            assertTrue(positions.add(spot.x() + "," + spot.z()), "duplicate regen spot " + spot.id());
            for (NamedBox named : boxes) {
                assertFalse(named.box().contains(spot.x(), spot.y(), spot.z()),
                        spot.id() + " lies inside " + named.label());
            }
        }
    }

    @Test
    void buildBlocksAreDeterministicAndDuplicateFree() {
        assertEquals(PlazaBlueprint.buildBlocks(), PlazaBlueprint.buildBlocks());
        assertFalse(PlazaBlueprint.buildBlocks().isEmpty());
    }

    @Test
    void floorAndBarrierAreMaterialized() {
        Map<String, BlockSpec> map = blockMap();
        assertSolid(map, -55, 64, -55);
        assertSolid(map, 55, 64, 55);
        assertSolid(map, 0, 64, 0);
        for (int y = 65; y <= 74; y++) {
            assertEquals("BARRIER", at(map, 56, y, 0).material());
            assertEquals("BARRIER", at(map, -56, y, 0).material());
            assertEquals("BARRIER", at(map, 0, y, 56).material());
            assertEquals("BARRIER", at(map, 0, y, -56).material());
        }
        assertEquals("LANTERN", at(map, 14, 68, -14).material());
    }

    @Test
    void spawnAndEveryKioskFrontAreStandingSafe() {
        Map<String, BlockSpec> map = blockMap();
        int sx = (int) Math.floor(PlazaBlueprint.SPAWN_X);
        int sz = (int) Math.floor(PlazaBlueprint.SPAWN_Z);
        assertSolid(map, sx, 64, sz);
        assertAir(map, sx, 65, sz);
        assertAir(map, sx, 66, sz);

        for (KioskSpec kiosk : PlazaBlueprint.kiosks()) {
            assertSolid(map, kiosk.interactX(), kiosk.interactY(), kiosk.interactZ());
            int fx = kiosk.interactX();
            int fz = kiosk.interactZ();
            if (Math.abs(kiosk.interactX()) > Math.abs(kiosk.interactZ())) {
                fx -= Integer.signum(kiosk.interactX());
            } else {
                fz -= Integer.signum(kiosk.interactZ());
            }
            assertSolid(map, fx, 64, fz);
            assertAir(map, fx, 65, fz);
            assertAir(map, fx, 66, fz);
        }
    }

    @Test
    void everyTraderFrontIsStandingSafeAndStallIsBuilt() {
        Map<String, BlockSpec> map = blockMap();
        for (var stall : PlazaBlueprint.traderStalls()) {
            int bx = (int) Math.floor(stall.x());
            int bz = (int) Math.floor(stall.z());
            // Player stands two blocks south of the villager (counter in between).
            assertSolid(map, bx, 64, bz + 2);
            assertAir(map, bx, 65, bz + 2);
            assertAir(map, bx, 66, bz + 2);
            assertSolid(map, bx, 65, bz + 1);
            assertEquals("OAK_PLANKS", at(map, bx, 68, bz).material());
        }
    }

    @Test
    void fishingPondIsOpenWaterWithStoneRimAndClearAirAbove() {
        Map<String, BlockSpec> map = blockMap();
        Aabb pond = PlazaBlueprint.fishingPond();
        assertEquals(9, pond.maxX() - pond.minX() + 1);
        assertEquals(9, pond.maxZ() - pond.minZ() + 1);
        for (int x = pond.minX(); x <= pond.maxX(); x++) {
            for (int z = pond.minZ(); z <= pond.maxZ(); z++) {
                assertEquals("STONE_BRICKS", at(map, x, 61, z).material(), "pond bottom");
                boolean rim = x == pond.minX() || x == pond.maxX()
                        || z == pond.minZ() || z == pond.maxZ();
                for (int y = 62; y <= 64; y++) {
                    assertEquals(rim ? "STONE_BRICKS" : "WATER",
                            at(map, x, y, z).material(), "pond layer y=" + y);
                }
                for (int y = 65; y <= 75; y++) {
                    assertAir(map, x, y, z);
                }
            }
        }
    }

    @Test
    void regenInitialBlocksAndFarmSoilAreMaterialized() {
        Map<String, BlockSpec> map = blockMap();
        for (var spot : PlazaBlueprint.regenResources()) {
            BlockSpec block = at(map, spot.x(), spot.y(), spot.z());
            assertNotNull(block, spot.id());
            assertEquals(spot.material(), block.material(), spot.id());
            assertEquals(spot.matureAge(), block.age(), spot.id());
            if (spot.matureAge() > 0) {
                BlockSpec soil = at(map, spot.x(), 64, spot.z());
                assertNotNull(soil, spot.id() + " soil");
                assertEquals("FARMLAND", soil.material(), spot.id());
                assertEquals(7, soil.age(), spot.id() + " soil must be moist (age 7)");
            }
        }
        assertEquals("BEDROCK", PlazaBlueprint.regenResources().stream()
                .filter(s -> s.material().equals("STONE")).findFirst().orElseThrow()
                .placeholderMaterial());
        assertEquals("STRIPPED_OAK_WOOD", PlazaBlueprint.regenResources().stream()
                .filter(s -> s.material().equals("OAK_LOG")).findFirst().orElseThrow()
                .placeholderMaterial());
    }

    @Test
    void cookingAndVanillaAndStageBlocksAreMaterialized() {
        Map<String, BlockSpec> map = blockMap();
        for (var station : PlazaBlueprint.cookingStations()) {
            assertSolid(map, station.supportX(), station.supportY(), station.supportZ());
        }
        BlockSpec cauldronTop = at(map, 38, 66, 18);
        assertNotNull(cauldronTop);
        assertEquals("WATER_CAULDRON", cauldronTop.material());
        assertEquals(3, cauldronTop.level());
        assertEquals("CAMPFIRE", at(map, 38, 65, 18).material());
        assertEquals("CAMPFIRE", at(map, 30, 65, 18).material());
        assertEquals("JUKEBOX", at(map, 8, 66, 42).material());
        assertEquals("STONE_BRICKS", at(map, -48, 65, 38).material());
        assertAir(map, -48, 65, 39);
        assertAir(map, -48, 66, 39);
    }

    @Test
    void ranchEnclosuresArePhysicallyBuilt() {
        Map<String, BlockSpec> map = blockMap();
        // Allay pen: closed fence ring.
        assertEquals("OAK_FENCE", at(map, 40, 65, 30).material());
        assertEquals("OAK_FENCE", at(map, 47, 65, 38).material());
        assertEquals("OAK_FENCE", at(map, 40, 65, 34).material());
        // Axolotl pool: stone rim + water basin.
        assertEquals("STONE_BRICKS", at(map, 40, 65, 41).material());
        assertEquals("WATER", at(map, 43, 64, 45).material());
        // Tropical tank: glass walls + water inside.
        assertEquals("GLASS", at(map, 50, 66, 45).material());
        assertEquals("GLASS", at(map, 52, 65, 41).material());
        assertEquals("WATER", at(map, 52, 65, 45).material());
        assertEquals("WATER", at(map, 52, 66, 45).material());
    }

    @Test
    void allBlueprintMaterialsExistInBukkit() {
        for (BlockSpec spec : PlazaBlueprint.buildBlocks()) {
            assertNotNull(Material.matchMaterial(spec.material()),
                    "unknown material: " + spec.material()
                            + " at " + spec.x() + "," + spec.y() + "," + spec.z());
        }
    }

    @Test
    void allRegenSpotMaterialsExistInBukkit() {
        var spots = PlazaBlueprint.regenResources();
        assertEquals(22, spots.size());
        for (var spot : spots) {
            assertNotNull(Material.matchMaterial(spot.material()),
                    "unknown regen material for " + spot.id() + ": " + spot.material());
            assertNotNull(Material.matchMaterial(spot.placeholderMaterial()),
                    "unknown regen placeholder material for " + spot.id()
                            + ": " + spot.placeholderMaterial());
        }
    }
}
