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
import java.util.List;
import java.util.Map;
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
                totalQuads <= 4800,
                "expected lightweight 144fps baked mesh budget (<= 4800 quads), got " + totalQuads);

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
        assertTrue(minZ <= AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z + 0.05f, "pommel Z too short: " + minZ);
        assertTrue(maxZ >= AshvaldSkeletonMath.SWORD_TIP_LOCAL_Z - 0.05f, "tip Z too short: " + maxZ);
        assertTrue(
                bladeEmissiveCount >= 32,
                "expected 16-segment hollow-ground progressive emissive blade quads (>= 32), got "
                        + bladeEmissiveCount);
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
