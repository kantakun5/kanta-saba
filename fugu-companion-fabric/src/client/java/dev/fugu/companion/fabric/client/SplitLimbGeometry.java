package dev.fugu.companion.fabric.client;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;

/**
 * Splits vertical Minecraft {@link ModelPart.Cube} limb boxes (player skins, overlays, and armor
 * pieces including trims/glint) at an elbow/knee horizontal plane while preserving exact per-vertex
 * UV continuity and adding seam-sampled inner joint caps.
 *
 * <p>Uses 100% standard Minecraft {@link ModelPart.Cube} / {@link ModelPart.Polygon} /
 * {@link ModelPart.Vertex} geometry with zero custom shaders for full Vanilla + Sodium + Iris
 * compatibility.
 */
public final class SplitLimbGeometry {
    private static final float MIN_SPLIT_RATIO = 0.05f;
    private static final float MAX_SPLIT_RATIO = 0.95f;
    private static final float SEAM_CAP_V_FRACTION = 0.08f;
    private static final float EPS = 1.0e-5f;

    private SplitLimbGeometry() {}

    /** Result of splitting one limb cube into an upper half and a joint-pivoted lower half. */
    public record SplitCubePair(
            ModelPart.Cube upper, ModelPart.Cube lower, float jointPivotY, float ratio) {}

    /**
     * Pure-Java UV V-coordinate linear splitter: {@code vTop + (vBot - vTop) * clamp01(ratio)}.
     * Works identically for 64x64 skins, 64x32 armor sheets, HD packs, and trim sprites.
     */
    public static float splitQuadUvV(float vTop, float vBot, float ratio) {
        float t = Float.isFinite(ratio) ? Math.max(0.0f, Math.min(1.0f, ratio)) : 0.5f;
        float vt = Float.isFinite(vTop) ? vTop : 0.0f;
        float vb = Float.isFinite(vBot) ? vBot : vt;
        return vt + (vb - vt) * t;
    }

    /**
     * Splits a limb cube vertically at its natural midpoint {@code (cube.minY + cube.maxY) * 0.5f}
     * (which is {@code y = 4.0} for standard arms {@code [-2, 10]} and {@code y = 6.0} for standard
     * legs {@code [0, 12]}).
     */
    public static SplitCubePair splitCubeVertically(ModelPart.Cube cube) {
        if (cube == null) {
            throw new IllegalArgumentException("cube must not be null");
        }
        float midY = (cube.minY + cube.maxY) * 0.5f;
        return splitCubeVertically(cube, midY);
    }

    /**
     * Splits {@code cube} horizontally at {@code splitY} in the cube's local pixel coordinate space.
     *
     * <ul>
     *   <li><b>Upper cube</b>: spans {@code [actualMinY, splitY]}, preserves the original top face
     *       ({@code -Y}), splits all 4 side faces to {@code [vTop, vMid]}, and adds an inner joint
     *       cap ({@code +Y}) sampled at the {@code vMid} seam.
     *   <li><b>Lower cube</b>: shifted locally by {@code -jointPivotY} so its child {@link
     *       ModelPart} pivots cleanly at {@code (0, jointPivotY, 0)}, splits all 4 side faces to
     *       {@code [vMid, vBot]}, preserves the original bottom face ({@code +Y}), and adds a top
     *       inner joint cap ({@code -Y}) sampled at the {@code vMid} seam.
     * </ul>
     */
    public static SplitCubePair splitCubeVertically(ModelPart.Cube cube, float splitY) {
        if (cube == null) {
            throw new IllegalArgumentException("cube must not be null");
        }
        ModelPart.Polygon[] srcPolys = cube.polygons;
        if (srcPolys == null || srcPolys.length == 0) {
            float pivot = Float.isFinite(splitY) ? splitY : (cube.minY + cube.maxY) * 0.5f;
            ModelPart.Cube empty = buildCubeWithPolygons(0f, 0f, 0f, 0f, 0f, 0f, List.of());
            return new SplitCubePair(empty, empty, pivot, 0.5f);
        }

        float actMinX = Float.POSITIVE_INFINITY;
        float actMaxX = Float.NEGATIVE_INFINITY;
        float actMinY = Float.POSITIVE_INFINITY;
        float actMaxY = Float.NEGATIVE_INFINITY;
        float actMinZ = Float.POSITIVE_INFINITY;
        float actMaxZ = Float.NEGATIVE_INFINITY;
        for (ModelPart.Polygon poly : srcPolys) {
            if (poly == null || poly.vertices() == null) {
                continue;
            }
            for (ModelPart.Vertex v : poly.vertices()) {
                if (v == null) {
                    continue;
                }
                if (v.x() < actMinX) actMinX = v.x();
                if (v.x() > actMaxX) actMaxX = v.x();
                if (v.y() < actMinY) actMinY = v.y();
                if (v.y() > actMaxY) actMaxY = v.y();
                if (v.z() < actMinZ) actMinZ = v.z();
                if (v.z() > actMaxZ) actMaxZ = v.z();
            }
        }
        if (!Float.isFinite(actMinY) || !Float.isFinite(actMaxY)) {
            actMinX = cube.minX;
            actMaxX = cube.maxX;
            actMinY = cube.minY;
            actMaxY = cube.maxY;
            actMinZ = cube.minZ;
            actMaxZ = cube.maxZ;
        }

        float spanY = actMaxY - actMinY;
        float rawSplitY = Float.isFinite(splitY) ? splitY : (actMinY + actMaxY) * 0.5f;
        if (spanY <= EPS) {
            ModelPart.Cube shifted = shiftCubePolygons(cube, rawSplitY);
            return new SplitCubePair(cube, shifted, rawSplitY, 0.5f);
        }

        float minClamped = actMinY + spanY * MIN_SPLIT_RATIO;
        float maxClamped = actMinY + spanY * MAX_SPLIT_RATIO;
        float pivotY = Math.max(minClamped, Math.min(maxClamped, rawSplitY));
        float ratio = (pivotY - actMinY) / spanY;

        List<ModelPart.Polygon> upperPolys = new ArrayList<>(6);
        List<ModelPart.Polygon> lowerPolys = new ArrayList<>(6);

        boolean hasSeamUv = false;
        boolean seamFromFrontFace = false;
        float seamMinU = 0f;
        float seamMaxU = 0f;
        float seamVTop = 0f;
        float seamVBot = 0f;
        float seamVMid = 0f;

        for (ModelPart.Polygon poly : srcPolys) {
            if (poly == null || poly.vertices() == null || poly.vertices().length != 4) {
                continue;
            }
            Vector3fc normal = poly.normal();
            float ny = normal != null ? normal.y() : 0f;
            ModelPart.Vertex[] verts = poly.vertices();

            if (ny < -0.5f) {
                // Original top face (-Y, shoulder/hip end) belongs solely to the upper cube.
                upperPolys.add(new ModelPart.Polygon(copyVertices(verts, 0.0f), normal));
                continue;
            }
            if (ny > 0.5f) {
                // Original bottom face (+Y, wrist/ankle end) belongs solely to the lower cube.
                lowerPolys.add(new ModelPart.Polygon(copyVertices(verts, -pivotY), normal));
                continue;
            }

            // Side face: split vertically along pivotY while preserving exact winding & UVs.
            float qMinY = Float.POSITIVE_INFINITY;
            float qMaxY = Float.NEGATIVE_INFINITY;
            float qMinU = Float.POSITIVE_INFINITY;
            float qMaxU = Float.NEGATIVE_INFINITY;
            for (ModelPart.Vertex v : verts) {
                if (v.y() < qMinY) qMinY = v.y();
                if (v.y() > qMaxY) qMaxY = v.y();
                if (v.u() < qMinU) qMinU = v.u();
                if (v.u() > qMaxU) qMaxU = v.u();
            }

            if (qMaxY <= pivotY + EPS) {
                upperPolys.add(new ModelPart.Polygon(copyVertices(verts, 0.0f), normal));
                continue;
            }
            if (qMinY >= pivotY - EPS) {
                lowerPolys.add(new ModelPart.Polygon(copyVertices(verts, -pivotY), normal));
                continue;
            }

            float yMidThreshold = (qMinY + qMaxY) * 0.5f;
            float vTopSum = 0f;
            int vTopCount = 0;
            float vBotSum = 0f;
            int vBotCount = 0;
            for (ModelPart.Vertex v : verts) {
                if (v.y() <= yMidThreshold) {
                    vTopSum += v.v();
                    vTopCount++;
                } else {
                    vBotSum += v.v();
                    vBotCount++;
                }
            }
            float vTop = vTopCount > 0 ? vTopSum / vTopCount : verts[0].v();
            float vBot = vBotCount > 0 ? vBotSum / vBotCount : verts[2].v();
            float qRatio = (pivotY - qMinY) / Math.max(EPS, qMaxY - qMinY);
            float vMid = splitQuadUvV(vTop, vBot, qRatio);

            boolean isFrontFace = normal != null && normal.z() < -0.5f;
            if (!hasSeamUv || (isFrontFace && !seamFromFrontFace)) {
                hasSeamUv = true;
                seamFromFrontFace = isFrontFace;
                seamMinU = qMinU;
                seamMaxU = qMaxU;
                seamVTop = vTop;
                seamVBot = vBot;
                seamVMid = vMid;
            }

            ModelPart.Vertex[] upperVerts = new ModelPart.Vertex[4];
            ModelPart.Vertex[] lowerVerts = new ModelPart.Vertex[4];
            for (int i = 0; i < 4; i++) {
                ModelPart.Vertex v = verts[i];
                if (v.y() <= yMidThreshold) {
                    upperVerts[i] = v;
                    lowerVerts[i] = new ModelPart.Vertex(v.x(), 0.0f, v.z(), v.u(), vMid);
                } else {
                    upperVerts[i] = new ModelPart.Vertex(v.x(), pivotY, v.z(), v.u(), vMid);
                    lowerVerts[i] =
                            new ModelPart.Vertex(v.x(), v.y() - pivotY, v.z(), v.u(), v.v());
                }
            }
            upperPolys.add(new ModelPart.Polygon(upperVerts, normal));
            lowerPolys.add(new ModelPart.Polygon(lowerVerts, normal));
        }

        // Add seam-sampled inner joint caps so bending 90-120 deg never exposes hollow interiors.
        if (hasSeamUv && (actMaxX - actMinX) > EPS && (actMaxZ - actMinZ) > EPS) {
            float upperCapV0 =
                    splitQuadUvV(seamVTop, seamVBot, Math.max(0.0f, ratio - SEAM_CAP_V_FRACTION));
            float upperCapV1 = seamVMid;
            ModelPart.Vertex[] upperJointCap =
                    new ModelPart.Vertex[] {
                        new ModelPart.Vertex(actMaxX, pivotY, actMinZ, seamMaxU, upperCapV0),
                        new ModelPart.Vertex(actMinX, pivotY, actMinZ, seamMinU, upperCapV0),
                        new ModelPart.Vertex(actMinX, pivotY, actMaxZ, seamMinU, upperCapV1),
                        new ModelPart.Vertex(actMaxX, pivotY, actMaxZ, seamMaxU, upperCapV1)
                    };
            upperPolys.add(new ModelPart.Polygon(upperJointCap, Direction.UP.getUnitVec3f()));

            float lowerCapV0 = seamVMid;
            float lowerCapV1 =
                    splitQuadUvV(seamVTop, seamVBot, Math.min(1.0f, ratio + SEAM_CAP_V_FRACTION));
            ModelPart.Vertex[] lowerJointCap =
                    new ModelPart.Vertex[] {
                        new ModelPart.Vertex(actMaxX, 0.0f, actMaxZ, seamMaxU, lowerCapV0),
                        new ModelPart.Vertex(actMinX, 0.0f, actMaxZ, seamMinU, lowerCapV0),
                        new ModelPart.Vertex(actMinX, 0.0f, actMinZ, seamMinU, lowerCapV1),
                        new ModelPart.Vertex(actMaxX, 0.0f, actMinZ, seamMaxU, lowerCapV1)
                    };
            lowerPolys.add(new ModelPart.Polygon(lowerJointCap, Direction.DOWN.getUnitVec3f()));
        }

        float upperMaxY = Math.max(cube.minY, Math.min(cube.maxY, pivotY));
        float lowerMaxY = Math.max(0.0f, cube.maxY - pivotY);
        ModelPart.Cube upperCube =
                buildCubeWithPolygons(
                        cube.minX, cube.minY, cube.minZ, cube.maxX, upperMaxY, cube.maxZ,
                        upperPolys);
        ModelPart.Cube lowerCube =
                buildCubeWithPolygons(
                        cube.minX, 0.0f, cube.minZ, cube.maxX, lowerMaxY, cube.maxZ, lowerPolys);
        return new SplitCubePair(upperCube, lowerCube, pivotY, ratio);
    }

    private static ModelPart.Vertex[] copyVertices(ModelPart.Vertex[] src, float deltaY) {
        ModelPart.Vertex[] out = new ModelPart.Vertex[src.length];
        for (int i = 0; i < src.length; i++) {
            ModelPart.Vertex v = src[i];
            out[i] =
                    deltaY == 0.0f
                            ? v
                            : new ModelPart.Vertex(v.x(), v.y() + deltaY, v.z(), v.u(), v.v());
        }
        return out;
    }

    private static ModelPart.Cube shiftCubePolygons(ModelPart.Cube cube, float pivotY) {
        List<ModelPart.Polygon> polys = new ArrayList<>(cube.polygons.length);
        for (ModelPart.Polygon poly : cube.polygons) {
            if (poly != null && poly.vertices() != null) {
                polys.add(new ModelPart.Polygon(copyVertices(poly.vertices(), -pivotY), poly.normal()));
            }
        }
        return buildCubeWithPolygons(
                cube.minX,
                cube.minY - pivotY,
                cube.minZ,
                cube.maxX,
                cube.maxY - pivotY,
                cube.maxZ,
                polys);
    }

    private static ModelPart.Cube buildCubeWithPolygons(
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            List<ModelPart.Polygon> polys) {
        int count = Math.min(polys.size(), Direction.values().length);
        Set<Direction> dirs = directionSetOfSize(count);
        ModelPart.Cube cube =
                new ModelPart.Cube(
                        0,
                        0,
                        minX,
                        minY,
                        minZ,
                        Math.max(0.0f, maxX - minX),
                        Math.max(0.0f, maxY - minY),
                        Math.max(0.0f, maxZ - minZ),
                        0.0f,
                        0.0f,
                        0.0f,
                        false,
                        64.0f,
                        64.0f,
                        dirs);
        for (int i = 0; i < count; i++) {
            cube.polygons[i] = polys.get(i);
        }
        return cube;
    }

    private static Set<Direction> directionSetOfSize(int count) {
        EnumSet<Direction> set = EnumSet.noneOf(Direction.class);
        Direction[] values = Direction.values();
        int n = Math.max(0, Math.min(count, values.length));
        for (int i = 0; i < n; i++) {
            set.add(values[i]);
        }
        return set;
    }
}
