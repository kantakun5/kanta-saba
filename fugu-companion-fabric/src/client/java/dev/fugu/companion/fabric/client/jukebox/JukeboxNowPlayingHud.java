package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.jukebox.JukeboxUiLabels;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.jukebox.core.dsp.ParametricEqProcessor;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Minecraft-native stone container Now-Playing HUD overlay (Plan C /menu design system v2).
 * Avoids collisions with Combat HUD, Raid HUD, SlotOdds, and MarketNewsToast overlays, and renders
 * source/sync badges, progress bar, 16-bar warm non-neon visualizer, and parchment toasts.
 */
public final class JukeboxNowPlayingHud {
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "jukebox_now_playing");
    private static final long TOAST_DURATION_MS = 4_200L;
    private static ItemStack jukeboxIcon;

    private static ItemStack jukeboxIcon() {
        if (jukeboxIcon == null) jukeboxIcon = new ItemStack(Items.JUKEBOX);
        return jukeboxIcon;
    }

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
        if (CombatStudioOverlay.isCutinHidingOtherHud()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || client.level == null) {
            return;
        }
        if (client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
            return;
        }
        if (client.gui.screen() instanceof JukeboxSettingsScreen) {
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

        if (primary == null && !toastVisible) {
            return;
        }

        JukeboxHudLayout.HudContext ctx = buildHudContext(client, sw, sh, nowMs);
        JukeboxHudLayout.HudLayout layout = JukeboxHudLayout.compute(ctx);

        if (primary != null) {
            if (layout.compact()) {
                renderCompactMiniBar(g, font, state, primary, layout, nowMs, dtSec);
            } else {
                renderFullStoneCard(g, font, state, primary, layout, nowMs, dtSec);
            }
        }

        if (toastVisible) {
            renderToast(g, font, toast, layout.toastRect());
        }
    }

    private static JukeboxHudLayout.HudContext buildHudContext(
            Minecraft client, int sw, int sh, long nowMs) {
        CompanionHudState comp = CompanionHudState.get();
        boolean slotOddsActive =
                client.gui.screen() == null && !comp.slotOddsLines().isEmpty();
        boolean combatActive = CombatHudState.get().isCombatMode();
        Rect skillRect = null;
        if (combatActive) {
            CombatHudLayout.ScreenRect sr =
                    CombatHudLayout.computeRect(
                            sw,
                            sh,
                            278,
                            54,
                            CombatClientSettings.get().hudLayout(CombatHudLayout.HudPart.SKILL_BAR));
            skillRect = new Rect(sr.x(), sr.y(), sr.width(), sr.height());
        }
        boolean raidActive = RaidHudState.get().snapshot().active();
        boolean perfActive = comp.isPerformanceDisplayEnabled() && comp.model().isPerformanceVisible();
        int marketToasts = MarketClientState.get().activeToasts(nowMs).size();
        return new JukeboxHudLayout.HudContext(
                sw, sh, slotOddsActive, null, combatActive, skillRect, null, raidActive, perfActive, marketToasts);
    }

    private static void renderCompactMiniBar(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            JukeboxHudLayout.HudLayout layout,
            long nowMs,
            double dtSec) {
        Rect panel = layout.hudPanel();
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());

        TrackMeta track = session.track();
        boolean isVanilla = session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC;
        String title;
        String coverHash = "";
        long durationMs = 0L;
        if (isVanilla) {
            title = session.discSoundId().isBlank() ? JukeboxUiLabels.LABEL_VANILLA_DISC : prettyDiscName(session.discSoundId());
        } else if (track != null) {
            title = track.title().isBlank() ? "無題のトラック" : track.title();
            coverHash = track.coverHash();
            durationMs = track.durationMs();
        } else {
            title = "再生中";
        }

        Rect covR = layout.coverRect();
        drawCoverThumbnail(g, covR, coverHash);

        String statePrefix = session.paused() ? "⏸ " : "";
        Rect titleR = layout.titleRect();
        g.text(font, trimText(font, statePrefix + title, titleR.width()), titleR.x(), titleR.y() + 1, McUiPalette.TEXT_PRIMARY, false);

        Rect badgeR = layout.badgeRect();
        drawSourceBadge(g, font, session, badgeR);

        long audioClockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        float progress = durationMs > 0L ? (float) audioClockMs / (float) durationMs : 0f;
        Rect progR = layout.progressRect();
        McGuiChrome.drawProgressBar(g, progR.x(), progR.y(), progR.width(), progR.height(), progress, McUiPalette.BAR_GOOD);

        Rect vizR = layout.vizRect();
        if (!vizR.isEmpty()) {
            updateVisualizerSamples(state, session, audioClockMs, dtSec);
            drawVisualizerWell(g, vizR, layout.vizBarRects(8), 8);
        }
    }

    private static void renderFullStoneCard(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            JukeboxHudLayout.HudLayout layout,
            long nowMs,
            double dtSec) {
        Rect panel = layout.hudPanel();
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());

        TrackMeta track = session.track();
        boolean isVanilla = session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC;
        String title;
        String artist;
        long durationMs;
        String coverHash = "";
        if (isVanilla) {
            title = session.discSoundId().isBlank() ? JukeboxUiLabels.LABEL_VANILLA_DISC : prettyDiscName(session.discSoundId());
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

        drawCoverThumbnail(g, layout.coverRect(), coverHash);
        drawSourceBadge(g, font, session, layout.badgeRect());

        String statePrefix = session.paused() ? "⏸ " : "";
        Rect titleR = layout.titleRect();
        g.text(
                font,
                trimText(font, statePrefix + title, titleR.width()),
                titleR.x(),
                titleR.y() + 1,
                McUiPalette.TEXT_PRIMARY,
                false);

        Rect artistR = layout.artistRect();
        g.text(
                font,
                trimText(font, artist, artistR.width()),
                artistR.x(),
                artistR.y() + 1,
                McUiPalette.TEXT_SECONDARY,
                false);

        long audioClockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        float progress = durationMs > 0L ? (float) audioClockMs / (float) durationMs : 0f;
        Rect progR = layout.progressRect();
        String timeText =
                durationMs > 0L
                        ? JukeboxUiLabels.formatDurationMs(audioClockMs) + " / " + JukeboxUiLabels.formatDurationMs(durationMs)
                        : JukeboxUiLabels.formatDurationMs(audioClockMs);
        int timeW = Math.round(font.width(timeText) * 0.72f);
        int barW = Math.max(32, progR.width() - timeW - 4);
        McGuiChrome.drawProgressBar(
                g,
                progR.x(),
                progR.y() + Math.max(1, (progR.height() - 5) / 2),
                barW,
                5,
                progress,
                session.paused() ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD);
        drawScaledText(
                g,
                font,
                timeText,
                progR.right() - timeW,
                progR.y() + Math.max(1, (progR.height() - 6) / 2),
                0.72f,
                McUiPalette.TEXT_SECONDARY,
                false);

        updateVisualizerSamples(state, session, audioClockMs, dtSec);
        drawVisualizerWell(
                g,
                layout.vizRect(),
                layout.vizBarRects(VisualizerLookaheadBuffer.BAND_COUNT),
                VisualizerLookaheadBuffer.BAND_COUNT);
    }

    private static void drawCoverThumbnail(GuiGraphicsExtractor g, Rect covR, String coverHash) {
        McGuiChrome.drawInsetWell(g, covR.x(), covR.y(), covR.width(), covR.height(), McUiPalette.WELL_BG);
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        int innerX = covR.x() + 1;
        int innerY = covR.y() + 1;
        int innerW = Math.max(4, covR.width() - 2);
        int innerH = Math.max(4, covR.height() - 2);
        if (coverTex != null) {
            g.blit(
                    RenderPipelines.GUI_TEXTURED,
                    coverTex,
                    innerX,
                    innerY,
                    0f,
                    0f,
                    innerW,
                    innerH,
                    innerW,
                    innerH,
                    innerW,
                    innerH);
        } else {
            int itemOffX = innerX + Math.max(0, (innerW - 16) / 2);
            int itemOffY = innerY + Math.max(0, (innerH - 16) / 2);
            g.item(jukeboxIcon(), itemOffX, itemOffY);
        }
    }

    private static void drawSourceBadge(
            GuiGraphicsExtractor g, Font font, JukeboxClientState.ClientJukeboxSession session, Rect badgeR) {
        McGuiChrome.drawDarkCounter(g, badgeR.x(), badgeR.y(), badgeR.width(), badgeR.height());
        boolean isOwn = JukeboxClientMod.audioEngine().isOwn(session);
        boolean isBackpack = session.mode() == JukeboxClientState.SessionMode.BACKPACK;
        boolean isVanilla = session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC;
        String spatialMode = JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(session);
        String hostOrOwner =
                session.syncListen() && !session.syncHostName().isBlank()
                        ? session.syncHostName()
                        : session.ownerName();
        String badgeText =
                JukeboxUiLabels.formatSourceBadge(
                        isOwn, isBackpack, session.syncListen(), spatialMode, hostOrOwner, isVanilla);
        int color =
                session.syncListen()
                        ? McUiPalette.BAR_GOOD
                        : (isOwn ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.DARK_TEXT_PRIMARY);
        float scale = 0.78f;
        String shown = trimText(font, badgeText, Math.max(12, Math.round((badgeR.width() - 6) / scale)));
        drawScaledText(
                g,
                font,
                shown,
                badgeR.x() + 3,
                badgeR.y() + Math.max(1, (badgeR.height() - 6) / 2),
                scale,
                color,
                true);
    }

    private static void updateVisualizerSamples(
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            long audioClockMs,
            double dtSec) {
        boolean isOwn = JukeboxClientMod.audioEngine().isOwn(session);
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
    }

    private static void drawVisualizerWell(
            GuiGraphicsExtractor g, Rect vizR, List<Rect> bars, int count) {
        McGuiChrome.drawDarkCounter(g, vizR.x(), vizR.y(), vizR.width(), vizR.height());
        int n = Math.min(count, bars.size());
        for (int i = 0; i < n; i++) {
            Rect br = bars.get(i);
            int srcIdx = count == VisualizerLookaheadBuffer.BAND_COUNT ? i : Math.min(15, i * 2);
            float val = Math.max(0.08f, Math.min(1.0f, VIZ_SCRATCH[srcIdx]));
            int barH = Math.max(1, Math.round(br.height() * val));
            int top = br.bottom() - barH;
            int color = (i % 4 == 3) ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD;
            g.fill(br.x(), top, br.right(), br.bottom(), color);
            if (barH >= 3) {
                g.fill(br.x(), top, br.right(), top + 1, McUiPalette.TAB_ACTIVE_LIGHT);
            }
        }
    }

    private static void renderToast(
            GuiGraphicsExtractor g, Font font, JukeboxClientState.ToastMessage toast, Rect tRect) {
        int w = Math.max(40, tRect.width());
        int h = Math.max(18, tRect.height());
        String lvl = toast.level() == null ? "INFO" : toast.level().toUpperCase(Locale.ROOT);
        boolean highlighted = "WARN".equals(lvl) || "WARNING".equals(lvl) || "ERROR".equals(lvl) || "DANGER".equals(lvl);
        McGuiChrome.drawParchmentSpeechBox(g, tRect.x(), tRect.y(), w, h, 0, highlighted, false);
        int ribbonColor =
                switch (lvl) {
                    case "ERROR", "DANGER" -> McUiPalette.TEXT_DANGER;
                    case "WARN", "WARNING" -> McUiPalette.TEXT_PRICE_GOLD;
                    case "SUCCESS", "OK" -> McUiPalette.TEXT_SELL_GREEN;
                    default -> McUiPalette.TEXT_ACCENT_BLUE;
                };
        g.fill(tRect.x() + 2, tRect.y() + 3, tRect.x() + 4, tRect.y() + h - 3, ribbonColor);
        String msg = trimText(font, toast.message(), Math.max(16, w - 14));
        g.text(
                font,
                msg,
                tRect.x() + 8,
                tRect.y() + Math.max(2, (h - font.lineHeight) / 2),
                McUiPalette.PARCHMENT_TEXT,
                false);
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
            if (s.syncListen()) {
                double score = s.paused() ? -50.0 : -100.0;
                if (score < bestScore) {
                    bestScore = score;
                    best = s;
                }
                continue;
            }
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
            double score = dist - (own ? 4.0 : 0.0) + (s.paused() ? 8.0 : 0.0);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private static void drawScaledText(
            GuiGraphicsExtractor g, Font font, String text, int x, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, shadow);
        } finally {
            pose.popMatrix();
        }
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
