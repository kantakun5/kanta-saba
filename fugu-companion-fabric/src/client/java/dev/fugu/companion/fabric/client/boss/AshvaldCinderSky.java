package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldAtmosphereMath;
import dev.fugu.companion.client.boss.AshvaldAtmosphereMath.AtmosphereSnapshot;
import dev.fugu.companion.fabric.client.CombatWorldVfxRenderer;
import dev.fugu.companion.fabric.client.FovClientSettings;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-209 5.4 追修正: 戦闘時の空が単色盤に見えないよう、既存の灰燼空（暗灰〜深紅）に
 * 馴染む微細な層状の灰雲と、くすんだ琥珀の地平線の光芒を薄く重ねる。
 *
 * <p>カメラ中心・半径 {@link #RADIUS} の内向きシリンダ／ドームを {@code COLLECT_SUBMITS}
 * で頂点色付き透過メッシュとして描く（原点＝カメラ相対座標系のため常時カメラ内包）。
 * 半径 30m は戦闘時霧（{@code fogEnd} 58〜66m / {@code skyEnd} 38〜44m、{@link
 * AshvaldAtmosphereMath}）で完全にかすむより手前に置き、近くの壁・地形は depth test で
 * 正しく遮られる。最下段も地平線より上（+2.5°）のみ・最大アルファは 0.25 未満に抑え、
 * 地面と視界を一切覆わない。全体強度は {@link AshvaldAtmosphereClient#currentSnapshot()}
 * の {@code blend} / {@code phase2Blend} に追随し、非戦闘時は単に何も描かない。
 *
 * <p>描画は {@link RenderTypes#eyes}（MC 26.2 で cull あり・depth write なし）に既存の
 * 白テクセル（{@link CombatWorldVfxRenderer#DECAL_ATLAS_TEX} の中心 224.5/256, 160.5/256）
 * を着色して使う。巻き順は (下段 a0, 下段 a1, 上段 a1, 上段 a0) で法線が内向き
 * （接線 × 上方向 = -(cos, sin)）になるため、内側から見える面だけを 1 枚 4 頂点で発行する
 * （裏面複写なし・二重ブレンドなし）。64 方位 × 8 段 = 512 クワッドのみで低負荷。
 */
public final class AshvaldCinderSky {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final long START_NANOS = System.nanoTime();

    private static final int SEGMENTS = 64;
    private static final float RADIUS = 30.0f;
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final float WHITE_U = 224.5f / 256.0f;
    private static final float WHITE_V = 160.5f / 256.0f;

    /** Row elevations (deg). Band edges only; cloud/glow weights fade to 0 at both ends. */
    private static final float[] ROW_ELEV_DEG =
            {2.5f, 6.0f, 11.0f, 17.0f, 24.0f, 33.0f, 44.0f, 58.0f, 74.0f};
    private static final float[] ROW_CLOUD =
            {0.0f, 0.45f, 0.95f, 0.30f, 0.78f, 0.28f, 0.58f, 0.20f, 0.0f};
    private static final float[] ROW_GLOW = {1.0f, 0.55f, 0.16f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f};

    private static final float[] AZ_COS = new float[SEGMENTS + 1];
    private static final float[] AZ_SIN = new float[SEGMENTS + 1];
    private static final float[] ROW_HORIZ = new float[ROW_ELEV_DEG.length];
    private static final float[] ROW_Y = new float[ROW_ELEV_DEG.length];

    static {
        for (int i = 0; i <= SEGMENTS; i++) {
            double az = (double) i * (Math.PI * 2.0 / SEGMENTS);
            AZ_COS[i] = (float) Math.cos(az);
            AZ_SIN[i] = (float) Math.sin(az);
        }
        for (int r = 0; r < ROW_ELEV_DEG.length; r++) {
            double elev = Math.toRadians(ROW_ELEV_DEG[r]);
            ROW_HORIZ[r] = (float) (RADIUS * Math.cos(elev));
            ROW_Y[r] = (float) (RADIUS * Math.sin(elev));
        }
    }

    private static boolean errorLogged;

    private AshvaldCinderSky() {}

    /** Call once from the client initializer (alongside {@code AshvaldAtmosphereClient.register()}). */
    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        LevelRenderEvents.COLLECT_SUBMITS.register(AshvaldCinderSky::onCollectSubmits);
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
            SubmitNodeCollector collector = ctx.submitNodeCollector();
            if (collector == null) {
                return;
            }
            AtmosphereSnapshot snap = AshvaldAtmosphereClient.currentSnapshot();
            if (snap == null || snap.blend() <= AshvaldAtmosphereMath.ACTIVE_BLEND_EPSILON) {
                return;
            }
            float blend = AshvaldAtmosphereMath.clamp01(snap.blend());
            float phase2 = AshvaldAtmosphereMath.clamp01(snap.phase2Blend());
            // reduceMotion 時は雲を静止させ、演出だけを切らない（既存レンダラ方針に準拠）。
            double time = FovClientSettings.reduceMotion()
                    ? 0.0
                    : (System.nanoTime() - START_NANOS) * 1.0e-9;

            int cloudR = lerpInt(64, 88, phase2);
            int cloudG = lerpInt(62, 48, phase2);
            int cloudB = lerpInt(70, 38, phase2);
            int glowR = lerpInt(110, 158, phase2);
            int glowG = lerpInt(64, 68, phase2);
            int glowB = lerpInt(34, 26, phase2);
            float cloudMax = (44.0f + 16.0f * phase2) * blend;
            float glowMax = (40.0f + 22.0f * phase2) * blend;

            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(CombatWorldVfxRenderer.DECAL_ATLAS_TEX),
                    (pose, vc) -> submitSky(
                            pose, vc, time, cloudR, cloudG, cloudB, glowR, glowG, glowB, cloudMax, glowMax));
        } catch (RuntimeException t) {
            logOnce(t);
        }
    }

    private static void submitSky(
            PoseStack.Pose pose,
            VertexConsumer vc,
            double time,
            int cloudR, int cloudG, int cloudB,
            int glowR, int glowG, int glowB,
            float cloudMax, float glowMax) {
        // Each vertex belongs to up to four cells. Compute its drifting colour once.
        int[] colors = new int[SEGMENTS * ROW_ELEV_DEG.length];
        for (int row = 0; row < ROW_ELEV_DEG.length; row++) {
            for (int col = 0; col < SEGMENTS; col++) {
                colors[row * SEGMENTS + col] =
                        argbAt(col, row, time, cloudR, cloudG, cloudB, glowR, glowG, glowB, cloudMax, glowMax);
            }
        }
        for (int row = 0; row < ROW_ELEV_DEG.length - 1; row++) {
            int top = row + 1;
            for (int col = 0; col < SEGMENTS; col++) {
                int next = (col + 1) % SEGMENTS;
                int c0 = colors[row * SEGMENTS + col];
                int c1 = colors[row * SEGMENTS + next];
                int c2 = colors[top * SEGMENTS + next];
                int c3 = colors[top * SEGMENTS + col];
                int aMax = Math.max(Math.max(c0 >>> 24, c1 >>> 24), Math.max(c2 >>> 24, c3 >>> 24));
                if (aMax < 3) {
                    continue;
                }
                // Inward-facing winding only (see class doc): exactly 4 vertices per quad.
                emitVertex(pose, vc, col, row, c0);
                emitVertex(pose, vc, col + 1, row, c1);
                emitVertex(pose, vc, col + 1, top, c2);
                emitVertex(pose, vc, col, top, c3);
            }
        }
    }

    /**
     * Vertex colour at one grid node. Cloud density is a periodic (integer-frequency)
     * sine mix of azimuth/row/time, so neighbouring quads agree on shared vertices and
     * the 0/2π seam is invisible; the slow time terms drift the layers without moving geometry.
     */
    private static int argbAt(
            int col, int row, double time,
            int cloudR, int cloudG, int cloudB,
            int glowR, int glowG, int glowB,
            float cloudMax, float glowMax) {
        double az = (double) col * (Math.PI * 2.0 / SEGMENTS);
        float rowPhase = row * 1.93f;
        double s = Math.sin(az * 3.0 + rowPhase + time * 0.011)
                + 0.55 * Math.sin(az * 7.0 - rowPhase * 1.7 - time * 0.017)
                + 0.25 * Math.sin(az * 13.0 + rowPhase * 2.9 + time * 0.007);
        float n01 = 0.5f + (float) (s * (0.5 / 1.8));
        float cloudA = ROW_CLOUD[row] * (0.30f + 0.70f * n01) * cloudMax;
        float glowA = ROW_GLOW[row] * (0.80f + 0.20f * n01) * glowMax;
        int a = Math.clamp(Math.round(Math.max(cloudA, glowA)), 0, 255);
        if (a < 3) {
            return 0;
        }
        float mix = ROW_GLOW[row];
        int r = lerpInt(cloudR, glowR, mix);
        int g = lerpInt(cloudG, glowG, mix);
        int b = lerpInt(cloudB, glowB, mix);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void emitVertex(
            PoseStack.Pose pose, VertexConsumer vc, int col, int row, int argb) {
        float x = AZ_COS[col] * ROW_HORIZ[row];
        float y = ROW_Y[row];
        float z = AZ_SIN[col] * ROW_HORIZ[row];
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        // |(x,y,z)| == RADIUS, so the inward (toward-camera) normal is just -(pos / RADIUS).
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(WHITE_U, WHITE_V)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, -x / RADIUS, -y / RADIUS, -z / RADIUS);
    }

    private static int lerpInt(int from, int to, float t) {
        return Math.clamp(Math.round(from + (to - from) * t), 0, 255);
    }

    private static void logOnce(Throwable t) {
        if (!errorLogged) {
            errorLogged = true;
            LOG.warn("AshvaldCinderSky failed", t);
        }
    }
}
