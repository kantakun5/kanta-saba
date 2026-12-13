package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.WeaponPresence;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.FovClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * V2 third-person weapon renderer supporting both main-hand ({@code weapon}) and off-hand
 * ({@code leftWeapon}), grip-pivoted translation/YXZ rotation/smear scaling in {@code space="hand"},
 * and detached actor-root orbiting/thrown weapons in {@code space="root"}.
 */
@Mixin(ItemInHandLayer.class)
public abstract class ItemInHandLayerMixin<S extends ArmedEntityRenderState> {
    @Shadow
    private boolean useBabyOffset(S state) {
        throw new AssertionError();
    }

    @Inject(
            method =
                    "submitArmWithItem(Lnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fugu$submitDetachedRootSpaceWeapon(
            S state,
            ItemStackRenderState itemRenderState,
            ItemStack itemStack,
            HumanoidArm arm,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            CallbackInfo ci) {
        if (itemRenderState == null || itemRenderState.isEmpty()) {
            return;
        }
        WeaponTransform wt = fugu$resolveWeaponTransform(state, arm);
        if (wt == null || !wt.rootSpace()) {
            return;
        }
        AvatarRenderState ars = (AvatarRenderState) state;
        ActorRenderPose pose = ars.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        HumanoidArm mainArm = ars.mainArm != null ? ars.mainArm : HumanoidArm.RIGHT;
        float mirrorSign = mainArm == HumanoidArm.LEFT ? -1.0f : 1.0f;

        poseStack.pushPose();
        // Undo AvatarRendererMixin's root.rot & root.scale around the exact model-space pivot so
        // space="root" weapons follow root.pos ONLY, matching Studio viewer3d.js 1:1.
        if (pose != null && pose.frame() != null && pose.blendWeight() > 0.0f) {
            RootTransform rt =
                    RigPoseMapper.toRootTransform(
                            pose.frame(),
                            pose.bodyYawDeg(),
                            pose.blendWeight(),
                            FovClientSettings.reduceMotion());
            boolean hasRootRot = CombatRigV2Math.hasRootRotation(rt);
            boolean hasRootScale = CombatRigV2Math.hasRootScale(rt);
            if (hasRootRot || hasRootScale) {
                float pivotModelY =
                        CombatRigV2Math.modelSpaceRootPivotY(CombatRigV2Math.AVATAR_RENDER_SCALE);
                poseStack.translate(0.0f, pivotModelY, 0.0f);
                if (hasRootScale) {
                    poseStack.scale(
                            CombatRigV2Math.safeInverseScale(rt.sx()),
                            CombatRigV2Math.safeInverseScale(rt.sy()),
                            CombatRigV2Math.safeInverseScale(rt.sz()));
                }
                if (hasRootRot) {
                    poseStack.mulPose(CombatRigV2Math.inverseRootRotationInModelSpace(rt));
                }
                poseStack.translate(0.0f, -pivotModelY, 0.0f);
            }
        }
        JobVisualRenderState jvs = ars.getData(CombatMotionRuntime.JOB_VISUAL_KEY);
        float offLagX = 0.0f;
        float offLagY = 0.0f;
        float offLagZ = 0.0f;
        float offYawLagDeg = 0.0f;
        if (jvs != null && jvs.virtualOffhandActive() && arm != mainArm) {
            offLagX = jvs.offLagX() * mirrorSign;
            offLagY = -jvs.offLagY();
            offLagZ = -jvs.offLagZ();
            offYawLagDeg = jvs.offYawLagDeg() * mirrorSign;
        }
        poseStack.translate(
                wt.tx() * mirrorSign + offLagX,
                CombatRigV2Math.MODEL_SPACE_FEET_Y - wt.ty() + offLagY,
                -wt.tz() + offLagZ);
        if (Math.abs(offYawLagDeg) > 1.0e-4f) {
            poseStack.mulPose(Axis.YP.rotationDegrees(offYawLagDeg));
        }
        WeaponPresence wp = fugu$resolvePresence(state, arm);
        float rxRad = (float) Math.toRadians(wt.rxDeg());
        float ryRad = (float) -Math.toRadians(wt.ryDeg()) * mirrorSign;
        float rzRad = (float) -Math.toRadians(wt.rzDeg()) * mirrorSign;
        if (rxRad != 0.0f || ryRad != 0.0f || rzRad != 0.0f) {
            poseStack.mulPose(new Quaternionf().rotationYXZ(ryRad, rxRad, rzRad));
        }
        if (wp != null && fugu$hasNonZeroRotation(wp)) {
            poseStack.mulPose(
                    new Quaternionf()
                            .rotationYXZ(
                                    (float) -Math.toRadians(wp.ryDeg()) * mirrorSign,
                                    (float) Math.toRadians(wp.rxDeg()),
                                    (float) -Math.toRadians(wp.rzDeg()) * mirrorSign));
        }
        float sx = wt.sx() * (wp != null ? wp.scaleX() : 1.0f);
        float sy = wt.sy() * (wp != null ? wp.scaleY() : 1.0f);
        float sz = wt.sz() * (wp != null ? wp.scaleZ() : 1.0f);
        if (sx != 1.0f || sy != 1.0f || sz != 1.0f) {
            poseStack.scale(sx, sy, sz);
        }
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
        itemRenderState.submit(
                poseStack, collector, light, OverlayTexture.NO_OVERLAY, state.outlineColor);
        poseStack.popPose();
        ci.cancel();
    }

    @Inject(
            method =
                    "submitArmWithItem(Lnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/model/ArmedModel;translateToHand(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
                            shift = At.Shift.AFTER))
    private void fugu$applyHandSpaceWeaponTransform(
            S state,
            ItemStackRenderState itemRenderState,
            ItemStack itemStack,
            HumanoidArm arm,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            CallbackInfo ci) {
        if (!(state instanceof AvatarRenderState ars)
                || !CombatMotionRuntime.isNormalStandingPose(ars)) {
            return;
        }
        WeaponTransform wt = fugu$resolveWeaponTransform(state, arm);
        if (wt != null && wt.rootSpace()) {
            return;
        }
        boolean wtActive = wt != null && CombatRigV2Math.isWeaponTransformActive(wt);
        WeaponPresence wp = fugu$resolvePresence(state, arm);
        boolean wpActive = wp != null && fugu$isPresenceActive(wp);
        if (!wtActive && !wpActive) {
            return;
        }
        HumanoidArm mainArm = ars.mainArm != null ? ars.mainArm : HumanoidArm.RIGHT;
        float mirrorSign = mainArm == HumanoidArm.LEFT ? -1.0f : 1.0f;

        // Pivot weapon rotation and smear scale around vanilla's exact fist grip point in
        // forearm ModelPart space (R_x(-90)*R_y(180) maps (+-ox, oy, oz) to (-+ox, -oz, -oy)).
        boolean baby = this.useBabyOffset(state);
        float ox = baby ? 0.0f : 1.0f;
        float oy = baby ? 1.0f : 2.0f;
        float oz = baby ? -4.5f : -10.0f;
        float gripX = (arm == HumanoidArm.LEFT ? ox : -ox) / 16.0f;
        float gripY = -oz / 16.0f;
        float gripZ = -oy / 16.0f;

        float tx = wtActive ? wt.tx() * mirrorSign : 0.0f;
        float ty = wtActive ? -wt.ty() : 0.0f;
        float tz = wtActive ? -wt.tz() : 0.0f;
        poseStack.translate(gripX + tx, gripY + ty, gripZ + tz);
        if (wtActive) {
            float rxRad = (float) Math.toRadians(wt.rxDeg());
            float ryRad = (float) -Math.toRadians(wt.ryDeg()) * mirrorSign;
            float rzRad = (float) -Math.toRadians(wt.rzDeg()) * mirrorSign;
            if (rxRad != 0.0f || ryRad != 0.0f || rzRad != 0.0f) {
                poseStack.mulPose(new Quaternionf().rotationYXZ(ryRad, rxRad, rzRad));
            }
        }
        if (wpActive && fugu$hasNonZeroRotation(wp)) {
            poseStack.mulPose(
                    new Quaternionf()
                            .rotationYXZ(
                                    (float) -Math.toRadians(wp.ryDeg()) * mirrorSign,
                                    (float) Math.toRadians(wp.rxDeg()),
                                    (float) -Math.toRadians(wp.rzDeg()) * mirrorSign));
        }
        float sx = (wtActive ? wt.sx() : 1.0f) * (wpActive ? wp.scaleX() : 1.0f);
        float sy = (wtActive ? wt.sy() : 1.0f) * (wpActive ? wp.scaleY() : 1.0f);
        float sz = (wtActive ? wt.sz() : 1.0f) * (wpActive ? wp.scaleZ() : 1.0f);
        if (sx != 1.0f || sy != 1.0f || sz != 1.0f) {
            poseStack.scale(sx, sy, sz);
        }
        poseStack.translate(-gripX, -gripY, -gripZ);
    }

    @Unique
    private static WeaponPresence fugu$resolvePresence(
            ArmedEntityRenderState state, HumanoidArm arm) {
        if (!(state instanceof AvatarRenderState ars)
                || !CombatMotionRuntime.isNormalStandingPose(ars)) {
            return null;
        }
        JobVisualRenderState jv = ars.getData(CombatMotionRuntime.JOB_VISUAL_KEY);
        if (jv == null || !jv.combatVisualActive() || jv.jobId().isEmpty()) {
            return null;
        }
        HumanoidArm mainArm = ars.mainArm != null ? ars.mainArm : HumanoidArm.RIGHT;
        if (arm == mainArm) {
            return JobVisualProfile.mainHandPresence(jv.jobId());
        }
        if (!jv.virtualOffhandActive()) {
            return null;
        }
        return JobVisualProfile.offHandPresence(jv.jobId());
    }

    @Unique
    private static boolean fugu$hasNonZeroRotation(WeaponPresence wp) {
        return Math.abs(wp.rxDeg()) > 1.0e-4f
                || Math.abs(wp.ryDeg()) > 1.0e-4f
                || Math.abs(wp.rzDeg()) > 1.0e-4f;
    }

    @Unique
    private static boolean fugu$isPresenceActive(WeaponPresence wp) {
        return fugu$hasNonZeroRotation(wp)
                || Math.abs(wp.scaleX() - 1.0f) > 1.0e-4f
                || Math.abs(wp.scaleY() - 1.0f) > 1.0e-4f
                || Math.abs(wp.scaleZ() - 1.0f) > 1.0e-4f;
    }

    @Unique
    private static WeaponTransform fugu$resolveWeaponTransform(
            ArmedEntityRenderState state, HumanoidArm arm) {
        if (!(state instanceof AvatarRenderState ars)
                || !CombatMotionRuntime.isNormalStandingPose(ars)) {
            return null;
        }
        ActorRenderPose pose = ars.getData(CombatMotionRuntime.RENDER_POSE_KEY);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0.0f) {
            return null;
        }
        HumanoidArm mainArm = ars.mainArm != null ? ars.mainArm : HumanoidArm.RIGHT;
        boolean isMainHand = arm == mainArm;
        JobVisualRenderState jv = ars.getData(CombatMotionRuntime.JOB_VISUAL_KEY);
        if (!isMainHand && (jv == null || !jv.virtualOffhandActive())) {
            return null;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        return CombatMotionRuntime.resolveWeaponTransform(
                pose, isMainHand, jv, FovClientSettings.reduceMotion());
    }
}
