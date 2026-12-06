package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.QuadList;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * Body-bone-attached 3D render layer on {@link net.minecraft.client.renderer.entity.player.AvatarRenderer}
 * rendering all 5 carrier styles and 7 animated chibi pets locked to {@link PlayerModel#body}.
 */
public final class PetBackAccessoryLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
    public static final RenderStateDataKey<RenderData> DATA_KEY =
            RenderStateDataKey.create(() -> "fugu:pet_back_accessory");

    public record RenderData(
            BackEntry entry,
            float ageTicks,
            float walkSpeed,
            boolean sneaking,
            boolean gliding) {}

    public PetBackAccessoryLayer(RenderLayerParent<AvatarRenderState, PlayerModel> parent) {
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
        if (state == null || state.isInvisible) {
            return;
        }
        RenderData data = state.getData(DATA_KEY);
        if (data == null || data.entry() == null || data.gliding()) {
            return;
        }

        boolean reduceMotion = FovClientSettings.reduceMotion();
        PetMotionSample anim =
                PetBackAccessoryAnimMath.sample(
                        data.entry().carrierStyle(),
                        data.ageTicks(),
                        data.walkSpeed(),
                        data.sneaking(),
                        reduceMotion);

        QuadList opaqueQuads = new QuadList(128);
        QuadList translucentQuads = new QuadList(32);
        PetBackAccessoryGeometry.build(data.entry(), anim, opaqueQuads, translucentQuads);
        if (opaqueQuads.isEmpty() && translucentQuads.isEmpty()) {
            return;
        }

        Identifier atlasTex = PetBackAccessoryTextures.ensureLoaded();

        poseStack.pushPose();
        try {
            this.getParentModel().body.translateAndRotate(poseStack);

            if (!opaqueQuads.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityCutout(atlasTex),
                        (pose, vc) -> opaqueQuads.submit(pose, vc, packedLight));
            }
            if (!translucentQuads.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucent(atlasTex),
                        (pose, vc) -> translucentQuads.submit(pose, vc, packedLight));
            }
        } finally {
            poseStack.popPose();
        }
    }
}
