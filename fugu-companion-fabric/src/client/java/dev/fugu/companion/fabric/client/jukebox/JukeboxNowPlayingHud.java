package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.client.HudLayoutCalculator;
import dev.fugu.companion.fabric.client.SlotOddsHudOverlay;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import java.util.Optional;
import dev.fugu.jukebox.core.dsp.ParametricEqProcessor;
import dev.fugu.jukebox.core.model.NotionPalette;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * Center-Left Notion White Now-Playing HUD (Requirements 11, 12, 16, 17).
 * Renders cover art, title, artist, Notion Blue progress bar, 60fps 16-band EQ-weighted visualizer,
 * source badge (自分 / 他: owner), Grab hint, and transient Notion toasts.
 */
public final class JukeboxNowPlayingHud {
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "jukebox_now_playing");
    private static final int CARD_X = 8;
    private static final int CARD_W = 194;
    private static final int CARD_H = 88;
    private static final int COVER_SIZE = 40;
    private static final long TOAST_DURATION_MS = 4_200L;

    private static final float[] VIZ_SCRATCH = new float[VisualizerLookaheadBuffer.BAND_COUNT];
    private static long lastFrameNanos;
    private static volatile boolean registered;

    private JukeboxNowPlayingHud() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        HudElementRegistry.addLast(HUD_ID, JukeboxNowPlayingHud::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || client.level == null) {
            return;
        }
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        long nowMs = System.currentTimeMillis();
        long nowNanos = System.nanoTime();
        double dtSec = lastFrameNanos == 0L ? (1.0 / 60.0) : (nowNanos - lastFrameNanos) / 1_000_000_000.0;
        lastFrameNanos = nowNanos;

        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.ClientJukeboxSession primary = selectPrimarySession(client, state);
        JukeboxClientState.ToastMessage toast = state.lastToast();
        boolean toastVisible =
                toast != null && !toast.message().isBlank() && (nowMs - toast.receivedAtMs()) < TOAST_DURATION_MS;
        Optional<SlotOddsHudOverlay.SlotPanel> slotPanel = SlotOddsHudOverlay.measureIfVisible(client);
        HudLayoutCalculator.Layout layout =
                HudLayoutCalculator.compute(
                        sw,
                        sh,
                        primary != null,
                        toastVisible,
                        slotPanel.isPresent(),
                        slotPanel.map(SlotOddsHudOverlay.SlotPanel::width).orElse(0),
                        slotPanel.map(SlotOddsHudOverlay.SlotPanel::height).orElse(0));

        if (primary != null) {
            HudLayoutCalculator.Rect jb = layout.jukebox();
            if (layout.jukeboxCompact()) {
                renderCompactMiniBar(g, font, primary, jb.x(), jb.y(), jb.width(), jb.height());
            } else {
                renderNowPlayingCard(g, font, state, primary, jb.x(), jb.y(), nowMs, dtSec);
            }
        }

        if (toastVisible) {
            HudLayoutCalculator.Rect tRect = layout.toast();
            renderToast(g, font, toast, tRect.x(), tRect.y(), tRect.width(), tRect.height());
        }
    }

    private static void renderCompactMiniBar(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState.ClientJukeboxSession session,
            int x,
            int y,
            int w,
            int h) {
        NotionDraw.drawCard(g, x, y, w, h, 6, NotionPalette.HUD_BG, NotionPalette.HAIRLINE);
        TrackMeta track = session.track();
        String title;
        String coverHash = "";
        if (session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC) {
            title = session.discSoundId().isBlank() ? "バニラレコード" : prettyDiscName(session.discSoundId());
        } else if (track != null) {
            title = track.title().isBlank() ? "無題のトラック" : track.title();
            coverHash = track.coverHash();
        } else {
            title = "再生中";
        }
        int coverSize = 16;
        int coverX = x + 4;
        int coverY = y + Math.max(1, (h - coverSize) / 2);
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        NotionDraw.drawCover(g, font, coverTex, coverX, coverY, coverSize);
        int textX = coverX + coverSize + 6;
        int maxTextW = Math.max(20, w - (textX - x) - 6);
        String statePrefix = session.paused() ? "⏸ " : "";
        int textY = y + Math.max(1, (h - font.lineHeight) / 2);
        g.text(font, NotionDraw.trim(font, statePrefix + title, maxTextW), textX, textY, NotionPalette.INK, false);
    }

    private static void renderNowPlayingCard(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            int x,
            int y,
            long nowMs,
            double dtSec) {
        NotionDraw.drawCard(g, x, y, CARD_W, CARD_H, 8, NotionPalette.HUD_BG, NotionPalette.HAIRLINE);

        boolean isOwn = JukeboxClientMod.audioEngine().isOwn(session);
        TrackMeta track = session.track();
        String title;
        String artist;
        long durationMs;
        String coverHash = "";
        if (session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC) {
            title = session.discSoundId().isBlank() ? "バニラレコード" : prettyDiscName(session.discSoundId());
            artist = "Minecraft Disc (EQ有効)";
            durationMs = 0L;
        } else if (track != null) {
            title = track.title().isBlank() ? "無題のトラック" : track.title();
            artist = track.artist().isBlank() ? "Unknown Artist" : track.artist();
            durationMs = track.durationMs();
            coverHash = track.coverHash();
        } else {
            title = "再生中";
            artist = "";
            durationMs = 0L;
        }

        // 40x40 square cover art on left
        int coverX = x + 8;
        int coverY = y + 8;
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        NotionDraw.drawCover(g, font, coverTex, coverX, coverY, COVER_SIZE);

        // Source badge (top-right inside card)
        String badgeText = isOwn ? "自分" : "他: " + (session.ownerName().isBlank() ? "?" : session.ownerName());
        badgeText = NotionDraw.trim(font, badgeText, 64);
        int badgeW = Math.min(72, font.width(badgeText) + 8);
        int badgeX = x + CARD_W - 8 - badgeW;
        int badgeY = y + 7;
        NotionDraw.drawPill(
                g,
                font,
                badgeX,
                badgeY,
                badgeW,
                12,
                badgeText,
                isOwn ? NotionPalette.SKY_TINT : NotionPalette.CANVAS,
                isOwn ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                isOwn ? NotionPalette.ACCENT_BLUE : NotionPalette.GRAPHITE);

        // Title & artist
        int textX = coverX + COVER_SIZE + 8;
        int titleMaxW = Math.max(24, badgeX - textX - 4);
        String statePrefix = session.paused() ? "⏸ " : "";
        g.text(font, NotionDraw.trim(font, statePrefix + title, titleMaxW), textX, y + 9, NotionPalette.INK, false);
        g.text(
                font,
                NotionDraw.trim(font, artist, CARD_W - (textX - x) - 8),
                textX,
                y + 21,
                NotionPalette.MUTED,
                false);

        // Progress bar + timestamp
        long audioClockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        float progress = durationMs > 0L ? (float) audioClockMs / (float) durationMs : 0f;
        int progX = textX;
        int progY = y + 34;
        int progW = CARD_W - (textX - x) - 8;
        NotionDraw.drawProgressBar(
                g, progX, progY, progW, 3, progress, NotionPalette.HAIRLINE, NotionPalette.ACCENT_BLUE);

        String timeText =
                durationMs > 0L
                        ? NotionDraw.formatDuration(audioClockMs) + " / " + NotionDraw.formatDuration(durationMs)
                        : NotionDraw.formatDuration(audioClockMs);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(progX, y + 40);
        pose.scale(0.75f, 0.75f);
        g.text(font, timeText, 0, 0, NotionPalette.MUTED, false);
        pose.popMatrix();

        // 60fps 16-band EQ-weighted real-time visualizer
        VisualizerLookaheadBuffer vizBuf = state.vizBuffer(session.sessionId());
        EffectiveEq effectiveEq =
                EqPolicy.resolveEffectiveStages(isOwn, state.settings().eq(), session.emitterEq());
        float[] eqCurve16 = ParametricEqProcessor.computeVisualResponse16(effectiveEq);
        if (vizBuf != null && !session.paused()) {
            vizBuf.sampleAt(audioClockMs, dtSec, eqCurve16, VIZ_SCRATCH);
        } else {
            for (int i = 0; i < VIZ_SCRATCH.length; i++) {
                VIZ_SCRATCH[i] *= 0.85f;
            }
        }
        int vizX = x + 8;
        int vizY = y + 54;
        int vizW = CARD_W - 16;
        int vizH = isOwn ? 26 : 19;
        NotionDraw.drawVisualizerBars(
                g,
                vizX,
                vizY,
                vizW,
                vizH,
                VIZ_SCRATCH,
                VisualizerLookaheadBuffer.BAND_COUNT,
                NotionPalette.ACCENT_BLUE,
                NotionPalette.ACCENT_BLUE_HOVER);

        // Grab action hint for other players' sessions (Requirement 17)
        if (!isOwn && session.mode() != JukeboxClientState.SessionMode.VANILLA_DISC) {
            pose.pushMatrix();
            pose.translate(x + 8, y + 76);
            pose.scale(0.75f, 0.75f);
            g.text(
                    font,
                    "★ /jb grab または 設定「周囲」から1クリック取得",
                    0,
                    0,
                    NotionPalette.ACCENT_BLUE,
                    false);
            pose.popMatrix();
        }
    }

    private static void renderToast(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState.ToastMessage toast,
            int x,
            int y,
            int w,
            int h) {
        int cardW = Math.max(40, w);
        int cardH = Math.max(16, h);
        int accent =
                switch (toast.level().toUpperCase()) {
                    case "ERROR", "DANGER" -> NotionPalette.DANGER;
                    case "WARN", "WARNING" -> NotionPalette.WARNING;
                    case "SUCCESS", "OK" -> NotionPalette.SUCCESS;
                    default -> NotionPalette.ACCENT_BLUE;
                };
        String msg = NotionDraw.trim(font, toast.message(), Math.max(16, cardW - 18));
        NotionDraw.drawCard(g, x, y, cardW, cardH, 6, NotionPalette.HUD_BG, accent);
        g.fill(x + 3, y + 4, x + 5, y + cardH - 4, accent);
        g.text(font, msg, x + 10, y + (cardH - font.lineHeight) / 2, NotionPalette.INK, false);
    }

    public static JukeboxClientState.ClientJukeboxSession selectPrimarySession(
            Minecraft client, JukeboxClientState state) {
        if (client == null || client.player == null || client.level == null) {
            return null;
        }
        String worldKey = client.level.dimension().identifier().toString();
        double px = client.player.getX();
        double py = client.player.getY();
        double pz = client.player.getZ();
        JukeboxClientState.ClientJukeboxSession best = null;
        double bestScore = Double.MAX_VALUE;
        for (JukeboxClientState.ClientJukeboxSession s : state.sessions()) {
            JukeboxAudioEngine.LivePosition pos = JukeboxClientMod.audioEngine().resolveSessionPosition(s);
            if (!JukeboxClientState.worldsMatch(pos.world(), worldKey)) {
                continue;
            }
            double dx = pos.x() - px;
            double dy = pos.y() - py;
            double dz = pos.z() - pz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double maxRange = s.maxRange() > 0.0 ? s.maxRange() : 48.0;
            if (dist > maxRange) {
                continue;
            }
            boolean own = JukeboxClientMod.audioEngine().isOwn(s);
            // Slight preference for own active session while still letting nearby sessions surface
            double score = dist - (own ? 4.0 : 0.0) + (s.paused() ? 8.0 : 0.0);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static String prettyDiscName(String discSoundId) {
        String s = discSoundId;
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        if (s.startsWith("music_disc.")) {
            s = s.substring("music_disc.".length());
        }
        return "Disc: " + s;
    }
}
