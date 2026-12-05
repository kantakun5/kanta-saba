package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses accidental vanilla Q/E/F/L/P triggers during COMBAT mode and routes combat
 * right-click heavy attacks ({@code HEAVY}) cleanly when holding a sword or crossbow.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftCombatInputMixin {
    @Shadow @Final public Gui gui;
    @Shadow @Final public Options options;
    @Shadow public LocalPlayer player;
    @Shadow public HitResult hitResult;
    @Unique private boolean fugu$heavySentThisTick;

    @Inject(method = "handleKeybinds()V", at = @At("HEAD"))
    private void fugu$guardCombatKeybinds(CallbackInfo ci) {
        this.fugu$heavySentThisTick = false;
        if (!CombatHudState.get().isCombatMode() || this.player == null || this.gui.screen() != null) {
            return;
        }
        fugu$consumeIfCombatBound(this.options.keyDrop);
        fugu$consumeIfCombatBound(this.options.keyInventory);
        fugu$consumeIfCombatBound(this.options.keySwapOffhand);
        fugu$consumeIfCombatBound(this.options.keyAdvancements);
        fugu$consumeIfCombatBound(this.options.keySocialInteractions);
        if (fugu$shouldTriggerHeavy()) {
            while (this.options.keyUse.consumeClick()) {
                if (!this.fugu$heavySentThisTick) {
                    CombatNetworking.sendAction("HEAVY");
                    this.fugu$heavySentThisTick = true;
                }
            }
        }
    }

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void fugu$guardStartUseItem(CallbackInfo ci) {
        if (!CombatHudState.get().isCombatMode() || this.player == null || this.gui.screen() != null) {
            return;
        }
        if (fugu$shouldTriggerHeavy()) {
            ci.cancel();
        }
    }

    @Unique
    private boolean fugu$shouldTriggerHeavy() {
        if (this.player.isSpectator() || this.player.isUsingItem()) {
            return false;
        }
        ItemStack mainHand = this.player.getMainHandItem();
        boolean combatWeapon =
                mainHand.is(ItemTags.SWORDS) || mainHand.getItem() instanceof CrossbowItem;
        if (!combatWeapon) {
            return false;
        }
        if (this.hitResult instanceof EntityHitResult entityHit
                && fugu$isTrainingDummy(entityHit.getEntity())) {
            return !this.player.isShiftKeyDown();
        }
        if (this.player.isShiftKeyDown()) {
            return true;
        }
        if (this.hitResult != null && this.hitResult.getType() == HitResult.Type.BLOCK) {
            return false;
        }
        if (this.hitResult instanceof EntityHitResult entityHit
                && fugu$isInteractiveNpc(entityHit.getEntity())) {
            return false;
        }
        return true;
    }

    @Unique
    private static boolean fugu$isTrainingDummy(Entity target) {
        return target instanceof ArmorStand stand
                && stand.hasCustomName()
                && stand.getCustomName() != null
                && stand.getCustomName().getString().startsWith("[かかし");
    }

    @Unique
    private static void fugu$consumeIfCombatBound(KeyMapping vanillaKey) {
        if (CombatKeyBindings.matchesAnyCombatKey(vanillaKey)) {
            while (vanillaKey.consumeClick()) {}
        }
    }

    @Unique
    private static boolean fugu$isInteractiveNpc(Entity target) {
        return target instanceof AbstractVillager
                || target instanceof Interaction
                || target instanceof ArmorStand
                || target instanceof Player;
    }
}
