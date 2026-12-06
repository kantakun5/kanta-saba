package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.fabric.client.PetBackAccessoryTextures.Tile;
import java.util.Arrays;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Builds and submits body-bone-attached 3D voxel geometry for all 5 B-183 carrier styles and all 7
 * animated chibi pet species in {@code PlayerModel.body} space.
 */
public final class PetBackAccessoryGeometry {
    private static final float PIXEL = 1.0f / 16.0f;

    private static final int FACE_TOP = 1 << 0;
    private static final int FACE_BOTTOM = 1 << 1;
    private static final int FACE_BACK = 1 << 2;
    private static final int FACE_FRONT = 1 << 3;
    private static final int FACE_LEFT = 1 << 4;
    private static final int FACE_RIGHT = 1 << 5;
    private static final int FACE_ALL = 0x3F;
    private static final int FACE_SIDES_ONLY = FACE_BACK | FACE_FRONT | FACE_LEFT | FACE_RIGHT;

    private PetBackAccessoryGeometry() {}

    public static final class QuadList {
        private float[] posUv; // 4 verts * 5 floats (x,y,z,u,v) = 20 floats per quad
        private float[] normals; // 3 floats per quad
        private int[] colors; // ARGB per quad
        private int count;

        public QuadList(int initialCapacity) {
            int cap = Math.max(8, initialCapacity);
            this.posUv = new float[cap * 20];
            this.normals = new float[cap * 3];
            this.colors = new int[cap];
        }

        public boolean isEmpty() {
            return count == 0;
        }

        public int size() {
            return count;
        }

        private void ensureCapacity() {
            if (count < colors.length) {
                return;
            }
            int next = colors.length * 2;
            posUv = Arrays.copyOf(posUv, next * 20);
            normals = Arrays.copyOf(normals, next * 3);
            colors = Arrays.copyOf(colors, next);
        }

        void addQuad(
                float x0,
                float y0,
                float z0,
                float u0,
                float v0,
                float x1,
                float y1,
                float z1,
                float u1,
                float v1,
                float x2,
                float y2,
                float z2,
                float u2,
                float v2,
                float x3,
                float y3,
                float z3,
                float u3,
                float v3,
                float nx,
                float ny,
                float nz,
                int argb) {
            ensureCapacity();
            int p = count * 20;
            posUv[p] = x0;
            posUv[p + 1] = y0;
            posUv[p + 2] = z0;
            posUv[p + 3] = u0;
            posUv[p + 4] = v0;
            posUv[p + 5] = x1;
            posUv[p + 6] = y1;
            posUv[p + 7] = z1;
            posUv[p + 8] = u1;
            posUv[p + 9] = v1;
            posUv[p + 10] = x2;
            posUv[p + 11] = y2;
            posUv[p + 12] = z2;
            posUv[p + 13] = u2;
            posUv[p + 14] = v2;
            posUv[p + 15] = x3;
            posUv[p + 16] = y3;
            posUv[p + 17] = z3;
            posUv[p + 18] = u3;
            posUv[p + 19] = v3;

            int n = count * 3;
            normals[n] = nx;
            normals[n + 1] = ny;
            normals[n + 2] = nz;
            colors[count] = argb;
            count++;
        }

        public void submit(PoseStack.Pose pose, VertexConsumer vc, int packedLight) {
            for (int i = 0; i < count; i++) {
                int argb = colors[i];
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                int n = i * 3;
                float nx = normals[n];
                float ny = normals[n + 1];
                float nz = normals[n + 2];
                int p = i * 20;
                for (int v = 0; v < 4; v++) {
                    int o = p + v * 5;
                    vc.addVertex(pose, posUv[o], posUv[o + 1], posUv[o + 2])
                            .setColor(r, g, b, a)
                            .setUv(posUv[o + 3], posUv[o + 4])
                            .setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(packedLight)
                            .setNormal(pose, nx, ny, nz);
                }
            }
        }
    }

    public static void build(
            BackEntry entry,
            PetMotionSample anim,
            QuadList opaqueOut,
            QuadList translucentOut) {
        PoseStack ps = new PoseStack();
        // Always render worn leather shoulder/chest/hip harness straps first
        buildShoulderHarness(ps, opaqueOut);

        float bounceY = anim.strapBounceY() * 0.45f;
        ps.pushPose();
        ps.translate(0.0f, bounceY * PIXEL, 0.0f);

        String style = entry.carrierStyle();
        switch (style) {
            case PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK ->
                    buildAquariumTank(ps, entry, anim, opaqueOut, translucentOut);
            case PetBackAccessorySnapshot.STYLE_WOVEN_BASKET ->
                    buildWovenBasket(ps, entry, anim, opaqueOut);
            case PetBackAccessorySnapshot.STYLE_PERCH_CAGE ->
                    buildPerchCage(ps, entry, anim, opaqueOut);
            case PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN ->
                    buildFairyLantern(ps, entry, anim, opaqueOut, translucentOut);
            default -> buildBonesyCrate(ps, entry, anim, opaqueOut);
        }

        ps.popPose();
    }

    private static void buildShoulderHarness(PoseStack ps, QuadList out) {
        // Top-of-shoulder leather straps
        box(ps, out, -3.4f, -0.45f, -2.42f, -2.1f, 0.55f, 2.55f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, 2.1f, -0.45f, -2.42f, 3.4f, 0.55f, 2.55f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);

        // Front chest straps extending down to wrap cleanly into the hip belt
        box(ps, out, -3.3f, 0.45f, -2.42f, -2.2f, 8.35f, -1.98f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, 2.2f, 0.45f, -2.42f, 3.3f, 8.35f, -1.98f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);

        // Gleaming brass buckles on front chest straps
        box(ps, out, -3.45f, 4.25f, -2.56f, -2.05f, 5.55f, -2.22f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, 2.05f, 4.25f, -2.56f, 3.45f, 5.55f, -2.22f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);

        // Horizontal waist wrap connectors bridging front chest straps to side hip anchors
        box(ps, out, -4.42f, 7.25f, -2.42f, -2.20f, 8.35f, -1.92f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, 2.20f, 7.25f, -2.42f, 4.42f, 8.35f, -1.92f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);

        // Side hip anchor straps linking torso to backpack
        box(ps, out, -4.42f, 7.05f, -2.30f, -3.92f, 8.20f, 2.95f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, 3.92f, 7.05f, -2.30f, 4.42f, 8.20f, 2.95f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
    }

    private static void buildBonesyCrate(
            PoseStack ps, BackEntry entry, PetMotionSample anim, QuadList out) {
        // Solid bottom plank
        box(ps, out, -4.8f, 9.2f, 2.1f, 4.8f, 10.2f, 9.0f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        // Front wall (against player back)
        box(ps, out, -4.8f, 3.1f, 2.1f, 4.8f, 9.3f, 2.9f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        // Back wall (lower rim facing 3rd-person camera so Wolf face & paws peek cleanly)
        box(ps, out, -4.3f, 4.1f, 8.2f, 4.3f, 9.3f, 9.0f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        // Slatted left & right side walls (two planks with slatted gap)
        box(ps, out, -4.8f, 3.7f, 2.85f, -4.0f, 5.75f, 8.25f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        box(ps, out, -4.8f, 6.45f, 2.85f, -4.0f, 9.3f, 8.25f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        box(ps, out, 4.0f, 3.7f, 2.85f, 4.8f, 5.75f, 8.25f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        box(ps, out, 4.0f, 6.45f, 2.85f, 4.8f, 9.3f, 8.25f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);

        // 4 Dark-oak riveted corner posts
        box(ps, out, -4.95f, 2.95f, 2.0f, -3.95f, 10.3f, 3.0f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);
        box(ps, out, 3.95f, 2.95f, 2.0f, 4.95f, 10.3f, 3.0f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);
        box(ps, out, -4.95f, 3.55f, 8.15f, -3.95f, 10.3f, 9.15f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);
        box(ps, out, 3.95f, 3.55f, 8.15f, 4.95f, 10.3f, 9.15f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);

        // Lower leather wrap band + gleaming brass rear buckle
        box(ps, out, -4.98f, 7.1f, 8.22f, 4.98f, 8.1f, 9.12f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, -4.98f, 7.1f, 2.8f, -4.72f, 8.1f, 8.3f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, 4.72f, 7.1f, 2.8f, 4.98f, 8.1f, 8.3f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);
        box(ps, out, -0.85f, 6.90f, 8.95f, 0.95f, 8.28f, 9.35f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);

        // Cozy crimson-red quilted cushion & plush blanket collar hugging all 4 upper rim edges
        box(ps, out, -3.9f, 5.8f, 2.95f, 3.9f, 9.15f, 8.15f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xCC2929);
        box(ps, out, -4.15f, 2.35f, 2.55f, 4.15f, 3.55f, 3.55f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xCC2929);
        box(ps, out, -4.92f, 2.85f, 2.85f, -3.75f, 3.95f, 8.35f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xCC2929);
        box(ps, out, 3.75f, 2.85f, 2.85f, 4.92f, 3.95f, 8.35f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xCC2929);
        box(ps, out, -4.20f, 3.35f, 7.85f, 4.20f, 4.45f, 9.18f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xCC2929);

        // Prominent 3D ivory white Bone charm tucked on outer rear wall inside leather belt loop
        box(ps, out, -3.60f, 6.75f, 9.08f, -1.45f, 7.45f, 9.65f, PetBackAccessoryTextures.BONE_IVORY, 0xFFFFFF);
        box(ps, out, -3.92f, 6.38f, 9.05f, -3.28f, 7.08f, 9.75f, PetBackAccessoryTextures.BONE_IVORY, 0xFFFFFF);
        box(ps, out, -3.92f, 7.12f, 9.05f, -3.28f, 7.82f, 9.75f, PetBackAccessoryTextures.BONE_IVORY, 0xFFFFFF);
        box(ps, out, -1.78f, 6.38f, 9.05f, -1.14f, 7.08f, 9.75f, PetBackAccessoryTextures.BONE_IVORY, 0xFFFFFF);
        box(ps, out, -1.78f, 7.12f, 9.05f, -1.14f, 7.82f, 9.75f, PetBackAccessoryTextures.BONE_IVORY, 0xFFFFFF);
        box(ps, out, -2.78f, 6.55f, 9.05f, -2.28f, 7.65f, 9.78f, PetBackAccessoryTextures.LEATHER_STRAP, 0xFFFFFF);

        // Silver dog bowl clipped on +X side
        box(ps, out, 4.78f, 7.55f, 4.55f, 5.85f, 8.75f, 6.75f, PetBackAccessoryTextures.IRON_METAL, 0xFFFFFF);
        box(ps, out, 4.98f, 7.45f, 4.80f, 5.65f, 7.65f, 6.50f, PetBackAccessoryTextures.CHARCOAL_DARK, 0x8C5530);

        buildSeatedCarrierPet(ps, out, entry, anim, 2.55f, 6.35f, 0.95f);
    }

    private static void buildWovenBasket(
            PoseStack ps, BackEntry entry, PetMotionSample anim, QuadList out) {
        // Woven rattan basket walls & bottom
        box(ps, out, -4.75f, 9.15f, 2.15f, 4.75f, 10.2f, 8.95f, PetBackAccessoryTextures.WICKER_WEAVE, 0xFFFFFF);
        box(ps, out, -4.75f, 3.3f, 2.15f, 4.75f, 9.2f, 2.95f, PetBackAccessoryTextures.WICKER_WEAVE, 0xFFFFFF);
        box(ps, out, -4.55f, 4.1f, 8.15f, 4.55f, 9.2f, 8.95f, PetBackAccessoryTextures.WICKER_WEAVE, 0xFFFFFF);
        box(ps, out, -4.75f, 3.8f, 2.9f, -3.95f, 9.2f, 8.2f, PetBackAccessoryTextures.WICKER_WEAVE, 0xFFFFFF);
        box(ps, out, 3.95f, 3.8f, 2.9f, 4.75f, 9.2f, 8.2f, PetBackAccessoryTextures.WICKER_WEAVE, 0xFFFFFF);

        // Braided darker upper lip
        box(ps, out, -5.0f, 3.0f, 2.0f, 5.0f, 3.95f, 3.05f, PetBackAccessoryTextures.WICKER_WEAVE, 0xD2B080);
        box(ps, out, -5.0f, 3.55f, 2.85f, -3.9f, 4.4f, 8.3f, PetBackAccessoryTextures.WICKER_WEAVE, 0xD2B080);
        box(ps, out, 3.9f, 3.55f, 2.85f, 5.0f, 4.4f, 8.3f, PetBackAccessoryTextures.WICKER_WEAVE, 0xD2B080);
        box(ps, out, -4.85f, 3.95f, 8.05f, 4.85f, 4.75f, 9.15f, PetBackAccessoryTextures.WICKER_WEAVE, 0xD2B080);

        // Plush cream cushion inside
        box(ps, out, -3.9f, 6.2f, 3.0f, 3.9f, 9.1f, 8.1f, PetBackAccessoryTextures.QUILTED_CUSHION, 0xF7EFE2);

        // Side charm: yarn ball for Cat, sweet berry cluster for Fox
        if (PetBackAccessorySnapshot.SPECIES_FOX.equals(entry.species())) {
            box(ps, out, -5.45f, 5.3f, 4.8f, -4.65f, 6.7f, 6.3f, PetBackAccessoryTextures.BERRY_CHARM, 0xFFFFFF);
        } else {
            int yarnColor = entry.accentColor() != 0 ? entry.accentColor() : 0xE85D75;
            box(ps, out, -5.6f, 5.1f, 4.7f, -4.55f, 6.55f, 6.2f, PetBackAccessoryTextures.QUILTED_CUSHION, yarnColor);
        }

        buildSeatedCarrierPet(ps, out, entry, anim, 3.0f, 5.85f, 0.0f);
    }

    private static void buildSeatedCarrierPet(
            PoseStack ps,
            QuadList out,
            BackEntry entry,
            PetMotionSample anim,
            float baseY,
            float centerZ,
            float offsetX) {
        String species = entry.species();
        int primary = resolvePrimaryColor(species, entry.primaryColor());
        int secondary = resolveSecondaryColor(species, entry.secondaryColor());
        int accent = resolveAccentColor(species, entry.accentColor());
        boolean isWolf = !PetBackAccessorySnapshot.SPECIES_CAT.equals(species)
                && !PetBackAccessorySnapshot.SPECIES_FOX.equals(species);

        ps.pushPose();
        ps.translate(offsetX * PIXEL, baseY * PIXEL, centerZ * PIXEL);
        // Turn slightly sideways so 3rd-person viewers get 3/4 depth & ear peek over shoulder from front!
        ps.mulPose(Axis.YP.rotation((float) Math.toRadians(isWolf ? 18.0 : 12.0)));

        // Seated torso
        box(ps, out, -2.0f, 2.0f, -1.75f, 2.0f, 6.2f, 1.85f, PetBackAccessoryTextures.FUR_BASE, primary);
        // Fluffy chest bib
        box(ps, out, -1.45f, 2.35f, 1.55f, 1.45f, 5.4f, 2.15f, PetBackAccessoryTextures.FUR_BASE, secondary);

        // Collar & gleaming gold tag visible right above the crate rim
        if (!PetBackAccessorySnapshot.SPECIES_FOX.equals(species)) {
            box(ps, out, -2.15f, 1.35f, -1.85f, 2.15f, 2.15f, 2.05f, PetBackAccessoryTextures.LEATHER_STRAP, accent);
            box(ps, out, -0.55f, 1.95f, 1.85f, 0.55f, 2.85f, 2.35f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        }

        // Two cute front paws resting right over the top rear crate/basket rim
        box(ps, out, -1.85f, 0.65f, 1.95f, -0.70f, 1.95f, 3.70f, PetBackAccessoryTextures.FUR_BASE, primary);
        box(ps, out, 0.70f, 0.65f, 1.95f, 1.85f, 1.95f, 3.70f, PetBackAccessoryTextures.FUR_BASE, primary);
        // Soft paw tips
        box(ps, out, -1.80f, 1.25f, 3.25f, -0.75f, 1.98f, 3.82f, PetBackAccessoryTextures.FUR_BASE, secondary);
        box(ps, out, 0.75f, 1.25f, 3.25f, 1.80f, 1.98f, 3.82f, PetBackAccessoryTextures.FUR_BASE, secondary);

        // Wagging tail curving around the left side (+X) so it stays vividly visible from behind!
        ps.pushPose();
        ps.translate(2.0f * PIXEL, 3.8f * PIXEL, 0.8f * PIXEL);
        ps.mulPose(Axis.YP.rotation(anim.tailWagRad() * 0.75f));
        ps.mulPose(Axis.ZP.rotation(0.35f + anim.tailWagRad() * 0.35f));
        if (PetBackAccessorySnapshot.SPECIES_FOX.equals(species)) {
            box(ps, out, -0.4f, -3.1f, -0.95f, 1.85f, 0.6f, 0.95f, PetBackAccessoryTextures.FUR_BASE, primary);
            box(ps, out, -0.25f, -4.6f, -0.85f, 1.70f, -3.05f, 0.85f, PetBackAccessoryTextures.FUR_BASE, 0xFAF7F2);
        } else if (PetBackAccessorySnapshot.SPECIES_CAT.equals(species)) {
            box(ps, out, -0.3f, -3.6f, -0.55f, 0.95f, 0.4f, 0.55f, PetBackAccessoryTextures.FUR_BASE, primary);
            box(ps, out, 0.35f, -4.6f, -0.50f, 1.45f, -3.45f, 0.50f, PetBackAccessoryTextures.FUR_BASE, secondary);
        } else {
            box(ps, out, -0.35f, -3.3f, -0.75f, 1.45f, 0.5f, 0.75f, PetBackAccessoryTextures.FUR_BASE, primary);
            box(ps, out, -0.2f, -4.3f, -0.65f, 1.30f, -3.25f, 0.65f, PetBackAccessoryTextures.FUR_BASE, secondary);
        }
        ps.popPose();

        // Animated head pivoting cleanly above carrier rim with back-of-head clearance
        ps.pushPose();
        ps.translate(0.0f, (isWolf ? 0.55f : 1.05f) * PIXEL, (isWolf ? 0.75f : 0.55f) * PIXEL);
        ps.mulPose(Axis.YP.rotation(anim.headYawRad()));
        ps.mulPose(Axis.XP.rotation(anim.headPitchRad()));

        if (PetBackAccessorySnapshot.SPECIES_CAT.equals(species)) {
            buildChibiCatHead(ps, out, anim, primary, secondary, entry);
        } else if (PetBackAccessorySnapshot.SPECIES_FOX.equals(species)) {
            buildChibiFoxHead(ps, out, anim, primary, secondary, entry);
        } else {
            buildChibiWolfHead(ps, out, anim, primary, secondary, entry);
        }
        ps.popPose();

        ps.popPose();
    }

    private static void buildChibiWolfHead(
            PoseStack ps, QuadList out, PetMotionSample anim, int primary, int secondary, BackEntry entry) {
        // Round chibi wolf head
        box(ps, out, -2.35f, -4.15f, -2.0f, 2.35f, 0.35f, 2.15f, PetBackAccessoryTextures.FUR_BASE, primary);
        // Fluffy cheek tufts
        box(ps, out, -2.75f, -2.25f, -0.8f, -2.25f, -0.45f, 1.35f, PetBackAccessoryTextures.FUR_BASE, secondary);
        box(ps, out, 2.25f, -2.25f, -0.8f, 2.75f, -0.45f, 1.35f, PetBackAccessoryTextures.FUR_BASE, secondary);
        // Snout & nose (SNOUT_NOSE on outward +Z face only, FUR_BASE on other 5 faces)
        drawMuzzleBox(ps, out, -1.15f, -2.05f, 2.0f, 1.15f, -0.05f, 3.35f, secondary);
        box(ps, out, -0.48f, -2.02f, 3.15f, 0.48f, -1.22f, 3.58f, PetBackAccessoryTextures.CHARCOAL_DARK, 0xFFFFFF);

        // Expressive catchlight eyes with blink scaling
        drawBlinkingEyes(ps, out, -1.55f, 0.65f, -2.55f, 2.08f, 0.90f, anim.blinkScaleY());

        // Perked twitching ears
        drawEar(ps, out, -1.65f, -4.05f, -0.1f, -0.6f, 0.9f, -1.55f, 1.1f, anim.earTwitchRad(), primary, 0xE8A0AC);
        drawEar(ps, out, 1.65f, -4.05f, -0.1f, -0.9f, 0.6f, -1.55f, 1.1f, -anim.earTwitchRad() * 0.7f, primary, 0xE8A0AC);

        if (entry.hasHelmet()) {
            drawMiniHelmet(ps, out, entry.helmetColor());
        }
    }

    private static void buildChibiCatHead(
            PoseStack ps, QuadList out, PetMotionSample anim, int primary, int secondary, BackEntry entry) {
        box(ps, out, -2.25f, -3.95f, -1.9f, 2.25f, 0.25f, 2.05f, PetBackAccessoryTextures.FUR_BASE, primary);
        // Soft muzzle & tiny pink nose
        drawMuzzleBox(ps, out, -1.0f, -1.65f, 1.95f, 1.0f, -0.15f, 2.85f, secondary);
        box(ps, out, -0.35f, -1.58f, 2.75f, 0.35f, -1.05f, 3.05f, PetBackAccessoryTextures.CORAL_POLYP, 0xF08CA8);
        drawBlinkingEyes(ps, out, -1.55f, 0.65f, -2.35f, 1.98f, 0.90f, anim.blinkScaleY());
        // Pointed cat ears
        drawEar(ps, out, -1.55f, -3.85f, 0.0f, -0.55f, 0.75f, -1.35f, 0.95f, anim.earTwitchRad(), primary, 0xF0A3B8);
        drawEar(ps, out, 1.55f, -3.85f, 0.0f, -0.75f, 0.55f, -1.35f, 0.95f, -anim.earTwitchRad() * 0.7f, primary, 0xF0A3B8);
        if (entry.hasHelmet()) {
            drawMiniHelmet(ps, out, entry.helmetColor());
        }
    }

    private static void buildChibiFoxHead(
            PoseStack ps, QuadList out, PetMotionSample anim, int primary, int secondary, BackEntry entry) {
        box(ps, out, -2.3f, -3.95f, -1.95f, 2.3f, 0.25f, 2.05f, PetBackAccessoryTextures.FUR_BASE, primary);
        // White fox cheeks & pointed muzzle
        box(ps, out, -2.35f, -1.75f, 0.2f, 2.35f, 0.28f, 2.15f, PetBackAccessoryTextures.FUR_BASE, secondary);
        drawMuzzleBox(ps, out, -0.95f, -1.75f, 1.95f, 0.95f, -0.15f, 3.45f, secondary);
        box(ps, out, -0.40f, -1.68f, 3.30f, 0.40f, -1.05f, 3.68f, PetBackAccessoryTextures.CHARCOAL_DARK, 0xFFFFFF);
        drawBlinkingEyes(ps, out, -1.55f, 0.65f, -2.45f, 1.98f, 0.90f, anim.blinkScaleY());
        // Tall black-tipped fox ears
        drawEar(ps, out, -1.55f, -3.85f, -0.05f, -0.6f, 0.85f, -1.75f, 1.0f, anim.earTwitchRad(), primary, 0x1E1C24);
        drawEar(ps, out, 1.55f, -3.85f, -0.05f, -0.85f, 0.6f, -1.75f, 1.0f, -anim.earTwitchRad() * 0.7f, primary, 0x1E1C24);
        if (entry.hasHelmet()) {
            drawMiniHelmet(ps, out, entry.helmetColor());
        }
    }

    private static void drawEar(
            PoseStack ps,
            QuadList out,
            float px,
            float py,
            float pz,
            float x0,
            float x1,
            float topY,
            float depth,
            float twitchRad,
            int outerRgb,
            int innerRgb) {
        ps.pushPose();
        ps.translate(px * PIXEL, py * PIXEL, pz * PIXEL);
        ps.mulPose(Axis.ZP.rotation(twitchRad));
        box(ps, out, x0, topY, -depth * 0.5f, x1, 0.1f, depth * 0.5f, PetBackAccessoryTextures.FUR_BASE, outerRgb);
        box(ps, out, x0 * 0.6f, topY * 0.72f, depth * 0.25f, x1 * 0.6f, -0.1f, depth * 0.62f, PetBackAccessoryTextures.FUR_BASE, innerRgb);
        ps.popPose();
    }

    private static void drawMiniHelmet(PoseStack ps, QuadList out, int helmetRgb) {
        int col = helmetRgb != 0 ? helmetRgb : 0x52B8FF;
        // Sleek low-profile explorer cap nestled cleanly between the ears
        box(ps, out, -1.65f, -4.45f, -1.85f, 1.65f, -3.55f, 1.95f, PetBackAccessoryTextures.IRON_METAL, col);
        box(ps, out, -1.75f, -3.72f, 1.85f, 1.75f, -3.32f, 2.55f, PetBackAccessoryTextures.IRON_METAL, col);
    }

    private static void drawBlinkingEyes(
            PoseStack ps,
            QuadList out,
            float rx,
            float lx,
            float topY,
            float frontZ,
            float size,
            float blinkScaleY) {
        float half = size * 0.5f;
        float cy = topY + half;
        drawSingleEye(ps, out, rx + half, cy, frontZ, size, blinkScaleY);
        drawSingleEye(ps, out, lx + half, cy, frontZ, size, blinkScaleY);
    }

    private static void drawSingleEye(
            PoseStack ps,
            QuadList out,
            float cx,
            float cy,
            float z,
            float size,
            float blinkScaleY) {
        float halfW = size * 0.5f;
        float halfH = Math.max(0.08f, halfW * blinkScaleY);
        box(
                ps,
                out,
                cx - halfW,
                cy - halfH,
                z - 0.1f,
                cx + halfW,
                cy + halfH,
                z + 0.18f,
                PetBackAccessoryTextures.CUTE_EYE,
                0xFFFFFF);
    }

    private static void buildAquariumTank(
            PoseStack ps,
            BackEntry entry,
            PetMotionSample anim,
            QuadList opaqueOut,
            QuadList translucentOut) {
        // Riveted oxidized-copper base tray & ventilated top lid bezel + brass cap
        box(ps, opaqueOut, -5.0f, 9.3f, 2.1f, 5.0f, 10.4f, 9.4f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);
        box(ps, opaqueOut, -5.0f, 0.6f, 2.1f, 5.0f, 1.55f, 9.4f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);
        box(ps, opaqueOut, -1.7f, 0.0f, 4.4f, 1.7f, 0.65f, 7.1f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);

        // 4 Slim corner pillars so interior glass window is unobstructed
        box(ps, opaqueOut, -5.0f, 1.5f, 2.1f, -4.15f, 9.35f, 2.95f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);
        box(ps, opaqueOut, 4.15f, 1.5f, 2.1f, 5.0f, 9.35f, 2.95f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);
        box(ps, opaqueOut, -5.0f, 1.5f, 8.55f, -4.15f, 9.35f, 9.4f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);
        box(ps, opaqueOut, 4.15f, 1.5f, 8.55f, 5.0f, 9.35f, 9.4f, PetBackAccessoryTextures.OXIDIZED_COPPER, 0xFFFFFF);

        // Seabed golden sand
        box(ps, opaqueOut, -4.25f, 8.25f, 2.9f, 4.25f, 9.35f, 8.6f, PetBackAccessoryTextures.SEABED_SAND, 0xFFFFFF);

        // Cool violet/purple reef coral on bottom-left (+X) so pink Axolotl & orange Fish pop
        box(ps, opaqueOut, 2.3f, 6.6f, 4.4f, 3.25f, 8.3f, 5.35f, PetBackAccessoryTextures.CORAL_POLYP, 0x8A56C2);
        box(ps, opaqueOut, 1.7f, 6.0f, 4.6f, 2.5f, 7.2f, 5.45f, PetBackAccessoryTextures.CORAL_POLYP, 0x6E42A8);
        box(ps, opaqueOut, 2.9f, 5.8f, 4.8f, 3.65f, 7.0f, 5.65f, PetBackAccessoryTextures.CORAL_POLYP, 0x8A56C2);
        box(ps, opaqueOut, 0.5f, 7.3f, 4.2f, 1.15f, 8.3f, 4.95f, PetBackAccessoryTextures.KELP_LEAF, 0x76BF46);

        // Two swaying green kelp stalks on right (-X)
        drawKelpStalk(ps, opaqueOut, -3.25f, 8.3f, 4.3f, 2.7f, anim.kelpSwayRad());
        drawKelpStalk(ps, opaqueOut, -2.20f, 8.3f, 4.8f, 2.0f, -anim.kelpSwayRad() * 0.8f);

        // Animated swimming aquatic pet scaled up & brought forward toward the clear viewing glass
        boolean isFish = PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH.equals(entry.species());
        ps.pushPose();
        ps.translate(
                (anim.swimX() * 0.85f) * PIXEL,
                (4.75f + anim.swimY() * 0.85f) * PIXEL,
                ((isFish ? 6.65f : 6.45f) + anim.swimZ() * 0.50f) * PIXEL);
        if (isFish) {
            // Swim mostly broadside/3-4 across the tank so iconic striped silhouette shines
            ps.mulPose(Axis.YP.rotation((float) Math.toRadians(72.0) + anim.swimYawRad() * 0.25f));
            ps.scale(1.40f, 1.40f, 1.40f);
            buildChibiTropicalFish(ps, opaqueOut, entry, anim);
        } else {
            // Face 3/4 toward rear viewing window (+Z) so smile, eyes & 6 feathery gills are unmistakable
            ps.mulPose(Axis.YP.rotation((float) Math.toRadians(28.0) + anim.swimYawRad() * 0.25f));
            ps.scale(1.35f, 1.35f, 1.35f);
            buildChibiAxolotl(ps, opaqueOut, entry, anim);
        }
        ps.popPose();

        // Translucent pass: 4 rising bubbles framed near left/right edges, deep aqua water BEHIND/AROUND pet, crystal-clear glass panes
        float[] bubbleXs = {-3.25f, -2.85f, 2.85f, 3.25f};
        float[] bubbleZs = {5.8f, 4.4f, 6.2f, 4.8f};
        float[] progress = anim.bubbleProgress();
        for (int i = 0; i < 4; i++) {
            float p = i < progress.length ? progress[i] : 0.0f;
            float by = 7.9f - p * 5.5f;
            float bx = bubbleXs[i] + (float) Math.sin(p * Math.PI * 3.0 + i) * 0.16f;
            float r = (i % 2 == 0) ? 0.34f : 0.26f;
            box(
                    ps,
                    translucentOut,
                    bx - r,
                    by - r,
                    bubbleZs[i] - r,
                    bx + r,
                    by + r,
                    bubbleZs[i] + r,
                    PetBackAccessoryTextures.AIR_BUBBLE,
                    0xFFFFFF);
        }

        // Rich deep turquoise ocean water on back/sides/top/bottom ONLY (omits camera-facing FACE_BACK so zero milky veil!)
        boxFaces(
                ps,
                translucentOut,
                -4.22f,
                2.1f,
                2.92f,
                4.22f,
                8.25f,
                8.58f,
                PetBackAccessoryTextures.AQUA_WATER,
                0x0F7EC4,
                150,
                FACE_ALL & ~FACE_BACK);

        // Thin specular glass panes on all 4 sides
        box(ps, translucentOut, -4.45f, 1.55f, 8.85f, 4.45f, 9.30f, 9.02f, PetBackAccessoryTextures.AQUA_GLASS, 0xFFFFFF);
        box(ps, translucentOut, -4.45f, 1.55f, 2.48f, 4.45f, 9.30f, 2.65f, PetBackAccessoryTextures.AQUA_GLASS, 0xFFFFFF);
        box(ps, translucentOut, -4.52f, 1.55f, 2.65f, -4.35f, 9.30f, 8.85f, PetBackAccessoryTextures.AQUA_GLASS, 0xFFFFFF);
        box(ps, translucentOut, 4.35f, 1.55f, 2.65f, 4.52f, 9.30f, 8.85f, PetBackAccessoryTextures.AQUA_GLASS, 0xFFFFFF);
    }

    private static void drawKelpStalk(
            PoseStack ps, QuadList out, float x, float baseY, float z, float height, float swayRad) {
        ps.pushPose();
        ps.translate(x * PIXEL, baseY * PIXEL, z * PIXEL);
        ps.mulPose(Axis.ZP.rotation(swayRad));
        box(ps, out, -0.35f, -height, -0.25f, 0.35f, 0.0f, 0.25f, PetBackAccessoryTextures.KELP_LEAF, 0xFFFFFF);
        ps.translate(0.0f, -height * PIXEL, 0.0f);
        ps.mulPose(Axis.ZP.rotation(swayRad * 0.8f));
        box(ps, out, -0.32f, -height * 0.85f, -0.22f, 0.32f, 0.0f, 0.22f, PetBackAccessoryTextures.KELP_LEAF, 0xFFFFFF);
        ps.popPose();
    }

    private static void buildChibiAxolotl(
            PoseStack ps, QuadList out, BackEntry entry, PetMotionSample anim) {
        int bodyCol = boostVivid(resolvePrimaryColor(PetBackAccessorySnapshot.SPECIES_AXOLOTL, entry.primaryColor()), 1.15f);
        int bellyCol = resolveSecondaryColor(PetBackAccessorySnapshot.SPECIES_AXOLOTL, entry.secondaryColor());
        int gillCol = boostVivid(resolveAccentColor(PetBackAccessorySnapshot.SPECIES_AXOLOTL, entry.accentColor()), 1.25f);

        // Wide smiling chibi head (+Z forward), crisp jet-black eyes & happy smile
        box(ps, out, -1.42f, -1.05f, 0.30f, 1.42f, 0.88f, 1.95f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        drawBlinkingEyes(ps, out, -1.08f, 0.48f, -0.70f, 1.90f, 0.56f, anim.blinkScaleY());
        box(ps, out, -0.62f, 0.25f, 1.86f, 0.62f, 0.45f, 2.02f, PetBackAccessoryTextures.CHARCOAL_DARK, 0xFFFFFF);

        // 6 Bold hot-magenta feathery gills (3 generous fronds per side) fluttering gently
        for (int side : new int[] {-1, 1}) {
            ps.pushPose();
            ps.translate((side * 1.40f) * PIXEL, -0.15f * PIXEL, 1.05f * PIXEL);
            ps.mulPose(Axis.YP.rotation(side * anim.finFlutterRad() * 0.45f));
            float gx0 = side < 0 ? -1.25f : 0.0f;
            float gx1 = side < 0 ? 0.0f : 1.25f;
            box(ps, out, gx0, -1.05f, -0.22f, gx1, -0.50f, 0.28f, PetBackAccessoryTextures.CORAL_POLYP, gillCol);
            box(ps, out, gx0 * 1.15f, -0.32f, -0.22f, gx1 * 1.15f, 0.22f, 0.28f, PetBackAccessoryTextures.CORAL_POLYP, gillCol);
            box(ps, out, gx0 * 0.95f, 0.38f, -0.22f, gx1 * 0.95f, 0.88f, 0.28f, PetBackAccessoryTextures.CORAL_POLYP, gillCol);
            ps.popPose();
        }

        // Sleek chibi body & soft belly
        box(ps, out, -0.92f, -0.62f, -1.25f, 0.92f, 0.82f, 0.42f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        box(ps, out, -0.74f, 0.42f, -1.18f, 0.74f, 0.88f, 0.32f, PetBackAccessoryTextures.FUR_BASE, bellyCol);

        // 4 Tiny paddling stubby legs
        float legSwing = anim.finFlutterRad() * 0.4f;
        for (float lz : new float[] {-0.98f, 0.05f}) {
            box(ps, out, -1.42f, 0.32f + legSwing, lz - 0.24f, -0.82f, 1.08f + legSwing, lz + 0.24f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
            box(ps, out, 0.82f, 0.32f - legSwing, lz - 0.24f, 1.42f, 1.08f - legSwing, lz + 0.24f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        }

        // Wiggling dorsal-finned ribbon tail
        ps.pushPose();
        ps.translate(0.0f, 0.05f * PIXEL, -1.20f * PIXEL);
        ps.mulPose(Axis.YP.rotation(anim.tailWagRad() * 0.55f));
        box(ps, out, -0.28f, -0.45f, -1.35f, 0.28f, 0.55f, 0.0f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        box(ps, out, -0.10f, -0.95f, -1.55f, 0.10f, 0.85f, -0.08f, PetBackAccessoryTextures.CORAL_POLYP, gillCol);
        ps.popPose();
    }

    private static void buildChibiTropicalFish(
            PoseStack ps, QuadList out, BackEntry entry, PetMotionSample anim) {
        int bodyCol = boostVivid(resolvePrimaryColor(PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH, entry.primaryColor()), 1.22f);
        int stripeCol = resolveSecondaryColor(PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH, entry.secondaryColor());
        int trimCol = resolveAccentColor(PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH, entry.accentColor());
        int darkTrim = 0x1E242B;

        // Sleek clownfish body with crisp white vertical band flanked by thin charcoal trim strips
        box(ps, out, -0.82f, -1.12f, 0.68f, 0.82f, 1.12f, 1.85f, PetBackAccessoryTextures.FISH_SCALE, bodyCol);
        box(ps, out, -0.86f, -1.15f, 0.52f, 0.86f, 1.15f, 0.68f, PetBackAccessoryTextures.CHARCOAL_DARK, darkTrim);
        box(ps, out, -0.89f, -1.17f, -0.12f, 0.89f, 1.17f, 0.52f, PetBackAccessoryTextures.FUR_BASE, stripeCol);
        box(ps, out, -0.86f, -1.15f, -0.28f, 0.86f, 1.15f, -0.12f, PetBackAccessoryTextures.CHARCOAL_DARK, darkTrim);
        box(ps, out, -0.82f, -1.08f, -1.22f, 0.82f, 1.08f, -0.28f, PetBackAccessoryTextures.FISH_SCALE, bodyCol);

        // Top dorsal fin
        box(ps, out, -0.14f, -1.85f, -0.95f, 0.14f, -1.05f, 0.95f, PetBackAccessoryTextures.FISH_SCALE, trimCol);

        // Side eyes (both left & right sides so clearly visible from any angle!)
        float eyeHalfH = Math.max(0.08f, 0.28f * anim.blinkScaleY());
        box(ps, out, -0.98f, -0.55f - eyeHalfH, 1.0f, -0.80f, -0.55f + eyeHalfH, 1.55f, PetBackAccessoryTextures.CUTE_EYE, 0xFFFFFF);
        box(ps, out, 0.80f, -0.55f - eyeHalfH, 1.0f, 0.98f, -0.55f + eyeHalfH, 1.55f, PetBackAccessoryTextures.CUTE_EYE, 0xFFFFFF);

        // Fluttering pectoral side fins
        for (int side : new int[] {-1, 1}) {
            ps.pushPose();
            ps.translate((side * 0.88f) * PIXEL, 0.25f * PIXEL, 0.35f * PIXEL);
            ps.mulPose(Axis.YP.rotation(side * (0.45f + anim.finFlutterRad())));
            box(ps, out, side < 0 ? -0.95f : 0.0f, -0.45f, -0.45f, side < 0 ? 0.0f : 0.95f, 0.45f, 0.35f, PetBackAccessoryTextures.FISH_SCALE, stripeCol);
            ps.popPose();
        }

        // Waving forked tail fin
        ps.pushPose();
        ps.translate(0.0f, 0.0f, -1.25f * PIXEL);
        ps.mulPose(Axis.YP.rotation(anim.tailWagRad() * 0.65f));
        box(ps, out, -0.15f, -1.05f, -1.35f, 0.15f, 1.05f, 0.0f, PetBackAccessoryTextures.FISH_SCALE, trimCol);
        box(ps, out, -0.165f, -0.85f, -1.25f, 0.165f, 0.85f, -0.15f, PetBackAccessoryTextures.FISH_SCALE, stripeCol);
        ps.popPose();
    }

    private static void buildPerchCage(
            PoseStack ps, BackEntry entry, PetMotionSample anim, QuadList out) {
        // Wooden base + tiny seed pouch charm
        box(ps, out, -4.5f, 8.85f, 2.2f, 4.5f, 10.1f, 8.8f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);
        box(ps, out, -5.2f, 7.2f, 4.6f, -4.45f, 8.9f, 6.2f, PetBackAccessoryTextures.SEED_POUCH, 0xFFFFFF);

        // Slim brass open-arch cage bars (open view for parrot)
        box(ps, out, -4.35f, 1.4f, 2.35f, -3.80f, 8.9f, 2.90f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, 3.80f, 1.4f, 2.35f, 4.35f, 8.9f, 2.90f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, -4.35f, 1.4f, 8.10f, -3.80f, 8.9f, 8.65f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, 3.80f, 1.4f, 8.10f, 4.35f, 8.9f, 8.65f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        // Top arch & hanging ring
        box(ps, out, -4.35f, 0.9f, 2.35f, 4.35f, 1.45f, 2.95f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, -4.35f, 0.9f, 8.05f, 4.35f, 1.45f, 8.65f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, -4.35f, 0.9f, 2.90f, -3.80f, 1.45f, 8.10f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, 3.80f, 0.9f, 2.90f, 4.35f, 1.45f, 8.10f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        box(ps, out, -1.1f, 0.25f, 5.15f, 1.1f, 0.95f, 5.85f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);

        // Horizontal wooden dowel perch
        box(ps, out, -3.85f, 6.55f, 5.1f, 3.85f, 7.25f, 5.85f, PetBackAccessoryTextures.OAK_PLANKS, 0xFFFFFF);

        // Perched chibi Parrot facing outward (+Z) with 15 deg 3/4 turn
        int bodyCol = resolvePrimaryColor(PetBackAccessorySnapshot.SPECIES_PARROT, entry.primaryColor());
        int wingCol = resolveSecondaryColor(PetBackAccessorySnapshot.SPECIES_PARROT, entry.secondaryColor());
        int crestCol = resolveAccentColor(PetBackAccessorySnapshot.SPECIES_PARROT, entry.accentColor());

        ps.pushPose();
        ps.translate(0.0f, 6.55f * PIXEL, 5.45f * PIXEL);
        ps.mulPose(Axis.YP.rotation((float) Math.toRadians(15.0)));

        // Tiny claws gripping perch
        box(ps, out, -1.15f, -0.35f, -0.3f, -0.55f, 0.35f, 0.7f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xD4A857);
        box(ps, out, 0.55f, -0.35f, -0.3f, 1.15f, 0.35f, 0.7f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xD4A857);

        // Plump chibi torso
        box(ps, out, -1.45f, -3.55f, -1.25f, 1.45f, -0.25f, 1.35f, PetBackAccessoryTextures.FUR_BASE, bodyCol);

        // Fluttering folded wings
        for (int side : new int[] {-1, 1}) {
            ps.pushPose();
            ps.translate((side * 1.45f) * PIXEL, -3.1f * PIXEL, 0.0f);
            ps.mulPose(Axis.ZP.rotation(side * Math.abs(anim.finFlutterRad()) * 0.45f));
            box(ps, out, side < 0 ? -0.55f : 0.0f, 0.0f, -1.1f, side < 0 ? 0.0f : 0.55f, 2.65f, 0.95f, PetBackAccessoryTextures.FUR_BASE, wingCol);
            ps.popPose();
        }

        // Tail feathers hanging below perch
        ps.pushPose();
        ps.translate(0.0f, -0.35f * PIXEL, -1.1f * PIXEL);
        ps.mulPose(Axis.XP.rotation(0.25f + anim.tailWagRad() * 0.25f));
        box(ps, out, -0.65f, 0.0f, -0.35f, 0.65f, 2.35f, 0.35f, PetBackAccessoryTextures.FUR_BASE, wingCol);
        ps.popPose();

        // Bobbing head, curved beak, crest, blinking eyes
        ps.pushPose();
        ps.translate(0.0f, -3.55f * PIXEL, 0.1f * PIXEL);
        ps.mulPose(Axis.YP.rotation(anim.headYawRad()));
        ps.mulPose(Axis.XP.rotation(anim.headPitchRad()));
        box(ps, out, -1.4f, -2.55f, -1.3f, 1.4f, 0.0f, 1.45f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        // Crest
        box(ps, out, -0.3f, -3.85f, -0.85f, 0.3f, -2.45f, 0.75f, PetBackAccessoryTextures.FUR_BASE, crestCol);
        // Curved two-part beak
        box(ps, out, -0.55f, -1.45f, 1.40f, 0.55f, -0.65f, 2.45f, PetBackAccessoryTextures.BONE_IVORY, 0xF5D26B);
        box(ps, out, -0.42f, -0.75f, 1.95f, 0.42f, -0.25f, 2.45f, PetBackAccessoryTextures.CHARCOAL_DARK, 0xFFFFFF);
        drawBlinkingEyes(ps, out, -1.25f, 0.65f, -1.95f, 1.40f, 0.60f, anim.blinkScaleY());
        ps.popPose();

        ps.popPose();
    }

    private static void buildFairyLantern(
            PoseStack ps,
            BackEntry entry,
            PetMotionSample anim,
            QuadList opaqueOut,
            QuadList translucentOut) {
        // Dark-iron & gold open lantern frame
        box(ps, opaqueOut, -4.5f, 9.15f, 2.2f, 4.5f, 10.2f, 8.8f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);
        box(ps, opaqueOut, -4.5f, 0.9f, 2.2f, 4.5f, 1.75f, 8.8f, PetBackAccessoryTextures.DARK_OAK_FRAME, 0xFFFFFF);
        box(ps, opaqueOut, -2.1f, 0.35f, 4.0f, 2.1f, 0.95f, 7.0f, PetBackAccessoryTextures.BRASS_BUCKLE, 0xFFFFFF);
        // 4 slim iron corner bars
        box(ps, opaqueOut, -4.4f, 1.7f, 2.3f, -3.75f, 9.2f, 2.95f, PetBackAccessoryTextures.IRON_METAL, 0xFFFFFF);
        box(ps, opaqueOut, 3.75f, 1.7f, 2.3f, 4.4f, 9.2f, 2.95f, PetBackAccessoryTextures.IRON_METAL, 0xFFFFFF);
        box(ps, opaqueOut, -4.4f, 1.7f, 8.05f, -3.75f, 9.2f, 8.7f, PetBackAccessoryTextures.IRON_METAL, 0xFFFFFF);
        box(ps, opaqueOut, 3.75f, 1.7f, 8.05f, 4.4f, 9.2f, 8.7f, PetBackAccessoryTextures.IRON_METAL, 0xFFFFFF);

        // Glowing amethyst crystal cluster at lantern base
        box(ps, opaqueOut, -1.4f, 7.5f, 4.5f, 0.1f, 9.2f, 6.0f, PetBackAccessoryTextures.AMETHYST, 0xFFFFFF);
        box(ps, opaqueOut, 0.3f, 7.9f, 5.2f, 1.6f, 9.2f, 6.5f, PetBackAccessoryTextures.AMETHYST, 0xFFFFFF);
        box(ps, opaqueOut, -0.5f, 6.9f, 5.6f, 0.7f, 9.2f, 6.8f, PetBackAccessoryTextures.AMETHYST, 0xFFFFFF);

        // Hovering chibi Allay inside lantern
        int bodyCol = resolvePrimaryColor(PetBackAccessorySnapshot.SPECIES_ALLAY, entry.primaryColor());
        int glowCol = resolveSecondaryColor(PetBackAccessorySnapshot.SPECIES_ALLAY, entry.secondaryColor());

        ps.pushPose();
        ps.translate(0.0f, (5.2f + anim.hoverY()) * PIXEL, 5.5f * PIXEL);
        ps.mulPose(Axis.YP.rotation((float) Math.toRadians(10.0) + anim.headYawRad() * 0.5f));

        // Cute glowing chibi body + tiny outstretched arms
        box(ps, opaqueOut, -1.0f, -0.3f, -0.8f, 1.0f, 1.85f, 0.9f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        box(ps, opaqueOut, -1.85f, -0.15f, -0.25f, -0.95f, 0.55f, 1.15f, PetBackAccessoryTextures.FUR_BASE, glowCol);
        box(ps, opaqueOut, 0.95f, -0.15f, -0.25f, 1.85f, 0.55f, 1.15f, PetBackAccessoryTextures.FUR_BASE, glowCol);

        // Big chibi Allay head & bright eyes
        ps.pushPose();
        ps.translate(0.0f, -0.35f * PIXEL, 0.0f);
        ps.mulPose(Axis.YP.rotation(anim.headYawRad() * 0.7f));
        ps.mulPose(Axis.XP.rotation(anim.headPitchRad()));
        box(ps, opaqueOut, -1.65f, -3.15f, -1.45f, 1.65f, 0.05f, 1.65f, PetBackAccessoryTextures.FUR_BASE, bodyCol);
        drawBlinkingEyes(ps, opaqueOut, -1.2f, 0.55f, -2.0f, 1.60f, 0.65f, anim.blinkScaleY());
        ps.popPose();

        // Fluttering translucent fairy wings in translucent pass
        for (int side : new int[] {-1, 1}) {
            ps.pushPose();
            ps.translate((side * 0.75f) * PIXEL, 0.1f * PIXEL, -0.85f * PIXEL);
            ps.mulPose(Axis.YP.rotation(side * (0.45f + anim.finFlutterRad() * 1.1f)));
            box(
                    ps,
                    translucentOut,
                    side < 0 ? -2.35f : 0.0f,
                    -1.45f,
                    -0.12f,
                    side < 0 ? 0.0f : 2.35f,
                    1.15f,
                    0.12f,
                    PetBackAccessoryTextures.FAIRY_WING,
                    0xFFFFFF);
            ps.popPose();
        }

        ps.popPose();
    }

    private static void drawMuzzleBox(
            PoseStack ps,
            QuadList out,
            float x0,
            float y0,
            float z0,
            float x1,
            float y1,
            float z1,
            int rgb) {
        boxFaces(ps, out, x0, y0, z0, x1, y1, z1, PetBackAccessoryTextures.SNOUT_NOSE, rgb, 255, FACE_BACK);
        boxFaces(ps, out, x0, y0, z0, x1, y1, z1, PetBackAccessoryTextures.FUR_BASE, rgb, 255, FACE_ALL & ~FACE_BACK);
    }

    private static void box(
            PoseStack ps,
            QuadList out,
            float x0,
            float y0,
            float z0,
            float x1,
            float y1,
            float z1,
            Tile tile,
            int rgb) {
        boxFaces(ps, out, x0, y0, z0, x1, y1, z1, tile, rgb, 255, FACE_ALL);
    }

    private static void boxFaces(
            PoseStack ps,
            QuadList out,
            float ax0,
            float ay0,
            float az0,
            float ax1,
            float ay1,
            float az1,
            Tile tile,
            int rgb,
            int alpha,
            int faceMask) {
        float x0 = Math.min(ax0, ax1) * PIXEL;
        float x1 = Math.max(ax0, ax1) * PIXEL;
        float y0 = Math.min(ay0, ay1) * PIXEL;
        float y1 = Math.max(ay0, ay1) * PIXEL;
        float z0 = Math.min(az0, az1) * PIXEL;
        float z1 = Math.max(az0, az1) * PIXEL;

        Matrix4f m = ps.last().pose();
        Matrix3f nm = ps.last().normal();
        Vector3f p000 = m.transformPosition(x0, y0, z0, new Vector3f());
        Vector3f p100 = m.transformPosition(x1, y0, z0, new Vector3f());
        Vector3f p110 = m.transformPosition(x1, y1, z0, new Vector3f());
        Vector3f p010 = m.transformPosition(x0, y1, z0, new Vector3f());
        Vector3f p001 = m.transformPosition(x0, y0, z1, new Vector3f());
        Vector3f p101 = m.transformPosition(x1, y0, z1, new Vector3f());
        Vector3f p111 = m.transformPosition(x1, y1, z1, new Vector3f());
        Vector3f p011 = m.transformPosition(x0, y1, z1, new Vector3f());

        float u0 = tile.u0();
        float v0 = tile.v0();
        float u1 = tile.u1();
        float v1 = tile.v1();

        if ((faceMask & FACE_TOP) != 0) {
            Vector3f n = nm.transform(0f, -1f, 0f, new Vector3f()).normalize();
            emit(out, p000, u0, v0, p100, u1, v0, p101, u1, v1, p001, u0, v1, n, shade(rgb, alpha, 1.00f));
        }
        if ((faceMask & FACE_BOTTOM) != 0) {
            Vector3f n = nm.transform(0f, 1f, 0f, new Vector3f()).normalize();
            emit(out, p011, u0, v0, p111, u1, v0, p110, u1, v1, p010, u0, v1, n, shade(rgb, alpha, 0.74f));
        }
        if ((faceMask & FACE_BACK) != 0) {
            Vector3f n = nm.transform(0f, 0f, 1f, new Vector3f()).normalize();
            emit(out, p001, u1, v0, p101, u0, v0, p111, u0, v1, p011, u1, v1, n, shade(rgb, alpha, 0.94f));
        }
        if ((faceMask & FACE_FRONT) != 0) {
            Vector3f n = nm.transform(0f, 0f, -1f, new Vector3f()).normalize();
            emit(out, p100, u1, v0, p000, u0, v0, p010, u0, v1, p110, u1, v1, n, shade(rgb, alpha, 0.92f));
        }
        if ((faceMask & FACE_LEFT) != 0) {
            Vector3f n = nm.transform(1f, 0f, 0f, new Vector3f()).normalize();
            emit(out, p101, u1, v0, p100, u0, v0, p110, u0, v1, p111, u1, v1, n, shade(rgb, alpha, 0.86f));
        }
        if ((faceMask & FACE_RIGHT) != 0) {
            Vector3f n = nm.transform(-1f, 0f, 0f, new Vector3f()).normalize();
            emit(out, p000, u1, v0, p001, u0, v0, p011, u0, v1, p010, u1, v1, n, shade(rgb, alpha, 0.86f));
        }
    }

    private static void emit(
            QuadList out,
            Vector3f a,
            float u0,
            float v0,
            Vector3f b,
            float u1,
            float v1,
            Vector3f c,
            float u2,
            float v2,
            Vector3f d,
            float u3,
            float v3,
            Vector3f n,
            int argb) {
        out.addQuad(
                a.x, a.y, a.z, u0, v0,
                b.x, b.y, b.z, u1, v1,
                c.x, c.y, c.z, u2, v2,
                d.x, d.y, d.z, u3, v3,
                n.x, n.y, n.z,
                argb);
    }

    private static int shade(int rgb, int alpha, float factor) {
        int r = Math.min(255, Math.max(0, Math.round(((rgb >>> 16) & 0xFF) * factor)));
        int g = Math.min(255, Math.max(0, Math.round(((rgb >>> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, Math.round((rgb & 0xFF) * factor)));
        return ((alpha & 0xFF) << 24) | (r << 16) | (g << 8) | b;
    }

    private static int resolvePrimaryColor(String species, int color) {
        if (color != 0) {
            return color;
        }
        return switch (species) {
            case PetBackAccessorySnapshot.SPECIES_CAT -> 0xE38B40;
            case PetBackAccessorySnapshot.SPECIES_FOX -> 0xE06B26;
            case PetBackAccessorySnapshot.SPECIES_PARROT -> 0xD62E2E;
            case PetBackAccessorySnapshot.SPECIES_ALLAY -> 0x5AE3FF;
            case PetBackAccessorySnapshot.SPECIES_AXOLOTL -> 0xFFA3CC;
            case PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH -> 0xFF6A1A;
            default -> 0xDCDCE0;
        };
    }

    private static int resolveSecondaryColor(String species, int color) {
        if (color != 0) {
            return color;
        }
        return switch (species) {
            case PetBackAccessorySnapshot.SPECIES_PARROT -> 0x2E74D6;
            case PetBackAccessorySnapshot.SPECIES_ALLAY -> 0x9FF4FF;
            case PetBackAccessorySnapshot.SPECIES_AXOLOTL -> 0xFFD9EA;
            case PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH -> 0xFFFFFF;
            default -> 0xF5F1E8;
        };
    }

    private static int resolveAccentColor(String species, int color) {
        if (color != 0) {
            return color;
        }
        return switch (species) {
            case PetBackAccessorySnapshot.SPECIES_FOX -> 0x221E24;
            case PetBackAccessorySnapshot.SPECIES_PARROT -> 0xF2C230;
            case PetBackAccessorySnapshot.SPECIES_ALLAY -> 0xB8F8FF;
            case PetBackAccessorySnapshot.SPECIES_AXOLOTL -> 0xEB2D7F;
            case PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH -> 0x1E242B;
            default -> 0xD63B3B;
        };
    }

    private static int boostVivid(int rgb, float satFactor) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        float avg = (r + g + b) / 3.0f;
        int nr = Math.min(255, Math.max(0, Math.round(avg + (r - avg) * satFactor)));
        int ng = Math.min(255, Math.max(0, Math.round(avg + (g - avg) * satFactor)));
        int nb = Math.min(255, Math.max(0, Math.round(avg + (b - avg) * satFactor)));
        return (nr << 16) | (ng << 8) | nb;
    }
}
