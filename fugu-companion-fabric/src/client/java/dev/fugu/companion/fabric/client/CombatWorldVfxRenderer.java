package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.motion.GroundTelegraphMath;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.AfterimageGhost;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.BloomHalo;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.DecalQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.SignatureVfxMath;
import dev.fugu.companion.client.combat.motion.SignatureVfxMath.SignatureVfxResult;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.PeerCombatInfo;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.HitFlashView;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.PopupView;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders V4 world-space combat VFX (ground decals, multi-band gradient trails, 3D volumetric
 * meshes, 4x4 atlas &amp; velocity-stretched particles, humanoid afterimage silhouettes, and soft
 * radial bloom halos) using only Vanilla/Sodium/Iris-compatible Minecraft {@link RenderTypes}.
 */
public final class CombatWorldVfxRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final int MAX_FRAME_TRAIL_QUADS = 2048;
    public static final int MAX_FRAME_PARTICLES = 1536;
    public static final int MAX_FRAME_DECAL_QUADS = 128;
    public static final int MAX_FRAME_MESH_QUADS = 2048;
    public static final int MAX_FRAME_BLOOM_HALOS = 96;
    public static final int MAX_FRAME_AFTERIMAGES = 18;
    public static final float PEER_VFX_ALPHA_SCALE = 0.45f;
    private static final double MAX_ACTOR_DISTANCE_SQ = 64.0 * 64.0;
    private static final double MAX_AURA_DISTANCE_SQ = 48.0 * 48.0;
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final float WHITE_TEXEL_U = 0.875f;
    private static final float WHITE_TEXEL_V = 0.625f;
    private static final float PLAYER_SILHOUETTE_SCALE = 0.9375f;

    public static final Identifier TRAIL_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/pixel_trail.png");
    public static final Identifier PARTICLE_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/pixel_particle.png");
    public static final Identifier TRAIL_ATLAS_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/trail_atlas.png");
    public static final Identifier PARTICLE_ATLAS_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/particle_atlas.png");
    public static final Identifier DECAL_ATLAS_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/decal_atlas.png");
    public static final Identifier GLOW_HALO_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/glow_halo.png");

    private static boolean errorLogged;

    private record PositionedAfterimage(
            AfterimageGhost ghost, float actorX, float actorY, float actorZ, float bodyYawDeg) {}

    private CombatWorldVfxRenderer() {}

    public static void register() {
        LevelRenderEvents.COLLECT_SUBMITS.register(CombatWorldVfxRenderer::onCollectSubmits);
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
            Quaternionf camOri = ctx.levelState().cameraRenderState.orientation;
            SubmitNodeCollector collector = ctx.submitNodeCollector();
            if (camPos == null || camOri == null || collector == null) {
                return;
            }
            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();

            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            FovClientSettings.ensureLoaded(gameDir);
            CombatClientSettings.get().ensureLoaded(gameDir);
            boolean reduceMotion = FovClientSettings.reduceMotion();
            VfxDensity density = CombatClientSettings.get().vfxDensity();
            boolean allowDecals = density != VfxDensity.LOW;
            boolean allowMeshes = density != VfxDensity.LOW;
            boolean allowAfterimages = !reduceMotion && density == VfxDensity.FULL;
            boolean allowHalos = density == VfxDensity.FULL;
            boolean trailReduce = reduceMotion || density == VfxDensity.LOW;
            float partialTick = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            UUID localId = client.player.getUUID();
            Vec3 localPos = client.player.getPosition(partialTick);

            List<DecalQuad> bodyDecals = new ArrayList<>();
            List<DecalQuad> glowDecals = new ArrayList<>();
            List<TrailQuad> outerTrails = new ArrayList<>();
            List<TrailQuad> coreTrails = new ArrayList<>();
            List<MeshQuad> bodyMeshes = new ArrayList<>();
            List<MeshQuad> glowMeshes = new ArrayList<>();
            List<ParticleSprite> particles = new ArrayList<>();
            List<PositionedAfterimage> afterimages = new ArrayList<>();
            List<BloomHalo> bloomHalos = new ArrayList<>();

            long nowMs = System.currentTimeMillis();
            CombatMotionRuntime runtime = CombatMotionRuntime.get();
            CombatClientSettings settings = CombatClientSettings.get();
            boolean showTelegraphs = settings.showRangeTelegraphs() && density != VfxDensity.LOW;
            boolean showAuras = settings.showJobAuras() && density != VfxDensity.LOW;
            boolean localFirstPerson = client.options.getCameraType().isFirstPerson();

            for (AbstractClientPlayer player : client.level.players()) {
                if (player == null
                        || player.isRemoved()
                        || player.isSpectator()
                        || player.isInvisible()
                        || player.isInvisibleTo(client.player)) {
                    continue;
                }
                UUID actorId = player.getUUID();
                Vec3 pPos = player.getPosition(partialTick);
                double distSq = pPos.distanceToSqr(localPos);
                boolean withinActorDist = actorId.equals(localId) || distSq <= MAX_ACTOR_DISTANCE_SQ;
                boolean withinAuraDist = actorId.equals(localId) || distSq <= MAX_AURA_DISTANCE_SQ;
                if (!withinActorDist && !withinAuraDist) {
                    continue;
                }

                float px = (float) pPos.x;
                float py = (float) pPos.y;
                float pz = (float) pPos.z;
                float bodyYawDeg = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
                boolean isLocal = actorId.equals(localId);
                boolean dimPeer = !isLocal && settings.peerVfxDimming();
                float peerScale = dimPeer ? PEER_VFX_ALPHA_SCALE : 1.0f;

                WorldVfxSample sample = withinActorDist ? runtime.sampleWorldVfx(actorId, localId) : null;
                if (sample != null && sample.clip() != null) {
                    boolean decalsFull =
                            !allowDecals
                                    || bodyDecals.size() + glowDecals.size() >= MAX_FRAME_DECAL_QUADS;
                    boolean trailsFull =
                            outerTrails.size() + coreTrails.size() >= MAX_FRAME_TRAIL_QUADS;
                    boolean meshesFull =
                            !allowMeshes
                                    || bodyMeshes.size() + glowMeshes.size() >= MAX_FRAME_MESH_QUADS;
                    boolean particlesFull = particles.size() >= MAX_FRAME_PARTICLES;
                    boolean afterimagesFull =
                            !allowAfterimages || afterimages.size() >= MAX_FRAME_AFTERIMAGES;
                    boolean halosFull = !allowHalos || bloomHalos.size() >= MAX_FRAME_BLOOM_HALOS;
                    List<Vec3f> targetPoints = sample.targetPoints();

                    // 1. Ground Decals
                    if (!decalsFull) {
                        List<DecalQuad> actorDecals =
                                PixelVfxMath.buildGroundDecals(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        reduceMotion);
                        if (dimPeer) {
                            actorDecals = scaleDecalsAlpha(actorDecals, peerScale);
                        }
                        for (DecalQuad q : actorDecals) {
                            if (bodyDecals.size() + glowDecals.size() >= MAX_FRAME_DECAL_QUADS) {
                                break;
                            }
                            if (q.additive()) {
                                glowDecals.add(q);
                            } else {
                                bodyDecals.add(q);
                            }
                        }
                    }

                    // 2. Trails
                    if (!trailsFull) {
                        List<TrailQuad> actorTrails =
                                PixelVfxMath.buildTrailQuads(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        trailReduce);
                        if (dimPeer) {
                            actorTrails = scaleTrailsAlpha(actorTrails, peerScale);
                        }
                        for (TrailQuad q : actorTrails) {
                            if (outerTrails.size() + coreTrails.size() >= MAX_FRAME_TRAIL_QUADS) {
                                break;
                            }
                            if (q.additive()) {
                                coreTrails.add(q);
                            } else {
                                outerTrails.add(q);
                            }
                        }
                    }

                    // 3. 3D Volumetric Meshes
                    if (!meshesFull) {
                        List<MeshQuad> actorMeshes =
                                PixelVfxMath.buildVolumetricMeshes(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        reduceMotion);
                        float meshScale = (density == VfxDensity.CLEAN ? 0.78f : 1.0f) * peerScale;
                        if (meshScale < 0.999f) {
                            actorMeshes = PixelVfxMath.scaleMeshQuadsAlpha(actorMeshes, meshScale);
                        }
                        addMeshQuadsWithCap(
                                actorMeshes, bodyMeshes, glowMeshes, MAX_FRAME_MESH_QUADS);
                    }

                    // 3b. 6-Job AAA Signature 3D VFX
                    if (allowMeshes) {
                        SignatureVfxResult sig =
                                SignatureVfxMath.buildSignatureVfx(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        density,
                                        reduceMotion);
                        List<MeshQuad> sigMeshes =
                                dimPeer
                                        ? PixelVfxMath.scaleMeshQuadsAlpha(sig.meshes(), peerScale)
                                        : sig.meshes();
                        List<ParticleSprite> sigParticles =
                                dimPeer
                                        ? scaleParticlesAlpha(sig.particles(), peerScale)
                                        : sig.particles();
                        int sigQuads =
                                addMeshQuadsWithCap(
                                        sigMeshes,
                                        bodyMeshes,
                                        glowMeshes,
                                        MAX_FRAME_MESH_QUADS);
                        runtime.recordSignatureQuads(sigQuads);
                        addFilteredParticlesWithCap(
                                sigParticles, density, camPos, particles, MAX_FRAME_PARTICLES);
                    }

                    // 3c. Ground Attack-Range Telegraphs
                    if (showTelegraphs) {
                        List<MeshQuad> telegraphs =
                                GroundTelegraphMath.buildGroundTelegraphs(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        density,
                                        reduceMotion);
                        if (dimPeer) {
                            telegraphs = PixelVfxMath.scaleMeshQuadsAlpha(telegraphs, peerScale);
                        }
                        int telQuads =
                                addMeshQuadsWithCap(
                                        telegraphs, bodyMeshes, glowMeshes, MAX_FRAME_MESH_QUADS);
                        runtime.recordTelegraphQuads(telQuads);
                    }

                    // 4. Atlas & Velocity-Stretched Particles
                    if (!particlesFull) {
                        List<ParticleSprite> actorParticles =
                                PixelVfxMath.buildParticles(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        reduceMotion);
                        if (dimPeer) {
                            actorParticles = scaleParticlesAlpha(actorParticles, peerScale);
                        }
                        addFilteredParticlesWithCap(
                                actorParticles, density, camPos, particles, MAX_FRAME_PARTICLES);
                    }

                    // 5. Afterimage Ghost Clones (Lv3)
                    if (!afterimagesFull) {
                        List<AfterimageGhost> actorGhosts =
                                PixelVfxMath.buildAfterimages(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        bodyYawDeg,
                                        reduceMotion);
                        if (dimPeer) {
                            actorGhosts = scaleAfterimagesAlpha(actorGhosts, peerScale);
                        }
                        for (AfterimageGhost ghost : actorGhosts) {
                            if (afterimages.size() >= MAX_FRAME_AFTERIMAGES) {
                                break;
                            }
                            afterimages.add(
                                    new PositionedAfterimage(ghost, px, py, pz, bodyYawDeg));
                        }
                    }

                    // 6. Soft Radial Bloom Halos (Lv4-Safe)
                    if (!halosFull) {
                        List<BloomHalo> actorHalos =
                                PixelVfxMath.buildBloomHalos(
                                        sample.clip(),
                                        sample.currentFrame(),
                                        px,
                                        py,
                                        pz,
                                        bodyYawDeg,
                                        targetPoints,
                                        reduceMotion);
                        if (dimPeer) {
                            actorHalos = scaleHalosAlpha(actorHalos, peerScale);
                        }
                        int remaining = MAX_FRAME_BLOOM_HALOS - bloomHalos.size();
                        if (actorHalos.size() <= remaining) {
                            bloomHalos.addAll(actorHalos);
                        } else {
                            bloomHalos.addAll(actorHalos.subList(0, remaining));
                        }
                    }
                }

                // 7. Job Ambient Aura & LIFE -> COMBAT Draw Burst (within 48 blocks)
                if (withinAuraDist
                        && showAuras
                        && particles.size() < MAX_FRAME_PARTICLES) {
                    if (!(isLocal && localFirstPerson)) {
                        boolean inCombat = false;
                        String jobId = "";
                        int comboIndex = 0;
                        boolean ultReady = false;
                        if (isLocal) {
                            String previewJob = CombatMotionRuntime.previewJobOverride();
                            if (!previewJob.isEmpty()) {
                                inCombat = true;
                                jobId = previewJob;
                            } else if (CombatHudState.get().isCombatMode()) {
                                Optional<CombatStateSnapshot> snapOpt =
                                        CombatHudState.get().snapshot();
                                if (snapOpt.isPresent()) {
                                    CombatStateSnapshot snap = snapOpt.get();
                                    inCombat = true;
                                    jobId = JobVisualProfile.normalizeJobId(snap.job());
                                    comboIndex = snap.comboIndex();
                                    for (CombatStateSnapshot.SkillSlotState slot : snap.slots()) {
                                        if (slot.ult() && slot.ready() && slot.cdMs() <= 0L) {
                                            ultReady = true;
                                            break;
                                        }
                                    }
                                }
                            }
                        } else {
                            PeerCombatInfo peerInfo = runtime.resolvePeerCombatInfo(actorId, nowMs);
                            inCombat = peerInfo.combatMode();
                            jobId = peerInfo.jobId();
                        }
                        if (inCombat && !jobId.isEmpty()) {
                            float timeSec = (player.tickCount + partialTick) / 20.0f;
                            List<ParticleSprite> aura =
                                    JobVisualProfile.buildJobAmbientParticles(
                                            jobId,
                                            timeSec,
                                            px,
                                            py,
                                            pz,
                                            bodyYawDeg,
                                            comboIndex,
                                            ultReady,
                                            density,
                                            reduceMotion);
                            if (dimPeer) {
                                aura = scaleParticlesAlpha(aura, peerScale);
                            }
                            int auraAdded =
                                    addAuraParticlesWithCap(
                                            aura, camPos, particles, MAX_FRAME_PARTICLES);
                            runtime.recordAmbientParticles(auraAdded);

                            float drawElapsed = runtime.drawElapsedSec(actorId, nowMs);
                            if (drawElapsed >= 0.0f
                                    && drawElapsed <= JobVisualProfile.DRAW_BURST_SEC) {
                                List<ParticleSprite> burst =
                                        JobVisualProfile.buildDrawBurstParticles(
                                                jobId,
                                                drawElapsed,
                                                px,
                                                py,
                                                pz,
                                                bodyYawDeg,
                                                density,
                                                reduceMotion);
                                if (dimPeer) {
                                    burst = scaleParticlesAlpha(burst, peerScale);
                                }
                                int burstAdded =
                                        addAuraParticlesWithCap(
                                                burst, camPos, particles, MAX_FRAME_PARTICLES);
                                runtime.recordAmbientParticles(burstAdded);
                            }
                        }
                    }
                }
            }

            // 8. Hit-feedback spark/starburst/heal bursts & 3D directional hit flashes
            HitFeedbackRuntime.get()
                    .collectHitParticles(
                            nowMs,
                            density,
                            reduceMotion,
                            settings.peerVfxDimming(),
                            particles,
                            MAX_FRAME_PARTICLES);
            if (allowMeshes) {
                List<HitFlashView> hitFlashes =
                        HitFeedbackRuntime.get().snapshotHitFlashes(nowMs, density, reduceMotion);
                if (!hitFlashes.isEmpty()) {
                    appendHitFlashQuads(
                            hitFlashes,
                            settings.peerVfxDimming(),
                            camOri,
                            reduceMotion,
                            bodyMeshes,
                            glowMeshes,
                            MAX_FRAME_MESH_QUADS);
                }
            }

            final double camX = camPos.x;
            final double camY = camPos.y;
            final double camZ = camPos.z;
            final Quaternionf camOriCopy = new Quaternionf(camOri);

            // 9. World-space Floating Damage / Crit / Heal Popups
            if (settings.showDamagePopups() && client.font != null) {
                List<PopupView> popups = HitFeedbackRuntime.get().snapshotPopups(nowMs);
                if (!popups.isEmpty()) {
                    submitDamagePopups(
                            client.font, poseStack, collector, camX, camY, camZ, camOriCopy, popups);
                    HitFeedbackRuntime.get().recordRenderedPopups(popups.size());
                }
            }

            int totalDecals = bodyDecals.size() + glowDecals.size();
            int totalTrails = outerTrails.size() + coreTrails.size();
            int totalMeshes = bodyMeshes.size() + glowMeshes.size();
            if (totalDecals == 0
                    && totalTrails == 0
                    && totalMeshes == 0
                    && particles.isEmpty()
                    && afterimages.isEmpty()
                    && bloomHalos.isEmpty()) {
                return;
            }

            // Pass 1: Ground Decals
            if (!bodyDecals.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(DECAL_ATLAS_TEX, false),
                        (pose, vc) ->
                                submitDecalQuads(
                                        pose, vc, bodyDecals, camX, camY, camZ, false));
            }
            if (!glowDecals.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(DECAL_ATLAS_TEX),
                        (pose, vc) ->
                                submitDecalQuads(
                                        pose, vc, glowDecals, camX, camY, camZ, true));
            }

            // Pass 2: Trails (multi-band atlas + per-endpoint vertex gradient)
            if (!outerTrails.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(TRAIL_ATLAS_TEX, false),
                        (pose, vc) ->
                                submitTrailQuads(
                                        pose, vc, outerTrails, camX, camY, camZ, false));
            }
            if (!coreTrails.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(TRAIL_ATLAS_TEX),
                        (pose, vc) ->
                                submitTrailQuads(
                                        pose, vc, coreTrails, camX, camY, camZ, true));
            }

            // Pass 3: 3D Volumetric Meshes
            if (!bodyMeshes.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(PARTICLE_ATLAS_TEX, false),
                        (pose, vc) ->
                                submitMeshQuads(
                                        pose, vc, bodyMeshes, camX, camY, camZ, false));
            }
            if (!glowMeshes.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(PARTICLE_ATLAS_TEX),
                        (pose, vc) ->
                                submitMeshQuads(
                                        pose, vc, glowMeshes, camX, camY, camZ, true));
            }

            // Pass 4: Atlas & Velocity-Stretched Particles
            if (!particles.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(PARTICLE_ATLAS_TEX, false),
                        (pose, vc) ->
                                submitParticles(
                                        pose, vc, particles, camX, camY, camZ, camOriCopy));
            }

            // Pass 5: Afterimage Ghost Clones (Lv3)
            if (!afterimages.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(PARTICLE_ATLAS_TEX, false),
                        (pose, vc) ->
                                submitAfterimages(
                                        pose, vc, afterimages, camX, camY, camZ));
            }

            // Pass 6: Soft Radial Bloom Halos (Lv4-Safe)
            if (!bloomHalos.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(GLOW_HALO_TEX),
                        (pose, vc) ->
                                submitBloomHalos(
                                        pose, vc, bloomHalos, camX, camY, camZ, camOriCopy));
            }

            runtime.recordWorldVfxSubmit(totalTrails, particles.size());
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("CombatWorldVfxRenderer failed", t);
            }
        }
    }

    static int scaleAlpha(int argb, float factor) {
        float safe = Float.isFinite(factor) ? Math.max(0.0f, Math.min(1.0f, factor)) : 1.0f;
        int oldAlpha = (argb >>> 24) & 0xFF;
        int newAlpha = Math.max(0, Math.min(255, Math.round(oldAlpha * safe)));
        return (newAlpha << 24) | (argb & 0x00FFFFFF);
    }

    private static List<DecalQuad> scaleDecalsAlpha(List<DecalQuad> decals, float factor) {
        if (decals == null || decals.isEmpty() || factor >= 0.999f) {
            return decals;
        }
        List<DecalQuad> out = new ArrayList<>(decals.size());
        for (DecalQuad q : decals) {
            if (q != null) {
                out.add(
                        new DecalQuad(
                                q.v0(),
                                q.v1(),
                                q.v2(),
                                q.v3(),
                                q.u0(),
                                q.v0Uv(),
                                q.u1(),
                                q.v1Uv(),
                                scaleAlpha(q.argb(), factor),
                                q.additive()));
            }
        }
        return out;
    }

    private static List<TrailQuad> scaleTrailsAlpha(List<TrailQuad> trails, float factor) {
        if (trails == null || trails.isEmpty() || factor >= 0.999f) {
            return trails;
        }
        List<TrailQuad> out = new ArrayList<>(trails.size());
        for (TrailQuad q : trails) {
            if (q != null) {
                out.add(
                        new TrailQuad(
                                q.v0(),
                                q.v1(),
                                q.v2(),
                                q.v3(),
                                q.u0(),
                                q.v0Uv(),
                                q.u1(),
                                q.v1Uv(),
                                scaleAlpha(q.argb(), factor),
                                q.additive(),
                                scaleAlpha(q.argbEnd(), factor),
                                q.bandIndex()));
            }
        }
        return out;
    }

    private static List<ParticleSprite> scaleParticlesAlpha(
            List<ParticleSprite> sprites, float factor) {
        if (sprites == null || sprites.isEmpty() || factor >= 0.999f) {
            return sprites;
        }
        List<ParticleSprite> out = new ArrayList<>(sprites.size());
        for (ParticleSprite p : sprites) {
            if (p != null) {
                out.add(
                        new ParticleSprite(
                                p.worldPos(),
                                p.size(),
                                p.rotRad(),
                                scaleAlpha(p.argb(), factor),
                                p.atlasIndex(),
                                p.stretch(),
                                p.velDir()));
            }
        }
        return out;
    }

    private static List<BloomHalo> scaleHalosAlpha(List<BloomHalo> halos, float factor) {
        if (halos == null || halos.isEmpty() || factor >= 0.999f) {
            return halos;
        }
        List<BloomHalo> out = new ArrayList<>(halos.size());
        for (BloomHalo h : halos) {
            if (h != null) {
                out.add(new BloomHalo(h.worldPos(), h.radius(), scaleAlpha(h.argb(), factor)));
            }
        }
        return out;
    }

    private static List<AfterimageGhost> scaleAfterimagesAlpha(
            List<AfterimageGhost> ghosts, float factor) {
        if (ghosts == null || ghosts.isEmpty() || factor >= 0.999f) {
            return ghosts;
        }
        float safe = Math.max(0.0f, Math.min(1.0f, factor));
        List<AfterimageGhost> out = new ArrayList<>(ghosts.size());
        for (AfterimageGhost g : ghosts) {
            if (g != null) {
                out.add(
                        new AfterimageGhost(
                                g.pose(),
                                g.offsetX(),
                                g.offsetY(),
                                g.offsetZ(),
                                g.alpha() * safe,
                                g.rgb()));
            }
        }
        return out;
    }

    private static void addSolidQuad(
            List<MeshQuad> bodyOut,
            List<MeshQuad> glowOut,
            int maxTotal,
            Vec3f v0,
            Vec3f v1,
            Vec3f v2,
            Vec3f v3,
            int argb) {
        if (bodyOut.size() + glowOut.size() >= maxTotal) {
            return;
        }
        bodyOut.add(new MeshQuad(v0, v1, v2, v3, argb, false));
    }

    private static void addAdditiveQuad(
            List<MeshQuad> bodyOut,
            List<MeshQuad> glowOut,
            int maxTotal,
            Vec3f v0,
            Vec3f v1,
            Vec3f v2,
            Vec3f v3,
            int argb) {
        if (bodyOut.size() + glowOut.size() >= maxTotal) {
            return;
        }
        glowOut.add(new MeshQuad(v0, v1, v2, v3, argb, true));
    }

    private static void appendHitFlashQuads(
            List<HitFlashView> hitFlashes,
            boolean peerVfxDimming,
            Quaternionf camOri,
            boolean reduceMotion,
            List<MeshQuad> bodyOut,
            List<MeshQuad> glowOut,
            int maxTotal) {
        Vector3f camRight = new Vector3f(1f, 0f, 0f).rotate(camOri);
        Vector3f camUp = new Vector3f(0f, 1f, 0f).rotate(camOri);
        int ringSegs = reduceMotion ? 8 : 12;

        for (HitFlashView flash : hitFlashes) {
            if (bodyOut.size() + glowOut.size() >= maxTotal) {
                break;
            }
            float peerFactor = (flash.peer() && peerVfxDimming) ? PEER_VFX_ALPHA_SCALE : 1.0f;
            float cx = flash.worldX();
            float cy = flash.worldY();
            float cz = flash.worldZ();
            int rgb = flash.rgb() & 0x00FFFFFF;

            // Razor-sharp directional slash flash (brightest in first 90ms)
            float elapsedMs = flash.progress() * HitFeedbackRuntime.HIT_FLASH_TTL_MS;
            float slashEnv = Math.max(0.0f, 1.0f - (elapsedMs / 90.0f));
            if (slashEnv > 0.01f && !flash.heal()) {
                float cosA = (float) Math.cos(flash.angleRad());
                float sinA = (float) Math.sin(flash.angleRad());
                float dirX = camRight.x * cosA + camUp.x * sinA;
                float dirY = camRight.y * cosA + camUp.y * sinA;
                float dirZ = camRight.z * cosA + camUp.z * sinA;
                float perpX = -camRight.x * sinA + camUp.x * cosA;
                float perpY = -camRight.y * sinA + camUp.y * cosA;
                float perpZ = -camRight.z * sinA + camUp.z * cosA;

                float halfL = flash.slashLen() * 0.5f;
                float halfW = (flash.crit() ? 0.058f : 0.038f) * (0.40f + 0.60f * slashEnv);
                Vec3f s0 = new Vec3f(cx - dirX * halfL, cy - dirY * halfL, cz - dirZ * halfL);
                Vec3f s1 = new Vec3f(cx - perpX * halfW, cy - perpY * halfW, cz - perpZ * halfW);
                Vec3f s2 = new Vec3f(cx + dirX * halfL, cy + dirY * halfL, cz + dirZ * halfL);
                Vec3f s3 = new Vec3f(cx + perpX * halfW, cy + perpY * halfW, cz + perpZ * halfW);
                int outerAlpha = Math.max(0, Math.min(255, Math.round(230.0f * slashEnv * peerFactor)));
                if (outerAlpha > 2) {
                    addSolidQuad(
                            bodyOut,
                            glowOut,
                            maxTotal,
                            s0,
                            s1,
                            s2,
                            s3,
                            (outerAlpha << 24) | rgb);
                }

                float coreL = halfL * 0.80f;
                float coreW = halfW * 0.48f;
                Vec3f c0 = new Vec3f(cx - dirX * coreL, cy - dirY * coreL, cz - dirZ * coreL);
                Vec3f c1 = new Vec3f(cx - perpX * coreW, cy - perpY * coreW, cz - perpZ * coreW);
                Vec3f c2 = new Vec3f(cx + dirX * coreL, cy + dirY * coreL, cz + dirZ * coreL);
                Vec3f c3 = new Vec3f(cx + perpX * coreW, cy + perpY * coreW, cz + perpZ * coreW);
                int coreAlpha = Math.max(0, Math.min(255, Math.round(245.0f * slashEnv * peerFactor)));
                if (coreAlpha > 2) {
                    addAdditiveQuad(
                            bodyOut,
                            glowOut,
                            maxTotal,
                            c0,
                            c1,
                            c2,
                            c3,
                            (coreAlpha << 24) | 0xFFFFFF);
                }
            }

            // Crisp thin expanding impact ring (140ms)
            float outerR = flash.ringRadius();
            float thickness = (flash.crit() ? 0.052f : 0.034f) * (1.0f - 0.55f * flash.progress());
            float innerR = Math.max(0.015f, outerR - thickness);
            int ringAlpha = Math.max(0, Math.min(255, Math.round(205.0f * flash.alpha() * peerFactor)));
            if (ringAlpha > 2 && outerR > innerR) {
                int ringArgb = (ringAlpha << 24) | rgb;
                for (int i = 0; i < ringSegs; i++) {
                    if (bodyOut.size() + glowOut.size() >= maxTotal) {
                        break;
                    }
                    double a0 = (i / (double) ringSegs) * Math.PI * 2.0;
                    double a1 = ((i + 1) / (double) ringSegs) * Math.PI * 2.0;
                    float c0 = (float) Math.cos(a0);
                    float s0 = (float) Math.sin(a0);
                    float c1 = (float) Math.cos(a1);
                    float s1 = (float) Math.sin(a1);
                    float ox0 = camRight.x * c0 + camUp.x * s0;
                    float oy0 = camRight.y * c0 + camUp.y * s0;
                    float oz0 = camRight.z * c0 + camUp.z * s0;
                    float ox1 = camRight.x * c1 + camUp.x * s1;
                    float oy1 = camRight.y * c1 + camUp.y * s1;
                    float oz1 = camRight.z * c1 + camUp.z * s1;
                    addAdditiveQuad(
                            bodyOut,
                            glowOut,
                            maxTotal,
                            new Vec3f(cx + ox0 * innerR, cy + oy0 * innerR, cz + oz0 * innerR),
                            new Vec3f(cx + ox1 * innerR, cy + oy1 * innerR, cz + oz1 * innerR),
                            new Vec3f(cx + ox1 * outerR, cy + oy1 * outerR, cz + oz1 * outerR),
                            new Vec3f(cx + ox0 * outerR, cy + oy0 * outerR, cz + oz0 * outerR),
                            ringArgb);
                }
            }
        }
    }

    private static int addMeshQuadsWithCap(
            List<MeshQuad> src,
            List<MeshQuad> bodyOut,
            List<MeshQuad> glowOut,
            int maxTotal) {
        if (src == null || src.isEmpty()) {
            return 0;
        }
        int added = 0;
        for (MeshQuad q : src) {
            if (bodyOut.size() + glowOut.size() >= maxTotal) {
                break;
            }
            if (q.additive()) {
                glowOut.add(q);
            } else {
                bodyOut.add(q);
            }
            added++;
        }
        return added;
    }

    private static int addFilteredParticlesWithCap(
            List<ParticleSprite> src,
            VfxDensity density,
            Vec3 camPos,
            List<ParticleSprite> out,
            int maxTotal) {
        if (src == null || src.isEmpty() || out.size() >= maxTotal) {
            return 0;
        }
        List<ParticleSprite> filtered =
                PixelVfxMath.filterParticlesForDensity(
                        src, density, (float) camPos.x, (float) camPos.y, (float) camPos.z);
        if (filtered.isEmpty()) {
            return 0;
        }
        int remaining = maxTotal - out.size();
        int count = Math.min(remaining, filtered.size());
        if (count == filtered.size()) {
            out.addAll(filtered);
        } else {
            out.addAll(filtered.subList(0, count));
        }
        return count;
    }

    private static int addAuraParticlesWithCap(
            List<ParticleSprite> src,
            Vec3 camPos,
            List<ParticleSprite> out,
            int maxTotal) {
        if (src == null || src.isEmpty() || out.size() >= maxTotal) {
            return 0;
        }
        boolean finiteCam =
                camPos != null
                        && Double.isFinite(camPos.x)
                        && Double.isFinite(camPos.y)
                        && Double.isFinite(camPos.z);
        int added = 0;
        for (ParticleSprite p : src) {
            if (out.size() >= maxTotal) {
                break;
            }
            if (p == null) {
                continue;
            }
            if (finiteCam) {
                double dx = p.worldPos().x() - camPos.x;
                double dy = p.worldPos().y() - camPos.y;
                double dz = p.worldPos().z() - camPos.z;
                if (dx * dx + dy * dy + dz * dz < 1.0) {
                    continue;
                }
            }
            out.add(p);
            added++;
        }
        return added;
    }

    private static void submitDamagePopups(
            Font font,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            double camX,
            double camY,
            double camZ,
            Quaternionf camOri,
            List<PopupView> popups) {
        Vector3f camRight = new Vector3f(1f, 0f, 0f).rotate(camOri);
        for (PopupView popup : popups) {
            double wx = popup.worldX();
            double wy = popup.worldY() + 0.72;
            double wz = popup.worldZ();
            double dx = camX - wx;
            double dy = camY - wy;
            double dz = camZ - wz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double pull = dist > 1.8 ? Math.min(0.55, dist - 1.2) : 0.0;
            double invDist = dist > 1.0e-5 ? (1.0 / dist) : 0.0;
            wx += dx * invDist * pull + camRight.x() * 0.62;
            wy += dy * invDist * pull + camRight.y() * 0.62;
            wz += dz * invDist * pull + camRight.z() * 0.62;

            poseStack.pushPose();
            poseStack.translate(wx - camX, wy - camY, wz - camZ);
            poseStack.mulPose(camOri);
            float textScale = 0.034f * popup.scale();
            poseStack.scale(textScale, -textScale, textScale);
            float x = -font.width(popup.text()) / 2.0f;
            int alphaByte = Math.max(4, Math.min(255, Math.round(255.0f * popup.alpha())));
            int textColor = (alphaByte << 24) | (popup.rgb() & 0x00FFFFFF);
            int bgAlpha = Math.max(0, Math.min(185, Math.round(170.0f * popup.alpha())));
            int bgColor = (bgAlpha << 24) | 0x080D16;
            collector.submitText(
                    poseStack,
                    x,
                    -4.0f,
                    Component.literal(popup.text()).getVisualOrderText(),
                    true,
                    Font.DisplayMode.SEE_THROUGH,
                    FULLBRIGHT_LIGHT,
                    textColor,
                    bgColor,
                    0);
            poseStack.popPose();
        }
    }

    private static void submitDecalQuads(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<DecalQuad> quads,
            double camX,
            double camY,
            double camZ,
            boolean doubleSided) {
        for (DecalQuad q : quads) {
            int argb = q.argb();
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;

            float x0 = (float) (q.v0().x() - camX);
            float y0 = (float) (q.v0().y() - camY);
            float z0 = (float) (q.v0().z() - camZ);
            float x1 = (float) (q.v1().x() - camX);
            float y1 = (float) (q.v1().y() - camY);
            float z1 = (float) (q.v1().z() - camZ);
            float x2 = (float) (q.v2().x() - camX);
            float y2 = (float) (q.v2().y() - camY);
            float z2 = (float) (q.v2().z() - camZ);
            float x3 = (float) (q.v3().x() - camX);
            float y3 = (float) (q.v3().y() - camY);
            float z3 = (float) (q.v3().z() - camZ);

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, q.u0(), q.v0Uv(), 0f, 1f, 0f);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, q.u0(), q.v1Uv(), 0f, 1f, 0f);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, q.u1(), q.v1Uv(), 0f, 1f, 0f);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, q.u1(), q.v0Uv(), 0f, 1f, 0f);

            if (doubleSided) {
                emitVertex(pose, vc, x0, y0, z0, r, g, b, a, q.u0(), q.v0Uv(), 0f, -1f, 0f);
                emitVertex(pose, vc, x1, y1, z1, r, g, b, a, q.u1(), q.v0Uv(), 0f, -1f, 0f);
                emitVertex(pose, vc, x2, y2, z2, r, g, b, a, q.u1(), q.v1Uv(), 0f, -1f, 0f);
                emitVertex(pose, vc, x3, y3, z3, r, g, b, a, q.u0(), q.v1Uv(), 0f, -1f, 0f);
            }
        }
    }

    private static void submitTrailQuads(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<TrailQuad> quads,
            double camX,
            double camY,
            double camZ,
            boolean doubleSided) {
        for (TrailQuad q : quads) {
            int argb0 = q.argb();
            int a0 = (argb0 >>> 24) & 0xFF;
            int r0 = (argb0 >>> 16) & 0xFF;
            int g0 = (argb0 >>> 8) & 0xFF;
            int b0 = argb0 & 0xFF;

            int argb1 = q.argbEnd();
            int a1 = (argb1 >>> 24) & 0xFF;
            int r1 = (argb1 >>> 16) & 0xFF;
            int g1 = (argb1 >>> 8) & 0xFF;
            int b1 = argb1 & 0xFF;

            float x0 = (float) (q.v0().x() - camX);
            float y0 = (float) (q.v0().y() - camY);
            float z0 = (float) (q.v0().z() - camZ);
            float x1 = (float) (q.v1().x() - camX);
            float y1 = (float) (q.v1().y() - camY);
            float z1 = (float) (q.v1().z() - camZ);
            float x2 = (float) (q.v2().x() - camX);
            float y2 = (float) (q.v2().y() - camY);
            float z2 = (float) (q.v2().z() - camZ);
            float x3 = (float) (q.v3().x() - camX);
            float y3 = (float) (q.v3().y() - camY);
            float z3 = (float) (q.v3().z() - camZ);

            float e1x = x1 - x0;
            float e1y = y1 - y0;
            float e1z = z1 - z0;
            float e2x = x2 - x0;
            float e2y = y2 - y0;
            float e2z = z2 - z0;
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (Float.isFinite(lenSq) && lenSq > 1e-10f) {
                float invLen = (float) (1.0 / Math.sqrt(lenSq));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            } else {
                nx = 0f;
                ny = 1f;
                nz = 0f;
            }

            emitVertex(pose, vc, x0, y0, z0, r0, g0, b0, a0, q.u0(), q.v0Uv(), nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r1, g1, b1, a1, q.u1(), q.v0Uv(), nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r1, g1, b1, a1, q.u1(), q.v1Uv(), nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r0, g0, b0, a0, q.u0(), q.v1Uv(), nx, ny, nz);

            // Only culled render types (eyes) need reverse winding; unculled emissive avoids double overdraw.
            if (doubleSided) {
                emitVertex(pose, vc, x0, y0, z0, r0, g0, b0, a0, q.u0(), q.v0Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x3, y3, z3, r0, g0, b0, a0, q.u0(), q.v1Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x2, y2, z2, r1, g1, b1, a1, q.u1(), q.v1Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x1, y1, z1, r1, g1, b1, a1, q.u1(), q.v0Uv(), -nx, -ny, -nz);
            }
        }
    }

    private static void submitMeshQuads(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<MeshQuad> quads,
            double camX,
            double camY,
            double camZ,
            boolean doubleSided) {
        for (MeshQuad q : quads) {
            int argb = q.argb();
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;

            float x0 = (float) (q.v0().x() - camX);
            float y0 = (float) (q.v0().y() - camY);
            float z0 = (float) (q.v0().z() - camZ);
            float x1 = (float) (q.v1().x() - camX);
            float y1 = (float) (q.v1().y() - camY);
            float z1 = (float) (q.v1().z() - camZ);
            float x2 = (float) (q.v2().x() - camX);
            float y2 = (float) (q.v2().y() - camY);
            float z2 = (float) (q.v2().z() - camZ);
            float x3 = (float) (q.v3().x() - camX);
            float y3 = (float) (q.v3().y() - camY);
            float z3 = (float) (q.v3().z() - camZ);

            float e1x = x1 - x0;
            float e1y = y1 - y0;
            float e1z = z1 - z0;
            float e2x = x2 - x0;
            float e2y = y2 - y0;
            float e2z = z2 - z0;
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (Float.isFinite(lenSq) && lenSq > 1e-10f) {
                float invLen = (float) (1.0 / Math.sqrt(lenSq));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            } else {
                nx = 0f;
                ny = 1f;
                nz = 0f;
            }

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, nx, ny, nz);

            if (doubleSided) {
                emitVertex(pose, vc, x0, y0, z0, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, -nx, -ny, -nz);
                emitVertex(pose, vc, x3, y3, z3, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, -nx, -ny, -nz);
                emitVertex(pose, vc, x2, y2, z2, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, -nx, -ny, -nz);
                emitVertex(pose, vc, x1, y1, z1, r, g, b, a, WHITE_TEXEL_U, WHITE_TEXEL_V, -nx, -ny, -nz);
            }
        }
    }

    private static void submitParticles(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<ParticleSprite> particles,
            double camX,
            double camY,
            double camZ,
            Quaternionf camOri) {
        Vector3f camRight = new Vector3f(1f, 0f, 0f).rotate(camOri);
        Vector3f camUp = new Vector3f(0f, 1f, 0f).rotate(camOri);
        Vector3f camFwd = new Vector3f(0f, 0f, 1f).rotate(camOri);
        float nx = camFwd.x;
        float ny = camFwd.y;
        float nz = camFwd.z;

        for (ParticleSprite p : particles) {
            Vec3f wp = p.worldPos();
            float cx = (float) (wp.x() - camX);
            float cy = (float) (wp.y() - camY);
            float cz = (float) (wp.z() - camZ);
            float half = p.size() * 0.5f;

            int idx = Math.max(0, Math.min(15, p.atlasIndex()));
            int col = idx % 4;
            int row = idx / 4;
            float u0 = col * 0.25f + 0.004f;
            float u1 = (col + 1) * 0.25f - 0.004f;
            float v0 = row * 0.25f + 0.004f;
            float v1 = (row + 1) * 0.25f - 0.004f;

            float rx;
            float ry;
            float rz;
            float ux;
            float uy;
            float uz;

            if (p.stretch() > 1.05f) {
                Vec3f vel = p.velDir();
                float projR =
                        vel.x() * camRight.x + vel.y() * camRight.y + vel.z() * camRight.z;
                float projU = vel.x() * camUp.x + vel.y() * camUp.y + vel.z() * camUp.z;
                float projLenSq = projR * projR + projU * projU;
                float halfLen = half * p.stretch();
                float halfWid = half * 0.65f;
                if (Float.isFinite(projLenSq) && projLenSq > 1e-4f) {
                    float invLen = (float) (1.0 / Math.sqrt(projLenSq));
                    float dirR = projR * invLen;
                    float dirU = projU * invLen;
                    rx = (camRight.x * dirU - camUp.x * dirR) * halfWid;
                    ry = (camRight.y * dirU - camUp.y * dirR) * halfWid;
                    rz = (camRight.z * dirU - camUp.z * dirR) * halfWid;
                    ux = (camRight.x * dirR + camUp.x * dirU) * halfLen;
                    uy = (camRight.y * dirR + camUp.y * dirU) * halfLen;
                    uz = (camRight.z * dirR + camUp.z * dirU) * halfLen;
                } else {
                    float cos = (float) Math.cos(p.rotRad());
                    float sin = (float) Math.sin(p.rotRad());
                    rx = (camRight.x * cos - camUp.x * sin) * halfWid;
                    ry = (camRight.y * cos - camUp.y * sin) * halfWid;
                    rz = (camRight.z * cos - camUp.z * sin) * halfWid;
                    ux = (camRight.x * sin + camUp.x * cos) * halfLen;
                    uy = (camRight.y * sin + camUp.y * cos) * halfLen;
                    uz = (camRight.z * sin + camUp.z * cos) * halfLen;
                }
            } else {
                float angle;
                if (idx == 7) {
                    // Keep SKULL upright with gentle symmetric sway matching Web Studio.
                    angle = (float) (Math.sin(p.rotRad()) * 0.14);
                } else if (idx == 8) {
                    // Gentle rune glyph rotation matching Web Studio.
                    angle = p.rotRad() * 0.35f;
                } else {
                    angle = p.rotRad();
                }
                float cos = (float) Math.cos(angle);
                float sin = (float) Math.sin(angle);
                rx = (camRight.x * cos - camUp.x * sin) * half;
                ry = (camRight.y * cos - camUp.y * sin) * half;
                rz = (camRight.z * cos - camUp.z * sin) * half;
                ux = (camRight.x * sin + camUp.x * cos) * half;
                uy = (camRight.y * sin + camUp.y * cos) * half;
                uz = (camRight.z * sin + camUp.z * cos) * half;
            }

            int argb = p.argb();
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;

            float x0 = cx - rx - ux;
            float y0 = cy - ry - uy;
            float z0 = cz - rz - uz;
            float x1 = cx + rx - ux;
            float y1 = cy + ry - uy;
            float z1 = cz + rz - uz;
            float x2 = cx + rx + ux;
            float y2 = cy + ry + uy;
            float z2 = cz + rz + uz;
            float x3 = cx - rx + ux;
            float y3 = cy - ry + uy;
            float z3 = cz - rz + uz;

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, u0, v1, nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, u1, v1, nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, u1, v0, nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, u0, v0, nx, ny, nz);
        }
    }

    private static void submitAfterimages(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<PositionedAfterimage> afterimages,
            double camX,
            double camY,
            double camZ) {
        Matrix4f rootMat = new Matrix4f();
        Matrix4f bodyMat = new Matrix4f();
        Matrix4f partMat = new Matrix4f();
        Matrix4f lowerMat = new Matrix4f();
        Vector3f[] corners = new Vector3f[8];
        for (int i = 0; i < 8; i++) {
            corners[i] = new Vector3f();
        }
        Vector3f normal = new Vector3f();
        float s = PLAYER_SILHOUETTE_SCALE;

        for (PositionedAfterimage item : afterimages) {
            AfterimageGhost ghost = item.ghost();
            if (ghost == null || ghost.pose() == null) {
                continue;
            }
            int alpha = Math.max(0, Math.min(255, Math.round(ghost.alpha() * 255f)));
            if (alpha <= 0) {
                continue;
            }
            int rgb = ghost.rgb() & 0xFFFFFF;
            int r = (rgb >>> 16) & 0xFF;
            int g = (rgb >>> 8) & 0xFF;
            int b = rgb & 0xFF;

            float gx = (float) (item.actorX() + ghost.offsetX() - camX);
            float gy = (float) (item.actorY() + ghost.offsetY() - camY);
            float gz = (float) (item.actorZ() + ghost.offsetZ() - camZ);
            float yawRad = (float) -Math.toRadians(finiteOrZero(item.bodyYawDeg()));
            rootMat.identity().translate(gx, gy, gz).rotateY(yawRad);

            EvaluatedFrame ef = ghost.pose();
            BonePose rootBone = ef.bone("root");
            BonePose body = ef.bone("body");
            boolean hasRootPos =
                    Math.abs(finiteOrZero(rootBone.pos().x()))
                                    + Math.abs(finiteOrZero(rootBone.pos().y()))
                                    + Math.abs(finiteOrZero(rootBone.pos().z()))
                            > 1.0e-5f;
            boolean useBodyAsRootFallback = !hasRootPos && !ef.hasAnyRootPos();
            float rxPos = clampRoot(useBodyAsRootFallback ? body.pos().x() : rootBone.pos().x());
            float ryPos = clampRoot(useBodyAsRootFallback ? body.pos().y() : rootBone.pos().y());
            float rzPos = clampRoot(useBodyAsRootFallback ? body.pos().z() : rootBone.pos().z());
            rootMat.translate(rxPos, ryPos, rzPos);
            float pivotY = RigPoseMapper.ROOT_ROTATION_PIVOT_Y * s;
            Vec3f rRot = rootBone.rot();
            Vec3f rScale = rootBone.scale();
            float rsx = clampAfterimageScale(rScale.x());
            float rsy = clampAfterimageScale(rScale.y());
            float rsz = clampAfterimageScale(rScale.z());
            boolean hasRootRot =
                    Math.abs(finiteOrZero(rRot.x())) > 1.0e-4f
                            || Math.abs(finiteOrZero(rRot.y())) > 1.0e-4f
                            || Math.abs(finiteOrZero(rRot.z())) > 1.0e-4f;
            boolean hasRootScale =
                    Math.abs(rsx - 1.0f) > 1.0e-4f
                            || Math.abs(rsy - 1.0f) > 1.0e-4f
                            || Math.abs(rsz - 1.0f) > 1.0e-4f;
            if (hasRootRot || hasRootScale) {
                rootMat.translate(0f, pivotY, 0f);
                if (hasRootRot) {
                    float rry = (float) Math.toRadians(finiteOrZero(rRot.y()));
                    float rrx = (float) Math.toRadians(finiteOrZero(rRot.x()));
                    float rrz = (float) Math.toRadians(finiteOrZero(rRot.z()));
                    if (rry != 0f) rootMat.rotateY(rry);
                    if (rrx != 0f) rootMat.rotateX(rrx);
                    if (rrz != 0f) rootMat.rotateZ(rrz);
                }
                if (hasRootScale) {
                    rootMat.scale(rsx, rsy, rsz);
                }
                rootMat.translate(0f, -pivotY, 0f);
            }

            float bx = useBodyAsRootFallback ? 0f : finiteOrZero(body.pos().x());
            float by = useBodyAsRootFallback ? 0f : finiteOrZero(body.pos().y());
            float bz = useBodyAsRootFallback ? 0f : finiteOrZero(body.pos().z());

            // Torso
            applyBoneTransform(bodyMat, rootMat, bx, 0.75f * s + by, bz, body.rot());
            emitSilhouetteBox(
                    pose, vc, bodyMat, corners, normal, 0f, 0.375f * s, 0f, 0.25f * s, 0.375f * s,
                    0.125f * s, r, g, b, alpha);

            // Head (child of body)
            BonePose head = ef.bone("head");
            applyBoneTransform(
                    partMat,
                    bodyMat,
                    finiteOrZero(head.pos().x()),
                    0.75f * s + finiteOrZero(head.pos().y()),
                    finiteOrZero(head.pos().z()),
                    head.rot());
            emitSilhouetteBox(
                    pose, vc, partMat, corners, normal, 0f, 0.25f * s, 0f, 0.25f * s, 0.25f * s,
                    0.25f * s, r, g, b, alpha);

            // Right Arm + Split Forearm (child of body)
            BonePose rightArm = ef.bone("rightArm");
            applyBoneTransform(
                    partMat,
                    bodyMat,
                    -0.375f * s + finiteOrZero(rightArm.pos().x()),
                    0.625f * s + finiteOrZero(rightArm.pos().y()),
                    finiteOrZero(rightArm.pos().z()),
                    rightArm.rot());
            emitSilhouetteBox(
                    pose, vc, partMat, corners, normal, 0f, -0.0625f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);
            BonePose rightForearm = ef.bone("rightForearm");
            applyBoneTransform(
                    lowerMat,
                    partMat,
                    finiteOrZero(rightForearm.pos().x()),
                    -0.25f * s + finiteOrZero(rightForearm.pos().y()),
                    finiteOrZero(rightForearm.pos().z()),
                    rightForearm.rot());
            emitSilhouetteBox(
                    pose, vc, lowerMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);

            // Left Arm + Split Forearm (child of body)
            BonePose leftArm = ef.bone("leftArm");
            applyBoneTransform(
                    partMat,
                    bodyMat,
                    0.375f * s + finiteOrZero(leftArm.pos().x()),
                    0.625f * s + finiteOrZero(leftArm.pos().y()),
                    finiteOrZero(leftArm.pos().z()),
                    leftArm.rot());
            emitSilhouetteBox(
                    pose, vc, partMat, corners, normal, 0f, -0.0625f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);
            BonePose leftForearm = ef.bone("leftForearm");
            applyBoneTransform(
                    lowerMat,
                    partMat,
                    finiteOrZero(leftForearm.pos().x()),
                    -0.25f * s + finiteOrZero(leftForearm.pos().y()),
                    finiteOrZero(leftForearm.pos().z()),
                    leftForearm.rot());
            emitSilhouetteBox(
                    pose, vc, lowerMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);

            // Right Leg + Split Shin
            BonePose rightLeg = ef.bone("rightLeg");
            applyBoneTransform(
                    partMat,
                    rootMat,
                    -0.125f * s + finiteOrZero(rightLeg.pos().x()),
                    0.75f * s + finiteOrZero(rightLeg.pos().y()),
                    finiteOrZero(rightLeg.pos().z()),
                    rightLeg.rot());
            emitSilhouetteBox(
                    pose, vc, partMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);
            BonePose rightShin = ef.bone("rightShin");
            applyBoneTransform(
                    lowerMat,
                    partMat,
                    finiteOrZero(rightShin.pos().x()),
                    -0.375f * s + finiteOrZero(rightShin.pos().y()),
                    finiteOrZero(rightShin.pos().z()),
                    rightShin.rot());
            emitSilhouetteBox(
                    pose, vc, lowerMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);

            // Left Leg + Split Shin
            BonePose leftLeg = ef.bone("leftLeg");
            applyBoneTransform(
                    partMat,
                    rootMat,
                    0.125f * s + finiteOrZero(leftLeg.pos().x()),
                    0.75f * s + finiteOrZero(leftLeg.pos().y()),
                    finiteOrZero(leftLeg.pos().z()),
                    leftLeg.rot());
            emitSilhouetteBox(
                    pose, vc, partMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);
            BonePose leftShin = ef.bone("leftShin");
            applyBoneTransform(
                    lowerMat,
                    partMat,
                    finiteOrZero(leftShin.pos().x()),
                    -0.375f * s + finiteOrZero(leftShin.pos().y()),
                    finiteOrZero(leftShin.pos().z()),
                    leftShin.rot());
            emitSilhouetteBox(
                    pose, vc, lowerMat, corners, normal, 0f, -0.1875f * s, 0f, 0.125f * s,
                    0.1875f * s, 0.125f * s, r, g, b, alpha);
        }
    }

    private static void applyBoneTransform(
            Matrix4f dst, Matrix4f parent, float tx, float ty, float tz, Vec3f rotDeg) {
        dst.set(parent).translate(tx, ty, tz);
        if (rotDeg != null) {
            float ry = (float) Math.toRadians(finiteOrZero(rotDeg.y()));
            float rx = (float) Math.toRadians(finiteOrZero(rotDeg.x()));
            float rz = (float) Math.toRadians(finiteOrZero(rotDeg.z()));
            if (ry != 0f) {
                dst.rotateY(ry);
            }
            if (rx != 0f) {
                dst.rotateX(rx);
            }
            if (rz != 0f) {
                dst.rotateZ(rz);
            }
        }
    }

    private static void emitSilhouetteBox(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Matrix4f mat,
            Vector3f[] c,
            Vector3f n,
            float cx,
            float cy,
            float cz,
            float hx,
            float hy,
            float hz,
            int r,
            int g,
            int b,
            int a) {
        float x0 = cx - hx;
        float x1 = cx + hx;
        float y0 = cy - hy;
        float y1 = cy + hy;
        float z0 = cz - hz;
        float z1 = cz + hz;

        mat.transformPosition(x0, y0, z0, c[0]);
        mat.transformPosition(x1, y0, z0, c[1]);
        mat.transformPosition(x1, y1, z0, c[2]);
        mat.transformPosition(x0, y1, z0, c[3]);
        mat.transformPosition(x0, y0, z1, c[4]);
        mat.transformPosition(x1, y0, z1, c[5]);
        mat.transformPosition(x1, y1, z1, c[6]);
        mat.transformPosition(x0, y1, z1, c[7]);

        emitBoxFace(pose, vc, mat, n, 0f, 0f, 1f, c[4], c[5], c[6], c[7], r, g, b, a, 0.96f);
        emitBoxFace(pose, vc, mat, n, 0f, 0f, -1f, c[1], c[0], c[3], c[2], r, g, b, a, 0.90f);
        emitBoxFace(pose, vc, mat, n, 1f, 0f, 0f, c[5], c[1], c[2], c[6], r, g, b, a, 0.86f);
        emitBoxFace(pose, vc, mat, n, -1f, 0f, 0f, c[0], c[4], c[7], c[3], r, g, b, a, 0.86f);
        emitBoxFace(pose, vc, mat, n, 0f, 1f, 0f, c[7], c[6], c[2], c[3], r, g, b, a, 1.00f);
        emitBoxFace(pose, vc, mat, n, 0f, -1f, 0f, c[0], c[1], c[5], c[4], r, g, b, a, 0.78f);
    }

    private static void emitBoxFace(
            PoseStack.Pose pose,
            VertexConsumer vc,
            Matrix4f mat,
            Vector3f n,
            float lnx,
            float lny,
            float lnz,
            Vector3f p0,
            Vector3f p1,
            Vector3f p2,
            Vector3f p3,
            int r,
            int g,
            int b,
            int a,
            float shade) {
        mat.transformDirection(lnx, lny, lnz, n);
        float lenSq = n.lengthSquared();
        if (Float.isFinite(lenSq) && lenSq > 1e-10f) {
            n.div((float) Math.sqrt(lenSq));
        } else {
            n.set(0f, 1f, 0f);
        }
        int sr = Math.min(255, Math.round(r * shade));
        int sg = Math.min(255, Math.round(g * shade));
        int sb = Math.min(255, Math.round(b * shade));
        emitVertex(pose, vc, p0.x, p0.y, p0.z, sr, sg, sb, a, WHITE_TEXEL_U, WHITE_TEXEL_V, n.x, n.y, n.z);
        emitVertex(pose, vc, p1.x, p1.y, p1.z, sr, sg, sb, a, WHITE_TEXEL_U, WHITE_TEXEL_V, n.x, n.y, n.z);
        emitVertex(pose, vc, p2.x, p2.y, p2.z, sr, sg, sb, a, WHITE_TEXEL_U, WHITE_TEXEL_V, n.x, n.y, n.z);
        emitVertex(pose, vc, p3.x, p3.y, p3.z, sr, sg, sb, a, WHITE_TEXEL_U, WHITE_TEXEL_V, n.x, n.y, n.z);
    }

    private static void submitBloomHalos(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<BloomHalo> halos,
            double camX,
            double camY,
            double camZ,
            Quaternionf camOri) {
        Vector3f camRight = new Vector3f(1f, 0f, 0f).rotate(camOri);
        Vector3f camUp = new Vector3f(0f, 1f, 0f).rotate(camOri);
        Vector3f camFwd = new Vector3f(0f, 0f, 1f).rotate(camOri);
        float nx = camFwd.x;
        float ny = camFwd.y;
        float nz = camFwd.z;

        for (BloomHalo halo : halos) {
            Vec3f wp = halo.worldPos();
            float rad = halo.radius();
            if (wp == null || !Float.isFinite(rad) || rad <= 0f) {
                continue;
            }
            float cx = (float) (wp.x() - camX);
            float cy = (float) (wp.y() - camY);
            float cz = (float) (wp.z() - camZ);
            float rx = camRight.x * rad;
            float ry = camRight.y * rad;
            float rz = camRight.z * rad;
            float ux = camUp.x * rad;
            float uy = camUp.y * rad;
            float uz = camUp.z * rad;

            int argb = halo.argb();
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;

            float x0 = cx - rx - ux;
            float y0 = cy - ry - uy;
            float z0 = cz - rz - uz;
            float x1 = cx + rx - ux;
            float y1 = cy + ry - uy;
            float z1 = cz + rz - uz;
            float x2 = cx + rx + ux;
            float y2 = cy + ry + uy;
            float z2 = cz + rz + uz;
            float x3 = cx - rx + ux;
            float y3 = cy - ry + uy;
            float z3 = cz - rz + uz;

            // Emit both windings for culled eyes() pass so exactly one front face is drawn.
            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, 0f, 1f, nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, 1f, 1f, nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, 1f, 0f, nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, 0f, 0f, nx, ny, nz);

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, 0f, 1f, -nx, -ny, -nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, 0f, 0f, -nx, -ny, -nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, 1f, 0f, -nx, -ny, -nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, 1f, 1f, -nx, -ny, -nz);
        }
    }

    private static float clampRoot(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        float limit = RigPoseMapper.MAX_ROOT_WORLD_OFFSET;
        return Math.max(-limit, Math.min(limit, v));
    }

    private static float clampAfterimageScale(float v) {
        if (!Float.isFinite(v)) {
            return 1.0f;
        }
        return Math.max(RigPoseMapper.MIN_ROOT_SCALE, Math.min(RigPoseMapper.MAX_ROOT_SCALE, v));
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static void emitVertex(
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
            float nz) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }
}
