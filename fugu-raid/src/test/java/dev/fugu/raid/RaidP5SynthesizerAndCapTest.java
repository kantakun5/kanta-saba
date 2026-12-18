package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Pure-Java P5 synthesizer and Patrol P1-05 mob-cap tests: 2F/3F/4F floor theme mapping, worker=1
 * vs worker=4 determinism, single-floor legacy non-regression, and two-stage deterministic
 * {@code max-per-floor} mob capping.
 */
final class RaidP5SynthesizerAndCapTest {
    private static final int FLOOR_Y = 63;
    private static final int INTERIOR_HEIGHT = 4;

    private record Pos(int x, int y, int z) {}

    @Test
    void floorThemeAssignmentsMatchTwoThreeAndFourFloorSpecs() {
        assertNull(RaidFloorTheme.forFloor(0, 1));
        assertThrows(IllegalArgumentException.class, () -> RaidFloorTheme.forFloor(-1, 3));
        assertThrows(IllegalArgumentException.class, () -> RaidFloorTheme.forFloor(3, 3));

        assertFloorThemes(2, List.of(RaidFloorTheme.FACILITY, RaidFloorTheme.VAULT_FORGE));
        assertFloorThemes(
                3,
                List.of(
                        RaidFloorTheme.FACILITY,
                        RaidFloorTheme.ARCHIVE,
                        RaidFloorTheme.VAULT_FORGE));
        assertFloorThemes(
                4,
                List.of(
                        RaidFloorTheme.FACILITY,
                        RaidFloorTheme.ARCHIVE,
                        RaidFloorTheme.VAULT_FORGE,
                        RaidFloorTheme.ABYSS_SANCTUM));
    }

    private static void assertFloorThemes(int floorCount, List<RaidFloorTheme> expectedThemes) {
        for (int floor = 0; floor < floorCount; floor++) {
            assertEquals(
                    expectedThemes.get(floor),
                    RaidFloorTheme.forFloor(floor, floorCount),
                    "floor=" + floor + " of " + floorCount);
        }
        RaidLayout layout = RaidLayoutGenerator.generate(3, 4, floorCount, 8, 25, 256, 4242L);
        assertEquals(floorCount, layout.floorCount());
        for (RaidCell cell : layout.cells()) {
            RaidFloorTheme expected = expectedThemes.get(cell.floor());
            assertEquals(expected, cell.theme(), "cell=" + cell);
            assertNotNull(cell.templateId(), "multi-floor cell must have templateId: " + cell);
            RaidRoomTemplate template = RaidRoomCatalog.requireById(cell.templateId());
            assertEquals(expected, template.theme(), "template theme mismatch: " + cell);
            assertEquals(
                    layout.type(cell),
                    template.moduleType(),
                    "template moduleType mismatch: " + cell);
        }
    }

    @Test
    void workerOneAndWorkerFourPlansMatchExactlyWithoutCoordinateDuplicates() {
        long[] seeds = {7L, 42L, 12345L};
        for (int floors = 2; floors <= 4; floors++) {
            for (long seed : seeds) {
                RaidBuildPlan single =
                        RaidModuleSynthesizer.synthesize(
                                3, 4, floors, 8, 25, 256, FLOOR_Y, INTERIOR_HEIGHT, seed, null, 12,
                                1);
                RaidBuildPlan quad =
                        RaidModuleSynthesizer.synthesize(
                                3, 4, floors, 8, 25, 256, FLOOR_Y, INTERIOR_HEIGHT, seed, null, 12,
                                4);
                String label = "floors=" + floors + " seed=" + seed;

                assertEquals(single.edits(), quad.edits(), label + ": edits");
                assertEquals(single.chests(), quad.chests(), label + ": chests");
                assertEquals(single.mobSpawns(), quad.mobSpawns(), label + ": mobSpawns");
                assertEquals(
                        single.uniqueTemplateIds(),
                        quad.uniqueTemplateIds(),
                        label + ": uniqueTemplateIds");
                assertEquals(
                        single.elevatorLinks(), quad.elevatorLinks(), label + ": elevatorLinks");
                assertEquals(
                        single.extractPoints(), quad.extractPoints(), label + ": extractPoints");

                Set<Pos> seenEdits = new HashSet<>(single.edits().size() * 2);
                for (RaidBlockEdit edit : single.edits()) {
                    assertTrue(
                            seenEdits.add(new Pos(edit.x(), edit.y(), edit.z())),
                            label + ": duplicate edit coordinate " + edit);
                }
                Set<Pos> seenChests = new HashSet<>();
                for (RaidChestSpec chest : single.chests()) {
                    assertTrue(
                            seenChests.add(new Pos(chest.x(), chest.y(), chest.z())),
                            label + ": duplicate chest coordinate " + chest);
                    assertTrue(
                            chest.lootTier().hasLoot(),
                            label + ": P5 chest must carry non-NONE loot tier " + chest);
                }
                Set<Pos> seenMobs = new HashSet<>();
                Map<Integer, Integer> mobsByFloor = new HashMap<>();
                for (RaidMobSpec mob : single.mobSpawns()) {
                    assertTrue(
                            seenMobs.add(new Pos(mob.x(), mob.y(), mob.z())),
                            label + ": duplicate mob coordinate " + mob);
                    mobsByFloor.merge(mob.floor(), 1, Integer::sum);
                }
                for (Map.Entry<Integer, Integer> entry : mobsByFloor.entrySet()) {
                    assertTrue(
                            entry.getValue() <= 12,
                            label
                                    + ": floor "
                                    + entry.getKey()
                                    + " exceeded cap 12: "
                                    + entry.getValue());
                }

                Set<String> expectedTemplates = new HashSet<>();
                for (RaidCell cell : single.layout().cells()) {
                    expectedTemplates.add(cell.templateId());
                }
                assertEquals(expectedTemplates, single.uniqueTemplateIds(), label);
                assertFalse(single.uniqueTemplateIds().isEmpty(), label);
            }
        }
    }

    @Test
    void singleFloorLegacyRemainsUntouchedWithoutThemesTemplatesLootTiersOrMobs() {
        RaidBuildPlan legacy =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 16, FLOOR_Y, INTERIOR_HEIGHT, 12345L, null, 2);
        assertLegacySingleFloorPlan(legacy, "legacy overload");
        assertTrue(legacy.extractPoints().isEmpty(), "legacy overload emits no extract points");

        RaidBuildPlan oneFloor =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 1, 8, 25, 256, FLOOR_Y, INTERIOR_HEIGHT, 12345L, null, 12, 2);
        assertLegacySingleFloorPlan(oneFloor, "multi-floor overload with floorCount=1");
    }

    private static void assertLegacySingleFloorPlan(RaidBuildPlan plan, String label) {
        assertEquals(1, plan.layout().floorCount(), label);
        for (RaidCell cell : plan.layout().cells()) {
            assertNull(cell.theme(), label + ": theme must be null");
            assertNull(cell.templateId(), label + ": templateId must be null");
        }
        assertFalse(plan.chests().isEmpty(), label + ": expected at least one LOOT chest");
        for (RaidChestSpec chest : plan.chests()) {
            assertEquals(
                    RaidLootTier.NONE,
                    chest.lootTier(),
                    label + ": single-floor chest must stay NONE");
        }
        assertTrue(plan.mobSpawns().isEmpty(), label + ": single-floor must spawn 0 mobs");
        assertTrue(
                plan.uniqueTemplateIds().isEmpty(),
                label + ": single-floor must report 0 P5 template IDs");
        for (RaidBlockEdit edit : plan.edits()) {
            assertNull(edit.blockDataSpec(), label + ": legacy edits must not set blockDataSpec");
        }
    }

    @Test
    void twoStageMobCapPrioritizesBothEliteSlotZerosDeterministicallyAndClampsBounds() {
        // Build a 3-floor (4x4 per floor) layout where 3F (floor=2) has 12 normal mob rooms
        // (36 mobs) followed by two TIER_4_ELITE_VAULT rooms at the tail of (cellZ, cellX) order
        // (2 Elite slot-0 + 4 escorts = 6 mobs; 42 total planned mobs on 3F).
        int width = 4;
        int depth = 4;
        int floors = 3;
        List<RaidCell> cells = new ArrayList<>();
        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        Map<RaidCell, RaidModuleType> types = new LinkedHashMap<>();
        Map<RaidCell, RaidRoomSize> roomSizes = new LinkedHashMap<>();
        List<RaidMobSpec> plannedFloor2 = new ArrayList<>();

        RaidRoomTemplate normalRoom = RaidRoomCatalog.requireById("VAULT_FORGE_JUNCTION_CRUCIBLE");
        RaidRoomTemplate royalGuard = RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_ROYAL_GUARD");
        RaidRoomTemplate deepcoreGuard =
                RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_DEEPCORE_GUARD");

        for (int floor = 0; floor < floors; floor++) {
            RaidFloorTheme theme = RaidFloorTheme.forFloor(floor, floors);
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    String templateId;
                    RaidModuleType moduleType;
                    if (floor == 0 && x == 0 && z == 0) {
                        templateId = "FACILITY_ENTRANCE_DOCK";
                        moduleType = RaidModuleType.ENTRANCE;
                    } else if (floor == 2 && x == 3 && z == 3) {
                        templateId = "VAULT_FORGE_EXIT";
                        moduleType = RaidModuleType.EXIT;
                    } else if (floor == 2 && x == 0 && z == 3) {
                        templateId = "VAULT_FORGE_ELEVATOR_AIRLOCK";
                        moduleType = RaidModuleType.ELEVATOR;
                    } else if (floor == 2 && x == 1 && z == 3) {
                        templateId = royalGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && x == 2 && z == 3) {
                        templateId = deepcoreGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2) {
                        templateId = normalRoom.id();
                        moduleType = RaidModuleType.JUNCTION;
                    } else {
                        templateId =
                                RaidRoomCatalog.templatesFor(theme, RaidModuleType.CORRIDOR)
                                        .get(0)
                                        .id();
                        moduleType = RaidModuleType.CORRIDOR;
                    }
                    RaidCell cell = new RaidCell(floor, x, z, theme, templateId);
                    cells.add(cell);
                    connections.put(cell, Set.of());
                    types.put(cell, moduleType);
                    roomSizes.put(cell, new RaidRoomSize(16, 16));

                    if (floor == 2) {
                        RaidRoomTemplate template = RaidRoomCatalog.requireById(templateId);
                        List<RaidMobArchetype> archetypes = template.mobArchetypes();
                        for (int slot = 0; slot < archetypes.size(); slot++) {
                            plannedFloor2.add(
                                    new RaidMobSpec(
                                            512 + x * 16 + 4 + slot,
                                            FLOOR_Y + 1,
                                            z * 16 + 4,
                                            2,
                                            x,
                                            z,
                                            slot,
                                            archetypes.get(slot)));
                        }
                    }
                }
            }
        }
        assertEquals(42, plannedFloor2.size(), "expected 36 normal + 6 elite-room mobs on 3F");

        RaidLayout layout =
                new RaidLayout(
                        width,
                        depth,
                        floors,
                        16,
                        16,
                        256,
                        777L,
                        cells.get(0),
                        cells.get(cells.size() - 1),
                        cells,
                        connections,
                        types,
                        roomSizes,
                        List.of());

        // Case 1: maxPerFloor = 12 -> both TIER_4_ELITE_VAULT slot-0 elites preserved + 10 normals.
        List<RaidMobSpec> capped12 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 12);
        assertEquals(12, capped12.size());
        assertTrue(
                containsMob(capped12, 2, 1, 3, 0, RaidMobArchetype.ELITE_VAULT_KNIGHT),
                "first TIER_4_ELITE_VAULT slot 0 must be preserved");
        assertTrue(
                containsMob(capped12, 2, 2, 3, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION),
                "second TIER_4_ELITE_VAULT slot 0 must be preserved");
        long eliteCount12 = capped12.stream().filter(m -> m.archetype().elite()).count();
        assertEquals(2L, eliteCount12, "both elites must be reserved");
        assertCanonicalOrder(capped12);

        // B-230 fair allocation: the 10 remaining slots come from the seeded round-robin,
        // so no normal cell can contribute a second spec while other cells have none yet,
        // and at least 10 distinct cells are represented (no south-east starvation).
        List<RaidMobSpec> normals12 =
                capped12.stream().filter(m -> !m.archetype().elite()).toList();
        assertEquals(10, normals12.size());
        Map<String, Integer> perCell12 = new HashMap<>();
        for (RaidMobSpec mob : capped12) {
            perCell12.merge(mob.cellX() + "," + mob.cellZ(), 1, Integer::sum);
        }
        assertTrue(
                perCell12.size() >= 10,
                "cap=12 must spread over at least 10 cells, got " + perCell12);
        for (Map.Entry<String, Integer> e : perCell12.entrySet()) {
            assertTrue(e.getValue() <= 2, "round-robin first cycle must not pile into " + e);
        }

        // Determinism under arbitrary input permutations (simulating parallel worker completion).
        List<RaidMobSpec> reversed = new ArrayList<>(plannedFloor2);
        Collections.reverse(reversed);
        assertEquals(
                capped12,
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, reversed, 12),
                "reversed input must yield identical capped output");
        List<RaidMobSpec> shuffled = new ArrayList<>(plannedFloor2);
        Collections.shuffle(shuffled, new Random(20261130L));
        assertEquals(
                capped12,
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, shuffled, 12),
                "shuffled input must yield identical capped output");

        // Case 2: maxPerFloor = 1 and 2 prioritize elites first.
        List<RaidMobSpec> capped1 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 1);
        assertEquals(1, capped1.size());
        assertEquals(RaidMobArchetype.ELITE_VAULT_KNIGHT, capped1.get(0).archetype());

        List<RaidMobSpec> capped2 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 2);
        assertEquals(2, capped2.size());
        assertEquals(RaidMobArchetype.ELITE_VAULT_KNIGHT, capped2.get(0).archetype());
        assertEquals(RaidMobArchetype.ELITE_FORGE_CHAMPION, capped2.get(1).archetype());

        // Case 3: maxPerFloor = 0 (and negative) -> 0 mobs.
        assertEquals(0, RaidModuleSynthesizer.clampMaxMobsPerFloor(0));
        assertEquals(0, RaidModuleSynthesizer.clampMaxMobsPerFloor(-7));
        assertTrue(RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 0).isEmpty());
        assertTrue(RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, -7).isEmpty());

        // Case 4: maxPerFloor = 99 -> clamped to 32 (both elites + 30 earliest normals).
        assertEquals(32, RaidModuleSynthesizer.clampMaxMobsPerFloor(99));
        List<RaidMobSpec> capped99 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 99);
        List<RaidMobSpec> capped32 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 32);
        assertEquals(32, capped99.size(), "maxPerFloor=99 must clamp to 32");
        assertEquals(capped32, capped99);
        assertTrue(containsMob(capped99, 2, 1, 3, 0, RaidMobArchetype.ELITE_VAULT_KNIGHT));
        assertTrue(containsMob(capped99, 2, 2, 3, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION));
        // B-230: with budget 32 over 14 mob cells the round-robin covers every mob cell
        // (first cycle) before dealing seconds/thirds, instead of the canonical first 30.
        assertEquals(
                30,
                capped99.stream().filter(m -> !m.archetype().elite()).count());
        Set<String> cells99 = new HashSet<>();
        for (RaidMobSpec mob : capped99) {
            cells99.add(mob.cellX() + "," + mob.cellZ());
        }
        assertEquals(14, cells99.size(), "cap=32 round-robin must reach every mob cell: " + cells99);
        assertCanonicalOrder(capped99);
    }

    @Test
    void twoStageMobCapDoesNotSkipThirdOrMoreElitesInStageTwoAndIsOrderInvariant() {
        // P1-05 regression: same floor has 3 TIER_4_ELITE_VAULT rooms (including duplicate
        // template ID) plus normal rooms. Stage 1 reserves the first 2 slot-0 elites; Stage 2
        // MUST fill the 3rd elite as well up to cap instead of permanently skipping it.
        int width = 3;
        int depth = 3;
        int floors = 3;
        List<RaidCell> cells = new ArrayList<>();
        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        Map<RaidCell, RaidModuleType> types = new LinkedHashMap<>();
        Map<RaidCell, RaidRoomSize> roomSizes = new LinkedHashMap<>();
        List<RaidMobSpec> plannedFloor2 = new ArrayList<>();

        RaidRoomTemplate royalGuard = RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_ROYAL_GUARD");
        RaidRoomTemplate deepcoreGuard =
                RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_DEEPCORE_GUARD");
        RaidRoomTemplate normalRoom = RaidRoomCatalog.requireById("VAULT_FORGE_JUNCTION_CRUCIBLE");

        for (int floor = 0; floor < floors; floor++) {
            RaidFloorTheme theme = RaidFloorTheme.forFloor(floor, floors);
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    String templateId;
                    RaidModuleType moduleType;
                    if (floor == 0 && x == 0 && z == 0) {
                        templateId = "FACILITY_ENTRANCE_DOCK";
                        moduleType = RaidModuleType.ENTRANCE;
                    } else if (floor == 2 && x == 2 && z == 2) {
                        templateId = "VAULT_FORGE_EXIT";
                        moduleType = RaidModuleType.EXIT;
                    } else if (floor == 2 && x == 0 && z == 0) {
                        // Elite room #1 (duplicate template A)
                        templateId = royalGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && x == 1 && z == 0) {
                        // Elite room #2 (duplicate template A)
                        templateId = royalGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && x == 2 && z == 0) {
                        // Elite room #3 (template B) — must NOT be skipped in Stage 2!
                        templateId = deepcoreGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && x == 0 && z == 1) {
                        // Elite room #4 (template B) at later position
                        templateId = deepcoreGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && z == 1) {
                        templateId = normalRoom.id();
                        moduleType = RaidModuleType.JUNCTION;
                    } else {
                        templateId =
                                RaidRoomCatalog.templatesFor(theme, RaidModuleType.CORRIDOR)
                                        .get(0)
                                        .id();
                        moduleType = RaidModuleType.CORRIDOR;
                    }
                    RaidCell cell = new RaidCell(floor, x, z, theme, templateId);
                    cells.add(cell);
                    connections.put(cell, Set.of());
                    types.put(cell, moduleType);
                    roomSizes.put(cell, new RaidRoomSize(16, 16));

                    if (floor == 2) {
                        RaidRoomTemplate template = RaidRoomCatalog.requireById(templateId);
                        List<RaidMobArchetype> archetypes = template.mobArchetypes();
                        for (int slot = 0; slot < archetypes.size(); slot++) {
                            plannedFloor2.add(
                                    new RaidMobSpec(
                                            512 + x * 16 + 4 + slot,
                                            FLOOR_Y + 1,
                                            z * 16 + 4,
                                            2,
                                            x,
                                            z,
                                            slot,
                                            archetypes.get(slot)));
                        }
                    }
                }
            }
        }
        // 4 elite rooms (4 elites + 8 escorts = 12 mobs) + 2 normal junction rooms (6 mobs) + 2 corridor rooms
        long totalPlannedElites = plannedFloor2.stream().filter(m -> m.archetype().elite()).count();
        assertEquals(4L, totalPlannedElites, "fixture must include 4 elites across 4 TIER_4 rooms");

        RaidLayout layout =
                new RaidLayout(
                        width,
                        depth,
                        floors,
                        16,
                        16,
                        256,
                        888L,
                        cells.get(0),
                        cells.get(cells.size() - 1),
                        cells,
                        connections,
                        types,
                        roomSizes,
                        List.of());

        // Case A: cap = 12 -> all 4 elites (including 3rd and 4th!) are included because the
        // B-230 round-robin first cycle serves every mob cell (8 cells) before seconds, so
        // each elite room's slot-0 elite is picked in cycle one.
        List<RaidMobSpec> capped12 = RaidModuleSynthesizer.applyPerFloorMobCap(layout, plannedFloor2, 12);
        assertEquals(12, capped12.size(), "must fill all the way to cap=12 without skipping 3rd/4th elite");
        assertEquals(4L, capped12.stream().filter(m -> m.archetype().elite()).count());
        assertTrue(containsMob(capped12, 2, 0, 0, 0, RaidMobArchetype.ELITE_VAULT_KNIGHT));
        assertTrue(containsMob(capped12, 2, 1, 0, 0, RaidMobArchetype.ELITE_VAULT_KNIGHT));
        assertTrue(containsMob(capped12, 2, 2, 0, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION));
        assertTrue(containsMob(capped12, 2, 0, 1, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION));
        assertCanonicalOrder(capped12);

        // Case B: only the 3 elite rooms (9 specs total) with cap = 12 -> all 9 specs kept (3 elites, no shortfall).
        List<RaidMobSpec> threeEliteRoomsOnly =
                plannedFloor2.stream().filter(m -> m.cellZ() == 0).toList();
        assertEquals(9, threeEliteRoomsOnly.size());
        List<RaidMobSpec> cappedThreeRooms =
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, threeEliteRoomsOnly, 12);
        assertEquals(9, cappedThreeRooms.size(), "3rd elite must not cause shortfall below total specs");
        assertEquals(3L, cappedThreeRooms.stream().filter(m -> m.archetype().elite()).count());
        assertTrue(containsMob(cappedThreeRooms, 2, 2, 0, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION));

        // Case C: permutation/worker-order invariance with reversed and shuffled inputs.
        List<RaidMobSpec> reversed = new ArrayList<>(plannedFloor2);
        Collections.reverse(reversed);
        assertEquals(capped12, RaidModuleSynthesizer.applyPerFloorMobCap(layout, reversed, 12));
        List<RaidMobSpec> shuffled = new ArrayList<>(plannedFloor2);
        Collections.shuffle(shuffled, new Random(2026113099L));
        assertEquals(capped12, RaidModuleSynthesizer.applyPerFloorMobCap(layout, shuffled, 12));
    }

    @Test
    void fairMobCapIsSeedDeterministicCoversAllCellsWhenBudgetAllowsAndHasNoFixedRegionBias() {
        // B-230: 12 cells on one floor, 3 planned mobs each.
        RaidLayout layout = RaidLayoutGenerator.generate(3, 4, 3, 8, 25, 256, 999L);
        List<RaidMobSpec> planned = new ArrayList<>();
        for (int z = 0; z < 4; z++) {
            for (int x = 0; x < 3; x++) {
                for (int slot = 0; slot < 3; slot++) {
                    planned.add(
                            new RaidMobSpec(
                                    256 + x * 25 + 4 + slot,
                                    FLOOR_Y + 1,
                                    z * 25 + 4,
                                    1,
                                    x,
                                    z,
                                    slot,
                                    RaidMobArchetype.FACILITY_GUARD_ZOMBIE));
                }
            }
        }
        assertEquals(36, planned.size());

        // Same seed -> identical result, independent of input order; cap respected.
        List<RaidMobSpec> first =
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, planned, 12, 12345L);
        assertEquals(12, first.size(), "floor cap 12 must be respected exactly when candidates remain");
        assertEquals(
                first,
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, planned, 12, 12345L),
                "same distribution seed must be deterministic");
        List<RaidMobSpec> reversed = new ArrayList<>(planned);
        Collections.reverse(reversed);
        assertEquals(
                first,
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, reversed, 12, 12345L),
                "worker/input order must not change the fair allocation");
        assertCanonicalOrder(first);

        // Budget covers every candidate cell (12 cells, cap 12): exactly one per cell.
        Map<String, Integer> perCell = new HashMap<>();
        for (RaidMobSpec mob : first) {
            perCell.merge(mob.cellX() + "," + mob.cellZ(), 1, Integer::sum);
        }
        assertEquals(12, perCell.size(), "every candidate cell must be served when budget allows");
        assertTrue(perCell.values().stream().allMatch(v -> v == 1), "one per cell in cycle one: " + perCell);

        // Scarce budget (cap 4 of 12 cells): over representative seeds every cell is served
        // sometimes and no fixed region (north-west or south-east) is always/never picked.
        Set<String> everSelected = new HashSet<>();
        boolean southEastEverSelected = false;
        boolean southEastEverSkipped = false;
        boolean northWestEverSelected = false;
        boolean northWestEverSkipped = false;
        for (long seed = 1; seed <= 40; seed++) {
            List<RaidMobSpec> capped =
                    RaidModuleSynthesizer.applyPerFloorMobCap(layout, planned, 4, seed);
            assertEquals(4, capped.size(), "seed=" + seed);
            assertCanonicalOrder(capped);
            Set<String> cells = new HashSet<>();
            for (RaidMobSpec mob : capped) {
                String key = mob.cellX() + "," + mob.cellZ();
                cells.add(key);
                everSelected.add(key);
                assertEquals(0, mob.slotIndex(), "cycle-one picks are slot 0: seed=" + seed);
            }
            assertEquals(4, cells.size(), "scarce budget must spread one per cell: seed=" + seed);
            if (cells.contains("2,3")) {
                southEastEverSelected = true;
            } else {
                southEastEverSkipped = true;
            }
            if (cells.contains("0,0")) {
                northWestEverSelected = true;
            } else {
                northWestEverSkipped = true;
            }
        }
        assertEquals(12, everSelected.size(), "every cell must be selected for some seed: " + everSelected);
        assertTrue(southEastEverSelected && southEastEverSkipped, "south-east cell must vary by seed");
        assertTrue(northWestEverSelected && northWestEverSkipped, "north-west cell must vary by seed");
    }

    @Test
    void fairMobCapWithCapEqualToCellCountCoversEliteReservedCellsAndEveryPlainCell() {
        // B-230 patrol P2 regression: Stage-1 elite reserves cover their cells, so the
        // Stage-2 first cycle must defer those cells. With cap == mob-cell count every
        // candidate cell (elite rooms included) receives exactly its slot-0 spec; an
        // elite escort in cycle one would starve a plain cell instead.
        int width = 4;
        int depth = 4;
        int floors = 3;
        List<RaidCell> cells = new ArrayList<>();
        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        Map<RaidCell, RaidModuleType> types = new LinkedHashMap<>();
        Map<RaidCell, RaidRoomSize> roomSizes = new LinkedHashMap<>();
        List<RaidMobSpec> planned = new ArrayList<>();

        RaidRoomTemplate normalRoom = RaidRoomCatalog.requireById("VAULT_FORGE_JUNCTION_CRUCIBLE");
        RaidRoomTemplate royalGuard = RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_ROYAL_GUARD");
        RaidRoomTemplate deepcoreGuard =
                RaidRoomCatalog.requireById("VAULT_FORGE_LOOT_DEEPCORE_GUARD");

        for (int floor = 0; floor < floors; floor++) {
            RaidFloorTheme theme = RaidFloorTheme.forFloor(floor, floors);
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    String templateId;
                    RaidModuleType moduleType;
                    if (floor == 0 && x == 0 && z == 0) {
                        templateId = "FACILITY_ENTRANCE_DOCK";
                        moduleType = RaidModuleType.ENTRANCE;
                    } else if (floor == 2 && x == 3 && z == 3) {
                        templateId = "VAULT_FORGE_EXIT";
                        moduleType = RaidModuleType.EXIT;
                    } else if (floor == 2 && x == 0 && z == 3) {
                        templateId = "VAULT_FORGE_ELEVATOR_AIRLOCK";
                        moduleType = RaidModuleType.ELEVATOR;
                    } else if (floor == 2 && x == 1 && z == 3) {
                        templateId = royalGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2 && x == 2 && z == 3) {
                        templateId = deepcoreGuard.id();
                        moduleType = RaidModuleType.LOOT;
                    } else if (floor == 2) {
                        templateId = normalRoom.id();
                        moduleType = RaidModuleType.JUNCTION;
                    } else {
                        templateId =
                                RaidRoomCatalog.templatesFor(theme, RaidModuleType.CORRIDOR)
                                        .get(0)
                                        .id();
                        moduleType = RaidModuleType.CORRIDOR;
                    }
                    RaidCell cell = new RaidCell(floor, x, z, theme, templateId);
                    cells.add(cell);
                    connections.put(cell, Set.of());
                    types.put(cell, moduleType);
                    roomSizes.put(cell, new RaidRoomSize(16, 16));

                    if (floor == 2) {
                        RaidRoomTemplate template = RaidRoomCatalog.requireById(templateId);
                        List<RaidMobArchetype> archetypes = template.mobArchetypes();
                        for (int slot = 0; slot < archetypes.size(); slot++) {
                            planned.add(
                                    new RaidMobSpec(
                                            512 + x * 16 + 4 + slot,
                                            FLOOR_Y + 1,
                                            z * 16 + 4,
                                            2,
                                            x,
                                            z,
                                            slot,
                                            archetypes.get(slot)));
                        }
                    }
                }
            }
        }
        // 12 plain junction cells x3 + 2 elite rooms x3 = 42 specs over 14 mob cells.
        assertEquals(42, planned.size(), "fixture: 14 mob cells x 3 specs");
        Set<String> mobCells = new HashSet<>();
        for (RaidMobSpec mob : planned) {
            mobCells.add(mob.cellX() + "," + mob.cellZ());
        }
        assertEquals(14, mobCells.size());

        RaidLayout layout =
                new RaidLayout(
                        width, depth, floors, 16, 16, 256, 31337L,
                        cells.get(0), cells.get(cells.size() - 1), cells, connections, types,
                        roomSizes, List.of());

        // cap == mob-cell count: every cell covered exactly once (slot 0), elites reserved,
        // no escort displaces a plain cell. Holds for the layout seed and other seeds.
        for (long distributionSeed : new long[] {31337L, 1L, 2L, 3L, 42L, 99L, 12345L}) {
            List<RaidMobSpec> capped =
                    RaidModuleSynthesizer.applyPerFloorMobCap(
                            layout, planned, 14, distributionSeed);
            String label = "distributionSeed=" + distributionSeed;
            assertEquals(14, capped.size(), label);
            assertTrue(
                    containsMob(capped, 2, 1, 3, 0, RaidMobArchetype.ELITE_VAULT_KNIGHT), label);
            assertTrue(
                    containsMob(capped, 2, 2, 3, 0, RaidMobArchetype.ELITE_FORGE_CHAMPION), label);
            assertEquals(
                    2L,
                    capped.stream().filter(m -> m.archetype().elite()).count(),
                    label + ": only the two reserved elites");
            Set<String> covered = new HashSet<>();
            for (RaidMobSpec mob : capped) {
                assertEquals(0, mob.slotIndex(), label + ": cycle-one/reserve picks are slot 0");
                covered.add(mob.cellX() + "," + mob.cellZ());
            }
            assertEquals(mobCells, covered, label + ": every mob cell must be covered at cap=cellCount");
            assertCanonicalOrder(capped);
        }

        // Layout-seed path (3-arg) and input-order invariance at the same cap.
        List<RaidMobSpec> capped =
                RaidModuleSynthesizer.applyPerFloorMobCap(layout, planned, 14);
        assertEquals(14, capped.size());
        List<RaidMobSpec> reversed = new ArrayList<>(planned);
        Collections.reverse(reversed);
        assertEquals(capped, RaidModuleSynthesizer.applyPerFloorMobCap(layout, reversed, 14));
    }

    @Test
    void tierAwareSynthesisExcludesEliteVaultForT1T2AndKeepsT3T4Mobs() {
        // B-230 end-to-end (synthesizer): T1/T2 plans contain no T4 elite template mobs,
        // T3/T4 plans still may (legacy tier-unspecified synthesis is unchanged).
        for (RaidTier tier : new RaidTier[] {RaidTier.TIER_1, RaidTier.TIER_2}) {
            for (long seed = 0; seed < 16; seed++) {
                RaidBuildPlan plan =
                        RaidModuleSynthesizer.synthesize(
                                3, 4, tier.floors(), 8, 25, 256, FLOOR_Y, INTERIOR_HEIGHT, seed,
                                null, -64, 319, true, 12, 1, tier);
                for (String templateId : plan.uniqueTemplateIds()) {
                    assertTrue(
                            RaidRoomCatalog.isEligibleForTier(
                                    RaidRoomCatalog.requireById(templateId), tier),
                            tier + " seed=" + seed + " ineligible template " + templateId);
                }
                for (RaidMobSpec mob : plan.mobSpawns()) {
                    assertFalse(
                            mob.archetype().elite(),
                            tier + " seed=" + seed + " elite mob leaked: " + mob);
                    assertEquals(
                            RaidCoordinates.playerFeetY(FLOOR_Y),
                            mob.y(),
                            1e-9,
                            "planned mob feet Y must match floor contract");
                }
            }
        }
        // T4 legacy pool still reachable through synthesis (mob + template level).
        boolean sawEliteMob = false;
        for (long seed = 0; seed < 32 && !sawEliteMob; seed++) {
            RaidBuildPlan plan =
                    RaidModuleSynthesizer.synthesize(
                            3, 4, 4, 8, 25, 256, FLOOR_Y, INTERIOR_HEIGHT, seed, null, -64, 319,
                            true, 32, 1, RaidTier.TIER_4);
            for (RaidMobSpec mob : plan.mobSpawns()) {
                if (mob.archetype().elite()) {
                    sawEliteMob = true;
                    break;
                }
            }
        }
        assertTrue(sawEliteMob, "T4 synthesis must still be able to draw elite vault rooms");
    }

    @Test
    void endToEndSynthesizerHonorsZeroDefaultAndClampedMaxPerFloorCaps() {
        RaidBuildPlan zeroCap =
                RaidModuleSynthesizer.synthesize(
                        4, 5, 3, 8, 8, 256, FLOOR_Y, INTERIOR_HEIGHT, 99L, null, 0, 2);
        assertTrue(zeroCap.mobSpawns().isEmpty(), "maxPerFloor=0 must emit 0 mobs");

        RaidBuildPlan defaultCap =
                RaidModuleSynthesizer.synthesize(
                        4, 5, 3, 8, 8, 256, FLOOR_Y, INTERIOR_HEIGHT, 99L, null, 12, 2);
        Map<Integer, Integer> perFloor12 = countByFloor(defaultCap.mobSpawns());
        for (int floor = 0; floor < 3; floor++) {
            int count = perFloor12.getOrDefault(floor, 0);
            assertTrue(count > 0 && count <= 12, "floor=" + floor + " count=" + count);
        }

        RaidBuildPlan clampedCap =
                RaidModuleSynthesizer.synthesize(
                        4, 5, 3, 8, 8, 256, FLOOR_Y, INTERIOR_HEIGHT, 99L, null, 99, 2);
        RaidBuildPlan explicit32 =
                RaidModuleSynthesizer.synthesize(
                        4, 5, 3, 8, 8, 256, FLOOR_Y, INTERIOR_HEIGHT, 99L, null, 32, 2);
        assertEquals(explicit32.mobSpawns(), clampedCap.mobSpawns());
        for (Map.Entry<Integer, Integer> entry : countByFloor(clampedCap.mobSpawns()).entrySet()) {
            assertTrue(
                    entry.getValue() <= 32,
                    "floor=" + entry.getKey() + " exceeded clamp 32: " + entry.getValue());
        }
    }

    private static boolean containsMob(
            List<RaidMobSpec> specs,
            int floor,
            int cellX,
            int cellZ,
            int slotIndex,
            RaidMobArchetype archetype) {
        for (RaidMobSpec spec : specs) {
            if (spec.floor() == floor
                    && spec.cellX() == cellX
                    && spec.cellZ() == cellZ
                    && spec.slotIndex() == slotIndex
                    && spec.archetype() == archetype) {
                return true;
            }
        }
        return false;
    }

    private static void assertCanonicalOrder(List<RaidMobSpec> specs) {
        Comparator<RaidMobSpec> order =
                Comparator.comparingInt(RaidMobSpec::floor)
                        .thenComparingInt(RaidMobSpec::cellZ)
                        .thenComparingInt(RaidMobSpec::cellX)
                        .thenComparingInt(RaidMobSpec::slotIndex);
        for (int i = 1; i < specs.size(); i++) {
            assertTrue(
                    order.compare(specs.get(i - 1), specs.get(i)) < 0,
                    "mobSpawns not strictly ordered at index " + i);
        }
    }

    private static Map<Integer, Integer> countByFloor(List<RaidMobSpec> specs) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (RaidMobSpec spec : specs) {
            counts.merge(spec.floor(), 1, Integer::sum);
        }
        return counts;
    }
}
