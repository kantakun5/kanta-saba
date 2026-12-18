package dev.fugu.companion.client.life;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure preview state for {@code FLV1} auxiliary rendering (miner sonar points and architect
 * wand ghost cells). Holds block coordinates with a receive-time TTL; rendering colors are
 * Lane-2's job — this class only classifies tier/status into enums. The no-time accessors
 * ({@code sonarPoints()} / {@code wandCells()} / {@code wandMode()} etc.) return raw held data
 * and only reflect expiry after {@link #checkTimeout(long)} (directly or via {@code visible(...)}
 * / the {@code *oints(long)}-style overloads) has run.
 */
public final class LifeVfxPreviewState {
    /** Wire limit for sonar points per packet. */
    public static final int MAX_SONAR_POINTS = 64;
    /** Wire limit for wand cells per packet. */
    public static final int MAX_WAND_CELLS = 27;
    /** Wire TTL range for sonar points (ms). */
    public static final int MAX_SONAR_TTL_MS = 15_000;
    /** Wire TTL range for wand ghosts (ms). */
    public static final int MAX_WAND_TTL_MS = 5_000;

    private List<SonarPointView> sonarPoints = List.of();
    private long sonarReceivedMonoMs = -1L;
    private int sonarTtlMs;

    private List<WandCellView> wandCells = List.of();
    private WandMode wandMode;
    private long wandReceivedMonoMs = -1L;
    private int wandTtlMs;

    /** Which preview channel(s) a clear applies to (§3.6 {@code vfxClearKind}). */
    public enum VfxKind {
        SONAR(1),
        WAND_GHOST(2),
        ALL(0);

        private final int wire;

        VfxKind(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static VfxKind fromWire(int wire) {
            for (VfxKind kind : values()) {
                if (kind.wire == wire) {
                    return kind;
                }
            }
            return ALL;
        }
    }

    /** Sonar tier classification (§3.6 {@code 0=COMMON, 1=RARE, 2=EPIC, 3=ANCIENT}). */
    public enum SonarTier {
        COMMON(0),
        RARE(1),
        EPIC(2),
        ANCIENT(3);

        private final int wire;

        SonarTier(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static SonarTier fromWire(int wire) {
            return switch (Math.max(0, Math.min(3, wire))) {
                case 1 -> RARE;
                case 2 -> EPIC;
                case 3 -> ANCIENT;
                default -> COMMON;
            };
        }
    }

    /** Wand ghost mode (§3.6 {@code 0=LINE, 1=PLANE_3X3, 2=REPLACE}). */
    public enum WandMode {
        LINE(0),
        PLANE_3X3(1),
        REPLACE(2);

        private final int wire;

        WandMode(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static WandMode fromWire(int wire) {
            return switch (Math.max(0, Math.min(2, wire))) {
                case 1 -> PLANE_3X3;
                case 2 -> REPLACE;
                default -> LINE;
            };
        }
    }

    /** Wand cell status classification (§3.6 {@code 0..4}). */
    public enum WandCellStatus {
        OK(0),
        DENIED_PROTECTION(1),
        DENIED_MATERIAL(2),
        DENIED_STOCK(3),
        DENIED_UNSUPPORTED(4),
        UNKNOWN(-1);

        private final int wire;

        WandCellStatus(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }

        public static WandCellStatus fromWire(int wire) {
            for (WandCellStatus s : values()) {
                if (s.wire == wire) {
                    return s;
                }
            }
            return UNKNOWN;
        }
    }

    /** Axis-aligned block-cell bounds in world coordinates ({@code [min, max)} per axis). */
    public record CellBounds(
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public boolean contains(double x, double y, double z) {
            return x >= minX && x < maxX && y >= minY && y < maxY && z >= minZ && z < maxZ;
        }
    }

    public record SonarPointView(int x, int y, int z, SonarTier tier) {
        public SonarPointView {
            tier = tier == null ? SonarTier.COMMON : tier;
        }

        public static SonarPointView of(int x, int y, int z, int sonarTierWire) {
            return new SonarPointView(x, y, z, SonarTier.fromWire(sonarTierWire));
        }

        public static SonarPointView of(int x, int y, int z, SonarTier tier) {
            return new SonarPointView(x, y, z, tier);
        }

        public int sonarTierWire() {
            return tier.wire();
        }

        public double centerX() {
            return x + 0.5;
        }

        public double centerY() {
            return y + 0.5;
        }

        public double centerZ() {
            return z + 0.5;
        }

        public CellBounds bounds() {
            return cellBounds(x, y, z);
        }
    }

    public record WandCellView(int x, int y, int z, WandCellStatus status) {
        public WandCellView {
            status = status == null ? WandCellStatus.UNKNOWN : status;
        }

        public static WandCellView of(int x, int y, int z, int wandCellStatusWire) {
            return new WandCellView(x, y, z, WandCellStatus.fromWire(wandCellStatusWire));
        }

        public static WandCellView of(int x, int y, int z, WandCellStatus status) {
            return new WandCellView(x, y, z, status);
        }

        public int wandCellStatusWire() {
            return status.wire();
        }

        public double centerX() {
            return x + 0.5;
        }

        public double centerY() {
            return y + 0.5;
        }

        public double centerZ() {
            return z + 0.5;
        }

        public CellBounds bounds() {
            return cellBounds(x, y, z);
        }
    }

    /** Bounds of the single block cell at {@code (x, y, z)}: {@code [x, x+1) x [y, y+1) x [z, z+1)}. */
    public static CellBounds cellBounds(int x, int y, int z) {
        return new CellBounds(x, y, z, x + 1.0, y + 1.0, z + 1.0);
    }

    /** Center of the block cell at {@code (x, y, z)}. */
    public static double[] cellCenter(int x, int y, int z) {
        return new double[] {x + 0.5, y + 0.5, z + 0.5};
    }

    // ---------- updates ----------

    /** Replaces sonar points; empty list or non-positive TTL clears the sonar channel. */
    public synchronized void setSonarPoints(List<SonarPointView> points, int ttlMs, long nowMonoMs) {
        int clampedTtl = Math.max(0, Math.min(MAX_SONAR_TTL_MS, ttlMs));
        List<SonarPointView> deduped = dedupSonar(points);
        if (deduped.isEmpty() || clampedTtl <= 0) {
            clearSonar();
            return;
        }
        sonarPoints = deduped;
        sonarReceivedMonoMs = nowMonoMs;
        sonarTtlMs = clampedTtl;
    }

    /** Replaces wand ghost cells; empty list or non-positive TTL clears the wand channel. */
    public synchronized void setWandGhost(
            List<WandCellView> cells, WandMode mode, int ttlMs, long nowMonoMs) {
        int clampedTtl = Math.max(0, Math.min(MAX_WAND_TTL_MS, ttlMs));
        List<WandCellView> deduped = dedupWand(cells);
        if (deduped.isEmpty() || clampedTtl <= 0) {
            clearWand();
            return;
        }
        wandCells = deduped;
        wandMode = mode == null ? WandMode.LINE : mode;
        wandReceivedMonoMs = nowMonoMs;
        wandTtlMs = clampedTtl;
    }

    public synchronized void setWandGhost(
            List<WandCellView> cells, int wandModeWire, int ttlMs, long nowMonoMs) {
        setWandGhost(cells, WandMode.fromWire(wandModeWire), ttlMs, nowMonoMs);
    }

    public synchronized void clear(VfxKind kind) {
        if (kind == null) {
            clearAll();
            return;
        }
        switch (kind) {
            case SONAR -> clearSonar();
            case WAND_GHOST -> clearWand();
            case ALL -> clearAll();
        }
    }

    public synchronized void clearSonar() {
        sonarPoints = List.of();
        sonarReceivedMonoMs = -1L;
        sonarTtlMs = 0;
    }

    public synchronized void clearWand() {
        wandCells = List.of();
        wandMode = null;
        wandReceivedMonoMs = -1L;
        wandTtlMs = 0;
    }

    public synchronized void clearAll() {
        clearSonar();
        clearWand();
    }

    /**
     * Expires TTL'd channels at {@code nowMonoMs >= received + ttl}.
     *
     * @return {@code true} when at least one channel expired
     */
    public synchronized boolean checkTimeout(long nowMonoMs) {
        boolean expired = false;
        if (isSonarTimedOut(nowMonoMs)) {
            clearSonar();
            expired = true;
        }
        if (isWandTimedOut(nowMonoMs)) {
            clearWand();
            expired = true;
        }
        return expired;
    }

    // ---------- queries ----------

    /** True when either channel has visible data at {@code nowMonoMs} (expired data is dropped). */
    public synchronized boolean visible(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return !sonarPoints.isEmpty() || !wandCells.isEmpty();
    }

    public synchronized boolean visible(VfxKind kind, long nowMonoMs) {
        if (kind == null) {
            return visible(nowMonoMs);
        }
        return switch (kind) {
            case SONAR -> sonarVisible(nowMonoMs);
            case WAND_GHOST -> wandVisible(nowMonoMs);
            case ALL -> visible(nowMonoMs);
        };
    }

    public synchronized boolean sonarVisible(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return !sonarPoints.isEmpty();
    }

    public synchronized boolean wandVisible(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return !wandCells.isEmpty();
    }

    /**
     * Raw held sonar points without TTL expiry: may return stale (already expired) points when
     * neither {@link #checkTimeout(long)} nor a {@code visible(...)} query has run at the current
     * time. Prefer {@link #sonarPoints(long)} whenever the TTL may have elapsed.
     */
    public synchronized List<SonarPointView> sonarPoints() {
        return sonarPoints;
    }

    /** TTL-aware {@link #sonarPoints()}: expires timed-out channels at {@code nowMonoMs} first. */
    public synchronized List<SonarPointView> sonarPoints(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return sonarPoints;
    }

    /**
     * Raw held wand cells without TTL expiry; see {@link #sonarPoints()} for the stale-data
     * caveat. Prefer {@link #wandCells(long)} whenever the TTL may have elapsed.
     */
    public synchronized List<WandCellView> wandCells() {
        return wandCells;
    }

    /** TTL-aware {@link #wandCells()}: expires timed-out channels at {@code nowMonoMs} first. */
    public synchronized List<WandCellView> wandCells(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return wandCells;
    }

    /**
     * Wand mode of the current ghost, or {@code null} when no ghost is held. Raw value without
     * TTL expiry; see {@link #sonarPoints()} for the stale-data caveat. Prefer
     * {@link #wandMode(long)} whenever the TTL may have elapsed.
     */
    public synchronized WandMode wandMode() {
        return wandMode;
    }

    /** TTL-aware {@link #wandMode()}: expires timed-out channels at {@code nowMonoMs} first. */
    public synchronized WandMode wandMode(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return wandMode;
    }

    /** Raw sonar receive time without TTL expiry; see {@link #sonarPoints(long)}. */
    public synchronized long sonarReceivedMonoMs() {
        return sonarReceivedMonoMs;
    }

    /** TTL-aware {@link #sonarReceivedMonoMs()}: expires timed-out channels first. */
    public synchronized long sonarReceivedMonoMs(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return sonarReceivedMonoMs;
    }

    /** Raw wand receive time without TTL expiry; see {@link #sonarPoints(long)}. */
    public synchronized long wandReceivedMonoMs() {
        return wandReceivedMonoMs;
    }

    /** TTL-aware {@link #wandReceivedMonoMs()}: expires timed-out channels first. */
    public synchronized long wandReceivedMonoMs(long nowMonoMs) {
        checkTimeout(nowMonoMs);
        return wandReceivedMonoMs;
    }

    /** Remaining sonar TTL at {@code nowMonoMs}; {@code 0} when absent/expired. */
    public synchronized long remainingMs(VfxKind kind, long nowMonoMs) {
        checkTimeout(nowMonoMs);
        if (kind == null) {
            return 0L;
        }
        return switch (kind) {
            case SONAR -> sonarRemainingMs(nowMonoMs);
            case WAND_GHOST -> wandRemainingMs(nowMonoMs);
            case ALL -> Math.max(sonarRemainingMs(nowMonoMs), wandRemainingMs(nowMonoMs));
        };
    }

    private long sonarRemainingMs(long nowMonoMs) {
        if (sonarPoints.isEmpty() || sonarReceivedMonoMs < 0L) {
            return 0L;
        }
        return Math.max(0L, sonarReceivedMonoMs + (long) sonarTtlMs - nowMonoMs);
    }

    private long wandRemainingMs(long nowMonoMs) {
        if (wandCells.isEmpty() || wandReceivedMonoMs < 0L) {
            return 0L;
        }
        return Math.max(0L, wandReceivedMonoMs + (long) wandTtlMs - nowMonoMs);
    }

    private boolean isSonarTimedOut(long nowMonoMs) {
        return !sonarPoints.isEmpty()
                && sonarReceivedMonoMs >= 0L
                && nowMonoMs >= sonarReceivedMonoMs + (long) sonarTtlMs;
    }

    private boolean isWandTimedOut(long nowMonoMs) {
        return !wandCells.isEmpty()
                && wandReceivedMonoMs >= 0L
                && nowMonoMs >= wandReceivedMonoMs + (long) wandTtlMs;
    }

    private record Coord(int x, int y, int z) {}

    private static List<SonarPointView> dedupSonar(List<SonarPointView> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        Set<Coord> seen = new LinkedHashSet<>();
        List<SonarPointView> out = new ArrayList<>();
        for (SonarPointView p : points) {
            if (p == null || out.size() >= MAX_SONAR_POINTS) {
                continue;
            }
            if (seen.add(new Coord(p.x(), p.y(), p.z()))) {
                out.add(p);
            }
        }
        return List.copyOf(out);
    }

    private static List<WandCellView> dedupWand(List<WandCellView> cells) {
        if (cells == null || cells.isEmpty()) {
            return List.of();
        }
        Set<Coord> seen = new LinkedHashSet<>();
        List<WandCellView> out = new ArrayList<>();
        for (WandCellView c : cells) {
            if (c == null || out.size() >= MAX_WAND_CELLS) {
                continue;
            }
            if (seen.add(new Coord(c.x(), c.y(), c.z()))) {
                out.add(c);
            }
        }
        return List.copyOf(out);
    }
}
