package dev.fugu.raid;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Lethal-Company-style multi-floor spanning tree with loops, elevator shaft, and variable room sizes. */
public final class RaidLayoutGenerator {
    private static final double LOOP_CHANCE = 0.18;

    private RaidLayoutGenerator() {}

    /** Legacy single-floor 16x16 layout generator for P2 compatibility. */
    public static RaidLayout generate(int width, int depth, long seed) {
        return generate(
                width,
                depth,
                1,
                16,
                16,
                Math.max(128, width * 16 + 32),
                seed,
                false);
    }

    public static RaidLayout generate(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            long seed) {
        return generate(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                seed,
                true);
    }

    /** Tier-aware convenience overload (B-230); secondary extract defaults to {@code true}. */
    public static RaidLayout generate(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            long seed,
            RaidTier tier) {
        return generate(
                width, depth, floorCount, minRoomSize, maxRoomSize, floorSeparationX, seed,
                true, tier);
    }

    public static RaidLayout generate(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            long seed,
            boolean secondaryExtract) {
        return generate(
                width, depth, floorCount, minRoomSize, maxRoomSize, floorSeparationX, seed,
                secondaryExtract, null);
    }

    /**
     * Tier-aware generation (B-230). A {@code null} tier keeps the legacy behaviour; for
     * {@code TIER_1}/{@code TIER_2} the T4-only {@code TIER_4_ELITE_VAULT} templates are
     * excluded from every cell's candidate pool, while T3/T4 generation is unchanged.
     */
    public static RaidLayout generate(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            long seed,
            boolean secondaryExtract,
            RaidTier tier) {
        if (width < 2 || depth < 2) {
            throw new IllegalArgumentException("width/depth must be >= 2");
        }
        if (floorCount < 1) {
            throw new IllegalArgumentException("floorCount must be >= 1");
        }
        if (minRoomSize < RaidRoomSize.MIN_SIZE
                || maxRoomSize > RaidRoomSize.MAX_SIZE
                || minRoomSize > maxRoomSize) {
            throw new IllegalArgumentException(
                    "minRoomSize/maxRoomSize must be within 8..25 and min <= max");
        }
        if (floorSeparationX < width * maxRoomSize) {
            throw new IllegalArgumentException(
                    "floorSeparationX must be >= width * maxRoomSize");
        }

        RaidCell entrance = new RaidCell(0, 0, 0);
        RaidCell exit = new RaidCell(floorCount - 1, width - 1, depth - 1);
        List<RaidCell> cells = new ArrayList<>(floorCount * width * depth);
        Map<RaidCell, EnumSet<RaidDirection>> links = new LinkedHashMap<>();

        for (int floor = 0; floor < floorCount; floor++) {
            List<RaidCell> floorCells = new ArrayList<>(width * depth);
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    RaidCell cell = new RaidCell(floor, x, z);
                    cells.add(cell);
                    floorCells.add(cell);
                    links.put(cell, EnumSet.noneOf(RaidDirection.class));
                }
            }

            Random floorRandom = new Random(seed ^ (floor * 0x9E3779B97F4A7C15L));
            RaidCell start = new RaidCell(floor, 0, 0);
            Set<RaidCell> visited = new HashSet<>();
            Deque<RaidCell> stack = new ArrayDeque<>();
            stack.push(start);
            visited.add(start);
            while (!stack.isEmpty()) {
                RaidCell current = stack.peek();
                List<RaidDirection> candidates = new ArrayList<>(4);
                for (RaidDirection direction : RaidDirection.values()) {
                    RaidCell next = current.plus(direction);
                    if (next.x() >= 0
                            && next.x() < width
                            && next.z() >= 0
                            && next.z() < depth
                            && !visited.contains(next)) {
                        candidates.add(direction);
                    }
                }
                if (candidates.isEmpty()) {
                    stack.pop();
                    continue;
                }
                RaidDirection direction = candidates.get(floorRandom.nextInt(candidates.size()));
                RaidCell next = current.plus(direction);
                link(links, current, direction);
                visited.add(next);
                stack.push(next);
            }

            for (RaidCell cell : floorCells) {
                for (RaidDirection direction : List.of(RaidDirection.EAST, RaidDirection.SOUTH)) {
                    RaidCell next = cell.plus(direction);
                    if (next.x() < 0
                            || next.x() >= width
                            || next.z() < 0
                            || next.z() >= depth) {
                        continue;
                    }
                    if (links.get(cell).contains(direction)) {
                        continue;
                    }
                    if (floorRandom.nextDouble() < LOOP_CHANCE) {
                        link(links, cell, direction);
                    }
                }
            }
        }

        List<RaidCell> elevatorCells = List.of();
        Set<RaidCell> elevatorSet = Set.of();
        if (floorCount >= 2) {
            List<int[]> shaftCandidates = new ArrayList<>(width * depth - 2);
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    if ((x == 0 && z == 0) || (x == width - 1 && z == depth - 1)) {
                        continue;
                    }
                    shaftCandidates.add(new int[] {x, z});
                }
            }
            int[] chosen =
                    shaftCandidates.get(
                            new Random(seed ^ 0x517CC1B727220A95L)
                                    .nextInt(shaftCandidates.size()));
            List<RaidCell> shaft = new ArrayList<>(floorCount);
            for (int floor = 0; floor < floorCount; floor++) {
                shaft.add(new RaidCell(floor, chosen[0], chosen[1]));
            }
            elevatorCells = List.copyOf(shaft);
            elevatorSet = new HashSet<>(shaft);
        }

        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        for (Map.Entry<RaidCell, EnumSet<RaidDirection>> entry : links.entrySet()) {
            connections.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }

        Map<RaidCell, RaidModuleType> types = new HashMap<>(cells.size() * 2);
        List<RaidCell> promotableCorridors = new ArrayList<>();
        List<RaidCell> promotableAny = new ArrayList<>();
        int lootCount = 0;
        for (RaidCell cell : cells) {
            RaidModuleType type;
            if (cell.equals(entrance)) {
                type = RaidModuleType.ENTRANCE;
            } else if (cell.equals(exit)) {
                type = RaidModuleType.EXIT;
            } else if (elevatorSet.contains(cell)) {
                type = RaidModuleType.ELEVATOR;
            } else {
                int degree = connections.get(cell).size();
                if (degree <= 1) {
                    type = RaidModuleType.LOOT;
                    lootCount++;
                } else if (degree == 2) {
                    type = RaidModuleType.CORRIDOR;
                    promotableCorridors.add(cell);
                    promotableAny.add(cell);
                } else {
                    type = RaidModuleType.JUNCTION;
                    promotableAny.add(cell);
                }
            }
            types.put(cell, type);
        }

        if (lootCount == 0 && !promotableAny.isEmpty()) {
            List<RaidCell> pool = promotableCorridors.isEmpty() ? promotableAny : promotableCorridors;
            RaidCell promoted =
                    pool.get(new Random(seed ^ 0xD6E8FEB86659FD93L).nextInt(pool.size()));
            types.put(promoted, RaidModuleType.LOOT);
            lootCount++;
        }

        if (secondaryExtract) {
            placeSecondaryExit(cells, types, floorCount, lootCount, seed);
        }

        if (floorCount >= 2) {
            placeBossArena(cells, types, exit, floorCount, seed);
        }

        Map<RaidCell, RaidRoomSize> roomSizes = new LinkedHashMap<>(cells.size() * 2);
        for (RaidCell cell : cells) {
            RaidModuleType type = types.get(cell);
            roomSizes.put(cell, determineRoomSize(seed, cell, type, minRoomSize, maxRoomSize));
        }

        if (floorCount >= 2) {
            Map<RaidCell, RaidCell> enrichedByCoord = new LinkedHashMap<>(cells.size() * 2);
            List<RaidCell> assignedCells = new ArrayList<>(cells.size());
            for (RaidCell cell : cells) {
                RaidFloorTheme theme = RaidFloorTheme.forFloor(cell.floor(), floorCount);
                RaidModuleType type = types.get(cell);
                long roomSeed = RaidRoomCatalog.roomSeed(seed, cell.floor(), cell.x(), cell.z());
                RaidRoomTemplate template =
                        RaidRoomCatalog.selectTemplate(theme, type, roomSeed, tier);
                RaidCell enriched = cell.withTemplate(theme, template.id());
                enrichedByCoord.put(cell, enriched);
                assignedCells.add(enriched);
            }

            Map<RaidCell, Set<RaidDirection>> assignedConnections =
                    new LinkedHashMap<>(connections.size() * 2);
            for (Map.Entry<RaidCell, Set<RaidDirection>> entry : connections.entrySet()) {
                assignedConnections.put(enrichedByCoord.get(entry.getKey()), entry.getValue());
            }
            Map<RaidCell, RaidModuleType> assignedTypes = new LinkedHashMap<>(types.size() * 2);
            for (Map.Entry<RaidCell, RaidModuleType> entry : types.entrySet()) {
                assignedTypes.put(enrichedByCoord.get(entry.getKey()), entry.getValue());
            }
            Map<RaidCell, RaidRoomSize> assignedRoomSizes =
                    new LinkedHashMap<>(roomSizes.size() * 2);
            for (Map.Entry<RaidCell, RaidRoomSize> entry : roomSizes.entrySet()) {
                assignedRoomSizes.put(enrichedByCoord.get(entry.getKey()), entry.getValue());
            }
            List<RaidCell> assignedElevators = new ArrayList<>(elevatorCells.size());
            for (RaidCell elev : elevatorCells) {
                assignedElevators.add(enrichedByCoord.get(elev));
            }
            return new RaidLayout(
                    width,
                    depth,
                    floorCount,
                    minRoomSize,
                    maxRoomSize,
                    floorSeparationX,
                    seed,
                    enrichedByCoord.get(entrance),
                    enrichedByCoord.get(exit),
                    assignedCells,
                    assignedConnections,
                    assignedTypes,
                    assignedRoomSizes,
                    assignedElevators);
        }

        return new RaidLayout(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                seed,
                entrance,
                exit,
                cells,
                connections,
                types,
                roomSizes,
                elevatorCells);
    }

    private static RaidRoomSize determineRoomSize(
            long seed, RaidCell cell, RaidModuleType type, int minRoomSize, int maxRoomSize) {
        int recMin;
        int recMax;
        switch (type) {
            case CORRIDOR -> {
                recMin = 8;
                recMax = 12;
            }
            case ELEVATOR -> {
                recMin = 10;
                recMax = 14;
            }
            case LOOT -> {
                recMin = 10;
                recMax = 15;
            }
            case ENTRANCE, EXIT -> {
                recMin = 14;
                recMax = 18;
            }
            case SECONDARY_EXIT -> {
                recMin = 12;
                recMax = 16;
            }
            case JUNCTION -> {
                recMin = 16;
                recMax = 25;
            }
            case BOSS_ARENA -> {
                recMin = 20;
                recMax = 25;
            }
            default -> {
                recMin = minRoomSize;
                recMax = maxRoomSize;
            }
        }
        int lo;
        int hi;
        if (recMax < minRoomSize) {
            lo = minRoomSize;
            hi = minRoomSize;
        } else if (recMin > maxRoomSize) {
            lo = maxRoomSize;
            hi = maxRoomSize;
        } else {
            lo = Math.max(recMin, minRoomSize);
            hi = Math.min(recMax, maxRoomSize);
        }
        if (lo == hi) {
            return new RaidRoomSize(lo, lo);
        }
        long cellSeed =
                seed
                        ^ (cell.floor() * 0x9E3779B97F4A7C15L)
                        ^ (cell.x() * 0xBF58476D1CE4E5B9L)
                        ^ (cell.z() * 0x94D049BB133111EBL);
        Random sizeRng = new Random(cellSeed);
        int span = hi - lo + 1;
        int w = lo + sizeRng.nextInt(span);
        int d = lo + sizeRng.nextInt(span);
        return new RaidRoomSize(w, d);
    }

    private static void placeSecondaryExit(
            List<RaidCell> cells,
            Map<RaidCell, RaidModuleType> types,
            int floorCount,
            int lootCount,
            long seed) {
        int secFloor = Math.max(0, floorCount - 2);
        int totalLoot = lootCount;
        List<RaidCell> candidates = new ArrayList<>();
        for (RaidCell cell : cells) {
            if (cell.floor() != secFloor) {
                continue;
            }
            RaidModuleType type = types.get(cell);
            if (type == RaidModuleType.ENTRANCE
                    || type == RaidModuleType.EXIT
                    || type == RaidModuleType.ELEVATOR
                    || type == RaidModuleType.SECONDARY_EXIT) {
                continue;
            }
            if (type == RaidModuleType.LOOT && totalLoot <= 1) {
                continue;
            }
            candidates.add(cell);
        }
        if (candidates.isEmpty()) {
            throw new IllegalStateException(
                    "No candidate cell for SECONDARY_EXIT on floor "
                            + secFloor
                            + " while keeping at least 1 LOOT room");
        }
        RaidCell chosen =
                candidates.get(
                        new Random(seed ^ 0xA24BAED4963EE407L).nextInt(candidates.size()));
        types.put(chosen, RaidModuleType.SECONDARY_EXIT);
    }

    private static void placeBossArena(
            List<RaidCell> cells,
            Map<RaidCell, RaidModuleType> types,
            RaidCell exit,
            int floorCount,
            long seed) {
        int topFloor = floorCount - 1;
        int totalLoot = 0;
        for (RaidModuleType type : types.values()) {
            if (type == RaidModuleType.LOOT) {
                totalLoot++;
            }
        }
        List<RaidCell> candidates = new ArrayList<>();
        int bestDistance = Integer.MAX_VALUE;
        for (RaidCell cell : cells) {
            if (cell.floor() != topFloor) {
                continue;
            }
            RaidModuleType type = types.get(cell);
            if (type == RaidModuleType.ENTRANCE
                    || type == RaidModuleType.EXIT
                    || type == RaidModuleType.ELEVATOR
                    || type == RaidModuleType.SECONDARY_EXIT
                    || type == RaidModuleType.BOSS_ARENA) {
                continue;
            }
            if (type == RaidModuleType.LOOT && totalLoot <= 1) {
                continue;
            }
            int distance = Math.abs(cell.x() - exit.x()) + Math.abs(cell.z() - exit.z());
            if (distance < bestDistance) {
                bestDistance = distance;
                candidates.clear();
                candidates.add(cell);
            } else if (distance == bestDistance) {
                candidates.add(cell);
            }
        }
        if (candidates.isEmpty()) {
            throw new IllegalStateException(
                    "No candidate cell for BOSS_ARENA on top floor "
                            + topFloor
                            + " while keeping at least 1 LOOT room");
        }
        List<RaidCell> nonLoot = new ArrayList<>();
        for (RaidCell c : candidates) {
            if (types.get(c) != RaidModuleType.LOOT) {
                nonLoot.add(c);
            }
        }
        List<RaidCell> pool = nonLoot.isEmpty() ? candidates : nonLoot;
        RaidCell chosen =
                pool.get(new Random(seed ^ 0xB055A4E9A13579BFL).nextInt(pool.size()));
        types.put(chosen, RaidModuleType.BOSS_ARENA);
    }

    private static void link(
            Map<RaidCell, EnumSet<RaidDirection>> links,
            RaidCell cell,
            RaidDirection direction) {
        RaidCell next = cell.plus(direction);
        links.get(cell).add(direction);
        links.get(next).add(direction.opposite());
    }
}
