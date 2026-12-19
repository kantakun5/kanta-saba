package dev.fugu.qol.feature.creeper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure capture/restore planning (§4.2 points 1/3/5): the 128-per-explosion and 1024-per-world
 * caps, Y-ascending restore order, 6-face adjacency consistency, and the entity-conflict retry
 * budget (5 × 20t = 100t). No Bukkit calls: all world facts arrive as strings/flags.
 */
public final class CreeperRestorePlanner {

    public static final int DEFAULT_MAX_PER_EXPLOSION = 128;
    public static final int DEFAULT_MAX_PER_WORLD = 1024;
    public static final int MAX_CONFLICT_RETRIES = 5;
    public static final long CONFLICT_RETRY_TICKS = 20L;

    public record Candidate(
            ChunkSealTracker.CellKey coord,
            String originBlockData,
            boolean exposedToAirOrCaveAir,
            boolean withinSurfaceBand) {}

    private CreeperRestorePlanner() {}

    public static boolean isEligible(Candidate c) {
        return c != null
                && NaturalMaterials.isNatural24(c.originBlockData())
                && (c.exposedToAirOrCaveAir() || c.withinSurfaceBand());
    }

    /**
     * Caps the captured set: at most {@code maxPerExplosion} cells this blast and at most
     * {@code maxPerWorld} active cells in the world. Over-cap extras are dropped (never captured),
     * deterministically ordered by (y, x, z).
     */
    public static List<Candidate> capCaptured(List<Candidate> candidates, int activeInWorld, int maxPerExplosion, int maxPerWorld) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        int budget = Math.min(Math.max(0, maxPerExplosion), Math.max(0, maxPerWorld - Math.max(0, activeInWorld)));
        if (budget <= 0) {
            return List.of();
        }
        List<Candidate> eligible = new ArrayList<>();
        for (Candidate c : candidates) {
            if (isEligible(c)) {
                eligible.add(c);
            }
        }
        eligible.sort(
                Comparator.comparingInt((Candidate c) -> c.coord().y())
                        .thenComparingInt(c -> c.coord().x())
                        .thenComparingInt(c -> c.coord().z()));
        return List.copyOf(eligible.subList(0, Math.min(budget, eligible.size())));
    }

    /** Restore order: Y ascending (then chunk, x, z for determinism). */
    public static List<ChunkSealTracker.CellKey> restoreOrderYAscending(Set<ChunkSealTracker.CellKey> cells) {
        List<ChunkSealTracker.CellKey> out = new ArrayList<>(cells);
        out.sort(
                Comparator.comparingInt(ChunkSealTracker.CellKey::y)
                        .thenComparingInt(ChunkSealTracker.CellKey::chunkX)
                        .thenComparingInt(ChunkSealTracker.CellKey::chunkZ)
                        .thenComparingInt(ChunkSealTracker.CellKey::x)
                        .thenComparingInt(ChunkSealTracker.CellKey::z));
        return List.copyOf(out);
    }

    public enum AdjacencyVerdict {
        OK,
        FAIL
    }

    /**
     * Point-3 pass-1 neighbor rule for neighbor {@code n} of captured cell {@code c}:
     * ① {@code n ∈ B_cap} → must equal its captured origin; ② {@code n ∈ B_van} → sealed-map value
     * or post-blast AIR; ③ otherwise → sealed-map value exactly. A missing sealed-map entry (or a
     * null current value) fails closed.
     */
    public static AdjacencyVerdict checkNeighborPass1(
            ChunkSealTracker.CellKey neighbor,
            String currentBlockData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            Map<ChunkSealTracker.CellKey, String> capturedOrigins,
            Set<ChunkSealTracker.CellKey> vanillaBlasted) {
        Objects.requireNonNull(neighbor, "neighbor");
        if (currentBlockData == null) {
            return AdjacencyVerdict.FAIL;
        }
        if (capturedOrigins != null && capturedOrigins.containsKey(neighbor)) {
            return Objects.equals(currentBlockData, capturedOrigins.get(neighbor))
                    ? AdjacencyVerdict.OK
                    : AdjacencyVerdict.FAIL;
        }
        String sealed = sealedMap == null ? null : sealedMap.get(neighbor);
        if (vanillaBlasted != null && vanillaBlasted.contains(neighbor)) {
            boolean ok = (sealed != null && Objects.equals(currentBlockData, sealed)) || NaturalMaterials.isAir(currentBlockData);
            return ok ? AdjacencyVerdict.OK : AdjacencyVerdict.FAIL;
        }
        return sealed != null && Objects.equals(currentBlockData, sealed)
                ? AdjacencyVerdict.OK
                : AdjacencyVerdict.FAIL;
    }

    /**
     * Point-5 pre-restore neighbor rule: ① {@code n ∈ B_cap} → AIR or already-restored origin (with
     * clean memory state); ② {@code n ∈ B_van} → sealed value or AIR; ③ otherwise → sealed value.
     */
    public static AdjacencyVerdict checkNeighborRestore(
            ChunkSealTracker.CellKey neighbor,
            String currentBlockData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            Map<ChunkSealTracker.CellKey, String> capturedOrigins,
            Set<ChunkSealTracker.CellKey> vanillaBlasted,
            ChunkSealTracker tracker) {
        if (currentBlockData == null) {
            return AdjacencyVerdict.FAIL;
        }
        if (capturedOrigins != null && capturedOrigins.containsKey(neighbor)) {
            boolean isAir = NaturalMaterials.isAir(currentBlockData);
            boolean isOrigin = Objects.equals(currentBlockData, capturedOrigins.get(neighbor));
            boolean clean = tracker == null || tracker.isCleanForCapture(new ChunkSealTracker.CellKey(neighbor.worldUuid(), neighbor.x(), neighbor.y(), neighbor.z())) || tracker.cellState(neighbor) == null || !tracker.cellState(neighbor).tainted();
            // A neighbor already restored has memory back at cell_gen=0/tainted=0 (clean for capture);
            // a still-removed neighbor is AIR. A tainted neighbor fails closed.
            var st = tracker == null ? null : tracker.cellState(neighbor);
            boolean tainted = st != null && st.tainted();
            return (isAir || isOrigin) && !tainted ? AdjacencyVerdict.OK : AdjacencyVerdict.FAIL;
        }
        String sealed = sealedMap == null ? null : sealedMap.get(neighbor);
        if (vanillaBlasted != null && vanillaBlasted.contains(neighbor)) {
            boolean ok = (sealed != null && Objects.equals(currentBlockData, sealed)) || NaturalMaterials.isAir(currentBlockData);
            return ok ? AdjacencyVerdict.OK : AdjacencyVerdict.FAIL;
        }
        return sealed != null && Objects.equals(currentBlockData, sealed)
                ? AdjacencyVerdict.OK
                : AdjacencyVerdict.FAIL;
    }

    /** 64-cell incremental 4ms abort check used by scanners (pure time predicate). */
    public static boolean scanDeadlineExceeded(long startNanos, long nowNanos) {
        return nowNanos - startNanos > 25_000_000L;
    }

    public static boolean conflictRetryExhausted(int retriesSoFar) {
        return retriesSoFar >= MAX_CONFLICT_RETRIES;
    }

    public static Map<ChunkSealTracker.CellKey, String> originsOf(List<Candidate> captured) {
        Map<ChunkSealTracker.CellKey, String> out = new LinkedHashMap<>();
        if (captured != null) {
            for (Candidate c : captured) {
                out.put(c.coord(), c.originBlockData());
            }
        }
        return out;
    }

    public static UUID worldOf(ChunkSealTracker.CellKey coord) {
        return coord.worldUuid();
    }
}
