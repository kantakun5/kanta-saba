package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetCarryMotionMath;
import dev.fugu.companion.client.pet.PetCarryMotionMath.CradleArmsPose;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.CarrierMesh;
import dev.fugu.companion.fabric.client.PetBackAccessoryGeometry.TexturedBatch;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;

/**
 * Body-bone-attached 3D render layer on {@link net.minecraft.client.renderer.entity.player.AvatarRenderer}
 * rendering authentic vanilla-block-textured carriers/aquariums and real vanilla Minecraft entity
 * models locked to {@link PlayerModel#body}.
 */
public final class PetBackAccessoryLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
    public static final RenderStateDataKey<RenderData> DATA_KEY =
            RenderStateDataKey.create(() -> "fugu:pet_back_accessory");

    public record RenderData(
            BackEntry entry,
            float ageTicks,
            float walkSpeed,
            boolean sneaking,
            boolean gliding,
            boolean armsBusy) {}

    private final PetBackAccessoryVanillaModels vanillaModels;

    public PetBackAccessoryLayer(
            RenderLayerParent<AvatarRenderState, PlayerModel> parent, EntityModelSet modelSet) {
        super(parent);
        this.vanillaModels = modelSet != null ? new PetBackAccessoryVanillaModels(modelSet) : null;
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
        String style = data.entry().carrierStyle() == null ? "" : data.entry().carrierStyle();
        PetMotionSample anim =
                PetBackAccessoryAnimMath.sample(
                        style,
                        data.ageTicks(),
                        data.walkSpeed(),
                        data.sneaking(),
                        reduceMotion);

        if (PetBackAccessorySnapshot.isFrontCradle(style)) {
            CradleArmsPose cradle =
                    PetCarryMotionMath.evaluate3PCradle(
                            data.entry().species(),
                            data.ageTicks(),
                            data.walkSpeed(),
                            data.sneaking(),
                            reduceMotion);
            boolean aquatic = PetCarryMotionMath.isAquaticSpecies(data.entry().species());
            poseStack.pushPose();
            try {
                this.getParentModel().body.translateAndRotate(poseStack);
                if (aquatic) {
                    poseStack.pushPose();
                    try {
                        poseStack.translate(0.0f, cradle.petBobYPx() * PetBackAccessoryGeometry.PIXEL, 0.0f);
                        submitMesh(poseStack, collector, packedLight, PetBackAccessoryGeometry.frontAquaBowlMesh());
                        submitBatch(
                                poseStack,
                                collector,
                                packedLight,
                                PetBackAccessoryGeometry.frontAquaWaterBatch(data.ageTicks(), reduceMotion));
                    } finally {
                        poseStack.popPose();
                    }
                }
                if (vanillaModels != null) {
                    vanillaModels.submitFrontCradlePet(
                            poseStack,
                            collector,
                            packedLight,
                            data.entry(),
                            cradle,
                            anim,
                            data.ageTicks(),
                            reduceMotion);
                }
            } finally {
                poseStack.popPose();
            }
            return;
        }

        CarrierMesh harness = PetBackAccessoryGeometry.harnessMesh();
        CarrierMesh carrier = PetBackAccessoryGeometry.staticCarrierMesh(style);
        boolean isAquarium = PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK.equals(style);

        poseStack.pushPose();
        try {
            this.getParentModel().body.translateAndRotate(poseStack);
            submitMesh(poseStack, collector, packedLight, harness);

            float bounceY = anim.strapBounceY() * 0.40f;
            poseStack.pushPose();
            try {
                poseStack.translate(0.0f, bounceY * PetBackAccessoryGeometry.PIXEL, 0.0f);
                submitMesh(poseStack, collector, packedLight, carrier);
                if (isAquarium) {
                    submitBatch(
                            poseStack,
                            collector,
                            packedLight,
                            PetBackAccessoryGeometry.aquariumKelpBatch(
                                    data.ageTicks(), reduceMotion));
                    submitBatch(
                            poseStack,
                            collector,
                            packedLight,
                            PetBackAccessoryGeometry.aquariumWaterBatch(
                                    data.ageTicks(), reduceMotion));
                }
                if (vanillaModels != null) {
                    vanillaModels.submitPet(
                            poseStack,
                            collector,
                            packedLight,
                            data.entry(),
                            anim,
                            data.ageTicks(),
                            reduceMotion);
                }
            } finally {
                poseStack.popPose();
            }
        } finally {
            poseStack.popPose();
        }
    }

    static void submitMeshStatic(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            CarrierMesh mesh) {
        submitMesh(poseStack, collector, packedLight, mesh);
    }

    static void submitBatchStatic(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            TexturedBatch batch) {
        submitBatch(poseStack, collector, packedLight, batch);
    }

    private static void submitMesh(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            CarrierMesh mesh) {
        for (TexturedBatch batch : mesh.batches()) {
            submitBatch(poseStack, collector, packedLight, batch);
        }
    }

    private static void submitBatch(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            TexturedBatch batch) {
        collector.submitCustomGeometry(
                poseStack,
                batch.translucent()
                        ? RenderTypes.entityTranslucent(batch.texture())
                        : RenderTypes.entityCutout(batch.texture()),
                (pose, vc) -> batch.quads().submit(pose, vc, packedLight));
    }
}
