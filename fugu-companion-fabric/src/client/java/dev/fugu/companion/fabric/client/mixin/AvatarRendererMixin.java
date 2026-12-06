package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.PetBackAccessoryLayer;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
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
public abstract class AvatarRendererMixin<AvatarlikeEntity extends Avatar & ClientAvatarEntity>
        extends LivingEntityRenderer<AvatarlikeEntity, AvatarRenderState, PlayerModel> {
    protected AvatarRendererMixin(
            EntityRendererProvider.Context context, PlayerModel model, float shadowRadius) {
        super(context, model, shadowRadius);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fugu$addPetBackAccessoryLayer(
            EntityRendererProvider.Context context, boolean slim, CallbackInfo ci) {
        this.addLayer(new PetBackAccessoryLayer(this, context.getModelSet()));
    }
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
                    "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL"))
    private void fugu$extractPetBackAccessory(
            Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo ci) {
        if (entity == null) {
            state.setData(PetBackAccessoryLayer.DATA_KEY, null);
            return;
        }
        Optional<BackEntry> opt = PetBackAccessoryState.get().entryForPlayer(entity.getUUID());
        if (opt.isEmpty()) {
            state.setData(PetBackAccessoryLayer.DATA_KEY, null);
            return;
        }
        float ageTicks = entity.tickCount + partialTick;
        float walkSpeed = entity.walkAnimation.speed(partialTick);
        boolean sneaking = entity.isCrouching();
        boolean gliding = entity.isFallFlying();
        state.setData(
                PetBackAccessoryLayer.DATA_KEY,
                new PetBackAccessoryLayer.RenderData(
                        opt.get(), ageTicks, walkSpeed, sneaking, gliding));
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
