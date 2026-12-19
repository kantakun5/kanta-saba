package dev.fugu.qol.feature.light;

import com.destroystokyo.paper.event.player.PlayerSetSpawnEvent;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerBedStore;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Bed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;

/**
 * Q-17 MultipleBedSpawn (B-243a §3.1): remembers up to 5 beds (world + {@code Bed.Part.HEAD}
 * coordinates, {@code bed_gen} newest-first) and, on death respawn only, rewrites the respawn
 * point to the newest usable bed when all 7 contract conditions hold. The rewrite is a single
 * {@code HIGH} decision over one consistent snapshot; any unknown (unloaded chunk, SPI UNKNOWN,
 * generation drift, missing permission proof) delegates to the vanilla respawn untouched, while
 * definite ineligibility (non-bed, mismatched pair, OWNED, out of border, no safe landing)
 * merely skips to the next candidate.
 */
public final class MultiBedRespawnFeature implements Listener {

    /** Materials that make a feet/head cell definitively unsafe (16). */
    static final Set<String> DANGEROUS_CELL_MATERIALS =
            Set.of(
                    "LAVA", "WATER", "FIRE", "SOUL_FIRE", "CAMPFIRE", "SOUL_CAMPFIRE", "MAGMA_BLOCK",
                    "SWEET_BERRY_BUSH", "POWDER_SNOW", "WITHER_ROSE", "COBWEB", "POINTED_DRIPSTONE",
                    "CACTUS", "NETHER_PORTAL", "END_PORTAL", "END_GATEWAY");

    /** Materials that make a support cell definitively unsafe (5). */
    static final Set<String> DANGEROUS_FLOOR_MATERIALS =
            Set.of("MAGMA_BLOCK", "CAMPFIRE", "SOUL_CAMPFIRE", "CACTUS", "POINTED_DRIPSTONE");

    /** Horizontal neighbour offsets in fixed order NORTH, EAST, SOUTH, WEST. */
    static final int[][] HORIZONTAL_ORDER = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    /** Deterministic 11 landing candidates: HEAD 4 horizontal, FOOT remaining 3, HEAD 4 diagonal. */
    public static List<int[]> landingCandidates(int headX, int headZ, int footX, int footZ) {
        List<int[]> out = new ArrayList<>(11);
        Set<String> headCell = Set.of(headX + "," + headZ);
        for (int[] d : HORIZONTAL_ORDER) {
            out.add(new int[] {headX + d[0], headZ + d[1]});
        }
        for (int[] d : HORIZONTAL_ORDER) {
            int cx = footX + d[0];
            int cz = footZ + d[1];
            if (headCell.contains(cx + "," + cz)) {
                continue; // the HEAD cell itself is not a landing candidate for FOOT
            }
            out.add(new int[] {cx, cz});
        }
        out.add(new int[] {headX + 1, headZ - 1}); // NORTH_EAST
        out.add(new int[] {headX - 1, headZ - 1}); // NORTH_WEST
        out.add(new int[] {headX + 1, headZ + 1}); // SOUTH_EAST
        out.add(new int[] {headX - 1, headZ + 1}); // SOUTH_WEST
        return out;
    }

    public static boolean isDangerousCellMaterial(String materialName) {
        return materialName != null && DANGEROUS_CELL_MATERIALS.contains(materialName);
    }

    public static boolean isDangerousFloorMaterial(String materialName) {
        return materialName != null && DANGEROUS_FLOOR_MATERIALS.contains(materialName);
    }

    /** Pure landing safety predicate (support + feet + head + border). */
    public static boolean isSafeLanding(
            boolean supportSolid,
            boolean supportPassable,
            String supportMaterial,
            boolean feetPassable,
            String feetMaterial,
            boolean headPassable,
            String headMaterial,
            boolean insideBorder) {
        if (!insideBorder) {
            return false;
        }
        if (!supportSolid || supportPassable || isDangerousFloorMaterial(supportMaterial)) {
            return false;
        }
        if (!feetPassable || !headPassable) {
            return false;
        }
        return !isDangerousCellMaterial(feetMaterial) && !isDangerousCellMaterial(headMaterial);
    }

    /**
     * Pure HEAD normalization offsets: given the clicked bed cell, returns {@code {dx,dz}} from
     * that cell to the HEAD cell (FOOT steps toward facing), or {@code null}/zero for HEAD/unknown.
     */
    public static int[] headOffset(String bedPartName, String facingName) {
        if ("HEAD".equals(bedPartName)) {
            return new int[] {0, 0};
        }
        if (!"FOOT".equals(bedPartName) || facingName == null) {
            return null;
        }
        return switch (facingName) {
            case "NORTH" -> new int[] {0, -1};
            case "SOUTH" -> new int[] {0, 1};
            case "EAST" -> new int[] {1, 0};
            case "WEST" -> new int[] {-1, 0};
            default -> null;
        };
    }

    /** Pure preliminary gate for conditions (1)-(3) of the HIGH decision. */
    public record PreliminaryInput(
            boolean deathReason,
            boolean playerWorldKnown,
            boolean playerWorldExcluded,
            boolean deathWorldKnown,
            boolean deathWorldExcluded,
            boolean bedSpawn,
            boolean anchorSpawn,
            boolean respawnUnchangedSinceLowest,
            boolean defaultWorldUsable,
            boolean respawnInDefaultWorld,
            boolean withinSpawnRadius) {}

    public static boolean preliminaryPasses(PreliminaryInput in) {
        if (in == null || !in.deathReason()) {
            return false;
        }
        if (!in.playerWorldKnown() || in.playerWorldExcluded()) {
            return false;
        }
        if (!in.deathWorldKnown() || in.deathWorldExcluded()) {
            return false;
        }
        if (in.bedSpawn() || in.anchorSpawn()) {
            return false;
        }
        if (!in.respawnUnchangedSinceLowest()) {
            return false;
        }
        return in.defaultWorldUsable() && in.respawnInDefaultWorld() && in.withinSpawnRadius();
    }

    /**
     * Pure probe-cell closure for one bed pair: HEAD and FOOT cells plus their 6-face
     * neighbourhoods (unique, insertion-ordered). Coordinates are computed arithmetically so
     * no block reference is needed before the chunk-load pre-check.
     */
    public static List<int[]> bedProbeCells(
            int headX, int headY, int headZ, int footX, int footY, int footZ) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<int[]> out = new ArrayList<>();
        addProbeCell(seen, out, headX, headY, headZ);
        addProbeCell(seen, out, footX, footY, footZ);
        int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] f : faces) {
            addProbeCell(seen, out, headX + f[0], headY + f[1], headZ + f[2]);
            addProbeCell(seen, out, footX + f[0], footY + f[1], footZ + f[2]);
        }
        return out;
    }

    private static void addProbeCell(Set<String> seen, List<int[]> out, int x, int y, int z) {
        if (seen.add(x + "," + y + "," + z)) {
            out.add(new int[] {x, y, z});
        }
    }

    /** Pure chunk-closure predicate over cell coordinates (predicate failures read as unloaded). */
    public static boolean allChunksLoadedForCells(int[][] cells, BiPredicate<Integer, Integer> chunkLoaded) {
        if (cells == null || chunkLoaded == null) {
            return false;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int[] cell : cells) {
            if (cell == null || cell.length < 3) {
                continue;
            }
            int cx = cell[0] >> 4;
            int cz = cell[2] >> 4;
            if (!seen.add(cx + "," + cz)) {
                continue;
            }
            boolean loaded;
            try {
                loaded = chunkLoaded.test(cx, cz);
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
            if (!loaded) {
                return false;
            }
        }
        return true;
    }

    public static boolean withinSpawnRadius(double dx, double dz, int radius) {
        int limit = Math.max(0, radius) + 1;
        return Math.abs(dx) <= limit && Math.abs(dz) <= limit;
    }

    /** Cell probe outcome during candidate exploration. */
    enum CellVerdict {
        PROVEN_UNOWNED,
        OWNED,
        UNLOADED,
        UNKNOWN
    }

    /** Consistent per-player snapshot: spi version + latest bed gen + newest-first beds. */
    record BedSnapshot(long spiDirectoryVersion, long latestBedGen, List<PlayerBedStore.BedRow> beds) {}

    /** LOWEST-observed vanilla respawn location (world + exact coords). */
    record ObservedLocation(UUID worldId, double x, double y, double z) {
        boolean matches(Location loc) {
            return loc != null
                    && loc.getWorld() != null
                    && worldId.equals(loc.getWorld().getUID())
                    && Double.compare(x, loc.getX()) == 0
                    && Double.compare(y, loc.getY()) == 0
                    && Double.compare(z, loc.getZ()) == 0;
        }
    }

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final PlayerBedStore bedStore;
    private final LightQolPorts.Ports ports;
    private final Supplier<Boolean> intakeOpenSupplier;
    private final LongSupplier spiGenerationSupplier;
    private final ConcurrentHashMap<UUID, BedSnapshot> snapshotByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> spiVersionByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastRecordMsByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ObservedLocation> observedByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, UUID> deathWorldByPlayer = new ConcurrentHashMap<>();

    public MultiBedRespawnFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerBedStore bedStore,
            LightQolPorts.Ports ports,
            Supplier<Boolean> intakeOpenSupplier) {
        this(plugin, configSupplier, bedStore, ports, intakeOpenSupplier, null);
    }

    /**
     * SPI-generation-supplying variant: condition (7) reads the real SPI generation from
     * {@code spiGenerationSupplier} (never a local self-increment). {@code null} falls back to
     * the generation supplied by {@link LightQolPorts.Ports#spiGeneration()} (port-provided
     * default); a throwing supplier reads as UNKNOWN ({@code -1}) and aborts the override.
     */
    public MultiBedRespawnFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerBedStore bedStore,
            LightQolPorts.Ports ports,
            Supplier<Boolean> intakeOpenSupplier,
            LongSupplier spiGenerationSupplier) {
        this.plugin = plugin;
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.bedStore = java.util.Objects.requireNonNull(bedStore, "bedStore");
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = intakeOpenSupplier == null ? () -> Boolean.FALSE : intakeOpenSupplier;
        this.spiGenerationSupplier =
                spiGenerationSupplier != null ? wrapSpiGeneration(spiGenerationSupplier) : this.ports.spiGeneration();
    }

    private static LongSupplier wrapSpiGeneration(LongSupplier delegate) {
        return () -> {
            try {
                return delegate.getAsLong();
            } catch (RuntimeException | LinkageError ex) {
                return LightQolPorts.Ports.SPI_GENERATION_UNKNOWN;
            }
        };
    }

    /** Real SPI generation, fail-closed (-1 = UNKNOWN) on any supplier failure. */
    long readSpiGeneration() {
        try {
            return spiGenerationSupplier.getAsLong();
        } catch (RuntimeException | LinkageError ex) {
            return LightQolPorts.Ports.SPI_GENERATION_UNKNOWN;
        }
    }

    /** Intake probe for the inherited Supplier<Boolean> wiring (fail-closed on exception). */
    boolean intakeNow() {
        try {
            return Boolean.TRUE.equals(intakeOpenSupplier.get());
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Chunk-load probe that never touches a block (exceptions read as not loaded). */
    static boolean isChunkLoadedNow(World world, int blockX, int blockZ) {
        if (world == null) {
            return false;
        }
        try {
            return world.isChunkLoaded(blockX >> 4, blockZ >> 4);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        refreshSnapshot(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        // Clean every per-player map on quit (including SPI-version and record-cooldown state).
        snapshotByPlayer.remove(playerId);
        spiVersionByPlayer.remove(playerId);
        lastRecordMsByPlayer.remove(playerId);
        observedByPlayer.remove(playerId);
        deathWorldByPlayer.remove(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        var player = event.getEntity();
        if (player.getWorld() != null) {
            deathWorldByPlayer.put(player.getUniqueId(), player.getWorld().getUID());
        }
    }

    /** BED spawn success: normalize to HEAD (verified live) and persist within the CD. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSetSpawn(PlayerSetSpawnEvent event) {
        Location location = event.getLocation();
        if (location == null || location.getWorld() == null) {
            return;
        }
        var player = event.getPlayer();
        if (!LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q17_MULTIPLE_BED_SPAWN, null, location.getWorld().getName(), this::intakeNow)) {
            return;
        }
        Block block = location.getBlock();
        if (!(block.getBlockData() instanceof Bed bed)) {
            return;
        }
        Block headBlock = block;
        if (bed.getPart() == Bed.Part.FOOT) {
            BlockFace facing = bed.getFacing();
            int candidateX = block.getX() + facing.getModX();
            int candidateZ = block.getZ() + facing.getModZ();
            if (!isChunkLoadedNow(location.getWorld(), candidateX, candidateZ)) {
                return; // never synchronously load a chunk just to normalize a bed recording
            }
            Block candidate = block.getRelative(facing);
            if (!(candidate.getBlockData() instanceof Bed candidateBed)
                    || candidateBed.getPart() != Bed.Part.HEAD
                    || candidateBed.getFacing() != bed.getFacing()) {
                return; // normalization could not be verified live: skip recording
            }
            headBlock = candidate;
        } else if (bed.getPart() != Bed.Part.HEAD) {
            return;
        }
        long cooldownMs = LightFeatureSupport.config(configSupplier).bedCooldownSeconds() * 1000L;
        long now = System.currentTimeMillis();
        UUID playerId = player.getUniqueId();
        Long last = lastRecordMsByPlayer.get(playerId);
        if (last != null && now - last < cooldownMs) {
            return;
        }
        lastRecordMsByPlayer.put(playerId, now);
        bedStore
                .recordBed(
                        playerId,
                        headBlock.getWorld().getUID().toString(),
                        headBlock.getX(),
                        headBlock.getY(),
                        headBlock.getZ(),
                        now)
                .whenComplete(
                        (gen, ex) -> {
                            if (ex == null) {
                                refreshSnapshot(playerId);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawnLowest(PlayerRespawnEvent event) {
        Location loc = event.getRespawnLocation();
        if (loc != null && loc.getWorld() != null) {
            observedByPlayer.put(
                    event.getPlayer().getUniqueId(),
                    new ObservedLocation(loc.getWorld().getUID(), loc.getX(), loc.getY(), loc.getZ()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRespawnHigh(PlayerRespawnEvent event) {
        var player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        QolConfig cfg = LightFeatureSupport.config(configSupplier);
        if (!cfg.featureEnabled(QolConfig.Feature.Q17_MULTIPLE_BED_SPAWN)) {
            return;
        }
        BedSnapshot snapshot = snapshotByPlayer.get(playerId);
        if (snapshot == null || snapshot.beds().isEmpty()) {
            return;
        }
        // Condition (4): intake open, not shutting down (DB health covers shutdown), healthy DB,
        // no pending bed writes.
        if (!intakeNow() || !bedStore.isWriteGateOpen()) {
            return;
        }
        // Condition (5): every deployed provider permits the respawn override.
        if (!ports.respawn().inspectRespawnAllowed(playerId).isAllowed()) {
            return;
        }
        // Conditions (1)-(3).
        Location current = event.getRespawnLocation();
        World playerWorld = player.getWorld();
        UUID deathWorldId = deathWorldByPlayer.get(playerId);
        World deathWorld = deathWorldId == null ? null : Bukkit.getWorld(deathWorldId);
        World defaultWorld = Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst();
        boolean unchanged =
                observedByPlayer.get(playerId) != null && observedByPlayer.get(playerId).matches(current);
        boolean defaultUsable =
                defaultWorld != null && !cfg.isWorldExcluded(defaultWorld.getName());
        boolean inDefaultWorld =
                current != null
                        && current.getWorld() != null
                        && defaultWorld != null
                        && current.getWorld().getUID().equals(defaultWorld.getUID());
        boolean withinRadius = false;
        if (defaultUsable && current != null) {
            Integer radius = null;
            try {
                // Paper 26.2: GameRule.SPAWN_RADIUS was removed in favour of GameRules.RESPAWN_RADIUS.
                radius = defaultWorld.getGameRuleValue(org.bukkit.GameRules.RESPAWN_RADIUS);
            } catch (RuntimeException | LinkageError ignored) {
                radius = null;
            }
            Location spawn = defaultWorld.getSpawnLocation();
            withinRadius =
                    withinSpawnRadius(
                            current.getX() - spawn.getX(),
                            current.getZ() - spawn.getZ(),
                            radius == null ? 10 : radius);
        }
        PreliminaryInput preliminary =
                new PreliminaryInput(
                        event.getRespawnReason() == PlayerRespawnEvent.RespawnReason.DEATH,
                        playerWorld != null,
                        playerWorld != null && cfg.isWorldExcluded(playerWorld.getName()),
                        deathWorld != null,
                        deathWorld != null && cfg.isWorldExcluded(deathWorld.getName()),
                        event.isBedSpawn(),
                        event.isAnchorSpawn(),
                        unchanged,
                        defaultUsable,
                        inDefaultWorld,
                        withinRadius);
        if (!preliminaryPasses(preliminary)) {
            return;
        }
        // Condition (6)+(7): ordered exploration; generation re-verified right before the rewrite.
        Location target = explore(playerId, snapshot, cfg);
        if (target == null) {
            return;
        }
        BedSnapshot currentSnapshot = snapshotByPlayer.get(playerId);
        if (currentSnapshot == null
                || currentSnapshot.spiDirectoryVersion() != snapshot.spiDirectoryVersion()
                || currentSnapshot.latestBedGen() != snapshot.latestBedGen()) {
            return;
        }
        // Condition (7): the real SPI generation must still match the snapshot's generation.
        long currentSpiGen = readSpiGeneration();
        if (currentSpiGen < 0L || currentSpiGen != snapshot.spiDirectoryVersion()) {
            return;
        }
        event.setRespawnLocation(target);
    }

    /**
     * After respawn processing (HIGH decision) completes: erase the death-world record and the
     * LOWEST-observed location so neither leaks into the next death/respawn cycle.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawnMonitor(PlayerRespawnEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        deathWorldByPlayer.remove(playerId);
        observedByPlayer.remove(playerId);
    }

    /** Returns the winning landing location, or {@code null} to delegate untouched. */
    private Location explore(UUID playerId, BedSnapshot snapshot, QolConfig cfg) {
        for (PlayerBedStore.BedRow bed : snapshot.beds()) {
            UUID worldId;
            try {
                worldId = UUID.fromString(bed.worldUuid());
            } catch (IllegalArgumentException ex) {
                continue; // corrupt stored id: definite ineligible candidate
            }
            World candidateWorld = Bukkit.getWorld(worldId);
            if (candidateWorld == null || cfg.isWorldExcluded(candidateWorld.getName()) || !candidateWorld.isBedWorks()) {
                continue; // definite ineligible
            }
            // Chunk-load confirmation FIRST, before any getBlockAt/getRelative for this
            // candidate: an unloaded candidate chunk aborts the whole override as UNKNOWN
            // (delegate vanilla) and must never be synchronously loaded here.
            if (!isChunkLoadedNow(candidateWorld, bed.x(), bed.z())) {
                return null;
            }
            Block head = candidateWorld.getBlockAt(bed.x(), bed.y(), bed.z());
            if (!(head.getBlockData() instanceof Bed headBed) || headBed.getPart() != Bed.Part.HEAD) {
                continue;
            }
            BlockFace footFace = headBed.getFacing().getOppositeFace();
            int footX = bed.x() + footFace.getModX();
            int footZ = bed.z() + footFace.getModZ();
            if (!isChunkLoadedNow(candidateWorld, footX, footZ)) {
                return null; // FOOT across a chunk border into an unloaded chunk: UNKNOWN abort
            }
            Block foot = head.getRelative(footFace);
            // Probe bed pair + their 6-face neighbourhoods (unique cells), computed from plain
            // coordinates (chunk state proven above; probeCell re-checks per cell regardless).
            boolean owned = false;
            boolean abort = false;
            for (int[] c : bedProbeCells(bed.x(), bed.y(), bed.z(), footX, bed.y(), footZ)) {
                CellVerdict verdict = probeCell(candidateWorld, c[0], c[1], c[2]);
                if (verdict == CellVerdict.UNLOADED || verdict == CellVerdict.UNKNOWN) {
                    abort = true;
                    break;
                }
                if (verdict == CellVerdict.OWNED) {
                    owned = true;
                }
            }
            if (abort) {
                return null; // UNKNOWN/unloaded anywhere: delegate vanilla immediately
            }
            if (owned) {
                continue;
            }
            if (!(foot.getBlockData() instanceof Bed footBed)
                    || footBed.getPart() != Bed.Part.FOOT
                    || footBed.getFacing() != headBed.getFacing()) {
                continue; // pair mismatch: definite ineligible
            }
            int hy = bed.y();
            for (int[] candidate : landingCandidates(bed.x(), bed.z(), foot.getX(), foot.getZ())) {
                int cx = candidate[0];
                int cz = candidate[1];
                if (!isChunkLoadedNow(candidateWorld, cx, cz)) {
                    return null; // unloaded landing column: UNKNOWN abort, never force-load
                }
                boolean landingOwned = false;
                boolean landingAbort = false;
                for (int dy = -1; dy <= 1; dy++) {
                    CellVerdict verdict = probeCell(candidateWorld, cx, hy + dy, cz);
                    if (verdict == CellVerdict.UNLOADED || verdict == CellVerdict.UNKNOWN) {
                        landingAbort = true;
                        break;
                    }
                    if (verdict == CellVerdict.OWNED) {
                        landingOwned = true;
                    }
                }
                if (landingAbort) {
                    return null;
                }
                if (landingOwned) {
                    continue;
                }
                Block support = candidateWorld.getBlockAt(cx, hy - 1, cz);
                Block feet = candidateWorld.getBlockAt(cx, hy, cz);
                Block headCell = candidateWorld.getBlockAt(cx, hy + 1, cz);
                boolean inside =
                        candidateWorld
                                .getWorldBorder()
                                .isInside(new Location(candidateWorld, cx + 0.5, hy, cz + 0.5));
                if (isSafeLanding(
                        support.isSolid(),
                        support.isPassable(),
                        support.getType().name(),
                        feet.isPassable(),
                        feet.getType().name(),
                        headCell.isPassable(),
                        headCell.getType().name(),
                        inside)) {
                    return new Location(candidateWorld, cx + 0.5, hy, cz + 0.5, 0.0f, 0.0f);
                }
                // otherwise definite ineligible landing cell: try the next of the 11
            }
            // no usable landing for this bed: definite ineligible candidate, try the next bed
        }
        return null;
    }

    private CellVerdict probeCell(World world, int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return CellVerdict.UNLOADED;
        }
        LightQolPorts.ProtectionVerdict verdict = ports.protection().queryBlock(world.getUID(), x, y, z);
        return switch (verdict) {
            case PROVEN_UNOWNED -> CellVerdict.PROVEN_UNOWNED;
            case OWNED -> CellVerdict.OWNED;
            case UNKNOWN -> CellVerdict.UNKNOWN;
        };
    }

    private void refreshSnapshot(UUID playerId) {
        bedStore
                .latestBedGen(playerId)
                .thenCombine(
                        bedStore.listBeds(playerId),
                        (gen, beds) -> {
                            // Real SPI generation from the supplier (port-provided default),
                            // never a local self-increment: condition (7) compares against it.
                            long version = readSpiGeneration();
                            spiVersionByPlayer.put(playerId, version);
                            snapshotByPlayer.put(playerId, new BedSnapshot(version, gen, beds));
                            return null;
                        })
                .exceptionally(
                        ex -> {
                            // Leave any previous snapshot in place; HIGH re-checks generations.
                            return null;
                        });
    }
}
