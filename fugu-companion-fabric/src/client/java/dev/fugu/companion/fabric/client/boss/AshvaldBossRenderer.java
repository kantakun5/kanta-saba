package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldAnimationController;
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
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.BlockFragment;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.CraterDecal;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.ParryCrossFlash;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.SparkStreak;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.client.boss.BossRenderSnapshot;
import dev.fugu.companion.client.gltf.GlbParser;
import dev.fugu.companion.client.gltf.GltfCpuSkinner;
import dev.fugu.companion.client.gltf.GltfCpuSkinner.SkinnedBuffer;
import dev.fugu.companion.client.gltf.GltfModelData;
import dev.fugu.companion.client.gltf.GltfModelData.AnimationClip;
import dev.fugu.companion.client.gltf.GltfPoseBlender;
import dev.fugu.companion.client.gltf.GltfPoseBlender.NodePose;
import dev.fugu.companion.fabric.client.CombatWorldVfxRenderer;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.BoneMesh;
import dev.fugu.companion.fabric.client.boss.AshvaldMeshGeometry.Quad;
import dev.fugu.companion.fabric.client.boss.AshvaldTextures.UvRect;
import dev.fugu.companion.fabric.client.gltf.GltfMeshRenderer;
import dev.fugu.companion.fabric.client.gltf.GltfMeshRenderer.RenderParams;
import dev.fugu.companion.fabric.client.gltf.GltfTextureBank;
import java.io.InputStream;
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
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-209 V3 144fps Fabric 26.2 world renderer for Ashvald ("Lord of Cinders").
 *
 * <p>Uses the real skinned glTF 2.0 model ({@code assets/fugu-companion/models/boss/ashvald_elden.glb})
 * driven by {@link AshvaldAnimationController} (hysteresis locomotion, distance-synced stride,
 * SLERP crossfades, Elden-style nonlinear attack time-warp), {@link GltfPoseBlender} (additive
 * head look-at, hit flinch, 4-bone cape physics), {@link GltfCpuSkinner}, multi-light PBR
 * {@link GltfMeshRenderer}, and socket-driven terrain destruction VFX via
 * {@link AshvaldTerrainDebrisMath} + {@link AshvaldTerrainDebrisRenderer}.
 *
 * <p>Falls back cleanly to the V2 procedural renderer if the GLB asset is absent. Uses strictly
 * standard Minecraft {@link SubmitNodeCollector} + {@link RenderTypes} with zero custom GLSL
 * shaders for 100% Vanilla, Sodium, and Iris compatibility.
 */
public final class AshvaldBossRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier GLB_RESOURCE_ID =
            Identifier.fromNamespaceAndPath("fugu-companion", "models/boss/ashvald_elden.glb");
    private static final String GLB_CLASSPATH =
            "/assets/fugu-companion/models/boss/ashvald_elden.glb";

    private static final double MAX_RENDER_DISTANCE_SQ = 96.0 * 96.0;
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final Vec3f KEY_LIGHT_DIR = new Vec3f(-0.38f, 0.82f, 0.45f).normalize();
    private static final int IMPACT_DEDUP_MS = 160;
    private static final long DRAG_FX_INTERVAL_MS = 35L;
    private static final int DEFAULT_GROUND_TINT = 0xFF6A625B;

    private static final AshvaldAnimationController ANIM_CONTROLLER = new AshvaldAnimationController();
    private static final AshvaldCapePhysics CAPE_PHYSICS = new AshvaldCapePhysics();
    private static final AshvaldSlashTrailMath SLASH_TRAIL = new AshvaldSlashTrailMath();
    private static final AshvaldTerrainDebrisMath TERRAIN_DEBRIS = new AshvaldTerrainDebrisMath();

    private static volatile GltfRuntime gltfRuntime;
    private static boolean gltfLoadAttempted;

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
    private static boolean igniteBurstFired;
    private static int maxRecordedElapsedMs = Integer.MIN_VALUE;
    private static boolean errorLogged;
    private static volatile int lastTrailQuadCount;
    private static volatile int lastDebrisCount;
    private static int prevMotionId = Integer.MIN_VALUE;
    private static int prevMotionElapsedMs;
    private static int prevMotionDurationMs;
    private static boolean prevSlashActive;
    private static long lastSlashSampleMs;
    private static boolean hasPrevMotionFrame;
    private static int lastImpactFxMotionId = Integer.MIN_VALUE;
    private static int lastImpactFxElapsedMs = Integer.MIN_VALUE;
    private static long lastDragFxMs;
    private static float prevParryAlpha;
    private static float prevHitFlinchAlpha;
    private static int lastGroundBlockTint = DEFAULT_GROUND_TINT;
    private static double prevSwordTipX;
    private static double prevSwordTipY;
    private static double prevSwordTipZ;
    private static boolean hasPrevSwordTip;

    /** Cached glTF runtime buffers (allocated once on lazy load; zero GC in render loop). */
    private static final class GltfRuntime {
        final GltfModelData model;
        final GltfTextureBank textures;
        final float headVisorBindZ;
        final float idleDurationSec;
        final int swordHiltNode;
        final int swordTipNode;
        final int chestCoreNode;
        final int headVisorNode;
        final int leftFootNode;
        final int rightFootNode;
        final int headBoneNode;
        final int neckBoneNode;
        final int spine2BoneNode;
        final int[] capeBoneNodes;

        final NodePose poseCurrent;
        final NodePose posePrev;
        final NodePose poseBlended;
        final NodePose poseBlendedBase;
        final NodePose poseBlendFrom;
        final NodePose poseScratch;
        final NodePose poseAuxA;
        final NodePose poseAuxB;
        int lastEffectiveMotionId = Integer.MIN_VALUE;
        boolean hasBlendedBase = false;
        boolean hasBlendFromSnapshot = false;
        float capeLungeMix = 0.0f;
        final float[] worldMats;
        final float[] scratchWorldMats;
        final List<SkinnedBuffer> skinnedBuffers;
        final float[] tmpPos = new float[3];
        final float[] tmpPos2 = new float[3];

        GltfRuntime(GltfModelData model) {
            this.model = model;
            this.textures = new GltfTextureBank("ashvald_elden", model);
            this.headVisorBindZ = measureHeadVisorLocalZ(model);
            AnimationClip idle = model.clip("idle");
            this.idleDurationSec = (idle != null && idle.durationSec() > 0.1f) ? idle.durationSec() : 2.6f;

            this.swordHiltNode = model.nodeIndex("sword_hilt");
            this.swordTipNode = model.nodeIndex("sword_tip");
            this.chestCoreNode = model.nodeIndex("chest_core");
            this.headVisorNode = model.nodeIndex("head_visor");
            this.leftFootNode = model.nodeIndex("l_foot");
            this.rightFootNode = model.nodeIndex("r_foot");

            int headIdx = model.nodeIndex("mixamorig:Head");
            this.headBoneNode = headIdx >= 0 ? headIdx : model.nodeIndexContaining("Head");
            int neckIdx = model.nodeIndex("mixamorig:Neck");
            this.neckBoneNode = neckIdx >= 0 ? neckIdx : model.nodeIndexContaining("Neck");
            int spine2Idx = model.nodeIndex("mixamorig:Spine2");
            this.spine2BoneNode = spine2Idx >= 0 ? spine2Idx : model.nodeIndexContaining("Spine2");
            this.capeBoneNodes = new int[AshvaldCapePhysics.SEGMENT_COUNT];
            for (int i = 0; i < AshvaldCapePhysics.SEGMENT_COUNT; i++) {
                this.capeBoneNodes[i] = model.nodeIndex("cape_" + i);
            }

            int nodeCount = model.nodes().size();
            this.poseCurrent = new NodePose(model);
            this.posePrev = new NodePose(model);
            this.poseBlended = new NodePose(model);
            this.poseBlendedBase = new NodePose(model);
            this.poseBlendFrom = new NodePose(model);
            this.poseScratch = new NodePose(model);
            this.poseAuxA = new NodePose(model);
            this.poseAuxB = new NodePose(model);
            this.worldMats = new float[nodeCount * 16];
            this.scratchWorldMats = new float[nodeCount * 16];
            this.skinnedBuffers = GltfCpuSkinner.createBuffers(model);
        }

        AnimationClip clipOrFallback(String name) {
            AnimationClip c = model.clip(name);
            if (c != null) {
                return c;
            }
            c = model.clip("idle");
            if (c != null) {
                return c;
            }
            return model.animations().isEmpty() ? null : model.animations().values().iterator().next();
        }
    }

    private AshvaldBossRenderer() {}

    public static void register() {
        LevelRenderEvents.COLLECT_SUBMITS.register(AshvaldBossRenderer::onCollectSubmits);
    }

    /** Alias for {@link #resetState()} kept for API compatibility. */
    public static void reset() {
        resetState();
    }

    public static synchronized void resetState() {
        ANIM_CONTROLLER.reset();
        CAPE_PHYSICS.reset();
        SLASH_TRAIL.clear();
        TERRAIN_DEBRIS.clear();
        lastEntityUuid = null;
        lastFrameNanos = 0L;
        lastFrameMs = 0L;
        hasPrevTransform = false;
        lastEventSeq = Integer.MIN_VALUE;
        prevImpactFrame = false;
        igniteBurstFired = false;
        maxRecordedElapsedMs = Integer.MIN_VALUE;
        lastTrailQuadCount = 0;
        lastDebrisCount = 0;
        prevMotionId = Integer.MIN_VALUE;
        prevMotionElapsedMs = 0;
        prevMotionDurationMs = 0;
        prevSlashActive = false;
        lastSlashSampleMs = 0L;
        hasPrevMotionFrame = false;
        lastImpactFxMotionId = Integer.MIN_VALUE;
        lastImpactFxElapsedMs = Integer.MIN_VALUE;
        lastDragFxMs = 0L;
        prevParryAlpha = 0.0f;
        prevHitFlinchAlpha = 0.0f;
        lastGroundBlockTint = DEFAULT_GROUND_TINT;
        hasPrevSwordTip = false;
    }

    /** Number of slash-trail quads actually drawn in the most recent frame. */
    public static int lastTrailQuadCount() {
        return lastTrailQuadCount;
    }

    /** True when the V3 glTF 2.0 Ashvald model and its GPU texture bank are active. */
    public static boolean isGltfModelActive() {
        GltfRuntime rt = gltfRuntime;
        return rt != null && rt.textures.isRegistered();
    }

    /** Total live terrain debris elements (fragments + spark streaks + crater decals). */
    public static int lastDebrisCount() {
        return lastDebrisCount;
    }

    /** Loads {@code ashvald_elden.glb} directly from the mod classpath (usable in headless tests). */
    public static GltfModelData loadGltfModelFromClasspath() {
        try (InputStream in = AshvaldBossRenderer.class.getResourceAsStream(GLB_CLASSPATH)) {
            if (in != null) {
                return GlbParser.parse(in);
            }
        } catch (Throwable t) {
            LOG.warn("Failed parsing classpath Ashvald GLB {}: {}", GLB_CLASSPATH, t.toString());
        }
        return null;
    }

    /**
     * Evaluates the model bind pose at {@code rootYawDeg=0} and returns the model-local Z
     * coordinate of {@code head_visor} (falling back to {@code chest_core} or {@code +1.0f}).
     */
    public static float measureHeadVisorLocalZ(GltfModelData model) {
        if (model == null || model.nodes().isEmpty()) {
            return 1.0f;
        }
        int idx = model.nodeIndex("head_visor");
        if (idx < 0) {
            idx = model.nodeIndex("chest_core");
        }
        if (idx < 0) {
            return 1.0f;
        }
        NodePose bind = new NodePose(model);
        float[] mats = new float[model.nodes().size() * 16];
        GltfPoseBlender.computeWorldMatrices(model, bind, 0.0f, 1.0f, mats);
        float[] pos = GltfPoseBlender.getNodeWorldPosition(mats, idx);
        return Float.isFinite(pos[2]) ? pos[2] : 1.0f;
    }

    /**
     * Resolves the glTF root yaw (degrees) so the boss face aligns 100% with Minecraft's yaw
     * convention ({@code yaw=0 -> +Z}, {@code yaw=90 -> -X}).
     */
    public static float resolveRootYawDeg(float renderYawDeg, float headVisorBindZ) {
        float safeYaw = Float.isFinite(renderYawDeg) ? renderYawDeg : 0.0f;
        return headVisorBindZ >= 0.0f ? -safeYaw : 180.0f - safeYaw;
    }

    private static GltfRuntime ensureGltfLoaded(Minecraft client) {
        GltfRuntime rt = gltfRuntime;
        if (rt != null) {
            return rt.textures.ensureRegistered(client) ? rt : null;
        }
        synchronized (AshvaldBossRenderer.class) {
            rt = gltfRuntime;
            if (rt != null) {
                return rt.textures.ensureRegistered(client) ? rt : null;
            }
            if (gltfLoadAttempted) {
                return null;
            }
            gltfLoadAttempted = true;
            GltfModelData parsed = loadGltfModel(client == null ? null : client.getResourceManager());
            if (parsed == null) {
                LOG.warn("Ashvald V3 GLB not found; falling back to V2 procedural renderer");
                return null;
            }
            rt = new GltfRuntime(parsed);
            if (!rt.textures.ensureRegistered(client)) {
                LOG.warn("Ashvald V3 GLB texture bank registration failed; falling back to V2 renderer");
                return null;
            }
            gltfRuntime = rt;
            LOG.info(
                    "Loaded Ashvald V3 glTF model (primitives={}, animations={}, headVisorBindZ={})",
                    parsed.primitives().size(),
                    parsed.animations().size(),
                    String.format(java.util.Locale.ROOT, "%.3f", rt.headVisorBindZ));
            return rt;
        }
    }

    private static GltfModelData loadGltfModel(ResourceManager resourceManager) {
        if (resourceManager != null) {
            try {
                Optional<Resource> res = resourceManager.getResource(GLB_RESOURCE_ID);
                if (res.isPresent()) {
                    try (InputStream in = res.get().open()) {
                        return GlbParser.parse(in);
                    }
                }
            } catch (Throwable t) {
                LOG.warn("Failed loading Ashvald GLB via ResourceManager {}: {}", GLB_RESOURCE_ID, t.toString());
            }
        }
        return loadGltfModelFromClasspath();
    }

    private static void onCollectSubmits(LevelRenderContext ctx) {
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
            BossRenderClientState state = BossRenderClientState.get();
            Optional<RenderSample> optSample = state.sample(nowMs);
            if (optSample.isEmpty()) {
                lastTrailQuadCount = 0;
                lastDebrisCount = 0;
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

            // Shared VFX atlas (slash ribbon, flame wisps, embers, basalt debris, fissures).
            if (!AshvaldTextures.ensureRegistered(client)) {
                return;
            }

            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            FovClientSettings.ensureLoaded(gameDir);
            boolean reduceMotion = FovClientSettings.reduceMotion();

            GltfRuntime runtime = ensureGltfLoaded(client);
            if (runtime != null) {
                renderGltfV3(client, ctx, collector, camPos, state, sample, runtime, nowMs, reduceMotion);
            } else {
                renderLegacyV2(client, ctx, collector, camPos, sample, nowMs, reduceMotion);
            }
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("AshvaldBossRenderer failed", t);
            }
        }
    }

    // =========================================================================
    // V3 glTF 2.0 144fps Skinned Pipeline + Socket-Driven Terrain Destruction
    // =========================================================================

    private static void renderGltfV3(
            Minecraft client,
            LevelRenderContext ctx,
            SubmitNodeCollector collector,
            Vec3 camPos,
            BossRenderClientState state,
            RenderSample sample,
            GltfRuntime rt,
            long nowMs,
            boolean reduceMotion) {
        double rx = sample.renderX();
        double ry = sample.renderY();
        double rz = sample.renderZ();
        boolean phase2 = sample.moltenIgnited();
        boolean stanceBroken = state.isStanceBroken();
        float parryAlpha = state.parryFlashAlpha(nowMs);
        float hitFlinchAlpha = state.hitFlinchAlpha(nowMs);

        List<TrailQuad> ribbonQuads;
        List<GroundFissure> fissures;
        List<ShockwaveRing> shockwaveRings;
        List<BlockFragment> debrisFragments;
        List<SparkStreak> debrisSparks;
        List<CraterDecal> debrisDecals;
        ParryCrossFlash parryCrossFlash;
        float emissiveBoost;
        float bladeIgnitionWave;
        float rawIgnitionWave;
        int groundTint;
        float trailFade = 1.0f;

        float chestLocalX;
        float chestLocalY;
        float chestLocalZ;
        float headVisorLocalX;
        float headVisorLocalY;
        float headVisorLocalZ;
        float hiltLocalX;
        float hiltLocalY;
        float hiltLocalZ;
        float tipLocalX;
        float tipLocalY;
        float tipLocalZ;
        float lFootLocalX;
        float lFootLocalZ;
        float rFootLocalX;
        float rFootLocalZ;

        synchronized (AshvaldBossRenderer.class) {
            UUID entityUuid = sample.snapshot().entityUuid();
            if (entityUuid != null && !entityUuid.equals(lastEntityUuid)) {
                resetEncounterTracking(entityUuid);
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
            double frameDeltaDist = 0.0;
            if (hasPrevTransform && dtSec > 1e-4f) {
                double dx = rx - lastBossX;
                double dy = ry - lastBossY;
                double dz = rz - lastBossZ;
                frameDeltaDist = Math.hypot(dx, dz);
                float horizSpeed = (float) (frameDeltaDist / dtSec);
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

            // Drive AshvaldAnimationController (hysteresis locomotion + stride sync + SLERP blend).
            int currMotionId = sample.motionId();
            int currElapsedMs = sample.motionElapsedMs();
            int currDurationMs = sample.motionDurationMs();
            float rawProgress;
            if (currMotionId == BossRenderSnapshot.MOTION_IDLE && currDurationMs <= 0) {
                long cycleMs = Math.max(500L, Math.round(rt.idleDurationSec * 1000.0));
                rawProgress = (float) Math.floorMod(nowMs, cycleMs) / (float) cycleMs;
            } else {
                rawProgress = sample.motionProgress();
            }
            ANIM_CONTROLLER.update(moveSpeed, frameDeltaDist, currMotionId, rawProgress, nowMs);

            int effectiveMotionId = ANIM_CONTROLLER.currentMotionId();
            float effectiveNorm = ANIM_CONTROLLER.currentNormalizedTime();
            float warpedCurr = AshvaldAnimationController.warpAttackProgress(effectiveMotionId, effectiveNorm);
            boolean currLoop =
                    effectiveMotionId == BossRenderSnapshot.MOTION_IDLE
                            || effectiveMotionId == BossRenderSnapshot.MOTION_WALK_DRAG;

            AnimationClip currClip = rt.clipOrFallback(ANIM_CONTROLLER.currentClip());
            if (currClip != null) {
                sampleMotionClipPose(
                        rt, effectiveMotionId, currClip, effectiveNorm, warpedCurr, currLoop, rt.poseCurrent);
            } else {
                rt.poseCurrent.resetToBind(rt.model);
            }

            if (effectiveMotionId != rt.lastEffectiveMotionId) {
                if (rt.hasBlendedBase) {
                    rt.poseBlendFrom.copyFrom(rt.poseBlendedBase);
                    rt.hasBlendFromSnapshot = true;
                } else {
                    rt.hasBlendFromSnapshot = false;
                }
                rt.lastEffectiveMotionId = effectiveMotionId;
            }
            float blendAlpha = ANIM_CONTROLLER.blendAlpha();
            if (blendAlpha < 0.999f) {
                // Cubic smoothstep eases both entry and settle so attacks/locomotion never snap.
                float clampedA = Math.clamp(blendAlpha, 0.0f, 1.0f);
                float smoothAlpha = clampedA * clampedA * (3.0f - 2.0f * clampedA);
                if (rt.hasBlendFromSnapshot) {
                    GltfPoseBlender.blend(rt.poseBlendFrom, rt.poseCurrent, smoothAlpha, rt.poseBlendedBase);
                } else {
                    int prevM = ANIM_CONTROLLER.previousMotionId();
                    float prevNorm = ANIM_CONTROLLER.previousNormalizedTime();
                    float warpedPrev = AshvaldAnimationController.warpAttackProgress(prevM, prevNorm);
                    boolean prevLoop =
                            prevM == BossRenderSnapshot.MOTION_IDLE
                                    || prevM == BossRenderSnapshot.MOTION_WALK_DRAG;
                    AnimationClip prevClip = rt.clipOrFallback(ANIM_CONTROLLER.previousClip());
                    if (prevClip != null) {
                        sampleMotionClipPose(
                                rt, prevM, prevClip, prevNorm, warpedPrev, prevLoop, rt.posePrev);
                    } else {
                        rt.posePrev.resetToBind(rt.model);
                    }
                    GltfPoseBlender.blend(rt.posePrev, rt.poseCurrent, smoothAlpha, rt.poseBlendedBase);
                }
            } else {
                rt.poseBlendedBase.copyFrom(rt.poseCurrent);
                rt.hasBlendFromSnapshot = false;
            }
            rt.hasBlendedBase = true;
            rt.poseBlended.copyFrom(rt.poseBlendedBase);

            boolean slashActive = AshvaldAnimationController.isSlashWindow(effectiveMotionId, rawProgress);
            boolean ribbonSlashActive = isCleanRibbonSlashWindow(effectiveMotionId, rawProgress);
            boolean impactNow = AshvaldAnimationController.isImpactMoment(effectiveMotionId, rawProgress);
            boolean dragging =
                    AshvaldAnimationController.isWeaponDragging(effectiveMotionId, rawProgress)
                            || sample.weaponDragging();
            emissiveBoost = AshvaldAnimationController.emissiveBoost(effectiveMotionId, rawProgress, phase2);
            rawIgnitionWave =
                    AshvaldAnimationController.ignitionWaveProgress(effectiveMotionId, rawProgress, phase2);
            bladeIgnitionWave =
                    effectiveMotionId == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                            ? rawIgnitionWave
                            : (phase2 ? 1.0f : 0.0f);

            // Additive Layer 1: Head & Neck Look-At toward target (inverted sign for right-handed glTF).
            float headLookYawDeg =
                    AshvaldAnimationController.computeHeadLookAtYawDeg(
                            sample.renderYawDeg(),
                            rx,
                            rz,
                            sample.snapshot().targetX(),
                            sample.snapshot().targetZ(),
                            effectiveMotionId);
            if (Math.abs(headLookYawDeg) > 0.05f) {
                GltfPoseBlender.applyAdditiveRotationEulerDeg(
                        rt.poseBlended, rt.neckBoneNode, 0.0f, -headLookYawDeg * 0.35f, 0.0f);
                GltfPoseBlender.applyAdditiveRotationEulerDeg(
                        rt.poseBlended, rt.headBoneNode, 0.0f, -headLookYawDeg * 0.65f, 0.0f);
            }

            // Additive Layer 2: Hit flinch recoil on torso & head. During
            // stagger-kneel the recoil is strengthened (spine2 -25deg / head
            // -14deg) so a punish hit visibly snaps the kneeling boss back.
            if (hitFlinchAlpha > 0.005f) {
                float flinchWave =
                        (float) Math.sin(hitFlinchAlpha * Math.PI) * (reduceMotion ? 0.35f : 1.0f);
                boolean staggerFlinch =
                        effectiveMotionId == BossRenderSnapshot.MOTION_STAGGER_KNEEL;
                float spinePitch = staggerFlinch ? -25.0f : -16.0f;
                float headPitch = staggerFlinch ? -14.0f : -9.5f;
                GltfPoseBlender.applyAdditiveRotationEulerDeg(
                        rt.poseBlended, rt.spine2BoneNode, spinePitch * flinchWave, 0.0f, 7.0f * flinchWave);
                GltfPoseBlender.applyAdditiveRotationEulerDeg(
                        rt.poseBlended, rt.headBoneNode, headPitch * flinchWave, 0.0f, -5.0f * flinchWave);
            }

            // Additive Layer 3: 4-bone spring-damper tattered cape physics (cape_0..cape_3).
            float swordWindForce = slashActive ? 1.55f : (impactNow ? 1.85f : (dragging ? 0.45f : 0.0f));
            CAPE_PHYSICS.step(dtSec, moveSpeed, yawVelDeg, vertVel, swordWindForce, reduceMotion);
            float prevPitchRad = 0.0f;
            float prevRollRad = 0.0f;
            for (int i = 0; i < AshvaldCapePhysics.SEGMENT_COUNT; i++) {
                float pRad = CAPE_PHYSICS.pitchRad(i);
                float rRad = CAPE_PHYSICS.rollRad(i);
                float dpDeg = (float) Math.toDegrees(pRad - prevPitchRad);
                float drDeg = (float) Math.toDegrees(rRad - prevRollRad);
                prevPitchRad = pRad;
                prevRollRad = rRad;
                // V3.10: the GLB already bakes full gravity/billow keyframes onto
                // cape_0..3, so additive physics is damped (0.50x generally, 0.30x
                // for drag_lunge whose charge pitch already lifts the cape) and
                // drag_lunge pitch is clamped so the cape never shoots horizontal
                // like a rod (Clip 2 frame_0018).
                // Smoothly interpolate cape damping/offset across lunge transitions to prevent 1-frame pops.
                if (i == 0) {
                    float targetLungeMix = effectiveMotionId == BossRenderSnapshot.MOTION_DRAG_LUNGE ? 1.0f : 0.0f;
                    float step = Math.clamp(dtSec / 0.28f, 0.0f, 1.0f);
                    rt.capeLungeMix += (targetLungeMix - rt.capeLungeMix) * step;
                }
                float lm = rt.capeLungeMix;
                float baseDp = dpDeg * 0.50f;
                float baseDr = drDeg * 0.50f;
                if (i == 0) {
                    baseDp += 14.0f;
                } else if (i == 1) {
                    baseDp += 4.5f;
                } else if (i == 2) {
                    baseDp -= 4.5f;
                }
                float lungeDp = Math.clamp(dpDeg * 0.30f, -10.0f, 10.0f);
                float lungeDr = drDeg * 0.30f;
                dpDeg = baseDp + (lungeDp - baseDp) * lm;
                drDeg = baseDr + (lungeDr - baseDr) * lm;
                GltfPoseBlender.applyAdditiveRotationEulerDeg(
                        rt.poseBlended, rt.capeBoneNodes[i], dpDeg, 0.0f, drDeg);
            }

            // Compute world matrices with automatic face-direction alignment & CPU skin all meshes.
            float rootYawDeg = resolveRootYawDeg(sample.renderYawDeg(), rt.headVisorBindZ);
            GltfPoseBlender.computeWorldMatrices(rt.model, rt.poseBlended, rootYawDeg, 1.0f, rt.worldMats);
            GltfCpuSkinner.skinAll(rt.model, rt.worldMats, rt.skinnedBuffers);

            // Extract boss-local socket positions.
            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.swordHiltNode, rt.tmpPos);
            hiltLocalX = rt.swordHiltNode >= 0 ? rt.tmpPos[0] : 0.45f;
            hiltLocalY = rt.swordHiltNode >= 0 ? rt.tmpPos[1] : 1.75f;
            hiltLocalZ = rt.swordHiltNode >= 0 ? rt.tmpPos[2] : 0.40f;

            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.swordTipNode, rt.tmpPos);
            tipLocalX = rt.swordTipNode >= 0 ? rt.tmpPos[0] : 0.45f;
            tipLocalY = rt.swordTipNode >= 0 ? rt.tmpPos[1] : 0.25f;
            tipLocalZ = rt.swordTipNode >= 0 ? rt.tmpPos[2] : 4.20f;

            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.chestCoreNode, rt.tmpPos);
            chestLocalX = rt.chestCoreNode >= 0 ? rt.tmpPos[0] : 0.0f;
            chestLocalY = rt.chestCoreNode >= 0 ? rt.tmpPos[1] : 2.65f;
            chestLocalZ = rt.chestCoreNode >= 0 ? rt.tmpPos[2] : 0.35f;

            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.headVisorNode, rt.tmpPos);
            headVisorLocalX = rt.headVisorNode >= 0 ? rt.tmpPos[0] : 0.0f;
            headVisorLocalY = rt.headVisorNode >= 0 ? rt.tmpPos[1] : 3.65f;
            headVisorLocalZ = rt.headVisorNode >= 0 ? rt.tmpPos[2] : 0.35f;

            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.leftFootNode, rt.tmpPos);
            lFootLocalX = rt.leftFootNode >= 0 ? rt.tmpPos[0] : 0.35f;
            lFootLocalZ = rt.leftFootNode >= 0 ? rt.tmpPos[2] : 0.0f;
            GltfPoseBlender.getNodeWorldPosition(rt.worldMats, rt.rightFootNode, rt.tmpPos);
            rFootLocalX = rt.rightFootNode >= 0 ? rt.tmpPos[0] : -0.35f;
            rFootLocalZ = rt.rightFootNode >= 0 ? rt.tmpPos[2] : 0.0f;

            Vec3f worldHilt =
                    new Vec3f((float) (rx + hiltLocalX), (float) (ry + hiltLocalY), (float) (rz + hiltLocalZ));
            Vec3f worldTip =
                    new Vec3f((float) (rx + tipLocalX), (float) (ry + tipLocalY), (float) (rz + tipLocalZ));

            // Socket-driven Slash Ribbon with monotonic guard & low-fps glTF pose interpolation.
            boolean motionReset =
                    hasPrevMotionFrame
                            && (prevMotionId != currMotionId || currElapsedMs < prevMotionElapsedMs - 40);
            Vec3f impactMidpoint = null;
            double impactGroundY = ry;
            int impactElapsedMs = currElapsedMs;
            if (motionReset) {
                SLASH_TRAIL.clearTrail();
                prevImpactFrame = false;
                igniteBurstFired = false;
                lastTrailQuadCount = 0;
                maxRecordedElapsedMs = Integer.MIN_VALUE;
            }

            // V3.11 charge suppression (03 cleave P0): while the current attack
            // is still in its pre-slash windup/charge pose (or in locomotion
            // idle/walk-drag), the ribbon must never show -- drop any residue
            // from a prior swing instead of letting it linger through the charge.
            if (effectiveMotionId == BossRenderSnapshot.MOTION_IDLE
                    || effectiveMotionId == BossRenderSnapshot.MOTION_WALK_DRAG
                    || isPreSlashChargePhase(effectiveMotionId, rawProgress)) {
                SLASH_TRAIL.clearTrail();
                lastSlashSampleMs = 0L;
            }

            boolean backwardElapsedJump =
                    !motionReset
                            && currMotionId >= 2
                            && maxRecordedElapsedMs != Integer.MIN_VALUE
                            && currElapsedMs < maxRecordedElapsedMs;

            boolean prevSampleSlashActive = prevSlashActive;
            boolean wantInterpolation =
                    hasPrevMotionFrame
                            && !motionReset
                            && !backwardElapsedJump
                            && blendAlpha >= 0.98f
                            && effectiveMotionId == currMotionId
                            && currClip != null
                            && currDurationMs > 0
                            && prevMotionDurationMs == currDurationMs
                            && currElapsedMs > prevMotionElapsedMs
                            && (currElapsedMs - prevMotionElapsedMs) <= AshvaldSlashTrailMath.INTERPOLATION_MAX_GAP_MS
                            && (ribbonSlashActive
                                    || prevSlashActive
                                    || impactNow
                                    || prevImpactFrame
                                    || (currMotionId >= 2 && currElapsedMs - prevMotionElapsedMs > 40));
            if (wantInterpolation) {
                int gapMs = currElapsedMs - prevMotionElapsedMs;
                int stepMs =
                        Math.max(
                                AshvaldSlashTrailMath.INTERPOLATION_STEP_MS,
                                (gapMs + 31) / 32);
                for (int subElapsed = prevMotionElapsedMs + stepMs;
                        subElapsed < currElapsedMs;
                        subElapsed += stepMs) {
                    float frac = (float) (subElapsed - prevMotionElapsedMs) / (float) gapMs;
                    float subProg = Math.clamp(subElapsed / (float) currDurationMs, 0.0f, 1.0f);
                    boolean subSlash = isCleanRibbonSlashWindow(currMotionId, subProg);
                    boolean subImpact = AshvaldAnimationController.isImpactMoment(currMotionId, subProg);
                    boolean subSlashActive =
                            subSlash
                                    || (currMotionId != BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                                            && subImpact
                                            && impactMidpoint == null
                                            && prevSlashActive);
                    if (!subSlashActive && !subImpact) {
                        continue;
                    }
                    float subWarped = AshvaldAnimationController.warpAttackProgress(currMotionId, subProg);
                    float subYaw = lerpYawDeg(prevFrameBossYaw, sample.renderYawDeg(), frac);
                    sampleMotionClipPose(
                            rt, currMotionId, currClip, subProg, subWarped, false, rt.poseScratch);
                    GltfPoseBlender.computeWorldMatrices(
                            rt.model,
                            rt.poseScratch,
                            resolveRootYawDeg(subYaw, rt.headVisorBindZ),
                            1.0f,
                            rt.scratchWorldMats);
                    GltfPoseBlender.getNodeWorldPosition(rt.scratchWorldMats, rt.swordHiltNode, rt.tmpPos);
                    GltfPoseBlender.getNodeWorldPosition(rt.scratchWorldMats, rt.swordTipNode, rt.tmpPos2);
                    double bx = prevFrameBossX + (rx - prevFrameBossX) * frac;
                    double by = prevFrameBossY + (ry - prevFrameBossY) * frac;
                    double bz = prevFrameBossZ + (rz - prevFrameBossZ) * frac;
                    Vec3f subHilt =
                            new Vec3f((float) (bx + rt.tmpPos[0]), (float) (by + rt.tmpPos[1]), (float) (bz + rt.tmpPos[2]));
                    Vec3f subTip =
                            new Vec3f((float) (bx + rt.tmpPos2[0]), (float) (by + rt.tmpPos2[1]), (float) (bz + rt.tmpPos2[2]));
                    long subTs = lastFrameMs + Math.round((nowMs - lastFrameMs) * (double) frac);
                    boolean backwardSub =
                            currMotionId >= 2
                                    && maxRecordedElapsedMs != Integer.MIN_VALUE
                                    && subElapsed < maxRecordedElapsedMs;
                    if (!backwardSub) {
                        if (subSlashActive && !prevSampleSlashActive) {
                            SLASH_TRAIL.clearTrail();
                        }
                        prevSampleSlashActive = subSlashActive;
                        Vec3f subRibbonBase = subHilt.lerp(subTip, 0.08f);
                        SLASH_TRAIL.recordSwordSample(subRibbonBase, subTip, subTs, subSlashActive, phase2);
                        if (subSlashActive) {
                            lastSlashSampleMs = subTs;
                        }
                    }
                    if (!backwardSub && subImpact && impactMidpoint == null) {
                        impactMidpoint =
                                new Vec3f(
                                        (subHilt.x() + subTip.x()) * 0.5f,
                                        (subHilt.y() + subTip.y()) * 0.5f,
                                        (subHilt.z() + subTip.z()) * 0.5f);
                        impactGroundY = by;
                        impactElapsedMs = subElapsed;
                    }
                }
            }

            boolean endSwing =
                    currMotionId != BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                            && prevSlashActive
                            && !motionReset
                            && impactNow;
            boolean finalSlashActive = ribbonSlashActive || endSwing;
            if (!backwardElapsedJump) {
                if (finalSlashActive && !prevSampleSlashActive) {
                    SLASH_TRAIL.clearTrail();
                }
                prevSampleSlashActive = finalSlashActive;
                if (finalSlashActive) {
                    Vec3f worldRibbonBase = worldHilt.lerp(worldTip, 0.08f);
                    SLASH_TRAIL.recordSwordSample(worldRibbonBase, worldTip, nowMs, true, phase2);
                    SLASH_TRAIL.updateLatestSwordSample(worldRibbonBase, worldTip, nowMs, phase2);
                    lastSlashSampleMs = nowMs;
                }
            }
            // V3.35 slash-trail lifecycle: delayed_cleave evaporates quadratically over 60ms
            // once the sword exits either clean crescent window (Sweep #1 downward diagonal
            // or Sweep #2 reverse-diagonal low-right -> high-left); other motions use 55ms linear.
            long fadeWindowMs = currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE ? 60L : 55L;
            if (!finalSlashActive && lastSlashSampleMs > 0L) {
                float lin = Math.clamp(1.0f - (nowMs - lastSlashSampleMs) / (float) fadeWindowMs, 0.0f, 1.0f);
                trailFade = currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE ? lin * lin : lin;
            } else {
                trailFade = 1.0f;
            }
            if (!finalSlashActive
                    && (!impactNow || currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE)
                    && lastSlashSampleMs > 0L
                    && (nowMs - lastSlashSampleMs) > fadeWindowMs) {
                SLASH_TRAIL.clearTrail();
                lastSlashSampleMs = 0L;
            }
            if (currMotionId >= 2 && currElapsedMs > maxRecordedElapsedMs) {
                maxRecordedElapsedMs = currElapsedMs;
            }

            // Socket-driven Drag Sparks & Chips (every 35ms while greatsword drags on the floor).
            if (dragging
                    && (moveSpeed >= 0.05f || effectiveMotionId == BossRenderSnapshot.MOTION_DRAG_LUNGE)
                    && (nowMs - lastDragFxMs) >= DRAG_FX_INTERVAL_MS) {
                double dragVx;
                double dragVz;
                if (hasPrevSwordTip && dtSec > 1e-4f) {
                    dragVx = (worldTip.x() - prevSwordTipX) / dtSec;
                    dragVz = (worldTip.z() - prevSwordTipZ) / dtSec;
                } else {
                    double rad = Math.toRadians(sample.renderYawDeg());
                    dragVx = -Math.sin(rad) * Math.max(2.0, moveSpeed);
                    dragVz = Math.cos(rad) * Math.max(2.0, moveSpeed);
                }
                double dragY = ry + 0.04;
                lastGroundBlockTint =
                        AshvaldTerrainDebrisRenderer.sampleGroundBlockTint(
                                client.level, worldTip.x(), ry, worldTip.z());
                long dragSeed = nowMs ^ (Double.doubleToLongBits(worldTip.x()) * 31L);
                TERRAIN_DEBRIS.spawnDragSparks(
                        worldTip.x(), dragY, worldTip.z(), dragVx, 0.0, dragVz, reduceMotion ? 3 : 9, dragSeed);
                TERRAIN_DEBRIS.spawnDragChips(
                        worldTip.x(),
                        dragY,
                        worldTip.z(),
                        dragVx,
                        0.0,
                        dragVz,
                        1,
                        phase2,
                        dragSeed ^ 0xC419L);
                lastDragFxMs = nowMs;
            }
            prevSwordTipX = worldTip.x();
            prevSwordTipY = worldTip.y();
            prevSwordTipZ = worldTip.z();
            hasPrevSwordTip = true;

            // V3.16: the Phase-2 blade spark stream is deleted -- Pass 6 /
            // Pass 6b already draw the textured soft flame wisps and rising
            // embers, and the flat spark streaks read as grey duct-tape
            // strips under MC 26.2's TRANSLUCENT eyes blending.

            // Socket-driven Impact / Slam / Phase-2 Awakening Crater Burst & Shockwave.
            boolean eventTriggered =
                    sample.eventSeq() != lastEventSeq && lastEventSeq != Integer.MIN_VALUE;
            boolean impactRising = impactNow && !prevImpactFrame;
            boolean impactCrossed = impactMidpoint != null;
            boolean eventImpact = eventTriggered && (sample.slashBurst() || impactNow);
            boolean igniteAwakenBurst =
                    effectiveMotionId == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                            && rawIgnitionWave >= 0.85f
                            && !igniteBurstFired;
            boolean impactCooldownOk =
                    igniteAwakenBurst
                            || lastImpactFxMotionId != currMotionId
                            || lastImpactFxElapsedMs == Integer.MIN_VALUE
                            || Math.abs(currElapsedMs - lastImpactFxElapsedMs) > IMPACT_DEDUP_MS;

            // Entering stagger-kneel triggers a platinum-gold posture-break burst instead of a boss fire explosion.
            if (currMotionId == BossRenderSnapshot.MOTION_STAGGER_KNEEL
                    && prevMotionId != BossRenderSnapshot.MOTION_STAGGER_KNEEL) {
                TERRAIN_DEBRIS.spawnParryBurst(
                        rx + chestLocalX,
                        ry + chestLocalY,
                        rz + chestLocalZ,
                        sample.renderYawDeg(),
                        nowMs ^ 0x57A66E1L);
            }
            boolean staggerMotion = effectiveMotionId == BossRenderSnapshot.MOTION_STAGGER_KNEEL;
            if (!staggerMotion && (impactCrossed || impactRising || eventImpact || igniteAwakenBurst) && impactCooldownOk) {
                // V3.41: STOMP_THRUST hit #1 (16t, rawProgress < 0.42f) is a boss-centred
                // 5.5m foot stomp; hit #2 (34t, rawProgress >= 0.42f) is a forward 11m thrust
                // that impacts along the blade ahead of the boss (not a foot crater).
                boolean stompFirstHit =
                        effectiveMotionId == BossRenderSnapshot.MOTION_STOMP_THRUST && rawProgress < 0.42f;
                boolean centeredBurst =
                        igniteAwakenBurst
                                || effectiveMotionId == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                                || effectiveMotionId == BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS
                                || stompFirstHit
                                || effectiveMotionId == BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND;
                double impactX;
                double impactZ;
                double groundY;
                if (centeredBurst) {
                    impactX = rx;
                    impactZ = rz;
                    groundY = ry;
                } else if (impactMidpoint != null) {
                    impactX = impactMidpoint.x();
                    impactZ = impactMidpoint.z();
                    groundY = impactGroundY;
                } else {
                    impactX = worldHilt.x() * 0.35 + worldTip.x() * 0.65;
                    impactZ = worldHilt.z() * 0.35 + worldTip.z() * 0.65;
                    groundY = ry;
                }
                boolean moltenBurst = phase2 || igniteAwakenBurst;
                lastGroundBlockTint =
                        AshvaldTerrainDebrisRenderer.sampleGroundBlockTint(
                                client.level, impactX, groundY, impactZ);
                float craterRadius = igniteAwakenBurst ? 5.2f : (moltenBurst ? 4.2f : 3.2f);
                int fragCount =
                        reduceMotion ? 8 : (igniteAwakenBurst ? 10 : (moltenBurst ? 14 : 12));
                long burstSeed = nowMs ^ (sample.eventSeq() * 31L) ^ 0xB209F3L;
                // V3.18: only true ground slams spawn 3D crater fragments and
                // the horizontal floor shockwave ring. Airborne sweeps
                // (MOTION_DELAYED_CLEAVE / MOTION_FEINT_COUNTER / V3.41
                // MOTION_CROSS_REND's twin diagonal rend) keep just the
                // 3D slash crescent, scattered sparks, scorch decal and
                // fissure -- no floor sticker ring or floating black cubes.
                // V3.41 ground strikes: ASH_VERTICAL_CLEAVE (vertical chop
                // driving the ground-running flame shockwave ahead),
                // STOMP_THRUST (foot stomp shockwave at the boss's feet) and
                // INFERNO_WHIRLWIND (low 360deg sweeps scraping the arena
                // floor around the boss) are all true ground slams.
                boolean isGroundSlam =
                        igniteAwakenBurst
                                || effectiveMotionId == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                                || effectiveMotionId == BossRenderSnapshot.MOTION_SKY_METEOR_SLAM
                                || effectiveMotionId == BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS
                                || effectiveMotionId == BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT
                                || effectiveMotionId == BossRenderSnapshot.MOTION_DRAG_LUNGE
                                || effectiveMotionId == BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE
                                || stompFirstHit
                                || effectiveMotionId == BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND;
                if (isGroundSlam) {
                    TERRAIN_DEBRIS.spawnCraterBurst(
                            impactX, groundY + 0.05, impactZ, fragCount, craterRadius, moltenBurst, burstSeed);
                }
                int impactSparkCount =
                        igniteAwakenBurst ? (reduceMotion ? 12 : 28) : (reduceMotion ? 8 : 18);
                TERRAIN_DEBRIS.spawnImpactSparks(
                        impactX, groundY + 0.18, impactZ, impactSparkCount, moltenBurst, burstSeed ^ 0x59A2B1L);
                // V3.29 strict depth-safe floor Y-layering below AshvaldZoneRenderer (0.035):
                // depthWrite=true (entityTranslucent): shadow 0.010/0.012 < craterBase 0.015 < fissureBase 0.018
                // depthWrite=false (eyes/lightning):   craterEmber 0.022 < fissureGlow 0.026 < shockwave 0.030 < zone 0.035
                TERRAIN_DEBRIS.spawnCraterDecal(
                        impactX,
                        groundY + 0.015,
                        impactZ,
                        craterRadius,
                        nowMs,
                        moltenBurst ? 3_800L : 2_600L,
                        moltenBurst,
                        burstSeed ^ 0x43A7E5L);
                // Radial 360deg Phase-2 ignition uses the circular volcanic crater + shockwave
                // without a single linear slash trench cutting through the molten pool.
                if (!igniteAwakenBurst && effectiveMotionId != BossRenderSnapshot.MOTION_PHASE2_IGNITE) {
                    SLASH_TRAIL.spawnGroundFissure(
                            impactX,
                            groundY + 0.018,
                            impactZ,
                            -sample.renderYawDeg(),
                            moltenBurst ? 5.8f : 4.2f,
                            moltenBurst ? 1.45f : 1.05f,
                            nowMs,
                            moltenBurst ? 2_400L : 1_800L,
                            moltenBurst);
                }
                if (isGroundSlam) {
                    SLASH_TRAIL.spawnShockwaveRing(
                            impactX,
                            groundY + 0.028,
                            impactZ,
                            0.6f,
                            igniteAwakenBurst ? 8.8f : (moltenBurst ? 7.5f : 5.5f),
                            igniteAwakenBurst ? 1.35f : (moltenBurst ? 1.15f : 0.85f),
                            nowMs,
                            moltenBurst ? 880L : 720L,
                            moltenBurst);
                }
                if (igniteAwakenBurst) {
                    igniteBurstFired = true;
                }
                lastImpactFxMotionId = currMotionId;
                lastImpactFxElapsedMs = impactMidpoint != null ? impactElapsedMs : currElapsedMs;
            }

            // Rising edge of parry flash -> platinum & gold clang burst at blade midpoint.
            if (parryAlpha > prevParryAlpha + 0.15f) {
                double clashX = worldHilt.x() * 0.60 + worldTip.x() * 0.40;
                double clashY = worldHilt.y() * 0.60 + worldTip.y() * 0.40;
                double clashZ = worldHilt.z() * 0.60 + worldTip.z() * 0.40;
                TERRAIN_DEBRIS.spawnParryBurst(
                        clashX, clashY, clashZ, sample.renderYawDeg(), nowMs ^ 0x9A2277L);
            }
            prevParryAlpha = parryAlpha;
            // Rising edge of hit flinch -> crisp 3-way golden posture-impact spark spray at torso.
            // A hit landing during stagger-kneel is a punish/critical hit: it
            // detonates a platinum parry-cross flash plus a white-hot spark
            // burst at the chest instead of the modest 3-way spray.
            if (hitFlinchAlpha > prevHitFlinchAlpha + 0.15f) {
                double hitX = rx + chestLocalX;
                double hitY = ry + chestLocalY;
                double hitZ = rz + chestLocalZ;
                if (staggerMotion) {
                    TERRAIN_DEBRIS.spawnParryBurst(
                            hitX, hitY, hitZ, sample.renderYawDeg(), nowMs ^ 0xC171CA1L);
                    TERRAIN_DEBRIS.spawnImpactSparks(
                            hitX, hitY, hitZ, reduceMotion ? 10 : 24, true, nowMs ^ 0xC172B2L);
                } else {
                    double rad = Math.toRadians(sample.renderYawDeg());
                    double fwdX = -Math.sin(rad);
                    double fwdZ = Math.cos(rad);
                    double rightX = Math.cos(rad);
                    double rightZ = Math.sin(rad);
                    int perFan = reduceMotion ? 2 : 6;
                    TERRAIN_DEBRIS.spawnDragSparks(
                            hitX, hitY, hitZ, fwdX * 4.2, 2.6, fwdZ * 4.2, perFan, nowMs ^ 0x51A7CEL);
                    TERRAIN_DEBRIS.spawnDragSparks(
                            hitX, hitY, hitZ, (fwdX * 0.7 + rightX * 0.75) * 4.0, 2.4, (fwdZ * 0.7 + rightZ * 0.75) * 4.0, perFan, nowMs ^ 0x73B91FL);
                    TERRAIN_DEBRIS.spawnDragSparks(
                            hitX, hitY, hitZ, (fwdX * 0.7 - rightX * 0.75) * 4.0, 2.4, (fwdZ * 0.7 - rightZ * 0.75) * 4.0, perFan, nowMs ^ 0x9D4E21L);
                }
            }
            prevHitFlinchAlpha = hitFlinchAlpha;

            lastEventSeq = sample.eventSeq();
            prevMotionId = currMotionId;
            prevMotionDurationMs = currDurationMs;
            lastFrameMs = nowMs;
            if (!backwardElapsedJump) {
                prevImpactFrame = impactNow;
                prevMotionElapsedMs = currElapsedMs;
                prevSlashActive = ribbonSlashActive;
            }
            hasPrevMotionFrame = true;

            // Step terrain debris & snapshot all VFX collections for lock-free submission.
            TERRAIN_DEBRIS.step(dtSec, ry);
            ribbonQuads = SLASH_TRAIL.buildRibbonQuads(nowMs, phase2, 360L);
            lastTrailQuadCount = ribbonQuads.size();
            fissures = SLASH_TRAIL.activeFissures(nowMs);
            shockwaveRings = SLASH_TRAIL.activeShockwaves(nowMs);
            debrisFragments = TERRAIN_DEBRIS.fragments();
            debrisSparks = TERRAIN_DEBRIS.sparks();
            debrisDecals = TERRAIN_DEBRIS.activeDecals(nowMs);
            parryCrossFlash = TERRAIN_DEBRIS.latestParryCrossFlash();
            groundTint = lastGroundBlockTint;
            lastDebrisCount = debrisFragments.size() + debrisSparks.size() + debrisDecals.size();
        }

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
        final PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();

        // Pass 0: Tight per-foot sabaton contact AO + grounded stance shadow disc.
        final boolean airborne = sample.snapshot().isAirborne();
        final float lfX = lFootLocalX;
        final float lfZ = lFootLocalZ;
        final float rfX = rFootLocalX;
        final float rfZ = rFootLocalZ;
        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.entityTranslucent(CombatWorldVfxRenderer.DECAL_ATLAS_TEX),
                (pose, vc) -> submitGroundContactShadow(pose, vc, relX, relY, relZ, lfX, lfZ, rfX, rfZ, airborne));

        // Pass 1 & 2: V3 glTF Skinned Mesh (Pass A Multi-Light PBR Base + Pass A2 Sheen + Pass B Emissive).
        // FULLBRIGHT_LIGHT keeps software PBR shadows & metallic contrast uncrushed by night-time sky lightmaps.
        RenderParams gltfParams =
                new RenderParams(
                        relX,
                        relY,
                        relZ,
                        FULLBRIGHT_LIGHT,
                        phase2,
                        emissiveBoost,
                        bladeIgnitionWave,
                        stanceBroken,
                        parryAlpha,
                        chestLocalX,
                        chestLocalY,
                        chestLocalZ,
                        hiltLocalX,
                        hiltLocalY,
                        hiltLocalZ,
                        tipLocalX,
                        tipLocalY,
                        tipLocalZ,
                        nowMs);
        // V3.15 extreme close-up guard: skip only the glTF model when the
        // camera is inside 1.55m of the boss centre (relY + 1.9).
        double bossCenterDy = relY + 1.9;
        boolean insideBossNearPlane =
                relX * relX + bossCenterDy * bossCenterDy + relZ * relZ < 1.55 * 1.55;
        if (!insideBossNearPlane) {
            GltfMeshRenderer.render(
                    rt.model, rt.skinnedBuffers, rt.textures, collector, poseStack, gltfParams);
        }

        // Pass 3: Ground Fissure Decals & Shockwave Rings.
        if (!fissures.isEmpty()) {
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) -> submitFissures(pose, vc, fissures, camX, camY, camZ, nowMs, false));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) -> submitFissures(pose, vc, fissures, camX, camY, camZ, nowMs, true));
        }
        if (!shockwaveRings.isEmpty()) {
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.lightning(),
                    (pose, vc) -> submitShockwaveRingsAdditive(pose, vc, shockwaveRings, camX, camY, camZ, nowMs));
        }

        // Pass 4: Physical Terrain Debris, Spark Streaks, Crater Decals & Parry Cross Flash.
        AshvaldTerrainDebrisRenderer.render(
                collector,
                poseStack,
                debrisFragments,
                debrisSparks,
                debrisDecals,
                parryCrossFlash,
                camX,
                camY,
                camZ,
                packedLight,
                groundTint,
                nowMs);

        // Pass 5 (V3.20): pure additive 4-band incandescent crescent on
        // RenderTypes.lightning() (BlendFunction.LIGHTNING, SRC_ALPHA/ONE),
        // disjoint edge-to-edge strips over a sleek hollow crescent. The
        // former translucent muddy backing pass is deleted entirely.
        if (!ribbonQuads.isEmpty()) {
            final double ribbonFloorY = ry + 0.16;
            final float ribbonTrailFade = trailFade;
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.lightning(),
                    (pose, vc) -> submitSlashRibbonsAdditive(pose, vc, ribbonQuads, camX, camY, camZ, ribbonFloorY, ribbonTrailFade, phase2));
        }

        // Pass 6: Phase-2 socket-anchored molten black-flame & rising ember sparks.
        // V3.40: during MOTION_PHASE2_IGNITE, drive flames progressively by rawIgnitionWave
        // even before FLAG_MOLTEN_IGNITED flips so the whole body & blade visibly ignite upward.
        boolean awakeningIgnite = sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE;
        if ((awakeningIgnite && rawIgnitionWave > 0.03f) || (phase2 && (rawIgnitionWave > 0.05f || sample.phase() >= 2))) {
            final Vec3f bladeGuardRel =
                    new Vec3f(
                            (float) (relX + hiltLocalX),
                            (float) (relY + hiltLocalY),
                            (float) (relZ + hiltLocalZ));
            final Vec3f bladeTipRel =
                    new Vec3f(
                            (float) (relX + tipLocalX),
                            (float) (relY + tipLocalY),
                            (float) (relZ + tipLocalZ));
            final Vec3f chestCoreRel =
                    new Vec3f(
                            (float) (relX + chestLocalX),
                            (float) (relY + chestLocalY),
                            (float) (relZ + chestLocalZ));
            final Vec3f headVisorRel =
                    new Vec3f(
                            (float) (relX + headVisorLocalX),
                            (float) (relY + headVisorLocalY),
                            (float) (relZ + headVisorLocalZ));
            final float finalWave = bladeIgnitionWave;
            final boolean finalP2 = !awakeningIgnite && sample.phase() >= 2;
            // Dark soot-crimson outer black-flame shroud along the greatsword & furnace.
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityTranslucent(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) ->
                            submitMoltenSocketFlames(
                                    pose,
                                    vc,
                                    chestCoreRel,
                                    headVisorRel,
                                    bladeGuardRel,
                                    bladeTipRel,
                                    finalWave,
                                    finalP2,
                                    nowMs,
                                    reduceMotion,
                                    true));
            // Incandescent molten core flame wisps & rising embers.
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) ->
                            submitMoltenSocketFlames(
                                    pose,
                                    vc,
                                    chestCoreRel,
                                    headVisorRel,
                                    bladeGuardRel,
                                    bladeTipRel,
                                    finalWave,
                                    finalP2,
                                    nowMs,
                                    reduceMotion,
                                    false));
        }

        // Pass 6b (V3.11): Phase-2 greatsword constant-ignition aura. Unlike
        // Pass 6 this is NOT gated on the ignition wave or sample phase -- it
        // draws every frame phase2 holds, as a guaranteed read that the blade
        // is burning (05/06 P0: sword ignites at 55% HP) from any camera angle:
        // a thin camera-facing 2-layer shell slip (warm gold core inside a
        // wavering molten-orange-to-deep-red flame edge) hugging the blade
        // from hilt.lerp(tip, 0.20) to the tip. Deliberately narrow
        // (outer half-width <= ~0.21m) so the blade never blows out white.
        // phase>=2 (the HP<=55% transition snapshot) also ignites immediately,
        // even in the frames before the molten flag flips.
        final float swordAuraIntensity = awakeningIgnite ? bladeIgnitionWave : ((phase2 || sample.phase() >= 2) ? 1.0f : 0.0f);
        if (swordAuraIntensity > 0.03f) {
            final Vec3f auraHiltRel =
                    new Vec3f(
                            (float) (relX + hiltLocalX),
                            (float) (relY + hiltLocalY),
                            (float) (relZ + hiltLocalZ));
            final Vec3f auraTipRel =
                    new Vec3f(
                            (float) (relX + tipLocalX),
                            (float) (relY + tipLocalY),
                            (float) (relZ + tipLocalZ));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(CombatWorldVfxRenderer.DECAL_ATLAS_TEX),
                    (pose, vc) -> submitPhase2SwordBurnAura(pose, vc, auraHiltRel, auraTipRel, nowMs, reduceMotion, swordAuraIntensity));
        }
    }

    /** High-opacity per-foot contact AO discs + broad stance shadow under Ashvald's sabatons. */
    private static void submitGroundContactShadow(
            PoseStack.Pose pose,
            VertexConsumer vc,
            double relX,
            double relY,
            double relZ,
            float lFootLocalX,
            float lFootLocalZ,
            float rFootLocalX,
            float rFootLocalZ,
            boolean airborne) {
        float scale = airborne ? 0.55f : 1.0f;
        float yBase = (float) relY + 0.010f;
        // Broad stance silhouette shadow bridging both legs.
        emitShadowDisc(pose, vc, (float) relX, yBase, (float) relZ, 1.05f * scale, 2.05f * scale, airborne ? 62 : 138, airborne ? 28 : 70, 24);
        if (!airborne) {
            // Tight 88% alpha contact AO hugging each sabaton directly onto the arena floor.
            emitShadowDisc(pose, vc, (float) relX + lFootLocalX, yBase + 0.002f, (float) relZ + lFootLocalZ, 0.44f, 0.88f, 224, 132, 16);
            emitShadowDisc(pose, vc, (float) relX + rFootLocalX, yBase + 0.002f, (float) relZ + rFootLocalZ, 0.44f, 0.88f, 224, 132, 16);
        }
    }

    private static void emitShadowDisc(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float y,
            float cz,
            float rMid,
            float rOuter,
            int aCore,
            int aMid,
            int segs) {
        float whiteU = 224.5f / 256.0f;
        float whiteV = 160.5f / 256.0f;
        for (int i = 0; i < segs; i++) {
            double a0 = (Math.PI * 2.0 * i) / segs;
            double a1 = (Math.PI * 2.0 * (i + 1)) / segs;
            float c0 = (float) Math.cos(a0);
            float s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1);
            float s1 = (float) Math.sin(a1);
            // CCW winding viewed from +Y so geometric front-face matches (0, 1, 0) normal for Iris shaders.
            emitRawVertex(pose, vc, cx, y, cz, 4, 4, 7, aCore, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c1 * rMid, y, cz + s1 * rMid, 4, 4, 7, aMid, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c0 * rMid, y, cz + s0 * rMid, 4, 4, 7, aMid, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx, y, cz, 4, 4, 7, aCore, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c1 * rMid, y, cz + s1 * rMid, 4, 4, 7, aMid, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c1 * rOuter, y, cz + s1 * rOuter, 4, 4, 7, 0, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c0 * rOuter, y, cz + s0 * rOuter, 4, 4, 7, 0, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, cx + c0 * rMid, y, cz + s0 * rMid, 4, 4, 7, aMid, whiteU, whiteV, 0.0f, 1.0f, 0.0f, FULLBRIGHT_LIGHT);
        }
    }

    private static void resetEncounterTracking(UUID entityUuid) {
        ANIM_CONTROLLER.reset();
        CAPE_PHYSICS.reset();
        SLASH_TRAIL.clear();
        TERRAIN_DEBRIS.clear();
        lastEntityUuid = entityUuid;
        hasPrevTransform = false;
        lastEventSeq = Integer.MIN_VALUE;
        prevImpactFrame = false;
        igniteBurstFired = false;
        maxRecordedElapsedMs = Integer.MIN_VALUE;
        lastTrailQuadCount = 0;
        lastDebrisCount = 0;
        prevMotionId = Integer.MIN_VALUE;
        prevSlashActive = false;
        lastSlashSampleMs = 0L;
        hasPrevMotionFrame = false;
        lastImpactFxMotionId = Integer.MIN_VALUE;
        lastImpactFxElapsedMs = Integer.MIN_VALUE;
        lastDragFxMs = 0L;
        prevParryAlpha = 0.0f;
        prevHitFlinchAlpha = 0.0f;
        hasPrevSwordTip = false;
        if (gltfRuntime != null) {
            gltfRuntime.lastEffectiveMotionId = Integer.MIN_VALUE;
            gltfRuntime.hasBlendedBase = false;
            gltfRuntime.hasBlendFromSnapshot = false;
            gltfRuntime.capeLungeMix = 0.0f;
        }
    }

    // =========================================================================
    // Safe V2 Procedural Fallback (only when ashvald_elden.glb is unavailable)
    // =========================================================================

    private static void renderLegacyV2(
            Minecraft client,
            LevelRenderContext ctx,
            SubmitNodeCollector collector,
            Vec3 camPos,
            RenderSample sample,
            long nowMs,
            boolean reduceMotion) {
        double rx = sample.renderX();
        double ry = sample.renderY();
        double rz = sample.renderZ();
        EvaluatedSkeleton skeleton;
        MotionSample motion;
        List<TrailQuad> ribbonQuads;
        List<GroundFissure> fissures;
        List<RockDebris> debrisList;
        List<ShockwaveRing> shockwaveRings;
        float trailFade = 1.0f;

        synchronized (AshvaldBossRenderer.class) {
            UUID entityUuid = sample.snapshot().entityUuid();
            if (entityUuid != null && !entityUuid.equals(lastEntityUuid)) {
                resetEncounterTracking(entityUuid);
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
                moveSpeed = Math.max(moveSpeed, (float) (Math.hypot(dx, dz) / dtSec));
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
            CAPE_PHYSICS.step(dtSec, moveSpeed, yawVelDeg, vertVel, motion.swordWindForce(), reduceMotion);
            CAPE_PHYSICS.applyTo(motion.bonePoses());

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

            boolean slashActive = motion.slashActive();
            boolean molten = sample.moltenIgnited();
            int currMotionId = sample.motionId();
            int currElapsedMs = sample.motionElapsedMs();
            int currDurationMs = sample.motionDurationMs();

            boolean motionReset =
                    hasPrevMotionFrame
                            && (prevMotionId != currMotionId || currElapsedMs < prevMotionElapsedMs - 40);
            Vec3f impactMidpoint = null;
            double impactGroundY = ry;
            int impactElapsedMs = currElapsedMs;
            if (motionReset) {
                SLASH_TRAIL.clearTrail();
                prevImpactFrame = false;
                lastTrailQuadCount = 0;
                maxRecordedElapsedMs = Integer.MIN_VALUE;
            }
            // V3.11 charge suppression (legacy twin of the glTF guard above):
            // no ribbon at all during idle/walk-drag or an attack windup.
            if (currMotionId == BossRenderSnapshot.MOTION_IDLE
                    || currMotionId == BossRenderSnapshot.MOTION_WALK_DRAG
                    || isPreSlashChargePhase(currMotionId, sample.motionProgress())) {
                SLASH_TRAIL.clearTrail();
                lastSlashSampleMs = 0L;
            }
            boolean backwardElapsedJump =
                    !motionReset
                            && currMotionId >= 2
                            && maxRecordedElapsedMs != Integer.MIN_VALUE
                            && currElapsedMs < maxRecordedElapsedMs;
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
                    long subTs = lastFrameMs + Math.round((nowMs - lastFrameMs) * (double) frac);
                    boolean subSlashActive =
                            sub.slashActive()
                                    || (currMotionId != BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                                            && sub.impactFrame()
                                            && impactMidpoint == null
                                            && prevSlashActive);
                    boolean backwardSub =
                            currMotionId >= 2
                                    && maxRecordedElapsedMs != Integer.MIN_VALUE
                                    && sub.elapsedMs() < maxRecordedElapsedMs;
                    if (!backwardSub) {
                        if (subSlashActive && !prevSampleSlashActive) {
                            SLASH_TRAIL.clearTrail();
                        }
                        prevSampleSlashActive = subSlashActive;
                        SLASH_TRAIL.recordSwordSample(guardWorld, tipWorld, subTs, subSlashActive, molten);
                        if (subSlashActive) {
                            lastSlashSampleMs = subTs;
                        }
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
            boolean endSwing =
                    currMotionId != BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                            && prevSlashActive
                            && !motionReset
                            && motion.impactFrame();
            boolean finalSlashActive = slashActive || endSwing;
            if (!backwardElapsedJump) {
                if (finalSlashActive && !prevSampleSlashActive) {
                    SLASH_TRAIL.clearTrail();
                }
                prevSampleSlashActive = finalSlashActive;
                if (finalSlashActive) {
                    SLASH_TRAIL.recordSwordSample(worldGuard, worldTip, nowMs, true, molten);
                    SLASH_TRAIL.updateLatestSwordSample(worldGuard, worldTip, nowMs, molten);
                    lastSlashSampleMs = nowMs;
                }
            }
            // Same finished-swing trail lifecycle as the glTF path (60ms quadratic for delayed_cleave, 55ms linear otherwise).
            long legacyFadeWindowMs = currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE ? 60L : 55L;
            if (!finalSlashActive && lastSlashSampleMs > 0L) {
                float lin = Math.clamp(1.0f - (nowMs - lastSlashSampleMs) / (float) legacyFadeWindowMs, 0.0f, 1.0f);
                trailFade = currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE ? lin * lin : lin;
            } else {
                trailFade = 1.0f;
            }
            if (!finalSlashActive
                    && (!motion.impactFrame() || currMotionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE)
                    && lastSlashSampleMs > 0L
                    && (nowMs - lastSlashSampleMs) > legacyFadeWindowMs) {
                SLASH_TRAIL.clearTrail();
                lastSlashSampleMs = 0L;
            }
            if (currMotionId >= 2 && currElapsedMs > maxRecordedElapsedMs) {
                maxRecordedElapsedMs = currElapsedMs;
            }
            boolean eventTriggered =
                    sample.eventSeq() != lastEventSeq && lastEventSeq != Integer.MIN_VALUE;
            boolean impactRising = motion.impactFrame() && !prevImpactFrame;
            boolean impactCrossed = impactMidpoint != null;
            boolean eventImpact = eventTriggered && (sample.slashBurst() || motion.impactFrame());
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
                if (currMotionId != BossRenderSnapshot.MOTION_PHASE2_IGNITE) {
                    SLASH_TRAIL.spawnGroundFissure(
                            impactX,
                            groundY + 0.018,
                            impactZ,
                            fkYawDeg,
                            molten ? 5.8f : 4.2f,
                            molten ? 1.45f : 1.05f,
                            nowMs,
                            molten ? 2_400L : 1_800L,
                            molten);
                }
                if (molten) {
                    double debrisX = worldGuard.x() * 0.30 + worldTip.x() * 0.70;
                    double debrisZ = worldGuard.z() * 0.30 + worldTip.z() * 0.70;
                    SLASH_TRAIL.spawnDebrisBurst(
                            debrisX,
                            groundY + 0.15,
                            debrisZ,
                            reduceMotion ? 1 : 2,
                            0.35f,
                            true,
                            nowMs ^ (sample.eventSeq() * 31L));
                }
                SLASH_TRAIL.spawnShockwaveRing(
                        impactX,
                        groundY + 0.028,
                        impactZ,
                        0.6f,
                        molten ? 7.5f : 5.5f,
                        molten ? 1.15f : 0.8f,
                        nowMs,
                        molten ? 850L : 700L,
                        molten);
                lastImpactFxMotionId = currMotionId;
                lastImpactFxElapsedMs = impactMidpoint != null ? impactElapsedMs : currElapsedMs;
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

            SLASH_TRAIL.stepDebris(dtSec);
            ribbonQuads = SLASH_TRAIL.buildRibbonQuads(nowMs, molten, 360L);
            fissures = SLASH_TRAIL.activeFissures(nowMs);
            debrisList = SLASH_TRAIL.activeDebris();
            shockwaveRings = SLASH_TRAIL.activeShockwaves(nowMs);
            lastDebrisCount = debrisList.size();
        }

        final boolean phase2 = sample.moltenIgnited();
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
        PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();

        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                (pose, vc) ->
                        submitArmorPass(pose, vc, finalSkeleton, relX, relY, relZ, packedLight, phase2));
        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                (pose, vc) ->
                        submitEmissivePass(
                                pose, vc, finalSkeleton, relX, relY, relZ, emissiveBoost, ignitionWave, phase2, nowMs));
        if (!fissures.isEmpty()) {
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) -> submitFissures(pose, vc, fissures, camX, camY, camZ, nowMs, false));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) -> submitFissures(pose, vc, fissures, camX, camY, camZ, nowMs, true));
        }
        if (!shockwaveRings.isEmpty()) {
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.lightning(),
                    (pose, vc) -> submitShockwaveRingsAdditive(pose, vc, shockwaveRings, camX, camY, camZ, nowMs));
        }
        if (!debrisList.isEmpty()) {
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) -> submitDebris(pose, vc, debrisList, camX, camY, camZ, packedLight, false));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) -> submitDebris(pose, vc, debrisList, camX, camY, camZ, FULLBRIGHT_LIGHT, true));
        }
        if (!ribbonQuads.isEmpty()) {
            final double legacyFloorY = ry + 0.16;
            final float ribbonTrailFade = trailFade;
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.lightning(),
                    (pose, vc) -> submitSlashRibbonsAdditive(pose, vc, ribbonQuads, camX, camY, camZ, legacyFloorY, ribbonTrailFade, phase2));
        }
        if (phase2 && (ignitionWave > 0.05f || sample.phase() >= 2)) {
            Vec3f chestLocal = finalSkeleton.position(BoneId.SPINE_UPPER);
            Vec3f headLocal = finalSkeleton.position(BoneId.HEAD);
            Vec3f chestRel =
                    new Vec3f(
                            (float) (relX + (chestLocal != null ? chestLocal.x() : 0f)),
                            (float) (relY + (chestLocal != null ? chestLocal.y() : 2.5f)),
                            (float) (relZ + (chestLocal != null ? chestLocal.z() : 0f)));
            Vec3f headRel =
                    new Vec3f(
                            (float) (relX + (headLocal != null ? headLocal.x() : 0f)),
                            (float) (relY + (headLocal != null ? headLocal.y() : 3.5f)),
                            (float) (relZ + (headLocal != null ? headLocal.z() : 0f)));
            Vec3f guardRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordGuard().x()),
                            (float) (relY + finalSkeleton.swordGuard().y()),
                            (float) (relZ + finalSkeleton.swordGuard().z()));
            Vec3f tipRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordTip().x()),
                            (float) (relY + finalSkeleton.swordTip().y()),
                            (float) (relZ + finalSkeleton.swordTip().z()));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) ->
                            submitMoltenSocketFlames(
                                    pose, vc, chestRel, headRel, guardRel, tipRel,
                                    ignitionWave, sample.phase() >= 2, nowMs, reduceMotion, false));
        }
        // V3.11 legacy-fallback twin of the glTF Pass 6b aura: every phase2
        // frame (molten flag or phase>=2 transition), regardless of the
        // ignition-wave/phase gating above.
        if (phase2 || sample.phase() >= 2) {
            Vec3f auraGuardRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordGuard().x()),
                            (float) (relY + finalSkeleton.swordGuard().y()),
                            (float) (relZ + finalSkeleton.swordGuard().z()));
            Vec3f auraTipRel =
                    new Vec3f(
                            (float) (relX + finalSkeleton.swordTip().x()),
                            (float) (relY + finalSkeleton.swordTip().y()),
                            (float) (relZ + finalSkeleton.swordTip().z()));
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(CombatWorldVfxRenderer.DECAL_ATLAS_TEX),
                    (pose, vc) -> submitPhase2SwordBurnAura(pose, vc, auraGuardRel, auraTipRel, nowMs, reduceMotion, 1.0f));
        }
    }

    // =========================================================================
    // Shared VFX & Fallback Geometry Emitters
    // =========================================================================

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

    private static int applyPseudoPbr(int argb, Vec3f n, Vec3f viewDir, boolean phase2) {
        if (n.length() < 1e-6f || viewDir.length() < 1e-6f) {
            return argb;
        }
        float diff = Math.max(0.0f, n.x() * KEY_LIGHT_DIR.x() + n.y() * KEY_LIGHT_DIR.y() + n.z() * KEY_LIGHT_DIR.z());
        float shade = (phase2 ? 0.72f : 0.58f) + 0.54f * diff;
        float downFacing = Math.clamp(-n.y(), 0.0f, 1.0f);
        float bounceR = phase2 ? 1.0f : 0.36f;
        float bounceG = phase2 ? 0.38f : 0.39f;
        float bounceB = phase2 ? 0.08f : 0.45f;
        float bounceAmt = phase2 ? 0.55f * (float) Math.pow(downFacing, 1.4) : 0.14f * downFacing;

        float ndv = Math.abs(n.x() * viewDir.x() + n.y() * viewDir.y() + n.z() * viewDir.z());
        float rim = (float) Math.pow(Math.clamp(1.0f - ndv, 0.0f, 1.0f), 2.6);
        float rimR = phase2 ? 1.0f : 0.58f;
        float rimG = phase2 ? 0.58f : 0.64f;
        float rimB = phase2 ? 0.24f : 0.74f;
        float rimAmt = (phase2 ? 0.90f : 0.44f) * rim;

        int a = (argb >>> 24) & 0xFF;
        float r = ((argb >>> 16) & 0xFF) / 255.0f * shade;
        float g = ((argb >>> 8) & 0xFF) / 255.0f * shade;
        float b = (argb & 0xFF) / 255.0f * shade;
        if (phase2) {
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

    /**
     * V3.35 Pass 5: TRUE ADDITIVE 4-band blazing volcanic crescent on
     * {@code RenderTypes.lightning()} ({@code BlendFunction.LIGHTNING} =
     * SRC_ALPHA/ONE, {@code DefaultVertexFormat.POSITION_COLOR}). Runs the
     * raw guards and hollow-crescent reshape, then splits each quad radially
     * across {@code [ib, ot]} into 4 disjoint, edge-to-edge stitched strips
     * (s = 0.00 / 0.20 / 0.62 / 0.88 / 1.00, zero overlap): an invisible
     * inner feather, the deep volcanic crimson band, the striated fiery
     * molten-orange body, a razor incandescent gold-amber outer spine,
     * and an invisible outer feather. Pure saturated volcanic fire (B = 0
     * across crimson and body) eliminates milky cream-peach washout while
     * giving both Sweep #1 and reverse-cleave Sweep #2 unmistakable Elden
     * Ring flame presence. Sets {@code lastTrailQuadCount}.
     */
    private static void submitSlashRibbonsAdditive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<TrailQuad> quads,
            double camX,
            double camY,
            double camZ,
            double floorY,
            float trailFade,
            boolean phase2) {
        float fade = Math.clamp(trailFade, 0.0f, 1.0f);
        float minRelY = (float) (floorY - camY);
        int inR = 204;
        int inG = 8;
        int inB = 0;
        int outR = 255;
        int outG = 84;
        int outB = 0;
        int drawn = 0;
        int dominantFaceSign = 0;
        for (int i = 0; i < quads.size(); i++) {
            TrailQuad q = quads.get(i);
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
            float u0 = q.u0();
            float u1 = q.u1();
            float bodyEnv0 = slashSmoothstep(0.0f, 0.14f, u0);
            float bodyEnv1 = slashSmoothstep(0.0f, 0.14f, u1);
            float wisp0 = 0.64f
                    + 0.22f * (float) Math.sin(u0 * 31.0f + (phase2 ? 1.3f : 0.4f))
                    + 0.14f * (float) Math.sin(u0 * 71.0f - (phase2 ? 2.1f : 0.9f));
            float wisp1 = 0.64f
                    + 0.22f * (float) Math.sin(u1 * 31.0f + (phase2 ? 1.3f : 0.4f))
                    + 0.14f * (float) Math.sin(u1 * 71.0f - (phase2 ? 2.1f : 0.9f));
            float coreEnv0 = slashSmoothstep(0.06f, 0.24f, u0);
            float coreEnv1 = slashSmoothstep(0.06f, 0.24f, u1);
            int aCrimson0 = Math.clamp(Math.round((phase2 ? 148f : 140f) * bodyEnv0 * aOld * fade), 0, 255);
            int aCrimson1 = Math.clamp(Math.round((phase2 ? 148f : 140f) * bodyEnv1 * aNew * fade), 0, 255);
            int aBody0 = Math.clamp(Math.round((phase2 ? 250f : 244f) * bodyEnv0 * aOld * fade * wisp0), 0, 255);
            int aBody1 = Math.clamp(Math.round((phase2 ? 250f : 244f) * bodyEnv1 * aNew * fade * wisp1), 0, 255);
            int aCore0 = Math.clamp(Math.round((phase2 ? 255f : 252f) * coreEnv0 * aOld * fade), 0, 255);
            int aCore1 = Math.clamp(Math.round((phase2 ? 255f : 252f) * coreEnv1 * aNew * fade), 0, 255);
            if (Math.max(Math.max(Math.max(aCrimson0, aBody0), Math.max(aCrimson1, aBody1)), Math.max(aCore0, aCore1)) <= 2) {
                continue;
            }
            int crimson0Rgb = slashCrimsonRgb(u0);
            int crimson1Rgb = slashCrimsonRgb(u1);
            int body0Rgb = slashBodyRgb(u0);
            int body1Rgb = slashBodyRgb(u1);
            int core0Rgb = slashCoreRgb(u0);
            int core1Rgb = slashCoreRgb(u1);
            int crimson0R = (crimson0Rgb >>> 16) & 0xFF;
            int crimson0G = (crimson0Rgb >>> 8) & 0xFF;
            int crimson0B = crimson0Rgb & 0xFF;
            int crimson1R = (crimson1Rgb >>> 16) & 0xFF;
            int crimson1G = (crimson1Rgb >>> 8) & 0xFF;
            int crimson1B = crimson1Rgb & 0xFF;
            int body0R = (body0Rgb >>> 16) & 0xFF;
            int body0G = (body0Rgb >>> 8) & 0xFF;
            int body0B = body0Rgb & 0xFF;
            int body1R = (body1Rgb >>> 16) & 0xFF;
            int body1G = (body1Rgb >>> 8) & 0xFF;
            int body1B = body1Rgb & 0xFF;
            int core0R = (core0Rgb >>> 16) & 0xFF;
            int core0G = (core0Rgb >>> 8) & 0xFF;
            int core0B = core0Rgb & 0xFF;
            int core1R = (core1Rgb >>> 16) & 0xFF;
            int core1G = (core1Rgb >>> 8) & 0xFF;
            int core1B = core1Rgb & 0xFF;

            float b0x = (float) (q.b0().x() - camX);
            float b0y = Math.max(minRelY, (float) (q.b0().y() - camY));
            float b0z = (float) (q.b0().z() - camZ);
            float t0x = (float) (q.t0().x() - camX);
            float t0y = Math.max(minRelY, (float) (q.t0().y() - camY));
            float t0z = (float) (q.t0().z() - camZ);
            float t1x = (float) (q.t1().x() - camX);
            float t1y = Math.max(minRelY, (float) (q.t1().y() - camY));
            float t1z = (float) (q.t1().z() - camZ);
            float b1x = (float) (q.b1().x() - camX);
            float b1y = Math.max(minRelY, (float) (q.b1().y() - camY));
            float b1z = (float) (q.b1().z() - camZ);

            if (!Float.isFinite(b0x) || !Float.isFinite(b0y) || !Float.isFinite(b0z)
                    || !Float.isFinite(t0x) || !Float.isFinite(t0y) || !Float.isFinite(t0z)
                    || !Float.isFinite(t1x) || !Float.isFinite(t1y) || !Float.isFinite(t1z)
                    || !Float.isFinite(b1x) || !Float.isFinite(b1y) || !Float.isFinite(b1z)) {
                continue;
            }
            if (i > 0) {
                TrailQuad prevQ = quads.get(i - 1);
                float pb0x = (float) (prevQ.b0().x() - camX);
                float pb0y = Math.max(minRelY, (float) (prevQ.b0().y() - camY));
                float pb0z = (float) (prevQ.b0().z() - camZ);
                float pt0x = (float) (prevQ.t0().x() - camX);
                float pt0y = Math.max(minRelY, (float) (prevQ.t0().y() - camY));
                float pt0z = (float) (prevQ.t0().z() - camZ);
                float pt1x = (float) (prevQ.t1().x() - camX);
                float pt1y = Math.max(minRelY, (float) (prevQ.t1().y() - camY));
                float pt1z = (float) (prevQ.t1().z() - camZ);
                float pb1x = (float) (prevQ.b1().x() - camX);
                float pb1z = (float) (prevQ.b1().z() - camZ);
                float jumpTipX = t0x - pt1x;
                float jumpTipY = t0y - pt1y;
                float jumpTipZ = t0z - pt1z;
                float jumpBaseX = b0x - pb1x;
                float jumpBaseY = b0y - Math.max(minRelY, (float) (prevQ.b1().y() - camY));
                float jumpBaseZ = b0z - pb1z;
                if (jumpTipX * jumpTipX + jumpTipY * jumpTipY + jumpTipZ * jumpTipZ > 6.25f
                        || jumpBaseX * jumpBaseX + jumpBaseY * jumpBaseY + jumpBaseZ * jumpBaseZ > 6.25f) {
                    continue;
                }
                float axX = t0x - b0x;
                float axY = t0y - b0y;
                float axZ = t0z - b0z;
                float apX = pt0x - pb0x;
                float apY = pt0y - pb0y;
                float apZ = pt0z - pb0z;
                float axLen = (float) Math.sqrt(axX * axX + axY * axY + axZ * axZ);
                float apLen = (float) Math.sqrt(apX * apX + apY * apY + apZ * apZ);
                if (axLen > 1e-3f && apLen > 1e-3f
                        && (axX * apX + axY * apY + axZ * apZ) / (axLen * apLen) < 0.0f) {
                    continue;
                }
                float sgX = t1x - t0x;
                float sgY = t1y - t0y;
                float sgZ = t1z - t0z;
                float spX = pt1x - pt0x;
                float spY = pt1y - pt0y;
                float spZ = pt1z - pt0z;
                float sgLen = (float) Math.sqrt(sgX * sgX + sgY * sgY + sgZ * sgZ);
                float spLen = (float) Math.sqrt(spX * spX + spY * spY + spZ * spZ);
                if (sgLen > 1e-3f && spLen > 1e-3f
                        && (sgX * spX + sgY * spY + sgZ * spZ) / (sgLen * spLen) < -0.65f) {
                    continue;
                }
            }
            float tipDx = t1x - t0x;
            float tipDy = t1y - t0y;
            float tipDz = t1z - t0z;
            float tipDist = (float) Math.sqrt(tipDx * tipDx + tipDy * tipDy + tipDz * tipDz);
            if (tipDist < 0.02f) {
                continue;
            }
            float bowE0x = t0x - b0x;
            float bowE0y = t0y - b0y;
            float bowE0z = t0z - b0z;
            float bowE1x = t1x - b1x;
            float bowE1y = t1y - b1y;
            float bowE1z = t1z - b1z;
            float bowLen0 = (float) Math.sqrt(bowE0x * bowE0x + bowE0y * bowE0y + bowE0z * bowE0z);
            float bowLen1 = (float) Math.sqrt(bowE1x * bowE1x + bowE1y * bowE1y + bowE1z * bowE1z);
            if (bowLen0 < 1e-4f || bowLen1 < 1e-4f) {
                continue;
            }
            float bowEdgeDot =
                    (bowE0x * bowE1x + bowE0y * bowE1y + bowE0z * bowE1z) / (bowLen0 * bowLen1);
            if (bowEdgeDot < 0.25f) {
                continue;
            }
            float ib0x = b0x + (t0x - b0x) * crescentInnerFrac(q.u0());
            float ib0y = Math.max(minRelY, b0y + (t0y - b0y) * crescentInnerFrac(q.u0()));
            float ib0z = b0z + (t0z - b0z) * crescentInnerFrac(q.u0());
            float ot0x = b0x + (t0x - b0x) * crescentOuterFrac(q.u0());
            float ot0y = Math.max(minRelY, b0y + (t0y - b0y) * crescentOuterFrac(q.u0()));
            float ot0z = b0z + (t0z - b0z) * crescentOuterFrac(q.u0());
            float ib1x = b1x + (t1x - b1x) * crescentInnerFrac(q.u1());
            float ib1y = Math.max(minRelY, b1y + (t1y - b1y) * crescentInnerFrac(q.u1()));
            float ib1z = b1z + (t1z - b1z) * crescentInnerFrac(q.u1());
            float ot1x = b1x + (t1x - b1x) * crescentOuterFrac(q.u1());
            float ot1y = Math.max(minRelY, b1y + (t1y - b1y) * crescentOuterFrac(q.u1()));
            float ot1z = b1z + (t1z - b1z) * crescentOuterFrac(q.u1());
            float otDx = ot1x - ot0x;
            float otDy = ot1y - ot0y;
            float otDz = ot1z - ot0z;
            float otDist = (float) Math.sqrt(otDx * otDx + otDy * otDy + otDz * otDz);
            if (otDist < 0.015f) {
                continue;
            }
            // V3.34: test bow-tie self-intersection on the actual drawn crescent band [ib, ot]
            // rather than the raw hilt socket, so legitimate downward wrist-lever chops
            // (Sweep #2 0.516..0.542, ib_dot >= +0.99) render uninterrupted down to combat height.
            float ibDx = ib1x - ib0x;
            float ibDy = ib1y - ib0y;
            float ibDz = ib1z - ib0z;
            float ibDist = (float) Math.sqrt(ibDx * ibDx + ibDy * ibDy + ibDz * ibDz);
            if (ibDist > 0.05f && (otDx * ibDx + otDy * ibDy + otDz * ibDz) / (otDist * ibDist) < -0.55f) {
                continue;
            }

            float d0x = ib0x + (ot0x - ib0x) * 0.20f;
            float d0y = ib0y + (ot0y - ib0y) * 0.20f;
            float d0z = ib0z + (ot0z - ib0z) * 0.20f;
            float m0x = ib0x + (ot0x - ib0x) * 0.62f;
            float m0y = ib0y + (ot0y - ib0y) * 0.62f;
            float m0z = ib0z + (ot0z - ib0z) * 0.62f;
            float c0x = ib0x + (ot0x - ib0x) * 0.88f;
            float c0y = ib0y + (ot0y - ib0y) * 0.88f;
            float c0z = ib0z + (ot0z - ib0z) * 0.88f;
            float d1x = ib1x + (ot1x - ib1x) * 0.20f;
            float d1y = ib1y + (ot1y - ib1y) * 0.20f;
            float d1z = ib1z + (ot1z - ib1z) * 0.20f;
            float m1x = ib1x + (ot1x - ib1x) * 0.62f;
            float m1y = ib1y + (ot1y - ib1y) * 0.62f;
            float m1z = ib1z + (ot1z - ib1z) * 0.62f;
            float c1x = ib1x + (ot1x - ib1x) * 0.88f;
            float c1y = ib1y + (ot1y - ib1y) * 0.88f;
            float c1z = ib1z + (ot1z - ib1z) * 0.88f;

            float cx = 0.25f * (ib0x + ot0x + ot1x + ib1x);
            float cy = 0.25f * (ib0y + ot0y + ot1y + ib1y);
            float cz = 0.25f * (ib0z + ot0z + ot1z + ib1z);
            float e1x = ot0x - ib0x;
            float e1y = ot0y - ib0y;
            float e1z = ot0z - ib0z;
            float e2x = otDx + (ib1x - ib0x);
            float e2y = otDy + (ib1y - ib0y);
            float e2z = otDz + (ib1z - ib0z);
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float faceDot = nx * (-cx) + ny * (-cy) + nz * (-cz);
            float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nLen < 1e-4f) {
                continue;
            }
            float cLen = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
            float faceCos = cLen > 1e-4f ? faceDot / (nLen * cLen) : 0.0f;
            if (dominantFaceSign == 0) {
                if (Math.abs(faceCos) >= 0.28f) {
                    dominantFaceSign = faceCos > 0.0f ? 1 : -1;
                }
            } else if (faceCos * dominantFaceSign < -0.18f) {
                // V3.24 screen-space anti-Z-fold guard: skip quads that fold sharply
                // back over the established sweep face from the viewer's perspective.
                continue;
            }
            drawn++;
            if (faceDot >= 0.0f) {
                vc.addVertex(pose.pose(), ib0x, ib0y, ib0z).setColor(inR, inG, inB, 0);
                vc.addVertex(pose.pose(), d0x, d0y, d0z).setColor(crimson0R, crimson0G, crimson0B, aCrimson0);
                vc.addVertex(pose.pose(), d1x, d1y, d1z).setColor(crimson1R, crimson1G, crimson1B, aCrimson1);
                vc.addVertex(pose.pose(), ib1x, ib1y, ib1z).setColor(inR, inG, inB, 0);
                vc.addVertex(pose.pose(), d0x, d0y, d0z).setColor(crimson0R, crimson0G, crimson0B, aCrimson0);
                vc.addVertex(pose.pose(), m0x, m0y, m0z).setColor(body0R, body0G, body0B, aBody0);
                vc.addVertex(pose.pose(), m1x, m1y, m1z).setColor(body1R, body1G, body1B, aBody1);
                vc.addVertex(pose.pose(), d1x, d1y, d1z).setColor(crimson1R, crimson1G, crimson1B, aCrimson1);
                vc.addVertex(pose.pose(), m0x, m0y, m0z).setColor(body0R, body0G, body0B, aBody0);
                vc.addVertex(pose.pose(), c0x, c0y, c0z).setColor(core0R, core0G, core0B, aCore0);
                vc.addVertex(pose.pose(), c1x, c1y, c1z).setColor(core1R, core1G, core1B, aCore1);
                vc.addVertex(pose.pose(), m1x, m1y, m1z).setColor(body1R, body1G, body1B, aBody1);
                vc.addVertex(pose.pose(), c0x, c0y, c0z).setColor(core0R, core0G, core0B, aCore0);
                vc.addVertex(pose.pose(), ot0x, ot0y, ot0z).setColor(outR, outG, outB, 0);
                vc.addVertex(pose.pose(), ot1x, ot1y, ot1z).setColor(outR, outG, outB, 0);
                vc.addVertex(pose.pose(), c1x, c1y, c1z).setColor(core1R, core1G, core1B, aCore1);
            } else {
                vc.addVertex(pose.pose(), ib0x, ib0y, ib0z).setColor(inR, inG, inB, 0);
                vc.addVertex(pose.pose(), ib1x, ib1y, ib1z).setColor(inR, inG, inB, 0);
                vc.addVertex(pose.pose(), d1x, d1y, d1z).setColor(crimson1R, crimson1G, crimson1B, aCrimson1);
                vc.addVertex(pose.pose(), d0x, d0y, d0z).setColor(crimson0R, crimson0G, crimson0B, aCrimson0);
                vc.addVertex(pose.pose(), d0x, d0y, d0z).setColor(crimson0R, crimson0G, crimson0B, aCrimson0);
                vc.addVertex(pose.pose(), d1x, d1y, d1z).setColor(crimson1R, crimson1G, crimson1B, aCrimson1);
                vc.addVertex(pose.pose(), m1x, m1y, m1z).setColor(body1R, body1G, body1B, aBody1);
                vc.addVertex(pose.pose(), m0x, m0y, m0z).setColor(body0R, body0G, body0B, aBody0);
                vc.addVertex(pose.pose(), m0x, m0y, m0z).setColor(body0R, body0G, body0B, aBody0);
                vc.addVertex(pose.pose(), m1x, m1y, m1z).setColor(body1R, body1G, body1B, aBody1);
                vc.addVertex(pose.pose(), c1x, c1y, c1z).setColor(core1R, core1G, core1B, aCore1);
                vc.addVertex(pose.pose(), c0x, c0y, c0z).setColor(core0R, core0G, core0B, aCore0);
                vc.addVertex(pose.pose(), c0x, c0y, c0z).setColor(core0R, core0G, core0B, aCore0);
                vc.addVertex(pose.pose(), c1x, c1y, c1z).setColor(core1R, core1G, core1B, aCore1);
                vc.addVertex(pose.pose(), ot1x, ot1y, ot1z).setColor(outR, outG, outB, 0);
                vc.addVertex(pose.pose(), ot0x, ot0y, ot0z).setColor(outR, outG, outB, 0);
            }
        }
        lastTrailQuadCount = drawn;
    }

    /** Linear blend of two packed {@code 0xRRGGBB} colors; {@code t} clamped to [0,1]. */
    private static int slashBlendRgb(int fromRgb, int toRgb, float t) {
        float tt = Math.clamp(t, 0.0f, 1.0f);
        int fr = (fromRgb >>> 16) & 0xFF;
        int fg = (fromRgb >>> 8) & 0xFF;
        int fb = fromRgb & 0xFF;
        int tr = (toRgb >>> 16) & 0xFF;
        int tg = (toRgb >>> 8) & 0xFF;
        int tb = toRgb & 0xFF;
        int r = Math.round(fr + (tr - fr) * tt);
        int g = Math.round(fg + (tg - fg) * tt);
        int b = Math.round(fb + (tb - fb) * tt);
        return (r << 16) | (g << 8) | b;
    }

    /**
     * V3.35 pure saturated volcanic crimson inner band along the age axis {@code u}
     * (0 = oldest tail .. 1 = newest blade edge): {@code 0xE01600} at
     * {@code u = 0} blending to {@code 0xFF3400} at {@code u = 1} (B = 0).
     */
    private static int slashCrimsonRgb(float u) {
        float t = Math.clamp(u, 0.0f, 1.0f);
        return slashBlendRgb(0xE01600, 0xFF3400, t);
    }

    /**
     * V3.35 pure saturated molten-orange flame-body tint (s = 0.62 strip, B = 0):
     * {@code 0xD81C00} at {@code u = 0} blending to {@code 0xFF4A00} by
     * {@code u = 0.45}, then to {@code 0xFF7400} near the leading blade via
     * {@code leadBoost = slashSmoothstep(0.76, 1.0, u)}.
     */
    private static int slashBodyRgb(float u) {
        float t = Math.clamp(u, 0.0f, 1.0f);
        int rgb = slashBlendRgb(0xD81C00, 0xFF4A00, slashSmoothstep(0.0f, 0.45f, t));
        float leadBoost = slashSmoothstep(0.76f, 1.0f, t);
        return slashBlendRgb(rgb, 0xFF7400, leadBoost);
    }

    /**
     * V3.35 razor incandescent gold-amber outer-spine tint (s = 0.88 strip):
     * {@code 0xFF5400} at {@code u = 0} blending to vivid molten gold
     * {@code 0xFFD430} by {@code u = 0.48}, then peaking at hot amber-gold
     * {@code 0xFFF078} near the leading blade via
     * {@code leadBoost = slashSmoothstep(0.76, 1.0, u)}.
     */
    private static int slashCoreRgb(float u) {
        float t = Math.clamp(u, 0.0f, 1.0f);
        int rgb = slashBlendRgb(0xFF5400, 0xFFD430, slashSmoothstep(0.0f, 0.48f, t));
        float leadBoost = slashSmoothstep(0.76f, 1.0f, t);
        return slashBlendRgb(rgb, 0xFFF078, leadBoost);
    }

    /** Smoothstep on clamped [0,1] (reversed edges supported, like the texture sampler). */
    private static float slashSmoothstep(float edge0, float edge1, float x) {
        if (edge0 == edge1) {
            return x < edge0 ? 0.0f : 1.0f;
        }
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * V3.20 crescent outer-edge fraction: stays on the TRUE swept sword-tip
     * arc ({@code 0.985} at both ends, {@code 1.01} belly at mid-arc), so
     * the outer edge remains the real circular tip path.
     */
    private static float crescentOuterFrac(float u) {
        float t = Math.clamp(u, 0.0f, 1.0f);
        return 0.985f + 0.025f * (float) Math.sin(Math.PI * t);
    }

    /**
     * V3.35 crescent inner-edge fraction: forms a bold, sleek hollow Elden Ring
     * crescent. Meets the outer tip arc in a sharp needle horn at {@code u = 0}
     * (inner 0.984 vs outer 0.985), opens smoothly via {@code pow(tailPinch, 1.35)}
     * to a rich belly ({@code 0.60} vs outer 1.001 at {@code u = 0.78}, ~40%
     * radial coverage), and hugs the leading blade ({@code 0.64} at {@code u = 1},
     * vs outer 0.985).
     */
    private static float crescentInnerFrac(float u) {
        float t = Math.clamp(u, 0.0f, 1.0f);
        float tailPinch = 1.0f - slashSmoothstep(0.0f, 0.78f, t);
        float headTaper = slashSmoothstep(0.86f, 1.0f, t);
        return 0.60f + 0.384f * (float) Math.pow(tailPinch, 1.35) + 0.04f * headTaper;
    }

    /**
     * V3.11 Phase-2 greatsword constant-ignition aura: a thin, camera-facing
     * two-layer shell slip hugging the blade from {@code hilt.lerp(tip, 0.20)}
     * to the tip -- warm gold core ({@code #FFC978} cooling to molten orange
     * {@code #FF6A14} at the tip) inside a wavering molten-orange-to-deep-red
     * ({@code #B81808}) flame edge. Drawn via {@link RenderTypes#eyes} on the
     * decal-atlas white texel with vertex-color tinting. The strip's width
     * axis is {@code cross(bladeDir, toCamera)}, so the shell faces the
     * camera from every viewing angle (distant, close-up, or behind); the
     * outer half-width stays <= ~0.21m so the blade is never blown out
     * white. Segments closer than ~1.2m to the camera are skipped.
     */
    private static void submitPhase2SwordBurnAura(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Vec3f hiltRel,
            Vec3f tipRel,
            long nowMs,
            boolean reduceMotion,
            float auraScale) {
        float hx = hiltRel.x();
        float hy = hiltRel.y();
        float hz = hiltRel.z();
        float tx = tipRel.x();
        float ty = tipRel.y();
        float tz = tipRel.z();
        if (!Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)
                || !Float.isFinite(tx) || !Float.isFinite(ty) || !Float.isFinite(tz)) {
            return;
        }
        float sx = hx + (tx - hx) * 0.20f;
        float sy = hy + (ty - hy) * 0.20f;
        float sz = hz + (tz - hz) * 0.20f;
        float bdx = tx - sx;
        float bdy = ty - sy;
        float bdz = tz - sz;
        float bladeLen = (float) Math.sqrt(bdx * bdx + bdy * bdy + bdz * bdz);
        if (!(bladeLen > 0.05f)) {
            return;
        }
        float ux = bdx / bladeLen;
        float uy = bdy / bladeLen;
        float uz = bdz / bladeLen;
        float mx = 0.5f * (sx + tx);
        float my = 0.5f * (sy + ty);
        float mz = 0.5f * (sz + tz);
        float midLen = (float) Math.sqrt(mx * mx + my * my + mz * mz);
        if (!(midLen > 1e-4f)) {
            return;
        }
        float camXv = -mx / midLen;
        float camYv = -my / midLen;
        float camZv = -mz / midLen;
        float rx = uy * camZv - uz * camYv;
        float ry = uz * camXv - ux * camZv;
        float rz = ux * camYv - uy * camXv;
        float rLen = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (!(rLen > 1e-3f)) {
            rx = -uz;
            ry = 0.0f;
            rz = ux;
            rLen = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
            if (!(rLen > 1e-3f)) {
                rx = 1.0f;
                ry = 0.0f;
                rz = 0.0f;
                rLen = 1.0f;
            }
        }
        rx /= rLen;
        ry /= rLen;
        rz /= rLen;

        final int segs = 8;
        final float whiteU = 224.5f / 256.0f;
        final float whiteV = 160.5f / 256.0f;
        final float sizeScale = reduceMotion ? 0.72f : 1.0f;
        final float flickAmp = reduceMotion ? 0.05f : 0.13f;
        final double flickT = (double) Math.floorMod(nowMs, 3_600_000L);
        float[] hwOuter = new float[segs + 1];
        float[] hwInner = new float[segs + 1];
        float[] envelope = new float[segs + 1];
        for (int i = 0; i <= segs; i++) {
            float t = (float) i / (float) segs;
            float flick =
                    1.0f + flickAmp * (float) Math.sin(flickT * 0.021 + (double) i * 1.93);
            float belly = 0.84f + 0.16f * (float) Math.sin(Math.PI * t);
            hwOuter[i] = 0.175f * belly * (1.0f - 0.30f * t) * flick * sizeScale;
            hwInner[i] = hwOuter[i] * 0.42f;
            envelope[i] =
                    0.45f + 0.55f * (float) Math.sin(Math.PI * Math.clamp(0.10f + 0.80f * t, 0.0f, 1.0f));
        }
        for (int i = 0; i < segs; i++) {
            float t0 = (float) i / (float) segs;
            float t1 = (float) (i + 1) / (float) segs;
            float p0x = sx + bdx * t0;
            float p0y = sy + bdy * t0;
            float p0z = sz + bdz * t0;
            float p1x = sx + bdx * t1;
            float p1y = sy + bdy * t1;
            float p1z = sz + bdz * t1;
            float segMx = 0.5f * (p0x + p1x);
            float segMy = 0.5f * (p0y + p1y);
            float segMz = 0.5f * (p0z + p1z);
            if (segMx * segMx + segMy * segMy + segMz * segMz < 1.44f) {
                continue;
            }
            float innerMix0 = Math.clamp((t0 - 0.30f) / 0.70f, 0.0f, 1.0f);
            innerMix0 = innerMix0 * innerMix0 * (3.0f - 2.0f * innerMix0);
            float innerMix1 = Math.clamp((t1 - 0.30f) / 0.70f, 0.0f, 1.0f);
            innerMix1 = innerMix1 * innerMix1 * (3.0f - 2.0f * innerMix1);
            int outer0 = slashBlendRgb(0xFF6A14, 0xB81808, t0);
            int outer1 = slashBlendRgb(0xFF6A14, 0xB81808, t1);
            int inner0 = slashBlendRgb(0xFFC978, 0xFF6A14, innerMix0);
            int inner1 = slashBlendRgb(0xFFC978, 0xFF6A14, innerMix1);
            // V3.16: eyes() is TRANSLUCENT in MC 26.2, so peak alphas are
            // trimmed (outer 118 -> 92, inner 205 -> 165) to keep the aura a
            // translucent molten flame instead of a solid cream sleeve.
            float burnReach0 = Math.clamp((auraScale * 1.25f - t0) / 0.25f, 0.0f, 1.0f);
            float burnReach1 = Math.clamp((auraScale * 1.25f - t1) / 0.25f, 0.0f, 1.0f);
            int aOuter0 = Math.clamp(Math.round(92.0f * envelope[i] * (1.0f - 0.30f * t0) * burnReach0), 0, 255);
            int aOuter1 = Math.clamp(Math.round(92.0f * envelope[i + 1] * (1.0f - 0.30f * t1) * burnReach1), 0, 255);
            int aInner0 = Math.clamp(Math.round(165.0f * envelope[i] * (1.0f - 0.22f * t0) * burnReach0), 0, 255);
            int aInner1 = Math.clamp(Math.round(165.0f * envelope[i + 1] * (1.0f - 0.22f * t1) * burnReach1), 0, 255);
            emitSwordAuraQuad(
                    pose, vc,
                    p0x - rx * hwOuter[i], p0y - ry * hwOuter[i], p0z - rz * hwOuter[i],
                    p0x + rx * hwOuter[i], p0y + ry * hwOuter[i], p0z + rz * hwOuter[i],
                    p1x + rx * hwOuter[i + 1], p1y + ry * hwOuter[i + 1], p1z + rz * hwOuter[i + 1],
                    p1x - rx * hwOuter[i + 1], p1y - ry * hwOuter[i + 1], p1z - rz * hwOuter[i + 1],
                    segMx, segMy, segMz,
                    outer0, outer1, aOuter0, aOuter1, whiteU, whiteV);
            emitSwordAuraQuad(
                    pose, vc,
                    p0x - rx * hwInner[i], p0y - ry * hwInner[i], p0z - rz * hwInner[i],
                    p0x + rx * hwInner[i], p0y + ry * hwInner[i], p0z + rz * hwInner[i],
                    p1x + rx * hwInner[i + 1], p1y + ry * hwInner[i + 1], p1z + rz * hwInner[i + 1],
                    p1x - rx * hwInner[i + 1], p1y - ry * hwInner[i + 1], p1z - rz * hwInner[i + 1],
                    segMx, segMy, segMz,
                    inner0, inner1, aInner0, aInner1, whiteU, whiteV);
        }
    }

    private static void emitSwordAuraQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float l0x, float l0y, float l0z,
            float r0x, float r0y, float r0z,
            float r1x, float r1y, float r1z,
            float l1x, float l1y, float l1z,
            float segMx, float segMy, float segMz,
            int rgb0, int rgb1, int a0, int a1,
            float whiteU, float whiteV) {
        float e1x = r0x - l0x;
        float e1y = r0y - l0y;
        float e1z = r0z - l0z;
        float e2x = l1x - l0x;
        float e2y = l1y - l0y;
        float e2z = l1z - l0z;
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(nLen > 1e-6f)) {
            return;
        }
        float inv = 1.0f / nLen;
        float fnx = nx * inv;
        float fny = ny * inv;
        float fnz = nz * inv;
        float faceDot = nx * (-segMx) + ny * (-segMy) + nz * (-segMz);
        int r0r = (rgb0 >>> 16) & 0xFF;
        int r0g = (rgb0 >>> 8) & 0xFF;
        int r0b = rgb0 & 0xFF;
        int r1r = (rgb1 >>> 16) & 0xFF;
        int r1g = (rgb1 >>> 8) & 0xFF;
        int r1b = rgb1 & 0xFF;
        if (faceDot >= 0.0f) {
            emitRawVertex(pose, vc, l0x, l0y, l0z, r0r, r0g, r0b, a0, whiteU, whiteV, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, r0x, r0y, r0z, r0r, r0g, r0b, a0, whiteU, whiteV, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, r1x, r1y, r1z, r1r, r1g, r1b, a1, whiteU, whiteV, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, l1x, l1y, l1z, r1r, r1g, r1b, a1, whiteU, whiteV, fnx, fny, fnz, FULLBRIGHT_LIGHT);
        } else {
            emitRawVertex(pose, vc, l0x, l0y, l0z, r0r, r0g, r0b, a0, whiteU, whiteV, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, l1x, l1y, l1z, r1r, r1g, r1b, a1, whiteU, whiteV, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, r1x, r1y, r1z, r1r, r1g, r1b, a1, whiteU, whiteV, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, r0x, r0y, r0z, r0r, r0g, r0b, a0, whiteU, whiteV, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
        }
    }

    /**
     * Socket-driven Phase-2 molten black-flame &amp; rising ember particles anchored to
     * {@code sword_hilt -> sword_tip} and {@code chest_core}, excluding the camera (1.5m) and
     * {@code head_visor} (0.55m).
     */
    private static void submitMoltenSocketFlames(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Vec3f chestRel,
            Vec3f headVisorRel,
            Vec3f guardRel,
            Vec3f tipRel,
            float ignitionWave,
            boolean phase2Active,
            long nowMs,
            boolean reduceMotion,
            boolean blackFlameShroud) {
        UvRect flameUv = AshvaldTextures.UV_FLAME_WISP;
        UvRect emberUv = AshvaldTextures.UV_EMBER_SPARK;
        float headX = headVisorRel.x();
        float headY = headVisorRel.y();
        float headZ = headVisorRel.z();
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

        float bdx = bladeDx / bladeLen;
        float bdy = bladeDy / bladeLen;
        float bdz = bladeDz / bladeLen;
        float refX = Math.abs(bdy) > 0.9f ? 1.0f : 0.0f;
        float refY = Math.abs(bdy) > 0.9f ? 0.0f : 1.0f;
        float p1x = -bdz * refY;
        float p1y = bdz * refX;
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

        int flames = blackFlameShroud ? (reduceMotion ? 10 : 14) : (reduceMotion ? 14 : 20);
        for (int i = 0; i < flames; i++) {
            float span = flames == 1 ? 0.0f : (float) i / (float) (flames - 1);
            float jitter = (hash01(i, blackFlameShroud ? 307 : 101) - 0.5f) * (0.88f / Math.max(1, flames - 1));
            // V3.11: flames live on the blade proper (20%..100% of hilt->tip),
            // not over the grip/guard.
            float bt = Math.clamp(0.20f + span * 0.80f + jitter * 0.6f, 0.20f, 1.0f) * wave;
            float flick =
                    Math.clamp(
                            0.82f
                                    + 0.12f * (float) Math.sin(now * 0.013 + (double) i * 1.71)
                                    + 0.08f * (float) Math.sin(now * 0.029 + (double) i * 2.93),
                            0.72f,
                            1.08f);
            float len =
                    ((blackFlameShroud ? 0.21f : 0.16f) + 0.18f * hash01(i, 211))
                            * flick
                            * sizeScale
                            * (0.55f + 0.45f * wave);
            float halfW = ((blackFlameShroud ? 0.11f : 0.08f) + 0.07f * hash01(i, 223)) * sizeScale;
            int mode = i % 5;
            float perpOff = (0.02f + 0.045f * hash01(i, 239)) * sizeScale;
            float offX = mode == 0 ? p1x * perpOff : (mode == 1 ? -p1x * perpOff : (mode == 2 ? p2x * perpOff : (mode == 3 ? -p2x * perpOff : 0.0f)));
            float offY = mode == 0 ? p1y * perpOff : (mode == 1 ? -p1y * perpOff : (mode == 2 ? p2y * perpOff : (mode == 3 ? -p2y * perpOff : 0.0f)));
            float offZ = mode == 0 ? p1z * perpOff : (mode == 1 ? -p1z * perpOff : (mode == 2 ? p2z * perpOff : (mode == 3 ? -p2z * perpOff : 0.0f)));
            float ax = guardRel.x() + bladeDx * bt + offX;
            float ay = guardRel.y() + bladeDy * bt + offY;
            float az = guardRel.z() + bladeDz * bt + offZ;
            float leanBlade = 0.08f + 0.14f * hash01(i, 251);
            float dxn = (float) Math.sin(now * 0.009 + (double) i * 2.37) * 0.18f - bdx * leanBlade;
            float dyn = 1.0f - bdy * leanBlade;
            float dzn = (float) Math.cos(now * 0.0073 + (double) i * 1.93) * 0.18f - bdz * leanBlade;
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
                continue;
            }
            rx /= rLen;
            ry /= rLen;
            rz /= rLen;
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
            int tintR;
            int tintG;
            int tintB;
            int flameAlpha;
            if (blackFlameShroud) {
                tintR = 46;
                tintG = 12;
                tintB = 14;
                flameAlpha = Math.clamp(Math.round(135.0f * (0.65f + 0.35f * wave)), 0, 255);
            } else {
                boolean brightTint = hash01(i, 257) < 0.5f;
                tintR = 255;
                tintG = brightTint ? 235 : 185;
                tintB = brightTint ? 195 : 115;
                flameAlpha =
                        Math.clamp(
                                Math.round((155.0f + 70.0f * hash01(i, 263)) * (0.65f + 0.35f * wave)),
                                0,
                                255);
            }
            emitFacingBillboardQuad(
                    pose, vc, flameUv, (i & 1) != 0,
                    blx, bly, blz, brx, bry, brz, trx, try_, trz, tlx, tly, tlz,
                    tintR, tintG, tintB, flameAlpha);
        }

        if (blackFlameShroud) {
            return;
        }

        // Rising incandescent embers from chest_core and sword_hilt -> sword_tip.
        int embers = reduceMotion ? 18 : 30;
        for (int j = 0; j < embers; j++) {
            float seed = hash01(j, 31);
            float ax;
            float ay;
            float az;
            if ((j % 3) == 0) {
                ax = chestRel.x() + (hash01(j, 37) - 0.5f) * 0.42f;
                ay = chestRel.y() + (hash01(j, 39) - 0.5f) * 0.30f;
                az = chestRel.z() + (hash01(j, 43) - 0.5f) * 0.42f;
            } else {
                float bt = (0.20f + 0.80f * hash01(j, 41)) * wave;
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
            float rx = vz;
            float rz = -vx;
            float rLen = rx * rx + rz * rz;
            if (rLen < 1e-8f) {
                rx = 1.0f;
                rz = 0.0f;
            } else {
                float invR = 1.0f / (float) Math.sqrt(rLen);
                rx *= invR;
                rz *= invR;
            }
            float ux = vy * rz;
            float uy = vz * rx - vx * rz;
            float uz = -vy * rx;
            float halfSz = (0.028f + 0.034f * hash01(j, 61)) * sizeScale;
            float blx = px - rx * halfSz - ux * halfSz;
            float bly = py - uy * halfSz;
            float blz = pz - rz * halfSz - uz * halfSz;
            float brx = px + rx * halfSz - ux * halfSz;
            float bry = py - uy * halfSz;
            float brz = pz + rz * halfSz - uz * halfSz;
            float trx = px + rx * halfSz + ux * halfSz;
            float try_ = py + uy * halfSz;
            float trz = pz + rz * halfSz + uz * halfSz;
            float tlx = px - rx * halfSz + ux * halfSz;
            float tly = py + uy * halfSz;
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

    private static float hash01(int i, int salt) {
        int h = (i + 1) * 374761393 + salt * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFFFF) / 16777216.0f;
    }

    private static void emitFacingBillboardQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            UvRect uv,
            boolean flipU,
            float blx, float bly, float blz,
            float brx, float bry, float brz,
            float trx, float try_, float trz,
            float tlx, float tly, float tlz,
            int r, int g, int b, int alpha) {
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
            float cy = (float) (f.y() - camY) + (emissivePass ? 0.008f : 0.000f);
            float cz = (float) (f.z() - camZ);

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
        }
    }

    private static void submitShockwaveRingsAdditive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<ShockwaveRing> rings,
            double camX,
            double camY,
            double camZ,
            long nowMs) {
        for (ShockwaveRing ring : rings) {
            float alpha = ring.alphaAt(nowMs);
            if (alpha <= 0.01f) {
                continue;
            }
            float radius = ring.radiusAt(nowMs);
            if (radius <= 0.01f) {
                continue;
            }
            float cx = (float) (ring.x() - camX);
            float groundY = (float) (ring.y() - camY) + 0.002f;
            float cz = (float) (ring.z() - camZ);
            int crestR = 255;
            int crestG = ring.molten() ? 232 : 215;
            int crestB = ring.molten() ? 142 : 155;
            int aCrest = Math.clamp(Math.round(alpha * 235.0f), 0, 255);
            int aMid = Math.clamp(Math.round(alpha * 165.0f), 0, 255);
            if (Math.max(aCrest, aMid) <= 2) {
                continue;
            }
            final int segs = 72;
            for (int i = 0; i < segs; i++) {
                double a0 = 2.0 * Math.PI * i / segs;
                double a1 = (i + 1 == segs) ? 0.0 : 2.0 * Math.PI * (i + 1) / segs;
                float c0 = (float) Math.cos(a0);
                float s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1);
                float s1 = (float) Math.sin(a1);
                float rippleA = 1.0f + 0.032f * (float) Math.sin(a0 * 6.0 + radius * 1.4);
                float r2a = radius * rippleA;
                float r3a = r2a + Math.max(0.35f, radius * 0.14f);
                float r1a = r2a - Math.min(0.50f, r2a * 0.35f);
                float r0a = r1a - Math.min(0.85f, r1a * 0.65f);
                float rippleB = 1.0f + 0.032f * (float) Math.sin(a1 * 6.0 + radius * 1.4);
                float r2b = radius * rippleB;
                float r3b = r2b + Math.max(0.35f, radius * 0.14f);
                float r1b = r2b - Math.min(0.50f, r2b * 0.35f);
                float r0b = r1b - Math.min(0.85f, r1b * 0.65f);
                // Ground wave strip 1: inner feather (r0) -> molten trail (r1).
                emitAdditiveQuadFacingCam(
                        pose, vc,
                        cx + c0 * r0a, groundY, cz + s0 * r0a, 200, 14, 0, 0,
                        cx + c1 * r0b, groundY, cz + s1 * r0b, 200, 14, 0, 0,
                        cx + c1 * r1b, groundY, cz + s1 * r1b, 255, 78, 4, aMid,
                        cx + c0 * r1a, groundY, cz + s0 * r1a, 255, 78, 4, aMid);
                // Ground wave strip 2: molten trail (r1) -> incandescent crest (r2).
                emitAdditiveQuadFacingCam(
                        pose, vc,
                        cx + c0 * r1a, groundY, cz + s0 * r1a, 255, 78, 4, aMid,
                        cx + c1 * r1b, groundY, cz + s1 * r1b, 255, 78, 4, aMid,
                        cx + c1 * r2b, groundY, cz + s1 * r2b, crestR, crestG, crestB, aCrest,
                        cx + c0 * r2a, groundY, cz + s0 * r2a, crestR, crestG, crestB, aCrest);
                // Ground wave strip 3: incandescent crest (r2) -> outer feather (r3).
                emitAdditiveQuadFacingCam(
                        pose, vc,
                        cx + c0 * r2a, groundY, cz + s0 * r2a, crestR, crestG, crestB, aCrest,
                        cx + c1 * r2b, groundY, cz + s1 * r2b, crestR, crestG, crestB, aCrest,
                        cx + c1 * r3b, groundY, cz + s1 * r3b, 255, 72, 4, 0,
                        cx + c0 * r3a, groundY, cz + s0 * r3a, 255, 72, 4, 0);
            }
        }
    }

    private static void emitAdditiveQuadFacingCam(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x0, float y0, float z0, int r0, int g0, int b0, int a0,
            float x1, float y1, float z1, int r1, int g1, int b1, int a1,
            float x2, float y2, float z2, int r2, int g2, int b2, int a2,
            float x3, float y3, float z3, int r3, int g3, int b3, int a3) {
        float e1x = x1 - x0;
        float e1y = y1 - y0;
        float e1z = z1 - z0;
        float e2x = x2 - x0;
        float e2y = y2 - y0;
        float e2z = z2 - z0;
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float cx = 0.25f * (x0 + x1 + x2 + x3);
        float cy = 0.25f * (y0 + y1 + y2 + y3);
        float cz = 0.25f * (z0 + z1 + z2 + z3);
        float faceDot = nx * (-cx) + ny * (-cy) + nz * (-cz);
        if (faceDot >= 0.0f) {
            vc.addVertex(pose.pose(), x0, y0, z0).setColor(r0, g0, b0, a0);
            vc.addVertex(pose.pose(), x1, y1, z1).setColor(r1, g1, b1, a1);
            vc.addVertex(pose.pose(), x2, y2, z2).setColor(r2, g2, b2, a2);
            vc.addVertex(pose.pose(), x3, y3, z3).setColor(r3, g3, b3, a3);
        } else {
            vc.addVertex(pose.pose(), x0, y0, z0).setColor(r0, g0, b0, a0);
            vc.addVertex(pose.pose(), x3, y3, z3).setColor(r3, g3, b3, a3);
            vc.addVertex(pose.pose(), x2, y2, z2).setColor(r2, g2, b2, a2);
            vc.addVertex(pose.pose(), x1, y1, z1).setColor(r1, g1, b1, a1);
        }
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
            int alpha255 = Math.clamp(Math.round(d.alpha() * 255.0f), 0, 255);
            int tint = emissivePass ? ((alpha255 << 24) | (255 << 16) | (232 << 8) | 200) : 0xFFFFFFFF;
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
            float x, float y, float z,
            int r, int g, int b, int a,
            float u, float v,
            float nx, float ny, float nz,
            int packedLight) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, nx, ny, nz);
    }

    /**
     * V3.35 unified glTF pose sampler. All clips sample {@code warpedNorm * durationSec}
     * directly except {@code MOTION_DELAYED_CLEAVE} after Sweep #1 ({@code rawNorm > 0.397}):
     * instead of the baked Mixamo back-turn + vertical 12:00 overhead wrist-flip kink,
     * Sweep #2 executes a genuine front-facing reverse-diagonal cleave (逆袈裟追撃) by
     * coiling low-right (0.285 -> 0.294 -> 0.286) and sweeping monotonically back up-left
     * across combat height (0.286 -> 0.230, tip_y 1.13m -> 5.88m, 156deg arc, fc > +0.30,
     * zero flagpole/kink), then smoothly SLERPing from 0.224 back to shoulder-carry idle (1.0).
     */
    private static void sampleMotionClipPose(
            GltfRuntime rt,
            int motionId,
            AnimationClip clip,
            float rawNorm,
            float warpedNorm,
            boolean loop,
            NodePose dst) {
        float dur = clip.durationSec();
        if (motionId != BossRenderSnapshot.MOTION_DELAYED_CLEAVE || !Float.isFinite(rawNorm) || rawNorm <= 0.397f) {
            GltfPoseBlender.sampleClip(rt.model, clip, warpedNorm * dur, loop, dst);
            return;
        }
        float r = Math.clamp(rawNorm, 0.0f, 1.0f);
        if (r <= 0.435f) {
            float u = (r - 0.397f) / 0.038f;
            float cn = 0.285f + (0.294f - 0.285f) * u;
            GltfPoseBlender.sampleClip(rt.model, clip, cn * dur, false, dst);
        } else if (r <= 0.495f) {
            float u = (r - 0.435f) / 0.060f;
            float cn = 0.294f + (0.286f - 0.294f) * u;
            GltfPoseBlender.sampleClip(rt.model, clip, cn * dur, false, dst);
        } else if (r <= 0.586f) {
            float u = (r - 0.495f) / 0.091f;
            float cn = 0.286f + (0.230f - 0.286f) * u;
            GltfPoseBlender.sampleClip(rt.model, clip, cn * dur, false, dst);
        } else if (r <= 0.635f) {
            float u = (r - 0.586f) / 0.049f;
            float cn = 0.230f + (0.224f - 0.230f) * u;
            GltfPoseBlender.sampleClip(rt.model, clip, cn * dur, false, dst);
        } else {
            GltfPoseBlender.sampleClip(rt.model, clip, 0.224f * dur, false, rt.poseAuxA);
            GltfPoseBlender.sampleClip(rt.model, clip, dur, false, rt.poseAuxB);
            float rec = slashSmoothstep(0.635f, 1.0f, r);
            GltfPoseBlender.blend(rt.poseAuxA, rt.poseAuxB, rec, dst);
        }
    }

    private static boolean isCleanRibbonSlashWindow(int motionId, float rawProgress) {
        if (motionId == BossRenderSnapshot.MOTION_DELAYED_CLEAVE) {
            if (!Float.isFinite(rawProgress)) {
                return false;
            }
            float warped = AshvaldAnimationController.warpAttackProgress(motionId, rawProgress);
            // V3.35: Sweep #1 records the clean downward diagonal cleave (warped 0.228..0.285);
            // Sweep #2 records the full 156deg reverse-diagonal cleave (raw 0.498..0.586,
            // clipNorm 0.284 -> 0.230, low-right 4:30 -> high-left 10:30 across combat height).
            return (warped >= 0.228f && warped <= 0.285f)
                    || (rawProgress >= 0.498f && rawProgress <= 0.586f);
        }
        return AshvaldAnimationController.isSlashWindow(motionId, rawProgress);
    }

    /**
     * True while an attack motion is still before its first slash window (the
     * windup/charge pose). The slash ribbon is suppressed wholesale in this
     * phase so no residue of a previous swing can show during the charge
     * (03-ashvald-cleave-aoe.png). Derived from the shared slash-window table
     * so it tracks the true swing timing without duplicating window constants.
     */
    private static boolean isPreSlashChargePhase(int motionId, float progress) {
        if (motionId < BossRenderSnapshot.MOTION_DELAYED_CLEAVE || !Float.isFinite(progress)) {
            return false;
        }
        if (AshvaldAnimationController.isSlashWindow(motionId, progress)
                || AshvaldAnimationController.isImpactMoment(motionId, progress)) {
            return false;
        }
        for (int i = 0; i <= 200; i++) {
            float t = i / 200.0f;
            if (AshvaldAnimationController.isSlashWindow(motionId, t)) {
                return progress < t;
            }
        }
        return false;
    }

    private static float lerpYawDeg(float fromDeg, float toDeg, float t) {
        float diff = wrapDegrees(toDeg - fromDeg);
        float res = (fromDeg + diff * t) % 360.0f;
        return res < 0.0f ? res + 360.0f : res;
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
