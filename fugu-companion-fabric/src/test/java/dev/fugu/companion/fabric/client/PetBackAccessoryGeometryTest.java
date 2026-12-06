package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.QuadList;
import dev.fugu.companion.fabric.client.PetBackAccessoryTextures.Tile;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBackAccessoryGeometryTest {

    @Test
    void buildsAllFiveCarriersAndAllSevenSpeciesWithoutErrors() {
        String[][] cases = {
            {PetBackAccessorySnapshot.SPECIES_WOLF, PetBackAccessorySnapshot.STYLE_BONESY_CRATE},
            {PetBackAccessorySnapshot.SPECIES_CAT, PetBackAccessorySnapshot.STYLE_WOVEN_BASKET},
            {PetBackAccessorySnapshot.SPECIES_FOX, PetBackAccessorySnapshot.STYLE_WOVEN_BASKET},
            {PetBackAccessorySnapshot.SPECIES_PARROT, PetBackAccessorySnapshot.STYLE_PERCH_CAGE},
            {PetBackAccessorySnapshot.SPECIES_ALLAY, PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN},
            {PetBackAccessorySnapshot.SPECIES_AXOLOTL, PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK},
            {PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH, PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK},
            {"UNKNOWN_SPECIES", ""}
        };

        for (String[] pair : cases) {
            String species = pair[0];
            String style = pair[1];
            for (boolean reduceMotion : new boolean[] {false, true}) {
                BackEntry entry =
                        new BackEntry(
                                UUID.randomUUID().toString(),
                                UUID.randomUUID().toString(),
                                species,
                                style,
                                "Buddy",
                                10,
                                0,
                                0,
                                0,
                                "DEFAULT",
                                true,
                                0x3366FF,
                                true,
                                "DIAMOND_SWORD",
                                List.of());
                PetMotionSample anim =
                        PetBackAccessoryAnimMath.sample(
                                entry.carrierStyle(), 43.5f, 0.75f, true, reduceMotion);
                QuadList opaque = new QuadList(128);
                QuadList translucent = new QuadList(32);
                PetBackAccessoryGeometry.build(entry, anim, opaque, translucent);

                assertFalse(opaque.isEmpty(), "opaque quads empty for " + species + " / " + style);
                if (PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK.equals(entry.carrierStyle())
                        || PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN.equals(entry.carrierStyle())) {
                    assertFalse(
                            translucent.isEmpty(),
                            "translucent quads empty for " + species + " / " + style);
                }

                CountingVertexConsumer vc = new CountingVertexConsumer();
                PoseStack ps = new PoseStack();
                opaque.submit(ps.last(), vc, 0x00F000F0);
                translucent.submit(ps.last(), vc, 0x00F000F0);
                assertEquals((opaque.size() + translucent.size()) * 4, vc.vertices);
            }
        }
    }

    @Test
    void atlasTilesStayStrictlyInsideUnitUvSpace() {
        Tile[] tiles = {
            PetBackAccessoryTextures.OAK_PLANKS,
            PetBackAccessoryTextures.DARK_OAK_FRAME,
            PetBackAccessoryTextures.LEATHER_STRAP,
            PetBackAccessoryTextures.BRASS_BUCKLE,
            PetBackAccessoryTextures.QUILTED_CUSHION,
            PetBackAccessoryTextures.WICKER_WEAVE,
            PetBackAccessoryTextures.OXIDIZED_COPPER,
            PetBackAccessoryTextures.FUR_BASE,
            PetBackAccessoryTextures.AQUA_GLASS,
            PetBackAccessoryTextures.AQUA_WATER,
            PetBackAccessoryTextures.SEABED_SAND,
            PetBackAccessoryTextures.CORAL_POLYP,
            PetBackAccessoryTextures.KELP_LEAF,
            PetBackAccessoryTextures.AIR_BUBBLE,
            PetBackAccessoryTextures.CUTE_EYE,
            PetBackAccessoryTextures.BONE_IVORY,
            PetBackAccessoryTextures.AMETHYST,
            PetBackAccessoryTextures.IRON_METAL,
            PetBackAccessoryTextures.FISH_SCALE,
            PetBackAccessoryTextures.SNOUT_NOSE,
            PetBackAccessoryTextures.CHARCOAL_DARK,
            PetBackAccessoryTextures.FAIRY_WING,
            PetBackAccessoryTextures.BERRY_CHARM,
            PetBackAccessoryTextures.SEED_POUCH
        };
        for (Tile t : tiles) {
            assertTrue(t.u0() >= 0f && t.u0() < t.u1() && t.u1() <= 1f);
            assertTrue(t.v0() >= 0f && t.v0() < t.v1() && t.v1() <= 1f);
        }
    }

    private static final class CountingVertexConsumer implements VertexConsumer {
        int vertices;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            assertTrue(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z));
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
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }
}
