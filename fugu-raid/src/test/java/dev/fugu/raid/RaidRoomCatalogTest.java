package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidRoomTemplate.SeDisplay;
import dev.fugu.raid.RaidRoomTemplate.SynthesisResult;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Pure-Java contract tests for {@link RaidRoomCatalog} and {@link RaidRoomTemplate}, including the
 * Patrol P1-04 exhaustive 274,752-room geometry verification (53 templates x W=8..25 x D=8..25 x
 * all 16 doorway connection bitmasks).
 */
final class RaidRoomCatalogTest {
    private static final int FLOOR_Y = 63;
    private static final int MAX_Y_SPAN = RaidRoomHeight.MAX_INTERIOR_HEIGHT + 2;
    private static final int EXHAUSTIVE_ROOM_COUNT =
            RaidRoomCatalog.CATALOG_SIZE
                    * (RaidRoomSize.MAX_SIZE - RaidRoomSize.MIN_SIZE + 1)
                    * (RaidRoomSize.MAX_SIZE - RaidRoomSize.MIN_SIZE + 1)
                    * 16;

    private static final Set<Material> FORBIDDEN_MATERIALS =
            EnumSet.of(
                    Material.SAND,
                    Material.RED_SAND,
                    Material.GRAVEL,
                    Material.ANVIL,
                    Material.CHIPPED_ANVIL,
                    Material.DAMAGED_ANVIL,
                    Material.TNT,
                    Material.RESPAWN_ANCHOR,
                    Material.WATER,
                    Material.CHISELED_BOOKSHELF,
                    Material.LECTERN,
                    Material.REDSTONE_WIRE);

    private static final List<Set<RaidDirection>> ALL_CONNECTION_MASKS = buildAllConnectionMasks();

    private static List<Set<RaidDirection>> buildAllConnectionMasks() {
        List<Set<RaidDirection>> masks = new ArrayList<>(16);
        for (int bitmask = 0; bitmask < 16; bitmask++) {
            EnumSet<RaidDirection> dirs = EnumSet.noneOf(RaidDirection.class);
            if ((bitmask & 1) != 0) {
                dirs.add(RaidDirection.NORTH);
            }
            if ((bitmask & 2) != 0) {
                dirs.add(RaidDirection.SOUTH);
            }
            if ((bitmask & 4) != 0) {
                dirs.add(RaidDirection.WEST);
            }
            if ((bitmask & 8) != 0) {
                dirs.add(RaidDirection.EAST);
            }
            masks.add(Set.copyOf(dirs));
        }
        return List.copyOf(masks);
    }

    @Test
    void catalogRegistersAllFiftyThreeUniqueThemedTemplates() {
        List<RaidRoomTemplate> all = RaidRoomCatalog.allTemplates();
        assertEquals(53, RaidRoomCatalog.CATALOG_SIZE);
        assertEquals(53, all.size(), "catalog must contain exactly 53 templates");
        assertThrows(UnsupportedOperationException.class, () -> all.add(all.get(0)));

        Set<String> ids = new HashSet<>();
        Map<RaidFloorTheme, Integer> byTheme = new EnumMap<>(RaidFloorTheme.class);
        for (RaidRoomTemplate template : all) {
            assertTrue(ids.add(template.id()), "duplicate template ID: " + template.id());
            assertSame(template, RaidRoomCatalog.byId(template.id()));
            assertSame(template, RaidRoomCatalog.requireById(template.id()));
            byTheme.merge(template.theme(), 1, Integer::sum);

            if (template.isSafeZone()) {
                assertEquals(
                        0,
                        template.mobSlots(),
                        "safe zone must have 0 mob slots: " + template.id());
                assertTrue(
                        template.mobArchetypes().isEmpty(),
                        "safe zone must have empty mob list: " + template.id());
                assertFalse(template.elite(), "safe zone must not be elite: " + template.id());
                assertEquals(RaidLootTier.NONE, template.lootTier(), template.id());
                assertEquals(0, template.chestCount(), template.id());
            }
        }
        assertEquals(53, ids.size(), "all 53 template IDs must be unique");
        assertNull(RaidRoomCatalog.byId(null));
        assertNull(RaidRoomCatalog.byId("UNKNOWN_TEMPLATE"));
        assertThrows(
                IllegalArgumentException.class, () -> RaidRoomCatalog.requireById("NO_SUCH_ID"));
        assertThrows(IllegalArgumentException.class, () -> RaidRoomCatalog.requireById(null));

        assertEquals(13, byTheme.get(RaidFloorTheme.FACILITY));
        assertEquals(13, byTheme.get(RaidFloorTheme.ARCHIVE));
        assertEquals(14, byTheme.get(RaidFloorTheme.VAULT_FORGE));
        assertEquals(13, byTheme.get(RaidFloorTheme.ABYSS_SANCTUM));
        assertEquals(13, RaidRoomCatalog.templatesForTheme(RaidFloorTheme.FACILITY).size());
        assertEquals(13, RaidRoomCatalog.templatesForTheme(RaidFloorTheme.ARCHIVE).size());
        assertEquals(14, RaidRoomCatalog.templatesForTheme(RaidFloorTheme.VAULT_FORGE).size());
        assertEquals(13, RaidRoomCatalog.templatesForTheme(RaidFloorTheme.ABYSS_SANCTUM).size());
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            assertEquals(
                    1,
                    RaidRoomCatalog.templatesFor(theme, RaidModuleType.BOSS_ARENA).size(),
                    theme + " BOSS_ARENA count");
        }

        List<RaidRoomTemplate> facilityLoot =
                RaidRoomCatalog.templatesFor(RaidFloorTheme.FACILITY, RaidModuleType.LOOT);
        List<RaidRoomTemplate> archiveLoot =
                RaidRoomCatalog.templatesFor(RaidFloorTheme.ARCHIVE, RaidModuleType.LOOT);
        List<RaidRoomTemplate> vaultLoot =
                RaidRoomCatalog.templatesFor(RaidFloorTheme.VAULT_FORGE, RaidModuleType.LOOT);
        assertEquals(3, facilityLoot.size(), "FACILITY LOOT count");
        assertEquals(4, archiveLoot.size(), "ARCHIVE LOOT count");
        assertEquals(4, vaultLoot.size(), "VAULT_FORGE LOOT count");

        for (RaidRoomTemplate t : facilityLoot) {
            assertEquals(RaidLootTier.TIER_1_FACILITY, t.lootTier(), t.id());
            assertFalse(t.elite(), t.id());
            assertTrue(t.chestCount() >= 1 && t.chestCount() <= 3, t.id());
        }
        for (RaidRoomTemplate t : archiveLoot) {
            assertEquals(RaidLootTier.TIER_2_ARCHIVE, t.lootTier(), t.id());
            assertFalse(t.elite(), t.id());
            assertTrue(t.chestCount() >= 1 && t.chestCount() <= 3, t.id());
        }

        int tier3Count = 0;
        int tier4EliteCount = 0;
        for (RaidRoomTemplate t : vaultLoot) {
            assertTrue(t.chestCount() >= 1 && t.chestCount() <= 3, t.id());
            if (t.lootTier() == RaidLootTier.TIER_3_VAULT) {
                tier3Count++;
                assertFalse(t.elite(), t.id());
            } else if (t.lootTier() == RaidLootTier.TIER_4_ELITE_VAULT) {
                tier4EliteCount++;
                assertTrue(t.elite(), t.id());
                assertTrue(t.hasEliteGuard(), t.id());
                assertTrue(t.mobSlots() >= 1, t.id());
                assertTrue(
                        t.mobArchetypes().get(0).elite(),
                        "elite guard must occupy slot 0: " + t.id());
                for (int i = 1; i < t.mobArchetypes().size(); i++) {
                    assertFalse(
                            t.mobArchetypes().get(i).elite(),
                            "only slot 0 may be elite: " + t.id());
                }
            } else {
                throw new AssertionError("Unexpected VAULT_FORGE loot tier: " + t.lootTier());
            }
        }
        assertEquals(2, tier3Count, "VAULT_FORGE must register 2 TIER_3_VAULT rooms");
        assertEquals(2, tier4EliteCount, "VAULT_FORGE must register 2 TIER_4_ELITE_VAULT rooms");
    }

    @Test
    void tierAwareSelectionExcludesTier4EliteVaultForT1T2AndKeepsT3T4LegacyPools() {
        // Candidate pools: T1/T2 drop exactly the TIER_4_ELITE_VAULT templates; T3/T4/null keep all.
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            for (RaidModuleType type : RaidModuleType.values()) {
                List<RaidRoomTemplate> legacy = RaidRoomCatalog.templatesFor(theme, type);
                for (RaidTier tier :
                        new RaidTier[] {RaidTier.TIER_3, RaidTier.TIER_4, null}) {
                    assertEquals(
                            legacy,
                            RaidRoomCatalog.templatesFor(theme, type, tier),
                            "T3/T4/null pool must equal legacy pool for " + theme + "/" + type);
                }
                for (RaidTier tier : new RaidTier[] {RaidTier.TIER_1, RaidTier.TIER_2}) {
                    List<RaidRoomTemplate> eligible =
                            RaidRoomCatalog.templatesFor(theme, type, tier);
                    for (RaidRoomTemplate template : eligible) {
                        assertTrue(
                                RaidRoomCatalog.isEligibleForTier(template, tier),
                                tier + " pool contains ineligible template " + template.id());
                        assertTrue(legacy.contains(template));
                    }
                    long excluded =
                            legacy.stream()
                                    .filter(
                                            t ->
                                                    t.lootTier()
                                                            == RaidLootTier.TIER_4_ELITE_VAULT)
                                    .count();
                    assertEquals(
                            legacy.size() - excluded,
                            eligible.size(),
                            tier + " must exclude only TIER_4_ELITE_VAULT for "
                                    + theme
                                    + "/"
                                    + type);
                }
            }
        }

        // Direct selection: many room seeds, T1/T2 never land on an elite template and never
        // spawn an elite archetype, while T3/T4 selection is byte-identical to legacy.
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            for (RaidModuleType type : RaidModuleType.values()) {
                if (RaidRoomCatalog.templatesFor(theme, type).isEmpty()) {
                    continue;
                }
                for (int i = 0; i < 256; i++) {
                    long roomSeed = RaidRoomCatalog.roomSeed(777L + i, theme.ordinal(), i % 5, i / 5);
                    for (RaidTier tier : new RaidTier[] {RaidTier.TIER_1, RaidTier.TIER_2}) {
                        RaidRoomTemplate picked =
                                RaidRoomCatalog.selectTemplate(theme, type, roomSeed, tier);
                        assertTrue(
                                picked.lootTier() != RaidLootTier.TIER_4_ELITE_VAULT,
                                tier
                                        + " selected T4 elite template "
                                        + picked.id()
                                        + " for "
                                        + theme
                                        + "/"
                                        + type);
                        assertTrue(
                                RaidRoomCatalog.isEligibleForTier(picked, tier),
                                tier + " selected ineligible template " + picked.id());
                    }
                    RaidRoomTemplate legacy = RaidRoomCatalog.selectTemplate(theme, type, roomSeed);
                    assertSame(
                            legacy,
                            RaidRoomCatalog.selectTemplate(theme, type, roomSeed, RaidTier.TIER_3),
                            "T3 selection must match legacy");
                    assertSame(
                            legacy,
                            RaidRoomCatalog.selectTemplate(theme, type, roomSeed, RaidTier.TIER_4),
                            "T4 selection must match legacy");
                    assertSame(
                            legacy,
                            RaidRoomCatalog.selectTemplate(theme, type, roomSeed, null),
                            "null tier selection must match legacy");
                }
            }
        }

        // VAULT_FORGE LOOT is the concrete leak site: 2 of 4 templates are T4 elite.
        List<RaidRoomTemplate> vaultLootT1 =
                RaidRoomCatalog.templatesFor(
                        RaidFloorTheme.VAULT_FORGE, RaidModuleType.LOOT, RaidTier.TIER_1);
        assertEquals(2, vaultLootT1.size(), "T1 VAULT_FORGE LOOT pool keeps only the 2 T3 vault rooms");
        for (RaidRoomTemplate t : vaultLootT1) {
            assertEquals(RaidLootTier.TIER_3_VAULT, t.lootTier(), t.id());
        }
        assertEquals(
                4,
                RaidRoomCatalog.templatesFor(
                                RaidFloorTheme.VAULT_FORGE, RaidModuleType.LOOT, RaidTier.TIER_4)
                        .size(),
                "T4 VAULT_FORGE LOOT pool unchanged");
    }

    @Test
    void exhaustiveGeometryAcrossAllTemplateSizeAndConnectionCombinations() throws Exception {
        assertEquals(274_752, EXHAUSTIVE_ROOM_COUNT);
        List<RaidRoomTemplate> templates = RaidRoomCatalog.allTemplates();
        int workers = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<Integer>> futures = new ArrayList<>(templates.size());
            for (int tIdx = 0; tIdx < templates.size(); tIdx++) {
                final RaidRoomTemplate template = templates.get(tIdx);
                final long seedBase = 700_000L + tIdx * 31L;
                futures.add(
                        pool.submit(
                                () -> {
                                    Material[] grid =
                                            new Material[
                                                    MAX_Y_SPAN
                                                            * RaidRoomSize.MAX_SIZE
                                                            * RaidRoomSize.MAX_SIZE];
                                    int[] stamp = new int[grid.length];
                                    int gen = 0;
                                    int verified = 0;
                                    RaidCell cell =
                                            new RaidCell(
                                                    0, 0, 0, template.theme(), template.id());
                                    for (int w = RaidRoomSize.MIN_SIZE;
                                            w <= RaidRoomSize.MAX_SIZE;
                                            w++) {
                                        for (int d = RaidRoomSize.MIN_SIZE;
                                                d <= RaidRoomSize.MAX_SIZE;
                                                d++) {
                                            int stride = Math.max(w, d);
                                            for (int mask = 0; mask < 16; mask++) {
                                                gen++;
                                                verifyRoomGeometry(
                                                        template,
                                                        cell,
                                                        stride,
                                                        w,
                                                        d,
                                                        ALL_CONNECTION_MASKS.get(mask),
                                                        seedBase + mask,
                                                        grid,
                                                        stamp,
                                                        gen);
                                                verified++;
                                            }
                                        }
                                    }
                                    return verified;
                                }));
            }
            int totalVerified = 0;
            for (Future<Integer> future : futures) {
                totalVerified += unwrap(future);
            }
            assertEquals(
                    EXHAUSTIVE_ROOM_COUNT,
                    totalVerified,
                    "must verify all 53 x 18 x 18 x 16 = 274,752 rooms");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void defaultMaxStride25LongStubsPassAllGeometryInvariants() throws Exception {
        int[] boundarySizes = {8, 9, 10, 11, 12, 15, 16, 25};
        List<RaidRoomTemplate> templates = RaidRoomCatalog.allTemplates();
        int workers = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<Integer>> futures = new ArrayList<>(templates.size());
            for (int tIdx = 0; tIdx < templates.size(); tIdx++) {
                final RaidRoomTemplate template = templates.get(tIdx);
                final long seedBase = 900_000L + tIdx * 17L;
                futures.add(
                        pool.submit(
                                () -> {
                                    Material[] grid =
                                            new Material[
                                                    MAX_Y_SPAN
                                                            * RaidRoomSize.MAX_SIZE
                                                            * RaidRoomSize.MAX_SIZE];
                                    int[] stamp = new int[grid.length];
                                    int gen = 0;
                                    int verified = 0;
                                    RaidCell cell =
                                            new RaidCell(
                                                    1, 2, 1, template.theme(), template.id());
                                    for (int w : boundarySizes) {
                                        for (int d : boundarySizes) {
                                            for (int mask = 0; mask < 16; mask++) {
                                                gen++;
                                                verifyRoomGeometry(
                                                        template,
                                                        cell,
                                                        RaidRoomSize.MAX_SIZE,
                                                        w,
                                                        d,
                                                        ALL_CONNECTION_MASKS.get(mask),
                                                        seedBase + mask,
                                                        grid,
                                                        stamp,
                                                        gen);
                                                verified++;
                                            }
                                        }
                                    }
                                    return verified;
                                }));
            }
            int total = 0;
            for (Future<Integer> future : futures) {
                total += unwrap(future);
            }
            assertEquals(RaidRoomCatalog.CATALOG_SIZE * boundarySizes.length * boundarySizes.length * 16, total);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void selectionIsDeterministicStatelessAndReachesEveryPoolMember() throws Exception {
        for (RaidFloorTheme theme : RaidFloorTheme.values()) {
            for (RaidModuleType type : RaidModuleType.values()) {
                List<RaidRoomTemplate> pool = RaidRoomCatalog.templatesFor(theme, type);
                if (pool.isEmpty()) {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> RaidRoomCatalog.selectTemplate(theme, type, 42L));
                    continue;
                }
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < 512; i++) {
                    long roomSeed = RaidRoomCatalog.roomSeed(12345L + i, theme.ordinal(), i % 7, i / 7);
                    RaidRoomTemplate first = RaidRoomCatalog.selectTemplate(theme, type, roomSeed);
                    RaidRoomTemplate second = RaidRoomCatalog.selectTemplate(theme, type, roomSeed);
                    assertSame(
                            first,
                            second,
                            "same roomSeed must select identical template for " + theme + "/" + type);
                    assertEquals(theme, first.theme());
                    assertEquals(type, first.moduleType());
                    seen.add(first.id());
                }
                assertEquals(
                        pool.size(),
                        seen.size(),
                        "every template in " + theme + "/" + type + " must be reachable");
            }
        }

        // Verify statelessness across reverse order and concurrent worker threads.
        long[] seeds = new long[128];
        RaidRoomTemplate[] expected = new RaidRoomTemplate[seeds.length];
        for (int i = 0; i < seeds.length; i++) {
            seeds[i] = RaidRoomCatalog.roomSeed(999L, 2, i % 8, i / 8);
            expected[i] =
                    RaidRoomCatalog.selectTemplate(
                            RaidFloorTheme.VAULT_FORGE, RaidModuleType.LOOT, seeds[i]);
        }
        for (int i = seeds.length - 1; i >= 0; i--) {
            assertSame(
                    expected[i],
                    RaidRoomCatalog.selectTemplate(
                            RaidFloorTheme.VAULT_FORGE, RaidModuleType.LOOT, seeds[i]),
                    "reverse call order must not alter selection");
        }
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                tasks.add(
                        executor.submit(
                                () -> {
                                    for (int i = 0; i < seeds.length; i++) {
                                        assertSame(
                                                expected[i],
                                                RaidRoomCatalog.selectTemplate(
                                                        RaidFloorTheme.VAULT_FORGE,
                                                        RaidModuleType.LOOT,
                                                        seeds[i]));
                                    }
                                    return null;
                                }));
            }
            for (Future<Void> task : tasks) {
                unwrap(task);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static void verifyRoomGeometry(
            RaidRoomTemplate template,
            RaidCell cell,
            int stride,
            int roomWidth,
            int roomDepth,
            Set<RaidDirection> connections,
            long layoutSeed,
            Material[] grid,
            int[] stamp,
            int stampGen) {
        int originX = 0;
        int originZ = 0;
        int interiorHeight = RaidRoomHeight.interiorHeight(template.moduleType());
        int ySpan = interiorHeight + 2;
        SynthesisResult result =
                template.synthesize(
                        cell,
                        stride,
                        roomWidth,
                        roomDepth,
                        originX,
                        FLOOR_Y,
                        originZ,
                        interiorHeight,
                        connections,
                        layoutSeed);

        int maxEdits = stride * stride * ySpan;
        List<RaidBlockEdit> edits = result.edits();
        assertTrue(
                edits.size() <= maxEdits,
                () -> template.id() + " edit count exceeds S*S*6: " + edits.size() + " > " + maxEdits);
        assertEquals(
                maxEdits,
                edits.size(),
                () -> template.id() + " must emit exactly one edit per voxel");

        int lavaCount = 0;
        int magmaCount = 0;
        for (int i = 0; i < edits.size(); i++) {
            RaidBlockEdit edit = edits.get(i);
            int lx = edit.x() - originX;
            int ly = edit.y() - FLOOR_Y;
            int lz = edit.z() - originZ;
            assertTrue(
                    lx >= 0 && lx < stride && ly >= 0 && ly < ySpan && lz >= 0 && lz < stride,
                    () -> template.id() + " edit out of slot bounds: " + edit);
            int idx = index(stride, lx, ly, lz);
            assertFalse(
                    stamp[idx] == stampGen,
                    () -> template.id() + " duplicate edit coordinate: " + edit);
            stamp[idx] = stampGen;
            Material mat = edit.material();
            grid[idx] = mat;

            assertFalse(
                    FORBIDDEN_MATERIALS.contains(mat),
                    () -> template.id() + " emitted forbidden material " + mat + " at " + edit);
            if (edit.blockDataSpec() != null) {
                assertBlockDataSpecMatches(template.id(), mat, edit.blockDataSpec(), lx, ly, lz);
            }
            if (mat == Material.LAVA) {
                lavaCount++;
            } else if (mat == Material.MAGMA_BLOCK) {
                magmaCount++;
            }
        }

        int rx0 = (stride - roomWidth) / 2;
        int rx1 = rx0 + roomWidth - 1;
        int rz0 = (stride - roomDepth) / 2;
        int rz1 = rz0 + roomDepth - 1;
        int mid = stride / 2;
        int doorTop = Math.min(3, interiorHeight);
        RaidModuleType type = template.moduleType();

        // 1. P0 passability + center anchors (EXIT/SECONDARY_EXIT LODESTONE, ELEVATOR COPPER+BUTTON).
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (Math.abs(lx - mid) > 1 && Math.abs(lz - mid) > 1) {
                    continue;
                }
                int fx = lx;
                int fz = lz;
                assertSolidSafe(template.id(), "P0 floor", grid, stride, fx, 0, fz);
                Material at1 = grid[index(stride, fx, 1, fz)];
                if (fx == mid
                        && fz == mid
                        && (type == RaidModuleType.EXIT || type == RaidModuleType.SECONDARY_EXIT)) {
                    assertEquals(
                            Material.LODESTONE,
                            at1,
                            () -> template.id() + " exit center must be LODESTONE");
                } else if (fx == mid && fz == mid && type == RaidModuleType.ELEVATOR) {
                    assertEquals(
                            Material.COPPER_BLOCK,
                            grid[index(stride, fx, 0, fz)],
                            () -> template.id() + " elevator floor must be COPPER_BLOCK");
                    assertEquals(
                            Material.POLISHED_BLACKSTONE_BUTTON,
                            at1,
                            () -> template.id() + " elevator center must be POLISHED_BLACKSTONE_BUTTON");
                } else {
                    assertEquals(
                            Material.AIR,
                            at1,
                            () -> template.id() + " P0 ly=1 obstructed at " + fx + "," + fz);
                }
                assertEquals(
                        Material.AIR,
                        grid[index(stride, fx, 2, fz)],
                        () -> template.id() + " P0 ly=2 obstructed at " + fx + "," + fz);
                assertEquals(
                        Material.AIR,
                        grid[index(stride, fx, 3, fz)],
                        () -> template.id() + " P0 ly=3 obstructed at " + fx + "," + fz);
            }
        }

        // 2. Connected 3x3 doorways/stubs vs solid non-connected perimeter walls.
        for (RaidDirection dir : RaidDirection.values()) {
            if (connections.contains(dir)) {
                boolean zAxis = dir == RaidDirection.NORTH || dir == RaidDirection.SOUTH;
                int start =
                        switch (dir) {
                            case NORTH, WEST -> 0;
                            case SOUTH -> rz1;
                            case EAST -> rx1;
                        };
                int end =
                        switch (dir) {
                            case NORTH -> rz0;
                            case WEST -> rx0;
                            case SOUTH, EAST -> stride - 1;
                        };
                int roomBoundary =
                        switch (dir) {
                            case NORTH -> rz0;
                            case SOUTH -> rz1;
                            case WEST -> rx0;
                            case EAST -> rx1;
                        };
                int stubCeilingY = Math.min(interiorHeight + 1, RaidRoomHeight.STUB_CEILING_LY);
                for (int along = start; along <= end; along++) {
                    boolean isRoomWall = along == roomBoundary;
                    for (int offset = -2; offset <= 2; offset++) {
                        int lx = zAxis ? mid + offset : along;
                        int lz = zAxis ? along : mid + offset;
                        assertSolidSafe(template.id(), "stub floor", grid, stride, lx, 0, lz);
                        boolean sideWall = offset == -2 || offset == 2;
                        if (isRoomWall) {
                            assertSolidSafe(
                                    template.id(),
                                    "room wall ceiling",
                                    grid,
                                    stride,
                                    lx,
                                    interiorHeight + 1,
                                    lz);
                            for (int ly = 1; ly <= interiorHeight; ly++) {
                                int fy = ly;
                                if (!sideWall && fy <= doorTop) {
                                    assertEquals(
                                            Material.AIR,
                                            grid[index(stride, lx, fy, lz)],
                                            () ->
                                                    template.id()
                                                            + " doorway/stub blocked "
                                                            + dir
                                                            + " at "
                                                            + lx
                                                            + ","
                                                            + fy
                                                            + ","
                                                            + lz);
                                } else {
                                    assertSolidSafe(
                                            template.id(), "room wall above stub", grid, stride, lx, fy, lz);
                                }
                            }
                        } else {
                            for (int ly = 1; ly < stubCeilingY; ly++) {
                                int fy = ly;
                                if (!sideWall && fy <= doorTop) {
                                    assertEquals(
                                            Material.AIR,
                                            grid[index(stride, lx, fy, lz)],
                                            () ->
                                                    template.id()
                                                            + " doorway/stub blocked "
                                                            + dir
                                                            + " at "
                                                            + lx
                                                            + ","
                                                            + fy
                                                            + ","
                                                            + lz);
                                } else {
                                    assertSolidSafe(
                                            template.id(), "stub side wall", grid, stride, lx, fy, lz);
                                }
                            }
                            assertSolidSafe(
                                    template.id(), "stub ceiling", grid, stride, lx, stubCeilingY, lz);
                        }
                    }
                }
            } else {
                for (int ly = 1; ly <= interiorHeight; ly++) {
                    if (dir == RaidDirection.NORTH || dir == RaidDirection.SOUTH) {
                        int lz = dir == RaidDirection.NORTH ? rz0 : rz1;
                        for (int lx = rx0; lx <= rx1; lx++) {
                            assertSolidSafe(template.id(), "closed wall", grid, stride, lx, ly, lz);
                        }
                    } else {
                        int lx = dir == RaidDirection.WEST ? rx0 : rx1;
                        for (int lz = rz0; lz <= rz1; lz++) {
                            assertSolidSafe(template.id(), "closed wall", grid, stride, lx, ly, lz);
                        }
                    }
                }
            }
        }

        // 3. Chests: AIR headroom + straight corridor connectivity to P0 hub.
        List<RaidChestSpec> chests = result.chests();
        assertEquals(template.chestCount(), chests.size(), template.id());
        for (int i = 0; i < chests.size(); i++) {
            RaidChestSpec chest = chests.get(i);
            int lx = chest.x() - originX;
            int ly = chest.y() - FLOOR_Y;
            int lz = chest.z() - originZ;
            assertEquals(1, ly, template.id());
            assertEquals(template.lootTier(), chest.lootTier(), template.id());
            assertTrue(lx > rx0 && lx < rx1 && lz > rz0 && lz < rz1, template.id());
            assertSolidSafe(template.id(), "chest floor", grid, stride, lx, 0, lz);
            assertEquals(Material.AIR, grid[index(stride, lx, 1, lz)], template.id());
            assertEquals(Material.AIR, grid[index(stride, lx, 2, lz)], template.id());
            assertEquals(Material.AIR, grid[index(stride, lx, 3, lz)], template.id());
            for (int j = i + 1; j < chests.size(); j++) {
                RaidChestSpec other = chests.get(j);
                assertFalse(
                        chest.x() == other.x() && chest.z() == other.z(),
                        () -> template.id() + " duplicate chest coords");
            }
            int step = lx < mid ? 1 : -1;
            int cx = lx;
            while (true) {
                assertSolidSafe(template.id(), "chest-to-hub floor", grid, stride, cx, 0, lz);
                assertEquals(Material.AIR, grid[index(stride, cx, 1, lz)], template.id());
                assertEquals(Material.AIR, grid[index(stride, cx, 2, lz)], template.id());
                assertEquals(Material.AIR, grid[index(stride, cx, 3, lz)], template.id());
                if (Math.abs(cx - mid) <= 1) {
                    break;
                }
                cx += step;
            }
        }

        // 4. Mobs: safe zones have 0 mobs; non-safe mobs have solid ly=0 and AIR ly=1..3.
        List<RaidMobSpec> mobs = result.mobs();
        if (template.isSafeZone()) {
            assertTrue(mobs.isEmpty(), () -> template.id() + " safe zone emitted mobs");
        } else {
            assertEquals(template.mobSlots(), mobs.size(), template.id());
        }
        for (int i = 0; i < mobs.size(); i++) {
            RaidMobSpec mob = mobs.get(i);
            int lx = mob.x() - originX;
            int ly = mob.y() - FLOOR_Y;
            int lz = mob.z() - originZ;
            assertEquals(1, ly, template.id());
            assertTrue(lx > rx0 && lx < rx1 && lz > rz0 && lz < rz1, template.id());
            assertSolidSafe(template.id(), "mob floor", grid, stride, lx, 0, lz);
            assertEquals(Material.AIR, grid[index(stride, lx, 1, lz)], template.id());
            assertEquals(Material.AIR, grid[index(stride, lx, 2, lz)], template.id());
            assertEquals(Material.AIR, grid[index(stride, lx, 3, lz)], template.id());
            for (RaidChestSpec chest : chests) {
                assertFalse(
                        chest.x() == mob.x() && chest.z() == mob.z(),
                        () -> template.id() + " mob overlaps chest");
            }
            for (int j = i + 1; j < mobs.size(); j++) {
                RaidMobSpec other = mobs.get(j);
                assertFalse(
                        mob.x() == other.x() && mob.z() == other.z(),
                        () -> template.id() + " duplicate mob coords");
            }
        }

        // 5. SEALED_LAVA / SEALED_MAGMA six-sided containment and small-room safe fallback.
        int seWidth = (rx1 - 1) - (mid + 2) + 1;
        int seDepth = (rz1 - 1) - (mid + 2) + 1;
        boolean hasThreeByThree = seWidth >= 3 && seDepth >= 3;
        SeDisplay seDisplay = template.interiorSpec().seDisplay();
        if (seDisplay == SeDisplay.SEALED_LAVA) {
            assertEquals(hasThreeByThree ? 1 : 0, lavaCount, template.id());
            assertEquals(0, magmaCount, template.id());
        } else if (seDisplay == SeDisplay.SEALED_MAGMA) {
            assertEquals(0, lavaCount, template.id());
            assertEquals(hasThreeByThree ? 1 : 0, magmaCount, template.id());
        } else {
            assertEquals(0, lavaCount, template.id());
            assertEquals(0, magmaCount, template.id());
        }
        if (lavaCount > 0 || magmaCount > 0) {
            for (int ly = 0; ly < ySpan; ly++) {
                for (int lx = 0; lx < stride; lx++) {
                    for (int lz = 0; lz < stride; lz++) {
                        Material mat = grid[index(stride, lx, ly, lz)];
                        if (mat == Material.LAVA || mat == Material.MAGMA_BLOCK) {
                            assertEquals(1, ly, template.id());
                            assertTrue(
                                    lx > rx0 + 1 && lx < rx1 - 1 && lz > rz0 + 1 && lz < rz1 - 1,
                                    template.id());
                            assertEquals(
                                    Material.OBSIDIAN,
                                    grid[index(stride, lx, 0, lz)],
                                    template.id());
                            assertEquals(
                                    Material.GLASS,
                                    grid[index(stride, lx, 2, lz)],
                                    template.id());
                            assertEquals(
                                    Material.GLASS,
                                    grid[index(stride, lx - 1, 1, lz)],
                                    template.id());
                            assertEquals(
                                    Material.GLASS,
                                    grid[index(stride, lx + 1, 1, lz)],
                                    template.id());
                            assertEquals(
                                    Material.GLASS,
                                    grid[index(stride, lx, 1, lz - 1)],
                                    template.id());
                            assertEquals(
                                    Material.GLASS,
                                    grid[index(stride, lx, 1, lz + 1)],
                                    template.id());
                        }
                    }
                }
            }
        }
    }

    private static void assertBlockDataSpecMatches(
            String templateId, Material material, String spec, int lx, int ly, int lz) {
        String prefix = "minecraft:" + material.name().toLowerCase(Locale.ROOT);
        if (spec.equals(prefix)) {
            return;
        }
        assertTrue(
                spec.startsWith(prefix + "[") && spec.endsWith("]"),
                () ->
                        templateId
                                + " blockDataSpec mismatch: material="
                                + material
                                + " spec="
                                + spec
                                + " at ("
                                + lx
                                + ","
                                + ly
                                + ","
                                + lz
                                + ")");
        String body = spec.substring(prefix.length() + 1, spec.length() - 1);
        assertFalse(body.isEmpty(), () -> templateId + " empty blockDataSpec props: " + spec);
        for (String pair : body.split(",")) {
            int eq = pair.indexOf('=');
            assertTrue(
                    eq > 0 && eq < pair.length() - 1,
                    () -> templateId + " malformed blockDataSpec prop: " + spec);
        }
    }

    private static void assertSolidSafe(
            String templateId,
            String context,
            Material[] grid,
            int stride,
            int lx,
            int ly,
            int lz) {
        Material mat = grid[index(stride, lx, ly, lz)];
        assertTrue(
                mat != null
                        && mat != Material.AIR
                        && mat != Material.CAVE_AIR
                        && mat != Material.VOID_AIR
                        && mat != Material.LAVA
                        && mat != Material.WATER
                        && mat != Material.MAGMA_BLOCK,
                () ->
                        templateId
                                + " unsafe/non-solid "
                                + context
                                + " at ("
                                + lx
                                + ","
                                + ly
                                + ","
                                + lz
                                + "): "
                                + mat);
    }

    private static int index(int stride, int lx, int ly, int lz) {
        return (ly * stride + lx) * stride + lz;
    }

    private static <T> T unwrap(Future<T> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof AssertionError err) {
                throw err;
            }
            if (cause instanceof Exception e) {
                throw e;
            }
            throw new AssertionError(cause);
        }
    }
}
