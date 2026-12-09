package dev.fugu.companion.client.boss;

import java.util.EnumMap;
import java.util.Map;

/**
 * Hierarchical 25-bone forward kinematics (FK) skeleton math for Ashvald:
 * 3.9m tall non-voxel gothic black-iron armor + 6.4m double-edged greatsword + 4-segment tattered cape.
 * Coordinates are in model-local meters (Y-up, +Z forward, +X left, -X right).
 */
public final class AshvaldSkeletonMath {
    public static final float TOTAL_HEIGHT_METERS = 3.90f;
    public static final float GREATSWORD_LENGTH_METERS = 6.40f;
    public static final float SWORD_POMMEL_LOCAL_Z = -0.90f;
    public static final float SWORD_GUARD_LOCAL_Z = 0.30f;
    public static final float SWORD_TIP_LOCAL_Z = 5.50f;

    private AshvaldSkeletonMath() {}

    /**
     * Topological parent-before-child bone hierarchy (25 bones).
     */
    public enum BoneId {
        ROOT(null, 0.00f, 0.00f, 0.00f),
        PELVIS(ROOT, 0.00f, 1.95f, 0.00f),
        SPINE_LOWER(PELVIS, 0.00f, 0.40f, 0.00f),
        SPINE_UPPER(SPINE_LOWER, 0.00f, 0.50f, 0.00f),
        NECK(SPINE_UPPER, 0.00f, 0.42f, 0.02f),
        HEAD(NECK, 0.00f, 0.23f, 0.02f),

        L_SHOULDER(SPINE_UPPER, 0.62f, 0.34f, 0.00f),
        L_UPPER_ARM(L_SHOULDER, 0.18f, -0.10f, 0.00f),
        L_FOREARM(L_UPPER_ARM, 0.00f, -0.74f, 0.00f),
        L_HAND(L_FOREARM, 0.00f, -0.68f, 0.00f),

        R_SHOULDER(SPINE_UPPER, -0.62f, 0.34f, 0.00f),
        R_UPPER_ARM(R_SHOULDER, -0.18f, -0.10f, 0.00f),
        R_FOREARM(R_UPPER_ARM, 0.00f, -0.74f, 0.00f),
        R_HAND(R_FOREARM, 0.00f, -0.68f, 0.00f),

        L_THIGH(PELVIS, 0.32f, 0.00f, 0.00f),
        L_SHIN(L_THIGH, 0.00f, -0.92f, 0.00f),
        L_FOOT(L_SHIN, 0.00f, -0.88f, 0.00f),

        R_THIGH(PELVIS, -0.32f, 0.00f, 0.00f),
        R_SHIN(R_THIGH, 0.00f, -0.92f, 0.00f),
        R_FOOT(R_SHIN, 0.00f, -0.88f, 0.00f),

        GREATSWORD(R_HAND, 0.00f, -0.12f, 0.18f),

        CAPE_0(SPINE_UPPER, 0.00f, 0.36f, -0.34f),
        CAPE_1(CAPE_0, 0.00f, -0.62f, 0.00f),
        CAPE_2(CAPE_1, 0.00f, -0.62f, 0.00f),
        CAPE_3(CAPE_2, 0.00f, -0.60f, 0.00f);

        private final BoneId parent;
        private final float pivotX;
        private final float pivotY;
        private final float pivotZ;

        BoneId(BoneId parent, float pivotX, float pivotY, float pivotZ) {
            this.parent = parent;
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.pivotZ = pivotZ;
        }

        public BoneId parent() {
            return parent;
        }

        public float pivotX() {
            return pivotX;
        }

        public float pivotY() {
            return pivotY;
        }

        public float pivotZ() {
            return pivotZ;
        }
    }

    public record Vec3f(float x, float y, float z) {
        public static final Vec3f ZERO = new Vec3f(0.0f, 0.0f, 0.0f);

        public Vec3f add(Vec3f o) {
            return new Vec3f(x + o.x, y + o.y, z + o.z);
        }

        public Vec3f sub(Vec3f o) {
            return new Vec3f(x - o.x, y - o.y, z - o.z);
        }

        public Vec3f scale(float s) {
            return new Vec3f(x * s, y * s, z * s);
        }

        public float length() {
            return (float) Math.sqrt(x * x + y * y + z * z);
        }

        public float distanceTo(Vec3f o) {
            float dx = x - o.x;
            float dy = y - o.y;
            float dz = z - o.z;
            return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        public Vec3f normalize() {
            float len = length();
            return len > 1e-6f ? scale(1.0f / len) : ZERO;
        }

        public Vec3f lerp(Vec3f o, float t) {
            return new Vec3f(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t);
        }
    }

    /**
     * Local bone offset (meters) and Euler rotation (radians, applied Y * X * Z).
     */
    public record BonePose(float tx, float ty, float tz, float rxRad, float ryRad, float rzRad) {
        public static final BonePose ZERO = new BonePose(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);

        public static BonePose rot(float rxRad, float ryRad, float rzRad) {
            return new BonePose(0.0f, 0.0f, 0.0f, rxRad, ryRad, rzRad);
        }

        public static BonePose rotDeg(float rxDeg, float ryDeg, float rzDeg) {
            return new BonePose(
                    0.0f,
                    0.0f,
                    0.0f,
                    (float) Math.toRadians(rxDeg),
                    (float) Math.toRadians(ryDeg),
                    (float) Math.toRadians(rzDeg));
        }

        public static BonePose ofDeg(
                float tx, float ty, float tz, float rxDeg, float ryDeg, float rzDeg) {
            return new BonePose(
                    tx,
                    ty,
                    tz,
                    (float) Math.toRadians(rxDeg),
                    (float) Math.toRadians(ryDeg),
                    (float) Math.toRadians(rzDeg));
        }

        public BonePose lerp(BonePose other, float t) {
            return new BonePose(
                    tx + (other.tx - tx) * t,
                    ty + (other.ty - ty) * t,
                    tz + (other.tz - tz) * t,
                    rxRad + (other.rxRad - rxRad) * t,
                    ryRad + (other.ryRad - ryRad) * t,
                    rzRad + (other.rzRad - rzRad) * t);
        }
    }

    /**
     * Column-major 4x4 float matrix (OpenGL / JOML layout: m[col * 4 + row]).
     */
    public static final class Mat4f {
        private final float[] m;

        private Mat4f(float[] values) {
            this.m = values;
        }

        public static Mat4f identity() {
            return new Mat4f(
                    new float[] {
                        1, 0, 0, 0,
                        0, 1, 0, 0,
                        0, 0, 1, 0,
                        0, 0, 0, 1
                    });
        }

        public static Mat4f fromTranslationEulerYXZ(
                float tx, float ty, float tz, float rx, float ry, float rz) {
            float cx = (float) Math.cos(rx);
            float sx = (float) Math.sin(rx);
            float cy = (float) Math.cos(ry);
            float sy = (float) Math.sin(ry);
            float cz = (float) Math.cos(rz);
            float sz = (float) Math.sin(rz);

            // R = Ry * Rx * Rz
            float r00 = cy * cz + sy * sx * sz;
            float r01 = -cy * sz + sy * sx * cz;
            float r02 = sy * cx;

            float r10 = cx * sz;
            float r11 = cx * cz;
            float r12 = -sx;

            float r20 = -sy * cz + cy * sx * sz;
            float r21 = sy * sz + cy * sx * cz;
            float r22 = cy * cx;

            return new Mat4f(
                    new float[] {
                        r00, r10, r20, 0.0f,
                        r01, r11, r21, 0.0f,
                        r02, r12, r22, 0.0f,
                        tx, ty, tz, 1.0f
                    });
        }

        public Mat4f multiply(Mat4f rhs) {
            float[] a = this.m;
            float[] b = rhs.m;
            float[] out = new float[16];
            for (int col = 0; col < 4; col++) {
                int c = col * 4;
                float b0 = b[c];
                float b1 = b[c + 1];
                float b2 = b[c + 2];
                float b3 = b[c + 3];
                out[c] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3;
                out[c + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3;
                out[c + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3;
                out[c + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3;
            }
            return new Mat4f(out);
        }

        public Vec3f transformPoint(float x, float y, float z) {
            float nx = m[0] * x + m[4] * y + m[8] * z + m[12];
            float ny = m[1] * x + m[5] * y + m[9] * z + m[13];
            float nz = m[2] * x + m[6] * y + m[10] * z + m[14];
            return new Vec3f(nx, ny, nz);
        }

        public Vec3f transformDirection(float x, float y, float z) {
            float nx = m[0] * x + m[4] * y + m[8] * z;
            float ny = m[1] * x + m[5] * y + m[9] * z;
            float nz = m[2] * x + m[6] * y + m[10] * z;
            return new Vec3f(nx, ny, nz);
        }

        public Vec3f translation() {
            return new Vec3f(m[12], m[13], m[14]);
        }

        public float get(int col, int row) {
            return m[col * 4 + row];
        }

        public float[] copyValues() {
            return m.clone();
        }
    }

    public record EvaluatedBone(BoneId id, Mat4f worldMatrix, Vec3f worldPosition) {}

    public record EvaluatedSkeleton(
            EnumMap<BoneId, EvaluatedBone> bones,
            Vec3f swordPommel,
            Vec3f swordGuard,
            Vec3f swordTip) {

        public EvaluatedBone bone(BoneId id) {
            return bones.get(id);
        }

        public Mat4f matrix(BoneId id) {
            return bones.get(id).worldMatrix();
        }

        public Vec3f position(BoneId id) {
            return bones.get(id).worldPosition();
        }
    }

    public static EvaluatedSkeleton evaluate(Map<BoneId, BonePose> localPoses) {
        return evaluate(localPoses, 0.0f);
    }

    /**
     * Evaluates all 25 bones in topological order and computes exact greatsword pommel,
     * crossguard, and tip coordinates relative to the boss entity origin.
     *
     * @param localPoses per-bone local offsets/rotations (missing entries default to {@link BonePose#ZERO})
     * @param rootYawDeg additional yaw rotation around Y in degrees (0 faces +Z)
     */
    public static EvaluatedSkeleton evaluate(Map<BoneId, BonePose> localPoses, float rootYawDeg) {
        EnumMap<BoneId, EvaluatedBone> evaluated = new EnumMap<>(BoneId.class);
        Mat4f yawMatrix =
                rootYawDeg == 0.0f
                        ? Mat4f.identity()
                        : Mat4f.fromTranslationEulerYXZ(
                                0.0f, 0.0f, 0.0f, 0.0f, (float) Math.toRadians(rootYawDeg), 0.0f);

        for (BoneId id : BoneId.values()) {
            BonePose pose = localPoses == null ? BonePose.ZERO : localPoses.getOrDefault(id, BonePose.ZERO);
            Mat4f local =
                    Mat4f.fromTranslationEulerYXZ(
                            id.pivotX() + pose.tx(),
                            id.pivotY() + pose.ty(),
                            id.pivotZ() + pose.tz(),
                            pose.rxRad(),
                            pose.ryRad(),
                            pose.rzRad());
            Mat4f parentWorld =
                    id.parent() == null ? yawMatrix : evaluated.get(id.parent()).worldMatrix();
            Mat4f world = parentWorld.multiply(local);
            evaluated.put(id, new EvaluatedBone(id, world, world.translation()));
        }

        Mat4f swordWorld = evaluated.get(BoneId.GREATSWORD).worldMatrix();
        Vec3f pommel = swordWorld.transformPoint(0.0f, 0.0f, SWORD_POMMEL_LOCAL_Z);
        Vec3f guard = swordWorld.transformPoint(0.0f, 0.0f, SWORD_GUARD_LOCAL_Z);
        Vec3f tip = swordWorld.transformPoint(0.0f, 0.0f, SWORD_TIP_LOCAL_Z);
        return new EvaluatedSkeleton(evaluated, pommel, guard, tip);
    }
}
