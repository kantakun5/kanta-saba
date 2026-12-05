package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.FovClientSettings;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Avatar;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
    @Inject(
            method =
                    "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$extractActorMotionPose(
            Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            state.setData(CombatMotionRuntime.RENDER_POSE_KEY, null);
            return;
        }
        Minecraft client = Minecraft.getInstance();
        UUID localId = (client != null && client.player != null) ? client.player.getUUID() : null;
        float bodyYawDeg = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        ActorRenderPose pose =
                CombatMotionRuntime.get().sampleForActor(entity.getUUID(), localId, bodyYawDeg);
        state.setData(CombatMotionRuntime.RENDER_POSE_KEY, pose);
    }

    @Inject(
            method =
                    "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("TAIL"))
    private void fugu$applyRootMotionOffset(
            AvatarRenderState state,
            PoseStack poseStack,
            float bodyRot,
            float scale,
            CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        ActorRenderPose pose = state.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0f) {
            return;
        }
        Vec3f worldOffset =
                RigPoseMapper.toRootWorldOffset(
                        pose.frame().bone("body"), pose.bodyYawDeg(), pose.blendWeight());
        // Undo LivingEntityRenderer's Y rotation (180 - bodyRot) so world lunge aligns with bodyYaw.
        Vector3f localOffset =
                new Vector3f(worldOffset.x(), worldOffset.y(), worldOffset.z())
                        .rotateY((float) -Math.toRadians(180.0 - bodyRot));
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        float jitterX =
                (!FovClientSettings.reduceMotion() && pose.inHitstop())
                        ? pose.hitstopJitterX()
                        : 0f;
        if (localOffset.x != 0f || localOffset.y != 0f || localOffset.z != 0f || jitterX != 0f) {
            poseStack.translate(localOffset.x + jitterX, localOffset.y, localOffset.z);
        }
    }
}
