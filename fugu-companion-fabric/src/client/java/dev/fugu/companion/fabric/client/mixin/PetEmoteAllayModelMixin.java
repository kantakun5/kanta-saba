package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime.PetRenderData;
import net.minecraft.client.model.animal.allay.AllayModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.AllayRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated B-201 Allay skeletal reaction: two-arm hug sway and sparkling wing flutter! */
@Mixin(AllayModel.class)
public abstract class PetEmoteAllayModelMixin {
    @Shadow private ModelPart head;
    @Shadow private ModelPart right_arm;
    @Shadow private ModelPart left_arm;
    @Shadow private ModelPart right_wing;
    @Shadow private ModelPart left_wing;

    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/AllayRenderState;)V", at = @At("TAIL"))
    private void fugu$animatePettedAllay(AllayRenderState state, CallbackInfo ci) {
        PetRenderData data = state.getData(PetEmoteRuntime.PET_DATA_KEY);
        if (data == null || data.pose() == null || data.pose().blend() <= 0.001f) {
            return;
        }
        PetPose p = data.pose();
        float b = p.blend();
        double t = data.ageSec();
        float hug = (float) Math.sin(t * 10.0d) * 0.25f * b;
        this.right_arm.xRot += (-1.15f - this.right_arm.xRot) * b + hug;
        this.left_arm.xRot += (-1.15f - this.left_arm.xRot) * b - hug;
        this.right_arm.zRot += (-0.35f - this.right_arm.zRot) * b;
        this.left_arm.zRot += (0.35f - this.left_arm.zRot) * b;
        float flutter = (float) Math.sin(t * p.limbPaddleFreq()) * 0.55f * b;
        this.right_wing.yRot += flutter;
        this.left_wing.yRot -= flutter;
        this.head.zRot += (float) Math.sin(t * 7.5d) * p.headTiltRad() * b;
    }
}
