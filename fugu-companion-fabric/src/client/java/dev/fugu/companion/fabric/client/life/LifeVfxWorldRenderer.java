package dev.fugu.companion.fabric.client.life;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.life.LifeVfxPreviewState;
import dev.fugu.companion.fabric.client.CombatWorldVfxRenderer;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FLV1 auxiliary world rendering: miner sonar points and architect wand ghost
 * cells as small translucent boxes. Follows the {@code AshvaldZoneRenderer} /
 * {@code CombatWorldVfxRenderer} pattern only — {@code COLLECT_SUBMITS} +
 * {@code submitCustomGeometry} with the standard {@link RenderTypes#eyes} over
 * the existing decal-atlas white texel (no custom shaders, Sodium/Iris safe).
 * Anything beyond the preview TTL, a clear, or a disconnect hides the boxes
 * immediately because rendering reads {@link LifeVfxPreviewState} (TTL-aware).
 */
public final class LifeVfxWorldRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final float WHITE_U = 224.5f / 256.0f;
    private static final float WHITE_V = 160.5f / 256.0f;
    private static final double MAX_DISTANCE_SQ = 64.0 * 64.0;
    private static final int SONAR_ALPHA = 200;
    private static final int WAND_ALPHA = 170;

    private static volatile boolean registered;
    private static boolean errorLogged;

    private LifeVfxWorldRenderer() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        LevelRenderEvents.COLLECT_SUBMITS.register(LifeVfxWorldRenderer::onCollectSubmits);
    }

    /** Muted, readable sonar color per tier wire {@code 0..3} (COMMON/RARE/EPIC/ANCIENT). */
    public static int sonarArgb(int sonarTierWire) {
        int rgb =
                switch (Math.max(0, Math.min(3, sonarTierWire))) {
                    case 1 -> 0x5B84A6;
                    case 2 -> 0x8E6BB8;
                    case 3 -> 0xE0A838;
                    default -> 0xB8A888;
                };
        return (SONAR_ALPHA << 24) | rgb;
    }

    /** Muted wand-cell color per status wire {@code 0=OK, 1=PROTECTION, 2=MATERIAL, 3=STOCK, 4=UNSUPPORTED}. */
    public static int wandArgb(int wandCellStatusWire) {
        int rgb =
                switch (wandCellStatusWire) {
                    case 1 -> 0xC44040;
                    case 2 -> 0xD69B24;
                    case 3 -> 0x8C6D3F;
                    case 4 -> 0x888888;
                    default -> 0x5A8C4A;
                };
        return (WAND_ALPHA << 24) | rgb;
    }

    private static void onCollectSubmits(LevelRenderContext ctx) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.level == null || client.player == null) {
                return;
            }
            LifeClientState state = LifeClientState.get();
            long nowMonoMs = LifeClientState.monoMsNow();
            LifeVfxPreviewState preview = state.vfxPreview();
            if (!preview.visible(nowMonoMs)) {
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
            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();
            double camX = camPos.x;
            double camY = camPos.y;
            double camZ = camPos.z;

            List<LifeVfxPreviewState.SonarPointView> sonar = preview.sonarPoints();
            List<LifeVfxPreviewState.WandCellView> wand = preview.wandCells();
            boolean hasSonar =
                    sonar.stream().anyMatch(p -> inRange(p.centerX(), p.centerY(), p.centerZ(), camX, camY, camZ));
            boolean hasWand =
                    wand.stream().anyMatch(c -> inRange(c.centerX(), c.centerY(), c.centerZ(), camX, camY, camZ));
            if (!hasSonar && !hasWand) {
                return;
            }

            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(CombatWorldVfxRenderer.DECAL_ATLAS_TEX),
                    (pose, vc) -> {
                        if (hasSonar) {
                            for (LifeVfxPreviewState.SonarPointView p : sonar) {
                                if (inRange(p.centerX(), p.centerY(), p.centerZ(), camX, camY, camZ)) {
                                    emitBox(
                                            pose, vc,
                                            p.x() + 0.12, p.y() + 0.12, p.z() + 0.12,
                                            p.x() + 0.88, p.y() + 0.88, p.z() + 0.88,
                                            sonarArgb(p.sonarTierWire()), camX, camY, camZ);
                                }
                            }
                        }
                        if (hasWand) {
                            for (LifeVfxPreviewState.WandCellView c : wand) {
                                if (inRange(c.centerX(), c.centerY(), c.centerZ(), camX, camY, camZ)) {
                                    emitBox(
                                            pose, vc,
                                            c.x() + 0.03, c.y() + 0.03, c.z() + 0.03,
                                            c.x() + 0.97, c.y() + 0.97, c.z() + 0.97,
                                            wandArgb(c.wandCellStatusWire()), camX, camY, camZ);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("LifeVfxWorldRenderer failed", t);
            }
        }
    }

    private static boolean inRange(double x, double y, double z, double camX, double camY, double camZ) {
        double dx = x - camX;
        double dy = y - camY;
        double dz = z - camZ;
        return dx * dx + dy * dy + dz * dz <= MAX_DISTANCE_SQ;
    }

    /** Emits the 6 faces of an axis-aligned box (both windings, camera-relative). */
    private static void emitBox(
            PoseStack.Pose pose,
            VertexConsumer vc,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int argb,
            double camX, double camY, double camZ) {
        float minX = (float) (x0 - camX);
        float minY = (float) (y0 - camY);
        float minZ = (float) (z0 - camZ);
        float maxX = (float) (x1 - camX);
        float maxY = (float) (y1 - camY);
        float maxZ = (float) (z1 - camZ);
        // faces: +Z, -Z, +X, -X, +Y, -Y (corner order x,y,z per vertex)
        emitQuad(pose, vc, argb, 0f, 0f, 1f,
                minX, minY, maxZ, maxX, minY, maxZ, maxX, maxY, maxZ, minX, maxY, maxZ);
        emitQuad(pose, vc, argb, 0f, 0f, -1f,
                maxX, minY, minZ, minX, minY, minZ, minX, maxY, minZ, maxX, maxY, minZ);
        emitQuad(pose, vc, argb, 1f, 0f, 0f,
                maxX, minY, maxZ, maxX, minY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ);
        emitQuad(pose, vc, argb, -1f, 0f, 0f,
                minX, minY, minZ, minX, minY, maxZ, minX, maxY, maxZ, minX, maxY, minZ);
        emitQuad(pose, vc, argb, 0f, 1f, 0f,
                minX, maxY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ, minX, maxY, minZ);
        emitQuad(pose, vc, argb, 0f, -1f, 0f,
                minX, minY, minZ, maxX, minY, minZ, maxX, minY, maxZ, minX, minY, maxZ);
    }

    private static void emitQuad(
            PoseStack.Pose pose,
            VertexConsumer vc,
            int argb,
            float nx, float ny, float nz,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz) {
        emitVertex(pose, vc, argb, nx, ny, nz, ax, ay, az);
        emitVertex(pose, vc, argb, nx, ny, nz, bx, by, bz);
        emitVertex(pose, vc, argb, nx, ny, nz, cx, cy, cz);
        emitVertex(pose, vc, argb, nx, ny, nz, dx, dy, dz);
        // Reverse winding so the face stays visible from inside the box as well.
        emitVertex(pose, vc, argb, -nx, -ny, -nz, ax, ay, az);
        emitVertex(pose, vc, argb, -nx, -ny, -nz, dx, dy, dz);
        emitVertex(pose, vc, argb, -nx, -ny, -nz, cx, cy, cz);
        emitVertex(pose, vc, argb, -nx, -ny, -nz, bx, by, bz);
    }

    private static void emitVertex(
            PoseStack.Pose pose, VertexConsumer vc, int argb,
            float nx, float ny, float nz, float x, float y, float z) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(WHITE_U, WHITE_V)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }
}
