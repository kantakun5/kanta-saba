package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime.PetRenderData;
import net.minecraft.client.model.animal.wolf.WolfModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.WolfRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated B-201 Wolf skeletal reaction: turbo tail wag, affectionate nuzzle, and 4-paw paddle while belly-up! */
@Mixin(WolfModel.class)
public abstract class PetEmoteWolfModelMixin {
    @Shadow protected ModelPart head;
    @Shadow protected ModelPart rightHindLeg;
    @Shadow protected ModelPart leftHindLeg;
    @Shadow protected ModelPart rightFrontLeg;
    @Shadow protected ModelPart leftFrontLeg;
    @Shadow protected ModelPart tail;

    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/WolfRenderState;)V", at = @At("TAIL"))
    private void fugu$animatePettedWolf(WolfRenderState state, CallbackInfo ci) {
        PetRenderData data = state.getData(PetEmoteRuntime.PET_DATA_KEY);
        if (data == null || data.pose() == null || data.pose().blend() <= 0.001f) {
            return;
        }
        PetPose p = data.pose();
        float b = p.blend();
        double t = data.ageSec();
        // Turbo tail wag!
        this.tail.yRot += (float) Math.sin(t * p.tailWagFreq()) * p.tailWagAmp() * b;
        this.tail.xRot = Math.min(this.tail.xRot, 1.35f) - 0.25f * b;
        // Affectionate head tilt & upward nuzzle so eyes/ears/collar stay clearly visible
        this.head.zRot += (float) Math.sin(t * 7.5d) * p.headTiltRad() * b;
        this.head.xRot += (PetEmoteCodec.PHASE_CLIMAX.equals(data.phase()) ? -0.10f : -0.16f) * b;
        // 4-paw joyful air paddle (strongest in CLIMAX belly-up roll!)
        float paddle = (float) Math.sin(t * p.limbPaddleFreq()) * p.limbPaddleAmp() * b;
        this.rightFrontLeg.xRot += paddle;
        this.leftFrontLeg.xRot -= paddle;
        this.rightHindLeg.xRot -= paddle * 0.85f;
        this.leftHindLeg.xRot += paddle * 0.85f;
    }
}
