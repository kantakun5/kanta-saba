package dev.fugu.companion.fabric.client.tv;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.tv.core.furniture.TvFurnitureGeometry;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Draws the live decoded video frame on the 3D TV screen (B-280 Wave 3).
 *
 * <p>Uses {@code TvClientRuntime.activeFrame()} for geometry and
 * {@code TvClientRuntime.mediaPlayer()} for frames, following the
 * {@code JukeboxWorldCoverRenderer} pattern: camera-relative corners from
 * {@link TvFurnitureGeometry#screenCornersWorld}, submitted via
 * {@code submitCustomGeometry} with a translucent entity render type and
 * full-bright lighting. The quad is pushed slightly toward the viewer to
 * avoid Z-fighting with the furniture model screen.</p>
 */
public final class TvWorldScreenRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final double MAX_RENDER_DISTANCE = 64.0d;
    private static final double MAX_RENDER_DISTANCE_SQ = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;
    private static final double VIEWER_OFFSET = 0.02d;

    private static volatile boolean registered;
    private static final Map<String, TvVideoTexture> TEXTURES = new HashMap<>();
    private static final Map<String, Long> LAST_FRAME_SEQ = new HashMap<>();

    private TvWorldScreenRenderer() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        LevelRenderEvents.COLLECT_SUBMITS.register(TvWorldScreenRenderer::onCollectSubmits);
    }

    /** Closes every live TV video texture and clears the frame sequence cache. Render thread only. */
    public static void releaseAll() {
        TextureManager textureManager = null;
        try {
            Minecraft client = Minecraft.getInstance();
            if (client != null) {
                textureManager = client.getTextureManager();
            }
        } catch (Throwable ignored) {
            textureManager = null;
        }
        synchronized (TEXTURES) {
            for (TvVideoTexture texture : TEXTURES.values()) {
                try {
                    texture.close(textureManager);
                } catch (Throwable ignored) {
                    // best-effort cleanup
                }
            }
            TEXTURES.clear();
            LAST_FRAME_SEQ.clear();
        }
    }

    private static void onCollectSubmits(LevelRenderContext context) {
        try {
            render(context);
        } catch (Throwable t) {
            LOG.warn("[fugu-tv] world screen render failed: {}", t.getClass().getSimpleName());
        }
    }

    private static void render(LevelRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.level == null || client.getTextureManager() == null) {
            return;
        }
        PoseStack poseStack = context.poseStack();
        SubmitNodeCollector collector = context.submitNodeCollector();
        if (poseStack == null || collector == null) {
            return;
        }
        CameraRenderState camera = context.levelState() == null ? null : context.levelState().cameraRenderState;
        if (camera == null || camera.pos == null) {
            return;
        }
        TvStateAnchorFrame frame = TvClientRuntime.activeFrame();
        TvMediaPlayer player = TvClientRuntime.mediaPlayer();
        if (frame == null || player == null) {
            return;
        }
        if (frame.playState() != TvStateAnchorFrame.PlayState.PLAYING || !player.isReady()) {
            return;
        }
        String clientDimension = client.level.dimension().identifier().toString();
        if (!worldsMatch(frame.world(), clientDimension)) {
            return;
        }
        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(
                (int) Math.floor(frame.x()),
                (int) Math.floor(frame.y()),
                (int) Math.floor(frame.z()));
        List<TvFurnitureGeometry.Vec3> corners;
        try {
            corners = TvFurnitureGeometry.screenCornersWorld(
                    origin, frame.facing(), frame.sizeType(), frame.mountType());
        } catch (Throwable ignored) {
            return;
        }
        if (corners == null || corners.size() != 4) {
            return;
        }
        Vec3 camPos = camera.pos;
        double centerX = 0.0d;
        double centerY = 0.0d;
        double centerZ = 0.0d;
        for (TvFurnitureGeometry.Vec3 corner : corners) {
            centerX += corner.x();
            centerY += corner.y();
            centerZ += corner.z();
        }
        centerX /= 4.0d;
        centerY /= 4.0d;
        centerZ /= 4.0d;
        double dx = centerX - camPos.x;
        double dy = centerY - camPos.y;
        double dz = centerZ - camPos.z;
        if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DISTANCE_SQ) {
            return;
        }

        TvVideoTexture texture = textureFor(frame.tvId(), client.getTextureManager());
        if (texture == null) {
            return;
        }
        long seq = player.frameSeq();
        synchronized (TEXTURES) {
            long lastSeq = LAST_FRAME_SEQ.getOrDefault(frame.tvId(), -1L);
            if (seq != lastSeq) {
                byte[] rgba = player.latestFrameCopy();
                if (rgba != null) {
                    texture.updateRgba(rgba);
                    LAST_FRAME_SEQ.put(frame.tvId(), seq);
                }
            }
        }

        double normalX = frame.facing().modX();
        double normalZ = frame.facing().modZ();
        float[][] relative = new float[4][3];
        for (int i = 0; i < 4; i++) {
            TvFurnitureGeometry.Vec3 corner = corners.get(i);
            relative[i][0] = (float) (corner.x() + normalX * VIEWER_OFFSET - camPos.x);
            relative[i][1] = (float) (corner.y() - camPos.y);
            relative[i][2] = (float) (corner.z() + normalZ * VIEWER_OFFSET - camPos.z);
        }
        float normalXf = (float) normalX;
        float normalZf = (float) normalZ;
        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.entityTranslucent(texture.identifier()),
                (pose, consumer) -> emitQuad(pose, consumer, relative, normalXf, normalZf));
    }

    private static TvVideoTexture textureFor(String tvId, TextureManager textureManager) {
        synchronized (TEXTURES) {
            TvVideoTexture existing = TEXTURES.get(tvId);
            if (existing != null && !existing.isClosed()) {
                return existing;
            }
            TvVideoTexture created;
            try {
                created = new TvVideoTexture(tvId);
            } catch (Throwable t) {
                LOG.warn("[fugu-tv] video texture create failed tv={}: {}", tvId, t.getClass().getSimpleName());
                return null;
            }
            created.register(textureManager);
            TEXTURES.put(tvId, created);
            LAST_FRAME_SEQ.remove(tvId);
            return created;
        }
    }

    // Corner order from screenCornersWorld: bottom-left, bottom-right, top-right, top-left.
    private static void emitQuad(PoseStack.Pose pose, VertexConsumer consumer, float[][] corners,
            float normalX, float normalZ) {
        int light = LightCoordsUtil.FULL_BRIGHT;
        int overlay = OverlayTexture.NO_OVERLAY;
        // Front face (viewer side): BL -> BR -> TR -> TL, winding normal = facing.
        vertex(pose, consumer, corners[0], 0f, 1f, light, overlay, normalX, normalZ);
        vertex(pose, consumer, corners[1], 1f, 1f, light, overlay, normalX, normalZ);
        vertex(pose, consumer, corners[2], 1f, 0f, light, overlay, normalX, normalZ);
        vertex(pose, consumer, corners[3], 0f, 0f, light, overlay, normalX, normalZ);
        // Back face: reversed winding so the quad is never culled from behind.
        vertex(pose, consumer, corners[1], 1f, 1f, light, overlay, -normalX, -normalZ);
        vertex(pose, consumer, corners[0], 0f, 1f, light, overlay, -normalX, -normalZ);
        vertex(pose, consumer, corners[3], 0f, 0f, light, overlay, -normalX, -normalZ);
        vertex(pose, consumer, corners[2], 1f, 0f, light, overlay, -normalX, -normalZ);
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer consumer, float[] corner,
            float u, float v, int light, int overlay, float normalX, float normalZ) {
        consumer.addVertex(pose, corner[0], corner[1], corner[2])
                .setColor(255, 255, 255, 255)
                .setUv(u, v)
                .setOverlay(overlay)
                .setLight(light)
                .setNormal(pose, normalX, 0f, normalZ);
    }

    /**
     * Server world names ("world", "world_nether", "world_the_end") map to the
     * client dimension ids ("minecraft:overworld", ...); an exact match always wins.
     */
    static boolean worldsMatch(String serverWorld, String clientDimension) {
        if (serverWorld == null || clientDimension == null) {
            return false;
        }
        if (serverWorld.equals(clientDimension)) {
            return true;
        }
        return switch (serverWorld) {
            case "world" -> "minecraft:overworld".equals(clientDimension);
            case "world_nether" -> "minecraft:the_nether".equals(clientDimension);
            case "world_the_end" -> "minecraft:the_end".equals(clientDimension);
            default -> false;
        };
    }
}
