package dev.fugu.life.skill;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure wand ghost-frame geometry (spec 3.5, P0-02): coordinates only. No rendering,
 * placement, or world mutation exists in this model; a denied protection result
 * still yields the computed cells with {@code allowed=false} for preview denial.
 */
public final class WandGhostModel {

    /** Wire wand modes: 0=LINE, 1=PLANE_3X3, 2=REPLACE. */
    public enum Mode {
        LINE(0),
        PLANE_3X3(1),
        REPLACE(2);

        private final int wire;

        Mode(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }
    }

    public record Cell(int x, int y, int z) {
    }

    public record GhostFrame(Mode mode, List<Cell> cells, boolean allowed, String reasonCode) {
        public GhostFrame {
            cells = List.copyOf(cells);
        }
    }

    public static final int MIN_LINE_LENGTH = 3;
    public static final int MAX_LINE_LENGTH = 9;
    public static final int MAX_GHOST_CELLS = 27;

    private WandGhostModel() {
    }

    /** Straight line of {@code length} cells (3..9) along a unit axis direction. */
    public static List<Cell> lineCells(Cell start, int dx, int dy, int dz, int length) {
        if (length < MIN_LINE_LENGTH || length > MAX_LINE_LENGTH) {
            throw new IllegalArgumentException("line length must be 3..9: " + length);
        }
        int nonZero = (dx != 0 ? 1 : 0) + (dy != 0 ? 1 : 0) + (dz != 0 ? 1 : 0);
        boolean unitComponent = Math.abs(dx) == 1 || Math.abs(dy) == 1 || Math.abs(dz) == 1;
        if (nonZero != 1 || !unitComponent
            || Math.abs(dx) > 1 || Math.abs(dy) > 1 || Math.abs(dz) > 1) {
            throw new IllegalArgumentException("direction must be a unit axis step");
        }
        List<Cell> cells = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            cells.add(new Cell(start.x() + dx * i, start.y() + dy * i, start.z() + dz * i));
        }
        return List.copyOf(cells);
    }

    /** Horizontal 3x3 plane (9 cells) centred on {@code center} at constant y. */
    public static List<Cell> planeCells(Cell center) {
        List<Cell> cells = new ArrayList<>(9);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                cells.add(new Cell(center.x() + dx, center.y(), center.z() + dz));
            }
        }
        return List.copyOf(cells);
    }

    /** Same-count replacement targets: 1..27 distinct cells, order preserved. */
    public static List<Cell> replaceCells(List<Cell> targets) {
        if (targets == null || targets.isEmpty() || targets.size() > MAX_GHOST_CELLS) {
            throw new IllegalArgumentException("replace cells must be 1..27");
        }
        Set<Cell> seen = new LinkedHashSet<>();
        for (Cell cell : targets) {
            if (cell == null || !seen.add(cell)) {
                throw new IllegalArgumentException("replace cells must be distinct and non-null");
            }
        }
        return List.copyOf(targets);
    }

    /** Build a frame; protection denial is reported, never executed. */
    public static GhostFrame frame(Mode mode, List<Cell> cells, ProtectionQueryResult protection) {
        boolean allowed = protection != null && protection.providerRegistered()
            && protection.allowed() && protection.protectionEpoch() > 0;
        String reason = allowed ? "OK"
            : (protection == null || !protection.providerRegistered() || protection.protectionEpoch() <= 0
                ? "DENIED_PROTECTION_PROVIDER_MISSING" : "DENIED_PROTECTION");
        return new GhostFrame(mode, cells, allowed, reason);
    }
}
