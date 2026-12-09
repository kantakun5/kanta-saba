package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.fabric.client.boss.AshvaldTextures.UvRect;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * High-detail pure-Java gothic 3D geometry builder for Ashvald ("Lord of Cinders").
 *
 * <p>All meshes are pre-baked per {@link BoneId} in bone-local meters using multi-ring lofted
 * gothic armor tubes (10–16 sides), curved lamellar armor shells, faceted cathedral spires,
 * Bezier-curved horn blades, gothic rib arches, articulated chain links, a 6.40m hollow-ground
 * ultra-greatsword, and multi-strip undulating tattered cape panels with baked per-quad AO.
 *
 * <p>Every quad is strictly oriented with finite coordinates, unit normals, and outward
 * counter-clockwise (CCW) winding ({@code dot((B - A) x (C - B), N) > 0}) so it is fully
 * unit-testable without OpenGL and runs smoothly at 144fps on standard SubmitNodeCollector paths.
 */
public final class AshvaldMeshGeometry {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int IRON_LIGHT = 0xFFF2EFF6;
    private static final int IRON_MID = 0xFFDCD6E2;
    private static final int IRON_DARK = 0xFFB8B0C0;
    private static final int IRON_DEEP = 0xFF948C9C;
    private static final int BRASS_BRIGHT = 0xFFFCE2B0;
    private static final int BRASS_MID = 0xFFE5C48B;
    private static final int BRASS_DARK = 0xFFB5925B;
    private static final int CAPE_TINT = 0xFFFFFFFF;
    private static final int CAPE_LINING = 0xFFC2AEB4;

    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final float MIN_CAP_RADIUS = 0.004f;

    public record Quad(
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float nx, float ny, float nz,
            int argb,
            boolean emissive,
            float bladeSpanT) {}

    public record BoneMesh(BoneId boneId, List<Quad> armorQuads, List<Quad> emissiveQuads) {
        public boolean isEmpty() {
            return armorQuads.isEmpty() && emissiveQuads.isEmpty();
        }
    }

    private record RingProfile(
            float cx,
            float cy,
            float cz,
            float rx,
            float rz,
            float fluteAmp,
            int fluteFreq,
            float ao) {
        RingProfile(float cx, float cy, float cz, float rx, float rz, float ao) {
            this(cx, cy, cz, rx, rz, 0.0f, 0, ao);
        }
    }

    private static final Map<BoneId, BoneMesh> BONE_MESHES = buildAllBoneMeshes();
    private static final List<Quad> ROCK_DEBRIS_MESH = buildRockDebrisMesh();

    private AshvaldMeshGeometry() {}

    public static Map<BoneId, BoneMesh> boneMeshes() {
        return BONE_MESHES;
    }

    public static BoneMesh meshFor(BoneId id) {
        return BONE_MESHES.get(id);
    }

    public static List<Quad> rockDebrisMesh() {
        return ROCK_DEBRIS_MESH;
    }

    public static int totalArmorQuads() {
        int total = 0;
        for (BoneMesh bm : BONE_MESHES.values()) {
            total += bm.armorQuads().size();
        }
        return total;
    }

    public static int totalEmissiveQuads() {
        int total = 0;
        for (BoneMesh bm : BONE_MESHES.values()) {
            total += bm.emissiveQuads().size();
        }
        return total;
    }

    private static Map<BoneId, BoneMesh> buildAllBoneMeshes() {
        EnumMap<BoneId, BoneMesh> map = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            List<Quad> armor = new ArrayList<>();
            List<Quad> emissive = new ArrayList<>();
            switch (id) {
                case ROOT -> {} // root origin transform only
                case PELVIS -> buildPelvis(armor, emissive);
                case SPINE_LOWER -> buildSpineLower(armor);
                case SPINE_UPPER -> buildSpineUpper(armor, emissive);
                case NECK -> buildNeck(armor);
                case HEAD -> buildHeadAndCrown(armor, emissive);
                case L_SHOULDER -> buildLeftPauldron(armor, emissive);
                case R_SHOULDER -> buildRightPauldron(armor, emissive);
                case L_UPPER_ARM -> buildUpperArm(armor, 1.0f);
                case R_UPPER_ARM -> buildUpperArm(armor, -1.0f);
                case L_FOREARM -> buildForearm(armor, 1.0f);
                case R_FOREARM -> buildForearm(armor, -1.0f);
                case L_HAND -> buildGauntletHand(armor, 1.0f);
                case R_HAND -> buildGauntletHand(armor, -1.0f);
                case L_THIGH -> buildThigh(armor, 1.0f);
                case R_THIGH -> buildThigh(armor, -1.0f);
                case L_SHIN -> buildShinAndKnee(armor, 1.0f);
                case R_SHIN -> buildShinAndKnee(armor, -1.0f);
                case L_FOOT -> buildSabatonFoot(armor, 1.0f);
                case R_FOOT -> buildSabatonFoot(armor, -1.0f);
                case GREATSWORD -> buildGreatsword(armor, emissive);
                case CAPE_0 -> buildCapeSegment(armor, emissive, 0, 0.56f, 0.65f, 0.64f, false);
                case CAPE_1 -> buildCapeSegment(armor, emissive, 1, 0.65f, 0.74f, 0.64f, false);
                case CAPE_2 -> buildCapeSegment(armor, emissive, 2, 0.74f, 0.82f, 0.62f, false);
                case CAPE_3 -> buildCapeSegment(armor, emissive, 3, 0.82f, 0.90f, 0.64f, true);
            }
            map.put(
                    id,
                    new BoneMesh(
                            id,
                            Collections.unmodifiableList(armor),
                            Collections.unmodifiableList(emissive)));
        }
        return Collections.unmodifiableMap(map);
    }

    // =========================================================================
    // 1. PELVIS, SPINE, NECK, HEAD & CATHEDRAL SPIRE CROWN
    // =========================================================================

    private static void buildPelvis(List<Quad> armor, List<Quad> emissive) {
        // 12-sided forged gothic waist girdle with subtle fluting
        RingProfile[] girdle = {
            new RingProfile(0.0f, -0.18f, 0.0f, 0.35f, 0.24f, 0.03f, 6, 0.74f),
            new RingProfile(0.0f, -0.06f, 0.0f, 0.40f, 0.27f, 0.04f, 6, 0.86f),
            new RingProfile(0.0f, 0.05f, 0.0f, 0.43f, 0.29f, 0.03f, 6, 0.95f),
            new RingProfile(0.0f, 0.14f, 0.0f, 0.39f, 0.26f, 0.02f, 6, 0.90f)
        };
        addLoftedRingStrip(
                armor, 12, girdle, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Heavy riveted war-belt band around waist
        RingProfile[] belt = {
            new RingProfile(0.0f, 0.01f, 0.0f, 0.445f, 0.305f, 0.85f),
            new RingProfile(0.0f, 0.07f, 0.0f, 0.455f, 0.312f, 1.00f),
            new RingProfile(0.0f, 0.12f, 0.0f, 0.442f, 0.302f, 0.88f)
        };
        addLoftedRingStrip(
                armor, 12, belt, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // Ornate gothic belt buckle crest (+Z front)
        addCurvedArmorShell(
                armor,
                0.0f,
                0.15f,
                -26.0f,
                26.0f,
                4,
                new float[] {-0.03f, 0.06f, 0.15f},
                new float[] {0.17f, 0.21f, 0.17f},
                new float[] {0.0f, 0.025f, 0.0f},
                0.032f,
                new float[] {0.82f, 1.02f, 0.92f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_BRIGHT,
                false);
        // Central buckle diamond finial
        addFacetedSpire(
                armor,
                0.0f, 0.06f, 0.35f, 0.045f, 0.045f,
                0.0f, 0.06f, 0.42f,
                6, 1, 1.0f, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);

        // Left & right 3-tiered curved lamellar tassets (草摺) flaring over thighs
        for (int side = -1; side <= 1; side += 2) {
            float startDeg = side > 0 ? 34.0f : -146.0f;
            float endDeg = side > 0 ? 146.0f : -34.0f;
            for (int tier = 0; tier < 3; tier++) {
                float topY = -0.02f - tier * 0.14f;
                float midY = topY - 0.08f;
                float botY = topY - 0.17f;
                float baseR = 0.42f + tier * 0.042f;
                float aoTier = 0.96f - tier * 0.08f;
                addCurvedArmorShell(
                        armor,
                        side * 0.03f,
                        0.0f,
                        startDeg,
                        endDeg,
                        4,
                        new float[] {topY, midY, botY},
                        new float[] {baseR, baseR + 0.032f, baseR + 0.055f},
                        new float[] {0.0f, 0.0f, 0.0f},
                        0.028f,
                        new float[] {aoTier, aoTier * 0.95f, aoTier * 0.80f},
                        tier == 2 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                        tier == 2 ? BRASS_MID : IRON_MID,
                        false);
            }
        }

        // Front (3 strips) & Back (3 strips) tattered waist banners (double-sided with nz > 0.5 and nz < -0.5)
        float[] bannerCentersX = {-0.18f, 0.0f, 0.18f};
        float[] bannerLengths = {0.58f, 0.72f, 0.58f};
        float[] bannerWidths = {0.082f, 0.098f, 0.082f};
        for (int sideZ = -1; sideZ <= 1; sideZ += 2) {
            float baseZ = sideZ > 0 ? 0.305f : -0.305f;
            float flareDir = sideZ > 0 ? 1.0f : -1.0f;
            for (int i = 0; i < 3; i++) {
                float cx = bannerCentersX[i];
                float wTop = bannerWidths[i];
                float len = bannerLengths[i];
                int segs = 3;
                for (int s = 0; s < segs; s++) {
                    float f0 = s / (float) segs;
                    float f1 = (s + 1) / (float) segs;
                    float y0 = -0.02f - len * f0;
                    float y1 = -0.02f - len * f1;
                    float z0 = baseZ + flareDir * (0.045f * f0 + 0.015f * (float) Math.sin(f0 * Math.PI));
                    float z1 = baseZ + flareDir * (0.045f * f1 + 0.015f * (float) Math.sin(f1 * Math.PI));
                    float hw0 = wTop * (1.0f + 0.18f * f0);
                    float hw1 = wTop * (s == segs - 1 ? 0.82f : (1.0f + 0.18f * f1));
                    float u0 = AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.15f + i * 0.25f);
                    float u1 = AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.40f + i * 0.25f);
                    float v0 = AshvaldTextures.UV_CAPE_CLOTH.lerpV(f0);
                    float v1 = AshvaldTextures.UV_CAPE_CLOTH.lerpV(f1);
                    int tint = shadeArgb(CAPE_TINT, 0.96f - 0.14f * f0);

                    addDoubleSidedStripQuad(
                            armor,
                            cx - hw0, y0, z0, u0, v0,
                            cx + hw0, y0, z0, u1, v0,
                            cx + hw1, y1, z1, u1, v1,
                            cx - hw1, y1, z1, u0, v1,
                            0.008f, tint, false);
                    if (s >= 1) {
                        addDoubleSidedStripQuad(
                                emissive,
                                cx - hw0, y0, z0 + flareDir * 0.004f, u0, v0,
                                cx + hw0, y0, z0 + flareDir * 0.004f, u1, v0,
                                cx + hw1, y1, z1 + flareDir * 0.004f, u1, v1,
                                cx - hw1, y1, z1 + flareDir * 0.004f, u0, v1,
                                0.008f, WHITE, true);
                    }
                }
            }
        }
    }

    private static void buildSpineLower(List<Quad> armor) {
        // 12-sided wasp-waist sculpted lower cuirass flaring upward into the ribcage
        RingProfile[] waist = {
            new RingProfile(0.0f, -0.06f, 0.0f, 0.34f, 0.23f, 0.04f, 6, 0.76f),
            new RingProfile(0.0f, 0.10f, 0.01f, 0.36f, 0.25f, 0.05f, 6, 0.85f),
            new RingProfile(0.0f, 0.30f, 0.02f, 0.42f, 0.28f, 0.05f, 6, 0.93f),
            new RingProfile(0.0f, 0.50f, 0.01f, 0.47f, 0.31f, 0.04f, 6, 0.98f)
        };
        addLoftedRingStrip(
                armor, 12, waist, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // Front segmented abdominal lamellar plates (2 overlapping curved lames)
        for (int i = 0; i < 2; i++) {
            float yBase = 0.04f + i * 0.20f;
            addCurvedArmorShell(
                    armor,
                    0.0f,
                    0.02f,
                    -48.0f,
                    48.0f,
                    4,
                    new float[] {yBase, yBase + 0.10f, yBase + 0.19f},
                    new float[] {0.29f + i * 0.03f, 0.315f + i * 0.03f, 0.30f + i * 0.03f},
                    new float[] {0.0f, 0.015f, 0.0f},
                    0.025f,
                    new float[] {0.82f, 0.98f, 0.88f},
                    AshvaldTextures.UV_BLACK_IRON,
                    IRON_MID,
                    false);
        }

        // Lower 2 dorsal curved spine blades (part of 5-blade dorsal spine ridge)
        addCurvedHorn(
                armor,
                0.0f, 0.12f, -0.25f,
                0.0f, 0.10f, -0.44f,
                0.0f, 0.24f, -0.52f,
                0.046f, 0.072f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
        addCurvedHorn(
                armor,
                0.0f, 0.34f, -0.28f,
                0.0f, 0.34f, -0.48f,
                0.0f, 0.50f, -0.58f,
                0.050f, 0.078f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
    }

    private static void buildSpineUpper(List<Quad> armor, List<Quad> emissive) {
        // 12-sided broad forged cathedral cuirass (tapered lower chest -> massive shoulders)
        RingProfile[] chest = {
            new RingProfile(0.0f, -0.08f, 0.0f, 0.45f, 0.30f, 0.04f, 6, 0.78f),
            new RingProfile(0.0f, 0.10f, 0.02f, 0.54f, 0.34f, 0.05f, 6, 0.92f),
            new RingProfile(0.0f, 0.28f, 0.01f, 0.59f, 0.36f, 0.05f, 6, 1.00f),
            new RingProfile(0.0f, 0.44f, -0.01f, 0.50f, 0.31f, 0.03f, 6, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, chest, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Recessed multi-layered Ash Furnace Core (灰の炉心) in center chest (+Z)
        RingProfile[] coreHousing = {
            new RingProfile(0.0f, 0.03f, 0.28f, 0.21f, 0.12f, 0.08f, 8, 0.72f),
            new RingProfile(0.0f, 0.16f, 0.31f, 0.26f, 0.14f, 0.09f, 8, 0.90f),
            new RingProfile(0.0f, 0.29f, 0.30f, 0.25f, 0.13f, 0.08f, 8, 0.95f),
            new RingProfile(0.0f, 0.39f, 0.26f, 0.18f, 0.10f, 0.06f, 8, 0.80f)
        };
        addLoftedRingStrip(
                armor, 10, coreHousing, true, true, AshvaldTextures.UV_CHEST_CORE, IRON_LIGHT, false, -1.0f);

        // Glowing multi-layered inner furnace ember core
        RingProfile[] coreGlow = {
            new RingProfile(0.0f, 0.05f, 0.30f, 0.19f, 0.115f, 0.06f, 8, 1.0f),
            new RingProfile(0.0f, 0.17f, 0.335f, 0.24f, 0.135f, 0.08f, 8, 1.0f),
            new RingProfile(0.0f, 0.29f, 0.325f, 0.23f, 0.125f, 0.07f, 8, 1.0f),
            new RingProfile(0.0f, 0.38f, 0.285f, 0.16f, 0.095f, 0.05f, 8, 1.0f)
        };
        addLoftedRingStrip(
                emissive, 10, coreGlow, false, false, AshvaldTextures.UV_CHEST_CORE, WHITE, true, -1.0f);

        // 6 radially arching gothic rib bars framing the Ash Furnace Core (3 left, 3 right)
        float[] ribYStart = {0.06f, 0.19f, 0.32f};
        float[] ribYEnd = {0.02f, 0.17f, 0.35f};
        float[] ribOutX = {0.42f, 0.50f, 0.48f};
        for (int side = -1; side <= 1; side += 2) {
            for (int r = 0; r < 3; r++) {
                float sx = side * 0.11f;
                float sy = ribYStart[r];
                float sz = 0.42f;
                float mx = side * (ribOutX[r] * 0.68f);
                float my = (sy + ribYEnd[r]) * 0.5f + 0.03f;
                float mz = 0.44f - r * 0.02f;
                float ex = side * ribOutX[r];
                float ey = ribYEnd[r];
                float ez = 0.14f;
                addCurvedRib(
                        armor,
                        sx, sy, sz,
                        mx, my, mz,
                        ex, ey, ez,
                        0.032f, 0.036f, 4,
                        r == 2 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                        r == 2 ? BRASS_MID : IRON_LIGHT);
            }
        }

        // Upper gorget base ring with brass trim
        RingProfile[] gorgetBase = {
            new RingProfile(0.0f, 0.38f, 0.0f, 0.36f, 0.28f, 0.85f),
            new RingProfile(0.0f, 0.46f, 0.0f, 0.38f, 0.30f, 1.00f),
            new RingProfile(0.0f, 0.51f, 0.0f, 0.34f, 0.27f, 0.90f)
        };
        addLoftedRingStrip(
                armor, 12, gorgetBase, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // Upper 3 dorsal curved spine blades (completing the 5-blade dorsal spine column)
        addCurvedHorn(
                armor,
                0.0f, 0.04f, -0.32f,
                0.0f, 0.08f, -0.54f,
                0.0f, 0.24f, -0.62f,
                0.054f, 0.082f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
        addCurvedHorn(
                armor,
                0.0f, 0.22f, -0.34f,
                0.0f, 0.28f, -0.58f,
                0.0f, 0.46f, -0.64f,
                0.052f, 0.080f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        addCurvedHorn(
                armor,
                0.0f, 0.38f, -0.31f,
                0.0f, 0.46f, -0.52f,
                0.0f, 0.62f, -0.54f,
                0.044f, 0.068f, 6, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
    }

    private static void buildNeck(List<Quad> armor) {
        // 10-sided armored mail/underlayer neck column
        RingProfile[] neckCol = {
            new RingProfile(0.0f, -0.05f, 0.0f, 0.17f, 0.17f, 0.72f),
            new RingProfile(0.0f, 0.08f, 0.0f, 0.15f, 0.155f, 0.80f),
            new RingProfile(0.0f, 0.23f, 0.0f, 0.145f, 0.15f, 0.88f)
        };
        addLoftedRingStrip(
                armor, 10, neckCol, true, true, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP, false, -1.0f);

        // Multi-tiered high gothic gorget collar (front chin shield + high rear nape guard)
        addCurvedArmorShell(
                armor,
                0.0f,
                0.0f,
                -70.0f,
                70.0f,
                5,
                new float[] {-0.02f, 0.08f, 0.17f},
                new float[] {0.22f, 0.24f, 0.25f},
                new float[] {0.0f, 0.015f, 0.025f},
                0.022f,
                new float[] {0.82f, 0.96f, 0.90f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_MID,
                false);
        addCurvedArmorShell(
                armor,
                0.0f,
                -0.01f,
                110.0f,
                250.0f,
                5,
                new float[] {-0.02f, 0.10f, 0.22f},
                new float[] {0.23f, 0.25f, 0.27f},
                new float[] {0.0f, -0.015f, -0.03f},
                0.022f,
                new float[] {0.78f, 0.92f, 0.98f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false);
    }

    private static void buildHeadAndCrown(List<Quad> armor, List<Quad> emissive) {
        // HEAD pivot is at world Y = 3.50m; crown spires peak around local Y = +0.41m (total ~3.91m).

        // 12-sided multi-ring gothic sallet / close-helm dome
        RingProfile[] helmDome = {
            new RingProfile(0.0f, -0.06f, -0.01f, 0.165f, 0.185f, 0.74f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.215f, 0.235f, 0.02f, 6, 0.86f),
            new RingProfile(0.0f, 0.11f, -0.01f, 0.225f, 0.248f, 0.02f, 6, 0.96f),
            new RingProfile(0.0f, 0.18f, -0.015f, 0.185f, 0.205f, 1.00f),
            new RingProfile(0.0f, 0.23f, -0.02f, 0.105f, 0.125f, 0.96f),
            new RingProfile(0.0f, 0.255f, -0.02f, 0.025f, 0.030f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, helmDome, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Central sagittal helm comb / crest ridge sweeping front-to-back over the dome
        addCurvedRib(
                armor,
                0.0f, 0.17f, 0.21f,
                0.0f, 0.30f, -0.02f,
                0.0f, 0.06f, -0.27f,
                0.026f, 0.044f, 5, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // Cheek guards (頬当て) & sculpted chin bevor (顎ガード)
        for (int side = -1; side <= 1; side += 2) {
            float startDeg = side > 0 ? 30.0f : -105.0f;
            float endDeg = side > 0 ? 105.0f : -30.0f;
            addCurvedArmorShell(
                    armor,
                    0.0f,
                    0.01f,
                    startDeg,
                    endDeg,
                    3,
                    new float[] {-0.08f, 0.01f, 0.09f},
                    new float[] {0.19f, 0.225f, 0.22f},
                    new float[] {0.01f, 0.01f, 0.0f},
                    0.020f,
                    new float[] {0.78f, 0.92f, 0.96f},
                    AshvaldTextures.UV_BLACK_IRON,
                    IRON_DARK,
                    false);
        }
        addCurvedArmorShell(
                armor,
                0.0f,
                0.04f,
                -42.0f,
                42.0f,
                4,
                new float[] {-0.10f, -0.04f, 0.02f},
                new float[] {0.15f, 0.21f, 0.20f},
                new float[] {0.02f, 0.045f, 0.03f},
                0.022f,
                new float[] {0.76f, 0.94f, 0.88f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_MID,
                false);

        // Sculpted "Iron Funeral Mask" (葬送の鉄仮面) with recessed eye sockets & brow ridge
        addCurvedArmorShell(
                armor,
                0.0f,
                0.05f,
                -36.0f,
                36.0f,
                4,
                new float[] {-0.05f, 0.05f, 0.14f, 0.20f},
                new float[] {0.165f, 0.205f, 0.215f, 0.195f},
                new float[] {0.02f, 0.045f, 0.040f, 0.020f},
                0.024f,
                new float[] {0.84f, 1.00f, 0.96f, 0.88f},
                AshvaldTextures.UV_MASK_FACE,
                IRON_LIGHT,
                false);
        // Sculpted nasal bridge keel
        addCurvedRib(
                armor,
                0.0f, -0.04f, 0.24f,
                0.0f, 0.08f, 0.295f,
                0.0f, 0.18f, 0.265f,
                0.022f, 0.024f, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // Glowing Funeral Mask slits: central vertical slit + twin recessed eye slits
        UvRect maskUv = AshvaldTextures.UV_MASK_FACE;
        // Central vertical incandescent slit (3 segments following mask curve)
        float[] slitY = {-0.02f, 0.04f, 0.10f, 0.16f};
        float[] slitZ = {0.252f, 0.275f, 0.278f, 0.260f};
        for (int s = 0; s < 3; s++) {
            float v0 = maskUv.lerpV(0.20f + s * 0.20f);
            float v1 = maskUv.lerpV(0.40f + s * 0.20f);
            addOrientedQuad(
                    emissive,
                    -0.018f, slitY[s], slitZ[s], maskUv.lerpU(0.44f), v0,
                    0.018f, slitY[s], slitZ[s], maskUv.lerpU(0.56f), v0,
                    0.016f, slitY[s + 1], slitZ[s + 1], maskUv.lerpU(0.56f), v1,
                    -0.016f, slitY[s + 1], slitZ[s + 1], maskUv.lerpU(0.44f), v1,
                    0.0f, 0.0f, 1.0f, WHITE, true, -1.0f);
        }
        // Twin glowing eye slits (left +X, right -X) angled fiercely outward
        for (int side = -1; side <= 1; side += 2) {
            float ix = side * 0.032f;
            float ox = side * 0.105f;
            float iz = 0.270f;
            float oz = 0.242f;
            float iy = 0.085f;
            float oy = 0.108f;
            float h = 0.016f;
            addOrientedQuad(
                    emissive,
                    ix, iy - h, iz, maskUv.lerpU(0.30f), maskUv.lerpV(0.35f),
                    ox, oy - h, oz, maskUv.lerpU(0.70f), maskUv.lerpV(0.35f),
                    ox, oy + h, oz, maskUv.lerpU(0.70f), maskUv.lerpV(0.55f),
                    ix, iy + h, iz, maskUv.lerpU(0.30f), maskUv.lerpV(0.55f),
                    side * 0.35f, 0.0f, 0.94f, WHITE, true, -1.0f);
            // Outer ember halo strip on mask brow
            addOrientedQuad(
                    emissive,
                    ix, iy + h, iz + 0.002f, maskUv.lerpU(0.35f), maskUv.lerpV(0.45f),
                    ox, oy + h, oz + 0.002f, maskUv.lerpU(0.65f), maskUv.lerpV(0.45f),
                    ox * 0.95f, oy + h * 2.2f, oz - 0.004f, maskUv.lerpU(0.65f), maskUv.lerpV(0.60f),
                    ix, iy + h * 2.0f, iz - 0.002f, maskUv.lerpU(0.35f), maskUv.lerpV(0.60f),
                    side * 0.35f, 0.15f, 0.92f, WHITE, true, -1.0f);
        }

        // Cathedral Spire Crown: brass circlet + 9 six-sided tapered spires + 9 curved gothic arches
        float crownBaseY = 0.19f;
        RingProfile[] circlet = {
            new RingProfile(0.0f, crownBaseY - 0.025f, -0.01f, 0.218f, 0.238f, 0.85f),
            new RingProfile(0.0f, crownBaseY, -0.01f, 0.228f, 0.248f, 1.02f),
            new RingProfile(0.0f, crownBaseY + 0.03f, -0.01f, 0.220f, 0.240f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, circlet, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT, false, -1.0f);

        int spireCount = 9;
        float[] spireAnglesDeg = {0f, 38f, -38f, 76f, -76f, 118f, -118f, 158f, -158f};
        float[] spireHeights = {0.225f, 0.185f, 0.185f, 0.165f, 0.165f, 0.150f, 0.150f, 0.140f, 0.140f};
        float[] spireBaseX = new float[spireCount];
        float[] spireBaseZ = new float[spireCount];
        for (int i = 0; i < spireCount; i++) {
            float rad = (float) Math.toRadians(spireAnglesDeg[i]);
            float sin = (float) Math.sin(rad);
            float cos = (float) Math.cos(rad);
            float bx = sin * 0.205f;
            float bz = -0.01f + cos * 0.225f;
            float tx = sin * 0.255f;
            float tz = -0.01f + cos * 0.275f;
            spireBaseX[i] = bx;
            spireBaseZ[i] = bz;
            boolean mainSpire = (i == 0 || i == 1 || i == 2);
            addFacetedSpire(
                    armor,
                    bx, crownBaseY + 0.015f, bz,
                    mainSpire ? 0.032f : 0.026f,
                    mainSpire ? 0.032f : 0.026f,
                    tx, crownBaseY + spireHeights[i], tz,
                    6, 2, 0.62f,
                    i == 0 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                    i == 0 ? BRASS_BRIGHT : IRON_LIGHT);
        }

        // 9 curved gothic lancet arches connecting adjacent spires around the circlet
        int[] ringOrder = {0, 1, 3, 5, 7, 8, 6, 4, 2};
        for (int i = 0; i < spireCount; i++) {
            int a = ringOrder[i];
            int b = ringOrder[(i + 1) % spireCount];
            float mx = (spireBaseX[a] + spireBaseX[b]) * 0.54f;
            float mz = (spireBaseZ[a] + spireBaseZ[b]) * 0.54f;
            addCurvedRib(
                    armor,
                    spireBaseX[a], crownBaseY + 0.035f, spireBaseZ[a],
                    mx, crownBaseY + 0.115f, mz,
                    spireBaseX[b], crownBaseY + 0.035f, spireBaseZ[b],
                    0.014f, 0.016f, 2, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }
    }

    // =========================================================================
    // 2. ASYMMETRIC MULTI-TIER SPIKED PAULDRONS (L_SHOULDER & R_SHOULDER)
    // =========================================================================

    private static void buildLeftPauldron(List<Quad> armor, List<Quad> emissive) {
        // Colossal 4-tier lobster-tail gothic mantle on left shoulder (+X)
        for (int tier = 0; tier < 4; tier++) {
            float yTop = 0.24f - tier * 0.12f;
            float yMid = yTop - 0.07f;
            float yBot = yTop - 0.15f;
            float rBase = 0.28f + tier * 0.055f;
            float ao = 1.00f - tier * 0.07f;
            addCurvedArmorShell(
                    armor,
                    0.08f + tier * 0.02f,
                    0.0f,
                    12.0f,
                    168.0f,
                    6,
                    new float[] {yTop, yMid, yBot},
                    new float[] {rBase * 0.90f, rBase, rBase * 1.08f},
                    new float[] {0.0f, 0.0f, 0.0f},
                    0.032f,
                    new float[] {ao, ao * 0.94f, ao * 0.80f},
                    AshvaldTextures.UV_PAULDRON_IRON,
                    IRON_MID,
                    false);
            // Brass trim edging along each lamellar tier
            addCurvedRib(
                    armor,
                    0.08f + tier * 0.02f + rBase * 0.22f, yBot + 0.015f, rBase * 0.98f,
                    0.08f + tier * 0.02f + rBase * 1.12f, yBot + 0.015f, 0.0f,
                    0.08f + tier * 0.02f + rBase * 0.22f, yBot + 0.015f, -rBase * 0.98f,
                    0.018f, 0.020f, 4, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
            // Molten crack emissive overlay on upper 3 tiers
            if (tier < 3) {
                addCurvedArmorShell(
                        emissive,
                        0.08f + tier * 0.02f,
                        0.0f,
                        24.0f,
                        156.0f,
                        4,
                        new float[] {yTop - 0.01f, yBot + 0.02f},
                        new float[] {rBase * 0.91f + 0.006f, rBase * 1.08f + 0.006f},
                        new float[] {0.0f, 0.0f},
                        0.0f,
                        new float[] {1.0f, 1.0f},
                        AshvaldTextures.UV_PAULDRON_IRON,
                        WHITE,
                        true);
            }
        }

        // Upper beveled mantle dome cap
        RingProfile[] cap = {
            new RingProfile(0.14f, 0.18f, 0.0f, 0.25f, 0.24f, 0.92f),
            new RingProfile(0.16f, 0.27f, 0.0f, 0.16f, 0.16f, 1.00f),
            new RingProfile(0.17f, 0.31f, 0.0f, 0.05f, 0.05f, 0.95f)
        };
        addLoftedRingStrip(
                armor, 10, cap, false, true, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // 5 colossal curved sweeping horn-blades arching upward and backward (-Z)
        float[][] hornSpecs = {
            // x0, y0, z0,    cx, cy, cz,      x1, y1, z1,      rx, ry
            {0.18f, 0.24f, 0.10f, 0.44f, 0.56f, 0.02f, 0.56f, 0.80f, -0.22f, 0.068f, 0.052f},
            {0.24f, 0.20f, -0.02f, 0.54f, 0.50f, -0.18f, 0.64f, 0.72f, -0.44f, 0.062f, 0.048f},
            {0.28f, 0.10f, 0.18f, 0.56f, 0.34f, 0.22f, 0.68f, 0.50f, 0.04f, 0.056f, 0.044f},
            {0.30f, 0.08f, -0.16f, 0.58f, 0.30f, -0.34f, 0.66f, 0.46f, -0.56f, 0.056f, 0.044f},
            {0.34f, -0.06f, -0.04f, 0.62f, 0.10f, -0.16f, 0.72f, 0.26f, -0.38f, 0.050f, 0.040f}
        };
        for (int i = 0; i < hornSpecs.length; i++) {
            float[] h = hornSpecs[i];
            addCurvedHorn(
                    armor,
                    h[0], h[1], h[2],
                    h[3], h[4], h[5],
                    h[6], h[7], h[8],
                    h[9], h[10],
                    6, 4,
                    i == 0 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                    i == 0 ? BRASS_BRIGHT : IRON_LIGHT);
        }

        // Hanging forged iron chains draped below the left mantle
        addChainLinks(
                armor,
                0.24f, -0.22f, 0.28f,
                0.42f, -0.44f, 0.10f,
                0.30f, -0.24f, -0.26f,
                5, 0.042f, 0.012f,
                AshvaldTextures.UV_BLACK_IRON, IRON_DARK);
        addChainLinks(
                armor,
                0.34f, -0.26f, 0.18f,
                0.46f, -0.52f, -0.04f,
                0.36f, -0.28f, -0.20f,
                4, 0.036f, 0.011f,
                AshvaldTextures.UV_GOLD_TRIM, BRASS_DARK);
    }

    private static void buildRightPauldron(List<Quad> armor, List<Quad> emissive) {
        // 3-tier asymmetric swept winged pauldron (-X) engineered for greatsword swing clearance
        for (int tier = 0; tier < 3; tier++) {
            float yTop = 0.18f - tier * 0.11f;
            float yMid = yTop - 0.06f;
            float yBot = yTop - 0.13f;
            float rBase = 0.25f + tier * 0.048f;
            float ao = 0.98f - tier * 0.07f;
            addCurvedArmorShell(
                    armor,
                    -0.07f - tier * 0.018f,
                    -0.01f,
                    -162.0f,
                    -22.0f,
                    5,
                    new float[] {yTop, yMid, yBot},
                    new float[] {rBase * 0.88f, rBase, rBase * 1.06f},
                    new float[] {0.0f, -0.01f, -0.025f},
                    0.028f,
                    new float[] {ao, ao * 0.94f, ao * 0.82f},
                    AshvaldTextures.UV_PAULDRON_IRON,
                    IRON_MID,
                    false);
            if (tier < 2) {
                addCurvedArmorShell(
                        emissive,
                        -0.07f - tier * 0.018f,
                        -0.01f,
                        -150.0f,
                        -34.0f,
                        4,
                        new float[] {yTop - 0.01f, yBot + 0.02f},
                        new float[] {rBase * 0.89f + 0.006f, rBase * 1.06f + 0.006f},
                        new float[] {0.0f, -0.025f},
                        0.0f,
                        new float[] {1.0f, 1.0f},
                        AshvaldTextures.UV_PAULDRON_IRON,
                        WHITE,
                        true);
            }
        }

        // Streamlined dorsal ridge fin & 2 swept wing-horn blades (angled backward for sword clearance)
        addCurvedRib(
                armor,
                -0.14f, 0.20f, 0.14f,
                -0.34f, 0.26f, -0.04f,
                -0.42f, 0.12f, -0.34f,
                0.026f, 0.034f, 4, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
        addCurvedHorn(
                armor,
                -0.18f, 0.14f, 0.02f,
                -0.42f, 0.34f, -0.14f,
                -0.56f, 0.48f, -0.36f,
                0.056f, 0.042f, 6, 4, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        addCurvedHorn(
                armor,
                -0.24f, 0.00f, -0.10f,
                -0.46f, 0.12f, -0.26f,
                -0.58f, 0.24f, -0.46f,
                0.048f, 0.038f, 6, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
    }

    // =========================================================================
    // 3. ARMS, GAUNTLETS, LEGS & GOTHIC SABATONS
    // =========================================================================

    private static void buildUpperArm(List<Quad> armor, float sideSign) {
        // 10-sided fluted rerebrace armor tube
        RingProfile[] arm = {
            new RingProfile(0.0f, -0.74f, 0.0f, 0.155f, 0.155f, 0.04f, 5, 0.76f),
            new RingProfile(0.0f, -0.52f, 0.0f, 0.175f, 0.175f, 0.06f, 5, 0.88f),
            new RingProfile(0.0f, -0.26f, 0.0f, 0.205f, 0.205f, 0.06f, 5, 0.96f),
            new RingProfile(0.0f, 0.0f, 0.0f, 0.220f, 0.220f, 0.04f, 5, 0.92f)
        };
        addLoftedRingStrip(
                armor, 10, arm, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // Outer curved gothic arm-guard fin
        float startDeg = sideSign > 0 ? 40.0f : -140.0f;
        float endDeg = sideSign > 0 ? 140.0f : -40.0f;
        addCurvedArmorShell(
                armor,
                0.0f,
                0.0f,
                startDeg,
                endDeg,
                3,
                new float[] {-0.54f, -0.36f, -0.18f},
                new float[] {0.19f, 0.23f, 0.22f},
                new float[] {0.0f, 0.0f, 0.0f},
                0.022f,
                new float[] {0.84f, 1.00f, 0.90f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false);
    }

    private static void buildForearm(List<Quad> armor, float sideSign) {
        // 10-sided flared gothic fluted vambrace
        RingProfile[] vambrace = {
            new RingProfile(0.0f, -0.68f, 0.0f, 0.135f, 0.135f, 0.05f, 5, 0.78f),
            new RingProfile(0.0f, -0.46f, 0.0f, 0.155f, 0.155f, 0.06f, 5, 0.90f),
            new RingProfile(0.0f, -0.20f, 0.0f, 0.185f, 0.185f, 0.06f, 5, 0.98f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.198f, 0.195f, 0.04f, 5, 0.92f)
        };
        addLoftedRingStrip(
                armor, 10, vambrace, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Winged gothic elbow couter (肘当て) + rear curved blade fin
        float startDeg = sideSign > 0 ? 75.0f : -205.0f;
        float endDeg = sideSign > 0 ? 205.0f : -75.0f;
        addCurvedArmorShell(
                armor,
                sideSign * 0.02f,
                -0.02f,
                startDeg,
                endDeg,
                4,
                new float[] {-0.18f, -0.06f, 0.06f},
                new float[] {0.20f, 0.245f, 0.21f},
                new float[] {0.0f, -0.02f, 0.0f},
                0.024f,
                new float[] {0.84f, 1.02f, 0.92f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false);
        addCurvedHorn(
                armor,
                sideSign * 0.08f, -0.06f, -0.17f,
                sideSign * 0.16f, 0.04f, -0.30f,
                sideSign * 0.18f, 0.14f, -0.40f,
                0.042f, 0.055f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
    }

    private static void buildGauntletHand(List<Quad> armor, float sideSign) {
        // Armored gauntlet cuff & metacarpal backplate
        RingProfile[] palm = {
            new RingProfile(0.0f, -0.16f, 0.02f, 0.115f, 0.095f, 0.84f),
            new RingProfile(0.0f, -0.06f, 0.015f, 0.135f, 0.125f, 0.96f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.145f, 0.140f, 0.90f)
        };
        addLoftedRingStrip(
                armor, 10, palm, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Raised brass knuckle guard crest
        addCurvedArmorShell(
                armor,
                0.0f,
                0.02f,
                -58.0f,
                58.0f,
                3,
                new float[] {-0.17f, -0.11f, -0.05f},
                new float[] {0.115f, 0.145f, 0.130f},
                new float[] {0.01f, 0.025f, 0.01f},
                0.018f,
                new float[] {0.88f, 1.04f, 0.94f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_BRIGHT,
                false);

        // Articulated clawed finger blocks (4 curled fingers + opposable thumb)
        float[] fingerX = {-0.075f, -0.025f, 0.025f, 0.075f};
        for (int f = 0; f < 4; f++) {
            float fx = fingerX[f];
            float fLen = (f == 1 || f == 2) ? 0.13f : 0.11f;
            addCurvedHorn(
                    armor,
                    fx, -0.14f, 0.07f,
                    fx, -0.14f - fLen * 0.65f, 0.095f,
                    fx, -0.14f - fLen, 0.035f,
                    0.022f, 0.022f, 6, 2,
                    AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        }
        // Articulated thumb on inner side (-sideSign)
        float thumbX = -sideSign * 0.105f;
        addCurvedHorn(
                armor,
                thumbX, -0.09f, 0.05f,
                thumbX * 1.15f, -0.15f, 0.11f,
                thumbX * 0.85f, -0.21f, 0.08f,
                0.025f, 0.025f, 6, 2,
                AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
    }

    private static void buildThigh(List<Quad> armor, float sideSign) {
        // 10-sided fluted gothic cuisse (太腿装甲)
        RingProfile[] cuisse = {
            new RingProfile(0.0f, -0.92f, 0.0f, 0.185f, 0.195f, 0.05f, 5, 0.76f),
            new RingProfile(0.0f, -0.64f, 0.01f, 0.215f, 0.225f, 0.06f, 5, 0.88f),
            new RingProfile(0.0f, -0.32f, 0.01f, 0.245f, 0.255f, 0.06f, 5, 0.96f),
            new RingProfile(0.0f, 0.0f, 0.0f, 0.265f, 0.270f, 0.04f, 5, 0.90f)
        };
        addLoftedRingStrip(
                armor, 10, cuisse, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // Outer flanged thigh ridge plate
        float startDeg = sideSign > 0 ? 25.0f : -135.0f;
        float endDeg = sideSign > 0 ? 135.0f : -25.0f;
        addCurvedArmorShell(
                armor,
                0.0f,
                0.01f,
                startDeg,
                endDeg,
                3,
                new float[] {-0.76f, -0.48f, -0.20f},
                new float[] {0.225f, 0.265f, 0.270f},
                new float[] {0.0f, 0.01f, 0.0f},
                0.024f,
                new float[] {0.82f, 0.98f, 0.90f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_MID,
                false);
    }

    private static void buildShinAndKnee(List<Quad> armor, float sideSign) {
        // 10-sided sculpted fluted greave (脛当て)
        RingProfile[] greave = {
            new RingProfile(0.0f, -0.88f, 0.0f, 0.150f, 0.165f, 0.05f, 5, 0.74f),
            new RingProfile(0.0f, -0.60f, 0.01f, 0.185f, 0.200f, 0.06f, 5, 0.88f),
            new RingProfile(0.0f, -0.28f, 0.015f, 0.215f, 0.225f, 0.06f, 5, 0.98f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.220f, 0.230f, 0.04f, 5, 0.92f)
        };
        addLoftedRingStrip(
                armor, 10, greave, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Multi-layered winged knee poleyn (膝当て: main curved cup + outer wing flange + central spike)
        addCurvedArmorShell(
                armor,
                0.0f,
                0.03f,
                -58.0f,
                58.0f,
                4,
                new float[] {-0.18f, -0.05f, 0.08f},
                new float[] {0.22f, 0.275f, 0.23f},
                new float[] {0.01f, 0.04f, 0.01f},
                0.026f,
                new float[] {0.84f, 1.04f, 0.92f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false);
        float wingStart = sideSign > 0 ? 52.0f : -125.0f;
        float wingEnd = sideSign > 0 ? 125.0f : -52.0f;
        addCurvedArmorShell(
                armor,
                sideSign * 0.02f,
                0.02f,
                wingStart,
                wingEnd,
                3,
                new float[] {-0.14f, -0.04f, 0.06f},
                new float[] {0.24f, 0.295f, 0.25f},
                new float[] {0.0f, 0.0f, 0.0f},
                0.020f,
                new float[] {0.82f, 0.98f, 0.88f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_LIGHT,
                false);
        // Central 6-sided knee spike
        addFacetedSpire(
                armor,
                0.0f, -0.04f, 0.26f, 0.062f, 0.062f,
                0.0f, 0.04f, 0.44f,
                6, 2, 0.65f, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
    }

    private static void buildSabatonFoot(List<Quad> armor, float sideSign) {
        // Armored ankle & sole base
        RingProfile[] ankle = {
            new RingProfile(0.0f, -0.15f, 0.04f, 0.165f, 0.225f, 0.72f),
            new RingProfile(0.0f, -0.06f, 0.03f, 0.160f, 0.205f, 0.88f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.150f, 0.165f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 10, ankle, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // 3 overlapping articulated gothic sabaton instep lames (足甲)
        for (int lame = 0; lame < 3; lame++) {
            float zOff = 0.06f + lame * 0.085f;
            float yTop = -0.02f - lame * 0.032f;
            float r = 0.16f - lame * 0.016f;
            addCurvedArmorShell(
                    armor,
                    0.0f,
                    zOff,
                    -65.0f,
                    65.0f,
                    3,
                    new float[] {yTop - 0.06f, yTop},
                    new float[] {r + 0.015f, r},
                    new float[] {0.03f, 0.0f},
                    0.018f,
                    new float[] {0.84f, 0.98f},
                    lame == 2 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                    lame == 2 ? BRASS_MID : IRON_MID,
                    false);
        }

        // Sharp 6-sided pointed gothic toe-cap (尖頭)
        addFacetedSpire(
                armor,
                0.0f, -0.095f, 0.26f, 0.095f, 0.058f,
                0.0f, -0.125f, 0.50f,
                6, 2, 0.70f, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);

        // Rear heel spur (踵拍車)
        addFacetedSpire(
                armor,
                0.0f, -0.09f, -0.17f, 0.038f, 0.038f,
                0.0f, -0.07f, -0.34f,
                6, 1, 0.80f, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
    }

    // =========================================================================
    // 4. 6.40m HOLLOW-GROUND ULTRA-GREATSWORD (GREATSWORD)
    // =========================================================================

    private static void buildGreatsword(List<Quad> armor, List<Quad> emissive) {
        float pommelZ = AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z; // -0.90
        float guardZ = AshvaldSkeletonMath.SWORD_GUARD_LOCAL_Z;   // +0.30
        float tipZ = AshvaldSkeletonMath.SWORD_TIP_LOCAL_Z;       // +5.50

        // 1. Octagonal caged ornamental pommel (-0.90 .. -0.62) with glowing inner ember core
        addLoftedTubeZ(
                armor,
                8,
                new float[] {pommelZ, pommelZ + 0.07f, pommelZ + 0.16f, pommelZ + 0.24f, pommelZ + 0.28f},
                new float[] {0.025f, 0.095f, 0.125f, 0.092f, 0.068f},
                new float[] {0.025f, 0.095f, 0.125f, 0.092f, 0.068f},
                new float[] {0.0f, 0.0f, 0.0f, 0.0f, 0.0f},
                new float[] {0.82f, 0.96f, 1.02f, 0.90f, 0.84f},
                true,
                false,
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false,
                -1.0f);
        // Pommel inner glowing ember core
        addLoftedTubeZ(
                emissive,
                8,
                new float[] {pommelZ + 0.08f, pommelZ + 0.15f, pommelZ + 0.22f},
                new float[] {0.082f, 0.105f, 0.082f},
                new float[] {0.082f, 0.105f, 0.082f},
                new float[] {0.0f, 0.0f, 0.0f},
                new float[] {1.0f, 1.0f, 1.0f},
                false,
                false,
                AshvaldTextures.UV_CHEST_CORE,
                WHITE,
                true,
                -1.0f);
        // 4 gothic cage ribs spanning the pommel
        for (int i = 0; i < 4; i++) {
            float ang = i * (TWO_PI / 4.0f);
            float cx = (float) Math.cos(ang);
            float cy = (float) Math.sin(ang);
            addCurvedRib(
                    armor,
                    cx * 0.045f, cy * 0.045f, pommelZ + 0.03f,
                    cx * 0.148f, cy * 0.148f, pommelZ + 0.15f,
                    cx * 0.068f, cy * 0.068f, pommelZ + 0.27f,
                    0.016f, 0.018f, 3, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        }
        // Rear pommel finial spike
        addFacetedSpire(
                armor,
                0.0f, 0.0f, pommelZ + 0.02f, 0.042f, 0.042f,
                0.0f, 0.0f, pommelZ - 0.04f,
                6, 1, 0.8f, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);

        // 2. 10-sided spirally ribbed leather & wire two-handed grip (-0.62 .. +0.20)
        int gripRings = 7;
        float[] gripZ = new float[gripRings];
        float[] gripRx = new float[gripRings];
        float[] gripRy = new float[gripRings];
        float[] gripTwist = new float[gripRings];
        float[] gripAo = new float[gripRings];
        float gripStart = pommelZ + 0.28f;
        float gripEnd = guardZ - 0.10f;
        for (int i = 0; i < gripRings; i++) {
            float t = i / (float) (gripRings - 1);
            gripZ[i] = gripStart + (gripEnd - gripStart) * t;
            float swell = 1.0f + 0.12f * (float) Math.sin(t * Math.PI);
            gripRx[i] = (0.052f + 0.012f * t) * swell;
            gripRy[i] = (0.062f + 0.014f * t) * swell;
            gripTwist[i] = t * 1.65f; // spiral wire wrap twist
            gripAo[i] = 0.84f + 0.14f * (float) Math.sin(t * Math.PI);
        }
        addLoftedTubeZ(
                armor,
                10,
                gripZ, gripRx, gripRy, gripTwist, gripAo,
                false, false,
                AshvaldTextures.UV_SWORD_HILT, IRON_MID, false, -1.0f);

        // 3. Sweeping twin-wing gothic crossguard (+0.20 .. +0.46) + ricasso armor collar
        addLoftedTubeZ(
                armor,
                8,
                new float[] {guardZ - 0.10f, guardZ - 0.02f, guardZ + 0.08f, guardZ + 0.16f},
                new float[] {0.14f, 0.26f, 0.24f, 0.18f},
                new float[] {0.09f, 0.135f, 0.125f, 0.095f},
                new float[] {0.0f, 0.0f, 0.0f, 0.0f},
                new float[] {0.86f, 1.02f, 0.98f, 0.88f},
                true, true,
                AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // Twin sweeping arched gothic quillon wings (reaching +/- 0.88m) + underside counter-barbs
        for (int side = -1; side <= 1; side += 2) {
            addCurvedHorn(
                    armor,
                    side * 0.18f, 0.0f, guardZ + 0.02f,
                    side * 0.56f, 0.04f, guardZ + 0.06f,
                    side * 0.88f, 0.08f, guardZ + 0.42f,
                    0.072f, 0.082f, 6, 4,
                    AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
            // Underside gothic quillions / parry hooks
            addCurvedHorn(
                    armor,
                    side * 0.24f, 0.0f, guardZ - 0.02f,
                    side * 0.38f, 0.0f, guardZ - 0.18f,
                    side * 0.30f, 0.0f, guardZ - 0.34f,
                    0.036f, 0.042f, 6, 2,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
            // Ricasso rain-guard fangs hugging the lower blade
            addCurvedHorn(
                    armor,
                    side * 0.21f, 0.0f, guardZ + 0.14f,
                    side * 0.34f, 0.0f, guardZ + 0.44f,
                    side * 0.28f, 0.0f, guardZ + 0.78f,
                    0.042f, 0.046f, 6, 3,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }

        // 4. 16-segment Hollow-Ground (8-facet concave fuller cross-section) Ultra-Greatsword Blade
        //    (+0.46 .. +5.50) with battle-worn notches, gothic ricasso cladding, & progressive emissive veins
        float bladeStart = guardZ + 0.16f;
        float bladeLen = tipZ - bladeStart;
        int segs = 16;

        // Precompute longitudinal half-width, ridge thickness, and battle-worn edge notch factors
        float[] hw = new float[segs + 1];
        float[] ht = new float[segs + 1];
        float[] leftNotch = new float[segs + 1];
        float[] rightNotch = new float[segs + 1];
        for (int i = 0; i <= segs; i++) {
            float t = i / (float) segs;
            float taper;
            if (t < 0.72f) {
                taper = 1.0f - 0.28f * (t / 0.72f);
            } else {
                float u = (t - 0.72f) / 0.28f;
                taper = 0.72f * (1.0f - u * u);
            }
            hw[i] = Math.max(0.004f, 0.265f * taper);
            ht[i] = Math.max(0.002f, 0.074f * (0.25f + 0.75f * taper));
            leftNotch[i] = 1.0f;
            rightNotch[i] = 1.0f;
        }
        // Battle-worn serrated edge notches / nicks along the blade
        leftNotch[3] = 0.86f;
        leftNotch[8] = 0.84f;
        leftNotch[11] = 0.88f;
        rightNotch[5] = 0.85f;
        rightNotch[10] = 0.83f;
        rightNotch[13] = 0.87f;

        // Gothic armor cladding collar over the ricasso / lower blade (segments 0..2)
        addLoftedTubeZ(
                armor,
                8,
                new float[] {bladeStart, bladeStart + 0.36f, bladeStart + 0.72f, bladeStart + 0.96f},
                new float[] {0.26f, 0.23f, 0.18f, 0.11f},
                new float[] {0.095f, 0.088f, 0.075f, 0.058f},
                new float[] {0.0f, 0.0f, 0.0f, 0.0f},
                new float[] {0.92f, 0.98f, 0.94f, 0.84f},
                false, true,
                AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        UvRect bladeUv = AshvaldTextures.UV_SWORD_BLADE;
        // 8-point hollow-ground cross section (CCW looking from +Z toward -Z):
        // 0: Left Edge (+wL, 0)
        // 1: Top-Left Ridge (+w*0.42, +h)
        // 2: Top Central Hollow Fuller (0, +h*0.46)
        // 3: Top-Right Ridge (-w*0.42, +h)
        // 4: Right Edge (-wR, 0)
        // 5: Bottom-Right Ridge (-w*0.42, -h)
        // 6: Bottom Central Hollow Fuller (0, -h*0.46)
        // 7: Bottom-Left Ridge (+w*0.42, -h)
        float[] uProfile = {0.02f, 0.28f, 0.50f, 0.72f, 0.98f, 0.72f, 0.50f, 0.28f};
        float[] facetAo = {0.96f, 0.78f, 0.78f, 0.96f, 0.90f, 0.72f, 0.72f, 0.90f};

        for (int i = 0; i < segs; i++) {
            float t0 = i / (float) segs;
            float t1 = (i + 1) / (float) segs;
            float z0 = bladeStart + bladeLen * t0;
            float z1 = bladeStart + bladeLen * t1;
            float midT = (t0 + t1) * 0.5f;
            float v0 = bladeUv.lerpV(t0);
            float v1 = bladeUv.lerpV(t1);

            float[] xA = bladeRingX(hw[i], leftNotch[i], rightNotch[i]);
            float[] yA = bladeRingY(ht[i]);
            float[] xB = bladeRingX(hw[i + 1], leftNotch[i + 1], rightNotch[i + 1]);
            float[] yB = bladeRingY(ht[i + 1]);

            for (int f = 0; f < 8; f++) {
                int fn = (f + 1) & 7;
                float u0 = bladeUv.lerpU(uProfile[f]);
                float u1 = bladeUv.lerpU(uProfile[fn]);

                // Outward normal hint for each of the 8 hollow-ground facets
                float mx = (xA[f] + xA[fn] + xB[f] + xB[fn]) * 0.25f;
                float my = (yA[f] + yA[fn] + yB[f] + yB[fn]) * 0.25f;
                // Hollow fuller faces (f = 1, 2, 5, 6) point strongly in +Y or -Y
                float outX = (f == 1 || f == 2 || f == 5 || f == 6) ? mx * 0.35f : mx;
                float outY = (f < 4) ? Math.abs(my) + 0.08f : -(Math.abs(my) + 0.08f);
                int quadColor = shadeArgb(IRON_LIGHT, facetAo[f]);

                addOrientedQuad(
                        armor,
                        xA[f], yA[f], z0, u0, v0,
                        xB[f], yB[f], z1, u0, v1,
                        xB[fn], yB[fn], z1, u1, v1,
                        xA[fn], yA[fn], z0, u1, v0,
                        outX, outY, 0.0f,
                        quadColor, false, midT);

                // Progressive glowing blood-groove fuller & crack veins (4 fuller facets + 2 bevel veins = 6/seg -> 96 quads!)
                if (f == 1 || f == 2 || f == 5 || f == 6 || (i % 2 == 0 && (f == 0 || f == 4))) {
                    float len = (float) Math.sqrt(outX * outX + outY * outY);
                    float ox = (len > 1e-5f ? outX / len : 0.0f) * 0.0045f;
                    float oy = (len > 1e-5f ? outY / len : (f < 4 ? 1.0f : -1.0f)) * 0.0045f;
                    addOrientedQuad(
                            emissive,
                            xA[f] + ox, yA[f] + oy, z0, u0, v0,
                            xB[f] + ox, yB[f] + oy, z1, u0, v1,
                            xB[fn] + ox, yB[fn] + oy, z1, u1, v1,
                            xA[fn] + ox, yA[fn] + oy, z0, u1, v0,
                            outX, outY, 0.0f,
                            WHITE, true, midT);
                }
            }
        }
    }

    private static float[] bladeRingX(float w, float leftNotch, float rightNotch) {
        float ridgeX = w * 0.42f;
        return new float[] {
            w * leftNotch, ridgeX, 0.0f, -ridgeX, -w * rightNotch, -ridgeX, 0.0f, ridgeX
        };
    }

    private static float[] bladeRingY(float h) {
        float fullerY = h * 0.46f;
        return new float[] {
            0.0f, h, fullerY, h, 0.0f, -h, -fullerY, -h
        };
    }

    // =========================================================================
    // 5. 4-SEGMENT UNDULATING TATTERED CAPE (CAPE_0 .. CAPE_3)
    // =========================================================================

    private static void buildCapeSegment(
            List<Quad> armor,
            List<Quad> emissive,
            int segIndex,
            float topHalfW,
            float botHalfW,
            float length,
            boolean tatteredHem) {
        UvRect uv = AshvaldTextures.UV_CAPE_CLOTH;
        int cols = 6;
        int rows = 2;
        float segVStart = segIndex * 0.25f;
        float segVEnd = (segIndex + 1) * 0.25f;

        // 6-column undulating double-sided cloth surface
        for (int r = 0; r < rows; r++) {
            float ry0 = r / (float) rows;
            float ry1 = (r + 1) / (float) rows;
            float y0 = -length * ry0;
            float y1 = -length * ry1;
            float hw0 = topHalfW + (botHalfW - topHalfW) * ry0;
            float hw1 = topHalfW + (botHalfW - topHalfW) * ry1;
            float v0 = uv.lerpV(segVStart + (segVEnd - segVStart) * ry0);
            float v1 = uv.lerpV(segVStart + (segVEnd - segVStart) * ry1);

            for (int c = 0; c < cols; c++) {
                float f0 = c / (float) cols;
                float f1 = (c + 1) / (float) cols;
                float u0 = uv.lerpU(f0);
                float u1 = uv.lerpU(f1);

                float x00 = -hw0 + 2.0f * hw0 * f0;
                float x10 = -hw0 + 2.0f * hw0 * f1;
                float x01 = -hw1 + 2.0f * hw1 * f0;
                float x11 = -hw1 + 2.0f * hw1 * f1;

                // Concave drape + organic vertical pleat wave
                float z00 = capeWaveZ(f0, segIndex + ry0);
                float z10 = capeWaveZ(f1, segIndex + ry0);
                float z01 = capeWaveZ(f0, segIndex + ry1);
                float z11 = capeWaveZ(f1, segIndex + ry1);

                float pleatShade = 0.88f + 0.12f * (float) Math.cos((f0 + f1) * Math.PI * 3.0f);
                int outerTint = shadeArgb(CAPE_TINT, pleatShade);
                int innerTint = shadeArgb(CAPE_LINING, pleatShade * 0.92f);

                // Outer back face (-Z)
                addOrientedQuad(
                        armor,
                        x00, y0, z00, u0, v0,
                        x10, y0, z10, u1, v0,
                        x11, y1, z11, u1, v1,
                        x01, y1, z01, u0, v1,
                        0.0f, 0.0f, -1.0f, outerTint, false, -1.0f);
                // Inner lining face (+Z)
                addOrientedQuad(
                        armor,
                        x00, y0, z00 + 0.014f, u0, v0,
                        x01, y1, z01 + 0.014f, u0, v1,
                        x11, y1, z11 + 0.014f, u1, v1,
                        x10, y0, z10 + 0.014f, u1, v0,
                        0.0f, 0.0f, 1.0f, innerTint, false, -1.0f);

                // Singed glowing hem on lower row of CAPE_3
                if (tatteredHem && r == rows - 1) {
                    addOrientedQuad(
                            emissive,
                            x00, y0, z00 - 0.005f, u0, v0,
                            x10, y0, z10 - 0.005f, u1, v0,
                            x11, y1, z11 - 0.005f, u1, v1,
                            x01, y1, z01 - 0.005f, u0, v1,
                            0.0f, 0.0f, -1.0f, WHITE, true, -1.0f);
                }
            }
        }

        // 5 jagged, unequal-length tattered ribbon tails + singed glowing edges on CAPE_3
        if (tatteredHem) {
            float[] tailCentersF = {0.10f, 0.30f, 0.50f, 0.70f, 0.90f};
            float[] tailLengths = {0.24f, 0.38f, 0.46f, 0.34f, 0.22f};
            float[] tailHalfW = {0.10f, 0.115f, 0.13f, 0.115f, 0.10f};
            for (int t = 0; t < 5; t++) {
                float cf = tailCentersF[t];
                float cx = -botHalfW + 2.0f * botHalfW * cf;
                float cz = capeWaveZ(cf, 4.0f);
                float tLen = tailLengths[t];
                float hw = tailHalfW[t];
                float uL = uv.lerpU(Math.max(0.02f, cf - 0.08f));
                float uR = uv.lerpU(Math.min(0.98f, cf + 0.08f));
                float uC = uv.lerpU(cf);
                float vTop = uv.lerpV(0.82f);
                float vMid = uv.lerpV(0.92f);
                float vTip = uv.lerpV(0.99f);

                // Upper jagged half of tail
                float yTop = -length;
                float yMid = -length - tLen * 0.52f;
                float yTip = -length - tLen;
                float zMid = cz - 0.025f;
                float zTip = cz - 0.045f;
                float shiftX = (t - 2) * 0.025f;

                addDoubleSidedStripQuad(
                        armor,
                        cx - hw, yTop, cz, uL, vTop,
                        cx + hw, yTop, cz, uR, vTop,
                        cx + hw * 0.52f + shiftX * 0.5f, yMid, zMid, uR, vMid,
                        cx - hw * 0.52f + shiftX * 0.5f, yMid, zMid, uL, vMid,
                        0.012f, CAPE_TINT, false);
                // Lower tapered jagged point
                addDoubleSidedStripQuad(
                        armor,
                        cx - hw * 0.52f + shiftX * 0.5f, yMid, zMid, uL, vMid,
                        cx + hw * 0.52f + shiftX * 0.5f, yMid, zMid, uR, vMid,
                        cx + 0.014f + shiftX, yTip, zTip, uC, vTip,
                        cx - 0.014f + shiftX, yTip, zTip, uC, vTip,
                        0.012f, shadeArgb(CAPE_TINT, 0.85f), false);

                // Singed ember glow on both sides of tattered tails
                addDoubleSidedStripQuad(
                        emissive,
                        cx - hw * 0.52f + shiftX * 0.5f, yMid, zMid - 0.005f, uL, vMid,
                        cx + hw * 0.52f + shiftX * 0.5f, yMid, zMid - 0.005f, uR, vMid,
                        cx + 0.014f + shiftX, yTip, zTip - 0.005f, uC, vTip,
                        cx - 0.014f + shiftX, yTip, zTip - 0.005f, uC, vTip,
                        0.010f, WHITE, true);
            }
        }
    }

    private static float capeWaveZ(float f, float segPhase) {
        float arch = -0.065f * (float) Math.sin(f * Math.PI);
        float pleat = 0.028f * (float) Math.sin(f * Math.PI * 5.0f + segPhase * 0.65f);
        float drift = -0.028f * segPhase;
        return arch + pleat + drift;
    }

    // =========================================================================
    // 6. FACETED 3D VOLCANIC BASALT ROCK DEBRIS
    // =========================================================================

    private static List<Quad> buildRockDebrisMesh() {
        List<Quad> out = new ArrayList<>(48);
        RingProfile[] shard = {
            new RingProfile(0.0f, -0.44f, 0.0f, 0.14f, 0.12f, 0.14f, 3, 0.70f),
            new RingProfile(0.03f, -0.18f, -0.02f, 0.44f, 0.38f, 0.16f, 4, 0.86f),
            new RingProfile(-0.02f, 0.08f, 0.03f, 0.52f, 0.42f, 0.18f, 3, 1.00f),
            new RingProfile(0.02f, 0.36f, -0.01f, 0.24f, 0.20f, 0.12f, 4, 0.90f),
            new RingProfile(0.0f, 0.46f, 0.0f, 0.06f, 0.05f, 0.84f)
        };
        addLoftedRingStrip(
                out, 8, shard, true, true, AshvaldTextures.UV_ROCK_DEBRIS, WHITE, false, -1.0f);
        return Collections.unmodifiableList(out);
    }

    // =========================================================================
    // HIGH-DETAIL PARAMETRIC PRIMITIVES (STRICTLY CCW OUTWARD WINDING + AO)
    // =========================================================================

    /**
     * Multi-ring lofted vertical tube (10–16 sides) with optional gothic fluting and baked per-quad AO.
     */
    private static void addLoftedRingStrip(
            List<Quad> out,
            int sides,
            RingProfile[] rings,
            boolean capBottom,
            boolean capTop,
            UvRect uv,
            int baseArgb,
            boolean emissive,
            float bladeSpanT) {
        if (rings.length < 2 || sides < 3) {
            return;
        }
        int numRings = rings.length;
        float[][] px = new float[numRings][sides];
        float[][] py = new float[numRings][sides];
        float[][] pz = new float[numRings][sides];
        float[][] grooveAo = new float[numRings][sides];

        for (int r = 0; r < numRings; r++) {
            RingProfile rp = rings[r];
            for (int s = 0; s < sides; s++) {
                float ang = (s / (float) sides) * TWO_PI;
                float flute = rp.fluteFreq() > 0 ? (float) Math.cos(ang * rp.fluteFreq()) : 0.0f;
                float rScale = 1.0f + rp.fluteAmp() * flute;
                px[r][s] = rp.cx() + (float) Math.sin(ang) * rp.rx() * rScale;
                py[r][s] = rp.cy();
                pz[r][s] = rp.cz() + (float) Math.cos(ang) * rp.rz() * rScale;
                grooveAo[r][s] = rp.ao() * (1.0f + 0.07f * flute);
            }
        }

        for (int r = 0; r < numRings - 1; r++) {
            float v0 = uv.lerpV(1.0f - (r / (float) (numRings - 1)));
            float v1 = uv.lerpV(1.0f - ((r + 1) / (float) (numRings - 1)));
            float midCx = (rings[r].cx() + rings[r + 1].cx()) * 0.5f;
            float midCz = (rings[r].cz() + rings[r + 1].cz()) * 0.5f;

            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float u0 = uv.lerpU(s / (float) sides);
                float u1 = uv.lerpU((s + 1) / (float) sides);
                float outX = (px[r][s] + px[r][sn] + px[r + 1][s] + px[r + 1][sn]) * 0.25f - midCx;
                float outZ = (pz[r][s] + pz[r][sn] + pz[r + 1][s] + pz[r + 1][sn]) * 0.25f - midCz;
                float ao = (grooveAo[r][s] + grooveAo[r][sn] + grooveAo[r + 1][s] + grooveAo[r + 1][sn]) * 0.25f;
                int argb = emissive ? baseArgb : shadeArgb(baseArgb, ao);

                addOrientedQuad(
                        out,
                        px[r][s], py[r][s], pz[r][s], u0, v0,
                        px[r][sn], py[r][sn], pz[r][sn], u1, v0,
                        px[r + 1][sn], py[r + 1][sn], pz[r + 1][sn], u1, v1,
                        px[r + 1][s], py[r + 1][s], pz[r + 1][s], u0, v1,
                        outX, 0.0f, outZ,
                        argb, emissive, bladeSpanT);
            }
        }

        if (capBottom) {
            RingProfile b = rings[0];
            int argb = emissive ? baseArgb : shadeArgb(baseArgb, b.ao() * 0.78f);
            float uC = uv.lerpU(0.5f);
            float vC = uv.lerpV(0.5f);
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float ang0 = (s / (float) sides) * TWO_PI;
                float ang1 = ((s + 1) / (float) sides) * TWO_PI;
                float ix0 = b.cx() + (float) Math.sin(ang0) * MIN_CAP_RADIUS;
                float iz0 = b.cz() + (float) Math.cos(ang0) * MIN_CAP_RADIUS;
                float ix1 = b.cx() + (float) Math.sin(ang1) * MIN_CAP_RADIUS;
                float iz1 = b.cz() + (float) Math.cos(ang1) * MIN_CAP_RADIUS;
                addOrientedQuad(
                        out,
                        px[0][sn], b.cy(), pz[0][sn], uv.lerpU(0.8f), uv.lerpV(0.8f),
                        px[0][s], b.cy(), pz[0][s], uv.lerpU(0.2f), uv.lerpV(0.8f),
                        ix0, b.cy(), iz0, uC, vC,
                        ix1, b.cy(), iz1, uC, vC,
                        0.0f, -1.0f, 0.0f, argb, emissive, bladeSpanT);
            }
        }

        if (capTop) {
            int topIdx = numRings - 1;
            RingProfile t = rings[topIdx];
            int argb = emissive ? baseArgb : shadeArgb(baseArgb, Math.min(1.06f, t.ao() * 1.04f));
            float uC = uv.lerpU(0.5f);
            float vC = uv.lerpV(0.5f);
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float ang0 = (s / (float) sides) * TWO_PI;
                float ang1 = ((s + 1) / (float) sides) * TWO_PI;
                float ix0 = t.cx() + (float) Math.sin(ang0) * MIN_CAP_RADIUS;
                float iz0 = t.cz() + (float) Math.cos(ang0) * MIN_CAP_RADIUS;
                float ix1 = t.cx() + (float) Math.sin(ang1) * MIN_CAP_RADIUS;
                float iz1 = t.cz() + (float) Math.cos(ang1) * MIN_CAP_RADIUS;
                addOrientedQuad(
                        out,
                        px[topIdx][s], t.cy(), pz[topIdx][s], uv.lerpU(0.2f), uv.lerpV(0.2f),
                        px[topIdx][sn], t.cy(), pz[topIdx][sn], uv.lerpU(0.8f), uv.lerpV(0.2f),
                        ix1, t.cy(), iz1, uC, vC,
                        ix0, t.cy(), iz0, uC, vC,
                        0.0f, 1.0f, 0.0f, argb, emissive, bladeSpanT);
            }
        }
    }

    /**
     * Longitudinal multi-ring lofted tube along +Z with optional spiral twist (for sword pommel, grip, guard).
     */
    private static void addLoftedTubeZ(
            List<Quad> out,
            int sides,
            float[] zs,
            float[] rxs,
            float[] rys,
            float[] twistRads,
            float[] aos,
            boolean capBack,
            boolean capFront,
            UvRect uv,
            int baseArgb,
            boolean emissive,
            float bladeSpanT) {
        int numRings = zs.length;
        if (numRings < 2 || sides < 3) {
            return;
        }
        float[][] px = new float[numRings][sides];
        float[][] py = new float[numRings][sides];
        for (int r = 0; r < numRings; r++) {
            for (int s = 0; s < sides; s++) {
                float ang = (s / (float) sides) * TWO_PI + twistRads[r];
                px[r][s] = (float) Math.cos(ang) * rxs[r];
                py[r][s] = (float) Math.sin(ang) * rys[r];
            }
        }
        for (int r = 0; r < numRings - 1; r++) {
            float v0 = uv.lerpV(r / (float) (numRings - 1));
            float v1 = uv.lerpV((r + 1) / (float) (numRings - 1));
            float ao = (aos[r] + aos[r + 1]) * 0.5f;
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float u0 = uv.lerpU(s / (float) sides);
                float u1 = uv.lerpU((s + 1) / (float) sides);
                float outX = (px[r][s] + px[r][sn] + px[r + 1][s] + px[r + 1][sn]) * 0.25f;
                float outY = (py[r][s] + py[r][sn] + py[r + 1][s] + py[r + 1][sn]) * 0.25f;
                float shade = ao * (0.90f + 0.10f * (outY > 0.0f ? 1.0f : -0.6f));
                int argb = emissive ? baseArgb : shadeArgb(baseArgb, shade);

                addOrientedQuad(
                        out,
                        px[r][s], py[r][s], zs[r], u0, v0,
                        px[r + 1][s], py[r + 1][s], zs[r + 1], u0, v1,
                        px[r + 1][sn], py[r + 1][sn], zs[r + 1], u1, v1,
                        px[r][sn], py[r][sn], zs[r], u1, v0,
                        outX, outY, 0.0f,
                        argb, emissive, bladeSpanT);
            }
        }
        if (capBack) {
            int argb = emissive ? baseArgb : shadeArgb(baseArgb, aos[0] * 0.80f);
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float ang0 = (s / (float) sides) * TWO_PI + twistRads[0];
                float ang1 = ((s + 1) / (float) sides) * TWO_PI + twistRads[0];
                addOrientedQuad(
                        out,
                        px[0][s], py[0][s], zs[0], uv.lerpU(0.2f), uv.lerpV(0.2f),
                        px[0][sn], py[0][sn], zs[0], uv.lerpU(0.8f), uv.lerpV(0.2f),
                        (float) Math.cos(ang1) * MIN_CAP_RADIUS, (float) Math.sin(ang1) * MIN_CAP_RADIUS, zs[0], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        (float) Math.cos(ang0) * MIN_CAP_RADIUS, (float) Math.sin(ang0) * MIN_CAP_RADIUS, zs[0], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        0.0f, 0.0f, -1.0f, argb, emissive, bladeSpanT);
            }
        }
        if (capFront) {
            int last = numRings - 1;
            int argb = emissive ? baseArgb : shadeArgb(baseArgb, aos[last] * 0.96f);
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float ang0 = (s / (float) sides) * TWO_PI + twistRads[last];
                float ang1 = ((s + 1) / (float) sides) * TWO_PI + twistRads[last];
                addOrientedQuad(
                        out,
                        px[last][sn], py[last][sn], zs[last], uv.lerpU(0.8f), uv.lerpV(0.8f),
                        px[last][s], py[last][s], zs[last], uv.lerpU(0.2f), uv.lerpV(0.8f),
                        (float) Math.cos(ang0) * MIN_CAP_RADIUS, (float) Math.sin(ang0) * MIN_CAP_RADIUS, zs[last], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        (float) Math.cos(ang1) * MIN_CAP_RADIUS, (float) Math.sin(ang1) * MIN_CAP_RADIUS, zs[last], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        0.0f, 0.0f, 1.0f, argb, emissive, bladeSpanT);
            }
        }
    }

    /**
     * Curved lamellar gothic armor shell spanning {@code [thetaStartDeg, thetaEndDeg]} around Y
     * (0 deg = +Z front, +90 deg = +X left). Emits outer face plus optional inner face and thickness rim.
     */
    private static void addCurvedArmorShell(
            List<Quad> out,
            float cx,
            float cz,
            float thetaStartDeg,
            float thetaEndDeg,
            int cols,
            float[] ys,
            float[] rads,
            float[] zOffsets,
            float thickness,
            float[] aos,
            UvRect uv,
            int baseArgb,
            boolean emissive) {
        int rows = ys.length;
        if (rows < 2 || cols < 1) {
            return;
        }
        float[][] ox = new float[rows][cols + 1];
        float[][] oy = new float[rows][cols + 1];
        float[][] oz = new float[rows][cols + 1];
        float[][] ix = new float[rows][cols + 1];
        float[][] iz = new float[rows][cols + 1];

        for (int r = 0; r < rows; r++) {
            float innerR = Math.max(0.01f, rads[r] - thickness);
            for (int c = 0; c <= cols; c++) {
                float f = c / (float) cols;
                float rad = (float) Math.toRadians(thetaStartDeg + (thetaEndDeg - thetaStartDeg) * f);
                float sin = (float) Math.sin(rad);
                float cos = (float) Math.cos(rad);
                ox[r][c] = cx + sin * rads[r];
                oy[r][c] = ys[r];
                oz[r][c] = cz + zOffsets[r] + cos * rads[r];
                ix[r][c] = cx + sin * innerR;
                iz[r][c] = cz + zOffsets[r] + cos * innerR;
            }
        }

        for (int r = 0; r < rows - 1; r++) {
            float v0 = uv.lerpV(r / (float) (rows - 1));
            float v1 = uv.lerpV((r + 1) / (float) (rows - 1));
            float ao = (aos[r] + aos[r + 1]) * 0.5f;
            int outerArgb = emissive ? baseArgb : shadeArgb(baseArgb, ao);
            int innerArgb = emissive ? baseArgb : shadeArgb(baseArgb, ao * 0.72f);

            for (int c = 0; c < cols; c++) {
                float u0 = uv.lerpU(c / (float) cols);
                float u1 = uv.lerpU((c + 1) / (float) cols);
                float midRad = (float) Math.toRadians(
                        thetaStartDeg + (thetaEndDeg - thetaStartDeg) * ((c + 0.5f) / cols));
                float dirX = (float) Math.sin(midRad);
                float dirZ = (float) Math.cos(midRad);

                // Outer sculpted armor face
                addOrientedQuad(
                        out,
                        ox[r][c], oy[r][c], oz[r][c], u0, v0,
                        ox[r][c + 1], oy[r][c + 1], oz[r][c + 1], u1, v0,
                        ox[r + 1][c + 1], oy[r + 1][c + 1], oz[r + 1][c + 1], u1, v1,
                        ox[r + 1][c], oy[r + 1][c], oz[r + 1][c], u0, v1,
                        dirX, 0.0f, dirZ,
                        outerArgb, emissive, -1.0f);

                if (thickness > 1e-4f) {
                    // Inner backing face
                    addOrientedQuad(
                            out,
                            ix[r][c + 1], oy[r][c + 1], iz[r][c + 1], u1, v0,
                            ix[r][c], oy[r][c], iz[r][c], u0, v0,
                            ix[r + 1][c], oy[r + 1][c], iz[r + 1][c], u0, v1,
                            ix[r + 1][c + 1], oy[r + 1][c + 1], iz[r + 1][c + 1], u1, v1,
                            -dirX, 0.0f, -dirZ,
                            innerArgb, emissive, -1.0f);
                }
            }
        }

        // Bottom & top thickness bevel rims (for solid silhouette without thin paper edges)
        if (thickness > 1e-4f) {
            int rimBotArgb = emissive ? baseArgb : shadeArgb(baseArgb, aos[0] * 0.76f);
            int rimTopArgb = emissive ? baseArgb : shadeArgb(baseArgb, Math.min(1.06f, aos[rows - 1] * 1.04f));
            float botDirY = ys[0] < ys[rows - 1] ? -1.0f : 1.0f;
            float topDirY = -botDirY;
            for (int c = 0; c < cols; c++) {
                float u0 = uv.lerpU(c / (float) cols);
                float u1 = uv.lerpU((c + 1) / (float) cols);
                addOrientedQuad(
                        out,
                        ox[0][c], oy[0][c], oz[0][c], u0, uv.v0(),
                        ix[0][c], oy[0][c], iz[0][c], u0, uv.v1(),
                        ix[0][c + 1], oy[0][c + 1], iz[0][c + 1], u1, uv.v1(),
                        ox[0][c + 1], oy[0][c + 1], oz[0][c + 1], u1, uv.v0(),
                        0.0f, botDirY, 0.0f, rimBotArgb, emissive, -1.0f);
                int last = rows - 1;
                addOrientedQuad(
                        out,
                        ox[last][c], oy[last][c], oz[last][c], u0, uv.v0(),
                        ox[last][c + 1], oy[last][c + 1], oz[last][c + 1], u1, uv.v0(),
                        ix[last][c + 1], oy[last][c + 1], iz[last][c + 1], u1, uv.v1(),
                        ix[last][c], oy[last][c], iz[last][c], u0, uv.v1(),
                        0.0f, topDirY, 0.0f, rimTopArgb, emissive, -1.0f);
            }
        }
    }

    /**
     * Multi-segment faceted gothic spire (6+ sides) from base {@code (bx, by, bz)} to sharp tip {@code (tx, ty, tz)}.
     */
    private static void addFacetedSpire(
            List<Quad> out,
            float bx, float by, float bz,
            float rx, float rz,
            float tx, float ty, float tz,
            int sides,
            int segments,
            float midScale,
            UvRect uv,
            int baseArgb) {
        float dx = tx - bx;
        float dy = ty - by;
        float dz = tz - bz;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-4f || sides < 5 || segments < 1) {
            return;
        }
        float ax = dx / len;
        float ay = dy / len;
        float az = dz / len;

        float[] uVec = new float[3];
        float[] vVec = new float[3];
        computeOrthonormalBasis(ax, ay, az, uVec, vVec);

        float[][] px = new float[segments + 1][sides];
        float[][] py = new float[segments + 1][sides];
        float[][] pz = new float[segments + 1][sides];
        float[] cx = new float[segments + 1];
        float[] cy = new float[segments + 1];
        float[] cz = new float[segments + 1];

        for (int seg = 0; seg <= segments; seg++) {
            float t = seg / (float) segments;
            cx[seg] = bx + dx * t;
            cy[seg] = by + dy * t;
            cz[seg] = bz + dz * t;
            float taper = seg == segments
                    ? 0.0f
                    : (1.0f - t) * (1.0f - (1.0f - midScale) * (float) Math.sin(t * Math.PI));
            float curRx = Math.max(MIN_CAP_RADIUS, rx * taper);
            float curRz = Math.max(MIN_CAP_RADIUS, rz * taper);
            for (int s = 0; s < sides; s++) {
                float ang = (s / (float) sides) * TWO_PI;
                float c = (float) Math.cos(ang);
                float sn = (float) Math.sin(ang);
                px[seg][s] = cx[seg] + uVec[0] * (c * curRx) + vVec[0] * (sn * curRz);
                py[seg][s] = cy[seg] + uVec[1] * (c * curRx) + vVec[1] * (sn * curRz);
                pz[seg][s] = cz[seg] + uVec[2] * (c * curRx) + vVec[2] * (sn * curRz);
            }
        }

        for (int seg = 0; seg < segments; seg++) {
            float v0 = uv.lerpV(1.0f - seg / (float) segments);
            float v1 = uv.lerpV(1.0f - (seg + 1) / (float) segments);
            float ao = 0.80f + 0.24f * ((seg + 0.5f) / segments);
            int argb = shadeArgb(baseArgb, ao);
            float mcx = (cx[seg] + cx[seg + 1]) * 0.5f;
            float mcy = (cy[seg] + cy[seg + 1]) * 0.5f;
            float mcz = (cz[seg] + cz[seg + 1]) * 0.5f;

            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float u0 = uv.lerpU(s / (float) sides);
                float u1 = uv.lerpU((s + 1) / (float) sides);
                float outX = (px[seg][s] + px[seg][sn] + px[seg + 1][s] + px[seg + 1][sn]) * 0.25f - mcx;
                float outY = (py[seg][s] + py[seg][sn] + py[seg + 1][s] + py[seg + 1][sn]) * 0.25f - mcy;
                float outZ = (pz[seg][s] + pz[seg][sn] + pz[seg + 1][s] + pz[seg + 1][sn]) * 0.25f - mcz;

                addOrientedQuad(
                        out,
                        px[seg][s], py[seg][s], pz[seg][s], u0, v0,
                        px[seg][sn], py[seg][sn], pz[seg][sn], u1, v0,
                        px[seg + 1][sn], py[seg + 1][sn], pz[seg + 1][sn], u1, v1,
                        px[seg + 1][s], py[seg + 1][s], pz[seg + 1][s], u0, v1,
                        outX, outY, outZ,
                        argb, false, -1.0f);
            }
        }
    }

    /**
     * Multi-segment curved gothic horn / swept blade along a quadratic Bezier curve with
     * parallel-transport frames so cross-sections stay smooth and untwisted.
     */
    private static void addCurvedHorn(
            List<Quad> out,
            float x0, float y0, float z0,
            float cx, float cy, float cz,
            float x1, float y1, float z1,
            float baseRx, float baseRy,
            int sides,
            int segments,
            UvRect uv,
            int baseArgb) {
        if (sides < 4 || segments < 1) {
            return;
        }
        float[][] px = new float[segments + 1][sides];
        float[][] py = new float[segments + 1][sides];
        float[][] pz = new float[segments + 1][sides];
        float[] centerX = new float[segments + 1];
        float[] centerY = new float[segments + 1];
        float[] centerZ = new float[segments + 1];

        float[] uVec = new float[3];
        float[] vVec = new float[3];
        boolean hasBasis = false;

        for (int seg = 0; seg <= segments; seg++) {
            float t = seg / (float) segments;
            float inv = 1.0f - t;
            centerX[seg] = inv * inv * x0 + 2.0f * inv * t * cx + t * t * x1;
            centerY[seg] = inv * inv * y0 + 2.0f * inv * t * cy + t * t * y1;
            centerZ[seg] = inv * inv * z0 + 2.0f * inv * t * cz + t * t * z1;

            // Derivative tangent of quadratic Bezier
            float tx = 2.0f * inv * (cx - x0) + 2.0f * t * (x1 - cx);
            float ty = 2.0f * inv * (cy - y0) + 2.0f * t * (y1 - cy);
            float tz = 2.0f * inv * (cz - z0) + 2.0f * t * (z1 - cz);
            float tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tLen < 1e-5f) {
                tx = x1 - x0;
                ty = y1 - y0;
                tz = z1 - z0;
                tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
                if (tLen < 1e-5f) {
                    return;
                }
            }
            tx /= tLen;
            ty /= tLen;
            tz /= tLen;

            if (!hasBasis) {
                computeOrthonormalBasis(tx, ty, tz, uVec, vVec);
                hasBasis = true;
            } else {
                // Parallel-transport previous uVec onto plane perpendicular to current tangent
                float dot = uVec[0] * tx + uVec[1] * ty + uVec[2] * tz;
                uVec[0] -= dot * tx;
                uVec[1] -= dot * ty;
                uVec[2] -= dot * tz;
                float uLen = (float) Math.sqrt(uVec[0] * uVec[0] + uVec[1] * uVec[1] + uVec[2] * uVec[2]);
                if (uLen < 1e-5f) {
                    computeOrthonormalBasis(tx, ty, tz, uVec, vVec);
                } else {
                    uVec[0] /= uLen;
                    uVec[1] /= uLen;
                    uVec[2] /= uLen;
                    vVec[0] = ty * uVec[2] - tz * uVec[1];
                    vVec[1] = tz * uVec[0] - tx * uVec[2];
                    vVec[2] = tx * uVec[1] - ty * uVec[0];
                }
            }

            float taper = (float) Math.pow(1.0f - t, 0.85);
            float rx = Math.max(MIN_CAP_RADIUS, baseRx * taper);
            float ry = Math.max(MIN_CAP_RADIUS, baseRy * taper);
            for (int s = 0; s < sides; s++) {
                float ang = (s / (float) sides) * TWO_PI;
                float cos = (float) Math.cos(ang);
                float sin = (float) Math.sin(ang);
                px[seg][s] = centerX[seg] + uVec[0] * (cos * rx) + vVec[0] * (sin * ry);
                py[seg][s] = centerY[seg] + uVec[1] * (cos * rx) + vVec[1] * (sin * ry);
                pz[seg][s] = centerZ[seg] + uVec[2] * (cos * rx) + vVec[2] * (sin * ry);
            }
        }

        for (int seg = 0; seg < segments; seg++) {
            float v0 = uv.lerpV(1.0f - seg / (float) segments);
            float v1 = uv.lerpV(1.0f - (seg + 1) / (float) segments);
            float ao = 0.78f + 0.28f * ((seg + 0.5f) / segments);
            int argb = shadeArgb(baseArgb, ao);
            float mcx = (centerX[seg] + centerX[seg + 1]) * 0.5f;
            float mcy = (centerY[seg] + centerY[seg + 1]) * 0.5f;
            float mcz = (centerZ[seg] + centerZ[seg + 1]) * 0.5f;

            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) % sides;
                float u0 = uv.lerpU(s / (float) sides);
                float u1 = uv.lerpU((s + 1) / (float) sides);
                float outX = (px[seg][s] + px[seg][sn] + px[seg + 1][s] + px[seg + 1][sn]) * 0.25f - mcx;
                float outY = (py[seg][s] + py[seg][sn] + py[seg + 1][s] + py[seg + 1][sn]) * 0.25f - mcy;
                float outZ = (pz[seg][s] + pz[seg][sn] + pz[seg + 1][s] + pz[seg + 1][sn]) * 0.25f - mcz;

                addOrientedQuad(
                        out,
                        px[seg][s], py[seg][s], pz[seg][s], u0, v0,
                        px[seg][sn], py[seg][sn], pz[seg][sn], u1, v0,
                        px[seg + 1][sn], py[seg + 1][sn], pz[seg + 1][sn], u1, v1,
                        px[seg + 1][s], py[seg + 1][s], pz[seg + 1][s], u0, v1,
                        outX, outY, outZ,
                        argb, false, -1.0f);
            }
        }
    }

    /**
     * Gothic arched rib swept along a quadratic Bezier curve with a 4-sided diamond ridge cross-section.
     */
    private static void addCurvedRib(
            List<Quad> out,
            float x0, float y0, float z0,
            float cx, float cy, float cz,
            float x1, float y1, float z1,
            float halfW, float halfD,
            int segments,
            UvRect uv,
            int baseArgb) {
        if (segments < 1) {
            return;
        }
        int sides = 4;
        float[][] px = new float[segments + 1][sides];
        float[][] py = new float[segments + 1][sides];
        float[][] pz = new float[segments + 1][sides];
        float[] centerX = new float[segments + 1];
        float[] centerY = new float[segments + 1];
        float[] centerZ = new float[segments + 1];

        float[] uVec = new float[3];
        float[] vVec = new float[3];
        boolean hasBasis = false;

        for (int seg = 0; seg <= segments; seg++) {
            float t = seg / (float) segments;
            float inv = 1.0f - t;
            centerX[seg] = inv * inv * x0 + 2.0f * inv * t * cx + t * t * x1;
            centerY[seg] = inv * inv * y0 + 2.0f * inv * t * cy + t * t * y1;
            centerZ[seg] = inv * inv * z0 + 2.0f * inv * t * cz + t * t * z1;

            float tx = 2.0f * inv * (cx - x0) + 2.0f * t * (x1 - cx);
            float ty = 2.0f * inv * (cy - y0) + 2.0f * t * (y1 - cy);
            float tz = 2.0f * inv * (cz - z0) + 2.0f * t * (z1 - cz);
            float tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tLen < 1e-5f) {
                return;
            }
            tx /= tLen;
            ty /= tLen;
            tz /= tLen;

            if (!hasBasis) {
                computeOrthonormalBasis(tx, ty, tz, uVec, vVec);
                hasBasis = true;
            } else {
                float dot = uVec[0] * tx + uVec[1] * ty + uVec[2] * tz;
                uVec[0] -= dot * tx;
                uVec[1] -= dot * ty;
                uVec[2] -= dot * tz;
                float uLen = (float) Math.sqrt(uVec[0] * uVec[0] + uVec[1] * uVec[1] + uVec[2] * uVec[2]);
                if (uLen < 1e-5f) {
                    computeOrthonormalBasis(tx, ty, tz, uVec, vVec);
                } else {
                    uVec[0] /= uLen;
                    uVec[1] /= uLen;
                    uVec[2] /= uLen;
                    vVec[0] = ty * uVec[2] - tz * uVec[1];
                    vVec[1] = tz * uVec[0] - tx * uVec[2];
                    vVec[2] = tx * uVec[1] - ty * uVec[0];
                }
            }

            float profileScale = 0.78f + 0.28f * (float) Math.sin(t * Math.PI);
            float[] sx = {1, 0, -1, 0};
            float[] sy = {0, 1, 0, -1};
            for (int s = 0; s < sides; s++) {
                float rx = sx[s] * halfW * profileScale;
                float ry = sy[s] * halfD * profileScale;
                px[seg][s] = centerX[seg] + uVec[0] * rx + vVec[0] * ry;
                py[seg][s] = centerY[seg] + uVec[1] * rx + vVec[1] * ry;
                pz[seg][s] = centerZ[seg] + uVec[2] * rx + vVec[2] * ry;
            }
        }

        for (int seg = 0; seg < segments; seg++) {
            float v0 = uv.lerpV(seg / (float) segments);
            float v1 = uv.lerpV((seg + 1) / (float) segments);
            float ao = 0.88f + 0.14f * (float) Math.sin(((seg + 0.5f) / segments) * Math.PI);
            int argb = shadeArgb(baseArgb, ao);
            float mcx = (centerX[seg] + centerX[seg + 1]) * 0.5f;
            float mcy = (centerY[seg] + centerY[seg + 1]) * 0.5f;
            float mcz = (centerZ[seg] + centerZ[seg + 1]) * 0.5f;
            for (int s = 0; s < sides; s++) {
                int sn = (s + 1) & 3;
                float u0 = uv.lerpU(s * 0.25f);
                float u1 = uv.lerpU((s + 1) * 0.25f);
                float outX = (px[seg][s] + px[seg][sn] + px[seg + 1][s] + px[seg + 1][sn]) * 0.25f - mcx;
                float outY = (py[seg][s] + py[seg][sn] + py[seg + 1][s] + py[seg + 1][sn]) * 0.25f - mcy;
                float outZ = (pz[seg][s] + pz[seg][sn] + pz[seg + 1][s] + pz[seg + 1][sn]) * 0.25f - mcz;
                addOrientedQuad(
                        out,
                        px[seg][s], py[seg][s], pz[seg][s], u0, v0,
                        px[seg][sn], py[seg][sn], pz[seg][sn], u1, v0,
                        px[seg + 1][sn], py[seg + 1][sn], pz[seg + 1][sn], u1, v1,
                        px[seg + 1][s], py[seg + 1][s], pz[seg + 1][s], u0, v1,
                        outX, outY, outZ,
                        argb, false, -1.0f);
            }
        }
    }

    /**
     * Forged hanging chain links draped along a quadratic Bezier curve, alternating 90-degree
     * link planes with solid 6-segment prismatic ring geometry.
     */
    private static void addChainLinks(
            List<Quad> out,
            float x0, float y0, float z0,
            float cx, float cy, float cz,
            float x1, float y1, float z1,
            int linkCount,
            float linkRadius,
            float wireRadius,
            UvRect uv,
            int baseArgb) {
        if (linkCount < 1) {
            return;
        }
        for (int i = 0; i < linkCount; i++) {
            float t = (i + 0.5f) / linkCount;
            float inv = 1.0f - t;
            float lx = inv * inv * x0 + 2.0f * inv * t * cx + t * t * x1;
            float ly = inv * inv * y0 + 2.0f * inv * t * cy + t * t * y1;
            float lz = inv * inv * z0 + 2.0f * inv * t * cz + t * t * z1;

            float tx = 2.0f * inv * (cx - x0) + 2.0f * t * (x1 - cx);
            float ty = 2.0f * inv * (cy - y0) + 2.0f * t * (y1 - cy);
            float tz = 2.0f * inv * (cz - z0) + 2.0f * t * (z1 - cz);
            float tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tLen < 1e-5f) {
                continue;
            }
            tx /= tLen;
            ty /= tLen;
            tz /= tLen;

            float[] uVec = new float[3];
            float[] vVec = new float[3];
            computeOrthonormalBasis(tx, ty, tz, uVec, vVec);
            // Alternate link orientation by 90 degrees so consecutive links interlock visually
            float[] planeA = (i % 2 == 0) ? uVec : vVec;
            float[] planeB = (i % 2 == 0) ? vVec : uVec;

            int ringSegs = 6;
            float rOuter = linkRadius + wireRadius;
            float rInner = Math.max(0.005f, linkRadius - wireRadius);
            int argbOuter = shadeArgb(baseArgb, 0.94f - 0.10f * (float) Math.sin(t * Math.PI));
            int argbSide = shadeArgb(baseArgb, 0.78f);

            for (int s = 0; s < ringSegs; s++) {
                float a0 = (s / (float) ringSegs) * TWO_PI;
                float a1 = ((s + 1) / (float) ringSegs) * TWO_PI;
                float c0 = (float) Math.cos(a0);
                float s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1);
                float s1 = (float) Math.sin(a1);

                // Elongate slightly along tangent (tx, ty, tz) for classic oval chain link
                float d0x = tx * (c0 * 1.25f) + planeA[0] * s0;
                float d0y = ty * (c0 * 1.25f) + planeA[1] * s0;
                float d0z = tz * (c0 * 1.25f) + planeA[2] * s0;
                float d1x = tx * (c1 * 1.25f) + planeA[0] * s1;
                float d1y = ty * (c1 * 1.25f) + planeA[1] * s1;
                float d1z = tz * (c1 * 1.25f) + planeA[2] * s1;

                float bx = planeB[0] * wireRadius;
                float by = planeB[1] * wireRadius;
                float bz = planeB[2] * wireRadius;

                // Outer radial face of the chain link
                addOrientedQuad(
                        out,
                        lx + d0x * rOuter - bx, ly + d0y * rOuter - by, lz + d0z * rOuter - bz, uv.u0(), uv.v0(),
                        lx + d1x * rOuter - bx, ly + d1y * rOuter - by, lz + d1z * rOuter - bz, uv.u1(), uv.v0(),
                        lx + d1x * rOuter + bx, ly + d1y * rOuter + by, lz + d1z * rOuter + bz, uv.u1(), uv.v1(),
                        lx + d0x * rOuter + bx, ly + d0y * rOuter + by, lz + d0z * rOuter + bz, uv.u0(), uv.v1(),
                        d0x + d1x, d0y + d1y, d0z + d1z,
                        argbOuter, false, -1.0f);

                // Front side wall of the chain link (+planeB)
                addOrientedQuad(
                        out,
                        lx + d0x * rInner + bx, ly + d0y * rInner + by, lz + d0z * rInner + bz, uv.u0(), uv.v0(),
                        lx + d0x * rOuter + bx, ly + d0y * rOuter + by, lz + d0z * rOuter + bz, uv.u1(), uv.v0(),
                        lx + d1x * rOuter + bx, ly + d1y * rOuter + by, lz + d1z * rOuter + bz, uv.u1(), uv.v1(),
                        lx + d1x * rInner + bx, ly + d1y * rInner + by, lz + d1z * rInner + bz, uv.u0(), uv.v1(),
                        planeB[0], planeB[1], planeB[2],
                        argbSide, false, -1.0f);
            }
        }
    }

    /**
     * Double-sided cloth strip quad (emits both +Z and -Z faces slightly offset to avoid z-fighting).
     */
    private static void addDoubleSidedStripQuad(
            List<Quad> out,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float thicknessZ,
            int argb,
            boolean emissive) {
        // Front (+Z) face
        addOrientedQuad(
                out,
                x0, y0, z0, u0, v0,
                x3, y3, z3, u3, v3,
                x2, y2, z2, u2, v2,
                x1, y1, z1, u1, v1,
                0.0f, 0.0f, 1.0f, argb, emissive, -1.0f);
        // Back (-Z) face
        addOrientedQuad(
                out,
                x0, y0, z0 - thicknessZ, u0, v0,
                x1, y1, z1 - thicknessZ, u1, v1,
                x2, y2, z2 - thicknessZ, u2, v2,
                x3, y3, z3 - thicknessZ, u3, v3,
                0.0f, 0.0f, -1.0f, emissive ? argb : shadeArgb(argb, 0.84f), emissive, -1.0f);
    }

    private static void computeOrthonormalBasis(
            float ax, float ay, float az, float[] uOut, float[] vOut) {
        float refX = Math.abs(ay) < 0.9f ? 0.0f : 1.0f;
        float refY = Math.abs(ay) < 0.9f ? 1.0f : 0.0f;
        float refZ = 0.0f;
        float ux = ay * refZ - az * refY;
        float uy = az * refX - ax * refZ;
        float uz = ax * refY - ay * refX;
        float uLen = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (uLen < 1e-6f) {
            ux = 1.0f;
            uy = 0.0f;
            uz = 0.0f;
        } else {
            ux /= uLen;
            uy /= uLen;
            uz /= uLen;
        }
        uOut[0] = ux;
        uOut[1] = uy;
        uOut[2] = uz;
        vOut[0] = ay * uz - az * uy;
        vOut[1] = az * ux - ax * uz;
        vOut[2] = ax * uy - ay * ux;
    }

    private static int shadeArgb(int argb, float factor) {
        float f = Math.max(0.45f, Math.min(1.08f, factor));
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, Math.max(0, Math.round(((argb >>> 16) & 0xFF) * f)));
        int g = Math.min(255, Math.max(0, Math.round(((argb >>> 8) & 0xFF) * f)));
        int b = Math.min(255, Math.max(0, Math.round((argb & 0xFF) * f)));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Computes exact geometric normal from {@code (B - A) x (C - B)}, flips winding if needed to
     * match {@code (outHintX, outHintY, outHintZ)}, and guarantees strictly outward CCW winding.
     */
    static void addOrientedQuad(
            List<Quad> out,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float outHintX, float outHintY, float outHintZ,
            int argb, boolean emissive, float bladeSpanT) {
        float e1x = x1 - x0;
        float e1y = y1 - y0;
        float e1z = z1 - z0;
        float e2x = x2 - x1;
        float e2y = y2 - y1;
        float e2z = z2 - z1;
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (!Float.isFinite(lenSq) || lenSq < 1e-12f) {
            return;
        }
        float invLen = (float) (1.0 / Math.sqrt(lenSq));
        nx *= invLen;
        ny *= invLen;
        nz *= invLen;

        float dot = nx * outHintX + ny * outHintY + nz * outHintZ;
        if (dot < 0.0f) {
            // Recompute exact normal on reversed winding (0, 3, 2, 1) so dot((B-A)x(C-B), N) > 0 strictly holds
            float r1x = x3 - x0;
            float r1y = y3 - y0;
            float r1z = z3 - z0;
            float r2x = x2 - x3;
            float r2y = y2 - y3;
            float r2z = z2 - z3;
            float rnx = r1y * r2z - r1z * r2y;
            float rny = r1z * r2x - r1x * r2z;
            float rnz = r1x * r2y - r1y * r2x;
            float rLenSq = rnx * rnx + rny * rny + rnz * rnz;
            if (!Float.isFinite(rLenSq) || rLenSq < 1e-12f) {
                return;
            }
            float rInvLen = (float) (1.0 / Math.sqrt(rLenSq));
            rnx *= rInvLen;
            rny *= rInvLen;
            rnz *= rInvLen;
            out.add(
                    new Quad(
                            x0, y0, z0, u0, v0,
                            x3, y3, z3, u3, v3,
                            x2, y2, z2, u2, v2,
                            x1, y1, z1, u1, v1,
                            rnx, rny, rnz,
                            argb, emissive, bladeSpanT));
        } else {
            out.add(
                    new Quad(
                            x0, y0, z0, u0, v0,
                            x1, y1, z1, u1, v1,
                            x2, y2, z2, u2, v2,
                            x3, y3, z3, u3, v3,
                            nx, ny, nz,
                            argb, emissive, bladeSpanT));
        }
    }
}
