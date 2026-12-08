package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * Pre-baked chunky, pixel-aligned Minecraft-block-style 3D carrier and aquarium geometry in
 * {@code PlayerModel.body} space using authentic vanilla {@code minecraft:textures/block/*.png}
 * assets.
 *
 * <p>All static meshes and animated aquarium strip frames are pre-baked once so rendering at 144
 * FPS incurs zero per-frame geometry allocation, zero coplanar z-fighting, and strictly outward
 * CCW winding ({@code dot((B - A) x (C - B), N) > 0}).
 */
public final class PetBackAccessoryGeometry {
    public static final float PIXEL = 1.0f / 16.0f;

    private static final int FACE_TOP = 1 << 0;
    private static final int FACE_BOTTOM = 1 << 1;
    private static final int FACE_BACK = 1 << 2;
    private static final int FACE_FRONT = 1 << 3;
    private static final int FACE_LEFT = 1 << 4;
    private static final int FACE_RIGHT = 1 << 5;
    private static final int FACE_ALL = 0x3F;
    private static final int FACE_AQUA_WATER =
            FACE_TOP | FACE_BOTTOM | FACE_FRONT | FACE_LEFT | FACE_RIGHT;
    private static final int FACE_GLASS_OUTER = FACE_TOP | FACE_BACK | FACE_LEFT | FACE_RIGHT;
    private static final int FACE_CAGE_WALLS = FACE_BACK | FACE_LEFT | FACE_RIGHT;

    private static final CarrierMesh HARNESS_MESH = buildShoulderHarnessMesh();
    private static final CarrierMesh BONESY_CRATE_MESH = buildBonesyCrateMesh();
    private static final CarrierMesh WOVEN_BASKET_MESH = buildWovenBasketMesh();
    private static final CarrierMesh PERCH_CAGE_MESH = buildPerchCageMesh();
    private static final CarrierMesh FAIRY_LANTERN_MESH = buildFairyLanternMesh();
    private static final CarrierMesh AQUARIUM_STATIC_MESH = buildAquariumStaticMesh();
    private static final CarrierMesh FRONT_AQUA_BOWL_MESH = buildFrontAquaBowlMesh();
    private static final TexturedBatch[] KELP_FRAMES = buildKelpFrames();
    private static final TexturedBatch[] WATER_FRAMES = buildWaterFrames();
    private static final TexturedBatch[] FRONT_AQUA_WATER_FRAMES = buildFrontAquaWaterFrames();

    private PetBackAccessoryGeometry() {}

    public record BatchKey(Identifier texture, boolean translucent) {}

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

    public record TexturedBatch(Identifier texture, boolean translucent, QuadList quads) {}

    public static final class CarrierMesh {
        private final List<TexturedBatch> frozenBatches;
        private final int quadCount;

        private CarrierMesh(Map<BatchKey, QuadList> byKey) {
            List<TexturedBatch> list = new ArrayList<>(byKey.size());
            int total = 0;
            for (Map.Entry<BatchKey, QuadList> e : byKey.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    list.add(
                            new TexturedBatch(
                                    e.getKey().texture(), e.getKey().translucent(), e.getValue()));
                    total += e.getValue().size();
                }
            }
            this.frozenBatches = List.copyOf(list);
            this.quadCount = total;
        }

        public boolean isEmpty() {
            return quadCount == 0;
        }

        public List<TexturedBatch> batches() {
            return frozenBatches;
        }

        public int totalQuads() {
            return quadCount;
        }
    }

    private static final class MeshBuilder {
        private final Map<BatchKey, QuadList> byKey = new LinkedHashMap<>();

        QuadList batch(Identifier texture, boolean translucent) {
            return byKey.computeIfAbsent(new BatchKey(texture, translucent), k -> new QuadList(24));
        }

        CarrierMesh build() {
            return new CarrierMesh(byKey);
        }
    }

    public static CarrierMesh harnessMesh() {
        return HARNESS_MESH;
    }

    public static CarrierMesh staticCarrierMesh(String carrierStyle) {
        String style = carrierStyle == null ? "" : carrierStyle;
        return switch (style) {
            case PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK -> AQUARIUM_STATIC_MESH;
            case PetBackAccessorySnapshot.STYLE_WOVEN_BASKET -> WOVEN_BASKET_MESH;
            case PetBackAccessorySnapshot.STYLE_PERCH_CAGE -> PERCH_CAGE_MESH;
            case PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN -> FAIRY_LANTERN_MESH;
            default -> BONESY_CRATE_MESH;
        };
    }

    public static TexturedBatch aquariumKelpBatch(float ageTicks, boolean reduceMotion) {
        int frame = reduceMotion ? 0 : Math.floorMod((int) Math.floor(ageTicks * 0.25f), KELP_FRAMES.length);
        return KELP_FRAMES[frame];
    }

    public static TexturedBatch aquariumWaterBatch(float ageTicks, boolean reduceMotion) {
        int frame = reduceMotion ? 0 : Math.floorMod((int) Math.floor(ageTicks * 0.5f), WATER_FRAMES.length);
        return WATER_FRAMES[frame];
    }

    public static CarrierMesh frontAquaBowlMesh() {
        return FRONT_AQUA_BOWL_MESH;
    }

    public static TexturedBatch frontAquaWaterBatch(float ageTicks, boolean reduceMotion) {
        int frame = reduceMotion ? 0 : Math.floorMod((int) Math.floor(ageTicks * 0.5f), FRONT_AQUA_WATER_FRAMES.length);
        return FRONT_AQUA_WATER_FRAMES[frame];
    }

    private static CarrierMesh buildShoulderHarnessMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList strap = mb.batch(PetBackAccessoryTextures.BROWN_WOOL, false);
        QuadList buckle = mb.batch(PetBackAccessoryTextures.GOLD_BLOCK, false);

        // Flush top shoulder straps (tucked tightly onto shoulders — zero chin or sneak poke-up)
        boxPx(strap, -3.35f, -0.15f, -2.38f, -2.15f, 0.45f, 2.35f, 0xFFFFFFFF, FACE_ALL);
        boxPx(strap, 2.15f, -0.15f, -2.38f, 3.35f, 0.45f, 2.35f, 0xFFFFFFFF, FACE_ALL);

        // Clean vertical front chest straps (symmetrical, zero L-shaped bottom stubs)
        boxPx(strap, -3.35f, 0.45f, -2.38f, -2.15f, 8.15f, -2.02f, 0xFFFFFFFF, FACE_ALL);
        boxPx(strap, 2.15f, 0.45f, -2.38f, 3.35f, 8.15f, -2.02f, 0xFFFFFFFF, FACE_ALL);

        // Square Gold Block chest buckles mounted proud of chest straps (z=-2.62..-2.38)
        boxPx(buckle, -3.45f, 3.90f, -2.62f, -2.05f, 5.20f, -2.38f, 0xFFFFFFFF, FACE_ALL);
        boxPx(buckle, 2.05f, 3.90f, -2.62f, 3.45f, 5.20f, -2.38f, 0xFFFFFFFF, FACE_ALL);

        // Flush lower side torso anchor straps connecting to the backpack (tucked behind arms)
        boxPx(strap, -4.20f, 7.15f, -1.35f, -3.98f, 8.15f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(strap, 3.98f, 7.15f, -1.35f, 4.20f, 8.15f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        return mb.build();
    }

    private static CarrierMesh buildBonesyCrateMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList oak = mb.batch(PetBackAccessoryTextures.OAK_PLANKS, false);
        QuadList darkOak = mb.batch(PetBackAccessoryTextures.DARK_OAK_LOG, false);
        QuadList wool = mb.batch(PetBackAccessoryTextures.RED_WOOL, false);
        QuadList strap = mb.batch(PetBackAccessoryTextures.BROWN_WOOL, false);
        QuadList gold = mb.batch(PetBackAccessoryTextures.GOLD_BLOCK, false);
        QuadList bone = mb.batch(PetBackAccessoryTextures.BONE_BLOCK_SIDE, false);

        // Bottom plank (inset inside corner posts so zero coplanar faces)
        boxPx(oak, -4.45f, 9.20f, 2.15f, 4.45f, 10.20f, 8.75f, 0xFFFFFFFF, FACE_ALL);
        // Front wall (between front corner posts x=-3.80..3.80)
        boxPx(oak, -3.80f, 3.20f, 2.15f, 3.80f, 9.20f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        // Rear wall (between rear corner posts x=-3.80..3.80, below rim y=4.60..9.20)
        boxPx(oak, -3.80f, 4.60f, 7.95f, 3.80f, 9.20f, 8.75f, 0xFFFFFFFF, FACE_ALL);
        // Solid left & right oak walls (strictly between z=3.00..7.90 and y=4.15..9.20 — zero flank peek-through)
        boxPx(oak, -4.45f, 4.15f, 3.00f, -3.75f, 9.20f, 7.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oak, 3.75f, 4.15f, 3.00f, 4.45f, 9.20f, 7.90f, 0xFFFFFFFF, FACE_ALL);

        // 4 chunky Dark Oak log corner posts (proud by 0.10-0.35px so zero coplanar overlap)
        boxPx(darkOak, -4.80f, 3.00f, 2.00f, -3.80f, 10.30f, 3.00f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, 3.80f, 3.00f, 2.00f, 4.80f, 10.30f, 3.00f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, -4.80f, 4.15f, 7.90f, -3.80f, 10.30f, 8.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, 3.80f, 4.15f, 7.90f, 4.80f, 10.30f, 8.90f, 0xFFFFFFFF, FACE_ALL);

        // Vanilla Red Wool inner bed + cozy top rim (cleanly offset above walls)
        boxPx(wool, -3.70f, 7.10f, 3.00f, 3.70f, 9.20f, 7.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(wool, -3.85f, 3.75f, 7.75f, 3.85f, 4.60f, 8.98f, 0xFFFFFFFF, FACE_ALL);
        boxPx(wool, -4.65f, 3.35f, 3.05f, -3.65f, 4.15f, 7.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(wool, 3.65f, 3.35f, 3.05f, 4.65f, 4.15f, 7.85f, 0xFFFFFFFF, FACE_ALL);

        // Outer Brown Wool crate wrap band + Gold Block clasp (proud of z=8.90 and x=±4.80)
        boxPx(strap, -4.95f, 7.20f, 8.90f, 4.95f, 8.20f, 9.12f, 0xFFFFFFFF, FACE_ALL);
        boxPx(strap, -4.95f, 7.20f, 3.05f, -4.80f, 8.20f, 8.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(strap, 4.80f, 7.20f, 3.05f, 4.95f, 8.20f, 8.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(gold, -0.80f, 7.00f, 9.12f, 0.80f, 8.40f, 9.42f, 0xFFFFFFFF, FACE_ALL);

        // Chunky Bone Block badge on rear-left (proud of oak wall z=8.75)
        boxPx(bone, -3.35f, 5.45f, 8.75f, -1.65f, 6.25f, 9.22f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bone, -3.75f, 5.15f, 8.75f, -3.35f, 6.55f, 9.28f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bone, -1.65f, 5.15f, 8.75f, -1.25f, 6.55f, 9.28f, 0xFFFFFFFF, FACE_ALL);
        return mb.build();
    }

    private static CarrierMesh buildAquariumStaticMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList oxidizedCopper = mb.batch(PetBackAccessoryTextures.OXIDIZED_COPPER, false);
        QuadList copper = mb.batch(PetBackAccessoryTextures.COPPER_BLOCK, false);
        QuadList sand = mb.batch(PetBackAccessoryTextures.SAND, false);
        QuadList coral = mb.batch(PetBackAccessoryTextures.BUBBLE_CORAL, false);
        QuadList glass = mb.batch(PetBackAccessoryTextures.GLASS, false);

        // Top cap & base tray (strictly y=1.40..2.35 and y=9.35..10.30, proud of pillars by 0.05px)
        boxPx(oxidizedCopper, -4.85f, 9.35f, 2.05f, 4.85f, 10.30f, 9.15f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, -4.85f, 1.40f, 2.05f, 4.85f, 2.35f, 9.15f, 0xFFFFFFFF, FACE_ALL);
        // Top breather block handle (butts cleanly on top of y=1.40)
        boxPx(copper, -2.00f, 0.90f, 4.50f, 2.00f, 1.40f, 6.70f, 0xFFFFFFFF, FACE_ALL);

        // 4 chunky Oxidized Copper corner pillars (strictly between caps y=2.35..9.35)
        boxPx(oxidizedCopper, -4.80f, 2.35f, 2.10f, -3.95f, 9.35f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, 3.95f, 2.35f, 2.10f, 4.80f, 9.35f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, -4.80f, 2.35f, 8.20f, -3.95f, 9.35f, 9.05f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, 3.95f, 2.35f, 8.20f, 4.80f, 9.35f, 9.05f, 0xFFFFFFFF, FACE_ALL);

        // Solid backplate against player torso (strictly between front pillars x=-3.95..3.95)
        boxPx(oxidizedCopper, -3.95f, 2.35f, 2.15f, 3.95f, 9.35f, 2.75f, 0xFFE6F0F0, FACE_ALL);

        // Vanilla Sand seabed (strictly inside pillars & above base tray)
        boxPx(sand, -3.95f, 8.35f, 2.75f, 3.95f, 9.35f, 8.20f, 0xFFFFFFFF, FACE_ALL);

        // Vanilla cross-plane Bubble Coral tucked neatly in viewer's left corner (+X)
        crossPlant(coral, 2.95f, 6.45f, 8.35f, 5.25f, 1.15f, 0.0f, 0.0f, 1.0f, 1.0f, 0xFFFFFFFF);

        // Iconic vanilla Minecraft Glass walls (inset slightly from pillar outer edges -> zero z-fight)
        boxUv(
                glass,
                -4.35f,
                2.38f,
                2.78f,
                4.35f,
                9.32f,
                8.62f,
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                0xFFFFFFFF,
                FACE_GLASS_OUTER);
        return mb.build();
    }

    private static TexturedBatch[] buildKelpFrames() {
        int count = PetBackAccessoryTextures.KELP_PLANT_FRAMES;
        TexturedBatch[] frames = new TexturedBatch[count];
        for (int f = 0; f < count; f++) {
            QuadList q = new QuadList(4);
            float v0 = PetBackAccessoryTextures.stripFrameV0(f, count);
            float v1 = PetBackAccessoryTextures.stripFrameV1(f, count);
            // Tucked neatly in viewer's right corner (-X) with generous room for centered pet
            crossPlant(q, -3.05f, 4.75f, 8.35f, 5.15f, 1.20f, 0.0f, v0, 1.0f, v1, 0xFFFFFFFF);
            frames[f] = new TexturedBatch(PetBackAccessoryTextures.KELP_PLANT, false, q);
        }
        return frames;
    }

    private static TexturedBatch[] buildWaterFrames() {
        int count = PetBackAccessoryTextures.WATER_STILL_FRAMES;
        TexturedBatch[] frames = new TexturedBatch[count];
        for (int f = 0; f < count; f++) {
            QuadList q = new QuadList(8);
            float v0 = PetBackAccessoryTextures.stripFrameV0(f, count);
            float v1 = PetBackAccessoryTextures.stripFrameV1(f, count);
            // 5 inner faces (omits +Z camera-facing face so aquatic pets stay crystal clear)
            boxUv(
                    q,
                    -3.92f,
                    2.65f,
                    2.80f,
                    3.92f,
                    8.32f,
                    8.18f,
                    0.0f,
                    v0,
                    1.0f,
                    v1,
                    0x723F76E4,
                    FACE_AQUA_WATER);
            frames[f] = new TexturedBatch(PetBackAccessoryTextures.WATER_STILL, true, q);
        }
        return frames;
    }

    /**
     * Compact handheld crystal-clear glass water bowl cradled in front of the player's chest
     * ({@code z = -2.40 .. -8.40 px}) for carrying aquatic pets (Axolotl / Tropical Fish).
     */
    private static CarrierMesh buildFrontAquaBowlMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList oxidizedCopper = mb.batch(PetBackAccessoryTextures.OXIDIZED_COPPER, false);
        QuadList sand = mb.batch(PetBackAccessoryTextures.SAND, false);
        QuadList coral = mb.batch(PetBackAccessoryTextures.BUBBLE_CORAL, false);
        QuadList glass = mb.batch(PetBackAccessoryTextures.GLASS, false);

        // Base tray (proud of pillars by 0.05px, zero z-fighting)
        boxPx(oxidizedCopper, -3.75f, 8.85f, -8.45f, 3.75f, 9.60f, -2.40f, 0xFFFFFFFF, FACE_ALL);
        // Top thin rim frame leaving open crystal top
        boxPx(oxidizedCopper, -3.75f, 3.30f, -8.45f, 3.75f, 3.90f, -7.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, -3.75f, 3.30f, -3.00f, 3.75f, 3.90f, -2.40f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, -3.75f, 3.30f, -7.85f, -3.15f, 3.90f, -3.00f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, 3.15f, 3.30f, -7.85f, 3.75f, 3.90f, -3.00f, 0xFFFFFFFF, FACE_ALL);
        // 4 slender corner pillars strictly between rims (y=3.90..8.85)
        boxPx(oxidizedCopper, -3.70f, 3.90f, -8.40f, -3.15f, 8.85f, -7.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, 3.15f, 3.90f, -8.40f, 3.70f, 8.85f, -7.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, -3.70f, 3.90f, -3.00f, -3.15f, 8.85f, -2.45f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oxidizedCopper, 3.15f, 3.90f, -3.00f, 3.70f, 8.85f, -2.45f, 0xFFFFFFFF, FACE_ALL);
        // Sand bed & miniature coral inside
        boxPx(sand, -3.15f, 8.15f, -7.85f, 3.15f, 8.85f, -3.00f, 0xFFFFFFFF, FACE_ALL);
        crossPlant(coral, 2.05f, 6.70f, 8.15f, -5.40f, 0.85f, 0.0f, 0.0f, 1.0f, 1.0f, 0xFFFFFFFF);
        // 4 crystal glass walls inset slightly from outer pillar faces
        boxUv(
                glass,
                -3.42f,
                3.92f,
                -8.15f,
                3.42f,
                8.83f,
                -2.72f,
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                0xFFFFFFFF,
                FACE_FRONT | FACE_BACK | FACE_LEFT | FACE_RIGHT);
        return mb.build();
    }

    private static TexturedBatch[] buildFrontAquaWaterFrames() {
        int count = PetBackAccessoryTextures.WATER_STILL_FRAMES;
        TexturedBatch[] frames = new TexturedBatch[count];
        int frontAquaFaces = FACE_TOP | FACE_BOTTOM | FACE_BACK | FACE_LEFT | FACE_RIGHT;
        for (int f = 0; f < count; f++) {
            QuadList q = new QuadList(8);
            float v0 = PetBackAccessoryTextures.stripFrameV0(f, count);
            float v1 = PetBackAccessoryTextures.stripFrameV1(f, count);
            // Omits front -Z face so aquatic pets remain crystal-clear from front cameras
            boxUv(
                    q,
                    -3.12f,
                    4.20f,
                    -7.82f,
                    3.12f,
                    8.12f,
                    -3.02f,
                    0.0f,
                    v0,
                    1.0f,
                    v1,
                    0x683F76E4,
                    frontAquaFaces);
            frames[f] = new TexturedBatch(PetBackAccessoryTextures.WATER_STILL, true, q);
        }
        return frames;
    }

    private static CarrierMesh buildWovenBasketMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList bamboo = mb.batch(PetBackAccessoryTextures.BAMBOO_MOSAIC, false);
        QuadList oak = mb.batch(PetBackAccessoryTextures.OAK_PLANKS, false);
        QuadList wool = mb.batch(PetBackAccessoryTextures.RED_WOOL, false);

        boxPx(bamboo, -4.50f, 9.20f, 2.15f, 4.50f, 10.20f, 8.80f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bamboo, -4.50f, 3.95f, 2.15f, 4.50f, 9.20f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bamboo, -3.70f, 4.85f, 7.95f, 3.70f, 9.20f, 8.80f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bamboo, -4.50f, 4.40f, 2.95f, -3.70f, 9.20f, 8.80f, 0xFFFFFFFF, FACE_ALL);
        boxPx(bamboo, 3.70f, 4.40f, 2.95f, 4.50f, 9.20f, 8.80f, 0xFFFFFFFF, FACE_ALL);

        // Chunky oak top rim (strictly above walls — zero overlap)
        boxPx(oak, -4.80f, 3.10f, 2.00f, 4.80f, 3.95f, 3.05f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oak, -4.80f, 3.60f, 3.05f, -3.65f, 4.40f, 7.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oak, 3.65f, 3.60f, 3.05f, 4.80f, 4.40f, 7.90f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oak, -4.80f, 4.05f, 7.90f, 4.80f, 4.85f, 9.00f, 0xFFFFFFFF, FACE_ALL);

        // Inner Red Wool cushion
        boxPx(wool, -3.68f, 7.10f, 2.98f, 3.68f, 9.18f, 7.92f, 0xFFFFFFFF, FACE_ALL);
        return mb.build();
    }

    private static CarrierMesh buildPerchCageMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList oak = mb.batch(PetBackAccessoryTextures.OAK_PLANKS, false);
        QuadList darkOak = mb.batch(PetBackAccessoryTextures.DARK_OAK_LOG, false);
        QuadList spruce = mb.batch(PetBackAccessoryTextures.SPRUCE_LOG, false);
        QuadList bars = mb.batch(PetBackAccessoryTextures.IRON_BARS, false);

        boxPx(oak, -4.45f, 9.30f, 2.05f, 4.45f, 10.25f, 8.70f, 0xFFFFFFFF, FACE_ALL);
        boxPx(oak, -4.45f, 1.50f, 2.05f, 4.45f, 2.40f, 8.70f, 0xFFFFFFFF, FACE_ALL);

        // 4 corner posts strictly between base & roof (y=2.40..9.30)
        boxPx(darkOak, -4.40f, 2.40f, 2.10f, -3.65f, 9.30f, 2.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, 3.65f, 2.40f, 2.10f, 4.40f, 9.30f, 2.85f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, -4.40f, 2.40f, 7.90f, -3.65f, 9.30f, 8.65f, 0xFFFFFFFF, FACE_ALL);
        boxPx(darkOak, 3.65f, 2.40f, 7.90f, 4.40f, 9.30f, 8.65f, 0xFFFFFFFF, FACE_ALL);

        // Horizontal spruce perch strictly inside pillars
        boxPx(spruce, -3.65f, 6.80f, 4.90f, 3.65f, 7.60f, 5.70f, 0xFFFFFFFF, FACE_ALL);

        // Vanilla Iron Bars cage walls (inset inside pillar edges)
        boxUv(
                bars,
                -4.05f,
                2.42f,
                2.85f,
                4.05f,
                9.28f,
                8.25f,
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                0xFFFFFFFF,
                FACE_CAGE_WALLS);
        return mb.build();
    }

    private static CarrierMesh buildFairyLanternMesh() {
        MeshBuilder mb = new MeshBuilder();
        QuadList iron = mb.batch(PetBackAccessoryTextures.IRON_BLOCK, false);
        QuadList amethyst = mb.batch(PetBackAccessoryTextures.AMETHYST_BLOCK, false);
        QuadList glass = mb.batch(PetBackAccessoryTextures.GLASS, false);

        // Iron lantern base, roof & top cap (proud of pillars by 0.05px)
        boxPx(iron, -4.15f, 9.20f, 2.10f, 4.15f, 10.15f, 8.65f, 0xFFFFFFFF, FACE_ALL);
        boxPx(iron, -4.15f, 1.70f, 2.10f, 4.15f, 2.60f, 8.65f, 0xFFFFFFFF, FACE_ALL);
        boxPx(iron, -1.80f, 1.10f, 4.30f, 1.80f, 1.70f, 6.50f, 0xFFFFFFFF, FACE_ALL);

        // 4 Amethyst crystal corner pillars strictly between base & roof (y=2.60..9.20)
        boxPx(amethyst, -4.10f, 2.60f, 2.15f, -3.30f, 9.20f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(amethyst, 3.30f, 2.60f, 2.15f, 4.10f, 9.20f, 2.95f, 0xFFFFFFFF, FACE_ALL);
        boxPx(amethyst, -4.10f, 2.60f, 7.80f, -3.30f, 9.20f, 8.60f, 0xFFFFFFFF, FACE_ALL);
        boxPx(amethyst, 3.30f, 2.60f, 7.80f, 4.10f, 9.20f, 8.60f, 0xFFFFFFFF, FACE_ALL);

        // Vanilla Glass lantern panes
        boxUv(
                glass,
                -3.65f,
                2.62f,
                2.95f,
                3.65f,
                9.18f,
                8.15f,
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                0xFFFFFFFF,
                FACE_GLASS_OUTER);
        return mb.build();
    }

    /**
     * Emits a vanilla-block-textured box with true 1:1 Minecraft pixel-density UVs and outward CCW
     * winding ({@code dot((B - A) x (C - B), N) > 0}).
     */
    private static void boxPx(
            QuadList out,
            float x0Px,
            float y0Px,
            float z0Px,
            float x1Px,
            float y1Px,
            float z1Px,
            int argb,
            int faceMask) {
        float dx = Math.max(0.5f, Math.min(16.0f, Math.abs(x1Px - x0Px))) / 16.0f;
        float dy = Math.max(0.5f, Math.min(16.0f, Math.abs(y1Px - y0Px))) / 16.0f;
        float dz = Math.max(0.5f, Math.min(16.0f, Math.abs(z1Px - z0Px))) / 16.0f;

        float x0 = x0Px * PIXEL;
        float y0 = y0Px * PIXEL;
        float z0 = z0Px * PIXEL;
        float x1 = x1Px * PIXEL;
        float y1 = y1Px * PIXEL;
        float z1 = z1Px * PIXEL;

        if ((faceMask & FACE_TOP) != 0) {
            // N=(0,-1,0): (x0,y0,z0)->(x1,y0,z0)->(x1,y0,z1)->(x0,y0,z1) => (+i)x(+k)=(0,-1,0)
            out.addQuad(
                    x0, y0, z0, 0f, 0f,
                    x1, y0, z0, dx, 0f,
                    x1, y0, z1, dx, dz,
                    x0, y0, z1, 0f, dz,
                    0f, -1f, 0f, argb);
        }
        if ((faceMask & FACE_BOTTOM) != 0) {
            // N=(0,+1,0): (x0,y1,z1)->(x1,y1,z1)->(x1,y1,z0)->(x0,y1,z0) => (+i)x(-k)=(0,+1,0)
            out.addQuad(
                    x0, y1, z1, 0f, 0f,
                    x1, y1, z1, dx, 0f,
                    x1, y1, z0, dx, dz,
                    x0, y1, z0, 0f, dz,
                    0f, 1f, 0f, argb);
        }
        if ((faceMask & FACE_BACK) != 0) {
            // N=(0,0,+1): (x1,y0,z1)->(x1,y1,z1)->(x0,y1,z1)->(x0,y0,z1) => (+j)x(-i)=(0,0,+1)
            out.addQuad(
                    x1, y0, z1, 0f, 0f,
                    x1, y1, z1, 0f, dy,
                    x0, y1, z1, dx, dy,
                    x0, y0, z1, dx, 0f,
                    0f, 0f, 1f, argb);
        }
        if ((faceMask & FACE_FRONT) != 0) {
            // N=(0,0,-1): (x0,y0,z0)->(x0,y1,z0)->(x1,y1,z0)->(x1,y0,z0) => (+j)x(+i)=(0,0,-1)
            out.addQuad(
                    x0, y0, z0, 0f, 0f,
                    x0, y1, z0, 0f, dy,
                    x1, y1, z0, dx, dy,
                    x1, y0, z0, dx, 0f,
                    0f, 0f, -1f, argb);
        }
        if ((faceMask & FACE_LEFT) != 0) {
            // N=(-1,0,0): (x0,y0,z1)->(x0,y1,z1)->(x0,y1,z0)->(x0,y0,z0) => (+j)x(-k)=(-1,0,0)
            out.addQuad(
                    x0, y0, z1, 0f, 0f,
                    x0, y1, z1, 0f, dy,
                    x0, y1, z0, dz, dy,
                    x0, y0, z0, dz, 0f,
                    -1f, 0f, 0f, argb);
        }
        if ((faceMask & FACE_RIGHT) != 0) {
            // N=(+1,0,0): (x1,y0,z0)->(x1,y1,z0)->(x1,y1,z1)->(x1,y0,z1) => (+j)x(+k)=(+1,0,0)
            out.addQuad(
                    x1, y0, z0, 0f, 0f,
                    x1, y1, z0, 0f, dy,
                    x1, y1, z1, dz, dy,
                    x1, y0, z1, dz, 0f,
                    1f, 0f, 0f, argb);
        }
    }

    /** Emits a box with explicit UV bounds and outward CCW winding. */
    private static void boxUv(
            QuadList out,
            float x0Px,
            float y0Px,
            float z0Px,
            float x1Px,
            float y1Px,
            float z1Px,
            float u0,
            float v0,
            float u1,
            float v1,
            int argb,
            int faceMask) {
        float x0 = x0Px * PIXEL;
        float y0 = y0Px * PIXEL;
        float z0 = z0Px * PIXEL;
        float x1 = x1Px * PIXEL;
        float y1 = y1Px * PIXEL;
        float z1 = z1Px * PIXEL;

        if ((faceMask & FACE_TOP) != 0) {
            out.addQuad(
                    x0, y0, z0, u0, v0,
                    x1, y0, z0, u1, v0,
                    x1, y0, z1, u1, v1,
                    x0, y0, z1, u0, v1,
                    0f, -1f, 0f, argb);
        }
        if ((faceMask & FACE_BOTTOM) != 0) {
            out.addQuad(
                    x0, y1, z1, u0, v0,
                    x1, y1, z1, u1, v0,
                    x1, y1, z0, u1, v1,
                    x0, y1, z0, u0, v1,
                    0f, 1f, 0f, argb);
        }
        if ((faceMask & FACE_BACK) != 0) {
            out.addQuad(
                    x1, y0, z1, u0, v0,
                    x1, y1, z1, u0, v1,
                    x0, y1, z1, u1, v1,
                    x0, y0, z1, u1, v0,
                    0f, 0f, 1f, argb);
        }
        if ((faceMask & FACE_FRONT) != 0) {
            out.addQuad(
                    x0, y0, z0, u0, v0,
                    x0, y1, z0, u0, v1,
                    x1, y1, z0, u1, v1,
                    x1, y0, z0, u1, v0,
                    0f, 0f, -1f, argb);
        }
        if ((faceMask & FACE_LEFT) != 0) {
            out.addQuad(
                    x0, y0, z1, u0, v0,
                    x0, y1, z1, u0, v1,
                    x0, y1, z0, u1, v1,
                    x0, y0, z0, u1, v0,
                    -1f, 0f, 0f, argb);
        }
        if ((faceMask & FACE_RIGHT) != 0) {
            out.addQuad(
                    x1, y0, z0, u0, v0,
                    x1, y1, z0, u0, v1,
                    x1, y1, z1, u1, v1,
                    x1, y0, z1, u1, v0,
                    1f, 0f, 0f, argb);
        }
    }

    /** Emits a classic double-sided Minecraft X-cross plant/coral billboard with outward normals. */
    private static void crossPlant(
            QuadList out,
            float cxPx,
            float topYPx,
            float bottomYPx,
            float czPx,
            float halfSpanPx,
            float u0,
            float v0,
            float u1,
            float v1,
            int argb) {
        float cx = cxPx * PIXEL;
        float y0 = topYPx * PIXEL;
        float y1 = bottomYPx * PIXEL;
        float cz = czPx * PIXEL;
        float r = halfSpanPx * PIXEL;
        float invSqrt2 = 0.70710677f;

        // Diagonal 1: (+j) x (+i + k) = (+1, 0, -1) / sqrt(2)
        out.addQuad(
                cx - r, y0, cz - r, u0, v0,
                cx - r, y1, cz - r, u0, v1,
                cx + r, y1, cz + r, u1, v1,
                cx + r, y0, cz + r, u1, v0,
                invSqrt2, 0f, -invSqrt2, argb);
        out.addQuad(
                cx + r, y0, cz + r, u0, v0,
                cx + r, y1, cz + r, u0, v1,
                cx - r, y1, cz - r, u1, v1,
                cx - r, y0, cz - r, u1, v0,
                -invSqrt2, 0f, invSqrt2, argb);
        // Diagonal 2: (+j) x (+i - k) = (-1, 0, -1) / sqrt(2)
        out.addQuad(
                cx - r, y0, cz + r, u0, v0,
                cx - r, y1, cz + r, u0, v1,
                cx + r, y1, cz - r, u1, v1,
                cx + r, y0, cz - r, u1, v0,
                -invSqrt2, 0f, -invSqrt2, argb);
        out.addQuad(
                cx + r, y0, cz - r, u0, v0,
                cx + r, y1, cz - r, u0, v1,
                cx - r, y1, cz + r, u1, v1,
                cx - r, y0, cz + r, u1, v0,
                invSqrt2, 0f, invSqrt2, argb);
    }
}
