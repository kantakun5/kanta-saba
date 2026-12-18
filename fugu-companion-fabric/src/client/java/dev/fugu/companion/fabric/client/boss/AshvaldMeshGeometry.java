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
 * Bezier-curved horn blades, gothic rib arches, articulated chain links, a 6.20m hollow-ground
 * ultra-greatsword, and multi-strip undulating tattered cape panels with baked per-quad AO.
 *
 * <p>Every quad is strictly oriented with finite coordinates, unit normals, and outward
 * counter-clockwise (CCW) winding ({@code dot((B - A) x (C - B), N) > 0}) so it is fully
 * unit-testable without OpenGL and runs smoothly at 144fps on standard SubmitNodeCollector paths.
 */
public final class AshvaldMeshGeometry {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int IRON_LIGHT = 0xFFDCDADE;
    private static final int IRON_MID = 0xFFC2C0C8;
    private static final int IRON_DARK = 0xFFA09EA8;
    private static final int IRON_DEEP = 0xFF807E88;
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
                case CAPE_0 -> buildCapeSegment(armor, emissive, 0, 0.56f, 0.72f, 0.68f, false);
                case CAPE_1 -> buildCapeSegment(armor, emissive, 1, 0.72f, 0.84f, 0.68f, false);
                case CAPE_2 -> buildCapeSegment(armor, emissive, 2, 0.84f, 0.98f, 0.66f, false);
                case CAPE_3 -> buildCapeSegment(armor, emissive, 3, 0.98f, 1.12f, 0.66f, true);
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
            new RingProfile(0.0f, -0.24f, 0.0f, 0.39f, 0.27f, 0.03f, 6, 0.72f),
            new RingProfile(0.0f, -0.10f, 0.0f, 0.42f, 0.29f, 0.04f, 6, 0.84f),
            new RingProfile(0.0f, 0.08f, 0.0f, 0.44f, 0.31f, 0.03f, 6, 0.95f),
            new RingProfile(0.0f, 0.24f, 0.0f, 0.43f, 0.30f, 0.02f, 6, 0.94f),
            new RingProfile(0.0f, 0.38f, 0.0f, 0.40f, 0.28f, 0.02f, 6, 0.90f)
        };
        // Chainmail inner skirt under the girdle (fills hip/thigh socket gaps)
        RingProfile[] pelvisInner = {
            new RingProfile(0.0f, -0.26f, 0.0f, 0.34f, 0.23f, 0.68f),
            new RingProfile(0.0f, -0.08f, 0.0f, 0.37f, 0.25f, 0.80f),
            new RingProfile(0.0f, 0.16f, 0.0f, 0.36f, 0.24f, 0.88f)
        };
        addLoftedRingStrip(
                armor, 12, pelvisInner, true, false, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP, false, -1.0f);
        // Hip joint socket spheres sealing PELVIS<->THIGH gaps
        addJointSphere(armor, 0.31f, -0.04f, 0.0f, 0.27f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        addJointSphere(armor, -0.31f, -0.04f, 0.0f, 0.27f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        // Girdle darkened IRON_MID -> IRON_DARK: no bright horizontal seam below the gold belt.
        addLoftedRingStrip(
                armor, 12, girdle, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // Heavy riveted war-belt band around waist
        RingProfile[] belt = {
            new RingProfile(0.0f, 0.14f, 0.0f, 0.455f, 0.313f, 0.85f),
            new RingProfile(0.0f, 0.22f, 0.0f, 0.465f, 0.320f, 1.00f),
            new RingProfile(0.0f, 0.29f, 0.0f, 0.452f, 0.310f, 0.88f)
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
                new float[] {0.14f, 0.19f, 0.28f}, // bottom skirt raised 0.10 -> 0.14: flush with belt bottom, no bright rim below belt
                new float[] {0.22f, 0.26f, 0.22f},
                new float[] {0.0f, 0.025f, 0.0f},
                0.032f,
                new float[] {0.82f, 1.02f, 0.92f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_BRIGHT,
                false);
        // Central buckle diamond finial
        addFacetedSpire(
                armor,
                0.0f, 0.19f, 0.40f, 0.05f, 0.05f,
                0.0f, 0.19f, 0.47f,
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

        // Front (3 strips) & Back (3 strips) tattered waist banners (double-sided with nz > 0.5 and nz < -0.5).
        // Top raised -0.02 -> +0.15 so the banners tuck underneath the gold war-belt
        // (y=0.14..0.29, front rz~=0.313 at y=0.14) instead of exposing the girdle seam
        // below it; length extended by the same 0.17 so the hem Y is unchanged. The
        // cloth flares from z=+/-0.312 at the top to +/-0.37 at the hem.
        float[] bannerCentersX = {-0.18f, 0.0f, 0.18f};
        float[] bannerLengths = {0.58f, 0.72f, 0.58f};
        float[] bannerWidths = {0.082f, 0.098f, 0.082f};
        for (int sideZ = -1; sideZ <= 1; sideZ += 2) {
            float baseZ = sideZ > 0 ? 0.312f : -0.312f;
            float flareDir = sideZ > 0 ? 1.0f : -1.0f;
            for (int i = 0; i < 3; i++) {
                float cx = bannerCentersX[i];
                float wTop = bannerWidths[i];
                float len = bannerLengths[i] + 0.17f; // extended top (+0.15), hem Y unchanged
                int segs = 3;
                for (int s = 0; s < segs; s++) {
                    float f0 = s / (float) segs;
                    float f1 = (s + 1) / (float) segs;
                    float y0 = 0.15f - len * f0;
                    float y1 = 0.15f - len * f1;
                    float z0 = baseZ + flareDir * (0.058f * f0 + 0.015f * (float) Math.sin(f0 * Math.PI));
                    float z1 = baseZ + flareDir * (0.058f * f1 + 0.015f * (float) Math.sin(f1 * Math.PI));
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
                    if (s == segs - 1) {
                        // Hem-only ember glow, 0.010m outside the armor cloth (hem via alpha-0 emissive tex)
                        addDoubleSidedStripQuad(
                                emissive,
                                cx - hw0, y0, z0 + flareDir * 0.010f, u0, v0,
                                cx + hw0, y0, z0 + flareDir * 0.010f, u1, v0,
                                cx + hw1, y1, z1 + flareDir * 0.010f, u1, v1,
                                cx - hw1, y1, z1 + flareDir * 0.010f, u0, v1,
                                0.008f, WHITE, true);
                    }
                }
            }
        }
        // Side waist-cloths (+/-X) so no angle shows a bare hip gap
        for (int sideX = -1; sideX <= 1; sideX += 2) {
            float sx = sideX * 0.44f;
            addOrientedQuad(armor,
                    sx, -0.04f, -0.11f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.2f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.1f),
                    sx, -0.04f, 0.11f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.3f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.1f),
                    sx + sideX * 0.03f, -0.52f, 0.09f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.3f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.6f),
                    sx + sideX * 0.03f, -0.52f, -0.09f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.2f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.6f),
                    (float) sideX, 0.0f, 0.0f, CAPE_TINT, false, -1.0f);
            addOrientedQuad(armor,
                    sx, -0.04f, 0.11f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.3f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.1f),
                    sx, -0.04f, -0.11f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.2f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.1f),
                    sx + sideX * 0.038f, -0.52f, -0.09f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.2f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.6f),
                    sx + sideX * 0.038f, -0.52f, 0.09f, AshvaldTextures.UV_CAPE_CLOTH.lerpU(0.3f), AshvaldTextures.UV_CAPE_CLOTH.lerpV(0.6f),
                    -(float) sideX, 0.0f, 0.0f, shadeArgb(CAPE_TINT, 0.85f), false, -1.0f);
        }
    }

    private static void buildSpineLower(List<Quad> armor) {
        // 12-sided wasp-waist sculpted lower cuirass flaring upward into the ribcage
        RingProfile[] waist = {
            new RingProfile(0.0f, -0.14f, 0.0f, 0.36f, 0.24f, 0.04f, 6, 0.72f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.38f, 0.26f, 0.05f, 6, 0.82f),
            new RingProfile(0.0f, 0.22f, 0.01f, 0.41f, 0.28f, 0.05f, 6, 0.90f),
            new RingProfile(0.0f, 0.40f, 0.02f, 0.45f, 0.30f, 0.04f, 6, 0.96f),
            new RingProfile(0.0f, 0.54f, 0.01f, 0.48f, 0.32f, 0.04f, 6, 0.98f)
        };
        // Chainmail abdomen inner column (overlaps PELVIS top by 22cm at rest)
        RingProfile[] abdomenInner = {
            new RingProfile(0.0f, -0.16f, 0.0f, 0.32f, 0.21f, 0.66f),
            new RingProfile(0.0f, 0.10f, 0.0f, 0.34f, 0.23f, 0.78f),
            new RingProfile(0.0f, 0.36f, 0.01f, 0.38f, 0.25f, 0.88f),
            new RingProfile(0.0f, 0.56f, 0.01f, 0.40f, 0.27f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, abdomenInner, true, false, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP, false, -1.0f);
        addLoftedRingStrip(
                armor, 12, waist, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // Front segmented abdominal lamellar plates (3 overlapping curved lames)
        for (int i = 0; i < 3; i++) {
            float yBase = -0.06f + i * 0.18f;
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

        // Lower 2 dorsal spine ridges (tucked cleanly under the cape so nothing clips through CAPE_0/1)
        addCurvedHorn(
                armor,
                0.0f, 0.12f, -0.22f,
                0.0f, 0.12f, -0.34f,
                0.0f, 0.24f, -0.39f,
                0.044f, 0.066f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
        addCurvedHorn(
                armor,
                0.0f, 0.34f, -0.24f,
                0.0f, 0.36f, -0.36f,
                0.0f, 0.48f, -0.41f,
                0.046f, 0.068f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
    }

    private static void buildSpineUpper(List<Quad> armor, List<Quad> emissive) {
        // 12-sided broad forged cathedral cuirass (tapered lower chest -> massive shoulders)
        RingProfile[] chest = {
            new RingProfile(0.0f, -0.08f, 0.0f, 0.45f, 0.33f, 0.04f, 6, 0.78f),
            new RingProfile(0.0f, 0.12f, 0.02f, 0.54f, 0.38f, 0.05f, 6, 0.92f),
            new RingProfile(0.0f, 0.32f, 0.01f, 0.60f, 0.42f, 0.05f, 6, 1.00f),
            new RingProfile(0.0f, 0.48f, 0.0f, 0.62f, 0.43f, 0.04f, 6, 0.98f),
            new RingProfile(0.0f, 0.64f, -0.01f, 0.55f, 0.38f, 0.03f, 6, 0.92f)
        };
        // Chainmail shoulder sockets sealing both armpits (overlap shoulder domes at any pose)
        addJointSphere(armor, 0.52f, 0.44f, 0.0f, 0.25f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        addJointSphere(armor, -0.52f, 0.44f, 0.0f, 0.25f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        addLoftedRingStrip(
                armor, 12, chest, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // B-209 Lane B: sculpted elliptical chest plates hugging the cuirass loft (proud +0.020m,
        // skirted down to the loft surface) so the chest no longer reads as one flat gray board.
        // Left (+X) and right (-X) pectoral shells flank the furnace core, a layered lower-chest
        // chevron plate sits below the furnace mouth, and shoulder-socket collar plates cover the
        // raw armpit cylinder/sphere seam on both sides.
        addEllipticalChestPlate(armor, 36.0f, 78.0f, new float[] {0.10f, 0.28f, 0.46f}, 2, 0.020f,
                AshvaldTextures.UV_BLACK_IRON, IRON_MID, 0.98f);
        addEllipticalChestPlate(armor, -78.0f, -36.0f, new float[] {0.10f, 0.28f, 0.46f}, 2, 0.020f,
                AshvaldTextures.UV_BLACK_IRON, IRON_MID, 0.98f);
        addEllipticalChestPlate(armor, -52.0f, 52.0f, new float[] {-0.04f, 0.10f}, 5, 0.016f,
                AshvaldTextures.UV_BLACK_IRON, IRON_DARK, 0.90f);
        addEllipticalChestPlate(armor, 45.0f, 105.0f, new float[] {0.34f, 0.48f, 0.60f}, 2, 0.014f,
                AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT, 0.94f);
        addEllipticalChestPlate(armor, -105.0f, -45.0f, new float[] {0.34f, 0.48f, 0.60f}, 2, 0.014f,
                AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT, 0.94f);
        // Subtle brass rib edging along the top edge of each pectoral shell
        addCurvedRib(armor,
                0.372f, 0.468f, 0.370f, 0.53f, 0.52f, 0.250f, 0.62f, 0.468f, 0.100f,
                0.014f, 0.012f, 2, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        addCurvedRib(armor,
                -0.372f, 0.468f, 0.370f, -0.53f, 0.52f, 0.250f, -0.62f, 0.468f, 0.100f,
                0.014f, 0.012f, 2, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // Ash Furnace Core (5.4): a proud elliptical furnace pot on the FRONT (+Z) chest.
        // The chest loft front reaches z~=0.43..0.45, so the old flush plates (z<=0.442) were
        // buried and their centre was covered by a horizontal cage arch. The housing side wall
        // now stands from z=0.375 (embedded) to a front rim at z~=0.50, the emissive amber dome
        // bulges to z=0.585, and a thin-bar grate cage (octagonal brass frame + 3 verticals +
        // 2 horizontals) sits in front of it, leaving wide amber panes visible between the bars.
        addFurnaceHousing(armor);
        addFurnaceDome(emissive);
        float furnaceCy = 0.33f;
        // B-209 Lane B: stepped octagonal iron collar band centered at (0, furnaceCy) standing
        // proud of the housing side wall (front ring z=0.512 just behind the brass frame plane,
        // twisted 22.5deg to align edge-for-edge with the octagonal brass cage). Open tube (no
        // caps) so the molten dome stays visible.
        float octTwist = (float) Math.toRadians(22.5f);
        addLoftedTubeZAt(
                armor,
                0.0f,
                furnaceCy,
                8,
                new float[] {0.462f, 0.512f},
                new float[] {0.328f, 0.316f},
                new float[] {0.268f, 0.256f},
                new float[] {octTwist, octTwist},
                new float[] {0.85f, 1.0f},
                false, false,
                AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);
        float frameRx = 0.285f;
        float frameRy = 0.225f;
        float frameZ = 0.525f;
        // Octagonal brass cage frame around the furnace mouth (8 sides, corners at 22.5deg steps)
        for (int i = 0; i < 8; i++) {
            float a0 = (float) Math.toRadians(22.5f + i * 45.0f);
            float am = (float) Math.toRadians(45.0f + i * 45.0f);
            float a1 = (float) Math.toRadians(67.5f + i * 45.0f);
            addCurvedRib(armor,
                    (float) Math.cos(a0) * frameRx, furnaceCy + (float) Math.sin(a0) * frameRy, frameZ,
                    (float) Math.cos(am) * frameRx * 1.05f, furnaceCy + (float) Math.sin(am) * frameRy * 1.05f, frameZ + 0.014f,
                    (float) Math.cos(a1) * frameRx, furnaceCy + (float) Math.sin(a1) * frameRy, frameZ,
                    0.028f, 0.028f, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }
        // Rivet bosses on the four diagonal frame corners
        float[] bossDeg = {45.0f, 135.0f, 225.0f, 315.0f};
        for (float deg : bossDeg) {
            float rad = (float) Math.toRadians(deg);
            float bx = (float) Math.cos(rad) * frameRx;
            float by = furnaceCy + (float) Math.sin(rad) * frameRy;
            addFacetedSpire(armor,
                    bx, by, 0.535f, 0.030f, 0.030f,
                    bx, by, 0.590f,
                    6, 1, 0.7f, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
        }
        // Thin vertical grate bars (x=-0.14/0/+0.14) following the dome bulge, ends sunk into the frame
        float[] grateX = {-0.14f, 0.0f, 0.14f};
        for (float gx : grateX) {
            float halfSpan = frameRy * (float) Math.sqrt(Math.max(0.2f, 1.0f - (gx / frameRx) * (gx / frameRx))) * 1.02f;
            float fr = Math.abs(gx) / 0.235f;
            float domeZ = 0.50f + 0.085f * (float) Math.pow(Math.max(0.0f, 1.0f - fr * fr), 1.15);
            addCurvedRib(armor,
                    gx, furnaceCy - halfSpan, 0.515f,
                    gx, furnaceCy, domeZ + 0.028f,
                    gx, furnaceCy + halfSpan, 0.515f,
                    0.025f, 0.021f, 4, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        }
        // Thin horizontal grate bars above/below the heart (never across the brightest centre)
        float[] grateY = {0.20f, 0.46f};
        for (float gy : grateY) {
            float dy = gy - furnaceCy;
            float halfSpan = frameRx * (float) Math.sqrt(Math.max(0.2f, 1.0f - (dy / frameRy) * (dy / frameRy))) * 1.02f;
            float fr = Math.abs(dy) / 0.185f;
            float domeZ = 0.50f + 0.085f * (float) Math.pow(Math.max(0.0f, 1.0f - fr * fr), 1.15);
            addCurvedRib(armor,
                    -halfSpan, gy, 0.515f,
                    0.0f, gy, domeZ + 0.028f,
                    halfSpan, gy, 0.515f,
                    0.025f, 0.021f, 4, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        }
        // Back cape clasp: large brass disc + boss protecting the back (-Z)
        addFacetedSpire(armor,
                0.0f, 0.42f, -0.40f, 0.11f, 0.045f,
                0.0f, 0.42f, -0.50f,
                8, 1, 1.0f, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);

        // Upper gorget base ring with brass trim
        RingProfile[] gorgetBase = {
            new RingProfile(0.0f, 0.38f, 0.0f, 0.36f, 0.28f, 0.85f),
            new RingProfile(0.0f, 0.46f, 0.0f, 0.38f, 0.30f, 1.00f),
            new RingProfile(0.0f, 0.51f, 0.0f, 0.34f, 0.27f, 0.90f)
        };
        addLoftedRingStrip(
                armor, 12, gorgetBase, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // Upper 3 dorsal spine ridges (recessed cleanly under CAPE_0 so no dark sliver pokes through the cloth)
        addCurvedHorn(
                armor,
                0.0f, 0.04f, -0.26f,
                0.0f, 0.08f, -0.38f,
                0.0f, 0.22f, -0.42f,
                0.048f, 0.070f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
        addCurvedHorn(
                armor,
                0.0f, 0.22f, -0.28f,
                0.0f, 0.28f, -0.40f,
                0.0f, 0.44f, -0.43f,
                0.046f, 0.068f, 6, 3, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        addCurvedHorn(
                armor,
                0.0f, 0.38f, -0.26f,
                0.0f, 0.45f, -0.37f,
                0.0f, 0.58f, -0.40f,
                0.040f, 0.060f, 6, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
    }

    /** Interpolated SPINE_UPPER chest loft radii at height {@code y}: returns {rx, rz, cz}. */
    private static float[] chestProfileAt(float y) {
        float[] ys = {-0.08f, 0.12f, 0.32f, 0.48f, 0.64f};
        float[] rxs = {0.45f, 0.54f, 0.60f, 0.62f, 0.55f};
        float[] rzs = {0.33f, 0.38f, 0.42f, 0.43f, 0.38f};
        float[] czs = {0.0f, 0.02f, 0.01f, 0.0f, -0.01f};
        int i = 0;
        while (i < ys.length - 2 && y > ys[i + 1]) {
            i++;
        }
        float f = (y - ys[i]) / (ys[i + 1] - ys[i]);
        f = Math.max(0.0f, Math.min(1.0f, f));
        return new float[] {
            rxs[i] + (rxs[i + 1] - rxs[i]) * f,
            rzs[i] + (rzs[i + 1] - rzs[i]) * f,
            czs[i] + (czs[i + 1] - czs[i]) * f
        };
    }

    /**
     * Elliptical chest plate following the SPINE_UPPER cuirass loft: outer grid proud of the loft
     * by {@code proud}, with a skirt rim on all four borders dropping back to the loft surface
     * (+0.002m) so the plate edge never floats. Theta is in the loft convention (0 deg = +Z front,
     * +90 deg = +X). Outward CCW winding is guaranteed by {@link #addOrientedQuad} hint flipping.
     */
    private static void addEllipticalChestPlate(
            List<Quad> out,
            float thetaStartDeg,
            float thetaEndDeg,
            float[] ys,
            int cols,
            float proud,
            UvRect uv,
            int baseArgb,
            float ao) {
        int rows = ys.length;
        if (rows < 2 || cols < 1) {
            return;
        }
        float[][] ox = new float[rows][cols + 1];
        float[][] oz = new float[rows][cols + 1];
        float[][] sx = new float[rows][cols + 1];
        float[][] sz = new float[rows][cols + 1];
        float[][] scz = new float[rows][cols + 1];
        for (int r = 0; r < rows; r++) {
            float[] prof = chestProfileAt(ys[r]);
            float rx = prof[0];
            float rz = prof[1];
            float cz = prof[2];
            for (int c = 0; c <= cols; c++) {
                float rad = (float) Math.toRadians(thetaStartDeg + (thetaEndDeg - thetaStartDeg) * (c / (float) cols));
                float sin = (float) Math.sin(rad);
                float cos = (float) Math.cos(rad);
                ox[r][c] = sin * (rx + proud);
                oz[r][c] = cz + cos * (rz + proud);
                sx[r][c] = sin * (rx + 0.002f);
                sz[r][c] = cz + cos * (rz + 0.002f);
                scz[r][c] = cz;
            }
        }
        int outerArgb = shadeArgb(baseArgb, ao);
        int skirtArgb = shadeArgb(baseArgb, ao * 0.72f);
        for (int r = 0; r < rows - 1; r++) {
            float v0 = uv.lerpV(r / (float) (rows - 1));
            float v1 = uv.lerpV((r + 1) / (float) (rows - 1));
            for (int c = 0; c < cols; c++) {
                float u0 = uv.lerpU(c / (float) cols);
                float u1 = uv.lerpU((c + 1) / (float) cols);
                float midRad = (float) Math.toRadians(
                        thetaStartDeg + (thetaEndDeg - thetaStartDeg) * ((c + 0.5f) / cols));
                addOrientedQuad(out,
                        ox[r][c], ys[r], oz[r][c], u0, v0,
                        ox[r][c + 1], ys[r], oz[r][c + 1], u1, v0,
                        ox[r + 1][c + 1], ys[r + 1], oz[r + 1][c + 1], u1, v1,
                        ox[r + 1][c], ys[r + 1], oz[r + 1][c], u0, v1,
                        (float) Math.sin(midRad), 0.0f, (float) Math.cos(midRad),
                        outerArgb, false, -1.0f);
            }
        }
        // Top & bottom skirt rims (outer grid down to the loft surface)
        int top = rows - 1;
        for (int c = 0; c < cols; c++) {
            float u0 = uv.lerpU(c / (float) cols);
            float u1 = uv.lerpU((c + 1) / (float) cols);
            addOrientedQuad(out,
                    ox[top][c], ys[top], oz[top][c], u0, uv.v1(),
                    ox[top][c + 1], ys[top], oz[top][c + 1], u1, uv.v1(),
                    sx[top][c + 1], ys[top], sz[top][c + 1], u1, uv.v0(),
                    sx[top][c], ys[top], sz[top][c], u0, uv.v0(),
                    0.0f, 1.0f, 0.0f, skirtArgb, false, -1.0f);
            addOrientedQuad(out,
                    ox[0][c], ys[0], oz[0][c], u0, uv.v0(),
                    ox[0][c + 1], ys[0], oz[0][c + 1], u1, uv.v0(),
                    sx[0][c + 1], ys[0], sz[0][c + 1], u1, uv.v1(),
                    sx[0][c], ys[0], sz[0][c], u0, uv.v1(),
                    0.0f, -1.0f, 0.0f, skirtArgb, false, -1.0f);
        }
        // Side skirt rims at thetaStart (outward = -tangent) and thetaEnd (outward = +tangent)
        float rad0 = (float) Math.toRadians(thetaStartDeg);
        float rad1 = (float) Math.toRadians(thetaEndDeg);
        for (int r = 0; r < rows - 1; r++) {
            float v0 = uv.lerpV(r / (float) (rows - 1));
            float v1 = uv.lerpV((r + 1) / (float) (rows - 1));
            addOrientedQuad(out,
                    ox[r][0], ys[r], oz[r][0], uv.u0(), v0,
                    ox[r + 1][0], ys[r + 1], oz[r + 1][0], uv.u0(), v1,
                    sx[r + 1][0], ys[r + 1], sz[r + 1][0], uv.u1(), v1,
                    sx[r][0], ys[r], sz[r][0], uv.u1(), v0,
                    -(float) Math.cos(rad0), 0.0f, (float) Math.sin(rad0),
                    skirtArgb, false, -1.0f);
            addOrientedQuad(out,
                    ox[r][cols], ys[r], oz[r][cols], uv.u1(), v0,
                    ox[r + 1][cols], ys[r + 1], oz[r + 1][cols], uv.u1(), v1,
                    sx[r + 1][cols], ys[r + 1], sz[r + 1][cols], uv.u0(), v1,
                    sx[r][cols], ys[r], sz[r][cols], uv.u0(), v0,
                    (float) Math.cos(rad1), 0.0f, -(float) Math.sin(rad1),
                    skirtArgb, false, -1.0f);
        }
    }

    private static void buildNeck(List<Quad> armor) {
        // 10-sided armored mail/underlayer neck column
        RingProfile[] neckCol = {
            new RingProfile(0.0f, -0.10f, 0.0f, 0.19f, 0.19f, 0.70f),
            new RingProfile(0.0f, 0.04f, 0.01f, 0.17f, 0.175f, 0.78f),
            new RingProfile(0.0f, 0.18f, 0.01f, 0.165f, 0.17f, 0.86f),
            new RingProfile(0.0f, 0.30f, 0.02f, 0.17f, 0.175f, 0.88f)
        };
        addJointSphere(armor, 0.0f, 0.02f, 0.01f, 0.19f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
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
                new float[] {-0.04f, 0.10f, 0.24f},
                new float[] {0.24f, 0.26f, 0.28f},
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
                new float[] {-0.04f, 0.12f, 0.28f},
                new float[] {0.25f, 0.27f, 0.30f},
                new float[] {0.0f, -0.015f, -0.03f},
                0.022f,
                new float[] {0.78f, 0.92f, 0.98f},
                AshvaldTextures.UV_GOLD_TRIM,
                BRASS_MID,
                false);
        // B-209 Lane B: proud flared lower tier wrapping the full neck circumference, bridging
        // the upper chest gorget smoothly into the helm jawline (no bucket-on-box join).
        addCurvedArmorShell(
                armor,
                0.0f,
                0.0f,
                -180.0f,
                180.0f,
                6,
                new float[] {-0.16f, 0.02f},
                new float[] {0.305f, 0.260f},
                new float[] {0.0f, 0.0f},
                0.022f,
                new float[] {0.80f, 0.95f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_MID,
                false);
    }

    private static void buildHeadAndCrown(List<Quad> armor, List<Quad> emissive) {
        // HEAD pivot rest Y=3.56m; helm y=-0.06..+0.40, crown tips reach local Y=+0.64 (world ~4.20m).

        // 12-sided massive gothic funeral-helm dome (sits behind the sculpted front mask)
        RingProfile[] helmDome = {
            new RingProfile(0.0f, -0.06f, -0.025f, 0.23f, 0.235f, 0.74f),
            new RingProfile(0.0f, 0.04f, -0.025f, 0.27f, 0.265f, 0.008f, 6, 0.86f),
            new RingProfile(0.0f, 0.15f, -0.025f, 0.28f, 0.275f, 0.008f, 6, 0.96f),
            new RingProfile(0.0f, 0.25f, -0.025f, 0.25f, 0.255f, 1.00f),
            new RingProfile(0.0f, 0.34f, -0.025f, 0.17f, 0.185f, 0.96f),
            new RingProfile(0.0f, 0.40f, -0.025f, 0.06f, 0.070f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, helmDome, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_MID, false, -1.0f);

        // Central sagittal helm comb / crest ridge sweeping front-to-back over the dome
        addCurvedRib(
                armor,
                0.0f, 0.24f, 0.26f,
                0.0f, 0.40f, -0.02f,
                0.0f, 0.08f, -0.34f,
                0.030f, 0.050f, 5, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // Cheek guards (頬当て) & sculpted chin bevor (顎ガード) sitting cleanly behind mask plane
        for (int side = -1; side <= 1; side += 2) {
            float startDeg = side > 0 ? 34.0f : -105.0f;
            float endDeg = side > 0 ? 105.0f : -34.0f;
            addCurvedArmorShell(
                    armor,
                    0.0f,
                    -0.01f,
                    startDeg,
                    endDeg,
                    3,
                    new float[] {-0.08f, 0.03f, 0.13f},
                    new float[] {0.24f, 0.27f, 0.265f},
                    new float[] {0.008f, 0.008f, 0.0f},
                    0.020f,
                    new float[] {0.78f, 0.92f, 0.96f},
                    AshvaldTextures.UV_BLACK_IRON,
                    IRON_DARK,
                    false);
        }
        addCurvedArmorShell(
                armor,
                0.0f,
                0.01f,
                -40.0f,
                40.0f,
                4,
                new float[] {-0.10f, -0.03f, 0.03f},
                new float[] {0.19f, 0.24f, 0.23f},
                new float[] {0.015f, 0.028f, 0.018f},
                0.022f,
                new float[] {0.76f, 0.94f, 0.88f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_MID,
                false);

        // Sculpted "Iron Funeral Mask" (葬送の鉄仮面) projecting proudly ahead of dome (Z ~ 0.29..0.30)
        addCurvedArmorShell(
                armor,
                0.0f,
                0.04f,
                -36.0f,
                36.0f,
                4,
                new float[] {-0.05f, 0.05f, 0.14f, 0.20f},
                new float[] {0.21f, 0.235f, 0.240f, 0.220f},
                new float[] {0.015f, 0.025f, 0.020f, 0.010f},
                0.022f,
                new float[] {0.84f, 1.00f, 0.96f, 0.88f},
                AshvaldTextures.UV_MASK_FACE,
                IRON_LIGHT,
                false);
        // Sculpted nasal bridge keel (central x=0 ridge on the funeral mask)
        addCurvedRib(
                armor,
                0.0f, -0.04f, 0.285f,
                0.0f, 0.08f, 0.312f,
                0.0f, 0.18f, 0.292f,
                0.018f, 0.020f, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // B-209 Lane B: sharpened brow ridge rib above the eye band (kept behind the emissive
        // eye slits so headEmissiveEyesSitInFrontOfEyeArmor still holds with margin).
        addCurvedRib(
                armor,
                -0.17f, 0.12f, 0.255f,
                0.0f, 0.155f, 0.300f,
                0.17f, 0.12f, 0.255f,
                0.020f, 0.016f, 3, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);

        // Glowing Funeral Mask slits: positioned strictly IN FRONT (+2.2..2.8cm) of mask armor so depth test never clips them
        // B-209 Lane B: slits pushed +0.006m further forward and widened so they blaze clearly
        // even when the helm is viewed from below at close range.
        UvRect maskUv = AshvaldTextures.UV_MASK_FACE;
        // Central vertical incandescent slit (samples UV_MASK_FACE central slit |u-0.5| < 0.032, v = 0.24..0.72)
        float[] slitY = {-0.02f, 0.04f, 0.10f, 0.16f};
        float[] slitZ = {0.324f, 0.338f, 0.336f, 0.326f};
        for (int s = 0; s < 3; s++) {
            float v0 = maskUv.lerpV(0.24f + s * 0.16f);
            float v1 = maskUv.lerpV(0.40f + s * 0.16f);
            addOrientedQuad(
                    emissive,
                    -0.025f, slitY[s], slitZ[s], maskUv.lerpU(0.45f), v0,
                    0.025f, slitY[s], slitZ[s], maskUv.lerpU(0.55f), v0,
                    0.023f, slitY[s + 1], slitZ[s + 1], maskUv.lerpU(0.55f), v1,
                    -0.023f, slitY[s + 1], slitZ[s + 1], maskUv.lerpU(0.45f), v1,
                    0.0f, 0.0f, 1.0f, WHITE, true, -1.0f);
        }
        // Twin glowing eye slits (left +X, right -X) angled fiercely outward, sampling each eye core in UV_MASK_FACE
        for (int side = -1; side <= 1; side += 2) {
            float ix = side * 0.032f;
            float ox = side * 0.118f;
            float iz = 0.336f;
            float oz = 0.320f;
            float iy = 0.088f;
            float oy = 0.114f;
            float h = 0.028f;
            float uInner = side > 0 ? maskUv.lerpU(0.39f) : maskUv.lerpU(0.61f);
            float uOuter = side > 0 ? maskUv.lerpU(0.21f) : maskUv.lerpU(0.79f);
            addOrientedQuad(
                    emissive,
                    ix, iy - h, iz, uInner, maskUv.lerpV(0.45f),
                    ox, oy - h, oz, uOuter, maskUv.lerpV(0.45f),
                    ox, oy + h, oz, uOuter, maskUv.lerpV(0.33f),
                    ix, iy + h, iz, uInner, maskUv.lerpV(0.33f),
                    side * 0.30f, 0.0f, 0.95f, WHITE, true, -1.0f);
            // Soft incandescent ember bloom hugging eye brow
            addOrientedQuad(
                    emissive,
                    ix, iy + h * 0.6f, iz + 0.002f, uInner, maskUv.lerpV(0.42f),
                    ox, oy + h * 0.6f, oz + 0.002f, uOuter, maskUv.lerpV(0.42f),
                    ox * 0.96f, oy + h * 1.9f, oz - 0.002f, uOuter, maskUv.lerpV(0.32f),
                    ix, iy + h * 1.8f, iz - 0.002f, uInner, maskUv.lerpV(0.32f),
                    side * 0.30f, 0.15f, 0.94f, WHITE, true, -1.0f);
        }

        // Cathedral Crown: wide engraved brass band (y=0.30..0.40, B-209 班2a:
        // lowered 0.025f so the circlet sits tight on the helm dome) + 7 thick
        // faceted spires. Spire/rib radii are thickened against close-range
        // thin-line aliasing; winding/normals are unchanged.
        float crownBaseY = 0.345f;
        RingProfile[] circlet = {
            new RingProfile(0.0f, 0.30f, -0.01f, 0.265f, 0.285f, 0.85f),
            new RingProfile(0.0f, crownBaseY, -0.01f, 0.275f, 0.295f, 1.02f),
            new RingProfile(0.0f, 0.40f, -0.01f, 0.265f, 0.285f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 12, circlet, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT, false, -1.0f);

        int spireCount = 7;
        float[] spireAnglesDeg = {0f, 52f, -52f, 104f, -104f, 156f, -156f};
        float[] spireHeights = {0.27f, 0.20f, 0.20f, 0.17f, 0.17f, 0.15f, 0.15f};
        float[] spireBaseX = new float[spireCount];
        float[] spireBaseZ = new float[spireCount];
        for (int i = 0; i < spireCount; i++) {
            float rad = (float) Math.toRadians(spireAnglesDeg[i]);
            float sin = (float) Math.sin(rad);
            float cos = (float) Math.cos(rad);
            float bx = sin * 0.24f;
            float bz = -0.01f + cos * 0.26f;
            float tx = sin * 0.28f;
            float tz = -0.01f + cos * 0.30f;
            spireBaseX[i] = bx;
            spireBaseZ[i] = bz;
            boolean mainSpire = (i == 0 || i == 1 || i == 2);
            addFacetedSpire(
                    armor,
                    bx, crownBaseY + 0.015f, bz,
                    mainSpire ? 0.064f : 0.050f,
                    mainSpire ? 0.064f : 0.050f,
                    tx, crownBaseY + spireHeights[i], tz,
                    6, 2, 0.62f,
                    i == 0 ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON,
                    i == 0 ? BRASS_BRIGHT : IRON_LIGHT);
        }

        // 7 curved gothic lancet arches connecting adjacent spires around the circlet
        int[] ringOrder = {0, 1, 3, 5, 6, 4, 2};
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
                    0.026f, 0.028f, 2, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }
    }

    // =========================================================================
    // 2. ASYMMETRIC MULTI-TIER SPIKED PAULDRONS (L_SHOULDER & R_SHOULDER)
    // =========================================================================

    private static void buildLeftPauldron(List<Quad> armor, List<Quad> emissive) {
        // Chainmail shoulder dome (overlaps SPINE_UPPER socket spheres, seals armpit)
        addJointSphere(armor, 0.0f, 0.02f, 0.0f, 0.26f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        // Colossal 3-tier lobster-tail gothic mantle on left shoulder (+X)
        for (int tier = 0; tier < 3; tier++) {
            float yTop = 0.24f - tier * 0.12f;
            float yMid = yTop - 0.07f;
            float yBot = yTop - 0.22f;
            float rBase = 0.31f + tier * 0.078f;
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
                        new float[] {rBase * 0.91f + 0.012f, rBase * 1.08f + 0.012f},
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

        // 5 colossal curved sweeping horn-blades arching upward and outward.
        // B-209 Lane B: the three rear horns are re-aimed outward-upward (+X/+Y) so every control
        // point and tip stays at z >= -0.30 and no spike pierces the left cape edge (CAPE_0/1).
        float[][] hornSpecs = {
            // x0, y0, z0,    cx, cy, cz,      x1, y1, z1,      rx, ry
            {0.18f, 0.24f, 0.10f, 0.46f, 0.58f, 0.04f, 0.60f, 0.82f, -0.14f, 0.080f, 0.060f},
            {0.24f, 0.20f, -0.02f, 0.56f, 0.52f, -0.10f, 0.70f, 0.74f, -0.24f, 0.062f, 0.048f},
            {0.28f, 0.10f, 0.18f, 0.58f, 0.36f, 0.24f, 0.70f, 0.52f, 0.06f, 0.056f, 0.044f},
            {0.30f, 0.08f, -0.16f, 0.60f, 0.32f, -0.20f, 0.72f, 0.48f, -0.30f, 0.056f, 0.044f},
            {0.34f, -0.06f, -0.04f, 0.64f, 0.12f, -0.10f, 0.76f, 0.28f, -0.22f, 0.050f, 0.040f}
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
                5, 0.068f, 0.024f,
                AshvaldTextures.UV_BLACK_IRON, IRON_DARK);
        addChainLinks(
                armor,
                0.34f, -0.26f, 0.18f,
                0.46f, -0.52f, -0.04f,
                0.36f, -0.28f, -0.20f,
                4, 0.068f, 0.024f,
                AshvaldTextures.UV_GOLD_TRIM, BRASS_DARK);
    }

    private static void buildRightPauldron(List<Quad> armor, List<Quad> emissive) {
        addJointSphere(armor, 0.0f, 0.02f, 0.0f, 0.26f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        // Thick sword-rest guard on the dome top (greatsword shoulders here at rest pose)
        addFacetedSpire(armor,
                -0.05f, 0.24f, 0.0f, 0.13f, 0.10f,
                -0.05f, 0.34f, 0.0f,
                8, 1, 1.0f, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        // 3-tier asymmetric swept winged pauldron (-X) engineered for greatsword swing clearance
        for (int tier = 0; tier < 3; tier++) {
            float yTop = 0.18f - tier * 0.11f;
            float yMid = yTop - 0.06f;
            float yBot = yTop - 0.19f;
            float rBase = 0.27f + tier * 0.067f;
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
                        new float[] {rBase * 0.89f + 0.012f, rBase * 1.06f + 0.012f},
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
        addJointSphere(armor, 0.0f, -0.02f, 0.0f, 0.21f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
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

        // B-209 Lane B: beveled forged-iron elbow dome cap closing the rerebrace bottom
        // (bright brass rim band + iron cone cap) so no angle reveals a hollow pipe mouth.
        RingProfile[] elbowBottomRim = {
            new RingProfile(0.0f, -0.758f, 0.0f, 0.148f, 0.148f, 0.90f),
            new RingProfile(0.0f, -0.732f, 0.0f, 0.162f, 0.162f, 1.00f)
        };
        addLoftedRingStrip(
                armor, 8, elbowBottomRim, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);
        addFacetedSpire(armor,
                0.0f, -0.756f, 0.0f, 0.150f, 0.150f,
                0.0f, -0.790f, 0.0f,
                8, 1, 0.9f, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
    }

    private static void buildForearm(List<Quad> armor, float sideSign) {
        addJointSphere(armor, 0.0f, -0.02f, 0.0f, 0.22f, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
        // 10-sided flared gothic fluted vambrace
        RingProfile[] vambrace = {
            new RingProfile(0.0f, -0.68f, 0.0f, 0.135f, 0.135f, 0.05f, 5, 0.78f),
            new RingProfile(0.0f, -0.46f, 0.0f, 0.183f, 0.173f, 0.06f, 5, 0.90f),
            new RingProfile(0.0f, -0.20f, 0.0f, 0.215f, 0.212f, 0.06f, 5, 0.98f),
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

        // B-209 Lane B: beveled forged-iron elbow dome cap closing the vambrace top
        // (bright brass rim band + iron cone cap over the enlarged elbow sphere).
        RingProfile[] elbowTopRim = {
            new RingProfile(0.0f, 0.015f, 0.0f, 0.205f, 0.202f, 0.92f),
            new RingProfile(0.0f, 0.042f, 0.0f, 0.190f, 0.187f, 1.00f)
        };
        addLoftedRingStrip(
                armor, 8, elbowTopRim, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);
        addFacetedSpire(armor,
                0.0f, 0.040f, 0.0f, 0.192f, 0.189f,
                0.0f, 0.082f, 0.0f,
                8, 1, 0.9f, AshvaldTextures.UV_BLACK_IRON, IRON_MID);
    }

    private static void buildGauntletHand(List<Quad> armor, float sideSign) {
        addJointSphere(armor, 0.0f, 0.0f, 0.0f, 0.15f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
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

        if (sideSign < 0) {
            // R_HAND grips the greatsword: GREATSWORD pivot (0,-0.12,+0.06), grip along local Z.
            // Four armored fingers wrap the XY cross-section around the Z grip axis at successive z.
            for (int f = 0; f < 4; f++) {
                float fz = -0.04f + f * 0.06f;
                addCurvedHorn(
                        armor,
                        0.085f, -0.10f, fz,
                        0.10f, -0.21f, fz,
                        -0.03f, -0.225f, fz,
                        0.030f, 0.030f, 6, 3,
                        AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
            }
            // Opposing thumb crossing the grip from the inner side
            addCurvedHorn(
                    armor,
                    -0.085f, -0.08f, 0.03f,
                    -0.08f, -0.19f, 0.07f,
                    0.03f, -0.21f, 0.05f,
                    0.032f, 0.032f, 6, 3,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        } else {
            // B-209 Lane B: L_HAND also grips the greatsword two-handed — four armored fingers
            // wrap the XY cross-section around the local Z grip axis (mirror of the R_HAND fist,
            // thumb on the opposite side) so the left gauntlet reads as a closed gripping fist.
            for (int f = 0; f < 4; f++) {
                float fz = -0.04f + f * 0.06f;
                addCurvedHorn(
                        armor,
                        -0.085f, -0.10f, fz,
                        -0.10f, -0.21f, fz,
                        0.03f, -0.225f, fz,
                        0.030f, 0.030f, 6, 2,
                        AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
            }
            // Opposing thumb crossing the grip from the inner side (mirrored vs R_HAND)
            addCurvedHorn(
                    armor,
                    0.085f, -0.08f, 0.03f,
                    0.08f, -0.19f, 0.07f,
                    -0.03f, -0.21f, 0.05f,
                    0.032f, 0.032f, 6, 2,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }
    }

    private static void buildThigh(List<Quad> armor, float sideSign) {
        addJointSphere(armor, 0.0f, -0.02f, 0.0f, 0.27f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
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

        // B-209 Lane B: rear thigh horizontal brass strap bands (full rings proud of the cuisse)
        RingProfile[] thighBandUpper = {
            new RingProfile(0.0f, -0.415f, 0.01f, 0.250f, 0.260f, 0.92f),
            new RingProfile(0.0f, -0.345f, 0.01f, 0.257f, 0.267f, 1.00f)
        };
        addLoftedRingStrip(
                armor, 8, thighBandUpper, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);
        RingProfile[] thighBandLower = {
            new RingProfile(0.0f, -0.715f, 0.01f, 0.221f, 0.231f, 0.90f),
            new RingProfile(0.0f, -0.645f, 0.01f, 0.228f, 0.238f, 0.98f)
        };
        addLoftedRingStrip(
                armor, 8, thighBandLower, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);
    }

    private static void buildShinAndKnee(List<Quad> armor, float sideSign) {
        addJointSphere(armor, 0.0f, 0.0f, 0.0f, 0.22f, AshvaldTextures.UV_DARK_UNDERLAYER, IRON_DEEP);
        // 10-sided sculpted fluted greave (脛当て)
        RingProfile[] greave = {
            new RingProfile(0.0f, -0.88f, 0.0f, 0.150f, 0.165f, 0.05f, 5, 0.74f),
            new RingProfile(0.0f, -0.60f, 0.01f, 0.205f, 0.218f, 0.06f, 5, 0.88f),
            new RingProfile(0.0f, -0.28f, 0.015f, 0.252f, 0.258f, 0.06f, 5, 0.98f),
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

        // B-209 Lane B: articulated rear knee laminated plate sealing the knee-back joint,
        // a rear calf spine ridge, and a brass ankle clasp band — detailed gothic plate
        // armor on the back of the leg instead of plain cylinders.
        addCurvedArmorShell(
                armor,
                0.0f,
                0.01f,
                145.0f,
                215.0f,
                3,
                new float[] {-0.32f, -0.14f, 0.06f},
                new float[] {0.272f, 0.262f, 0.250f},
                new float[] {0.0f, 0.0f, 0.0f},
                0.020f,
                new float[] {0.82f, 0.96f, 0.92f},
                AshvaldTextures.UV_BLACK_IRON,
                IRON_DARK,
                false);
        addCurvedRib(
                armor,
                0.0f, -0.82f, -0.165f,
                0.0f, -0.55f, -0.225f,
                0.0f, -0.26f, -0.265f,
                0.026f, 0.020f, 3, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
        RingProfile[] ankleClasp = {
            new RingProfile(0.0f, -0.84f, 0.0f, 0.168f, 0.184f, 0.92f),
            new RingProfile(0.0f, -0.77f, 0.0f, 0.180f, 0.196f, 1.00f)
        };
        addLoftedRingStrip(
                armor, 8, ankleClasp, false, false, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);
    }

    private static void buildSabatonFoot(List<Quad> armor, float sideSign) {
        // Armored ankle & sole base
        RingProfile[] ankle = {
            new RingProfile(0.0f, -0.14f, 0.08f, 0.207f, 0.310f, 0.72f),
            new RingProfile(0.0f, -0.06f, 0.04f, 0.187f, 0.239f, 0.88f),
            new RingProfile(0.0f, 0.02f, 0.0f, 0.150f, 0.165f, 0.92f)
        };
        addLoftedRingStrip(
                armor, 10, ankle, true, true, AshvaldTextures.UV_BLACK_IRON, IRON_DARK, false, -1.0f);

        // 3 overlapping articulated gothic sabaton instep lames (足甲)
        for (int lame = 0; lame < 3; lame++) {
            float zOff = 0.06f + lame * 0.085f;
            float yTop = -0.02f - lame * 0.032f;
            float r = 0.195f - lame * 0.016f;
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
    // 4. 6.20m HOLLOW-GROUND ULTRA-GREATSWORD (GREATSWORD)
    // =========================================================================

    private static void buildGreatsword(List<Quad> armor, List<Quad> emissive) {
        // V2 contract: total length 6.20m (pommel -1.05 .. tip +5.15, guard zone 0.30..0.62)
        // Final polish: the whole guard assembly sits +0.08m forward of the
        // gauntlet at z=0 so the gold crossguard no longer bites into the hand.
        float pommelZ = -1.05f;
        float guardZ = 0.43f;
        float tipZ = 5.15f;

        // 1. Octagonal caged ornamental pommel (-1.05 .. -0.77) with glowing inner ember core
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
                0.0f, 0.0f, pommelZ + 0.06f, 0.042f, 0.042f,
                0.0f, 0.0f, pommelZ,
                6, 1, 0.8f, AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);

        // 2. 8-sided spirally ribbed leather & wire two-handed grip (-0.77 .. +0.36;
        //    the last 0.06m tucks inside the shifted guard tube starting at +0.30,
        //    so the wrap meets the guard with no gap)
        int gripRings = 7;
        float[] gripZ = new float[gripRings];
        float[] gripRx = new float[gripRings];
        float[] gripRy = new float[gripRings];
        float[] gripTwist = new float[gripRings];
        float[] gripAo = new float[gripRings];
        float gripStart = pommelZ + 0.28f;
        float gripEnd = guardZ - 0.07f; // +0.36 (past the guard start at +0.30)
        for (int i = 0; i < gripRings; i++) {
            float t = i / (float) (gripRings - 1);
            gripZ[i] = gripStart + (gripEnd - gripStart) * t;
            float swell = 1.0f + 0.12f * (float) Math.sin(t * Math.PI);
            gripRx[i] = (0.066f + 0.008f * t) * swell;
            gripRy[i] = (0.072f + 0.008f * t) * swell;
            gripTwist[i] = t * 1.65f; // spiral wire wrap twist
            gripAo[i] = 0.84f + 0.14f * (float) Math.sin(t * Math.PI);
        }
        addLoftedTubeZ(
                armor,
                8,
                gripZ, gripRx, gripRy, gripTwist, gripAo,
                false, false,
                AshvaldTextures.UV_SWORD_HILT, IRON_MID, false, -1.0f);

        // 3. Sweeping twin-wing gothic crossguard (+0.30 .. +0.62) + twin fuller langets on the blade root
        addLoftedTubeZ(
                armor,
                8,
                new float[] {0.30f, 0.38f, 0.46f, 0.54f, 0.62f},
                new float[] {0.20f, 0.28f, 0.30f, 0.28f, 0.20f},
                new float[] {0.10f, 0.125f, 0.135f, 0.125f, 0.10f},
                new float[] {0.0f, 0.0f, 0.0f, 0.0f, 0.0f},
                new float[] {0.86f, 0.96f, 1.02f, 0.98f, 0.88f},
                true, true,
                AshvaldTextures.UV_GOLD_TRIM, BRASS_MID, false, -1.0f);

        // Molten emblem core glowing through the crossguard centre (+/-Y faces)
        addLoftedTubeZ(
                emissive,
                8,
                new float[] {0.38f, 0.46f, 0.54f},
                new float[] {0.10f, 0.13f, 0.10f},
                new float[] {0.148f, 0.152f, 0.148f},
                new float[] {0.0f, 0.0f, 0.0f},
                new float[] {1.0f, 1.0f, 1.0f},
                false, false,
                AshvaldTextures.UV_CHEST_CORE, WHITE, true, -1.0f);

        // Broad flat-forged gothic crossguard wings (reaching +/- 0.84m, heavy architectural
        // silhouette with zero spindly curved prongs; keeps |y| <= 0.105 across the ricasso).
        for (int side = -1; side <= 1; side += 2) {
            // Massive forged dark-iron main crossguard arm (z~0.34..0.58, |y| <= 0.095)
            addCurvedHorn(
                    armor,
                    side * 0.06f, 0.0f, 0.46f,
                    side * 0.38f, 0.0f, 0.47f,
                    side * 0.72f, 0.0f, 0.50f,
                    0.095f, 0.135f, 8, 4,
                    AshvaldTextures.UV_BLACK_IRON, IRON_LIGHT);
            // Broad beveled antique-gold shoulder flange welded flush onto the crossguard arm
            addCurvedHorn(
                    armor,
                    side * 0.14f, 0.0f, 0.46f,
                    side * 0.34f, 0.0f, 0.49f,
                    side * 0.52f, 0.0f, 0.52f,
                    0.098f, 0.115f, 6, 3,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
            // Sturdy forged gold gothic finial wing flaring outward at each quillon end
            addCurvedHorn(
                    armor,
                    side * 0.58f, 0.0f, 0.49f,
                    side * 0.72f, 0.0f, 0.52f,
                    side * 0.84f, 0.0f, 0.58f,
                    0.082f, 0.092f, 6, 3,
                    AshvaldTextures.UV_GOLD_TRIM, BRASS_BRIGHT);
        }

        // 4. 28-segment Hollow-Ground (8-facet concave fuller cross-section) Ultra-Greatsword Blade
        //    (+0.52 .. +5.15). B-209 Lane B: blade root sits inside the guard zone (0.30..0.60) so
        //    no blade edge pokes above the crossguard, and battle wear lives in the texture only
        //    (all edge notch factors stay 1.0 — no more 60cm zigzag polygon dents).
        float bladeStart = 0.52f;
        float bladeLen = tipZ - bladeStart;
        int segs = 28;

        // Precompute longitudinal half-width, ridge thickness, and battle-worn edge notch factors
        float[] hw = new float[segs + 1];
        float[] ht = new float[segs + 1];
        float[] leftNotch = new float[segs + 1];
        float[] rightNotch = new float[segs + 1];
        for (int i = 0; i <= segs; i++) {
            float t = i / (float) segs;
            // Half-width: root 0.34 -> bulge 0.38 (z~1.9) -> 0.30 at z=4.15 -> diamond tip at 5.15.
            // t_tipStart = (4.15-0.45)/4.70 = 0.787
            float halfW;
            if (t < 0.30f) {
                halfW = 0.34f + 0.04f * (t / 0.30f);
            } else if (t < 0.787f) {
                halfW = 0.38f - 0.08f * ((t - 0.30f) / 0.487f);
            } else {
                float u = (t - 0.787f) / 0.213f;
                halfW = 0.30f * (1.0f - u) + 0.004f * u;
            }
            hw[i] = Math.max(0.004f, halfW);
            float thickTaper = t < 0.787f ? 1.0f : Math.max(0.05f, 1.0f - (t - 0.787f) / 0.213f * 0.92f);
            ht[i] = Math.max(0.003f, 0.095f * thickTaper);
            leftNotch[i] = 1.0f;
            rightNotch[i] = 1.0f;
        }
        // B-209 Lane B: edge notch factors remain 1.0 everywhere (see blade header above).

        // Twin gothic langets on the ricasso (replaces the former chunky collar box, z=0.50..1.18):
        // sleek forged-iron rails with an antique-gold top tongue on the +Y and -Y faces,
        // hugging ONLY the centre fuller (|x| <= 0.105), running from inside the crossguard
        // (z=0.36) out of the guard front (z=0.62) to a pointed spear tip at z=0.78. The top
        // tongue follows the hollow-ground facet and sits proud of the fuller facet by
        // proud(z): +0.018 at the guard front, tapering to +0.0015 (flush) at the tip; the
        // side skirts bury 0.012 into the facet so no blocky lump breaks the blade silhouette
        // or chops the rune channel beyond z=0.78. Root facet: fuller y=0.095*0.46=0.0437 at
        // x=0 rising to ridge y=0.095 at |x|~=0.145. Cross-section per station (x from -hw..+hw):
        // 0:baseL 1:topEdgeL 2:topFlatL 3:topFlatR 4:topEdgeR 5:baseR (gold only on 2-3).
        {
            float[] langetZ = {0.36f, 0.62f, 0.715f, 0.78f};
            float[] langetHalfW = {0.105f, 0.105f, 0.068f, 0.004f};
            float[] langetProud = {0.018f, 0.018f, 0.010f, 0.0015f};
            int langetStations = langetZ.length;
            for (int sideY = -1; sideY <= 1; sideY += 2) {
                float[][] lx = new float[langetStations][6];
                float[][] ly = new float[langetStations][6];
                for (int st = 0; st < langetStations; st++) {
                    float hwL = langetHalfW[st];
                    float flatHalf = hwL * 0.45f;
                    float proud = langetProud[st];
                    float facetEdge = 0.0437f + (hwL / 0.145f) * (0.095f - 0.0437f);
                    float facetFlat = 0.0437f + (flatHalf / 0.145f) * (0.095f - 0.0437f);
                    float topEdge = sideY * (facetEdge + proud);
                    float topFlat = sideY * (facetFlat + proud);
                    float baseEdge = sideY * (facetEdge - 0.012f);
                    lx[st][0] = -hwL; ly[st][0] = baseEdge;
                    lx[st][1] = -hwL; ly[st][1] = topEdge;
                    lx[st][2] = -flatHalf; ly[st][2] = topFlat;
                    lx[st][3] = flatHalf; ly[st][3] = topFlat;
                    lx[st][4] = hwL; ly[st][4] = topEdge;
                    lx[st][5] = hwL; ly[st][5] = baseEdge;
                }
                for (int st = 0; st < langetStations - 1; st++) {
                    float vLong0 = st / (float) (langetStations - 1);
                    float vLong1 = (st + 1) / (float) (langetStations - 1);
                    for (int c = 0; c < 5; c++) {
                        boolean goldTop = c == 2;
                        UvRect uv = goldTop ? AshvaldTextures.UV_GOLD_TRIM : AshvaldTextures.UV_BLACK_IRON;
                        int tint = goldTop ? BRASS_MID : IRON_DARK;
                        float hintX = c == 0 ? -1.0f : (c == 4 ? 1.0f : (c == 1 ? -0.35f : (c == 3 ? 0.35f : 0.0f)));
                        float u0 = uv.lerpU(c / 5.0f);
                        float u1 = uv.lerpU((c + 1) / 5.0f);
                        addOrientedQuad(
                                armor,
                                lx[st][c], ly[st][c], langetZ[st], u0, uv.lerpV(vLong0),
                                lx[st][c + 1], ly[st][c + 1], langetZ[st], u1, uv.lerpV(vLong0),
                                lx[st + 1][c + 1], ly[st + 1][c + 1], langetZ[st + 1], u1, uv.lerpV(vLong1),
                                lx[st + 1][c], ly[st + 1][c], langetZ[st + 1], u0, uv.lerpV(vLong1),
                                hintX, (float) sideY, 0.0f,
                                tint, false, -1.0f);
                    }
                }
                // Pointed tip cap at the final station: top strip (1-2-3-4) + skirt (4-5-0-1), facing +Z.
                int tip = langetStations - 1;
                UvRect tipUv = AshvaldTextures.UV_BLACK_IRON;
                addOrientedQuad(
                        armor,
                        lx[tip][1], ly[tip][1], langetZ[tip], tipUv.lerpU(0.2f), tipUv.lerpV(1.0f),
                        lx[tip][2], ly[tip][2], langetZ[tip], tipUv.lerpU(0.4f), tipUv.lerpV(1.0f),
                        lx[tip][3], ly[tip][3], langetZ[tip], tipUv.lerpU(0.6f), tipUv.lerpV(1.0f),
                        lx[tip][4], ly[tip][4], langetZ[tip], tipUv.lerpU(0.8f), tipUv.lerpV(1.0f),
                        0.0f, 0.0f, 1.0f, IRON_DARK, false, -1.0f);
                addOrientedQuad(
                        armor,
                        lx[tip][4], ly[tip][4], langetZ[tip], tipUv.lerpU(0.8f), tipUv.lerpV(1.0f),
                        lx[tip][5], ly[tip][5], langetZ[tip], tipUv.lerpU(1.0f), tipUv.lerpV(1.0f),
                        lx[tip][0], ly[tip][0], langetZ[tip], tipUv.lerpU(0.0f), tipUv.lerpV(1.0f),
                        lx[tip][1], ly[tip][1], langetZ[tip], tipUv.lerpU(0.2f), tipUv.lerpV(1.0f),
                        0.0f, 0.0f, 1.0f, IRON_DARK, false, -1.0f);
            }
        }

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

        // B-209 Lane B: ONE shared smooth outward offset per cross-section vertex (0.005m
        // radial/thickness expansion), precomputed per ring so the emissive overlay forms a
        // watertight continuous glowing sleeve. The old per-facet 0.012m shifts split the
        // 8 facets into z-clipped sawtooth gaps.
        float[][] emOffX = new float[segs + 1][8];
        float[][] emOffY = new float[segs + 1][8];
        for (int i = 0; i <= segs; i++) {
            float[] ringX = bladeRingX(hw[i], leftNotch[i], rightNotch[i]);
            float[] ringY = bladeRingY(ht[i]);
            for (int v = 0; v < 8; v++) {
                if (ringY[v] == 0.0f) {
                    // Cutting-edge vertices: pure X expansion
                    emOffX[i][v] = Math.signum(ringX[v]) * 0.005f;
                    emOffY[i][v] = 0.0f;
                } else if (ringX[v] == 0.0f) {
                    // Fuller-centre vertices: pure thickness (Y) expansion
                    emOffX[i][v] = 0.0f;
                    emOffY[i][v] = Math.signum(ringY[v]) * 0.005f;
                } else {
                    // Ridge vertices: mostly thickness, slight radial component
                    emOffX[i][v] = Math.signum(ringX[v]) * 0.0022f;
                    emOffY[i][v] = Math.signum(ringY[v]) * 0.005f;
                }
            }
        }

        for (int i = 0; i < segs; i++) {
            float t0 = i / (float) segs;
            float t1 = (i + 1) / (float) segs;
            float z0 = bladeStart + bladeLen * t0;
            float z1 = bladeStart + bladeLen * t1;
            float midT = (t0 + t1) * 0.5f;
            // UV axes swapped (Lane V3 coordinated): blade length t0/t1 -> U
            // (512px along length = 2x longitudinal rune resolution), cross-section -> V.
            float u0 = bladeUv.lerpU(t0);
            float u1 = bladeUv.lerpU(t1);

            float[] xA = bladeRingX(hw[i], leftNotch[i], rightNotch[i]);
            float[] yA = bladeRingY(ht[i]);
            float[] xB = bladeRingX(hw[i + 1], leftNotch[i + 1], rightNotch[i + 1]);
            float[] yB = bladeRingY(ht[i + 1]);

            for (int f = 0; f < 8; f++) {
                int fn = (f + 1) & 7;
                float v0 = bladeUv.lerpV(uProfile[f]);
                float v1 = bladeUv.lerpV(uProfile[fn]);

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
                        xB[f], yB[f], z1, u1, v0,
                        xB[fn], yB[fn], z1, u1, v1,
                        xA[fn], yA[fn], z0, u0, v1,
                        outX, outY, 0.0f,
                        quadColor, false, -1.0f); // bladeSpanT is emissive-only per V2 contract

                // Progressive glowing runic fuller + continuous incandescent cutting edges on all 8 facets
                // (blade flats are 100% transparent alpha=0 in UV_SWORD_BLADE emissive so forged steel shows through)
                // B-209 Lane B: per-vertex shared offsets (emOffX/Y) keep the sleeve watertight.
                addOrientedQuad(
                        emissive,
                        xA[f] + emOffX[i][f], yA[f] + emOffY[i][f], z0, u0, v0,
                        xB[f] + emOffX[i + 1][f], yB[f] + emOffY[i + 1][f], z1, u1, v0,
                        xB[fn] + emOffX[i + 1][fn], yB[fn] + emOffY[i + 1][fn], z1, u1, v1,
                        xA[fn] + emOffX[i][fn], yA[fn] + emOffY[i][fn], z0, u0, v1,
                        outX, outY, 0.0f,
                        WHITE, true, midT);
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
        // 12x3 grid (was 6x2): resolves the deep pleats in capeWaveZ so fold normals tilt
        // and catch the key light instead of shading as one flat board.
        int cols = 12;
        int rows = 3;
        float segVStart = segIndex * 0.25f;
        float segVEnd = tatteredHem ? 0.94f : (segIndex + 1) * 0.25f;

        // Cut the tatters from the same continuous cloth. Separate strips starting
        // below the alpha-cut hem used to float like detached shards.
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

                // Concave drape + deep organic pleat wave (see capeWaveZ)
                float z00 = capeWaveZ(f0, segIndex + ry0);
                float z10 = capeWaveZ(f1, segIndex + ry0);
                float z01 = capeWaveZ(f0, segIndex + ry1);
                float z11 = capeWaveZ(f1, segIndex + ry1);

                // Scalloped hem undulation on the last segment only (grows toward the bottom row)
                float drop00 = 0.0f, drop10 = 0.0f, drop01 = 0.0f, drop11 = 0.0f;
                if (tatteredHem) {
                    drop00 = hemDrop(f0, ry0);
                    drop10 = hemDrop(f1, ry0);
                    drop01 = hemDrop(f0, ry1);
                    drop11 = hemDrop(f1, ry1);
                }

                // Baked fold AO matched to capeWaveZ: pleat crests (sin=-1, protruding -Z) stay
                // bright, recesses between folds darken; the contrast grows toward the hem.
                float midF = (f0 + f1) * 0.5f;
                float midCum = segIndex + (ry0 + ry1) * 0.5f;
                float foldDepth = Math.min(1.0f, midCum * 0.25f);
                float crest = 0.5f - 0.5f * (float) Math.sin(midF * Math.PI * 6.0f + midCum * 0.85f);
                float fineCrest = 0.5f - 0.5f * (float) Math.sin(midF * Math.PI * 11.0f - midCum * 1.3f);
                float pleatShade = (0.64f + 0.50f * crest * (0.45f + 0.55f * foldDepth)) * (0.90f + 0.18f * fineCrest);
                int outerTint = shadeArgb(CAPE_TINT, pleatShade);
                int innerTint = shadeArgb(CAPE_LINING, pleatShade * 0.88f);

                // Outer back face (-Z)
                addOrientedQuad(
                        armor,
                        x00, y0 + drop00, z00, u0, v0,
                        x10, y0 + drop10, z10, u1, v0,
                        x11, y1 + drop11, z11, u1, v1,
                        x01, y1 + drop01, z01, u0, v1,
                        0.0f, 0.0f, -1.0f, outerTint, false, -1.0f);
                // Inner lining face (+Z)
                addOrientedQuad(
                        armor,
                        x00, y0 + drop00, z00 + 0.014f, u0, v0,
                        x01, y1 + drop01, z01 + 0.014f, u0, v1,
                        x11, y1 + drop11, z11 + 0.014f, u1, v1,
                        x10, y0 + drop10, z10 + 0.014f, u1, v0,
                        0.0f, 0.0f, 1.0f, innerTint, false, -1.0f);

                // Singed glowing hem on lower row of CAPE_3 (follows the scalloped hem)
                if (tatteredHem) {
                    addOrientedQuad(
                            emissive,
                            x00, y0 + drop00, z00 - 0.010f, u0, v0,
                            x10, y0 + drop10, z10 - 0.010f, u1, v0,
                            x11, y1 + drop11, z11 - 0.010f, u1, v1,
                            x01, y1 + drop01, z01 - 0.010f, u0, v1,
                            0.0f, 0.0f, -1.0f, WHITE, true, -1.0f);
                }
            }
        }

        // B-209 Lane B: sculpted draped shoulder-mantle cowl over the top of CAPE_0
        // (y = +0.05..-0.14), hugging the cape wave 0.030m behind its outer surface and
        // wrapping the back clasp so the cape top edge no longer ends like a cut board.
        if (segIndex == 0) {
            int cowlCols = 7;
            float[] cowlYs = {0.05f, -0.04f, -0.14f};
            float[][] cowlX = new float[cowlYs.length][cowlCols + 1];
            float[][] cowlZ = new float[cowlYs.length][cowlCols + 1];
            for (int r = 0; r < cowlYs.length; r++) {
                float cy = cowlYs[r];
                float hwRow = cy > 0.0f ? 0.60f : topHalfW + (botHalfW - topHalfW) * (-cy / length);
                float phase = cy > 0.0f ? -0.07f : (-cy / length);
                for (int c = 0; c <= cowlCols; c++) {
                    float f = c / (float) cowlCols;
                    cowlX[r][c] = -hwRow + 2.0f * hwRow * f;
                    cowlZ[r][c] = capeWaveZ(f, phase) - 0.030f;
                }
            }
            for (int r = 0; r < cowlYs.length - 1; r++) {
                for (int c = 0; c < cowlCols; c++) {
                    float f0 = c / (float) cowlCols;
                    float f1 = (c + 1) / (float) cowlCols;
                    float u0 = uv.lerpU(f0);
                    float u1 = uv.lerpU(f1);
                    float v0 = uv.lerpV(0.02f + r * 0.08f);
                    float v1 = uv.lerpV(0.10f + r * 0.08f);
                    int tint = shadeArgb(CAPE_TINT, 0.82f);
                    int liningTint = shadeArgb(CAPE_LINING, 0.74f);
                    // Outer back face (-Z)
                    addOrientedQuad(armor,
                            cowlX[r][c], cowlYs[r], cowlZ[r][c], u0, v0,
                            cowlX[r][c + 1], cowlYs[r], cowlZ[r][c + 1], u1, v0,
                            cowlX[r + 1][c + 1], cowlYs[r + 1], cowlZ[r + 1][c + 1], u1, v1,
                            cowlX[r + 1][c], cowlYs[r + 1], cowlZ[r + 1][c], u0, v1,
                            0.0f, 0.0f, -1.0f, tint, false, -1.0f);
                    // Inner lining face (+Z)
                    addOrientedQuad(armor,
                            cowlX[r][c], cowlYs[r], cowlZ[r][c] + 0.014f, u0, v0,
                            cowlX[r + 1][c], cowlYs[r + 1], cowlZ[r + 1][c] + 0.014f, u0, v1,
                            cowlX[r + 1][c + 1], cowlYs[r + 1], cowlZ[r + 1][c + 1] + 0.014f, u1, v1,
                            cowlX[r][c + 1], cowlYs[r], cowlZ[r][c + 1] + 0.014f, u1, v0,
                            0.0f, 0.0f, 1.0f, liningTint, false, -1.0f);
                }
            }
            // Brass trim rib along the cowl top edge
            addCurvedRib(armor,
                    -0.60f, 0.052f, capeWaveZ(0.0f, -0.07f) - 0.032f,
                    0.0f, 0.062f, capeWaveZ(0.5f, -0.07f) - 0.040f,
                    0.60f, 0.052f, capeWaveZ(1.0f, -0.07f) - 0.032f,
                    0.016f, 0.014f, 2, AshvaldTextures.UV_GOLD_TRIM, BRASS_MID);
        }
    }

    private static float hemDrop(float across, float depth) {
        float center = (float) Math.sin(across * Math.PI);
        float scallop = 0.5f - 0.5f * (float) Math.cos(across * Math.PI * 10.0 + 0.6);
        return -depth * depth * (0.08f + center * 0.11f + scallop * 0.22f);
    }

    /**
     * Deep heavy-cloth drape for the cape (5.4). {@code segPhase} is the cumulative segment
     * depth 0..4 across CAPE_0..CAPE_3, so pleats stay continuous over segment joints while
     * their amplitude grows downward: shallow at the shoulders, ~0.10m folds at the hem.
     * Three full pleat waves span the width (matching the 12-column grid and the fold
     * shading baked into {@code sampleCapeCloth}), the centre bows backward, both edges
     * curl forward around the body, and the whole hem trails backward.
     */
    private static float capeWaveZ(float f, float segPhase) {
        float depth = Math.min(1.0f, Math.max(0.0f, segPhase * 0.25f));
        float arch = -(0.045f + 0.085f * depth) * (float) Math.pow(Math.sin(f * Math.PI), 0.9);
        float amp = 0.020f + 0.075f * depth * depth;
        float pleat = amp * (float) Math.sin(f * Math.PI * 6.0f + segPhase * 0.85f);
        float fine = 0.35f * amp * (float) Math.sin(f * Math.PI * 11.0f - segPhase * 1.3f);
        // B-209 Lane B: richer organic ripple harmonic so folds modulate smoothly
        // along the drape instead of repeating one sine.
        float ripple = 0.16f * amp * (float) Math.sin(f * Math.PI * 17.0f - segPhase * 2.1f + 0.8f);
        float edge = Math.abs(f - 0.5f) * 2.0f;
        float curl = 0.13f * edge * edge * edge * (0.04f + 0.96f * depth * depth);
        float drift = -0.022f * segPhase;
        return arch + pleat + fine + ripple + curl + drift;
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

    /** Faceted 10-sided joint sphere (chainmail ball) sealing elbow/knee/hip/shoulder/wrist gaps. */
    private static void addJointSphere(
            List<Quad> out, float cx, float cy, float cz, float r, UvRect uv, int baseArgb) {
        float[] fr = {0.02f, 0.62f, 1.0f, 0.62f, 0.02f};
        float[] fy = {-1.0f, -0.62f, 0.0f, 0.62f, 1.0f};
        RingProfile[] rings = new RingProfile[5];
        for (int i = 0; i < 5; i++) {
            float rr = Math.max(MIN_CAP_RADIUS, r * fr[i]);
            rings[i] = new RingProfile(cx, cy + r * fy[i], cz, rr, rr, 0.72f + 0.10f * fr[i]);
        }
        addLoftedRingStrip(out, 8, rings, true, true, uv, baseArgb, false, -1.0f);
    }

    /**
     * Convex emissive amber furnace dome (5.4): elliptical polar grid centred at (0, 0.33),
     * rim z=0.50 bulging to z=0.585 at the heart. Polar UV maps the UV_CHEST_CORE furnace
     * circle (centre 0.50/0.48, glow radius ~=0.42 UV) onto the dome, so the rim samples the
     * transparent fringe and the amber panes stay inside the cage frame. Front and back faces
     * are both emitted so the dome reads solid from oblique angles.
     */
    private static void addFurnaceDome(List<Quad> out) {
        UvRect uv = AshvaldTextures.UV_CHEST_CORE;
        int segs = 12;
        int rings = 5;
        float cx = 0.0f;
        float cy = 0.33f;
        float rx = 0.235f;
        float ry = 0.185f;
        float rimZ = 0.50f;
        float bulge = 0.085f;
        float centerZ = rimZ + bulge;
        float[][] px = new float[rings][segs];
        float[][] py = new float[rings][segs];
        float[][] pz = new float[rings][segs];
        float[][] pu = new float[rings][segs];
        float[][] pv = new float[rings][segs];
        for (int k = 0; k < rings; k++) {
            float fr = (k + 1) / (float) rings;
            float z = rimZ + bulge * (float) Math.pow(Math.max(0.0f, 1.0f - fr * fr), 1.15);
            for (int s = 0; s < segs; s++) {
                float ang = (s / (float) segs) * TWO_PI;
                float nx = (float) Math.cos(ang) * fr;
                float ny = (float) Math.sin(ang) * fr;
                px[k][s] = cx + nx * rx;
                py[k][s] = cy + ny * ry;
                pz[k][s] = z;
                pu[k][s] = uv.lerpU(0.5f + nx * 0.44f);
                pv[k][s] = uv.lerpV(0.48f + ny * 0.44f);
            }
        }
        float uC = uv.lerpU(0.5f);
        float vC = uv.lerpV(0.48f);
        for (int s = 0; s < segs; s++) {
            int sn = (s + 1) % segs;
            float hintX = (px[0][s] - cx) * 0.5f;
            float hintY = (py[0][s] - cy) * 0.5f;
            // Centre fan (front, CCW seen from +Z)
            addOrientedQuad(out,
                    cx, cy, centerZ, uC, vC,
                    px[0][s], py[0][s], pz[0][s], pu[0][s], pv[0][s],
                    px[0][sn], py[0][sn], pz[0][sn], pu[0][sn], pv[0][sn],
                    cx, cy, centerZ, uC, vC,
                    hintX, hintY, 1.0f, WHITE, true, -1.0f);
            // Centre fan (back)
            addOrientedQuad(out,
                    cx, cy, centerZ - 0.016f, uC, vC,
                    px[0][sn], py[0][sn], pz[0][s] - 0.016f, pu[0][sn], pv[0][sn],
                    px[0][s], py[0][s], pz[0][s] - 0.016f, pu[0][s], pv[0][s],
                    cx, cy, centerZ - 0.016f, uC, vC,
                    -hintX, -hintY, -1.0f, WHITE, true, -1.0f);
            for (int k = 0; k < rings - 1; k++) {
                int ko = k + 1;
                float midX = (px[k][s] + px[ko][s]) * 0.5f;
                float midY = (py[k][s] + py[ko][s]) * 0.5f;
                float hx = (midX - cx) / rx * 0.7f;
                float hy = (midY - cy) / ry * 0.7f;
                // Ring band (front)
                addOrientedQuad(out,
                        px[k][s], py[k][s], pz[k][s], pu[k][s], pv[k][s],
                        px[ko][s], py[ko][s], pz[ko][s], pu[ko][s], pv[ko][s],
                        px[ko][sn], py[ko][sn], pz[ko][sn], pu[ko][sn], pv[ko][sn],
                        px[k][sn], py[k][sn], pz[k][sn], pu[k][sn], pv[k][sn],
                        hx, hy, 1.0f, WHITE, true, -1.0f);
                // Ring band (back, offset -0.016 in z so front/back never z-fight)
                addOrientedQuad(out,
                        px[k][s], py[k][s], pz[k][s] - 0.016f, pu[k][s], pv[k][s],
                        px[k][sn], py[k][sn], pz[k][sn] - 0.016f, pu[k][sn], pv[k][sn],
                        px[ko][sn], py[ko][sn], pz[ko][sn] - 0.016f, pu[ko][sn], pv[ko][sn],
                        px[ko][s], py[ko][s], pz[ko][s] - 0.016f, pu[ko][s], pv[ko][s],
                        -hx, -hy, -1.0f, WHITE, true, -1.0f);
            }
        }
    }

    /**
     * Elliptical furnace housing (5.4): a 12-sided black-iron side wall sunk into the chest
     * front (back ring z=0.375, inside the loft) flaring to the front rim (z=0.505), plus a
     * flat annulus face plate from the rim in to the dome edge. Angular UV keeps the forged
     * plate texture readable on both bands.
     */
    private static void addFurnaceHousing(List<Quad> out) {
        UvRect uv = AshvaldTextures.UV_BLACK_IRON;
        int segs = 12;
        float cx = 0.0f;
        float cy = 0.33f;
        float[][] ringRx = {{0.292f, 0.301f, 0.289f}, {0.232f, 0.239f, 0.230f}};
        float[] ringZ = {0.375f, 0.455f, 0.505f};
        float[] ringAo = {0.60f, 0.88f, 1.0f};
        float[][] px = new float[3][segs];
        float[][] py = new float[3][segs];
        for (int r = 0; r < 3; r++) {
            for (int s = 0; s < segs; s++) {
                float ang = (s / (float) segs) * TWO_PI;
                px[r][s] = cx + (float) Math.cos(ang) * ringRx[0][r];
                py[r][s] = cy + (float) Math.sin(ang) * ringRx[1][r];
            }
        }
        for (int r = 0; r < 2; r++) {
            float ao = (ringAo[r] + ringAo[r + 1]) * 0.5f;
            int argb = shadeArgb(IRON_MID, ao);
            float v0 = uv.lerpV(0.92f - r * 0.35f);
            float v1 = uv.lerpV(0.92f - (r + 1) * 0.35f);
            for (int s = 0; s < segs; s++) {
                int sn = (s + 1) % segs;
                float angM = ((s + 0.5f) / segs) * TWO_PI;
                float u0 = uv.lerpU(s / (float) segs);
                float u1 = uv.lerpU((s + 1) / (float) segs);
                addOrientedQuad(out,
                        px[r][s], py[r][s], ringZ[r], u0, v0,
                        px[r][sn], py[r][sn], ringZ[r], u1, v0,
                        px[r + 1][sn], py[r + 1][sn], ringZ[r + 1], u1, v1,
                        px[r + 1][s], py[r + 1][s], ringZ[r + 1], u0, v1,
                        (float) Math.cos(angM), (float) Math.sin(angM), 0.15f,
                        argb, false, -1.0f);
            }
        }
        // Annulus face plate: outer rim (front ring) in to the dome rim, slight backward slope
        float innerRx = 0.242f;
        float innerRy = 0.192f;
        int annArg = shadeArgb(IRON_MID, 0.96f);
        for (int s = 0; s < segs; s++) {
            int sn = (s + 1) % segs;
            float a0 = (s / (float) segs) * TWO_PI;
            float a1 = ((s + 1) / (float) segs) * TWO_PI;
            float ox0 = cx + (float) Math.cos(a0) * ringRx[0][2];
            float oy0 = cy + (float) Math.sin(a0) * ringRx[1][2];
            float ox1 = cx + (float) Math.cos(a1) * ringRx[0][2];
            float oy1 = cy + (float) Math.sin(a1) * ringRx[1][2];
            float ix0 = cx + (float) Math.cos(a0) * innerRx;
            float iy0 = cy + (float) Math.sin(a0) * innerRy;
            float ix1 = cx + (float) Math.cos(a1) * innerRx;
            float iy1 = cy + (float) Math.sin(a1) * innerRy;
            float u0 = uv.lerpU(s / (float) segs);
            float u1 = uv.lerpU((s + 1) / (float) segs);
            addOrientedQuad(out,
                    ox0, oy0, ringZ[2], u0, uv.lerpV(0.55f),
                    ox1, oy1, ringZ[2], u1, uv.lerpV(0.55f),
                    ix1, iy1, 0.498f, u1, uv.lerpV(0.25f),
                    ix0, iy0, 0.498f, u0, uv.lerpV(0.25f),
                    0.0f, 0.0f, 1.0f, annArg, false, -1.0f);
        }
    }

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
        addLoftedTubeZAt(
                out, 0.0f, 0.0f, sides, zs, rxs, rys, twistRads, aos,
                capBack, capFront, uv, baseArgb, emissive, bladeSpanT);
    }

    private static void addLoftedTubeZAt(
            List<Quad> out,
            float cx,
            float cy,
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
                px[r][s] = cx + (float) Math.cos(ang) * rxs[r];
                py[r][s] = cy + (float) Math.sin(ang) * rys[r];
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
                float outX = (px[r][s] + px[r][sn] + px[r + 1][s] + px[r + 1][sn]) * 0.25f - cx;
                float outY = (py[r][s] + py[r][sn] + py[r + 1][s] + py[r + 1][sn]) * 0.25f - cy;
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
                        cx + (float) Math.cos(ang1) * MIN_CAP_RADIUS, cy + (float) Math.sin(ang1) * MIN_CAP_RADIUS, zs[0], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        cx + (float) Math.cos(ang0) * MIN_CAP_RADIUS, cy + (float) Math.sin(ang0) * MIN_CAP_RADIUS, zs[0], uv.lerpU(0.5f), uv.lerpV(0.5f),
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
                        cx + (float) Math.cos(ang0) * MIN_CAP_RADIUS, cy + (float) Math.sin(ang0) * MIN_CAP_RADIUS, zs[last], uv.lerpU(0.5f), uv.lerpV(0.5f),
                        cx + (float) Math.cos(ang1) * MIN_CAP_RADIUS, cy + (float) Math.sin(ang1) * MIN_CAP_RADIUS, zs[last], uv.lerpU(0.5f), uv.lerpV(0.5f),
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
