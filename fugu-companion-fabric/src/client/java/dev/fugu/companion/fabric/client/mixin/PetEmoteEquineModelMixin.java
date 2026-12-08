package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.PetEmoteRuntime.PetRenderData;
import net.minecraft.client.model.animal.equine.AbstractEquineModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.EquineRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dedicated zero-conflict B-206 mixin animating Horse, Foal, Donkey, Mule, Skeleton Horse, and
 * Zombie Horse head nuzzle, swishing tail, and joyful front-hoof pawing lift during petting.
 */
@Mixin(AbstractEquineModel.class)
public abstract class PetEmoteEquineModelMixin {
    @Shadow @Final protected ModelPart headParts;
    @Shadow @Final protected ModelPart rightFrontLeg;
    @Shadow @Final protected ModelPart leftFrontLeg;
    @Shadow @Final private ModelPart tail;

    @Inject(
            method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/EquineRenderState;)V",
            at = @At("TAIL"))
    private void fugu$animatePettedEquine(EquineRenderState state, CallbackInfo ci) {
        PetRenderData data = state.getData(PetEmoteRuntime.PET_DATA_KEY);
        if (data == null || data.pose() == null || data.pose().blend() <= 0.001f) {
            return;
        }
        PetPose p = data.pose();
        float b = p.blend();
        double t = data.ageSec();
        boolean climax = PetEmoteCodec.PHASE_CLIMAX.equals(data.phase());

        // Affectionate neck/head nuzzle & happy nod toward the player's hands
        this.headParts.zRot += (float) Math.sin(t * 7.0d) * p.headTiltRad() * b;
        this.headParts.xRot += (climax ? -0.18f : 0.14f) * b;

        // Joyful tail swish
        this.tail.yRot += (float) Math.sin(t * p.tailWagFreq()) * p.tailWagAmp() * b;

        // Proud alternating front-hoof lift & pawing in CLIMAX (subtle happy stomp in WASHIWASHI)
        float paw = (float) Math.sin(t * p.limbPaddleFreq()) * p.limbPaddleAmp() * b;
        float rearLift = climax ? -0.95f * b : 0.0f;
        this.rightFrontLeg.xRot += rearLift + paw;
        this.leftFrontLeg.xRot += rearLift - paw;
    }
}
