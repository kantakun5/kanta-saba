package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.CarrierMesh;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.TexturedBatch;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

class PetBackAccessoryGeometryTest {

    @Test
    void buildsAllFiveCarriersWithVanillaTexturesAndOutwardCcwWinding() {
        String[] styles = {
            PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
            PetBackAccessorySnapshot.STYLE_WOVEN_BASKET,
            PetBackAccessorySnapshot.STYLE_PERCH_CAGE,
            PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN,
            PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK,
            "",
            null
        };

        PoseStack ps = new PoseStack();
        WindingCheckingVertexConsumer harnessVc = new WindingCheckingVertexConsumer();
        CarrierMesh harness = PetBackAccessoryGeometry.harnessMesh();
        assertFalse(harness.isEmpty());
        for (TexturedBatch batch : harness.batches()) {
            assertEquals("minecraft", batch.texture().getNamespace());
            assertTrue(batch.texture().getPath().startsWith("textures/block/"));
            batch.quads().submit(ps.last(), harnessVc, 0x00F000F0);
        }
        assertEquals(harness.totalQuads() * 4, harnessVc.vertices);

        for (String style : styles) {
            CarrierMesh mesh = PetBackAccessoryGeometry.staticCarrierMesh(style);
            assertFalse(mesh.isEmpty(), "carrier mesh empty for style=" + style);
            WindingCheckingVertexConsumer vc = new WindingCheckingVertexConsumer();
            for (TexturedBatch batch : mesh.batches()) {
                assertEquals("minecraft", batch.texture().getNamespace());
                assertTrue(batch.texture().getPath().startsWith("textures/block/"));
                batch.quads().submit(ps.last(), vc, 0x00F000F0);
            }
            assertEquals(mesh.totalQuads() * 4, vc.vertices);
        }

        // Verify animated aquarium kelp & translucent water batches across full frame ranges
        for (float t = 0f; t < 160f; t += 3.5f) {
            TexturedBatch kelp = PetBackAccessoryGeometry.aquariumKelpBatch(t, false);
            TexturedBatch water = PetBackAccessoryGeometry.aquariumWaterBatch(t, false);
            assertFalse(kelp.translucent());
            assertTrue(water.translucent());
            WindingCheckingVertexConsumer vc = new WindingCheckingVertexConsumer();
            kelp.quads().submit(ps.last(), vc, 0x00F000F0);
            water.quads().submit(ps.last(), vc, 0x00F000F0);
            assertEquals((kelp.quads().size() + water.quads().size()) * 4, vc.vertices);
        }

        // Verify B-207 handheld crystal water bowl & animated water have outward CCW winding
        CarrierMesh bowl = PetBackAccessoryGeometry.frontAquaBowlMesh();
        assertFalse(bowl.isEmpty(), "frontAquaBowlMesh must not be empty");
        WindingCheckingVertexConsumer bowlVc = new WindingCheckingVertexConsumer();
        for (TexturedBatch batch : bowl.batches()) {
            assertEquals("minecraft", batch.texture().getNamespace());
            assertTrue(batch.texture().getPath().startsWith("textures/block/"));
            batch.quads().submit(ps.last(), bowlVc, 0x00F000F0);
        }
        assertEquals(bowl.totalQuads() * 4, bowlVc.vertices);
        TexturedBatch frontWater = PetBackAccessoryGeometry.frontAquaWaterBatch(12.0f, false);
        assertTrue(frontWater.translucent());
        WindingCheckingVertexConsumer fwVc = new WindingCheckingVertexConsumer();
        frontWater.quads().submit(ps.last(), fwVc, 0x00F000F0);
        assertEquals(frontWater.quads().size() * 4, fwVc.vertices);
    }

    @Test
    void vanillaEntityTexturesAndAnimatedStripUvsStayValid() {
        for (String w :
                new String[] {
                    "minecraft:pale",
                    "woods",
                    "ashen",
                    "black",
                    "chestnut",
                    "rusty",
                    "snowy",
                    "spotted",
                    "striped",
                    "",
                    null
                }) {
            Identifier id = PetBackAccessoryTextures.wolfTexture(w);
            assertEquals("minecraft", id.getNamespace());
            assertTrue(id.getPath().startsWith("textures/entity/wolf/"));
        }
        for (String c :
                new String[] {
                    "tabby",
                    "black",
                    "all_black",
                    "red",
                    "siamese",
                    "british_shorthair",
                    "calico",
                    "persian",
                    "ragdoll",
                    "white",
                    "jellie"
                }) {
            assertTrue(
                    PetBackAccessoryTextures.catTexture(c)
                            .getPath()
                            .startsWith("textures/entity/cat/"));
        }
        assertEquals(
                "textures/entity/fox/fox_snow.png",
                PetBackAccessoryTextures.foxTexture("SNOW").getPath());
        assertEquals(
                "textures/entity/fox/fox.png", PetBackAccessoryTextures.foxTexture("RED").getPath());
        assertEquals(
                "textures/entity/axolotl/axolotl_lucy.png",
                PetBackAccessoryTextures.axolotlTexture("LUCY").getPath());
        assertEquals(
                "textures/entity/axolotl/axolotl_blue.png",
                PetBackAccessoryTextures.axolotlTexture("BLUE").getPath());
        assertEquals(
                "textures/entity/parrot/parrot_red_blue.png",
                PetBackAccessoryTextures.parrotTexture("RED").getPath());
        assertEquals(
                "textures/entity/fish/tropical_a.png",
                PetBackAccessoryTextures.tropicalFishBaseTexture("KOB").getPath());
        assertEquals(
                "textures/entity/fish/tropical_b.png",
                PetBackAccessoryTextures.tropicalFishBaseTexture("STRIPEY").getPath());
        assertEquals(
                "textures/entity/fish/tropical_b_pattern_2.png",
                PetBackAccessoryTextures.tropicalFishPatternTexture("STRIPEY").getPath());

        for (int f = -5; f < 40; f++) {
            float v0 =
                    PetBackAccessoryTextures.stripFrameV0(
                            f, PetBackAccessoryTextures.WATER_STILL_FRAMES);
            float v1 =
                    PetBackAccessoryTextures.stripFrameV1(
                            f, PetBackAccessoryTextures.WATER_STILL_FRAMES);
            assertTrue(v0 >= 0f && v0 < v1 && v1 <= 1f);
        }
    }

    private static final class WindingCheckingVertexConsumer implements VertexConsumer {
        int vertices;
        private final float[] qx = new float[4];
        private final float[] qy = new float[4];
        private final float[] qz = new float[4];
        private float lastNx;
        private float lastNy;
        private float lastNz;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            assertTrue(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z));
            int idx = vertices % 4;
            qx[idx] = x;
            qy[idx] = y;
            qz[idx] = z;
            vertices++;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            assertTrue(u >= 0f && u <= 1f && v >= 0f && v <= 1f);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float nx, float ny, float nz) {
            assertTrue(Float.isFinite(nx) && Float.isFinite(ny) && Float.isFinite(nz));
            lastNx = nx;
            lastNy = ny;
            lastNz = nz;
            if (vertices % 4 == 0) {
                float e1x = qx[1] - qx[0];
                float e1y = qy[1] - qy[0];
                float e1z = qz[1] - qz[0];
                float e2x = qx[2] - qx[1];
                float e2y = qy[2] - qy[1];
                float e2z = qz[2] - qz[1];
                float cx = e1y * e2z - e1z * e2y;
                float cy = e1z * e2x - e1x * e2z;
                float cz = e1x * e2y - e1y * e2x;
                float dot = cx * lastNx + cy * lastNy + cz * lastNz;
                assertTrue(
                        dot > 0f,
                        "Quad winding must be outward CCW: dot=" + dot + " normal=(" + lastNx + "," + lastNy + "," + lastNz + ")");
            }
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }
}
