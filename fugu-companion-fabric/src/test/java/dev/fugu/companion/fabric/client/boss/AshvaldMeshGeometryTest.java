package dev.fugu.companion.fabric.client.boss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.BoneMesh;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.Quad;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AshvaldMeshGeometryTest {

    @Test
    void allNonRootBonesHaveNonEmptyMeshesWithFiniteVerticesAndOutwardCcwWinding() {
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        assertEquals(BoneId.values().length, meshes.size());
        assertTrue(
                AshvaldMeshGeometry.totalArmorQuads() >= 1500,
                "expected high-detail gothic armor quads (>= 1500), got " + AshvaldMeshGeometry.totalArmorQuads());
        assertTrue(
                AshvaldMeshGeometry.totalEmissiveQuads() >= 150,
                "expected rich emissive mask/core/pauldron/blade/cape quads (>= 150), got "
                        + AshvaldMeshGeometry.totalEmissiveQuads());
        int totalQuads = AshvaldMeshGeometry.totalArmorQuads() + AshvaldMeshGeometry.totalEmissiveQuads();
        assertTrue(
                totalQuads <= 6400,
                "expected lightweight 144fps baked mesh budget (<= 6400 quads), got " + totalQuads);

        for (BoneId id : BoneId.values()) {
            BoneMesh mesh = meshes.get(id);
            assertNotNull(mesh, "missing BoneMesh for " + id);
            if (id == BoneId.ROOT) {
                continue;
            }
            assertFalse(mesh.armorQuads().isEmpty(), "armorQuads empty for bone " + id);
            validateQuads(id.name() + ".armor", mesh.armorQuads());
            validateQuads(id.name() + ".emissive", mesh.emissiveQuads());
        }

        List<Quad> rock = AshvaldMeshGeometry.rockDebrisMesh();
        assertFalse(rock.isEmpty(), "rockDebrisMesh must not be empty");
        validateQuads("rockDebris", rock);

        // Verify waist loincloth banners on PELVIS have both front (+Z) and back (-Z) emissive/armor faces
        BoneMesh pelvis = meshes.get(BoneId.PELVIS);
        assertNotNull(pelvis);
        boolean hasFrontCloth = pelvis.emissiveQuads().stream().anyMatch(q -> q.nz() > 0.5f);
        boolean hasBackCloth = pelvis.emissiveQuads().stream().anyMatch(q -> q.nz() < -0.5f);
        assertTrue(hasFrontCloth, "PELVIS waist cloth must have +Z front face");
        assertTrue(hasBackCloth, "PELVIS waist cloth must have -Z back face to prevent backface culling");
        boolean hasFrontArmorCloth = pelvis.armorQuads().stream().anyMatch(q -> q.nz() > 0.5f);
        boolean hasBackArmorCloth = pelvis.armorQuads().stream().anyMatch(q -> q.nz() < -0.5f);
        assertTrue(hasFrontArmorCloth, "PELVIS armor waist banners must have +Z front face");
        assertTrue(hasBackArmorCloth, "PELVIS armor waist banners must have -Z back face");
    }

    @Test
    void greatswordSpanMatchesSkeletonMathAndHasProgressiveBladeWaveParams() {
        BoneMesh sword = AshvaldMeshGeometry.meshFor(BoneId.GREATSWORD);
        assertNotNull(sword);
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        int bladeEmissiveCount = 0;
        for (Quad q : sword.armorQuads()) {
            minZ = Math.min(minZ, Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3())));
            maxZ = Math.max(maxZ, Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
        }
        for (Quad q : sword.emissiveQuads()) {
            if (q.bladeSpanT() >= 0.0f && q.bladeSpanT() <= 1.0f) {
                bladeEmissiveCount++;
            }
        }
        assertTrue(minZ <= -1.05f + 0.05f, "pommel Z too short: " + minZ);
        assertTrue(maxZ >= 5.15f - 0.05f, "tip Z too short: " + maxZ);
        assertTrue(
                Math.abs((maxZ - minZ) - 6.20f) < 0.08f,
                "greatsword total length must be 6.20m, got " + (maxZ - minZ));
        float minSpanT = Float.POSITIVE_INFINITY;
        float maxSpanT = Float.NEGATIVE_INFINITY;
        for (Quad q : sword.emissiveQuads()) {
            if (q.bladeSpanT() >= 0.0f) {
                minSpanT = Math.min(minSpanT, q.bladeSpanT());
                maxSpanT = Math.max(maxSpanT, q.bladeSpanT());
            }
        }
        assertTrue(minSpanT <= 0.06f, "bladeSpanT must start near 0 at grip, got " + minSpanT);
        assertTrue(maxSpanT >= 0.94f, "bladeSpanT must reach near 1 at tip, got " + maxSpanT);
        assertTrue(
                bladeEmissiveCount >= 32,
                "expected 16-segment hollow-ground progressive emissive blade quads (>= 32), got "
                        + bladeEmissiveCount);
    }

    @Test
    void headEmissiveEyesSitInFrontOfEyeArmor() {
        BoneMesh head = AshvaldMeshGeometry.meshFor(BoneId.HEAD);
        assertNotNull(head);
        float maxEmissiveZ = Float.NEGATIVE_INFINITY;
        for (Quad q : head.emissiveQuads()) {
            maxEmissiveZ = Math.max(maxEmissiveZ,
                    Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
        }
        assertTrue(maxEmissiveZ >= 0.30f, "HEAD emissive maxZ must be >= 0.30, got " + maxEmissiveZ);
        // Armor front surface near the eye band (y in [-0.02, 0.20], near centre/front)
        float eyeArmorMaxZ = Float.NEGATIVE_INFINITY;
        for (Quad q : head.armorQuads()) {
            float cy = (q.y0() + q.y1() + q.y2() + q.y3()) * 0.25f;
            float cx = (q.x0() + q.x1() + q.x2() + q.x3()) * 0.25f;
            // Eye band at the actual eye positions (excludes the central nasal keel strip)
            if (cy >= -0.02f && cy <= 0.20f && Math.abs(cx) >= 0.025f && Math.abs(cx) <= 0.16f) {
                eyeArmorMaxZ = Math.max(eyeArmorMaxZ,
                        Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
            }
        }
        assertTrue(eyeArmorMaxZ > 0.20f, "expected eye-band armor front, got " + eyeArmorMaxZ);
        assertTrue(maxEmissiveZ > eyeArmorMaxZ,
                "HEAD emissive eyes must be in FRONT of eye armor: emissiveZ=" + maxEmissiveZ
                        + " armorZ=" + eyeArmorMaxZ);
    }

    @Test
    void chestCoreEmissiveFacesFront() {
        BoneMesh chest = AshvaldMeshGeometry.meshFor(BoneId.SPINE_UPPER);
        assertNotNull(chest);
        boolean found = chest.emissiveQuads().stream().anyMatch(q -> {
            float cz = (q.z0() + q.z1() + q.z2() + q.z3()) * 0.25f;
            float cy = (q.y0() + q.y1() + q.y2() + q.y3()) * 0.25f;
            return q.nz() > 0.5f && cz >= 0.40f && cy >= 0.10f && cy <= 0.56f;
        });
        assertTrue(found, "SPINE_UPPER chest-core emissive must face +Z at z>=0.40 (front projection)");
    }

    @Test
    void chestFurnaceDomeIsProudOfChestWithCageInFrontOfGlow() {
        BoneMesh chest = AshvaldMeshGeometry.meshFor(BoneId.SPINE_UPPER);
        assertNotNull(chest);
        // Amber dome: front-facing emissive surface bulging well past the chest loft front
        // (loft front z~=0.43..0.45) to z=0.585 at the heart, spanning the furnace mouth.
        float domeMinX = Float.POSITIVE_INFINITY;
        float domeMaxX = Float.NEGATIVE_INFINITY;
        float domeMaxZ = Float.NEGATIVE_INFINITY;
        int domeCount = 0;
        for (Quad q : chest.emissiveQuads()) {
            float cx = (q.x0() + q.x1() + q.x2() + q.x3()) * 0.25f;
            float cy = (q.y0() + q.y1() + q.y2() + q.y3()) * 0.25f;
            float cz = (q.z0() + q.z1() + q.z2() + q.z3()) * 0.25f;
            if (q.nz() > 0.5f && cz >= 0.48f && cy >= 0.12f && cy <= 0.54f && Math.abs(cx) <= 0.26f) {
                domeCount++;
                domeMinX = Math.min(domeMinX, Math.min(Math.min(q.x0(), q.x1()), Math.min(q.x2(), q.x3())));
                domeMaxX = Math.max(domeMaxX, Math.max(Math.max(q.x0(), q.x1()), Math.max(q.x2(), q.x3())));
                domeMaxZ = Math.max(domeMaxZ,
                        Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
            }
        }
        assertTrue(domeCount >= 20, "expected broad furnace dome emissive surface, got " + domeCount);
        assertTrue(domeMaxZ >= 0.56f, "furnace dome must bulge proud of the chest (z>=0.56), got " + domeMaxZ);
        assertTrue(domeMinX <= -0.20f && domeMaxX >= 0.20f,
                "furnace dome must span the furnace mouth: x " + domeMinX + ".." + domeMaxX);

        // Cage: the central vertical grate bar rides in front of the dome heart,
        // and the brass frame/annulus ring outlines the furnace mouth.
        float cageMaxZ = Float.NEGATIVE_INFINITY;
        int cageCount = 0;
        int frameCount = 0;
        for (Quad q : chest.armorQuads()) {
            float cx = (q.x0() + q.x1() + q.x2() + q.x3()) * 0.25f;
            float cy = (q.y0() + q.y1() + q.y2() + q.y3()) * 0.25f;
            float cz = (q.z0() + q.z1() + q.z2() + q.z3()) * 0.25f;
            if (Math.abs(cx) < 0.035f && Math.abs(cy - 0.33f) < 0.09f) {
                cageCount++;
                cageMaxZ = Math.max(cageMaxZ,
                        Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
            }
            boolean onFrameSide = Math.abs(cx) >= 0.20f && Math.abs(cx) <= 0.34f && Math.abs(cy - 0.33f) <= 0.26f;
            boolean onFrameTopBot = Math.abs(cy - 0.33f) >= 0.17f && Math.abs(cy - 0.33f) <= 0.28f && Math.abs(cx) <= 0.30f;
            if (cz >= 0.48f && (onFrameSide || onFrameTopBot)) {
                frameCount++;
            }
        }
        assertTrue(cageCount >= 4, "expected central cage grate bar quads, got " + cageCount);
        assertTrue(cageMaxZ >= 0.57f, "cage bar must sit in front of the dome heart (z>=0.57), got " + cageMaxZ);
        assertTrue(frameCount >= 24, "expected furnace frame/annulus ring quads, got " + frameCount);
    }

    @Test
    void capeHasDeepFoldGeometryNotFlatBoard() {
        BoneId[] hemBones = {BoneId.CAPE_2, BoneId.CAPE_3};
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        int tilted = 0;
        int total = 0;
        for (BoneId id : hemBones) {
            BoneMesh cape = AshvaldMeshGeometry.meshFor(id);
            assertNotNull(cape);
            assertTrue(cape.armorQuads().size() >= 70,
                    id + " must use the dense pleat grid (>=70 quads), got " + cape.armorQuads().size());
            for (Quad q : cape.armorQuads()) {
                total++;
                if (Math.abs(q.nx()) > 0.35f) {
                    tilted++;
                }
                minZ = Math.min(minZ, Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3())));
                maxZ = Math.max(maxZ, Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
            }
        }
        assertTrue(maxZ - minZ >= 0.26f,
                "cape pleats/edge-curl must span deep z relief (>=0.26m), got " + (maxZ - minZ));
        assertTrue(tilted * 4 >= total,
                "at least 25% of hem cape quads must have fold-tilted normals, got " + tilted + "/" + total);
    }

    @Test
    void greatswordGripOriginAndDimensionsAreUnchanged() {
        BoneMesh sword = AshvaldMeshGeometry.meshFor(BoneId.GREATSWORD);
        assertNotNull(sword);
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        float gripMaxRadial = 0.0f;
        for (Quad q : sword.armorQuads()) {
            float qMinZ = Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3()));
            float qMaxZ = Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3()));
            minZ = Math.min(minZ, qMinZ);
            maxZ = Math.max(maxZ, qMaxZ);
            // The curved gold hooks extend back into this Z range. Only the leather
            // wrap belongs to the grip tube, so identify it by its atlas tile.
            var wrap = AshvaldTextures.UV_SWORD_HILT;
            if (qMinZ >= -0.78f && qMaxZ <= 0.29f
                    && q.u0() >= wrap.u0() && q.u0() <= wrap.u1()
                    && q.v0() >= wrap.v0() && q.v0() <= wrap.v1()) {
                float[] xs = {q.x0(), q.x1(), q.x2(), q.x3()};
                float[] ys = {q.y0(), q.y1(), q.y2(), q.y3()};
                for (int i = 0; i < 4; i++) {
                    gripMaxRadial = Math.max(gripMaxRadial, (float) Math.hypot(xs[i], ys[i]));
                }
            }
        }
        assertTrue(Math.abs(minZ - (-1.05f)) < 0.02f, "pommel origin Z must stay -1.05, got " + minZ);
        assertTrue(Math.abs(maxZ - 5.15f) < 0.02f, "blade tip Z must stay 5.15, got " + maxZ);
        assertTrue(gripMaxRadial > 0.05f, "grip tube must exist in the grip zone, got " + gripMaxRadial);
        assertTrue(gripMaxRadial <= 0.10f, "grip radial extent must stay <=0.10, got " + gripMaxRadial);
    }

    @Test
    void greatswordRicassoHasNoBulkyBoxCollar() {
        BoneMesh sword = AshvaldMeshGeometry.meshFor(BoneId.GREATSWORD);
        assertNotNull(sword);
        // Blade/ricasso zone z in [0.55, 1.25]: the old collar box reached |y|~=0.14
        // (28cm thick). The hollow-ground blade ridge is y=0.095 and the new twin
        // langets stay <= ~0.099, so max|y| must stay <= 0.115 (no chunky black box).
        // Vertex-wise check is limited to |x| <= 0.40 (blade half-width <=0.38 plus
        // the old collar at 0.384) to exclude the outboard crossguard quillon tips
        // (x~=0.66, y up to 0.18 at z~=0.60), which are not part of the ricasso.
        // A second pass covers every quad lying fully inside the z range.
        float maxAbsY = 0.0f;
        int checkedVerts = 0;
        int fullyInsideQuads = 0;
        for (Quad q : sword.armorQuads()) {
            float[][] verts = {
                {q.x0(), q.y0(), q.z0()}, {q.x1(), q.y1(), q.z1()},
                {q.x2(), q.y2(), q.z2()}, {q.x3(), q.y3(), q.z3()}
            };
            boolean allInZone = true;
            for (float[] v : verts) {
                boolean inZone = v[2] >= 0.55f && v[2] <= 1.25f;
                if (!inZone) {
                    allInZone = false;
                }
                if (inZone && Math.abs(v[0]) <= 0.40f) {
                    checkedVerts++;
                    maxAbsY = Math.max(maxAbsY, Math.abs(v[1]));
                }
            }
            if (allInZone) {
                fullyInsideQuads++;
                for (float[] v : verts) {
                    maxAbsY = Math.max(maxAbsY, Math.abs(v[1]));
                }
            }
        }
        assertTrue(checkedVerts > 0, "expected GREATSWORD armor vertices in blade zone z[0.55,1.25]");
        assertTrue(fullyInsideQuads > 0, "expected GREATSWORD armor quads fully inside blade zone z[0.55,1.25]");
        assertTrue(maxAbsY <= 0.115f,
                "GREATSWORD ricasso/blade zone z[0.55,1.25] must have no bulky box collar: max|y|=" + maxAbsY);
    }

    @Test
    void blackIronTextureIsLitMetalWithWideBreathingRange() {
        int[] armor = AshvaldTextures.generateArmorPixels(128);
        // UV_BLACK_IRON tile occupies x/y 0..31 at 128px.
        double sum = 0.0;
        double sumSq = 0.0;
        int maxLum = 0;
        int n = 0;
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                int px = armor[y * 128 + x];
                double lum = 0.2126 * ((px >>> 16) & 0xFF) + 0.7152 * ((px >>> 8) & 0xFF) + 0.0722 * (px & 0xFF);
                sum += lum;
                sumSq += lum * lum;
                maxLum = Math.max(maxLum, (int) Math.round(lum));
                n++;
            }
        }
        double mean = sum / n;
        double std = Math.sqrt(Math.max(0.0, sumSq / n - mean * mean));
        assertTrue(mean >= 52.0, "black iron tile must be lit metal, not flat black (mean lum " + mean + ")");
        assertTrue(maxLum >= 140, "black iron tile must carry bright bevel/specular highlights, max lum " + maxLum);
        assertTrue(std >= 16.0, "black iron tile must have wide metal tonal range (std " + std + ")");
    }

    @Test
    void blackIronTextureIsNotExcessivelyBlueGrey() {
        int[] armor = AshvaldTextures.generateArmorPixels(128);
        // UV_BLACK_IRON tile occupies x/y 0..31 at 128px (same sampling as the lit-metal test).
        double sumR = 0.0;
        double sumG = 0.0;
        double sumB = 0.0;
        double sumLum = 0.0;
        int n = 0;
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                int px = armor[y * 128 + x];
                double r = (px >>> 16) & 0xFF;
                double g = (px >>> 8) & 0xFF;
                double b = px & 0xFF;
                sumR += r;
                sumG += g;
                sumB += b;
                sumLum += 0.2126 * r + 0.7152 * g + 0.0722 * b;
                n++;
            }
        }
        double meanLum = sumLum / n;
        double meanR = sumR / n;
        double meanB = sumB / n;
        double blueToRed = meanB / Math.max(1.0, meanR);
        assertTrue(meanLum <= 82.0,
                "black iron tile must stay heavy dark iron, not bright slate (mean lum " + meanLum + ")");
        assertTrue(blueToRed <= 1.18,
                "black iron tile must not be excessively blue-grey (mean B/R " + blueToRed
                        + ", meanR=" + meanR + " meanB=" + meanB + ")");
    }

    @Test
    void chestCoreTexturesAreAmberHotCentreWithTransparentFringe() {
        int[] emissive = AshvaldTextures.generateEmissivePixels(128);
        int[] armor = AshvaldTextures.generateArmorPixels(128);
        // UV_CHEST_CORE tile at 128px: x 96..127, y 0..31; centre texel ~(112,15).
        int centreEm = emissive[15 * 128 + 112];
        assertTrue(((centreEm >>> 24) & 0xFF) >= 200,
                "chest emissive centre must be strongly opaque (alpha), got " + ((centreEm >>> 24) & 0xFF));
        assertTrue(((centreEm >>> 16) & 0xFF) >= 240,
                "chest emissive centre must be white-hot, R=" + ((centreEm >>> 16) & 0xFF));
        // Amber pane texel midway to the rim (u~=0.70): still clearly molten, not a faint spot.
        int midEm = emissive[15 * 128 + 118];
        assertTrue(((midEm >>> 24) & 0xFF) >= 60,
                "chest emissive amber pane must stay visible, alpha=" + ((midEm >>> 24) & 0xFF));
        assertTrue(((midEm >>> 16) & 0xFF) >= 200,
                "chest emissive amber pane must be saturated amber, R=" + ((midEm >>> 16) & 0xFF));
        // Tile corner is outside the furnace circle: must stay fully transparent (eyes pass).
        int cornerEm = emissive[96];
        assertEquals(0x00000000, cornerEm, "chest emissive tile corner must be transparent");
        // Albedo centre carries the amber furnace even under the translucent pass.
        int centreArmor = armor[15 * 128 + 112];
        assertTrue(((centreArmor >>> 16) & 0xFF) >= 180,
                "chest armor centre must be bright amber, R=" + ((centreArmor >>> 16) & 0xFF));
        assertTrue(((centreArmor >>> 8) & 0xFF) >= 90,
                "chest armor centre must be bright amber, G=" + ((centreArmor >>> 8) & 0xFF));
    }

    @Test
    void pelvisOverlapsSpineLower() {
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        float pelvisMaxY = Float.NEGATIVE_INFINITY;
        for (Quad q : meshes.get(BoneId.PELVIS).armorQuads()) {
            pelvisMaxY = Math.max(pelvisMaxY,
                    Math.max(Math.max(q.y0(), q.y1()), Math.max(q.y2(), q.y3())));
        }
        float spineLowerMinY = Float.POSITIVE_INFINITY;
        for (Quad q : meshes.get(BoneId.SPINE_LOWER).armorQuads()) {
            spineLowerMinY = Math.min(spineLowerMinY,
                    Math.min(Math.min(q.y0(), q.y1()), Math.min(q.y2(), q.y3())));
        }
        // Rest offsets: PELVIS Y=2.02, SPINE_LOWER Y=2.32 (班1 contract)
        assertTrue(pelvisMaxY + 2.02f > spineLowerMinY + 2.32f,
                "PELVIS/SPINE_LOWER must overlap: pelvisTop=" + (pelvisMaxY + 2.02f)
                        + " spineLowerBottom=" + (spineLowerMinY + 2.32f));
    }

    @Test
    void emissiveTextureHasNoOpaqueBlackPatches() {
        int[] emissive = AshvaldTextures.generateEmissivePixels(128);
        int opaqueBlack = 0;
        for (int px : emissive) {
            int alpha = (px >>> 24) & 0xFF;
            int rgb = px & 0x00FFFFFF;
            if (alpha == 255 && rgb == 0) {
                opaqueBlack++;
            }
        }
        assertEquals(0, opaqueBlack,
                "emissive texture must have no opaque-black (alpha=255, RGB=0) patches; "
                        + "unlit texels must be transparent (alpha=0)");
    }

    @Test
    void proceduralTexturesAreDeterministicAndContainBothOpaqueAndEmissiveTexels() {
        int[] armorA = AshvaldTextures.generateArmorPixels(128);
        int[] armorB = AshvaldTextures.generateArmorPixels(128);
        assertArrayEquals(armorA, armorB, "armor texture must be deterministic");

        int[] emissiveA = AshvaldTextures.generateEmissivePixels(128);
        int[] emissiveB = AshvaldTextures.generateEmissivePixels(128);
        assertArrayEquals(emissiveA, emissiveB, "emissive texture must be deterministic");

        int litEmissivePixels = 0;
        for (int px : emissiveA) {
            if ((px & 0x00FFFFFF) != 0) {
                litEmissivePixels++;
            }
        }
        assertTrue(litEmissivePixels > 200, "emissive map should have lit visor/core/blade pixels");
    }

    @Test
    void slashTrailEmissiveTileIsContinuousCrescentWithTransparentRootAndTail() {
        int[] emissive = AshvaldTextures.generateEmissivePixels(128);
        int[] armor = AshvaldTextures.generateArmorPixels(128);
        // UV_SLASH_TRAIL tile at 128px: x 96..127, y 64..95 (32px tiles).
        // B-209 班B envelope: uInner = 0.14 + 0.46*v^2, vLead reaches 1 by
        // v = 0.018 (lit right at the blade), vDecay ends at 0.985 so the
        // belly stays dense through the arc and only the tail fades to 0.
        double alphaSum = 0.0;
        double armorAlphaSum = 0.0;
        int midCount = 0;
        int midTransparent = 0;
        int armorTransparent = 0;
        int armorMaxAlpha = 0;
        int leadCount = 0;
        int leadTransparent = 0;
        int rootCount = 0;
        int tailCount = 0;
        for (int y = 64; y < 96; y++) {
            float v = ((y - 64) + 0.5f) / 32.0f;
            for (int x = 96; x < 128; x++) {
                float u = ((x - 96) + 0.5f) / 32.0f;
                int px = emissive[y * 128 + x];
                int alpha = (px >>> 24) & 0xFF;
                int armorPx = armor[y * 128 + x];
                int armorAlpha = (armorPx >>> 24) & 0xFF;
                if (u >= 0.55f && u <= 0.88f && v >= 0.05f && v <= 0.55f) {
                    midCount++;
                    alphaSum += alpha;
                    armorAlphaSum += armorAlpha;
                    armorMaxAlpha = Math.max(armorMaxAlpha, armorAlpha);
                    if (alpha == 0) {
                        midTransparent++;
                    }
                    if (armorAlpha == 0) {
                        armorTransparent++;
                    }
                }
                // Leading-edge strip: vLead is already 1 at v >= 0.018, so the
                // arc must be lit immediately at the blade with no root gap.
                if (u >= 0.55f && u <= 0.88f && v >= 0.02f && v <= 0.10f) {
                    leadCount++;
                    if (alpha == 0) {
                        leadTransparent++;
                    }
                }
                if (u < 0.12f) {
                    rootCount++;
                    assertEquals(0x00000000, px,
                            "slash emissive root (u<0.12) must be transparent, u=" + u + " v=" + v);
                    assertEquals(0x00000000, armorPx,
                            "slash armor backing root (u<0.12) must be transparent, u=" + u + " v=" + v);
                }
                if (v > 0.98f) {
                    tailCount++;
                    assertEquals(0x00000000, px,
                            "slash emissive tail (v>0.98) must be transparent, u=" + u + " v=" + v);
                    assertEquals(0x00000000, armorPx,
                            "slash armor backing tail (v>0.98) must be transparent, u=" + u + " v=" + v);
                }
            }
        }
        assertTrue(midCount > 0, "slash emissive mid region must contain texels");
        assertTrue(leadCount > 0, "slash emissive leading-edge region must contain texels");
        assertTrue(rootCount > 0, "slash emissive root region must contain texels");
        assertTrue(tailCount > 0, "slash emissive tail region must contain texels");
        // P1-1 / 班B: the crescent belly is a continuous glowing surface, not a thin
        // rim line over transparency -- no transparent holes, mean alpha >= 175.
        assertEquals(0, midTransparent,
                "slash emissive crescent belly must have no transparent holes");
        double meanAlpha = alphaSum / midCount;
        assertTrue(meanAlpha >= 175.0,
                "slash emissive crescent belly mean alpha must be >= 175, got " + meanAlpha);
        assertEquals(0, leadTransparent,
                "slash emissive leading edge (v 0.02..0.10) must already be lit (no blade root gap)");
        // Same envelope on the armor pass: continuous dark-crimson backing at
        // alphaF = glow * 0.48 (never above 122, never opaque black).
        assertEquals(0, armorTransparent,
                "slash armor backing crescent belly must have no transparent holes");
        assertTrue(armorMaxAlpha <= 122,
                "slash armor backing alpha must stay <= 0.48 * 255 = 122, got " + armorMaxAlpha);
        double armorMeanAlpha = armorAlphaSum / midCount;
        assertTrue(armorMeanAlpha >= 80.0,
                "slash armor backing mean alpha must be >= 80, got " + armorMeanAlpha);
    }

    @Test
    void bladeEmissiveSleeveStaysTightlyCoupledToArmorWith28Segments() {
        BoneMesh sword = AshvaldMeshGeometry.meshFor(BoneId.GREATSWORD);
        assertNotNull(sword);
        // (a1) Longitudinal segments: distinct bladeSpanT steps on the emissive blade
        Set<Float> spanSteps = new HashSet<>();
        int bladeEmissiveCount = 0;
        for (Quad q : sword.emissiveQuads()) {
            if (q.bladeSpanT() >= 0.0f && q.bladeSpanT() <= 1.0f) {
                spanSteps.add(q.bladeSpanT());
                bladeEmissiveCount++;
            }
        }
        assertTrue(spanSteps.size() >= 28,
                "blade must use >= 28 longitudinal segments, got " + spanSteps.size());
        assertEquals(28 * 8, bladeEmissiveCount,
                "expected 28 segments x 8 facets of emissive blade quads");
        // (a2) Tight coupling: every emissive blade vertex sits within 0.015m of an armor vertex
        // (the shared per-vertex 0.005m sleeve offset guarantees this by construction).
        float[][] armorVerts = new float[sword.armorQuads().size() * 4][3];
        int vi = 0;
        for (Quad q : sword.armorQuads()) {
            armorVerts[vi++] = new float[] {q.x0(), q.y0(), q.z0()};
            armorVerts[vi++] = new float[] {q.x1(), q.y1(), q.z1()};
            armorVerts[vi++] = new float[] {q.x2(), q.y2(), q.z2()};
            armorVerts[vi++] = new float[] {q.x3(), q.y3(), q.z3()};
        }
        float maxMinDist = 0.0f;
        for (Quad q : sword.emissiveQuads()) {
            if (q.bladeSpanT() < 0.0f || q.bladeSpanT() > 1.0f) {
                continue;
            }
            float[][] verts = {
                {q.x0(), q.y0(), q.z0()}, {q.x1(), q.y1(), q.z1()},
                {q.x2(), q.y2(), q.z2()}, {q.x3(), q.y3(), q.z3()}
            };
            for (float[] v : verts) {
                float minSq = Float.POSITIVE_INFINITY;
                for (float[] a : armorVerts) {
                    float dx = v[0] - a[0];
                    float dy = v[1] - a[1];
                    float dz = v[2] - a[2];
                    minSq = Math.min(minSq, dx * dx + dy * dy + dz * dz);
                }
                maxMinDist = Math.max(maxMinDist, (float) Math.sqrt(minSq));
            }
        }
        assertTrue(maxMinDist <= 0.015f,
                "emissive blade sleeve must stay <= 0.015m from blade armor, worst=" + maxMinDist);
    }

    @Test
    void leftPauldronHornsStayClearOfCapePlane() {
        BoneMesh pauldron = AshvaldMeshGeometry.meshFor(BoneId.L_SHOULDER);
        assertNotNull(pauldron);
        // Horn zone: high (+Y) and outboard (+X) quads above the mantle tiers. The cape hangs
        // behind the shoulder at z << 0, so horn geometry must never reach back to z < -0.36.
        float minZ = Float.POSITIVE_INFINITY;
        int hornQuads = 0;
        for (Quad q : pauldron.armorQuads()) {
            float cx = (q.x0() + q.x1() + q.x2() + q.x3()) * 0.25f;
            float cy = (q.y0() + q.y1() + q.y2() + q.y3()) * 0.25f;
            if (cx >= 0.35f && cy >= 0.25f) {
                hornQuads++;
                minZ = Math.min(minZ, Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3())));
            }
        }
        assertTrue(hornQuads >= 20, "expected horn-zone quads in L_SHOULDER, got " + hornQuads);
        assertTrue(minZ >= -0.36f,
                "left pauldron horns must stay clear of the cape plane (minZ >= -0.36), got " + minZ);
    }

    @Test
    void furnaceBezelCollarCenteredOnChestFurnace() {
        BoneMesh chest = AshvaldMeshGeometry.meshFor(BoneId.SPINE_UPPER);
        assertNotNull(chest);
        int proudFrontQuads = 0;
        float minProudY = Float.POSITIVE_INFINITY;
        for (Quad q : chest.armorQuads()) {
            float maxZ = Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3()));
            if (maxZ > 0.455f) {
                proudFrontQuads++;
                float minY = Math.min(Math.min(q.y0(), q.y1()), Math.min(q.y2(), q.y3()));
                minProudY = Math.min(minProudY, minY);
            }
        }
        assertTrue(proudFrontQuads >= 30, "expected proud furnace housing/bezel/frame quads, got " + proudFrontQuads);
        assertTrue(minProudY >= 0.02f,
                "all proud chest furnace bezel/frame quads must stay centered around y=0.33 (not floating at y=0), minY=" + minProudY);
    }

    @Test
    void totalQuadBudgetStaysWithinLimit() {
        int total = AshvaldMeshGeometry.totalArmorQuads() + AshvaldMeshGeometry.totalEmissiveQuads();
        assertTrue(total <= 6400, "total quads (armor+emissive) must be <= 6400, got " + total);
    }

    private static void validateQuads(String label, List<Quad> quads) {
        for (int i = 0; i < quads.size(); i++) {
            Quad q = quads.get(i);
            assertTrue(Float.isFinite(q.x0()) && Float.isFinite(q.y0()) && Float.isFinite(q.z0()), label + "[" + i + "] v0");
            assertTrue(Float.isFinite(q.x1()) && Float.isFinite(q.y1()) && Float.isFinite(q.z1()), label + "[" + i + "] v1");
            assertTrue(Float.isFinite(q.x2()) && Float.isFinite(q.y2()) && Float.isFinite(q.z2()), label + "[" + i + "] v2");
            assertTrue(Float.isFinite(q.x3()) && Float.isFinite(q.y3()) && Float.isFinite(q.z3()), label + "[" + i + "] v3");
            assertTrue(q.u0() >= 0.0f && q.u0() <= 1.0f && q.v0() >= 0.0f && q.v0() <= 1.0f, label + "[" + i + "] uv0");
            assertTrue(q.u1() >= 0.0f && q.u1() <= 1.0f && q.v1() >= 0.0f && q.v1() <= 1.0f, label + "[" + i + "] uv1");
            assertTrue(q.u2() >= 0.0f && q.u2() <= 1.0f && q.v2() >= 0.0f && q.v2() <= 1.0f, label + "[" + i + "] uv2");
            assertTrue(q.u3() >= 0.0f && q.u3() <= 1.0f && q.v3() >= 0.0f && q.v3() <= 1.0f, label + "[" + i + "] uv3");

            float nLen = (float) Math.sqrt(q.nx() * q.nx() + q.ny() * q.ny() + q.nz() * q.nz());
            assertTrue(Math.abs(nLen - 1.0f) < 1e-3f, label + "[" + i + "] normal not unit: " + nLen);

            // Verify outward CCW winding: dot((B - A) x (C - B), N) > 0
            float e1x = q.x1() - q.x0();
            float e1y = q.y1() - q.y0();
            float e1z = q.z1() - q.z0();
            float e2x = q.x2() - q.x1();
            float e2y = q.y2() - q.y1();
            float e2z = q.z2() - q.z1();
            float cx = e1y * e2z - e1z * e2y;
            float cy = e1z * e2x - e1x * e2z;
            float cz = e1x * e2y - e1y * e2x;
            float dot = cx * q.nx() + cy * q.ny() + cz * q.nz();
            assertTrue(dot > 0.0f, label + "[" + i + "] non-CCW outward winding dot=" + dot);
        }
    }
}
