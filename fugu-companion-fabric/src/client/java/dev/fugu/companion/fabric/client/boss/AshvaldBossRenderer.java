package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldCapePhysics;
import dev.fugu.companion.client.boss.AshvaldMotionLibrary;
import dev.fugu.companion.client.boss.AshvaldMotionLibrary.MotionSample;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.EvaluatedSkeleton;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Mat4f;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Vec3f;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.GroundFissure;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.InterpolatedSwordSample;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.RockDebris;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.ShockwaveRing;
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.TrailQuad;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.BoneMesh;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.Quad;
import dev.fugu.companion.fabric.client.boss.AshvaldTextures.UvRect;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 144fps Fabric 26.2 world renderer for Ashvald ("Lord of Cinders").
 *
 * <p>Uses strictly standard Minecraft {@link SubmitNodeCollector} + {@link RenderTypes}
 * ({@code entityCutout}, {@code entityTranslucent}, {@code eyes}) with zero custom GLSL
 * shaders for full Vanilla, Sodium, and Iris compatibility.
 */
public final class AshvaldBossRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final double MAX_RENDER_DISTANCE_SQ = 96.0 * 96.0;
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;

    /** Circumferential segments of a 3D shockwave ring wall. */
    private static final int SHOCKWAVE_SEGMENTS = 72;
    /** Cold moonlit key light from above-front-left (world space, normalized). */
    private static final Vec3f KEY_LIGHT_DIR = new Vec3f(-0.38f, 0.82f, 0.45f).normalize();
    /** Minimum motion-time spacing between two impact-FX spawns of one swing. */
    private static final int IMPACT_DEDUP_MS = 160;

    private static final AshvaldCapePhysics CAPE_PHYSICS = new AshvaldCapePhysics();
    private static final AshvaldSlashTrailMath SLASH_TRAIL = new AshvaldSlashTrailMath();
    private static UUID lastEntityUuid;
    private static long lastFrameNanos;
    private static long lastFrameMs;
    private static double lastBossX;
    private static double lastBossY;
    private static double lastBossZ;
    private static float lastBossYaw;
    private static boolean hasPrevTransform;
    private static int lastEventSeq = Integer.MIN_VALUE;
    private static boolean prevImpactFrame;
    /** Highest motion elapsed recorded for the current non-looping clip (monotonic guard). */
    private static int maxRecordedElapsedMs = Integer.MIN_VALUE;
    private static boolean errorLogged;
    /** Slash quads actually drawn in the most recent frame (Bot-verifiable). */
    private static volatile int lastTrailQuadCount;
    private static int prevMotionId = Integer.MIN_VALUE;
    private static int prevMotionElapsedMs;
    private static int prevMotionDurationMs;
    private static boolean prevSlashActive;
    private static boolean hasPrevMotionFrame;
    private static int lastImpactFxMotionId = Integer.MIN_VALUE;
    private static int lastImpactFxElapsedMs = Integer.MIN_VALUE;

    private AshvaldBossRenderer() {}

    public static void register() {
        LevelRenderEvents.COLLECT_SUBMITS.register(AshvaldBossRenderer::onCollectSubmits);
    }

    public static synchronized void resetState() {
        CAPE_PHYSICS.reset();
        SLASH_TRAIL.clear();
        lastEntityUuid = null;
        lastFrameNanos = 0L;
        lastFrameMs = 0L;
        hasPrevTransform = false;
        lastEventSeq = Integer.MIN_VALUE;
        prevImpactFrame = false;
        maxRecordedElapsedMs = Integer.MIN_VALUE;
        lastTrailQuadCount = 0;
        prevMotionId = Integer.MIN_VALUE;
        prevMotionElapsedMs = 0;
        prevMotionDurationMs = 0;
        prevSlashActive = false;
        hasPrevMotionFrame = false;
        lastImpactFxMotionId = Integer.MIN_VALUE;
        lastImpactFxElapsedMs = Integer.MIN_VALUE;
    }

    /** Number of slash-trail quads actually drawn in the most recent frame. */
    public static int lastTrailQuadCount() {
        return lastTrailQuadCount;
    }

    private static void onCollectSubmits(LevelRenderContext ctx) {
        // Every frame starts at zero so a stale swing count can never leak into
        // a frame that drew no trail; the slash pass overwrites it when drawn.
        lastTrailQuadCount = 0;
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.level == null || client.player == null) {
                return;
            }
            if (ctx == null || ctx.levelState() == null || ctx.levelState().cameraRenderState == null) {
                return;
            }
            Vec3 camPos = ctx.levelState().cameraRenderState.pos;
            SubmitNodeCollector collector = ctx.submitNodeCollector();
            if (camPos == null || collector == null) {
                return;
            }

            long nowMs = System.currentTimeMillis();
            Optional<RenderSample> optSample = BossRenderClientState.get().sample(nowMs);
            if (optSample.isEmpty()) {
                return;
            }
            RenderSample sample = optSample.get();
            double rx = sample.renderX();
            double ry = sample.renderY();
            double rz = sample.renderZ();
            double dxCam = rx - camPos.x;
            double dyCam = ry - camPos.y;
            double dzCam = rz - camPos.z;
            if (dxCam * dxCam + dyCam * dyCam + dzCam * dzCam > MAX_RENDER_DISTANCE_SQ) {
                return;
            }

            if (!AshvaldTextures.ensureRegistered(client)) {
                return;
            }

            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            FovClientSettings.ensureLoaded(gameDir);
            boolean reduceMotion = FovClientSettings.reduceMotion();

            EvaluatedSkeleton skeleton;
            MotionSample motion;
            List<TrailQuad> ribbonQuads;
            List<GroundFissure> fissures;
            List<RockDebris> debrisList;
            List<ShockwaveRing> shockwaveRings;

            synchronized (AshvaldBossRenderer.class) {
                UUID entityUuid = sample.snapshot().entityUuid();
                if (entityUuid != null && !entityUuid.equals(lastEntityUuid)) {
                    CAPE_PHYSICS.reset();
                    SLASH_TRAIL.clear();
                    lastEntityUuid = entityUuid;
                    hasPrevTransform = false;
                    lastEventSeq = Integer.MIN_VALUE;
                    prevImpactFrame = false;
                    maxRecordedElapsedMs = Integer.MIN_VALUE;
                    lastTrailQuadCount = 0;
                    prevMotionId = Integer.MIN_VALUE;
                    prevSlashActive = false;
                    hasPrevMotionFrame = false;
                    lastImpactFxMotionId = Integer.MIN_VALUE;
                    lastImpactFxElapsedMs = Integer.MIN_VALUE;
                }

                long nowNanos = System.nanoTime();
                float dtSec =
                        lastFrameNanos == 0L
                                ? (1.0f / 60.0f)
                                : Math.clamp((nowNanos - lastFrameNanos) / 1_000_000_000.0f, 0.001f, 0.05f);
                lastFrameNanos = nowNanos;

                float moveSpeed = sample.snapshot().speed();
                float yawVelDeg = 0.0f;
                float vertVel = 0.0f;
                if (hasPrevTransform && dtSec > 1e-4f) {
                    double dx = rx - lastBossX;
                    double dy = ry - lastBossY;
                    double dz = rz - lastBossZ;
                    float horizSpeed = (float) (Math.hypot(dx, dz) / dtSec);
                    moveSpeed = Math.max(moveSpeed, horizSpeed);
                    vertVel = (float) (dy / dtSec);
                    yawVelDeg = wrapDegrees(sample.renderYawDeg() - lastBossYaw) / dtSec;
                }
                double prevFrameBossX = lastBossX;
                double prevFrameBossY = lastBossY;
                double prevFrameBossZ = lastBossZ;
                float prevFrameBossYaw = lastBossYaw;
                lastBossX = rx;
                lastBossY = ry;
                lastBossZ = rz;
                lastBossYaw = sample.renderYawDeg();
                hasPrevTransform = true;

                motion =
                        AshvaldMotionLibrary.evaluate(
                                sample.motionId(),
                                sample.motionElapsedMs(),
                                sample.motionDurationMs(),
                                sample.phase());

                CAPE_PHYSICS.step(
                        dtSec,
                        moveSpeed,
                        yawVelDeg,
                        vertVel,
                        motion.swordWindForce(),
                        reduceMotion);
                CAPE_PHYSICS.applyTo(motion.bonePoses());

                // Minecraft yaw 0 faces +Z, 90 faces -X => invert sign to match right-handed Y-up FK
                float fkYawDeg = -sample.renderYawDeg();
                skeleton = AshvaldSkeletonMath.evaluate(motion.bonePoses(), fkYawDeg);

                Vec3f worldGuard =
                        new Vec3f(
                                (float) (rx + skeleton.swordGuard().x()),
                                (float) (ry + skeleton.swordGuard().y()),
                                (float) (rz + skeleton.swordGuard().z()));
                Vec3f worldTip =
                        new Vec3f(
                                (float) (rx + skeleton.swordTip().x()),
                                (float) (ry + skeleton.swordTip().y()),
                                (float) (rz + skeleton.swordTip().z()));

                // SLASH_BURST is a server impact marker, not a sustained ribbon gate.
                boolean slashActive = motion.slashActive();
                boolean molten = sample.moltenIgnited();
                int currMotionId = sample.motionId();
                int currElapsedMs = sample.motionElapsedMs();
                int currDurationMs = sample.motionDurationMs();

                // A motion change (or a large elapsed reset) must not bridge the
                // ribbon from the previous swing into the new one.
                boolean motionReset =
                        hasPrevMotionFrame
                                && (prevMotionId != currMotionId
                                        || currElapsedMs < prevMotionElapsedMs - 40);
                Vec3f impactMidpoint = null;
                double impactGroundY = ry;
                int impactElapsedMs = currElapsedMs;
                if (motionReset) {
                    SLASH_TRAIL.clearTrail();
                    prevImpactFrame = false;
                    lastTrailQuadCount = 0;
                    maxRecordedElapsedMs = Integer.MIN_VALUE;
                }

                // B-209 forensic fix: 10Hz server snapshots can make the extrapolated
                // elapsed jump backward by 5..35ms (below the 40ms reset threshold
                // above). Recording that backward pose hairpins the ribbon ring into
                // spikes, so for non-looping clips (motionId >= 2) never record a
                // sword sample whose elapsed is below the monotonic high-water mark.
                boolean backwardElapsedJump =
                        !motionReset
                                && currMotionId >= 2
                                && maxRecordedElapsedMs != Integer.MIN_VALUE
                                && currElapsedMs < maxRecordedElapsedMs;

                // Low-fps safety: between two rendered frames the blade can sweep
                // most of its arc and the narrow impact window can be skipped
                // entirely. Re-evaluate the motion clip at true intermediate
                // poses, record those sword samples, and remember the first
                // intermediate impact pose for the shockwave/fissure spawn.
                // P1-1: track slash-active across the interpolated sub-samples
                // of this frame so a false -> true rising edge (e.g. the second
                // swing of a double slash) clears the previous swing's remnant
                // ribbon before the new swing starts recording.
                boolean prevSampleSlashActive = prevSlashActive;
                boolean wantInterpolation =
                        hasPrevMotionFrame
                                && !motionReset
                                && !backwardElapsedJump
                                && prevMotionDurationMs == currDurationMs
                                && currElapsedMs > prevMotionElapsedMs
                                && (currElapsedMs - prevMotionElapsedMs)
                                        <= AshvaldSlashTrailMath.INTERPOLATION_MAX_GAP_MS
                                && (slashActive
                                        || prevSlashActive
                                        || motion.impactFrame()
                                         || prevImpactFrame
                                         || (currMotionId >= 2 && currElapsedMs - prevMotionElapsedMs > 50));
                if (wantInterpolation) {
                    int gapMs = currElapsedMs - prevMotionElapsedMs;
                    for (InterpolatedSwordSample sub :
                            AshvaldSlashTrailMath.interpolateSwordSamples(
                                    currMotionId,
                                    prevMotionElapsedMs,
                                    currElapsedMs,
                                    currDurationMs,
                                    sample.phase(),
                                    prevFrameBossYaw,
                                    sample.renderYawDeg())) {
                        float frac = (float) (sub.elapsedMs() - prevMotionElapsedMs) / (float) gapMs;
                        double bx = prevFrameBossX + (rx - prevFrameBossX) * frac;
                        double by = prevFrameBossY + (ry - prevFrameBossY) * frac;
                        double bz = prevFrameBossZ + (rz - prevFrameBossZ) * frac;
                        Vec3f guardWorld =
                                new Vec3f(
                                        (float) (bx + sub.guard().x()),
                                        (float) (by + sub.guard().y()),
                                        (float) (bz + sub.guard().z()));
                        Vec3f tipWorld =
                                new Vec3f(
                                        (float) (bx + sub.tip().x()),
                                        (float) (by + sub.tip().y()),
                                        (float) (bz + sub.tip().z()));
                        // A fresh server snapshot can advance the clip by more than one
                        // frame. Keep samples ordered on the local ribbon lifetime clock.
                        long subTs = lastFrameMs + Math.round((nowMs - lastFrameMs) * (double) frac);
                        boolean subSlashActive =
                                sub.slashActive()
                                        || (sub.impactFrame() && impactMidpoint == null && prevSlashActive);
                        // Sub-samples behind the high-water mark are poses already
                        // recorded before the backward snapshot jump: never re-record
                        // them (they would append a hairpin at the ribbon head).
                        boolean backwardSub =
                                currMotionId >= 2
                                        && maxRecordedElapsedMs != Integer.MIN_VALUE
                                        && sub.elapsedMs() < maxRecordedElapsedMs;
                        if (!backwardSub) {
                            if (subSlashActive && !prevSampleSlashActive) {
                                SLASH_TRAIL.clearTrail();
                            }
                            prevSampleSlashActive = subSlashActive;
                            SLASH_TRAIL.recordSwordSample(
                                    guardWorld, tipWorld, subTs, subSlashActive, molten);
                        }
                        if (!backwardSub && sub.impactFrame() && impactMidpoint == null) {
                            impactMidpoint =
                                    new Vec3f(
                                            (guardWorld.x() + tipWorld.x()) * 0.5f,
                                            (guardWorld.y() + tipWorld.y()) * 0.5f,
                                            (guardWorld.z() + tipWorld.z()) * 0.5f);
                            impactGroundY = by;
                            impactElapsedMs = sub.elapsedMs();
                        }
                    }
                }
                // Close the last few degrees of the fast swing at its stop pose.
                boolean endSwing = prevSlashActive && !motionReset && motion.impactFrame();
                boolean finalSlashActive = slashActive || endSwing;
                if (!backwardElapsedJump) {
                    if (finalSlashActive && !prevSampleSlashActive) {
                        SLASH_TRAIL.clearTrail();
                    }
                    prevSampleSlashActive = finalSlashActive;
                    if (finalSlashActive) {
                        SLASH_TRAIL.recordSwordSample(worldGuard, worldTip, nowMs, true, molten);
                        // Weld the ribbon head to this frame's live blade pose even
                        // when the blade barely moved (recordSwordSample would drop
                        // a sub-MIN_SAMPLE_MOVEMENT update and detach the arc).
                        SLASH_TRAIL.updateLatestSwordSample(worldGuard, worldTip, nowMs, molten);
                    }
                }
                if (currMotionId >= 2 && currElapsedMs > maxRecordedElapsedMs) {
                    maxRecordedElapsedMs = currElapsedMs;
                }

                boolean eventTriggered =
                        sample.eventSeq() != lastEventSeq && lastEventSeq != Integer.MIN_VALUE;
                boolean impactRising = motion.impactFrame() && !prevImpactFrame;
                boolean impactCrossed = impactMidpoint != null;
                boolean eventImpact =
                        eventTriggered && (sample.slashBurst() || motion.impactFrame());
                // One spawn per impact: the rising edge, an intermediate-frame
                // crossing and the server burst event can all describe the same
                // hit within a few frames at low fps.
                boolean impactCooldownOk =
                        lastImpactFxMotionId != currMotionId
                                || lastImpactFxElapsedMs == Integer.MIN_VALUE
                                || Math.abs(currElapsedMs - lastImpactFxElapsedMs) > IMPACT_DEDUP_MS;

                if ((impactCrossed || impactRising || eventImpact) && impactCooldownOk) {
                    double impactX =
                            impactMidpoint != null
                                    ? impactMidpoint.x()
                                    : (worldGuard.x() + worldTip.x()) * 0.5;
                    double impactZ =
                            impactMidpoint != null
                                    ? impactMidpoint.z()
                                    : (worldGuard.z() + worldTip.z()) * 0.5;
                    double groundY = impactMidpoint != null ? impactGroundY : ry;
                    SLASH_TRAIL.spawnGroundFissure(
                            impactX,
                            groundY + 0.03,
                            impactZ,
                            fkYawDeg,
                            molten ? 5.8f : 4.2f,
                            molten ? 1.45f : 1.05f,
                            nowMs,
                            molten ? 2_400L : 1_800L,
                            molten);
                    double debrisX = worldGuard.x() * 0.30 + worldTip.x() * 0.70;
                    double debrisZ = worldGuard.z() * 0.30 + worldTip.z() * 0.70;
                    // Phase-2 (molten) slam impacts only: Phase-1 cleave spawns no 3D rock
                    // debris, so brown cubes never float beside the raised blade.
                    if (molten) {
                        SLASH_TRAIL.spawnDebrisBurst(
                                debrisX,
                                groundY + 0.15,
                                debrisZ,
                                reduceMotion ? 1 : 2,
                                0.35f,
                                true,
                                nowMs ^ (sample.eventSeq() * 31L));
                    }
                    // 3D shockwave wall erupts from the impact point (cleave / slam /
                    // ignition / judgment class impact frames).
                    SLASH_TRAIL.spawnShockwaveRing(
                            impactX,
                            groundY + 0.05,
                            impactZ,
                            0.6f,
                            molten ? 7.5f : 5.5f,
                            molten ? 1.15f : 0.8f,
                            nowMs,
                            molten ? 850L : 700L,
                            molten);
                    lastImpactFxMotionId = currMotionId;
                    lastImpactFxElapsedMs =
                            impactMidpoint != null ? impactElapsedMs : currElapsedMs;
                }
                lastEventSeq = sample.eventSeq();
                prevMotionId = currMotionId;
                prevMotionDurationMs = currDurationMs;
                lastFrameMs = nowMs;
                if (!backwardElapsedJump) {
                    prevImpactFrame = motion.impactFrame();
                    prevMotionElapsedMs = currElapsedMs;
                    prevSlashActive = slashActive;
                }
                hasPrevMotionFrame = true;

                // Weapon-drag spawns nothing: no rock-debris burst and no vanilla
                // lava sparks while walking/dragging before the cleave.
                // Phase-2 flames/embers are procedural 3D geometry only (Pass 7,
                // submitMoltenEmbersAndFlames) with zero vanilla particles near the boss.

                SLASH_TRAIL.stepDebris(dtSec);
                ribbonQuads = SLASH_TRAIL.buildRibbonQuads(nowMs, molten);
                fissures = SLASH_TRAIL.activeFissures(nowMs);
                debrisList = SLASH_TRAIL.activeDebris();
                shockwaveRings = SLASH_TRAIL.activeShockwaves(nowMs);
            }

            final boolean phase2 = sample.moltenIgnited();

            // Compute world lighting at Ashvald's torso with a floor so black iron
            // never crushes to pure black in dark spaces (hotter floor in phase 2).
            BlockPos lightPos = BlockPos.containing(rx, ry + 1.8, rz);
            int blockLight =
                    Math.max(phase2 ? 13 : 11, client.level.getBrightness(LightLayer.BLOCK, lightPos));
            int skyLight = Math.max(11, client.level.getBrightness(LightLayer.SKY, lightPos));
            final int packedLight = ((skyLight & 0xF) << 20) | ((blockLight & 0xF) << 4);

            final double relX = rx - camPos.x;
            final double relY = ry - camPos.y;
            final double relZ = rz - camPos.z;
            final double camX = camPos.x;
            final double camY = camPos.y;
            final double camZ = camPos.z;
            final EvaluatedSkeleton finalSkeleton = skeleton;
            final float emissiveBoost = motion.emissiveBoost();
            final float ignitionWave =
                    sample.moltenIgnited() ? Math.max(motion.ignitionWaveProgress(), 0.0f) : 0.0f;
            final List<TrailQuad> finalRibbons = ribbonQuads;
            final List<GroundFissure> finalFissures = fissures;
            final List<RockDebris> finalDebris = debrisList;
            final List<ShockwaveRing> finalShockwaves = shockwaveRings;
            final boolean finalReduceMotion = reduceMotion;
            final Vec3f bladeGuardRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordGuard().x()),
                            (float) (relY + finalSkeleton.swordGuard().y()),
                            (float) (relZ + finalSkeleton.swordGuard().z()));
            final Vec3f bladeTipRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordTip().x()),
                            (float) (relY + finalSkeleton.swordTip().y()),
                            (float) (relZ + finalSkeleton.swordTip().z()));
            final long frameNowMs = nowMs;

            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();

            // Pass 1: Non-voxel black-iron gothic armor, greatsword, and tattered cape
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) ->
                            submitArmorPass(
                                    pose, vc, finalSkeleton, relX, relY, relZ, packedLight, phase2));

            // Pass 2: Emissive molten layer (visor slit, ash core, pauldron fissures, sword fuller wave)
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) ->
                            submitEmissivePass(
                                    pose,
                                    vc,
                                    finalSkeleton,
                                    relX,
                                    relY,
                                    relZ,
                                    emissiveBoost,
                                    ignitionWave,
                                    phase2,
                                    frameNowMs));

            // Pass 3: Ground Fissure Decals
            if (!finalFissures.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                        (pose, vc) ->
                                submitFissures(pose, vc, finalFissures, camX, camY, camZ, nowMs, false));
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                        (pose, vc) ->
                                submitFissures(pose, vc, finalFissures, camX, camY, camZ, nowMs, true));
            }

            // Pass 4b: 3D Shockwave Rings (slanted wall + ground glow band, both sides)
            if (!finalShockwaves.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                        (pose, vc) ->
                                submitShockwaveRings(pose, vc, finalShockwaves, camX, camY, camZ, frameNowMs, false));
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                        (pose, vc) ->
                                submitShockwaveRings(pose, vc, finalShockwaves, camX, camY, camZ, frameNowMs, true));
            }

            // Pass 5: Flying 3D Basalt Rock Debris
            if (!finalDebris.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                        (pose, vc) ->
                                submitDebris(pose, vc, finalDebris, camX, camY, camZ, packedLight, false));
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                        (pose, vc) ->
                                submitDebris(pose, vc, finalDebris, camX, camY, camZ, FULLBRIGHT_LIGHT, true));
            }

            // Pass 6 (last): 3D Greatsword Slash Ribbon (translucent edge +
            // incandescent eyes core). Submitted after fissures/shockwaves/
            // debris so the hero arc's core always blends on top of the other
            // translucent boss FX instead of being veiled by them.
            if (!finalRibbons.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                        (pose, vc) ->
                                submitSlashRibbons(pose, vc, finalRibbons, camX, camY, camZ, false));
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                        (pose, vc) ->
                                submitSlashRibbons(pose, vc, finalRibbons, camX, camY, camZ, true));
            }

            // Pass 7: Phase-2 molten blade flame tongues + rising ember sparks.
            // Procedural camera-facing billboard quads sampling the alpha-feathered
            // UV_FLAME_WISP / UV_EMBER_SPARK tiles; zero quads within 1.5m
            // of the camera and none near the helm visor.
            if (phase2 && (ignitionWave > 0.05f || sample.phase() >= 2)) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                        (pose, vc) ->
                                submitMoltenEmbersAndFlames(
                                        pose,
                                        vc,
                                        finalSkeleton,
                                        relX,
                                        relY,
                                        relZ,
                                        bladeGuardRel,
                                        bladeTipRel,
                                        ignitionWave,
                                        sample.phase() >= 2,
                                        frameNowMs,
                                        finalReduceMotion));
            }
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("AshvaldBossRenderer failed", t);
            }
        }
    }

    private static void submitArmorPass(
            PoseStack.Pose pose,
            VertexConsumer vc,
            EvaluatedSkeleton skeleton,
            double relX,
            double relY,
            double relZ,
            int packedLight,
            boolean phase2) {
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        for (BoneId boneId : BoneId.values()) {
            BoneMesh mesh = meshes.get(boneId);
            if (mesh == null || mesh.armorQuads().isEmpty()) {
                continue;
            }
            Mat4f mat = skeleton.matrix(boneId);
            for (Quad q : mesh.armorQuads()) {
                emitTransformedQuad(
                        pose, vc, mat, q, relX, relY, relZ, q.argb(), packedLight, true, phase2);
            }
        }
    }

    /**
     * Pseudo-PBR shading with zero custom GLSL (Vanilla / Sodium / Iris safe):
     * cold key light from above-front, underside bounce (cool silver in phase 1,
     * fierce molten-orange uplight in phase 2), and a Fresnel rim light
     * ({@code rim = pow(1 - abs(dot(n, viewDir)), 2.6)}) so the black-iron
     * silhouette stays readable against dark skies.
     */
    private static int applyPseudoPbr(int argb, Vec3f n, Vec3f viewDir, boolean phase2) {
        if (n.length() < 1e-6f || viewDir.length() < 1e-6f) {
            return argb;
        }
        float diff = Math.max(0.0f, n.x() * KEY_LIGHT_DIR.x() + n.y() * KEY_LIGHT_DIR.y() + n.z() * KEY_LIGHT_DIR.z());
        // B-209 班2b (extends P2-4b): 0.58 (phase 1) / 0.72 (phase 2) floor +
        // 0.54 * diff keeps the heavy black iron while lifting phase-2
        // helm/chest faces out of the dark crush at 9m in 04.
        float shade = (phase2 ? 0.72f : 0.58f) + 0.54f * diff;

        float downFacing = Math.clamp(-n.y(), 0.0f, 1.0f);
        float bounceR;
        float bounceG;
        float bounceB;
        float bounceAmt;
        if (phase2) {
            bounceR = 1.0f;
            bounceG = 0.38f;
            bounceB = 0.08f;
            bounceAmt = 0.55f * (float) Math.pow(downFacing, 1.4);
        } else {
            bounceR = 0.36f;
            bounceG = 0.39f;
            bounceB = 0.45f;
            bounceAmt = 0.14f * downFacing;
        }

        float ndv = Math.abs(n.x() * viewDir.x() + n.y() * viewDir.y() + n.z() * viewDir.z());
        float rim = (float) Math.pow(Math.clamp(1.0f - ndv, 0.0f, 1.0f), 2.6);
        float rimR;
        float rimG;
        float rimB;
        float rimAmt;
        if (phase2) {
            rimR = 1.0f;
            rimG = 0.58f;
            rimB = 0.24f;
            rimAmt = 0.90f * rim;
        } else {
            rimR = 0.58f;
            rimG = 0.64f;
            rimB = 0.74f;
            rimAmt = 0.44f * rim;
        }

        int a = (argb >>> 24) & 0xFF;
        float r = ((argb >>> 16) & 0xFF) / 255.0f * shade;
        float g = ((argb >>> 8) & 0xFF) / 255.0f * shade;
        float b = (argb & 0xFF) / 255.0f * shade;
        if (phase2) {
            // Warm ambient multiplier: deep-crimson sky / molten-iron environment
            // so the base albedo stops floating cold blue-grey against phase 2.
            r *= 1.12f;
            g *= 0.94f;
            b *= 0.84f;
        }
        r += bounceR * bounceAmt + rimR * rimAmt;
        g += bounceG * bounceAmt + rimG * rimAmt;
        b += bounceB * bounceAmt + rimB * rimAmt;
        int ri = Math.clamp(Math.round(Math.clamp(r, 0.0f, 1.0f) * 255.0f), 0, 255);
        int gi = Math.clamp(Math.round(Math.clamp(g, 0.0f, 1.0f) * 255.0f), 0, 255);
        int bi = Math.clamp(Math.round(Math.clamp(b, 0.0f, 1.0f) * 255.0f), 0, 255);
        return (a << 24) | (ri << 16) | (gi << 8) | bi;
    }

    private static void submitEmissivePass(
            PoseStack.Pose pose,
            VertexConsumer vc,
            EvaluatedSkeleton skeleton,
            double relX,
            double relY,
            double relZ,
            float emissiveBoost,
            float ignitionWave,
            boolean phase2,
            long nowMs) {
        // RenderTypes.eyes is TRANSLUCENT (not additive) with depthWrite off, and the
        // emissive texture is alpha=0 on non-emissive pixels. Glow strength must
        // therefore be modulated through the vertex ALPHA channel with RGB kept
        // bright (the old code pinned a=255 and dimmed RGB, painting black veils
        // over the armor). intensity < 0.03f quads are skipped entirely.
        float boost = Math.clamp(emissiveBoost, 0.0f, 1.0f);
        float headPulse = 0.95f + 0.05f * (float) Math.sin(nowMs * 0.007);
        float corePulse =
                Math.clamp(
                        0.865f
                                + 0.085f * (float) Math.sin(nowMs * 0.0053 + 1.3)
                                + 0.02f * (float) Math.sin(nowMs * 0.0113 + 0.4),
                        0.0f,
                        1.0f);
        int tintR = 255;
        int tintG = phase2 ? 245 : 220;
        int tintB = phase2 ? 225 : 185;
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        for (BoneId boneId : BoneId.values()) {
            BoneMesh mesh = meshes.get(boneId);
            if (mesh == null || mesh.emissiveQuads().isEmpty()) {
                continue;
            }
            Mat4f mat = skeleton.matrix(boneId);
            for (Quad q : mesh.emissiveQuads()) {
                float intensity;
                if (q.bladeSpanT() >= 0.0f) {
                    if (phase2) {
                        // Molten-iron wave runs hilt (0.0) -> tip (1.0) along
                        // ignitionWave; a white-hot spike rides the wave front.
                        float waveEdge = ignitionWave * 1.18f;
                        float localWave = Math.clamp((waveEdge - q.bladeSpanT()) / 0.20f, 0.0f, 1.0f);
                        float spike =
                                Math.clamp(1.0f - Math.abs(q.bladeSpanT() - waveEdge) / 0.12f, 0.0f, 1.0f);
                        intensity =
                                Math.clamp(
                                        0.22f + 0.78f * localWave + spike * 0.25f + boost * 0.10f,
                                        0.0f,
                                        1.0f);
                    } else {
                        // Idle smolder 0.28 -> attack flash 0.85 via emissiveBoost
                        intensity = Math.clamp(0.28f + boost * 0.57f, 0.0f, 0.85f);
                    }
                } else {
                    intensity =
                            switch (boneId) {
                                case HEAD -> phase2 ? 1.0f : Math.clamp(headPulse + boost * 0.05f, 0.0f, 1.0f);
                                case SPINE_UPPER ->
                                        phase2 ? 1.0f : Math.clamp(corePulse + boost * 0.05f, 0.0f, 1.0f);
                                case L_SHOULDER, R_SHOULDER -> phase2 ? 0.92f : 0.25f;
                                case PELVIS, CAPE_0, CAPE_1, CAPE_2, CAPE_3 -> phase2 ? 0.95f : 0.40f;
                                default ->
                                        phase2
                                                ? Math.clamp(0.75f + boost * 0.25f, 0.0f, 1.0f)
                                                : Math.clamp(0.45f + boost * 0.30f, 0.0f, 1.0f);
                            };
                }
                if (intensity < 0.03f) {
                    continue;
                }
                int a = Math.clamp(Math.round(intensity * 255.0f), 0, 255);
                int tint = (a << 24) | (tintR << 16) | (tintG << 8) | tintB;
                emitTransformedQuad(pose, vc, mat, q, relX, relY, relZ, tint, FULLBRIGHT_LIGHT);
            }
        }
    }

    private static void submitSlashRibbons(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<TrailQuad> quads,
            double camX,
            double camY,
            double camZ,
            boolean corePass) {
        UvRect uv = AshvaldTextures.UV_SLASH_TRAIL;
        int drawn = 0;
        for (int i = 0; i < quads.size(); i++) {
            TrailQuad q = quads.get(i);
            int argb = corePass ? q.coreArgb() : q.edgeArgb();
            // Per-vertex alpha: vertices shared with a neighbouring quad take
            // the average of both alphas so no band step (or dark radial seam)
            // appears between segments. The oldest tail (i == 0) falls to 0;
            // the newest head (last quad) keeps q.alpha() in full so the arc
            // meets the blade edge seamlessly (no 0.70 drop).
            float aOld =
                    i == 0
                            ? 0.0f
                            : (quads.get(i - 1).u1() > q.u0() - 0.02f
                                    ? 0.5f * (quads.get(i - 1).alpha() + q.alpha())
                                    : q.alpha() * 0.75f);
            float aNew =
                    i == quads.size() - 1
                            ? q.alpha()
                            : (Math.abs(quads.get(i + 1).u0() - q.u1()) < 0.02f
                                    ? 0.5f * (q.alpha() + quads.get(i + 1).alpha())
                                    : q.alpha());
            int aOldInt =
                    corePass
                            ? Math.clamp(Math.round(aOld * 255.0f), 0, 255)
                            : Math.clamp(Math.round(aOld * 110.0f), 0, 255);
            int aNewInt =
                    corePass
                            ? Math.clamp(Math.round(aNew * 255.0f), 0, 255)
                            : Math.clamp(Math.round(aNew * 110.0f), 0, 255);
            if (Math.max(aOldInt, aNewInt) <= 2) {
                continue;
            }
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;

            float b0x = (float) (q.b0().x() - camX);
            float b0y = (float) (q.b0().y() - camY);
            float b0z = (float) (q.b0().z() - camZ);
            float t0x = (float) (q.t0().x() - camX);
            float t0y = (float) (q.t0().y() - camY);
            float t0z = (float) (q.t0().z() - camZ);
            float t1x = (float) (q.t1().x() - camX);
            float t1y = (float) (q.t1().y() - camY);
            float t1z = (float) (q.t1().z() - camZ);
            float b1x = (float) (q.b1().x() - camX);
            float b1y = (float) (q.b1().y() - camY);
            float b1z = (float) (q.b1().z() - camZ);

            // B-209 班B: the entityTranslucent back pass (!corePass) sits
            // 0.03 behind the eyes core pass along each vertex's view ray, so
            // the coplanar pair never z-fights and the dark backing can never
            // veil the core. Radial scaling by the identical formula keeps
            // shared vertices coincident (adjacent quads stay watertight);
            // corePass keeps the shared vertices at zero offset.
            if (!corePass) {
                float len = (float) Math.sqrt(b0x * b0x + b0y * b0y + b0z * b0z);
                float s = len > 0.25f ? (1.0f + 0.03f / len) : 1.0f;
                b0x *= s;
                b0y *= s;
                b0z *= s;
                len = (float) Math.sqrt(t0x * t0x + t0y * t0y + t0z * t0z);
                s = len > 0.25f ? (1.0f + 0.03f / len) : 1.0f;
                t0x *= s;
                t0y *= s;
                t0z *= s;
                len = (float) Math.sqrt(t1x * t1x + t1y * t1y + t1z * t1z);
                s = len > 0.25f ? (1.0f + 0.03f / len) : 1.0f;
                t1x *= s;
                t1y *= s;
                t1z *= s;
                len = (float) Math.sqrt(b1x * b1x + b1y * b1y + b1z * b1z);
                s = len > 0.25f ? (1.0f + 0.03f / len) : 1.0f;
                b1x *= s;
                b1y *= s;
                b1z *= s;
            }

            // Texture axes (see AshvaldTextures.sampleSlashTrail): U runs along
            // the blade (0 = guard, 1 = tip side) and V along the swing
            // (0 = leading/newest edge, 1 = trailing/oldest tail). The old code
            // fed swing progress into U and blade fraction into V, so the
            // white-hot core band (low V) only ever lit the guard end while the
            // tip half of every quad sampled fully transparent texels — the arc
            // looked invisible from most angles.
            float uBase = uv.u0();
            float uTip = uv.u1();
            float vOld = uv.lerpV(1.0f - q.u0());
            float vNew = uv.lerpV(1.0f - q.u1());

            // P1-1: one camera-facing face at the exact shared vertices (zero
            // offset, no second face). The old per-quad +-normal offset split
            // neighbouring edges on the curved arc, and the double TRANSLUCENT
            // emission painted bright radial ribs (the wire-frame fan in 03).
            // Both passes share this winding; the camera is the origin of this
            // camera-relative space, so -c points from the quad centre to it.
            // Degenerate guard: a parked tip (tipDist ~ 0) or a sliver whose
            // stable normal collapses can only render as a needle/pinched quad.
            float tipDx = t1x - t0x;
            float tipDy = t1y - t0y;
            float tipDz = t1z - t0z;
            float tipDist = (float) Math.sqrt(tipDx * tipDx + tipDy * tipDy + tipDz * tipDz);
            if (tipDist < 0.02f) {
                continue;
            }
            float cx = 0.25f * (b0x + t0x + t1x + b1x);
            float cy = 0.25f * (b0y + t0y + t1y + b1y);
            float cz = 0.25f * (b0z + t0z + t1z + b1z);
            float e1x = t0x - b0x;
            float e1y = t0y - b0y;
            float e1z = t0z - b0z;
            // Stable sweep tangent: mean outer+inner edge. The old e2 = b1-b0 is
            // tiny/noisy at the pinched inner hub (guard barely moves while the
            // tip sweeps), so e1 x e2 pointed in random jitter directions and
            // faceDot flipped quad-by-quad, tearing the curved ribbon into
            // slivers. The mean tangent is always ~0.4-1.0m and smooth.
            float e2x = tipDx + (b1x - b0x);
            float e2y = tipDy + (b1y - b0y);
            float e2z = tipDz + (b1z - b0z);
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float faceDot = nx * (-cx) + ny * (-cy) + nz * (-cz);
            float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nLen < 1e-4f) {
                continue;
            }
            drawn++;
            float fnx;
            float fny;
            float fnz;
            if (nLen < 1e-6f) {
                fnx = 0.0f;
                fny = 1.0f;
                fnz = 0.0f;
            } else {
                float invLen = 1.0f / nLen;
                fnx = nx * invLen;
                fny = ny * invLen;
                fnz = nz * invLen;
            }
            if (faceDot >= 0.0f) {
                emitRawVertex(pose, vc, b0x, b0y, b0z, r, g, b, aOldInt, uBase, vOld, fnx, fny, fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, t0x, t0y, t0z, r, g, b, aOldInt, uTip, vOld, fnx, fny, fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, t1x, t1y, t1z, r, g, b, aNewInt, uTip, vNew, fnx, fny, fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, b1x, b1y, b1z, r, g, b, aNewInt, uBase, vNew, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            } else {
                emitRawVertex(pose, vc, b0x, b0y, b0z, r, g, b, aOldInt, uBase, vOld, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, b1x, b1y, b1z, r, g, b, aNewInt, uBase, vNew, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, t1x, t1y, t1z, r, g, b, aNewInt, uTip, vNew, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
                emitRawVertex(pose, vc, t0x, t0y, t0z, r, g, b, aOldInt, uTip, vOld, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            }
        }
        if (corePass) {
            // Record what this frame actually drew (core pass is canonical;
            // the edge pass above it is submitted in the same frame).
            lastTrailQuadCount = drawn;
        }
    }

    /**
     * Pass 7: procedural 3D phase-2 molten blade flames + rising embers. All
     * geometry is camera-facing rectangular billboard quads sampling the
     * alpha-feathered {@link AshvaldTextures#UV_FLAME_WISP} /
     * {@link AshvaldTextures#UV_EMBER_SPARK} tiles (organic wispy silhouettes
     * with zero-alpha margins, never straight-edged fins or square sprites),
     * computed from deterministic phase math with zero allocation.
     * Guarantees: no quad vertex within 1.5m of the camera, no quad near the
     * helm visor (0.55m head exclusion). {@code guardRel}/{@code tipRel} and the
     * {@code rel*} offsets are camera-relative (camera at origin).
     */
    private static void submitMoltenEmbersAndFlames(
            PoseStack.Pose pose,
            VertexConsumer vc,
            EvaluatedSkeleton skeleton,
            double relX,
            double relY,
            double relZ,
            Vec3f guardRel,
            Vec3f tipRel,
            float ignitionWave,
            boolean phase2Active,
            long nowMs,
            boolean reduceMotion) {
        UvRect flameUv = AshvaldTextures.UV_FLAME_WISP;
        UvRect emberUv = AshvaldTextures.UV_EMBER_SPARK;
        Vec3f headLocal = skeleton.position(BoneId.HEAD);
        float headX = headLocal == null ? 1.0e3f : (float) relX + headLocal.x();
        float headY = headLocal == null ? 1.0e3f : (float) relY + headLocal.y();
        float headZ = headLocal == null ? 1.0e3f : (float) relZ + headLocal.z();
        float wave = phase2Active ? 1.0f : Math.clamp(ignitionWave, 0.0f, 1.0f);
        float bladeDx = tipRel.x() - guardRel.x();
        float bladeDy = tipRel.y() - guardRel.y();
        float bladeDz = tipRel.z() - guardRel.z();
        float bladeLen = (float) Math.sqrt(bladeDx * bladeDx + bladeDy * bladeDy + bladeDz * bladeDz);
        if (bladeLen < 1e-4f) {
            return;
        }
        float sizeScale = reduceMotion ? 0.62f : 1.0f;
        double now = (double) Math.floorMod(nowMs, 3_600_000L);

        // Blade frame: unit blade direction plus two perpendiculars. Flames cycle through
        // +perp1 / -perp1 / +perp2 / -perp2 / fuller-centre offsets so the fire wraps the
        // blade and reads from both the front and the back instead of one flat fin row.
        float bdx = bladeDx / bladeLen;
        float bdy = bladeDy / bladeLen;
        float bdz = bladeDz / bladeLen;
        float refX = Math.abs(bdy) > 0.9f ? 1.0f : 0.0f;
        float refY = Math.abs(bdy) > 0.9f ? 0.0f : 1.0f;
        float refZ = 0.0f;
        float p1x = bdy * refZ - bdz * refY;
        float p1y = bdz * refX - bdx * refZ;
        float p1z = bdx * refY - bdy * refX;
        float p1Len = (float) Math.sqrt(p1x * p1x + p1y * p1y + p1z * p1z);
        if (p1Len < 1e-4f) {
            p1x = 1.0f;
            p1y = 0.0f;
            p1z = 0.0f;
            p1Len = 1.0f;
        }
        p1x /= p1Len;
        p1y /= p1Len;
        p1z /= p1Len;
        float p2x = p1y * bdz - p1z * bdy;
        float p2y = p1z * bdx - p1x * bdz;
        float p2z = p1x * bdy - p1y * bdx;

        // 20 overlapping alpha-feathered flame-wisp billboard cards at jittered spans
        // along the blade (bt 0.06..0.94): height 0.24..0.58m, half-width 0.14..0.28m,
        // bases anchored right onto the blade edge/fuller. Spans, heights, widths and
        // flips are hash-jittered - never uniform spacing or identical height.
        int flames = 20;
        for (int i = 0; i < flames; i++) {
            float span = flames == 1 ? 0.0f : (float) i / (float) (flames - 1);
            float jitter = (hash01(i, 101) - 0.5f) * (0.88f / (float) (flames - 1));
            float btSpan = Math.clamp(0.06f + span * 0.88f + jitter, 0.06f, 0.94f);
            float bt = btSpan * wave;
            float flick =
                    Math.clamp(
                            0.82f
                                    + 0.12f * (float) Math.sin(now * 0.013 + (double) i * 1.71)
                                    + 0.08f * (float) Math.sin(now * 0.029 + (double) i * 2.93),
                            0.72f,
                            1.08f);
            float len =
                    (0.24f + 0.34f * hash01(i, 211)) * flick * sizeScale * (0.55f + 0.45f * wave);
            float halfW = (0.14f + 0.14f * hash01(i, 223)) * sizeScale;
            // Alternate cutting-edge sides via both blade perpendiculars; mode 4 = fuller centre.
            int mode = i % 5;
            float perpOff = (0.02f + 0.04f * hash01(i, 239)) * sizeScale;
            float offX = 0.0f;
            float offY = 0.0f;
            float offZ = 0.0f;
            if (mode == 0) {
                offX = p1x * perpOff;
                offY = p1y * perpOff;
                offZ = p1z * perpOff;
            } else if (mode == 1) {
                offX = -p1x * perpOff;
                offY = -p1y * perpOff;
                offZ = -p1z * perpOff;
            } else if (mode == 2) {
                offX = p2x * perpOff;
                offY = p2y * perpOff;
                offZ = p2z * perpOff;
            } else if (mode == 3) {
                offX = -p2x * perpOff;
                offY = -p2y * perpOff;
                offZ = -p2z * perpOff;
            }
            float ax = guardRel.x() + bladeDx * bt + offX;
            float ay = guardRel.y() + bladeDy * bt + offY;
            float az = guardRel.z() + bladeDz * bt + offZ;
            // Flame direction: up plus sway plus a slight backward lean along the blade
            // (toward the guard), so the wisps lick upward and trail back over the fuller.
            float leanBlade = 0.08f + 0.14f * hash01(i, 251);
            float swayA = (float) Math.sin(now * 0.009 + (double) i * 2.37);
            float swayB = (float) Math.cos(now * 0.0073 + (double) i * 1.93);
            float dxn = swayA * 0.18f - bdx * leanBlade;
            float dyn = 1.0f - bdy * leanBlade;
            float dzn = swayB * 0.18f - bdz * leanBlade;
            float dLen = (float) Math.sqrt(dxn * dxn + dyn * dyn + dzn * dzn);
            if (dLen < 1e-5f) {
                continue;
            }
            float dx = dxn / dLen;
            float dy = dyn / dLen;
            float dz = dzn / dLen;
            float vLen = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            if (vLen < 1e-4f) {
                continue;
            }
            float vx = ax / vLen;
            float vy = ay / vLen;
            float vz = az / vLen;
            float rx = dy * vz - dz * vy;
            float ry = dz * vx - dx * vz;
            float rz = dx * vy - dy * vx;
            float rLen = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
            if (rLen < 1e-4f) {
                rx = dy;
                ry = -dx;
                rz = 0.0f;
                rLen = (float) Math.sqrt(rx * rx + ry * ry);
                if (rLen < 1e-4f) {
                    continue;
                }
            }
            rx /= rLen;
            ry /= rLen;
            rz /= rLen;
            // Rectangular billboard card: base centre sunk slightly into the blade
            // (anchored on the edge/fuller), top centre one flame-height along D.
            // (rx,ry,rz) is D x V, the camera-facing billboard right axis.
            float bcx = ax - dx * len * 0.08f;
            float bcy = ay - dy * len * 0.08f;
            float bcz = az - dz * len * 0.08f;
            float tcx = bcx + dx * len;
            float tcy = bcy + dy * len;
            float tcz = bcz + dz * len;
            float blx = bcx - rx * halfW;
            float bly = bcy - ry * halfW;
            float blz = bcz - rz * halfW;
            float brx = bcx + rx * halfW;
            float bry = bcy + ry * halfW;
            float brz = bcz + rz * halfW;
            float trx = tcx + rx * halfW;
            float try_ = tcy + ry * halfW;
            float trz = tcz + rz * halfW;
            float tlx = tcx - rx * halfW;
            float tly = tcy - ry * halfW;
            float tlz = tcz - rz * halfW;
            if (nearCameraOrHead(blx, bly, blz, headX, headY, headZ)
                    || nearCameraOrHead(brx, bry, brz, headX, headY, headZ)
                    || nearCameraOrHead(trx, try_, trz, headX, headY, headZ)
                    || nearCameraOrHead(tlx, tly, tlz, headX, headY, headZ)) {
                continue;
            }
            boolean brightTint = hash01(i, 257) < 0.5f;
            int tintR = 255;
            int tintG = brightTint ? 235 : 185;
            int tintB = brightTint ? 195 : 115;
            int flameAlpha =
                    Math.clamp(
                            Math.round((155.0f + 70.0f * hash01(i, 263)) * (0.65f + 0.35f * wave)),
                            0,
                            255);
            emitFacingBillboardQuad(
                    pose, vc, flameUv, (i & 1) != 0,
                    blx, bly, blz, brx, bry, brz, trx, try_, trz, tlx, tly, tlz,
                    tintR, tintG, tintB, flameAlpha);
        }

        // Rising incandescent embers around chest furnace, shoulders, and blade.
        Vec3f chestLocal = skeleton.position(BoneId.SPINE_UPPER);
        Vec3f shoulderL = skeleton.position(BoneId.L_SHOULDER);
        Vec3f shoulderR = skeleton.position(BoneId.R_SHOULDER);
        int embers = reduceMotion ? 18 : 30;
        for (int j = 0; j < embers; j++) {
            float seed = hash01(j, 31);
            float ax;
            float ay;
            float az;
            int kind = j % 3;
            Vec3f anchorBase = kind == 0 ? chestLocal : (kind == 1 ? (j % 2 == 0 ? shoulderL : shoulderR) : null);
            if (anchorBase != null) {
                ax = (float) relX + anchorBase.x() + (hash01(j, 37) - 0.5f) * 0.35f;
                ay = (float) relY + anchorBase.y() + (hash01(j, 39) - 0.5f) * 0.25f;
                az = (float) relZ + anchorBase.z() + (hash01(j, 43) - 0.5f) * 0.35f;
            } else {
                float bt = hash01(j, 41) * wave;
                ax = guardRel.x() + bladeDx * bt;
                ay = guardRel.y() + bladeDy * bt;
                az = guardRel.z() + bladeDz * bt;
            }
            double speed = 0.00022 + 0.00018 * (double) hash01(j, 53);
            double cycRaw = now * speed + (double) seed;
            float cycle = (float) (cycRaw - Math.floor(cycRaw));
            float fade = (float) Math.sin(Math.PI * cycle);
            if (fade <= 0.03f) {
                continue;
            }
            float drift = reduceMotion ? 0.5f : 1.0f;
            float px = ax + 0.09f * drift * (float) Math.sin(now * 0.0021f + j * 2.1f);
            float py = ay + cycle * (0.8f + 0.9f * hash01(j, 59)) * (reduceMotion ? 0.7f : 1.0f);
            float pz = az + 0.09f * drift * (float) Math.cos(now * 0.0017f + j * 1.6f);
            float vLen = (float) Math.sqrt(px * px + py * py + pz * pz);
            if (vLen < 1e-4f) {
                continue;
            }
            float vx = px / vLen;
            float vy = py / vLen;
            float vz = pz / vLen;
            // Billboard right = up(0,1,0) x V; billboard up = V x right.
            float rx = vz;
            float ry = 0.0f;
            float rz = -vx;
            float rLen = rx * rx + rz * rz;
            if (rLen < 1e-8f) {
                rx = 1.0f;
                ry = 0.0f;
                rz = 0.0f;
                rLen = 1.0f;
            } else {
                rLen = (float) Math.sqrt(rLen);
                rx /= rLen;
                rz /= rLen;
            }
            float ux = vy * rz - vz * ry;
            float uy = vz * rx - vx * rz;
            float uz = vx * ry - vy * rx;
            float halfSz = (0.028f + 0.034f * hash01(j, 61)) * sizeScale;
            float blx = px - rx * halfSz - ux * halfSz;
            float bly = py - ry * halfSz - uy * halfSz;
            float blz = pz - rz * halfSz - uz * halfSz;
            float brx = px + rx * halfSz - ux * halfSz;
            float bry = py + ry * halfSz - uy * halfSz;
            float brz = pz + rz * halfSz - uz * halfSz;
            float trx = px + rx * halfSz + ux * halfSz;
            float try_ = py + ry * halfSz + uy * halfSz;
            float trz = pz + rz * halfSz + uz * halfSz;
            float tlx = px - rx * halfSz + ux * halfSz;
            float tly = py - ry * halfSz + uy * halfSz;
            float tlz = pz - rz * halfSz + uz * halfSz;
            if (nearCameraOrHead(blx, bly, blz, headX, headY, headZ)
                    || nearCameraOrHead(brx, bry, brz, headX, headY, headZ)
                    || nearCameraOrHead(trx, try_, trz, headX, headY, headZ)
                    || nearCameraOrHead(tlx, tly, tlz, headX, headY, headZ)) {
                continue;
            }
            float tintT = hash01(j, 67);
            int emberG = Math.clamp(Math.round(170.0f + 55.0f * tintT), 0, 255);
            int emberB = Math.clamp(Math.round(80.0f + 90.0f * tintT), 0, 255);
            int emberAlpha = Math.clamp(Math.round(235.0f * fade), 0, 255);
            emitFacingBillboardQuad(
                    pose, vc, emberUv, (j & 1) != 0,
                    blx, bly, blz, brx, bry, brz, trx, try_, trz, tlx, tly, tlz,
                    255, emberG, emberB, emberAlpha);
        }
    }

    /** True when a camera-relative vertex is within 1.5m of the camera or 0.55m of the head. */
    private static boolean nearCameraOrHead(
            float x, float y, float z, float headX, float headY, float headZ) {
        if (x * x + y * y + z * z < 2.25f) {
            return true;
        }
        float dx = x - headX;
        float dy = y - headY;
        float dz = z - headZ;
        return dx * dx + dy * dy + dz * dz < 0.3025f;
    }

    /** Deterministic [0,1) hash for procedural VFX phase math (zero allocation). */
    private static float hash01(int i, int salt) {
        int h = (i + 1) * 374761393 + salt * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / 16777216.0f;
    }

    /**
     * Emits one rectangular camera-facing billboard quad (perimeter order
     * bottom-left, bottom-right, top-right, top-left) mapping the full
     * {@code uv} rect: {@code v = 1} at the bottom base corners, {@code v = 0}
     * at the top tip corners, and either {@code u0..u1} or (when
     * {@code flipU}) {@code u1..u0} horizontally. Winding flips toward the
     * camera at the origin of camera-relative space ({@code faceDot >= 0}) so
     * back-face culling never drops it.
     */
    private static void emitFacingBillboardQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            UvRect uv,
            boolean flipU,
            float blx,
            float bly,
            float blz,
            float brx,
            float bry,
            float brz,
            float trx,
            float try_,
            float trz,
            float tlx,
            float tly,
            float tlz,
            int r,
            int g,
            int b,
            int alpha) {
        float e1x = brx - blx;
        float e1y = bry - bly;
        float e1z = brz - blz;
        float e2x = trx - blx;
        float e2y = try_ - bly;
        float e2z = trz - blz;
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float cx = 0.25f * (blx + brx + trx + tlx);
        float cy = 0.25f * (bly + bry + try_ + tly);
        float cz = 0.25f * (blz + brz + trz + tlz);
        float faceDot = nx * (-cx) + ny * (-cy) + nz * (-cz);
        float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        float fnx = 0.0f;
        float fny = 1.0f;
        float fnz = 0.0f;
        if (nLen > 1e-6f) {
            float inv = 1.0f / nLen;
            fnx = nx * inv;
            fny = ny * inv;
            fnz = nz * inv;
        }
        float uLeft = flipU ? uv.u1() : uv.u0();
        float uRight = flipU ? uv.u0() : uv.u1();
        if (faceDot >= 0.0f) {
            emitRawVertex(pose, vc, blx, bly, blz, r, g, b, alpha, uLeft, uv.v1(), fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, brx, bry, brz, r, g, b, alpha, uRight, uv.v1(), fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, trx, try_, trz, r, g, b, alpha, uRight, uv.v0(), fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, tlx, tly, tlz, r, g, b, alpha, uLeft, uv.v0(), fnx, fny, fnz, FULLBRIGHT_LIGHT);
        } else {
            emitRawVertex(pose, vc, blx, bly, blz, r, g, b, alpha, uLeft, uv.v1(), -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, tlx, tly, tlz, r, g, b, alpha, uLeft, uv.v0(), -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, trx, try_, trz, r, g, b, alpha, uRight, uv.v0(), -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, brx, bry, brz, r, g, b, alpha, uRight, uv.v1(), -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
        }
    }

    private static void submitFissures(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<GroundFissure> fissures,
            double camX,
            double camY,
            double camZ,
            long nowMs,
            boolean emissivePass) {
        UvRect uv = AshvaldTextures.UV_FISSURE_DECAL;
        for (GroundFissure f : fissures) {
            float alpha = f.alphaAt(nowMs);
            if (alpha <= 0.01f) {
                continue;
            }
            if (emissivePass && !f.molten()) {
                alpha *= 0.35f;
            }
            // Fade through alpha only; RGB stays bright (eyes is TRANSLUCENT, not
            // additive — dimming RGB with alpha would paint the fissure black).
            int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
            if (a < 3) {
                continue;
            }
            int rgbR = 255;
            int rgbG = emissivePass ? (f.molten() ? 214 : 160) : 255;
            int rgbB = emissivePass ? (f.molten() ? 150 : 90) : 255;

            float rad = (float) Math.toRadians(f.yawDeg());
            float sin = (float) Math.sin(rad);
            float cos = (float) Math.cos(rad);
            float hw = f.width() * 0.5f;
            float hl = f.length() * 0.5f;
            float cx = (float) (f.x() - camX);
            float cy = (float) (f.y() - camY) + (emissivePass ? 0.008f : 0.004f);
            float cz = (float) (f.z() - camZ);

            // Local corners (+/-hw, +/-hl) rotated around Y
            float x0 = cx + (-hw * cos - hl * sin);
            float z0 = cz + (-hw * sin + hl * cos);
            float x1 = cx + (hw * cos - hl * sin);
            float z1 = cz + (hw * sin + hl * cos);
            float x2 = cx + (hw * cos + hl * sin);
            float z2 = cz + (hw * sin - hl * cos);
            float x3 = cx + (-hw * cos + hl * sin);
            float z3 = cz + (-hw * sin - hl * cos);

            emitRawVertex(pose, vc, x0, cy, z0, rgbR, rgbG, rgbB, a, uv.u0(), uv.v0(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x3, cy, z3, rgbR, rgbG, rgbB, a, uv.u0(), uv.v1(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x2, cy, z2, rgbR, rgbG, rgbB, a, uv.u1(), uv.v1(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x1, cy, z1, rgbR, rgbG, rgbB, a, uv.u1(), uv.v0(), 0, 1, 0, FULLBRIGHT_LIGHT);

            // Reversed winding so the decal survives back-face culling from below
            emitRawVertex(pose, vc, x0, cy, z0, rgbR, rgbG, rgbB, a, uv.u0(), uv.v0(), 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x1, cy, z1, rgbR, rgbG, rgbB, a, uv.u1(), uv.v0(), 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x2, cy, z2, rgbR, rgbG, rgbB, a, uv.u1(), uv.v1(), 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x3, cy, z3, rgbR, rgbG, rgbB, a, uv.u0(), uv.v1(), 0, -1, 0, FULLBRIGHT_LIGHT);
        }
    }

    private static void submitShockwaveRings(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<ShockwaveRing> rings,
            double camX,
            double camY,
            double camZ,
            long nowMs,
            boolean corePass) {
        UvRect wallUv = AshvaldTextures.UV_SLASH_TRAIL;
        UvRect bandUv = AshvaldTextures.UV_FISSURE_DECAL;
        for (ShockwaveRing ring : rings) {
            float alpha = ring.alphaAt(nowMs);
            if (alpha <= 0.01f) {
                continue;
            }
            float radius = ring.radiusAt(nowMs);
            if (radius <= 0.01f) {
                continue;
            }
            float height = ring.heightAt(nowMs);
            int wallR;
            int wallG;
            int wallB;
            int wallA;
            int bandA;
            if (corePass) {
                wallR = 255;
                wallG = ring.molten() ? 232 : 220;
                wallB = ring.molten() ? 185 : 185;
                wallA = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
                bandA = Math.clamp(Math.round(alpha * 180.0f), 0, 255);
            } else {
                int edgeArgb =
                        ring.molten() ? AshvaldSlashTrailMath.PHASE2_EDGE_ARGB : AshvaldSlashTrailMath.PHASE1_EDGE_ARGB;
                wallR = (edgeArgb >>> 16) & 0xFF;
                wallG = (edgeArgb >>> 8) & 0xFF;
                wallB = edgeArgb & 0xFF;
                wallA = Math.clamp(Math.round(alpha * 200.0f), 0, 255);
                bandA = Math.clamp(Math.round(alpha * 140.0f), 0, 255);
            }
            if (wallA < 3) {
                continue;
            }

            float cx = (float) (ring.x() - camX);
            float groundY = (float) (ring.y() - camY) + 0.02f;
            float cz = (float) (ring.z() - camZ);
            float rTop = radius * 1.12f;
            float rInner = radius * 0.78f;
            float rOuterBand = radius * 1.02f;
            float topY = groundY + height;

            for (int i = 0; i < SHOCKWAVE_SEGMENTS; i++) {
                double a0 = (double) i / (double) SHOCKWAVE_SEGMENTS * Math.PI * 2.0;
                double a1 = (double) (i + 1) / (double) SHOCKWAVE_SEGMENTS * Math.PI * 2.0;
                float c0 = (float) Math.cos(a0);
                float s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1);
                float s1 = (float) Math.sin(a1);
                float cm = (float) Math.cos((a0 + a1) * 0.5);
                float sm = (float) Math.sin((a0 + a1) * 0.5);
                float invLen = 1.0f / (float) Math.sqrt(1.0 + 0.35 * 0.35);
                float nx = cm * invLen;
                float ny = 0.35f * invLen;
                float nz = sm * invLen;

                float segU0 = (float) i / (float) SHOCKWAVE_SEGMENTS;
                float segU1 = (float) (i + 1) / (float) SHOCKWAVE_SEGMENTS;

                // Slanted outer wall rising from the ground
                emitQuadBothSides(
                        pose,
                        vc,
                        cx + c0 * radius,
                        groundY,
                        cz + s0 * radius,
                        cx + c1 * radius,
                        groundY,
                        cz + s1 * radius,
                        cx + c1 * rTop,
                        topY,
                        cz + s1 * rTop,
                        cx + c0 * rTop,
                        topY,
                        cz + s0 * rTop,
                        wallR,
                        wallG,
                        wallB,
                        wallA,
                        wallUv.lerpU(segU0),
                        wallUv.v0(),
                        wallUv.lerpU(segU1),
                        wallUv.v1(),
                        nx,
                        ny,
                        nz,
                        FULLBRIGHT_LIGHT);

                // Flat glow band hugging the ground at the ring foot
                float bandY = groundY + 0.006f;
                emitQuadBothSides(
                        pose,
                        vc,
                        cx + c0 * rInner,
                        bandY,
                        cz + s0 * rInner,
                        cx + c1 * rInner,
                        bandY,
                        cz + s1 * rInner,
                        cx + c1 * rOuterBand,
                        bandY,
                        cz + s1 * rOuterBand,
                        cx + c0 * rOuterBand,
                        bandY,
                        cz + s0 * rOuterBand,
                        wallR,
                        wallG,
                        wallB,
                        bandA,
                        bandUv.lerpU(segU0),
                        bandUv.v0(),
                        bandUv.lerpU(segU1),
                        bandUv.v1(),
                        0.0f,
                        1.0f,
                        0.0f,
                        FULLBRIGHT_LIGHT);
            }
        }
    }

    /** Emits a quad with both windings (and negated normal) so it survives back-face culling. */
    private static void emitQuadBothSides(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x0,
            float y0,
            float z0,
            float x1,
            float y1,
            float z1,
            float x2,
            float y2,
            float z2,
            float x3,
            float y3,
            float z3,
            int r,
            int g,
            int b,
            int a,
            float u0,
            float v0,
            float u1,
            float v1,
            float nx,
            float ny,
            float nz,
            int packedLight) {
        emitRawVertex(pose, vc, x0, y0, z0, r, g, b, a, u0, v0, nx, ny, nz, packedLight);
        emitRawVertex(pose, vc, x1, y1, z1, r, g, b, a, u1, v0, nx, ny, nz, packedLight);
        emitRawVertex(pose, vc, x2, y2, z2, r, g, b, a, u1, v1, nx, ny, nz, packedLight);
        emitRawVertex(pose, vc, x3, y3, z3, r, g, b, a, u0, v1, nx, ny, nz, packedLight);

        emitRawVertex(pose, vc, x0, y0, z0, r, g, b, a, u0, v0, -nx, -ny, -nz, packedLight);
        emitRawVertex(pose, vc, x3, y3, z3, r, g, b, a, u0, v1, -nx, -ny, -nz, packedLight);
        emitRawVertex(pose, vc, x2, y2, z2, r, g, b, a, u1, v1, -nx, -ny, -nz, packedLight);
        emitRawVertex(pose, vc, x1, y1, z1, r, g, b, a, u1, v0, -nx, -ny, -nz, packedLight);
    }

    private static void submitDebris(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<RockDebris> debrisList,
            double camX,
            double camY,
            double camZ,
            int packedLight,
            boolean emissivePass) {
        List<Quad> rockMesh = AshvaldMeshGeometry.rockDebrisMesh();
        for (RockDebris d : debrisList) {
            if (emissivePass && !d.moltenEdge()) {
                continue;
            }
            if (d.alpha() <= 0.02f) {
                continue;
            }
            Mat4f rotMat =
                    Mat4f.fromTranslationEulerYXZ(
                            0.0f, 0.0f, 0.0f, d.rotXRad(), d.rotYRad(), d.rotZRad());
            float s = d.scale();
            double rx = d.x() - camX;
            double ry = d.y() - camY;
            double rz = d.z() - camZ;
            // Fade through alpha only; emissive RGB stays bright white-gold.
            int alpha255 = Math.clamp(Math.round(d.alpha() * 255.0f), 0, 255);
            int tint =
                    emissivePass
                            ? ((alpha255 << 24) | (255 << 16) | (232 << 8) | 200)
                            : 0xFFFFFFFF;
            for (Quad q : rockMesh) {
                Vec3f p0 = rotMat.transformPoint(q.x0() * s, q.y0() * s, q.z0() * s);
                Vec3f p1 = rotMat.transformPoint(q.x1() * s, q.y1() * s, q.z1() * s);
                Vec3f p2 = rotMat.transformPoint(q.x2() * s, q.y2() * s, q.z2() * s);
                Vec3f p3 = rotMat.transformPoint(q.x3() * s, q.y3() * s, q.z3() * s);
                Vec3f n = rotMat.transformDirection(q.nx(), q.ny(), q.nz()).normalize();

                int a = (tint >>> 24) & 0xFF;
                int r = (tint >>> 16) & 0xFF;
                int g = (tint >>> 8) & 0xFF;
                int b = tint & 0xFF;
                emitRawVertex(pose, vc, (float) (rx + p0.x()), (float) (ry + p0.y()), (float) (rz + p0.z()), r, g, b, a, q.u0(), q.v0(), n.x(), n.y(), n.z(), packedLight);
                emitRawVertex(pose, vc, (float) (rx + p1.x()), (float) (ry + p1.y()), (float) (rz + p1.z()), r, g, b, a, q.u1(), q.v1(), n.x(), n.y(), n.z(), packedLight);
                emitRawVertex(pose, vc, (float) (rx + p2.x()), (float) (ry + p2.y()), (float) (rz + p2.z()), r, g, b, a, q.u2(), q.v2(), n.x(), n.y(), n.z(), packedLight);
                emitRawVertex(pose, vc, (float) (rx + p3.x()), (float) (ry + p3.y()), (float) (rz + p3.z()), r, g, b, a, q.u3(), q.v3(), n.x(), n.y(), n.z(), packedLight);
            }
        }
    }

    private static void emitTransformedQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Mat4f mat,
            Quad q,
            double relX,
            double relY,
            double relZ,
            int argb,
            int packedLight) {
        emitTransformedQuad(pose, vc, mat, q, relX, relY, relZ, argb, packedLight, false, false);
    }

    private static void emitTransformedQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Mat4f mat,
            Quad q,
            double relX,
            double relY,
            double relZ,
            int argb,
            int packedLight,
            boolean pseudoPbr,
            boolean phase2) {
        Vec3f p0 = mat.transformPoint(q.x0(), q.y0(), q.z0());
        Vec3f p1 = mat.transformPoint(q.x1(), q.y1(), q.z1());
        Vec3f p2 = mat.transformPoint(q.x2(), q.y2(), q.z2());
        Vec3f p3 = mat.transformPoint(q.x3(), q.y3(), q.z3());
        Vec3f n = mat.transformDirection(q.nx(), q.ny(), q.nz()).normalize();

        if (pseudoPbr) {
            // Quad center and camera direction in camera-relative space
            // (the camera sits at the origin of this space).
            float cx = (float) (relX + (p0.x() + p1.x() + p2.x() + p3.x()) * 0.25);
            float cy = (float) (relY + (p0.y() + p1.y() + p2.y() + p3.y()) * 0.25);
            float cz = (float) (relZ + (p0.z() + p1.z() + p2.z() + p3.z()) * 0.25);
            Vec3f viewDir = new Vec3f(-cx, -cy, -cz).normalize();
            argb = applyPseudoPbr(argb, n, viewDir, phase2);
        }

        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;

        emitRawVertex(pose, vc, (float) (relX + p0.x()), (float) (relY + p0.y()), (float) (relZ + p0.z()), r, g, b, a, q.u0(), q.v0(), n.x(), n.y(), n.z(), packedLight);
        emitRawVertex(pose, vc, (float) (relX + p1.x()), (float) (relY + p1.y()), (float) (relZ + p1.z()), r, g, b, a, q.u1(), q.v1(), n.x(), n.y(), n.z(), packedLight);
        emitRawVertex(pose, vc, (float) (relX + p2.x()), (float) (relY + p2.y()), (float) (relZ + p2.z()), r, g, b, a, q.u2(), q.v2(), n.x(), n.y(), n.z(), packedLight);
        emitRawVertex(pose, vc, (float) (relX + p3.x()), (float) (relY + p3.y()), (float) (relZ + p3.z()), r, g, b, a, q.u3(), q.v3(), n.x(), n.y(), n.z(), packedLight);
    }

    private static void emitRawVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x,
            float y,
            float z,
            int r,
            int g,
            int b,
            int a,
            float u,
            float v,
            float nx,
            float ny,
            float nz,
            int packedLight) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, nx, ny, nz);
    }

    private static float wrapDegrees(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) {
            d -= 360.0f;
        }
        if (d < -180.0f) {
            d += 360.0f;
        }
        return d;
    }
}
