package dev.fugu.lounge.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java 160 Hz sub-stepped 2D rigid-body billiard physics engine.
 * Coordinates are table-local in meters with center (0, 0), playing bounds
 * [-HALF_X, +HALF_X] x [-HALF_Z, +HALF_Z].
 */
public final class BilliardPhysics {
    public static final double HALF_X = 1.22;
    public static final double HALF_Z = 0.61;
    public static final double BALL_RADIUS = 0.056;
    public static final double POCKET_CAPTURE_RADIUS = 0.095;
    public static final double HEAD_SPOT_X = -0.61;
    public static final double FOOT_SPOT_X = 0.61;

    public static final double RESTITUTION_BALL = 0.94;
    public static final double RESTITUTION_CUSHION = 0.84;
    public static final double ROLLING_DECEL = 1.15;
    public static final double VISCOUS_DRAG = 0.16;
    public static final double STOP_SPEED = 0.015;
    public static final double MAX_SPEED = 7.5;
    public static final double DEFAULT_TICK_SEC = 0.05;
    public static final int DEFAULT_SUBSTEPS = 8;

    public record Pocket(double x, double z) {}

    public static final List<Pocket> POCKETS = List.of(
            new Pocket(-HALF_X, -HALF_Z),
            new Pocket(HALF_X, -HALF_Z),
            new Pocket(-HALF_X, HALF_Z),
            new Pocket(HALF_X, HALF_Z),
            new Pocket(0.0, -0.64),
            new Pocket(0.0, 0.64));

    public enum CollisionType {
        BALL_BALL,
        CUSHION,
        POCKET_DROP
    }

    public record CollisionEvent(
            CollisionType type, int ballA, int ballB, double impulse, double x, double z) {}

    public record BallState(
            int id,
            double x,
            double z,
            double vx,
            double vz,
            boolean pocketed,
            double qx,
            double qy,
            double qz,
            double qw) {
        public double speed() {
            return Math.hypot(vx, vz);
        }
    }

    public record ShotTelemetry(
            int firstHitBallId,
            boolean hitCushionAfterContact,
            List<Integer> pocketedBallIds,
            List<CollisionEvent> collisionEvents) {
        public static ShotTelemetry empty() {
            return new ShotTelemetry(-1, false, List.of(), List.of());
        }
    }

    public record AimGuide(
            double impactX,
            double impactZ,
            int hitBallId,
            double deflectionEndX,
            double deflectionEndZ,
            double targetEndX,
            double targetEndZ) {}

    public record TableSnapshot(List<BallState> balls, boolean moving, ShotTelemetry telemetry) {}

    private static final class MutableBall {
        final int id;
        double x;
        double z;
        double vx;
        double vz;
        boolean pocketed;
        double qx;
        double qy;
        double qz;
        double qw;

        MutableBall(BallState s) {
            this.id = s.id();
            this.x = sanitize(s.x());
            this.z = sanitize(s.z());
            this.vx = sanitize(s.vx());
            this.vz = sanitize(s.vz());
            this.pocketed = s.pocketed();
            double norm = Math.sqrt(s.qx() * s.qx() + s.qy() * s.qy() + s.qz() * s.qz() + s.qw() * s.qw());
            if (!Double.isFinite(norm) || norm < 1e-9) {
                this.qx = 0.0;
                this.qy = 0.0;
                this.qz = 0.0;
                this.qw = 1.0;
            } else {
                this.qx = s.qx() / norm;
                this.qy = s.qy() / norm;
                this.qz = s.qz() / norm;
                this.qw = s.qw() / norm;
            }
        }

        BallState toImmutable() {
            return new BallState(id, x, z, vx, vz, pocketed, qx, qy, qz, qw);
        }

        void applyRollingDisplacement(double dx, double dz) {
            double dist = Math.hypot(dx, dz);
            if (!Double.isFinite(dist) || dist < 1e-9) {
                return;
            }
            // Rolling axis = up (0,1,0) x disp (dx,0,dz) = (dz, 0, -dx)
            double ax = dz / dist;
            double az = -dx / dist;
            double halfAngle = 0.5 * (dist / BALL_RADIUS);
            double sin = Math.sin(halfAngle);
            double cos = Math.cos(halfAngle);
            double dqx = ax * sin;
            double dqz = az * sin;
            double dqw = cos;
            // q_new = dq * q (with dqy = 0)
            double nqx = dqw * qx - dqz * qy + dqx * qw;
            double nqy = dqw * qy + dqz * qx - dqx * qz;
            double nqz = dqw * qz + dqx * qy + dqz * qw;
            double nqw = dqw * qw - dqx * qx - dqz * qz;
            double norm = Math.sqrt(nqx * nqx + nqy * nqy + nqz * nqz + nqw * nqw);
            if (norm > 1e-12 && Double.isFinite(norm)) {
                qx = nqx / norm;
                qy = nqy / norm;
                qz = nqz / norm;
                qw = nqw / norm;
            }
        }
    }

    private final List<MutableBall> balls;
    private int firstHitBallId = -1;
    private boolean hitCushionAfterContact = false;
    private final List<Integer> pocketedBallIds = new ArrayList<>();
    private final List<CollisionEvent> collisionEvents = new ArrayList<>();

    private BilliardPhysics(List<BallState> initialBalls) {
        Objects.requireNonNull(initialBalls, "initialBalls");
        this.balls = new ArrayList<>(initialBalls.size());
        for (BallState b : initialBalls) {
            this.balls.add(new MutableBall(b));
        }
    }

    public static BilliardPhysics fromBalls(List<BallState> initialBalls) {
        return new BilliardPhysics(initialBalls);
    }

    public static BilliardPhysics rackEightBall(Random rng) {
        Random r = rng == null ? new Random(42L) : rng;
        List<Integer> solids = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
        List<Integer> stripes = new ArrayList<>(List.of(9, 10, 11, 12, 13, 14, 15));
        Collections.shuffle(solids, r);
        Collections.shuffle(stripes, r);

        boolean leftIsSolid = r.nextBoolean();
        int cornerLeft = leftIsSolid ? solids.remove(0) : stripes.remove(0);
        int cornerRight = leftIsSolid ? stripes.remove(0) : solids.remove(0);

        List<Integer> pool = new ArrayList<>(12);
        pool.addAll(solids);
        pool.addAll(stripes);
        Collections.shuffle(pool, r);

        List<BallState> out = new ArrayList<>(16);
        out.add(stationaryBall(0, HEAD_SPOT_X, 0.0));

        double spacingZ = BALL_RADIUS * 2.008;
        double spacingX = Math.sqrt(3.0) * BALL_RADIUS * 1.008;
        int poolIdx = 0;
        for (int row = 0; row < 5; row++) {
            for (int col = 0; col <= row; col++) {
                int id;
                if (row == 2 && col == 1) {
                    id = 8;
                } else if (row == 4 && col == 0) {
                    id = cornerLeft;
                } else if (row == 4 && col == 4) {
                    id = cornerRight;
                } else {
                    id = pool.get(poolIdx++);
                }
                double bx = FOOT_SPOT_X + row * spacingX + jitter(r);
                double bz = (col - row * 0.5) * spacingZ + jitter(r);
                out.add(stationaryBall(id, bx, bz));
            }
        }
        return new BilliardPhysics(out);
    }

    public static BilliardPhysics rackNineBall(Random rng) {
        Random r = rng == null ? new Random(99L) : rng;
        List<Integer> rest = new ArrayList<>(List.of(2, 3, 4, 5, 6, 7, 8));
        Collections.shuffle(rest, r);

        List<BallState> out = new ArrayList<>(10);
        out.add(stationaryBall(0, HEAD_SPOT_X, 0.0));

        double spacingZ = BALL_RADIUS * 2.008;
        double spacingX = Math.sqrt(3.0) * BALL_RADIUS * 1.008;
        int[] rowCounts = {1, 2, 3, 2, 1};
        int restIdx = 0;
        for (int row = 0; row < rowCounts.length; row++) {
            int count = rowCounts[row];
            for (int col = 0; col < count; col++) {
                int id;
                if (row == 0) {
                    id = 1;
                } else if (row == 2 && col == 1) {
                    id = 9;
                } else {
                    id = rest.get(restIdx++);
                }
                double bx = FOOT_SPOT_X + row * spacingX + jitter(r);
                double bz = (col - (count - 1) * 0.5) * spacingZ + jitter(r);
                out.add(stationaryBall(id, bx, bz));
            }
        }
        return new BilliardPhysics(out);
    }

    public static BilliardPhysics rackPractice() {
        return rackEightBall(new Random(182L));
    }

    private static BallState stationaryBall(int id, double x, double z) {
        return new BallState(id, x, z, 0.0, 0.0, false, 0.0, 0.0, 0.0, 1.0);
    }

    private static double jitter(Random r) {
        return (r.nextDouble() - 0.5) * 0.0006;
    }

    /** Resets shot telemetry and applies cue velocity directly (in m/s, clamped to MAX_SPEED). */
    public void strikeCue(double aimAngleRad, double speedMetersPerSec) {
        MutableBall cue = findMutable(0);
        if (cue == null || cue.pocketed) {
            return;
        }
        resetShotTelemetry();
        double clamped = Math.max(0.0, Math.min(MAX_SPEED, sanitize(speedMetersPerSec)));
        cue.vx = Math.cos(aimAngleRad) * clamped;
        cue.vz = Math.sin(aimAngleRad) * clamped;
    }

    /** Resets shot telemetry and strikes cue ball with normalized power in [0.05, 1.0]. */
    public void strikeCuePower(double aimAngleRad, double power01) {
        double p = Math.max(0.05, Math.min(1.0, sanitize(power01)));
        strikeCue(aimAngleRad, p * MAX_SPEED);
    }

    public void resetShotTelemetry() {
        firstHitBallId = -1;
        hitCushionAfterContact = false;
        pocketedBallIds.clear();
        collisionEvents.clear();
    }

    public void stepTick() {
        stepTick(DEFAULT_TICK_SEC, DEFAULT_SUBSTEPS);
    }

    public void stepTick(double dtSec, int substeps) {
        if (dtSec <= 0.0 || !Double.isFinite(dtSec)) {
            return;
        }
        int steps = Math.max(1, substeps);
        double subDt = dtSec / steps;
        for (int s = 0; s < steps; s++) {
            stepSubstep(subDt);
        }
    }

    public ShotTelemetry stepUntilSettled(int maxTicks) {
        int limit = Math.max(1, maxTicks);
        for (int t = 0; t < limit; t++) {
            stepTick();
            if (!isMoving()) {
                break;
            }
        }
        return telemetry();
    }

    private void stepSubstep(double subDt) {
        for (MutableBall b : balls) {
            if (b.pocketed) {
                continue;
            }
            b.x = sanitize(b.x);
            b.z = sanitize(b.z);
            b.vx = sanitize(b.vx);
            b.vz = sanitize(b.vz);
            double speed = Math.hypot(b.vx, b.vz);
            if (speed > MAX_SPEED) {
                double scale = MAX_SPEED / speed;
                b.vx *= scale;
                b.vz *= scale;
            }
            double dx = b.vx * subDt;
            double dz = b.vz * subDt;
            b.x += dx;
            b.z += dz;
            b.applyRollingDisplacement(dx, dz);
        }

        resolveBallCollisions();
        resolvePocketsAndCushions();
        applyFriction(subDt);
    }

    private void resolveBallCollisions() {
        double minDist = 2.0 * BALL_RADIUS;
        double minDistSq = minDist * minDist;
        int n = balls.size();
        for (int i = 0; i < n; i++) {
            MutableBall a = balls.get(i);
            if (a.pocketed) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                MutableBall b = balls.get(j);
                if (b.pocketed) {
                    continue;
                }
                double dx = b.x - a.x;
                double dz = b.z - a.z;
                double distSq = dx * dx + dz * dz;
                if (distSq >= minDistSq) {
                    continue;
                }
                double dist = Math.sqrt(distSq);
                double nx;
                double nz;
                if (dist < 1e-9) {
                    nx = 1.0;
                    nz = 0.0;
                } else {
                    nx = dx / dist;
                    nz = dz / dist;
                }
                double overlap = 0.5 * (minDist - dist);
                a.x -= nx * overlap;
                a.z -= nz * overlap;
                b.x += nx * overlap;
                b.z += nz * overlap;

                double rvx = b.vx - a.vx;
                double rvz = b.vz - a.vz;
                double velAlongNormal = rvx * nx + rvz * nz;
                if (velAlongNormal < 0.0) {
                    double jImp = -(1.0 + RESTITUTION_BALL) * velAlongNormal * 0.5;
                    a.vx -= jImp * nx;
                    a.vz -= jImp * nz;
                    b.vx += jImp * nx;
                    b.vz += jImp * nz;

                    if (firstHitBallId == -1) {
                        if (a.id == 0) {
                            firstHitBallId = b.id;
                        } else if (b.id == 0) {
                            firstHitBallId = a.id;
                        }
                    }
                    collisionEvents.add(new CollisionEvent(
                            CollisionType.BALL_BALL,
                            a.id,
                            b.id,
                            Math.abs(jImp),
                            0.5 * (a.x + b.x),
                            0.5 * (a.z + b.z)));
                }
            }
        }
    }

    private void resolvePocketsAndCushions() {
        double limitX = HALF_X - BALL_RADIUS;
        double limitZ = HALF_Z - BALL_RADIUS;
        double captureSq = POCKET_CAPTURE_RADIUS * POCKET_CAPTURE_RADIUS;

        for (MutableBall b : balls) {
            if (b.pocketed) {
                continue;
            }
            if (checkPocketCapture(b, captureSq)) {
                continue;
            }

            boolean inCornerJaw = Math.abs(b.x) > (HALF_X - 0.12) && Math.abs(b.z) > (HALF_Z - 0.12);
            boolean inSideJaw = Math.abs(b.x) < 0.095 && Math.abs(b.z) > (HALF_Z - 0.11);
            boolean bounced = false;
            double impulse = 0.0;

            if (inCornerJaw || inSideJaw) {
                // Inside pocket mouth: only enforce outer backstop so balls drop cleanly into pocket
                double outerX = HALF_X;
                double outerZ = inSideJaw ? 0.65 : HALF_Z;
                if (b.x < -outerX) {
                    b.x = -outerX;
                    if (b.vx < 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vx) * (1.0 + RESTITUTION_CUSHION));
                        b.vx = -b.vx * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                } else if (b.x > outerX) {
                    b.x = outerX;
                    if (b.vx > 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vx) * (1.0 + RESTITUTION_CUSHION));
                        b.vx = -b.vx * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                }
                if (b.z < -outerZ) {
                    b.z = -outerZ;
                    if (b.vz < 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vz) * (1.0 + RESTITUTION_CUSHION));
                        b.vz = -b.vz * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                } else if (b.z > outerZ) {
                    b.z = outerZ;
                    if (b.vz > 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vz) * (1.0 + RESTITUTION_CUSHION));
                        b.vz = -b.vz * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                }
                if (checkPocketCapture(b, captureSq)) {
                    continue;
                }
            } else {
                if (b.x < -limitX) {
                    b.x = -limitX;
                    if (b.vx < 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vx) * (1.0 + RESTITUTION_CUSHION));
                        b.vx = -b.vx * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                } else if (b.x > limitX) {
                    b.x = limitX;
                    if (b.vx > 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vx) * (1.0 + RESTITUTION_CUSHION));
                        b.vx = -b.vx * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                }
                if (b.z < -limitZ) {
                    b.z = -limitZ;
                    if (b.vz < 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vz) * (1.0 + RESTITUTION_CUSHION));
                        b.vz = -b.vz * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                } else if (b.z > limitZ) {
                    b.z = limitZ;
                    if (b.vz > 0.0) {
                        impulse = Math.max(impulse, Math.abs(b.vz) * (1.0 + RESTITUTION_CUSHION));
                        b.vz = -b.vz * RESTITUTION_CUSHION;
                        bounced = true;
                    }
                }
            }

            if (bounced) {
                if (firstHitBallId != -1) {
                    hitCushionAfterContact = true;
                }
                collisionEvents.add(new CollisionEvent(CollisionType.CUSHION, b.id, -1, impulse, b.x, b.z));
            }
        }
    }

    private boolean checkPocketCapture(MutableBall b, double captureSq) {
        for (Pocket p : POCKETS) {
            double dx = b.x - p.x();
            double dz = b.z - p.z();
            if (dx * dx + dz * dz <= captureSq) {
                b.pocketed = true;
                b.vx = 0.0;
                b.vz = 0.0;
                b.x = p.x();
                b.z = p.z();
                pocketedBallIds.add(b.id);
                collisionEvents.add(new CollisionEvent(CollisionType.POCKET_DROP, b.id, -1, 0.0, p.x(), p.z()));
                return true;
            }
        }
        return false;
    }

    private void applyFriction(double subDt) {
        double dragFactor = Math.max(0.0, 1.0 - VISCOUS_DRAG * subDt);
        for (MutableBall b : balls) {
            if (b.pocketed) {
                continue;
            }
            b.vx *= dragFactor;
            b.vz *= dragFactor;
            double speed = Math.hypot(b.vx, b.vz);
            if (speed <= STOP_SPEED || !Double.isFinite(speed)) {
                b.vx = 0.0;
                b.vz = 0.0;
                continue;
            }
            double nextSpeed = Math.max(0.0, speed - ROLLING_DECEL * subDt);
            if (nextSpeed <= STOP_SPEED) {
                b.vx = 0.0;
                b.vz = 0.0;
            } else {
                double scale = nextSpeed / speed;
                b.vx *= scale;
                b.vz *= scale;
            }
        }
    }

    public boolean isMoving() {
        for (MutableBall b : balls) {
            if (!b.pocketed && (Math.abs(b.vx) > 1e-6 || Math.abs(b.vz) > 1e-6)) {
                return true;
            }
        }
        return false;
    }

    public List<BallState> balls() {
        List<BallState> out = new ArrayList<>(balls.size());
        for (MutableBall b : balls) {
            out.add(b.toImmutable());
        }
        return Collections.unmodifiableList(out);
    }

    public BallState ball(int id) {
        MutableBall b = findMutable(id);
        return b == null ? null : b.toImmutable();
    }

    public ShotTelemetry telemetry() {
        return new ShotTelemetry(
                firstHitBallId,
                hitCushionAfterContact,
                List.copyOf(pocketedBallIds),
                List.copyOf(collisionEvents));
    }

    public TableSnapshot snapshot() {
        return new TableSnapshot(balls(), isMoving(), telemetry());
    }

    /**
     * Raycasts from the cue ball along {@code aimAngleRad} to the nearest object ball or cushion
     * and returns a short 1-bounce / deflection guide segment.
     */
    public AimGuide computeAimGuide(double aimAngleRad) {
        MutableBall cue = findMutable(0);
        if (cue == null || cue.pocketed) {
            return new AimGuide(0.0, 0.0, -1, 0.0, 0.0, 0.0, 0.0);
        }
        double dx = Math.cos(aimAngleRad);
        double dz = Math.sin(aimAngleRad);
        double bestT = Double.POSITIVE_INFINITY;
        MutableBall hitBall = null;

        // Swept circle intersection against each active object ball (combined radius = 2 * BALL_RADIUS)
        double combinedR = 2.0 * BALL_RADIUS;
        double combinedRSq = combinedR * combinedR;
        for (MutableBall b : balls) {
            if (b.pocketed || b.id == 0) {
                continue;
            }
            double ocX = cue.x - b.x;
            double ocZ = cue.z - b.z;
            double proj = ocX * dx + ocZ * dz;
            double c = ocX * ocX + ocZ * ocZ - combinedRSq;
            if (c <= 0.0) {
                continue;
            }
            if (proj > 0.0) {
                continue;
            }
            double disc = proj * proj - c;
            if (disc < 0.0) {
                continue;
            }
            double t = -proj - Math.sqrt(disc);
            if (t >= 0.0 && t < bestT) {
                bestT = t;
                hitBall = b;
            }
        }

        // Cushion raycast
        double limitX = HALF_X - BALL_RADIUS;
        double limitZ = HALF_Z - BALL_RADIUS;
        double cushionT = Double.POSITIVE_INFINITY;
        boolean hitXWall = false;
        if (dx > 1e-9) {
            double t = (limitX - cue.x) / dx;
            if (t >= 0.0 && t < cushionT) {
                cushionT = t;
                hitXWall = true;
            }
        } else if (dx < -1e-9) {
            double t = (-limitX - cue.x) / dx;
            if (t >= 0.0 && t < cushionT) {
                cushionT = t;
                hitXWall = true;
            }
        }
        if (dz > 1e-9) {
            double t = (limitZ - cue.z) / dz;
            if (t >= 0.0 && t < cushionT) {
                cushionT = t;
                hitXWall = false;
            }
        } else if (dz < -1e-9) {
            double t = (-limitZ - cue.z) / dz;
            if (t >= 0.0 && t < cushionT) {
                cushionT = t;
                hitXWall = false;
            }
        }

        double guideLen = 0.35;
        if (hitBall != null && bestT < cushionT) {
            double impX = cue.x + dx * bestT;
            double impZ = cue.z + dz * bestT;
            double nx = hitBall.x - impX;
            double nz = hitBall.z - impZ;
            double nLen = Math.hypot(nx, nz);
            if (nLen > 1e-9) {
                nx /= nLen;
                nz /= nLen;
            } else {
                nx = dx;
                nz = dz;
            }
            // Cue ball tangent deflection (v_tangent = v - (v . n) * n)
            double vn = dx * nx + dz * nz;
            double tx = dx - vn * nx;
            double tz = dz - vn * nz;
            double tLen = Math.hypot(tx, tz);
            if (tLen > 1e-6) {
                tx /= tLen;
                tz /= tLen;
            } else {
                tx = 0.0;
                tz = 0.0;
            }
            return new AimGuide(
                    impX,
                    impZ,
                    hitBall.id,
                    impX + tx * guideLen * 0.65,
                    impZ + tz * guideLen * 0.65,
                    hitBall.x + nx * guideLen,
                    hitBall.z + nz * guideLen);
        }

        double safeT = Double.isFinite(cushionT) ? cushionT : 0.0;
        double impX = cue.x + dx * safeT;
        double impZ = cue.z + dz * safeT;
        double rx = hitXWall ? -dx : dx;
        double rz = hitXWall ? dz : -dz;
        return new AimGuide(
                impX,
                impZ,
                -1,
                impX + rx * guideLen,
                impZ + rz * guideLen,
                impX,
                impZ);
    }

    public boolean isCuePlacementValid(double x, double z, boolean kitchenOnly) {
        if (!Double.isFinite(x) || !Double.isFinite(z)) {
            return false;
        }
        double limitX = HALF_X - BALL_RADIUS;
        double limitZ = HALF_Z - BALL_RADIUS;
        if (x < -limitX || x > limitX || z < -limitZ || z > limitZ) {
            return false;
        }
        if (kitchenOnly && x > HEAD_SPOT_X) {
            return false;
        }
        double minSepSq = (2.0 * BALL_RADIUS) * (2.0 * BALL_RADIUS) + 1e-5;
        for (MutableBall b : balls) {
            if (b.pocketed || b.id == 0) {
                continue;
            }
            double dx = x - b.x;
            double dz = z - b.z;
            if (dx * dx + dz * dz < minSepSq) {
                return false;
            }
        }
        return true;
    }

    public boolean placeCueBall(double x, double z, boolean kitchenOnly) {
        if (!isCuePlacementValid(x, z, kitchenOnly)) {
            return false;
        }
        MutableBall cue = findMutable(0);
        if (cue == null) {
            return false;
        }
        cue.x = x;
        cue.z = z;
        cue.vx = 0.0;
        cue.vz = 0.0;
        cue.pocketed = false;
        return true;
    }

    /** Respots a ball at preferred spot or searches along X and fallback Z offsets for the first open spot. */
    public boolean respotBall(int ballId, double preferredX, double preferredZ) {
        MutableBall target = findMutable(ballId);
        if (target == null) {
            return false;
        }
        double limitX = HALF_X - BALL_RADIUS;
        double limitZ = HALF_Z - BALL_RADIUS;
        double clampedZ = Math.max(-limitZ, Math.min(limitZ, preferredZ));
        if (tryPlaceAtZ(target, ballId, preferredX, clampedZ, limitX)) {
            return true;
        }
        double minZ = -HALF_Z + BALL_RADIUS + 0.02;
        double maxZ = HALF_Z - BALL_RADIUS - 0.02;
        double baseZ = Math.max(minZ, Math.min(maxZ, clampedZ));
        double maxAbsOffset = Math.max(Math.abs(baseZ - minZ), Math.abs(maxZ - baseZ));
        int maxStep = (int) Math.ceil(maxAbsOffset / 0.05) + 1;
        for (int step = 1; step <= maxStep; step++) {
            double delta = step * 0.05;
            double plusZ = baseZ + delta;
            if (plusZ <= maxZ + 1e-9 && tryPlaceAtZ(target, ballId, preferredX, Math.min(maxZ, plusZ), limitX)) {
                return true;
            }
            double minusZ = baseZ - delta;
            if (minusZ >= minZ - 1e-9 && tryPlaceAtZ(target, ballId, preferredX, Math.max(minZ, minusZ), limitX)) {
                return true;
            }
        }
        return false;
    }

    private boolean tryPlaceAtZ(MutableBall target, int ballId, double preferredX, double z, double limitX) {
        for (double x = Math.max(-limitX, preferredX); x <= limitX; x += 0.01) {
            if (isSpotFree(ballId, x, z)) {
                target.x = x;
                target.z = z;
                target.vx = 0.0;
                target.vz = 0.0;
                target.pocketed = false;
                return true;
            }
        }
        for (double x = Math.min(limitX, preferredX); x >= -limitX; x -= 0.01) {
            if (isSpotFree(ballId, x, z)) {
                target.x = x;
                target.z = z;
                target.vx = 0.0;
                target.vz = 0.0;
                target.pocketed = false;
                return true;
            }
        }
        return false;
    }

    private boolean isSpotFree(int ignoreId, double x, double z) {
        double minSepSq = (2.0 * BALL_RADIUS) * (2.0 * BALL_RADIUS) + 1e-5;
        for (MutableBall b : balls) {
            if (b.pocketed || b.id == ignoreId) {
                continue;
            }
            double dx = x - b.x;
            double dz = z - b.z;
            if (dx * dx + dz * dz < minSepSq) {
                return false;
            }
        }
        return true;
    }

    private MutableBall findMutable(int id) {
        for (MutableBall b : balls) {
            if (b.id == id) {
                return b;
            }
        }
        return null;
    }

    private static double sanitize(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }
}
