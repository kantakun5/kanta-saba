package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.ShoulderCameraMath;
import dev.fugu.companion.client.combat.ShoulderCameraMath.ConvergenceAngles;
import dev.fugu.companion.client.combat.ShoulderCameraMath.LocalOffset;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.fabric.client.CombatCameraController;
import dev.fugu.companion.fabric.client.CombatCameraV2Math;
import dev.fugu.companion.fabric.client.CombatCameraV2Math.CutinCameraFrame;
import dev.fugu.companion.fabric.client.CombatCameraV2Math.LookAngles;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.CutinCameraSample;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraShoulderMixin {
    @Unique private static final long FUGU_EPOCH_NANOS = System.nanoTime();
    @Unique private static final float FIRST_PERSON_ROLL_SCALE = 0.4f;
    @Unique private static final float MAX_FIRST_PERSON_ROLL_DEG = 15.0f;

    @Shadow private Level level;
    @Shadow private Entity entity;
    @Shadow private Vec3 position;
    @Shadow private boolean detached;
    @Shadow private float xRot;
    @Shadow private float yRot;
    @Shadow @Final private Quaternionf rotation;
    @Shadow @Final private Vector3f forwards;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;
    @Shadow private int matrixPropertiesDirty;
    @Shadow private float eyeHeight;
    @Shadow private float eyeHeightOld;
    @Shadow @Final private Minecraft minecraft;

    @Shadow
    protected abstract void setPosition(Vec3 pos);

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Inject(method = "alignWithEntity(F)V", at = @At("TAIL"))
    private void fugu$applyOverShoulderCamera(float partialTick, CallbackInfo ci) {
        if (this.entity == null
                || this.level == null
                || this.minecraft == null
                || this.minecraft.options == null) {
            return;
        }
        CameraType cameraType = this.minecraft.options.getCameraType();
        Path gameDir =
                this.minecraft.gameDirectory == null
                        ? null
                        : this.minecraft.gameDirectory.toPath();

        // Subtle Dutch roll in 1st-person when an active combat camera track requests rollDelta.
        if (!this.detached && cameraType == CameraType.FIRST_PERSON) {
            if (!CombatMotionRuntime.get().isLocalMotionCameraActive(this.minecraft)) {
                return;
            }
            CombatClientSettings fpSettings = CombatClientSettings.get();
            fpSettings.ensureLoaded(gameDir);
            FovClientSettings.ensureLoaded(gameDir);
            if (FovClientSettings.reduceMotion() || fpSettings.vfxDensity() != VfxDensity.FULL) {
                return;
            }
            CameraSample fpCam = CombatMotionRuntime.get().sampleLocalCamera(this.minecraft);
            float fpRoll =
                    Mth.clamp(
                            fpCam.rollDelta() * FIRST_PERSON_ROLL_SCALE,
                            -MAX_FIRST_PERSON_ROLL_DEG,
                            MAX_FIRST_PERSON_ROLL_DEG);
            if (Math.abs(fpRoll) > 1.0e-4f) {
                CombatCameraV2Math.applyDutchRoll(
                        this.rotation, fpRoll, this.forwards, this.up, this.left);
                this.matrixPropertiesDirty |= 3;
            }
            return;
        }

        if (!this.detached || cameraType != CameraType.THIRD_PERSON_BACK) {
            return;
        }
        boolean active =
                CombatHudState.get().isCombatMode()
                        || CombatMotionRuntime.get().isLocalMotionCameraActive(this.minecraft);
        if (!active) {
            return;
        }

        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir);
        FovClientSettings.ensureLoaded(gameDir);
        boolean reduceMotion = FovClientSettings.reduceMotion();

        // 1. Player eye anchor interpolated with partialTick
        Vec3 anchor =
                new Vec3(
                        Mth.lerp((double) partialTick, this.entity.xo, this.entity.getX()),
                        Mth.lerp((double) partialTick, this.entity.yo, this.entity.getY())
                                + (double) Mth.lerp(partialTick, this.eyeHeightOld, this.eyeHeight),
                        Mth.lerp((double) partialTick, this.entity.zo, this.entity.getZ()));

        // 2. Smooth shoulder side sign (+1 RIGHT, -1 LEFT)
        double dt = CombatCameraController.stepFrameDtSeconds();
        double sideSign =
                CombatCameraController.smoothShoulderSideSign(
                        settings.shoulderSide() == ShoulderSide.RIGHT, dt);

        // 3. Active motion camera track + shake + optional cinematic cut-in camera mode
        CombatMotionRuntime runtime = CombatMotionRuntime.get();
        CameraSample camTrack = runtime.sampleLocalCamera(this.minecraft);
        boolean suppressDramaticCamera =
                CombatMotionRuntime.shouldSuppressDramaticCamera(
                        reduceMotion, settings.vfxDensity());
        CutinCameraSample cutinState =
                suppressDramaticCamera ? null : runtime.sampleLocalCutinState(this.minecraft);
        double elapsedSec = (System.nanoTime() - FUGU_EPOCH_NANOS) / 1_000_000_000.0;
        LocalOffset shake =
                suppressDramaticCamera
                        ? LocalOffset.ZERO
                        : ShoulderCameraMath.shakeOffset(camTrack.shake(), elapsedSec);

        // 4. Desired camera-local offset (+right, +up, +back)
        LocalOffset baseLocal =
                ShoulderCameraMath.computeLocalOffset(
                        sideSign,
                        settings.shoulderOffset(),
                        settings.shoulderHeight(),
                        settings.shoulderDistance(),
                        camTrack.offset().x(),
                        camTrack.offset().y(),
                        camTrack.offset().z());
        HitFeedbackRuntime.CameraImpactPulse impactPulse =
                HitFeedbackRuntime.get()
                        .sampleCameraImpact(
                                System.currentTimeMillis(), reduceMotion, settings.vfxDensity());
        double desiredRight = baseLocal.right() + shake.right();
        double desiredUp = baseLocal.up() + shake.up();
        double desiredBack =
                Math.max(0.0, baseLocal.back() + shake.back() + impactPulse.cameraKickMeters());

        // 5. Convert local (right, up, back) to world offset using Camera basis (left = player LEFT)
        float baseYRot = this.yRot;
        float baseXRot = this.xRot;
        Vec3 fwdVec = new Vec3(this.forwards.x(), this.forwards.y(), this.forwards.z());
        Vec3 upVec = new Vec3(this.up.x(), this.up.y(), this.up.z());
        Vec3 rightVec = new Vec3(-this.left.x(), -this.left.y(), -this.left.z());
        Vec3 desiredOffset =
                rightVec.scale(desiredRight)
                        .add(upVec.scale(desiredUp))
                        .add(fwdVec.scale(-desiredBack));

        // 5b. Blend dramatic CutinEvent.cameraMode framing when active (!reduceMotion)
        CutinCameraFrame cutinFrame = null;
        float cutinEnv = 0.0f;
        Vec3 actorHorizFwd = Vec3.ZERO;
        Vec3 actorHorizRight = Vec3.ZERO;
        if (cutinState != null && cutinState.event() != null) {
            cutinFrame =
                    CombatCameraV2Math.resolveCutinMode(
                            cutinState.event().cameraMode(), cutinState.progress());
            if (cutinFrame != null) {
                cutinEnv =
                        CombatCameraV2Math.cutinEnvelope(
                                cutinState.progress(), cutinState.blendWeight());
                if (cutinEnv > 1.0e-4f) {
                    float actorYaw =
                            (this.entity instanceof LivingEntity le)
                                    ? Mth.rotLerp(partialTick, le.yBodyRotO, le.yBodyRot)
                                    : baseYRot;
                    double actorYawRad = Math.toRadians(actorYaw);
                    actorHorizFwd = new Vec3(-Math.sin(actorYawRad), 0.0, Math.cos(actorYawRad));
                    actorHorizRight =
                            new Vec3(-Math.cos(actorYawRad), 0.0, -Math.sin(actorYawRad));
                    Vec3 cutinOffset =
                            actorHorizRight
                                    .scale(cutinFrame.right() + camTrack.offset().x() + shake.right())
                                    .add(
                                            0.0,
                                            cutinFrame.upFromEye()
                                                    + camTrack.offset().y()
                                                    + shake.up(),
                                            0.0)
                                    .add(
                                            actorHorizFwd.scale(
                                                    cutinFrame.forward()
                                                            - camTrack.offset().z()
                                                            - shake.back()));
                    desiredOffset = desiredOffset.lerp(cutinOffset, cutinEnv);
                }
            }
        }
        Vec3 desiredPos = anchor.add(desiredOffset);

        // 6. Wall-clip prevention via 8-corner 0.1f-padded block raycast (protects cut-in modes too!)
        double minFraction = 1.0;
        for (int i = 0; i < 8; i++) {
            double ox = ((i & 1) * 2 - 1) * 0.1;
            double oy = (((i >> 1) & 1) * 2 - 1) * 0.1;
            double oz = (((i >> 2) & 1) * 2 - 1) * 0.1;
            Vec3 cornerStart = anchor.add(ox, oy, oz);
            Vec3 cornerEnd = desiredPos.add(ox, oy, oz);
            double span = cornerStart.distanceTo(cornerEnd);
            if (span <= 1.0e-6) {
                continue;
            }
            BlockHitResult hit =
                    this.level.clip(
                            new ClipContext(
                                    cornerStart,
                                    cornerEnd,
                                    ClipContext.Block.VISUAL,
                                    ClipContext.Fluid.NONE,
                                    this.entity));
            if (hit.getType() != HitResult.Type.MISS) {
                double hitDist = cornerStart.distanceTo(hit.getLocation());
                double t = Mth.clamp(hitDist / span, 0.0, 1.0);
                if (t < minFraction) {
                    minFraction = t;
                }
            }
        }
        minFraction = Math.max(0.0, Math.min(1.0, minFraction));

        Vec3 appliedOffset = desiredOffset.scale(minFraction);
        Vec3 safePos = anchor.add(appliedOffset);
        double actualRight = desiredRight * minFraction;
        double actualUp = desiredUp * minFraction;
        double actualBack = desiredBack * minFraction;

        // 7. Crosshair parallax convergence along player look vector
        Vec3 lookRayEnd = anchor.add(fwdVec.scale(ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE));
        BlockHitResult blockRay =
                this.level.clip(
                        new ClipContext(
                                anchor,
                                lookRayEnd,
                                ClipContext.Block.VISUAL,
                                ClipContext.Fluid.NONE,
                                this.entity));
        double targetRayDist =
                blockRay.getType() != HitResult.Type.MISS
                        ? anchor.distanceTo(blockRay.getLocation())
                        : ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE;

        AABB searchBox = new AABB(anchor, lookRayEnd).inflate(1.0);
        List<Entity> candidates =
                this.level.getEntities(
                        this.entity,
                        searchBox,
                        e -> e instanceof LivingEntity && !(e instanceof Player) && e.isAlive());
        for (Entity candidate : candidates) {
            Optional<Vec3> entityHit =
                    candidate.getBoundingBox().inflate(candidate.getPickRadius()).clip(anchor, lookRayEnd);
            if (entityHit.isPresent()) {
                double d = anchor.distanceTo(entityHit.get());
                if (d < targetRayDist) {
                    targetRayDist = d;
                }
            }
        }

        double smoothedConvDist = CombatCameraController.smoothConvergence(targetRayDist, dt);
        ConvergenceAngles conv =
                ShoulderCameraMath.computeConvergenceAngles(
                        actualRight, actualUp, actualBack, smoothedConvDist);

        float shoulderYRot = baseYRot + (float) conv.yawDelta() + camTrack.yawDelta();
        float shoulderXRot =
                Mth.clamp(baseXRot + (float) conv.pitchDelta() + camTrack.pitchDelta(), -89.9f, 89.9f);
        float finalYRot = shoulderYRot;
        float finalXRot = shoulderXRot;
        if (cutinFrame != null && cutinEnv > 1.0e-4f) {
            Vec3 cutinTarget =
                    anchor.add(actorHorizRight.scale(cutinFrame.targetRight()))
                            .add(0.0, cutinFrame.targetUpFromEye(), 0.0)
                            .add(actorHorizFwd.scale(cutinFrame.targetForward()));
            Vec3 toTarget = cutinTarget.subtract(safePos);
            LookAngles cutinLook =
                    CombatCameraV2Math.computeLookYawPitch(toTarget.x, toTarget.y, toTarget.z);
            finalYRot =
                    CombatCameraV2Math.lerpAngleDegrees(
                            cutinEnv, shoulderYRot, cutinLook.yawDeg() + camTrack.yawDelta());
            finalXRot =
                    Mth.clamp(
                            Mth.lerp(
                                    cutinEnv,
                                    shoulderXRot,
                                    cutinLook.pitchDeg() + camTrack.pitchDelta()),
                            -89.9f,
                            89.9f);
        }
        setRotation(finalYRot, finalXRot);

        // 7b. Dutch angle roll (skipped when reduceMotion or non-FULL vfxDensity is active); marks camera matrix dirty.
        float rollDeg =
                suppressDramaticCamera
                        ? 0.0f
                        : CombatCameraV2Math.clampRollDegrees(camTrack.rollDelta());
        if (Math.abs(rollDeg) > 1.0e-4f) {
            CombatCameraV2Math.applyDutchRoll(
                    this.rotation, rollDeg, this.forwards, this.up, this.left);
            this.matrixPropertiesDirty |= 3;
        }

        // 8. Apply safe camera position & record diagnostics
        setPosition(safePos);
        CombatCameraController.recordShoulderState(appliedOffset, minFraction, smoothedConvDist);
    }

    @Inject(method = "alignWithEntity(F)V", at = @At("TAIL"))
    private void fugu$applyBossCameraShake(float partialTick, CallbackInfo ci) {
        if (this.entity == null
                || this.level == null
                || this.minecraft == null
                || this.position == null) {
            return;
        }
        BossRenderClientState bossState = BossRenderClientState.get();
        if (!bossState.isActive()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        Optional<BossRenderClientState.RenderSample> opt = bossState.sample(nowMs);
        if (opt.isEmpty()) {
            return;
        }
        BossRenderClientState.RenderSample sample = opt.get();
        double dx = this.position.x - sample.renderX();
        double dy = this.position.y - (sample.renderY() + 1.8);
        double dz = this.position.z - sample.renderZ();
        double distBlocks = Math.sqrt(dx * dx + dy * dy + dz * dz);

        Path gameDir =
                this.minecraft.gameDirectory == null
                        ? null
                        : this.minecraft.gameDirectory.toPath();
        FovClientSettings.ensureLoaded(gameDir);
        boolean reduceMotion = FovClientSettings.reduceMotion();
        float shake = bossState.currentCameraShake(nowMs, distBlocks, reduceMotion);
        if (!Float.isFinite(shake) || shake <= 1.0e-4f) {
            return;
        }
        double elapsedSec = (System.nanoTime() - FUGU_EPOCH_NANOS) / 1_000_000_000.0;
        float yawJitter = (float) Math.sin(elapsedSec * 47.0) * shake * 1.85f;
        float pitchJitter = (float) Math.cos(elapsedSec * 53.0 + 1.1) * shake * 1.45f;
        setRotation(this.yRot + yawJitter, Mth.clamp(this.xRot + pitchJitter, -89.9f, 89.9f));

        if (!reduceMotion) {
            float rollJitter = (float) Math.sin(elapsedSec * 39.0 + 2.3) * shake * 1.15f;
            if (Math.abs(rollJitter) > 1.0e-4f) {
                CombatCameraV2Math.applyDutchRoll(
                        this.rotation, rollJitter, this.forwards, this.up, this.left);
                this.matrixPropertiesDirty |= 3;
            }
        }
    }
}
