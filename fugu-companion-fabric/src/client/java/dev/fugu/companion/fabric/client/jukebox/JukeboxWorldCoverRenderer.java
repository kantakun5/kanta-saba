package dev.fugu.companion.fabric.client.jukebox;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.jukebox.core.model.TrackMeta;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Renders smoothly rotating square album covers (+1.35m placed / +2.35m backpack) above active
 * jukeboxes and high-contrast dark-stone + warm-white billboards within 24m.
 */
public final class JukeboxWorldCoverRenderer {
    private static final float COVER_HALF_SIZE = 0.31f;
    private static final double PLACED_Y_OFFSET = 1.35;
    private static final double BACKPACK_Y_OFFSET = 2.35;
    private static final double COVER_MAX_DIST_SQ = 48.0 * 48.0;
    private static final double TEXT_MAX_DIST_SQ = 24.0 * 24.0;
    private static final int BILLBOARD_BG = McUiPalette.STAGE_BADGE_BG; // 0xCC1E1D1B
    private static volatile boolean registered;

    private JukeboxWorldCoverRenderer() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        LevelRenderEvents.COLLECT_SUBMITS.register(JukeboxWorldCoverRenderer::onCollectSubmits);
    }

    private static void onCollectSubmits(LevelRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.level == null) {
            return;
        }
        JukeboxClientState state = JukeboxClientMod.state();
        if (state.sessions().isEmpty()) {
            return;
        }
        CameraRenderState camera = context.levelState().cameraRenderState;
        if (camera == null || camera.pos == null) {
            return;
        }
        PoseStack poseStack = context.poseStack();
        SubmitNodeCollector collector = context.submitNodeCollector();
        if (poseStack == null || collector == null) {
            return;
        }
        String clientWorld = client.level.dimension().identifier().toString();
        Vec3 camPos = camera.pos;
        long nowMs = System.currentTimeMillis();
        boolean reduceMotion = FovClientSettings.reduceMotion();
        float spinAngle =
                reduceMotion ? 0f : (float) (((nowMs % 10_000L) / 10_000.0) * (Math.PI * 2.0));
        float bob =
                reduceMotion
                        ? 0f
                        : (float) (Math.sin((nowMs % 3_000L) / 3_000.0 * Math.PI * 2.0) * 0.045);

        for (JukeboxClientState.ClientJukeboxSession session : state.sessions()) {
            if (session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC) {
                continue;
            }
            JukeboxAudioEngine.LivePosition live = JukeboxClientMod.audioEngine().resolveSessionPosition(session);
            if (!JukeboxClientState.worldsMatch(live.world(), clientWorld)) {
                continue;
            }
            double baseX = live.x();
            double baseY = live.y();
            double baseZ = live.z();
            double coverY;
            if (session.mode() == JukeboxClientState.SessionMode.BACKPACK) {
                coverY = baseY + BACKPACK_Y_OFFSET + bob;
            } else {
                if (Math.abs(baseX - Math.rint(baseX)) < 1e-6) {
                    baseX += 0.5;
                }
                if (Math.abs(baseZ - Math.rint(baseZ)) < 1e-6) {
                    baseZ += 0.5;
                }
                coverY = baseY + PLACED_Y_OFFSET + bob;
            }

            double dx = baseX - camPos.x;
            double dy = coverY - camPos.y;
            double dz = baseZ - camPos.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > COVER_MAX_DIST_SQ) {
                continue;
            }

            TrackMeta track = session.track();
            String coverHash = track == null ? "" : track.coverHash();
            Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
            if (coverTex != null) {
                renderRotatingCoverQuad(poseStack, collector, dx, dy, dz, spinAngle, coverTex);
            }

            if (distSq <= TEXT_MAX_DIST_SQ && track != null && !track.title().isBlank()) {
                renderTitleBillboard(
                        client.font,
                        poseStack,
                        collector,
                        camera,
                        dx,
                        dy + COVER_HALF_SIZE + 0.24,
                        dz,
                        track.title(),
                        track.artist());
            }
        }
    }

    private static void renderRotatingCoverQuad(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            double relX,
            double relY,
            double relZ,
            float spinRad,
            Identifier textureId) {
        poseStack.pushPose();
        poseStack.translate(relX, relY, relZ);
        poseStack.mulPose(new Quaternionf().rotationY(spinRad));
        collector.submitCustomGeometry(
                poseStack,
                RenderTypes.entityTranslucent(textureId),
                (pose, consumer) -> emitDoubleSidedQuad(pose, consumer, COVER_HALF_SIZE));
        poseStack.popPose();
    }

    private static void emitDoubleSidedQuad(PoseStack.Pose pose, VertexConsumer consumer, float s) {
        int light = LightCoordsUtil.FULL_BRIGHT;
        int overlay = OverlayTexture.NO_OVERLAY;
        // Front face (+Z)
        consumer.addVertex(pose, -s, s, 0.002f).setColor(255, 255, 255, 255).setUv(0f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, 1f);
        consumer.addVertex(pose, -s, -s, 0.002f).setColor(255, 255, 255, 255).setUv(0f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, 1f);
        consumer.addVertex(pose, s, -s, 0.002f).setColor(255, 255, 255, 255).setUv(1f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, 1f);
        consumer.addVertex(pose, s, s, 0.002f).setColor(255, 255, 255, 255).setUv(1f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, 1f);
        // Back face (-Z)
        consumer.addVertex(pose, s, s, -0.002f).setColor(255, 255, 255, 255).setUv(0f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, -1f);
        consumer.addVertex(pose, s, -s, -0.002f).setColor(255, 255, 255, 255).setUv(0f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, -1f);
        consumer.addVertex(pose, -s, -s, -0.002f).setColor(255, 255, 255, 255).setUv(1f, 1f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, -1f);
        consumer.addVertex(pose, -s, s, -0.002f).setColor(255, 255, 255, 255).setUv(1f, 0f).setOverlay(overlay).setLight(light).setNormal(pose, 0f, 0f, -1f);
    }

    private static void renderTitleBillboard(
            Font font,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            CameraRenderState camera,
            double relX,
            double relY,
            double relZ,
            String title,
            String artist) {
        if (font == null || camera.orientation == null) {
            return;
        }
        String titleStr = trimText(font, title, 160);
        String artistStr = artist == null ? "" : trimText(font, artist, 140);
        poseStack.pushPose();
        poseStack.translate(relX, relY, relZ);
        poseStack.mulPose(camera.orientation);
        poseStack.scale(0.018f, -0.018f, 0.018f);
        float titleX = -font.width(titleStr) / 2f;
        collector.submitText(
                poseStack,
                titleX,
                artistStr.isBlank() ? 0f : -10f,
                Component.literal(titleStr).getVisualOrderText(),
                false,
                Font.DisplayMode.NORMAL,
                LightCoordsUtil.FULL_BRIGHT,
                McUiPalette.WOOD_HEADER_TEXT,
                BILLBOARD_BG,
                0);
        if (!artistStr.isBlank()) {
            float artistX = -font.width(artistStr) / 2f;
            collector.submitText(
                    poseStack,
                    artistX,
                    1f,
                    Component.literal(artistStr).getVisualOrderText(),
                    false,
                    Font.DisplayMode.NORMAL,
                    LightCoordsUtil.FULL_BRIGHT,
                    McUiPalette.DARK_TEXT_MUTED,
                    BILLBOARD_BG,
                    0);
        }
        poseStack.popPose();
    }

    private static String trimText(Font font, String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }
}
