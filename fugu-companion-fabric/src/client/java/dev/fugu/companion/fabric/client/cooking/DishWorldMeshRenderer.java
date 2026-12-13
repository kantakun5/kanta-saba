package dev.fugu.companion.fabric.client.cooking;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.BakedQuad;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * World-space submission of baked dish meshes (B-240 Wave 2A), mirroring {@code
 * PetBackAccessoryGeometry.QuadList.submit}: vertex colors over the shared 1x1 white texture from
 * {@link CookingVisualGpuCache#whitePixelTexture()}, opaque quads via {@code
 * RenderTypes.entityCutout} and translucent quads via {@code RenderTypes.entityTranslucent}, with
 * zero custom GLSL. Every entry point pushes/pops its own pose so callers may cancel the vanilla
 * submit immediately (mixins that intercept <i>inside</i> a vanilla push additionally pop once
 * for that push before cancelling).
 */
public final class DishWorldMeshRenderer {
    public static final RenderStateDataKey<String> VISUAL_KEY_DATA =
            RenderStateDataKey.create(() -> "fugu:cooking_visual_key");

    private DishWorldMeshRenderer() {}

    /**
     * Convenience delegate (nullable): the visual key carried by {@code stack}, or {@code null}
     * for ordinary items. See {@link CookingVisualGpuCache#resolveVisualKey(ItemStack)}.
     */
    public static String extractVisualKey(ItemStack stack) {
        return CookingVisualGpuCache.resolveVisualKey(stack);
    }

    /**
     * Emits the baked mesh under the pose-stack's current transform.
     *
     * @return {@code true} when geometry was submitted
     */
    public static boolean submitMesh(
            DishMesh mesh, PoseStack poseStack, SubmitNodeCollector collector, int packedLight) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        Identifier whiteTex = CookingVisualGpuCache.get().whitePixelTexture();
        if (whiteTex == null) {
            return false;
        }
        try {
            if (!mesh.opaque().isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityCutout(whiteTex),
                        (pose, consumer) -> emitQuads(pose, consumer, mesh.opaque(), packedLight));
            }
            if (!mesh.translucent().isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucent(whiteTex),
                        (pose, consumer) ->
                                emitQuads(pose, consumer, mesh.translucent(), packedLight));
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * First-person hand ({@code ItemInHandRenderer.renderItem} HEAD): the caller has already
     * applied the hand pose; the dish is tilted toward the camera and scaled down to hand size.
     */
    public static boolean submitFirstPersonInHand(
            DishMesh mesh,
            ItemDisplayContext context,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            if (context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                    || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) {
                // Vanilla ItemInHandLayer already applied XP(-90)/YP(180); a single XP(+90)
                // re-seats the dish upright (+Y -> model -Y = world up) without double rotation.
                poseStack.translate(0f, -0.05f, 0.05f);
                poseStack.mulPose(Axis.XP.rotationDegrees(90f));
                poseStack.scale(0.8f, 0.8f, 0.8f);
            } else {
                // MC 26.2 ItemInHandRenderer.applyItemArmTransform already applied
                // translate(+/-0.56, -0.52, -0.72) before this HEAD hook. The previous
                // transform was audited as oversized and too close to the camera,
                // covering the lower-right HUD and nearby world objects. This smaller,
                // deeper seat keeps the dish in the lower hand corner at natural hand
                // scale, tilted toward the camera and twisted inward so the 3D/PNG
                // surface still reads without dominating the first-person view.
                boolean leftHand = context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
                float sign = leftHand ? -1f : 1f;
                poseStack.translate(-0.08f * sign, 0.06f, -0.16f);
                poseStack.mulPose(Axis.XP.rotationDegrees(24f));
                poseStack.mulPose(Axis.YP.rotationDegrees(-22f * sign));
                poseStack.scale(0.30f, 0.30f, 0.30f);
            }
            return submitMesh(mesh, poseStack, collector, light);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Third-person hand ({@code ItemInHandLayer.submitArmWithItem} INVOKE point): the vanilla arm
     * transform (translate-to-hand + XP -90 + YP 180 + use-item animation) is already in the pose
     * and is inherited unchanged; only a small seat offset + scale is added for the dish plate.
     */
    public static boolean submitThirdPersonInHand(
            DishMesh mesh,
            HumanoidArm arm,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            // Vanilla XP(-90)/YP(180) is already in the pose; do NOT re-apply it. A single
            // XP(+90) maps dish +Y to model-space -Y (world up), seating the plate level.
            poseStack.translate(0f, -0.05f, 0.05f);
            poseStack.mulPose(Axis.XP.rotationDegrees(90f));
            poseStack.scale(0.8f, 0.8f, 0.8f);
            return submitMesh(mesh, poseStack, collector, light);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Dropped item entity ({@code ItemEntityRenderer.submit} HEAD): replicates vanilla bob/spin
     * from {@code ageInTicks}/{@code bobOffset} (light bob above the ground, Y spin), scaled down
     * so the plate bottom never sinks into the ground.
     */
    public static boolean submitDropped(
            DishMesh mesh,
            net.minecraft.client.renderer.entity.state.ItemEntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector) {
        if (mesh == null || mesh.isEmpty() || state == null || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            float bobY = Mth.sin(state.ageInTicks / 10.0f + state.bobOffset) * 0.1f + 0.1f;
            // Mesh base is y=0, so bobY + 0.0625 alone floats the base just above the ground.
            poseStack.translate(0f, bobY + 0.0625f, 0f);
            float spin = ItemEntity.getSpin(state.ageInTicks, state.bobOffset);
            poseStack.mulPose(Axis.YP.rotation(spin));
            poseStack.scale(0.8f, 0.8f, 0.8f);
            return submitMesh(mesh, poseStack, collector, state.lightCoords);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Dropped item under the vanilla pose at the {@code submitMultipleFromCount} call site:
     * vanilla has already applied bob + spin + the {@code -bounds.minY + 0.0625} lift. Adding
     * {@code bounds.minY} back cancels that lift so the dish base (mesh {@code y=0}) seats at
     * {@code bob + 0.0625} exactly like {@link #submitDropped}, while the vanilla submit (and
     * its trailing name-tag pass) continues undisturbed around this replacement.
     */
    public static boolean submitDroppedAtCurrentPose(
            DishMesh mesh,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            float vanillaMinY) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            poseStack.translate(0f, vanillaMinY, 0f);
            poseStack.scale(0.8f, 0.8f, 0.8f);
            return submitMesh(mesh, poseStack, collector, light);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Placed display entity ({@code DisplayRenderer.ItemDisplayRenderer.submitInner} HEAD):
     * applies vanilla's own Y-180 facing correction (which HEAD-cancel skips) and seats the
     * plate base on the display origin.
     */
    public static boolean submitDisplay(
            DishMesh mesh,
            net.minecraft.client.renderer.entity.state.ItemDisplayEntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            poseStack.mulPose(Axis.YP.rotation((float) Math.PI));
            poseStack.translate(0f, -0.5f, 0f);
            return submitMesh(mesh, poseStack, collector, light);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Item-frame exhibition ({@code ItemFrameRenderer.submit} INVOKE point): the frame facing
     * rotation and mount offset are already in the pose; the dish is laid flat onto the frame
     * plane, slightly proud of the backing.
     */
    public static boolean submitItemFrame(
            DishMesh mesh,
            net.minecraft.client.renderer.entity.state.ItemFrameRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light) {
        if (mesh == null || mesh.isEmpty() || poseStack == null || collector == null) {
            return false;
        }
        poseStack.pushPose();
        try {
            // Frame-local -Z faces the viewer (outward); XP(-90) maps dish +Y to -Z so the
            // plate lies flat against the backing with its top facing outward.
            poseStack.translate(0f, 0f, -0.02f);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90f));
            poseStack.scale(0.9f, 0.9f, 0.9f);
            return submitMesh(mesh, poseStack, collector, light);
        } finally {
            poseStack.popPose();
        }
    }

    private static void emitQuads(
            PoseStack.Pose pose, VertexConsumer consumer, List<BakedQuad> quads, int packedLight) {
        for (BakedQuad q : quads) {
            int argb = q.argb();
            int alpha = (argb >>> 24) & 0xFF;
            if (alpha == 0) {
                alpha = 255;
            }
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            consumer
                    .addVertex(pose, q.x0(), q.y0(), q.z0())
                    .setColor(r, g, b, alpha)
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(pose, q.nx(), q.ny(), q.nz());
            consumer
                    .addVertex(pose, q.x1(), q.y1(), q.z1())
                    .setColor(r, g, b, alpha)
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(pose, q.nx(), q.ny(), q.nz());
            consumer
                    .addVertex(pose, q.x2(), q.y2(), q.z2())
                    .setColor(r, g, b, alpha)
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(pose, q.nx(), q.ny(), q.nz());
            consumer
                    .addVertex(pose, q.x3(), q.y3(), q.z3())
                    .setColor(r, g, b, alpha)
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(packedLight)
                    .setNormal(pose, q.nx(), q.ny(), q.nz());
        }
    }
}
