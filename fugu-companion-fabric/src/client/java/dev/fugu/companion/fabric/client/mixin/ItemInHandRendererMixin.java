package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.FirstPersonDelta;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatRigV2Math;
import dev.fugu.companion.fabric.client.FovClientSettings;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererMixin {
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
        if (player == null
                || player.isSpectator()
                || player.isSleeping()
                || player.isFallFlying()
                || player.isVisuallySwimming()
                || player.isAutoSpinAttack()
                || (item != null && item.has(DataComponents.MAP_ID))) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        UUID localId =
                (client != null && client.player != null)
                        ? client.player.getUUID()
                        : player.getUUID();
        ActorRenderPose pose = CombatMotionRuntime.get().sampleForActor(player.getUUID(), localId);
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0f) {
            return;
        }
        Path gameDir =
                (client != null && client.gameDirectory != null)
                        ? client.gameDirectory.toPath()
                        : null;
        FovClientSettings.ensureLoaded(gameDir);
        boolean reduceMotion = FovClientSettings.reduceMotion();
        boolean mainHand = hand == InteractionHand.MAIN_HAND;
        boolean leftHanded = player.getMainArm() == HumanoidArm.LEFT;
        FirstPersonDelta fp =
                RigPoseMapper.toFirstPersonDelta(
                        pose.frame(), pose.blendWeight(), mainHand, reduceMotion, leftHanded);
        if (fp.tx() != 0f || fp.ty() != 0f || fp.tz() != 0f) {
            poseStack.translate(fp.tx(), fp.ty(), fp.tz());
        }
        if (fp.rxDeg() != 0f || fp.ryDeg() != 0f || fp.rzDeg() != 0f) {
            poseStack.mulPose(
                    new Quaternionf()
                            .rotationYXZ(
                                    (float) Math.toRadians(fp.ryDeg()),
                                    (float) Math.toRadians(fp.rxDeg()),
                                    (float) Math.toRadians(fp.rzDeg())));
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
            CombatMotionRuntime.get().recordFirstPersonApply(fp.rxDeg());
        }
    }
}
