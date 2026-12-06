package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;

/**
 * Pure-Java, immutable, thread-safe, 100% deterministic planner for B-159 Display Entity
 * decorations, chest/gimmick visual indicators, extract beams, and per-theme ambient nodes.
 *
 * <p>Guarantees hard display caps (per-room and {@link #MAX_TOTAL_DISPLAYS}), strict interior room
 * bounds containment, and zero intrusion into the central 5x5 ({@code y = floorY+1..floorY+7}) boss
 * arena combat cylinder.
 */
public record RaidDecorPlan(
        List<BlockDisplaySpec> blockDisplays,
        List<ItemDisplaySpec> itemDisplays,
        List<TextDisplaySpec> textDisplays,
        List<AmbientNode> ambientNodes,
        List<ChestVisualNode> chestNodes,
        List<ExtractBeamNode> extractBeams) {

    public static final int MAX_DISPLAYS_PER_ROOM = 10;
    public static final int MAX_DISPLAYS_SPECIAL_ROOM = 12;
    public static final int MAX_DISPLAYS_BOSS_ARENA = 20;
    public static final int MAX_TOTAL_DISPLAYS = 320;

    public static final String TAG_ENTRANCE_TITLE = "entrance_title";
    public static final String TAG_PRIMARY_EXIT = "primary_exit";
    public static final String TAG_VAULT_LOCK = "vault_lock";
    public static final String TAG_BREAKER_LABEL = "breaker_label";
    public static final String TAG_BREAKER_FRAME = "breaker_frame";
    public static final String TAG_ALTAR_LABEL = "altar_label";
    public static final String TAG_ALTAR_CRYSTAL = "altar_crystal";

    private static final long DECOR_SEED_SALT = 0x6A09E667F3BCC909L;
    private static final double WALL_INSET = 0.38;
    private static final double BOSS_EXCLUSION_HALF_EXTENT = 2.5;
    private static final double BOSS_EXCLUSION_MAX_Y_OFFSET = 8.0;

    private static final String SPEC_COPPER_BULB_LIT = "minecraft:waxed_copper_bulb[lit=true]";
    private static final String SPEC_SOUL_LANTERN_STANDING =
            "minecraft:soul_lantern[hanging=false]";

    private static final Material[] ENTRANCE_WALL_ITEMS = {
        Material.IRON_SWORD, Material.IRON_PICKAXE, Material.SHIELD, Material.CLOCK
    };
    private static final Material[] FACILITY_WALL_ITEMS = {
        Material.IRON_AXE, Material.CLOCK, Material.COMPASS, Material.IRON_PICKAXE
    };
    private static final Material[] ARCHIVE_WALL_ITEMS = {
        Material.EXPERIENCE_BOTTLE, Material.BLAZE_ROD
    };
    private static final Material[] VAULT_WALL_ITEMS = {
        Material.NETHERITE_AXE, Material.GOLDEN_HELMET
    };
    private static final Material[] ABYSS_WALL_ITEMS = {
        Material.ENDER_EYE, Material.AMETHYST_CLUSTER, Material.ECHO_SHARD
    };
    private static final Material[] TREASURE_PILE_BLOCKS = {
        Material.GOLD_BLOCK, Material.DIAMOND_BLOCK, Material.EMERALD_BLOCK, Material.RAW_GOLD_BLOCK
    };

    public static final RaidDecorPlan EMPTY =
            new RaidDecorPlan(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

    public RaidDecorPlan {
        blockDisplays = blockDisplays == null ? List.of() : List.copyOf(blockDisplays);
        itemDisplays = itemDisplays == null ? List.of() : List.copyOf(itemDisplays);
        textDisplays = textDisplays == null ? List.of() : List.copyOf(textDisplays);
        ambientNodes = ambientNodes == null ? List.of() : List.copyOf(ambientNodes);
        chestNodes = chestNodes == null ? List.of() : List.copyOf(chestNodes);
        extractBeams = extractBeams == null ? List.of() : List.copyOf(extractBeams);
    }

    public int totalDisplayCount() {
        return blockDisplays.size() + itemDisplays.size() + textDisplays.size();
    }

    public static int roomDisplayCap(RaidModuleType type) {
        if (type == null) {
            return MAX_DISPLAYS_PER_ROOM;
        }
        return switch (type) {
            case BOSS_ARENA -> MAX_DISPLAYS_BOSS_ARENA;
            case ENTRANCE, ELEVATOR, EXIT, SECONDARY_EXIT -> MAX_DISPLAYS_SPECIAL_ROOM;
            default -> MAX_DISPLAYS_PER_ROOM;
        };
    }

    public static String chestTag(int x, int y, int z) {
        return "chest:" + x + "," + y + "," + z;
    }

    public static String secondaryExitTag(int floor) {
        return "secondary_exit_floor_" + floor;
    }

    /**
     * Returns {@code true} if {@code (x, y, z)} intrudes into the protected central 5x5 boss arena
     * combat zone ({@code |x - centerX| <= 2.5 && |z - centerZ| <= 2.5 && y < floorY + 8.0}).
     */
    public static boolean violatesBossCentralZone(
            double x, double y, double z, double centerX, double centerZ, int floorY) {
        return Math.abs(x - centerX) <= BOSS_EXCLUSION_HALF_EXTENT
                && Math.abs(z - centerZ) <= BOSS_EXCLUSION_HALF_EXTENT
                && y < floorY + BOSS_EXCLUSION_MAX_Y_OFFSET;
    }

    public record BlockDisplaySpec(
            String tag,
            double x,
            double y,
            double z,
            Material material,
            String blockDataSpec,
            float scaleX,
            float scaleY,
            float scaleZ,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg,
            int brightnessBlock,
            boolean animateRotate,
            float bobAmplitude) {
        public BlockDisplaySpec {
            tag = Objects.requireNonNull(tag, "tag");
            material = Objects.requireNonNull(material, "material");
            brightnessBlock = clampBrightness(brightnessBlock);
        }
    }

    public record ItemDisplaySpec(
            String tag,
            double x,
            double y,
            double z,
            Material itemMaterial,
            String transformMode,
            float scaleX,
            float scaleY,
            float scaleZ,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg,
            int brightnessBlock,
            boolean animateRotate,
            float bobAmplitude) {
        public ItemDisplaySpec {
            tag = Objects.requireNonNull(tag, "tag");
            itemMaterial = Objects.requireNonNull(itemMaterial, "itemMaterial");
            transformMode =
                    (transformMode == null || transformMode.isBlank()) ? "FIXED" : transformMode;
            brightnessBlock = clampBrightness(brightnessBlock);
        }
    }

    public record TextDisplaySpec(
            String tag,
            double x,
            double y,
            double z,
            String text,
            int backgroundArgb,
            float scale,
            boolean billboardCenter) {
        public TextDisplaySpec {
            tag = Objects.requireNonNull(tag, "tag");
            text = Objects.requireNonNull(text, "text");
        }
    }

    public record AmbientNode(
            double x, double y, double z, RaidFloorTheme theme, RaidModuleType moduleType) {
        public AmbientNode {
            theme = Objects.requireNonNull(theme, "theme");
            moduleType = Objects.requireNonNull(moduleType, "moduleType");
        }
    }

    public record ChestVisualNode(
            int x, int y, int z, RaidLootTier lootTier, boolean lockedVault) {
        public ChestVisualNode {
            lootTier = Objects.requireNonNull(lootTier, "lootTier");
        }
    }

    public record ExtractBeamNode(double x, double y, double z, int floor, boolean secondary) {}

    public record GimmickVisualSnapshot(
            RaidGimmickService.BlockPos breakerPos,
            int breakerFloor,
            RaidGimmickService.BlockPos altarPos,
            Set<RaidGimmickService.BlockPos> lockedVaultChests,
            boolean vaultUnlocked,
            Set<Integer> unlockedSecondaryFloors) {
        public static final GimmickVisualSnapshot EMPTY =
                new GimmickVisualSnapshot(null, -1, null, Set.of(), false, Set.of());

        public GimmickVisualSnapshot {
            lockedVaultChests =
                    lockedVaultChests == null ? Set.of() : Set.copyOf(lockedVaultChests);
            unlockedSecondaryFloors =
                    unlockedSecondaryFloors == null
                            ? Set.of()
                            : Set.copyOf(unlockedSecondaryFloors);
        }
    }

    /**
     * Deterministically constructs the full display, ambient, chest, and extract-beam decoration
     * plan for {@code plan}.
     */
    public static RaidDecorPlan build(
            RaidBuildPlan plan,
            RaidTier tier,
            int floorY,
            GimmickVisualSnapshot gimmicks) {
        if (plan == null) {
            return EMPTY;
        }
        RaidLayout layout = plan.layout();
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        GimmickVisualSnapshot snap = gimmicks != null ? gimmicks : GimmickVisualSnapshot.EMPTY;

        BuilderState state = new BuilderState();
        List<RaidCell> sortedCells = new ArrayList<>(layout.cells());
        sortedCells.sort(
                Comparator.comparingInt(RaidCell::floor)
                        .thenComparingInt(RaidCell::z)
                        .thenComparingInt(RaidCell::x));

        Map<RaidCell, List<RaidChestSpec>> chestsByCell = new HashMap<>();
        List<RaidChestSpec> sortedChests = new ArrayList<>(plan.chests());
        sortedChests.sort(
                Comparator.comparingInt(RaidChestSpec::y)
                        .thenComparingInt(RaidChestSpec::z)
                        .thenComparingInt(RaidChestSpec::x));
        for (RaidChestSpec chest : sortedChests) {
            chestsByCell.computeIfAbsent(chest.cell(), ignored -> new ArrayList<>()).add(chest);
        }

        Map<RaidCell, RaidExtractPoint> extractByCell = new HashMap<>();
        for (RaidExtractPoint pt : plan.extractPoints()) {
            if (pt != null && pt.cell() != null) {
                extractByCell.putIfAbsent(pt.cell(), pt);
            }
        }

        // Ambient nodes for every room (not counted against Display entity cap).
        for (RaidCell cell : sortedCells) {
            RoomFrame frame = RoomFrame.of(layout, cell, floorY);
            RaidFloorTheme theme = resolveTheme(layout, cell);
            RaidModuleType type = layout.type(cell);
            state.ambientNodes.add(
                    new AmbientNode(
                            frame.centerX,
                            floorY + Math.min(2.6, frame.height * 0.5),
                            frame.centerZ,
                            theme,
                            type));
        }

        // Pass 1A: Special landmark rooms (ENTRANCE, ELEVATOR, EXIT, SECONDARY_EXIT, BOSS_ARENA).
        for (RaidCell cell : sortedCells) {
            RaidModuleType type = layout.type(cell);
            RoomFrame frame = RoomFrame.of(layout, cell, floorY);
            RaidFloorTheme theme = resolveTheme(layout, cell);
            switch (type) {
                case ENTRANCE -> buildEntrance(state, layout, cell, frame, theme, floorY);
                case ELEVATOR -> buildElevator(state, cell, frame, floorY);
                case EXIT ->
                        buildExit(
                                state,
                                cell,
                                frame,
                                extractByCell.get(cell),
                                floorY,
                                false,
                                true);
                case SECONDARY_EXIT ->
                        buildExit(
                                state,
                                cell,
                                frame,
                                extractByCell.get(cell),
                                floorY,
                                true,
                                snap.unlockedSecondaryFloors().contains(cell.floor()));
                case BOSS_ARENA -> buildBossArena(state, layout, cell, frame, effectiveTier, floorY);
                default -> {
                    // Handled in Pass 2
                }
            }
        }

        // Pass 1B: Live gimmick displays (breaker & greed altar).
        buildGimmicks(state, layout, snap);

        // Pass 1C: Chest rarity markers & locked vault lock indicators.
        buildChestVisuals(state, layout, sortedChests, snap);

        // Pass 2: Theme decorations for general rooms (CORRIDOR, JUNCTION, LOOT).
        for (RaidCell cell : sortedCells) {
            RaidModuleType type = layout.type(cell);
            if (type != RaidModuleType.CORRIDOR
                    && type != RaidModuleType.JUNCTION
                    && type != RaidModuleType.LOOT) {
                continue;
            }
            RoomFrame frame = RoomFrame.of(layout, cell, floorY);
            RaidFloorTheme theme = resolveTheme(layout, cell);
            SplitMix64 rng = cellRng(layout.seed(), effectiveTier, cell);
            List<RaidChestSpec> cellChests = chestsByCell.getOrDefault(cell, List.of());
            buildThemedGeneralRoom(
                    state, layout, cell, type, frame, theme, floorY, cellChests, rng);
        }

        return new RaidDecorPlan(
                state.blockDisplays,
                state.itemDisplays,
                state.textDisplays,
                state.ambientNodes,
                state.chestNodes,
                state.extractBeams);
    }

    private static void buildEntrance(
            BuilderState state,
            RaidLayout layout,
            RaidCell cell,
            RoomFrame frame,
            RaidFloorTheme theme,
            int floorY) {
        String title =
                switch (theme) {
                    case FACILITY -> "§e[ " + (cell.floor() + 1) + "F 産業地下施設 ]";
                    case ARCHIVE -> "§d[ " + (cell.floor() + 1) + "F 古書庫区画 ]";
                    case VAULT_FORGE -> "§6[ " + (cell.floor() + 1) + "F 深層金庫炉 ]";
                    case ABYSS_SANCTUM -> "§5[ " + (cell.floor() + 1) + "F 深淵聖域 ]";
                };
        RaidDirection primaryDoor = null;
        Set<RaidDirection> doorConns = layout.connections(cell);
        for (RaidDirection candidate : RaidDirection.values()) {
            if (doorConns.contains(candidate)) {
                primaryDoor = candidate;
                break;
            }
        }
        double frontX = frame.centerX;
        double frontZ = frame.centerZ;
        if (primaryDoor != null) {
            double avail =
                    switch (primaryDoor) {
                        case NORTH -> frame.centerZ - frame.minInteriorZ;
                        case SOUTH -> frame.maxInteriorZ - frame.centerZ;
                        case WEST -> frame.centerX - frame.minInteriorX;
                        case EAST -> frame.maxInteriorX - frame.centerX;
                    };
            double shift = Math.min(3.2, Math.max(0.0, avail - 1.4));
            frontX = frame.centerX + primaryDoor.dx() * shift;
            frontZ = frame.centerZ + primaryDoor.dz() * shift;
        }
        double titleY = Math.min(floorY + 3.10, floorY + frame.height - 1.90);
        double coreY = Math.min(floorY + 4.72, floorY + frame.height - 0.55);
        state.addText(
                cell,
                RaidModuleType.ENTRANCE,
                new TextDisplaySpec(
                        TAG_ENTRANCE_TITLE,
                        frontX,
                        titleY,
                        frontZ,
                        title,
                        0xAA1E1E24,
                        1.15f,
                        true));
        state.addBlock(
                cell,
                RaidModuleType.ENTRANCE,
                new BlockDisplaySpec(
                        "entrance_core_bulb",
                        frontX,
                        coreY,
                        frontZ,
                        Material.WAXED_COPPER_BULB,
                        SPEC_COPPER_BULB_LIT,
                        0.48f,
                        0.48f,
                        0.48f,
                        45f,
                        0f,
                        45f,
                        15,
                        true,
                        0.06f));
        state.addBlock(
                cell,
                RaidModuleType.ENTRANCE,
                new BlockDisplaySpec(
                        "entrance_core_lantern",
                        frontX,
                        coreY,
                        frontZ,
                        Material.SEA_LANTERN,
                        null,
                        0.34f,
                        0.34f,
                        0.34f,
                        0f,
                        45f,
                        45f,
                        15,
                        true,
                        0.06f));

        List<RaidDirection> solidWalls = nonDoorWalls(layout, cell);
        double mountY = Math.min(floorY + 2.35, floorY + frame.height - 1.0);
        int rackIndex = 0;
        // Flank primary doorway arch with symmetrical sword & shield racks so players see them immediately on spawn.
        if (primaryDoor != null && frame.roomW >= 12 && frame.roomD >= 12) {
            double[] laterals = {-3.2, 3.2};
            Material[] doorFlankItems = {Material.IRON_SWORD, Material.SHIELD};
            for (int i = 0; i < laterals.length; i++) {
                WallMount flank = frame.wallMount(primaryDoor, laterals[i], mountY);
                if (frame.containsInteriorXZ(flank.x, flank.z)) {
                    Material mat = doorFlankItems[i];
                    state.addItem(
                            cell,
                            RaidModuleType.ENTRANCE,
                            new ItemDisplaySpec(
                                    "entrance_rack_" + rackIndex,
                                    flank.x,
                                    flank.y,
                                    flank.z,
                                    mat,
                                    "FIXED",
                                    0.92f,
                                    0.92f,
                                    0.92f,
                                    0f,
                                    flank.rotYDeg,
                                    mat == Material.SHIELD ? 0f : 35f,
                                    14,
                                    false,
                                    0f));
                    rackIndex++;
                }
            }
        }
        for (RaidDirection wall : solidWalls) {
            if (rackIndex >= ENTRANCE_WALL_ITEMS.length) {
                break;
            }
            WallMount mount = frame.wallMount(wall, 0.0, mountY);
            if (frame.containsInteriorXZ(mount.x, mount.z)) {
                Material itemMat = ENTRANCE_WALL_ITEMS[rackIndex];
                state.addItem(
                        cell,
                        RaidModuleType.ENTRANCE,
                        new ItemDisplaySpec(
                                "entrance_rack_" + rackIndex,
                                mount.x,
                                mount.y,
                                mount.z,
                                itemMat,
                                "FIXED",
                                0.78f,
                                0.78f,
                                0.78f,
                                0f,
                                mount.rotYDeg,
                                isFlatToolOrBadge(itemMat) ? 0f : 35f,
                                13,
                                false,
                                0f));
                rackIndex++;
            }
            if (frame.roomW > 10
                    && frame.roomD > 10
                    && solidWalls.size() <= 2
                    && rackIndex < ENTRANCE_WALL_ITEMS.length) {
                WallMount secondMount = frame.wallMount(wall, 1.6, mountY);
                if (frame.containsInteriorXZ(secondMount.x, secondMount.z)) {
                    Material secondMat = ENTRANCE_WALL_ITEMS[rackIndex];
                    state.addItem(
                            cell,
                            RaidModuleType.ENTRANCE,
                            new ItemDisplaySpec(
                                    "entrance_rack_" + rackIndex,
                                    secondMount.x,
                                    secondMount.y,
                                    secondMount.z,
                                    secondMat,
                                    "FIXED",
                                    0.74f,
                                    0.74f,
                                    0.74f,
                                    0f,
                                    secondMount.rotYDeg,
                                    isFlatToolOrBadge(secondMat) ? 0f : -35f,
                                    13,
                                    false,
                                    0f));
                    rackIndex++;
                }
            }
        }
    }

    private static void buildElevator(
            BuilderState state, RaidCell cell, RoomFrame frame, int floorY) {
        double labelY = Math.min(floorY + 3.55, floorY + frame.height - 1.2);
        double coreY = Math.min(floorY + 4.55, floorY + frame.height - 0.6);
        state.addText(
                cell,
                RaidModuleType.ELEVATOR,
                new TextDisplaySpec(
                        "elevator_floor_" + cell.floor(),
                        frame.centerX,
                        labelY,
                        frame.centerZ,
                        "§b▲ 昇降リフト ▲\n§7右クリック2秒で移動",
                        0xAA12202B,
                        0.95f,
                        true));
        state.addBlock(
                cell,
                RaidModuleType.ELEVATOR,
                new BlockDisplaySpec(
                        "elevator_core_" + cell.floor(),
                        frame.centerX,
                        coreY,
                        frame.centerZ,
                        Material.SEA_LANTERN,
                        null,
                        0.52f,
                        0.52f,
                        0.52f,
                        45f,
                        0f,
                        45f,
                        15,
                        true,
                        0.09f));
    }

    private static void buildExit(
            BuilderState state,
            RaidCell cell,
            RoomFrame frame,
            RaidExtractPoint extractPoint,
            int floorY,
            boolean secondary,
            boolean unlocked) {
        RaidModuleType type = secondary ? RaidModuleType.SECONDARY_EXIT : RaidModuleType.EXIT;
        double bx = extractPoint != null ? extractPoint.centerX() : frame.centerX;
        double bz = extractPoint != null ? extractPoint.centerZ() : frame.centerZ;
        double crystalY = Math.min(floorY + 2.45, floorY + frame.height - 1.5);
        double labelY = Math.min(floorY + 3.5, floorY + frame.height - 0.9);

        state.addItem(
                cell,
                type,
                new ItemDisplaySpec(
                        secondary
                                ? "secondary_exit_crystal_" + cell.floor()
                                : "primary_exit_crystal",
                        bx,
                        crystalY,
                        bz,
                        secondary ? Material.ENDER_EYE : Material.NETHER_STAR,
                        "FIXED",
                        0.80f,
                        0.80f,
                        0.80f,
                        0f,
                        0f,
                        0f,
                        15,
                        true,
                        0.12f));

        String labelTag = secondary ? secondaryExitTag(cell.floor()) : TAG_PRIMARY_EXIT;
        String labelText;
        int bg;
        if (!secondary) {
            labelText = "§a◆ 本脱出ビーコン ◆\n§715秒防衛で戦利品を持ち帰る";
            bg = 0xAA102418;
        } else if (unlocked) {
            labelText = "§b◆ 予備脱出（解放済）◆\n§78秒滞在で脱出可能";
            bg = 0xAA10222E;
        } else {
            labelText = "§c◆ 予備脱出（施錠中）◆\n§7ブレーカー起動 or レイド鍵で解放";
            bg = 0xAA2A1214;
        }
        state.addText(
                cell,
                type,
                new TextDisplaySpec(labelTag, bx, labelY, bz, labelText, bg, 1.0f, true));

        state.extractBeams.add(new ExtractBeamNode(bx, floorY + 2.0, bz, cell.floor(), secondary));
    }

    private static void buildBossArena(
            BuilderState state,
            RaidLayout layout,
            RaidCell cell,
            RoomFrame frame,
            RaidTier tier,
            int floorY) {
        double coreY = Math.min(floorY + 8.95, floorY + frame.height - 0.05);
        double pillarItemY = Math.min(floorY + 4.2, floorY + frame.height - 1.4);
        double pillarUpperY = Math.min(floorY + 6.4, floorY + frame.height - 1.0);

        RaidDirection plaqueDir = resolveBossPlaqueDirection(layout, cell);
        double halfExtent = Math.min(frame.roomW, frame.roomD) * 0.5;
        double availDist =
                switch (plaqueDir) {
                    case NORTH -> frame.centerZ - frame.minInteriorZ;
                    case SOUTH -> frame.maxInteriorZ - frame.centerZ;
                    case WEST -> frame.centerX - frame.minInteriorX;
                    case EAST -> frame.maxInteriorX - frame.centerX;
                };
        double targetDist = Math.min(3.8, Math.max(2.8, halfExtent - 1.2));
        double clampedDist = Math.min(targetDist, availDist - 0.05);
        double plaqueX;
        double plaqueY;
        double plaqueZ;
        if (clampedDist > BOSS_EXCLUSION_HALF_EXTENT + 0.15) {
            plaqueX = frame.centerX + plaqueDir.dx() * clampedDist;
            plaqueZ = frame.centerZ + plaqueDir.dz() * clampedDist;
            plaqueY = Math.min(floorY + 4.55, floorY + frame.height - 1.2);
        } else {
            double fallbackOffset = Math.min(1.6, Math.max(0.0, availDist - 0.05));
            plaqueX = frame.centerX + plaqueDir.dx() * fallbackOffset;
            plaqueZ = frame.centerZ + plaqueDir.dz() * fallbackOffset;
            plaqueY = Math.min(floorY + 8.35, floorY + frame.height - 0.65);
        }

        List<double[]> pillarMounts = computeBossPillarMounts(frame, floorY, pillarItemY);

        switch (tier) {
            case TIER_1 -> {
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t1_reactor_outer",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.WAXED_COPPER_BLOCK,
                                null,
                                0.86f,
                                0.86f,
                                0.86f,
                                45f,
                                0f,
                                45f,
                                15,
                                true,
                                0.06f));
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t1_reactor_inner",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.SEA_LANTERN,
                                null,
                                0.58f,
                                0.58f,
                                0.58f,
                                0f,
                                45f,
                                45f,
                                15,
                                true,
                                0.06f));
                addBossText(
                        state,
                        cell,
                        frame,
                        floorY,
                        new TextDisplaySpec(
                                "boss_t1_plaque",
                                plaqueX,
                                plaqueY,
                                plaqueZ,
                                "§c⚔ 監督機アイアン・ウォーデン 領域 ⚔",
                                0xAA241414,
                                1.20f,
                                true));
                for (int i = 0; i < pillarMounts.size(); i++) {
                    double[] pm = pillarMounts.get(i);
                    Material mat = (i % 2 == 0) ? Material.IRON_AXE : Material.SHIELD;
                    addBossItem(
                            state,
                            cell,
                            frame,
                            floorY,
                            new ItemDisplaySpec(
                                    "boss_t1_pillar_" + i,
                                    pm[0],
                                    pillarItemY,
                                    pm[1],
                                    mat,
                                    "FIXED",
                                    1.45f,
                                    1.45f,
                                    1.45f,
                                    0f,
                                    (float) pm[2],
                                    mat == Material.SHIELD ? 0f : 25f,
                                    14,
                                    false,
                                    0f));
                }
            }
            case TIER_2 -> {
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t2_crystal_outer",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.AMETHYST_BLOCK,
                                null,
                                0.86f,
                                0.86f,
                                0.86f,
                                45f,
                                0f,
                                45f,
                                15,
                                true,
                                0.06f));
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t2_crystal_soul",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.SOUL_LANTERN,
                                SPEC_SOUL_LANTERN_STANDING,
                                0.58f,
                                0.58f,
                                0.58f,
                                0f,
                                45f,
                                0f,
                                15,
                                true,
                                0.06f));
                addBossText(
                        state,
                        cell,
                        frame,
                        floorY,
                        new TextDisplaySpec(
                                "boss_t2_plaque",
                                plaqueX,
                                plaqueY,
                                plaqueZ,
                                "§5⚔ 司書長アーク・リッチ 領域 ⚔",
                                0xAA1E122B,
                                1.20f,
                                true));
                double maxSafeRadius = Math.min(frame.roomW, frame.roomD) * 0.5 - 1.5;
                double ringRadius = Math.min(4.8, maxSafeRadius);
                double bookY = Math.min(floorY + 5.6, floorY + frame.height - 1.5);
                if (ringRadius > BOSS_EXCLUSION_HALF_EXTENT + 0.55) {
                    for (int i = 0; i < 6; i++) {
                        double angleRad = Math.toRadians(i * 60.0);
                        double bx = frame.centerX + Math.cos(angleRad) * ringRadius;
                        double bz = frame.centerZ + Math.sin(angleRad) * ringRadius;
                        float yawDeg =
                                (float)
                                        Math.toDegrees(
                                                Math.atan2(
                                                        frame.centerX - bx, frame.centerZ - bz));
                        addBossItem(
                                state,
                                cell,
                                frame,
                                floorY,
                                new ItemDisplaySpec(
                                        "boss_t2_tome_" + i,
                                        bx,
                                        bookY,
                                        bz,
                                        Material.ENCHANTED_BOOK,
                                        "FIXED",
                                        1.05f,
                                        1.05f,
                                        1.05f,
                                        0f,
                                        yawDeg,
                                        0f,
                                        15,
                                        true,
                                        0.14f));
                    }
                }
                for (int i = 0; i < pillarMounts.size(); i++) {
                    double[] pm = pillarMounts.get(i);
                    addBossItem(
                            state,
                            cell,
                            frame,
                            floorY,
                            new ItemDisplaySpec(
                                    "boss_t2_pillar_" + i,
                                    pm[0],
                                    pillarItemY,
                                    pm[1],
                                    Material.AMETHYST_CLUSTER,
                                    "FIXED",
                                    1.15f,
                                    1.15f,
                                    1.15f,
                                    0f,
                                    (float) pm[2],
                                    0f,
                                    15,
                                    false,
                                    0f));
                }
            }
            case TIER_3 -> {
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t3_furnace_magma",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.MAGMA_BLOCK,
                                null,
                                0.90f,
                                0.90f,
                                0.90f,
                                45f,
                                0f,
                                45f,
                                15,
                                true,
                                0.06f));
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t3_furnace_gold",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.GOLD_BLOCK,
                                null,
                                0.58f,
                                0.58f,
                                0.58f,
                                0f,
                                45f,
                                45f,
                                15,
                                true,
                                0.06f));
                addBossText(
                        state,
                        cell,
                        frame,
                        floorY,
                        new TextDisplaySpec(
                                "boss_t3_plaque",
                                plaqueX,
                                plaqueY,
                                plaqueZ,
                                "§6⚔ 炉心王フォージ・タイタン 領域 ⚔",
                                0xAA29150E,
                                1.20f,
                                true));
                for (int i = 0; i < pillarMounts.size(); i++) {
                    double[] pm = pillarMounts.get(i);
                    Material mat = (i % 2 == 0) ? Material.NETHERITE_AXE : Material.GOLDEN_HELMET;
                    addBossItem(
                            state,
                            cell,
                            frame,
                            floorY,
                            new ItemDisplaySpec(
                                    "boss_t3_pillar_" + i,
                                    pm[0],
                                    pillarItemY,
                                    pm[1],
                                    mat,
                                    "FIXED",
                                    1.55f,
                                    1.55f,
                                    1.55f,
                                    0f,
                                    (float) pm[2],
                                    mat == Material.GOLDEN_HELMET ? 0f : 25f,
                                    15,
                                    false,
                                    0f));
                    addBossBlock(
                            state,
                            cell,
                            frame,
                            floorY,
                            new BlockDisplaySpec(
                                    "boss_t3_pillar_crown_" + i,
                                    pm[0],
                                    pillarUpperY,
                                    pm[1],
                                    Material.GOLD_BLOCK,
                                    null,
                                    0.36f,
                                    0.36f,
                                    0.36f,
                                    45f,
                                    0f,
                                    45f,
                                    15,
                                    true,
                                    0.06f));
                }
            }
            case TIER_4 -> {
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t4_abyss_outer",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.CRYING_OBSIDIAN,
                                null,
                                0.94f,
                                0.94f,
                                0.94f,
                                45f,
                                0f,
                                45f,
                                15,
                                true,
                                0.08f));
                addBossBlock(
                        state,
                        cell,
                        frame,
                        floorY,
                        new BlockDisplaySpec(
                                "boss_t4_abyss_inner",
                                frame.centerX,
                                coreY,
                                frame.centerZ,
                                Material.AMETHYST_BLOCK,
                                null,
                                0.60f,
                                0.60f,
                                0.60f,
                                0f,
                                45f,
                                45f,
                                15,
                                true,
                                0.08f));
                addBossText(
                        state,
                        cell,
                        frame,
                        floorY,
                        new TextDisplaySpec(
                                "boss_t4_plaque",
                                plaqueX,
                                plaqueY,
                                plaqueZ,
                                "§5⚔ 深淵の監視者ヴォイド・ソヴリン 領域 ⚔",
                                0xAA1F0E2E,
                                1.20f,
                                true));
                for (int i = 0; i < pillarMounts.size(); i++) {
                    double[] pm = pillarMounts.get(i);
                    Material mat = (i % 2 == 0) ? Material.NETHERITE_SWORD : Material.AMETHYST_CLUSTER;
                    addBossItem(
                            state,
                            cell,
                            frame,
                            floorY,
                            new ItemDisplaySpec(
                                    "boss_t4_pillar_" + i,
                                    pm[0],
                                    pillarItemY,
                                    pm[1],
                                    mat,
                                    "FIXED",
                                    1.55f,
                                    1.55f,
                                    1.55f,
                                    0f,
                                    (float) pm[2],
                                    mat == Material.AMETHYST_CLUSTER ? 0f : 25f,
                                    15,
                                    false,
                                    0f));
                    addBossBlock(
                            state,
                            cell,
                            frame,
                            floorY,
                            new BlockDisplaySpec(
                                    "boss_t4_pillar_crown_" + i,
                                    pm[0],
                                    pillarUpperY,
                                    pm[1],
                                    Material.AMETHYST_BLOCK,
                                    null,
                                    0.40f,
                                    0.40f,
                                    0.40f,
                                    45f,
                                    0f,
                                    45f,
                                    15,
                                    true,
                                    0.07f));
                }
            }
        }
    }

    private static RaidDirection resolveBossPlaqueDirection(RaidLayout layout, RaidCell cell) {
        Set<RaidDirection> connected = layout.connections(cell);
        for (RaidDirection dir : RaidDirection.values()) {
            if (connected.contains(dir) && !connected.contains(dir.opposite())) {
                return dir.opposite();
            }
        }
        for (RaidDirection dir : RaidDirection.values()) {
            if (!connected.contains(dir)) {
                return dir;
            }
        }
        return RaidDirection.NORTH;
    }

    private static void buildGimmicks(
            BuilderState state, RaidLayout layout, GimmickVisualSnapshot snap) {
        RaidGimmickService.BlockPos bp = snap.breakerPos();
        if (bp != null) {
            RaidCell cell = resolveCellAtWorld(layout, bp.x(), bp.z());
            RaidModuleType type = cell != null ? layout.type(cell) : null;
            state.addText(
                    cell,
                    type,
                    new TextDisplaySpec(
                            TAG_BREAKER_LABEL,
                            bp.x() + 0.5,
                            bp.y() + 1.35,
                            bp.z() + 0.5,
                            "§e⚡ 電源ブレーカー（右クリック起動）",
                            0xAA221D10,
                            0.95f,
                            true));
            state.addBlock(
                    cell,
                    type,
                    new BlockDisplaySpec(
                            TAG_BREAKER_FRAME,
                            bp.x() + 0.5,
                            bp.y() + 0.92,
                            bp.z() + 0.5,
                            Material.WAXED_COPPER_GRATE,
                            null,
                            0.55f,
                            0.14f,
                            0.55f,
                            0f,
                            0f,
                            0f,
                            14,
                            false,
                            0f));
        }

        RaidGimmickService.BlockPos ap = snap.altarPos();
        if (ap != null) {
            RaidCell cell = resolveCellAtWorld(layout, ap.x(), ap.z());
            RaidModuleType type = cell != null ? layout.type(cell) : null;
            state.addItem(
                    cell,
                    type,
                    new ItemDisplaySpec(
                            TAG_ALTAR_CRYSTAL,
                            ap.x() + 0.5,
                            ap.y() + 1.45,
                            ap.z() + 0.5,
                            Material.AMETHYST_CLUSTER,
                            "FIXED",
                            0.78f,
                            0.78f,
                            0.78f,
                            0f,
                            0f,
                            0f,
                            15,
                            true,
                            0.10f));
            state.addText(
                    cell,
                    type,
                    new TextDisplaySpec(
                            TAG_ALTAR_LABEL,
                            ap.x() + 0.5,
                            ap.y() + 2.1,
                            ap.z() + 0.5,
                            "§5☠ 強欲の祭壇（敵強化＆報酬+35%）",
                            0xAA24102C,
                            0.95f,
                            true));
        }
    }

    private static void buildChestVisuals(
            BuilderState state,
            RaidLayout layout,
            List<RaidChestSpec> sortedChests,
            GimmickVisualSnapshot snap) {
        Set<RaidCell> vaultLabelPlacedCells = new HashSet<>();
        for (RaidChestSpec chest : sortedChests) {
            RaidCell cell = chest.cell();
            RaidModuleType type = layout.type(cell);
            RaidGimmickService.BlockPos pos =
                    new RaidGimmickService.BlockPos(chest.x(), chest.y(), chest.z());
            boolean lockedVault =
                    !snap.vaultUnlocked() && snap.lockedVaultChests().contains(pos);
            state.chestNodes.add(
                    new ChestVisualNode(
                            chest.x(), chest.y(), chest.z(), chest.lootTier(), lockedVault));

            String tag = chestTag(chest.x(), chest.y(), chest.z());
            Material markerMat;
            float markerScale;
            int brightness;
            switch (chest.lootTier()) {
                case TIER_4_ELITE_VAULT -> {
                    markerMat = Material.NETHER_STAR;
                    markerScale = 0.68f;
                    brightness = 15;
                }
                case TIER_3_VAULT -> {
                    markerMat = Material.GOLD_INGOT;
                    markerScale = 0.56f;
                    brightness = 14;
                }
                case TIER_2_ARCHIVE -> {
                    markerMat = Material.AMETHYST_SHARD;
                    markerScale = 0.50f;
                    brightness = 14;
                }
                default -> {
                    markerMat = Material.GOLD_NUGGET;
                    markerScale = 0.42f;
                    brightness = 13;
                }
            }

            state.addItem(
                    cell,
                    type,
                    new ItemDisplaySpec(
                            tag,
                            chest.x() + 0.5,
                            chest.y() + 1.22,
                            chest.z() + 0.5,
                            markerMat,
                            "GROUND",
                            markerScale,
                            markerScale,
                            markerScale,
                            0f,
                            0f,
                            0f,
                            brightness,
                            true,
                            0.08f));

            if (chest.lootTier() == RaidLootTier.TIER_4_ELITE_VAULT) {
                state.addText(
                        cell,
                        type,
                        new TextDisplaySpec(
                                tag,
                                chest.x() + 0.5,
                                chest.y() + 1.82,
                                chest.z() + 0.5,
                                "§6★ エリート金庫 ★",
                                0xAA261B0A,
                                0.90f,
                                true));
            }

            if (lockedVault) {
                state.addItem(
                        cell,
                        type,
                        new ItemDisplaySpec(
                                TAG_VAULT_LOCK,
                                chest.x() + 0.5,
                                chest.y() + 1.52,
                                chest.z() + 0.5,
                                Material.TRIPWIRE_HOOK,
                                "FIXED",
                                0.78f,
                                0.78f,
                                0.78f,
                                0f,
                                0f,
                                35f,
                                15,
                                true,
                                0.09f));
                if (vaultLabelPlacedCells.add(cell)) {
                    double lockTextY =
                            chest.lootTier() == RaidLootTier.TIER_4_ELITE_VAULT
                                    ? chest.y() + 2.22
                                    : chest.y() + 1.95;
                    state.addText(
                            cell,
                            type,
                            new TextDisplaySpec(
                                    TAG_VAULT_LOCK,
                                    chest.x() + 0.5,
                                    lockTextY,
                                    chest.z() + 0.5,
                                    "§c[施錠] 金庫（要: レイド鍵）",
                                    0xAA2B0D0D,
                                    0.95f,
                                    true));
                }
            }
        }
    }

    private static void buildThemedGeneralRoom(
            BuilderState state,
            RaidLayout layout,
            RaidCell cell,
            RaidModuleType type,
            RoomFrame frame,
            RaidFloorTheme theme,
            int floorY,
            List<RaidChestSpec> cellChests,
            SplitMix64 rng) {
        List<RaidDirection> solidWalls = nonDoorWalls(layout, cell);
        double mountY = Math.min(floorY + 2.2, floorY + frame.height - 1.0);
        double ceilingAccentY = floorY + frame.height - 0.6;

        switch (theme) {
            case FACILITY -> {
                int maxWallProps = type == RaidModuleType.CORRIDOR ? 1 : 2;
                int placed = 0;
                for (RaidDirection wall : solidWalls) {
                    if (placed >= maxWallProps) {
                        break;
                    }
                    WallMount mount = frame.wallMount(wall, 0.0, mountY);
                    if (!frame.containsInteriorXZ(mount.x, mount.z)) {
                        continue;
                    }
                    Material mat = FACILITY_WALL_ITEMS[rng.nextInt(FACILITY_WALL_ITEMS.length)];
                    state.addItem(
                            cell,
                            type,
                            new ItemDisplaySpec(
                                    "facility_wall_" + cellTagSuffix(cell) + "_" + placed,
                                    mount.x,
                                    mount.y,
                                    mount.z,
                                    mat,
                                    "FIXED",
                                    0.72f,
                                    0.72f,
                                    0.72f,
                                    0f,
                                    mount.rotYDeg,
                                    isFlatToolOrBadge(mat) ? 0f : 35f,
                                    12,
                                    false,
                                    0f));
                    placed++;
                }
                boolean litCore = type != RaidModuleType.CORRIDOR;
                state.addBlock(
                        cell,
                        type,
                        new BlockDisplaySpec(
                                "facility_duct_" + cellTagSuffix(cell),
                                frame.centerX,
                                ceilingAccentY,
                                frame.centerZ,
                                litCore ? Material.WAXED_COPPER_BULB : Material.WAXED_COPPER_GRATE,
                                litCore ? SPEC_COPPER_BULB_LIT : null,
                                0.55f,
                                0.38f,
                                0.55f,
                                0f,
                                45f,
                                0f,
                                litCore ? 14 : 12,
                                litCore,
                                litCore ? 0.04f : 0f));
            }
            case ARCHIVE -> {
                double floatMinY = Math.min(floorY + 3.5, floorY + frame.height - 1.0);
                double floatMaxY = Math.min(floorY + 4.3, floorY + frame.height - 0.65);
                double floatSpan = Math.max(0.0, floatMaxY - floatMinY);
                int floatCount = type == RaidModuleType.CORRIDOR ? 2 : 3;
                double orbit = Math.min(2.1, Math.max(0.6, (Math.min(frame.roomW, frame.roomD) - 4) * 0.28));
                for (int i = 0; i < floatCount; i++) {
                    double angle = Math.toRadians((i * (360.0 / floatCount)) + rng.nextInt(35));
                    double fx = frame.centerX + Math.cos(angle) * orbit;
                    double fz = frame.centerZ + Math.sin(angle) * orbit;
                    if (!frame.containsInteriorXZ(fx, fz)) {
                        fx = frame.centerX;
                        fz = frame.centerZ;
                    }
                    double fy = floatMinY + (floatSpan * ((i % 3) / 2.0));
                    Material mat = (i % 2 == 0) ? Material.ENCHANTED_BOOK : Material.AMETHYST_SHARD;
                    state.addItem(
                            cell,
                            type,
                            new ItemDisplaySpec(
                                    "archive_float_" + cellTagSuffix(cell) + "_" + i,
                                    fx,
                                    fy,
                                    fz,
                                    mat,
                                    "FIXED",
                                    mat == Material.ENCHANTED_BOOK ? 0.68f : 0.58f,
                                    mat == Material.ENCHANTED_BOOK ? 0.68f : 0.58f,
                                    mat == Material.ENCHANTED_BOOK ? 0.68f : 0.58f,
                                    0f,
                                    (float) (i * 90),
                                    0f,
                                    14,
                                    true,
                                    0.10f));
                }
                if (!solidWalls.isEmpty()) {
                    RaidDirection wall = solidWalls.get(rng.nextInt(solidWalls.size()));
                    WallMount mount = frame.wallMount(wall, 0.0, mountY);
                    if (frame.containsInteriorXZ(mount.x, mount.z)) {
                        Material relic = ARCHIVE_WALL_ITEMS[rng.nextInt(ARCHIVE_WALL_ITEMS.length)];
                        state.addItem(
                                cell,
                                type,
                                new ItemDisplaySpec(
                                        "archive_relic_" + cellTagSuffix(cell),
                                        mount.x,
                                        mount.y,
                                        mount.z,
                                        relic,
                                        "FIXED",
                                        0.66f,
                                        0.66f,
                                        0.66f,
                                        0f,
                                        mount.rotYDeg,
                                        relic == Material.BLAZE_ROD ? 30f : 0f,
                                        13,
                                        false,
                                        0f));
                    }
                }
            }
            case VAULT_FORGE -> {
                if (type == RaidModuleType.LOOT && !cellChests.isEmpty()) {
                    int pileIdx = 0;
                    for (RaidChestSpec chest : cellChests) {
                        double dx = (chest.x() + 0.5 < frame.centerX) ? 0.72 : -0.72;
                        double px = frame.clampInteriorX(chest.x() + 0.5 + dx);
                        double pz = frame.clampInteriorZ(chest.z() + 0.5);
                        Material treasureMat =
                                TREASURE_PILE_BLOCKS[
                                        (pileIdx + rng.nextInt(TREASURE_PILE_BLOCKS.length))
                                                % TREASURE_PILE_BLOCKS.length];
                        state.addBlock(
                                cell,
                                type,
                                new BlockDisplaySpec(
                                        "vault_treasure_" + cellTagSuffix(cell) + "_" + pileIdx,
                                        px,
                                        chest.y() + 0.15,
                                        pz,
                                        treasureMat,
                                        null,
                                        0.30f,
                                        0.30f,
                                        0.30f,
                                        0f,
                                        (float) (20 + rng.nextInt(50)),
                                        0f,
                                        14,
                                        false,
                                        0f));
                        pileIdx++;
                    }
                }
                int maxWallProps = type == RaidModuleType.CORRIDOR ? 1 : 2;
                int placed = 0;
                for (RaidDirection wall : solidWalls) {
                    if (placed >= maxWallProps) {
                        break;
                    }
                    WallMount mount = frame.wallMount(wall, 0.0, mountY);
                    if (!frame.containsInteriorXZ(mount.x, mount.z)) {
                        continue;
                    }
                    Material mat = VAULT_WALL_ITEMS[(placed + rng.nextInt(2)) % VAULT_WALL_ITEMS.length];
                    state.addItem(
                            cell,
                            type,
                            new ItemDisplaySpec(
                                    "vault_wall_" + cellTagSuffix(cell) + "_" + placed,
                                    mount.x,
                                    mount.y,
                                    mount.z,
                                    mat,
                                    "FIXED",
                                    0.78f,
                                    0.78f,
                                    0.78f,
                                    0f,
                                    mount.rotYDeg,
                                    mat == Material.GOLDEN_HELMET ? 0f : 30f,
                                    14,
                                    false,
                                    0f));
                    placed++;
                }
                state.addBlock(
                        cell,
                        type,
                        new BlockDisplaySpec(
                                "vault_ceiling_" + cellTagSuffix(cell),
                                frame.centerX,
                                ceilingAccentY,
                                frame.centerZ,
                                type == RaidModuleType.JUNCTION
                                        ? Material.GOLD_BLOCK
                                        : Material.GILDED_BLACKSTONE,
                                null,
                                0.48f,
                                0.48f,
                                0.48f,
                                45f,
                                0f,
                                45f,
                                14,
                                type == RaidModuleType.JUNCTION,
                                type == RaidModuleType.JUNCTION ? 0.06f : 0f));
            }
            case ABYSS_SANCTUM -> {
                double floatY = Math.min(floorY + 3.6, floorY + frame.height - 0.85);
                int crystalCount = type == RaidModuleType.CORRIDOR ? 1 : 2;
                double orbit = Math.min(2.0, Math.max(0.6, (Math.min(frame.roomW, frame.roomD) - 4) * 0.26));
                for (int i = 0; i < crystalCount; i++) {
                    double angle = Math.toRadians((i * (360.0 / crystalCount)) + rng.nextInt(45));
                    double fx = frame.centerX + Math.cos(angle) * orbit;
                    double fz = frame.centerZ + Math.sin(angle) * orbit;
                    if (!frame.containsInteriorXZ(fx, fz)) {
                        fx = frame.centerX;
                        fz = frame.centerZ;
                    }
                    Material mat = (i % 2 == 0) ? Material.AMETHYST_CLUSTER : Material.ENDER_EYE;
                    state.addItem(
                            cell,
                            type,
                            new ItemDisplaySpec(
                                    "abyss_float_" + cellTagSuffix(cell) + "_" + i,
                                    fx,
                                    floatY,
                                    fz,
                                    mat,
                                    "FIXED",
                                    0.72f,
                                    0.72f,
                                    0.72f,
                                    0f,
                                    (float) (i * 90),
                                    0f,
                                    15,
                                    true,
                                    0.11f));
                }
                if (!solidWalls.isEmpty()) {
                    RaidDirection wall = solidWalls.get(rng.nextInt(solidWalls.size()));
                    WallMount mount = frame.wallMount(wall, 0.0, mountY);
                    if (frame.containsInteriorXZ(mount.x, mount.z)) {
                        Material relic = ABYSS_WALL_ITEMS[rng.nextInt(ABYSS_WALL_ITEMS.length)];
                        state.addItem(
                                cell,
                                type,
                                new ItemDisplaySpec(
                                        "abyss_wall_" + cellTagSuffix(cell),
                                        mount.x,
                                        mount.y,
                                        mount.z,
                                        relic,
                                        "FIXED",
                                        0.72f,
                                        0.72f,
                                        0.72f,
                                        0f,
                                        mount.rotYDeg,
                                        0f,
                                        15,
                                        false,
                                        0f));
                    }
                }
                state.addBlock(
                        cell,
                        type,
                        new BlockDisplaySpec(
                                "abyss_ceiling_" + cellTagSuffix(cell),
                                frame.centerX,
                                ceilingAccentY,
                                frame.centerZ,
                                type == RaidModuleType.JUNCTION
                                        ? Material.AMETHYST_BLOCK
                                        : Material.CRYING_OBSIDIAN,
                                null,
                                0.50f,
                                0.50f,
                                0.50f,
                                45f,
                                0f,
                                45f,
                                15,
                                type == RaidModuleType.JUNCTION,
                                type == RaidModuleType.JUNCTION ? 0.07f : 0f));
            }
        }
    }

    private static List<double[]> computeBossPillarMounts(
            RoomFrame frame, int floorY, double mountY) {
        int[][] corners = {
            {frame.rx0 + 2, frame.rz0 + 2},
            {frame.rx1 - 2, frame.rz0 + 2},
            {frame.rx0 + 2, frame.rz1 - 2},
            {frame.rx1 - 2, frame.rz1 - 2}
        };
        List<double[]> mounts = new ArrayList<>(4);
        for (int[] corner : corners) {
            int px = corner[0];
            int pz = corner[1];
            if (px <= frame.rx0 || px >= frame.rx1 || pz <= frame.rz0 || pz >= frame.rz1) {
                continue;
            }
            double wx = frame.ox + px + 0.5;
            double wz = frame.oz + pz + 0.5;
            double vx = frame.centerX - wx;
            double vz = frame.centerZ - wz;
            double len = Math.hypot(vx, vz);
            if (len < 1e-3) {
                continue;
            }
            double mx = wx + (vx / len) * 1.08;
            double mz = wz + (vz / len) * 1.08;
            if (!frame.containsInteriorXZ(mx, mz)
                    || violatesBossCentralZone(
                            mx, mountY, mz, frame.centerX, frame.centerZ, floorY)) {
                continue;
            }
            double yawDeg = Math.toDegrees(Math.atan2(frame.centerX - mx, frame.centerZ - mz));
            mounts.add(new double[] {mx, mz, yawDeg});
        }
        return mounts;
    }

    private static void addBossBlock(
            BuilderState state,
            RaidCell cell,
            RoomFrame frame,
            int floorY,
            BlockDisplaySpec spec) {
        if (violatesBossCentralZone(
                spec.x(), spec.y(), spec.z(), frame.centerX, frame.centerZ, floorY)) {
            return;
        }
        if (!frame.containsInteriorXZ(spec.x(), spec.z())
                || spec.y() < floorY + 1.0
                || spec.y() > floorY + frame.height) {
            return;
        }
        state.addBlock(cell, RaidModuleType.BOSS_ARENA, spec);
    }

    private static void addBossItem(
            BuilderState state,
            RaidCell cell,
            RoomFrame frame,
            int floorY,
            ItemDisplaySpec spec) {
        if (violatesBossCentralZone(
                spec.x(), spec.y(), spec.z(), frame.centerX, frame.centerZ, floorY)) {
            return;
        }
        if (!frame.containsInteriorXZ(spec.x(), spec.z())
                || spec.y() < floorY + 1.0
                || spec.y() > floorY + frame.height) {
            return;
        }
        state.addItem(cell, RaidModuleType.BOSS_ARENA, spec);
    }

    private static void addBossText(
            BuilderState state,
            RaidCell cell,
            RoomFrame frame,
            int floorY,
            TextDisplaySpec spec) {
        if (violatesBossCentralZone(
                spec.x(), spec.y(), spec.z(), frame.centerX, frame.centerZ, floorY)) {
            return;
        }
        if (!frame.containsInteriorXZ(spec.x(), spec.z())
                || spec.y() < floorY + 1.0
                || spec.y() > floorY + frame.height) {
            return;
        }
        state.addText(cell, RaidModuleType.BOSS_ARENA, spec);
    }

    private static RaidFloorTheme resolveTheme(RaidLayout layout, RaidCell cell) {
        if (cell.theme() != null) {
            return cell.theme();
        }
        RaidFloorTheme byFloor = RaidFloorTheme.forFloor(cell.floor(), layout.floorCount());
        return byFloor != null ? byFloor : RaidFloorTheme.FACILITY;
    }

    private static RaidCell resolveCellAtWorld(RaidLayout layout, int worldX, int worldZ) {
        int stride = Math.max(1, layout.cellStride());
        int sepX = layout.floorSeparationX();
        int spanX = layout.width() * stride;
        for (int f = 0; f < layout.floorCount(); f++) {
            int floorOriginX = RaidCoordinates.floorOriginX(f, sepX);
            if (worldX >= floorOriginX && worldX < floorOriginX + spanX) {
                int cx = Math.floorDiv(worldX - floorOriginX, stride);
                int cz = Math.floorDiv(worldZ, stride);
                return layout.cellAt(f, cx, cz);
            }
        }
        return null;
    }

    private static List<RaidDirection> nonDoorWalls(RaidLayout layout, RaidCell cell) {
        Set<RaidDirection> connected = layout.connections(cell);
        List<RaidDirection> result = new ArrayList<>(4);
        for (RaidDirection dir : RaidDirection.values()) {
            if (!connected.contains(dir)) {
                result.add(dir);
            }
        }
        return result;
    }

    private static boolean isFlatToolOrBadge(Material mat) {
        return mat == Material.SHIELD || mat == Material.CLOCK || mat == Material.COMPASS;
    }

    private static String cellTagSuffix(RaidCell cell) {
        return cell.floor() + "_" + cell.x() + "_" + cell.z();
    }

    private static int clampBrightness(int value) {
        return Math.max(0, Math.min(15, value));
    }

    private static SplitMix64 cellRng(long layoutSeed, RaidTier tier, RaidCell cell) {
        long s = layoutSeed ^ DECOR_SEED_SALT;
        s ^= (long) (tier.ordinal() + 1) * 0x9E3779B97F4A7C15L;
        s ^= (long) (cell.floor() + 1) * 0xBF58476D1CE4E5B9L;
        s ^= (long) (cell.x() + 17) * 0x94D049BB133111EBL;
        s ^= (long) (cell.z() + 31) * 0x517CC1B727220A95L;
        return new SplitMix64(s);
    }

    private record WallMount(double x, double y, double z, float rotYDeg) {}

    private static final class RoomFrame {
        final int ox;
        final int oz;
        final int rx0;
        final int rx1;
        final int rz0;
        final int rz1;
        final int roomW;
        final int roomD;
        final int height;
        final double centerX;
        final double centerZ;
        final double minInteriorX;
        final double maxInteriorX;
        final double minInteriorZ;
        final double maxInteriorZ;

        private RoomFrame(
                int ox,
                int oz,
                int rx0,
                int rx1,
                int rz0,
                int rz1,
                int roomW,
                int roomD,
                int height,
                double centerX,
                double centerZ) {
            this.ox = ox;
            this.oz = oz;
            this.rx0 = rx0;
            this.rx1 = rx1;
            this.rz0 = rz0;
            this.rz1 = rz1;
            this.roomW = roomW;
            this.roomD = roomD;
            this.height = height;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.minInteriorX = ox + rx0 + 1.0 + 0.25;
            this.maxInteriorX = ox + rx1 - 0.25;
            this.minInteriorZ = oz + rz0 + 1.0 + 0.25;
            this.maxInteriorZ = oz + rz1 - 0.25;
        }

        static RoomFrame of(RaidLayout layout, RaidCell cell, int floorY) {
            int stride = Math.max(1, layout.cellStride());
            int sepX = layout.floorSeparationX();
            int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), stride, sepX);
            int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
            RaidRoomSize roomSize = layout.roomSize(cell);
            int roomW = Math.min(stride, roomSize.width());
            int roomD = Math.min(stride, roomSize.depth());
            int rx0 = (stride - roomW) / 2;
            int rx1 = rx0 + roomW - 1;
            int rz0 = (stride - roomD) / 2;
            int rz1 = rz0 + roomD - 1;
            int height =
                    RaidRoomHeight.interiorHeightForCell(
                            layout,
                            cell,
                            RaidRoomHeight.DEFAULT_INTERIOR_HEIGHT,
                            layout.floorCount() < 2);
            double cx = RaidCoordinates.cellCenterX(cell, stride, sepX);
            double cz = RaidCoordinates.cellCenterZ(cell, stride);
            return new RoomFrame(ox, oz, rx0, rx1, rz0, rz1, roomW, roomD, height, cx, cz);
        }

        WallMount wallMount(RaidDirection wall, double lateralOffset, double y) {
            return switch (wall) {
                case NORTH ->
                        new WallMount(
                                centerX + lateralOffset, y, oz + rz0 + 1.0 + WALL_INSET, 0f);
                case SOUTH ->
                        new WallMount(
                                centerX - lateralOffset, y, oz + rz1 - WALL_INSET, 180f);
                case WEST ->
                        new WallMount(
                                ox + rx0 + 1.0 + WALL_INSET, y, centerZ - lateralOffset, 90f);
                case EAST ->
                        new WallMount(
                                ox + rx1 - WALL_INSET, y, centerZ + lateralOffset, 270f);
            };
        }

        boolean containsInteriorXZ(double x, double z) {
            return x >= minInteriorX
                    && x <= maxInteriorX
                    && z >= minInteriorZ
                    && z <= maxInteriorZ;
        }

        double clampInteriorX(double x) {
            return Math.max(minInteriorX, Math.min(maxInteriorX, x));
        }

        double clampInteriorZ(double z) {
            return Math.max(minInteriorZ, Math.min(maxInteriorZ, z));
        }
    }

    private static final class BuilderState {
        final List<BlockDisplaySpec> blockDisplays = new ArrayList<>();
        final List<ItemDisplaySpec> itemDisplays = new ArrayList<>();
        final List<TextDisplaySpec> textDisplays = new ArrayList<>();
        final List<AmbientNode> ambientNodes = new ArrayList<>();
        final List<ChestVisualNode> chestNodes = new ArrayList<>();
        final List<ExtractBeamNode> extractBeams = new ArrayList<>();
        final Map<RaidCell, Integer> perRoomCount = new HashMap<>();
        int totalDisplays;

        boolean tryReserve(RaidCell cell, RaidModuleType type) {
            if (totalDisplays >= MAX_TOTAL_DISPLAYS) {
                return false;
            }
            if (cell != null) {
                int cap = roomDisplayCap(type);
                int used = perRoomCount.getOrDefault(cell, 0);
                if (used >= cap) {
                    return false;
                }
                perRoomCount.put(cell, used + 1);
            }
            totalDisplays++;
            return true;
        }

        void addBlock(RaidCell cell, RaidModuleType type, BlockDisplaySpec spec) {
            if (tryReserve(cell, type)) {
                blockDisplays.add(spec);
            }
        }

        void addItem(RaidCell cell, RaidModuleType type, ItemDisplaySpec spec) {
            if (tryReserve(cell, type)) {
                itemDisplays.add(spec);
            }
        }

        void addText(RaidCell cell, RaidModuleType type, TextDisplaySpec spec) {
            if (tryReserve(cell, type)) {
                textDisplays.add(spec);
            }
        }
    }

    private static final class SplitMix64 {
        private long state;

        SplitMix64(long seed) {
            this.state = seed;
        }

        long nextLong() {
            long z = (state += 0x9E3779B97F4A7C15L);
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }

        int nextInt(int bound) {
            if (bound <= 1) {
                return 0;
            }
            return (int) Long.remainderUnsigned(nextLong(), bound);
        }
    }
}
