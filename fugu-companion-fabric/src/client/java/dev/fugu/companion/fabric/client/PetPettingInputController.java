package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteState;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * B-201 Spec 1-B bare-hand right-click petting hold controller:
 * <ul>
 *   <li>Short click (&lt; 0.25s): forwards vanilla interact (preserves vanilla sit toggle)</li>
 *   <li>Shift + right click: untouched (opens pet gear/management UI)</li>
 *   <li>Hold &gt;= 0.25s: starts SOFT petting (suppresses sit)</li>
 *   <li>Hold &gt;= 1.15s: escalates to two-handed WASHIWASHI</li>
 *   <li>Hold &gt;= 2.20s: triggers CLIMAX finish + reward</li>
 * </ul>
 */
public final class PetPettingInputController {
    public static final double SOFT_THRESHOLD_SEC = 0.25d;
    public static final double WASHI_THRESHOLD_SEC = 1.15d;
    public static final double CLIMAX_THRESHOLD_SEC = 2.20d;
    private static final double MAX_PET_DISTANCE_SQ = 5.5d * 5.5d;
    private static final double MIN_AIM_COS = Math.cos(Math.toRadians(42.0d));
    private static final int AIM_OFF_GRACE_TICKS = 5;
    private static final long HEARTBEAT_INTERVAL_MS = 450L;

    private static final PetPettingInputController INSTANCE = new PetPettingInputController();

    private UUID targetPetUuid;
    private int targetEntityId = -1;
    private String targetSpecies = "";
    private boolean targetConfirmedOwned;
    private long pressStartedNanos;
    private boolean pettingActive;
    private boolean escalatedWashi;
    private boolean climaxTriggered;
    private boolean forwardingShortClick;
    private long lastHeartbeatMs;
    private int particleTick;
    private int aimOffTicks;
    private double lastGaugeProgress;
    private String lastGaugePhase = "";
    private long gaugeVisibleUntilMs;

    private PetPettingInputController() {}

    public static PetPettingInputController get() {
        return INSTANCE;
    }

    public boolean isForwardingShortClick() {
        return forwardingShortClick;
    }

    public boolean isHoldingPet() {
        return targetPetUuid != null;
    }

    public double gaugeProgress() {
        return System.currentTimeMillis() <= gaugeVisibleUntilMs ? lastGaugeProgress : 0.0d;
    }

    public String gaugePhase() {
        return System.currentTimeMillis() <= gaugeVisibleUntilMs ? lastGaugePhase : "";
    }

    public boolean isGaugeVisible() {
        return System.currentTimeMillis() <= gaugeVisibleUntilMs && !lastGaugePhase.isEmpty();
    }

    /**
     * Called from {@code PetPettingInputMixin} at {@code Minecraft.startUseItem} HEAD.
     * Returns {@code true} if the right-click should be captured for short-vs-hold disambiguation.
     */
    public boolean onStartUseItem(Minecraft client) {
        if (forwardingShortClick || client == null || client.player == null || client.gui.screen() != null) {
            return false;
        }
        if (CombatHudState.get().isCombatMode() || !PetNetworking.canSendEmote()) {
            return false;
        }
        LocalPlayer player = client.player;
        if (player.isSpectator() || player.isPassenger() || player.isShiftKeyDown() || !player.getMainHandItem().isEmpty()) {
            return false;
        }
        if (targetPetUuid != null) {
            // Already holding right-click on pet/animal: suppress repeated vanilla startUseItem ticks
            return true;
        }
        Entity target = resolveCrosshairPet(client, player);
        if (target == null || target.getVehicle() == player) {
            return false;
        }
        String species = speciesIdOf(target);
        boolean isContractPet = isContractedPetSpecies(species);
        boolean ownableMatch =
                isContractPet
                        && target instanceof OwnableEntity ownable
                        && ownable.getOwnerReference() != null
                        && player.getUUID().equals(ownable.getOwnerReference().getUUID());
        if (!ownableMatch && !player.getOffhandItem().isEmpty()) {
            // Do not intercept bare-mainhand + offhand-item usage on non-contracted animals or mounts
            return false;
        }
        this.targetPetUuid = target.getUUID();
        this.targetEntityId = target.getId();
        this.targetSpecies = species;
        this.targetConfirmedOwned = ownableMatch || !isContractPet;
        this.pressStartedNanos = System.nanoTime();
        this.pettingActive = false;
        this.escalatedWashi = false;
        this.climaxTriggered = false;
        this.lastHeartbeatMs = 0L;
        this.particleTick = 0;
        this.aimOffTicks = 0;
        return true;
    }

    public void tick(Minecraft client) {
        if (client == null || client.player == null || client.level == null) {
            reset();
            return;
        }
        if (targetPetUuid == null) {
            return;
        }
        LocalPlayer player = client.player;
        boolean useDown = client.options.keyUse.isDown();
        boolean invalidContext =
                client.gui.screen() != null
                        || player.isSpectator()
                        || player.isPassenger()
                        || player.isShiftKeyDown()
                        || !player.getMainHandItem().isEmpty()
                        || CombatHudState.get().isCombatMode();

        Entity entity = client.level.getEntity(targetEntityId);
        boolean entityValid =
                entity instanceof LivingEntity living
                        && living.isAlive()
                        && !living.isInvisible()
                        && living.getUUID().equals(targetPetUuid)
                        && living.distanceToSqr(player) <= maxPetDistanceSq(living);
        boolean aimedAtTarget = entityValid && isAimingAtTarget(client, player, entity);
        if (aimedAtTarget) {
            aimOffTicks = 0;
        } else {
            aimOffTicks++;
        }
        boolean aimLost = aimOffTicks > AIM_OFF_GRACE_TICKS;

        double heldSec = Math.max(0.0d, (System.nanoTime() - pressStartedNanos) / 1_000_000_000.0d);
        long nowMs = System.currentTimeMillis();

        if (!useDown || invalidContext || !entityValid || aimLost) {
            if (!pettingActive
                    && !climaxTriggered
                    && !invalidContext
                    && entityValid
                    && aimedAtTarget
                    && heldSec < SOFT_THRESHOLD_SEC) {
                // Spec 1-B short press (< 0.25s): forward vanilla sit toggle cleanly!
                forwardVanillaInteract(client, player, entity);
            } else if (pettingActive && !climaxTriggered) {
                PetNetworking.sendEmoteAction(PetEmoteCodec.ACTION_STOP, targetPetUuid.toString(), lastGaugeProgress);
                PetEmoteState.get().clearLocalOptimistic();
                gaugeVisibleUntilMs = 0L;
            }
            clearHoldState();
            return;
        }

        if (climaxTriggered) {
            return;
        }

        if (heldSec < SOFT_THRESHOLD_SEC) {
            return;
        }

        double progress = Math.max(0.0d, Math.min(1.0d, (heldSec - SOFT_THRESHOLD_SEC) / (CLIMAX_THRESHOLD_SEC - SOFT_THRESHOLD_SEC)));
        String playerUuid = player.getUUID().toString();
        String petUuidStr = targetPetUuid.toString();
        if (!targetConfirmedOwned && PetEmoteState.get().hasRemoteFor(playerUuid, petUuidStr)) {
            targetConfirmedOwned = true;
        }

        if (heldSec >= CLIMAX_THRESHOLD_SEC) {
            climaxTriggered = true;
            pettingActive = true;
            PetNetworking.sendEmoteAction(PetEmoteCodec.ACTION_FINISH_CLIMAX, petUuidStr, 1.0d);
            if (targetConfirmedOwned) {
                lastGaugeProgress = 1.0d;
                lastGaugePhase = PetEmoteCodec.PHASE_CLIMAX;
                gaugeVisibleUntilMs = nowMs + 1_300L;
                PetEmoteState.get().setLocalOptimistic(
                        playerUuid, petUuidStr, targetSpecies, PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.0d, 1_600, true);
                spawnLocalParticles(client, entity, true);
            }
            return;
        }

        boolean inWashi = heldSec >= WASHI_THRESHOLD_SEC;
        String phase = inWashi ? PetEmoteCodec.PHASE_WASHIWASHI : PetEmoteCodec.PHASE_SOFT;
        if (targetConfirmedOwned) {
            lastGaugeProgress = progress;
            lastGaugePhase = phase;
            gaugeVisibleUntilMs = nowMs + 350L;
            PetEmoteState.get().setLocalOptimistic(
                    playerUuid, petUuidStr, targetSpecies, phase, progress, heldSec - SOFT_THRESHOLD_SEC, 1_200, false);
        }

        boolean phaseChanged = !pettingActive || (inWashi && !escalatedWashi);
        if (phaseChanged || (nowMs - lastHeartbeatMs) >= HEARTBEAT_INTERVAL_MS) {
            pettingActive = true;
            if (inWashi) {
                escalatedWashi = true;
            }
            lastHeartbeatMs = nowMs;
            String action = inWashi ? PetEmoteCodec.ACTION_ESCALATE_WASHI : PetEmoteCodec.ACTION_START_SOFT;
            PetNetworking.sendEmoteAction(action, petUuidStr, progress);
        }

        if (targetConfirmedOwned) {
            particleTick++;
            if ((inWashi && particleTick % 3 == 0) || (!inWashi && particleTick % 6 == 0)) {
                spawnLocalParticles(client, entity, false);
            }
        }
    }

    public void reset() {
        clearHoldState();
        lastGaugeProgress = 0.0d;
        lastGaugePhase = "";
        gaugeVisibleUntilMs = 0L;
        PetEmoteState.get().clearAll();
    }

    private void clearHoldState() {
        targetPetUuid = null;
        targetEntityId = -1;
        targetSpecies = "";
        targetConfirmedOwned = false;
        pressStartedNanos = 0L;
        pettingActive = false;
        escalatedWashi = false;
        climaxTriggered = false;
        lastHeartbeatMs = 0L;
        particleTick = 0;
        aimOffTicks = 0;
    }

    private static boolean isAimingAtTarget(Minecraft client, LocalPlayer player, Entity target) {
        HitResult hr = client.hitResult;
        if (hr instanceof EntityHitResult ehr && ehr.getEntity().getId() == target.getId()) {
            return true;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 center = target.position().add(0.0d, target.getBbHeight() * 0.5d, 0.0d);
        Vec3 toPet = center.subtract(eye);
        double lenSq = toPet.lengthSqr();
        if (lenSq < 1.0e-5d) {
            return true;
        }
        Vec3 look = player.getLookAngle().normalize();
        double dot = look.dot(toPet.scale(1.0d / Math.sqrt(lenSq)));
        return dot >= MIN_AIM_COS;
    }

    private void forwardVanillaInteract(Minecraft client, LocalPlayer player, Entity target) {
        if (client.gameMode == null || target == null || !player.isWithinEntityInteractionRange(target, 0.0d)) {
            return;
        }
        forwardingShortClick = true;
        try {
            HitResult hr = client.hitResult;
            EntityHitResult ehr =
                    (hr instanceof EntityHitResult hit && hit.getEntity().getId() == target.getId())
                            ? hit
                            : new EntityHitResult(target, target.position());
            InteractionResult mainRes = client.gameMode.interact(player, target, ehr, InteractionHand.MAIN_HAND);
            if (mainRes.consumesAction()) {
                if (mainRes instanceof InteractionResult.Success s
                        && s.swingSource() == InteractionResult.SwingSource.CLIENT) {
                    player.swing(InteractionHand.MAIN_HAND);
                }
                return;
            }
            if (!player.getOffhandItem().isEmpty()) {
                InteractionResult offRes = client.gameMode.interact(player, target, ehr, InteractionHand.OFF_HAND);
                if (offRes.consumesAction()) {
                    if (offRes instanceof InteractionResult.Success s
                            && s.swingSource() == InteractionResult.SwingSource.CLIENT) {
                        player.swing(InteractionHand.OFF_HAND);
                    }
                    return;
                }
                InteractionResult offUse = client.gameMode.useItem(player, InteractionHand.OFF_HAND);
                if (offUse.consumesAction()
                        && offUse instanceof InteractionResult.Success s
                        && s.swingSource() == InteractionResult.SwingSource.CLIENT) {
                    player.swing(InteractionHand.OFF_HAND);
                }
            }
        } finally {
            forwardingShortClick = false;
        }
    }

    private static void spawnLocalParticles(Minecraft client, Entity pet, boolean burst) {
        if (client.level == null || pet == null) {
            return;
        }
        int count = burst ? 6 : 1;
        double baseY = pet.getY() + Math.max(0.55d, Math.min(2.40d, pet.getBbHeight() * 0.85d));
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (int i = 0; i < count; i++) {
            double ox = (rng.nextDouble() - 0.5d) * 0.65d;
            double oy = rng.nextDouble() * 0.35d;
            double oz = (rng.nextDouble() - 0.5d) * 0.65d;
            client.level.addParticle(ParticleTypes.HEART, pet.getX() + ox, baseY + oy, pet.getZ() + oz, 0.0d, 0.04d, 0.0d);
        }
    }

    private static double maxPetDistanceSq(Entity target) {
        if (target != null && (target.getBbWidth() >= 2.0f || target.getBbHeight() >= 2.4f)) {
            return 7.2d * 7.2d;
        }
        return MAX_PET_DISTANCE_SQ;
    }

    private static boolean isContractedPetSpecies(String species) {
        return switch (species) {
            case "WOLF", "CAT", "FOX", "PARROT", "ALLAY", "AXOLOTL", "TROPICAL_FISH" -> true;
            default -> false;
        };
    }

    private static Entity resolveCrosshairPet(Minecraft client, LocalPlayer player) {
        HitResult hr = client.hitResult;
        if (!(hr instanceof EntityHitResult ehr)) {
            return null;
        }
        Entity target = ehr.getEntity();
        if (!(target instanceof LivingEntity living) || !living.isAlive() || living.isInvisible()) {
            return null;
        }
        if (living.distanceToSqr(player) > maxPetDistanceSq(living)) {
            return null;
        }
        String species = speciesIdOf(living);
        if (species.isEmpty()) {
            return null;
        }
        // Never hijack another player's owned contracted pet (Wolf/Cat/Parrot)
        if (isContractedPetSpecies(species) && living instanceof OwnableEntity ownable) {
            var ownerRef = ownable.getOwnerReference();
            if (ownerRef != null && !player.getUUID().equals(ownerRef.getUUID())) {
                return null;
            }
        }
        return living;
    }

    public static String speciesIdOf(Entity entity) {
        if (entity == null) {
            return "";
        }
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        if (key == null) {
            return "";
        }
        String upper = key.getPath().toUpperCase(Locale.ROOT);
        return dev.fugu.companion.client.pet.PetEmoteMotionMath.isKnownPettableSpecies(upper) ? upper : "";
    }
}
