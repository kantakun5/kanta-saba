package dev.fugu.companion.fabric.client.map;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Minecraft-native ({@code /menu} stone container) minimap HUD for Fugu Map (B-242c): stone frame
 * {@code #C6C6C6}, inset terrain well, centre
 * player arrow, nearby pin / party / death markers, coordinate strip and brief toasts. Driven by
 * {@link MapClientState}, {@link MapClientSettings} (4 settings only) and {@link MapTileAtlas};
 * Japanese text is drawn at native {@code 1.0x} (only the whole HUD is scaled by the layout editor).
 *
 * <p>Exposes {@link #renderAt}, {@link #measureBaseSize} and {@link #setExternalEditorSuppressed}
 * so {@code CombatHudLayoutScreen} can position, scale, fade and preview this part cleanly.
 */
public final class MinimapHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "minimap_hud");

    public static final int BASE_WIDTH = 112;
    public static final int BASE_HEIGHT = 120;
    public static final int TWO_LINE_HEIGHT = 128;
    private static final int MAP_X = 6;
    private static final int MAP_Y = 4;
    private static final int MAP_SIZE = 100;
    private static final int COORD_Y = 106;
    private static final int COORD_Y_LINE2 = 115;
    private static final int MINIMAP_CANVAS_PX = 128;

    private static volatile boolean externalEditorSuppressed;
    private static boolean renderErrorLogged;

    private MinimapHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, MinimapHudOverlay::extractRenderState);
    }

    /**
     * Allows an external HUD layout editor screen to suppress the live minimap overlay while
     * drawing its own draggable preview via {@link #renderAt}.
     */
    public static void setExternalEditorSuppressed(boolean suppressed) {
        externalEditorSuppressed = suppressed;
    }

    public static boolean isExternalEditorSuppressed() {
        return externalEditorSuppressed;
    }

    public static int[] measureBaseSize() {
        return new int[] {BASE_WIDTH, BASE_HEIGHT};
    }

    public static int[] measureBaseSize(Minecraft client) {
        if (client == null || client.font == null) {
            return new int[] {BASE_WIDTH, BASE_HEIGHT};
        }
        return new int[] {BASE_WIDTH, currentCoordLayout(client).height()};
    }

    record CoordLayout(List<String> lines, int height) {}

    static CoordLayout resolveCoordLayout(
            String x, String y, String z, ToIntFunction<String> widthMeasurer) {
        int maxWidth = BASE_WIDTH - 10;
        String single = x + ", " + y + ", " + z;
        if (widthMeasurer.applyAsInt(single) <= maxWidth) {
            return new CoordLayout(List.of(single), BASE_HEIGHT);
        }
        String b1Line1 = "X " + x;
        String b1Line2 = "Z " + z + "  Y " + y;
        if (widthMeasurer.applyAsInt(b1Line1) <= maxWidth
                && widthMeasurer.applyAsInt(b1Line2) <= maxWidth) {
            return new CoordLayout(List.of(b1Line1, b1Line2), TWO_LINE_HEIGHT);
        }
        String b2Line1 = "X " + x + "  Y " + y;
        String b2Line2 = "Z " + z;
        if (widthMeasurer.applyAsInt(b2Line1) <= maxWidth
                && widthMeasurer.applyAsInt(b2Line2) <= maxWidth) {
            return new CoordLayout(List.of(b2Line1, b2Line2), TWO_LINE_HEIGHT);
        }
        return new CoordLayout(List.of(b1Line1, b1Line2), TWO_LINE_HEIGHT);
    }

    private static CoordLayout currentCoordLayout(Minecraft client) {
        if (client == null || client.font == null) {
            return new CoordLayout(List.of("0, 0, 0"), BASE_HEIGHT);
        }
        boolean hasWorld = client.player != null && client.level != null;
        String x;
        String y;
        String z;
        if (hasWorld) {
            x = String.format(Locale.ROOT, "%d", (int) Math.floor(client.player.getX()));
            y = String.format(Locale.ROOT, "%d", (int) Math.floor(client.player.getY()));
            z = String.format(Locale.ROOT, "%d", (int) Math.floor(client.player.getZ()));
        } else {
            x = "0";
            y = "0";
            z = "0";
        }
        Font font = client.font;
        return resolveCoordLayout(x, y, z, s -> font.width(s));
    }

    /**
     * Renders the minimap at the supplied top-left anchor. In live mode ({@code preview == false})
     * this respects {@link MapClientSettings#minimapVisible()} and hides while
     * {@link CombatHudLayoutScreen} or {@code FuguMapScreen} is open (or while suppressed).
     */
    public static void renderAt(
            GuiGraphicsExtractor gui, Minecraft mc, int x, int y, float scale, float opacity, boolean preview) {
        if (gui == null) {
            return;
        }
        Minecraft client = mc != null ? mc : Minecraft.getInstance();
        MapClientSettings settings = MapClientSettings.get();
        if (!preview) {
            if (externalEditorSuppressed) {
                return;
            }
            if (client != null && client.gui != null && client.gui.screen() != null) {
                if (client.gui.screen() instanceof CombatHudLayoutScreen
                        || client.gui.screen() instanceof FuguMapScreen) {
                    return;
                }
            }
            if (!settings.minimapVisible()) {
                return;
            }
        }
        float safeScale = CombatHudLayout.clampScale(scale);
        float op = CombatHudLayout.clampOpacity(opacity);
        CoordLayout coordLayout = currentCoordLayout(client);
        int panelHeight = coordLayout.height();
        var pose = gui.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(safeScale, safeScale);
            drawPanelWithOpacity(gui, 0, 0, BASE_WIDTH, panelHeight, op);
            drawContents(gui, client, settings, preview, op, coordLayout);
        } finally {
            pose.popMatrix();
        }
    }

    private static void extractRenderState(GuiGraphicsExtractor gui, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_MINIMAP,
                    client,
                    CombatStudioOverlay.isCutinHidingOtherHud(),
                    externalEditorSuppressed)) {
                return;
            }
            if (client.player == null || client.level == null) {
                return;
            }
            if (client.gameDirectory != null) {
                MapClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            }
            if (!MapClientSettings.get().minimapVisible()) {
                return;
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            var cfg = CombatClientSettings.get().hudLayout(HudPart.MINIMAP_HUD);
            int[] base = measureBaseSize(client);
            // B-297: after the B-296 gate above, the solver may suppress the minimap
            // (raid active) — skip drawing this frame; it returns automatically after.
            var solved = LiveHudLayoutCoordinator.resolveLive(client, System.currentTimeMillis());
            if (solved.minimapSuppressed()) {
                return;
            }
            ScreenRect rect = solved.minimapRect();
            float drawScale = cfg.scale();
            if (rect != null && rect.width() > 0 && rect.height() > 0) {
                drawScale =
                        CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], cfg)
                                .effectiveScale();
            } else {
                rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], cfg);
            }
            renderAt(gui, client, rect.x(), rect.y(), drawScale, cfg.opacity(), false);
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("MinimapHudOverlay render failed", t);
            }
        }
    }

    private static void drawContents(
            GuiGraphicsExtractor gui,
            Minecraft client,
            MapClientSettings settings,
            boolean preview,
            float op,
            CoordLayout coordLayout) {
        Font font = client != null ? client.font : null;
        boolean hasWorld = client != null && client.player != null && client.level != null;
        MapClientState state = MapClientState.get();

        // Inset terrain well + minimap texture (no wooden header; the map gets the full height).
        boolean circle = settings.shape() == MapClientSettings.Shape.CIRCLE;
        Identifier texture =
                hasWorld
                        ? MapTileAtlas.get().renderMinimapTexture(client, settings, state, MINIMAP_CANVAS_PX)
                        : null;
        if (texture == null || !circle) {
            drawInsetWellWithOpacity(gui, MAP_X, MAP_Y, MAP_SIZE, MAP_SIZE, McUiPalette.WELL_BG, op);
        }
        if (texture != null) {
            // 13-arg blit: dest size (100x100) is distinct from the UV source region
            // (the full 128x128 canvas), so the whole texture scales into the map well.
            gui.blit(
                    RenderPipelines.GUI_TEXTURED,
                    texture,
                    MAP_X,
                    MAP_Y,
                    0.0f,
                    0.0f,
                    MAP_SIZE,
                    MAP_SIZE,
                    MINIMAP_CANVAS_PX,
                    MINIMAP_CANVAS_PX,
                    MINIMAP_CANVAS_PX,
                    MINIMAP_CANVAS_PX,
                    applyOp(0xFFFFFFFF, op));
        } else if (font != null) {
            String loading = "マップ読込中";
            int textX = MAP_X + (MAP_SIZE - font.width(loading)) / 2;
            gui.text(
                    font,
                    loading,
                    textX,
                    MAP_Y + MAP_SIZE / 2 - 4,
                    applyOp(McUiPalette.DARK_TEXT_PRIMARY, op),
                    true);
        }

        if (circle) {
            drawCircleBezel(gui, op);
        } else {
            gui.outline(MAP_X, MAP_Y, MAP_SIZE, MAP_SIZE, applyOp(McUiPalette.PANEL_OUTLINE, op));
        }

        if (hasWorld) {
            drawMarkers(gui, client, settings, state, font, op);
        }

        // Bottom coordinate strip (1.0x, shadowless ink on stone).
        if (font != null) {
            CoordLayout layout = coordLayout != null ? coordLayout : currentCoordLayout(client);
            if (layout.lines().size() <= 1) {
                String shown = trim(font, layout.lines().get(0), BASE_WIDTH - 10);
                int coordsX = (BASE_WIDTH - font.width(shown)) / 2;
                gui.text(font, shown, coordsX, COORD_Y, applyOp(McUiPalette.TEXT_PRIMARY, op), false);
            } else {
                String line1 = trim(font, layout.lines().get(0), BASE_WIDTH - 10);
                String line2 = trim(font, layout.lines().get(1), BASE_WIDTH - 10);
                int maxWidth = Math.max(font.width(line1), font.width(line2));
                int blockX = (BASE_WIDTH - maxWidth) / 2;
                int color = applyOp(McUiPalette.TEXT_PRIMARY, op);
                gui.text(font, line1, blockX, COORD_Y, color, false);
                gui.text(font, line2, blockX, COORD_Y_LINE2, color, false);
            }
        }

        // Brief toast pill over the bottom of the map well.
        String toast = state.toastMessage();
        if (font != null && !toast.isEmpty()) {
            int toastX = MAP_X + 4;
            int toastY = MAP_Y + MAP_SIZE - 12;
            int toastW = MAP_SIZE - 8;
            int toastH = 10;
            drawInsetWellWithOpacity(gui, toastX, toastY, toastW, toastH, McUiPalette.COUNTER_BG, Math.max(op, 0.92f));
            String shown = trim(font, toast, toastW - 6);
            int toastTextX = toastX + (toastW - font.width(shown)) / 2;
            gui.text(font, shown, toastTextX, toastY + 1, applyOp(McUiPalette.DARK_YELLOW, Math.max(op, 0.92f)), true);
        }
    }

    private static void drawCircleBezel(GuiGraphicsExtractor gui, float op) {
        double centerX = MAP_X + MAP_SIZE / 2.0;
        double centerY = MAP_Y + MAP_SIZE / 2.0;
        double outerRadius = MAP_SIZE / 2.0 - 1.0;
        double innerRadius = outerRadius - 1.5;
        int outline = applyOp(McUiPalette.PANEL_OUTLINE, op);
        int highlight = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        for (int deg = 0; deg < 360; deg += 2) {
            double rad = Math.toRadians(deg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            int ox = (int) Math.round(centerX + cos * outerRadius);
            int oy = (int) Math.round(centerY + sin * outerRadius);
            gui.fill(ox, oy, ox + 2, oy + 2, outline);
            int ix = (int) Math.round(centerX + cos * innerRadius);
            int iy = (int) Math.round(centerY + sin * innerRadius);
            gui.fill(ix, iy, ix + 1, iy + 1, highlight);
        }
    }

    private static void drawMarkers(
            GuiGraphicsExtractor gui,
            Minecraft client,
            MapClientSettings settings,
            MapClientState state,
            Font font,
            float op) {
        double centerX = MAP_X + MAP_SIZE / 2.0;
        double centerY = MAP_Y + MAP_SIZE / 2.0;
        double blocksPerPixel = settings.zoomLevel().blocksPerPixel(MINIMAP_CANVAS_PX);
        if (!Double.isFinite(blocksPerPixel) || blocksPerPixel <= 0.0) {
            blocksPerPixel = 1.0;
        }
        // Display pixels per world block: the 128px canvas is blitted into MAP_SIZE px.
        double displayPerBlock = (MAP_SIZE / (double) MINIMAP_CANVAS_PX) / blocksPerPixel;
        double playerX = client.player.getX();
        double playerZ = client.player.getZ();
        float yaw = client.player.getYRot();
        boolean follow = settings.rotation() == MapClientSettings.Rotation.PLAYER_FOLLOW;
        double yawRad = Math.toRadians(yaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -forwardZ;
        double rightZ = forwardX;
        boolean circle = settings.shape() == MapClientSettings.Shape.CIRCLE;
        double radius = MAP_SIZE / 2.0 - 2.0;
        UUID selfUuid = client.player.getUUID();

        gui.enableScissor(MAP_X, MAP_Y, MAP_X + MAP_SIZE, MAP_Y + MAP_SIZE);
        try {
            // Pins (dye presets only).
            for (MapStateCodec.PinEntry pin : state.pins()) {
                if (!MapNetworking.matchesCurrentWorld(client, pin.worldName())) {
                    continue;
                }
                double[] projected = project(pin.x(), pin.z(), playerX, playerZ, follow, rightX, rightZ, forwardX, forwardZ, displayPerBlock, centerX, centerY);
                if (!insideMap(projected[0], projected[1], centerX, centerY, radius, circle)) {
                    continue;
                }
                int color = MapDyeColor.fromIdOrDefault(pin.dyeColorId()).argb();
                drawMarker(gui, (int) Math.round(projected[0]), (int) Math.round(projected[1]), color, op, 4);
            }

            // Deaths: active item deaths in coral red, empty deaths dimmed at the bottom tier.
            for (MapStateCodec.DeathEntry death : state.deaths()) {
                if (!MapNetworking.matchesCurrentWorld(client, death.worldName())) {
                    continue;
                }
                double[] projected = project(death.x(), death.z(), playerX, playerZ, follow, rightX, rightZ, forwardX, forwardZ, displayPerBlock, centerX, centerY);
                if (!insideMap(projected[0], projected[1], centerX, centerY, radius, circle)) {
                    continue;
                }
                boolean activeItem = MapClientState.isActiveItemDeath(death);
                int color = activeItem ? McUiPalette.DARK_CORAL_RED : McUiPalette.TEXT_MUTED;
                drawMarker(gui, (int) Math.round(projected[0]), (int) Math.round(projected[1]), color, op, activeItem ? 5 : 3);
            }

            // Party members (server-projected actors in the viewer's party, excluding self).
            for (MapStateCodec.ActorEntry actor : state.actors()) {
                if (actor.uuid().equals(selfUuid)) {
                    continue;
                }
                if ((actor.flags() & MapStateCodec.ACTOR_FLAG_SELF) != 0) {
                    continue;
                }
                if ((actor.flags() & MapStateCodec.ACTOR_FLAG_IN_PARTY) == 0) {
                    continue;
                }
                double[] projected = project(actor.x(), actor.z(), playerX, playerZ, follow, rightX, rightZ, forwardX, forwardZ, displayPerBlock, centerX, centerY);
                if (!insideMap(projected[0], projected[1], centerX, centerY, radius, circle)) {
                    continue;
                }
                drawMarker(
                        gui,
                        (int) Math.round(projected[0]),
                        (int) Math.round(projected[1]),
                        MapDyeColor.STEEL_BLUE.argb(),
                        op,
                        4);
            }

            // Navigation target: warm gold diamond, clamped to the map edge when out of range.
            MapClientState.NavGuidance guidance = MapNetworking.computeGuidance(client, state);
            if (guidance.active() && guidance.sameDimension()) {
                double[] projected =
                        project(
                                guidance.targetX(),
                                guidance.targetZ(),
                                playerX,
                                playerZ,
                                follow,
                                rightX,
                                rightZ,
                                forwardX,
                                forwardZ,
                                displayPerBlock,
                                centerX,
                                centerY);
                double dx = projected[0] - centerX;
                double dy = projected[1] - centerY;
                double distance = Math.hypot(dx, dy);
                double limit = circle ? radius : MAP_SIZE / 2.0 - 4.0;
                if (distance > limit && distance > 0.0) {
                    double scaleToEdge = limit / distance;
                    projected[0] = centerX + dx * scaleToEdge;
                    projected[1] = centerY + dy * scaleToEdge;
                }
                drawMarker(
                        gui,
                        (int) Math.round(projected[0]),
                        (int) Math.round(projected[1]),
                        McUiPalette.CREATIVE_TAB_GOLD,
                        op,
                        6);
            }

            // North badge: top-centre only while NORTH_LOCKED (hidden while PLAYER_FOLLOW).
            if (!follow && font != null) {
                int badgeW = 11;
                int badgeH = 10;
                int badgeX = (int) Math.round(centerX - badgeW / 2.0);
                int badgeY = MAP_Y + 2;
                float badgeOp = Math.max(op, 0.92f);
                gui.fill(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH, applyOp(McUiPalette.COUNTER_BG, badgeOp));
                gui.outline(badgeX, badgeY, badgeW, badgeH, applyOp(McUiPalette.PANEL_OUTLINE, badgeOp));
                String north = "N";
                int northX = badgeX + (badgeW - font.width(north)) / 2;
                gui.text(font, north, northX, badgeY + 1, applyOp(McUiPalette.DARK_CORAL_RED, badgeOp), true);
            }

            // Centre player arrow: always up when following; rotated to facing when north-locked.
            double arrowAngle = follow ? 0.0 : Math.atan2(forwardX, -forwardZ);
            drawPlayerArrow(gui, centerX, centerY, arrowAngle, op);
        } finally {
            gui.disableScissor();
        }
    }

    private static double[] project(
            double worldX,
            double worldZ,
            double playerX,
            double playerZ,
            boolean follow,
            double rightX,
            double rightZ,
            double forwardX,
            double forwardZ,
            double displayPerBlock,
            double centerX,
            double centerY) {
        double offsetX = worldX - playerX;
        double offsetZ = worldZ - playerZ;
        double screenRight;
        double screenForward;
        if (follow) {
            screenRight = offsetX * rightX + offsetZ * rightZ;
            screenForward = offsetX * forwardX + offsetZ * forwardZ;
        } else {
            screenRight = offsetX;
            screenForward = -offsetZ;
        }
        return new double[] {
            centerX + screenRight * displayPerBlock, centerY - screenForward * displayPerBlock
        };
    }

    private static boolean insideMap(double x, double y, double centerX, double centerY, double radius, boolean circle) {
        if (circle) {
            double dx = x - centerX;
            double dy = y - centerY;
            return dx * dx + dy * dy <= radius * radius;
        }
        return x >= MAP_X && x < MAP_X + MAP_SIZE && y >= MAP_Y && y < MAP_Y + MAP_SIZE;
    }

    private static void drawMarker(GuiGraphicsExtractor gui, int cx, int cy, int fillArgb, float op, int size) {
        int half = size / 2;
        int border = applyOp(McUiPalette.SLOT_SHADOW, op);
        gui.fill(cx - half, cy - half, cx - half + size, cy - half + size, border);
        int inner = Math.max(1, size - 2);
        gui.fill(cx - inner / 2, cy - inner / 2, cx - inner / 2 + inner, cy - inner / 2 + inner, applyOp(fillArgb, op));
    }

    private static void drawPlayerArrow(GuiGraphicsExtractor gui, double centerX, double centerY, double angleRad, float op) {
        var pose = gui.pose();
        pose.pushMatrix();
        try {
            pose.translate((float) centerX, (float) centerY);
            pose.rotate((float) angleRad);
            int outline = applyOp(McUiPalette.PANEL_OUTLINE, Math.max(op, 0.92f));
            int fill = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, Math.max(op, 0.92f));
            // Outer triangle pointing up: tip at y=-6, base width 9 at y=4.
            for (int row = 0; row <= 10; row++) {
                int y = row - 6;
                int half = Math.min(4, row / 3 + (row == 0 ? 0 : 1));
                gui.fill(-half, y, half + 1, y + 1, outline);
            }
            // Inner white triangle.
            for (int row = 0; row <= 7; row++) {
                int y = row - 3;
                int half = Math.min(3, row / 3);
                gui.fill(-half, y, half + 1, y + 1, fill);
            }
        } finally {
            pose.popMatrix();
        }
    }

    // ------------------------------------------------------------------ stone chrome helpers

    private static void drawPanelWithOpacity(GuiGraphicsExtractor gui, int x, int y, int w, int h, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawTexturedContainerPanel(gui, x, y, w, h);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg = applyOp(McUiPalette.PANEL_BG, op);
        int border = applyOp(McUiPalette.PANEL_OUTLINE, op);
        if (w < 8 || h < 8) {
            gui.fill(x, y, x + w, y + h, bg);
            gui.outline(x, y, w, h, border);
            return;
        }
        int light = applyOp(McUiPalette.PANEL_BEVEL_LIGHT, op);
        int dark = applyOp(McUiPalette.PANEL_BEVEL_DARK, op);
        gui.fill(x + 3, y + 3, x + w - 3, y + h - 3, bg);
        if (w > 6 && h > 6) {
            McGuiChrome.drawTiledBlock(
                    gui, McGuiChrome.STONE_BLOCK_TEX, x + 3, y + 3, w - 6, h - 6, 16, applyOp(McUiPalette.STONE_GRAIN_TINT, op));
        }
        gui.fill(x + 2, y + 1, x + w - 3, y + 3, light);
        gui.fill(x + 1, y + 2, x + 3, y + h - 3, light);
        gui.fill(x + 3, y + 3, x + 4, y + 4, light);
        gui.fill(x + 3, y + h - 3, x + w - 2, y + h - 1, dark);
        gui.fill(x + w - 3, y + 3, x + w - 1, y + h - 2, dark);
        gui.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, dark);
        gui.fill(x + w - 3, y + 2, x + w - 2, y + 3, bg);
        gui.fill(x + 2, y + h - 3, x + 3, y + h - 2, bg);
        gui.fill(x + 2, y, x + w - 3, y + 1, border);
        gui.fill(x + 3, y + h - 1, x + w - 2, y + h, border);
        gui.fill(x, y + 2, x + 1, y + h - 3, border);
        gui.fill(x + w - 1, y + 3, x + w, y + h - 2, border);
        gui.fill(x + 1, y + 1, x + 2, y + 2, border);
        gui.fill(x + w - 3, y + 1, x + w - 2, y + 2, border);
        gui.fill(x + 1, y + h - 3, x + 2, y + h - 2, border);
        gui.fill(x + 2, y + h - 2, x + 3, y + h - 1, border);
        gui.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, border);
    }

    private static void drawInsetWellWithOpacity(
            GuiGraphicsExtractor gui, int x, int y, int w, int h, int fillArgb, float op) {
        if (op >= 0.999f) {
            McGuiChrome.drawInsetWell(gui, x, y, w, h, fillArgb);
            return;
        }
        if (w <= 0 || h <= 0) {
            return;
        }
        int fill = applyOp(fillArgb, op);
        if (w < 3 || h < 3) {
            gui.fill(x, y, x + w, y + h, fill);
            return;
        }
        int shadow = applyOp(McUiPalette.SLOT_SHADOW, op);
        int light = applyOp(McUiPalette.SLOT_LIGHT, op);
        gui.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        gui.fill(x, y, x + w - 1, y + 1, shadow);
        gui.fill(x, y + 1, x + 1, y + h - 1, shadow);
        gui.fill(x + 1, y + h - 1, x + w, y + h, light);
        gui.fill(x + w - 1, y + 1, x + w, y + h - 1, light);
        gui.fill(x + w - 1, y, x + w, y + 1, fill);
        gui.fill(x, y + h - 1, x + 1, y + h, fill);
    }

    private static int applyOp(int argb, float op) {
        return op >= 0.999f ? argb : CombatHudLayout.applyOpacity(argb, op);
    }

    private static String trim(Font font, String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxPx - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxPx);
        }
        return font.plainSubstrByWidth(text, limit) + ellipsis;
    }
}
