package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.PetBackAccessoryLayer;
import dev.fugu.companion.fabric.client.SplitLimbRig;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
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
        boolean armsBusy =
                entity.isUsingItem()
                        || entity.getAttackAnim(partialTick) > 0.001f
                        || entity.isAutoSpinAttack();
        state.setData(
                PetBackAccessoryLayer.DATA_KEY,
                new PetBackAccessoryLayer.RenderData(
                        opt.get(), ageTicks, walkSpeed, sneaking, gliding, armsBusy));
    }

    @Inject(
            method =
                    "renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Lnet/minecraft/client/model/geom/ModelPart;Z)V",
            at = @At("HEAD"))
    private void fugu$restoreSplitLimbsForFirstPersonHand(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            Identifier skinTex,
            ModelPart armPart,
            boolean showSleeve,
            CallbackInfo ci) {
        SplitLimbRig.restoreIdleIfPresent(this.getModel());
    }

    @Inject(
            method =
                    "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
            at = @At("TAIL"))
    private void fugu$applyRootMotionTransform(
            AvatarRenderState state,
            PoseStack poseStack,
            float bodyRot,
            float scale,
            CallbackInfo ci) {
        if (!CombatMotionRuntime.isNormalStandingPose(state)) {
            return;
        }
        ActorRenderPose pose = state.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0.0f) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        boolean reduceMotion = FovClientSettings.reduceMotion();
        RootTransform rt =
                RigPoseMapper.toRootTransform(
                        pose.frame(), pose.bodyYawDeg(), pose.blendWeight(), reduceMotion);
        // Undo LivingEntityRenderer's Y rotation (180 - bodyRot) so world lunge aligns with bodyYaw.
        Vector3f localOffset =
                new Vector3f(rt.wx(), rt.wy(), rt.wz())
                        .rotateY((float) -Math.toRadians(180.0 - bodyRot));
        float jitterX = (!reduceMotion && pose.inHitstop()) ? pose.hitstopJitterX() : 0.0f;
        if (localOffset.x != 0.0f
                || localOffset.y != 0.0f
                || localOffset.z != 0.0f
                || jitterX != 0.0f) {
            poseStack.translate(localOffset.x + jitterX, localOffset.y, localOffset.z);
        }
        boolean hasRot =
                Math.abs(rt.rxDeg()) > 1.0e-4f
                        || Math.abs(rt.ryDeg()) > 1.0e-4f
                        || Math.abs(rt.rzDeg()) > 1.0e-4f;
        boolean hasScale =
                Math.abs(rt.sx() - 1.0f) > 1.0e-4f
                        || Math.abs(rt.sy() - 1.0f) > 1.0e-4f
                        || Math.abs(rt.sz() - 1.0f) > 1.0e-4f;
        if (hasRot || hasScale) {
            float pivotY = RigPoseMapper.ROOT_ROTATION_PIVOT_Y;
            poseStack.translate(0.0f, pivotY, 0.0f);
            if (hasRot) {
                poseStack.mulPose(CombatRigV2Math.rootRotationQuaternion(rt));
            }
            if (hasScale) {
                poseStack.scale(rt.sx(), rt.sy(), rt.sz());
            }
            poseStack.translate(0.0f, -pivotY, 0.0f);
        }
    }
}
