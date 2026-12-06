package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime.PetRenderData;
import net.minecraft.client.model.animal.parrot.ParrotModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.ParrotRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated B-201 Parrot skeletal reaction: joyful wing flutter, head tilt, and tail rhythm bounce! */
@Mixin(ParrotModel.class)
public abstract class PetEmoteParrotModelMixin {
    @Shadow private ModelPart head;
    @Shadow private ModelPart tail;
    @Shadow private ModelPart leftWing;
    @Shadow private ModelPart rightWing;

    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/ParrotRenderState;)V", at = @At("TAIL"))
    private void fugu$animatePettedParrot(ParrotRenderState state, CallbackInfo ci) {
        PetRenderData data = state.getData(PetEmoteRuntime.PET_DATA_KEY);
        if (data == null || data.pose() == null || data.pose().blend() <= 0.001f) {
            return;
        }
        PetPose p = data.pose();
        float b = p.blend();
        double t = data.ageSec();
        float flap = (float) Math.abs(Math.sin(t * p.limbPaddleFreq())) * p.limbPaddleAmp() * b;
        this.leftWing.zRot -= flap;
        this.rightWing.zRot += flap;
        this.head.zRot += (float) Math.sin(t * 8.5d) * p.headTiltRad() * b;
        this.tail.xRot += (float) Math.sin(t * p.tailWagFreq()) * 0.35f * b;
    }
}
