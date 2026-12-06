package dev.fugu.companion.fabric.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;

/**
 * Splits vertical Minecraft {@link ModelPart.Cube} limb boxes (player skins, overlays, and armor
 * pieces including trims/glint) at an elbow/knee horizontal plane while preserving exact per-vertex
 * UV continuity, adding seam-sampled inner joint caps, and supplying REAL {@link ModelPart.Cube}
 * constructor parameters ({@code texU, texV, dx, dy, dz, growX/Y/Z, mirror, texW, texH,
 * visibleDirs}) so Sodium's {@code ModelCuboid} bakes exact top/bottom UVs, {@code 64x32} armor
 * sheets, {@code CubeDeformation} inflation, and mirroring.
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
     * Source {@link ModelPart.Cube} box &amp; UV metadata recovered directly from the cube's bounds
     * and polygons so newly constructed split cubes carry exact Vanilla + Sodium parameters.
     */
    public record CubeMetadata(
            int texU,
            int texV,
            float dx,
            float dy,
            float dz,
            float growX,
            float growY,
            float growZ,
            boolean mirror,
            float texW,
            float texH,
            Set<Direction> visibleDirs) {}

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
     * Infers exact {@link ModelPart.Cube} constructor metadata ({@code texU, texV, dx, dy, dz,
     * growX/Y/Z, mirror, texW, texH, visibleDirs}) directly from {@code cube}'s bounds and
     * existing {@code polygons[]}.
     */
    public static CubeMetadata inferCubeMetadata(ModelPart.Cube cube) {
        if (cube == null) {
            throw new IllegalArgumentException("cube must not be null");
        }
        float dx = Math.max(0.0f, cube.maxX - cube.minX);
        float dy = Math.max(0.0f, cube.maxY - cube.minY);
        float dz = Math.max(0.0f, cube.maxZ - cube.minZ);

        ModelPart.Polygon[] srcPolys = cube.polygons;
        if (srcPolys == null || srcPolys.length == 0) {
            return new CubeMetadata(
                    0, 0, dx, dy, dz, 0.0f, 0.0f, 0.0f, false, 64.0f, 64.0f, Set.of());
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
        float growX = 0.0f;
        float growY = 0.0f;
        float growZ = 0.0f;
        if (Float.isFinite(actMinX) && Float.isFinite(actMaxX)) {
            growX = cleanNonNegativeGrow(0.5f * ((actMaxX - actMinX) - dx));
        }
        if (Float.isFinite(actMinY) && Float.isFinite(actMaxY)) {
            growY = cleanNonNegativeGrow(0.5f * ((actMaxY - actMinY) - dy));
        }
        if (Float.isFinite(actMinZ) && Float.isFinite(actMaxZ)) {
            growZ = cleanNonNegativeGrow(0.5f * ((actMaxZ - actMinZ) - dz));
        }

        // 1. Recover texW & texH from side polygons first, then fallback to horizontal caps.
        float texW = 64.0f;
        float texH = 64.0f;
        boolean hasTexW = false;
        boolean hasTexH = false;
        for (ModelPart.Polygon poly : srcPolys) {
            if (poly == null || poly.vertices() == null || poly.vertices().length != 4) {
                continue;
            }
            Vector3fc n = poly.normal();
            if (n == null || Math.abs(n.y()) > 0.5f) {
                continue;
            }
            UvBounds uv = uvBounds(poly.vertices());
            float uSpan = uv.maxU - uv.minU;
            float vSpan = uv.maxV - uv.minV;
            if (!hasTexH && dy > EPS && vSpan > EPS) {
                texH = snapNearInt(dy / vSpan);
                hasTexH = true;
            }
            if (!hasTexW && Math.abs(n.z()) > 0.5f && dx > EPS && uSpan > EPS) {
                texW = snapNearInt(dx / uSpan);
                hasTexW = true;
            }
            if (!hasTexW && Math.abs(n.x()) > 0.5f && dz > EPS && uSpan > EPS) {
                texW = snapNearInt(dz / uSpan);
                hasTexW = true;
            }
        }
        if (!hasTexW || !hasTexH) {
            for (ModelPart.Polygon poly : srcPolys) {
                if (poly == null || poly.vertices() == null || poly.vertices().length != 4) {
                    continue;
                }
                Vector3fc n = poly.normal();
                if (n == null || Math.abs(n.y()) <= 0.5f) {
                    continue;
                }
                UvBounds uv = uvBounds(poly.vertices());
                float uSpan = uv.maxU - uv.minU;
                float vSpan = uv.maxV - uv.minV;
                if (!hasTexW && dx > EPS && uSpan > EPS) {
                    texW = snapNearInt(dx / uSpan);
                    hasTexW = true;
                }
                if (!hasTexH && dz > EPS && vSpan > EPS) {
                    texH = snapNearInt(dz / vSpan);
                    hasTexH = true;
                }
            }
        }
        if (!Float.isFinite(texW) || texW <= EPS) {
            texW = 64.0f;
        }
        if (!Float.isFinite(texH) || texH <= EPS) {
            texH = 64.0f;
        }

        // 2. Recover exact mirror flag from UV orientation along X (NORTH/SOUTH/DOWN/UP) or Z (EAST/WEST).
        boolean mirror = false;
        boolean hasMirror = false;
        for (ModelPart.Polygon poly : srcPolys) {
            if (poly == null || poly.vertices() == null || poly.vertices().length != 4) {
                continue;
            }
            Boolean detected = detectMirrorFromPolygon(poly);
            if (detected != null) {
                mirror = detected;
                hasMirror = true;
                // Prefer NORTH/SOUTH/DOWN/UP over EAST/WEST when available.
                if (poly.normal() != null && Math.abs(poly.normal().x()) <= 0.5f) {
                    break;
                }
            }
        }
        if (!hasMirror) {
            mirror = false;
        }

        // 3. Recover exact texU, texV, and original visibleDirs (undoing X-axis mirrorFacing).
        EnumSet<Direction> visibleDirs = EnumSet.noneOf(Direction.class);
        int texU = 0;
        int texV = 0;
        boolean hasTexU = false;
        boolean hasTexV = false;
        for (ModelPart.Polygon poly : srcPolys) {
            if (poly == null || poly.vertices() == null || poly.vertices().length != 4) {
                continue;
            }
            Vector3fc n = poly.normal();
            if (n == null) {
                continue;
            }
            Direction srcDir = directionFromNormal(n, mirror);
            if (srcDir != null) {
                visibleDirs.add(srcDir);
            }
            UvBounds uv = uvBounds(poly.vertices());
            if (!hasTexU && srcDir != null) {
                float rawU =
                        switch (srcDir) {
                            case WEST -> uv.minU * texW;
                            case NORTH, DOWN -> uv.minU * texW - dz;
                            case EAST, UP -> uv.minU * texW - dz - dx;
                            case SOUTH -> uv.minU * texW - 2.0f * dz - dx;
                        };
                if (Float.isFinite(rawU)) {
                    texU = Math.round(rawU);
                    hasTexU = true;
                }
            }
            if (!hasTexV && srcDir != null) {
                float rawV =
                        (srcDir == Direction.DOWN || srcDir == Direction.UP)
                                ? uv.minV * texH
                                : uv.minV * texH - dz;
                if (Float.isFinite(rawV)) {
                    texV = Math.round(rawV);
                    hasTexV = true;
                }
            }
        }

        return new CubeMetadata(
                texU,
                texV,
                dx,
                dy,
                dz,
                growX,
                growY,
                growZ,
                mirror,
                texW,
                texH,
                Collections.unmodifiableSet(visibleDirs));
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
     *   <li><b>Upper cube</b>: constructed with real {@code (texU, texV, dyUpper, grow, mirror,
     *       texW, texH, dirs)} for Sodium, then refines {@code polygons[]} with the exact original
     *       top face ({@code -Y}), split side faces {@code [vTop, vMid]}, and seam-sampled inner
     *       joint cap ({@code +Y}) for Vanilla.
     *   <li><b>Lower cube</b>: constructed with real {@code (texU, texV + round(dyUpper), dyLower,
     *       grow, mirror, texW, texH, dirs)} shifted by {@code -jointPivotY} for Sodium, then
     *       refines {@code polygons[]} with split side faces {@code [vMid, vBot]}, exact original
     *       bottom face ({@code +Y}), and top inner joint cap ({@code -Y}) for Vanilla.
     * </ul>
     */
    public static SplitCubePair splitCubeVertically(ModelPart.Cube cube, float splitY) {
        return splitCubeInternal(cube, splitY, true);
    }

    /**
     * Constructs the upper/lower split {@link ModelPart.Cube}s using inferred constructor metadata
     * WITHOUT applying post-construction {@code polygons[]} refinement. Intended for verifying that
     * Sodium's {@code ModelCuboid} (captured inside {@code ModelPart.Cube.<init>}) receives exact
     * top/bottom UVs, {@code 64x32} armor sheets, deformation inflation, and mirroring.
     */
    static SplitCubePair constructRawSplitCubesForTest(ModelPart.Cube cube, float splitY) {
        return splitCubeInternal(cube, splitY, false);
    }

    private static SplitCubePair splitCubeInternal(
            ModelPart.Cube cube, float splitY, boolean applyVanillaPolygonRefinement) {
        if (cube == null) {
            throw new IllegalArgumentException("cube must not be null");
        }
        CubeMetadata meta = inferCubeMetadata(cube);
        ModelPart.Polygon[] srcPolys = cube.polygons;
        if (srcPolys == null || srcPolys.length == 0) {
            float pivot = Float.isFinite(splitY) ? splitY : (cube.minY + cube.maxY) * 0.5f;
            ModelPart.Cube empty =
                    new ModelPart.Cube(
                            meta.texU(),
                            meta.texV(),
                            cube.minX,
                            cube.minY,
                            cube.minZ,
                            meta.dx(),
                            0.0f,
                            meta.dz(),
                            meta.growX(),
                            meta.growY(),
                            meta.growZ(),
                            meta.mirror(),
                            meta.texW(),
                            meta.texH(),
                            Set.of());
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
            ModelPart.Cube shifted = shiftCubePolygons(cube, meta, rawSplitY, applyVanillaPolygonRefinement);
            return new SplitCubePair(cube, shifted, rawSplitY, 0.5f);
        }

        float minClamped = actMinY + spanY * MIN_SPLIT_RATIO;
        float maxClamped = actMinY + spanY * MAX_SPLIT_RATIO;
        float pivotY = Math.max(minClamped, Math.min(maxClamped, rawSplitY));
        float ratio = (pivotY - actMinY) / spanY;

        List<ModelPart.Polygon> upperPolys = new ArrayList<>(6);
        List<ModelPart.Polygon> lowerPolys = new ArrayList<>(6);
        EnumSet<Direction> upperDirs = EnumSet.noneOf(Direction.class);
        EnumSet<Direction> lowerDirs = EnumSet.noneOf(Direction.class);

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
            Direction srcDir = directionFromNormal(normal, meta.mirror());

            if (ny < -0.5f) {
                // Original top face (-Y, shoulder/hip end) belongs solely to the upper cube.
                upperPolys.add(new ModelPart.Polygon(copyVertices(verts, 0.0f), normal));
                upperDirs.add(Direction.DOWN);
                continue;
            }
            if (ny > 0.5f) {
                // Original bottom face (+Y, wrist/ankle end) belongs solely to the lower cube.
                lowerPolys.add(new ModelPart.Polygon(copyVertices(verts, -pivotY), normal));
                lowerDirs.add(Direction.UP);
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
                if (srcDir != null) upperDirs.add(srcDir);
                continue;
            }
            if (qMinY >= pivotY - EPS) {
                lowerPolys.add(new ModelPart.Polygon(copyVertices(verts, -pivotY), normal));
                if (srcDir != null) lowerDirs.add(srcDir);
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
            if (srcDir != null) {
                upperDirs.add(srcDir);
                lowerDirs.add(srcDir);
            }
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
            upperDirs.add(Direction.UP);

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
            lowerDirs.add(Direction.DOWN);
        }

        float upperMaxY = Math.max(cube.minY, Math.min(cube.maxY, pivotY));
        float dyUpper = Math.max(0.0f, upperMaxY - cube.minY);
        float dyLower = Math.max(0.0f, cube.maxY - upperMaxY);
        float lowerMinY = upperMaxY - pivotY;
        int lowerTexV = meta.texV() + Math.round(dyUpper);

        Set<Direction> finalUpperDirs = fitDirectionSet(upperDirs, upperPolys.size());
        Set<Direction> finalLowerDirs = fitDirectionSet(lowerDirs, lowerPolys.size());

        ModelPart.Cube upperCube =
                buildCube(
                        meta.texU(),
                        meta.texV(),
                        cube.minX,
                        cube.minY,
                        cube.minZ,
                        meta.dx(),
                        dyUpper,
                        meta.dz(),
                        meta.growX(),
                        meta.growY(),
                        meta.growZ(),
                        meta.mirror(),
                        meta.texW(),
                        meta.texH(),
                        finalUpperDirs,
                        upperPolys,
                        applyVanillaPolygonRefinement);
        ModelPart.Cube lowerCube =
                buildCube(
                        meta.texU(),
                        lowerTexV,
                        cube.minX,
                        lowerMinY,
                        cube.minZ,
                        meta.dx(),
                        dyLower,
                        meta.dz(),
                        meta.growX(),
                        meta.growY(),
                        meta.growZ(),
                        meta.mirror(),
                        meta.texW(),
                        meta.texH(),
                        finalLowerDirs,
                        lowerPolys,
                        applyVanillaPolygonRefinement);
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

    private static ModelPart.Cube shiftCubePolygons(
            ModelPart.Cube cube,
            CubeMetadata meta,
            float pivotY,
            boolean applyVanillaPolygonRefinement) {
        List<ModelPart.Polygon> polys = new ArrayList<>(cube.polygons.length);
        EnumSet<Direction> dirs = EnumSet.noneOf(Direction.class);
        for (ModelPart.Polygon poly : cube.polygons) {
            if (poly != null && poly.vertices() != null) {
                polys.add(new ModelPart.Polygon(copyVertices(poly.vertices(), -pivotY), poly.normal()));
                Direction dir = directionFromNormal(poly.normal(), meta.mirror());
                if (dir != null) {
                    dirs.add(dir);
                }
            }
        }
        Set<Direction> finalDirs = fitDirectionSet(dirs, polys.size());
        return buildCube(
                meta.texU(),
                meta.texV(),
                cube.minX,
                cube.minY - pivotY,
                cube.minZ,
                meta.dx(),
                meta.dy(),
                meta.dz(),
                meta.growX(),
                meta.growY(),
                meta.growZ(),
                meta.mirror(),
                meta.texW(),
                meta.texH(),
                finalDirs,
                polys,
                applyVanillaPolygonRefinement);
    }

    private static ModelPart.Cube buildCube(
            int texU,
            int texV,
            float minX,
            float minY,
            float minZ,
            float dx,
            float dy,
            float dz,
            float growX,
            float growY,
            float growZ,
            boolean mirror,
            float texW,
            float texH,
            Set<Direction> dirs,
            List<ModelPart.Polygon> polys,
            boolean applyVanillaPolygonRefinement) {
        ModelPart.Cube cube =
                new ModelPart.Cube(
                        texU,
                        texV,
                        minX,
                        minY,
                        minZ,
                        Math.max(0.0f, dx),
                        Math.max(0.0f, dy),
                        Math.max(0.0f, dz),
                        Math.max(0.0f, growX),
                        Math.max(0.0f, growY),
                        Math.max(0.0f, growZ),
                        mirror,
                        texW,
                        texH,
                        dirs);
        if (applyVanillaPolygonRefinement) {
            int count = Math.min(cube.polygons.length, polys.size());
            for (int i = 0; i < count; i++) {
                cube.polygons[i] = polys.get(i);
            }
        }
        return cube;
    }

    private static Set<Direction> fitDirectionSet(EnumSet<Direction> preferred, int targetSize) {
        int clampedTarget = Math.max(0, Math.min(targetSize, Direction.values().length));
        EnumSet<Direction> result = EnumSet.copyOf(preferred);
        if (result.size() < clampedTarget) {
            for (Direction d : Direction.values()) {
                if (result.size() >= clampedTarget) {
                    break;
                }
                result.add(d);
            }
        } else if (result.size() > clampedTarget) {
            EnumSet<Direction> trimmed = EnumSet.noneOf(Direction.class);
            for (Direction d : result) {
                if (trimmed.size() >= clampedTarget) {
                    break;
                }
                trimmed.add(d);
            }
            return trimmed;
        }
        return result;
    }

    private record UvBounds(float minU, float maxU, float minV, float maxV) {}

    private static UvBounds uvBounds(ModelPart.Vertex[] verts) {
        float minU = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        for (ModelPart.Vertex v : verts) {
            if (v == null) {
                continue;
            }
            if (v.u() < minU) minU = v.u();
            if (v.u() > maxU) maxU = v.u();
            if (v.v() < minV) minV = v.v();
            if (v.v() > maxV) maxV = v.v();
        }
        return new UvBounds(minU, maxU, minV, maxV);
    }

    private static Boolean detectMirrorFromPolygon(ModelPart.Polygon poly) {
        Vector3fc n = poly.normal();
        ModelPart.Vertex[] verts = poly.vertices();
        if (n == null || verts == null || verts.length != 4) {
            return null;
        }
        if (Math.abs(n.z()) > 0.5f || Math.abs(n.y()) > 0.5f) {
            float minX = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            for (ModelPart.Vertex v : verts) {
                if (v.x() < minX) minX = v.x();
                if (v.x() > maxX) maxX = v.x();
            }
            if (maxX - minX <= EPS) {
                return null;
            }
            float midX = 0.5f * (minX + maxX);
            float uLow = 0.0f;
            int cLow = 0;
            float uHigh = 0.0f;
            int cHigh = 0;
            for (ModelPart.Vertex v : verts) {
                if (v.x() < midX) {
                    uLow += v.u();
                    cLow++;
                } else {
                    uHigh += v.u();
                    cHigh++;
                }
            }
            if (cLow == 0 || cHigh == 0) {
                return null;
            }
            float du = (uHigh / cHigh) - (uLow / cLow);
            if (Math.abs(du) <= EPS) {
                return null;
            }
            // SOUTH has du/dx < 0 unmirrored and du/dx > 0 mirrored; NORTH/DOWN/UP have du/dx > 0 unmirrored.
            return n.z() > 0.5f ? (du > 0.0f) : (du < 0.0f);
        }
        if (Math.abs(n.x()) > 0.5f) {
            float minZ = Float.POSITIVE_INFINITY;
            float maxZ = Float.NEGATIVE_INFINITY;
            for (ModelPart.Vertex v : verts) {
                if (v.z() < minZ) minZ = v.z();
                if (v.z() > maxZ) maxZ = v.z();
            }
            if (maxZ - minZ <= EPS) {
                return null;
            }
            float midZ = 0.5f * (minZ + maxZ);
            float uLow = 0.0f;
            int cLow = 0;
            float uHigh = 0.0f;
            int cHigh = 0;
            for (ModelPart.Vertex v : verts) {
                if (v.z() < midZ) {
                    uLow += v.u();
                    cLow++;
                } else {
                    uHigh += v.u();
                    cHigh++;
                }
            }
            if (cLow == 0 || cHigh == 0) {
                return null;
            }
            float du = (uHigh / cHigh) - (uLow / cLow);
            if (Math.abs(du) <= EPS) {
                return null;
            }
            // EAST has du/dz > 0 unmirrored and du/dz < 0 mirrored; WEST is opposite.
            return n.x() > 0.5f ? (du < 0.0f) : (du > 0.0f);
        }
        return null;
    }

    private static Direction directionFromNormal(Vector3fc n, boolean mirror) {
        if (n == null) {
            return null;
        }
        if (n.y() < -0.5f) return Direction.DOWN;
        if (n.y() > 0.5f) return Direction.UP;
        if (n.z() < -0.5f) return Direction.NORTH;
        if (n.z() > 0.5f) return Direction.SOUTH;
        if (n.x() < -0.5f) return mirror ? Direction.EAST : Direction.WEST;
        if (n.x() > 0.5f) return mirror ? Direction.WEST : Direction.EAST;
        return null;
    }

    private static float cleanNonNegativeGrow(float raw) {
        if (!Float.isFinite(raw) || raw <= EPS) {
            return 0.0f;
        }
        return raw;
    }

    private static float snapNearInt(float value) {
        if (!Float.isFinite(value)) {
            return 64.0f;
        }
        float rounded = Math.round(value);
        return Math.abs(value - rounded) < 1.0e-2f ? rounded : value;
    }
}
