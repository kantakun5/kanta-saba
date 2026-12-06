package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidRoomTemplate.SynthesisResult;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Pure-Java contract tests for {@link RaidRoomArchitecture} (B-159 Wave 1A):
 * weathered floors, themed inlays, doorway arches &amp; stub ribs, wall reliefs, high-ceiling
 * corbels/beams/chandeliers, corner set-pieces, special-room landmarks, 3-theme 20x20x9 boss
 * arenas, determinism, and Paper 26.2 {@code blockDataSpec} validity.
 */
final class RaidRoomArchitectureTest {
    private static final int FLOOR_Y = 63;
    private static final Set<RaidDirection> ALL_DIRS = EnumSet.allOf(RaidDirection.class);
    private static final Set<String> CARDINAL_FACINGS = Set.of("north", "south", "east", "west");
    private static final Set<String> BARREL_FACINGS =
            Set.of("north", "south", "east", "west", "up", "down");
    private static final Set<String> VALID_HALF = Set.of("top", "bottom");
    private static final Set<String> VALID_SLAB_TYPE = Set.of("top", "bottom", "double");
    private static final Set<String> VALID_BOOL = Set.of("true", "false");
    private static final Set<String> VALID_AXIS = Set.of("x", "y", "z");
    private static final Set<String> VALID_BUTTON_FACE = Set.of("floor", "wall", "ceiling");

    private record Pos(int x, int y, int z) {}

    private static Map<Pos, RaidBlockEdit> indexLocal(SynthesisResult result) {
        Map<Pos, RaidBlockEdit> map = new HashMap<>(result.edits().size() * 2);
        for (RaidBlockEdit edit : result.edits()) {
            Pos key = new Pos(edit.x(), edit.y() - FLOOR_Y, edit.z());
            RaidBlockEdit prev = map.put(key, edit);
            assertTrue(prev == null, "duplicate coordinate emitted: " + edit);
        }
        return map;
    }

    private static SynthesisResult synth(
            String templateId,
            int floor,
            int cx,
            int cz,
            int stride,
            int w,
            int d,
            Set<RaidDirection> connections,
            long seed) {
        RaidRoomTemplate template = RaidRoomCatalog.requireById(templateId);
        RaidCell cell = new RaidCell(floor, cx, cz, template.theme(), template.id());
        int height = RaidRoomHeight.interiorHeight(template.moduleType());
        return template.synthesize(cell, stride, w, d, 0, FLOOR_Y, 0, height, connections, seed);
    }

    @Test
    void synthesisIsStrictlyDeterministicAcrossRepeatedAndParallelRuns() {
        String[] ids = {
            "FACILITY_ENTRANCE_DOCK",
            "FACILITY_ELEVATOR_CONTROL",
            "FACILITY_JUNCTION_SWITCHBOARD",
            "FACILITY_BOSS_ARENA",
            "ARCHIVE_JUNCTION_READING_ROOM",
            "ARCHIVE_SECONDARY_EXIT",
            "ARCHIVE_BOSS_ARENA",
            "VAULT_FORGE_EXIT",
            "VAULT_FORGE_JUNCTION_CRUCIBLE",
            "VAULT_FORGE_BOSS_ARENA"
        };
        for (String id : ids) {
            SynthesisResult first = synth(id, 1, 2, 1, 25, 16, 16, ALL_DIRS, 4242L);
            SynthesisResult second = synth(id, 1, 2, 1, 25, 16, 16, ALL_DIRS, 4242L);
            assertEquals(first.edits(), second.edits(), id + " edits must be deterministic");
            assertEquals(first.chests(), second.chests(), id + " chests must be deterministic");
            assertEquals(first.mobs(), second.mobs(), id + " mobs must be deterministic");
        }

        // Different cell coordinates or seeds vary weathering deterministically.
        SynthesisResult cellA = synth("FACILITY_LOOT_STORAGE", 0, 0, 0, 25, 16, 16, ALL_DIRS, 77L);
        SynthesisResult cellB = synth("FACILITY_LOOT_STORAGE", 0, 1, 2, 25, 16, 16, ALL_DIRS, 77L);
        assertNotEquals(cellA.edits(), cellB.edits(), "different cell coords should vary weathering");

        // End-to-end parallel determinism (worker=1 vs worker=4).
        RaidBuildPlan single =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, FLOOR_Y, 6, 42L, null, 12, 1);
        RaidBuildPlan quad =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, FLOOR_Y, 6, 42L, null, 12, 4);
        assertEquals(single.edits(), quad.edits(), "worker=1 and worker=4 edits must match exactly");
    }

    @Test
    void floorsShowDeterministicWeatheringThemedCrossInlaysAndProtectSealedObsidian() {
        // FACILITY: copper industrial P0 line + corner SEA_LANTERN + aged floor weathering.
        SynthesisResult fac =
                synth("FACILITY_JUNCTION_SWITCHBOARD", 0, 1, 1, 25, 16, 16, ALL_DIRS, 101L);
        Map<Pos, RaidBlockEdit> facMap = indexLocal(fac);
        int mid = 12;
        assertEquals(Material.SEA_LANTERN, facMap.get(new Pos(mid - 1, 0, mid - 1)).material());
        assertEquals(Material.SEA_LANTERN, facMap.get(new Pos(mid + 1, 0, mid + 1)).material());
        assertEquals(Material.WAXED_CUT_COPPER, facMap.get(new Pos(mid, 0, mid)).material());
        assertEquals(Material.WAXED_CHISELED_COPPER, facMap.get(new Pos(mid - 1, 0, mid)).material());
        assertTrue(
                containsAnyAtY(
                        fac, 0, Set.of(Material.CRACKED_STONE_BRICKS, Material.POLISHED_ANDESITE)),
                "FACILITY floor must include weathered stone/andesite noise");
        // SEALED_MAGMA must retain OBSIDIAN base and 5 GLASS seal blocks.
        assertSealedHazardIntact(facMap, Material.MAGMA_BLOCK);

        // ARCHIVE: red/purple terracotta carpet runner + chiseled stone brick border.
        SynthesisResult arc =
                synth("ARCHIVE_JUNCTION_READING_ROOM", 1, 1, 2, 25, 16, 16, ALL_DIRS, 202L);
        Map<Pos, RaidBlockEdit> arcMap = indexLocal(arc);
        assertEquals(Material.PURPLE_TERRACOTTA, arcMap.get(new Pos(mid, 0, mid)).material());
        assertEquals(Material.RED_TERRACOTTA, arcMap.get(new Pos(mid, 0, mid - 1)).material());
        assertEquals(
                Material.CHISELED_STONE_BRICKS, arcMap.get(new Pos(mid - 1, 0, mid - 3)).material());
        assertTrue(
                containsAnyAtY(
                        arc,
                        0,
                        Set.of(
                                Material.CRACKED_STONE_BRICKS,
                                Material.MOSSY_STONE_BRICKS,
                                Material.CHISELED_STONE_BRICKS)),
                "ARCHIVE floor must include weathered masonry");

        // VAULT_FORGE: gilded blackstone border + shroomlight magma veins + SEALED_LAVA obsidian.
        SynthesisResult forge =
                synth("VAULT_FORGE_JUNCTION_CRUCIBLE", 2, 2, 1, 25, 16, 16, ALL_DIRS, 303L);
        Map<Pos, RaidBlockEdit> forgeMap = indexLocal(forge);
        assertEquals(Material.SHROOMLIGHT, forgeMap.get(new Pos(mid - 1, 0, mid - 1)).material());
        assertEquals(Material.GILDED_BLACKSTONE, forgeMap.get(new Pos(mid, 0, mid)).material());
        assertEquals(Material.SHROOMLIGHT, forgeMap.get(new Pos(mid, 0, mid - 4)).material());
        assertTrue(
                containsAnyAtY(
                        forge,
                        0,
                        Set.of(
                                Material.CRACKED_POLISHED_BLACKSTONE_BRICKS,
                                Material.GILDED_BLACKSTONE,
                                Material.POLISHED_BASALT)),
                "VAULT_FORGE floor must include weathered blackstone/basalt");
        assertSealedHazardIntact(forgeMap, Material.LAVA);
    }

    @Test
    void doorwaysBuildGatePillarsKeystonesVaultedArchesAndLongStubRibs() {
        int stride = 25;
        int size = 12;
        int rx0 = (stride - size) / 2; // 6
        int rz0 = (stride - size) / 2; // 6
        int mid = stride / 2; // 12

        // FACILITY doorway + long NORTH stub.
        SynthesisResult fac =
                synth("FACILITY_LOOT_STORAGE", 0, 0, 1, stride, size, size, ALL_DIRS, 11L);
        Map<Pos, RaidBlockEdit> facMap = indexLocal(fac);
        RaidRoomTemplate.RoomStyle facStyle =
                RaidRoomCatalog.requireById("FACILITY_LOOT_STORAGE").style();
        // Gate pillars on room wall (offset=+/-2).
        assertEquals(facStyle.wallPillar(), facMap.get(new Pos(mid - 2, 2, rz0)).material());
        assertEquals(facStyle.wallPillar(), facMap.get(new Pos(mid + 2, 3, rz0)).material());
        // Keystone at ly=4.
        RaidBlockEdit facKey = facMap.get(new Pos(mid, 4, rz0));
        assertEquals(Material.WAXED_COPPER_BULB, facKey.material());
        assertEquals("minecraft:waxed_copper_bulb[lit=true]", facKey.blockDataSpec());
        assertEquals(Material.WAXED_CUT_COPPER, facMap.get(new Pos(mid - 1, 4, rz0)).material());
        // Interior vaulted arch at lz=rz0+1, ly=4 (inverted stairs + top slab).
        RaidBlockEdit archL = facMap.get(new Pos(mid - 1, 4, rz0 + 1));
        RaidBlockEdit archC = facMap.get(new Pos(mid, 4, rz0 + 1));
        RaidBlockEdit archR = facMap.get(new Pos(mid + 1, 4, rz0 + 1));
        assertEquals(Material.DEEPSLATE_TILE_STAIRS, archL.material());
        assertEquals("minecraft:deepslate_tile_stairs[facing=west,half=top]", archL.blockDataSpec());
        assertEquals(Material.WAXED_CUT_COPPER_SLAB, archC.material());
        assertEquals("minecraft:waxed_cut_copper_slab[type=top]", archC.blockDataSpec());
        assertEquals(Material.DEEPSLATE_TILE_STAIRS, archR.material());
        assertEquals("minecraft:deepslate_tile_stairs[facing=east,half=top]", archR.blockDataSpec());
        // Doorway opening ly=1..3 stays completely AIR.
        for (int off = -1; off <= 1; off++) {
            for (int ly = 1; ly <= 3; ly++) {
                assertEquals(Material.AIR, facMap.get(new Pos(mid + off, ly, rz0)).material());
                assertEquals(Material.AIR, facMap.get(new Pos(mid + off, ly, rz0 + 1)).material());
            }
        }
        // Stub ribs at dist=2 (lz=4) and dist=5 (lz=1), while outer boundary lz=0 stays untouched!
        for (int lz : new int[] {rz0 - 2, rz0 - 5}) {
            assertEquals(facStyle.wallPillar(), facMap.get(new Pos(mid - 2, 2, lz)).material());
            assertEquals(facStyle.wallPillar(), facMap.get(new Pos(mid + 2, 2, lz)).material());
            assertEquals(
                    facStyle.ceilingFallbackLamp(), facMap.get(new Pos(mid, 4, lz)).material());
        }
        assertEquals(facStyle.wall(), facMap.get(new Pos(mid - 2, 2, 0)).material());
        assertEquals(facStyle.ceiling(), facMap.get(new Pos(mid, 4, 0)).material());
        assertEquals(facStyle.floorPath(), facMap.get(new Pos(mid, 0, 0)).material());

        // ARCHIVE & VAULT_FORGE distinct keystones & arch materials.
        SynthesisResult arc =
                synth("ARCHIVE_LOOT_SCRIPTORIUM", 1, 0, 1, stride, size, size, ALL_DIRS, 22L);
        Map<Pos, RaidBlockEdit> arcMap = indexLocal(arc);
        assertEquals(Material.CHISELED_STONE_BRICKS, arcMap.get(new Pos(mid, 4, rz0)).material());
        assertEquals(Material.SEA_LANTERN, arcMap.get(new Pos(mid - 1, 4, rz0)).material());
        assertEquals(Material.STONE_BRICK_STAIRS, arcMap.get(new Pos(mid - 1, 4, rz0 + 1)).material());
        assertEquals(Material.STONE_BRICK_SLAB, arcMap.get(new Pos(mid, 4, rz0 + 1)).material());

        SynthesisResult forge =
                synth("VAULT_FORGE_LOOT_BULLION", 2, 0, 1, stride, size, size, ALL_DIRS, 33L);
        Map<Pos, RaidBlockEdit> forgeMap = indexLocal(forge);
        assertEquals(Material.GILDED_BLACKSTONE, forgeMap.get(new Pos(mid, 4, rz0)).material());
        assertEquals(Material.SHROOMLIGHT, forgeMap.get(new Pos(mid + 1, 4, rz0)).material());
        assertEquals(
                Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                forgeMap.get(new Pos(rx0 + 1, 4, mid - 1)).material());
        assertEquals(
                Material.POLISHED_BLACKSTONE_BRICK_SLAB,
                forgeMap.get(new Pos(rx0 + 1, 4, mid)).material());
    }

    @Test
    void perimeterWallReliefHighCeilingCorbelsBeamsChandeliersAndArchiveCobwebs() {
        int stride = 25;
        int size = 14;
        int mid = stride / 2;
        int rx0 = (stride - size) / 2; // 5
        int rx1 = rx0 + size - 1; // 18
        int rz0 = rx0;
        int rz1 = rx1;

        // FACILITY JUNCTION (height 7, 14x14): copper ducts, lit copper bulbs, corbels, beams, 3x3 chandelier.
        SynthesisResult fac =
                synth(
                        "FACILITY_JUNCTION_SECURITY",
                        0,
                        1,
                        0,
                        stride,
                        size,
                        size,
                        Set.of(RaidDirection.NORTH),
                        55L);
        Map<Pos, RaidBlockEdit> facMap = indexLocal(fac);
        assertTrue(
                containsAnyAtY(
                        fac,
                        2,
                        Set.of(Material.WAXED_CHISELED_COPPER, Material.WAXED_OXIDIZED_CHISELED_COPPER)),
                "FACILITY walls must include opaque chiseled copper industrial panels (no void sky leak)");
        assertTrue(
                containsAnyAtY(fac, 4, Set.of(Material.WAXED_COPPER_BULB)),
                "FACILITY walls must include lit waxed copper bulbs at ly=4");
        // 3x3 chandelier at ly=7 (chains + inverted copper stairs) and ly=6 (hanging lanterns), center AIR!
        assertEquals(Material.WAXED_COPPER_BULB, facMap.get(new Pos(mid, 8, mid)).material());
        assertEquals(Material.IRON_CHAIN, facMap.get(new Pos(mid - 1, 7, mid)).material());
        assertEquals("minecraft:iron_chain[axis=y]", facMap.get(new Pos(mid - 1, 7, mid)).blockDataSpec());
        assertEquals(Material.LANTERN, facMap.get(new Pos(mid - 1, 6, mid)).material());
        assertEquals("minecraft:lantern[hanging=true]", facMap.get(new Pos(mid - 1, 6, mid)).blockDataSpec());
        assertEquals(Material.WAXED_CUT_COPPER_STAIRS, facMap.get(new Pos(mid - 1, 7, mid - 1)).material());
        for (int ly = 2; ly <= 7; ly++) {
            assertEquals(Material.AIR, facMap.get(new Pos(mid, ly, mid)).material(), "center shaft AIR");
        }
        // Two-tier corbel at ly=6..7 along south inner wall.
        assertEquals(Material.DEEPSLATE_TILE_STAIRS, facMap.get(new Pos(rx0 + 4, 6, rz1 - 1)).material());
        assertEquals(Material.POLISHED_DEEPSLATE, facMap.get(new Pos(rx0 + 4, 7, rz1 - 1)).material());

        // ARCHIVE BOOK_WALL JUNCTION (height 7, 14x14): ly=3 BOOKSHELF + ly=4 DARK_OAK_PLANKS + SOUL_LANTERN chandelier + COBWEB corners.
        SynthesisResult arc =
                synth(
                        "ARCHIVE_JUNCTION_READING_ROOM",
                        1,
                        1,
                        1,
                        stride,
                        size,
                        size,
                        Set.of(RaidDirection.NORTH),
                        66L);
        Map<Pos, RaidBlockEdit> arcMap = indexLocal(arc);
        assertTrue(
                containsAnyAtY(arc, 3, Set.of(Material.BOOKSHELF)),
                "ARCHIVE BOOK_WALL must raise bookshelves to ly=3");
        assertTrue(
                containsAnyAtY(arc, 4, Set.of(Material.DARK_OAK_PLANKS)),
                "ARCHIVE BOOK_WALL must add dark oak crown shelf at ly=4");
        assertEquals(Material.SOUL_LANTERN, arcMap.get(new Pos(mid + 1, 6, mid)).material());
        assertEquals(
                "minecraft:soul_lantern[hanging=true]",
                arcMap.get(new Pos(mid + 1, 6, mid)).blockDataSpec());
        assertTrue(
                containsAnyAtY(arc, 7, Set.of(Material.COBWEB)),
                "ARCHIVE high ceiling corners must have subtle COBWEB accents");
        assertFalse(
                containsAnyAtY(arc, 1, Set.of(Material.COBWEB))
                        || containsAnyAtY(arc, 2, Set.of(Material.COBWEB))
                        || containsAnyAtY(arc, 3, Set.of(Material.COBWEB)),
                "COBWEB must never appear at combat height ly=1..3");

        // VAULT_FORGE JUNCTION: polished basalt + shroomlight slit at ly=3 + gilded blackstone at ly=4.
        SynthesisResult forge =
                synth(
                        "VAULT_FORGE_JUNCTION_GOLD_GALLERY",
                        2,
                        1,
                        1,
                        stride,
                        size,
                        size,
                        Set.of(RaidDirection.NORTH),
                        77L);
        assertTrue(containsAnyAtY(forge, 2, Set.of(Material.POLISHED_BASALT)));
        assertTrue(containsAnyAtY(forge, 3, Set.of(Material.SHROOMLIGHT)));
        assertTrue(containsAnyAtY(forge, 4, Set.of(Material.GILDED_BLACKSTONE)));
    }

    @Test
    void cornerSetPiecesRespectReservedAndDecorOccupiedAcrossAllThreeThemes() {
        SynthesisResult fac =
                synth("FACILITY_LOOT_PARTS_CAGE", 0, 2, 2, 25, 16, 16, ALL_DIRS, 88L);
        assertTrue(
                containsAnyAtY(fac, 1, Set.of(Material.BARREL)),
                "FACILITY corner set-piece must place BARREL");
        assertTrue(
                containsAnyAtY(fac, 1, Set.of(Material.WAXED_COPPER_BLOCK)),
                "FACILITY corner set-piece must place WAXED_COPPER_BLOCK");
        assertTrue(
                containsSpecAtY(fac, 2, "minecraft:lantern[hanging=false]"),
                "FACILITY corner set-piece must place standing LANTERN");

        SynthesisResult arc =
                synth("ARCHIVE_LOOT_RELIC_CABINET", 1, 2, 2, 25, 16, 16, ALL_DIRS, 89L);
        assertTrue(
                containsAnyAtY(arc, 1, Set.of(Material.BOOKSHELF)),
                "ARCHIVE corner set-piece must place BOOKSHELF");
        assertTrue(
                containsAnyAtY(arc, 1, Set.of(Material.DARK_OAK_STAIRS)),
                "ARCHIVE corner set-piece must place DARK_OAK_STAIRS");
        assertTrue(
                containsSpecAtY(arc, 2, "minecraft:soul_lantern[hanging=false]"),
                "ARCHIVE corner set-piece must place standing SOUL_LANTERN");

        SynthesisResult forge =
                synth("VAULT_FORGE_LOOT_ROYAL_GUARD", 2, 2, 2, 25, 16, 16, ALL_DIRS, 90L);
        assertTrue(
                containsAnyAtY(forge, 1, Set.of(Material.CAULDRON, Material.SMITHING_TABLE)),
                "VAULT_FORGE corner set-piece must place CAULDRON or SMITHING_TABLE");
        assertTrue(
                containsSpecAtY(forge, 2, "minecraft:lantern[hanging=false]"),
                "VAULT_FORGE corner set-piece must place standing LANTERN");
    }

    @Test
    void specialRoomsBuildEntranceLandingElevatorShaftAndExitBeaconCanopy() {
        int stride = 25;
        int mid = stride / 2;

        // ENTRANCE: landing circle (SEA_LANTERN at +/-1,+/-1 and +/-2,+/-2), beams & chandelier.
        SynthesisResult entrance =
                synth("FACILITY_ENTRANCE_DOCK", 0, 0, 0, stride, 14, 14, ALL_DIRS, 12L);
        Map<Pos, RaidBlockEdit> entMap = indexLocal(entrance);
        assertEquals(Material.SEA_LANTERN, entMap.get(new Pos(mid - 1, 0, mid - 1)).material());
        assertEquals(Material.SEA_LANTERN, entMap.get(new Pos(mid + 2, 0, mid + 2)).material());
        assertEquals(Material.WAXED_COPPER_BLOCK, entMap.get(new Pos(mid, 0, mid)).material());
        assertEquals(Material.IRON_CHAIN, entMap.get(new Pos(mid - 1, 6, mid)).material());
        assertEquals(Material.LANTERN, entMap.get(new Pos(mid - 1, 5, mid)).material());
        for (int ly = 1; ly <= 6; ly++) {
            assertEquals(Material.AIR, entMap.get(new Pos(mid, ly, mid)).material());
        }

        // ELEVATOR: ly=4..6 four-corner IRON_CHAIN shaft + 3x3 ceiling luminous frame + ly=1..3 AIR.
        SynthesisResult elev =
                synth("FACILITY_ELEVATOR_CONTROL", 0, 1, 1, stride, 14, 14, ALL_DIRS, 13L);
        Map<Pos, RaidBlockEdit> elevMap = indexLocal(elev);
        assertEquals(Material.COPPER_BLOCK, elevMap.get(new Pos(mid, 0, mid)).material());
        assertEquals(
                Material.POLISHED_BLACKSTONE_BUTTON, elevMap.get(new Pos(mid, 1, mid)).material());
        for (int dx : new int[] {-1, 1}) {
            for (int dz : new int[] {-1, 1}) {
                for (int ly = 1; ly <= 3; ly++) {
                    assertEquals(
                            Material.AIR, elevMap.get(new Pos(mid + dx, ly, mid + dz)).material());
                }
                for (int ly = 4; ly <= 6; ly++) {
                    RaidBlockEdit chain = elevMap.get(new Pos(mid + dx, ly, mid + dz));
                    assertEquals(Material.IRON_CHAIN, chain.material());
                    assertEquals("minecraft:iron_chain[axis=y]", chain.blockDataSpec());
                }
                assertEquals(
                        Material.WAXED_COPPER_BULB,
                        elevMap.get(new Pos(mid + dx, 7, mid + dz)).material());
            }
        }
        assertEquals(Material.SEA_LANTERN, elevMap.get(new Pos(mid, 7, mid)).material());
        for (int ly = 2; ly <= 6; ly++) {
            assertEquals(Material.AIR, elevMap.get(new Pos(mid, ly, mid)).material());
        }

        // EXIT & SECONDARY_EXIT: beacon convergence canopy with SEA_LANTERN / EMERALD_BLOCK.
        for (String exitId : new String[] {"VAULT_FORGE_EXIT", "ARCHIVE_SECONDARY_EXIT"}) {
            boolean primary = "VAULT_FORGE_EXIT".equals(exitId);
            Material beacon = primary ? Material.SEA_LANTERN : Material.EMERALD_BLOCK;
            SynthesisResult exitRes = synth(exitId, 2, 1, 1, stride, 14, 14, ALL_DIRS, 14L);
            Map<Pos, RaidBlockEdit> exitMap = indexLocal(exitRes);
            assertEquals(Material.LODESTONE, exitMap.get(new Pos(mid, 1, mid)).material());
            assertEquals(beacon, exitMap.get(new Pos(mid, 7, mid)).material());
            assertEquals(beacon, exitMap.get(new Pos(mid - 1, 6, mid)).material());
            assertEquals(beacon, exitMap.get(new Pos(mid - 1, 0, mid - 1)).material());
            for (int ly = 4; ly <= 6; ly++) {
                assertEquals(
                        Material.IRON_CHAIN, exitMap.get(new Pos(mid - 1, ly, mid - 1)).material());
            }
            assertTrue(
                    exitMap.get(new Pos(mid - 1, 4, mid)).material().name().endsWith("_STAIRS"),
                    exitId + " must have inverted stair convergence arch at ly=4");
            for (int ly = 2; ly <= 6; ly++) {
                assertEquals(Material.AIR, exitMap.get(new Pos(mid, ly, mid)).material());
            }
        }
    }

    @Test
    void threeThemedBossArenasDifferArchitecturallyWhileProtectingCenterAndPillars() {
        int stride = 25;
        int mid = stride / 2; // 12
        int rx0 = (stride - 20) / 2; // 2
        int rx1 = rx0 + 19; // 21
        int rz0 = rx0;
        int rz1 = rx1;

        SynthesisResult facArena =
                synth("FACILITY_BOSS_ARENA", 0, 1, 1, stride, 20, 20, ALL_DIRS, 42L);
        SynthesisResult arcArena =
                synth("ARCHIVE_BOSS_ARENA", 1, 1, 1, stride, 20, 20, ALL_DIRS, 42L);
        SynthesisResult forgeArena =
                synth("VAULT_FORGE_BOSS_ARENA", 2, 1, 1, stride, 20, 20, ALL_DIRS, 42L);

        // Verify distinct themed floors and galleries across all 3 arenas.
        assertTrue(containsAnyAtY(facArena, 0, Set.of(Material.WAXED_CUT_COPPER)));
        assertTrue(containsAnyAtY(facArena, 0, Set.of(Material.IRON_BLOCK)));
        assertTrue(containsAnyAtY(facArena, 0, Set.of(Material.SEA_LANTERN)));
        assertTrue(containsAnyAtY(facArena, 6, Set.of(Material.WAXED_COPPER_BULB)));

        assertTrue(containsAnyAtY(arcArena, 0, Set.of(Material.PURPLE_TERRACOTTA)));
        assertTrue(containsAnyAtY(arcArena, 0, Set.of(Material.CYAN_TERRACOTTA)));
        assertTrue(containsAnyAtY(arcArena, 0, Set.of(Material.CHISELED_QUARTZ_BLOCK)));
        assertTrue(containsAnyAtY(arcArena, 7, Set.of(Material.DARK_PRISMARINE)));

        assertTrue(containsAnyAtY(forgeArena, 0, Set.of(Material.GILDED_BLACKSTONE)));
        assertTrue(containsAnyAtY(forgeArena, 0, Set.of(Material.RED_TERRACOTTA)));
        assertTrue(containsAnyAtY(forgeArena, 0, Set.of(Material.ORANGE_TERRACOTTA)));
        assertTrue(containsAnyAtY(forgeArena, 0, Set.of(Material.SHROOMLIGHT)));

        // Verify strict safety & landmark geometry on all 3 20x20x9 arenas.
        List<String> bossIds =
                List.of("FACILITY_BOSS_ARENA", "ARCHIVE_BOSS_ARENA", "VAULT_FORGE_BOSS_ARENA");
        List<SynthesisResult> bossResults = List.of(facArena, arcArena, forgeArena);
        int[][] pillars = {
            {rx0 + 2, rz0 + 2}, {rx1 - 2, rz0 + 2}, {rx0 + 2, rz1 - 2}, {rx1 - 2, rz1 - 2}
        };
        for (int i = 0; i < bossIds.size(); i++) {
            String id = bossIds.get(i);
            RaidRoomTemplate template = RaidRoomCatalog.requireById(id);
            Map<Pos, RaidBlockEdit> map = indexLocal(bossResults.get(i));

            // Central 5x5 ly=1..7 strictly AIR + center shaft ly=2..9 strictly AIR.
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int ly = 1; ly <= 7; ly++) {
                        assertEquals(
                                Material.AIR,
                                map.get(new Pos(mid + dx, ly, mid + dz)).material(),
                                id + " central 5x5 blocked at dx=" + dx + ",dz=" + dz + ",ly=" + ly);
                    }
                }
            }
            for (int ly = 2; ly <= 9; ly++) {
                assertEquals(Material.AIR, map.get(new Pos(mid, ly, mid)).material(), id);
            }

            // Ceiling center lamp & 4-corner pillar lamps (ly=2, ly=6) strictly preserved.
            Material expectedLamp = template.style().ceilingFallbackLamp();
            assertEquals(expectedLamp, map.get(new Pos(mid, 10, mid)).material(), id);
            for (int[] p : pillars) {
                assertEquals(expectedLamp, map.get(new Pos(p[0], 2, p[1])).material(), id);
                assertEquals(expectedLamp, map.get(new Pos(p[0], 6, p[1])).material(), id);
                // Giant capital inverted stairs at ly=7 around each pillar (all 4 cardinal sides).
                assertTrue(
                        map.get(new Pos(p[0] + 1, 7, p[1])).material().name().endsWith("_STAIRS"),
                        id + " pillar capital stair missing at ly=7 (+x)");
                assertTrue(
                        map.get(new Pos(p[0] - 1, 7, p[1])).material().name().endsWith("_STAIRS"),
                        id + " pillar capital stair missing at ly=7 (-x)");
                assertTrue(
                        map.get(new Pos(p[0], 7, p[1] + 1)).material().name().endsWith("_STAIRS"),
                        id + " pillar capital stair missing at ly=7 (+z)");
                assertTrue(
                        map.get(new Pos(p[0], 7, p[1] - 1)).material().name().endsWith("_STAIRS"),
                        id + " pillar capital stair missing at ly=7 (-z)");
                // Upper capital crown at ly=8 (all 4 cardinal solid blocks + 4 diagonal stairs).
                for (int[] card : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    Material capMat = map.get(new Pos(p[0] + card[0], 8, p[1] + card[1])).material();
                    assertNotEquals(Material.AIR, capMat, id + " upper capital missing at ly=8");
                    assertNotEquals(Material.IRON_CHAIN, capMat, id + " upper capital corrupted by chain");
                    assertNotEquals(Material.LANTERN, capMat, id + " upper capital corrupted by lantern");
                    assertNotEquals(Material.SOUL_LANTERN, capMat, id + " upper capital corrupted by soul lantern");
                }
                for (int dx : new int[] {-1, 1}) {
                    for (int dz : new int[] {-1, 1}) {
                        assertTrue(
                                map.get(new Pos(p[0] + dx, 8, p[1] + dz))
                                        .material()
                                        .name()
                                        .endsWith("_STAIRS"),
                                id + " diagonal upper capital stair missing at ly=8");
                    }
                }
                // Flying buttresses at ly=9 and lower brackets at ly=8 (all 4 pillars symmetric).
                int wallX = p[0] < mid ? rx0 + 1 : rx1 - 1;
                int wallZ = p[1] < mid ? rz0 + 1 : rz1 - 1;
                int inwardX = p[0] < mid ? 1 : -1;
                int inwardZ = p[1] < mid ? 1 : -1;
                for (Pos buttress :
                        new Pos[] {
                            new Pos(wallX, 9, p[1]),
                            new Pos(p[0], 9, wallZ),
                            new Pos(p[0] + inwardX, 9, p[1]),
                            new Pos(p[0], 9, p[1] + inwardZ),
                            new Pos(p[0] + inwardX * 2, 9, p[1]),
                            new Pos(p[0], 9, p[1] + inwardZ * 2)
                        }) {
                    Material bMat = map.get(buttress).material();
                    assertNotEquals(Material.AIR, bMat, id + " buttress missing at " + buttress);
                    assertNotEquals(Material.IRON_CHAIN, bMat, id + " buttress corrupted by chain at " + buttress);
                }
                assertTrue(
                        map.get(new Pos(p[0] + inwardX * 2, 8, p[1]))
                                .material()
                                .name()
                                .endsWith("_STAIRS"),
                        id + " buttress bracket missing at ly=8 (x)");
                assertTrue(
                        map.get(new Pos(p[0], 8, p[1] + inwardZ * 2))
                                .material()
                                .name()
                                .endsWith("_STAIRS"),
                        id + " buttress bracket missing at ly=8 (z)");
            }

            // Central ceiling octagon at ly=9 (all 4 cardinal nodes & all 4 diagonal corners mid+/-2,mid+/-2)
            // and all 4 symmetric hanging lanterns at ly=8 (mid+/-2, 8, mid+/-2).
            assertNotEquals(Material.AIR, map.get(new Pos(mid - 3, 9, mid)).material(), id);
            assertNotEquals(Material.AIR, map.get(new Pos(mid + 3, 9, mid)).material(), id);
            assertNotEquals(Material.AIR, map.get(new Pos(mid, 9, mid - 3)).material(), id);
            assertNotEquals(Material.AIR, map.get(new Pos(mid, 9, mid + 3)).material(), id);
            Material expectedLantern =
                    template.theme() == RaidFloorTheme.ARCHIVE
                            ? Material.SOUL_LANTERN
                            : Material.LANTERN;
            Material expectedOctCorner = map.get(new Pos(mid - 2, 9, mid - 2)).material();
            assertNotEquals(Material.AIR, expectedOctCorner, id);
            assertNotEquals(Material.IRON_CHAIN, expectedOctCorner, id);
            for (int dx : new int[] {-2, 2}) {
                for (int dz : new int[] {-2, 2}) {
                    assertEquals(
                            expectedOctCorner,
                            map.get(new Pos(mid + dx, 9, mid + dz)).material(),
                            id + " octagon corner asymmetric at dx=" + dx + ",dz=" + dz);
                    assertEquals(
                            expectedLantern,
                            map.get(new Pos(mid + dx, 8, mid + dz)).material(),
                            id + " octagon hanging lantern missing at dx=" + dx + ",dz=" + dz);
                }
            }
            assertFalse(
                    containsAnyAtY(bossResults.get(i), 9, Set.of(Material.IRON_CHAIN)),
                    id + " BOSS_ARENA must not contain asymmetric applyLights IRON_CHAIN");
        }

        // Small-size BOSS_ARENA guard: W=8..12 must NEVER obstruct central 5x5 ly=1..7!
        for (String id : bossIds) {
            for (int size : new int[] {8, 9, 10, 12}) {
                SynthesisResult small = synth(id, 2, 0, 0, stride, size, size, ALL_DIRS, 99L);
                Map<Pos, RaidBlockEdit> map = indexLocal(small);
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        for (int ly = 1; ly <= 7; ly++) {
                            assertEquals(
                                    Material.AIR,
                                    map.get(new Pos(mid + dx, ly, mid + dz)).material(),
                                    id + " size=" + size + " obstructed central 5x5");
                        }
                    }
                }
            }
        }
    }

    @Test
    void allThirtyNineTemplatesEmitStrictlyValidPaper262BlockDataSpecsAndZeroForbiddenMaterials() {
        assertEquals(39, RaidRoomCatalog.CATALOG_SIZE);
        int[] sizes = {8, 10, 14, 20, 25};
        List<Set<RaidDirection>> masks =
                List.of(
                        Set.of(),
                        Set.of(RaidDirection.NORTH),
                        Set.of(RaidDirection.NORTH, RaidDirection.WEST),
                        ALL_DIRS);
        Set<Material> forbidden =
                EnumSet.of(
                        Material.WATER,
                        Material.SAND,
                        Material.RED_SAND,
                        Material.GRAVEL,
                        Material.ANVIL,
                        Material.CHIPPED_ANVIL,
                        Material.DAMAGED_ANVIL,
                        Material.TNT,
                        Material.RESPAWN_ANCHOR,
                        Material.CHISELED_BOOKSHELF,
                        Material.LECTERN,
                        Material.REDSTONE_WIRE);
        Set<String> seenSpecs = new HashSet<>();

        for (RaidRoomTemplate template : RaidRoomCatalog.allTemplates()) {
            int height = RaidRoomHeight.interiorHeight(template.moduleType());
            RaidCell cell = new RaidCell(1, 1, 2, template.theme(), template.id());
            for (int size : sizes) {
                int stride = 25;
                int mid = stride / 2;
                for (Set<RaidDirection> mask : masks) {
                    SynthesisResult result =
                            template.synthesize(
                                    cell, stride, size, size, 0, FLOOR_Y, 0, height, mask, 2026L);
                    assertEquals(
                            stride * stride * (height + 2),
                            result.edits().size(),
                            template.id() + " single-pass edit count");
                    Map<Pos, RaidBlockEdit> map = indexLocal(result);
                    for (int ly = 2; ly <= height; ly++) {
                        assertEquals(
                                Material.AIR,
                                map.get(new Pos(mid, ly, mid)).material(),
                                template.id() + " center shaft blocked at ly=" + ly);
                    }
                    for (RaidBlockEdit edit : result.edits()) {
                        Material mat = edit.material();
                        assertNotNull(mat, template.id() + " null material");
                        assertFalse(
                                mat.name().startsWith("LEGACY_"),
                                template.id() + " legacy material: " + mat);
                        assertFalse(
                                forbidden.contains(mat),
                                template.id() + " forbidden material: " + mat);
                        // Guard against unwaxed oxidizing copper variants added by architecture.
                        String matName = mat.name();
                        if ((matName.contains("COPPER_BULB")
                                        || matName.contains("COPPER_GRATE")
                                        || matName.contains("CUT_COPPER"))
                                && !matName.startsWith("WAXED_")) {
                            throw new AssertionError(
                                    template.id() + " emitted unwaxed copper: " + mat);
                        }
                        String spec = edit.blockDataSpec();
                        if (spec != null) {
                            assertFalse(
                                    spec.startsWith("minecraft:chain"),
                                    "Paper 26.2 forbids legacy minecraft:chain: " + spec);
                            validatePaper262BlockDataSpec(template.id(), mat, spec);
                            seenSpecs.add(spec);
                        }
                    }
                }
            }
        }
        assertTrue(
                seenSpecs.contains("minecraft:iron_chain[axis=y]"),
                "must emit Paper 26.2 minecraft:iron_chain[axis=y]");
        assertTrue(
                seenSpecs.contains("minecraft:waxed_copper_bulb[lit=true]"),
                "must emit Paper 26.2 minecraft:waxed_copper_bulb[lit=true]");
        assertTrue(
                seenSpecs.contains("minecraft:lantern[hanging=true]"),
                "must emit hanging lantern spec");
        assertTrue(
                seenSpecs.contains("minecraft:soul_lantern[hanging=true]"),
                "must emit hanging soul_lantern spec");
    }

    private static void assertSealedHazardIntact(Map<Pos, RaidBlockEdit> map, Material hazard) {
        int found = 0;
        for (Map.Entry<Pos, RaidBlockEdit> entry : map.entrySet()) {
            if (entry.getValue().material() == hazard) {
                found++;
                Pos p = entry.getKey();
                assertEquals(1, p.y());
                assertEquals(Material.OBSIDIAN, map.get(new Pos(p.x(), 0, p.z())).material());
                assertEquals(Material.GLASS, map.get(new Pos(p.x(), 2, p.z())).material());
                assertEquals(Material.GLASS, map.get(new Pos(p.x() - 1, 1, p.z())).material());
                assertEquals(Material.GLASS, map.get(new Pos(p.x() + 1, 1, p.z())).material());
                assertEquals(Material.GLASS, map.get(new Pos(p.x(), 1, p.z() - 1)).material());
                assertEquals(Material.GLASS, map.get(new Pos(p.x(), 1, p.z() + 1)).material());
            }
        }
        assertEquals(1, found, "expected exactly 1 sealed " + hazard + " core");
    }

    private static boolean containsAnyAtY(SynthesisResult result, int ly, Set<Material> targets) {
        int targetY = FLOOR_Y + ly;
        for (RaidBlockEdit edit : result.edits()) {
            if (edit.y() == targetY && targets.contains(edit.material())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsSpecAtY(SynthesisResult result, int ly, String expectedSpec) {
        int targetY = FLOOR_Y + ly;
        for (RaidBlockEdit edit : result.edits()) {
            if (edit.y() == targetY && expectedSpec.equals(edit.blockDataSpec())) {
                return true;
            }
        }
        return false;
    }

    private static void validatePaper262BlockDataSpec(
            String templateId, Material material, String spec) {
        String prefix = "minecraft:" + material.name().toLowerCase(Locale.ROOT);
        if (spec.equals(prefix)) {
            return;
        }
        assertTrue(
                spec.startsWith(prefix + "[") && spec.endsWith("]"),
                templateId + " spec prefix mismatch: " + material + " vs " + spec);
        String body = spec.substring(prefix.length() + 1, spec.length() - 1);
        assertFalse(body.isEmpty(), templateId + " empty spec props: " + spec);
        for (String pair : body.split(",")) {
            int eq = pair.indexOf('=');
            assertTrue(eq > 0 && eq < pair.length() - 1, templateId + " malformed prop: " + spec);
            String key = pair.substring(0, eq);
            String value = pair.substring(eq + 1);
            String matName = material.name();
            if (material == Material.IRON_CHAIN) {
                assertEquals("axis", key, spec);
                assertTrue(VALID_AXIS.contains(value), spec);
            } else if (material == Material.WAXED_COPPER_BULB
                    || material == Material.REDSTONE_LAMP) {
                assertEquals("lit", key, spec);
                assertTrue(VALID_BOOL.contains(value), spec);
            } else if (material == Material.LANTERN || material == Material.SOUL_LANTERN) {
                assertEquals("hanging", key, spec);
                assertTrue(VALID_BOOL.contains(value), spec);
            } else if (matName.endsWith("_STAIRS")) {
                if ("facing".equals(key)) {
                    assertTrue(CARDINAL_FACINGS.contains(value), spec);
                } else if ("half".equals(key)) {
                    assertTrue(VALID_HALF.contains(value), spec);
                } else {
                    throw new AssertionError("Unexpected stair prop in " + spec);
                }
            } else if (matName.endsWith("_SLAB")) {
                assertEquals("type", key, spec);
                assertTrue(VALID_SLAB_TYPE.contains(value), spec);
            } else if (material == Material.BARREL) {
                if ("facing".equals(key)) {
                    assertTrue(BARREL_FACINGS.contains(value), spec);
                } else if ("open".equals(key)) {
                    assertTrue(VALID_BOOL.contains(value), spec);
                } else {
                    throw new AssertionError("Unexpected barrel prop in " + spec);
                }
            } else if (material == Material.BLAST_FURNACE || material == Material.SMOKER) {
                if ("facing".equals(key)) {
                    assertTrue(CARDINAL_FACINGS.contains(value), spec);
                } else if ("lit".equals(key)) {
                    assertTrue(VALID_BOOL.contains(value), spec);
                } else {
                    throw new AssertionError("Unexpected furnace prop in " + spec);
                }
            } else if (material == Material.POLISHED_BLACKSTONE_BUTTON) {
                if ("face".equals(key)) {
                    assertTrue(VALID_BUTTON_FACE.contains(value), spec);
                } else if ("facing".equals(key)) {
                    assertTrue(CARDINAL_FACINGS.contains(value), spec);
                } else {
                    throw new AssertionError("Unexpected button prop in " + spec);
                }
            } else {
                throw new AssertionError("Unvalidated BlockData spec material: " + spec);
            }
        }
        assertNotNull(material);
    }
}
