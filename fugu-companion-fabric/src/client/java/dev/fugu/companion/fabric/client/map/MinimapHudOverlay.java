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
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.util.Locale;
import java.util.UUID;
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
 * {@code #C6C6C6}, spruce wooden header, inset terrain well, cardinal {@code N} marker, centre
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
    public static final int BASE_HEIGHT = 128;
    private static final int HEADER_X = 3;
    private static final int HEADER_Y = 2;
    private static final int HEADER_W = 106;
    private static final int HEADER_H = 12;
    private static final int MAP_X = 6;
    private static final int MAP_Y = 16;
    private static final int MAP_SIZE = 100;
    private static final int COORD_Y = 118;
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
        var pose = gui.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(safeScale, safeScale);
            drawPanelWithOpacity(gui, 0, 0, BASE_WIDTH, BASE_HEIGHT, op);
            drawContents(gui, client, settings, preview, op);
        } finally {
            pose.popMatrix();
        }
    }

    private static void extractRenderState(GuiGraphicsExtractor gui, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud() || externalEditorSuppressed) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            if (client.gui.screen() instanceof CombatHudLayoutScreen
                    || client.gui.screen() instanceof FuguMapScreen) {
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
            int[] base = measureBaseSize();
            ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], cfg);
            renderAt(gui, client, rect.x(), rect.y(), cfg.scale(), cfg.opacity(), false);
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
            float op) {
        Font font = client != null ? client.font : null;
        boolean hasWorld = client != null && client.player != null && client.level != null;
        MapClientState state = MapClientState.get();

        // Wooden header strip over clean stone bezel.
        if (op >= 0.999f) {
            McGuiChrome.drawWoodHeaderBar(
                    gui, HEADER_X, HEADER_Y, HEADER_W, HEADER_H, MapDyeColor.FOREST_GREEN.argb());
        } else {
            gui.fill(HEADER_X, HEADER_Y, HEADER_X + HEADER_W, HEADER_Y + HEADER_H, applyOp(McUiPalette.WOOD_BEVEL_DARK, op));
            gui.fill(HEADER_X + 1, HEADER_Y + 1, HEADER_X + HEADER_W - 1, HEADER_Y + 2, applyOp(McUiPalette.WOOD_BEVEL_LIGHT, op));
            gui.outline(HEADER_X, HEADER_Y, HEADER_W, HEADER_H, applyOp(McUiPalette.WOOD_BORDER_DARK, op));
        }
        if (font != null) {
            String title = "ミニマップ";
            int titleX = (BASE_WIDTH - font.width(title)) / 2;
            gui.text(font, title, titleX, HEADER_Y + 2, applyOp(McUiPalette.WOOD_HEADER_TEXT, Math.max(op, 0.92f)), true);
        }

        // Inset terrain well + minimap texture.
        drawInsetWellWithOpacity(gui, MAP_X, MAP_Y, MAP_SIZE, MAP_SIZE, McUiPalette.WELL_BG, op);
        Identifier texture =
                hasWorld
                        ? MapTileAtlas.get().renderMinimapTexture(client, settings, state, MINIMAP_CANVAS_PX)
                        : null;
        if (texture != null) {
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

        if (hasWorld) {
            drawMarkers(gui, client, settings, state, font, op);
        }

        // Bottom coordinate strip (1.0x, shadowless ink on stone).
        if (font != null) {
            String coords;
            if (hasWorld) {
                coords =
                        String.format(
                                Locale.ROOT,
                                "%d, %d, %d",
                                (int) Math.floor(client.player.getX()),
                                (int) Math.floor(client.player.getY()),
                                (int) Math.floor(client.player.getZ()));
            } else {
                coords = "0, 0, 0";
            }
            String shown = trim(font, coords, BASE_WIDTH - 10);
            int coordsX = (BASE_WIDTH - font.width(shown)) / 2;
            gui.text(font, shown, coordsX, COORD_Y, applyOp(McUiPalette.TEXT_PRIMARY, op), false);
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
                drawMarker(gui, (int) Math.round(projected[0]), (int) Math.round(projected[1]), color, op, 5);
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
                        5);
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
                        7);
            }

            // Cardinal N: rotated with the map when following the player, pinned top when north-locked.
            if (font != null) {
                double northRight;
                double northForward;
                if (follow) {
                    northRight = -rightZ;
                    northForward = -forwardZ;
                } else {
                    northRight = 0.0;
                    northForward = 1.0;
                }
                double markerDistance = Math.max(8.0, radius - 6.0);
                int nx = (int) Math.round(centerX + northRight * markerDistance);
                int ny = (int) Math.round(centerY - northForward * markerDistance);
                String north = "N";
                int northX = nx - font.width(north) / 2;
                gui.text(font, north, northX, ny - 4, applyOp(McUiPalette.DARK_RED, Math.max(op, 0.92f)), true);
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
        int border = applyOp(McUiPalette.PANEL_OUTLINE, op);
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
