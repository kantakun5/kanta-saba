package dev.fugu.lounge.core;

import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pure-Java polar dartboard scoring, 2..170 double-out checkout guide,
 * and deterministic parabolic flight helper.
 */
public final class DartboardScoring {
    public static final int[] SECTORS = {
        20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5
    };

    public static final double R_INNER_BULL = 0.075;
    public static final double R_OUTER_BULL = 0.165;
    public static final double R_INNER_SINGLE = 0.560;
    public static final double R_TRIPLE = 0.650;
    public static final double R_OUTER_SINGLE = 0.910;
    public static final double R_DOUBLE = 1.000;

    private DartboardScoring() {}

    public enum Ring {
        INNER_BULL(2, "インナーブル"),
        OUTER_BULL(1, "アウターブル"),
        INNER_SINGLE(1, "シングル"),
        TRIPLE(3, "トリプル"),
        OUTER_SINGLE(1, "シングル"),
        DOUBLE(2, "ダブル"),
        MISS(0, "ミス");

        private final int multiplier;
        private final String labelJp;

        Ring(int multiplier, String labelJp) {
            this.multiplier = multiplier;
            this.labelJp = labelJp;
        }

        public int multiplier() {
            return multiplier;
        }

        public String labelJp() {
            return labelJp;
        }

        public boolean isBull() {
            return this == INNER_BULL || this == OUTER_BULL;
        }

        public boolean isDoubleFinish() {
            return this == DOUBLE || this == INNER_BULL;
        }
    }

    public record HitResult(
            Ring ring,
            int sector,
            int multiplier,
            int points,
            String shortLabel,
            String displayJp) {
        public boolean isBull() {
            return ring.isBull();
        }

        public boolean isDoubleFinish() {
            return ring.isDoubleFinish();
        }
    }

    /**
     * Evaluates normalized dartboard coordinates (u = viewer-right, v = up; R_BOARD = 1.0).
     */
    public static HitResult score(double u, double v) {
        if (!Double.isFinite(u) || !Double.isFinite(v)) {
            return new HitResult(Ring.MISS, 0, 0, 0, "MISS", "ミス (0)");
        }
        double r = Math.hypot(u, v);
        if (r > R_DOUBLE) {
            return new HitResult(Ring.MISS, 0, 0, 0, "MISS", "ミス (0)");
        }
        if (r <= R_INNER_BULL) {
            return new HitResult(Ring.INNER_BULL, 25, 2, 50, "DBULL", "インナーブル (50)");
        }
        if (r <= R_OUTER_BULL) {
            return new HitResult(Ring.OUTER_BULL, 25, 1, 25, "BULL", "アウターブル (25)");
        }

        // Clockwise from 12 o'clock (+v axis) toward 3 o'clock (+u axis)
        double angleDeg = Math.toDegrees(Math.atan2(u, v));
        if (angleDeg < 0.0) {
            angleDeg += 360.0;
        }
        int index = ((int) Math.floor((angleDeg + 9.0) / 18.0)) % 20;
        int sector = SECTORS[index];

        Ring ring;
        String prefix;
        if (r <= R_INNER_SINGLE) {
            ring = Ring.INNER_SINGLE;
            prefix = "S";
        } else if (r <= R_TRIPLE) {
            ring = Ring.TRIPLE;
            prefix = "T";
        } else if (r <= R_OUTER_SINGLE) {
            ring = Ring.OUTER_SINGLE;
            prefix = "S";
        } else {
            ring = Ring.DOUBLE;
            prefix = "D";
        }
        int points = sector * ring.multiplier();
        String shortLabel = prefix + sector;
        String displayJp = ring.labelJp() + " " + sector + " (" + points + ")";
        return new HitResult(ring, sector, ring.multiplier(), points, shortLabel, displayJp);
    }

    /**
     * Double-out checkout guide for remaining scores in [2, 170].
     */
    public static final class CheckoutGuide {
        private record DartOption(String label, int points, boolean isDouble) {}

        private static final List<DartOption> FINISH_DOUBLES = buildFinishDoubles();
        private static final List<DartOption> SETUP_OPTIONS = buildSetupOptions();
        private static final List<List<String>> TABLE = buildTable();

        private CheckoutGuide() {}

        /** Returns optimal 1..3 dart double-out sequence, or null if impossible (bogey / out of range). */
        public static List<String> suggest(int remaining) {
            if (remaining < 2 || remaining > 170) {
                return null;
            }
            return TABLE.get(remaining);
        }

        public static String format(int remaining) {
            List<String> path = suggest(remaining);
            return path == null ? null : String.join(" -> ", path);
        }

        private static List<DartOption> buildFinishDoubles() {
            List<DartOption> list = new ArrayList<>();
            int[] preferred = {20, 16, 18, 12, 10, 8, 4, 2, 14, 6, 19, 17, 15, 13, 11, 9, 7, 5, 3, 1};
            for (int s : preferred) {
                list.add(new DartOption("D" + s, s * 2, true));
            }
            list.add(new DartOption("DBULL", 50, true));
            return List.copyOf(list);
        }

        private static List<DartOption> buildSetupOptions() {
            List<DartOption> list = new ArrayList<>();
            for (int s = 20; s >= 1; s--) {
                list.add(new DartOption("T" + s, s * 3, false));
            }
            list.add(new DartOption("DBULL", 50, true));
            list.add(new DartOption("BULL", 25, false));
            for (int s = 20; s >= 1; s--) {
                list.add(new DartOption("S" + s, s, false));
            }
            for (int s = 20; s >= 1; s--) {
                list.add(new DartOption("D" + s, s * 2, true));
            }
            return List.copyOf(list);
        }

        private static List<List<String>> buildTable() {
            List<List<String>> table = new ArrayList<>(171);
            for (int i = 0; i <= 170; i++) {
                table.add(solve(i));
            }
            return Collections.unmodifiableList(table);
        }

        private static List<String> solve(int remaining) {
            if (remaining < 2 || remaining > 170) {
                return null;
            }
            // 1-dart finish
            for (DartOption fin : FINISH_DOUBLES) {
                if (fin.points() == remaining) {
                    return List.of(fin.label());
                }
            }
            // 2-dart finish
            for (DartOption d1 : SETUP_OPTIONS) {
                int rem1 = remaining - d1.points();
                if (rem1 < 2) {
                    continue;
                }
                for (DartOption fin : FINISH_DOUBLES) {
                    if (fin.points() == rem1) {
                        return List.of(d1.label(), fin.label());
                    }
                }
            }
            // 3-dart finish
            for (DartOption d1 : SETUP_OPTIONS) {
                int rem1 = remaining - d1.points();
                if (rem1 < 4) {
                    continue;
                }
                for (DartOption d2 : SETUP_OPTIONS) {
                    int rem2 = rem1 - d2.points();
                    if (rem2 < 2) {
                        continue;
                    }
                    for (DartOption fin : FINISH_DOUBLES) {
                        if (fin.points() == rem2) {
                            return List.of(d1.label(), d2.label(), fin.label());
                        }
                    }
                }
            }
            return null;
        }
    }

    /** Deterministic parabolic dart flight interpolation over N ticks. */
    public static final class ParabolicFlight {
        public static final int DEFAULT_TICKS = 8;

        public record FlightSample(
                int tickIndex,
                double t,
                Vec3 position,
                Vec3 velocity,
                float yawDegrees,
                float pitchDegrees) {}

        private ParabolicFlight() {}

        public static List<FlightSample> compute(Vec3 start, Vec3 end, double arcHeight, int ticks) {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            int n = Math.max(2, ticks);
            double h = Math.max(0.0, arcHeight);
            double dx = end.x() - start.x();
            double dy = end.y() - start.y();
            double dz = end.z() - start.z();

            List<FlightSample> out = new ArrayList<>(n);
            for (int i = 1; i <= n; i++) {
                double t = (double) i / (double) n;
                double px = start.x() + dx * t;
                double py = start.y() + dy * t + 4.0 * h * t * (1.0 - t);
                double pz = start.z() + dz * t;

                double vx = dx;
                double vy = dy + 4.0 * h * (1.0 - 2.0 * t);
                double vz = dz;
                double horiz = Math.hypot(vx, vz);
                float yaw = (float) Math.toDegrees(Math.atan2(-vx, vz));
                float pitch = (float) Math.toDegrees(-Math.atan2(vy, Math.max(1e-6, horiz)));
                out.add(new FlightSample(i, t, new Vec3(px, py, pz), new Vec3(vx, vy, vz), yaw, pitch));
            }
            return Collections.unmodifiableList(out);
        }

        public static List<FlightSample> computeDefault(Vec3 start, Vec3 end) {
            double dist = Math.hypot(end.x() - start.x(), end.z() - start.z());
            double arc = Math.min(0.45, Math.max(0.06, dist * 0.08));
            return compute(start, end, arc, DEFAULT_TICKS);
        }
    }
}
