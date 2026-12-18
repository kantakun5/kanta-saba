package dev.fugu.companion.fabric.client.gltf;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.gltf.GltfCpuSkinner.SkinnedBuffer;
import dev.fugu.companion.client.gltf.GltfModelData;
import dev.fugu.companion.client.gltf.GltfModelData.MaterialData;
import dev.fugu.companion.client.gltf.GltfModelData.MeshPrimitive;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * 144fps Elden-Ring-style multi-light PBR software-lit glTF mesh renderer for Minecraft 26.2.
 *
 * <p>Uses strictly standard {@link RenderTypes} ({@code entityCutout}, {@code entityCutoutCull},
 * {@code entityTranslucent}, {@code eyes}) with zero custom GLSL core shaders for 100% Vanilla,
 * Sodium, and Iris compatibility. Every glTF triangle {@code (i0, i1, i2)} is emitted as a MC 26.2
 * 4-vertex degenerate quad {@code (v0, v1, v2, v2)}.
 */
public final class GltfMeshRenderer {
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;

    /** Outward normal bias (meters) for Pass A2 metallic rim/specular sheen (under Pass B). */
    private static final float SHEEN_NORMAL_BIAS = 0.0014f;
    /** Outward normal bias (meters) for Pass B emissive triangles to prevent z-fighting. */
    private static final float EMISSIVE_NORMAL_BIAS = 0.0025f;

    // Normalized directional key light from upper-front-left (cold ash / moonlight).
    private static final float KEY_LX;
    private static final float KEY_LY;
    private static final float KEY_LZ;
    // Subtle front-right fill light so dark iron armor bevels never crush flat black.
    private static final float FILL_LX;
    private static final float FILL_LY;
    private static final float FILL_LZ;
    // Back-upper rim/fill light (+0.32, +0.55, -0.77): rear-facing surfaces (cape
    // back, Phase 2 dark sky) pick up readable cloth folds instead of crushing
    // to pure black (06-ashvald-back-cape.png).
    private static final float BACK_LX;
    private static final float BACK_LY;
    private static final float BACK_LZ;

    static {
        float lx = -0.38f;
        float ly = 0.80f;
        float lz = 0.46f;
        float inv = 1.0f / (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
        KEY_LX = lx * inv;
        KEY_LY = ly * inv;
        KEY_LZ = lz * inv;

        float fx = 0.58f;
        float fy = 0.42f;
        float fz = 0.70f;
        float invF = 1.0f / (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        FILL_LX = fx * invF;
        FILL_LY = fy * invF;
        FILL_LZ = fz * invF;

        float bx = 0.32f;
        float by = 0.55f;
        float bz = -0.77f;
        float invB = 1.0f / (float) Math.sqrt(bx * bx + by * by + bz * bz);
        BACK_LX = bx * invB;
        BACK_LY = by * invB;
        BACK_LZ = bz * invB;
    }

    private static final MaterialData DEFAULT_MATERIAL =
            new MaterialData(
                    "default",
                    -1,
                    -1,
                    new float[] {0.45f, 0.45f, 0.48f, 1.0f},
                    new float[] {0.0f, 0.0f, 0.0f, 1.0f},
                    true,
                    "OPAQUE",
                    0.5f,
                    0.5f);

    private GltfMeshRenderer() {}

    /** Immutable per-frame lighting &amp; effect parameters for {@link #render}. */
    public record RenderParams(
            double relX,
            double relY,
            double relZ,
            int packedLight,
            boolean phase2,
            float emissiveBoost,
            float ignitionWave,
            boolean stanceBroken,
            float parryFlashAlpha,
            float chestCoreX,
            float chestCoreY,
            float chestCoreZ,
            float swordHiltX,
            float swordHiltY,
            float swordHiltZ,
            float swordTipX,
            float swordTipY,
            float swordTipZ,
            long nowMs) {
        public float swordMidX() {
            return (swordHiltX + swordTipX) * 0.5f;
        }

        public float swordMidY() {
            return (swordHiltY + swordTipY) * 0.5f;
        }

        public float swordMidZ() {
            return (swordHiltZ + swordTipZ) * 0.5f;
        }
    }

    private record BaseBatchKey(Identifier texture, int mode) {}

    private record PrimEntry(MeshPrimitive prim, SkinnedBuffer buf, MaterialData mat) {}

    private enum EmissiveRole {
        VISOR,
        LAVA_CORE,
        SWORD,
        BODY,
        CAPE,
        GENERIC
    }

    /**
     * Submits all primitives of {@code model} (Pass A multi-light PBR base + Pass B alpha-driven
     * emissive glow) into {@code collector}, batched by texture and pipeline.
     */
    public static void render(
            GltfModelData model,
            List<SkinnedBuffer> buffers,
            GltfTextureBank textures,
            SubmitNodeCollector collector,
            PoseStack poseStack,
            RenderParams params) {
        if (model == null || buffers == null || textures == null || collector == null || params == null) {
            return;
        }
        List<MeshPrimitive> primitives = model.primitives();
        if (primitives.isEmpty()) {
            return;
        }
        PoseStack stack = poseStack != null ? poseStack : new PoseStack();

        Map<BaseBatchKey, List<PrimEntry>> baseBatches = new LinkedHashMap<>();
        Map<Identifier, List<PrimEntry>> emissiveBatches = new LinkedHashMap<>();

        int count = Math.min(primitives.size(), buffers.size());
        for (int i = 0; i < count; i++) {
            MeshPrimitive prim = primitives.get(i);
            SkinnedBuffer buf = buffers.get(i);
            if (prim == null || buf == null || prim.vertexCount() == 0) {
                continue;
            }
            MaterialData mat = materialOf(model, prim.materialIndex());
            Identifier baseTex = textures.baseTextureId(mat.baseColorTexIndex());
            int mode = baseRenderMode(mat);
            PrimEntry entry = new PrimEntry(prim, buf, mat);
            baseBatches.computeIfAbsent(new BaseBatchKey(baseTex, mode), k -> new ArrayList<>(2)).add(entry);

            if (hasEmissive(mat)) {
                Identifier emiTex =
                        mat.emissiveTexIndex() >= 0
                                ? textures.emissiveTextureId(mat.emissiveTexIndex())
                                : textures.whiteTextureId();
                emissiveBatches.computeIfAbsent(emiTex, k -> new ArrayList<>(2)).add(entry);
            }
        }

        // Pass A: Base armor, greatsword, and cape with multi-light PBR vertex shading.
        for (Map.Entry<BaseBatchKey, List<PrimEntry>> batch : baseBatches.entrySet()) {
            BaseBatchKey key = batch.getKey();
            List<PrimEntry> entries = batch.getValue();
            RenderType renderType = renderTypeForBase(key.texture(), key.mode());
            collector.submitCustomGeometry(
                    stack,
                    renderType,
                    (pose, vc) -> {
                        for (PrimEntry e : entries) {
                            emitBasePrimitive(pose, vc, e.prim(), e.buf(), e.mat(), params);
                        }
                    });
        }

        // Pass A2 disabled in V3.36: removing the white-texture overlay eliminates the glossy
        // plastic/latex sheen over forged black-iron armor while Pass A carries matte metallic
        // shading and restrained silhouette rim separation.

        // Pass B: Emissive molten furnace, visor twin eyes, sword runes/ignition wave, cape embers.
        for (Map.Entry<Identifier, List<PrimEntry>> batch : emissiveBatches.entrySet()) {
            Identifier tex = batch.getKey();
            List<PrimEntry> entries = batch.getValue();
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.eyes(tex),
                    (pose, vc) -> {
                        for (PrimEntry e : entries) {
                            emitEmissivePrimitive(pose, vc, e.prim(), e.buf(), e.mat(), params);
                        }
                    });
        }
    }

    /**
     * Emits Pass A (base PBR multi-light shading) for one primitive. Every triangle {@code (i0,i1,i2)}
     * is submitted as a degenerate 4-vertex quad {@code (v0,v1,v2,v2)} per MC 26.2 requirements.
     */
    public static int emitBasePrimitive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            MeshPrimitive prim,
            SkinnedBuffer buf,
            MaterialData mat,
            RenderParams params) {
        if (pose == null || vc == null || prim == null || buf == null || params == null) {
            return 0;
        }
        MaterialData m = mat != null ? mat : DEFAULT_MATERIAL;
        float[] pos = buf.positions;
        float[] nrm = buf.normals;
        float[] uvs = prim.uvs();
        int vCount = Math.min(prim.vertexCount(), buf.vertexCount());
        if (vCount <= 0 || pos == null || nrm == null) {
            return 0;
        }

        boolean hasTex = m.baseColorTexIndex() >= 0;
        float[] bcf = m.baseColorFactor();
        float baseR;
        float baseG;
        float baseB;
        if (hasTex) {
            baseR = clamp01(bcf[0]);
            baseG = clamp01(bcf[1]);
            baseB = clamp01(bcf[2]);
        } else {
            // Untextured glTF materials store linear-space baseColorFactor; lift to perceptual sRGB
            // so forged black-iron & antique gold retain metallic contrast instead of crushing black.
            baseR = linearToSrgb(bcf[0]);
            baseG = linearToSrgb(bcf[1]);
            baseB = linearToSrgb(bcf[2]);
        }
        int baseAlpha = Math.clamp(Math.round(clamp01(bcf[3]) * 255.0f), 0, 255);
        if (baseAlpha <= 1) {
            return 0;
        }

        float metallic = clamp01(m.metallicFactor());
        float roughness = Math.clamp(Float.isFinite(m.roughnessFactor()) ? m.roughnessFactor() : 0.65f, 0.12f, 1.0f);
        // V3.36: roughness-coupled matte forged-iron specular (approx. 1/4 of glossy V3.11).
        float smoothness = Math.max(0.05f, 1.0f - roughness);
        float specScale = (0.04f + 0.28f * metallic) * smoothness * smoothness;
        float specTintR = 1.0f + (baseR - 1.0f) * (0.45f * metallic);
        float specTintG = 1.0f + (baseG - 1.0f) * (0.45f * metallic);
        float specTintB = 1.0f + (baseB - 1.0f) * (0.45f * metallic);

        boolean phase2 = params.phase2();
        float boost = clamp01(params.emissiveBoost());
        float parry = clamp01(params.parryFlashAlpha());

        boolean isCape = classifyEmissiveRole(m) == EmissiveRole.CAPE;
        float keyR = phase2 ? 1.00f : 0.92f;
        float keyG = phase2 ? 0.86f : 0.95f;
        float keyB = phase2 ? 0.74f : 1.00f;

        // Tightened hemisphere ambient (V3.1): flat fill no longer washes out baked
        // grooves/rivets/worn edges; the directional key and point lights carry form.
        // P2 ground bounce is amplified past unity so molten uplight stays fierce
        // even at the reduced hemiGain (down-facing plates catch deep-red lava glow).
        // V3.10: the cape gets a lifted hemisphere gain and a readable twilight
        // sky tint (Phase 2: 0.68/0.54/0.52; Phase 1: 0.74/0.70/0.76) so rear
        // cloth folds, the crimson yoke, gold trim and ember hem stay legible
        // against the dark Phase 2 sky instead of crushing to pure black.
        float skyR = phase2 ? (isCape ? 0.68f : 0.56f) : (isCape ? 0.74f : 0.46f);
        float skyG = phase2 ? (isCape ? 0.54f : 0.42f) : (isCape ? 0.70f : 0.51f);
        float skyB = phase2 ? (isCape ? 0.52f : 0.36f) : (isCape ? 0.76f : 0.62f);
        float gndR = phase2 ? 1.70f : (isCape ? 0.44f : 0.24f);
        float gndG = phase2 ? 0.64f : (isCape ? 0.40f : 0.25f);
        float gndB = phase2 ? 0.18f : (isCape ? 0.44f : 0.30f);
        float hemiGain = isCape ? 0.62f : (phase2 ? 0.36f : 0.32f);

        float ptChestGain = (phase2 ? 1.70f : 0.68f) * (0.85f + 0.15f * boost);
        float ptSwordGain = (phase2 ? 1.60f : 0.55f) * (0.72f + 0.38f * boost);
        float chestX = params.chestCoreX();
        float chestY = params.chestCoreY();
        float chestZ = params.chestCoreZ();
        float swordMidX = params.swordMidX();
        float swordMidY = params.swordMidY();
        float swordMidZ = params.swordMidZ();

        float rimR;
        float rimG;
        float rimB;
        float rimGain;
        if (params.stanceBroken()) {
            float pulse = 0.75f + 0.30f * (float) Math.sin(params.nowMs() * 0.015);
            rimR = 1.00f;
            rimG = 0.86f;
            rimB = 0.36f;
            rimGain = 0.56f * pulse;
        } else if (phase2) {
            rimR = 1.00f;
            rimG = 0.56f;
            rimB = 0.20f;
            // V3.36: restrained silhouette rim so matte forged black-iron separates
            // cleanly from the crimson sky without glossy surface sheen.
            rimGain = 0.36f;
        } else {
            // V3.36: minimal cold-ash silhouette edge only.
            rimR = 0.72f;
            rimG = 0.78f;
            rimB = 0.88f;
            rimGain = 0.24f;
        }

        float relX = (float) params.relX();
        float relY = (float) params.relY();
        float relZ = (float) params.relZ();
        int light = params.packedLight();
        boolean hasUvs = uvs != null && uvs.length >= vCount * 2;

        int[] indices = prim.indices();
        boolean indexed = indices != null && indices.length >= 3;
        int triCount = indexed ? indices.length / 3 : vCount / 3;
        int emittedQuads = 0;

        for (int t = 0; t < triCount; t++) {
            int i0 = indexed ? indices[t * 3] : t * 3;
            int i1 = indexed ? indices[t * 3 + 1] : t * 3 + 1;
            int i2 = indexed ? indices[t * 3 + 2] : t * 3 + 2;
            if (i0 < 0 || i0 >= vCount || i1 < 0 || i1 >= vCount || i2 < 0 || i2 >= vCount) {
                continue;
            }
            emitShadedBaseVertex(
                    pose, vc, pos, nrm, uvs, hasUvs, i0,
                    relX, relY, relZ, light, baseAlpha,
                    baseR, baseG, baseB, keyR, keyG, keyB,
                    skyR, skyG, skyB, gndR, gndG, gndB, hemiGain,
                    chestX, chestY, chestZ, ptChestGain,
                    swordMidX, swordMidY, swordMidZ, ptSwordGain,
                    specScale, specTintR, specTintG, specTintB,
                    rimR, rimG, rimB, rimGain, parry, phase2, isCape);
            emitShadedBaseVertex(
                    pose, vc, pos, nrm, uvs, hasUvs, i1,
                    relX, relY, relZ, light, baseAlpha,
                    baseR, baseG, baseB, keyR, keyG, keyB,
                    skyR, skyG, skyB, gndR, gndG, gndB, hemiGain,
                    chestX, chestY, chestZ, ptChestGain,
                    swordMidX, swordMidY, swordMidZ, ptSwordGain,
                    specScale, specTintR, specTintG, specTintB,
                    rimR, rimG, rimB, rimGain, parry, phase2, isCape);
            emitShadedBaseVertex(
                    pose, vc, pos, nrm, uvs, hasUvs, i2,
                    relX, relY, relZ, light, baseAlpha,
                    baseR, baseG, baseB, keyR, keyG, keyB,
                    skyR, skyG, skyB, gndR, gndG, gndB, hemiGain,
                    chestX, chestY, chestZ, ptChestGain,
                    swordMidX, swordMidY, swordMidZ, ptSwordGain,
                    specScale, specTintR, specTintG, specTintB,
                    rimR, rimG, rimB, rimGain, parry, phase2, isCape);
            // 4th vertex duplicates i2 -> MC 26.2 QUAD-compatible degenerate quad (v0, v1, v2, v2).
            emitShadedBaseVertex(
                    pose, vc, pos, nrm, uvs, hasUvs, i2,
                    relX, relY, relZ, light, baseAlpha,
                    baseR, baseG, baseB, keyR, keyG, keyB,
                    skyR, skyG, skyB, gndR, gndG, gndB, hemiGain,
                    chestX, chestY, chestZ, ptChestGain,
                    swordMidX, swordMidY, swordMidZ, ptSwordGain,
                    specScale, specTintR, specTintG, specTintB,
                    rimR, rimG, rimB, rimGain, parry, phase2, isCape);
            emittedQuads++;
        }
        return emittedQuads;
    }

    private static void emitShadedBaseVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float[] pos,
            float[] nrm,
            float[] uvs,
            boolean hasUvs,
            int vi,
            float relX,
            float relY,
            float relZ,
            int packedLight,
            int alpha,
            float baseR,
            float baseG,
            float baseB,
            float keyR,
            float keyG,
            float keyB,
            float skyR,
            float skyG,
            float skyB,
            float gndR,
            float gndG,
            float gndB,
            float hemiGain,
            float chestX,
            float chestY,
            float chestZ,
            float ptChestGain,
            float swordMidX,
            float swordMidY,
            float swordMidZ,
            float ptSwordGain,
            float specScale,
            float specTintR,
            float specTintG,
            float specTintB,
            float rimR,
            float rimG,
            float rimB,
            float rimGain,
            float parry,
            boolean phase2,
            boolean isCape) {
        int vo = vi * 3;
        float px = pos[vo];
        float py = pos[vo + 1];
        float pz = pos[vo + 2];
        float nx = nrm[vo];
        float ny = nrm[vo + 1];
        float nz = nrm[vo + 2];
        if (!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
            px = 0.0f;
            py = 0.0f;
            pz = 0.0f;
        }
        if (!Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz)) {
            nx = 0.0f;
            ny = 1.0f;
            nz = 0.0f;
        }

        float cx = relX + px;
        float cy = relY + py;
        float cz = relZ + pz;

        // View vector from vertex toward camera (camera sits at origin of camera-relative space).
        float vLenSq = cx * cx + cy * cy + cz * cz;
        float vx;
        float vy;
        float vz;
        if (vLenSq > 1e-8f) {
            float invV = 1.0f / (float) Math.sqrt(vLenSq);
            vx = -cx * invV;
            vy = -cy * invV;
            vz = -cz * invV;
        } else {
            vx = 0.0f;
            vy = 0.0f;
            vz = 1.0f;
        }

        // 1. Directional key + restrained front-right fill diffuse (preserves deep iron cavities),
        // plus a back-fill directional so rear-facing cape cloth never crushes black.
        float ndotl = Math.max(0.0f, nx * KEY_LX + ny * KEY_LY + nz * KEY_LZ);
        float ndotFill = Math.max(0.0f, nx * FILL_LX + ny * FILL_LY + nz * FILL_LZ);
        float ndotBack = Math.max(0.0f, nx * BACK_LX + ny * BACK_LY + nz * BACK_LZ);
        float backFillGain = isCape ? 0.38f : 0.14f;
        float diffAmt = 1.08f * ndotl + 0.16f * ndotFill;
        diffAmt += backFillGain * ndotBack;
        float lightR = keyR * diffAmt;
        float lightG = keyG * diffAmt;
        float lightB = keyB * diffAmt;

        // 2. Hemisphere ambient (sky cool dark slate vs underside iron / P2 molten lava uplight).
        float hemiT = clamp01(ny * 0.5f + 0.5f);
        lightR += (gndR + (skyR - gndR) * hemiT) * hemiGain;
        lightG += (gndG + (skyG - gndG) * hemiT) * hemiGain;
        lightB += (gndB + (skyB - gndB) * hemiT) * hemiGain;

        // 3a. Dynamic point light 1: Chest furnace core.
        float d1x = chestX - px;
        float d1y = chestY - py;
        float d1z = chestZ - pz;
        float d1Sq = d1x * d1x + d1y * d1y + d1z * d1z;
        if (d1Sq > 1e-6f) {
            float invD1 = 1.0f / (float) Math.sqrt(d1Sq);
            float wrap1 = Math.max(0.0f, ((nx * d1x + ny * d1y + nz * d1z) * invD1 + 0.35f) * 0.7407f);
            float p1 = ptChestGain * wrap1 / (1.0f + 0.45f * d1Sq);
            lightR += p1 * 1.00f;
            lightG += p1 * 0.40f;
            lightB += p1 * 0.10f;
        }

        // 3b. Dynamic point light 2: Greatsword blade midpoint.
        float d2x = swordMidX - px;
        float d2y = swordMidY - py;
        float d2z = swordMidZ - pz;
        float d2Sq = d2x * d2x + d2y * d2y + d2z * d2z;
        if (d2Sq > 1e-6f) {
            float invD2 = 1.0f / (float) Math.sqrt(d2Sq);
            float wrap2 = Math.max(0.0f, ((nx * d2x + ny * d2y + nz * d2z) * invD2 + 0.35f) * 0.7407f);
            float p2 = ptSwordGain * wrap2 / (1.0f + 0.28f * d2Sq);
            lightR += p2 * 1.00f;
            lightG += p2 * 0.52f;
            lightB += p2 * 0.16f;
        }

        // 4. GGX-style sharp metallic specular highlight: pow(max(0, N·H), 32).
        float hx = KEY_LX + vx;
        float hy = KEY_LY + vy;
        float hz = KEY_LZ + vz;
        float hLenSq = hx * hx + hy * hy + hz * hz;
        float spec = 0.0f;
        if (hLenSq > 1e-8f) {
            float ndoth = Math.max(0.0f, (nx * hx + ny * hy + nz * hz) / (float) Math.sqrt(hLenSq));
            if (ndoth > 0.01f) {
                float x2 = ndoth * ndoth;
                float x4 = x2 * x2;
                float x8 = x4 * x4;
                float x16 = x8 * x8;
                spec = x16 * x16 * specScale;
            }
        }

        // 5. Fresnel rim light: pow(1 - abs(N·V), 4.0) — tight silhouette-only edge.
        float ndotv = Math.abs(nx * vx + ny * vy + nz * vz);
        float oneMinus = clamp01(1.0f - ndotv);
        float om2 = oneMinus * oneMinus;
        float fresnel = om2 * om2;
        float upRimBoost = 1.0f + 0.10f * clamp01(ny);
        float rimAmt = fresnel * rimGain * upRimBoost;

        float outR = baseR * lightR + spec * specTintR * (phase2 ? 1.05f : 0.96f) + rimR * rimAmt;
        float outG = baseG * lightG + spec * specTintG * (phase2 ? 0.88f : 0.98f) + rimG * rimAmt;
        float outB = baseB * lightB + spec * specTintB * (phase2 ? 0.76f : 1.04f) + rimB * rimAmt;

        // 6. Instantaneous platinum flash across whole body on parry.
        if (parry > 0.005f) {
            float pf = clamp01(parry * 0.85f);
            outR = outR + (1.00f - outR) * pf;
            outG = outG + (0.97f - outG) * pf;
            outB = outB + (0.90f - outB) * pf;
        }

        int ri = Math.clamp(Math.round(clamp01(outR) * 255.0f), 0, 255);
        int gi = Math.clamp(Math.round(clamp01(outG) * 255.0f), 0, 255);
        int bi = Math.clamp(Math.round(clamp01(outB) * 255.0f), 0, 255);

        float u = hasUvs ? finiteOr(uvs[vi * 2], 0.5f) : 0.5f;
        float v = hasUvs ? finiteOr(uvs[vi * 2 + 1], 0.5f) : 0.5f;

        vc.addVertex(pose, cx, cy, cz)
                .setColor(ri, gi, bi, alpha)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, nx, ny, nz);
    }

    /**
     * Emits Pass B (emissive glow pass on {@link RenderTypes#eyes}) for one primitive.
     *
     * <p>MC 26.2 {@code RenderPipelines.EYES} uses {@code BlendFunction.TRANSLUCENT}, so intensity
     * is controlled exclusively via the vertex ALPHA channel while RGB stays bright incandescent.
     */
    public static int emitEmissivePrimitive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            MeshPrimitive prim,
            SkinnedBuffer buf,
            MaterialData mat,
            RenderParams params) {
        if (pose == null || vc == null || prim == null || buf == null || params == null) {
            return 0;
        }
        MaterialData m = mat != null ? mat : DEFAULT_MATERIAL;
        if (!hasEmissive(m)) {
            return 0;
        }
        float[] pos = buf.positions;
        float[] nrm = buf.normals;
        float[] uvs = prim.uvs();
        int vCount = Math.min(prim.vertexCount(), buf.vertexCount());
        if (vCount <= 0 || pos == null || nrm == null) {
            return 0;
        }

        boolean phase2 = params.phase2();
        float boost = clamp01(params.emissiveBoost());
        float ignitionWave = clamp01(params.ignitionWave());
        float parry = clamp01(params.parryFlashAlpha());
        EmissiveRole role = classifyEmissiveRole(m);

        // Determine bright RGB tint (never dimmed by intensity; intensity goes into alpha!).
        float[] ef = m.emissiveFactor();
        float maxEf = Math.max(ef[0], Math.max(ef[1], ef[2]));
        float efStrength = maxEf > 0.05f ? clamp01(maxEf) : 1.0f;
        float rgbR;
        float rgbG;
        float rgbB;
        if (m.emissiveTexIndex() >= 0) {
            // Normalize emissiveFactor hue so e.g. [0.7,0.7,0.7] keeps RGB vivid white-amber.
            float inv = maxEf > 1e-4f ? 1.0f / maxEf : 1.0f;
            rgbR = clamp01(ef[0] * inv);
            rgbG = clamp01(ef[1] * inv * (phase2 ? 0.96f : 0.88f));
            rgbB = clamp01(ef[2] * inv * (phase2 ? 0.86f : 0.72f));
        } else {
            // Solid emissive material (visor glow, lava core, lava hot): perceptual incandescent lift.
            rgbR = (float) Math.pow(clamp01(ef[0]), 0.55);
            rgbG = (float) Math.pow(clamp01(ef[1]), 0.55);
            rgbB = (float) Math.pow(clamp01(ef[2]), 0.55);
            if (phase2) {
                rgbG = clamp01(rgbG * 1.15f + 0.08f);
                rgbB = clamp01(rgbB * 1.10f + 0.04f);
            }
        }
        if (parry > 0.05f) {
            float pf = clamp01(parry * 0.75f);
            rgbR = rgbR + (1.00f - rgbR) * pf;
            rgbG = rgbG + (0.96f - rgbG) * pf;
            rgbB = rgbB + (0.86f - rgbB) * pf;
        }
        int baseR = Math.clamp(Math.round(rgbR * 255.0f), 0, 255);
        int baseG = Math.clamp(Math.round(rgbG * 255.0f), 0, 255);
        int baseB = Math.clamp(Math.round(rgbB * 255.0f), 0, 255);

        boolean perVertexSwordWave = role == EmissiveRole.SWORD && (phase2 || ignitionWave > 0.02f);
        // V3.40: during Phase-2 awakening (0 < ignitionWave < 0.99), progressively ignite
        // body armor cracks & cape embers from chest/feet outward instead of snapping on.
        boolean perVertexBodyWave =
                (role == EmissiveRole.BODY || role == EmissiveRole.CAPE)
                        && ignitionWave > 0.01f
                        && ignitionWave < 0.99f;
        float staticIntensity = computeStaticEmissiveIntensity(role, phase2, boost, params.nowMs()) * efStrength;
        if (!perVertexSwordWave && !perVertexBodyWave && staticIntensity < 0.02f) {
            return 0;
        }

        // Precompute blade projection axis for progressive sword ignition wave.
        float hiltX = params.swordHiltX();
        float hiltY = params.swordHiltY();
        float hiltZ = params.swordHiltZ();
        float bdx = params.swordTipX() - hiltX;
        float bdy = params.swordTipY() - hiltY;
        float bdz = params.swordTipZ() - hiltZ;
        float bladeLenSq = bdx * bdx + bdy * bdy + bdz * bdz;
        float invBladeLenSq = bladeLenSq > 1e-4f ? 1.0f / bladeLenSq : 0.0f;

        float relX = (float) params.relX();
        float relY = (float) params.relY();
        float relZ = (float) params.relZ();
        boolean hasUvs = uvs != null && uvs.length >= vCount * 2;
        int[] indices = prim.indices();
        boolean indexed = indices != null && indices.length >= 3;
        int triCount = indexed ? indices.length / 3 : vCount / 3;
        int staticAlpha = Math.clamp(Math.round(clamp01(staticIntensity) * 255.0f), 0, 255);
        int emittedQuads = 0;

        for (int t = 0; t < triCount; t++) {
            int i0 = indexed ? indices[t * 3] : t * 3;
            int i1 = indexed ? indices[t * 3 + 1] : t * 3 + 1;
            int i2 = indexed ? indices[t * 3 + 2] : t * 3 + 2;
            if (i0 < 0 || i0 >= vCount || i1 < 0 || i1 >= vCount || i2 < 0 || i2 >= vCount) {
                continue;
            }
            if (perVertexSwordWave) {
                emitSwordEmissiveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i0,
                        relX, relY, relZ, baseR, baseG, baseB,
                        hiltX, hiltY, hiltZ, bdx, bdy, bdz, invBladeLenSq,
                        ignitionWave, boost, efStrength);
                emitSwordEmissiveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i1,
                        relX, relY, relZ, baseR, baseG, baseB,
                        hiltX, hiltY, hiltZ, bdx, bdy, bdz, invBladeLenSq,
                        ignitionWave, boost, efStrength);
                emitSwordEmissiveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i2,
                        relX, relY, relZ, baseR, baseG, baseB,
                        hiltX, hiltY, hiltZ, bdx, bdy, bdz, invBladeLenSq,
                        ignitionWave, boost, efStrength);
                emitSwordEmissiveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i2,
                        relX, relY, relZ, baseR, baseG, baseB,
                        hiltX, hiltY, hiltZ, bdx, bdy, bdz, invBladeLenSq,
                        ignitionWave, boost, efStrength);
            } else if (perVertexBodyWave) {
                float chestX = params.chestCoreX();
                float chestY = params.chestCoreY();
                float chestZ = params.chestCoreZ();
                emitBodyIgniteWaveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i0,
                        relX, relY, relZ, baseR, baseG, baseB,
                        chestX, chestY, chestZ, ignitionWave, efStrength, role);
                emitBodyIgniteWaveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i1,
                        relX, relY, relZ, baseR, baseG, baseB,
                        chestX, chestY, chestZ, ignitionWave, efStrength, role);
                emitBodyIgniteWaveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i2,
                        relX, relY, relZ, baseR, baseG, baseB,
                        chestX, chestY, chestZ, ignitionWave, efStrength, role);
                emitBodyIgniteWaveVertex(
                        pose, vc, pos, nrm, uvs, hasUvs, i2,
                        relX, relY, relZ, baseR, baseG, baseB,
                        chestX, chestY, chestZ, ignitionWave, efStrength, role);
            } else {
                emitSimpleEmissiveVertex(pose, vc, pos, nrm, uvs, hasUvs, i0, relX, relY, relZ, baseR, baseG, baseB, staticAlpha);
                emitSimpleEmissiveVertex(pose, vc, pos, nrm, uvs, hasUvs, i1, relX, relY, relZ, baseR, baseG, baseB, staticAlpha);
                emitSimpleEmissiveVertex(pose, vc, pos, nrm, uvs, hasUvs, i2, relX, relY, relZ, baseR, baseG, baseB, staticAlpha);
                emitSimpleEmissiveVertex(pose, vc, pos, nrm, uvs, hasUvs, i2, relX, relY, relZ, baseR, baseG, baseB, staticAlpha);
            }
            emittedQuads++;
        }
        return emittedQuads;
    }

    private static void emitSimpleEmissiveVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float[] pos,
            float[] nrm,
            float[] uvs,
            boolean hasUvs,
            int vi,
            float relX,
            float relY,
            float relZ,
            int r,
            int g,
            int b,
            int a) {
        int vo = vi * 3;
        float nx = finiteOr(nrm[vo], 0.0f);
        float ny = finiteOr(nrm[vo + 1], 1.0f);
        float nz = finiteOr(nrm[vo + 2], 0.0f);
        float cx = relX + finiteOr(pos[vo], 0.0f) + nx * EMISSIVE_NORMAL_BIAS;
        float cy = relY + finiteOr(pos[vo + 1], 0.0f) + ny * EMISSIVE_NORMAL_BIAS;
        float cz = relZ + finiteOr(pos[vo + 2], 0.0f) + nz * EMISSIVE_NORMAL_BIAS;
        float u = hasUvs ? finiteOr(uvs[vi * 2], 0.5f) : 0.5f;
        float v = hasUvs ? finiteOr(uvs[vi * 2 + 1], 0.5f) : 0.5f;
        vc.addVertex(pose, cx, cy, cz)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }

    private static void emitSwordEmissiveVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float[] pos,
            float[] nrm,
            float[] uvs,
            boolean hasUvs,
            int vi,
            float relX,
            float relY,
            float relZ,
            int baseR,
            int baseG,
            int baseB,
            float hiltX,
            float hiltY,
            float hiltZ,
            float bdx,
            float bdy,
            float bdz,
            float invBladeLenSq,
            float ignitionWave,
            float boost,
            float efStrength) {
        int vo = vi * 3;
        float px = finiteOr(pos[vo], 0.0f);
        float py = finiteOr(pos[vo + 1], 0.0f);
        float pz = finiteOr(pos[vo + 2], 0.0f);
        float nx = finiteOr(nrm[vo], 0.0f);
        float ny = finiteOr(nrm[vo + 1], 1.0f);
        float nz = finiteOr(nrm[vo + 2], 0.0f);

        float spanT =
                invBladeLenSq > 0.0f
                        ? clamp01(((px - hiltX) * bdx + (py - hiltY) * bdy + (pz - hiltZ) * bdz) * invBladeLenSq)
                        : 0.5f;
        float waveEdge = ignitionWave * 1.18f;
        float localWave = clamp01((waveEdge - spanT) / 0.22f);
        float spike = clamp01(1.0f - Math.abs(spanT - waveEdge) / 0.14f);
        // V3.10: raised baseline so the whole ignited blade (localWave -> 1 in
        // Phase 2) blazes vividly, with an incandescent warm lift behind the wave.
        float intensity =
                clamp01((0.45f + 0.55f * localWave + spike * 0.28f + boost * 0.16f) * Math.max(0.85f, efStrength));
        int a = Math.clamp(Math.round(intensity * 255.0f), 0, 255);
        // White-hot flash right on the advancing ignition wave front.
        int r = Math.min(255, baseR + Math.round((localWave * 28.0f) + spike * 40.0f));
        int g = Math.min(255, baseG + Math.round((localWave * 18.0f) + spike * 55.0f));
        int b = Math.min(255, baseB + Math.round(spike * 85.0f));

        float cx = relX + px + nx * EMISSIVE_NORMAL_BIAS;
        float cy = relY + py + ny * EMISSIVE_NORMAL_BIAS;
        float cz = relZ + pz + nz * EMISSIVE_NORMAL_BIAS;
        float u = hasUvs ? finiteOr(uvs[vi * 2], 0.5f) : 0.5f;
        float v = hasUvs ? finiteOr(uvs[vi * 2 + 1], 0.5f) : 0.5f;
        vc.addVertex(pose, cx, cy, cz)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }

    /**
     * V3.40 progressive whole-body awakening burn: spreads molten glow radially
     * from the chest furnace (and slightly upward from the boots) across armor
     * cracks and cape embers with a bright incandescent front as {@code ignitionWave}
     * advances from 0 to 1.
     */
    private static void emitBodyIgniteWaveVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float[] pos,
            float[] nrm,
            float[] uvs,
            boolean hasUvs,
            int vi,
            float relX,
            float relY,
            float relZ,
            int baseR,
            int baseG,
            int baseB,
            float chestX,
            float chestY,
            float chestZ,
            float ignitionWave,
            float efStrength,
            EmissiveRole role) {
        int vo = vi * 3;
        float px = finiteOr(pos[vo], 0.0f);
        float py = finiteOr(pos[vo + 1], 0.0f);
        float pz = finiteOr(pos[vo + 2], 0.0f);
        float nx = finiteOr(nrm[vo], 0.0f);
        float ny = finiteOr(nrm[vo + 1], 1.0f);
        float nz = finiteOr(nrm[vo + 2], 0.0f);

        float dx = px - chestX;
        float dy = py - chestY;
        float dz = pz - chestZ;
        float distNorm = clamp01((float) Math.sqrt(dx * dx + dy * dy + dz * dz) / 3.1f);
        float waveEdge = ignitionWave * 1.24f;
        float localBurn = clamp01((waveEdge - distNorm) / 0.28f);
        float frontSpike = clamp01(1.0f - Math.abs(distNorm - waveEdge) / 0.16f);
        float targetPeak = role == EmissiveRole.BODY ? 2.75f * efStrength : 0.95f * efStrength;
        float intensity = clamp01(0.05f + localBurn * Math.min(1.0f, targetPeak) + frontSpike * 0.35f);
        int a = Math.clamp(Math.round(intensity * 255.0f), 0, 255);
        int r = Math.min(255, baseR + Math.round(localBurn * 32.0f + frontSpike * 48.0f));
        int g = Math.min(255, baseG + Math.round(localBurn * 16.0f + frontSpike * 52.0f));
        int b = Math.min(255, baseB + Math.round(frontSpike * 72.0f));

        float cx = relX + px + nx * EMISSIVE_NORMAL_BIAS;
        float cy = relY + py + ny * EMISSIVE_NORMAL_BIAS;
        float cz = relZ + pz + nz * EMISSIVE_NORMAL_BIAS;
        float u = hasUvs ? finiteOr(uvs[vi * 2], 0.5f) : 0.5f;
        float v = hasUvs ? finiteOr(uvs[vi * 2 + 1], 0.5f) : 0.5f;
        vc.addVertex(pose, cx, cy, cz)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }

    private static float computeStaticEmissiveIntensity(
            EmissiveRole role, boolean phase2, float boost, long nowMs) {
        float visorPulse = 0.92f + 0.08f * (float) Math.sin(nowMs * 0.007);
        float corePulse =
                clamp01(
                        0.84f
                                + 0.11f * (float) Math.sin(nowMs * 0.0053 + 1.3)
                                + 0.03f * (float) Math.sin(nowMs * 0.0113 + 0.4));
        return switch (role) {
            case VISOR -> 1.0f;
            case LAVA_CORE -> phase2 ? 1.0f : clamp01(corePulse + boost * 0.08f);
            // V3.11: Phase 1 greatsword is cold forged steel, pinned at the
            // <=0.05 floor (boost deliberately excluded so it can never creep
            // up); Phase 2 is a guaranteed full 1.0 blaze (per-vertex wave).
            case SWORD -> phase2 ? 1.0f : 0.05f;
            // V3.11 BODY (Paladin_MAT Voronoi cracks + black-iron add-ons):
            // Phase 1 is cold black iron at the <=0.05 floor (was a 0.25..0.35
            // smolder) so the P1/P2 swap reads instantly; Phase 2 drives the
            // crack network at a fierce 2.6..2.9 pulse (pre-strength; GLB
            // Paladin_MAT strength 0.30 -> ~0.78..0.87 alpha, strength-1.0
            // black iron saturates at the alpha cap). The integration test
            // pins these V3.11 floors (P1 coeff 0.05, P2 within 2.6..2.9).
            case BODY -> phase2
                    ? Math.clamp(
                            2.72f + 0.14f * (float) Math.sin(nowMs * 0.0041) + boost * 0.20f,
                            2.6f,
                            2.9f)
                    : 0.05f;
            case CAPE -> phase2 ? 0.95f : clamp01(0.36f + boost * 0.28f);
            case GENERIC -> phase2 ? clamp01(0.88f + boost * 0.12f) : clamp01(0.35f + boost * 0.55f);
        };
    }

    private static EmissiveRole classifyEmissiveRole(MaterialData mat) {
        String name = mat.name() == null ? "" : mat.name().toLowerCase(Locale.ROOT);
        if (name.contains("visor")) {
            return EmissiveRole.VISOR;
        }
        if (name.contains("lava") || name.contains("core") || name.contains("furnace")) {
            return EmissiveRole.LAVA_CORE;
        }
        if (name.contains("cape") || name.contains("cloak")) {
            return EmissiveRole.CAPE;
        }
        // V3.11 leak-proof greatsword classification: the imported fantasy
        // sword asset ships Blender-default material names ("Material",
        // "Material_0", "Material.001") and mesh-derived names carrying
        // "fantasy", none of which the old sword/blade/material_0-equals
        // check caught, so its blade fell through to GENERIC and its
        // Phase 2 wagon-wave ignition never engaged. BODY names
        // (ashvald_*, Paladin_MAT) contain none of these tokens, and the
        // sword check runs before BODY below, so there is no cross-talk.
        if (name.contains("sword")
                || name.contains("blade")
                || name.contains("fantasy")
                || name.equals("material")
                || name.equals("material_0")
                || name.startsWith("material_")
                || name.startsWith("material.")) {
            return EmissiveRole.SWORD;
        }
        // Forged black-iron add-on armor (ashvald_black_iron crown/pauldron/claw cage)
        // shares the body crack-glow curve: cold embers in P1, pulsing lava veins in P2.
        if (name.contains("paladin")
                || name.contains("body")
                || name.contains("armor")
                || name.contains("iron")
                || name.contains("crown")
                || name.contains("pauldron")) {
            return EmissiveRole.BODY;
        }
        return EmissiveRole.GENERIC;
    }

    /**
     * Pass A2: emits only pinpoint GGX glints (pow36–48), razor-thin Fresnel edges
     * (pow4), and local chest-furnace bounce over strictly metallic forged primitives via
     * {@link RenderTypes#eyes} (white texel), hard-capped at alpha 88/255 so baked texture
     * detail and iron contrast are never veiled white.
     */
    public static int emitMetallicSheenPrimitive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            MeshPrimitive prim,
            SkinnedBuffer buf,
            MaterialData mat,
            RenderParams params) {
        if (pose == null || vc == null || prim == null || buf == null || params == null) {
            return 0;
        }
        MaterialData m = mat != null ? mat : DEFAULT_MATERIAL;
        float[] pos = buf.positions;
        float[] nrm = buf.normals;
        int vCount = Math.min(prim.vertexCount(), buf.vertexCount());
        if (vCount <= 0 || pos == null || nrm == null) {
            return 0;
        }

        boolean phase2 = params.phase2();
        boolean stanceBroken = params.stanceBroken();
        float boost = clamp01(params.emissiveBoost());
        boolean isGold = m.name().toLowerCase(Locale.ROOT).contains("gold");
        float metallic = Math.max(0.50f, clamp01(m.metallicFactor()));
        float roughness = Math.clamp(Float.isFinite(m.roughnessFactor()) ? m.roughnessFactor() : 0.45f, 0.15f, 0.90f);
        float specGain = (0.30f + 0.45f * metallic) * (1.22f - 0.55f * roughness);
        float rimGain;
        float baseTintR;
        float baseTintG;
        float baseTintB;
        if (stanceBroken) {
            float pulse = 0.78f + 0.22f * (float) Math.sin(params.nowMs() * 0.015);
            rimGain = 0.34f * pulse;
            baseTintR = 1.00f;
            baseTintG = 0.89f;
            baseTintB = 0.52f;
        } else if (phase2) {
            // V3.11: modest lift alongside the base-pass rim (0.80 -> 0.95);
            // the hard alpha cap of 88/255 below still prevents any veil.
            rimGain = 0.38f;
            baseTintR = 1.00f;
            baseTintG = 0.68f;
            baseTintB = 0.34f;
        } else if (isGold) {
            rimGain = 0.30f;
            baseTintR = 1.00f;
            baseTintG = 0.87f;
            baseTintB = 0.54f;
        } else {
            rimGain = 0.27f;
            baseTintR = 0.80f;
            baseTintG = 0.88f;
            baseTintB = 0.98f;
        }
        float furnaceGain = (phase2 ? 0.30f : 0.18f) * (0.85f + 0.15f * boost);
        float relX = (float) params.relX();
        float relY = (float) params.relY();
        float relZ = (float) params.relZ();
        float chestX = params.chestCoreX();
        float chestY = params.chestCoreY();
        float chestZ = params.chestCoreZ();

        int[] indices = prim.indices();
        boolean indexed = indices != null && indices.length >= 3;
        int triCount = indexed ? indices.length / 3 : vCount / 3;
        int emittedQuads = 0;
        int[] rgba0 = new int[4];
        int[] rgba1 = new int[4];
        int[] rgba2 = new int[4];

        for (int t = 0; t < triCount; t++) {
            int i0 = indexed ? indices[t * 3] : t * 3;
            int i1 = indexed ? indices[t * 3 + 1] : t * 3 + 1;
            int i2 = indexed ? indices[t * 3 + 2] : t * 3 + 2;
            if (i0 < 0 || i0 >= vCount || i1 < 0 || i1 >= vCount || i2 < 0 || i2 >= vCount) {
                continue;
            }
            computeSheenRgba(pos, nrm, i0, relX, relY, relZ, chestX, chestY, chestZ,
                    specGain, rimGain, furnaceGain, baseTintR, baseTintG, baseTintB, rgba0);
            computeSheenRgba(pos, nrm, i1, relX, relY, relZ, chestX, chestY, chestZ,
                    specGain, rimGain, furnaceGain, baseTintR, baseTintG, baseTintB, rgba1);
            computeSheenRgba(pos, nrm, i2, relX, relY, relZ, chestX, chestY, chestZ,
                    specGain, rimGain, furnaceGain, baseTintR, baseTintG, baseTintB, rgba2);
            if (rgba0[3] < 5 && rgba1[3] < 5 && rgba2[3] < 5) {
                continue;
            }
            emitSheenVertex(pose, vc, pos, nrm, i0, relX, relY, relZ, rgba0);
            emitSheenVertex(pose, vc, pos, nrm, i1, relX, relY, relZ, rgba1);
            emitSheenVertex(pose, vc, pos, nrm, i2, relX, relY, relZ, rgba2);
            emitSheenVertex(pose, vc, pos, nrm, i2, relX, relY, relZ, rgba2);
            emittedQuads++;
        }
        return emittedQuads;
    }

    private static void computeSheenRgba(
            float[] pos,
            float[] nrm,
            int vi,
            float relX,
            float relY,
            float relZ,
            float chestX,
            float chestY,
            float chestZ,
            float specGain,
            float rimGain,
            float furnaceGain,
            float baseTintR,
            float baseTintG,
            float baseTintB,
            int[] outRgba) {
        int vo = vi * 3;
        float px = finiteOr(pos[vo], 0.0f);
        float py = finiteOr(pos[vo + 1], 0.0f);
        float pz = finiteOr(pos[vo + 2], 0.0f);
        float nx = finiteOr(nrm[vo], 0.0f);
        float ny = finiteOr(nrm[vo + 1], 1.0f);
        float nz = finiteOr(nrm[vo + 2], 0.0f);
        float cx = relX + px;
        float cy = relY + py;
        float cz = relZ + pz;
        float vLenSq = cx * cx + cy * cy + cz * cz;
        float vx;
        float vy;
        float vz;
        if (vLenSq > 1e-8f) {
            float invV = 1.0f / (float) Math.sqrt(vLenSq);
            vx = -cx * invV;
            vy = -cy * invV;
            vz = -cz * invV;
        } else {
            vx = 0.0f;
            vy = 0.0f;
            vz = 1.0f;
        }

        // Razor-thin Fresnel rim: pow(1 - ndotv, 4.0) hugs silhouettes/bevels only.
        float ndotv = Math.abs(nx * vx + ny * vy + nz * vz);
        float oneMinus = clamp01(1.0f - ndotv);
        float om2 = oneMinus * oneMinus;
        float fresnel = om2 * om2;

        // Pinpoint GGX specular: pow48 key glint + heavily damped pow36 fill glint.
        float spec = 0.0f;
        float hx = KEY_LX + vx;
        float hy = KEY_LY + vy;
        float hz = KEY_LZ + vz;
        float hLenSq = hx * hx + hy * hy + hz * hz;
        if (hLenSq > 1e-8f) {
            float ndoth = Math.max(0.0f, (nx * hx + ny * hy + nz * hz) / (float) Math.sqrt(hLenSq));
            if (ndoth > 0.05f) {
                float x2 = ndoth * ndoth;
                float x4 = x2 * x2;
                float x8 = x4 * x4;
                float x16 = x8 * x8;
                spec += x16 * x16 * x16;
            }
        }
        float fx = FILL_LX + vx;
        float fy = FILL_LY + vy;
        float fz = FILL_LZ + vz;
        float fLenSq = fx * fx + fy * fy + fz * fz;
        if (fLenSq > 1e-8f) {
            float ndotf = Math.max(0.0f, (nx * fx + ny * fy + nz * fz) / (float) Math.sqrt(fLenSq));
            if (ndotf > 0.05f) {
                float x2 = ndotf * ndotf;
                float x4 = x2 * x2;
                float x8 = x4 * x4;
                float x16 = x8 * x8;
                spec += x16 * x16 * x4 * 0.25f;
            }
        }

        // Warm chest-furnace bounce sheen on nearby armor plates and claw cage.
        float furnace = 0.0f;
        float d1x = chestX - px;
        float d1y = chestY - py;
        float d1z = chestZ - pz;
        float d1Sq = d1x * d1x + d1y * d1y + d1z * d1z;
        if (d1Sq > 1e-6f && d1Sq < 2.25f) {
            float invD1 = 1.0f / (float) Math.sqrt(d1Sq);
            float wrap = Math.max(0.0f, (nx * d1x + ny * d1y + nz * d1z) * invD1);
            furnace = wrap / (1.0f + 1.25f * d1Sq);
        }

        // Hard cap 0.34 (88/255): glints may gleam, never a white veil over the texture.
        float alphaF = Math.min(0.34f, spec * specGain + fresnel * rimGain + furnace * furnaceGain);
        int a = Math.clamp(Math.round(alphaF * 255.0f), 0, 88);
        float warmMix = clamp01(furnace * 1.15f);
        float rr = baseTintR + (1.00f - baseTintR) * warmMix;
        float gg = baseTintG + (0.56f - baseTintG) * warmMix;
        float bb = baseTintB + (0.20f - baseTintB) * warmMix;
        outRgba[0] = Math.clamp(Math.round(rr * 255.0f), 0, 255);
        outRgba[1] = Math.clamp(Math.round(gg * 255.0f), 0, 255);
        outRgba[2] = Math.clamp(Math.round(bb * 255.0f), 0, 255);
        outRgba[3] = a;
    }

    private static void emitSheenVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float[] pos,
            float[] nrm,
            int vi,
            float relX,
            float relY,
            float relZ,
            int[] rgba) {
        int vo = vi * 3;
        float nx = finiteOr(nrm[vo], 0.0f);
        float ny = finiteOr(nrm[vo + 1], 1.0f);
        float nz = finiteOr(nrm[vo + 2], 0.0f);
        float cx = relX + finiteOr(pos[vo], 0.0f) + nx * SHEEN_NORMAL_BIAS;
        float cy = relY + finiteOr(pos[vo + 1], 0.0f) + ny * SHEEN_NORMAL_BIAS;
        float cz = relZ + finiteOr(pos[vo + 2], 0.0f) + nz * SHEEN_NORMAL_BIAS;
        vc.addVertex(pose, cx, cy, cz)
                .setColor(rgba[0], rgba[1], rgba[2], rgba[3])
                .setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }

    public static boolean isMetallicSheenEligible(MaterialData mat) {
        if (mat == null) {
            return false;
        }
        EmissiveRole role = classifyEmissiveRole(mat);
        if (role == EmissiveRole.VISOR || role == EmissiveRole.LAVA_CORE || role == EmissiveRole.CAPE) {
            return false;
        }
        // Strictly metallic forged parts only — cape cloth and non-metal parts never get sheen.
        return mat.metallicFactor() >= 0.45f;
    }

    public static boolean hasEmissive(MaterialData mat) {
        if (mat == null) {
            return false;
        }
        if (mat.emissiveTexIndex() >= 0) {
            return true;
        }
        float[] ef = mat.emissiveFactor();
        float maxEf = Math.max(ef[0], Math.max(ef[1], ef[2]));
        return maxEf > 0.05f;
    }

    private static MaterialData materialOf(GltfModelData model, int materialIndex) {
        if (materialIndex >= 0 && materialIndex < model.materials().size()) {
            return model.materials().get(materialIndex);
        }
        return DEFAULT_MATERIAL;
    }

    private static int baseRenderMode(MaterialData mat) {
        if ("BLEND".equalsIgnoreCase(mat.alphaMode())) {
            return 2;
        }
        return mat.doubleSided() ? 0 : 1;
    }

    /**
     * MC 26.2 {@link RenderTypes}: {@code entityCutout} is no-cull (double-sided), while
     * {@code entityCutoutCull} enables backface culling.
     */
    private static RenderType renderTypeForBase(Identifier tex, int mode) {
        return switch (mode) {
            case 2 -> RenderTypes.entityTranslucent(tex);
            case 1 -> RenderTypes.entityCutoutCull(tex);
            default -> RenderTypes.entityCutout(tex);
        };
    }

    private static float linearToSrgb(float linear) {
        float c = clamp01(linear);
        // Lift very dark linear iron (0.03 -> ~0.20 sRGB) with standard gamma 2.2 encoding.
        return (float) Math.pow(c, 1.0 / 2.2);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return v < 0.0f ? 0.0f : Math.min(v, 1.0f);
    }

    private static float finiteOr(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }
}
