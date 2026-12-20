package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.jukebox.JukeboxUiLabels;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.PetStatusHudOverlay;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import dev.fugu.companion.fabric.client.life.LifeHudOverlay;
import dev.fugu.companion.fabric.client.onboarding.OnboardingRenderGuards;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.jukebox.core.dsp.ParametricEqProcessor;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import java.util.ArrayList;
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
 * Customizable Now-Playing HUD overlay supporting 5 visual presets, cover/EQ toggles,
 * proportional scaling, opacity modulation, auto collision-avoidance or free positioning.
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

    private record RenderMeta(
            String title,
            String artist,
            String badgeText,
            int badgeColor,
            String coverHash,
            long clockMs,
            long durationMs,
            boolean paused,
            boolean syncListen,
            float[] viz) {}

    private JukeboxNowPlayingHud() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        HudElementRegistry.addLast(HUD_ID, JukeboxNowPlayingHud::extractRenderState);
    }

    /** Frame dt clamped to [0, 0.25]s so suppression gaps cannot balloon the visualizer dt. */
    static double clampDtSec(double rawDtSec) {
        if (!Double.isFinite(rawDtSec) || rawDtSec <= 0.0) {
            return 1.0 / 60.0;
        }
        return Math.min(0.25, rawDtSec);
    }

    private static void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return;
        }
        // dt stamp updates before the gate (right after the null guard), clamped to 0.25s:
        // frames spent suppressed still advance lastFrameNanos, so return dt stays small.
        long nowNanos = System.nanoTime();
        double dtSec =
                clampDtSec(
                        lastFrameNanos == 0L
                                ? (1.0 / 60.0)
                                : (nowNanos - lastFrameNanos) / 1_000_000_000.0);
        lastFrameNanos = nowNanos;
        if (!FuguHudGate.allowLiveHud(
                FuguHudGate.ID_JUKEBOX, client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
            return;
        }
        if (client.player == null || client.level == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }

        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        long nowMs = System.currentTimeMillis();

        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.ClientJukeboxSession primary = selectPrimarySession(client, state);
        JukeboxClientState.ToastMessage toast = state.lastToast();
        boolean toastVisible =
                toast != null && !toast.message().isBlank() && (nowMs - toast.receivedAtMs()) < TOAST_DURATION_MS;

        if (primary == null && !toastVisible) {
            return;
        }

        JukeboxHudStyle style = settings.jukeboxHudStyle();
        boolean showCover = settings.jukeboxHudShowCover();
        boolean showViz = settings.jukeboxHudShowVisualizer();
        boolean customPos = settings.jukeboxHudCustomPosition();
        HudPartConfig partCfg = settings.hudLayout(HudPart.JUKEBOX_HUD);

        JukeboxHudLayout.HudContext ctx = buildHudContext(client, sw, sh, nowMs);
        // B-297: live auto placement also avoids the effective solved HUD rects.
        var solved = LiveHudLayoutCoordinator.resolveLive(client, nowMs);
        List<Rect> obstacles = buildLiveObstacles(client, sw, sh, nowMs, solved);
        JukeboxHudLayout.HudLayout layout =
                JukeboxHudLayout.computeStyled(ctx, style, showCover, showViz, customPos, partCfg, obstacles);

        if (primary != null) {
            JukeboxHudStyle effectiveStyle =
                    (!customPos && layout.compact() && !style.compactLayout())
                            ? JukeboxHudStyle.COMPACT_BAR
                            : style;
            renderStyledPanel(
                    g,
                    font,
                    state,
                    primary,
                    layout,
                    effectiveStyle,
                    showCover,
                    showViz,
                    partCfg.opacity(),
                    nowMs,
                    dtSec,
                    false);
        }

        if (toastVisible) {
            renderToast(g, font, toast, layout.toastRect());
        }
    }

    /**
     * B-297 P2-2 / Patrol D P3-3: live effective panel rect for ClientBot measurement,
     * computed with exactly the same inputs/conditions as {@code extractRenderState}.
     * Returns {@link HudOverlapSolver#EMPTY_RECT} when not live-drawable or on failure.
     */
    public static ScreenRect computeLivePanelRect(Minecraft client, long nowMs) {
        try {
            if (client == null || client.player == null || client.level == null || client.getWindow() == null) {
                return HudOverlapSolver.EMPTY_RECT;
            }
            JukeboxClientState state = JukeboxClientMod.state();
            if (selectPrimarySession(client, state) == null) {
                return HudOverlapSolver.EMPTY_RECT;
            }
            CombatClientSettings settings = CombatClientSettings.get();
            if (client.gameDirectory != null) {
                settings.ensureLoaded(client.gameDirectory.toPath());
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            JukeboxHudStyle style = settings.jukeboxHudStyle();
            boolean showCover = settings.jukeboxHudShowCover();
            boolean showViz = settings.jukeboxHudShowVisualizer();
            boolean customPos = settings.jukeboxHudCustomPosition();
            HudPartConfig partCfg = settings.hudLayout(HudPart.JUKEBOX_HUD);
            JukeboxHudLayout.HudContext ctx = buildHudContext(client, sw, sh, nowMs);
            var solved = LiveHudLayoutCoordinator.resolveLive(client, nowMs);
            List<Rect> obstacles = buildLiveObstacles(client, sw, sh, nowMs, solved);
            JukeboxHudLayout.HudLayout layout =
                    JukeboxHudLayout.computeStyled(ctx, style, showCover, showViz, customPos, partCfg, obstacles);
            Rect p = layout.hudPanel();
            return new ScreenRect(p.x(), p.y(), p.width(), p.height());
        } catch (Throwable t) {
            return HudOverlapSolver.EMPTY_RECT;
        }
    }

    /**
     * Renders a live or realistic sample Jukebox HUD preview for {@link CombatHudLayoutScreen}.
     */
    public static ScreenRect renderPreviewAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            HudPartConfig partCfg,
            JukeboxHudStyle style,
            boolean showCover,
            boolean showVisualizer,
            boolean customPosition,
            long nowMs,
            double dtSec) {
        Minecraft client = Minecraft.getInstance();
        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.ClientJukeboxSession live =
                (client != null && client.level != null && client.player != null)
                        ? selectPrimarySession(client, state)
                        : null;
        JukeboxHudLayout.HudContext ctx =
                (client != null && client.level != null && client.player != null)
                        ? buildHudContext(client, sw, sh, nowMs)
                        : JukeboxHudLayout.HudContext.simple(sw, sh);
        JukeboxHudStyle safeStyle = style != null ? style : JukeboxHudStyle.STONE_FULL;
        HudPartConfig safeCfg = partCfg != null ? partCfg : HudPart.JUKEBOX_HUD.defaultConfig();
        JukeboxHudLayout.HudLayout layout =
                JukeboxHudLayout.computeStyled(
                        ctx, safeStyle, showCover, showVisualizer, customPosition, safeCfg);
        JukeboxHudStyle effectiveStyle =
                (!customPosition && layout.compact() && !safeStyle.compactLayout())
                        ? JukeboxHudStyle.COMPACT_BAR
                        : safeStyle;
        renderStyledPanel(
                g,
                font,
                state,
                live,
                layout,
                effectiveStyle,
                showCover,
                showVisualizer,
                safeCfg.opacity(),
                nowMs,
                dtSec,
                true);
        Rect panel = layout.hudPanel();
        return new ScreenRect(panel.x(), panel.y(), panel.width(), panel.height());
    }

    private static void renderStyledPanel(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            JukeboxHudLayout.HudLayout layout,
            JukeboxHudStyle style,
            boolean showCover,
            boolean showVisualizer,
            float opacity,
            long nowMs,
            double dtSec,
            boolean preview) {
        RenderMeta meta = buildRenderMeta(state, session, nowMs, dtSec, preview);
        int baseW = JukeboxHudLayout.effectiveBaseWidth(style);
        int baseH = JukeboxHudLayout.effectiveBaseHeight(style, showVisualizer);
        JukeboxHudLayout.HudLayout local =
                JukeboxHudLayout.subRegionsForStyle(baseW, baseH, style, showCover, showVisualizer);
        Rect panel = layout.hudPanel();
        float scaleX = panel.width() / (float) Math.max(1, baseW);
        float scaleY = panel.height() / (float) Math.max(1, baseH);
        float op = CombatHudLayout.clampOpacity(opacity);

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(panel.x(), panel.y());
            pose.scale(scaleX, scaleY);
            switch (style) {
                case STONE_FULL -> drawStoneFull(g, font, local, meta, baseW, baseH, showCover, showVisualizer, op);
                case WOOD_JUKEBOX -> drawWoodJukebox(g, font, local, meta, baseW, baseH, showCover, showVisualizer, op);
                case GLASS_MINIMAL -> drawGlassMinimal(g, font, local, meta, baseW, baseH, showCover, showVisualizer, op);
                case COMPACT_BAR -> drawCompactBar(g, font, local, meta, baseW, baseH, showCover, showVisualizer, op);
                case SLIM_SEEK -> drawSlimSeek(g, font, local, meta, baseW, baseH, op);
            }
        } finally {
            pose.popMatrix();
        }
    }

    /** Preview-local wave samples; never touches the live {@link #VIZ_SCRATCH}. */
    static float[] previewWaveSamples(long nowMs) {
        float[] viz = new float[VIZ_SCRATCH.length];
        for (int i = 0; i < viz.length; i++) {
            double wave = 0.5 + 0.5 * Math.sin(nowMs * 0.006 + i * 0.55);
            viz[i] = (float) (0.24 + 0.68 * wave);
        }
        return viz;
    }

    private static RenderMeta buildRenderMeta(
            JukeboxClientState state,
            JukeboxClientState.ClientJukeboxSession session,
            long nowMs,
            double dtSec,
            boolean preview) {
        if (session == null) {
            long durationMs = 180_000L;
            long clockMs = Math.floorMod(nowMs, durationMs);
            return new RenderMeta(
                    "Midnight Groove",
                    "FuguSynth",
                    "自分",
                    McUiPalette.CREATIVE_TAB_GOLD,
                    "",
                    clockMs,
                    durationMs,
                    false,
                    false,
                    previewWaveSamples(nowMs));
        }

        TrackMeta track = session.track();
        boolean isVanilla = session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC;
        String title;
        String artist;
        long durationMs;
        String coverHash = "";
        if (isVanilla) {
            title = session.discSoundId().isBlank()
                    ? JukeboxUiLabels.LABEL_VANILLA_DISC
                    : prettyDiscName(session.discSoundId());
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

        boolean isOwn = JukeboxClientMod.audioEngine().isOwn(session);
        boolean isBackpack = session.mode() == JukeboxClientState.SessionMode.BACKPACK;
        String spatialMode = JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(session);
        String hostOrOwner =
                session.syncListen() && !session.syncHostName().isBlank()
                        ? session.syncHostName()
                        : session.ownerName();
        String badgeText =
                JukeboxUiLabels.formatSourceBadge(
                        isOwn, isBackpack, session.syncListen(), spatialMode, hostOrOwner, isVanilla);
        int badgeColor =
                session.syncListen()
                        ? McUiPalette.BAR_GOOD
                        : (isOwn ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.DARK_TEXT_PRIMARY);

        long audioClockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        // Preview must not advance (or read) the live visualizer scratch buffer.
        float[] viz;
        if (preview) {
            viz = previewWaveSamples(nowMs);
        } else {
            updateVisualizerSamples(state, session, audioClockMs, dtSec);
            viz = VIZ_SCRATCH;
        }
        return new RenderMeta(
                title,
                artist,
                badgeText,
                badgeColor,
                coverHash,
                audioClockMs,
                durationMs,
                session.paused(),
                session.syncListen(),
                viz);
    }

    private static void drawStoneFull(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxHudLayout.HudLayout local,
            RenderMeta meta,
            int baseW,
            int baseH,
            boolean showCover,
            boolean showVisualizer,
            float op) {
        if (op >= 0.99f) {
            McGuiChrome.drawTexturedContainerPanel(g, 0, 0, baseW, baseH);
        } else {
            drawTranslucentStonePanel(g, baseW, baseH, op);
        }

        if (showCover && !local.coverRect().isEmpty()) {
            drawCoverThumbnail(
                    g,
                    local.coverRect(),
                    meta.coverHash(),
                    op,
                    McUiPalette.WELL_BG,
                    McUiPalette.SLOT_SHADOW,
                    McUiPalette.SLOT_LIGHT);
        }
        drawSourceBadge(
                g,
                font,
                local.badgeRect(),
                meta.badgeText(),
                meta.badgeColor(),
                op,
                McUiPalette.COUNTER_BG,
                McUiPalette.SLOT_SHADOW,
                McUiPalette.SLOT_LIGHT,
                0.78f,
                false);

        String statePrefix = meta.paused() ? "⏸ " : "";
        Rect titleR = local.titleRect();
        g.text(
                font,
                trimText(font, statePrefix + meta.title(), titleR.width()),
                titleR.x(),
                titleR.y() + 1,
                applyOp(McUiPalette.TEXT_PRIMARY, op),
                false);

        Rect artistR = local.artistRect();
        g.text(
                font,
                trimText(font, meta.artist(), artistR.width()),
                artistR.x(),
                artistR.y() + 1,
                applyOp(McUiPalette.TEXT_SECONDARY, op),
                false);

        drawProgressAndTime(
                g,
                font,
                local.progressRect(),
                meta,
                op,
                McUiPalette.BAR_TRACK,
                McUiPalette.SLOT_SHADOW,
                McUiPalette.SLOT_LIGHT,
                meta.paused() ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD,
                McUiPalette.BAR_HIGHLIGHT,
                McUiPalette.INK_PRIMARY,
                false,
                true);

        if (showVisualizer && !local.vizRect().isEmpty()) {
            drawVisualizerWell(
                    g,
                    local.vizRect(),
                    local.vizBarRects(VisualizerLookaheadBuffer.BAND_COUNT),
                    VisualizerLookaheadBuffer.BAND_COUNT,
                    meta.viz(),
                    op,
                    McUiPalette.COUNTER_BG,
                    McUiPalette.SLOT_SHADOW,
                    McUiPalette.SLOT_LIGHT,
                    McUiPalette.CREATIVE_TAB_GOLD,
                    McUiPalette.BAR_GOOD,
                    McUiPalette.TAB_ACTIVE_LIGHT);
        }
    }

    private static void drawWoodJukebox(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxHudLayout.HudLayout local,
            RenderMeta meta,
            int baseW,
            int baseH,
            boolean showCover,
            boolean showVisualizer,
            float op) {
        // Authentic vanilla spruce_planks.png tiled jukebox frame with brass corner rivets
        g.fill(1, 1, baseW - 1, baseH - 1, applyOp(McUiPalette.WOOD_BEVEL_DARK, op));
        if (baseW > 4 && baseH > 4) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.SPRUCE_PLANKS_TEX,
                    2,
                    2,
                    baseW - 4,
                    baseH - 4,
                    16,
                    applyOp(McUiPalette.WOOD_HEADER_TINT, op));
        }
        g.fill(1, 1, baseW - 2, 2, applyOp(McUiPalette.WOOD_BEVEL_LIGHT, op));
        g.fill(1, 2, 2, baseH - 2, applyOp(McUiPalette.WOOD_BEVEL_LIGHT, op));
        g.fill(2, baseH - 2, baseW - 1, baseH - 1, applyOp(McUiPalette.WOOD_BEVEL_DARK, op));
        g.fill(baseW - 2, 2, baseW - 1, baseH - 2, applyOp(McUiPalette.WOOD_BEVEL_DARK, op));
        g.outline(0, 0, baseW, baseH, applyOp(McUiPalette.WOOD_BORDER_DARK, op));

        int brass = applyOp(McUiPalette.CREATIVE_TAB_GOLD, op);
        g.fill(3, 3, 5, 5, brass);
        g.fill(baseW - 5, 3, baseW - 3, 5, brass);
        g.fill(3, baseH - 5, 5, baseH - 3, brass);
        g.fill(baseW - 5, baseH - 5, baseW - 3, baseH - 3, brass);

        int divY = local.progressRect().y() - 2;
        g.fill(6, divY, baseW - 6, divY + 1, applyOp(McUiPalette.TAB_ACTIVE_GOLD, op));

        if (showCover && !local.coverRect().isEmpty()) {
            drawCoverThumbnail(
                    g,
                    local.coverRect(),
                    meta.coverHash(),
                    op,
                    0xFF2B190C,
                    0xFF8C6239,
                    0xFFE4B44B);
        }

        drawSourceBadge(
                g,
                font,
                local.badgeRect(),
                meta.badgeText(),
                meta.badgeColor(),
                op,
                0xFF2B190C,
                0xFF8C6239,
                0xFFE4B44B,
                0.78f,
                false);

        String statePrefix = meta.paused() ? "⏸ " : "";
        Rect titleR = local.titleRect();
        g.text(
                font,
                trimText(font, statePrefix + meta.title(), titleR.width()),
                titleR.x(),
                titleR.y() + 1,
                applyOp(0xFFFFF7E6, op),
                true);

        Rect artistR = local.artistRect();
        g.text(
                font,
                trimText(font, meta.artist(), artistR.width()),
                artistR.x(),
                artistR.y() + 1,
                applyOp(0xFFE0C7A0, op),
                true);

        drawProgressAndTime(
                g,
                font,
                local.progressRect(),
                meta,
                op,
                0xFF24150B,
                0xFF1A0E06,
                0xFF8C6239,
                meta.paused() ? 0xFFD97706 : 0xFFE4B44B,
                0xFFFFF0A8,
                0xFFFDE68A,
                true,
                true);

        if (showVisualizer && !local.vizRect().isEmpty()) {
            drawVisualizerWell(
                    g,
                    local.vizRect(),
                    local.vizBarRects(VisualizerLookaheadBuffer.BAND_COUNT),
                    VisualizerLookaheadBuffer.BAND_COUNT,
                    meta.viz(),
                    op,
                    0xFF1C1008,
                    0xFF2B190C,
                    0xFF8C6239,
                    0xFFD97706,
                    0xFFFBBF24,
                    0xFFFEF08A);
        }
    }

    private static void drawGlassMinimal(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxHudLayout.HudLayout local,
            RenderMeta meta,
            int baseW,
            int baseH,
            boolean showCover,
            boolean showVisualizer,
            float op) {
        // Neutral Minecraft charcoal translucent glass card (non-neon, McUiPalette tokens)
        int accent = meta.syncListen() ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD;
        g.fill(1, 1, baseW - 1, baseH - 1, applyOp(0xB81A1A1C, op));
        g.outline(0, 0, baseW, baseH, applyOp(0xCC555555, op));
        g.fill(1, 1, baseW - 1, 2, applyOp(accent, op));

        if (showCover && !local.coverRect().isEmpty()) {
            drawCoverThumbnail(
                    g,
                    local.coverRect(),
                    meta.coverHash(),
                    op,
                    0xCC26262A,
                    0xCC121214,
                    0xCC48484E);
        }

        int glassBadgeW = drawSourceBadge(
                g,
                font,
                local.badgeRect(),
                meta.badgeText(),
                meta.badgeColor(),
                op,
                0xB826262A,
                0xCC121214,
                0xCC48484E,
                0.70f,
                true);
        int glassBadgeLeft = local.badgeRect().right() - glassBadgeW;
        String statePrefix = meta.paused() ? "⏸ " : "";
        Rect titleR = local.titleRect();
        int glassTitleW = Math.max(titleR.width(), glassBadgeLeft - titleR.x() - 3);
        g.text(
                font,
                trimText(font, statePrefix + meta.title(), glassTitleW),
                titleR.x(),
                titleR.y() + 1,
                applyOp(McUiPalette.DARK_TEXT_PRIMARY, op),
                true);

        Rect artistR = local.artistRect();
        g.text(
                font,
                trimText(font, meta.artist(), artistR.width()),
                artistR.x(),
                artistR.y() + 1,
                applyOp(McUiPalette.DARK_TEXT_MUTED, op),
                true);

        drawProgressAndTime(
                g,
                font,
                local.progressRect(),
                meta,
                op,
                0x99373737,
                0xCC121214,
                0xCC48484E,
                meta.paused() ? McUiPalette.BAR_MID : accent,
                McUiPalette.BAR_HIGHLIGHT,
                McUiPalette.DARK_TEXT_PRIMARY,
                true,
                false);

        if (showVisualizer && !local.vizRect().isEmpty()) {
            // Slim bottom EQ directly over translucent charcoal without inset well
            drawVisualizerBarsOnly(
                    g,
                    local.vizBarRects(VisualizerLookaheadBuffer.BAND_COUNT),
                    VisualizerLookaheadBuffer.BAND_COUNT,
                    meta.viz(),
                    op,
                    McUiPalette.CREATIVE_TAB_GOLD,
                    McUiPalette.BAR_GOOD,
                    McUiPalette.TAB_ACTIVE_LIGHT);
        }
    }

    private static void drawCompactBar(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxHudLayout.HudLayout local,
            RenderMeta meta,
            int baseW,
            int baseH,
            boolean showCover,
            boolean showVisualizer,
            float op) {
        // Neutral Minecraft charcoal horizontal bar with gold / vanilla XP-green trim
        int accent = meta.syncListen() ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD;
        g.fill(1, 1, baseW - 1, baseH - 1, applyOp(0xDC1F1E1C, op));
        g.fill(1, 1, baseW - 1, 2, applyOp(accent, op));
        g.outline(0, 0, baseW, baseH, applyOp(0xDD48484E, op));

        if (showCover && !local.coverRect().isEmpty()) {
            drawCoverThumbnail(
                    g,
                    local.coverRect(),
                    meta.coverHash(),
                    op,
                    McUiPalette.MICRO_TAG_BG,
                    McUiPalette.MICRO_TAG_SHADOW,
                    McUiPalette.MICRO_TAG_LIGHT);
        }

        int compactBadgeW = drawSourceBadge(
                g,
                font,
                local.badgeRect(),
                meta.badgeText(),
                meta.badgeColor(),
                op,
                McUiPalette.MICRO_TAG_BG,
                McUiPalette.MICRO_TAG_SHADOW,
                McUiPalette.MICRO_TAG_LIGHT,
                0.68f,
                true);
        int compactBadgeLeft = local.badgeRect().right() - compactBadgeW;
        String statePrefix = meta.paused() ? "⏸ " : "";
        Rect titleR = local.titleRect();
        int compactTitleW = Math.max(titleR.width(), compactBadgeLeft - titleR.x() - 3);
        g.text(
                font,
                trimText(font, statePrefix + meta.title(), compactTitleW),
                titleR.x(),
                titleR.y() + 1,
                applyOp(McUiPalette.DARK_TEXT_PRIMARY, op),
                true);

        Rect artistR = local.artistRect();
        g.text(
                font,
                trimText(font, meta.artist(), artistR.width()),
                artistR.x(),
                artistR.y() + 1,
                applyOp(McUiPalette.DARK_TEXT_MUTED, op),
                true);

        float progress = meta.durationMs() > 0L ? (float) meta.clockMs() / (float) meta.durationMs() : 0f;
        Rect progR = local.progressRect();
        drawBarDirect(
                g,
                progR.x(),
                progR.y(),
                progR.width(),
                progR.height(),
                progress,
                op,
                0xAA373737,
                McUiPalette.MICRO_TAG_SHADOW,
                McUiPalette.MICRO_TAG_LIGHT,
                meta.paused() ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD,
                McUiPalette.BAR_HIGHLIGHT,
                false);

        if (showVisualizer && !local.vizRect().isEmpty()) {
            drawVisualizerWell(
                    g,
                    local.vizRect(),
                    local.vizBarRects(8),
                    8,
                    meta.viz(),
                    op,
                    0xCC1A1A1C,
                    McUiPalette.MICRO_TAG_SHADOW,
                    McUiPalette.MICRO_TAG_LIGHT,
                    McUiPalette.CREATIVE_TAB_GOLD,
                    McUiPalette.BAR_GOOD,
                    McUiPalette.TAB_ACTIVE_LIGHT);
        }
    }

    private static void drawSlimSeek(
            GuiGraphicsExtractor g,
            Font font,
            JukeboxHudLayout.HudLayout local,
            RenderMeta meta,
            int baseW,
            int baseH,
            float op) {
        // Ultra-slim neutral charcoal pill: title + time + seek bar only (non-neon)
        int accent = meta.syncListen() ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD;
        g.fill(1, 1, baseW - 1, baseH - 1, applyOp(0xCC1A1A1C, op));
        g.outline(0, 0, baseW, baseH, applyOp(0xCC48484E, op));
        g.fill(1, 1, 3, baseH - 1, applyOp(accent, op));

        Rect titleR = local.titleRect();
        String prefix = meta.paused() ? "♪ ⏸ " : "♪ ";
        g.text(
                font,
                trimText(font, prefix + meta.title(), Math.max(12, titleR.width() - 2)),
                titleR.x() + 2,
                titleR.y() + 1,
                applyOp(McUiPalette.DARK_TEXT_PRIMARY, op),
                true);

        Rect timeR = local.artistRect();
        String timeText =
                meta.durationMs() > 0L
                        ? JukeboxUiLabels.formatDurationMs(meta.clockMs())
                                + "/"
                                + JukeboxUiLabels.formatDurationMs(meta.durationMs())
                        : JukeboxUiLabels.formatDurationMs(meta.clockMs());
        float tScale = 0.72f;
        String shownTime = trimText(font, timeText, Math.max(12, Math.round(timeR.width() / tScale)));
        int timeW = Math.round(font.width(shownTime) * tScale);
        drawScaledText(
                g,
                font,
                shownTime,
                Math.max(timeR.x(), timeR.right() - timeW),
                timeR.y() + 2,
                tScale,
                applyOp(McUiPalette.DARK_TEXT_MUTED, op),
                true);

        float progress = meta.durationMs() > 0L ? (float) meta.clockMs() / (float) meta.durationMs() : 0f;
        Rect progR = local.progressRect();
        drawBarDirect(
                g,
                progR.x(),
                progR.y(),
                progR.width(),
                progR.height(),
                progress,
                op,
                0x99373737,
                0xCC121214,
                0xCC48484E,
                meta.paused() ? McUiPalette.BAR_MID : accent,
                McUiPalette.BAR_HIGHLIGHT,
                false);
    }

    private static void drawTranslucentStonePanel(
            GuiGraphicsExtractor g, int w, int h, float op) {
        if (w < 8 || h < 8) {
            g.fill(0, 0, w, h, applyOp(McUiPalette.PANEL_BG, op));
            g.outline(0, 0, w, h, applyOp(McUiPalette.PANEL_OUTLINE, op));
            return;
        }
        int bg = applyOp(McUiPalette.PANEL_BG, op);
        int light = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        int dark = applyOp(McUiPalette.PANEL_BEVEL_DARK, op);
        int outline = applyOp(McUiPalette.PANEL_OUTLINE, op);

        // Non-overlapping cut-corner generic_54 geometry (zero corner holes / zero double-blend)
        g.fill(3, 3, w - 3, h - 3, bg);
        if (w > 6 && h > 6) {
            McGuiChrome.drawTiledBlock(
                    g,
                    McGuiChrome.STONE_BLOCK_TEX,
                    3,
                    3,
                    w - 6,
                    h - 6,
                    16,
                    applyOp(McUiPalette.STONE_GRAIN_TINT, op));
        }
        // Top & left white bevel without overlapping (2,2)
        g.fill(2, 1, w - 3, 3, light);
        g.fill(1, 2, 2, h - 3, light);
        g.fill(2, 3, 3, h - 3, light);
        g.fill(3, 3, 4, 4, light);
        // Bottom & right dark bevel without overlapping (w-3,h-3)
        g.fill(3, h - 3, w - 2, h - 1, dark);
        g.fill(w - 3, 3, w - 1, h - 3, dark);
        g.fill(w - 2, h - 3, w - 1, h - 2, dark);
        g.fill(w - 4, h - 4, w - 3, h - 3, dark);
        // Neutral top-right and bottom-left bevel transition seams
        g.fill(w - 3, 2, w - 2, 3, bg);
        g.fill(2, h - 3, 3, h - 2, bg);
        // Outer 1px cut-corner border matching McGuiChrome.drawContainerPanel
        g.fill(2, 0, w - 3, 1, outline);
        g.fill(3, h - 1, w - 2, h, outline);
        g.fill(0, 2, 1, h - 3, outline);
        g.fill(w - 1, 3, w, h - 2, outline);
        g.fill(1, 1, 2, 2, outline);
        g.fill(w - 3, 1, w - 2, 2, outline);
        g.fill(w - 2, 2, w - 1, 3, outline);
        g.fill(1, h - 3, 2, h - 2, outline);
        g.fill(2, h - 2, 3, h - 1, outline);
        g.fill(w - 2, h - 2, w - 1, h - 1, outline);
    }

    private static void drawProgressAndTime(
            GuiGraphicsExtractor g,
            Font font,
            Rect progR,
            RenderMeta meta,
            float op,
            int trackBg,
            int shadowCol,
            int lightCol,
            int fillCol,
            int highlightCol,
            int textCol,
            boolean textShadow,
            boolean insetWell) {
        float progress = meta.durationMs() > 0L ? (float) meta.clockMs() / (float) meta.durationMs() : 0f;
        String timeText =
                meta.durationMs() > 0L
                        ? JukeboxUiLabels.formatDurationMs(meta.clockMs())
                                + " / "
                                + JukeboxUiLabels.formatDurationMs(meta.durationMs())
                        : JukeboxUiLabels.formatDurationMs(meta.clockMs());
        float timeScale = 0.78f;
        int timeW = Math.round(font.width(timeText) * timeScale);
        int barW = Math.max(32, progR.width() - timeW - 4);
        int barH = insetWell ? 5 : 4;
        int barY = progR.y() + Math.max(1, (progR.height() - barH) / 2);
        drawBarDirect(
                g,
                progR.x(),
                barY,
                barW,
                barH,
                progress,
                op,
                trackBg,
                shadowCol,
                lightCol,
                fillCol,
                highlightCol,
                insetWell);
        drawScaledText(
                g,
                font,
                timeText,
                progR.right() - timeW,
                progR.y() + Math.max(1, (progR.height() - 6) / 2),
                timeScale,
                applyOp(textCol, op),
                textShadow);
    }

    private static void drawBarDirect(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            float ratio,
            float op,
            int trackBg,
            int shadowCol,
            int lightCol,
            int fillCol,
            int highlightCol,
            boolean insetWell) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (insetWell && w >= 3 && h >= 3) {
            drawWellBox(g, x, y, w, h, op, trackBg, shadowCol, lightCol);
        } else {
            g.fill(x, y, x + w, y + h, applyOp(trackBg, op));
        }
        int pad = insetWell ? 1 : 0;
        int innerW = w - pad * 2;
        int innerH = h - pad * 2;
        if (innerW > 0 && innerH > 0) {
            float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
            int fillW = Math.round(innerW * clamped);
            if (fillW > 0) {
                g.fill(x + pad, y + pad, x + pad + fillW, y + h - pad, applyOp(fillCol, op));
                g.fill(x + pad, y + pad, x + pad + fillW, y + pad + 1, applyOp(highlightCol, op));
            }
        }
    }

    private static void drawWellBox(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            float op,
            int fillArgb,
            int shadowArgb,
            int lightArgb) {
        if (w < 3 || h < 3) {
            g.fill(x, y, x + w, y + h, applyOp(fillArgb, op));
            return;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, applyOp(fillArgb, op));
        g.fill(x, y, x + w - 1, y + 1, applyOp(shadowArgb, op));
        g.fill(x, y + 1, x + 1, y + h - 1, applyOp(shadowArgb, op));
        g.fill(x + 1, y + h - 1, x + w, y + h, applyOp(lightArgb, op));
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, applyOp(lightArgb, op));
    }

    private static void drawCoverThumbnail(
            GuiGraphicsExtractor g,
            Rect covR,
            String coverHash,
            float op,
            int wellBg,
            int shadowCol,
            int lightCol) {
        drawWellBox(g, covR.x(), covR.y(), covR.width(), covR.height(), op, wellBg, shadowCol, lightCol);
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        int innerX = covR.x() + 1;
        int innerY = covR.y() + 1;
        int innerW = Math.max(8, covR.width() - 2);
        int innerH = Math.max(8, covR.height() - 2);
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
                    applyOp(0xFFFFFFFF, op));
        } else {
            int itemOffX = innerX + Math.max(0, (innerW - 16) / 2);
            int itemOffY = innerY + Math.max(0, (innerH - 16) / 2);
            g.item(jukeboxIcon(), itemOffX, itemOffY);
        }
    }

    private static int drawSourceBadge(
            GuiGraphicsExtractor g,
            Font font,
            Rect badgeR,
            String badgeText,
            int badgeColor,
            float op,
            int bgCol,
            int shadowCol,
            int lightCol,
            float scale,
            boolean alignRight) {
        if (badgeR.isEmpty()) {
            return 0;
        }
        String shown = trimText(font, badgeText, Math.max(12, Math.round((badgeR.width() - 6) / scale)));
        int pillW = Math.min(badgeR.width(), Math.max(20, Math.round(font.width(shown) * scale) + 6));
        int pillX = alignRight ? (badgeR.right() - pillW) : badgeR.x();
        drawWellBox(g, pillX, badgeR.y(), pillW, badgeR.height(), op, bgCol, shadowCol, lightCol);
        drawScaledText(
                g,
                font,
                shown,
                pillX + 3,
                badgeR.y() + Math.max(1, (badgeR.height() - 6) / 2),
                scale,
                applyOp(badgeColor, op),
                true);
        return pillW;
    }

    private static void drawVisualizerWell(
            GuiGraphicsExtractor g,
            Rect vizR,
            List<Rect> bars,
            int count,
            float[] viz,
            float op,
            int wellBg,
            int shadowCol,
            int lightCol,
            int barMain,
            int barAccent,
            int barCap) {
        drawWellBox(g, vizR.x(), vizR.y(), vizR.width(), vizR.height(), op, wellBg, shadowCol, lightCol);
        drawVisualizerBarsOnly(g, bars, count, viz, op, barMain, barAccent, barCap);
    }

    private static void drawVisualizerBarsOnly(
            GuiGraphicsExtractor g,
            List<Rect> bars,
            int count,
            float[] viz,
            float op,
            int barMain,
            int barAccent,
            int barCap) {
        int n = Math.min(count, bars.size());
        for (int i = 0; i < n; i++) {
            Rect br = bars.get(i);
            int srcIdx = count == VisualizerLookaheadBuffer.BAND_COUNT ? i : Math.min(15, i * 2);
            float sample = viz != null && srcIdx >= 0 && srcIdx < viz.length ? viz[srcIdx] : 0.08f;
            float val = Math.max(0.08f, Math.min(1.0f, sample));
            int barH = Math.max(1, Math.round(br.height() * val));
            int top = br.bottom() - barH;
            int color = (i % 4 == 3) ? barAccent : barMain;
            g.fill(br.x(), top, br.right(), br.bottom(), applyOp(color, op));
            if (barH >= 3) {
                g.fill(br.x(), top, br.right(), top + 1, applyOp(barCap, op));
            }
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
            ScreenRect sr =
                    CombatHudLayout.computeRect(
                            sw,
                            sh,
                            278,
                            54,
                            CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR));
            skillRect = new Rect(sr.x(), sr.y(), sr.width(), sr.height());
        }
        boolean raidActive = RaidHudState.get().snapshot().active();
        boolean perfActive = comp.isPerformanceDisplayEnabled() && comp.model().isPerformanceVisible();
        int marketToasts = MarketClientState.get().activeToasts(nowMs).size();
        return new JukeboxHudLayout.HudContext(
                sw, sh, slotOddsActive, null, combatActive, skillRect, null, raidActive, perfActive, marketToasts);
    }

    /**
     * B-297: effective live rects handed to the 7-arg {@code computeStyled} as extra
     * obstacles — solved minimap/map-nav/target/dummy/Ashvald/market-toast rects plus
     * PET_HUD, LIFE_HUD and the effective onboarding stack when actually showing. Each section degrades
     * independently so one bad read cannot break the whole placement.
     */
    private static List<Rect> buildLiveObstacles(
            Minecraft client,
            int sw,
            int sh,
            long nowMs,
            dev.fugu.companion.client.hud.HudOverlapSolver.SolvedHudLayout solved) {
        List<Rect> obstacles = new ArrayList<>();
        try {
            addSolvedObstacle(obstacles, solved == null ? null : solved.minimapRect());
            addSolvedObstacle(obstacles, solved == null ? null : solved.mapNavRect());
            addSolvedObstacle(obstacles, solved == null ? null : solved.targetBarRect());
            addSolvedObstacle(obstacles, solved == null ? null : solved.dummyRect());
            addSolvedObstacle(obstacles, solved == null ? null : solved.ashvaldPlateRect());
        } catch (Throwable ignored) {
            // Keep whatever was collected so far.
        }
        try {
            if (solved != null && solved.marketToastRects() != null) {
                for (var r : solved.marketToastRects()) {
                    if (r != null && r.width() > 0 && r.height() > 0) {
                        obstacles.add(new Rect(r.x(), r.y(), r.width(), r.height()));
                    }
                }
            }
        } catch (Throwable ignored) {
            // Keep whatever was collected so far.
        }
        try {
            var entries = PetClientState.get().hudSnapshot().entries();
            if (entries != null && !entries.isEmpty()) {
                int[] base = PetStatusHudOverlay.measureBase(sw, sh, entries.size());
                addSolvedObstacle(
                        obstacles,
                        CombatHudLayout.computeViewportFitRect(
                                        sw,
                                        sh,
                                        base[0],
                                        base[1],
                                        CombatClientSettings.get().hudLayout(HudPart.PET_HUD))
                                .rect());
            }
        } catch (Throwable ignored) {
            // PET_HUD obstacle is best-effort.
        }
        try {
            if (LifeClientState.get().isHudOpen()) {
                int[] base = LifeHudOverlay.measureBase();
                addSolvedObstacle(
                        obstacles,
                        CombatHudLayout.computeViewportFitRect(
                                        sw,
                                        sh,
                                        base[0],
                                        base[1],
                                        CombatClientSettings.get().hudLayout(HudPart.LIFE_HUD))
                                .rect());
            }
        } catch (Throwable ignored) {
            // LIFE_HUD obstacle is best-effort.
        }
        try {
            var resolved = OnboardingRenderGuards.resolveLiveEffective(client, sw, sh, nowMs);
            if (resolved != null) {
                var mini = resolved.miniHud();
                if (mini != null && mini.width() > 0 && mini.height() > 0) {
                    obstacles.add(new Rect(mini.x(), mini.y(), mini.width(), mini.height()));
                }
                var toast = resolved.toast();
                if (toast != null && toast.width() > 0 && toast.height() > 0) {
                    obstacles.add(new Rect(toast.x(), toast.y(), toast.width(), toast.height()));
                }
            }
        } catch (Throwable ignored) {
            // Onboarding obstacles are best-effort.
        }
        return obstacles;
    }

    private static void addSolvedObstacle(List<Rect> obstacles, ScreenRect rect) {
        if (rect != null && rect.width() > 0 && rect.height() > 0) {
            obstacles.add(new Rect(rect.x(), rect.y(), rect.width(), rect.height()));
        }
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

    private static int applyOp(int argb, float op) {
        return CombatHudLayout.applyOpacity(argb, op);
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
