package dev.fugu.companion.fabric.client.forge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Quaternionf;

/**
 * Pre-baked authentic vanilla-block-textured 3D Blacksmith Hammer rendered in the main hand of any
 * player actively performing Enchant Forge hammering at an anvil (zero per-frame geometry alloc).
 */
public final class ForgeHammerLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
    private static final float PX = 1.0f / 16.0f;
    private static final Quaternionf WRIST_TILT =
            new Quaternionf().rotationX((float) Math.toRadians(28.0));
    private static final Identifier SPRUCE_TEX =
            Identifier.withDefaultNamespace("textures/block/spruce_planks.png");
    private static final Identifier IRON_TEX =
            Identifier.withDefaultNamespace("textures/block/iron_block.png");
    private static final Identifier GOLD_TEX =
            Identifier.withDefaultNamespace("textures/block/gold_block.png");

    private static final BakedBox[] HANDLE_BOXES = {
        // Chunky wooden haft gripped squarely in the player's fist and extending forward
        bakeBox(-0.9f, -0.9f, -9.2f, 0.9f, 0.9f, 2.6f, 0xFFE6D4BF)
    };
    private static final BakedBox[] BAND_BOXES = {
        // Forged gold/brass collar & pommel cap
        bakeBox(-1.15f, -1.15f, -9.6f, 1.15f, 1.15f, -8.0f, 0xFFFFD878),
        bakeBox(-1.1f, -1.1f, 1.8f, 1.1f, 1.1f, 3.0f, 0xFFD9AE52)
    };
    private static final BakedBox[] HEAD_BOXES = {
        // Heavy blacksmith hammer head (darkened wrought iron block)
        bakeBox(-2.3f, -3.6f, -12.8f, 2.3f, 3.6f, -9.0f, 0xFF9EA4AC),
        // Beveled striking faces top & bottom
        bakeBox(-1.8f, -4.2f, -12.2f, 1.8f, -3.6f, -9.6f, 0xFFBCC2CA),
        bakeBox(-1.8f, 3.6f, -12.2f, 1.8f, 4.2f, -9.6f, 0xFFBCC2CA)
    };

    public ForgeHammerLayer(RenderLayerParent<AvatarRenderState, PlayerModel> parent) {
        super(parent);
    }

    @Override
    public void submit(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            AvatarRenderState state,
            float yRot,
            float xRot) {
        if (state == null
                || state.isInvisible
                || !CombatMotionRuntime.isNormalStandingPose(state)
                || state.getData(CombatMotionRuntime.RENDER_POSE_KEY) != null) {
            return;
        }
        HammerPose pose = state.getData(ForgeWorldMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || !pose.active() || pose.blendWeight() <= 0.05f) {
            return;
        }
        HumanoidArm mainArm = state.mainArm != null ? state.mainArm : HumanoidArm.RIGHT;
        boolean leftMain = mainArm == HumanoidArm.LEFT;
        poseStack.pushPose();
        try {
            // Official PlayerModel hand pivot (handles both wide & slim arms identically to ItemInHandLayer)
            this.getParentModel().translateToHand(state, mainArm, poseStack);
            poseStack.translate((leftMain ? 1.0f : -1.0f) * PX, 10.0f * PX, -1.0f * PX);
            // Tilt wrist forward so the haft projects naturally out from the gripped hand
            poseStack.mulPose(WRIST_TILT);

            submitBoxes(poseStack, collector, packedLight, SPRUCE_TEX, HANDLE_BOXES);
            submitBoxes(poseStack, collector, packedLight, GOLD_TEX, BAND_BOXES);
            submitBoxes(poseStack, collector, packedLight, IRON_TEX, HEAD_BOXES);
        } finally {
            poseStack.popPose();
        }
    }

    private static void submitBoxes(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            Identifier texture,
            BakedBox[] boxes) {
        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.entityCutout(texture),
                (p, vc) -> {
                    for (BakedBox box : boxes) {
                        box.submit(p, vc, packedLight);
                    }
                });
    }

    private static BakedBox bakeBox(
            float x0, float y0, float z0, float x1, float y1, float z1, int argb) {
        float a = x0 * PX;
        float b = y0 * PX;
        float c = z0 * PX;
        float d = x1 * PX;
        float e = y1 * PX;
        float f = z1 * PX;
        // 6 faces, strictly outward CCW winding
        float[][] quads = {
            // +Y (top)
            {a, e, f, 0, 1, d, e, f, 1, 1, d, e, c, 1, 0, a, e, c, 0, 0, 0, 1, 0},
            // -Y (bottom)
            {a, b, c, 0, 1, d, b, c, 1, 1, d, b, f, 1, 0, a, b, f, 0, 0, 0, -1, 0},
            // +Z (front)
            {a, b, f, 0, 1, d, b, f, 1, 1, d, e, f, 1, 0, a, e, f, 0, 0, 0, 0, 1},
            // -Z (back)
            {d, b, c, 0, 1, a, b, c, 1, 1, a, e, c, 1, 0, d, e, c, 0, 0, 0, 0, -1},
            // +X (right)
            {d, b, f, 0, 1, d, b, c, 1, 1, d, e, c, 1, 0, d, e, f, 0, 0, 1, 0, 0},
            // -X (left)
            {a, b, c, 0, 1, a, b, f, 1, 1, a, e, f, 1, 0, a, e, c, 0, 0, -1, 0, 0}
        };
        return new BakedBox(quads, argb);
    }

    private record BakedBox(float[][] quads, int argb) {
        void submit(PoseStack.Pose pose, VertexConsumer vc, int light) {
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            for (float[] q : quads) {
                float nx = q[20];
                float ny = q[21];
                float nz = q[22];
                for (int v = 0; v < 4; v++) {
                    int o = v * 5;
                    vc.addVertex(pose, q[o], q[o + 1], q[o + 2])
                            .setColor(r, g, b, a)
                            .setUv(q[o + 3], q[o + 4])
                            .setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(light)
                            .setNormal(pose, nx, ny, nz);
                }
            }
        }
    }
}
