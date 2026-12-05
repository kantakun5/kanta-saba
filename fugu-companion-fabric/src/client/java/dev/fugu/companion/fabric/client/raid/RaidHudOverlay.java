package dev.fugu.companion.fabric.client.raid;

import dev.fugu.companion.client.raid.RaidHudLayoutMath;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Rect;
import dev.fugu.companion.client.raid.RaidHudProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudSnapshot.MapCell;
import dev.fugu.companion.client.raid.RaidHudSnapshot.PartyMember;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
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
 * top-right compact tactical panel (timer, floor/room, minimap, loot, threat, party) and
 * top-center status banner (boss HP, extraction/lift progress, self downed rescue).
 */
public final class RaidHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "raid_hud");
    private static final float TEXT_SCALE_NORMAL = 0.78f;
    private static final float TEXT_SCALE_COMPACT = 0.68f;
    private static boolean renderErrorLogged;

    private RaidHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, RaidHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud()) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            RaidHudSnapshot snap = RaidHudState.get().snapshot();
            if (!snap.active()) {
                return;
            }
            Font font = client.font;
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            boolean compact = sh < 280 || sw < 460;
            float textScale = compact ? TEXT_SCALE_COMPACT : TEXT_SCALE_NORMAL;
            Layout layout = RaidHudLayoutMath.compute(sw, sh, snap);

            renderRightPanel(graphics, font, snap, layout, textScale);
            if (!layout.topBanner().isEmpty()) {
                renderTopBanner(graphics, font, snap, layout, textScale);
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("RaidHudOverlay render failed", t);
            }
        }
    }

    private static void renderRightPanel(
            GuiGraphicsExtractor g, Font font, RaidHudSnapshot snap, Layout layout, float scale) {
        Rect rp = layout.rightPanel();
        McGuiChrome.drawContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

        // 1. Header: Tier name + remaining clock
        Rect hdr = layout.header();
        String clock = RaidHudLayoutMath.formatClock(snap.remainingSec());
        int clockW = Math.round(font.width(clock) * scale);
        String tierLabel = snap.tierName().isBlank() ? ("T" + Math.max(1, snap.tier())) : snap.tierName();
        String trimmedTier = trim(font, tierLabel, Math.max(12, Math.round((hdr.width() - clockW - 4) / scale)));
        drawText(g, font, trimmedTier, hdr.x(), hdr.y() + 1, scale, McUiPalette.TEXT_TITLE, false);
        int clockColor = snap.remainingSec() < 120 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRIMARY;
        drawText(g, font, clock, hdr.right() - clockW, hdr.y() + 1, scale, clockColor, false);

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
                McUiPalette.TEXT_PRIMARY,
                false);
        boolean hasMutator = !snap.mutatorLabel().isBlank();
        if (!snap.currentRoomName().isBlank() || hasMutator) {
            int secondY = fr.y() + (fr.height() >= 20 ? 9 : 8);
            int mutW = 0;
            if (hasMutator) {
                float mutScale = scale * 0.9f;
                int maxMutPx = Math.max(24, fr.width() / 2);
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
                        McUiPalette.TEXT_ACCENT_BLUE,
                        false);
            }
            if (!snap.currentRoomName().isBlank()) {
                int roomMaxPx = Math.max(12, fr.width() - mutW);
                drawText(
                        g,
                        font,
                        trim(font, snap.currentRoomName(), Math.round(roomMaxPx / (scale * 0.92f))),
                        fr.x(),
                        secondY,
                        scale * 0.92f,
                        McUiPalette.TEXT_TITLE,
                        false);
            }
        }

        // 3. Recessed well minimap
        renderMinimap(g, layout.minimapWell(), snap);

        // 4. Dark counter pill: estimated yen | items | keys
        Rect lp = layout.lootPill();
        McGuiChrome.drawDarkCounter(g, lp.x(), lp.y(), lp.width(), lp.height());
        String yenText = RaidHudLayoutMath.formatYen(Math.max(0L, snap.estimatedLootCoins()));
        String countText =
                " | 品" + Math.max(0, snap.lootItemCount()) + " | 鍵" + Math.max(0, snap.keyCount());
        int pillPad = 3;
        float pillScale = scale * 0.92f;
        int yenW = Math.round(font.width(yenText) * pillScale);
        int textY = lp.y() + Math.max(2, (lp.height() - Math.round(8 * pillScale)) / 2);
        if (yenW + pillPad * 2 <= lp.width()) {
            drawText(g, font, yenText, lp.x() + pillPad, textY, pillScale, McUiPalette.DARK_GOLD, true);
            int remPx = lp.width() - pillPad * 2 - yenW;
            if (remPx >= 10) {
                drawText(
                        g,
                        font,
                        trim(font, countText, Math.round(remPx / pillScale)),
                        lp.x() + pillPad + yenW,
                        textY,
                        pillScale,
                        McUiPalette.DARK_TEXT_PRIMARY,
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
                    McUiPalette.DARK_GOLD,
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
                threatColor,
                false);
        int barX = tb.x() + labelMaxW + 3;
        int barW = Math.max(12, tb.right() - barX);
        int barH = Math.min(8, Math.max(5, tb.height() - 2));
        int barY = tb.y() + (tb.height() - barH) / 2;
        McGuiChrome.drawProgressBar(
                g,
                barX,
                barY,
                barW,
                barH,
                threatPct / 100.0f,
                RaidHudLayoutMath.threatBarColor(threatPct));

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
                    g.fill(pb.x(), ry + 1, pb.x() + 2, ry + rowH - 1, McUiPalette.TEXT_DANGER);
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
                        m.downed() ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRIMARY,
                        false);
                drawText(g, font, status, pb.right() - statusW, ry + 1, pScale, color, false);
            }
        }
    }

    private static void renderMinimap(GuiGraphicsExtractor g, Rect mm, RaidHudSnapshot snap) {
        McGuiChrome.drawInsetWell(g, mm.x(), mm.y(), mm.width(), mm.height(), McUiPalette.WELL_BG);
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

        g.enableScissor(innerX, innerY, innerX + innerW, innerY + innerH);
        try {
            // Corridor links behind cells (guarded against outer grid edges)
            if (gap > 0) {
                int linkColor = McUiPalette.SLOT_SHADOW;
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
            for (MapCell cell : snap.mapCells()) {
                if (cell.cellType() == RaidHudSnapshot.CELL_UNVISITED) {
                    continue;
                }
                if (cell.x() < 0 || cell.x() >= gridW || cell.z() < 0 || cell.z() >= gridD) {
                    continue;
                }
                int cx = ox + cell.x() * step;
                int cz = oz + cell.z() * step;
                int color = RaidHudLayoutMath.cellColor(cell.cellType(), cell.visited());
                g.fill(cx, cz, cx + cellSize, cz + cellSize, color);
                if (cellSize >= 5) {
                    g.outline(cx, cz, cellSize, cellSize, McUiPalette.CARD_OUTLINE);
                }
                if (cell.visited() && cellSize >= 6) {
                    if (cell.cellType() == RaidHudSnapshot.CELL_EXIT
                            || cell.cellType() == RaidHudSnapshot.CELL_SECONDARY_EXIT
                            || cell.cellType() == RaidHudSnapshot.CELL_ELEVATOR) {
                        int mx = cx + cellSize / 2 - 1;
                        int mz = cz + cellSize / 2 - 1;
                        g.fill(mx, mz, mx + 2, mz + 2, McUiPalette.PANEL_BEVEL_LIGHT);
                    } else if (cell.cellType() == RaidHudSnapshot.CELL_BOSS_ARENA) {
                        int mx = cx + cellSize / 2 - 1;
                        int mz = cz + cellSize / 2 - 1;
                        g.fill(mx, mz, mx + 2, mz + 2, McUiPalette.DARK_GOLD);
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
                g.fill(px - 2, pz - 2, px + 2, pz + 2, McUiPalette.TEXT_PRIMARY);
                g.fill(px - 1, pz - 1, px + 1, pz + 1, McUiPalette.PANEL_BEVEL_LIGHT);
            }
        } finally {
            g.disableScissor();
        }
    }

    private static void renderTopBanner(
            GuiGraphicsExtractor g, Font font, RaidHudSnapshot snap, Layout layout, float scale) {
        Rect tb = layout.topBanner();
        McGuiChrome.drawContainerPanel(g, tb.x(), tb.y(), tb.width(), tb.height());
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
            drawText(
                    g,
                    font,
                    trim(font, title, Math.round(Math.max(16, br.width() - hpW - 4) / bannerScale)),
                    br.x(),
                    br.y(),
                    bannerScale,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            drawText(g, font, hpText, br.right() - hpW, br.y(), bannerScale, McUiPalette.TEXT_PRIMARY, false);
            int barH = Math.min(8, Math.max(5, br.height() - 10));
            float ratio =
                    safeMaxHp > 0.0
                            ? (float) Math.max(0.0, Math.min(1.0, safeHp / safeMaxHp))
                            : 0.0f;
            McGuiChrome.drawProgressBar(g, br.x(), br.bottom() - barH, br.width(), barH, ratio, McUiPalette.BAR_LOW);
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
                    labelColor,
                    false);
            drawText(g, font, remText, er.right() - remW, er.y(), bannerScale, McUiPalette.TEXT_PRIMARY, false);
            int barH = Math.min(8, Math.max(5, er.height() - 10));
            float total = Math.max(1, snap.extractTotalMs());
            float ratio = 1.0f - Math.max(0.0f, Math.min(1.0f, Math.max(0, snap.extractRemainingMs()) / total));
            int barColor = snap.alarmActive() ? McUiPalette.BAR_LOW : McUiPalette.BAR_GOOD;
            McGuiChrome.drawProgressBar(g, er.x(), er.bottom() - barH, er.width(), barH, ratio, barColor);
        }

        if (snap.downed() && !layout.downedBar().isEmpty()) {
            Rect dr = layout.downedBar();
            long sec = ceilSeconds(snap.downedRemainingMs(), 999L);
            String secText = trim(font, sec + "s", Math.round(Math.max(14, dr.width() / 3) / bannerScale));
            int secW = Math.round(font.width(secText) * bannerScale);
            drawText(
                    g,
                    font,
                    trim(font, "ダウン中・救助待ち", Math.round(Math.max(16, dr.width() - secW - 4) / bannerScale)),
                    dr.x(),
                    dr.y(),
                    bannerScale,
                    McUiPalette.TEXT_DANGER,
                    false);
            drawText(g, font, secText, dr.right() - secW, dr.y(), bannerScale, McUiPalette.TEXT_DANGER, false);
            int barH = Math.min(7, Math.max(4, dr.height() - 9));
            float ratio =
                    Math.max(
                            0.0f,
                            Math.min(1.0f, Math.max(0, snap.downedRemainingMs()) / (float) RaidHudSnapshot.DOWNED_TOTAL_MS));
            McGuiChrome.drawProgressBar(g, dr.x(), dr.bottom() - barH, dr.width(), barH, ratio, McUiPalette.BAR_LOW);
        }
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
