package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.FirstPersonFeelDelta;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.FirstPersonJobPose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.FirstPersonDelta;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.JobOffhandItems;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererMixin {
    @Shadow private ItemStack mainHandItem;
    @Shadow private ItemStack offHandItem;
    @Unique private boolean fugu$wasOnGround = true;
    @Unique private float fugu$peakAirFallSpeed = 0.0f;
    @Unique private long fugu$landDipStartMs = 0L;
    @Unique private float fugu$landDipStrength = 0.0f;

    @Shadow
    public abstract void renderItem(
            LivingEntity entity,
            ItemStack stack,
            ItemDisplayContext displayContext,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light);

    @Inject(
            method =
                    "submitArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V",
                            ordinal = 0,
                            shift = At.Shift.AFTER))
    private void fugu$applyFirstPersonMotion(
            AbstractClientPlayer player,
            float partialTick,
            float xRot,
            InteractionHand hand,
            float attackAnim,
            ItemStack item,
            float equippedProgress,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            CallbackInfo ci) {
        if (fugu$isFirstPersonSuppressed(player, item)) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Path gameDir =
                (client != null && client.gameDirectory != null)
                        ? client.gameDirectory.toPath()
                        : null;
        FovClientSettings.ensureLoaded(gameDir);
        CombatClientSettings.get().ensureLoaded(gameDir);
        boolean reduceMotion = FovClientSettings.reduceMotion();

        UUID localId =
                (client != null && client.player != null)
                        ? client.player.getUUID()
                        : player.getUUID();
        boolean isLocal = localId != null && localId.equals(player.getUUID());
        boolean mainHand = hand == InteractionHand.MAIN_HAND;
        boolean leftHanded = player.getMainArm() == HumanoidArm.LEFT;
        float handSign = leftHanded ? -1.0f : 1.0f;

        String previewJob = isLocal ? CombatMotionRuntime.previewJobOverride() : "";
        boolean hasPreview = !previewJob.isEmpty();
        boolean inCombat = isLocal && (CombatHudState.get().isCombatMode() || hasPreview);

        ActorRenderPose pose = CombatMotionRuntime.get().sampleForActor(player.getUUID(), localId);
        String rawJob = "";
        if (pose != null && !pose.jobId().isEmpty()) {
            rawJob = pose.jobId();
        } else if (hasPreview) {
            rawJob = previewJob;
        } else if (isLocal) {
            rawJob = CombatHudState.get().snapshot().map(CombatStateSnapshot::job).orElse("");
        }
        String jobId = JobVisualProfile.normalizeJobId(rawJob);
        float timeSec = (player.tickCount + partialTick) / 20.0f;
        FirstPersonJobPose fpJob =
                (inCombat && !jobId.isEmpty() && !player.isUsingItem())
                        ? JobVisualProfile.firstPersonPose(jobId, timeSec, reduceMotion)
                        : FirstPersonJobPose.IDENTITY;
        float landDip = fugu$stepAndSampleLandDip(player, isLocal && mainHand, reduceMotion);
        boolean feelEligible =
                mainHand && inCombat && !jobId.isEmpty() && !player.isUsingItem() && !reduceMotion;
        FirstPersonFeelDelta fpFeel = FirstPersonFeelDelta.ZERO;
        if (feelEligible) {
            float walkSpeed = hasPreview ? 0.0f : player.walkAnimation.speed(partialTick);
            float strafeVel = hasPreview ? 0.0f : fugu$computeStrafeVel(player);
            boolean inHitstop =
                    (pose != null && pose.inHitstop())
                            || CombatMotionRuntime.get().isLocalHitstopActive(client);
            float hitstopJitter =
                    (pose != null && pose.inHitstop())
                            ? pose.hitstopJitterX()
                            : CombatMotionRuntime.get().localHitstopJitter(client);
            fpFeel =
                    JobVisualProfile.computeFirstPersonFeel(
                            jobId,
                            timeSec,
                            walkSpeed,
                            strafeVel,
                            landDip,
                            inHitstop,
                            hitstopJitter,
                            false);
        }

        if (pose != null && pose.frame() != null && pose.blendWeight() > 0f) {
            if (feelEligible) {
                fugu$applyFirstPersonFeelDelta(poseStack, fpFeel, handSign, 1.0f);
            }
            FirstPersonDelta fp =
                    RigPoseMapper.toFirstPersonDelta(
                            pose.frame(), pose.blendWeight(), mainHand, reduceMotion, leftHanded);
            float rxDeg = fp.rxDeg();
            float ryDeg = fp.ryDeg();
            float rzDeg = fp.rzDeg();
            if (mainHand && inCombat && !jobId.isEmpty() && !player.isUsingItem()) {
                float sharp = fpJob.swingSharpness();
                rxDeg = CombatMotionRuntime.clampFirstPersonSwingAngle(rxDeg * sharp);
                rzDeg = CombatMotionRuntime.clampFirstPersonSwingAngle(rzDeg * sharp);
            }
            if (fp.tx() != 0f || fp.ty() != 0f || fp.tz() != 0f) {
                poseStack.translate(fp.tx(), fp.ty(), fp.tz());
            }
            if (rxDeg != 0f || ryDeg != 0f || rzDeg != 0f) {
                poseStack.mulPose(
                        new Quaternionf()
                                .rotationYXZ(
                                        (float) Math.toRadians(ryDeg),
                                        (float) Math.toRadians(rxDeg),
                                        (float) Math.toRadians(rzDeg)));
            }
            // Conservative 1st-person weapon smear scale (clamped to [0.85, 1.25] for zero near-plane clipping).
            if (!reduceMotion && item != null && !item.isEmpty()) {
                BonePose weaponBone = pose.frame().bone(mainHand ? "weapon" : "leftWeapon");
                if (mainHand || CombatRigV2Math.isWeaponBoneActive(weaponBone)) {
                    WeaponTransform wt =
                            RigPoseMapper.toWeaponTransform(weaponBone, pose.blendWeight(), false);
                    float sx = CombatRigV2Math.clampFirstPersonWeaponScale(wt.sx());
                    float sy = CombatRigV2Math.clampFirstPersonWeaponScale(wt.sy());
                    float sz = CombatRigV2Math.clampFirstPersonWeaponScale(wt.sz());
                    if (Math.abs(sx - 1.0f) > 1.0e-4f
                            || Math.abs(sy - 1.0f) > 1.0e-4f
                            || Math.abs(sz - 1.0f) > 1.0e-4f) {
                        poseStack.scale(sx, sy, sz);
                    }
                }
            }
            if (mainHand) {
                CombatMotionRuntime.get().recordFirstPersonApply(rxDeg);
            }
            return;
        }

        // Resting 1st-person job pose when no active clip overrides main hand.
        if (!mainHand || !inCombat || jobId.isEmpty() || player.isUsingItem()) {
            return;
        }
        float drawBlend =
                hasPreview
                        ? 1.0f
                        : CombatMotionRuntime.get()
                                .drawBlend(player.getUUID(), System.currentTimeMillis());
        if (drawBlend <= 0.001f) {
            return;
        }
        if (feelEligible) {
            fugu$applyFirstPersonFeelDelta(poseStack, fpFeel, handSign, drawBlend);
        }
        float weight = drawBlend * (reduceMotion ? 0.45f : 1.0f);
        float tx = fpJob.mainTx() * handSign * weight;
        float ty = fpJob.mainTy() * weight;
        float tz = fpJob.mainTz() * weight;
        float rxDeg = fpJob.mainRxDeg() * weight;
        float ryDeg = fpJob.mainRyDeg() * handSign * weight;
        float rzDeg = fpJob.mainRzDeg() * handSign * weight;
        if (tx != 0f || ty != 0f || tz != 0f) {
            poseStack.translate(tx, ty, tz);
        }
        if (rxDeg != 0f || ryDeg != 0f || rzDeg != 0f) {
            poseStack.mulPose(
                    new Quaternionf()
                            .rotationYXZ(
                                    (float) Math.toRadians(ryDeg),
                                    (float) Math.toRadians(rxDeg),
                                    (float) Math.toRadians(rzDeg)));
        }
        CombatMotionRuntime.get().recordFirstPersonApply(rxDeg);
    }

    @Inject(
            method =
                    "submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V",
            at = @At("TAIL"))
    private void fugu$submitVirtualOffhandPeek(
            float partialTick,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            LocalPlayer player,
            int light,
            CallbackInfo ci) {
        if (player == null || fugu$isFirstPersonSuppressed(player, this.mainHandItem)) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Path gameDir =
                (client != null && client.gameDirectory != null)
                        ? client.gameDirectory.toPath()
                        : null;
        FovClientSettings.ensureLoaded(gameDir);
        CombatClientSettings.get().ensureLoaded(gameDir);

        String previewJob = CombatMotionRuntime.previewJobOverride();
        boolean hasPreview = !previewJob.isEmpty();
        boolean combatMode = CombatHudState.get().isCombatMode() || hasPreview;
        String rawJob =
                hasPreview
                        ? previewJob
                        : CombatHudState.get().snapshot().map(CombatStateSnapshot::job).orElse("");
        String jobId = JobVisualProfile.normalizeJobId(rawJob);
        if (jobId.isEmpty()) {
            return;
        }

        boolean reduceMotion = FovClientSettings.reduceMotion();
        float timeSec = (player.tickCount + partialTick) / 20.0f;
        FirstPersonJobPose fpJob = JobVisualProfile.firstPersonPose(jobId, timeSec, reduceMotion);
        boolean realOffhandEmpty =
                player.getOffhandItem().isEmpty()
                        && (this.offHandItem == null || this.offHandItem.isEmpty());
        ItemStack mainStack = player.getMainHandItem();
        boolean mainHandHasMap =
                (mainStack != null && mainStack.has(DataComponents.MAP_ID))
                        || (this.mainHandItem != null
                                && this.mainHandItem.has(DataComponents.MAP_ID));
        if (!CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                combatMode,
                CombatClientSettings.get().showVirtualOffhand(),
                realOffhandEmpty,
                mainHandHasMap,
                player.isUsingItem(),
                fpJob.offPeekScale())) {
            return;
        }

        ItemStack virtualStack = JobOffhandItems.resolveStack(jobId, mainStack);
        if (virtualStack.isEmpty()) {
            return;
        }
        float drawBlend =
                hasPreview
                        ? 1.0f
                        : CombatMotionRuntime.get()
                                .drawBlend(player.getUUID(), System.currentTimeMillis());
        if (drawBlend <= 0.001f) {
            return;
        }

        boolean leftHanded = player.getMainArm() == HumanoidArm.LEFT;
        float handSign = leftHanded ? -1.0f : 1.0f;
        HumanoidArm offArm = leftHanded ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
        ItemDisplayContext offCtx =
                offArm == HumanoidArm.LEFT
                        ? ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                        : ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;

        float drawSlideY = -0.14f * (1.0f - drawBlend);
        float peekScale = fpJob.offPeekScale() * (0.65f + 0.35f * drawBlend);
        poseStack.pushPose();
        poseStack.translate(
                (-0.14f + fpJob.offPeekTx()) * handSign,
                -0.20f + fpJob.offPeekTy() + drawSlideY,
                -0.68f + fpJob.offPeekTz());
        poseStack.mulPose(
                new Quaternionf()
                        .rotationYXZ(
                                (float) Math.toRadians(fpJob.offPeekRyDeg() * handSign),
                                (float) Math.toRadians(fpJob.offPeekRxDeg()),
                                (float) Math.toRadians(fpJob.offPeekRzDeg() * handSign)));
        poseStack.scale(peekScale, peekScale, peekScale);
        this.renderItem(player, virtualStack, offCtx, poseStack, collector, light);
        poseStack.popPose();
        CombatMotionRuntime.get().recordFirstPersonOffhandPeek();
    }

    @Unique
    private float fugu$stepAndSampleLandDip(
            AbstractClientPlayer player, boolean trackTransition, boolean reduceMotion) {
        if (player == null || reduceMotion) {
            fugu$peakAirFallSpeed = 0.0f;
            fugu$landDipStrength = 0.0f;
            return 0.0f;
        }
        long nowMs = System.currentTimeMillis();
        if (trackTransition) {
            boolean onGround = player.onGround();
            if (!onGround) {
                double vy = player.getDeltaMovement().y;
                if (vy < 0.0) {
                    fugu$peakAirFallSpeed = Math.max(fugu$peakAirFallSpeed, (float) (-vy));
                }
            } else if (!fugu$wasOnGround) {
                if (fugu$peakAirFallSpeed > 0.18f) {
                    fugu$landDipStartMs = nowMs;
                    fugu$landDipStrength =
                            Math.min(1.0f, (fugu$peakAirFallSpeed - 0.18f) / 0.65f);
                }
                fugu$peakAirFallSpeed = 0.0f;
            }
            fugu$wasOnGround = onGround;
        }
        long elapsed = nowMs - fugu$landDipStartMs;
        if (elapsed < 0L || elapsed >= 220L || fugu$landDipStrength <= 0.0f) {
            return 0.0f;
        }
        double prog = elapsed / 220.0;
        return (float) (fugu$landDipStrength * Math.sin(prog * Math.PI) * (1.0 - prog));
    }

    @Unique
    private static float fugu$computeStrafeVel(AbstractClientPlayer player) {
        if (player == null) {
            return 0.0f;
        }
        double yawRad = Math.toRadians(player.getYRot());
        Vec3 vel = player.getDeltaMovement();
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double dot = (vel.x * rightX + vel.z * rightZ) * 4.5;
        return Double.isFinite(dot) ? (float) dot : 0.0f;
    }

    @Unique
    private static void fugu$applyFirstPersonFeelDelta(
            PoseStack poseStack, FirstPersonFeelDelta feel, float handSign, float weight) {
        if (feel == null || weight <= 0.001f) {
            return;
        }
        float tx = feel.tx() * handSign * weight;
        float ty = feel.ty() * weight;
        float tz = feel.tz() * weight;
        float rx = feel.rxDeg() * weight;
        float ry = feel.ryDeg() * handSign * weight;
        float rz = feel.rzDeg() * handSign * weight;
        if (tx != 0f || ty != 0f || tz != 0f) {
            poseStack.translate(tx, ty, tz);
        }
        if (rx != 0f || ry != 0f || rz != 0f) {
            poseStack.mulPose(
                    new Quaternionf()
                            .rotationYXZ(
                                    (float) Math.toRadians(ry),
                                    (float) Math.toRadians(rx),
                                    (float) Math.toRadians(rz)));
        }
    }

    @Unique
    private static boolean fugu$isFirstPersonSuppressed(
            AbstractClientPlayer player, ItemStack mainItem) {
        return player == null
                || player.isSpectator()
                || player.isSleeping()
                || player.isFallFlying()
                || player.isVisuallySwimming()
                || player.isAutoSpinAttack()
                || (mainItem != null && mainItem.has(DataComponents.MAP_ID));
    }

}
