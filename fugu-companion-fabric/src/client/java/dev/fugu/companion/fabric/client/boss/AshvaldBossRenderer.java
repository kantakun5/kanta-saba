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
import dev.fugu.companion.client.boss.AshvaldSlashTrailMath.RockDebris;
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

    private static final AshvaldCapePhysics CAPE_PHYSICS = new AshvaldCapePhysics();
    private static final AshvaldSlashTrailMath SLASH_TRAIL = new AshvaldSlashTrailMath();

    private static UUID lastEntityUuid;
    private static long lastFrameNanos;
    private static double lastBossX;
    private static double lastBossY;
    private static double lastBossZ;
    private static float lastBossYaw;
    private static boolean hasPrevTransform;
    private static int lastEventSeq = Integer.MIN_VALUE;
    private static boolean prevImpactFrame;
    private static long lastDragSparkMs;
    private static boolean errorLogged;

    private AshvaldBossRenderer() {}

    public static void register() {
        LevelRenderEvents.COLLECT_SUBMITS.register(AshvaldBossRenderer::onCollectSubmits);
    }

    public static synchronized void resetState() {
        CAPE_PHYSICS.reset();
        SLASH_TRAIL.clear();
        lastEntityUuid = null;
        lastFrameNanos = 0L;
        hasPrevTransform = false;
        lastEventSeq = Integer.MIN_VALUE;
        prevImpactFrame = false;
        lastDragSparkMs = 0L;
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

            synchronized (AshvaldBossRenderer.class) {
                UUID entityUuid = sample.snapshot().entityUuid();
                if (entityUuid != null && !entityUuid.equals(lastEntityUuid)) {
                    CAPE_PHYSICS.reset();
                    SLASH_TRAIL.clear();
                    lastEntityUuid = entityUuid;
                    hasPrevTransform = false;
                    lastEventSeq = Integer.MIN_VALUE;
                    prevImpactFrame = false;
                    lastDragSparkMs = 0L;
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

                boolean slashActive = motion.slashActive() || sample.slashBurst();
                boolean molten = sample.moltenIgnited();
                SLASH_TRAIL.recordSwordSample(worldGuard, worldTip, nowMs, slashActive, molten);

                boolean eventTriggered =
                        sample.eventSeq() != lastEventSeq && lastEventSeq != Integer.MIN_VALUE;
                boolean impactRising = motion.impactFrame() && !prevImpactFrame;
                lastEventSeq = sample.eventSeq();
                prevImpactFrame = motion.impactFrame();

                if ((eventTriggered && (sample.slashBurst() || motion.impactFrame()))
                        || impactRising) {
                    double impactX = (worldGuard.x() + worldTip.x()) * 0.5;
                    double impactZ = (worldGuard.z() + worldTip.z()) * 0.5;
                    SLASH_TRAIL.spawnGroundFissure(
                            impactX,
                            ry + 0.03,
                            impactZ,
                            fkYawDeg,
                            molten ? 5.8f : 4.2f,
                            molten ? 1.45f : 1.05f,
                            nowMs,
                            molten ? 2_400L : 1_800L,
                            molten);
                    SLASH_TRAIL.spawnDebrisBurst(
                            impactX,
                            ry + 0.15,
                            impactZ,
                            reduceMotion ? 6 : 14,
                            molten ? 1.25f : 0.95f,
                            molten,
                            nowMs ^ (sample.eventSeq() * 31L));
                }

                // Weapon-drag ground sparks
                if ((motion.weaponDragging() || sample.weaponDragging())
                        && (nowMs - lastDragSparkMs) >= (reduceMotion ? 220L : 95L)) {
                    lastDragSparkMs = nowMs;
                    SLASH_TRAIL.spawnDebrisBurst(
                            worldTip.x(),
                            Math.max(ry + 0.08, worldTip.y()),
                            worldTip.z(),
                            reduceMotion ? 1 : 3,
                            0.45f,
                            true,
                            nowMs);
                }

                SLASH_TRAIL.stepDebris(dtSec);
                ribbonQuads = SLASH_TRAIL.buildRibbonQuads(nowMs, molten);
                fissures = SLASH_TRAIL.activeFissures(nowMs);
                debrisList = SLASH_TRAIL.activeDebris();
            }

            // Compute world lighting at Ashvald's torso with subtle ambient floor so dark iron reads crisply
            BlockPos lightPos = BlockPos.containing(rx, ry + 1.8, rz);
            int blockLight = Math.max(7, client.level.getBrightness(LightLayer.BLOCK, lightPos));
            int skyLight = Math.max(8, client.level.getBrightness(LightLayer.SKY, lightPos));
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
            final boolean phase2 = sample.moltenIgnited();
            final List<TrailQuad> finalRibbons = ribbonQuads;
            final List<GroundFissure> finalFissures = fissures;
            final List<RockDebris> finalDebris = debrisList;

            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();

            // Pass 1: Non-voxel black-iron gothic armor, greatsword, and tattered cape
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) ->
                            submitArmorPass(
                                    pose, vc, finalSkeleton, relX, relY, relZ, packedLight));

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
                                    phase2));

            // Pass 3: 3D Greatsword Slash Ribbon (translucent edge + incandescent eyes core)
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

            // Pass 4: Ground Fissure Decals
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
            int packedLight) {
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        for (BoneId boneId : BoneId.values()) {
            BoneMesh mesh = meshes.get(boneId);
            if (mesh == null || mesh.armorQuads().isEmpty()) {
                continue;
            }
            Mat4f mat = skeleton.matrix(boneId);
            for (Quad q : mesh.armorQuads()) {
                emitTransformedQuad(pose, vc, mat, q, relX, relY, relZ, q.argb(), packedLight);
            }
        }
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
            boolean phase2) {
        float baseGlow = Math.clamp(0.45f + emissiveBoost * 0.55f, 0.25f, 1.0f);
        Map<BoneId, BoneMesh> meshes = AshvaldMeshGeometry.boneMeshes();
        for (BoneId boneId : BoneId.values()) {
            BoneMesh mesh = meshes.get(boneId);
            if (mesh == null || mesh.emissiveQuads().isEmpty()) {
                continue;
            }
            Mat4f mat = skeleton.matrix(boneId);
            for (Quad q : mesh.emissiveQuads()) {
                float intensity = baseGlow;
                if (q.bladeSpanT() >= 0.0f) {
                    if (phase2) {
                        // Smooth molten wave from hilt (0.0) to blade tip (1.0)
                        float waveEdge = ignitionWave * 1.18f;
                        float localWave = Math.clamp((waveEdge - q.bladeSpanT()) / 0.20f, 0.0f, 1.0f);
                        intensity = Math.clamp(0.18f + localWave * (0.65f + 0.35f * emissiveBoost), 0.0f, 1.0f);
                    } else {
                        // Subtle smoldering embers in Phase 1
                        intensity = Math.clamp(0.18f + emissiveBoost * 0.24f, 0.12f, 0.50f);
                    }
                } else if (phase2) {
                    intensity = Math.clamp(0.65f + emissiveBoost * 0.35f, 0.55f, 1.0f);
                }
                int c = Math.clamp(Math.round(intensity * 255.0f), 0, 255);
                int tint = (0xFF << 24) | (c << 16) | (c << 8) | c;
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
        for (TrailQuad q : quads) {
            int argb = corePass ? q.coreArgb() : q.edgeArgb();
            int a = Math.clamp(Math.round(q.alpha() * (corePass ? 230.0f : 195.0f)), 0, 255);
            if (a <= 2) {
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

            float u0 = uv.lerpU(q.u0());
            float u1 = uv.lerpU(q.u1());
            float vBase = uv.v0();
            float vTip = uv.v1();

            // Double-sided ribbon so slashes stay visible from any camera angle
            emitRawVertex(pose, vc, b0x, b0y, b0z, r, g, b, a, u0, vBase, 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, t0x, t0y, t0z, r, g, b, a, u0, vTip, 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, t1x, t1y, t1z, r, g, b, a, u1, vTip, 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, b1x, b1y, b1z, r, g, b, a, u1, vBase, 0, 1, 0, FULLBRIGHT_LIGHT);

            emitRawVertex(pose, vc, b0x, b0y, b0z, r, g, b, a, u0, vBase, 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, b1x, b1y, b1z, r, g, b, a, u1, vBase, 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, t1x, t1y, t1z, r, g, b, a, u1, vTip, 0, -1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, t0x, t0y, t0z, r, g, b, a, u0, vTip, 0, -1, 0, FULLBRIGHT_LIGHT);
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
            int rgb = emissivePass ? Math.clamp(Math.round(alpha * 255.0f), 0, 255) : 255;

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

            emitRawVertex(pose, vc, x0, cy, z0, rgb, rgb, rgb, a, uv.u0(), uv.v0(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x3, cy, z3, rgb, rgb, rgb, a, uv.u0(), uv.v1(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x2, cy, z2, rgb, rgb, rgb, a, uv.u1(), uv.v1(), 0, 1, 0, FULLBRIGHT_LIGHT);
            emitRawVertex(pose, vc, x1, cy, z1, rgb, rgb, rgb, a, uv.u1(), uv.v0(), 0, 1, 0, FULLBRIGHT_LIGHT);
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
            int c = Math.clamp(Math.round(d.alpha() * 255.0f), 0, 255);
            int tint = emissivePass ? ((0xFF << 24) | (c << 16) | (c << 8) | c) : 0xFFFFFFFF;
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
        Vec3f p0 = mat.transformPoint(q.x0(), q.y0(), q.z0());
        Vec3f p1 = mat.transformPoint(q.x1(), q.y1(), q.z1());
        Vec3f p2 = mat.transformPoint(q.x2(), q.y2(), q.z2());
        Vec3f p3 = mat.transformPoint(q.x3(), q.y3(), q.z3());
        Vec3f n = mat.transformDirection(q.nx(), q.ny(), q.nz()).normalize();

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
