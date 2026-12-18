package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.PetPettingInputController;
import dev.fugu.companion.fabric.client.quickaction.QuickActionGuard;
import dev.fugu.companion.fabric.client.quickaction.QuickActionNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * B-239 face-to-face quick action entry point: sneaking bare-hand right-click on
 * another player. All local guards are evaluated by the pure
 * {@link QuickActionGuard}; only when every condition holds is an
 * {@code OPEN_REQUEST} sent and the vanilla use cancelled. In combat mode this
 * mixin never fires (guard rejects), so {@code MinecraftCombatInputMixin}'s
 * heavy-attack handling keeps priority; the petting mixin likewise rejects
 * shift-held input, keeping the two entries mutually exclusive.
 */
@Mixin(Minecraft.class)
public abstract class QuickActionInputMixin {

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void fugu$quickActionOnUse(CallbackInfo ci) {
        Minecraft client = (Minecraft) (Object) this;
        QuickActionGuard.Inputs inputs = buildInputs(client);
        if (!QuickActionGuard.decide(inputs).allowed()) {
            return;
        }
        if (!(client.hitResult instanceof EntityHitResult entityHit)) {
            return;
        }
        Entity target = entityHit.getEntity();
        if (QuickActionNetworking.sendOpenRequest(target.getId(), target.getUUID())) {
            ci.cancel();
        }
    }

    private static QuickActionGuard.Inputs buildInputs(Minecraft client) {
        long nowMs = System.currentTimeMillis();
        long lastRequestMs = QuickActionNetworking.lastOpenRequestMs();
        if (client == null || client.player == null) {
            return new QuickActionGuard.Inputs(
                    false, false, "", true, false, false, false, false, false, false, false,
                    Double.NaN, nowMs, lastRequestMs);
        }
        var player = client.player;
        String dimensionPath =
                client.level != null ? client.level.dimension().identifier().getPath() : "";
        boolean screenOpen = client.gui != null && client.gui.screen() != null;
        boolean hitOtherPlayer = false;
        double distanceSqr = Double.NaN;
        if (client.hitResult instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof Player target
                && !target.getUUID().equals(player.getUUID())) {
            hitOtherPlayer = true;
            distanceSqr = player.distanceToSqr(target);
        }
        return new QuickActionGuard.Inputs(
                CombatHudState.get().hasState(),
                CombatHudState.get().isCombatMode(),
                dimensionPath,
                screenOpen,
                player.isSpectator(),
                player.isPassenger(),
                player.isUsingItem(),
                player.isShiftKeyDown(),
                player.getMainHandItem().isEmpty(),
                PetPettingInputController.get().isHoldingPet(),
                hitOtherPlayer,
                distanceSqr,
                nowMs,
                lastRequestMs);
    }
}
