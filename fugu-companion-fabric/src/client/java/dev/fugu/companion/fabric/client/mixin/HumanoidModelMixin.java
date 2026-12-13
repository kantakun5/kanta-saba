package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.CombatRigV2Math.PartTransform;
import dev.fugu.companion.fabric.client.CombatRigV2Math.TorsoFkResult;
import dev.fugu.companion.fabric.client.SplitLimbRig;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies V2 Torso FK (hip-pivoted upper body carrying head/helmet/chestplate/arms with zero gaps)
 * and Split-Limb UV bending to BOTH {@link PlayerModel} AND all humanoid armor models (base armor,
 * trims, and enchantment glint) whenever an {@link AvatarRenderState} carries an active combat
 * motion pose.
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelMixin<T extends HumanoidRenderState> {
    @Shadow @Final public ModelPart head;
    @Shadow @Final public ModelPart body;
    @Shadow @Final public ModelPart rightArm;
    @Shadow @Final public ModelPart leftArm;
    @Shadow @Final public ModelPart rightLeg;
    @Shadow @Final public ModelPart leftLeg;

    @Inject(
            method =
                    "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V",
            at = @At("TAIL"))
    private void fugu$applyCombatRigV2(T state, CallbackInfo ci) {
        HumanoidModel<?> self = (HumanoidModel<?>) (Object) this;
        if (!(state instanceof AvatarRenderState avatarState)
                || !CombatMotionRuntime.isNormalStandingPose(avatarState)) {
            SplitLimbRig.restoreIdleIfPresent(self);
            return;
        }
        ActorRenderPose pose = avatarState.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0.0f) {
            SplitLimbRig.restoreIdleIfPresent(self);
            return;
        }

        boolean leftHanded = avatarState.mainArm == HumanoidArm.LEFT;
        TorsoFkResult fk =
                CombatRigV2Math.computeTorsoFk(
                        pose.frame(),
                        pose.blendWeight(),
                        leftHanded,
                        fugu$readPart(this.body),
                        fugu$readPart(this.head),
                        fugu$readPart(this.rightArm),
                        fugu$readPart(this.leftArm),
                        fugu$readPart(this.rightLeg),
                        fugu$readPart(this.leftLeg),
                        fugu$initialPos(this.body),
                        fugu$initialPos(this.head),
                        fugu$initialPos(this.rightArm),
                        fugu$initialPos(this.leftArm),
                        fugu$initialPos(this.rightLeg),
                        fugu$initialPos(this.leftLeg),
                        pose.legBlendWeight(),
                        pose.idleStance());

        fugu$writePart(this.body, fk.body());
        fugu$writePart(this.head, fk.head());
        fugu$writePart(this.rightArm, fk.rightArm());
        fugu$writePart(this.leftArm, fk.leftArm());
        fugu$writePart(this.rightLeg, fk.rightLeg());
        fugu$writePart(this.leftLeg, fk.leftLeg());

        SplitLimbRig rig = SplitLimbRig.getOrCreate(self);
        if (rig != null) {
            rig.apply(pose.frame(), pose.blendWeight(), pose.legBlendWeight(), leftHanded);
        }

        // Record diagnostics once per skin PlayerModel (armor PlayerModels have empty sleeve parts).
        if (!pose.idleStance() && (Object) this instanceof PlayerModel pm && !pm.rightSleeve.isEmpty()) {
            ModelPart mainArmPart = leftHanded ? this.leftArm : this.rightArm;
            CombatMotionRuntime.get().recordSkeletalApply(mainArmPart.xRot);
        }
    }

    @Unique
    private static PartTransform fugu$readPart(ModelPart part) {
        return new PartTransform(part.x, part.y, part.z, part.xRot, part.yRot, part.zRot);
    }

    @Unique
    private static Vector3f fugu$initialPos(ModelPart part) {
        PartPose init = part.getInitialPose();
        return new Vector3f(init.x(), init.y(), init.z());
    }

    @Unique
    private static void fugu$writePart(ModelPart part, PartTransform t) {
        part.setPos(t.x(), t.y(), t.z());
        part.setRotation(t.xRot(), t.yRot(), t.zRot());
    }
}
