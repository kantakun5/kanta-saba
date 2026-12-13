package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandKind;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandSpringState;
import dev.fugu.companion.client.combat.motion.MotionPoseBlender;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.PeerCombatInfo;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.JobOffhandItems;
import dev.fugu.companion.fabric.client.PetBackAccessoryLayer;
import dev.fugu.companion.fabric.client.PetEmoteRuntime;
import dev.fugu.companion.fabric.client.SplitLimbRig;
import dev.fugu.companion.fabric.client.forge.ForgeWorldMotionRuntime;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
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
        if (entity == null || !CombatMotionRuntime.isNormalStandingPose(state)) {
            state.setData(CombatMotionRuntime.RENDER_POSE_KEY, null);
            state.setData(CombatMotionRuntime.JOB_VISUAL_KEY, null);
            Minecraft mc = Minecraft.getInstance();
            if (entity != null && mc != null && mc.player != null && mc.player.getUUID().equals(entity.getUUID())) {
                CombatMotionRuntime.get().recordLocalVisualDiagnostic(null, null);
            }
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Path gameDir =
                (client == null || client.gameDirectory == null)
                        ? null
                        : client.gameDirectory.toPath();
        FovClientSettings.ensureLoaded(gameDir);
        CombatClientSettings.get().ensureLoaded(gameDir);

        UUID localId = (client != null && client.player != null) ? client.player.getUUID() : null;
        boolean isLocalPlayer = localId != null && localId.equals(entity.getUUID());
        String previewJob = isLocalPlayer ? CombatMotionRuntime.previewJobOverride() : "";
        boolean hasPreviewOverride = !previewJob.isEmpty();
        PeerCombatInfo peerInfo =
                isLocalPlayer
                        ? PeerCombatInfo.NONE
                        : CombatMotionRuntime.get().resolvePeerCombatInfo(entity.getUUID());
        boolean inCombat =
                isLocalPlayer
                        ? (CombatHudState.get().isCombatMode() || hasPreviewOverride)
                        : peerInfo.combatMode();

        float bodyYawDeg = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        ActorRenderPose activePose =
                CombatMotionRuntime.get().sampleForActor(entity.getUUID(), localId, bodyYawDeg);

        boolean forgeActive = ForgeWorldMotionRuntime.sampleForActor(entity.getUUID()) != null;
        boolean petEmoteActive = PetEmoteRuntime.samplePlayerPose(entity.getUUID()) != null;
        boolean petCarryActive = false;
        Optional<BackEntry> backOpt = PetBackAccessoryState.get().entryForPlayer(entity.getUUID());
        if (backOpt.isPresent()
                && PetBackAccessorySnapshot.isFrontCradle(backOpt.get().carrierStyle())
                && !entity.isFallFlying()) {
            boolean armsBusy =
                    entity.isUsingItem()
                            || entity.getAttackAnim(partialTick) > 0.001f
                            || entity.isAutoSpinAttack();
            petCarryActive = !armsBusy;
        }
        boolean busyWithForgeOrPet = forgeActive || petEmoteActive || petCarryActive;
        boolean busyWithAction =
                !hasPreviewOverride
                        && (state.isPassenger
                                || entity.isPassenger()
                                || entity.isUsingItem()
                                || entity.getAttackAnim(partialTick) > 0.001f
                                || entity.onClimbable()
                                || fugu$isVanillaBusyArmPose(state.rightArmPose)
                                || fugu$isVanillaBusyArmPose(state.leftArmPose));

        String rawJob = "";
        if (activePose != null && !activePose.jobId().isEmpty()) {
            rawJob = activePose.jobId();
        } else if (hasPreviewOverride) {
            rawJob = previewJob;
        } else if (isLocalPlayer) {
            rawJob = CombatHudState.get().snapshot().map(CombatStateSnapshot::job).orElse("");
        } else if (inCombat) {
            rawJob = peerInfo.jobId();
        }
        String jobId = JobVisualProfile.normalizeJobId(rawJob);

        boolean reduceMotion = FovClientSettings.reduceMotion();
        float timeSec = (entity.tickCount + partialTick) / 20.0f;
        float walkSpeed = hasPreviewOverride ? 0.0f : entity.walkAnimation.speed(partialTick);
        boolean sneaking = !hasPreviewOverride && entity.isCrouching();
        float stand = JobVisualProfile.standFactor(walkSpeed);
        float drawBlend =
                hasPreviewOverride
                        ? 1.0f
                        : CombatMotionRuntime.get()
                                .drawBlend(entity.getUUID(), System.currentTimeMillis());

        ActorRenderPose effectivePose = null;
        if (activePose != null && activePose.frame() != null) {
            EvaluatedFrame activeFrame =
                    JobVisualProfile.applyWeaponWeightFollowThrough(
                            jobId,
                            activePose.clip(),
                            activePose.frame(),
                            activePose.currentFrame(),
                            reduceMotion);
            float clipLegW =
                    MotionPoseBlender.computeClipLegBlendWeight(
                            activePose.clip(),
                            activePose.currentFrame(),
                            activePose.blendWeight(),
                            walkSpeed);
            if (inCombat
                    && !jobId.isEmpty()
                    && !busyWithForgeOrPet
                    && activePose.blendWeight() < 0.999f) {
                EvaluatedFrame idleFrame =
                        JobVisualProfile.evaluateCombatIdleStance(
                                jobId, timeSec, walkSpeed, sneaking, reduceMotion);
                if (idleFrame != null) {
                    CombatMotionRuntime.get().recordIdleFrame(entity.getUUID(), idleFrame);
                }
                if (idleFrame != null && drawBlend > 0.001f) {
                    EvaluatedFrame blendedFrame =
                            MotionPoseBlender.blendFrames(
                                    idleFrame, activeFrame, activePose.blendWeight());
                    float blendedLegW =
                            Mth.lerp(activePose.blendWeight(), stand * drawBlend, clipLegW);
                    effectivePose =
                            new ActorRenderPose(
                                    blendedFrame,
                                    drawBlend,
                                    activePose.inHitstop(),
                                    activePose.hitstopJitterX(),
                                    bodyYawDeg,
                                    false,
                                    jobId,
                                    blendedLegW,
                                    activePose.clip(),
                                    activePose.currentFrame());
                } else {
                    effectivePose =
                            new ActorRenderPose(
                                    activeFrame,
                                    activePose.blendWeight(),
                                    activePose.inHitstop(),
                                    activePose.hitstopJitterX(),
                                    bodyYawDeg,
                                    false,
                                    jobId,
                                    clipLegW,
                                    activePose.clip(),
                                    activePose.currentFrame());
                }
            } else {
                effectivePose =
                        new ActorRenderPose(
                                activeFrame,
                                activePose.blendWeight(),
                                activePose.inHitstop(),
                                activePose.hitstopJitterX(),
                                bodyYawDeg,
                                false,
                                jobId,
                                clipLegW,
                                activePose.clip(),
                                activePose.currentFrame());
            }
        } else if (inCombat
                && !jobId.isEmpty()
                && !busyWithForgeOrPet
                && !busyWithAction) {
            EvaluatedFrame idleFrame =
                    JobVisualProfile.evaluateCombatIdleStance(
                            jobId, timeSec, walkSpeed, sneaking, reduceMotion);
            if (idleFrame != null) {
                CombatMotionRuntime.get().recordIdleFrame(entity.getUUID(), idleFrame);
                if (drawBlend > 0.001f) {
                    effectivePose =
                            new ActorRenderPose(
                                    idleFrame,
                                    drawBlend,
                                    false,
                                    0.0f,
                                    bodyYawDeg,
                                    true,
                                    jobId,
                                    stand * drawBlend);
                }
            }
        }
        state.setData(CombatMotionRuntime.RENDER_POSE_KEY, effectivePose);

        boolean combatVisualActive =
                CombatMotionRuntime.isCombatVisualActive(
                        inCombat, activePose != null, busyWithForgeOrPet, busyWithAction);
        boolean virtualOffhandActive = false;
        if (CombatClientSettings.get().showVirtualOffhand()
                && !jobId.isEmpty()
                && !busyWithForgeOrPet
                && !busyWithAction
                && combatVisualActive) {
            HumanoidArm offArm =
                    (state.mainArm != null ? state.mainArm : HumanoidArm.RIGHT).getOpposite();
            ItemStackRenderState offItemState =
                    offArm == HumanoidArm.LEFT ? state.leftHandItemState : state.rightHandItemState;
            ItemStack offItemStack =
                    offArm == HumanoidArm.LEFT ? state.leftHandItemStack : state.rightHandItemStack;
            if (offItemState != null
                    && offItemState.isEmpty()
                    && (offItemStack == null || offItemStack.isEmpty())) {
                boolean hasActiveLeftBone =
                        effectivePose != null
                                && effectivePose.frame() != null
                                && (effectivePose.frame().clipHasLeftWeapon()
                                        || CombatRigV2Math.isWeaponBoneActive(
                                                effectivePose.frame().bone("leftWeapon")));
                boolean inCombatIdle = effectivePose != null && effectivePose.idleStance();
                if (JobVisualProfile.shouldShowVirtualOffhand(
                        jobId, hasActiveLeftBone, inCombatIdle)) {
                    ItemStack virtualStack =
                            JobOffhandItems.resolveStack(jobId, state.getMainHandItemStack());
                    if (!virtualStack.isEmpty() && client != null) {
                        ItemDisplayContext ctx =
                                offArm == HumanoidArm.LEFT
                                        ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                                        : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
                        client.getItemModelResolver()
                                .updateForLiving(offItemState, virtualStack, ctx, entity);
                        virtualOffhandActive = !offItemState.isEmpty();
                    }
                }
            }
        }
        float offLagX = 0.0f;
        float offLagY = 0.0f;
        float offLagZ = 0.0f;
        float offYawLagDeg = 0.0f;
        if (virtualOffhandActive && !hasPreviewOverride) {
            OffhandKind kind = JobVisualProfile.offhandKind(jobId);
            if (kind == OffhandKind.ARCANE_GRIMOIRE
                    || kind == OffhandKind.HOLY_RELIC
                    || kind == OffhandKind.SOUL_LANTERN) {
                float wx = (float) Mth.lerp(partialTick, entity.xo, entity.getX());
                float wy = (float) Mth.lerp(partialTick, entity.yo, entity.getY());
                float wz = (float) Mth.lerp(partialTick, entity.zo, entity.getZ());
                OffhandSpringState spring =
                        CombatMotionRuntime.get()
                                .stepOffhandSpring(
                                        entity.getUUID(),
                                        wx,
                                        wy,
                                        wz,
                                        bodyYawDeg,
                                        System.nanoTime(),
                                        FovClientSettings.reduceMotion());
                offLagX = spring.lagX();
                offLagY = spring.lagY();
                offLagZ = spring.lagZ();
                offYawLagDeg = spring.yawLagDeg();
            }
        }
        JobVisualRenderState jobVisualState =
                new JobVisualRenderState(
                        jobId,
                        combatVisualActive,
                        virtualOffhandActive,
                        effectivePose != null && effectivePose.idleStance(),
                        offLagX,
                        offLagY,
                        offLagZ,
                        offYawLagDeg);
        state.setData(CombatMotionRuntime.JOB_VISUAL_KEY, jobVisualState);
        if (isLocalPlayer) {
            CombatMotionRuntime.get().recordLocalVisualDiagnostic(effectivePose, jobVisualState);
        }
    }

    @Unique
    private static boolean fugu$isVanillaBusyArmPose(HumanoidModel.ArmPose armPose) {
        return CombatMotionRuntime.isVanillaBusyArmPose(armPose);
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
