package dev.fugu.raid;

import dev.fugu.raid.RaidRoomTemplate.InteriorSpec;
import dev.fugu.raid.RaidRoomTemplate.RoomStyle;
import dev.fugu.raid.RaidRoomTemplate.WallProp;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Material;

/**
 * Pure-Java deterministic dungeon architecture detail synthesizer (B-159 Wave 1A).
 *
 * <p>Upgrades boxed raid rooms with weathered floors, themed central inlays, arched doorways with
 * gate pillars and keystones, ribbed corridor stubs, perimeter wall reliefs, high-ceiling corbels,
 * cross-beams, suspended 3x3 chandeliers, corner set-pieces, and dedicated landmarks for special
 * rooms and all three themed {@code BOSS_ARENA} halls.
 *
 * <p>Strictly stateless (SplitMix64 hashing of {@code layoutSeed} and {@link RaidCell} coordinates
 * only) and preserves every P0, doorway, chest/mob corridor, sealed hazard, slot-boundary, and boss
 * arena geometry invariant.
 */
final class RaidRoomArchitecture {
    private static final long ARCH_SEED_SALT = 0x7F4A7C159E3779B9L;
    private static final long FLOOR_WEATHER_SALT = 0x243F6A8885A308D3L;
    private static final long FLOOR_VARIANT_SALT = 0x13198A2E03707344L;
    private static final long WALL_RELIEF_SALT = 0xA4093822299F31D0L;
    private static final long COBWEB_SALT = 0x082EFA98EC4E6C89L;
    private static final long CORNER_SALT = 0x452821E638D01377L;

    private static final String SPEC_IRON_CHAIN_Y = "minecraft:iron_chain[axis=y]";
    private static final String SPEC_WAXED_COPPER_BULB_LIT =
            "minecraft:waxed_copper_bulb[lit=true]";
    private static final String SPEC_LANTERN_HANGING = "minecraft:lantern[hanging=true]";
    private static final String SPEC_LANTERN_STANDING = "minecraft:lantern[hanging=false]";
    private static final String SPEC_SOUL_LANTERN_HANGING =
            "minecraft:soul_lantern[hanging=true]";
    private static final String SPEC_SOUL_LANTERN_STANDING =
            "minecraft:soul_lantern[hanging=false]";

    private static final String SPEC_DEEPSLATE_TILE_SLAB_TOP =
            "minecraft:deepslate_tile_slab[type=top]";
    private static final String SPEC_WAXED_CUT_COPPER_SLAB_TOP =
            "minecraft:waxed_cut_copper_slab[type=top]";
    private static final String SPEC_STONE_BRICK_SLAB_TOP =
            "minecraft:stone_brick_slab[type=top]";
    private static final String SPEC_BLACKSTONE_BRICK_SLAB_TOP =
            "minecraft:polished_blackstone_brick_slab[type=top]";
    private static final String SPEC_PURPUR_SLAB_TOP = "minecraft:purpur_slab[type=top]";

    private RaidRoomArchitecture() {}

    static void applyArchitecture(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType,
            RoomStyle style,
            InteriorSpec interiorSpec,
            RaidCell cell,
            long layoutSeed) {
        long cellSeed = cellArchitectureSeed(layoutSeed, cell);
        int roomWidth = rx1 - rx0 + 1;
        int roomDepth = rz1 - rz0 + 1;

        // 1. Weathered base floor and theme-specific solid floor inlays (ly=0).
        applyFloorWeathering(
                materials,
                specs,
                stride,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                connections,
                decorOccupied,
                theme,
                style,
                cellSeed);
        if (moduleType == RaidModuleType.BOSS_ARENA) {
            applyBossArenaFloor(
                    materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, theme);
        } else {
            applyCentralCrossFloorInlay(
                    materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, theme);
            if (moduleType == RaidModuleType.ENTRANCE) {
                applyEntranceLandingFloor(
                        materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, theme);
            } else if (moduleType == RaidModuleType.EXIT
                    || moduleType == RaidModuleType.SECONDARY_EXIT) {
                applyExitFloorCorners(
                        materials,
                        specs,
                        stride,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        moduleType);
            }
        }

        // 2. Doorway gate pillars, keystones, interior vaulted arches, and stub corridor ribs.
        applyDoorwayAndStubArchitecture(
                materials,
                specs,
                stride,
                interiorHeight,
                doorTop,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                connections,
                reserved,
                decorOccupied,
                theme,
                moduleType,
                style);

        // 3. Perimeter non-door wall relief (and boss arena upper clerestory gallery).
        applyPerimeterWallRelief(
                materials,
                specs,
                stride,
                interiorHeight,
                doorTop,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                connections,
                theme,
                style,
                interiorSpec,
                cellSeed);
        if (moduleType == RaidModuleType.BOSS_ARENA && interiorHeight >= 8) {
            applyBossArenaUpperGallery(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    doorTop,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    theme,
                    style);
        }

        // 4. Special-room and boss-arena overhead landmarks (before generic ceiling beams).
        if (moduleType == RaidModuleType.ELEVATOR) {
            applyElevatorShaft(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    theme);
        } else if (moduleType == RaidModuleType.EXIT
                || moduleType == RaidModuleType.SECONDARY_EXIT) {
            applyExitCanopy(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    theme,
                    moduleType,
                    style);
        } else if (moduleType == RaidModuleType.BOSS_ARENA) {
            if (interiorHeight >= 8) {
                applyBossArenaPillarCapitalsAndButtresses(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        theme,
                        style);
            }
            if (interiorHeight >= 9 && roomWidth >= 14 && roomDepth >= 14) {
                applyBossArenaCeilingOctagon(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        theme);
            }
        } else if (interiorHeight >= 6
                && (moduleType == RaidModuleType.ENTRANCE
                        || (roomWidth >= 12 && roomDepth >= 12))) {
            applyCentralChandelier(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    theme,
                    moduleType);
        }

        // 5. High-ceiling wall corbels, transverse cross-beams, and archive corner cobwebs.
        if (interiorHeight >= 5) {
            applyHighCeilingCorbelsAndBeams(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    roomWidth,
                    roomDepth,
                    connections,
                    reserved,
                    decorOccupied,
                    theme,
                    moduleType);
            if (theme == RaidFloorTheme.ARCHIVE) {
                applyArchiveCornerCobwebs(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        cellSeed);
            }
        }

        // 6. Theme corner set-pieces (ly=1..2, strictly !reserved && !decorOccupied, max 2 corners).
        if (interiorHeight >= 3) {
            applyCornerSetPieces(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    theme,
                    moduleType,
                    cellSeed);
        }
    }

    // ============================================================ 1. Floors

    private static void applyFloorWeathering(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RoomStyle style,
            long cellSeed) {
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (isP0(lx, lz, mid) || decorOccupied[lx][lz]) {
                    continue;
                }
                Material current = get(materials, stride, lx, 0, lz);
                if (current == Material.OBSIDIAN
                        || current == Material.SEA_LANTERN
                        || current == Material.SHROOMLIGHT
                        || current == Material.REDSTONE_LAMP
                        || current == Material.GLOWSTONE
                        || current == Material.EMERALD_BLOCK
                        || current == style.ceilingFallbackLamp()) {
                    continue;
                }
                long h = posHash(cellSeed, lx, 0, lz, FLOOR_WEATHER_SALT);
                if (roll(h, 100) >= 18) {
                    continue;
                }
                long hv = posHash(cellSeed, lx, 0, lz, FLOOR_VARIANT_SALT);
                Material weathered = weatheredFloorMaterial(theme, current, hv);
                setFloorSafe(
                        materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, lx, lz,
                        weathered, null);
            }
        }
    }

    private static Material weatheredFloorMaterial(
            RaidFloorTheme theme, Material current, long hash) {
        return switch (theme) {
            case FACILITY -> {
                Material pick =
                        roll(hash, 2) == 0
                                ? Material.CRACKED_STONE_BRICKS
                                : Material.POLISHED_ANDESITE;
                yield pick == current ? Material.CRACKED_STONE_BRICKS : pick;
            }
            case ARCHIVE -> {
                int r = roll(hash, 10);
                if (r < 4) {
                    yield Material.CRACKED_STONE_BRICKS;
                }
                if (r < 8) {
                    yield current == Material.MOSSY_STONE_BRICKS
                            ? Material.CRACKED_STONE_BRICKS
                            : Material.MOSSY_STONE_BRICKS;
                }
                yield Material.CHISELED_STONE_BRICKS;
            }
            case VAULT_FORGE -> {
                int r = roll(hash, 4);
                if (r < 2) {
                    yield Material.CRACKED_POLISHED_BLACKSTONE_BRICKS;
                }
                yield r == 2 ? Material.GILDED_BLACKSTONE : Material.POLISHED_BASALT;
            }
            case ABYSS_SANCTUM -> {
                int r = roll(hash, 5);
                if (r < 2) {
                    yield Material.CRACKED_DEEPSLATE_TILES;
                }
                if (r == 2) {
                    yield Material.CRYING_OBSIDIAN;
                }
                yield r == 3 ? Material.SCULK : Material.AMETHYST_BLOCK;
            }
        };
    }

    private static void applyCentralCrossFloorInlay(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            RaidFloorTheme theme) {
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                int dx = Math.abs(lx - mid);
                int dz = Math.abs(lz - mid);
                if (dx > 1 && dz > 1) {
                    continue;
                }
                boolean inHub = dx <= 1 && dz <= 1;
                boolean hubCorner = dx == 1 && dz == 1;
                boolean hubCenter = dx == 0 && dz == 0;
                boolean onEdge = !inHub && (dx == 1 || dz == 1);
                int dist = Math.max(dx, dz);
                Material inlay = null;
                switch (theme) {
                    case FACILITY -> {
                        if (hubCorner) {
                            inlay = Material.SEA_LANTERN;
                        } else if (hubCenter) {
                            inlay = Material.WAXED_CUT_COPPER;
                        } else if (inHub) {
                            inlay = Material.WAXED_CHISELED_COPPER;
                        } else if (onEdge) {
                            if ((dist & 3) == 0) {
                                inlay = Material.WAXED_OXIDIZED_CHISELED_COPPER;
                            } else if (((lx + lz) & 1) == 0) {
                                inlay = Material.WAXED_CUT_COPPER;
                            } else {
                                inlay = Material.WAXED_CHISELED_COPPER;
                            }
                        } else if ((dist & 3) == 0) {
                            inlay = Material.WAXED_CHISELED_COPPER;
                        }
                    }
                    case ARCHIVE -> {
                        if (hubCorner) {
                            inlay = Material.CHISELED_STONE_BRICKS;
                        } else if (hubCenter) {
                            inlay = Material.PURPLE_TERRACOTTA;
                        } else if (inHub) {
                            inlay = Material.RED_TERRACOTTA;
                        } else if (onEdge) {
                            inlay = Material.CHISELED_STONE_BRICKS;
                        } else {
                            inlay =
                                    (dist % 3 == 0)
                                            ? Material.PURPLE_TERRACOTTA
                                            : Material.RED_TERRACOTTA;
                        }
                    }
                    case VAULT_FORGE -> {
                        if (hubCorner) {
                            inlay = Material.SHROOMLIGHT;
                        } else if (inHub) {
                            inlay = Material.GILDED_BLACKSTONE;
                        } else if (onEdge) {
                            inlay =
                                    (dist % 4 == 0)
                                            ? Material.SHROOMLIGHT
                                            : Material.GILDED_BLACKSTONE;
                        } else if (dist % 4 == 0) {
                            inlay = Material.SHROOMLIGHT;
                        }
                    }
                    case ABYSS_SANCTUM -> {
                        if (hubCorner) {
                            inlay = Material.SEA_LANTERN;
                        } else if (hubCenter) {
                            inlay = Material.AMETHYST_BLOCK;
                        } else if (inHub) {
                            inlay = Material.CRYING_OBSIDIAN;
                        } else if (onEdge) {
                            inlay =
                                    (dist % 4 == 0)
                                            ? Material.AMETHYST_BLOCK
                                            : Material.CRYING_OBSIDIAN;
                        } else if (dist % 3 == 0) {
                            inlay = Material.AMETHYST_BLOCK;
                        }
                    }
                }
                if (inlay != null) {
                    setFloorSafe(
                            materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, lx, lz,
                            inlay, null);
                }
            }
        }
    }

    private static void applyEntranceLandingFloor(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            RaidFloorTheme theme) {
        Material ringMain =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CUT_COPPER;
                    case ARCHIVE -> Material.CHISELED_STONE_BRICKS;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.CRYING_OBSIDIAN;
                };
        Material ringCardinal =
                switch (theme) {
                    case FACILITY -> Material.IRON_BLOCK;
                    case ARCHIVE -> Material.PURPLE_TERRACOTTA;
                    case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICKS;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        Material centerMat =
                switch (theme) {
                    case FACILITY -> Material.WAXED_COPPER_BLOCK;
                    case ARCHIVE -> Material.CHISELED_QUARTZ_BLOCK;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        setFloorSafe(
                materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, mid, mid,
                centerMat, null);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int lx = mid + dx;
                int lz = mid + dz;
                if (lx <= rx0 || lx >= rx1 || lz <= rz0 || lz >= rz1) {
                    continue;
                }
                int adx = Math.abs(dx);
                int adz = Math.abs(dz);
                if ((adx == 1 && adz == 1) || (adx == 2 && adz == 2)) {
                    setFloorSafe(
                            materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, lx, lz,
                            Material.SEA_LANTERN, null);
                } else if (Math.max(adx, adz) == 2) {
                    Material mat = (adx == 0 || adz == 0) ? ringCardinal : ringMain;
                    setFloorSafe(
                            materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, lx, lz,
                            mat, null);
                }
            }
        }
    }

    private static void applyExitFloorCorners(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            RaidModuleType moduleType) {
        Material accent =
                moduleType == RaidModuleType.EXIT ? Material.SEA_LANTERN : Material.EMERALD_BLOCK;
        int[] offsets = {-1, 1};
        for (int dx : offsets) {
            for (int dz : offsets) {
                setFloorSafe(
                        materials,
                        specs,
                        stride,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        mid + dx,
                        mid + dz,
                        accent,
                        null);
            }
        }
    }

    private static void applyBossArenaFloor(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            RaidFloorTheme theme) {
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                int adx = Math.abs(lx - mid);
                int adz = Math.abs(lz - mid);
                int r2 = adx * adx + adz * adz;
                boolean cardinal = adx == 0 || adz == 0;
                boolean diagonal = adx == adz && adx >= 1;
                Material mat = null;
                switch (theme) {
                    case FACILITY -> {
                        if (r2 == 0 || (diagonal && (adx == 3 || adx == 6))) {
                            mat = Material.SEA_LANTERN;
                        } else if (r2 >= 4 && r2 <= 8) {
                            mat = Material.WAXED_CUT_COPPER;
                        } else if (r2 >= 20 && r2 <= 28) {
                            mat = cardinal ? Material.SEA_LANTERN : Material.IRON_BLOCK;
                        } else if (r2 >= 48 && r2 <= 60) {
                            mat =
                                    ((lx + lz) & 1) == 0
                                            ? Material.WAXED_CUT_COPPER
                                            : Material.WAXED_CHISELED_COPPER;
                        } else if (diagonal) {
                            mat = (adx & 1) == 0 ? Material.WAXED_CUT_COPPER : Material.IRON_BLOCK;
                        } else if (cardinal && Math.max(adx, adz) >= 3) {
                            mat = Material.WAXED_CHISELED_COPPER;
                        }
                    }
                    case ARCHIVE -> {
                        if (r2 == 0 || (diagonal && (adx == 3 || adx == 6))) {
                            mat = Material.SEA_LANTERN;
                        } else if (r2 >= 4 && r2 <= 8) {
                            mat = Material.CHISELED_QUARTZ_BLOCK;
                        } else if (r2 >= 20 && r2 <= 28) {
                            mat = cardinal ? Material.SEA_LANTERN : Material.PURPLE_TERRACOTTA;
                        } else if (r2 >= 48 && r2 <= 60) {
                            mat =
                                    cardinal
                                            ? Material.CHISELED_QUARTZ_BLOCK
                                            : Material.CYAN_TERRACOTTA;
                        } else if (diagonal) {
                            mat =
                                    (adx & 1) == 0
                                            ? Material.PURPLE_TERRACOTTA
                                            : Material.CYAN_TERRACOTTA;
                        } else if (cardinal && Math.max(adx, adz) >= 3) {
                            mat = Material.PURPLE_TERRACOTTA;
                        }
                    }
                    case VAULT_FORGE -> {
                        if (r2 == 0 || (cardinal && r2 == 25)) {
                            mat = Material.SHROOMLIGHT;
                        } else if (r2 >= 4 && r2 <= 8) {
                            mat = Material.GILDED_BLACKSTONE;
                        } else if (r2 >= 20 && r2 <= 28) {
                            mat = Material.POLISHED_BLACKSTONE_BRICKS;
                        } else if (r2 >= 62 && r2 <= 74) {
                            mat =
                                    ((lx + lz) & 1) == 0
                                            ? Material.RED_TERRACOTTA
                                            : Material.ORANGE_TERRACOTTA;
                        } else if (diagonal) {
                            mat =
                                    (adx & 1) == 0
                                            ? Material.GILDED_BLACKSTONE
                                            : Material.POLISHED_BASALT;
                        } else if (cardinal && Math.max(adx, adz) >= 3) {
                            mat = Material.POLISHED_BASALT;
                        }
                    }
                    case ABYSS_SANCTUM -> {
                        if (r2 == 0 || (diagonal && (adx == 3 || adx == 6))) {
                            mat = Material.SEA_LANTERN;
                        } else if (r2 >= 4 && r2 <= 8) {
                            mat = Material.AMETHYST_BLOCK;
                        } else if (r2 >= 20 && r2 <= 28) {
                            mat = cardinal ? Material.SEA_LANTERN : Material.CRYING_OBSIDIAN;
                        } else if (r2 >= 56 && r2 <= 72) {
                            mat =
                                    ((lx + lz) & 1) == 0
                                            ? Material.PURPUR_BLOCK
                                            : Material.CRYING_OBSIDIAN;
                        } else if (diagonal) {
                            mat =
                                    (adx & 1) == 0
                                            ? Material.AMETHYST_BLOCK
                                            : Material.OBSIDIAN;
                        } else if (cardinal && Math.max(adx, adz) >= 3) {
                            mat = Material.SCULK;
                        }
                    }
                }
                if (mat != null) {
                    setFloorSafe(
                            materials, specs, stride, rx0, rx1, rz0, rz1, mid, connections, lx, lz,
                            mat, null);
                }
            }
        }
    }

    // ============================================================ 2. Doorways & Stubs

    private static void applyDoorwayAndStubArchitecture(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType,
            RoomStyle style) {
        int stubCeilingY = Math.min(interiorHeight + 1, RaidRoomHeight.STUB_CEILING_LY);
        Material archStairs = archStairs(theme);
        Material crownSlab = accentSlab(theme);
        String crownSlabSpec = accentSlabTopSpec(theme);

        for (RaidDirection direction : RaidDirection.values()) {
            if (!connections.contains(direction)) {
                continue;
            }
            boolean zAxis = direction == RaidDirection.NORTH || direction == RaidDirection.SOUTH;
            int start =
                    switch (direction) {
                        case NORTH, WEST -> 0;
                        case SOUTH -> rz1;
                        case EAST -> rx1;
                    };
            int end =
                    switch (direction) {
                        case NORTH -> rz0;
                        case WEST -> rx0;
                        case SOUTH, EAST -> stride - 1;
                    };
            int roomBoundary =
                    switch (direction) {
                        case NORTH -> rz0;
                        case SOUTH -> rz1;
                        case WEST -> rx0;
                        case EAST -> rx1;
                    };
            int inwardStep =
                    switch (direction) {
                        case NORTH, WEST -> 1;
                        case SOUTH, EAST -> -1;
                    };
            int innerAlong = roomBoundary + inwardStep;

            // 2a. Doorway wall gate pillars (offset = +/-2, ly = 1..interiorHeight) and ly=4 keystone.
            for (int side : new int[] {-2, 2}) {
                int lx = zAxis ? mid + side : roomBoundary;
                int lz = zAxis ? roomBoundary : mid + side;
                for (int ly = 1; ly <= interiorHeight; ly++) {
                    Material mat =
                            (ly == 1 || ly == interiorHeight)
                                    ? style.wallTrim()
                                    : style.wallPillar();
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, ly, lz, mat, null);
                }
            }
            if (interiorHeight >= 4) {
                for (int offset = -1; offset <= 1; offset++) {
                    int lx = zAxis ? mid + offset : roomBoundary;
                    int lz = zAxis ? roomBoundary : mid + offset;
                    Material keyMat;
                    String keySpec = null;
                    if (offset == 0) {
                        switch (theme) {
                            case FACILITY -> {
                                keyMat = Material.WAXED_COPPER_BULB;
                                keySpec = SPEC_WAXED_COPPER_BULB_LIT;
                            }
                            case ARCHIVE -> keyMat = Material.CHISELED_STONE_BRICKS;
                            case VAULT_FORGE -> keyMat = Material.GILDED_BLACKSTONE;
                            case ABYSS_SANCTUM -> keyMat = Material.AMETHYST_BLOCK;
                            default -> keyMat = style.wallTrim();
                        }
                    } else {
                        keyMat =
                                switch (theme) {
                                    case FACILITY -> Material.WAXED_CUT_COPPER;
                                    case ARCHIVE -> Material.SEA_LANTERN;
                                    case VAULT_FORGE -> Material.SHROOMLIGHT;
                                    case ABYSS_SANCTUM -> Material.CRYING_OBSIDIAN;
                                };
                    }
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 4, lz, keyMat, keySpec);
                    if (interiorHeight >= 6) {
                        setWallSafe(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                doorTop,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                lx,
                                5,
                                lz,
                                style.wallTrim(),
                                null);
                    }
                }

                // 2b. Interior vaulted doorway arch at roomBoundary + inwardStep, ly = 4.
                int negX = zAxis ? mid - 1 : innerAlong;
                int negZ = zAxis ? innerAlong : mid - 1;
                int midX = zAxis ? mid : innerAlong;
                int midZ = zAxis ? innerAlong : mid;
                int posX = zAxis ? mid + 1 : innerAlong;
                int posZ = zAxis ? innerAlong : mid + 1;
                String negFacing = zAxis ? "west" : "north";
                String posFacing = zAxis ? "east" : "south";
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        negX,
                        4,
                        negZ,
                        archStairs,
                        stairsSpec(archStairs, negFacing, "top"));
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        midX,
                        4,
                        midZ,
                        crownSlab,
                        crownSlabSpec);
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        posX,
                        4,
                        posZ,
                        archStairs,
                        stairsSpec(archStairs, posFacing, "top"));
            }

            // 2c. Long corridor stub ribs (offset=+/-2, ly=1..3) and embedded ceiling lamps (ly=stubCeilingY).
            for (int along = start; along <= end; along++) {
                if (along == roomBoundary || along == 0 || along == stride - 1) {
                    continue;
                }
                int dist = Math.abs(along - roomBoundary);
                if (dist < 2 || ((dist - 2) % 3) != 0) {
                    continue;
                }
                for (int side : new int[] {-2, 2}) {
                    int lx = zAxis ? mid + side : along;
                    int lz = zAxis ? along : mid + side;
                    for (int ly = 1; ly < stubCeilingY; ly++) {
                        setWallSafe(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                doorTop,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                lx,
                                ly,
                                lz,
                                style.wallPillar(),
                                null);
                    }
                }
                int lampX = zAxis ? mid : along;
                int lampZ = zAxis ? along : mid;
                if (!isConnectedSlotBoundary(lampX, stubCeilingY, lampZ, stride, mid, connections)
                        && isSolidSafe(style.ceilingFallbackLamp())) {
                    set(
                            materials,
                            specs,
                            stride,
                            lampX,
                            stubCeilingY,
                            lampZ,
                            style.ceilingFallbackLamp(),
                            style.ceilingFallbackLampSpec());
                }
            }
        }
    }

    // ============================================================ 3. Perimeter Wall Relief

    private static void applyPerimeterWallRelief(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            RaidFloorTheme theme,
            RoomStyle style,
            InteriorSpec interiorSpec,
            long cellSeed) {
        for (RaidDirection face : RaidDirection.values()) {
            boolean horizontal = face == RaidDirection.NORTH || face == RaidDirection.SOUTH;
            boolean connected = connections.contains(face);
            int r0 = horizontal ? rx0 : rz0;
            int r1 = horizontal ? rx1 : rz1;
            for (int t = r0 + 1; t <= r1 - 1; t++) {
                if (connected && Math.abs(t - mid) <= 2) {
                    continue;
                }
                int lx =
                        switch (face) {
                            case NORTH, SOUTH -> t;
                            case WEST -> rx0;
                            case EAST -> rx1;
                        };
                int lz =
                        switch (face) {
                            case NORTH -> rz0;
                            case SOUTH -> rz1;
                            case WEST, EAST -> t;
                        };
                int offset = t - r0;

                // ARCHIVE BOOK_WALL: tall 3-block bookshelves with dark oak crown shelf at ly=4.
                if (theme == RaidFloorTheme.ARCHIVE
                        && interiorSpec.wallProp() == WallProp.BOOK_WALL
                        && get(materials, stride, lx, 2, lz) == Material.BOOKSHELF) {
                    if (interiorHeight >= 4) {
                        setWallSafe(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                doorTop,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                lx,
                                3,
                                lz,
                                Material.BOOKSHELF,
                                null);
                    }
                    if (interiorHeight >= 5) {
                        setWallSafe(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                doorTop,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                lx,
                                4,
                                lz,
                                Material.DARK_OAK_PLANKS,
                                null);
                    }
                    continue;
                }

                for (int ly = 2; ly <= interiorHeight - 1; ly++) {
                    Material current = get(materials, stride, lx, ly, lz);
                    if (current != style.wall()) {
                        continue;
                    }
                    long h = posHash(cellSeed, lx, ly, lz, WALL_RELIEF_SALT);
                    switch (theme) {
                        case FACILITY -> {
                            if ((offset % 4) == 2) {
                                if (ly == 2 || ly == 3) {
                                    Material duct =
                                            roll(h, 3) == 0
                                                    ? Material.WAXED_OXIDIZED_CHISELED_COPPER
                                                    : Material.WAXED_CHISELED_COPPER;
                                    setWallSafe(
                                            materials, specs, stride, interiorHeight, doorTop, rx0,
                                            rx1, rz0, rz1, mid, connections, lx, ly, lz, duct,
                                            null);
                                } else if (ly == 4) {
                                    setWallSafe(
                                            materials,
                                            specs,
                                            stride,
                                            interiorHeight,
                                            doorTop,
                                            rx0,
                                            rx1,
                                            rz0,
                                            rz1,
                                            mid,
                                            connections,
                                            lx,
                                            ly,
                                            lz,
                                            Material.WAXED_COPPER_BULB,
                                            SPEC_WAXED_COPPER_BULB_LIT);
                                }
                            } else if (ly == 3 && roll(h, 4) == 0) {
                                Material panel =
                                        (offset & 1) == 0
                                                ? Material.CHISELED_DEEPSLATE
                                                : Material.POLISHED_ANDESITE;
                                setWallSafe(
                                        materials, specs, stride, interiorHeight, doorTop, rx0,
                                        rx1, rz0, rz1, mid, connections, lx, ly, lz, panel, null);
                            }
                        }
                        case ARCHIVE -> {
                            if (ly == 3) {
                                Material band;
                                if ((offset & 1) == 0) {
                                    band = Material.CHISELED_STONE_BRICKS;
                                } else {
                                    band =
                                            roll(h, 2) == 0
                                                    ? Material.MOSSY_STONE_BRICKS
                                                    : Material.CRACKED_STONE_BRICKS;
                                }
                                setWallSafe(
                                        materials, specs, stride, interiorHeight, doorTop, rx0,
                                        rx1, rz0, rz1, mid, connections, lx, ly, lz, band, null);
                            } else if (ly == 4 && (offset % 4) == 2) {
                                setWallSafe(
                                        materials,
                                        specs,
                                        stride,
                                        interiorHeight,
                                        doorTop,
                                        rx0,
                                        rx1,
                                        rz0,
                                        rz1,
                                        mid,
                                        connections,
                                        lx,
                                        ly,
                                        lz,
                                        Material.CHISELED_STONE_BRICKS,
                                        null);
                            } else if (ly == 2 && roll(h, 5) == 0) {
                                Material aged =
                                        roll(h >>> 8, 2) == 0
                                                ? Material.MOSSY_STONE_BRICKS
                                                : Material.CRACKED_STONE_BRICKS;
                                setWallSafe(
                                        materials, specs, stride, interiorHeight, doorTop, rx0,
                                        rx1, rz0, rz1, mid, connections, lx, ly, lz, aged, null);
                            }
                        }
                        case VAULT_FORGE -> {
                            if ((offset % 4) == 2) {
                                if (ly == 2) {
                                    setWallSafe(
                                            materials,
                                            specs,
                                            stride,
                                            interiorHeight,
                                            doorTop,
                                            rx0,
                                            rx1,
                                            rz0,
                                            rz1,
                                            mid,
                                            connections,
                                            lx,
                                            ly,
                                            lz,
                                            Material.POLISHED_BASALT,
                                            null);
                                } else if (ly == 3) {
                                    setWallSafe(
                                            materials,
                                            specs,
                                            stride,
                                            interiorHeight,
                                            doorTop,
                                            rx0,
                                            rx1,
                                            rz0,
                                            rz1,
                                            mid,
                                            connections,
                                            lx,
                                            ly,
                                            lz,
                                            Material.SHROOMLIGHT,
                                            null);
                                } else if (ly == 4) {
                                    setWallSafe(
                                            materials,
                                            specs,
                                            stride,
                                            interiorHeight,
                                            doorTop,
                                            rx0,
                                            rx1,
                                            rz0,
                                            rz1,
                                            mid,
                                            connections,
                                            lx,
                                            ly,
                                            lz,
                                            Material.GILDED_BLACKSTONE,
                                            null);
                                }
                            } else if (roll(h, 5) == 0) {
                                Material forgeAged =
                                        roll(h >>> 8, 2) == 0
                                                ? Material.CRACKED_POLISHED_BLACKSTONE_BRICKS
                                                : Material.POLISHED_BASALT;
                                setWallSafe(
                                        materials, specs, stride, interiorHeight, doorTop, rx0,
                                        rx1, rz0, rz1, mid, connections, lx, ly, lz, forgeAged,
                                        null);
                            }
                        }
                        case ABYSS_SANCTUM -> {
                            if ((offset % 4) == 2) {
                                if (ly == 2) {
                                    setWallSafe(
                                            materials, specs, stride, interiorHeight, doorTop, rx0,
                                            rx1, rz0, rz1, mid, connections, lx, ly, lz,
                                            Material.CRYING_OBSIDIAN, null);
                                } else if (ly == 3) {
                                    setWallSafe(
                                            materials, specs, stride, interiorHeight, doorTop, rx0,
                                            rx1, rz0, rz1, mid, connections, lx, ly, lz,
                                            Material.AMETHYST_BLOCK, null);
                                } else if (ly == 4) {
                                    setWallSafe(
                                            materials, specs, stride, interiorHeight, doorTop, rx0,
                                            rx1, rz0, rz1, mid, connections, lx, ly, lz,
                                            Material.SEA_LANTERN, null);
                                }
                            } else if (roll(h, 5) == 0) {
                                Material abyssAged =
                                        roll(h >>> 8, 2) == 0
                                                ? Material.SCULK
                                                : Material.CRACKED_DEEPSLATE_TILES;
                                setWallSafe(
                                        materials, specs, stride, interiorHeight, doorTop, rx0,
                                        rx1, rz0, rz1, mid, connections, lx, ly, lz, abyssAged,
                                        null);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void applyBossArenaUpperGallery(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RoomStyle style) {
        Material archStairs = archStairs(theme);
        Material pierMat =
                switch (theme) {
                    case FACILITY -> Material.IRON_BLOCK;
                    case ARCHIVE -> Material.CHISELED_QUARTZ_BLOCK;
                    case VAULT_FORGE -> Material.POLISHED_BASALT;
                    case ABYSS_SANCTUM -> Material.PURPUR_PILLAR;
                };
        Material sillLintel =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CUT_COPPER;
                    case ARCHIVE -> Material.CHISELED_QUARTZ_BLOCK;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        Material shoulderMat =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CHISELED_COPPER;
                    case ARCHIVE -> Material.PURPLE_TERRACOTTA;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.CRYING_OBSIDIAN;
                };
        Material winLow;
        String winLowSpec = null;
        Material winHigh;
        switch (theme) {
            case FACILITY -> {
                winLow = Material.WAXED_COPPER_BULB;
                winLowSpec = SPEC_WAXED_COPPER_BULB_LIT;
                winHigh = Material.WAXED_OXIDIZED_CHISELED_COPPER;
            }
            case ARCHIVE -> {
                winLow = Material.SEA_LANTERN;
                winHigh = Material.DARK_PRISMARINE;
            }
            case VAULT_FORGE -> {
                winLow = Material.SHROOMLIGHT;
                winHigh = Material.ORANGE_TERRACOTTA;
            }
            case ABYSS_SANCTUM -> {
                winLow = Material.SEA_LANTERN;
                winHigh = Material.AMETHYST_BLOCK;
            }
            default -> {
                winLow = style.ceilingFallbackLamp();
                winLowSpec = style.ceilingFallbackLampSpec();
                winHigh = style.wallTrim();
            }
        }

        for (RaidDirection face : RaidDirection.values()) {
            boolean horizontal = face == RaidDirection.NORTH || face == RaidDirection.SOUTH;
            int r0 = horizontal ? rx0 : rz0;
            int r1 = horizontal ? rx1 : rz1;
            for (int t = r0 + 2; t <= r1 - 2; t++) {
                int lx =
                        switch (face) {
                            case NORTH, SOUTH -> t;
                            case WEST -> rx0;
                            case EAST -> rx1;
                        };
                int lz =
                        switch (face) {
                            case NORTH -> rz0;
                            case SOUTH -> rz1;
                            case WEST, EAST -> t;
                        };
                int inX =
                        switch (face) {
                            case NORTH, SOUTH -> t;
                            case WEST -> rx0 + 1;
                            case EAST -> rx1 - 1;
                        };
                int inZ =
                        switch (face) {
                            case NORTH -> rz0 + 1;
                            case SOUTH -> rz1 - 1;
                            case WEST, EAST -> t;
                        };
                int bay = (t - r0) % 4;
                if (bay == 0) {
                    for (int ly = 5; ly <= 8; ly++) {
                        setWallSafe(
                                materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0,
                                rz1, mid, connections, lx, ly, lz, pierMat, null);
                    }
                } else if (bay == 2) {
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 2, lz, winLow, winLowSpec);
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 5, lz, sillLintel, null);
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 6, lz, winLow, winLowSpec);
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 7, lz, winHigh, null);
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 8, lz, sillLintel, null);
                } else {
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 5, lz, style.wallTrim(), null);
                    setWallSafe(
                            materials, specs, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1,
                            mid, connections, lx, 8, lz, shoulderMat, null);
                    // Projecting 3D gallery arch shoulder at ly=8 inside the perimeter.
                    String facing =
                            horizontal
                                    ? (bay == 1 ? "west" : "east")
                                    : (bay == 1 ? "north" : "south");
                    setInteriorAirOnly(
                            materials,
                            specs,
                            stride,
                            interiorHeight,
                            rx0,
                            rx1,
                            rz0,
                            rz1,
                            mid,
                            connections,
                            reserved,
                            decorOccupied,
                            RaidModuleType.BOSS_ARENA,
                            inX,
                            8,
                            inZ,
                            archStairs,
                            stairsSpec(archStairs, facing, "top"));
                }
            }
        }
    }

    // ============================================================ 4. Landmarks & Chandeliers

    private static void applyElevatorShaft(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme) {
        if (interiorHeight >= 4) {
            int[] cornerOffsets = {-1, 1};
            for (int dx : cornerOffsets) {
                for (int dz : cornerOffsets) {
                    for (int ly = 4; ly <= interiorHeight; ly++) {
                        setInteriorAirOnly(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                reserved,
                                decorOccupied,
                                RaidModuleType.ELEVATOR,
                                mid + dx,
                                ly,
                                mid + dz,
                                Material.IRON_CHAIN,
                                SPEC_IRON_CHAIN_Y);
                    }
                }
            }
        }
        if (interiorHeight >= 5) {
            Material crownStairs = accentStairs(theme);
            placeCardinalRingStairs(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    RaidModuleType.ELEVATOR,
                    interiorHeight,
                    crownStairs,
                    false);
        }
        // 3x3 luminous ceiling hoist frame at ly = interiorHeight + 1.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean isCorner = dx != 0 && dz != 0;
                Material mat;
                String spec = null;
                switch (theme) {
                    case FACILITY -> {
                        if (isCorner) {
                            mat = Material.WAXED_COPPER_BULB;
                            spec = SPEC_WAXED_COPPER_BULB_LIT;
                        } else {
                            mat = Material.SEA_LANTERN;
                        }
                    }
                    case ARCHIVE -> mat = Material.SEA_LANTERN;
                    case VAULT_FORGE -> mat = Material.SHROOMLIGHT;
                    default -> mat = Material.SEA_LANTERN;
                }
                setCeilingSafe(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        RaidModuleType.ELEVATOR,
                        mid + dx,
                        mid + dz,
                        mat,
                        spec);
            }
        }
    }

    private static void applyExitCanopy(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType,
            RoomStyle style) {
        Material beaconMat =
                moduleType == RaidModuleType.EXIT ? Material.SEA_LANTERN : Material.EMERALD_BLOCK;
        if (interiorHeight >= 4) {
            int[] cornerOffsets = {-1, 1};
            for (int dx : cornerOffsets) {
                for (int dz : cornerOffsets) {
                    for (int ly = 4; ly <= interiorHeight; ly++) {
                        setInteriorAirOnly(
                                materials,
                                specs,
                                stride,
                                interiorHeight,
                                rx0,
                                rx1,
                                rz0,
                                rz1,
                                mid,
                                connections,
                                reserved,
                                decorOccupied,
                                moduleType,
                                mid + dx,
                                ly,
                                mid + dz,
                                Material.IRON_CHAIN,
                                SPEC_IRON_CHAIN_Y);
                    }
                }
            }
            // Lower beacon convergence arch at ly = 4 (keeps ly=1..3 & center shaft completely AIR).
            placeCardinalRingStairs(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    moduleType,
                    4,
                    archStairs(theme),
                    false);
        }
        if (interiorHeight >= 5) {
            int[][] cardinals = {{mid - 1, mid}, {mid + 1, mid}, {mid, mid - 1}, {mid, mid + 1}};
            for (int[] c : cardinals) {
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        c[0],
                        interiorHeight,
                        c[1],
                        beaconMat,
                        null);
            }
        }
        // Ceiling beacon halo ring at ly = interiorHeight + 1 (center set by applyCenterDetector).
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                Material ceilMat = (dx != 0 && dz != 0) ? beaconMat : style.wallTrim();
                setCeilingSafe(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        moduleType,
                        mid + dx,
                        mid + dz,
                        ceilMat,
                        null);
            }
        }
    }

    private static void applyCentralChandelier(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType) {
        // Glowing ceiling oculus at (mid, interiorHeight+1, mid); keeps (mid, 2..interiorHeight, mid) AIR.
        Material oculusMat;
        String oculusSpec = null;
        switch (theme) {
            case FACILITY -> {
                oculusMat = Material.WAXED_COPPER_BULB;
                oculusSpec = SPEC_WAXED_COPPER_BULB_LIT;
            }
            case ARCHIVE -> oculusMat = Material.SEA_LANTERN;
            case VAULT_FORGE -> oculusMat = Material.SHROOMLIGHT;
            default -> oculusMat = Material.SEA_LANTERN;
        }
        setCeilingSafe(
                materials,
                specs,
                stride,
                interiorHeight,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                moduleType,
                mid,
                mid,
                oculusMat,
                oculusSpec);

        // 4 cardinal suspension chains at ly=interiorHeight + hanging lanterns at ly=interiorHeight-1.
        boolean soulTheme =
                theme == RaidFloorTheme.ARCHIVE || theme == RaidFloorTheme.ABYSS_SANCTUM;
        Material lanternMat = soulTheme ? Material.SOUL_LANTERN : Material.LANTERN;
        String lanternSpec = soulTheme ? SPEC_SOUL_LANTERN_HANGING : SPEC_LANTERN_HANGING;
        int[][] cardinals = {{mid - 1, mid}, {mid + 1, mid}, {mid, mid - 1}, {mid, mid + 1}};
        for (int[] c : cardinals) {
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    moduleType,
                    c[0],
                    interiorHeight,
                    c[1],
                    Material.IRON_CHAIN,
                    SPEC_IRON_CHAIN_Y);
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    moduleType,
                    c[0],
                    interiorHeight - 1,
                    c[1],
                    lanternMat,
                    lanternSpec);
        }

        // 4 diagonal sculpted inverted-stair arms at ly=interiorHeight completing the 3x3 cross ring.
        Material armStairs = accentStairs(theme);
        int[][] diagonals = {
            {mid - 1, mid - 1},
            {mid + 1, mid - 1},
            {mid - 1, mid + 1},
            {mid + 1, mid + 1}
        };
        String[] diagFacings = {"east", "west", "east", "west"};
        for (int i = 0; i < diagonals.length; i++) {
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    moduleType,
                    diagonals[i][0],
                    interiorHeight,
                    diagonals[i][1],
                    armStairs,
                    stairsSpec(armStairs, diagFacings[i], "top"));
        }
    }

    private static void applyBossArenaPillarCapitalsAndButtresses(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RoomStyle style) {
        Material capStairs = archStairs(theme);
        Material capBlock =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CUT_COPPER;
                    case ARCHIVE -> Material.CHISELED_QUARTZ_BLOCK;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        Material beamMat = beamMaterial(theme);
        int[][] corners = {
            {rx0 + 2, rz0 + 2},
            {rx1 - 2, rz0 + 2},
            {rx0 + 2, rz1 - 2},
            {rx1 - 2, rz1 - 2}
        };
        for (int[] corner : corners) {
            int px = corner[0];
            int pz = corner[1];
            if (px <= rx0 + 1 || px >= rx1 - 1 || pz <= rz0 + 1 || pz >= rz1 - 1) {
                continue;
            }
            if (Math.abs(px - mid) <= 2 || Math.abs(pz - mid) <= 2) {
                continue;
            }
            // Lower capital flare at ly=7 (4 cardinal upside-down stairs around the pillar).
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px - 1, 7, pz, capStairs,
                    stairsSpec(capStairs, "east", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px + 1, 7, pz, capStairs,
                    stairsSpec(capStairs, "west", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 7, pz - 1, capStairs,
                    stairsSpec(capStairs, "south", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 7, pz + 1, capStairs,
                    stairsSpec(capStairs, "north", "top"));

            // Upper capital crown at ly=8 (cardinal solid blocks + diagonal inverted stairs).
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px - 1, 8, pz, capBlock,
                    null);
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px + 1, 8, pz, capBlock,
                    null);
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 8, pz - 1, capBlock,
                    null);
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 8, pz + 1, capBlock,
                    null);
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px - 1, 8, pz - 1,
                    capStairs, stairsSpec(capStairs, "east", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px + 1, 8, pz - 1,
                    capStairs, stairsSpec(capStairs, "west", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px - 1, 8, pz + 1,
                    capStairs, stairsSpec(capStairs, "east", "top"));
            setInteriorAirOnly(
                    materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                    reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px + 1, 8, pz + 1,
                    capStairs, stairsSpec(capStairs, "west", "top"));

            // Flying buttresses linking pillar to outer walls and projecting inward at ly=8..9.
            int wallX = px < mid ? rx0 + 1 : rx1 - 1;
            int wallZ = pz < mid ? rz0 + 1 : rz1 - 1;
            int inwardX = px < mid ? 1 : -1;
            int inwardZ = pz < mid ? 1 : -1;
            if (interiorHeight >= 9) {
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, wallX, 9,
                        pz, beamMat, null);
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 9,
                        wallZ, beamMat, null);
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA,
                        px + inwardX, 9, pz, style.wallTrim(), null);
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 9,
                        pz + inwardZ, style.wallTrim(), null);
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA,
                        px + inwardX * 2, 9, pz, beamMat, null);
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, px, 9,
                        pz + inwardZ * 2, beamMat, null);
            }
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    RaidModuleType.BOSS_ARENA,
                    px + inwardX * 2,
                    8,
                    pz,
                    capStairs,
                    stairsSpec(capStairs, inwardX > 0 ? "west" : "east", "top"));
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    RaidModuleType.BOSS_ARENA,
                    px,
                    8,
                    pz + inwardZ * 2,
                    capStairs,
                    stairsSpec(capStairs, inwardZ > 0 ? "north" : "south", "top"));
        }
    }

    private static void applyBossArenaCeilingOctagon(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme) {
        Material ringMat =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CUT_COPPER;
                    case ARCHIVE -> Material.CHISELED_QUARTZ_BLOCK;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        Material nodeMat;
        String nodeSpec = null;
        switch (theme) {
            case FACILITY -> {
                nodeMat = Material.WAXED_COPPER_BULB;
                nodeSpec = SPEC_WAXED_COPPER_BULB_LIT;
            }
            case ARCHIVE -> nodeMat = Material.SEA_LANTERN;
            case VAULT_FORGE -> nodeMat = Material.SHROOMLIGHT;
            default -> nodeMat = Material.SEA_LANTERN;
        }
        boolean soulTheme =
                theme == RaidFloorTheme.ARCHIVE || theme == RaidFloorTheme.ABYSS_SANCTUM;
        Material lanternMat = soulTheme ? Material.SOUL_LANTERN : Material.LANTERN;
        String lanternSpec = soulTheme ? SPEC_SOUL_LANTERN_HANGING : SPEC_LANTERN_HANGING;
        Material crownStairs = accentStairs(theme);
        Material beamMat = beamMaterial(theme);

        // 16-block octagon ring at ly = 9 (always > 7 so central 5x5 ly=1..7 stays 100% AIR).
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                int adx = Math.abs(dx);
                int adz = Math.abs(dz);
                boolean onOctagon =
                        (adx == 3 && adz <= 1) || (adz == 3 && adx <= 1) || (adx == 2 && adz == 2);
                if (!onOctagon) {
                    continue;
                }
                boolean cardinalNode = (adx == 3 && adz == 0) || (adz == 3 && adx == 0);
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        RaidModuleType.BOSS_ARENA,
                        mid + dx,
                        9,
                        mid + dz,
                        cardinalNode ? nodeMat : ringMat,
                        cardinalNode ? nodeSpec : null);
            }
        }

        // Sculpted lower octagon pendants at ly = 8: 4 cardinal brackets + 4 diagonal hanging lanterns.
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, RaidModuleType.BOSS_ARENA, mid - 3, 8, mid, crownStairs,
                stairsSpec(crownStairs, "west", "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, RaidModuleType.BOSS_ARENA, mid + 3, 8, mid, crownStairs,
                stairsSpec(crownStairs, "east", "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, RaidModuleType.BOSS_ARENA, mid, 8, mid - 3, crownStairs,
                stairsSpec(crownStairs, "north", "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, RaidModuleType.BOSS_ARENA, mid, 8, mid + 3, crownStairs,
                stairsSpec(crownStairs, "south", "top"));
        int[] diag = {-2, 2};
        for (int dx : diag) {
            for (int dz : diag) {
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        RaidModuleType.BOSS_ARENA,
                        mid + dx,
                        8,
                        mid + dz,
                        lanternMat,
                        lanternSpec);
            }
        }

        // 4 radial ceiling trusses connecting octagon (radius 4) to perimeter walls at ly = 9.
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            if (Math.abs(lx - mid) >= 4) {
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, lx, 9,
                        mid, beamMat, null);
            }
        }
        for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
            if (Math.abs(lz - mid) >= 4) {
                setInteriorAirOnly(
                        materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                        connections, reserved, decorOccupied, RaidModuleType.BOSS_ARENA, mid, 9,
                        lz, beamMat, null);
            }
        }
    }

    // ============================================================ 5. Corbels, Beams & Cobwebs

    private static void applyHighCeilingCorbelsAndBeams(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            int roomWidth,
            int roomDepth,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType) {
        Material corbelStairs = archStairs(theme);
        Material beamMat = beamMaterial(theme);
        boolean twoTierCorbel =
                interiorHeight >= 6
                        && (moduleType != RaidModuleType.BOSS_ARENA || interiorHeight >= 9);

        // 5a. 4-block rhythmic wall corbels along all 4 inner perimeter edges.
        for (RaidDirection face : RaidDirection.values()) {
            boolean horizontal = face == RaidDirection.NORTH || face == RaidDirection.SOUTH;
            int r0 = horizontal ? rx0 : rz0;
            int r1 = horizontal ? rx1 : rz1;
            String wallFacing =
                    switch (face) {
                        case NORTH -> "north";
                        case SOUTH -> "south";
                        case WEST -> "west";
                        case EAST -> "east";
                    };
            String stairSpec = stairsSpec(corbelStairs, wallFacing, "top");
            for (int t = r0 + 2; t <= r1 - 2; t++) {
                boolean atPillarSpacing = ((t - r0) % 4) == 0;
                boolean atDoorJamb = connections.contains(face) && Math.abs(t - mid) == 2;
                if (!atPillarSpacing && !atDoorJamb) {
                    continue;
                }
                int lx =
                        switch (face) {
                            case NORTH, SOUTH -> t;
                            case WEST -> rx0 + 1;
                            case EAST -> rx1 - 1;
                        };
                int lz =
                        switch (face) {
                            case NORTH -> rz0 + 1;
                            case SOUTH -> rz1 - 1;
                            case WEST, EAST -> t;
                        };
                if (twoTierCorbel) {
                    setInteriorAirOnly(
                            materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                            connections, reserved, decorOccupied, moduleType, lx, interiorHeight,
                            lz, beamMat, null);
                    setInteriorAirOnly(
                            materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                            connections, reserved, decorOccupied, moduleType, lx,
                            interiorHeight - 1, lz, corbelStairs, stairSpec);
                } else {
                    setInteriorAirOnly(
                            materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid,
                            connections, reserved, decorOccupied, moduleType, lx, interiorHeight,
                            lz, corbelStairs, stairSpec);
                }
            }
        }

        // 5b. Transverse ceiling cross-beams at ly = interiorHeight for non-BOSS_ARENA rooms.
        if (moduleType == RaidModuleType.BOSS_ARENA) {
            return;
        }
        boolean drawBeams =
                moduleType == RaidModuleType.ENTRANCE || (roomWidth >= 10 && roomDepth >= 10);
        if (!drawBeams) {
            return;
        }
        boolean useSlabRibs = interiorHeight == 5;
        Material ribMat = useSlabRibs ? archSlab(theme) : beamMat;
        String ribSpec = useSlabRibs ? archSlabTopSpec(theme) : null;
        Material jointMat =
                switch (theme) {
                    case FACILITY -> Material.WAXED_CUT_COPPER;
                    case ARCHIVE -> Material.CHISELED_STONE_BRICKS;
                    case VAULT_FORGE -> Material.GILDED_BLACKSTONE;
                    case ABYSS_SANCTUM -> Material.AMETHYST_BLOCK;
                };
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                int dx = Math.abs(lx - mid);
                int dz = Math.abs(lz - mid);
                // Keep central 3x3 clear for chandeliers / elevator shafts / exit canopies.
                if (dx <= 1 && dz <= 1) {
                    continue;
                }
                boolean onXBeam = (dz % 4) == 0;
                boolean onZBeam = (dx % 4) == 0;
                if (!onXBeam && !onZBeam) {
                    continue;
                }
                boolean joint = onXBeam && onZBeam && !useSlabRibs;
                setInteriorAirOnly(
                        materials,
                        specs,
                        stride,
                        interiorHeight,
                        rx0,
                        rx1,
                        rz0,
                        rz1,
                        mid,
                        connections,
                        reserved,
                        decorOccupied,
                        moduleType,
                        lx,
                        interiorHeight,
                        lz,
                        joint ? jointMat : ribMat,
                        joint ? null : ribSpec);
            }
        }
    }

    private static void applyArchiveCornerCobwebs(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidModuleType moduleType,
            long cellSeed) {
        int[][] corners = {
            {rx0 + 1, rz0 + 1},
            {rx1 - 1, rz0 + 1},
            {rx0 + 1, rz1 - 1},
            {rx1 - 1, rz1 - 1}
        };
        int guaranteed = roll(mix64(cellSeed ^ COBWEB_SALT), 4);
        for (int i = 0; i < corners.length; i++) {
            int cx = corners[i][0];
            int cz = corners[i][1];
            long h = posHash(cellSeed, cx, interiorHeight, cz, COBWEB_SALT);
            if (i != guaranteed && roll(h, 100) >= 55) {
                continue;
            }
            setInteriorAirOnly(
                    materials,
                    specs,
                    stride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    connections,
                    reserved,
                    decorOccupied,
                    moduleType,
                    cx,
                    interiorHeight,
                    cz,
                    Material.COBWEB,
                    null);
        }
    }

    // ============================================================ 6. Corner Set-Pieces

    private static void applyCornerSetPieces(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidFloorTheme theme,
            RaidModuleType moduleType,
            long cellSeed) {
        // Four quadrant outer-corner candidate clusters; start offset rotated deterministically.
        int[][][] cornerCandidates = {
            {{rx1 - 1, rz1 - 1}, {rx1 - 2, rz1 - 1}, {rx1 - 1, rz1 - 2}}, // SE
            {{rx0 + 1, rz0 + 1}, {rx0 + 1, rz0 + 2}, {rx0 + 2, rz0 + 2}, {rx0 + 3, rz0 + 2}}, // NW
            {{rx1 - 1, rz0 + 1}, {rx1 - 1, rz0 + 2}, {rx1 - 2, rz0 + 2}, {rx1 - 3, rz0 + 2}}, // NE
            {{rx0 + 1, rz1 - 1}, {rx0 + 1, rz1 - 2}, {rx0 + 2, rz1 - 2}, {rx0 + 3, rz1 - 2}} // SW
        };
        int startCorner = roll(mix64(cellSeed ^ CORNER_SALT), 4);
        int placedCorners = 0;
        for (int step = 0; step < 4 && placedCorners < 2; step++) {
            int[][] candidates = cornerCandidates[(startCorner + step) & 3];
            int primaryX = -1;
            int primaryZ = -1;
            for (int[] c : candidates) {
                if (isFreeCornerSpot(
                        materials, stride, rx0, rx1, rz0, rz1, mid, reserved, decorOccupied,
                        moduleType, c[0], c[1])) {
                    primaryX = c[0];
                    primaryZ = c[1];
                    break;
                }
            }
            if (primaryX < 0) {
                continue;
            }
            int companionX = -1;
            int companionZ = -1;
            for (int[] c : candidates) {
                if (c[0] == primaryX && c[1] == primaryZ) {
                    continue;
                }
                if (Math.abs(c[0] - primaryX) + Math.abs(c[1] - primaryZ) == 1
                        && isFreeCornerSpot(
                                materials, stride, rx0, rx1, rz0, rz1, mid, reserved,
                                decorOccupied, moduleType, c[0], c[1])) {
                    companionX = c[0];
                    companionZ = c[1];
                    break;
                }
            }

            long h = posHash(cellSeed, primaryX, 1, primaryZ, CORNER_SALT);
            String hubFacing = facingTowardHub(primaryX, primaryZ, mid);
            decorOccupied[primaryX][primaryZ] = true;
            if (companionX >= 0) {
                decorOccupied[companionX][companionZ] = true;
            }
            switch (theme) {
                case FACILITY -> {
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            1,
                            primaryZ,
                            Material.BARREL,
                            barrelSpec(hubFacing));
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            2,
                            primaryZ,
                            Material.LANTERN,
                            SPEC_LANTERN_STANDING);
                    if (companionX >= 0) {
                        set(
                                materials,
                                specs,
                                stride,
                                companionX,
                                1,
                                companionZ,
                                Material.WAXED_COPPER_BLOCK,
                                null);
                    }
                }
                case ARCHIVE -> {
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            1,
                            primaryZ,
                            Material.BOOKSHELF,
                            null);
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            2,
                            primaryZ,
                            Material.SOUL_LANTERN,
                            SPEC_SOUL_LANTERN_STANDING);
                    if (companionX >= 0) {
                        set(
                                materials,
                                specs,
                                stride,
                                companionX,
                                1,
                                companionZ,
                                Material.DARK_OAK_STAIRS,
                                stairsSpec(
                                        Material.DARK_OAK_STAIRS,
                                        facingTowardHub(companionX, companionZ, mid),
                                        "bottom"));
                    }
                }
                case VAULT_FORGE -> {
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            1,
                            primaryZ,
                            Material.GILDED_BLACKSTONE,
                            null);
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            2,
                            primaryZ,
                            Material.LANTERN,
                            SPEC_LANTERN_STANDING);
                    if (companionX >= 0) {
                        Material workBlock =
                                roll(h, 2) == 0 ? Material.CAULDRON : Material.SMITHING_TABLE;
                        set(
                                materials,
                                specs,
                                stride,
                                companionX,
                                1,
                                companionZ,
                                workBlock,
                                null);
                    }
                }
                case ABYSS_SANCTUM -> {
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            1,
                            primaryZ,
                            Material.CRYING_OBSIDIAN,
                            null);
                    set(
                            materials,
                            specs,
                            stride,
                            primaryX,
                            2,
                            primaryZ,
                            Material.SOUL_LANTERN,
                            SPEC_SOUL_LANTERN_STANDING);
                    if (companionX >= 0) {
                        Material abyssProp =
                                roll(h, 2) == 0 ? Material.AMETHYST_BLOCK : Material.SCULK;
                        set(
                                materials,
                                specs,
                                stride,
                                companionX,
                                1,
                                companionZ,
                                abyssProp,
                                null);
                    }
                }
            }
            placedCorners++;
        }
    }

    private static boolean isFreeCornerSpot(
            Material[] materials,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidModuleType moduleType,
            int lx,
            int lz) {
        if (lx <= rx0 || lx >= rx1 || lz <= rz0 || lz >= rz1) {
            return false;
        }
        if (reserved[lx][lz] || decorOccupied[lx][lz]) {
            return false;
        }
        if (isProtectedBossCenter(moduleType, lx, 1, lz, mid)) {
            return false;
        }
        return get(materials, stride, lx, 1, lz) == Material.AIR
                && get(materials, stride, lx, 2, lz) == Material.AIR;
    }

    // ============================================================ Shared Helpers & Guards

    private static void placeCardinalRingStairs(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidModuleType moduleType,
            int ly,
            Material stairs,
            boolean faceInward) {
        String w = faceInward ? "east" : "west";
        String e = faceInward ? "west" : "east";
        String n = faceInward ? "south" : "north";
        String s = faceInward ? "north" : "south";
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, moduleType, mid - 1, ly, mid, stairs,
                stairsSpec(stairs, w, "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, moduleType, mid + 1, ly, mid, stairs,
                stairsSpec(stairs, e, "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, moduleType, mid, ly, mid - 1, stairs,
                stairsSpec(stairs, n, "top"));
        setInteriorAirOnly(
                materials, specs, stride, interiorHeight, rx0, rx1, rz0, rz1, mid, connections,
                reserved, decorOccupied, moduleType, mid, ly, mid + 1, stairs,
                stairsSpec(stairs, s, "top"));
    }

    private static void setFloorSafe(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            int lx,
            int lz,
            Material material,
            String spec) {
        if (lx < rx0 || lx > rx1 || lz < rz0 || lz > rz1 || !isSolidSafe(material)) {
            return;
        }
        if (isConnectedSlotBoundary(lx, 0, lz, stride, mid, connections)) {
            return;
        }
        // Never overwrite the OBSIDIAN floor beneath a SEALED_LAVA or SEALED_MAGMA core.
        Material above = get(materials, stride, lx, 1, lz);
        if (above == Material.LAVA || above == Material.MAGMA_BLOCK) {
            return;
        }
        set(materials, specs, stride, lx, 0, lz, material, spec);
    }

    private static void setWallSafe(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            int lx,
            int ly,
            int lz,
            Material material,
            String spec) {
        if (lx < 0
                || lx >= stride
                || lz < 0
                || lz >= stride
                || ly < 1
                || ly > interiorHeight
                || !isSolidSafe(material)) {
            return;
        }
        if (isConnectedSlotBoundary(lx, ly, lz, stride, mid, connections)) {
            return;
        }
        if (isConnectedDoorOpening(lx, ly, lz, rx0, rx1, rz0, rz1, mid, doorTop, connections)) {
            return;
        }
        set(materials, specs, stride, lx, ly, lz, material, spec);
    }

    private static void setCeilingSafe(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            RaidModuleType moduleType,
            int lx,
            int lz,
            Material material,
            String spec) {
        if (lx < rx0 || lx > rx1 || lz < rz0 || lz > rz1 || !isSolidSafe(material)) {
            return;
        }
        if (moduleType == RaidModuleType.BOSS_ARENA && lx == mid && lz == mid) {
            return;
        }
        set(materials, specs, stride, lx, interiorHeight + 1, lz, material, spec);
    }

    private static void setInteriorAirOnly(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RaidModuleType moduleType,
            int lx,
            int ly,
            int lz,
            Material material,
            String spec) {
        if (lx <= rx0
                || lx >= rx1
                || lz <= rz0
                || lz >= rz1
                || ly < 1
                || ly > interiorHeight) {
            return;
        }
        if (isConnectedSlotBoundary(lx, ly, lz, stride, mid, connections)) {
            return;
        }
        if (isProtectedCenterShaft(lx, ly, lz, mid, interiorHeight)) {
            return;
        }
        if (isProtectedBossCenter(moduleType, lx, ly, lz, mid)) {
            return;
        }
        if (ly <= 3 && (reserved[lx][lz] || decorOccupied[lx][lz])) {
            return;
        }
        if (get(materials, stride, lx, ly, lz) != Material.AIR) {
            return;
        }
        set(materials, specs, stride, lx, ly, lz, material, spec);
    }

    private static boolean isConnectedSlotBoundary(
            int lx, int ly, int lz, int stride, int mid, Set<RaidDirection> connections) {
        if (ly > RaidRoomHeight.STUB_CEILING_LY) {
            return false;
        }
        if (connections.contains(RaidDirection.NORTH) && lz == 0 && Math.abs(lx - mid) <= 2) {
            return true;
        }
        if (connections.contains(RaidDirection.SOUTH)
                && lz == stride - 1
                && Math.abs(lx - mid) <= 2) {
            return true;
        }
        if (connections.contains(RaidDirection.WEST) && lx == 0 && Math.abs(lz - mid) <= 2) {
            return true;
        }
        if (connections.contains(RaidDirection.EAST)
                && lx == stride - 1
                && Math.abs(lz - mid) <= 2) {
            return true;
        }
        return false;
    }

    private static boolean isConnectedDoorOpening(
            int lx,
            int ly,
            int lz,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            int doorTop,
            Set<RaidDirection> connections) {
        if (ly < 1 || ly > doorTop) {
            return false;
        }
        if (connections.contains(RaidDirection.NORTH) && lz == rz0 && Math.abs(lx - mid) <= 1) {
            return true;
        }
        if (connections.contains(RaidDirection.SOUTH) && lz == rz1 && Math.abs(lx - mid) <= 1) {
            return true;
        }
        if (connections.contains(RaidDirection.WEST) && lx == rx0 && Math.abs(lz - mid) <= 1) {
            return true;
        }
        if (connections.contains(RaidDirection.EAST) && lx == rx1 && Math.abs(lz - mid) <= 1) {
            return true;
        }
        return false;
    }

    private static boolean isProtectedCenterShaft(
            int lx, int ly, int lz, int mid, int interiorHeight) {
        return lx == mid && lz == mid && ly >= 2 && ly <= interiorHeight;
    }

    private static boolean isProtectedBossCenter(
            RaidModuleType moduleType, int lx, int ly, int lz, int mid) {
        return moduleType == RaidModuleType.BOSS_ARENA
                && ly >= 1
                && ly <= 7
                && Math.abs(lx - mid) <= 2
                && Math.abs(lz - mid) <= 2;
    }

    private static boolean isP0(int lx, int lz, int mid) {
        return Math.abs(lx - mid) <= 1 || Math.abs(lz - mid) <= 1;
    }

    private static boolean isSolidSafe(Material material) {
        return material != null
                && material != Material.AIR
                && material != Material.CAVE_AIR
                && material != Material.VOID_AIR
                && material != Material.LAVA
                && material != Material.WATER
                && material != Material.MAGMA_BLOCK;
    }

    private static Material archStairs(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> Material.DEEPSLATE_TILE_STAIRS;
            case ARCHIVE -> Material.STONE_BRICK_STAIRS;
            case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICK_STAIRS;
            case ABYSS_SANCTUM -> Material.PURPUR_STAIRS;
        };
    }

    private static Material accentStairs(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> Material.WAXED_CUT_COPPER_STAIRS;
            case ARCHIVE -> Material.DARK_OAK_STAIRS;
            case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICK_STAIRS;
            case ABYSS_SANCTUM -> Material.PURPUR_STAIRS;
        };
    }

    private static Material archSlab(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> Material.DEEPSLATE_TILE_SLAB;
            case ARCHIVE -> Material.STONE_BRICK_SLAB;
            case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICK_SLAB;
            case ABYSS_SANCTUM -> Material.PURPUR_SLAB;
        };
    }

    private static String archSlabTopSpec(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> SPEC_DEEPSLATE_TILE_SLAB_TOP;
            case ARCHIVE -> SPEC_STONE_BRICK_SLAB_TOP;
            case VAULT_FORGE -> SPEC_BLACKSTONE_BRICK_SLAB_TOP;
            case ABYSS_SANCTUM -> SPEC_PURPUR_SLAB_TOP;
        };
    }

    private static Material accentSlab(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> Material.WAXED_CUT_COPPER_SLAB;
            case ARCHIVE -> Material.STONE_BRICK_SLAB;
            case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICK_SLAB;
            case ABYSS_SANCTUM -> Material.PURPUR_SLAB;
        };
    }

    private static String accentSlabTopSpec(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> SPEC_WAXED_CUT_COPPER_SLAB_TOP;
            case ARCHIVE -> SPEC_STONE_BRICK_SLAB_TOP;
            case VAULT_FORGE -> SPEC_BLACKSTONE_BRICK_SLAB_TOP;
            case ABYSS_SANCTUM -> SPEC_PURPUR_SLAB_TOP;
        };
    }

    private static Material beamMaterial(RaidFloorTheme theme) {
        return switch (theme) {
            case FACILITY -> Material.POLISHED_DEEPSLATE;
            case ARCHIVE -> Material.DARK_OAK_PLANKS;
            case VAULT_FORGE -> Material.POLISHED_BLACKSTONE_BRICKS;
            case ABYSS_SANCTUM -> Material.OBSIDIAN;
        };
    }

    private static String stairsSpec(Material stairs, String facing, String half) {
        return "minecraft:"
                + stairs.name().toLowerCase(Locale.ROOT)
                + "[facing="
                + facing
                + ",half="
                + half
                + "]";
    }

    private static String barrelSpec(String facing) {
        return "minecraft:barrel[facing=" + facing + ",open=false]";
    }

    private static String facingTowardHub(int lx, int lz, int mid) {
        int dx = mid - lx;
        int dz = mid - lz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? "east" : "west";
        }
        return dz >= 0 ? "south" : "north";
    }

    static long cellArchitectureSeed(long layoutSeed, RaidCell cell) {
        long h = layoutSeed ^ ARCH_SEED_SALT;
        h = mix64(h ^ (cell.floor() * 0x9E3779B97F4A7C15L));
        h = mix64(h ^ (cell.x() * 0xBF58476D1CE4E5B9L));
        h = mix64(h ^ (cell.z() * 0x94D049BB133111EBL));
        return h;
    }

    private static long posHash(long cellSeed, int lx, int ly, int lz, long salt) {
        long h = cellSeed ^ salt;
        h = mix64(h ^ (lx * 0xD1B54A32D192ED03L));
        h = mix64(h ^ (ly * 0x94D049BB133111EBL));
        h = mix64(h ^ (lz * 0xBF58476D1CE4E5B9L));
        return h;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static int roll(long hash, int bound) {
        return (int) Long.remainderUnsigned(hash, bound);
    }

    private static int index(int stride, int lx, int ly, int lz) {
        return (ly * stride + lx) * stride + lz;
    }

    private static void set(
            Material[] materials,
            String[] specs,
            int stride,
            int lx,
            int ly,
            int lz,
            Material material,
            String spec) {
        int idx = index(stride, lx, ly, lz);
        materials[idx] = material;
        specs[idx] = spec;
    }

    private static Material get(Material[] materials, int stride, int lx, int ly, int lz) {
        return materials[index(stride, lx, ly, lz)];
    }
}
