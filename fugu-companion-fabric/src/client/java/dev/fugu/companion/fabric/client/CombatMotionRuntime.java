package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.TargetPoint;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.ActorMotionManager.ActorSample;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ImpactFlash;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Pose;

/**
 * Coordinates live multiplayer actor motion playback ({@code FCA1}), Studio preview overrides,
 * camera/FOV/cut-in resolution, and rendering diagnostics.
 */
public final class CombatMotionRuntime {
    public static final RenderStateDataKey<ActorRenderPose> RENDER_POSE_KEY =
            RenderStateDataKey.create(() -> "fugu:actor_motion_pose");
    public static final RenderStateDataKey<JobVisualRenderState> JOB_VISUAL_KEY =
            RenderStateDataKey.create(() -> "fugu:job_visual_state");

    private static final ThreadLocal<String> PREVIEW_JOB_OVERRIDE = new ThreadLocal<>();

    private static final CombatMotionRuntime INSTANCE =
            new CombatMotionRuntime(
                    new ActorMotionManager(),
                    CombatStudioController.get().engine(),
                    FovClientSettings::reduceMotion,
                    () -> CombatClientSettings.get().vfxDensity());

    public record ActorRenderPose(
            EvaluatedFrame frame,
            float blendWeight,
            boolean inHitstop,
            float hitstopJitterX,
            float bodyYawDeg,
            boolean idleStance,
            String jobId,
            float legBlendWeight) {
        public ActorRenderPose {
            jobId = jobId == null ? "" : jobId;
        }

        public ActorRenderPose(
                EvaluatedFrame frame,
                float blendWeight,
                boolean inHitstop,
                float hitstopJitterX,
                float bodyYawDeg) {
            this(frame, blendWeight, inHitstop, hitstopJitterX, bodyYawDeg, false, "", blendWeight);
        }

        public ActorRenderPose(
                EvaluatedFrame frame,
                float blendWeight,
                boolean inHitstop,
                float hitstopJitterX,
                float bodyYawDeg,
                boolean idleStance,
                String jobId) {
            this(frame, blendWeight, inHitstop, hitstopJitterX, bodyYawDeg, idleStance, jobId, blendWeight);
        }
    }

    public record JobVisualRenderState(
            String jobId,
            boolean combatVisualActive,
            boolean virtualOffhandActive,
            boolean idleStance) {
        public JobVisualRenderState {
            jobId = jobId == null ? "" : jobId;
        }
    }

    public record CutinCameraSample(
            CutinEvent event, double currentFrame, float progress, float blendWeight) {}

    public record WorldVfxSample(
            MotionTimeline clip,
            double currentFrame,
            EvaluatedFrame frame,
            float blendWeight,
            List<Vec3f> targetPoints,
            boolean inHitstop) {
        public WorldVfxSample {
            targetPoints =
                    (targetPoints == null || targetPoints.isEmpty())
                            ? List.of()
                            : List.copyOf(targetPoints);
        }

        public WorldVfxSample(
                MotionTimeline clip,
                double currentFrame,
                EvaluatedFrame frame,
                float blendWeight) {
            this(clip, currentFrame, frame, blendWeight, List.of(), false);
        }
    }

    private final ActorMotionManager actors;
    private final CombatStudioEngine studioEngine;
    private final BooleanSupplier reduceMotionSupplier;
    private final Supplier<VfxDensity> vfxDensitySupplier;

    private final AtomicLong receivedActorPacketCount = new AtomicLong();
    private final AtomicLong hitstopTriggerCount = new AtomicLong();
    private final AtomicLong skeletalApplyCount = new AtomicLong();
    private final AtomicLong firstPersonApplyCount = new AtomicLong();
    private final AtomicLong trailQuadsSubmitted = new AtomicLong();
    private final AtomicLong particlesSubmitted = new AtomicLong();
    private volatile float lastRightArmXRot;
    private volatile float lastFirstPersonWeaponRot;
    private volatile ActorRenderPose lastLocalRenderPose;
    private volatile JobVisualRenderState lastLocalJobVisualState;

    CombatMotionRuntime(ActorMotionManager actors, CombatStudioEngine studioEngine) {
        this(actors, studioEngine, FovClientSettings::reduceMotion);
    }

    public CombatMotionRuntime(
            ActorMotionManager actors,
            CombatStudioEngine studioEngine,
            BooleanSupplier reduceMotionSupplier) {
        this(actors, studioEngine, reduceMotionSupplier, () -> VfxDensity.FULL);
    }

    public CombatMotionRuntime(
            ActorMotionManager actors,
            CombatStudioEngine studioEngine,
            BooleanSupplier reduceMotionSupplier,
            Supplier<VfxDensity> vfxDensitySupplier) {
        this.actors = Objects.requireNonNull(actors, "actors");
        this.studioEngine = Objects.requireNonNull(studioEngine, "studioEngine");
        this.reduceMotionSupplier =
                Objects.requireNonNull(reduceMotionSupplier, "reduceMotionSupplier");
        this.vfxDensitySupplier =
                Objects.requireNonNull(vfxDensitySupplier, "vfxDensitySupplier");
    }

    public static void setPreviewJobOverride(String jobId) {
        String norm = JobVisualProfile.normalizeJobId(jobId);
        if (norm.isEmpty()) {
            PREVIEW_JOB_OVERRIDE.remove();
        } else {
            PREVIEW_JOB_OVERRIDE.set(norm);
        }
    }

    public static void clearPreviewJobOverride() {
        PREVIEW_JOB_OVERRIDE.remove();
    }

    public static String previewJobOverride() {
        String v = PREVIEW_JOB_OVERRIDE.get();
        return v == null ? "" : v;
    }

    public static CombatMotionRuntime get() {
        return INSTANCE;
    }

    public static boolean isNormalStandingPose(AvatarRenderState state) {
        return state != null
                && !state.isSpectator
                && !state.isPassenger
                && !state.isVisuallySwimming
                && state.swimAmount <= 0f
                && !state.isFallFlying
                && !state.hasPose(Pose.SLEEPING)
                && state.deathTime <= 0f
                && !state.isAutoSpinAttack;
    }

    /** Returns true when a vanilla arm pose represents an active item/combat hold that must not be overwritten. */
    public static boolean isCombatVisualActive(
            boolean localInCombat,
            boolean hasActivePose,
            boolean busyWithForgeOrPet,
            boolean busyWithAction) {
        return hasActivePose || (localInCombat && !busyWithForgeOrPet && !busyWithAction);
    }

    public static boolean isVanillaBusyArmPose(HumanoidModel.ArmPose armPose) {
        if (armPose == null) {
            return false;
        }
        return switch (armPose) {
            case BOW_AND_ARROW,
                    CROSSBOW_HOLD,
                    CROSSBOW_CHARGE,
                    BLOCK,
                    SPYGLASS,
                    TOOT_HORN,
                    BRUSH,
                    THROW_TRIDENT -> true;
            default -> false;
        };
    }

    /**
     * Resolves third-person weapon transform for either main hand or virtual off-hand.
     * Real off-hand items ({@code virtualOffhandActive == false}) always return {@code null} so
     * vanilla shields, torches, food, totems, and maps stay glued to the player's hand.
     */
    public static WeaponTransform resolveWeaponTransform(
            ActorRenderPose pose,
            boolean isMainHand,
            JobVisualRenderState jobVisual,
            boolean reduceMotion) {
        if (pose == null || pose.frame() == null || pose.blendWeight() <= 0.0f) {
            return null;
        }
        if (!isMainHand && (jobVisual == null || !jobVisual.virtualOffhandActive())) {
            return null;
        }
        BonePose raw = pose.frame().bone(isMainHand ? "weapon" : "leftWeapon");
        if (!isMainHand && !CombatRigV2Math.isWeaponBoneActive(raw)) {
            return null;
        }
        return RigPoseMapper.toWeaponTransform(raw, pose.blendWeight(), reduceMotion);
    }

    public ActorMotionManager actors() {
        return actors;
    }

    public void handleActorPacket(Minecraft client, ActorMotionPacket packet) {
        Path gameDir =
                client == null || client.gameDirectory == null
                        ? null
                        : client.gameDirectory.toPath();
        String customMotionDir = "";
        if (gameDir != null) {
            CombatClientSettings settings = CombatClientSettings.get();
            settings.ensureLoaded(gameDir);
            customMotionDir = settings.motionDir();
        }
        handleActorPacket(gameDir, customMotionDir, packet);
    }

    public void handleActorPacket(
            Path gameDir, String customMotionDir, ActorMotionPacket packet) {
        if (packet == null) {
            return;
        }
        receivedActorPacketCount.incrementAndGet();
        if (gameDir != null) {
            studioEngine.configureForGameDir(gameDir, customMotionDir);
        }
        switch (packet.op()) {
            case PLAY -> {
                Optional<MotionTimeline> clip = studioEngine.library().get(packet.motionId());
                if (clip.isEmpty()) {
                    studioEngine.library().reloadIfChanged();
                    clip = studioEngine.library().get(packet.motionId());
                }
                if (clip.isPresent()) {
                    List<Vec3f> targetPoints = toTargetPoints(packet.targets());
                    actors.play(
                            packet.actorId(),
                            clip.get(),
                            packet.speed(),
                            packet.hitstopFrames(),
                            targetPoints);
                    if (packet.hitstopFrames() > 0) {
                        hitstopTriggerCount.incrementAndGet();
                    }
                }
            }
            case STOP -> actors.stop(packet.actorId());
            case HITSTOP -> {
                actors.triggerHitstop(packet.actorId(), packet.hitstopFrames());
                if (packet.hitstopFrames() > 0) {
                    hitstopTriggerCount.incrementAndGet();
                }
            }
        }
    }

    public ActorRenderPose sampleForActor(UUID actorId, UUID localPlayerId) {
        return sampleForActor(actorId, localPlayerId, 0f);
    }

    public ActorRenderPose sampleForActor(UUID actorId, UUID localPlayerId, float bodyYawDeg) {
        if (actorId == null) {
            return null;
        }
        if (actorId.equals(localPlayerId) && studioEngine.isActive()) {
            EvaluatedFrame studioFrame = studioEngine.evaluatedFrame();
            if (studioFrame != null) {
                String jobId = resolveClipJobId(studioEngine.activeClip());
                return new ActorRenderPose(
                        studioFrame, 1.0f, false, 0.0f, bodyYawDeg, false, jobId);
            }
        }
        Optional<ActorSample> sample = actors.sample(actorId);
        if (sample.isEmpty()) {
            return null;
        }
        ActorSample s = sample.get();
        String jobId = resolveClipJobId(s.clip());
        return new ActorRenderPose(
                s.frame(),
                s.blendWeight(),
                s.inHitstop(),
                s.hitstopJitterX(),
                bodyYawDeg,
                false,
                jobId);
    }

    private static String resolveClipJobId(MotionTimeline clip) {
        if (clip == null) {
            return "";
        }
        String byJob = JobVisualProfile.normalizeJobId(clip.job());
        if (!byJob.isEmpty()) {
            return byJob;
        }
        return JobVisualProfile.normalizeJobId(clip.id());
    }

    public WorldVfxSample sampleWorldVfx(UUID actorId, UUID localPlayerId) {
        if (actorId == null) {
            return null;
        }
        if (actorId.equals(localPlayerId) && studioEngine.isActive()) {
            MotionTimeline clip = studioEngine.activeClip();
            EvaluatedFrame frame = studioEngine.evaluatedFrame();
            if (clip != null && frame != null) {
                return new WorldVfxSample(clip, studioEngine.currentFrame(), frame, 1.0f);
            }
        }
        Optional<ActorSample> sample = actors.sample(actorId);
        if (sample.isEmpty()) {
            return null;
        }
        ActorSample s = sample.get();
        return new WorldVfxSample(
                s.clip(),
                s.currentFrame(),
                s.frame(),
                s.blendWeight(),
                s.targetPoints(),
                s.inHitstop());
    }

    public CameraSample sampleLocalCamera(Minecraft client) {
        return sampleLocalCamera(localPlayerId(client));
    }

    public CameraSample sampleLocalCamera(UUID localPlayerId) {
        if (studioEngine.isActive() && studioEngine.evaluatedFrame() != null) {
            return studioEngine.activeCameraSample();
        }
        if (localPlayerId == null) {
            return CameraSample.ZERO;
        }
        Optional<ActorSample> sample = actors.sample(localPlayerId);
        if (sample.isPresent() && sample.get().frame().hasCameraEffect()) {
            ActorSample s = sample.get();
            float w = s.blendWeight();
            if (w <= 0f) {
                return CameraSample.ZERO;
            }
            CameraSample cam = s.frame().camera();
            if (w >= 1.0f) {
                return cam;
            }
            Vec3f off = cam.offset();
            return new CameraSample(
                    new Vec3f(off.x() * w, off.y() * w, off.z() * w),
                    cam.yawDelta() * w,
                    cam.pitchDelta() * w,
                    cam.fovDelta() * w,
                    cam.shake() * w,
                    cam.rollDelta() * w);
        }
        return CameraSample.ZERO;
    }

    public float localFovDelta(Minecraft client) {
        return localFovDelta(localPlayerId(client));
    }

    public float localFovDelta(UUID localPlayerId) {
        if (reduceMotionSupplier.getAsBoolean()) {
            return 0f;
        }
        if (studioEngine.isActive() && studioEngine.evaluatedFrame() != null) {
            return studioEngine.activeFovDelta(false);
        }
        if (localPlayerId == null) {
            return 0f;
        }
        Optional<ActorSample> sample = actors.sample(localPlayerId);
        if (sample.isPresent() && sample.get().frame().hasCameraEffect()) {
            return sample.get().frame().camera().fovDelta() * sample.get().blendWeight();
        }
        return 0f;
    }

    public CutinEvent sampleLocalCutin(Minecraft client) {
        return localActiveCutin(client);
    }

    public CutinEvent localActiveCutin(Minecraft client) {
        return localActiveCutin(localPlayerId(client));
    }

    public CutinEvent localActiveCutin(UUID localPlayerId) {
        if (studioEngine.isActive() && studioEngine.evaluatedFrame() != null) {
            return studioEngine.activeCutin();
        }
        if (localPlayerId == null) {
            return null;
        }
        Optional<ActorSample> sample = actors.sample(localPlayerId);
        if (sample.isPresent()) {
            return sample.get().frame().primaryCutin().orElse(null);
        }
        return null;
    }

    public CutinCameraSample sampleLocalCutinState(Minecraft client) {
        return sampleLocalCutinState(localPlayerId(client));
    }

    public CutinCameraSample sampleLocalCutinState(UUID localPlayerId) {
        if (studioEngine.isActive() && studioEngine.evaluatedFrame() != null) {
            CutinEvent active = studioEngine.activeCutin();
            if (active == null) {
                return null;
            }
            return buildCutinCameraSample(active, studioEngine.currentFrame(), 1.0f);
        }
        if (localPlayerId == null) {
            return null;
        }
        Optional<ActorSample> sample = actors.sample(localPlayerId);
        if (sample.isEmpty()) {
            return null;
        }
        ActorSample s = sample.get();
        CutinEvent active = s.frame().primaryCutin().orElse(null);
        if (active == null || s.blendWeight() <= 0.0f) {
            return null;
        }
        return buildCutinCameraSample(active, s.currentFrame(), s.blendWeight());
    }

    private static CutinCameraSample buildCutinCameraSample(
            CutinEvent active, double frame, float blendWeight) {
        double span = Math.max(1.0, active.endFrame() - active.startFrame());
        float prog = (float) Math.max(0.0, Math.min(1.0, (frame - active.startFrame()) / span));
        return new CutinCameraSample(active, frame, prog, blendWeight);
    }

    public ImpactFlash localImpactFlash(Minecraft client) {
        if (client != null && client.gameDirectory != null) {
            Path gameDir = client.gameDirectory.toPath();
            FovClientSettings.ensureLoaded(gameDir);
            CombatClientSettings.get().ensureLoaded(gameDir);
        }
        return localImpactFlash(localPlayerId(client));
    }

    /**
     * Dramatic camera effects (Dutch roll, cut-in framing, camera shake, impact flash) are
     * suppressed whenever {@code reduceMotion} is enabled or {@code vfxDensity != FULL}.
     */
    public static boolean shouldSuppressDramaticCamera(
            boolean reduceMotion, VfxDensity density) {
        return reduceMotion || density != VfxDensity.FULL;
    }

    public ImpactFlash localImpactFlash(UUID localPlayerId) {
        if (shouldSuppressDramaticCamera(
                reduceMotionSupplier.getAsBoolean(), vfxDensitySupplier.get())) {
            return ImpactFlash.NONE;
        }
        if (studioEngine.isActive()) {
            MotionTimeline clip = studioEngine.activeClip();
            if (clip != null && studioEngine.evaluatedFrame() != null) {
                return PixelVfxMath.evaluateImpactFlash(
                        clip, studioEngine.currentFrame(), false, false);
            }
        }
        if (localPlayerId == null) {
            return ImpactFlash.NONE;
        }
        WorldVfxSample sample = sampleWorldVfx(localPlayerId, localPlayerId);
        if (sample == null || sample.clip() == null) {
            return ImpactFlash.NONE;
        }
        return PixelVfxMath.evaluateImpactFlash(
                sample.clip(), sample.currentFrame(), sample.inHitstop(), false);
    }

    public boolean isLocalMotionCameraActive(Minecraft client) {
        return isLocalMotionCameraActive(localPlayerId(client));
    }

    public boolean isLocalMotionCameraActive(UUID localPlayerId) {
        if (studioEngine.isActive()) {
            return true;
        }
        if (localPlayerId == null) {
            return false;
        }
        Optional<ActorSample> sample = actors.sample(localPlayerId);
        if (sample.isEmpty()) {
            return false;
        }
        EvaluatedFrame frame = sample.get().frame();
        return frame.hasCameraEffect() || frame.primaryCutin().isPresent();
    }

    public void tick(Minecraft client) {
        actors.pruneExpired(System.nanoTime());
    }

    public void reset() {
        actors.clear();
        receivedActorPacketCount.set(0L);
        hitstopTriggerCount.set(0L);
        skeletalApplyCount.set(0L);
        firstPersonApplyCount.set(0L);
        trailQuadsSubmitted.set(0L);
        particlesSubmitted.set(0L);
        lastRightArmXRot = 0f;
        lastFirstPersonWeaponRot = 0f;
        lastLocalRenderPose = null;
        lastLocalJobVisualState = null;
    }

    public void recordLocalVisualDiagnostic(
            ActorRenderPose pose, JobVisualRenderState jobVisualState) {
        this.lastLocalRenderPose = pose;
        this.lastLocalJobVisualState = jobVisualState;
    }

    public ActorRenderPose lastLocalRenderPose() {
        return lastLocalRenderPose;
    }

    public JobVisualRenderState lastLocalJobVisualState() {
        return lastLocalJobVisualState;
    }

    public void recordSkeletalApply(float rightArmXRot) {
        skeletalApplyCount.incrementAndGet();
        lastRightArmXRot = rightArmXRot;
    }

    public void recordFirstPersonApply(float weaponRot) {
        firstPersonApplyCount.incrementAndGet();
        lastFirstPersonWeaponRot = weaponRot;
    }

    public void recordWorldVfxSubmit(int trailQuads, int particles) {
        if (trailQuads > 0) {
            trailQuadsSubmitted.addAndGet(trailQuads);
        }
        if (particles > 0) {
            particlesSubmitted.addAndGet(particles);
        }
    }

    public long receivedActorPacketCount() {
        return receivedActorPacketCount.get();
    }

    public long totalHitstopTriggers() {
        return hitstopTriggerCount.get();
    }

    public long totalSkeletalApplies() {
        return skeletalApplyCount.get();
    }

    public long totalFirstPersonApplies() {
        return firstPersonApplyCount.get();
    }

    public long totalTrailQuadsSubmitted() {
        return trailQuadsSubmitted.get();
    }

    public long totalParticlesSubmitted() {
        return particlesSubmitted.get();
    }

    public float lastRightArmXRot() {
        return lastRightArmXRot;
    }

    public float lastFirstPersonWeaponRot() {
        return lastFirstPersonWeaponRot;
    }

    private static List<Vec3f> toTargetPoints(List<TargetPoint> rawTargets) {
        if (rawTargets == null || rawTargets.isEmpty()) {
            return List.of();
        }
        List<Vec3f> out = new ArrayList<>(rawTargets.size());
        for (TargetPoint tp : rawTargets) {
            if (tp != null) {
                out.add(new Vec3f(tp.x(), tp.y(), tp.z()));
            }
        }
        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    private static UUID localPlayerId(Minecraft client) {
        return (client != null && client.player != null) ? client.player.getUUID() : null;
    }
}
