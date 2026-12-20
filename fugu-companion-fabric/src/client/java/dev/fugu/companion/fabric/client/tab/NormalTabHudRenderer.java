package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.tab.NormalTabLayout;
import dev.fugu.companion.client.tab.TabFieldText;
import dev.fugu.companion.client.tab.TabRowLayout;
import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.client.tab.TabStatusStyle;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.map.MinimapHudOverlay;
import dev.fugu.jukebox.core.model.ListeningEntry;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Enhanced normal TAB HUD renderer (no Alt held): dark vanilla-toned translucent backdrop with
 * Companion-side pixel-aligned 6 columns, player faces (including offline-mode), header, column
 * headers, optional FuguJukebox listening chip, ping, and footer.
 *
 * <p>Render safety contract: zero network, file I/O, thread work, or screen-switch calls. Any
 * exception returns {@code false} so {@link dev.fugu.companion.fabric.client.mixin.PlayerTabOverlayMixin}
 * falls back cleanly to vanilla rendering.
 */
public final class NormalTabHudRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private static final String SERVER_TITLE = "ふぐサーバー";
    private static final String COL_STATUS = "状態";
    private static final String COL_PLAYER = "プレイヤー";
    private static final String COL_COMBAT = "戦闘職";
    private static final String COL_JOBS = "Jobs";
    private static final String COL_LOCATION = "現在地";
    private static final String FOOTER_HINT = "左Alt長押しで詳細・取引";

    // Dark vanilla-toned translucent palette (shadow=true, 1.0x Japanese text)
    private static final int PANEL_BG = 0x6E0C0C10;
    private static final int PANEL_BORDER = 0x448A8A8A;
    private static final int HEADER_BG = 0x88121218;
    private static final int COL_HEADER_BG = 0x50101016;
    private static final int FOOTER_BG = 0x88121218;
    private static final int DIVIDER_LINE = 0x38FFFFFF;
    private static final int SUB_DIVIDER_LINE = 0x38FFFFFF;
    private static final int ROW_BG_EVEN = 0x14FFFFFF;
    private static final int ROW_BG_ODD = 0x08FFFFFF;
    private static final int ROW_BG_SELF = 0x26FFD24A;
    private static final int ROW_BG_OVERFLOW = 0x10FFFFFF;

    private static final int BRACKET_COLOR = 0xFF9A9A9A;
    private static final int SELF_NAME_COLOR = 0xFFFFF4C2;
    private static final int CLASS_TEXT_COLOR = 0xFFD8E6F2;
    private static final int JOBS_TEXT_COLOR = 0xFFE6DCBE;
    private static final int HINT_TEXT_COLOR = 0xFFD8C698;

    private static final int CHIP_BG = 0xCC26262A;
    private static final int CHIP_BORDER = McUiPalette.PANEL_BEVEL_DARK;

    // Minimap tops above this logical Y can overlap the top-anchored normal TAB panel (B-215R).
    static final int MINIMAP_TOP_RESERVE_THRESHOLD_PX = 200;
    private static final int MINIMAP_RIGHT_GAP_PX = 8;

    private static boolean renderFailureLogged;
    private static boolean faceFailureLogged;

    private record RowData(
            UUID id,
            String plainName,
            String displayName,
            PlayerInfo info,
            TabStatusStyle.Style status,
            String combatClass,
            String jobs,
            String coords,
            ListeningEntry jukebox,
            int latency,
            boolean self) {}

    private NormalTabHudRenderer() {}

    /**
     * Renders the enhanced normal TAB HUD and records drawn row bounds into {@code outRows}.
     *
     * @return {@code true} if rendered successfully (caller should cancel vanilla TAB), or
     *     {@code false} to fall back to vanilla rendering.
     */
    public static boolean render(
            GuiGraphicsExtractor graphics,
            int screenWidth,
            PlayerTabOverlay overlay,
            List<TabRowRect> outRows) {
        try {
            if (graphics == null || overlay == null) {
                return false;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null
                    || client.font == null
                    || client.getConnection() == null
                    || client.getWindow() == null) {
                return false;
            }

            Font font = client.font;
            int screenHeight = Math.max(100, client.getWindow().getGuiScaledHeight());
            int safeScreenWidth = Math.max(200, screenWidth);

            UUID selfId = client.player != null ? client.player.getUUID() : null;
            List<RowData> rows = collectRows(client, overlay, selfId);
            int selfLatency = resolveSelfLatency(client, selfId);

            int leftBracketW = font.width("[");
            int rightBracketW = font.width("]");
            int statusInnerW = TabStatusStyle.innerWidth(font::width);
            int bracketW = TabStatusStyle.bracketWidth(leftBracketW, statusInnerW, rightBracketW);

            int nameWant = font.width(COL_PLAYER);
            int classWant = font.width(COL_COMBAT);
            int jobsWant = font.width(COL_JOBS);
            int coordsWant = font.width(COL_LOCATION);
            int pingWant = Math.max(NormalTabLayout.MIN_PING_WIDTH, font.width("99ms"));
            boolean hasAnyJukebox = false;

            for (RowData row : rows) {
                nameWant = Math.max(nameWant, font.width(row.displayName()));
                classWant = Math.max(classWant, font.width(row.combatClass()));
                jobsWant = Math.max(jobsWant, font.width(row.jobs()));
                coordsWant = Math.max(coordsWant, font.width(row.coords()));
                pingWant = Math.max(pingWant, font.width(NormalTabLayout.pingText(row.latency())));
                if (row.jukebox() != null) {
                    hasAnyJukebox = true;
                }
            }

            int reservedRight = resolveMinimapReservedRight(safeScreenWidth, screenHeight);

            // B-297: widen the right reservation to the effective solved panel
            // (RAID_HUD while raiding, otherwise MINIMAP_HUD) and push the panel
            // below the effective top-center stack via reservedTop.
            int reservedTop = 0;
            try {
                var solved =
                        LiveHudLayoutCoordinator.resolveLive(client, System.currentTimeMillis());
                CombatHudLayout.ScreenRect raidRect = solved.raidHudRect();
                boolean raidPanelShown =
                        raidRect != null && raidRect.width() > 0 && raidRect.height() > 0;
                CombatHudLayout.ScreenRect rightPanelRect =
                        raidPanelShown ? raidRect : solved.minimapRect();
                boolean rightPanelVisible = raidPanelShown || !solved.minimapSuppressed();
                int solvedReservedRight =
                        reservedRightForMinimap(
                                safeScreenWidth, rightPanelRect, rightPanelVisible);
                if (raidPanelShown || solved.minimapSuppressed()) {
                    reservedRight = solvedReservedRight;
                } else {
                    reservedRight = Math.max(reservedRight, solvedReservedRight);
                }
                int topCenterBottom = solved.topCenterReservedBottom();
                reservedTop = topCenterBottom >= 0 ? topCenterBottom + 4 : 0;
            } catch (Throwable ignored) {
                reservedTop = 0;
            }

            NormalTabLayout.Layout layout =
                    NormalTabLayout.compute(
                            safeScreenWidth,
                            screenHeight,
                            rows.size(),
                            bracketW,
                            pingWant,
                            hasAnyJukebox,
                            nameWant,
                            classWant,
                            jobsWant,
                            coordsWant,
                            reservedRight,
                            reservedTop);

            paintPanel(
                    graphics,
                    font,
                    layout,
                    rows,
                    leftBracketW,
                    statusInnerW,
                    selfLatency,
                    outRows);
            return true;
        } catch (Throwable t) {
            if (outRows != null) {
                outRows.clear();
            }
            if (!renderFailureLogged) {
                renderFailureLogged = true;
                LOG.warn(
                        "Normal TAB HUD render failed, falling back to vanilla: {}",
                        t.getClass().getSimpleName());
            }
            return false;
        }
    }

    /**
     * Pure right-edge reservation for a top minimap overlapping the normal TAB panel (B-215R).
     * Returns {@code max(0, screenWidth - minimapRect.x() + 8)} only when the minimap is visible,
     * sits at the top ({@code y < 200} logical px) and occupies the right side of the screen;
     * hidden, bottom-placed, or left-side minimaps return {@code 0} (legacy centred layout).
     */
    static int reservedRightForMinimap(
            int screenWidth, CombatHudLayout.ScreenRect minimapRect, boolean minimapVisible) {
        if (!minimapVisible
                || minimapRect == null
                || screenWidth <= 0
                || minimapRect.width() <= 0
                || minimapRect.height() <= 0) {
            return 0;
        }
        if (minimapRect.y() >= MINIMAP_TOP_RESERVE_THRESHOLD_PX) {
            return 0;
        }
        // Right-edge reservation only helps a minimap on the right side; a left-side minimap
        // would merely squash the panel (it still overlaps the centred panel's left edge).
        if (minimapRect.x() + minimapRect.width() <= screenWidth / 2) {
            return 0;
        }
        return Math.max(0, screenWidth - minimapRect.x() + MINIMAP_RIGHT_GAP_PX);
    }

    /**
     * Reads the live minimap rect (in-memory settings only, no file I/O) exactly as
     * {@link MinimapHudOverlay} computes it, and converts it to a reserved right width. Any
     * failure degrades to {@code 0} so the enhanced TAB keeps its legacy centred layout.
     */
    private static int resolveMinimapReservedRight(int screenWidth, int screenHeight) {
        try {
            if (!MapClientSettings.get().minimapVisible()) {
                return 0;
            }
            CombatHudLayout.HudPartConfig cfg =
                    CombatClientSettings.get().hudLayout(CombatHudLayout.HudPart.MINIMAP_HUD);
            int[] base = MinimapHudOverlay.measureBaseSize();
            CombatHudLayout.ScreenRect minimapRect =
                    CombatHudLayout.computeRect(screenWidth, screenHeight, base[0], base[1], cfg);
            return reservedRightForMinimap(screenWidth, minimapRect, true);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void paintPanel(
            GuiGraphicsExtractor graphics,
            Font font,
            NormalTabLayout.Layout layout,
            List<RowData> rows,
            int leftBracketW,
            int statusInnerW,
            int selfLatency,
            List<TabRowRect> outRows) {
        int px = layout.panelX();
        int py = layout.panelY();
        int pw = layout.panelWidth();
        int ph = layout.panelHeight();

        // Outer dark vanilla-toned translucent frame
        graphics.fill(px, py, px + pw, py + ph, PANEL_BG);
        graphics.outline(px, py, pw, ph, PANEL_BORDER);

        // Header bar
        int hy = layout.headerY();
        graphics.fill(px + 1, hy + 1, px + pw - 1, hy + NormalTabLayout.HEADER_HEIGHT, HEADER_BG);
        graphics.fill(
                px + 1,
                hy + NormalTabLayout.HEADER_HEIGHT - 1,
                px + pw - 1,
                hy + NormalTabLayout.HEADER_HEIGHT,
                DIVIDER_LINE);

        int headerTextY = hy + (NormalTabLayout.HEADER_HEIGHT - 8) / 2;
        int innerLeft = px + NormalTabLayout.PAD_X;
        int innerRight = px + pw - NormalTabLayout.PAD_X;

        String timeText = LocalTime.now().format(TIME_FORMAT);
        String onlineText = "オンライン " + rows.size() + "人";
        int timeW = font.width(timeText);
        int onlineW = font.width(onlineText);
        int rightGap = 8;
        int timeX = innerRight - timeW;
        int onlineX = timeX - rightGap - onlineW;

        int titleMaxW = Math.max(24, onlineX - 6 - innerLeft);
        graphics.text(
                font,
                trim(font, SERVER_TITLE, titleMaxW),
                innerLeft,
                headerTextY,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        graphics.text(font, onlineText, onlineX, headerTextY, McUiPalette.DARK_TEXT_PRIMARY, true);
        graphics.text(font, timeText, timeX, headerTextY, McUiPalette.DARK_TEXT_MUTED, true);

        // Column header strip (exact X alignment with data columns)
        int cy = layout.columnHeaderY();
        graphics.fill(
                px + 1, cy, px + pw - 1, cy + NormalTabLayout.COLUMN_HEADER_HEIGHT, COL_HEADER_BG);
        graphics.fill(
                px + 1,
                cy + NormalTabLayout.COLUMN_HEADER_HEIGHT - 1,
                px + pw - 1,
                cy + NormalTabLayout.COLUMN_HEADER_HEIGHT,
                SUB_DIVIDER_LINE);
        int colHeaderTextY = cy + (NormalTabLayout.COLUMN_HEADER_HEIGHT - 8) / 2;

        int statusHeaderW = font.width(COL_STATUS);
        int statusHeaderX =
                layout.statusX() + Math.max(0, (layout.statusWidth() - statusHeaderW) / 2);
        graphics.text(
                font,
                trim(font, COL_STATUS, layout.statusWidth()),
                statusHeaderX,
                colHeaderTextY,
                McUiPalette.DARK_TEXT_MUTED,
                true);
        graphics.text(
                font,
                trim(font, COL_PLAYER, layout.nameWidth()),
                layout.nameX(),
                colHeaderTextY,
                McUiPalette.DARK_TEXT_MUTED,
                true);
        graphics.text(
                font,
                trim(font, COL_COMBAT, layout.combatClassWidth()),
                layout.combatClassX(),
                colHeaderTextY,
                McUiPalette.DARK_TEXT_MUTED,
                true);
        graphics.text(
                font,
                trim(font, COL_JOBS, layout.jobsWidth()),
                layout.jobsX(),
                colHeaderTextY,
                McUiPalette.DARK_TEXT_MUTED,
                true);
        graphics.text(
                font,
                trim(font, COL_LOCATION, layout.coordsWidth()),
                layout.coordsX(),
                colHeaderTextY,
                McUiPalette.DARK_TEXT_MUTED,
                true);

        // Player rows
        int visible = Math.min(layout.visibleRows(), rows.size());
        for (int i = 0; i < visible; i++) {
            RowData row = rows.get(i);
            int ry = layout.rowY(i);
            int bg = row.self() ? ROW_BG_SELF : (i % 2 == 0 ? ROW_BG_EVEN : ROW_BG_ODD);
            graphics.fill(px + 1, ry, px + pw - 1, ry + NormalTabLayout.ROW_HEIGHT, bg);

            if (outRows != null) {
                outRows.add(
                        new TabRowRect(
                                row.id(),
                                row.displayName(),
                                row.plainName(),
                                px + 1,
                                ry,
                                Math.max(1, pw - 2),
                                NormalTabLayout.ROW_HEIGHT));
            }

            // 1. Face icon (9x9, including offline-mode skins)
            int faceY = ry + (NormalTabLayout.ROW_HEIGHT - NormalTabLayout.FACE_SIZE) / 2;
            drawFace(graphics, row.info(), layout.faceX(), faceY, NormalTabLayout.FACE_SIZE);

            int textY = ry + (NormalTabLayout.ROW_HEIGHT - 8) / 2;

            // 2. Fixed-width status bracket with centered non-neon status label
            int bx = layout.statusX();
            graphics.text(font, "[", bx, textY, BRACKET_COLOR, true);
            String statusLabel = row.status().label();
            int labelX =
                    TabStatusStyle.labelX(bx, leftBracketW, statusInnerW, font.width(statusLabel));
            graphics.text(font, statusLabel, labelX, textY, row.status().color(), true);
            int rightBracketX = TabStatusStyle.bracketRightX(bx, leftBracketW, statusInnerW);
            graphics.text(font, "]", rightBracketX, textY, BRACKET_COLOR, true);

            // 3. Player name
            int nameColor = row.self() ? SELF_NAME_COLOR : McUiPalette.DARK_TEXT_PRIMARY;
            graphics.text(
                    font,
                    trim(font, row.displayName(), layout.nameWidth()),
                    layout.nameX(),
                    textY,
                    nameColor,
                    true);

            // 4. Combat class
            int classColor =
                    TabFieldText.NONE.equals(row.combatClass())
                            ? McUiPalette.DARK_TEXT_MUTED
                            : CLASS_TEXT_COLOR;
            graphics.text(
                    font,
                    trim(font, row.combatClass(), layout.combatClassWidth()),
                    layout.combatClassX(),
                    textY,
                    classColor,
                    true);

            // 5. Jobs summary
            int jobsColor =
                    TabFieldText.NONE.equals(row.jobs())
                            ? McUiPalette.DARK_TEXT_MUTED
                            : JOBS_TEXT_COLOR;
            graphics.text(
                    font,
                    trim(font, row.jobs(), layout.jobsWidth()),
                    layout.jobsX(),
                    textY,
                    jobsColor,
                    true);

            // 6. Public location / coordinates
            String coordsShown =
                    TabRowLayout.compactCoordinates(
                            row.coords(), layout.coordsWidth(), font::width);
            int coordsColor =
                    TabFieldText.HIDDEN.equals(row.coords())
                                    || TabFieldText.NONE.equals(row.coords())
                            ? McUiPalette.DARK_TEXT_MUTED
                            : McUiPalette.DARK_TEXT_PRIMARY;
            graphics.text(
                    font,
                    trim(font, coordsShown, layout.coordsWidth()),
                    layout.coordsX(),
                    textY,
                    coordsColor,
                    true);

            // 7a. FuguJukebox listening chip (if listening)
            if (row.jukebox() != null && layout.hasJukeboxChip()) {
                int chipY = ry + (NormalTabLayout.ROW_HEIGHT - 8) / 2;
                drawJukeboxListeningChip(graphics, layout.jukeboxX(), chipY, row.jukebox());
            }

            // 7b. Right-aligned ping (Nms)
            String pingStr = NormalTabLayout.pingText(row.latency());
            int pingTextW = font.width(pingStr);
            int pingDrawX = layout.pingX() + Math.max(0, layout.pingWidth() - pingTextW);
            graphics.text(
                    font, pingStr, pingDrawX, textY, NormalTabLayout.pingColor(row.latency()), true);
        }

        // Overflow row when clamped on high player counts
        if (layout.hasOverflowRow()) {
            int oy = layout.overflowRowY();
            graphics.fill(
                    px + 1, oy, px + pw - 1, oy + NormalTabLayout.OVERFLOW_ROW_HEIGHT, ROW_BG_OVERFLOW);
            String overflowText =
                    trim(
                            font,
                            NormalTabLayout.overflowLabel(layout.hiddenCount()),
                            Math.max(24, pw - NormalTabLayout.PAD_X * 2));
            int ox = px + Math.max(NormalTabLayout.PAD_X, (pw - font.width(overflowText)) / 2);
            int oTextY = oy + (NormalTabLayout.OVERFLOW_ROW_HEIGHT - 8) / 2;
            graphics.text(font, overflowText, ox, oTextY, McUiPalette.DARK_TEXT_MUTED, true);
        }

        // Footer bar
        int fy = layout.footerY();
        graphics.fill(
                px + 1, fy, px + pw - 1, fy + NormalTabLayout.FOOTER_HEIGHT - 1, FOOTER_BG);
        graphics.fill(px + 1, fy, px + pw - 1, fy + 1, DIVIDER_LINE);

        int footerTextY = fy + (NormalTabLayout.FOOTER_HEIGHT - 8) / 2 + 1;
        String pingPrefix = "Ping: ";
        String selfPingVal = NormalTabLayout.pingText(selfLatency);
        graphics.text(font, pingPrefix, innerLeft, footerTextY, McUiPalette.DARK_TEXT_MUTED, true);
        int pingValX = innerLeft + font.width(pingPrefix);
        graphics.text(
                font,
                selfPingVal,
                pingValX,
                footerTextY,
                NormalTabLayout.pingColor(selfLatency),
                true);

        int hintMaxW = Math.max(20, innerRight - (pingValX + font.width(selfPingVal) + 8));
        String hintShown = trim(font, FOOTER_HINT, hintMaxW);
        int hintX = innerRight - font.width(hintShown);
        graphics.text(font, hintShown, hintX, footerTextY, HINT_TEXT_COLOR, true);
    }

    /**
     * Draws the FuguJukebox 28x8 listening chip (8x8 mini cover art + 8-bar warm mini-visualizer).
     * Shared with {@link dev.fugu.companion.fabric.client.mixin.PlayerTabOverlayMixin} fallback.
     */
    public static void drawJukeboxListeningChip(
            GuiGraphicsExtractor graphics, int chipX, int chipY, ListeningEntry entry) {
        if (graphics == null || entry == null) {
            return;
        }
        int chipW = NormalTabLayout.JUKEBOX_CHIP_WIDTH;
        int chipH = 8;
        graphics.fill(chipX - 1, chipY, chipX + chipW, chipY + chipH, CHIP_BG);
        graphics.outline(chipX - 1, chipY, chipW + 1, chipH, CHIP_BORDER);

        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(entry.coverHash());
        if (coverTex != null) {
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    coverTex,
                    chipX,
                    chipY,
                    0f,
                    0f,
                    8,
                    8,
                    8,
                    8,
                    8,
                    8);
        } else {
            graphics.fill(chipX, chipY, chipX + 8, chipY + 8, McUiPalette.STAGE_BG_BOTTOM);
            graphics.fill(chipX + 2, chipY + 2, chipX + 6, chipY + 6, McUiPalette.CREATIVE_TAB_GOLD);
        }

        byte[] bands = entry.miniBands8();
        int vizX = chipX + 10;
        double phase = (System.currentTimeMillis() % 1_000L) / 1_000.0 * Math.PI * 2.0;
        int barColor = entry.ownSession() ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.BAR_GOOD;
        for (int i = 0; i < ListeningEntry.MINI_BAND_COUNT; i++) {
            float raw = (bands[i] & 0xFF) / 255.0f;
            float anim =
                    raw > 0.02f
                            ? Math.min(
                                    1.0f,
                                    Math.max(
                                            0.15f,
                                            raw * (0.85f + 0.25f * (float) Math.sin(phase + i * 0.8))))
                            : 0.12f;
            int barH = Math.max(1, Math.min(7, Math.round(anim * 7.0f)));
            int bx = vizX + i * 2;
            graphics.fill(bx, chipY + 8 - barH, bx + 1, chipY + 8, barColor);
        }
    }

    private static List<RowData> collectRows(
            Minecraft client, PlayerTabOverlay overlay, UUID selfId) {
        List<PlayerInfo> infos = new ArrayList<>(client.getConnection().getListedOnlinePlayers());
        infos.sort(
                Comparator.comparing(
                                (PlayerInfo p) ->
                                        p.getProfile() == null || p.getProfile().name() == null
                                                ? ""
                                                : p.getProfile().name().toLowerCase(Locale.ROOT))
                        .thenComparing(
                                p ->
                                        p.getProfile() == null || p.getProfile().id() == null
                                                ? ""
                                                : p.getProfile().id().toString()));

        List<RowData> out = new ArrayList<>(infos.size());
        for (PlayerInfo info : infos) {
            if (info == null || info.getProfile() == null || info.getProfile().id() == null) {
                continue;
            }
            UUID id = info.getProfile().id();
            String plainName =
                    info.getProfile().name() != null ? info.getProfile().name() : id.toString();

            Component display = null;
            try {
                display = overlay.getNameForDisplay(info);
            } catch (Throwable ignored) {
                display = null;
            }

            TabRowText.Parsed parsed =
                    display != null
                            ? TabRowText.parse(display)
                            : new TabRowText.Parsed(null, List.of(), false);

            TabStatusStyle.Style status =
                    parsed.ok()
                            ? TabStatusStyle.fromLabel(parsed.statusLabel())
                            : TabStatusStyle.fromLabel(TabFieldText.STATUS_ONLINE);

            String displayName = plainName;
            String combatClass = TabFieldText.NONE;
            String jobs = TabFieldText.NONE;
            String coords = TabFieldText.NONE;

            if (parsed.ok()) {
                StringBuilder rem = new StringBuilder();
                for (TabRowText.Segment seg : parsed.remainder()) {
                    rem.append(seg.text());
                }
                TabRowColumns.Columns cols = TabRowColumns.parse(rem.toString());
                if (cols.ok()) {
                    if (!cols.name().isEmpty()) {
                        displayName = cols.name();
                    }
                    combatClass =
                            cols.combatClass().hasText()
                                    ? cols.combatClass().text()
                                    : TabFieldText.NONE;
                    jobs = cols.jobs().hasText() ? cols.jobs().text() : TabFieldText.NONE;
                    coords =
                            cols.coordinates().hasText()
                                    ? cols.coordinates().text()
                                    : TabFieldText.NONE;
                } else if (!cols.name().isEmpty()) {
                    displayName = cols.name();
                }
            }

            ListeningEntry jukebox = null;
            try {
                jukebox = JukeboxClientMod.state().tabEntry(id);
            } catch (Throwable ignored) {
                jukebox = null;
            }

            boolean isSelf = selfId != null && selfId.equals(id);
            out.add(
                    new RowData(
                            id,
                            plainName,
                            displayName,
                            info,
                            status,
                            combatClass,
                            jobs,
                            coords,
                            jukebox,
                            info.getLatency(),
                            isSelf));
        }
        return out;
    }

    private static int resolveSelfLatency(Minecraft client, UUID selfId) {
        if (client == null || client.getConnection() == null || selfId == null) {
            return -1;
        }
        PlayerInfo selfInfo = client.getConnection().getPlayerInfo(selfId);
        return selfInfo != null ? selfInfo.getLatency() : -1;
    }

    private static void drawFace(
            GuiGraphicsExtractor graphics, PlayerInfo info, int x, int y, int size) {
        if (info == null) {
            return;
        }
        try {
            var skin = info.getSkin();
            if (skin == null || skin.body() == null || skin.body().texturePath() == null) {
                return;
            }
            PlayerFaceExtractor.extractRenderState(
                    graphics,
                    skin.body().texturePath(),
                    x,
                    y,
                    size,
                    info.showHat(),
                    false,
                    -1);
        } catch (Throwable t) {
            if (!faceFailureLogged) {
                faceFailureLogged = true;
                LOG.warn("Normal TAB face render failed: {}", t.getClass().getSimpleName());
            }
        }
    }

    private static String trim(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int ew = font.width(ellipsis);
        if (maxWidth <= ew) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, maxWidth - ew) + ellipsis;
    }
}
