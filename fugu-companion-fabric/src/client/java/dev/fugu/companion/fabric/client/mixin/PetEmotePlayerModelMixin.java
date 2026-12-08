package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetCarryMotionMath;
import dev.fugu.companion.client.pet.PetCarryMotionMath.CradleArmsPose;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PlayerPose;
import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.PetBackAccessoryLayer;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.forge.ForgeWorldMotionRuntime;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated zero-conflict B-201 mixin animating 3P player lean, head tilt, and one/two-handed petting. */
@Mixin(PlayerModel.class)
public abstract class PetEmotePlayerModelMixin extends HumanoidModel<AvatarRenderState> {
    protected PetEmotePlayerModelMixin(ModelPart root) {
        super(root);
    }

    @Inject(
            method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V",
            at = @At("TAIL"))
    private void fugu$applyPetEmotePlayerAnim(AvatarRenderState state, CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        if (state.getData(CombatMotionRuntime.RENDER_POSE_KEY) != null) {
            return;
        }
        PlayerPose pose = state.getData(PetEmoteRuntime.PLAYER_POSE_KEY);
        if (pose == null || pose.blend() <= 0.001f) {
            HammerPose forgePose = state.getData(ForgeWorldMotionRuntime.RENDER_POSE_KEY);
            if (forgePose != null && forgePose.active() && forgePose.blendWeight() > 0.001f) {
                return;
            }
            PetBackAccessoryLayer.RenderData carryData = state.getData(PetBackAccessoryLayer.DATA_KEY);
            if (carryData != null
                    && carryData.entry() != null
                    && !carryData.gliding()
                    && !carryData.armsBusy()
                    && PetBackAccessorySnapshot.isFrontCradle(carryData.entry().carrierStyle())) {
                CradleArmsPose cradle =
                        PetCarryMotionMath.evaluate3PCradle(
                                carryData.entry().species(),
                                carryData.ageTicks(),
                                carryData.walkSpeed(),
                                carryData.sneaking(),
                                FovClientSettings.reduceMotion());
                this.rightArm.xRot = cradle.rightArmXRot();
                this.rightArm.yRot = cradle.rightArmYRot();
                this.rightArm.zRot = cradle.rightArmZRot();
                this.leftArm.xRot = cradle.leftArmXRot();
                this.leftArm.yRot = cradle.leftArmYRot();
                this.leftArm.zRot = cradle.leftArmZRot();
            }
            return;
        }
        float b = pose.blend();
        boolean leftHanded = state.mainArm == HumanoidArm.LEFT;
        float m = leftHanded ? -1f : 1f;

        // Torso lean forward toward pet
        this.body.xRot = fugu$lerp(this.body.xRot, pose.bodyPitch(), b);
        this.body.yRot = fugu$lerp(this.body.yRot, pose.bodyYaw() * m, b);
        this.body.zRot = fugu$lerp(this.body.zRot, pose.bodyRoll() * m, b);

        // Affectionate downward gaze & head tilt
        this.head.xRot = fugu$lerp(this.head.xRot, pose.headPitch(), b);
        this.head.yRot = fugu$lerp(this.head.yRot, pose.headYaw() * m, b);
        this.head.zRot = fugu$lerp(this.head.zRot, pose.headRoll() * m, b);

        // Arms (main arm strokes in SOFT; BOTH arms vigorously rub in WASHIWASHI)
        ModelPart mainArm = leftHanded ? this.leftArm : this.rightArm;
        ModelPart offArm = leftHanded ? this.rightArm : this.leftArm;
        mainArm.xRot = fugu$lerp(mainArm.xRot, pose.rightArmPitch(), b);
        mainArm.yRot = fugu$lerp(mainArm.yRot, pose.rightArmYaw() * m, b);
        mainArm.zRot = fugu$lerp(mainArm.zRot, pose.rightArmRoll() * m, b);
        offArm.xRot = fugu$lerp(offArm.xRot, pose.leftArmPitch(), b);
        offArm.yRot = fugu$lerp(offArm.yRot, pose.leftArmYaw() * m, b);
        offArm.zRot = fugu$lerp(offArm.zRot, pose.leftArmRoll() * m, b);

        // Slight knee bend to match crouch translate
        float knee = Math.max(0f, -pose.bodyTranslateY() * 1.4f);
        this.rightLeg.z += knee * 3.0f * b;
        this.leftLeg.z += knee * 3.0f * b;
        this.rightLeg.xRot = fugu$lerp(this.rightLeg.xRot, -knee * 0.65f, b);
        this.leftLeg.xRot = fugu$lerp(this.leftLeg.xRot, -knee * 0.55f, b);
    }

    @Unique
    private static float fugu$lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
