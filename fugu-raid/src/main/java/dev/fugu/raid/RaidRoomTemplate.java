package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.bukkit.Material;

/**
 * Pure-Java P5 themed room template and deterministic single-grid synthesizer.
 *
 * <p>Implements {@code B-130-P5-CATALOG.md} sections 1 and 2 without touching Bukkit runtime APIs
 * (only {@link Material} enum constants and ASCII {@code blockDataSpec} strings).
 */
public final class RaidRoomTemplate {
    private static final String SPEC_CHAIN_Y = "minecraft:iron_chain[axis=y]";
    private static final String SPEC_LANTERN_HANGING = "minecraft:lantern[hanging=true]";
    private static final String SPEC_LANTERN_STANDING = "minecraft:lantern[hanging=false]";
    private static final String SPEC_SOUL_LANTERN_HANGING = "minecraft:soul_lantern[hanging=true]";
    private static final String SPEC_REDSTONE_LAMP_LIT = "minecraft:redstone_lamp[lit=true]";
    private static final String SPEC_SLAB_CAP = "minecraft:polished_blackstone_brick_slab[type=top]";
    private static final String SPEC_LIFT_BUTTON =
            "minecraft:polished_blackstone_button[face=floor,facing=north]";

    private static final Set<Material> FORBIDDEN_MATERIALS =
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

    private final String id;
    private final String jaName;
    private final RaidFloorTheme theme;
    private final RaidModuleType moduleType;
    private final RaidLootTier lootTier;
    private final int chestCount;
    private final List<RaidMobArchetype> mobArchetypes;
    private final boolean elite;
    private final int weight;
    private final RoomStyle style;
    private final InteriorSpec interiorSpec;

    public RaidRoomTemplate(
            String id,
            String jaName,
            RaidFloorTheme theme,
            RaidModuleType moduleType,
            RaidLootTier lootTier,
            int chestCount,
            List<RaidMobArchetype> mobArchetypes,
            boolean elite,
            int weight,
            RoomStyle style,
            InteriorSpec interiorSpec) {
        this.id = requireNonBlank(id, "id");
        this.jaName = requireNonBlank(jaName, "jaName");
        this.theme = Objects.requireNonNull(theme, "theme");
        this.moduleType = Objects.requireNonNull(moduleType, "moduleType");
        this.lootTier = Objects.requireNonNull(lootTier, "lootTier");
        this.mobArchetypes = List.copyOf(Objects.requireNonNull(mobArchetypes, "mobArchetypes"));
        this.elite = elite;
        this.weight = weight;
        this.style = Objects.requireNonNull(style, "style");
        this.interiorSpec = Objects.requireNonNull(interiorSpec, "interiorSpec");
        this.chestCount = chestCount;

        if (weight <= 0) {
            throw new IllegalArgumentException("weight must be > 0 for " + id);
        }
        if (lootTier == RaidLootTier.NONE && chestCount != 0) {
            throw new IllegalArgumentException("NONE tier must have chestCount=0 for " + id);
        }
        if (lootTier.hasLoot() && (chestCount < 1 || chestCount > 3)) {
            throw new IllegalArgumentException("Loot tier must have chestCount in 1..3 for " + id);
        }
        if (this.mobArchetypes.size() > 3) {
            throw new IllegalArgumentException("mobSlots must be in 0..3 for " + id);
        }
        if (isSafeZone() && (!this.mobArchetypes.isEmpty() || elite)) {
            throw new IllegalArgumentException("Safe zone template must have 0 mobs for " + id);
        }
        if (elite) {
            if (this.mobArchetypes.isEmpty() || !this.mobArchetypes.get(0).elite()) {
                throw new IllegalArgumentException("Elite template must place elite at slot 0: " + id);
            }
            for (int i = 1; i < this.mobArchetypes.size(); i++) {
                if (this.mobArchetypes.get(i).elite()) {
                    throw new IllegalArgumentException("Only slot 0 may be elite: " + id);
                }
            }
            if (lootTier != RaidLootTier.TIER_4_ELITE_VAULT) {
                throw new IllegalArgumentException("Elite template must use TIER_4_ELITE_VAULT: " + id);
            }
        } else {
            for (RaidMobArchetype archetype : this.mobArchetypes) {
                if (archetype.elite()) {
                    throw new IllegalArgumentException("Non-elite template cannot contain elite mob: " + id);
                }
            }
            if (lootTier == RaidLootTier.TIER_4_ELITE_VAULT) {
                throw new IllegalArgumentException("TIER_4_ELITE_VAULT must set elite=true: " + id);
            }
        }
    }

    public String id() {
        return id;
    }

    public String jaName() {
        return jaName;
    }

    public RaidFloorTheme theme() {
        return theme;
    }

    public RaidModuleType moduleType() {
        return moduleType;
    }

    public RaidLootTier lootTier() {
        return lootTier;
    }

    public int chestCount() {
        return chestCount;
    }

    public int mobSlots() {
        return mobArchetypes.size();
    }

    public List<RaidMobArchetype> mobArchetypes() {
        return mobArchetypes;
    }

    public boolean elite() {
        return elite;
    }

    public boolean hasEliteGuard() {
        return elite;
    }

    public int weight() {
        return weight;
    }

    public RoomStyle style() {
        return style;
    }

    public InteriorSpec interiorSpec() {
        return interiorSpec;
    }

    public boolean isSafeZone() {
        return moduleType == RaidModuleType.ENTRANCE
                || moduleType == RaidModuleType.ELEVATOR
                || moduleType == RaidModuleType.EXIT
                || moduleType == RaidModuleType.SECONDARY_EXIT;
    }

    /** Synthesizes this room into a single-pass edit list plus chest and mob specifications. */
    public SynthesisResult synthesize(
            RaidCell cell,
            int cellStride,
            int roomWidth,
            int roomDepth,
            int originX,
            int floorY,
            int originZ,
            int interiorHeight,
            Set<RaidDirection> connections,
            long layoutSeed) {
        return synthesize(
                cell,
                cellStride,
                roomWidth,
                roomDepth,
                originX,
                floorY,
                originZ,
                interiorHeight,
                connections,
                layoutSeed,
                () -> false);
    }

    /** Synthesizes this room with cooperative cancellation checks. */
    public SynthesisResult synthesize(
            RaidCell cell,
            int cellStride,
            int roomWidth,
            int roomDepth,
            int originX,
            int floorY,
            int originZ,
            int interiorHeight,
            Set<RaidDirection> connections,
            long layoutSeed,
            BooleanSupplier checkCancelled) {
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(connections, "connections");
        Objects.requireNonNull(checkCancelled, "checkCancelled");
        if (roomWidth < RaidRoomSize.MIN_SIZE
                || roomWidth > RaidRoomSize.MAX_SIZE
                || roomDepth < RaidRoomSize.MIN_SIZE
                || roomDepth > RaidRoomSize.MAX_SIZE) {
            throw new IllegalArgumentException(
                    "roomWidth/roomDepth must be in 8..25: " + roomWidth + "x" + roomDepth);
        }
        if (cellStride < roomWidth || cellStride < roomDepth) {
            throw new IllegalArgumentException(
                    "cellStride (" + cellStride + ") must be >= roomWidth/roomDepth");
        }
        if (interiorHeight < 3) {
            throw new IllegalArgumentException("interiorHeight must be >= 3: " + interiorHeight);
        }
        checkAbort(checkCancelled);

        int ySpan = interiorHeight + 2;
        int totalVoxels = ySpan * cellStride * cellStride;
        Material[] materials = new Material[totalVoxels];
        String[] specs = new String[totalVoxels];
        Arrays.fill(materials, Material.AIR);

        int rx0 = (cellStride - roomWidth) / 2;
        int rx1 = rx0 + roomWidth - 1;
        int rz0 = (cellStride - roomDepth) / 2;
        int rz1 = rz0 + roomDepth - 1;
        int mid = cellStride / 2;
        int doorTop = Math.min(3, interiorHeight);

        QuadrantBounds nw = new QuadrantBounds(rx0 + 1, mid - 2, rz0 + 1, mid - 2);
        QuadrantBounds ne = new QuadrantBounds(mid + 2, rx1 - 1, rz0 + 1, mid - 2);
        QuadrantBounds sw = new QuadrantBounds(rx0 + 1, mid - 2, mid + 2, rz1 - 1);
        QuadrantBounds se = new QuadrantBounds(mid + 2, rx1 - 1, mid + 2, rz1 - 1);

        // Catalog section 1.3: outer corners C and inner corners I for NW, NE, SW.
        LocalPos[] chestAnchors = {
            new LocalPos(nw.loX, nw.loZ),
            new LocalPos(ne.hiX, ne.loZ),
            new LocalPos(sw.loX, sw.hiZ)
        };
        LocalPos[] mobAnchors = {
            new LocalPos(nw.hiX, nw.hiZ),
            new LocalPos(ne.loX, ne.hiZ),
            new LocalPos(sw.hiX, sw.loZ)
        };

        // Reservation mask (P0, perimeter/stubs, all 3 C/I anchors and their straight corridors).
        boolean[][] reserved = new boolean[cellStride][cellStride];
        boolean[][] decorOccupied = new boolean[cellStride][cellStride];
        markReservedGeometry(reserved, cellStride, rx0, rx1, rz0, rz1, mid, chestAnchors, mobAnchors);

        // 1. Floor, ceiling, and interior AIR shell.
        Material floorPattern =
                interiorSpec.floorPatternOverride() != null
                        ? interiorSpec.floorPatternOverride()
                        : style.floorPattern();
        for (int lx = rx0; lx <= rx1; lx++) {
            for (int lz = rz0; lz <= rz1; lz++) {
                Material floorMat;
                if (lx == rx0 || lx == rx1 || lz == rz0 || lz == rz1) {
                    floorMat = style.floorEdge();
                } else if (isP0(lx, lz, mid)) {
                    floorMat = style.floorPath();
                } else if (((lx + lz) % 6) == 0) {
                    floorMat = floorPattern;
                } else {
                    floorMat = style.floorBase();
                }
                set(materials, specs, cellStride, lx, 0, lz, floorMat, null);
                set(materials, specs, cellStride, lx, interiorHeight + 1, lz, style.ceiling(), null);
            }
        }

        // 2. Perimeter walls with TRIM (ly=1, interiorHeight), WALL (ly=2..interiorHeight-1), and PILLAR.
        for (int ly = 1; ly <= interiorHeight; ly++) {
            checkAbort(checkCancelled);
            Material defaultMat = (ly == 1 || ly == interiorHeight) ? style.wallTrim() : style.wall();
            for (int lx = rx0; lx <= rx1; lx++) {
                boolean northPillar =
                        !connections.contains(RaidDirection.NORTH)
                                && Math.abs(lx - mid) > 2
                                && ((lx - rx0) % 4) == 0;
                boolean southPillar =
                        !connections.contains(RaidDirection.SOUTH)
                                && Math.abs(lx - mid) > 2
                                && ((lx - rx0) % 4) == 0;
                set(
                        materials,
                        specs,
                        cellStride,
                        lx,
                        ly,
                        rz0,
                        northPillar ? style.wallPillar() : defaultMat,
                        null);
                set(
                        materials,
                        specs,
                        cellStride,
                        lx,
                        ly,
                        rz1,
                        southPillar ? style.wallPillar() : defaultMat,
                        null);
            }
            for (int lz = rz0; lz <= rz1; lz++) {
                boolean westPillar =
                        !connections.contains(RaidDirection.WEST)
                                && Math.abs(lz - mid) > 2
                                && ((lz - rz0) % 4) == 0;
                boolean eastPillar =
                        !connections.contains(RaidDirection.EAST)
                                && Math.abs(lz - mid) > 2
                                && ((lz - rz0) % 4) == 0;
                set(
                        materials,
                        specs,
                        cellStride,
                        rx0,
                        ly,
                        lz,
                        westPillar ? style.wallPillar() : defaultMat,
                        null);
                set(
                        materials,
                        specs,
                        cellStride,
                        rx1,
                        ly,
                        lz,
                        eastPillar ? style.wallPillar() : defaultMat,
                        null);
            }
        }

        // Optional chiseled non-door perimeter accent (ARCHIVE_ELEVATOR_VESTIBULE).
        if (interiorSpec.chiseledNonDoorPerimeter()) {
            applyChiseledNonDoorPerimeter(
                    materials, specs, cellStride, rx0, rx1, rz0, rz1, mid, connections);
        }

        // 3. Connected corridor stubs (width 5, 3x3 AIR opening, stub ceiling ly=4, room wall closed to ceiling).
        for (RaidDirection direction : RaidDirection.values()) {
            if (!connections.contains(direction)) {
                continue;
            }
            switch (direction) {
                case NORTH -> carveZStub(
                        materials, specs, cellStride, interiorHeight, doorTop, mid, 0, rz0, rz0, style);
                case SOUTH -> carveZStub(
                        materials,
                        specs,
                        cellStride,
                        interiorHeight,
                        doorTop,
                        mid,
                        rz1,
                        cellStride - 1,
                        rz1,
                        style);
                case WEST -> carveXStub(
                        materials, specs, cellStride, interiorHeight, doorTop, mid, 0, rx0, rx0, style);
                case EAST -> carveXStub(
                        materials,
                        specs,
                        cellStride,
                        interiorHeight,
                        doorTop,
                        mid,
                        rx1,
                        cellStride - 1,
                        rx1,
                        style);
            }
        }

        // 4. Decorations (strictly rejecting reserved zones).
        applyWallProps(
                materials,
                specs,
                cellStride,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                roomWidth,
                roomDepth,
                connections);
        applySeDisplay(materials, specs, cellStride, se, decorOccupied);
        applyQuadrantProps(
                materials,
                specs,
                cellStride,
                mid,
                nw,
                ne,
                sw,
                se,
                reserved,
                decorOccupied,
                interiorSpec.primaryProp(),
                interiorSpec.primaryPropQuadrants());
        applyQuadrantProps(
                materials,
                specs,
                cellStride,
                mid,
                nw,
                ne,
                sw,
                se,
                reserved,
                decorOccupied,
                interiorSpec.secondaryProp(),
                interiorSpec.secondaryPropQuadrants());
        if (moduleType == RaidModuleType.BOSS_ARENA) {
            applyBossArenaPillars(
                    materials,
                    specs,
                    cellStride,
                    interiorHeight,
                    rx0,
                    rx1,
                    rz0,
                    rz1,
                    mid,
                    reserved,
                    decorOccupied,
                    style);
        } else {
            applyLights(
                    materials,
                    specs,
                    cellStride,
                    interiorHeight,
                    nw,
                    ne,
                    sw,
                    se,
                    reserved,
                    decorOccupied);
        }
        if (interiorSpec.mossFreeFloor()) {
            applyMossFreeFloor(
                    materials, specs, cellStride, rx0, rx1, rz0, rz1, reserved, decorOccupied);
        }

        // 4.5 Architectural detail overhaul (B-159 Wave 1A).
        RaidRoomArchitecture.applyArchitecture(
                materials,
                specs,
                cellStride,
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
                style,
                interiorSpec,
                cell,
                layoutSeed);

        // 5. Chest & Mob specs.
        List<RaidChestSpec> chests = new ArrayList<>(chestCount);
        for (int i = 0; i < chestCount; i++) {
            LocalPos anchor = chestAnchors[i];
            // Leave AIR placeholder at (C.x, 1, C.z) for RaidBlockBatcher -> applyChest.
            set(materials, specs, cellStride, anchor.x, 1, anchor.z, Material.AIR, null);
            chests.add(
                    new RaidChestSpec(
                            originX + anchor.x,
                            floorY + 1,
                            originZ + anchor.z,
                            lootSeed(layoutSeed, cell, i),
                            cell,
                            i,
                            lootTier));
        }
        List<RaidMobSpec> mobs = new ArrayList<>(mobArchetypes.size());
        for (int i = 0; i < mobArchetypes.size(); i++) {
            LocalPos anchor = mobAnchors[i];
            mobs.add(
                    new RaidMobSpec(
                            originX + anchor.x,
                            floorY + 1,
                            originZ + anchor.z,
                            cell.floor(),
                            cell.x(),
                            cell.z(),
                            i,
                            mobArchetypes.get(i)));
        }

        // 6. Central detector / extraction anchor (P4/P5 contract).
        applyCenterDetector(materials, specs, cellStride, interiorHeight, mid);

        // 7. Strict safety assertions (Patrol P1-04): fail-closed, never hide failures with AIR.
        assertSafety(
                materials,
                specs,
                cellStride,
                interiorHeight,
                doorTop,
                rx0,
                rx1,
                rz0,
                rz1,
                mid,
                originX,
                floorY,
                originZ,
                connections,
                chestAnchors,
                mobAnchors,
                chests,
                mobs);

        // 8. Emit single-pass edits (exact 1 edit per voxel, <= S*S*(interiorHeight+2)).
        List<RaidBlockEdit> edits = new ArrayList<>(totalVoxels);
        for (int ly = 0; ly < ySpan; ly++) {
            checkAbort(checkCancelled);
            int worldY = floorY + ly;
            for (int lx = 0; lx < cellStride; lx++) {
                int worldX = originX + lx;
                int base = (ly * cellStride + lx) * cellStride;
                for (int lz = 0; lz < cellStride; lz++) {
                    int idx = base + lz;
                    edits.add(
                            new RaidBlockEdit(
                                    worldX, worldY, originZ + lz, materials[idx], specs[idx]));
                }
            }
        }
        checkAbort(checkCancelled);
        return new SynthesisResult(edits, chests, mobs);
    }

    private static void markReservedGeometry(
            boolean[][] reserved,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            LocalPos[] chestAnchors,
            LocalPos[] mobAnchors) {
        for (int lx = 0; lx < stride; lx++) {
            for (int lz = 0; lz < stride; lz++) {
                boolean outsideInterior = lx <= rx0 || lx >= rx1 || lz <= rz0 || lz >= rz1;
                if (outsideInterior || isP0(lx, lz, mid)) {
                    reserved[lx][lz] = true;
                }
            }
        }
        // Reserve all 3 C anchors and their straight x-corridors toward mid.
        int[] chestTargets = {mid - 2, mid + 2, mid - 2};
        for (int i = 0; i < chestAnchors.length; i++) {
            LocalPos c = chestAnchors[i];
            int xStart = Math.min(c.x, chestTargets[i]);
            int xEnd = Math.max(c.x, chestTargets[i]);
            for (int lx = xStart; lx <= xEnd; lx++) {
                reserved[lx][c.z] = true;
            }
        }
        // Reserve all 3 I anchors and their straight z-corridors toward mid.
        int[] mobTargets = {mid - 2, mid - 2, mid + 2};
        for (int i = 0; i < mobAnchors.length; i++) {
            LocalPos m = mobAnchors[i];
            int zStart = Math.min(m.z, mobTargets[i]);
            int zEnd = Math.max(m.z, mobTargets[i]);
            for (int lz = zStart; lz <= zEnd; lz++) {
                reserved[m.x][lz] = true;
            }
        }
    }

    private static void applyChiseledNonDoorPerimeter(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            Set<RaidDirection> connections) {
        if (!connections.contains(RaidDirection.NORTH)) {
            for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
                if (Math.abs(lx - mid) > 2) {
                    set(materials, specs, stride, lx, 1, rz0, Material.CHISELED_STONE_BRICKS, null);
                }
            }
        }
        if (!connections.contains(RaidDirection.SOUTH)) {
            for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
                if (Math.abs(lx - mid) > 2) {
                    set(materials, specs, stride, lx, 1, rz1, Material.CHISELED_STONE_BRICKS, null);
                }
            }
        }
        if (!connections.contains(RaidDirection.WEST)) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (Math.abs(lz - mid) > 2) {
                    set(materials, specs, stride, rx0, 1, lz, Material.CHISELED_STONE_BRICKS, null);
                }
            }
        }
        if (!connections.contains(RaidDirection.EAST)) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (Math.abs(lz - mid) > 2) {
                    set(materials, specs, stride, rx1, 1, lz, Material.CHISELED_STONE_BRICKS, null);
                }
            }
        }
    }

    private static void carveZStub(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int mid,
            int zStart,
            int zEnd,
            int roomBoundaryZ,
            RoomStyle style) {
        int stubCeilingY = Math.min(interiorHeight + 1, RaidRoomHeight.STUB_CEILING_LY);
        for (int lz = zStart; lz <= zEnd; lz++) {
            boolean isRoomWall = lz == roomBoundaryZ;
            for (int offset = -2; offset <= 2; offset++) {
                int lx = mid + offset;
                boolean sideWall = offset == -2 || offset == 2;
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        0,
                        lz,
                        sideWall ? style.floorBase() : style.floorPath(),
                        null);
                if (isRoomWall) {
                    set(materials, specs, stride, lx, interiorHeight + 1, lz, style.ceiling(), null);
                    for (int ly = 1; ly <= interiorHeight; ly++) {
                        Material mat;
                        if (!sideWall && ly <= doorTop) {
                            mat = Material.AIR;
                        } else if (ly == interiorHeight) {
                            mat = style.wallTrim();
                        } else {
                            mat = style.wall();
                        }
                        set(materials, specs, stride, lx, ly, lz, mat, null);
                    }
                } else {
                    for (int ly = 1; ly < stubCeilingY; ly++) {
                        Material wallOrAir = sideWall ? style.wall() : Material.AIR;
                        set(materials, specs, stride, lx, ly, lz, wallOrAir, null);
                    }
                    set(materials, specs, stride, lx, stubCeilingY, lz, style.ceiling(), null);
                    for (int ly = stubCeilingY + 1; ly <= interiorHeight + 1; ly++) {
                        set(materials, specs, stride, lx, ly, lz, Material.AIR, null);
                    }
                }
            }
        }
    }

    private static void carveXStub(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int doorTop,
            int mid,
            int xStart,
            int xEnd,
            int roomBoundaryX,
            RoomStyle style) {
        int stubCeilingY = Math.min(interiorHeight + 1, RaidRoomHeight.STUB_CEILING_LY);
        for (int lx = xStart; lx <= xEnd; lx++) {
            boolean isRoomWall = lx == roomBoundaryX;
            for (int offset = -2; offset <= 2; offset++) {
                int lz = mid + offset;
                boolean sideWall = offset == -2 || offset == 2;
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        0,
                        lz,
                        sideWall ? style.floorBase() : style.floorPath(),
                        null);
                if (isRoomWall) {
                    set(materials, specs, stride, lx, interiorHeight + 1, lz, style.ceiling(), null);
                    for (int ly = 1; ly <= interiorHeight; ly++) {
                        Material mat;
                        if (!sideWall && ly <= doorTop) {
                            mat = Material.AIR;
                        } else if (ly == interiorHeight) {
                            mat = style.wallTrim();
                        } else {
                            mat = style.wall();
                        }
                        set(materials, specs, stride, lx, ly, lz, mat, null);
                    }
                } else {
                    for (int ly = 1; ly < stubCeilingY; ly++) {
                        Material wallOrAir = sideWall ? style.wall() : Material.AIR;
                        set(materials, specs, stride, lx, ly, lz, wallOrAir, null);
                    }
                    set(materials, specs, stride, lx, stubCeilingY, lz, style.ceiling(), null);
                    for (int ly = stubCeilingY + 1; ly <= interiorHeight + 1; ly++) {
                        set(materials, specs, stride, lx, ly, lz, Material.AIR, null);
                    }
                }
            }
        }
    }

    private void applyWallProps(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            int roomWidth,
            int roomDepth,
            Set<RaidDirection> connections) {
        WallProp prop = interiorSpec.wallProp();
        if (prop == WallProp.NONE || interiorSpec.maxWallFaces() <= 0) {
            return;
        }
        List<RaidDirection> faces = selectWallFaces(connections);
        int slotCounter = 0;
        int barrelStacksPlaced = 0;
        int maxBarrelStacks =
                interiorSpec.smallRoomMaxTwoBarrels() && (roomWidth <= 9 || roomDepth <= 9)
                        ? 1
                        : Integer.MAX_VALUE;
        for (RaidDirection face : faces) {
            String inwardFacing = inwardFacing(face);
            boolean horizontal = face == RaidDirection.NORTH || face == RaidDirection.SOUTH;
            int r0 = horizontal ? rx0 : rz0;
            int r1 = horizontal ? rx1 : rz1;
            for (int t = r0 + 2; t <= r1 - 2; t += 4) {
                if (Math.abs(t - mid) <= 2) {
                    continue;
                }
                if (prop == WallProp.BARREL_WALL && barrelStacksPlaced >= maxBarrelStacks) {
                    return;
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
                placeWallPropAt(materials, specs, stride, lx, lz, prop, inwardFacing, slotCounter);
                slotCounter++;
                if (prop == WallProp.BARREL_WALL) {
                    barrelStacksPlaced++;
                }
            }
        }
    }

    private List<RaidDirection> selectWallFaces(Set<RaidDirection> connections) {
        List<RaidDirection> nonDoor = new ArrayList<>(4);
        for (RaidDirection dir : List.of(RaidDirection.NORTH, RaidDirection.SOUTH, RaidDirection.WEST, RaidDirection.EAST)) {
            if (!connections.contains(dir)) {
                nonDoor.add(dir);
            }
        }
        int limit = Math.min(interiorSpec.maxWallFaces(), nonDoor.size());
        if (limit <= 0) {
            return List.of();
        }
        if (interiorSpec.preferOppositeWalls() && limit >= 2) {
            if (nonDoor.contains(RaidDirection.NORTH) && nonDoor.contains(RaidDirection.SOUTH)) {
                return List.of(RaidDirection.NORTH, RaidDirection.SOUTH);
            }
            if (nonDoor.contains(RaidDirection.WEST) && nonDoor.contains(RaidDirection.EAST)) {
                return List.of(RaidDirection.WEST, RaidDirection.EAST);
            }
        }
        return nonDoor.subList(0, limit);
    }

    private static void placeWallPropAt(
            Material[] materials,
            String[] specs,
            int stride,
            int lx,
            int lz,
            WallProp prop,
            String inwardFacing,
            int slotIndex) {
        switch (prop) {
            case BOOK_WALL -> {
                set(materials, specs, stride, lx, 1, lz, Material.BOOKSHELF, null);
                set(materials, specs, stride, lx, 2, lz, Material.BOOKSHELF, null);
            }
            case BARREL_WALL -> {
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        1,
                        lz,
                        Material.BARREL,
                        "minecraft:barrel[facing=" + inwardFacing + ",open=false]");
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        2,
                        lz,
                        Material.BARREL,
                        "minecraft:barrel[facing=up,open=false]");
            }
            case POWER_POST_WALL -> {
                set(materials, specs, stride, lx, 1, lz, Material.COPPER_BLOCK, null);
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        2,
                        lz,
                        Material.REDSTONE_LAMP,
                        SPEC_REDSTONE_LAMP_LIT);
            }
            case FURNACE_WALL -> {
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        1,
                        lz,
                        Material.BLAST_FURNACE,
                        "minecraft:blast_furnace[facing=" + inwardFacing + ",lit=true]");
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        2,
                        lz,
                        Material.POLISHED_BLACKSTONE_BRICK_SLAB,
                        SPEC_SLAB_CAP);
            }
            case SMOKER_WALL -> {
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        1,
                        lz,
                        Material.SMOKER,
                        "minecraft:smoker[facing=" + inwardFacing + ",lit=true]");
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        2,
                        lz,
                        Material.POLISHED_BLACKSTONE_BRICK_SLAB,
                        SPEC_SLAB_CAP);
            }
            case FURNACE_SMOKER_ALT -> {
                if ((slotIndex & 1) == 0) {
                    set(
                            materials,
                            specs,
                            stride,
                            lx,
                            1,
                            lz,
                            Material.BLAST_FURNACE,
                            "minecraft:blast_furnace[facing=" + inwardFacing + ",lit=true]");
                } else {
                    set(
                            materials,
                            specs,
                            stride,
                            lx,
                            1,
                            lz,
                            Material.SMOKER,
                            "minecraft:smoker[facing=" + inwardFacing + ",lit=true]");
                }
                set(
                        materials,
                        specs,
                        stride,
                        lx,
                        2,
                        lz,
                        Material.POLISHED_BLACKSTONE_BRICK_SLAB,
                        SPEC_SLAB_CAP);
            }
            case IRON_SCREEN -> {
                set(materials, specs, stride, lx, 2, lz, Material.IRON_BARS, null);
                set(materials, specs, stride, lx, 3, lz, Material.IRON_BARS, null);
            }
            case GILDED_POST_WALL -> {
                set(materials, specs, stride, lx, 1, lz, Material.GILDED_BLACKSTONE, null);
                set(materials, specs, stride, lx, 2, lz, Material.GOLD_BLOCK, null);
                set(materials, specs, stride, lx, 3, lz, Material.GILDED_BLACKSTONE, null);
            }
            case WATER_MEMORY -> {
                set(materials, specs, stride, lx, 1, lz, Material.PRISMARINE, null);
                set(materials, specs, stride, lx, 2, lz, Material.CYAN_STAINED_GLASS, null);
            }
            case AMETHYST_POST_WALL -> {
                set(materials, specs, stride, lx, 1, lz, Material.CRYING_OBSIDIAN, null);
                set(materials, specs, stride, lx, 2, lz, Material.AMETHYST_BLOCK, null);
                set(materials, specs, stride, lx, 3, lz, Material.CRYING_OBSIDIAN, null);
            }
            case NONE -> {}
        }
    }

    private void applySeDisplay(
            Material[] materials,
            String[] specs,
            int stride,
            QuadrantBounds se,
            boolean[][] decorOccupied) {
        SeDisplay display = interiorSpec.seDisplay();
        if (display == SeDisplay.NONE) {
            return;
        }
        boolean hasThreeByThree = se.width() >= 3 && se.depth() >= 3;
        int cx = (se.loX + se.hiX) / 2;
        int cz = (se.loZ + se.hiZ) / 2;
        switch (display) {
            case POWER_POST -> {
                set(materials, specs, stride, se.loX, 1, se.loZ, Material.COPPER_BLOCK, null);
                set(
                        materials,
                        specs,
                        stride,
                        se.loX,
                        2,
                        se.loZ,
                        Material.REDSTONE_LAMP,
                        SPEC_REDSTONE_LAMP_LIT);
                decorOccupied[se.loX][se.loZ] = true;
            }
            case STONE_ALTAR -> {
                set(materials, specs, stride, se.loX, 1, se.loZ, Material.CHISELED_STONE_BRICKS, null);
                decorOccupied[se.loX][se.loZ] = true;
            }
            case ROYAL_DAIS -> {
                if (hasThreeByThree) {
                    placeDais(materials, specs, stride, cx, cz, Material.GOLD_BLOCK, decorOccupied);
                } else {
                    set(materials, specs, stride, se.loX, 1, se.loZ, Material.GILDED_BLACKSTONE, null);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case QUARTZ_DAIS -> {
                if (hasThreeByThree) {
                    placeDais(
                            materials,
                            specs,
                            stride,
                            cx,
                            cz,
                            Material.CHISELED_QUARTZ_BLOCK,
                            decorOccupied);
                } else {
                    set(
                            materials,
                            specs,
                            stride,
                            se.loX,
                            1,
                            se.loZ,
                            Material.CHISELED_QUARTZ_BLOCK,
                            null);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case SEALED_LAVA -> {
                if (hasThreeByThree) {
                    placeSixSidedSealedCore(
                            materials,
                            specs,
                            stride,
                            cx,
                            cz,
                            Material.LAVA,
                            Material.OBSIDIAN,
                            decorOccupied);
                } else {
                    // Safe fallback: NO lava when 3x3 containment is unavailable.
                    set(
                            materials,
                            specs,
                            stride,
                            se.loX,
                            1,
                            se.loZ,
                            Material.REDSTONE_LAMP,
                            SPEC_REDSTONE_LAMP_LIT);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case SEALED_MAGMA -> {
                if (hasThreeByThree) {
                    placeSixSidedSealedCore(
                            materials,
                            specs,
                            stride,
                            cx,
                            cz,
                            Material.MAGMA_BLOCK,
                            Material.OBSIDIAN,
                            decorOccupied);
                } else {
                    // Safe fallback: NO exposed magma when 3x3 containment is unavailable.
                    set(materials, specs, stride, se.loX, 1, se.loZ, Material.GILDED_BLACKSTONE, null);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case WATER_CISTERN_MODEL -> {
                if (hasThreeByThree) {
                    placeSixSidedSealedCore(
                            materials,
                            specs,
                            stride,
                            cx,
                            cz,
                            Material.PRISMARINE,
                            Material.DARK_PRISMARINE,
                            decorOccupied);
                } else {
                    set(materials, specs, stride, se.loX, 1, se.loZ, Material.PRISMARINE, null);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case ABYSS_DAIS -> {
                if (hasThreeByThree) {
                    placeDais(materials, specs, stride, cx, cz, Material.AMETHYST_BLOCK, decorOccupied);
                } else {
                    set(materials, specs, stride, se.loX, 1, se.loZ, Material.CRYING_OBSIDIAN, null);
                    decorOccupied[se.loX][se.loZ] = true;
                }
            }
            case NONE -> {}
        }
    }

    private static void placeDais(
            Material[] materials,
            String[] specs,
            int stride,
            int cx,
            int cz,
            Material centerMaterial,
            boolean[][] decorOccupied) {
        set(materials, specs, stride, cx, 1, cz, centerMaterial, null);
        set(materials, specs, stride, cx, 2, cz, Material.LANTERN, SPEC_LANTERN_STANDING);
        set(
                materials,
                specs,
                stride,
                cx,
                1,
                cz - 1,
                Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                "minecraft:polished_blackstone_brick_stairs[facing=south,half=top]");
        set(
                materials,
                specs,
                stride,
                cx,
                1,
                cz + 1,
                Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                "minecraft:polished_blackstone_brick_stairs[facing=north,half=top]");
        set(
                materials,
                specs,
                stride,
                cx - 1,
                1,
                cz,
                Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                "minecraft:polished_blackstone_brick_stairs[facing=east,half=top]");
        set(
                materials,
                specs,
                stride,
                cx + 1,
                1,
                cz,
                Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                "minecraft:polished_blackstone_brick_stairs[facing=west,half=top]");
        decorOccupied[cx][cz] = true;
        decorOccupied[cx][cz - 1] = true;
        decorOccupied[cx][cz + 1] = true;
        decorOccupied[cx - 1][cz] = true;
        decorOccupied[cx + 1][cz] = true;
    }

    private static void placeSixSidedSealedCore(
            Material[] materials,
            String[] specs,
            int stride,
            int cx,
            int cz,
            Material coreMaterial,
            Material baseMaterial,
            boolean[][] decorOccupied) {
        set(materials, specs, stride, cx, 0, cz, baseMaterial, null);
        set(materials, specs, stride, cx, 1, cz, coreMaterial, null);
        set(materials, specs, stride, cx, 2, cz, Material.GLASS, null);
        set(materials, specs, stride, cx, 1, cz - 1, Material.GLASS, null);
        set(materials, specs, stride, cx, 1, cz + 1, Material.GLASS, null);
        set(materials, specs, stride, cx - 1, 1, cz, Material.GLASS, null);
        set(materials, specs, stride, cx + 1, 1, cz, Material.GLASS, null);
        decorOccupied[cx][cz] = true;
        decorOccupied[cx][cz - 1] = true;
        decorOccupied[cx][cz + 1] = true;
        decorOccupied[cx - 1][cz] = true;
        decorOccupied[cx + 1][cz] = true;
    }

    private static void applyQuadrantProps(
            Material[] materials,
            String[] specs,
            int stride,
            int mid,
            QuadrantBounds nw,
            QuadrantBounds ne,
            QuadrantBounds sw,
            QuadrantBounds se,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            QuadrantProp prop,
            List<Quadrant> targetQuadrants) {
        if (prop == QuadrantProp.NONE || targetQuadrants.isEmpty()) {
            return;
        }
        for (Quadrant quadrant : targetQuadrants) {
            QuadrantBounds bounds = boundsFor(quadrant, nw, ne, sw, se);
            LocalPos spot = findFreeCell(bounds, reserved, decorOccupied);
            if (spot == null) {
                continue;
            }
            decorOccupied[spot.x][spot.z] = true;
            String facing = facingTowardHub(spot.x, spot.z, mid);
            switch (prop) {
                case BENCH -> set(
                        materials,
                        specs,
                        stride,
                        spot.x,
                        1,
                        spot.z,
                        Material.DEEPSLATE_BRICK_STAIRS,
                        "minecraft:deepslate_brick_stairs[facing=" + facing + ",half=top]");
                case BLACK_BENCH -> set(
                        materials,
                        specs,
                        stride,
                        spot.x,
                        1,
                        spot.z,
                        Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
                        "minecraft:polished_blackstone_brick_stairs[facing="
                                + facing
                                + ",half=top]");
                case POWER_POST -> {
                    set(materials, specs, stride, spot.x, 1, spot.z, Material.COPPER_BLOCK, null);
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            2,
                            spot.z,
                            Material.REDSTONE_LAMP,
                            SPEC_REDSTONE_LAMP_LIT);
                }
                case GILDED_POST -> {
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            1,
                            spot.z,
                            Material.GILDED_BLACKSTONE,
                            null);
                    set(materials, specs, stride, spot.x, 2, spot.z, Material.GOLD_BLOCK, null);
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            3,
                            spot.z,
                            Material.GILDED_BLACKSTONE,
                            null);
                }
                case QUARTZ_PILLAR -> {
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            1,
                            spot.z,
                            Material.CHISELED_QUARTZ_BLOCK,
                            null);
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            2,
                            spot.z,
                            Material.CHISELED_QUARTZ_BLOCK,
                            null);
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            3,
                            spot.z,
                            Material.CHISELED_QUARTZ_BLOCK,
                            null);
                }
                case IRON_BARS_SCREEN -> {
                    set(materials, specs, stride, spot.x, 2, spot.z, Material.IRON_BARS, null);
                    set(materials, specs, stride, spot.x, 3, spot.z, Material.IRON_BARS, null);
                }
                case ABYSS_POST -> {
                    set(materials, specs, stride, spot.x, 1, spot.z, Material.CRYING_OBSIDIAN, null);
                    set(materials, specs, stride, spot.x, 2, spot.z, Material.AMETHYST_BLOCK, null);
                    set(materials, specs, stride, spot.x, 3, spot.z, Material.CRYING_OBSIDIAN, null);
                }
                case NONE -> {}
            }
        }
    }

    private void applyLights(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            QuadrantBounds nw,
            QuadrantBounds ne,
            QuadrantBounds sw,
            QuadrantBounds se,
            boolean[][] reserved,
            boolean[][] decorOccupied) {
        QuadrantBounds[] quadrants = {nw, ne, sw, se};
        LightMode mode = interiorSpec.lightMode();
        for (QuadrantBounds bounds : quadrants) {
            if (mode == LightMode.CEILING_SEA_LANTERN || interiorHeight < 4) {
                int cx = (bounds.loX + bounds.hiX) / 2;
                int cz = (bounds.loZ + bounds.hiZ) / 2;
                Material ceilingLight =
                        mode == LightMode.CEILING_SEA_LANTERN
                                ? Material.SEA_LANTERN
                                : style.ceilingFallbackLamp();
                String ceilingSpec =
                        mode == LightMode.CEILING_SEA_LANTERN
                                ? null
                                : style.ceilingFallbackLampSpec();
                set(materials, specs, stride, cx, interiorHeight + 1, cz, ceilingLight, ceilingSpec);
                continue;
            }
            LocalPos spot = findFreeCell(bounds, reserved, decorOccupied);
            if (spot != null) {
                decorOccupied[spot.x][spot.z] = true;
                set(
                        materials,
                        specs,
                        stride,
                        spot.x,
                        interiorHeight,
                        spot.z,
                        Material.IRON_CHAIN,
                        SPEC_CHAIN_Y);
                if (mode == LightMode.LIGHT_S) {
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            interiorHeight - 1,
                            spot.z,
                            Material.SOUL_LANTERN,
                            SPEC_SOUL_LANTERN_HANGING);
                } else {
                    set(
                            materials,
                            specs,
                            stride,
                            spot.x,
                            interiorHeight - 1,
                            spot.z,
                            Material.LANTERN,
                            SPEC_LANTERN_HANGING);
                }
            } else {
                // No free decor cell in quadrant: replace ceiling block with solid lamp.
                int cx = (bounds.loX + bounds.hiX) / 2;
                int cz = (bounds.loZ + bounds.hiZ) / 2;
                set(
                        materials,
                        specs,
                        stride,
                        cx,
                        interiorHeight + 1,
                        cz,
                        style.ceilingFallbackLamp(),
                        style.ceilingFallbackLampSpec());
            }
        }
    }

    private static void applyMossFreeFloor(
            Material[] materials,
            String[] specs,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            boolean[][] reserved,
            boolean[][] decorOccupied) {
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (!reserved[lx][lz] && !decorOccupied[lx][lz]) {
                    set(materials, specs, stride, lx, 0, lz, Material.MOSSY_STONE_BRICKS, null);
                }
            }
        }
    }

    private void applyCenterDetector(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int mid) {
        if (moduleType == RaidModuleType.EXIT) {
            set(materials, specs, stride, mid, 1, mid, Material.LODESTONE, null);
            set(materials, specs, stride, mid - 1, 0, mid, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid + 1, 0, mid, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid, 0, mid - 1, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid, 0, mid + 1, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid, interiorHeight + 1, mid, Material.SEA_LANTERN, null);
            for (int ly = 2; ly <= interiorHeight; ly++) {
                set(materials, specs, stride, mid, ly, mid, Material.AIR, null);
            }
        } else if (moduleType == RaidModuleType.SECONDARY_EXIT) {
            set(materials, specs, stride, mid, 1, mid, Material.LODESTONE, null);
            set(materials, specs, stride, mid - 1, 0, mid, Material.EMERALD_BLOCK, null);
            set(materials, specs, stride, mid + 1, 0, mid, Material.EMERALD_BLOCK, null);
            set(materials, specs, stride, mid, 0, mid - 1, Material.EMERALD_BLOCK, null);
            set(materials, specs, stride, mid, 0, mid + 1, Material.EMERALD_BLOCK, null);
            set(
                    materials,
                    specs,
                    stride,
                    mid,
                    interiorHeight + 1,
                    mid,
                    Material.EMERALD_BLOCK,
                    null);
            for (int ly = 2; ly <= interiorHeight; ly++) {
                set(materials, specs, stride, mid, ly, mid, Material.AIR, null);
            }
        } else if (moduleType == RaidModuleType.ELEVATOR) {
            set(materials, specs, stride, mid, 0, mid, Material.COPPER_BLOCK, null);
            set(materials, specs, stride, mid - 1, 0, mid, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid + 1, 0, mid, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid, 0, mid - 1, Material.SEA_LANTERN, null);
            set(materials, specs, stride, mid, 0, mid + 1, Material.SEA_LANTERN, null);
            set(
                    materials,
                    specs,
                    stride,
                    mid,
                    1,
                    mid,
                    Material.POLISHED_BLACKSTONE_BUTTON,
                    SPEC_LIFT_BUTTON);
            for (int ly = 2; ly <= interiorHeight; ly++) {
                set(materials, specs, stride, mid, ly, mid, Material.AIR, null);
            }
        }
    }

    private void assertSafety(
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
            int originX,
            int floorY,
            int originZ,
            Set<RaidDirection> connections,
            LocalPos[] chestAnchors,
            LocalPos[] mobAnchors,
            List<RaidChestSpec> chests,
            List<RaidMobSpec> mobs) {
        // 1. P0 passability inside room interior.
        for (int lx = rx0 + 1; lx <= rx1 - 1; lx++) {
            for (int lz = rz0 + 1; lz <= rz1 - 1; lz++) {
                if (!isP0(lx, lz, mid)) {
                    continue;
                }
                assertSolidFloor(materials, stride, lx, lz, "P0");
                Material at1 = get(materials, stride, lx, 1, lz);
                if (lx == mid && lz == mid && (moduleType == RaidModuleType.EXIT || moduleType == RaidModuleType.SECONDARY_EXIT)) {
                    if (at1 != Material.LODESTONE) {
                        throw fail("Expected LODESTONE at exit center (" + lx + ",1," + lz + ") but got " + at1);
                    }
                } else if (lx == mid && lz == mid && moduleType == RaidModuleType.ELEVATOR) {
                    if (get(materials, stride, lx, 0, lz) != Material.COPPER_BLOCK) {
                        throw fail("Expected COPPER_BLOCK at elevator floor (" + lx + ",0," + lz + ")");
                    }
                    if (at1 != Material.POLISHED_BLACKSTONE_BUTTON) {
                        throw fail("Expected POLISHED_BLACKSTONE_BUTTON at elevator center (" + lx + ",1," + lz + ") but got " + at1);
                    }
                } else if (at1 != Material.AIR) {
                    throw fail("P0 obstructed at (" + lx + ",1," + lz + "): " + at1);
                }
                for (int ly = 2; ly <= 3; ly++) {
                    Material above = get(materials, stride, lx, ly, lz);
                    if (above != Material.AIR) {
                        throw fail("P0 headroom obstructed at (" + lx + "," + ly + "," + lz + "): " + above);
                    }
                }
            }
        }

        // 2. Door 3x3 & stub verification for connected sides; closed walls for non-connected sides.
        for (RaidDirection direction : RaidDirection.values()) {
            if (connections.contains(direction)) {
                assertConnectedStub(materials, stride, interiorHeight, doorTop, rx0, rx1, rz0, rz1, mid, direction);
            } else {
                assertClosedWall(materials, stride, interiorHeight, rx0, rx1, rz0, rz1, direction);
            }
        }

        // 3. All reserved chest anchors + straight x-corridors & emitted chest specs.
        if (chests.size() != chestCount) {
            throw fail("Chest spec count mismatch: expected " + chestCount + " got " + chests.size());
        }
        int[] chestTargets = {mid - 2, mid + 2, mid - 2};
        for (int i = 0; i < chestAnchors.length; i++) {
            LocalPos c = chestAnchors[i];
            int xStart = Math.min(c.x, chestTargets[i]);
            int xEnd = Math.max(c.x, chestTargets[i]);
            for (int lx = xStart; lx <= xEnd; lx++) {
                assertSolidFloor(materials, stride, lx, c.z, "chest corridor");
                for (int ly = 1; ly <= 3; ly++) {
                    Material m = get(materials, stride, lx, ly, c.z);
                    if (m != Material.AIR) {
                        throw fail("Chest anchor/corridor obstructed at (" + lx + "," + ly + "," + c.z + "): " + m);
                    }
                }
            }
        }
        for (RaidChestSpec chest : chests) {
            int lx = chest.x() - originX;
            int ly = chest.y() - floorY;
            int lz = chest.z() - originZ;
            if (ly != 1 || lx <= rx0 || lx >= rx1 || lz <= rz0 || lz >= rz1) {
                throw fail("Chest spec out of interior bounds: " + chest);
            }
            assertSolidFloor(materials, stride, lx, lz, "chest");
            if (get(materials, stride, lx, 1, lz) != Material.AIR
                    || get(materials, stride, lx, 2, lz) != Material.AIR
                    || get(materials, stride, lx, 3, lz) != Material.AIR) {
                throw fail("Chest space or headroom obstructed at (" + lx + "," + lz + ")");
            }
        }

        // 4. Safe-zone 0 mob invariant, reserved mob anchors + z-corridors, and emitted mob specs.
        if (isSafeZone() && !mobs.isEmpty()) {
            throw fail("Safe zone " + moduleType + " must emit 0 mobs, got " + mobs.size());
        }
        if (mobs.size() != mobArchetypes.size()) {
            throw fail("Mob spec count mismatch: expected " + mobArchetypes.size() + " got " + mobs.size());
        }
        int[] mobTargets = {mid - 2, mid - 2, mid + 2};
        for (int i = 0; i < mobAnchors.length; i++) {
            LocalPos m = mobAnchors[i];
            int zStart = Math.min(m.z, mobTargets[i]);
            int zEnd = Math.max(m.z, mobTargets[i]);
            for (int lz = zStart; lz <= zEnd; lz++) {
                assertSolidFloor(materials, stride, m.x, lz, "mob corridor");
                for (int ly = 1; ly <= 3; ly++) {
                    Material mat = get(materials, stride, m.x, ly, lz);
                    if (mat != Material.AIR) {
                        throw fail("Mob anchor/corridor obstructed at (" + m.x + "," + ly + "," + lz + "): " + mat);
                    }
                }
            }
        }
        for (RaidMobSpec mob : mobs) {
            int lx = mob.x() - originX;
            int ly = mob.y() - floorY;
            int lz = mob.z() - originZ;
            if (ly != 1 || lx <= rx0 || lx >= rx1 || lz <= rz0 || lz >= rz1) {
                throw fail("Mob spec out of interior bounds: " + mob);
            }
            assertSolidFloor(materials, stride, lx, lz, "mob");
            for (int checkY = 1; checkY <= 3; checkY++) {
                Material mat = get(materials, stride, lx, checkY, lz);
                if (mat != Material.AIR) {
                    throw fail("Mob headroom obstructed at (" + lx + "," + checkY + "," + lz + "): " + mat);
                }
            }
            for (RaidChestSpec chest : chests) {
                if (chest.x() == mob.x() && chest.z() == mob.z()) {
                    throw fail("Mob overlaps chest at (" + lx + "," + lz + ")");
                }
            }
        }

        // 5. Full-grid scan: SEALED_LAVA / SEALED_MAGMA six-sided containment, forbidden materials, and blockDataSpec <-> Material consistency.
        int ySpan = interiorHeight + 2;
        for (int ly = 0; ly < ySpan; ly++) {
            for (int lx = 0; lx < stride; lx++) {
                for (int lz = 0; lz < stride; lz++) {
                    int idx = index(stride, lx, ly, lz);
                    Material mat = materials[idx];
                    String spec = specs[idx];
                    if (mat == null) {
                        throw fail("Null material at (" + lx + "," + ly + "," + lz + ")");
                    }
                    if (FORBIDDEN_MATERIALS.contains(mat)) {
                        throw fail("Forbidden material " + mat + " at (" + lx + "," + ly + "," + lz + ")");
                    }
                    if (mat == Material.LAVA || mat == Material.MAGMA_BLOCK) {
                        assertSixSidedSealed(materials, stride, rx0, rx1, rz0, rz1, lx, ly, lz, mat);
                    }
                    if (spec != null) {
                        assertSpecMatchesMaterial(mat, spec, lx, ly, lz);
                    }
                }
            }
        }
    }

    private static void applyBossArenaPillars(
            Material[] materials,
            String[] specs,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            boolean[][] reserved,
            boolean[][] decorOccupied,
            RoomStyle style) {
        int[][] corners = {
            {rx0 + 2, rz0 + 2},
            {rx1 - 2, rz0 + 2},
            {rx0 + 2, rz1 - 2},
            {rx1 - 2, rz1 - 2}
        };
        for (int[] corner : corners) {
            int px = corner[0];
            int pz = corner[1];
            if (px <= rx0 || px >= rx1 || pz <= rz0 || pz >= rz1) {
                continue;
            }
            if (Math.abs(px - mid) <= 2 || Math.abs(pz - mid) <= 2) {
                continue;
            }
            if (reserved[px][pz] || decorOccupied[px][pz]) {
                continue;
            }
            decorOccupied[px][pz] = true;
            for (int ly = 1; ly <= interiorHeight; ly++) {
                boolean isPillarLamp = ly == 2 || (interiorHeight >= 7 && ly == 6);
                if (isPillarLamp) {
                    set(
                            materials,
                            specs,
                            stride,
                            px,
                            ly,
                            pz,
                            style.ceilingFallbackLamp(),
                            style.ceilingFallbackLampSpec());
                } else {
                    Material pillarMat =
                            (ly == 1 || ly == interiorHeight || ly == interiorHeight / 2)
                                    ? style.wallTrim()
                                    : style.wallPillar();
                    set(materials, specs, stride, px, ly, pz, pillarMat, null);
                }
            }
        }
        // Overhead arena ceiling lamps around central combat plaza + flush floor corner lights without floor obstruction.
        if ((rx1 - rx0 + 1) >= 14 && (rz1 - rz0 + 1) >= 14) {
            int[][] ceilingLights = {
                {mid, mid},
                {mid - 2, mid},
                {mid + 2, mid},
                {mid, mid - 2},
                {mid, mid + 2},
                {mid - 3, mid - 3},
                {mid + 3, mid - 3},
                {mid - 3, mid + 3},
                {mid + 3, mid + 3},
                {mid - 5, mid},
                {mid + 5, mid},
                {mid, mid - 5},
                {mid, mid + 5}
            };
            for (int[] light : ceilingLights) {
                int lx = light[0];
                int lz = light[1];
                if (lx > rx0 && lx < rx1 && lz > rz0 && lz < rz1) {
                    set(
                            materials,
                            specs,
                            stride,
                            lx,
                            interiorHeight + 1,
                            lz,
                            style.ceilingFallbackLamp(),
                            style.ceilingFallbackLampSpec());
                }
            }
            int[][] floorLights = {
                {mid - 3, mid - 3},
                {mid + 3, mid - 3},
                {mid - 3, mid + 3},
                {mid + 3, mid + 3}
            };
            for (int[] light : floorLights) {
                int lx = light[0];
                int lz = light[1];
                if (lx > rx0 + 1 && lx < rx1 - 1 && lz > rz0 + 1 && lz < rz1 - 1) {
                    set(
                            materials,
                            specs,
                            stride,
                            lx,
                            0,
                            lz,
                            style.ceilingFallbackLamp(),
                            style.ceilingFallbackLampSpec());
                }
            }
        }
    }

    private void assertConnectedStub(
            Material[] materials,
            int stride,
            int interiorHeight,
            int doorTop,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int mid,
            RaidDirection direction) {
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
        int stubCeilingY = Math.min(interiorHeight + 1, RaidRoomHeight.STUB_CEILING_LY);
        for (int along = start; along <= end; along++) {
            boolean isRoomWall = along == roomBoundary;
            for (int offset = -2; offset <= 2; offset++) {
                int lx = zAxis ? mid + offset : along;
                int lz = zAxis ? along : mid + offset;
                assertSolidFloor(materials, stride, lx, lz, "stub " + direction);
                boolean sideWall = offset == -2 || offset == 2;
                if (isRoomWall) {
                    Material ceil = get(materials, stride, lx, interiorHeight + 1, lz);
                    if (!isSolidSafe(ceil)) {
                        throw fail("Room wall ceiling not solid at (" + lx + "," + (interiorHeight + 1) + "," + lz + "): " + ceil);
                    }
                    for (int ly = 1; ly <= interiorHeight; ly++) {
                        Material mat = get(materials, stride, lx, ly, lz);
                        if (!sideWall && ly <= doorTop) {
                            if (mat != Material.AIR) {
                                throw fail("Doorway/stub passage blocked at (" + lx + "," + ly + "," + lz + "): " + mat);
                            }
                        } else if (!isSolidSafe(mat)) {
                            throw fail("Room wall above stub not solid at (" + lx + "," + ly + "," + lz + "): " + mat);
                        }
                    }
                } else {
                    for (int ly = 1; ly < stubCeilingY; ly++) {
                        Material mat = get(materials, stride, lx, ly, lz);
                        if (!sideWall && ly <= doorTop) {
                            if (mat != Material.AIR) {
                                throw fail("Doorway/stub passage blocked at (" + lx + "," + ly + "," + lz + "): " + mat);
                            }
                        } else if (!isSolidSafe(mat)) {
                            throw fail("Stub side not solid at (" + lx + "," + ly + "," + lz + "): " + mat);
                        }
                    }
                    Material stubCeil = get(materials, stride, lx, stubCeilingY, lz);
                    if (!isSolidSafe(stubCeil)) {
                        throw fail("Stub ceiling not solid at (" + lx + "," + stubCeilingY + "," + lz + "): " + stubCeil);
                    }
                }
            }
        }
    }

    private void assertClosedWall(
            Material[] materials,
            int stride,
            int interiorHeight,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            RaidDirection direction) {
        for (int ly = 1; ly <= interiorHeight; ly++) {
            if (direction == RaidDirection.NORTH || direction == RaidDirection.SOUTH) {
                int lz = direction == RaidDirection.NORTH ? rz0 : rz1;
                for (int lx = rx0; lx <= rx1; lx++) {
                    Material mat = get(materials, stride, lx, ly, lz);
                    if (!isSolidSafe(mat)) {
                        throw fail("Non-connected " + direction + " wall breached at (" + lx + "," + ly + "," + lz + "): " + mat);
                    }
                }
            } else {
                int lx = direction == RaidDirection.WEST ? rx0 : rx1;
                for (int lz = rz0; lz <= rz1; lz++) {
                    Material mat = get(materials, stride, lx, ly, lz);
                    if (!isSolidSafe(mat)) {
                        throw fail("Non-connected " + direction + " wall breached at (" + lx + "," + ly + "," + lz + "): " + mat);
                    }
                }
            }
        }
    }

    private void assertSixSidedSealed(
            Material[] materials,
            int stride,
            int rx0,
            int rx1,
            int rz0,
            int rz1,
            int lx,
            int ly,
            int lz,
            Material hazard) {
        if (ly != 1 || lx <= rx0 + 1 || lx >= rx1 - 1 || lz <= rz0 + 1 || lz >= rz1 - 1) {
            throw fail("Uncontained " + hazard + " at (" + lx + "," + ly + "," + lz + ")");
        }
        if (get(materials, stride, lx, 0, lz) != Material.OBSIDIAN) {
            throw fail(hazard + " floor must be OBSIDIAN at (" + lx + ",0," + lz + ")");
        }
        if (get(materials, stride, lx, 2, lz) != Material.GLASS) {
            throw fail(hazard + " ceiling cap must be GLASS at (" + lx + ",2," + lz + ")");
        }
        if (get(materials, stride, lx - 1, 1, lz) != Material.GLASS
                || get(materials, stride, lx + 1, 1, lz) != Material.GLASS
                || get(materials, stride, lx, 1, lz - 1) != Material.GLASS
                || get(materials, stride, lx, 1, lz + 1) != Material.GLASS) {
            throw fail(hazard + " must be sealed on all 4 horizontal sides by GLASS at (" + lx + ",1," + lz + ")");
        }
    }

    private void assertSpecMatchesMaterial(
            Material material, String spec, int lx, int ly, int lz) {
        String expectedPrefix = "minecraft:" + material.name().toLowerCase(Locale.ROOT);
        if (spec.equals(expectedPrefix)) {
            return;
        }
        if (!spec.startsWith(expectedPrefix + "[") || !spec.endsWith("]")) {
            throw fail(
                    "blockDataSpec '" + spec + "' does not match Material." + material.name()
                            + " at (" + lx + "," + ly + "," + lz + ")");
        }
        String body = spec.substring(expectedPrefix.length() + 1, spec.length() - 1);
        if (body.isEmpty()) {
            throw fail("Empty blockDataSpec properties: " + spec);
        }
        for (String pair : body.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0 || eq >= pair.length() - 1) {
                throw fail("Malformed blockDataSpec property '" + pair + "' in " + spec);
            }
        }
    }

    private void assertSolidFloor(
            Material[] materials, int stride, int lx, int lz, String context) {
        Material floor = get(materials, stride, lx, 0, lz);
        if (!isSolidSafe(floor)) {
            throw fail("Non-solid/unsafe floor for " + context + " at (" + lx + ",0," + lz + "): " + floor);
        }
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

    private IllegalStateException fail(String detail) {
        return new IllegalStateException("Safety assertion failed for template " + id + ": " + detail);
    }

    private static boolean isP0(int lx, int lz, int mid) {
        return Math.abs(lx - mid) <= 1 || Math.abs(lz - mid) <= 1;
    }

    private static LocalPos findFreeCell(
            QuadrantBounds bounds, boolean[][] reserved, boolean[][] decorOccupied) {
        for (int lz = bounds.loZ; lz <= bounds.hiZ; lz++) {
            for (int lx = bounds.loX; lx <= bounds.hiX; lx++) {
                if (!reserved[lx][lz] && !decorOccupied[lx][lz]) {
                    return new LocalPos(lx, lz);
                }
            }
        }
        return null;
    }

    private static QuadrantBounds boundsFor(
            Quadrant quadrant,
            QuadrantBounds nw,
            QuadrantBounds ne,
            QuadrantBounds sw,
            QuadrantBounds se) {
        return switch (quadrant) {
            case NW -> nw;
            case NE -> ne;
            case SW -> sw;
            case SE -> se;
        };
    }

    private static String inwardFacing(RaidDirection wallFace) {
        return switch (wallFace) {
            case NORTH -> "south";
            case SOUTH -> "north";
            case WEST -> "east";
            case EAST -> "west";
        };
    }

    private static String facingTowardHub(int lx, int lz, int mid) {
        int dx = mid - lx;
        int dz = mid - lz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? "east" : "west";
        }
        return dz >= 0 ? "south" : "north";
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

    private static long lootSeed(long seed, RaidCell cell, int index) {
        return seed
                ^ (cell.floor() * 918_155_313_137L)
                ^ (cell.x() * 341_873_128_712L)
                ^ (cell.z() * 132_897_987_541L)
                ^ (index * 2_654_435_761L);
    }

    private static void checkAbort(BooleanSupplier checkCancelled) {
        if (checkCancelled.getAsBoolean()) {
            throw new CancellationException("Raid synthesis cancelled");
        }
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RaidRoomTemplate that)) {
            return false;
        }
        return id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "RaidRoomTemplate[" + id + ", " + theme + "/" + moduleType + ", style=" + style + "]";
    }

    private record LocalPos(int x, int z) {}

    private record QuadrantBounds(int loX, int hiX, int loZ, int hiZ) {
        int width() {
            return hiX - loX + 1;
        }

        int depth() {
            return hiZ - loZ + 1;
        }
    }

    /** Output of synthesizing one room cell. */
    public record SynthesisResult(
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            List<RaidMobSpec> mobs) {
        public SynthesisResult {
            edits = List.copyOf(edits);
            chests = List.copyOf(chests);
            mobs = List.copyOf(mobs);
        }
    }

    public enum Quadrant {
        NW,
        NE,
        SW,
        SE
    }

    public enum WallProp {
        NONE,
        BOOK_WALL,
        BARREL_WALL,
        POWER_POST_WALL,
        FURNACE_WALL,
        SMOKER_WALL,
        FURNACE_SMOKER_ALT,
        IRON_SCREEN,
        GILDED_POST_WALL,
        WATER_MEMORY,
        AMETHYST_POST_WALL
    }

    public enum QuadrantProp {
        NONE,
        BENCH,
        BLACK_BENCH,
        POWER_POST,
        GILDED_POST,
        QUARTZ_PILLAR,
        IRON_BARS_SCREEN,
        ABYSS_POST
    }

    public enum SeDisplay {
        NONE,
        POWER_POST,
        ROYAL_DAIS,
        QUARTZ_DAIS,
        SEALED_LAVA,
        SEALED_MAGMA,
        WATER_CISTERN_MODEL,
        STONE_ALTAR,
        ABYSS_DAIS
    }

    public enum LightMode {
        LIGHT_L,
        LIGHT_S,
        CEILING_SEA_LANTERN
    }

    /** Declarative interior decoration specification for a template. */
    public record InteriorSpec(
            WallProp wallProp,
            int maxWallFaces,
            boolean preferOppositeWalls,
            boolean smallRoomMaxTwoBarrels,
            QuadrantProp primaryProp,
            List<Quadrant> primaryPropQuadrants,
            QuadrantProp secondaryProp,
            List<Quadrant> secondaryPropQuadrants,
            SeDisplay seDisplay,
            LightMode lightMode,
            Material floorPatternOverride,
            boolean mossFreeFloor,
            boolean chiseledNonDoorPerimeter) {
        public InteriorSpec {
            Objects.requireNonNull(wallProp, "wallProp");
            Objects.requireNonNull(primaryProp, "primaryProp");
            primaryPropQuadrants = List.copyOf(Objects.requireNonNull(primaryPropQuadrants, "primaryPropQuadrants"));
            Objects.requireNonNull(secondaryProp, "secondaryProp");
            secondaryPropQuadrants = List.copyOf(Objects.requireNonNull(secondaryPropQuadrants, "secondaryPropQuadrants"));
            Objects.requireNonNull(seDisplay, "seDisplay");
            Objects.requireNonNull(lightMode, "lightMode");
        }
    }

    /** All 12 deterministic room palettes from {@code B-130-P5-CATALOG.md} section 1.6. */
    public enum RoomStyle {
        F_DOCK(
                Material.SMOOTH_STONE,
                Material.DEEPSLATE_TILES,
                Material.POLISHED_ANDESITE,
                Material.IRON_BLOCK,
                Material.STONE_BRICKS,
                Material.IRON_BLOCK,
                Material.POLISHED_ANDESITE,
                Material.POLISHED_DEEPSLATE,
                Material.SEA_LANTERN,
                Material.SEA_LANTERN,
                null),
        F_STORE(
                Material.POLISHED_ANDESITE,
                Material.SMOOTH_STONE,
                Material.STONE_BRICKS,
                Material.DEEPSLATE_TILES,
                Material.STONE_BRICKS,
                Material.BRICKS,
                Material.POLISHED_ANDESITE,
                Material.SMOOTH_STONE,
                Material.LANTERN,
                Material.SEA_LANTERN,
                null),
        F_POWER(
                Material.DEEPSLATE_TILES,
                Material.COPPER_BLOCK,
                Material.POLISHED_DEEPSLATE,
                Material.SMOOTH_STONE,
                Material.POLISHED_DEEPSLATE,
                Material.COPPER_BLOCK,
                Material.IRON_BLOCK,
                Material.POLISHED_BLACKSTONE,
                Material.REDSTONE_LAMP,
                Material.REDSTONE_LAMP,
                SPEC_REDSTONE_LAMP_LIT),
        F_SECURITY(
                Material.POLISHED_BLACKSTONE,
                Material.SMOOTH_STONE,
                Material.DEEPSLATE_TILES,
                Material.IRON_BLOCK,
                Material.DEEPSLATE_BRICKS,
                Material.IRON_BLOCK,
                Material.POLISHED_BLACKSTONE,
                Material.POLISHED_DEEPSLATE,
                Material.SEA_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_RUIN(
                Material.STONE_BRICKS,
                Material.MOSSY_STONE_BRICKS,
                Material.CHISELED_STONE_BRICKS,
                Material.COBBLED_DEEPSLATE,
                Material.STONE_BRICKS,
                Material.MOSSY_STONE_BRICKS,
                Material.COBBLESTONE,
                Material.DEEPSLATE_BRICKS,
                Material.SOUL_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_LIBRARY(
                Material.DEEPSLATE_TILES,
                Material.POLISHED_BLACKSTONE,
                Material.STONE_BRICKS,
                Material.CHISELED_STONE_BRICKS,
                Material.STONE_BRICKS,
                Material.BOOKSHELF,
                Material.CHISELED_STONE_BRICKS,
                Material.POLISHED_BLACKSTONE,
                Material.LANTERN,
                Material.SEA_LANTERN,
                null),
        A_WATER(
                Material.PRISMARINE,
                Material.DARK_PRISMARINE,
                Material.MOSSY_STONE_BRICKS,
                Material.PRISMARINE_BRICKS,
                Material.PRISMARINE_BRICKS,
                Material.DARK_PRISMARINE,
                Material.MOSSY_STONE_BRICKS,
                Material.DARK_PRISMARINE,
                Material.SEA_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_CHAPEL(
                Material.POLISHED_BLACKSTONE,
                Material.QUARTZ_BLOCK,
                Material.STONE_BRICKS,
                Material.CHISELED_QUARTZ_BLOCK,
                Material.STONE_BRICKS,
                Material.CHISELED_QUARTZ_BLOCK,
                Material.MOSSY_STONE_BRICKS,
                Material.DEEPSLATE_TILES,
                Material.SOUL_LANTERN,
                Material.SEA_LANTERN,
                null),
        V_OBSIDIAN(
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.OBSIDIAN,
                Material.GILDED_BLACKSTONE,
                Material.BLACKSTONE,
                Material.BLACKSTONE,
                Material.OBSIDIAN,
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.BLACKSTONE,
                Material.GLOWSTONE,
                Material.GLOWSTONE,
                null),
        V_FORGE(
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.BASALT,
                Material.BLACKSTONE,
                Material.GILDED_BLACKSTONE,
                Material.BLACKSTONE,
                Material.BASALT,
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.BASALT,
                Material.SHROOMLIGHT,
                Material.SHROOMLIGHT,
                null),
        V_ROYAL(
                Material.POLISHED_BLACKSTONE,
                Material.GOLD_BLOCK,
                Material.GILDED_BLACKSTONE,
                Material.OBSIDIAN,
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.GOLD_BLOCK,
                Material.CRYING_OBSIDIAN,
                Material.BLACKSTONE,
                Material.GLOWSTONE,
                Material.GLOWSTONE,
                null),
        V_ALCHEMY(
                Material.DEEPSLATE_TILES,
                Material.AMETHYST_BLOCK,
                Material.CALCITE,
                Material.POLISHED_BLACKSTONE,
                Material.POLISHED_DEEPSLATE,
                Material.AMETHYST_BLOCK,
                Material.CALCITE,
                Material.QUARTZ_BLOCK,
                Material.SEA_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_ABYSS_RIFT(
                Material.DEEPSLATE_TILES,
                Material.OBSIDIAN,
                Material.CRYING_OBSIDIAN,
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.POLISHED_DEEPSLATE,
                Material.CRYING_OBSIDIAN,
                Material.PURPUR_PILLAR,
                Material.OBSIDIAN,
                Material.SOUL_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_ABYSS_SCULK(
                Material.DEEPSLATE_BRICKS,
                Material.SCULK,
                Material.DEEPSLATE_TILES,
                Material.POLISHED_DEEPSLATE,
                Material.DEEPSLATE_TILES,
                Material.SCULK,
                Material.OBSIDIAN,
                Material.DEEPSLATE_BRICKS,
                Material.SOUL_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_ABYSS_CRYSTAL(
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.AMETHYST_BLOCK,
                Material.END_STONE_BRICKS,
                Material.CRYING_OBSIDIAN,
                Material.DEEPSLATE_BRICKS,
                Material.AMETHYST_BLOCK,
                Material.PURPUR_PILLAR,
                Material.POLISHED_BLACKSTONE,
                Material.SEA_LANTERN,
                Material.SEA_LANTERN,
                null),
        A_ABYSS_THRONE(
                Material.POLISHED_BLACKSTONE,
                Material.OBSIDIAN,
                Material.AMETHYST_BLOCK,
                Material.CRYING_OBSIDIAN,
                Material.OBSIDIAN,
                Material.AMETHYST_BLOCK,
                Material.PURPUR_PILLAR,
                Material.POLISHED_BLACKSTONE_BRICKS,
                Material.SOUL_LANTERN,
                Material.SEA_LANTERN,
                null);

        private final Material floorBase;
        private final Material floorEdge;
        private final Material floorPattern;
        private final Material floorPath;
        private final Material wall;
        private final Material wallTrim;
        private final Material wallPillar;
        private final Material ceiling;
        private final Material paletteLamp;
        private final Material ceilingFallbackLamp;
        private final String ceilingFallbackLampSpec;

        RoomStyle(
                Material floorBase,
                Material floorEdge,
                Material floorPattern,
                Material floorPath,
                Material wall,
                Material wallTrim,
                Material wallPillar,
                Material ceiling,
                Material paletteLamp,
                Material ceilingFallbackLamp,
                String ceilingFallbackLampSpec) {
            this.floorBase = floorBase;
            this.floorEdge = floorEdge;
            this.floorPattern = floorPattern;
            this.floorPath = floorPath;
            this.wall = wall;
            this.wallTrim = wallTrim;
            this.wallPillar = wallPillar;
            this.ceiling = ceiling;
            this.paletteLamp = paletteLamp;
            this.ceilingFallbackLamp = ceilingFallbackLamp;
            this.ceilingFallbackLampSpec = ceilingFallbackLampSpec;
        }

        public Material floorBase() {
            return floorBase;
        }

        public Material floorEdge() {
            return floorEdge;
        }

        public Material floorPattern() {
            return floorPattern;
        }

        public Material floorPath() {
            return floorPath;
        }

        public Material wall() {
            return wall;
        }

        public Material wallTrim() {
            return wallTrim;
        }

        public Material wallPillar() {
            return wallPillar;
        }

        public Material ceiling() {
            return ceiling;
        }

        public Material paletteLamp() {
            return paletteLamp;
        }

        public Material ceilingFallbackLamp() {
            return ceilingFallbackLamp;
        }

        public String ceilingFallbackLampSpec() {
            return ceilingFallbackLampSpec;
        }
    }
}
