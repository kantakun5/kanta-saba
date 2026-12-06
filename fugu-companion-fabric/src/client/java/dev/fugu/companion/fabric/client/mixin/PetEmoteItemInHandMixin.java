package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.pet.PetEmoteMotionMath;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.FirstPersonHandsPose;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.FovClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dedicated zero-conflict B-201 mixin animating 1st-person bare right hand during SOFT petting and
 * BOTH bare hands side-by-side during energetic WASHIWASHI / CLIMAX!
 */
@Mixin(ItemInHandRenderer.class)
public abstract class PetEmoteItemInHandMixin {
    @Shadow private ItemStack mainHandItem;
    @Shadow private ItemStack offHandItem;

    @Shadow
    protected abstract void renderPlayerArm(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int light,
            float equippedProgress,
            float swingProgress,
            HumanoidArm arm);

    @Inject(
            method =
                    "submitArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V",
                            ordinal = 0,
                            shift = At.Shift.AFTER))
    private void fugu$applyFirstPersonPettingMainHand(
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
                || player.isScoping()
                || player.isAutoSpinAttack()
                || player.isUsingItem()
                || (item != null && (!item.isEmpty() || item.has(DataComponents.MAP_ID)))) {
            return;
        }
        if (CombatMotionRuntime.get().sampleForActor(player.getUUID(), player.getUUID()) != null) {
            return;
        }
        ActiveEmoteSample sample = PetEmoteState.get().forPlayer(player.getUUID().toString());
        if (sample == null || !sample.isActive()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        FirstPersonHandsPose fp =
                PetEmoteMotionMath.evaluateFirstPersonHands(sample, FovClientSettings.reduceMotion());
        if (fp.blend() <= 0.001f) {
            return;
        }
        float b = fp.blend();
        HumanoidArm arm =
                hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
        float side = arm != HumanoidArm.LEFT ? 1.0f : -1.0f;
        float mirror = player.getMainArm() == HumanoidArm.LEFT ? -1.0f : 1.0f;
        if (hand == InteractionHand.MAIN_HAND) {
            fugu$applyHandPivotTransform(
                    poseStack,
                    side,
                    fp.rightTx() * b * mirror,
                    fp.rightTy() * b,
                    fp.rightTz() * b,
                    fp.rightRotX() * b,
                    fp.rightRotY() * b * mirror,
                    fp.rightRotZ() * b * mirror);
        } else if (fp.showLeftHand()) {
            fugu$applyHandPivotTransform(
                    poseStack,
                    side,
                    fp.leftTx() * b * mirror,
                    fp.leftTy() * b,
                    fp.leftTz() * b,
                    fp.leftRotX() * b,
                    fp.leftRotY() * b * mirror,
                    fp.leftRotZ() * b * mirror);
        }
    }

    @Inject(
            method =
                    "submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V",
            at = @At("TAIL"))
    private void fugu$renderBareOffhandForWashiwashi(
            float partialTick,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            LocalPlayer player,
            int light,
            CallbackInfo ci) {
        if (player == null
                || player.isSpectator()
                || player.isInvisible()
                || player.isSleeping()
                || player.isFallFlying()
                || player.isVisuallySwimming()
                || player.isScoping()
                || player.isAutoSpinAttack()
                || player.isUsingItem()
                || (this.mainHandItem != null && !this.mainHandItem.isEmpty())
                || (this.offHandItem != null && !this.offHandItem.isEmpty())) {
            return;
        }
        if (CombatMotionRuntime.get().sampleForActor(player.getUUID(), player.getUUID()) != null) {
            return;
        }
        ActiveEmoteSample sample = PetEmoteState.get().forPlayer(player.getUUID().toString());
        if (sample == null || !sample.isActive()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        FirstPersonHandsPose fp =
                PetEmoteMotionMath.evaluateFirstPersonHands(sample, FovClientSettings.reduceMotion());
        if (fp.blend() <= 0.001f || !fp.showLeftHand()) {
            return;
        }
        float b = fp.blend();
        HumanoidArm offArm = player.getMainArm().getOpposite();
        float side = offArm != HumanoidArm.LEFT ? 1.0f : -1.0f;
        float mirror = player.getMainArm() == HumanoidArm.LEFT ? -1.0f : 1.0f;
        poseStack.pushPose();
        try {
            fugu$applyHandPivotTransform(
                    poseStack,
                    side,
                    fp.leftTx() * b * mirror,
                    fp.leftTy() * b,
                    fp.leftTz() * b,
                    fp.leftRotX() * b,
                    fp.leftRotY() * b * mirror,
                    fp.leftRotZ() * b * mirror);
            this.renderPlayerArm(poseStack, collector, light, 0.0f, 0.0f, offArm);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Rotates around the vanilla bare-arm anchor (±0.50, -0.45, -0.72) rather than the camera origin
     * so pitching the arm never swings vanilla's renderPlayerArm translation out of the view frustum.
     */
    private static void fugu$applyHandPivotTransform(
            PoseStack poseStack,
            float side,
            float tx,
            float ty,
            float tz,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg) {
        float pivotX = side * 0.50f;
        float pivotY = -0.45f;
        float pivotZ = -0.72f;
        poseStack.translate(pivotX + tx, pivotY + ty, pivotZ + tz);
        poseStack.mulPose(
                new Quaternionf()
                        .rotationYXZ(
                                (float) Math.toRadians(rotYDeg),
                                (float) Math.toRadians(rotXDeg),
                                (float) Math.toRadians(rotZDeg)));
        poseStack.translate(-pivotX, -pivotY, -pivotZ);
    }
}
