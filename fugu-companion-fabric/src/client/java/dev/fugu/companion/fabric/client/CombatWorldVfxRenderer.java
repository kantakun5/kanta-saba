package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders 3D world-space crescent weapon slash trails (2-layer emissive) and deterministic
 * pixel-art combat particles for both the local player and nearby multiplayer actors.
 */
public final class CombatWorldVfxRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final int MAX_FRAME_TRAIL_QUADS = 2048;
    public static final int MAX_FRAME_PARTICLES = 1024;
    private static final double MAX_ACTOR_DISTANCE_SQ = 64.0 * 64.0;
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;

    public static final Identifier TRAIL_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/pixel_trail.png");
    public static final Identifier PARTICLE_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/vfx/pixel_particle.png");

    private static boolean errorLogged;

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
            boolean reduceMotion = FovClientSettings.reduceMotion();
            float partialTick = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            UUID localId = client.player.getUUID();
            Vec3 localPos = client.player.getPosition(partialTick);

            List<TrailQuad> outerTrails = new ArrayList<>();
            List<TrailQuad> coreTrails = new ArrayList<>();
            List<ParticleSprite> particles = new ArrayList<>();

            CombatMotionRuntime runtime = CombatMotionRuntime.get();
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
                if (!actorId.equals(localId) && pPos.distanceToSqr(localPos) > MAX_ACTOR_DISTANCE_SQ) {
                    continue;
                }
                WorldVfxSample sample = runtime.sampleWorldVfx(actorId, localId);
                if (sample == null || sample.clip() == null) {
                    continue;
                }
                int trailCount = outerTrails.size() + coreTrails.size();
                if (trailCount >= MAX_FRAME_TRAIL_QUADS && particles.size() >= MAX_FRAME_PARTICLES) {
                    break;
                }
                float bodyYawDeg = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
                if (trailCount < MAX_FRAME_TRAIL_QUADS) {
                    List<TrailQuad> actorTrails =
                            PixelVfxMath.buildTrailQuads(
                                    sample.clip(),
                                    sample.currentFrame(),
                                    (float) pPos.x,
                                    (float) pPos.y,
                                    (float) pPos.z,
                                    bodyYawDeg,
                                    reduceMotion);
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
                if (particles.size() < MAX_FRAME_PARTICLES) {
                    List<ParticleSprite> actorParticles =
                            PixelVfxMath.buildParticles(
                                    sample.clip(),
                                    sample.currentFrame(),
                                    (float) pPos.x,
                                    (float) pPos.y,
                                    (float) pPos.z,
                                    bodyYawDeg,
                                    reduceMotion);
                    int remaining = MAX_FRAME_PARTICLES - particles.size();
                    if (actorParticles.size() <= remaining) {
                        particles.addAll(actorParticles);
                    } else {
                        particles.addAll(actorParticles.subList(0, remaining));
                    }
                }
            }

            int totalTrails = outerTrails.size() + coreTrails.size();
            if (totalTrails == 0 && particles.isEmpty()) {
                return;
            }

            final double camX = camPos.x;
            final double camY = camPos.y;
            final double camZ = camPos.z;

            if (!outerTrails.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(TRAIL_TEX, false),
                        (pose, vc) ->
                                submitTrailQuads(
                                        pose, vc, outerTrails, camX, camY, camZ, false));
            }
            if (!coreTrails.isEmpty()) {
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.eyes(TRAIL_TEX),
                        (pose, vc) ->
                                submitTrailQuads(
                                        pose, vc, coreTrails, camX, camY, camZ, true));
            }
            if (!particles.isEmpty()) {
                final Quaternionf camOriCopy = new Quaternionf(camOri);
                collector.submitCustomGeometry(
                        poseStack,
                        RenderTypes.entityTranslucentEmissive(PARTICLE_TEX, false),
                        (pose, vc) ->
                                submitParticles(
                                        pose, vc, particles, camX, camY, camZ, camOriCopy));
            }
            runtime.recordWorldVfxSubmit(totalTrails, particles.size());
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("CombatWorldVfxRenderer failed", t);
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

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, q.u0(), q.v0Uv(), nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, q.u1(), q.v0Uv(), nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, q.u1(), q.v1Uv(), nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, q.u0(), q.v1Uv(), nx, ny, nz);

            // Only culled render types (eyes) need reverse winding; unculled emissive avoids double overdraw.
            if (doubleSided) {
                emitVertex(pose, vc, x0, y0, z0, r, g, b, a, q.u0(), q.v0Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x3, y3, z3, r, g, b, a, q.u0(), q.v1Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x2, y2, z2, r, g, b, a, q.u1(), q.v1Uv(), -nx, -ny, -nz);
                emitVertex(pose, vc, x1, y1, z1, r, g, b, a, q.u1(), q.v0Uv(), -nx, -ny, -nz);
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
            float cos = (float) Math.cos(p.rotRad());
            float sin = (float) Math.sin(p.rotRad());

            float rx = (camRight.x * cos - camUp.x * sin) * half;
            float ry = (camRight.y * cos - camUp.y * sin) * half;
            float rz = (camRight.z * cos - camUp.z * sin) * half;
            float ux = (camRight.x * sin + camUp.x * cos) * half;
            float uy = (camRight.y * sin + camUp.y * cos) * half;
            float uz = (camRight.z * sin + camUp.z * cos) * half;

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

            emitVertex(pose, vc, x0, y0, z0, r, g, b, a, 0f, 1f, nx, ny, nz);
            emitVertex(pose, vc, x1, y1, z1, r, g, b, a, 1f, 1f, nx, ny, nz);
            emitVertex(pose, vc, x2, y2, z2, r, g, b, a, 1f, 0f, nx, ny, nz);
            emitVertex(pose, vc, x3, y3, z3, r, g, b, a, 0f, 0f, nx, ny, nz);
        }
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
