package dev.fugu.companion.fabric.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetCarryMotionMath;
import dev.fugu.companion.client.pet.PetCarryMotionMath.FirstPersonCradlePose;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.PetBackAccessoryVanillaModels;
import java.util.Optional;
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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dedicated zero-conflict B-207 mixin rendering 1st-person bare-hands front-cradle arms and the
 * cradled pet peeking cleanly at bottom-center below the crosshair.
 */
@Mixin(ItemInHandRenderer.class)
public abstract class PetCarryItemInHandMixin {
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
    private void fugu$applyFirstPersonCarryMainArm(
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
        if (hand != InteractionHand.MAIN_HAND
                || attackAnim > 0.001f
                || (player != null && player.getAttackAnim(partialTick) > 0.001f)
                || (item != null && (!item.isEmpty() || item.has(DataComponents.MAP_ID)))
                || (this.offHandItem != null && !this.offHandItem.isEmpty())) {
            return;
        }
        BackEntry entry = fugu$resolveFirstPersonCarry(player);
        if (entry == null) {
            return;
        }
        boolean reduceMotion = fugu$reduceMotion();
        float ageTicks = player.tickCount + partialTick;
        float walkSpeed = player.walkAnimation.speed(partialTick);
        FirstPersonCradlePose fp =
                PetCarryMotionMath.evaluateFirstPerson(
                        entry.species(), ageTicks, walkSpeed, player.isCrouching(), reduceMotion);
        HumanoidArm mainArm = player.getMainArm();
        float side = mainArm != HumanoidArm.LEFT ? 1.0f : -1.0f;
        float mirror = mainArm == HumanoidArm.LEFT ? -1.0f : 1.0f;
        fugu$applyPivot(
                poseStack,
                side,
                fp.rightTx() * mirror,
                fp.rightTy(),
                fp.rightTz(),
                fp.rightRotXDeg(),
                fp.rightRotYDeg() * mirror,
                fp.rightRotZDeg() * mirror);
    }

    @Inject(
            method =
                    "submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V",
            at = @At("TAIL"))
    private void fugu$renderFirstPersonCarryOffArmAndPet(
            float partialTick,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            LocalPlayer player,
            int light,
            CallbackInfo ci) {
        if (player == null
                || player.isInvisible()
                || player.getAttackAnim(partialTick) > 0.001f
                || (this.mainHandItem != null && !this.mainHandItem.isEmpty())
                || (this.offHandItem != null && !this.offHandItem.isEmpty())) {
            return;
        }
        BackEntry entry = fugu$resolveFirstPersonCarry(player);
        if (entry == null) {
            return;
        }
        boolean reduceMotion = fugu$reduceMotion();
        float ageTicks = player.tickCount + partialTick;
        float walkSpeed = player.walkAnimation.speed(partialTick);
        FirstPersonCradlePose fp =
                PetCarryMotionMath.evaluateFirstPerson(
                        entry.species(), ageTicks, walkSpeed, player.isCrouching(), reduceMotion);
        HumanoidArm offArm = player.getMainArm().getOpposite();
        float side = offArm != HumanoidArm.LEFT ? 1.0f : -1.0f;
        float mirror = player.getMainArm() == HumanoidArm.LEFT ? -1.0f : 1.0f;
        poseStack.pushPose();
        try {
            fugu$applyPivot(
                    poseStack,
                    side,
                    fp.leftTx() * mirror,
                    fp.leftTy(),
                    fp.leftTz(),
                    fp.leftRotXDeg(),
                    fp.leftRotYDeg() * mirror,
                    fp.leftRotZDeg() * mirror);
            this.renderPlayerArm(poseStack, collector, light, 0.0f, 0.0f, offArm);
        } finally {
            poseStack.popPose();
        }

        PetBackAccessoryVanillaModels models = PetBackAccessoryVanillaModels.shared();
        if (models != null) {
            PetMotionSample anim =
                    PetBackAccessoryAnimMath.sample(
                            entry.carrierStyle(), ageTicks, walkSpeed, player.isCrouching(), reduceMotion);
            FirstPersonCradlePose petPose =
                    mirror < 0.0f
                            ? new FirstPersonCradlePose(
                                    fp.rightTx(), fp.rightTy(), fp.rightTz(), fp.rightRotXDeg(), fp.rightRotYDeg(), fp.rightRotZDeg(),
                                    fp.leftTx(), fp.leftTy(), fp.leftTz(), fp.leftRotXDeg(), fp.leftRotYDeg(), fp.leftRotZDeg(),
                                    fp.petTx() * mirror, fp.petTy(), fp.petTz(), fp.petYawDeg(), fp.petPitchDeg(), fp.petRollDeg() * mirror)
                            : fp;
            models.submitFirstPersonCradlePet(
                    poseStack, collector, light, entry, petPose, anim, ageTicks, reduceMotion);
        }
    }

    @Unique
    private static BackEntry fugu$resolveFirstPersonCarry(AbstractClientPlayer player) {
        if (player == null
                || player.isSpectator()
                || player.isSleeping()
                || player.isFallFlying()
                || player.isVisuallySwimming()
                || player.isScoping()
                || player.isAutoSpinAttack()
                || player.isUsingItem()
                || (player instanceof LocalPlayer lp && lp.isHandsBusy())) {
            return null;
        }
        if (CombatMotionRuntime.get().sampleForActor(player.getUUID(), player.getUUID()) != null) {
            return null;
        }
        ActiveEmoteSample emote = PetEmoteState.get().forPlayer(player.getUUID().toString());
        if (emote != null && emote.isActive()) {
            return null;
        }
        Optional<BackEntry> opt = PetBackAccessoryState.get().entryForPlayer(player.getUUID());
        if (opt.isEmpty() || !PetBackAccessorySnapshot.isFrontCradle(opt.get().carrierStyle())) {
            return null;
        }
        return opt.get();
    }

    @Unique
    private static boolean fugu$reduceMotion() {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        return FovClientSettings.reduceMotion();
    }

    @Unique
    private static void fugu$applyPivot(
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
