package dev.fugu.companion.fabric.client.raid;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.raid.RaidHudLayoutMath;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Rect;
import dev.fugu.companion.client.raid.RaidHudProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudSnapshot.MapCell;
import dev.fugu.companion.client.raid.RaidHudSnapshot.PartyMember;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Minecraft-native (/menu stone container) HUD overlay for active dungeon raids:
 * customizable tactical panel ({@link HudPart#RAID_HUD}) and status banner
 * ({@link HudPart#RAID_BANNER}) driven by {@code fugu:raid_hud_s2c}, {@link RaidHudState}, and
 * {@link CombatClientSettings}.
 *
 * <p>Exposes {@link #renderRightPanelAt}, {@link #renderBannerAt}, {@link #renderRightPanelPreviewAt},
 * {@link #renderBannerPreviewAt}, {@link #previewSnapshot}, {@link #measureRightPanelBase},
 * {@link #measureBannerBase}, and {@link #setExternalEditorSuppressed} so both
 * {@link CombatHudLayoutScreen} and {@code /menu} HUD layout editors can position, scale, fade,
 * preview, and reset both Raid HUD parts cleanly.
 */
public final class RaidHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "raid_hud");
    private static final float TEXT_SCALE_NORMAL = 0.78f;
    private static final float TEXT_SCALE_COMPACT = 0.68f;
    private static final RaidHudSnapshot PREVIEW_SNAPSHOT =
            new RaidHudSnapshot(
                    true,
                    4,
                    "Tier 4 深淵の監視者",
                    702,
                    900,
                    3,
                    4,
                    "深淵回廊",
                    "ボスアリーナ",
                    248_500L,
                    12,
                    2,
                    42,
                    "霧の迷宮",
                    RaidHudSnapshot.EXTRACT_NONE,
                    0,
                    0,
                    false,
                    true,
                    "深淵の監視者「ヴォイド・ソヴリン」",
                    13_000.0,
                    13_000.0,
                    1,
                    false,
                    0,
                    List.of(
                            new PartyMember("Kuro", 3, 12.0, false, 0),
                            new PartyMember("Sora", 3, 28.0, false, 0)),
                    5,
                    5,
                    2,
                    1,
                    List.of(
                            new MapCell(2, 4, RaidHudSnapshot.CELL_ENTRANCE, RaidHudSnapshot.LINK_NORTH, true),
                            new MapCell(
                                    2,
                                    3,
                                    RaidHudSnapshot.CELL_CORRIDOR,
                                    RaidHudSnapshot.LINK_NORTH
                                            | RaidHudSnapshot.LINK_SOUTH
                                            | RaidHudSnapshot.LINK_EAST,
                                    true),
                            new MapCell(3, 3, RaidHudSnapshot.CELL_LOOT, RaidHudSnapshot.LINK_WEST, true),
                            new MapCell(
                                    2,
                                    2,
                                    RaidHudSnapshot.CELL_JUNCTION,
                                    RaidHudSnapshot.LINK_ALL_MASK,
                                    true),
                            new MapCell(1, 2, RaidHudSnapshot.CELL_ALTAR, RaidHudSnapshot.LINK_EAST, true),
                            new MapCell(3, 2, RaidHudSnapshot.CELL_ELEVATOR, RaidHudSnapshot.LINK_WEST, true),
                            new MapCell(
                                    2,
                                    1,
                                    RaidHudSnapshot.CELL_BOSS_ARENA,
                                    RaidHudSnapshot.LINK_NORTH | RaidHudSnapshot.LINK_SOUTH,
                                    true),
                            new MapCell(2, 0, RaidHudSnapshot.CELL_EXIT, RaidHudSnapshot.LINK_SOUTH, false)));

    private static volatile boolean externalEditorSuppressed;
    private static boolean renderErrorLogged;

    private RaidHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, RaidHudOverlay::extractRenderState);
    }

    /**
     * Allows an external HUD layout editor screen (such as {@code /menu} HUD editing) to suppress
     * the live raid HUD overlay while drawing its own draggable previews.
     */
    public static void setExternalEditorSuppressed(boolean suppressed) {
        externalEditorSuppressed = suppressed;
    }

    public static boolean isExternalEditorSuppressed() {
        return externalEditorSuppressed;
    }

    public static RaidHudSnapshot previewSnapshot() {
        return PREVIEW_SNAPSHOT;
    }

    public static int[] measureRightPanelBase(int sw, int sh, RaidHudSnapshot snap) {
        RaidHudSnapshot safe = snap != null && snap.active() ? snap : PREVIEW_SNAPSHOT;
        Rect rp = RaidHudLayoutMath.compute(sw, sh, safe).rightPanel();
        return new int[] {rp.width(), rp.height()};
    }

    public static int[] measureBannerBase(int sw, int sh, RaidHudSnapshot snap) {
        RaidHudSnapshot safe = snap != null && snap.active() ? snap : PREVIEW_SNAPSHOT;
        Rect tb = RaidHudLayoutMath.compute(sw, sh, safe).topBanner();
        return new int[] {tb.width(), tb.height()};
    }

    /**
     * Renders the live raid tactical panel if a raid is active, otherwise renders the sample
     * preview snapshot at the supplied {@link HudPartConfig}.
     */
    public static ScreenRect renderRightPanelPreviewAt(
            GuiGraphicsExtractor g, Font font, int sw, int sh, HudPartConfig cfg) {
        RaidHudSnapshot live = RaidHudState.get().snapshot();
        RaidHudSnapshot shown = live.active() ? live : PREVIEW_SNAPSHOT;
        return renderRightPanelAt(g, font, sw, sh, shown, cfg);
    }

    /**
     * Renders the live raid status banner if a raid banner is active, otherwise renders the sample
     * boss banner preview at the supplied {@link HudPartConfig}.
     */
    public static ScreenRect renderBannerPreviewAt(
            GuiGraphicsExtractor g, Font font, int sw, int sh, HudPartConfig cfg) {
        RaidHudSnapshot live = RaidHudState.get().snapshot();
        boolean liveHasBanner =
                live.active()
                        && (live.bossActive()
                                || live.extractState() != RaidHudSnapshot.EXTRACT_NONE
                                || live.downed());
        RaidHudSnapshot shown = liveHasBanner ? live : PREVIEW_SNAPSHOT;
        return renderBannerAt(g, font, sw, sh, shown, cfg);
    }

    public static ScreenRect renderRightPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            RaidHudSnapshot snap,
            HudPartConfig cfg) {
        if (g == null || font == null || snap == null || !snap.active()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.RAID_HUD.defaultConfig();
        Layout base = RaidHudLayoutMath.compute(sw, sh, snap);
        Rect rp = base.rightPanel();
        if (rp.isEmpty()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, rp.width(), rp.height(), safeCfg);
        return renderRightPanelAt(g, font, sw, sh, snap, cfg, fit.rect(), fit.effectiveScale());
    }

    /**
     * B-297 live overload: draws at the solver-resolved raid panel rect/scale. The existing
     * preview signature above is unchanged and delegates here with a viewport-fitted rect.
     */
    public static ScreenRect renderRightPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            RaidHudSnapshot snap,
            HudPartConfig cfg,
            ScreenRect resolvedRect,
            float resolvedScale) {
        if (g == null || font == null || snap == null || !snap.active()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.RAID_HUD.defaultConfig();
        Layout base = RaidHudLayoutMath.compute(sw, sh, snap);
        Rect rp = base.rightPanel();
        if (rp.isEmpty()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        ScreenRect rect =
                resolvedRect != null && resolvedRect.width() > 0 && resolvedRect.height() > 0
                        ? resolvedRect
                        : CombatHudLayout.computeViewportFitRect(
                                        sw, sh, rp.width(), rp.height(), safeCfg)
                                .rect();
        float drawScale = resolvedScale > 0.0f ? resolvedScale : safeCfg.scale();
        Layout local = RaidHudLayoutMath.rebaseRightPanel(base, 0, 0);
        boolean compact = sh < 280 || sw < 460;
        float textScale = compact ? TEXT_SCALE_COMPACT : TEXT_SCALE_NORMAL;
        float op = safeCfg.opacity();

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(drawScale, drawScale);
            renderRightPanel(g, font, snap, local, textScale, op);
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    public static ScreenRect renderBannerAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            RaidHudSnapshot snap,
            HudPartConfig cfg) {
        if (g == null || font == null || snap == null || !snap.active()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.RAID_BANNER.defaultConfig();
        Layout base = RaidHudLayoutMath.compute(sw, sh, snap);
        Rect tb = base.topBanner();
        if (tb.isEmpty()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, tb.width(), tb.height(), safeCfg);
        return renderBannerAt(g, font, sw, sh, snap, cfg, fit.rect(), fit.effectiveScale());
    }

    /**
     * B-297 live overload: draws at the solver-resolved raid banner rect/scale. The existing
     * preview signature above is unchanged and delegates here with a viewport-fitted rect.
     */
    public static ScreenRect renderBannerAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            RaidHudSnapshot snap,
            HudPartConfig cfg,
            ScreenRect resolvedRect,
            float resolvedScale) {
        if (g == null || font == null || snap == null || !snap.active()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.RAID_BANNER.defaultConfig();
        Layout base = RaidHudLayoutMath.compute(sw, sh, snap);
        Rect tb = base.topBanner();
        if (tb.isEmpty()) {
            return new ScreenRect(0, 0, 0, 0);
        }
        ScreenRect rect =
                resolvedRect != null && resolvedRect.width() > 0 && resolvedRect.height() > 0
                        ? resolvedRect
                        : CombatHudLayout.computeViewportFitRect(
                                        sw, sh, tb.width(), tb.height(), safeCfg)
                                .rect();
        float drawScale = resolvedScale > 0.0f ? resolvedScale : safeCfg.scale();
        Layout local = RaidHudLayoutMath.rebaseTopBanner(base, 0, 0);
        boolean compact = sh < 280 || sw < 460;
        float textScale = compact ? TEXT_SCALE_COMPACT : TEXT_SCALE_NORMAL;
        float op = safeCfg.opacity();

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(drawScale, drawScale);
            renderTopBanner(g, font, snap, local, textScale, op);
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_RAID,
                    client,
                    CombatStudioOverlay.isCutinHidingOtherHud(),
                    externalEditorSuppressed)) {
                return;
            }
            if (client.gameDirectory != null) {
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            }
            RaidHudSnapshot snap = RaidHudState.get().snapshot();
            if (!snap.active()) {
                return;
            }
            Font font = client.font;
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            CombatClientSettings settings = CombatClientSettings.get();
            var solved = LiveHudLayoutCoordinator.resolveLive(client, System.currentTimeMillis());
            ScreenRect solvedPanel = solved.raidHudRect();
            if (solvedPanel != null && solvedPanel.width() > 0 && solvedPanel.height() > 0) {
                int[] panelBase = measureRightPanelBase(sw, sh, snap);
                float panelScale =
                        CombatHudLayout.computeViewportFitRect(
                                        sw,
                                        sh,
                                        panelBase[0],
                                        panelBase[1],
                                        settings.hudLayout(HudPart.RAID_HUD))
                                .effectiveScale();
                renderRightPanelAt(
                        graphics,
                        font,
                        sw,
                        sh,
                        snap,
                        settings.hudLayout(HudPart.RAID_HUD),
                        solvedPanel,
                        panelScale);
            } else {
                renderRightPanelAt(graphics, font, sw, sh, snap, settings.hudLayout(HudPart.RAID_HUD));
            }
            ScreenRect solvedBanner = solved.raidBannerRect();
            if (solvedBanner != null && solvedBanner.width() > 0 && solvedBanner.height() > 0) {
                int[] bannerBase = measureBannerBase(sw, sh, snap);
                float bannerScale =
                        CombatHudLayout.computeViewportFitRect(
                                        sw,
                                        sh,
                                        bannerBase[0],
                                        bannerBase[1],
                                        settings.hudLayout(HudPart.RAID_BANNER))
                                .effectiveScale();
                renderBannerAt(
                        graphics,
                        font,
                        sw,
                        sh,
                        snap,
                        settings.hudLayout(HudPart.RAID_BANNER),
                        solvedBanner,
                        bannerScale);
            } else {
                renderBannerAt(graphics, font, sw, sh, snap, settings.hudLayout(HudPart.RAID_BANNER));
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("RaidHudOverlay render failed", t);
            }
        }
    }

    private static void renderRightPanel(
            GuiGraphicsExtractor g,
            Font font,
            RaidHudSnapshot snap,
            Layout layout,
            float scale,
            float op) {
        Rect rp = layout.rightPanel();
        drawContainerPanelWithOpacity(g, rp.x(), rp.y(), rp.width(), rp.height(), op);

        // 1. Header: Tier name + remaining clock
        Rect hdr = layout.header();
        String clock = RaidHudLayoutMath.formatClock(snap.remainingSec());
        int clockW = Math.round(font.width(clock) * scale);
        String tierLabel = snap.tierName().isBlank() ? ("T" + Math.max(1, snap.tier())) : snap.tierName();
        String trimmedTier = trim(font, tierLabel, Math.max(12, Math.round((hdr.width() - clockW - 4) / scale)));
        drawText(g, font, trimmedTier, hdr.x(), hdr.y() + 1, scale, applyOp(McUiPalette.TEXT_TITLE, op), false);
        int clockColor = snap.remainingSec() < 120 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRIMARY;
        drawText(g, font, clock, hdr.right() - clockW, hdr.y() + 1, scale, applyOp(clockColor, op), false);

        // 2. Floor / room + optional mutator label
        Rect fr = layout.floorRoom();
        int floorIndex = Math.max(0, snap.floorIndex());
        int floorCount = Math.max(1, snap.floorCount());
        int displayFloor = Math.min(floorCount, floorIndex + 1);
        String cleanTheme = snap.floorThemeName().replaceFirst("^\\d+F\\s*", "").trim();
        String floorLine =
                displayFloor + "F/" + floorCount + "F" + (cleanTheme.isEmpty() ? "" : " " + cleanTheme);
        drawText(
                g,
                font,
                trim(font, floorLine, Math.round(fr.width() / scale)),
                fr.x(),
                fr.y(),
                scale,
                applyOp(McUiPalette.TEXT_PRIMARY, op),
                false);
        boolean hasMutator = !snap.mutatorLabel().isBlank();
        if (!snap.currentRoomName().isBlank() || hasMutator) {
            int secondY = fr.y() + (fr.height() >= 20 ? 9 : 8);
            float roomScale = scale * 0.92f;
            float mutScale = scale * 0.9f;
            int roomNaturalW =
                    snap.currentRoomName().isBlank()
                            ? 0
                            : Math.round(font.width(snap.currentRoomName()) * roomScale);
            int mutW = 0;
            if (hasMutator) {
                int baseMaxMutPx = Math.max(24, fr.width() / 2);
                int wideMaxMutPx = Math.max(baseMaxMutPx, fr.width() * 58 / 100);
                int maxMutPx =
                        roomNaturalW == 0
                                ? fr.width()
                                : (roomNaturalW <= fr.width() - wideMaxMutPx - 4 ? wideMaxMutPx : baseMaxMutPx);
                int bracketsFontPx = font.width("[]");
                int innerFontPx = Math.max(8, Math.round(maxMutPx / mutScale) - bracketsFontPx);
                String trimmedMut = "[" + trim(font, snap.mutatorLabel(), innerFontPx) + "]";
                mutW = Math.round(font.width(trimmedMut) * mutScale) + 2;
                drawText(
                        g,
                        font,
                        trimmedMut,
                        fr.right() - mutW + 2,
                        secondY,
                        mutScale,
                        applyOp(McUiPalette.TEXT_ACCENT_BLUE, op),
                        false);
            }
            if (!snap.currentRoomName().isBlank()) {
                int roomMaxPx = Math.max(12, fr.width() - mutW);
                drawText(
                        g,
                        font,
                        trim(font, snap.currentRoomName(), Math.round(roomMaxPx / roomScale)),
                        fr.x(),
                        secondY,
                        roomScale,
                        applyOp(McUiPalette.TEXT_TITLE, op),
                        false);
            }
        }

        // 3. Recessed well minimap
        renderMinimap(g, layout.minimapWell(), snap, op);

        // 4. Dark counter pill: estimated yen | items | keys
        Rect lp = layout.lootPill();
        drawDarkCounterWithOpacity(g, lp.x(), lp.y(), lp.width(), lp.height(), op);
        String yenText = RaidHudLayoutMath.formatYen(Math.max(0L, snap.estimatedLootCoins()));
        String countText =
                " | 品" + Math.max(0, snap.lootItemCount()) + " | 鍵" + Math.max(0, snap.keyCount());
        int pillPad = 3;
        float pillScale = scale * 0.92f;
        int yenW = Math.round(font.width(yenText) * pillScale);
        int textY = lp.y() + Math.max(2, (lp.height() - Math.round(8 * pillScale)) / 2);
        if (yenW + pillPad * 2 <= lp.width()) {
            drawText(g, font, yenText, lp.x() + pillPad, textY, pillScale, applyOp(McUiPalette.DARK_GOLD, op), true);
            int remPx = lp.width() - pillPad * 2 - yenW;
            if (remPx >= 10) {
                drawText(
                        g,
                        font,
                        trim(font, countText, Math.round(remPx / pillScale)),
                        lp.x() + pillPad + yenW,
                        textY,
                        pillScale,
                        applyOp(McUiPalette.DARK_TEXT_PRIMARY, op),
                        true);
            }
        } else {
            drawText(
                    g,
                    font,
                    trim(font, yenText + countText, Math.round((lp.width() - pillPad * 2) / pillScale)),
                    lp.x() + pillPad,
                    textY,
                    pillScale,
                    applyOp(McUiPalette.DARK_GOLD, op),
                    true);
        }

        // 5. Threat bar
        Rect tb = layout.threatBar();
        int threatPct = Math.max(0, Math.min(100, snap.threatPercent()));
        String threatLabel = "脅威 " + threatPct + "%";
        int labelMaxW = Math.min(Math.round(font.width(threatLabel) * scale) + 2, tb.width() / 2);
        int threatColor = threatPct >= 75 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRIMARY;
        drawText(
                g,
                font,
                trim(font, threatLabel, Math.round(labelMaxW / scale)),
                tb.x(),
                tb.y() + Math.max(1, (tb.height() - Math.round(8 * scale)) / 2),
                scale,
                applyOp(threatColor, op),
                false);
        int barX = tb.x() + labelMaxW + 3;
        int barW = Math.max(12, tb.right() - barX);
        int barH = Math.min(8, Math.max(5, tb.height() - 2));
        int barY = tb.y() + (tb.height() - barH) / 2;
        drawProgressBarWithOpacity(
                g,
                barX,
                barY,
                barW,
                barH,
                threatPct / 100.0f,
                RaidHudLayoutMath.threatBarColor(threatPct),
                op);

        // 6. Party rows (up to 4)
        Rect pb = layout.partyBox();
        if (!pb.isEmpty() && layout.partyRows() > 0) {
            List<PartyMember> members = snap.partyMembers();
            int count = Math.min(layout.partyRows(), members.size());
            int rowH = Math.max(7, pb.height() / Math.max(1, count));
            float pScale = scale * 0.90f;
            for (int i = 0; i < count; i++) {
                PartyMember m = members.get(i);
                int ry = pb.y() + i * rowH;
                long distMeters = clampedDistanceMeters(m.distanceBlocks());
                int memberFloor = Math.max(0, m.floorIndex());
                int memberDisplayFloor = Math.max(1, Math.min(floorCount, memberFloor + 1));
                String rawStatus;
                int color;
                if (m.downed()) {
                    long sec = ceilSeconds(m.downedRemainingMs(), 999L);
                    if (memberFloor != floorIndex) {
                        rawStatus = "ダウン " + sec + "s (" + memberDisplayFloor + "F " + distMeters + "m)";
                    } else {
                        rawStatus = "ダウン " + sec + "s (" + distMeters + "m)";
                    }
                    color = McUiPalette.TEXT_DANGER;
                    g.fill(pb.x(), ry + 1, pb.x() + 2, ry + rowH - 1, applyOp(McUiPalette.TEXT_DANGER, op));
                } else {
                    rawStatus = memberDisplayFloor + "F " + distMeters + "m";
                    color = McUiPalette.TEXT_TITLE;
                }
                int nameX = m.downed() ? pb.x() + 4 : pb.x();
                int maxStatusPx = Math.max(16, pb.right() - nameX - 14);
                String status = trim(font, rawStatus, Math.round(maxStatusPx / pScale));
                int statusW = Math.round(font.width(status) * pScale);
                int maxNamePx = Math.max(12, pb.right() - nameX - statusW - 2);
                drawText(
                        g,
                        font,
                        trim(font, m.name(), Math.round(maxNamePx / pScale)),
                        nameX,
                        ry + 1,
                        pScale,
                        applyOp(m.downed() ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRIMARY, op),
                        false);
                drawText(g, font, status, pb.right() - statusW, ry + 1, pScale, applyOp(color, op), false);
            }
        }
    }

    private static void renderMinimap(GuiGraphicsExtractor g, Rect mm, RaidHudSnapshot snap, float op) {
        drawInsetWellWithOpacity(g, mm.x(), mm.y(), mm.width(), mm.height(), McUiPalette.WELL_BG, op);
        if (snap.gridW() <= 0 || snap.gridD() <= 0 || snap.mapCells().isEmpty()) {
            return;
        }
        int innerX = mm.x() + 2;
        int innerY = mm.y() + 2;
        int innerW = Math.max(4, mm.width() - 4);
        int innerH = Math.max(4, mm.height() - 4);
        int gridW = Math.max(1, Math.min(RaidHudSnapshot.MAX_GRID_SIZE, snap.gridW()));
        int gridD = Math.max(1, Math.min(RaidHudSnapshot.MAX_GRID_SIZE, snap.gridD()));
        int step = Math.max(1, Math.min(innerW / gridW, innerH / gridD));
        int gap = step >= 8 ? 2 : (step >= 3 ? 1 : 0);
        int cellSize = Math.max(1, step - gap);
        int totalW = gridW * step - gap;
        int totalH = gridD * step - gap;
        int ox = innerX + Math.max(0, (innerW - totalW) / 2);
        int oz = innerY + Math.max(0, (innerH - totalH) / 2);

        // MC 26.2 GuiGraphicsExtractor.enableScissor transforms coordinates via this.pose
        // (ScreenRectangle.transformAxisAligned(pose)), so local-space bounds match the scaled panel.
        g.enableScissor(innerX, innerY, innerX + innerW, innerY + innerH);
        try {
            // Corridor links behind cells (guarded against outer grid edges)
            if (gap > 0) {
                int linkColor = applyOp(McUiPalette.SLOT_SHADOW, op);
                for (MapCell cell : snap.mapCells()) {
                    if (cell.cellType() == RaidHudSnapshot.CELL_UNVISITED || !cell.visited()) {
                        continue;
                    }
                    if (cell.x() < 0 || cell.x() >= gridW || cell.z() < 0 || cell.z() >= gridD) {
                        continue;
                    }
                    int cx = ox + cell.x() * step;
                    int cz = oz + cell.z() * step;
                    int midX = cx + cellSize / 2;
                    int midZ = cz + cellSize / 2;
                    int mask = cell.linkMask();
                    if ((mask & RaidHudSnapshot.LINK_NORTH) != 0 && cell.z() > 0) {
                        g.fill(midX, cz - gap, midX + 1, cz, linkColor);
                    }
                    if ((mask & RaidHudSnapshot.LINK_SOUTH) != 0 && cell.z() < gridD - 1) {
                        g.fill(midX, cz + cellSize, midX + 1, cz + cellSize + gap, linkColor);
                    }
                    if ((mask & RaidHudSnapshot.LINK_WEST) != 0 && cell.x() > 0) {
                        g.fill(cx - gap, midZ, cx, midZ + 1, linkColor);
                    }
                    if ((mask & RaidHudSnapshot.LINK_EAST) != 0 && cell.x() < gridW - 1) {
                        g.fill(cx + cellSize, midZ, cx + cellSize + gap, midZ + 1, linkColor);
                    }
                }
            }

            // Cells
            int cardOutline = applyOp(McUiPalette.CARD_OUTLINE, op);
            int lightMarker = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
            int bossMarker = applyOp(McUiPalette.DARK_GOLD, op);
            for (MapCell cell : snap.mapCells()) {
                if (cell.cellType() == RaidHudSnapshot.CELL_UNVISITED) {
                    continue;
                }
                if (cell.x() < 0 || cell.x() >= gridW || cell.z() < 0 || cell.z() >= gridD) {
                    continue;
                }
                int cx = ox + cell.x() * step;
                int cz = oz + cell.z() * step;
                int color = applyOp(RaidHudLayoutMath.cellColor(cell.cellType(), cell.visited()), op);
                g.fill(cx, cz, cx + cellSize, cz + cellSize, color);
                if (cellSize >= 5) {
                    g.outline(cx, cz, cellSize, cellSize, cardOutline);
                }
                if (cell.visited() && cellSize >= 6) {
                    if (cell.cellType() == RaidHudSnapshot.CELL_EXIT
                            || cell.cellType() == RaidHudSnapshot.CELL_SECONDARY_EXIT
                            || cell.cellType() == RaidHudSnapshot.CELL_ELEVATOR) {
                        int mx = cx + cellSize / 2 - 1;
                        int mz = cz + cellSize / 2 - 1;
                        g.fill(mx, mz, mx + 2, mz + 2, lightMarker);
                    } else if (cell.cellType() == RaidHudSnapshot.CELL_BOSS_ARENA) {
                        int mx = cx + cellSize / 2 - 1;
                        int mz = cz + cellSize / 2 - 1;
                        g.fill(mx, mz, mx + 2, mz + 2, bossMarker);
                    }
                }
            }

            // Player marker
            if (snap.playerCellX() >= 0
                    && snap.playerCellX() < gridW
                    && snap.playerCellZ() >= 0
                    && snap.playerCellZ() < gridD) {
                int px = Math.max(innerX + 2, Math.min(innerX + innerW - 2, ox + snap.playerCellX() * step + cellSize / 2));
                int pz = Math.max(innerY + 2, Math.min(innerY + innerH - 2, oz + snap.playerCellZ() * step + cellSize / 2));
                g.fill(px - 2, pz - 2, px + 2, pz + 2, applyOp(McUiPalette.TEXT_PRIMARY, op));
                g.fill(px - 1, pz - 1, px + 1, pz + 1, lightMarker);
            }
        } finally {
            g.disableScissor();
        }
    }

    private static void renderTopBanner(
            GuiGraphicsExtractor g,
            Font font,
            RaidHudSnapshot snap,
            Layout layout,
            float scale,
            float op) {
        Rect tb = layout.topBanner();
        drawContainerPanelWithOpacity(g, tb.x(), tb.y(), tb.width(), tb.height(), op);
        float bannerScale = Math.min(1.0f, scale * 1.12f);

        if (snap.bossActive() && !layout.bossBar().isEmpty()) {
            Rect br = layout.bossBar();
            String phase = snap.bossPhase() >= 2 ? " [激昂]" : "";
            String title = (snap.bossName().isBlank() ? "BOSS" : snap.bossName()) + phase;
            double safeMaxHp = Double.isFinite(snap.bossMaxHp()) ? Math.max(1.0, snap.bossMaxHp()) : 1.0;
            double safeHp = Double.isFinite(snap.bossHp()) ? Math.max(0.0, snap.bossHp()) : 0.0;
            long dispHp = Math.min(999_999_999L, Math.round(safeHp));
            long dispMax = Math.min(999_999_999L, Math.round(safeMaxHp));
            String rawHpText = dispHp + "/" + dispMax;
            String hpText = trim(font, rawHpText, Math.round(Math.max(16, br.width() / 2) / bannerScale));
            int hpW = Math.round(font.width(hpText) * bannerScale);
            int textPrimary = applyOp(McUiPalette.TEXT_PRIMARY, op);
            drawText(
                    g,
                    font,
                    trim(font, title, Math.round(Math.max(16, br.width() - hpW - 4) / bannerScale)),
                    br.x(),
                    br.y(),
                    bannerScale,
                    textPrimary,
                    false);
            drawText(g, font, hpText, br.right() - hpW, br.y(), bannerScale, textPrimary, false);
            int barH = Math.min(8, Math.max(5, br.height() - 10));
            float ratio =
                    safeMaxHp > 0.0
                            ? (float) Math.max(0.0, Math.min(1.0, safeHp / safeMaxHp))
                            : 0.0f;
            drawProgressBarWithOpacity(
                    g, br.x(), br.bottom() - barH, br.width(), barH, ratio, McUiPalette.BAR_LOW, op);
        }

        if (snap.extractState() != RaidHudSnapshot.EXTRACT_NONE && !layout.extractBar().isEmpty()) {
            Rect er = layout.extractBar();
            String baseLabel =
                    switch (snap.extractState()) {
                        case RaidHudSnapshot.EXTRACT_CHARGING_PRIMARY -> "脱出準備中";
                        case RaidHudSnapshot.EXTRACT_CHARGING_SECONDARY -> "予備脱出準備中";
                        case RaidHudSnapshot.EXTRACT_LIFT_CHARGING -> "リフト起動中";
                        default -> "脱出";
                    };
            String label = snap.alarmActive() ? ("警報防衛中 - " + baseLabel) : baseLabel;
            double remSec = Math.min(9999.9, Math.max(0, snap.extractRemainingMs()) / 1000.0);
            String rawRemText = String.format(Locale.ROOT, "%.1fs", remSec);
            String remText = trim(font, rawRemText, Math.round(Math.max(16, er.width() / 2) / bannerScale));
            int remW = Math.round(font.width(remText) * bannerScale);
            int labelColor = snap.alarmActive() ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_SELL_GREEN;
            drawText(
                    g,
                    font,
                    trim(font, label, Math.round(Math.max(16, er.width() - remW - 4) / bannerScale)),
                    er.x(),
                    er.y(),
                    bannerScale,
                    applyOp(labelColor, op),
                    false);
            drawText(
                    g,
                    font,
                    remText,
                    er.right() - remW,
                    er.y(),
                    bannerScale,
                    applyOp(McUiPalette.TEXT_PRIMARY, op),
                    false);
            int barH = Math.min(8, Math.max(5, er.height() - 10));
            float total = Math.max(1, snap.extractTotalMs());
            float ratio = 1.0f - Math.max(0.0f, Math.min(1.0f, Math.max(0, snap.extractRemainingMs()) / total));
            int barColor = snap.alarmActive() ? McUiPalette.BAR_LOW : McUiPalette.BAR_GOOD;
            drawProgressBarWithOpacity(g, er.x(), er.bottom() - barH, er.width(), barH, ratio, barColor, op);
        }

        if (snap.downed() && !layout.downedBar().isEmpty()) {
            Rect dr = layout.downedBar();
            long sec = ceilSeconds(snap.downedRemainingMs(), 999L);
            String secText = trim(font, sec + "s", Math.round(Math.max(14, dr.width() / 3) / bannerScale));
            int secW = Math.round(font.width(secText) * bannerScale);
            int dangerColor = applyOp(McUiPalette.TEXT_DANGER, op);
            drawText(
                    g,
                    font,
                    trim(font, "ダウン中・救助待ち", Math.round(Math.max(16, dr.width() - secW - 4) / bannerScale)),
                    dr.x(),
                    dr.y(),
                    bannerScale,
                    dangerColor,
                    false);
            drawText(g, font, secText, dr.right() - secW, dr.y(), bannerScale, dangerColor, false);
            int barH = Math.min(7, Math.max(4, dr.height() - 9));
            float ratio =
                    Math.max(
                            0.0f,
                            Math.min(1.0f, Math.max(0, snap.downedRemainingMs()) / (float) RaidHudSnapshot.DOWNED_TOTAL_MS));
            drawProgressBarWithOpacity(
                    g, dr.x(), dr.bottom() - barH, dr.width(), barH, ratio, McUiPalette.BAR_LOW, op);
        }
    }

    private static void drawContainerPanelWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawContainerPanel(g, x, y, w, h);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg = applyOp(McUiPalette.PANEL_BG, op);
        int border = applyOp(McUiPalette.PANEL_OUTLINE, op);
        if (w < 8 || h < 8) {
            g.fill(x, y, x + w, y + h, bg);
            g.outline(x, y, w, h, border);
            return;
        }
        int light = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        int dark = applyOp(McUiPalette.PANEL_BEVEL_DARK, op);

        g.fill(x + 3, y + 3, x + w - 3, y + h - 3, bg);
        g.fill(x + 2, y + 1, x + w - 3, y + 3, light);
        g.fill(x + 1, y + 2, x + 3, y + h - 3, light);
        g.fill(x + 3, y + 3, x + 4, y + 4, light);
        g.fill(x + 3, y + h - 3, x + w - 2, y + h - 1, dark);
        g.fill(x + w - 3, y + 3, x + w - 1, y + h - 2, dark);
        g.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, dark);
        g.fill(x + w - 3, y + 2, x + w - 2, y + 3, bg);
        g.fill(x + 2, y + h - 3, x + 3, y + h - 2, bg);
        g.fill(x + 2, y, x + w - 3, y + 1, border);
        g.fill(x + 3, y + h - 1, x + w - 2, y + h, border);
        g.fill(x, y + 2, x + 1, y + h - 3, border);
        g.fill(x + w - 1, y + 3, x + w, y + h - 2, border);
        g.fill(x + 1, y + 1, x + 2, y + 2, border);
        g.fill(x + w - 3, y + 1, x + w - 2, y + 2, border);
        g.fill(x + w - 2, y + 2, x + w - 1, y + 3, border);
        g.fill(x + 1, y + h - 3, x + 2, y + h - 2, border);
        g.fill(x + 2, y + h - 2, x + 3, y + h - 1, border);
        g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, border);
    }

    private static void drawInsetWellWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int fillArgb, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawInsetWell(g, x, y, w, h, fillArgb);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int fill = applyOp(fillArgb, op);
        if (w < 3 || h < 3) {
            g.fill(x, y, x + w, y + h, fill);
            return;
        }
        int shadow = applyOp(McUiPalette.SLOT_SHADOW, op);
        int light = applyOp(McUiPalette.SLOT_LIGHT, op);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        g.fill(x, y, x + w - 1, y + 1, shadow);
        g.fill(x, y + 1, x + 1, y + h - 1, shadow);
        g.fill(x + 1, y + h - 1, x + w, y + h, light);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, light);
        g.fill(x + w - 1, y, x + w, y + 1, fill);
        g.fill(x, y + h - 1, x + 1, y + h, fill);
    }

    private static void drawDarkCounterWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float op) {
        drawInsetWellWithOpacity(g, x, y, w, h, McUiPalette.COUNTER_BG, op);
    }

    private static void drawProgressBarWithOpacity(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int fillArgb, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawProgressBar(g, x, y, w, h, ratio, fillArgb);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        drawInsetWellWithOpacity(g, x, y, w, h, McUiPalette.BAR_TRACK, op);
        int innerW = w - 2;
        int innerH = h - 2;
        if (innerW > 0 && innerH > 0) {
            float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
            int fillW = Math.round(innerW * clamped);
            if (fillW > 0) {
                g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, applyOp(fillArgb, op));
                g.fill(x + 1, y + 1, x + 1 + fillW, y + 2, applyOp(McUiPalette.BAR_HIGHLIGHT, op));
            }
        }
    }

    private static int applyOp(int argb, float op) {
        return op >= 0.999f ? argb : CombatHudLayout.applyOpacity(argb, op);
    }

    private static long ceilSeconds(int ms, long maxSeconds) {
        long safeMs = Math.max(0L, (long) ms);
        long sec = (safeMs + 999L) / 1000L;
        return Math.min(maxSeconds, sec);
    }

    private static long clampedDistanceMeters(double distanceBlocks) {
        if (!Double.isFinite(distanceBlocks) || distanceBlocks <= 0.0) {
            return 0L;
        }
        return Math.min(9999L, Math.round(distanceBlocks));
    }

    private static void drawText(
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

    private static String trim(Font font, String text, int maxFontPx) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (maxFontPx <= 4) {
            return "";
        }
        String bounded =
                text.length() > RaidHudProtocolCodec.MAX_STRING_CHARS
                        ? text.substring(0, RaidHudProtocolCodec.MAX_STRING_CHARS)
                        : text;
        if (font.width(bounded) <= maxFontPx) {
            return bounded;
        }
        String ellipsis = "…";
        int ellW = font.width(ellipsis);
        StringBuilder sb = new StringBuilder();
        int accW = 0;
        for (int i = 0; i < bounded.length(); ) {
            int cp = bounded.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int chW = font.width(ch);
            if (accW + chW + ellW > maxFontPx) {
                break;
            }
            sb.append(ch);
            accW += chW;
            i += Character.charCount(cp);
        }
        return sb.append(ellipsis).toString();
    }
}
